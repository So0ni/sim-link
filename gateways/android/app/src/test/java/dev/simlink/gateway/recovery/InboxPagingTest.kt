package dev.simlink.gateway.recovery

import android.content.ContentProvider
import android.content.ContentValues
import android.content.pm.ProviderInfo
import android.database.Cursor
import android.database.sqlite.SQLiteDatabase
import android.net.Uri
import android.provider.Telephony.Sms
import dev.simlink.gateway.data.MessageStore
import dev.simlink.gateway.data.MessageWindow
import dev.simlink.gateway.platform.GatewayDatabase
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], manifest = Config.NONE)
class InboxPagingTest {
    class Inbox : ContentProvider() {
        val db = SQLiteDatabase.create(null as SQLiteDatabase.CursorFactory?)
        override fun onCreate(): Boolean {
            db.execSQL("CREATE TABLE sms(_id INTEGER PRIMARY KEY,address TEXT,body TEXT,date INTEGER,sub_id INTEGER)")
            return true
        }
        override fun query(uri: Uri, projection: Array<out String>?, selection: String?, selectionArgs: Array<out String>?, sortOrder: String?): Cursor {
            assertEquals(Sms.Inbox.CONTENT_URI, uri)
            require("date_sent" !in projection.orEmpty())
            return db.query("sms", projection, selection, selectionArgs, null, null, sortOrder)
        }
        override fun getType(uri: Uri) = "vnd.android.cursor.dir/sms"
        override fun insert(uri: Uri, values: ContentValues?) = error("unexpected insert")
        override fun delete(uri: Uri, selection: String?, selectionArgs: Array<out String>?) = error("unexpected delete")
        override fun update(uri: Uri, values: ContentValues?, selection: String?, selectionArgs: Array<out String>?) = error("unexpected update")
    }

    @Test fun burstAndReusedProviderIdsDoNotHideEarlierMessages() {
        val app = RuntimeEnvironment.getApplication()
        val provider = Robolectric.buildContentProvider(Inbox::class.java).create(
            ProviderInfo().apply {
                authority = "sms"
                name = Inbox::class.java.name
            }
        ).get()
        val db = GatewayDatabase.get(app).writableDatabase
        db.execSQL("INSERT INTO connection(singleton,generation,server,device_id,credential) VALUES(1,'A','https://a.example.test','phone','fixture')")
        val recovery = RecoveryStore(db)
        val messages = MessageStore.get(app)
        val inbox = SystemInbox(app.contentResolver)
        recovery.initialize()
        val start = checkNotNull(recovery.scan()).since
        messages.insert("sent", "Example", "Sent", 1, start, true)

        fun page(): Int {
            val scan = checkNotNull(recovery.scan())
            val rows = inbox.read(scan.since, null, scan.page, scan)
            return checkNotNull(recovery.saveBatch(scan, rows, emptyMap()) { true }).added
        }

        provider.db.use { source ->
            repeat(101) { source.execSQL("INSERT INTO sms(address,body,date,sub_id) VALUES('Sender','Example',?,2)", arrayOf(start)) }
            assertEquals(100, page())
            assertEquals(1, page())
            val first = messages.recent()
            assertEquals(100, first.size)
            assertTrue(first.all { it.subId == 2 })
            val next = MessageWindow(false, listOf(first.last().rowId))
            val earlier = messages.page(next).single()
            assertEquals("sent", messages.page(MessageWindow(true)).single().id)

            source.execSQL("DELETE FROM sms")
            source.execSQL("INSERT INTO sms(address,body,date,sub_id) VALUES('Sender','New',?,2)", arrayOf(start + 1))
            assertEquals(1, page())
            assertEquals(0, page())
            assertEquals("New", messages.recent().first().body)
            assertEquals(earlier, messages.page(next).single())
        }
    }
}

package dev.simlink.gateway.recovery

import android.database.sqlite.SQLiteDatabase
import android.database.sqlite.SQLiteException
import dev.simlink.gateway.platform.GatewayDatabase
import org.junit.After
import org.junit.Assert.*
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], manifest = Config.NONE)
class RecoveryStoreTest {
    private val schema = GatewayDatabase.get(RuntimeEnvironment.getApplication())
    private val db = SQLiteDatabase.create(null as SQLiteDatabase.CursorFactory?)
    private val store = RecoveryStore(db)
    private val history = 1_700_000_000_000L

    @Before fun create() {
        schema.onCreate(db)
        db.execSQL("INSERT INTO connection(singleton,generation,server,device_id,credential) VALUES(1,'A','https://a.example.test','phone','fixture')")
    }

    @After fun close() = db.close()

    private fun row(id: Long, sub: Int = 1, body: String = "Example", arrival: Long = history) = InboxRow(id, "Sender", body, sub, arrival, arrival - 86_400_000L)

    private fun broadcast(id: String, row: InboxRow) = ReceiptStore(db).broadcast(
        id,
        row.address,
        row.body,
        row.subscription,
        row.sentAt,
        row.receivedAt,
        null
    )

    private fun assertRows(expected: Int, from: String) {
        db.rawQuery("SELECT count(*) FROM $from", null).use {
            assertTrue(it.moveToFirst())
            assertEquals(from, expected, it.getInt(0))
        }
    }

    @Test fun upgradePreservesOriginalQueuesAndNeverEnrollsLocalHistory() {
        // Restore the v8 shape before seeding old broadcasts, a local-only row and a sent message.
        db.execSQL("DROP TABLE sms_receipts")
        db.execSQL("DROP TABLE sms_recovery")
        db.execSQL("DROP INDEX sms_inbound")
        db.execSQL("DROP INDEX outbox_priority")
        db.execSQL("ALTER TABLE outbox DROP COLUMN manual_import")
        db.execSQL("ALTER TABLE sim_mappings DROP COLUMN seen_since")
        val rows = listOf("ack", "pending", "local", "sent").mapIndexed { i, body -> row(i + 1L, body = body) }
        for (sms in rows) {
            db.execSQL(
                "INSERT INTO messages(id,address,body,sub_id,time,outgoing) VALUES(?,?,?,1,?,?)",
                arrayOf<Any>(sms.body, sms.address, sms.body, sms.sentAt, if (sms.body == "sent") 1 else 0)
            )
        }
        db.execSQL("INSERT INTO outbox(event_id,generation,state,synced_at,sim_key) VALUES('ack','A','done',42,'one'),('pending','old','pending',NULL,'two')")
        db.execSQL("INSERT INTO parts VALUES('sent',0,-1)")
        schema.onUpgrade(db, 8, 9)

        val preview = store.preview("A", history, history + 1, rows)
        assertEquals(RecoveryResult(1, 3, 0), store.apply(preview, rows, emptyMap()) { true })
        assertRows(5, "messages")
        assertRows(1, "parts WHERE message_id='sent' AND result=-1")
        assertRows(3, "outbox")
        assertRows(1, "outbox WHERE event_id='ack' AND state='done' AND synced_at=42 AND sim_key='one'")
        assertRows(1, "outbox WHERE event_id='pending' AND generation='old' AND state='pending' AND sim_key='two' AND manual_import=0")
        assertRows(0, "outbox WHERE event_id IN ('local','sent')")
    }

    @Test fun identicalSmsMatchOneToOneAcrossSimCardsInEitherArrivalOrder() {
        assertTrue(store.initialize())
        val scan = checkNotNull(store.scan())
        val otherSim = row(1, sub = 2, arrival = scan.since)
        val first = row(2, arrival = scan.since)
        val second = row(3, arrival = scan.since)
        val rows = listOf(otherSim, first, second)
        assertTrue(broadcast("early", first))
        assertFalse(broadcast("early", first))
        assertEquals(RecoveryResult(2, 1, 0), store.saveBatch(scan, rows, emptyMap()) { true })
        assertFalse(broadcast("late", second))
        assertFalse(broadcast("late", second))
        assertFalse(broadcast("other", otherSim))
        assertRows(3, "messages WHERE time=${first.sentAt}")
        assertRows(3, "sms_receipts WHERE pdu_id IS NOT NULL AND provider_id IS NOT NULL")
        assertRows(1, "sms_receipts WHERE provider_id=1 AND pdu_id='other'")
        assertRows(3, "outbox WHERE generation='A' AND manual_import=0")
        assertEquals(0, store.preview("A", scan.since, scan.since + 1, rows).missing)
    }

    @Test fun manualImportChecksContentAndPermissionBeforeEnqueuingOnlyOnce() {
        val rows = listOf(row(1), row(2, body = ""))
        val preview = store.preview("A", history, history + 1, rows)
        assertEquals(1, preview.missing)
        assertEquals(1, preview.skipped)
        val changed = listOf(row(1, body = "Changed"), rows.last())
        assertThrows(RecoveryException::class.java) { store.apply(preview, changed, emptyMap()) { true } }
        assertThrows(RecoveryException::class.java) { store.apply(preview, rows, emptyMap()) { false } }
        assertRows(0, "messages")
        assertRows(0, "outbox")

        db.execSQL("INSERT INTO sim_mappings(local_key,sub_id,slot_index,carrier,seen_since) VALUES('new',1,0,'Example',${history + 1})")
        val active = mapOf(1 to "new")
        assertEquals(RecoveryResult(1, 0, 1), store.apply(preview, rows, active) { true })
        assertFalse(broadcast("late", rows.first()))
        assertEquals(RecoveryResult(0, 1, 1), store.apply(preview, rows, active) { true })
        assertRows(1, "messages")
        assertRows(1, "outbox WHERE generation='A' AND manual_import=1 AND sim_key IS NULL")
    }

    @Test fun staleScansAndPreviewsCannotUploadToAnotherPairing() {
        assertTrue(store.initialize())
        val scan = checkNotNull(store.scan())
        val rows = listOf(row(1, arrival = scan.since))
        val preview = store.preview("A", scan.since, scan.since + 1, rows)
        assertNull(store.saveBatch(scan, rows, emptyMap()) { false })
        assertEquals(0L, store.scan()?.since)
        store.permissionChanged(true)
        val authorized = checkNotNull(store.scan())
        db.execSQL("UPDATE connection SET server='https://b.example.test'")
        assertThrows(RecoveryException::class.java) { store.apply(preview, rows, emptyMap()) { true } }
        db.execSQL("UPDATE connection SET server='https://a.example.test',generation='B'")
        assertTrue(store.initialize())
        assertNull(store.saveBatch(authorized, rows, emptyMap()) { true })
        assertThrows(RecoveryException::class.java) { store.apply(preview, rows, emptyMap()) { true } }
        assertRows(0, "messages")
        assertRows(0, "outbox")
    }

    @Test fun grantingReadAccessDoesNotMergeNewSmsWithAnEarlierBroadcastWhenDateSentIsAbsent() {
        store.initialize(permitted = false)
        val waiting = checkNotNull(store.scan())
        assertEquals(0L, waiting.since)
        assertNull(store.saveBatch(waiting, listOf(row(1)), emptyMap()) { true })
        store.permissionChanged(true)
        val scan = checkNotNull(store.scan())
        assertTrue(scan.since > 0)
        assertTrue(broadcast("earlier", row(1, arrival = scan.since - 10_000)))
        val newer = InboxRow(2, "Sender", "Example", 1, scan.since, 0)
        assertEquals(RecoveryResult(1, 0, 0), store.saveBatch(scan, listOf(newer), emptyMap()) { true })
        assertRows(2, "outbox")
        store.permissionChanged(false)
        assertEquals(waiting, store.scan())
    }

    @Test fun outboxFailureRollsBackTheWholePageIncludingItsCursor() {
        assertTrue(store.initialize())
        val scan = checkNotNull(store.scan())
        val rows = listOf(row(1, arrival = scan.since), row(2, arrival = scan.since))
        db.execSQL("CREATE TRIGGER fail_second BEFORE INSERT ON outbox WHEN EXISTS(SELECT 1 FROM outbox) BEGIN SELECT RAISE(ABORT,'test'); END")
        assertThrows(SQLiteException::class.java) { store.saveBatch(scan, rows, emptyMap()) { true } }
        assertEquals(scan, store.scan())
        assertRows(0, "messages")
        assertRows(0, "sms_receipts")
        assertRows(0, "outbox")
        db.execSQL("DROP TRIGGER fail_second")
        assertEquals(2, store.saveBatch(scan, rows, emptyMap()) { true }?.added)
    }
}

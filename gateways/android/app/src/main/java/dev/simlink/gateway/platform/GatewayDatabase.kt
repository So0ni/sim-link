package dev.simlink.gateway.platform

import android.content.Context
import android.database.sqlite.SQLiteDatabase
import android.database.sqlite.SQLiteOpenHelper

/** Schema owner. Opening a P0 database preserves messages and never enrolls historical SMS. */
class GatewayDatabase private constructor(context: Context) : SQLiteOpenHelper(context, "gateway.db", null, 9) {
    init {
        setWriteAheadLoggingEnabled(true)
    }
    override fun onCreate(db: SQLiteDatabase) {
        db.execSQL("CREATE TABLE messages (id TEXT PRIMARY KEY, address TEXT NOT NULL, body TEXT NOT NULL, sub_id INTEGER NOT NULL, time INTEGER NOT NULL, outgoing INTEGER NOT NULL, interrupted INTEGER NOT NULL DEFAULT 0)")
        db.execSQL("CREATE TABLE parts (message_id TEXT NOT NULL, part_index INTEGER NOT NULL, result INTEGER, PRIMARY KEY(message_id, part_index))")
        createSyncTables(db)
        createSimTables(db)
        createIdentity(db)
        createCommands(db)
        createCalls(db)
        upgradeCallMapping(db)
        upgradeSimMapping(db)
        createRecoveryTables(db)
    }
    override fun onUpgrade(db: SQLiteDatabase, oldVersion: Int, newVersion: Int) {
        if (oldVersion < 2) createSyncTables(db)
        if (oldVersion < 3) createSimTables(db)
        if (oldVersion < 4) createIdentity(db)
        if (oldVersion < 5) createCommands(db)
        if (oldVersion < 6) createCalls(db)
        if (oldVersion < 7) upgradeCallMapping(db)
        if (oldVersion < 8) upgradeSimMapping(db)
        if (oldVersion < 9) createRecoveryTables(db)
    }
    private fun createRecoveryTables(db: SQLiteDatabase) {
        // Existing v8 rows keep their original IDs and outbox payloads. A provider link
        // is created lazily if either a scan or an actual broadcast identifies a match.
        db.execSQL("ALTER TABLE outbox ADD COLUMN manual_import INTEGER NOT NULL DEFAULT 0")
        db.execSQL("ALTER TABLE sim_mappings ADD COLUMN seen_since INTEGER")
        db.execSQL("CREATE INDEX outbox_priority ON outbox(generation,state,manual_import)")
        db.execSQL("CREATE INDEX sms_inbound ON messages(address, time) WHERE outgoing=0")
        db.execSQL(
            """CREATE TABLE sms_receipts(
                event_id TEXT PRIMARY KEY REFERENCES messages(id),
                pdu_id TEXT UNIQUE, observed_at INTEGER,
                provider_id INTEGER, received_at INTEGER, sent_at INTEGER,
                UNIQUE(provider_id, received_at))"""
        )
        db.execSQL(
            """CREATE TABLE sms_recovery(
                generation TEXT PRIMARY KEY, enabled INTEGER NOT NULL,
                since_at INTEGER NOT NULL, cursor INTEGER NOT NULL DEFAULT 0,
                page INTEGER NOT NULL DEFAULT 0, started_at INTEGER NOT NULL DEFAULT 0,
                checked_at INTEGER NOT NULL DEFAULT 0, notice TEXT NOT NULL DEFAULT '')"""
        )
    }
    private fun upgradeSimMapping(db: SQLiteDatabase) {
        db.execSQL("ALTER TABLE sim_mappings ADD COLUMN carrier_id INTEGER")
        db.execSQL("ALTER TABLE sim_mappings ADD COLUMN missing_since INTEGER")
        db.execSQL("ALTER TABLE sim_mappings ADD COLUMN recovery_id TEXT")
        db.execSQL("ALTER TABLE sim_mappings ADD COLUMN send_after INTEGER NOT NULL DEFAULT 0")
    }
    private fun upgradeCallMapping(db: SQLiteDatabase) {
        db.execSQL("ALTER TABLE call_events ADD COLUMN sim_key TEXT")
        db.execSQL("ALTER TABLE call_settings ADD COLUMN repair_cursor INTEGER NOT NULL DEFAULT 0")
    }
    private fun createCalls(db: SQLiteDatabase) {
        db.execSQL("CREATE TABLE call_settings(generation TEXT PRIMARY KEY,enabled INTEGER NOT NULL,since_at INTEGER NOT NULL,cursor INTEGER NOT NULL,checked_at INTEGER,notice TEXT NOT NULL DEFAULT '')")
        db.execSQL("CREATE TABLE call_events(event_id TEXT PRIMARY KEY,generation TEXT NOT NULL,source_id INTEGER NOT NULL,number TEXT,outcome TEXT NOT NULL,started_at INTEGER NOT NULL,duration_seconds INTEGER NOT NULL,state TEXT NOT NULL DEFAULT 'pending',UNIQUE(generation,source_id,started_at))")
        db.execSQL("CREATE INDEX call_events_pending ON call_events(generation,state)")
    }
    private fun createCommands(db: SQLiteDatabase) {
        db.execSQL("CREATE TABLE remote_commands(command_id TEXT PRIMARY KEY,generation TEXT NOT NULL,claim_id TEXT NOT NULL,rejection TEXT,last_report TEXT)")
        db.execSQL("CREATE TABLE command_cursor(generation TEXT PRIMARY KEY,request_id TEXT NOT NULL)")
    }
    private fun createSyncTables(db: SQLiteDatabase) {
        db.execSQL("CREATE TABLE connection (singleton INTEGER PRIMARY KEY CHECK(singleton=1), generation TEXT NOT NULL, server TEXT NOT NULL, device_id TEXT NOT NULL, credential TEXT NOT NULL, enabled INTEGER NOT NULL DEFAULT 1, notice TEXT NOT NULL DEFAULT '')")
        db.execSQL("CREATE TABLE outbox (event_id TEXT PRIMARY KEY, generation TEXT NOT NULL, state TEXT NOT NULL DEFAULT 'pending', synced_at INTEGER, error TEXT)")
        db.execSQL("CREATE INDEX outbox_pending ON outbox(generation,state)")
    }
    private fun createSimTables(db: SQLiteDatabase) {
        db.execSQL("CREATE TABLE sim_mappings (local_key TEXT PRIMARY KEY,sub_id INTEGER NOT NULL,slot_index INTEGER NOT NULL,carrier TEXT NOT NULL)")
        db.execSQL("ALTER TABLE outbox ADD COLUMN sim_key TEXT")
    }
    private fun createIdentity(db: SQLiteDatabase) {
        db.execSQL("CREATE TABLE installation (singleton INTEGER PRIMARY KEY CHECK(singleton=1),id TEXT NOT NULL)")
        db.execSQL("INSERT INTO installation VALUES(1,?)", arrayOf(java.util.UUID.randomUUID().toString()))
        db.execSQL("ALTER TABLE connection ADD COLUMN server_id TEXT")
    }
    companion object {
        @Volatile private var instance: GatewayDatabase? = null
        fun get(context: Context): GatewayDatabase = instance ?: synchronized(this) {
            instance ?: GatewayDatabase(context.applicationContext).also { instance = it }
        }
    }
}

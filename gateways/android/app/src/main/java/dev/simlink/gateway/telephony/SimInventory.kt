package dev.simlink.gateway.telephony

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import android.telephony.SubscriptionManager
import dev.simlink.gateway.contract.SimInput
import dev.simlink.gateway.platform.GatewayDatabase
import java.util.UUID
import org.json.JSONArray
import org.json.JSONObject

data class SimSnapshot(val status: String, val sims: List<SimMapping>) {
    fun json() = JSONObject().put("status", status).put(
        "sims",
        JSONArray().apply {
            sims.forEach { sim ->
                val observation = sim.observation
                put(SimInput(sim.key, observation.subscriptionId, observation.slotIndex, observation.carrier).json())
            }
        }
    )
}

class SimInventory(private val context: Context) {
    fun refresh(): SimSnapshot = synchronized(lock) {
        if (context.checkSelfPermission(Manifest.permission.READ_PHONE_STATE) != PackageManager.PERMISSION_GRANTED) {
            return SimSnapshot("permission_required", emptyList())
        }
        val observed = try {
            val subscriptions = context.getSystemService(SubscriptionManager::class.java).activeSubscriptionInfoList
                ?: return SimSnapshot("unavailable", emptyList())
            if (subscriptions.any { it.subscriptionId < 0 || it.simSlotIndex < 0 }) {
                return SimSnapshot("unavailable", emptyList())
            }
            if (subscriptions.distinctBy { it.subscriptionId }.size != subscriptions.size ||
                subscriptions.distinctBy { it.simSlotIndex }.size != subscriptions.size
            ) {
                return SimSnapshot("unavailable", emptyList())
            }
            subscriptions.map {
                SimObservation(
                    it.subscriptionId,
                    it.simSlotIndex,
                    it.carrierName?.toString().orEmpty().take(80),
                    it.carrierId.takeIf { id -> id >= 0 }
                )
            }
        } catch (_: Exception) {
            return SimSnapshot("unavailable", emptyList())
        }
        val db = GatewayDatabase.get(context).writableDatabase
        db.beginTransaction()
        try {
            val firstSeen = mutableMapOf<String, Long>()
            val previous = db.rawQuery(
                "SELECT local_key, sub_id, slot_index, carrier, carrier_id, missing_since, recovery_id, send_after, seen_since FROM sim_mappings",
                null
            ).use { c ->
                buildList {
                    while (c.moveToNext()) {
                        if (!c.isNull(8)) firstSeen[c.getString(0)] = c.getLong(8)
                        add(
                            SimMapping(
                                c.getString(0),
                                SimObservation(c.getInt(1), c.getInt(2), c.getString(3), if (c.isNull(4)) null else c.getInt(4)),
                                if (c.isNull(5)) null else c.getLong(5),
                                c.getString(6),
                                c.getLong(7)
                            )
                        )
                    }
                }
            }
            val now = System.currentTimeMillis()
            val rows = reconcileSims(previous, observed, now) { UUID.randomUUID().toString() }
            if (previous != rows || previous.any { it.key !in firstSeen }) {
                db.execSQL("DELETE FROM sim_mappings")
                rows.forEach {
                    val sim = it.observation
                    val resumed = previous.any { prior -> prior.key == it.key && prior.missingSince != null } && it.missingSince == null
                    val since = if (resumed) now else firstSeen[it.key] ?: now
                    db.execSQL(
                        "INSERT INTO sim_mappings(local_key,sub_id,slot_index,carrier,carrier_id,missing_since,recovery_id,send_after,seen_since) VALUES(?,?,?,?,?,?,?,?,?)",
                        arrayOf<Any?>(it.key, sim.subscriptionId, sim.slotIndex, sim.carrier, sim.carrierId, it.missingSince, it.recoveryId, it.sendAfter, since)
                    )
                }
            }
            db.setTransactionSuccessful()
            SimSnapshot("available", rows.filter { it.missingSince == null })
        } finally {
            db.endTransaction()
        }
    }

    /** Use server time, never the handset clock. A stale ACK cannot clear a newer interruption. */
    fun confirmRecovery(snapshot: SimSnapshot, serverTime: Long) = synchronized(lock) {
        require(serverTime > 0)
        val db = GatewayDatabase.get(context).writableDatabase
        snapshot.sims.filter { it.recoveryId != null }.forEach {
            db.execSQL(
                "UPDATE sim_mappings SET recovery_id=NULL,send_after=max(send_after,?) WHERE local_key=? AND recovery_id=? AND missing_since IS NULL",
                arrayOf<Any?>(serverTime, it.key, it.recoveryId)
            )
        }
    }
    companion object {
        private val lock = Any()
    }
}

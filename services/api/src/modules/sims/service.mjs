import { randomUUID } from "node:crypto";
import { fail } from "../../platform/errors.mjs";

function normalizePhone(value) {
  const phone = value.replace(/[ ()-]/g, "");
  if (!/^\+?[0-9]{6,20}$/.test(phone)) fail(400, "invalid_phone_number");
  return phone;
}

export function createSimService(db, now) {
  const report = db.transaction((deviceId, body) => {
    if (new Set(body.sims.map(s => s.key)).size !== body.sims.length ||
        new Set(body.sims.map(s => s.subscriptionId)).size !== body.sims.length)
      fail(400, "duplicate_sim_mapping");
    const stamp = now();
    if (body.status !== "available" && body.sims.length) fail(400, "invalid_inventory");
    // Unknown inventory must not be interpreted as confirmed removal.
    db.prepare("UPDATE sims SET state=? WHERE device_id=? AND state IN ('active','unknown')").run(body.status === "available" ? "inactive" : "unknown", deviceId);
    for (const sim of body.sims) {
      const old = db.prepare("SELECT * FROM sims WHERE device_id=? AND local_key=?").get(deviceId, sim.key);
      if (old && (old.subscription_id !== sim.subscriptionId || old.slot_index !== sim.slotIndex)) fail(409, "mapping_key_reused");
      db.prepare(`INSERT INTO sims(id,device_id,local_key,subscription_id,slot_index,carrier,name,state,reported_at)
        VALUES(?,?,?,?,?,?,'','active',?) ON CONFLICT(device_id,local_key)
        DO UPDATE SET carrier=excluded.carrier,state='active',reported_at=excluded.reported_at`)
        .run(randomUUID(), deviceId, sim.key, sim.subscriptionId, sim.slotIndex, sim.carrier, stamp);
    }
    db.prepare("UPDATE devices SET inventory_status=?,inventory_at=? WHERE id=?").run(body.status, stamp, deviceId);
    if (body.status === "available") {
      // An active mapping is never an alias for another card.
      db.prepare(`DELETE FROM sim_history WHERE source_id IN
        (SELECT id FROM sims WHERE device_id=? AND state='active')`).run(deviceId);
      // Do not let a pending request survive a reported disappearance and later reactivation.
      db.prepare(`UPDATE commands SET state='rejected',reason='sim_changed',reported_at=?
        WHERE device_id=? AND state='pending' AND expires_at>? AND sim_id IN
          (SELECT id FROM sims WHERE device_id=? AND state='inactive')`).run(stamp, deviceId, stamp, deviceId);
    }
    return { ok: true, serverTime: stamp };
  });
  return {
    report,
    confirmNumber(deviceId, { key, subscriptionId, slotIndex, phoneNumber }) {
      const phone = normalizePhone(phoneNumber);
      const result = db.prepare(`UPDATE sims SET phone_number=?
        WHERE device_id=? AND local_key=? AND subscription_id=? AND slot_index=?
          AND state='active' AND phone_number IN ('',?)`)
        .run(phone, deviceId, key, subscriptionId, slotIndex, phone);
      if (!result.changes) fail(409, "sim_or_number_changed");
      return { ok: true };
    },
    linkHistory: db.transaction((sourceId, targetId) => {
      const source = db.prepare("SELECT state,device_id FROM sims WHERE id=?").get(sourceId);
      if (!source) fail(404, "sim_not_found");
      if (targetId === null) {
        db.prepare("DELETE FROM sim_history WHERE source_id=?").run(sourceId);
      } else {
        const target = db.prepare(`SELECT s.id FROM sims s JOIN devices d ON s.device_id=d.id
          WHERE s.id=? AND s.device_id=? AND s.state='active' AND d.revoked_at IS NULL`)
          .get(targetId, source.device_id);
        if (!target || source.state !== "inactive") fail(409, "invalid_history_target");
        db.prepare(`INSERT INTO sim_history(source_id,target_id) VALUES(?,?)
          ON CONFLICT(source_id) DO UPDATE SET target_id=excluded.target_id`).run(sourceId, targetId);
      }
      return { ok: true };
    }),
    list() {
      return db.prepare(`SELECT s.id,s.device_id AS deviceId,s.local_key AS simKey,s.subscription_id AS subscriptionId,
        s.slot_index AS slotIndex,s.carrier,s.name,s.phone_number AS phoneNumber,CASE WHEN d.id IS NULL THEN 'detached' ELSE s.state END AS state,
        s.reported_at AS reportedAt,h.target_id AS historyTargetId FROM sims s LEFT JOIN devices d ON d.id=s.device_id
        LEFT JOIN sim_history h ON h.source_id=s.id ORDER BY s.rowid`).all();
    },
    rename(id, name, phoneNumber) {
      const trimmed = name.trim();
      const phone = phoneNumber.trim() ? normalizePhone(phoneNumber) : "";
      if (!db.prepare("UPDATE sims SET name=?,phone_number=? WHERE id=?").run(trimmed, phone, id).changes) fail(404, "sim_not_found");
      return { ok: true };
    },
  };
}

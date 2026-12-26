// Only this module writes command rows. Transactions are owned by the calling use case.
export function commandRepository(db) {
  const get = db.prepare("SELECT * FROM commands WHERE id=?");
  const byRequest = db.prepare("SELECT * FROM commands WHERE request_id=?");
  const byClaim = db.prepare("SELECT * FROM commands WHERE device_id=? AND claim_request_id=?");
  const latest = db.prepare("SELECT * FROM commands ORDER BY created_at DESC,rowid DESC LIMIT 200");
  const insert = db.prepare(`INSERT INTO commands(
    id,request_id,device_id,sim_id,sim_key,subscription_id,slot_index,recipient,body,
    created_at,expires_at,state,wait_offline
  ) VALUES(?,?,?,?,?,?,?,?,?,?,?,'pending',1)`);
  const expire = db.prepare(
    "UPDATE commands SET state='cancelled',reason='expired' WHERE state='pending' AND expires_at<=?",
  );
  const expireDevice = db.prepare(
    "UPDATE commands SET state='cancelled',reason='expired' WHERE device_id=? AND state='pending' AND expires_at<=?",
  );
  const revoke = db.prepare(
    "UPDATE commands SET state='cancelled',reason='device_revoked' WHERE device_id=? AND state='pending'",
  );
  const cancel = db.prepare("UPDATE commands SET state='cancelled' WHERE id=? AND state='pending'");
  const rejectStale =
    db.prepare(`UPDATE commands SET state='rejected',reason='sim_changed',reported_at=?
    WHERE device_id=? AND state='pending' AND NOT EXISTS (
      SELECT 1 FROM sims s WHERE s.id=commands.sim_id AND s.device_id=commands.device_id
      AND s.state='active' AND s.local_key=commands.sim_key
      AND s.subscription_id=commands.subscription_id AND s.slot_index=commands.slot_index
    )`);
  const next = db.prepare(
    "SELECT * FROM commands WHERE device_id=? AND state='pending' ORDER BY created_at,rowid LIMIT 1",
  );
  const claim = db.prepare(
    "UPDATE commands SET state='claimed',claimed_at=?,claim_request_id=? WHERE id=? AND state='pending'",
  );
  const reject = db.prepare(
    "UPDATE commands SET state='rejected',reason=?,reported_at=? WHERE id=?",
  );
  const finish = db.prepare(
    "UPDATE commands SET parts=?,state=?,interrupted=?,reported_at=? WHERE id=?",
  );
  return {
    get: (id) => get.get(id),
    byRequest: (id) => byRequest.get(id),
    byClaim: (deviceId, id) => byClaim.get(deviceId, id),
    list: () => latest.all(),
    create(id, request, sim, recipient, stamp, deadline) {
      insert.run(
        id,
        request.requestId,
        sim.device_id,
        sim.id,
        sim.local_key,
        sim.subscription_id,
        sim.slot_index,
        recipient,
        request.body,
        stamp,
        deadline,
      );
    },
    expire: (stamp) => expire.run(stamp),
    expireDevice: (deviceId, stamp) => expireDevice.run(deviceId, stamp),
    revoke: (deviceId) => revoke.run(deviceId),
    cancel: (id) => cancel.run(id),
    rejectStale: (deviceId, stamp) => rejectStale.run(stamp, deviceId),
    claim(deviceId, requestId, stamp) {
      const row = next.get(deviceId);
      if (!row) return null;
      claim.run(stamp, requestId, row.id);
      return get.get(row.id);
    },
    record(id, result, stamp) {
      if (result.reason) reject.run(result.reason, stamp, id);
      else
        finish.run(
          JSON.stringify(result.parts),
          result.state,
          Number(result.interrupted),
          stamp,
          id,
        );
    },
  };
}

import { randomUUID } from "node:crypto";
import { fail } from "../../platform/errors.mjs";

import { commandRepository } from "./repository.mjs";
import { commandLifecycle } from "./lifecycle.mjs";
import { QUEUE_TTL_MS, CLAIM_TIMEOUT_MS, normalizeRecipient, mergeResult } from "./policy.mjs";

export function createCommandService(db, now) {
  const rows = commandRepository(db);
  const lifecycle = commandLifecycle(rows);
  const expire = () => lifecycle.expire(now());
  const view = (row) => ({
    id: row.id,
    requestId: row.request_id,
    deviceId: row.device_id,
    simId: row.sim_id,
    simKey: row.sim_key,
    subscriptionId: row.subscription_id,
    slotIndex: row.slot_index,
    recipient: row.recipient,
    body: row.body,
    createdAt: row.created_at,
    expiresAt: row.expires_at,
    claimRequestId: row.claim_request_id,
    claimedAt: row.claimed_at,
    reportedAt: row.reported_at,
    serverTime: now(),
    state:
      row.state === "claimed" && now() - row.claimed_at >= CLAIM_TIMEOUT_MS ? "unknown" : row.state,
    reason: row.reason,
    parts: row.parts ? JSON.parse(row.parts) : [],
    interrupted: Boolean(row.interrupted),
  });
  const capability = (deviceId, enabled) => {
    db.prepare("UPDATE devices SET send_capability=?,send_capability_at=? WHERE id=?").run(
      enabled ? 1 : 0,
      now(),
      deviceId,
    );
    return { ok: true };
  };
  return {
    capability,
    deviceRevoked: lifecycle.deviceRevoked,
    inventoryChanged: lifecycle.inventoryChanged,
    expire,
    create: db.transaction((body) => {
      expire();
      const recipient = normalizeRecipient(body.recipient, body.body);
      const old = rows.byRequest(body.requestId);
      if (old) {
        if (old.sim_id !== body.simId || old.recipient !== recipient || old.body !== body.body)
          fail(409, "idempotency_conflict");
        return view(old);
      }
      const sim = db
        .prepare(
          "SELECT s.*,d.send_capability,d.send_capability_at FROM sims s JOIN devices d ON s.device_id=d.id WHERE s.id=?",
        )
        .get(body.simId);
      if (!sim || sim.state !== "active") fail(409, "sim_unavailable");
      if (sim.send_capability !== 1) fail(409, "send_not_enabled");
      const id = randomUUID();
      const stamp = now();
      rows.create(id, body, sim, recipient, stamp, stamp + QUEUE_TTL_MS);
      return view(rows.get(id));
    }),
    list() {
      expire();
      return { commands: rows.list().map(view) };
    },
    find(requestId) {
      expire();
      const row = rows.byRequest(requestId);
      if (!row) fail(404, "command_not_found");
      return view(row);
    },
    cancel: db.transaction((id) => view(lifecycle.cancel(id, now()))),
    claim: db.transaction((deviceId, requestId) => {
      const stamp = now();
      const device = db.prepare("SELECT send_capability FROM devices WHERE id=?").get(deviceId);
      const row = lifecycle.claim(deviceId, requestId, stamp, device?.send_capability === 1);
      return { command: row ? view(row) : null, serverTime: stamp };
    }),
    report: db.transaction((deviceId, id, body) => {
      const row = rows.get(id);
      if (!row || row.device_id !== deviceId) fail(404, "command_not_found");
      if (row.claim_request_id !== body.claimRequestId) fail(409, "claim_mismatch");
      const result = mergeResult(row, body);
      if (result) rows.record(id, result, now());
      return view(rows.get(id));
    }),
  };
}

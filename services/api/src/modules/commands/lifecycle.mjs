import { fail } from "../../platform/errors.mjs";
// The caller supplies a single timestamp and the surrounding SQLite transaction.
// Expiry precedes every pending transition, independently of reads and background timers.
export function commandLifecycle(rows) {
  return {
    expire: rows.expire,
    deviceRevoked(deviceId, stamp) {
      rows.expireDevice(deviceId, stamp);
      rows.revoke(deviceId);
    },
    inventoryChanged(deviceId, stamp) {
      rows.expireDevice(deviceId, stamp);
      rows.rejectStale(deviceId, stamp);
    },
    claim(deviceId, requestId, stamp, enabled) {
      rows.expireDevice(deviceId, stamp);
      const prior = rows.byClaim(deviceId, requestId);
      if (prior) return prior;
      if (!enabled) return null;
      rows.rejectStale(deviceId, stamp);
      return rows.claim(deviceId, requestId, stamp);
    },
    cancel(id, stamp) {
      rows.expire(stamp);
      const row = rows.get(id);
      if (!row) fail(404, "command_not_found");
      if (row.state === "cancelled") return row;
      if (row.state !== "pending") fail(409, "already_claimed_or_finished");
      rows.cancel(id);
      return rows.get(id);
    },
  };
}

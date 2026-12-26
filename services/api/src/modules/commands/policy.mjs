import { fail } from "../../platform/errors.mjs";

export const QUEUE_TTL_MS = 60 * 60 * 1000;
export const CLAIM_TIMEOUT_MS = 120_000;

export function normalizeRecipient(input, body) {
  const recipient = input.replace(/[\s()-]/g, "");
  if (!/^\+[1-9][0-9]{6,14}$/.test(recipient) || !body.trim()) fail(400, "invalid_sms");
  return recipient;
}

// Late callbacks can fill missing parts but must never replace a known result.
export function mergeResult(row, report) {
  if (report.rejection) {
    if (row.state === "rejected" && row.reason === report.rejection) return null;
    if (row.state !== "claimed") fail(409, "result_conflict");
    return { state: "rejected", reason: report.rejection };
  }
  if (["pending", "expired", "cancelled", "rejected"].includes(row.state))
    fail(409, "result_conflict");
  if (!report.parts.length) fail(400, "parts_required");
  const previous = row.parts ? JSON.parse(row.parts) : report.parts.map(() => null);
  if (previous.length !== report.parts.length) fail(409, "parts_changed");
  const parts = previous.map((value, index) => {
    const next = report.parts[index];
    if (value !== null && next !== null && value !== next) fail(409, "result_conflict");
    return value ?? next;
  });
  const sent = parts.filter((value) => value === -1).length;
  const failed = parts.filter((value) => value !== -1 && value !== null).length;
  let state = "unknown";
  if (sent === parts.length) state = "sent";
  else if (failed === parts.length) state = "failed";
  else if (sent && failed) state = "partial";
  return { state, parts, interrupted: Boolean(row.interrupted || report.interrupted) };
}

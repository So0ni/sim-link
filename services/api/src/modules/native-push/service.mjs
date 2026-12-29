import { randomUUID } from "node:crypto";
import { fail } from "../../platform/errors.mjs";

const HOUR = 3600000;
const patterns = { apns: /^(?:[a-f0-9]{2}){16,512}$/, fcm: /^[A-Za-z0-9_:.-]{16,4096}$/ };

export function createNativePushService(db, now, senders = {}) {
  const capabilities = { apns: !!senders.apns, fcm: !!senders.fcm };
  function requireProvider(platform) {
    if (!capabilities[platform]) fail(503, "provider_unavailable");
  }
  function subscription(session, id) {
    const result = db
      .prepare("SELECT platform FROM native_subscriptions WHERE id=? AND session_id=?")
      .get(id, session.id);
    if (!result) fail(404, "push_subscription_not_found");
    return result;
  }

  const insert =
    db.prepare(`INSERT INTO native_jobs (subscription_id,event_key,created_at,expires_at,next_at)
    VALUES (?,?,?,?,?) ON CONFLICT(subscription_id,event_key) DO NOTHING`);
  const subscribers = db.prepare(`SELECT n.id,n.platform FROM native_subscriptions n
    JOIN sessions s ON s.id=n.session_id WHERE s.expires_at>?`);
  function enqueue(key, expiresAt) {
    if (!capabilities.apns && !capabilities.fcm) return;
    const stamp = now();
    for (const sub of subscribers.all(stamp))
      if (capabilities[sub.platform]) insert.run(sub.id, key, stamp, expiresAt, stamp);
  }

  // A read supersedes any queued alert. A silent dismissal is useful only if
  // we already tried to send the alert (including a possibly lost response).
  const markRead = db.prepare(`UPDATE native_jobs SET
      action='dismiss', state=CASE WHEN attempts>0 OR action='dismiss' THEN 'pending' ELSE 'suppressed' END,
      next_at=?, expires_at=?, attempts=0
    WHERE event_key=? AND (action='alert' OR state='skipped')`);
  const pending =
    db.prepare(`SELECT j.subscription_id AS sub,j.event_key AS eventKey FROM native_jobs j
    JOIN native_subscriptions n ON n.id=j.subscription_id
    WHERE j.state='pending' AND j.next_at<=? AND
    ((n.platform='apns' AND ?) OR (n.platform='fcm' AND ?))
    ORDER BY j.next_at,j.rowid LIMIT 20`);
  const lookup = db.prepare(`SELECT j.*,n.platform,n.token,n.session_id FROM native_jobs j
    JOIN native_subscriptions n ON n.id=j.subscription_id
    JOIN sessions s ON s.id=n.session_id
    WHERE j.subscription_id=@sub AND j.event_key=@eventKey AND j.state='pending'
    AND s.expires_at>@stamp AND j.expires_at>@stamp`);
  const reserve = db.prepare(
    "UPDATE native_jobs SET attempts=attempts+1,next_at=? WHERE subscription_id=? AND event_key=?",
  );
  // Do not let an in-flight alert overwrite a newer dismissal or a replacement subscription.
  const finish = db.prepare(`UPDATE native_jobs SET state=?,next_at=?
    WHERE subscription_id=? AND event_key=? AND action=?`);
  const remove = db.prepare("DELETE FROM native_subscriptions WHERE id=?");
  const read = db.prepare("SELECT 1 FROM messages WHERE sequence=? AND is_read=1");
  const viewed = db.prepare("SELECT 1 FROM calls WHERE sequence=? AND viewed_at IS NOT NULL");
  async function deliver({ sub, eventKey }) {
    const current = () => lookup.get({ sub, eventKey, stamp: now() });
    const job = current();
    if (!job) return;
    const { session_id: sessionId, action, platform } = job;
    const done = (state, nextAt = now()) => finish.run(state, nextAt, sub, eventKey, action);
    const data = { eventKey, sessionId };
    const [kind, sequence] = eventKey.split(":");
    const isRead = () => !!(kind === "call" ? viewed : read).get(sequence);
    if (action === "dismiss") {
      if (!isRead()) return done("skipped");
      data.action = "dismiss";
    }
    // FCM can spend several seconds refreshing its OAuth token. Recheck the
    // subscription and any intervening read changes before posting to Google.
    const active = () => current()?.action === action && (action !== "dismiss" || isRead());
    reserve.run(now() + 60000, sub, eventKey);
    try {
      const result = await senders[platform](job.token, data, job.expires_at, active);
      done(result === false ? "skipped" : "accepted");
    } catch (error) {
      if (error?.invalidToken) remove.run(sub);
      else if (error?.retryable === false || job.attempts >= 5) done("failed");
      else done("pending", now() + Math.min(15 * 60000, 60000 * 2 ** job.attempts));
    }
  }

  let running;
  async function tick() {
    const stamp = now();
    db.prepare(
      "DELETE FROM native_subscriptions WHERE session_id IN (SELECT id FROM sessions WHERE expires_at<=?)",
    ).run(stamp);
    db.prepare(
      "UPDATE native_jobs SET state='expired' WHERE state='pending' AND expires_at<=?",
    ).run(stamp);
    db.prepare("DELETE FROM native_jobs WHERE created_at<?").run(stamp - 7 * 24 * HOUR);
    if (!capabilities.apns && !capabilities.fcm) return;
    const jobs = pending.all(stamp, Number(capabilities.apns), Number(capabilities.fcm));
    let cursor = 0;
    const results = await Promise.allSettled(
      Array.from({ length: Math.min(4, jobs.length) }, async () => {
        while (cursor < jobs.length) await deliver(jobs[cursor++]);
      }),
    );
    const failed = results.find((x) => x.status === "rejected");
    if (failed) throw failed.reason;
  }
  return {
    status: () => capabilities,
    register: db.transaction((session, { platform, token }) => {
      if (platform === "apns") token = token.toLowerCase();
      if (!patterns[platform]?.test(token)) fail(400, "invalid_push_token");
      requireProvider(platform);
      const current = db
        .prepare("SELECT id,token FROM native_subscriptions WHERE session_id=? AND platform=?")
        .get(session.id, platform);
      if (current?.token === token) return { id: current.id };
      // Both login changes and token rotation invalidate the old queue.
      db.prepare(
        "DELETE FROM native_subscriptions WHERE platform=? AND (session_id=? OR token=?)",
      ).run(platform, session.id, token);
      if (db.prepare("SELECT count(*) AS n FROM native_subscriptions").get().n >= 100)
        fail(409, "push_subscription_limit");
      const id = randomUUID();
      db.prepare(
        "INSERT INTO native_subscriptions(id,session_id,platform,token,created_at) VALUES(?,?,?,?,?)",
      ).run(id, session.id, platform, token, now());
      return { id };
    }),
    remove(session, id) {
      subscription(session, id);
      remove.run(id);
      return { ok: true };
    },
    test(session, id) {
      requireProvider(subscription(session, id).platform);
      const stamp = now();
      insert.run(id, "test:" + randomUUID(), stamp, stamp + HOUR, stamp);
      return { ok: true };
    },
    enqueue,
    dismiss(key) {
      const stamp = now();
      markRead.run(stamp, stamp + HOUR, key);
    },
    drain() {
      running ??= tick().finally(() => {
        running = null;
      });
      return running;
    },
    async stop() {
      await running;
      senders.apns?.close?.();
    },
  };
}

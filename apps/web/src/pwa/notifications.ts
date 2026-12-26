import type { ApiClient } from "../shared/api/client.ts";

type Displayed = Pick<Notification, "tag" | "data" | "close">;
const eventKey = /^(?:message|call):[1-9]\d{0,15}$/;
function key(notification: Displayed): string {
  return notification.tag || notification.data?.eventKey || "";
}
async function displayed(): Promise<Displayed[]> {
  try {
    const registration = await navigator.serviceWorker?.getRegistration();
    if (!registration?.getNotifications) return [];
    return await registration.getNotifications();
  } catch {
    // Enumeration is optional on mobile platforms, even when push is supported.
    return [];
  }
}
export function closeMatching(items: Displayed[], tags: Iterable<string>) {
  const confirmed = new Set(tags);
  for (const item of items) {
    const tag = key(item);
    if (eventKey.test(tag) && confirmed.has(tag)) {
      try {
        item.close();
      } catch {
        /* An OS-owned notification cannot always be closed. */
      }
    }
  }
}
export async function dismissConfirmed(kind: "message" | "call", sequences: number[]) {
  if (!sequences.length) return;
  closeMatching(
    await displayed(),
    sequences.map((id) => `${kind}:${id}`),
  );
}

// Send only currently displayed event IDs, never a sender, URL or message body.
// This also catches late push delivery, other browsers and records outside the current page.
export async function reconcileNotifications(
  api: ApiClient,
  signal: AbortSignal,
  read = displayed,
) {
  const items = await read();
  const tags = [...new Set(items.map(key).filter((tag) => eventKey.test(tag)))];
  for (let offset = 0; offset < tags.length && !signal.aborted; offset += 100) {
    const batch = tags.slice(offset, offset + 100);
    const result = await api.request<{ dismiss: string[] }>("/push/notifications/status", {
      method: "POST",
      body: { tags: batch },
      signal,
    });
    if (signal.aborted) return;
    const confirmed = new Set(result.dismiss);
    closeMatching(
      items,
      batch.filter((tag) => confirmed.has(tag)),
    );
  }
}

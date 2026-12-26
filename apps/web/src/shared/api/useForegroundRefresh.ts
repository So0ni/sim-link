import { useCallback, useEffect, useRef } from "react";
import { ForegroundPoller } from "./polling.ts";

// One request per resource, even if a manual refresh and an online event coincide.
export function useForegroundRefresh(
  visible: boolean,
  work: (signal: AbortSignal) => Promise<boolean>,
) {
  const active = useRef<{ controller: AbortController; result: Promise<boolean> } | null>(null);
  const cancel = useCallback(() => {
    active.current?.controller.abort();
    active.current = null;
  }, []);
  const refresh = useCallback(() => {
    if (active.current) return active.current.result;
    const controller = new AbortController();
    const result = work(controller.signal).finally(() => {
      if (active.current?.controller === controller) active.current = null;
    });
    active.current = { controller, result };
    return result;
  }, [work]);
  useEffect(() => {
    if (!visible) return;
    const poller = new ForegroundPoller(refresh, () => !document.hidden && navigator.onLine);
    poller.start();
    document.addEventListener("visibilitychange", poller.wake);
    window.addEventListener("online", poller.wake);
    window.addEventListener("offline", poller.wake);
    return () => {
      poller.stop();
      document.removeEventListener("visibilitychange", poller.wake);
      window.removeEventListener("online", poller.wake);
      window.removeEventListener("offline", poller.wake);
      cancel();
    };
  }, [visible, refresh, cancel]);
  return { refresh, cancel };
}

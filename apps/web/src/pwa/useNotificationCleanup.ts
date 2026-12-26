import { useEffect } from "react";
import { ApiError, type ApiClient } from "../shared/api/client.ts";
import { reconcileNotifications } from "./notifications.ts";

export function useNotificationCleanup(api: ApiClient, sessionId?: string) {
  useEffect(() => {
    if (!sessionId || !navigator.serviceWorker?.getRegistration) return;
    const controller = new AbortController();
    let pending = false,
      retry = false,
      unsupported = false;
    const check = async () => {
      if (unsupported || controller.signal.aborted || document.hidden || !navigator.onLine) return;
      if (pending) {
        retry = true;
        return;
      }
      pending = true;
      try {
        await reconcileNotifications(api, controller.signal);
      } catch (error) {
        // Older servers still support direct cleanup after a local read.
        if (error instanceof ApiError && error.status === 404) unsupported = true;
      } finally {
        pending = false;
        if (retry) {
          retry = false;
          void check();
        }
      }
    };
    const workerMessage = (event: MessageEvent) => {
      if (event.data?.type === "SIMLINK_NOTIFICATION_SHOWN") void check();
    };
    void check();
    const timer = setInterval(check, 15000);
    document.addEventListener("visibilitychange", check);
    window.addEventListener("online", check);
    navigator.serviceWorker.addEventListener("message", workerMessage);
    return () => {
      controller.abort();
      clearInterval(timer);
      document.removeEventListener("visibilitychange", check);
      window.removeEventListener("online", check);
      navigator.serviceWorker.removeEventListener("message", workerMessage);
    };
  }, [api, sessionId]);
}

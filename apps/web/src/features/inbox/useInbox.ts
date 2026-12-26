import { dismissConfirmed } from "../../pwa/notifications.ts";
import { useCallback, useEffect, useRef, useState } from "react";
import { errorText, type ApiClient } from "../../shared/api/client.ts";
import {
  getMessages,
  getReading,
  setReading,
  type ReadingState,
  type ReceivedMessage,
} from "./api.ts";
import { useForegroundRefresh } from "../../shared/api/useForegroundRefresh.ts";
import type { Sim } from "../sims/api.ts";
import { applyReading, mergeReading, mergeMessages } from "./model.ts";
export function useInbox(api: ApiClient, visible: boolean, sims: Sim[]) {
  const cached = api.views.get<{ sims: Sim[]; messages: ReceivedMessage[]; updatedAt: number }>(
    "inbox",
  );
  const [messages, setMessages] = useState<ReceivedMessage[]>(cached?.messages ?? []);
  const [error, setError] = useState("");
  const [busy, setBusy] = useState(true);
  const [updatedAt, setUpdatedAt] = useState<number | null>(cached?.updatedAt ?? null);
  const [readingError, setReadingError] = useState("");
  const [readingBusy, setReadingBusy] = useState(false);
  const states = useRef(new Map<number, ReadingState>());
  const readingCursor = useRef("0");
  const writing = useRef<AbortController | null>(null);
  const acceptStates = useCallback((incoming: ReadingState[]) => {
    states.current = mergeReading(states.current, incoming);
    setMessages((old) => applyReading(old, states.current));
  }, []);
  const markReading = useCallback(
    async (items: ReceivedMessage[], isRead: boolean) => {
      if (writing.current || !items.length) return false;
      const controller = new AbortController();
      writing.current = controller;
      setReadingBusy(true);
      setReadingError("");
      try {
        for (let i = 0; i < items.length; i += 100) {
          const result = await setReading(api, items.slice(i, i + 100), isRead, controller.signal);
          if (controller.signal.aborted) return false;
          acceptStates(result.states);
          void dismissConfirmed(
            "message",
            result.states
              .filter((s) => states.current.get(s.sequence)?.isRead)
              .map((s) => s.sequence),
          );
          window.dispatchEvent(new Event("simlink-reading-changed"));
          if (result.conflicts.length) {
            setReadingError("阅读状态已在其他页面改变，已保留最新结果。请确认后重试。");
            return false;
          }
        }
        return true;
      } catch (err) {
        if (!controller.signal.aborted)
          setReadingError(`${errorText(err)} 阅读状态未确认，请重试。`);
        return false;
      } finally {
        if (writing.current === controller) {
          writing.current = null;
          if (!controller.signal.aborted) setReadingBusy(false);
        }
      }
    },
    [api, acceptStates],
  );
  const cursor = useRef("0");
  const { refresh } = useForegroundRefresh(
    visible,
    useCallback(
      async (signal: AbortSignal) => {
        setBusy(true);
        try {
          // Bound each refresh; additional historical pages continue on the next refresh.
          for (let i = 0; i < 20; i++) {
            const page = await getMessages(api, cursor.current, signal);
            if (signal.aborted) return false;
            setMessages((old) => applyReading(mergeMessages(old, page.messages), states.current));
            cursor.current = page.nextCursor;
            if (page.messages.length < 100) break;
          }
          for (let i = 0; i < 20; i++) {
            const page = await getReading(api, readingCursor.current, signal);
            if (signal.aborted) return false;
            acceptStates(page.states);
            readingCursor.current = page.nextCursor;
            if (page.states.length < 100) break;
          }
          setError("");
          setUpdatedAt(Date.now());
          return true;
        } catch (err) {
          if (!signal.aborted) setError(errorText(err));
          return false;
        } finally {
          if (!signal.aborted) setBusy(false);
        }
      },
      [api, acceptStates],
    ),
  );
  useEffect(() => {
    if (updatedAt) api.views.set("inbox", { sims, messages, updatedAt });
  }, [api, sims, messages, updatedAt]);
  useEffect(() => {
    if (!visible) {
      setReadingBusy(false);
      setBusy(false);
      return;
    }
    return () => {
      writing.current?.abort();
      writing.current = null;
    };
  }, [visible]);
  return {
    markReading,
    readingBusy,
    readingError,
    messages,
    sims,
    error,
    busy,
    updatedAt,
    refresh,
  };
}

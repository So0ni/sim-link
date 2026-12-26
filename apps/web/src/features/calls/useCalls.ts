import { dismissConfirmed } from "../../pwa/notifications.ts";
import { useCallback, useEffect, useRef, useState } from "react";
import { ApiClient, ApiError, errorText } from "../../shared/api/client.ts";
import { useForegroundRefresh } from "../../shared/api/useForegroundRefresh.ts";
import { listSims, type Sim } from "../sims/api.ts";
import { listDevices, type Device } from "../devices/api.ts";
import { listCalls, getCall, viewCall, type Call } from "./api.ts";
import { mergeCalls } from "./model.ts";

export function useCalls(api: ApiClient, path: string) {
  const [calls, setCalls] = useState<Call[]>([]),
    [devices, setDevices] = useState<Device[]>([]),
    [sims, setSims] = useState<Sim[]>([]);
  const [error, setError] = useState(""),
    [loaded, setLoaded] = useState(false),
    [before, setBefore] = useState<string | null>(null),
    [filter, setFilter] = useState("all");
  const [busy, setBusy] = useState(false);
  const initial = useRef(true);
  const selectedId = /^\/calls\/(\d+)$/.exec(path)?.[1];
  const selected = calls.find((c) => String(c.sequence) === selectedId);
  const abort = useRef<AbortController | null>(null);
  useEffect(() => {
    const controller = new AbortController();
    abort.current = controller;

    return () => {
      controller.abort();
    };
  }, [api, selectedId]);
  useForegroundRefresh(
    true,
    useCallback(
      async (signal: AbortSignal) => {
        try {
          const [result, deviceList, inventory] = await Promise.all([
            listCalls(api, signal),
            listDevices(api, signal),
            listSims(api, signal),
          ]);
          let detail: Call | undefined;
          if (selectedId && !result.calls.some((c) => String(c.sequence) === selectedId))
            detail = await getCall(api, Number(selectedId), signal);
          if (signal.aborted) return false;
          setCalls((previous) =>
            mergeCalls(previous, [...result.calls, ...(detail ? [detail] : [])]),
          );
          setDevices(deviceList.devices);
          setSims(inventory.sims);
          if (initial.current) {
            setBefore(result.nextCursor);
            initial.current = false;
          }
          setError("");
          setLoaded(true);
          return true;
        } catch (e) {
          if (!signal.aborted)
            setError(
              e instanceof ApiError && e.status === 404
                ? "服务器尚未支持来电功能，或此记录不存在。"
                : errorText(e),
            );
          return false;
        }
      },
      [api, selectedId],
    ),
  );
  useEffect(() => {
    if (!selected || selected.viewedAt !== null) return;
    let active = true,
      running = false;
    const mark = () => {
      if (document.visibilityState !== "visible" || !navigator.onLine || running) return;
      running = true;
      void viewCall(api, selected.sequence)
        .then(() => {
          void dismissConfirmed("call", [selected.sequence]);
          if (active)
            setCalls((previous) =>
              previous.map((c) =>
                c.sequence === selected.sequence ? { ...c, viewedAt: Date.now() } : c,
              ),
            );
        })
        .catch((e) => {
          if (active) setError(errorText(e));
        })
        .finally(() => {
          running = false;
        });
    };
    mark();
    document.addEventListener("visibilitychange", mark);
    window.addEventListener("online", mark);
    return () => {
      active = false;
      document.removeEventListener("visibilitychange", mark);
      window.removeEventListener("online", mark);
    };
  }, [api, selected]);
  async function loadMore() {
    if (!abort.current || !before || busy) return;
    const signal = abort.current.signal;
    setBusy(true);
    try {
      const result = await listCalls(api, signal, before);
      if (signal.aborted) return;
      setCalls((previous) => mergeCalls(previous, result.calls));
      setBefore(result.nextCursor);
    } catch (e) {
      if (!signal.aborted) setError(errorText(e));
    } finally {
      setBusy(false);
    }
  }
  return {
    calls,
    devices,
    sims,
    error,
    loaded,
    before,
    filter,
    setFilter,
    busy,
    selectedId,
    selected,
    loadMore,
  };
}

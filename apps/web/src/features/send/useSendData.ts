import { useCallback, useEffect, useState } from "react";
import { errorText, type ApiClient } from "../../shared/api/client.ts";
import { useForegroundRefresh } from "../../shared/api/useForegroundRefresh.ts";
import { listDevices, type Device } from "../devices/api.ts";
import { listSims, type Sim } from "../sims/api.ts";
import { listCommands } from "./api.ts";
import type { Command } from "./model.ts";

type SendView = { devices: Device[]; sims: Sim[]; commands: Command[] };
export type SendData = ReturnType<typeof useSendData>;

export function useSendData(api: ApiClient, visible: boolean) {
  const [cached] = useState(() => api.views.get<SendView>("send"));
  const [data, setData] = useState(() => ({
    devices: cached?.devices ?? [],
    commands: cached?.commands ?? [],
  }));
  const [sims, setSims] = useState(
    () => api.views.get<{ sims: Sim[] }>("inbox")?.sims ?? cached?.sims ?? [],
  );
  const [loaded, setLoaded] = useState(!!cached);
  const [error, setError] = useState("");
  const [inventoryError, setInventoryError] = useState("");

  // Inventory stays available even when an old server cannot serve remote commands.
  const inventory = useForegroundRefresh(
    visible,
    useCallback(
      async (signal: AbortSignal) => {
        try {
          const result = await listSims(api, signal);
          if (signal.aborted) return false;
          setSims(result.sims);
          setInventoryError("");
          return true;
        } catch (e) {
          if (!signal.aborted) setInventoryError(errorText(e));
          return false;
        }
      },
      [api],
    ),
  );
  const outgoing = useForegroundRefresh(
    visible,
    useCallback(
      async (signal: AbortSignal) => {
        try {
          const [devices, commands] = await Promise.all([
            listDevices(api, signal),
            listCommands(api, signal),
          ]);
          if (signal.aborted) return false;
          setData({ devices: devices.devices, commands: commands.commands });
          setLoaded(true);
          setError("");
          return true;
        } catch (e) {
          if (!signal.aborted) setError(errorText(e));
          return false;
        }
      },
      [api],
    ),
  );
  useEffect(() => {
    if (loaded) api.views.set("send", { ...data, sims });
  }, [api, loaded, data, sims]);
  function accept(command: Command) {
    // An older in-flight list must not remove a newly acknowledged command.
    outgoing.cancel();
    setData((old) => ({
      ...old,
      commands: [command, ...old.commands.filter((c) => c.id !== command.id)].slice(0, 200),
    }));
  }
  return {
    ...data,
    sims,
    loaded,
    error,
    inventoryError,
    accept,
    refresh: outgoing.refresh,
    refreshInventory: inventory.refresh,
  };
}

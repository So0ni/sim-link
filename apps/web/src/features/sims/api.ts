import type { ApiClient } from "../../shared/api/client.ts";
import type { Sim } from "../../shared/api/contract.generated.ts";
export type { Sim };
export const listSims = (api: ApiClient, signal?: AbortSignal) =>
  api.request<{ sims: Sim[] }>("/sims", { signal });
export const updateSim = (api: ApiClient, id: string, name: string, phoneNumber: string) =>
  api.request(`/sims/${encodeURIComponent(id)}`, { method: "PATCH", body: { name, phoneNumber } });
export const simTitle = (sim: Sim) =>
  [sim.name, sim.phoneNumber].filter(Boolean).join(" · ") ||
  `${sim.carrier || "SIM"} · 卡槽 ${sim.slotIndex + 1}`;
export const mappingKey = (sim: Sim) => JSON.stringify([sim.deviceId, sim.simKey]);
export const linkHistory = (api: ApiClient, id: string, targetId: string | null) =>
  api.request(`/sims/${encodeURIComponent(id)}/history`, { method: "PATCH", body: { targetId } });

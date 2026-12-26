import { mappingKey, simTitle, type Sim } from "./api.ts";

// Associations only widen a view. They never change an event key, thread ID or reply destination.
export function simFilters(sims: Sim[], references: Map<string, string>) {
  const current = new Map<string, string>();
  const history = new Map<string, string>();
  const activeById = new Map(sims.filter((s) => s.state === "active").map((s) => [s.id, s]));
  const linked = new Map<string, string>();
  for (const sim of sims) {
    const key = mappingKey(sim);
    if (sim.state === "active") {
      current.set(key, simTitle(sim));
      continue;
    }
    const prefix =
      sim.state === "unknown" ? "状态未知" : sim.state === "detached" ? "已解绑" : "历史";
    history.set(key, `${prefix} · ${simTitle(sim)}`);
    const target = sim.historyTargetId && activeById.get(sim.historyTargetId);
    if (sim.state === "inactive" && target && target.deviceId === sim.deviceId)
      linked.set(key, mappingKey(target));
  }
  for (const [key, label] of references) {
    if (!current.has(key) && !history.has(key)) history.set(key, label);
  }
  const tabs = disambiguate(current);
  const other = disambiguate(history);
  return {
    tabs,
    other,
    labels: new Map([...tabs, ...other]),
    includes(selected: string, key: string) {
      return (
        selected === "all" ||
        selected === key ||
        linked.get(key) === selected ||
        (selected === "history" && history.has(key))
      );
    },
  };
}

function disambiguate(entries: Map<string, string>): [string, string][] {
  const counts = new Map<string, number>();
  for (const label of entries.values()) counts.set(label, (counts.get(label) ?? 0) + 1);
  return [...entries].map(([key, label]) => {
    if (counts.get(label) === 1) return [key, label];
    const [device, mapping] = JSON.parse(key) as [string, string | number | null];
    return [key, `${label} · ${device.slice(0, 8)}/${String(mapping).slice(-4)}`];
  });
}

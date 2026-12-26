import { simTitle } from "../sims/api.ts";
import type { SendData } from "./useSendData.ts";
import { sendEligibility } from "./model.ts";

export function SimSelector({
  outgoing,
  simId,
  select,
  disabled,
}: {
  outgoing: SendData;
  simId: string;
  select: (id: string) => void;
  disabled: boolean;
}) {
  const { devices, sims, loaded } = outgoing;
  const { selected, enabled } = sendEligibility(simId, sims, devices);
  const available = sims.filter((s) => s.state === "active");
  const loadError = outgoing.error || outgoing.inventoryError;
  return (
    <>
      <label>
        发送 SIM
        <select value={simId} disabled={disabled} onChange={(e) => select(e.target.value)}>
          <option value="">请选择发送卡</option>
          {simId && selected?.state !== "active" && (
            <option disabled value={simId}>
              {selected ? simTitle(selected) : "原 SIM"}（不可用）
            </option>
          )}
          {available.map((s) => (
            <option value={s.id} key={s.id}>
              {simTitle(s)} · {devices.find((d) => d.id === s.deviceId)?.name ?? "原设备"}
              {(s.name || s.phoneNumber) && ` · 卡槽 ${s.slotIndex + 1}`}
            </option>
          ))}
        </select>
      </label>
      {!loadError && !disabled && !enabled && (simId || !available.length) && (
        <p className="field-help send-condition">
          {!loaded ? (
            "正在确认发送条件…"
          ) : !available.length ? (
            <>
              暂无可选 SIM，请先<a href="#/devices">检查设备</a>。
            </>
          ) : !selected ? (
            "原 SIM 已不可用，请重新选卡。"
          ) : selected.state !== "active" ? (
            "这张 SIM 当前不可用，请检查设备或换卡。"
          ) : (
            "发送尚不可用，请在 Android 的「短信与 SIM 权限」中授权并启用远程发送。"
          )}
        </p>
      )}
    </>
  );
}

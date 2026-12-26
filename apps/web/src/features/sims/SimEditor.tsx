import { useState } from "react";
import { ApiError, errorText, type ApiClient } from "../../shared/api/client.ts";
import { linkHistory, simTitle, updateSim, type Sim } from "./api.ts";

type EditorProps = { sim: Sim; api: ApiClient; saved: () => void; targets?: Sim[] };

export function SimEditor({ sim, api, saved, targets }: EditorProps) {
  const [editing, setEditing] = useState(false);
  const [name, setName] = useState(sim.name);
  const [phone, setPhone] = useState(sim.phoneNumber);
  const [busy, setBusy] = useState(false);
  const [error, setError] = useState("");
  return (
    <div className="sim-editor">
      <div className="sim-summary">
        <span className="sim-slot">卡槽 {sim.slotIndex + 1}</span>
        <div className="sim-identity">
          <strong>{sim.name || sim.carrier || "未命名 SIM"}</strong>
          <p>
            {[sim.phoneNumber, sim.name ? sim.carrier : ""].filter(Boolean).join(" · ") ||
              "未填写号码"}
          </p>
          {sim.state !== "active" && (
            <span className="sim-state">
              {sim.state === "inactive"
                ? `订阅 ${sim.subscriptionId} · 上次识别 ${new Date(sim.reportedAt).toLocaleDateString()} · ${sim.simKey.slice(-4)}`
                : sim.state === "detached"
                  ? "设备已解绑"
                  : "状态未知"}
            </span>
          )}
        </div>
        {!editing && (
          <button
            className="sim-edit-button"
            aria-label={`编辑卡槽 ${sim.slotIndex + 1} 的名称与号码`}
            onClick={() => {
              setName(sim.name);
              setPhone(sim.phoneNumber);
              setError("");
              setEditing(true);
            }}
          >
            编辑
          </button>
        )}
      </div>
      {editing ? (
        <form
          className="live-form"
          onSubmit={async (e) => {
            e.preventDefault();
            const normalized = phone.replace(/[ ()-]/g, "");
            if (normalized && !/^\+?[0-9]{6,20}$/.test(normalized)) {
              setError("号码需为 6–20 位数字，可带 +、空格、括号或连字符。");
              return;
            }
            setBusy(true);
            setError("");
            try {
              await updateSim(api, sim.id, name, phone);
              setEditing(false);
              saved();
            } catch (err) {
              setError(errorText(err));
            } finally {
              setBusy(false);
            }
          }}
        >
          <label htmlFor={`sim-name-${sim.id}`}>备注名</label>
          <input
            id={`sim-name-${sim.id}`}
            maxLength={40}
            value={name}
            placeholder="例如：备用卡"
            disabled={busy}
            onChange={(e) => setName(e.target.value)}
          />
          <label htmlFor={`sim-phone-${sim.id}`}>这张卡的电话号码（可选）</label>
          <input
            id={`sim-phone-${sim.id}`}
            type="tel"
            autoComplete="off"
            maxLength={32}
            value={phone}
            placeholder="建议包含国家或地区代码"
            disabled={busy}
            onChange={(e) => setPhone(e.target.value)}
          />
          <p className="field-help">
            号码用于区分卡片，未经运营商验证。也可在 Android 的「设置 → SIM 卡」中读取并确认。
          </p>
          <div className="sim-actions">
            <button type="submit" className="primary" disabled={busy}>
              {busy ? "保存中…" : "保存"}
            </button>
            <button
              type="button"
              disabled={busy}
              onClick={() => {
                setEditing(false);
                setError("");
              }}
            >
              取消
            </button>
          </div>
          {error && (
            <p className="live-error" role="alert">
              {error}
            </p>
          )}
        </form>
      ) : (
        targets &&
        sim.state === "inactive" && (
          <HistoryLink
            key={sim.historyTargetId ?? "none"}
            sim={sim}
            targets={targets}
            api={api}
            saved={saved}
          />
        )
      )}
    </div>
  );
}

function HistoryLink({ sim, targets = [], api, saved }: EditorProps) {
  const previous = sim.historyTargetId ?? "";
  const [target, setTarget] = useState(previous);
  const [busy, setBusy] = useState(false);
  const [error, setError] = useState("");
  if (sim.historyTargetId === undefined)
    return <p className="field-help">升级服务器后可关联历史记录。</p>;
  if (!targets.length && !previous)
    return <p className="field-help">等待手机上报在用 SIM 后可关联。</p>;
  const missing = target && !targets.some((s) => s.id === target);
  async function save(next: string) {
    setBusy(true);
    setError("");
    try {
      await linkHistory(api, sim.id, next || null);
      saved();
    } catch (err) {
      setError(
        err instanceof ApiError && err.status === 409
          ? "卡片状态已变化，请刷新后重新选择。"
          : errorText(err),
      );
    } finally {
      setBusy(false);
    }
  }
  return (
    <>
      <div className="history-link">
        <select
          aria-label={`关联历史记录 ${sim.simKey.slice(-4)} 到当前卡`}
          disabled={busy}
          value={target}
          onChange={(e) => {
            setTarget(e.target.value);
            setError("");
          }}
        >
          <option value="">不关联</option>
          {missing && (
            <option disabled value={target}>
              原关联卡暂不可用
            </option>
          )}
          {targets.map((s) => (
            <option key={s.id} value={s.id}>
              {simTitle(s)}
              {(s.name || s.phoneNumber) && ` · 卡槽 ${s.slotIndex + 1}`}
              {s.phoneNumber && s.phoneNumber === sim.phoneNumber ? "（号码相同）" : ""}
            </option>
          ))}
        </select>
        {previous && target === previous ? (
          <button disabled={busy} onClick={() => void save("")}>
            取消关联
          </button>
        ) : (
          <button
            disabled={busy || target === previous || !!missing}
            onClick={() => void save(target)}
          >
            {busy
              ? "保存中…"
              : !target && previous
                ? "取消关联"
                : previous
                  ? "更改关联"
                  : "确认关联"}
          </button>
        )}
      </div>
      {error && (
        <p className="live-error" role="alert">
          {error}
        </p>
      )}
    </>
  );
}

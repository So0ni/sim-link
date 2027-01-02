import { listCallStatus, type CallStatus } from "../calls/api.ts";
import { ApiError } from "../../shared/api/client.ts";
import { DeviceCard } from "./DeviceCard.tsx";
import { RefreshButton } from "../../shared/ui/RefreshButton.tsx";
import { PageHeader } from "../../shared/ui/PageBrand.tsx";
import { listSims, type Sim } from "../sims/api.ts";
import { useCallback, useEffect, useRef, useState } from "react";
import { QRCodeSVG } from "qrcode.react";
import { pairingPayload } from "./pairing.ts";
import { errorText, type ApiClient } from "../../shared/api/client.ts";
import {
  listDevices,
  createRecoveryPairing,
  listRecoverableDevices,
  createPairing,
  revokeDevice,
  type Device,
  type Pairing,
} from "./api.ts";
export function DevicesPage({ api }: { api: ApiClient }) {
  const cached = api.views.get<{
    sims: Sim[];
    devices: Device[];
    recoverable: Pick<Device, "id" | "name">[];
    updatedAt: number;
  }>("devices");
  const [sims, setSims] = useState<Sim[]>(cached?.sims ?? []);
  const [recoverable, setRecoverable] = useState<Pick<Device, "id" | "name">[]>(
    cached?.recoverable ?? [],
  );
  const [adding, setAdding] = useState(false);
  const pairingPanel = useRef<HTMLDetailsElement>(null);
  const [pairingTarget, setPairingTarget] = useState("");
  const [devices, setDevices] = useState<Device[]>(cached?.devices ?? []);
  const [pairing, setPairing] = useState<Pairing | null>(null);
  useEffect(() => {
    if (pairing)
      pairingPanel.current?.scrollIntoView({
        behavior: matchMedia("(prefers-reduced-motion: reduce)").matches ? "instant" : "smooth",
        block: "start",
      });
  }, [pairing]);
  const [callsLoaded, setCallsLoaded] = useState(false);
  const [calls, setCalls] = useState<CallStatus[]>([]);
  const [callError, setCallError] = useState("");
  const [error, setError] = useState("");
  const [busy, setBusy] = useState(false);
  const [loading, setLoading] = useState(true);
  const [reload, setReload] = useState(0);
  const [updatedAt, setUpdatedAt] = useState<number | null>(cached?.updatedAt ?? null);
  const active = useRef<AbortController | null>(null);
  const pending = useRef<Promise<void> | null>(null);
  const refresh = useCallback((): Promise<void> => {
    if (pending.current) return pending.current;
    const controller = new AbortController();
    active.current = controller;
    setLoading(true);
    const task = Promise.all([
      listDevices(api, controller.signal),
      listSims(api, controller.signal),
      listRecoverableDevices(api, controller.signal),
      listCallStatus(api, controller.signal)
        .then((result) => ({ devices: result.devices, error: "" }))
        .catch((err) => ({
          devices: [] as CallStatus[],
          error:
            err instanceof ApiError && err.status === 404
              ? "服务器尚未支持来电状态，请升级服务端。"
              : "来电状态获取失败，请刷新重试。",
        })),
    ])
      .then(([result, inventory, retired, callStatus]) => {
        if (controller.signal.aborted) return;
        setCalls(callStatus.devices);
        setCallError(callStatus.error);
        setCallsLoaded(true);
        const stamp = Date.now();
        setDevices(result.devices);
        setSims(inventory.sims);
        setRecoverable(retired.devices);
        setUpdatedAt(stamp);
        setError("");
        api.views.set("devices", {
          devices: result.devices,
          sims: inventory.sims,
          recoverable: retired.devices,
          updatedAt: stamp,
        });
      })
      .catch((err) => {
        if (!controller.signal.aborted) setError(errorText(err));
      })
      .finally(() => {
        if (active.current === controller) {
          active.current = null;
          if (!controller.signal.aborted) setLoading(false);
        }
        if (pending.current === task) pending.current = null;
      });
    pending.current = task;
    return task;
  }, [api]);
  useEffect(() => {
    void refresh();
    return () => {
      active.current?.abort();
      active.current = null;
      pending.current = null;
    };
  }, [refresh, reload]);
  useEffect(() => {
    const wake = () => {
      if (document.visibilityState === "visible" && navigator.onLine) void refresh();
    };
    const timer = setInterval(wake, 30000);
    document.addEventListener("visibilitychange", wake);
    window.addEventListener("online", wake);
    return () => {
      clearInterval(timer);
      document.removeEventListener("visibilitychange", wake);
      window.removeEventListener("online", wake);
    };
  }, [refresh]);
  useEffect(() => {
    if (!pairing) return;
    const timer = setTimeout(() => setPairing(null), Math.max(0, pairing.expiresAt - Date.now()));
    return () => clearTimeout(timer);
  }, [pairing]);
  async function recover(device: Pick<Device, "id" | "name">) {
    if (
      !window.confirm(
        `为“${device.name}”恢复绑定？请仅让原安装扫描。配对成功后将替换旧凭证，保留设备、SIM 名称和短信记录。`,
      )
    )
      return;
    setBusy(true);
    setError("");
    setPairing(null);
    try {
      setPairing(await createRecoveryPairing(api, device.id));
      setPairingTarget(device.name);
      setAdding(true);
    } catch (err) {
      setError(errorText(err));
    } finally {
      setBusy(false);
    }
  }
  return (
    <main className="main live-page devices-page">
      <PageHeader title="设备" action={<RefreshButton label="刷新设备" onRefresh={refresh} />} />
      <section className="paired-devices" aria-label="已配对设备">
        <div className="paired-heading">
          <h2>已配对 · {devices.length} 台</h2>
          {updatedAt && (
            <span className="refresh-time">
              {new Date(updatedAt).toLocaleTimeString("zh-CN", { hourCycle: "h23" })} 更新
            </span>
          )}
        </div>
        {loading && !updatedAt ? (
          <p className="field-help">正在加载…</p>
        ) : (
          !devices.length &&
          !error && (
            <div className="device-start">
              <h3>连接 Android 网关</h3>
              <p>在留守手机上打开 SIMLink Gateway 扫码。</p>
              <button
                className="primary"
                onClick={() => {
                  setAdding(true);
                  requestAnimationFrame(() =>
                    pairingPanel.current?.querySelector("button")?.focus(),
                  );
                }}
              >
                添加设备
              </button>
            </div>
          )
        )}
        {devices.map((device) => (
          <DeviceCard
            key={device.id}
            device={device}
            calls={calls.find((c) => c.deviceId === device.id)}
            callError={callError}
            callLoading={!callsLoaded}
            sims={sims.filter((s) => s.deviceId === device.id)}
            api={api}
            busy={busy}
            saved={() => setReload((v) => v + 1)}
            recover={() => void recover(device)}
            revoke={async () => {
              if (
                !window.confirm(
                  `解除“${device.name}”的配对并移除设备条目？凭证立即失效，已保存短信保留。`,
                )
              )
                return;
              setBusy(true);
              setError("");
              try {
                await revokeDevice(api, device.id);
                setReload((v) => v + 1);
              } catch (err) {
                setError(errorText(err));
              } finally {
                setBusy(false);
              }
            }}
          />
        ))}
      </section>
      <details
        ref={pairingPanel}
        className="live-card device-add"
        open={adding}
        onToggle={(e) => {
          setAdding(e.currentTarget.open);
          if (!e.currentTarget.open) setPairing(null);
        }}
      >
        <summary>{pairing && pairingTarget ? "恢复绑定" : "添加设备"}</summary>
        <p className="field-help">
          {pairing
            ? "用网关扫描二维码，并核对服务器地址。"
            : "用网关「服务器与同步」扫码配对，二维码 5 分钟内有效。"}
        </p>
        {!pairing && (
          <button
            className="primary"
            disabled={busy}
            onClick={async () => {
              setBusy(true);
              setError("");
              try {
                setPairingTarget("");
                setPairing(await createPairing(api));
              } catch (err) {
                setError(errorText(err));
              } finally {
                setBusy(false);
              }
            }}
          >
            {busy ? "正在处理…" : "生成配对二维码"}
          </button>
        )}
        {pairing && (
          <div className="live-form">
            {pairingTarget && <p role="status">恢复绑定：{pairingTarget} · 扫描成功后旧凭证失效</p>}
            <div className="pairing-qr" role="img" aria-label="一次性设备配对二维码">
              <QRCodeSVG value={pairingPayload(pairing)} size={256} level="M" marginSize={4} />
            </div>
            <p className="field-help pairing-expiry">
              {new Date(pairing.expiresAt).toLocaleTimeString()} 失效 · 仅限一次，请勿分享
            </p>
            <details className="manual-pairing">
              <summary>手动输入配对码</summary>
              <div className="live-form">
                <label htmlFor="pair-server">服务器地址</label>
                <input
                  id="pair-server"
                  readOnly
                  value={pairing.server}
                  onFocus={(e) => e.target.select()}
                />
                <label htmlFor="pair-token">一次性配对凭证</label>
                <textarea
                  id="pair-token"
                  readOnly
                  value={pairing.pairingToken}
                  onFocus={(e) => e.target.select()}
                />
              </div>
            </details>
            <button onClick={() => setPairing(null)}>隐藏凭证</button>
          </div>
        )}
      </details>
      {recoverable.length > 0 && (
        <details className="live-card">
          <summary>恢复已解除配对的设备</summary>
          <p className="field-help">仅限原网关恢复绑定。解绑期间无访问权限。</p>
          {recoverable.map((device) => (
            <div className="live-device" key={device.id}>
              <span>
                {device.name} · {device.id.slice(0, 8)}
              </span>
              <button disabled={busy} onClick={() => void recover(device)}>
                恢复绑定二维码
              </button>
            </div>
          ))}
        </details>
      )}
      {error && (
        <p className="live-error" role="alert">
          {error}
        </p>
      )}
    </main>
  );
}

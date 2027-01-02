import { DownloadSimple } from "@phosphor-icons/react";
import { RefreshButton } from "../shared/ui/RefreshButton.tsx";
import { useState, useSyncExternalStore } from "react";
import { pwa } from "./controller.ts";
export function PwaUpdateNotice() {
  const state = useSyncExternalStore(pwa.subscribe, pwa.snapshot);
  const [deferred, setDeferred] = useState(false);
  if (!state.update || deferred) return null;
  return (
    <aside className="pwa-update" aria-label="应用更新" role="status">
      <strong>新版本已准备好</strong>
      <p>更新将刷新已打开的 SIMLink 页面，未提交草稿会丢失。请先处理尚未确认的发送请求。</p>
      <div>
        <button className="primary" onClick={() => pwa.activate()}>
          更新并刷新
        </button>
        <button onClick={() => setDeferred(true)}>稍后</button>
      </div>
    </aside>
  );
}
export function PwaSettings() {
  const state = useSyncExternalStore(pwa.subscribe, pwa.snapshot);
  return (
    <section className="live-card">
      <div className="live-section-heading">
        <h2>
          <DownloadSimple size={22} aria-hidden />
          安装与更新
        </h2>
        <RefreshButton label="检查更新" onRefresh={() => pwa.check()} />
      </div>
      <div className="setting-state">
        <span>{state.installed ? "独立窗口" : "浏览器"}</span>
        <span className="muted">
          {state.update ? "有可用更新" : state.ready ? "离线界面就绪" : "离线界面未就绪"}
        </span>
      </div>
      {!state.installed && (
        <>
          {state.installable && (
            <button className="primary" onClick={() => void pwa.install()}>
              安装 SIMLink
            </button>
          )}
          <details>
            <summary>如何添加到主屏幕</summary>
            <p>iPhone 在 Safari 选择「分享 → 添加到主屏幕」，如有「作为网页 App 打开」请启用。</p>
            <p className="field-help">其他浏览器可在菜单中安装。首次打开可能需要重新登录。</p>
          </details>
        </>
      )}
      {state.update && (
        <>
          <p className="field-help">更新会清除未提交草稿，请先核对待确认的发件。</p>
          <button className="primary" onClick={() => pwa.activate()}>
            更新并刷新
          </button>
        </>
      )}
      {state.error && (
        <p role="alert" className="live-error">
          {state.error}
        </p>
      )}
    </section>
  );
}

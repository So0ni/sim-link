import { useNotificationCleanup } from "../pwa/useNotificationCleanup.ts";
import { CallsPage } from "../features/calls/CallsPage.tsx";
import { useBadge } from "../pwa/useBadge.ts";
import { SessionSettings } from "../features/auth/SessionSettings.tsx";
import { PushSettings } from "../features/push/PushSettings.tsx";
import { Brand, PageHeader } from "../shared/ui/PageBrand.tsx";
import { VIEW_CACHE_KEY } from "../shared/api/viewCache.ts";
import { useEffect, useState, useSyncExternalStore } from "react";
import { ShieldCheck, Phone, EnvelopeSimple, HardDrives, GearSix } from "@phosphor-icons/react";
import { ApiClient, errorText } from "../shared/api/client.ts";
import { SessionController } from "../features/auth/session.ts";
import { PwaSettings } from "../pwa/PwaControls.tsx";
import { LoginPage } from "../features/auth/LoginPage.tsx";
import { Messaging } from "./Messaging.tsx";
import { DevicesPage } from "../features/devices/DevicesPage.tsx";

function useRoute() {
  const [path, setPath] = useState(location.hash.slice(1) || "/inbox");
  useEffect(() => {
    const changed = () => setPath(location.hash.slice(1) || "/inbox");
    window.addEventListener("hashchange", changed);
    return () => window.removeEventListener("hashchange", changed);
  }, []);
  return [
    path,
    (next: string) => {
      location.hash = next;
    },
  ] as const;
}
export function App() {
  const [auth] = useState(() => new SessionController(new ApiClient()));
  const state = useSyncExternalStore(auth.subscribe, auth.snapshot);
  useNotificationCleanup(auth.api, state.status === "ready" ? state.session.id : undefined);
  useBadge(auth.api, state.status === "ready" ? state.session.id : undefined);
  const [path, go] = useRoute();
  useEffect(() => {
    const viewport = window.visualViewport;
    const sync = () => {
      const style = document.documentElement.style;
      if (viewport && viewport.scale === 1) {
        style.setProperty("--conversation-height", `${viewport.height}px`);
        style.setProperty("--conversation-top", `${viewport.offsetTop}px`);
      } else {
        style.removeProperty("--conversation-height");
        style.removeProperty("--conversation-top");
      }
    };
    sync();
    viewport?.addEventListener("resize", sync);
    viewport?.addEventListener("scroll", sync);
    return () => {
      viewport?.removeEventListener("resize", sync);
      viewport?.removeEventListener("scroll", sync);
      document.documentElement.style.removeProperty("--conversation-height");
      document.documentElement.style.removeProperty("--conversation-top");
    };
  }, []);
  const [error, setError] = useState("");
  const [busy, setBusy] = useState(false);
  useEffect(() => {
    void auth.restore();
    const cleared = (event: StorageEvent) => {
      if (event.key === VIEW_CACHE_KEY && event.newValue === null) auth.invalidate();
    };
    window.addEventListener("storage", cleared);
    const visible = () => {
      if (document.visibilityState === "visible" && auth.snapshot().status !== "guest")
        void auth.restore();
    };
    document.addEventListener("visibilitychange", visible);
    window.addEventListener("online", visible);
    return () => {
      window.removeEventListener("storage", cleared);
      document.removeEventListener("visibilitychange", visible);
      window.removeEventListener("online", visible);
    };
  }, [auth]);
  if (state.status === "guest") return <LoginPage auth={auth} />;
  if (state.status !== "ready")
    return (
      <main className="auth-screen">
        <div className="auth-card">
          <div className="wordmark">
            <Brand />
          </div>
          {state.status === "unavailable" && (
            <>
              <h1>暂时无法连接服务器</h1>
              <p role="status">已保留登录凭证，联网后可重试。</p>
            </>
          )}
          {state.status === "restoring" && (
            <div className="startup-placeholder" aria-label="正在打开 SIMLink" role="status" />
          )}
          {state.status === "unavailable" && (
            <button className="primary" onClick={() => void auth.restore()}>
              重试连接
            </button>
          )}
        </div>
      </main>
    );
  const page = path.startsWith("/calls")
    ? "calls"
    : path.startsWith("/send")
      ? "send"
      : path.startsWith("/devices")
        ? "devices"
        : path.startsWith("/settings")
          ? "settings"
          : "inbox";
  let selected: string | null = null;
  if (path.startsWith("/inbox/")) {
    try {
      selected = decodeURIComponent(path.slice("/inbox/".length));
    } catch {
      /* Invalid deep link renders the list. */
    }
  }
  const links = [
    ["inbox", "短信", EnvelopeSimple],
    ["calls", "来电", Phone],
    ["devices", "设备", HardDrives],
    ["settings", "设置", GearSix],
  ] as const;
  const currentPage = page === "send" ? "inbox" : page;
  const nav = links.map(([id, label, Icon]) => (
    <a
      key={id}
      className={currentPage === id ? "active" : ""}
      aria-label={label}
      href={`#/${id}`}
      aria-current={currentPage === id ? "page" : undefined}
    >
      <Icon size={24} weight={currentPage === id ? "fill" : "regular"} aria-hidden />
      <span>{label}</span>
    </a>
  ));
  return (
    <div
      className={`app-shell live-shell ${page === "inbox" && selected ? "conversation-open" : ""}`}
      key={state.session.id}
    >
      <aside className="sidebar">
        <a href="#/inbox" aria-label="SIMLink" className="wordmark">
          <Brand />
        </a>
        <nav aria-label="主导航">{nav}</nav>
        <div className="sidebar-bottom">
          <span className="host">{location.host}</span>
        </div>
      </aside>
      <Messaging api={auth.api} path={path} page={page} selected={selected} go={go} />
      {page === "calls" && <CallsPage api={auth.api} path={path} />}
      {page === "devices" && <DevicesPage api={auth.api} />}
      {page === "settings" && (
        <main className="main live-page settings-page">
          <PageHeader title="设置" />
          <div className="settings-grid">
            <div className="settings-column">
              <PushSettings api={auth.api} />
              <PwaSettings />
            </div>
            <div className="settings-column">
              <SessionSettings api={auth.api} />
              <section className="live-card account-controls">
                <h2>
                  <ShieldCheck size={22} aria-hidden />
                  登录与数据
                </h2>
                <p className="field-help">退出将清除此浏览器缓存的短信、设备和发件记录。</p>
                <button
                  className="secondary logout-button"
                  disabled={busy}
                  onClick={async () => {
                    setBusy(true);
                    setError("");
                    try {
                      await auth.logout();
                      go("/inbox");
                    } catch (err) {
                      setError(errorText(err));
                    } finally {
                      setBusy(false);
                    }
                  }}
                >
                  退出登录
                </button>
                {error && (
                  <p role="alert" className="error">
                    {error}
                  </p>
                )}
              </section>
            </div>
          </div>
        </main>
      )}
      <nav
        className="bottom-nav"
        aria-label="移动导航"
        onContextMenu={(event) => event.preventDefault()}
      >
        {nav}
      </nav>
    </div>
  );
}

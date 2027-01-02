import { useState } from "react";
import { ApiError, errorText, type ApiClient } from "../../shared/api/client.ts";
import { CopyButton } from "../../shared/ui/ListTools.tsx";
import { ConversationTime } from "../../shared/ui/ConversationTime.tsx";
import { RefreshButton } from "../../shared/ui/RefreshButton.tsx";
import { simTitle, type Sim } from "../sims/api.ts";
import { stateLabel, reasonLabel, type Command } from "./model.ts";
import { cancelCommand } from "./api.ts";
export function CommandCard({
  command: c,
  api,
  refresh,
  compact = false,
  now = Date.now(),
}: {
  command: Command;
  api: ApiClient;
  refresh: () => void;
  compact?: boolean;
  now?: number;
}) {
  const [error, setError] = useState("");
  const [busy, setBusy] = useState(false);
  return (
    <article
      data-message-id={`out:${c.id}`}
      className={compact ? "message outgoing command-card chat-command" : "live-card command-card"}
    >
      {!compact && <strong>{c.recipient}</strong>}
      <p className={compact ? "bubble" : "command-body"}>{c.body}</p>
      <div className="message-meta">
        <ConversationTime at={c.createdAt} now={now} detail clockOnly={compact} />
        <CopyButton compact value={c.body} label="复制发件正文" />
      </div>
      <details className="command-details">
        <summary>
          <span className="send-state" data-state={c.state} role="status">
            {stateLabel[c.state] ?? c.state}
          </span>
          <span className="command-expand">详情</span>
        </summary>
        <p className="field-help">
          提交：{new Date(c.createdAt).toLocaleString()} · 有效至{" "}
          {new Date(c.expiresAt).toLocaleTimeString()}
        </p>
        {c.claimedAt && (
          <p className="field-help">手机领取：{new Date(c.claimedAt).toLocaleString()}</p>
        )}
        {c.parts.length > 0 && (
          <details>
            <summary>分段结果（{c.parts.length} 段）</summary>
            <ol>
              {c.parts.map((result, i) => (
                <li key={i}>
                  {result === null
                    ? "尚未确认"
                    : result === -1
                      ? "系统已发送"
                      : `系统失败（代码 ${result}）`}
                </li>
              ))}
            </ol>
          </details>
        )}
        {["unknown", "partial"].includes(c.state) && (
          <p className="field-help">请先向收件人核对，系统不会自动重发。</p>
        )}
      </details>
      {c.reason && <p className="field-help">{reasonLabel[c.reason] ?? "请检查手机状态"}</p>}
      {c.state === "pending" && (
        <button
          className="secondary command-cancel"
          disabled={busy}
          onClick={async () => {
            setBusy(true);
            setError("");
            try {
              await cancelCommand(api, c.id);
              refresh();
            } catch (e) {
              setError(
                e instanceof ApiError && e.status === 409
                  ? "手机已领取或任务已结束，无法取消。请刷新状态。"
                  : errorText(e),
              );
              refresh();
            } finally {
              setBusy(false);
            }
          }}
        >
          取消待发任务
        </button>
      )}
      {error && (
        <p role="alert" className="error">
          {error}
        </p>
      )}
    </article>
  );
}
export function CommandHistory({
  api,
  commands,
  refresh,
  sims,
}: {
  api: ApiClient;
  commands: Command[];
  refresh: () => Promise<unknown>;
  sims: Sim[];
}) {
  return (
    <section className="send-history" aria-label="发件记录">
      <div className="send-history-heading">
        <h2>发件记录</h2>
        <RefreshButton label="刷新发件状态" onRefresh={refresh} />
      </div>
      {commands.length === 0 && <p className="field-help">暂无发件记录</p>}
      {commands.map((c) => (
        <div key={c.id}>
          <p className="field-help">
            发送 SIM：
            {sims.find((s) => s.id === c.simId)
              ? simTitle(sims.find((s) => s.id === c.simId)!)
              : "原 SIM（已不可用）"}
          </p>
          <CommandCard command={c} api={api} refresh={refresh} />
        </div>
      ))}
      {commands.length >= 200 && <p className="field-help">最近 200 条发件</p>}
    </section>
  );
}

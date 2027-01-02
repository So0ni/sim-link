import { SimSelector } from "./SimSelector.tsx";
import { BackLink } from "../../shared/ui/BackLink.tsx";
import { PageHeader } from "../../shared/ui/PageBrand.tsx";
import { useLayoutEffect, useRef } from "react";
import type { ApiClient } from "../../shared/api/client.ts";
import { simTitle } from "../sims/api.ts";
import { sendEligibility, recipientNumber, type Command } from "./model.ts";
import { CommandHistory } from "./CommandCard.tsx";
import { useSendDraft } from "./useSendDraft.ts";
import type { SendData } from "./useSendData.ts";

export function SendPage({
  api,
  path,
  visible,
  onSent,
  outgoing,
}: {
  api: ApiClient;
  path: string;
  visible: boolean;
  onSent: (command: Command) => void;
  outgoing: SendData;
}) {
  const { sims, devices, commands, refresh } = outgoing;
  const loadError = outgoing.error || outgoing.inventoryError;
  const { submission, draft, simId, recipient, setRecipient, select, sent } = useSendDraft(
    path,
    visible,
  );
  const { busy, attempt, error, body } = draft;
  const numberField = useRef<HTMLInputElement>(null);
  const messageField = useRef<HTMLTextAreaElement>(null);
  const mounted = useRef(false);
  useLayoutEffect(() => {
    mounted.current = true;
    return () => {
      mounted.current = false;
    };
  }, []);
  const { selected, enabled, recent } = sendEligibility(simId, sims, devices);
  async function submit() {
    if (busy || (!attempt && !enabled)) return;
    const normalized = recipientNumber(recipient);
    if (!attempt && !normalized) {
      submission.invalid("请输入带国家区号的完整号码，例如 +1 202 555 0100。");
      numberField.current?.focus();
      return;
    }
    if (!attempt && !body.trim()) {
      submission.invalid("请填写短信正文。");
      messageField.current?.focus();
      return;
    }
    const command = await submission.submit(
      api,
      normalized && enabled ? { simId, recipient: normalized } : undefined,
    );
    if (command && mounted.current) {
      sent();
      onSent(command);
    }
  }
  return (
    <main className="main live-page send-page" hidden={!visible}>
      <div className="send-content">
        <div>
          <PageHeader title="新建短信" action={<BackLink href="#/inbox">返回短信</BackLink>} />
        </div>
        <section className="live-card compose-fields" aria-label="新建短信">
          <SimSelector
            outgoing={outgoing}
            simId={simId}
            select={select}
            disabled={busy || !!attempt}
          />
          <label>
            收件号码
            <input
              ref={numberField}
              type="tel"
              autoComplete="off"
              value={recipient}
              placeholder="+1 202 555 0100"
              disabled={busy || !!attempt}
              onChange={(e) => setRecipient(e.target.value)}
            />
          </label>
          <label>
            <span className="compose-label">
              短信正文{" "}
              <span className="field-help" aria-hidden="true">
                {body.length} / 1600
              </span>
            </span>
            <textarea
              ref={messageField}
              placeholder="输入短信内容"
              value={body}
              maxLength={1600}
              rows={4}
              aria-label="短信正文"
              aria-describedby="send-cost"
              disabled={busy || !!attempt}
              onChange={(e) => submission.edit(e.target.value)}
            />
          </label>
          <p id="send-cost" className="field-help">
            短信可能分段收费。{enabled && "网关可能要求确认。"}
          </p>
          {enabled && !recent && <p className="field-help">网关近期未检查发件，提交后将排队。</p>}
          {loadError && (
            <p role="alert" className="error">
              {loadError} 已有记录保留。
            </p>
          )}
          <div className="send-actions">
            {enabled && <p className="field-help send-queue-help">网关 1 小时未领取会自动取消。</p>}
            <button
              className="primary send-submit"
              type="button"
              disabled={busy || (!attempt && !enabled)}
              onClick={() => void submit()}
            >
              {busy
                ? "正在处理…"
                : attempt
                  ? "核对并继续原请求"
                  : selected
                    ? `使用 ${simTitle(selected)} 发送`
                    : "发送短信"}
            </button>
          </div>
          {error && (
            <p className="error" role="alert">
              {error}
            </p>
          )}
        </section>
        <CommandHistory api={api} commands={commands} sims={sims} refresh={refresh} />
      </div>
    </main>
  );
}

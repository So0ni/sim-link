import { useLayoutEffect, useSyncExternalStore, useRef } from "react";
import { ArrowUp, ArrowsClockwise } from "@phosphor-icons/react";
import type { ApiClient } from "../../shared/api/client.ts";
import type { Sim } from "../sims/api.ts";
import type { Device } from "../devices/api.ts";
import { recipientNumber, type Command } from "./model.ts";
import type { Submission } from "./submission.ts";
export function ConversationComposer({
  api,
  submission,
  sim,
  device,
  sender,
  onSent,
}: {
  api: ApiClient;
  submission: Submission;
  sim: Sim | undefined;
  device: Device | undefined;
  sender: string;
  onSent: (c: Command) => void;
}) {
  const draft = useSyncExternalStore(submission.subscribe, submission.snapshot);
  const input = useRef<HTMLTextAreaElement>(null);
  const recipient = recipientNumber(sender);
  const reason =
    device && device.sendCapability !== 1
      ? "未开启发送"
      : !recipient
        ? "此发件人不支持回复"
        : !sim
          ? "无法关联原 SIM，不能回复"
          : sim.state !== "active"
            ? "原 SIM 当前不可用"
            : !device
              ? "正在确认发送状态"
              : "";
  useLayoutEffect(() => {
    if (input.current) {
      input.current.style.height = "auto";
      input.current.style.height = Math.min(input.current.scrollHeight, 128) + "px";
    }
  }, [draft.body, reason]);
  async function submit() {
    if (draft.busy || (!draft.attempt && (reason || !draft.body.trim()))) return;
    const command = await submission.submit(
      api,
      sim && recipient && !reason ? { simId: sim.id, recipient } : undefined,
    );
    if (command) onSent(command);
  }
  if (reason && !draft.attempt && !draft.error)
    return (
      <div className="conversation-composer composer-unavailable">
        <p className="composer-help">{reason}</p>
      </div>
    );
  return (
    <form
      className="conversation-composer"
      onSubmit={(e) => {
        e.preventDefault();
        void submit();
      }}
      aria-label="回复此会话"
    >
      {draft.error && (
        <p role="alert" className="live-error">
          {draft.error}
        </p>
      )}
      <div className="composer-row">
        <textarea
          ref={input}
          aria-label="短信正文"
          aria-describedby="reply-help"
          rows={1}
          maxLength={1600}
          placeholder={reason || "用原卡回复"}
          value={draft.body}
          disabled={!!reason || draft.busy || !!draft.attempt}
          onChange={(e) => submission.edit(e.target.value)}
        />
        <button
          className="reply-send"
          type="submit"
          aria-label={draft.attempt ? "核对原发送请求" : "发送短信"}
          disabled={draft.busy || (!draft.attempt && (!!reason || !draft.body.trim()))}
        >
          {draft.attempt ? (
            <ArrowsClockwise size={24} weight="bold" />
          ) : (
            <ArrowUp size={24} weight="bold" />
          )}
        </button>
      </div>
      <p id="reply-help" className="composer-help" role="status">
        {draft.busy
          ? "正在提交…"
          : draft.attempt
            ? "发送结果待确认，点右侧按钮核对原请求"
            : reason || (draft.body ? `原卡回复 · 可能收费 · ${draft.body.length}/1600` : "")}
      </p>
    </form>
  );
}

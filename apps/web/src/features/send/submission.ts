import { ApiError, errorText, type ApiClient } from "../../shared/api/client.ts";
import type { Command, SendRequest } from "./model.ts";
import { postCommand, reconcileSubmission } from "./api.ts";

type Draft = { body: string; error: string; busy: boolean; attempt: SendRequest | null };
type Destination = Pick<SendRequest, "simId" | "recipient">;

// One instance per conversation or compose form. The request survives view changes in memory only.
export class Submission {
  private current: Draft = { body: "", error: "", busy: false, attempt: null };
  private listeners = new Set<() => void>();
  snapshot = () => this.current;
  subscribe = (listener: () => void) => {
    this.listeners.add(listener);
    return () => {
      this.listeners.delete(listener);
    };
  };
  private patch(next: Partial<Draft>) {
    this.current = { ...this.current, ...next };
    this.listeners.forEach((listener) => listener());
  }
  edit = (body: string) => {
    if (!this.current.attempt && !this.current.busy) this.patch({ body, error: "" });
  };
  invalid = (error: string) => this.patch({ error });

  async submit(api: ApiClient, destination?: Destination): Promise<Command | undefined> {
    const { busy, attempt, body } = this.current;
    if (busy || (!attempt && (!destination || !body.trim()))) return;
    const request = attempt ?? { requestId: crypto.randomUUID(), ...destination!, body };
    this.patch({ busy: true, attempt: request, error: "" });
    try {
      const result = await (attempt
        ? reconcileSubmission(api, request)
        : postCommand(api, request));
      if (result.requestId !== request.requestId) throw new Error("Unexpected command response");
      if (
        result.simId !== request.simId ||
        result.recipient !== request.recipient ||
        result.body !== request.body
      )
        throw new ApiError(409, null, "idempotency_conflict");
      this.patch({ body: "", attempt: null });
      return result;
    } catch (error) {
      if (
        error instanceof ApiError &&
        error.status === 409 &&
        error.code === "idempotency_conflict"
      ) {
        this.patch({
          attempt: null,
          error: "请求编号与另一条短信冲突。草稿已保留，请先检查发件记录，避免重复发送。",
        });
      } else if (
        error instanceof ApiError &&
        ([400, 403, 429].includes(error.status) ||
          (error.status === 409 &&
            (error.code === "sim_unavailable" || error.code === "send_not_enabled")))
      ) {
        this.patch({
          attempt: null,
          error:
            error.status === 409
              ? "发送条件已变化，请检查手机发送开关及原 SIM。"
              : errorText(error),
        });
      } else {
        this.patch({ error: "提交结果尚未确认，请核对原请求，避免重复发送。草稿已保留。" });
      }
    } finally {
      this.patch({ busy: false });
    }
  }
}

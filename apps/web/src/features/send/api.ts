import { ApiClient, ApiError } from "../../shared/api/client.ts";
import type { Command, SendRequest } from "../../shared/api/contract.generated.ts";

export function listCommands(api: ApiClient, signal: AbortSignal) {
  return api.request<{ commands: Command[] }>("/commands", { signal });
}
export function cancelCommand(api: ApiClient, id: string) {
  return api.request<Command>(`/commands/${encodeURIComponent(id)}/cancel`, { method: "POST" });
}
export function postCommand(api: ApiClient, request: SendRequest) {
  return api.request<Command>("/commands", { method: "POST", body: request });
}
// A user-triggered retry can submit only the original body with the original request ID.
export async function reconcileSubmission(api: ApiClient, request: SendRequest): Promise<Command> {
  try {
    return await api.request<Command>(`/commands/request/${encodeURIComponent(request.requestId)}`);
  } catch (error) {
    // A rejected lookup says nothing about the outcome of the initial POST.
    if (!(error instanceof ApiError) || error.status !== 404)
      throw new Error("Could not verify the original command", { cause: error });
  }
  return postCommand(api, request);
}

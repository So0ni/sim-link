import { useEffect, useRef, useState, useSyncExternalStore } from "react";
import { Submission } from "./submission.ts";

type Saved = { simId: string; recipient: string; body: string };
const key = (sim: string, recipient: string) => JSON.stringify([sim, recipient]);

export function useSendDraft(path: string, visible: boolean) {
  const [submission] = useState(() => new Submission());
  const draft = useSyncExternalStore(submission.subscribe, submission.snapshot);
  const [simId, setSim] = useState("");
  const [recipient, setRecipient] = useState("");
  const route = useRef("");
  const saved = useRef(new Map<string, Saved>());
  const bodies = useRef(new Map<string, string>());

  useEffect(() => {
    if (!visible || draft.attempt || route.current === path) return;
    if (route.current) {
      saved.current.set(route.current, { simId, recipient, body: draft.body });
      bodies.current.set(key(simId, recipient), draft.body);
    }
    route.current = path;
    const params = new URLSearchParams(path.split("?")[1] ?? "");
    const previous = saved.current.get(path);
    const sim = previous?.simId ?? params.get("sim") ?? "";
    const to = previous?.recipient ?? params.get("to") ?? "";
    setSim(sim);
    setRecipient(to);
    submission.edit(previous?.body ?? bodies.current.get(key(sim, to)) ?? "");
  }, [path, visible, draft, recipient, simId, submission]);

  function select(next: string) {
    bodies.current.set(key(simId, recipient), draft.body);
    submission.edit(bodies.current.get(key(next, recipient)) ?? (simId ? "" : draft.body));
    setSim(next);
  }
  function sent() {
    saved.current.delete(route.current);
    bodies.current.delete(key(simId, recipient));
  }
  return { submission, draft, recipient, setRecipient, simId, select, sent };
}

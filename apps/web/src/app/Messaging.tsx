import type { ApiClient } from "../shared/api/client.ts";
import { InboxPage } from "../features/inbox/InboxPage.tsx";
import { SendPage } from "../features/send/SendPage.tsx";
import { useSendData } from "../features/send/useSendData.ts";

// Mounted under the verified session key. Switching views preserves only this session's drafts.
export function Messaging({
  api,
  page,
  path,
  selected,
  go,
}: {
  api: ApiClient;
  page: string;
  path: string;
  selected: string | null;
  go: (path: string) => void;
}) {
  const outgoing = useSendData(api, page === "send" || page === "inbox");
  return (
    <>
      <SendPage
        api={api}
        path={path}
        visible={page === "send"}
        outgoing={outgoing}
        onSent={(command) => {
          outgoing.accept(command);
          // A late acknowledgement must not pull the user away from a different page.
          if (location.hash !== "#" + path) return;
          void outgoing.refresh();
          go(
            `/inbox/${encodeURIComponent(JSON.stringify([command.deviceId, command.simKey, command.recipient]))}`,
          );
        }}
      />
      <InboxPage
        api={api}
        selected={selected}
        go={go}
        visible={page === "inbox"}
        outgoing={outgoing}
      />
    </>
  );
}

import { conversationTime } from "./time.ts";

const clock = new Intl.DateTimeFormat("zh-CN", {
  hour: "2-digit",
  minute: "2-digit",
  hourCycle: "h23",
});

export function ConversationTime({
  at,
  now,
  detail = false,
  clockOnly = false,
}: {
  at: number;
  now: number;
  detail?: boolean;
  clockOnly?: boolean;
}) {
  const date = new Date(at);
  const valid = Number.isFinite(date.getTime());
  return (
    <time
      dateTime={valid ? date.toISOString() : undefined}
      title={valid ? date.toLocaleString() : undefined}
    >
      {clockOnly && valid ? clock.format(date) : conversationTime(at, now, detail)}
    </time>
  );
}

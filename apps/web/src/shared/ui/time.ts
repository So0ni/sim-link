/** Calendar fields deliberately use the viewer's local timezone. */
export function conversationTime(at: number, now: number, detail = false): string {
  const date = new Date(at);
  if (!Number.isFinite(date.getTime())) return "时间未知";
  const current = new Date(now);
  const age = now - at;
  const clock = `${String(date.getHours()).padStart(2, "0")}:${String(date.getMinutes()).padStart(2, "0")}`;
  const day = `${date.getMonth() + 1}月${date.getDate()}日`;
  const dated =
    date.getFullYear() === current.getFullYear() ? day : `${date.getFullYear()}年${day}`;
  // Future device timestamps must not be described as "ago".
  if (age < 0) return `${dated} ${clock}`;
  if (age < 6 * 3600000) {
    const relative =
      age < 60000
        ? "刚刚"
        : age < 3600000
          ? `${Math.floor(age / 60000)} 分钟前`
          : `${Math.floor(age / 3600000)} 小时前`;
    return detail ? `${relative} · ${clock}` : relative;
  }
  if (age < 24 * 3600000) {
    const label = messageDay(at, now);
    return label === "今天" ? clock : `${label} ${clock}`;
  }
  return detail ? `${dated} ${clock}` : dated;
}

// Use local calendar days so messages near midnight group correctly across DST changes.
export function messageDay(at: number, now: number) {
  const date = new Date(at);
  if (!Number.isFinite(date.getTime())) return "日期未知";
  const current = new Date(now);
  if (date.toDateString() === current.toDateString()) return "今天";
  const yesterday = new Date(current);
  yesterday.setDate(current.getDate() - 1);
  if (date.toDateString() === yesterday.toDateString()) return "昨天";
  const prefix = date.getFullYear() === current.getFullYear() ? "" : date.getFullYear() + "年";
  return prefix + (date.getMonth() + 1) + "月" + date.getDate() + "日";
}

import { Submission } from "../send/submission.ts";
import { CopyButton, EmptyDetail, SearchField, SimFilter } from "../../shared/ui/ListTools.tsx";
import { localSearch } from "../../shared/ui/search.ts";
import { ConversationTime } from "../../shared/ui/ConversationTime.tsx";
import { SmsPageHeader } from "../../shared/ui/SmsPageHeader.tsx";
import { useEffect, useMemo, useRef, useState } from "react";
import {
  ArrowLeft,
  EnvelopeSimple,
  NotePencil,
  ChatCircleDots,
  X,
  ArrowDown,
} from "@phosphor-icons/react";
import type { ApiClient } from "../../shared/api/client.ts";
import { useVisibleReading } from "./useVisibleReading.ts";
import { useConversationScroll } from "./useConversationScroll.ts";
import { useInbox } from "./useInbox.ts";
import { simKey, inboxFilters, senderAvatar } from "./model.ts";
import { threads, matchesThread } from "./threads.ts";
import type { SendData } from "../send/useSendData.ts";
import { CommandCard } from "../send/CommandCard.tsx";
import { ConversationComposer } from "../send/ConversationComposer.tsx";
export function InboxPage({
  api,
  selected,
  go,
  visible,
  outgoing,
}: {
  api: ApiClient;
  outgoing: SendData;
  visible: boolean;
  selected: string | null;
  go: (path: string) => void;
}) {
  const [now, setNow] = useState(Date.now);
  useEffect(() => {
    if (!visible) return;
    const update = () => {
      if (!document.hidden) setNow(Date.now());
    };
    update();
    const timer = window.setInterval(update, 30000);
    document.addEventListener("visibilitychange", update);
    return () => {
      window.clearInterval(timer);
      document.removeEventListener("visibilitychange", update);
    };
  }, [visible]);
  const inbox = useInbox(api, visible, outgoing.sims);
  const drafts = useRef(new Map<string, Submission>());
  const [sim, setSim] = useState("all");
  const [unreadOnly, setUnreadOnly] = useState(false);
  const [query, setQuery] = useState("");
  const matches = localSearch(query);

  const allThreads = useMemo(
    () => threads(inbox.messages, outgoing.commands),
    [inbox.messages, outgoing.commands],
  );
  const filters = inboxFilters(
    allThreads.map((thread) => thread.anchor),
    inbox.sims,
  );
  const { labels } = filters;
  const scoped = allThreads.flatMap((thread) => {
    if (!filters.includes(sim, simKey(thread.anchor))) return [];
    if (matches(thread.anchor.sender)) return [{ ...thread, preview: thread.last }];
    for (let i = thread.timeline.length - 1; i >= 0; i--) {
      const preview = thread.timeline[i];
      if (matches("", preview.message?.body ?? preview.command!.body))
        return [{ ...thread, preview }];
    }
    return [];
  });
  const active = allThreads.find((c) => matchesThread(c, selected));
  const activeId = useRef(active?.id);
  activeId.current = active?.id;
  const unreadCount = scoped.reduce(
    (count, c) => count + c.messages.filter((m) => !m.isRead).length,
    0,
  );
  const items = scoped.filter((c) => !unreadOnly || c.messages.some((m) => !m.isRead));
  const visibleReading = useVisibleReading(
    visible ? active?.id : undefined,
    active?.messages ?? [],
    inbox.readingBusy,
    inbox.markReading,
  );
  const { showLatest, jumpToLatest, openMatch } = useConversationScroll(
    visibleReading.root,
    active?.id,
    active?.timeline.length ?? 0,
    active?.last.id,
  );
  const list = useRef<HTMLElement>(null);
  useEffect(() => {
    list.current?.scrollTo(0, 0);
  }, [query, sim, unreadOnly]);
  const originalSim = active?.anchor.simKey
    ? inbox.sims.find(
        (s) => s.deviceId === active.anchor.deviceId && s.simKey === active.anchor.simKey,
      )
    : undefined;
  if (active && !drafts.current.has(active.id)) drafts.current.set(active.id, new Submission());
  const loading = inbox.busy && !inbox.updatedAt;
  const filtered = query.trim() || unreadOnly || sim !== "all";
  return (
    <main hidden={!visible} className={`main inbox-layout ${selected ? "has-detail" : ""}`}>
      <section ref={list} className="inbox-list" aria-label="短信列表">
        <div className="list-top">
          <SmsPageHeader
            action={
              <a className="compose-button" href="#/send" title="新建短信" aria-label="新建短信">
                <NotePencil size={24} aria-hidden="true" />
              </a>
            }
          />
          <SearchField label="搜索号码或短信内容" value={query} onChange={setQuery} />
          <SimFilter
            tabs={filters.tabs}
            other={filters.other}
            value={sim}
            onChange={(id) => {
              setSim(id);
              go("/inbox");
            }}
          />
          <div className="filter-bar">
            <div className="reading-filter" role="group" aria-label="筛选阅读状态">
              <button aria-pressed={!unreadOnly} onClick={() => setUnreadOnly(false)}>
                全部
              </button>
              <button aria-pressed={unreadOnly} onClick={() => setUnreadOnly(true)}>
                未读 {unreadCount}
              </button>
            </div>
            <div className="list-context">
              <span>{items.length} 个会话</span>
              {inbox.updatedAt && (
                <span>
                  {new Date(inbox.updatedAt).toLocaleTimeString("zh-CN", {
                    hour: "2-digit",
                    minute: "2-digit",
                  })}{" "}
                  刷新
                </span>
              )}
            </div>
          </div>
          {outgoing.inventoryError && (
            <p role="alert" className="live-error">
              {outgoing.inventoryError} SIM 清单暂未更新。
            </p>
          )}
          {inbox.error && (
            <p className="live-error" role="alert">
              {inbox.error} 已加载的短信仍可查看，连接恢复后会自动重试。{" "}
              <button
                onClick={() => {
                  void inbox.refresh();
                  void outgoing.refreshInventory();
                }}
              >
                重试
              </button>
            </p>
          )}
        </div>
        <div className="rows">
          {!items.length && loading && (
            <div className="empty" role="status">
              正在读取短信…
            </div>
          )}
          {!items.length && !loading && !inbox.error && (
            <div className="empty">
              <EnvelopeSimple size={32} />
              <h2>
                {query.trim()
                  ? "没有匹配的会话"
                  : unreadOnly
                    ? "没有未读短信"
                    : sim !== "all"
                      ? "这张卡还没有短信"
                      : "还没有同步的短信"}
              </h2>
              <p>
                {filtered
                  ? "仅筛选已加载的会话。"
                  : "连接 Android 手机后，新收到的短信会出现在这里。"}
              </p>
              {filtered ? (
                <button
                  className="text-button"
                  onClick={() => {
                    if (query.trim()) setQuery("");
                    else if (unreadOnly) setUnreadOnly(false);
                    else setSim("all");
                  }}
                >
                  {query.trim() ? "清空搜索" : unreadOnly ? "查看全部" : "查看全部 SIM"}
                </button>
              ) : (
                <a className="back-link" href="#/devices">
                  查看设备
                </a>
              )}
            </div>
          )}
          {items.map((c) => {
            const { preview } = c;
            const last = c.anchor;
            const unread = c.messages.filter((m) => !m.isRead).length;
            return (
              <article
                className={`conversation-row ${unread ? "is-unread" : "is-read"} ${active?.id === c.id ? "selected" : ""}`}
                key={c.id}
              >
                <a
                  className="row-open"
                  href={`#/inbox/${encodeURIComponent(c.id)}`}
                  aria-current={active?.id === c.id ? "true" : undefined}
                  onClick={(event) => {
                    if (!event.ctrlKey && !event.metaKey && !event.shiftKey && !event.altKey) {
                      openMatch(c.id, matches(c.anchor.sender) ? undefined : preview.id);
                    }
                  }}
                >
                  <span aria-hidden className="avatar">
                    {senderAvatar(last.sender)}
                  </span>
                  <div className="row-content">
                    <div className="row-heading">
                      <strong>
                        {last.sender}
                        {unread > 0 && <span className="unread-label">未读 {unread}</span>}
                      </strong>
                      <ConversationTime at={preview.at} now={now} />
                    </div>
                    <p>
                      {preview.command && "我："}
                      {preview.message?.body ?? preview.command!.body}
                    </p>
                    <span className="sim-tag">{labels.get(simKey(last))}</span>
                  </div>
                </a>
              </article>
            );
          })}
        </div>
      </section>
      <section className="detail-pane" aria-label="短信详情">
        {inbox.readingError && (
          <p className="live-error reading-feedback" role="alert">
            {inbox.readingError} 请重新进入会话重试。
          </p>
        )}
        {outgoing.error && (
          <p className="live-error reading-feedback" role="alert">
            {outgoing.error} 发件状态暂未更新。
          </p>
        )}
        {active ? (
          <>
            <header className="detail-header">
              <button className="back" aria-label="返回短信" onClick={() => go("/inbox")}>
                <ArrowLeft size={24} />
              </button>
              <span aria-hidden className="avatar">
                {senderAvatar(active.anchor.sender)}
              </span>
              <div>
                <h2 title={active.anchor.sender}>{active.anchor.sender}</h2>
                <p>{labels.get(simKey(active.anchor))}</p>
              </div>
              <button className="desktop-close" aria-label="关闭会话" onClick={() => go("/inbox")}>
                <X size={20} />
              </button>
            </header>
            <div className="message-scroll" ref={visibleReading.root}>
              <div className="messages">
                {active.timeline.map((item) =>
                  item.command ? (
                    <CommandCard
                      key={item.id}
                      command={item.command}
                      api={api}
                      refresh={() => void outgoing.refresh()}
                      compact
                      now={now}
                    />
                  ) : (
                    (() => {
                      const m = item.message!;
                      return (
                        <article
                          className="message"
                          key={m.sequence}
                          data-message-id={item.id}
                          data-sequence={m.sequence}
                        >
                          <p className="bubble">{m.body}</p>
                          <div className="message-meta">
                            <ConversationTime at={m.receivedAt} now={now} detail />
                            <CopyButton compact value={m.body} label="复制短信正文" />
                          </div>
                        </article>
                      );
                    })()
                  ),
                )}
              </div>
            </div>
            {showLatest && (
              <div className="jump-latest">
                <button onClick={jumpToLatest}>
                  <ArrowDown size={16} />
                  回到最新
                </button>
              </div>
            )}
            <ConversationComposer
              key={active.id}
              api={api}
              submission={drafts.current.get(active.id)!}
              sim={originalSim}
              device={outgoing.devices.find((d) => d.id === active.anchor.deviceId)}
              sender={active.anchor.sender}
              onSent={(command) => {
                outgoing.accept(command);
                const root = visibleReading.root.current;
                if (root && activeId.current === active.id)
                  requestAnimationFrame(() => {
                    root.scrollTop = root.scrollHeight;
                  });
              }}
            />
          </>
        ) : (
          <>
            {selected && (
              <button className="back" onClick={() => go("/inbox")}>
                <ArrowLeft size={20} />
                返回短信
              </button>
            )}
            <EmptyDetail
              icon={<ChatCircleDots size={52} weight="duotone" />}
              title={selected ? (loading ? "正在读取会话…" : "暂未找到这条会话") : "选择一条会话"}
            >
              {selected ? "可返回列表查看已加载的短信。" : "从左侧选择会话，查看完整的收发记录。"}
            </EmptyDetail>
          </>
        )}
      </section>
    </main>
  );
}

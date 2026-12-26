import { useState, useEffect, useRef } from "react";
import { Phone } from "@phosphor-icons/react";
import { BackLink } from "../../shared/ui/BackLink.tsx";
import { ConversationTime } from "../../shared/ui/ConversationTime.tsx";
import { CopyButton, EmptyDetail, SearchField, SimFilter } from "../../shared/ui/ListTools.tsx";
import { localSearch } from "../../shared/ui/search.ts";
import { PageBrand } from "../../shared/ui/PageBrand.tsx";
import type { ApiClient } from "../../shared/api/client.ts";
import { simFilters } from "../sims/filters.ts";
import { CallOutcomeIcon } from "./CallOutcomeIcon.tsx";
import { useCalls } from "./useCalls.ts";
import { outcomeLabel, dialNumber, type Call } from "./api.ts";
import "./calls.css";

export function CallsPage({ api, path }: { api: ApiClient; path: string }) {
  const {
    calls,
    devices,
    sims,
    error,
    loaded,
    before,
    filter,
    setFilter,
    busy,
    selectedId,
    selected,
    loadMore,
  } = useCalls(api, path);
  const [query, setQuery] = useState("");
  const [missedOnly, setMissedOnly] = useState(false);
  const list = useRef<HTMLElement>(null);
  useEffect(() => {
    list.current?.scrollTo(0, 0);
  }, [query, filter, missedOnly]);
  const matches = localSearch(query);
  const callKey = (c: Call) => JSON.stringify([c.deviceId, c.simKey]);
  const filters = simFilters(
    sims,
    new Map(
      calls.map((c) => [
        callKey(c),
        c.simKey ? `未关联 · ${c.deviceId.slice(0, 8)}/${c.simKey.slice(-4)}` : "SIM 未知",
      ]),
    ),
  );
  const simLabel = (call: Call) => filters.labels.get(callKey(call)) ?? "SIM 未知";
  const scoped = calls.filter(
    (c) => filters.includes(filter, callKey(c)) && matches(c.number ?? "号码未提供"),
  );
  const missed = scoped.filter((c) => c.outcome === "missed");
  const shown = missedOnly ? missed : scoped;
  const filtered = query.trim() || missedOnly || filter !== "all";
  const phone = dialNumber(selected?.number ?? null);
  return (
    <main className={`main inbox-layout calls-page ${selectedId ? "has-detail" : ""}`}>
      <section ref={list} className="inbox-list" aria-label="来电记录">
        <div className="list-top">
          <PageBrand />
          <div className="title-row">
            <h1>来电</h1>
            <span className="muted">电话结束后同步</span>
          </div>
          <SearchField label="搜索来电号码" value={query} onChange={setQuery} />
          <SimFilter
            tabs={filters.tabs}
            other={filters.other}
            value={filter}
            onChange={(key) => {
              setFilter(key);
              if (selectedId) location.hash = "/calls";
            }}
          />
          <div className="filter-bar">
            <div className="reading-filter" role="group" aria-label="筛选来电状态">
              <button aria-pressed={!missedOnly} onClick={() => setMissedOnly(false)}>
                全部
              </button>
              <button aria-pressed={missedOnly} onClick={() => setMissedOnly(true)}>
                未接 {missed.length}
              </button>
            </div>
            <span className="muted">已加载 {shown.length} 条</span>
          </div>
          {error && (
            <p role="alert" className="live-error">
              {error}
            </p>
          )}
        </div>
        <div className="rows">
          {!loaded && !error && (
            <p className="empty" role="status">
              正在读取来电…
            </p>
          )}
          {loaded && !error && !shown.length && (
            <div className="empty">
              <Phone size={36} />
              <h2>
                {query.trim() ? "没有匹配的来电" : missedOnly ? "没有未接来电" : "暂无来电记录"}
              </h2>
              <p>
                {filtered
                  ? "仅筛选已加载的记录。"
                  : "在 Android 设置中启用「来电同步」后，新来电会显示在这里。"}
              </p>
              {filtered && (
                <button
                  className="text-button"
                  onClick={() => {
                    setQuery("");
                    setMissedOnly(false);
                    setFilter("all");
                  }}
                >
                  查看全部
                </button>
              )}
            </div>
          )}
          {shown.map((c) => (
            <a
              key={c.sequence}
              href={`#/calls/${c.sequence}`}
              className="call-row"
              aria-current={String(c.sequence) === selectedId ? "true" : undefined}
            >
              <CallOutcomeIcon outcome={c.outcome} />
              <div className="row-content">
                <div className="row-heading">
                  <strong>{c.number ?? "号码未提供"}</strong>
                  <ConversationTime at={c.startedAt} now={Date.now()} />
                </div>
                <p className={c.outcome === "missed" ? "missed" : undefined}>
                  {outcomeLabel[c.outcome]}
                </p>
                <span className="sim-tag">{simLabel(c)}</span>
              </div>
            </a>
          ))}
          {before && (
            <button
              className="text-button more-calls"
              disabled={busy}
              onClick={() => void loadMore()}
            >
              {busy ? "正在读取…" : "更早记录"}
            </button>
          )}
        </div>
      </section>
      <section className="detail-pane call-detail" aria-label="来电详情">
        {selectedId && <BackLink href="#/calls">返回来电</BackLink>}
        {error && selectedId && (
          <p className="live-error" role="alert">
            {error}
          </p>
        )}
        {selected ? (
          <article className="call-record" key={selected.sequence}>
            <CallOutcomeIcon outcome={selected.outcome} />
            <h2>{selected.number ?? "号码未提供"}</h2>
            <p className="muted">{outcomeLabel[selected.outcome]}</p>
            <dl>
              <dt>来电时间</dt>
              <dd>{new Date(selected.startedAt).toLocaleString()}</dd>
              <dt>留守设备</dt>
              <dd>{devices.find((d) => d.id === selected.deviceId)?.name ?? "原设备"}</dd>
              <dt>接收 SIM</dt>
              <dd>{simLabel(selected)}</dd>
              {selected.outcome === "incoming" && (
                <>
                  <dt>通话时长</dt>
                  <dd>{selected.durationSeconds} 秒</dd>
                </>
              )}
              <dt>同步时间</dt>
              <dd>{new Date(selected.syncedAt).toLocaleString()}</dd>
            </dl>
            {selected.number && (
              <div className="call-actions">
                <CopyButton value={selected.number} label="复制号码" />
                {phone && (
                  <a className="primary" href={`tel:${phone}`}>
                    <Phone size={18} />
                    用当前设备拨打
                  </a>
                )}
              </div>
            )}
            {phone && <p className="field-help">将打开当前设备的拨号应用，查看记录不会回拨。</p>}
          </article>
        ) : (
          <EmptyDetail
            icon={<Phone size={52} weight="duotone" />}
            title={selectedId ? (error ? "暂时无法读取来电" : "正在读取记录…") : "选择一条来电"}
          >
            {selectedId ? "可返回列表查看其他记录。" : "查看来电时间、接收 SIM 和通话结果。"}
          </EmptyDetail>
        )}
      </section>
    </main>
  );
}

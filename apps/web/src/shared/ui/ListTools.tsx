import { useRef, useState, useEffect, type ReactNode } from "react";
import {
  CaretDown,
  Check,
  ClockCounterClockwise,
  Copy,
  MagnifyingGlass,
  X,
} from "@phosphor-icons/react";

export function SearchField({
  value,
  onChange,
  label,
}: {
  value: string;
  onChange: (value: string) => void;
  label: string;
}) {
  const input = useRef<HTMLInputElement>(null);
  return (
    <div className="list-search" role="search">
      <MagnifyingGlass size={20} aria-hidden />
      <input
        ref={input}
        type="search"
        placeholder={label}
        aria-label={label}
        autoComplete="off"
        spellCheck={false}
        value={value}
        onChange={(event) => onChange(event.target.value)}
        onKeyDown={(event) => {
          if (event.key === "Escape" && !event.nativeEvent.isComposing) onChange("");
        }}
      />
      {value && (
        <button
          aria-label="清空搜索"
          onClick={() => {
            onChange("");
            input.current?.focus();
          }}
        >
          <X size={18} />
        </button>
      )}
    </div>
  );
}

export function SimFilter({
  tabs,
  other,
  value,
  onChange,
}: {
  tabs: string[][];
  other: string[][];
  value: string;
  onChange: (next: string) => void;
}) {
  const group = useRef<HTMLDivElement>(null);
  useEffect(() => {
    group.current
      ?.querySelector('[aria-pressed="true"]')
      ?.scrollIntoView({ block: "nearest", inline: "nearest" });
  }, [value]);
  const secondary = value !== "all" && !tabs.some(([key]) => key === value);
  const chosen = other.find(([key]) => key === value)?.[1];
  return (
    <>
      <div className="sim-filters">
        <div
          ref={group}
          className="sim-tabs live-tabs"
          role="group"
          aria-label="筛选 SIM"
          onKeyDown={(event) => {
            const buttons = [...event.currentTarget.querySelectorAll("button")];
            const i = buttons.indexOf(event.target as HTMLButtonElement);
            const to = { ArrowRight: i + 1, ArrowLeft: i - 1, Home: 0, End: buttons.length - 1 }[
              event.key
            ];
            if (to === undefined) return;
            event.preventDefault();
            buttons[(to + buttons.length) % buttons.length].focus();
          }}
        >
          {[["all", "全部 SIM"], ...tabs].map(([id, label]) => (
            <button key={id} aria-pressed={value === id} title={label} onClick={() => onChange(id)}>
              <span>{label}</span>
            </button>
          ))}
        </div>
        {(other.length > 0 || secondary) && (
          <label className={`sim-other${secondary ? " selected" : ""}`}>
            <ClockCounterClockwise size={18} aria-hidden />
            <span>历史</span>
            <CaretDown size={14} aria-hidden />
            <select
              aria-label="历史与其他 SIM"
              value={secondary ? value : ""}
              onChange={(e) => onChange(e.target.value)}
            >
              <option value="" disabled>
                历史与其他 SIM
              </option>
              <option value="history">全部历史与其他</option>
              {secondary && !chosen && value !== "history" && (
                <option disabled value={value}>
                  原筛选已不可用
                </option>
              )}
              {other.map(([id, label]) => (
                <option key={id} value={id}>
                  {label}
                </option>
              ))}
            </select>
          </label>
        )}
      </div>
      {secondary && value !== "history" && (
        <button
          className="sim-selection"
          title={chosen}
          aria-label={`清除筛选，${chosen ?? "原筛选已不可用"}`}
          onClick={() => onChange("all")}
        >
          <span>{chosen ?? "原筛选已不可用"}</span>
          <X size={16} aria-hidden />
        </button>
      )}
    </>
  );
}

export function EmptyDetail({
  icon,
  title,
  children,
}: {
  icon: ReactNode;
  title: string;
  children?: ReactNode;
}) {
  return (
    <div className="empty detail-empty">
      <div className="detail-symbol" aria-hidden>
        {icon}
      </div>
      <h2>{title}</h2>
      {children && <p>{children}</p>}
    </div>
  );
}

export function CopyButton({
  value,
  label,
  compact = false,
}: {
  value: string;
  label: string;
  compact?: boolean;
}) {
  const [feedback, setFeedback] = useState("");
  useEffect(() => {
    if (feedback !== "已复制") return;
    const timer = setTimeout(() => setFeedback(""), 2000);
    return () => clearTimeout(timer);
  }, [feedback]);
  return (
    <>
      <button
        className={compact ? "copy-icon" : "secondary"}
        type="button"
        aria-label={label}
        title={label}
        onClick={async () => {
          try {
            await navigator.clipboard.writeText(value);
            setFeedback("已复制");
          } catch {
            setFeedback("复制失败，请选中文字后手动复制。");
          }
        }}
      >
        {feedback === "已复制" ? <Check size={18} /> : <Copy size={18} />}
        {!compact && label}
      </button>
      <span className="copy-feedback" role="status">
        {feedback}
      </span>
    </>
  );
}

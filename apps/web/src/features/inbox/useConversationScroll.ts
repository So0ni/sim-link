import { useLayoutEffect, useRef, useState, type RefObject } from "react";

function revealMatch(element: HTMLElement, messageId?: string) {
  element.querySelector(".search-match")?.classList.remove("search-match");
  if (!messageId) return false;
  const match = Array.from(element.querySelectorAll<HTMLElement>("[data-message-id]")).find(
    (node) => node.dataset.messageId === messageId,
  );
  if (!match) return false;
  match.classList.add("search-match");
  match.scrollIntoView({ block: match.offsetHeight > element.clientHeight ? "start" : "center" });
  return true;
}

/** Open on the requested search result or at the latest message. Never jump on a background poll. */
export function useConversationScroll(
  root: RefObject<HTMLDivElement | null>,
  selected: string | undefined,
  count: number,
  lastSequence: number | string | undefined,
) {
  const [showLatest, setShowLatest] = useState(false);
  const following = useRef(true);
  const pending = useRef<{ thread: string; message: string } | null>(null);
  useLayoutEffect(() => {
    following.current = true;
    setShowLatest(false);
    const element = root.current;
    if (!element || !selected) return;
    const target = pending.current;
    pending.current = null;
    if (target?.thread !== selected || !revealMatch(element, target.message)) {
      element.scrollTop = element.scrollHeight;
    }
    const onScroll = () => {
      following.current = element.scrollHeight - element.clientHeight - element.scrollTop <= 48;
      setShowLatest(!following.current);
    };
    onScroll();
    element.addEventListener("scroll", onScroll, { passive: true });
    // Keep the latest message visible when the viewport or wrapped text changes size.
    const observer = new ResizeObserver(() => {
      if (following.current) element.scrollTop = element.scrollHeight;
    });
    observer.observe(element);
    const content = element.querySelector(".messages");
    if (content) observer.observe(content);
    return () => {
      element.removeEventListener("scroll", onScroll);
      observer.disconnect();
    };
  }, [root, selected]);

  // Layout effect precedes visibility-based read marking, avoiding marking the old top first.
  useLayoutEffect(() => {
    if (following.current && root.current) root.current.scrollTop = root.current.scrollHeight;
  }, [root, selected, count, lastSequence]);
  return {
    showLatest,
    openMatch(thread: string, message?: string) {
      if (selected === thread && root.current) {
        revealMatch(root.current, message);
      } else {
        pending.current = message ? { thread, message } : null;
      }
    },
    jumpToLatest() {
      if (root.current) root.current.scrollTop = root.current.scrollHeight;
    },
  };
}

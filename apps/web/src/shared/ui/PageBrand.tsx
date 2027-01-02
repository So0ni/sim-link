import type { ReactNode } from "react";

export function Brand() {
  return (
    <span className="brand">
      <img src="/icons/icon.svg" alt="" />
      SIMLink
    </span>
  );
}

export function PageHeader({ title, action }: { title: string; action?: ReactNode }) {
  return (
    <header className="title-row">
      <h1>
        <img className="page-icon" src="/icons/icon.svg" alt="" />
        <span>{title}</span>
      </h1>
      {action}
    </header>
  );
}

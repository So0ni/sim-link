export function Brand() {
  return (
    <span className="brand">
      <img src="/icons/icon.svg" alt="" />
      SIMLink
    </span>
  );
}

export function PageBrand() {
  return (
    <div className="mobile-brand">
      <Brand />
    </div>
  );
}

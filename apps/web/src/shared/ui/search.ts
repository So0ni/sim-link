// Only match text already present on this page. Never send a query to the server.
export function localSearch(query: string) {
  const needle = query.trim().toLowerCase();
  const digits = /^[+\d\s().-]+$/.test(needle) ? needle.replace(/\D/g, "") : "";
  return (number: string, body = "") =>
    number.toLowerCase().includes(needle) ||
    (!!digits && number.replace(/\D/g, "").includes(digits)) ||
    body.toLowerCase().includes(needle);
}

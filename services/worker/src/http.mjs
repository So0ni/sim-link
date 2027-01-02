import validators from "../generated/validators.cjs";
import { fail } from "../../api/src/platform/errors.mjs";
import { routes } from "./routes.mjs";

const limit = 128 * 1024;
export const privateHeaders = {
  "cache-control": "no-store",
  "x-content-type-options": "nosniff",
};

export function errorResponse(error) {
  const code = error.statusCode;
  const status =
    Number.isInteger(code) && ((code >= 400 && code < 500) || code === 503) ? code : 500;
  const headers = new Headers(privateHeaders);
  if (status === 429 && Number.isFinite(error.retryAfter))
    headers.set("retry-after", String(error.retryAfter));
  return Response.json(
    {
      error:
        status === 500 ? "internal_error" : status === 503 ? "service_unavailable" : error.message,
    },
    { status, headers },
  );
}

async function readBody(req) {
  if (!req.body) return;
  if (Number(req.headers.get("content-length")) > limit) fail(413, "body_too_large");
  const reader = req.body.getReader();
  const chunks = [];
  let size = 0;
  for (;;) {
    const { done, value } = await reader.read();
    if (done) break;
    size += value.byteLength;
    if (size > limit) {
      void reader.cancel().catch(() => {});
      fail(413, "body_too_large");
    }
    chunks.push(value);
  }
  if (!size) return;
  if (req.headers.get("content-type")?.split(";")[0].trim().toLowerCase() !== "application/json")
    fail(415, "unsupported_media_type");
  try {
    return JSON.parse(Buffer.concat(chunks).toString("utf8"));
  } catch {
    fail(400, "invalid_request");
  }
}

function queryParams(url) {
  const query = Object.create(null);
  for (const [key, value] of url.searchParams) {
    query[key] = Object.hasOwn(query, key) ? [].concat(query[key], value) : value;
  }
  return query;
}

function matchPath(parts, path) {
  if (parts.length !== path.length) return null;
  const params = Object.create(null);
  for (let i = 0; i < parts.length; i++) {
    const part = parts[i];
    if (part.startsWith(":")) {
      if (!path[i] || path[i].length > 100) return null;
      try {
        params[part.slice(1)] = decodeURIComponent(path[i]);
      } catch {
        fail(400, "invalid_path");
      }
    } else if (part !== path[i]) return null;
  }
  return params;
}

export function createHandler(db, core) {
  const entries = routes(db, core).map((route) => ({
    ...route,
    parts: route.path.split("/"),
    validate: Object.keys(route.schema).map((field) => {
      const check = validators[[route.method, route.path, field].join(" ")];
      if (!check) throw Error("Missing compiled request schema");
      return (req) => check(req[field]);
    }),
  }));
  return async function handle(request) {
    const url = new URL(request.url);
    const path = url.pathname.split("/");
    const method = request.method === "HEAD" ? "GET" : request.method;
    for (const route of entries) {
      if (route.method !== method) continue;
      const params = matchPath(route.parts, path);
      if (!params) continue;
      const req = {
        ip: request.headers.get("cf-connecting-ip") ?? "unknown",
        headers: Object.fromEntries(request.headers),
        query: queryParams(url),
        params,
        body: await readBody(request),
      };
      if (!route.validate.every((check) => check(req))) fail(400, "invalid_request");
      const headers = new Headers(privateHeaders);
      const result = await route.handler(req, { header: (key, value) => headers.set(key, value) });
      return request.method === "HEAD"
        ? new Response(null, { headers })
        : Response.json(result, { headers });
    }
    fail(404, "not_found");
  };
}

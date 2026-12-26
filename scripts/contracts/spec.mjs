import { registerApiRoutes } from "../../services/api/src/routes.mjs";
import manifest from "../../services/api/package.json" with { type: "json" };

const string = { type: "string" };
const integer = { type: "integer" };
const boolean = { type: "boolean" };
const nullable = (schema) => ({ anyOf: [schema, { type: "null" }] });
const array = (items) => ({ type: "array", items });
const model = (properties, optional = []) => ({
  type: "object",
  properties,
  required: Object.keys(properties).filter((key) => !optional.includes(key)),
});
const ref = (name) => ({ $ref: `#/components/schemas/${name}` });
const json = (schema) => ({ "application/json": { schema } });
const parameters = { "/messages": "after", "/messages/reading": "after", "/calls": "before" };

// Use the same registrations and request validation schemas as Fastify, without opening a DB.
function collect() {
  const paths = {};
  const router = {};
  for (const method of ["get", "post", "delete", "patch", "put"]) {
    router[method] = (url, options) => {
      const path = url.replace(/^\/api\/v1/, "").replace(/:(\w+)/g, "{$1}");
      const publicPath = ["/auth/login", "/device/pair"].includes(path);
      const security = publicPath
        ? []
        : path.startsWith("/device/")
          ? [{ device: [] }]
          : [{ session: [], ...(method === "get" ? {} : { csrf: [] }) }];
      const operation = {
        security,
        parameters: [...path.matchAll(/\{(\w+)\}/g)].map(([, name]) => ({
          in: "path",
          name,
          required: true,
          schema: string,
        })),
        responses: {
          200: { description: "Success" },
          default: { description: "API error", content: json(model({ error: string })) },
        },
      };
      if (parameters[path])
        operation.parameters.push({ in: "query", name: parameters[path], schema: string });
      if (options.schema?.body)
        operation.requestBody = { required: true, content: json(options.schema.body) };
      (paths[path] ??= {})[method] = operation;
    };
  }
  registerApiRoutes(router, {});
  return paths;
}
const paths = collect();
const body = (path) => paths[path].post.requestBody.content["application/json"].schema;
const simInput = body("/device/sims").properties.sims.items;
const schemas = {
  SendRequest: body("/commands"),
  SimInput: simInput,
  NumberConfirmation: body("/device/sims/number"),
  CallStatusReport: body("/device/calls/status"),
  Sim: model(
    {
      id: string,
      deviceId: string,
      simKey: string,
      subscriptionId: integer,
      slotIndex: integer,
      carrier: string,
      name: string,
      phoneNumber: string,
      state: { type: "string", enum: ["active", "inactive", "unknown", "detached"] },
      reportedAt: integer,
      historyTargetId: nullable(string),
    },
    ["historyTargetId"],
  ),
  Command: model({
    id: string,
    requestId: string,
    deviceId: string,
    simId: string,
    simKey: string,
    subscriptionId: integer,
    slotIndex: integer,
    recipient: string,
    body: string,
    createdAt: integer,
    expiresAt: integer,
    claimRequestId: nullable(string),
    claimedAt: nullable(integer),
    reportedAt: nullable(integer),
    serverTime: integer,
    reason: nullable(string),
    interrupted: boolean,
    parts: array(nullable(integer)),
    state: {
      type: "string",
      enum: [
        "pending",
        "claimed",
        "unknown",
        "sent",
        "partial",
        "failed",
        "cancelled",
        "rejected",
        "expired",
      ],
    },
  }),
  Call: model({
    sequence: integer,
    deviceId: string,
    eventId: string,
    number: nullable(string),
    outcome: body("/device/calls").properties.outcome,
    startedAt: integer,
    durationSeconds: integer,
    simKey: nullable(string),
    syncedAt: integer,
    viewedAt: nullable(integer),
  }),
  ReceivedMessage: model(
    {
      sequence: integer,
      isRead: boolean,
      readVersion: integer,
      deviceId: string,
      eventId: string,
      sender: string,
      body: string,
      subscriptionId: nullable(integer),
      simKey: nullable(string),
      receivedAt: integer,
      syncedAt: integer,
    },
    ["simKey"],
  ),
};
function reply(path, method, schema) {
  paths[path][method].responses[200].content = json(schema);
}
reply("/push/notifications/status", "post", model({ dismiss: array(string) }));
reply("/messages", "get", model({ messages: array(ref("ReceivedMessage")), nextCursor: string }));
reply("/sims", "get", model({ sims: array(ref("Sim")) }));
reply("/calls", "get", model({ calls: array(ref("Call")), nextCursor: nullable(string) }));
reply("/calls/{id}", "get", ref("Call"));
reply("/commands", "get", model({ commands: array(ref("Command")) }));
reply("/commands", "post", ref("Command"));
reply("/commands/request/{id}", "get", ref("Command"));
reply("/commands/{id}/cancel", "post", ref("Command"));
reply(
  "/device/commands/claim",
  "post",
  model({ command: nullable(ref("Command")), serverTime: integer }),
);
reply("/device/commands/{id}/result", "post", ref("Command"));
reply("/device/sims", "post", model({ ok: boolean, serverTime: integer }, ["serverTime"]));
export const spec = {
  openapi: "3.1.0",
  info: { title: "SIMLink API v1", version: manifest.version },
  servers: [{ url: "/api/v1" }],
  paths,
  components: {
    schemas,
    securitySchemes: {
      session: {
        type: "apiKey",
        in: "cookie",
        name: "__Host-simlink",
        description: "Use simlink-local for local HTTP development.",
      },
      csrf: { type: "apiKey", in: "header", name: "X-CSRF-Token" },
      device: { type: "http", scheme: "bearer" },
    },
  },
};

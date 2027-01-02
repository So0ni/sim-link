import { authenticateDevice } from "../devices/http-policy.mjs";
import { csrf } from "../../platform/crypto.mjs";
import { object, string } from "../../platform/errors.mjs";
export function registerInboxRoutes(app, { inbox, devices, sessions }) {
  app.post(
    "/api/v1/device/messages",
    {
      schema: {
        headers: {
          type: "object",
          properties: { "x-simlink-import": { type: "string", enum: ["manual"] } },
        },
        body: {
          ...object({
            eventId: string(128),
            sender: string(256),
            body: string(32768, 0),
            subscriptionId: {
              anyOf: [{ type: "integer", minimum: 0, maximum: 2147483647 }, { type: "null" }],
            },
            receivedAt: { type: "integer", minimum: 0, maximum: Number.MAX_SAFE_INTEGER },
            simKey: { ...string(36, 36), pattern: "^[a-f0-9-]{36}$" },
          }),
          required: ["eventId", "sender", "body", "subscriptionId", "receivedAt"],
        },
      },
    },
    async (req) => {
      const device = authenticateDevice(devices, req);
      const ack = inbox.receive(device, req.body, {
        manualImport: req.headers["x-simlink-import"] === "manual",
      });
      devices.heartbeat(device.id);
      return ack;
    },
  );
  app.get("/api/v1/messages/summary", async (req) => {
    const session = sessions.read(req);
    return { ...inbox.summary(), sessionId: session.id, csrfToken: csrf(session.raw) };
  });
  app.get("/api/v1/messages/reading", async (req) => {
    sessions.read(req);
    return inbox.readingChanges(req.query.after);
  });
  app.patch(
    "/api/v1/messages/reading",
    {
      schema: {
        body: object({
          isRead: { type: "boolean" },
          messages: {
            type: "array",
            minItems: 1,
            maxItems: 100,
            items: object({
              sequence: { type: "integer", minimum: 1, maximum: Number.MAX_SAFE_INTEGER },
              readVersion: { type: "integer", minimum: 0, maximum: Number.MAX_SAFE_INTEGER },
            }),
          },
        }),
      },
    },
    async (req) => {
      sessions.write(req);
      return inbox.updateReading(req.body);
    },
  );
  app.get("/api/v1/messages", async (req) => {
    sessions.read(req);
    return inbox.list(req.query.after);
  });
}

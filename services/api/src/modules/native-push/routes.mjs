import { object, string } from "../../platform/errors.mjs";

export function registerNativePushRoutes(app, { nativePush, sessions, rate }) {
  app.get("/api/v1/push/native", async (req) => {
    sessions.read(req);
    return nativePush.status();
  });
  app.post(
    "/api/v1/push/native/register",
    {
      schema: {
        body: object({
          platform: { type: "string", enum: ["apns", "fcm"] },
          token: string(4096, 16),
        }),
      },
    },
    async (req) => {
      const session = sessions.write(req);
      rate("native-push:" + session.id, 20);
      return nativePush.register(session, req.body);
    },
  );
  app.delete("/api/v1/push/native/:id", async (req) =>
    nativePush.remove(sessions.write(req), req.params.id),
  );
  app.post("/api/v1/push/native/:id/test", async (req) => {
    const session = sessions.write(req);
    rate("native-push-test:" + session.id, 3);
    return nativePush.test(session, req.params.id);
  });
}

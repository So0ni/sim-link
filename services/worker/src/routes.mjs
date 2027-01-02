import { registerRoutes } from "../../api/src/core.mjs";

// Collect the Fastify registration subset used by our routes. The compiler and
// the runtime enumerate exactly the same schemas and request handlers.
export function routes(db, dependencies) {
  const list = [];
  const methods = ["get", "post", "patch", "delete"];
  const app = Object.fromEntries(
    methods.map((method) => [
      method,
      (path, options, handler) => {
        list.push({
          method: method.toUpperCase(),
          path,
          schema: options.schema ?? {},
          handler: handler ?? options,
        });
      },
    ]),
  );
  registerRoutes(app, db, dependencies);
  return list;
}

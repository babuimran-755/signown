import {clerkRoutes} from "./routes/clerk.ts";
import { Hono } from "hono";
import { cors } from "hono/cors";
import { apiError } from "./lib/errors.ts";
import { generateUuid } from "./lib/ids.ts";
import { authRoutes } from "./routes/auth.ts";
import { keyRoutes } from "./routes/keys.ts";
import { recordRoutes } from "./routes/records.ts";
import { verifyRoutes } from "./routes/verify.ts";
import type { AppVariables, Env } from "./types.ts";

const app = new Hono<{ Bindings: Env; Variables: AppVariables }>();

app.use("*", async (c, next) => {
  const ray = c.req.header("cf-ray") ?? generateUuid();
  c.set("requestId", ray);
  await next();
  c.header("X-Request-Id", ray);
  c.header("X-Content-Type-Options", "nosniff");
  c.header("Referrer-Policy", "no-referrer");
});

app.use("/v1/*", async (c, next) => {
  const allowed = (c.env.ALLOWED_ORIGINS ?? "")
    .split(",")
    .map((s) => s.trim())
    .filter(Boolean);

  return cors({
    origin: (origin) => (allowed.length === 0 || allowed.includes(origin) ? origin : null),
    allowMethods: ["GET", "POST", "PATCH", "OPTIONS"],
    allowHeaders: ["Content-Type", "Authorization", "X-Turnstile-Token"],
    maxAge: 600,
  })(c, next);
});

app.get("/v1/health", (c) => c.json({ ok: true, service: "signown-api", time: Date.now() }));

app.route("/v1", authRoutes);
app.route("/v1", clerkRoutes);
app.route("/v1", keyRoutes);
app.route("/v1", recordRoutes);
app.route("/v1", verifyRoutes);

app.notFound((c) => {
  if (c.req.path.startsWith("/v1/")) {
    return apiError(c, 404, "NOT_FOUND", "API endpoint not found.");
  }
  return c.env.ASSETS ? c.env.ASSETS.fetch(c.req.raw) : c.text("Not Found", 404);
});

app.onError((err, c) => {
  console.error("Unhandled error:", err);
  return apiError(c, 500, "INTERNAL_ERROR", "An unexpected error occurred.");
});

export default {
  fetch: app.fetch,
  async scheduled(_event: ScheduledEvent, env: Env, ctx: ExecutionContext) {
    // Daily cleanup of expired challenges to keep D1 lean without hot-path write overhead.
    ctx.waitUntil(
      env.DB.prepare("DELETE FROM challenges WHERE expires_at < ?1 LIMIT 5000")
        .bind(Date.now())
        .run(),
    );
  },
};

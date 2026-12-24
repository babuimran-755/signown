import { createMiddleware } from "hono/factory";
import { apiError } from "../lib/errors.ts";
import { verifySessionJwt } from "../lib/jwt.ts";
import type { AppVariables, Env } from "../types.ts";

const FRESH_AUTH_WINDOW_SECONDS = 15 * 60;

export const requireAuth = createMiddleware<{ Bindings: Env; Variables: AppVariables }>(
  async (c, next) => {
    const authHeader = c.req.header("authorization") ?? "";
    if (!authHeader.startsWith("Bearer ")) {
      return apiError(c, 401, "UNAUTHORIZED", "Missing Bearer access token.");
    }

    const token = authHeader.slice(7).trim();
    const payload = await verifySessionJwt(c.env.JWT_SECRET, token);
    if (!payload) {
      return apiError(c, 401, "INVALID_TOKEN", "Access token is invalid or expired.");
    }

    // Verify session_version against D1 so global logout / compromise invalidates immediately.
    const userRow = await c.env.DB.prepare(
      "SELECT session_version FROM users WHERE id = ?1",
    )
      .bind(payload.sub)
      .first<{ session_version: number }>();

    if (!userRow || userRow.session_version !== payload.sv) {
      return apiError(c, 401, "SESSION_REVOKED", "Session has been revoked. Please sign in again.");
    }

    c.set("auth", {
      userId: payload.sub,
      sessionVersion: payload.sv,
      authTime: payload.auth_time,
      tokenIssuedAt: payload.iat,
    });

    await next();
  },
);

export const requireFreshAuth = createMiddleware<{ Bindings: Env; Variables: AppVariables }>(
  async (c, next) => {
    const auth = c.get("auth");
    const nowSec = Math.floor(Date.now() / 1000);
    if (!auth || nowSec - auth.authTime > FRESH_AUTH_WINDOW_SECONDS) {
      return apiError(
        c,
        403,
        "REAUTH_REQUIRED",
        "Please sign in again with Google to perform this sensitive action.",
      );
    }
    await next();
  },
);

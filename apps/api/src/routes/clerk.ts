import { Hono } from "hono";
import { z } from "zod";
import { apiError } from "../lib/errors.ts";
import { base64UrlEncode } from "../lib/ids.ts";
import { accountSession } from "./auth.ts";
import type { AppVariables, Env } from "../types.ts";

// The browser handles Clerk credentials. Only the originating app has the PKCE verifier.
export const clerkRoutes = new Hono<{
  Bindings: Env;
  Variables: AppVariables;
}>();
const key = z.string().regex(/^[A-Za-z0-9_-]{43}$/);
function config(env: Env) {
  if (
    !env.CLERK_ISSUER ||
    !env.CLERK_CLIENT_ID ||
    !env.VERIFY_BASE_URL.startsWith("https://")
  )
    return null;
  const issuer = new URL(env.CLERK_ISSUER);
  if (issuer.protocol !== "https:") return null;
  return {
    issuer: issuer.origin,
    client_id: env.CLERK_CLIENT_ID,
    redirect_uri: new URL("/v1/auth/clerk/callback", env.VERIFY_BASE_URL).href,
  };
}
clerkRoutes.post("/auth/clerk/start", async (c) => {
  const cfg = config(c.env);
  if (!cfg)
    return apiError(
      c,
      503,
      "DISABLED",
      "Clerk is not configured. Offline signing is available.",
    );
  const parsed = z
    .object({ challenge: key })
    .safeParse(await c.req.json().catch(() => null));
  if (!parsed.success)
    return apiError(c, 400, "INVALID_REQUEST", "Missing sign-in challenge.");
  const url = new URL("/oauth/authorize", cfg.issuer);
  url.search = new URLSearchParams({
    client_id: cfg.client_id,
    redirect_uri: cfg.redirect_uri,
    response_type: "code",
    scope: "openid profile email",
    code_challenge: parsed.data.challenge,
    code_challenge_method: "S256",
    state: parsed.data.challenge,
  }).toString();
  return c.json({ url: url.href });
});
clerkRoutes.get("/auth/clerk/callback", (c) => {
  c.header("Cache-Control", "no-store");
  c.header("Content-Security-Policy", "default-src 'none'");
  const { code, state } = c.req.query();
  if (!key.safeParse(state).success || !code || code.length > 1024)
    return c.text("Login cancelled. Return to SignOwn.", 400);
  return c.text(
    "Return to SignOwn and paste this one-time code. Never share it.\n\n" +
      state +
      "." +
      code,
  );
});
clerkRoutes.post("/auth/clerk", async (c) => {
  const cfg = config(c.env);
  if (!cfg) return apiError(c, 503, "DISABLED", "Clerk is not configured.");
  const parsed = z
    .object({ code: z.string().max(1068), verifier: key })
    .safeParse(await c.req.json().catch(() => null));
  const denied = () =>
    apiError(
      c,
      401,
      "INVALID_CLERK_CODE",
      "Sign-in expired or invalid. Please retry.",
    );
  if (!parsed.success) return denied();
  const { code, verifier } = parsed.data;
  const expected = base64UrlEncode(
    new Uint8Array(
      await crypto.subtle.digest("SHA-256", new TextEncoder().encode(verifier)),
    ),
  );
  if (!code.startsWith(expected + ".") || !code.slice(44)) return denied();
  const headers: Record<string, string> = {
    "Content-Type": "application/x-www-form-urlencoded",
  };
  if (c.env.CLERK_CLIENT_SECRET)
    headers.Authorization =
      "Basic " + btoa(cfg.client_id + ":" + c.env.CLERK_CLIENT_SECRET);
  const token = await fetch(cfg.issuer + "/oauth/token", {
    method: "POST",
    redirect: "error",
    headers,
    body: new URLSearchParams({
      grant_type: "authorization_code",
      code: code.slice(44),
      code_verifier: verifier,
      client_id: cfg.client_id,
      redirect_uri: cfg.redirect_uri,
    }),
  });
  if (!token.ok) return denied();
  const bearer = z
    .object({ access_token: z.string().min(1) })
    .safeParse(await token.json());
  if (!bearer.success) return denied();
  const info = await fetch(cfg.issuer + "/oauth/userinfo", {
    redirect: "error",
    headers: { Authorization: "Bearer " + bearer.data.access_token },
  });
  if (!info.ok) return denied();
  const user = z
    .object({
      sub: z.string().min(1),
      name: z.string().nullish(),
      email: z.string().email(),
      email_verified: z.literal(true),
    })
    .safeParse(await info.json());
  if (!user.success) return denied();
  // Namespace external subjects. Never merge a Google user by email alone.
  return accountSession(c, {
    sub: "clerk:" + cfg.issuer + ":" + user.data.sub,
    email: user.data.email,
    name: user.data.name ?? undefined,
  });
});

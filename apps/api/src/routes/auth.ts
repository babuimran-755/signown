import {
  formatPublicSigner,
  GoogleAuthRequestSchema,
  UpdateMeRequestSchema,
} from "@signown/shared";
import { type Context,Hono } from "hono";
import { apiError } from "../lib/errors.ts";
import { verifyGoogleIdToken } from "../lib/google-jwks.ts";
import { generateUuid } from "../lib/ids.ts";
import { signSessionJwt } from "../lib/jwt.ts";
import { requireAuth } from "../middleware/auth.ts";
import type { AppVariables, Env } from "../types.ts";

export const authRoutes = new Hono<{ Bindings: Env; Variables: AppVariables }>();

interface UserRow {
  id: string;
  google_sub: string;
  email: string;
  email_verified: number;
  display_name: string;
  public_label: string | null;
  show_masked_email: number;
  session_version: number;
  created_at: number;
  updated_at: number;
}

function serializeUser(row: UserRow) {
  return {
    id: row.id,
    email: row.email,
    display_name: row.display_name,
    public_label: row.public_label,
    show_masked_email: row.show_masked_email === 1,
    public_preview: formatPublicSigner({
      displayName: row.display_name,
      email: row.email,
      publicLabel: row.public_label,
      showMaskedEmail: row.show_masked_email === 1,
    }),
    created_at: row.created_at,
  };
}

authRoutes.post("/auth/google", async (c) => {
  const parsed = GoogleAuthRequestSchema.safeParse(await c.req.json().catch(() => null));
  if (!parsed.success) {
    return apiError(c, 400, "INVALID_REQUEST", "Provide a valid Google id_token.");
  }

  const allowedClientIds = c.env.GOOGLE_CLIENT_IDS.split(",")
    .map((s) => s.trim())
    .filter(Boolean);

  if (allowedClientIds.length === 0) {
    return apiError(c, 500, "MISCONFIGURED", "GOOGLE_CLIENT_IDS is not configured.");
  }

  const claims = await verifyGoogleIdToken(parsed.data.id_token, allowedClientIds);
  if (!claims) {
    return apiError(c, 401, "INVALID_GOOGLE_TOKEN", "Google ID token verification failed.");
  }

  return accountSession(c,claims)
})

export async function accountSession(c:Context<{Bindings:Env;Variables:AppVariables}>,claims:{sub:string,email:string,name?:string,auth_time?:number,iat?:number}){
  const nowMs = Date.now();
  const displayName = claims.name?.trim() || claims.email.split("@")[0];
  const existing = await c.env.DB.prepare("SELECT * FROM users WHERE google_sub = ?1")
    .bind(claims.sub)
    .first<UserRow>();

  let user: UserRow;
  if (existing) {
    await c.env.DB.prepare(
      "UPDATE users SET email = ?1, email_verified = 1, display_name = ?2, updated_at = ?3 WHERE id = ?4",
    )
      .bind(claims.email.toLowerCase(), displayName, nowMs, existing.id)
      .run();
    user = {
      ...existing,
      email: claims.email.toLowerCase(),
      display_name: displayName,
      updated_at: nowMs,
    };
  } else {
    const userId = generateUuid();
    const country = (c.req.raw.cf as { country?: string } | undefined)?.country ?? null;
    await c.env.DB.batch([
      c.env.DB.prepare(
        `INSERT INTO users (id, google_sub, email, email_verified, display_name, session_version, created_at, updated_at)
         VALUES (?1, ?2, ?3, 1, ?4, 1, ?5, ?5)`,
      ).bind(userId, claims.sub, claims.email.toLowerCase(), displayName, nowMs),
      c.env.DB.prepare(
        `INSERT INTO audit_log (user_id, event_type, target_id, ip_country, created_at)
         VALUES (?1, 'USER_CREATED', ?1, ?2, ?3)`,
      ).bind(userId, country, nowMs),
    ]);
    user = {
      id: userId,
      google_sub: claims.sub,
      email: claims.email.toLowerCase(),
      email_verified: 1,
      display_name: displayName,
      public_label: null,
      show_masked_email: 1,
      session_version: 1,
      created_at: nowMs,
      updated_at: nowMs,
    };
  }

  const authTime = claims.auth_time ?? claims.iat ?? Math.floor(nowMs / 1000);
  const { token, expiresAtMs } = await signSessionJwt(c.env.JWT_SECRET, {
    sub: user.id,
    sv: user.session_version,
    auth_time: authTime,
  });

  return c.json({
    access_token: token,
    expires_at: expiresAtMs,
    user: serializeUser(user),
  });
}

authRoutes.post("/auth/logout-all", requireAuth, async (c) => {
  const { userId } = c.get("auth");
  const nowMs = Date.now();
  const country = (c.req.raw.cf as { country?: string } | undefined)?.country ?? null;

  await c.env.DB.batch([
    c.env.DB.prepare(
      "UPDATE users SET session_version = session_version + 1, updated_at = ?1 WHERE id = ?2",
    ).bind(nowMs, userId),
    c.env.DB.prepare(
      `INSERT INTO audit_log (user_id, event_type, target_id, ip_country, created_at)
       VALUES (?1, 'SESSION_INVALIDATED', ?1, ?2, ?3)`,
    ).bind(userId, country, nowMs),
  ]);

  return c.json({ ok: true });
});

authRoutes.get("/me", requireAuth, async (c) => {
  const { userId } = c.get("auth");
  const user = await c.env.DB.prepare("SELECT * FROM users WHERE id = ?1")
    .bind(userId)
    .first<UserRow>();
  if (!user) return apiError(c, 404, "USER_NOT_FOUND", "User account not found.");
  return c.json({ user: serializeUser(user) });
});

authRoutes.patch("/me", requireAuth, async (c) => {
  const { userId } = c.get("auth");
  const parsed = UpdateMeRequestSchema.safeParse(await c.req.json().catch(() => null));
  if (!parsed.success) {
    return apiError(c, 400, "INVALID_REQUEST", parsed.error.issues[0]?.message ?? "Invalid body.");
  }

  const user = await c.env.DB.prepare("SELECT * FROM users WHERE id = ?1")
    .bind(userId)
    .first<UserRow>();
  if (!user) return apiError(c, 404, "USER_NOT_FOUND", "User account not found.");

  const nextLabel =
    parsed.data.public_label === undefined ? user.public_label : parsed.data.public_label;
  const nextShowMasked =
    parsed.data.show_masked_email === undefined
      ? user.show_masked_email
      : parsed.data.show_masked_email
        ? 1
        : 0;
  const nowMs = Date.now();

  await c.env.DB.prepare(
    "UPDATE users SET public_label = ?1, show_masked_email = ?2, updated_at = ?3 WHERE id = ?4",
  )
    .bind(nextLabel, nextShowMasked, nowMs, userId)
    .run();

  return c.json({
    user: serializeUser({
      ...user,
      public_label: nextLabel,
      show_masked_email: nextShowMasked,
      updated_at: nowMs,
    }),
  });
});

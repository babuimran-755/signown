import {
  ClerkAuthRequestSchema,
  formatPublicSigner,
  UpdateMeRequestSchema,
} from "@signown/shared";
import { Hono } from "hono";
import {
  clerkAuthTime,
  clerkIssuerFromPublishableKey,
  fetchClerkProfile,
  verifyClerkSessionToken,
  type ClerkSessionClaims,
} from "../lib/clerk.ts";
import { apiError } from "../lib/errors.ts";
import { generateUuid } from "../lib/ids.ts";
import { signSessionJwt } from "../lib/jwt.ts";
import { requireAuth } from "../middleware/auth.ts";
import type { AppVariables, Env } from "../types.ts";

export const authRoutes = new Hono<{ Bindings: Env; Variables: AppVariables }>();

interface UserRow {
  id: string;
  clerk_user_id: string;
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

authRoutes.post("/auth/clerk", async (c) => {
  const parsed = ClerkAuthRequestSchema.safeParse(await c.req.json().catch(() => null));
  if (!parsed.success) {
    return apiError(c, 400, "INVALID_REQUEST", "Provide a valid Clerk session_token.");
  }

  const issuer = clerkIssuerFromPublishableKey(c.env.CLERK_PUBLISHABLE_KEY ?? "");
  if (!issuer || !c.env.CLERK_SECRET_KEY) {
    return apiError(c, 500, "MISCONFIGURED", "Clerk keys are not configured.");
  }

  const authorizedParties = (c.env.ALLOWED_ORIGINS ?? "")
    .split(",")
    .map((s) => s.trim())
    .filter(Boolean);

  let claims: ClerkSessionClaims | null;
  try {
    claims = await verifyClerkSessionToken(parsed.data.session_token, issuer, authorizedParties);
  } catch (err) {
    console.error("Clerk key lookup failed:", err);
    return apiError(c, 503, "CLERK_UNAVAILABLE", "Sign-in is temporarily unavailable. Try again.");
  }
  if (!claims) {
    return apiError(c, 401, "INVALID_CLERK_TOKEN", "Clerk session verification failed.");
  }

  const lookup = await fetchClerkProfile(c.env.CLERK_SECRET_KEY, claims.sub);
  if (!lookup.ok) {
    switch (lookup.reason) {
      case "NO_VERIFIED_EMAIL":
        return apiError(c, 403, "EMAIL_REQUIRED", "Verify an email address on your account first.");
      case "ACCOUNT_BLOCKED":
        return apiError(c, 403, "ACCOUNT_BLOCKED", "This account is blocked.");
      case "UNAVAILABLE":
        return apiError(c, 503, "CLERK_UNAVAILABLE", "Sign-in is temporarily unavailable. Try again.");
    }
  }
  const { email, displayName } = lookup.profile;

  const nowMs = Date.now();
  const existing = await c.env.DB.prepare("SELECT * FROM users WHERE clerk_user_id = ?1")
    .bind(claims.sub)
    .first<UserRow>();

  let user: UserRow;
  if (existing) {
    await c.env.DB.prepare(
      "UPDATE users SET email = ?1, email_verified = 1, display_name = ?2, updated_at = ?3 WHERE id = ?4",
    )
      .bind(email, displayName, nowMs, existing.id)
      .run();
    user = {
      ...existing,
      email,
      display_name: displayName,
      updated_at: nowMs,
    };
  } else {
    const userId = generateUuid();
    const country = (c.req.raw.cf as { country?: string } | undefined)?.country ?? null;
    await c.env.DB.batch([
      c.env.DB.prepare(
        `INSERT INTO users (id, clerk_user_id, email, email_verified, display_name, session_version, created_at, updated_at)
         VALUES (?1, ?2, ?3, 1, ?4, 1, ?5, ?5)`,
      ).bind(userId, claims.sub, email, displayName, nowMs),
      c.env.DB.prepare(
        `INSERT INTO audit_log (user_id, event_type, target_id, ip_country, created_at)
         VALUES (?1, 'USER_CREATED', ?1, ?2, ?3)`,
      ).bind(userId, country, nowMs),
    ]);
    user = {
      id: userId,
      clerk_user_id: claims.sub,
      email,
      email_verified: 1,
      display_name: displayName,
      public_label: null,
      show_masked_email: 1,
      session_version: 1,
      created_at: nowMs,
      updated_at: nowMs,
    };
  }

  const { token, expiresAtMs } = await signSessionJwt(c.env.JWT_SECRET, {
    sub: user.id,
    sv: user.session_version,
    auth_time: clerkAuthTime(claims),
  });

  return c.json({
    access_token: token,
    expires_at: expiresAtMs,
    user: serializeUser(user),
  });
});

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

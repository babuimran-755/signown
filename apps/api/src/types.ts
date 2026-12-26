export interface Env {
  DB: D1Database;
  ASSETS?: Fetcher;
  JWT_SECRET: string;
  CLERK_PUBLISHABLE_KEY: string; // pk_test_... / pk_live_... (public; also identifies the token issuer)
  CLERK_SECRET_KEY: string; // sk_... (Worker secret; used only to read the signed-in user's name + email)
  VERIFY_BASE_URL: string;
  TURNSTILE_ENABLED?: string;
  TURNSTILE_SECRET_KEY?: string;
  ALLOWED_ORIGINS?: string;
}

export interface AuthContext {
  userId: string;
  sessionVersion: number;
  authTime: number; // epoch seconds at which the user last signed in
  tokenIssuedAt: number; // epoch seconds
}

export type AppVariables = {
  auth: AuthContext;
  requestId: string;
};

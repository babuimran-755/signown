export interface Env {
  DB: D1Database;
  ASSETS?: Fetcher;
  JWT_SECRET: string;
  GOOGLE_CLIENT_IDS: string; // comma-separated OAuth client IDs
  VERIFY_BASE_URL: string;
  TURNSTILE_ENABLED?: string;
  TURNSTILE_SECRET_KEY?: string;
  ALLOWED_ORIGINS?: string;
}

export interface AuthContext {
  userId: string;
  sessionVersion: number;
  authTime: number; // epoch seconds of Google authentication
  tokenIssuedAt: number; // epoch seconds
}

export type AppVariables = {
  auth: AuthContext;
  requestId: string;
};

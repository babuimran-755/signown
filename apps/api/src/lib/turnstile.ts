import type { Env } from "../types.ts";

const TURNSTILE_VERIFY_URL = "https://challenges.cloudflare.com/turnstile/v0/siteverify";

export async function verifyTurnstileToken(
  env: Env,
  token: string | undefined,
  remoteIp: string | null,
): Promise<boolean> {
  if (env.TURNSTILE_ENABLED !== "true") {
    return true;
  }
  if (!token || !env.TURNSTILE_SECRET_KEY) {
    return false;
  }

  try {
    const form = new URLSearchParams();
    form.set("secret", env.TURNSTILE_SECRET_KEY);
    form.set("response", token);
    if (remoteIp) form.set("remoteip", remoteIp);

    const res = await fetch(TURNSTILE_VERIFY_URL, {
      method: "POST",
      body: form,
    });
    if (!res.ok) return false;

    const data = (await res.json()) as { success?: boolean };
    return data.success === true;
  } catch {
    return false;
  }
}

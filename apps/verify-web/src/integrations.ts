/**
 * Lazy loaders for Cloudflare Turnstile and Clerk.
 * Scripts are only injected when the corresponding site/publishable key is configured,
 * keeping initial page loads ultra-fast and avoiding external requests in local dev.
 */

interface TurnstileApi {
  render: (
    container: HTMLElement | string,
    options: {
      sitekey: string;
      callback?: (token: string) => void;
      "expired-callback"?: () => void;
      "error-callback"?: () => void;
      theme?: "light" | "dark" | "auto";
    },
  ) => string;
  reset: (widgetId?: string) => void;
}

/** The small part of ClerkJS this page uses. */
export interface ClerkClient {
  load: () => Promise<void>;
  session: { getToken: () => Promise<string | null> } | null | undefined;
  redirectToSignIn: (options: {
    signInFallbackRedirectUrl: string;
    signUpFallbackRedirectUrl: string;
  }) => Promise<unknown>;
  signOut: () => Promise<void>;
}

declare global {
  interface Window {
    turnstile?: TurnstileApi;
    Clerk?: ClerkClient;
  }
}

const scriptPromises = new Map<string, Promise<void>>();

function loadScriptOnce(src: string, attributes: Record<string, string> = {}): Promise<void> {
  const existing = scriptPromises.get(src);
  if (existing) return existing;

  const promise = new Promise<void>((resolve, reject) => {
    const script = document.createElement("script");
    script.src = src;
    script.async = true;
    script.defer = true;
    for (const [name, value] of Object.entries(attributes)) script.setAttribute(name, value);
    script.onload = () => resolve();
    script.onerror = () => {
      scriptPromises.delete(src);
      reject(new Error(`Failed to load ${src}`));
    };
    document.head.appendChild(script);
  });

  scriptPromises.set(src, promise);
  return promise;
}

/**
 * Renders a Turnstile challenge inside `container` and resolves with the token.
 * Resolves to `null` when no site key is configured (local dev mode).
 */
export async function obtainTurnstileToken(
  container: HTMLElement,
  siteKey: string | undefined,
): Promise<string | null> {
  if (!siteKey) return null;

  await loadScriptOnce("https://challenges.cloudflare.com/turnstile/v0/api.js?render=explicit");
  if (!window.turnstile) {
    throw new Error("Turnstile failed to initialize.");
  }

  return new Promise<string>((resolve, reject) => {
    container.innerHTML = "";
    window.turnstile!.render(container, {
      sitekey: siteKey,
      theme: "light",
      callback: (token) => resolve(token),
      "error-callback": () => reject(new Error("Human verification failed. Please retry.")),
    });
  });
}

let clerkPromise: Promise<ClerkClient> | null = null;

/**
 * Loads ClerkJS from the instance's own Frontend API host, which is encoded in the publishable
 * key. Returns null when no key is configured.
 */
export function loadClerk(publishableKey: string | undefined): Promise<ClerkClient> | null {
  if (!publishableKey) return null;
  clerkPromise ??= (async () => {
    const host = atob(publishableKey.split("_")[2] ?? "").replace(/\$$/, "");
    if (!/^[a-z0-9.-]+$/i.test(host)) throw new Error("VITE_CLERK_PUBLISHABLE_KEY is not valid.");
    await loadScriptOnce(`https://${host}/npm/@clerk/clerk-js@6/dist/clerk.browser.js`, {
      crossorigin: "anonymous",
      "data-clerk-publishable-key": publishableKey,
    });
    if (!window.Clerk) throw new Error("Clerk failed to load.");
    await window.Clerk.load();
    return window.Clerk;
  })().catch((err: unknown) => {
    clerkPromise = null;
    throw err;
  });
  return clerkPromise;
}

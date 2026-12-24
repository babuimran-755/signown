/**
 * Lazy loaders for Cloudflare Turnstile and Google Identity Services (GIS).
 * Scripts are only injected when the corresponding site/client key is configured,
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

interface GoogleAccountsId {
  initialize: (config: {
    client_id: string;
    callback: (response: { credential: string }) => void;
    auto_select?: boolean;
  }) => void;
  renderButton: (
    parent: HTMLElement,
    options: {
      theme?: "outline" | "filled_blue" | "filled_black";
      size?: "large" | "medium" | "small";
      text?: "signin_with" | "continue_with";
      shape?: "rectangular" | "pill";
      width?: number;
    },
  ) => void;
}

declare global {
  interface Window {
    turnstile?: TurnstileApi;
    google?: { accounts?: { id?: GoogleAccountsId } };
  }
}

const scriptPromises = new Map<string, Promise<void>>();

function loadScriptOnce(src: string): Promise<void> {
  const existing = scriptPromises.get(src);
  if (existing) return existing;

  const promise = new Promise<void>((resolve, reject) => {
    const script = document.createElement("script");
    script.src = src;
    script.async = true;
    script.defer = true;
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

/**
 * Renders Google's Sign-In button inside `container` and invokes `onCredential`
 * with the Google ID token JWT. Returns `false` if no Google Client ID is configured.
 */
export async function renderGoogleSignInButton(
  container: HTMLElement,
  clientId: string | undefined,
  onCredential: (idToken: string) => void,
): Promise<boolean> {
  if (!clientId) return false;

  await loadScriptOnce("https://accounts.google.com/gsi/client");
  const gsi = window.google?.accounts?.id;
  if (!gsi) {
    throw new Error("Google Identity Services failed to load.");
  }

  container.innerHTML = "";
  gsi.initialize({
    client_id: clientId,
    callback: (response) => {
      if (response.credential) onCredential(response.credential);
    },
  });
  gsi.renderButton(container, {
    theme: "outline",
    size: "large",
    text: "continue_with",
    shape: "rectangular",
  });
  return true;
}

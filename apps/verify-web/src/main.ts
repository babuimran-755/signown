import {
  evaluateVerificationVerdict,
  type VerificationVerdict,
  type VerifyResponse,
} from "@signown/shared";
import { escapeHtml, formatTimestamp, sha256FileHex } from "./hash.ts";
import { loadClerk, obtainTurnstileToken } from "./integrations.ts";

const appEl = document.getElementById("app") as HTMLElement;

const API_BASE = (import.meta.env.VITE_API_BASE as string | undefined)?.replace(/\/+$/, "") ?? "";
const CLERK_PUBLISHABLE_KEY =
  (import.meta.env.VITE_CLERK_PUBLISHABLE_KEY as string | undefined)?.trim() || undefined;
const TURNSTILE_SITE_KEY = (import.meta.env.VITE_TURNSTILE_SITE_KEY as string | undefined)?.trim() || undefined;

const SESSION_TOKEN_KEY = "signown_session_jwt";

function getStoredToken(): string | null {
  try {
    return sessionStorage.getItem(SESSION_TOKEN_KEY);
  } catch {
    return null;
  }
}

function setStoredToken(token: string | null) {
  try {
    if (token) sessionStorage.setItem(SESSION_TOKEN_KEY, token);
    else sessionStorage.removeItem(SESSION_TOKEN_KEY);
  } catch {
    // ignore storage errors in restricted contexts
  }
}

function navigate(path: string) {
  history.pushState({}, "", path);
  renderRoute();
}

document.addEventListener("click", (e) => {
  const target = (e.target as HTMLElement).closest("a[data-link]") as HTMLAnchorElement | null;
  if (target) {
    e.preventDefault();
    navigate(target.getAttribute("href") ?? "/");
  }
});

window.addEventListener("popstate", renderRoute);

function renderHome() {
  appEl.innerHTML = `
    <section class="card">
      <div class="badge-privacy">Local-Only Hashing · No PDF Upload</div>
      <h1>Verify a SignOwn PDF</h1>
      <p>
        Scan the QR code printed on a signed PDF, or paste its Record ID below. Your PDF stays on
        your device — we compare its SHA-256 fingerprint locally against the SignOwn ledger.
      </p>
      <form id="lookup-form" class="field">
        <label for="record-id">Record ID</label>
        <input id="record-id" type="text" placeholder="e.g. K7P2M9X4Q8R5T3W6" required autocomplete="off" />
        <button class="btn" type="submit">Check Record</button>
      </form>
    </section>
  `;

  const form = document.getElementById("lookup-form") as HTMLFormElement;
  form.addEventListener("submit", (e) => {
    e.preventDefault();
    const id = (document.getElementById("record-id") as HTMLInputElement).value
      .trim()
      .toUpperCase();
    if (id) navigate(`/r/${encodeURIComponent(id)}`);
  });
}

function renderVerdictBox(
  verdict: VerificationVerdict,
  record: VerifyResponse | null,
  localHash: string,
): string {
  switch (verdict) {
    case "MATCH_VALID":
      return `
        <div class="verdict match-valid">
          <h2>Verified Match</h2>
          <p>This PDF is byte-identical to the document registered by <strong>${escapeHtml(record!.signer.display_name)}</strong> on ${formatTimestamp(record!.signed_at)}. The signing device key is active.</p>
          <p class="mono">SHA-256: ${escapeHtml(localHash)}</p>
        </div>
      `;
    case "MATCH_KEY_REVOKED_AFTER_SIGN":
      return `
        <div class="verdict match-revoked">
          <h2>Match — Signing Key Later Revoked</h2>
          <p>This PDF matches the record signed on ${formatTimestamp(record!.signed_at)}, <strong>before</strong> the signer revoked this device key on ${formatTimestamp(record!.key.revoked_at!)}.</p>
          <p>Confirm with the sender if you were not expecting an older signature from that device.</p>
          <p class="mono">SHA-256: ${escapeHtml(localHash)}</p>
        </div>
      `;
    case "MATCH_RECORD_WITHDRAWN":
      return `
        <div class="verdict match-withdrawn">
          <h2>Record Withdrawn by Signer</h2>
          <p>This file matches the recorded hash, but the signer withdrew this record on ${formatTimestamp(record!.withdrawn_at ?? record!.signed_at)}.</p>
          ${record!.withdrawn_reason ? `<p>Reason: ${escapeHtml(record!.withdrawn_reason)}</p>` : ""}
          <p class="mono">SHA-256: ${escapeHtml(localHash)}</p>
        </div>
      `;
    case "MISMATCH_TAMPERED":
      return `
        <div class="verdict mismatch">
          <h2>Mismatch — File Modified</h2>
          <p>Do <strong>not</strong> trust this file as unmodified. Even a 1-byte change, annotation, or re-save breaks the cryptographic match.</p>
          <p class="mono">Your file: ${escapeHtml(localHash)}</p>
          <p class="mono">Recorded:  ${escapeHtml(record!.final_sha256)}</p>
        </div>
      `;
    case "NOT_FOUND":
    default:
      return `
        <div class="verdict not-found">
          <h2>Record Not Found</h2>
          <p>No signing record exists for this ID.</p>
        </div>
      `;
  }
}

async function renderVerifyPage(recordId: string) {
  appEl.innerHTML = `
    <section class="card">
      <div class="badge-privacy">Local-Only Hashing · No PDF Upload</div>
      <h1>Record <span class="mono">${escapeHtml(recordId)}</span></h1>
      <p id="status">${TURNSTILE_SITE_KEY ? "Complete the quick check below to load this record." : "Loading signing record…"}</p>
      <div id="turnstile-container" class="${TURNSTILE_SITE_KEY ? "turnstile-box" : ""}"></div>
    </section>
  `;

  const statusEl = document.getElementById("status") as HTMLElement;
  const turnstileEl = document.getElementById("turnstile-container") as HTMLElement;

  let record: VerifyResponse | null = null;
  try {
    const turnstileToken = await obtainTurnstileToken(turnstileEl, TURNSTILE_SITE_KEY);
    if (turnstileToken) {
      statusEl.textContent = "Loading signing record…";
    }

    const headers: Record<string, string> = {};
    if (turnstileToken) headers["X-Turnstile-Token"] = turnstileToken;

    const res = await fetch(`${API_BASE}/v1/verify/${encodeURIComponent(recordId)}`, { headers });
    if (res.status === 404) {
      appEl.innerHTML = `
        <section class="card">
          <h1>Record Not Found</h1>
          ${renderVerdictBox("NOT_FOUND", null, "")}
          <a class="btn" href="/" data-link>Verify Another</a>
        </section>
      `;
      return;
    }
    if (!res.ok) {
      const errBody = (await res.json().catch(() => null)) as { error?: { message?: string } } | null;
      throw new Error(errBody?.error?.message ?? `Request failed (HTTP ${res.status})`);
    }
    record = (await res.json()) as VerifyResponse;
  } catch (err) {
    appEl.innerHTML = `
      <section class="card">
        <h1>Could Not Load Record</h1>
        <p>${escapeHtml(err instanceof Error ? err.message : "Network error")}</p>
        <div class="btn-row">
          <button class="btn" id="retry-btn" type="button">Retry</button>
          <a class="btn btn-secondary" href="/" data-link>Back</a>
        </div>
      </section>
    `;
    document.getElementById("retry-btn")?.addEventListener("click", () => void renderVerifyPage(recordId));
    return;
  }

  const signerSubtitle = record.signer.masked_email
    ? `${escapeHtml(record.signer.display_name)} (${escapeHtml(record.signer.masked_email)})`
    : escapeHtml(record.signer.display_name);

  appEl.innerHTML = `
    <section class="card">
      <div class="badge-privacy">Local-Only Hashing · No PDF Upload</div>
      <h1>Verify Signed PDF</h1>
      <p>Select the exact PDF file you received. It will be hashed in your browser and compared with the recorded fingerprint.</p>

      <div class="meta-grid">
        <div class="meta-item">
          <strong>Signer</strong>
          <span>${signerSubtitle}</span>
        </div>
        <div class="meta-item">
          <strong>Signed At</strong>
          <span>${formatTimestamp(record.signed_at)}</span>
        </div>
        <div class="meta-item">
          <strong>Device Key</strong>
          <span>${escapeHtml(record.key.device_label)} · ${escapeHtml(record.key.status)}</span>
        </div>
        <div class="meta-item">
          <strong>Key Fingerprint</strong>
          <span class="mono">${escapeHtml(record.key.fingerprint)}</span>
        </div>
        <div class="meta-item">
          <strong>Protection Layers</strong>
          <span>${record.pdf_sig_embedded ? "Ledger hash + QR + Embedded CMS/PAdES" : "Ledger hash + QR"}</span>
        </div>
      </div>

      <label id="dropzone" class="dropzone" for="pdf-input">
        <strong>Click to choose PDF</strong> or drag &amp; drop it here
        <p style="font-size:0.84rem;margin-top:0.35rem;">Never uploaded — processed strictly in memory.</p>
        <input id="pdf-input" type="file" accept="application/pdf,.pdf" hidden />
      </label>

      <div id="result"></div>
      <p class="notice">${escapeHtml(record.trust_notice)}</p>
    </section>
  `;

  const resultEl = document.getElementById("result") as HTMLElement;
  const dropzone = document.getElementById("dropzone") as HTMLElement;
  const fileInput = document.getElementById("pdf-input") as HTMLInputElement;

  const handleFile = async (file: File) => {
    resultEl.innerHTML = `<p style="margin-top:1rem;">Computing SHA-256 locally for <strong>${escapeHtml(file.name)}</strong>…</p>`;
    try {
      const localHash = await sha256FileHex(file);
      const verdict = evaluateVerificationVerdict(record, localHash);
      resultEl.innerHTML = renderVerdictBox(verdict, record, localHash);
    } catch (err) {
      resultEl.innerHTML = `<div class="verdict mismatch"><h2>Error</h2><p>${escapeHtml(err instanceof Error ? err.message : "Could not read file")}</p></div>`;
    }
  };

  fileInput.addEventListener("change", () => {
    const file = fileInput.files?.[0];
    if (file) void handleFile(file);
  });

  dropzone.addEventListener("dragover", (e) => {
    e.preventDefault();
    dropzone.classList.add("dragover");
  });
  dropzone.addEventListener("dragleave", () => dropzone.classList.remove("dragover"));
  dropzone.addEventListener("drop", (e) => {
    e.preventDefault();
    dropzone.classList.remove("dragover");
    const file = e.dataTransfer?.files?.[0];
    if (file) void handleFile(file);
  });
}

interface AccountUser {
  id: string;
  email: string;
  display_name: string;
  public_label: string | null;
  show_masked_email: boolean;
  public_preview: { display_name: string; masked_email: string | null };
}

interface AccountKey {
  id: string;
  device_label: string;
  key_fingerprint: string;
  status: string;
  hardware_backed: string;
  created_at: number;
  revoked_at: number | null;
}

interface AccountRecord {
  record_id: string;
  doc_label: string | null;
  status: string;
  signed_at: number;
  device_label: string;
  key_status: string;
}

async function renderAccountPage() {
  const token = getStoredToken();
  appEl.innerHTML = `
    <section class="card">
      <h1>Account &amp; Lost-Device Revocation</h1>
      <p>
        Sign in to revoke a lost or stolen device key, manage your public signer
        privacy label, or withdraw a document signed by mistake.
      </p>
      <div id="auth-panel" style="margin-top:1rem;">
        <button id="signin-btn" class="btn" type="button" hidden>Sign In</button>
        <p id="auth-status" style="margin-top:0.5rem;font-size:0.88rem;"></p>
        <details class="dev-toggle">
          <summary>Developer JWT sign-in (local testing)</summary>
          <div class="field">
            <label for="token-input">SignOwn Access Token</label>
            <input id="token-input" type="text" placeholder="Paste short-lived HS256 JWT" />
            <button id="save-token-btn" class="btn btn-secondary" type="button">Use Token</button>
          </div>
        </details>
      </div>
      <div id="dashboard" style="margin-top:1rem;"></div>
    </section>
  `;

  const authStatus = document.getElementById("auth-status") as HTMLElement;
  const signInBtn = document.getElementById("signin-btn") as HTMLButtonElement;
  const dashboard = document.getElementById("dashboard") as HTMLElement;

  const accountUrl = `${window.location.origin}/account`;
  const startSignIn = async () => {
    const clerk = await loadClerk(CLERK_PUBLISHABLE_KEY);
    await clerk?.redirectToSignIn({
      signInFallbackRedirectUrl: accountUrl,
      signUpFallbackRedirectUrl: accountUrl,
    });
  };

  const signOutHere = async () => {
    setStoredToken(null);
    const clerk = await loadClerk(CLERK_PUBLISHABLE_KEY);
    await clerk?.signOut();
  };

  /** Sensitive actions need a sign-in from the last 15 minutes; a new session provides one. */
  const explainFailure = async (action: string, res: Response) => {
    const body = (await res.json().catch(() => null)) as {
      error?: { code?: string; message?: string };
    } | null;
    if (body?.error?.code === "REAUTH_REQUIRED" && CLERK_PUBLISHABLE_KEY) {
      if (confirm(`${action} needs a recent sign-in. Sign in again now?`)) {
        await signOutHere();
        await startSignIn();
      }
      return;
    }
    alert(`${action} failed: ${body?.error?.message ?? `HTTP ${res.status}`}`);
  };

  const loadDashboard = async (activeToken: string) => {
    dashboard.innerHTML = "<p>Loading account…</p>";
    const headers = { Authorization: `Bearer ${activeToken}` };

    const [meRes, keysRes, recordsRes] = await Promise.all([
      fetch(`${API_BASE}/v1/me`, { headers }),
      fetch(`${API_BASE}/v1/keys`, { headers }),
      fetch(`${API_BASE}/v1/records?limit=10`, { headers }),
    ]);

    if (meRes.status === 401) {
      setStoredToken(null);
      signInBtn.hidden = !CLERK_PUBLISHABLE_KEY;
      dashboard.innerHTML = `<div class="verdict match-revoked"><p>Session expired. Please sign in again.</p></div>`;
      return;
    }

    if (!meRes.ok || !keysRes.ok) {
      dashboard.innerHTML = `<div class="verdict mismatch"><p>Could not load account data (HTTP ${meRes.status}).</p></div>`;
      return;
    }

    const { user } = (await meRes.json()) as { user: AccountUser };
    const { keys } = (await keysRes.json()) as { keys: AccountKey[] };
    const recordsData = recordsRes.ok
      ? ((await recordsRes.json()) as { records: AccountRecord[] })
      : { records: [] };

    const preview = user.public_preview.masked_email
      ? `${escapeHtml(user.public_preview.display_name)} (${escapeHtml(user.public_preview.masked_email)})`
      : escapeHtml(user.public_preview.display_name);

    dashboard.innerHTML = `
      <hr class="section-divider" />
      <div class="btn-row" style="justify-content:space-between;">
        <div>
          <strong>${escapeHtml(user.display_name)}</strong>
          <p style="font-size:0.84rem;">Public verify pages show: <strong>${preview}</strong></p>
        </div>
        <div class="btn-row">
          <button id="signout-btn" class="btn btn-secondary" type="button">Sign Out</button>
          <button id="logout-all-btn" class="btn btn-danger" type="button">Revoke All Sessions</button>
        </div>
      </div>

      <form id="privacy-form" class="field">
        <label for="public-label">Custom Public Label (optional — leave blank for abbreviated name)</label>
        <input id="public-label" type="text" maxlength="60" value="${escapeHtml(user.public_label ?? "")}" placeholder="e.g. Muhammad I." />
        <label class="checkbox-row">
          <input id="show-masked-email" type="checkbox" ${user.show_masked_email ? "checked" : ""} />
          <span>Show masked email on public verification pages</span>
        </label>
        <button class="btn btn-secondary" type="submit">Save Privacy Setting</button>
        <span id="privacy-status" style="margin-left:0.6rem;font-size:0.85rem;color:var(--muted);"></span>
      </form>

      <hr class="section-divider" />
      <h2 style="font-size:1.15rem;margin:0 0 0.5rem;">Registered Device Keys</h2>
      ${
        keys.length === 0
          ? "<p>No device keys registered yet. Sign in from the SignOwn Android app to enroll your device.</p>"
          : keys
              .map(
                (k) => `
          <div class="key-row">
            <div>
              <strong>${escapeHtml(k.device_label)}</strong> (${escapeHtml(k.hardware_backed)})<br/>
              <span class="mono">${escapeHtml(k.key_fingerprint.slice(0, 16))}</span><br/>
              <span style="font-size:0.84rem;color:var(--muted);">
                Status: <strong>${escapeHtml(k.status)}</strong>${k.revoked_at ? ` · Revoked ${formatTimestamp(k.revoked_at)}` : ""}
              </span>
            </div>
            ${
              k.status === "ACTIVE"
                ? `<div class="btn-row">
                    <select data-reason-for="${escapeHtml(k.id)}" style="width:auto;">
                      <option value="LOST_DEVICE">Lost device</option>
                      <option value="STOLEN_DEVICE">Stolen device</option>
                      <option value="SUSPECTED_COMPROMISE">Suspected compromise</option>
                      <option value="ROTATED">Replaced phone</option>
                    </select>
                    <button class="btn btn-danger" style="margin-top:0;" data-revoke="${escapeHtml(k.id)}">Revoke</button>
                  </div>`
                : ""
            }
          </div>
        `,
              )
              .join("")
      }

      <hr class="section-divider" />
      <h2 style="font-size:1.15rem;margin:0 0 0.5rem;">Recent Signing Records</h2>
      ${
        recordsData.records.length === 0
          ? "<p>No signed documents yet.</p>"
          : recordsData.records
              .map(
                (r) => `
          <div class="key-row">
            <div>
              <a class="mono" href="/r/${encodeURIComponent(r.record_id)}" data-link>${escapeHtml(r.record_id)}</a>
              ${r.doc_label ? ` — ${escapeHtml(r.doc_label)}` : ""}<br/>
              <span style="font-size:0.84rem;color:var(--muted);">
                ${formatTimestamp(r.signed_at)} · ${escapeHtml(r.device_label)} · <strong>${escapeHtml(r.status)}</strong>
              </span>
            </div>
            ${
              r.status === "VALID"
                ? `<button class="btn btn-secondary" style="margin-top:0;" data-withdraw="${escapeHtml(r.record_id)}">Withdraw</button>`
                : ""
            }
          </div>
        `,
              )
              .join("")
      }
    `;

    document.getElementById("signout-btn")?.addEventListener("click", async () => {
      await signOutHere().catch(() => undefined);
      void renderAccountPage();
    });

    document.getElementById("logout-all-btn")?.addEventListener("click", async () => {
      if (!confirm("Sign out of every device and invalidate all active tokens?")) return;
      const r = await fetch(`${API_BASE}/v1/auth/logout-all`, { method: "POST", headers });
      if (r.ok) {
        await signOutHere().catch(() => undefined);
        signInBtn.hidden = !CLERK_PUBLISHABLE_KEY;
        authStatus.textContent = "All sessions invalidated. Sign in again to continue.";
        dashboard.innerHTML = "";
      }
    });

    document.getElementById("privacy-form")?.addEventListener("submit", async (e) => {
      e.preventDefault();
      const labelVal = (document.getElementById("public-label") as HTMLInputElement).value.trim();
      const showMasked = (document.getElementById("show-masked-email") as HTMLInputElement).checked;
      const statusSpan = document.getElementById("privacy-status") as HTMLElement;
      statusSpan.textContent = "Saving…";
      const r = await fetch(`${API_BASE}/v1/me`, {
        method: "PATCH",
        headers: { ...headers, "Content-Type": "application/json" },
        body: JSON.stringify({
          public_label: labelVal.length > 0 ? labelVal : null,
          show_masked_email: showMasked,
        }),
      });
      if (r.ok) {
        statusSpan.textContent = "Saved.";
        await loadDashboard(activeToken);
      } else {
        statusSpan.textContent = `Error (HTTP ${r.status})`;
      }
    });

    dashboard.querySelectorAll<HTMLButtonElement>("button[data-revoke]").forEach((btn) => {
      btn.addEventListener("click", async () => {
        const keyId = btn.dataset.revoke!;
        const reasonSelect = dashboard.querySelector<HTMLSelectElement>(
          `select[data-reason-for="${CSS.escape(keyId)}"]`,
        );
        const reason = reasonSelect?.value ?? "LOST_DEVICE";
        if (!confirm(`Revoke key ${keyId.slice(0, 8)}… (${reason})? It will no longer be able to sign new PDFs.`)) {
          return;
        }
        btn.disabled = true;
        const r = await fetch(`${API_BASE}/v1/keys/${encodeURIComponent(keyId)}/revoke`, {
          method: "POST",
          headers: { ...headers, "Content-Type": "application/json" },
          body: JSON.stringify({ reason }),
        });
        if (r.ok) {
          await loadDashboard(activeToken);
        } else {
          btn.disabled = false;
          await explainFailure("Revoking this key", r);
        }
      });
    });

    dashboard.querySelectorAll<HTMLButtonElement>("button[data-withdraw]").forEach((btn) => {
      btn.addEventListener("click", async () => {
        const recordId = btn.dataset.withdraw!;
        const reason = prompt("Reason for withdrawing this signing record:", "Signed wrong file");
        if (!reason || reason.trim().length < 2) return;
        btn.disabled = true;
        const r = await fetch(`${API_BASE}/v1/records/${encodeURIComponent(recordId)}/withdraw`, {
          method: "POST",
          headers: { ...headers, "Content-Type": "application/json" },
          body: JSON.stringify({ reason: reason.trim() }),
        });
        if (r.ok) {
          await loadDashboard(activeToken);
        } else {
          btn.disabled = false;
          await explainFailure("Withdrawing this record", r);
        }
      });
    });
  };

  document.getElementById("save-token-btn")?.addEventListener("click", () => {
    const manual = (document.getElementById("token-input") as HTMLInputElement).value.trim();
    if (manual) {
      setStoredToken(manual);
      void loadDashboard(manual);
    }
  });

  signInBtn.addEventListener("click", () => {
    startSignIn().catch((err: unknown) => {
      authStatus.textContent = err instanceof Error ? err.message : "Could not start sign-in.";
    });
  });

  if (token) {
    await loadDashboard(token);
    return;
  }

  const clerkLoading = loadClerk(CLERK_PUBLISHABLE_KEY);
  if (!clerkLoading) {
    authStatus.textContent = "Sign-in activates once VITE_CLERK_PUBLISHABLE_KEY is configured.";
    return;
  }

  try {
    authStatus.textContent = "Checking sign-in…";
    const clerk = await clerkLoading;
    const sessionToken = (await clerk.session?.getToken()) ?? null;
    if (!sessionToken) {
      authStatus.textContent = "";
      signInBtn.hidden = false;
      return;
    }
    const res = await fetch(`${API_BASE}/v1/auth/clerk`, {
      method: "POST",
      headers: { "Content-Type": "application/json" },
      body: JSON.stringify({ session_token: sessionToken }),
    });
    if (!res.ok) {
      const body = (await res.json().catch(() => null)) as { error?: { message?: string } } | null;
      throw new Error(body?.error?.message ?? `Sign-in failed (HTTP ${res.status}).`);
    }
    const data = (await res.json()) as { access_token: string };
    setStoredToken(data.access_token);
    authStatus.textContent = "";
    await loadDashboard(data.access_token);
  } catch (err) {
    authStatus.textContent = err instanceof Error ? err.message : "Could not load sign-in.";
    signInBtn.hidden = false;
  }
}

function renderRoute() {
  const path = window.location.pathname;
  if (path.startsWith("/r/")) {
    const recordId = decodeURIComponent(path.slice(3)).replace(/\/+$/, "").toUpperCase();
    void renderVerifyPage(recordId);
  } else if (path === "/account") {
    void renderAccountPage();
  } else {
    renderHome();
  }
}

renderRoute();

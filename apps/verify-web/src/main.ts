import {
  evaluateVerificationVerdict,
  type VerificationVerdict,
  type VerifyResponse,
} from "@signown/shared";
import { escapeHtml, formatTimestamp, sha256FileHex } from "./hash.ts";

const appEl = document.getElementById("app") as HTMLElement;

const API_BASE = (import.meta.env.VITE_API_BASE as string | undefined) ?? "";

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
      <p id="status">Loading signing record…</p>
    </section>
  `;

  let record: VerifyResponse | null = null;
  try {
    const res = await fetch(`${API_BASE}/v1/verify/${encodeURIComponent(recordId)}`);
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
        <a class="btn" href="/" data-link>Back</a>
      </section>
    `;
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

function renderAccountPage() {
  appEl.innerHTML = `
    <section class="card">
      <h1>Revoke a Lost Device</h1>
      <p>
        If your phone is lost or stolen, sign in with Google below (or paste your short-lived
        session token during local testing) to revoke its device key immediately. Existing PDFs
        signed <em>before</em> revocation will show an amber warning with the revocation date.
      </p>
      <div class="field">
        <label for="token-input">SignOwn Access Token (JWT)</label>
        <input id="token-input" type="text" placeholder="Connect Google Identity Services in production or paste JWT" />
        <button id="load-keys-btn" class="btn" type="button">Load My Device Keys</button>
      </div>
      <div id="keys-container" style="margin-top:1rem;"></div>
      <p class="notice">
        Production deployment wires Google Identity Services (<code>VITE_GOOGLE_CLIENT_ID</code>)
        directly into <code>POST /v1/auth/google</code> to obtain a fresh access token without
        manual copy-paste.
      </p>
    </section>
  `;

  const loadBtn = document.getElementById("load-keys-btn") as HTMLButtonElement;
  const keysContainer = document.getElementById("keys-container") as HTMLElement;

  const loadKeys = async (token: string) => {
    keysContainer.innerHTML = "<p>Loading keys…</p>";
    const res = await fetch(`${API_BASE}/v1/keys`, {
      headers: { Authorization: `Bearer ${token}` },
    });
    if (!res.ok) {
      keysContainer.innerHTML = `<div class="verdict mismatch"><p>Could not load keys (HTTP ${res.status}).</p></div>`;
      return;
    }
    const data = (await res.json()) as {
      keys: Array<{
        id: string;
        device_label: string;
        key_fingerprint: string;
        status: string;
        hardware_backed: string;
        created_at: number;
        revoked_at: number | null;
      }>;
    };

    if (data.keys.length === 0) {
      keysContainer.innerHTML = "<p>No registered device keys found.</p>";
      return;
    }

    keysContainer.innerHTML = data.keys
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
            ? `<button class="btn btn-danger" data-revoke="${escapeHtml(k.id)}">Revoke Key</button>`
            : ""
        }
      </div>
    `,
      )
      .join("");

    keysContainer.querySelectorAll<HTMLButtonElement>("button[data-revoke]").forEach((btn) => {
      btn.addEventListener("click", async () => {
        const keyId = btn.dataset.revoke!;
        btn.disabled = true;
        const r = await fetch(`${API_BASE}/v1/keys/${encodeURIComponent(keyId)}/revoke`, {
          method: "POST",
          headers: {
            "Content-Type": "application/json",
            Authorization: `Bearer ${token}`,
          },
          body: JSON.stringify({ reason: "LOST_DEVICE" }),
        });
        if (r.ok) {
          await loadKeys(token);
        } else {
          btn.disabled = false;
          alert(`Revocation failed (HTTP ${r.status}). Fresh Google sign-in may be required.`);
        }
      });
    });
  };

  loadBtn.addEventListener("click", () => {
    const token = (document.getElementById("token-input") as HTMLInputElement).value.trim();
    if (token) void loadKeys(token);
  });
}

function renderRoute() {
  const path = window.location.pathname;
  if (path.startsWith("/r/")) {
    const recordId = decodeURIComponent(path.slice(3)).replace(/\/+$/, "").toUpperCase();
    void renderVerifyPage(recordId);
  } else if (path === "/account") {
    renderAccountPage();
  } else {
    renderHome();
  }
}

renderRoute();

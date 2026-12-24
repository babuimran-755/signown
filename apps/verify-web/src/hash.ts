/**
 * Computes lowercase hex SHA-256 of a local File entirely inside the browser.
 * The PDF bytes are never uploaded to any server.
 */
export async function sha256FileHex(file: File): Promise<string> {
  const MAX_BYTES = 250 * 1024 * 1024; // Safety guard for mobile browser RAM
  if (file.size > MAX_BYTES) {
    throw new Error("File is larger than 250 MB. Please verify on a desktop device.");
  }

  const buffer = await file.arrayBuffer();
  const digest = await crypto.subtle.digest("SHA-256", buffer);
  const bytes = new Uint8Array(digest);
  let hex = "";
  for (let i = 0; i < bytes.length; i++) {
    hex += bytes[i].toString(16).padStart(2, "0");
  }
  return hex;
}

export function formatTimestamp(epochMs: number): string {
  return new Date(epochMs).toLocaleString(undefined, {
    year: "numeric",
    month: "short",
    day: "numeric",
    hour: "2-digit",
    minute: "2-digit",
  });
}

export function escapeHtml(input: string): string {
  return input
    .replace(/&/g, "&amp;")
    .replace(/</g, "&lt;")
    .replace(/>/g, "&gt;")
    .replace(/"/g, "&quot;")
    .replace(/'/g, "&#39;");
}

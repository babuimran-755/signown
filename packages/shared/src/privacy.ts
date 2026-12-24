/**
 * Privacy helpers for public verification pages.
 * Default public display shows a partial/abbreviated name + masked email
 * (e.g., "Muhammad I." and "m***@gmail.com") unless the user sets a custom public label.
 */

export function maskEmail(email: string): string {
  const trimmed = email.trim().toLowerCase();
  const atIndex = trimmed.indexOf("@");
  if (atIndex <= 0 || atIndex === trimmed.length - 1) {
    return "***";
  }

  const local = trimmed.slice(0, atIndex);
  const domain = trimmed.slice(atIndex + 1);

  if (local.length <= 1) {
    return `*@${domain}`;
  }
  return `${local[0]}***@${domain}`;
}

/**
 * Shortens a display name to keep it recognizable without exposing the full name:
 * - "Muhammad Imran"    -> "Muhammad I."
 * - "Muhammad Ali Khan" -> "Muhammad K."
 * - "Imran"             -> "Imr***" (or first char + "***" if very short)
 */
export function abbreviateName(fullName: string): string {
  const parts = fullName
    .trim()
    .split(/\s+/)
    .filter((p) => p.length > 0);

  if (parts.length === 0) {
    return "SignOwn User";
  }

  if (parts.length === 1) {
    const single = parts[0];
    if (single.length <= 2) {
      return `${single[0]}***`;
    }
    return `${single.slice(0, Math.min(3, single.length - 1))}***`;
  }

  const first = parts[0];
  const last = parts[parts.length - 1];
  return `${first} ${last[0].toUpperCase()}.`;
}

export interface SignerPrivacyInput {
  displayName: string;
  email: string;
  publicLabel?: string | null;
  showMaskedEmail?: boolean;
}

export interface PublicSignerInfo {
  display_name: string;
  masked_email: string | null;
  public_label: string | null;
}

export function formatPublicSigner(input: SignerPrivacyInput): PublicSignerInfo {
  const publicLabel = input.publicLabel?.trim() || null;
  return {
    display_name: publicLabel ?? abbreviateName(input.displayName),
    masked_email: input.showMaskedEmail === false ? null : maskEmail(input.email),
    public_label: publicLabel,
  };
}

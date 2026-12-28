# SignOwn 0.2.0 for Android

This is the first signed Android testing release. It includes the offline editor and local verification. The iPhone project is included as source only.

## Installation

1. Back up your signatures and documents before removing a debug installation. Android cannot update a debug installation with a different signing key. Uninstalling erases local data and device signing keys.
2. Download `SignOwn-0.2.0.apk` on Android 8 or later. Compare its SHA-256 digest with `SHA256SUMS`. Use an up-to-date Android System WebView and set a secure screen lock. Android 8–10 requires a strong biometric to sign.
3. Open the APK and approve installation. The signed AAB is for app distribution and cannot be installed directly.

## Highlights

- Create reusable signatures and custom stamps from photos, drawing or text.
- Import PDFs and images, arrange scanned pages and place multiple marks with precise position, size, opacity and rotation controls.
- Approve PDF signing on the phone, optionally require a password to open the file, and verify the signed PDF offline.
- Keep encrypted drafts, a local document history and passphrase-protected backups.

## Limits

This build has online services disabled. Optional Clerk and hash publication require a configured server and a new build. Word conversion reconstructs simple text. Tables, images and formatting can change or disappear. Editable Word and PNG exports have visual marks only. The PDF signing certificate is self-issued and does not establish legal identity. Physical device testing is pending.

See the attached mobile guide for setup, privacy, backup and recovery instructions.

## Android release signing certificate

SHA-256  `0723c703f6869bf97188a6e1598a7f015057f6c2f9a9336a5e9a53cac82ded01`

# SignOwn mobile

## Use the app

1. Set a secure phone lock. On Android 8–10 enroll a strong biometric for signing. On Android 11+ the signing key also allows the secure device credential. iPhone uses Secure Enclave user presence with Face ID, Touch ID or a passcode.
2. Choose **Continue offline**. On first use confirm the screen lock. Reopening the app and five minutes of inactivity lock the vault.
3. Use **Scan ink** with a close photo on plain paper. Adjust the background threshold, compare against the source and remove stray marks with the eraser. Crop by dragging between opposite corners. The restore brush restores the cleaned version. Save a named mark. You can also draw, type, or build a seal, oval or rectangular stamp.
4. Choose a document. A local PDF stays a PDF. You can also assemble photos or camera scans into pages. Choose **Mark** to insert a signature or stamp. Tap blank space to move it, draw a box to fit it or drag the mark. Use the size, rotation, opacity and arrow controls to refine it. Pan deselects the mark. Use the arrows to inspect every page.
5. Review and select **Require a PDF password** if recipients should need a password. Use a unique password and send it separately. A forgotten password cannot be reset. Anyone with a standard exported PDF can open it.
6. Approve signing. The first PDF requires a separate one-time approval to create a self-issued device certificate. Finalized PDFs are verified and saved in the vault before the system export picker opens. Cancelling the picker leaves the signed local copy. Cancelling approval leaves the draft.
7. Use **Verify** to check a single SignOwn CMS signature locally. An unrecognized key has no established identity. Confirm the full fingerprint independently. Local checks do not fetch revocations or supply a trusted time.
8. Back up marks in Settings. Optionally include documents. Use a separate passphrase of ten or more characters. Restoring adds copies. Signing keys and account sessions do not transfer.

## Import a signature in 0.2.2

Open a PDF or Word document, then choose **Import signature** below the page. Pick a PNG, JPG or JPEG. SignOwn keeps existing transparency by default and removes the paper background from opaque images. Edit the ink, crop, rotate or erase marks before choosing **Save & place**. Name the signature to save a reusable copy in the encrypted library. Adjust the selected copy on the current page or use **Auto place**. Review before approving the export. The original image stays unchanged.

## Signature placement

- **Sign here** marks an empty PDF signature field or a likely signing label on the displayed page. Tap it to use your only saved signature, choose between saved signatures, or create one in the document. Plain lines in scans are suggestions. Tap the line you want.
- **Auto place** uses an open field or label on the current page. If there is none, it checks other pages for PDF fields or readable signature labels. Choose between matches. Check the preview before approving. A scan without searchable text supports line suggestions on the displayed page and manual positioning.
- **Place signature** adds a signature for manual adjustment. Drag it, tap a blank location, or draw a box on the page. The lower handle resizes proportionally and the upper handle rotates. Pan deselects a mark to let you scroll. Undo and redo work before approval.
- **Tell where** accepts English instructions such as “bottom right on page 2”, “above Client name” or “sign last page”. When a mark is selected this moves it. Tap Pan first to place another signature. To dictate, choose Speak placement and confirm the transcript. Microphone access is optional. Speech requires an available on-device US English recognizer on Android 12+ or iOS 17+. Type the instruction if the model is unavailable.
- **Review & sign** is still required. Moving a mark never authorizes a signature. A PDF receives one cryptographic signature covering all visual marks. When several empty fields are chosen the first linked one receives the digital signature.

## Compatibility and limits

- Use a current Android System WebView or iOS 17+. File import and encrypted backups are limited to 24 MB each. Operations run in memory. Large scans can still exhaust memory. Use smaller batches.
- Word import reconstructs body text for simple DOCX and Word 97–2003 DOC files. It does not preserve layout or reliably retain fields, tables, pictures, revision visibility, non-Western code pages or headers. Review the entire conversion. Use a PDF exported from Word for exact fidelity. Editable DOCX output is a new document with visual marks and can reflow. DOCX and current-page PNG exports have no cryptographic protection. Neither accepts the PDF password option.
- Previously signed PDFs are rejected for editing. This version does not support countersigning, certified-document edits, unsupported encrypted inputs or general PDF trust-chain validation.
- The app uses the editor in apps/mobile through a local WebView with a native bridge. Older Compose screens are retained as source but are not the launcher. The photo pipeline uses adaptive local illumination, transparency and manual edits. There is no automatic perspective correction or guaranteed removal of printed lines.
- Signing certificates, approvals and exports must be tested on physical devices before distribution. Simulator and browser tests cannot establish hardware support.

## Data handling

Vault files include names, history, session details, assets, drafts and signed copies. Android uses AES-GCM with a Keystore key and private atomic files. iOS uses AES-GCM with a device-only Keychain key and excludes the vault from backups. The lock gates native app access. Vault encryption keys are separate from approval-bound signing keys. Originals outside the app, OS pickers, screenshots, exported files and recipient copies are outside this boundary. iOS stages exports under complete file protection for the document picker. A user-selected cloud storage provider may upload exported files.

Portable backups use Argon2id and AES-GCM. The app has no server recovery. Losing the phone or erasing storage can lose unbacked-up assets. A lost signing key cannot be recovered from a backup. Sign-out leaves local files intact.

## Build and verify

Use Node 22.13+ and install dependencies at the repository root.

```sh
npm ci
npm run typecheck
npm test
npm run build
npx playwright-core install --with-deps chromium webkit
(cd apps/mobile && node test/editor.mjs && node test/editor.mjs --webkit)
(cd apps/android && bash gradlew test :app:assembleDebug :app:bundleRelease)
```

Android requires JDK 17, SDK 35 and Android build tools. Use the existing release workflow with private signing credentials for distribution. Keep debug builds for testing. An unsigned AAB cannot be installed or submitted directly.

On macOS with Xcode and XcodeGen, build the shared assets first. In apps/ios run the following.

```sh
xcodegen generate
xcodebuild -project SignOwn.xcodeproj -scheme SignOwn -destination 'generic/platform=iOS Simulator' CODE_SIGNING_ALLOWED=NO build
```

Use Xcode with a unique bundle identifier, development team and provisioning profile for iPhone. Confirm the dist folder is included in the bundle. Use a physical iPhone to exercise Secure Enclave.

## Optional Clerk and verification

The default build has online features disabled. Configure a Clerk OAuth application with authorization code and S256 PKCE. Set the redirect URI to the HTTPS verification origin followed by /v1/auth/clerk/callback. Configure the Worker with CLERK_ISSUER (Clerk frontend origin), CLERK_CLIENT_ID, optional CLERK_CLIENT_SECRET via a Worker secret, VERIFY_BASE_URL, JWT_SECRET, D1 and the existing verifier configuration. The provider must return a verified email and subject from its userinfo endpoint. Use the existing database migration. Clerk subjects use a provider and issuer prefix in the existing subject column. Google accounts stay separate even for matching email addresses.

Set SIGNOWN_API_BASE_URL to the HTTPS verification origin without a path when building the mobile assets. The build restricts connections to that origin. Allow the Android appassets origin and the opaque iOS file origin for bearer requests. Never authenticate solely from an Origin header. Keep Clerk secrets off the phones.

Sign in using the external browser and paste the one-time response into SignOwn. Only the initiating app holds the PKCE verifier. Sign-out clears the local session. To publish, open a signed receipt and confirm registration and publication. The service receives the account identity, public key and file hash, never the PDF. The returned QR is separate from the signed file. On failure reopen the receipt and retry. Publication requires the original signing device.

## Release checks still required

Test real camera permission denial, rotation, lock timeout, enrollment changes, interrupted exports, failed storage writes, recovery from a backup and an offline cold start on both phones. Validate common PDFs in independent viewers and compare complex Word documents against their originals. Confirm live Clerk redirects, one-time code handling, CORS, failed publication retries, revocation and withdrawal against staging. Review dependency licenses, platform privacy declarations and release signing before store submission.

## SignOwn branding

Created and published by Abdullah Imran. Version 0.2.3 includes the real Android launcher and installation icon, adaptive and themed icon variants, a startup logo, in-app identity, iOS icon assets and editable SVG brand sources in branding/. Android uses the existing release certificate for upgrades. Store publisher identity is controlled by the developer account used to submit the app.

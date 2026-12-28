# SignOwn for iPhone

Created and published by Abdullah Imran.

The iOS release contains two builds from the same source revision.

- SignOwn-iOS-Simulator.zip contains the app for an Apple Silicon Mac running Xcode's iPhone simulator. Extract the app and use xcrun simctl install booted SignOwn.app.
- SignOwn-iPhone-unsigned.xcarchive.zip contains a Release archive compiled for physical iPhones. Extract it on a Mac, open the archive in Xcode Organizer and sign/export using your Apple Developer team and provisioning profile.

The device archive is unsigned and cannot be installed directly on an iPhone. It is not an App Store or TestFlight submission. Face ID, Touch ID and Secure Enclave signing require a physical device. The simulator is useful for editing and previewing documents.

To build and sign from source, install Node 22 and XcodeGen, run npm ci and npm run build -w @signown/mobile, then run xcodegen generate in apps/ios. Open SignOwn.xcodeproj, select your team under Signing & Capabilities, and run on your registered iPhone. App Store distribution requires a registered bundle identifier and the corresponding App Store Connect app.

Every release includes SHA256SUMS and BUILD.txt with the source commit and Xcode version.

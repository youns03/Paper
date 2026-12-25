# Android signing

## Debug APK signing

All Paper debug APKs use the same shared debug certificate stored at
`.github/keys/paper-debug.keystore.b64`. CI restores it to the ignored
`debug.keystore` path before assembling the APK. The Gradle debug signing
configuration uses alias `androiddebugkey` and the standard Android debug
keystore password.

This shared key exists only to preserve Android update compatibility between
debug APKs built by different GitHub Actions runners. It is not a production
or Play Store signing key. Anyone with repository access can sign a debug APK
with it; never use it to publish a production release.

## Release signing

Release signing remains separate and uses the release keystore supplied through
`KEYSTORE_PATH`, `STORE_PASSWORD`, and `KEY_PASSWORD`. Never replace the
release key with the shared debug key.

## Package and version

The Android application ID is `com.aistudio.waraqstudio.qrmvtx` and must remain
unchanged for in-place updates. The Gradle build accepts `-PpaperVersionCode`
or `PAPER_VERSION_CODE`; GitHub Actions otherwise uses its monotonically
increasing `GITHUB_RUN_NUMBER`. Local builds without an explicit value fall
back to version code 1, so set a value greater than the installed build when
installing a local APK over a newer CI build.

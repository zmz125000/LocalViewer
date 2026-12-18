# Google Play release preparation

The googleplay branch uses the existing application ID for development. Its release build has no fallback signing key. The tag workflow skips the Play job by default.

## Enabling a release

1. Push the reviewed googleplay branch. The release job checks out that branch on a tag push. Protect the branch and release tags before making signing credentials available.
2. Set the repository variable `GOOGLEPLAY_APPLICATION_ID` to the new application ID. For local Gradle use the property `playApplicationId`.
3. Configure Actions secrets `GOOGLEPLAY_KEYSTORE_BASE64`, `GOOGLEPLAY_STORE_PASSWORD`, `GOOGLEPLAY_KEY_ALIAS` and `GOOGLEPLAY_KEY_PASSWORD`. The first is the base64-encoded upload keystore. Keep the original keystore and passwords backed up privately.
4. Check the version code, Play permissions declarations, foreground service declarations and app signing configuration. Increase the version code for each subsequent Play upload.
5. Set the repository variable `GOOGLEPLAY_RELEASE_ENABLED` to `true` when ready. Tag releases will then attach a signed arm64 APK and AAB to GitHub Releases. Submission to Google Play is separate.

Google Play may sign installed APKs with a different certificate from the upload key. Check certificates before attempting an in-place update between distribution channels.

## Moving data

Export from Advanced settings before uninstalling the existing app. Save the one-time key separately. For plugin data, export from an OpenList build with the encrypted export feature. On the new installation, import before starting OpenList or adding sources. A conflicting source ID or existing OpenList database blocks restore. Restart after import, regrant Android folder and media access, and enable each desired plugin in Advanced settings.

# FTC ZIP Uploader

Android app source project. GitHub Actions builds the uploader APK.

## How it works
1. Install the APK built by the `Build FTC ZIP Uploader APK` workflow.
2. Create a fine-grained GitHub Personal Access Token for `shababjkj-ctrl/Apk`.
3. Grant **Contents: Read and write** and **Actions: Read-only** (Metadata is automatically read-only).
4. Enter the token once. Keep **Remember token securely on this device** enabled to store it encrypted with Android Keystore.
5. Choose a project ZIP and tap **UPLOAD ZIP & START BUILD**.
6. The app uploads the ZIP contents to the `main` branch, waits for the matching Actions run, then saves the APK artifact under `Download/FTC ZIP Uploader/`.

## Security
- Remembered tokens are encrypted with an AES-GCM key held in Android Keystore.
- Uncheck the remember option to remove the saved token on the next upload.
- The token is never written to the app log or included in the uploaded ZIP.
- Do not share your token. Revoke it in GitHub settings if exposed.
- Only select ZIP files from sources you trust. Uploading replaces the target branch contents.

## ZIP requirements
- The ZIP must contain the Android project and a workflow under `.github/workflows/`.
- A single enclosing project folder is automatically stripped when the workflow is inside it.
- The workflow must run on `push` to `main` and upload the generated APK as an Actions artifact. Artifact name should contain `apk` or `project`.

## Build
GitHub Actions workflow: `.github/workflows/build-uploader.yml`.

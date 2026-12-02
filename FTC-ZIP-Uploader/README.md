# FTC ZIP Uploader

Android app source project. GitHub Actions builds the uploader APK.

## How it works
1. Install the APK from the `FTC-ZIP-Uploader-APK` Actions artifact.
2. Create a fine-grained GitHub Personal Access Token for `shababjkj-ctrl/Apk`.
3. Grant **Contents: Read and write** and **Actions: Read**.
4. Enter the token in the app, choose a project ZIP, and tap **UPLOAD & BUILD**.
5. The app replaces the `main` branch tree with the ZIP contents, waits for the ZIP's Actions workflow, then downloads the first matching APK artifact to Downloads.

## Security
- The token is not hard-coded, saved, or logged. It is held in memory for the upload and cleared when the operation ends.
- Do not share your token. Revoke it in GitHub settings if it is exposed.
- Only select ZIP files from sources you trust.
- The target repository and branch are currently fixed in `MainActivity.kt`.

## ZIP requirements
- The ZIP must contain the Android project at repository root.
- It must include a workflow under `.github/workflows/` that runs on `push` to `main`.
- The workflow must upload the generated APK as an Actions artifact. Artifact name should contain `apk` or `project`.

## Build
GitHub Actions workflow: `.github/workflows/build-uploader.yml`.

# OmniStream

OmniStream is an Android entertainment streaming app built with Kotlin, Jetpack Compose (Material 3), Room, and Media3 ExoPlayer. It unifies Movies, TV Series, Anime, free public-domain cinema (Archive.org), public Live TV (IPTV-org), and offline downloads inside a single HTTPS-only in-app player with per-stream HTTP header forwarding, multi-audio/dubbing and quality selection, keyless OpenSubtitles v3 fallback with live timing sync, and Stremio-compatible addon support.

## Release signing

Release builds (`:app:assembleRelease`) are minified and resource-shrunk with R8 (`isMinifyEnabled = true`, `isShrinkResources = true`, `isDebuggable = false`) and **fail fast** if signing credentials are missing—never falling back to the debug keystore.

### 1. Generate a release keystore (GitHub Actions)

1. Open **Actions → Generate Release Keystore** (`generate-keystore.yml`) and click **Run workflow**.
2. Enter a `store_password` (minimum 8 characters; masked automatically and never printed).
3. Copy the single-line `KEYSTORE_BASE64` output from the workflow **Summary** and add three repository secrets under **Settings → Secrets and variables → Actions**:
   - `KEYSTORE_BASE64` — single-line base64-encoded PKCS12 keystore (`alias: upload`, RSA 4096)
   - `STORE_PASSWORD` — keystore password
   - `KEY_PASSWORD` — key password (same password used during generation)
4. **Delete the workflow run** from the Actions tab after saving your secrets so the base64 summary does not remain in run history.

### 2. Automated CI/CD builds (`build-apk.yml`)

Pushing to `main` or triggering **Build Signed Release APK** (`workflow_dispatch`) decodes `KEYSTORE_BASE64` into `$RUNNER_TEMP`, runs `./gradlew :app:assembleRelease`, verifies the signed APK with `apksigner verify --print-certs`, uploads `app-release.apk` as a workflow artifact, and attaches it to a GitHub Release. Debug APKs are never published.

### 3. Local signed release build

Export your local keystore path and passwords (never commit `.jks` or `.keystore` files):

```bash
export KEYSTORE_PATH="/path/to/upload-keystore.jks"
export STORE_PASSWORD="your-keystore-password"
export KEY_PASSWORD="your-key-password"
./gradlew :app:assembleRelease
```

Verify the resulting APK signature:

```bash
apksigner verify --print-certs app/build/outputs/apk/release/app-release.apk
```

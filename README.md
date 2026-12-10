# Recovo — On-Device Offline File & Media Recovery

**Recovo** is a privacy-first Android application for recovering accidentally deleted files, folders, and media using **100% offline, on-device machine learning** and multi-pass binary carving algorithms. Zero cloud calls, zero network permissions, and zero broad storage permissions.

---

## Key Features

- **Three-Tier Scan Algorithms**
  - **Quick Scan (Pass 1):** Rapid directory indexing across mounted folders, hidden trash entries (`.trashed-*`, `.pending-*`), and residual temp files.
  - **Deep Scan (Pass 2):** Raw binary magic-byte header verification across 14+ file formats (JPEG, PNG, WebP, GIF, BMP, MP4/MOV, MKV, MP3, WAV, OGG, FLAC, PDF, ZIP/Office, SQLite), Shannon entropy measurement, EOF trailer validation, and automatic stripped-extension repair.
  - **Ultra Scan (Pass 3 — Maximum Recovery):** Sliding-window binary stream carving inside raw `.bin`, `.cache`, and `.thumbdata` containers to extract embedded JPEG, PNG, and PDF streams alongside local AI scoring.
- **On-Device Machine Learning (`RecovoNet-Lite v1.0`)**
  - Extracts a 12-dimensional structural and statistical feature vector directly from raw file bytes (magic header score, EOF trailer validity, normalized Shannon entropy, null-sector zero-fill ratio, printable ASCII ratio, byte uniformity, `BitmapFactory` structural decode probe, container alignment, and entropy-format fit).
  - Runs a pure-Kotlin 2-layer dense neural network (`12 -> 16 ReLU -> 3 Softmax` + confidence head) locally on CPU to classify items as **Intact**, **Repairable**, or **Fragmented** and compute SHA-256 duplicate fingerprints.
- **Forensic File Inspector**
  - Real decoded image previews, 12-feature AI integrity breakdown, and a live 64-byte **Hex + ASCII Header Inspector**.
- **Air-Gapped Offline Vault & SAF Export**
  - Restore recovered files into Recovo's private local Vault, export directly to any user-selected folder via Android's Storage Access Framework (`OpenDocumentTree`), or share securely via `FileProvider`.
- **Zero-Permission Privacy Architecture**
  - No `INTERNET` permission.
  - No broad storage permissions (`READ_EXTERNAL_STORAGE`, `READ_MEDIA_*`, `MANAGE_EXTERNAL_STORAGE`). Uses Android **Storage Access Framework (SAF)** and the **Android Photo Picker**.
- **Built-in Recovery Lab**
  - Seed real on-disk test artifacts (stripped-extension JPEGs, hidden trashed PNGs, embedded streams inside `.thumbdata4_cache.bin`, valid PDFs, 16-bit PCM WAV audio, and partially overwritten sectors) to benchmark Quick, Deep, and Ultra Scan right out of the box.

---

## Tech Stack

| Layer | Technology |
| :--- | :--- |
| Language | Kotlin |
| UI | Jetpack Compose + Material Design 3 (Adaptive `NavigationBar` / `NavigationRail`) |
| Local Persistence | Room Database (KSP) + Jetpack DataStore Preferences |
| On-Device ML | `RecovoNet-Lite v1.0` (Pure-Kotlin 12→16→3 Dense Neural Classifier) |
| Storage & Sharing | Android Storage Access Framework (`DocumentsContract`), Photo Picker, `FileProvider` |
| Media Loading | Coil Compose |
| Min / Target SDK | Android 7.0 (API 24) / Android 16 (API 36) |

---

## Local Development & Build

### Prerequisites
- JDK 21
- Android SDK 36

### Build Commands

```bash
# Build Debug APK
./gradlew :app:assembleDebug

# Build Release APK (requires upload keystore env vars)
KEYSTORE_PATH=./my-upload-key.jks \
STORE_PASSWORD=<store_password> \
KEY_PASSWORD=<key_password> \
./gradlew :app:assembleRelease
```

---

## GitHub Actions Release APK Workflow

This repository includes an automated GitHub Actions workflow at [`.github/workflows/release-apk.yml`](.github/workflows/release-apk.yml) that builds, signs, checksums, and publishes release APKs.

### 1. Configure Signing Secrets (Recommended for Production Releases)

Generate a release upload keystore (alias must be `upload` to match `app/build.gradle.kts`):

```bash
keytool -genkeypair -v \
  -keystore my-upload-key.jks \
  -storetype PKCS12 \
  -keyalg RSA \
  -keysize 2048 \
  -validity 10000 \
  -alias upload
```

Base64-encode the keystore:

```bash
base64 -w 0 my-upload-key.jks
```

Add the following secrets in **GitHub Repository → Settings → Secrets and variables → Actions**:

| Secret Name | Description |
| :--- | :--- |
| `RELEASE_KEYSTORE_BASE64` | Base64-encoded contents of `my-upload-key.jks` |
| `STORE_PASSWORD` | Password for the keystore |
| `KEY_PASSWORD` | Password for the `upload` key alias |

> **Note:** If signing secrets are not yet configured, the workflow automatically generates an ephemeral CI keystore so test builds still succeed and produce a downloadable artifact.

### 2. Trigger a Release Build

- **Tag-based release (automatic GitHub Release):**
  ```bash
  git tag v1.1.0
  git push origin v1.1.0
  ```
- **Manual trigger:** Open the **Actions** tab → **Release APK Build** → **Run workflow** (publishes directly to **GitHub Releases** by default, bypassing GitHub Actions artifact storage quota).

Each run attaches `Recovo-v<version>-release.apk` and `SHA256SUMS.txt` directly to the **Releases** page of your repository. Workflow artifact upload is optional (`upload_artifact: false` by default) so builds never fail if your account's Actions artifact storage quota is full.

---

## Version History

- **v1.1.0 (versionCode 2)** — Added GitHub Actions Release APK CI/CD workflow with automated signing, SHA-256 verification checksums, and project documentation.
- **v1.0 (versionCode 1)** — Initial release of Recovo with Quick/Deep/Ultra Scan, `RecovoNet-Lite v1.0` local ML scoring, sliding-window stream carving, Forensic Hex Inspector, and Offline Vault.

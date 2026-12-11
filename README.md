# Recovo — On-Device Offline File & Media Recovery

**Recovo** is a privacy-first Android application for recovering accidentally deleted files, folders, and media using **100% offline, on-device** deep binary signature analysis, historical metadata extraction, and multi-pass stream carving. Zero cloud calls and zero network permissions.

---

## Key Features

- **Four-Tier Scan Algorithms**
  - **Quick Scan (Pass 1):** Rapid directory indexing across mounted folders, hidden trash entries (`.trashed-*`, `.pending-*`), Android 11+ MediaStore Trash, and residual temp files.
  - **Deep Scan (Pass 2):** Raw binary magic-byte header verification across **20 file formats** (JPEG, PNG, WebP, HEIC, GIF, BMP, MP4/MOV, M4A, 3GP, AVI, MKV, MP3, WAV, OGG, FLAC, PDF, ZIP/Office, RAR, 7-Zip, SQLite), Shannon entropy measurement, EOF trailer validation, and automatic stripped-extension repair.
  - **Ultra Scan (Pass 3):** 64 KB constant-RAM chunked binary stream carving inside `.bin`, `.cache`, and `.thumbdata` containers across **7 embedded formats** (JPEG, PNG, PDF, GIF, WebP, WAV, ZIP).
  - **Deepest Scan (Pass 4 — All-Time Multi-Year Archive):** Exhaustive depth-10 external storage & legacy cache crawl (`LOST.DIR`, `.thumbnails`, legacy WhatsApp/Telegram media & `.Shared` caches, hidden `.Trash` folders, extensionless orphan recovery via raw magic headers) designed to recover files from months and years ago.
- **Historical Timestamp & Multi-Year Timeline Recovery**
  - Extracts authentic original dates directly from inside file bytes even when filesystem modification times were overwritten: **JPEG EXIF Original**, **PDF `/CreationDate`**, **MP4/MOV `mvhd` atoms**, and **Filename Date Stamps**.
  - Filter recovered files by age bucket (**7 Days**, **30 Days**, **Months Ago**, **1–2 Years**, **2+ Years Old**) and sort by **Oldest First (Years)**, **Newest First**, **Highest Integrity**, or **Largest First**.
- **Deterministic Forensic Integrity Analyzer & Inspector**
  - Verifies magic-byte headers, EOF trailers, Shannon entropy, null-sector overwrites, container alignment, and `BitmapFactory` image decodability locally on device.
  - Real decoded image previews, historical timeline provenance, SHA-256 duplicate flagging, and a live 64-byte **Hex + ASCII Header Inspector**.
- **Non-Root Recovery Engines & Air-Gapped Offline Vault**
  - Optional Android 11+ All Files Access (`MANAGE_EXTERNAL_STORAGE`) for hidden `.thumbnails` / `LOST.DIR` / legacy cache scanning, paired with Android **Storage Access Framework (SAF)**, **Android Photo Picker**, background **`FileObserver` Shadow Recycle Bin**, and **Android 11+ MediaStore System Trash** one-tap restore.
  - Restore recovered files into Recovo's private local Vault, export directly to any user-selected folder via SAF (`OpenDocumentTree`), or share securely via `FileProvider`.
  - Results identify confirmed Android trash, Recovo backups of deleted originals, hidden trash markers, and `LOST.DIR` orphans; ordinary cache hits are not labeled as deleted. Android does not allow regular apps to scan freed raw storage sectors, so files already removed from trash or overwritten cannot be recovered by this app.
- **Built-in Multi-Year Recovery Lab**
  - Seed real on-disk historical test artifacts spanning 2021–2026 (EXIF-dated photos, PDF `/CreationDate` documents, `LOST.DIR` extensionless orphans, embedded streams inside `.thumbdata4_cache.bin`, and 16-bit PCM WAV audio) to verify Deepest Scan immediately.

---

## Tech Stack

| Layer | Technology |
| :--- | :--- |
| Language | Kotlin |
| UI | Jetpack Compose + Material Design 3 (Adaptive `NavigationBar` / `NavigationRail`) |
| Local Persistence | Room Database (KSP) + Jetpack DataStore Preferences |
| Forensic Engine | Binary Magic-Signature Registry + Sliding-Window Stream Carver |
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

This repository includes an automated GitHub Actions workflow at [`.github/workflows/release-apk.yml`](.github/workflows/release-apk.yml) that builds, signs, checksums, and publishes release APKs directly to **GitHub Releases**.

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

> **Note:** If signing secrets are not yet configured, the workflow automatically generates an ephemeral CI keystore so test builds still succeed.

### 2. Trigger a Release Build

- **Tag-based release (automatic GitHub Release):**
  ```bash
  git tag v1.3.0
  git push origin v1.3.0
  ```
- **Manual trigger:** Open the **Actions** tab → **Release APK Build** → **Run workflow** (publishes directly to **GitHub Releases**, bypassing GitHub Actions artifact storage quota).

Each run attaches `Recovo-v<version>-release.apk` and `SHA256SUMS.txt` directly to your repository's **Releases** page without using Actions artifact storage.

---

## Version History

- **v1.3.0 (versionCode 4)** — Added **Deepest Scan (All-Time)** for multi-year deleted/orphaned file recovery (`LOST.DIR`, legacy WhatsApp/Telegram caches, depth-10 crawl), expanded binary registry to 20 signatures & 7-format 64 KB chunked carver, added EXIF/PDF/MP4 historical timestamp extraction, and added multi-year timeline filters & sort controls.
- **v1.3.1 (versionCode 5)** — Added deleted/orphaned evidence labels and filtering, plus discovery of additional recycle-bin folders with clear Android raw-sector recovery limitations.
- **v1.2.0 (versionCode 3)** — Added non-root Deep Cache & `.thumbnails` scanning (`MANAGE_EXTERNAL_STORAGE`), 64 KB chunked `.thumbdata` stream carver, preventative `FileObserver` Shadow Recycle Bin, and Android 11+ MediaStore Trash one-tap restoration.
- **v1.1.0 (versionCode 2)** — Added GitHub Actions Release APK CI/CD workflow with automated signing, SHA-256 verification checksums, and pure deterministic forensic binary scanning.
- **v1.0 (versionCode 1)** — Initial release of Recovo with Quick/Deep/Ultra Scan, sliding-window stream carving, Forensic Hex Inspector, and Offline Vault.

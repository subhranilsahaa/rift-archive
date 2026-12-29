# Rift Archive

An original, offline-first Android file manager and multi-format archiver with **Kotlin UI + Rust core + Shizuku v13+**.

## Install
The separately delivered signed debug APK supports Android 8.0+ on ARM64 and x86_64. Install it through Android's package installer. Grant all-files access using the button in the app if desired. For Android 8–10, grant the legacy storage permission. Denying permission leaves the app's private files area usable.

## Shizuku
1. Install and start Shizuku 13+ from its official distribution (wireless debugging, ADB, or root).
2. In Rift, tap the access-mode button (Local), choose Shizuku, and grant permission in the system dialog.
3. Under Locations, choose Android/data or Android/obb. Actual access is governed by the OS, Shizuku startup identity, SELinux and OEM policy; the app cannot guarantee access on every device.
4. Return to Local from the access-mode button for ordinary file operations and archives.

Shizuku is a bound UserService, not a simulated toggle. It calls the same Rust JNI engine from the authorized shell/root process. It uses typed requests, verifies the owning application UID, restricts privileged paths to shared storage, never invokes arbitrary shell commands, and reports connection loss. For security, archive parsing is deliberately kept in the local application process. Copy an archive to a normal folder with Shizuku before decoding, then use Shizuku to copy extracted files into restricted folders as needed.

## Features
- Folder and file browsing, internal/removable locations, go-to-path, hidden files, folder search, sorting, saved locations, multi-select.
- Create folder/empty file, rename, copy, move, delete with confirmation, properties, open/share with read-only Android URI.
- Create and read ZIP, 7z, TAR, TAR.GZ, TAR.BZ2, TAR.XZ. Decode RAR, standalone GZ/BZ2/XZ, ZIP-based APK/JAR. RAR is reading/extraction/testing only. ZIP and 7z password protection; reader supports password entry for encrypted RAR. 7z uses default LZMA2 settings.
- List archive members, extract to a new folder, test integrity. Extraction rejects traversal and unsafe member types, uses staging, no overwrite by default, and limits total decoded size to 16 GiB and 50,000 entries. RAR decoding streams through a bounded callback rather than allocating the entire member.
- Day/night Android theme. No network permission, account or ads.

## Project layout
- `app/src/main/java/dev/rift/archive/`: Kotlin UI, Shizuku connection, AIDL implementation, read-only sharing provider.
- `app/src/main/aidl/`: typed Binder interface.
- `native/src/lib.rs`: file operations, recursive tree handling, archive formats, JNI entrypoints and response protocol.
- `native/tests/engine.rs`: integration tests.
- `native/vendor/`: minimal upstream patches for 7z anti-item writer bug and streaming RAR decoder wrapper, with original licenses.
- `app/src/main/assets/licenses/`: dependency notices.
- `docs/REFERENCE_ANALYSIS.md`: observations and scope comparison.

## Build
Use JDK 17, Android SDK Platform 35, Build Tools 35.0.0, NDK 27.2.12479018, Rust 1.88.0, Gradle 8.9. On Linux:
```bash
export ANDROID_SDK_ROOT=/path/to/android-sdk
export JAVA_HOME=/path/to/jdk-17
rustup target add aarch64-linux-android x86_64-linux-android
./scripts/build-native.sh aarch64-linux-android x86_64-linux-android
./gradlew :app:assembleDebug
```
Prebuilt native libraries are included in the separately delivered source ZIP for convenience. The Git repository excludes generated JNI binaries; run the native build before assembling an APK.

Alternative SDK-only compilation (the method used for the delivered APK when Gradle plugin resolution failed in the build environment):
```bash
export GRADLE_HOME=/path/to/gradle-8.9
./scripts/build-apk.sh
```
The script downloads the pinned Shizuku AARs/annotation JAR, uses Gradle's bundled Kotlin compiler 1.9.23 and Android build tools (AIDL, AAPT2, D8, zipalign, apksigner). The standard Gradle configuration uses Kotlin 2.0.21. Output: `.manual-build/Rift-Archive-0.1.0.apk`.

The original private source package includes a dedicated debug signing key for updating the initial APK. It is intentionally excluded from Git. Use a separate secure production key for a public release.

## Verify
```bash
cargo test --locked --manifest-path native/Cargo.toml
```
Optional env vars `RIFT_RAR_FIXTURE` and `RIFT_APK_FIXTURE` point to an existing RAR and APK for fixture tests. The initial build ran both optional tests, encrypted/unencrypted ZIP and 7z round trips, all TAR variants, filesystem operations, collision/traversal protection and privilege scope tests.

## Known limitations
First build, not a drop-in replacement. No in-place archive editing, selected-member extraction, split creation, EGG, APK installation, USB SAF tree browsing, or resumable/background tasks yet. General file opening uses external Android apps, not built-in editors/viewers. Shizuku works only when started and granted; OEM restrictions can still prevent access. Files deleted are not sent to a trash bin. Multi-item operations can partially complete before a later error. Long operations show blocking progress; no progress percentage/cancel action. Keep backups and test with non-important files. This is a debug build, not production hardened, and is not audited against adversarial concurrent filesystem changes under elevated permissions.

# Validation record — v0.1.0

## Completed
- Native host build and six passing Rust integration tests, with both optional real archive fixtures enabled:
  - filesystem creating, listing, copying, moving, renaming, deleting and collision handling;
  - ZIP and AES ZIP round trips;
  - 7z and encrypted 7z round trips;
  - TAR, TAR.GZ, TAR.BZ2 and TAR.XZ round trips;
  - traversal rejection, symlink rejection and privilege scope checks;
  - listing/testing the supplied APK as ZIP and listing/testing/extracting a RAR fixture.
- Corrected upstream 7z anti-item bug uncovered by the round-trip tests.
- Bounded streaming RAR extraction, tested with an upstream public RAR fixture.
- Cross-compiled real Rust JNI libraries for arm64-v8a and x86_64 using NDK r27c and stripped them.
- Kotlin UI, AIDL, Android resources and DEX compiled successfully with the Android SDK build pipeline.
- APK signature v2/v3 verified, native library symbols/ABI and 16 KiB page alignment checked.
- Delivered build script successfully used with the separately downloaded Android SDK, JDK 17, Gradle 8.9 bundled compiler and exact dependency versions.
- Build uses a dedicated debug signing key, included privately in source package.

## Not completed
- Standard Gradle dependency resolution failed in the build environment. The delivered installable APK uses the direct SDK build script instead; the Android Studio/Gradle project and CI workflow are provided but not verified end-to-end here.
- A software Android emulator was downloaded and launched, but it did not finish booting to an ADB-accessible state in the available smoke-test window. No physical Android device was connected. In-app UI behavior and the live Shizuku authorization/binder handshake still require device testing.
- OEM access restrictions, especially on newer Android versions, vary. The Shizuku implementation is compiled against the official API and uses a real UserService; no claim of successful execution on a real device is made.

## Suggested first device test
1. Install the APK; open it and grant storage access.
2. Create a disposable folder and empty file. Rename, copy, move and delete test items.
3. Select test files and create a ZIP and a password-protected 7z; list, test and extract each.
4. Start Shizuku 13+ independently and select Shizuku in Rift. Grant the permission prompt.
5. Confirm Shizuku reports Connected, open Android/data or Android/obb, and test a copy with disposable files only.
6. Stop Shizuku and verify the app reports disconnected rather than silently switching access modes.

## v0.2.0 update
- Eight integration test functions (including optional fixture functions) cover existing operations plus category search, split/join, UTF-8 edit/stale-write rejection, virtual archive folders, selective extraction, and password-protected ZIP/7z editing with original backup.
- New native list/grid and maximum-refresh window/view requests compile against SDK 35. On-device frame pacing, visual layout and Shizuku authorization remain unverified.
- Host directory-list microbenchmark and methodology in [PERFORMANCE.md](PERFORMANCE.md); not a real Android comparison.

## v0.3.0 update
- 12 passing native tests (11 integration tests, 1 unit test), with the supplied APK and upstream RAR fixtures enabled. Added tested MIME/selection/snapshot behavior, recursive indexed search and refresh after mutations, recently added timestamp overrides, folder-only selection, out-of-scope and symlink rejection, and component-by-component read-only descriptor opening.
- Picker and search benchmarks in [PERFORMANCE.md](PERFORMANCE.md). Native directory and search response sizes are bounded; large directory pages do not rescan storage.
- Android Kotlin/AIDL/resources compile and signed development APK is built for ARM64 and x86_64. See [PICKER_VALIDATION.md](PICKER_VALIDATION.md) for the independent caller smoke-test source and acceptance checklist. No Android device was attached, so runtime UI behavior, grant propagation, cloud/provider flows and frame pacing remain unverified.

## 0.3.2 adaptive motion
- Host motion policy: 48 combinations of user preference, system animator availability, low-memory status, power-save mode, hardware acceleration; 10 assertions for duration and ancestor direction. Run `scripts/test-motion.sh`.
- Local SDK-only Kotlin/resources/DEX compilation and APK signature validation passed for version 0.3.2 (version code 5); native binaries are unchanged from 0.3.1, whose 12 native tests passed.
- CI provisioning repair: pinned Ubuntu 24.04 and explicitly installed Android command-line tools. CI run 52478170346 passed SDK/NDK provisioning, Rust tests, both Android native builds, Gradle assembly, and upload. GitHub debug artifacts use the build runner's debug signing certificate, not the private local update certificate.
- Device acceptance remains to measure actual frame timing and visual behavior on 60/90/120/144 Hz displays, including Android's system animation settings and battery saver. No connected Android device is available in the host workspace; no on-device frame budget or smoothness claim is made.

## 0.3.3 release compiler profile
- All 12 Rust tests passed under `cargo test --locked --release`, with optional APK and RAR fixtures enabled.
- Four paired benchmark rounds and raw metrics are documented in [PERFORMANCE.md](PERFORMANCE.md#v033-release-profile-comparison). CI tests the release profile to exercise the native optimisations.
- No connected physical device; Android runtime performance, UI and Shizuku binding have not been retested on-device.
- Both Android NDK 27.2 release builds succeeded. Stripped ARM64 library: 2,806,992 → 2,684,592 bytes (−4.36%); x86_64: 3,195,248 → 3,068,944 bytes (−3.95%). Both preserve all four JNI exports and 16 KiB ELF load-segment alignment.
- SDK-only signed APK build succeeded for 0.3.3 (version code 6); signature v2/v3 and ZIP alignment verified, same signing certificate as 0.3.2. APK contains both rebuilt native libraries (byte-for-byte verification), 4,170,862 bytes vs 4,252,782 bytes (1.93% smaller).

## v0.3.4 indexing update
- 14 native tests passed with APK and RAR fixtures, 18 search timing assertions and 58 motion assertions passed.
- Added coverage for lazy metadata, paging offsets, stale candidates, Unicode, MIME filters and sort order.
- ARM64 and x86_64 native release builds and locally signed Android APK succeeded; no connected Android device. See [PERFORMANCE.md](PERFORMANCE.md#v034-lazy-metadata-and-indexed-paging) for paired benchmarks and the broad progressive-search regression.

## v0.3.5 archive workflows
- 15 native release tests pass with APK and RAR fixtures. New regression test covers ZIP Store, ZIP AES-256, three LZMA2 presets, single-stream GZIP/BZIP2/XZ, wrong-password extraction cleanup, rejection of passwords on unencrypted formats, single-file format restrictions, and unchanged originals. Prior tests cover all six archive formats and selective extraction, archive member editing and unsafe archive paths.
- 18 host Kotlin archive-policy assertions pass (`scripts/test-archive-options.sh`): available formats, encryption, levels, suffix changes, dotfiles and directory names.
- ARM64 and x86_64 NDK release builds and version 0.3.5 (code 8) APK compilation succeeded. Signature and ZIP alignment verified; signing certificate matches 0.3.4; both native libraries match packaged bytes.
- Manual device acceptance: long-press regular file, folder, archive and virtual member; overflow parity; explicit multi-select and clear; test light, dark, AMOLED and Monet palettes, small and landscape screens, keyboard/scrolling; create all nine formats, both encrypted formats, test correct/wrong password, choose destination, verify selected-member extraction and Shizuku staging. No physical device attached, UI appearance and touch/animation behavior are not verified on hardware. Split volumes remain raw file split/join, not multi-volume archive creation; no automatic deletion of original files.

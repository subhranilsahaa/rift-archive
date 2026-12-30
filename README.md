# Rift Archive

An original, offline-first Android file manager and multi-format archiver with **Kotlin UI + Rust core + Shizuku v13+**.

## Install
The separately delivered signed debug APK supports Android 8.0+ on ARM64 and x86_64. Install it through Android's package installer. Grant all-files access using the button in the app if desired. For Android 8–10, grant the legacy storage permission. Denying permission leaves the app's private files area usable.

## Shizuku
1. Install and start Shizuku 13+ from its official distribution (wireless debugging, ADB, or root).
2. In Rift, tap the access-mode button (Local), choose Shizuku, and grant permission in the system dialog.
3. Under Locations, choose Android/data or Android/obb. Actual access is governed by the OS, Shizuku startup identity, SELinux and OEM policy; the app cannot guarantee access on every device.
4. Archives can be browsed and tested through Shizuku using a read-only descriptor staged in the unprivileged app. Creation/extraction to restricted storage uses a temporary shared-storage staging directory and also needs all-files access.

Shizuku is a bound UserService, not a simulated toggle. It calls the same Rust JNI engine from the authorized shell/root process. It uses typed requests, verifies the owning application UID, restricts privileged paths to shared storage, never invokes arbitrary shell commands, and reports connection loss. For security, archive parsing is deliberately kept in the local application process. Shizuku provides authorized read-only descriptors and filesystem copies/moves; the normal app identity handles codecs. Direct editing of restricted archives is deliberately disabled.

## Features
- AOSP-inspired navigation drawer, clickable breadcrumbs, recycled native list/grid, go-to-path, internal/removable locations, hidden files, recursive and folder search, file-type categories, sorting, bookmarks and multi-select.
- Highest available refresh rate at the active resolution requested on launch/focus/resume; Android or the display driver can override it. API 35+ also requests the rate on the file list/grid. Actual and requested refresh are visible in About.
- Create folder/empty file, rename, copy, move, delete with confirmation, properties, open/share with read-only Android URI. Long-press or tap an item’s overflow to open themed contextual actions; multi-select is an explicit action. Archives have direct Browse, Extract and Test actions.
- Create and read ZIP, 7z, TAR, TAR.GZ, TAR.BZ2, TAR.XZ, and single-file GZIP/BZIP2/XZ. Decode RAR and ZIP-based APK/JAR. RAR is reading/extraction/testing only. ZIP and 7z support AES-256 content encryption (7z also encrypts filenames when a password is set; ZIP filenames remain visible); reader supports password entry for encrypted RAR. Choose format-specific speed/compression settings; 7z uses memory-bounded LZMA2 presets.
- Browse archive members as virtual directories; open/share individual files, extract selected members or the entire archive, and test integrity. ZIP/7z add, rename and delete rebuild and test a replacement before saving an original backup. Raw .001 volume splitting/joining and bounded UTF-8 text editing with backup. Extraction rejects traversal and unsafe member types, uses staging, no overwrite by default, and limits total decoded size to 16 GiB and 50,000 entries. RAR decoding streams through a bounded callback rather than allocating the entire member.
- Day/night Android theme. No network permission, account or ads.

## Project layout
- `app/src/main/java/dev/rift/archive/`: Kotlin UI, Shizuku connection, AIDL implementation, read-only sharing provider.
- `app/src/main/aidl/`: typed Binder interface.
- `native/src/lib.rs`: file operations, typed paginated listing, archive readers/writers and JNI.
- `native/src/advanced.rs`: category scan, virtual archive directories, member changes, split/join and text editing.
- `benchmarks/`: reproducible host Rust-vs-Java directory listing benchmark.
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
The script downloads the pinned Shizuku AARs/annotation JAR, uses Gradle's bundled Kotlin compiler 1.9.23 and Android build tools (AIDL, AAPT2, D8, zipalign, apksigner). The standard Gradle configuration uses Kotlin 2.0.21. Output: `.manual-build/Rift-Archive-0.3.14.apk`.

The original private source package includes a dedicated debug signing key for updating the initial APK. It is intentionally excluded from Git. Use a separate secure production key for a public release.

## Verify
```bash
cargo test --locked --manifest-path native/Cargo.toml
```
Optional env vars `RIFT_RAR_FIXTURE` and `RIFT_APK_FIXTURE` point to an existing RAR and APK for fixture tests. The initial build ran both optional tests, encrypted/unencrypted ZIP and 7z round trips, all TAR variants, filesystem operations, collision/traversal protection and privilege scope tests.

## Known limitations
Preview build, not full ZArchiver parity. Archive editing supports ZIP and 7z by rebuilding rather than modifying compressed streams; backup space is required and archive metadata/compression settings may change. RAR and APK/JAR are read-only as archives. Raw split volumes are not native multi-disk ZIP/RAR or multipart 7z; joining validates contiguous present parts but cannot detect an absent final part without an external manifest. No EGG, USB/SAF tree browsing or resumable/background jobs yet. Complex APK sets containing multiple device variants require explicit component choice. General media viewing uses Android apps; text editing is limited to 256 KiB UTF-8. Shizuku requires authorization and OEM access may vary; edits to privileged archives must be made on a local copy. Deleted files are not sent to a trash bin. Batch operations can partially complete. Long operations do not have cancellation or detailed progress. Recursive search stops at 50,000 visited entries. Test on disposable files; no real-device Shizuku or frame pacing measurements have been completed. Not audited against adversarial concurrent filesystem changes under elevated permissions.

## v0.3.0 picker and search
A dedicated Android GET_CONTENT activity provides single/multiple selection, MIME filtering, list/grid, thumbnail previews, locations, bookmarks, recent files, and fast device-wide indexed filename search. Internal folder selection and import/export workflows are wired into the file manager. Cloud files use Android-authorized provider URIs (Google Drive where available); connected provider trees can be browsed directly if supported. Other apps' system-managed OPEN_DOCUMENT picker is not replaceable by a normal application. AMOLED black and optional wallpaper-based Monet theme settings apply to both screens. See [picker validation and device smoke test](docs/PICKER_VALIDATION.md).

## v0.3.1 search responsiveness
- Progressive Rust search returns partial matches during cold indexing; common storage folders are prioritized.
- Warm index reuse, 65 ms search debounce, and background indexing keep typing independent of the filesystem scan.
- Refined navigation drawer, corrected search field error state and refresh icon. Shizuku, picker, recent files, themes and maximum refresh-rate requests remain supported.

## v0.3.2 adaptive motion
- Directional folder transitions, sliding navigation drawer (including RTL), list/grid transitions, selection and floating-action controls, and native press feedback in browser and picker.
- Appearance offers Adaptive (default), Reduced motion and Off. Android animator settings take precedence; low-memory and power-saving devices use reduced motion. Animations use native display-synchronized render properties, not fixed-frame or per-row animations.
- No transitions on live search polling, scrolling, paging or filesystem operations. A changed route is animated only after its first successful listing; repeated refreshes do not restart the transition.
- Reproduce the pure motion-policy tests with `scripts/test-motion.sh` using JDK 17 and Gradle 8.9. All 48 device/settings combinations and 10 duration/navigation assertions passed. The local APK is signed with the previous development certificate.

## v0.3.3 native compiler optimisation
- Rust release builds use fat link-time optimisation, a single code generation unit, level 3 and no debug info. Development builds are unchanged.
- Reproduce the controlled profiles comparison with `benchmarks/run-profiles.sh`. See [performance results and limitations](docs/PERFORMANCE.md#v033-release-profile-comparison).

## v0.3.6 audit follow-up
- [Fresh v0.3.6 engine benchmark (29 December 2026)](docs/PERFORMANCE.md#latest--v036-current-engine-benchmark-29-december-2026): same-host Rust vs Java NIO listing and search measurements, including the slower 10k cached Rust query.
- Descriptor-based Shizuku text editing, bounded UTF-8 transport, SHA-256 stale-edit check and cache staging cleanup.
- Preserve archive encryption policy during ZIP/7z edits; encrypted 7z headers no longer fall back to plaintext.
- Keep previous search rows visible but inactive while replacement results load; highlight filename matches and jump to containing folders.
- Benchmarked and rejected deferred postings due to worse repeat-search performance. See [audit response](docs/AUDIT_RESPONSE.md) and [measurements](docs/PERFORMANCE.md#v036-audit-experiment-not-shipped).

## v0.3.7 gestures and search performance
- Swipe down from the contextual action sheet; short swipes snap back and ordinary scrolling is retained.
- Native Android 14+ predictive back progress/cancellation, Android 13 back callbacks, and earlier Android back behavior.
- Direct typed picker-page serialization: fresh paired tests measured 0.0405 ms for a cached 10k selective query versus 0.1060 ms Java NIO; no changes to index matching or file operation security. See [validation](docs/GESTURE_VALIDATION.md) and [paired search/file copy and move benchmarks](docs/PERFORMANCE.md#latest--v037-search-optimization-and-file-operation-benchmark-29-december-2026).

## v0.3.8 dismissal and listing reliability
- Downward swipe dismissal is opt-in for the ordinary single-file/folder action popup only. All other sheets retain normal scrolling and Android back.
- Ignore stale activity-level back commits when the current window or route no longer consumes Back.
- Browser Recent files uses a bounded Android filesystem snapshot and cached MediaStore date hints, avoiding the large native Recent request. Paging, unindexed files and date ordering are retained; Rust still handles indexing, file operations and archives.
- Loading-state feedback no longer displays an empty-folder message during a scan, and file-list response decoding runs on the worker.

## v0.3.9 Android package installation
- Tapping an APK or APKS starts installation rather than browsing it as an archive. Install, Browse, Extract and integrity testing remain distinct actions; APK and APKS archive access is read-only.
- Android PackageInstaller sessions stream ordinary APKs and selected splits with the system's required user confirmation. Android's install-from-this-source permission is requested only after the user chooses to install. Package signatures and compatibility are validated by Android.
- APKS sets recommend a universal APK or one recognizable base with compatible ABI splits. Review the proposed components; ambiguous variants need a manual choice. Select multiple APK files from the same package/version to install loose splits together. The original bundle and files are never modified.
- Validation: bounded bundle inspection, component defaults, traversal and size checks, exact streaming, permission routing and safe installer callback. See `scripts/test-install.sh`.

## v0.3.10 animation frame pacing
- Start complex view transitions at pre-draw after layout, using translation without full-list or panel alpha/scale compositing. Reduced-motion content transitions are immediate; small controls retain reduced feedback.
- Predictive-back callbacks snapshot the motion profile once per gesture instead of querying device settings every progress event. Swipe-down dismissal remains scoped to normal single-item actions.
- Cap action-sheet height during the first measure; do not resize visible content after the first frame. Avoid redundant window refresh-rate attribute assignments on focus changes.
- Reuse unchanged header/controls and image bindings; speculative index warmup and thumbnails use Android background thread priority. Explicit search, listing and file operations retain their existing priority.

### Pre-release distribution
Publish each completed version as a GitHub pre-release with its matching Git tag, validated signed APK and validation notes. Retain the current development signing certificate; never publish the keystore. CI debug artifacts are separately signed.

## v0.3.11 — System Files picker
Rift Archive now registers a separate local, read-only Android DocumentsProvider. After granting local storage access in Rift, choose Files in a compatible browser/app and open the Files drawer → Rift Archive to browse shared storage. The original Rift GET_CONTENT picker is unchanged. Android controls which sources appear in its top-level chooser; the provider never bypasses URI grants or exposes Shizuku-only and private app paths.

## v0.3.12 — Progressive Recents and compact archive creation

- Recents (ordinary shared storage and Rift's own picker) now shows a bounded, verified MediaStore date-index preview before the filesystem walk; unindexed files arrive through a cancellable background scan, with stable paging and scroll-position retention. Refresh invalidates cached date hints. Privileged Shizuku browsing remains unchanged.
- Create archive uses a compact modal with inline destination selection, side-by-side format/compression controls, optional expandable password protection, and fixed actions. ZIP/7z encryption, naming, format-specific levels, and destination validation remain supported.
- Android controls the first chooser. Rift's DocumentsProvider is available from compatible system Files pickers; it cannot force its icon into Chrome/OEM-specific top-level menus.

Benchmark: the CI JVM test with 6,003 files (two indexed) measured a median 52.581 ms for the complete walk and 0.229 ms for the validated index preview across seven warmed runs. This only measures filesystem listing work, not MediaStore query time, display latency, or the performance of AOSP Files on a phone. The normal Gradle build encountered Maven Central HTTP 429; the SDK-only build succeeded, using unchanged native binaries whose hashes matched v0.3.11. All 20 Recents assertions and existing motion, APK installation and SAF regression suites passed. Android runtime testing exposed a pre-existing shared-storage archive publication permission error; the archive-specific writer now uses no-replace rename with an exclusive-create fallback. Existing destinations remain protected.



## v0.3.13 — Data integrity and interaction fixes

- Non-atomic Cut retains originals after a verified copy; atomic moves are unchanged. Review the copies before removing originals.
- New split sets include a checksum manifest. Older split sets require an explicit unverified-join confirmation.
- Overlapping batch selections collapse to their parent; partial failures are reported. Recents preserve the current viewport on automatic refresh; MIME-constrained picker previews publish earlier.
- Archive edit workspaces and privileged archive staging are separated from shared folder listings. Swipe dismissal is limited to the header of the single-file action sheet.
- See [audit follow-up](docs/AUDIT-0.3.13.md) for remaining work and verification scope.


## v0.3.14 — Audit follow-up

Stable listing generations, compact picker layout, shared thumbnails, version-bound read-only SAF grants, APK manifest/ABI validation, durable operation and installation records, private import and text draft recovery, verified provider export. See [audit follow-up](docs/AUDIT-0.3.14.md) for scope and remaining physical-device checks.

**December 30, 2026 performance refresh:** [fresh paired v0.3.14 benchmark](docs/PERFORMANCE.md#latest--v0314-benchmark-30-december-2026). The host fixture measured 8.07× faster cached 50k search versus the Java NIO reference, 11.05× faster second-page snapshot versus Rift's own rescan, and essentially tied 64 MiB copy. Java won same-volume moves. Host-side results are not Android app benchmarks.

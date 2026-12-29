# Reference APK: technical inventory

Input: zarchiver-1-0-10.apk, ZArchiver 1.0.10, package ru.zdevs.zarchiver, Android target 34, min 23.
Input SHA-256: d52013b66bc40c085c44ee557d1986c3b8f123c399aa22375bb374bd7d838fe5.

Static inspection: ZIP central directory, APK manifest metadata, DEX string table, and packaged native-library names. The reference APK contains 515 ZIP entries and nine ARM64 shared libraries, including archive-related 7z, RAR, EGG and file/control components. Manifest and DEX evidence show explicit Shizuku provider and binder integration and Android/data and Android/obb path handling. DEX names indicate archive open/compress/extract/test, add/delete/rename entries, selection, and multiple-file operations. Manifest exposes file and archive opening, APK workflows and other features.

This was a feature inventory, not recovery of original source code. Rift is an independent implementation: new Android package, new visual design, new Kotlin code and Rust dispatcher, and independently obtained library dependencies. No reference APK content, decompiled implementation, original assets, or native libraries are included in Rift.

## Scope difference

Rift v0.1 prioritizes browser, selection, copy/move/delete/create/rename, persisted bookmarks and sort preferences, Android share/open, ZIP/7z/TAR creation, RAR and other listed format reading/extraction, passwords, integrity checks, and a real Shizuku v13 user-service bridge.

It is not feature-identical to the reference. Editing an existing archive in place, selective entry extraction, split archive creation, EGG, built-in viewers/editors, APK bundle installation, plugins, and background/foreground resumable jobs are not part of this first build. Archive contents are shown in a paginated flat list. RAR is read-only. Compression and extraction run in the ordinary application process, not as shell/root; use Shizuku to move files before or after decoding where necessary.

## AOSP DocumentsUI — v0.2 direction

Reviewed official sources in the [DocumentsUI repository](https://android.googlesource.com/platform/packages/apps/DocumentsUI/) and the [DocumentsUI module overview](https://source.android.com/docs/core/ota/modular-system/documentsui). AOSP's design organizes roots in a navigation drawer, maintains directory stack/breadcrumb state, offers sorting and list/grid layouts, and models archive opening as directory-like navigation in its action handler. DocumentsUI is a privileged system component and Android's stock picker and browsing behavior varies by release. Rift is a regular app: no attempt to depend on system-only APIs, repackage DocumentsUI, or copy ZArchiver's proprietary interface.

Rift 0.2 translates those patterns into an original Kotlin layout with a location drawer, storage categories, explicit access-mode chip, current folder breadcrumbs, list/grid recycling and contextual selection actions. The same browser represents archive directories; Rust emits virtual child entries, including implicit folders. Selected extraction preserves member paths. Local ZIP/7z editing rebuilds and verifies a replacement, retaining the original backup. Shizuku staging lets Rust decode in the unprivileged app, not as the privileged service. Max-refresh requests use the highest mode at the current resolution without changing global settings.

Remaining gaps include native multipart archive formats, EGG, APK bundle installation, built-in media viewers, advanced compression controls and background/cancellable jobs.

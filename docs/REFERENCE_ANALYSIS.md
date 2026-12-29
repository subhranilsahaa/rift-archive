# Reference APK: technical inventory

Input: zarchiver-1-0-10.apk, ZArchiver 1.0.10, package ru.zdevs.zarchiver, Android target 34, min 23.
Input SHA-256: d52013b66bc40c085c44ee557d1986c3b8f123c399aa22375bb374bd7d838fe5.

Static inspection: ZIP central directory, APK manifest metadata, DEX string table, and packaged native-library names. The reference APK contains 515 ZIP entries and nine ARM64 shared libraries, including archive-related 7z, RAR, EGG and file/control components. Manifest and DEX evidence show explicit Shizuku provider and binder integration and Android/data and Android/obb path handling. DEX names indicate archive open/compress/extract/test, add/delete/rename entries, selection, and multiple-file operations. Manifest exposes file and archive opening, APK workflows and other features.

This was a feature inventory, not recovery of original source code. Rift is an independent implementation: new Android package, new visual design, new Kotlin code and Rust dispatcher, and independently obtained library dependencies. No reference APK content, decompiled implementation, original assets, or native libraries are included in Rift.

## Scope difference

Rift v0.1 prioritizes browser, selection, copy/move/delete/create/rename, persisted bookmarks and sort preferences, Android share/open, ZIP/7z/TAR creation, RAR and other listed format reading/extraction, passwords, integrity checks, and a real Shizuku v13 user-service bridge.

It is not feature-identical to the reference. Editing an existing archive in place, selective entry extraction, split archive creation, EGG, built-in viewers/editors, APK bundle installation, plugins, and background/foreground resumable jobs are not part of this first build. Archive contents are shown in a paginated flat list. RAR is read-only. Compression and extraction run in the ordinary application process, not as shell/root; use Shizuku to move files before or after decoding where necessary.

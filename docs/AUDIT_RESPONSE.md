# Audit follow-up (0.3.6)

The external audit targeted 0.3.2. Reconciled against 0.3.5 before changing the engine.

## Implemented

- Shizuku text editing uses file descriptors rather than placing full text in Binder messages. The transport caps UTF-8 payloads at 256 KiB, rejects malformed data and uses a SHA-256 optimistic concurrency check. The privileged service rejects the legacy text JSON route.
- Privileged mutations invalidate the local index even on error, and refresh waits for elevated invalidation before loading.
- Editing encrypted ZIP and 7z archives retains encryption; a password entered for an unencrypted archive does not silently encrypt it. Mixed encrypted/plain entries are rejected rather than silently changing policy. Small encrypted 7z archives no longer fall back to a plaintext header; original header-encryption policy is preserved when rewriting. ZIP filenames remain visible, and encrypted ZIPs are rewritten using AES-256 (legacy ZipCrypto is not preserved). Compression method and metadata can change on rebuild. Edits check conservative temporary-storage requirements before staging.
- App-owned UUID staging directories are pruned after 24 hours; cleanup skips symlink traversal and does not touch originals. Failed staging is cleaned up.
- Search keeps stale results dimmed and non-interactive during replacement, highlights matching filename substrings, displays containing paths and offers navigation to the containing folder. Local search scope and query survive rotation. Some controls have larger touch targets. Relative DirEntry metadata avoids rebuilding the full path for privileged indexing.
- Version metadata in the reproducible APK build now comes from Gradle rather than a stale hard-coded service version.
- The proposed asynchronous postings / early chunks / Finder combination was tested but rejected due to increased warm-query latency. Existing lazy local metadata, shared index rows, optimized release profile, and file context sheet from the prior versions remain.

## Deliberately not changed or still open

- Do not use non-atomic check-then-rename: a concurrent creation could be overwritten. Existing no-replace behavior remains.
- Parallel directory walking needs Android/FUSE, battery and thermal benchmarking. Persistent indexing needs reliable invalidation and stale-data rules.
- Full saved UI/clipboard/selection state, background operation lifecycle, cancellable progress service, trash/undo, thumbnail scheduling improvements, RecyclerView/refactor, broader accessibility and backup recovery remain follow-up work. No claim that every audit recommendation is resolved.
- Native and host Kotlin tests are not substitutes for physical-device validation of Shizuku Binder behavior, Android filesystem performance, animation or refresh rates.

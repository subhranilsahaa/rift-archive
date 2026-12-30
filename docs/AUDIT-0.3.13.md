# Audit follow-up — 0.3.13
This is a bounded remediation, not a claim that every audit finding is closed.

## Implemented
1. Non-atomic cut: verified copy, retain original, report retention. Same-volume rename is atomic and no-clobber. No recursive deletion of live originals.
2. New split manifest: count, total size, SHA-256 for all parts and whole file; refuse missing, extra, modified parts. Legacy/raw sets require explicit consent and remain unverified.
3. Parent/descendant collapse in copy, move, delete and create; selection cap 500; report partial batch failures, avoid retrying completed sources.
4. Local edit workspace in app cache, finished replacement verified at destination before backup/rename; Shizuku archive staging uses scoped app-specific storage on Android 11+ with cleanup, no shared-root fallback. Older Android versions must use local mode for privileged archive creation/extraction. Old shared-root stages intentionally not blindly deleted.
5. Smaller indexed Recents preview, MIME-constrained query and first-match callback for sparse picker requests. Local auto-refresh retains visible rows until full result, path ranks are precomputed.
6. Single-file action sheet header drag only; action bar stays mounted while blocked; editor retains text after save failure; picker sort stays in Recents; About reads runtime version; light secondary text contrast improved.

## Remaining / partial
- Full immutable snapshots for privileged browse/search and external-change invalidation; measured AOSP-versus-Rift Recents latency and frame-time profiling on physical devices.
- Compact picker landscape/IME layout, thumbnail fan-out, consistent reduced-motion/accessibility, selection and refresh edge cases in picker.
- Durable identity for SAF grants, document-provider notification/writes, connected-tree lifecycle and pending package installer sessions; multi-APK split compatibility policy.
- Durable operation state and stronger platform-specific shared-output publication, backup/metadata fidelity, legacy shared stages recovery, provider export verification. Verify scoped external staging on real Shizuku devices; availability depends on shell permissions.
- Remaining performance, user-interface and crash/recovery tests from the original audit.

The intentional safety tradeoff is that a non-atomic Cut becomes a copy and leaves the source untouched. This is not a silent move. A raw join without a manifest is not advertised as verified. 

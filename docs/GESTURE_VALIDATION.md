# Swipe-down action sheet and Android predictive back

The existing contextual file/folder, multi-selection and archive member sheets share one dismissible layout. A downward gesture from the handle, heading, or action content at its scroll top moves the panel with the finger. Short gestures restore it, while a deliberate drag/fling closes it. Existing click, close button, outside tap, archive/file operations and scroll behavior are preserved. A second pointer cancels a drag. Accessibility users retain the explicit Dismiss actions control.

The app opts into the platform back API on Android 13+, with **native Android 14+ OnBackAnimationCallback** progress and cancellation for its custom sheets and in-activity navigation. When the browser/picker no longer has an internal back action the callback is unregistered so the OS owns the exit animation. Android 8–12 uses the original legacy back implementation. No AndroidX dependency or replacement edge-swipe recognizer.

## Validation
```bash
bash scripts/test-motion.sh
```
CI assembles the debug APK and runs motion/drag policy checks. Device-side verification still required:

- Android 14+ gestural navigation: cancel and commit edge-back from either edge with a sheet open; repeat in folders, archive navigation, active search, selection, picker and at root; confirm no navigation on cancellation.
- Android 13 and 8–12: ordinary system Back and close button continue to work.
- Tap an action, tap outside, drag handle, short drag, fast downward fling, horizontal drag, and multi-touch cancellation. In landscape/large action lists, scroll to a lower action, scroll back up, then swipe down from the top; no accidental action should run.
- Confirm busy operation protection, picker discard confirmation, reduced/off motion, app rotation and reopening a sheet.
- Check copy, cut, rename and delete confirmation, archive member panels and Shizuku mode on disposable files.

A successful CI build is not equivalent to a physical Android touch or predictive-animation test.

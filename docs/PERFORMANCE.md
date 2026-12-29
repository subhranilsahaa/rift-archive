# Directory-list benchmark — Rift 0.2.0

Measured on the same Linux x86_64 workspace (reported CPU: AMD EPYC 9V74), with optimized Rust 1.88 and OpenJDK 17. This is a **host-side engine microbenchmark**, not an Android/AOSP device benchmark. It excludes JNI, Binder, UI rendering, Android's storage virtualization, device heat and I/O contention.

The Java 17 comparator implements a conventional Java NIO file manager's listing workflow, not Google Files or the actual AOSP app: read directory, collect no-follow file metadata, sort directory-first/name (case-insensitive), and serialize total and first 180 rows. Rust runs Rift's real JSON dispatcher. Fixtures are deterministic ASCII names, 5% directories, remainder tiny files, created in shuffled order. Each process performs 10 warmups and 25 measured runs on warm filesystem caches; reported median and nearest-rank p95 (24th of 25). The two implementations run sequentially; other workloads and JVM warmup can affect results.

| Entries | Rust initial median (ms) | Java initial median (ms) | Rust optimized median (ms) | Java rerun median (ms) | Rust optimized p95 (ms) | Java rerun p95 (ms) |
|---:|---:|---:|---:|---:|---:|---:|
| 1,000 | 2.533 | 4.930 | 1.860 | 5.897 | 2.017 | 14.935 |
| 10,000 | 44.648 | 30.224 | 17.621 | 32.496 | 21.960 | 54.406 |

The optimized engine was about 3.17x and 1.84x as fast as the Java comparator in these two measured runs (median times). The initial implementation lost at 10,000 entries. Replacing eager per-entry JSON maps with compact typed metadata and serializing only the requested page reduced that overhead. These are not universal speedup claims; storage, Java implementation, query, sorting, and cache state matter.

Reproduce:
```bash
./benchmarks/run-list.sh
```
Requires Python 3, JDK17, Rust and cached Cargo dependencies. No private files are used.

## Real-device validation still required

Install Rift plus the phone's usual file manager. Use identical disposable folder fixtures. Compare cold/warm opening time, large directory scroll frame timing (ADB gfxinfo/Perfetto, 8.33 ms at 120 Hz), copy/extract throughput, memory and battery, and repeat under Shizuku mode. Check About's requested/actual refresh rate and system refresh indicator; Android may override the requested max. No Android device was attached to this workspace.

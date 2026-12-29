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

## v0.3.0 picker paging and device-wide search

Same host methodology as above: Rust optimized release build, same Linux workspace and OpenJDK17; generated disposable files only. These are backend-only measurements, not a measured comparison against the Google Files/AOSP Android app. UI frame times, Binder/JNI, MediaStore, Shizuku and physical phone I/O are excluded.

Picker benchmark (`cargo run --release --offline --manifest-path native/Cargo.toml --example picker_bench`): 10,000 entries, five warmups, 25 measured trials. Initial scan: median 23.369 ms, p95 42.377 ms. Cached 256-row page: median 0.747 ms, p95 3.970 ms. Fresh 180-row listing rescanning storage: median 18.828 ms, p95 32.029 ms. Snapshot paging was about 25x faster than the fresh scan. This run predates the additional fast-path improvement for unrestricted MIME matches.

Search benchmark (`./benchmarks/run-search.sh`): fixtures contain 10,000 or 50,000 files in 200 nested directories; 1% contain the substring madan. Identical case-insensitive substring query, directory-first/name ordering and serialization of up to 256 matching rows. Filesystem caches warm, 10 warmups, 25 measured runs. Java uses NIO walkFileTree with BasicFileAttributes and an equivalent response builder; it is not a proprietary Android file manager. Cold Rust means a freshly rebuilt in-process index, not cold disk caches. Java cached keeps a list and searches it linearly; Rust uses a bounded trigram posting index and verifies exact substrings. Neither is a universal representation of all Android file managers.

| Files | Rust cold median / p95 (ms) | Java scan median / p95 (ms) | Rust warm median / p95 (ms) | Java cached median / p95 (ms) |
|---:|---:|---:|---:|---:|
| 10,000 | 31.042 / 80.705 | 29.739 / 48.422 | 0.392 / 0.774 | 0.411 / 1.108 |
| 50,000 | 173.577 / 400.555 | 181.651 / 392.737 | 0.977 / 2.097 | 2.244 / 5.492 |

Warm search was 76x/186x quicker than the repeated full Java scan, and about 1.05x/2.30x quicker than the Java cached implementation in this specific run. Cold indexing has a cost and 10k cold Rust was slightly slower in this run. An earlier linear Rust index had warm medians 0.817/3.067 ms; the Java cached comparator won that round. Trigram indexing and sorting once trade cold CPU/memory for faster repeated substring queries. For short queries and exceptionally large filename dictionaries Rift falls back to a linear in-memory scan. Max index: 150,000 visited entries; max posting budget: 5 million entries. User-facing search has a 100 ms debounce and calls JNI; the benchmark excludes this intentional delay. Physical-device comparisons remain required.

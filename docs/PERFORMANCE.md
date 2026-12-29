# Rift performance measurements

## Latest — v0.3.6 current-engine benchmark (29 December 2026)

A fresh successful [GitHub Actions benchmark](https://github.com/subhranilsahaa/rift-archive/actions/runs/52527193055) measured Rift's **current v0.3.6 Rust engine** at source commit `a077dd1f50da587ade52ecb4c1af6509cb802121` (only the benchmark workflow differs from v0.3.6 commit `b407456d3e561ed30924eb2dcb36f4a9e1b0b387`). Raw logged summary: [current-engine-0.3.6-20261229.txt](../benchmarks/results/current-engine-0.3.6-20261229.txt).

Same Ubuntu 24.04 x86-64 hosted runner, reported CPU AMD EPYC 9V74, Rust 1.88.0 optimized release profile, Temurin OpenJDK 17.0.21.1. Both existing comparators run sequentially against identical deterministic disposable fixtures. Each operation has 10 warmups and 25 timed trials with warm filesystem caches; values are median / nearest-rank p95 wall-clock milliseconds. Listing sorts directory-first/name and serializes the first 180 entries; search uses a case-insensitive substring with 1% matching files and serializes up to 256 rows. The Java NIO comparator eagerly reads metadata and uses a cached linear filename search; Rift uses lazy page metadata and an index. This compares complete engine workflows, not programming languages in isolation.

| Workload | Rift Rust median / p95 (ms) | Java NIO median / p95 (ms) | Java/Rift median ratio |
|---|---:|---:|---:|
| List 1,000 entries | 1.104 / 1.260 | 5.437 / 6.688 | 4.92× |
| List 10,000 entries | 5.103 / 5.189 | 29.457 / 35.398 | 5.77× |
| Search 10,000 files, cold index vs full scan | 8.634 / 8.691 | 29.128 / 33.171 | 3.37× |
| Search 10,000 files, cached | 0.199 / 0.218 | 0.154 / 0.266 | 0.77× |
| Search 50,000 files, cold index vs full scan | 37.935 / 39.597 | 133.579 / 135.728 | 3.52× |
| Search 50,000 files, cached | 0.493 / 0.516 | 0.754 / 0.894 | 1.53× |

Rust progressive (not complete-result latency): 10k initial response 0.049 / 0.057 ms (may be empty), first nonempty match 5.858 / 5.889 ms; 50k initial response 0.179 / 0.204 ms (may be empty), first nonempty match 6.833 / 7.181 ms (5 ms polling). Java won the 10k cached median by 0.045 ms. Ratios above one favor Rift; ratios below one favor Java.

**Limitations:** This is a single host-side engine benchmark, not a measurement of Google Files, AOSP Files, or any individual Android file manager. It excludes Android UI/rendering, JNI/Binder, Shizuku, actual phone storage and thermal effects; cold means a new in-memory index, not a cold disk cache. Host scheduling, implementation and fixture composition may affect results. Use physical-device testing for device-specific claims.

Reproduce on Linux with JDK 17 and Rust 1.88.0:
```bash
cargo fetch --locked --manifest-path native/Cargo.toml
bash benchmarks/run-list.sh
bash benchmarks/run-search.sh
```
Or run the **Engine benchmark** GitHub Actions workflow and inspect the uploaded output.

## Directory-list benchmark — Rift 0.2.0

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

## v0.3.1 progressive search (29 December 2026)

Same host fixture and operation as above; 25 measured trials after 10 warmups. Each value is median / p95 in milliseconds. This is an engine-level comparison, not the stock Android Files interface or a mounted Android filesystem.

| Operation | 10,000 files | 50,000 files |
|---|---:|---:|
| Java recursive scan + query | 31.082 / 113.039 | 189.884 / 879.973 |
| Java cached filename search | 0.465 / 2.164 | 2.857 / 11.730 |
| Rust full cold index + query | 48.899 / 105.854 | 203.564 / 314.310 |
| Rust warm index search | 0.478 / 2.731 | 0.954 / 1.317 |
| Rust initial progressive response (may be empty) | 0.259 / 1.779 | 0.205 / 1.092 |
| Rust first nonempty progressive result (5 ms polling) | 40.378 / 84.849 | 146.269 / 241.430 |

With 50,000 files, the warm Rust query is about 199x faster than rescanning with the benchmark Java implementation, and 3x faster than its cached query. The 10k cached queries are effectively tied; Java's cold complete query won on both fixture sizes, and Java's cold scan also beat the progressive first match on the 10k fixture. The progressive approach improves responsiveness without promising that the first match or completed scan always beats another implementation. Android UI includes the 65 ms debounce, 220–420 ms polling while indexing, JNI/Binder, rendering, device storage latency and other overhead. First response is not first result. The 10k run overlapped part of APK packaging, so timings may include host contention.

Validation: all 12 Rust tests passed with APK and RAR fixtures enabled, including the progressive search regression, in the default parallel test runner. ARM64 and x86_64 Android libraries built; signed APK was verified with the previous certificate. Physical Android device search and UI frame timings are not yet measured.

## v0.3.3 release profile comparison

Same Rust source and lockfile, Rust 1.88.0, x86_64 Linux host, synthetic local filesystem fixture. Compared Cargo's prior release defaults (opt-level 3, no debug info, 16 codegen units, lto=false) against fat LTO and one codegen unit. Four paired runs (default/fat, fat/default, fat/default, default/fat) use the same fixture and exclude initial warmups; each test validates expected counts or extracted bytes. Timings include native dispatch and JSON response serialization, not Kotlin/JNI, rendering, cloud I/O or Android storage overhead. A cold search invalidates the in-process index, not the OS page cache.

The table reports the median of the four per-run median wall-clock times, in milliseconds. Lower is better. Raw median and p95 per trial: [CSV](../benchmarks/results/release-profiles-0.3.3.csv).

| Workload | Old profile | Fat LTO / 1 CGU | Latency change | Samples per profile |
|---|---:|---:|---:|---:|
| cold_search_50k | 230.1934 | 207.6399 | -9.8% | 60 |
| warm_search_50k | 0.1545 | 0.1083 | -29.9% | 400 |
| directory_listing_5k | 13.7730 | 13.3319 | -3.2% | 160 |
| zip_compress_8MiB | 173.4381 | 179.1277 | +3.3% | 40 |
| zip_list_65_entries | 0.1945 | 0.1547 | -20.4% | 160 |
| zip_extract_8MiB | 10.5695 | 8.8436 | -16.3% | 40 |

The benchmark executable decreased from 3,592,552 to 3,126,648 bytes (13.0% reduction). This includes host code, not the Android native library. Warm indexed search improved in all four paired runs; cold search and archive results vary with filesystem/cache and host scheduling. In an earlier 25-sample run, cold full 10k/50k scans were 3.1%/2.9% slower while warm indexed search was 40.3%/26.5% faster. Do not generalize the cold-search or archive medians into guaranteed speedups: ZIP compression was 3.3% slower on aggregate, and tails also varied. The profile is enabled for its consistently better warm search and smaller native code, prioritising the interactive path. Fat LTO may lengthen compilation. There is no new on-device comparison, and Android display refresh/frame pacing are unaffected by these compiler flags.

Reproduce from the repo root: `benchmarks/run-profiles.sh` (Cargo/Rust 1.88, Python 3.9+, local filesystem; optionally pass `--offline` when dependencies are cached). Raw CSV files are kept in the script's work directory. Use an idle machine, and alternate order as in the script.

## v0.3.4 lazy metadata and indexed paging

Two paired host rounds, old/new then new/old, same synthetic fixtures and release compiler profile. Median of per-run medians, milliseconds. Full data and p95 in [raw results](../benchmarks/results/index-0.3.4.txt). These are Linux engine timings, not stock Android Files or on-device UI measurements.

| Workload | v0.3.3 | v0.3.4 | Speedup |
|---|---:|---:|---:|
| 10k directory listing | 32.811 | 6.211 | 5.28x |
| 50k selective cold complete search | 186.160 | 72.264 | 2.58x |
| 50k selective warm query | 0.747 | 0.660 | 1.13x |
| 50k selective first matching result | 52.486 | 17.176 | 3.06x |
| 10k broad cold complete search | 42.024 | 29.225 | 1.44x |
| 10k broad warm query | 4.139 | 2.225 | 1.86x |
| 10k broad first matching result | 9.363 | 22.173 | 0.42x |

Name-based pages hydrate metadata only for visible candidates; unknown directory entry types fall back to metadata. Size/date sorts remain eager. The native progressive response for broad queries regressed; adaptive Kotlin polling and debounce are faster by policy, not yet tested on-device. Android filesystem behavior may differ. Reproduce using `benchmarks/run-index-comparison.sh`.

## v0.3.6 audit experiment (not shipped)

The proposed combination of early progressive chunks, reusable substring finder and deferred trigram postings was compared against v0.3.5 in two alternating host rounds using the same fixtures and release compiler profile. Median of the two run medians, milliseconds; see [raw results](../benchmarks/results/audit-experiment-0.3.6.txt) for p95 and individual rounds.

| Workload | v0.3.5 | Experimental patch |
|---|---:|---:|
| 50k selective cold complete | 85.302 | 75.315 |
| 50k selective warm query | 0.849 | 1.032 |
| 50k selective first matching result | 19.986 | 20.881 |
| 10k broad cold complete | 30.919 | 33.744 |
| 10k broad warm query | 1.990 | 3.285 |

The experimental patch was **rejected**: its cold complete selective gain did not justify worse warm tail latency and broad-query performance. The shipped version keeps the existing eager trigram index and progressive batch size, and uses relative directory-entry metadata for privileged scans. These timings are of the rejected experiment, not the final v0.3.6 APK, not a physical Android comparison. The UI keeps previous results visible but inactive while the next query loads, so it avoids a distracting empty-list flash without interacting with stale results.

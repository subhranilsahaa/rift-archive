# Rift performance measurements

## Latest — v0.3.14 benchmark (30 December 2026)

[Successful GitHub Actions run 52780954694](https://github.com/subhranilsahaa/rift-archive/actions/runs/52780954694) measured the released engine at `739e0a3ed073bba36b5bcfc1691be5702c761030` on benchmark-only branch commit `fa7e52f887f61171f8a4efff8cdf4928536a6002`. No production app or native engine code was changed for the benchmark. The [raw results, including each round's p95](../benchmarks/results/v0.3.14-20261230.txt) and [reproducible runner](../benchmarks/run-v0314.sh) are included.

**Method:** Ubuntu 24.04 x86-64 runner, AMD EPYC 9V45 (4 allocated CPUs), Rust 1.88.0 release with fat LTO, OpenJDK 17.0.21.1. Two paired rounds on the same host, Rust→Java then Java→Rust. Listing/search: 10 warmups and 25 timed trials per engine/workload/round. Copy/move: 5 warmups and 15 timed trials per engine/workload/round. Table values are the arithmetic mean of the two per-round medians in milliseconds; raw per-round median and nearest-rank p95 remain available. All fixtures are deterministic disposable files, no user data. All assertions completed.

| Workload | Rift Rust (ms) | Java NIO (ms) | Java/Rift |
|---|---:|---:|---:|
| List 1,000 entries, first 180 rows | 0.88550 | 3.81900 | 4.31× |
| List 10,000 entries, first 180 rows | 5.35785 | 26.89100 | 5.02× |
| Search 10,000 files, selective cached | 0.03650 | 0.14050 | 3.85× |
| Search 50,000 files, selective cached | 0.09400 | 0.75850 | 8.07× |
| Search 10,000 files, selective cold complete | 7.32050 | 27.04950 | 3.70× |
| Search 50,000 files, selective cold complete | 32.84400 | 123.40650 | 3.76× |
| Search 10,000 files, broad cached | 0.50700 | 2.89600 | 5.71× |
| Search 10,000 files, broad cold complete | 10.81350 | 28.95550 | 2.68× |
| Copy 64 MiB file | 16.15550 | 16.04850 | 0.99× |
| Copy 1,000 × 4 KiB files | 26.61700 | 29.52500 | 1.11× |
| Same-volume move 64 MiB | 0.04150 | 0.01450 | 0.35× |
| Same-volume move directory | 0.02600 | 0.01550 | 0.60× |

Ratios greater than one favor Rift; less than one favor Java. The 64 MiB copy is essentially tied, Java is approximately 2.86× faster on the same-volume 64 MiB rename (an absolute 0.027 ms difference), and Java is also faster on the same-volume directory rename. Those moves are metadata operations, not byte transfers. Copy/move fixtures are checked against SHA-256 contents, source retention/removal, and cleanup outside the timed section. Rift uses private staging and no-replace publication; Java NIO copies directly and is not identical in safety semantics.

### Rift's own stable pagination

The first-page listing uses the new snapshot generation in v0.3.14. A second-page snapshot request returns exactly the same 180-item page as a full fresh scan; each trial asserts equality, then cancels the snapshot.

| Directory entries | Cached page 2 (ms) | Fresh rescan of page 2 (ms) | Rescan/cached |
|---|---:|---:|---:|
| 1,000 | 0.40935 | 0.90160 | 2.20× |
| 10,000 | 0.42910 | 4.74265 | 11.05× |

**Scope and limitations:** Java NIO is a conventional reference implementation, not AOSP Files, Google Files, or another installed app. It eagerly collects metadata for listing and uses a linear cached filename list for search; Rift uses lazy metadata and indexed matching. The benchmark measures engine/dispatcher and serialization completion on warm host filesystem caches; cold search refers to a rebuilt in-memory index, not cold disk. It excludes Android UI, debounce, JNI/Binder, MediaStore, Shizuku, SAF, device storage/thermal behavior and durable fsync throughput. Do not use these numbers to claim physical phone or third-party app superiority.

Reproduce from the repository root with JDK 17, Rust 1.88.0 and Cargo dependencies available:

```bash
bash benchmarks/run-v0314.sh
```

## v0.3.7 search optimization and file-operation benchmark (29 December 2026)

A [successful paired GitHub Actions run](https://github.com/subhranilsahaa/rift-archive/actions/runs/52529927834) tested the direct picker-page serialization candidate `77e0993e9b53bc0ed8d4c959ce32dad80ebdab53` versus the original v0.3.6 engine `b407456d3e561ed30924eb2dcb36f4a9e1b0b387`. The v0.3.7 engine includes the tested candidate unchanged. Exact logged environmental details, per-round medians and p95: [raw data](../benchmarks/results/search-fileops-0.3.7-20261229.txt).

### Cached search

The index, cancellation, filtering, ordering, symlink handling and metadata hydration policy remain unchanged. Instead of building intermediate JSON objects and cloning visible indexed rows, the picker now uses typed borrowed rows and directly serializes its existing response envelope. JSON escaping, page offsets, session validation, and restricted-search owned-row materialization remain intact. A new regression test checks escaped/Unicode names, the same indexed and direct listing response, and generation cancellation.

Same Ubuntu 24.04 x86-64 runner (AMD EPYC 9V45, Rust 1.88.0, Temurin 17.0.21.1), two alternating old/new and new/old rounds, identical generated fixtures, 10 warmups + 25 timed trials per engine/workload/round. Values below are the median of the two round medians in milliseconds (average of two). Cold means a fresh in-memory index on warm filesystem caches; Java's cached baseline is a linear cached NIO filename list. This is a host-engine test, not an Android end-to-end or stock Files benchmark.

| Search workload | Rust v0.3.6 | Rust candidate | Java NIO | Java/candidate |
|---|---:|---:|---:|---:|
| 10k selective cached | 0.1825 | 0.0405 | 0.1060 | 2.62× |
| 50k selective cached | 0.4615 | 0.1015 | 0.8390 | 8.27× |
| 10k broad cached (all match) | 0.8960 | 0.5545 | 3.2265 | 5.82× |
| 10k selective cold complete | 8.2125 | 8.1585 | 29.7240 | 3.64× |
| 50k selective cold complete | 38.2105 | 38.3405 | 129.5345 | 3.38× |
| 10k broad cold complete | 12.3705 | 12.3880 | 31.4570 | 2.54× |

10k selective warm latency improved by 77.8% (4.51×); 50k warm latency improved by 78.0% (4.55×). Warm medians improved in both rounds and both selective and broad fixtures. The optimization doesn't promise faster cold scans: 50k and broad cold aggregate medians increased slightly, and broad progressive first matching result varied. No new native-on-phone timings.

### File copy and same-volume cut/move

The same run measured Rift's actual JSON dispatcher versus a conventional Java NIO workflow: `Files.copy` for one file, recursive `walkFileTree` + `Files.copy` for a directory, `Files.move` for same-volume moves. Fixtures used a generated nonsparse 64 MiB file and 1,000 × 4 KiB files in ten folders. Each strategy ran 5 warmups and 15 measured operations per workload per round, alternating Rust/Java then Java/Rust. Verification of the destination SHA-256, source persistence or removal, and cleanup/reversal ran outside the timed region. No user files were used. Reported median is the average of the two round medians.

| Workload | Rift Rust (ms) | Java NIO (ms) | Result |
|---|---:|---:|---|
| Copy 64 MiB file | 17.032 | 16.884 | Essentially tied; Java slightly faster |
| Copy 1,000 × 4 KiB tree | 28.985 | 32.041 | Rift ~1.11× faster (9.5% lower latency) |
| Same-volume move 64 MiB file | 0.0400 | 0.0160 | Java 2.50× faster (0.024 ms difference) |
| Same-volume move tree | 0.0355 | 0.0170 | Java 2.09× faster (0.0185 ms difference) |

Rift stages copies and uses no-replace publishing and validation; the Java comparator copies directly without identical staging or protection against concurrent destination creation. Rust's 64 MiB copy had a worse p95 (~32.9–33.6 ms vs Java ~17.1–19.0 ms). Both moves are same-filesystem metadata renames, not 64 MiB byte transfers. This is warm-cache host completion time, not durable fsync throughput, physical Android/FUSE or SAF/Shizuku performance, cross-volume move, cloud I/O, UI latency, archive extraction/compression, or battery/thermal testing. Results cannot establish that Rift is faster than specific third-party file managers.

Reproduce via `bash benchmarks/run-search-fileops.sh b407456d3e561ed30924eb2dcb36f4a9e1b0b387` or **Search and file operations benchmark** Actions workflow. It checks out the baseline in a temporary worktree, runs native regression tests, and generates disposable fixtures.

## v0.3.6 current-engine benchmark (29 December 2026)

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

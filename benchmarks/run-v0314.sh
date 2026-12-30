#!/usr/bin/env bash
set -euo pipefail
ROOT="$(cd "$(dirname "$0")/.." && pwd)"
cd "$ROOT"
WORK="$(mktemp -d)"
trap 'rm -rf "$WORK"' EXIT
printf 'SOURCE %s\n' "$(git rev-parse HEAD)"
printf 'RELEASE SOURCE 739e0a3ed073bba36b5bcfc1691be5702c761030\n'
date -u
uname -a
lscpu | grep -E 'Architecture:|CPU\(s\):|Model name:|CPU MHz:' || true
rustc --version
java -version
cargo build --release --locked --manifest-path native/Cargo.toml --example snapshot_bench --example search_bench --example file_ops_bench
javac -d "$WORK" benchmarks/ListBench.java benchmarks/SearchBench.java benchmarks/FileOpsBench.java
python3 - "$WORK" <<'PY'
from pathlib import Path
import random,sys
work=Path(sys.argv[1])
for n in (1000,10000):
    p=work/f'list{n}';p.mkdir()
    ids=list(range(n));random.Random(42).shuffle(ids)
    for i in ids:
        d=p/f'File_{i:05}.txt'
        if i%20==0:d.mkdir()
        else:d.write_bytes(b'benchmark\n')
for n in (10000,50000):
    p=work/f'search{n}'
    for j in range(100): (p/f'folder_{j:03}'/'nested').mkdir(parents=True)
    ids=list(range(n));random.Random(42).shuffle(ids)
    for i in ids: (p/f'folder_{i%100:03}'/'nested'/f"{'madan' if i%100==0 else 'file'}_{i:05}.txt").write_bytes(b'fixture\n')
p=work/'searchbroad'
for j in range(100):
    d=p/f'dir-{j}';d.mkdir(parents=True)
    for i in range(100):(d/f'madan-{i:03}.txt').write_bytes(b'x'*(1+i%19))
src=work/'ops'/'source';src.mkdir(parents=True);rng=random.Random(42)
with (src/'large.bin').open('wb') as f:
    for _ in range(64):f.write(rng.randbytes(1024*1024))
for group in range(10):
    d=src/'tree'/f'folder_{group:02}';d.mkdir(parents=True)
    for i in range(100):(d/f'file_{i:03}.bin').write_bytes(rng.randbytes(4096))
PY
for order in "rust java" "java rust";do
  echo "=== ROUND $order ==="
  for n in 1000 10000;do
    for e in $order;do
      echo "LIST $n $e"
      if [ "$e" = rust ];then native/target/release/examples/snapshot_bench "$WORK/list$n" "$n";else java -cp "$WORK" ListBench "$WORK/list$n" "$n";fi
    done
  done
  for w in "10000:100" "50000:500" "broad:10000";do
    n="${w%:*}";expected="${w#*:}"
    for e in $order;do
      echo "SEARCH $n $e"
      if [ "$e" = rust ];then native/target/release/examples/search_bench "$WORK/search$n" "$expected";else java -cp "$WORK" SearchBench "$WORK/search$n" "$expected";fi
    done
  done
  for e in $order;do
    echo "FILEOPS $e"
    if [ "$e" = rust ];then native/target/release/examples/file_ops_bench "$WORK/ops";else java -cp "$WORK" FileOpsBench "$WORK/ops";fi
  done
done
echo "BENCHMARK COMPLETE"

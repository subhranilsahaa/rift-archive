#!/usr/bin/env bash
set -euo pipefail
ROOT="$(cd "$(dirname "$0")/.." && pwd)"
BASE="${1:?Supply baseline commit}"
WORK="$(mktemp -d)"
cleanup(){ git -C "$ROOT" worktree remove --force "$WORK/base" >/dev/null 2>&1 || true; rm -rf "$WORK"; }
trap cleanup EXIT
export CARGO_TARGET_DIR="$WORK/target"
echo "Baseline: $(git -C "$ROOT" rev-parse "$BASE")"
echo "Candidate: $(git -C "$ROOT" rev-parse HEAD)"
uname -a
lscpu
rustc --version
java -version
cargo test --release --locked --manifest-path "$ROOT/native/Cargo.toml"
cargo build --release --locked --manifest-path "$ROOT/native/Cargo.toml" --example search_bench --example file_ops_bench
cp "$CARGO_TARGET_DIR/release/examples/search_bench" "$WORK/new"
cp "$CARGO_TARGET_DIR/release/examples/file_ops_bench" "$WORK/fileops"
git -C "$ROOT" worktree add --detach "$WORK/base" "$BASE"
cargo build --release --locked --manifest-path "$WORK/base/native/Cargo.toml" --example search_bench
cp "$CARGO_TARGET_DIR/release/examples/search_bench" "$WORK/old"
"${JAVA_HOME:+$JAVA_HOME/bin/}javac" -d "$WORK" "$ROOT/benchmarks/SearchBench.java" "$ROOT/benchmarks/FileOpsBench.java"
python3 - "$WORK" <<'PY'
from pathlib import Path
import random,sys
work=Path(sys.argv[1])
for n in (10000,50000):
    p=work/f'search{n}'
    for j in range(100): (p/f'folder_{j:03}'/'nested').mkdir(parents=True)
    ids=list(range(n)); random.Random(42).shuffle(ids)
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
for order in "old new" "new old";do
    echo "=== SEARCH ROUND: $order ==="
    for workload in "10000:100" "50000:500" "broad:10000";do
        fixture="${workload%:*}";expected="${workload#*:}"
        for engine in $order;do
            echo "SEARCH $fixture $engine"
            "$WORK/$engine" "$WORK/search$fixture" "$expected"
        done
        echo "SEARCH $fixture java"
        "${JAVA_HOME:+$JAVA_HOME/bin/}java" -cp "$WORK" SearchBench "$WORK/search$fixture" "$expected"
    done
done
echo "=== FILE OPS ROUND: rust java ==="
"$WORK/fileops" "$WORK/ops"
"${JAVA_HOME:+$JAVA_HOME/bin/}java" -cp "$WORK" FileOpsBench "$WORK/ops"
echo "=== FILE OPS ROUND: java rust ==="
"${JAVA_HOME:+$JAVA_HOME/bin/}java" -cp "$WORK" FileOpsBench "$WORK/ops"
"$WORK/fileops" "$WORK/ops"

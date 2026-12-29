#!/usr/bin/env bash
set -euo pipefail
cd "$(dirname "$0")/.."
tmp=$(mktemp -d)
trap 'rm -rf "$tmp"' EXIT
python3 - "$tmp" <<'PY'
import os,random,sys
for n in (1000,10000):
    path=os.path.join(sys.argv[1],str(n));os.mkdir(path)
    ids=list(range(n));random.Random(42).shuffle(ids)
    for i in ids:
        file=os.path.join(path,f"File_{i:05}.txt")
        if i%20==0:os.mkdir(file)
        else:
            with open(file,"wb") as f:f.write(b"benchmark\n")
PY
cargo build --release --offline --manifest-path native/Cargo.toml --example list_bench
"${JAVA_HOME:+$JAVA_HOME/bin/}javac" -d "$tmp" benchmarks/ListBench.java
for n in 1000 10000;do
  native/target/release/examples/list_bench "$tmp/$n" "$n"
  "${JAVA_HOME:+$JAVA_HOME/bin/}java" -cp "$tmp" ListBench "$tmp/$n" "$n"
done

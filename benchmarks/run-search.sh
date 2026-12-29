#!/usr/bin/env bash
set -euo pipefail
cd "$(dirname "$0")/.."
tmp=$(mktemp -d)
trap 'rm -rf "$tmp"' EXIT
python3 - "$tmp" <<'PY'
import os,sys,random
for n in (10000,50000):
    root=os.path.join(sys.argv[1],str(n));os.mkdir(root)
    for j in range(100): os.makedirs(os.path.join(root,f"folder_{j:03}","nested"))
    ids=list(range(n));random.Random(42).shuffle(ids)
    for i in ids:
        d=os.path.join(root,f"folder_{i%100:03}","nested")
        name=f"{'madan' if i%100==0 else 'file'}_{i:05}.txt"
        with open(os.path.join(d,name),"wb") as f:f.write(b"fixture\n")
PY
cargo build --release --offline --manifest-path native/Cargo.toml --example search_bench
"${JAVA_HOME:+$JAVA_HOME/bin/}javac" -d "$tmp" benchmarks/SearchBench.java
for n in 10000 50000; do
  echo "Entries: $n (+200 directories)"
  native/target/release/examples/search_bench "$tmp/$n" "$((n/100))"
  "${JAVA_HOME:+$JAVA_HOME/bin/}java" -cp "$tmp" SearchBench "$tmp/$n" "$((n/100))"
done

#!/usr/bin/env bash
# Build search_bench and list_bench with --release on both revisions, then pass
# their executable directories (v0.3.3 first and the candidate second).
set -euo pipefail
OLD="$(cd "${1:?baseline example directory}" && pwd)"
NEW="$(cd "${2:?candidate example directory}" && pwd)"
WORK="${RIFT_INDEX_WORK:-$(mktemp -d)}"
mkdir -p "$WORK"; WORK="$(cd "$WORK" && pwd)"
python3 - "$WORK" <<'PY'
import pathlib, random, sys
p=pathlib.Path(sys.argv[1])
for d in range(100):
    path=p/'selective'/f'folder_{d:03}'/'nested'
    path.mkdir(parents=True,exist_ok=True)
    broad=p/'broad'/f'dir-{d}'
    broad.mkdir(parents=True,exist_ok=True)
    for i in range(100):
        (broad/f'madan-{i:03}.txt').write_bytes(b'x'*(1+i%19))
ids=list(range(50000)); random.Random(42).shuffle(ids)
for i in ids:
    path=p/'selective'/f'folder_{i%100:03}'/'nested'
    (path/f"{'madan' if i%100==0 else 'file'}_{i:05}.txt").write_bytes(b'fixture\n')
flat=p/'flat'; flat.mkdir(exist_ok=True)
ids=list(range(10000)); random.Random(42).shuffle(ids)
for i in ids:
    f=flat/f'File_{i:05}.txt'
    if i%20==0:f.mkdir(exist_ok=True)
    else:f.write_bytes(b'benchmark\n')
PY
for run in old:1 new:1 new:2 old:2; do
  profile="${run%:*}"; round="${run#*:}"; binary="$OLD"; [[ "$profile" == new ]] && binary="$NEW"
  echo "=== $profile round $round ==="
  "$binary/list_bench" "$WORK/flat" 10000
  echo "Selective 50k, 500 matches"
  "$binary/search_bench" "$WORK/selective" 500
  echo "Broad 10k, all matches"
  "$binary/search_bench" "$WORK/broad" 10000
done | tee "$WORK/ab-results.txt"
echo "Results: $WORK/ab-results.txt"

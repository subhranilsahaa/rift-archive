#!/usr/bin/env bash
# Run on an idle machine. Both profiles exercise an identical fixture.
set -euo pipefail
ROOT="$(cd "$(dirname "$0")/.." && pwd)"
WORK="${RIFT_PROFILE_WORK:-$(mktemp -d)}"
mkdir -p "$WORK"
WORK="$(cd "$WORK" && pwd)"
BASE="${RIFT_BASE_TARGET:-$WORK/default}"
FAT="${RIFT_FAT_TARGET:-$WORK/fat}"
FIX="$WORK/fixture"
mkdir -p "$FIX"
python3 - "$FIX" <<'PY'
import pathlib, random, sys
root = pathlib.Path(sys.argv[1])
for name in ('search','flat','source'):
    (root/name).mkdir(exist_ok=True)
for d in range(100):
    sub = root/'search'/f'dir-{d:03}'
    sub.mkdir(exist_ok=True)
    for f in range(500):
        name = 'madan' if d%2 == 0 and f == 0 else 'file'
        (sub/f'{name}-{f:03}.dat').write_bytes(b'x')
for i in range(5000):
    (root/'flat'/f'file-{i:05}.dat').write_bytes(b'x')
rng = random.Random(947)
for i in range(64):
    data = rng.randbytes(131072) if i%2 else (b'Rift Archive file manager\n'*6000)[:131072]
    (root/'source'/f'file-{i:02}.dat').write_bytes(data)
PY
export CARGO_PROFILE_RELEASE_DEBUG=false CARGO_PROFILE_RELEASE_OPT_LEVEL=3
CARGO_TARGET_DIR="$BASE" CARGO_PROFILE_RELEASE_LTO=false CARGO_PROFILE_RELEASE_CODEGEN_UNITS=16 cargo build --release --locked --manifest-path "$ROOT/native/Cargo.toml" --example profile_bench "$@"
CARGO_TARGET_DIR="$FAT" CARGO_PROFILE_RELEASE_LTO=fat CARGO_PROFILE_RELEASE_CODEGEN_UNITS=1 cargo build --release --locked --manifest-path "$ROOT/native/Cargo.toml" --example profile_bench "$@"
for run in default:1 fat:1 fat:2 default:2 fat:3 default:3 default:4 fat:4; do
  profile="${run%:*}"; round="${run#*:}"
  target="$BASE"; [[ "$profile" == fat ]] && target="$FAT"
  echo "$profile round $round"
  "$target/release/examples/profile_bench" "$FIX" | tee "$WORK/$profile-$round.csv"
done
wc -c "$BASE/release/examples/profile_bench" "$FAT/release/examples/profile_bench"
echo "Raw data: $WORK"

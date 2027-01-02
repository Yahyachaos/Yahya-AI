#!/usr/bin/env bash
set -euo pipefail

SRC="app/src/main/java/de/yahya/ai/CelineMeshyRigScaleV61.java"
APP="app/src/main/java/de/yahya/ai/YahyaApplication.java"
GRADLE="app/build.gradle"

test -f "$SRC" || { echo "ERROR: v61 Meshy rig-scale guard missing"; exit 1; }
VERSION_CODE="$(sed -n 's/^[[:space:]]*versionCode[[:space:]]\+\([0-9][0-9]*\).*/\1/p' "$GRADLE" | head -n1)"
[[ "$VERSION_CODE" =~ ^[0-9]+$ ]] || { echo "ERROR: versionCode missing"; exit 1; }
(( VERSION_CODE >= 61 )) || { echo "ERROR: versionCode below protected v61 baseline: $VERSION_CODE"; exit 1; }
grep -q 'CelineMeshyRigScaleV61.install(activity, decor)' "$APP" || { echo "ERROR: v61 guard not wired into application lifecycle"; exit 1; }
grep -q 'asset.getFirstEntityByName("Armature")' "$SRC" || { echo "ERROR: Armature detection missing"; exit 1; }
grep -q 'asset.getFirstEntityByName("Hips")' "$SRC" || { echo "ERROR: Hips detection missing"; exit 1; }
grep -q 'float correction = 1.0f / rigScale' "$SRC" || { echo "ERROR: inverse rig-scale correction missing"; exit 1; }
grep -q 'TARGET_HEIGHT = 1.75f' "$SRC" || { echo "ERROR: accepted human-scale target height changed"; exit 1; }
WORLD="app/src/main/java/de/yahya/ai/CelineRoomWorldContractV80.java"
PRESENCE="app/src/main/java/de/yahya/ai/CelineProductionPresenceV80.java"
grep -Fq 'ROOM_FLOOR_Y = CelineRoomWorldContractV80.RUNTIME_OFFSET_Y;' "$SRC" || { echo "ERROR: rig floor must use the authoritative S25 world"; exit 1; }
grep -Fq 'RUNTIME_OFFSET_Y = 0.0f;' "$WORLD" || { echo "ERROR: S25 world floor is not zero"; exit 1; }
grep -Fq 'requireClose(finite(navMin, 1, "nav min y"), 0f, "S25 nav floor");' "$WORLD" || { echo "ERROR: verified S25 floor contract missing"; exit 1; }
grep -Fq 'CelineRoomWorldContractV80.load(activity);' "$SRC" || { echo "ERROR: rig floor contract not validated"; exit 1; }
grep -Fq 'float correction = CelineRoomWorldContractV80.RUNTIME_OFFSET_Y - rootBase[13];' "$PRESENCE" || { echo "ERROR: presence floor differs from S25 world"; exit 1; }
grep -Fq 'S25_NAVIGATION_CALIBRATED = false;' "$PRESENCE" || { echo "ERROR: unverified S25 navigation enabled"; exit 1; }
grep -Fq 'correction > 0.0f' "$PRESENCE" || { echo "ERROR: positive floor correction guard missing"; exit 1; }
grep -q 'FLOOR_CLEARANCE_M = 0.002f' "$SRC" || { echo "ERROR: accepted floor clearance changed"; exit 1; }
grep -q 'MIN_PRODUCTION_BYTES = 1_000_000L' "$SRC" || { echo "ERROR: production-only guard missing"; exit 1; }

python3 - <<'PY'
raw_extent = 0.017
rig_scale = 0.01
target = 1.75
old_scale = 3.15 / raw_extent
corrected_extent = raw_extent / rig_scale
new_scale = target / corrected_extent
assert 1.6 < corrected_extent < 1.8, corrected_extent
assert 0.95 < new_scale < 1.1, new_scale
assert old_scale / new_scale > 150.0, (old_scale, new_scale)
# Regression for V80-499 on exact S25: old sole was -1.548 m, new sole is +0.002 m.
# Retain the one-sided correction bound; these are scalar checks, not Filament evidence.
import math
floor, clearance, max_correction = 0.0, 0.002, 0.65
def accepted(sole):
    correction = floor - sole
    return math.isfinite(correction) and correction <= 0.0 and abs(correction) <= max_correction
assert not accepted(-1.55 + clearance)
assert accepted(floor + clearance)
assert accepted(floor)
assert not accepted(-0.001)
assert not accepted(0.651)
assert not accepted(float("nan"))
assert not accepted(float("inf"))
assert not accepted(-float("inf"))
print(f"v61 Meshy math OK: old={old_scale:.2f} correctedExtent={corrected_extent:.2f} new={new_scale:.3f}; S25 floor regression OK")
PY

echo "v61 Meshy rig-scale guard OK for versionCode $VERSION_CODE"

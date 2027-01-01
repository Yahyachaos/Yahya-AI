#!/usr/bin/env bash
set -euo pipefail

PACKAGE="de.yahya.ai"
MARKER="celine-ci-camera-zoom-v70"
V85_PROOF="${CELINE_EXPECT_MEASURED_V85:-false}"
if [[ "$V85_PROOF" == true ]]; then
  source ci/celine-camera-frame-v85-proof.sh
  v85_zoom_request() { v85_camera_request "$@" && [[ "$V85_FRAME_STATE" == *"measured=true"* ]]; }
fi

fail() {
  echo "ZOOM ERROR: $*" >&2
  adb logcat -d | grep -E 'de\.yahya\.ai|V80-21|V70-14|V70-15|V60-12|REN-|FATAL EXCEPTION|SIGABRT' | tail -260 || true
  exit 1
}

wait_text() {
  local text="$1" remote="$2" local_file="$3"
  for _ in $(seq 1 24); do
    adb shell uiautomator dump "$remote" >/dev/null 2>&1 || true
    adb pull "$remote" "$local_file" >/dev/null 2>&1 || true
    grep -Fq "$text" "$local_file" 2>/dev/null && return 0
    sleep 0.5
  done
  fail "timed out waiting for UI text: $text"
}

center_for() {
  local file="$1" needle="$2"
  python3 - "$file" "$needle" <<'PY'
import re, sys, xml.etree.ElementTree as ET
root=ET.parse(sys.argv[1]).getroot(); needle=sys.argv[2]
for node in root.iter('node'):
    if needle not in node.attrib.get('text',''): continue
    match=re.fullmatch(r'\[(\d+),(\d+)\]\[(\d+),(\d+)\]', node.attrib.get('bounds',''))
    if not match: continue
    x1,y1,x2,y2=map(int,match.groups()); print((x1+x2)//2,(y1+y2)//2); raise SystemExit
raise SystemExit(2)
PY
}

set_zoom() {
  local requested="$1"
  local expected="${2:-$1}"
  if [[ "$V85_PROOF" == true ]]; then
    v85_zoom_request CALL "$requested" "$expected" || fail "actual software camera request failed: $requested -> $expected"
    sleep 2
    return 0
  fi
  adb shell "run-as $PACKAGE sh -c 'printf %s $requested > files/$MARKER.tmp && mv files/$MARKER.tmp files/$MARKER'" \
    || fail "could not write private zoom marker $requested"
  for _ in $(seq 1 30); do
    if adb logcat -d | grep -F 'V70-141' | grep -F "requested=$requested" | grep -Fq "zoom=$expected"; then
      sleep 2
      return 0
    fi
    sleep 1
  done
  fail "runtime did not consume zoom marker requested=$requested expected=$expected"
}

capture_fresh_call_viewport() {
  local remote="$1" name="$2" prefix rc=0 pull_rc=0 cleanup_rc=0
  mkdir -p real-candidate-zoom-diagnostics || fail "CALL viewport diagnostics directory unavailable"
  prefix="real-candidate-zoom-diagnostics/${name%.png}"
  # Android uiautomator can exit zero with a null root and no file. Keep its actual
  # output and remote file status; never pull or accept missing/stale hierarchy data.
  timeout 15s adb shell "uiautomator dump '$remote'; dump_rc=\$?; test -s '$remote'; file_rc=\$?; printf 'DUMP_RC=%s FILE_RC=%s\\n' \"\$dump_rc\" \"\$file_rc\"; test \"\$dump_rc\" -eq 0 && test \"\$file_rc\" -eq 0" > "${prefix}.dump.stdout" 2> "${prefix}.dump.stderr" || rc=$?
  printf 'SHELL_RC=%s\n' "$rc" > "${prefix}.status"
  if (( rc == 0 )) && grep -Fxq "DUMP_RC=0 FILE_RC=0" "${prefix}.dump.stdout" && ! grep -Fiq "null root" "${prefix}.dump.stdout" "${prefix}.dump.stderr"; then
    timeout 12s adb pull "$remote" "$name.xml" > "${prefix}.pull.stdout" 2> "${prefix}.pull.stderr" || pull_rc=$?
  else
    pull_rc=125
    echo PULL_SKIPPED=invalid_dump >> "${prefix}.status"
  fi
  printf 'PULL_RC=%s\n' "$pull_rc" >> "${prefix}.status"
  if (( rc != 0 || pull_rc != 0 )) || [[ ! -s "$name.xml" ]]; then
    # Failure-window snapshots only. No retry, synthetic XML, input, or camera change.
    local service diag_rc
    for service in window activity accessibility; do
      diag_rc=0
      timeout --kill-after=1s 5s adb shell dumpsys "$service" > "${prefix}.${service}.stdout" 2> "${prefix}.${service}.stderr" || diag_rc=$?
      printf '%s_RC=%s\n' "$service" "$diag_rc" >> "${prefix}.status"
    done
    diag_rc=0
    timeout --kill-after=1s 5s adb shell pidof "$PACKAGE" > "${prefix}.pid.stdout" 2> "${prefix}.pid.stderr" || diag_rc=$?
    printf 'PID_RC=%s\n' "$diag_rc" >> "${prefix}.status"
    timeout 12s adb shell rm -f "$remote" > "${prefix}.cleanup.stdout" 2> "${prefix}.cleanup.stderr" || cleanup_rc=$?
    printf 'CLEANUP_RC=%s\n' "$cleanup_rc" >> "${prefix}.status"
    rm -f "$name.xml"
    cat "${prefix}.status" "${prefix}.dump.stdout" "${prefix}.dump.stderr" >&2
    fail "fresh CALL viewport unavailable; hierarchy diagnostics archived"
  fi
  timeout 12s adb shell rm -f "$remote" > "${prefix}.cleanup.stdout" 2> "${prefix}.cleanup.stderr" || cleanup_rc=$?
  printf 'CLEANUP_RC=%s\n' "$cleanup_rc" >> "${prefix}.status"
  (( cleanup_rc == 0 )) || fail "CALL viewport cleanup failed"
}

capture_zoom() {
  local value="$1"
  local name="$2"
  set_zoom "$value"
  local before="${V85_FRAME_STATE:-}" before_line="" remote="" stage_capture=false
  if [[ "$V85_PROOF" == true && "$name" =~ ^real-candidate-zoom-call-(normal|head|face)\.png$ ]]; then
    stage_capture=true
    before_line="$(tail -n1 real-candidate-camera-v85-frames.txt)" || fail "missing pre-capture camera state"
    remote="/sdcard/celine-zoom-$(python3 -c 'import uuid; print(uuid.uuid4().hex)').xml"
    rm -f "$name.xml" "$name.stage"
    capture_fresh_call_viewport "$remote" "$name"
  fi
  rm -f "$name"
  adb exec-out screencap -p > "$name"
  python3 ci/check-real-celine-render.py "$name" "CALL_ZOOM_$value"
  python3 ci/check-celine-person-presence.py "$name" "CALL_ZOOM_$value"
  if [[ "$V85_PROOF" == true ]]; then
    v85_zoom_request CALL observe "$value" || fail "post-image software camera observation failed"
    [[ "$V85_FRAME_STATE" == "$before" ]] || fail "camera epoch/pose changed across image"
    if [[ "$stage_capture" == true ]]; then
      local after_line image_sha xml_sha
      after_line="$(tail -n1 real-candidate-camera-v85-frames.txt)" || fail "missing post-capture camera state"
      image_sha="$(sha256sum "$name" | cut -d " " -f1)" || fail "image SHA failed"
      xml_sha="$(sha256sum "$name.xml" | cut -d " " -f1)" || fail "UI SHA failed"
      printf '%s\n' "$image_sha" "$xml_sha" "$before_line" "$after_line" > "$name.stage"
    fi
  fi
}

PID_HOME="$(adb shell pidof "$PACKAGE" 2>/dev/null | tr -d '\r ' || true)"
[[ -n "$PID_HOME" ]] || fail "Yahya AI is not alive before camera proof"

# The preceding candidate lifecycle proof returns to HOME. Re-enter the real CALL surface and drive
# only the private debug marker that feeds the same cameraZoom field as production pinch.
wait_text "Mit Celin" /sdcard/celine-v80-zoom-home.xml real-candidate-zoom-home.xml
if [[ "$V85_PROOF" == true ]]; then
  v85_zoom_request HOME observe 1.0 || fail "actual HOME default camera unavailable"
fi
read -r CALL_X CALL_Y <<< "$(center_for real-candidate-zoom-home.xml "Mit Celin")"
[[ -n "${CALL_X:-}" && -n "${CALL_Y:-}" ]] || fail "CALL entry coordinates missing"
adb shell input tap "$CALL_X" "$CALL_Y"
wait_text "Live mit Celin" /sdcard/celine-v80-zoom-call.xml real-candidate-zoom-call.xml
sleep 4
if [[ "$V85_PROOF" == true ]]; then
  v85_zoom_request CALL observe 0.7 || fail "actual software default CALL framing unavailable"
else
  grep -Fq 'V80-210' <(adb logcat -d) || fail "v80 default CALL framing did not activate"
fi

# Block 3 diagnostic only: temporarily pull the real camera back to 1.0 while CALL seating remains
# active. This exposes pelvis/legs and the room enough to judge contact without changing production
# pose constants. Proof #1060 confirmed the current seated/contact result is still visually invalid.
capture_zoom "1.0" real-candidate-seated-call.png
if [[ "$V85_PROOF" == true ]]; then
  capture_zoom "1.01" real-candidate-zoom-call-101.png
  capture_zoom "1.0" real-candidate-zoom-call-100-restored.png
fi

# Real Candidate #1060 visually proved that 1.45 already puts the top of Celine's hair at the crop
# edge and 1.75 clips the eyes/forehead. Bracket the usable CALL range below that failure instead of
# guessing a production max. These are calibration checkpoints only; their real images still need
# manual visual acceptance before any runtime camera constant changes.
capture_zoom "1.2" real-candidate-zoom-call-normal.png
capture_zoom "1.35" real-candidate-zoom-call-head.png
capture_zoom "1.5" real-candidate-zoom-call-face.png
zoom_face_args=()
if [[ "$V85_PROOF" == true ]]; then zoom_face_args+=(--v85-stage-evidence); fi
python3 ci/check-camera-zoom-range.py "${zoom_face_args[@]}" \
  real-candidate-zoom-call-normal.png \
  real-candidate-zoom-call-head.png \
  real-candidate-zoom-call-face.png

# Preserve the current production bound during this proof-only calibration. Once the safe visual
# face limit is measured, the runtime bound itself can be reduced in one separate bounded change.
set_zoom "1.2"
set_zoom "9.0" "4.6"
set_zoom "1.2"
adb shell input keyevent 4
wait_text "Mit Celin" /sdcard/celine-v80-zoom-return.xml real-candidate-zoom-home-return.xml
sleep 2
if [[ "$V85_PROOF" == true ]]; then
  v85_zoom_request HOME observe 1.0 || fail "actual software HOME restore unavailable"
  return_camera="$V85_FRAME_STATE"
fi
adb exec-out screencap -p > real-candidate-zoom-home-return.png
python3 ci/check-real-celine-render.py real-candidate-zoom-home-return.png ZOOM_HOME_RETURN
python3 ci/check-celine-person-presence.py real-candidate-zoom-home-return.png ZOOM_HOME_RETURN
if [[ "$V85_PROOF" == true ]]; then
  v85_zoom_request HOME observe 1.0 || fail "post-return camera unavailable"
  [[ "$V85_FRAME_STATE" == "$return_camera" ]] || fail "HOME return camera changed across image"
fi

PID_RETURN="$(adb shell pidof "$PACKAGE" 2>/dev/null | tr -d '\r ' || true)"
[[ "$PID_RETURN" = "$PID_HOME" ]] || fail "process restarted during CALL camera proof: home=$PID_HOME return=$PID_RETURN"
adb logcat -d > real-candidate-zoom-logcat.txt

if [[ "$V85_PROOF" != true ]]; then
for marker in V70-150 V80-210 V80-211; do
  grep -q "$marker" real-candidate-zoom-logcat.txt || fail "camera marker missing: $marker"
done
for checkpoint in 'requested=1.0 zoom=1.0' 'requested=1.2 zoom=1.2' 'requested=1.35 zoom=1.35' 'requested=1.5 zoom=1.5' 'requested=9.0 zoom=4.6'; do
  requested="${checkpoint%% *}"
  zoom="${checkpoint##* }"
  grep -F 'V70-141' real-candidate-zoom-logcat.txt | grep -F "$requested" | grep -Fq "$zoom" \
    || fail "zoom checkpoint missing: $checkpoint"
done
fi
if grep -Eq 'V70-148|V70-149|V85-CAMERA-ERROR|REN-399|FATAL EXCEPTION|SIGABRT' real-candidate-zoom-logcat.txt; then
  fail "runtime error detected during v80 CALL camera proof"
fi

printf 'PASS CALL camera calibration checkpoints: diagnostic 1.00 -> normal 1.20 -> head 1.35 -> face 1.50 -> HOME reset, same pid=%s; manual visual acceptance still required\n' "$PID_HOME"

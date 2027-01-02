#!/usr/bin/env bash
set -euo pipefail

APK="${1:-app/build/outputs/apk/debug/app-debug.apk}"
CANDIDATE="${2:-morph-proof/celine_morph_candidate.glb}"
PACKAGE="de.yahya.ai"
ACTIVITY="de.yahya.ai/.MainActivity"
EXPECT_MEASURED_V85="${CELINE_EXPECT_MEASURED_V85:-false}"
MEASURED_V85_SHA="f54ce849fae239e2a4c6343508f5facb18c6a14c5e6ae6a88e05a913a0e57bc2"

api29_capture_pid=
guest_trace_requested=false
guest_trace_stop_failed=false
# API29 HOME and CALL have separately archived, non-overlapping trace windows.
# HOME stops at visibility verdict; CALL is traced only if HOME succeeds. API35 retains startup.
# Host timestamps are observational only, not a guest-frame or pixel assertion.
guest_trace_note() {
  printf '%s HOST_UTC=%s\n' "$1" "$(date -u +%FT%T.%NZ)" >> "${guest_trace_base}-trace-status.txt"
}
# Diagnostic only: do not infer presentation from endFrame or relax any gate.
guest_trace_start() {
  [[ "$EXPECT_MEASURED_V85" == true && ( "${EXPECTED_EMULATOR_API:-}" == 29 || "${EXPECTED_EMULATOR_API:-}" == 35 ) ]] || return 0
  [[ "$guest_trace_requested" == false && "$guest_trace_stop_failed" == false ]] || return 1
  local window="${1:-STARTUP}"
  guest_trace_base="real-candidate-api${EXPECTED_EMULATOR_API}"
  if [[ "$EXPECTED_EMULATOR_API" == 29 && "$window" == HOME ]]; then
    mkdir -p real-candidate-api29-home-trace || return 1
    guest_trace_base="real-candidate-api29-home-trace/home"
  fi
  {
    printf 'START_HOST_UTC=%s\n' "$(date -u +%FT%T.%NZ)"
    timeout --kill-after=1s 3s adb shell cat /proc/uptime || echo GUEST_UPTIME_UNAVAILABLE
    timeout --kill-after=1s 5s adb shell atrace --list_categories || echo TRACE_CATEGORIES_UNAVAILABLE
  } > "${guest_trace_base}-trace-status.txt" 2>&1
  local -a trace_categories=(gfx view)
  local category
  if [[ "${EXPECTED_EMULATOR_API:-}" == 29 ]]; then
    printf 'TRACE_WINDOW=%s\n' "$window" >> "${guest_trace_base}-trace-status.txt"
    for category in input wm; do
      if grep -Eq "^[[:space:]]*${category}[[:space:]]+-" "${guest_trace_base}-trace-status.txt"; then
        trace_categories+=("$category")
      else
        printf 'TRACE_CATEGORY_UNAVAILABLE=%s\n' "$category" >> "${guest_trace_base}-trace-status.txt"
      fi
    done
  fi
  printf 'TRACE_CATEGORIES=%s\n' "${trace_categories[*]}" >> "${guest_trace_base}-trace-status.txt"
  guest_trace_requested=true
  if timeout --kill-after=1s 8s adb shell atrace --async_start -b 8192 "${trace_categories[@]}" >> "${guest_trace_base}-trace-status.txt" 2>&1; then
    echo TRACE_START_RC=0 >> "${guest_trace_base}-trace-status.txt"
  else
    echo "TRACE_START_RC=$?" >> "${guest_trace_base}-trace-status.txt"
  fi
}
guest_trace_stop() {
  [[ "$guest_trace_requested" == true ]] || return 0
  guest_trace_requested=false
  local reason="$1" rc=0
  printf 'STOP_REASON=%s STOP_HOST_UTC=%s\n' "$reason" "$(date -u +%FT%T.%NZ)" >> "${guest_trace_base}-trace-status.txt"
  timeout --kill-after=2s 15s adb shell atrace --async_stop > "${guest_trace_base}-gfx.atrace" 2> "${guest_trace_base}-gfx.stderr" || rc=$?
  printf 'TRACE_STOP_RC=%s\n' "$rc" >> "${guest_trace_base}-trace-status.txt"
  if (( rc != 0 )); then guest_trace_stop_failed=true; fi
  if [[ "${EXPECTED_EMULATOR_API:-}" == 29 ]]; then guest_trace_note TRACE_ASYNC_STOP_RETURN || true; fi
  {
    timeout --kill-after=1s 3s adb shell cat /proc/uptime || echo GUEST_UPTIME_UNAVAILABLE
    timeout --kill-after=1s 5s adb shell dumpsys SurfaceFlinger --list || echo LAYER_LIST_UNAVAILABLE
  } >> "${guest_trace_base}-trace-status.txt" 2>&1
  timeout --kill-after=1s 8s adb shell dumpsys SurfaceFlinger > "${guest_trace_base}-surfaceflinger.txt" 2> "${guest_trace_base}-surfaceflinger.stderr" || true
  if [[ "${EXPECTED_EMULATOR_API:-}" == 29 ]]; then guest_trace_note TRACE_POST_STOP_DIAGNOSTICS_END || true; fi
}
# Bounded supplemental diagnostics, never a substitute for PixelCopy or a
# lifecycle PASS. Keep host and guest observations separately labelled.
memory_snapshot() {
  local phase="$1" adb_bin
  adb_bin="$(command -v adb)" || return 0
  {
    printf '\nMEMORY_PHASE=%s UTC=%s\n' "$phase" "$(date -u +%FT%TZ)"
    echo HOST_PROC_MEMINFO
    cat /proc/meminfo || echo HOST_MEMINFO_UNAVAILABLE
    echo HOST_CGROUP_EVENTS
    cat /sys/fs/cgroup/memory.events || echo HOST_CGROUP_EVENTS_UNAVAILABLE
    echo HOST_SELF_CGROUP
    cat /proc/self/cgroup || true
    echo HOST_CGROUP_V1_MEMORY
    for f in /sys/fs/cgroup/memory/memory.oom_control /sys/fs/cgroup/memory/memory.failcnt /sys/fs/cgroup/memory/memory.limit_in_bytes; do
      if [[ -r "$f" ]]; then printf '%s\n' "$f"; cat "$f" || true; fi
    done
    echo HOST_KERNEL_OOM_DIAGNOSTIC
    if kernel_log="$(timeout --kill-after=1s 4s sudo -n dmesg 2>/dev/null)"; then
      printf '%s\n' "$kernel_log" | grep -Ei 'out of memory|oom-kill|killed process|oom_reaper' | tail -40 || true
    else
      echo HOST_KERNEL_LOG_UNAVAILABLE
    fi
    echo HOST_EMULATOR_RSS_KIB
    ps -eo pid,rss,vsz,comm | grep -E '(^ *PID|qemu|emulator)' || true
    echo GUEST_PROC_MEMINFO
    if timeout --kill-after=1s 5s "$adb_bin" shell cat /proc/meminfo; then
      echo GUEST_MEMINFO_RC=0
    else
      echo "GUEST_MEMINFO_RC=$?"
    fi
    if [[ "$phase" == final ]]; then
      echo GUEST_APP_MEMINFO
      timeout --kill-after=1s 5s "$adb_bin" shell dumpsys meminfo "$PACKAGE" || echo "GUEST_APP_MEMINFO_RC=$?"
      echo GUEST_SURFACE_LIST
      timeout --kill-after=1s 5s "$adb_bin" shell dumpsys SurfaceFlinger --list || echo "GUEST_SURFACE_LIST_RC=$?"
    fi
  } >> real-candidate-memory-v85.txt 2>&1
}
collect() {
  local rc="$1"
  guest_trace_stop "lifecycle-exit-$rc" || true
  # Snapshot the observed emulator process before any ADB collection or
  # runner cleanup; the supervisor records actual child exit independently.
  if [[ "$EXPECT_MEASURED_V85" == true && "${EXPECTED_EMULATOR_API:-}" == 29 ]]; then
    bash ci/celine-api29-emulator-observer.sh snapshot "lifecycle-exit-$rc" || true
  fi
  if [[ -n "$api29_capture_pid" ]]; then
    kill "$api29_capture_pid" 2>/dev/null || true
    wait "$api29_capture_pid" 2>/dev/null || true
  fi
  adb logcat -d > real-candidate-logcat.txt 2>/dev/null || true
  adb shell "run-as $PACKAGE cat shared_prefs/yahya_ai.xml" > real-candidate-prefs.xml 2>/dev/null || true
  # A failed transition/readiness check is not a target-stage screenshot.
  # Preserve only separately labelled partial diagnostic evidence.
  if (( rc != 0 )); then
    if adb exec-out screencap -p > real-candidate-failure.png.tmp && [[ -s real-candidate-failure.png.tmp ]]; then
      mv real-candidate-failure.png.tmp real-candidate-failure.png
    else
      rm -f real-candidate-failure.png.tmp
    fi
  fi
  if [[ "$EXPECT_MEASURED_V85" == true ]]; then memory_snapshot final || true; fi
}
trap 'rc=$?; collect "$rc" || true; exit "$rc"' EXIT
: > real-candidate-image-check-rcs.txt

fail() {
  echo "ERROR: $*"
  if [[ "$EXPECT_MEASURED_V85" == true && "${EXPECTED_EMULATOR_API:-}" == 29 ]]; then
    bash ci/celine-api29-emulator-observer.sh snapshot failure-before-adb-dump || true
  fi
  adb logcat -d | grep -E 'de\.yahya\.ai|Filament|gltfio|FATAL EXCEPTION|SIGABRT|V80-|V79-|V76-|V75-|V74-|V70-|V62-|V61-|V60-|V39-|CTL-|REN-|VIS-' | tail -300 || true
  exit 1
}

wait_for_log() {
  local needle="$1"
  local label="$2"
  for _ in $(seq 1 35); do
    local snapshot
    if snapshot="$(adb logcat -d)"; then
      if [[ "$needle" == CTL-350 && "$guest_trace_requested" == true ]] && grep -Fq "VIS-499" <<<"$snapshot"; then
        guest_trace_stop visibility-terminal-failure || true
      fi
      if grep -Fq "$needle" <<<"$snapshot"; then
        echo "Ready: $label"
        return 0
      fi
    elif [[ "$EXPECT_MEASURED_V85" == true && "${EXPECTED_EMULATOR_API:-}" == 29 ]]; then
      echo "API29_POST_INSTALL ADB logcat failed while waiting for $needle"
      [[ "$(adb get-state)" == device ]] || fail "API29 device lost while waiting for $needle"
    fi
    sleep 1
  done
  fail "timed out waiting for $label ($needle)"
}

# v85 deliberately does not execute the historical V39/V75 overrides for the measured GLB.
# Require its actual load identity, source material path and measured standing owner instead.
# Marker evidence is structural only; genuine pixels and manual visual review remain mandatory.
require_v85_material_pose() {
  local log="$1"
  grep -F 'V85-100' "$log" | grep -F "sha256=$MEASURED_V85_SHA measuredRig=true" >/dev/null ||
    fail "v85 measured GLB identity missing"
  grep -F 'V85-101' "$log" | grep -F 'litSource=true authoredFactors=true authoredSamplers=true' >/dev/null ||
    fail "v85 authored material path missing"
  grep -F 'V85-110' "$log" | grep -F "sourceSha256=$MEASURED_V85_SHA" |
    grep -F 'bindPoseMeasured=true nativeVisual=UNVERIFIED' >/dev/null ||
    fail "v85 measured standing binding missing"
  grep -F 'V80-400' "$log" | grep -F 'bones=20/20' >/dev/null ||
    fail "v85 full production bones missing"
  grep -F 'V80-410' "$log" | grep -F 'measuredStanding=true' >/dev/null ||
    fail "v85 measured HOME root missing"
  if grep -Eq 'V39-150|V75-160|V43-150|REN-305' "$log"; then
    fail "v85 packaged measured source was overridden or private"
  fi
}

api29_call_failure_diagnostics() {
  local prefix="$1" rc=0 name
  # Freeze the actual CALL interval at the first failed dump, not at HOME startup.
  guest_trace_stop first-call-hierarchy-failure || true
  for name in window input accessibility; do
    rc=0
    timeout --kill-after=1s 3s adb shell dumpsys "$name" > "${prefix}.${name}.stdout" 2> "${prefix}.${name}.stderr" || rc=$?
    printf '%s_RC=%s HOST_UTC=%s\n' "$name" "$rc" "$(date -u +%FT%T.%NZ)" >> "${prefix}.status"
  done
}

api29_call_dump_attempt() {
  local remote="$1" local_file="$2" prefix="$3" shell_rc=0 pull_rc=NOT_RUN
  rm -f "$local_file" "${local_file}.tmp" || return 1
  printf 'BEGIN_HOST_UTC=%s\n' "$(date -u +%FT%T.%NZ)" > "${prefix}.status"
  adb shell "rm -f '$remote' || exit \$?; uiautomator dump '$remote'; dump_rc=\$?; test -s '$remote'; file_rc=\$?; printf 'DUMP_RC=%s FILE_RC=%s\n' \"\$dump_rc\" \"\$file_rc\"; test \"\$dump_rc\" -eq 0 && test \"\$file_rc\" -eq 0" > "${prefix}.dump.stdout" 2> "${prefix}.dump.stderr" || shell_rc=$?
  if (( shell_rc == 0 )) && grep -Fxq 'DUMP_RC=0 FILE_RC=0' "${prefix}.dump.stdout"; then
    pull_rc=0
    adb pull "$remote" "${local_file}.tmp" > "${prefix}.pull.stdout" 2> "${prefix}.pull.stderr" || pull_rc=$?
  fi
  printf 'ADB_SHELL_RC=%s PULL_RC=%s END_HOST_UTC=%s\n' "$shell_rc" "$pull_rc" "$(date -u +%FT%T.%NZ)" >> "${prefix}.status"
  if [[ "$pull_rc" == 0 && -s "${local_file}.tmp" ]]; then
    mv "${local_file}.tmp" "$local_file" || return 1
    return 0
  fi
  rm -f "${local_file}.tmp"
  return 1
}

dump_ui_with_retry() {
  local remote="$1"
  local local_file="$2"
  local label="$3"
  local attempt
  if [[ "$EXPECT_MEASURED_V85" == true && "${EXPECTED_EMULATOR_API:-}" == 29 && "$label" == CALL ]]; then
    local prefix
    mkdir -p real-candidate-api29-call-diagnostics || fail "CALL diagnostics directory unavailable"
    for attempt in $(seq 1 8); do
      prefix="real-candidate-api29-call-diagnostics/attempt-$attempt"
      if [[ "$guest_trace_requested" == true ]]; then guest_trace_note "CALL_DUMP_${attempt}_BEGIN" || true; fi
      if api29_call_dump_attempt "$remote" "$local_file" "$prefix"; then
        if [[ "$guest_trace_requested" == true ]]; then
          guest_trace_note "CALL_DUMP_${attempt}_SUCCESS" || true
          guest_trace_stop call-hierarchy-success || true
        fi
        echo "Ready: $label UI hierarchy (attempt $attempt)"
        return 0
      fi
      if [[ "$guest_trace_requested" == true ]]; then guest_trace_note "CALL_DUMP_${attempt}_FAILURE" || true; fi
      echo "Retry: $label UI hierarchy unavailable (attempt $attempt/8)"
      if (( attempt == 1 )); then api29_call_failure_diagnostics "$prefix" || true; fi
      sleep 2
    done
    fail "$label UI hierarchy unavailable after retries"
  fi
  for attempt in $(seq 1 8); do
    if adb shell "rm -f '$remote'; uiautomator dump '$remote' >/dev/null 2>&1; test -s '$remote'" >/dev/null 2>&1 \
      && adb pull "$remote" "$local_file" >/dev/null 2>&1 \
      && [[ -s "$local_file" ]]; then
      echo "Ready: $label UI hierarchy (attempt $attempt)"
      return 0
    fi
    echo "Retry: $label UI hierarchy unavailable (attempt $attempt/8)"
    sleep 2
  done
  fail "$label UI hierarchy unavailable after retries"
}

[[ -s "$APK" ]] || fail "missing APK: $APK"
[[ -s "$CANDIDATE" ]] || fail "missing candidate: $CANDIDATE"

CANDIDATE_BYTES="$(wc -c < "$CANDIDATE" | tr -d ' ')"
if [[ "$CANDIDATE_BYTES" -lt 1000000 ]]; then
  fail "candidate unexpectedly small: $CANDIDATE_BYTES"
fi
CANDIDATE_SHA="$(sha256sum "$CANDIDATE" | awk '{print $1}')"
APK_CANDIDATE_SHA="$(unzip -p "$APK" assets/models/celine.glb | sha256sum | awk '{print $1}')"
[[ "$APK_CANDIDATE_SHA" = "$CANDIDATE_SHA" ]] ||
  fail "APK candidate mismatch expected=$CANDIDATE_SHA packaged=$APK_CANDIDATE_SHA"
echo "Packaged production candidate: bytes=$CANDIDATE_BYTES sha256=$CANDIDATE_SHA"
if [[ "$EXPECT_MEASURED_V85" == true ]]; then
  [[ "$CANDIDATE_SHA" = "$MEASURED_V85_SHA" ]] || fail "v85 exact candidate mismatch"
fi

# API29 has twice lost its emulator during streamed installation. Isolate
# transport and PackageManager rather than blindly extending the outer timeout.
# Keep the ordinary path for other targets. No retry or streaming fallback.
if [[ "$EXPECT_MEASURED_V85" == true && "${EXPECTED_EMULATOR_API:-}" == 29 ]]; then
  api29_install_phase() {
    local label="$1" rc
    shift
    echo "API29_INSTALL_BEGIN $label"
    if "$@"; then
      echo "API29_INSTALL_END $label rc=0"
    else
      rc=$?
      echo "API29_INSTALL_END $label rc=$rc"
      return "$rc"
    fi
  }
  [[ "$(timeout 10s adb get-state)" == device ]] || exit 1
  [[ "$(timeout 10s adb shell getprop ro.build.version.sdk | tr -d '\r')" == 29 ]] || exit 1
  remote="/data/local/tmp/celine-native-proof-$$.apk"
  apk_bytes="$(wc -c < "$APK" | tr -d ' ')"
  apk_sha="$(sha256sum "$APK" | awk '{print $1}')"
  [[ "$apk_bytes" =~ ^[1-9][0-9]*$ && "$apk_sha" =~ ^[0-9a-f]{64}$ ]] || exit 1
  api29_install_phase push timeout 90s adb push "$APK" "$remote"
  remote_bytes="$(timeout 10s adb shell stat -c %s "$remote" | tr -d '\r')"
  remote_hash="$(timeout 30s adb shell sha256sum "$remote" | tr -d '\r')"
  [[ "$remote_bytes" == "$apk_bytes" && "$remote_hash" == "$apk_sha  $remote" ]] || {
    echo "API29_INSTALL_FAIL staged APK bytes/SHA"; exit 1;
  }
  echo "API29_INSTALL_STAGED bytes=$remote_bytes sha256=$apk_sha"
  api29_install_phase package-manager timeout 90s adb shell pm install -r "$remote" | tee real-candidate-api29-install.txt
  grep -Fxq 'Success' <(tr -d '\r' < real-candidate-api29-install.txt) || exit 1
  installed="$(timeout 10s adb shell pm path "$PACKAGE" | tr -d '\r')"
  [[ "$installed" == package:*/base.apk && "$installed" != *$'\n'* ]] || exit 1
  installed_path="${installed#package:}"
  installed_bytes="$(timeout 10s adb shell stat -c %s "$installed_path" | tr -d '\r')"
  installed_hash="$(timeout 30s adb shell sha256sum "$installed_path" | tr -d '\r')"
  [[ "$installed_bytes" == "$apk_bytes" && "$installed_hash" == "$apk_sha  $installed_path" ]] || {
    echo "API29_INSTALL_FAIL installed APK bytes/SHA"; exit 1;
  }
  echo "API29_INSTALL_VERIFIED bytes=$installed_bytes sha256=$apk_sha"
  api29_install_phase cleanup timeout 10s adb shell rm -f "$remote"
  # Installation succeeded in 52994000993; the device disappeared after the
  # activity start while waiting for CTL-350. Bound individual post-install
  # commands, keep the full pre-loss stream, never wait on a vanished device
  # until the outer timeout, and never count this diagnostic as a PASS.
  ADB_BIN="$(command -v adb)"
  adb() { timeout --kill-after=2s 20s "$ADB_BIN" "$@"; }
else
  adb install -r "$APK"
fi
adb shell pm clear "$PACKAGE" >/dev/null || fail "could not clear private model state"
adb shell am force-stop "$PACKAGE" || true
adb logcat -c || fail "could not clear logcat before fresh proof"
PRIVATE_MODEL="$(adb shell "run-as $PACKAGE sh -c 'test -e files/models/celine.glb && echo yes || echo no'" | tr -d '\r ' || true)"
[[ "$PRIVATE_MODEL" = "no" ]] || fail "private candidate unexpectedly present before APK-source proof"

adb shell pm grant "$PACKAGE" android.permission.RECORD_AUDIO || true
if [[ "$EXPECT_MEASURED_V85" == true ]]; then memory_snapshot before-activity || true; fi
if [[ "$EXPECT_MEASURED_V85" == true && "${EXPECTED_EMULATOR_API:-}" == 29 ]]; then
  "$ADB_BIN" logcat -v threadtime '*:V' > real-candidate-api29-post-install-logcat.txt 2> real-candidate-api29-post-install-logcat.stderr &
  api29_capture_pid=$!
  echo "API29_POST_INSTALL_BEGIN activity-start"
fi
if [[ "${EXPECTED_EMULATOR_API:-}" == 29 ]]; then
  guest_trace_start HOME || true
else
  guest_trace_start STARTUP || true
fi
adb shell am start -W -n "$ACTIVITY"
if [[ -n "$api29_capture_pid" ]]; then echo "API29_POST_INSTALL_END activity-start rc=0"; fi
wait_for_log 'V61-110' 'packaged production rig-scale correction'
if [[ "$EXPECT_MEASURED_V85" == true ]]; then
  wait_for_log 'V85-101' 'v85 authored lit material path'
  wait_for_log 'V85-110' 'v85 measured standing owner'
  memory_snapshot measured-owner || true
else
  wait_for_log 'V39-150' 'packaged production texture binding'
  wait_for_log 'V75-160' 'v75 semantic material ownership after V39'
fi
wait_for_log 'CTL-350' 'confirmed 3D activation after visible-frame probe'
guest_trace_stop visible-activation || true
wait_for_log 'V80-400' 'central production root/body/head owner binding'
wait_for_log 'V80-410' 'central layered HOME presence'

# CTL-350 hides the legacy 2D fallback on the UI thread. Its log line is emitted in that same
# callback, so an immediate SurfaceFlinger screencap can still contain the previous composed frame
# for one traversal. Capture only after the settled post-activation HOME composition; otherwise the
# initial HOME metric compares a stale 2D portrait against the real 3D HOME_RETURN frame.
sleep 2

PID="$(adb shell pidof "$PACKAGE" 2>/dev/null | tr -d '\r' || true)"
[[ -n "$PID" ]] || fail "process died before HOME proof"

adb exec-out screencap -p > real-candidate-home.png || fail "HOME screenshot failed"
dump_ui_with_retry /sdcard/celine-real-home.xml real-candidate-home.xml HOME

grep -q 'Celin 3D Ansicht' real-candidate-home.xml || fail "HOME 3D stage missing"
grep -q 'Mit Celin' real-candidate-home.xml || fail "HOME call entry missing"
HOME_RENDER_RC=0
python3 ci/check-real-celine-render.py real-candidate-home.png HOME || HOME_RENDER_RC=$?
HOME_PRESENCE_RC=0
python3 ci/check-celine-person-presence.py real-candidate-home.png HOME || HOME_PRESENCE_RC=$?
printf '%s\n' "HOME_RENDER_RC=$HOME_RENDER_RC" "HOME_PRESENCE_RC=$HOME_PRESENCE_RC" >> real-candidate-image-check-rcs.txt

# v76 must use the packaged production asset, never an injected private file.
adb logcat -d > real-candidate-logcat-home.txt
if ! grep -q 'REN-306' real-candidate-logcat-home.txt; then
  fail "packaged APK production model source was not selected (REN-306 missing)"
fi
if grep -q 'REN-305' real-candidate-logcat-home.txt; then
  fail "private model unexpectedly overrode the packaged v76 production candidate"
fi
if ! grep -q 'V76-210' real-candidate-logcat-home.txt; then
  fail "real candidate loaded but exact fifteen-target morph runtime did not activate (V76-210 missing)"
fi
if ! grep -q 'V61-110' real-candidate-logcat-home.txt; then
  fail "packaged production rig-scale correction did not activate (V61-110 missing)"
fi
if [[ "$EXPECT_MEASURED_V85" == true ]]; then
  require_v85_material_pose real-candidate-logcat-home.txt
else
  if ! grep -q 'V39-150' real-candidate-logcat-home.txt; then
    fail "packaged production texture was not explicitly bound (V39-150 missing)"
  fi
  if ! grep -q 'V75-160' real-candidate-logcat-home.txt; then
    fail "v75 semantic material owner did not restore top/jeans/shoes/hair after V39"
  fi
fi
if ! grep -q 'CTL-350' real-candidate-logcat-home.txt; then
  fail "3D controller did not confirm the visible candidate (CTL-350 missing)"
fi
if grep -Eq 'V80-499|V75-199|V39-158|V39-159|V61-102|V61-199|V76-298|V76-299|V62-298|V62-299|REN-399|FATAL EXCEPTION|SIGABRT' real-candidate-logcat-home.txt; then
  fail "runtime/source error detected during real-candidate HOME proof"
fi

read -r TAP_X TAP_Y <<< "$(python3 - <<'PY'
import re, xml.etree.ElementTree as ET
root=ET.parse('real-candidate-home.xml').getroot()
for n in root.iter('node'):
    if 'Mit Celin' not in n.attrib.get('text',''): continue
    m=re.fullmatch(r'\[(\d+),(\d+)\]\[(\d+),(\d+)\]',n.attrib.get('bounds',''))
    if not m: continue
    x1,y1,x2,y2=map(int,m.groups()); print((x1+x2)//2,(y1+y2)//2); raise SystemExit
raise SystemExit('call button bounds missing')
PY
)"
[[ -n "${TAP_X:-}" && -n "${TAP_Y:-}" ]] || fail "CALL tap coordinates missing"
# The SurfaceView transition guard deliberately keeps the last direct HOME frame
# above the reparenting stage until CALL has produced a new stable SurfaceView frame.
# Record the current release count so the visual CALL proof cannot accidentally
# capture that stale HOME bridge frame.
stage_ready_count() {
  local target="$1"
  if [[ "$EXPECT_MEASURED_V85" == true ]]; then
    [[ "$PID" =~ ^[1-9][0-9]*$ ]] || return 1
    adb logcat -d -v threadtime | awk -v pid="$PID" -v target="$target" '
      $3 == pid && /V80-512/ && index($0, " target=" target " ") &&
      /transitionGeneration=[0-9]+ surfaceGeneration=[0-9]+ renderGeneration=[0-9]+ composedDisplayVerified=false/ { n++ }
      END { print n+0 }'
  else
    adb logcat -d | awk '/V80-512/ { n++ } END { print n+0 }'
  fi
}
# Both stages and their generations, V45's real visibility verdict and PID
# must remain unchanged across screenshot/XML and immediately before BACK.
current_stage_token() {
  local target="$1" live_pid
  live_pid="$(adb shell pidof "$PACKAGE" | tr -d '\r')" || return 1
  [[ "$live_pid" = "$PID" && "$PID" =~ ^[1-9][0-9]*$ ]] || return 1
  adb logcat -d -v threadtime | python3 ci/celine_call_stage_proof.py token "$PID" "$target"
}
CALL_READY_BEFORE="$(stage_ready_count CALL)" || fail "CALL readiness baseline unavailable"
if [[ "$EXPECT_MEASURED_V85" == true && "${EXPECTED_EMULATOR_API:-}" == 29 ]]; then
  if guest_trace_start CALL; then guest_trace_note CALL_TAP_BEGIN || true; fi
fi
adb shell input tap "$TAP_X" "$TAP_Y"
if [[ "$guest_trace_requested" == true && "${EXPECTED_EMULATOR_API:-}" == 29 ]]; then
  guest_trace_note CALL_TAP_END_RC=0 || true
fi
sleep 7
wait_for_log 'target=CALL eased=true snap=false' 'eased central HOME-to-CALL handoff'
wait_for_log 'V80-420' 'central layered CALL presence'
CALL_READY_NOW="$(stage_ready_count CALL)" || fail "CALL readiness capture unavailable"
CALL_TOKEN=
for _ in $(seq 1 25); do
  if [[ "$CALL_READY_NOW" -gt "$CALL_READY_BEFORE" ]]; then
    if [[ "$EXPECT_MEASURED_V85" != true ]] || CALL_TOKEN="$(current_stage_token CALL)"; then
      echo "Ready: direct CALL surface and current visibility verdict after HOME"
      break
    fi
  fi
  sleep 1
  CALL_READY_NOW="$(stage_ready_count CALL)" || fail "CALL readiness capture unavailable"
done
[[ "$CALL_READY_NOW" -gt "$CALL_READY_BEFORE" ]] ||
  fail "CALL SurfaceView did not publish a new direct V80-512 frame after HOME"
if [[ "$EXPECT_MEASURED_V85" == true ]]; then
  [[ -n "$CALL_TOKEN" && "$(current_stage_token CALL)" = "$CALL_TOKEN" ]] ||
    fail "CALL stage/visibility generation not current before screenshot"
fi

PID_CALL="$(adb shell pidof "$PACKAGE" 2>/dev/null | tr -d '\r' || true)"
[[ -n "$PID_CALL" ]] || fail "process died opening CALL"
# Capture the direct CALL frame before querying accessibility. A transient
# UiTestAutomationBridge null-root must never discard an otherwise valid CALL frame.
if [[ "$guest_trace_requested" == true && "${EXPECTED_EMULATOR_API:-}" == 29 ]]; then guest_trace_note CALL_CAPTURE_BEGIN || true; fi
adb exec-out screencap -p > real-candidate-call.png || fail "CALL screenshot failed"
if [[ "$guest_trace_requested" == true && "${EXPECTED_EMULATOR_API:-}" == 29 ]]; then guest_trace_note CALL_CAPTURE_END_RC=0 || true; fi
dump_ui_with_retry /sdcard/celine-real-call.xml real-candidate-call.xml CALL
grep -q 'Celin 3D Ansicht' real-candidate-call.xml || fail "CALL 3D stage missing"
if [[ "$EXPECT_MEASURED_V85" == true ]]; then
  python3 ci/celine_call_stage_proof.py xml "$PACKAGE" CALL real-candidate-call.xml || fail "current CALL controls missing"
  [[ "$(stage_ready_count CALL)" = "$CALL_READY_NOW" && "$(current_stage_token CALL)" = "$CALL_TOKEN" ]] ||
    fail "CALL/HOME or visibility generation changed across PNG/XML capture"
else
  grep -q 'Live mit Celin' real-candidate-call.xml || fail "CALL overlay missing"
fi
CALL_RENDER_RC=0
python3 ci/check-real-celine-render.py real-candidate-call.png CALL || CALL_RENDER_RC=$?
CALL_PRESENCE_RC=0
python3 ci/check-celine-person-presence.py real-candidate-call.png CALL || CALL_PRESENCE_RC=$?
printf '%s\n' "CALL_RENDER_RC=$CALL_RENDER_RC" "CALL_PRESENCE_RC=$CALL_PRESENCE_RC" >> real-candidate-image-check-rcs.txt

# Lifecycle regression: close CALL and prove the same process and a visible real candidate recover.
# The SurfaceView transition guard keeps the last real CALL frame above the stage while the HOME
# surface/room is rebuilt. Do not capture that intentionally stale bridge frame as HOME evidence;
# wait for a NEW V80-512 after the return, which means the cover has been replaced by a direct,
# stable target SurfaceView frame.
RETURN_READY_BEFORE="$(stage_ready_count HOME)" || fail "RETURN readiness baseline unavailable"
if [[ "$EXPECT_MEASURED_V85" == true ]]; then
  [[ "$(current_stage_token CALL)" = "$CALL_TOKEN" ]] || fail "CALL already ended before BACK validation"
  dump_ui_with_retry /sdcard/celine-real-preback.xml real-candidate-call-preback.xml CALL_PREBACK
  python3 ci/celine_call_stage_proof.py xml "$PACKAGE" CALL real-candidate-call-preback.xml || fail "CALL no longer active before BACK"
  [[ "$(current_stage_token CALL)" = "$CALL_TOKEN" ]] || fail "CALL/HOME generation changed before BACK"
fi
adb shell input keyevent 4
sleep 5
wait_for_log 'target=HOME eased=true snap=false' 'eased central CALL-to-HOME handoff'
RETURN_READY_NOW="$(stage_ready_count HOME)" || fail "RETURN readiness capture unavailable"
for _ in $(seq 1 25); do
  if [[ "$RETURN_READY_NOW" -gt "$RETURN_READY_BEFORE" ]]; then
    echo "Ready: direct HOME surface frame after CALL"
    break
  fi
  sleep 1
  RETURN_READY_NOW="$(stage_ready_count HOME)" || fail "RETURN readiness capture unavailable"
done
[[ "$RETURN_READY_NOW" -gt "$RETURN_READY_BEFORE" ]] ||
  fail "HOME SurfaceView did not publish a new direct V80-512 frame after CALL"
PID_RETURN="$(adb shell pidof "$PACKAGE" 2>/dev/null | tr -d '\r' || true)"
[[ -n "$PID_RETURN" ]] || fail "process died returning HOME"
HOME_TOKEN=
if [[ "$EXPECT_MEASURED_V85" == true ]]; then
  HOME_TOKEN="$(current_stage_token HOME)" || fail "HOME return stage is not current"
fi
adb exec-out screencap -p > real-candidate-home-return.png || fail "HOME-return screenshot failed"
dump_ui_with_retry /sdcard/celine-real-return.xml real-candidate-home-return.xml HOME_RETURN
grep -q 'Mit Celin' real-candidate-home-return.xml || fail "HOME did not recover"
grep -q 'Celin 3D Ansicht' real-candidate-home-return.xml || fail "HOME-return 3D stage missing"
if [[ "$EXPECT_MEASURED_V85" == true ]]; then
  python3 ci/celine_call_stage_proof.py xml "$PACKAGE" HOME real-candidate-home-return.xml || fail "HOME controls not restored"
  [[ "$(stage_ready_count HOME)" = "$RETURN_READY_NOW" && "$(current_stage_token HOME)" = "$HOME_TOKEN" ]] ||
    fail "HOME/CALL generation changed across return PNG/XML capture"
fi
HOME_RETURN_RENDER_RC=0
python3 ci/check-real-celine-render.py real-candidate-home-return.png HOME_RETURN || HOME_RETURN_RENDER_RC=$?
HOME_RETURN_PRESENCE_RC=0
python3 ci/check-celine-person-presence.py real-candidate-home-return.png HOME_RETURN || HOME_RETURN_PRESENCE_RC=$?
printf '%s\n' "HOME_RETURN_RENDER_RC=$HOME_RETURN_RENDER_RC" "HOME_RETURN_PRESENCE_RC=$HOME_RETURN_PRESENCE_RC" >> real-candidate-image-check-rcs.txt
# Freeze original lifecycle logs before any later image validator can abort.
adb logcat -d > real-candidate-logcat-final.txt
RETURN_ZOOM_RC=0
python3 ci/check-home-return-zoom.py real-candidate-home.png real-candidate-home-return.png || RETURN_ZOOM_RC=$?
printf '%s\n' "RETURN_ZOOM_RC=$RETURN_ZOOM_RC" >> real-candidate-image-check-rcs.txt
if grep -Eq 'V80-499|V75-199|V39-158|V39-159|V61-102|V61-199|V76-298|V76-299|V62-298|V62-299|REN-399|FATAL EXCEPTION|SIGABRT' real-candidate-logcat-final.txt; then
  fail "runtime error detected across HOME/CALL lifecycle"
fi
if ! grep -q 'V76-210' real-candidate-logcat-final.txt; then
  fail "v76 morph runtime activation evidence missing after lifecycle"
fi
if [[ "$EXPECT_MEASURED_V85" == true ]]; then
  require_v85_material_pose real-candidate-logcat-final.txt
  grep -F 'V80-420' real-candidate-logcat-final.txt | grep -F 'standingRoot' |
    grep -F 'measuredStanding=true' >/dev/null || fail "v85 measured standing CALL root missing"
  [[ "$PID" =~ ^[1-9][0-9]*$ && "$PID" = "$PID_CALL" && "$PID" = "$PID_RETURN" ]] ||
    fail "v85 HOME/CALL/HOME_RETURN process continuity failed"
else
  if ! grep -q 'V75-160' real-candidate-logcat-final.txt; then
    fail "v75 semantic material ownership evidence missing after lifecycle"
  fi
fi
for marker in V80-400 V80-410 V80-420; do
  grep -q "$marker" real-candidate-logcat-final.txt || fail "v80 central-owner lifecycle marker missing: $marker"
done
grep -q 'target=CALL eased=true snap=false' real-candidate-logcat-final.txt || fail "eased CALL entry marker missing"
grep -q 'target=HOME eased=true snap=false' real-candidate-logcat-final.txt || fail "eased HOME return marker missing"

if (( HOME_RENDER_RC != 0 || CALL_RENDER_RC != 0 || HOME_RETURN_RENDER_RC != 0 || HOME_PRESENCE_RC != 0 || CALL_PRESENCE_RC != 0 || HOME_RETURN_PRESENCE_RC != 0 || RETURN_ZOOM_RC != 0 )); then
  cat real-candidate-image-check-rcs.txt
  fail "one or more original image validators failed after complete HOME/CALL/HOME_RETURN capture"
fi

if [[ "$EXPECT_MEASURED_V85" == true ]]; then
  printf 'PASS v85 packaged measured-source identity + standing lifecycle (manual visual pending): bytes=%s sha=%s pid_home=%s pid_call=%s pid_return=%s\n' "$CANDIDATE_BYTES" "$CANDIDATE_SHA" "$PID" "$PID_CALL" "$PID_RETURN"
else
  printf 'PASS packaged v79 blink-localized facial rig + v75 semantic material + v80 central layered HOME/CALL owner: bytes=%s sha=%s pid_home=%s pid_call=%s pid_return=%s\n' "$CANDIDATE_BYTES" "$CANDIDATE_SHA" "$PID" "$PID_CALL" "$PID_RETURN"
fi

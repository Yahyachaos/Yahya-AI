# Sourced only by the explicit measured-v85 proof. Legacy checks remain intact.
v85_camera_request() {
  local stage="$1" requested="$2" expected="$3" nonce pid now snapshot attempt
  nonce="$(python3 -c 'import uuid; print(uuid.uuid4().hex)')" || return 1
  pid="$(timeout 12s adb shell pidof "$PACKAGE" | tr -d '\r')" || return 1
  [[ "$pid" =~ ^[1-9][0-9]*$ ]] || return 1
  [[ "$stage" == HOME || "$stage" == CALL ]] || return 1
  [[ "$requested" == observe || "$requested" =~ ^[0-9]+(\.[0-9]+)?$ ]] || return 1
  timeout 12s adb shell "run-as $PACKAGE sh -c 'printf %s \"$nonce $stage $requested\" > files/celine-ci-camera-frame-v85.tmp && mv files/celine-ci-camera-frame-v85.tmp files/celine-ci-camera-frame-v85'" || return 1
  snapshot="real-candidate-camera-v85-$nonce.log"
  for attempt in $(seq 1 30); do
    now="$(timeout 12s adb shell pidof "$PACKAGE" | tr -d '\r')" || return 1
    [[ "$now" == "$pid" ]] || return 1
    timeout 12s adb logcat -d --pid="$pid" -s CelineCameraProof:I '*:S' > "$snapshot" || return 1
    if grep -Fq "nonce=$nonce " "$snapshot"; then
      V85_FRAME_STATE="$(python3 ci/check-v85-camera-frame.py "$snapshot" "$nonce" "$stage" "$requested" "$expected")" || return 1
      printf 'pid=%s nonce=%s requested=%s %s\n' "$pid" "$nonce" "$requested" "$V85_FRAME_STATE" >> real-candidate-camera-v85-frames.txt
      return 0
    fi
    sleep 1
  done
  return 1
}

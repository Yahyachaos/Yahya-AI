#!/usr/bin/env bash
set -euo pipefail
[[ "${CELINE_EXPECT_MEASURED_V85:-false}" == true && "${EXPECTED_EMULATOR_API:-}" == 29 ]] || exit 0
root="${GITHUB_WORKSPACE:?}/real-candidate-api29-host"
launcher="${ANDROID_HOME:?}/emulator/emulator"
backup="$launcher.celine-observed-real"
mkdir -p "$root"

snapshot() {
  local phase="$1" pid="" group kind rel prefix file
  {
    printf '\nPHASE=%s UTC=%s\n' "$phase" "$(date -u +%FT%TZ)"
    cat "$root/launch.json" "$root/process.json" "$root/exit.json" 2>/dev/null || true
    if [[ -r "$root/pid" ]]; then read -r pid < "$root/pid" || true; fi
    if [[ "$pid" =~ ^[1-9][0-9]*$ && -r "/proc/$pid/status" ]]; then
      ps -p "$pid" -o pid,ppid,stat,rss,vsz,comm || true
      cat "/proc/$pid/cgroup" || true
    else
      echo 'OBSERVED_CHILD_PROC_UNAVAILABLE'
    fi
    for group in "$root/child.cgroup" /proc/self/cgroup; do
      [[ -r "$group" ]] || continue
      while IFS=: read -r kind controllers rel; do
        [[ "$rel" == /* && "$rel" != *..* ]] || continue
        if [[ "$kind" == 0 && -z "$controllers" ]]; then prefix="/sys/fs/cgroup$rel"
        elif [[ ",$controllers," == *,memory,* ]]; then prefix="/sys/fs/cgroup/memory$rel"
        else continue; fi
        for file in memory.events memory.events.local memory.current memory.max memory.oom_control memory.failcnt memory.limit_in_bytes; do
          if [[ -r "$prefix/$file" ]]; then printf '%s\n' "$prefix/$file"; cat "$prefix/$file" || true; fi
        done
      done < "$group"
    done
    echo HOST_KERNEL_TAIL
    if ! timeout --kill-after=1s 4s sudo -n dmesg 2>/dev/null | tail -120; then echo HOST_KERNEL_LOG_UNAVAILABLE; fi
  } >> "$root/snapshots.txt" 2>&1
}

case "${1:-}" in
  install)
    if [[ -e "$backup" || ! -f "$launcher" || ! -x "$launcher" || ! -w "$(dirname "$launcher")" ]]; then
      echo 'Observer not installed: SDK launcher is not exclusively writable or backup already exists.' > "$root/install.txt"
      exit 0
    fi
    tmp="$(mktemp "$(dirname "$launcher")/.celine-observer.XXXXXX")"
    cat > "$tmp" <<'PY'
#!/usr/bin/env python3
# CELINE_API29_OBSERVER_V1
import json, os, pathlib, signal, subprocess, sys, time
root = pathlib.Path(os.environ['GITHUB_WORKSPACE']) / 'real-candidate-api29-host'
real = os.path.abspath(__file__) + '.celine-observed-real'

def publish(name, value):
    p = root / name
    t = p.with_suffix(p.suffix + '.tmp')
    t.write_text(json.dumps(value) + '\n', encoding='utf-8')
    t.replace(p)

with (root / 'emulator.stderr').open('ab', buffering=0) as stderr:
    child = subprocess.Popen([real, *sys.argv[1:]], stderr=stderr)
    (root / 'pid').write_text(str(child.pid) + '\n', encoding='ascii')
    publish('launch.json', {'pid': child.pid, 'started_unix': time.time()})
    def forward(signum, _frame):
        if child.poll() is None:
            child.send_signal(signum)
    signal.signal(signal.SIGTERM, forward)
    signal.signal(signal.SIGINT, forward)
    last_exe = None
    while True:
        try:
            exe = os.readlink(f'/proc/{child.pid}/exe')
            if exe != last_exe:
                last_exe = exe
                publish('process.json', {'pid': child.pid, 'last_exe': exe, 'observed_unix': time.time()})
                (root / 'child.cgroup').write_text(pathlib.Path(f'/proc/{child.pid}/cgroup').read_text(), encoding='utf-8')
        except OSError:
            pass
        try:
            rc = child.wait(timeout=0.25)
            break
        except subprocess.TimeoutExpired:
            pass
    publish('exit.json', {'pid': child.pid, 'returncode': rc, 'last_exe': last_exe, 'ended_unix': time.time(), 'signal': -rc if rc < 0 else None})
    print(f'CELINE_EMULATOR_CHILD_EXIT pid={child.pid} rc={rc} exe={last_exe}', file=sys.stderr, flush=True)
    # The artifact preserves original stderr; mirror its last bytes in the CI log.
    with (root / 'emulator.stderr').open('rb') as captured:
        captured.seek(max(0, captured.seek(0, 2) - 8192))
        sys.stderr.buffer.write(captured.read())
    sys.exit(128 - rc if rc < 0 else rc)
PY
    chmod 755 "$tmp"
    if mv -- "$launcher" "$backup"; then
      if mv -- "$tmp" "$launcher"; then echo 'Observer installed for this ephemeral API29 SDK launcher.' > "$root/install.txt"
      else mv -- "$backup" "$launcher"; rm -f -- "$tmp"; exit 1; fi
    else rm -f -- "$tmp"; exit 1; fi
    snapshot prelaunch
    ;;
  snapshot) snapshot "${2:-unknown}" ;;
  restore)
    snapshot post_runner_cleanup
    if [[ -f "$backup" && -f "$launcher" ]] && grep -Fq 'CELINE_API29_OBSERVER_V1' "$launcher"; then
      mv -- "$backup" "$launcher"
    fi
    ;;
  *) exit 2 ;;
esac

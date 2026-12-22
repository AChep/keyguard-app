#!/usr/bin/env bash
# shellcheck source-path=SCRIPTDIR
# Profiles the relay (the symbol build, keyguard-relay:perf-prof) while a scenario runs:
# starts run.sh in the background, waits `delay` seconds, records `secs` seconds of
# stacks with perf from a privileged container, and writes the top functions.
#
#   bench/profile.sh <result-name> <delay> <secs> <scenario> [args...]
#
# Build the image from a copy of server/relay with `strip = false`,
# `debug = "line-tables-only"` and `-C force-frame-pointers=yes`.
set -euo pipefail
name=$1 delay=$2 secs=$3
shift 3
here=$(cd "$(dirname "$0")" && pwd)
out="${RESULTS:-$here/results}/$name"
id_file=
runner=

# shellcheck source=jobs.sh
source "$here/jobs.sh"

wait_runner() {
  local status
  wait "$runner" || {
    status=$?
    echo "Benchmark runner failed with status $status" >&2
    exit "$status"
  }
  runner=
}

cleanup() {
  local status=$? job
  trap '' HUP INT TERM
  # A failed runner can leave children in its group even after wait reaped it.
  # Allow run.sh to stop its sampler and remove its containers before escalating.
  if [[ -n $runner ]]; then stop_job "$runner" 25 1; fi
  # Include jobs interrupted between launch and assignment of $!.
  for job in $(jobs -p); do stop_job "$job"; done
  if [[ -n $id_file ]]; then
    if IFS= read -r tools < "$id_file"; then
      run_bounded 5 docker rm -f "$tools" >/dev/null || true
    fi
    rm -f "$id_file" || true
  fi
  exit "$status"
}
trap cleanup EXIT
trap 'exit 129' HUP
trap 'exit 130' INT
trap 'exit 143' TERM

profile_relay() {
  local pid
  pid=$(docker inspect -f '{{.State.Pid}}' kg-relay)
  # The container shell expands its own positional arguments.
  # shellcheck disable=SC2016
  exec docker exec "$tools" sh -ec '
    mkdir -p "/results/$1"
    cd "/results/$1"
    # A relay restart can end recording with SIGTERM. Both reports must still succeed.
    perf record -F 499 -g -p "$2" -o /tmp/perf.data -- sleep "$3" >/dev/null || {
      status=$?
      [ "$status" -eq 143 ] || exit "$status"
    }
    perf report -i /tmp/perf.data --stdio --no-children --percent-limit 1.5 -g none --sort symbol > perf-top.txt
    perf report -i /tmp/perf.data --stdio --children --percent-limit 4 -g none --sort symbol > perf-children.txt
  ' sh "$name" "$pid" "$secs"
}

# Once docker create prints the ID, cleanup can read it even if the client is interrupted.
id_file=$(mktemp "${TMPDIR:-/tmp}/kg-perf-tools.XXXXXXXX")
run_step docker create --privileged --pid host --cgroupns host \
  -v "${RESULTS:-$here/results}:/results" debian:trixie-slim sleep infinity > "$id_file"
IFS= read -r tools < "$id_file"
run_step docker start "$tools" >/dev/null
run_step docker exec "$tools" sh -c "apt-get -qq update >/dev/null && apt-get -qq install -y linux-perf >/dev/null 2>&1"
RELAY_IMAGE=keyguard-relay:perf-prof NO_BUILD=1 start_job "$here/run.sh" "$name" "$@" >/dev/null
runner=$!
run_step sleep "$delay"
# A failed runner may have left kg-relay from an earlier benchmark in place.
if ! kill -0 "$runner" 2>/dev/null; then wait_runner; fi
run_step profile_relay
run_step docker rm -f "$tools" >/dev/null
: > "$id_file"
if [[ -n $runner ]]; then wait_runner; fi
echo "$out/perf-top.txt"

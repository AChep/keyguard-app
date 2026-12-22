#!/usr/bin/env bash
# Process groups and interruptible waits shared by the relay benchmark scripts.

# Give each job its own process group so stopping run.sh also stops its pipeline.
start_job() {
  set -m
  "$@" &
  set +m
}

# Bash handles signals immediately during wait, but defers them for a foreground command.
run_step() {
  start_job "$@"
  wait "$!"
}

# Poll the group up to $2 times, every $3 seconds (default 0.1).
wait_for_exit() {
  local group=$1 attempts=$2
  while kill -0 -- "-$group" 2>/dev/null; do
    if ((attempts-- == 0)); then return 1; fi
    sleep "${3:-0.1}"
  done
}

stop_job() {
  if kill -TERM -- "-$1" 2>/dev/null; then
    wait_for_exit "$1" "${2:-10}" "${3:-0.1}" || kill -KILL -- "-$1" 2>/dev/null || true
  fi
  wait "$1" 2>/dev/null || true
}

# Give Docker a deadline even if its daemon is unresponsive.
run_bounded() {
  local seconds=$1 job
  shift
  start_job "$@"
  job=$!
  if ! wait_for_exit "$job" "$((seconds * 10))"; then
    echo "Timed out running $*" >&2
    stop_job "$job"
    return 124
  fi
  wait "$job"
}

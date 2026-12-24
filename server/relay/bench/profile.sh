#!/usr/bin/env bash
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
docker rm -f kg-perf-tools >/dev/null 2>&1 || true
docker run -d --name kg-perf-tools --privileged --pid host --cgroupns host \
  -v "${RESULTS:-$here/results}:/results" debian:trixie-slim sleep infinity >/dev/null
docker exec kg-perf-tools sh -c "apt-get -qq update >/dev/null && apt-get -qq install -y linux-perf >/dev/null 2>&1"
RELAY_IMAGE=keyguard-relay:perf-prof NO_BUILD=1 "$here/run.sh" "$name" "$@" > /dev/null 2>&1 &
runner=$!
sleep "$delay"
pid=$(docker inspect -f '{{.State.Pid}}' kg-relay)
docker exec kg-perf-tools sh -c "mkdir -p /results/$name && cd /results/$name
  perf record -F 499 -g -p $pid -o /tmp/perf.data -- sleep $secs >/dev/null 2>&1
  perf report -i /tmp/perf.data --stdio --no-children --percent-limit 1.5 -g none --sort symbol > perf-top.txt 2>/dev/null
  perf report -i /tmp/perf.data --stdio --children --percent-limit 4 -g none --sort symbol > perf-children.txt 2>/dev/null"
docker rm -f kg-perf-tools >/dev/null
wait $runner || true
echo "$out/perf-top.txt"

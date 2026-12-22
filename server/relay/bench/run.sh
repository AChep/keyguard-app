#!/usr/bin/env bash
# shellcheck source-path=SCRIPTDIR
# Runs one load scenario against the relay in a container capped like a small VPS.
# The generator runs in its own container on other CPUs and samples the relay's
# cgroup, process and metrics.
#
#   bench/run.sh <result-name> <scenario> [scenario args...]
#
# Environment:
#   TIER        spark (1 CPU, 1 GiB; Namecheap's smallest VPS), tiny (1 CPU, 512 MiB),
#               pulsar (2 CPUs, 2 GiB). Default spark.
#   RELAY_ENV   extra relay variables, space-separated NAME=value.
#   RESTART     for the storm scenario: "graceful" (docker restart) or "kill".
#   STORM_TIMEOUT_SECS  how long to wait for readiness and again for recovery (default 900).
#   RESULTS     results root. Default bench/results.
#   RELAY_IMAGE relay image. Default keyguard-relay:perf, built from server/relay.
#   DATA        relay storage: "volume" (a Docker volume, default) or
#               "tmpfs:<size>[:<inodes>]" (no fsync cost; size and inode limits for
#               disk-full runs), or "named:<volume>" (an existing volume, emptied
#               first; e.g. one on an ext4 loop device).
#   PROXY       "caddy" or "nginx": TLS reverse proxy in front of the relay, on the
#               relay's CPUs with its own memory cap, sampled into <result>/proxy. An nginx TLS originator on the
#               generator's CPUs wraps the generator's connections in TLS.
#   NO_BUILD=1  reuse the images.
set -euo pipefail

name=${1:?result name}
shift
here=$(cd "$(dirname "$0")" && pwd)
# shellcheck source=jobs.sh
source "$here/jobs.sh"
relay_dir=$(dirname "$here")
tier=${TIER:-spark}
results=${RESULTS:-$here/results}
out="$results/$name"
image=${RELAY_IMAGE:-keyguard-relay:perf}
network=kg-perf
subnet=172.30.0.0/16
storm_timeout=${STORM_TIMEOUT_SECS:-900}
if [[ ${1:-} == storm && ! $storm_timeout =~ ^[1-9][0-9]{0,8}$ ]]; then
  echo "STORM_TIMEOUT_SECS must be a positive number of seconds" >&2
  exit 2
fi

case $tier in
  spark)  cpus=1; memory=1g ;;
  tiny)   cpus=1; memory=512m ;;
  pulsar) cpus=2; memory=2g ;;
  *) echo "unknown TIER $tier" >&2; exit 2 ;;
esac
relay_cpus="0-$((cpus - 1))"
host_cpus=$(docker info --format '{{.NCPU}}')
gen_cpus="$cpus-$((host_cpus - 1))"

if [[ -z ${NO_BUILD:-} ]]; then
  docker build -q --platform linux/arm64 -t keyguard-relay:perf "$relay_dir" >/dev/null
  docker build -q -t keyguard-relay-loadgen:perf -f "$here/loadgen/Dockerfile" "$here" >/dev/null
fi
docker network inspect $network >/dev/null 2>&1 || docker network create --subnet $subnet $network >/dev/null

rm -rf "$out" && mkdir -p "$out"
docker rm -f kg-relay kg-loadgen kg-proxy kg-tls kg-proxy-sampler >/dev/null 2>&1 || true
docker volume rm kg-relay-data >/dev/null 2>&1 || true

relay_env=(
  -e RELAY_MAILBOX_DIR=/data
  -e RELAY_METRICS_BIND=0.0.0.0:7401
  -e "TRUST_PROXY=$subnet"
  -e STUN_URLS=stun:stun.example.com:3478
  -e TURN_URLS=turn:turn.example.com:3478
  -e TURN_SECRET=perf-only-secret-0123456789abcdef0123456789
  -e RUST_LOG=warn
)
for pair in ${RELAY_ENV:-}; do relay_env+=(-e "$pair"); done

data=${DATA:-volume}
if [[ $data == tmpfs:* ]]; then
  IFS=: read -r _ size inodes <<< "$data"
  storage=(--tmpfs "/data:size=$size${inodes:+,nr_inodes=$inodes},uid=65532,gid=65532,mode=0700")
elif [[ $data == named:* ]]; then
  volume=${data#named:}
  docker run --rm -v "$volume:/data" debian:trixie-slim \
    sh -c 'find /data -mindepth 1 -delete; chown 65532:65532 /data' >/dev/null
  storage=(-v "$volume:/data")
else
  storage=(-v kg-relay-data:/data)
fi

docker run -d --name kg-relay --network $network \
  --cpuset-cpus "$relay_cpus" --cpus "$cpus" --memory "$memory" --memory-swap "$memory" \
  --ulimit nofile=262144:262144 "${storage[@]}" \
  "${relay_env[@]}" "$image" >/dev/null
sleep 1
pid=$(docker inspect -f '{{.State.Pid}}' kg-relay)
printf '%s\n' "tier=$tier cpus=$cpus memory=$memory relay_cpus=$relay_cpus gen_cpus=$gen_cpus image=$image" \
  "relay_env=${RELAY_ENV:-}" "data=$data" "args=$*" > "$out/run.txt"

# The relay and reverse proxy stay available for inspection. Only remove the
# transient helpers whose IDs Docker recorded for this invocation, even if names are reused.
cleanup() {
  local status=$? job file
  local ids=() graceful=()
  trap '' HUP INT TERM
  # Let loadgen flush its summary on Ctrl-C before stopping the attached Docker
  # client, which would otherwise forward TERM. The sampler always needs SIGINT.
  if ((status == 130)) && [[ -s $helpers/generator ]]; then
    graceful+=("$(<"$helpers/generator")")
  fi
  if [[ -s $helpers/sampler ]]; then
    graceful+=("$(<"$helpers/sampler")")
  fi
  if (( ${#graceful[@]} )); then
    run_bounded 10 docker stop -t 7 "${graceful[@]}" >/dev/null || true
  fi
  for job in $(jobs -p); do stop_job "$job"; done
  for file in "$helpers"/{generator,sampler,tls}; do
    if [[ -s $file ]]; then ids+=("$(<"$file")"); fi
  done
  if (( ${#ids[@]} )); then
    if ! run_bounded 5 docker rm -f "${ids[@]}" >/dev/null; then
      if ((status == 0)); then status=1; fi
    fi
  fi
  rm -rf "$helpers" || true
  exit "$status"
}

helpers=$(mktemp -d "${TMPDIR:-/tmp}/kg-bench.XXXXXXXX")
trap cleanup EXIT
trap 'exit 129' HUP
trap 'exit 130' INT
trap 'exit 143' TERM

relay_url=http://kg-relay:7400
if [[ -n ${PROXY:-} ]]; then
  proxy_box=(docker run -d --name kg-proxy --network "$network"
    --cpuset-cpus "$relay_cpus" --cpus "$cpus" --memory "$memory" --memory-swap "$memory"
    --ulimit nofile=262144:262144 --sysctl net.ipv4.ip_local_port_range="1024 65000")
  case $PROXY in
    caddy) "${proxy_box[@]}" -v "$here/proxy/Caddyfile:/etc/caddy/Caddyfile:ro" caddy:2.10.2-alpine >/dev/null ;;
    nginx)
      tls="$results/.tls"
      if [[ ! -f $tls/cert.pem ]]; then
        mkdir -p "$tls"
        openssl req -x509 -newkey rsa:2048 -nodes -days 30 -subj /CN=relay.test \
          -keyout "$tls/key.pem" -out "$tls/cert.pem" 2>/dev/null
      fi
      "${proxy_box[@]}" -v "$here/proxy/nginx.conf:/etc/nginx/nginx.conf:ro" -v "$tls:/etc/nginx/tls:ro" nginx:1.28.0-alpine >/dev/null ;;
    *) echo "unknown PROXY $PROXY" >&2; exit 2 ;;
  esac
  run_step docker run -d --name kg-tls --cidfile "$helpers/tls" \
    --network $network --network-alias relay.test --cpuset-cpus "$gen_cpus" \
    --ulimit nofile=1048576:1048576 --sysctl net.ipv4.ip_local_port_range="1024 65000" \
    -v "$here/proxy/originator.conf:/etc/nginx/nginx.conf:ro" nginx:1.28.0-alpine >/dev/null
  run_step sleep 3
  run_step docker inspect -f '{{.State.Pid}}' kg-proxy > "$helpers/proxy.pid"
  proxy_pid=$(<"$helpers/proxy.pid")
  mkdir -p "$out/proxy"
  run_step docker run -d --name kg-proxy-sampler --cidfile "$helpers/sampler" \
    --stop-signal SIGINT --network $network --pid host --cgroupns host \
    -v /sys/fs/cgroup:/sys/fs/cgroup:ro -v "$out/proxy:/out" --cpuset-cpus "$gen_cpus" \
    keyguard-relay-loadgen:perf --pid "$proxy_pid" --out /out sample --secs 100000 --report-secs 3600 >/dev/null
  relay_url=http://relay.test:7500
  echo "proxy=$PROXY" >> "$out/run.txt"
fi

gen=(docker run --name kg-loadgen --cidfile "$helpers/generator"
  --stop-signal SIGINT --network "$network" --pid host --cgroupns host
  -v /sys/fs/cgroup:/sys/fs/cgroup:ro -v "$out:/out"
  --cpuset-cpus "$gen_cpus" --ulimit nofile=1048576:1048576
  --sysctl net.ipv4.ip_local_port_range="1024 65000"
  keyguard-relay-loadgen:perf
  --relay "$relay_url" --metrics http://kg-relay:7401/metrics --pid "$pid" --out /out "$@")

finish_storm() {
  local status=0
  wait "$gen_pid" || status=$?
  if ! run_step cat "$out/loadgen.log" && ((status == 0)); then return 1; fi
  return "$status"
}

stream_generator() {
  "${gen[@]}" 2>&1 | tee "$out/loadgen.log"
}

generator_failure=
if [[ ${1:-} == storm ]]; then
  start_job "${gen[@]}" > "$out/loadgen.log" 2>&1
  gen_pid=$!
  for ((remaining = storm_timeout; remaining > 0; remaining--)); do
    [[ -f $out/ready ]] && break
    kill -0 "$gen_pid" 2>/dev/null || break
    run_step sleep 1
  done
  if [[ -f $out/ready ]]; then run_step sleep 5; fi
  if ! kill -0 "$gen_pid" 2>/dev/null; then
    finish_storm
    echo "Load generator exited before the relay restart" >&2
    exit 1
  fi
  if [[ ! -f $out/ready ]]; then
    echo "Timed out waiting for storm readiness" >&2
    exit 124
  fi
  if [[ ${RESTART:-graceful} == kill ]]; then
    run_bounded 60 docker kill kg-relay >/dev/null
    run_bounded 60 docker start kg-relay >/dev/null
  else
    run_bounded 60 docker restart kg-relay >/dev/null
  fi
  echo "relay restarted at $(date +%T)" >> "$out/run.txt"
  if ! wait_for_exit "$gen_pid" "$storm_timeout" 1; then
    echo "Timed out waiting for storm recovery" >&2
    exit 124
  fi
  finish_storm || generator_failure=$?
else
  run_step stream_generator
fi
# Keep diagnostics for failed storms without masking the generator's exit status.
run_bounded 10 docker logs kg-relay > "$out/relay.log" 2>&1 || true
run_bounded 10 docker inspect -f 'oom_killed={{.State.OOMKilled}} restarts={{.RestartCount}}' kg-relay \
  >> "$out/run.txt" || exit "${generator_failure:-$?}"
if [[ -n $generator_failure ]]; then exit "$generator_failure"; fi

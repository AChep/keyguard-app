#!/usr/bin/env bash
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
relay_dir=$(dirname "$here")
tier=${TIER:-spark}
results=${RESULTS:-$here/results}
out="$results/$name"
image=${RELAY_IMAGE:-keyguard-relay:perf}
network=kg-perf
subnet=172.30.0.0/16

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
  docker run -d --name kg-tls --network $network --network-alias relay.test --cpuset-cpus "$gen_cpus" \
    --ulimit nofile=1048576:1048576 --sysctl net.ipv4.ip_local_port_range="1024 65000" \
    -v "$here/proxy/originator.conf:/etc/nginx/nginx.conf:ro" nginx:1.28.0-alpine >/dev/null
  sleep 3
  proxy_pid=$(docker inspect -f '{{.State.Pid}}' kg-proxy)
  mkdir -p "$out/proxy"
  docker run -d --name kg-proxy-sampler --network $network --pid host --cgroupns host \
    -v /sys/fs/cgroup:/sys/fs/cgroup:ro -v "$out/proxy:/out" --cpuset-cpus "$gen_cpus" \
    keyguard-relay-loadgen:perf --pid "$proxy_pid" --out /out sample --secs 100000 --report-secs 3600 >/dev/null
  relay_url=http://relay.test:7500
  echo "proxy=$PROXY" >> "$out/run.txt"
fi

gen=(docker run --name kg-loadgen --network "$network" --pid host --cgroupns host
  -v /sys/fs/cgroup:/sys/fs/cgroup:ro -v "$out:/out"
  --cpuset-cpus "$gen_cpus" --ulimit nofile=1048576:1048576
  --sysctl net.ipv4.ip_local_port_range="1024 65000"
  keyguard-relay-loadgen:perf
  --relay "$relay_url" --metrics http://kg-relay:7401/metrics --pid "$pid" --out /out "$@")

if [[ ${1:-} == storm ]]; then
  "${gen[@]}" > "$out/loadgen.log" 2>&1 &
  gen_pid=$!
  while [[ ! -f $out/ready ]]; do
    if ! kill -0 $gen_pid 2>/dev/null; then cat "$out/loadgen.log"; exit 1; fi
    sleep 1
  done
  sleep 5
  if [[ ${RESTART:-graceful} == kill ]]; then
    docker kill kg-relay >/dev/null && docker start kg-relay >/dev/null
  else
    docker restart kg-relay >/dev/null
  fi
  echo "relay restarted at $(date +%T)" >> "$out/run.txt"
  wait $gen_pid || true
  cat "$out/loadgen.log"
else
  "${gen[@]}" 2>&1 | tee "$out/loadgen.log"
fi
docker logs kg-relay > "$out/relay.log" 2>&1 || true
docker inspect -f 'oom_killed={{.State.OOMKilled}} restarts={{.RestartCount}}' kg-relay >> "$out/run.txt"
docker rm -f kg-loadgen >/dev/null 2>&1 || true
if [[ -n ${PROXY:-} ]]; then
  docker kill -s INT kg-proxy-sampler >/dev/null 2>&1 && docker wait kg-proxy-sampler >/dev/null 2>&1 || true
  docker rm -f kg-proxy-sampler kg-tls >/dev/null 2>&1 || true
fi

# Relay load tests

A load generator and a runner that answer one question: how much can the relay take on
a small VPS, and what runs out first.

- `loadgen/` is the generator: a Rust binary in its own workspace, so none of its
  dependencies reach the relay. It speaks the relay's wire protocol, gives each simulated
  device its own address through `X-Forwarded-For`, measures latency from the intended
  send time, and samples the relay's cgroup memory and CPU, its process and its metrics.
- `run.sh` runs one scenario: the relay in a container capped like the VPS, the generator
  in another container on other CPUs.
- `proxy/` holds the TLS reverse proxy setups for `PROXY=caddy` and `PROXY=nginx`.

## Running

Needs Docker with cgroup v2 (OrbStack or Docker Desktop on a Mac, any Linux host).

```sh
bench/run.sh idle-spark idle --steps 1000,2000,4000,8000
TIER=tiny bench/run.sh queue-batch queue --mode batch
PROXY=nginx bench/run.sh tls-idle idle --steps 1000,4000
RESTART=kill bench/run.sh storm storm --devices 8000
```

Results go to `bench/results/<name>/`: `summary.json` (per-operation latency and
failures, steps, peaks), `samples.csv` (one row per sample), `loadgen.log`, `relay.log`
and `run.txt` (tier, variables, whether the relay was OOM-killed).

`TIER` sets the relay container's caps: `spark` (1 CPU, 1 GiB; Namecheap's smallest VPS,
the default), `tiny` (1 CPU, 512 MiB), `pulsar` (2 CPUs, 2 GiB). `RELAY_ENV` adds relay
variables, for example `RELAY_ENV="RELAY_MAX_CONNS=40000 RELAY_WS_TOTAL_PER_SEC=2000"`.
`DATA=tmpfs:<size>[:<inodes>]` puts storage on tmpfs: no fsync cost, and size and inode
limits for disk-full runs. `RELAY_IMAGE` runs another build of the relay.

For `storm`, the runner waits up to 900 seconds for the generator to become ready
and another 900 seconds for it to finish after the restart. Set `STORM_TIMEOUT_SECS`
to change both limits. Allow enough time for the initial connection rate and the
generator's `--max-secs` recovery window.

## Scenarios

`loadgen --help` and `loadgen <scenario> --help` list every option.

| Scenario | What it does | Answers |
|---|---|---|
| `idle` | Adds held connections in steps, then fits memory against connections | Memory per connection, idle ceiling |
| `storm` | Holds connections, waits for the runner to restart the relay, reconnects with the app's backoff and lists queue slots | Time until devices are back after a restart |
| `fanout` | Pairs (or rooms of `--seats`) forward frames at stepped rates | Forwarding CPU, delivery latency, where frames start to drop |
| `queue` | Fills receivers' slots, drains them with batches or single requests; optional expiry probe | PUT and drain throughput, fsync cost, sweep cost |
| `slow` | Receivers stop reading while senders flood them | Memory held by stuck receivers, effect on others |
| `abuse` | Attackers past one limit next to well-behaved devices | Cost of a refusal, isolation |
| `mixed` | Accounts of devices that go online and offline, poll, edit and leave items like the app | Realistic capacity |
| `smoke` | One pass over every path, failing on the first problem | CI check that the generator matches the protocol |
| `sample` | Samples only | The relay host while the load comes from elsewhere, or a proxy |

## On the real VPS

A container on a Mac shares a kernel, disk and network with the generator: memory per
connection and CPU per operation carry over, fsync latency and network limits don't.
Confirm on the VPS itself, with the generator on a second machine in the same region
(4 vCPU or more).

1. Deploy the relay with `docker-compose.yml` as in production, plus
   `RELAY_METRICS_BIND=0.0.0.0:7401`. For the test, also publish port 7400 to the
   generator's address only, and set `TRUST_PROXY` to the generator's address, so its
   `X-Forwarded-For` names the simulated devices. Through the reverse proxy instead, the
   proxy must append to `X-Forwarded-For` (`$proxy_add_x_forwarded_for` in nginx) for the
   test; production replaces it.
2. Measure the disk's sync latency, which bounds queue PUTs:

   ```sh
   docker run --rm -v keyguard-relay_mailbox:/d debian:trixie-slim \
     sh -c 'dd if=/dev/zero of=/d/.probe bs=4k count=500 oflag=dsync; rm /d/.probe'
   ```

   Also check the clock source: the relay reads the clock for every frame, and
   anything but `kvm-clock` or `tsc` turns each read into a system call:

   ```sh
   cat /sys/devices/system/clocksource/clocksource0/current_clocksource
   ```

3. On the VPS, sample the relay while the tests run:

   ```sh
   docker build -t keyguard-relay-loadgen:perf -f bench/loadgen/Dockerfile bench
   docker run --rm --network host --pid host --cgroupns host \
     -v /sys/fs/cgroup:/sys/fs/cgroup:ro -v "$PWD/vps-samples:/out" \
     keyguard-relay-loadgen:perf --metrics http://127.0.0.1:7401/metrics \
     --pid "$(docker inspect -f '{{.State.Pid}}' keyguard-relay-relay-1)" --out /out \
     sample --secs 7200
   ```

4. On the generator machine, raise its limits (`ulimit -n 1048576`,
   `sysctl net.ipv4.ip_local_port_range="1024 65000"`), build the same image, and run
   the scenarios with `--relay http://<vps>:7400`.

## CI

`check_relay.yml` runs the benchmark script tests with a Docker stub, then builds
and smoke-tests the relay image.

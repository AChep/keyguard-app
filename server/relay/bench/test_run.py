"""Relay benchmark lifecycle tests. Docker is never on the test PATH."""

import os
import shutil
import subprocess
import tempfile
import unittest
from pathlib import Path


class RunTest(unittest.TestCase):
    def setUp(self):
        temp = tempfile.TemporaryDirectory()
        self.addCleanup(temp.cleanup)
        self.root = Path(temp.name)
        for script in ("run.sh", "jobs.sh", "profile.sh"):
            shutil.copy(Path(__file__).with_name(script), self.root)
        for tool in ("bash", "date", "dirname", "mkdir", "mktemp", "rm", "tee"):
            (self.root / tool).symlink_to(shutil.which(tool))
        self.script("cat", """
if [[ $CASE == printing ]]; then
  kill -TERM "$(<owner)"
  /bin/sleep 2
  echo 'finished' > printed
fi
exec /bin/cat "$@"
""")
        self.script("sleep", """
if [[ $1 == 0.1 ]]; then exit 0; fi
exec /bin/sleep 0.04
""")
        self.script("docker", """
case "$1" in
  info) echo 4 ;;
  network|volume) ;;
  logs) echo 'relay output' ;;
  inspect)
    if [[ $CASE == inspect && $* == *oom_killed* ]]; then
      echo "$$" > inspect.pid
      exec /bin/sleep 15
    fi
    if [[ $* == *oom_killed* ]]; then
      echo 'oom_killed=false restarts=1'
      if [[ $CASE == late ]]; then exit 48; fi
    else
      echo 1234
    fi ;;
  create) echo tools-id ;;
  exec)
    if [[ $* == *apt-get* ]]; then exit 0; fi
    for ((i=0; i<200; i++)); do
      [[ -s $RESULTS/sample/loadgen.log ]] && exit 47
      /bin/sleep 0.01
    done
    exit 99 ;;
  rm)
    if [[ $* == *kg-relay* ]]; then exit 0; fi
    echo "$*" >> trace
    if [[ $CASE == restart ]]; then exit 46; fi ;;
  stop)
    if [[ $CASE == ctrl_c ]]; then
      # The attached client must still be alive when the generator is told to finish.
      kill -0 "$(<generator.pid)" || exit 97
    fi
    echo "$*" >> trace ;;
  kill|restart|start)
    if [[ $2 == tools-id ]]; then exit 0; fi
    echo "$*" >> trace
    if [[ $CASE == restart ]]; then exit 42; fi
    echo yes > restarted ;;
  run)
    if [[ $* == *kg-proxy-sampler* || $* == *kg-loadgen* ]]; then
      [[ $* == *'--stop-signal SIGINT'* ]] || exit 98
    fi
    name='' cid=''
    while (( $# )); do
      case "$1" in
        --name) name=$2 ;;
        --cidfile) cid=$2 ;;
      esac
      shift
    done
    echo "run $name" >> trace
    if [[ $name == kg-relay ]]; then echo "$PPID" > owner; fi
    if [[ $CASE == partial && $name == kg-proxy-sampler ]]; then exit 45; fi
    if [[ -n $cid ]]; then printf %s "$name-id" > "$cid"; fi
    if [[ $name != kg-loadgen ]]; then exit 0; fi
    echo "$$" > generator.pid
    echo 'generator output'
    case "$CASE" in
      pipeline|early) exit 41 ;;
      unready|profiled) exec /bin/sleep 10 ;;
      interrupt)
        kill -TERM "$(<owner)"
        exec /bin/sleep 10 ;;
      ctrl_c)
        kill -INT "$(<owner)"
        exec /bin/sleep 10 ;;
      smoke) exit 0 ;;
    esac
    echo ready > "$RESULTS/sample/ready"
    for ((i=0; i<200; i++)); do
      [[ -s restarted ]] && break
      /bin/sleep 0.01
    done
    [[ -s restarted ]]
    if [[ $CASE == late ]]; then exit 43; fi
    if [[ $CASE == stalled ]]; then exec /bin/sleep 10; fi ;;
  *) exit 99 ;;
esac
""")

    def script(self, name, body):
        path = self.root / name
        path.write_text("#!/usr/bin/env bash\nset -eu\n" + body)
        path.chmod(0o755)

    def benchmark(self, case, expected_status, *, proxy=False, restart="graceful"):
        scenario = "smoke" if case in ("smoke", "pipeline", "profiled", "ctrl_c") else "storm"
        command = ["bash", "run.sh", "sample", scenario]
        if case == "profiled":
            command = ["bash", "profile.sh", "sample", "1", "1", scenario]
        result = subprocess.run(
            command,
            cwd=self.root,
            env={
                "PATH": str(self.root), "RESULTS": str(self.root), "TMPDIR": str(self.root),
                "NO_BUILD": "1", "PROXY": "caddy" if proxy else "", "CASE": case,
                "RESTART": restart,
                "STORM_TIMEOUT_SECS": "5" if case == "unready" else "50",
            },
            capture_output=True, text=True, timeout=10,
        )
        trace = (self.root / "trace").read_text().splitlines()
        self.assertEqual(result.returncode, expected_status, (result.stderr, trace))
        self.assertEqual(list(self.root.glob("kg-bench.*")), [])
        expected = [] if case == "partial" else ["kg-loadgen-id"]
        if case == "profiled":
            expected.append("tools-id")
        if proxy:
            expected.append("kg-tls-id")
            if case != "partial":
                expected.append("kg-proxy-sampler-id")
                stops = [line for line in trace if line.startswith("stop -t 7 ")]
                self.assertTrue(any("kg-proxy-sampler-id" in line for line in stops), trace)
        removed = [cid for line in trace if line.startswith("rm -f ") for cid in line.split()[2:]]
        self.assertCountEqual(removed, expected)
        if case != "partial":
            with self.assertRaises(ProcessLookupError):
                os.kill(int((self.root / "generator.pid").read_text()), 0)
            self.assertIn("generator output", (self.root / "sample/loadgen.log").read_text())
        return result, trace

    def test_partial_proxy_setup_removes_only_the_tls_helper(self):
        self.benchmark("partial", 45, proxy=True)

    def test_interrupt_cleans_up_helpers_and_preserves_signal_status(self):
        self.benchmark("interrupt", 143, proxy=True)

    def test_ctrl_c_gives_the_generator_time_to_write_its_summary(self):
        _, trace = self.benchmark("ctrl_c", 130, proxy=True)
        self.assertIn("stop -t 7 kg-loadgen-id kg-proxy-sampler-id", trace)

    def test_interrupt_stops_a_blocked_log_writer(self):
        self.benchmark("printing", 143, proxy=True)
        self.assertFalse((self.root / "printed").exists())

    def test_failed_profiling_allows_runner_cleanup(self):
        self.benchmark("profiled", 47, proxy=True)

    def test_pipeline_failure_cleans_up_all_helpers(self):
        self.benchmark("pipeline", 41, proxy=True)

    def test_smoke_streams_output(self):
        result, _ = self.benchmark("smoke", 0)
        self.assertIn("generator output", result.stdout)

    def test_storm_readiness_timeout_does_not_restart_the_relay(self):
        result, trace = self.benchmark("unready", 124)
        self.assertIn("Timed out waiting for storm readiness", result.stderr)
        self.assertNotIn("restart kg-relay", trace)

    def test_failure_before_readiness_preserves_status(self):
        self.benchmark("early", 41)

    def test_restart_failure_stops_generator(self):
        self.benchmark("restart", 42, proxy=True)

    def test_failed_kill_does_not_start_the_relay(self):
        _, trace = self.benchmark("restart", 42, restart="kill")
        self.assertNotIn("start kg-relay", trace)

    def test_failure_after_readiness_preserves_status(self):
        self.benchmark("late", 43)
        self.assertIn("relay output", (self.root / "sample/relay.log").read_text())
        self.assertIn("oom_killed=false", (self.root / "sample/run.txt").read_text())

    def test_stalled_recovery_is_bounded(self):
        result, trace = self.benchmark("stalled", 124)
        self.assertIn("restart kg-relay", trace)
        self.assertIn("Timed out waiting for storm recovery", result.stderr)

    def test_stalled_final_inspection_is_bounded_and_cleans_up_helpers(self):
        self.benchmark("inspect", 124, proxy=True)
        with self.assertRaises(ProcessLookupError):
            os.kill(int((self.root / "inspect.pid").read_text()), 0)

    def test_success_keeps_results_and_relay(self):
        result, trace = self.benchmark("success", 0, proxy=True)
        self.assertIn("generator output", result.stdout)
        self.assertIn("restart kg-relay", trace)
        self.assertIn("relay restarted", (self.root / "sample/run.txt").read_text())


if __name__ == "__main__":
    unittest.main()

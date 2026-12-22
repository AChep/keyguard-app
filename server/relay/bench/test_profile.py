"""Exercise profile.sh with a fake Docker client and benchmark runner."""

import os
import shutil
import subprocess
import tempfile
import unittest
from pathlib import Path


class ProfileTest(unittest.TestCase):
    def setUp(self):
        temp = tempfile.TemporaryDirectory()
        self.addCleanup(temp.cleanup)
        self.root = Path(temp.name)
        for script in ("profile.sh", "jobs.sh"):
            shutil.copy(Path(__file__).with_name(script), self.root)
        # Keep the real Docker client off PATH, even if the stub fails to start.
        for tool in ("bash", "dirname", "mktemp", "rm"):
            (self.root / tool).symlink_to(shutil.which(tool))
        # Shorten the grace period reserved for run.sh to clean up its containers.
        self.script("sleep", 'if [[ $1 == 1 ]]; then exit 0; fi\nexec /bin/sleep "$@"')
        self.script("docker", """
interrupt() {
  echo "$$" > blocked.pid
  kill -TERM "$(<owner)"
  exec sleep 15
}
echo "$1 $2${3+ $3}" >> trace
case "$1" in
  create)
    echo "$PPID" > owner
    echo tools-id
    if [[ $CASE == create ]]; then interrupt; fi ;;
  start)
    if [[ $CASE == start ]]; then exit 40; fi
    echo "$2" ;;
  inspect)
    for ((i = 0; i < 100; i++)); do
      [[ -s runner.pid ]] && break
      sleep 0.01
    done
    [[ -s runner.pid ]]
    if [[ $CASE == inspect ]]; then exit 44; fi
    if [[ $CASE == stalled ]]; then interrupt; fi
    echo 1234 ;;
  exec)
    if [[ $* == *apt-get* ]]; then
      if [[ $CASE == install ]]; then exit 41; fi
    elif [[ $CASE == interrupt ]]; then
      interrupt
    elif [[ $CASE == profile ]]; then
      exit 42
    else
      # Run the inner shell with fake perf and keep reports in the temporary directory.
      shift 3
      exec /bin/sh "$1" 'mkdir() { :; }; cd() { :; }; '"$2" "${@:3}"
    fi ;;
  rm) echo "$3" > removed ;;
  *) exit 99 ;;
esac
""")
        self.script("run.sh", """
if [[ $CASE == profile ]]; then trap '' TERM; fi
if [[ $CASE == interrupt || $CASE == early ]]; then
  sleep 15 >/dev/null 2>&1 &
  echo "$!" > child.pid
fi
echo "$$" > runner.pid
[[ $RELAY_IMAGE == keyguard-relay:perf-prof && $NO_BUILD == 1 && $* == 'sample smoke' ]]
case "$CASE" in
  early) exit 43 ;;
  runner)
    for ((i = 0; i < 200; i++)); do
      [[ -s removed ]] && exit 43
      sleep 0.01
    done
    exit 99 ;;
  interrupt) wait ;;
  stalled|profile|inspect) exec sleep 15 ;;
esac
""")
        self.script("perf", """
if [[ $1 == record && $CASE == restart ]]; then exit 143; fi
if [[ $1 == report ]]; then echo report; fi
""")

    def script(self, name, body):
        path = self.root / name
        path.write_text("#!/usr/bin/env bash\nset -eu\n" + body)
        path.chmod(0o755)

    def profile(self, case, expected_status, *, execs=2, delay="0"):
        env = dict(
            os.environ, PATH=str(self.root), CASE=case, RESULTS=str(self.root), TMPDIR=str(self.root)
        )
        result = subprocess.run(
            ["bash", "profile.sh", "sample", delay, "1", "smoke"],
            cwd=self.root,
            env=env,
            capture_output=True,
            text=True,
            timeout=5,
        )
        trace = (self.root / "trace").read_text().splitlines()
        self.assertEqual(result.returncode, expected_status, result.stderr)
        self.assertEqual(list(self.root.glob("kg-perf-tools.*")), [])
        self.assertEqual([line for line in trace if line.startswith("rm ")], ["rm -f tools-id"])
        starts = [line for line in trace if line.startswith("start ")]
        self.assertEqual(starts, [] if case == "create" else ["start tools-id"])
        self.assertEqual([line for line in trace if line.startswith("exec ")], ["exec tools-id sh"] * execs)
        for pid_file in self.root.glob("*.pid"):
            with self.assertRaises(ProcessLookupError, msg=pid_file.name):
                os.kill(int(pid_file.read_text()), 0)
        return result.stdout

    def test_interrupt_after_create_returns_an_id_prevents_start(self):
        self.profile("create", 143, execs=0)

    def test_failed_start_removes_the_created_container(self):
        self.profile("start", 40, execs=0)

    def test_failed_install_removes_only_the_owned_container(self):
        self.profile("install", 41, execs=1)
        self.assertFalse((self.root / "runner.pid").exists())

    def test_failed_inspection_stops_the_runner(self):
        self.profile("inspect", 44, execs=1)

    def test_interrupt_during_stalled_inspection_stops_both_jobs(self):
        self.profile("stalled", 143, execs=1)

    def test_failed_profiling_stops_a_runner_that_ignores_term(self):
        self.profile("profile", 42)

    def test_interrupt_during_profiling_stops_both_children(self):
        self.profile("interrupt", 143)

    def test_runner_failure_is_reported(self):
        self.assertEqual(self.profile("runner", 43), "")

    def test_early_runner_failure_skips_inspection(self):
        self.assertEqual(self.profile("early", 43, execs=1, delay="0.5"), "")
        self.assertNotIn("inspect ", (self.root / "trace").read_text())

    def test_relay_restart_still_writes_reports(self):
        self.profile("restart", 0)
        for report in ("perf-top.txt", "perf-children.txt"):
            self.assertEqual((self.root / report).read_text(), "report\n")

    def test_success_prints_the_report_path(self):
        self.assertEqual(self.profile("success", 0), f"{self.root}/sample/perf-top.txt\n")


if __name__ == "__main__":
    unittest.main()

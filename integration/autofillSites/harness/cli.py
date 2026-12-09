"""Command line of the autofill-sites harness."""

from __future__ import annotations

import argparse
from contextlib import nullcontext
from dataclasses import asdict, dataclass
import json
from pathlib import Path
import sys
import tomllib

from . import evidence
from . import fixtures
from . import keyboard
from . import keyguard
from . import page as page_module
from . import runner
from . import ui
from .cdp import CdpError
from .device import AdbError, Device
from .keyguard import KeyguardError
from .page import PageError
from .rdp import RdpError
from .sites import load_sites, seed_entries


HARNESS_DIR = Path(__file__).resolve().parents[1]
REPO_ROOT = HARNESS_DIR.parents[1]
BUILD_DIR = REPO_ROOT / "build" / "autofill-sites"
SETTLE_SECONDS = 1.0
# Steps of a missed case's timeline shown in the report: enough for the first focus.
FIRST_FOCUS_STEPS = 10


@dataclass(frozen=True)
class Browser:
    id: str
    name: str
    package: str
    engine: str
    # Where the browser keeps the tabs it restores, relative to its data folder.
    session_state: str | None = None
    # The end of the resource id of the bar above the page, for browsers that keep the
    # page out of the accessibility tree.
    top_bar: str | None = None


def load_browsers() -> dict[str, Browser]:
    raw = tomllib.loads((HARNESS_DIR / "browsers.toml").read_text())
    return {key: Browser(id=key, **value) for key, value in raw.items()}


def state_dir(device: Device) -> Path:
    return BUILD_DIR / "state" / device.serial


def observe(device: Device, screenshot: bool) -> str:
    """Saves the screen and prints the numbered element list that `tap <n>` refers to."""
    nodes = ui.parse(device.ui_dump())
    ui.save(nodes, state_dir(device) / "nodes.json")
    lines = []
    if screenshot:
        path = device.screencap(state_dir(device) / "screen.png")
        lines.append(f"screenshot: {path}")
    lines.append(ui.render(nodes) if nodes else "(no elements)")
    return "\n".join(lines)


def resolve_point(device: Device, target: str) -> tuple[int, int]:
    if "," in target:
        x, y = target.split(",", 1)
        return int(x), int(y)
    index = int(target)
    nodes = ui.load(state_dir(device) / "nodes.json")
    if not 0 <= index < len(nodes):
        raise SystemExit(f"No element [{index}] in the last observe; run `observe` again.")
    return nodes[index].center


def cmd_observe(device: Device, args: argparse.Namespace) -> None:
    print(observe(device, screenshot=not args.no_screenshot))


def cmd_tap(device: Device, args: argparse.Namespace) -> None:
    x, y = resolve_point(device, args.target)
    device.tap(x, y)
    print(f"tapped {x},{y}")


def cmd_type(device: Device, args: argparse.Namespace) -> None:
    device.type_text(args.text)
    print("typed")


def cmd_key(device: Device, args: argparse.Namespace) -> None:
    device.key(args.name)
    print(f"pressed {args.name}")


def cmd_scroll(device: Device, args: argparse.Namespace) -> None:
    size = device.shell("wm size").rsplit(" ", 1)[-1].strip()
    width, height = (int(v) for v in size.split("x"))
    x = width // 2
    top, bottom = height * 3 // 10, height * 7 // 10
    if args.direction == "down":
        device.swipe(x, bottom, x, top)
    else:
        device.swipe(x, top, x, bottom)
    print(f"scrolled {args.direction}")


def cmd_open(device: Device, args: argparse.Namespace) -> None:
    browser = load_browsers()[args.browser]
    device.open_url(browser.package, args.url)
    print(f"opened {args.url} in {browser.name}")


def cmd_open_site(device: Device, args: argparse.Namespace) -> None:
    browser = load_browsers()[args.browser]
    sites = {s.id: s for s in load_sites(HARNESS_DIR / "sites.toml")}
    site = sites.get(args.site)
    if site is None:
        raise SystemExit(f"Unknown site '{args.site}'; known: {', '.join(sorted(sites))}")
    device.open_url(browser.package, site.url)
    print(f"opened {site.name} in {browser.name}; expect {site.username} / {site.password}")


def cmd_fields(device: Device, args: argparse.Namespace) -> None:
    browser = load_browsers()[args.browser]
    with page_module.visible_page(device, browser.package, browser.engine) as handle:
        page = page_module.read_fields(handle)
    if args.json:
        print(json.dumps({
            "url": page.url,
            "fields": page.fields,
            "crossOriginFrames": page.cross_origin_frames,
            "viewport": page.viewport,
        }))
        return
    print(f"url: {page.url}")
    for index, field in enumerate(page.fields):
        parts = [f"[{index}]", field["type"]]
        if field["id"]:
            parts.append("#" + field["id"])
        if field["name"]:
            parts.append(f"name={field['name']}")
        if field["autocomplete"]:
            parts.append(f"autocomplete={json.dumps(field['autocomplete'])}")
        parts.append("value=" + json.dumps(field["value"]))
        flags = [f for f in ("visible", "focused") if field[f]]
        if field["frame"] != "top":
            flags.append(f"frame={field['frame']}")
        if flags:
            parts.append("(" + ", ".join(flags) + ")")
        print(" ".join(parts))
    if page.cross_origin_frames:
        print(f"cross-origin frames, not read: {len(page.cross_origin_frames)}")


def cmd_tap_field(device: Device, args: argparse.Namespace) -> None:
    browser = load_browsers()[args.browser]
    x, y = page_module.tap_field(device, browser.package, browser.engine, args.index, browser.top_bar)
    print(f"tapped field [{args.index}] at {x},{y}")


def cmd_evaluate(device: Device, args: argparse.Namespace) -> None:
    browser = load_browsers()[args.browser]
    with page_module.visible_page(device, browser.package, browser.engine) as handle:
        print(json.dumps(handle.evaluate(args.expression), indent=1))


def cmd_tap_text(device: Device, args: argparse.Namespace) -> None:
    browser = load_browsers()[args.browser]
    point = page_module.tap_text(device, browser.package, browser.engine, args.text, browser.top_bar)
    if point is None:
        raise SystemExit(f"No visible element labelled {args.text!r}.")
    print(f"tapped {args.text!r} at {point[0]},{point[1]}")


def cmd_calibrate(device: Device, args: argparse.Namespace) -> None:
    """Checks where the harness places the page against a calibration tap."""
    browser = load_browsers()[args.browser]
    nodes = ui.parse(device.ui_dump(), everything=True)
    origin = page_module.page_origin(nodes, browser.top_bar)
    content = ui.content_bounds(nodes)
    if content is None:
        raise SystemExit("Could not find the browser's web content view on screen.")
    center = ((content[0] + content[2]) // 2, (content[1] + content[3]) // 2)
    with page_module.visible_page(device, browser.package, browser.engine) as handle:
        mapping = page_module.calibrate(device, handle, center)
    print(f"placed from the screen: {origin}")
    print(f"calibration tap:        ({round(mapping.origin_x)}, {round(mapping.origin_y)})")


def cmd_run(device: Device, args: argparse.Namespace) -> None:
    browsers = load_browsers()
    mode = "keyboard" if args.keyboard else "autofill"
    sites = load_sites(HARNESS_DIR / "sites.toml")
    if args.sites:
        wanted = args.sites.split(",")
        unknown = set(wanted) - {s.id for s in sites}
        if unknown:
            raise SystemExit(f"Unknown sites: {', '.join(sorted(unknown))}")
        sites = [s for s in sites if s.id in wanted]
        other = [s.id for s in sites if not s.runs_in(mode)]
        if other:
            raise SystemExit(f"Not tested in the {mode} mode: {', '.join(other)}")
    sites = [s for s in sites if s.runs_in(mode)]
    installed = {
        key: b for key, b in browsers.items() if device.package_version(b.package) is not None
    }
    chosen = args.browsers.split(",") if args.browsers else sorted(installed)
    missing = [b for b in chosen if b not in installed]
    if missing:
        raise SystemExit(f"Not installed on {device.serial}: {', '.join(missing)}")

    run_dir = runner.new_run_dir(BUILD_DIR, device.serial)
    meta = {
        "device": device.serial,
        "app": args.app,
        "appVersion": device.package_version(args.app),
        "browsers": {key: device.package_version(installed[key].package) for key in chosen},
        "started": run_dir.name,
        "mode": mode,
        "repeat": args.repeat,
        "evidence": args.evidence,
        "fillDelayMs": args.fill_delay,
        "settleSeconds": args.settle,
    }
    (run_dir / "run.json").write_text(json.dumps(meta, indent=1))
    print(f"run: {run_dir}")
    results = []
    serving = fixtures.serve(device) if fixtures.needs_fixtures([s.url for s in sites]) else nullcontext()
    keyguard.verbose_autofill_log(device, args.evidence)
    try:
        with serving:
            for key in chosen:
                browser = installed[key]
                for repeat in range(args.repeat):
                    for site in sites:
                        if args.fill_delay is not None:
                            # Set per case: the switch lives in the app's memory only.
                            keyguard.set_fill_delay(device, args.app, args.fill_delay)
                        name = site.id if args.repeat == 1 else f"{site.id}~{repeat:03}"
                        result = runner.run_case(
                            device, browser, site, browsers, run_dir / key / name,
                            repeat=repeat, evidence=args.evidence, settle=args.settle,
                            keyboard_app=args.app if args.keyboard else None,
                        )
                        results.append(result)
                        print(f"{key:8} {name:20} {result.verdict:16} {result.detail}"[:160], flush=True)
    finally:
        keyguard.verbose_autofill_log(device, False)
        if args.fill_delay is not None:
            keyguard.set_fill_delay(device, args.app, 0)
        (run_dir / "results.json").write_text(json.dumps([asdict(r) for r in results], indent=1))


def cmd_prepare(device: Device, args: argparse.Namespace) -> None:
    sites = load_sites(HARNESS_DIR / "sites.toml")
    keyguard.keep_screen_on(device)
    # The unlock screen needs a keyboard that types; Keyguard's only fills.
    keyboard.use(device, args.app, keyboard.GBOARD)
    print(f"vault: {keyguard.ensure_unlocked(device, args.app)}")
    keyguard.set_autofill_service(device, args.app)
    print(keyguard.seed(device, args.app, seed_entries(sites)))


def cmd_report(device: Device | None, args: argparse.Namespace) -> None:
    """Verdict counts of a run and a line per case that did not pass."""
    run_dir = Path(args.run) if args.run else BUILD_DIR / "runs" / "current"
    cases = sorted(run_dir.glob("*/*/case.json"))
    if not cases:
        raise SystemExit(f"No cases in {run_dir}")
    results = [dict(json.loads(p.read_text()), case_dir=str(p.parent)) for p in cases]
    order = list(runner.VERDICTS)
    counts: dict[str, int] = {}
    for r in results:
        counts[r["verdict"]] = counts.get(r["verdict"], 0) + 1
    print(f"run: {run_dir.resolve()}")
    meta = run_dir / "run.json"
    if meta.is_file():
        print(f"mode: {json.loads(meta.read_text()).get('mode', 'autofill')}")
    print(", ".join(f"{v} {counts[v]}" for v in order if v in counts))
    _report_first_focus(results)
    for r in sorted(results, key=lambda r: (r["browser"], order.index(r["verdict"]), r["site"])):
        if r["verdict"] == "PASS" and not r["detail"]:
            continue
        site = r['site'] + (f"~{r['repeat']:03}" if r.get('repeat') else "")
        line = f"{r['browser']:8} {site:22} {r['verdict']:16} {r['detail']}"
        if r.get("page_text"):
            line += f" | {r['page_text'][:80]}"
        print(line[:200])


def _report_first_focus(results: list[dict]) -> None:
    """How often Keyguard's suggestion missed the first focus, and how long Keyguard
    took to answer in each group."""
    groups: dict[str, list[dict]] = {"shown": [], "missed": []}
    for r in results:
        if r.get("first_focus") in groups:
            groups[r["first_focus"]].append(r)
    total = len(groups["shown"]) + len(groups["missed"])
    if not total:
        return
    missed = len(groups["missed"])
    print(f"first focus: missed {missed} of {total} ({100 * missed / total:.1f}%)")
    for name, rs in groups.items():
        # The first answered request of the case is the one the first focus waited for.
        times = sorted(
            first["totalMs"] for r in rs
            if (first := next((p for p in r["probe"] if p.get("outcome") == "response"), None))
            and "totalMs" in first
        )
        if times:
            median = times[len(times) // 2]
            print(f"  {name:6} answer ms: median {median}, max {times[-1]}, n {len(times)}")
    for r in groups["missed"]:
        log = Path(r["case_dir"]) / "logcat.txt"
        if log.is_file():
            steps = evidence.summary(log.read_text()).split(" ")
            print(f"  missed {Path(r['case_dir']).name}: {' '.join(steps[:FIRST_FOCUS_STEPS])}")


def cmd_use_service(device: Device, args: argparse.Namespace) -> None:
    if args.service == "control":
        keyguard.use_control_service(device)
    else:
        keyguard.set_autofill_service(device, args.app)
    print(f"autofill service: {keyguard.current_autofill_service(device)}")


def cmd_use_keyboard(device: Device, args: argparse.Namespace) -> None:
    keyboard.use(device, args.app, args.keyboard)
    print(f"keyboard: {keyboard.current(device)}")


def cmd_timeline(device: Device | None, args: argparse.Namespace) -> None:
    """The system's fill steps of an evidence case, in milliseconds from the fill request."""
    log = Path(args.case) / "logcat.txt"
    if not log.is_file():
        raise SystemExit(f"No logcat.txt in {args.case}; run with --evidence.")
    for ms, name in evidence.timeline(log.read_text()):
        print(f"{ms:>7} {name}")


def cmd_probe(device: Device, args: argparse.Namespace) -> None:
    if args.clear:
        keyguard.clear_log(device)
        print("cleared")
        return
    for record in keyguard.probe_lines(device):
        print(json.dumps(record))


def cmd_autofill_state(device: Device, args: argparse.Namespace) -> None:
    print(device.shell("dumpsys autofill"))


def build_parser() -> argparse.ArgumentParser:
    parser = argparse.ArgumentParser(prog="run_autofill_sites.py", description=__doc__)
    parser.add_argument("--device", help="adb serial, e.g. emulator-5590; every command but `report` needs it")
    sub = parser.add_subparsers(dest="command", required=True)

    p = sub.add_parser("observe", help="screenshot and numbered element list")
    p.add_argument("--no-screenshot", action="store_true")
    p.set_defaults(func=cmd_observe)

    p = sub.add_parser("tap", help="tap element <n> of the last observe, or <x>,<y>")
    p.add_argument("target")
    p.set_defaults(func=cmd_tap)

    p = sub.add_parser("type", help="type ASCII text into the focused field")
    p.add_argument("text")
    p.set_defaults(func=cmd_type)

    p = sub.add_parser("key", help="press back, enter, tab, home, escape, del or a KEYCODE_*")
    p.add_argument("name")
    p.set_defaults(func=cmd_key)

    p = sub.add_parser("scroll", help="scroll the page")
    p.add_argument("direction", choices=["up", "down"])
    p.set_defaults(func=cmd_scroll)

    p = sub.add_parser("open", help="open a URL in a browser")
    p.add_argument("browser", choices=sorted(load_browsers()))
    p.add_argument("url")
    p.set_defaults(func=cmd_open)

    p = sub.add_parser("open-site", help="open a site of sites.toml in a browser")
    p.add_argument("browser", choices=sorted(load_browsers()))
    p.add_argument("site")
    p.set_defaults(func=cmd_open_site)

    p = sub.add_parser("fields", help="text fields of the visible page, with their values")
    p.add_argument("browser", choices=sorted(load_browsers()))
    p.add_argument("--json", action="store_true")
    p.set_defaults(func=cmd_fields)

    p = sub.add_parser("tap-field", help="tap field <n> of `fields`, located from the page itself")
    p.add_argument("browser", choices=sorted(load_browsers()))
    p.add_argument("index", type=int)
    p.set_defaults(func=cmd_tap_field)

    p = sub.add_parser("evaluate", help="evaluate a JavaScript expression in the visible page, print it as JSON")
    p.add_argument("browser", choices=sorted(load_browsers()))
    p.add_argument("expression")
    p.set_defaults(func=cmd_evaluate)

    p = sub.add_parser("tap-text", help="tap the page element labelled <text>, as a saved step does")
    p.add_argument("browser", choices=sorted(load_browsers()))
    p.add_argument("text")
    p.set_defaults(func=cmd_tap_text)

    p = sub.add_parser(
        "calibrate",
        help="compare where the page is placed with a calibration tap; the page sees the tap, "
        "so use a page without click handlers",
    )
    p.add_argument("browser", choices=sorted(load_browsers()))
    p.set_defaults(func=cmd_calibrate)

    p = sub.add_parser(
        "prepare",
        help="create or unlock the vault, add the sites' logins, make Keyguard the autofill service",
    )
    p.add_argument("--app", default=keyguard.DEFAULT_PACKAGE)
    p.set_defaults(func=cmd_prepare)

    p = sub.add_parser("run", help="run the cases without an agent and print a verdict per case")
    p.add_argument("--browsers", help="comma-separated ids; default: every installed browser")
    p.add_argument("--sites", help="comma-separated ids; default: every site")
    p.add_argument("--app", default=keyguard.DEFAULT_PACKAGE)
    p.add_argument("--repeat", type=int, default=1, help="run every case this many times")
    p.add_argument(
        "--evidence", action="store_true",
        help="keep the system's autofill log, its state after the tap, and timed screenshots",
    )
    p.add_argument(
        "--fill-delay", type=int, metavar="MS",
        help="hold every fill answer of the debug app back by MS milliseconds",
    )
    p.add_argument(
        "--settle", type=float, default=runner.SETTLE_SECONDS, metavar="SECONDS",
        help="wait this long for the suggestion after a tap, and for the fill after picking it",
    )
    p.add_argument(
        "--keyboard", action="store_true",
        help="fill with Keyguard's keyboard instead of the autofill suggestion",
    )
    p.set_defaults(func=cmd_run)

    p = sub.add_parser("report", help="verdict counts of a run and the cases that did not pass")
    p.add_argument("run", nargs="?", help="a run folder; default: the latest")
    p.set_defaults(func=cmd_report)

    p = sub.add_parser(
        "use-service",
        help="make Keyguard or the control service (integration/autofillControlService) the autofill service",
    )
    p.add_argument("service", choices=["keyguard", "control"])
    p.add_argument("--app", default=keyguard.DEFAULT_PACKAGE)
    p.set_defaults(func=cmd_use_service)

    p = sub.add_parser("use-keyboard", help="make Keyguard's keyboard or Gboard the current keyboard")
    p.add_argument("keyboard", choices=[keyboard.KEYGUARD, keyboard.GBOARD])
    p.add_argument("--app", default=keyguard.DEFAULT_PACKAGE)
    p.set_defaults(func=cmd_use_keyboard)

    p = sub.add_parser("timeline", help="the system's fill steps of an evidence case")
    p.add_argument("case", help="a case folder of a run with --evidence")
    p.set_defaults(func=cmd_timeline)

    p = sub.add_parser("probe", help="Keyguard's fill decisions since the log was cleared")
    p.add_argument("--clear", action="store_true", help="clear the log instead")
    p.set_defaults(func=cmd_probe)

    p = sub.add_parser("autofill-state", help="the system's autofill state (dumpsys autofill)")
    p.set_defaults(func=cmd_autofill_state)

    return parser


def main(argv: list[str] | None = None) -> int:
    parser = build_parser()
    args = parser.parse_args(argv)
    if args.device is None and args.command not in ("report", "timeline"):
        parser.error("--device is required")
    device = Device(args.device) if args.device else None
    try:
        args.func(device, args)
    except (AdbError, CdpError, RdpError, PageError, KeyguardError) as e:
        print(f"error: {e}", file=sys.stderr)
        return 1
    return 0

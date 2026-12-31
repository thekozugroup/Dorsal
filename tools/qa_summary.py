"""Check saved Gradle JUnit XML against Dorsal's source tests. Never runs a task."""

import argparse
from collections import Counter, defaultdict
from pathlib import Path
import re
import sys
import xml.etree.ElementTree as ET


APP = Path(__file__).resolve().parents[1] / "app"
GROUPS = {
    "Design": "GroupLayout Launcher Light LightRender Markdown QrPreview TaskUi wire.Display",
    "UX": "AccessibleControls AssistantDraftUi ForgeJourney ModelPicker PastChatsUi PrivateServerUi ProviderJourney Ui Updates UsbUi",
    "Capability": ("ActionApproval ApkInstall BridgeProtocol CardFiles Catalog ForgeDraft ForgeRevision ForgeStudio "
                   "GitHubUpdates Health History PocketForge Preferences Report TvRemotes "
                   "NfcTransport agent.ChatImage agent.ChatStreaming agent.Endpoint agent.ForgeProvider "
                   "agent.ModelDiscovery agent.PhoneAgent agent.RemotePlanner agent.PrivateEndpoint "
                   "agent.UnsupportedPrompt agent.conversation.ConversationClient "
                   "device.DeviceRpc payload.Payloads"),
    "Bluetooth": "ForgeTransfer GattHandshake LinkModel MomentumDiscovery Momentum RpcSession wire.Wire",
    "USB": "UsbHost UsbLink UsbPort",
    "Performance engineering": "LocalTiming MotionPreference",
}
GROUP = {f"dev.dorsal.{name}Test": group for group, names in GROUPS.items() for name in names.split()}
TEST = r"(?m)^[ \t]*@(?:org\.junit\.)?Test\b"


def versions(text):
    sdk = re.search(r"\bsdk\s*=\s*\[([\d,\s]+)\]", text)
    return re.findall(r"\d+", sdk[1]) if sdk else []


def inventory(src):
    """One JUnit class per file. Robolectric can run a method on several SDKs."""
    suites = {}
    for variant in ("test", "testDebug", "testDorsal", "testDorsalDebug"):
        for path in sorted((src / variant).rglob("*")):
            if path.suffix not in (".kt", ".java"):
                continue
            text = path.read_text(encoding="utf-8")
            if not path.stem.endswith("Test") and not re.search(TEST, text):
                continue
            package = re.search(r"(?m)^package\s+([\w.]+)", text)
            cls = re.search(r"\bclass\s+" + re.escape(path.stem) + r"\b", text)
            methods = re.findall(TEST + r"([^{}]*?)\b(?:fun|void)\s+(\w+)\s*\(", text)
            if not (package and cls and methods) or len(methods) != len(re.findall(TEST, text)):
                raise ValueError(f"Unrecognized test declarations in {path.name}")
            suite = f"{package[1]}.{path.stem}"
            if suite in suites:
                raise ValueError(f"Duplicate source suite {suite}")
            defaults = versions(text[:cls.start()])
            expected, aliases = set(), {}
            for annotations, name in methods:
                sdks = versions(annotations) or defaults
                cases = [f"{name}[{sdk}]" for sdk in sdks] or [name]
                if name in aliases or len(cases) != len(set(cases)):
                    raise ValueError(f"Duplicate source case {suite}.{name}")
                # Robolectric normally omits the suffix on the last SDK variant.
                aliases[name] = cases[-1]
                expected.update(cases)
            suites[suite] = expected, aliases
    return suites


def check_suite(name, reports, expected, aliases):
    if len(reports) != 1:
        return 0, "duplicate suite" if reports else "missing suite"
    xml = reports[0]
    rows = xml.findall("testcase")
    if not rows:
        return 0, "empty suite"
    seen, outcomes = Counter(), Counter()
    passed = set()
    for row in rows:
        case = row.get("name", "")
        case = aliases.get(case, case)
        seen[case] += 1
        failures = [child.tag for child in row if child.tag in ("failure", "error", "skipped")]
        outcomes.update(failures)
        if not failures and row.get("classname") == name:
            passed.add(case)
    counts = dict(tests=len(rows), failures=outcomes["failure"],
                  errors=outcomes["error"], skipped=outcomes["skipped"])
    if any(xml.get(key) != str(value) for key, value in counts.items()):
        return 0, "inconsistent XML counts"
    issues = [f"{tag} × {n}" for tag, n in outcomes.items()]
    if expected - seen.keys():
        issues.append(f"{len(expected - seen.keys())} missing or filtered")
    if seen.keys() - expected or any(row.get("classname") != name for row in rows):
        issues.append("unexpected case")
    if any(n > 1 for n in seen.values()):
        issues.append("duplicate case")
    return sum(seen[case] == 1 for case in passed & expected), ", ".join(issues)


def report(src, results):
    suites = inventory(src)
    reports = defaultdict(list)
    issues = []
    for path in sorted(results.glob("*.xml")):
        try:
            root = ET.parse(path).getroot()
        except ET.ParseError:
            issues.append(f"Invalid XML in {path.name}")
            continue
        name = root.get("name")
        if root.tag != "testsuite" or name not in suites:
            issues.append(f"Unexpected suite in {path.name}")
        else:
            reports[name].append(root)

    passed, required, incomplete = Counter(), Counter(), set()
    for name, (expected, aliases) in suites.items():
        group = GROUP.get(name, "Unclassified")
        score, problem = check_suite(name, reports[name], expected, aliases)
        if group == "Unclassified":
            problem = "assign a group. " + problem
        passed[group] += score
        required[group] += len(expected)
        if problem:
            issues.append(f"{name}  {problem}")
            incomplete.add(group)
    lines = ["Scripted tests passed / required"]
    for group in dict.fromkeys([*GROUPS, *required]):
        ok, total = passed[group], required[group]
        if not total:
            issues.append(f"No source tests for {group}")
        rate = f"{100 * ok / total:.1f}%" if total and ok < total else ""
        status = f"{rate} INCOMPLETE".strip() if not total or group in incomplete else "100.0%"
        lines.append(f"{group:<25} {ok:>3}/{total:<3}  {status}")
    status = "INCOMPLETE" if issues else "COMPLETE"
    lines.append(f"{status}  {sum(passed.values())}/{sum(required.values())} across {len(suites)} source suites")
    return "\n".join(lines + issues), not issues


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--results", type=Path, default=APP / "build/test-results/testDorsalDebugUnitTest")
    try:
        text, complete = report(APP / "src", parser.parse_args().results)
    except (OSError, ValueError) as error:
        print(f"INCOMPLETE  {error}", file=sys.stderr)
        return 1
    print(text)
    return 0 if complete else 1


if __name__ == "__main__":
    sys.exit(main())

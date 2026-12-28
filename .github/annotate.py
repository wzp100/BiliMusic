"""Mirror a native tool's output and show actionable errors on the GitHub check."""
import collections
import re
import subprocess
import sys
import xml.etree.ElementTree as ET
from pathlib import Path


def preview(line):
    line = re.sub(r"\x1b\[[0-9;]*m", "", line.strip())
    if re.search(r"(?i)password|token\b|authorization:|cookie:|keystore|private key", line):
        return ""
    return re.sub(r"https?://\S+", "[URL]", line)[:650]


def test_failures():
    """Surface failed assertions when a build tool only prints a source line."""
    patterns = (
        "build/results/windows-*/*.trx",
        "platforms/android/app/build/test-results/testDebugUnitTest/TEST-*.xml",
        "platforms/android/app/build/outputs/androidTest-results/connected/**/TEST-*.xml",
    )
    for pattern in patterns:
        for path in Path().glob(pattern):
            try:
                root = ET.parse(path).getroot()
            except (OSError, ET.ParseError):
                continue
            for case in root.iter():
                if case.tag.endswith("}UnitTestResult") or case.tag == "UnitTestResult":
                    if case.get("outcome") != "Failed":
                        continue
                    name = case.get("testName", "")
                    error = case.find(".//{*}Message")
                elif case.tag == "testcase":
                    name = case.get("name", "")
                    error = case.find("failure")
                    if error is None:
                        error = case.find("error")
                else:
                    continue
                if error is not None:
                    message = error.get("message") or error.text or ""
                    yield preview(f"{name}: {message.strip().splitlines()[0] if message.strip() else 'failed'}")


def run(args):
    tail = collections.deque(maxlen=12)
    details = []
    xctest = {}
    process = subprocess.Popen(args, stdout=subprocess.PIPE, stderr=subprocess.STDOUT)
    remaining = 0
    for raw in process.stdout:
        sys.stdout.buffer.write(raw)
        sys.stdout.buffer.flush()
        line = preview(raw.decode("utf-8", "replace"))
        if not line:
            continue
        if "DebuggerVersionStore" in line or "IDELaunchParametersSnapshot" in line:
            continue
        # Keep the scenario and location, never the input or fixture contents.
        match = re.search(r"\b(test_bm_\w+)\b", line)
        if match and (": error:" in line or ("Test Case " in line and " failed" in line)):
            step = re.search(r"\bstep \d+\b", line)
            source = re.search(r"\b\w+\.swift:\d+", line)
            reason = next((word for word in ("timeout", "hittable", "clickable", "scroll", "failed to find", "multiple matches")
                           if word in line.lower()), "failed")
            message = " ".join([match[1], *(m[0] for m in (step, source) if m), reason])
            xctest.setdefault(match[1], message)
            continue
        tail.append(line)
        if len(details) >= 30:
            continue
        if re.search(r"(?i)\berror\b|^error\[|^e: |^fatal:|panicked at| FAILED$|^exception |what went wrong|assertion failed", line):
            remaining = 5
        if remaining:
            details.append(line)
            remaining -= 1
    code = process.wait()
    if code:
        failures = list(test_failures()) if "test" in args else []
        context = "\n".join(dict.fromkeys(list(xctest.values()) + failures[:20] + details + list(tail)))[:7500]
        escaped = context.replace("%", "%25").replace("\r", "%0D").replace("\n", "%0A")
        print(f"::error title=Native verification failed::{escaped}")
    return code


if __name__ == "__main__":
    sys.exit(run(sys.argv[1:]))

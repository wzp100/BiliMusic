"""Mirror a native tool's output and show actionable errors on the GitHub check."""
import collections
import re
import subprocess
import sys


def preview(line):
    line = re.sub(r"\x1b\[[0-9;]*m", "", line.strip())
    if re.search(r"(?i)password|token\b|authorization:|cookie:|keystore|private key", line):
        return ""
    return re.sub(r"https?://\S+", "[URL]", line)[:650]


def run(args):
    tail = collections.deque(maxlen=12)
    details = []
    process = subprocess.Popen(args, stdout=subprocess.PIPE, stderr=subprocess.STDOUT)
    remaining = 0
    for raw in process.stdout:
        sys.stdout.buffer.write(raw)
        sys.stdout.buffer.flush()
        line = preview(raw.decode("utf-8", "replace"))
        if not line:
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
        context = "\n".join(details + list(tail))[:7500]
        escaped = context.replace("%", "%25").replace("\r", "%0D").replace("\n", "%0A")
        print(f"::error title=Native verification failed::{escaped}")
    return code


if __name__ == "__main__":
    sys.exit(run(sys.argv[1:]))

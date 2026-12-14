"""Paths and settings of the harness. Nothing here is specific to one computer user.

The software that is grown lives in its own git repository (the workspace). All run data goes to run/.
Both are in .gitignore.
"""
import os
import sys
from pathlib import Path

ROOT = Path(__file__).resolve().parent.parent
HARNESS = ROOT / "harness"
REWARDS = ROOT / "rewards"
INFRA = ROOT / "infra"
WORKSPACE = Path(os.environ.get("SYNC_WORKSPACE", ROOT / "workspace")).resolve()
RUN = Path(os.environ.get("SYNC_RUN", ROOT / "run")).resolve()
BIN = RUN / "bin"
VERIFIER_SRC = ROOT / "verifier" / "src"
VERIFIER = RUN / "verifier"                      # classes/ and lib/
SMOKE = RUN / "smoke"                            # the health check of the servers
SCRATCH = Path(os.environ.get("SYNC_SCRATCH", "/private/tmp/reward-grown-sync"))
AGENT_TMP = SCRATCH / "tmp"                      # the only temp folder that sandboxed code can write
SNAPSHOTS = SCRATCH / "snapshots"                # copies of the workspace for measurements
JAVA_HOME = os.environ.get("JAVA_HOME") or "/opt/homebrew/opt/openjdk@17"
MODEL = os.environ.get("SYNC_MODEL", "claude-haiku-5-5")
EFFORT = os.environ.get("SYNC_EFFORT", "xhigh")
PY = sys.executable
FROZEN = ["SPEC.md", "pom.xml"]
# the only local ports that sandboxed code can connect to: the servers of the experiment
PORTS = [4222, 8091, 8092, 8093, 8094, 8095, 8096, 8097, 9123, 11207, 11210, 11280, 19092, 55432]

sys.path.insert(0, str(REWARDS))                 # for "import rlab"

#!/usr/bin/env python3
"""Makes everything that a run needs. Safe to run again.

  python harness/prepare.py            workspace from the program in this repository
  python harness/prepare.py --empty    workspace with SPEC.md and pom.xml only (grow from nothing)
"""
import argparse
import json
import os
import shutil
import subprocess

import agent
import config
import sandbox

GIT = ["git", "-c", "user.name=reward-loop", "-c", "user.email=noreply@localhost", "-c", "core.hooksPath=/dev/null"]


def sh(cmd, **kw):
    print("  $", " ".join(str(c) for c in cmd)[:150])
    subprocess.run([str(c) for c in cmd], check=True, **kw)


def workspace(empty):
    ws = config.WORKSPACE
    if (ws / ".git").exists():
        print("workspace exists:", ws)
        return
    ws.mkdir(parents=True, exist_ok=True)
    for name in ["SPEC.md", "pom.xml"]:
        shutil.copy(config.ROOT / name, ws / name)
    (ws / ".gitignore").write_text("target/\n.claude/\n")
    if not empty:
        shutil.copytree(config.ROOT / "src", ws / "src", dirs_exist_ok=True)
    sh(GIT + ["-C", ws, "init", "-q"])
    sh(GIT + ["-C", ws, "add", "-A"])
    sh(GIT + ["-C", ws, "commit", "-q", "-m", "start state"])


def libraries():
    """Downloads the libraries and Maven plugins (the first run needs the network; later runs are offline).

    It builds a two-class dummy project with the same pom.xml, so that no code of an agent runs outside the sandbox.
    """
    dummy = config.RUN / "warmup"
    shutil.rmtree(dummy, ignore_errors=True)
    main_dir = dummy / "src" / "main" / "java" / "dev" / "rewardlab" / "syncsoftware"
    test_dir = dummy / "src" / "test" / "java" / "dev" / "rewardlab" / "syncsoftware"
    main_dir.mkdir(parents=True)
    test_dir.mkdir(parents=True)
    shutil.copy(config.ROOT / "pom.xml", dummy / "pom.xml")
    (main_dir / "Warm.java").write_text("package dev.rewardlab.syncsoftware;\n"
                                        "public class Warm { public int one() { return 1; } }\n")
    (test_dir / "WarmTest.java").write_text(
        "package dev.rewardlab.syncsoftware;\n"
        "import org.junit.jupiter.api.Test;\nimport static org.junit.jupiter.api.Assertions.assertEquals;\n"
        "class WarmTest { @Test void one() { assertEquals(1, new Warm().one()); } }\n")
    env = dict(os.environ, JAVA_HOME=config.JAVA_HOME)
    sh(["mvn", "-B", "-q", "package", "org.pitest:pitest-maven:mutationCoverage"], cwd=dummy, env=env)
    shutil.copytree(dummy / "target" / "lib", config.VERIFIER / "lib", dirs_exist_ok=True)


def java():
    lib = f"{config.VERIFIER / 'lib'}/*"
    classes = config.VERIFIER / "classes"
    shutil.rmtree(classes, ignore_errors=True)
    classes.mkdir(parents=True)
    javac = os.path.join(config.JAVA_HOME, "bin", "javac")
    sh([javac, "-nowarn", "-d", classes, "-cp", lib, *sorted(config.VERIFIER_SRC.rglob("*.java"))])
    config.SMOKE.mkdir(parents=True, exist_ok=True)
    shutil.copytree(config.VERIFIER / "lib", config.SMOKE / "lib", dirs_exist_ok=True)
    sh([javac, "-nowarn", "-d", config.SMOKE, "-cp", lib, config.INFRA / "Smoke.java"])


def files():
    config.RUN.mkdir(parents=True, exist_ok=True)
    config.BIN.mkdir(exist_ok=True)
    config.AGENT_TMP.mkdir(parents=True, exist_ok=True)
    config.SNAPSHOTS.mkdir(parents=True, exist_ok=True)
    for kind in ("agent", "verify", "pit"):
        (config.RUN / f"{kind}.sb").write_text(sandbox.profile(kind))
    wrappers = {
        "ss-mvn": f'export JAVA_HOME="{config.JAVA_HOME}"\n'
                  f'export JAVA_TOOL_OPTIONS="-Djava.net.preferIPv4Stack=true -Djava.io.tmpdir={config.AGENT_TMP} -XX:-UsePerfData"\n'
                  f'exec /usr/bin/sandbox-exec -f "{config.RUN}/agent.sb" mvn -o -Dss.agent=1 "$@"\n',
        "ss-verify": f'exec "{config.PY}" "{config.HARNESS}/agent.py" verify "{config.WORKSPACE}"\n',
        "ss-quality": f'exec "{config.PY}" "{config.HARNESS}/agent.py" quality "{config.WORKSPACE}"\n',
    }
    for name, body in wrappers.items():
        path = config.BIN / name
        path.write_text("#!/bin/sh\n" + body)
        path.chmod(0o755)
    ws = str(config.WORKSPACE)
    deny = [f"Read(//{str(p).lstrip('/')}/**)" for p in (config.RUN, config.HARNESS, config.ROOT / "verifier", config.ROOT / "data")]
    deny += [f"Read(//{os.path.expanduser('~').lstrip('/')}/.ssh/**)"]
    deny += [f"Edit(//{ws.lstrip('/')}/{p})" for p in ("pom.xml", "SPEC.md", ".claude/**", ".git/**")]
    (config.RUN / "loop-settings.json").write_text(json.dumps({"permissions": {"deny": deny}}, indent=1))
    (config.RUN / "frozen.sha256").write_text(agent.digest(ws, config.FROZEN))
    (config.WORKSPACE / ".claude").mkdir(exist_ok=True)
    shutil.copy(config.RUN / "loop-settings.json", config.WORKSPACE / ".claude" / "settings.json")


def main():
    ap = argparse.ArgumentParser()
    ap.add_argument("--empty", action="store_true")
    a = ap.parse_args()
    for tool in ("git", "mvn", "docker", "claude"):
        if not shutil.which(tool):
            print(f"warning: {tool} is not on PATH")
    workspace(a.empty)
    libraries()
    java()
    files()
    print(f"ready. workspace: {config.WORKSPACE}\nrun data: {config.RUN}\n"
          f"next: ./infra/up.sh   then: python harness/loop.py --hours 8")


if __name__ == "__main__":
    main()

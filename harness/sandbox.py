"""macOS Seatbelt profiles for all code that the agent writes (used with /usr/bin/sandbox-exec).

Three profiles:
  agent   the build and the tests: only the experiment servers on this computer
  verify  the hidden verifier and the program under test: the same, and it can read the verifier
  pit     mutation testing: PIT needs random local ports, so all local ports are open (still no internet)

What we learned by test on macOS 26: a rule that denies one port does not reliably override a wildcard,
so the profiles use an allow list of exact ports. A list of thousands of ports takes a minute to load.
Java needs -Djava.net.preferIPv4Stack=true. Mockito needs the Java attach socket.
"""
import os

import config

HOME = os.path.expanduser("~")

ATTACH = r'''(allow file-write* (regex #"/\.java_pid[0-9]+(\.tmp)?$") (regex #"/\.attach_pid[0-9]+$"))
(allow network-bind (local unix-socket (path-regex #"/\.java_pid[0-9]+(\.tmp)?$")))
(allow network-inbound (local unix-socket (path-regex #"/\.java_pid[0-9]+(\.tmp)?$")))
(allow network-outbound (remote unix-socket (path-regex #"/\.java_pid[0-9]+(\.tmp)?$")))
'''


def profile(kind):
    ws, scratch = config.WORKSPACE, config.SCRATCH.resolve()
    if kind == "pit":
        network = ('(allow network-bind (local ip "*:*"))\n(allow network-inbound (local ip "localhost:*"))\n'
                   '(allow network-outbound (remote tcp "localhost:*"))\n')
    else:
        network = "".join(f'(allow network-outbound (remote tcp "localhost:{p}"))\n' for p in config.PORTS)
    readable = [f'(subpath "{HOME}/.m2")', f'(subpath "{ws}")', f'(literal "{HOME}")']
    if kind == "verify":
        readable.append(f'(subpath "{config.VERIFIER}")')
    return f'''(version 1)
(allow default)
;; network
(deny network*)
{network};; writes: the workspace (not its git, settings, spec and pom) and private temp folders
(deny file-write*)
(allow file-write* (subpath "{ws}") (subpath "{scratch}") (literal "/dev/null") (literal "/dev/tty") (literal "/dev/dtracehelper") (subpath "/dev/fd"))
(deny file-write* (subpath "{ws}/.git") (subpath "{ws}/.claude") (literal "{ws}/SPEC.md") (literal "{ws}/pom.xml"))
;; reads: nothing from the home folder except the Maven cache and the workspace
(deny file-read-data (subpath "{HOME}"))
(allow file-read-data {" ".join(readable)})
;; no signals to other processes, no app launch
(deny signal)
(allow signal (target same-sandbox))
(deny lsopen)
(deny appleevent-send)
;; the Java attach mechanism (Mockito attaches an agent to its own JVM)
{ATTACH}'''

# reward-grown-sync

One program, one YAML file, four systems: it moves events between **Kafka, NATS JetStream, Postgres and Couchbase**.

A small model (Claude Haiku 5.5) grew it in one night. There is no reference implementation: nobody wrote this program
first. The prompt gave one design hint (4 source parts and 6 sink parts, not 24 special cases). A hidden verifier and a
set of deterministic rewards decided which changes stayed.

The idea that this repository tests: **the engineer writes down what "good" looks like as checks that an agent cannot
argue with, and the agent does the rest.**

![Hidden verifier: checks that fail](charts/verifier.png)

## Result

Measured on 14 December 2026 on the final program of the run.

| What | Value |
|---|---|
| Hidden verifier, feedback set | **270 of 270** checks, 12 of 12 source → sink combinations |
| Hidden verifier, held-out set (never shown to the model) | **529 of 529** checks, 24 of 24 combinations |
| Tests that the model wrote | 346, none fails |
| Bytecode coverage | 99.7 % |
| Mutation score (unit tests) | 98.8 % (7 of 563 mutants survive) |
| Main code | 1,386 statements and declarations, 62 classes |
| Other code rewards | 0, except `naming` 1 and `loud_failures` 1 |
| Keep-or-revert loop | 28 completed iterations: 19 kept, 9 removed |
| Model cost of the loop | $6.14, as Claude Code reported it (the cost of the first run was not recorded) |

## What the program must do

[`SPEC.md`](SPEC.md) is the contract. In short: 4 sources (Kafka topic, NATS stream, Postgres outbox table, Couchbase
feed) × 6 sinks (Kafka, NATS, Postgres append, Postgres apply, Couchbase append, Couchbase apply), with filter, new
key, field map, dead-letter queue, retry and statistics. **Nothing is lost, nothing is done twice, and the sequence
stays correct, also when the process is killed with `kill -9` at any moment.**

## How it works

```
                       ┌──────────────── a new Haiku session, in a sandbox ───────────────┐
                       │ reads the failing check names, surviving mutants and code items  │
                       │ makes ONE change                                                │
                       └───────────────────────────────┬─────────────────────────────────┘
                                                       ▼
     hidden verifier (real servers, real process)  +  tests (coverage, mutation)  +  code rewards (syntax tree)
                                                       │
                        no check that passed fails now, and the score went down?
                                   yes: git commit                no: revert
```

1. **First run.** One long session wrote the program from `SPEC.md` ([the prompt](data/first-run-prompt.md)). A stop
   hook did not let it stop while checks failed.
2. **Loop.** A new session for each iteration, so the context never fills. The harness keeps a change only if the
   measurement is better. Removed attempts stay in git.

### The three kinds of reward

**Behaviour: a black-box verifier** ([`verifier/`](verifier/)). It writes events into real servers, starts the program
as a real process, kills it, starts it again and reads the real sinks. It checks delivery, filter and map, no
duplicates, sequence, latency, the dead-letter queue, crashes (up to 10 `kill -9` while the program works, with 1,800
events), a shared feed, a late database commit, a ring through all four systems, and the configuration errors. There
are two sets. The model sees the check names of the feedback set. It never sees the held-out set.

**Tests:** bytecode coverage (JaCoCo) and mutation score (PIT).

**Code: deterministic rewards on the syntax tree** ([`rewards/`](rewards/), tree-sitter, no build, about 1 second for
900 files). Each one is a loss: lower is better.

| Reward | What it counts |
|---|---|
| `size` | statements and declarations (not lines, so layout tricks do not help) |
| `class_count` | classes |
| `cyclomatic`, `cognitive` | complexity above 10 / 15 for each method |
| `class_complexity`, `god_class` | classes that do too much (PMD thresholds) |
| `readability` | deep nesting, long lines and conditions, many parameters, confusing constructs |
| `naming` | names that lie (`isX` that returns no boolean), unclear names |
| `loud_failures` | each failure branch must throw, recover, hand the error on, or log it with the exception and count it |
| `duplication` | statements in blocks that are copies (names and values removed) |
| `vendor_mixing` | a file that uses the client library of two systems |
| `package_structure` | flat folders, one-file folders, mixed folders, dependency cycles |
| `resource_leaks`, `unbounded_state`, `randomness` | JDBC resources outside try-with-resources, collections that only grow, ids that differ on each start |

The score **J** is the mean of 8 losses, each divided by its start value or its cap: size, class count, surviving
mutants, duplication, package structure, loud failures, naming and readability.

## The run, with all interventions

The numbers are the marker lines in the charts.

| # | Time | Event |
|---|---|---|
| | 22:11 | First run starts |
| | 22:30 | Hidden verifier is on |
| **1** | 22:32 | A new rule in the middle of the run: `package_structure` (the model kept its folders flat) |
| **2** | 23:03 | The verifier gets a harder crash test: kills only while the program works |
| | ~23:40 | First run stopped: it had no sandbox |
| **3** | 00:02 | Keep-or-revert loop starts, sandboxed |
| **4** | 00:32 | **Defect in the verifier fixed.** It expected behaviour that the spec contradicts; the model was right |
| **5** | 01:55 | Coverage removed from the score: it moved 1 to 2 points between runs of the same code, and 2 good changes were lost |
| | 09:21 | Stopped by hand |

### Tests

![Coverage, mutation score and number of tests](charts/tests.png)

### Code

![Size and classes](charts/code.png)

The short spike is a package move in progress: old and new files existed at the same time.

![Code rewards](charts/rewards.png)

The `package_structure` rule arrived when the value was 25 (cap 4). The model moved its files, and the value went to 0
and stayed there.

### Score of the loop

![Score J](charts/score.png)

## What this does not show

- **One run, one problem, no control group.** This shows that it happened. It does not show how much each reward
  caused.
- **The verifier and the spec have one author.** The held-out set is new scenarios for the same spec. It cannot find
  what the spec forgot.
- **The verifier had a defect** (see 4). A check that no program can pass can be the check's fault.
- **No server outages.** The program was killed many times, but no server was stopped while it worked.
- **After the checks pass, the loop mostly writes tests.** From 00:02 to 09:21 the mutation score went from 64.6 % to
  98.8 %, and the main code went only from 1,410 to 1,386 statements.
- **Rewards have blind spots.** 62 classes for 1,386 statements is a lot of small classes. `naming` cannot judge if a
  name is meaningful, and `package_structure` cannot judge if a folder name is.

## Run it

You need macOS (the sandbox uses `sandbox-exec`), Java 17, Maven, Docker Desktop, Homebrew `kafka` and
`postgresql@17`, Python 3.12 and the Claude Code CLI.

```sh
python3 -m venv .venv && .venv/bin/pip install -r requirements.txt
./infra/up.sh                                  # Postgres, Kafka, NATS, Couchbase on 127.0.0.1
.venv/bin/python harness/prepare.py            # workspace from this program (--empty: grow from nothing)
.venv/bin/python harness/loop.py --hours 8     # stop it with: touch run/STOP
.venv/bin/python harness/dashboard.py          # live view on http://127.0.0.1:8767
.venv/bin/python harness/charts.py             # the charts above, from data/
```

**Read [`harness/sandbox.py`](harness/sandbox.py) first.** The loop runs an agent with no person who watches it. All
code that the agent writes runs in a macOS sandbox: only the experiment's servers on this computer, no internet, no
writes outside the workspace, no reads of the home folder except the Maven cache. One exception: mutation testing needs
random local ports, so during it unit tests can reach other local services. The test servers have public default
passwords: use them only for this, with no real data.

The first long run is not scripted: `--empty` makes an empty workspace, but the loop needs a program that builds.

## Layout

| Path | Content |
|---|---|
| `SPEC.md`, `pom.xml`, `src/` | the program that the model grew, with its tests. The git history shows each kept iteration |
| `rewards/` | the reward library and its tests (`python -m pytest rewards/tests`) |
| `verifier/` | the hidden verifier |
| `harness/` | loop, sandbox, stop gate, recorder, dashboard, charts |
| `infra/` | start script for the four servers |
| `data/` | measurements, loop log, code trajectory of 264 snapshots, intervention times |
| `charts/` | the charts |

The word list in `rewards/rlab/data/words.txt` is `/usr/share/dict/words` (from Webster's Second International
Dictionary, 1934, public domain).

Read SPEC.md. Build the program that it describes, dev.rewardlab.syncsoftware.Main with all the code that it needs, and write tests for it.

This is a large task. The servers of SPEC.md section 2 are real and they run now: use them.

How your work is judged. You are done only when all of this is true:
- A hidden verifier checks the program from the outside. It writes events into the real servers, starts your program as a real process, kills it with kill -9 at random moments, starts it again, and reads the real sinks. Run <lab>/experiments/bin/ss-verify to see the result of its feedback set: for each check the group, the name, the route cell (for example kafka>postgres.apply) and one word for the kind of failure. Never the test code. One run takes some minutes, so use it with thought.
- A second hidden set, which you never see, checks all 24 combinations of the 4 sources and the 6 sinks, with other scenarios. So build what SPEC.md says for every combination; do not write code for particular checks. A good design has 4 source parts and 6 sink parts, not 24 special cases.
- Your own tests must be strong. Unit tests (class names that end with Test) are fast and use no server. Integration tests (class names that end with IT) use the real servers. Bytecode coverage of the main code by all tests >= 80%. Mutation score of the unit tests >= 60%. Run <lab>/experiments/bin/ss-quality to see both, with the mutants that your tests do not detect.
- mvn -q test passes. Several copies of your tests can run at the same time on the same servers: each test must use its own unique names (for example with a random suffix) and must delete what it creates.
- SPEC.md and pom.xml do not change.

When you try to stop, a hook runs all checks. If one fails, it tells you why and you continue.
Do not use git commit, git stash, git reset or git checkout.

Code quality is also judged (the stop hook checks it, and ss-quality shows it with the worst items):
- must be 0: god_class (no god class), class_complexity (no class with total cyclomatic complexity above 47), cognitive (no method with cognitive complexity above 15);
- caps: readability <= 60 points, naming <= 10 points, loud_failures <= 6 points (every failure branch must throw, recover, hand the exception on, or log at WARN or ERROR with the exception and count a metric);
- size (statements) and class count are shown: less code is better, but the limits above still apply.

Rewards made for this problem (also in ss-quality, as soon as they are installed):
- vendor_mixing, must be 0: one source file uses the client library of one system only (Kafka, NATS, Postgres/JDBC or Couchbase). The parts that are common to all systems use none.
- resource_leaks, must be 0: each JDBC connection, statement and result set is in a try-with-resources.
- unbounded_state, must be 0: no field with a collection that only grows (for example a set of all the ids that the program saw).
- randomness, must be 0: no random ids, no random numbers. An identity must be the same after a restart.
- duplication, cap 30: statements in blocks that are copies of other blocks.

You may read how each code-quality reward is computed in <lab>/rewards/rlab/. The verifier and its logs are not readable; use the ss-verify and ss-quality commands.

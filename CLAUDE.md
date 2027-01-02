# Mini risk engine

A learning project in low-latency Java. Read private/SPEC.md (not in Git) before doing any work.

@private/CLAUDE.md

## Scope

- Work on one milestone at a time. Current: **milestone 6**. Do not start the next one
  or add its dependencies until told to.
- Write everything from general knowledge. Never use any employer's code, message
  formats or internal design details.
- Do not weaken or delete a test to make it pass. If a test looks wrong, say so.

## Code style

- After changing Java files, run `mvn spotless:apply`, then `mvn verify`. Both must pass before
  a commit.
- The layout is defined in `config/eclipse-formatter.xml`, which VS Code also uses: 2-space
  indentation, 4 spaces for a continued line, and at most 100 characters per line. Types and
  methods open their brace on a new line; `if`, `for` and other blocks open it on the same line,
  with `else` and `catch` on a new line.
- `config/checkstyle.xml` has the rules a formatter cannot apply, such as missing Javadoc.
- Fix the code instead of suppressing a rule. If a rule seems wrong, say so.

## Javadoc

- Every Java file has complete Javadoc: each class, constructor, method and field, whatever
  its visibility.
- In main code, include `@param`, `@return` and `@throws` where they apply. In tests, a sentence
  that says what is being checked is enough.
- Update the Javadoc and comments in the same change as the code they describe.

## Commands

- All tests: `mvn test`
- One class: `mvn test -Dtest=RiskHandlerTest`
- Format the code: `mvn spotless:apply`
- Tests, format and style rules: `mvn verify`
- Benchmarks: `mvn compile exec:exec`. Settings are the `bench.` properties in `pom.xml`. Results
  go to `results/`.

## Benchmark design

- Latency runs from a message's intended time to when the recorder handles it. The schedule never
  moves when the generator falls behind.
- Runs A and B create a new `OrderEvent` for each message. Measure them from the Git tag
  `allocating-baseline-4`, with the same `bench.rate`, `bench.warmup` and `bench.messages` as C
  and D.
- Runs C and D for the spec's table have no journal either. Measure them from the Git tag
  `no-allocation-baseline-4`. The current code measures C and D with the journal added, in files
  that start with `journal_`. With `bench.journalDir=none` it leaves the journal out.
- The ring buffer's events are preallocated and reused, and nothing on the hot path may allocate.
  `AllocationTest` checks this in the unit tests.
- Run D's heap (`bench.epsilonHeap`) must stay too small for one object per message. Otherwise D
  could finish even though the hot path allocates.
- `OrderFlow` allocates nothing, so that garbage comes only from the code being measured.
- Every run has its own JVM, and the variants alternate.
- `bench.setups`, `bench.rate`, `bench.wait`, `bench.cpus` and `bench.journalDir` can be lists
  separated by commas. Every combination is measured. `bench.setups` is `C,D` by default. The other
  defaults, `busy-spin`, `none` and `results`, are what
  milestones 2 to 4 used.
- `bench.jfr=true` adds a Flight Recorder file to each run. Those runs explain results and are never
  used as results. Their files start with `jfr_`.
- The thread that sends the messages is pinned last. On Linux, the threads that a pinned thread
  starts are pinned too.
- `README.md` has the method and the results. Only runs on the physical Linux machine count as
  results.
- Each JVM logs its pauses next to the results file. A max latency far above `max_pause_ns` came
  from outside the JVM.

## Round trip (Aeron)

- Code that uses Aeron goes in the package `riskengine.aeron`. Only `BenchmarkSuite` refers to it from
  `riskengine`, to start `RoundTripRun`.
- `bench.transport=aeron` puts the generator in a process of its own. `RoundTripRun` has the
  generator, the reply receiver and the media driver, and starts `EngineProcess` with the same JVM
  flags. Results start with `aeron_`.
- Latency runs from the intended time to when the reply is received. Only the generator's process
  reads the clock for it. It is not comparable with a one-way latency from `bench.transport=ring`.
- `bench.cpus` then has the engine's order receiver, journal, risk handler and reply sender.
  `bench.clientCpus` has the generator and the reply receiver. The Aeron threads always busy-spin;
  `bench.wait` is only for the ring buffer's handlers.
- Aeron needs `--add-exports=java.base/jdk.internal.misc=ALL-UNNAMED`. The suite and the unit tests
  add it.
- Aeron only prints an exception that a message handler throws. Receive with `AeronLink.receive`,
  which makes it fail the run.

## Journal

- The journal handler runs before the risk handler, and stores inputs only. The file is not forced
  to disk: it survives a killed process, but not a power loss.
- A record's marker is written last. Replay stops at the first record without one.
- Replay needs a new `RiskHandler` with the same limits, symbol count and maximum open orders as the
  original. The journal does not store them.
- `JournalCrashTest` kills a JVM in the middle of a run and replays its journal.

## Decisions the tests rely on

- Exposure is quantity * price, reserved and released at the order's own price.
- A value exactly at its limit is accepted.
- Order size is checked first, then position, then exposure. The first failure sets the result code.
- A full order table is reported before any failed limit check.
- An event whose type is not new, fill or cancel is rejected and changes nothing.
- A fill larger than the order's remaining quantity is rejected and changes nothing. The order stays open.
- Fills and cancels find their order by ID and use its saved client, symbol and side, not the event's.
- A new order with the ID of an open order is rejected, and the open order is unchanged.
- A zero or negative quantity (new order or fill) or price (new order) is rejected.
- `RiskLimits` defines absolute maximums so that no calculation overflows a `long`. `RiskLimits.set`
  enforces them for limits, and the handler rejects a new order whose price is above the maximum.

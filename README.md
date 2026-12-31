# Mini risk engine

A small pre-trade risk check in Java. It accepts or rejects simulated orders against each client's
limits, and measures how garbage collection and allocation affect the slowest responses.

**Status: the final measurements have not been made yet.** The method below is complete. The
results need a physical Linux machine, because the development PC runs Windows and has long stalls
that come from outside the JVM.

## How it works

Four threads pass each message along through one ring buffer (the LMAX Disruptor):

1. The **generator** sends new orders, fills and cancels at a fixed rate.
2. The **journal** copies each message to a memory-mapped file.
3. The **risk handler** checks order size, position and exposure, and accepts or rejects. It is the
   only thread that touches the risk state, so there are no locks.
4. The **recorder** measures the latency.

All the state is in arrays of primitives, and the ring buffer's events are reused, so handling a
message allocates nothing.

### Journal and replay

The journal stores inputs only. The risk handler reads no clock and no random numbers, so replaying
the journal into a new handler rebuilds exactly the same state. A test kills the process in the
middle of a run and checks this.

The file is never forced to disk. It survives a crash of the process, but **a power loss or a crash
of the operating system can lose messages**.

## How latency is measured

- Latency runs from when a message **should** have been sent to when the recorder handles it. If
  the generator falls behind, the waiting messages count as late. Measuring from the actual send
  time would hide those delays (coordinated omission).
- Latencies go into an HdrHistogram. The results are percentiles and the maximum, not averages.
- Each run has its own JVM and discards a warm-up first. One run per setup keeps the warm-up, to
  show the difference.
- Each variant runs five times by default, in alternation, so that a slow change in the machine
  affects all of them. The summary has the median of each percentile, and the highest maximum.
- The heap has a fixed size and is touched before the run starts.
- Each JVM logs its own pauses. A maximum latency far above the longest pause came from outside the
  JVM.

## Results

### Allocation and garbage collection

| Setup | Code | Collector | Measured from |
| --- | --- | --- | --- |
| A | New objects for each message | G1 | tag `allocating-baseline` |
| B | New objects for each message | Generational ZGC | tag `allocating-baseline` |
| C | No allocation | G1 | tag `no-allocation-baseline` |
| D | No allocation | Epsilon, which never frees memory | tag `no-allocation-baseline` |

D is also a proof: its heap is too small for one object per message, so it would run out of memory
if handling a message allocated. None of these four has the journal.

Latencies: not measured yet.

### Tuning

These use setups C and D from the current code, with the journal.

- **Wait mode:** what a handler thread does while it has no message. `busy-spin` checks in a loop,
  `yielding` offers its CPU to other threads, `sleeping` sleeps briefly, and `blocking` sleeps until
  it is woken.
- **Pinning:** whether each thread stays on its own CPU.
- **Rate:** the point where latency climbs sharply.

Latencies: not measured yet.

## Running it

Needs JDK 25 and Maven.

Run the tests:

```
mvn verify
```

Measure setups C and D with the default settings, which are the `bench.` properties in `pom.xml`:

```
mvn compile exec:exec
```

Results go to `results/`. For the table of setups A to D, check out each tag and run this in both,
on the same machine:

```
mvn compile exec:exec -Dbench.messages=10000000
```

### Tuning runs

`bench.rate`, `bench.wait`, `bench.cpus` and `bench.journalDir` can each be a list. The suite measures every
combination, so change one or two at a time. The quotes are needed in PowerShell.

Compare the wait modes, with and without pinning:

```
mvn compile exec:exec "-Dbench.wait=busy-spin,yielding,sleeping,blocking" "-Dbench.cpus=none,0+2+4+6"
```

Find the highest rate that it can keep up with:

```
mvn compile exec:exec "-Dbench.rate=100000,200000,500000,1000000,2000000,5000000"
```

Compare no journal, a journal on disk and a journal in memory (Linux only):

```
mvn compile exec:exec "-Dbench.journalDir=none,results,/dev/shm"
```

`none` leaves out the journal and its thread, which shows what the journal costs. Linux keeps
`/dev/shm` in memory, which shows how much of the cost comes from the disk. With
the default settings, the journal needs about 700 MB there. It is deleted after each run. A journal
in memory does not survive a restart, so this is for finding causes, not for real use.

`bench.cpus` has the CPUs of the generator, journal, risk handler and recorder, in that order. Two
logical CPUs can share a physical core, and busy-spinning threads should not share one. On Linux,
`lscpu -e` shows which core each CPU belongs to. Pinning works on Linux and Windows. It does not
keep other programs off those CPUs; the Linux boot option `isolcpus` does that for most of them.

### Finding out why

Java Flight Recorder shows what allocated and what paused. This records every run:

```
mvn compile exec:exec "-Dbench.jfr=true" "-Dbench.runs=1"
```

Recording slows the run and allocates memory itself, so use these runs to explain a result, not as
a result. Their files in `results/` start with `jfr_`. To look inside a recording, replace the file
name in these:

```
jfr view allocation-by-thread results/recording.jfr
jfr view allocation-by-site results/recording.jfr
jfr view gc-pauses results/recording.jfr
```

The handler threads are named `journal`, `risk` and `recorder`, and `main` is the generator. Each
allocates a little while it starts and Java loads its classes. To see when each sample was taken:

```
jfr print --events jdk.ObjectAllocationSample results/recording.jfr
```

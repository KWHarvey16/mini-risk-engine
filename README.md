# Mini risk engine

A small pre-trade risk check in Java. It accepts or rejects simulated orders against each client's
limits, and measures how garbage collection and allocation affect the slowest responses.

**The main result:** the best setup handled **6 million messages a second** on a 6-core desktop
processor. Typically, half the messages took about 1 microsecond (µs) or less and 99.9% took less
than 5 µs. The slowest message in any run took 55 µs. Two changes did the most for the slowest
message: allocating nothing, and reserving CPU cores for the program.

| Setup, each adding to the one above | Messages a second | p50 (µs) | p99.9 (µs) | Slowest in any run (µs) |
| --- | ---: | ---: | ---: | ---: |
| New objects for each message | 100,000 | 0.761 | 1.487 | 2,499 |
| No allocation | 100,000 | 0.650 | 1.721 | 180 |
| Reserved cores | 100,000 | 0.646 | 1.694 | 50 |
| A journal in memory | 100,000 | 0.756 | 1.805 | 46 |
| 60 times the message rate | 6,000,000 | 0.991 | 4.803 | 55 |

- **The best combination** was no allocation, a reserved core for each thread, busy-spinning, and
  objects aligned to cache lines. Every row above uses pinned threads, busy-spinning and alignment.
- **The collector matters little once nothing is allocated.** The table uses G1, Java's default,
  which never had to collect. Epsilon, which never frees memory, gave similar results with a
  slightly lower p99.9. It used only about 14 MB in a whole run of at least 10 million messages.
- **The limit was about 6.5 to 6.7 million messages a second.** Above that, messages arrive faster
  than they can be handled, and the delay keeps growing.
- **A journal on a hard drive was not as steady.** 7 of 20 runs stalled for 3.8 to 124 ms.
- **Sending orders from a second process costs little.** A [round trip over Aeron](#two-processes)
  took 0.85 µs at p50, against 0.67 µs one way in a single process, both without a journal.

Each row is from five or ten runs of 10 million messages. See the [full results](#results) and
[what surprised me](#what-surprised-me).

## How it works

Four threads pass each message along through one ring buffer (the LMAX Disruptor):

1. The **generator** sends new orders, fills and cancels at a fixed rate.
2. The **journal** copies each message to a memory-mapped file.
3. The **risk handler** checks order size, position and exposure, and accepts or rejects. It is the
   only thread that touches the risk state, so there are no locks.
4. The **recorder** measures the latency.

All the state is in arrays that are created at startup, and the ring buffer's events are reused, so
handling a message allocates nothing.

### Journal and replay

The journal stores inputs only. The risk handler reads no clock and no random numbers, so replaying
the journal into a new handler rebuilds exactly the same state. A test kills the process in the
middle of a run and checks this.

The file is never forced to disk. It survives a crash of the process, but **a power loss or a crash
of the operating system can lose messages**.

### Two processes

The generator can also run in a process of its own, which is closer to a real client. The two
processes talk through shared memory with Aeron:

1. The **generator** sends each order to the engine's process.
2. The engine's **order receiver** copies it into the ring buffer. The journal and the risk handler
   work as before.
3. The **reply sender** takes the place of the recorder, and sends the result back.
4. The **reply receiver**, in the generator's process, measures the latency.

This latency is a round trip: from when an order should have been sent to when its reply arrives.
Both times come from the clock of the generator's process.

With a core for each busy thread, this took about 0.2 µs longer than one process for a typical
message. See the [results](#two-processes-over-aeron).

## Low-latency design

These are the techniques that the project uses to keep latency low and steady. Times are in
microseconds (µs), and the [results](#results) have the full measurements.

### Threads and cores

- **One writer, no locks.** Only the risk handler's thread touches the positions, exposure and open
  orders. Nothing else can change them, so they need no locks, and the thread never waits for one.
- **A lock-free ring buffer.** The threads pass messages through the LMAX Disruptor. Each thread
  publishes a counter that shows how far it has got, and the next thread reads it. There is one
  sender, so the Disruptor uses its simpler single-producer mode, which needs no atomic
  compare-and-swap to claim a slot. The Disruptor also pads its counters, so that two threads do not
  slow each other down by writing to the same cache line (false sharing).
- **Busy-spinning.** A waiting thread checks for the next message in a loop instead of sleeping, so
  Linux never has to wake it. The median was 0.76 µs with busy-spin and 17.6 µs with blocking.
- **Core pinning.** Each thread can be kept on its own core. It then keeps the data in that core's
  cache, and Linux cannot move it in the middle of a run. Pinning made the median much steadier, and
  lowered it by up to 15%.
- **Enough cores.** Each busy-spinning thread needs a whole physical core. With the journal there
  are four, and the operating system and the JVM's own threads need some room too. The test machine
  has six. Two logical CPUs on one core share its resources, so the pinned threads use different
  cores.
- **Cores that share a cache.** On the test machine, cores 0 to 2 share one L3 cache and cores 3 to
  5 share another, and passing data between the two groups is slower. With the layout `2+3+4+5`, a
  message crosses between them only once, from the generator to the journal.

### Memory

- **No allocation for each message.** The events, the orders and the arrays are created at startup
  and reused. With no garbage there is nothing to collect: G1 paused for up to 2,444 µs in setup A,
  and never in setup C. `AllocationTest` checks this.
- **Cache locality.** Reading from a core's own cache is far faster than reading from main memory,
  so data that is used together should be stored together. Exposure and positions are flat `long`
  arrays, and each client's positions are next to each other.
- **A hash table made for the cache.** The order table does not use linked nodes, as Java's
  `HashMap` does. It stores the order IDs in one array and, if a slot is taken, tries the next one,
  which is usually in the same cache line. It has at least twice as many slots as orders, so
  searches stay short. Deleting an order closes the gap, so the table does not slow down over time.
- **Cheap arithmetic.** Prices are whole numbers of 1/10,000 of a dollar, so there is no
  `BigDecimal` to allocate and no rounding error. Client and symbol IDs are used directly as array
  indexes. The number of slots in the order table is a power of two, so finding a slot takes one
  bitwise AND instead of a division.

### Journal

- **A memory-mapped file.** Adding a message is a copy into memory, with no call into Linux for each
  one. Linux writes it to disk later. This added only about 0.1 µs to the median, but a slow disk
  can still cause rare, long stalls.
- **Fixed-size records.** Each record is 64 bytes, the size of a cache line, and the file is only
  ever written in order.
- **Prepared in advance.** The whole file is created and filled with zeros before the first message,
  so it never has to grow during a run.

### The JVM

- **Warm-up.** Java starts by interpreting code, and compiles the busiest parts to fast machine code
  while the program runs. The first million messages give it time to do that, and are not measured.
  At 100,000 messages a second with the journal in memory, the one run of each setup without a
  warm-up had a maximum of 4,743 to 5,636 µs. With a warm-up, it stayed under 50 µs. Higher rates
  need [a longer warm-up](#rates).
- **A fixed heap, touched at the start.** The heap never grows or shrinks, and Linux provides all of
  its memory before the first message.
- **A suitable collector.** ZGC's longest pause was 133 µs, against 2,444 µs for G1. Removing the
  allocation did better still, because then neither G1 nor Epsilon paused at all.
- **Objects aligned to cache lines.** The JVM flag `-XX:ObjectAlignmentInBytes=64` starts every
  object on its own cache line. It raised the highest rate that D could handle by about 20%. See
  [Memory alignment](#memory-alignment).

### Linux

- **Reserved cores.** The boot option `isolcpus` keeps other programs off the cores that the threads
  are pinned to. The [journal](#journal-1), [rates](#rates) and [alignment](#memory-alignment)
  results use it. With the same code and the journal in memory, the median maximum of C and D was 41
  and 45 µs with reserved cores, and 176 and 183 µs without. p99 was also steadier: it went above
  2 µs in 23 of 100 pinned runs without reserved cores, and in none of 94 with them. These counts
  cover every busy-spin run of C and D at 100,000 messages a second since the journal was added,
  including older batches with the original recorder. Much of the difference in the maximum probably
  comes from [the network card's driver](#the-network-card).
- **A fixed clock speed.** The CPU governor was set to `performance`, so the cores do not slow down
  between messages.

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
- Each JVM logs its own pauses. A maximum latency far above the longest pause did not come from a
  pause, so it has another cause.

### Delays caused by the recorder

At first, most of the maximum at 100,000 messages a second was caused by the recorder itself. Two
things happened when the warm-up ended, and both delayed the first measured messages:

1. **The recorder cleared its histogram.** That took about half a millisecond. The warm-up now has
   its own histogram, so nothing has to be cleared.
2. **The JVM discarded the recorder's compiled code.** The warm-up rarely sets a new highest value
   after its first message, so the JVM left that case out of the compiled code. The first measured
   message always needs it. The recorder now records some rising and falling values before the run,
   so that the JVM keeps that case.

These are runs with the journal in memory, pinned threads and reserved cores:

| Recorder | C: lowest and highest max (µs) | D: lowest and highest max (µs) |
| --- | ---: | ---: |
| Original (10 runs each) | 559 to 623 | 559 to 611 |
| Histogram not cleared (2 runs each) | 83 to 90 | 73 to 90 |
| Both fixed (10 runs each) | 37 to 47 | 39 to 47 |

The percentiles barely changed, because few messages were delayed. What remains has not been fully
explained. With the program not running, the reserved cores still stopped for 12 to 30 µs every few
seconds. Most of those stops came at the exact rhythm of Linux's check of the processor's clock.

### The network card

Without reserved cores, the median maximum of C and D was about 180 µs, even with the corrected
recorder. To find out why, `tools/StallProbe.java` read the clock in a loop on the four pinned CPUs,
without running the program, while Linux recorded its background tasks.

In 20 seconds there were ten stops longer than 50 µs, and each lasted 168 to 182 µs. All ten matched
a run of `igb_watchdog_task`, which took 155 to 164 µs. It belongs to the driver of the network
card, and checks the connection and updates the card's statistics about every 2 seconds.

The task moves between CPUs, so over a run of 100 seconds it is likely to interrupt one of the
program's threads at least once. Pinning does not prevent that. On reserved cores, the longest stop
was 30 µs. The task was recorded with the probe, not during a benchmark, so it is the likely cause
of the maximum, not a proven one.

## Results

Every result was measured at **100,000 messages a second**, which is one message every 10
microseconds, except in the [Rates](#rates) section. They are all from one physical Linux machine:

| | |
| --- | --- |
| CPU | AMD Ryzen 5 1600, 6 cores, 12 logical CPUs |
| Disk | An old 1 TB hard drive, not an SSD |
| Operating system | Ubuntu 26.04, Linux 7.0.0-56-generic |
| JDK | OpenJDK 25.0.5.1 |
| Message rate | 100,000 a second, except in [Rates](#rates) |
| Messages | 1,000,000 to warm up (10,000,000 for rates of 2,000,000 and above), then 10,000,000 measured |
| Heap | 256 MB, except for one test of [a larger heap](#a-garbage-collection-with-no-garbage-from-the-messages). For setup D, 256 MB in Rates and Memory alignment, and 64 MB elsewhere |
| JVM flags | `-Xms` equal to `-Xmx`, `-XX:+AlwaysPreTouch`, the collector, and `-XX:ObjectAlignmentInBytes=64` except where noted |

The results are in three groups, which are not directly comparable:

- **The four main setups, [Pinning](#pinning) and [Wait modes](#wait-modes)** were measured without
  reserved cores.
- **[Journal](#journal-1), [Rates](#rates) and [Memory alignment](#memory-alignment)** were measured
  on reserved cores (`isolcpus=2-5,8-11 nohz_full=2-5,8-11 rcu_nocbs=2-5,8-11
  irqaffinity=0-1,6-7`).
- **[Two processes over Aeron](#two-processes-over-aeron)** was measured with one more reserved core
  (`isolcpus=1-5,7-11 nohz_full=1-5,7-11 rcu_nocbs=1-5,7-11 irqaffinity=0,6`). It has its own runs
  with one process to compare with.

All three groups use the corrected recorder. Objects were aligned, except in the runs that show what
alignment does.

Every time in the tables is in microseconds (µs). 1,000 µs is 1 millisecond (ms), and 1,000,000 µs
is 1 second.

### What p50, p99 and p99.9 mean

Sort the latencies of all the messages in a run from fastest to slowest. A percentile is the
latency that a given share of the messages did not exceed:

| Name | Meaning | Messages slower than this, out of 10 million |
| --- | --- | ---: |
| p50 | Half the messages were this fast or faster. Also called the median: a typical message | 5,000,000 |
| p99 | 99% were this fast or faster | 100,000 |
| p99.9 | 99.9% were this fast or faster | 10,000 |
| Max | The slowest message of all | 0 |

For example, a p99 of 1.4 µs means that 99 of every 100 messages took 1.4 µs or less. An average
would hide the few very slow messages, which are what this project is about.

Each setup runs several times. The tables show the median of the runs for each percentile. "Median
max" is the median of the runs' maximums, and "highest max" is the slowest message in any run.

### The garbage collectors

A garbage collector frees the memory of objects that the program no longer uses. Some of that work
can pause every thread in the program, and a message that arrives during a pause has to wait.

**G1** is Java's default collector on most machines. It divides the heap into regions and collects
the ones holding new objects most often, because most objects are only needed briefly. It pauses
the program while it copies the objects still in use out of those regions. It aims for a balance
between short pauses and little total work, with a default pause target of 200 ms. The pauses here
were far shorter, because very few objects were still in use.

**Generational ZGC** is designed for very short pauses, usually well under 1 ms, even with a very
large heap. It does almost all its work, including moving objects, while the program keeps running.
The cost is that it uses CPU time alongside the program, and adds a small check when the program
reads or writes a reference to an object. "Generational" means that it handles new and old objects
separately, so it can collect the new ones more often.

**Epsilon** is Java's "no garbage collection" option. It hands out memory but never frees any, so it
never pauses the program to collect. When the heap is full, the program fails. It is an experimental
option meant for testing and for very short programs. It works here only because handling a message
allocates nothing.

### Allocation and garbage collection

| Setup | Code | Collector | Measured from |
| --- | --- | --- | --- |
| A | New objects for each message | G1 | tag `allocating-baseline-4` |
| B | New objects for each message | Generational ZGC | tag `allocating-baseline-4` |
| C | No allocation | G1 | tag `no-allocation-baseline-4` |
| D | No allocation | Epsilon, which never frees memory | tag `no-allocation-baseline-4` |

D is also a proof: its heap is too small for one object per message, so it would run out of memory
if handling a message allocated. None of these four has the journal.

Five runs each, with busy-spinning threads pinned to `2+3+4+5`. [Pinning](#pinning) also has the
runs that were not pinned:

| Setup | p50 (µs) | p99 (µs) | p99.9 (µs) | Median max (µs) | Highest max (µs) | Longest JVM pause (µs) |
| --- | ---: | ---: | ---: | ---: | ---: | ---: |
| A | 0.761 | 1.060 | 1.487 | 2,361 | 2,499 | 2,444 |
| B | 0.787 | 1.299 | 2.755 | 188 | 194 | 133 |
| C | 0.650 | 1.346 | 1.721 | 177 | 180 | 0 |
| D | 0.649 | 1.182 | 1.432 | 180 | 244 | 0 |

- **A's maximum is garbage collection.** G1 collected 16 times per run. In every run, the maximum
  latency was less than 0.1 ms above the longest pause. With so few collections, the pauses delay
  too few messages to show at p99.9.
- **B swaps long pauses for a slower p99.9.** ZGC does most of its work while the program runs, so
  its longest pause was 0.13 ms instead of 2.4 ms. It collected about 87 times per run, and its
  p99.9 was the highest of the four. The likely reason is that its work competes with the handlers
  for memory and CPU time, but these runs do not prove that.
- **C and D never paused.** C made no collections, and D finished every run in a heap that could not
  hold one object per message.
- **C and D were also faster at p50**, by about 0.11 µs compared with A and 0.14 µs compared with B.
  Every run of C and D was faster than every run of A and B. That is not only the allocation: A and
  B also keep their open orders in Java's `HashMap`, and C and D use the project's own order table.
- **The network card's driver probably causes the 0.18 ms maximum of C and D.** About every 2
  seconds, Linux runs a task that checks the card, and it [stops a core for about
  0.17 ms](#the-network-card). The maximum was far lower on [reserved cores](#linux).
- **Alignment probably makes A and B create more garbage.** It pads each object to a multiple of 64
  bytes, and they create several small ones. This was not measured separately.

The run without a warm-up, once per setup. These were not pinned:

| Setup | p50 (µs) | p99 (µs) | p99.9 (µs) | Max (µs) |
| --- | ---: | ---: | ---: | ---: |
| A | 0.890 | 1.137 | 2.205 | 2,292 |
| B | 0.782 | 3.489 | 5.515 | 718 |
| C | 0.693 | 1.386 | 1.804 | 212 |
| D | 0.701 | 3.217 | 4.731 | 217 |

Compared with the runs that were not pinned but had a warm-up, B's maximum was more than three times
as high. The others rose by 11 to 22%. Slow messages at the start are a small share of 10 million,
so p50 did not change. One run each is too few to compare the other percentiles.

### Tuning

[Pinning](#pinning) uses the four main setups. The other sections use setups C and D from the
current code.

#### Pinning

Pinning keeps each thread on its own CPU. These are the four main setups, five runs each, from the
same batches as [the table above](#allocation-and-garbage-collection). The setting was `2+3+4+5`,
which are four separate cores. There is no journal here, so CPU 3 was not used:

| Setup | Pinned | p50 (µs) | Lowest and highest p50 (µs) | p99 (µs) | p99.9 (µs) | Median max (µs) | Highest max (µs) |
| --- | --- | ---: | ---: | ---: | ---: | ---: | ---: |
| A | No | 0.892 | 0.759 to 1.087 | 1.243 | 1.726 | 2,057 | 2,200 |
| A | Yes | 0.761 | 0.759 to 0.764 | 1.060 | 1.487 | 2,361 | 2,499 |
| B | No | 0.783 | 0.779 to 1.086 | 1.310 | 3.365 | 196 | 208 |
| B | Yes | 0.787 | 0.781 to 0.789 | 1.299 | 2.755 | 188 | 194 |
| C | No | 0.695 | 0.646 to 0.910 | 1.602 | 2.111 | 174 | 200 |
| C | Yes | 0.650 | 0.647 to 0.655 | 1.346 | 1.721 | 177 | 180 |
| D | No | 0.696 | 0.689 to 0.910 | 1.223 | 1.497 | 178 | 188 |
| D | Yes | 0.649 | 0.645 to 0.651 | 1.182 | 1.432 | 180 | 244 |

- **Pinning made p50 much steadier.** Without it, p50 varied by 0.22 to 0.33 µs from run to run.
  With it, the runs of each setup were within 0.01 µs. The threads pass every message from core to
  core. Without pinning, Linux chooses the cores and can move a thread during a run.
- **It lowered the median p50 of A by 15%, and of C and D by about 7%.** B's did not improve. Its
  best runs without pinning were as fast as the pinned ones.
- **p99 and p99.9 were lower with pinning in all four setups**, but p99.9 varied a lot between runs.
- **Pinning did not lower the maximum.** For B, C and D it hardly changed.
- **A's pauses were longer with pinning**, in every run: 2.2 to 2.4 ms, against 1.9 to 2.1 ms
  without. The cause is unknown.

#### Journal

Ten runs each for no journal and for the disk, which alternated, and five for memory, from a
separate batch. Pinned to `2+3+4+5`, on reserved cores, with aligned objects:

| Journal | Setup | p50 (µs) | p99 (µs) | p99.9 (µs) | Median max (µs) | Highest max (µs) | Runs with a max over 1 ms |
| --- | --- | ---: | ---: | ---: | ---: | ---: | ---: |
| None | C | 0.646 | 1.341 | 1.694 | 27 | 50 | 0 of 10 |
| None | D | 0.645 | 1.179 | 1.411 | 23 | 33 | 0 of 10 |
| Memory (`/dev/shm`) | C | 0.756 | 1.453 | 1.805 | 41 | 46 | 0 of 5 |
| Memory (`/dev/shm`) | D | 0.760 | 1.290 | 1.528 | 45 | 46 | 0 of 5 |
| Disk | C | 0.758 | 1.464 | 1.852 | 163 | 35,684 | 2 of 10 |
| Disk | D | 0.756 | 1.306 | 1.574 | 2,835 | 124,322 | 5 of 10 |

- **The journal adds about 0.1 microseconds to p50**, on disk or in memory. That covers one more
  thread in the chain and a 64-byte copy. In memory, it also adds about 15 to 20 µs to the median
  maximum.
- **A journal on disk sometimes stalls everything.** 7 of the 20 disk runs had a maximum between
  3.8 and 124 ms, and none of the other 30 runs went over 50 µs. Even the best disk run had a
  maximum of 135 µs. The JVM logged no pauses.
- **The likely cause is Linux writing the file to disk.** A memory-mapped write normally only
  touches memory, but Linux can make the thread wait while it saves that part of the file. The
  results point to the disk, but do not prove this exact step.
- **The disk is a hard drive, which probably makes the stalls longer.** It has to move its heads
  between writes, which takes around 10 ms each time. An SSD was not tested, so these stall times
  may not apply to one.
- **The percentiles can hide a stall.** At this rate, a stall under 100 ms delays fewer than 10,000
  messages, which is less than 0.1% of the run. The median p99.9 looks normal even for the disk.
- **D had more slow disk runs than C, but that is probably chance.** An earlier batch had three of
  each.

#### Wait modes

The wait mode is what a handler thread does while it has no message. It decides how quickly the
thread notices the next one, and how much CPU time it uses while it waits:

| Mode | While waiting | Who notices the new message | CPU use while waiting | p50 for setup C (µs) |
| --- | --- | --- | --- | ---: |
| `busy-spin` | Checks constantly | The thread itself | A full core, always | 0.755 |
| `yielding` | Keeps checking, but offers its core to other threads between checks | The thread itself | A full core, unless another thread wants it | 1.983 |
| `sleeping` | Checks, then yields, then takes very short naps between checks | The thread itself | Lower, once it starts napping | 1.994 |
| `blocking` | Stops completely until it is woken | The generator, which signals the waiting threads | Almost none | 17.583 |

- **Busy-spin** never offers its core to another thread, so it reacts the fastest. It is only a good
  choice when each thread can have its own core.
- **Yielding** tells Linux that another thread can run now if it needs to. If none does, the thread
  carries on straight away. It never really stops, so it still reacts quickly.
- **Sleeping** backs off in steps: 100 quick checks, then 100 yields, then naps. It asks for naps of
  100 nanoseconds, but Linux usually makes them much longer. A message that arrives during a nap
  waits for it to end.
- **Blocking** is like waiting for a phone call instead of checking for messages. It wastes almost
  no CPU time, but Linux has to wake the thread, which is slow.

The full results are from five runs each, pinned to `2+3+4+5`, with aligned objects and the journal
in memory so that disk stalls do not hide the differences. The cores were not reserved, because the
`nohz_full` part of that setup makes calls into Linux slower. That would slow down every mode except
`busy-spin`, which makes none while it waits. The other modes are also meant for threads that share
their cores:

| Wait mode | Setup | p50 (µs) | p99 (µs) | p99.9 (µs) | Median max (µs) | Highest max (µs) |
| --- | --- | ---: | ---: | ---: | ---: | ---: |
| `busy-spin` | C | 0.755 | 1.456 | 1.838 | 176 | 192 |
| `busy-spin` | D | 0.753 | 3.249 | 4.347 | 183 | 208 |
| `yielding` | C | 1.983 | 3.125 | 4.069 | 182 | 192 |
| `yielding` | D | 1.975 | 2.957 | 3.321 | 179 | 192 |
| `sleeping` | C | 1.994 | 3.257 | 4.291 | 302 | 353 |
| `sleeping` | D | 1.975 | 2.971 | 3.453 | 300 | 359 |
| `blocking` | C | 17.583 | 23.055 | 26.079 | 216 | 1,946 |
| `blocking` | D | 17.791 | 23.151 | 26.367 | 198 | 219 |

- **Busy-spin is the fastest at p50.** It is the wrong choice without spare cores, or when a few
  microseconds do not matter.
- **The high p99 and p99.9 of busy-spin with setup D do not show that D is slower.** Four of its
  five runs had a p99 of 2.1 to 3.6 µs, and the other had 1.3. One run of C did the same. This has
  only happened without [reserved cores](#linux), where the p99 of D was 1.290 µs. The exact cause
  is unknown.
- **Yielding adds about 1.2 microseconds to p50**, or about 0.4 for each of the three handler
  threads. The likely reason is that each check for a message now includes a call into Linux.
- **Sleeping matches yielding at p50, probably because it rarely gets as far as sleeping.** At about
  0.4 microseconds each, its 100 yields take longer than the 10 microseconds between messages. A
  lower rate could give a different result.
- **Sleeping had a higher maximum than yielding.** All ten of its runs were between 266 and 359 µs,
  and all ten yielding runs were between 170 and 192. An occasional nap could be the reason, but
  this was not tested.
- **Blocking is more than 20 times slower than busy-spin at p50.** Linux has to wake the threads.
  The latency is also longer than the time between messages, so messages overlap.
- **Two of the ten blocking runs had a maximum of 1.8 and 1.9 ms.** The JVM logged no pauses. An
  earlier batch also had two such runs out of ten, and no other mode went above 1 ms in either
  batch. Blocking is the likely cause, but four runs are too few to be sure.

#### Rates

These runs raise the message rate until the program can no longer keep up. Five runs each, pinned to
`2+3+4+5` on reserved cores, with busy-spin, aligned objects, the journal in memory and a 256 MB
heap for both setups.

**The warm-up was 1,000,000 messages for rates up to 1,000,000 a second, and 10,000,000 messages for
rates of 2,000,000 and above.** Every run then measured 10,000,000 messages.

It kept up with every rate up to 6,000,000 a second, but not with 7,000,000 or more:

| Messages a second | Setup | p50 (µs) | p99 (µs) | p99.9 (µs) | Median max (µs) | Highest max (µs) |
| ---: | --- | ---: | ---: | ---: | ---: | ---: |
| 100,000 | C | 0.756 | 1.453 | 1.805 | 41 | 46 |
| 100,000 | D | 0.760 | 1.290 | 1.528 | 45 | 46 |
| 200,000 | C | 0.759 | 1.425 | 1.765 | 25 | 28 |
| 200,000 | D | 0.764 | 1.262 | 1.487 | 25 | 27 |
| 500,000 | C | 0.764 | 1.433 | 1.775 | 28 | 36 |
| 500,000 | D | 0.759 | 1.300 | 1.542 | 33 | 34 |
| 1,000,000 | C | 0.755 | 1.424 | 1.766 | 37 | 39 |
| 1,000,000 | D | 0.761 | 1.301 | 1.544 | 36 | 38 |
| 2,000,000 | C | 0.759 | 1.480 | 1.885 | 32 | 34 |
| 2,000,000 | D | 0.768 | 1.328 | 1.587 | 32 | 37 |
| 3,000,000 | C | 0.767 | 1.675 | 2.359 | 34 | 36 |
| 3,000,000 | D | 0.771 | 1.436 | 1.856 | 36 | 39 |
| 4,000,000 | C | 0.847 | 2.045 | 3.019 | 38 | 47 |
| 4,000,000 | D | 0.858 | 1.741 | 2.323 | 40 | 44 |
| 5,000,000 | C | 0.916 | 2.499 | 3.789 | 27 | 47 |
| 5,000,000 | D | 0.919 | 1.947 | 2.683 | 30 | 52 |
| 6,000,000 | C | 0.991 | 2.991 | 4.803 | 15 | 55 |
| 6,000,000 | D | 0.982 | 2.305 | 3.295 | 28 | 49 |
| 7,000,000 | C | 167,379 | 195,559 | 196,084 | 196,084 | 261,620 |
| 7,000,000 | D | 214,565 | 259,260 | 260,047 | 260,178 | 349,176 |
| 8,000,000 | C | 469,500 | 600,834 | 602,931 | 603,455 | 603,980 |
| 8,000,000 | D | 489,161 | 623,903 | 626,000 | 626,524 | 689,439 |
| 10,000,000 | C | 812,646 | 1,051,722 | 1,055,916 | 1,056,440 | 1,098,908 |
| 10,000,000 | D | 888,144 | 1,158,676 | 1,163,919 | 1,163,919 | 1,174,405 |

Above its limit, a setup falls further behind with every message. The latency then depends mostly on
how long the run is, so the last six rows do not show how fast a message is handled. This table
shows how many messages were handled a second instead. That is worked out from how much the delay
grew over the second half of the measured messages:

| Messages sent a second | Setup | Handled a second (median) | Lowest and highest run | Median max (ms) |
| ---: | --- | ---: | ---: | ---: |
| 100,000 | C | 100,000 | 100,000 to 100,000 | 0.04 |
| 100,000 | D | 100,000 | 100,000 to 100,000 | 0.05 |
| 200,000 | C | 200,000 | 200,000 to 200,000 | 0.03 |
| 200,000 | D | 200,000 | 200,000 to 200,000 | 0.02 |
| 500,000 | C | 500,000 | 500,000 to 500,000 | 0.03 |
| 500,000 | D | 500,000 | 500,000 to 500,000 | 0.03 |
| 1,000,000 | C | 1,000,000 | 1,000,000 to 1,000,000 | 0.04 |
| 1,000,000 | D | 1,000,000 | 1,000,000 to 1,000,000 | 0.04 |
| 2,000,000 | C | 2,000,000 | 2,000,000 to 2,000,000 | 0.03 |
| 2,000,000 | D | 2,000,000 | 2,000,000 to 2,000,000 | 0.03 |
| 3,000,000 | C | 3,000,000 | 3,000,000 to 3,000,000 | 0.03 |
| 3,000,000 | D | 3,000,000 | 3,000,000 to 3,000,000 | 0.04 |
| 4,000,000 | C | 4,000,000 | 4,000,000 to 4,000,000 | 0.04 |
| 4,000,000 | D | 4,000,000 | 4,000,000 to 4,000,000 | 0.04 |
| 5,000,000 | C | 5,000,000 | 5,000,000 to 5,000,000 | 0.03 |
| 5,000,000 | D | 5,000,000 | 5,000,000 to 5,000,000 | 0.03 |
| 6,000,000 | C | 6,000,000 | 6,000,000 to 6,000,000 | 0.02 |
| 6,000,000 | D | 6,000,000 | 6,000,000 to 6,000,000 | 0.03 |
| 7,000,000 | C | 6,730,000 | 6,600,000 to 6,750,000 | 196 |
| 7,000,000 | D | 6,570,000 | 6,410,000 to 6,590,000 | 260 |
| 8,000,000 | C | 6,610,000 | 6,580,000 to 6,920,000 | 603 |
| 8,000,000 | D | 6,580,000 | 6,410,000 to 6,590,000 | 627 |
| 10,000,000 | C | 6,710,000 | 6,610,000 to 6,730,000 | 1,056 |
| 10,000,000 | D | 6,460,000 | 6,420,000 to 6,560,000 | 1,164 |

- **The limit is about 6.5 to 6.7 million messages a second for both setups.** Each handled about
  the same number however many more were sent. C was up to 4% ahead here.
- **Latency barely changes up to 2 million a second.** The median stays at about 0.76 µs and p99.9
  below 2 µs.
- **Latency rises only slightly near the limit.** At 6 million a second, about 90% of the limit, p50
  was still about 1 µs and p99.9 under 5 µs.
- **D has lower p99 and p99.9 than C at every rate that both kept up with.** G1 does extra work when
  a reference is stored, which may be the reason, but this was not tested.
- **The maximum does not depend on the rate.** It stayed below 60 µs at every rate up to 6 million.
- **A warm-up that is too short gives false results at high rates.** At 5 million a second, a
  million messages last only 0.2 seconds. In earlier runs with that warm-up, the p99 was 22,725 µs
  for C and 42,336 µs for D.
- **Garbage collection was not involved.** The JVM logged no pauses in any of these runs.

#### Memory alignment

A core reads and writes memory in cache lines of 64 bytes. An `OrderEvent` is exactly 64 bytes, but
Java normally starts objects at any multiple of 8 bytes. An event can then lie across two cache
lines and share both with its neighbours, which other threads may be using.

The JVM flag `-XX:ObjectAlignmentInBytes=64` starts every object on its own cache line. These are
the runs from [Rates](#rates), compared with the same runs without the flag. At 100,000 a second,
the runs without it had a 64 MB heap for D, and there were ten of each.

| Messages a second | Setup | p50, off (µs) | p50, on (µs) | p99, off (µs) | p99, on (µs) | p99.9, off (µs) | p99.9, on (µs) |
| ---: | --- | ---: | ---: | ---: | ---: | ---: | ---: |
| 100,000 | C | 0.776 | 0.756 | 1.484 | 1.453 | 1.841 | 1.805 |
| 100,000 | D | 0.768 | 0.760 | 1.300 | 1.290 | 1.539 | 1.528 |
| 200,000 | C | 0.784 | 0.759 | 1.506 | 1.425 | 1.879 | 1.765 |
| 200,000 | D | 0.775 | 0.764 | 1.308 | 1.262 | 1.549 | 1.487 |
| 500,000 | C | 0.783 | 0.764 | 1.518 | 1.433 | 1.889 | 1.775 |
| 500,000 | D | 0.772 | 0.759 | 1.308 | 1.300 | 1.546 | 1.542 |
| 1,000,000 | C | 0.779 | 0.755 | 1.538 | 1.424 | 1.893 | 1.766 |
| 1,000,000 | D | 0.776 | 0.761 | 1.413 | 1.301 | 1.608 | 1.544 |
| 2,000,000 | C | 0.788 | 0.759 | 1.592 | 1.480 | 2.059 | 1.885 |
| 2,000,000 | D | 0.928 | 0.768 | 1.440 | 1.328 | 1.709 | 1.587 |
| 3,000,000 | C | 0.799 | 0.767 | 1.817 | 1.675 | 2.603 | 2.359 |
| 3,000,000 | D | 0.876 | 0.771 | 1.561 | 1.436 | 1.997 | 1.856 |
| 4,000,000 | C | 0.902 | 0.847 | 2.245 | 2.045 | 3.325 | 3.019 |
| 4,000,000 | D | 0.948 | 0.858 | 1.792 | 1.741 | 2.361 | 2.323 |
| 5,000,000 | C | 1.062 | 0.916 | 3.163 | 2.499 | 5.211 | 3.789 |
| 5,000,000 | D | 1.510 | 0.919 | 30.319 | 1.947 | 36.479 | 2.683 |

Above 5,000,000 a second, the difference is how many messages were handled:

| Messages sent a second | Setup | Handled a second, off | Handled a second, on |
| ---: | --- | ---: | ---: |
| 6,000,000 | C | 5,900,000 | 6,000,000 |
| 6,000,000 | D | 5,450,000 | 6,000,000 |
| 7,000,000 | C | 6,100,000 | 6,730,000 |
| 7,000,000 | D | 5,380,000 | 6,570,000 |
| 8,000,000 | C | 6,100,000 | 6,610,000 |
| 8,000,000 | D | 5,430,000 | 6,580,000 |
| 10,000,000 | C | 6,110,000 | 6,710,000 |
| 10,000,000 | D | 5,280,000 | 6,460,000 |

- **Alignment was the cause of D's lower limit.** Without it, D handled about 5.4 million messages a
  second and C about 6.1 million. With it, both handle about 6.5 to 6.7 million, and both keep up
  with 6 million. An earlier batch of ten runs each, at 5 and 8 million, gave the same result.
- **It helps most close to the limit.** At 5 million a second, D's p99 fell from 30 to 2 µs. At
  100,000, nothing improved by more than 3%. No median in the table got worse.
- **The difference came from where the objects were, not from collecting garbage.** G1 made no
  collections. In a separate check on another PC, G1 put about 74% of the events at the start of a
  cache line, and Epsilon put none there.
- **The flag aligns every object, not only the events.** The events are the likeliest cause, but
  other objects may contribute.
- **It is not right for every program.** It pads every object to a multiple of 64 bytes. That costs
  little here, because the data is in flat arrays and 64-byte events. A program with many small
  objects would fit fewer of them in its cache.
- **The runs without the flag all came first**, so a slow change in the machine could have affected
  the comparison. C and D alternated within each batch.

### Two processes over Aeron

Here the generator has [a process of its own](#two-processes), and latency is the round trip: from
when an order should have been sent to when its reply arrives. The rows with one process are the
usual latency, which runs one way from the generator to the recorder. They were measured again on
the same day with the same boot options.

Five runs each, on reserved cores, with the order receiver, journal, risk handler and reply sender
on cores 2 to 5. The generator and the reply receiver were placed in two ways:

- **Shared core:** both on core 1, as its two logical CPUs (`1+7`). With the journal there are six
  busy threads, so this leaves core 0 for Linux and the JVMs' other threads.
- **Separate cores:** on cores 1 and 3 (`1+3`). This is possible only without the journal, which
  would use core 3.

| Journal | Version | Setup | p50 (µs) | p99 (µs) | p99.9 (µs) | Median max (µs) | Highest max (µs) |
| --- | --- | --- | ---: | ---: | ---: | ---: | ---: |
| None | One process | C | 0.669 | 1.364 | 1.704 | 21 | 22 |
| None | One process | D | 0.637 | 1.175 | 1.413 | 23 | 28 |
| None | Aeron, separate cores | C | 0.852 | 1.538 | 1.883 | 32 | 54 |
| None | Aeron, separate cores | D | 0.867 | 1.420 | 1.669 | 29 | 33 |
| None | Aeron, shared core | C | 0.992 | 1.670 | 2.018 | 34 | 4,911 |
| None | Aeron, shared core | D | 1.004 | 1.584 | 1.869 | 32 | 35 |
| Memory (`/dev/shm`) | One process | C | 0.767 | 1.433 | 1.773 | 45 | 50 |
| Memory (`/dev/shm`) | One process | D | 0.762 | 1.303 | 1.542 | 42 | 46 |
| Memory (`/dev/shm`) | Aeron, shared core | C | 1.116 | 1.838 | 2.207 | 47 | 67 |
| Memory (`/dev/shm`) | Aeron, shared core | D | 1.111 | 1.643 | 1.856 | 48 | 51 |

- **The second process added about 0.2 µs to p50** when each busy thread had its own core. That
  covers two more trips between threads, through shared memory: the order in and the reply out.
- **Sharing a core added about 0.14 µs more.** The reply receiver also moved to the other group of
  cores, which has its own L3 cache, so sharing may not be the whole reason.
- **The slowest messages changed little.** Apart from one run, explained below, the maximum of every
  Aeron run in the table was 67 µs or less.
- **The journal cost about the same in both versions**, 0.10 to 0.13 µs at p50.
- **Runs without a warm-up were much worse with Aeron.** Their maximums were 2.6 to 7.7 ms, against
  0.14 ms with one process. Garbage collection explains part of that for C, but D never collects.
  One run each is too few to say more.

#### A garbage collection with no garbage from the messages

The maximum of 4,911 µs was a G1 pause of 4,767 µs in the engine's process. In setup C, both JVMs
collected once in every Aeron run. With a warm-up, it almost always happened before the measuring
started. In this one run, the engine's collection came 46 seconds after its JVM started.

Handling messages did not cause it. Setup D's engine used only about 16 MB in a whole run of 11
million messages, most of it while starting. G1 collected when its space for new objects held
about 14 MB. So the likely explanation is that starting Aeron almost fills that space, and the JVM's
background threads slowly fill the rest. With one process, less is created at the start, and G1
never collected.

**A larger heap avoided it.** G1 makes its space for new objects larger in a larger heap. Setup C
was measured again with 1 GB instead of 256 MB, and neither JVM collected or paused in any of the 11
runs. These are five runs each, with the shared core:

| Journal | Heap | p50 (µs) | p99 (µs) | p99.9 (µs) | Median max (µs) | Highest max (µs) | Runs with a collection |
| --- | --- | ---: | ---: | ---: | ---: | ---: | ---: |
| None | 256 MB | 0.992 | 1.670 | 2.018 | 34 | 4,911 | 5 of 5 |
| None | 1 GB | 1.002 | 1.672 | 2.018 | 31 | 73 | 0 of 5 |
| Memory (`/dev/shm`) | 256 MB | 1.116 | 1.838 | 2.207 | 47 | 67 | 5 of 5 |
| Memory (`/dev/shm`) | 1 GB | 1.131 | 1.842 | 2.211 | 45 | 47 | 0 of 5 |

The percentiles stayed the same, so the larger heap cost nothing here. It had its own batch, so
small differences between the rows mean little.

Allocating nothing for each message is therefore not enough to rule out a pause. What is left from
starting the program counts too, and the heap needs room for it.

## What surprised me

### The recorder caused most of the delay that it measured

The first results had a maximum of about 0.6 ms for setups C and D, which never pause for garbage
collection. I looked for the cause in the JVM and in Linux, but most of it was my own recorder. When
the warm-up ended, it cleared its histogram, and the JVM discarded some of its compiled code. With
[both fixed](#delays-caused-by-the-recorder), the maximum on reserved cores fell from 559–623 µs to
37–47 µs. The percentiles barely changed, so only the maximum showed that something was wrong.

### One delay hid another

When I first reserved cores for the program, it seemed to make no difference. In fact it helped a
lot, but the recorder's delay was longer than the ones it removed. After the fix, the median maximum
of C and D was 41 and 45 µs on [reserved cores](#linux), and 176 and 183 µs without. It was worth
investigating why the initial results did not match my expectations. In the end, I got the results
that I expected, and fixed a bigger problem along the way.

### The slowest message probably comes from a network card

The program does not use the network. Even so, without reserved cores, its slowest message is
probably caused by [the network card's driver](#the-network-card). About every 2 seconds, the driver
runs a task that stops a core for about 170 µs. Pinning a thread to a core does not keep Linux's own
work off it.

### The setup without a garbage collector was slower at first

D's collector does no work at all, but D could handle only about 5.4 million messages a second, and
C about 6.1 million. The reason was where the objects were in memory, not garbage collection. With
every object [aligned to a cache line](#memory-alignment), both handled about 6.5 to 6.7 million.
Changing the collector also changed the memory layout, so I was comparing two things at once.

### Garbage collection barely showed in the percentiles

Setup A paused for up to 2.4 ms, but its p99 of 1.060 µs was the
[lowest of the four setups](#allocation-and-garbage-collection). It collected only about 16 times in
each run, so the pauses delayed too few messages to show even at p99.9. The maximum was the only
number that showed them.

### The journal is cheap until the disk stalls

Writing every message to a [journal](#journal-1) adds only about 0.1 µs to p50. On a hard drive, 7
of the 20 runs also had a stall of 3.8 to 124 ms. The median p99.9 still looked normal. The typical
cost of writing to a file says very little about the worst case.

I tested with an old SATA hard drive that I had lying around. A real production system would likely
use a fast NVMe SSD. If prices ever come down, I will test one.

### The limit is a cliff, not a slope

At 6 million messages a second, about 90% of the limit, p50 was still about 1 µs. At
[7 million](#rates), just above the limit, it was at least 167,000 µs. Once messages arrive faster
than the program can handle them, the queue never stops growing, so latency depends on how long the
run is. The median at 6 million gave little warning that the limit was so close.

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

Results go to `results/`. For the tables of setups A to D, check out `allocating-baseline-4` and
then `no-allocation-baseline-4`, and run this in both, on the same machine. Set the alignment flag
first, as shown under [Tuning runs](#tuning-runs):

```
mvn clean compile exec:exec "-Dbench.cpus=none,2+3+4+5" "-Dbench.messages=10000000"
```

### Tuning runs

`bench.setups`, `bench.rate`, `bench.wait`, `bench.cpus` and `bench.journalDir` can each be a list.
The suite measures every combination, so change one or two at a time. `-Dbench.setups=D` measures
only setup D, which takes half the time. The quotes are needed in PowerShell.

Compare the wait modes, with pinned threads and the journal in memory (Linux only):

```
mvn compile exec:exec "-Dbench.wait=busy-spin,yielding,sleeping,blocking" "-Dbench.cpus=2+3+4+5" "-Dbench.journalDir=/dev/shm"
```

Find the highest rate that it can keep up with. High rates need the longer warm-up:

```
mvn compile exec:exec "-Dbench.rate=2000000,4000000,6000000,8000000" "-Dbench.warmup=10000000"
```

Compare no journal, a journal on disk and a journal in memory (Linux only):

```
mvn compile exec:exec "-Dbench.journalDir=none,results,/dev/shm"
```

`none` leaves out the journal and its thread, which shows what the journal costs. Linux keeps
`/dev/shm` in memory, which shows how much of the cost comes from the disk. With
the default settings, the journal needs about 700 MB there. It is deleted after each run. A journal
in memory does not survive a restart, so this is for finding causes, not for real use.

Align objects to cache lines, as in the newest results. On Linux, this applies to everything that is
run afterwards in the same terminal, and the results file shows it in the `flags` column:

```
export JDK_JAVA_OPTIONS="-XX:ObjectAlignmentInBytes=64"
```

`bench.cpus` has the CPUs of the generator, journal, risk handler and recorder, in that order. Two
logical CPUs can share a physical core, and busy-spinning threads should not share one. On Linux,
`lscpu -e` shows which core each CPU belongs to. Pinning works on Linux and Windows. It does not
keep other programs off those CPUs; the Linux boot option `isolcpus` does that for most of them.

### Two processes over Aeron

Measure the round trip between two processes:

```
mvn compile exec:exec "-Dbench.transport=aeron"
```

There are six busy threads with the journal, and five without it. `bench.cpus` has the engine's
four: the order receiver, journal, risk handler and reply sender. `bench.clientCpus` has the
generator and the reply receiver, for example `"-Dbench.cpus=2+3+4+5" "-Dbench.clientCpus=1+7"`.
`bench.wait` applies only to the journal, risk handler and reply sender. The other threads always
busy-spin. The results files start with `aeron_`.

These are the commands behind the [results](#two-processes-over-aeron), with the alignment flag set:

```
mvn compile exec:exec "-Dbench.transport=aeron" "-Dbench.cpus=2+3+4+5" "-Dbench.clientCpus=1+7" "-Dbench.journalDir=none,/dev/shm"
mvn compile exec:exec "-Dbench.transport=aeron" "-Dbench.cpus=2+9+4+5" "-Dbench.clientCpus=1+3" "-Dbench.journalDir=none"
mvn compile exec:exec "-Dbench.cpus=2+3+4+5" "-Dbench.journalDir=none,/dev/shm"
```

For the test with a larger heap, add `"-Dbench.setups=C" "-Dbench.heap=1g"` to the first one. In the
second one, CPU 9 is for the journal's thread, which does not exist without a journal.

Aeron uses an internal class of the JDK, so it needs the JVM flag
`--add-exports=java.base/jdk.internal.misc=ALL-UNNAMED`. The suite and `mvn verify` add it.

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

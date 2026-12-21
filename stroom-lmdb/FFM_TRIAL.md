# Stroom on lmdbjava's FFM branch: trial record

This branch, `lmdb-ffm`, moves all of Stroom's LMDB code from lmdbjava's `ByteBuffer` API to the
`MemorySegment` (FFM) API of lmdbjava's `ffm-candidate` branch, which is to be released as lmdbjava 1.0.
Every LMDB test suite passes and the trial is complete.

This file records what was done, what was measured, what is left and what to tell lmdbjava upstream, so the
work can be picked up when the FFM version of lmdbjava is released.

As of 2026-12-19. Nothing here has been merged to `master`.

## Where things stand

- lmdbjava: `ffm-candidate` at commit `56a2b426`, installed locally as
  `org.lmdbjava:lmdbjava-ffm-experiment:56a2b42` (see [Setup](#setup)).
- LMDB: native library 0.9.38 (`org.lmdbjava:native:0.9.38-2`), so existing stores keep working.
- Stroom: every LMDB store uses `MemorySegment`; no `ByteBuffer` path, facade or buffer pool is left.
- Performance: faster than lmdbjava master everywhere measured, then improved further by five targeted changes
  (stage 8).

## Picking this up again

When lmdbjava releases its FFM version:

1. **Swap the dependency.** In `gradle/libs.versions.toml`, replace `org.lmdbjava:lmdbjava-ffm-experiment:56a2b42`
   with the released `org.lmdbjava:lmdbjava`.
2. **Keep LMDB 0.9 pinned strictly.** The released pom will depend on `org.lmdbjava:native` 1.0.x. Gradle picks
   the highest version in a conflict, so the existing `0.9.38-2` entry will lose unless it is declared with
   `strictly` (or the transitive dependency is excluded). Check with `./gradlew :stroom-lmdb:dependencies` that
   `0.9.38-2` is resolved. LMDB 1.x cannot open 0.9 files: see [LMDB 1.x](#lmdb-1x-stay-on-09).
3. **Diff the API.** Compare the release with `56a2b426` and fix what moved. Most of Stroom's use is in
   `stroom-lmdb` (`stroom.lmdb`, `stroom.lmdb2`, `stroom.lmdb.segment`).
4. **Check the system properties.** `LmdbLibraryConfig` sets `lmdbjava.library.path` and
   `lmdbjava.library.extract.dir`; `LmdbJavaDefaults` sets `lmdbjava.range.threshold` and
   `lmdbjava.prefix.threshold`. An old `lmdbjava.disable.checks` makes `Env.builder()` throw; the property is now
   `lmdbjava.checks`.
5. **Run the LMDB suites:** `stroom-lmdb`, `stroom-bytebuffer`, `stroom-pipeline`, `stroom-planb-impl`,
   `stroom-pathways-impl`, `stroom-query-common`, `stroom-analytics-impl`, `stroom-search-impl`,
   `stroom-data-store-impl-fs`, and the reference data and Plan B lookup tests in `stroom-app`.
6. **Re-measure** with the harnesses below, then carry on with [What is left](#what-is-left).

## Setup

- `ffm-candidate` source at `56a2b426`: `/mnt/shared/lmdbjava-ffm` (a local copy).
- Its pom still says `0.10.0-SNAPSHOT`, the same as lmdbjava master's snapshot, so it is never installed as is.
  It is installed with `mvn install:install-file` and a generated pom as
  `org.lmdbjava:lmdbjava-ffm-experiment:56a2b42`. The generated pom lists no dependencies, so `stroom-lmdb`
  adds `org.lmdbjava:native` itself (`runtimeOnly libs.lmdbjava.native`). Building from the source copy needs
  `-Dlicense.skip=true`.
- JVM flag: `--enable-native-access=ALL-UNNAMED` is set in `dist/start.sh`, `dist/migrate.sh`,
  `docker/stroom/start.sh` and the Gradle test and run tasks. `jnr-ffi` and `jffi` are no longer on the
  classpath.
- JMH benchmarks ported to `MemorySegment`: `/mnt/shared/lmdbjava-ffm-jmh`.

### Local harnesses (not on the branch)

These are untracked in the worktree and are not to be committed. They live only on the trial machine.

| File | Measures |
| --- | --- |
| `stroom-query/stroom-query-common/src/test/java/stroom/query/common/v2/TestStage8ResultStoreTimings.java` | Result store loads (detail, grouped, nested) and sorted pages |
| `stroom-planb/stroom-planb-impl/src/test/java/stroom/planb/impl/dao/TestStage5PlanBTimings.java` | Plan B writes, lookups, purge, filtered and key searches |
| `stroom-pipeline/src/test/java/stroom/pipeline/refdata/store/offheapstore/TestStage5RefDataTimings.java` | Reference data load, lookups and purge |
| `stroom-planb/stroom-planb-impl/src/test/java/stroom/planb/impl/dao/PlanBGoldenStoresWriter.java` and `TestPlanBGoldenStores.java` | Writes 165 Plan B stores from fixed inputs, to compare `mdb_dump` output byte for byte between versions |

Run scripts and results: `/mnt/shared/lmdbjava-ffm-stage5/` (stage 8 timings in `stage8/`). Golden store
dumps and the old code to compare with: `/mnt/shared/lmdbjava-ffm-golden/`.

## Commits

The branch starts with the lmdbjava 0.10 (master) trial from `lmdb-master`, merged with `master` at
`a5e494b5fc`. The FFM work follows.

### lmdbjava 0.10 (from `lmdb-master`)

| Commit | What it did |
| --- | --- |
| `123f4c72a3` | Use lmdbjava `0.10.0-SNAPSHOT` from lmdbjava master |
| `be98feff59` | Use lmdbjava's builders, flag sets and renamed accessors |
| `cfaeedd81a` | Test put flags and compaction; document put return values |
| `452ea7e0e7` | Add `LmdbIteration`, range equivalence tests and a range benchmark |
| `bc790e0d23` | Turn off lmdbjava's ending of ranges by key address (`LmdbJavaDefaults`) |
| `22cbe4e181` | Run lmdbjava's range tests with its defaults and the rest with Stroom's |
| `e01591c0f2` | Replace `stroom.lmdb.stream` with lmdbjava's `KeyRange` and iteration |
| `8aaaa75477`, `2de1cfed2e` | Test housekeeping for `TestKeyRange` |
| `5503ad032e` | Build reference data ranges with lmdbjava's `KeyRange` builder |
| `24a27b1980`, `d71871364c` | Pin the purge paging key order; replace deprecated `KeyRange.closed` calls |
| `052ab4d0e1` | Use the rest of lmdbjava 0.10's API: transaction helpers, `Dbi.stream`, `dbiNames(Charset)`, ranges and flag sets |
| `894ad44f8f`, `cec4c6e40b`, `60457c6834` | Keep a Plan B shard's database when its close fails (added, backed out, restored) |
| `dc1c78f926` | Keep LMDB stores whose environment fails to close, retry the close, and stop sync waiting on a closed store |
| `3b18aa82b8` | Use `Dbi.forEach` for `forEachEntryAsBytes` and map definition listing |
| `a5e494b5fc` | Merge `origin/master` into `lmdb-master` |

### lmdbjava ffm-candidate (stages 2 to 6)

| Commit | Stage | What it did |
| --- | --- | --- |
| `6239fc75d7` | 2–3 | Move `stroom-lmdb` to ffm-candidate on LMDB 0.9, with `ByteBuffer` facades for stores not yet moved |
| `7cd1371753` | 4 | Move query result stores and join tables onto the facades |
| `23e41717fa` | 4.1 | Foundation: `stroom.lmdb.segment` (segment reader and writer, per-transaction scratch arenas, segment xxHash and Kryo), `MemorySegment` serde interfaces |
| `6b4f5752a3` | 4.2 | Reference data stores on `MemorySegment` serdes with transaction scratch memory, no pools |
| `a6d6ce0eef` | 4.3 | Query result stores, join tables and the duplicate check on heap segments, no pools |
| `51d3d75ef6` | 4.4 | Plan B and Pathways stores on heap segments; stores proved byte for byte identical |
| `13006a0176` | 4.5 | Remove the facades, the `ByteBuffer` serdes, the `stroom-bytebuffer` pools and the reference data `clearBufferPool` endpoint (breaking change noted) |
| `d381f7fee0` | 6 | Tuning found by profiling: segment hashing, segment byte copies, staging value reset |

### Stage 8 performance changes

| Commit | # | What it did |
| --- | --- | --- |
| `5c3d27b7c7` | 2 | Plan B: convert fields only when the predicate or results need them |
| `54626d11bb` | 1 | Plan B state stores: look keys up instead of scanning for exact key searches |
| `ba70eae378` | 1 | Plan B temporal state stores: search only the key's range for exact key searches |
| `38acf7f060` | 3 | Result store: merge grouped rows in memory and write each group once per commit |
| `3517382fe1` | 4 | Result store: leave out rows that sort past a trimmed page buffer |
| `3332bd0f74` | 5 | Result store: keep a page's sorted rows for the pages after it while the data is unchanged |

## How the code is shaped

- **Keys and values Stroom writes** are heap segments. lmdbjava copies a heap segment into its own native
  scratch for each put, get and seek; this was measured and costs nothing noticeable.
- **Scratch memory**: Stroom's transaction wrappers (`lmdb2.AbstractTxn.scratch()`) open a confined arena per
  transaction, with nested frames reset after each put or lookup. Reference data uses it most.
- **Values read from LMDB** are zero-copy segments valid until the transaction ends. Anything that must outlive
  the transaction, or survive a later put or delete in the same write transaction, is copied to the heap first.
- **Checks**: `lmdbjava.checks` is left at its default, `all`. Turning checks off gained nothing measurable in
  Stroom.
- **Why not `ByteBuffer` views**: values read under `MDB_NOTLS` belong to a closeable shared arena. Libraries
  that take a `ByteBuffer`'s address (zero-allocation-hashing's `hashBytes(ByteBuffer)`, Kryo's unsafe input)
  fail on views of them, so the serdes read `MemorySegment` directly.

## Results

Times are medians from the harnesses. Percentages are how much less time ffm-candidate takes than lmdbjava master
(`04ed544`), both on LMDB 0.9.38.

### Stages 5 and 6: library swap

| Measure | Less time than lmdbjava master |
| --- | --- |
| lmdbjava JMH: iteration and most shapes | 15–45% (long cursor walks about the same) |
| Plan B writes | 5–23% |
| Plan B gets (after stage 6) | 13–19% |
| Reference data lookups (after stage 6) | about 25% |
| Reference data load (after stage 6) | about 13% |

### Stage 8: targeted improvements

| # | Change | Before | After |
| --- | --- | --- | --- |
| 1 | Plan B exact key search: point gets on state stores, key ranges on temporal state stores | 20 searches on 500k entries: 0.9–2 s; temporal 872 ms | 1 ms or less; temporal 4 ms |
| 2 | Plan B lazy fields: decode a field only when first read | Filtered scans | 1.2–1.6× faster |
| 3 | Result store write-behind: merge grouped rows in memory, write each group once per commit (commit at least every second; the commit limit counts real writes) | Grouped load 1,828 ms; nested 1,511 ms | 944 ms; 790 ms |
| 4 | Sorted paging part 1: once the buffer is trimmed, drop rows that sort past its last row | First page 151 ms; offset 10,000 219 ms | 71 ms; 102 ms |
| 5 | Sorted paging part 2: keep the sorted rows for the next pages; dropped on any commit, delete or payload, or a change of columns or time filter; not used with a filter or conditional formatting | Next pages 76–115 ms | under 1 ms (a far jump 110 → 117 ms) |

Notes on these changes:

- #1 runs the unchanged predicate over every candidate, so results and their order are as before. It covers
  `==` without wildcards and `in` on text values. An `and` narrows on its first narrowing term; an `or` only
  if every branch narrows; a `not` never does.
- #3 fixed a bug: a row from another node can hold several groups whose keys collided there, and the old insert
  dropped or duplicated some of them.
- #4: the sort is stable, so ties with the boundary row are dropped when the bottom is kept and kept when the
  top is kept. A test checks the kept rows match a stable sort of every row.
- #5 adds a `DataStore.fetch` overload that takes a cache key; its default ignores it.

## What is left

### Stage 8 candidates not done

| # | Change | Expected gain | Status |
| --- | --- | --- | --- |
| 6 | Open search result stores and join tables with `MDB_NOSYNC` and `MDB_NOMETASYNC`; analytic and duplicate check stores keep fsync | Not measured (tests ran on tmpfs); up to about 1 s per million rows on real disks. Safe only if those directories are always discarded on restart | Skipped |
| 7 | Result store insert: one cursor lookup and write, batched queue draining, pass the values already decoded, plain array input for heap values | Small since #3; probably single-digit % | Open |
| 8 | Plan B lookup-key scans: evaluate the key predicate once over the lookup table, or cache the last key; a per-search uid map for TAGS keys | Up to about 50 ms per search | Open |
| 9 | Plan B histogram and metric searches: build the key once per row and skip buckets outside the time bounds (today up to 3,600 entries per row, each allocated and tested) | Probably the main cost of those searches; not measured | Open |
| 10 | Join tables: one read transaction and cursor per probing thread, or a bounded key-to-matches cache | Several times faster per probe; not measured | Open |
| 11 | Duplicate check: batch `tryInsert` instead of two thread wake-ups per row; skip the prefix scan when the direct get misses | 10–50× per row, but volumes are small | Open |
| 12 | `Segments.getUnsigned`: one wide big-endian read instead of byte by byte | Probably 5% or less; check with JMH first | Open |

### Plan B searches that still scan

- `=` on keys: it is case-insensitive, so it cannot become a point get. Document `==` as the fast form.
- Numeric `=` on string keys: compared as a number, so `0123` matches `123`. It has to stay a scan.
- Starts-with on keys; key pruning for range, session, histogram, metric and trace stores; `searchSnapshot`.

### Ideas not pursued

- Reserve-style puts where the value size is known: Plan B count arrays and fixed-width values, reference data
  value blobs.
- Pooled slabs for reference data lookups, which open an arena and zero 4 KiB each time.
- Kryo `Input`/`Output` reuse and a reference data map definition UID cache: not visible in profiles.
- Native memory owned by each environment, reused across transactions: analysed and rejected, as it would gain
  a few percent at most and bring back the hazards heap segments removed.

### To re-check

- **Address thresholds.** `LmdbJavaDefaults` (and `build.gradle` for tests) set `lmdbjava.range.threshold` and
  `lmdbjava.prefix.threshold` to 0, a choice made on lmdbjava 0.10, where reading an address was a slow native
  call. ffm-candidate reads it directly. Stage 5 compared the libraries at each setting but did not compare on
  against off for Stroom on ffm-candidate.
- **JFFI properties** are still set, but nothing reads them now.
- **`--add-opens java.base/java.nio` and `sun.nio.ch`**: lmdbjava no longer needs them; whether anything else
  in Stroom does is not checked.

### Bugs recorded, not fixed

- `RefDataOffHeapStore.getValue` returns LMDB memory after its read transaction ends, and the FastInfoset serde
  keeps it. Latent, as the main caller copies string values; it should copy to the heap.
- `LmdbEnv.close()` does not wait for readers in flight.
- `LongSerde.increment` and `decrement` read with `getInt()` and write with `putLong()`. Nothing calls them.
- Plan B trace stores classify hex trace ids that look numeric (such as `1e10`) as numbers in searches.
- `PathwaysProcessor.findPathways` filters on the key rendered as decimal bytes, not its text, so text filters
  probably never match.
- Sorting on a numeric column falls back to `ValLong.toString` on ties, about 2% of a grouped load. This belongs
  to the comparison rules work (#4047).
- The #3 multi-group fix has no regression test: building a 64-bit key hash collision is impractical.
- `DuplicateKeyFactory` has no callers.

### Bugs fixed on this branch

These also exist on `master`:

- `DuplicateCheckStore.tryInsert` counted only puts after a hash clash towards its commit every 100 puts, so
  ordinary inserts stayed uncommitted until a flush (regression test added).
- `LmdbKeySequence.find` ignored its match predicate.
- Nested row key factories never released pooled buffers.
- `TagsKeySerde` made puts while still reading a tag set from LMDB.
- `LimitedStringKeySerde` and `LimitedStringSessionSerde` overflowed their buffer for keys just under the limit.
- Several reference data write paths reused LMDB-owned key bytes after a put or delete in the same write
  transaction.
- Result store multi-group rows from other nodes (see #3 above).

### Test note

The test base turns SimpleMetrics on, which production leaves off; it adds 7–9% to the insert times measured.

## LMDB 1.x: stay on 0.9

Stroom pins `org.lmdbjava:native` to 0.9.38-2 rather than using lmdbjava's default 1.0.x:

- **No speed gain.** The same Stroom code runs 0–7% slower on LMDB 1.0.4. Reads through a lookup table are hit
  hardest.
- **No size gain.** The 165 golden Plan B stores take the same disk space on both versions.
- **One-way migration.** 1.x cannot open 0.9 files and upstream says it never will. The only conversion is 0.9
  `mdb_dump` then 1.x `mdb_load`, so every store would be converted offline. Plan B copies stores between nodes,
  so a cluster would have to upgrade all at once.
- **No new features reachable.** ffm-candidate binds 37 LMDB functions, none 1.x-only. Encryption, page
  checksums, page size, incremental backup and two-phase commit are not exposed. Nor are the 0.9 options
  `MDB_PREVSNAPSHOT`, compacting copy (`mdb_env_copy2`) and `mdb_env_set_flags`.

If Stroom moves to 1.x later, the path is a helper that reads a store's format, an offline conversion, and a
whole-cluster Plan B upgrade.

## Notes for lmdbjava upstream

Performance needs nothing: ffm-candidate was faster everywhere, and Stroom's profiles show its time in its own
serialisation and LMDB's B-tree work, not in lmdbjava. Practical suggestions:

1. **Explain why an LMDB 0.9 file won't open.** By default ffm-candidate depends on `org.lmdbjava:native` 1.0.x,
   which cannot open 0.9 files, and users just get `Env.FileInvalidException`. An error naming the 0.9 format
   and the ways out (pin `org.lmdbjava:native` to 0.9, or point `lmdbjava.library.path` at a 0.9 library, or
   convert with `mdb_dump` and `mdb_load`), or a helper that reads a file's format first, would help everyone
   upgrading.
2. **Say which libraries cannot read returned values through a `ByteBuffer`.** Views of segments from closeable
   shared arenas fail in libraries that take the buffer's address. This is JDK behaviour, but one line in the
   migration notes would save users the discovery.
3. **Note the renamed checks property** (`lmdbjava.disable.checks` to `lmdbjava.checks`) in the migration notes.
4. **Exposing 1.x features** such as encryption and page checksums would give users a reason to accept the
   1.x format break.

# Index shard writer lifecycle design

Dec 15, 2026

## Summary

Each index shard gets one owner on each node, a **shard slot**. It holds everything the node knows about the shard and is the only code that changes its writer, its lease or its status row. Today that knowledge is split across nine places on each node, besides the database row, and most of the shard bugs Stroom has had since 2017 come from those places disagreeing.

Three rules sit on top of the slot:

- **New shards are made in one place only.** `ActiveShards` keeps a fixed working set of `shardsPerPartition` shards per partition. It makes a shard only to replace one that is full or broken, and never past a cap on the shards a partition has (D6). A busy shard is waited for, and replaced only once its work has hung (D2).
- **No slow work happens under a shared lock.** A slot's lock guards only its state. Opening, committing and closing run outside it, and anyone who finds a slot busy tries another shard, and waits only by trying again.
- **Every wait has a limit, and nothing interrupts a writer.** Lucene file IO can't be interrupted, and shutdown can't hang before the writer limits apply.

Together these solve all twelve problems found on master, P1 to P12, as the table at the end of the design shows.

- **Base:** master at `dab49e7213`, which has the #6226 time limits and the #6078 leases.
- **Issue and branch:** [#6179](https://github.com/gchq/stroom/issues/6179), branch `gh-6179-index-shard-lifecycle`. Master only.
- **In scope:** everything from a document reaching the indexing filter to a shard's files being deleted, including leases and purges.
- **Out of scope:** search, field mapping and the index UI, apart from where they use a writer. Also #6179 item 4 (jobs given to nodes where they are disabled), which affects retention and disk deletion but not writers.

## Lifecycle on master

A shard's life is driven by four parts that don't share a state:

- `ActiveShards`, one per index and partition, held for 1 hour;
- the writer cache, which closes a writer when it evicts it;
- the `openShards` map;
- the shard's status row in the database.

The code is mostly in `ActiveShards` and `IndexShardWriterCacheImpl` in `stroom-index-impl`, and `LuceneIndexShardWriter` in `stroom-index-lucene`.

### Stages

1. **Add a document.** `IndexingFilter` picks the partition and calls `IndexRun.addDocument`. That tags the document with its stream and task ids and calls `ActiveShardsCache.get(key).addDocument(doc, tracker)`. A refused document is logged and skipped; any other error stops the stream.
2. **Choose a shard.** On creation, `ActiveShards` loads this node's shards for the partition, plus closed, unleased shards on shared volumes up to `shardsPerPartition`.
   - It takes **every** non-full local shard, with no cap.
   - The list is never refreshed from the database. It changes only when a shard is added or removed in memory, or when the cache entry expires after 1 hour.
   - Changes to `shardsPerPartition` or `maxDocsPerShard` reach it only then.
3. **Retry.** One pass runs without the lock. If no shard takes the document, up to 10 more passes run under the partition's lock, then a final pass that throws. **A new shard is created after every failed locked pass**, whatever the cause.
4. **Create.** `IndexShardCreatorImpl` picks a volume (shared first) and inserts a NEW row. The directory is made later, when the writer opens.
5. **Open.** `cache.get(id, open)` runs inside Caffeine's lock for the key, and `open` runs inside the `openShards` lock for the shard. Inside both, it:
   1. closes any previous writer for the shard;
   2. claims the lease (shared volume) or sets OPENING (local volume);
   3. builds the Lucene writer and marks it OPEN with a new writer id.

   If the open fails, a NEW shard is marked DELETED and any other shard is set back to CLOSED.
6. **Write.** `addDocument` is not synchronised. It checks the lease, counts itself in, refuses if the writer is closing, and throws `ShardFullException` at the maximum.
7. **Flush.** The Index Writer Flush job runs every 10 minutes. It commits every cached writer in two phases, checking the lease, and waits up to `flushTimeout` (5 minutes). `flush()` holds the writer's monitor.
8. **Go idle.** The cache's `expireAfterAccess` is 1 hour. But each flush task looks the writer up with `getIfPresent`, which counts as an access. **So an idle writer never expires**, and keeps its lease, until one of these: size eviction at 100, lease loss, a failure, delete, or shutdown.
9. **Close.** The removal listener queues the close on the writer cache's pool. The close task then runs inside the `openShards` lock for the shard:
   1. marks the shard CLOSING;
   2. waits for adds in progress, with no time limit;
   3. commits and closes the Lucene writer;
   4. records the close in one database transaction, which also marks the tasks' rows committed.

   If the database is down, the close is retried for 5 minutes, then given up.
10. **Retain and delete.** Every 10 minutes the Index Shard Retention job logically deletes shards past retention. That invalidates any writer. Once a day, Index Shard Delete removes the directories and rows of DELETED shards that have no cached writer and no lease.
11. **Recover.** Every minute the Index Shard Stream Recovery job:
    - releases leases that lapsed more than 5 minutes ago;
    - puts back lost tasks;
    - runs purges, opening shards to do so.
12. **Start and stop.** Startup sets this node's OPEN, OPENING and CLOSING shards back to CLOSED. Shutdown clears the cache, then waits for closes up to `shutdownTimeout` (10 minutes).

### Status changes

| From | To | Trigger | Condition in the database |
| --- | --- | --- | --- |
| none | NEW | shard created | none |
| CLOSED or NEW | OPENING | open, local volume | status is CLOSED or NEW |
| CLOSED or NEW | OPENING | open, shared volume (claims the lease) | status is CLOSED or NEW, no lease |
| OPENING | OPEN | writer built (sets the writer id) | status is OPENING |
| OPEN | CLOSING | close starts | lease is ours or none |
| OPENING, OPEN or CLOSING | CLOSED | close recorded | writer id and lease match |
| OPENING, OPEN or CLOSING | CLOSED | failed open, startup reset, lapsed lease | varies |
| any | DELETED | retention, delete action, failed open of a NEW shard | lease is ours or none |
| DELETED | row removed | daily disk delete | no cached writer, no lease |
| any | CORRUPT | nothing on master | no code sets it |

### Locks

| Lock | Work done while it is held |
| --- | --- |
| Caffeine's lock for the shard | the whole open, including closing the previous writer |
| `openShards`' lock for the shard | open; every queued close, including its commit and database transaction; pruning old commits |
| the writer's monitor | `flush()`, `close()`, pruning, purges (which can wait 30 s) |
| the global lease lock | every lease claim and release, each a database call |
| the partition's `ActiveShards` lock | every locked add pass, including any open it waits for |

The locks are always taken in that order, so there is no deadlock. But a slow flush holds the writer's monitor, the close waits for it inside the `openShards` lock, and an open waits for that inside the cache's lock. An indexing thread holds the partition's lock all that time, so the whole partition stops. That is the #6226 chain; the flush timeout lets the job return, but nothing in the chain is released.

## Problems on master

Master has twelve problems with shard writers. They have three roots:

- **State in many places:** P2, P3, P6, P8 and P10.
- **An error answered with a new shard:** P1, P3, P5 and P7.
- **Unbounded or unsafe waits:** P4, P9, P11 and P12.

P1 to P3 feed each other. Idle writers never close, so the writer cache fills to 100 and evicts writers in use. An evicted writer is closing, a closing writer fails the add, and a failed add makes a new shard, which needs another writer.

| # | Problem | What happens | Where | History |
| --- | --- | --- | --- | --- |
| P1 | Every failed pass makes a shard | Any failed pass under the partition lock adds a shard, even when the only failure was a writer closing. One document can make 10 shards, or about 12 × `shardsPerPartition` when shards are also dropped | `ActiveShards.addDocumentUnderLock` | #152, #834, #4151, #4220, #4240, #4461 |
| P2 | Idle writers never close | The flush job's `getIfPresent` counts as a use, so `expireAfterAccess` (1 hour) never fires. Old partitions keep their writers and, on shared volumes, their leases | `IndexShardWriterCacheImpl.flush` | #4217 |
| P3 | Eviction churn, and multiplied shards stay | Above 100 writers, size eviction closes writers in use, which leads to P1. Every non-full local shard is reused with no cap, so a partition whose shards multiplied writes to all of them for good | writer cache size, `ActiveShards.getExistingShards` | #4217, #4461 |
| P4 | Slow work inside shared locks | Open, commit, close and the close transaction run inside the cache's and the map's lock for the shard. A slow flush blocks the close, the close blocks a reopen, and the reopen holds the partition lock, so the whole partition stops | `open`, `close(writer, executor)` | #356, #3903, #6226 |
| P5 | Nodes contend for shared shards | Every node lists the same unleased shared shards in id order. Each node that loses a lease claim drops the shard and makes a new one | `ActiveShards.getExistingShards` | #6179 |
| P6 | Broken shards are never marked | Nothing sets CORRUPT. A shard that can't be opened is dropped in memory only, comes back at the next hourly reload, and causes another new shard | `openWriter` | #834, #5134 |
| P7 | Index changes apply slowly | Nothing refreshes `ActiveShards` when the index changes, so new `shardsPerPartition` or `maxDocsPerShard` values take up to 1 hour | `ActiveShardsCacheImpl` | none |
| P8 | Shards left OPEN or CLOSING | A close given up after 5 minutes without the database, or cut short by the shutdown limit, leaves a local shard OPEN or CLOSING until the next open or restart | `giveUpClose`, `shutdown` | #4212, #6148 |
| P9 | Silent loss without a task | A pipeline run without a processor task indexes with no tracker. If its writer later closes uncleanly, those documents are lost with no record | `IndexRun.start` | #6078 |
| P10 | Smaller races and leaks | The purge sweep's check-then-open can close a writer that indexing has just opened. If the writer's constructor fails after Lucene's writer is built, its in-process lock leaks and the shard can't be opened again | `IndexShardStreamRecovery.sweep`, `LuceneIndexShardWriter` | #5134 |
| P11 | Interrupts kill writers | Terminating a processing task interrupts its thread. Inside a Lucene write, that closes the writer with `ClosedByInterruptException` and loses everything uncommitted, from every task. Master then counts it as a fault against the stream | `ThreadTerminateHandler`, `IndexRun` | #2540, #3906 |
| P12 | Shutdown can hang before the writer limits apply | The task manager shuts down first and waits with no limit for every task, including a stuck writer flush or close, so `shutdownTimeout` never gets its turn | `TaskManagerImpl.shutdown` | #6148 |

### The #6179 follow-ups

Four of the six open follow-ups from the lease work change who opens shards, so the design takes them in. Item 3, a query that starves the purge sweep, and item 4, jobs given to nodes where they are disabled, are separate fixes.

| Item | What it asks | Where the design covers it |
| --- | --- | --- |
| 1 | Any node with the recovery job sweeps waiting purges on closed shared shards, in random order | Purges use a slot like any other user, so a lost lease claim makes the shard leave this node’s set and the purge moves on (D3, D8) |
| 2 | Only the owning node may open a local shard | The slot refuses; the shard leaves this node’s set and doesn’t count towards its cap (D3, D6) |
| 5 | Purge the earlier copy when a stream is reprocessed | Purges don't count as writes, so they never keep a slot open (D3) |
| 6 | Record the range of stream ids in each shard | Moved to #6264, out of scope here |

## Research

Elasticsearch and Solr both solve this with one owner object per shard. Each object holds its own state, counts its users, and does its slow writer work outside any map lock. On a writer failure they fail that shard; neither creates a new one.

### Lucene

- **One writer per directory, shared by all threads.** A second writer fails with `LockObtainFailedException`. The javadoc warns against synchronising on the writer, as that can deadlock. ([IndexWriter](https://lucene.apache.org/core/9_12_0/core/org/apache/lucene/index/IndexWriter.html))
- **`close()` costs a commit plus waiting for merges.** The default commit-on-close is true. `rollback()` closes and drops everything since the last commit. ([constants](https://lucene.apache.org/core/9_12_0/core/constant-values.html))
- **Tragic exceptions.** After one, the writer closes itself and every call throws `AlreadyClosedException`. `getTragicException()` gives the cause.
- **Interrupts break NIOFS and MMap directories for good.** An interrupt during IO closes the file channel, and every later access fails. Lucene advises `RAFDirectory` for code that interrupts threads. ([NIOFSDirectory](https://lucene.apache.org/core/9_12_0/core/org/apache/lucene/store/NIOFSDirectory.html))
- **Lock factories.** `NativeFSLockFactory` uses OS locks, which the OS frees when the process dies; it can wrongly grant a lock twice on some NFS setups. An in-process lock, like Stroom's `ShardLockFactory`, protects only that one process. ([NativeFSLockFactory](https://lucene.apache.org/core/9_12_0/core/org/apache/lucene/store/NativeFSLockFactory.html))

### Elasticsearch

- **A shard has explicit states:** CREATED, RECOVERING, POST\_RECOVERY, STARTED, CLOSED. ([IndexShardState](https://github.com/elastic/elasticsearch/blob/main/server/src/main/java/org/elasticsearch/index/shard/IndexShardState.java))
- **Idle flush.** A shard with no writes for 5 minutes (`indices.memory.shard_inactive_time`) is flushed once, on a separate pool, skipped if a flush is already running. It is not flushed again until it is written to again. ([IndexingMemoryController](https://github.com/elastic/elasticsearch/blob/main/server/src/main/java/org/elasticsearch/indices/IndexingMemoryController.java))
- **Close drains users first.** New users get "engine is closing" while close waits for those in flight. A compare-and-set makes the close run once. The close itself runs on a separate executor, outside the shard's lock. ([IndexShard](https://github.com/elastic/elasticsearch/blob/v8.15.0/server/src/main/java/org/elasticsearch/index/shard/IndexShard.java), [InternalEngine](https://github.com/elastic/elasticsearch/blob/v8.15.0/server/src/main/java/org/elasticsearch/index/engine/InternalEngine.java))
- **A failure fails the shard.** It is marked failed, reported once and reallocated. Allocation gives up after 5 tries (`index.allocation.max_retries`) until an operator retries. ([MaxRetryAllocationDecider](https://github.com/elastic/elasticsearch/blob/v8.15.0/server/src/main/java/org/elasticsearch/cluster/routing/allocation/decider/MaxRetryAllocationDecider.java))
- **Shard locks have time limits and name their holder.** `ShardLockObtainFailedException` says who holds the lock and for how long. Code on the cluster-state thread uses a zero timeout and retries in the background. ([NodeEnvironment](https://github.com/elastic/elasticsearch/blob/main/server/src/main/java/org/elasticsearch/env/NodeEnvironment.java), [IndexService](https://github.com/elastic/elasticsearch/blob/v8.15.0/server/src/main/java/org/elasticsearch/index/IndexService.java))

### Solr

- **Cores are reference counted.** A core closes only when its count reaches 0. ([SolrCore](https://github.com/apache/solr/blob/main/solr/core/src/java/org/apache/solr/core/SolrCore.java))
- **A read/write lock guards the writer.** Users take the read lock; opening, closing and rolling back take the write lock. Lock attempts time out every 100 ms and recheck a closed flag instead of blocking forever. The writer field is cleared before the old writer closes. ([DefaultSolrCoreState](https://github.com/apache/solr/blob/main/solr/core/src/java/org/apache/solr/update/DefaultSolrCoreState.java))
- **Transient cores sit in a Caffeine cache, as Stroom's writers do.** On eviction, a core still in use is put back. Otherwise it is queued for closing, not closed by the listener. ([TransientSolrCoreCacheDefault](https://github.com/apache/solr/blob/branch_9x/solr/core/src/java/org/apache/solr/core/TransientSolrCoreCacheDefault.java))

### Caches and maps

- **Caffeine's removal listener runs asynchronously.** Expiry happens during other cache activity, not on a timer, unless a scheduler is set. ([Removal](https://github.com/ben-manes/caffeine/wiki/Removal), [Eviction](https://github.com/ben-manes/caffeine/wiki/Eviction))
- **Long work inside compute can block other keys and resizing.** Caffeine's advice is to store a future and do the work outside. ([FAQ](https://github.com/ben-manes/caffeine/wiki/Faq))
- **The same goes for `ConcurrentHashMap.compute`:** "the computation should be short and simple". ([ConcurrentHashMap](https://docs.oracle.com/en/java/javase/21/docs/api/java.base/java/util/concurrent/ConcurrentHashMap.html))

### Time-partitioned stores

- **Elasticsearch rolls over only on size, age or document limits,** and never rolls over an empty index. ([rollover](https://www.elastic.co/docs/reference/elasticsearch/index-lifecycle-actions/ilm-rollover))
- **Splunk caps hot buckets per index** (`maxHotBuckets`, default 3). Events with far-off timestamps go to one quarantine bucket instead of opening more. ([indexes.conf](https://help.splunk.com/en/splunk-enterprise/administer/admin-manual/10.2/configuration-file-reference/10.2.8-configuration-file-reference/indexes.conf))
- **InfluxDB warns that backfilling creates many shards** and can exhaust memory. ([schema and layout](https://docs.influxdata.com/influxdb/v1/concepts/schema_and_data_layout/))
- **Loki flushes idle chunks after 30 minutes** and rejects samples older than a week. ([configuration](https://grafana.com/docs/loki/latest/configure/))

### Stroom's own history

Stroom has 44 issues about shard writers since v5.0 in 2017. They come in waves after each rewrite: v5.0, v7.2 to v7.4, and v7.13 to v7.14. The same eight themes keep coming back.

| Theme | Issues | Underlying cause | Open on master |
| --- | --- | --- | --- |
| Too many shards | [#152](https://github.com/gchq/stroom/issues/152), [#834](https://github.com/gchq/stroom/issues/834), [#4151](https://github.com/gchq/stroom/issues/4151), [#4220](https://github.com/gchq/stroom/issues/4220), [#4240](https://github.com/gchq/stroom/issues/4240), [#4461](https://github.com/gchq/stroom/issues/4461) | When an existing shard can't be opened or written, a new shard is created | Yes: #834 open, and the fallback is still there |
| Status stuck or wrong | [#332](https://github.com/gchq/stroom/issues/332), [#342](https://github.com/gchq/stroom/issues/342), [#1946](https://github.com/gchq/stroom/issues/1946), [#4212](https://github.com/gchq/stroom/issues/4212), [#4214](https://github.com/gchq/stroom/issues/4214), [#4258](https://github.com/gchq/stroom/issues/4258), [#4279](https://github.com/gchq/stroom/issues/4279) | The database status changes apart from the writer's real state | Partly |
| Locks, deadlocks, blocking | [#136](https://github.com/gchq/stroom/issues/136), [#356](https://github.com/gchq/stroom/issues/356), [#364](https://github.com/gchq/stroom/issues/364), [#3903](https://github.com/gchq/stroom/issues/3903), [#5134](https://github.com/gchq/stroom/issues/5134), [#6226](https://github.com/gchq/stroom/issues/6226) | Locks held during slow IO, or a leaked writer still holding the in-process lock | Yes: #5134 open; #6226 only added time limits |
| Writer used after close | [#288](https://github.com/gchq/stroom/issues/288), [#2540](https://github.com/gchq/stroom/issues/2540), [#2879](https://github.com/gchq/stroom/issues/2879), [#3906](https://github.com/gchq/stroom/issues/3906), [#4213](https://github.com/gchq/stroom/issues/4213), [#4217](https://github.com/gchq/stroom/issues/4217) | Eviction, sweep or shutdown closes a writer still in use; most fixes hid the error | Partly: master refuses adds while closing |
| Corrupt shards | [#463](https://github.com/gchq/stroom/issues/463), [#508](https://github.com/gchq/stroom/issues/508), [#1220](https://github.com/gchq/stroom/issues/1220), [#4142](https://github.com/gchq/stroom/issues/4142), [#4169](https://github.com/gchq/stroom/issues/4169) | Directory creation failures, field changes under an existing shard | Mostly fixed |
| Lost or miscounted documents | [#293](https://github.com/gchq/stroom/issues/293), [#6078](https://github.com/gchq/stroom/issues/6078), [#6092](https://github.com/gchq/stroom/issues/6092) | Counts updated apart from close or a failed add; recovery by stream | Master tracks tasks per writer |
| Shutdown and flush | [#143](https://github.com/gchq/stroom/issues/143), [#1672](https://github.com/gchq/stroom/issues/1672), [#2540](https://github.com/gchq/stroom/issues/2540), [#6148](https://github.com/gchq/stroom/issues/6148), [#6226](https://github.com/gchq/stroom/issues/6226) | Flush and close interrupted or waited on without limit; shutdown order not controlled | Yes: #6148 open |
| Volumes and ownership | [#328](https://github.com/gchq/stroom/issues/328), [#385](https://github.com/gchq/stroom/issues/385), [#3049](https://github.com/gchq/stroom/issues/3049), [#3898](https://github.com/gchq/stroom/issues/3898), [#6143](https://github.com/gchq/stroom/issues/6143), [#6179](https://github.com/gchq/stroom/issues/6179) | Who owns, writes, deletes and searches a shard was settled piece by piece | Yes: #6179 open |

[#4151](https://github.com/gchq/stroom/issues/4151) is the clearest case of shard explosion. When the file system couldn't be reached, every failed open created another empty shard, until there were thousands. [#834](https://github.com/gchq/stroom/issues/834) asks for the opposite response: stop processing on the node after repeated write failures.

### Checks made on master

Four questions were settled on 2026-12-15 by reading master's code and running throwaway tests against Lucene and Caffeine. Searches survive a writer closing. But interrupts kill writers, and shutdown can still hang before the writer time limits apply.

| Question | Finding | How it was checked |
| --- | --- | --- |
| Does a running search survive its writer being closed? | Yes. A search's near-real-time reader still returns every document, including uncommitted ones, after its writer commits and closes, after a merge to one segment, and after a rollback. A search that starts after the close can't use the closed writer and reads the directory instead | Lucene test: 1,000 committed, 1,000 flushed and 500 buffered documents, then close, merge or rollback, then search and read stored fields |
| Which cache calls count as an access? | `getIfPresent` and `compute`, even when `compute` returns the value unchanged. `forEach`, `keySet`, iterating `values`, and `remove(key, value)` that doesn't match do not | Caffeine test with a fake clock and `expireAfterAccess` 60 minutes |
| What does an interrupt do to a writer? | It kills it. An interrupt during `commit()`, or during an add that writes a segment, throws `ClosedByInterruptException`. The writer closes itself, its tragic exception is set, and everything uncommitted is lost | Lucene test on `NIOFSDirectory`, as Stroom uses |
| Does shutdown order let the writer time limits work? | No. The task manager's shutdown (priority 8) runs before the writer cache's (5). It interrupts every task, then waits **with no limit** for all of them, including the writer cache's flush and close tasks, which ignore termination | `LifecycleBinder`, `LifecycleService`, `TaskManagerImpl.shutdown`, `ThreadTerminateHandler` |

### Lessons for Stroom

1. Hold a small per-shard owner with its own state in the cache, and open and close writers outside any map lock.
2. Count a writer's users. Close it only when it is idle and unused, and never from a removal listener.
3. Close exactly once, and give anyone waiting on a close a time limit.
4. Put time limits on every wait, and name the holder when one runs out.
5. On a writer failure, fail or set aside that shard and cap retries. Never answer an error with a new shard.
6. Never interrupt threads doing index IO.
7. Flush a shard once when it goes idle, not every writer on a timer, and close it after a longer idle time.
8. Roll to a new shard only for size or document limits, and cap open shards per partition.

## Design

The design has four parts, each with one job:

- **Shard slots** own shards: a slot holds a shard's writer, state, running operation and lease, and is the only code that changes them.
- **The sweep** decides when a slot flushes, closes or prunes, and watches for hung work.
- **`ActiveShards`** decides which shards a partition writes to, and is the only code that makes new shards.
- **Suspect volumes** keep new shards off a volume that is hanging.

None of them keeps a copy of another's state; each asks the owner. The design was revised on 2026-12-17, and reviewed eight times; the Revision history section below says what changed and why.

### D1 One owner per shard

Today a node tracks a shard in nine places besides its database row. After this design it tracks it in one.

| Today | After |
| --- | --- |
| Caffeine writer cache and `openShards` | the slot map: shard id to slot, short lookups only |
| `queuedCloses` and `pendingCloses` | the slot’s running operation: a close, then its record |
| `flushingShardIds` | the slot’s running operation: a flush |
| `leasedShards`, the lease service’s set of held leases and its `failedReleases` | a flag on the slot, and its record operation. The lease service keeps only the renewal timer and each lease’s last renewal time, which says how long it can be trusted, and tells the slot when a lease is lost |
| `ActiveShards`’ list, including the shards it dropped | the last choice’s ranked candidates; `ActiveShards` asks each slot for its state |
| the writer’s own `adding` count and `closing` flag | the slot’s user count and running operation |
| the database row: status, lease and writer id | unchanged, but written only by the slot |

The rule:

- **On this node, the slot is the truth.**
- **The database row records the slot.** It is written as part of each change of state, so other nodes, the UI and search can read it.
- **The lease is the only claim between nodes,** and only the slot takes it or gives it up.

If the database can’t be written, the slot keeps trying (D4). It never carries on as if the write had happened.

### D2 The slot: states and operations

- **Two states.** A slot rests CLOSED, with no writer, or OPEN, with a writer. Whether a shard can be used at all, i.e. whether it is CORRUPT, DELETED or of another Lucene version, is a fact of its row, which the working sets read (D6); an open of such a shard doesn’t open, and its use gets “leaves”.
- **Five operations.** A slot's slow work is one of five operations: open, flush, close, prune, and record. The second look at a shard found corrupt (D3) runs as part of its close. Record is every database write that must happen once the slot's work is done: a close’s record, undoing a failed open, and giving up a prune’s lease. A delete writes DELETED to the shard’s row first, on condition that no other node holds its lease, and then asks the slot for a rollback; on a CLOSED slot nothing more is needed. A delete the database refuses is not a record: the delete job asks for it again later.
- **One at a time.** A slot runs at most one operation, records which one and since when, and holds at most one more waiting behind it. A short lock in the slot guards only the state, the operation and the user count. All slow work runs after the lock is released, on a thread of its own (D4).
- **Kinds of close.** A close commits, or rolls back when the lease was lost or the shard deleted. A writer found unusable is closed without a commit. A close first waits for the uses in flight to end, which counts as running. A rollback takes the place of a waiting commit, and a close takes the place of a waiting flush, taking its place for a permit too (D4), so flushes can never hold a close off.
- **Offers.** A close asked for because the slot was idle, by the open-writer limit (D5) or by the purge sweep doesn’t make the slot busy until it starts to run, and is dropped if the slot is used before then, whether it waits behind a flush or for a permit. Every other close makes the slot busy from when it is asked for.
- **Busy.** A slot answers busy to a use while an open, a close (other than an offer), a prune or a record runs, or while an open or a close (other than an offer) waits. A record never waits, as it follows on its operation’s thread. Busy says whether the slot is waiting for a permit (D4), as a document then waits longer (D6). A flush never makes a slot busy.
- **The last open.** The slot keeps the result of its last open and when it ended. A use of a CLOSED slot within 1 second of an open that failed gets that open’s result, “leaves” or a node error (D3), without asking for another, so a failing volume is tried once a second per shard, not on every retry. A shard found corrupt at open is opened once more, after that second, before it is marked; the first such open answers busy, and the slot asks for the second open itself once that second has passed, so the shard is marked without waiting for another document.
- **Hung.** A slot's work has hung while one of its file calls, which all go through the writer's directory, has been in flight longer than its limit: `busyShardWait` for a read or a write, and `flushTimeout` for a sync. Only file calls are timed. The database work in a use, an open, a close or a record never counts, nor does a long commit or second look made of many short calls, a wait for a permit, or a wait for the writer's lock, as these can be slow while the volume is healthy. Whatever waits behind a hung call on the same slot, a flush, a close or a use, is part of that slot's hang.
- **Replaceable.** The working set may drop a slot only while its work has hung, or while its record has failed with 10 answered database errors in a row (D4).
- **Full.** A slot is full when its writer's document count, or the row’s count when it has no writer, reaches `maxDocsPerShard`. Nothing has to clear it, and it follows changes to `maxDocsPerShard`. A use that finds the slot full asks for its close, which commits, so a full shard doesn’t keep its writer and lease.

| From | To | When | Database |
| --- | --- | --- | --- |
| CLOSED | OPEN | an open succeeds | OPEN, with a new writer id, and the lease claimed on a shared volume |
| CLOSED | CLOSED | an open fails: the lease held by another node, a volume IO error, the database down, another node’s local shard, or the shard unusable. Any failure after the lease is claimed, an Error included, rolls back a Lucene writer that was made, and a record gives up the lease | nothing left behind; a missing or empty directory that should hold documents is not marked CORRUPT, as its volume may only be unmounted for a while; the shard leaves at fault, so new shards avoid its volume |
| OPEN | CLOSED | a close commits or rolls back, and its record is written | CLOSED, CORRUPT after a second look, or DELETED, in master’s one close transaction, with the lease released |

The row records the operation too, as master’s statuses do: OPENING while an open runs and CLOSING while a close runs and is recorded, so that other nodes, the UI and restart can see them; restart sets this node’s OPENING and CLOSING rows back to CLOSED, as now. A close whose CLOSING can’t be written goes ahead, and its record writes the result. A prune claims the lease with the row left CLOSED. The slot map forgets a CLOSED slot with nothing running, except one whose second look cleared its shard in the last hour, which it keeps so that a second clearance is seen (D3).

What a request does in each case. An open waits for a writer permit (D4) before it runs, and the slot is busy while it waits. A prune runs only while its volume’s prune permit is free, so it never waits.

| Slot | A use | Flush asked, and what a caller waiting for it gets | Close asked | Delete asked | Prune asked |
| --- | --- | --- | --- | --- | --- |
| CLOSED, nothing running | asks for an open and answers busy, or gets the last open’s result within a second of a failure | nothing; success, as there is nothing to commit | nothing | records DELETED | runs |
| Open waiting for a permit | busy | nothing; success | in its place: nothing is opened | in its place: records DELETED | nothing |
| Open running | busy | nothing; success | waits; closes what opens | waits; rolls back what opens | nothing |
| OPEN, nothing running | goes ahead | runs alongside adds | runs | rolls back, then records DELETED | nothing |
| OPEN, flush running | goes ahead | one more waits | waits, in place of a waiting flush | waits, in place of a waiting flush or close | nothing |
| Close running or waiting | busy | waits for the close: success if it commits, failure if not | the same close | a rollback in place of a waiting commit, then DELETED | nothing |
| Prune running | busy | success | nothing | waits, then records DELETED | the same prune |
| Record running | busy | the close’s result, as the flush joins the close whose record runs: success if it committed or nothing was open, failure if it rolled back | nothing | records DELETED after | nothing |

A delete of a shard whose lease another node holds is refused by the database, as on master, and is asked for again by the delete job later.

### D3 Using a slot

- **Writing** takes a use. It goes ahead only while the slot is OPEN with no operation running other than a flush; otherwise it answers at once and never waits. A use is released when the add returns, and counts as a write for the idle timer.
- **Purging** takes a use too, so the purge sweep can never close a writer that indexing has just opened (P10). A use that needs to purge, the purge sweep’s or a task’s purge before writing, answers busy while a commit holds the writer, rather than wait for the writer's lock behind it. A purge doesn’t count as a write, so it never keeps a slot open (#6179 item 5). The purge sweep does each shard in one run: its use, like a document’s, retries while the slot is busy for up to `busyShardWait`, asking for the open if the slot is CLOSED; it then purges, and offers a close, which commits the deletes and gives up the lease within seconds unless indexing has used the slot meanwhile.
- **Searching** asks for the writer only if the slot is OPEN, without taking a use or counting as a write. A search that is already running keeps its reader when the writer closes: checked on master, see Research.
- **Callers that need a result,** stream recovery and the shard manager's flush, wait up to `flushTimeout` and get what the table in D2 says; past that they report the flush unfinished.

**Outcomes.** Adding a document through a slot returns one outcome. The slot reads its writer and the failure to decide which; `ActiveShards` acts on the outcome and never looks at writer flags or exceptions itself.

| Outcome | Example | Shard | Document |
| --- | --- | --- | --- |
| Added |  | stays chosen | done |
| Busy | an operation running; an open asked for; the second look; an open or a close waiting for a permit | stays chosen until replaceable | try the next shard, and wait (D6) |
| Leaves | full; CORRUPT, DELETED or of another Lucene version; a lease held by another node, to write or to prune; another node's local shard; a shard with no documents whose volume fails as it opens, at fault. The reason is logged | leaves the chosen set at once | try the next shard; the set is chosen again |
| Refused | a bad field value | stays chosen | skipped and logged, as master does now |
| Field type clash | the field's type changed since the shard was made | stays chosen | the clash rule (D6) |
| Broke the writer | Lucene's tragic error caused by this document | stays chosen; its slot closes and reopens | counted as a fault against the task, as master does now |
| Node error | a volume IO error on a shard with documents, no space left, the database down, no usable volume, this node's lease too old to trust while renewals fail, a choice whose query failed with no earlier choice to keep | stays chosen | the task fails and goes back to the queue |

Besides these, the run’s own ends, i.e. the node stopping, the run replaced and the task terminated, end the document as master does now, with no fault against the shard.

**Corruption is the slot's to judge.** A use that finds the shard corrupt gets busy: the slot closes the writer without a commit and takes a second look at the files, which reads every file’s checksum and may take minutes on a large shard. If the second look finds the corruption, the close’s record marks the shard CORRUPT, with the reason and when. If it doesn’t, the slot becomes CLOSED and the shard can be chosen again; no replacement is made unless the look has hung. The slot keeps the time of a clearance, so a second clearance within the hour marks the shard CORRUPT, as something keeps damaging it. A shard found corrupt at open is opened once more before it is marked.

### D4 Operations, threads and hung work

- **Its own thread.** Each operation runs on a daemon platform thread the slot map starts for it once it may run, i.e. once it has its permits if it needs any, so waiting operations hold no threads. While the task manager runs, the thread is registered with it, so it shows on the server tasks screen; operations still run after the task manager stops, at shutdown, and a hung one can't keep the JVM from exiting. A hang ties up only its own shard and thread.
- **Writers per node.** An open needs one of 2 × `maxOpenWriters` writer permits, held until the writer is closed, which bounds the memory writers’ buffers use. An open that has to wait for one asks for a close of the least recently written OPEN slot with no users, taking last a writer opened in the last second and not yet written to, whose document has yet to retry its add, whatever its idle time, leaving out slots on a suspect volume, slots whose work has hung and slots on a volume with no free commit permit, so a hung volume’s idle writers don’t take the closes; that close is not an offer, so it isn't dropped if the slot is used. If no slot qualifies, or the close hasn’t started by the next sweep, it is asked for again. An open waiting for a permit that no use has asked for within `busyShardWait` is dropped by the next sweep, at most a minute after that, so an open nobody wants any more doesn’t close another writer and hold a lease. A shard closing is busy and waited for, so the ceiling makes no new shards. A warning at the ceiling says to raise `maxOpenWriters`.
- **Commits per volume.** At most 8 commits, by flushes or closes, run at once on each volume, and one prune at a time, so a node with hundreds of open writers doesn’t flood a volume, and a hung volume holds up only its own shards. Rollbacks need no permit.
- **A failed flush.** An IO or database failure in a flush leaves the slot OPEN with its documents uncommitted, logged, and the sweep asks again at its next run. A tragic error from Lucene during the commit makes the writer unusable, so the slot closes it without a commit, and the documents since the last commit are lost, as their tasks are put back.
- **A failed close.** An IO or database failure in a close’s commit, such as no space left, rolls the writer back, and the slot becomes CLOSED once the close is recorded; the documents since the last commit are lost, and the recovery job puts their tasks back, as now. While this node's lease is too old to trust, offered closes are dropped, even one already waiting for its commit permit, flushes are skipped, keeping their documents for the next sweep, and the other closes roll back.
- **Records.** A record tries again after 1 second, doubling up to 1 minute with a random spread, until the database answers: for a close, that it is recorded or that this node's writer is no longer the shard's; for a failed open or a prune, that the lease is given up. While the database doesn’t answer, it tries for ever: a record only changes a row this node still holds, so it is safe to try for ever, and it never makes a slot hung, so an outage makes no new shards. Lock-wait timeouts, deadlocks and lost connections count as no answer. Any other error the database answers counts, and after 10 in a row the slot is replaceable, with the reason logged, so the working set replaces it; the row is left alone, as the shard's files are sound, and the record goes on once a minute until it succeeds, or restart resets the row.
- **Hung work.** Nothing is cut short: writer IO can't be interrupted, and a close cut short would lose documents. The slot never gives up its lease of its own accord. If renewing it fails, the close for the lost lease waits behind the hung operation, and the lease check just before each commit is the fence. Each sweep warns, at most once a minute per slot, of work that has hung, and of any operation waiting for a permit longer than `maxCommitAge`, naming the shard, what is running and for how long; a health check lists such slots, so that an operator can restart the node.

### D5 The sweep

One sweep runs every minute, on every node, over that node's slots. It replaces the Index Writer Flush job and runs as the Index Writer Cache Sweep job on a 1-minute schedule. Its only database call is one query each run for shards whose replaced commits are due to be pruned, skipped if it fails, which also feeds the prunes that follow between runs; otherwise it only asks slots for operations, so it does no file IO and can't hang. For each slot it asks for:

1. **a flush** of an OPEN slot with uncommitted changes, added documents or purged ones, each of which the slot records, that has had no writes for `idleFlush` (5 minutes), or whose last commit is older than `maxCommitAge` (10 minutes);
2. **a close** of an OPEN slot with no users and no writes for `idleClose` (30 minutes), which also gives up its lease;
3. **closes for the open-writer limit.** While more than `maxOpenWriters` (100) are open, the least used OPEN slots with no users and no writes for at least `idleFlush` are offered a close. If there are none, the limit is exceeded with a warning rather than close writers in active use. Each open also checks the limit as it ends, and if as many other writers are OPEN, one background task offers the least used of them a close, so that a burst of opens, e.g. reprocessing across many partitions, can’t hold far more writers than the limit until the next sweep;
4. **a prune** of a shard its query found due, on a CLOSED slot, while the volume’s prune permit is free. A prune that ends starts the next due shard on its volume, so pruning keeps pace between sweeps. The query orders due shards by a hash of node and shard, so nodes don't all try the same ones.

The ceiling of 2 × `maxOpenWriters` is held by writer permits (D4), not by the sweep.

It also forgets CLOSED slots with nothing running, warns of hung work (D4), and warns, while a writer is open, when the time since it last did its work exceeds the longer of 2 minutes and `maxCommitAge`, as commits then wait on its schedule. The health check reports a sweep that hasn’t run for `maxCommitAge`, e.g. because its job is disabled, which a warning from the sweep itself can't, while staying healthy, as restarting the node would not make the job run. Only hung work makes the writers' health check unhealthy.

### D6 Choosing a shard

- **Facts stay where they are true.** The database holds each shard's status, document count, Lucene version, volume, lease, and when it was marked CORRUPT, in a new column; a shard marked by hand has no time and counts as old. The slot holds its running operation, oldest use and live document count. `ActiveShards` keeps only its last choice: the partition’s candidates, ranked, of which the first `shardsPerPartition` are chosen. Beside it, it keeps only what its warnings and the volume choice need: the volumes of shards that left at fault, for 24 hours, as the database may not yet say they are corrupt; when each hourly warning was last given; when the clash allowance was last reached; and the number of the choice whose top-up failed. It keeps no list of shards taken out, no busy times, no credit and no clash shards, and losing what it keeps when the choice expires is accepted.
- **Loading.** Each choice loads, in one query, the partition’s shards that aren’t DELETED and that this node could write: its own local shards, and shared shards no other node holds a lease on. From those rows and the slots it works out both the candidates and the count for the cap. If the query fails, the last choice is kept and the failure logged; with no last choice, the document fails as a node error.
- **Usable.** A shard is usable if it is of the current Lucene version, its volume is active and not full, it is local to this node or on a shared volume no other node holds a lease on, it is not full, its status is not CORRUPT, and its slot isn't replaceable. A shard with an operation running stays usable, so a document waits for it rather than make another. Whether its volume is suspect (D7) doesn’t matter here.
- **Counted.** A shard counts towards the cap if it is of the current Lucene version, its volume is active and neither full nor suspect, it is local to this node or on a shared volume no other node holds a lease on, it is not full, and either its status is not CORRUPT or it was marked CORRUPT less than 24 hours ago.
- **Choosing.** Usable shards are ranked: those already chosen first, then those open on this node, then local shards with most room, and shared shards by a hash of node and shard, so nodes try different ones first. The first `shardsPerPartition` are chosen. A partition that has extra shards winds back down, as only the chosen get documents.
- **When.** The set is chosen again every `shardListRefresh` (1 minute), when the index document’s shardsPerPartition or maxDocsPerShard changes, when this node deletes one of the partition’s shards (another node’s delete is seen at the next refresh), and when a chosen shard leaves or becomes replaceable, but at most once a second per partition, so a shard that stays unusable can't make every document choose again.
- **The partition lock** is held only while choosing and while making a shard, never while adding or waiting, and is taken with a time limit, so threads don’t queue behind a database call that has hung; only one thread chooses at a time; other threads carry on with the last choice meanwhile, and only a partition with no last choice waits for the first. A shard made while a choice’s query runs is kept by that choice. A shard that is made joins the candidates and the chosen set before the lock is released, so the next document sees it at once. Each choice has a number; a thread that finds the number has moved on since it last tried tries the new candidates before it asks for a shard to be made. Making a shard does no file IO under the lock: the open makes its directory. The volume is chosen from the database as it stands, never from a map that a volume rescan fills, so a rescan held up by a hung volume holds up no make and no operator’s change to a volume, and a volume made inactive, moved or deleted is never chosen. The rescan only stores each volume’s sizes; a second rescan skips rather than waits behind one that has hung. Free space can be up to one rescan old, as before.
- **Adding.** A document goes to the chosen shards in turn, starting from the next in rotation, and acts on each outcome as D3’s table says. While none takes it and no shard can be made, it tries again every 100 ms, for at most 2 × `busyShardWait` (1 minute) in all, so that a slot that has hung at `busyShardWait` can still be replaced for it, or `flushTimeout` while the busy shards are waiting for a permit (D4), without limit if that is zero or less; it then fails as a node error carrying the last failure. It fails at once when waiting can't help: no shard is left to write to, none is busy or being made, no shard made for a field type clash still waits for its document, no choice is being made or due, and the partition is at its cap.
- **Making a shard** happens only here: when fewer than `shardsPerPartition` usable shards are left to choose, and within the cap. Its volume is chosen as now, leaving out suspect volumes (D7), and, while another volume of the same kind is left, any volume on which a shard of the partition was marked CORRUPT in the last 24 hours. A new shard that is unusable at its open is marked CORRUPT, not deleted. One whose volume fails as it opens, e.g. not mounted, has nothing to keep, so it leaves at fault without being marked: it still counts towards the cap, its volume is avoided as a corrupt shard's is, and it is kept out of the chosen shards for a minute, as its row still says it is fine, after which the shards are chosen again to try it. A lease lost as it opens is not taken for a volume failure.
- **The cap.** No new shard is made for a partition while it has 2 × `shardsPerPartition` counted shards. A CORRUPT shard counts for 24 hours after it was marked, so a fault that breaks every new shard is held to 2 × `shardsPerPartition` new shards a day, and an old corruption never stops a partition. Shards of another Lucene version, on a full, inactive or suspect volume, or leased by another node don't count, so volumes filling, a hanging volume or other nodes at work never stop a partition. Each node keeps its own count, so a shared partition written by several nodes can have about 2 × `shardsPerPartition` shards per node writing it; two nodes may pass the cap at the same moment, which is accepted, as each node is still bounded.
- **Past the cap.** The document fails as a node error, naming the partition and the last failures, and its task goes back to the queue, uncounted, to be tried again after `taskRetryDelay`. The health check lists partitions at the cap and names any CORRUPT shards to delete. It stays healthy, as Stroom's own probes run every health check and restarting the node would not fix the cause: it says when a partition's tasks fail, as no usable shard is left or it is past its clash allowance, and lists one that goes on with fewer shards. Only a partition whose last choice reached a limit reads the database for it, and a warning names each partition at most once an hour. The cost is accepted: each retry indexes the task again, and purges what it added to other partitions, every `taskRetryDelay` until an operator fixes the cause. An untracked run past the cap fails with the same error, as it has no task to go back.
- **Field type clashes.** When every chosen shard refuses a document for a clash, the other usable candidates are tried, skipping busy ones; one that takes it swaps places with the chosen shard that refused it, so later documents of the new type go to it first. If none takes it and none is busy, a new shard is made outside the cap, as a clash shard, while the partition has fewer than 4 × `shardsPerPartition` counted shards; it stays an unchosen candidate until the document it was made for is in it, and then takes the place in the chosen set of the shard that refused, so the set keeps its size and no document of the old type can fix its field types first. If it refuses the document too, the document is refused and logged. Past that allowance, on an index with static fields the document fails as a node error, its task goes back to the queue, and the health check lists the partition; on a dynamic index, where the types come from the documents and could make shards without end, the document is refused and logged, as master does when a new shard also clashes. If a candidate is busy, the document waits as above. Nothing about clash shards is remembered, so the last choice expiring loses nothing.

### D7 Suspect volumes

New shards keep off a volume that is hanging (#834). A volume is suspect on this node while any of this node's slots on it has a file call that has hung (D2). It is worked out from the slots, so nothing is stored, and it clears itself when the hang ends. Slow work made of short calls never makes a volume suspect, and nor does the database; a replacement on a hung volume hangs at its open, which makes the volume suspect.

Being suspect affects only where new shards go and the count for the cap, never whether existing shards are used. A suspect volume gets no new shards, among volumes of the same kind, so a suspect shared volume never sends new shards to local volumes. Its shards don't count towards the cap, so a replacement for a hung shard can be made elsewhere. If every volume the choice would take from is suspect, no shard is made: a partition with chosen shards left goes on with them and warns at most once an hour, and one with none left fails the document as a node error, so its task goes back to the queue. A full volume is kept from new shards by its full state, as now. To move work off a volume, an operator marks it inactive. Other IO errors never make shards, as they keep the shard and fail the task, so they don't make a volume suspect. The health check lists suspect volumes, and a warning is logged when a volume becomes suspect.

### D8 Leases and other nodes

- The slot claims the lease as part of an open or a prune, and gives it up in a record, so a lease is never held without a slot that knows it. A prune’s claim leaves the row CLOSED and makes this node the shard's node, as claims do now; it needs a claim of its own in the database, and restart clears this node’s leases on CLOSED rows as it does on open ones. To another node a prune’s lease is a lease like any other: the shard leaves that node's set and doesn’t count towards its cap, so a node that dies mid-prune holds up no partition. A node may then make one extra shard during another node's prune, which winds down.
- A lost lease, reported by the renewal timer, asks the slot for a rollback, which needs no commit permit and takes the place of a commit waiting for one. Its tasks are put back by the recovery job, as now.
- A lease claim lost to another node gives the outcome “leaves”: the shard leaves this node's chosen set, as this node can't write it, and doesn’t count towards this node's cap. This node's own lease, too old to trust while renewals fail, gives a node error, as the database is the fault. This is what lets #6179 item 1 sweep purges from any node safely.
- Claims need no node-wide lock. A slot runs one operation at a time, so its own claims and records never overlap, and the lease service's lock, which kept a retried release from giving up a new claim, goes with its failed releases. Each claim is a short database call made outside every slot's lock, so it can't hold up a slot, and it is the database part of an open or prune, which never counts as hung.
- **Fencing is an accepted risk.** The lease is time-based. A writer checks it just before and after Lucene prepares a commit, and the directory refuses every file change once the lease can’t be trusted, but Lucene's lock is held in this process only, so a pause longer than the lease between the check and the commit is not fenced. Leases are trusted for only 75% of their length, which makes this very unlikely, and it is accepted rather than designed out. If it is ever wanted, the directory could publish each commit’s segments file only if no file of that name exists, which would turn the clash into a detected failure.
- **The open is fenced too.** The lease check is handed to the writer before Lucene opens, as Lucene deletes the files it finds in no commit as it opens, and another node’s writer may have written them. A writer’s row is marked OPEN, and a shard marked CORRUPT, only while this process still holds its lease, or while no process does for a shard with none.

### D9 Interrupts, shutdown and untracked runs

- **Writers can't be interrupted.** The writer's directory writes through `FileOutputStream` and syncs with `FileDescriptor.sync`, which an interrupt can't break. It reads through a `FileChannel` that it reopens if an interrupt closes it, so that other reads of the same file go on; a read of a file a merge has since deleted then fails for that reader alone. The searches that read through the writer go through the same directory. The writer also clears a pending interrupt around each of its calls and restores it afterwards.
- **Shutdown can't hang before the writer limits.** The task manager waits only up to `taskShutdownWait` (1 minute) for tasks that ignore termination, logs any still running and carries on. The slot map then stops: uses and opens are refused, every slot is asked to close, and every slot with a record to write to try again at once. Shutdown waits until every slot has ended or `shutdownTimeout` (10 minutes) has passed, and up to 1 minute more for records. A slot whose close isn't recorded is reset at the next startup, as now.
- **Untracked runs commit as they end.** A pipeline run without a processor task asks for a flush of each slot it wrote to as it finishes, so nothing it indexed depends on a later clean close. The run doesn’t wait for the flushes, so a slow or hung volume can't stall its end, e.g. a step.

### How each problem is solved

| # | Problem | Solved by |
| --- | --- | --- |
| P1 | Every failed pass makes a shard | D6: only `ActiveShards` makes shards, busy is waited for, and the cap bounds the shards a partition has that this node can write, corrupt ones for a day |
| P2 | Idle writers never close | D5: the sweep closes a slot after 30 minutes without writes; searches and purges don't count as writes |
| P3 | Eviction churn, multiplied shards stay | D5: only idle slots with no users are closed to keep under 100. D4: 200 writer permits are a hard ceiling, and each open waiting for one closes exactly one other writer. D6: only the chosen shards get documents, so extra shards wind down |
| P4 | Slow work inside shared locks | D2, D4: the slot's lock guards only its state, and slow work runs on a thread of its own. D6: the partition lock is never held while adding or waiting. D8: the lease service's lock goes |
| P5 | Nodes contend for shared shards | D6: shared shards are ranked by a hash of node and shard. D8: a lost claim makes the shard leave this node's set, without counting towards its cap. D3: a purge holds a lease for seconds |
| P6 | Broken shards are never marked | D3: a shard corrupt after a second look is marked CORRUPT, with the reason, and never chosen again |
| P7 | Index changes apply slowly | D6: the set is chosen again every minute, and at once on index changes and shard deletes |
| P8 | Shards left OPEN or CLOSING | D4: the slot writes its records until the database answers. D9: the shutdown limit leaves only what restart resets, as now |
| P9 | Silent loss without a task | D9: untracked runs flush as they end |
| P10 | Smaller races and leaks | D3: purges take a use, so they can't close a writer in use. D2: a failed open, an Error included, leaves no lease or Lucene writer behind |
| P11 | Interrupts kill writers | D9: writer file IO can't be interrupted, and pending interrupts are cleared around writer calls |
| P12 | Shutdown can hang before the writer limits | D9: the task manager's wait for tasks that ignore termination has a limit, and operation threads are daemons |

### What it changes in the code

The revision mostly removes code, and moves the triage of failures from `ActiveShards` into the slot. The slot map’s interface, `IndexShardWriterCache`, stays, so its callers change little.

| Class | Goes | Comes |
| --- | --- | --- |
| `IndexShardWriterCacheImpl` (about 1,360 lines) | Slot work on the shared pool, the close retry scheduler, the prune thread, and the records kept beside the slots: flushes under way and to follow, failing closes, corrupt shards to mark, and the flag for pruning. Shutdown’s repeated close requests and database retries | Asking slots for operations; writer permits for the ceiling and per-volume commit and prune permits, and threads started when an operation may run; the query for due prunes; stopping as state the slots read; the open-writer limit checked as each open ends; the hang check and health check |
| `ShardSlot` | The separate waits for an open, by a use and by a close; the six close variants; pruning borrowing OPENING; BROKEN, OPENING and CLOSING as stored states | Two states and one operation running and one waiting, with kind and start time; busy, hung, replaceable and full worked out; the last open’s result; a failed close’s rollback; records; the outcome of an add; the second look |
| `UninterruptibleFSDirectory` |  | The start time of each file call in flight, which hung is read from |
| `IndexShardLeases` | `failedReleases` and its retries, and its lock | Nothing: giving up a lease is the slot's record |
| `IndexShardStreamRecovery` | Purges that span sweep runs | Each shard purged in one run, taken in an order hashed by node and shard |
| `IndexShardDaoImpl` |  | A lease claim for prunes that leaves the row CLOSED; restart clearing this node’s leases on CLOSED rows; the due prunes in hashed order; when a shard was marked CORRUPT, in a new column |
| `ActiveShards` (about 900 lines) | The partition lock around adds; the triage of writer flags and exceptions; the lists of shards taken out and busy, busy times, the credit, and the reload’s merge | The last choice’s ranked candidates, worked out from facts; the cap and the clash allowance |
| `NewShardHistory` | All of it | Nothing |
| Volume choice for new shards |  | Suspect volumes, worked out from the slots, and volumes with a recent CORRUPT shard of the partition left out |

The slot and sweep tests that check behaviour carry over. The tests that drive the shared pool’s queue by hand are rewritten to wait for operations.

## Revision history

On 2026-12-17, four rounds of code review had kept finding bugs in the same places, so the design was revised before the branch was merged. The slot's states, the lease in the slot, the working set and its cap, outcomes by kind of failure and writer IO that interrupts can't break had held up. The findings gathered around two gaps:

| Gap | Found in the fourth round | Fixed in earlier rounds |
| --- | --- | --- |
| Slow work had no owner | Unrecorded closes retried one shard at a time, on the sweep’s and shutdown’s own threads, so a database outage held both for minutes per shard. One hung close turned off the open-writer limit for good. A close waiting for a stuck use said nothing. The purge sweep waited for the closes it caused. Flushes outside the sweep were never reported as slow. | An open waited on with no limit. The sweep closing too many writers, and the limiter not counting opens. Pruning stalling the sweep. A close given up after a fixed 5 minutes. |
| The working set kept its own records | Extra open shards rotated instead of winding down. A shard cleared by the corruption recheck was still dropped for good, and counted. No reload when a shard was deleted. A busy shard came back late, or at once in a race. A reload could spend credit twice. | A busy clash shard making another. The cap starting again when the set was rebuilt. Credit left after a reload. Credit left by a full clash shard. |

Each fix for these had added a flag, a map, a thread or a special case, and the bugs came back because the cause was never designed. The revision gave each slot its own slow work (D2, D4) and worked the working set out from facts (D6), which removes those records. Eight independent reviews of the revision followed, by a reviewer that had not seen the earlier findings:

1. The first agreed with both gaps, and corrected four points: a platform thread per operation rather than virtual threads; the partition lock held across adds and busy waits; a cap on the rate of making shards, which a long fault outlasts; and the triage of outcomes belonging in the slot.
2. The second found the revision covered every finding and removed complexity rather than moving it, and found seven gaps: a cap counting shards this node can't write; a full shard chosen again before its commit; volume faults raised by database errors; lease refusals kept as busy; clash shards remembered in a cache that expires; no rule for each request in each state; and the open-writer limit closing writers in active use.
3. The third checked coherence, found older text contradicting the revision, and six gaps: corrupt shards not bounded; a clash at the cap dropping documents; a database outage making a shard per partition; node-wide limits letting one hung volume hold up others; volume faults that latched; and hung uses nobody saw. It simplified the slot to three states and an operation.
4. The fourth found no deadlock, and two serious gaps: a clash shard made per document before the next choice, and a hung volume reaching the cap before its fault was seen. It simplified volume faults to suspect volumes worked out from the slots, and found the design’s text needed folding into one, which the design above now is.
5. The fifth found the folded design read as one and had no deadlock, and that four rules from the earlier rounds misfired: slow but healthy commits and second looks treated as hung, making shards and suspect volumes on a healthy system; suspect volumes making existing shards unusable; clash shards without bound on dynamic indexes, where the documents set the types; and sound shards marked CORRUPT after database errors. It also found the ceiling on writers was not a bound, a node dying mid-prune held up other nodes, and one old corruption could stop an unpartitioned index for good. It settled about fifteen smaller gaps, which the design above now states.

The sixth found the core sound and no deadlock, and five rules that misfired: the ceiling throwing work away under mass reprocessing; slow but healthy closes and second looks making a volume suspect; database time inside an open blamed on the volume; lock-wait timeouts counted as answered errors; and clash shards that dropped documents on static indexes and left the old shard tried first. It simplified the slot to two states, made every database write after a slot’s work one record operation, dropped the no-space rule, and started threads only when an operation may run. Its smaller points are settled in the design above.

The seventh found the core sound and no deadlock for the second round running, and kept V1-V41. It found three gaps: a use’s timer included the database work done inside it; a failed open had no way back to the document, so every retry opened again; and a hung flush was never warned of, nor a close queued behind it seen. It made the ceiling a writer permit with one close per waiting open, removed the lease service’s lock, and made prunes offers in a hashed order. Its smaller points are settled in the design above.

The eighth judged the design coherent and ready to implement, with no deadlock and nothing made worse. It replaced the timing of operations with the timing of each file call, which removed the patches V42 and V45 had added. It also stopped a purge from blocking on the writer’s lock behind a commit, kept ceiling closes off a hung volume’s idle writers, said what a failed close does, dropped opens nobody wants, and made prunes keep pace by chaining.

On 2026-12-18, once the revision was built, three independent reviews of the whole branch and a check of every rule against the code followed. About 170 of some 195 rules were built as written and proven by a test. Most of the rest were rules the revision changed in code built before it, which no revision stage named; the others were interactions the design left open. These were settled as the design now reads: a clash shard stays unchosen until its document is in; a flush is skipped while the lease is untrusted; a lost lease asks for a rollback; the slot asks for a corrupt shard’s second open itself; this node’s delete chooses the partition’s shards again; purges count as uncommitted changes for the sweep; a flush during a close’s record gets the close’s result; a record never waits; ActiveShards names what it keeps beside its choice; a partition whose volumes are all suspect goes on with the shards it has; only shardsPerPartition and maxDocsPerShard changes choose again; a missing or empty directory isn’t marked CORRUPT; and D9’s reads reopen a channel an interrupt closed. busyShardWait stays a fixed 30 seconds, not a setting, and the lease service keeps a set of the releases under way.

A last check of the whole branch on 2026-12-18 found only small faults, all fixed with a test that fails without the fix. A flush whose commit is given up for a lost lease reports failure. An Error after a writer opens still gives the writer to its slot. Only an unconditional close cancels an open waiting for its permit. A clash shard a choice picked while it was made is still held back. Retention deletes choose the partition’s shards again. A second look that can’t read the files neither marks nor clears the shard, so it doesn’t count towards marking it. A prune claim whose answer was lost is given up. The prune query has an index, and hashes an MD5 of node and shard, as CRC32 alone gave nodes with names of one length much the same order. Ceiling closes count a close queued behind a flush as soon to free a writer.

Accepted from that check, and left as they are: a document of a third field type takes a held-back clash shard; a no-answer database error doesn’t reset the count of answered errors; a chain of prunes can make shutdown wait its full minute; a shard’s document count in the database can drift from Lucene’s until its next commit; and the health check may run the choice query.

A review on 2026-12-19 checked the code against this design for parts no decision asks for. It found the code grown from 2,636 to 5,333 code lines in the lifecycle classes, almost all for decisions above. About 200 lines that served none were removed without changing behaviour: a commit of one shard that only tests called, the open it asked for, methods only tests used, a thread for records that can’t run off their operation’s thread, an adapter that only forwarded the slots’ calls, and duplicated checks for hung work, permit waits, the Lucene version and shared volumes. The open-writer limit checked at each open, which an earlier review fix had kept, is now in D5. Five design-level cuts were weighed and not taken, as each would reopen a gap a review closed: offers that never queue, blocking commit permits, no wait for a permit’s flush, clash shards refused as on master, and no second open for corruption.

An audit of the pull request on 2026-12-21 found nine gaps, all confirmed in the code. A new shard on a volume that couldn't be written failed every document of its partition until an operator marked the volume inactive: an empty shard whose volume fails as it opens now leaves at fault, so its volume is avoided and the cap still bounds the shards made, and a document that nothing could take fails at once rather than wait out 2 × `busyShardWait`. At the writer ceiling, a writer just opened for a document that had yet to retry looked least used and was closed first: it now goes last. One partition going on with fewer shards made the node unhealthy, and the check read the database for every partition: it is now unhealthy only while tasks fail, and reads only for partitions at a limit. A flush that joined an offered close was lost when the offer was dropped awaiting its permit; a lost lease race was logged as an error; a `flushTimeout` of zero still limited a document's wait; searches of closed shards timed file calls nothing read; and the changelog and `flushTimeout` text described earlier versions. All are fixed. Removed config keys were left as they are: retired settings are ignored except in YAML, where these are unlikely to be.

A breaking-change note tells admins who had changed the old cache size to set `maxOpenWriters`. As Stroom's Kubernetes operator and Docker stack probe every health check, the index checks are unhealthy only for hung work, which a restart ends; partitions at their cap, long permit waits and a late sweep are reported while they stay healthy. A second round found that several volumes failing at once can use up a partition's cap on empty shards before a volume that works is tried. This is accepted: the health check names the partition, and marking the failed volumes inactive frees the cap, as shards on them no longer count. Not counting such shards instead would make a shard for every document once every volume has failed, as new shards then go back to the avoided volumes.

### Decisions on the revision

| # | Question | Decided |
| --- | --- | --- |
| V1 | How is the number of new shards capped? | By how many counted shards a partition has, at most 2 × `shardsPerPartition`, not by how many were made in a window. This replaces the earlier per-window cap |
| V2 | What happens to the lease while an operation hangs? | It is never given up of the slot's own accord; the slot is warned of each minute and shown in a health check, so an operator can restart the node |
| V3 | Do new shards avoid a failing volume (#834)? | Yes, by suspect volumes (V20, V35). They only steer new shards and the cap count; operators mark a volume inactive to move work off it |
| V4 | When is the revision done? | Before the branch is merged |
| V5 | Which limit warns of hung work? | Revised by V35 and V45: the sweep warns of work that has hung, as D2 defines it, and of flushes past `flushTimeout` |
| V6 | Is the cap’s 2 × `shardsPerPartition` fixed or configurable? | Fixed, with no new property |
| V7 | What happens to a document past the cap? | Its task fails as a node error and goes back to the queue, uncounted, so nothing is dropped |
| V8 | Where are a volume’s faults kept? | Superseded by V20: nothing is stored |
| V9 | Which shards count towards the cap? | Current version, an active volume that is neither full nor suspect, not leased by another node, not full; CORRUPT shards for 24 hours after marking (V31) |
| V10 | Which faults count against a volume? | Superseded by V35 |
| V11 | How are field type clashes handled? | The other usable candidates are tried first, skipping busy ones, and one that takes the document swaps places with the chosen shard (V37); a new shard is made only if none takes it and none is busy, within the clash allowance (V28), and takes the refusing shard’s place (V48). Clash shards are not remembered |
| V12 | Is retrying for ever past the cap acceptable? | Yes, with the health check and an hourly warning naming the partition. Its cost, indexing and purging the task again every `taskRetryDelay`, is accepted |
| V13 | How is repeated corruption bounded? | CORRUPT shards count towards the cap for 24 hours (V31), a new shard unusable at open is marked CORRUPT, not deleted, and replacements avoid the volume for 24 hours while another exists (V41). The health check names the shards to delete |
| V14 | Is a clash shard held to the cap? | Revised by V28 |
| V15 | Does recording a close give up? | No: records retry until the database answers, and never make a slot hung. This revises R7. Answered errors are bounded by V29 and V38 |
| V16 | Are the limits on commits and prunes node-wide? | No, per volume (V21) |
| V17 | How many slot states are there? | Revised by V39: two, CLOSED and OPEN, and the running operation. A use never waits for an open: it answers busy, and the document’s retries cover it, with the last open’s result for a second (V44) |
| V18 | Are hung uses watched? | Yes: a use’s call into the writer running longer than `busyShardWait` has hung (V42), so the slot is replaceable, the sweep warns of it, and its volume is suspect |
| V19 | Is `maxOpenWriters` a hard limit? | Revised by V21 and V43 |
| V20 | How does the design know a volume is failing? | A volume is suspect while a slot on it has hung work (V35), worked out from the slots. Suspect volumes get no new shards, and their shards don't count towards the cap |
| V21 | What bounds open writers and commits? | 2 × `maxOpenWriters` writer permits (V43), and one permit of 8 per volume for every commit, flush or close, where waiting for a permit is never hung |
| V22 | What does a use get while the second look runs? | Busy, so no replacement is made unless the look has hung. A shard cleared twice within an hour is marked CORRUPT |
| V23 | What if the database keeps answering a close record with an error? | Revised by V29 and V38 |
| V24 | How is the design kept coherent? | The revision is folded into D1-D9, with one rule in one place, and this section keeps only its history |
| V25 | Which simplifications are taken? | Full worked out from the live document count; the outcomes `ActiveShards` acts on reduced to seven, with “leaves” for full, unusable, deleted and held elsewhere; choosing doesn't hurry a record; one rule for hung |
| V26 | Which small rules are added? | The health check names CORRUPT shards to delete; operation threads are daemons. The no-space rule is dropped (V40), and a prune lease is treated as any lease (V32) |
| V27 | When is work hung rather than slow? | Revised by V35 |
| V28 | How are clash shards bounded? | By an allowance up to 4 × `shardsPerPartition` counted shards. Past it, on a static index the task fails as a node error and the health check lists the partition; on a dynamic index, where the documents set the types, the document is refused and logged, as master does (V37) |
| V29 | What if the database keeps answering a record with an error? | After 10 answered errors in a row the slot is replaceable; the row is left alone, the record goes on once a minute, and restart resets it. Lock-wait timeouts, deadlocks and lost connections don't count (V38). The seventh review suggested keeping the slot busy instead; this was kept, as the replacement indexes normally until it closes and the cap bounds the build-up, whereas busy would stop the partition until a restart |
| V30 | Is the ceiling on open writers hard? | Yes, held by writer permits (V43) |
| V31 | How long do CORRUPT shards count towards the cap? | 24 hours after marking, so repeated corruption is held to 2 × `shardsPerPartition` new shards a day, and an old one never stops a partition |
| V32 | How does another node’s prune lease look? | Like any lease: the shard leaves this node’s set and doesn't count towards its cap, so a node dying mid-prune holds up no partition. An occasional extra shard during a prune is accepted |
| V33 | How were the fifth review’s smaller gaps settled? | As it recommended: OPENING and CLOSING stay as row statuses recording the operation; an untrusted own lease is a node error; a failed flush leaves the slot OPEN for the next sweep; a failed choice query keeps the last choice; a cleared slot is kept for an hour; offered closes are one rule; each choice has a number so a clash shard is made once |
| V34 | What does a document get at the ceiling? | Revised by V43: the open waits for a writer permit and asks for one close; a document behind any permit waits up to `flushTimeout`. The warning says to raise `maxOpenWriters` |
| V35 | What is hung work, and what makes a volume suspect? | Hung: a use’s writer call (V42) or the file part of an open past `busyShardWait`; a close, second look or prune past `flushTimeout`, a queued close timed from when it was asked behind its slot's flush (V45). Never a flush on its own, database work, a record or a permit wait. Only a hung use or open makes a volume suspect |
| V36 | How long does a document wait? | Up to 2 × `busyShardWait`, so a slot that has hung can be replaced in time for it; `flushTimeout` while the busy shards wait for a permit (V43) |
| V37 | What happens past the clash allowance, and to the old shard? | Static index: the task fails and the partition is listed in the health check; dynamic index: refused and logged. A candidate that takes a refused document swaps places with the chosen shard |
| V38 | Which database errors count towards the 10? | Only answered ones other than lock-wait timeouts, deadlocks and lost connections, which count as no answer |
| V39 | Is BROKEN a slot state? | No. Whether a shard can be used is a fact of its row; the slot has two states and one operation |
| V40 | Is “no space left” a suspect volume? | No: the volume’s full state already steers new shards |
| V41 | Which other small rules are settled? | Every database write after a slot's work is one record operation, which replaces the lease service’s failed releases; threads start when an operation may run; the purge does each shard in one run; a full shard is closed at once; a replacement avoids a volume with a recent CORRUPT shard of the partition; deletes count as uncommitted changes; a delete of a shard another node holds is refused and asked again; the sweep finds due prunes with one query; a prune’s claim leaves the row CLOSED |
| V42 | What is timed in a use? | Only its call into the writer. The database work in a use, saving the task’s row and the purge before writing, never counts as hung, so a lock-wait storm makes no volume suspect |
| V43 | How is the ceiling held? | By 2 × `maxOpenWriters` writer permits. An open waiting for one makes its slot busy and asks once for a close of the least recently written unused slot, which isn’t dropped on use, so one writer is closed per waiting open |
| V44 | How does a failed open reach the document? | The slot keeps its last open’s result for 1 second, and a use in that time gets it without a new open. It also spaces the second open of a shard found corrupt at open |
| V45 | How is a hung flush seen? | A flush past `flushTimeout` is warned of and listed in the health check, without making the slot replaceable; a close that isn’t an offer is timed from when it was asked while it waits behind its slot's flush |
| V46 | Does the lease service keep its lock? | No: it existed for failed releases, which records replace, and a slot's claims and records never overlap. The service keeps the renewal timer and each lease’s last renewal time |
| V47 | How are prunes run? | As offers, dropped on use, asked only while the volume’s prune permit is free, in an order hashed by node and shard so nodes don't race for the same ones |
| V48 | How were the seventh review’s smaller gaps settled? | A purge’s use retries as a document’s does; a clash shard takes the refusing shard’s place; other threads use the last choice while one chooses; a prune claim sets this node as the shard’s node; a close whose CLOSING can’t be written goes ahead and its record writes the result; the run’s own ends end a document as now; the health check flags a sweep that hasn’t run; the plan moved records into 2.2, split it, gave the harness several nodes, and added the purge’s single run |

Decisions from the eighth review, which revise V35, V42, V45 and V47 where they differ:

| # | Question | Decided |
| --- | --- | --- |
| V49 | How is hung work measured? | By file calls: a slot has hung while one of its file calls through the writer’s directory is in flight past `busyShardWait`, or `flushTimeout` for a sync. Database work, long commits of short calls, and waits for permits or the writer’s lock never count. This replaces the rules of V35, V42 and V45 for what is timed |
| V50 | What does a use that needs to purge get while a commit holds the writer? | Busy, rather than wait for the writer’s lock |
| V51 | Which slot does a waiting open close? | The least recently written unused slot, a writer opened in the last second and not yet written to last, leaving out suspect volumes, hung slots and volumes with no free commit permit; asked again if none qualifies or the close hasn’t started by the next sweep |
| V52 | What does a close do when its commit fails? | Rolls back and becomes CLOSED once recorded; recovery puts the tasks back, as now. With an untrusted lease, offers are dropped and other closes roll back |
| V53 | What happens to an open nobody wants any more? | An open waiting for a writer permit that no use has asked for within `busyShardWait` is dropped |
| V54 | How do prunes keep pace? | A prune that ends starts the next due one on its volume; the due query orders by a hash of node and shard. Prunes never wait, so they are not offers |
| V55 | How were the eighth review’s smaller gaps settled? | A close waits for uses in flight, which counts as running; an open waiting for a permit has its own table row; the first corrupt open answers busy and the slot is kept for the second; restart clears this node’s leases on CLOSED rows; a new column holds when a shard was marked CORRUPT, a hand-marked shard counting as old; the partition lock is taken with a time limit; D8 notes the directory’s fence |

### Plan for the revision

Each stage is committed with every test passing and its own regression tests written to fail first. The stages are not released apart, as the branch is merged only when all are done.

1. **The slot gives outcomes.** Adding through a slot returns the outcome, and `ActiveShards` acts on its seven behaviours. Behaviour is otherwise unchanged.
2. **Each slot runs its own slow work (D2, D4),** in five parts. Until stage 3.1 the first version’s `ActiveShards` still replaces any shard busy for 30 seconds, so these stages’ tests assert what the slot does; “no new shard” is tested from 3.1.
   1. A fault-injection harness for the tests of every later stage: a directory that fails, hangs or is slow on demand; a DAO that throws, answers with errors, or times out on locks; and several slot maps with their own instance ids over one DAO, standing for several nodes.
   2. Two states and one operation at a time, with records as the slot's own operation: the request table, busy, hung and replaceable worked out, the last open’s result, the Error during open, and records retried with no give-up while the database doesn't answer and replaceable after 10 answered errors. The old retry scheduler, the records beside the slots and the lease service’s failed releases and lock go. With it, a test for each cell of the request table, and the tests that a lock-wait storm makes nothing hung or replaceable and marks nothing CORRUPT, that a failing volume is opened once a second per shard, that an untrusted lease during an outage gives node errors, that a failed close rolls back, and that a purge during a commit answers busy.
   3. Offers, kinds of close, full shards closed at once, and uses refused once stopping; the single-run purge in `IndexShardStreamRecovery`, in hashed order; and the second look as part of the close, answering busy, with a second clearance within an hour. With it, the tests of a search across an idle close, a single-run purge of a closed shard, and a 40-second commit not counting as hung.
   4. Prunes with their own lease claim, chained on each volume, the query for due prunes in hashed order, restart clearing this node’s leases on CLOSED rows, and the prune thread removed. Until then the prune thread gives up its leases through records.
   5. Writer permits for the ceiling, per-volume commit and prune permits with threads started on the permit, daemon threads, shutdown, hung read from the directory’s file calls in flight, and the hang check and health check, including a sweep that hasn’t run. With it, the tests that hung closes on one volume don't hold up another, that a slot waiting for a permit is never hung, that a close queued behind a hung flush is seen, that 300 active partitions stay under the ceiling without failing their tasks and close one writer per waiting open, that ceiling closes skip a hung volume’s writers, that an open nobody wants is dropped, and that a hung close doesn't keep the JVM from exiting.
3. **The working set from facts (D6, D7),** in two parts:
   1. Choosing from facts, the usable and counted rules, suspect volumes and the volume choice that leaves them out, the cap with CORRUPT shards counted for a day, replacements avoiding a recently corrupt volume, the document’s wait, and the clash rule with its allowance, swap and choice numbers, with the partition lock released while waiting, as now. `NewShardHistory` and the credit go. The migration for when a shard was marked CORRUPT, with jOOQ regenerated, comes here. With it, the tests of a database outage and return making no new shards; a corruption the second look clears making none; extra open shards winding down across a reload; the cap through a long fault; repeated corruption held to the cap a day; a volume filling twice; a hung shared volume’s replacement going to another volume; a slow close making no volume suspect; three nodes on one shared partition; a node dying mid-prune; the last choice expiring with clash shards; a second type change at the cap; many clashing documents within one minute making one shard; types alternating on a dynamic index stopping at the allowance; the allowance on a static index failing the task; and a full shard before its commit.
   2. No partition lock while adding, and no file IO when making a shard, with their own concurrency tests.
4. **The rest:** the sweep’s schedule warning, and the test of an untracked run’s documents committed through a real writer.
5. **Fixes from the full review,** in three parts, each with its own regression tests: choosing and adding (the clash shard held back, a lost lease claim leaving, re-choice on delete, the cap’s count on leaving, the cache’s size); slots and the sweep (the open-writer limit closing only writers idle for idleFlush, ceiling closes skipping suspect volumes, the lost-lease rollback, offers and the untrusted lease, purges flushed, the flush action reporting unfinished shards, the corrupt shard’s second open); and the writer and database (the second look failing fast on one thread, the flush skipped while the lease is untrusted, an index for the choice query, undoing an open whose status write may have landed, a new shard unusable at open marked CORRUPT). With them, the tests the check found missing, including 300 active partitions under the ceiling.

## Original plan, carried out

This is the plan the first version was built to, kept as a record. Its D numbers, its five slot states and its per-window cap are those of the first design, which the Design section above replaces.

Six stages, each a commit that works and is tested on its own. The first three are small and stop the worst damage at once. The slot then comes before everything else, so the last two stages are built on it rather than on master's structures. Every stage has regression tests that fail before the change, and a review before the next stage starts.

| Stage | Change | Design | Solves | Size |
| --- | --- | --- | --- | --- |
| 0 | Writer file IO that can't be interrupted; the task manager's wait at shutdown has a limit; untracked runs flush as they end | D6 | P9, P11, P12 | small |
| 1 | Find writers to flush without counting it as a use, so idle writers expire after 1 hour | interim for D4 | P2 (partly) | small |
| 2 | A pass that failed only on busy writers waits and retries instead of making a shard; a lost lease claim is busy | interim for D5 | P1 (main cause), P5 (partly) | small |
| 3 | Shard slots replace the writer cache, `openShards` and the extra sets; the sweep replaces the flush job; leases and purges go through the slot | D1 to D4, D7 | P2, P4, P8, P10, and the shared state behind P3 and P6 | large |
| 4 | Outcomes from the slot: BROKEN shards marked CORRUPT, node errors fail the task, field type clash and broken-writer handling kept, new shards capped; refuse another node's local shard | D2, D5 | P1, P6, #6179 item 2 | medium |
| 5 | The working set: loaded every minute and on index changes, capped at `shardsPerPartition`, open shards first, shared order hashed, busy shards waited for then replaced | D5 | P3, P5, P7 | medium |

Stage 1's change goes away in stage 3, when the sweep takes over. Stage 2's goes away in stages 4 and 5. Both are kept because they stop most of the damage weeks before the slot lands.

**Tests that every stage keeps passing:** master's writer cache, lease and stream recovery tests (or their slot equivalents from stage 3), the Lucene shard IO tests, and the stroom-app `stroom.index.*` tests, which use the real writer cache.

**New tests by stage:**

- **Stage 0:** an interrupt during an add that writes a segment and during a commit leaves the writer open; a stuck writer task doesn't stop shutdown; an untracked run's documents are committed when it ends.
- **Stage 3:** concurrent opens, uses and closes of one slot; a close that can't be recorded is retried; a purge can't close a writer in use; a search survives an idle close.
- **Stages 4 and 5:** one document never makes more than one shard; the cap holds under a failing volume; a partition with ten extra shards winds back down to `shardsPerPartition`.

### Stage 3 in detail

Stages 0 to 2 are committed. Stage 3 replaces the inside of the writer cache with shard slots, but keeps its interface, `IndexShardWriterCache`, so that the twelve classes that call it change as little as possible. It is done in five commits. After each one the code compiles and every test passes.

| Step | Change | Removes | Adds |
| --- | --- | --- | --- |
| 3.1 | `ShardSlot`, with its five states, a short lock, the user count and a run-once close, plus its tests. Nothing uses it yet | nothing | `ShardSlot` (\~350 lines), `TestShardSlot` |
| 3.2 | `IndexShardWriterCacheImpl` becomes the slot map. Writing and purging go through `withWriter(shardId, action)`, which takes a use, runs the action and releases the use, so a close always waits for adds in progress. Searches get the writer only if the slot is OPEN, without taking a use | the Caffeine writer cache and `openShards`, `queuedCloses`, `pendingCloses` and the close retry executor | `withWriter`, `writerForSearch` |
| 3.3 | The sweep: flush after `idleFlush` or `maxCommitAge`, close after `idleClose`, keep to `maxOpenWriters`, retry unrecorded closes, forget idle CLOSED slots. The Index Writer Cache Sweep job runs it every minute, and the Index Writer Flush job goes | `flushAll`'s own bookkeeping, `flushingShardIds`, `flushAgainShardIds`, the Flush job | `ShardSweep` (\~200 lines), four properties |
| 3.4 | Leases move onto the slot. The lease service keeps only the renewal timer, and asks the slot map which leases to renew | `leasedShards`, the lease service's set of held leases, the lost-lease handler | a lease flag on the slot |
| 3.5 | `LuceneIndexShardWriter` loses its own count of adds in progress and its closing flag, as the slot now guarantees no add runs during a close. `WriterClosingException` goes, as BUSY from the slot replaces it | `adding`, `closing`, `IndexShardWriterCloseUtil`, `WriterClosingException` | nothing |

Progress on 2026-12-16:

- **3.1 done.** `ShardSlot` has its five states, uses, a close that runs once, a hold for pruning a closed shard, and retirement so that the sweep can drop a slot safely.
- **3.2 and 3.3 done together.** They could not be split: the Caffeine cache was what closed idle writers, so it could only go once the sweep replaced it. Writing goes through `withWriter`, and a writer found unusable is closed with `closeIfCurrent` after the use ends. Unrecorded closes are retried by the sweep, given up after 5 minutes only for leased shards (R7). `flushTimeout` now makes the sweep warn of flushes running longer than it. `closeAll()` closes every writer without stopping the node; the app tests use it between tests, as `shutdown()` has refused new writers since the stage 1 review fixes.
- **Left:** 3.4 (leases on the slot) and 3.5 (the Lucene writer's own add count and closing flag).

Callers that change:

- **`ActiveShards`** and **`IndexShardStreamRecovery`** write and purge through `withWriter`, and no longer close writers themselves. A writer that a document broke is closed by its slot.
- **The four searcher classes**, for the current and the old Lucene version, use `writerForSearch`.
- **`IndexShardManager`**, **`IndexConfigCacheEntityEventHandler`** and the two system info providers read the slot's state.
- **The mock writer cache** is rewritten on the same interface.

Configuration under `stroom.index.writer`:

- **New:** `idleFlush` (5 minutes), `idleClose` (30 minutes), `maxCommitAge` (10 minutes) and `maxOpenWriters` (100).
- **Removed:** `indexShardWriterCache`, the Caffeine cache's settings, which the slot map replaces; and `cache`, whose minimum, core and maximum items nothing reads even on master. Decided on 2026-12-16: both are removed outright, not kept as deprecated; the changelog says \`maxOpenWriters\` replaces \`indexShardWriterCache.maximumSize\`.

Tests: `TestIndexShardWriterCacheImpl` (1,162 lines) is split by what it tests. Its cases for opening, closing, leases, flush time limits and shutdown move to `TestShardSlot`, `TestShardSlots` and `TestShardSweep`. Cases for the Caffeine cache itself are dropped. The app's `stroom.index.*` tests run unchanged after every step.

### Size and simplicity

These figures were estimated from master's file sizes before any code was written, so expect ±30% on each.

| Stage | Main code added | Main code removed | Tests added | Tests removed |
| --- | --- | --- | --- | --- |
| 0 | \~230 | \~10 | \~350 | 0 |
| 1 | \~10 | \~5 | \~60 | 0 |
| 2 | \~40 | \~10 | \~100 | 0 |
| 3 | \~950 | \~1,400 | \~1,250 | \~1,300 |
| 4 | \~150 | \~120 | \~250 | \~50 |
| 5 | \~250 | \~300 | \~600 | \~450 |
| **Total** | **\~1,630** | **\~1,845** | **\~2,600** | **\~1,800** |

Overall the main code shrinks by about 200 lines and the tests grow by 800 to 1,100.

Stage 0 was done on 2026-12-16 in commit `8e813c8871`. It added 654 lines of main code, about three times the estimate, and 372 lines of tests. Most of the extra is the interrupt-safe directory: it has to read files as well as write them, because a search that is stopped would otherwise close a file the writer shares. With its comments it came to about 330 lines rather than 150. That puts the whole plan's main code at roughly level, rather than 200 lines smaller.

Stage 3 is the biggest change. `IndexShardWriterCacheImpl` (971 lines) and its 1,162-line test go. In their place come the slot (\~350 lines), the slot map (\~150) and the sweep (\~200), each with focused tests. `IndexShardLeases` keeps only the renewal timer, about half its size. `LuceneIndexShardWriter` loses its own count of adds in progress and its closing flag.

The code gets simpler because:

- **Nine trackers become one owner.** The state machine, the user count and the lease flag live in one small class instead of three classes kept in step by hand.
- **No work is nested inside the cache's own locks.** Opening and closing inside Caffeine's `compute`, inside another map's `compute`, is what caused #6226. That class of deadlock can't happen.
- **New shards and flush timing each come from one place.** Topping up the working set is the only path that makes a shard. The sweep alone decides when writers flush and close.

It gets no simpler in three places:

- **Stage 0 adds about 150 lines of fiddly file IO** to make writers safe from interrupts.
- **`ActiveShards` gets more explicit rather than smaller.** The outcome table, the cap on new shards and the busy wait are written out where today they emerge from a loop.
- **Stages 1 and 2 are interim.** Their roughly 50 lines are removed again by stages 3 to 5.

## Decisions

Twelve questions were decided on 2026-12-15. Eight more choices, R1 to R8, follow from them and were confirmed on 2026-12-16.

### Decided

| # | Question | Decision |
| --- | --- | --- |
| Q1 | Which issue? | [#6179](https://github.com/gchq/stroom/issues/6179) |
| Q2 | Idle times | Flush after 5 minutes without writes, close after 30, both configurable |
| Q3 | When new shards for a partition reach the cap | The document fails with an error naming the partition and the last failures; the task goes back to the queue |
| Q4 | Mark unusable shards CORRUPT automatically? | Yes, with the reason in the log and the shard list, but only once a second look also finds it corrupt: a shard found corrupt at open is opened once more, and one found corrupt as it was written to has its files’ checksums read again once its writer closes. A read that failed for a moment, e.g. of a network volume, then no longer retires a good shard |
| Q5 | Does a node-wide error fail the task? | Yes |
| Q6 | How many local shards stay in use? | At most `shardsPerPartition`, open shards first, then those with most room |
| Q7 | 7.14 as well? | No, master only |
| Q8 | When is the shard slot built? | Straight after stages 0 to 2, as stage 3 |
| Q9 | Settle the research gaps first? | Yes; done, see Research |
| Q10 | Protect writers from interrupts how? | Directory IO that can't be interrupted, plus clearing pending interrupts around writer calls |
| Q11 | Fix the shutdown hang before the writer limits how? | The task manager waits only up to a limit for tasks that ignore termination |
| Q12 | Where do Q10 and Q11 go? | Stage 0 |

### Confirmed with the design

| # | Choice | Why |
| --- | --- | --- |
| R1 | The Index Writer Flush job goes; the Index Writer Cache Sweep job runs every minute and does the flushing | One sweep decides both flush and close from the same last-write time |
| R2 | `maxCommitAge` of 10 minutes commits a busy shard at least that often | Keeps today's commit cadence, so as much is lost on a crash as now |
| R3 | A Lucene tragic error caused by corruption closes the writer for a second look, which marks the shard CORRUPT if it finds the corruption (D3). One caused by an IO error is a node error: the task fails and the shard is kept | Refines Q4. A full or failing disk isn't the shard's fault, and marking every shard on it CORRUPT would lose them |
| R4 | Untracked runs queue a flush of the shards they wrote to as they end, without waiting for it | Solves P9 at the cost of one commit per untracked run, which are rare |
| R5 | Searches don't count as a use, so a writer can close during a search | Checked: a running search keeps its reader; new searches read the directory |
| R6 | New property `taskShutdownWait`, default 1 minute | The limit for Q11 |
| R7 | Revised by V15: a slot retries the record of its close until the database answers, with no give-up for any shard. (Was: retried every minute, stopping for shared shards once the lease had lapsed) | Replaces master's 5-minute give-up, which left local shards OPEN (P8) |
| R8 | Revised by V35: a shard leaves the working set only once its work has hung (D2), and stays in the database | A stuck shard can't stop its partition, and returns at a later reload once its slot is no longer busy |

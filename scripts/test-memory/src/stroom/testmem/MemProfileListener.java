/*
 * Copyright 2026 Crown Copyright
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at
 *
 *     http://www.apache.org/licenses/LICENSE-2.0
 *
 * Unless required by applicable law or agreed to in writing, software
 * distributed under the License is distributed on an "AS IS" BASIS,
 * WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
 * See the License for the specific language governing permissions and
 * limitations under the License.
 */

package stroom.testmem;

import org.junit.platform.engine.TestExecutionResult;
import org.junit.platform.engine.support.descriptor.ClassSource;
import org.junit.platform.launcher.TestExecutionListener;
import org.junit.platform.launcher.TestIdentifier;
import org.junit.platform.launcher.TestPlan;

import java.io.IOException;
import java.io.PrintWriter;
import java.lang.management.BufferPoolMXBean;
import java.lang.management.GarbageCollectorMXBean;
import java.lang.management.ManagementFactory;
import java.lang.management.MemoryUsage;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicLong;

/// Records the memory use of each test class and test method, one CSV file per test JVM.
/// Registered by ServiceLoader, so it only runs when its jar is on the test runtime classpath
/// (see init.gradle). Does nothing unless the system property `memprofile.dir` is set.
public class MemProfileListener implements TestExecutionListener {

    private static final String HEADER = String.join(",",
            "kind", "pid", "class", "test", "start_ms", "end_ms", "result",
            "rss_start_kb", "rss_end_kb", "rss_peak_kb", "rss_anon_end_kb", "rss_file_end_kb",
            "rss_shmem_end_kb", "hwm_kb", "heap_used_end_kb", "heap_peak_kb", "heap_committed_kb",
            "heap_after_gc_kb", "nonheap_used_kb", "direct_kb", "mapped_kb", "threads",
            "tmp_free_start_kb", "tmp_free_end_kb", "nmt_committed_kb", "nmt", "gc_count", "gc_ms");

    private final Map<String, Span> spans = new ConcurrentHashMap<>();
    private final AtomicLong peakRss = new AtomicLong();
    private final AtomicLong peakHeap = new AtomicLong();
    private PrintWriter out;
    private Thread sampler;
    private volatile boolean running;
    private boolean gcAtClassEnd;
    private boolean nmt;
    private long pid;
    private Path tmpDir;

    @Override
    public void testPlanExecutionStarted(final TestPlan testPlan) {
        final String dir = System.getProperty("memprofile.dir");
        if (dir == null || dir.isBlank()) {
            return;
        }
        pid = ProcessHandle.current().pid();
        gcAtClassEnd = Boolean.parseBoolean(System.getProperty("memprofile.gc", "true"));
        nmt = Boolean.parseBoolean(System.getProperty("memprofile.nmt", "false"));
        tmpDir = Path.of(System.getProperty("java.io.tmpdir"));
        try {
            final Path path = Path.of(dir).resolve("jvm-" + pid + "-" + System.nanoTime() + ".csv");
            Files.createDirectories(path.getParent());
            out = new PrintWriter(Files.newBufferedWriter(path), true);
            out.println(HEADER);
        } catch (final IOException e) {
            System.err.println("MemProfileListener: unable to open output: " + e);
            return;
        }
        running = true;
        final long intervalMs = Long.getLong("memprofile.intervalMs", 200L);
        sampler = Thread.ofPlatform().daemon().name("mem-profile-sampler").start(() -> {
            while (running) {
                peakRss.accumulateAndGet(readStatus().getOrDefault("VmRSS", 0L), Math::max);
                peakHeap.accumulateAndGet(heap().getUsed() / 1024, Math::max);
                try {
                    Thread.sleep(intervalMs);
                } catch (final InterruptedException e) {
                    return;
                }
            }
        });
    }

    @Override
    public void testPlanExecutionFinished(final TestPlan testPlan) {
        running = false;
        if (out != null) {
            out.close();
        }
    }

    @Override
    public void executionStarted(final TestIdentifier id) {
        if (out == null || !isTracked(id)) {
            return;
        }
        final long rss = readStatus().getOrDefault("VmRSS", 0L);
        // Peaks are per JVM, and test classes do not run concurrently here (JUnit parallel
        // execution is off), so a class or test resets them when it starts.
        peakRss.set(rss);
        peakHeap.set(heap().getUsed() / 1024);
        spans.put(id.getUniqueId(), new Span(System.currentTimeMillis(), rss, tmpFreeKb(), gcCount(), gcMs()));
    }

    @Override
    public void executionFinished(final TestIdentifier id, final TestExecutionResult result) {
        if (out == null || !isTracked(id)) {
            return;
        }
        final Span span = spans.remove(id.getUniqueId());
        if (span == null) {
            return;
        }
        final boolean isClass = !id.isTest();
        final Map<String, Long> status = readStatus();
        final long rssEnd = status.getOrDefault("VmRSS", 0L);
        final long rssPeak = Math.max(peakRss.get(), rssEnd);
        final long heapPeak = Math.max(peakHeap.get(), heap().getUsed() / 1024);
        final MemoryUsage heap = heap();
        final long gcCountEnd = gcCount();
        final long gcMsEnd = gcMs();
        long heapAfterGc = -1;
        if (isClass && gcAtClassEnd) {
            System.gc();
            heapAfterGc = heap().getUsed() / 1024;
        }
        String nmtSummary = "";
        long nmtCommitted = -1;
        if (isClass && nmt) {
            final String[] parsed = nmtSummary();
            nmtCommitted = Long.parseLong(parsed[0]);
            nmtSummary = parsed[1];
        }
        final List<Object> values = List.of(
                isClass ? "CLASS" : "TEST",
                pid,
                className(id),
                isClass ? "" : id.getDisplayName(),
                span.startMs(),
                System.currentTimeMillis(),
                result.getStatus(),
                span.rssStartKb(),
                rssEnd,
                rssPeak,
                status.getOrDefault("RssAnon", 0L),
                status.getOrDefault("RssFile", 0L),
                status.getOrDefault("RssShmem", 0L),
                status.getOrDefault("VmHWM", 0L),
                heap.getUsed() / 1024,
                heapPeak,
                heap.getCommitted() / 1024,
                heapAfterGc,
                ManagementFactory.getMemoryMXBean().getNonHeapMemoryUsage().getUsed() / 1024,
                bufferPoolKb("direct"),
                bufferPoolKb("mapped"),
                Thread.activeCount(),
                span.tmpFreeStartKb(),
                tmpFreeKb(),
                nmtCommitted,
                nmtSummary,
                gcCountEnd - span.gcCountStart(),
                gcMsEnd - span.gcMsStart());
        final StringBuilder sb = new StringBuilder();
        for (final Object value : values) {
            if (!sb.isEmpty()) {
                sb.append(',');
            }
            sb.append(csv(String.valueOf(value)));
        }
        synchronized (this) {
            out.println(sb);
        }
    }

    private static boolean isTracked(final TestIdentifier id) {
        if (id.isTest()) {
            return true;
        }
        // Top level class containers only, not @Nested classes or parameterised containers
        return id.getSource().filter(ClassSource.class::isInstance).isPresent()
               && id.getParentId().map(parent -> !parent.contains("[class:")
                                                 && !parent.contains("[nested-class:")).orElse(true);
    }

    private static String className(final TestIdentifier id) {
        final String uniqueId = id.getUniqueId();
        final int start = uniqueId.indexOf("[class:");
        if (start < 0) {
            return id.getDisplayName();
        }
        final int end = uniqueId.indexOf(']', start);
        return uniqueId.substring(start + "[class:".length(), end);
    }

    private static MemoryUsage heap() {
        return ManagementFactory.getMemoryMXBean().getHeapMemoryUsage();
    }

    private static long gcCount() {
        long total = 0;
        for (final GarbageCollectorMXBean gc : ManagementFactory.getGarbageCollectorMXBeans()) {
            total += Math.max(0, gc.getCollectionCount());
        }
        return total;
    }

    private static long gcMs() {
        long total = 0;
        for (final GarbageCollectorMXBean gc : ManagementFactory.getGarbageCollectorMXBeans()) {
            total += Math.max(0, gc.getCollectionTime());
        }
        return total;
    }

    private static long bufferPoolKb(final String name) {
        for (final BufferPoolMXBean pool : ManagementFactory.getPlatformMXBeans(BufferPoolMXBean.class)) {
            if (pool.getName().equals(name)) {
                return pool.getMemoryUsed() / 1024;
            }
        }
        return -1;
    }

    private long tmpFreeKb() {
        try {
            return Files.getFileStore(tmpDir).getUsableSpace() / 1024;
        } catch (final IOException e) {
            return -1;
        }
    }

    private static Map<String, Long> readStatus() {
        final Map<String, Long> map = new ConcurrentHashMap<>();
        try {
            for (final String line : Files.readAllLines(Path.of("/proc/self/status"))) {
                final int colon = line.indexOf(':');
                if (colon > 0 && line.endsWith(" kB")) {
                    final String value = line.substring(colon + 1, line.length() - 3).trim();
                    map.put(line.substring(0, colon), Long.parseLong(value));
                }
            }
        } catch (final IOException | RuntimeException e) {
            // Not Linux, leave it empty
        }
        return map;
    }

    // Returns {total committed KB, "category=KB;..."} from the JVM's native memory tracking,
    // which needs -XX:NativeMemoryTracking=summary.
    private static String[] nmtSummary() {
        try {
            final javax.management.ObjectName name =
                    new javax.management.ObjectName("com.sun.management:type=DiagnosticCommand");
            final String text = (String) ManagementFactory.getPlatformMBeanServer().invoke(
                    name,
                    "vmNativeMemory",
                    new Object[]{new String[]{"summary", "scale=KB"}},
                    new String[]{String[].class.getName()});
            long total = -1;
            final StringBuilder sb = new StringBuilder();
            for (final String raw : text.split("\n")) {
                final String line = raw.trim();
                if (line.startsWith("Total:")) {
                    total = committed(line);
                } else if (line.startsWith("-") && line.contains("(reserved=")) {
                    final String category = line.substring(1, line.indexOf('(')).trim();
                    final long kb = committed(line);
                    if (kb >= 1024) {
                        if (!sb.isEmpty()) {
                            sb.append(';');
                        }
                        sb.append(category).append('=').append(kb);
                    }
                }
            }
            return new String[]{String.valueOf(total), sb.toString()};
        } catch (final Exception e) {
            return new String[]{"-1", ""};
        }
    }

    private static long committed(final String line) {
        final int start = line.indexOf("committed=");
        if (start < 0) {
            return -1;
        }
        int end = start + "committed=".length();
        while (end < line.length() && Character.isDigit(line.charAt(end))) {
            end++;
        }
        return Long.parseLong(line.substring(start + "committed=".length(), end));
    }

    private static String csv(final String value) {
        if (value.contains(",") || value.contains("\"") || value.contains("\n")) {
            return "\"" + value.replace("\"", "\"\"").replace("\n", " ") + "\"";
        }
        return value;
    }

    private record Span(long startMs, long rssStartKb, long tmpFreeStartKb, long gcCountStart, long gcMsStart) {

    }
}

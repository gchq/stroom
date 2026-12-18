/*
 * Copyright 2025 Crown Copyright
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

package stroom.util.concurrent;

import stroom.test.common.PerformanceTest;
import stroom.util.concurrent.UniqueId.NodeType;
import stroom.util.logging.DurationTimer;
import stroom.util.logging.LambdaLogger;
import stroom.util.logging.LambdaLoggerFactory;
import stroom.util.shared.ModelStringUtil;

import org.assertj.core.api.Assertions;
import org.junit.jupiter.api.Disabled;
import org.junit.jupiter.api.Test;

import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.stream.IntStream;

import static org.assertj.core.api.Assertions.assertThat;

class TestUniqueIdGenerator {

    private static final LambdaLogger LOGGER = LambdaLoggerFactory.getLogger(TestUniqueIdGenerator.class);

    @Test
    void testBadNodeId() {
        Assertions.assertThatThrownBy(
                        () -> {
                            new UniqueIdGenerator(NodeType.PROXY, "foo bar");
                        }).isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("must match the pattern");
    }

    @Test
    void simple() {
        final UniqueIdGenerator generator = new UniqueIdGenerator(NodeType.PROXY, "node1");
        ThreadUtil.sleep(20);
        final UniqueId uniqueId = generator.generateId();

        final String str = uniqueId.toString();
        LOGGER.info("uniqueId: {}", uniqueId);
        assertThat(str)
                .contains(String.valueOf(uniqueId.getEpochMs()));
        assertThat(str)
                .contains(String.valueOf(uniqueId.getSequenceNo()));
        assertThat(str)
                .contains(uniqueId.getNodeId());
    }

    @Test
    void parse() {
        final UniqueIdGenerator generator = new UniqueIdGenerator(NodeType.PROXY, "node1");
        final UniqueId uniqueId1 = generator.generateId();

        final String str = uniqueId1.toString();

        final UniqueId uniqueId2 = UniqueId.parse(str);

        assertThat(uniqueId2)
                .isEqualTo(uniqueId1);
    }

    @Test
    void multiThreadUniqueness() {
        // A fixed number of threads, so the test does the same work and uses the same memory on
        // any machine. Together they make far more than MAX_SEQUENCE_NO ids a millisecond, so the
        // sequence number overflows into the next millisecond many times.
        final int threads = 8;
        final int iterations = 20_000;
        final UniqueIdGenerator generator = new UniqueIdGenerator(NodeType.PROXY, "node1");
        // Every id comes from the same node, so the time and sequence number identify it. Keeping
        // those as one long, rather than the ids themselves, keeps the test's memory small.
        final Set<Long> seen = ConcurrentHashMap.newKeySet();
        final AtomicInteger duplicateCount = new AtomicInteger();
        final CountDownLatch startLatch = new CountDownLatch(threads);
        final DurationTimer timer = DurationTimer.start();

        try (final ExecutorService executorService = Executors.newFixedThreadPool(threads)) {
            final List<CompletableFuture<Void>> futures = new ArrayList<>(threads);
            for (int i = 0; i < threads; i++) {
                futures.add(CompletableFuture.runAsync(() -> {
                    startLatch.countDown();
                    ThreadUtil.await(startLatch);
                    for (int iteration = 0; iteration < iterations; iteration++) {
                        final UniqueId uniqueId = generator.generateId();
                        final long key = uniqueId.getEpochMs() * (UniqueIdGenerator.MAX_SEQUENCE_NO + 1)
                                         + uniqueId.getSequenceNo();
                        if (!seen.add(key)) {
                            duplicateCount.incrementAndGet();
                        }
                    }
                }, executorService));
            }
            // join() rethrows anything a thread threw, so a failure there fails the test
            futures.forEach(CompletableFuture::join);
        }

        final int totalCount = iterations * threads;
        final Duration duration = timer.get();
        LOGGER.info("Generated {} uniqueIds in {}", ModelStringUtil.formatCsv(totalCount), duration);

        assertThat(duplicateCount)
                .hasValue(0);
        assertThat(seen)
                .hasSize(totalCount);
    }

    /**
     * On a 12 core/24 thread cpu, I get about 4mil ops/sec
     */
    @PerformanceTest
    @Disabled // Manual perf test only
    @Test
    void testPerf() {
        final UniqueIdGenerator uniqueIdGenerator = new UniqueIdGenerator(NodeType.STROOM, "stroom1");

        final int iterations = 10_000_000;
        final String[] arr = new String[iterations];

        final DurationTimer timer = DurationTimer.start();
        IntStream.range(0, iterations)
                .parallel()
                .forEach(i -> {
                    final String str = uniqueIdGenerator.generateId().toString();
                    arr[i] = str;
                });

        final Duration duration = timer.get();
        LOGGER.info("time: {}, {} ops/sec",
                duration,
                iterations / ((double) duration.toMillis() / 1000));

        for (int i = 0; i < iterations; i++) {
            Assertions.assertThat(arr[i])
                    .isNotNull()
                    .isNotBlank();
        }
    }
}

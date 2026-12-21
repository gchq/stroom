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

package stroom.index.impl;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.Mockito;

import static org.assertj.core.api.Assertions.assertThat;

class TestUntrackedIndexRunTracker {

    private IndexShardWriterCache indexShardWriterCache;
    private UntrackedIndexRunTracker tracker;

    @BeforeEach
    void setUp() {
        indexShardWriterCache = Mockito.mock(IndexShardWriterCache.class);
        tracker = new UntrackedIndexRunTracker(indexShardWriterCache);
    }

    @Test
    void testEnd_commitsEachShardWrittenToOnce() {
        tracker.added(1, "writer1");
        tracker.added(1, "writer1");
        tracker.added(2, "writer2");

        tracker.end();

        Mockito.verify(indexShardWriterCache).flushInBackground(1);
        Mockito.verify(indexShardWriterCache).flushInBackground(2);
        Mockito.verifyNoMoreInteractions(indexShardWriterCache);
    }

    @Test
    void testEnd_nothingWritten_commitsNothing() {
        tracker.addFailed(1, "writer1");

        tracker.end();

        assertThat(tracker.hasWritten()).isFalse();
        Mockito.verifyNoInteractions(indexShardWriterCache);
    }

    @Test
    void testEnd_oneShardFails_othersStillCommitted() {
        tracker.added(1, "writer1");
        tracker.added(2, "writer2");
        Mockito.doThrow(new RuntimeException("disk full")).when(indexShardWriterCache).flushInBackground(1);

        tracker.end();

        Mockito.verify(indexShardWriterCache).flushInBackground(1);
        Mockito.verify(indexShardWriterCache).flushInBackground(2);
    }

    @Test
    void testEnd_secondEndCommitsNothingMore() {
        tracker.added(1, "writer1");
        assertThat(tracker.hasWritten()).isTrue();

        tracker.end();
        tracker.end();

        Mockito.verify(indexShardWriterCache, Mockito.times(1)).flushInBackground(1);
    }
}

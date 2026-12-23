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

import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;

class TestPermits {

    private final List<String> granted = new ArrayList<>();

    @Test
    void testTakenAtOnceWhileFree() {
        final Permits permits = new Permits(2);

        assertThat(permits.acquireOrWait(grant("a"))).isTrue();
        assertThat(permits.acquireOrWait(grant("b"))).isTrue();

        assertThat(permits.getFree()).isZero();
        assertThat(granted).isEmpty();
    }

    @Test
    void testWaitersGivenPermitsFirstComeFirstServed() {
        final Permits permits = new Permits(1);
        permits.acquireOrWait(grant("held"));
        assertThat(permits.acquireOrWait(grant("a"))).isFalse();
        assertThat(permits.acquireOrWait(grant("b"))).isFalse();

        permits.release();
        assertThat(granted).containsExactly("a");
        permits.release();
        assertThat(granted).containsExactly("a", "b");
        permits.release();

        assertThat(permits.getFree()).isOne();
        assertThat(permits.getWaiting()).isZero();
    }

    @Test
    void testNothingJumpsTheQueue_whileWorkWaits() {
        final Permits permits = new Permits(1);
        permits.acquireOrWait(grant("held"));
        permits.acquireOrWait(grant("a"));
        permits.setCapacity(1);

        // A permit released goes to the work waiting, not to the next asking.
        permits.release();
        assertThat(permits.acquireOrWait(grant("b"))).isFalse();
        assertThat(granted).containsExactly("a");
    }

    @Test
    void testRaisedCapacity_grantsTheWorkWaiting() {
        final Permits permits = new Permits(1);
        permits.acquireOrWait(grant("held"));
        permits.acquireOrWait(grant("a"));
        permits.acquireOrWait(grant("b"));

        permits.setCapacity(2);

        assertThat(granted).containsExactly("a");
        assertThat(permits.getWaiting()).isOne();
        assertThat(permits.getFree()).isZero();
    }

    @Test
    void testLoweredCapacity_permitsReleasedAreNotGivenOutAgainUntilWithinIt() {
        final Permits permits = new Permits(3);
        permits.acquireOrWait(grant("x"));
        permits.acquireOrWait(grant("y"));
        permits.acquireOrWait(grant("z"));
        permits.acquireOrWait(grant("a"));

        permits.setCapacity(1);
        assertThat(permits.getFree()).isEqualTo(-2);

        permits.release();
        permits.release();
        // Still at the capacity, with the waiting work given none.
        assertThat(granted).isEmpty();
        permits.release();
        assertThat(granted).containsExactly("a");
    }

    @Test
    void testGrantThatFails_passesThePermitOnWithoutFailingTheRelease() {
        final Permits permits = new Permits(1);
        permits.acquireOrWait(grant("held"));
        permits.acquireOrWait(() -> {
            throw new IllegalStateException("no thread");
        });
        permits.acquireOrWait(grant("b"));

        permits.release();

        assertThat(granted).containsExactly("b");
    }

    private Runnable grant(final String name) {
        return () -> granted.add(name);
    }
}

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

import stroom.util.logging.LambdaLogger;
import stroom.util.logging.LambdaLoggerFactory;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Deque;
import java.util.List;

/// A number of permits, e.g. the writer permits that hold the ceiling on open writers, or a volume's commit
/// permits (D4). Work that can't have a permit at once waits in a queue, holding no thread, and is given one,
/// first come first served, as one is released. Giving a permit runs the waiting work's grant, which is to
/// start it on a thread of its own, so it must not wait, and the caller of [#release()] must hold no lock that
/// the work takes. While more permits are held than there are, e.g. as the capacity has been lowered, those
/// released are not given out again.
final class Permits {

    private static final LambdaLogger LOGGER = LambdaLoggerFactory.getLogger(Permits.class);

    private final Deque<Runnable> waiting = new ArrayDeque<>();
    private int capacity;
    // May be negative while the capacity has been lowered below the permits held.
    private int free;

    /// @param capacity How many permits there are.
    Permits(final int capacity) {
        this.capacity = capacity;
        this.free = capacity;
    }

    /// Takes a permit if one is free and nothing is waiting for one, or else queues the grant, which is run with
    /// a permit held once one is released.
    ///
    /// @param grant Run, holding a permit, if the permit was not taken at once. It must not wait.
    /// @return True if a permit was taken at once, false if the grant waits for one.
    synchronized boolean acquireOrWait(final Runnable grant) {
        if (free > 0 && waiting.isEmpty()) {
            free--;
            return true;
        }
        waiting.add(grant);
        return false;
    }

    /// Gives a permit back, passing it to the work waiting longest, if any.
    void release() {
        final Runnable next;
        synchronized (this) {
            if (free < 0) {
                // More are held than there now are, so this one is not given out again.
                free++;
                return;
            }
            next = waiting.poll();
            if (next == null) {
                free++;
                return;
            }
        }
        grant(next);
    }

    /// Changes how many permits there are, e.g. as maxOpenWriters has been changed. The permits held are kept,
    /// and those over a lowered capacity are not given out again as they are released.
    ///
    /// @param capacity How many permits there are.
    void setCapacity(final int capacity) {
        final List<Runnable> grants = new ArrayList<>();
        synchronized (this) {
            if (capacity == this.capacity) {
                return;
            }
            free += capacity - this.capacity;
            this.capacity = capacity;
            while (free > 0 && !waiting.isEmpty()) {
                free--;
                grants.add(waiting.poll());
            }
        }
        grants.forEach(this::grant);
    }

    /// @return How many permits there are.
    synchronized int getCapacity() {
        return capacity;
    }

    /// @return How many permits are free, which is negative while more are held than there now are.
    synchronized int getFree() {
        return free;
    }

    /// @return How much work is waiting for a permit.
    synchronized int getWaiting() {
        return waiting.size();
    }

    // A grant that fails passes the permit on, so it is not lost, without failing whoever released it. Grants
    // start their work on the caller's thread if no thread can be made, so this is not expected.
    private void grant(final Runnable grant) {
        try {
            grant.run();
        } catch (final RuntimeException | Error e) {
            LOGGER.error("Unable to start work given a permit, so the permit is passed on", e);
            release();
        }
    }
}

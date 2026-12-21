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

import stroom.index.impl.FileCalls.InFlight;

import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;

class TestFileCalls {

    @Test
    void testNoneInFlight() {
        assertThat(new FileCalls().getOldest()).isNull();
    }

    @Test
    void testOldestIsTheFirstStillInFlight() {
        final FileCalls fileCalls = new FileCalls();
        final InFlight first = fileCalls.begin(true);
        final InFlight second = fileCalls.begin(false);

        assertThat(fileCalls.getOldest()).isSameAs(first.call());
        assertThat(fileCalls.getOldest().sync()).isTrue();

        first.close();
        assertThat(fileCalls.getOldest()).isSameAs(second.call());
        second.close();
        assertThat(fileCalls.getOldest()).isNull();
    }

    @Test
    void testCallsAlikeAreEachKept() {
        // Two calls of the same kind that began at the same moment are still two calls.
        final FileCalls fileCalls = new FileCalls();
        final InFlight first = fileCalls.begin(false);
        final InFlight second = fileCalls.begin(false);

        first.close();

        assertThat(fileCalls.getOldest()).isSameAs(second.call());
        second.close();
        assertThat(fileCalls.getOldest()).isNull();
    }

    @Test
    void testClosedTwice_doesNoHarm() {
        final FileCalls fileCalls = new FileCalls();
        final InFlight call = fileCalls.begin(false);

        call.close();
        call.close();

        assertThat(fileCalls.getOldest()).isNull();
    }

    @Test
    void testUntracked_recordsNothingAndKeepsNoState() {
        final InFlight call = FileCalls.UNTRACKED.begin(true);

        assertThat(call.call()).isNull();
        assertThat(FileCalls.UNTRACKED.getOldest()).isNull();
        call.close();
        // Shared, so nothing given to it sticks.
        FileCalls.UNTRACKED.setVolumeId(1);
        FileCalls.UNTRACKED.setLeaseHeld(() -> false);
        assertThat(FileCalls.UNTRACKED.getVolumeId()).isNull();
        assertThat(FileCalls.UNTRACKED.getLeaseHeld().getAsBoolean()).isTrue();
    }
}

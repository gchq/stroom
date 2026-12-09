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

package stroom.gitrepo.impl;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneOffset;

import static org.assertj.core.api.Assertions.assertThat;

/// Tests which scheduled push failures are reported.
class TestScheduledPushFailures {

    private static final Instant START = Instant.parse("2026-12-09T10:00:00Z");

    private Instant now;
    private ScheduledPushFailures failures;

    @BeforeEach
    void setUp() {
        now = START;
        failures = new ScheduledPushFailures(new Clock() {
            @Override
            public ZoneOffset getZone() {
                return ZoneOffset.UTC;
            }

            @Override
            public Clock withZone(final java.time.ZoneId zone) {
                return this;
            }

            @Override
            public Instant instant() {
                return now;
            }
        });
    }

    /// The first failure is reported; the same failure a minute later isn't.
    @Test
    void testSameFailureIsReportedOnce() {
        assertThat(failures.shouldReport("repo-a", "Remote not found")).isTrue();
        now = now.plus(Duration.ofMinutes(1));
        assertThat(failures.shouldReport("repo-a", "Remote not found")).isFalse();
    }

    /// A different failure, or another repo's, is reported.
    @Test
    void testDifferentFailureIsReported() {
        assertThat(failures.shouldReport("repo-a", "Remote not found")).isTrue();
        assertThat(failures.shouldReport("repo-b", "Remote not found")).isTrue();
        assertThat(failures.shouldReport("repo-a", "Export to disk failed")).isTrue();
    }

    /// The same failure is reported again once an hour has passed since it was
    /// last reported, not since it last happened.
    @Test
    void testSameFailureIsReportedHourly() {
        assertThat(failures.shouldReport("repo-a", "Remote not found")).isTrue();
        now = START.plus(Duration.ofMinutes(59));
        assertThat(failures.shouldReport("repo-a", "Remote not found")).isFalse();
        now = START.plus(ScheduledPushFailures.REPEAT_INTERVAL);
        assertThat(failures.shouldReport("repo-a", "Remote not found")).isTrue();
        now = now.plus(Duration.ofMinutes(1));
        assertThat(failures.shouldReport("repo-a", "Remote not found")).isFalse();
    }

    /// After a push works, the next failure is reported, even if it's the same.
    @Test
    void testFailureAfterSuccessIsReported() {
        assertThat(failures.shouldReport("repo-a", "Remote not found")).isTrue();
        failures.succeeded("repo-a");
        assertThat(failures.shouldReport("repo-a", "Remote not found")).isTrue();
    }
}

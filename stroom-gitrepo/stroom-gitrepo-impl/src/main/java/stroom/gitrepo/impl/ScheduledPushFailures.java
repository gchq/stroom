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

import jakarta.inject.Inject;
import jakarta.inject.Singleton;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

/// Decides which failures of the scheduled Git push to report. The job runs
/// every minute, so a Git repo that keeps failing the same way would otherwise
/// write an audit event and an ERROR log line every minute. A failure is
/// reported when it differs from the last one reported for the repo, after a
/// success, or when the same failure was last reported an hour or more ago.
/// Held in memory, so a restart reports a continuing failure once more.
@Singleton
public class ScheduledPushFailures {

    // How often a failure that doesn't change is reported again
    static final Duration REPEAT_INTERVAL = Duration.ofHours(1);

    private final Clock clock;
    private final Map<String, ReportedFailure> lastReported = new ConcurrentHashMap<>();

    /// Injected constructor.
    @Inject
    public ScheduledPushFailures() {
        this(Clock.systemUTC());
    }

    /// Constructor for tests.
    ///
    /// @param clock Gives the time a failure is reported.
    ScheduledPushFailures(final Clock clock) {
        this.clock = clock;
    }

    /// Whether to report a failure of a scheduled push, recording it as
    /// reported if so.
    ///
    /// @param gitRepoUuid The UUID of the Git repo that failed.
    /// @param failure     The failure, e.g. the first line of the error message.
    /// @return true if the failure should be audited and logged.
    public boolean shouldReport(final String gitRepoUuid, final String failure) {
        final Instant now = clock.instant();
        final ReportedFailure last = lastReported.get(gitRepoUuid);
        if (last != null
            && last.failure().equals(failure)
            && now.isBefore(last.reportedAt().plus(REPEAT_INTERVAL))) {
            return false;
        }
        lastReported.put(gitRepoUuid, new ReportedFailure(failure, now));
        return true;
    }

    /// Forgets the last failure of a Git repo, after a scheduled push works,
    /// so its next failure is reported.
    ///
    /// @param gitRepoUuid The UUID of the Git repo.
    public void succeeded(final String gitRepoUuid) {
        lastReported.remove(gitRepoUuid);
    }

    private record ReportedFailure(String failure, Instant reportedAt) {

    }
}

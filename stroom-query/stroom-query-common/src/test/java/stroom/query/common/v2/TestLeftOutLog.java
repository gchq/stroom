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

package stroom.query.common.v2;

import org.junit.jupiter.api.Test;

import java.util.concurrent.atomic.AtomicLong;

import static org.assertj.core.api.Assertions.assertThat;

class TestLeftOutLog {

    private static final String CONDITION = "Rows left out as the condition 'Count = 5' was an error";

    @Test
    void theFirstOfAReasonIsLogged() {
        final LeftOutLog log = new LeftOutLog(() -> 0L);

        assertThat(log.log(CONDITION, "Can't compare text with a long"))
                .isEqualTo("Rows left out as the condition 'Count = 5' was an error: Can't compare text with a long");
    }

    // A rule that is wrong for every row doesn't fill the log: the rest are counted, and the count logged once
    // every ten minutes.
    @Test
    void theRestAreCountedAndLoggedEveryTenMinutes() {
        final AtomicLong now = new AtomicLong();
        final LeftOutLog log = new LeftOutLog(now::get);
        log.log(CONDITION, "first");

        now.set(LeftOutLog.INTERVAL.toMillis() - 1);
        assertThat(log.log(CONDITION, "second")).isNull();
        assertThat(log.log(CONDITION, "third")).isNull();

        now.set(LeftOutLog.INTERVAL.toMillis());
        assertThat(log.log(CONDITION, "fourth"))
                .isEqualTo("Rows left out as the condition 'Count = 5' was an error in the last ten minutes: " +
                           "3, the last: fourth");

        // The count starts again.
        now.set(LeftOutLog.INTERVAL.toMillis() + 1);
        assertThat(log.log(CONDITION, "fifth")).isNull();
    }

    @Test
    void eachReasonIsLoggedOnItsOwn() {
        final LeftOutLog log = new LeftOutLog(() -> 0L);
        log.log(CONDITION, "first");

        assertThat(log.log("Rows left out as the condition 'Count = 6' was an error", "first")).isNotNull();
        assertThat(log.log(CONDITION, "second")).isNull();
    }
}

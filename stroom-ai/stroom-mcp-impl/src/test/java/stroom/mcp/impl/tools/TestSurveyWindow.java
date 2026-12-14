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

package stroom.mcp.impl.tools;

import stroom.ai.impl.tools.ToolRefusal;
import stroom.query.api.ExpressionOperator;

import org.junit.jupiter.api.Test;

import java.time.Instant;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/// survey_feed's window of time, as its arguments give it.
class TestSurveyWindow {

    private static final long NEWEST = Instant.parse("2026-11-24T23:52:00Z").toEpochMilli();

    @Test
    void noWindowIsGivenWithoutItsArguments() {
        assertThat(SurveyWindow.of(null, " ", null, () -> NEWEST)).isNull();
    }

    @Test
    void theLatestHoursAreMeasuredBackFromTheNewestStreamNotFromNow() {
        // Seen in eval case 142: measured from now, the latest 48 hours left out the streams at their start.
        final SurveyWindow window = SurveyWindow.of(null, null, 48, () -> NEWEST);

        assertThat(window.toMs()).isEqualTo(NEWEST);
        assertThat(window.fromMs()).isEqualTo(Instant.parse("2026-11-22T23:52:00Z").toEpochMilli());
        // N hours long: a stream made exactly N hours before the newest is outside.
        assertThat(window.fromExclusive()).isTrue();
        assertThat(window.said()).isEqualTo("the 48 hours to the newest stream (2026-11-24T23:52:00.000Z)");
        assertThat(window.terms(ExpressionOperator.builder().build()).toString())
                .contains("Create Time > 2026-11-22T23:52:00.000Z", "Create Time <= 2026-11-24T23:52:00.000Z");
    }

    @Test
    void aWindowsKeyIsWhatTheUserWasAskedAbout() {
        // The latest hours whatever the newest stream is now; the ends given however they were written.
        assertThat(SurveyWindow.of(null, null, 48, () -> NEWEST).key())
                .isEqualTo(SurveyWindow.of(null, null, 48, () -> NEWEST + 3_600_000L).key())
                .isEqualTo("latest_hours=48")
                .isNotEqualTo(SurveyWindow.of(null, null, 24, () -> NEWEST).key());
        assertThat(SurveyWindow.of("2026-11-23", "2026-11-24T00:00:00Z", null, () -> NEWEST).key())
                .isEqualTo(SurveyWindow.of("2026-11-23T00:00:00Z", "2026-11-24", null, () -> NEWEST).key())
                .isEqualTo("from=2026-11-23T00:00:00.000Z;to=2026-11-24T00:00:00.000Z");
        assertThat(SurveyWindow.of("2026-11-23", null, null, () -> NEWEST).key())
                .isEqualTo("from=2026-11-23T00:00:00.000Z;to=");
        assertThat(SurveyWindow.of(null, "2026-11-23", null, () -> NEWEST).key())
                .isEqualTo("from=;to=2026-11-23T00:00:00.000Z");
    }

    @Test
    void theLatestHoursOfAFeedWithNoStreamsIsAWindowOverNothing() {
        final SurveyWindow window = SurveyWindow.of(null, null, 2, () -> null);

        assertThat(window.fromMs()).isNull();
        assertThat(window.toMs()).isNull();
    }

    @Test
    void aWindowFromAndToIncludesBothEndsAndEitherMayBeOpen() {
        final SurveyWindow both = SurveyWindow.of("2026-11-23T07:00:00Z", "2026-11-23T20:00:00Z", null,
                () -> NEWEST);

        assertThat(both.fromExclusive()).isFalse();
        assertThat(both.said()).isEqualTo("2026-11-23T07:00:00.000Z to 2026-11-23T20:00:00.000Z");
        assertThat(both.terms(ExpressionOperator.builder().build()).toString())
                .contains("Create Time >= 2026-11-23T07:00:00.000Z", "Create Time <= 2026-11-23T20:00:00.000Z");
        // A date is its start, in UTC; an end left out is the feed's newest stream.
        final SurveyWindow from = SurveyWindow.of("2026-11-23", null, null, () -> NEWEST);
        assertThat(from.fromMs()).isEqualTo(Instant.parse("2026-11-23T00:00:00Z").toEpochMilli());
        assertThat(from.toMs()).isNull();
        assertThat(from.terms(ExpressionOperator.builder().build()).toString()).doesNotContain("<=");
        assertThat(SurveyWindow.of(null, "2026-11-23T20:00:00Z", null, () -> NEWEST).fromMs()).isNull();
    }

    @Test
    void latestHoursAndFromAreNotGivenTogether() {
        assertThatThrownBy(() -> SurveyWindow.of("2026-11-23T07:00:00Z", null, 48, () -> NEWEST))
                .isInstanceOf(ToolRefusal.class)
                .hasMessageContaining("not both");
    }

    @Test
    void aWindowThatEndsBeforeItStartsIsRefused() {
        assertThatThrownBy(() -> SurveyWindow.of("2026-11-24T00:00:00Z", "2026-11-23T00:00:00Z", null, () -> NEWEST))
                .isInstanceOf(ToolRefusal.class)
                .hasMessage("time_from (2026-11-24T00:00:00Z) is after time_to (2026-11-23T00:00:00Z): give the "
                            + "window's start as time_from and its end as time_to");
    }

    @Test
    void anEmptyWindowIsRefused() {
        assertThatThrownBy(() -> SurveyWindow.of("2026-11-24T00:00:00Z", "2026-11-24T00:00:00Z", null, () -> NEWEST))
                .isInstanceOf(ToolRefusal.class)
                .hasMessageContaining("is empty");
    }

    @Test
    void aTimeThatIsNotAnIsoTimeIsRefusedByItsName() {
        assertThatThrownBy(() -> SurveyWindow.of("yesterday", null, null, () -> NEWEST))
                .isInstanceOf(ToolRefusal.class)
                .hasMessage("time_from 'yesterday' is not an ISO time, e.g. 2026-10-09T21:30:00Z");
    }
}

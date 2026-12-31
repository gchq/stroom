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

package stroom.analytics.impl;

import stroom.analytics.shared.AnalyticRuleDoc;
import stroom.analytics.shared.ReportDoc;
import stroom.analytics.shared.TableBuilderAnalyticProcessConfig;
import stroom.query.api.DateTimeSettings;
import stroom.query.api.UserTimeZone;
import stroom.query.language.functions.UserTimeZoneUtil;
import stroom.util.shared.UserRef;

import org.junit.jupiter.api.Test;

import java.time.ZoneId;
import java.time.ZoneOffset;
import java.util.TimeZone;

import static org.assertj.core.api.Assertions.assertThat;

class TestRuleTimeZones {

    private static final UserTimeZone LONDON = UserTimeZone.fromId("Europe/London");

    private final RuleTimeZones ruleTimeZones = new RuleTimeZones();

    @Test
    void zoneSetOnTheRuleIsUsed() {
        assertThat(ruleTimeZones.timeZoneOf(rule(LONDON))).isEqualTo(LONDON);
        assertThat(ruleTimeZones.zoneIdOf(rule(LONDON))).isEqualTo(ZoneId.of("Europe/London"));
        assertThat(ruleTimeZones.dateTimeSettingsOf(rule(LONDON), 10L).getReferenceTime()).isEqualTo(10L);
        assertThat(ruleTimeZones.zoneIdOf(rule(UserTimeZone.fromOffset(5, 30))))
                .isEqualTo(ZoneOffset.ofHoursMinutes(5, 30));
        assertThat(ruleTimeZones.zoneIdOf(report(LONDON))).isEqualTo(ZoneId.of("Europe/London"));
    }

    // A rule and a report with no zone set run, and write, in UTC, whatever the zone of the server. Nothing gives
    // the zones of rules the preference of a user, so the user that one runs as has no part in it. A rule's zone is
    // new, so its absence is the whole record that a rule that was saved before keeps UTC.
    @Test
    void ruleAndReportWithNoZoneRunAndWriteInUtc() {
        final TimeZone serverZone = TimeZone.getDefault();
        TimeZone.setDefault(TimeZone.getTimeZone("Asia/Tokyo"));
        try {
            assertThat(ruleTimeZones.timeZoneOf(rule(null))).isEqualTo(UserTimeZone.utc());
            assertThat(ruleTimeZones.zoneIdOf(rule(null))).isEqualTo(ZoneOffset.UTC);
            assertThat(ruleTimeZones.timeZoneOf(report(null))).isEqualTo(UserTimeZone.utc());
            assertThat(ruleTimeZones.zoneIdOf(report(null))).isEqualTo(ZoneOffset.UTC);
            assertThat(ruleTimeZones.timeZoneOf(null)).isEqualTo(UserTimeZone.utc());

            // What is made of its results is written with these settings.
            final DateTimeSettings ruleSettings = ruleTimeZones.dateTimeSettingsOf(rule(null), 10L);
            assertThat(UserTimeZoneUtil.getZoneId(ruleSettings)).isEqualTo(ZoneOffset.UTC);
            final DateTimeSettings reportSettings = ruleTimeZones.dateTimeSettingsOf(report(null), 10L);
            assertThat(UserTimeZoneUtil.getZoneId(reportSettings)).isEqualTo(ZoneOffset.UTC);
        } finally {
            TimeZone.setDefault(serverZone);
        }
    }

    // A table builder rule's store was once in the zone of the user of its processing. It is in UTC too.
    @Test
    void tableBuilderRuleWithNoZoneIsUtcWhoeverItRunsAs() {
        final AnalyticRuleDoc rule = rule(null).copy()
                .analyticProcessConfig(TableBuilderAnalyticProcessConfig.builder()
                        .runAsUser(UserRef.builder().uuid("runner").build())
                        .build())
                .build();

        assertThat(ruleTimeZones.timeZoneOf(rule)).isEqualTo(UserTimeZone.utc());
    }

    // Local is the zone of a user's browser, which a server hasn't, so it is UTC, on every node
    @Test
    void localIsUtc() {
        assertThat(ruleTimeZones.timeZoneOf(rule(UserTimeZone.local()))).isEqualTo(UserTimeZone.utc());
    }

    // A zone that can't be used, as one in a spelling that isn't read, is UTC
    @Test
    void zoneThatCantBeUsedIsUtc() {
        assertThat(ruleTimeZones.timeZoneOf(rule(UserTimeZone.fromId("Nowhere/Else")))).isEqualTo(UserTimeZone.utc());
        assertThat(ruleTimeZones.timeZoneOf(rule(UserTimeZone.fromId("GMT")))).isEqualTo(UserTimeZone.utc());
        assertThat(ruleTimeZones.timeZoneOf(rule(UserTimeZone.fromId("")))).isEqualTo(UserTimeZone.utc());
    }

    // A zone that isn't used is asked of at every task of a streaming rule and every read of a schedule, so it is
    // warned of once
    @Test
    void zoneThatIsNotUsedIsWarnedOfOnce() {
        final UserTimeZone unread = UserTimeZone.fromId("Warned/Once");
        final UserTimeZone other = UserTimeZone.fromId("Warned/Another");

        assertThat(RuleTimeZones.isFirstWarningOf(unread)).isTrue();
        assertThat(RuleTimeZones.isFirstWarningOf(unread)).isFalse();
        assertThat(RuleTimeZones.isFirstWarningOf(UserTimeZone.fromId("Warned/Once"))).isFalse();
        assertThat(RuleTimeZones.isFirstWarningOf(other)).isTrue();

        // The zone is UTC every time, warned of or not.
        final UserTimeZone asked = UserTimeZone.fromId("Asked/Twice");
        assertThat(ruleTimeZones.timeZoneOf(rule(asked))).isEqualTo(UserTimeZone.utc());
        assertThat(RuleTimeZones.isFirstWarningOf(asked)).isFalse();
        assertThat(ruleTimeZones.timeZoneOf(rule(asked))).isEqualTo(UserTimeZone.utc());
    }

    private static AnalyticRuleDoc rule(final UserTimeZone timeZone) {
        return AnalyticRuleDoc.builder()
                .uuid("rule")
                .name("rule")
                .timeZone(timeZone)
                .build();
    }

    private static ReportDoc report(final UserTimeZone timeZone) {
        return ReportDoc.builder()
                .uuid("report")
                .name("report")
                .timeZone(timeZone)
                .build();
    }
}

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
import stroom.docref.DocRef;
import stroom.query.api.UserTimeZone;
import stroom.util.shared.UserRef;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.Mockito;

import java.time.ZoneId;
import java.time.ZoneOffset;

import static org.assertj.core.api.Assertions.assertThat;

class TestAnalyticScheduleTimeZones {

    private static final DocRef RULE_REF = new DocRef(AnalyticRuleDoc.TYPE, "rule", "rule");
    private static final DocRef PLAIN_RULE_REF = new DocRef(AnalyticRuleDoc.TYPE, "plain", "plain");
    private static final DocRef REPORT_REF = new DocRef(ReportDoc.TYPE, "report", "report");
    private static final DocRef LOST_REF = new DocRef(AnalyticRuleDoc.TYPE, "lost", "lost");
    private static final AnalyticRuleDoc RULE = AnalyticRuleDoc.builder()
            .uuid("rule")
            .name("rule")
            .timeZone(UserTimeZone.fromId("Europe/London"))
            .build();
    private static final AnalyticRuleDoc PLAIN_RULE = AnalyticRuleDoc.builder().uuid("plain").name("plain").build();
    private static final ReportDoc REPORT = ReportDoc.builder()
            .uuid("report")
            .name("report")
            .timeZone(UserTimeZone.fromId("Asia/Tokyo"))
            .build();
    private static final UserRef OTHER = UserRef.builder().uuid("other").build();

    private AnalyticScheduleTimeZones scheduleTimeZones;

    @BeforeEach
    void setUp() {
        final AnalyticRuleStore analyticRuleStore = Mockito.mock(AnalyticRuleStore.class);
        Mockito.when(analyticRuleStore.readDocument(RULE_REF)).thenReturn(RULE);
        Mockito.when(analyticRuleStore.readDocument(PLAIN_RULE_REF)).thenReturn(PLAIN_RULE);
        Mockito.when(analyticRuleStore.readDocument(LOST_REF)).thenThrow(new IllegalStateException("No permission"));
        final ReportStore reportStore = Mockito.mock(ReportStore.class);
        Mockito.when(reportStore.readDocument(REPORT_REF)).thenReturn(REPORT);
        scheduleTimeZones = new AnalyticScheduleTimeZones(
                () -> analyticRuleStore,
                () -> reportStore,
                new RuleTimeZones());
    }

    // A schedule is in the zone of its rule or report, whoever it runs as, as the zone is never a user's
    @Test
    void scheduleIsInTheZoneOfItsRuleOrReport() {
        assertThat(scheduleTimeZones.zoneIdOf(RULE_REF, null)).isEqualTo(ZoneId.of("Europe/London"));
        assertThat(scheduleTimeZones.zoneIdOf(RULE_REF, OTHER)).isEqualTo(ZoneId.of("Europe/London"));
        assertThat(scheduleTimeZones.zoneIdOf(REPORT_REF, OTHER)).isEqualTo(ZoneId.of("Asia/Tokyo"));
    }

    @Test
    void scheduleOfARuleWithNoZoneIsInUtc() {
        assertThat(scheduleTimeZones.zoneIdOf(PLAIN_RULE_REF, null)).isEqualTo(ZoneOffset.UTC);
        assertThat(scheduleTimeZones.zoneIdOf(PLAIN_RULE_REF, OTHER)).isEqualTo(ZoneOffset.UTC);
    }

    @Test
    void documentThatIsntARuleOrReportHasNoZone() {
        assertThat(scheduleTimeZones.zoneIdOf(new DocRef("Feed", "f", "f"), null)).isNull();
    }

    @Test
    void ruleThatCantBeReadHasNoZone() {
        assertThat(scheduleTimeZones.zoneIdOf(LOST_REF, null)).isNull();
    }
}

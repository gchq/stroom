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
import stroom.docref.DocRef;
import stroom.security.api.SecurityContext;
import stroom.security.shared.FindUserContext;
import stroom.security.user.api.UserRefLookup;
import stroom.util.shared.UserRef;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.Mockito;

import java.time.ZoneId;
import java.util.Optional;
import java.util.function.Supplier;

import static org.assertj.core.api.Assertions.assertThat;

class TestAnalyticScheduleTimeZones {

    private static final DocRef RULE_REF = new DocRef(AnalyticRuleDoc.TYPE, "rule", "rule");
    private static final AnalyticRuleDoc RULE = AnalyticRuleDoc.builder().uuid("rule").name("rule").build();
    private static final UserRef ME = UserRef.builder().uuid("me").build();
    private static final UserRef OTHER = UserRef.builder().uuid("other").build();
    private static final ZoneId MINE = ZoneId.of("Europe/London");
    private static final ZoneId THEIRS = ZoneId.of("Asia/Tokyo");

    private SecurityContext securityContext;
    private UserRefLookup userRefLookup;
    private AnalyticScheduleTimeZones scheduleTimeZones;

    @BeforeEach
    @SuppressWarnings("unchecked")
    void setUp() {
        final AnalyticRuleStore analyticRuleStore = Mockito.mock(AnalyticRuleStore.class);
        Mockito.when(analyticRuleStore.readDocument(RULE_REF)).thenReturn(RULE);
        securityContext = Mockito.mock(SecurityContext.class);
        Mockito.when(securityContext.getUserRef()).thenReturn(ME);
        // As another user, the rule's zone is theirs
        final boolean[] asOther = new boolean[1];
        Mockito.when(securityContext.asUserResult(Mockito.eq(OTHER), Mockito.any(Supplier.class)))
                .thenAnswer(invocation -> {
                    asOther[0] = true;
                    try {
                        return ((Supplier<Object>) invocation.getArgument(1)).get();
                    } finally {
                        asOther[0] = false;
                    }
                });
        final RuleTimeZones ruleTimeZones = Mockito.mock(RuleTimeZones.class);
        Mockito.when(ruleTimeZones.zoneIdOf(RULE)).thenAnswer(invocation -> asOther[0]
                ? THEIRS
                : MINE);
        userRefLookup = Mockito.mock(UserRefLookup.class);
        scheduleTimeZones = new AnalyticScheduleTimeZones(
                () -> analyticRuleStore,
                () -> Mockito.mock(ReportStore.class),
                ruleTimeZones,
                securityContext,
                () -> userRefLookup);
    }

    @Test
    void scheduleOfNoUserIsInTheCurrentUsersZone() {
        assertThat(scheduleTimeZones.zoneIdOf(RULE_REF, null)).isEqualTo(MINE);
        assertThat(scheduleTimeZones.zoneIdOf(RULE_REF, ME)).isEqualTo(MINE);
    }

    // A user that the current user may run a schedule as is run as, as saving the schedule allows it
    @Test
    void scheduleOfAUserThatMayBeRunAsIsInTheirZone() {
        Mockito.when(userRefLookup.getByUuid("other", FindUserContext.RUN_AS)).thenReturn(Optional.of(OTHER));

        assertThat(scheduleTimeZones.zoneIdOf(RULE_REF, OTHER)).isEqualTo(THEIRS);
    }

    // No one can run as another user, nor learn their zone, by asking for a schedule's times
    @Test
    @SuppressWarnings("unchecked")
    void userThatMayNotBeRunAsIsNot() {
        Mockito.when(userRefLookup.getByUuid("other", FindUserContext.RUN_AS)).thenReturn(Optional.empty());

        assertThat(scheduleTimeZones.zoneIdOf(RULE_REF, OTHER)).isEqualTo(MINE);
        Mockito.verify(securityContext, Mockito.never())
                .asUserResult(Mockito.any(UserRef.class), Mockito.any(Supplier.class));
    }

    @Test
    void documentThatIsntARuleOrReportHasNoZone() {
        assertThat(scheduleTimeZones.zoneIdOf(new DocRef("Feed", "f", "f"), null)).isNull();
    }
}

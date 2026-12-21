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
import stroom.analytics.shared.TableBuilderAnalyticProcessConfig;
import stroom.query.api.UserTimeZone;
import stroom.security.api.SecurityContext;
import stroom.ui.config.shared.UserPreferences;
import stroom.ui.config.shared.UserPreferencesService;
import stroom.util.shared.UserRef;

import org.junit.jupiter.api.Test;
import org.mockito.Mockito;

import java.time.ZoneId;
import java.time.ZoneOffset;
import java.util.function.Supplier;

import static org.assertj.core.api.Assertions.assertThat;

class TestRuleTimeZones {

    private static final UserTimeZone LONDON = UserTimeZone.fromId("Europe/London");
    private static final UserTimeZone NEW_YORK = UserTimeZone.fromId("America/New_York");

    @Test
    void zoneSetOnTheRuleIsUsed() {
        final RuleTimeZones ruleTimeZones = ruleTimeZones(NEW_YORK);

        assertThat(ruleTimeZones.timeZoneOf(rule(LONDON))).isEqualTo(LONDON);
        assertThat(ruleTimeZones.zoneIdOf(rule(LONDON))).isEqualTo(ZoneId.of("Europe/London"));
        assertThat(ruleTimeZones.dateTimeSettingsOf(rule(LONDON), 10L).getReferenceTime()).isEqualTo(10L);
    }

    @Test
    void ruleWithNoZoneRunsInThatOfTheUserItRunsAs() {
        assertThat(ruleTimeZones(NEW_YORK).timeZoneOf(rule(null))).isEqualTo(NEW_YORK);
        assertThat(ruleTimeZones(UserTimeZone.fromOffset(5, 30)).zoneIdOf(rule(null)))
                .isEqualTo(ZoneOffset.ofHoursMinutes(5, 30));
    }

    // Local is the zone of a user's browser, which a server hasn't, so it is UTC, on every node
    @Test
    void localIsUtc() {
        assertThat(ruleTimeZones(UserTimeZone.local()).timeZoneOf(rule(null))).isEqualTo(UserTimeZone.utc());
        assertThat(ruleTimeZones(NEW_YORK).timeZoneOf(rule(UserTimeZone.local()))).isEqualTo(UserTimeZone.utc());
    }

    @Test
    void userWithNoZoneOrOneThatCantBeUsedIsUtc() {
        assertThat(ruleTimeZones(null).timeZoneOf(rule(null))).isEqualTo(UserTimeZone.utc());
        assertThat(ruleTimeZones(UserTimeZone.fromId("Nowhere/Else")).timeZoneOf(rule(null)))
                .isEqualTo(UserTimeZone.utc());
    }

    @Test
    void preferencesThatCantBeReadAreUtc() {
        final UserPreferencesService userPreferencesService = Mockito.mock(UserPreferencesService.class);
        Mockito.when(userPreferencesService.fetch()).thenThrow(new IllegalStateException("No user"));
        final RuleTimeZones ruleTimeZones = new RuleTimeZones(() -> userPreferencesService,
                Mockito.mock(SecurityContext.class));

        assertThat(ruleTimeZones.timeZoneOf(rule(null))).isEqualTo(UserTimeZone.utc());
    }

    // A table builder rule's store is in the zone of the user of its processing, whoever opens it
    @Test
    @SuppressWarnings("unchecked")
    void tableBuilderRuleRunsInTheZoneOfItsProcessingUser() {
        final UserRef processingUser = UserRef.builder().uuid("runner").build();
        final UserPreferencesService userPreferencesService = Mockito.mock(UserPreferencesService.class);
        final SecurityContext securityContext = Mockito.mock(SecurityContext.class);
        final boolean[] asRunner = new boolean[1];
        Mockito.when(securityContext.asUserResult(Mockito.eq(processingUser), Mockito.any(Supplier.class)))
                .thenAnswer(invocation -> {
                    asRunner[0] = true;
                    try {
                        return ((Supplier<Object>) invocation.getArgument(1)).get();
                    } finally {
                        asRunner[0] = false;
                    }
                });
        Mockito.when(userPreferencesService.fetch()).thenAnswer(invocation -> UserPreferences.builder()
                .timeZone(asRunner[0]
                        ? LONDON
                        : NEW_YORK)
                .build());
        final RuleTimeZones ruleTimeZones = new RuleTimeZones(() -> userPreferencesService, securityContext);
        final AnalyticRuleDoc rule = rule(null).copy()
                .analyticProcessConfig(TableBuilderAnalyticProcessConfig.builder()
                        .runAsUser(processingUser)
                        .build())
                .build();

        assertThat(ruleTimeZones.timeZoneOf(rule)).isEqualTo(LONDON);
    }

    // A table builder rule whose processing user has been deleted or disabled, so can't be run as, is in UTC
    @Test
    @SuppressWarnings("unchecked")
    void tableBuilderRuleWhoseUserCantBeRunAsIsUtc() {
        final UserRef processingUser = UserRef.builder().uuid("gone").build();
        final SecurityContext securityContext = Mockito.mock(SecurityContext.class);
        Mockito.when(securityContext.asUserResult(Mockito.eq(processingUser), Mockito.any(Supplier.class)))
                .thenThrow(new IllegalStateException("User gone is not enabled"));
        final UserPreferencesService userPreferencesService = Mockito.mock(UserPreferencesService.class);
        Mockito.when(userPreferencesService.fetch()).thenReturn(UserPreferences.builder().timeZone(NEW_YORK).build());
        final RuleTimeZones ruleTimeZones = new RuleTimeZones(() -> userPreferencesService, securityContext);
        final AnalyticRuleDoc rule = rule(null).copy()
                .analyticProcessConfig(TableBuilderAnalyticProcessConfig.builder()
                        .runAsUser(processingUser)
                        .build())
                .build();

        assertThat(ruleTimeZones.timeZoneOf(rule)).isEqualTo(UserTimeZone.utc());
    }

    // A user's time zone is read once, and kept, for the zones of many rules
    @Test
    void userTimeZoneIsKept() {
        final SecurityContext securityContext = Mockito.mock(SecurityContext.class);
        Mockito.when(securityContext.getUserRef()).thenReturn(UserRef.builder().uuid("user").build());
        final UserPreferencesService userPreferencesService = Mockito.mock(UserPreferencesService.class);
        Mockito.when(userPreferencesService.fetch()).thenReturn(UserPreferences.builder().timeZone(LONDON).build());
        final RuleTimeZones ruleTimeZones = new RuleTimeZones(() -> userPreferencesService, securityContext);

        assertThat(ruleTimeZones.timeZoneOf(rule(null))).isEqualTo(LONDON);
        assertThat(ruleTimeZones.timeZoneOf(rule(null))).isEqualTo(LONDON);
        Mockito.verify(userPreferencesService, Mockito.times(1)).fetch();

        // Another user's is their own
        Mockito.when(securityContext.getUserRef()).thenReturn(UserRef.builder().uuid("other").build());
        Mockito.when(userPreferencesService.fetch()).thenReturn(UserPreferences.builder().timeZone(NEW_YORK).build());
        assertThat(ruleTimeZones.timeZoneOf(rule(null))).isEqualTo(NEW_YORK);
    }

    private static AnalyticRuleDoc rule(final UserTimeZone timeZone) {
        return AnalyticRuleDoc.builder()
                .uuid("rule")
                .name("rule")
                .timeZone(timeZone)
                .build();
    }

    private static RuleTimeZones ruleTimeZones(final UserTimeZone userTimeZone) {
        final UserPreferencesService userPreferencesService = Mockito.mock(UserPreferencesService.class);
        Mockito.when(userPreferencesService.fetch())
                .thenReturn(UserPreferences.builder().timeZone(userTimeZone).build());
        return new RuleTimeZones(() -> userPreferencesService, Mockito.mock(SecurityContext.class));
    }
}

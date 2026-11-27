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

package stroom.ai.impl.tools.instructions;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

import java.time.DayOfWeek;
import java.time.LocalTime;
import java.time.ZoneId;
import java.time.ZonedDateTime;
import java.util.List;
import java.util.Map;
import java.util.stream.IntStream;

import static org.assertj.core.api.Assertions.assertThat;

class TestScoringPolicy {

    private static final String FROM = "the skill 'Leaver review'";

    @Test
    void noSectionIsTheDefault() {
        final ScoringPolicy policy = ScoringPolicy.parse(null, FROM);

        assertThat(policy.isDefault()).isTrue();
        assertThat(policy.threshold()).isEqualTo(ScoringPolicy.DEFAULT_THRESHOLD);
        assertThat(policy.features()).isEmpty();
        assertThat(ScoringPolicy.FEATURES).allSatisfy(group -> {
            assertThat(policy.scores(group)).isTrue();
            assertThat(policy.weight(group)).isEqualTo(1.0);
        });
        assertThat(policy.window()).isNull();
        assertThat(policy.rank()).isNull();
        assertThat(policy.peers()).isNull();
        assertThat(policy.problems()).isEmpty();
        assertThat(policy.differences(30, 210)).isEmpty();
        // Prose alone sets nothing.
        assertThat(ScoringPolicy.parse("What this skill scores.\n\nNone: the default.", FROM).isDefault()).isTrue();
    }

    @Test
    void everyLineIsRead() {
        final ScoringPolicy policy = ScoringPolicy.parse("""
                Scored for a leaver.

                - features: volume, novelty, rhythm
                - weight novelty: 2
                - threshold: 4.5
                - window: 30 days against 210
                - extra: category:webmail, `url.category`:personal cloud
                - working hours: Mon-Fri 08:00-18:00
                - exception: 2026-03-02..2026-03-06: an approved migration
                - rank: any over 6
                - peers: user.department
                """, FROM);

        assertThat(policy.problems()).isEmpty();
        assertThat(policy.from()).isEqualTo(FROM);
        assertThat(policy.features()).containsExactly("volume", "novelty", "rhythm");
        assertThat(policy.scores("breadth")).isFalse();
        assertThat(policy.weights()).isEqualTo(Map.of("novelty", 2.0));
        assertThat(policy.threshold()).isEqualTo(4.5);
        assertThat(policy.window()).isEqualTo(new ScoringPolicy.Window(30, 210));
        assertThat(policy.window().baselineDays()).isEqualTo(180);
        assertThat(policy.extras()).containsExactly(new ScoringPolicy.Extra("category", "webmail"),
                new ScoringPolicy.Extra("url.category", "personal cloud"));
        assertThat(policy.workingHours()).containsExactly("Mon-Fri 08:00-18:00");
        assertThat(policy.exceptions()).containsExactly("2026-03-02..2026-03-06: an approved migration");
        assertThat(policy.rank()).isEqualTo(new ScoringPolicy.Rank(ScoringPolicy.DEFAULT_TOP, 6.0));
        assertThat(policy.peers()).isEqualTo("user.department");
    }

    @Test
    void theDifferencesFromTheDefaultAreNamed() {
        final ScoringPolicy policy = ScoringPolicy.parse("""
                - features: volume, breadth, novelty, peers, periods, location, access, targets
                - weight novelty: 2
                - threshold: 4.5
                - window: 30 days against 120
                - extra: category:webmail
                - rank: top 2 features
                """, FROM);

        assertThat(policy.differences(182, 365)).containsExactly("threshold 4.5, not 3.5", "rhythm not scored",
                "weight novelty 2, not 1", "window the last 30 days of 120, not 182 of 365",
                "extra category:webmail scored as volume", "rank top 2 features, not the top 3 different features");
        // The default's own values, written out, differ in nothing.
        assertThat(ScoringPolicy.parse("- threshold: 3.5\n- rank: top 3 features\n- window: 182 days against 365",
                FROM).differences(182, 365)).isEmpty();
    }

    @Test
    void workingHoursAreReadAsDaysAndTimesAndNamedAsScored() {
        final ScoringPolicy policy = ScoringPolicy.parse("""
                - working hours: Mon-Fri 08:00-18:00
                - working hours: Sat-Sun 10:00-12:30
                - working hours: Wed 20:00-24:00
                """, FROM);

        assertThat(policy.problems()).isEmpty();
        assertThat(policy.hours()).extracting(ScoringPolicy.WorkingHours::text).containsExactly("Mon-Fri 08:00-18:00",
                "Sat-Sun 10:00-12:30", "Wed 20:00-24:00");
        assertThat(policy.hours().getFirst().days()).hasSize(5).doesNotContain(DayOfWeek.SATURDAY);
        final ZoneId zone = ZoneId.of("Europe/London");
        // Monday 2026-05-11: from inclusive, to exclusive.
        assertThat(policy.working(ZonedDateTime.of(2026, 5, 11, 8, 0, 0, 0, zone))).isTrue();
        assertThat(policy.working(ZonedDateTime.of(2026, 5, 11, 17, 59, 0, 0, zone))).isTrue();
        assertThat(policy.working(ZonedDateTime.of(2026, 5, 11, 18, 0, 0, 0, zone))).isFalse();
        assertThat(policy.working(ZonedDateTime.of(2026, 5, 11, 7, 59, 0, 0, zone))).isFalse();
        // A weekend's own hours, and 24:00 as the day's end.
        assertThat(policy.working(ZonedDateTime.of(2026, 5, 16, 12, 15, 0, 0, zone))).isTrue();
        assertThat(policy.working(ZonedDateTime.of(2026, 5, 16, 12, 30, 0, 0, zone))).isFalse();
        assertThat(policy.working(ZonedDateTime.of(2026, 5, 13, 23, 59, 0, 0, zone))).isTrue();
        // A range round the week's end.
        assertThat(ScoringPolicy.parse("- working hours: Sat-Mon 09:00-17:00", FROM).hours().getFirst().days())
                .containsExactlyInAnyOrder(DayOfWeek.SATURDAY, DayOfWeek.SUNDAY, DayOfWeek.MONDAY);
        assertThat(policy.differences(182, 365)).containsExactly("events outside working hours Mon-Fri 08:00-18:00; "
                                                                 + "Sat-Sun 10:00-12:30; Wed 20:00-24:00 scored as "
                                                                 + "rhythm, the hours of 12:30 counted to the "
                                                                 + "minute");
        assertThat(policy.offTheHour()).containsExactly(LocalTime.of(12, 30));
        assertThat(policy.working(DayOfWeek.SUNDAY, LocalTime.of(12, 29))).isTrue();
        assertThat(policy.working(DayOfWeek.SUNDAY, LocalTime.of(12, 30))).isFalse();
        assertThat(ScoringPolicy.parse("- working hours: Mon 08:45-17:15\n- working hours: Tue 08:45-12:00", FROM)
                .offTheHour()).containsExactly(LocalTime.of(8, 45), LocalTime.of(17, 15));
        assertThat(ScoringPolicy.DEFAULT.working(ZonedDateTime.of(2026, 5, 11, 9, 0, 0, 0, zone))).isFalse();
    }

    @Test
    void theThresholdHasAFloor() {
        assertThat(ScoringPolicy.parse("- threshold: 2.5", FROM).threshold()).isEqualTo(2.5);

        final ScoringPolicy under = ScoringPolicy.parse("- threshold: 2", FROM);

        assertThat(under.threshold()).isEqualTo(ScoringPolicy.DEFAULT_THRESHOLD);
        assertThat(under.problems()).singleElement().asString().contains("under the least threshold of 2.5");
        assertThat(ScoringPolicy.parse("- threshold: high", FROM).problems()).singleElement().asString()
                .contains("needs a number");
    }

    @ParameterizedTest
    @ValueSource(strings = {"- leave: off", "- coverage: off", "- guards: none", "- no source-wide: true",
            "- quiet runs: ignore", "- exclusions: off", "- features: volume, coverage", "- features: volume, -leave",
            "- weight coverage: 0.5"})
    void aGuardCantBeTurnedOff(final String line) {
        final ScoringPolicy policy = ScoringPolicy.parse(line, FROM);

        assertThat(policy.problems()).singleElement().asString().containsAnyOf("guard", "leaves a feature out");
        assertThat(policy.features()).isEmpty();
        assertThat(policy.weights()).isEmpty();
    }

    @ParameterizedTest
    @ValueSource(strings = {"- feature: volume", "- features: volume, loudness", "- features: ,",
            "- weight loudness: 2", "- weight volume: 0", "- weight volume: 11", "- window: 30 days",
            "- window: 30 days against 20", "- window: 0 days against 20", "- window: 30 days against 5000",
            "- extra: webmail", "- extra: category:", "- working hours: weekdays",
            "- working hours: Mon-Fri 18:00-08:00",
            "- working hours: Funday 08:00-18:00", "- exception: 2026-03-02: migration",
            "- exception: 2026-03-06..2026-03-02: migration", "- rank: top 0 features", "- rank: top 11 features",
            "- rank: best", "- rank: any over 0", "- peers: a, b", "not a bullet: - x", "- just words"})
    void aLineTheToolsCantReadIsLeftOutWithWhy(final String line) {
        final ScoringPolicy policy = ScoringPolicy.parse(line, FROM);

        if (line.startsWith("-")) {
            assertThat(policy.problems()).as(line).singleElement();
            assertThat(policy.isDefault()).as(line).isTrue();
        } else {
            // Prose is no line of the section.
            assertThat(policy.problems()).isEmpty();
        }
    }

    @Test
    void tooManyExtrasAreRefused() {
        final String eleven = String.join(", ", IntStream.rangeClosed(1, 11)
                .mapToObj(i -> "category:c" + i).toList());

        assertThat(ScoringPolicy.parse("- extra: " + eleven, FROM).problems()).singleElement().asString()
                .contains("more than 10 extra features");
    }

    @Test
    void featuresGivenTwiceTakeTheLastAndSaySo() {
        final ScoringPolicy policy = ScoringPolicy.parse("- features: volume\n- features: rhythm", FROM);

        assertThat(policy.features()).containsExactly("rhythm");
        assertThat(policy.problems()).singleElement().asString().contains("given twice");
    }

    @Test
    void unreadGivesTheProblemsOfASection() {
        assertThat(ScoringPolicy.unread("- threshold: 1\n- features: volume")).hasSize(1);
        assertThat(ScoringPolicy.unread("- threshold: 4")).isEmpty();
        assertThat(ScoringPolicy.unread(null)).isEqualTo(List.of());
    }
}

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

package stroom.query.language.functions;

import stroom.query.api.DateTimeSettings;
import stroom.query.api.UserTimeZone;
import stroom.query.api.UserTimeZone.Use;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.NullAndEmptySource;
import org.junit.jupiter.params.provider.ValueSource;

import java.text.ParseException;
import java.time.DateTimeException;
import java.time.Instant;
import java.time.ZoneId;
import java.time.ZoneOffset;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class TestUserTimeZoneUtil {

    private static final Instant SUMMER = Instant.parse("2024-07-01T00:00:00Z");

    // A zone that is written has three forms only.
    @ParameterizedTest
    @CsvSource({
            "Europe/London,+01:00",
            "America/New_York,-04:00",
            "America/Argentina/Buenos_Aires,-03:00",
            "Asia/Calcutta,+05:30",
            "UTC,Z",
            "+00:00,Z",
            "+05:30,+05:30",
            "-05:00,-05:00",
            "+18:00,+18:00"})
    void zonesThatAnAuthorWrites(final String name, final String expectedOffset) {
        assertThat(UserTimeZoneUtil.writtenZone(ValString.create(name)).getRules().getOffset(SUMMER))
                .isEqualTo(ZoneOffset.of(expectedOffset));
        assertThat(UserTimeZoneUtil.writtenZone(name).getRules().getOffset(SUMMER))
                .isEqualTo(ZoneOffset.of(expectedOffset));
    }

    // Any other spelling is refused, with what to write where there is such a thing.
    @ParameterizedTest
    @CsvSource(delimiter = '|', value = {
            "GMT|is written 'UTC'",
            "UCT|is written 'UTC'",
            "Zulu|is written 'UTC'",
            "Greenwich|is written 'UTC'",
            "Etc/UTC|is written 'UTC'",
            "Z|is written 'UTC'",
            "utc|is written 'UTC'",
            "-00:00|is written 'UTC'",
            "Etc/GMT+1|is written '-01:00', as the sign of an Etc id is reversed",
            "Etc/GMT-10|is written '+10:00', as the sign of an Etc id is reversed",
            "GMT+1|is written '+01:00'",
            "UTC-03:00|is written '-03:00'",
            "+0100|is written '+01:00'",
            "+01|is written '+01:00'",
            "+0530|is written '+05:30'",
            "europe/london|is written 'Europe/London', as the name of a time zone is spelled exactly",
            "' Europe/London '|is written 'Europe/London', with no space around it",
            "CET|doesn't say which place's changes of the clock it follows",
            "EST|doesn't say which place's changes of the clock it follows",
            "EST5EDT|doesn't say which place's changes of the clock it follows",
            "BST|doesn't say which place's changes of the clock it follows",
            "GB|doesn't say which place's changes of the clock it follows",
            "Japan|doesn't say which place's changes of the clock it follows",
            "US/Eastern|doesn't say which place's changes of the clock it follows",
            "Mars/Base|is not a time zone that is known",
            "Europe/Nowhere|is not a time zone that is known",
            "+25:00|is not an offset that there is",
            "+18:30|is not an offset that there is",
            "GMT+99|is not an offset that there is",
            "+01:00:30|is not a time zone that is known"})
    void zonesThatAnAuthorCantWrite(final String name, final String expectedMessage) {
        assertThatThrownBy(() -> UserTimeZoneUtil.writtenZone(ValString.create(name)))
                .isInstanceOf(DateTimeException.class)
                .hasMessageContaining(expectedMessage);
        assertThatThrownBy(() -> DateUtil.getTimeZone(name))
                .isInstanceOf(ParseException.class)
                .hasMessageContaining(expectedMessage);
    }

    // A blank zone once meant UTC in parseDate() and formatDate(), and is refused now.
    @ParameterizedTest
    @ValueSource(strings = {"", " "})
    void aBlankZoneThatIsWrittenIsRefused(final String name) {
        assertThatThrownBy(() -> UserTimeZoneUtil.writtenZone(ValString.create(name)))
                .isInstanceOf(DateTimeException.class)
                .hasMessageContaining("A time zone can't be blank");
        assertThatThrownBy(() -> DateUtil.getTimeZone(name))
                .isInstanceOf(ParseException.class)
                .hasMessageContaining("A time zone can't be blank");
    }

    @Test
    void aZoneThatIsWrittenIsText() {
        assertThatThrownBy(() -> UserTimeZoneUtil.writtenZone(ValLong.create(1)))
                .isInstanceOf(DateTimeException.class)
                .hasMessageContaining("A time zone is text");
    }

    // A zone in data is read more widely, as data can't be corrected.
    @ParameterizedTest
    @CsvSource({
            "Europe/London,+01:00",
            "Etc/GMT+5,-05:00",
            "UTC,Z",
            "GMT,Z",
            "Z,Z",
            "CET,+02:00",
            "+0530,+05:30",
            "-05:00,-05:00",
            "+02,+02:00",
            "GMT+02,+02:00",
            "UTC-03:00,-03:00",
            "UT+01:00,+01:00",
            "' Europe/London ',+01:00"})
    void zonesOfData(final String name, final String expectedOffset) {
        assertThat(UserTimeZoneUtil.dataZone(ValString.create(name)).getRules().getOffset(SUMMER))
                .isEqualTo(ZoneOffset.of(expectedOffset));
    }

    @ParameterizedTest
    @ValueSource(strings = {"BST", "EST", "utc", "europe/london", "Mars/Base", "+25:00", "GMT+2", "Paris"})
    void textOfDataThatIsNoZone(final String name) {
        assertThatThrownBy(() -> UserTimeZoneUtil.dataZone(ValString.create(name)))
                .isInstanceOf(DateTimeException.class)
                .hasMessage("'" + name + "' is not a time zone");
    }

    // A zone from a field that is null or blank gives null, so there is no zone to read.
    @Test
    void aBlankZoneOfDataIsNoZone() {
        assertThat(UserTimeZoneUtil.dataZone(ValNull.INSTANCE)).isNull();
        assertThat(UserTimeZoneUtil.dataZone(ValString.create(""))).isNull();
        assertThat(UserTimeZoneUtil.dataZone(ValString.create(" "))).isNull();
        assertThat(UserTimeZoneUtil.dataZone((String) null)).isNull();
    }

    // A zone is picked in the three forms only. One that was saved in another spelling is refused until the upgrade
    // writes it in its new one.
    @ParameterizedTest
    @CsvSource({
            "Europe/London,+01:00",
            "UTC,Z",
            "+05:30,+05:30"})
    void zonesThatArePicked(final String id, final String expectedOffset) {
        assertThat(UserTimeZoneUtil.getZoneId(zone(id), null).getRules().getOffset(SUMMER))
                .isEqualTo(ZoneOffset.of(expectedOffset));
    }

    @ParameterizedTest
    @ValueSource(strings = {"CET", "GB", "GMT", "EST", "BST", "Mars/Base"})
    void zonesInOtherSpellingsAreNotPicked(final String id) {
        assertThatThrownBy(() -> UserTimeZoneUtil.getZoneId(zone(id), null))
                .isInstanceOf(DateTimeException.class)
                .hasMessageContaining("'" + id + "'");
    }

    @ParameterizedTest
    @NullAndEmptySource
    void missingNameIsReported(final String id) {
        assertThatThrownBy(() -> UserTimeZoneUtil.getZoneId(zone(id), null))
                .isInstanceOf(DateTimeException.class)
                .hasMessageContaining("A time zone can't be blank");
    }

    @Test
    void anOffsetThatIsPicked() {
        assertThat(UserTimeZoneUtil.getZoneId(UserTimeZone.fromOffset(-5, -30), null))
                .isEqualTo(ZoneOffset.ofHoursMinutes(-5, -30));
    }

    // Local is the zone of the browser, which is read as data is.
    @ParameterizedTest
    @CsvSource({
            "Europe/London,+01:00",
            "Etc/UTC,Z",
            "Z,Z",
            "CET,+02:00"})
    void localIsTheZoneOfTheBrowser(final String localZoneId, final String expectedOffset) {
        assertThat(UserTimeZoneUtil.getZoneId(UserTimeZone.local(), localZoneId).getRules().getOffset(SUMMER))
                .isEqualTo(ZoneOffset.of(expectedOffset));
    }

    // Local with no zone of a browser that can be used is UTC, and never the zone of the server.
    @ParameterizedTest
    @NullAndEmptySource
    @ValueSource(strings = {"Mars/Base", "not a zone"})
    void localWithNoZoneOfABrowserIsUtc(final String localZoneId) {
        assertThat(UserTimeZoneUtil.getZoneId(UserTimeZone.local(), localZoneId)).isEqualTo(ZoneOffset.UTC);
        assertThat(UserTimeZoneUtil.getZoneId(DateTimeSettings.builder()
                .timeZone(UserTimeZone.local())
                .localZoneId(localZoneId)
                .build())).isEqualTo(ZoneOffset.UTC);
    }

    // A zone that no upgrade rewrites is read as it always was.
    @Test
    void storedZonesAreReadAsTheyWere() {
        assertThat(UserTimeZoneUtil.getStoredZoneId(zone("CET"))).isEqualTo(ZoneId.of("CET"));
        assertThat(UserTimeZoneUtil.getStoredZoneId(zone("Europe/London"))).isEqualTo(ZoneId.of("Europe/London"));
        assertThat(UserTimeZoneUtil.getStoredZoneId(UserTimeZone.fromOffset(1, 30)))
                .isEqualTo(ZoneOffset.ofHoursMinutes(1, 30));
        assertThat(UserTimeZoneUtil.getStoredZoneId(UserTimeZone.utc())).isEqualTo(ZoneOffset.UTC);
        assertThat(UserTimeZoneUtil.getStoredZoneId(null)).isEqualTo(ZoneOffset.UTC);
        assertThat(UserTimeZoneUtil.getStoredZoneId(UserTimeZone.local())).isEqualTo(ZoneId.systemDefault());
        assertThatThrownBy(() -> UserTimeZoneUtil.getStoredZoneId(zone("Mars/Base")))
                .isInstanceOf(DateTimeException.class)
                .hasMessageContaining("'Mars/Base' is not a time zone that is known");
        assertThatThrownBy(() -> UserTimeZoneUtil.getStoredZoneId(zone("")))
                .isInstanceOf(DateTimeException.class)
                .hasMessage("There is no time zone");
    }

    @Test
    void noSettingsIsUtc() {
        assertThat(UserTimeZoneUtil.getZoneId((DateTimeSettings) null)).isEqualTo(ZoneOffset.UTC);
        assertThat(UserTimeZoneUtil.getZoneId((ExpressionContext) null)).isEqualTo(ZoneOffset.UTC);
        assertThat(UserTimeZoneUtil.getZoneId(null, null)).isEqualTo(ZoneOffset.UTC);
    }

    private static UserTimeZone zone(final String id) {
        return UserTimeZone.builder().use(Use.ID).id(id).build();
    }
}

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

package stroom.query.language.types;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.NullSource;
import org.junit.jupiter.params.provider.ValueSource;

import java.time.ZoneId;
import java.time.ZoneOffset;

import static org.assertj.core.api.Assertions.assertThat;

class TestZoneReader {

    @ParameterizedTest
    @ValueSource(strings = {"Europe/London", "America/New_York", "America/Argentina/Buenos_Aires", "Asia/Kolkata",
            "Australia/Sydney", "Pacific/Auckland", "Africa/Cairo", "Antarctica/Troll", "Arctic/Longyearbyen",
            "Atlantic/Reykjavik", "Indian/Maldives"})
    void placeIsRead(final String text) {
        assertThat(ZoneReader.written(text).value()).isEqualTo(ZoneId.of(text));
        assertThat(ZoneReader.isWritten(text)).isTrue();
        assertThat(ZoneReader.write(ZoneId.of(text))).isEqualTo(text);
    }

    @Test
    void utcIsRead() {
        assertThat(ZoneReader.written("UTC").value()).isEqualTo(ZoneOffset.UTC);
        assertThat(ZoneReader.write(ZoneOffset.UTC)).isEqualTo("UTC");
        assertThat(ZoneReader.write(ZoneId.of("UTC"))).isEqualTo("UTC");
        assertThat(ZoneReader.write(ZoneId.of("Z"))).isEqualTo("UTC");
    }

    @ParameterizedTest
    @CsvSource({"+01:00,3600", "-05:30,-19800", "+18:00,64800", "-18:00,-64800", "+00:30,1800", "+14:00,50400"})
    void offsetIsRead(final String text, final int seconds) {
        assertThat(ZoneReader.written(text).value()).isEqualTo(ZoneOffset.ofTotalSeconds(seconds));
        assertThat(ZoneReader.write(ZoneOffset.ofTotalSeconds(seconds))).isEqualTo(text);
    }

    @ParameterizedTest
    @NullSource
    @ValueSource(strings = {"", " ", "\t"})
    void blankIsRefused(final String text) {
        assertThat(ZoneReader.written(text).isBad()).isTrue();
        assertThat(ZoneReader.written(text).reason())
                .isEqualTo("A time zone can't be blank. Write 'UTC', an offset such as '+01:00', or a place such as "
                           + "'Europe/London'");
    }

    // Each other spelling of a zone is refused with the one to write
    @ParameterizedTest
    @CsvSource(delimiter = '|', quoteCharacter = '"', value = {
            "GMT|The time zone 'GMT' is written 'UTC'",
            "Z|The time zone 'Z' is written 'UTC'",
            "utc|The time zone 'utc' is written 'UTC'",
            "UCT|The time zone 'UCT' is written 'UTC'",
            "Zulu|The time zone 'Zulu' is written 'UTC'",
            "Greenwich|The time zone 'Greenwich' is written 'UTC'",
            "Etc/UTC|The time zone 'Etc/UTC' is written 'UTC'",
            "-00:00|The time zone '-00:00' is written 'UTC'",
            "+0000|The time zone '+0000' is written 'UTC'",
            "+0100|The time zone '+0100' is written '+01:00'",
            "+01|The time zone '+01' is written '+01:00'",
            "+1|The time zone '+1' is written '+01:00'",
            "-5|The time zone '-5' is written '-05:00'",
            "+1:30|The time zone '+1:30' is written '+01:30'",
            "GMT+1|The time zone 'GMT+1' is written '+01:00'",
            "UTC+01:00|The time zone 'UTC+01:00' is written '+01:00'",
            "UT-0530|The time zone 'UT-0530' is written '-05:30'",
            "Etc/GMT+1|The time zone 'Etc/GMT+1' is written '-01:00', as the sign of an Etc id is reversed",
            "Etc/GMT-14|The time zone 'Etc/GMT-14' is written '+14:00', as the sign of an Etc id is reversed",
            "europe/london|The time zone 'europe/london' is written 'Europe/London', as the name of a time zone is "
            + "spelled exactly",
            "EUROPE/LONDON|The time zone 'EUROPE/LONDON' is written 'Europe/London', as the name of a time zone is "
            + "spelled exactly",
            "\" Europe/London\"|The time zone ' Europe/London' is written 'Europe/London', with no space around it",
            "\"UTC \"|The time zone 'UTC ' is written 'UTC', with no space around it",
            "CET|The time zone 'CET' doesn't say which place's changes of the clock it follows, if any. Name a "
            + "place, such as 'Europe/Paris', or an offset, such as '+01:00'",
            "EST|The time zone 'EST' doesn't say which place's changes of the clock it follows, if any. Name a "
            + "place, such as 'Europe/Paris', or an offset, such as '+01:00'",
            "BST|The time zone 'BST' doesn't say which place's changes of the clock it follows, if any. Name a "
            + "place, such as 'Europe/Paris', or an offset, such as '+01:00'",
            "GB|The time zone 'GB' doesn't say which place's changes of the clock it follows, if any. Name a "
            + "place, such as 'Europe/Paris', or an offset, such as '+01:00'",
            "US/Eastern|The time zone 'US/Eastern' doesn't say which place's changes of the clock it follows, if "
            + "any. Name a place, such as 'Europe/Paris', or an offset, such as '+01:00'",
            "+19:00|'+19:00' is not an offset that there is. An offset is at most 18 hours either way, as '+01:00'",
            "+18:01|'+18:01' is not an offset that there is. An offset is at most 18 hours either way, as '+01:00'",
            "+01:60|'+01:60' is not an offset that there is. An offset is at most 18 hours either way, as '+01:00'",
            "+25|'+25' is not an offset that there is. An offset is at most 18 hours either way, as '+01:00'",
            "Mars/Base|'Mars/Base' is not a time zone that is known. Write 'UTC', an offset such as '+01:00', or a "
            + "place such as 'Europe/London'",
            "London|'London' is not a time zone that is known. Write 'UTC', an offset such as '+01:00', or a place "
            + "such as 'Europe/London'",
            "+01:00:00|'+01:00:00' is not a time zone that is known. Write 'UTC', an offset such as '+01:00', or a "
            + "place such as 'Europe/London'"})
    void otherSpellingIsRefusedWithWhatToWrite(final String text, final String reason) {
        final TextReading<ZoneId> reading = ZoneReader.written(text);

        assertThat(reading.isBad()).isTrue();
        assertThat(reading.value()).isNull();
        assertThat(reading.reason()).isEqualTo(reason);
        assertThat(ZoneReader.isWritten(text)).isFalse();
    }

    // A zone that has none of the three forms has no way to be written
    @Test
    void zoneWithNoFormIsNotWritten() {
        assertThat(ZoneReader.write(null)).isNull();
        assertThat(ZoneReader.write(ZoneOffset.ofHoursMinutesSeconds(1, 0, 30))).isNull();
        assertThat(ZoneReader.write(ZoneId.of("CET"))).isNull();
        assertThat(ZoneReader.write(ZoneId.of("US/Eastern"))).isNull();
        // A zone that is a fixed offset under another name is written as its offset.
        assertThat(ZoneReader.write(ZoneId.of("Etc/GMT+1"))).isEqualTo("-01:00");
    }

    // Data is read more widely: any id of the tz database, Z, and an offset alone or after UTC, GMT or UT
    @ParameterizedTest
    @ValueSource(strings = {"Europe/London", "UTC", "GMT", "Z", "+01:00", "+0100", "+01", "UTC+01:00", "GMT-05:00",
            "CET", "US/Eastern", "Etc/GMT+1"})
    void dataIsReadMoreWidely(final String text) {
        assertThat(TextReader.dataZone(text)).isNotNull();
    }

    @ParameterizedTest
    @ValueSource(strings = {"europe/london", "Mars/Base", "soon", "BST", ""})
    void dataThatIsNoZoneIsNotRead(final String text) {
        assertThat(TextReader.dataZone(text)).isNull();
    }
}

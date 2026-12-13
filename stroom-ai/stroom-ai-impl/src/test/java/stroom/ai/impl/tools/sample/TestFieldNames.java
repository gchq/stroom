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

package stroom.ai.impl.tools.sample;

import org.junit.jupiter.api.Test;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;

/// Record field names in one spelling: white space normalised as XPath's normalize-space() normalises it (decided
/// by the user 2026-12-13), and names alike once normalised kept apart.
class TestFieldNames {

    @Test
    void aNameIsNormalisedAsNormalizeSpaceNormalisesIt() {
        assertThat(FieldNames.normalise(" user ")).isEqualTo("user");
        assertThat(FieldNames.normalise("Host  Name")).isEqualTo("Host Name");
        assertThat(FieldNames.normalise("\tSrc \r\n IP\n")).isEqualTo("Src IP");
        assertThat(FieldNames.normalise("   ")).isEmpty();
        assertThat(FieldNames.normalise("")).isEmpty();
        assertThat(FieldNames.normalise(null)).isNull();
        // Case is kept, and a no-break space is no XML white space.
        assertThat(FieldNames.normalise("User Id")).isEqualTo("User Id");
        assertThat(FieldNames.normalise("Src IP")).isEqualTo("Src IP");
        assertThat(FieldNames.isNormal("Src IP")).isTrue();
        assertThat(FieldNames.isNormal(" Src IP")).isFalse();
    }

    @Test
    void aJsonFieldsKeysAreEachNormalised() {
        assertThat(FieldNames.normaliseJson("device  info. host name ")).isEqualTo("device info.host name");
        assertThat(FieldNames.normaliseJson("['log. level ']")).isEqualTo("['log. level']");
        assertThat(FieldNames.isNormalField("device info.host name", true)).isTrue();
        assertThat(FieldNames.isNormalField("device info. user ", true)).isFalse();
        // A Data Splitter's name is one name, its dots its own.
        assertThat(FieldNames.isNormalField("a .b", false)).isTrue();
    }

    @Test
    void namesAlikeOnceNormalisedKeepTheirOwnSpellingBesideTheOneSoSpelt() {
        assertThat(FieldNames.names(List.of(" user ", "user", "Host  Name"))).containsExactly(
                Map.entry(" user ", " user "), Map.entry("user", "user"), Map.entry("Host  Name", "Host Name"));
        // None spelt normalised: the first takes the name.
        assertThat(FieldNames.names(List.of(" user ", "user  "))).containsExactly(Map.entry(" user ", "user"),
                Map.entry("user  ", "user  "));
    }

    @Test
    void aRecordIsReadUnderItsNormalisedNamesAndItsClashesAreFound() {
        final Map<String, Object> record = new LinkedHashMap<>();
        record.put(" user ", "padded");
        record.put("user", "plain");
        record.put("Host  Name", "gw01");

        final Map<String, Object> read = FieldNames.normalised(record);

        assertThat(read).containsExactly(Map.entry(" user ", "padded"), Map.entry("user", "plain"),
                Map.entry("Host Name", "gw01"));
        assertThat(FieldNames.clashes(read.keySet(), false)).containsExactly(new FieldNames.Clash("user",
                List.of("user", " user ")));
        assertThat(FieldNames.clashes(List.of("device info.user", "device info. user "), true)).containsExactly(
                new FieldNames.Clash("device info.user", List.of("device info.user", "device info. user ")));
        assertThat(FieldNames.clashes(List.of("Host Name", "User"), false)).isEmpty();
    }

    @Test
    void aRenamedFieldAndTheFieldsBelowItTakeItsNewName() {
        final Map<String, Object> record = new LinkedHashMap<>();
        record.put("user", "plain");
        record.put(" user ", "padded");
        record.put(" user .id", "7");

        assertThat(FieldNames.renamed(record, Map.of(" user ", "user_2"))).containsExactly(
                Map.entry("user", "plain"), Map.entry("user_2", "padded"), Map.entry("user_2.id", "7"));
        assertThat(FieldNames.renamed(record, Map.of())).isSameAs(record);
    }

    @Test
    void aRecordsClashesAreToldFromItsNamesAsWrittenOrAsRead() {
        // A CSV's headings as written: the padded one keeps its spelling, as the readers name it.
        assertThat(FieldNames.clashesOf(List.of("time", " Host Name ", "Host Name"), false)).containsExactly(
                new FieldNames.Clash("Host Name", List.of("Host Name", " Host Name ")));
        // Neither normal: the first takes the name, the second keeps its own; no spelling no field has.
        assertThat(FieldNames.clashesOf(List.of(" Host Name", "Host  Name"), false)).containsExactly(
                new FieldNames.Clash("Host Name", List.of("Host Name", "Host  Name")));
        assertThat(FieldNames.clashesOf(List.of(" Host Name ", "User  Id", "time"), false)).isEmpty();
        assertThat(FieldNames.clashesOf(List.of("device info.host name", "device info.host  name"), true))
                .containsExactly(new FieldNames.Clash("device info.host name",
                        List.of("device info.host name", "device info.host  name")));
        assertThat(FieldNames.clashesOf(List.of("a", "b"), true)).isEmpty();
    }
}

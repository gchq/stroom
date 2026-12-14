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

class TestKindValues {

    @Test
    void everyValueIsCountedCommonestFirst() {
        final Map<String, Long> counts = new LinkedHashMap<>();
        counts.put("row:x-type=nspolicy, x-action=allow", 70L);
        counts.put("row:x-type=connection, x-action=block", 20L);
        counts.put("json:level,logger | logger=a.B", 5L);
        counts.put("row:x-type=nspolicy, x-action=block", 30L);

        final Map<String, Map<String, Long>> kinds = KindValues.count(counts);

        assertThat(kinds.keySet()).containsExactly("x-type", "x-action", "logger");
        assertThat(kinds.get("x-type")).containsExactly(Map.entry("nspolicy", 100L), Map.entry("connection", 20L));
        assertThat(kinds.get("x-action")).containsExactly(Map.entry("allow", 70L), Map.entry("block", 50L));
        assertThat(kinds.get("logger")).containsExactly(Map.entry("a.B", 5L));
    }

    @Test
    void aMessageSignedAfterTheNamingPairsIsNotPartOfTheLastValue() {
        assertThat(KindValues.namingPart("fields:event,message | event=login > message: kv:type=LOGIN"))
                .isEqualTo("event=login");
        assertThat(KindValues.namingPart("fields:a,b | a=x, b=y")).isEqualTo("a=x, b=y");
    }

    @Test
    void textCefAndPairlessSignaturesHaveNoNamingPart() {
        assertThat(KindValues.namingPart("text:sshd|Accepted <*>")).isNull();
        assertThat(KindValues.namingPart("cef:Acme|Door|1|100")).isNull();
        assertThat(KindValues.namingPart("fields:a,b")).isNull();
        assertThat(KindValues.count(Map.of("fields:a,b", 3L, "text:x|y", 2L))).isEmpty();
    }

    @Test
    void aKindKeyIsItsOwnNamingPartSoItsValuesAreCounted() {
        // The survey keys its kinds by their kind pairs since 2026-12-15.
        final Map<String, Long> counts = new LinkedHashMap<>();
        counts.put("Operation=Send, Workload=Exchange", 5L);
        counts.put("Operation=Delete, Workload=Exchange", 2L);

        assertThat(KindValues.namingPart("Operation=Send, Workload=Exchange"))
                .isEqualTo("Operation=Send, Workload=Exchange");
        assertThat(KindValues.count(counts)).isEqualTo(Map.of("Operation", Map.of("Send", 5L, "Delete", 2L),
                "Workload", Map.of("Exchange", 7L)));
    }

    @Test
    void theValuesAreSaidALineAField() {
        final Map<String, Map<String, Long>> kinds = new LinkedHashMap<>();
        kinds.put("event", new LinkedHashMap<>(Map.of("login", 3L)));

        assertThat(KindValues.said(kinds)).isEqualTo(List.of("- `event`, 1 value: `login` (3)"));
        assertThat(KindValues.said(Map.of())).isEmpty();
    }
}

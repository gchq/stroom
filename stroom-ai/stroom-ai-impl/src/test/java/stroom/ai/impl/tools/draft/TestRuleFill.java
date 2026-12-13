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

package stroom.ai.impl.tools.draft;

import stroom.ai.impl.tools.generation.TranslationMapping;

import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;

/// Each rule's fill in a draft: seen in a colleague's onboarding test of a positional feed (2026-12-11), the draft
/// gave no per-rule fill or example values, so the rules' empty columns were found only after processing.
class TestRuleFill extends DraftFixtures {

    // A positional (no header) feed: col1 the kind, col3 the user, col15 a reason only logons carry.
    private static final String MAPPING = """
            {"input": "data_splitter", "nil_values": ["-"],
             "common": [{"path": "EventTime/TimeCreated", "field": "col2"},
                        {"path": "EventDetail/TypeId", "value": "X"}],
             "events": [{"name": "logon", "when": [{"field": "col1", "equals": "L"}],
                         "fields": [{"path": "EventSource/User/Id", "field": "col3"},
                                    {"path": "EventDetail/Authenticate/Outcome/Reason", "field": "col15"},
                                    {"path": "EventDetail/Authenticate/Data", "data_name": "Terminal",
                                     "field": "col4"}]},
                        {"name": "rare", "when": [{"field": "col1", "equals": "J"}],
                         "fields": [{"path": "EventSource/User/Id", "field": "col3"}]},
                        {"name": "noise", "when": [{"field": "col1", "equals": "N"}], "drop": true}]}""";

    @Test
    void eachRulesPositionalColumnsAreCountedOverItsOwnRecordsWithExamples() {
        final TranslationMapping mapping = mapping(json(MAPPING));
        final List<Object> records = new ArrayList<>();
        records.add(record("L", "t1", "alice", "T1", "bad password"));
        records.add(record("L", "t2", "bob", "", "-"));
        records.add(record("L", "t3", "carol", "", ""));
        records.add(record("N", "t4", "", "", ""));

        final List<String> lines = RuleFill.lines(CheckedRecords.of(mapping, records));

        assertThat(lines).containsExactly(
                "(common) (3 records): EventTime/TimeCreated <- col2 3/3 e.g. 't1', 't2'",
                "logon (3 records): EventSource/User/Id <- col3 3/3 e.g. 'alice', 'bob'; "
                + "EventDetail/Authenticate/Outcome/Reason <- col15 1/3 e.g. 'bad password'; "
                + "EventDetail/Authenticate/Data 'Terminal' <- col4 1/3 e.g. 'T1'",
                "rare (0 records): no sample record");
        assertThat(RuleFill.withoutExamples(lines)).containsExactly(
                "(common) (3 records): EventTime/TimeCreated <- col2 3/3",
                "logon (3 records): EventSource/User/Id <- col3 3/3; EventDetail/Authenticate/Outcome/Reason <- "
                + "col15 1/3; EventDetail/Authenticate/Data 'Terminal' <- col4 1/3",
                "rare (0 records): no sample record");
    }

    @Test
    void longFillIsCutExamplesFirstThenRules() {
        final StringBuilder rules = new StringBuilder();
        for (int r = 0; r < 120; r++) {
            rules.append(r == 0
                    ? ""
                    : ", ").append("{\"name\": \"rule").append(r).append("\", \"when\": [{\"field\": \"col1\", "
                                                                      + "\"equals\": \"K").append(r)
                    .append("\"}], \"fields\": [{\"path\": \"EventSource/User/Id\", \"field\": \"col3\"}]}");
        }
        final TranslationMapping mapping = mapping(json("{\"input\": \"data_splitter\", \"events\": [" + rules
                                                        + "]}"));
        final List<Object> records = new ArrayList<>();
        for (int r = 0; r < 120; r++) {
            records.add(record("K" + r, "t", "a-long-user-name-of-rule-" + r, "", ""));
        }

        final List<String> lines = RuleFill.lines(CheckedRecords.of(mapping, records));

        assertThat(String.join("", lines).length()).isLessThanOrEqualTo(RuleFill.MOST_CHARS + 20);
        assertThat(lines.getFirst()).isEqualTo("rule0 (1 records): EventSource/User/Id <- col3 1/1");
        assertThat(lines.getLast()).endsWith("more rules");
    }

    @Test
    void aMappingReadPerItemSaysNothing() {
        final TranslationMapping mapping = mapping(json("{\"input\": \"json\", \"for_each\": \"items\", "
                                                        + "\"events\": [{\"name\": \"a\", \"fields\": "
                                                        + "[{\"path\": \"EventSource/User/Id\", "
                                                        + "\"field\": \"u\"}]}]}"));

        assertThat(RuleFill.lines(CheckedRecords.of(mapping, List.of(Map.of("items", List.of()))))).isEmpty();
    }

    @Test
    void aFieldsValuesAreGivenForEachTranslatedRecordNullWhereEmpty() {
        // Decided by the user 2026-12-13: the draft's EventSource form reads where a source is empty.
        final TranslationMapping mapping = mapping(json(MAPPING));
        final List<Object> records = new ArrayList<>();
        records.add(record("L", "t1", "alice", "T1", "bad password"));
        records.add(record("L", "t2", "bob", "", "-"));
        records.add(record("N", "t3", "noise", "", ""));
        records.add(record("J", "t4", "", "", ""));

        // The dropped record is left out; a nil value or an empty one is none.
        assertThat(RuleFill.values(CheckedRecords.of(mapping, records), "col3")).hasValueSatisfying(values ->
                assertThat(values).containsExactly("alice", "bob", null));
        assertThat(RuleFill.values(CheckedRecords.of(mapping, records), "col15")).hasValueSatisfying(values ->
                assertThat(values).containsExactly("bad password", null, null));
        // A mapping read per item: not told.
        final TranslationMapping perItem = mapping(json("{\"input\": \"json\", \"for_each\": \"items\", "
                                                        + "\"events\": [{\"name\": \"a\", \"fields\": "
                                                        + "[{\"path\": \"EventSource/User/Id\", "
                                                        + "\"field\": \"u\"}]}]}"));
        assertThat(RuleFill.values(CheckedRecords.of(perItem, List.of(Map.of("items", List.of()))), "u")).isEmpty();
    }

    private static Map<String, Object> record(final String kind,
                                              final String time,
                                              final String user,
                                              final String terminal,
                                              final String reason) {
        final Map<String, Object> record = new LinkedHashMap<>();
        record.put("col1", kind);
        record.put("col2", time);
        record.put("col3", user);
        record.put("col4", terminal);
        record.put("col15", reason);
        return record;
    }
}

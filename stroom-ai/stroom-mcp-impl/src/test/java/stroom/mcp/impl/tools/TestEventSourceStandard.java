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

package stroom.mcp.impl.tools;

import stroom.ai.impl.tools.ToolRefusal;
import stroom.ai.impl.tools.generation.FieldMapping;

import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/// EventSource values standardised (decided by the user 2026-12-17): the agent's groups of variants checked against
/// the sample's values and offered in the same forms, written as proposed or as read.
class TestEventSourceStandard {

    private static final String ORGANISATION = "System/Organisation";
    private static final List<String> CANDIDATES = List.of(EventSourceForm.SYSTEM_NAME, ORGANISATION,
            EventSourceForm.HOST_NAME);
    private static final EventSourceHeaders.Headers HEADERS = new EventSourceHeaders.Headers(List.of(
            new EventSourceHeaders.Header("Org", ordered("Contoso Ltd", 3, "Contoso Limited", 2), 5)), 5);
    private static final EventSourceForm.SampleFill FILL = field -> Optional.ofNullable(Map.of(
            "org", Arrays.asList("Contoso Ltd", "CONTOSO LTD", null, "Fabrikam"),
            "host", hosts()).get(field));

    @Test
    void aProposalIsReadAsEachVariantToItsValueLeavingOutTheValueItself() {
        final Map<String, Map<String, String>> read = EventSourceStandard.read(Map.of(ORGANISATION,
                Map.of("Contoso Ltd", List.of("Contoso Ltd", "Contoso Limited", "CONTOSO LTD"))), CANDIDATES);

        assertThat(read).containsOnlyKeys(ORGANISATION);
        assertThat(read.get(ORGANISATION)).containsExactly(Map.entry("Contoso Limited", "Contoso Ltd"),
                Map.entry("CONTOSO LTD", "Contoso Ltd"));
        assertThat(EventSourceStandard.read(null, CANDIDATES)).isEmpty();
    }

    @Test
    void aValueReadHoldingEveryWordOfItsValueAndMoreIsRefusedLestAQualifierBeLost() {
        // Seen as a risk by the user (2026-12-17): a marking's qualifier dropped, e.g. OFFICIAL: Sensitive as OFFICIAL.
        assertThatThrownBy(() -> EventSourceStandard.read(Map.of("System/Classification/Text", Map.of("OFFICIAL",
                List.of("OFFICIAL: Sensitive"))), List.of("System/Classification/Text")))
                .isInstanceOf(ToolRefusal.class)
                .hasMessageContaining("'OFFICIAL: Sensitive' holds every word of 'OFFICIAL' and more");
        assertThatThrownBy(() -> EventSourceStandard.read(Map.of(ORGANISATION, Map.of("Microsoft",
                List.of("Microsoft Corporation"))), CANDIDATES))
                .hasMessageContaining("'Microsoft Corporation' holds every word of 'Microsoft' and more");

        // Other spellings of the same words, or other words in place of some, are still standardised.
        assertThat(EventSourceStandard.read(Map.of(ORGANISATION, Map.of("Contoso Ltd",
                List.of("Contoso Limited", "CONTOSO LTD", "Contoso Ltd."))), CANDIDATES).get(ORGANISATION))
                .containsOnlyKeys("Contoso Limited", "CONTOSO LTD", "Contoso Ltd.");
        // Fewer words than its value is no qualifier lost.
        assertThat(EventSourceStandard.read(Map.of(ORGANISATION, Map.of("Contoso Ltd", List.of("Contoso"))),
                CANDIDATES).get(ORGANISATION)).containsOnlyKeys("Contoso");
    }

    @Test
    void valuesDifferingOnlyInCaseOrPunctuationAreOneValueWrittenSeveralWaysNotWordsAdded() {
        // Decided by the user 2026-12-17 (chat 236): case and punctuation differences are standardised too; they
        // hold the same words, so are never refused as a qualifier lost.
        assertThat(EventSourceStandard.read(Map.of(ORGANISATION, Map.of("Contoso Ltd",
                List.of("CONTOSO LTD", "contoso-ltd", "Contoso Ltd.", "contoso  ltd"))), CANDIDATES).get(ORGANISATION))
                .containsOnlyKeys("CONTOSO LTD", "contoso-ltd", "Contoso Ltd.", "contoso  ltd");
        assertThat(EventSourceStandard.addsWords("contoso-ltd.", "Contoso Ltd")).isFalse();
        assertThat(EventSourceStandard.addsWords("OFFICIAL-SENSITIVE", "OFFICIAL")).isTrue();
    }

    @Test
    void atMostFiveValuesInASourceAreStandardised() {
        // Lowered from 10 by the user (2026-12-17).
        assertThat(EventSourceStandard.MOST_VALUES).isEqualTo(5);
    }

    @Test
    void anEmptyGroupAVariantInTwoGroupsAndAnElementNoHeaderFillsAreRefused() {
        assertThatThrownBy(() -> EventSourceStandard.read(Map.of(ORGANISATION, Map.of("Contoso Ltd", List.of())),
                CANDIDATES))
                .isInstanceOf(ToolRefusal.class)
                .hasMessageContaining("'Contoso Ltd' needs a list of the other values read");
        assertThatThrownBy(() -> EventSourceStandard.read(Map.of(ORGANISATION, Map.of("Contoso Ltd",
                List.of("Contoso Ltd"))), CANDIDATES))
                .hasMessageContaining("needs a list");
        assertThatThrownBy(() -> EventSourceStandard.read(Map.of(ORGANISATION, Map.of("Contoso Ltd",
                List.of("Contoso Limited", ""))), CANDIDATES))
                .hasMessageContaining("needs a list");
        final Map<String, Object> twice = new LinkedHashMap<>();
        twice.put("Contoso Ltd", List.of("Contoso Limited"));
        twice.put("Contoso Pty", List.of("Contoso Limited"));
        assertThatThrownBy(() -> EventSourceStandard.read(Map.of(ORGANISATION, twice), CANDIDATES))
                .hasMessageContaining("'Contoso Limited' is in two groups");
        assertThatThrownBy(() -> EventSourceStandard.read(Map.of("Tags", Map.of("a", List.of("b"))), CANDIDATES))
                .hasMessageContaining("names 'Tags', which is not an EventSource element");
        assertThatThrownBy(() -> EventSourceStandard.read(List.of("Contoso"), CANDIDATES))
                .hasMessageContaining(EventSourceStandard.ARG + " is an object");
        assertThatThrownBy(() -> EventSourceStandard.read(Map.of(ORGANISATION, Map.of()), CANDIDATES))
                .hasMessageContaining(EventSourceStandard.ARG + " is an object");
    }

    @Test
    void aRowsOptionReadingAStandardisedSourceIsOfferedWrittenAsProposedThenAsRead() {
        final EventSourceForm.Row row = new EventSourceForm.Row(ORGANISATION, List.of(
                new EventSourceForm.Option("Header 'Org' (2 values, e.g. Contoso Ltd)",
                        new EventSourceForm.Answer(null, "Org", null)),
                new EventSourceForm.Option("'Contoso' (suggested)", new EventSourceForm.Answer(null, null, "Contoso"),
                        null, null, true)), "Type the organisation");

        final EventSourceStandard.Offered offered = EventSourceStandard.offer(standard("Contoso Limited"),
                List.of(row), List.of(), HEADERS, FILL, true);

        final List<EventSourceForm.Option> options = offered.rows().getFirst().options();
        assertThat(options).extracting(EventSourceForm.Option::label).containsExactly(
                "Header 'Org' (2 values, e.g. Contoso Ltd)" + EventSourceStandard.STANDARDISED,
                "Header 'Org' (2 values, e.g. Contoso Ltd)" + EventSourceStandard.AS_READ,
                "'Contoso' (suggested)");
        assertThat(options.getFirst().answer().written()).containsExactly(Map.entry("Contoso Limited", "Contoso Ltd"));
        // Decided by the user 2026-12-17: the label short, what it writes said in the table before the form; its
        // Sample values the values as written (2026-12-18, chat 240: "'Contoso Limited' written as 'Contoso Ltd'"
        // said the change, not the values).
        assertThat(options.getFirst().detail()).isEqualTo("Contoso Ltd (5 parts)");
        assertThat(EventSourceForm.sourcesTable(offered.rows())).hasValueSatisfying(table -> assertThat(table)
                .contains("| System/Organisation | Header 'Org', standardised | Contoso Ltd (5 parts) |")
                .doesNotContain("written as"));
        // Both read back to their answers.
        assertThat(EventSourceForm.answered(offered.rows().getFirst(), options.getFirst().label(), ""))
                .isEqualTo(options.getFirst().answer());
        assertThat(EventSourceForm.answered(offered.rows().getFirst(), options.get(1).label(), ""))
                .isEqualTo(options.get(1).answer());
        assertThat(options.get(1).answer().written()).isEmpty();
    }

    @Test
    void aVariantTheSampleNeverHoldsIsRefusedSayingWhatItHolds() {
        final EventSourceForm.Row row = new EventSourceForm.Row(ORGANISATION, List.of(new EventSourceForm.Option(
                "Header 'Org'", new EventSourceForm.Answer(null, "Org", null))), "Type the organisation");

        assertThatThrownBy(() -> EventSourceStandard.offer(standard("Contoso Limitd"), List.of(row), List.of(),
                HEADERS, FILL, true))
                .isInstanceOf(ToolRefusal.class)
                .hasMessageContaining("'Contoso Limitd' is not a value the sample holds for it (it holds "
                                      + "'Contoso Ltd', 'Contoso Limited')");
        // Kept from an earlier call, checked then: offered where it holds, never refused.
        assertThat(EventSourceStandard.offer(standard("Contoso Limitd"), List.of(row), List.of(), HEADERS, FILL,
                false).rows().getFirst().options()).hasSize(1);
    }

    @Test
    void aSourceHoldingManyValuesIsNotStandardisedAndAnElementNotAskedIsRefused() {
        final EventSourceForm.Row hostRow = new EventSourceForm.Row(EventSourceForm.HOST_NAME, List.of(
                new EventSourceForm.Option("Record field 'host'", new EventSourceForm.Answer("host", null, null))),
                "Type the host name");
        final Map<String, Map<String, String>> hosts = Map.of(EventSourceForm.HOST_NAME, Map.of("web01",
                "web-01"));

        assertThatThrownBy(() -> EventSourceStandard.offer(hosts, List.of(hostRow), List.of(), HEADERS, FILL,
                true))
                .hasMessageContaining("holding more than " + EventSourceStandard.MOST_VALUES + " values");
        assertThat(EventSourceStandard.offer(hosts, List.of(hostRow), List.of(), HEADERS, FILL, false).rows()
                .getFirst().options()).hasSize(1);
        assertThatThrownBy(() -> EventSourceStandard.offer(standard("Contoso Limited"), List.of(hostRow),
                List.of(), HEADERS, FILL, true))
                .hasMessageContaining("no header or record field of it is asked");
    }

    @Test
    void anOptionalRecordFieldIsStandardisedAndItsTableSaysWhatItIsWrittenAs() {
        final EventSourceForm.Extra extra = new EventSourceForm.Extra(ORGANISATION, new EventSourceForm.Answer(
                "org", null, null), true);
        final Map<String, Map<String, String>> standard = Map.of(ORGANISATION, Map.of("CONTOSO LTD",
                "Contoso Ltd"));

        final EventSourceStandard.Offered offered = EventSourceStandard.offer(standard, List.of(), List.of(extra),
                HEADERS, FILL, true);

        final EventSourceForm.Extra written = offered.optional().getFirst();
        assertThat(written.proposed().written()).containsExactly(Map.entry("CONTOSO LTD", "Contoso Ltd"));
        final String table = EventSourceForm.table(offered.optional(), HEADERS, FILL);
        // The Written as column holds the values written (chat 240, 2026-12-18: "'Contoso Ltd' written as 'Contoso
        // Limited'" doubled the column's "Written as"), each value the sample holds as it is written.
        assertThat(table).contains("| EventSource element | From | Sample values | Filled in | Written as |")
                .contains("| record field 'org' | Contoso Ltd, CONTOSO LTD, Fabrikam | 3 of 4 records | Contoso Ltd, "
                          + "Fabrikam |")
                .doesNotContain("written as");
        // No value standardised: no column.
        assertThat(EventSourceForm.table(List.of(extra), HEADERS, FILL)).doesNotContain("Written as");
    }

    @Test
    void aStandardisedAnswerIsKeptAsTextReadBackAndWrittenAsAMapKeepingTheValuesItDoesNotHold() {
        final Map<String, String> written = new LinkedHashMap<>();
        written.put("O'Brien & \"Sons\" | Co", "O'Brien and Sons");
        written.put("Contoso Limited", "Contoso Ltd");
        final EventSourceForm.Answer answer = new EventSourceForm.Answer(null, "Org", "Unknown", List.of(),
                written);

        final EventSourceForm.Answer read = EventSourceForm.Answer.parse(answer.text());

        assertThat(read).isEqualTo(answer);
        final Map<String, Object> entry = answer.entry("EventSource/" + ORGANISATION);
        assertThat(entry).containsEntry("meta", "Org").containsEntry("default", "Unknown")
                .containsEntry("map", written).containsEntry("keep_unmapped", true);
        final FieldMapping mapped = FieldMapping.fromJson(entry);
        assertThat(mapped.keepUnmapped()).isTrue();
        final Map<String, Object> mapping = new LinkedHashMap<>();
        mapping.put("common", new ArrayList<>(List.of(entry)));
        assertThat(EventSourceForm.writes(mapping, ORGANISATION, answer)).isTrue();
        assertThat(EventSourceForm.writes(mapping, ORGANISATION, answer.withoutFallback())).isFalse();
        assertThat(EventSourceForm.writtenAs(mapping, ORGANISATION)).hasValue(
                "header 'Org', else 'Unknown', 'O'Brien & \"Sons\" | Co' written as 'O'Brien and Sons'; "
                + "'Contoso Limited' written as 'Contoso Ltd'");
    }

    @Test
    void aStandardisedAnswerReadingAFieldElseAHeaderOrMalformedIsRefused() {
        assertThatThrownBy(() -> EventSourceForm.Answer.parse(EventSourceForm.WRITTEN
                                                               + "{\"a\": \"b\"}|field:org|meta:Org"))
                .hasMessageContaining("goes with one record field or one header");
        assertThatThrownBy(() -> EventSourceForm.Answer.parse(EventSourceForm.WRITTEN + "{\"a\": \"b\"}|Contoso"))
                .hasMessageContaining("goes with one record field or one header");
        assertThatThrownBy(() -> EventSourceForm.Answer.parse(EventSourceForm.WRITTEN + "{\"a\": \"b\"} meta:Org"))
                .hasMessageContaining("then | and the field or header read");
        assertThatThrownBy(() -> EventSourceForm.Answer.parse(EventSourceForm.WRITTEN + "{\"a\": |meta:Org"))
                .hasMessageContaining("is a JSON object");
        // A plain value is read as before.
        assertThat(EventSourceForm.Answer.parse("Contoso").value()).isEqualTo("Contoso");
    }

    @Test
    void aTypedFallbackBesideAStandardisedHeaderKeepsItsVariants() {
        final EventSourceForm.Answer standardised = new EventSourceForm.Answer(null, "Org", null, List.of(),
                Map.of("Contoso Limited", "Contoso Ltd"));
        final EventSourceForm.Row row = new EventSourceForm.Row(ORGANISATION, List.of(new EventSourceForm.Option(
                "Header 'Org', 'Contoso Limited' written as 'Contoso Ltd'", standardised)), "Type the organisation");

        final EventSourceForm.Answer answered = EventSourceForm.answered(row,
                "Header 'Org', 'Contoso Limited' written as 'Contoso Ltd'", "Unknown");

        assertThat(answered).isEqualTo(new EventSourceForm.Answer(null, "Org", "Unknown", List.of(),
                Map.of("Contoso Limited", "Contoso Ltd")));
    }

    private static Map<String, Map<String, String>> standard(final String variant) {
        return Map.of(ORGANISATION, Map.of(variant, "Contoso Ltd"));
    }

    private static Map<String, Integer> ordered(final String first, final int firstParts, final String second,
                                                final int secondParts) {
        final Map<String, Integer> out = new LinkedHashMap<>();
        out.put(first, firstParts);
        out.put(second, secondParts);
        return out;
    }

    private static List<String> hosts() {
        final List<String> out = new ArrayList<>();
        for (int i = 0; i <= EventSourceStandard.MOST_VALUES; i++) {
            out.add("web" + i);
        }
        out.add("web01");
        return out;
    }
}

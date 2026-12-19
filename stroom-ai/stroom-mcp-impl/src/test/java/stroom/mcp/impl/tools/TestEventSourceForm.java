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

import stroom.ai.impl.tools.JsonValues;
import stroom.ai.impl.tools.ToolRefusal;
import stroom.ai.impl.tools.generation.FieldMapping;
import stroom.ai.impl.tools.validation.EventSchema;

import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/// The EventSource form's rows, answers and the entries they write (decided by the user 2026-12-11).
class TestEventSourceForm {

    private static final EventSchema SCHEMA = EventSchema.parse(TranslationWorld.resource("event-logging-v4.1.0.xsd"));
    private static final List<String> CANDIDATES = EventSourceForm.candidates(SCHEMA);

    // Fifteen parts: Environment in twelve as Production and three as Test; Hostname in thirteen; Generator in all.
    private static final EventSourceHeaders.Headers HEADERS = EventSourceHeaders.of(parts());

    @Test
    void eachFormsMessageIsWordedOnItsOwnNamingNoAssistantItsTitleCarryingNoPlace() {
        // Decided by the user 2026-12-17 (chat 234): no "n of m" in the titles, messages not repeating them, and no
        // "assistant" named; a message still names the group, as an MCP client is shown no title.
        for (final String group : List.of("System", "Generator", "Device")) {
            final String title = EventSourceForm.title(group);
            final String intro = EventSourceForm.intro(group);
            assertThat(title).isEqualTo("EventSource " + group);
            assertThat(intro).doesNotStartWith(title).contains(group + " value of the events' EventSource")
                    .doesNotContainIgnoringCase("assistant");
        }
        assertThat(EventSourceForm.title(EventSourceForm.NAMES_EACH)).doesNotContain(" of ");
        assertThat(EventSourceForm.keepOneOf(List.of())).isEmpty();
        assertThat(EventSourceForm.keepOneOf(List.of("Device"))).isEqualTo(" Keep at least one Device value.");
        assertThat(EventSourceForm.NAMES_EACH_INTRO).doesNotStartWith(EventSourceForm.title(EventSourceForm.NAMES_EACH))
                .contains("EventSource/System/Name");
        assertThat(EventSourceForm.OPTIONAL_INTRO).doesNotStartWith(EventSourceForm.OPTIONAL_FORM_TITLE)
                .contains("EventSource");
    }

    @Test
    void headersOfferedAtTheSaveMakeNoRowAndAreNeverTheProposal() {
        // Decided by the user 2026-12-12: the save's form where the draft's step never finished.
        final EventSourceHeaders.Headers headers = EventSourceHeaders.of(List.of(Map.of("Environment", "Prod")));
        final Map<String, Object> mapping = Map.of("common", List.of(
                Map.of("path", "EventSource/Device/HostName", "field", "host")));

        final EventSourceForm.Plan plan = EventSourceForm.plan(mapping, List.of(EventSourceForm.ENVIRONMENT,
                        EventSourceForm.HOST_NAME, "System/Organisation"), headers, Map.of(), Map.of(), Map.of(),
                Set.of(), headers.headers(), List.of(), EventSourceForm.SampleFill.NONE);

        // Only the Environment, the user's to give, is a row; the header offered after another value, typed, its
        // default (decided by the user 2026-12-16: no "No header" option, which recorded nothing chosen).
        assertThat(plan.rows()).singleElement().satisfies(row -> {
            assertThat(row.element()).isEqualTo(EventSourceForm.ENVIRONMENT);
            assertThat(row.options()).extracting(EventSourceForm.Option::label)
                    .containsExactly(EventSourceForm.OTHER, "Header 'Environment': Prod")
                    .noneMatch(label -> label.startsWith("No header"));
            // A value the save proposes goes first, in the typed value's place.
            assertThat(EventSourceForm.withProposal(row, "Production").options())
                    .extracting(EventSourceForm.Option::label)
                    .containsExactly("'Production' (proposed)", "Header 'Environment': Prod");
        });
    }

    @Test
    void aProposedValueIsShownWholeNotCutAtThirtyCharacters() {
        // Haiku eval 56 (2026-12-14): 'Microsoft 365 unified audit lo...' - the user asked that options don't
        // truncate, and the paged forms' options wrap.
        final String generator = "Microsoft 365 unified audit log";
        final EventSourceForm.Row row = EventSourceForm.rowFor(EventSourceForm.GENERATOR, null);

        assertThat(EventSourceForm.withProposal(row, generator).options())
                .extracting(EventSourceForm.Option::label)
                .first()
                .isEqualTo("'" + generator + "' (proposed)");
    }

    @Test
    void theCandidatesAreLeavesTheSchemaHasAndNoCatchAll() {
        assertThat(CANDIDATES).contains("System/Name", "System/Environment", "Generator", "Device/HostName",
                        "Device/IPAddress", "Device/Location/Site", "Device/Location/TimeZoneName")
                .noneSatisfy(element -> assertThat(element).contains("Tag", "Data"))
                .doesNotContain("Device/Location");
        // Without a schema to read, the fixed list.
        assertThat(EventSourceForm.candidates(null)).contains("System/Name", "Device/HostName")
                .noneSatisfy(element -> assertThat(element).startsWith("Device/Location/"));
    }

    @Test
    void theRequiredElementsAreReadFromTheSchema() {
        // Decided by the user 2026-12-12: read from the build's schema, never a list. Device requires none of its
        // children, so any one will do: asked in its first candidate's row.
        assertThat(EventSourceForm.required(SCHEMA)).containsExactly(
                new EventSourceForm.Required("System/Name", "System/Name", List.of()),
                new EventSourceForm.Required("System/Environment", "System/Environment", List.of()),
                new EventSourceForm.Required("Generator", "Generator", List.of()),
                new EventSourceForm.Required("Device", "Device/HostName", List.of("Device/HostName",
                        "Device/IPAddress", "Device/MACAddress", "Device/Name", "Device/Id")));
        assertThat(EventSourceForm.required(null)).isEmpty();
    }

    @Test
    void anElementIsUnfilledWithNoEntryInCommonOrEveryRuleOrWithAPlaceholderAnywhere() {
        final List<EventSourceForm.Required> required = EventSourceForm.required(SCHEMA);
        final Map<String, Object> mapping = new LinkedHashMap<>();
        mapping.put("common", List.of(Map.of("path", "EventSource/System/Name", "value", "TODO system name"),
                Map.of("path", "EventSource/Device/IPAddress", "field", "ip")));
        mapping.put("events", List.of(
                Map.of("name", "a", "fields", List.of(Map.of("path", "EventSource/Generator", "value", "g"),
                        Map.of("path", "EventSource/System/Environment", "value", "Prod"))),
                Map.of("name", "b", "fields", List.of(Map.of("path", "EventSource/Generator", "value", "g")))));

        assertThat(EventSourceForm.unfilled(mapping, required)).extracting(EventSourceForm.Required::element)
                .containsExactly("System/Name", "System/Environment");

        // A shared template called in an element's place writes it.
        mapping.put("shared", List.of(Map.of("href", "site.xsl", "template", "system", "at",
                "EventSource/System")));
        assertThat(EventSourceForm.unfilled(mapping, required)).isEmpty();
    }

    @Test
    void aDeviceLocationOrClassificationNeverFillsDevice() {
        // Seen in Haiku eval 156 (2026-12-16): a header matched to Device/Location/Site counted as Device's value,
        // so Device was never asked. Decided by the user 2026-12-16: only a value that identifies the device (one of
        // the set's own children, read from the schema) fills it.
        final List<EventSourceForm.Required> required = EventSourceForm.required(SCHEMA);
        final Map<String, Object> mapping = new LinkedHashMap<>();
        mapping.put("common", List.of(Map.of("path", "EventSource/System/Name", "value", "S"),
                Map.of("path", "EventSource/System/Environment", "value", "Prod"),
                Map.of("path", "EventSource/Generator", "value", "g"),
                Map.of("path", "EventSource/Device/Location/Site", "value", "Sydney"),
                Map.of("path", "EventSource/Device/Classification/Text", "value", "OFFICIAL")));
        mapping.put("events", List.of());

        assertThat(EventSourceForm.unfilled(mapping, required)).extracting(EventSourceForm.Required::element)
                .containsExactly("Device");

        // A shared template called at a location writes no Device value either.
        mapping.put("shared", List.of(Map.of("href", "site.xsl", "template", "site", "at",
                "EventSource/Device/Location")));
        assertThat(EventSourceForm.unfilled(mapping, required)).extracting(EventSourceForm.Required::element)
                .containsExactly("Device");
    }

    @Test
    void aHeaderMatchedToADeviceLocationLeavesDeviceAsked() {
        final Map<String, String> matched = Map.of("Environment", "System/Environment", "Hostname",
                "Device/Location/Site");

        final EventSourceForm.Plan plan = EventSourceForm.plan(mapping(), CANDIDATES, HEADERS, matched, Map.of(),
                Map.of(), Set.of(), List.of(), EventSourceForm.required(SCHEMA), EventSourceForm.SampleFill.NONE);

        // Device asked in its own question, the location an optional value.
        assertThat(plan.rows()).extracting(EventSourceForm.Row::element).contains("Device");
        assertThat(plan.optional()).extracting(EventSourceForm.Extra::element).contains("Device/Location/Site");
    }

    @Test
    void aFallbackIsWrittenAsTheDefaultOfTheEntriesReadingTheElement() {
        final Map<String, Object> mapping = new LinkedHashMap<>();
        final List<Map<String, Object>> common = new ArrayList<>();
        common.add(new LinkedHashMap<>(Map.of("path", "EventSource/Device/HostName", "field", "host")));
        common.add(new LinkedHashMap<>(Map.of("path", "EventSource/Generator", "value", "g")));
        mapping.put("common", common);

        assertThat(EventSourceForm.applyFallbacks(mapping, Map.of("Device/HostName", "gw", "Generator", "x")))
                .isTrue();
        assertThat(common).containsExactly(Map.of("path", "EventSource/Device/HostName", "field", "host", "default",
                "gw"), Map.of("path", "EventSource/Generator", "value", "g"));
    }

    @Test
    void theAgentsMatchingIsCheckedNotMade() {
        final Map<String, Object> given = new LinkedHashMap<>();
        given.put("environment", "EventSource/System/Environment");
        // A header the agent matches to nothing.
        given.put("Generator", "");

        assertThat(EventSourceForm.matched(given, HEADERS, CANDIDATES))
                .containsExactly(Map.entry("Environment", "System/Environment"));
        assertThatThrownBy(() -> EventSourceForm.matched(Map.of("RemoteHost", "Device/HostName"), HEADERS,
                CANDIDATES)).isInstanceOf(ToolRefusal.class).hasMessageContaining("no sample part carries",
                "'Environment'");
        assertThatThrownBy(() -> EventSourceForm.matched(Map.of("Generator", "System/Tags"), HEADERS, CANDIDATES))
                .isInstanceOf(ToolRefusal.class).hasMessageContaining("not an EventSource element");
    }

    @Test
    void aRowOnlyForARealChoice() {
        final Map<String, Object> mapping = mapping(
                Map.of("path", "EventSource/System/Name", "value", "Web shop"),
                Map.of("path", "EventSource/System/Environment", "value", "TODO e.g. Prod"),
                Map.of("path", "EventSource/Generator", "value", "Web shop app"),
                Map.of("path", "EventSource/Device/HostName", "field", "host"),
                Map.of("path", "EventSource/Device/IPAddress", "field", "ip"));
        final Map<String, String> matched = new LinkedHashMap<>();
        matched.put("Hostname", "Device/HostName");
        matched.put("Generator", "Generator");

        final EventSourceForm.Plan plan = EventSourceForm.plan(mapping, CANDIDATES, HEADERS, matched, Map.of(),
                Map.of("System/Name", EventSourceForm.Answer.parse("Web shop")), Set.of());

        assertThat(plan.rows()).extracting(EventSourceForm.Row::element)
                // System/Name the user chose, IPAddress one record field alone: no row.
                .containsExactly("System/Environment", "Generator", "Device/HostName");
        assertThat(plan.fromRecords()).containsExactly("Device/IPAddress from 'ip'");
        final EventSourceForm.Row host = row(plan, "Device/HostName");
        // A record field and a header for one element: field, else the header, proposed; then each alone.
        assertThat(host.options()).extracting(EventSourceForm.Option::label).containsExactly(
                "Record field 'host', else header 'Hostname'", "Record field 'host'",
                "Header 'Hostname': web01, in 13 of 15 parts");
        assertThat(host.typedTitle()).contains("for parts without the header");
        // The draft's own Generator isn't the user's: proposed, the header first.
        assertThat(row(plan, "Generator").options()).extracting(EventSourceForm.Option::label).containsExactly(
                "Header 'Generator': logstash", "'Web shop app' (proposed)");
        // A placeholder is never proposed: only another value.
        assertThat(row(plan, "System/Environment").options()).isEmpty();
    }

    @Test
    void partsDisagreeingAreShownWithTheirCountsAndAValueGivenIsTheFallback() {
        final EventSourceForm.Plan plan = EventSourceForm.plan(mapping(Map.of("path",
                        "EventSource/System/Environment", "value", "Prod")), CANDIDATES, HEADERS,
                Map.of("Environment", "System/Environment"), Map.of("System/Environment", "Prod"), Map.of(),
                Set.of());

        assertThat(row(plan, "System/Environment").options()).extracting(EventSourceForm.Option::label)
                .containsExactly("Header 'Environment' (2 values, e.g. Production)", "'Prod' (as given)");
        // Every part carries it: no fallback.
        assertThat(row(plan, "System/Environment").options().getFirst().answer())
                .isEqualTo(new EventSourceForm.Answer(null, "Environment", null));
    }

    @Test
    void anAnswerKeptOrGivenIsSettledAndASkippedElementNotAsked() {
        final EventSourceForm.Plan plan = EventSourceForm.plan(mapping(), CANDIDATES, HEADERS, Map.of(),
                Map.of(), Map.of("Generator", EventSourceForm.Answer.parse("meta:Generator")), Set.of("System/Name"));

        assertThat(plan.settled()).containsOnlyKeys("Generator");
        // No Device at all: a row of its own, its typed box the host's name.
        assertThat(plan.rows()).extracting(EventSourceForm.Row::element)
                .containsExactly("System/Environment", "Device/HostName");
        assertThat(row(plan, "Device/HostName").typedTitle()).isEqualTo("Type the device's host name");
    }

    @Test
    void anElementTheSitesSharedTemplateWritesIsNeitherAskedNorSettled() {
        // Decided by the user 2026-12-12: the generator can't override the template (an entry below a shared call is
        // written twice), so asking was pointless.
        final Map<String, Object> mapping = mapping(Map.of("path", "EventSource/Generator", "value", "app"));
        mapping.put("shared", List.of(Map.of("href", "Site Device", "template", "device", "at",
                "EventSource/Device")));

        final EventSourceForm.Plan plan = EventSourceForm.plan(mapping, CANDIDATES, HEADERS,
                Map.of("Hostname", "Device/HostName", "Generator", "Generator"),
                Map.of("System/Name", "Shop", "System/Environment", "Prod"),
                Map.of("Device/Name", EventSourceForm.Answer.parse("Front door")), Set.of());

        // The System/Name given (the agent's) is suggested (decided by the user 2026-12-14); no Device row.
        assertThat(plan.rows()).extracting(EventSourceForm.Row::element).containsExactly("System/Name",
                "Generator");
        assertThat(plan.settled()).isEmpty();
    }

    @Test
    void aDeviceElementAnsweredBeforeLeavesNoHostNameRow() {
        final EventSourceForm.Plan plan = EventSourceForm.plan(mapping(), CANDIDATES, HEADERS, Map.of(),
                Map.of("System/Name", "Shop", "System/Environment", "Prod", "Generator", "app"),
                Map.of("Device/Name", EventSourceForm.Answer.parse("Front door")), Set.of());

        // Only the System/Name given, the agent's, suggested (decided by the user 2026-12-14): no Device/HostName.
        assertThat(plan.rows()).extracting(EventSourceForm.Row::element).containsExactly("System/Name");
        assertThat(plan.settled()).containsOnlyKeys("Device/Name");
    }

    @Test
    void theAnswersAreTheOptionsTheTypedTextAFallbackBesideAHeaderOtherwiseTheValue() {
        final EventSourceForm.Plan plan = EventSourceForm.plan(mapping(Map.of("path",
                        "EventSource/Device/HostName", "field", "host")), CANDIDATES, HEADERS,
                Map.of("Hostname", "Device/HostName"), Map.of(), Map.of(), Set.of());
        final EventSourceForm.Row host = row(plan, "Device/HostName");

        assertThat(EventSourceForm.answered(host, "Record field 'host', else header 'Hostname'", ""))
                .isEqualTo(new EventSourceForm.Answer("host", "Hostname", null));
        assertThat(EventSourceForm.answered(host, "Record field 'host', else header 'Hostname'", "unknown"))
                .isEqualTo(new EventSourceForm.Answer("host", "Hostname", "unknown"));
        assertThat(EventSourceForm.answered(host, "Record field 'host'", "web99"))
                .isEqualTo(new EventSourceForm.Answer(null, null, "web99"));
        assertThat(EventSourceForm.answered(host, EventSourceForm.OTHER, "web99"))
                .isEqualTo(new EventSourceForm.Answer(null, null, "web99"));
        assertThat(EventSourceForm.answered(host, EventSourceForm.OTHER, " ")).isNull();
    }

    @Test
    void theChoicesArgumentIsReadAndInvalidOnesRefused() {
        assertThat(EventSourceForm.Answer.parse("field:host|meta:Hostname|unknown"))
                .isEqualTo(new EventSourceForm.Answer("host", "Hostname", "unknown"));
        assertThat(EventSourceForm.Answer.parse("meta:Environment")).isEqualTo(
                new EventSourceForm.Answer(null, "Environment", null));
        // A value holding the separator is kept whole.
        assertThat(EventSourceForm.Answer.parse("Web | shop")).isEqualTo(
                new EventSourceForm.Answer(null, null, "Web | shop"));
        assertThat(EventSourceForm.Answer.parse("field:host|meta:Hostname|unknown").text())
                .isEqualTo("field:host|meta:Hostname|unknown");
        // The entry the generator writes as the field, else the header, else the value
        // (TestXsltGeneratorEventSourceFallbacks runs it).
        assertThat(EventSourceForm.Answer.parse("field:host|meta:Hostname|unknown")
                .entry("EventSource/Device/HostName")).isEqualTo(Map.of("path", "EventSource/Device/HostName",
                "field", "host", "meta_fallback", List.of("Hostname"), "default", "unknown"));
        // Fields tried in turn, written as any_of.
        final EventSourceForm.Answer inTurn = EventSourceForm.Answer.parse("field:a|field:b|unknown");
        assertThat(inTurn).isEqualTo(new EventSourceForm.Answer("a", null, "unknown", List.of("b")));
        assertThat(inTurn.text()).isEqualTo("field:a|field:b|unknown");
        assertThat(inTurn.said()).isEqualTo("record field 'a', else record field 'b', else 'unknown'");
        assertThat(inTurn.entry("EventSource/Device/HostName")).isEqualTo(Map.of("path",
                "EventSource/Device/HostName", "any_of", List.of("a", "b"), "default", "unknown"));
        FieldMapping.fromJson(inTurn.entry("EventSource/Device/HostName"));
        for (final String wrong : List.of("", "meta:A|field:b", "field:", "meta:a'b", "field:a|field:")) {
            assertThatThrownBy(() -> EventSourceForm.Answer.parse(wrong)).as(wrong)
                    .isInstanceOf(ToolRefusal.class);
        }
        assertThat(EventSourceForm.choices(Map.of("EventSource/Generator", "logstash"), CANDIDATES))
                .containsEntry("Generator", new EventSourceForm.Answer(null, null, "logstash"));
        assertThatThrownBy(() -> EventSourceForm.choices(Map.of("System/Tags", "a"), CANDIDATES))
                .isInstanceOf(ToolRefusal.class).hasMessageContaining("not an EventSource element");
        // Kept answers that can't be read are asked again rather than failing.
        assertThat(EventSourceForm.kept(Map.of("Generator", "", "System/Name", "Shop")))
                .containsOnlyKeys("System/Name");
    }

    @Test
    void eachAnswerWritesAValidEntryInPlaceOfTheDrafts() {
        final Map<String, Object> mapping = mapping(
                Map.of("path", "EventTime/TimeCreated", "field", "time"),
                Map.of("path", "EventSource/System/Environment", "value", "TODO e.g. Prod"),
                Map.of("path", "EventSource/Device/HostName", "field", "host"));
        final Map<String, EventSourceForm.Answer> answers = new LinkedHashMap<>();
        answers.put("System/Environment", EventSourceForm.Answer.parse("meta:Environment|Production"));
        answers.put("Device/HostName", EventSourceForm.Answer.parse("field:host|meta:Hostname"));
        answers.put("Generator", EventSourceForm.Answer.parse("meta:Generator"));
        answers.put("System/Classification/Text", EventSourceForm.Answer.parse("OFFICIAL"));

        EventSourceForm.apply(mapping, answers);

        final List<Map<String, Object>> common = JsonValues.maps(mapping.get("common"));
        assertThat(common.get(1)).isEqualTo(Map.of("path", "EventSource/System/Environment", "meta", "Environment",
                "default", "Production"));
        assertThat(common.get(2)).isEqualTo(Map.of("path", "EventSource/Device/HostName", "field", "host",
                "meta_fallback", List.of("Hostname")));
        assertThat(common).hasSize(5);
        // Each a valid entry.
        common.forEach(FieldMapping::fromJson);
        assertThat(EventSourceForm.toKept(answers)).containsEntry("System/Environment",
                "meta:Environment|Production");
    }

    @Test
    void aHeadersOptionLabelIsShortItsValuesPartsGoToTheTableShownBeforeTheForm() {
        // Seen in the 2026-12-17 audit: "Header 'LoggingHostname': azlog-col01.contoso.example (8 parts),
        // azlog-col02.contoso.example (6 parts), azlog-col-test01.contoso.example (1 part)" (145 characters).
        // Decided by the user 2026-12-17: labels about 80 characters at most, the detail in the chat.
        final List<Map<String, String>> parts = new ArrayList<>();
        for (int i = 0; i < 8; i++) {
            parts.add(Map.of("LoggingHostname", "azlog-col01.contoso.example"));
        }
        for (int i = 0; i < 6; i++) {
            parts.add(Map.of("LoggingHostname", "azlog-col02.contoso.example"));
        }
        parts.add(Map.of("LoggingHostname", "azlog-col-test01.contoso.example"));
        final EventSourceHeaders.Headers headers = EventSourceHeaders.of(parts);
        final EventSourceHeaders.Header header = headers.named("LoggingHostname").orElseThrow();

        assertThat(EventSourceForm.headerLabel(header, 15))
                .isEqualTo("Header 'LoggingHostname' (3 values, e.g. azlog-col01.contoso.example)")
                .hasSizeLessThanOrEqualTo(80);
        assertThat(EventSourceForm.headerLabel(header, 16))
                .isEqualTo("Header 'LoggingHostname' (3 values, e.g. azlog-col01.contoso.example), in 15 of 16 parts");
        // A long value is cut in the label.
        final EventSourceHeaders.Header longValue = EventSourceHeaders.of(List.of(Map.of("H", "x".repeat(100))))
                .named("H").orElseThrow();
        assertThat(EventSourceForm.headerLabel(longValue, 1)).isEqualTo("Header 'H': " + "x".repeat(40) + "...");

        final EventSourceForm.Plan plan = EventSourceForm.plan(mapping(), CANDIDATES, headers,
                Map.of("LoggingHostname", "Device/HostName"), Map.of(), Map.of(), Set.of());
        final List<EventSourceForm.Row> rows = plan.rows();
        assertThat(rows).allSatisfy(row -> {
            assertThat(EventSourceForm.description(row)).hasSizeLessThanOrEqualTo(150);
            row.options().forEach(option -> assertThat(option.label()).hasSizeLessThanOrEqualTo(90));
        });
        assertThat(EventSourceForm.sourcesTable(rows)).hasValueSatisfying(table -> assertThat(table).contains(
                "| Header 'LoggingHostname' | azlog-col01.contoso.example (8 parts), azlog-col02.contoso.example (6 "
                + "parts), azlog-col-test01.contoso.example (1 part) |"));
        // The label still reads back to its answer.
        final EventSourceForm.Row hostRow = rows.stream()
                .filter(row -> row.options().stream()
                        .anyMatch(option -> option.label().startsWith("Header 'LoggingHostname'")))
                .findFirst()
                .orElseThrow();
        final EventSourceForm.Option option = hostRow.options().stream()
                .filter(each -> each.label().contains("(3 values, e.g. azlog-col01.contoso.example)"))
                .findFirst()
                .orElseThrow();
        assertThat(EventSourceForm.answered(hostRow, option.label(), "")).isEqualTo(option.answer());
    }

    @Test
    void theSourcesTableIsEmptyWhereTheRowsShowNothing() {
        assertThat(EventSourceForm.sourcesTable(List.of())).isEmpty();
        assertThat(EventSourceForm.sourcesTable(List.of(new EventSourceForm.Row("Generator", List.of(
                new EventSourceForm.Option("'x' (suggested)", new EventSourceForm.Answer(null, null, "x"), null,
                        null, true)), "Type another generator")))).isEmpty();
        assertThat(EventSourceForm.shownFirst(List.of(), null)).isNull();
        assertThat(EventSourceForm.shownFirst(List.of(), "T")).isEqualTo("T");
    }

    // Decided by the user 2026-12-17: what the sample shows of the required values is always shown before their
    // forms over /mcp, as in Stroom AI's chat, not only where a value is standardised or optional values are asked.
    @Test
    void theRequiredValuesSourcesAreAlwaysShownFirst() {
        final EventSourceForm.Plan plan = EventSourceForm.plan(mapping(), CANDIDATES, HEADERS,
                Map.of("Environment", "System/Environment"), Map.of(), Map.of(), Set.of());
        assertThat(plan.rows()).flatExtracting(EventSourceForm.Row::options).extracting(EventSourceForm.Option::label)
                .noneMatch(label -> label.endsWith(EventSourceStandard.STANDARDISED));
        final String sources = EventSourceForm.sourcesTable(plan.rows()).orElseThrow();

        assertThat(EventSourceForm.shownFirst(plan.rows(), null)).isEqualTo(sources);
        assertThat(EventSourceForm.shownFirst(plan.rows(), "T")).isEqualTo(sources + "\n\nT");
    }

    @Test
    void theChatNoteListsEachRowAndTheArgument() {
        final EventSourceForm.Plan plan = EventSourceForm.plan(mapping(), CANDIDATES, HEADERS,
                Map.of("Environment", "System/Environment"), Map.of(), Map.of(), Set.of());

        assertThat(EventSourceForm.chatNote(plan.rows())).contains(
                "System/Environment: Header 'Environment': Production (12 parts), Test (3 parts)",
                "Device/HostName: nothing in the records or headers", EventSourceForm.CHOICES_ARG,
                "meta:Environment|Production", "stroom:meta('RemoteAddress')");
    }

    @Test
    void aRequiredElementsRowAsksItsFallbackOnlyWhereTheSampleShowsGaps() {
        final Map<String, Object> mapping = mapping(Map.of("path", "EventSource/Device/HostName", "field", "host"),
                Map.of("path", "EventSource/System/Name", "value", "Shop"));
        final Map<String, String> given = Map.of("System/Name", "Shop", "System/Environment", "Prod", "Generator",
                "app");

        // Every sampled record fills it: no row.
        assertThat(plan(mapping, given, fill(Map.of("host", Arrays.asList("a", "b"))))
                .rows()).isEmpty();
        // Can't be told: no row.
        assertThat(plan(mapping, given, EventSourceForm.SampleFill.NONE).rows()).isEmpty();
        // Gaps: one row, the source and its fallback; nothing to propose, so asked plainly.
        final EventSourceForm.Row host = plan(mapping, given, fill(Map.of("host", Arrays.asList("a", "b", null))))
                .rows().getFirst();
        // Filled in most records: a question of Device's of its own (decided by the user 2026-12-14), which may be
        // left out.
        assertThat(host.element()).isEqualTo("Device/HostName");
        assertThat(host.set()).isEqualTo("Device");
        assertThat(host.options()).extracting(EventSourceForm.Option::label)
                .containsExactly("Record field 'host'", Consent.LEAVE_OUT);
        assertThat(host.typedTitle()).isEqualTo("Type the host name for where the chosen source is empty, or "
                                                + "another host name");
        // What the sample shows is said in the table before the form, the description short (decided by the user
        // 2026-12-17).
        assertThat(EventSourceForm.description(host)).doesNotContain("sampled records").hasSizeLessThanOrEqualTo(150);
        assertThat(EventSourceForm.sourcesTable(List.of(host))).hasValue("""
                What the sample shows of the required EventSource values:

                | EventSource element | Source | Sample values |
                |---|---|---|
                | Device/HostName | Record field 'host' | a (1 record), b (1 record); empty in 1 of 3 sampled \
                records |""");
        assertThat(host.revealing()).containsExactly("Record field 'host'");
        // The typed text beside the field is its fallback; with nothing typed, none.
        assertThat(EventSourceForm.answered(host, "Record field 'host'", "unknown"))
                .isEqualTo(new EventSourceForm.Answer("host", null, "unknown"));
        assertThat(EventSourceForm.answered(host, "Record field 'host'", ""))
                .isEqualTo(new EventSourceForm.Answer("host", null, null));
        assertThat(EventSourceForm.answered(host, EventSourceForm.OTHER, "web99"))
                .isEqualTo(new EventSourceForm.Answer(null, null, "web99"));
        // A fixed value needs none.
        final Map<String, Object> fixed = mapping(Map.of("path", "EventSource/Device/HostName", "value", "gw"));
        assertThat(plan(fixed, given, fill(Map.of())).rows()).isEmpty();
    }

    @Test
    void anOptionalValueWhoseSourceSomePartsOrRecordsLackHasItsGapSaidForItsFallback() {
        // Decided by the user 2026-12-17 (chat 238): the optional values' form asks a fallback for these only.
        final List<EventSourceForm.Extra> optional = List.of(
                new EventSourceForm.Extra("System/Classification/Text", new EventSourceForm.Answer(null, "Hostname",
                        null), false),
                new EventSourceForm.Extra("System/Version", new EventSourceForm.Answer("ver", null, null), true),
                new EventSourceForm.Extra("System/Organisation", new EventSourceForm.Answer(null, "Generator", null),
                        false),
                new EventSourceForm.Extra("Device/Location/Site", new EventSourceForm.Answer(null, null, "HQ"), false),
                new EventSourceForm.Extra("System/Description", new EventSourceForm.Answer("desc", null, null),
                        true));

        assertThat(EventSourceForm.optionalGaps(optional, HEADERS, fill(Map.of("ver", Arrays.asList("1", null, "2"),
                "desc", List.of("a", "b")))))
                .containsExactly(Map.entry("System/Classification/Text", "missing from 2 of 15 parts"),
                        Map.entry("System/Version", "empty in 1 of 3 sampled records"));
        assertThat(EventSourceForm.optionalGaps(optional, HEADERS, EventSourceForm.SampleFill.NONE))
                .containsOnlyKeys("System/Classification/Text");
        // Each fallback box's placeholder: the source's commonest value, then where it is written (decided by the user
        // 2026-12-18: the placeholder had no example and named no source).
        assertThat(EventSourceForm.optionalFallbacks(optional, HEADERS, fill(Map.of("ver", Arrays.asList("1.2", null,
                "1.2", "1.3")))))
                .containsExactly(Map.entry("System/Classification/Text",
                                "web01 (written where the Hostname header is missing; leave empty for none)"),
                        Map.entry("System/Version", "1.2 (written where record field 'ver' is empty; leave empty for "
                                                    + "none)"));
    }

    @Test
    void aHeaderMissingFromSomePartsIsOneRowItsValuesThenWhatIsMissing() {
        // Seen in chat 237: the header's values in one row and what is missing in another, with no source named.
        // Decided by the user 2026-12-17: a row a source, each value with its count, what is missing after them.
        final List<Map<String, String>> parts = new ArrayList<>();
        for (int i = 0; i < 15; i++) {
            final Map<String, String> part = new LinkedHashMap<>();
            if (i < 14) {
                part.put("Environment", i < 13
                        ? "Production"
                        : "PreProduction");
            }
            part.put("Organisation", i < 14
                    ? "Contoso Ltd"
                    : "Contoso Limited");
            parts.add(part);
        }
        final EventSourceForm.Plan plan = EventSourceForm.plan(mapping(), CANDIDATES, EventSourceHeaders.of(parts),
                Map.of("Environment", "System/Environment"), Map.of(), Map.of(), Set.of(), List.of(),
                EventSourceForm.required(SCHEMA), EventSourceForm.SampleFill.NONE);

        assertThat(EventSourceForm.sourcesTable(List.of(row(plan, "System/Environment")))).hasValue("""
                What the sample shows of the required EventSource values:

                | EventSource element | Source | Sample values |
                |---|---|---|
                | System/Environment | Header 'Environment' | Production (13 parts), PreProduction (1 part); missing \
                from 1 of 15 parts |""");
    }

    @Test
    void aRecordFieldsValuesAreEachShownWithTheirRecordsTheFirstFewThenHowManyMore() {
        final Map<String, Object> mapping = mapping(Map.of("path", "EventSource/System/Environment", "field", "env"));
        final EventSourceForm.Plan plan = plan(mapping, Map.of("System/Name", "Shop", "Generator", "app"),
                fill(Map.of("env", Arrays.asList("Test", "Prod", "Prod", "Dev", null, "UAT", "Prod", "Test"))));

        assertThat(EventSourceForm.sourcesTable(List.of(row(plan, "System/Environment")))).hasValueSatisfying(
                table -> assertThat(table).contains("| System/Environment | Record field 'env' | Prod (3 records), "
                                                    + "Test (2 records), Dev (1 record) and 1 more; empty in 1 of 8 "
                                                    + "sampled records |"));
    }

    @Test
    void aSourceTypesSystemNameRowIsNamedByItsSourceType() {
        final EventSourceForm.Row typeRow = EventSourceForm.typeRows(List.of("ExchangeOnline"), Map.of()).getFirst()
                .withOptions(List.of(new EventSourceForm.Option("Header 'Tenant': Contoso",
                        new EventSourceForm.Answer(null, "Tenant", null), null, null, false, null,
                        "Contoso (2 parts)")));

        assertThat(EventSourceForm.sourcesTable(List.of(typeRow))).hasValueSatisfying(table -> assertThat(table)
                .contains("| System/Name (ExchangeOnline) | Header 'Tenant' | Contoso (2 parts) |"));
    }

    @Test
    void anotherSourceOfTheRowFillingEveryGapIsProposedAsTheFallback() {
        final Map<String, Object> mapping = mapping(Map.of("path", "EventSource/Device/HostName", "field", "host"),
                Map.of("path", "EventSource/Device/HostName", "field", "node"));
        final Map<String, String> given = Map.of("System/Name", "Shop", "System/Environment", "Prod", "Generator",
                "app");

        final EventSourceForm.Row host = plan(mapping, given, fill(Map.of(
                "host", Arrays.asList("a", null, null),
                "node", Arrays.asList(null, "n2", "n3")))).rows().getFirst();

        assertThat(host.options()).extracting(EventSourceForm.Option::label).startsWith(
                "Record field 'host', else record field 'node' (proposed)");
        final EventSourceForm.Answer proposed = host.options().getFirst().answer();
        assertThat(proposed).isEqualTo(new EventSourceForm.Answer("host", null, null, List.of("node")));
        assertThat(proposed.entry("EventSource/Device/HostName")).containsEntry("any_of", List.of("host", "node"));
        // A field filling only some of the gaps is no proposal.
        final EventSourceForm.Row partly = plan(mapping, given, fill(Map.of(
                "host", Arrays.asList("a", null, null),
                "node", Arrays.asList(null, "n2", null)))).rows().getFirst();
        assertThat(partly.options()).extracting(EventSourceForm.Option::label).noneMatch(label -> label
                .endsWith("(proposed)"));
    }

    @Test
    void theOneValueASourceHoldsIsProposedAsItsFallbackAndEveryOtherValueAsksPlainly() {
        final Map<String, Object> mapping = mapping(Map.of("path", "EventSource/Device/HostName", "field", "host"));
        final Map<String, String> given = Map.of("System/Name", "Shop", "System/Environment", "Prod", "Generator",
                "app");

        final EventSourceForm.Row same = plan(mapping, given, fill(Map.of("host", Arrays.asList("gw", "gw", null))))
                .rows().getFirst();
        assertThat(same.options()).extracting(EventSourceForm.Option::label).containsExactly(
                "Record field 'host', else 'gw' (proposed)", "Record field 'host'", Consent.LEAVE_OUT);
        assertThat(same.options().getFirst().answer()).isEqualTo(new EventSourceForm.Answer("host", null, "gw"));
        // The user changes the fallback: the typed text replaces the one proposed.
        assertThat(EventSourceForm.answered(same, "Record field 'host', else 'gw' (proposed)", "other"))
                .isEqualTo(new EventSourceForm.Answer("host", null, "other"));
        // One record holding it is no evidence of one value; filled in only one record of three, it is an option of
        // Device's own question.
        final EventSourceForm.Row device = plan(mapping, given, fill(Map.of("host", Arrays.asList("gw", null,
                null)))).rows().getFirst();
        assertThat(device.element()).isEqualTo("Device");
        assertThat(device.options()).extracting(EventSourceForm.Option::label)
                .containsExactly("Device/HostName: Record field 'host'");
        assertThat(device.other()).isEqualTo(EventSourceForm.OTHER);
    }

    @Test
    void aHeaderAlwaysAsksItsFallbackAndOneValueInEveryPartIsProposed() {
        final EventSourceHeaders.Headers headers = EventSourceHeaders.of(List.of(
                Map.of("Environment", "Prod", "Generator", "logstash"),
                Map.of("Environment", "Test", "Generator", "logstash")));
        final List<EventSourceForm.Required> required = EventSourceForm.required(SCHEMA);

        final EventSourceForm.Plan plan = EventSourceForm.plan(mapping(), CANDIDATES, headers,
                Map.of("Environment", "System/Environment", "Generator", "Generator"),
                Map.of("System/Name", "Shop"), Map.of(), Set.of(), List.of(), required,
                EventSourceForm.SampleFill.NONE);

        assertThat(row(plan, "System/Environment").typedTitle()).isEqualTo("Type the environment for where the "
                                                                          + "chosen source is empty, or another "
                                                                          + "environment");
        assertThat(EventSourceForm.description(row(plan, "System/Environment")))
                .isEqualTo("Which environment the source system runs in, e.g. production or test. A value typed "
                           + "with a source fills it where the source is empty.");
        assertThat(EventSourceForm.sourcesTable(List.of(row(plan, "System/Environment")))).hasValueSatisfying(
                table -> assertThat(table).contains("| System/Environment | Header 'Environment' | Prod (1 part), Test "
                                                    + "(1 part); can be missing from a part |"));
        assertThat(row(plan, "System/Environment").options()).extracting(EventSourceForm.Option::label)
                .containsExactly("Header 'Environment' (2 values, e.g. Prod)");
        assertThat(row(plan, "Generator").options()).extracting(EventSourceForm.Option::label).containsExactly(
                "Header 'Generator', else 'logstash' (proposed)", "Header 'Generator': logstash");
        // Not required: no fallback asked.
        final EventSourceForm.Plan organisation = EventSourceForm.plan(mapping(), CANDIDATES, headers,
                Map.of("Environment", "System/Organisation"), Map.of("System/Name", "Shop",
                        "System/Environment", "Prod", "Generator", "app"), Map.of(), Set.of(), List.of(), required,
                EventSourceForm.SampleFill.NONE);
        // Nor a row (decided by the user 2026-12-14): an optional value, shown in the table.
        assertThat(organisation.rows()).extracting(EventSourceForm.Row::element)
                .doesNotContain("System/Organisation");
        assertThat(organisation.optional()).containsExactly(new EventSourceForm.Extra("System/Organisation",
                new EventSourceForm.Answer(null, "Environment", null), false));
    }

    @Test
    void aDevicesFallbackIsAskedOnceAndOnlyWhereNoSourceBelowItFillsTheRecord() {
        // Device: any one of its children will do.
        final Map<String, Object> mapping = mapping(Map.of("path", "EventSource/Device/HostName", "field", "host"),
                Map.of("path", "EventSource/Device/IPAddress", "field", "ip"));
        final Map<String, String> given = Map.of("System/Name", "Shop", "System/Environment", "Prod", "Generator",
                "app");

        // The address fills the record the host name leaves empty: Device is never empty.
        assertThat(plan(mapping, given, fill(Map.of("host", Arrays.asList("a", null),
                "ip", Arrays.asList(null, "10.0.0.1")))).rows()).isEmpty();
        // Neither fills the second record: asked once, in the first child's row.
        final EventSourceForm.Plan gaps = plan(mapping, given, fill(Map.of("host", Arrays.asList("a", null),
                "ip", Arrays.asList(null, null))));
        // Neither fills most records: Device's own question offers both, each saying the element it fills.
        assertThat(gaps.rows()).extracting(EventSourceForm.Row::element).containsExactly("Device");
        assertThat(gaps.rows().getFirst().options()).extracting(EventSourceForm.Option::label)
                .startsWith("Device/HostName: Record field 'host'", "Device/IPAddress: Record field 'ip'");
        assertThat(gaps.rows().getFirst().at("Device/IPAddress: Record field 'ip'")).isEqualTo("Device/IPAddress");
        assertThat(gaps.fromRecords()).isEmpty();
    }

    @Test
    void theChatNoteNamesEachFallbackAskedWithItsSourceAndTheSyntax() {
        final Map<String, Object> mapping = mapping(Map.of("path", "EventSource/Device/HostName", "field", "host"));
        final Map<String, String> given = Map.of("System/Name", "Shop", "System/Environment", "Prod", "Generator",
                "app");

        assertThat(EventSourceForm.chatNote(plan(mapping, given, fill(Map.of("host", Arrays.asList("gw", "gw",
                null)))).rows())).contains("Device/HostName: Record field 'host', else 'gw' (proposed) or Record "
                                           + "field 'host': gw (2 records); empty in 1 of 3 sampled records (a "
                                           + "fallback is asked, as record field 'host' is empty in 1 of 3 sampled "
                                           + "records: \"field:host|gw\" takes the proposal, or give "
                                           + "\"field:host|<fallback>\")");
        assertThat(EventSourceForm.chatNote(plan(mapping, given, fill(Map.of("host", Arrays.asList("a", "b",
                null)))).rows())).contains("Device/HostName: Record field 'host': a (1 record), b (1 record); "
                                           + "empty in 1 of 3 sampled records (a fallback is asked, as record field "
                                           + "'host' is empty in 1 of 3 sampled records: give "
                                           + "\"field:host|<fallback>\")");
    }

    @Test
    void aFieldNameHoldingSpacesIsReadWrittenAndAskedAsItIsSpelt() {
        // Asked by the user 2026-12-13: a JSON key "Host Name" or {"device info": {"host name": ...}} (named
        // `device info.host name`), a CSV heading "Host Name" (Data Splitter trims a heading's ends).
        for (final String name : List.of("Host Name", "device info.host name")) {
            // (a) The chat syntax reads it whole, the space after the separator's colon aside.
            final EventSourceForm.Answer answer = EventSourceForm.Answer.parse("field:" + name + "|unknown");
            assertThat(answer).isEqualTo(new EventSourceForm.Answer(name, null, "unknown"));
            assertThat(answer.text()).isEqualTo("field:" + name + "|unknown");
            assertThat(EventSourceForm.Answer.parse(answer.text())).isEqualTo(answer);
            assertThat(EventSourceForm.Answer.parse("field: " + name + " | unknown")).isEqualTo(answer);
            final EventSourceForm.Answer inTurn = EventSourceForm.Answer.parse("field:" + name
                                                                               + "|field:Other Host|meta:Hostname|x");
            assertThat(inTurn).isEqualTo(new EventSourceForm.Answer(name, "Hostname", "x", List.of("Other Host")));
            assertThat(EventSourceForm.Answer.parse(inTurn.text())).isEqualTo(inTurn);
            // (c) The entry written: the name as it is spelt, in field and any_of.
            assertThat(answer.entry("EventSource/Device/HostName")).isEqualTo(Map.of("path",
                    "EventSource/Device/HostName", "field", name, "default", "unknown"));
            assertThat(inTurn.entry("EventSource/Device/HostName")).isEqualTo(Map.of("path",
                    "EventSource/Device/HostName", "any_of", List.of(name, "Other Host"), "meta_fallback",
                    List.of("Hostname"), "default", "x"));
            FieldMapping.fromJson(inTurn.entry("EventSource/Device/HostName"));

            // (b) The draft's row: its label and the answer it gives back.
            final Map<String, Object> mapping = mapping(Map.of("path", "EventSource/Device/HostName", "field",
                    name));
            final Map<String, String> given = Map.of("System/Name", "Shop", "System/Environment", "Prod",
                    "Generator", "app");
            final EventSourceForm.Row row = plan(mapping, given, fill(Map.of(name, Arrays.asList("a", null))))
                    .rows().getFirst();
            assertThat(row.options()).extracting(EventSourceForm.Option::label)
                    .startsWith("Device/HostName: Record field '" + name + "'");
            assertThat(EventSourceForm.sourcesTable(List.of(row))).hasValueSatisfying(table -> assertThat(table)
                    .contains("| Device/HostName | Record field '" + name + "' | a (1 record); empty in 1 of 2 "
                              + "sampled records |"));
            assertThat(EventSourceForm.answered(row, "Device/HostName: Record field '" + name + "'", "unknown"))
                    .isEqualTo(answer);
            EventSourceForm.apply(mapping, Map.of("Device/HostName", answer));
            assertThat(JsonValues.maps(mapping.get("common"))).containsExactly(answer.entry(
                    "EventSource/Device/HostName"));

            // (e) A fallback that is the field's name is no plain value; one differing in case is another name (JSON
            // keys and headings are case-sensitive), so a plain value; one differing only in the spaces at its ends
            // is read without them, so the field's name.
            final EventSourceAnswers.Validator check = EventSourceCheck.sourcesAsFallbacks(mapping(Map.of("path",
                    "EventSource/Device/HostName", "field", name)), List.of());
            assertThat(check.refusal("Device/HostName", EventSourceForm.Answer.parse("field:host|" + name)))
                    .hasValueSatisfying(problem -> assertThat(problem).contains("'" + name + "' is a record field",
                            "\"field:host|field:" + name + "\""));
            assertThat(check.refusal("Device/HostName", EventSourceForm.Answer.parse("field:host| " + name + " ")))
                    .isPresent();
            assertThat(check.refusal("Device/HostName", EventSourceForm.Answer.parse("field:host|"
                                                                                     + name.toUpperCase())))
                    .isEmpty();
        }
    }

    @Test
    void aFieldNameStartingWithTheSyntaxsWordsIsReadAndOneHoldingTheSeparatorIsSplit() {
        assertThat(EventSourceForm.Answer.parse("field:meta:Host|x"))
                .isEqualTo(new EventSourceForm.Answer("meta:Host", null, "x"));
        assertThat(EventSourceForm.Answer.parse("field:field:Host|x"))
                .isEqualTo(new EventSourceForm.Answer("field:Host", null, "x"));
        // A '|' in a field's name can't be given in the chat: it splits there.
        assertThat(EventSourceForm.Answer.parse("field:a|b|x")).isEqualTo(new EventSourceForm.Answer("a", null,
                "b|x"));
    }

    @Test
    void aJsonKeyWithSpacesAtItsEndsIsNamedNormalisedFromTheMappingToTheEntryWritten() {
        // A JSON key " Pad Name " is named with its white space normalised, 'Pad Name', everywhere (decided by the
        // user 2026-12-13): the records as read, the mapping's entries, the form's options and an answer, however
        // the answer spells it; the XSLT reads the key normalised.
        final String spaced = " Pad Name ";
        final String normal = "Pad Name";
        final Map<String, Object> mapping = mapping(Map.of("path", "EventSource/Device/HostName", "field", spaced));
        final Map<String, String> given = Map.of("System/Name", "Shop", "System/Environment", "Prod", "Generator",
                "app");

        final EventSourceForm.Row row = plan(mapping, given, fill(Map.of(normal, Arrays.asList("a", null))))
                .rows().getFirst();

        assertThat(row.options()).extracting(EventSourceForm.Option::label)
                .startsWith("Device/HostName: Record field '" + normal + "'");
        final EventSourceForm.Answer answer = EventSourceForm.answered(row, "Device/HostName: Record field '"
                                                                            + normal + "'", "unknown");
        assertThat(answer).isEqualTo(new EventSourceForm.Answer(normal, null, "unknown"));
        // Kept as text and read again (the save, a later draft), or given in the chat however spaced: the field
        // normalised.
        for (final EventSourceForm.Answer again : List.of(EventSourceForm.Answer.parse(answer.text()),
                EventSourceForm.Answer.parse("field:Pad Name|unknown"),
                EventSourceForm.Answer.parse("field:\"  Pad   Name \"|unknown"))) {
            final Map<String, Object> written = mapping(Map.of("path", "EventSource/Device/HostName", "field",
                    spaced), Map.of("path", "EventDetail/Unknown/Data", "data_name", "Pad Name", "field", spaced));
            EventSourceForm.apply(written, Map.of("Device/HostName", again));
            assertThat(JsonValues.maps(written.get("common")).getFirst()).isEqualTo(Map.of("path",
                    "EventSource/Device/HostName", "field", normal, "default", "unknown"));
        }
    }

    @Test
    void aQuotedNameMayHoldTheSeparatorAQuoteOrSpacesAndRoundTrips() {
        // Decided by the user 2026-12-13: field:"a|b"|x names field a|b, fallback x; meta:"..." likewise.
        assertThat(EventSourceForm.Answer.parse("field:\"a|b\"|x")).isEqualTo(new EventSourceForm.Answer("a|b",
                null, "x"));
        assertThat(EventSourceForm.Answer.parse("field:\"a|b\"|meta:\"Host|Name\"|x")).isEqualTo(
                new EventSourceForm.Answer("a|b", "Host|Name", "x"));
        assertThat(EventSourceForm.Answer.parse("field:\"say \\\"hi\\\"\"|x").field()).isEqualTo("say \"hi\"");
        assertThat(EventSourceForm.Answer.parse("field:\"back\\\\slash\"").field()).isEqualTo("back\\slash");
        // Spaces inside the quotes are the name's, normalised as a field's name is.
        assertThat(EventSourceForm.Answer.parse("field:\" Host  Name \"|x").field()).isEqualTo("Host Name");
        // Unquoted answers parse as before.
        assertThat(EventSourceForm.Answer.parse("field:a|b|x")).isEqualTo(new EventSourceForm.Answer("a", null,
                "b|x"));
        assertThat(EventSourceForm.Answer.parse("field: Host Name |meta:Hostname|unknown")).isEqualTo(
                new EventSourceForm.Answer("Host Name", "Hostname", "unknown"));
        // Written back quoted where the name needs it, and read back the same.
        for (final EventSourceForm.Answer answer : List.of(new EventSourceForm.Answer("a|b", null, "x"),
                new EventSourceForm.Answer("say \"hi\"", "Host|Name", "x"),
                new EventSourceForm.Answer("back\\slash", null, null),
                new EventSourceForm.Answer("Host Name", null, "x", List.of("c|d")),
                new EventSourceForm.Answer(null, " Pad ", "x"))) {
            assertThat(EventSourceForm.Answer.parse(answer.text())).as(answer.text()).isEqualTo(answer);
        }
        assertThat(new EventSourceForm.Answer("a|b", null, "x").text()).isEqualTo("field:\"a|b\"|x");
        assertThat(new EventSourceForm.Answer("Host Name", null, "x").text()).isEqualTo("field:Host Name|x");
        assertThatThrownBy(() -> EventSourceForm.Answer.parse("field:\"a|b|x")).isInstanceOf(ToolRefusal.class)
                .hasMessageContaining("no closing quote");
    }

    @Test
    void theFormAsksOnlyTheRequiredElementsAndTheOthersAreOptionalValues() {
        // Decided by the user 2026-12-14: System/Name, Environment, Generator and Device (4.1's required) are rows;
        // a header matched to Organisation, a record field at Version, a Device location are optional values.
        final Map<String, Object> mapping = mapping(Map.of("path", "EventSource/System/Version", "field", "ver"),
                Map.of("path", "EventSource/Device/Location/Site", "field", "site"));
        final Map<String, String> matched = Map.of("Environment", "System/Organisation", "Hostname",
                "Device/IPAddress");

        final EventSourceForm.Plan plan = EventSourceForm.plan(mapping, CANDIDATES, HEADERS, matched, Map.of(),
                Map.of(), Set.of(), List.of(), EventSourceForm.required(SCHEMA), EventSourceForm.SampleFill.NONE);

        // Device's values: a question for the header matched to its address, which most parts carry (decided by
        // the user 2026-12-14), titled by the element, and no question of Device's own.
        assertThat(plan.rows()).extracting(EventSourceForm.Row::element).containsExactly("System/Name",
                "System/Environment", "Generator", "Device/IPAddress");
        final EventSourceForm.Row address = row(plan, "Device/IPAddress");
        assertThat(address.set()).isEqualTo("Device");
        assertThat(address.options()).extracting(EventSourceForm.Option::label).containsExactly(
                "Header 'Hostname', else 'web01' (proposed)", "Header 'Hostname': web01, in 13 of 15 "
                                                              + "parts", Consent.LEAVE_OUT);
        assertThat(EventSourceForm.title(address)).isEqualTo("Device/IPAddress");
        assertThat(EventSourceForm.description(address)).contains("One of the Device values is needed")
                .doesNotContain("13 of 15");
        assertThat(EventSourceForm.sourcesTable(List.of(address))).hasValueSatisfying(table -> assertThat(table)
                .contains("| Device/IPAddress | Header 'Hostname' | web01 (13 parts); missing from 2 of 15 parts |"));
        assertThat(EventSourceForm.title(row(plan, "System/Environment"))).isEqualTo("Environment");
        // Nothing in the data for these: only suggestions could fill them.
        assertThat(row(plan, "System/Name").hasOwnOption()).isFalse();
        assertThat(EventSourceForm.description(row(plan, "System/Name"))).isEqualTo("The name of the system these "
                                                                                     + "events come from. Nothing in "
                                                                                     + "the data says, so type it.");
        assertThat(plan.optional()).extracting(EventSourceForm.Extra::element).containsExactly(
                "System/Organisation", "System/Version", "Device/Location/Site");
        assertThat(plan.optional().getFirst().proposed()).isEqualTo(new EventSourceForm.Answer(null, "Environment",
                null));
        assertThat(plan.optional().get(1).fromRecords()).isTrue();
        assertThat(plan.fromRecords()).isEmpty();
        // The table the chat shows, plain cells.
        assertThat(EventSourceForm.table(plan.optional(), HEADERS, field -> Optional.of(Arrays.asList("1.2", null,
                "1.2")))).contains("| EventSource element | From | Sample values | Filled in |",
                "| System/Organisation | header 'Environment' | Production, Test | 15 of 15 parts |",
                "| System/Version | record field 'ver' | 1.2 | 2 of 3 records |");
    }

    @Test
    void theAgentsSuggestionsAreCheckedAgainstTheSampleAndFollowTheRowsOwnOptions() {
        final List<EventSourceForm.Required> required = EventSourceForm.required(SCHEMA);
        final EventSourceForm.SampleFill fill = fill(Map.of("tenant", Arrays.asList("a", null),
                "empty", Arrays.asList(null, null)));
        final Map<String, Object> given = new LinkedHashMap<>();
        given.put("System/Environment", List.of(Map.of("source", "Production", "why", "a live tenant"),
                Map.of("source", "Test")));
        given.put("Device/Name", Map.of("source", "Microsoft 365", "why", "a cloud service with no host"));
        given.put("System/Name", "field:tenant");

        final EventSourceForm.Proposals proposals = EventSourceForm.proposals(given, required, CANDIDATES, HEADERS,
                fill, null, true);

        assertThat(proposals.of("System/Environment")).extracting(EventSourceForm.Proposal::label)
                .containsExactly("'Production' (suggested)", "'Test' (suggested)");
        // Device's suggestion names the value it fills.
        assertThat(proposals.of("Device")).singleElement().satisfies(proposal -> {
            assertThat(proposal.element()).isEqualTo("Device/Name");
            assertThat(proposal.why()).isEqualTo("a cloud service with no host");
        });
        // A field some records leave empty: said with the reason.
        assertThat(proposals.of("System/Name")).singleElement().satisfies(proposal -> {
            assertThat(proposal.label()).isEqualTo("Record field 'tenant'");
            assertThat(proposal.suggested()).isFalse();
            assertThat(proposal.why()).isEqualTo("'tenant' is filled in 1 of 2 sampled records");
        });
        final EventSourceForm.Row device = EventSourceForm.rowFor(required.stream()
                .filter(one -> !one.isLeaf()).findFirst().orElseThrow(), CANDIDATES, null)
                .withProposals(proposals.of("Device"));
        // Device's own question: the suggestion, then one other value, typed, with which of Device's values it is
        // chosen beside it (decided by the user 2026-12-14).
        assertThat(device.set()).isEqualTo("Device");
        assertThat(device.options()).extracting(EventSourceForm.Option::label)
                .containsExactly("Device/Name: 'Microsoft 365' (suggested)");
        assertThat(device.other()).isEqualTo(EventSourceForm.OTHER);
        assertThat(device.typedElements()).containsExactly("Device/HostName", "Device/IPAddress",
                "Device/MACAddress", "Device/Name", "Device/Id");
        assertThat(EventSourceForm.targets(device).labels()).containsExactly(Map.entry("Device/HostName",
                        "HostName"), Map.entry("Device/IPAddress", "IPAddress"), Map.entry("Device/MACAddress",
                        "MACAddress"), Map.entry("Device/Name", "Name"), Map.entry("Device/Id", "Id"));
        assertThat(device.at(EventSourceForm.OTHER, "Device/Name")).isEqualTo("Device/Name");
        // None chosen, or one not Device's: its first.
        assertThat(device.at(device.other())).isEqualTo("Device/HostName");
        assertThat(device.at(EventSourceForm.OTHER, "System/Name")).isEqualTo("Device/HostName");
        // An option of its own is written where it says, whatever is chosen beside the typed box.
        assertThat(device.at("Device/Name: 'Microsoft 365' (suggested)", "Device/IPAddress"))
                .isEqualTo("Device/Name");
        assertThat(device.revealing()).isEmpty();
        assertThat(EventSourceForm.answered(device, EventSourceForm.OTHER, "Office 365"))
                .isEqualTo(new EventSourceForm.Answer(null, null, "Office 365"));
        assertThat(device.options().getFirst().source()).isEqualTo("suggested");
        assertThat(device.at("Device/Name: 'Microsoft 365' (suggested)")).isEqualTo("Device/Name");
        assertThat(device.hasOwnOption()).isFalse();
        // After the row's own options.
        final EventSourceForm.Row environment = EventSourceForm.rowFor("System/Environment", "Prod")
                .withProposals(proposals.of("System/Environment"));
        assertThat(environment.options()).extracting(EventSourceForm.Option::label).containsExactly(
                "'Prod' (proposed)", "'Production' (suggested)", "'Test' (suggested)");

        // Refused: an element not required, a field no record fills, a header no part carries, a placeholder.
        for (final Map.Entry<Map<String, Object>, String> bad : Map.of(
                Map.<String, Object>of("System/Organisation", "Acme"), "suggest values only for the required",
                Map.<String, Object>of("Generator", "field:empty"), "filled in none of the 2 sampled records",
                Map.<String, Object>of("Generator", "meta:Agent"), "header 'Agent' is carried by no sample part",
                Map.<String, Object>of("Generator", "TODO generator"), "is a placeholder").entrySet()) {
            assertThatThrownBy(() -> EventSourceForm.proposals(bad.getKey(), required, CANDIDATES, HEADERS, fill,
                    null, true)).isInstanceOf(ToolRefusal.class).hasMessageContaining(bad.getValue());
            // As kept, one that can't be read is left out, nothing refused.
            assertThat(EventSourceForm.proposals(bad.getKey(), required, CANDIDATES, HEADERS, fill, null, false)
                    .byRow().getOrDefault("Generator", List.of())).hasSizeLessThanOrEqualTo(1);
        }
    }

    @Test
    void aSuggestionOrChoiceGivenAsJsonIsRefusedAndAPlainValueIsNot() {
        // Decided by the user 2026-12-16 (Haiku eval 156): a JSON object or array, or a string holding one, is never
        // one EventSource value.
        final List<EventSourceForm.Required> required = EventSourceForm.required(SCHEMA);
        final EventSourceForm.SampleFill fill = fill(Map.of());
        for (final Object source : List.of("{\"a\": \"Acme agent\"}", " [\"Acme agent\", \"Acme relay\"] ",
                Map.of("a", "Acme agent"), List.of("Acme agent", "Acme relay"))) {
            assertThatThrownBy(() -> EventSourceForm.proposals(Map.of("Generator", List.of(Map.of("source", source))),
                    required, CANDIDATES, HEADERS, fill, null, true)).as("%s", source)
                    .isInstanceOf(ToolRefusal.class)
                    .hasMessageContaining(EventSourceForm.PROPOSALS_ARG + " for Generator: Generator is one value, "
                                          + "field:<name> or meta:<Header> a suggestion, not JSON");
            assertThatThrownBy(() -> EventSourceForm.choices(Map.of("Generator", source), CANDIDATES))
                    .as("%s", source)
                    .isInstanceOf(ToolRefusal.class)
                    .hasMessageContaining(EventSourceForm.CHOICES_ARG + " for Generator: Generator is one value");
        }
        // An element's suggestions given as a JSON object of their own, not {"source": ..., "why": ...}.
        assertThatThrownBy(() -> EventSourceForm.proposals(Map.of("Generator", Map.of("Acme", "Acme agent")),
                required, CANDIDATES, HEADERS, fill, null, true)).isInstanceOf(ToolRefusal.class)
                .hasMessageContaining("not JSON");
        // As kept, left out, nothing refused.
        assertThat(EventSourceForm.proposals(Map.of("Generator", "{\"a\": \"Acme agent\"}"), required, CANDIDATES,
                HEADERS, fill, null, false).byRow()).isEmpty();

        // A plain value starting with a bracket that isn't JSON, a field or header: taken.
        final EventSourceForm.Proposals plain = EventSourceForm.proposals(Map.of("Generator", List.of(
                Map.of("source", "[Acme] agent"), Map.of("source", "{Acme agent"))), required, CANDIDATES,
                HEADERS, fill, null, true);
        assertThat(plain.of("Generator")).extracting(EventSourceForm.Proposal::label)
                .containsExactly("'[Acme] agent' (suggested)", "'{Acme agent' (suggested)");
        assertThat(EventSourceForm.choices(Map.of("Generator", "[Acme] agent"), CANDIDATES))
                .containsEntry("Generator", new EventSourceForm.Answer(null, null, "[Acme] agent"));
    }

    @Test
    void aSetsOwnQuestionBesideItsValuesQuestionsTakesOneOtherValueForTheValueChosen() {
        // A set some of whose values the data fill well (a question each) and the agent suggested another for: its
        // own question follows them, with leaving it out and one other value (decided by the user 2026-12-14).
        final List<EventSourceForm.Required> required = EventSourceForm.required(SCHEMA);
        final List<EventSourceForm.Row> rows = new ArrayList<>(plan(mapping(Map.of("path",
                "EventSource/Device/HostName", "field", "host")), Map.of("System/Name", "Shop",
                "System/Environment", "Prod", "Generator", "app"), fill(Map.of("host", Arrays.asList("a", "b",
                null)))).rows());
        final EventSourceForm.Proposals proposals = EventSourceForm.proposals(Map.of("Device/Name", "Shop cloud"),
                required, CANDIDATES, HEADERS, fill(Map.of()), null, true);

        EventSourceStep.withSetQuestions(rows, proposals, required, CANDIDATES);

        assertThat(rows).extracting(EventSourceForm.Row::element).containsExactly("Device/HostName", "Device");
        final EventSourceForm.Row device = rows.getLast();
        assertThat(device.options()).extracting(EventSourceForm.Option::label).containsExactly(
                "Device/Name: 'Shop cloud' (suggested)", Consent.LEAVE_OUT);
        assertThat(device.other()).isEqualTo(EventSourceForm.OTHER);
        assertThat(device.typedElements()).startsWith("Device/HostName").contains("Device/Name");
        assertThat(device.at(EventSourceForm.OTHER, "Device/IPAddress")).isEqualTo("Device/IPAddress");
        // A question of one element has no choice of where its typed value goes.
        assertThat(EventSourceForm.targets(rows.getFirst())).isNull();
    }

    @Test
    void anOptionalValueGivenNullInTheChoicesIsLeftOutAndItsEntriesTakenOut() {
        final Map<String, Object> given = new LinkedHashMap<>();
        given.put("System/Version", null);
        given.put("System/Organisation", " ");
        given.put("System/Name", "Shop");

        assertThat(EventSourceForm.leftOut(given)).containsExactly("System/Version", "System/Organisation");
        assertThat(EventSourceForm.choices(given, CANDIDATES)).containsOnlyKeys("System/Name");
        final Map<String, Object> mapping = mapping(Map.of("path", "EventSource/System/Version", "field", "ver"),
                Map.of("path", "EventSource/System/Name", "value", "Shop"));
        EventSourceForm.remove(mapping, List.of("System/Version"));
        assertThat(JsonValues.maps(mapping.get("common"))).containsExactly(Map.of("path", "EventSource/System/Name",
                "value", "Shop"));
    }

    // The plan of the mapping's EventSource values with the schema's required elements and the sample's fill, a
    // System/Name given taken as the user's answer kept (one given to the draft is only suggested).
    private static EventSourceForm.Plan plan(final Map<String, Object> mapping,
                                             final Map<String, String> given,
                                             final EventSourceForm.SampleFill fill) {
        final Map<String, String> values = new LinkedHashMap<>(given);
        final Map<String, EventSourceForm.Answer> kept = new LinkedHashMap<>();
        final String name = values.remove("System/Name");
        if (name != null) {
            kept.put("System/Name", EventSourceForm.Answer.parse(name));
        }
        return EventSourceForm.plan(mapping, CANDIDATES, EventSourceHeaders.of(List.of()), Map.of(), values,
                kept, Set.of(), List.of(), EventSourceForm.required(SCHEMA), fill);
    }

    // The sample's records holding each field's values (null for none).
    private static EventSourceForm.SampleFill fill(final Map<String, List<String>> values) {
        return field -> Optional.ofNullable(values.get(field));
    }

    private static EventSourceForm.Row row(final EventSourceForm.Plan plan, final String element) {
        return plan.rows().stream().filter(row -> row.element().equals(element)).findFirst().orElseThrow();
    }

    @SafeVarargs
    private static Map<String, Object> mapping(final Map<String, Object>... common) {
        final Map<String, Object> mapping = new LinkedHashMap<>();
        mapping.put("input", "json");
        mapping.put("common", new ArrayList<>(List.of(common)));
        return mapping;
    }

    @Test
    void aNameForEachSourceTypeComesAfterTheGroupsNamesUnlessTheAgentSuggestedEachOnes() {
        // Decided by the user 2026-12-16: offered after the names and before another value; first, the default, only
        // where the agent suggested a name for each source type.
        final EventSourceForm.Row named = EventSourceForm.groupNameRow("Acme", List.of("db", "web"));

        assertThat(labels(EventSourceForm.withEachSourceType(named, unsuggested()))).containsExactly(
                "'Acme' (the feed's System Name)", EventSourceForm.EACH_SOURCE_TYPE);
        assertThat(labels(EventSourceForm.withEachSourceType(named, suggested()))).containsExactly(
                EventSourceForm.EACH_SOURCE_TYPE, "'Acme' (the feed's System Name)");
        // Offered once, however often it is put in.
        assertThat(labels(EventSourceForm.withEachSourceType(EventSourceForm.withEachSourceType(named,
                unsuggested()), suggested()))).containsExactly(EventSourceForm.EACH_SOURCE_TYPE,
                "'Acme' (the feed's System Name)");
    }

    @Test
    void aGroupRowWithNoNameOffersAnotherValueFirstSoANameForEachIsNoDefaultUnsuggested() {
        final EventSourceForm.Row unnamed = EventSourceForm.groupNameRow(null, List.of("db", "web"));

        final EventSourceForm.Row asked = EventSourceForm.withEachSourceType(unnamed, unsuggested());

        assertThat(labels(asked)).containsExactly(EventSourceForm.OTHER, EventSourceForm.EACH_SOURCE_TYPE);
        // A name typed for another value is the group's name.
        assertThat(EventSourceForm.answered(asked, EventSourceForm.OTHER, "Acme"))
                .isEqualTo(new EventSourceForm.Answer(null, null, "Acme"));
        assertThat(labels(EventSourceForm.withEachSourceType(unnamed, suggested())))
                .containsExactly(EventSourceForm.EACH_SOURCE_TYPE);
    }

    @Test
    void aNameForEachSourceTypesNoteListsTheNamesSuggestedInTheGroupsOrder() {
        // Seen in chat 225, decided by the user 2026-12-16: the option says which name each source type would get, as
        // the agent's own forms once did ("ExchangeOnline -> 'Exchange Online', ..."); one with no suggestion is typed
        // in the next form; with none suggested, the note names the source types the next form asks.
        final EventSourceForm.Row named = EventSourceForm.groupNameRow("Acme", List.of("db", "web"));

        assertThat(eachNote(EventSourceForm.withEachSourceType(named, suggested())))
                .isEqualTo("db → 'Acme DB', web → 'Acme Web'");
        assertThat(eachNote(EventSourceForm.withEachSourceType(named, EventSourceForm.typeRows(List.of("db", "web"),
                Map.of("web", "Acme Web"))))).isEqualTo("db → (typed in the next form), web → 'Acme Web'");
        assertThat(eachNote(EventSourceForm.withEachSourceType(named, unsuggested())))
                .isEqualTo("Name each of db and web in the next form.");
        assertThat(eachNote(EventSourceForm.withEachSourceType(named, EventSourceForm.typeRows(List.of("app", "db",
                "web"), Map.of())))).isEqualTo("Name each of app, db and web in the next form.");
    }

    @Test
    void eachSourceTypesNameIsItsSuggestionThenAnotherValueNeverTheSameAsSystemName() {
        final List<EventSourceForm.Row> rows = EventSourceForm.typeRows(List.of("db", "web"), Map.of("db",
                "Acme DB"));

        assertThat(rows).extracting(EventSourceForm::title).containsExactly("db", "web");
        assertThat(labels(rows.getFirst())).containsExactly("'Acme DB' (suggested)");
        assertThat(labels(rows.getLast())).isEmpty();
        assertThat(rows).allSatisfy(row -> assertThat(row.other()).isEqualTo(EventSourceForm.OTHER));
        assertThat(rows.getLast().typedTitle()).isEqualTo("Type another name for web");
        assertThat(EventSourceForm.eachSuggested(rows)).isFalse();
        assertThat(EventSourceForm.eachSuggested(EventSourceForm.typeRows(List.of("db", "web"), Map.of("db",
                "Acme DB", "web", "Acme Web")))).isTrue();
        assertThat(EventSourceForm.eachSuggested(List.of())).isFalse();
    }

    @Test
    void anOptionCarryingItsFallbackShowsNoTypedBoxTheSourceAloneStillDoes() {
        // Seen in chat 229, decided by the user 2026-12-16: "Header 'Environment', else 'Production' (proposed)"
        // showed the typed box as if asking for a fallback it already had. The header alone still takes one typed.
        final EventSourceHeaders.Headers headers = EventSourceHeaders.of(List.of(
                Map.of("Environment", "Prod", "Generator", "logstash"),
                Map.of("Environment", "Test", "Generator", "logstash")));
        final EventSourceForm.Plan plan = EventSourceForm.plan(mapping(), CANDIDATES, headers,
                Map.of("Generator", "Generator"), Map.of("System/Name", "Shop", "System/Environment", "Prod"),
                Map.of(), Set.of(), List.of(), EventSourceForm.required(SCHEMA), EventSourceForm.SampleFill.NONE);
        final EventSourceForm.Row generator = row(plan, "Generator");
        final String withFallback = "Header 'Generator', else 'logstash' (proposed)";
        final String alone = "Header 'Generator': logstash";

        assertThat(labels(generator)).containsExactly(withFallback, alone);
        assertThat(generator.revealing()).containsExactly(alone);
        // Chosen with nothing typed: the header with its own fallback.
        assertThat(EventSourceForm.answered(generator, withFallback, ""))
                .isEqualTo(new EventSourceForm.Answer(null, "Generator", "logstash"));
        // The header alone: the fallback typed, or none.
        assertThat(EventSourceForm.answered(generator, alone, "app"))
                .isEqualTo(new EventSourceForm.Answer(null, "Generator", "app"));
        assertThat(EventSourceForm.answered(generator, alone, ""))
                .isEqualTo(new EventSourceForm.Answer(null, "Generator", null));

        // A record field likewise.
        final EventSourceForm.Row host = plan(mapping(Map.of("path", "EventSource/Device/HostName", "field",
                        "host")), Map.of("System/Name", "Shop", "System/Environment", "Prod", "Generator", "app"),
                fill(Map.of("host", Arrays.asList("gw", "gw", null)))).rows().getFirst();
        assertThat(host.revealing()).containsExactly("Record field 'host'");
        assertThat(EventSourceForm.answered(host, "Record field 'host', else 'gw' (proposed)", ""))
                .isEqualTo(new EventSourceForm.Answer("host", null, "gw"));
    }

    @Test
    void aRequiredValuesHeaderMissingFromSomePartsNeedsItsFallbackTypedOneEveryPartCarriesDoesNot() {
        // Seen in chat 231: "Header 'Environment': Production (13 parts), PreProduction (1 part); 1 of 15 parts lack
        // it" accepted with its fallback blank, so that part's events lacked System/Environment. Decided by the user
        // 2026-12-16: the fallback is then required; where every part carries the header it stays optional.
        final EventSourceHeaders.Headers headers = EventSourceHeaders.of(List.of(
                Map.of("Environment", "Prod", "Generator", "logstash"),
                Map.of("Generator", "logstash")));
        final EventSourceForm.Plan plan = EventSourceForm.plan(mapping(), CANDIDATES, headers,
                Map.of("Environment", "System/Environment", "Generator", "Generator"), Map.of("System/Name", "Shop"),
                Map.of(), Set.of(), List.of(), EventSourceForm.required(SCHEMA), EventSourceForm.SampleFill.NONE);

        final EventSourceForm.Row environment = row(plan, "System/Environment");
        final String lacking = "Header 'Environment': Prod, in 1 of 2 parts";
        assertThat(labels(environment)).contains(lacking);
        assertThat(environment.fallbacksNeeded()).containsExactly(Map.entry(lacking,
                "leaves 1 part without a value"));
        assertThat(row(plan, "Generator").revealing()).isNotEmpty();
        assertThat(row(plan, "Generator").fallbacksNeeded()).isEmpty();
    }

    @Test
    void anAgentSuggestedHeaderMissingFromSomePartsIsLabelledShownFirstAndItsTypedBoxIsItsFallback() {
        // Chat 240 (2026-12-18): Generator's suggestion meta:Version, the header matched to System/Version and missing
        // from 1 of 15 parts, was offered as "Header 'Version'" with no part count, no row in the table shown first,
        // and its required fallback box titled "Type another generator", read as another value's.
        final List<Map<String, String>> parts = new ArrayList<>();
        for (int i = 0; i < 15; i++) {
            parts.add(i == 7
                    ? Map.of("Environment", "Production")
                    : Map.of("Environment", "Production", "Version", "Office 365 Management Activity API v1.0"));
        }
        final EventSourceHeaders.Headers headers = EventSourceHeaders.of(parts);
        final List<EventSourceForm.Required> required = EventSourceForm.required(SCHEMA);
        final EventSourceForm.Plan plan = EventSourceForm.plan(mapping(), CANDIDATES, headers,
                Map.of("Environment", "System/Environment", "Version", "System/Version"),
                Map.of("System/Name", "Shop"), Map.of(), Set.of(), List.of(), required,
                EventSourceForm.SampleFill.NONE);
        final EventSourceForm.Proposals proposals = EventSourceForm.proposals(Map.of("Generator", List.of(
                Map.of("source", "meta:Version", "why", "names the software"))), required, CANDIDATES, headers,
                EventSourceForm.SampleFill.NONE, null, true);

        final EventSourceForm.Row generator = row(plan, "Generator").withProposals(proposals.of("Generator"));

        final String label = "Header 'Version': Office 365 Management Activity API v1.0, in 14 of 15 parts";
        assertThat(labels(generator)).contains(label);
        assertThat(generator.fallbacksNeeded()).containsExactly(Map.entry(label, "leaves 1 part without a value"));
        assertThat(generator.typedTitle()).isEqualTo("Type the generator for parts without the header, or another "
                                                     + "generator");
        assertThat(EventSourceForm.sourcesTable(List.of(generator))).hasValueSatisfying(table -> assertThat(table)
                .contains("| Generator | Header 'Version' | Office 365 Management Activity API v1.0 (14 parts); "
                          + "missing from 1 of 15 parts |"));
        // The same source chosen by the agent before the form: the same option.
        final EventSourceForm.Row chosen = row(plan, "Generator").withFirst(EventSourceForm.chosen("Generator",
                new EventSourceForm.Answer(null, "Version", null), headers, EventSourceForm.SampleFill.NONE));
        assertThat(chosen.options().getFirst().label()).isEqualTo(label);
        assertThat(chosen.fallbacksNeeded()).containsOnlyKeys(label);
        assertThat(chosen.typedTitle()).isEqualTo(generator.typedTitle());
    }

    @Test
    void aTypedBoxsPlaceholderIsAnExampleFromItsOptionsThenWhatItIsFor() {
        // Decided by the user 2026-12-18 (chat 240): the example first, what the box is for in brackets after it.
        final List<Map<String, String>> parts = new ArrayList<>();
        for (int i = 0; i < 15; i++) {
            parts.add(i == 7
                    ? Map.of("Environment", "Production")
                    : Map.of("Environment", "Production", "Version", "Office 365 Management Activity API v1.0"));
        }
        final EventSourceHeaders.Headers headers = EventSourceHeaders.of(parts);
        final List<EventSourceForm.Required> required = EventSourceForm.required(SCHEMA);
        final EventSourceForm.Plan plan = EventSourceForm.plan(mapping(), CANDIDATES, headers,
                Map.of("Environment", "System/Environment", "Version", "System/Version"),
                Map.of("System/Name", "Shop"), Map.of(), Set.of(), List.of(), required,
                EventSourceForm.SampleFill.NONE);
        final EventSourceForm.Proposals proposals = EventSourceForm.proposals(Map.of("Generator", List.of(
                Map.of("source", "meta:Version", "why", "names the software"))), required, CANDIDATES, headers,
                EventSourceForm.SampleFill.NONE, null, true);

        // A fallback: what it is written where.
        assertThat(EventSourceForm.placeholder(row(plan, "Generator").withProposals(proposals.of("Generator"))))
                .isEqualTo("Office 365 Management Activity API v1.0 (written where the Version header is missing)");
        // A header's fallback, asked though no sampled part lacks it: the header's value its example.
        assertThat(EventSourceForm.placeholder(row(plan, "System/Environment")))
                .isEqualTo("Production (written where the Environment header is missing)");
        // Another value: a value given its example.
        assertThat(EventSourceForm.placeholder(new EventSourceForm.Row("Generator", List.of(new EventSourceForm.Option(
                "'Exchange Online' (as given)", new EventSourceForm.Answer(null, null, "Exchange Online"))),
                "Type another generator"))).isEqualTo("Exchange Online (another generator)");
        // A record field empty in some records.
        final EventSourceForm.Row host = plan(mapping(Map.of("path", "EventSource/Device/HostName", "field", "host")),
                Map.of("System/Name", "Shop", "System/Environment", "Prod", "Generator", "app"),
                fill(Map.of("host", Arrays.asList("web01", "web02", null)))).rows().getFirst();
        assertThat(EventSourceForm.placeholder(host)).isEqualTo("web01 (written where record field 'host' is empty)");
    }

    @Test
    void aRequiredValuesRecordFieldEmptyInSomeRecordsNeedsItsFallbackTypedOneCarryingItsOwnDoesNot() {
        final Map<String, Object> mapping = mapping(Map.of("path", "EventSource/Device/HostName", "field", "host"));
        final Map<String, String> given = Map.of("System/Name", "Shop", "System/Environment", "Prod", "Generator",
                "app");

        final EventSourceForm.Row host = plan(mapping, given, fill(Map.of("host", Arrays.asList("a", "b", null))))
                .rows().getFirst();
        assertThat(host.fallbacksNeeded()).containsExactly(Map.entry("Record field 'host'",
                "leaves 1 of 3 sampled records without a value"));

        // Its own fallback proposed: that option needs none typed; the field alone still does.
        final EventSourceForm.Row same = plan(mapping, given, fill(Map.of("host", Arrays.asList("gw", "gw", null))))
                .rows().getFirst();
        assertThat(labels(same)).contains("Record field 'host', else 'gw' (proposed)");
        assertThat(same.fallbacksNeeded()).containsOnlyKeys("Record field 'host'");
    }

    @Test
    void anOptionalValuesHeaderMissingFromSomePartsNeedsNoFallback() {
        // No schema to tell what is required: every row asked, none needing its fallback typed.
        final EventSourceHeaders.Headers headers = EventSourceHeaders.of(List.of(
                Map.of("Environment", "Prod"), Map.of("Other", "x")));
        final EventSourceForm.Plan plan = EventSourceForm.plan(mapping(), CANDIDATES, headers,
                Map.of("Environment", "System/Environment"), Map.of(), Map.of(), Set.of(), List.of(), List.of(),
                EventSourceForm.SampleFill.NONE);

        assertThat(row(plan, "System/Environment").revealing()).isNotEmpty();
        assertThat(row(plan, "System/Environment").fallbacksNeeded()).isEmpty();
    }

    @Test
    void anOptionCarryingItsFallbackWithNoOptionOfItsSourceAloneStillShowsTheTypedBox() {
        // A value the user gave as a header's fallback: no option of the header alone to type another one beside.
        final String withFallback = "Header 'Hostname': web01, in 13 of 15 parts, else 'gw'";
        final EventSourceForm.Row row = new EventSourceForm.Row(EventSourceForm.HOST_NAME, List.of(
                new EventSourceForm.Option(withFallback, new EventSourceForm.Answer(null, "Hostname", "gw"))),
                "Type the host name where the header is missing, or another host name");

        assertThat(row.revealing()).containsExactly(withFallback);
        assertThat(EventSourceForm.answered(row, withFallback, ""))
                .isEqualTo(new EventSourceForm.Answer(null, "Hostname", "gw"));
    }

    @Test
    void eachSourceTypesTabOffersItsValueAsTheRecordsWriteItAfterItsSuggestionBeforeAnotherValue() {
        // Seen in chat 229, decided by the user 2026-12-16: tabs with nothing suggested offered only another value.
        final List<EventSourceForm.Row> rows = EventSourceForm.typeRows(List.of("db", "web", "www"), Map.of("db",
                "Acme DB", "www", "www"), Map.of("db", "db", "web", "web", "www", "www"));

        assertThat(labels(rows.get(0))).containsExactly("'Acme DB' (suggested)", "'db' (as the records write it)");
        assertThat(labels(rows.get(1))).containsExactly("'web' (as the records write it)");
        // The suggestion the same as the records' value: offered once, as suggested.
        assertThat(labels(rows.get(2))).containsExactly("'www' (suggested)");
        assertThat(rows).allSatisfy(row -> assertThat(row.other()).isEqualTo(EventSourceForm.OTHER));
        // Not a suggestion: a name for each source type isn't the System form's default for it.
        assertThat(EventSourceForm.eachSuggested(EventSourceForm.typeRows(List.of("db", "web"), Map.of("db",
                "Acme DB"), Map.of("db", "db", "web", "web")))).isFalse();
        // Chosen, the value is the source type's name.
        assertThat(EventSourceForm.answered(rows.get(1), "'web' (as the records write it)", ""))
                .isEqualTo(new EventSourceForm.Answer(null, null, "web"));
        assertThat(rows.get(1).revealing()).isEmpty();
    }

    @Test
    void aNameForEachSourceTypesNoteSaysTheRecordsOwnNamesAreOfferedWhereNoneWasSuggested() {
        final EventSourceForm.Row named = EventSourceForm.groupNameRow("Acme", List.of("db", "web"));
        final Map<String, String> written = Map.of("db", "db", "web", "web");

        assertThat(eachNote(EventSourceForm.withEachSourceType(named, EventSourceForm.typeRows(List.of("db", "web"),
                Map.of(), written)))).isEqualTo("Name each of db and web in the next form, the records' own names "
                                                + "offered.");
        assertThat(eachNote(EventSourceForm.withEachSourceType(named, EventSourceForm.typeRows(List.of("db", "web"),
                Map.of("web", "Acme Web"), written))))
                .isEqualTo("db → (the records' own name offered in the next form), web → 'Acme Web'");
    }

    private static List<EventSourceForm.Row> unsuggested() {
        return EventSourceForm.typeRows(List.of("db", "web"), Map.of());
    }

    private static List<EventSourceForm.Row> suggested() {
        return EventSourceForm.typeRows(List.of("db", "web"), Map.of("db", "Acme DB", "web", "Acme Web"));
    }

    private static String eachNote(final EventSourceForm.Row row) {
        return row.options().stream()
                .filter(option -> EventSourceForm.EACH_SOURCE_TYPE.equals(option.label()))
                .findFirst()
                .orElseThrow()
                .why();
    }

    private static List<String> labels(final EventSourceForm.Row row) {
        return row.options().stream().map(EventSourceForm.Option::label).toList();
    }

    private static List<Map<String, String>> parts() {
        final List<Map<String, String>> parts = new ArrayList<>();
        for (int i = 0; i < 15; i++) {
            final Map<String, String> part = new LinkedHashMap<>();
            part.put("Environment", i < 12
                    ? "Production"
                    : "Test");
            if (i < 13) {
                part.put("Hostname", "web01");
            }
            part.put("Generator", "logstash");
            parts.add(part);
        }
        return parts;
    }
}

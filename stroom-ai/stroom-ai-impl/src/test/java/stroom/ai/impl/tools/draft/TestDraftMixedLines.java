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

import stroom.ai.impl.tools.JsonValues;
import stroom.ai.impl.tools.generation.EventRule;
import stroom.ai.impl.tools.generation.TranslationMapping;
import stroom.ai.impl.tools.generation.XsltGenerator;
import stroom.ai.impl.tools.sample.SplitterSpec;

import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;

import static org.assertj.core.api.Assertions.assertThat;

/// The draft of a stream whose records come in several formats, some with stack traces. Seen in testing: such a
/// stream's splitter split it on lines, and the agent hand-wrote the XSLT over many turns.
class TestDraftMixedLines {

    private static final String MIXED = resource("/stroom/ai/impl/tools/sample/mixed-lines.log");

    @Test
    void aRulePerFormatWhereNoFieldNamesTheKind() {
        final Map<String, Object> draft = DraftMapping.draft(List.of(MIXED), "Mixed", null, null, null, null, null);

        assertThat(draft).containsEntry("format", "mixed lines");
        assertThat(((Map<?, ?>) draft.get("splitter")).get("kind")).isEqualTo(SplitterSpec.ALTERNATIVES);
        final Map<String, Object> mapping = mapping(draft);
        // The records no naming field covers are told apart by the format they were read in.
        final List<Map<String, Object>> rules = JsonValues.maps(mapping.get("events"));
        assertThat(rules).anySatisfy(rule -> assertThat(String.valueOf(rule.get("when")))
                .contains("variant").contains("text"));
        assertThat(rules).anySatisfy(rule -> assertThat(String.valueOf(rule.get("when")))
                .contains("variant").contains("syslog"));
        // The exception a trace starts with, and its message, are fields of their own; the exception is not a kind.
        assertThat(JsonValues.maps(mapping.get("extract"))).anySatisfy(extract -> assertThat(extract)
                .containsEntry("field", SplitterSpec.CONTINUATION)
                .containsEntry("names", List.of(DraftMapping.EXCEPTION_FIELD, DraftMapping.EXCEPTION_MESSAGE_FIELD)));
        assertThat(rules).noneSatisfy(rule -> assertThat(String.valueOf(rule.get("when")))
                .contains(DraftMapping.EXCEPTION_FIELD));
        assertThat(String.valueOf(draft.get("notes"))).contains("stack traces");

        // The draft generates, once its placeholder kinds are decided.
        final XsltGenerator.Generated generated = XsltGenerator.generate(TranslationMapping.fromJson(
                TestDraftMapping.decided(agentsDecisions(mapping))), DraftFixtures.SCHEMA_352, "3.5.2");
        assertThat(generated.problems()).isEmpty();
        assertThat(generated.xslt()).contains("data[normalize-space(@name)='variant']", "data[normalize-space(@nam"
                + "e)='continuation']");
    }

    @Test
    void theTraceIsKeptWholeUnlessTheUserChoosesLess() {
        final Map<String, Object> mapping = mapping(DraftMapping.draft(List.of(MIXED), "Mixed", null, null, null,
                null, null));
        final String whole = String.valueOf(mapping);

        assertThat(DraftMapping.withContinuationLines(mapping, 0)).isZero();
        assertThat(String.valueOf(mapping)).isEqualTo(whole);

        assertThat(DraftMapping.withContinuationLines(mapping, 20)).isPositive();
        assertThat(String.valueOf(mapping)).contains("string-join(tokenize(data[normalize-space(@name)='continuati"
                + "on']/@value, "
                                                     + "'\\n')[position() le 20], codepoints-to-string(10))");
        final XsltGenerator.Generated generated = XsltGenerator.generate(TranslationMapping.fromJson(
                TestDraftMapping.decided(agentsDecisions(mapping))), DraftFixtures.SCHEMA_352, "3.5.2");
        assertThat(generated.problems()).isEmpty();
    }

    @Test
    void eachFormatHasItsOwnTimeAndWhatEveryFormatWritesIsCommon() {
        // Seen: one draft over every format's records took one time field and format, so the others' times were
        // written empty.
        final Map<String, Object> draft = DraftMapping.draft(List.of(MIXED), "Mixed", "Mixed", "Test", null, null,
                null);
        final Map<String, Object> mapping = mapping(draft);
        final List<Map<String, Object>> rules = JsonValues.maps(mapping.get("events"));

        // The system's name and environment are every format's: common.
        assertThat(JsonValues.maps(mapping.get("common"))).extracting(entry -> entry.get("path"))
                .contains("EventSource/System/Name", "EventSource/System/Environment")
                .doesNotContain("EventTime/TimeCreated");
        // Each format's time, in its rules, with its own format.
        final List<Object> formats = rules.stream()
                .flatMap(rule -> JsonValues.maps(rule.get("fields")).stream())
                .filter(entry -> "EventTime/TimeCreated".equals(entry.get("path")))
                .map(entry -> entry.get("time_format"))
                .distinct()
                .toList();
        assertThat(formats).hasSizeGreaterThanOrEqualTo(4);
        // Every rule is for one format's records.
        assertThat(rules).allSatisfy(rule -> assertThat(String.valueOf(rule.get("when"))).contains("variant"));
        // A format with no time of its own is said, for the agent to map.
        assertThat(String.valueOf(draft.get("notes"))).contains("[key_value] No timestamp field was recognised");
    }

    // What an agent decides beyond the draft for the formats that have none of their own: a time and a host.
    @SuppressWarnings("unchecked")
    @Test
    void anEventTypeIsTheRuleOfTheFormatWhoseRecordsItRecognisesNotOfEveryFormat() {
        // Seen in chat 163: confirmed kinds applied to every format with an 'event' field gave a rule for each kind
        // in each format (linux_icastart, netscaler_history), failing the schema checks.
        final StringBuilder text = new StringBuilder();
        for (int i = 0; i < 6; i++) {
            text.append("2026-11-06T09:00:0%d gw01 GW %s alice%d\n".formatted(i, i % 2 == 0
                    ? "LOGIN"
                    : "LOGOUT", i));
            text.append("2026-11-06T09:01:0%d web01 LINUX %s bob%d\n".formatted(i, i % 2 == 0
                    ? "SUDO"
                    : "CRON", i));
        }
        final SplitterSpec splitter = SplitterSpec.fromMap(Map.of("kind", "alternatives", "parts", List.of(
                Map.of("kind", "regex", "variant", "gw", "pattern", "^(\\S+) (\\S+) GW (\\S+) (\\S+)$",
                        "names", List.of("time", "host", "event", "user")),
                Map.of("kind", "regex", "variant", "linux", "pattern", "^(\\S+) (\\S+) LINUX (\\S+) (\\S+)$",
                        "names", List.of("time", "host", "event", "user")))));
        final Map<String, Object> notes = TestCatalogueTranslation.notes(List.of(
                TestCatalogueTranslation.type("Authenticate-Logon", "Gateway logon", "Authenticate", "Logon", null,
                        TestCatalogueTranslation.way(TestCatalogueTranslation.eq("event", "LOGIN"))),
                TestCatalogueTranslation.type("Process-Sudo", "Sudo command", "Process", "Execute", null,
                        TestCatalogueTranslation.way(TestCatalogueTranslation.eq("event", "SUDO"))),
                // A way testing the format itself: its format's, the format's condition once.
                TestCatalogueTranslation.type("Process-Cron", "Cron job", "Process", "Execute", null,
                        TestCatalogueTranslation.way(TestCatalogueTranslation.eq("variant", "linux"),
                                TestCatalogueTranslation.eq("event", "CRON")))), true);

        final Map<String, Object> draft = DraftMapping.draft(List.of(text.toString()), "Mixed", "Mixed", "Test",
                notes, null, splitter);

        final List<String> rules = JsonValues.maps(mapping(draft).get("events")).stream()
                .map(rule -> JsonValues.maps(rule.get("when")).stream()
                        .map(condition -> condition.get("field") + "=" + condition.get("equals"))
                        .toList()
                        .toString())
                .toList();
        assertThat(rules).as("%s", rules).contains("[variant=gw, event=LOGIN]", "[variant=linux, event=SUDO]",
                        "[variant=linux, event=CRON]")
                .doesNotContain("[variant=linux, event=LOGIN]", "[variant=gw, event=SUDO]", "[variant=gw, event=CRON]");
        // Each format's uncatalogued records its own: a catch_all whose only condition is its format's.
        final Map<String, Map<String, Object>> byName = new LinkedHashMap<>();
        JsonValues.maps(mapping(draft).get("events")).forEach(rule -> byName.put((String) rule.get("name"), rule));
        assertThat(byName.values().stream().filter(rule -> Boolean.TRUE.equals(rule.get("catch_all")))
                .map(rule -> (String) rule.get("name")).toList()).containsExactlyInAnyOrder("gw_uncatalogued",
                "linux_uncatalogued");
        assertThat(byName.get("gw_uncatalogued").get("when")).isEqualTo(List.of(Map.of("field", "variant",
                "equals", "gw")));
        assertThat(byName.get("linux_uncatalogued").get("when")).isEqualTo(List.of(Map.of("field", "variant",
                "equals", "linux")));
        // The mapping validates and generates, each format's catch-all logging what it catches.
        final TranslationMapping parsed = TranslationMapping.parse(mapping(draft));
        assertThat(parsed.events().stream().filter(EventRule::catchAll).map(EventRule::name).toList())
                .containsExactlyInAnyOrder("gw_uncatalogued", "linux_uncatalogued");
    }

    @Test
    void aSavedConvertersFormatsAreDraftedEachOnItsOwnAsTheSpecsAre() {
        // Seen in chat 165: classify_kinds read the build's saved converter, its formats' field the agent's own
        // ('srcfmt'), and the draft took every record as one format: three kinds listed, the rest one catch-all.
        final StringBuilder text = new StringBuilder();
        for (int i = 0; i < 6; i++) {
            text.append("2026-11-06T09:00:0%d gw01 GW %s alice%d\n".formatted(i, i % 2 == 0
                    ? "LOGIN"
                    : "LOGOUT", i));
            text.append("2026-11-06T09:01:0%d web01 LINUX %s bob%d\n".formatted(i, i % 2 == 0
                    ? "SUDO"
                    : "CRON", i));
        }
        final SplitterSpec spec = SplitterSpec.fromMap(Map.of("kind", "alternatives", "variant_field", "srcfmt",
                "parts", List.of(
                        Map.of("kind", "regex", "variant", "gw", "pattern", "^(\\S+) (\\S+) GW (\\S+) (\\S+)$",
                                "names", List.of("time", "host", "event", "user")),
                        Map.of("kind", "regex", "variant", "linux", "pattern",
                                "^(\\S+) (\\S+) LINUX (\\S+) (\\S+)$",
                                "names", List.of("time", "host", "event", "user")))));
        final SplitterSpec saved = SplitterSpec.ofConverter(SplitterXml.converter(spec));
        assertThat(saved.converterVariants()).hasValue(new SplitterSpec.ConverterVariants("srcfmt",
                List.of("gw", "linux")));
        assertThat(spec.converterVariants()).as("only a saved converter's").isEmpty();

        final List<String> fromSpec = whens(DraftMapping.draft(List.of(text.toString()), "Mixed", "Mixed", "Test",
                null, null, spec));
        final List<String> fromSaved = whens(DraftMapping.draft(List.of(text.toString()), "Mixed", "Mixed", "Test",
                null, null, saved));

        assertThat(fromSaved).as("%s", fromSaved).isEqualTo(fromSpec)
                .contains("[srcfmt=gw, event=LOGIN]", "[srcfmt=linux, event=SUDO]");
    }

    @Test
    void aPatternWayIsTheRuleOfTheFormatWhoseMessagesItMatches() {
        // Asked for by the user after chat 166: an event said in free text told apart by a pattern, in its own
        // format's rules only, before that format's rule for the rest.
        final StringBuilder text = new StringBuilder();
        for (int i = 0; i < 4; i++) {
            text.append("2026-11-06T09:00:0%d gw01 GW %s alice%d\n".formatted(i, i % 2 == 0
                    ? "LOGIN"
                    : "LOGOUT", i));
            text.append("2026-11-06T09:01:0%d web01 LINUX sshd: %s\n".formatted(i, i % 2 == 0
                    ? "Failed password for bob" + i + " from 10.0.0." + i
                    : "Server listening on port 22"));
        }
        final SplitterSpec splitter = SplitterSpec.fromMap(Map.of("kind", "alternatives", "parts", List.of(
                Map.of("kind", "regex", "variant", "gw", "pattern", "^(\\S+) (\\S+) GW (\\S+) (\\S+)$",
                        "names", List.of("time", "host", "event", "user")),
                Map.of("kind", "regex", "variant", "linux", "pattern", "^(\\S+) (\\S+) LINUX (.*)$",
                        "names", List.of("time", "host", "message")))));
        final Map<String, Object> failed = TestCatalogueTranslation.type("Authenticate-FailedPassword",
                "Failed password", "Authenticate", "Logon", "false", Map.of("when", List.of(Map.of("field",
                        "message", "matches", "^sshd: Failed password for (\\S+) from (\\S+)")), "names",
                        List.of("ssh_user", "ssh_src")));
        failed.put("actor", "ssh_user");
        failed.put("description", "A password was refused");
        final Map<String, Object> notes = TestCatalogueTranslation.notes(List.of(failed), true);
        final Map<String, Object> draft = DraftMapping.draft(List.of(text.toString()), "Mixed", "Mixed", "Test",
                notes, null, splitter);

        final List<String> rules = JsonValues.maps(mapping(draft).get("events")).stream()
                .map(rule -> rule.get("name") + " " + rule.get("when"))
                .toList();
        // The format's condition once: within names the format, which the format's rules test already.
        assertThat(rules).as("%s", rules).anySatisfy(rule -> assertThat(rule)
                .startsWith("linux_authenticate_failed_password")
                .containsOnlyOnce("equals=linux").contains("matches=^sshd: Failed password for"));
        assertThat(rules).noneMatch(rule -> rule.startsWith("gw_") && rule.contains("matches"));
        assertThat(rules.indexOf(rules.stream().filter(rule -> rule.startsWith("linux_authenticate_failed_password"))
                .findFirst().orElseThrow()))
                .isLessThan(rules.indexOf(rules.stream().filter(rule -> rule.startsWith("linux_uncatalogued"))
                        .findFirst().orElseThrow()));
        assertThat(JsonValues.maps(mapping(draft).get("extract"))).anySatisfy(extract -> assertThat(extract)
                .containsEntry("names", List.of("ssh_user", "ssh_src")));
        // The user its groups read is the event's.
        assertThat(JsonValues.maps(mapping(draft).get("events")).stream()
                .filter(rule -> String.valueOf(rule.get("name")).startsWith("linux_authenticate"))
                .findFirst().orElseThrow().get("fields").toString()).contains("field=ssh_user");
    }

    @Test
    @SuppressWarnings("unchecked")
    void anEventTypeTheUserDroppedIsDroppedNotTranslatedNorLogged() {
        // Asked for by the user: a drop left to the agent could be forgotten, the records kept as Unknown and logged.
        final StringBuilder text = new StringBuilder();
        for (int i = 0; i < 4; i++) {
            text.append("2026-11-06T09:00:0%d gw01 GW %s alice%d\n".formatted(i, i % 2 == 0
                    ? "LOGIN"
                    : "LOGOUT", i));
        }
        final SplitterSpec splitter = SplitterSpec.fromMap(Map.of("kind", "regex", "pattern",
                "^(\\S+) (\\S+) GW (\\S+) (\\S+)$", "names", List.of("time", "host", "event", "user")));
        final Map<String, Object> logoff = TestCatalogueTranslation.type("Authenticate-Logoff", "Logoff",
                "Authenticate", "Logoff", null, TestCatalogueTranslation.way(TestCatalogueTranslation.eq("event",
                        "LOGOUT")));
        logoff.put("drop", true);
        final Map<String, Object> notes = TestCatalogueTranslation.notes(List.of(logoff), true);

        final Map<String, Object> draft = DraftMapping.draft(List.of(text.toString()), "Mixed", "Mixed", "Test",
                notes, null, splitter);

        assertThat((List<Map<String, Object>>) mapping(draft).get("drop_when")).containsExactly(Map.of(
                "reason", "the user said to leave these untranslated: Authenticate-Logoff",
                "when", List.of(Map.of("field", "event", "equals", "LOGOUT"))));
        assertThat(JsonValues.maps(mapping(draft).get("events"))).extracting(rule -> rule.get("name"))
                .containsExactly("uncatalogued");
    }

    // Each rule's conditions, as field=value.
    private static List<String> whens(final Map<String, Object> draft) {
        return JsonValues.maps(mapping(draft).get("events")).stream()
                .map(rule -> JsonValues.maps(rule.get("when")).stream()
                        .map(condition -> condition.get("field") + "=" + condition.get("equals"))
                        .toList()
                        .toString())
                .toList();
    }

    private static Map<String, Object> agentsDecisions(final Map<String, Object> mapping) {
        final List<Map<String, Object>> common = JsonValues.maps(mapping.get("common"));
        for (final Map<String, Object> rule : JsonValues.maps(mapping.get("events"))) {
            final List<Map<String, Object>> fields = (List<Map<String, Object>>) rule.get("fields");
            final String written = String.valueOf(common) + fields;
            if (!written.contains("EventTime/TimeCreated")) {
                fields.addFirst(new java.util.LinkedHashMap<>(Map.of("path", "EventTime/TimeCreated", "value",
                        "2026-10-11T00:00:00.000Z")));
            }
            if (!written.contains("EventSource/Device/")) {
                fields.add(new java.util.LinkedHashMap<>(Map.of("path", "EventSource/Device/HostName", "value",
                        "mixed-host")));
            }
        }
        return mapping;
    }

    @SuppressWarnings("unchecked")
    private static Map<String, Object> mapping(final Map<String, Object> draft) {
        return (Map<String, Object>) draft.get("mapping");
    }

    private static String resource(final String name) {
        try (InputStream in = Objects.requireNonNull(TestDraftMixedLines.class.getResourceAsStream(name), name)) {
            return new String(in.readAllBytes(), StandardCharsets.UTF_8);
        } catch (final IOException e) {
            throw new IllegalStateException(e);
        }
    }
}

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

package stroom.ai.impl.tools.documents;

import stroom.ai.impl.tools.documents.KeptMapping.Kept;
import stroom.docref.DocRef;
import stroom.documentation.shared.DocumentationDoc;
import stroom.util.json.JsonUtil;

import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;

/// The mapping kept with an XSLT, read as the build tools write it.
class TestKeptMapping {

    /// A translation mapping, as it is kept.
    static final String MAPPING = """
            {"input":"data_splitter","unmatched":"skip",
             "common":[{"path":"EventTime/TimeCreated","field":"time"},
                       {"path":"EventSource/System/Name","value":"Acme VPN"},
                       {"path":"EventSource/System/Environment","value":"Dev"},
                       {"path":"EventSource/Generator","value":"vpnd"},
                       {"path":"EventSource/Device/HostName","field":"host","default":"unknown"},
                       {"path":"EventSource/User/Id","field":"user"}],
             "events":[{"name":"logon","when":[{"field":"action","equals":"login"}],
                        "fields":[{"path":"EventDetail/TypeId","value":"Logon"},
                                  {"path":"EventDetail/Authenticate/Action","value":"Logon"},
                                  {"path":"EventDetail/Authenticate/User/Id","field":"user"},
                                  {"path":"EventDetail/Authenticate/Data","data_name":"session","field":"sid"}]},
                       {"name":"other","fields":[{"path":"EventDetail/TypeId","field":"action"},
                          {"path":"EventDetail/Unknown/Data","data_name":"action","field":"action"}]}]}""";

    /// A user's own description: several paragraphs, a list and a heading.
    private static final String OWN_TEXT = """
            # Acme VPN translation

            Translates the VPN daemon's log lines.
            Maintained by the network team; ask them before changing it.

            - Logons and logoffs only.
            - Other lines are left untranslated.""";
    /// The user's text after the blocks, as someone may add it below them.
    private static final String OWN_TAIL = """
            ## Notes added later

            Checked against the 2026 release.""";

    @Test
    void aPipelineKeepsTheIndexNamesItWasRenamedFromOnceEachTheLatestLast() {
        String description = KeptMapping.withAgreedTemplate("Indexes Acme.", Map.of("name", "acme-v1"));
        description = KeptMapping.withFormerIndexName(description, "acme-v1");
        description = KeptMapping.withFormerIndexName(description, "acme-v2");
        // Renamed back and away again: once, the latest last.
        description = KeptMapping.withFormerIndexName(description, "acme-v1");

        assertThat(KeptMapping.readFormerIndexNames(description)).containsExactly("acme-v2", "acme-v1");
        assertThat(description).startsWith("Indexes Acme.");
        assertThat(KeptMapping.readAgreedTemplate(description)).contains(Map.of("name", "acme-v1"));
        assertThat(KeptMapping.readFormerIndexNames("Indexes Acme.")).isEmpty();
        assertThat(KeptMapping.withFormerIndexName("Indexes Acme.", " ")).isEqualTo("Indexes Acme.");
        for (int i = 0; i < KeptMapping.MAX_FORMER_INDEX_NAMES + 5; i++) {
            description = KeptMapping.withFormerIndexName(description, "acme-x" + i);
        }
        assertThat(KeptMapping.readFormerIndexNames(description)).hasSize(KeptMapping.MAX_FORMER_INDEX_NAMES)
                .endsWith("acme-x" + (KeptMapping.MAX_FORMER_INDEX_NAMES + 4));
    }

    @Test
    void aSourceNotesLinkIsKeptByUuidAndReplacesAnEarlierOne() {
        final DocRef notes = new DocRef(DocumentationDoc.TYPE, "notes-1", "Acme VPN source notes");

        final String linked = KeptMapping.withSourceNotes(OWN_TEXT, notes);

        assertThat(KeptMapping.readSourceNotes(linked)).hasValueSatisfying(found -> {
            assertThat(found.getUuid()).isEqualTo("notes-1");
            assertThat(found.getName()).isEqualTo("Acme VPN source notes");
            assertThat(found.getType()).isEqualTo(DocumentationDoc.TYPE);
        });
        // Hidden, after the note.
        assertThat(linked).startsWith(OWN_TEXT).contains(KeptMapping.NOTE)
                .contains("<!-- stroom-mcp source notes: kept by the server");
        // Moved or renamed: the new link replaces the old.
        final String relinked = KeptMapping.withSourceNotes(linked, new DocRef(DocumentationDoc.TYPE, "notes-2",
                null));
        assertThat(KeptMapping.readSourceNotes(relinked).orElseThrow().getUuid()).isEqualTo("notes-2");
        assertThat(relinked).containsOnlyOnce("source notes: kept by the server");
        // No notes: nothing written.
        assertThat(KeptMapping.withSourceNotes(OWN_TEXT, null)).isEqualTo(OWN_TEXT);
        assertThat(KeptMapping.readSourceNotes(OWN_TEXT)).isEmpty();
        assertThat(KeptMapping.readSourceNotes(KeptMapping.withBlock(OWN_TEXT, KeptMapping.SOURCE_NOTES,
                Map.of("name", "no uuid")))).isEmpty();
    }

    @Test
    void theUsersOwnTextBeforeAndAfterTheBlocksSurvivesWritingRewritingAndRemovingThem() {
        final Map<String, Object> mapping = Map.of("schema_version", "4.0.0", "mapping", Map.of("input", "json"));
        final DocRef notes = new DocRef(DocumentationDoc.TYPE, "notes-1", "Acme VPN source notes");
        // The user's text, the mapping, then more of the user's text below the blocks.
        final String written = KeptMapping.withMapping(OWN_TEXT, KeptMapping.TRANSLATION, mapping) + "\n\n"
                               + OWN_TAIL;

        final String linked = KeptMapping.withSourceNotes(written, notes);
        final String rewritten = KeptMapping.withMapping(linked, KeptMapping.TRANSLATION, Map.of("schema_version",
                "4.1.0", "mapping", Map.of("input", "csv")));
        final String relinked = KeptMapping.withSourceNotes(rewritten, notes);

        for (final String text : List.of(linked, rewritten, relinked)) {
            assertThat(text).contains(OWN_TEXT, OWN_TAIL).containsOnlyOnce(KeptMapping.NOTE);
            assertThat(KeptMapping.withoutBlock(text, null)).isEqualTo(OWN_TEXT + "\n\n" + OWN_TAIL);
            assertThat(KeptMapping.readSourceNotes(text).orElseThrow().getUuid()).isEqualTo("notes-1");
        }
        assertThat(KeptMapping.readMapping(relinked).orElseThrow().payload()).containsEntry("schema_version",
                "4.1.0");
        // Removing the link keeps the mapping and the user's text; removing both leaves only the user's text.
        final String unlinked = KeptMapping.withoutBlock(relinked, KeptMapping.SOURCE_NOTES);
        assertThat(KeptMapping.readSourceNotes(unlinked)).isEmpty();
        assertThat(KeptMapping.readMapping(unlinked)).isPresent();
        assertThat(unlinked).contains(OWN_TEXT, OWN_TAIL, KeptMapping.NOTE);
        assertThat(KeptMapping.withoutBlock(KeptMapping.withoutBlock(unlinked, "translation mapping"),
                KeptMapping.SOURCE_NOTES)).isEqualTo(OWN_TEXT + "\n\n" + OWN_TAIL);
    }

    @Test
    void anXsltsKeptMappingIsSummarisedUnlessAskedForWhole() {
        // A large kept mapping (1,400 lines, say) returned whole by describe_document is spilled to a file by the
        // client, and the agent reads it in parts and sends it back whole to regenerate the XSLT.
        final String description = described("Acme VPN events");

        assertThat(KeptMapping.withoutBlock(description, null)).isEqualTo("Acme VPN events");
        assertThat(KeptMapping.pendingOf(description).map(KeptMapping::pendingChanges))
                .hasValue(List.of("Created"));
        final Kept kept = KeptMapping.readMapping(description).orElseThrow();
        assertThat(kept.kind()).isEqualTo("translation");

        final Map<String, Object> summary = KeptMapping.summary(kept, "x-1", false);
        assertThat(summary)
                .containsEntry("kind", "translation")
                .containsEntry("schema_version", "4.1.0")
                .containsEntry("input", "data_splitter")
                .containsEntry("common_entries", 6)
                .containsEntry("extractions", 0)
                .containsEntry("style", "the generator's current defaults");
        assertThat(summary.get("rules")).isEqualTo(List.of(
                "logon: Authenticate (`action` = login)", "other: Unknown (any other record)"));
        assertThat((String) summary.get("how"))
                .contains("uuid='x-1' alone regenerates it")
                .contains("never send it back whole");

        final Map<String, Object> whole = KeptMapping.summary(kept, "x-1", true);
        assertThat(whole.get("mapping")).isEqualTo(JsonUtil.readValue(MAPPING, Object.class));
    }

    @Test
    void anotherKindOfMappingIsSummarisedByItsFields() {
        final String description = "Index\n\n" + KeptMapping.NOTE + "\n\n"
                                   + block("index mapping", "{\"backend\":\"elasticsearch\",\"index_name\":\"ecs-v1\","
                                                            + "\"fields\":[{\"name\":\"a\"},{\"name\":\"b\"}],"
                                                            + "\"settings\":{\"x\":1}}");

        assertThat(KeptMapping.summary(KeptMapping.readMapping(description).orElseThrow(), "i", false))
                .containsExactly(Map.entry("kind", "index"), Map.entry("backend", "elasticsearch"),
                        Map.entry("index_name", "ecs-v1"), Map.entry("fields", 2));
    }

    @Test
    void blocksWrittenBeforeAreStillRead() {
        // Shown between --- markers, the older layout of a kept mapping: still read, so an XSLT saved in it keeps
        // its mapping.
        final String description = "Old\n\n--- stroom-mcp translation mapping (kept by the server) ---\n"
                                   + "{\"schema_version\":\"3.5.2\",\"mapping\":{\"events\":[]}}\n"
                                   + "--- end of stroom-mcp translation mapping ---\n";

        assertThat(KeptMapping.readMapping(description)).hasValueSatisfying(kept ->
                assertThat(kept.payload()).containsEntry("schema_version", "3.5.2"));
        assertThat(KeptMapping.withoutBlock(description, null)).isEqualTo("Old");
        // A hand-edited block that isn't an object is no block.
        assertThat(KeptMapping.readMapping("x\n" + block("translation mapping", "[1, 2]"))).isEmpty();
        assertThat(KeptMapping.readMapping("Just a description")).isEmpty();
    }

    @Test
    void onlyTheNamedBlockIsTakenOut() {
        final String description = described("Acme VPN events");

        final String withoutPending = KeptMapping.withoutBlock(description, KeptMapping.PENDING);
        assertThat(KeptMapping.pendingOf(withoutPending)).isEmpty();
        assertThat(KeptMapping.readMapping(withoutPending)).isPresent();
        // The note stays while a block it speaks of does.
        assertThat(withoutPending).contains(KeptMapping.NOTE);
    }

    @Test
    void conditionsAndXpathsAreWrittenForAReader() {
        assertThat(KeptMapping.readable("normalize-space(data[@name='username']/@value)"))
                .isEqualTo("normalize-space(username)");
        assertThat(KeptMapping.readable("*[@key='user']/*[@key='name']")).isEqualTo("user.name");
        assertThat(KeptMapping.conditionText(Map.of("xpath", "data[@name='a']/@value", "one_of", List.of("x", "y"))))
                .isEqualTo("`a` in x, y");
        assertThat(KeptMapping.conditionText(Map.of("field", "b", "present", true, "scope", "record")))
                .isEqualTo("`b` (of the record) present");
        assertThat(KeptMapping.conditionText(Map.of("field", "c", "matches", "^x")))
                .isEqualTo("`c` matches `^x`");
        assertThat(KeptMapping.conditionText(Map.of("field", "d", "in_dictionary", "Admins")))
                .isEqualTo("`d` in dictionary `Admins`");
        assertThat(KeptMapping.conditionText(Map.of("field", "m", "starts_with", "Request:")))
                .isEqualTo("`m` starts with `Request:`");
        assertThat(KeptMapping.conditionText(Map.of("field", "m", "contains", "fault", "not", true)))
                .isEqualTo("`m` doesn't contain `fault`");
        assertThat(KeptMapping.conditionText(Map.of("field", "t", "equals", "Logon", "not", true)))
                .isEqualTo("`t` isn't Logon");
        assertThat(KeptMapping.eventKinds(Map.of("events", List.of(Map.of("name", "noise", "drop", true)))))
                .containsExactly("noise: left untranslated (any other record)");
    }

    /// @return A description as the build tools write it for an XSLT they generated and then changed in a build: its
    /// own text, the note, the kept mapping and the build's pending changes.
    static String described(final String text) {
        final String mapping = "{\"schema_version\":\"4.1.0\",\"mapping\":" + MAPPING.replaceAll("\\s*\\n\\s*", "")
                               + "}";
        final String pending = "{\"entries\":[{\"date\":\"2026-10-01\",\"author\":\"pk\",\"change\":\"Created\","
                               + "\"by\":\"x\",\"digest\":\"0123456789abcdef\"}],\"base\":null}";
        return text + "\n\n" + KeptMapping.NOTE + "\n\n" + block("translation mapping", mapping) + "\n\n"
               + block(KeptMapping.PENDING, pending);
    }

    private static String block(final String name, final String json) {
        return "<!-- stroom-mcp " + name + ": kept by the server, do not edit or delete\n" + json + "\n-->";
    }
}

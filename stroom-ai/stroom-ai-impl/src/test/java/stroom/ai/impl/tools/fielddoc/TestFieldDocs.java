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

package stroom.ai.impl.tools.fielddoc;

import stroom.ai.impl.GoldenFiles;
import stroom.ai.impl.tools.ToolText;
import stroom.ai.impl.tools.generation.Condition;
import stroom.ai.impl.tools.generation.FieldMapping;
import stroom.ai.impl.tools.generation.XPathFieldReads;

import org.junit.jupiter.api.Test;

import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

import static org.assertj.core.api.Assertions.assertThat;

/// What every Field mapping section is made of: grouping, paths, sources and conditions in words, the schema's
/// words, field descriptions and those kept with the documentation.
class TestFieldDocs {

    @Test
    void aSampleValueIsShownOnOneLineAsCodeWhateverItHolds() {
        // Seen in an index's documentation: a mail body's HTML and CRLF line ends broke the table's rows.
        assertThat(FieldDocs.sampleValue("<html><head><meta charset=\"utf-8\"></head>", 60))
                .isEqualTo("`<html><head><meta charset=\"utf-8\"></head>`");
        assertThat(FieldDocs.sampleValue("Hi Anja,\r\n\r\nCan you confirm the roster", 40))
                .isEqualTo("`Hi Anja, Can you confirm the roster`");
        assertThat(FieldDocs.sampleValue("a\u2028b\tc", 40)).isEqualTo("`a b c`");
        assertThat(FieldDocs.sampleValue("the `regex` was", 40)).isEqualTo("`the 'regex' was`");
        assertThat(FieldDocs.sampleValue("x".repeat(50), 40)).isEqualTo("`" + "x".repeat(40) + "…`");
        assertThat(FieldDocs.cell(FieldDocs.sampleValue("a\r\nb | c", 40))).doesNotContain("\n", "\r")
                .contains("\\|");
    }

    @Test
    void groupsWithRoughlyTheSameFieldsAreShownTogether() {
        // Asked for by the user: Send and Receive, say, under one heading; a path's action element counts as any.
        final Map<String, Set<String>> signatures = new LinkedHashMap<>();
        signatures.put("Send", Set.of("EventDetail/*/Source/User/Id", "EventDetail/*/Destination/User/Id"));
        signatures.put("View", Set.of("EventDetail/*/Document/Title"));
        signatures.put("Receive", Set.of("EventDetail/*/Source/User/Id", "EventDetail/*/Destination/User/Id"));
        assertThat(FieldDocs.similarGroups(signatures)).containsExactly(List.of("Send", "Receive"), List.of("View"));
        assertThat(FieldDocs.combinedPath(List.of("EventDetail/Send/Source/User/Id",
                "EventDetail/Receive/Source/User/Id"))).isEqualTo("EventDetail/(Send|Receive)/Source/User/Id");
        assertThat(FieldDocs.combinedPath(List.of("EventDetail/TypeId", "EventDetail/TypeId")))
                .isEqualTo("EventDetail/TypeId");
        assertThat(FieldDocs.combinedPath(List.of("EventSource/User/Id", "EventDetail/View/User/Id")))
                .isEqualTo("EventSource/User/Id\nEventDetail/View/User/Id");
    }

    @Test
    void aGroupWithNoFieldsStandsAlone() {
        final Map<String, Set<String>> signatures = new LinkedHashMap<>();
        signatures.put("A", Set.of());
        signatures.put("B", Set.of());
        signatures.put("C", new LinkedHashSet<>(List.of("x", "y", "z", "w")));
        signatures.put("D", new LinkedHashSet<>(List.of("x", "y", "z")));
        signatures.put("E", new LinkedHashSet<>(List.of("x", "q")));
        // D shares 3 of C's 4 (75%); E only 1 of their 5.
        assertThat(FieldDocs.similarGroups(signatures)).containsExactly(List.of("A"), List.of("B"),
                List.of("C", "D"), List.of("E"));
    }

    @Test
    void pathsAreComparedWithoutTheSideAnObjectIsOn() {
        // The schema says which steps are sides: siblings of one type that hold elements.
        assertThat(compared("EventDetail/Move/Source/Folder/Id")).isEqualTo("EventDetail/*/Folder/Id")
                .isEqualTo(compared("EventDetail/Create/Folder/Id"));
        assertThat(compared("EventDetail/Update/After/Object/Name")).isEqualTo("EventDetail/*/Object/Name");
        assertThat(compared("EventDetail/Authorise/AddGroups/Group/Name"))
                .isEqualTo(compared("EventDetail/Authorise/RemoveGroups/Group/Name"))
                .isEqualTo("EventDetail/*/Group/Name");
        assertThat(compared("EventDetail/Process/Input/File/Path"))
                .isEqualTo(compared("EventDetail/Process/Output/File/Path"))
                .isEqualTo("EventDetail/*/File/Path");
        // Below the action element too: an Update's Changes, and a Network's action and its two ends.
        assertThat(compared("EventDetail/Update/Changes/Add/Object/Id"))
                .isEqualTo(compared("EventDetail/Update/Changes/Remove/Object/Id"))
                .isEqualTo("EventDetail/*/Changes/Object/Id");
        assertThat(compared("EventDetail/Network/Connect/Source/Device/IPAddress"))
                .isEqualTo(compared("EventDetail/Network/Close/Destination/Device/IPAddress"))
                .isEqualTo("EventDetail/*/Device/IPAddress");
        assertThat(compared("EventDetail/Send/Source/User/Id")).isEqualTo("EventDetail/*/User/Id");
        // An object's own fields are kept: an Email's From and To are two fields of one event.
        assertThat(compared("EventDetail/Create/Email/To/Id")).isEqualTo("EventDetail/*/Email/To/Id");
        assertThat(compared("EventDetail/Create/Email/From/Id")).isEqualTo("EventDetail/*/Email/From/Id");
        // Without the schema's word, the action element alone is any.
        assertThat(compared("EventDetail/Authorise/Data[@Name='x']/@Value"))
                .isEqualTo("EventDetail/*/Data[@Name='x']/@Value");
        assertThat(compared("EventDetail/TypeId")).isEqualTo("EventDetail/TypeId");
        assertThat(FieldDocs.comparedPath("EventDetail/Move/Source/Folder/Id", null))
                .isEqualTo("EventDetail/*/Source/Folder/Id");
        assertThat(compared(null)).isEmpty();
    }

    @Test
    void theActionElementOfAPathIsAny() {
        assertThat(FieldDocs.anyActionPath("EventDetail/Send/Source/User/Id"))
                .isEqualTo("EventDetail/*/Source/User/Id");
        assertThat(FieldDocs.anyActionPath("EventDetail/TypeId")).isEqualTo("EventDetail/TypeId");
        assertThat(FieldDocs.anyActionPath("EventDetail/Data/x")).isEqualTo("EventDetail/Data/x");
        assertThat(FieldDocs.anyActionPath(null)).isEmpty();
        assertThat(FieldDocs.actionOf("EventDetail/Authenticate[1]/User/Id")).isEqualTo("Authenticate");
        assertThat(FieldDocs.actionOf("EventDetail/TypeId")).isNull();
        assertThat(FieldDocs.actionOf("EventDetail/*/User/Id")).isNull();
        assertThat(FieldDocs.actionOf(null)).isNull();
    }

    @Test
    void eachSchemaDescriptionIsItsGolden() {
        // The paths are the golden file's keys; the descriptions, what the schema gives for them.
        final Map<String, Object> golden = FieldDocFixtures.goldenJson("fielddoc/schema-descriptions.json");
        golden.replaceAll((path, said) -> FieldDocs.schemaDescription(FieldDocFixtures.SCHEMA, path));
        GoldenFiles.assertJsonMatches("fielddoc/schema-descriptions.json", golden);
    }

    @Test
    void theSchemasOpeningGoesAndADataElementIsNamedByItsName() {
        // Seen in testing: a Data element took the description of the element it is under, repeated for every one.
        assertThat(FieldDocs.schemaDescription(FieldDocFixtures.SCHEMA,
                "EventDetail/Send/Data[@Name='subject']/@Value"))
                .isEqualTo("The `subject` value recorded in a Data element of Send.");
        assertThat(FieldDocs.schemaDescription(FieldDocFixtures.SCHEMA, "EventTime/TimeCreated"))
                .isEqualTo("Time the event was created.");
        assertThat(FieldDocs.schemaDescription(FieldDocFixtures.SCHEMA, "EventSource"))
                .startsWith("Where the event came from");
        assertThat(FieldDocs.schemaDescription(null, "EventSource/User/Id")).isEmpty();
        assertThat(FieldDocs.schemaDescription(null, "@StreamId"))
                .isEqualTo("The id of the Events stream the event came from.");
    }

    @Test
    void aFieldIsDescribedOnlyByWhatTheOtherColumnsDoNotShow() {
        // Only what the other columns do not show: several values in one document; the kind, when nothing else
        // says.
        assertThat(FieldDocs.fieldDescription("The user.", List.of(List.of("a"), List.of("b", "c"))))
                .isEqualTo("The user. Several values per document.");
        assertThat(FieldDocs.fieldDescription("", List.of(List.of("200"), List.of(), List.of("404"))))
                .isEqualTo("Numbers.");
        assertThat(FieldDocs.fieldDescription("", List.of(List.of("x"), List.of("y"))))
                .isEqualTo("Not described: no plan or schema covers it.");
        assertThat(FieldDocs.fieldDescription("", null)).isEmpty();
        assertThat(FieldDocs.fieldDescription(null, List.of(List.of("10.0.0.1"), List.of("::1"))))
                .isEqualTo("IP addresses.");
        assertThat(FieldDocs.fieldDescription("", List.of(List.of("a@x.org"))))
                .isEqualTo("Email addresses.");
        assertThat(FieldDocs.fieldDescription("", List.of(List.of("2026-10-01T10:00:00Z"))))
                .isEqualTo("Timestamps.");
    }

    @Test
    void descriptionsAreKeptWithTheDocumentationDashesAndAll() {
        final String block = FieldDocs.descriptionsBlock(Map.of("a", "x -- y"));
        final String body = block.split("\n", 2)[1];
        assertThat(body.substring(0, body.lastIndexOf('\n'))).doesNotContain("--");
        assertThat(FieldDocs.readDescriptions("# Doc\n\n" + block + "\n")).isEqualTo(Map.of("a", "x -- y"));
        assertThat(FieldDocs.descriptionsBlock(Map.of())).isEmpty();
        assertThat(FieldDocs.readDescriptions("<!-- stroom-mcp field descriptions\n{broken\n-->")).isEmpty();
        assertThat(FieldDocs.readDescriptions("<!-- stroom-mcp field descriptions\n[1]\n-->")).isEmpty();
        assertThat(FieldDocs.readDescriptions("<!-- stroom-mcp field descriptions\n{\"a\": \"b\", \"c\": 1}\n-->"))
                .isEqualTo(Map.of("a", "b"));
        assertThat(FieldDocs.readDescriptions(null)).isEmpty();
    }

    @Test
    void aDescriptionsBlockIsTheServersJson() {
        final Map<String, String> descriptions = new LinkedHashMap<>();
        descriptions.put("user.name", "Who \"logged\" in—or not");
        descriptions.put("b", "line\none");
        assertThat(FieldDocs.descriptionsBlock(descriptions)).isEqualTo("<!-- stroom-mcp field descriptions\n{\n"
                                                                        + " \"user.name\": \"Who \\\"logged\\\" in"
                                                                        + "—or not\",\n \"b\": \"line\\none\"\n"
                                                                        + "}\n-->");
    }

    @Test
    void aSourceAndAConditionAreSaidForAReader() {
        final FieldMapping entry = FieldMapping.fromJson(FieldDocFixtures.json("""
                {"path": "EventSource/User/Id", "field": "user", "transform": "lower", "map": {"a": "b"},
                 "default": "c"}"""));
        assertThat(FieldDocs.sourceText(entry)).isEqualTo("`user` (lower): a -> b; otherwise c");
        final FieldMapping repeated = FieldMapping.fromJson(FieldDocFixtures.json("""
                {"path": "EventDetail/View/Data", "data_name": "r", "field": "user", "transform": "lower",
                 "repeat": true}"""));
        assertThat(FieldDocs.sourceText(repeated)).isEqualTo("`user` (lower), one per value");
        final Condition condition = Condition.fromJson(FieldDocFixtures.json("""
                {"field": "action", "one_of": ["a", "b"], "scope": "record"}"""));
        assertThat(FieldDocs.conditionText(condition)).isEqualTo("`action` (of the record) in a, b");
        assertThat(FieldDocs.conditionsText(List.of())).isEmpty();
    }

    @Test
    void aConditionsCodeShowsItsAngleBracketsAsTheyAreAndItsValuesEscaped() {
        // Testing note (2026-12-03): the whole text was escaped after its field and regex were put in code, so
        // build_translation_xslt's field_mapping and the documentation showed `^&lt;\d+&gt;`.
        assertThat(FieldDocs.conditionText(Condition.fromJson(Map.of("field", "message", "matches", "^<\\d+>"))))
                .isEqualTo("`message` matches `^<\\d+>`");
        // A value from the data outside code is still never markup.
        assertThat(FieldDocs.conditionText(Condition.fromJson(Map.of("field", "action", "equals", "<b>a&b</b>"))))
                .doesNotContain("<b>")
                .contains("&lt;b&gt;a&amp;b&lt;/b&gt;");
    }

    @Test
    void aCapIsSaidBesideTheTransform() {
        final FieldMapping capped = FieldMapping.fromJson(FieldDocFixtures.json("""
                {"path": "EventDetail/Send/Data", "data_name": "body", "field": "body", "transform": "strip_control",
                 "max_length": 4000}"""));
        assertThat(FieldDocs.sourceText(capped)).isEqualTo("`body` (strip_control, first 4000 characters)");
        final FieldMapping cappedOnly = FieldMapping.fromJson(FieldDocFixtures.json("""
                {"path": "EventDetail/Send/Data", "data_name": "body", "field": "body", "max_length": 10}"""));
        assertThat(FieldDocs.sourceText(cappedOnly)).isEqualTo("`body` (first 10 characters)");
    }

    @Test
    void descriptionsGivenWinAndTheRestAreAskedForOnce() {
        final Descriptions given = new Descriptions(Map.of("a", "  The a.  ", "b", " "), true);
        assertThat(given.given()).isEqualTo(Map.of("a", "The a."));
        assertThat(given.of("a", "src", List.of("1"), "schema words")).isEqualTo("The a.");
        assertThat(given.of("b", "src", List.of("1"), "schema words")).isEqualTo("schema words");
        assertThat(given.of("b", "other", List.of("2"), "")).isEmpty();
        // The server's own ids are never asked.
        assertThat(given.of("StreamId", "@StreamId", List.of("7"), "")).isEmpty();
        assertThat(given.wanted().keySet()).containsExactly("b");
        assertThat(given.wanted().get("b").get("from")).isEqualTo("src");
        assertThat(new Descriptions().of("x", "s", List.of(), "words")).isEqualTo("words");
        assertThat(new Descriptions().wanted()).isEmpty();
    }

    @Test
    void numbersAreFormattedWithTheirRounding() {
        assertThat(ToolText.formatG(30.0)).isEqualTo("30");
        assertThat(ToolText.formatG(66.66666)).isEqualTo("66.6667");
        assertThat(ToolText.formatG(100.0)).isEqualTo("100");
        assertThat(ToolText.formatG(0.00001)).isEqualTo("1e-05");
        assertThat(ToolText.formatG(1234567.0)).isEqualTo("1.23457e+06");
        assertThat(ToolText.formatFixed0(12.5)).isEqualTo("12");
        assertThat(ToolText.formatFixed0(66.666)).isEqualTo("67");
        assertThat(ToolText.strip("  x \n")).isEqualTo("x");
        assertThat(ToolText.head("abc", 2)).isEqualTo("ab");
        assertThat(ToolText.split("a//b/", "/")).containsExactly("a", "", "b", "");
    }

    @Test
    void aKeyHoldingADotIsDocumentedByTheFieldsOwnName() {
        // Found in the audit of 2026-11-26: the documentation named `*[@key='log.level']` as the nested
        // `log.level`, not as the records (XPathFieldReads, JsonFieldNames) spell it.
        final String flat = "*[@key='log.level']";
        final String nested = "*[@key='log']/*[@key='level']";

        assertThat(XPathFieldReads.fields(flat)).containsExactly("['log.level']");
        assertThat(XPathFieldReads.fields(nested)).containsExactly("log.level");
        // Two different fields: the documentation must not give them one name.
        assertThat(FieldDocs.readable(flat)).as("documented name of the flat key")
                .isEqualTo(XPathFieldReads.fields(flat).iterator().next());
        assertThat(FieldDocs.readable(nested)).as("documented name of the nested key").isEqualTo("log.level");
        assertThat(FieldDocs.readable("normalize-space(*[@key='labels']/*[@key='app.name'])"))
                .isEqualTo("normalize-space(labels['app.name'])");
    }

    @Test
    void aKeyHoldingAQuoteIsDocumentedByTheFieldsOwnName() {
        // The generator writes a quote in a key doubled in its literal (XPathText.literal).
        final String xpath = "*[@key='o''neil']";

        assertThat(XPathFieldReads.fields(xpath)).containsExactly("o'neil");
        assertThat(FieldDocs.readable(xpath)).as("documented name").isEqualTo("o'neil");
        assertThat(FieldDocs.readable("data[@name='o''neil']/@value")).isEqualTo("o'neil");
    }

    private static String compared(final String path) {
        return FieldDocs.comparedPath(path, FieldDocFixtures.SCHEMA);
    }

    @Test
    void descriptionSourcesKeepOneSourceAsTextAndSeveralAsAList() {
        final String block = FieldDocs.descriptionSourcesBlock(Map.of("Id", List.of("id"), "EventDetail/TypeId",
                List.of("\"Logon\" (a)", "x -- y")));

        assertThat(block).contains("\"Id\": \"id\"").doesNotContain("x -- y");
        assertThat(FieldDocs.readDescriptionSources("text\n\n" + block))
                .containsEntry("Id", List.of("id"))
                .containsEntry("EventDetail/TypeId", List.of("\"Logon\" (a)", "x -- y"));
        // A doc written before several were kept, and a block that doesn't read.
        assertThat(FieldDocs.readDescriptionSources("<!-- stroom-mcp field description sources\n{\"Id\": \"id\", "
                                                    + "\"Bad\": [1], \"Empty\": []}\n-->"))
                .containsOnlyKeys("Id");
        assertThat(FieldDocs.readDescriptionSources("<!-- stroom-mcp field description sources\n{oops\n-->"))
                .isEmpty();
        assertThat(FieldDocs.readDescriptionSources(null)).isEmpty();
        assertThat(FieldDocs.descriptionSourcesBlock(Map.of())).isEmpty();
    }
}

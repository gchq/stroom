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

package stroom.ai.impl.tools.generation;

import stroom.ai.impl.tools.sample.ToolJson;

import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;

import static org.assertj.core.api.Assertions.assertThat;

/// An old/new list's property values written as Data by their shape ([ChangeData], decided by the user
/// 2026-12-02): each case run through the generated XSLT with Saxon (the record's own list, and the list held as JSON
/// text), schema-valid, and the same as the tools' own view of it ([ChangeData#written(String, Object, boolean)]).
class TestChangeData extends XsltRuns {

    private static final String P = "P";
    // Each property's new value as JSON text, and the Data it is written as ("" for none).
    private static final List<List<String>> AS_TEXT = List.of(
            // A single value, or a list of one: as before.
            List.of("[\"false\"]", "P=false"),
            List.of("[true]", "P=true"),
            List.of("\"Sam T\"", "P=Sam T"),
            List.of("kate", "P=kate"),
            List.of("6", "P=6"),
            // Empty: nothing.
            List.of("[]", ""),
            List.of("{}", ""),
            // Text that isn't a list, an object or a string is as it is, as before: JSON's null as text too.
            List.of("null", "P=null"),
            List.of("[null]", ""),
            List.of("{\"a\": null, \"b\": \"\"}", ""),
            List.of("   ", ""),
            // A list of values: a Data per value by position.
            List.of("[\"E3\", \"E5\", \"E7\"]", "P{1=E3, 2=E5, 3=E7}"),
            // An object: a Data per key as spelt, numbers as written.
            List.of("{\"City\": \"Perth\", \"Zip_code\": 6000, \"Rate\": 1.50}", "P{City=Perth, Zip_code=6000, "
                                                                               + "Rate=1.50}"),
            // A list of objects: a Data per item by position, the decided example.
            List.of("[{\"MethodType\":6,\"Default\":true},{\"MethodType\":7,\"Default\":false}]",
                    "P{1{MethodType=6, Default=true}, 2{MethodType=7, Default=false}}"),
            // Name/value items: a Data per item named by its name.
            List.of("[{\"key\":\"UserType\",\"value\":\"Member\"},{\"key\":\"Dept\",\"value\":\"IT\"}]",
                    "P{UserType=Member, Dept=IT}"),
            // The name key is the one whose values are names: here the second.
            List.of("[{\"v\":\"on\",\"n\":\"Mode\"},{\"v\":\"on\",\"n\":\"Sync\"}]", "P{Mode=on, Sync=on}"),
            // Names that are codes or numbers, or a list of one pair: by position.
            List.of("[{\"k\":\"1\",\"v\":\"a\"},{\"k\":\"2\",\"v\":\"b\"}]", "P{1{k=1, v=a}, 2{k=2, v=b}}"),
            List.of("[{\"key\":\"UserType\",\"value\":\"Member\"}]", "P{1{key=UserType, value=Member}}"),
            // Mixed types in one list: each by its own shape, by position (an empty one keeping its number).
            List.of("[1, {\"a\": \"x\"}, null, \"y\", [2, 3]]", "P{1=1, 2{a=x}, 4=y, 5{1=2, 2=3}}"),
            // Deeper than the cap: below the third level its JSON text, as xml-to-json writes it.
            List.of("{\"a\": {\"b\": {\"c\": {\"d\": \"x/y\", \"e\": [1, 2.50]}}}}",
                    "P{a{b{c={\"d\":\"x\\/y\",\"e\":[1,2.5]}}}}"),
            List.of("[[[[1]]]]", "P{1{1{1=[1]}}}"),
            // Not JSON: its text, no failure.
            List.of("[{\"a\": 1", "P=[{\"a\": 1"),
            List.of("{not json}", "P={not json}"),
            List.of("\"unterminated", "P=\"unterminated"),
            // Encoded twice: read to the fixed point, and a JSON string holding broken JSON its text.
            List.of("\"[{\\\"MethodType\\\":6,\\\"Default\\\":true}]\"", "P{1{MethodType=6, Default=true}}"),
            // Encoded three times: a JSON string holding a JSON string is read once, as mcp:json-to-xml reads it.
            List.of("\"\\\"[\\\\\\\"a\\\\\\\",\\\\\\\"b\\\\\\\"]\\\"\"", "P=\"[\\\"a\\\",\\\"b\\\"]\""),
            // A JSON string holding JSON that doesn't parse: no value on its side, as before.
            List.of("\"[broken\"", ""),
            // Keys starting with _ (dropped by Stroom's Elasticsearch indexing): their leading underscores dropped,
            // numbered where that makes another key's name, underscores only "unnamed" (decided 2026-12-02).
            List.of("{\"_type\": \"a\", \"type\": \"b\", \"__\": \"c\", \"_\": \"d\"}",
                    "P{type_2=a, type=b, unnamed=c, unnamed_2=d}"),
            List.of("{\"_a\": {\"_b\": \"x\"}}", "P{a{b=x}}"),
            List.of("[{\"key\":\"_Mode\",\"value\":\"on\"},{\"key\":\"Mode\",\"value\":\"off\"}]",
                    "P{Mode_2=on, Mode=off}"));

    @Test
    void eachShapeIsWrittenAsDecidedAndAsTheToolsSeeIt() {
        final List<String> values = AS_TEXT.stream().map(List::getFirst).toList();
        final List<String> expected = AS_TEXT.stream().map(List::getLast).toList();

        final List<List<String>> written = writtenAsText(values);
        for (int i = 0; i < values.size(); i++) {
            final String value = values.get(i);
            assertThat(written.get(i)).as(value).isEqualTo(expected.get(i).isEmpty()
                    ? List.of()
                    : List.of(expected.get(i)));
            assertThat(view(value, false)).as(value).isEqualTo(written.get(i));
        }
    }

    @Test
    void theToolsSayWhichValuesAreCutAtTheCap() {
        assertThat(ChangeData.cut(new ChangeData.Side(P, "{\"a\": {\"b\": {\"c\": {\"d\": 1}}}}", false))).isTrue();
        assertThat(ChangeData.cut(new ChangeData.Side(P, "{\"a\": {\"b\": {\"c\": 1}}}", false))).isFalse();
        assertThat(ChangeData.cut(new ChangeData.Side(P, "[{\"MethodType\":6}]", false))).isFalse();
        assertThat(ChangeData.cut(new ChangeData.Side(P, "not json", false))).isFalse();
    }

    @Test
    void aValueAsParsedIsWrittenByTheSameShapes() {
        // Stroom's JSON parser's arrays and objects (not text): the same, but below the cap its values joined
        // (xml-to-json reads only json-to-xml's).
        final List<Object> values = List.of(List.of("a", "b"), List.of("only"),
                map("City", "Perth", "Tags", List.of("x", "y")),
                List.of(map("key", "UserType", "value", "Member"), map("key", "Dept", "value", "IT")),
                map("a", map("b", map("c", map("d", "x", "e", "y")))), List.of());
        final List<String> expected = List.of("P{1=a, 2=b}", "P=only", "P{City=Perth, Tags{1=x, 2=y}}",
                "P{UserType=Member, Dept=IT}", "P{a{b{c=x, y}}}", "");

        final List<List<String>> written = written(values, false);
        for (int i = 0; i < values.size(); i++) {
            assertThat(written.get(i)).as(String.valueOf(values.get(i))).isEqualTo(expected.get(i).isEmpty()
                    ? List.of()
                    : List.of(expected.get(i)));
            assertThat(ChangeData.written(P, values.get(i)).map(ChangeData.Node::render).stream().toList())
                    .isEqualTo(written.get(i));
        }
    }

    @Test
    void aListHeldAsJsonTextIsWrittenTheSame() {
        // The list in JSON a field holds as text (json_fields), its values text or parsed with it.
        final List<Object> values = new ArrayList<>(List.of("[\"false\"]", "[{\"MethodType\":6,\"Default\":true},"
                                                                           + "{\"MethodType\":7,\"Default\":false}]",
                "{\"a\": {\"b\": {\"c\": {\"d\": \"x/y\"}}}}"));
        values.add(List.of(map("MethodType", 6, "Default", true), map("MethodType", 7, "Default", false)));
        values.add(map("a", map("b", map("c", map("d", "x/y")))));

        final List<List<String>> written = written(values, true);

        assertThat(written).containsExactly(List.of("P=false"),
                List.of("P{1{MethodType=6, Default=true}, 2{MethodType=7, Default=false}}"),
                List.of("P{a{b{c={\"d\":\"x\\/y\"}}}}"),
                List.of("P{1{MethodType=6, Default=true}, 2{MethodType=7, Default=false}}"),
                List.of("P{a{b{c={\"d\":\"x\\/y\"}}}}"));
        for (int i = 0; i < values.size(); i++) {
            assertThat(ChangeData.written(P, values.get(i), true).map(ChangeData.Node::render).stream().toList())
                    .as(String.valueOf(values.get(i))).isEqualTo(written.get(i));
        }
    }

    @Test
    void anXmlListsJsonTextValuesAreWrittenTheSame() {
        // An XML input's old/new list, its values JSON text in attributes: the same shapes (ListItems).
        final Map<String, Object> change = map("list", "Props/Prop", "name_key", "@Name", "old_key", "@Old",
                "new_key", "@New");
        final Map<String, Object> mapping = map("input", "xml", "root", "Records", "record", "Rec",
                "common", List.of(map("path", "EventTime/TimeCreated", "field", "time"),
                        map("path", "EventSource/System/Name", "value", "S"),
                        map("path", "EventSource/System/Environment", "value", "E"),
                        map("path", "EventSource/Generator", "value", "G"),
                        map("path", "EventSource/Device/HostName", "value", "h")),
                "events", List.of(rule("update", List.of(), List.of(
                        map("path", "EventDetail/TypeId", "value", "Update"),
                        map("path", "EventDetail/Update/Before/Object/Data", "change", change),
                        map("path", "EventDetail/Update/After/Object/Data", "change", change)))));
        final XsltGenerator.Generated result = XsltGenerator.generate(TranslationMapping.fromJson(mapping), SCHEMA,
                "4.1.0");
        assertThat(result.ok()).as(String.valueOf(result.problems())).isTrue();
        final String value = "[{\"MethodType\":6,\"Default\":true},{\"MethodType\":7,\"Default\":false}]";

        final XmlElement events = transform(result.xslt(), "<Records><Rec><time>2026-09-28T10:00:00.000Z</time>"
                                                           + "<Props><Prop Name=\"StrongAuthenticationMethod\" "
                                                           + "Old=\"[]\" New=\"" + escaped(value) + "\"/><Prop "
                                                           + "Name=\"AccountEnabled\" Old=\"[true]\" "
                                                           + "New=\"[false]\"/></Props></Rec></Records>");

        assertThat(invalid(events, XSD)).isEmpty();
        final XmlElement update = find(children(events, "Event").getFirst(), "EventDetail/Update");
        // Before written: its items have no text of their own (2026-12-02: never written before).
        assertThat(find(update, "Before/Object")).isNotNull();
        assertThat(TestListChange.dataTrees(find(update, "Before/Object"))).containsExactly("AccountEnabled=true");
        assertThat(TestListChange.dataTrees(find(update, "After/Object"))).containsExactly(
                "StrongAuthenticationMethod{1{MethodType=6, Default=true}, 2{MethodType=7, Default=false}}",
                "AccountEnabled=false")
                .containsExactlyElementsOf(List.of(view(value, false).getFirst().replace(P,
                        "StrongAuthenticationMethod"), "AccountEnabled=false"));
    }

    @Test
    void theSideValuesAreFoundWhereverTheRecordHoldsThem() {
        final Map<String, Object> record = new LinkedHashMap<>();
        record.put("Id", "1");
        record.put("TargetResources", ToolJson.dumps(ToolJson.dumps(List.of(map("id", "u1", "modifiedProperties",
                List.of(map("displayName", "StrongAuthenticationMethod", "oldValue", "[]", "newValue",
                        "[{\"MethodType\":6}]")))))));
        final List<ChangeData.Side> found = new ArrayList<>();

        ChangeData.sideValues(record, "displayName", "newValue", found);

        assertThat(found).containsExactly(new ChangeData.Side("StrongAuthenticationMethod", "[{\"MethodType\":6}]",
                true));
    }

    // ---------------------------------------------------------------------------------------------------------------

    private static List<String> view(final Object value, final boolean held) {
        final Optional<ChangeData.Node> node = ChangeData.written(P, value, held);
        return node.map(ChangeData.Node::render).stream().toList();
    }

    // Each value (JSON text) the new value of a property of its own record's list, written by the generated XSLT.
    private static List<List<String>> writtenAsText(final List<String> values) {
        return written(new ArrayList<>(values), false);
    }

    // Each value the new value of a property of its own record's list: text written as a string, anything else as
    // Stroom's JSON parser writes it; or, held, the list as JSON text a field holds.
    private static List<List<String>> written(final List<Object> values, final boolean held) {
        final Map<String, Object> change = map("list", "Props", "name_key", "Name", "old_key", "OldValue",
                "new_key", "NewValue");
        final List<Object> fields = List.of(map("path", "EventDetail/TypeId", "value", "Update"),
                map("path", "EventDetail/Update/After/Object/Data", "change", change));
        final TranslationMapping mapping = mapping(with("input", "json", "json_fields", held
                        ? List.of("Props")
                        : List.of(), "common", BASE.subList(0, 5),
                "events", List.of(rule("update", List.of(), fields))));
        final XsltGenerator.Generated result = XsltGenerator.generate(mapping, SCHEMA, "4.1.0");
        assertThat(result.ok()).as(String.valueOf(result.problems())).isTrue();
        final StringBuilder records = new StringBuilder("<array xmlns=\"http://www.w3.org/2013/XSL/json\">");
        for (final Object value : values) {
            records.append("<map><string key=\"time\">2026-09-28T10:00:00.000Z</string><string key=\"host\">h"
                           + "</string>");
            final Map<String, Object> item = map("Name", P, "OldValue", null, "NewValue", value);
            if (held) {
                records.append("<string key=\"Props\">").append(escaped(ToolJson.dumps(List.of(item))))
                        .append("</string>");
            } else {
                records.append("<array key=\"Props\">");
                stroomJson(null, item, records);
                records.append("</array>");
            }
            records.append("</map>");
        }
        records.append("</array>");

        final XmlElement events = transform(result.xslt(), records.toString());
        assertThat(invalid(events, XSD)).isEmpty();
        return children(events, "Event").stream()
                .map(event -> find(event, "EventDetail/Update/After/Object"))
                .map(TestListChange::dataTrees)
                .toList();
    }

    // A value as Stroom's JSON parser writes it.
    private static void stroomJson(final String key, final Object value, final StringBuilder out) {
        final String keyed = key == null
                ? ""
                : " key=\"" + escaped(key) + "\"";
        switch (value) {
            case null -> out.append("<null").append(keyed).append("/>");
            case final Map<?, ?> map -> {
                out.append("<map").append(keyed).append(">");
                map.forEach((inner, innerValue) -> stroomJson(String.valueOf(inner), innerValue, out));
                out.append("</map>");
            }
            case final List<?> list -> {
                out.append("<array").append(keyed).append(">");
                list.forEach(inner -> stroomJson(null, inner, out));
                out.append("</array>");
            }
            case final Number number -> out.append("<number").append(keyed).append(">").append(number)
                    .append("</number>");
            case final Boolean bool -> out.append("<boolean").append(keyed).append(">").append(bool)
                    .append("</boolean>");
            default -> out.append("<string").append(keyed).append(">").append(escaped(String.valueOf(value)))
                    .append("</string>");
        }
    }

    private static String escaped(final String text) {
        return text.replace("&", "&amp;").replace("<", "&lt;").replace(">", "&gt;").replace("\"", "&quot;");
    }

    private static Map<String, Object> map(final Object... keysAndValues) {
        final Map<String, Object> out = new LinkedHashMap<>();
        for (int i = 0; i + 1 < keysAndValues.length; i += 2) {
            out.put(String.valueOf(keysAndValues[i]), keysAndValues[i + 1]);
        }
        return out;
    }
}

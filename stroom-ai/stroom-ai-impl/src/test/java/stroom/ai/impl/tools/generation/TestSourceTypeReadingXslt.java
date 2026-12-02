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

import stroom.ai.impl.tools.sample.RecordSplitter;
import stroom.ai.impl.tools.sample.SourceTypeReading;
import stroom.ai.impl.tools.sample.SourceTypeRows;

import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import static org.assertj.core.api.Assertions.assertThat;

/// A source type group over XML records reads each record's source type field as the survey names and reads it
/// ([RecordSplitter]'s XML records: a leaf by its local name, an attribute as `Element@name`, the last in document
/// order), wherever it sits below the record. Found in eval 137 (2026-12-02): the survey and the registry took
/// Windows events' `Channel` (under `System`), the group's XSLT read `$record/Channel`, and every record was passed
/// over as of no source type.
class TestSourceTypeReadingXslt extends XsltRuns {

    private static final String COMMON_HREF = "uuid='c0000000-0000-0000-0000-000000000003', name='Xml common'";
    private static final String HELPERS_HREF = "uuid='c0000000-0000-0000-0000-000000000004', name='Xml helpers'";
    private static final Pattern FUNCTION = Pattern.compile("name=\"(mcp:[\\w-]*source[_-]type)\"");
    private static final Pattern VALUE_FUNCTION = Pattern.compile("name=\"(mcp:[\\w-]*source[_-]type[_-]value)\"");
    private static final String NAMESPACE = "http://schemas.microsoft.com/win/2004/08/events/event";

    // Records in a default namespace, as Windows writes them: the field nested, repeated under another parent with
    // another value (the last read), blank, missing, a parent holding elements (no value), and attributes plain and
    // namespaced.
    private static final List<String> RECORDS = List.of(
            event("security", "<System><Provider Name=\"Microsoft-Windows-Security-Auditing\"/><EventID>4624</EventID>"
                              + "<Channel>Security</Channel></System>"),
            event("sysmon", "<System><Provider Name=\"Microsoft-Windows-Sysmon\"/><EventID>1</EventID>"
                            + "<Channel>Microsoft-Windows-Sysmon/Operational</Channel></System>"),
            event("rendered", "<System><Provider Name=\"P\"/><EventID>4663</EventID><Channel>Security</Channel>"
                              + "</System><RenderingInfo><Channel> Rendered </Channel></RenderingInfo>"),
            event("blank-later", "<System><Provider Name=\"P\"/><EventID>2</EventID><Channel>Kept</Channel></System>"
                                 + "<RenderingInfo><Channel>  </Channel></RenderingInfo>"),
            event("missing", "<System><Provider Name=\"\"/><EventID>3</EventID></System>"),
            event("parent", "<System><EventID>4</EventID><Channel><Name>x</Name></Channel></System>"),
            event("nil", "<System><EventID>5</EventID><Channel>N/A</Channel></System>"),
            "<Event xmlns=\"" + NAMESPACE + "\" xmlns:w=\"urn:w\" id=\"namespaced\"><System w:Source=\"Wef\">"
            + "<EventID>6</EventID><Channel>Forwarded</Channel></System></Event>");

    @ParameterizedTest
    @ValueSource(strings = {"Channel", "EventID", "Provider@Name", "System@{urn:w}Source", "Channel | EventID"})
    void aGroupReadsEachXmlRecordsSourceTypeAsTheSurveyDoes(final String spec) {
        final String text = String.join("\n", RECORDS);
        final List<Map<String, Object>> parsed = RecordSplitter.split(text, RECORDS.size(), false).parsed();
        assertThat(parsed).hasSize(RECORDS.size());
        final SourceTypeReading reading = SourceTypeReading.of(spec);
        final List<String> tools = parsed.stream().map(reading::valueOf).toList();
        final List<SourceTypeModule.Row> rows = new ArrayList<>();
        new LinkedHashSet<>(tools).stream().filter(value -> value != null)
                .forEach(value -> rows.add(new SourceTypeModule.Row("type " + value, SourceTypeRows.VALUE, value)));
        rows.add(SourceTypeModule.Row.of(SourceTypeRows.noValue()));
        final List<SourceTypeRows.Row> toolRows = rows.stream().map(SourceTypeModule.Row::toolRow).toList();

        final List<String[]> xslt = classify(spec, rows, "<Events>" + text + "</Events>");

        assertThat(xslt).hasSize(RECORDS.size());
        for (int i = 0; i < RECORDS.size(); i++) {
            final String expectedValue = tools.get(i) == null
                    ? ""
                    : tools.get(i);
            final String expectedType = SourceTypeRows.first(toolRows, tools.get(i)).map(SourceTypeRows.Row::name)
                    .orElse("");
            assertThat(xslt.get(i)).as("record %s by %s", i, spec).containsExactly(expectedValue, expectedType);
        }
        // Not a parity of nothing: the survey read a value from some record.
        assertThat(tools).anySatisfy(value -> assertThat(value).isNotNull());
    }

    // Each record's source type value and source type as the group's XSLT gives them, run through Saxon.
    private static List<String[]> classify(final String spec,
                                           final List<SourceTypeModule.Row> rows,
                                           final String records) {
        final TranslationMapping common = mapping("""
                {"input": "xml_fragments", "record": "Event", "xml_namespace": "%s",
                 "common": [{"path": "EventTime/TimeCreated", "xpath": "System/TimeCreated/@SystemTime",
                             "time_format": "yyyy-MM-dd'T'HH:mm:ss.SSSX"},
                            {"path": "EventSource/System/Name", "value": "Xml"},
                            {"path": "EventSource/Device/HostName", "field": "System/Computer"},
                            {"path": "EventSource/System/Environment", "value": "Prod"}],
                 "events": [{"name": "common"}],
                 "module": {"kind": "common", "name": "Xml", "mode": "xml_common", "helpers": "%s"}}"""
                .formatted(NAMESPACE, HELPERS_HREF));
        final XsltGenerator.Generated commonXslt = XsltGenerator.generate(common, SCHEMA, "4.1.0");
        assertThat(commonXslt.problems()).isEmpty();
        final List<String> types = rows.stream().map(SourceTypeModule.Row::name).toList();
        final TranslationMapping group = mapping("""
                {"input": "xml_fragments", "record": "Event", "xml_namespace": "%s",
                 "common": [{"path": "EventSource/Generator", "value": "Xml"}],
                 "events": [{"name": "record", "allow_unknown": "a test",
                             "fields": [{"path": "EventDetail/TypeId", "field": "System/EventID"},
                                        {"path": "EventDetail/Unknown/Data", "data_name": "EventID",
                                         "field": "System/EventID"}]}]}"""
                .formatted(NAMESPACE)).withModule(new SourceTypeModule(SourceTypeModule.GROUP, "Xml all", "xml_all",
                types, COMMON_HREF, null, SourceTypeModule.commonParts(common), null, spec, rows));
        final XsltGenerator.Generated generated = XsltGenerator.generate(group, SCHEMA, "4.1.0");
        assertThat(generated.problems()).as("problems: %s", generated.problems()).isEmpty();
        final String type = found(FUNCTION, generated.xslt());
        final String value = found(VALUE_FUNCTION, generated.xslt());
        final String code = generated.xslt().replace("</xsl:stylesheet>",
                "<xsl:template match=\"/\" priority=\"100\"><types><xsl:for-each select=\"*/*\"><t value=\"{"
                + value + "(.)}\" type=\"{" + type + "(.)}\"/></xsl:for-each></types></xsl:template>"
                + "</xsl:stylesheet>");
        final Map<String, String> imports = new LinkedHashMap<>();
        imports.put(COMMON_HREF, commonXslt.xslt());
        imports.put(HELPERS_HREF, HelpersXslt.generate());
        final XmlElement out = transform(code, records, imports, new ArrayList<>());
        return children(out, "t").stream().map(t -> new String[]{t.get("value"), t.get("type")}).toList();
    }

    private static TranslationMapping mapping(final String json) {
        return TranslationMapping.fromJson(json(json));
    }

    private static String found(final Pattern pattern, final String xslt) {
        final Matcher matcher = pattern.matcher(xslt);
        assertThat(matcher.find()).as("%s in the group's XSLT", pattern).isTrue();
        return matcher.group(1);
    }

    private static String event(final String id, final String body) {
        return "<Event xmlns=\"" + NAMESPACE + "\" id=\"" + id + "\">" + body + "</Event>";
    }
}

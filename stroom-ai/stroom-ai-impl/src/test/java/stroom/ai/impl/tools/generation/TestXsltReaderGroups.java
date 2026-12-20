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

import stroom.ai.impl.tools.validation.XsltVersionHistory;

import org.junit.jupiter.api.Test;

import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import static org.assertj.core.api.Assertions.assertThat;

/// Reading a group's loop back (`rebuild_mapping`): each item source (split, array, zip), nested groups, Data groups,
/// fields reading the record or an outer item, the mapping lost or kept; and loops the generator doesn't write, said
/// as not read.
class TestXsltReaderGroups extends XsltRuns {

    private static final String SPLIT_RECORDS = """
            <records xmlns="records:2">
            <record><data name="time" value="2026-09-28T10:00:00.000Z"/><data name="sender" value="jane"/>\
            <data name="domain" value="CORP"/><data name="first_recipient" value="john"/>\
            <data name="recipients" value="john@mail.com,,jack@gmail.com, "/></record>
            <record><data name="time" value="2026-09-28T10:01:00.000Z"/><data name="sender" value="jill"/></record>
            </records>""";
    private static final String ZIP_RECORDS = """
            <records xmlns="records:2">
            <record><data name="time" value="2026-09-28T10:00:00.000Z"/><data name="sender" value="jane"/>\
            <data name="recipients" value="john,jack"/><data name="statuses" value="sent, bounced"/></record>
            <record><data name="time" value="2026-09-28T10:01:00.000Z"/><data name="sender" value="jane"/>\
            <data name="recipients" value="john,jack,jill"/><data name="statuses" value="sent,bounced"/></record>
            </records>""";
    private static final String JSON_RECORDS = """
            <array xmlns="http://www.w3.org/2013/XSL/json"><map>
            <string key="time">2026-09-28T10:00:00.000Z</string><string key="host">h</string>\
            <string key="sender">jane</string>
            <array key="recipients">\
            <map><string key="id">john</string><map key="address"><string key="domain">mail.com</string></map>\
            <string key="domain">mail.com</string><string key="aliases">js; jsmith ;</string></map>\
            <map><string key="id">jack</string><string key="domain">gmail.com</string></map>\
            </array></map><map>
            <string key="time">2026-09-28T10:01:00.000Z</string><string key="host">h</string>\
            <string key="sender">jane</string>
            <map key="recipients"><string key="id">solo</string></map></map></array>""";

    @Test
    void aSplitGroupIsReadBackAsTheGroupThatWroteIt() {
        // A Data group of each recipient, its Data the piece itself transformed; a User group of each, one field
        // reading the record.
        final TranslationMapping mapping = sendMapping("data_splitter", entry("""
                {"path": "EventDetail/Send/Destination/User", "for_each": {"split": "recipients", "on": ","},
                 "as": "recipient",
                 "fields": [{"path": "Id", "item": true, "transform": "strip_domain"},
                            {"path": "Domain", "field": "domain", "scope": "record"}]}"""), entry("""
                {"path": "EventDetail/Send/Data", "data_name": "recipient",
                 "for_each": {"split": "recipients", "on": ","},
                 "fields": [{"path": "Data", "data_name": "id", "item": true, "transform": "strip_domain"},
                            {"path": "Data", "data_name": "domain", "item": true, "transform": "domain"}]}"""));

        assertRoundTrip(mapping, SPLIT_RECORDS);
    }

    @Test
    void aDataGroupInANamedDataIsReadBackAsTheGroupThatWroteIt() {
        // A Data group written in a named Data (data_parent): that Data once, the group's Data per item inside it.
        final TranslationMapping mapping = sendMapping("json", entry("""
                {"path": "EventDetail/Send/Destination/User/Id", "field": "sender"}"""), entry("""
                {"path": "EventDetail/Send/Data", "data_parent": "recipients", "data_name": "recipient",
                 "for_each": {"array": "recipients"}, "as": "recipient",
                 "fields": [{"path": "Data", "data_name": "id", "field": "id"},
                            {"path": "Data", "data_name": "domain", "field": "domain"}]}"""));

        assertRoundTrip(mapping, JSON_RECORDS);
    }

    @Test
    void anXsltTrimmedByReplaceAsSavedBeforeIsReadBackAlike() {
        // Before 2026-12-08 a time's value and a split's pieces were trimmed by replace(v, '^\\s+|\\s+$', ''):
        // XSLTs saved then read back as the generator's own.
        final TranslationMapping mapping = sendMapping("data_splitter", entry("""
                {"path": "EventDetail/Send/Destination/User", "for_each": {"split": "recipients", "on": ","},
                 "as": "recipient", "fields": [{"path": "Id", "item": true}]}"""), entry("""
                {"path": "EventDetail/Send/Data", "data_name": "sent", "field": "time",
                 "time_format": "yyyy-MM-dd'T'HH:mm:ss", "timezone": "UTC"}"""), entry("""
                {"path": "EventDetail/Send/Data", "data_name": "epoch", "field": "time", "time_format": "epoch_s"}"""));
        final String code = codeOf(mapping);
        final Matcher trim = Pattern.compile("\\(let \\$v := (.+?) return if \\(normalize-space\\(\\$v\\) = ''\\) "
                                             + "then '' else replace\\(\\$v, '[^']*', '\\$1', 's'\\)\\)")
                .matcher(code);
        final String saved = trim.replaceAll(m -> Matcher.quoteReplacement("replace(" + m.group(1)
                                                                           + ", '^\\s+|\\s+$', '')"));
        assertThat(saved).contains("format-date(replace(", "decimal(replace(", "! replace(., '^\\s+|\\s+$', '')");

        final RebuiltMapping before = XsltReader.rebuild(saved, null, null);
        final RebuiltMapping now = XsltReader.rebuild(code, null, null);

        assertThat(before.problems()).as("%s", before.summary()).isEmpty();
        assertThat(groups(before.mapping())).isEqualTo(groups(mapping));
        assertThat(normalise(codeOf(before.mapping()))).isEqualTo(normalise(codeOf(now.mapping())));
        assertThat(events(saved, SPLIT_RECORDS)).isEqualTo(events(code, SPLIT_RECORDS));
    }

    @Test
    void anArrayGroupWithAGroupInsideItIsReadBackNestedAsWritten() {
        // Each recipient object a User (a key of it, and a key of an object inside it, transformed), and each of its
        // aliases (a split of a key of the recipient) a Data group inside it, reading the alias and the recipient.
        final TranslationMapping mapping = sendMapping("json", entry("""
                {"path": "EventDetail/Send/Destination/User", "for_each": {"array": "recipients"}, "as": "recipient",
                 "fields": [{"path": "Id", "field": "id"},
                            {"path": "Domain", "field": "address.domain", "transform": "upper"},
                            {"path": "Data", "data_name": "alias", "for_each": {"split": "aliases", "on": ";"},
                             "as": "alias",
                             "fields": [{"path": "Data", "data_name": "name", "item": true},
                                        {"path": "Data", "data_name": "domain", "item": "recipient",
                                         "field": "domain"},
                                        {"path": "Data", "data_name": "sender", "field": "sender",
                                         "scope": "record"}]}]}"""));

        assertRoundTrip(mapping, JSON_RECORDS);
    }

    @Test
    void aZipGroupIsReadBackWithItsListsByName() {
        // Lists paired by position, each read by its name, and a field of the record; the zip's check of the lists'
        // lengths stands before the Event.
        final TranslationMapping mapping = sendMapping("data_splitter", entry("""
                {"path": "EventDetail/Send/Destination/User", "as": "pair",
                 "for_each": {"zip": {"address": "recipients", "status": "statuses"}, "on": ","},
                 "fields": [{"path": "Id", "field": "address", "transform": "lower"},
                            {"path": "Data", "data_name": "status", "field": "status"},
                            {"path": "Data", "data_name": "sender", "field": "sender", "scope": "record"}]}"""));

        assertRoundTrip(mapping, ZIP_RECORDS);
    }

    @Test
    void anXmlArrayGroupIsReadBackWithItsKeys() {
        final List<Object> fields = List.of(
                entry("""
                        {"path": "EventDetail/TypeId", "value": "Send"}"""),
                entry("""
                        {"path": "EventDetail/Send/Source/User/Id", "field": "From"}"""),
                entry("""
                        {"path": "EventDetail/Send/Destination/User", "for_each": {"array": "To/Address"},
                         "fields": [{"path": "Id", "field": "@user"},
                                    {"path": "Domain", "field": "@host", "transform": "lower"}]}"""));
        final List<Map<String, Object>> common = json("""
                [{"path": "EventTime/TimeCreated", "field": "Time"},
                 {"path": "EventSource/System/Name", "value": "Mail"},
                 {"path": "EventSource/System/Environment", "value": "Dev"},
                 {"path": "EventSource/Generator", "value": "mta"},
                 {"path": "EventSource/Device/HostName", "value": "mx1"}]""");
        final TranslationMapping mapping = mapping(with("input", "xml", "root", "Mails", "record", "Mail",
                "common", common, "events", List.of(rule("send", List.of(), fields))));

        assertRoundTrip(mapping, """
                <Mails><Mail><Time>2026-09-28T10:00:00.000Z</Time><From>jane</From>
                <To><Address user="john" host="Mail.com"/><Address user="jack" host="GMail.com"/></To></Mail>\
                </Mails>""");
    }

    @Test
    void groupsNestedAsDeepAsAMappingMayAreReadBackToTheLast() {
        // MAX_DEPTH groups, each a Data group of the objects of a key of the item around it.
        Map<String, Object> inner = entry("""
                {"path": "Data", "data_name": "leaf", "field": "name"}""");
        for (int depth = FieldGroup.MAX_DEPTH; depth >= 1; depth--) {
            final Map<String, Object> group = entry("""
                    {"path": "Data", "for_each": {"array": "kids"}}""");
            // Item names the generator's variable naming keeps as they are (level1 would be level_1).
            final String name = "level" + (char) ('a' + depth - 1);
            group.put("data_name", name);
            group.put("as", name);
            group.put("fields", List.of(entry("""
                    {"path": "Data", "data_name": "name", "field": "name"}"""), inner));
            inner = group;
        }
        inner.put("path", "EventDetail/Send/Data");
        inner.put("for_each", entry("""
                {"array": "items"}"""));
        final TranslationMapping mapping = sendMapping("json", entry("""
                {"path": "EventDetail/Send/Destination/User/Id", "field": "sender"}"""), inner);
        final StringBuilder records = new StringBuilder("<array xmlns=\"http://www.w3.org/2013/XSL/json\"><map>"
                                                        + "<string key=\"time\">t</string><string key=\"host\">h"
                                                        + "</string><string key=\"sender\">jane</string>"
                                                        + "<array key=\"items\">");
        final StringBuilder close = new StringBuilder();
        for (int depth = 1; depth <= FieldGroup.MAX_DEPTH; depth++) {
            records.append("<map><string key=\"name\">n").append(depth).append("</string><array key=\"kids\">");
            close.insert(0, "</array></map>");
        }
        records.append(close).append("</array></map></array>");

        final RebuiltMapping lost = assertRoundTrip(mapping, records.toString());
        assertThat(groupDepth(lost.mapping().events().getFirst().fields())).isEqualTo(FieldGroup.MAX_DEPTH);
    }

    @Test
    void aHandEditInsideAGroupIsReadIntoTheGroup() {
        final TranslationMapping mapping = sendMapping("data_splitter", entry("""
                {"path": "EventDetail/Send/Destination/User", "for_each": {"split": "recipients", "on": ","},
                 "as": "recipient", "fields": [{"path": "Id", "item": true, "transform": "strip_domain"}]}"""));
        final String code = codeOf(mapping);
        final String strip = "replace(replace(($recipient)[normalize-space(.)][1], '^[^\\\\]*\\\\', ''), '@.*$', '')";
        assertThat(code).contains(strip);
        // The Id made upper case by hand.
        final String edited = code.replace(strip, "upper-case(($recipient)[normalize-space(.)][1])");

        final RebuiltMapping rebuilt = XsltReader.rebuild(edited, mapping, code);

        assertThat(rebuilt.problems()).as("%s", rebuilt.summary()).isEmpty();
        assertThat(rebuilt.added()).containsExactly("rule send: EventDetail/Send/Destination/User");
        assertThat(group(rebuilt.mapping()).group().fields()).singleElement()
                .satisfies(field -> {
                    assertThat(field.transform()).isEqualTo("upper");
                    assertThat(field.item()).isEmpty();
                    assertThat(field.field()).isNull();
                });
        assertThat(normalise(codeOf(rebuilt.mapping()))).isEqualTo(normalise(edited));
    }

    @Test
    void aHandWrittenLoopIsSaidNotToBeReadAndNoGroupIsMadeOfIt() {
        final TranslationMapping mapping = sendMapping("data_splitter", entry("""
                {"path": "EventDetail/Send/Destination/User/Id", "field": "first_recipient"}"""));
        final String code = codeOf(mapping);
        // A loop written by hand: no variable holding its item, as no generated loop of a group is, and a Data
        // named by its value, as no repeated entry's is.
        final String loop = "<xsl:for-each select=\"tokenize(data[@name='recipients']/@value, ',')\"><Data "
                            + "Name=\"{.}\" Value=\"recipient\"/></xsl:for-each>";
        final String edited = once(code, "</Send>", loop + "</Send>");
        assertThat(edited).isNotEqualTo(code);

        // As an earlier generator wrote repeat there: kept so, it no longer generates.
        final TranslationMapping earlier = sendMapping("data_splitter", entry("""
                {"path": "EventDetail/Send/Destination/User/Id", "field": "first_recipient"}"""), entry("""
                {"path": "EventDetail/Send/Payload/Email/From/EmailAddress", "repeat": true,
                 "xpath": "tokenize(data[@name='recipients']/@value, ',')"}"""));
        final XsltGenerator.Generated refused = XsltGenerator.generate(earlier, SCHEMA, "4.1.0");
        assertThat(refused.ok()).isFalse();

        final RebuiltMapping lost = XsltReader.rebuild(edited, null, null);
        final RebuiltMapping kept = XsltReader.rebuild(edited, mapping, code);
        final RebuiltMapping keptEarlier = XsltReader.rebuild(edited, earlier, refused.xslt());

        for (final RebuiltMapping rebuilt : List.of(lost, kept, keptEarlier)) {
            assertThat(rebuilt.problems()).anySatisfy(problem -> assertThat(problem)
                    .contains("EventDetail/Send/Data repeats (xsl:for-each)", "not other loops (one written by hand",
                            "for_each, as and fields"));
        }
    }

    @Test
    void aHandWrittenLoopOfAnElementAboveTheValueIsReadAsAGroupOnThatElement() {
        // One Email per address, each with its From/EmailAddress: Email repeats in Payload, From doesn't in Email, so
        // repeat on the EmailAddress is refused (a for_each on the Email suggested); the loop is that group.
        final TranslationMapping mapping = sendMapping("data_splitter", entry("""
                {"path": "EventDetail/Send/Destination/User/Id", "field": "first_recipient"}"""));
        final String code = codeOf(mapping);
        final String loop = "<Payload><xsl:for-each select=\"tokenize(data[@name='recipients']/@value, ',')\">"
                            + "<Email><From><EmailAddress><xsl:value-of select=\".\"/></EmailAddress></From>"
                            + "</Email></xsl:for-each></Payload>";
        final String edited = once(code, "</Send>", loop + "</Send>");
        assertThat(edited).isNotEqualTo(code);
        final String records = """
                <records xmlns="records:2">
                <record><data name="time" value="2026-09-28T10:00:00.000Z"/><data name="sender" value="jane"/>\
                <data name="first_recipient" value="john"/><data name="recipients" value="a@x.org,b@y.org"/></record>
                <record><data name="time" value="2026-09-28T10:01:00.000Z"/><data name="sender" value="jill"/>\
                <data name="first_recipient" value="jack"/><data name="recipients" value="c@z.org"/></record>
                </records>""";
        assertThat(invalid(transform(edited, records), XSD)).isEmpty();

        // As an earlier generator wrote repeat there: kept so, it no longer generates.
        final TranslationMapping earlier = sendMapping("data_splitter", entry("""
                {"path": "EventDetail/Send/Destination/User/Id", "field": "first_recipient"}"""), entry("""
                {"path": "EventDetail/Send/Payload/Email/From/EmailAddress", "repeat": true,
                 "xpath": "tokenize(data[@name='recipients']/@value, ',')"}"""));
        final XsltGenerator.Generated refused = XsltGenerator.generate(earlier, SCHEMA, "4.1.0");
        assertThat(refused.ok()).isFalse();

        final RebuiltMapping lost = XsltReader.rebuild(edited, null, null);
        final RebuiltMapping kept = XsltReader.rebuild(edited, mapping, code);
        final RebuiltMapping keptEarlier = XsltReader.rebuild(edited, earlier, refused.xslt());

        for (final RebuiltMapping rebuilt : List.of(lost, kept, keptEarlier)) {
            assertThat(rebuilt.problems()).as("%s", rebuilt.summary()).isEmpty();
            assertThat(rebuilt.notes()).anySatisfy(note -> assertThat(note)
                    .contains("EventDetail/Send/Payload/Email", "a loop written by hand", "for_each group"));
            final FieldMapping group = group(rebuilt.mapping());
            assertThat(group.toJson(DumpMode.COMPACT)).isEqualTo(entry("""
                    {"path": "EventDetail/Send/Payload/Email", "for_each": {"split": "recipients", "on": ","},
                     "fields": [{"path": "From/EmailAddress", "item": true}]}"""));
            assertThat(rebuilt.mapping().everyEntry()).noneMatch(FieldMapping::repeat);
            final String regenerated = codeOf(rebuilt.mapping());
            assertThat(invalid(transform(regenerated, records), XSD)).isEmpty();
            assertThat(events(regenerated, records)).isEqualTo(events(edited, records));
        }
    }

    @Test
    void aRepeatOfTheElementHoldingALeafIsReadBackLostAsAGroupWritingTheSameEvents() {
        // repeat on Destination/User/Id writes a User a value: its loop, read with the mapping lost, is a group on
        // the User (no variable holding its item, so read as a loop written by hand); kept, the entry is kept.
        final List<TranslationMapping> mappings = List.of(sendMapping("data_splitter", entry("""
                {"path": "EventDetail/Send/Destination/User/Id", "field": "rcpt", "repeat": true}""")),
                sendMapping("json", entry("""
                {"path": "EventDetail/Send/Destination/User/Id", "field": "rcpt", "repeat": true}""")));
        final List<String> records = List.of("""
                <records xmlns="records:2">
                <record><data name="time" value="2026-09-28T10:00:00.000Z"/><data name="sender" value="jane"/>\
                <data name="rcpt" value="john"/><data name="rcpt" value="jack"/></record>
                </records>""", """
                <array xmlns="http://www.w3.org/2013/XSL/json"><map>
                <string key="time">2026-09-28T10:00:00.000Z</string><string key="host">h</string>\
                <string key="sender">jane</string>
                <array key="rcpt"><string>john</string><string>jack</string></array></map></array>""");
        for (int n = 0; n < mappings.size(); n++) {
            final TranslationMapping mapping = mappings.get(n);
            final String code = codeOf(mapping);

            final RebuiltMapping lost = XsltReader.rebuild(code, null, null);
            final RebuiltMapping kept = XsltReader.rebuild(code, mapping, code);

            assertThat(lost.problems()).as("%s", lost.summary()).isEmpty();
            assertThat(group(lost.mapping()).toJson(DumpMode.COMPACT)).isEqualTo(entry("""
                    {"path": "EventDetail/Send/Destination/User", "for_each": {"array": "rcpt"},
                     "fields": [{"path": "Id", "item": true}]}"""));
            final String regenerated = codeOf(lost.mapping());
            assertThat(events(regenerated, records.get(n))).isEqualTo(events(code, records.get(n)))
                    .contains("john", "jack");
            assertThat(invalid(transform(regenerated, records.get(n)), XSD)).isEmpty();
            assertThat(kept.problems()).as("%s", kept.summary()).isEmpty();
            assertThat(kept.added()).isEmpty();
            assertThat(normalise(codeOf(kept.mapping()))).isEqualTo(normalise(code));
        }
    }

    @Test
    void aRepeatedDataOutsideANamedDataIsReadBackAsItsEntry() {
        // The remaining problem in reader golden 108: a repeat Data entry written straight into its element (no
        // data_parent) was read with no Data name, so a rebuild said no entry writes it, lost or kept.
        final String records = """
                <array xmlns="http://www.w3.org/2013/XSL/json"><map>
                <string key="time">2026-09-28T10:00:00.000Z</string><string key="host">h</string>\
                <string key="sender">jane</string>
                <array key="rcpt"><string>john</string><string>jack</string></array></map></array>""";
        for (final String repeated : List.of("""
                {"path": "EventDetail/Send/Data", "data_name": "recipient", "field": "rcpt", "repeat": true}""", """
                {"path": "EventDetail/Send/Data", "data_name": "recipient", "field": "rcpt", "repeat": true,
                 "transform": "upper"}""")) {
            final TranslationMapping mapping = sendMapping("json", entry("""
                    {"path": "EventDetail/Send/Destination/User/Id", "field": "sender"}"""), entry(repeated));
            final String code = codeOf(mapping);

            final RebuiltMapping lost = XsltReader.rebuild(code, null, null);
            final RebuiltMapping kept = XsltReader.rebuild(code, mapping, code);

            assertThat(lost.problems()).as("%s", lost.summary()).isEmpty();
            assertThat(lost.mapping().everyEntry()).filteredOn(FieldMapping::repeat).singleElement()
                    .satisfies(entry -> assertThat(entry.toJson(DumpMode.COMPACT)).isEqualTo(entry(repeated)));
            assertThat(events(codeOf(lost.mapping()), records)).isEqualTo(events(code, records));
            assertThat(kept.problems()).as("%s", kept.summary()).isEmpty();
            assertThat(kept.added()).isEmpty();
            assertThat(normalise(codeOf(kept.mapping()))).isEqualTo(normalise(code));
        }

        // Reader golden 108 (a common repeat and a rule's repeated Data of the same field) reads back whole, lost or
        // kept.
        final Path golden = ReadingFixtures.golden(".xslt").stream()
                .filter(path -> path.getFileName().toString().startsWith("108-"))
                .findFirst()
                .orElseThrow();
        final String goldenCode = ReadingFixtures.read(golden);
        final Map<String, Object> goldenJson = json(ReadingFixtures.read(golden.resolveSibling(
                golden.getFileName().toString().replace(".xslt", ".json"))));
        final TranslationMapping goldenMapping = TranslationMapping.parse(goldenJson.get("mapping"));
        for (final RebuiltMapping rebuilt : List.of(XsltReader.rebuild(goldenCode, null, null),
                XsltReader.rebuild(goldenCode, goldenMapping, goldenCode))) {
            assertThat(rebuilt.problems()).as("%s", rebuilt.summary()).isEmpty();
            final Map<String, Object> repeated = json("""
                    {"path": "EventDetail/Unknown/Data", "field": "roles", "transform": "upper", "repeat": true,
                     "data_name": "role"}""");
            assertThat(rebuilt.mapping().events()).filteredOn(rule -> !rule.drop()).singleElement()
                    .satisfies(rule -> assertThat(rule.fields()).filteredOn(FieldMapping::repeat).singleElement()
                            .satisfies(entry -> assertThat(entry.toJson(DumpMode.COMPACT)).isEqualTo(repeated)));
        }

        // A loop written by hand in the generator's shape reads back alike.
        final TranslationMapping mapping = sendMapping("data_splitter", entry("""
                {"path": "EventDetail/Send/Destination/User/Id", "field": "first_recipient"}"""));
        final String edited = once(codeOf(mapping), "</Send>", "<xsl:for-each select=\"tokenize("
                + "data[@name='recipients']/@value, ',')\"><Data Name=\"recipient\" Value=\"{.}\"/></xsl:for-each>"
                + "</Send>");
        final RebuiltMapping byHand = XsltReader.rebuild(edited, null, null);
        assertThat(byHand.problems()).as("%s", byHand.summary()).isEmpty();
        assertThat(byHand.mapping().everyEntry()).filteredOn(FieldMapping::repeat).singleElement()
                .satisfies(entry -> assertThat(entry.dataName()).isEqualTo("recipient"));
    }

    @Test
    void aBareLeafALoopWritesAValueEachIsARepeatWhereTheLeafRepeatsInItsParent() {
        // A Tag may occur more than once in Tags: repeat writes one a value, its loop a bare leaf, read back as the
        // repeat (with the schema to tell), and the same Events regenerated.
        assertThat(SCHEMA.repeatsInPlace("EventSource/System/Tags/Tag")).isTrue();
        final String records = """
                <array xmlns="http://www.w3.org/2013/XSL/json"><map>
                <string key="time">2026-09-28T10:00:00.000Z</string><string key="host">h</string>\
                <string key="sender">jane</string>
                <array key="tags"><string>prod</string><string>eu</string></array></map></array>""";
        for (final String repeated : List.of("""
                {"path": "EventSource/System/Tags/Tag", "field": "tags", "repeat": true}""", """
                {"path": "EventSource/System/Tags/Tag", "field": "tags", "repeat": true, "transform": "upper"}""")) {
            final TranslationMapping mapping = sendMapping("json", entry("""
                    {"path": "EventDetail/Send/Destination/User/Id", "field": "sender"}"""), entry(repeated));
            final String code = codeOf(mapping);

            final RebuiltMapping lost = XsltReader.rebuild(code, null, null, Map.of(), SCHEMA);

            assertThat(lost.problems()).as("%s", lost.summary()).isEmpty();
            assertThat(lost.mapping().everyEntry()).filteredOn(FieldMapping::repeat).singleElement()
                    .satisfies(entry -> assertThat(entry.toJson(DumpMode.COMPACT)).isEqualTo(entry(repeated)));
            assertThat(events(codeOf(lost.mapping()), records)).isEqualTo(events(code, records))
                    .containsIgnoringCase("<Tag>prod</Tag>").containsIgnoringCase("<Tag>eu</Tag>");
            // Without the schema, nothing tells it may repeat there: still said not to be read.
            assertThat(XsltReader.rebuild(code, null, null).problems()).anySatisfy(problem -> assertThat(problem)
                    .contains("EventSource/System/Tags/Tag repeats (xsl:for-each)", "not other loops"));
        }
    }

    @Test
    void aBareLeafALoopWritesAValueEachIsStillAProblemWhereTheLeafCannotRepeat() {
        // An EmailAddress a value in one User: the schema allows one in a User, so no repeat writes it.
        final TranslationMapping mapping = sendMapping("data_splitter", entry("""
                {"path": "EventDetail/Send/Destination/User/Id", "field": "first_recipient"}"""));
        final String edited = once(codeOf(mapping), "</Send>", "<Destination><User><xsl:for-each select=\"tokenize("
                + "data[@name='recipients']/@value, ',')\"><EmailAddress><xsl:value-of select=\".\"/>"
                + "</EmailAddress>"
                + "</xsl:for-each></User></Destination></Send>");
        assertThat(SCHEMA.repeatsInPlace("EventDetail/Send/Destination/User/EmailAddress")).isFalse();

        final RebuiltMapping rebuilt = XsltReader.rebuild(edited, null, null, Map.of(), SCHEMA);

        assertThat(rebuilt.problems()).anySatisfy(problem -> assertThat(problem)
                .contains("EventDetail/Send/Destination/User/EmailAddress repeats (xsl:for-each)",
                        "the schema allows one EmailAddress in its parent", "not other loops"));
    }

    @Test
    void aHandWrittenLoopReadingBelowItsValueIsSaidNotToBeRead() {
        // The loop's value read as a node (its attribute): not a value an item is, so not read as a group.
        final TranslationMapping mapping = sendMapping("data_splitter", entry("""
                {"path": "EventDetail/Send/Destination/User/Id", "field": "first_recipient"}"""));
        final String code = codeOf(mapping);
        final String loop = "<Payload><xsl:for-each select=\"data[@name='recipients']\">"
                            + "<Email><From><EmailAddress><xsl:value-of select=\"@value\"/></EmailAddress></From>"
                            + "</Email></xsl:for-each></Payload>";
        final String edited = once(code, "</Send>", loop + "</Send>");

        final RebuiltMapping rebuilt = XsltReader.rebuild(edited, null, null);

        assertThat(rebuilt.problems()).anySatisfy(problem -> assertThat(problem)
                .contains("EventDetail/Send/Payload/Email repeats (xsl:for-each)", "not other loops"));
        assertThat(rebuilt.mapping().everyEntry()).noneMatch(FieldMapping::isGroup);
    }

    @Test
    void aGroupsLoopWhoseItemsAreNotTheGeneratorsIsSaidNotToBeRead() {
        final TranslationMapping mapping = sendMapping("data_splitter", entry("""
                {"path": "EventDetail/Send/Destination/User", "for_each": {"split": "recipients", "on": ","},
                 "as": "recipient", "fields": [{"path": "Id", "item": true}]}"""));
        final String code = codeOf(mapping);
        final String items = "((data[normalize-space(@name)='recipients']/@value) ! tokenize(string(.), ',', 'q') ! "
                             + XPathText.trimmedText(".") + ")[normalize-space(.)]";
        assertThat(code).contains("<xsl:for-each select=\"" + items + "\">");
        // Made distinct by hand: no group's items are.
        final String edited = code.replace("<xsl:for-each select=\"" + items + "\">",
                "<xsl:for-each select=\"distinct-values(" + items + ")\">");

        final RebuiltMapping rebuilt = XsltReader.rebuild(edited, null, null);

        assertThat(rebuilt.problems()).anySatisfy(problem -> assertThat(problem)
                .contains("EventDetail/Send/Destination/User", "aren't a split, an array or a zip", "not read"));
        assertThat(rebuilt.mapping() == null || rebuilt.mapping().everyEntry().stream()
                .noneMatch(FieldMapping::isGroup)).isTrue();
    }

    @Test
    void aFieldReadingTwoItemsInOneValueIsSaidNotToBeRead() {
        final TranslationMapping mapping = sendMapping("json", entry("""
                {"path": "EventDetail/Send/Destination/User", "for_each": {"array": "recipients"}, "as": "recipient",
                 "fields": [{"path": "Data", "data_name": "alias", "for_each": {"split": "aliases", "on": ";"},
                             "as": "alias", "fields": [{"path": "Data", "data_name": "name", "item": true}]}]}"""));
        final String code = codeOf(mapping);
        final String name = "{($alias)[normalize-space(.)][1]}";
        assertThat(code).contains(name);
        // The alias and the recipient's id in one value, by hand.
        final String edited = code.replace(name, "{concat($alias, '@', $recipient/*[@key='id'])}");

        final RebuiltMapping rebuilt = XsltReader.rebuild(edited, null, null);

        assertThat(rebuilt.problems()).anySatisfy(problem -> assertThat(problem)
                .contains("Data alias > Data Data name", "reads its item in an expression no group field writes",
                        "not read"));
    }

    @Test
    void anOldNewListsUnwrappedValuesAreReadBackWithTheirTransform() {
        // The draft's Data of an old/new list's values outside snapshots, unwrap_json (decided 2026-12-06).
        final TranslationMapping mapping = sendMapping("json", entry("""
                {"path": "EventDetail/Send/Destination/User/Id", "field": "sender"}"""), entry("""
                {"path": "EventDetail/Send/Data", "data_name": "recipients", "for_each": {"array": "recipients"},
                 "as": "recipient",
                 "fields": [{"path": "Data", "data_name": "id", "field": "id"},
                            {"path": "Data", "data_name": "domain", "field": "domain",
                             "transform": "unwrap_json"}]}"""));

        assertRoundTrip(mapping, JSON_RECORDS);
    }

    // --- helpers ----------------------------------------------------------------------------------------------------

    // Generated, read back lost and kept: lost, the groups read back are the mapping's and write the same events;
    // kept, every entry is kept and the XSLT regenerates as it was.
    private static RebuiltMapping assertRoundTrip(final TranslationMapping mapping, final String records) {
        final String code = codeOf(mapping);

        final RebuiltMapping lost = XsltReader.rebuild(code, null, null);
        assertThat(lost.problems()).as("%s", lost.summary()).isEmpty();
        // Every field of a group read as an idiom (an XML input's other fields are kept as xpath, as they always
        // are).
        final List<String> grouped = groups(mapping).stream().map(FieldMapping::path).toList();
        assertThat(lost.raw()).as("%s", lost.summary())
                .noneMatch(raw -> grouped.stream().anyMatch(raw::contains));
        assertThat(groups(lost.mapping())).isEqualTo(groups(mapping));
        assertThat(events(codeOf(lost.mapping()), records)).isEqualTo(events(code, records));

        final RebuiltMapping kept = XsltReader.rebuild(code, mapping, code);
        assertThat(kept.problems()).as("%s", kept.summary()).isEmpty();
        assertThat(kept.added()).isEmpty();
        assertThat(kept.removed()).isEmpty();
        assertThat(normalise(codeOf(kept.mapping()))).isEqualTo(normalise(code));
        return lost;
    }

    // A send rule with these fields after its TypeId and sender.
    private static TranslationMapping sendMapping(final String input, final Map<?, ?>... fields) {
        final List<Object> all = new ArrayList<>(List.of(
                entry("""
                        {"path": "EventDetail/TypeId", "value": "Send"}"""),
                entry("""
                        {"path": "EventDetail/Send/Source/User/Id", "field": "sender"}""")));
        all.addAll(List.of(fields));
        final List<Map<String, Object>> common = "json".equals(input)
                ? plus(BASE.subList(0, 4), entry("""
                {"path": "EventSource/Device/HostName", "field": "host"}"""))
                : BASE;
        return mapping(with("input", input, "common", common, "events", List.of(rule("send", List.of(), all))));
    }

    private static Map<String, Object> entry(final String text) {
        return json(text);
    }

    private static List<FieldMapping> groups(final TranslationMapping mapping) {
        return mapping.everyEntry().stream().filter(FieldMapping::isGroup).toList();
    }

    private static FieldMapping group(final TranslationMapping mapping) {
        return groups(mapping).getFirst();
    }

    // How deep the groups among these entries nest.
    private static int groupDepth(final List<FieldMapping> entries) {
        int deepest = 0;
        for (final FieldMapping entry : entries) {
            if (entry.isGroup()) {
                deepest = Math.max(deepest, 1 + groupDepth(entry.group().fields()));
            }
        }
        return deepest;
    }

    private static String codeOf(final TranslationMapping mapping) {
        final XsltGenerator.Generated result = XsltGenerator.generate(mapping, SCHEMA, "4.1.0");
        assertThat(result.ok()).as("%s", result.problems()).isTrue();
        return result.xslt();
    }

    private static String events(final String code, final String records) {
        return XmlSerialiser.toXml(transform(code, records));
    }

    // The XSLT without what isn't an edit (the declaration, space between tags).
    private static String normalise(final String text) {
        final String stripped = XsltVersionHistory.strip(text).replaceFirst("^\\s*<\\?xml[^>]*\\?>", "");
        return stripped.replaceAll(">\\s+<", "><").strip();
    }

    private static String once(final String text, final String old, final String replacement) {
        final int at = text.indexOf(old);
        return at < 0
                ? text
                : text.substring(0, at) + replacement + text.substring(at + old.length());
    }
}

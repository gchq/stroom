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

import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/// A sent mail's attachments, which event-logging's Email has no element for, written the two ways a site might
/// choose in its standing instructions (asked by the user 2026-12-20, from chat 247's Exchange Send records): as Data
/// inside the Email (an Attachment a file, each with its Name and Type), or as a File in the Payload beside the Email.
/// Either way the mapping can say it and the Events are valid against event-logging 4.1.0. A Data written once around
/// them (Attachments holding each Attachment) the mapping can't say: an entry needs an input of its own, and a group
/// is written once per item.
class TestAttachmentPlacements extends XsltRuns {

    private static final String RECORD = """
            <array xmlns="http://www.w3.org/2013/XSL/json"><map>
            <string key="time">2026-12-12T00:00:17.000Z</string><string key="host">h</string>\
            <string key="sender">jane</string><string key="recipient">john</string>\
            <string key="subject">Invoice 4471</string><string key="id">AAMk1</string>
            <array key="attachments">\
            <map><string key="Name">invoice_4471.pdf</string><string key="ContentType">application/pdf</string>\
            <number key="SizeInBytes">1665</number></map>\
            <map><string key="Name">export.csv</string><string key="ContentType">text/csv</string>\
            <number key="SizeInBytes">519920</number></map></array>
            </map></array>""";

    private static Map<String, Object> entry(final String text) {
        return json(text);
    }

    // A send rule: its TypeId, sender, recipient and the mail, then these fields.
    private static TranslationMapping sendMapping(final Map<?, ?>... fields) {
        final List<Object> all = new ArrayList<>(List.of(
                entry("""
                        {"path": "EventDetail/TypeId", "value": "Send-Mail"}"""),
                entry("""
                        {"path": "EventDetail/Send/Source/User/Id", "field": "sender"}"""),
                entry("""
                        {"path": "EventDetail/Send/Destination/User/Id", "field": "recipient"}"""),
                entry("""
                        {"path": "EventDetail/Send/Payload/Email/Id", "field": "id"}"""),
                entry("""
                        {"path": "EventDetail/Send/Payload/Email/Subject", "field": "subject"}""")));
        all.addAll(List.of(fields));
        return mapping(with("input", "json", "common", plus(BASE.subList(0, 4), entry("""
                {"path": "EventSource/Device/HostName", "field": "host"}""")), "events",
                List.of(rule("send", List.of(), all))));
    }

    @Test
    void attachmentsAsDataInsideTheEmailOneAttachmentEachWithItsNameAndType() {
        final XsltGenerator.Generated result = XsltGenerator.generate(sendMapping(entry("""
                {"path": "EventDetail/Send/Payload/Email/Data", "data_name": "Attachment",
                 "for_each": {"array": "attachments"}, "as": "attachment",
                 "fields": [{"path": "Data", "data_name": "Name", "field": "Name"},
                            {"path": "Data", "data_name": "Type", "field": "ContentType"}]}""")),
                SCHEMA, "4.1.0");
        assertThat(result.ok()).as(String.valueOf(result.problems())).isTrue();

        final XmlElement events = transform(result.xslt(), RECORD);

        assertThat(invalid(events, XSD)).isEmpty();
        final XmlElement email = find(children(events, "Event").getFirst(), "EventDetail/Send/Payload/Email");
        assertThat(text(email, "Subject")).isEqualTo("Invoice 4471");
        assertThat(TestListChange.dataTrees(email)).containsExactly(
                "Attachment{Name=invoice_4471.pdf, Type=application/pdf}",
                "Attachment{Name=export.csv, Type=text/csv}");
    }

    @Test
    void attachmentsAsAFileEachInThePayloadBesideTheEmail() {
        final XsltGenerator.Generated result = XsltGenerator.generate(sendMapping(entry("""
                {"path": "EventDetail/Send/Payload/File", "for_each": {"array": "attachments"}, "as": "attachment",
                 "fields": [{"path": "Name", "field": "Name"}, {"path": "Type", "field": "ContentType"},
                            {"path": "Size", "field": "SizeInBytes"}]}""")), SCHEMA, "4.1.0");
        assertThat(result.ok()).as(String.valueOf(result.problems())).isTrue();

        final XmlElement events = transform(result.xslt(), RECORD);

        assertThat(invalid(events, XSD)).isEmpty();
        final XmlElement payload = find(children(events, "Event").getFirst(), "EventDetail/Send/Payload");
        assertThat(text(children(payload, "Email").getFirst(), "Subject")).isEqualTo("Invoice 4471");
        assertThat(children(payload, "File"))
                .extracting(file -> text(file, "Name") + "|" + text(file, "Type") + "|" + text(file, "Size"))
                .containsExactly("invoice_4471.pdf|application/pdf|1665", "export.csv|text/csv|519920");
    }

    @Test
    void attachmentsAsDataInsideTheEmailUnderOneAttachmentsDataWrittenOnce() {
        // The shape asked for: Email/Data[@Name='Attachments'] once, an Attachment Data in it per attachment.
        final XsltGenerator.Generated result = XsltGenerator.generate(sendMapping(entry("""
                {"path": "EventDetail/Send/Payload/Email/Data", "data_parent": "Attachments",
                 "data_name": "Attachment", "for_each": {"array": "attachments"}, "as": "attachment",
                 "fields": [{"path": "Data", "data_name": "Name", "field": "Name"},
                            {"path": "Data", "data_name": "Type", "field": "ContentType"}]}""")),
                SCHEMA, "4.1.0");
        assertThat(result.ok()).as(String.valueOf(result.problems())).isTrue();

        final XmlElement events = transform(result.xslt(), RECORD);

        assertThat(invalid(events, XSD)).isEmpty();
        final XmlElement email = find(children(events, "Event").getFirst(), "EventDetail/Send/Payload/Email");
        assertThat(TestListChange.dataTrees(email)).containsExactly(
                "Attachments{Attachment{Name=invoice_4471.pdf, Type=application/pdf}, "
                + "Attachment{Name=export.csv, Type=text/csv}}");
    }

    @Test
    void noAttachmentsDataIsWrittenForAMailWithoutAttachments() {
        final XsltGenerator.Generated result = XsltGenerator.generate(sendMapping(entry("""
                {"path": "EventDetail/Send/Payload/Email/Data", "data_parent": "Attachments",
                 "data_name": "Attachment", "for_each": {"array": "attachments"},
                 "fields": [{"path": "Data", "data_name": "Name", "field": "Name"}]}""")),
                SCHEMA, "4.1.0");
        assertThat(result.ok()).as(String.valueOf(result.problems())).isTrue();

        final String none = RECORD.replaceAll("(?s)<array key=\"attachments\">.*?</array>",
                "<array key=\"attachments\"/>");
        final XmlElement events = transform(result.xslt(), none);

        assertThat(invalid(events, XSD)).isEmpty();
        final XmlElement email = find(children(events, "Event").getFirst(), "EventDetail/Send/Payload/Email");
        assertThat(TestListChange.dataTrees(email)).isEmpty();
    }

    @Test
    void aGroupThatIsNotADataGroupStillHasNoDataParent() {
        assertThatThrownBy(() -> sendMapping(entry("""
                {"path": "EventDetail/Send/Payload/File", "data_parent": "Attachments",
                 "for_each": {"array": "attachments"}, "fields": [{"path": "Name", "field": "Name"}]}""")))
                .hasMessageContaining("no data_parent");
    }
}

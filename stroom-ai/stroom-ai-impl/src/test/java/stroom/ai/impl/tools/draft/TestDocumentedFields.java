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

import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;

class TestDocumentedFields {

    private static final String XML_DOC = "1102: the audit log was cleared.\n\nExample:\n\n<Event xmlns=\"urn:e\">"
            + "<System><EventID>1102</EventID></System><UserData><LogFileCleared xmlns=\"urn:l\"><SubjectUserName>"
            + "Administrator</SubjectUserName></LogFileCleared></UserData></Event>\nThe <b>subject</b> cleared it.";

    @Test
    void anExampleEventsFieldsAreReadByPath() {
        assertThat(DocumentedFields.exampleFields(XML_DOC))
                .contains("System/EventID", "UserData/*:LogFileCleared/*:SubjectUserName")
                .doesNotContain("b");
    }

    @Test
    void aNameIsReadAtItsPathInTheExampleWhereOnlyOnePathEndsInIt() {
        final DocumentedFields documented = DocumentedFields.of(Map.of(
                SourceNotes.DOCUMENT_TEXTS, List.of(XML_DOC),
                "documented_label_fields", List.of("SubjectUserName")));

        // Named as the records name an element in another namespace, or without its prefix.
        assertThat(documented.pathOf("UserData/LogFileCleared/SubjectUserName"))
                .isEqualTo("UserData/*:LogFileCleared/*:SubjectUserName");
        assertThat(documented.pathOf("UserData/*:LogFileCleared/*:SubjectUserName"))
                .isEqualTo("UserData/*:LogFileCleared/*:SubjectUserName");
        assertThat(documented.pathOf("SubjectUserName")).isEqualTo("UserData/*:LogFileCleared/*:SubjectUserName");
        assertThat(documented.pathOf("ClearedBy")).isNull();
    }

    @Test
    void aJsonExampleAndTheLabelLookup() {
        final DocumentedFields documented = DocumentedFields.of(Map.of(
                SourceNotes.DOCUMENT_TEXTS, List.of("Example {not json} then {\"op\": \"Purge\", \"actor\": "
                                                    + "{\"name\": \"bob\", \"note\": \"a } in text\"}}"),
                "documented_label_fields", List.of("target.id")));

        assertThat(documented.pathOf("actor.name")).isEqualTo("actor.name");
        assertThat(documented.pathOf("name")).isEqualTo("actor.name");
        assertThat(documented.pathOf("target.id")).isEqualTo("target.id");
        assertThat(documented.pathOf("id")).isEqualTo("target.id");
    }

    @Test
    void aFieldGivenWithoutItsWrappersKeyIsLikelyTheOneEndingInItElseThoseEndingInItsLastPart() {
        final DocumentedFields documented = DocumentedFields.of(Map.of(SourceNotes.DOCUMENTED_EXAMPLE_FIELDS,
                List.of("json.event", "json.detail.revoked_by.name", "json.detail.revoked_by.ip")));
        final List<String> records = List.of("json.event", "json.actor.name", "kv_usr");

        assertThat(documented.checks()).isTrue();
        assertThat(documented.exampleNames("json.detail.revoked_by.name")).isTrue();
        assertThat(documented.exampleNames("detail.revoked_by.name")).isFalse();
        assertThat(documented.likely("detail.revoked_by.name", records))
                .containsExactly("json.detail.revoked_by.name");
        assertThat(documented.likely("Name", records)).containsExactly("json.actor.name",
                "json.detail.revoked_by.name");
        assertThat(documented.likely("nothing_like_it", records)).isEmpty();
        // Not aligned: nothing checked.
        assertThat(DocumentedFields.of(Map.of()).checks()).isFalse();
    }

    @Test
    void aNameEndingMoreThanOnePathIsNotGuessed() {
        final DocumentedFields documented = DocumentedFields.of(Map.of("documented_label_fields", List.of(
                "subject.name", "object.name")));

        assertThat(documented.pathOf("name")).isNull();
        assertThat(DocumentedFields.of(null).isEmpty()).isTrue();
    }

    @Test
    void theFieldDictionaryAloneIsNotReadButTheLabelLookupIs() {
        final DocumentedFields dictionaryOnly = DocumentedFields.of(Map.of("fields", List.of(
                Map.of("field", "target.id", "meaning", "What"))));
        final DocumentedFields lookup = DocumentedFields.of(Map.of("documented_label_fields", List.of("target.id")));

        // A dictionary entry no label of the documentation was aligned with is no field of an unseen type.
        assertThat(dictionaryOnly.pathOf("target.id")).isNull();
        assertThat(lookup.pathOf("target.id")).isEqualTo("target.id");
        assertThat(lookup.pathOf("id")).isEqualTo("target.id");
    }

    @Test
    void theAgentsPristineExamplesAreReadAsTheKeptDocumentsExamplesAre() {
        final DocumentedFields documented = DocumentedFields.of(Map.of("documented_examples", List.of(
                "{\"op\": \"Wipe\", \"actor\": {\"login\": \"eve\"}}")));

        assertThat(documented.pathOf("login")).isEqualTo("actor.login");
    }

    @Test
    void aWindowsDataNameIsItsLastPart() {
        assertThat(DocumentedFields.lastPart("EventData/Data[@Name='SubjectUserName']")).isEqualTo("SubjectUserName");
        assertThat(DocumentedFields.lastPart("System/Provider/@Name")).isEqualTo("Name");
    }
}

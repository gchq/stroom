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
                "fields", List.of(Map.of("field", "SubjectUserName", "meaning", "Who"))));

        // Named as the records name an element in another namespace, or without its prefix.
        assertThat(documented.pathOf("UserData/LogFileCleared/SubjectUserName"))
                .isEqualTo("UserData/*:LogFileCleared/*:SubjectUserName");
        assertThat(documented.pathOf("UserData/*:LogFileCleared/*:SubjectUserName"))
                .isEqualTo("UserData/*:LogFileCleared/*:SubjectUserName");
        assertThat(documented.pathOf("SubjectUserName")).isEqualTo("UserData/*:LogFileCleared/*:SubjectUserName");
        assertThat(documented.pathOf("ClearedBy")).isNull();
    }

    @Test
    void aJsonExampleAndTheDictionaryAlone() {
        final DocumentedFields documented = DocumentedFields.of(Map.of(
                SourceNotes.DOCUMENT_TEXTS, List.of("Example {not json} then {\"op\": \"Purge\", \"actor\": "
                                                    + "{\"name\": \"bob\", \"note\": \"a } in text\"}}"),
                "fields", List.of(Map.of("field", "target.id", "meaning", "What"))));

        assertThat(documented.pathOf("actor.name")).isEqualTo("actor.name");
        assertThat(documented.pathOf("name")).isEqualTo("actor.name");
        assertThat(documented.pathOf("target.id")).isEqualTo("target.id");
        assertThat(documented.pathOf("id")).isEqualTo("target.id");
    }

    @Test
    void aNameEndingMoreThanOnePathIsNotGuessed() {
        final DocumentedFields documented = DocumentedFields.of(Map.of("fields", List.of(
                Map.of("field", "subject.name", "meaning", "Who"),
                Map.of("field", "object.name", "meaning", "What"))));

        assertThat(documented.pathOf("name")).isNull();
        assertThat(DocumentedFields.of(null).isEmpty()).isTrue();
    }

    @Test
    void aWindowsDataNameIsItsLastPart() {
        assertThat(DocumentedFields.lastPart("EventData/Data[@Name='SubjectUserName']")).isEqualTo("SubjectUserName");
        assertThat(DocumentedFields.lastPart("System/Provider/@Name")).isEqualTo("Name");
    }
}

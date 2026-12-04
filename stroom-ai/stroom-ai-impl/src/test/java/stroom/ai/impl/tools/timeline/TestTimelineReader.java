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


package stroom.ai.impl.tools.timeline;

import stroom.ai.impl.tools.sequence.JoinKeys;
import stroom.docref.DocRef;

import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;

/// Tests [TimelineReader]'s reading of every value of a field an event holds.
class TestTimelineReader {

    @Test
    void everyValueOfAMultiValuedFieldIsReadAndANestedLeafFromItsObjects() {
        final Map<String, List<Object>> fields = Map.of("to", List.of("bob", "ann", " "), "bytes", List.of(12.0),
                "Recipients", List.of(Map.of("Name", List.of("bob"), "Type", List.of("to")),
                        Map.of("Name", List.of("carol"), "Type", List.of("bcc"))));

        assertThat(TimelineReader.all(fields, "to")).containsExactly("bob", "ann");
        // A whole number as the index gives it, without its decimal point.
        assertThat(TimelineReader.all(fields, "bytes")).containsExactly("12");
        // The fields option gives a nested field's leaves as its objects.
        assertThat(TimelineReader.all(fields, "Recipients.Name")).containsExactly("bob", "carol");
        // As the key streams give a nested object: its JSON.
        assertThat(TimelineReader.all(Map.of("Recipients", List.of("{\"Name\":[\"dan\"]}", "not json")),
                "Recipients.Name")).containsExactly("dan");
        // Two levels of nesting: each resource's grants within it, every grant's value in the objects' order.
        final Map<String, List<Object>> twoLevels = Map.of("Resources", List.of(
                Map.of("Name", List.of("r1"), "Grants", List.of(Map.of("User", List.of("bob")),
                        Map.of("User", List.of("ann")))),
                Map.of("Name", List.of("r2"), "Grants", List.of(Map.of("User", List.of("ann"))))));
        assertThat(TimelineReader.all(twoLevels, "Resources.Grants.User")).containsExactly("bob", "ann", "ann");
        assertThat(TimelineReader.all(twoLevels, "Resources.Name")).containsExactly("r1", "r2");
        // The same as the key streams give it: each resource's JSON.
        assertThat(TimelineReader.all(Map.of("Resources", List.of(
                "{\"Name\":[\"r1\"],\"Grants\":[{\"User\":[\"bob\"]},{\"User\":[\"ann\"]}]}")),
                "Resources.Grants.User")).containsExactly("bob", "ann");
        // A nested array inside an ordinary one: its objects under their full path, the ordinary leaves flat.
        final Map<String, List<Object>> nestedInOrdinary = Map.of("Folders.Path", List.of("/a", "/b"),
                "Folders.Acl", List.of(Map.of("User", List.of("bob")), Map.of("User", List.of("ann"))));
        assertThat(TimelineReader.all(nestedInOrdinary, "Folders.Acl.User")).containsExactly("bob", "ann");
        assertThat(TimelineReader.all(nestedInOrdinary, "Folders.Path")).containsExactly("/a", "/b");
        assertThat(TimelineReader.all(fields, "missing")).isEmpty();
        assertThat(TimelineReader.all(fields, null)).isEmpty();
    }

    @Test
    void anEventsObjectIsTheFirstOfItsFieldsItHasAValueIn() {
        // As chat 204's index held them: a sent mail's subject, a moved mail's, a viewed folder's path.
        final TimelineReader.Source source = source("send.subject", List.of("move.subject", "folder.path"));

        assertThat(source.objectFields()).containsExactly("send.subject", "move.subject", "folder.path");
        assertThat(source.fetched()).contains("send.subject", "move.subject", "folder.path");
        assertThat(TimelineReader.firstOf(Map.of("move.subject", List.of("Q3"), "folder.path", List.of("/Inbox")),
                source.objectFields())).isEqualTo("Q3");
        assertThat(TimelineReader.firstOf(Map.of("send.subject", List.of(" "), "folder.path", List.of("/Inbox")),
                source.objectFields())).isEqualTo("/Inbox");
        assertThat(TimelineReader.firstOf(Map.of(), source.objectFields())).isNull();
        // Kept when it is filtered on other values.
        assertThat(source.withValues(List.of("ann")).objectFields()).isEqualTo(source.objectFields());
    }

    @Test
    void theXmlIsReadForContentPathsOnlyWhereTheSourceHasNoFieldForThem() {
        // Seen in chat 205: every content path named as unmapped, though the index held the subject.
        assertThat(ActivityTimelineTool.unmappedContentPaths(source(null, List.of())))
                .isEqualTo(ActivityTimelineTool.CONTENT_PATHS);
        assertThat(ActivityTimelineTool.unmappedContentPaths(source(null, List.of("move.subject"))))
                .containsExactly("EventDetail/*/**/Title", "EventDetail/Process/Command");
        final TimelineReading.XmlPaths none = new TimelineReading.XmlPaths("Mail", "Mail index", List.of(), 3);
        assertThat(TimelineReadNotes.xmlLine(none)).startsWith("- Events XML read for 3 event(s) of 'Mail index', "
                                                               + "as the index's fields hold nothing of what they "
                                                               + "touched")
                .doesNotContain("doesn't map");
    }

    private static TimelineReader.Source source(final String objectField, final List<String> alsoObjectFields) {
        return new TimelineReader.Source("Mail", new DocRef("ElasticIndex", "mail-uuid", "Mail"), "user.name",
                JoinKeys.Kind.TEXT, List.of(), null, null, null, null, objectField, null, true, List.of(), true,
                List.of(), List.of("bob"), PersonScope.By.LOGON, List.of(), Map.of(), null, alsoObjectFields);
    }
}

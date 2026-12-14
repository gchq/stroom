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

package stroom.mcp.impl.e2e;

import stroom.annotation.impl.AnnotationService;
import stroom.annotation.shared.Annotation;
import stroom.annotation.shared.AnnotationEntry;
import stroom.annotation.shared.AnnotationEntryType;
import stroom.annotation.shared.AnnotationTable;
import stroom.annotation.shared.EventId;
import stroom.config.global.impl.UserPreferencesServiceImpl;
import stroom.data.shared.StreamTypeNames;
import stroom.mcp.impl.McpTestClient;
import stroom.meta.api.MetaProperties;
import stroom.meta.api.MetaService;
import stroom.meta.shared.Status;
import stroom.query.api.UserTimeZone;
import stroom.ui.config.shared.UserPreferences;

import io.modelcontextprotocol.spec.McpSchema.ElicitFormRequest;
import jakarta.inject.Inject;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.time.Instant;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;

/// A case (a Stroom annotation) made and amended over `/mcp` with `read_annotation` and `propose_annotation`, as
/// an analyst adding evidence from the chat would: a table's rows added as a table entry in the user's own time
/// format, their events linked (those already linked skipped and counted), comments added and the user's own
/// edited, each change summarised first and approved in a short form (a client with no forms changing nothing), and
/// the case found again by its words.
@SuppressWarnings("unchecked")
class TestE2eAnnotations extends AbstractE2eTest {

    private static final String TABLE = "/outputs/jsmith-staging.csv";

    @Inject
    private AnnotationService annotationService;
    @Inject
    private MetaService metaService;
    @Inject
    private UserPreferencesServiceImpl userPreferencesService;

    private UserPreferences before;
    private long stream;

    @BeforeEach
    void setUp() {
        before = asUser(admin, () -> userPreferencesService.fetch());
        asUser(admin, () -> userPreferencesService.update(before.copy()
                .dateTimePattern("dd/MM/yyyy HH:mm")
                .timeZone(UserTimeZone.fromId("Australia/Canberra"))
                .build()));
        // A stream the events are in: Stroom links an event only from a stream it holds.
        stream = asUser(admin, () -> metaService.create(MetaProperties.builder()
                .feedName("ANNOTATION-E2E-" + Long.toHexString(System.nanoTime()).toUpperCase(Locale.ROOT))
                .typeName(StreamTypeNames.EVENTS)
                .createMs(Instant.now().toEpochMilli())
                .build(), Status.UNLOCKED).getId());
    }

    @AfterEach
    void restorePreferences() {
        asUser(admin, () -> userPreferencesService.update(before));
    }

    @Test
    void aCaseIsMadeFromATableAndAmendedUnderTheUsersApproval() {
        writeTable(TABLE, """
                EventTime,UserId,Action,StreamId,EventId
                2026-11-20T22:00:00.000Z,jsmith,Archive,%1$d,1
                2026-11-20T22:05:30.000Z,jsmith,Upload,%1$d,2
                2026-11-20T22:07:00.000Z,jsmith,Logoff,,
                """.formatted(stream));
        final String title = "jsmith leaver " + Long.toHexString(System.nanoTime());

        // A new case: the summary first, then the form.
        final Map<String, Object> create = args("title", title, "subject", "jsmith",
                "rows", args("path", TABLE, "where", List.of(args("column", "Action", "op", "!=", "value",
                        "Logoff")), "select", List.of("EventTime", "Action")),
                "comment", "Archive then upload, five minutes apart, at 2026-11-20T22:05:30Z.");
        final int formsBefore = client.forms().size();
        final Map<String, Object> shown = json("propose_annotation", create);
        assertThat(shown).containsEntry("status", "needs_showing");
        assertThat((String) shown.get("table"))
                .contains("| EventTime | Action |", "| 21/11/2026 09:00 | Archive |", "| 21/11/2026 09:05 | Upload |",
                        "### Events to link: 2", "> Archive then upload, five minutes apart, at 21/11/2026 09:05.",
                        "Times are in the user's preferences: dd/MM/yyyy HH:mm, in Australia/Canberra (+11:00).");
        assertThat(client.forms()).hasSize(formsBefore);

        final Map<String, Object> made = json("propose_annotation", confirmed(create));
        assertThat(made).containsEntry("status", "done").containsEntry("events_linked", 2);
        final List<ElicitFormRequest> forms = formsSince(formsBefore);
        assertThat(forms).singleElement().satisfies(form -> assertThat(form.message())
                .startsWith("Create a new annotation '" + title + "' with 2 rows, 2 events linked and 1 comment, as "
                            + "shown in the chat?"));
        final long id = number(map(made, "annotation").get("id"));

        // As Stroom holds it: the table entry's times as the user sees them, the events linked, the comment.
        final Annotation annotation = asUser(admin, () -> annotationService.getAnnotationById(id)).orElseThrow();
        assertThat(annotation.getName()).isEqualTo(title);
        final List<AnnotationEntry> entries = asUser(admin, () ->
                annotationService.getAnnotationEntries(annotation.asDocRef()));
        assertThat(entries).filteredOn(entry -> entry.getEntryType() == AnnotationEntryType.ADD_TABLE_DATA)
                .singleElement().satisfies(entry -> {
                    final AnnotationTable table = (AnnotationTable) entry.getEntryValue();
                    assertThat(table.getColumns()).containsExactly("EventTime", "Action");
                    assertThat(table.getValues()).containsExactly(List.of("21/11/2026 09:00", "Archive"),
                            List.of("21/11/2026 09:05", "Upload"));
                });
        assertThat(asUser(admin, () -> annotationService.getLinkedEvents(annotation.asDocRef())))
                .containsExactlyInAnyOrder(new EventId(stream, 1L), new EventId(stream, 2L));

        // Found again by its words, and read with its entries.
        final Map<String, Object> found = json("read_annotation", args("find", title));
        assertThat(list(found, "annotations")).extracting(listed -> number(listed.get("id"))).contains(id);
        final Map<String, Object> read = json("read_annotation", args("id", id));
        final List<Map<String, Object>> listed = list(read, "entries");
        final Map<String, Object> comment = listed.stream()
                .filter(entry -> "Comment".equals(entry.get("type")))
                .findFirst()
                .orElseThrow();
        assertThat(comment).containsEntry("own", true)
                .containsEntry("text", "Archive then upload, five minutes apart, at 21/11/2026 09:05.");
        assertThat(map(read, "linked_events")).containsEntry("count", 2);

        // Amended: every row this time (its events already linked skipped and counted), a comment of the user's own
        // edited, and another added, in one proposal.
        final Map<String, Object> amend = args("annotation", id,
                "rows", args("path", TABLE),
                "comment", "Logged off two minutes later.",
                "edit_comments", List.of(args("entry", comment.get("entry"), "text", "Archive then upload, five "
                                                                                    + "minutes apart.")));
        final Map<String, Object> amendShown = json("propose_annotation", amend);
        assertThat((String) amendShown.get("table"))
                .contains("### Rows: 3 (of 3 matching in " + TABLE + ")", "### Events to link: 0",
                        "2 events already linked, skipped; 1 row gives no event.",
                        "Now:\n\n> Archive then upload, five minutes apart, at 21/11/2026 09:05.",
                        "After:\n\n> Archive then upload, five minutes apart.");
        final int formsBeforeAmend = client.forms().size();
        final Map<String, Object> amended = json("propose_annotation", confirmed(amend));
        assertThat(amended).containsEntry("status", "done").containsEntry("rows_added", 3)
                .containsEntry("events_already_linked", 2).containsEntry("comments_edited", 1);
        assertThat(formsSince(formsBeforeAmend)).singleElement().satisfies(form -> assertThat(form.message())
                .startsWith("Add 3 rows, add 1 comment and edit 1 comment of yours to annotation #" + id + " '"
                            + title + "', as shown in the chat?"));
        final List<AnnotationEntry> after = asUser(admin, () ->
                annotationService.getAnnotationEntries(annotation.asDocRef()));
        assertThat(after).filteredOn(entry -> entry.getEntryType() == AnnotationEntryType.ADD_TABLE_DATA).hasSize(2);
        assertThat(after).filteredOn(entry -> entry.getEntryType() == AnnotationEntryType.COMMENT)
                .extracting(entry -> entry.getEntryValue().asUiValue())
                .containsExactly("Archive then upload, five minutes apart.", "Logged off two minutes later.");
    }

    @Test
    void aDiscardWritesNothingAndAClientWithNoFormsChangesNothing() {
        writeTable(TABLE, """
                EventTime,UserId,Action,StreamId,EventId
                2026-11-20T22:00:00.000Z,jsmith,Archive,%1$d,1
                """.formatted(stream));
        final String title = "jsmith review " + Long.toHexString(System.nanoTime());
        final Map<String, Object> create = args("title", title, "rows", args("path", TABLE));

        // Discarded in the form: nothing written.
        json("propose_annotation", create);
        client.answeringWith(McpTestClient::decline);
        final String discarded;
        try {
            discarded = refusal("propose_annotation", confirmed(create));
        } finally {
            client.answeringWith(McpTestClient::agree);
        }
        assertThat(discarded).isEqualTo("The user discarded it: nothing was written to a new annotation '" + title
                                        + "'.");
        assertThat(json("read_annotation", args("find", title))).containsEntry("found", 0);

        // A client with no forms reads cases, and changes none: approval is only ever given in a form.
        assertThat(McpTestClient.text(plainClient.call("propose_annotation", confirmed(create))))
                .startsWith("Not run: propose_annotation changes something in Stroom");
        assertThat(plainClient.json("read_annotation", args("find", title))).containsEntry("found", 0);
    }

    private void writeTable(final String path, final String content) {
        assertThat(McpTestClient.text(client.call("write_file", args("path", path, "content", content))))
                .startsWith("Wrote " + path);
    }

    private static Map<String, Object> confirmed(final Map<String, Object> arguments) {
        final Map<String, Object> confirmed = new LinkedHashMap<>(arguments);
        confirmed.put("confirm", true);
        return confirmed;
    }
}

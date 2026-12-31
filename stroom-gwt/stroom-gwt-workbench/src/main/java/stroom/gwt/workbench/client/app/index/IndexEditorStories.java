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

package stroom.gwt.workbench.client.app.index;

import stroom.docref.DocRef;
import stroom.gwt.workbench.client.app.editors.DocEditors;
import stroom.gwt.workbench.client.app.editors.DocEditors.DocResource;
import stroom.gwt.workbench.client.app.query.QueryFixtures;
import stroom.gwt.workbench.client.app.rest.RequestMatcher;
import stroom.gwt.workbench.client.app.rest.RestFixtures;
import stroom.gwt.workbench.client.app.rest.RestReply;
import stroom.gwt.workbench.client.app.screen.ScreenHarness;
import stroom.gwt.workbench.client.app.screen.StroomDom;
import stroom.gwt.workbench.framework.client.play.Play;
import stroom.gwt.workbench.framework.client.play.Query;
import stroom.gwt.workbench.framework.client.play.TextMatch;
import stroom.gwt.workbench.framework.client.story.StoryContext;
import stroom.gwt.workbench.framework.client.story.StoryLayout;
import stroom.gwt.workbench.framework.client.story.StoryRegistry;
import stroom.index.client.component.LuceneIndexEditor;
import stroom.index.shared.IndexResource;
import stroom.index.shared.LuceneIndexDoc;
import stroom.security.shared.AppPermission;

import com.google.gwt.core.client.GWT;
import com.google.gwt.user.client.ui.Widget;

/// The `App/Index/IndexEditor` stories, showing Stroom's real [LuceneIndexEditor] (a Lucene index's
/// tab: Shards for users with Manage Index Shards, Fields, Settings, Documentation and Permissions)
/// with fake REST replies.
///
/// As `IndexPlugin` does, the story fetches the document (`GET /index/v2/{uuid}`) and reads it into
/// the editor ([DocEditors#open]). The fields are `POST /index/v2/findFields` (the plays check the
/// last request with the request spy), the shards `POST /index/v2/shard/find` and the volume groups
/// `POST /index/volumeGroup/v2/find`; the Shards tab needs the `MANAGE_INDEX_SHARDS` app
/// permission, set with the harness's app permissions. The Settings tab's Reset Data is
/// `POST /index/v2/{uuid}/reset`, which replies with the number of shards marked for deletion.
public final class IndexEditorStories {

    private static final DocRef DOC_REF = new DocRef(LuceneIndexDoc.TYPE, "index-events", "Events Index");

    // IndexResource.fetch(): the index
    private static final String DOC = """
            {"type": "Index", "uuid": "index-events", "name": "Events Index", "description": "# Events index",
              "maxDocsPerShard": 1000000000, "shardsPerPartition": 1, "partitionBy": "MONTH",
              "partitionSize": 1, "timeField": "EventTime", "retentionDayAge": 365,
              "volumeGroupName": "Default"}""";

    // IndexResource.findFields(): the fields
    private static final String FIELDS = """
            {"values": [
                {"fldName": "EventTime", "fldType": "DATE", "indexed": true, "stored": true,
                  "termPositions": false, "analyzerType": "KEYWORD"},
                {"fldName": "UserId", "fldType": "TEXT", "indexed": true, "stored": false,
                  "analyzerType": "ALPHA_NUMERIC"},
                {"fldName": "Embedding", "fldType": "DENSE_VECTOR", "indexed": true,
                  "denseVectorFieldConfig": {"vectorSimilarityFunction": "COSINE", "segmentSize": 1500}}],
              "pageResponse": {"offset": 0, "length": 3, "total": 3, "exact": true}}""";

    // IndexResource.find() (shards): a shard, with 2024-02-01T09:33:20Z as its commit time, and one found
    // corrupt
    private static final String SHARDS = """
            {"values": [{"id": 1, "nodeName": "node1", "partition": "2024-01", "status": "OPEN",
                "documentCount": 12345, "fileSize": 500000, "volume": {"id": 1, "path": "/data/index/1"},
                "commitMs": 1706780000000, "commitDurationMs": 1500, "commitDocumentCount": 100,
                "indexVersion": "9.11.1", "indexUuid": "index-events"},
              {"id": 2, "nodeName": "node1", "partition": "2023-12", "status": "CORRUPT",
                "corruptReason": "checksum failed (hardware problem?)",
                "documentCount": 10, "fileSize": 1000, "volume": {"id": 1, "path": "/data/index/2"},
                "commitMs": 1706780000000, "commitDurationMs": 10, "commitDocumentCount": 10,
                "indexVersion": "9.11.1", "indexUuid": "index-events"}],
              "pageResponse": {"offset": 0, "length": 2, "total": 2, "exact": true}}""";

    // IndexVolumeGroupResource.find(): the volume groups
    private static final String VOLUME_GROUPS = """
            {"values": [{"id": 1, "name": "Default"}, {"id": 2, "name": "Fast"}, {"id": 3, "name": "Archive"}],
              "pageResponse": {"offset": 0, "length": 3, "total": 3, "exact": true}}""";

    private static final String FIND_FIELDS = "/index/v2/findFields";

    // IndexResource.updateField(): saves an edited field
    private static final String UPDATE_FIELD = "/index/v2/updateField";

    // IndexResource.reset(): deletes the index's shards, replying with how many were marked
    private static final String RESET = "/index/v2/index-events/reset";

    private static final RestFixtures FIXTURES = DocEditors.permissionRoutes(RestFixtures.builder())
            .get("/index/v2/index-events", RestReply.json(DOC))
            .put("/index/v2/index-events", request -> RestReply.json(request.getBody()))
            .post(FIND_FIELDS, RestReply.json(FIELDS))
            .put(UPDATE_FIELD, RestReply.json("true"))
            .post("/index/v2/shard/find", RestReply.json(SHARDS))
            .post("/index/volumeGroup/v2/find", RestReply.json(VOLUME_GROUPS))
            .build();

    // The Data tab's default query: the index, then its stored fields, the time field first
    private static final String DEFAULT_QUERY = "from \"Events Index\" limit 100 select EventTime";

    // The Data tab's search: one row of the index's fields
    private static final RestFixtures DATA_FIXTURES = QueryFixtures.editorRoutes(QueryFixtures.resultStoreRoutes(
            RestFixtures.builder()
                    .route(QueryFixtures.SEARCH, RestReply.json(QueryFixtures.response(true,
                            QueryFixtures.tableResult("table", """
                                    [{"id": "EventTime", "name": "EventTime", "visible": true},
                                     {"id": "UserId", "name": "UserId", "visible": true}]""", """
                                    [{"values": ["2024-01-01T00:00:00.000Z", "alice"], "depth": 0}]""", 1))))))
            .build()
            .followedBy(FIXTURES);

    private IndexEditorStories() {
        // Static utility
    }

    /// Adds the stories to the registry.
    ///
    /// @param registry The registry to add to.
    public static void addTo(final StoryRegistry registry) {
        registry.component("App/Index/IndexEditor", IndexEditorStories.class)
                .layout(StoryLayout.FULLSCREEN)
                // Without Manage Index Shards: Fields (default), Settings, Documentation, Permissions
                .story("Default", context -> render(context, false))
                .withPlay(play -> {
                    for (final String label : new String[]{"Fields", "Settings", "Documentation", "Permissions"}) {
                        play.waitFor(() -> play.expect(DocEditors.tab(play, label)).toBeInTheDocument());
                    }
                    play.expect(play.queryByText("Shards", ".tab-bar--link .tab-bar__label")).toBeNull();
                    // Fields is the default tab, sorted by Name, ascending and case sensitive
                    play.waitFor(() -> play.expect(play.getByText("EventTime")).toBeInTheDocument());
                    play.expect(play.getByText("UserId")).toBeInTheDocument();
                    play.waitFor(() -> play.expect(play.spy(ScreenHarness.REQUEST_SPY)).toHaveBeenLastCalledWith(
                            RequestMatcher.post(FIND_FIELDS).withJsonBodyContaining(
                                    "{\"sortList\": [{\"id\": \"Name\", \"desc\": false, \"ignoreCase\": false}]}")
                                    .toSpyMatcher()));
                    // Clicking the ascending Name header sorts descending
                    play.click(play.getByText("Name"));
                    play.waitFor(() -> play.expect(play.spy(ScreenHarness.REQUEST_SPY)).toHaveBeenLastCalledWith(
                            RequestMatcher.post(FIND_FIELDS).withJsonBodyContaining(
                                    "{\"sortList\": [{\"id\": \"Name\", \"desc\": true, \"ignoreCase\": false}]}")
                                    .toSpyMatcher()));
                    play.click(DocEditors.tab(play, "Settings"));
                    play.expect(play.findByText("Max Docs Per Shard", "label")).toBeInTheDocument();
                    play.expect(play.getByText("Volume Group", "label")).toBeInTheDocument();
                    DocEditors.expectNoProblems(play);
                })
                // With Manage Index Shards, Shards is the first tab and selected, with Flush and
                // Delete
                .story("Shards", context -> render(context, true))
                .withPlay(play -> {
                    final Play screen = play.screen();
                    play.waitFor(() -> play.expect(play.getByText("2024-01")).toBeInTheDocument());
                    play.expect(play.getByRole("button", "Flush Selected Index Shards"))
                            .toHaveAttribute("aria-disabled", "true");
                    play.expect(play.getByRole("button", "Delete Selected Index Shards"))
                            .toHaveAttribute("aria-disabled", "true");
                    // Shards are selected with their row's tick box
                    play.click(play.within(play.getByText("2024-01").closest(StroomDom.GRID_ROW))
                            .querySelector(".tick-box"));
                    play.waitFor(() -> play.expect(play.getByRole("button", "Flush Selected Index Shards"))
                            .not().toHaveAttribute("aria-disabled"));
                    play.expect(play.getByRole("button", "Delete Selected Index Shards"))
                            .not().toHaveAttribute("aria-disabled");
                    // The info column's popup shows what isn't a column
                    play.click(play.querySelector(".icon-cell"));
                    final Play info = play.within(screen.findByText("Index UUID").closest("table"));
                    play.expect(info.getByText("Commit Document Count")).toBeInTheDocument();
                    play.expect(info.getByText("/data/index/1")).toBeInTheDocument();
                    // Commit Duration is formatted, not raw milliseconds
                    play.expect(info.queryByText("1500")).toBeNull();
                    // Dates use the user's date time pattern (the default, an ISO instant)
                    play.expect(info.getByText(TextMatch.regex(
                            "^\\d{4}-\\d{2}-\\d{2}T\\d{2}:\\d{2}:\\d{2}\\.\\d{3}(?:Z|[+-]\\d{2}:?\\d{2})$", "")))
                            .toBeInTheDocument();
                    // File Size is an IEC byte size
                    play.expect(info.queryByText("500000")).toBeNull();
                    play.expect(info.getByText("488K")).toBeInTheDocument();
                    // A shard that is not corrupt has no reason
                    play.expect(info.queryByText("Corrupt Reason")).toBeNull();
                    // A shard found corrupt says why, in its row and its info
                    play.expect(play.getByText("checksum failed (hardware problem?)", StroomDom.GRID_CELL_TEXT))
                            .toBeInTheDocument();
                    play.click(play.within(play.getByText("2023-12").closest(StroomDom.GRID_ROW))
                            .querySelector(".icon-cell"));
                    final Play corruptInfo = play.within(screen.findByText("/data/index/2", ".info-table *")
                            .closest("table"));
                    play.expect(corruptInfo.getByText("Corrupt Reason")).toBeInTheDocument();
                    play.expect(corruptInfo.getByText("checksum failed (hardware problem?)"))
                            .toBeInTheDocument();
                    DocEditors.expectNoProblems(play);
                })
                // Editing a dense vector field shows the dense vector settings
                .story("DenseVectorField", context -> render(context, false))
                .withPlay(play -> {
                    final Play screen = play.screen();
                    play.waitFor(() -> play.expect(play.getByText("Embedding")).toBeInTheDocument());
                    // FieldType.getDisplayValue() is the type's name, not spaced
                    play.expect(play.getByText("DenseVector")).toBeInTheDocument();
                    play.expect(play.queryByText("Dense Vector")).toBeNull();
                    play.click(play.getByText("Embedding"));
                    play.click(play.getByRole("button", "Edit Selected Index Field"));
                    play.waitFor(() -> play.expect(screen.getByText("Vector Similarity Function Type", "label"))
                            .toBeInTheDocument());
                    play.expect(screen.getByText("Embedding Model", "label")).toBeInTheDocument();
                    play.expect(screen.getByText("Nearest Neighbour Count", "label")).toBeInTheDocument();
                    play.expect(screen.getByText("Minimum Rerank Score", "label")).toBeInTheDocument();
                    DocEditors.expectNoProblems(play);
                })
                // OK saves a dense vector field with the settings shown: those edited and those kept
                .story("DenseVectorFieldSaved", context -> render(context, false))
                .withPlay(play -> {
                    final Play screen = play.screen();
                    play.waitFor(() -> play.expect(play.getByText("Embedding")).toBeInTheDocument());
                    play.click(play.getByText("Embedding"));
                    play.click(play.getByRole("button", "Edit Selected Index Field"));
                    play.waitFor(() -> play.expect(screen.getByText("Minimum Rerank Score", "label"))
                            .toBeInTheDocument());
                    play.clear(screen.querySelector("#rerankScoreMinimum"));
                    play.type(screen.querySelector("#rerankScoreMinimum"), "0.5");
                    play.click(screen.getByRole("button", StroomDom.button("OK")));
                    play.waitFor(() -> play.expect(play.spy(ScreenHarness.REQUEST_SPY)).toHaveBeenCalledWith(
                            RequestMatcher.put(UPDATE_FIELD).withJsonBodyContaining(
                                    "{\"fieldName\": \"Embedding\", \"indexField\": {\"denseVectorFieldConfig\":"
                                    + " {\"vectorSimilarityFunction\": \"COSINE\", \"segmentSize\": 1500,"
                                    + " \"rerankScoreMinimum\": 0.5}}}").toSpyMatcher()));
                    DocEditors.expectNoProblems(play);
                })
                // A rerank score that isn't a score is refused: OK says why under it and keeps the
                // dialog. Before, the text became the default, 0.8, and was saved
                .story("DenseVectorFieldBadScoreRefused", context -> render(context, false))
                .withPlay(play -> {
                    final Play screen = play.screen();
                    play.waitFor(() -> play.expect(play.getByText("Embedding")).toBeInTheDocument());
                    play.click(play.getByText("Embedding"));
                    play.click(play.getByRole("button", "Edit Selected Index Field"));
                    final Query score = screen.findByLabelText("Minimum Rerank Score");
                    play.clear(score);
                    play.type(score, "high");
                    play.click(screen.getByRole("button", StroomDom.button("OK")));
                    play.waitFor(() -> play.expect(screen.getByText("Must be a number from 0 to 1"))
                            .toBeInTheDocument());
                    play.expect(score).toHaveFocus();
                    play.expect(score).toHaveAttribute("aria-invalid", "true");
                    play.expect(play.spy(ScreenHarness.REQUEST_SPY)).not().toHaveBeenCalledWith(
                            RequestMatcher.put(UPDATE_FIELD).toSpyMatcher());
                    // Put right, OK saves it
                    play.clear(score);
                    play.type(score, "0.5");
                    play.click(screen.getByRole("button", StroomDom.button("OK")));
                    play.waitFor(() -> play.expect(play.spy(ScreenHarness.REQUEST_SPY)).toHaveBeenCalledWith(
                            RequestMatcher.put(UPDATE_FIELD).withJsonBodyContaining(
                                    "{\"indexField\": {\"denseVectorFieldConfig\": {\"rerankScoreMinimum\": 0.5}}}")
                                    .toSpyMatcher()));
                    DocEditors.expectNoProblems(play);
                })
                // A field that a document can have more than one value of shows so, and ticking Many
                // Values on another saves it
                .story("ManyValuesSaved", context -> render(context, false))
                .withPlay(play -> {
                    final Play screen = play.screen();
                    play.waitFor(() -> play.expect(play.getByText("Many Values")).toBeInTheDocument());
                    play.click(play.getByText("UserId"));
                    play.click(play.getByRole("button", "Edit Selected Index Field"));
                    final Query manyValues = screen.findByRole("checkbox", "Many Values");
                    play.expect(manyValues).not().toBeChecked();
                    play.click(manyValues);
                    play.click(screen.getByRole("button", StroomDom.button("OK")));
                    play.waitFor(() -> play.expect(play.spy(ScreenHarness.REQUEST_SPY)).toHaveBeenCalledWith(
                            RequestMatcher.put(UPDATE_FIELD).withJsonBodyContaining(
                                    "{\"fieldName\": \"UserId\", \"indexField\": {\"manyValues\": true}}")
                                    .toSpyMatcher()));
                    DocEditors.expectNoProblems(play);
                })
                // OK saves the similarity threshold entered, which lets the field's terms be negated
                .story("DenseVectorFieldThresholdSaved", context -> render(context, false))
                .withPlay(play -> {
                    final Play screen = play.screen();
                    play.waitFor(() -> play.expect(play.getByText("Embedding")).toBeInTheDocument());
                    play.click(play.getByText("Embedding"));
                    play.click(play.getByRole("button", "Edit Selected Index Field"));
                    final Query threshold = screen.findByLabelText("Similarity Threshold");
                    play.expect(threshold).toHaveValue("");
                    play.type(threshold, "0.75");
                    play.click(screen.getByRole("button", StroomDom.button("OK")));
                    play.waitFor(() -> play.expect(play.spy(ScreenHarness.REQUEST_SPY)).toHaveBeenCalledWith(
                            RequestMatcher.put(UPDATE_FIELD).withJsonBodyContaining(
                                    "{\"indexField\": {\"denseVectorFieldConfig\":"
                                    + " {\"vectorSimilarityFunction\": \"COSINE\", \"similarityThreshold\": 0.75}}}")
                                    .toSpyMatcher()));
                    DocEditors.expectNoProblems(play);
                })
                // A similarity threshold that isn't a number from 0 to 1, or any threshold once the
                // function is maximum inner product (whose scores go above 1), is refused: OK says
                // why under it and keeps the dialog. Blank is no threshold, which OK saves
                .story("DenseVectorFieldThresholdRefused", context -> render(context, false))
                .withPlay(play -> {
                    final Play screen = play.screen();
                    play.waitFor(() -> play.expect(play.getByText("Embedding")).toBeInTheDocument());
                    play.click(play.getByText("Embedding"));
                    play.click(play.getByRole("button", "Edit Selected Index Field"));
                    final Query threshold = screen.findByLabelText("Similarity Threshold");
                    final Query ok = screen.getByRole("button", StroomDom.button("OK"));
                    play.type(threshold, "high");
                    play.click(ok);
                    play.waitFor(() -> play.expect(screen.getByText(
                                    "The similarity threshold must be a number from 0 to 1, or blank for none."))
                            .toBeInTheDocument());
                    play.expect(threshold).toHaveFocus();
                    play.expect(threshold).toHaveAttribute("aria-invalid", "true");
                    // A number from 0 to 1 is still refused for maximum inner product
                    play.clear(threshold);
                    play.type(threshold, "0.75");
                    final Query function = screen.getByRole("combobox", "Vector Similarity Function Type");
                    play.click(function);
                    play.click(screen.findByText("Maximum inner product", ".selection-popup *"));
                    play.waitFor(() -> play.expect(function).toHaveValue("Maximum inner product"));
                    play.click(ok);
                    play.waitFor(() -> play.expect(screen.getByText(TextMatch.startingWith(
                                    "A similarity threshold cannot be used with maximum inner product")))
                            .toBeInTheDocument());
                    play.expect(threshold).toHaveFocus();
                    play.expect(play.spy(ScreenHarness.REQUEST_SPY)).not().toHaveBeenCalledWith(
                            RequestMatcher.put(UPDATE_FIELD).toSpyMatcher());
                    // Blank, OK saves it with no threshold
                    play.clear(threshold);
                    play.click(ok);
                    play.waitFor(() -> play.expect(play.spy(ScreenHarness.REQUEST_SPY)).toHaveBeenCalledWith(
                            RequestMatcher.put(UPDATE_FIELD).withJsonBodyContaining(
                                    "{\"indexField\": {\"denseVectorFieldConfig\":"
                                    + " {\"vectorSimilarityFunction\": \"MAXIMUM_INNER_PRODUCT\"}}}")
                                    .toSpyMatcher()));
                    play.expect(play.spy(ScreenHarness.REQUEST_SPY)).toHaveBeenCalledWith(
                            RequestMatcher.put(UPDATE_FIELD).withBodyContaining("\"similarityThreshold\":null")
                                    .toSpyMatcher());
                    DocEditors.expectNoProblems(play);
                })
                // The Fields tab (the default) as an editable partner for FieldsReadOnly
                .story("FieldsEditable", context -> render(context, false, false))
                .withPlay(play -> {
                    play.waitFor(() -> play.expect(play.getByText("EventTime")).toBeInTheDocument());
                    DocEditors.expectNoProblems(play);
                })
                // OK on a new field with no name says why and leaves the dialog usable (its OK and
                // Cancel once stayed disabled with no message, as the validation error went uncaught)
                .story("NewFieldWithoutName", context -> render(context, false))
                .withPlay(play -> {
                    final Play screen = play.screen();
                    play.waitFor(() -> play.expect(play.getByText("EventTime")).toBeInTheDocument());
                    play.click(play.getByRole("button", "New Index Field"));
                    final Play dialog = screen.within(screen.findByText("New Field", StroomDom.DIALOG_TITLE)
                            .closest(StroomDom.DIALOG));
                    play.click(dialog.getByRole("button", StroomDom.button("OK")));
                    play.waitFor(() -> play.expect(play.spy(ScreenHarness.ALERT_SPY))
                            .toHaveBeenCalledWith("ERROR: An index field must have a name"));
                    play.click(screen.findByRole("button", StroomDom.button("Close")));
                    // The dialog can be used again: Cancel closes it, and nothing was added
                    play.click(dialog.getByRole("button", StroomDom.button("Cancel")));
                    play.waitFor(() -> play.expect(screen.queryByText("New Field", StroomDom.DIALOG_TITLE))
                            .toBeNull());
                    play.expect(play.spy(ScreenHarness.REQUEST_SPY))
                            .not().toHaveBeenCalledWith(RequestMatcher.post("/index/v2/addField").toSpyMatcher());
                    DocEditors.expectNoUnhandledRequests(play);
                })
                // The Fields tab (the default) when the user may only view the index
                .story("FieldsReadOnly", context -> render(context, false, true))
                .withPlay(play -> {
                    play.waitFor(() -> play.expect(play.getByText("EventTime")).toBeInTheDocument());
                    play.expect(play.getByText("Read only", ".link-tab-panel__read-only-note")).toBeVisible();
                    DocEditors.expectNoProblems(play);
                })
                // The Settings tab as an editable partner for SettingsReadOnly
                .story("SettingsEditable", context -> render(context, false, false))
                .withPlay(play -> {
                    openSettings(play);
                    DocEditors.expectNoProblems(play);
                })
                // Max Docs Per Shard is an int, so a larger value is refused rather than overflowing
                .story("MaxDocsPerShardLimit", context -> render(context, false, false))
                .withPlay(play -> {
                    openSettings(play);
                    final Query maxDocs = play.getByLabelText("Max Docs Per Shard");
                    play.clear(maxDocs);
                    play.type(maxDocs, "3000000000");
                    play.tab();
                    play.expect(maxDocs).toHaveValue("1000000000");
                    // The largest int is allowed
                    play.clear(maxDocs);
                    play.type(maxDocs, "2147483647");
                    play.tab();
                    play.expect(maxDocs).toHaveValue("2147483647");
                    DocEditors.expectNoProblems(play);
                })
                // No partition is saved as NONE (#6052): it was the box's empty choice, which the
                // server turned into Month
                .story("NoPartitionSaved", context -> render(context, false, false))
                .withPlay(play -> {
                    openSettings(play);
                    play.click(play.within(play.querySelector("#indexSettingsPartitionBy"))
                            .querySelector(StroomDom.SELECTION_BOX));
                    play.click(play.screen().findByRole("option", "No partition"));
                    final Query save = play.getByRole("button", "Save");
                    play.waitFor(() -> play.expect(save).not().toHaveAttribute("aria-disabled"));
                    play.click(save);
                    play.waitFor(() -> play.expect(play.spy(ScreenHarness.REQUEST_SPY)).toHaveBeenCalledWith(
                            RequestMatcher.put("/index/v2/index-events")
                                    .withJsonBodyContaining("{\"partitionBy\": \"NONE\"}")
                                    .toSpyMatcher()));
                    DocEditors.expectNoProblems(play);
                })
                // The Settings tab when the user may only view the index
                .story("SettingsReadOnly", context -> render(context, false, true))
                .withPlay(play -> {
                    openSettings(play);
                    play.expect(play.getByText("Read only", ".link-tab-panel__read-only-note")).toBeVisible();
                    DocEditors.expectNoProblems(play);
                })
                // Reset Data, once confirmed, deletes the index's shards and says how many were
                // marked for deletion
                .story("ResetData", context -> renderWithReset(context, "2"))
                .withPlay(play -> resetData(play, "Index reset. 2 shards are marked for deletion."))
                // Reset Data on an index with no shards says there were none to delete
                .story("ResetDataNoShards", context -> renderWithReset(context, "0"))
                .withPlay(play -> resetData(play, "Index reset. It had no shards to delete."))
                // The Data tab starts with a query of the index's stored fields, the time field
                // first, and its query actions
                .story("DataTab", context -> render(context, false, false, DATA_FIXTURES))
                .withPlay(play -> {
                    final Query query = openData(play);
                    play.expect(play.getByRole("button", "Reset to Default")).toBeInTheDocument();
                    play.expect(play.getByRole("button", "Run")).toBeInTheDocument();
                    play.expect(play.getByRole("button", "Stop")).toBeInTheDocument();
                    play.expect(play.getByRole("button", "Create Dashboard")).toBeInTheDocument();
                    play.expect(query.value()).toContain(DEFAULT_QUERY);
                    DocEditors.expectNoProblems(play);
                })
                // Run searches with the query, and the table shows the rows
                .story("DataTabRun", context -> render(context, false, false, DATA_FIXTURES))
                .withPlay(play -> {
                    openData(play);
                    play.click(play.getByRole("button", "Run"));
                    play.waitFor(() -> play.expect(play.spy(ScreenHarness.REQUEST_SPY))
                            .toHaveBeenCalledWith(QueryFixtures.SEARCH.toSpyMatcher()));
                    play.waitFor(() -> play.expect(play.getByText("alice")).toBeInTheDocument());
                    DocEditors.expectNoProblems(play);
                    // Closing the editor's tab destroys the search's results on the server
                    play.run("close the editor's tab", ScreenHarness::closeShownComponents);
                    play.waitFor(() -> play.expect(play.spy(ScreenHarness.REQUEST_SPY)).toHaveBeenCalledWith(
                            RequestMatcher.post("/result-store/v1/destroy/" + RequestMatcher.PATH_WILDCARD)
                                    .toSpyMatcher()));
                })
                // Enter in the query runs it, and Reset to Default puts the default query back
                .story("DataTabEnterAndReset", context -> render(context, false, false, DATA_FIXTURES))
                .withPlay(play -> {
                    final Query query = openData(play);
                    play.clear(query);
                    play.type(query, "from \"Events Index\"{Enter}");
                    play.waitFor(() -> play.expect(play.spy(ScreenHarness.REQUEST_SPY))
                            .toHaveBeenCalledWith(QueryFixtures.SEARCH.toSpyMatcher()));
                    play.click(play.getByRole("button", "Reset to Default"));
                    play.expect(query.value()).toContain(DEFAULT_QUERY);
                    DocEditors.expectNoProblems(play);
                });
    }

    // Presses Reset Data, accepts the confirmation and expects the reset request and an info alert
    private static void resetData(final Play play, final String message) {
        final Play screen = play.screen();
        openSettings(play);
        play.click(play.getByRole("button", StroomDom.button("Reset Data")));
        final Play confirm = screen.within(screen.findByText(
                        TextMatch.startingWith("This will remove all entries from the index."))
                .closest(StroomDom.DIALOG));
        play.expect(play.spy(ScreenHarness.REQUEST_SPY)).not().toHaveBeenCalledWith(
                RequestMatcher.post(RESET).toSpyMatcher());
        play.click(confirm.getByRole("button", StroomDom.button("OK")));
        play.waitFor(() -> play.expect(play.spy(ScreenHarness.REQUEST_SPY)).toHaveBeenCalledWith(
                RequestMatcher.post(RESET).toSpyMatcher()));
        play.waitFor(() -> play.expect(play.spy(ScreenHarness.ALERT_SPY)).toHaveBeenCalledWith("INFO: " + message));
        play.expect(play.spy(ScreenHarness.ALERT_SPY)).toHaveBeenCalledTimes(1);
        // Stroom's alert shows the message
        play.expect(screen.findByText(message)).toBeInTheDocument();
        DocEditors.expectNoUnhandledRequests(play);
    }

    // As render, with the reset's reply (the number of shards marked for deletion)
    private static Widget renderWithReset(final StoryContext context, final String shardCount) {
        final RestFixtures fixtures = RestFixtures.builder()
                .post(RESET, RestReply.json(shardCount))
                .build()
                .followedBy(FIXTURES);
        return render(context, false, false, fixtures);
    }

    // Opens the Data tab and waits for its default query, which it makes once it has the fields
    private static Query openData(final Play play) {
        play.waitFor(() -> play.expect(DocEditors.tab(play, "Data")).toBeInTheDocument());
        play.click(DocEditors.tab(play, "Data"));
        final Query query = play.findByRole("textbox", "Query");
        play.waitFor(() -> play.expect(query.value()).toContain("limit 100"));
        return query;
    }

    // Opens the Settings tab and waits for its form
    private static void openSettings(final Play play) {
        play.waitFor(() -> play.expect(DocEditors.tab(play, "Settings")).toBeInTheDocument());
        play.click(DocEditors.tab(play, "Settings"));
        play.waitFor(() -> play.expect(play.getByText("Max Docs Per Shard", "label")).toBeInTheDocument());
        play.expect(play.getByText("Volume Group", "label")).toBeInTheDocument();
    }

    private static Widget render(final StoryContext context, final boolean manageShards) {
        return render(context, manageShards, false);
    }

    private static Widget render(final StoryContext context, final boolean manageShards, final boolean readOnly) {
        return render(context, manageShards, readOnly, FIXTURES);
    }

    private static Widget render(final StoryContext context,
                                 final boolean manageShards,
                                 final boolean readOnly,
                                 final RestFixtures fixtures) {
        final IndexResource resource = GWT.create(IndexResource.class);
        return DocEditors.render(context, fixtures, readOnly,
                // The app permissions: Manage Index Shards or nothing
                builder -> {
                    if (manageShards) {
                        builder.appPermissions(AppPermission.MANAGE_INDEX_SHARDS_PERMISSION);
                    } else {
                        builder.appPermissions();
                    }
                },
                (harness, injector) -> DocEditors.open(harness,
                        DOC_REF,
                        injector.getLuceneIndexEditor(),
                        DocResource.of(
                                restFactory -> restFactory.create(resource).method(res -> res.fetch(DOC_REF.getUuid())),
                                (restFactory, doc) -> restFactory.create(resource)
                                        .method(res -> res.update(doc.getUuid(), doc)))));
    }
}

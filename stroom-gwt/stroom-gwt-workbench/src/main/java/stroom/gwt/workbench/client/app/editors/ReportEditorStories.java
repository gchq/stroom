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

package stroom.gwt.workbench.client.app.editors;

import stroom.analytics.shared.ReportDoc;
import stroom.analytics.shared.ReportResource;
import stroom.docref.DocRef;
import stroom.gwt.workbench.client.app.gin.query.QueryScreenGinjector;
import stroom.gwt.workbench.client.app.query.DocumentEditors;
import stroom.gwt.workbench.client.app.query.QueryFixtures;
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
import stroom.security.shared.DocumentPermission;

import com.google.gwt.core.client.GWT;
import com.google.gwt.user.client.ui.Widget;

/// The `App/Editors/ReportEditor` stories, showing Stroom's real `ReportEditor` (a report's
/// editor tab: Query, Settings, Notifications, Execution, Documentation and Permissions) with fake
/// REST replies.
///
/// As `ReportPlugin` does, the story fetches the document (`GET /report/v1/{uuid}`), checks the
/// user may edit it and reads it into the editor. The query pane's requests are answered by
/// [QueryFixtures] (as for `App/Editors/QueryEditor`), and the Execution tab's schedules by
/// `POST /executionSchedule/v1/fetchExecutionSchedule` (none).
public final class ReportEditorStories {

    private static final DocRef DOC_REF = new DocRef(ReportDoc.TYPE, "report-1", "My Report");

    // ReportResource.fetch()
    private static final String DOC = """
            {
              "type": "Report", "uuid": "report-1", "name": "My Report",
              "query": "from index\\nselect name, count\\n",
              "timeRange": {"name": "All time"},
              "description": "# Report docs",
              "analyticProcessType": "SCHEDULED_QUERY",
              "notifications": [],
              ERROR_FEED"reportSettings": {"fileType": "EXCEL", "sendEmptyReports": true}
            }""";

    private static final String ERROR_FEED =
            "\"errorFeed\": {\"type\": \"Feed\", \"uuid\": \"feed-err\", \"name\": \"ERROR_FEED\"}, ";

    private static final RestFixtures FIXTURES = fixtures(DOC.replace("ERROR_FEED", ERROR_FEED));

    // NotificationsRevealDoesNotDirty: no error feed
    private static final RestFixtures NO_ERROR_FEED_FIXTURES = fixtures(DOC.replace("ERROR_FEED", ""));

    private ReportEditorStories() {
        // Static utility
    }

    /// Adds the stories to the registry.
    ///
    /// @param registry The registry to add to.
    public static void addTo(final StoryRegistry registry) {
        registry.component("App/Editors/ReportEditor", ReportEditorStories.class)
                .layout(StoryLayout.FULLSCREEN)
                // The report's tabs: no Shards or Duplicate Management
                .story("Default", context -> render(context, FIXTURES))
                .withPlay(play -> {
                    for (final String label : new String[]{
                            "Query", "Settings", "Notifications", "Execution", "Documentation", "Permissions"}) {
                        play.waitFor(() -> play.expect(DocumentEditors.tab(play, label)).toBeInTheDocument());
                    }
                    play.expect(play.queryByText("Shards", StroomDom.LINK_TAB_LABEL)).toBeNull();
                    play.expect(play.queryByText("Duplicate Management", StroomDom.LINK_TAB_LABEL)).toBeNull();
                    play.expect(play.getByRole("button", "Execute Query")).toBeInTheDocument();
                    DocumentEditors.expectNoProblems(play);
                })
                // Settings: the file type (Excel) and Send Empty Reports; changing the file type
                // makes the document dirty
                .story("Settings", context -> render(context, FIXTURES))
                .withPlay(play -> {
                    final Play screen = play.screen();
                    openTab(play, "Settings");
                    play.waitFor(() -> play.expect(play.getByText("File Type", "label")).toBeInTheDocument());
                    final Query fileType = fileType(play);
                    play.expect(fileType).toHaveValue("Excel");
                    play.expect(play.getByText("Send Empty Reports")).toBeInTheDocument();
                    // No time zone: the report runs in that of the user it runs as
                    play.expect(timeZone(play)).toHaveValue("User it runs as");
                    play.expect(play.getByRole("button", "Save")).toHaveAttribute("aria-disabled", "true");
                    play.click(fileType);
                    play.click(screen.findByText("Markdown", ".selection-popup *"));
                    play.waitFor(() -> play.expect(play.getByRole("button", "Save"))
                            .not().toHaveAttribute("aria-disabled"));
                    DocumentEditors.expectNoProblems(play);
                })
                // Read only: the settings can't be changed (the shared analytic settings once
                // ignored read only, so edits were made and then thrown away)
                .story("SettingsReadOnly", context -> render(context, FIXTURES, DocumentPermission.VIEW))
                .withPlay(play -> {
                    openTab(play, "Settings");
                    play.waitFor(() -> play.expect(play.getByText("File Type", "label")).toBeInTheDocument());
                    play.expect(play.within(play.getByText("File Type", "label").closest(".form-group"))
                            .querySelector(".selection-box")).toHaveClass("selection-box--read-only");
                    play.expect(play.getByRole("checkbox", "Send Empty Reports"))
                            .toHaveAttribute("aria-readonly", "true");
                    play.expect(timeZoneWrapper(play)).toHaveClass("selection-box--read-only");
                    play.expect(picker(play, "Feed For Errors")).toHaveAttribute("aria-disabled", "true");
                    play.expect(picker(play, "AI Summary Model")).toHaveAttribute("aria-disabled", "true");
                    // Text stays readable and focusable
                    play.expect(play.querySelector("#aiSummaryPrompt")).toHaveAttribute("readonly");
                    DocumentEditors.expectNoProblems(play);
                })
                // A report has no 'Include Rule Documentation'; adding a notification shows a
                // Stream row
                .story("NotificationsNoIncludeDoc", context -> render(context, FIXTURES))
                .withPlay(play -> {
                    final Play screen = play.screen();
                    // 'Feed For Errors' (and a rule's 'Include Rule Documentation') are on the
                    // Settings tab, not the Notifications tab
                    openTab(play, "Settings");
                    play.waitFor(() -> play.expect(play.getByText("Feed For Errors")).toBeInTheDocument());
                    play.expect(play.queryByText(TextMatch.containingIgnoreCase("include rule documentation")))
                            .toBeNull();
                    openTab(play, "Notifications");
                    play.click(play.findByRole("button", "New Notification"));
                    // The dialog is captioned 'Add Notification'. A new notification defaults to
                    // Stream
                    final Play dialog = AnalyticRuleEditorStories.dialog(screen, "Add Notification");
                    play.click(dialog.getByRole("button", StroomDom.button("OK")));
                    play.waitFor(() -> play.expect(play.getByText("Stream", StroomDom.GRID_CELL_TEXT))
                            .toBeInTheDocument());
                    DocumentEditors.expectNoProblems(play);
                })
                // Opening the Notifications tab doesn't make the document dirty
                .story("NotificationsRevealDoesNotDirty", context -> render(context, NO_ERROR_FEED_FIXTURES))
                .withPlay(play -> {
                    play.expect(play.findByRole("button", "Save")).toHaveAttribute("aria-disabled", "true");
                    openTab(play, "Notifications");
                    play.waitFor(() -> play.expect(play.getByRole("button", "New Notification")).toBeInTheDocument());
                    // 'Feed For Errors' is on the Settings tab, so the play shows that too
                    openTab(play, "Settings");
                    play.waitFor(() -> play.expect(play.getByText("Feed For Errors")).toBeInTheDocument());
                    play.expect(play.getByRole("button", "Save")).toHaveAttribute("aria-disabled", "true");
                    DocumentEditors.expectNoProblems(play);
                })
                // The Execution tab offers only Scheduled Query
                .story("ExecutionScheduledOnly", context -> render(context, FIXTURES))
                .withPlay(play -> {
                    final Play screen = play.screen();
                    openTab(play, "Execution");
                    play.waitFor(() -> play.expect(play.getByDisplayValue("Scheduled Query")).toBeInTheDocument());
                    play.click(play.getByDisplayValue("Scheduled Query"));
                    play.expect(screen.queryByText("Streaming")).toBeNull();
                    play.expect(screen.queryByText("Table Builder")).toBeNull();
                    DocumentEditors.expectNoProblems(play);
                })
                // Table preferences are kept on the document: hiding a column makes it dirty
                .story("TablePreferencesPersistOnTheDoc", context -> render(context, FIXTURES))
                .withPlay(play -> AnalyticRuleEditorStories.hideCountColumn(play))
                // Settings, editable, with nothing changed: the partner of SettingsReadOnly
                .story("SettingsEditable", context -> render(context, FIXTURES))
                .withPlay(play -> {
                    openTab(play, "Settings");
                    play.waitFor(() -> play.expect(play.getByText("File Type", "label")).toBeInTheDocument());
                    play.expect(fileType(play)).toHaveValue("Excel");
                    DocumentEditors.expectNoProblems(play);
                })
                // Notifications, editable: the partner of NotificationsReadOnly
                .story("NotificationsEditable", context -> render(context, FIXTURES))
                .withPlay(play -> showNotifications(play, false))
                // Notifications, read only: the partner of NotificationsEditable
                .story("NotificationsReadOnly", context -> render(context, FIXTURES, DocumentPermission.VIEW))
                .withPlay(play -> showNotifications(play, true))
                // Execution, editable: the partner of ExecutionReadOnly
                .story("ExecutionEditable", context -> render(context, FIXTURES))
                .withPlay(play -> showExecution(play, false))
                // Execution, read only: the partner of ExecutionEditable
                .story("ExecutionReadOnly", context -> render(context, FIXTURES, DocumentPermission.VIEW))
                .withPlay(play -> showExecution(play, true));
    }

    // Opens the Notifications tab and waits for its list
    private static void showNotifications(final Play play, final boolean readOnly) {
        openTab(play, "Notifications");
        play.waitFor(() -> play.expect(play.getByRole("button", "New Notification")).toBeInTheDocument());
        expectReadOnlyNote(play, readOnly);
        DocumentEditors.expectNoProblems(play);
    }

    // Opens the Execution tab and waits for the process type and its schedules
    private static void showExecution(final Play play, final boolean readOnly) {
        openTab(play, "Execution");
        play.waitFor(() -> play.expect(play.getByDisplayValue("Scheduled Query")).toBeInTheDocument());
        play.waitFor(() -> play.expect(play.getByRole("button", "New Execution Schedule")).toBeInTheDocument());
        // The schedules are sorted by name, as the header says: the list makes its columns afresh
        // when the document's read only state is first known, and they once lost the sort
        play.expect(play.querySelector("[role=\"columnheader\"][aria-sort=\"ascending\"]"))
                .toHaveTextContent(TextMatch.containing("Name"));
        expectReadOnlyNote(play, readOnly);
        DocumentEditors.expectNoProblems(play);
    }

    // A read-only document's tab says so
    private static void expectReadOnlyNote(final Play play, final boolean readOnly) {
        if (readOnly) {
            play.expect(play.getByText("Read only", ".link-tab-panel__read-only-note")).toBeVisible();
        }
    }

    private static RestFixtures fixtures(final String doc) {
        return AnalyticRuleEditorStories.analyticRoutes(DocumentEditors.decorated(RestFixtures.builder()
                                .get("/report/v1/report-1", RestReply.json(doc)),
                        "{\"type\": \"Feed\", \"uuid\": \"feed-err\", \"name\": \"ERROR_FEED\"}"))
                .build();
    }

    private static void openTab(final Play play, final String label) {
        play.waitFor(() -> play.expect(DocumentEditors.tab(play, label)).toBeInTheDocument());
        play.click(DocumentEditors.tab(play, label));
    }

    // The File Type selection box
    // The document picker in the form group with this label
    private static Query picker(final Play play, final String label) {
        return play.within(play.getByText(label, "label").closest(".form-group"))
                // The picker, not the help button (which opens a help popup)
                .querySelector("[aria-haspopup]:not(.form-group__help)");
    }

    // The Settings tab's time zone's selection box, whose wrapper is marked read only
    private static Query timeZoneWrapper(final Play play) {
        return play.within(play.getByText("Time Zone", "label").closest(".form-group"))
                .querySelector(".selection-box");
    }

    // The Settings tab's time zone's selection box
    private static Query timeZone(final Play play) {
        return play.within(play.getByText("Time Zone", "label").closest(".form-group"))
                .querySelector(StroomDom.SELECTION_BOX);
    }

    private static Query fileType(final Play play) {
        return play.within(play.getByText("File Type", "label").closest(".form-group"))
                .querySelector(StroomDom.SELECTION_BOX);
    }

    private static Widget render(final StoryContext context, final RestFixtures fixtures) {
        return render(context, fixtures, DocumentPermission.EDIT);
    }

    private static Widget render(final StoryContext context,
                                 final RestFixtures fixtures,
                                 final DocumentPermission permission) {
        final QueryScreenGinjector injector = GWT.create(QueryScreenGinjector.class);
        final ScreenHarness harness = ScreenHarness.builder(context, fixtures)
                .injector(injector)
                .uiConfig(AnalyticRuleEditorStories.UI_CONFIG)
                .build();
        harness.getSecurityContext().setDocumentPermission(permission);
        final ReportResource resource = GWT.create(ReportResource.class);
        // Opened once Stroom has started, as ReportPlugin opens a document
        harness.afterStartUp(() -> DocumentEditors.open(harness, injector.getReportEditor(), DOC_REF,
                resource, res -> res.fetch(DOC_REF.getUuid())));
        return harness.asWidget();
    }
}

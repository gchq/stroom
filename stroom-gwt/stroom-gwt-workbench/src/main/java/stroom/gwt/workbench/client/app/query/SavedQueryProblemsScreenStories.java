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

package stroom.gwt.workbench.client.app.query;

import stroom.document.client.event.OpenDocumentEvent;
import stroom.gwt.workbench.client.app.gin.content.ContentScreenGinjector;
import stroom.gwt.workbench.client.app.rest.RequestMatcher;
import stroom.gwt.workbench.client.app.rest.RestFixtures;
import stroom.gwt.workbench.client.app.rest.RestReply;
import stroom.gwt.workbench.client.app.screen.ContentStorySupport;
import stroom.gwt.workbench.client.app.screen.ScreenHarness;
import stroom.gwt.workbench.client.app.screen.StroomDom;
import stroom.gwt.workbench.framework.client.play.Play;
import stroom.gwt.workbench.framework.client.play.Query;
import stroom.gwt.workbench.framework.client.play.TextMatch;
import stroom.gwt.workbench.framework.client.story.StoryContext;
import stroom.gwt.workbench.framework.client.story.StoryLayout;
import stroom.gwt.workbench.framework.client.story.StoryRegistry;
import stroom.query.client.component.SavedQueryProblemsTabController;

import com.google.gwt.core.client.GWT;
import com.google.gwt.user.client.ui.Widget;

/// Stories of `App/Main/SavedQueryProblemsScreen`, showing Stroom's real [SavedQueryProblemsTabController] (the
/// 'Saved Query Problems' tab, on the Administration menu) with fake REST replies. The screen has no read-only
/// state: only an administrator can open it, and the server refuses anyone else.
///
/// The stories answer Stroom's `SavedQueryProblemsResource`:
///
/// | Stroom endpoint | Used for |
/// |---|---|
/// | `GET /savedQueryProblems/v1` | what the last check found, and what is running (polled while it runs) |
/// | `POST /savedQueryProblems/v1/refresh` | Check |
/// | `POST /savedQueryProblems/v1/fix` | Fix, with the selected rows' documents |
/// | `POST /savedQueryProblems/v1/fixAll` | Fix All |
///
/// The controller comes from GIN, and is shown as `SavedQueryProblemsPlugin` opens it.
public final class SavedQueryProblemsScreenStories {

    private static final String PATH = "/savedQueryProblems/v1";
    private static final String OPEN_DOCUMENT_SPY = "openDocument";

    private static final String FIX_ROW = """
            {"kind": "FIX", "docRef": {"type": "Dashboard", "uuid": "dash-1", "name": "Login failures"},
              "part": "component 'Query', expression",
              "message": "'2024-01-01' becomes 2024-01-01T00:00:00.000Z"}""";
    // A second fix in the same document as FIX_ROW
    private static final String SECOND_FIX_ROW = """
            {"kind": "FIX", "docRef": {"type": "Dashboard", "uuid": "dash-1", "name": "Login failures"},
              "part": "component 'Query', time range",
              "message": "'day()' becomes day()"}""";
    private static final String OTHER_ROWS = """
            {"kind": "ERROR", "docRef": {"type": "Query", "uuid": "query-1", "name": "Hourly counts"},
              "message": "'1M' is a period of months, so it can't be compared with a duration"},
            {"kind": "WARNING", "docRef": {"type": "Dashboard", "uuid": "dash-2", "name": "Proxy traffic"},
              "part": "component 'Table', selection filter",
              "message": "The term of 'Size' may mean something other than what its author meant"}""";
    private static final String CHECKED_FIELDS = """
            "checkedTimeMs": 1766325900000, "checkedBy": "admin", "durationMs": 123000, "complete": true""";

    // What a check found: one row of each kind
    private static final String CHECKED = "{\"problems\": [" + FIX_ROW + ", " + OTHER_ROWS + "], "
                                          + CHECKED_FIELDS + "}";
    // What a check found, with two fixes in one document
    private static final String TWO_FIXES = "{\"problems\": [" + FIX_ROW + ", " + SECOND_FIX_ROW + ", " + OTHER_ROWS
                                            + "], " + CHECKED_FIELDS + "}";
    // The same once the fix has been made
    private static final String FIXED = "{\"problems\": [" + OTHER_ROWS + "], " + CHECKED_FIELDS + "}";
    // A fix running, over what the last check found
    private static final String FIXING = "{\"problems\": [" + FIX_ROW + ", " + OTHER_ROWS + "], " + CHECKED_FIELDS
                                         + ", \"runningBy\": \"admin\", \"runningSinceMs\": 1766326000000, "
                                         + "\"runningInfo\": \"Fixing: Reading Dashboard 'Login failures', 12 "
                                         + "parts read so far\"}";
    // The first check, just started
    private static final String FIRST_CHECK = """
            {"runningBy": "admin", "runningSinceMs": 1766326000000, "runningInfo": "Checking"}""";
    // A start refused, over what the last check found
    private static final String REFUSED = "{\"problems\": [" + FIX_ROW + ", " + OTHER_ROWS + "], " + CHECKED_FIELDS
                                          + ", \"error\": \"The fixes made at start-up were running, so this "
                                          + "didn't start; try again when they have ended\"}";
    // A check that failed, over what the last one found
    private static final String FAILED = "{\"problems\": [" + OTHER_ROWS + "], " + CHECKED_FIELDS
                                         + ", \"error\": \"Checking failed: Database gone\"}";

    private SavedQueryProblemsScreenStories() {
        // Static utility
    }

    /// Adds the stories to the registry.
    ///
    /// @param registry The registry to add to.
    public static void addTo(final StoryRegistry registry) {
        registry.component("App/Main/SavedQueryProblemsScreen", SavedQueryProblemsScreenStories.class)
                .layout(StoryLayout.FULLSCREEN)
                // What the last check found: a row of each kind, the status line, Open and the filter
                .story("Problems", context -> render(context, fixed(CHECKED), false))
                .withPlay(play -> {
                    play.findByText("Login failures");
                    play.expect(play.getByText("Hourly counts")).toBeInTheDocument();
                    play.expect(play.getByText("Proxy traffic")).toBeInTheDocument();
                    play.expect(play.getByText(TextMatch.containing("by admin, in "))).toBeInTheDocument();
                    play.expect(play.getByText(TextMatch.containing(": 1 can be fixed, 1 error and 1 warning")))
                            .toBeInTheDocument();
                    // Nothing is selected, so only Check and Fix All can be pressed
                    play.expect(play.getByTitle("Fix Selected")).toHaveAttribute("aria-disabled");
                    play.expect(play.getByTitle("Open Selected Document")).toHaveAttribute("aria-disabled");
                    play.expect(play.getByTitle("Fix All")).not().toHaveAttribute("aria-disabled");
                    // An error can be opened but not fixed
                    play.click(play.getByText("Hourly counts"));
                    final Query open = play.getByTitle("Open Selected Document");
                    play.waitFor(() -> play.expect(open).not().toHaveAttribute("aria-disabled"));
                    play.expect(play.getByTitle("Fix Selected")).toHaveAttribute("aria-disabled");
                    play.click(open);
                    play.expect(play.spy(OPEN_DOCUMENT_SPY)).toHaveBeenCalledWith("Query Hourly counts");
                    // A column's word narrows the list to that column's matches
                    play.type(play.getByPlaceholderText("Filter, e.g. kind:error type:dashboard"), "kind:warning");
                    play.waitFor(3000, () -> play.expect(play.queryByText("Login failures")).toBeNull());
                    play.expect(play.getByText("Proxy traffic")).toBeInTheDocument();
                    ContentStorySupport.expectNoProblems(play);
                })
                // Nothing checked yet: Check starts a check, and the list fills once it has ended
                .story("NotChecked", SavedQueryProblemsScreenStories::renderFirstCheck)
                .withPlay(play -> {
                    play.findByText("Not checked yet: Check looks at every saved query");
                    play.expect(play.getByTitle("Fix All")).toHaveAttribute("aria-disabled");
                    play.click(play.getByTitle("Check Every Saved Query"));
                    play.waitFor(() -> play.expect(play.spy(ScreenHarness.REQUEST_SPY)).toHaveBeenCalledWith(
                            RequestMatcher.post(PATH + "/refresh").toSpyMatcher()));
                    // While the first check runs, the list says it fills once the check ends
                    play.findByText("Nothing to show until the check ends");
                    play.expect(play.getByTitle("Check Every Saved Query")).toHaveAttribute("aria-disabled");
                    // It asks how far it has got until the check has ended
                    play.waitFor(10000, () -> play.expect(play.getByText("Login failures")).toBeInTheDocument());
                    play.expect(play.getByTitle("Check Every Saved Query")).not().toHaveAttribute("aria-disabled");
                    ContentStorySupport.expectNoProblems(play);
                })
                // A fix is running: what it is doing is shown, and nothing more can be started
                .story("Running", context -> render(context, fixed(FIXING), false))
                .withPlay(play -> {
                    play.findByText(TextMatch.containing("Fixing (started by admin at "));
                    // How far it has got is shown apart from the status, which is announced
                    play.expect(play.getByText("Reading Dashboard 'Login failures', 12 parts read so far"))
                            .toBeInTheDocument();
                    play.expect(play.getByTitle("Check Every Saved Query")).toHaveAttribute("aria-disabled");
                    play.expect(play.getByTitle("Fix All")).toHaveAttribute("aria-disabled");
                    // A row can be selected and opened, but not fixed
                    play.click(play.getByText("Login failures"));
                    play.waitFor(() -> play.expect(play.getByTitle("Open Selected Document"))
                            .not().toHaveAttribute("aria-disabled"));
                    play.expect(play.getByTitle("Fix Selected")).toHaveAttribute("aria-disabled");
                    ContentStorySupport.expectNoProblems(play);
                })
                // Fix, confirmed: the selected row's document is fixed, its row goes, and the row now in its
                // place is selected, so Open can be pressed
                .story("FixSelectsNext", context -> render(context, fixing(PATH + "/fix"), true))
                .withPlay(play -> {
                    final Play screen = play.screen();
                    play.click(play.findByText("Login failures"));
                    final Query fix = play.getByTitle("Fix Selected");
                    play.waitFor(() -> play.expect(fix).not().toHaveAttribute("aria-disabled"));
                    play.click(fix);
                    final Play confirm = dialogWith(screen, "selected rows' documents: 1 part in 1 document");
                    play.click(confirm.getByRole("button", StroomDom.button("OK")));
                    play.waitFor(() -> play.expect(play.spy(ScreenHarness.REQUEST_SPY)).toHaveBeenCalledWith(
                            RequestMatcher.post(PATH + "/fix")
                                    .withJsonBodyContaining("[{\"type\": \"Dashboard\", \"uuid\": \"dash-1\"}]")
                                    .toSpyMatcher()));
                    play.waitFor(6000, () -> play.expect(play.queryByText("Login failures")).toBeNull());
                    // The row now first, in place of the one fixed, is selected
                    play.waitFor(() -> play.expect(play.getByText("Hourly counts").closest(StroomDom.GRID_ROW))
                            .toHaveAttribute("aria-selected", "true"));
                    play.expect(play.getByTitle("Open Selected Document")).not().toHaveAttribute("aria-disabled");
                    ContentStorySupport.expectNoProblems(play);
                })
                // Fix, cancelled: nothing is sent
                .story("FixCancelled", context -> render(context, fixed(CHECKED), true))
                .withPlay(play -> {
                    final Play screen = play.screen();
                    play.click(play.findByText("Login failures"));
                    final Query fix = play.getByTitle("Fix Selected");
                    play.waitFor(() -> play.expect(fix).not().toHaveAttribute("aria-disabled"));
                    play.click(fix);
                    final Play confirm = dialogWith(screen, "selected rows' documents: 1 part in 1 document");
                    play.click(confirm.getByRole("button", StroomDom.button("Cancel")));
                    play.expect(play.spy(ScreenHarness.REQUEST_SPY)).not().toHaveBeenCalledWith(
                            RequestMatcher.post(PATH + "/fix").toSpyMatcher());
                    play.expect(play.getByText("Login failures")).toBeInTheDocument();
                    ContentStorySupport.expectNoProblems(play);
                })
                // Fix of one of two fixes in a document: the confirmation counts both, as both are made
                .story("FixCountsWholeDocument", context -> render(context, fixed(TWO_FIXES), true))
                .withPlay(play -> {
                    final Play screen = play.screen();
                    play.click(play.findByText("'day()' becomes day()"));
                    final Query fix = play.getByTitle("Fix Selected");
                    play.waitFor(() -> play.expect(fix).not().toHaveAttribute("aria-disabled"));
                    play.click(fix);
                    final Play confirm = dialogWith(screen, "selected rows' documents: 2 parts in 1 document");
                    play.click(confirm.getByRole("button", StroomDom.button("Cancel")));
                    ContentStorySupport.expectNoProblems(play);
                })
                // A poll that fails while a fix runs: the screen says so, and keeps asking until the fix ends
                .story("PollFails", SavedQueryProblemsScreenStories::renderPollFails)
                .withPlay(play -> {
                    play.findByText(TextMatch.containing("Fixing (started by admin at "));
                    play.waitFor(6000, () -> play.expect(play.getByText(TextMatch.containing(
                            "Unable to fetch what was found"))).toBeInTheDocument());
                    play.waitFor(10000, () -> play.expect(play.queryByText("Login failures")).toBeNull());
                    play.expect(play.queryByText(TextMatch.containing("Unable to fetch what was found"))).toBeNull();
                    play.expect(play.getByTitle("Check Every Saved Query")).not().toHaveAttribute("aria-disabled");
                    ContentStorySupport.expectNoProblems(play);
                })
                // A start refused, as the fixes made at start-up hold the lock: nothing runs, and it says why
                .story("Refused", context -> render(context, RestFixtures.builder()
                        .get(PATH, RestReply.json(CHECKED))
                        .post(PATH + "/refresh", RestReply.json(REFUSED))
                        .build(), false))
                .withPlay(play -> {
                    play.findByText("Login failures");
                    play.click(play.getByTitle("Check Every Saved Query"));
                    play.findByText(TextMatch.containing("The fixes made at start-up were running"));
                    play.expect(play.getByTitle("Check Every Saved Query")).not().toHaveAttribute("aria-disabled");
                    play.expect(play.getByText("Login failures")).toBeInTheDocument();
                    ContentStorySupport.expectNoProblems(play);
                })
                // A check found nothing: the list says so
                .story("NoProblems", context -> render(context, fixed("{\"problems\": [], " + CHECKED_FIELDS + "}"),
                        false))
                .withPlay(play -> {
                    play.findByText("No problems found");
                    play.expect(play.getByText(TextMatch.containing(": 0 can be fixed, 0 errors and 0 warnings")))
                            .toBeInTheDocument();
                    play.expect(play.getByTitle("Fix All")).toHaveAttribute("aria-disabled");
                    ContentStorySupport.expectNoProblems(play);
                })
                // Fix All, confirmed: every fix is made, needing no selection
                .story("FixAll", context -> render(context, fixing(PATH + "/fixAll"), true))
                .withPlay(play -> {
                    final Play screen = play.screen();
                    play.findByText("Login failures");
                    play.click(play.getByTitle("Fix All"));
                    final Play confirm = dialogWith(screen, "Fix everything that can be fixed: 1 part in 1 document");
                    play.click(confirm.getByRole("button", StroomDom.button("OK")));
                    play.waitFor(() -> play.expect(play.spy(ScreenHarness.REQUEST_SPY)).toHaveBeenCalledWith(
                            RequestMatcher.post(PATH + "/fixAll").toSpyMatcher()));
                    play.waitFor(6000, () -> play.expect(play.queryByText("Login failures")).toBeNull());
                    play.expect(play.getByTitle("Fix All")).toHaveAttribute("aria-disabled");
                    ContentStorySupport.expectNoProblems(play);
                })
                // A check that failed: what was found before is shown, with why it failed
                .story("Failed", context -> render(context, fixed(FAILED), false))
                .withPlay(play -> {
                    play.findByText("Checking failed: Database gone");
                    play.expect(play.getByText("Hourly counts")).toBeInTheDocument();
                    ContentStorySupport.expectNoProblems(play);
                });
    }

    // Always the same result.
    private static RestFixtures fixed(final String result) {
        return RestFixtures.builder()
                .get(PATH, RestReply.json(result))
                .build();
    }

    // The checked result until the given fix is asked for, then a fix running, then the fixed result.
    private static RestFixtures fixing(final String fixPath) {
        final boolean[] fixed = {false};
        return RestFixtures.builder()
                .get(PATH, request -> RestReply.json(fixed[0]
                        ? FIXED
                        : CHECKED))
                .post(fixPath, request -> {
                    fixed[0] = true;
                    return RestReply.json(FIXING);
                })
                .build();
    }

    private static Widget renderFirstCheck(final StoryContext context) {
        // Not checked until Check is pressed, then running until the first poll, which finds it checked
        final boolean[] started = {false};
        final RestFixtures fixtures = RestFixtures.builder()
                .get(PATH, request -> RestReply.json(started[0]
                        ? CHECKED
                        : "{}"))
                .post(PATH + "/refresh", request -> {
                    started[0] = true;
                    return RestReply.json(FIRST_CHECK);
                })
                .build();
        return render(context, fixtures, false);
    }

    private static Widget renderPollFails(final StoryContext context) {
        // Running when opened, then a poll that fails, then the fix has ended
        final int[] gets = {0};
        final RestFixtures fixtures = RestFixtures.builder()
                .get(PATH, request -> {
                    gets[0]++;
                    if (gets[0] == 1) {
                        return RestReply.json(FIXING);
                    }
                    return gets[0] == 2
                            ? RestReply.error(502, "Bad gateway")
                            : RestReply.json(FIXED);
                })
                .build();
        return render(context, fixtures, false);
    }

    private static Widget render(final StoryContext context, final RestFixtures fixtures, final boolean realAlerts) {
        final ContentScreenGinjector injector = GWT.create(ContentScreenGinjector.class);
        final ScreenHarness.Builder builder = ScreenHarness.builder(context, fixtures).injector(injector);
        if (realAlerts) {
            builder.realAlerts();
        }
        final ScreenHarness harness = builder.build();
        harness.fn(OPEN_DOCUMENT_SPY);
        harness.addRegistration(harness.getEventBus().addHandler(OpenDocumentEvent.getType(), event ->
                harness.spy(OPEN_DOCUMENT_SPY, event.getDocRef().getType() + " " + event.getDocRef().getName())));
        // Shown as SavedQueryProblemsPlugin opens it, once Stroom has started
        harness.afterStartUp(() -> harness.show(injector.getSavedQueryProblemsTabController()));
        return harness.asWidget();
    }

    // The dialog showing the given text, e.g. a confirmation
    private static Play dialogWith(final Play screen, final String text) {
        return screen.within(screen.findByText(TextMatch.containing(text)).closest(StroomDom.DIALOG));
    }
}

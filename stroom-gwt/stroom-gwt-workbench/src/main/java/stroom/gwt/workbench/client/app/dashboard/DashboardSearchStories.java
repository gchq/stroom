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


package stroom.gwt.workbench.client.app.dashboard;

import stroom.gwt.workbench.client.app.editors.DocEditors;
import stroom.gwt.workbench.client.app.query.QueryFixtures;
import stroom.gwt.workbench.client.app.rest.RecordedRequest;
import stroom.gwt.workbench.client.app.rest.RequestMatcher;
import stroom.gwt.workbench.client.app.rest.RestFixtures;
import stroom.gwt.workbench.client.app.rest.RestReply;
import stroom.gwt.workbench.client.app.screen.ScreenHarness;
import stroom.gwt.workbench.client.app.screen.StroomDom;
import stroom.gwt.workbench.client.widgets.query.ConditionFixture;
import stroom.gwt.workbench.client.widgets.query.FieldValuesFixture;
import stroom.gwt.workbench.framework.client.play.Play;
import stroom.gwt.workbench.framework.client.play.Query;
import stroom.gwt.workbench.framework.client.play.Spy;
import stroom.gwt.workbench.framework.client.play.TextMatch;
import stroom.gwt.workbench.framework.client.play.Value;
import stroom.gwt.workbench.framework.client.story.StoryLayout;
import stroom.gwt.workbench.framework.client.story.StoryRegistry;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

/// The searching stories of `App/Editors/DashboardEditor` (see `DashboardEditorStories`): a
/// dashboard's Query, Embedded Query and input components running Stroom's real searches
/// (`SearchModel`, `QueryModel`) against fake replies.
///
/// | Stroom endpoint | Used for |
/// |---|---|
/// | `POST /dashboard/v1/search/{node}` | a Query component's search |
/// | `POST /query/v1/search/{node}` | an Embedded Query's search |
/// | `POST /result-store/v1/destroy/{node}` | destroying a search's results |
/// | `POST /dataSource/v1/findFields` | a data source's fields |
/// | `GET /wordList/v1/{dictionaryUuid}` | a dictionary's words |
public final class DashboardSearchStories {

    // The term value picker's request for a field's most common values
    private static final String FIELD_VALUES = "/suggest/v1/fieldValues";
    private static final ConditionFixture NAME_CONDITIONS = new ConditionFixture(Set.of("Name"));

    private DashboardSearchStories() {
        // Static utility
    }

    /// Adds the stories to the registry.
    ///
    /// @param registry The registry to add to.
    public static void addTo(final StoryRegistry registry) {
        registry.component(DashboardSupport.TITLE, DashboardSearchStories.class)
                .layout(StoryLayout.FULLSCREEN)
                // A query with no data source that queries on open warns, without a click
                .story("NoDataSourceWarnsOnAutoRun", DashboardSupport.story(DashboardDocs.NO_DATASOURCE_DASHBOARD,
                        routes -> {
                        }))
                .withPlay(play -> {
                    DashboardPlays.opened(play);
                    play.findByText("The Query", DashboardPlays.COMPONENT_TAB);
                    // The warning is Stroom's alert dialog
                    play.screen().findByText("No data source has been chosen to search");
                    play.expect(play.spy(ScreenHarness.ALERT_SPY))
                            .toHaveBeenCalledWith("WARN: No data source has been chosen to search");
                    play.expect(play.spy(ScreenHarness.UNHANDLED_REQUEST_SPY)).not().toHaveBeenCalled();
                })
                // Closing the window destroys the search's result store, saying why
                .story("WindowCloseDestroysStore", DashboardSupport.story(DashboardDocs.WINDOW_CLOSE_DASHBOARD,
                        routes -> {
                        }))
                .withPlay(play -> {
                    DashboardPlays.opened(play);
                    // The table is the panel's second tab, which Stroom only shows when it is
                    // selected, so the play waits for the search's reply instead
                    play.waitFor(() -> play.expect(play.spy(ScreenHarness.REQUEST_SPY)).toHaveBeenCalledWith(
                            DashboardSupport.SEARCH.toSpyMatcher()));
                    DashboardPlays.closeWindow(play);
                    play.waitFor(() -> play.expect(play.spy(ScreenHarness.REQUEST_SPY)).toHaveBeenCalledWith(
                            RequestMatcher.post("/result-store/v1/destroy/" + RequestMatcher.PATH_WILDCARD)
                                    .withJsonBodyContaining("{\"destroyReason\": \"WINDOW_CLOSE\"}")
                                    .toSpyMatcher()));
                    DashboardPlays.expectNoProblems(play);
                })
                // The embedded query runs its search and shows the results
                .story("RunEmbeddedQuery", DashboardSupport.story(DashboardDocs.DASHBOARD_DOC, routes -> {
                }))
                .withPlay(play -> {
                    DashboardPlays.opened(play);
                    DashboardPlays.runAll(play);
                    play.waitFor(() -> play.expect(DashboardPlays.header(play, "Name")).toBeInTheDocument());
                    play.expect(play.getByText("alpha")).toBeInTheDocument();
                    play.expect(play.getByText("beta")).toBeInTheDocument();
                    DashboardPlays.expectNoProblems(play);
                })
                // Running the Query component's search gives the linked table its result
                .story("QueryDrivesTable", DashboardSupport.story(DashboardDocs.QUERY_TABLE_DASHBOARD, routes -> {
                }))
                .withPlay(play -> {
                    DashboardPlays.opened(play);
                    play.expect(DashboardPlays.tab(play, "The Query")).toBeInTheDocument();
                    play.expect(DashboardPlays.tab(play, "The Table")).toBeInTheDocument();
                    DashboardPlays.runQuery(play, 0);
                    play.waitFor(() -> play.expect(DashboardPlays.header(play, "Name")).toBeInTheDocument());
                    play.waitFor(() -> play.expect(play.getByText("alpha")).toBeInTheDocument());
                    play.expect(play.getByText("beta")).toBeInTheDocument();
                    DashboardPlays.expectNoProblems(play);
                })
                // A query that queries on open runs without a click
                .story("QueryOnOpen", DashboardSupport.story(DashboardDocs.QUERY_ON_OPEN_DASHBOARD, routes -> {
                }))
                .withPlay(play -> {
                    DashboardPlays.opened(play);
                    play.waitFor(() -> play.expect(play.getByText("alpha")).toBeInTheDocument());
                    play.expect(play.getByText("beta")).toBeInTheDocument();
                    DashboardPlays.expectNoProblems(play);
                })
                // A saved expression shows without the data source's fields being fetched
                .story("QueryFieldsLoadOnDemand", DashboardSupport.story(DashboardDocs.QUERY_FIELDS_DASHBOARD,
                        routes -> {
                        }))
                .withPlay(play -> {
                    DashboardPlays.opened(play);
                    play.waitFor(() -> play.expect(play.getByText("Name = alpha")).toBeInTheDocument());
                    play.expect(play.spy(ScreenHarness.REQUEST_SPY)).not().toHaveBeenCalledWith(
                            RequestMatcher.post("/dataSource/v1/findFields").toSpyMatcher());
                    DashboardPlays.expectNoProblems(play);
                })
                // Enter in a term's value runs the query, which gives the table its result
                .story("EnterInTermRunsQuery", DashboardSupport.story(DashboardDocs.QUERY_FIELDS_DASHBOARD,
                        // The data source's fields, for the term's field list: its Name
                        routes -> routes.route(RequestMatcher.post("/dataSource/v1/findFields"), RestReply.json(
                                "{\"values\": [{\"fldName\": \"Name\", \"fldType\": \"TEXT\"}], "
                                + "\"pageResponse\": {\"offset\": 0, \"length\": 1, \"total\": 1, "
                                + "\"exact\": true}}"))
                                // The value's suggestions: none
                                .route(RequestMatcher.post("/suggest/v1"),
                                        RestReply.json("{\"list\": [], \"cacheable\": false}"))))
                .withPlay(play -> {
                    DashboardPlays.opened(play);
                    play.click(play.findByText("Name = alpha"));
                    final Query value = play.querySelector(".term-editor__item [aria-label='Value']");
                    play.waitFor(() -> play.expect(value).toBeVisible());
                    play.click(value);
                    play.keyboard("{Enter}");
                    play.waitFor(() -> play.expect(play.getByText("alpha", StroomDom.GRID_CELL_TEXT))
                            .toBeInTheDocument());
                    DashboardPlays.expectNoProblems(play);
                })
                // Enter in a condition just typed runs the query once Stroom has read the condition,
                // rather than refusing it as still being read
                .story("EnterInConditionRunsQuery", DashboardSupport.story(DashboardDocs.QUERY_FIELDS_DASHBOARD,
                        routes -> routes.route(RequestMatcher.post("/dataSource/v1/findFields"), RestReply.json(
                                "{\"values\": [{\"fldName\": \"Name\", \"fldType\": \"TEXT\"}], "
                                + "\"pageResponse\": {\"offset\": 0, \"length\": 1, \"total\": 1, "
                                + "\"exact\": true}}"))
                                .route(RequestMatcher.post(ConditionFixture.READ_CONDITION),
                                        request -> NAME_CONDITIONS.read(request.getBody()))))
                .withPlay(play -> {
                    DashboardPlays.opened(play);
                    play.findByText("Name = alpha");
                    play.click(play.getByTitle("Add Condition"));
                    final Query box = play.screen().getByRole("textbox", "Condition, in StroomQL");
                    play.waitFor(() -> play.expect(box).toHaveValue(""));
                    play.click(box);
                    play.type(box, "lowerCase(Name) = 'alpha'");
                    play.keyboard("{Enter}");
                    play.waitFor(() -> play.expect(play.getByText("alpha", StroomDom.GRID_CELL_TEXT))
                            .toBeInTheDocument());
                    DashboardPlays.expectNoProblems(play);
                })
                // A field whose data source lists its values and offers query options (as an
                // Elasticsearch keyword field does) gives its term Pick Value and Query Options. The
                // picker counts values within the dashboard's time range and the query's expression
                .story("TermValuePicker", DashboardSupport.story(DashboardDocs.VALUE_PICKER_DASHBOARD,
                        DashboardSearchStories::valuePickerRoutes))
                .withPlay(play -> {
                    DashboardPlays.opened(play);
                    play.click(play.findByText("Name = alpha"));
                    play.click(play.screen().findByRole("button", "Pick Value"));
                    play.click(play.screen().findByRole("option", "beta"));
                    play.waitFor(() -> play.expect(play.querySelector(".term-editor__item [aria-label='Value']"))
                            .toHaveValue("beta"));
                    play.expect(play.spy(ScreenHarness.REQUEST_SPY)).toHaveBeenCalledWith(
                            RequestMatcher.post(FIELD_VALUES).withJsonBodyContaining("""
                                    {"field": {"fldName": "Name"},
                                      "timeRange": {"name": "Last hour"},
                                      "expression": {"children": [
                                        {"field": "Name", "condition": "EQUALS", "value": "alpha"}]}}""")
                                    .toSpyMatcher());
                    DashboardPlays.expectNoProblems(play);
                })
                // A term's query options, set in its dialog, go to the search with the term
                .story("TermQueryOptionsInSearch", DashboardSupport.story(DashboardDocs.VALUE_PICKER_DASHBOARD,
                        DashboardSearchStories::valuePickerRoutes))
                .withPlay(play -> {
                    DashboardPlays.opened(play);
                    play.click(play.findByText("Name = alpha"));
                    final Play screen = play.screen();
                    play.click(screen.findByRole("button", "Query Options"));
                    final Play dialog = screen.within(screen.findByText("Query Options - Name", StroomDom.DIALOG_TITLE)
                            .closest(StroomDom.DIALOG));
                    play.click(dialog.getByRole("checkbox", "Case-insensitive"));
                    play.click(dialog.getByRole("button", StroomDom.button("OK")));
                    play.waitFor(() -> play.expect(screen.findByRole("button", "Query Options (Changed)"))
                            .toBeInTheDocument());
                    DashboardPlays.runQuery(play, 0);
                    play.waitFor(() -> play.expect(play.spy(ScreenHarness.REQUEST_SPY)).toHaveBeenCalledWith(
                            DashboardSupport.SEARCH.withBodyContaining("\"caseInsensitive\":\"true\"").toSpyMatcher()));
                    DashboardPlays.expectNoProblems(play);
                })
                // The dashboard toolbar's Execute Query runs every query
                .story("RunAllQueries", DashboardSupport.story(DashboardDocs.QUERY_TABLE_DASHBOARD, routes -> {
                }))
                .withPlay(play -> {
                    DashboardPlays.opened(play);
                    DashboardPlays.runAll(play);
                    play.waitFor(() -> play.expect(play.spy(ScreenHarness.REQUEST_SPY)).toHaveBeenCalledWith(
                            DashboardSupport.SEARCH
                                    .withBody("asks for t1's results",
                                            body -> DashboardPlays.componentIds(body).contains("t1"))
                                    .toSpyMatcher()));
                    DashboardPlays.expectNoProblems(play);
                })
                // While a query runs, the toolbar's toggle stops every query
                .story("RunStopToggle", DashboardSupport.story(DashboardDocs.QUERY_TABLE_DASHBOARD,
                        routes -> routes.route(DashboardSupport.SEARCH,
                                RestReply.json(QueryFixtures.response(false, QueryFixtures.tableResult("t1",
                                        "[" + DashboardDocs.NAME_FIELD + "]",
                                        "[{\"values\": [\"alpha\"], \"depth\": 0}]", 1))),
                                // Later polls hang, so the search keeps running until it is stopped
                                RestReply.json(DashboardSupport.alphaBetaResponse("t1")).delayed(600_000))))
                .withPlay(play -> {
                    DashboardPlays.opened(play);
                    DashboardPlays.runAll(play);
                    play.waitFor(() -> play.expect(DashboardPlays.toolbarButton(play, "Stop Query"))
                            .toBeInTheDocument());
                    play.click(DashboardPlays.toolbarButton(play, "Stop Query"));
                    play.waitFor(() -> play.expect(DashboardPlays.toolbarButton(play, "Execute Query"))
                            .toBeInTheDocument());
                    DashboardPlays.expectNoProblems(play);
                })
                // The parameters of the link that opened the dashboard are sent with its searches
                .story("LinkParams", DashboardSupport.story(DashboardDocs.LINK_PARAM_DASHBOARD,
                        routes -> routes.route(QueryFixtures.SEARCH, RestReply.json(QueryFixtures.response(true))),
                        options -> options.linkParams("env=prod other=x")))
                .withPlay(play -> {
                    DashboardPlays.opened(play);
                    DashboardPlays.runAll(play);
                    play.waitFor(() -> play.expect(play.spy(ScreenHarness.REQUEST_SPY)).toHaveBeenCalledWith(
                            QueryFixtures.SEARCH
                                    .withBody("has the link's params", body ->
                                            "prod".equals(DashboardPlays.param(body, "env"))
                                            && "x".equals(DashboardPlays.param(body, "other")))
                                    .toSpyMatcher()));
                    DashboardPlays.expectNoProblems(play);
                })
                // An Embedded Query's selection filter is sent as its table's aggregate filter
                .story("EmbeddedQuerySelectionFilter", DashboardSupport.story(DashboardDocs.SELECTION_FILTER_DASHBOARD,
                        routes -> routes.route(QueryFixtures.SEARCH, RestReply.json(QueryFixtures.response(true)))))
                .withPlay(play -> {
                    DashboardPlays.opened(play);
                    DashboardPlays.runAll(play);
                    // The static filter (Status = OPEN) is sent with the first search (it was once
                    // only applied when the dashboard's context changed after the table existed)
                    play.waitFor(() -> play.expect(play.spy(ScreenHarness.REQUEST_SPY)).toHaveBeenCalledWith(
                            QueryFixtures.SEARCH
                                    .withBody("the selection filter Status = OPEN", body -> body != null
                                            && body.contains("\"selectionFilter\":{")
                                            && body.contains("\"field\":\"Status\"")
                                            && body.contains("\"value\":\"OPEN\""))
                                    .toSpyMatcher()));
                    DashboardPlays.expectNoProblems(play);
                })
                // A Text Input's value is a parameter of the searches
                .story("InputDrivesQuery", DashboardSupport.story(DashboardDocs.INPUT_DRIVEN_DASHBOARD,
                        routes -> routes.route(DashboardSupport.SEARCH, request -> {
                            final String name = DashboardPlays.param(request.getBody(), "name");
                            return RestReply.json(DashboardSupport.tableResponse("t1", "[" + DashboardDocs.NAME_FIELD
                                                                                       + "]",
                                    name != null
                                            ? "[{\"values\": [\"param name = " + name + "\"], \"depth\": 0}]"
                                            : "[]",
                                    name != null
                                            ? 1
                                            : 0));
                        })))
                .withPlay(play -> {
                    DashboardPlays.opened(play);
                    play.expect(DashboardPlays.tab(play, "Name Filter")).toBeInTheDocument();
                    DashboardPlays.runQuery(play, 0);
                    play.waitFor(() -> play.expect(play.getByText("param name = alpha")).toBeInTheDocument());
                    // A plain parameter change applies to the next search
                    play.clear(play.querySelector(".dashboard-input input"));
                    play.type(play.querySelector(".dashboard-input input"), "omega");
                    // The text box reports its value when it loses the focus
                    play.tab();
                    DashboardPlays.runQuery(play, 0);
                    play.waitFor(() -> play.expect(play.getByText("param name = omega")).toBeInTheDocument());
                    DashboardPlays.expectNoProblems(play);
                })
                // Selecting a master table's row re-runs the detail query with the selection
                .story("SelectionDrivesQuery", DashboardSupport.story(DashboardDocs.SELECTION_DRIVEN_DASHBOARD,
                        DashboardSearchStories::selectionDrivenRoutes))
                .withPlay(play -> {
                    DashboardPlays.opened(play);
                    play.expect(DashboardPlays.tab(play, "Master Table")).toBeInTheDocument();
                    play.expect(DashboardPlays.tab(play, "Detail Table")).toBeInTheDocument();
                    play.waitFor(() -> play.expect(play.querySelectorAll(DashboardPlays.QUERY_RUN_BUTTON))
                            .toHaveLength(2));
                    runMaster(play);
                    play.expect(play.queryByText("detail for alpha")).toBeNull();
                    play.click(play.getByText("alpha"));
                    play.waitFor(() -> play.expect(play.getByText("detail for alpha")).toBeInTheDocument());
                    expectSearchesComplete(play);
                    DashboardPlays.expectNoProblems(play);
                })
                // The current selection's dialog lists the dashboard's parameters and selections
                .story("CurrentSelectionPopup", DashboardSupport.story(DashboardDocs.SELECTION_DRIVEN_DASHBOARD,
                        DashboardSearchStories::selectionDrivenRoutes))
                .withPlay(play -> {
                    DashboardPlays.opened(play);
                    final Play screen = play.screen();
                    play.waitFor(() -> play.expect(play.querySelectorAll(DashboardPlays.QUERY_RUN_BUTTON))
                            .toHaveLength(2));
                    runMaster(play);
                    play.click(play.getByText("alpha"));
                    // Not offered outside design mode
                    play.expect(play.queryByRole("button", "View Current Selection")).toBeNull();
                    DashboardPlays.designMode(play, true);
                    play.click(play.getByRole("button", "View Current Selection"));
                    final Play dialog = DashboardPlays.dialog(screen, "Current Selection");
                    play.expect(dialog.getByText("Time Range")).toBeInTheDocument();
                    play.expect(dialog.getByText("${timeRange.from}")).toBeInTheDocument();
                    // Stroom heads a component's block with its name and id
                    play.expect(dialog.getByText("Master Table (t1)")).toBeInTheDocument();
                    play.waitFor(() -> play.expect(dialog.getByText("${component.t1.selection.Name}"))
                            .toBeInTheDocument());
                    play.expect(dialog.getAllByText("alpha").count()).toBeGreaterThan(0);
                    DashboardPlays.expectNoProblems(play);
                })
                // A Table Filter's values are expanded in a query's expression
                .story("TableFilterDrivesQuery", DashboardSupport.story(DashboardDocs.TABLE_FILTER_DASHBOARD,
                        DashboardSearchStories::tableFilterRoutes))
                .withPlay(play -> {
                    DashboardPlays.opened(play);
                    final Play screen = play.screen();
                    // The Table Filter is a list of the column's values to tick
                    // (ColumnValuesFilterController), so the play chooses 'red' and 'green' there;
                    // the values are the table's, so the query is run first. Each step waits for the
                    // one before to take effect (under load a click could land while the list was
                    // still being refreshed by the first query's results)
                    DashboardPlays.runQuery(play, 0);
                    play.waitFor(() -> play.expect(play.getByText("blue")).toBeInTheDocument());
                    play.waitFor(() -> play.expect(play.querySelectorAll(
                        DashboardPlays.QUERY_RUN_BUTTON + "." + DashboardPlays.QUERY_RUN_BUTTON_RUNNING))
                            .toHaveLength(0));
                    play.click(play.getByText("Select None"));
                    play.waitFor(() -> play.expect(valueTick(play, "red")).toHaveAttribute("aria-checked", "false"));
                    play.click(play.getByText("red"));
                    play.waitFor(() -> play.expect(valueTick(play, "red")).toHaveAttribute("aria-checked", "true"));
                    play.click(play.getByText("green"));
                    play.waitFor(() -> play.expect(valueTick(play, "green")).toHaveAttribute("aria-checked", "true"));
                    DashboardPlays.runQuery(play, 0);
                    play.waitFor(() -> play.expect(play.getByText("matched red")).toBeInTheDocument());
                    play.expect(screen.queryByText(TextMatch.containing("Error"))).toBeNull();
                    DashboardPlays.expectNoProblems(play);
                })
                // A List Input's choices are the words of its dictionary
                .story("ListInputDictionary", DashboardSupport.story(DashboardDocs.LIST_INPUT_DASHBOARD,
                        DashboardSearchStories::wordListRoutes))
                .withPlay(play -> {
                    DashboardPlays.opened(play);
                    final Play screen = play.screen();
                    // The words are the choices of Stroom's selection box (shown when it is opened)
                    play.waitFor(() -> play.expect(play.spy(ScreenHarness.REQUEST_SPY)).toHaveBeenCalledWith(
                            RequestMatcher.get("/wordList/v1/d1").toSpyMatcher()));
                    // A selection box that allows free text opens with its drop down button
                    play.click(play.querySelector(".dashboard-input .icon-box__icon"));
                    screen.findByText("red", ".selection-popup *");
                    play.expect(screen.getByText("blue", ".selection-popup *")).toBeInTheDocument();
                    DashboardPlays.expectNoProblems(play);
                })
                // A List Input's Dictionary picker is enabled only while Use Dictionary is ticked; it
                // stayed enabled when it wasn't, although the dictionary was then unused
                .story("ListInputSettingsDictionaryFollowsUseDictionary", DashboardSupport.story(
                        DashboardDocs.LIST_INPUT_DASHBOARD,
                        routes -> {
                            wordListRoutes(routes);
                            DocEditors.docSelectionRoutes(routes);
                        }))
                .withPlay(play -> {
                    final Play screen = play.screen();
                    DashboardPlays.opened(play);
                    DashboardPlays.openTabMenu(play, "Colour");
                    play.click(DashboardPlays.menuItem(screen, "Settings"));
                    final Play settings = DashboardPlays.dialog(screen, "Settings");
                    final Query useDictionary = settings.findByRole("checkbox", "Use Dictionary");
                    final Query picker = settings.within(settings.getByText("Dictionary", "label")
                            .closest(".form-group")).querySelector(".drop-down");
                    // The dashboard's list input uses its dictionary
                    play.expect(useDictionary).toBeChecked();
                    play.expect(picker).not().toHaveAttribute("aria-disabled", "true");
                    play.click(useDictionary);
                    play.expect(picker).toHaveAttribute("aria-disabled", "true");
                    play.click(useDictionary);
                    play.expect(picker).not().toHaveAttribute("aria-disabled", "true");
                    play.click(settings.getByRole("button", StroomDom.button("Cancel")));
                    DashboardPlays.expectNoProblems(play);
                })
                // A List Input's value that isn't one of its dictionary's words is cleared, but
                // free text typed into it is kept
                .story("ListInputDictionaryResolvesStaleValue", DashboardSupport.story(
                        DashboardDocs.STALE_LIST_INPUT_DASHBOARD, DashboardSearchStories::wordListRoutes))
                .withPlay(play -> {
                    DashboardPlays.opened(play);
                    play.waitFor(() -> play.expect(play.spy(ScreenHarness.REQUEST_SPY)).toHaveBeenCalledWith(
                            RequestMatcher.get("/wordList/v1/d1").toSpyMatcher()));
                    play.waitFor(() -> play.expect(play.querySelector(".dashboard-input " + StroomDom.SELECTION_BOX))
                            .toHaveValue(""));
                    play.type(play.querySelector(".dashboard-input " + StroomDom.SELECTION_BOX), "teal");
                    play.waitFor(() -> play.expect(play.querySelector(".dashboard-input " + StroomDom.SELECTION_BOX))
                            .toHaveValue("teal"));
                    DashboardPlays.expectNoProblems(play);
                })
                // A List Input that takes several values shows those ticked in a picker, and its
                // parameter is them joined with commas; Select All, in the picker's chooser, ticks
                // every value, which the picker shows in the list's order
                .story("ListInputMultiSelect", DashboardSupport.story(DashboardDocs.MULTI_LIST_INPUT_DASHBOARD,
                        routes -> paramRoutes(routes, "colour")))
                .withPlay(play -> {
                    final Play screen = play.screen();
                    DashboardPlays.opened(play);
                    final Query picker = play.querySelector(".dashboard-input .drop-down");
                    play.expect(picker).toHaveTextContent("blue");
                    play.expect(picker).toHaveAttribute("aria-label", "Colour, blue");
                    DashboardPlays.runQuery(play, 0);
                    play.waitFor(() -> play.expect(play.getByText("param colour = blue")).toBeInTheDocument());

                    // The chooser opens below the picker, its list named for the pane
                    play.click(picker);
                    final Query list = screen.findByRole("listbox", "Colour");
                    play.expect(screen.within(list).getByRole("option", "blue"))
                            .toHaveAttribute("aria-checked", "true");
                    play.waitFor(() -> play.expect(screen.getByText("Select All")).toBeVisible());
                    play.click(screen.getByText("Select All"));
                    play.waitFor(() -> play.expect(picker).toHaveTextContent("red, green, blue"));
                    // A second press on the picker closes its chooser
                    play.click(picker);
                    play.waitFor(() -> play.expect(screen.queryByRole("listbox", "Colour")).toBeNull());
                    DashboardPlays.runQuery(play, 0);
                    play.waitFor(() -> play.expect(play.getByText("param colour = red,green,blue"))
                            .toBeInTheDocument());

                    // Select None unticks them all, and the parameter goes
                    play.click(picker);
                    screen.findByRole("listbox", "Colour");
                    play.click(screen.getByText("Select None"));
                    play.waitFor(() -> play.expect(picker).toHaveTextContent(""));
                    play.keyboard("{Escape}");
                    DashboardPlays.runQuery(play, 0);
                    play.waitFor(() -> play.expect(play.queryByText(TextMatch.startingWith("param colour")))
                            .toBeNull());
                    DashboardPlays.expectNoProblems(play);
                })
                // Ticking Multi-Select in a List Input's settings disables Allow Text Entry, as a
                // value can only be typed when one is chosen
                .story("ListInputSettingsMultiSelectDisablesTextEntry", DashboardSupport.story(
                        DashboardDocs.LIST_INPUT_DASHBOARD,
                        routes -> {
                            wordListRoutes(routes);
                            DocEditors.docSelectionRoutes(routes);
                        }))
                .withPlay(play -> {
                    final Play screen = play.screen();
                    DashboardPlays.opened(play);
                    DashboardPlays.openTabMenu(play, "Colour");
                    play.click(DashboardPlays.menuItem(screen, "Settings"));
                    final Play settings = DashboardPlays.dialog(screen, "Settings");
                    final Query multiSelect = settings.findByRole("checkbox", "Multi-Select");
                    final Query allowTextEntry = settings.getByRole("checkbox", "Allow Text Entry");
                    play.expect(multiSelect).not().toBeChecked();
                    play.expect(allowTextEntry).toBeEnabled();
                    play.click(multiSelect);
                    play.expect(allowTextEntry).toBeDisabled();
                    play.click(multiSelect);
                    play.expect(allowTextEntry).toBeEnabled();
                    play.click(settings.getByRole("button", StroomDom.button("Cancel")));
                    DashboardPlays.expectNoProblems(play);
                })
                // A Text Input whose value must be a number marks `abc` invalid, keeps it, and
                // doesn't pass it to the query until it is a number
                .story("TextInputNumberInvalidNotPassed", DashboardSupport.story(
                        DashboardDocs.NUMBER_INPUT_DASHBOARD, routes -> paramRoutes(routes, "name")))
                .withPlay(play -> {
                    DashboardPlays.opened(play);
                    final Query input = play.querySelector(".dashboard-input input");
                    play.expect(input).toHaveValue("abc");
                    play.expect(input).toHaveAttribute("aria-invalid", "true");
                    play.expect(input).toHaveAttribute("title", "Must be a number");
                    DashboardPlays.runQuery(play, 0);
                    play.waitFor(() -> play.expect(play.spy(ScreenHarness.REQUEST_SPY)).toHaveBeenCalledWith(
                            DashboardSupport.SEARCH.toSpyMatcher()));
                    play.expect(play.queryByText(TextMatch.startingWith("param name"))).toBeNull();

                    play.clear(input);
                    play.type(input, "12");
                    play.waitFor(() -> play.expect(input).not().toHaveAttribute("aria-invalid", "true"));
                    play.tab();
                    DashboardPlays.runQuery(play, 0);
                    play.waitFor(() -> play.expect(play.getByText("param name = 12")).toBeInTheDocument());
                    DashboardPlays.expectNoProblems(play);
                })
                // A Text Input whose value is a date and time is a date-time box with a calendar,
                // which takes an expression such as now()-1d, passed to the query as it is
                .story("TextInputDateTime", DashboardSupport.story(
                        DashboardDocs.DATE_TIME_INPUT_DASHBOARD, routes -> paramRoutes(routes, "name")))
                .withPlay(play -> {
                    DashboardPlays.opened(play);
                    final Query input = play.querySelector(".dashboard-input .date-time-box input");
                    play.expect(input).toHaveValue("now()-1d");
                    play.expect(input).not().toHaveAttribute("aria-invalid", "true");
                    play.expect(input).toHaveAttribute("aria-haspopup", "dialog");
                    DashboardPlays.runQuery(play, 0);
                    play.waitFor(() -> play.expect(play.getByText("param name = now()-1d")).toBeInTheDocument());

                    // Text that is neither is marked invalid when the box is left
                    play.clear(input);
                    play.type(input, "yesterday");
                    play.tab();
                    play.waitFor(() -> play.expect(input).toHaveAttribute("aria-invalid", "true"));
                    DashboardPlays.expectNoProblems(play);
                })
                // A Text Input's settings refuse OK while the format is Regex Pattern and the
                // pattern isn't a regular expression, saying why under it
                .story("TextInputSettingsPatternRefused", DashboardSupport.story(
                        DashboardDocs.INPUT_DRIVEN_DASHBOARD, routes -> paramRoutes(routes, "name")))
                .withPlay(play -> {
                    final Play screen = play.screen();
                    DashboardPlays.opened(play);
                    DashboardPlays.openTabMenu(play, "Name Filter");
                    play.click(DashboardPlays.menuItem(screen, "Settings"));
                    final Play settings = DashboardPlays.dialog(screen, "Settings");
                    final Query pattern = settings.findByLabelText("Regex Pattern");
                    play.expect(pattern).toBeDisabled();
                    play.click(settings.getByLabelText("Format"));
                    play.click(screen.findByRole("option", "Regex Pattern"));
                    play.waitFor(() -> play.expect(pattern).toBeEnabled());
                    play.click(settings.getByRole("button", StroomDom.button("OK")));
                    play.waitFor(() -> play.expect(pattern).toHaveAttribute("aria-invalid", "true"));
                    play.expect(pattern).toHaveAccessibleDescription(
                            TextMatch.containing("Must be a regular expression"));
                    play.expect(screen.getByText("Settings", StroomDom.DIALOG_TITLE)).toBeInTheDocument();

                    // Not [a-z]+, as typing reads [...] as a key's name
                    play.type(pattern, "al.*");
                    play.click(settings.getByRole("button", StroomDom.button("OK")));
                    play.waitFor(() -> play.expect(screen.queryByText("Settings", StroomDom.DIALOG_TITLE))
                            .toBeNull());
                    // alpha matches the pattern, so is still passed on
                    DashboardPlays.runQuery(play, 0);
                    play.waitFor(() -> play.expect(play.getByText("param name = alpha")).toBeInTheDocument());
                    DashboardPlays.expectNoProblems(play);
                })
                // A table's column expressions have the dashboard's parameters replaced before they
                // are sent, each value written as StroomQL would read it: prod is the text 'prod', and
                // not the name of a field
                .story("TableColumnParamSubstitution", DashboardSupport.story(DashboardDocs.PARAM_COLUMN_DASHBOARD,
                        routes -> routes.route(DashboardSupport.SEARCH, RestReply.json(
                                DashboardSupport.tableResponse("t1", "[" + DashboardDocs.NAME_FIELD + "]",
                                        DashboardSupport.ALPHA_BETA_ROWS, 500))),
                        options -> options.linkParams("env=prod")))
                .withPlay(play -> {
                    DashboardPlays.opened(play);
                    DashboardPlays.runQuery(play, 0);
                    play.waitFor(() -> play.expect(play.spy(ScreenHarness.REQUEST_SPY)).toHaveBeenCalledWith(
                            DashboardSupport.SEARCH
                                    .withBody("resolves t1's column expression", body -> "'prod'".equals(
                                            DashboardPlays.at(DashboardPlays.componentRequest(body, "t1"),
                                                    "tableSettings", "fields", 0, "expression")))
                                    .toSpyMatcher()));
                    DashboardPlays.expectNoProblems(play);
                })
                // A new search asks for the first page of a linked table that was paged forward
                .story("LinkedTableResetsOnNewSearch", DashboardSupport.story(DashboardDocs.QUERY_TABLE_DASHBOARD,
                        routes -> routes.route(DashboardSupport.SEARCH, RestReply.json(
                                DashboardSupport.tableResponse("t1", "[" + DashboardDocs.NAME_FIELD + "]",
                                        DashboardSupport.ALPHA_BETA_ROWS, 500)))))
                .withPlay(play -> {
                    DashboardPlays.opened(play);
                    final Spy requests = play.spy(ScreenHarness.REQUEST_SPY);
                    DashboardPlays.runQuery(play, 0);
                    play.waitFor(() -> play.expect(play.getByText("alpha")).toBeInTheDocument());
                    // Only the table has a pager here (the Query has none)
                    play.click(play.within(play.querySelector(".result-table")).getByTitle("Forward"));
                    play.waitFor(() -> play.expect("a request for a later page of t1",
                            () -> offsets(requests).stream().anyMatch(offset -> offset > 0)).toBe(true));
                    final Value<Integer> before = play.capture("before", requests.callCount());
                    DashboardPlays.runQuery(play, 0);
                    play.waitFor(() -> play.expect("t1's requests after the new search",
                            () -> offsets(requests.getCalls().subList(before.get(), requests.getCallCount())))
                            .not().toHaveLength(0));
                    play.expect("t1's offsets after the new search",
                                    () -> offsets(requests.getCalls().subList(before.get(), requests.getCallCount()))
                                            .stream()
                                            .allMatch(offset -> offset == 0))
                            .toBe(true);
                    DashboardPlays.expectNoProblems(play);
                });
    }

    // Runs only the master query (q1), while the detail query (q2) hasn't searched, and checks that
    // its search completes. DashboardBodyController.getCombinedErrors asks every Query for its errors as
    // any search reports them, and QueryPaneController.getCurrentErrors once threw for a Query that
    // hadn't searched, which SearchModel.update swallowed before it marked the search complete, so
    // the master search polled forever
    private static void runMaster(final Play play) {
        DashboardPlays.runQuery(play, 0);
        play.waitFor(() -> play.expect(play.getByText("alpha")).toBeInTheDocument());
        expectSearchesComplete(play);
    }

    // A value in a Table Filter's list: an option that says whether it is ticked (aria-checked)
    private static Query valueTick(final Play play, final String value) {
        return play.getByRole("option", value);
    }

    // No Query is still searching: each Query's own button is back to 'Execute Query' (it is
    // 'Stop Query', with the 'stop' class, while its search polls)
    private static void expectSearchesComplete(final Play play) {
        play.waitFor(() -> play.expect(play.querySelectorAll(
                DashboardPlays.QUERY_RUN_BUTTON + "." + DashboardPlays.QUERY_RUN_BUTTON_RUNNING))
                .toHaveLength(0));
        play.expect(play.querySelectorAll(DashboardPlays.QUERY_RUN_BUTTON + "[aria-label='Execute Query']"))
                .toHaveLength(2);
    }

    // The offsets of t1's result requests in the dashboard searches the spy recorded
    private static List<Long> offsets(final Spy requests) {
        return offsets(requests.getCalls());
    }

    private static List<Long> offsets(final List<List<Object>> calls) {
        final List<Long> offsets = new ArrayList<>();
        for (final List<Object> call : calls) {
            final RecordedRequest request = RecordedRequest.parse(String.valueOf(call.get(0)));
            if (DashboardSupport.SEARCH.matches(request)) {
                final Object t1 = DashboardPlays.componentRequest(request.getBody(), "t1");
                if (t1 != null) {
                    final Object offset = DashboardPlays.at(t1, "requestedRange", "offset");
                    offsets.add(offset instanceof final Number number
                            ? number.longValue()
                            : 0L);
                }
            }
        }
        return offsets;
    }

    // Selection driven searches: t1 has two rows; t2 has a row for the selection value in the
    // request's expression
    private static void selectionDrivenRoutes(final RestFixtures.Builder routes) {
        routes.route(DashboardSupport.SEARCH, request -> {
            final String body = request.getBody();
            final List<String> ids = DashboardPlays.componentIds(body);
            final StringBuilder results = new StringBuilder();
            if (ids.contains("t1")) {
                results.append(QueryFixtures.tableResult("t1", "[" + DashboardDocs.NAME_FIELD + "]",
                        DashboardSupport.ALPHA_BETA_ROWS, 2));
            }
            if (ids.contains("t2")) {
                final String match = DashboardPlays.firstTermValue(DashboardPlays.at(body, "search", "expression"));
                if (results.length() > 0) {
                    results.append(", ");
                }
                results.append(QueryFixtures.tableResult("t2", "[" + DashboardDocs.field("f-detail", "Detail") + "]",
                        match != null
                                ? "[{\"values\": [\"detail for " + match + "\"], \"depth\": 0}]"
                                : "[]",
                        match != null
                                ? 1
                                : 0));
            }
            return RestReply.json(QueryFixtures.response(true, results.toString()));
        });
    }

    // Filter echoing searches: t1 has a row for the first term's value of the request's expression;
    // and the Colour column's values for the Table Filter
    private static void tableFilterRoutes(final RestFixtures.Builder routes) {
        routes.route(DashboardSupport.SEARCH, request -> {
            final String match = DashboardPlays.firstTermValue(DashboardPlays.at(request.getBody(),
                    "search", "expression"));
            final String value = match == null || match.startsWith("${")
                    ? null
                    : match;
            return RestReply.json(DashboardSupport.tableResponse("t1", "[" + DashboardDocs.field("f-m", "Match") + "]",
                    value != null
                            ? "[{\"values\": [\"matched " + value + "\"], \"depth\": 0}]"
                            : "[]",
                    value != null
                            ? 1
                            : 0));
        });
        routes.route(RequestMatcher.post("/dashboard/v1/columnValues/" + RequestMatcher.PATH_WILDCARD),
                RestReply.json("{\"values\": [{\"value\": \"red\", \"available\": true}, "
                               + "{\"value\": \"green\", \"available\": true}, "
                               + "{\"value\": \"blue\", \"available\": true}], "
                               + "\"pageResponse\": {\"offset\": 0, \"length\": 3, \"total\": 3, \"exact\": true}, "
                               + "\"availableCount\": 3}"));
    }

    // WordListResource: the dictionary's words
    // A search replies with a row naming the parameter's value, or with no rows if there is none
    private static void paramRoutes(final RestFixtures.Builder routes, final String key) {
        routes.route(DashboardSupport.SEARCH, request -> {
            final String value = DashboardPlays.param(request.getBody(), key);
            return RestReply.json(DashboardSupport.tableResponse("t1", "[" + DashboardDocs.NAME_FIELD + "]",
                    value != null
                            ? "[{\"values\": [\"param " + key + " = " + value + "\"], \"depth\": 0}]"
                            : "[]",
                    value != null
                            ? 1
                            : 0));
        });
    }

    private static void wordListRoutes(final RestFixtures.Builder routes) {
        routes.get("/wordList/v1/d1", RestReply.json("{\"wordList\": [{\"word\": \"red\", \"sourceUuid\": \"d1\"}, "
                                                     + "{\"word\": \"green\", \"sourceUuid\": \"d1\"}, "
                                                     + "{\"word\": \"blue\", \"sourceUuid\": \"d1\"}], "
                                                     + "\"sourceUuidToDocRefMap\": {\"d1\": {\"type\": \"Dictionary\", "
                                                     + "\"uuid\": \"d1\", \"name\": \"Colours\"}}}"));
    }

    // The data source's field Name, whose values can be listed and which has the query option
    // Case-insensitive, its values, and no suggestions
    private static void valuePickerRoutes(final RestFixtures.Builder routes) {
        final Map<String, Long> counts = new LinkedHashMap<>();
        counts.put("alpha", 60L);
        counts.put("beta", 40L);
        final FieldValuesFixture values = new FieldValuesFixture(counts, 100);
        routes.route(RequestMatcher.post("/dataSource/v1/findFields"), RestReply.json("""
                        {"values": [{"fldName": "Name", "fldType": "KEYWORD", "queryable": true,
                          "supportsTopValues": true,
                          "queryOptionSet": {"definitions": [{"id": "caseInsensitive",
                            "displayName": "Case-insensitive", "type": "BOOLEAN", "defaultValue": "false"}]}}],
                          "pageResponse": {"offset": 0, "length": 1, "total": 1, "exact": true}}"""))
                .route(RequestMatcher.post(FIELD_VALUES), request -> RestReply.json(values.find(request.getBody())))
                .route(RequestMatcher.post("/suggest/v1"), RestReply.json("{\"list\": [], \"cacheable\": false}"));
    }
}

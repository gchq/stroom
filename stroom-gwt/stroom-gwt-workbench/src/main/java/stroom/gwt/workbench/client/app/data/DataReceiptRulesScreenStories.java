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

package stroom.gwt.workbench.client.app.data;

import stroom.core.client.HasSave;
import stroom.docref.DocRef;
import stroom.document.client.DocumentTabData;
import stroom.document.client.event.SaveDocumentEvent;
import stroom.gwt.workbench.client.app.gin.processing.ProcessingScreenGinjector;
import stroom.gwt.workbench.client.app.rest.JsonValues;
import stroom.gwt.workbench.client.app.rest.RequestMatcher;
import stroom.gwt.workbench.client.app.rest.RestFixtures;
import stroom.gwt.workbench.client.app.rest.RestReply;
import stroom.gwt.workbench.client.app.rest.StartupFixtures;
import stroom.gwt.workbench.client.app.screen.ScreenHarness;
import stroom.gwt.workbench.client.app.screen.StroomDom;
import stroom.gwt.workbench.client.widgets.query.ConditionFixture;
import stroom.gwt.workbench.framework.client.play.Play;
import stroom.gwt.workbench.framework.client.play.Query;
import stroom.gwt.workbench.framework.client.play.TextMatch;
import stroom.gwt.workbench.framework.client.story.StoryContext;
import stroom.gwt.workbench.framework.client.story.StoryLayout;
import stroom.gwt.workbench.framework.client.story.StoryRegistry;
import stroom.receive.rules.client.component.RuleSetTabController;
import stroom.svg.shared.SvgImage;
import stroom.widget.component.client.ContextValue;
import stroom.widget.component.client.Contexts;

import com.google.gwt.core.client.GWT;
import com.google.gwt.dom.client.Element;
import com.google.gwt.dom.client.NodeList;
import com.google.gwt.user.client.ui.Widget;

import java.util.List;
import java.util.Map;
import java.util.Set;

/// Stories of `App/Main/DataReceiptRulesScreen`, showing Stroom's real [RuleSetTabController] (the
/// 'Data Receipt Rules' tab, as `ReceiveDataRuleSetPlugin` opens it: the Rules, Fields and
/// Documentation sub-tabs) with fake REST replies.
///
/// | Stroom endpoint | Used for |
/// |---|---|
/// | `GET /ruleset/v2` | the rules |
/// | `PUT /ruleset/v2` (echoes the rules) | saving the rules |
/// | the extended UI config's `obfuscatedFields` | the fields to obfuscate |
///
/// The requests made are checked on the request spy.
public final class DataReceiptRulesScreenStories {

    private static final String RULES_PATH = "/ruleset/v2";

    private static final String RULES = """
            {
              "type": "ReceiveDataRuleSet", "uuid": "rules-1", "name": "Rules", "version": "v1",
              "description": "Receipt policy.",
              "fields": [
                {"fldName": "Feed", "fldType": "TEXT", "conditionSet": "RECEIPT_POLICY_CONDITIONS"},
                {"fldName": "System", "fldType": "TEXT", "conditionSet": "RECEIPT_POLICY_CONDITIONS"}
              ],
              "rules": [
                {"ruleNumber": 1, "name": "Reject test feeds", "enabled": true, "action": "REJECT",
                  "creationTime": 1700000000000,
                  "expression": {"type": "operator", "op": "AND", "children": [
                    {"type": "term", "field": "Feed", "condition": "CONTAINS", "value": "TEST"}]}}
              ]
            }""";

    // The rule added during a slow Save, whose own Save isn't slow
    private static final String NEWER_RULE = "Newer rule";
    // How long a slow Save takes
    private static final int SLOW_SAVE_MILLIS = 5000;

    // Reads a rule's conditions, over the fields that the rules have
    // As the server, which knows no data source for a receipt rule: the rule's fields are sent with the condition
    private static final ConditionFixture CONDITIONS = new ConditionFixture(Set.of());
    private static final RestFixtures FIXTURES = fixtures(0);
    private static final RestFixtures SLOW_SAVE_FIXTURES = fixtures(SLOW_SAVE_MILLIS);

    // The extended UI config (as StartupFixtures builds it) with Feed obfuscated
    private static final String OBFUSCATING_UI_CONFIG = "{\"uiConfig\":" + StartupFixtures.DEFAULT_UI_CONFIG
            + ",\"externalIdentityProvider\":false,\"dependencyWarningsEnabled\":false"
            + ",\"maxApiKeyExpiryAgeMs\":31536000000,\"obfuscatedFields\":[\"Feed\"]"
            + ",\"receiptCheckMode\":\"FEED_STATUS\",\"lastAnnotationChangeTime\":0}";

    private static final String SAVE = "Save Rules";
    // The expression panel is the expression tree (ExpressionTree)
    private static final String EXPRESSION_PANEL = ".expression-tree";

    private DataReceiptRulesScreenStories() {
        // Static utility
    }

    /// Adds the stories to the registry.
    ///
    /// @param registry The registry to add to.
    public static void addTo(final StoryRegistry registry) {
        registry.component("App/Main/DataReceiptRulesScreen", DataReceiptRulesScreenStories.class)
                .layout(StoryLayout.FULLSCREEN)
                // Saving a rule using an obfuscated field with a condition that can't be obfuscated warns
                .story("ObfuscationWarning", context -> render(context, true))
                .withPlay(play -> {
                    final Play screen = play.screen();
                    play.click(play.findByText("Reject test feeds"));
                    play.click(play.getByTitle("Edit Selected Rule"));
                    final Play dialog = dialog(screen, "Edit Rule");
                    play.click(dialog.getByRole("button", StroomDom.button("OK")));
                    play.waitFor(() -> play.expect(screen.getByText(
                            TextMatch.containing("not compatible with obfuscated fields"))).toBeInTheDocument());
                    expectNoProblems(play);
                })
                // The selected rule's expression shows read only under the grid
                .story("ExpressionPanel", context -> render(context, false))
                .withPlay(play -> {
                    play.findByText("Reject test feeds");
                    final Play panel = play.within(play.querySelector(EXPRESSION_PANEL));
                    // The first rule is selected, as the panel shows the selected rule -> its
                    // expression shows, read only
                    play.waitFor(() -> play.expect(panel.getByText(TextMatch.regex("Feed\\s+contains\\s+TEST", "i")))
                            .toHaveClass("expression-item__label"));
                    play.expect(panel.queryByDisplayValue("TEST")).toBeNull();
                    expectNoProblems(play);
                })
                // The rule set loads; adding a rule dirties and saves the document
                .story("Rules", context -> render(context, false))
                .withPlay(play -> {
                    final Play screen = play.screen();
                    play.findByText("Reject test feeds");
                    play.expect(play.getByText("Reject")).toBeInTheDocument();
                    // GWT gives the headings tool tips (RuleSetList)
                    play.expect(play.getByTitle(
                            "The number of the rule. Rules are evaluated in ascending order of rule number."))
                            .toBeInTheDocument();
                    play.expect(play.getByTitle(TextMatch.startingWith(
                            "Whether this rule is enabled or disabled. A disabled rule will be ignored")))
                            .toBeInTheDocument();
                    // ...and no heading's tool tip just repeats its label
                    final Query headerRow = play.querySelector("thead, .data-grid__head");
                    play.expect("a heading whose tool tip is its label", () -> headingEchoingItself(headerRow))
                            .toBe(false);
                    // Add a rule -> "Edit Rule" dialog (GWT's caption for an add too) -> name -> OK
                    play.click(play.getByTitle("New Rule"));
                    final Play dialog = dialog(screen, "Edit Rule");
                    // The field's id is its FormGroup's identity
                    play.type(dialog.querySelector("#ruleRuleName"), "Drop everything else");
                    play.click(dialog.getByRole("button", StroomDom.button("OK")));
                    play.findByText("Drop everything else");
                    // Save -> PUT the whole document with the new rule, inserted at the top as rule 1
                    final Query save = play.getByRole("button", SAVE);
                    play.waitFor(() -> play.expect(save).not().toHaveAttribute("aria-disabled"));
                    play.click(save);
                    play.waitFor(() -> play.expect(play.spy(ScreenHarness.REQUEST_SPY)).toHaveBeenCalledWith(
                            RequestMatcher.put(RULES_PATH)
                                    .withBody("'Drop everything else' as rule 1",
                                            DataReceiptRulesScreenStories::hasNewFirstRule)
                                    .toSpyMatcher()));
                    expectNoProblems(play);
                })
                // A rule added between Save and the server's reply stays, still to be saved
                .story("SaveKeepsNewerRule", context -> render(context, SLOW_SAVE_FIXTURES, false, false, false))
                .withPlay(play -> {
                    play.findByText("Reject test feeds");
                    addRule(play, "Sent rule");
                    final Query save = play.getByRole("button", SAVE);
                    play.waitFor(() -> play.expect(save).not().toHaveAttribute("aria-disabled"));
                    play.click(save);
                    addRule(play, NEWER_RULE);
                    // Once the reply has been handled
                    play.sleep(SLOW_SAVE_MILLIS + 500);
                    play.expect(play.getByText(NEWER_RULE)).toBeInTheDocument();
                    play.expect(save).not().toHaveAttribute("aria-disabled");
                    play.click(save);
                    play.waitFor(() -> play.expect(play.spy(ScreenHarness.REQUEST_SPY)).toHaveBeenCalledWith(
                            RequestMatcher.put(RULES_PATH).withBodyContaining(NEWER_RULE).toSpyMatcher()));
                    play.waitFor(() -> play.expect(save).toHaveAttribute("aria-disabled", "true"));
                    expectNoProblems(play);
                })
                // Saving again before the first save has finished waits for it, then saves the newer rule over
                // the version saved
                .story("SaveAgainWhileSaving", context -> render(context, SLOW_SAVE_FIXTURES, false, false, false))
                .withPlay(play -> {
                    play.findByText("Reject test feeds");
                    addRule(play, "Sent rule");
                    final Query save = play.getByRole("button", SAVE);
                    play.waitFor(() -> play.expect(save).not().toHaveAttribute("aria-disabled"));
                    play.click(save);
                    addRule(play, NEWER_RULE);
                    play.click(save);
                    play.expect(play.spy(ScreenHarness.REQUEST_SPY)).not().toHaveBeenCalledWith(
                            RequestMatcher.put(RULES_PATH).withBodyContaining(NEWER_RULE).toSpyMatcher());
                    play.waitFor(SLOW_SAVE_MILLIS + 1000, () -> play.expect(play.spy(ScreenHarness.REQUEST_SPY))
                            .toHaveBeenCalledWith(RequestMatcher.put(RULES_PATH)
                                    .withBodyContaining(NEWER_RULE).toSpyMatcher()));
                    play.waitFor(() -> play.expect(save).toHaveAttribute("aria-disabled", "true"));
                    expectNoProblems(play);
                })
                // Saving another document (with changes) leaves the rules alone: they were once saved
                // whenever any dirty document was
                .story("SavingAnotherDocument", context -> render(context, false))
                .withPlay(play -> {
                    play.findByText("Reject test feeds");
                    play.run("save another document, with changes", () -> SaveDocumentEvent.fire(
                            ScreenHarness.<RuleSetTabController>shownComponent(), new OtherDocument()));
                    play.expect(play.spy(ScreenHarness.REQUEST_SPY)).not().toHaveBeenCalledWith(
                            RequestMatcher.put(RULES_PATH).toSpyMatcher());
                    expectNoProblems(play);
                })
                // The Fields tab: Add Field -> dialog (Name + Type) -> the field is added and saved
                .story("AddField", context -> render(context, false))
                .withPlay(play -> {
                    final Play screen = play.screen();
                    play.findByText("Reject test feeds");
                    // GWT's tabs are link tabs with no 'tab' role
                    play.click(play.getByText("Fields", StroomDom.LINK_TAB_LABEL));
                    play.findByText("System");
                    // The field columns are sortable, sorted by name ascending to start with.
                    // GWT has no aria-sort; the sorted header shows a sort icon
                    final Query nameHeader = play.getByText("Name", StroomDom.GRID_HEADER_TEXT)
                            .closest(StroomDom.GRID_HEADER_CELL);
                    final Query grid = nameHeader.closest(".data-grid");
                    play.expect(play.within(nameHeader).querySelector(".sort-icon")).not().toBeNull();
                    play.expect("the field order", () -> fieldOrder(grid.element().get()))
                            .toBe("Feed,System");
                    play.click(nameHeader);
                    play.waitFor(() -> play.expect("the field order", () -> fieldOrder(grid.element().get()))
                            .toBe("System,Feed"));
                    // The button is titled 'New Field', the dialog 'New Field'
                    play.click(play.getByTitle("New Field"));
                    final Play dialog = dialog(screen, "New Field");
                    play.type(dialog.querySelector("#fieldEditName"), "Environment");
                    play.click(dialog.getByRole("button", StroomDom.button("OK")));
                    play.findByText("Environment");
                    final Query save = play.getByRole("button", SAVE);
                    play.waitFor(() -> play.expect(save).not().toHaveAttribute("aria-disabled"));
                    play.click(save);
                    play.waitFor(() -> play.expect(play.spy(ScreenHarness.REQUEST_SPY)).toHaveBeenCalledWith(
                            RequestMatcher.put(RULES_PATH)
                                    .withBody("a field 'Environment'", DataReceiptRulesScreenStories::hasEnvironment)
                                    .toSpyMatcher()));
                    expectNoProblems(play);
                })
                // The field dialog (a component) checks the name on OK and stays open if it is
                // missing or another field's (ignoring case); Cancel closes it with nothing changed
                .story("AddFieldChecksTheName", context -> render(context, false))
                .withPlay(play -> {
                    final Play screen = play.screen();
                    play.findByText("Reject test feeds");
                    play.click(play.getByText("Fields", StroomDom.LINK_TAB_LABEL));
                    play.findByText("System");
                    play.click(play.getByTitle("New Field"));
                    final Play dialog = dialog(screen, "New Field");
                    play.click(dialog.getByRole("button", StroomDom.button("OK")));
                    play.waitFor(() -> play.expect(play.spy(ScreenHarness.ALERT_SPY))
                            .toHaveBeenCalledWith("WARN: A field must have a name"));
                    play.expect(screen.getByText("New Field", StroomDom.DIALOG_TITLE)).toBeInTheDocument();
                    play.type(dialog.querySelector("#fieldEditName"), "feed");
                    play.click(dialog.getByRole("button", StroomDom.button("OK")));
                    play.waitFor(() -> play.expect(play.spy(ScreenHarness.ALERT_SPY)).toHaveBeenCalledWith(
                            "WARN: A field with this name already exists. Field names are case insensitive."));
                    play.expect(screen.getByText("New Field", StroomDom.DIALOG_TITLE)).toBeInTheDocument();
                    play.click(dialog.getByRole("button", StroomDom.button("Cancel")));
                    play.waitFor(() -> play.expect(screen.queryByText("New Field", StroomDom.DIALOG_TITLE))
                            .toBeNull());
                    play.expect(play.getByRole("button", SAVE)).toHaveAttribute("aria-disabled", "true");
                    play.expect(play.spy(ScreenHarness.UNHANDLED_REQUEST_SPY)).not().toHaveBeenCalled();
                })
                // Cancel on the rule dialog (a component) keeps the rule as it was
                .story("EditRuleCancel", context -> render(context, false))
                .withPlay(play -> {
                    final Play screen = play.screen();
                    play.click(play.findByText("Reject test feeds"));
                    play.click(play.getByTitle("Edit Selected Rule"));
                    final Play dialog = dialog(screen, "Edit Rule");
                    play.type(dialog.querySelector("#ruleRuleName"), " (changed)");
                    play.click(dialog.getByRole("button", StroomDom.button("Cancel")));
                    play.waitFor(() -> play.expect(screen.queryByText("Edit Rule", StroomDom.DIALOG_TITLE))
                            .toBeNull());
                    play.expect(play.getByText("Reject test feeds")).toBeInTheDocument();
                    play.expect(play.queryByText(TextMatch.containing("(changed)"))).toBeNull();
                    play.expect(play.getByRole("button", SAVE)).toHaveAttribute("aria-disabled", "true");
                    expectNoProblems(play);
                })
                // Duplicating a rule is a change, so it can be saved (it wasn't, before the Rules
                // tab was a component)
                .story("DuplicateRule", context -> render(context, false))
                .withPlay(play -> {
                    play.click(play.findByText("Reject test feeds"));
                    play.click(play.getByTitle("Duplicate Selected Rule"));
                    play.waitFor(() -> play.expect(play.getAllByText("Reject test feeds")).toHaveLength(2));
                    play.waitFor(() -> play.expect(play.getByRole("button", SAVE))
                            .not().toHaveAttribute("aria-disabled"));
                    expectNoProblems(play);
                })
                // Deleting the one rule selected asks about 'this rule' (it asked about 'the selected
                // rules'), and leaves nothing selected to edit
                .story("DeleteRule", context -> render(context, false, true, false))
                .withPlay(play -> {
                    final Play screen = play.screen();
                    play.click(play.findByText("Reject test feeds"));
                    play.click(play.getByTitle("Delete Selected Rules"));
                    play.click(screen.within(screen.findByText("Are you sure you want to delete this rule?")
                            .closest(StroomDom.DIALOG)).getByRole("button", StroomDom.button("OK")));
                    play.waitFor(() -> play.expect(play.queryByText("Reject test feeds")).toBeNull());
                    play.expect(play.getByTitle("Edit Selected Rule")).toHaveAttribute("aria-disabled", "true");
                    play.expect(play.getByTitle("Delete Selected Rules")).toHaveAttribute("aria-disabled", "true");
                    play.waitFor(() -> play.expect(play.getByRole("button", SAVE))
                            .not().toHaveAttribute("aria-disabled"));
                    play.expect(play.spy(ScreenHarness.UNHANDLED_REQUEST_SPY)).not().toHaveBeenCalled();
                })
                // Read only from what shows it (here the story, through context): no rule can be
                // added, edited or deleted, and double-clicking a rule doesn't open it
                .story("ReadOnly", context -> render(context, false, false, true))
                .withPlay(play -> {
                    final Play screen = play.screen();
                    final Query rule = play.findByText("Reject test feeds");
                    play.expect(play.getByTitle("New Rule")).toHaveAttribute("aria-disabled", "true");
                    play.click(rule);
                    play.expect(play.getByTitle("Edit Selected Rule")).toHaveAttribute("aria-disabled", "true");
                    play.expect(play.getByTitle("Delete Selected Rules")).toHaveAttribute("aria-disabled", "true");
                    play.dblClick(rule);
                    play.sleep(100);
                    play.expect(screen.queryByText("Edit Rule", StroomDom.DIALOG_TITLE)).toBeNull();
                    expectNoProblems(play);
                })
                // The rule just added is selected, so Edit (without selecting it again) edits it.
                // Before, the selection kept the rule as the editor gave it (numbered 0, where the
                // list renumbered it 1), so Edit opened that and OK warned that the rule was
                // deleted while it was being edited
                .story("EditNewRule", context -> render(context, false))
                .withPlay(play -> {
                    final Play screen = play.screen();
                    play.findByText("Reject test feeds");
                    play.click(play.getByTitle("New Rule"));
                    final Play add = dialog(screen, "Edit Rule");
                    play.type(add.querySelector("#ruleRuleName"), "Drop everything else");
                    play.click(add.getByRole("button", StroomDom.button("OK")));
                    play.waitFor(() -> play.expect(screen.queryByText("Edit Rule", StroomDom.DIALOG_TITLE))
                            .toBeNull());
                    play.waitFor(() -> play.expect(play.getByText("Drop everything else").closest(StroomDom.GRID_ROW))
                            .toHaveClass(StroomDom.SELECTED_ROW));
                    final Query edit = play.getByTitle("Edit Selected Rule");
                    play.expect(edit).not().toHaveAttribute("aria-disabled");
                    play.click(edit);
                    final Play editDialog = dialog(screen, "Edit Rule");
                    final Query name = editDialog.querySelector("#ruleRuleName");
                    play.expect(name).toHaveValue("Drop everything else");
                    play.type(name, " (changed)");
                    play.click(editDialog.getByRole("button", StroomDom.button("OK")));
                    play.waitFor(() -> play.expect(play.getByText("Drop everything else (changed)"))
                            .toBeInTheDocument());
                    play.expect(screen.queryByText("Edit Rule", StroomDom.DIALOG_TITLE)).toBeNull();
                    expectNoProblems(play);
                })
                // A rule's expression can have a condition written in StroomQL, which Stroom reads; OK
                // keeps it in the rule
                .story("RuleConditionOk", context -> render(context, false))
                .withPlay(play -> {
                    final Play screen = play.screen();
                    play.findByText("Reject test feeds");
                    play.click(play.getByTitle("New Rule"));
                    final Play dialog = dialog(screen, "Edit Rule");
                    play.type(dialog.querySelector("#ruleRuleName"), "Lower case feeds");
                    addCondition(play, dialog, "lowerCase(Feed) = Feed");
                    play.waitFor(() -> play.expect(dialog.getByRole("treeitem",
                            TextMatch.exact("lowerCase(Feed) = Feed, condition"))).toBeInTheDocument());
                    play.click(dialog.getByRole("button", StroomDom.button("OK")));
                    play.waitFor(() -> play.expect(screen.queryByText("Edit Rule", StroomDom.DIALOG_TITLE))
                            .toBeNull());
                    play.waitFor(() -> play.expect(play.getByText("Lower case feeds")).toBeInTheDocument());
                    play.click(play.getByTitle("Edit Selected Rule"));
                    final Play again = dialog(screen, "Edit Rule");
                    play.expect(again.getByRole("treeitem", TextMatch.exact("lowerCase(Feed) = Feed, condition")))
                            .toBeInTheDocument();
                    play.click(again.getByRole("button", StroomDom.button("Cancel")));
                    expectNoProblems(play);
                })
                // OK pressed just after typing a condition waits for Stroom to read it, and then keeps it
                .story("RuleConditionOkAtOnce", context -> render(context, false))
                .withPlay(play -> {
                    final Play screen = play.screen();
                    play.findByText("Reject test feeds");
                    play.click(play.getByTitle("New Rule"));
                    final Play dialog = dialog(screen, "Edit Rule");
                    play.type(dialog.querySelector("#ruleRuleName"), "Typed feeds");
                    play.click(dialog.getByTitle("Add Condition"));
                    final Query box = dialog.getByRole("textbox", "Condition, in StroomQL");
                    play.waitFor(() -> play.expect(box).toHaveValue(""));
                    play.click(box);
                    play.type(box, "System = Feed");
                    play.click(dialog.getByRole("button", StroomDom.button("OK")));
                    play.waitFor(() -> play.expect(screen.queryByText("Edit Rule", StroomDom.DIALOG_TITLE))
                            .toBeNull());
                    play.waitFor(() -> play.expect(play.getByText("Typed feeds")).toBeInTheDocument());
                    expectNoProblems(play);
                })
                // Cancel drops a condition added to the rule
                .story("RuleConditionCancel", context -> render(context, false))
                .withPlay(play -> {
                    final Play screen = play.screen();
                    play.click(play.findByText("Reject test feeds"));
                    play.click(play.getByTitle("Edit Selected Rule"));
                    final Play dialog = dialog(screen, "Edit Rule");
                    addCondition(play, dialog, "System = 'x'");
                    play.click(dialog.getByRole("button", StroomDom.button("Cancel")));
                    play.waitFor(() -> play.expect(screen.queryByText("Edit Rule", StroomDom.DIALOG_TITLE))
                            .toBeNull());
                    play.expect(play.getByRole("button", SAVE)).toHaveAttribute("aria-disabled", "true");
                    expectNoProblems(play);
                })
                // A condition that Stroom can't read can't be kept: OK is refused, the dialog stays
                // and the condition is edited again, saying why
                .story("RuleConditionRefusesOk", context -> render(context, false))
                .withPlay(play -> {
                    final Play screen = play.screen();
                    play.click(play.findByText("Reject test feeds"));
                    play.click(play.getByTitle("Edit Selected Rule"));
                    final Play dialog = dialog(screen, "Edit Rule");
                    addCondition(play, dialog, "lowerCase(Nope) = 'x'");
                    play.waitFor(() -> play.expect(dialog.getByRole("treeitem", TextMatch.containing(
                            "which isn't one of the fields here"))).toBeInTheDocument());
                    play.click(dialog.getByRole("button", StroomDom.button("OK")));
                    play.waitFor(() -> play.expect(dialog.getByRole("textbox", "Condition, in StroomQL"))
                            .toHaveFocus());
                    play.expect(screen.getByText("Edit Rule", StroomDom.DIALOG_TITLE)).toBeInTheDocument();
                    play.click(dialog.getByRole("button", StroomDom.button("Cancel")));
                    expectNoProblems(play);
                })
                // A field edited (its type: a field is the same field while its name is) and edited
                // again without selecting it again opens as it now is. Before, the selection kept the
                // field as it was, so the second Edit opened the old type
                .story("EditFieldTwice", context -> render(context, false))
                .withPlay(play -> {
                    final Play screen = play.screen();
                    play.findByText("Reject test feeds");
                    play.click(play.getByText("Fields", StroomDom.LINK_TAB_LABEL));
                    play.click(play.findByText("System"));
                    final Query edit = play.getByTitle("Edit Selected Field");
                    play.waitFor(() -> play.expect(edit).not().toHaveAttribute("aria-disabled"));
                    play.click(edit);
                    final Play first = dialog(screen, "Edit Field");
                    play.expect(first.getByLabelText("Type")).toHaveValue("Text");
                    play.click(first.getByLabelText("Type"));
                    play.click(screen.findByText("Boolean", ".selection-popup *"));
                    play.waitFor(() -> play.expect(first.getByLabelText("Type")).toHaveValue("Boolean"));
                    play.click(first.getByRole("button", StroomDom.button("OK")));
                    play.waitFor(() -> play.expect(screen.queryByText("Edit Field", StroomDom.DIALOG_TITLE))
                            .toBeNull());
                    // Edit again, without selecting the field again
                    play.expect(edit).not().toHaveAttribute("aria-disabled");
                    play.click(edit);
                    final Play second = dialog(screen, "Edit Field");
                    play.expect(second.getByLabelText("Name")).toHaveValue("System");
                    play.expect(second.getByLabelText("Type")).toHaveValue("Boolean");
                    play.click(second.getByRole("button", StroomDom.button("Cancel")));
                    play.waitFor(() -> play.expect(screen.queryByText("Edit Field", StroomDom.DIALOG_TITLE))
                            .toBeNull());
                    expectNoProblems(play);
                })
                // A renamed field stays selected as it now is: Edit again shows the new name. The old
                // name was once left selected, and a second Edit threw
                .story("RenameFieldTwice", context -> render(context, false))
                .withPlay(play -> {
                    final Play screen = play.screen();
                    play.findByText("Reject test feeds");
                    play.click(play.getByText("Fields", StroomDom.LINK_TAB_LABEL));
                    play.click(play.findByText("System"));
                    final Query edit = play.getByTitle("Edit Selected Field");
                    play.waitFor(() -> play.expect(edit).not().toHaveAttribute("aria-disabled"));
                    play.click(edit);
                    final Play first = dialog(screen, "Edit Field");
                    play.clear(first.getByLabelText("Name"));
                    play.type(first.getByLabelText("Name"), "Zone");
                    play.click(first.getByRole("button", StroomDom.button("OK")));
                    play.waitFor(() -> play.expect(screen.queryByText("Edit Field", StroomDom.DIALOG_TITLE))
                            .toBeNull());
                    play.findByText("Zone");
                    play.waitFor(() -> play.expect(play.getByText("Zone").closest(StroomDom.GRID_ROW))
                            .toHaveAttribute("aria-selected", "true"));
                    play.click(edit);
                    final Play second = dialog(screen, "Edit Field");
                    play.expect(second.getByLabelText("Name")).toHaveValue("Zone");
                    play.click(second.getByRole("button", StroomDom.button("Cancel")));
                    expectNoProblems(play);
                })
                // Deleting the last field selects the one before it (UI-GUIDE.md, "What a list
                // selects"); it once selected none
                .story("DeleteLastFieldSelectsPrevious", context -> render(context, false, true, false))
                .withPlay(play -> {
                    final Play screen = play.screen();
                    play.findByText("Reject test feeds");
                    play.click(play.getByText("Fields", StroomDom.LINK_TAB_LABEL));
                    play.click(play.findByText("System"));
                    play.click(play.getByTitle("Delete Selected Fields"));
                    screen.findByText("Are you sure you want to delete the selected field?");
                    play.click(screen.getByRole("button", StroomDom.button("OK")));
                    play.waitFor(() -> play.expect(play.queryByText("System")).toBeNull());
                    final Query edit = play.getByTitle("Edit Selected Field");
                    play.waitFor(() -> play.expect(edit).not().toHaveAttribute("aria-disabled"));
                    play.click(edit);
                    play.expect(dialog(screen, "Edit Field").getByLabelText("Name")).toHaveValue("Feed");
                });
    }

    private static Play dialog(final Play screen, final String caption) {
        return screen.within(screen.findByText(caption, StroomDom.DIALOG_TITLE).closest(StroomDom.DIALOG));
    }

    // The names of the fields, in the order the grid shows them
    private static String fieldOrder(final Element container) {
        if (container == null) {
            return null;
        }
        final String text = container.getInnerText();
        final int feed = text.indexOf("Feed");
        final int system = text.indexOf("System");
        if (feed < 0 || system < 0) {
            return null;
        }
        return feed < system
                ? "Feed,System"
                : "System,Feed";
    }

    private static boolean headingEchoingItself(final Query headerRow) {
        final Element thead = headerRow.element().get();
        if (thead == null) {
            return false;
        }
        final NodeList<Element> titled = thead.getElementsByTagName("*");
        for (int i = 0; i < titled.getLength(); i++) {
            final Element element = titled.getItem(i);
            final String title = element.getTitle();
            if (title != null && !title.isEmpty() && title.equals(element.getInnerText().trim())) {
                return true;
            }
        }
        return false;
    }

    private static boolean hasNewFirstRule(final String body) {
        final List<?> rules = list(body, "rules");
        if (rules.isEmpty()) {
            return false;
        }
        for (final Object rule : rules) {
            final Map<?, ?> map = (Map<?, ?>) rule;
            if ("Drop everything else".equals(map.get("name"))) {
                return JsonValues.parse("1").equals(map.get("ruleNumber"))
                       || "1".equals(String.valueOf(map.get("ruleNumber")));
            }
        }
        return false;
    }

    private static boolean hasEnvironment(final String body) {
        for (final Object field : list(body, "fields")) {
            if ("Environment".equals(((Map<?, ?>) field).get("fldName"))) {
                return true;
            }
        }
        return false;
    }

    private static List<?> list(final String body, final String name) {
        if (body == null) {
            return List.of();
        }
        final Object value = ((Map<?, ?>) JsonValues.parse(body)).get(name);
        return value instanceof List
                ? (List<?>) value
                : List.of();
    }

    private static void expectNoProblems(final Play play) {
        play.expect(play.spy(ScreenHarness.ALERT_SPY)).not().toHaveBeenCalled();
        play.expect(play.spy(ScreenHarness.UNHANDLED_REQUEST_SPY)).not().toHaveBeenCalled();
    }

    private static RestFixtures fixtures(final int saveMillis) {
        return RestFixtures.builder()
                .get(RULES_PATH, RestReply.json(RULES))
                .post(ConditionFixture.READ_CONDITION, request -> CONDITIONS.read(request.getBody()))
                .put(RULES_PATH, request -> RestReply.json(request.getBody())
                        .delayed(request.getBody().contains(NEWER_RULE)
                                ? 0
                                : saveMillis))
                .build();
    }

    // Adds a condition to the rule's expression and leaves it, so that Stroom reads it
    private static void addCondition(final Play play, final Play dialog, final String condition) {
        play.click(dialog.getByTitle("Add Condition"));
        final Query box = dialog.getByRole("textbox", "Condition, in StroomQL");
        play.waitFor(() -> play.expect(box).toHaveValue(""));
        play.click(box);
        play.type(box, condition);
        play.keyboard("{Escape}");
        play.waitFor(() -> play.expect(dialog.queryByRole("textbox", "Condition, in StroomQL")).toBeNull());
    }

    private static void addRule(final Play play, final String name) {
        play.click(play.getByTitle("New Rule"));
        final Play dialog = dialog(play.screen(), "Edit Rule");
        play.type(dialog.querySelector("#ruleRuleName"), name);
        play.click(dialog.getByRole("button", StroomDom.button("OK")));
        play.findByText(name);
    }

    private static Widget render(final StoryContext context, final boolean obfuscateFeed) {
        // A UI config with obfuscated fields; the confirmation is Stroom's real dialog
        return render(context, obfuscateFeed, obfuscateFeed, false);
    }

    private static Widget render(final StoryContext context,
                                 final boolean obfuscateFeed,
                                 final boolean realAlerts,
                                 final boolean readOnly) {
        return render(context, FIXTURES, obfuscateFeed, realAlerts, readOnly);
    }

    private static Widget render(final StoryContext context,
                                 final RestFixtures fixtures,
                                 final boolean obfuscateFeed,
                                 final boolean realAlerts,
                                 final boolean readOnly) {
        final ProcessingScreenGinjector injector = GWT.create(ProcessingScreenGinjector.class);
        final ScreenHarness.Builder builder = ScreenHarness.builder(context, fixtures)
                .injector(injector);
        if (obfuscateFeed) {
            builder.startup(startup -> startup.extendedUiConfig(OBFUSCATING_UI_CONFIG));
        }
        if (realAlerts) {
            builder.realAlerts();
        }
        final ScreenHarness harness = builder.build();
        harness.afterStartUp(() -> {
            if (readOnly) {
                // Narrows what the screen provides, as a read-only document would. Here, not
                // before, so the root is made (and disposed) with each opening, as the leak check
                // opens and closes the screen
                harness.getComponentRoot().provide(Contexts.READ_ONLY, ContextValue.of(true));
            }
            final RuleSetTabController screen = injector.getRuleSetTabController();
            harness.show(screen);
        });
        return harness.asWidget();
    }

    // Another open document, with changes, as far as a save is concerned
    private static final class OtherDocument implements DocumentTabData, HasSave {

        @Override
        public DocRef getDocRef() {
            return new DocRef("XSLT", "other-1", "Other");
        }

        @Override
        public SvgImage getIcon() {
            return SvgImage.DOCUMENT_XSLT;
        }

        @Override
        public String getLabel() {
            return "Other";
        }

        @Override
        public boolean isCloseable() {
            return true;
        }

        @Override
        public String getType() {
            return "XSLT";
        }

        @Override
        public void save() {
            // Saved elsewhere
        }

        @Override
        public boolean isDirty() {
            return true;
        }
    }
}

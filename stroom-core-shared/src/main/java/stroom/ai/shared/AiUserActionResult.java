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

package stroom.ai.shared;

import stroom.dashboard.shared.DashboardConfig;
import stroom.docref.DocRef;
import stroom.explorer.shared.ExplorerNode;

import com.fasterxml.jackson.annotation.JsonCreator;
import com.fasterxml.jackson.annotation.JsonInclude;
import com.fasterxml.jackson.annotation.JsonInclude.Include;
import com.fasterxml.jackson.annotation.JsonProperty;
import com.fasterxml.jackson.annotation.JsonPropertyOrder;

import java.util.List;
import java.util.Objects;

/// What happened when the user clicked a button an MCP tool's result offered (see `UserActions`).
@JsonInclude(Include.NON_NULL)
@JsonPropertyOrder(alphabetic = true)
public class AiUserActionResult {

    @JsonProperty
    private final boolean done;
    @JsonProperty
    private final String message;
    @JsonProperty
    private final DocRef openDocument;
    @JsonProperty
    private final String createQueryName;
    @JsonProperty
    private final String createQueryText;
    @JsonProperty
    private final String createDashboardName;
    @JsonProperty
    private final DashboardConfig createDashboardConfig;
    @JsonProperty
    private final AiCreateVisualisation createVisualisation;
    @JsonProperty
    private final List<AiCreateVisualisation> createVisualisations;
    @JsonProperty
    private final AiCreateExtraction createExtraction;
    @JsonProperty
    private final AiChangeExtraction changeExtraction;
    @JsonProperty
    private final ExplorerNode createDashboardFolder;
    @JsonProperty
    private final String createDictionaryName;
    @JsonProperty
    private final String createDictionaryWords;
    @JsonProperty
    private final boolean pending;

    /// @param done         True if the action was done.
    /// @param message      What happened, or why it was not done.
    /// @param openDocument A document for the browser to open, or null.
    public AiUserActionResult(final Boolean done,
                              final String message,
                              final DocRef openDocument) {
        this(done, message, openDocument, null, null, null, null, null, null);
    }

    /// @param done            True if the action was done.
    /// @param message         What happened, or why it was not done.
    /// @param openDocument    A document for the browser to open, or null.
    /// @param createQueryName For a create_query action, the name to suggest in Stroom's New Query dialog, or null.
    /// @param createQueryText For a create_query action, the StroomQL to put in the new query once created, or
    ///                        null.
    public AiUserActionResult(final Boolean done,
                              final String message,
                              final DocRef openDocument,
                              final String createQueryName,
                              final String createQueryText) {
        this(done, message, openDocument, createQueryName, createQueryText, null, null, null, null);
    }

    /// @param done            True if the action was done.
    /// @param message         What happened, or why it was not done.
    /// @param openDocument    A document for the browser to open, or null.
    /// @param createQueryName For a create_query action, the name to suggest in Stroom's New Query dialog, or null.
    /// @param createQueryText For a create_query action, the StroomQL to put in the new query once created, or
    ///                        null.
    /// @param createDashboardName   For a create_dashboard action, the name to suggest in Stroom's New Dashboard
    ///                              dialog, or null.
    /// @param createDashboardConfig For a create_dashboard action, the settings to give the new dashboard once
    ///                              created, or null.
    /// @param createVisualisation   For a create_visualisation action, what to create and where to wire it up,
    ///                              or null.
    /// @param createVisualisations  For a create_visualisations action, each chart to create and where to wire it
    ///                              up, or null.
    public AiUserActionResult(final Boolean done,
                              final String message,
                              final DocRef openDocument,
                              final String createQueryName,
                              final String createQueryText,
                              final String createDashboardName,
                              final DashboardConfig createDashboardConfig,
                              final AiCreateVisualisation createVisualisation,
                              final List<AiCreateVisualisation> createVisualisations) {
        this(done, message, openDocument, createQueryName, createQueryText, createDashboardName,
                createDashboardConfig, createVisualisation, createVisualisations, null, null);
    }

    /// @param done                  True if the action was done.
    /// @param message               What happened, or why it was not done.
    /// @param openDocument          A document for the browser to open, or null.
    /// @param createQueryName       For a create_query action, the name to suggest, or null.
    /// @param createQueryText       For a create_query action, the StroomQL of the new query, or null.
    /// @param createDashboardName   For a create_dashboard action, the name to suggest, or null.
    /// @param createDashboardConfig For a create_dashboard action, the new dashboard's settings, or null.
    /// @param createVisualisation   For a create_visualisation action, what to create, or null.
    /// @param createVisualisations  For a create_visualisations action, each chart to create, or null.
    /// @param createExtraction      For a create_extraction_pipeline action, what would be written, for the user to
    ///                              confirm, or null.
    /// @param changeExtraction      For a change_extraction_pipeline action, the change that would be written, for
    ///                              the user to confirm, or null.
    public AiUserActionResult(final Boolean done,
                              final String message,
                              final DocRef openDocument,
                              final String createQueryName,
                              final String createQueryText,
                              final String createDashboardName,
                              final DashboardConfig createDashboardConfig,
                              final AiCreateVisualisation createVisualisation,
                              final List<AiCreateVisualisation> createVisualisations,
                              final AiCreateExtraction createExtraction,
                              final AiChangeExtraction changeExtraction) {
        this(done, message, openDocument, createQueryName, createQueryText, createDashboardName,
                createDashboardConfig, createVisualisation, createVisualisations, createExtraction, changeExtraction,
                null);
    }

    /// @param done                  True if the action was done.
    /// @param message               What happened, or why it was not done.
    /// @param openDocument          A document for the browser to open, or null.
    /// @param createQueryName       For a create_query action, the name to suggest, or null.
    /// @param createQueryText       For a create_query action, the StroomQL of the new query, or null.
    /// @param createDashboardName   For a create_dashboard action, the name to suggest, or null.
    /// @param createDashboardConfig For a create_dashboard action, the new dashboard's settings, or null.
    /// @param createVisualisation   For a create_visualisation action, what to create, or null.
    /// @param createVisualisations  For a create_visualisations action, each chart to create, or null.
    /// @param createExtraction      For a create_extraction_pipeline action, what would be written, for the user to
    ///                              confirm, or null.
    /// @param changeExtraction      For a change_extraction_pipeline action, the change that would be written, for
    ///                              the user to confirm, or null.
    /// @param createDashboardFolder For a new dashboard, the folder to suggest in the New Dashboard dialog, or null
    ///                              for the one selected in the Explorer tree.
    public AiUserActionResult(final Boolean done,
                              final String message,
                              final DocRef openDocument,
                              final String createQueryName,
                              final String createQueryText,
                              final String createDashboardName,
                              final DashboardConfig createDashboardConfig,
                              final AiCreateVisualisation createVisualisation,
                              final List<AiCreateVisualisation> createVisualisations,
                              final AiCreateExtraction createExtraction,
                              final AiChangeExtraction changeExtraction,
                              final ExplorerNode createDashboardFolder) {
        this(done, message, openDocument, createQueryName, createQueryText, createDashboardName,
                createDashboardConfig, createVisualisation, createVisualisations, createExtraction, changeExtraction,
                createDashboardFolder, null, null);
    }

    /// @param done                  True if the action was done.
    /// @param message               What happened, or why it was not done.
    /// @param openDocument          A document for the browser to open, or null.
    /// @param createQueryName       For a create_query action, the name to suggest, or null.
    /// @param createQueryText       For a create_query action, the StroomQL of the new query, or null.
    /// @param createDashboardName   For a create_dashboard action, the name to suggest, or null.
    /// @param createDashboardConfig For a create_dashboard action, the new dashboard's settings, or null.
    /// @param createVisualisation   For a create_visualisation action, what to create, or null.
    /// @param createVisualisations  For a create_visualisations action, each chart to create, or null.
    /// @param createExtraction      For a create_extraction_pipeline action, what would be written, for the user to
    ///                              confirm, or null.
    /// @param changeExtraction      For a change_extraction_pipeline action, the change that would be written, for
    ///                              the user to confirm, or null.
    /// @param createDashboardFolder For a new dashboard, the folder to suggest in the New Dashboard dialog, or null
    ///                              for the one selected in the Explorer tree.
    /// @param createDictionaryName  For a create_dictionary action, the name to suggest in Stroom's New Dictionary
    ///                              dialog, or null.
    /// @param createDictionaryWords For a create_dictionary action, the words to give the new dictionary once
    ///                              created, one a line, or null.
    public AiUserActionResult(final Boolean done,
                              final String message,
                              final DocRef openDocument,
                              final String createQueryName,
                              final String createQueryText,
                              final String createDashboardName,
                              final DashboardConfig createDashboardConfig,
                              final AiCreateVisualisation createVisualisation,
                              final List<AiCreateVisualisation> createVisualisations,
                              final AiCreateExtraction createExtraction,
                              final AiChangeExtraction changeExtraction,
                              final ExplorerNode createDashboardFolder,
                              final String createDictionaryName,
                              final String createDictionaryWords) {
        this(done, message, openDocument, createQueryName, createQueryText, createDashboardName,
                createDashboardConfig, createVisualisation, createVisualisations, createExtraction, changeExtraction,
                createDashboardFolder, createDictionaryName, createDictionaryWords, false);
    }

    /// @param done                  True if the action was done.
    /// @param message               What happened, or why it was not done.
    /// @param openDocument          A document for the browser to open, or null.
    /// @param createQueryName       For a create_query action, the name to suggest, or null.
    /// @param createQueryText       For a create_query action, the StroomQL of the new query, or null.
    /// @param createDashboardName   For a create_dashboard action, the name to suggest, or null.
    /// @param createDashboardConfig For a create_dashboard action, the new dashboard's settings, or null.
    /// @param createVisualisation   For a create_visualisation action, what to create, or null.
    /// @param createVisualisations  For a create_visualisations action, each chart to create, or null.
    /// @param createExtraction      For a create_extraction_pipeline action, what would be written, or null.
    /// @param changeExtraction      For a change_extraction_pipeline action, the change that would be written, or
    ///                              null.
    /// @param createDashboardFolder For a new dashboard, the folder to suggest, or null.
    /// @param createDictionaryName  For a create_dictionary action, the name to suggest, or null.
    /// @param createDictionaryWords For a create_dictionary action, the words, or null.
    /// @param pending               True if the action was not done and its button can still be used, as the message
    ///                              says why (e.g. a step to do first, or a drop not run yet).
    @JsonCreator
    public AiUserActionResult(@JsonProperty("done") final Boolean done,
                              @JsonProperty("message") final String message,
                              @JsonProperty("openDocument") final DocRef openDocument,
                              @JsonProperty("createQueryName") final String createQueryName,
                              @JsonProperty("createQueryText") final String createQueryText,
                              @JsonProperty("createDashboardName") final String createDashboardName,
                              @JsonProperty("createDashboardConfig") final DashboardConfig createDashboardConfig,
                              @JsonProperty("createVisualisation") final AiCreateVisualisation createVisualisation,
                              @JsonProperty("createVisualisations")
                              final List<AiCreateVisualisation> createVisualisations,
                              @JsonProperty("createExtraction") final AiCreateExtraction createExtraction,
                              @JsonProperty("changeExtraction") final AiChangeExtraction changeExtraction,
                              @JsonProperty("createDashboardFolder") final ExplorerNode createDashboardFolder,
                              @JsonProperty("createDictionaryName") final String createDictionaryName,
                              @JsonProperty("createDictionaryWords") final String createDictionaryWords,
                              @JsonProperty("pending") final Boolean pending) {
        this.done = Objects.requireNonNullElse(done, false);
        this.message = message;
        this.openDocument = openDocument;
        this.createQueryName = createQueryName;
        this.createQueryText = createQueryText;
        this.createDashboardName = createDashboardName;
        this.createDashboardConfig = createDashboardConfig;
        this.createVisualisation = createVisualisation;
        this.createVisualisations = createVisualisations;
        this.createExtraction = createExtraction;
        this.changeExtraction = changeExtraction;
        this.createDashboardFolder = createDashboardFolder;
        this.createDictionaryName = createDictionaryName;
        this.createDictionaryWords = createDictionaryWords;
        this.pending = Objects.requireNonNullElse(pending, false);
    }

    /// @param message Why the action was not done, and what to do before using its button again.
    /// @return The result of an action that was not done, whose button can still be used.
    public static AiUserActionResult stillPending(final String message) {
        return new AiUserActionResult(false, message, null, null, null, null, null, null, null, null, null, null, null,
                null, true);
    }

    /// @param name   The name to suggest in Stroom's New Dashboard dialog.
    /// @param config The settings to give the new dashboard once created.
    /// @return The result of a create_dashboard action that can be done.
    public static AiUserActionResult createDashboard(final String name, final DashboardConfig config) {
        return new AiUserActionResult(true, null, null, null, null, name, config, null, null);
    }

    /// @param name   The name to suggest in Stroom's New Dashboard dialog.
    /// @param config The settings to give the new dashboard once created.
    /// @param folder The folder to suggest in the dialog.
    /// @return The result of an action that makes a new dashboard, in a folder of its own choosing.
    public static AiUserActionResult createDashboard(final String name,
                                                     final DashboardConfig config,
                                                     final ExplorerNode folder) {
        return new AiUserActionResult(true, null, null, null, null, name, config, null, null, null, null, folder);
    }

    /// @param name  The name to suggest in Stroom's New Dictionary dialog.
    /// @param words The words to give the new dictionary once created, one a line.
    /// @return The result of a create_dictionary action that can be done.
    public static AiUserActionResult createDictionary(final String name, final String words) {
        return new AiUserActionResult(true, null, null, null, null, null, null, null, null, null, null, null, name,
                words);
    }

    /// @param createVisualisation What to create and where to wire it up.
    /// @return The result of a create_visualisation action that can be done.
    public static AiUserActionResult createVisualisation(final AiCreateVisualisation createVisualisation) {
        return new AiUserActionResult(true, null, null, null, null, null, null, createVisualisation, null);
    }

    /// @param createVisualisations Each chart to create and where to wire it up.
    /// @return The result of a create_visualisations action that can be done.
    public static AiUserActionResult createVisualisations(final List<AiCreateVisualisation> createVisualisations) {
        return new AiUserActionResult(true, null, null, null, null, null, null, null, createVisualisations);
    }

    /// @param createExtraction What would be written, for the user to confirm.
    /// @return The result of a create_extraction_pipeline action that can be done.
    public static AiUserActionResult createExtraction(final AiCreateExtraction createExtraction) {
        return new AiUserActionResult(true, null, null, null, null, null, null, null, null, createExtraction, null);
    }

    /// @param changeExtraction The change that would be written, for the user to confirm.
    /// @return The result of a change_extraction_pipeline action that can be done.
    public static AiUserActionResult changeExtraction(final AiChangeExtraction changeExtraction) {
        return new AiUserActionResult(true, null, null, null, null, null, null, null, null, null, changeExtraction);
    }

    /// @return True if the action was done.
    public boolean isDone() {
        return done;
    }

    /// @return What happened, or why it was not done.
    public String getMessage() {
        return message;
    }

    /// @return A document for the browser to open, or null.
    public DocRef getOpenDocument() {
        return openDocument;
    }

    /// @return For a create_query action, the name to suggest in Stroom's New Query dialog, or null.
    public String getCreateQueryName() {
        return createQueryName;
    }

    /// @return For a create_query action, the StroomQL to put in the new query once created, or null.
    public String getCreateQueryText() {
        return createQueryText;
    }

    /// @return For a create_dashboard action, the name to suggest in Stroom's New Dashboard dialog, or null.
    public String getCreateDashboardName() {
        return createDashboardName;
    }

    /// @return For a create_dashboard action, the settings to give the new dashboard once created, or null.
    public DashboardConfig getCreateDashboardConfig() {
        return createDashboardConfig;
    }

    /// @return For a create_visualisation action, what to create and where to wire it up, or null.
    public AiCreateVisualisation getCreateVisualisation() {
        return createVisualisation;
    }

    /// @return For a create_visualisations action that can be done, each chart to create and where to wire it up;
    /// otherwise null.
    public List<AiCreateVisualisation> getCreateVisualisations() {
        return createVisualisations;
    }

    /// @return For a create_extraction_pipeline action that can be done, what would be written, for the user to
    /// confirm; otherwise null.
    public AiCreateExtraction getCreateExtraction() {
        return createExtraction;
    }

    /// @return For a change_extraction_pipeline action that can be done, the change that would be written, for the
    /// user to confirm; otherwise null.
    /// @return For a new dashboard, the folder to suggest in the New Dashboard dialog, or null for the one selected
    /// in the Explorer tree.
    public ExplorerNode getCreateDashboardFolder() {
        return createDashboardFolder;
    }

    public AiChangeExtraction getChangeExtraction() {
        return changeExtraction;
    }

    /// @return True if the action was not done and its button can still be used: the message says why.
    public boolean isPending() {
        return pending;
    }

    /// @return For a create_dictionary action, the name to suggest in Stroom's New Dictionary dialog, or null.
    public String getCreateDictionaryName() {
        return createDictionaryName;
    }

    /// @return For a create_dictionary action, the words to give the new dictionary once created, one a line, or
    /// null.
    public String getCreateDictionaryWords() {
        return createDictionaryWords;
    }
}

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

package stroom.ai.impl;

import stroom.docref.DocRef;

import java.util.List;
import java.util.Map;

/// A step that is the user's, offered as a button on a tool call's card, as kept (within its
/// [ToolResultRecord]) once Stroom has checked it. Everything shown is written by Stroom, from its own state;
/// the server's own wording is only kept for [#after] conditions, shown as plain text.
///
/// @param id        The server's id for the action, unique within the result.
/// @param action    What the button does, one of the [UserActions] actions.
/// @param label     The button's text, written by Stroom.
/// @param details   What Stroom knows about what the button affects, e.g. a filter's selection, or null.
/// @param warning   Something the user should know before they click, written by Stroom, or null.
/// @param filterId  The processor filter, for enabling and disabling filters.
/// @param doc       The document the action is about (with its name as Stroom has it), or null. For an
///                  Elasticsearch drop request, the Elastic Cluster it is for, when Stroom can tell, which its Done
///                  button checks.
/// @param request   An Elasticsearch request for the cluster admin, to show read-only, or the StroomQL of a query to
///                  create, or null.
/// @param after     What should be done first: other actions' labels, or the server's conditions.
/// @param expiresMs When the button stops working.
/// @param status    Whether the button has been used.
/// @param outcome   What happened when it was used, or null.
/// @param name       The name suggested for a document to create (e.g. a query), or null.
/// @param codeChange For a proposed code change (apply_code_change), what it changes and the code it was proposed
///                   against, or null. The proposed code is in `request` and the element's document in `doc`.
/// @param dashboardChange For a proposed change to a dashboard table (apply_dashboard_change), what it changes,
///                        or null. The dashboard is in `doc`.
/// @param newDashboard    For a proposed new dashboard (create_dashboard), how it is built, or null. Its StroomQL is
///                        in `request`, its data source in `doc` and its suggested name in `name`.
public record UserActionRecord(String id,
                               String action,
                               String label,
                               String details,
                               String warning,
                               Integer filterId,
                               DocRef doc,
                               String request,
                               List<String> after,
                               long expiresMs,
                               Status status,
                               String outcome,
                               String name,
                               CodeChange codeChange,
                               DashboardChange dashboardChange,
                               NewDashboard newDashboard) {

    /// @return A builder with no values set: no details, warning, filter, document, request, name or proposed
    /// change, nothing to do first, expiring at 0, pending, with no outcome.
    public static Builder builder() {
        return new Builder();
    }

    /// @return A builder holding this action's values, to derive another action from it.
    public Builder copy() {
        return new Builder()
                .id(id)
                .action(action)
                .label(label)
                .details(details)
                .warning(warning)
                .filterId(filterId)
                .doc(doc)
                .request(request)
                .after(after)
                .expiresMs(expiresMs)
                .status(status)
                .outcome(outcome)
                .name(name)
                .codeChange(codeChange)
                .dashboardChange(dashboardChange)
                .newDashboard(newDashboard);
    }

    /// @param status  The new status.
    /// @param outcome What happened.
    /// @return This action with the status and outcome changed.
    public UserActionRecord withStatus(final Status status, final String outcome) {
        return copy()
                .status(status)
                .outcome(outcome)
                .build();
    }

    /// A change to a stepping element's code that the agent proposed, which the user can review and apply to the
    /// element's editor, unsaved.
    ///
    /// @param pipeline     The pipeline being stepped.
    /// @param element      The element's id, as named in the pipeline.
    /// @param baseCode     The element's code the change was proposed against, as the user had it (unsaved edits
    ///                     included). The change is only applied while the editor still holds it.
    /// @param baseHash     The SHA-256 of the base code, as hex.
    /// @param snapshotHash The hash of the tab snapshot the base code came from, or null.
    /// @param added        How many lines the change adds or changes to.
    /// @param removed      How many lines the change removes or changes from.
    public record CodeChange(DocRef pipeline,
                             String element,
                             String baseCode,
                             String baseHash,
                             String snapshotHash,
                             int added,
                             int removed) {

    }

    /// A change to a table on a dashboard that the agent proposed, which the user can apply to the open dashboard
    /// with a button, unsaved.
    ///
    /// @param component    The table, by its name as the user sees it.
    /// @param componentId  The table's component id.
    /// @param snapshotHash The hash of the dashboard's settings as the user had them when it was proposed
    ///                     ([stroom.ai.shared.AiTabSnapshotPart#hashText(String)] of its dashboard part). The
    ///                     change is only applied while the dashboard still has them.
    /// @param editable     True if the user could edit the dashboard when it was proposed.
    /// @param operations   The operations, as the browser applies them.
    /// @param changes      Each operation in plain language, written by Stroom.
    /// @param charts       The charts Stroom AI generated whose Visualisations are given the settings added to
    ///                     Stroom since they were generated, as the change is applied (as a setting it changes may
    ///                     be one of them); none if null, as in a change proposed before there were any.
    public record DashboardChange(String component,
                                  String componentId,
                                  String snapshotHash,
                                  boolean editable,
                                  List<Map<String, Object>> operations,
                                  List<String> changes,
                                  List<DocRef> charts) {

    }

    /// A new dashboard that the agent proposed, which the user can create with a button.
    ///
    /// @param queryType Whether its query is kept as StroomQL or turned into a classic expression query, as
    ///                  [DashboardBuilder] names them.
    /// @param preview   True if it has a data preview below its table.
    /// @param outline   For a classic dashboard, what its Query and Table hold, in plain words, written by Stroom
    ///                  and shown in place of the StroomQL it is built from; empty or null for StroomQL.
    public record NewDashboard(String queryType,
                               boolean preview,
                               List<String> outline) {

    }

    /// Whether a button has been used.
    public enum Status {
        PENDING,
        DONE,
        FAILED,
        /// Left to the user, who dismissed the card: they do it (or not) themselves in Stroom.
        DISMISSED
    }


    // --------------------------------------------------------------------------------


    /// Builds a [UserActionRecord], with each value as its component of the same name.
    public static final class Builder {

        private String id;
        private String action;
        private String label;
        private String details;
        private String warning;
        private Integer filterId;
        private DocRef doc;
        private String request;
        private List<String> after = List.of();
        private long expiresMs;
        private Status status = Status.PENDING;
        private String outcome;
        private String name;
        private CodeChange codeChange;
        private DashboardChange dashboardChange;
        private NewDashboard newDashboard;

        private Builder() {
        }

        /// @param id The server's id for the action.
        /// @return This builder.
        public Builder id(final String id) {
            this.id = id;
            return this;
        }

        /// @param action What the button does.
        /// @return This builder.
        public Builder action(final String action) {
            this.action = action;
            return this;
        }

        /// @param label The button's text.
        /// @return This builder.
        public Builder label(final String label) {
            this.label = label;
            return this;
        }

        /// @param details What Stroom knows about what the button affects, or null.
        /// @return This builder.
        public Builder details(final String details) {
            this.details = details;
            return this;
        }

        /// @param warning Something the user should know before they click, or null.
        /// @return This builder.
        public Builder warning(final String warning) {
            this.warning = warning;
            return this;
        }

        /// @param filterId The processor filter, or null.
        /// @return This builder.
        public Builder filterId(final Integer filterId) {
            this.filterId = filterId;
            return this;
        }

        /// @param doc The document the action is about, or null.
        /// @return This builder.
        public Builder doc(final DocRef doc) {
            this.doc = doc;
            return this;
        }

        /// @param request The request, query or proposed code, or null.
        /// @return This builder.
        public Builder request(final String request) {
            this.request = request;
            return this;
        }

        /// @param after What should be done first.
        /// @return This builder.
        public Builder after(final List<String> after) {
            this.after = after;
            return this;
        }

        /// @param expiresMs When the button stops working.
        /// @return This builder.
        public Builder expiresMs(final long expiresMs) {
            this.expiresMs = expiresMs;
            return this;
        }

        /// @param status Whether the button has been used.
        /// @return This builder.
        public Builder status(final Status status) {
            this.status = status;
            return this;
        }

        /// @param outcome What happened when it was used, or null.
        /// @return This builder.
        public Builder outcome(final String outcome) {
            this.outcome = outcome;
            return this;
        }

        /// @param name The name suggested for a document to create, or null.
        /// @return This builder.
        public Builder name(final String name) {
            this.name = name;
            return this;
        }

        /// @param codeChange The proposed code change, or null.
        /// @return This builder.
        public Builder codeChange(final CodeChange codeChange) {
            this.codeChange = codeChange;
            return this;
        }

        /// @param dashboardChange The proposed dashboard change, or null.
        /// @return This builder.
        public Builder dashboardChange(final DashboardChange dashboardChange) {
            this.dashboardChange = dashboardChange;
            return this;
        }

        /// @param newDashboard The proposed new dashboard, or null.
        /// @return This builder.
        public Builder newDashboard(final NewDashboard newDashboard) {
            this.newDashboard = newDashboard;
            return this;
        }

        /// @return The action.
        public UserActionRecord build() {
            return new UserActionRecord(id, action, label, details, warning, filterId, doc, request, after,
                    expiresMs, status, outcome, name, codeChange, dashboardChange, newDashboard);
        }
    }
}

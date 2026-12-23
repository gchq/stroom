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

package stroom.mcp.impl.tools;

import stroom.ai.impl.tools.StroomLinks;
import stroom.docref.DocRef;
import stroom.documentation.shared.DocumentationDoc;
import stroom.pipeline.shared.PipelineDoc;
import stroom.util.shared.NullSafe;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;

/// What a promotion shows the user once done: its card's steps (only what comes before enabling a new filter:
/// dropping the build's test Elasticsearch index, or emptying its Lucene index) and, in the chat, how to start
/// processing, each pipeline and document a plain link: the existing pipelines (an earlier version's, or those whose
/// filters select the same feeds) and what to do about their filters, then the new pipelines and their new filters,
/// created disabled. No button only opens a document, and none enables, disables or ends a filter: that is the user's,
/// in Stroom.
final class PromotionLinks {

    /// The most buttons a card shows, as Stroom AI's chat caps them.
    static final int MAX_CARD_ACTIONS = 20;
    /// The heading of the section saying how to start processing.
    static final String STARTING_PROCESSING = "### Starting processing";

    private PromotionLinks() {
        // Static only.
    }

    /// The card's buttons: the steps coming before enabling a filter, in the order given, as many as the card has
    /// room for. A document is linked in the chat instead ([#startingProcessing]), never a button only opening it.
    ///
    /// @param first The steps before enabling the new filters, any of them null (left out).
    /// @return The buttons, at most [#MAX_CARD_ACTIONS].
    static List<Map<String, Object>> card(final List<Map<String, Object>> first) {
        return first.stream()
                .filter(Objects::nonNull)
                .limit(MAX_CARD_ACTIONS)
                .toList();
    }

    /// The section saying how to start processing, as Markdown: the existing pipelines (if any) and what to do about
    /// their filters, then the new pipelines with their new filters (their ids, disabled) and what comes first, then
    /// the other promoted documents, each a plain link; then the steps to take, if any.
    ///
    /// @param links     How the caller links to Stroom.
    /// @param filters   The filters promotion made for the promoted pipelines, in order.
    /// @param followOns The filters it made for pipelines reading an earlier version's Events, in order.
    /// @param artefacts The documents to link, each with what the user finds there.
    /// @param promoted  The UUIDs of the documents the promotion moved out of the build.
    /// @param steps     The steps to take before or after enabling, numbered, or none.
    /// @return The section.
    static String startingProcessing(final StroomLinks links,
                                     final List<Map<String, Object>> filters,
                                     final List<Map<String, Object>> followOns,
                                     final List<Artefact> artefacts,
                                     final Set<String> promoted,
                                     final List<String> steps) {
        final Map<String, DocRef> byName = new LinkedHashMap<>();
        artefacts.forEach(artefact -> byName.putIfAbsent(artefact.doc().getName(), artefact.doc()));
        final List<String> existing = new ArrayList<>();
        final List<String> others = new ArrayList<>();
        for (final Artefact artefact : artefacts) {
            final boolean pipeline = PipelineDoc.TYPE.equals(artefact.doc().getType());
            if (pipeline && !promoted.contains(artefact.doc().getUuid())) {
                existing.add("- " + link(links, artefact.doc()) + ": " + artefact.why() + ".");
            } else if (!pipeline && !DocumentationDoc.TYPE.equals(artefact.doc().getType())) {
                // The documentation is in the layout above: only what the user opens to check the result is linked.
                others.add("- " + link(links, artefact.doc()) + ": " + artefact.why() + ".");
            }
        }
        final List<String> made = new ArrayList<>();
        filters.forEach(filter -> made.add(newFilter(links, filter, byName, null)));
        followOns.forEach(filter -> made.add(newFilter(links, filter, byName, filter.get("reads"))));
        final List<String> out = new ArrayList<>(List.of(STARTING_PROCESSING, "", "Each new filter is created "
                                                                               + "disabled. Once enabled it reads "
                                                                               + "every stream of its selection, "
                                                                               + "existing streams included. "
                                                                               + "Enabling, ending or splitting "
                                                                               + "filters is yours, on each "
                                                                               + "pipeline's Processors tab."));
        if (!existing.isEmpty()) {
            out.addAll(List.of("", "#### Existing pipelines", ""));
            out.addAll(existing);
        }
        if (!made.isEmpty()) {
            out.addAll(List.of("", "#### New pipelines", ""));
            out.addAll(made);
        }
        if (!others.isEmpty()) {
            out.addAll(List.of("", "#### Indexes", ""));
            out.addAll(others);
        }
        if (!steps.isEmpty()) {
            out.addAll(List.of("", "#### Before and after enabling", ""));
            out.addAll(steps);
        }
        return String.join("\n", out);
    }

    // A new filter's line: its pipeline linked, the filter's id and state, what it reads, and what comes first.
    private static String newFilter(final StroomLinks links,
                                    final Map<String, Object> filter,
                                    final Map<String, DocRef> byName,
                                    final Object reads) {
        final String name = String.valueOf(filter.get("pipeline"));
        final DocRef pipeline = byName.get(name);
        final String linked = pipeline != null
                ? link(links, pipeline)
                : filter.get("pipeline_link") instanceof final String target
                        ? "[" + name + "](" + target + ")"
                        : name;
        final StringBuilder sb = new StringBuilder("- ").append(linked).append(": filter ")
                .append(filter.get("filter_id")).append(", ").append(Boolean.TRUE.equals(filter.get("enabled"))
                        ? "enabled"
                        : "disabled");
        if (reads != null) {
            final DocRef read = byName.get(String.valueOf(reads));
            sb.append(", reads the Events of ").append(read != null
                    ? link(links, read)
                    : "'" + reads + "'");
        } else if (filter.get("stream_type") != null) {
            sb.append(", reads ").append(filter.get("stream_type"));
            if (filter.get("feed") != null) {
                sb.append(" of feed '").append(filter.get("feed")).append("'");
            } else if (filter.get("feeds") instanceof final List<?> feeds) {
                sb.append(" of feeds ").append(String.join(", ", feeds.stream().map(String::valueOf).toList()));
            }
        }
        sb.append(".");
        for (final String key : List.of(PromotionProcessing.BUILD_FILTERS_RUNNING, "before_enabling")) {
            if (filter.get(key) != null) {
                final String said = String.valueOf(filter.get(key)).strip();
                sb.append(" ").append(Character.toUpperCase(said.charAt(0))).append(said.substring(1))
                        .append(said.endsWith(".")
                                ? ""
                                : ".");
            }
        }
        if (filter.get(PromotionProcessing.BUILD_FILTERS) instanceof final List<?> own && !own.isEmpty()) {
            sb.append(" The build's own: ").append(String.join("; ", own.stream().map(String::valueOf).toList()))
                    .append(".");
        }
        return sb.toString();
    }

    /// A filter as the user is shown it: its id and its pipeline, linked where the link is known, never a bare id.
    ///
    /// @param filter What promotion made for a pipeline: its `filter_id`, `pipeline` and `pipeline_link`.
    /// @return E.g. `filter 191 on [ACME-V1.0-Events](link)`, or `filter 191 on pipeline 'ACME-V1.0-Events'` with no
    /// link.
    static String filterOn(final Map<String, Object> filter) {
        return filterOn(filter.get("filter_id"), filter);
    }

    /// @param filterId A filter's id.
    /// @param filter   What promotion made for the pipeline the filter is on (its `pipeline` and `pipeline_link`).
    /// @return The filter with its pipeline, as [#filterOn(Map)] says it.
    static String filterOn(final Object filterId, final Map<String, Object> filter) {
        final String name = String.valueOf(filter.get("pipeline"));
        return "filter " + filterId + " on " + (filter.get("pipeline_link") instanceof final String target
                                                 && !target.isBlank()
                ? "[" + name + "](" + target + ")"
                : "pipeline '" + name + "'");
    }

    // A document as a plain Markdown link that opens it in Stroom.
    private static String link(final StroomLinks links, final DocRef doc) {
        return "[" + NullSafe.nonBlankStringElse(doc.getName(), doc.getUuid()) + "](" + links.documentTarget(doc)
               + ")";
    }


    // --------------------------------------------------------------------------------


    /// A document the promotion links, and what the user finds there.
    ///
    /// @param doc The document, its type given.
    /// @param why What the user finds or does there.
    record Artefact(DocRef doc, String why) {

        /// @param doc The document, its type given.
        /// @param why What the user finds or does there.
        Artefact {
            Objects.requireNonNull(doc, "doc");
            Objects.requireNonNull(doc.getUuid(), "doc uuid");
        }
    }
}

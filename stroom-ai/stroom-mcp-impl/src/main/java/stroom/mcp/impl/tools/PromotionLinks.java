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

import stroom.ai.impl.tools.JsonValues;
import stroom.ai.impl.tools.StroomLinks;
import stroom.dashboard.shared.DashboardDoc;
import stroom.dictionary.shared.DictionaryDoc;
import stroom.docref.DocRef;
import stroom.documentation.shared.DocumentationDoc;
import stroom.feed.shared.FeedDoc;
import stroom.index.shared.LuceneIndexDoc;
import stroom.pipeline.shared.PipelineDoc;
import stroom.pipeline.shared.TextConverterDoc;
import stroom.pipeline.shared.XsltDoc;
import stroom.search.elastic.shared.ElasticIndexDoc;
import stroom.util.shared.NullSafe;

import java.util.ArrayList;
import java.util.Comparator;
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
    static final String WHAT_TO_DO_NEXT = "### What to do next";
    /// On a filter promotion made: its pipeline's kind in words ([#kindOf]), e.g. `indexing pipeline`, where it is
    /// known from what the pipeline's stages do.
    static final String PIPELINE_KIND = "pipeline_kind";
    /// What an artefact is, for a new version's earlier index doc linked beside its own: never one to check the
    /// documents in, as the new version's filters don't index into it.
    static final String EARLIER_INDEX = "the earlier version's index";
    // The kind of a translation pipeline, in words.
    private static final String TRANSLATION = "translation pipeline";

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

    /// What to do once the build is promoted, as Markdown: one numbered list in the order to do it. First the build's
    /// own filters to disable and what each index needs before it indexes (the cluster admin's request to copy, said
    /// to run before the indexing filter is enabled: Stroom can't tell when it was run, so nothing waits on it but the
    /// order said here), then each new filter to enable, its pipeline linked with its kind (translation first; an
    /// indexing filter once the filter whose Events it reads has processed them), then checking the index, what the
    /// earlier versions keep, other requests for the cluster admin, and how to pause. Then the earlier and related
    /// pipelines not linked in a step already, each linked.
    ///
    /// @param links      How the caller links to Stroom.
    /// @param filters    The filters promotion made for the promoted pipelines, in order.
    /// @param followOns  The filters it made for pipelines reading an earlier version's Events, in order.
    /// @param artefacts  The documents to link, each with what the user finds there.
    /// @param promoted   The UUIDs of the documents the promotion moved out of the build.
    /// @param kinds      Each promoted pipeline's kind in words ([#kindOf]), by its name.
    /// @param dashboards The verification dashboards promoted, each searching its index.
    /// @param later      What else to know of the earlier versions, as sentences, or none.
    /// @param otherDrops The cluster admin's other requests (a test index the build left), as the card's steps.
    /// @return The section.
    @SuppressWarnings("checkstyle:ParameterNumber")
    static String whatToDoNext(final StroomLinks links,
                               final List<Map<String, Object>> filters,
                               final List<Map<String, Object>> followOns,
                               final List<Artefact> artefacts,
                               final Set<String> promoted,
                               final Map<String, String> kinds,
                               final List<DocRef> dashboards,
                               final List<String> later,
                               final List<Map<String, Object>> otherDrops) {
        final Map<String, DocRef> byName = new LinkedHashMap<>();
        artefacts.forEach(artefact -> byName.putIfAbsent(artefact.doc().getName(), artefact.doc()));
        final List<Map<String, Object>> enabling = new ArrayList<>(filters.stream()
                .filter(filter -> !Boolean.TRUE.equals(filter.get("enabled")))
                .sorted(Comparator.comparingInt(filter -> enableOrder(filter, kinds)))
                .toList());
        followOns.stream().filter(filter -> !Boolean.TRUE.equals(filter.get("enabled"))).forEach(enabling::add);
        final List<String> steps = new ArrayList<>();
        filters.forEach(filter -> {
            if (filter.get(PromotionProcessing.BUILD_FILTERS_RUNNING) != null) {
                steps.add(sentence(String.valueOf(filter.get(PromotionProcessing.BUILD_FILTERS_RUNNING))));
            }
        });
        // What comes before an indexing filter, then the filters to enable, numbered on from it.
        final List<Map<String, Object>> indexing = filters.stream()
                .filter(filter -> filter.get(PromotionProcessing.BEFORE) != null)
                .toList();
        final int enableFrom = steps.size() + indexing.size() + 1;
        final Map<Object, Integer> stepOf = new LinkedHashMap<>();
        for (int n = 0; n < enabling.size(); n++) {
            stepOf.put(enabling.get(n).get("filter_id"), enableFrom + n);
        }
        indexing.forEach(filter -> steps.add(beforeIndexing(links, filter, byName,
                stepOf.get(filter.get("filter_id")))));
        enabling.forEach(filter -> steps.add(enable(links, filter, byName, kinds, stepOf)));
        final String check = checkIndex(links, dashboards, artefacts);
        if (check != null) {
            steps.add(check);
        }
        later.forEach(said -> steps.add(sentence(said)));
        for (final Map<String, Object> drop : otherDrops) {
            if (drop != null && drop.get("request") != null) {
                steps.add("Your cluster admin can also run `" + drop.get("request") + "` in Kibana Dev Tools: "
                          + stop(lowerFirst(String.valueOf(drop.get("summary")))));
            }
        }
        if (!enabling.isEmpty()) {
            steps.add("To pause processing, disable a filter again on its pipeline's Processors tab. When you "
                      + "enable it again, it carries on from where it stopped.");
        }
        final List<String> out = new ArrayList<>(List.of(WHAT_TO_DO_NEXT, ""));
        if (!enabling.isEmpty()) {
            out.add("The new processor filters are disabled. Enable them in this order, each on its pipeline's "
                    + "Processors tab. Once enabled, a filter processes all its streams, existing ones included."
                    + (enabling.stream().anyMatch(filter -> TRANSLATION.equals(kinds.get(
                    String.valueOf(filter.get("pipeline")))))
                    ? " New data on the feed waits until the translation filter is enabled."
                    : ""));
            out.add("");
        }
        for (int n = 0; n < steps.size(); n++) {
            out.add((n + 1) + ". " + steps.get(n));
        }
        // The earlier and related pipelines not linked in the steps already.
        final String stepsSaid = String.join("\n", steps);
        final List<String> existing = new ArrayList<>();
        for (final Artefact artefact : artefacts) {
            if (PipelineDoc.TYPE.equals(artefact.doc().getType()) && !promoted.contains(artefact.doc().getUuid())
                && !stepsSaid.contains("](" + links.documentTarget(artefact.doc()) + ")")) {
                existing.add("- " + link(links, artefact.doc(), "pipeline") + ": " + stop(artefact.why()));
            }
        }
        if (!existing.isEmpty()) {
            out.addAll(List.of("", "#### Earlier and related pipelines", ""));
            out.addAll(existing);
        }
        return String.join("\n", out);
    }

    // The order new filters are enabled in: translation first, then the others, indexing last.
    private static int enableOrder(final Map<String, Object> filter, final Map<String, String> kinds) {
        final String kind = kinds.get(String.valueOf(filter.get("pipeline")));
        if (TRANSLATION.equals(kind)) {
            return 0;
        }
        return filter.get(PromotionProcessing.BEFORE) != null || filter.get(PromotionProcessing.WAITS_FOR) != null
                ? 2
                : 1;
    }

    // What an indexing filter's index needs before it is enabled, as a step.
    private static String beforeIndexing(final StroomLinks links,
                                         final Map<String, Object> filter,
                                         final Map<String, DocRef> byName,
                                         final Integer enableStep) {
        final String index = String.valueOf(filter.get(PromotionProcessing.INDEX));
        final String step = enableStep == null
                ? "the indexing filter"
                : "the indexing filter (step " + enableStep + ")";
        final String before = String.valueOf(filter.get(PromotionProcessing.BEFORE));
        if (PromotionProcessing.DROP.equals(before)) {
            final List<Map<String, Object>> requests = requests(filter);
            final String said;
            if (requests.size() == 1) {
                said = "run `" + requests.getFirst().get("request") + "`";
            } else if (requests.size() > 1) {
                said = "run `" + requests.get(0).get("request") + "` if it is a data stream, otherwise `"
                       + requests.get(1).get("request") + "`";
            } else {
                said = "drop it";
            }
            return "Ask your cluster admin to empty the Elasticsearch index '" + index + "' before you enable " + step
                   + ": in Kibana Dev Tools, " + said + ". The request is also shown below, to copy. Stroom can't "
                   + "tell when it has been run, so check with them before you go on.";
        }
        if (PromotionProcessing.EMPTY.equals(before)) {
            return "Delete the shards of " + linkOrName(links, byName, index, "Lucene index") + " on its Shards tab, "
                   + "so it starts empty, before you enable " + step + ".";
        }
        return "Before you enable " + step + ": " + stop(lowerFirst(String.valueOf(
                filter.get("before_enabling"))).replaceFirst("\\. Enable it after .*$", ""));
    }

    // The cluster admin's requests among a filter's steps.
    private static List<Map<String, Object>> requests(final Map<String, Object> filter) {
        if (!(filter.get(UserActionEntries.USER_ACTIONS) instanceof final List<?> actions)) {
            return List.of();
        }
        return actions.stream()
                .filter(Map.class::isInstance)
                .map(action -> JsonValues.mapOrEmpty(action))
                .filter(action -> action.get("request") != null)
                .toList();
    }

    // A new filter to enable, as a step: its pipeline linked with its kind, what it processes, what goes first.
    private static String enable(final StroomLinks links,
                                 final Map<String, Object> filter,
                                 final Map<String, DocRef> byName,
                                 final Map<String, String> kinds,
                                 final Map<Object, Integer> stepOf) {
        final String name = String.valueOf(filter.get("pipeline"));
        final String fallback;
        if (filter.get(PIPELINE_KIND) instanceof final String known && !known.isBlank()) {
            fallback = known;
        } else if (filter.get(PromotionProcessing.INDEX) != null) {
            fallback = "indexing pipeline";
        } else {
            fallback = "pipeline";
        }
        final String kind = NullSafe.nonBlankStringElse(kinds.get(name), fallback);
        final DocRef pipeline = byName.get(name);
        final String linked = pipeline != null
                ? link(links, pipeline, kind)
                : filter.get("pipeline_link") instanceof final String target && !target.isBlank()
                        ? "[" + kind + " " + name + "](" + target + ")"
                        : kind + " '" + name + "'";
        final StringBuilder sb = new StringBuilder();
        final Object waitsFor = filter.get(PromotionProcessing.WAITS_FOR);
        if (waitsFor != null) {
            final Integer step = stepOf.get(waitsFor);
            sb.append("Once filter ").append(waitsFor).append(step == null
                    ? ""
                    : " (step " + step + ")").append(" has processed the build's streams, enable filter ");
        } else {
            sb.append("Enable filter ");
        }
        sb.append(filter.get("filter_id")).append(" on the ").append(linked).append(".");
        if (filter.get("reads") != null) {
            final DocRef read = byName.get(String.valueOf(filter.get("reads")));
            sb.append(" It reads the Events of the ").append(read != null
                    ? link(links, read, TRANSLATION)
                    : TRANSLATION + " '" + filter.get("reads") + "'").append(".");
        } else if (filter.get("feed") != null) {
            sb.append(" It processes the ").append(streamsOf(filter)).append(" of feed '").append(filter.get("feed"))
                    .append("'.");
        } else if (filter.get("feeds") instanceof final List<?> feeds) {
            sb.append(" It processes the ").append(streamsOf(filter)).append(" of feeds ")
                    .append(String.join(", ", feeds.stream().map(feed -> "'" + feed + "'").toList())).append(".");
        }
        if (filter.get(PromotionSwitchOver.OLD_SELECTIONS) instanceof final List<?> old) {
            old.stream()
                    .filter(PromotionSwitchOver.OldSelection.class::isInstance)
                    .map(PromotionSwitchOver.OldSelection.class::cast)
                    .forEach(selection -> sb.append(" ").append(alsoProcesses(links, selection, kind)));
        }
        if (filter.get(PromotionProcessing.BUILD_FILTERS) instanceof final List<?> own && !own.isEmpty()) {
            sb.append(" The build's own filters on it: ")
                    .append(String.join("; ", own.stream().map(String::valueOf).toList())).append(".");
        }
        return sb.toString();
    }

    // An older filter selecting a new filter's feeds too, as one sentence: its pipeline linked, with the new
    // pipeline's kind (it selects the same streams), and what to do so the streams aren't processed twice.
    private static String alsoProcesses(final StroomLinks links,
                                        final PromotionSwitchOver.OldSelection selection,
                                        final String kind) {
        final String feeds = (selection.moving().size() == 1
                ? "feed "
                : "feeds ") + String.join(", ", selection.moving());
        final String others;
        if (!selection.staying().isEmpty()) {
            others = " (and " + String.join(", ", selection.staying()) + ")";
        } else if (selection.unlisted() != null) {
            others = " (and perhaps others)";
        } else {
            others = "";
        }
        final String filter = "Filter " + selection.filterId() + " on the " + link(links, selection.pipeline(), kind);
        if (!selection.running()) {
            return filter + ", disabled, also selects " + feeds + others + ": if you enable it, both process the "
                   + "same streams.";
        }
        return filter + " also processes " + feeds + others + ": " + (others.isEmpty()
                ? "disable it first"
                : "take " + (selection.moving().size() == 1
                        ? "the feed"
                        : "those feeds") + " out of it first") + ", or both process the same streams.";
    }

    // The streams a filter processes, by their type where it is known, e.g. "Raw Events streams".
    private static String streamsOf(final Map<String, Object> filter) {
        return filter.get("stream_type") == null
                ? "streams"
                : filter.get("stream_type") + " streams";
    }

    // Checking the index, as a step: each verification dashboard linked, with each promoted index; null for none. An
    // earlier version's index doc, linked among the artefacts, isn't one to check: the new version's filters never
    // index into it.
    private static String checkIndex(final StroomLinks links,
                                     final List<DocRef> dashboards,
                                     final List<Artefact> artefacts) {
        final List<String> indexes = artefacts.stream()
                .filter(artefact -> !EARLIER_INDEX.equals(artefact.why()))
                .map(Artefact::doc)
                .filter(doc -> !PipelineDoc.TYPE.equals(doc.getType())
                               && !DocumentationDoc.TYPE.equals(doc.getType()))
                .map(doc -> link(links, doc, kindOf(doc.getType(), null)))
                .toList();
        if (dashboards.isEmpty() && indexes.isEmpty()) {
            return null;
        }
        final String in = indexes.isEmpty()
                ? ""
                : " in the " + String.join(" and the ", indexes);
        if (dashboards.isEmpty()) {
            return "Once the indexing filter has run, check the documents" + in + ".";
        }
        return "Once the indexing filter has run, check the documents" + in + ": open the "
               + String.join(" or the ", dashboards.stream().map(doc -> link(links, doc, "dashboard")).toList())
               + ", which searches every stream of the last 7 days.";
    }

    // A document named with its kind, linked where it is among the artefacts.
    private static String linkOrName(final StroomLinks links,
                                     final Map<String, DocRef> byName,
                                     final String name,
                                     final String kind) {
        final DocRef doc = byName.get(name);
        return doc != null
                ? "the " + link(links, doc, kind)
                : "the " + kind + " '" + name + "'";
    }

    // Words as a sentence: a capital first and a full stop last.
    private static String sentence(final String said) {
        final String stripped = NullSafe.string(said).strip();
        if (stripped.isEmpty()) {
            return stripped;
        }
        return capitalised(stripped) + (stripped.endsWith(".")
                ? ""
                : ".");
    }

    // Words with a full stop last.
    private static String stop(final String said) {
        final String stripped = NullSafe.string(said).strip();
        return stripped.isEmpty() || stripped.endsWith(".")
                ? stripped
                : stripped + ".";
    }

    // Words with their first letter in lower case.
    private static String lowerFirst(final String said) {
        return NullSafe.isBlankString(said)
                ? NullSafe.string(said)
                : Character.toLowerCase(said.charAt(0)) + said.substring(1);
    }

    /// A document's kind in words, as the user is shown it in a link's text or beside its name, so links to documents
    /// of one name (a pipeline, its XSLT, its index, its documentation) are told apart out of context.
    ///
    /// @param type The document's type, e.g. `Pipeline`.
    /// @param role Its role ([WriteGuard#ROLES], [PromotionLayout#MODULE_ROLES]), or null where it has none.
    /// @return E.g. `translation pipeline`, `Elasticsearch index`, `documentation`.
    static String kindOf(final String type, final String role) {
        final String stage = stageWords(role);
        return switch (NullSafe.string(type)) {
            case PipelineDoc.TYPE -> stage == null
                    ? "pipeline"
                    : stage + " pipeline";
            case XsltDoc.TYPE -> moduleOrStage(role, stage, "XSLT");
            case ElasticIndexDoc.TYPE -> "Elasticsearch index";
            case LuceneIndexDoc.TYPE -> "Lucene index";
            case DashboardDoc.TYPE -> "dashboard";
            case DocumentationDoc.TYPE -> "documentation";
            case FeedDoc.TYPE -> "feed";
            case TextConverterDoc.TYPE -> "text converter";
            case DictionaryDoc.TYPE -> "dictionary";
            default -> NullSafe.nonBlankStringElse(type, "document");
        };
    }

    /// @param said Words, e.g. `translation pipeline`.
    /// @return They with their first letter in capitals, e.g. `Translation pipeline`.
    static String capitalised(final String said) {
        return NullSafe.isBlankString(said)
                ? NullSafe.string(said)
                : Character.toUpperCase(said.charAt(0)) + said.substring(1);
    }

    // A role as the stage it does, in words; null for none.
    private static String stageWords(final String role) {
        if (role == null) {
            return null;
        }
        return switch (role) {
            case "Events" -> "translation";
            case "Records" -> "records";
            case "Indexing" -> "indexing";
            case "CEF" -> "CEF";
            case "Reference" -> "reference data";
            default -> null;
        };
    }

    // An XSLT's kind: a shared module's, else its stage's.
    private static String moduleOrStage(final String role, final String stage, final String what) {
        if ("Common".equals(role)) {
            return "common " + what + " module";
        }
        if ("Helpers".equals(role)) {
            return "helper " + what + " module";
        }
        return stage == null
                ? what
                : stage + " " + what;
    }

    /// A filter as the user is shown it: its id and its pipeline, linked where the link is known, never a bare id.
    ///
    /// @param filter What promotion made for a pipeline: its `filter_id`, `pipeline` and `pipeline_link`.
    /// @return E.g. `filter 191 on the [translation pipeline ACME-V1.0-Events](link)`, or `filter 191 on pipeline
    /// 'ACME-V1.0-Events'` with no link nor kind known ([#PIPELINE_KIND]).
    static String filterOn(final Map<String, Object> filter) {
        return filterOn(filter.get("filter_id"), filter);
    }

    /// @param filterId A filter's id.
    /// @param filter   What promotion made for the pipeline the filter is on (its `pipeline` and `pipeline_link`).
    /// @return The filter with its pipeline, as [#filterOn(Map)] says it.
    static String filterOn(final Object filterId, final Map<String, Object> filter) {
        final String name = String.valueOf(filter.get("pipeline"));
        final String kind = filter.get(PIPELINE_KIND) instanceof final String known && !known.isBlank()
                ? known
                : "pipeline";
        return "filter " + filterId + " on " + (filter.get("pipeline_link") instanceof final String target
                                                 && !target.isBlank()
                ? "the [" + kind + " " + name + "](" + target + ")"
                : kind + " '" + name + "'");
    }

    /// A document linked, its kind in the link's text (e.g. `[translation pipeline ACME-V1.0-Events](...)`), so a
    /// screen reader's list of links tells documents of one name apart.
    ///
    /// @param links How the caller links to Stroom.
    /// @param doc   The document, its type given.
    /// @param kind  What the user calls it, e.g. `dashboard`.
    /// @return The link, as Markdown.
    static String link(final StroomLinks links, final DocRef doc, final String kind) {
        return "[" + kind + " " + NullSafe.nonBlankStringElse(doc.getName(), doc.getUuid()) + "]("
               + links.documentTarget(doc) + ")";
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

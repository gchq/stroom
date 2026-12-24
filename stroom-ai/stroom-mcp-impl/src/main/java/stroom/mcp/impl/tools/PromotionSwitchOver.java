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

import stroom.dictionary.shared.DictionaryDoc;
import stroom.docref.DocRef;
import stroom.meta.shared.MetaFields;
import stroom.pipeline.shared.PipelineDoc;
import stroom.processor.shared.Processor;
import stroom.processor.shared.ProcessorFilter;
import stroom.query.api.ExpressionItem;
import stroom.query.api.ExpressionOperator;
import stroom.query.api.ExpressionOperator.Op;
import stroom.query.api.ExpressionTerm;
import stroom.query.api.ExpressionTerm.Condition;
import stroom.util.shared.NullSafe;

import jakarta.inject.Inject;
import jakarta.inject.Provider;

import java.util.ArrayList;
import java.util.Collection;
import java.util.HashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.function.Predicate;
import java.util.regex.Pattern;

/// Which filters outside the build already select a promotion's new filters' feeds, said as facts: a new version's
/// filter selects only the build's feeds, the earlier version's filters the rest too. Every filter promotion makes is
/// disabled and reads every stream of its selection once enabled, so where an old filter (any pipeline's) selects the
/// same feeds, both process the same streams if both are enabled. Enabling, ending or splitting filters is the
/// user's, in Stroom: the tools change no old filter or dictionary.
///
/// Relationships are read live from the filters' expressions ([PipelineFeeds]), never from Stroom's dependency
/// service, which records only a filter's `docRef` terms.
class PromotionSwitchOver {

    /// The key of a promoted filter's result listing the old filters selecting its feeds.
    static final String OLD_FILTERS = "old_filters";
    /// On a new filter made: the old filters selecting its feeds too, as [OldSelection]s, for the next steps to link
    /// their pipelines; removed before the result is given.
    static final String OLD_SELECTIONS = "old_selections";
    /// What a new filter does beside an old filter selecting the same feeds, said as a fact.
    static final String BOTH_ENABLED = "selects the same streams: if both are enabled, both process them";
    private static final Pattern WILDCARD = Pattern.compile("[*?]");

    private final Provider<ProcessorFilters> processorFiltersProvider;
    private final PipelineFeeds pipelineFeeds;
    private final StreamProcessing streamProcessing;

    /// @param processorFiltersProvider Reads every processor filter the user can see.
    /// @param pipelineFeeds            Reads the feeds a filter selects, its dictionaries' lines among them.
    /// @param streamProcessing         Counts a filter's tasks still to finish.
    @Inject
    PromotionSwitchOver(final Provider<ProcessorFilters> processorFiltersProvider,
                        final PipelineFeeds pipelineFeeds,
                        final StreamProcessing streamProcessing) {
        this.processorFiltersProvider = processorFiltersProvider;
        this.pipelineFeeds = pipelineFeeds;
        this.streamProcessing = streamProcessing;
    }

    /// The old filters selecting each planned filter's feeds.
    ///
    /// @param plan What [PromotionProcessing#promotionProcessing] planned.
    /// @param ours True for a pipeline of the build (by UUID): its filters are the build's own.
    /// @return For each entry of the plan, in its order, the old filters selecting any of its feeds (none for an
    /// entry reading another pipeline's Events, or a feed no old filter selects).
    List<List<OldSelection>> overlaps(final List<PromotionProcessing.Entry> plan, final Predicate<String> ours) {
        if (plan.stream().allMatch(entry -> entry.feeds().isEmpty())) {
            return plan.stream().map(entry -> List.<OldSelection>of()).toList();
        }
        final List<ProcessorFilter> all = processorFiltersProvider.get().all();
        final Map<Object, Object> known = new HashMap<>();
        final List<List<OldSelection>> out = new ArrayList<>();
        for (final PromotionProcessing.Entry entry : plan) {
            final List<OldSelection> found = new ArrayList<>();
            if (!entry.feeds().isEmpty()) {
                for (final ProcessorFilter filter : all) {
                    if (!ours.test(filter.getPipelineUuid())
                        && !Objects.equals(filter.getPipelineUuid(), entry.pipeline().getUuid())) {
                        selection(filter, entry.feeds(), entry.streamType(), known).ifPresent(found::add);
                    }
                }
            }
            out.add(List.copyOf(found));
        }
        return out;
    }

    /// How an old filter selects any of the feeds: which of them it selects, which others it selects, and by what
    /// (its own terms, a dictionary, or a condition whose feeds can't be listed).
    ///
    /// @param filter     A processor filter outside the build.
    /// @param feeds      The new filter's feeds.
    /// @param streamType The new filter's stream type.
    /// @param known      Dictionaries and streams already read.
    /// @return How it selects them; empty when it selects none of them, by stream id (a sample), or another pipeline's
    /// Events (a follow-on: see [PromotionProcessing#followOns]).
    Optional<OldSelection> selection(final ProcessorFilter filter,
                                     final List<String> feeds,
                                     final String streamType,
                                     final Map<Object, Object> known) {
        // A filter with no condition selects every stream.
        final ExpressionOperator expression = Objects.requireNonNullElseGet(
                ProcessorFilterWrites.expressionOf(filter), () -> ExpressionOperator.builder().build());
        if (!ProcessorFilterWrites.selectedIds(expression).isEmpty()
            || ProcessorFilterWrites.namesPipeline(expression)) {
            return Optional.empty();
        }
        final List<String> moving = feeds.stream()
                .filter(feed -> mayRead(expression, feed, streamType, known))
                .toList();
        if (moving.isEmpty()) {
            return Optional.empty();
        }
        final Optional<Set<String>> enumerated = pipelineFeeds.selectedFeeds(expression, known);
        final Set<String> movingLower = lowered(moving);
        final List<String> staying = enumerated.map(found -> found.stream()
                        .filter(feed -> !movingLower.contains(feed.toLowerCase(Locale.ROOT)))
                        .toList())
                .orElse(List.of());
        final List<ExpressionTerm> terms = PipelineFeeds.filterTerms(expression);
        final List<String> inTerms = new ArrayList<>();
        final List<DictionaryUse> dictionaries = new ArrayList<>();
        for (final String feed : moving) {
            boolean placed = false;
            for (final ExpressionTerm term : terms) {
                if (!MetaFields.FIELD_FEED.equals(term.getField())
                    || !pipelineFeeds.filterFeeds(List.of(term), known, true)
                        .contains(feed.toLowerCase(Locale.ROOT))) {
                    continue;
                }
                placed = true;
                if (Condition.IN_DICTIONARY.equals(term.getCondition()) && term.getDocRef() != null) {
                    final DocRef dictionary = new DocRef(DictionaryDoc.TYPE, term.getDocRef().getUuid(),
                            term.getDocRef().getName());
                    dictionaryUse(dictionaries, dictionary).moving().add(feed);
                } else if (!inTerms.contains(feed)) {
                    inTerms.add(feed);
                }
            }
            if (!placed && enumerated.isPresent() && !inTerms.contains(feed)) {
                inTerms.add(feed);
            }
        }
        final DocRef pipeline = new DocRef(PipelineDoc.TYPE, filter.getPipelineUuid(),
                NullSafe.nonBlankStringElse(filter.getPipelineName(), filter.getPipelineUuid()));
        return Optional.of(new OldSelection(filter.getId(), pipeline, running(filter), moving, staying, inTerms,
                List.copyOf(dictionaries), enumerated.isPresent()
                        ? null
                        : unlisted(expression, known)));
    }

    /// What the review says of the old filters selecting the new filters' feeds: per filter, the new filter's feeds
    /// it selects and the others it selects, and that both process the same streams if both are enabled.
    ///
    /// @param plan     What [PromotionProcessing#promotionProcessing] planned.
    /// @param overlaps What [#overlaps] found, in the plan's order.
    /// @return One line per old filter and new filter.
    static List<String> said(final List<PromotionProcessing.Entry> plan, final List<List<OldSelection>> overlaps) {
        final List<String> out = new ArrayList<>();
        for (int i = 0; i < plan.size() && i < overlaps.size(); i++) {
            for (final OldSelection selection : overlaps.get(i)) {
                out.add(selection.said() + ": the new filter of '" + plan.get(i).pipeline().getName() + "' "
                        + BOTH_ENABLED);
            }
        }
        return out;
    }

    /// Notes on each new filter whose feeds old filters select which they are ([#OLD_FILTERS]), as facts, and the
    /// selections themselves ([#OLD_SELECTIONS]); nothing else is changed, the old filters least of all.
    ///
    /// @param overlaps What [#overlaps] found, in the plan's order.
    /// @param made     What [PromotionProcessing#createPromotionFilters] made, in the plan's order: changed in place.
    static void note(final List<List<OldSelection>> overlaps, final List<Map<String, Object>> made) {
        for (int i = 0; i < made.size() && i < overlaps.size(); i++) {
            if (!overlaps.get(i).isEmpty()) {
                made.get(i).put(OLD_FILTERS, overlaps.get(i).stream().map(OldSelection::said).toList());
                made.get(i).put(OLD_SELECTIONS, overlaps.get(i));
            }
        }
    }

    /// What an earlier version keeps once its new version takes the build's feeds: each of its filters that selects
    /// a feed outside the build, or feeds that can't be listed (never advised to be disabled or removed).
    ///
    /// @param predecessor The earlier version.
    /// @param moving      The build's feeds, which move.
    /// @return What each such filter keeps, e.g. `filter 3 (ACME-B)`; none when every filter of it selects only the
    /// build's feeds, or by stream id.
    List<String> keeps(final DocRef predecessor, final Set<String> moving) {
        final Set<String> movingLower = lowered(moving);
        final List<String> out = new ArrayList<>();
        final Map<Object, Object> known = new HashMap<>();
        for (final ProcessorFilter filter : processorFiltersProvider.get().all()) {
            if (!Objects.equals(filter.getPipelineUuid(), predecessor.getUuid())) {
                continue;
            }
            final ExpressionOperator expression = Objects.requireNonNullElseGet(
                    ProcessorFilterWrites.expressionOf(filter), () -> ExpressionOperator.builder().build());
            if (!ProcessorFilterWrites.selectedIds(expression).isEmpty()) {
                continue;
            }
            final Optional<Set<String>> feeds = pipelineFeeds.selectedFeeds(expression, known);
            if (feeds.isEmpty()) {
                out.add("filter " + filter.getId() + " (" + unlisted(expression, known) + ")");
                continue;
            }
            final List<String> staying = feeds.get().stream()
                    .filter(feed -> !movingLower.contains(feed.toLowerCase(Locale.ROOT)))
                    .toList();
            if (!staying.isEmpty()) {
                out.add("filter " + filter.getId() + " (" + String.join(", ", staying) + ")");
            }
        }
        return out;
    }

    /// Which of the feeds are selected twice (by filters of two or more pipelines, enabled or not, as both process it
    /// once enabled), which by no enabled filter (its new streams processed by none), and the tasks still open of the
    /// old filters selecting them: report only, for `build_status` and the promotion's result. Nothing is changed.
    ///
    /// @param feeds      The feeds a promotion moved.
    /// @param streamType Their stream type.
    /// @param newFilters The promotion's new filters, by id: their tasks aren't counted as old ones.
    /// @return One line per feed selected twice or by no enabled filter, and per old filter with tasks open; none
    /// when each feed is selected by one pipeline's enabled filter.
    List<String> selectionReport(final List<String> feeds, final String streamType, final Set<Integer> newFilters) {
        final List<ProcessorFilter> all = processorFiltersProvider.get().all();
        final Map<Object, Object> known = new HashMap<>();
        final List<String> out = new ArrayList<>();
        for (final String feed : feeds) {
            final List<ProcessorFilter> selecting = all.stream()
                    .filter(filter -> {
                        final ExpressionOperator expression = Objects.requireNonNullElseGet(
                                ProcessorFilterWrites.expressionOf(filter), () -> ExpressionOperator.builder().build());
                        return ProcessorFilterWrites.selectedIds(expression).isEmpty()
                               && !ProcessorFilterWrites.namesPipeline(expression)
                               && mayRead(expression, feed, streamType, known);
                    })
                    .toList();
            final List<ProcessorFilter> running = selecting.stream().filter(PromotionSwitchOver::running).toList();
            final Set<String> pipelines = new LinkedHashSet<>();
            selecting.forEach(filter -> pipelines.add(filter.getPipelineUuid()));
            if (pipelines.size() > 1) {
                out.add(feed + " (" + streamType + ") is selected twice, by filters of " + pipelines.size()
                        + " pipelines: " + named(selecting) + ". Once both are enabled, each of its streams is "
                        + "processed by each: enabling, ending or splitting them is the user's, in Stroom");
            }
            if (running.isEmpty()) {
                out.add(feed + " (" + streamType + ") is selected by no enabled filter, so its new streams aren't "
                        + "processed" + (selecting.isEmpty()
                        ? ""
                        : " (" + named(selecting) + ")"));
            }
            for (final ProcessorFilter filter : running) {
                if (newFilters.contains(filter.getId())) {
                    continue;
                }
                final int open = streamProcessing.openTasks(filter.getId(), List.of(feed));
                if (open > 0) {
                    out.add("filter " + filter.getId() + " ('" + NullSafe.nonBlankStringElse(filter.getPipelineName(),
                            filter.getPipelineUuid()) + "') still has " + open + (open >= StreamProcessing.MAX_TASKS
                            ? " or more"
                            : "") + (open == 1
                            ? " task"
                            : " tasks") + " open for " + feed);
                }
            }
        }
        return out;
    }

    // The dictionary's use by the filter, added if not there yet.
    private static DictionaryUse dictionaryUse(final List<DictionaryUse> uses, final DocRef dictionary) {
        for (final DictionaryUse use : uses) {
            if (use.dictionary().getUuid().equals(dictionary.getUuid())) {
                return use;
            }
        }
        final DictionaryUse use = new DictionaryUse(dictionary, new ArrayList<>());
        uses.add(use);
        return use;
    }

    /// Whether a filter's expression may select a stream of the feed and type: exactly for the feed conditions the
    /// tools read (by reference, by name or several names, a wildcard, a dictionary's lines) and a stream type;
    /// anything else (a NOT, an unreadable dictionary, another field) may.
    ///
    /// @param item       A filter's expression, or a part of it.
    /// @param feed       A feed.
    /// @param streamType A stream type.
    /// @param known      Dictionaries and streams already read.
    /// @return True if it selects, or may select, the feed's streams of the type.
    boolean mayRead(final ExpressionItem item,
                    final String feed,
                    final String streamType,
                    final Map<Object, Object> known) {
        if (item instanceof final ExpressionOperator operator) {
            final List<Boolean> results = NullSafe.list(operator.getChildren()).stream()
                    .filter(ExpressionItem::enabled)
                    .map(child -> mayRead(child, feed, streamType, known))
                    .toList();
            final Op op = Objects.requireNonNullElse(operator.op(), Op.AND);
            if (op == Op.NOT || results.isEmpty()) {
                return true;
            }
            return op == Op.OR
                    ? results.contains(true)
                    : !results.contains(false);
        }
        if (!(item instanceof final ExpressionTerm term)) {
            return true;
        }
        final Condition condition = term.getCondition();
        if (MetaFields.FIELD_TYPE.equals(term.getField())
            && (condition == null || condition == Condition.EQUALS)) {
            return NullSafe.string(term.getValue()).strip().equalsIgnoreCase(streamType);
        }
        if (!MetaFields.FIELD_FEED.equals(term.getField())) {
            return true;
        }
        final String wanted = feed.toLowerCase(Locale.ROOT);
        if (condition == Condition.IN_DICTIONARY) {
            final Set<String> lines = pipelineFeeds.filterFeeds(List.of(term), known, true);
            // An unreadable dictionary may list it.
            return lines.isEmpty() || lines.stream().anyMatch(line -> matches(line, wanted));
        }
        if (condition == null || PipelineFeeds.POSITIVE.contains(condition)) {
            return pipelineFeeds.filterFeeds(List.of(term), known, true).stream()
                    .anyMatch(value -> matches(value, wanted));
        }
        if (condition == Condition.NOT_EQUALS) {
            return !matches(NullSafe.string(term.getValue()).strip().toLowerCase(Locale.ROOT), wanted);
        }
        return true;
    }

    // What makes a filter's feeds unlistable, in words.
    private String unlisted(final ExpressionOperator expression, final Map<Object, Object> known) {
        final List<ExpressionTerm> terms = PipelineFeeds.filterTerms(expression);
        final List<ExpressionTerm> feedTerms = terms.stream()
                .filter(term -> MetaFields.FIELD_FEED.equals(term.getField()))
                .toList();
        for (final ExpressionTerm term : feedTerms) {
            if (Condition.IN_DICTIONARY.equals(term.getCondition())
                && pipelineFeeds.filterFeeds(List.of(term), known, true).isEmpty()) {
                return "it selects through dictionary '" + NullSafe.nonBlankStringElse(NullSafe.get(
                        term.getDocRef(), DocRef::getName), "?") + "', which can't be read";
            }
            if (WILDCARD.matcher(NullSafe.string(term.getValue())).find()) {
                return "it selects by the wildcard '" + term.getValue() + "'";
            }
        }
        if (terms.isEmpty()) {
            return "it has no condition, so it selects every feed's streams";
        }
        if (feedTerms.isEmpty()) {
            return "it selects by stream type only, any feed's";
        }
        return "it selects by a condition (a NOT, or another than a feed's name) whose feeds can't be listed";
    }

    // A filter that runs: enabled, and its processor too (a processor not given counts as enabled).
    private static boolean running(final ProcessorFilter filter) {
        return filter.isEnabled() && Optional.ofNullable(filter.getProcessor()).map(Processor::isEnabled)
                .orElse(true);
    }

    // Filters by id and pipeline, e.g. `filter 12 ('ACME-V1.0-Events'), filter 40 ('ACME-V1.1-Events', disabled)`.
    private static String named(final List<ProcessorFilter> filters) {
        return String.join(", ", filters.stream()
                .map(filter -> "filter " + filter.getId() + " ('" + NullSafe.nonBlankStringElse(
                        filter.getPipelineName(), filter.getPipelineUuid()) + "'" + (running(filter)
                        ? ""
                        : ", disabled") + ")")
                .toList());
    }

    // A feed condition's value (lower-cased, a wildcard allowed) matching a feed (lower-cased).
    private static boolean matches(final String value, final String feed) {
        if (!WILDCARD.matcher(value).find()) {
            return value.equals(feed);
        }
        final StringBuilder regex = new StringBuilder();
        for (final char c : value.toCharArray()) {
            switch (c) {
                case '*' -> regex.append(".*");
                case '?' -> regex.append('.');
                default -> regex.append(Pattern.quote(String.valueOf(c)));
            }
        }
        return feed.matches(regex.toString());
    }

    private static Set<String> lowered(final Collection<String> feeds) {
        final Set<String> out = new LinkedHashSet<>();
        feeds.forEach(feed -> out.add(feed.toLowerCase(Locale.ROOT)));
        return out;
    }


    // --------------------------------------------------------------------------------


    /// An old filter selecting some of a new filter's feeds.
    ///
    /// @param filterId     The old filter.
    /// @param pipeline     Its pipeline.
    /// @param running      True if it is enabled (its processor too).
    /// @param moving       The new filter's feeds it selects (or may: see `unlisted`).
    /// @param staying      The other feeds it selects.
    /// @param inTerms      The new filter's feeds its own terms name.
    /// @param dictionaries The dictionaries it selects the new filter's feeds by.
    /// @param unlisted     Why its feeds can't be listed, or null when they can.
    record OldSelection(int filterId,
                        DocRef pipeline,
                        boolean running,
                        List<String> moving,
                        List<String> staying,
                        List<String> inTerms,
                        List<DictionaryUse> dictionaries,
                        String unlisted) {

        /// @param filterId     The old filter.
        /// @param pipeline     Its pipeline.
        /// @param running      True if it runs.
        /// @param moving       The new filter's feeds it selects.
        /// @param staying      The other feeds it selects.
        /// @param inTerms      The new filter's feeds its own terms name.
        /// @param dictionaries The dictionaries it selects the new filter's feeds by.
        /// @param unlisted     Why its feeds can't be listed, or null.
        OldSelection {
            moving = List.copyOf(moving);
            staying = List.copyOf(staying);
            inTerms = List.copyOf(inTerms);
            dictionaries = List.copyOf(dictionaries);
        }

        /// @return What the review says of it: the new filter's feeds it selects too, and the others it selects.
        String said() {
            final StringBuilder sb = new StringBuilder("filter " + filterId + " of pipeline '" + pipeline.getName()
                                                       + "'" + (running
                    ? ""
                    : " (disabled)") + " selects " + String.join(", ", moving));
            for (final DictionaryUse use : dictionaries) {
                sb.append(" (").append(String.join(", ", use.moving())).append(" through dictionary '")
                        .append(use.dictionary().getName()).append("')");
            }
            sb.append(" too");
            if (unlisted != null) {
                sb.append("; ").append(unlisted).append(", so which other feeds it selects can't be listed");
            } else if (staying.isEmpty()) {
                sb.append("; it selects no other feed");
            } else {
                sb.append("; it also selects ").append(String.join(", ", staying));
            }
            return sb.toString();
        }
    }

    /// A dictionary an old filter selects the new filter's feeds by.
    ///
    /// @param dictionary The dictionary.
    /// @param moving     The new filter's feeds it lists.
    record DictionaryUse(DocRef dictionary, List<String> moving) {

    }
}

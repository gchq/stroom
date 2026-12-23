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
import stroom.data.shared.StreamTypeNames;
import stroom.docref.DocRef;
import stroom.meta.shared.Meta;
import stroom.pipeline.shared.PipelineDoc;
import stroom.processor.shared.ProcessorFilter;
import stroom.query.api.ExpressionItem;
import stroom.query.api.ExpressionOperator;
import stroom.query.api.ExpressionTerm;
import stroom.util.logging.LambdaLogger;
import stroom.util.logging.LambdaLoggerFactory;
import stroom.util.logging.LogUtil;
import stroom.util.shared.NullSafe;

import jakarta.inject.Inject;
import jakarta.inject.Provider;

import java.util.ArrayList;
import java.util.Collection;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.TreeSet;
import java.util.function.Predicate;

/// Processor filters outside a build that would take what the build's processing (or its promoted pipelines) writes
/// into a feed: a filter selecting the feed by name, by dictionary, or with no feed condition at all, and taking a
/// stream type written there (Events, Error, Reference, ...), or any type. With no Pipeline condition it takes Events
/// whichever pipeline wrote them; with one (with or without a feed condition), it takes those of the pipelines it
/// names, which may be the build's own or process the same data as the build, so the data is processed twice. Such a
/// filter, often an older pipeline's, would process the build's output as its own. They are named as a warning, never
/// changed: what to do about one is the user's, in Stroom.
///
/// The feeds and types a filter selects are read as the promotion's switch-over reads an old filter's
/// ([PromotionSwitchOver#selection]), its Pipeline conditions set aside: a filter selecting stream ids (a sample) is
/// never one.
class LegacyFilters {

    private static final LambdaLogger LOGGER = LambdaLoggerFactory.getLogger(LegacyFilters.class);

    private final Provider<ProcessorFilters> processorFiltersProvider;
    private final Provider<PromotionSwitchOver> switchOverProvider;
    private final PipelineOutputs pipelineOutputs;
    private final StreamProcessing streamProcessing;
    private final WriteGuard guard;

    /// @param processorFiltersProvider Lists the processor filters the user can see.
    /// @param switchOverProvider       Reads which feeds and types a filter selects.
    /// @param pipelineOutputs          Says what a pipeline writes, and where.
    /// @param streamProcessing         Reads the feeds of the streams a pipeline processes.
    /// @param guard                    Says which pipelines are in a build.
    @Inject
    LegacyFilters(final Provider<ProcessorFilters> processorFiltersProvider,
                  final Provider<PromotionSwitchOver> switchOverProvider,
                  final PipelineOutputs pipelineOutputs,
                  final StreamProcessing streamProcessing,
                  final WriteGuard guard) {
        this.processorFiltersProvider = processorFiltersProvider;
        this.switchOverProvider = switchOverProvider;
        this.pipelineOutputs = pipelineOutputs;
        this.streamProcessing = streamProcessing;
        this.guard = guard;
    }

    /// What a pipeline's processing writes, by feed: its output stream (Events, Reference, ...) into the feed its
    /// stream appender names, else into each input's feed, and an Error stream into each input's feed (Stroom writes a
    /// processing's errors beside its input).
    ///
    /// @param pipeline   The pipeline.
    /// @param inputFeeds The feeds of the streams it processes.
    /// @param outputFeed The feed its output goes to instead of the inputs' (a build's test feed), or null.
    /// @return The stream types written, by feed name, in the order given.
    Map<String, Set<String>> writes(final DocRef pipeline,
                                    final Collection<String> inputFeeds,
                                    final String outputFeed) {
        final Map<String, Set<String>> out = new LinkedHashMap<>();
        for (final String feed : inputFeeds) {
            if (NullSafe.isNonBlankString(feed)) {
                out.computeIfAbsent(feed, ignored -> new LinkedHashSet<>()).add(StreamTypeNames.ERROR);
            }
        }
        if (!pipelineOutputs.writesOutput(pipeline.getUuid())) {
            return out;
        }
        final String type = pipelineOutputs.outputStreamType(pipeline.getUuid());
        final Optional<String> appenderFeed = NullSafe.isNonBlankString(outputFeed)
                ? Optional.of(outputFeed)
                : pipelineOutputs.outputFeed(pipeline.getUuid());
        if (appenderFeed.isPresent()) {
            out.computeIfAbsent(appenderFeed.get(), ignored -> new LinkedHashSet<>()).add(type);
        } else {
            for (final String feed : inputFeeds) {
                if (NullSafe.isNonBlankString(feed)) {
                    out.computeIfAbsent(feed, ignored -> new LinkedHashSet<>()).add(type);
                }
            }
        }
        return out;
    }

    /// As [#writes(DocRef, Collection, String)], for processing the streams given.
    ///
    /// @param pipeline   The pipeline.
    /// @param streamIds  The streams it processes.
    /// @param outputFeed The feed its output goes to instead of the inputs', or null.
    /// @return The stream types written, by feed name.
    Map<String, Set<String>> writes(final DocRef pipeline, final List<Long> streamIds, final String outputFeed) {
        final Set<String> feeds = new LinkedHashSet<>();
        try {
            streamProcessing.metas(streamIds).stream()
                    .map(Meta::getFeedName)
                    .filter(NullSafe::isNonBlankString)
                    .forEach(feeds::add);
        } catch (final RuntimeException e) {
            LOGGER.debug(() -> LogUtil.message("The feeds of streams {} couldn't be read: {}", streamIds,
                    e.getMessage()));
        }
        return writes(pipeline, feeds, outputFeed);
    }

    /// The filters outside the build that would take what is written.
    ///
    /// @param writes The stream types written, by feed name ([#writes]).
    /// @param ours   True for a pipeline (by UUID) whose filters aren't outside the build: the build's own, and
    ///               those it promotes. A pipeline in a build's workspace is never one outside it.
    /// @return Each such filter, in the order Stroom lists them; empty where the user can't read processor filters.
    List<Legacy> selecting(final Map<String, Set<String>> writes, final Predicate<String> ours) {
        if (writes.isEmpty()) {
            return List.of();
        }
        final List<ProcessorFilter> all;
        try {
            all = processorFiltersProvider.get().all();
        } catch (final RuntimeException e) {
            LOGGER.debug(() -> LogUtil.message("The processor filters couldn't be read: {}", e.getMessage()));
            return List.of();
        }
        final PromotionSwitchOver switchOver = switchOverProvider.get();
        final Map<Object, Object> known = new HashMap<>();
        final Map<String, Boolean> inBuild = new HashMap<>();
        final List<Legacy> out = new ArrayList<>();
        for (final ProcessorFilter filter : all) {
            final String pipelineUuid = filter.getPipelineUuid();
            if (pipelineUuid == null || ours.test(pipelineUuid) || inABuild(pipelineUuid, inBuild)) {
                continue;
            }
            final ExpressionOperator expression = ProcessorFilterWrites.expressionOf(filter);
            final List<String> named = ProcessorFilterWrites.pipelineTerms(expression).stream()
                    .map(term -> NullSafe.get(term.getDocRef(), ref -> NullSafe.nonBlankStringElse(ref.getName(),
                            ref.getUuid())))
                    .filter(NullSafe::isNonBlankString)
                    .distinct()
                    .toList();
            // Read with its Pipeline conditions set aside: the feeds and types it takes those pipelines' streams of.
            final ProcessorFilter read = named.isEmpty() || filter.getQueryData() == null
                    ? filter
                    : filter.copy().queryData(filter.getQueryData().copy().expression(withoutPipelines(expression))
                            .build()).build();
            final Set<String> feeds = new LinkedHashSet<>();
            final Set<String> types = new TreeSet<>();
            writes.forEach((feed, written) -> {
                for (final String type : written) {
                    if (switchOver.selection(read, List.of(feed), type, known).isPresent()) {
                        feeds.add(feed);
                        types.add(type);
                    }
                }
            });
            if (!feeds.isEmpty()) {
                out.add(new Legacy(filter.getId(), new DocRef(PipelineDoc.TYPE, pipelineUuid,
                        NullSafe.nonBlankStringElse(filter.getPipelineName(), pipelineUuid)), filter.isEnabled(),
                        List.copyOf(feeds), List.copyOf(types), named));
            }
        }
        return out;
    }

    /// The filters outside the build that would take what processing the streams (or a feed) writes into a feed,
    /// each said as a warning; none where they can't be read.
    ///
    /// @param links      How the caller links to Stroom.
    /// @param pipeline   The pipeline processing.
    /// @param streamIds  The streams it processes, or none for a feed.
    /// @param feed       The feed it processes, or null for streams.
    /// @param outputFeed The feed its output goes to instead of the inputs' (a build's test feed), or null.
    /// @return A line each.
    List<String> saidFor(final StroomLinks links,
                         final DocRef pipeline,
                         final List<Long> streamIds,
                         final String feed,
                         final String outputFeed) {
        try {
            final Map<String, Set<String>> written = feed == null
                    ? writes(pipeline, streamIds, outputFeed)
                    : writes(pipeline, List.of(feed), outputFeed);
            return said(selecting(written, pipeline.getUuid()::equals), links);
        } catch (final RuntimeException e) {
            LOGGER.debug(() -> LogUtil.message("The filters outside the build couldn't be read: {}", e.getMessage()));
            return List.of();
        }
    }

    /// @param legacy The filters found ([#selecting]).
    /// @param links  How the caller links to Stroom.
    /// @return A line each, said as a warning.
    static List<String> said(final List<Legacy> legacy, final StroomLinks links) {
        return legacy.stream().map(found -> found.said(links)).toList();
    }

    // An expression with its Pipeline conditions taken out, at any depth (an operator left empty selects everything,
    // as a filter with no condition does).
    private static ExpressionOperator withoutPipelines(final ExpressionOperator expression) {
        final ExpressionOperator.Builder builder = expression.copy().children(new ArrayList<>());
        for (final ExpressionItem child : NullSafe.list(expression.getChildren())) {
            if (child instanceof final ExpressionOperator operator) {
                builder.addOperator(withoutPipelines(operator));
            } else if (!(child instanceof final ExpressionTerm term)
                       || !ProcessorFilters.PIPELINE.equals(term.getField())) {
                builder.addItem(child);
            }
        }
        return builder.build();
    }

    // A pipeline in a build's workspace (any build's): its filters are a build's, not legacy ones.
    private boolean inABuild(final String pipelineUuid, final Map<String, Boolean> known) {
        return known.computeIfAbsent(pipelineUuid, uuid -> {
            try {
                return guard.buildOf(new DocRef(PipelineDoc.TYPE, uuid)).isPresent();
            } catch (final RuntimeException e) {
                return false;
            }
        });
    }


    // --------------------------------------------------------------------------------


    /// A filter outside the build that would take what the build writes.
    ///
    /// @param filterId Its id.
    /// @param pipeline Its pipeline.
    /// @param enabled  True if it is enabled.
    /// @param feeds    The feeds written to that it selects.
    /// @param types    The stream types written there that it takes.
    /// @param named    The pipelines its Pipeline conditions name; empty for none.
    record Legacy(int filterId,
                  DocRef pipeline,
                  boolean enabled,
                  List<String> feeds,
                  List<String> types,
                  List<String> named) {

        /// @param filterId Its id.
        /// @param pipeline Its pipeline.
        /// @param enabled  True if it is enabled.
        /// @param feeds    The feeds written to that it selects.
        /// @param types    The stream types written there that it takes.
        /// @param named    The pipelines its Pipeline conditions name; empty for none.
        Legacy {
            Objects.requireNonNull(pipeline, "pipeline");
            feeds = List.copyOf(feeds);
            types = List.copyOf(types);
            named = List.copyOf(named);
        }

        /// A filter with no Pipeline condition.
        ///
        /// @param filterId Its id.
        /// @param pipeline Its pipeline.
        /// @param enabled  True if it is enabled.
        /// @param feeds    The feeds written to that it selects.
        /// @param types    The stream types written there that it takes.
        Legacy(final int filterId,
               final DocRef pipeline,
               final boolean enabled,
               final List<String> feeds,
               final List<String> types) {
            this(filterId, pipeline, enabled, feeds, types, List.of());
        }

        /// @param links How the caller links to Stroom.
        /// @return It, as a warning: e.g. `Filter 12 of pipeline 'OLD-Events' (enabled) has no Pipeline condition and
        /// takes feed ACME's Events streams: it would process those this build writes there too. Nothing is changed:
        /// what to do about it is yours, in Stroom (<link>)`; one with a Pipeline condition names its pipelines.
        String said(final StroomLinks links) {
            final String taken = (feeds.size() == 1
                    ? " "
                    : "s ") + String.join(", ", feeds) + "'s " + String.join(", ", types) + " streams";
            return "Filter " + filterId + " of pipeline '" + pipeline.getName() + "' (" + (enabled
                    ? "enabled"
                    : "disabled") + "), outside this build, " + (named.isEmpty()
                    ? "has no Pipeline condition and takes feed" + taken + ": it would process those this build "
                      + "writes there too"
                    : "has a Pipeline condition (" + String.join(", ", named.stream().map(name -> "'" + name + "'")
                            .toList()) + ") and takes feed" + taken + " those write: should one be this build's, or "
                      + "process the same data as this build, it would process that data twice")
                   + ". Nothing is changed: what to do about it is yours, in Stroom ("
                   + links.documentTarget(pipeline) + ")";
        }
    }
}

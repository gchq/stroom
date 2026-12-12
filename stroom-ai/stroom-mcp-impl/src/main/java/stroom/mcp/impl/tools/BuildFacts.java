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

import stroom.ai.impl.tools.ToolRefusal;
import stroom.ai.impl.tools.documents.KeptMapping;

import java.util.Collection;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;

/// What the plan ([BuildPlan]) reads from Stroom about a build: its documents, their streams, its pipelines and what
/// its record says of them. Kept apart from the plan's own logic, which works only from these, so that logic is tested
/// on its own. [StroomBuildFacts] reads them from Stroom, as the user.
///
/// A build's documents are maps: `type`, `uuid`, `name`, `path`, `working_copy_of`, `version_of` and `role`.
interface BuildFacts {

    /// @param build A build's name.
    /// @return Its documents (not its record), in a stable order: by type, name and UUID.
    List<Map<String, Object>> buildDocs(String build);

    /// @param build A build's name.
    /// @return Each feed whose survey for the build was refused because nothing could be read, with why, as its
    /// record keeps them ([BuildRecords#unreadableSurveys]); empty when none was.
    Map<String, String> unreadableSurveys(String build);

    /// @param build A build's name.
    /// @return Where the build's catalogue was confirmed over an earlier survey than the one it has now (the survey
    /// found new kinds of event since), what changed in words; empty when it is current, or not kept with what it
    /// was confirmed over ([InputDigests]).
    default Optional<String> catalogueStale(final String build) {
        return Optional.empty();
    }

    /// Documented event types (catalogued from the vendor's documentation) the build's sample has no record of,
    /// that the user hasn't settled: searched for and found, kept as not seen yet, or left out (decided by the user,
    /// 2026-12-05, [DocumentedTypes]).
    ///
    /// @param build A build's name.
    /// @param docs  Its documents.
    /// @return Why the catalogue step shows for them, in words; empty when there are none.
    default Optional<String> documentedUnsettled(final String build, final List<Map<String, Object>> docs) {
        return Optional.empty();
    }

    /// The streams holding the records the documented search found of documented event types in the build's scope,
    /// which join its sample ([DocumentedTypes#joinedStreams]).
    ///
    /// @param build A build's name.
    /// @param docs  Its documents.
    /// @return The streams; none when there are none.
    default List<Long> documentedStreams(final String build, final List<Map<String, Object>> docs) {
        return List.of();
    }

    /// @param build     A build's name.
    /// @param xsltUuids Its translation XSLTs saved from a mapping.
    /// @return Where one was saved over a catalogue confirmed again since with other content, what changed and
    /// what to do, in words; empty when each is current, or not kept with what it was saved over ([InputDigests]).
    default Optional<String> translationStale(final String build, final List<String> xsltUuids) {
        return Optional.empty();
    }

    /// @param docs A build's documents.
    /// @return Whether the source is catalogued: its source notes hold a catalogue of event types whose every event
    /// type and catch-all the user confirmed (catalogue_event_types).
    boolean catalogued(List<Map<String, Object>> docs);

    /// As [#catalogued(List)], a catalogue that keeps no event type (only drop rules, every record dropped) counting
    /// only once the user confirmed in a form that dropping every record is intended, for that catalogue (decided by
    /// the user 2026-12-03: [CatalogueEventTypesTool#droppedDigest]).
    ///
    /// @param build A build's name.
    /// @param docs  Its documents.
    /// @return Whether the source is catalogued.
    default boolean catalogued(final String build, final List<Map<String, Object>> docs) {
        return catalogued(docs);
    }

    /// Whether the build's confirmed catalogue keeps no event type (none, or only drop rules) and the user hasn't
    /// agreed to go on with it ([CatalogueEventTypesTool#goOnAgreed]): the one thing [#catalogued(String, List)]
    /// still waits for.
    ///
    /// @param build A build's name.
    /// @param docs  Its documents.
    /// @return True while it waits for the user's answer.
    default boolean awaitingGoOn(final String build, final List<Map<String, Object>> docs) {
        return false;
    }

    /// @param build A build's name.
    /// @param docs  Its documents.
    /// @return The raw streams on its feeds, by stream type (`Raw Events`, `Raw Reference`): each stream's `id`,
    /// `feed`, `createMs` and `status`; only each feed's own (created since the feed was).
    Map<String, List<Map<String, Object>>> sampleStreams(String build, List<Map<String, Object>> docs);

    /// @param streamId A raw stream.
    /// @return Its head (the first 20,000 characters or so), cut at the end of its last whole line.
    /// @throws ToolRefusal      if its text can't be read (e.g. the user doesn't have the View Data permission).
    /// @throws RuntimeException if it can't be read otherwise (e.g. it is gone).
    String streamHead(long streamId);

    /// @param text Sample text.
    /// @return Its profile ([SampleProfiling#profile]).
    /// @throws ToolRefusal if it can't be profiled.
    Map<String, Object> profile(String text);

    /// @param xsltUuid An XSLT.
    /// @return The mapping kept in its description, or empty (none kept, or it can't be read).
    Optional<KeptMapping.Kept> xsltMapping(String xsltUuid);

    /// @param build A build.
    /// @return The stages the user said it is not to do, as its record keeps them ([BuildRecords#SKIPPED_STAGES]).
    default Set<String> skippedStages(final String build) {
        return Set.of();
    }

    /// Keeps a stage the user said the build is not to do in its record, so another node, or this one restarted,
    /// goes on past it too.
    ///
    /// @param build A build.
    /// @param stage The stage, as the plan names it.
    default void rememberSkippedStage(final String build, final String stage) {
    }

    /// @param build A build.
    /// @return The sentinel each field separator is read as in the build, by separator (code points), as its record
    /// keeps them ([BuildRecords#separatorSentinels]); none when none is recorded.
    default Map<Integer, Integer> separatorSentinels(final String build) {
        return Map.of();
    }

    /// @param build A build.
    /// @return The sentinels recorded for each feed's field separators, by feed ([BuildRecords#SAMPLE_TEXT] for
    /// sample text) and then separator, as its record keeps them ([BuildRecords#separatorSentinelsByFeed]); none
    /// when none is recorded.
    default Map<String, Map<Integer, Integer>> separatorSentinelsByFeed(final String build) {
        return Map.of();
    }

    /// @param pipeline An events pipeline of the build.
    /// @return The Events streams of the last check_events that reported `ok: false` for its current code
    /// ([BuildRecords#checkFailed]); empty when none is recorded.
    default Optional<List<Long>> checkFailed(final Map<String, Object> pipeline) {
        return Optional.empty();
    }

    /// @param pipelineUuid A pipeline.
    /// @return Its stage and parser.
    /// @throws PipelineUnreadableException if Stroom can't load it.
    PipelineShapes.Shape pipelineShape(String pipelineUuid);

    /// @param pipelineUuid A pipeline.
    /// @return The properties it leaves unset that its chain needs to run (its parser's text converter, its first
    /// XSLT step's xslt), as `element.property`.
    /// @throws PipelineUnreadableException if Stroom can't load it.
    List<String> openSlots(String pipelineUuid);

    /// @param pipeline One of the build's pipelines.
    /// @return Whether its saved code has stepped clean.
    boolean steppedClean(Map<String, Object> pipeline);

    /// @param pipeline One of the build's indexing pipelines.
    /// @return Whether verify_index passed for its current code.
    boolean verified(Map<String, Object> pipeline);

    /// @param pipeline One of the build's indexing pipelines.
    /// @return The streams its last passed verify_index searched (the Events it indexed); empty when its record keeps
    /// none (made before they were kept).
    List<Long> indexedStreams(Map<String, Object> pipeline);

    /// @param streamIds Streams.
    /// @return Those deleted since, or that can't be found (an Events reprocess deletes the Events it replaces).
    Set<Long> goneStreams(Collection<Long> streamIds);

    /// @param pipeline One of the build's pipelines.
    /// @return Whether Events from its current code passed check_events.
    boolean validated(Map<String, Object> pipeline);

    /// @param type A document's type.
    /// @param uuid Its UUID.
    /// @return Its name, if the user can read it.
    Optional<String> docName(String type, String uuid);

    /// The Events streams of one of the build's feeds that show what its translation writes now: not made from a raw
    /// stream since deleted, and, where the build's translation pipelines made any, theirs, made since the
    /// pipeline's XSLT was last saved. Seen in testing: a build's documentation step named the Events of an earlier
    /// run, whose raw stream had been deleted.
    ///
    /// @param feed         One of the build's feeds.
    /// @param translations The UUIDs of the build's translation pipelines.
    /// @return Those Events streams, and the ones left out.
    EventsStreams eventsStreams(Map<String, Object> feed, List<String> translations);

    /// The fields processing reported as read by no rule of the build's translation (its Error streams' "No rule reads
    /// field" lines), less those its XSLT names now (mapped, or listed in ignored_fields): each for the user to have
    /// mapped (then the streams holding it reprocessed) or left out. Asked for by the user: the build doesn't go on
    /// with fields silently unmapped.
    ///
    /// @param events       The build's current Events streams: their raw streams (its samples, or an existing feed's)
    ///                     are where processing reported them.
    /// @param translations The UUIDs of the build's translation pipelines.
    /// @return Each such field, with the raw streams it was reported in, in the order found.
    Map<String, List<Long>> unmappedFields(List<Long> events, List<String> translations);

    /// @param pipelineUuid An indexing pipeline.
    /// @return Where an Elasticsearch indexing pipeline writes (`index name`, `cluster`); empty for others.
    Optional<Map<String, Object>> elasticDestination(String pipelineUuid);

    /// @param pipelineUuid An Elasticsearch indexing pipeline.
    /// @param destination  Where it writes.
    /// @return Why it has no index template agreed with the user for its current code, or empty.
    Optional<String> agreementProblem(String pipelineUuid, Map<String, Object> destination);

    /// @param docs A build's documents.
    /// @return What its pipelines still lack before promotion ([BuildChecks]).
    List<String> buildChecks(List<Map<String, Object>> docs);

    /// @param build A build's name.
    /// @param docs  Its documents.
    /// @return The existing feeds it works from, rather than samples it uploads: those start_build was given
    /// (outside the build), the feed a survey read, and the feeds the production pipelines it copies process.
    /// Never the build's own feeds: in such a build those are test feeds.
    List<String> sourceFeeds(String build, List<Map<String, Object>> docs);

    /// The feeds the build itself is for, among [#sourceFeeds]: those start_build or start_onboarding was given and
    /// those it surveyed, not every feed the production pipelines it copies process (decided by the user,
    /// 2026-11-25: a new version of a translation serving feeds A and B, built for A, moves only A; B stays with the
    /// earlier version). Where the build names none, all of [#sourceFeeds], as before.
    ///
    /// @param build A build's name.
    /// @param docs  Its documents.
    /// @return The feeds it is for.
    default List<String> buildSourceFeeds(final String build, final List<Map<String, Object>> docs) {
        return sourceFeeds(build, docs);
    }

    /// @param build A build of several feeds.
    /// @param docs  Its documents.
    /// @return Whether the user confirmed how its feeds' surveys differ (compare_feeds) for the surveys as they are
    /// now: a survey showing something new since asks again.
    default boolean feedsCompared(final String build, final List<Map<String, Object>> docs) {
        return false;
    }

    /// @param build A build.
    /// @return The feeds it is for, where the user chose one index per feed (create_index_doc); none otherwise.
    default List<String> indexPerFeed(final String build) {
        return List.of();
    }

    /// @param pipelineUuid An indexing pipeline.
    /// @return The name of the index it writes to: its Lucene index doc's, or its Elasticsearch index's; empty when
    /// it writes to none (or can't be read).
    default Optional<String> indexNameOf(final String pipelineUuid) {
        return Optional.empty();
    }

    /// @param surveys The build's survey docs.
    /// @return What they say (`saturated`, `format`, `locations`, `streams`, `sample`), or empty when none can be
    /// read.
    Optional<Map<String, Object>> surveyState(List<Map<String, Object>> surveys);

    /// Whether the build's survey samples open its processing (decided by the user, 2026-12-04): each feed's sample
    /// read as sampled, or stopped early by the user ([SampleGate]).
    ///
    /// @param build   A build.
    /// @param feeds   The existing feeds it works from.
    /// @param surveys The build's survey docs.
    /// @return The verdict; [SampleGate.Verdict#UNKNOWN] where samples don't tell it (the survey's saturation
    /// does).
    default SampleGate.Verdict sampleVerdict(final String build,
                                             final List<String> feeds,
                                             final List<Map<String, Object>> surveys) {
        return SampleGate.Verdict.UNKNOWN;
    }

    /// @param feeds The existing feeds a build works from.
    /// @return Whether a source type registry is promoted beside one of them: a build on it starts at the scope
    /// choice, its parked and new source types offered.
    default boolean registryBeside(final List<String> feeds) {
        return false;
    }

    /// @param build A build.
    /// @param feeds The existing feeds it works from.
    /// @return Whether the build's own registry of one of them holds the scope this build chose (record_source_types
    /// writes it there, whether or not the build has surveyed the feed yet).
    default boolean scopeRecorded(final String build, final List<String> feeds) {
        return false;
    }

    /// @param build   A build.
    /// @param sources The existing feeds it works from.
    /// @return The pipeline already translating what the build is to ([ExistingTranslations#find]): `name`, `uuid`,
    /// and `source_types` for a source type group's; empty when there is none.
    default Optional<Map<String, Object>> existingTranslation(final String build, final List<String> sources) {
        return Optional.empty();
    }

    /// @param build A build.
    /// @return The UUIDs of the build's documents its promotion left in the workspace on purpose and nothing has
    /// changed since (a feed's survey, say: [BuildRecords#keptUnchanged]); none where it wasn't promoted.
    default Set<String> keptAtPromotion(final String build) {
        return Set.of();
    }

    /// @param build A build.
    /// @return The indexing choices the user made in forms for the build ([BuildRecords#indexingChoices]):
    /// `backend` and `naming`, each once made; empty when none is recorded (or the record can't be read).
    default Map<String, Object> indexingChoices(final String build) {
        return Map.of();
    }

    /// @param build A build.
    /// @return The plan for the index the build planned last ([BuildRecords#indexPlannedLast]): `index_name`,
    /// `backend`, `time_field`, and whether the user confirmed it as it is (`confirmed`); empty when the build
    /// keeps none (or a discovery plan, which has no fields to confirm).
    default Optional<Map<String, Object>> indexPlanState(final String build) {
        return Optional.empty();
    }

    /// @param build A build.
    /// @return The indexing pipeline whose new version a build joining a source type group indexes through: where the
    /// plan the build drafted last names the group's index an earlier build made ([FeedIndexDecisions#groupIndexing]),
    /// `index_name`, and the pipeline writing to it (`uuid`, `name`, `new_name`, its next version's name; none where
    /// none is found); empty for any other build.
    default Optional<Map<String, Object>> joinedGroupIndexing(final String build) {
        return Optional.empty();
    }

    /// @param build A build.
    /// @return How the user chose to start it, a pipeline already translating what it is to
    /// ([BuildRecords#startFrom]): `choice` (`existing` or `draft`) and `pipeline`; empty when not asked yet.
    default Optional<Map<String, Object>> startFrom(final String build) {
        return Optional.empty();
    }

    /// @param build A build.
    /// @return The copied translation XSLT rebuild_mapping couldn't read back ([BuildRecords#readBackFailed]):
    /// `xslt` and `why`; empty when none was.
    default Optional<Map<String, Object>> readBackFailed(final String build) {
        return Optional.empty();
    }

    /// @param pipelineUuid A pipeline.
    /// @return Its processor filters, as processing_status gives them (each with `enabled` and `finished`).
    List<Map<String, Object>> processingFilters(String pipelineUuid);

    /// @param pipelineUuid An indexing pipeline.
    /// @return The dashboard columns to suggest for its verification, from its index plan.
    List<String> suggestedColumns(String pipelineUuid);

    /// @param pipelineUuid A pipeline.
    /// @return The UUID of its own XSLT that keeps its mapping, or empty.
    Optional<String> keptXsltUuid(String pipelineUuid);

    /// @param pipelineUuid A pipeline.
    /// @return Whether the tools built its translation, as the start question tells it
    /// ([ExistingTranslations#builtByTools]): false for a hand-written XSLT, a mapping read back from it when it was
    /// described in place included.
    boolean translationBuiltByTools(String pipelineUuid);

    /// @param pipelineUuid A pipeline.
    /// @return Whether its translation keeps a mapping it was generated from
    /// ([ExistingTranslations#keepsGeneratedMapping]): false for a hand-written XSLT (a mapping read back from it
    /// when it was described in place included) and for one the tools wrote as code, which keeps no mapping.
    boolean translationKeepsGeneratedMapping(String pipelineUuid);

    /// @param feeds Feeds' names.
    /// @return The pipelines translating their raw data now (their processor filters read it): each `name` and
    /// `uuid`.
    List<Map<String, Object>> translating(List<String> feeds);

    /// @param build A build.
    /// @return The kind of work it was started as (`events`, `discovery`, `reference` or `assessment`), or empty
    /// when none was named.
    Optional<String> kind(String build);

    /// @param feed A feed's name.
    /// @return Its Reference streams (a reference-data pipeline's output), newest first; empty when it has none.
    List<Long> referenceStreams(String feed);

    /// @param pipelineUuid A pipeline.
    /// @return The feeds its own pipeline references load reference data from, by name.
    List<String> referencedFeeds(String pipelineUuid);


    // --------------------------------------------------------------------------------


    /// A feed's Events streams for the plan.
    ///
    /// @param current  The ids of those showing what the translation writes now: made since its code last changed
    ///                 ([EventsFreshness]).
    /// @param leftOut  The ids of the others: made from a raw stream since deleted, by another pipeline, or before
    ///                 the code last changed.
    /// @param staleRaw The raw streams whose Events the build's pipelines made before their code last changed, and
    ///                 none since: to reprocess.
    record EventsStreams(List<Long> current, List<Long> leftOut, List<Long> staleRaw) {

        /// @param current The ids of those showing what the translation writes now.
        /// @param leftOut The ids of the others.
        EventsStreams(final List<Long> current, final List<Long> leftOut) {
            this(current, leftOut, List.of());
        }
    }
}

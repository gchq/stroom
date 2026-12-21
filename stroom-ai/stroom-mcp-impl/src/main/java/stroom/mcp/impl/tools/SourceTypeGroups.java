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

import stroom.ai.impl.tools.FeedDocNames;
import stroom.ai.impl.tools.JsonValues;
import stroom.ai.impl.tools.ToolCall;
import stroom.ai.impl.tools.ToolCallContext;
import stroom.ai.impl.tools.ToolName;
import stroom.ai.impl.tools.ToolRefusal;
import stroom.ai.impl.tools.ToolText;
import stroom.ai.impl.tools.documents.DocumentAccess;
import stroom.ai.impl.tools.documents.KeptMapping;
import stroom.ai.impl.tools.generation.DataNaming;
import stroom.ai.impl.tools.generation.DumpMode;
import stroom.ai.impl.tools.generation.FieldMapping;
import stroom.ai.impl.tools.generation.HelpersXslt;
import stroom.ai.impl.tools.generation.ModuleChecks;
import stroom.ai.impl.tools.generation.SeenSourceTypes;
import stroom.ai.impl.tools.generation.SharedTemplate;
import stroom.ai.impl.tools.generation.SourceTypeModule;
import stroom.ai.impl.tools.generation.TranslationMapping;
import stroom.ai.impl.tools.generation.XsltGenerator;
import stroom.ai.impl.tools.generation.XsltNames;
import stroom.ai.impl.tools.sample.FeedSampling.SurveyRecord;
import stroom.ai.impl.tools.sample.HeldText;
import stroom.ai.impl.tools.sample.SourceTypeMeta;
import stroom.ai.impl.tools.sample.SourceTypeProfiles;
import stroom.ai.impl.tools.sample.SourceTypeReading;
import stroom.ai.impl.tools.sample.SourceTypeRegistry;
import stroom.ai.impl.tools.sample.SourceTypeRows;
import stroom.ai.impl.tools.sample.SourceTypeScope;
import stroom.ai.impl.tools.sample.SurveyDoc;
import stroom.ai.impl.tools.sample.ToolJson;
import stroom.ai.impl.tools.validation.EventSchema;
import stroom.docref.DocRef;
import stroom.docstore.api.DocumentActionHandler;
import stroom.documentation.shared.DocumentationDoc;
import stroom.pipeline.shared.PipelineDoc;
import stroom.pipeline.shared.XsltDoc;
import stroom.util.logging.LambdaLogger;
import stroom.util.logging.LambdaLoggerFactory;
import stroom.util.logging.LogUtil;
import stroom.util.shared.NullSafe;

import jakarta.inject.Inject;

import java.time.Instant;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.TreeMap;
import java.util.TreeSet;
import java.util.function.Function;
import java.util.function.Predicate;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Collectors;

/// An aggregated feed's source type groups, as `build_translation_xslt group=` builds them: each group the XSLT of a
/// pipeline of its own, translating its source types' records and passing over the rest. The group's mapping is
/// split from the feed's common module (the wrapper's entries every group writes one way, its parts, and the site's
/// shared calls); the common module and the feed's helpers are made when the feed has none. Imports form a chain:
/// the group imports the common module, which imports the helpers and the site's libraries. Once the group is saved,
/// the registry's rows for its source types are set `translated`, naming the group and its XSLT, its pipeline
/// (`<feed> <group>` until create_pipeline makes it) and its output feed (absent for the feed's own Events).
///
/// A later build finds the modules a group imports through its XSLT's imports (a new group's through the registry,
/// which names the feed's newest), beside the feed. A promoted module is never changed in place: a change to it makes a
/// new version of it in the build ([#newModuleVersion]: its version bumped, `<feed> - Common V1.1` after `<feed> -
/// Common`), imported only by the build's group, so the feed's other groups keep importing the version they import now.
/// Each module versions on its own, but the chain is by UUID: a common module importing a helpers' new version is a new
/// version too. Working copies of modules from builds opened before this are refused at promotion; [#toOriginals] still
/// points the build's modules at the originals of unchanged copies.
class SourceTypeGroups {

    private static final LambdaLogger LOGGER = LambdaLoggerFactory.getLogger(SourceTypeGroups.class);

    // What ends a feed's common module's name, before any version: `<feed> - Common`.
    private static final String COMMON_SUFFIX = FeedDocNames.SEPARATOR + FeedDocNames.COMMON;
    // The registry's keys of the feed's modules.
    private static final String HELPERS_KEY = "helpers";
    private static final String COMMON_KEY = "common";
    // The UUID in an import's href.
    private static final Pattern HREF_UUID = Pattern.compile("uuid='([^']+)'");
    // A stream meta header read, as a `meta` entry is kept: stroom:meta('Key').
    private static final Pattern META_READ = Pattern.compile("stroom:meta\\('[^']+'\\)");
    /// How the question begins that puts a value naming another source type of the feed to the user.
    static final String OTHER_SOURCE_TYPE_QUESTION = "A value names another source type of the feed";
    /// The user's answer: the value changes (the XSLT isn't saved with it).
    static final String CHANGE_IT = "Change it";
    /// The user's answer: the value is kept as it is.
    static final String KEEP_IT = "Keep it";
    private static final Pattern NON_ALPHANUMERIC = Pattern.compile("[^a-z0-9]");
    // What follows `<feed> <group>` in its pipeline's name: nothing, or a version token after a separator.
    private static final Pattern GROUP_PIPELINE_VERSION = Pattern.compile("(?:[ _-][vV]\\d+(?:\\.\\d+)*)?");
    // The kept mapping's rule of the common module, which has none of its own.
    private static final String COMMON_RULE = "common";
    private static final String SYSTEM_NAME = "EventSource/System/Name";
    private static final String ENVIRONMENT = "EventSource/System/Environment";
    private static final String GENERATOR = "EventSource/Generator";
    private static final String DEVICE = "EventSource/Device";
    /// A build changing a group whose pipeline is promoted makes a new version of it (copy_pipeline): the only way a
    /// promoted pipeline changes.
    static final String NEW_VERSION = "new_version";
    // A row's keys: where it is translated, and its group's reference data.
    static final String PIPELINE = "pipeline";
    static final String OUTPUT_FEED = "output_feed";
    static final String REFERENCES = "references";
    private static final String MODULES = "modules";
    private static final String GROUP_XSLT = "group_xslt";
    // A build record's key naming the promoted document a build's document is a new version of.
    private static final String VERSION_OF = "version_of";

    private final WriteGuard guard;
    private final DocumentAccess documentAccess;
    private final SourceTypeRegistries registries;
    private final TranslationDocs translationDocs;
    private final TranslationBuilds builds;
    private final BuildRecords records;

    @Inject
    SourceTypeGroups(final WriteGuard guard,
                     final DocumentAccess documentAccess,
                     final SourceTypeRegistries registries,
                     final TranslationDocs translationDocs,
                     final TranslationBuilds builds,
                     final BuildRecords records) {
        this.guard = guard;
        this.documentAccess = documentAccess;
        this.registries = registries;
        this.translationDocs = translationDocs;
        this.builds = builds;
        this.records = records;
    }

    /// @param feed A feed's name.
    /// @return The name of its common module, `<feed> - Common` ([FeedDocNames]).
    static String commonName(final String feed) {
        return FeedDocNames.name(feed, FeedDocNames.COMMON);
    }

    /// Refuses a source type group named `common` or `helpers` (any case): its pipeline and XSLT, `<feed> <group>
    /// V1.0`, would read as the feed's shared modules'.
    ///
    /// @param group The group's name.
    static void refuseReservedGroup(final String group) {
        if (FeedDocNames.isReservedGroup(group)) {
            throw new ToolRefusal("A source type group can't be called '" + group.strip() + "': the feed's shared "
                                  + "modules are its " + FeedDocNames.COMMON + " and " + FeedDocNames.HELPERS
                                  + ". Ask the user for a name for its source types. Nothing was written.");
        }
    }

    /// @param name An XSLT's name.
    /// @return The feed whose common module it is, by its name (`<feed> - Common`, or a version of it,
    /// `<feed> - Common V1.1`); empty for any other name.
    static Optional<String> feedOfCommon(final String name) {
        if (name == null) {
            return Optional.empty();
        }
        int at = name.lastIndexOf(COMMON_SUFFIX);
        while (at > 0) {
            final String feed = name.substring(0, at);
            if (VersionNames.isModuleName(commonName(feed), name)) {
                return Optional.of(feed);
            }
            at = name.lastIndexOf(COMMON_SUFFIX, at - 1);
        }
        return Optional.empty();
    }

    /// @param uuid A document's UUID.
    /// @param name Its name.
    /// @return The href importing it by UUID, as Stroom resolves `uuid='…', name='…'` (a rename doesn't break it,
    /// and a name two XSLTs share can't be imported by name).
    static String href(final String uuid, final String name) {
        return "uuid='" + uuid + "', name='" + name.replace("'", "") + "'";
    }

    /// @param uuid An XSLT's UUID.
    /// @return The build it is in; empty outside a build.
    Optional<String> buildOf(final String uuid) {
        return guard.buildOf(new DocRef(XsltDoc.TYPE, uuid));
    }

    /// @param build A build.
    /// @param name  A name.
    /// @return The UUID of the build's XSLT of that name, if it has one.
    Optional<String> xsltNamed(final String build, final String name) {
        return Optional.ofNullable(xsltInBuild(build, name)).map(WriteGuard.BuildDoc::uuid);
    }

    /// The source types a whole translation's survey saw (no source type group), for its XSLT to log a value outside
    /// them once a stream: the build's survey confirmed a source type field; the registry's rows where the build has
    /// a registry for the feed, else the values the survey read. None for a feed without a source type field, or a
    /// survey whose values were too many to keep each (some counted together), where a value outside them can't be
    /// told.
    ///
    /// @param build The build, or null.
    /// @return The source types seen, if the build's survey confirmed a source type field.
    Optional<SeenSourceTypes> seenSourceTypes(final String build) {
        if (build == null) {
            return Optional.empty();
        }
        for (final Map<String, Object> state : builds.surveyStatesInBuild(build)) {
            final Map<String, Object> sources = JsonValues.mapOrEmpty(state.get(SourceTypeProfiles.STATE_KEY));
            if (!(sources.get(SourceTypeProfiles.FIELD) instanceof final String field) || field.isBlank()) {
                continue;
            }
            final String feed = JsonValues.text(state.get("feed"));
            final Optional<SourceTypeRegistries.Found> registry = feed.isBlank()
                    ? Optional.empty()
                    : registries.registry(build, feed);
            final List<SourceTypeRows.Row> rows = registry.map(found -> SourceTypeRegistry.rows(found.state()))
                    .orElse(List.of());
            if (!rows.isEmpty()) {
                return Optional.of(SeenSourceTypes.ofRows(field, rows));
            }
            if (SourceTypeProfiles.valuesCapped(sources)) {
                return Optional.empty();
            }
            return Optional.of(new SeenSourceTypes(field, List.copyOf(SourceTypeProfiles.valueCounts(sources)
                    .keySet()), List.of()));
        }
        return Optional.empty();
    }

    /// The fields the feed's common module reads for every event (the event time, the Generator, the Device), for a
    /// build of a source type group: its own mapping's common entries hold only the group's own.
    ///
    /// @param build A build, or null.
    /// @return The fields; empty outside a build of an aggregated feed, or where its common module isn't found.
    Set<String> commonModuleFields(final String build) {
        if (build == null) {
            return Set.of();
        }
        final Optional<Registry> registry = buildRegistry(build);
        if (registry.isEmpty()) {
            return Set.of();
        }
        final Map<String, Object> state = registry.get().found().state();
        final String feed = registry.get().feed();
        try {
            final Module doc = modules(build, state, scopedGroup(build, state).orElse(""), feed).common();
            if (doc == null) {
                return Set.of();
            }
            final Set<String> fields = new LinkedHashSet<>();
            for (final FieldMapping entry : keptCommon(doc).common()) {
                if (NullSafe.isNonBlankString(entry.field())) {
                    fields.add(entry.field());
                }
                fields.addAll(NullSafe.list(entry.anyOf()));
            }
            return fields;
        } catch (final ToolRefusal e) {
            LOGGER.debug(() -> LogUtil.message("No common module of feed {} read for build {}'s catalogue: {}", feed,
                    build, e.getMessage()));
            return Set.of();
        }
    }

    /// What a draft of a build's source type group starts from for the parts the feed's common module already holds
    /// (otherwise a redraft can write 'TODO generator' and no Device, losing the feed's Generator and Device saved with
    /// the first draft as changes): the module's Generator (else the feed's own the registry keeps, where the module's
    /// is the placeholder or it has none) and its Device.
    ///
    /// @param build A build, or null.
    /// @return The seeds; empty outside a build of an aggregated feed, or where neither the module nor the registry
    /// holds either part.
    Optional<CommonSeeds> commonSeeds(final String build) {
        if (build == null) {
            return Optional.empty();
        }
        final Optional<Registry> registry = buildRegistry(build);
        if (registry.isEmpty()) {
            return Optional.empty();
        }
        final Map<String, Object> state = registry.get().found().state();
        final String feed = registry.get().feed();
        TranslationMapping common = null;
        try {
            final Module doc = modules(build, state, scopedGroup(build, state).orElse(""), feed).common();
            if (doc != null) {
                common = keptCommon(doc);
            }
        } catch (final ToolRefusal e) {
            LOGGER.debug(() -> LogUtil.message("No common module of feed {} read for build {}'s draft: {}", feed,
                    build, e.getMessage()));
        }
        final List<Map<String, Object>> generator = new ArrayList<>();
        final List<Map<String, Object>> device = new ArrayList<>();
        if (common != null) {
            for (final FieldMapping entry : common.common()) {
                final String part = SourceTypeModule.partOf(entry.strippedPath());
                if (GENERATOR.equals(part) && !FeedGenerators.isPlaceholder(generatorValue(common))) {
                    generator.add(new LinkedHashMap<>(entry.toJson(DumpMode.COMPACT)));
                } else if (DEVICE.equals(part)) {
                    device.add(new LinkedHashMap<>(entry.toJson(DumpMode.COMPACT)));
                }
            }
        }
        final String kept = FeedGenerators.kept(state);
        if (generator.isEmpty() && kept != null) {
            final Map<String, Object> entry = new LinkedHashMap<>();
            entry.put("path", GENERATOR);
            entry.put("value", kept);
            generator.add(entry);
        }
        return generator.isEmpty() && device.isEmpty()
                ? Optional.empty()
                : Optional.of(new CommonSeeds(feed, generator, device));
    }

    /// The feed's EventSource answers its registry keeps ([EventSourceForm#KEPT_KEY]), from an earlier group's draft
    /// form, the feed's own Generator, and its Environment and System Name: a later group's draft takes them, not asked
    /// again.
    ///
    /// @param build A build, or null.
    /// @return The feed's answers (each element's answer text), Generator, System Name and Environment; empty outside
    /// a build of an aggregated feed.
    Optional<FeedEventSource> feedEventSource(final String build) {
        if (build == null) {
            return Optional.empty();
        }
        return buildRegistry(build).map(registry -> {
            final Map<String, Object> state = registry.found().state();
            return new FeedEventSource(registry.feed(), JsonValues.mapOrEmpty(state.get(EventSourceForm.KEPT_KEY)),
                    FeedGenerators.kept(state), HeldText.clean(JsonValues.text(state.get("system_name"))),
                    JsonValues.text(state.get("environment")).strip());
        });
    }

    /// @return The build records, where a build's EventSource answers are kept.
    BuildRecords records() {
        return records;
    }

    /// @param build A build, or null.
    /// @return The EventSource answers the user gave the build's draft form ([EventSourceForm#KEPT_KEY]): each
    /// element's answer text; none where none were given (or they can't be read).
    Map<String, Object> buildEventSource(final String build) {
        if (NullSafe.isBlankString(build)) {
            return Map.of();
        }
        try {
            return records.draftChoice(build, EventSourceForm.KEPT_KEY).map(JsonValues::mapOrEmpty).orElse(Map.of());
        } catch (final RuntimeException e) {
            LOGGER.debug(() -> LogUtil.message("No EventSource answers read for build {}: {}", build,
                    e.getMessage()));
            return Map.of();
        }
    }

    /// @param build A build, or null.
    /// @return The one System/Name the user gave the build, in its draft's EventSource form or to the draft; "" where
    /// they gave none, a placeholder, or each source type's own.
    String buildSystemName(final String build) {
        final String answered = HeldText.clean(NullSafe.string(EventSourceForm.fixedValue(buildEventSource(build),
                EventSourceForm.SYSTEM_NAME))).strip();
        if (!answered.isEmpty() && !answered.startsWith("{") && !EventSourceForm.isPlaceholder(answered)) {
            return answered;
        }
        return HeldText.clean(singleName(buildSystem(build)));
    }

    /// Seeds a draft's mapping from the feed's common module ([#commonSeeds]): its Generator in place of the
    /// placeholder (a Generator the draft read from the records, or took from the source's name, is the group's
    /// own, kept), and its Device where the draft maps none.
    ///
    /// @param mapping The draft's mapping, its `common` entries replaced where seeded.
    /// @param seeds   The seeds.
    /// @return The parts seeded ([#GENERATOR], `EventSource/Device`), in that order; none for none.
    static List<String> seed(final Map<String, Object> mapping, final CommonSeeds seeds) {
        final List<Map<String, Object>> entries = new ArrayList<>(JsonValues.maps(mapping.get("common")));
        final List<String> seeded = new ArrayList<>();
        final boolean placeholder = entries.stream()
                .filter(entry -> GENERATOR.equals(SourceTypeModule.partOf(JsonValues.text(entry.get("path")))))
                .anyMatch(entry -> entry.get("value") instanceof final String value
                                   && FeedGenerators.isPlaceholder(value));
        final boolean noGenerator = entries.stream()
                .noneMatch(entry -> GENERATOR.equals(SourceTypeModule.partOf(JsonValues.text(entry.get("path")))));
        if (!seeds.generator().isEmpty() && (placeholder || noGenerator)) {
            final int at = placeholder
                    ? indexOfPart(entries, GENERATOR)
                    : entries.size();
            entries.removeIf(entry -> GENERATOR.equals(SourceTypeModule.partOf(JsonValues.text(entry.get("path")))));
            final List<Map<String, Object>> copies = seeds.generator().stream().map(JsonValues::deepCopy).toList();
            entries.addAll(Math.min(at, entries.size()), copies);
            seeded.add(GENERATOR);
        }
        final boolean noDevice = entries.stream()
                .noneMatch(entry -> DEVICE.equals(SourceTypeModule.partOf(JsonValues.text(entry.get("path")))));
        if (!seeds.device().isEmpty() && noDevice) {
            seeds.device().stream().map(JsonValues::deepCopy).forEach(entries::add);
            seeded.add(DEVICE);
        }
        if (!seeded.isEmpty()) {
            mapping.put("common", entries);
        }
        return seeded;
    }

    // The index of the first entry of the part; -1 for none.
    private static int indexOfPart(final List<Map<String, Object>> entries, final String part) {
        for (int i = 0; i < entries.size(); i++) {
            if (part.equals(SourceTypeModule.partOf(JsonValues.text(entries.get(i).get("path"))))) {
                return i;
            }
        }
        return -1;
    }

    /// The registry of the build's aggregated feed.
    ///
    /// @param build The build.
    /// @param feeds The feeds given, or none: then the feed whose registry the build holds.
    /// @return The feed and its registry.
    /// @throws ToolRefusal if no feed of the build has a registry.
    Registry registry(final String build, final List<String> feeds) {
        final List<String> candidates = new ArrayList<>(NullSafe.list(feeds));
        if (candidates.isEmpty()) {
            guard.folderContents(build).stream()
                    .filter(doc -> DocumentationDoc.TYPE.equals(doc.type()))
                    .flatMap(doc -> FeedDocNames.feedOf(doc.name(), FeedDocNames.SOURCE_TYPES).stream())
                    .forEach(candidates::add);
        }
        for (final String feed : candidates) {
            final Optional<SourceTypeRegistries.Found> found = registries.registry(build, feed);
            if (found.isPresent()) {
                if (found.get().promoted()) {
                    // The build starts work on the feed from the registry beside it: one open build per feed.
                    registries.refuseOpenBuild(feed, build, true);
                }
                return new Registry(feed, found.get());
            }
        }
        throw new ToolRefusal("group= translates some of an aggregated feed's source types, and build '" + build
                              + "' has no source type registry" + (candidates.isEmpty()
                ? ""
                : " for " + ToolText.list(candidates)) + ": record_source_types writes it (give feeds= when the "
                              + "build has several feeds)");
    }

    /// The source type group a build's scope names: a build makes one group ([RecordSourceTypesTool] records its
    /// name with the scope, in the build's registry).
    ///
    /// @param build A build.
    /// @param feeds The feeds given, or none: then the feed whose registry the build holds.
    /// @return The group's name; empty for a build without a registry of its own, or whose scope names none (a
    /// scope recorded before scopes named their group).
    Optional<String> scopedGroup(final String build, final List<String> feeds) {
        final List<String> candidates = new ArrayList<>(NullSafe.list(feeds));
        if (candidates.isEmpty()) {
            guard.folderContents(build).stream()
                    .filter(doc -> DocumentationDoc.TYPE.equals(doc.type()))
                    .flatMap(doc -> FeedDocNames.feedOf(doc.name(), FeedDocNames.SOURCE_TYPES).stream())
                    .forEach(candidates::add);
        }
        for (final String feed : candidates) {
            final Optional<String> group = registries.registry(build, feed)
                    .filter(found -> !found.promoted())
                    .flatMap(found -> scopedGroup(build, found.state()));
            if (group.isPresent()) {
                return group;
            }
        }
        return Optional.empty();
    }

    // The group the registry's scope names, where the scope is the build's.
    private static Optional<String> scopedGroup(final String build, final Map<String, Object> state) {
        final Map<String, Object> scope = JsonValues.mapOrEmpty(state.get("scope"));
        if (!build.equals(JsonValues.text(scope.get(SourceTypeScope.BUILD)))) {
            return Optional.empty();
        }
        final String group = JsonValues.text(scope.get(RecordSourceTypesTool.SCOPE_GROUP)).strip();
        return group.isEmpty()
                ? Optional.empty()
                : Optional.of(group);
    }

    // The source types the registry's scope names, where the scope is the build's.
    private static Optional<Set<String>> scopedSourceTypes(final String build, final Map<String, Object> state) {
        final Map<String, Object> scope = JsonValues.mapOrEmpty(state.get("scope"));
        if (!build.equals(JsonValues.text(scope.get(SourceTypeScope.BUILD)))) {
            return Optional.empty();
        }
        final List<String> types = JsonValues.strings(scope.get(SourceTypeScope.SOURCE_TYPES));
        return types.isEmpty()
                ? Optional.empty()
                : Optional.of(new LinkedHashSet<>(types));
    }

    /// Splits a mapping into a source type group's and the feed's common module's.
    ///
    /// The common module, where the feed has one (the build's, or promoted beside the feed), is kept: a group's
    /// entries for one of its parts that are the same as the module's (the System Name and Environment aside) are
    /// left to it; different ones are the group's own, overriding the part for the group. A shared call of the
    /// group's that the module lacks is added to the module (a group imports only the common module, so a site
    /// library is never imported twice in its stylesheet), and the module is saved again with it. Where the feed
    /// has none, it is made from the mapping's common entries for its parts (EventTime, System, Generator, Device)
    /// that read only the record's own fields or constants (never a field held in a message, an extraction, an
    /// xpath), and the mapping's shared calls; the registry's Environment and default System Name replacing the
    /// mapping's.
    ///
    /// @param build       The build.
    /// @param registry    The feed's registry.
    /// @param group       The group's name.
    /// @param sourceTypes The source types it translates; none for the build's scope's.
    /// @param keptTypes   The source types the group's saved mapping names (a saved group regenerated or changed),
    ///                    or none: where the build's scope names the group, the scope's join them.
    /// @param given       The mapping given for the group.
    /// @param schema      The event-logging schema the Events are written in.
    /// @param version     Its version.
    /// @param generator   The feed's own Generator the user gave now (in its form, or as `feed_generator`), else
    ///                    null: then the registry's ([FeedGenerators#kept]).
    /// @return The plan.
    /// @throws ToolRefusal if a source type isn't the registry's, the group is a second one in the build (a build makes
    /// one source type group), the source types given leave out one the build's scope puts in the group, or the feed's
    /// other groups are translated already and its common module can't be found (a group never makes the feed's shared
    /// module from its own mapping).
    Plan plan(final String build,
              final Registry registry,
              final String group,
              final List<String> sourceTypes,
              final List<String> keptTypes,
              final TranslationMapping given,
              final EventSchema schema,
              final String version,
              final String generator) {
        return plan(build, registry, group, sourceTypes, keptTypes, given, schema, version, generator,
                ModuleAnswers.NONE, Map.of());
    }

    /// Splits a mapping into a source type group's and the feed's common module's, as [#plan(String, Registry, String,
    /// List, List, TranslationMapping, EventSchema, String, String)] does, with the user's answers about the feed's
    /// modules edited by hand in Stroom since the tools saved them ([ModuleEdits]). A common module's edit whose values
    /// read back from its code is what the module runs, so the group is split and documented from those values (a
    /// hand-replaced Generator placeholder is no placeholder), unless the user discarded it; an edit of a module the
    /// save would write that the user hasn't answered about is in the plan's `moduleEdits().asked()`, to be asked
    /// before anything is written.
    ///
    /// @param build       The build.
    /// @param registry    The feed's registry.
    /// @param group       The group's name.
    /// @param sourceTypes The source types it translates; none for the build's scope's.
    /// @param keptTypes   The source types the group's saved mapping names, or none.
    /// @param given       The mapping given for the group.
    /// @param schema      The event-logging schema the Events are written in.
    /// @param version     Its version.
    /// @param generator   The feed's own Generator the user gave now, else null.
    /// @param answers     The user's EventSource values kept with the build that a later group's save writes into
    ///                    the feed's common module ([ModuleAnswers]).
    /// @param decided     The user's answers about the modules edited by hand, by the module's UUID:
    ///                    [ModuleEdits#KEEP_CHOICE] or [ModuleEdits#DISCARD_CHOICE].
    /// @return The plan.
    /// @throws ToolRefusal as the plan without answers is.
    Plan plan(final String build,
              final Registry registry,
              final String group,
              final List<String> sourceTypes,
              final List<String> keptTypes,
              final TranslationMapping given,
              final EventSchema schema,
              final String version,
              final String generator,
              final ModuleAnswers answers,
              final Map<String, String> decided) {
        final Map<String, Object> state = registry.found().state();
        final String feed = registry.feed();
        final String field = JsonValues.text(state.get("field"));
        refuseReservedGroup(group);
        refuseSecondGroup(build, state, group);
        final List<String> types = sourceTypes(build, state, group, sourceTypes, keptTypes);
        final String naming = given.style().naming();
        final String mode = XsltNames.styleName(group, naming);
        if (mode.equals(XsltNames.styleName(feed + "-common", naming))) {
            throw new ToolRefusal("The group's name '" + group + "' makes the mode of the feed's common module: name "
                                  + "it for its source types");
        }
        // The versions the group imports (a new group: the feed's newest), not "the" feed's: its groups may import
        // different ones.
        final Modules modules = modules(build, state, group, feed);
        final Module helpersDoc = modules.helpers();
        final Module commonDoc = modules.common();
        final String helpersHref = helpersDoc == null
                ? HelpersXslt.docName(feed)
                : href(helpersDoc.uuid(), helpersDoc.name());
        final String commonHref = commonDoc == null
                ? commonName(feed)
                : href(commonDoc.uuid(), commonDoc.name());
        final List<String> notes = new ArrayList<>();
        final Map<String, Object> answered = buildEventSource(build);
        final Map<String, Object> buildSystem = buildSystem(build);
        final String systemName = systemName(state, types, given, answered.containsKey(EventSourceForm.SYSTEM_NAME)
                                                                  || !singleName(buildSystem).isEmpty());
        if (commonDoc == null) {
            refuseCommonAnew(state, group, feed);
        }
        final String feedGenerator = NullSafe.isNonBlankString(generator)
                ? generator
                : FeedGenerators.kept(state);
        final Function<TranslationMapping, String> generate = mapping -> XsltGenerator.generate(mapping, schema,
                version).xslt();
        final TranslationMapping keptCommon = commonDoc == null
                ? null
                : keptCommon(commonDoc);
        final Optional<ModuleEdits.Edit> commonEdit = commonDoc == null
                ? Optional.empty()
                : moduleDoc(commonDoc).flatMap(doc -> ModuleEdits.common(commonDoc.uuid(), doc, keptCommon,
                        generate));
        final Optional<ModuleEdits.Edit> helpersEdit = helpersDoc == null
                ? Optional.empty()
                : moduleDoc(helpersDoc).flatMap(doc -> ModuleEdits.helpers(helpersDoc.uuid(), doc));
        // The common module as it runs: an edit's values read back from its code, unless the user discarded it.
        final boolean commonDiscarded = commonEdit.isPresent()
                                        && ModuleEdits.DISCARD_CHOICE.equals(decided.get(commonDoc.uuid()));
        final TranslationMapping moduleMapping = commonEdit.map(ModuleEdits.Edit::read)
                .filter(read -> !commonDiscarded)
                .orElse(keptCommon);
        final Split split = commonDoc == null
                ? firstSplit(given, state, feed, naming, helpersHref, feedGenerator, feedSystem(state, answered,
                buildSystem))
                : leftToCommon(given, moduleMapping, helpersHref, commonSaid(commonDoc), state, feed,
                        feedGenerator, commonEdit.isPresent() && !commonDiscarded
                                       && !Objects.equals(generatorValue(moduleMapping), generatorValue(keptCommon)),
                        answers, EventSourceForm.required(schema));
        final TranslationMapping common = split.common();
        final TranslationMapping groupMapping = split.group();
        notes.addAll(split.notes());
        final boolean commonChanged = commonDoc != null && split.commonChanged();
        final ModuleEdits.Edits moduleEdits = moduleEdits(helpersDoc, helpersEdit, commonDoc, commonEdit,
                moduleMapping, split, group, decided, notes);
        final SourceTypeModule module = new SourceTypeModule(SourceTypeModule.GROUP, group, mode, types, commonHref,
                null, SourceTypeModule.commonParts(common), systemName, field, rows(state));
        final Map<String, String> unsaved = new LinkedHashMap<>();
        final List<String> problems = new ArrayList<>();
        if (helpersDoc == null) {
            unsaved.put(helpersHref, HelpersXslt.generate());
        }
        if (commonDoc == null || commonChanged) {
            final XsltGenerator.Generated generated = XsltGenerator.generate(common, schema, version);
            generated.problems().forEach(problem -> problems.add("the feed's common module: " + problem));
            if (generated.ok()) {
                unsaved.put(commonHref, generated.xslt());
            }
        }
        return new Plan(feed, group, mode, types, field, systemName, registry, helpersDoc, commonDoc, common,
                commonChanged, groupMapping.withModule(module), effective(groupMapping, common, systemName, field),
                notes, unsaved, problems, new FeedGenerator(split.generatorAsk(), generator), moduleEdits,
                split.moduleWrites());
    }

    // The feed's modules' edits made by hand, and those of modules the save writes still to be asked about (what the
    // save writes predicted as saveImports writes it: the helpers when not what the generator writes now, unless
    // kept; the common module when changed, or importing the helpers' new version). What was decided, or read, said
    // in the notes.
    private ModuleEdits.Edits moduleEdits(final Module helpersDoc,
                                          final Optional<ModuleEdits.Edit> helpersEdit,
                                          final Module commonDoc,
                                          final Optional<ModuleEdits.Edit> commonEdit,
                                          final TranslationMapping moduleMapping,
                                          final Split split,
                                          final String group,
                                          final Map<String, String> decided,
                                          final List<String> notes) {
        if (helpersEdit.isEmpty() && commonEdit.isEmpty()) {
            return ModuleEdits.Edits.NONE;
        }
        final Map<String, ModuleEdits.Edit> found = new LinkedHashMap<>();
        final List<ModuleEdits.Ask> asked = new ArrayList<>();
        helpersEdit.ifPresent(edit -> found.put(edit.uuid(), edit));
        commonEdit.ifPresent(edit -> found.put(edit.uuid(), edit));
        final boolean helpersKept = helpersEdit.isPresent()
                                    && ModuleEdits.KEEP_CHOICE.equals(decided.get(helpersDoc.uuid()));
        // An edit is written over only where the helpers aren't the generator's now, which an edit makes them.
        final boolean helpersVersioned = helpersDoc != null && !helpersDoc.inBuild() && !helpersKept
                                         && (helpersEdit.isPresent() || !helpersCurrent(helpersDoc));
        if (helpersEdit.isPresent() && !decided.containsKey(helpersDoc.uuid())) {
            asked.add(new ModuleEdits.Ask(helpersEdit.get(), "write the generator's helpers (version "
                                                             + HelpersXslt.VERSION + ") " + (helpersDoc.inBuild()
                    ? "over them"
                    : "as their new version")));
        }
        if (commonEdit.isPresent()) {
            final List<String> needs = new ArrayList<>();
            if (split.commonChanged() && generatorValue(split.common()) != null
                && !Objects.equals(generatorValue(split.common()), generatorValue(moduleMapping))) {
                needs.add("write the feed's own Generator in place of its placeholder");
            }
            if (!split.moduleWrites().isEmpty()) {
                needs.add("write the user's " + String.join(", ", split.moduleWrites()) + " into it");
            }
            if (split.commonChanged() && split.common().shared().size() > moduleMapping.shared().size()) {
                needs.add("add group '" + group + "''s shared call(s) to it");
            }
            if (helpersVersioned) {
                needs.add("import the helpers' new version");
            }
            if ((split.commonChanged() || helpersVersioned) && !decided.containsKey(commonDoc.uuid())) {
                asked.add(new ModuleEdits.Ask(commonEdit.get(), needs.isEmpty()
                        ? "add to the module"
                        : String.join(", and ", needs)));
            }
        }
        found.values().forEach(edit -> notes.add(moduleEditNote(edit, decided.get(edit.uuid()))));
        return new ModuleEdits.Edits(found, asked, Map.copyOf(decided));
    }

    // What the group's notes say of a module's edit: as decided, else as read.
    private static String moduleEditNote(final ModuleEdits.Edit edit, final String decided) {
        final String said = "'" + edit.name() + "' was edited by hand in Stroom" + edit.by() + ": " + edit.changed();
        if (ModuleEdits.KEEP_CHOICE.equals(decided)) {
            return said + ". The user kept the edit: " + (edit.read() != null
                    ? "it is read into the module's mapping, and what this build adds is written beside it"
                    : "the module is left as edited, nothing written to it");
        }
        if (ModuleEdits.DISCARD_CHOICE.equals(decided)) {
            return said + ". The user discarded the edit: the module goes back to the generated code";
        }
        return said + (edit.read() != null
                ? ". The group is split and documented from its values as edited (" + edit.readSaid() + ")"
                : ". Its mapping can't hold the edit, so the group is split and documented from the mapping kept "
                  + "with it");
    }

    // The helpers as the generator writes them now: a promoted one exactly, as saveImports keeps it.
    private boolean helpersCurrent(final Module helpers) {
        return HelpersXslt.isCurrent(readXsltData(helpers.uuid()));
    }

    // A module's document, as the user reads it.
    private Optional<XsltDoc> moduleDoc(final Module module) {
        return documentAccess.read(new DocRef(XsltDoc.TYPE, module.uuid(), module.name()), XsltDoc.class);
    }

    // A later group's build whose feed's common module isn't found (other groups translated already): refused, never a
    // common module made anew from this group's mapping, which would hold its own parts (a group build never changes
    // the shared module).
    private static void refuseCommonAnew(final Map<String, Object> state, final String group, final String feed) {
        final List<String> others = JsonValues.maps(state.get("rows")).stream()
                .filter(row -> SourceTypeRegistry.TRANSLATED.equals(row.get("status")))
                .map(row -> JsonValues.text(row.get("group")))
                .filter(other -> !other.isEmpty() && !other.equals(group))
                .distinct()
                .toList();
        if (!others.isEmpty()) {
            throw new ToolRefusal("Feed " + feed + "'s common module ('" + commonName(feed) + "') can't be found, "
                                  + "though group(s) " + ToolText.list(others) + " translate its records: a group "
                                  + "never makes the feed's shared module anew from its own mapping. The registry "
                                  + "beside the feed names it (its modules); check the build works from that "
                                  + "registry (record_source_types copies it). Nothing was saved.");
        }
    }

    // The common module as a note names it: a promoted one's change goes to a new version of it.
    private static String commonSaid(final Module common) {
        return "'" + common.name() + "'" + (common.inBuild()
                ? ""
                : " (as a new version of it in this build: a promoted module changes only by a new version, and "
                  + "only this group imports it)");
    }

    // The registry's rows, in the order they are tried, as a group tells its records by them.
    private static List<SourceTypeModule.Row> rows(final Map<String, Object> state) {
        return JsonValues.maps(state.get("rows")).stream()
                .map(row -> SourceTypeModule.Row.of(SourceTypeRows.Row.of(row)))
                .toList();
    }

    /// Saves what the group's XSLT imports before it: the feed's helpers (made, or written again when the generator
    /// writes them otherwise now: a promoted one as a new version) and its common module (made, where the feed has
    /// none; written again with a shared call the group added to it, or importing the helpers' new version: a promoted
    /// one as a new version). A promoted module is never changed in place, and only the build's group imports its new
    /// version: the feed's other groups import what they import now.
    ///
    /// @param context The call's context.
    /// @param build   The build.
    /// @param plan    The plan.
    /// @param schema  The event-logging schema the Events are written in.
    /// @param version Its version.
    /// @return The group's mapping importing them by their UUIDs, and what was saved.
    Imports saveImports(final ToolCallContext context,
                        final String build,
                        final Plan plan,
                        final EventSchema schema,
                        final String version) {
        final Map<String, Object> saved = new LinkedHashMap<>();
        final Map<String, Object> state = plan.registry().found().state();
        final Module helpersDoc = plan.helpersDoc();
        final ModuleEdits.Edits edits = plan.moduleEdits();
        final Map<String, Object> helpers;
        // As the generator writes them now, or kept as edited by hand (the user's choice).
        final boolean asTheyAre = helpersDoc != null
                                  && (edits.kept(helpersDoc.uuid()) || (!helpersDoc.inBuild()
                                                                         && helpersCurrent(helpersDoc)));
        if (asTheyAre) {
            helpers = moduleSaid(helpersDoc, false);
        } else {
            if (helpersDoc != null) {
                refuseUndecided(edits, helpersDoc);
            }
            final String into = helpersDoc == null
                    ? null
                    : helpersDoc.inBuild()
                            ? helpersDoc.uuid()
                            : newModuleVersion(context, build, state, HELPERS_KEY, helpersDoc,
                                    HelpersXslt.docName(plan.feed()));
            helpers = translationDocs.saveModule(context, build, HelpersXslt.docName(plan.feed()), into,
                    HelpersXslt.generate(), TranslationDocs.Source.NONE, discarded(edits, helpersDoc)
                                                                         + "The generator's helpers, version "
                                                                         + HelpersXslt.VERSION);
        }
        saved.put(HELPERS_KEY, helpers);
        final String helpersUuid = String.valueOf(helpers.get("uuid"));
        final String helpersHref = href(helpersUuid, String.valueOf(helpers.get("name")));
        final Module commonDoc = plan.commonDoc();
        final Map<String, Object> made;
        final Optional<String> imported = commonDoc == null
                ? Optional.empty()
                : importedHref(commonDoc.uuid(), ModuleChecks.HELPERS);
        final boolean helpersMoved = imported.isPresent() && !imported.get().contains("uuid='" + helpersUuid + "'");
        // A module edited by hand is generated from the mapping read from it (kept), or kept with it (discarded),
        // never its import changed by text alone: its kept mapping then says what it holds.
        final boolean edited = commonDoc != null && edits.found().containsKey(commonDoc.uuid());
        if (commonDoc == null || plan.commonChanged() || (edited && helpersMoved)) {
            if (commonDoc != null) {
                refuseUndecided(edits, commonDoc);
            }
            final TranslationMapping common = plan.common().withModule(plan.common().module().withImports(null,
                    helpersHref));
            final XsltGenerator.Generated generated = XsltGenerator.generate(common, schema, version);
            if (!generated.ok()) {
                throw new ToolRefusal("The feed's common module doesn't generate: " + String.join("; ",
                        generated.problems()));
            }
            // The build's own where it has one (made in it, or a new version of the promoted one), else a new
            // version of the promoted one; a new one for a feed with none.
            final String into = commonDoc == null
                    ? null
                    : commonDoc.inBuild()
                            ? commonDoc.uuid()
                            : newModuleVersion(context, build, state, COMMON_KEY, commonDoc, commonName(plan.feed()));
            made = translationDocs.saveModule(context, build, commonName(plan.feed()), into, generated.xslt(),
                    TranslationDocs.Source.of(common), commonDoc == null
                            ? "The parts every source type group of " + plan.feed() + " writes one way"
                            : discarded(edits, commonDoc) + (edits.kept(commonDoc.uuid())
                                    ? "Its hand edit read into its mapping; "
                                    : "") + (!plan.commonChanged()
                                    ? "Imports the helpers' new version"
                                    : plan.generator().given() != null
                                            ? "The feed's own Generator, given in group '" + plan.group()
                                              + "''s build"
                                            : !plan.moduleWrites().isEmpty()
                                                    ? "The user's " + String.join(", ", plan.moduleWrites())
                                                      + ", given in group '" + plan.group() + "''s build"
                                                    : "The shared calls of group '" + plan.group() + "' added"));
        } else if (helpersMoved) {
            // The helpers' new version, imported by UUID: the common module importing it is a new version too (the
            // chain is by UUID, so a regenerated helpers module changes it).
            final String into = commonDoc.inBuild()
                    ? commonDoc.uuid()
                    : newModuleVersion(context, build, state, COMMON_KEY, commonDoc, commonName(plan.feed()));
            translationDocs.rewriteModule(context, into, readXsltData(into).replace(imported.get(), helpersHref),
                    description -> NullSafe.string(description).replace(imported.get(), helpersHref),
                    "Imports the helpers' new version");
            made = moduleSaid(new Module(into, nameOf(into), true), true);
        } else {
            made = moduleSaid(commonDoc, false);
        }
        saved.put(COMMON_KEY, made);
        final String commonHref = href(String.valueOf(made.get("uuid")), String.valueOf(made.get("name")));
        // The group imports the common module alone, which imports the helpers: a chain.
        final TranslationMapping group = plan.groupMapping().withModule(plan.groupMapping().module()
                .withImports(commonHref, null));
        return new Imports(group, helpersHref, saved);
    }

    // A module edited by hand is written only once the user said whether to keep the edit: asked before anything is
    // written (build_translation_xslt), so this is a safeguard.
    private static void refuseUndecided(final ModuleEdits.Edits edits, final Module module) {
        if (edits.undecided(module.uuid())) {
            throw new ToolRefusal("Not saved: '" + module.name() + "' was edited by hand since the tools saved it, "
                                  + "and the user hasn't said whether to keep the edit. Nothing was written.");
        }
    }

    // How a module's version history says its edit was discarded, before what else was written: "" otherwise.
    private static String discarded(final ModuleEdits.Edits edits, final Module module) {
        return module != null && edits.found().containsKey(module.uuid())
               && ModuleEdits.DISCARD_CHOICE.equals(edits.decided().get(module.uuid()))
                ? "Its hand edit discarded (the user's choice); "
                : "";
    }

    // A new version of a promoted module of the feed, in the build: its content as the original's, named for the
    // next version after the highest the feed has (the module's own, the registry's newest), promoted beside its
    // predecessor. Only the build's group imports it.
    private String newModuleVersion(final ToolCallContext context,
                                    final String build,
                                    final Map<String, Object> state,
                                    final String key,
                                    final Module original,
                                    final String base) {
        final List<String> names = new ArrayList<>(List.of(original.name()));
        names.add(JsonValues.text(JsonValues.mapOrEmpty(JsonValues.mapOrEmpty(state.get(MODULES)).get(key))
                .get("name")));
        return versionOf(original.uuid(), VersionNames.nextModule(base, names), build);
    }

    /// The XSLT a group is saved in: the build's own (the one the registry names, or of the name given), else a new
    /// version of the group's promoted XSLT made now, promoted beside its predecessor (a promoted group's code is never
    /// changed in place). It imports the build's copies of the feed's modules, so the chain stays the build's. A copy
    /// made before (an older build's working copy) is used as it is.
    ///
    /// @param context The call's context.
    /// @param build   The build.
    /// @param plan    The plan.
    /// @param name    The name the group's XSLT is saved with.
    /// @return The XSLT's UUID; empty when a new one is made.
    Optional<String> groupTarget(final ToolCallContext context,
                                 final String build,
                                 final Plan plan,
                                 final String name) {
        final Map<String, Object> state = plan.registry().found().state();
        final String uuid = groupXslt(state, plan.group());
        if (uuid.isEmpty() || !readable(uuid)) {
            return xsltNamed(build, name);
        }
        if (inBuild(build, uuid)) {
            return Optional.of(uuid);
        }
        final Optional<String> have = copyInBuild(build, uuid).or(() -> versionInBuild(build, uuid));
        if (have.isPresent()) {
            return have;
        }
        return Optional.of(versionCopy(context, build, uuid, plan));
    }

    /// The XSLT whose hand edits a group's save is checked for before anything is written ([#groupTarget] writes a
    /// new version): the one the save goes to where it exists already, else the promoted one its new version is
    /// copied from (code and version history alike, so the check is the same).
    ///
    /// @param build The build.
    /// @param plan  The plan.
    /// @param name  The name the group's XSLT is saved with.
    /// @return The XSLT's UUID; empty for a new group.
    Optional<String> groupTargetNow(final String build, final Plan plan, final String name) {
        final String uuid = groupXslt(plan.registry().found().state(), plan.group());
        if (uuid.isEmpty() || !readable(uuid)) {
            return xsltNamed(build, name);
        }
        if (inBuild(build, uuid)) {
            return Optional.of(uuid);
        }
        return copyInBuild(build, uuid).or(() -> versionInBuild(build, uuid)).or(() -> Optional.of(uuid));
    }

    // The UUID of the XSLT the registry names for a group, or "".
    private static String groupXslt(final Map<String, Object> state, final String group) {
        return groupRows(state, group).stream()
                .map(row -> JsonValues.text(JsonValues.mapOrEmpty(row.get(GROUP_XSLT)).get("uuid")))
                .filter(uuid -> !uuid.isEmpty())
                .findFirst()
                .orElse("");
    }

    // The registry's rows of a group, in order.
    private static List<Map<String, Object>> groupRows(final Map<String, Object> state, final String group) {
        return JsonValues.maps(state.get("rows")).stream()
                .filter(row -> group.equals(JsonValues.text(row.get("group"))))
                .toList();
    }

    /// Whether the user chooses where a group's Events go ([Placement]): for a new group, none of whose rows is
    /// placed. A source type added to a group placed already joins the group's pipeline and output feed.
    ///
    /// @param plan A group's plan.
    /// @return True if the user is asked where the group's Events go.
    static boolean needsPlacement(final Plan plan) {
        return groupPlacement(plan.registry().found().state(), plan.group()).isEmpty();
    }

    // Where a group's rows already run: the first of its rows placed (its pipeline and output feed); empty for a
    // group none of whose rows is placed.
    private static Optional<Map<String, Object>> groupPlacement(final Map<String, Object> state, final String group) {
        return groupRows(state, group).stream()
                .filter(row -> !JsonValues.mapOrEmpty(row.get(PIPELINE)).isEmpty())
                .findFirst();
    }

    /// The constant values a group's translation writes (its common parts and its rules': a Device or System Name, a
    /// Generator) that name one of the feed's source types outside the group, compared without case, spaces or
    /// punctuation ('Azure Active Directory' names `AzureActiveDirectory`). A group's events come only from its own
    /// source types (e.g. a parked source type's name must not be offered as the Messaging group's Device/Name).
    ///
    /// @param mapping What the group writes, as one translation's mapping.
    /// @param plan    The group's plan: its source types and the feed's registry.
    /// @return Each such value, once per path and value.
    static List<OtherSourceType> namingOtherSourceTypes(final TranslationMapping mapping, final Plan plan) {
        final Map<String, String> others = new LinkedHashMap<>();
        JsonValues.maps(plan.registry().found().state().get("rows")).stream()
                .map(row -> JsonValues.text(row.get("name")))
                .filter(name -> !name.isBlank() && !plan.sourceTypes().contains(name))
                .forEach(name -> others.putIfAbsent(comparable(name), name));
        final Set<OtherSourceType> out = new LinkedHashSet<>();
        for (final FieldMapping entry : mapping.allEntries()) {
            if (entry.value() == null || entry.field() != null) {
                continue;
            }
            final String named = others.get(comparable(entry.value()));
            if (named != null) {
                out.add(new OtherSourceType(entry.strippedPath(), entry.value(), named));
            }
        }
        return List.copyOf(out);
    }

    // A name as it is compared with a source type's: lower case, letters and digits only.
    private static String comparable(final String name) {
        return NON_ALPHANUMERIC.matcher(NullSafe.string(name).toLowerCase(Locale.ROOT)).replaceAll("");
    }

    /// @param registry A feed's registry.
    /// @param group    A source type group.
    /// @return True if the registry says where the group runs: one of its rows names its pipeline.
    static boolean placed(final Registry registry, final String group) {
        return groupPlacement(registry.found().state(), group).isPresent();
    }

    /// @param plan A group's plan.
    /// @return The pipeline the registry's rows of the group name (`name`, and `uuid` once made); empty for a group
    /// none of whose rows is placed.
    static Map<String, Object> placedPipeline(final Plan plan) {
        return groupPlacement(plan.registry().found().state(), plan.group())
                .map(row -> JsonValues.mapOrEmpty(row.get(PIPELINE)))
                .orElse(Map.of());
    }

    /// @param pipelineUuid A pipeline's UUID.
    /// @return True if it is outside every build: promoted, or made outside the tools.
    boolean isPromoted(final String pipelineUuid) {
        return guard.buildOf(new DocRef(PipelineDoc.TYPE, pipelineUuid)).isEmpty();
    }

    /// Whether a pipeline's name is a source type group's ([#pipelineName]): `<feed> <group>`, alone or followed by a
    /// version token (any case, after a space, `-` or `_`).
    ///
    /// @param name  A pipeline's name.
    /// @param feed  The aggregated feed's name.
    /// @param group The group's name.
    /// @return True if it names the group's pipeline, of any version.
    static boolean isGroupPipelineName(final String name, final String feed, final String group) {
        if (name == null || NullSafe.isBlankString(feed) || NullSafe.isBlankString(group)) {
            return false;
        }
        final String base = feed + " " + group;
        if (name.length() < base.length() || !name.substring(0, base.length()).equalsIgnoreCase(base)) {
            return false;
        }
        return GROUP_PIPELINE_VERSION.matcher(name.substring(base.length())).matches();
    }

    /// The registry with a promoted group's placement recovered from its pipeline, where the registry has none for it
    /// (e.g. where the folder holding the feed's registry was deleted, so the build's new registry has no row placed
    /// for 'Messaging', the user would otherwise be asked where the Events of a "new" group go, though its promoted
    /// pipeline translates the feed). The group's rows (the source types given, else the scope's) name the pipeline,
    /// its XSLT and its output feed, as a promoted group's do: the change goes to a new version of it. Only in memory:
    /// the save writes it to the registry.
    ///
    /// @param build       The build.
    /// @param registry    The feed's registry.
    /// @param group       The group.
    /// @param sourceTypes The source types given, or none for the scope's.
    /// @param found       The group's pipeline translating the feed now.
    /// @return The registry recovered, and what to say of it; empty where the registry places the group already,
    /// or no row of the registry is the group's.
    Optional<Recovered> recoveredPlacement(final String build,
                                           final Registry registry,
                                           final String group,
                                           final List<String> sourceTypes,
                                           final CurrentTranslations.GroupPipeline found) {
        final Map<String, Object> state = JsonValues.deepCopy(registry.found().state());
        if (groupPlacement(state, group).isPresent()) {
            return Optional.empty();
        }
        final Set<String> types = NullSafe.isEmptyCollection(sourceTypes)
                ? scopedGroup(build, state).filter(group::equals).isPresent()
                        ? scopedSourceTypes(build, state).orElse(Set.of())
                        : Set.of()
                : new LinkedHashSet<>(sourceTypes);
        final List<Map<String, Object>> rows = new ArrayList<>();
        final List<String> placedNow = new ArrayList<>();
        for (final Map<String, Object> given : JsonValues.maps(state.get("rows"))) {
            final Map<String, Object> row = new LinkedHashMap<>(given);
            final String other = JsonValues.text(row.get("group"));
            if (types.contains(JsonValues.text(row.get("name"))) && (other.isEmpty() || other.equals(group))) {
                row.put("group", group);
                final Map<String, Object> pipeline = new LinkedHashMap<>();
                pipeline.put("name", found.name());
                pipeline.put("uuid", found.uuid());
                row.put(PIPELINE, pipeline);
                row.put(GROUP_XSLT, Map.of("uuid", found.xsltUuid(), "name", NullSafe.string(found.xsltName())));
                if (found.outputFeed() == null) {
                    row.remove(OUTPUT_FEED);
                } else {
                    row.put(OUTPUT_FEED, found.outputFeed());
                }
                placedNow.add(JsonValues.text(row.get("name")));
            }
            rows.add(row);
        }
        if (placedNow.isEmpty()) {
            return Optional.empty();
        }
        state.put("rows", rows);
        final Registry recovered = new Registry(registry.feed(), new SourceTypeRegistries.Found(
                registry.found().doc(), registry.found().promoted(), state));
        return Optional.of(new Recovered(recovered, "The registry placed no row of group '" + group + "', but its "
                                                    + "promoted pipeline '" + found.name() + "' (" + found.uuid()
                                                    + ") translates the feed: its placement is taken from it, not "
                                                    + "asked as for a new group, and recorded in the registry for "
                                                    + ToolText.list(placedNow) + " with this save. Its Events go "
                                                    + (found.outputFeed() == null
                ? "into the feed's Events"
                : "to its output feed '" + found.outputFeed() + "'") + "; its XSLT '" + found.xsltName() + "'. A "
                                                    + "change to it goes to a new version of it."));
    }

    /// The group's pipeline, when it is promoted and the build changes the group for the first time: the change then
    /// goes to a new version of it, nothing asked. Empty once the build has a copy of the group's XSLT (a new
    /// version's, made by a change or by copy_pipeline).
    ///
    /// @param build A build.
    /// @param plan  A group's plan.
    /// @return The pipeline (`name`, `uuid`), as the registry names it; empty for a group whose pipeline is still to
    /// be made or is the build's, or whose change is decided already.
    Optional<Map<String, Object>> promotedPipeline(final String build, final Plan plan) {
        final Map<String, Object> state = plan.registry().found().state();
        final Optional<Map<String, Object>> placed = groupPlacement(state, plan.group())
                .map(row -> JsonValues.mapOrEmpty(row.get(PIPELINE)));
        final String pipeline = placed.map(map -> JsonValues.text(map.get("uuid"))).orElse("");
        if (pipeline.isEmpty() || guard.buildOf(new DocRef(PipelineDoc.TYPE, pipeline)).isPresent()
            || !documentAccess.read(new DocRef(PipelineDoc.TYPE, pipeline), PipelineDoc.class).isPresent()) {
            return Optional.empty();
        }
        final String xslt = groupXslt(state, plan.group());
        if (!xslt.isEmpty() && (inBuild(build, xslt) || copyInBuild(build, xslt).isPresent()
                                || versionInBuild(build, xslt).isPresent())) {
            return Optional.empty();
        }
        return placed;
    }

    // The registry of the build's aggregated feed: the one the build holds, else the one beside a feed the build
    // works from; empty when there is none (or another build is open on it).
    private Optional<Registry> buildRegistry(final String build) {
        try {
            return Optional.of(registry(build, List.of()));
        } catch (final ToolRefusal e) {
            LOGGER.debug(() -> LogUtil.message("No registry in build {}: {}", build, e.getMessage()));
        }
        try {
            final List<String> feeds = JsonValues.strings(records.load(build).get(BuildRecords.SOURCE_FEEDS));
            return feeds.isEmpty()
                    ? Optional.empty()
                    : Optional.of(registry(build, feeds));
        } catch (final ToolRefusal e) {
            LOGGER.debug(() -> LogUtil.message("No registry for build {}'s feeds: {}", build, e.getMessage()));
            return Optional.empty();
        }
    }

    /// @param feed  An aggregated feed's name.
    /// @param group One of its source type groups.
    /// @return The name its pipeline is given by default: `<feed> <group>`, with ` V1.0` after it where it holds no
    /// version of its own (promotion files a pipeline by the version in its name, and a later version's name is
    /// proposed from it). A version token of the feed's or the group's own name is theirs, not the pipeline's.
    static String pipelineName(final String feed, final String group) {
        final String name = feed + " " + group;
        return VersionNames.token(name, List.of(feed, group)).isPresent()
                ? name
                : name + " " + PromotionLayout.FIRST_VERSION;
    }

    /// @param feed  An aggregated feed's name.
    /// @param group One of its source type groups.
    /// @return The name of the group's index doc: `<feed> <group>`, its version as [#pipelineName] gives it (`V1.0`
    /// where neither holds one): never "Index" in it.
    static String indexDocName(final String feed, final String group) {
        return pipelineName(feed, group);
    }

    /// @param feed  An aggregated feed's name.
    /// @param group One of its source type groups.
    /// @return The name of the group's indexing pipeline, and of its indexing XSLT: `<feed> <group> Indexing`, with `
    /// V1.0` after it where the name holds no version of its own.
    static String indexingPipelineName(final String feed, final String group) {
        final String name = feed + " " + group + " Indexing";
        return VersionNames.token(name, List.of(feed, group)).isPresent()
                ? name
                : name + " " + PromotionLayout.FIRST_VERSION;
    }

    /// The name a new XSLT of a group is saved with: its pipeline's, so the two documents a group adds are named alike,
    /// whatever name the agent passed (otherwise the XSLT is saved under the agent's own name, not the group's, and
    /// create_pipeline then proposes the group's pipeline name beside it).
    ///
    /// @param plan The group's plan.
    /// @return The name the registry's rows of the group give its pipeline (the user may have changed it in
    /// create_pipeline's form), else [#pipelineName]'s.
    static String xsltName(final Plan plan) {
        return groupRows(plan.registry().found().state(), plan.group()).stream()
                .map(row -> JsonValues.text(JsonValues.mapOrEmpty(row.get(PIPELINE)).get("name")))
                .filter(NullSafe::isNonBlankString)
                .findFirst()
                .orElseGet(() -> pipelineName(plan.feed(), plan.group()));
    }

    /// @param build A build.
    /// @param feeds The feeds given, or none: then the feed whose registry the build holds.
    /// @param group A source type group.
    /// @return The name of the build's own XSLT that the registry names for the group; empty where there is none
    /// (no registry, no such group, an XSLT not saved yet, or one promoted beside the feed).
    Optional<String> groupXsltNameInBuild(final String build, final List<String> feeds, final String group) {
        if (build == null || group == null) {
            return Optional.empty();
        }
        final Registry registry;
        try {
            registry = registry(build, feeds);
        } catch (final ToolRefusal e) {
            LOGGER.debug(() -> LogUtil.message("No registry for group {} in build {}: {}", group, build,
                    e.getMessage()));
            return Optional.empty();
        }
        final String uuid = groupXslt(registry.found().state(), group);
        if (uuid.isEmpty() || !inBuild(build, uuid)) {
            return Optional.empty();
        }
        return Optional.of(nameOf(uuid)).filter(NullSafe::isNonBlankString);
    }

    // The System/Name and Environment the user gave the build's translation (`system_name`, `environment`), in its
    // draft's form or to the draft; none where none is recorded (or it can't be read).
    private Map<String, Object> buildSystem(final String build) {
        if (NullSafe.isBlankString(build)) {
            return Map.of();
        }
        try {
            return records.system(build).orElse(Map.of());
        } catch (final RuntimeException e) {
            LOGGER.debug(() -> LogUtil.message("No System recorded for build {}: {}", build, e.getMessage()));
            return Map.of();
        }
    }

    // The build's System/Name where it is one name (not each source type's, nor a placeholder), else "".
    private static String singleName(final Map<String, Object> buildSystem) {
        final String name = JsonValues.text(buildSystem.get("system_name")).strip();
        return name.startsWith("{") || EventSourceForm.isPlaceholder(name)
                ? ""
                : name;
    }

    // The feed's Environment and System Name the first group's save writes into the common module: none for an element
    // the user answered in the build's form or gave its draft (the mapping holds their answer, never replaced by the
    // registry's), else the registry's.
    private static FeedSystem feedSystem(final Map<String, Object> state,
                                         final Map<String, Object> answered,
                                         final Map<String, Object> buildSystem) {
        final boolean ownEnvironment = answered.containsKey(EventSourceForm.ENVIRONMENT)
                                       || !JsonValues.text(buildSystem.get("environment")).isBlank();
        final boolean ownName = answered.containsKey(EventSourceForm.SYSTEM_NAME)
                                || !JsonValues.text(buildSystem.get("system_name")).isBlank();
        return new FeedSystem(ownEnvironment
                ? null
                : JsonValues.text(state.get("environment")), ownName
                ? null
                : HeldText.clean(JsonValues.text(state.get("system_name"))));
    }

    // The feed's value from the build's, where the user gave the build one: over the registry's where this save made
    // the feed's common module (its answer is the feed's), else only where the registry has none.
    private static void feedValue(final Map<String, Object> state,
                                  final String key,
                                  final String value,
                                  final boolean madeCommon) {
        if (value.isEmpty() || EventSourceForm.isPlaceholder(value)) {
            return;
        }
        if (madeCommon || JsonValues.text(state.get(key)).isBlank()) {
            state.put(key, value);
        }
    }

    /// Saves the group in the registry: its rows set `translated`, naming the group, its XSLT, its pipeline (by the
    /// name it is to be made with, for a new group), the output feed and its reference data; and the feed's modules
    /// (helpers, common).
    ///
    /// @param context    The call's context.
    /// @param build      The build.
    /// @param plan       The plan.
    /// @param imports    What the group imports, as saved.
    /// @param groupUuid  The group's XSLT's UUID.
    /// @param groupName  Its name.
    /// @param placement  Where a new group's Events go, or null for one placed already.
    /// @param choice     [#NEW_VERSION] when the user chose a new version of the group's promoted pipeline, else
    ///                   null.
    /// @param references The reference data its mapping looks up, or null to keep what the registry has.
    /// @return What was saved: the registry, and where the group runs.
    Map<String, Object> markTranslated(final ToolCallContext context,
                                       final String build,
                                       final Plan plan,
                                       final Imports imports,
                                       final String groupUuid,
                                       final String groupName,
                                       final Placement placement,
                                       final String choice,
                                       final List<Map<String, Object>> references) {
        final Map<String, Object> state = JsonValues.deepCopy(plan.registry().found().state());
        final Map<String, Object> modules = new LinkedHashMap<>(JsonValues.mapOrEmpty(state.get(MODULES)));
        for (final String key : List.of(HELPERS_KEY, COMMON_KEY)) {
            final Map<String, Object> saved = JsonValues.mapOrEmpty(imports.saved().get(key));
            if (saved.get("uuid") != null) {
                modules.put(key, Map.of("uuid", String.valueOf(saved.get("uuid")), "name",
                        String.valueOf(saved.get("name"))));
            }
        }
        state.put(MODULES, modules);
        final String now = SurveyDoc.at(Instant.now());
        // A group placed already: the source types added to it join its pipeline and output feed.
        final Optional<Map<String, Object>> joined = placement == null
                ? groupPlacement(state, plan.group()).map(JsonValues::deepCopy)
                : Optional.empty();
        final List<String> joining = new ArrayList<>();
        final Map<String, String> namesByValue = systemNamesByValue(plan.groupMapping(), plan.field());
        final List<Map<String, Object>> rows = new ArrayList<>();
        for (final Map<String, Object> given : JsonValues.maps(state.get("rows"))) {
            final Map<String, Object> row = new LinkedHashMap<>(given);
            final boolean ours = plan.sourceTypes().contains(JsonValues.text(row.get("name")));
            if (ours) {
                // Each source type's own System/Name, where the group writes it from the source type field: on its
                // rows, so the registry's table shows it. Only the group's rows, and only that key, are changed.
                final String systemName = SourceTypeRows.VALUE.equals(JsonValues.text(row.get("match")))
                        ? namesByValue.get(SourceTypeSystemNames.key(JsonValues.text(row.get("value"))))
                        : null;
                if (systemName != null) {
                    row.put("system_name", systemName);
                }
                row.put("status", SourceTypeRegistry.TRANSLATED);
                row.put("group", plan.group());
                row.put(GROUP_XSLT, Map.of("uuid", groupUuid, "name", groupName));
                if (placement != null) {
                    row.put(PIPELINE, Map.of("name", pipelineName(plan.feed(), plan.group())));
                    if (placement.ownOutputFeed()) {
                        row.put(OUTPUT_FEED, "");
                    } else {
                        row.remove(OUTPUT_FEED);
                    }
                } else if (joined.isPresent() && JsonValues.mapOrEmpty(row.get(PIPELINE)).isEmpty()) {
                    row.put(PIPELINE, JsonValues.deepCopy(joined.get().get(PIPELINE)));
                    if (joined.get().get(OUTPUT_FEED) != null) {
                        row.put(OUTPUT_FEED, joined.get().get(OUTPUT_FEED));
                    } else {
                        row.remove(OUTPUT_FEED);
                    }
                    joining.add(JsonValues.text(row.get("name")));
                }
                if (references != null) {
                    row.put(REFERENCES, JsonValues.deepCopy(references));
                }
                final Map<String, Object> decided = new LinkedHashMap<>();
                decided.put("by", ToolName.BUILD_TRANSLATION_XSLT.id());
                decided.put("at", now);
                decided.put("reason", "translated by source type group '" + plan.group() + "' in build '" + build
                                      + "'");
                row.put("decided", decided);
            }
            if ((ours || plan.group().equals(JsonValues.text(row.get("group")))) && NEW_VERSION.equals(choice)) {
                // Every row of the group: its pipeline's new version is still to be copied (copy_pipeline).
                final Map<String, Object> pipeline = new LinkedHashMap<>(JsonValues.mapOrEmpty(row.get(PIPELINE)));
                pipeline.put(NEW_VERSION, true);
                row.put(PIPELINE, pipeline);
            }
            rows.add(row);
        }
        state.put("rows", rows);
        state.put("updated", now);
        // The feed's Environment and System Name: those the user gave this build's translation, where none is recorded
        // (e.g. "Environment: not set" in the registry, the translation writing Prod, the user's answer), or where this
        // group made the feed's common module (the form's answer is the feed's, over an older registry's).
        final Map<String, Object> buildSystem = buildSystem(build);
        final boolean madeCommon = plan.commonDoc() == null;
        feedValue(state, "environment", JsonValues.text(buildSystem.get("environment")).strip(), madeCommon);
        feedValue(state, "system_name", singleName(buildSystem), madeCommon);
        final Map<String, Object> answers = buildEventSource(build);
        if (!answers.isEmpty()) {
            // The EventSource values the user settled in the draft's form are the feed's: its later groups' drafts take
            // them, not asked again.
            final Map<String, Object> feedAnswers = new LinkedHashMap<>(JsonValues.mapOrEmpty(
                    state.get(EventSourceForm.KEPT_KEY)));
            feedAnswers.putAll(answers);
            state.put(EventSourceForm.KEPT_KEY, feedAnswers);
        }
        if (plan.generator() != null && plan.generator().given() != null) {
            // The feed's own Generator, as the user gave it: its later builds' common module parts reuse it.
            final Map<String, Object> generator = new LinkedHashMap<>();
            generator.put("value", plan.generator().given());
            generator.put("by", "user");
            generator.put("at", now);
            state.put(FeedGenerators.REGISTRY_KEY, generator);
        }
        final SurveyRecord written = registries.writeRegistry(context.session(), build, plan.feed(),
                plan.registry().found(), SourceTypeRegistry.render(state));
        final Map<String, Object> out = new LinkedHashMap<>();
        final Map<String, Object> row = rows.stream()
                .filter(each -> plan.sourceTypes().contains(JsonValues.text(each.get("name"))))
                .findFirst()
                .orElse(Map.of());
        out.put("pipeline", JsonValues.mapOrEmpty(row.get(PIPELINE)));
        if (row.get(OUTPUT_FEED) != null) {
            out.put(OUTPUT_FEED, row.get(OUTPUT_FEED));
        }
        if (!joining.isEmpty()) {
            final String pipeline = JsonValues.text(JsonValues.mapOrEmpty(joined.get().get(PIPELINE)).get("name"));
            final String outputFeed = JsonValues.text(joined.get().get(OUTPUT_FEED));
            out.put("notes", List.of("Source type(s) " + ToolText.list(joining) + " joined group '" + plan.group()
                                     + "' where it runs: its pipeline" + (pipeline.isEmpty()
                    ? ""
                    : " '" + pipeline + "'") + (joined.get().get(OUTPUT_FEED) != null
                    ? ", output feed " + (outputFeed.isEmpty()
                            ? "(still to be made)"
                            : "'" + outputFeed + "'")
                    : ", into the feed's Events") + ". Nothing was asked: where the group's Events go is theirs."));
        }
        final Map<String, Object> registry = new LinkedHashMap<>();
        registry.put("uuid", written.uuid());
        registry.put("name", written.name());
        registry.put("translated", plan.sourceTypes());
        out.put("registry", registry);
        return out;
    }

    // A new version of a promoted group's XSLT, in the build: its content as the original's (so a later save is checked
    // for hand edits as a working copy is), named for its pipeline's new version as copy_pipeline names the documents
    // it copies (under the original's name, it would be told apart only by its version folder), promoted beside its
    // predecessor, importing the build's copies of the feed's modules.
    private String versionCopy(final ToolCallContext context,
                               final String build,
                               final String original,
                               final Plan plan) {
        final String pipeline = groupPlacement(plan.registry().found().state(), plan.group())
                .map(row -> JsonValues.text(JsonValues.mapOrEmpty(row.get(PIPELINE)).get("name")))
                .orElse("");
        final String name = versionName(nameOf(original), pipeline, plan.feed(), plan.group());
        final String uuid = versionOf(original, name, build);
        chainCopies(context, build);
        return uuid;
    }

    /// The name of a new version of a group's XSLT: its version token following its pipeline's next version's, as
    /// copy_pipeline proposes the documents it copies ([VersionNames#following]), else its own bumped.
    ///
    /// A version token of the feed's or the group's own name is theirs, never changed.
    ///
    /// @param xslt     The group's XSLT's name.
    /// @param pipeline Its pipeline's name, or "" when it has none.
    /// @param feed     The aggregated feed's name.
    /// @param group    The group's name.
    /// @return The new version's name: never the original's.
    static String versionName(final String xslt, final String pipeline, final String feed, final String group) {
        final List<String> held = new ArrayList<>();
        NullSafe.consumeNonBlankString(feed, held::add);
        NullSafe.consumeNonBlankString(group, held::add);
        if (pipeline == null || pipeline.isBlank()) {
            return VersionNames.next(xslt, held);
        }
        return VersionNames.following(xslt, VersionNames.token(pipeline, held).orElse(null),
                VersionNames.token(VersionNames.next(pipeline, held), held).orElse(null), held);
    }

    // A new version of a promoted XSLT in the build, under the name given: its content and description as the
    // original's, its kept mapping's tag too, recorded as the original's new version.
    private String versionOf(final String original, final String name, final String build) {
        final XsltDoc doc = documentAccess.read(new DocRef(XsltDoc.TYPE, original), XsltDoc.class)
                .orElseThrow(() -> new ToolRefusal("XSLT " + original + " can't be read: it doesn't exist, or you "
                                                   + "don't have permission to view it"));
        final DocRef ref = guard.create(XsltDoc.TYPE, name, build, null, false, "Events");
        records.update(build, ref, entry -> entry.put(VERSION_OF, original));
        final XsltDoc made = documentAccess.read(ref, XsltDoc.class)
                .orElseThrow(() -> new ToolRefusal("The new version of '" + doc.getName() + "' can't be read"));
        writeXslt(made.copy().data(doc.getData()).description(doc.getDescription()).build());
        if (guard.tags(new DocRef(XsltDoc.TYPE, original)).contains(WriteGuard.KEPT_MAPPING)) {
            guard.tag(List.of(ref), Set.of(WriteGuard.KEPT_MAPPING));
        }
        return ref.getUuid();
    }

    /// Keeps the build's chain of imports its own: every module of the build importing a promoted module the build
    /// has a working copy of imports the copy instead (a group copied by copy_pipeline imports the build's copy of
    /// the common module, which imports the build's copy of the helpers, where those are copied).
    ///
    /// @param context The call's context.
    /// @param build   The build.
    /// @return The names of the XSLTs changed.
    List<String> chainCopies(final ToolCallContext context, final String build) {
        final Map<String, Object> docs = BuildRecords.docs(records.load(build));
        // An aggregated feed's modules only (the generator's mark in each): other XSLTs are left as they are.
        final List<WriteGuard.BuildDoc> xslts = guard.folderContents(build).stream()
                .filter(doc -> XsltDoc.TYPE.equals(doc.type())
                               && ModuleChecks.marker(readXsltData(doc.uuid())).isPresent())
                .toList();
        final Map<String, String> copies = new LinkedHashMap<>();
        for (final WriteGuard.BuildDoc doc : xslts) {
            if (docs.get(doc.uuid()) instanceof final Map<?, ?> entry && entry.get("copy_of") != null) {
                copies.put(String.valueOf(entry.get("copy_of")), doc.uuid());
            }
        }
        final List<String> changed = new ArrayList<>();
        if (copies.isEmpty()) {
            return changed;
        }
        for (final WriteGuard.BuildDoc doc : xslts) {
            if (translationDocs.rewriteImports(context, doc.uuid(), copies, "Imports the build's working copies")) {
                changed.add(doc.name());
            }
        }
        return changed;
    }

    /// @param build    A build.
    /// @param xsltUuid An XSLT's UUID.
    /// @return The source type group whose XSLT it is (by the module mark the generator writes in it), with its
    /// registry's rows; empty for any other XSLT, or a build with no registry naming the group.
    Optional<GroupRun> groupOf(final String build, final String xsltUuid) {
        final Optional<ModuleChecks.Marker> marker = documentAccess.read(new DocRef(XsltDoc.TYPE, xsltUuid),
                        XsltDoc.class)
                .map(XsltDoc::getData)
                .flatMap(ModuleChecks::marker)
                .filter(found -> SourceTypeModule.GROUP.equals(found.kind()) && found.name() != null);
        if (marker.isEmpty()) {
            return Optional.empty();
        }
        final Registry registry;
        try {
            registry = registry(build, List.of());
        } catch (final ToolRefusal e) {
            return Optional.empty();
        }
        final List<Map<String, Object>> rows = groupRows(registry.found().state(), marker.get().name());
        return rows.isEmpty()
                ? Optional.empty()
                : Optional.of(new GroupRun(registry.feed(), marker.get().name(), xsltUuid, rows));
    }

    /// @param build A build.
    /// @param group A source type group of its registry.
    /// @return The group, with its rows.
    /// @throws ToolRefusal if the build's registry has no such group, or it has no XSLT yet.
    GroupRun groupNamed(final String build, final String group) {
        final Registry registry = registry(build, List.of());
        final List<Map<String, Object>> rows = groupRows(registry.found().state(), group);
        if (rows.isEmpty()) {
            throw new ToolRefusal("The registry of " + registry.feed() + " has no source type group '" + group
                                  + "': build_translation_xslt group= saves it first");
        }
        final String xslt = groupXslt(registry.found().state(), group);
        if (xslt.isEmpty()) {
            throw new ToolRefusal("Group '" + group + "' has no XSLT yet: build_translation_xslt group= saves it");
        }
        return new GroupRun(registry.feed(), group, xslt, rows);
    }

    /// The pipeline made in the build for a group, named in the registry's rows of the group.
    ///
    /// @param context  The call's context.
    /// @param build    The build.
    /// @param group    The group.
    /// @param pipeline The pipeline made.
    /// @param renamed  The build's documents renamed for the pipeline's version, by UUID: the group's XSLT among
    ///                 them is named so in the rows too.
    /// @return The source types it translates.
    List<String> pipelineMade(final ToolCallContext context,
                              final String build,
                              final String group,
                              final DocRef pipeline,
                              final Map<String, DocRef> renamed) {
        return movePipeline(context, build, row -> group.equals(JsonValues.text(row.get("group"))), pipeline,
                NullSafe.map(renamed));
    }

    /// A new version of a group's promoted pipeline copied into the build (copy_pipeline): the group's rows move to
    /// it, naming the copy of the group's XSLT it runs.
    ///
    /// @param context  The call's context.
    /// @param build    The build.
    /// @param original The pipeline copied.
    /// @param copies   The copies of the documents it owns, by the original's UUID.
    /// @param pipeline The new version.
    /// @return The source types it translates; none when the registry names no group in the pipeline copied.
    List<String> newVersion(final ToolCallContext context,
                            final String build,
                            final String original,
                            final Map<String, DocRef> copies,
                            final DocRef pipeline) {
        final Registry registry;
        try {
            registry = registry(build, List.of());
        } catch (final ToolRefusal e) {
            return List.of();
        }
        final boolean named = JsonValues.maps(registry.found().state().get("rows")).stream()
                .anyMatch(row -> original.equals(JsonValues.text(JsonValues.mapOrEmpty(row.get(PIPELINE))
                        .get("uuid"))));
        if (!named) {
            return List.of();
        }
        return movePipeline(context, build, row -> original.equals(JsonValues.text(JsonValues.mapOrEmpty(
                row.get(PIPELINE)).get("uuid"))), pipeline, copies);
    }

    // The rows chosen run by the pipeline given: its name and UUID (a new version still to be copied no longer),
    // and the copy of the group's XSLT where the copies have one.
    private List<String> movePipeline(final ToolCallContext context,
                                      final String build,
                                      final Predicate<Map<String, Object>> chosen,
                                      final DocRef pipeline,
                                      final Map<String, DocRef> copies) {
        final Registry registry = registry(build, List.of());
        final Map<String, Object> state = JsonValues.deepCopy(registry.found().state());
        final List<String> types = new ArrayList<>();
        final List<Map<String, Object>> rows = new ArrayList<>();
        for (final Map<String, Object> given : JsonValues.maps(state.get("rows"))) {
            final Map<String, Object> row = new LinkedHashMap<>(given);
            if (chosen.test(row)) {
                final Map<String, Object> placed = new LinkedHashMap<>();
                placed.put("name", pipeline.getName());
                placed.put("uuid", pipeline.getUuid());
                row.put(PIPELINE, placed);
                final DocRef copy = copies.get(JsonValues.text(JsonValues.mapOrEmpty(row.get(GROUP_XSLT)).get("uuid")));
                if (copy != null) {
                    row.put(GROUP_XSLT, Map.of("uuid", copy.getUuid(), "name", NullSafe.string(copy.getName())));
                }
                types.add(JsonValues.text(row.get("name")));
            }
            rows.add(row);
        }
        if (!rows.equals(JsonValues.maps(state.get("rows")))) {
            state.put("rows", rows);
            state.put("updated", SurveyDoc.at(Instant.now()));
            registries.writeRegistry(context.session(), build, registry.feed(), registry.found(),
                    SourceTypeRegistry.render(state));
        }
        return types;
    }

    /// Before a build's working copies are written back at promotion: every module of the build imports the originals
    /// again (each working copy's UUID replaced by its original's, in its code and in the mapping kept with it), and
    /// the registry names the originals.
    ///
    /// @param context The call's context.
    /// @param build   The build.
    /// @param docs    The build's documents, as the plan lists them (`working_copy_of`).
    /// @return What was done, said for the promotion's result; none for a build with no working copy of a module.
    List<String> toOriginals(final ToolCallContext context,
                             final String build,
                             final List<Map<String, Object>> docs) {
        final Map<String, String> back = new LinkedHashMap<>();
        for (final Map<String, Object> doc : docs) {
            if (XsltDoc.TYPE.equals(doc.get("type")) && doc.get("working_copy_of") != null) {
                back.put(String.valueOf(doc.get("uuid")), String.valueOf(doc.get("working_copy_of")));
            }
        }
        if (back.isEmpty()) {
            return List.of();
        }
        final List<String> done = new ArrayList<>();
        final String change = "Imports the originals its build's working copies are written back over";
        for (final Map<String, Object> doc : docs) {
            final String uuid = String.valueOf(doc.get("uuid"));
            if (!XsltDoc.TYPE.equals(doc.get("type"))) {
                continue;
            }
            if (translationDocs.rewriteImports(context, uuid, back, change)) {
                done.add("pointed '" + doc.get("name") + "' at the originals it imports");
            }
        }
        for (final Map<String, Object> doc : docs) {
            final String name = String.valueOf(doc.get("name"));
            if (DocumentationDoc.TYPE.equals(doc.get("type"))
                && FeedDocNames.isNamed(name, FeedDocNames.SOURCE_TYPES)) {
                final String feed = FeedDocNames.feedOf(name, FeedDocNames.SOURCE_TYPES).orElseThrow();
                registries.registry(build, feed).filter(found -> !found.promoted()).ifPresent(found -> {
                    String json = ToolJson.dumps(found.state());
                    for (final Map.Entry<String, String> entry : back.entrySet()) {
                        json = json.replace(entry.getKey(), entry.getValue());
                    }
                    final Map<String, Object> state = JsonValues.mapOrEmpty(ToolJson.loads(json));
                    if (!state.equals(found.state())) {
                        registries.writeRegistry(context.session(), build, feed, found,
                                SourceTypeRegistry.render(state));
                        done.add("the registry of " + feed + " names the originals");
                    }
                });
            }
        }
        return done;
    }

    /// @param build A build.
    /// @param group A source type group of its registry.
    /// @throws ToolRefusal if the registry has no such group, or its Events go into the feed's.
    void checkOwnOutputFeed(final String build, final String group) {
        final Registry registry = registry(build, List.of());
        final List<Map<String, Object>> rows = groupRows(registry.found().state(), group);
        if (rows.isEmpty()) {
            throw new ToolRefusal("The registry of " + registry.feed() + " has no source type group '" + group
                                  + "': build_translation_xslt group= saves it first");
        }
        if (rows.stream().noneMatch(row -> row.get(OUTPUT_FEED) != null)) {
            throw new ToolRefusal(intoFeedsEvents(group));
        }
    }

    // Why a group whose Events go into the feed's has no output feed of its own.
    private static String intoFeedsEvents(final String group) {
        return "Group '" + group + "''s Events go into the feed's Events, as the user chose when the group was "
               + "saved: only a group the user gave an output feed of its own has one";
    }

    /// Sets the output feed of a group whose Events go to a feed of its own, made in the build.
    ///
    /// @param context The call's context.
    /// @param build   The build.
    /// @param group   The group.
    /// @param feed    The output feed's name.
    /// @return The source types whose Events go there.
    /// @throws ToolRefusal if the build's registry has no such group, or its Events go into the feed's.
    List<String> outputFeed(final ToolCallContext context,
                            final String build,
                            final String group,
                            final String feed) {
        final Registry registry = registry(build, List.of());
        final Map<String, Object> state = JsonValues.deepCopy(registry.found().state());
        final List<String> types = new ArrayList<>();
        final List<Map<String, Object>> rows = new ArrayList<>();
        boolean own = false;
        for (final Map<String, Object> given : JsonValues.maps(state.get("rows"))) {
            final Map<String, Object> row = new LinkedHashMap<>(given);
            if (group.equals(JsonValues.text(row.get("group")))) {
                own |= row.get(OUTPUT_FEED) != null;
                row.put(OUTPUT_FEED, feed);
                types.add(JsonValues.text(row.get("name")));
            }
            rows.add(row);
        }
        if (types.isEmpty()) {
            throw new ToolRefusal("The registry of " + registry.feed() + " has no source type group '" + group
                                  + "'");
        }
        if (!own) {
            throw new ToolRefusal(intoFeedsEvents(group));
        }
        state.put("rows", rows);
        registries.writeRegistry(context.session(), build, registry.feed(), registry.found(),
                SourceTypeRegistry.render(state));
        return types;
    }

    /// The answers the feed's promoted source type groups give the question whether to split the domain off users' Ids:
    /// a feed-level answer, so one feed's groups write their Ids one way (otherwise a later build's group can be asked
    /// again, "Split" first, though the feed's promoted group keeps the Ids whole). Each promoted group's XSLT and the
    /// feed's common module is read: the answers kept with it, else what its kept mapping writes for these fields' Ids.
    /// The build's own documents are not read: their answers are the caller's.
    ///
    /// @param build  The build.
    /// @param plan   The group's plan, whose registry names the feed's group XSLTs and modules.
    /// @param fields The fields whose values carry a domain in this build's sample.
    /// @return Each answer given ([DomainSplits#SPLIT], [DomainSplits#KEEP]), with the documents giving it; empty
    /// when none has answered.
    Map<String, List<String>> domainAnswers(final String build, final Plan plan, final Set<String> fields) {
        final Map<String, Object> state = plan.registry().found().state();
        final Set<String> uuids = new LinkedHashSet<>();
        JsonValues.maps(state.get("rows")).forEach(row ->
                uuids.add(JsonValues.text(JsonValues.mapOrEmpty(row.get(GROUP_XSLT)).get("uuid"))));
        JsonValues.mapOrEmpty(state.get(MODULES)).values().forEach(module ->
                uuids.add(JsonValues.text(JsonValues.mapOrEmpty(module).get("uuid"))));
        final Map<String, List<String>> answers = new TreeMap<>();
        for (final String uuid : uuids) {
            if (uuid.isEmpty() || inBuild(build, uuid)) {
                continue;
            }
            try {
                documentAccess.read(new DocRef(XsltDoc.TYPE, uuid), XsltDoc.class).ifPresent(xslt -> {
                    final Set<String> given = new TreeSet<>();
                    KeptMapping.readBlock(xslt.getDescription(), TranslationBuilds.DOMAIN_CHOSEN)
                            .ifPresent(kept -> kept.values().forEach(answer -> given.add(String.valueOf(answer))));
                    if (given.isEmpty()) {
                        KeptMapping.readMapping(xslt.getDescription())
                                .filter(kept -> "translation".equals(kept.kind()))
                                .ifPresent(kept -> given.addAll(DomainSplits.answersIn(kept.payload().get("mapping"),
                                        fields)));
                    }
                    given.forEach(answer -> answers.computeIfAbsent(answer, key -> new ArrayList<>())
                            .add(xslt.getName()));
                });
            } catch (final RuntimeException e) {
                // Advice: an XSLT that can't be read gives no answer, and the user is asked.
                LOGGER.debug(() -> LogUtil.message("No domain answer read from XSLT {}: {}", uuid, e.getMessage()));
            }
        }
        return answers;
    }

    // The feed's modules a group imports: the common module its XSLT imports (the build's copy of the XSLT where it
    // has one), and the helpers that module imports. For a group with no XSLT yet, the registry's (the feed's
    // newest), else the build's own of their names (a feed's first group). A promoted module the build has a new
    // version of is that version.
    private Modules modules(final String build,
                            final Map<String, Object> state,
                            final String group,
                            final String feed) {
        final String xslt = groupXslt(state, group);
        Module common = null;
        if (!xslt.isEmpty() && readable(xslt)) {
            final String runs = inBuild(build, xslt)
                    ? xslt
                    : buildCopyOf(build, xslt).orElse(xslt);
            common = importedHref(runs, SourceTypeModule.COMMON).flatMap(SourceTypeGroups::uuidOf)
                    .map(uuid -> moduleOf(build, uuid))
                    .orElse(null);
        }
        if (common == null) {
            common = registryModule(build, state, COMMON_KEY, commonName(feed));
        }
        if (common == null) {
            common = promotedModule(build, feed, COMMON_KEY);
        }
        Module helpers = common == null
                ? null
                : importedHref(common.uuid(), ModuleChecks.HELPERS).flatMap(SourceTypeGroups::uuidOf)
                        .map(uuid -> moduleOf(build, uuid))
                        .orElse(null);
        if (helpers == null) {
            helpers = registryModule(build, state, HELPERS_KEY, HelpersXslt.docName(feed));
        }
        if (helpers == null) {
            helpers = promotedModule(build, feed, HELPERS_KEY);
        }
        return new Modules(helpers, common);
    }

    // A module of the feed as the registry promoted beside the feed names it, where the build's own registry names
    // none: a build whose registry was made anew, not copied from the promoted one, still builds on the feed's modules
    // (otherwise, where the registry promoted into the feed's own folder isn't found, the build makes one of its own,
    // and its group's mapping makes a new common module, its own Generator in it). Null for none.
    private Module promotedModule(final String build, final String feed, final String key) {
        try {
            return registries.registry(null, feed)
                    .map(found -> JsonValues.mapOrEmpty(JsonValues.mapOrEmpty(found.state().get(MODULES)).get(key)))
                    .map(named -> moduleOf(build, JsonValues.text(named.get("uuid"))))
                    .orElse(null);
        } catch (final RuntimeException e) {
            LOGGER.debug(() -> LogUtil.message("No promoted registry of feed {} read for its modules: {}", feed,
                    e.getMessage()));
            return null;
        }
    }

    // A module of the feed as the registry names it (the feed's newest), else the build's own of its name or a
    // version of it; null for none.
    private Module registryModule(final String build,
                                  final Map<String, Object> state,
                                  final String key,
                                  final String base) {
        final Map<String, Object> named = JsonValues.mapOrEmpty(JsonValues.mapOrEmpty(state.get(MODULES)).get(key));
        final Module found = moduleOf(build, JsonValues.text(named.get("uuid")));
        if (found != null || build == null) {
            return found;
        }
        return guard.folderContents(build).stream()
                .filter(doc -> XsltDoc.TYPE.equals(doc.type()) && VersionNames.isModuleName(base, doc.name()))
                .findFirst()
                .map(doc -> new Module(doc.uuid(), doc.name(), true))
                .orElse(null);
    }

    // A module by UUID: the build's own, else the build's new version of it (or its working copy, from a build
    // opened before new versions), else the promoted one; null for one that can't be read.
    private Module moduleOf(final String build, final String uuid) {
        if (uuid == null || uuid.isEmpty() || !readable(uuid)) {
            return null;
        }
        if (inBuild(build, uuid)) {
            return new Module(uuid, nameOf(uuid), true);
        }
        return versionInBuild(build, uuid).or(() -> copyInBuild(build, uuid))
                .map(copy -> new Module(copy, nameOf(copy), true))
                .orElseGet(() -> new Module(uuid, nameOf(uuid), false));
    }

    // The href of an XSLT's import of a module of that kind (by the module's mark), if it has one.
    private Optional<String> importedHref(final String uuid, final String kind) {
        for (final String href : ModuleChecks.hrefs(readXsltData(uuid))) {
            final Optional<String> imported = uuidOf(href);
            if (imported.isPresent() && ModuleChecks.marker(readXsltData(imported.get()))
                    .filter(marker -> kind.equals(marker.kind()))
                    .isPresent()) {
                return Optional.of(href);
            }
        }
        return Optional.empty();
    }

    // The UUID an href imports by.
    private static Optional<String> uuidOf(final String href) {
        final Matcher matcher = HREF_UUID.matcher(NullSafe.string(href));
        return matcher.find()
                ? Optional.of(matcher.group(1))
                : Optional.empty();
    }

    /// When the build's aggregated feed's groups import different versions of its common module (or helpers): one
    /// line for each ([#mixedModuleVersions(String, String)]).
    ///
    /// @param build A build.
    /// @return The lines; none for a build with no registry, or a feed whose groups import one version of each.
    List<String> mixedModuleVersions(final String build) {
        return buildRegistry(build).map(registry -> mixedModuleVersions(build, registry.feed(),
                registry.found().state())).orElse(List.of());
    }

    /// When the feed of a source type group's XSLT has groups importing different versions of its common module
    /// (or helpers): one line for each ([#mixedModuleVersions(String, String)]).
    ///
    /// @param build The build the XSLT is in, or null for a promoted one.
    /// @param xslt  A group's XSLT's UUID.
    /// @return The lines; none for an XSLT importing no common module, or a feed whose groups import one version
    /// of each.
    List<String> mixedModuleVersionsOf(final String build, final String xslt) {
        // The common module's mark names its feed.
        final Optional<String> feed = importedHref(xslt, SourceTypeModule.COMMON).flatMap(SourceTypeGroups::uuidOf)
                .flatMap(uuid -> ModuleChecks.marker(readXsltData(uuid)))
                .map(ModuleChecks.Marker::name)
                .filter(NullSafe::isNonBlankString);
        return feed.map(name -> mixedModuleVersions(build, name)).orElse(List.of());
    }

    /// When a feed's groups import different versions of its common module (or helpers): one line for each,
    /// naming the groups and the versions they import (informational: each group keeps the version it imports
    /// until a build of it changes it). The build's group is read as the build has it.
    ///
    /// @param build The build, or null to read the registry beside the feed.
    /// @param feed  The aggregated feed.
    /// @return The lines; none for a feed with no registry, or whose groups import one version of each.
    List<String> mixedModuleVersions(final String build, final String feed) {
        return registries.registry(build, feed)
                .map(found -> mixedModuleVersions(build, feed, found.state()))
                .orElse(List.of());
    }

    // The lines for a feed's registry.
    private List<String> mixedModuleVersions(final String build, final String feed, final Map<String, Object> state) {
        final Map<String, Map<String, List<String>>> byKind = new LinkedHashMap<>();
        byKind.put(COMMON_KEY, new TreeMap<>());
        byKind.put(HELPERS_KEY, new TreeMap<>());
        final Set<String> named = new LinkedHashSet<>();
        JsonValues.maps(state.get("rows")).forEach(row -> named.add(JsonValues.text(row.get("group"))));
        for (final String group : named) {
            if (group.isEmpty() || groupXslt(state, group).isEmpty()) {
                continue;
            }
            // A group the build changes is read as the build has it; any other as production has it (the build's
            // new version of a module is its group's alone).
            final String xslt = groupXslt(state, group);
            final boolean changed = inBuild(build, xslt) || buildCopyOf(build, xslt).isPresent();
            final Modules modules = modules(changed
                    ? build
                    : null, state, group, feed);
            if (modules.common() != null) {
                byKind.get(COMMON_KEY).computeIfAbsent(modules.common().name(), key -> new ArrayList<>())
                        .add(group);
            }
            if (modules.helpers() != null) {
                byKind.get(HELPERS_KEY).computeIfAbsent(modules.helpers().name(), key -> new ArrayList<>())
                        .add(group);
            }
        }
        final List<String> out = new ArrayList<>();
        byKind.forEach((kind, versions) -> {
            if (versions.size() > 1) {
                final List<String> each = new ArrayList<>();
                versions.forEach((name, groups) -> each.add("'" + name + "' (" + String.join(", ", groups) + ")"));
                out.add("The groups of " + feed + " import different versions of its "
                        + (COMMON_KEY.equals(kind)
                        ? "common module"
                        : "helpers") + ": " + String.join(", ", each) + ". Each keeps the version it imports "
                        + "until a build of the group changes it (a promoted module changes only by a new "
                        + "version).");
            }
        });
        return out;
    }

    /// The build's working copy of a promoted XSLT, else its new version in the build: what the build changes of
    /// it, and so whose kept mapping a later call in the build starts from.
    ///
    /// @param build    The build.
    /// @param original The promoted XSLT's UUID.
    /// @return The UUID of the build's copy; empty when the build has none.
    Optional<String> buildCopyOf(final String build, final String original) {
        if (build == null || original == null || inBuild(build, original)) {
            return Optional.empty();
        }
        return copyInBuild(build, original).or(() -> versionInBuild(build, original));
    }

    /// @param build A build.
    /// @param uuid  An XSLT.
    /// @return True if the XSLT is in the build's folder.
    boolean isInBuild(final String build, final String uuid) {
        return inBuild(build, uuid);
    }

    // The build's working copy of a document.
    private Optional<String> copyInBuild(final String build, final String original) {
        if (build == null) {
            return Optional.empty();
        }
        final Map<String, Object> docs = BuildRecords.docs(records.load(build));
        for (final WriteGuard.BuildDoc doc : guard.folderContents(build)) {
            if (docs.get(doc.uuid()) instanceof final Map<?, ?> entry && original.equals(entry.get("copy_of"))) {
                return Optional.of(doc.uuid());
            }
        }
        return Optional.empty();
    }

    // The build's new version of a document.
    private Optional<String> versionInBuild(final String build, final String original) {
        if (build == null) {
            return Optional.empty();
        }
        final Map<String, Object> docs = BuildRecords.docs(records.load(build));
        for (final WriteGuard.BuildDoc doc : guard.folderContents(build)) {
            if (docs.get(doc.uuid()) instanceof final Map<?, ?> entry && original.equals(entry.get(VERSION_OF))) {
                return Optional.of(doc.uuid());
            }
        }
        return Optional.empty();
    }

    private boolean inBuild(final String build, final String uuid) {
        return build != null && guard.buildOf(new DocRef(XsltDoc.TYPE, uuid)).filter(build::equals).isPresent();
    }

    private boolean readable(final String uuid) {
        return documentAccess.read(new DocRef(XsltDoc.TYPE, uuid), XsltDoc.class).isPresent();
    }

    // An XSLT's name, or "" for one that can't be read.
    private String nameOf(final String uuid) {
        return documentAccess.read(new DocRef(XsltDoc.TYPE, uuid), XsltDoc.class)
                .map(XsltDoc::getName)
                .map(NullSafe::string)
                .orElse("");
    }

    private String readXsltData(final String uuid) {
        return documentAccess.read(new DocRef(XsltDoc.TYPE, uuid), XsltDoc.class)
                .map(XsltDoc::getData)
                .map(NullSafe::string)
                .orElse("");
    }

    @SuppressWarnings("unchecked")
    private void writeXslt(final XsltDoc doc) {
        final DocumentActionHandler<XsltDoc> handler = documentAccess.handler(XsltDoc.TYPE)
                .orElseThrow(() -> new ToolRefusal("Stroom has no XSLT store"));
        handler.writeDocument(doc);
    }

    private static Map<String, Object> moduleSaid(final Module module, final boolean changed) {
        final Map<String, Object> out = new LinkedHashMap<>();
        out.put("uuid", module.uuid());
        out.put("name", module.name());
        out.put("changed", changed);
        if (!module.inBuild()) {
            out.put("promoted", true);
        }
        return out;
    }

    // One source type group a build: the group the build's scope names (a scope kept before scopes named their group
    // names none, and is not held to one).
    private static void refuseSecondGroup(final String build, final Map<String, Object> state, final String group) {
        scopedGroup(build, state)
                .filter(scoped -> !scoped.equals(group))
                .ifPresent(scoped -> {
                    throw new ToolRefusal("Build '" + build + "' makes source type group '" + scoped + "', the one "
                                          + "its scope names: one source type group a build. Build '" + group
                                          + "' in a later build, after promoting this one (record_source_types in "
                                          + "it chooses its source types). Nothing was saved.");
                });
    }

    // The group's source types: those given, else the build's scope's with those the group translates already (a group
    // named again adds the scope's to its own); each a row of the registry, and translated by no other group. A saved
    // group's own (its kept mapping's) stand for those it translates, the scope's joining them where the scope names
    // the group (otherwise, e.g., OneDrive joining the promoted Messaging group is left out where the group's kept
    // mapping names only its first two, so the sample check never reads a OneDrive record). Source types given must
    // hold every one the scope puts in the group: the sample, the XSLT and the registry all follow them.
    private List<String> sourceTypes(final String build,
                                     final Map<String, Object> state,
                                     final String group,
                                     final List<String> given,
                                     final List<String> kept) {
        final List<String> names = JsonValues.maps(state.get("rows")).stream()
                .map(row -> JsonValues.text(row.get("name")))
                .toList();
        final boolean scopeNamesGroup = scopedGroup(build, state).filter(group::equals).isPresent();
        final Set<String> scope = scopedSourceTypes(build, state)
                .or(() -> builds.scope(build).map(SourceTypeScope::names))
                .orElse(Set.of());
        final List<String> types = new ArrayList<>(NullSafe.list(given));
        if (types.isEmpty()) {
            if (NullSafe.isEmptyCollection(kept)) {
                groupRows(state, group).stream()
                        .filter(row -> SourceTypeRegistry.TRANSLATED.equals(row.get("status")))
                        .map(row -> JsonValues.text(row.get("name")))
                        .forEach(types::add);
            } else {
                types.addAll(kept);
            }
            if (NullSafe.isEmptyCollection(kept) || scopeNamesGroup) {
                names.stream()
                        .filter(scope::contains)
                        .filter(name -> !types.contains(name))
                        .forEach(types::add);
            }
        } else if (scopeNamesGroup) {
            final List<String> missing = names.stream()
                    .filter(scope::contains)
                    .filter(name -> !types.contains(name))
                    .toList();
            if (!missing.isEmpty()) {
                throw new ToolRefusal("source_types leaves out " + ToolText.list(missing) + ", which the build's "
                                      + "scope puts in group '" + group + "' (record_source_types): the group "
                                      + "translates " + ToolText.list(names.stream().filter(name -> types.contains(
                        name) || missing.contains(name)).toList()) + ". Leave source_types out to take them from "
                                      + "the scope, or give them all; to leave one out, record_source_types "
                                      + "changes the scope first. Nothing was saved.");
            }
        }
        if (types.isEmpty()) {
            throw new ToolRefusal("Give source_types: the registry's source types the group translates (the build "
                                  + "has no scope to take them from)");
        }
        final List<String> unknown = types.stream().filter(type -> !names.contains(type)).toList();
        if (!unknown.isEmpty()) {
            throw new ToolRefusal("source_types " + ToolText.list(unknown) + " are not the registry's: it has "
                                  + ToolText.list(names));
        }
        final List<String> theirs = new ArrayList<>();
        for (final Map<String, Object> row : JsonValues.maps(state.get("rows"))) {
            final String other = JsonValues.text(row.get("group"));
            if (types.contains(JsonValues.text(row.get("name")))
                && SourceTypeRegistry.TRANSLATED.equals(row.get("status")) && !other.isEmpty()
                && !other.equals(group)) {
                theirs.add("'" + row.get("name") + "' (group '" + other + "')");
            }
        }
        if (!theirs.isEmpty()) {
            throw new ToolRefusal("Source type(s) " + String.join(", ", theirs) + " are translated by another group "
                                  + "already: a source type belongs to one group. Leave them out of source_types, or "
                                  + "change that group first. Nothing was saved.");
        }
        return List.copyOf(new LinkedHashSet<>(types));
    }

    // The group's System Name: its source types' own where they all have the same, else the mapping's (a value). The
    // mapping's alone where the user gave the build its System/Name (their answer is the one written, never a registry
    // row's).
    private static String systemName(final Map<String, Object> state,
                                     final List<String> types,
                                     final TranslationMapping given,
                                     final boolean givenByUser) {
        final Set<String> named = new HashSet<>();
        JsonValues.maps(state.get("rows")).stream()
                .filter(row -> types.contains(JsonValues.text(row.get("name"))))
                .map(row -> row.get("system_name"))
                .filter(Objects::nonNull)
                .map(JsonValues::text)
                .filter(name -> !name.isBlank())
                .forEach(named::add);
        // As it goes into the Event: no control characters.
        if (named.size() == 1 && !givenByUser) {
            return HeldText.clean(named.iterator().next());
        }
        return given.common().stream()
                .filter(entry -> SYSTEM_NAME.equals(entry.strippedPath()) && entry.value() != null)
                .map(FieldMapping::value)
                .filter(name -> !name.strip().startsWith("TODO"))
                .findFirst()
                .map(HeldText::clean)
                .orElse(null);
    }

    // The first group of a feed: the common module made from the mapping's common entries for its parts that read
    // the record's own fields or constants, and the mapping's shared calls; the rest stays the group's.
    private static Split firstSplit(final TranslationMapping given,
                                    final Map<String, Object> state,
                                    final String feed,
                                    final String naming,
                                    final String helpersHref,
                                    final String feedGenerator,
                                    final FeedSystem feedSystem) {
        final Set<String> moving = new LinkedHashSet<>();
        for (final String root : SourceTypeModule.PART_ROOTS) {
            final List<FieldMapping> entries = given.common().stream()
                    .filter(entry -> root.equals(SourceTypeModule.partOf(entry.strippedPath())))
                    .toList();
            // A System/Name read per record (each source type's own) is the group's: the feed's common module, which
            // every group imports, holds no group's names (otherwise a later group gets no System/Name).
            if (!entries.isEmpty() && entries.stream().allMatch(entry -> recordLevel(entry, given))
                && entries.stream().noneMatch(SourceTypeGroups::nameReadPerRecord)) {
                moving.add(root);
            }
        }
        // A Generator naming the group's source types is the group's own: the feed's common module writes the feed's.
        final List<String> named = moving.contains(GENERATOR)
                ? generatorNames(given, state, feed)
                : List.of();
        // The placeholder is no Generator at all: never the module's value unasked, nor the group's own (otherwise a
        // redraft's placeholder can be saved over the feed's Generator).
        final boolean placeholder = moving.contains(GENERATOR) && FeedGenerators.isPlaceholder(generatorValue(given));
        final List<Map<String, Object>> commonEntries = new ArrayList<>();
        final List<FieldMapping> kept = new ArrayList<>();
        for (final FieldMapping entry : given.common()) {
            final String part = SourceTypeModule.partOf(entry.strippedPath());
            if (GENERATOR.equals(part) && placeholder) {
                continue;
            }
            if (moving.contains(part) && !(GENERATOR.equals(part) && !named.isEmpty())) {
                commonEntries.add(new LinkedHashMap<>(entry.toJson(DumpMode.COMPACT)));
            } else {
                kept.add(entry);
            }
        }
        final List<String> notes = new ArrayList<>();
        String generatorAsk = null;
        if (placeholder) {
            final Map<String, Object> shared = new LinkedHashMap<>();
            shared.put("path", GENERATOR);
            shared.put("value", NullSafe.nonBlankStringElse(feedGenerator, FeedGenerators.PLACEHOLDER));
            commonEntries.add(shared);
            if (feedGenerator == null) {
                generatorAsk = proposedGenerator(state, feed);
                notes.add(placeholderNote(generatorAsk));
            } else {
                notes.add(GENERATOR + ": the mapping's is the placeholder; the feed's common module writes the "
                          + "feed's own, '" + feedGenerator + "', for every group that writes none of its own");
            }
        } else if (!named.isEmpty()) {
            final String own = generatorValue(given);
            final Map<String, Object> shared = new LinkedHashMap<>();
            shared.put("path", GENERATOR);
            shared.put("value", NullSafe.nonBlankStringElse(feedGenerator, FeedGenerators.PLACEHOLDER));
            commonEntries.add(shared);
            if (feedGenerator == null) {
                generatorAsk = FeedGenerators.withoutSourceTypes(own, FeedGenerators.sourceTypeNames(state), feed,
                        proposedGenerator(state, feed));
                notes.add(generatorNote(own, named, generatorAsk));
            } else {
                notes.add(GENERATOR + ": this group writes its own ('" + own + "', naming " + ToolText.list(named)
                          + "); the feed's common module writes the feed's, '" + feedGenerator + "', for every "
                          + "group that writes none of its own");
            }
        } else if (moving.contains(GENERATOR) && generatorValue(given) != null) {
            // A value naming no source type is a proposal for the feed's own until the user gives it (otherwise the
            // agent's own value can be saved as the feed's, then asked in prose): asked once; without forms the module
            // writes it meanwhile, and the result says to confirm it.
            final String own = generatorValue(given);
            if (feedGenerator == null) {
                generatorAsk = own;
                notes.add(unconfirmedNote(own, "this mapping's"));
            } else if (!own.equals(feedGenerator)) {
                replaceValue(commonEntries, GENERATOR, feedGenerator);
                notes.add(GENERATOR + ": the feed's own, '" + feedGenerator + "', in the feed's common module in "
                          + "place of the mapping's '" + own + "'");
            }
        }
        if (moving.contains("EventSource/System")) {
            // The feed's shared decisions: its Environment, and its System Name by default.
            replaceValue(commonEntries, ENVIRONMENT, feedSystem.environment());
            replaceValue(commonEntries, SYSTEM_NAME, feedSystem.systemName());
        } else if (kept.stream().anyMatch(SourceTypeGroups::nameReadPerRecord)) {
            // The group's own System, its names read per record: the feed's Environment all the same.
            final List<Map<String, Object>> own = new ArrayList<>();
            kept.forEach(entry -> own.add(new LinkedHashMap<>(entry.toJson(DumpMode.COMPACT))));
            replaceValue(own, ENVIRONMENT, feedSystem.environment());
            kept.clear();
            own.forEach(entry -> kept.add(FieldMapping.fromJson(entry)));
        }
        final Map<String, Object> json = new LinkedHashMap<>(given.toJson(DumpMode.COMPACT));
        for (final String key : List.of("pairs", "extract", "json_fields", "xml_fields", "for_each", "drop_when",
                "ignored_fields", "unmatched", "log_unmapped_fields", "imports", "functions", "module")) {
            json.remove(key);
        }
        if (!"json".equals(json.get("input"))) {
            // Its wrappers are keys of the JSON json_fields held, no longer read here.
            json.remove(DataNaming.WRAPPER_FIELDS);
        }
        json.put("common", commonEntries);
        json.put("events", List.of(Map.of("name", COMMON_RULE)));
        final Map<String, Object> module = new LinkedHashMap<>();
        module.put("kind", SourceTypeModule.COMMON);
        module.put("name", feed);
        module.put("mode", XsltNames.styleName(feed + "-common", naming));
        module.put("helpers", helpersHref);
        json.put("module", module);
        final TranslationMapping common = TranslationMapping.parse(json);
        if (!moving.isEmpty() || !given.shared().isEmpty()) {
            notes.add("The feed's common module '" + commonName(feed) + "' is made from this mapping's "
                      + ToolText.list(new ArrayList<>(moving)) + (given.shared().isEmpty()
                    ? ""
                    : " and its shared calls") + ": every group of the feed calls them, and a rule mapping one of "
                      + "those elements itself writes its own");
        }
        return new Split(common, given.withCommonAndShared(kept, List.of()), notes, true, generatorAsk, List.of());
    }

    // The source types (by the registry's names for them) the mapping's Generator value names; none for one naming
    // none, or a Generator read from the records.
    private static List<String> generatorNames(final TranslationMapping given,
                                               final Map<String, Object> state,
                                               final String feed) {
        return FeedGenerators.named(generatorValue(given), FeedGenerators.sourceTypeNames(state), feed);
    }

    // The mapping's Generator value, or null for none (or one read from the records).
    private static String generatorValue(final TranslationMapping mapping) {
        return mapping.common().stream()
                .filter(entry -> GENERATOR.equals(entry.strippedPath()) && entry.value() != null)
                .map(FieldMapping::value)
                .findFirst()
                .orElse(null);
    }

    // What is said where the feed's own Generator isn't known: the group writes its own, the common module the
    // placeholder until the user gives the feed's.
    private static String generatorNote(final String own, final List<String> named, final String proposed) {
        return GENERATOR + ": this group writes its own ('" + own + "', naming " + ToolText.list(named) + "); the "
               + "feed's common module, called by every group that writes none of its own, needs the feed's own "
               + "Generator, naming no source type, and says '" + FeedGenerators.PLACEHOLDER + "' until it is "
               + "given. Ask the user for it (propose '" + proposed + "') and call again with "
               + BuildTranslationXsltTool.FEED_GENERATOR_ARG + "=<their answer>: it is kept with the feed's registry "
               + "for its later builds.";
    }

    // What the notes propose for the feed's Generator where the mapping gives none to start from: the feed's System
    // Name, never the feed's name, unless there is no System Name.
    private static String proposedGenerator(final Map<String, Object> state, final String feed) {
        return NullSafe.nonBlankStringElse(HeldText.clean(JsonValues.text(state.get("system_name"))), feed);
    }

    // What is said where a Generator the user hasn't given would be the feed's.
    private static String unconfirmedNote(final String value, final String whose) {
        return GENERATOR + ": " + whose + " '" + value + "' is not one the user gave, and the feed's common module "
               + "writes it for every group: the feed's own Generator is the user's to confirm. Ask them (propose '"
               + value + "') and call again with " + BuildTranslationXsltTool.FEED_GENERATOR_ARG + "=<their "
               + "answer>: it is kept with the feed's registry for its later builds.";
    }

    // What is said where the mapping's Generator is the placeholder and the feed's own isn't known: the common
    // module says the placeholder until the user gives the feed's.
    private static String placeholderNote(final String proposed) {
        return GENERATOR + ": the mapping's is the placeholder '" + FeedGenerators.PLACEHOLDER + "', no Generator. "
               + "The feed's common module, called by every group that writes none of its own, needs the feed's own "
               + "Generator, naming no source type, and says the placeholder until it is given. Ask the user for it "
               + "(propose '" + proposed + "') and call again with " + BuildTranslationXsltTool.FEED_GENERATOR_ARG
               + "=<their answer>: it is kept with the feed's registry for its later builds.";
    }

    // The group's entries the build's common module writes the same way left to it; different ones are the group's.
    // The group's shared calls the module lacks are added to it: a group imports only the common module, which
    // imports the site's libraries, so none is imported twice in the group's stylesheet.
    private static Split leftToCommon(final TranslationMapping given,
                                      final TranslationMapping kept,
                                      final String helpersHref,
                                      final String commonSaid,
                                      final Map<String, Object> state,
                                      final String feed,
                                      final String feedGenerator,
                                      final boolean generatorEdited,
                                      final ModuleAnswers answers,
                                      final List<EventSourceForm.Required> required) {
        final List<String> notes = new ArrayList<>();
        // What the module writes once the user's EventSource answers for its placeholders are written in (a header
        // answer for an element only the module writes is the module's, never a refusal).
        final List<String> moduleWrites = new ArrayList<>();
        final TranslationMapping answered = withAnswers(kept, answers.answers(), required, feedGenerator, commonSaid,
                moduleWrites, notes);
        // The common module's Generator a placeholder (the feed's own not given when it was made): the feed's own
        // replaces it once given, the one change to it a group makes (no group relies on a placeholder). Else asked,
        // the group's own proposing it. A value the user never gave (none kept with the registry, none edited into the
        // module by hand) is asked too, proposed, and replaced by their answer.
        final String moduleValue = generatorValue(answered);
        final boolean placeholder = FeedGenerators.isPlaceholder(moduleValue);
        final boolean unconfirmed = moduleValue != null && !placeholder && FeedGenerators.kept(state) == null
                                    && !generatorEdited;
        final TranslationMapping generated = (placeholder || unconfirmed) && feedGenerator != null
                                             && !feedGenerator.equals(moduleValue)
                ? withGenerator(answered, feedGenerator)
                : answered;
        final boolean generatorGiven = generated != answered;
        // The fallbacks the user gave for elements stepping found empty, as the module's entries would hold them: a
        // group entry the same as one of them is left to the module too.
        final TranslationMapping filled = withFallbacks(generated, answers.fallbacks());
        String generatorAsk = null;
        if (generatorGiven) {
            notes.add(GENERATOR + ": the feed's own, '" + feedGenerator + "', replaces " + (placeholder
                    ? "the placeholder"
                    : "'" + moduleValue + "', which the user hadn't given,") + " in the feed's common module "
                      + commonSaid);
        } else if (placeholder) {
            final String own = generatorValue(given);
            generatorAsk = FeedGenerators.isPlaceholder(own)
                    ? proposedGenerator(state, feed)
                    : FeedGenerators.withoutSourceTypes(own, FeedGenerators.sourceTypeNames(state), feed,
                            proposedGenerator(state, feed));
            notes.add("The feed's common module " + commonSaid + " says '" + FeedGenerators.PLACEHOLDER + "' as its "
                      + "Generator: ask the user for the feed's own, naming no source type (propose '"
                      + generatorAsk + "'), and call again with " + BuildTranslationXsltTool.FEED_GENERATOR_ARG
                      + "=<their answer>");
        } else if (unconfirmed && feedGenerator == null) {
            generatorAsk = moduleValue;
            notes.add(unconfirmedNote(moduleValue, "the feed's common module " + commonSaid + " says"));
        }
        final List<FieldMapping> own = new ArrayList<>(given.common());
        for (final SourceTypeModule.CommonPart part : SourceTypeModule.commonParts(generated)) {
            final List<FieldMapping> theirs = given.common().stream()
                    .filter(entry -> part.at().equals(SourceTypeModule.partOf(entry.strippedPath())))
                    .toList();
            if (theirs.isEmpty()) {
                continue;
            }
            final String theirValue = generatorValue(given);
            if (GENERATOR.equals(part.at()) && (FeedGenerators.isPlaceholder(theirValue)
                                                || generatorGiven && Objects.equals(theirValue, moduleValue))) {
                // The group's placeholder is no Generator of its own, nor the module's value the user's answer
                // replaced: the module's part is called (otherwise a redraft's placeholder can be saved as the group's
                // override of the feed's Generator).
                own.removeAll(theirs);
                continue;
            }
            final List<FieldMapping> commons = generated.common().stream()
                    .filter(entry -> part.at().equals(SourceTypeModule.partOf(entry.strippedPath())))
                    .toList();
            final List<FieldMapping> filledCommons = filled.common().stream()
                    .filter(entry -> part.at().equals(SourceTypeModule.partOf(entry.strippedPath())))
                    .toList();
            if (theirs.stream().anyMatch(SourceTypeGroups::nameReadPerRecord)
                || commons.stream().anyMatch(SourceTypeGroups::nameReadPerRecord)) {
                // Names read per record are a group's own: its System is written by itself, the common module's part (a
                // name passed to it, or one written before) not called for it. The module's other entries of the part
                // (its Environment) are written by the group too (otherwise a group's one name changed to one per
                // source type loses the module's Environment, and is refused for it).
                final Set<String> givenPaths = theirs.stream()
                        .map(FieldMapping::strippedPath)
                        .collect(Collectors.toSet());
                filledCommons.stream()
                        .filter(entry -> !SYSTEM_NAME.equals(entry.strippedPath()))
                        .filter(entry -> !givenPaths.contains(entry.strippedPath()))
                        .forEach(own::add);
                notes.add(part.at() + ": this group writes its own, its System/Name read record by record (each "
                          + "source type's own), so the common module's part isn't called for it");
                continue;
            }
            if (compared(theirs).equals(compared(commons)) || compared(theirs).equals(compared(filledCommons))) {
                own.removeAll(theirs);
            } else {
                notes.add(part.at() + ": this group writes its own (its mapping's differs from the feed's common "
                          + "module's), so the common module's part isn't called for it");
            }
        }
        final TranslationMapping common = fallbacksWhereCalled(generated, filled, own, commonSaid, moduleWrites,
                notes);
        final boolean changed = generatorGiven || !moduleWrites.isEmpty();
        final List<SharedTemplate> added = given.shared().stream()
                .filter(use -> common.shared().stream().noneMatch(theirs -> theirs.template().equals(use.template())
                                                                           && theirs.at().equals(use.at())))
                .toList();
        if (added.isEmpty()) {
            return new Split(common, given.withCommonAndShared(own, List.of()), notes, changed, generatorAsk,
                    List.copyOf(moduleWrites));
        }
        final List<SharedTemplate> shared = new ArrayList<>(common.shared());
        shared.addAll(added);
        final TranslationMapping withCalls = common.withCommonAndShared(common.common(), shared)
                .withModule(common.module().withImports(null, helpersHref));
        notes.add("Shared call(s) " + ToolText.list(added.stream().map(SharedTemplate::template).toList())
                  + " added to the feed's common module " + commonSaid + ", which imports their libraries: a group "
                  + "imports only the common module, and calls them through it");
        return new Split(withCalls, given.withCommonAndShared(own, List.of()), notes, true, generatorAsk,
                List.copyOf(moduleWrites));
    }

    // The common module's mapping with the user's EventSource answers (kept with the build) written in place of its
    // placeholders, each said in the notes and in written: the module writes it for every group importing it. An
    // answer to a required element's row (Device's, Device/HostName) takes the place of the placeholders at any of
    // that element's children that fill it. The Generator is left to the feed's own where the user gave one (written
    // as it always was).
    private static TranslationMapping withAnswers(final TranslationMapping module,
                                                  final Map<String, EventSourceForm.Answer> answers,
                                                  final List<EventSourceForm.Required> required,
                                                  final String feedGenerator,
                                                  final String commonSaid,
                                                  final List<String> written,
                                                  final List<String> notes) {
        if (answers.isEmpty()) {
            return module;
        }
        final Map<String, Object> json = JsonValues.deepCopy(module.toJson(DumpMode.COMPACT));
        final List<Map<String, Object>> entries = new ArrayList<>(JsonValues.maps(json.get("common")));
        final Map<String, EventSourceForm.Answer> placed = new LinkedHashMap<>();
        answers.forEach((element, answer) -> {
            if (EventSourceForm.GENERATOR.equals(element) && feedGenerator != null) {
                return;
            }
            final EventSourceForm.Required one = required.stream()
                    .filter(each -> each.row().equals(element))
                    .findFirst()
                    .orElse(new EventSourceForm.Required(element, element, List.of()));
            final boolean removed = entries.removeIf(entry -> {
                final String at = EventSourceForm.element(JsonValues.text(entry.get("path")));
                return (at.equals(one.element()) || EventSourceForm.isChild(one, at))
                       && (EventSourceForm.isPlaceholder(entry.get("value"))
                           || EventSourceForm.isPlaceholder(entry.get("default")));
            });
            if (removed) {
                placed.put(element, answer);
            }
        });
        if (placed.isEmpty()) {
            return module;
        }
        json.put("common", entries);
        EventSourceForm.apply(json, placed);
        placed.forEach((element, answer) -> {
            written.add("EventSource/" + element + " answer (" + answer.said() + ")");
            notes.add("EventSource/" + element + ": the user's answer (" + answer.said() + ") replaces the "
                      + "placeholder in the feed's common module " + commonSaid + ": every group importing that "
                      + "module writes it");
        });
        return TranslationMapping.parse(json);
    }

    // The common module's mapping with each fallback the user gave (kept with the build) as the default of its
    // entries at the element that have none; the same mapping where none applies.
    private static TranslationMapping withFallbacks(final TranslationMapping module,
                                                    final Map<String, String> fallbacks) {
        if (fallbacks.isEmpty()) {
            return module;
        }
        final Map<String, Object> json = JsonValues.deepCopy(module.toJson(DumpMode.COMPACT));
        return EventSourceForm.applyFallbacks(json, fallbacks)
                ? TranslationMapping.parse(json)
                : module;
    }

    // The common module's mapping with the fallbacks (filled) in the parts the group leaves to it, each said in the
    // notes and in written (a fallback for an element the module writes is the module's, else it is written nowhere). A
    // part the group writes itself isn't the module's for it: its fallback is its own entry's default.
    private static TranslationMapping fallbacksWhereCalled(final TranslationMapping module,
                                                           final TranslationMapping filled,
                                                           final List<FieldMapping> own,
                                                           final String commonSaid,
                                                           final List<String> written,
                                                           final List<String> notes) {
        if (filled == module) {
            return module;
        }
        final Set<String> ownParts = own.stream()
                .map(entry -> SourceTypeModule.partOf(entry.strippedPath()))
                .filter(Objects::nonNull)
                .collect(Collectors.toSet());
        final List<FieldMapping> before = module.common();
        final List<FieldMapping> after = filled.common();
        final List<FieldMapping> entries = new ArrayList<>();
        boolean changed = false;
        for (int i = 0; i < before.size(); i++) {
            final FieldMapping entry = before.get(i);
            final FieldMapping withDefault = after.get(i);
            if (ownParts.contains(SourceTypeModule.partOf(entry.strippedPath()))
                || entry.toJson(DumpMode.COMPACT).equals(withDefault.toJson(DumpMode.COMPACT))) {
                entries.add(entry);
                continue;
            }
            entries.add(withDefault);
            changed = true;
            final String path = "EventSource/" + EventSourceForm.element(withDefault.strippedPath());
            written.add(path + " fallback '" + withDefault.defaultValue() + "'");
            notes.add(path + ": the user's fallback '" + withDefault.defaultValue() + "', written where the records "
                      + "give none, is its entry's default in the feed's common module " + commonSaid + ": every "
                      + "group importing that module writes it");
        }
        return changed
                ? module.withCommonAndShared(entries, module.shared())
                : module;
    }

    // The common module's mapping with its Generator the value given.
    private static TranslationMapping withGenerator(final TranslationMapping common, final String value) {
        final List<FieldMapping> entries = new ArrayList<>();
        for (final FieldMapping entry : common.common()) {
            if (GENERATOR.equals(entry.strippedPath()) && entry.value() != null) {
                final Map<String, Object> json = new LinkedHashMap<>();
                json.put("path", GENERATOR);
                json.put("value", value);
                entries.add(FieldMapping.fromJson(json));
            } else {
                entries.add(entry);
            }
        }
        return common.withCommonAndShared(entries, common.shared());
    }

    // Entries compared as JSON, in any order, the System Name and Environment aside: each group passes its own name,
    // and the Environment is the feed's.
    private static Set<String> compared(final List<FieldMapping> entries) {
        final Set<String> out = new HashSet<>();
        entries.stream()
                .filter(entry -> !SYSTEM_NAME.equals(entry.strippedPath()) && !ENVIRONMENT.equals(entry.strippedPath()))
                .forEach(entry -> out.add(ToolJson.dumps(entry.toJson(DumpMode.COMPACT))));
        return out;
    }

    // An entry reading only the record's own fields, or a constant: one the common module can write for every group.
    private static boolean recordLevel(final FieldMapping entry, final TranslationMapping mapping) {
        if (readsMeta(entry) && entry.field() == null) {
            // A stream meta header, read per part: the feed's answer, as a constant is.
            return !entry.isGroup() && !entry.repeat() && entry.lookup() == null;
        }
        if (entry.isGroup() || entry.repeat() || entry.lookup() != null || entry.xpath() != null
            || entry.anyOf() != null || entry.join() != null || NullSafe.isNonBlankString(entry.dictionary())) {
            return false;
        }
        if (entry.value() != null) {
            return true;
        }
        final String field = entry.field();
        if (field == null) {
            return false;
        }
        final Set<String> derived = new HashSet<>();
        mapping.extract().forEach(extraction -> derived.addAll(extraction.names()));
        final List<String> held = new ArrayList<>(mapping.jsonFields());
        held.addAll(mapping.xmlFields());
        return !derived.contains(field) && held.stream().noneMatch(name -> field.equals(name)
                                                                          || field.startsWith(name + ".")
                                                                          || field.startsWith(name + "/"));
    }

    // Each source type field value's System/Name, where the group's mapping writes the Name from that field by a map
    // (each source type's own); none otherwise.
    private static Map<String, String> systemNamesByValue(final TranslationMapping mapping, final String field) {
        if (mapping == null || field == null) {
            return Map.of();
        }
        return mapping.common().stream()
                .filter(entry -> SYSTEM_NAME.equals(entry.strippedPath()) && field.equals(entry.field())
                                 && entry.map() != null)
                .findFirst()
                .<Map<String, String>>map(FieldMapping::map)
                .orElse(Map.of());
    }

    // An EventSource/System/Name entry that is no one name: read from the record (e.g. each source type's own, a
    // field and its map).
    private static boolean nameReadPerRecord(final FieldMapping entry) {
        return SYSTEM_NAME.equals(entry.strippedPath()) && entry.value() == null
               && !(readsMeta(entry) && entry.field() == null);
    }

    // Whether the entry reads a stream meta header: `meta` (an xpath `stroom:meta('Key')` once read), or a field
    // with `meta_fallback`.
    private static boolean readsMeta(final FieldMapping entry) {
        return entry.xpath() != null && META_READ.matcher(entry.xpath().strip()).matches()
               || NullSafe.hasItems(entry.metaFallback());
    }

    private static void replaceValue(final List<Map<String, Object>> entries, final String path, final String value) {
        if (value == null || value.isBlank()) {
            return;
        }
        for (final Map<String, Object> entry : entries) {
            if (path.equals(ToolText.strip(JsonValues.text(entry.get("path")), "/"))
                || ("Event/" + path).equals(JsonValues.text(entry.get("path")))) {
                if (entry.get("meta") != null || entry.get("meta_fallback") != null
                    || META_READ.matcher(JsonValues.text(entry.get("xpath")).strip()).matches()) {
                    // A header the user accepted for the element: the feed's value is only its fallback.
                    entry.put("default", value);
                    return;
                }
                entry.keySet().retainAll(Set.of("path"));
                entry.put("value", value);
                return;
            }
        }
        final Map<String, Object> added = new LinkedHashMap<>();
        added.put("path", path);
        added.put("value", value);
        entries.add(added);
    }

    // The feed's common module's mapping, kept with it.
    private TranslationMapping keptCommon(final Module doc) {
        final XsltDoc xslt = documentAccess.read(new DocRef(XsltDoc.TYPE, doc.uuid(), doc.name()), XsltDoc.class)
                .orElseThrow(() -> new ToolRefusal("The feed's common module '" + doc.name() + "' can't be read"));
        final Object mapping = KeptMapping.readMapping(xslt.getDescription())
                .map(kept -> kept.payload().get("mapping"))
                .orElseThrow(() -> new ToolRefusal("The feed's common module '" + doc.name() + "' keeps no mapping: "
                                                   + "it can't be read to call its parts"));
        final TranslationMapping common = TranslationMapping.parse(mapping);
        if (common.module() == null || !common.module().isCommon()) {
            throw new ToolRefusal("'" + doc.name() + "' is not a feed's common module");
        }
        return common;
    }

    // What the group writes, as one translation reads: the common module's entries for the parts the group leaves to
    // it (with its System Name), and its shared calls, with the group's own.
    private static TranslationMapping effective(final TranslationMapping group,
                                                final TranslationMapping common,
                                                final String systemName,
                                                final String field) {
        final List<FieldMapping> entries = new ArrayList<>();
        for (final FieldMapping entry : common.common()) {
            final String part = SourceTypeModule.partOf(entry.strippedPath());
            final boolean own = group.common().stream()
                    .anyMatch(theirs -> Objects.equals(part, SourceTypeModule.partOf(theirs.strippedPath())));
            if (own) {
                continue;
            }
            if (SYSTEM_NAME.equals(entry.strippedPath()) && systemName != null) {
                final Map<String, Object> json = new LinkedHashMap<>(entry.toJson(DumpMode.WITHOUT_NONE));
                json.keySet().retainAll(Set.of("path"));
                json.put("value", systemName);
                entries.add(FieldMapping.fromJson(json));
            } else {
                entries.add(entry);
            }
        }
        entries.addAll(group.common());
        final List<SharedTemplate> shared = new ArrayList<>(common.shared());
        shared.addAll(group.shared());
        final TranslationMapping effective = group.withCommonAndShared(entries, shared).withModule(null);
        if (field == null || field.isBlank() || SourceTypeMeta.isMeta(field)) {
            // None, or a part's meta attribute: no field of the records.
            return effective;
        }
        // The source type field is read to tell the group's records from the rest, not a field the group leaves
        // unread. A field holding the record's data, read into for its source type (a reading's held field), is the
        // group's rules' to read like any other.
        final SourceTypeReading reading = SourceTypeReading.cached(field);
        final List<String> read = reading == null
                ? List.of(field)
                : reading.paths().stream()
                        .filter(path -> path.held().isEmpty())
                        .map(SourceTypeReading.Path::field)
                        .toList();
        if (read.isEmpty()) {
            return effective;
        }
        final Map<String, Object> json = new LinkedHashMap<>(effective.toJson(DumpMode.COMPACT));
        final Set<String> ignored = new LinkedHashSet<>(effective.ignoredFields());
        read.forEach(each -> ignored.add(ToolText.split(ToolText.split(each, ".").getFirst(), "/").getFirst()));
        json.put("ignored_fields", new ArrayList<>(ignored));
        return TranslationMapping.parse(json);
    }

    // The build's XSLT of that name.
    private WriteGuard.BuildDoc xsltInBuild(final String build, final String name) {
        return guard.folderContents(build).stream()
                .filter(doc -> XsltDoc.TYPE.equals(doc.type()) && name.equals(doc.name()))
                .findFirst()
                .orElse(null);
    }


    // --------------------------------------------------------------------------------


    /// The feed of a build whose registry a group is built from.
    ///
    /// @param feed  The feed's name.
    /// @param found Its registry.
    record Registry(String feed, SourceTypeRegistries.Found found) {

    }



    /// How a group is built.
    ///
    /// @param feed         The feed.
    /// @param group        The group's name.
    /// @param mode         Its mode.
    /// @param sourceTypes  Its source types.
    /// @param field        The source type field.
    /// @param systemName   Its System Name, or null for the common module's default.
    /// @param registry     The feed's registry.
    /// @param helpersDoc   The feed's helpers module (the build's, or promoted), or null.
    /// @param commonDoc    The feed's common module (the build's, or promoted), or null.
    /// @param common       The common module's mapping.
    /// @param commonChanged True when the build's or promoted common module is saved again (a shared call of the
    ///                     group's added to it).
    /// @param groupMapping The group's mapping (its module importing the modules as they are now).
    /// @param effective    What the group writes, as one translation's mapping: for the sample check and the docs.
    /// @param notes        What was left to the common module, or kept the group's own.
    /// @param unsaved      The code of the modules not saved yet, by the href importing them.
    /// @param problems     What stops the common module made now being generated.
    /// @param generator    The feed's own Generator: proposed to the user where the common module needs it, and
    ///                     given by the user now.
    /// @param moduleEdits  The feed's modules' edits made by hand, those still to be asked about, and the user's
    ///                     answers ([ModuleEdits]).
    /// @param moduleWrites The user's EventSource values (answers for its placeholders, fallbacks) written into the
    ///                     common module, said as its version history says them; none for none.
    record Plan(String feed,
                String group,
                String mode,
                List<String> sourceTypes,
                String field,
                String systemName,
                Registry registry,
                Module helpersDoc,
                Module commonDoc,
                TranslationMapping common,
                boolean commonChanged,
                TranslationMapping groupMapping,
                TranslationMapping effective,
                List<String> notes,
                Map<String, String> unsaved,
                List<String> problems,
                FeedGenerator generator,
                ModuleEdits.Edits moduleEdits,
                List<String> moduleWrites) {

        /// @param mapping The group's mapping as changed since (a domain split, a placeholder left out).
        /// @return This plan with it, its module kept.
        Plan withGroupMapping(final TranslationMapping mapping) {
            final TranslationMapping withModule = mapping.module() == null
                    ? mapping.withModule(groupMapping.module())
                    : mapping;
            return new Plan(feed, group, mode, sourceTypes, field, systemName, registry, helpersDoc, commonDoc,
                    common, commonChanged, withModule, SourceTypeGroups.effective(withModule.withModule(null), common,
                    systemName, field), notes, unsaved, problems, generator, moduleEdits, moduleWrites);
        }
    }

    /// The feed's own Generator, which its common module writes for every group writing none of its own (one naming no
    /// source type).
    ///
    /// @param proposed The value proposed to the user where the common module needs it (the group's own with its
    ///                 source types' names taken out), or null where it doesn't.
    /// @param given    The value the user gave now, kept with the feed's registry once the group is saved; or null.
    record FeedGenerator(String proposed, String given) {

    }

    /// The user's EventSource values kept with a build that its group's save writes into the feed's common module,
    /// which writes them for every group importing it: an answer for an element the module holds a placeholder at, in
    /// its place; a fallback for an element whose module entry the group calls, as that entry's default.
    ///
    /// @param answers   The answers kept with the build, by element below EventSource.
    /// @param fallbacks The fallbacks kept with the build, by element below EventSource.
    record ModuleAnswers(Map<String, EventSourceForm.Answer> answers, Map<String, String> fallbacks) {

        /// None.
        static final ModuleAnswers NONE = new ModuleAnswers(Map.of(), Map.of());

        /// Fills in empty maps for null ones, keeping the order given.
        ModuleAnswers {
            answers = Collections.unmodifiableMap(new LinkedHashMap<>(NullSafe.map(answers)));
            fallbacks = Collections.unmodifiableMap(new LinkedHashMap<>(NullSafe.map(fallbacks)));
        }
    }

    /// One of the feed's modules.
    ///
    /// @param uuid    Its UUID.
    /// @param name    Its name.
    /// @param inBuild True for the build's own (made in it, or its new version of a promoted one); false for one
    ///                promoted beside the feed, which the build changes only by a new version of it.
    record Module(String uuid, String name, boolean inBuild) {

    }

    /// The feed's modules a group imports.
    ///
    /// @param helpers The helpers, or null.
    /// @param common  The common module, or null.
    record Modules(Module helpers, Module common) {

    }

    /// A constant value a group writes that names one of the feed's other source types
    /// ([#namingOtherSourceTypes]).
    ///
    /// @param path       Where it is written, e.g. `EventSource/Device/Name`.
    /// @param value      The value.
    /// @param sourceType The source type it names.
    record OtherSourceType(String path, String value, String sourceType) {

    }

    /// A registry with a promoted group's placement recovered from its pipeline ([#recoveredPlacement]).
    ///
    /// @param registry The registry, the group's rows placed.
    /// @param note     What to say of it.
    record Recovered(Registry registry, String note) {

    }

    /// Where a new group's Events go, as the user chose in the placement form.
    ///
    /// @param ownOutputFeed True for an output feed of its own; false for the feed's Events.
    record Placement(boolean ownOutputFeed) {

    }

    /// A source type group, as a pipeline runs it.
    ///
    /// @param feed  The aggregated feed.
    /// @param group The group's name.
    /// @param xslt  Its XSLT's UUID.
    /// @param rows  The registry's rows of the group.
    record GroupRun(String feed, String group, String xslt, List<Map<String, Object>> rows) {

        /// @return The feed its Events go to, where it has one of its own: its name, or "" while it is still to be
        /// made; empty for the feed's own Events.
        Optional<String> outputFeed() {
            return rows.stream()
                    .map(row -> row.get(OUTPUT_FEED))
                    .filter(Objects::nonNull)
                    .map(JsonValues::text)
                    .findFirst();
        }

        /// @return The reference data the group's lookups read, each once.
        List<Map<String, Object>> references() {
            final List<Map<String, Object>> out = new ArrayList<>();
            rows.forEach(row -> JsonValues.maps(row.get(REFERENCES)).forEach(reference -> {
                if (!out.contains(reference)) {
                    out.add(reference);
                }
            }));
            return out;
        }

        /// @return The name the group's pipeline is to be made with, while it isn't made yet: the registry's
        /// (build_translation_xslt names it when it saves the group), else [SourceTypeGroups#pipelineName]'s; empty
        /// once the registry names a pipeline made (or promoted) for the group, whose next version is named for
        /// its version.
        Optional<String> pipelineToMake() {
            final Map<String, Object> pipeline = pipeline();
            if (pipeline.get("uuid") != null || pipeline.get(NEW_VERSION) != null) {
                return Optional.empty();
            }
            return Optional.of(NullSafe.nonBlankStringElse(JsonValues.text(pipeline.get("name")),
                    SourceTypeGroups.pipelineName(feed, group)));
        }

        /// @return The pipeline the registry names for the group (`name`, `uuid` once made), or empty.
        Map<String, Object> pipeline() {
            return rows.stream()
                    .map(row -> JsonValues.mapOrEmpty(row.get(PIPELINE)))
                    .filter(pipeline -> !pipeline.isEmpty())
                    .findFirst()
                    .orElse(Map.of());
        }
    }

    /// The group's mapping importing the saved modules.
    ///
    /// @param group       The group's mapping.
    /// @param helpersHref The helpers module's href.
    /// @param saved       What was saved: `helpers` and `common`.
    record Imports(TranslationMapping group, String helpersHref, Map<String, Object> saved) {

    }

    /// The parts of a feed's common module a draft of one of its groups starts from ([#commonSeeds]).
    ///
    /// @param feed      The aggregated feed.
    /// @param generator The module's Generator entries (else the feed's own, kept with its registry), or none.
    /// @param device    The module's Device entries, or none.
    record CommonSeeds(String feed, List<Map<String, Object>> generator, List<Map<String, Object>> device) {

    }


    /// An aggregated feed's EventSource answers ([#feedEventSource]).
    ///
    /// @param feed        The feed.
    /// @param answers     Each element's answer text, as its registry keeps it.
    /// @param generator   The feed's own Generator the user gave, or null.
    /// @param systemName  The feed's System Name, blank where it has none.
    /// @param environment The feed's Environment, blank where it has none.
    record FeedEventSource(String feed,
                           Map<String, Object> answers,
                           String generator,
                           String systemName,
                           String environment) {

        /// The feed's EventSource values a group's draft (or save) takes as settled, not asked again: the answers its
        /// registry keeps, and its Environment and System Name where it keeps no answer for them (a registry written
        /// before they were asked in the draft's form holds them alone). The build's own System/Name or Environment,
        /// where other than the feed's, wins over it; a group whose System/Name is its own (one name or each source
        /// type's, in the group name row) takes no System/Name from the feed.
        ///
        /// @param given      Each element's value the build has as the user gave it; only System/Name and
        ///                   Environment are read.
        /// @param groupNamed True where the group's System/Name is its own to ask or give.
        /// @return Each element's answer, settled.
        Map<String, EventSourceForm.Answer> settled(final Map<String, String> given, final boolean groupNamed) {
            final Map<String, EventSourceForm.Answer> out = new LinkedHashMap<>(EventSourceForm.kept(answers));
            settle(out, EventSourceForm.ENVIRONMENT, environment);
            settle(out, EventSourceForm.SYSTEM_NAME, systemName);
            for (final String element : List.of(EventSourceForm.ENVIRONMENT, EventSourceForm.SYSTEM_NAME)) {
                // The feed's own kept where the build's is the same: a System/Name given (the agent's word) is then
                // settled as the feed's, not asked again.
                if (NullSafe.isNonBlankString(given.get(element))
                    && !EventSourceForm.isValue(out.get(element), given.get(element))) {
                    out.remove(element);
                }
            }
            if (groupNamed) {
                out.remove(EventSourceForm.SYSTEM_NAME);
            }
            return out;
        }

        // The registry's own value for an element where no answer is kept for it: a fixed value (none for a
        // placeholder, or each source type's names).
        private static void settle(final Map<String, EventSourceForm.Answer> answers,
                                   final String element,
                                   final String value) {
            if (NullSafe.isBlankString(value) || EventSourceForm.isPlaceholder(value) || value.startsWith("{")) {
                return;
            }
            answers.putIfAbsent(element, new EventSourceForm.Answer(null, null, value));
        }
    }

    // The feed's Environment and System Name a first group's save writes into the common module, each null to leave
    // the mapping's (the user's answer).
    private record FeedSystem(String environment, String systemName) {

    }

    // generatorAsk: the feed's own Generator proposed to the user, where the common module needs it; else null.
    // moduleWrites: the user's EventSource values written into the common module, as its version history says them.
    private record Split(TranslationMapping common,
                         TranslationMapping group,
                         List<String> notes,
                         boolean commonChanged,
                         String generatorAsk,
                         List<String> moduleWrites) {

    }
}

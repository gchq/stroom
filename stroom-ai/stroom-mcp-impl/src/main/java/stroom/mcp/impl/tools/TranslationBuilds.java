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
import stroom.ai.impl.tools.ToolCallContext;
import stroom.ai.impl.tools.ToolRefusal;
import stroom.ai.impl.tools.documents.DocumentAccess;
import stroom.ai.impl.tools.documents.KeptMapping;
import stroom.ai.impl.tools.draft.SourceNotes;
import stroom.ai.impl.tools.generation.DumpMode;
import stroom.ai.impl.tools.generation.EventRule;
import stroom.ai.impl.tools.generation.Extraction;
import stroom.ai.impl.tools.generation.FieldMapping;
import stroom.ai.impl.tools.generation.TranslationMapping;
import stroom.ai.impl.tools.generation.XsltGenerator;
import stroom.ai.impl.tools.sample.SourceTypeMeta;
import stroom.ai.impl.tools.sample.SourceTypeProfiles;
import stroom.ai.impl.tools.sample.SourceTypeScope;
import stroom.ai.impl.tools.sample.SurveyDoc;
import stroom.ai.impl.tools.sample.TimePatterns;
import stroom.ai.impl.tools.sample.ToolJson;
import stroom.ai.impl.tools.streams.StreamReader;
import stroom.ai.impl.tools.time.ToolTimeZone;
import stroom.ai.impl.tools.time.UserTimeZones;
import stroom.ai.impl.tools.validation.EventSchema;
import stroom.ai.impl.tools.validation.XsltCompileCheck;
import stroom.docref.DocRef;
import stroom.docstore.api.DocumentActionHandler;
import stroom.documentation.shared.DocumentationDoc;
import stroom.pipeline.shared.TextConverterDoc;
import stroom.pipeline.shared.TextConverterDoc.TextConverterType;
import stroom.pipeline.shared.XsltDoc;
import stroom.util.logging.LambdaLogger;
import stroom.util.logging.LambdaLoggerFactory;
import stroom.util.logging.LogUtil;
import stroom.util.shared.NullSafe;

import jakarta.inject.Inject;

import java.time.Instant;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.TreeSet;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/// What build_translation_xslt and draft_translation_mapping share: the mapping a change starts from, the XSLT
/// generated and compiled, and what the sample and the user's documentation say of it.
class TranslationBuilds {

    private static final LambdaLogger LOGGER = LambdaLoggerFactory.getLogger(TranslationBuilds.class);

    /// The block an XSLT keeps the rules the user agreed to keep as Unknown in.
    static final String UNKNOWN_AGREED = "unknown agreed";
    // What the user chose for each field whose Ids carry a domain: split or kept.
    static final String DOMAIN_CHOSEN = "domain split chosen";
    /// What the user chose for values that stand for none, by value (see [PlaceholderChoices]).
    static final String PLACEHOLDERS_CHOSEN = "placeholders chosen";
    /// What the user agreed to of the event types they confirmed that the XSLT translates otherwise (see
    /// [ConfirmedEventTypes]).
    static final String CONFIRMED_CHANGED = "confirmed event types changed";
    /// What changes_applied_to says when changes went onto the session's draft.
    static final String ON_THE_DRAFT = "the draft draft_translation_mapping made";
    /// What a review's hint says of the changes given with the call reviewed: the mapping holds them already, so giving
    /// them again is refused (told "the same arguments plus reviewed=", an agent would otherwise resend its removals
    /// and be refused, as the mapping no longer has those entries).
    static final String CHANGES_APPLIED = " but no changes= (the mapping holds them already: given again, they are "
                                          + "refused)";
    /// How a review's hint starts in Stroom AI's chat, which shows the user show_user itself (told to show it, an agent
    /// may not, and the form after it then speaks of what was shown in the chat).
    static final String SHOW_USER_SHOWN = "The chat shows the user show_user itself, as it is: don't repeat, "
                                          + "restyle or describe it. Now, in the same turn, without waiting for a "
                                          + "reply,";
    /// How a review's hint starts for any other client, whose agent shows the user show_user.
    static final String SHOW_USER_FIRST = "Show the user show_user in the chat exactly as it is (markdown), then, in "
                                          + "the same turn, without waiting for a reply,";

    private static final Pattern META_CALL = Pattern.compile("stroom:meta\\(\\s*'([^']+)'\\s*\\)");

    private final WriteGuard guard;
    private final DocumentAccess documentAccess;
    private final TranslationDocs translationDocs;
    private final XsltCompileCheck compileCheck;
    private final StreamReader streamReader;

    /// @param guard           Finds an XSLT of the build by name.
    /// @param documentAccess  Reads and writes documents as the user.
    /// @param translationDocs Reads XSLTs, and says why a kept mapping is gone.
    /// @param compileCheck    Compiles an XSLT as Stroom compiles it.
    /// @param streamReader    Reads the sample streams' attributes.
    @Inject
    TranslationBuilds(final WriteGuard guard,
                      final DocumentAccess documentAccess,
                      final TranslationDocs translationDocs,
                      final XsltCompileCheck compileCheck,
                      final StreamReader streamReader) {
        this.guard = guard;
        this.documentAccess = documentAccess;
        this.translationDocs = translationDocs;
        this.compileCheck = compileCheck;
        this.streamReader = streamReader;
    }

    /// The mapping changes= apply to: the one last sent for the XSLT, else the one kept with it (uuid, or the
    /// build's XSLT of that name, a source type group's named for its pipeline), else the latest draft
    /// draft_translation_mapping made for the build, in this session or an earlier one of the user's (with or without
    /// a name; see [SentMappings]). Otherwise a first save from a 50 KB draft has to send it whole, which an agent
    /// can't write out in one call.
    ///
    /// @param context The call's context.
    /// @param target  The XSLT's uuid or `build/name`, or "".
    /// @param uuid    The XSLT's UUID, or null.
    /// @param build   The build, or null.
    /// @param name    The XSLT's name in the build, or null.
    /// @return The mapping, and what it was when it was the draft.
    /// @throws ToolRefusal if there is none to change.
    Base mappingToChange(final ToolCallContext context,
                         final String target,
                         final String uuid,
                         final String build,
                         final String name) {
        return base(context, target, uuid, build, name)
                .orElseThrow(() -> new ToolRefusal(noMappingToChange(target, build, name)));
    }

    // As mappingToChange, empty where there is no mapping.
    private Optional<Base> base(final ToolCallContext context,
                                final String target,
                                final String uuid,
                                final String build,
                                final String name) {
        final Optional<Map<String, Object>> sent = SentMappings.sent(context, target);
        final String sentEarlier = fromAnEarlierSession(context, target, build);
        final String savedSince = sent.flatMap(mapping -> savedSince(context, target, xsltOf(uuid, build, name),
                mapping)).orElse(null);
        if (sent.isPresent() && savedSince == null && (sentEarlier == null || canStillUse(build))) {
            return Optional.of(new Base(sent.get(), null, earlierMapping(context, uuid, build, name), sentEarlier));
        }
        if (savedSince != null) {
            return Optional.of(keptBase(xsltOf(uuid, build, name), savedSince));
        }
        String found = uuid;
        if (found == null && NullSafe.isNonBlankString(build)) {
            found = NullSafe.isNonBlankString(name)
                    ? xsltNamed(build, name).orElse(null)
                    : null;
            if (found == null) {
                // Also for a source type group's first save naming only its feeds (a draft too large for a client
                // outside Stroom, where changes= alone would be refused).
                final Optional<Map<String, Object>> buildDraft = SentMappings.sent(context,
                        SentMappings.DRAFT + build);
                final String draftedEarlier = fromAnEarlierSession(context, SentMappings.DRAFT + build, build);
                if (buildDraft.isPresent() && (draftedEarlier == null || canStillUse(build))) {
                    return Optional.of(new Base(buildDraft.get(), ON_THE_DRAFT, null, draftedEarlier));
                }
                final Optional<Map<String, Object>> draft = SentMappings.sent(context, SentMappings.DRAFT);
                if (draft.isPresent()) {
                    return Optional.of(new Base(draft.get(), ON_THE_DRAFT, null, null));
                }
            }
        } else if (found == null && NullSafe.isBlankString(target)) {
            // Neither uuid nor build: the session's latest draft (otherwise changes= right after
            // draft_translation_mapping build=, given no build, is refused, and the draft, outlined for a client
            // outside Stroom, can't be sent whole instead).
            final Optional<Map<String, Object>> draft = SentMappings.sent(context, SentMappings.DRAFT);
            if (draft.isPresent()) {
                return Optional.of(new Base(draft.get(), ON_THE_DRAFT, null, null));
            }
        }
        if (found != null) {
            return Optional.of(keptBase(found, null));
        }
        return Optional.empty();
    }

    // The mapping kept with a saved XSLT, as the base of changes.
    private Base keptBase(final String xslt, final String fromAnEarlierSession) {
        final Object mapping = keptOrRefuse(xslt, "XSLT " + xslt + " keeps no translation mapping to change: give the "
                                                  + "whole mapping").payload().get("mapping");
        return new Base(mapping instanceof final Map<?, ?> m
                ? copy(m)
                : Map.of(), null, null, fromAnEarlierSession);
    }

    /// @param uuid An XSLT's UUID.
    /// @return When it was last saved, where it can be read and the time is known.
    Optional<Instant> savedAt(final String uuid) {
        return documentAccess.read(new DocRef(XsltDoc.TYPE, uuid), XsltDoc.class)
                .map(XsltDoc::getUpdateTimeMs)
                .map(Instant::ofEpochMilli);
    }

    // The saved XSLT a call names: its uuid, else the build's XSLT of that name; null for neither.
    private String xsltOf(final String uuid, final String build, final String name) {
        if (uuid != null) {
            return uuid;
        }
        return NullSafe.isNonBlankString(build) && NullSafe.isNonBlankString(name)
                ? xsltNamed(build, name).orElse(null)
                : null;
    }

    // What a call says of the mapping it builds on when the XSLT was saved since the mapping was sent (by another user,
    // a hand edit kept by rebuild_mapping, or another of the user's sessions), its kept mapping another: the XSLT's
    // then, not the older one sent (otherwise A's Monday mapping, kept in A's own workspace, taken on Wednesday over
    // B's Tuesday save, loses B's work). Empty when the mapping sent is the latest, or when it can't be told (no time
    // kept for it, or the XSLT's update time unknown).
    private Optional<String> savedSince(final ToolCallContext context,
                                        final String target,
                                        final String xslt,
                                        final Map<String, Object> sent) {
        if (xslt == null) {
            return Optional.empty();
        }
        final Optional<Instant> sentAt = SentMappings.sentAt(context, target);
        final Optional<XsltDoc> doc = documentAccess.read(new DocRef(XsltDoc.TYPE, xslt), XsltDoc.class);
        final Long updatedMs = doc.map(XsltDoc::getUpdateTimeMs).orElse(null);
        if (sentAt.isEmpty() || updatedMs == null || updatedMs <= sentAt.get().toEpochMilli()) {
            return Optional.empty();
        }
        final Optional<KeptMapping.Kept> kept = KeptMapping.readMapping(doc.get().getDescription())
                .filter(found -> KeptMapping.TRANSLATION.equals(found.kind()));
        if (kept.isEmpty() || !(kept.get().payload().get("mapping") instanceof final Map<?, ?> saved)
            || saved.equals(sent)) {
            return Optional.empty();
        }
        final ToolTimeZone zone = UserTimeZones.preference(context);
        return Optional.of("the mapping saved with the XSLT " + zone.dateTime(updatedMs)
                           + NullSafe.getOrElse(doc.get().getUpdateUser(), user -> " by " + user, "")
                           + ", newer than the one you sent " + zone.dateTime(sentAt.get().toEpochMilli())
                           + ": your changes are applied to it");
    }

    // A mapping kept with a build from an earlier session is used only while the user can still see the build, as
    // for its other documents.
    private boolean canStillUse(final String build) {
        if (NullSafe.isBlankString(build)) {
            return true;
        }
        try {
            return guard.buildFolder(build, false).isPresent();
        } catch (final RuntimeException e) {
            LOGGER.debug(() -> LogUtil.message("Build {} not found: {}", build, e.getMessage()), e);
            return false;
        }
    }

    // What a call building on a mapping kept with the build from an earlier session of the user's says of it (a client
    // may start a new session after giving up on a call); null when it is this session's.
    private static String fromAnEarlierSession(final ToolCallContext context,
                                               final String target,
                                               final String build) {
        return SentMappings.earlierSession(context, target)
                .map(when -> (target.startsWith(SentMappings.DRAFT)
                        ? "drafted"
                        : "sent")
                             + " " + UserTimeZones.preference(context).dateTime(when)
                             + " in an earlier session of yours, the latest for "
                             + (NullSafe.isNonBlankString(build)
                        ? "build " + build
                        : target))
                .orElse(null);
    }

    /// @param target The XSLT's uuid or `build/name`, or "".
    /// @param build  The build, or null.
    /// @param name   The XSLT's name in the build (or its source type group's), or null.
    /// @return Why changes= has no mapping to apply to, and the calls that give one.
    static String noMappingToChange(final String target, final String build, final String name) {
        return noMapping("changes needs a mapping to apply to, and there is none: ", target, build, name);
    }

    /// @param target The XSLT's target, or "".
    /// @param build  The build, or null.
    /// @param name   The XSLT's name in the build (or its source type group's), or null.
    /// @return Why a call giving neither mapping nor changes has no mapping to build from, and the calls that give one.
    static String noMappingToBuild(final String target, final String build, final String name) {
        return noMapping("No mapping to build from: the call gives neither mapping nor changes (a draft saved to the "
                         + "workspace is the mapping itself: read back with jq \".mapping\" it gives none), and ",
                target, build, name);
    }

    // Why there is no mapping, after the opening said, and the calls that give one.
    private static String noMapping(final String opening, final String target, final String build, final String name) {
        final boolean hasBuild = NullSafe.isNonBlankString(build);
        final String b = hasBuild
                ? build
                : "<build>";
        final String n = NullSafe.isNonBlankString(name)
                ? name
                : "<XSLT name>";
        final String none;
        if (hasBuild) {
            none = "you have no draft for build " + build
                   + (NullSafe.isNonBlankString(name)
                    ? ", no mapping was sent for '" + name + "' in it, and the build has no XSLT named '" + name
                      + "'"
                    : "");
        } else if (NullSafe.isNonBlankString(target)) {
            none = "this session has no draft, and no mapping was sent for " + target + " this session";
        } else {
            none = "this session has no draft";
        }
        return opening + none + ". Call "
               + "draft_translation_mapping build=" + b + " first (the server keeps the draft with the build, for "
               + "your later sessions too), then build_translation_xslt build=" + b + " name=" + n + " "
               + "changes=...; or give uuid= a saved XSLT, or the whole mapping.";
    }

    // The mapping from before the changes the last sent one holds: the one kept with the XSLT (uuid, or the build's
    // XSLT of that name), else the session's draft; null if there is neither. A rule it had that the last sent one
    // lacks was removed by an earlier call.
    private Map<String, Object> earlierMapping(final ToolCallContext context,
                                               final String uuid,
                                               final String build,
                                               final String name) {
        String found = uuid;
        if (found == null && NullSafe.isNonBlankString(build) && NullSafe.isNonBlankString(name)) {
            found = xsltNamed(build, name).orElse(null);
        }
        if (found != null) {
            final Optional<KeptMapping.Kept> kept = KeptMapping.readMapping(NullSafe.get(
                    documentAccess.read(new DocRef(XsltDoc.TYPE, found), XsltDoc.class).orElse(null),
                    XsltDoc::getDescription));
            if (kept.isPresent() && kept.get().payload().get("mapping") instanceof final Map<?, ?> m) {
                return copy(m);
            }
        }
        return SentMappings.sent(context, SentMappings.DRAFT + NullSafe.string(build))
                .or(() -> SentMappings.sent(context, SentMappings.DRAFT))
                .orElse(null);
    }

    /// The mapping to regenerate from, and the schema version it was saved for: the one last sent for the XSLT this
    /// session by a call that saved nothing (its changes refused), else the one kept with the XSLT (uuid), else the
    /// session's draft for the build and name. Otherwise a call giving only source_types after changes that were
    /// refused takes the saved XSLT's mapping, so the rules those changes added are lost, and every later save refuses
    /// the kinds they took as "taken by no rule".
    ///
    /// @param context The call's context.
    /// @param target  The XSLT's uuid or `build/name`.
    /// @param uuid    The XSLT whose kept mapping is read (a promoted one's working copy in the build), or null.
    /// @param build   The build, or null.
    /// @param name    The XSLT's name in the build (or its source type group's), or null.
    /// @return The mapping and its version (null when not known: a saved XSLT's own is read for it).
    /// @throws ToolRefusal if there is none.
    Kept keptMapping(final ToolCallContext context,
                     final String target,
                     final String uuid,
                     final String build,
                     final String name) {
        // Only one holding changes not saved: what was saved is regenerated from the XSLT's own, which may have
        // changed since (an earlier generator's, or a hand edit kept by rebuild_mapping).
        final Optional<Map<String, Object>> unsaved = SentMappings.unsaved(context, target);
        if (unsaved.isPresent()) {
            return new Kept(unsaved.get(), null);
        }
        if (uuid != null) {
            final KeptMapping.Kept kept = keptOrRefuse(uuid, "XSLT " + uuid + " keeps no translation mapping to "
                                                             + "regenerate from: give the whole mapping "
                                                             + "(draft_translation_mapping drafts one)");
            return new Kept(kept.payload().get("mapping") instanceof final Map<?, ?> m
                    ? copy(m)
                    : Map.of(), KeptCode.keptVersion(kept.payload()));
        }
        // The build's draft too, where it has no XSLT of the name yet (otherwise a first save giving neither mapping
        // nor changes is refused right after draft_translation_mapping build=, told the session has no draft).
        return new Kept(base(context, target, null, build, name)
                .orElseThrow(() -> new ToolRefusal(noMappingToBuild(target, build, name)))
                .mapping(), null);
    }

    /// generate's result, compiled as Stroom compiles it: otherwise an XSLT can be saved ok:true whose every
    /// record fails at stepping with "Variable kv has not been declared" (an xpath of $kv, an extract's name). One
    /// that doesn't
    /// compile isn't saved.
    ///
    /// @param mapping The mapping.
    /// @param schema  The event-logging schema.
    /// @param version Its version.
    /// @return The generator's result as a map, its lists open to more.
    Map<String, Object> generated(final TranslationMapping mapping, final EventSchema schema, final String version) {
        return generated(mapping, schema, version, Map.of());
    }

    /// As [#generated(TranslationMapping, EventSchema, String)], compiled with documents not saved yet standing in
    /// for the imports that name them (a source type group's common and helpers modules, saved with it).
    ///
    /// @param mapping The mapping.
    /// @param schema  The event-logging schema.
    /// @param version Its version.
    /// @param unsaved The code of documents not saved yet, by the href importing them.
    /// @return The generator's result as a map, its lists open to more.
    Map<String, Object> generated(final TranslationMapping mapping,
                                  final EventSchema schema,
                                  final String version,
                                  final Map<String, String> unsaved) {
        final Map<String, Object> result = open(XsltGenerator.generate(mapping, schema, version).toMap());
        if (Boolean.TRUE.equals(result.get("ok"))) {
            final String xslt = String.valueOf(result.get("xslt"));
            final List<String> errors = (unsaved.isEmpty()
                    ? compileCheck.compile(xslt)
                    : compileCheck.compile(xslt, unsaved)).errors();
            if (!errors.isEmpty()) {
                final List<String> problems = problems(result);
                errors.forEach(error -> problems.add("The XSLT doesn't compile, so it would fail every record: "
                                                     + error + ". Fix the mapping entry it comes from (an xpath "
                                                     + "reads only the record and the XSLT's functions: a field, an "
                                                     + "extract's name included, is read with field=)"));
                result.put("ok", false);
                result.put("xslt", null);
            }
        }
        return result;
    }

    // The keys stroom:meta() computes for any stream rather than reading its receipt headers.
    private static final Set<String> COMPUTED_META = Set.of("feed", "streamtype", "pipeline", "createdtime",
            "effectivetime");

    /// Stream meta the mapping reads (stroom:meta('Name')) that no sample stream carries: the element would stay
    /// empty. Compared with the streams' own attributes, whatever the header is called.
    ///
    /// @param mapping   The mapping.
    /// @param streamIds The sample streams.
    /// @return A warning for each.
    List<String> metaNotSent(final TranslationMapping mapping, final List<Long> streamIds) {
        final List<String> xpaths = new ArrayList<>();
        mapping.allEntries().stream().map(FieldMapping::xpath).filter(NullSafe::isNonEmptyString).forEach(xpaths::add);
        mapping.extract().stream().map(Extraction::xpath).filter(NullSafe::isNonEmptyString).forEach(xpaths::add);
        final Set<String> wanted = new TreeSet<>();
        xpaths.forEach(xpath -> {
            final Matcher matcher = META_CALL.matcher(xpath);
            while (matcher.find()) {
                wanted.add(matcher.group(1));
            }
        });
        // Computed by stroom:meta() itself, whatever the stream carries (StreamMetaDataProvider).
        wanted.removeIf(name -> COMPUTED_META.contains(name.toLowerCase(Locale.ROOT)));
        if (wanted.isEmpty()) {
            return List.of();
        }
        final Set<String> carried = new TreeSet<>();
        for (final Long streamId : streamIds.subList(0, Math.min(3, streamIds.size()))) {
            try {
                final Map<String, Object> got = streamReader.streamAttributes(streamId);
                for (final String part : List.of("attributes", "stream")) {
                    if (got.get(part) instanceof final Map<?, ?> map) {
                        map.keySet().forEach(key -> carried.add(String.valueOf(key).toLowerCase(Locale.ROOT)));
                    }
                }
            } catch (final RuntimeException e) {
                // Attributes unreadable: nothing to say either way.
                return List.of();
            }
        }
        return wanted.stream()
                .filter(name -> !carried.contains(name.toLowerCase(Locale.ROOT)))
                .map(name -> "stroom:meta('" + name + "') is not among the sample streams' attributes ("
                             + (carried.isEmpty()
                        ? "none"
                        : String.join(", ", carried)) + "): the element stays empty unless the source sends it as a "
                             + "header. A sample uploaded as a plain file through Stroom's UI carries none of its "
                             + "original headers: use the feed's own streams, or upload a zip of the stream's parts "
                             + "(its data with its .meta), or type the attribute into the upload's Meta box")
                .toList();
    }

    /// Times read with no zone or offset and no timezone: Stroom reads them as UTC, which the source may not write.
    /// A zone is never assumed, so this is said until the user has given the zone.
    ///
    /// @param mapping The mapping.
    /// @return A warning for each.
    static List<String> zoneUnknown(final TranslationMapping mapping) {
        return mapping.allEntries().stream()
                .filter(e -> e.path().endsWith("TimeCreated") && NullSafe.isNonEmptyString(e.timeFormat())
                             && TimePatterns.zoneless(e.timeFormat())
                             && NullSafe.isBlankString(e.timezone()) && e.zoneSource() == null
                             && NullSafe.isBlankString(e.timeFallback()))
                .map(e -> e.path() + " is read with no time zone or offset and no timezone, so Stroom reads it as "
                          + "UTC: ask the user which zone the source writes in, and set timezone (an IANA name, "
                          + "e.g. Australia/Sydney, or +10:00)")
                .distinct()
                .toList();
    }

    /// A time read in a named zone (timezone 'Australia/Sydney') with that zone nowhere in the event: the schema has
    /// a place for it. From the mapping's own setting, not field names.
    ///
    /// @param mapping The mapping.
    /// @return The warning, or none.
    static List<String> zoneNotKept(final TranslationMapping mapping) {
        final List<FieldMapping> entries = mapping.allEntries();
        final Set<String> zones = new TreeSet<>();
        entries.stream()
                .filter(e -> e.path().endsWith("TimeCreated") && NullSafe.isNonEmptyString(e.timezone())
                             && e.timezone().contains("/"))
                .forEach(e -> zones.add(e.timezone()));
        if (zones.isEmpty() || entries.stream().anyMatch(e -> e.path().endsWith("TimeZoneName"))) {
            return List.of();
        }
        return List.of("times are read in " + String.join(", ", zones) + ", which the event doesn't keep: map "
                       + "EventSource/Device/Location/TimeZoneName (value '" + zones.iterator().next() + "') so the "
                       + "event says which zone its source writes in");
    }

    /// @param uuid  The XSLT being replaced, or null.
    /// @param build The build, or null.
    /// @param name  The XSLT's name, or null.
    /// @return The hint for a mapping with problems.
    static String fixHint(final String uuid, final String build, final String name) {
        return "Fix the problems in the mapping (not the XSLT) and call again with changes= only the rules or "
               + "entries that change" + (uuid != null
                ? " and uuid='" + uuid + "'"
                : NullSafe.isNonBlankString(build) && NullSafe.isNonBlankString(name)
                        ? " and the same build and name"
                        : ", or the whole mapping") + ". The mapping keeps the changes of a call its problems "
               + "refused: an entry a problem names stays until you change it or remove it ({\"path\": <its path>, "
               + "\"data_name\": <its Data name, if it has one>, \"remove\": true}); giving the right entry beside it "
               + "doesn't replace it.";
    }

    /// @param rule A rule kept as Unknown.
    /// @return What the user agreed to in keeping it so: its conditions and the reason given.
    static String unknownKey(final EventRule rule) {
        final Map<String, Object> key = new LinkedHashMap<>();
        key.put("when", rule.when().stream().map(c -> c.toJson(DumpMode.WITHOUT_NONE)).toList());
        key.put("reason", rule.allowUnknown());
        key.put("keep", rule.keepUnknown());
        return ToolJson.dumpsSortedKeys(key);
    }

    /// The form's details for the records rules keep as Unknown: a line per rule, in plain text, saying how many of
    /// the sample it takes and what they hold, so the user knows from the form alone which records they agree to.
    /// A form saying only "rule 'SEGOther': 1651 of 21503 sample records" and "as shown in the chat: e998d10dadc5"
    /// leaves it unclear which events it means.
    ///
    /// @param kept    The rules.
    /// @param sampled What the sample check says each holds (`kept_unknown`), by rule.
    /// @param total   How many sample records were checked.
    /// @return The details, by what the user reads as the rule's name.
    static Map<String, Object> unknownFormDetails(final List<EventRule> kept,
                                                  final Map<String, Map<String, Object>> sampled,
                                                  final Object total) {
        final Map<String, Object> details = new LinkedHashMap<>();
        for (final EventRule rule : kept) {
            final Map<String, Object> held = sampled.get(rule.name());
            final String name = rule.when().isEmpty()
                    ? "Records no other rule matches (rule '" + rule.name() + "')"
                    : "Rule '" + rule.name() + "'";
            final List<String> traits = new ArrayList<>();
            for (final String part : NullSafe.string(NullSafe.get(held.get("sample"), String::valueOf))
                    .split("; ", -1)) {
                if (!part.isBlank() && traits.size() < 2) {
                    traits.add(part);
                }
            }
            final String count = counted(held.get("records")) + " of " + counted(total) + " sample records";
            details.put(name, traits.isEmpty()
                    ? count
                    : count + ", holding " + String.join("; ", traits));
        }
        return details;
    }

    // A count as the user reads it, with thousands separators.
    private static String counted(final Object count) {
        return count instanceof final Number number
                ? StreamReader.thousands(number.longValue())
                : String.valueOf(count);
    }

    /// The records rules keep as Unknown, for the user in the chat: per rule, how many of the sample, what they
    /// hold, what their values suggest instead and the reason given.
    ///
    /// @param kept    The rules.
    /// @param sampled What the sample check says each holds (`kept_unknown`), by rule.
    /// @param total   How many sample records were checked.
    /// @return The markdown.
    static String unknownMarkdown(final List<EventRule> kept, final Map<String, Map<String, Object>> sampled,
                                  final Object total, final List<ConfirmedEventTypes.Lost> lost) {
        final List<String> lines = new ArrayList<>(List.of("### Records to translate as Unknown events", "",
                "An Unknown event says what happened isn't known: it has no Authenticate, Create or other action.",
                ""));
        for (final EventRule rule : kept) {
            final Map<String, Object> held = sampled.get(rule.name());
            lines.add(rule.when().isEmpty()
                    ? "#### Records no other rule matches (rule `" + rule.name() + "`)"
                    : "#### Records rule `" + rule.name() + "` matches");
            lines.add("");
            lines.add("- " + held.get("records") + " of the " + total + " sample records");
            lines.add("- What they hold:");
            for (final String part : NullSafe.string(NullSafe.get(held.get("sample"), String::valueOf))
                    .split("; ", -1)) {
                if (!part.isEmpty()) {
                    lines.add("  - " + part);
                }
            }
            if (JsonValues.truthy(held.get("suggested"))) {
                lines.add("- Their values suggest: " + held.get("suggested") + (JsonValues.truthy(held.get(
                        "against_suggestion"))
                        ? " (kept as Unknown though, as asked)"
                        : ""));
            }
            // What the user confirmed of them, so a rule isn't agreed to as Unknown by its reason alone (otherwise
            // logoffs the user had confirmed go to Unknown as "kinds not seen before").
            final List<String> confirmed = ConfirmedEventTypes.takenBy(lost, rule.name());
            if (!confirmed.isEmpty()) {
                lines.add("- Among them, event types you confirmed:");
                confirmed.forEach(type -> lines.add("  - " + type));
            }
            if (NullSafe.isNonEmptyString(rule.allowUnknown())) {
                lines.add("- Reason given: " + rule.allowUnknown());
            }
            lines.add("");
        }
        return String.join("\n", lines).stripTrailing() + "\n";
    }

    /// @param uuid  The XSLT, or null.
    /// @param build The build, or null.
    /// @param name  The build's XSLT of that name, or null.
    /// @return The rules the user agreed to keep as Unknown in this XSLT, kept with it: rule name to what they
    /// agreed to. Nothing known to have been agreed when it can't be read: the user is asked.
    Map<String, String> unknownAgreed(final String uuid, final String build, final String name) {
        return agreed(UNKNOWN_AGREED, uuid, build, name);
    }

    /// @param block What was agreed to, e.g. [#UNKNOWN_AGREED] or [#DOMAIN_CHOSEN].
    /// @param uuid  The XSLT, or null.
    /// @param build The build, or null.
    /// @param name  The build's XSLT of that name, or null.
    /// @return What the user agreed to in this XSLT, kept with it. Nothing known to have been agreed when it can't
    /// be read: the user is asked.
    Map<String, String> agreed(final String block, final String uuid, final String build, final String name) {
        try {
            String found = uuid;
            if (found == null && NullSafe.isNonBlankString(build) && NullSafe.isNonBlankString(name)) {
                found = xsltNamed(build, name).orElse(null);
            }
            if (found == null) {
                return Map.of();
            }
            final Map<String, String> agreed = new LinkedHashMap<>();
            KeptMapping.readBlock(translationDocs.readXslt(found).getDescription(), block)
                    .ifPresent(kept -> kept.forEach((rule, key) -> agreed.put(rule, String.valueOf(key))));
            return agreed;
        } catch (final RuntimeException e) {
            return Map.of();
        }
    }

    /// Keeps the rules agreed as Unknown with the saved XSLT (only those it still keeps).
    ///
    /// @param uuid   The XSLT.
    /// @param agreed Rule name to what the user agreed to.
    /// @return Its new version.
    String rememberUnknownAgreed(final String uuid, final Map<String, String> agreed) {
        return rememberAgreed(UNKNOWN_AGREED, uuid, agreed);
    }

    /// Keeps what the user agreed to with the saved XSLT.
    ///
    /// @param block  What was agreed to, e.g. [#UNKNOWN_AGREED] or [#DOMAIN_CHOSEN].
    /// @param uuid   The XSLT.
    /// @param agreed What was agreed to, by its key.
    /// @return Its new version.
    @SuppressWarnings("unchecked")
    String rememberAgreed(final String block, final String uuid, final Map<String, String> agreed) {
        final XsltDoc doc = translationDocs.readXslt(uuid);
        final DocumentActionHandler<XsltDoc> handler = documentAccess.handler(XsltDoc.TYPE)
                .orElseThrow(() -> new ToolRefusal("Stroom has no XSLT store"));
        return handler.writeDocument(doc.copy()
                .description(KeptMapping.withBlock(doc.getDescription(), block, agreed))
                .build()).getVersion();
    }

    /// The source notes kept in a build (its `<feed> - Source notes` doc), read as one.
    ///
    /// @param build The build.
    /// @return `fields` and the catalogue ([SourceNotes#merged]); none when the build can't be listed (notes are
    /// optional).
    Map<String, Object> notesInBuild(final String build) {
        return notesInBuild(guard, documentAccess, build);
    }

    /// As [#notesInBuild(String)], read with the guard and documents given.
    ///
    /// @param guard          Finds the build's documents.
    /// @param documentAccess Reads them, as the user.
    /// @param build          The build.
    /// @return Its source notes merged; empty when it has none.
    static Map<String, Object> notesInBuild(final WriteGuard guard,
                                            final DocumentAccess documentAccess,
                                            final String build) {
        final List<Map<String, Object>> found = new ArrayList<>();
        try {
            for (final WriteGuard.BuildDoc doc : guard.folderContents(build)) {
                if (DocumentationDoc.TYPE.equals(doc.type())
                    && FeedDocNames.isNamed(doc.name(), FeedDocNames.SOURCE_NOTES)) {
                    documentAccess.read(doc.docRef(), DocumentationDoc.class)
                            .map(read -> notesOf(guard, documentAccess, build, read))
                            .ifPresent(found::add);
                }
            }
        } catch (final RuntimeException e) {
            LOGGER.debug(() -> LogUtil.message("No source notes read from build {}: {}", build, e.getMessage()));
            found.clear();
        }
        return SourceNotes.merged(found);
    }

    // A source notes doc of the build, as the build reads it: its source type group's catalogue
    // ([BuildCatalogueGroup]).
    private static Map<String, Object> notesOf(final WriteGuard guard,
                                               final DocumentAccess documentAccess,
                                               final String build,
                                               final DocumentationDoc read) {
        return BuildCatalogueGroup.view(guard, documentAccess, build, SourceNotes.readNotes(BuildRecords.bodyText(
                read)));
    }

    /// The texts of the vendor documents kept with a build (record_source_notes' `<feed> - Reference - <title>` docs),
    /// for the fields of their example events ([SourceNotes#DOCUMENT_TEXTS]).
    ///
    /// @param build A build, or null.
    /// @return Their texts, in the build's order; none without a build, or where they can't be read.
    List<String> referenceTexts(final String build) {
        if (NullSafe.isBlankString(build)) {
            return List.of();
        }
        final List<String> out = new ArrayList<>();
        try {
            for (final WriteGuard.BuildDoc doc : guard.folderContents(build)) {
                if (DocumentationDoc.TYPE.equals(doc.type()) && FeedDocNames.isReference(doc.name())) {
                    documentAccess.read(doc.docRef(), DocumentationDoc.class)
                            .map(BuildRecords::bodyText)
                            .filter(NullSafe::isNonBlankString)
                            .ifPresent(out::add);
                }
            }
        } catch (final RuntimeException e) {
            LOGGER.debug(() -> LogUtil.message("No reference documents read from build {}: {}", build,
                    e.getMessage()));
            return List.of();
        }
        return out;
    }

    /// @param build A build, or null.
    /// @return The whole notes the build's catalogue is read from (the first of its source notes docs holding one,
    /// as [#notesInBuild] picks it), with what its confirmation keeps (the streams it was checked against); empty
    /// when it has none.
    Map<String, Object> catalogueNotes(final String build) {
        if (NullSafe.isBlankString(build)) {
            return Map.of();
        }
        try {
            for (final WriteGuard.BuildDoc doc : guard.folderContents(build)) {
                if (DocumentationDoc.TYPE.equals(doc.type())
                    && FeedDocNames.isNamed(doc.name(), FeedDocNames.SOURCE_NOTES)) {
                    final Optional<Map<String, Object>> notes = documentAccess.read(doc.docRef(),
                                    DocumentationDoc.class)
                            .map(read -> notesOf(guard, documentAccess, build, read))
                            .filter(read -> read.get(SourceNotes.EVENT_TYPES) instanceof List);
                    if (notes.isPresent()) {
                        return notes.get();
                    }
                }
            }
        } catch (final RuntimeException e) {
            LOGGER.debug(() -> LogUtil.message("No source notes read from build {}: {}", build, e.getMessage()));
        }
        return Map.of();
    }

    /// Whether a build's catalogue of event types is one catalogue_event_types takes the user through: the notes
    /// it is read from ([#notesInBuild]: the first of the build's source notes docs holding one) say it was made by
    /// that tool ([RecordSourceNotesTool#madeByTheTool]), which a hand edit read back into it keeps; a catalogue read
    /// back from a hand-written translation (rebuild_mapping) says so.
    ///
    /// @param build The build.
    /// @return True when its catalogue was made by catalogue_event_types.
    boolean catalogueConfirmedThroughTool(final String build) {
        if (NullSafe.isBlankString(build)) {
            return false;
        }
        try {
            for (final WriteGuard.BuildDoc doc : guard.folderContents(build)) {
                if (DocumentationDoc.TYPE.equals(doc.type())
                    && FeedDocNames.isNamed(doc.name(), FeedDocNames.SOURCE_NOTES)) {
                    final Optional<Map<String, Object>> notes = documentAccess.read(doc.docRef(),
                                    DocumentationDoc.class)
                            .map(read -> notesOf(guard, documentAccess, build, read))
                            .filter(read -> read.get(SourceNotes.EVENT_TYPES) instanceof List);
                    if (notes.isPresent()) {
                        // The doc the catalogue is read from, as SourceNotes.merged picks it.
                        return RecordSourceNotesTool.madeByTheTool(notes.get());
                    }
                }
            }
        } catch (final RuntimeException e) {
            LOGGER.debug(() -> LogUtil.message("No source notes read from build {}: {}", build, e.getMessage()));
        }
        return false;
    }

    /// @param build A build, or null.
    /// @return The build's scope over an aggregated feed's source types, as its survey keeps it
    /// ([SourceTypeScope]); empty for a build without one (or without a build).
    Optional<SourceTypeScope> scope(final String build) {
        return surveyStatesInBuild(build).stream()
                .map(state -> SourceTypeScope.ofSurvey(state, build, List.of()))
                .flatMap(Optional::stream)
                .findFirst();
    }

    /// @param build A build, or null.
    /// @return The stream meta header the build's survey reads its source types from (its source type field,
    /// `meta:<Header>`); empty for a record field, no source type field, no build, or a survey that can't be read.
    Optional<String> sourceTypeHeader(final String build) {
        return surveyStatesInBuild(build).stream()
                .map(state -> JsonValues.mapOrEmpty(state.get(SourceTypeProfiles.STATE_KEY))
                        .get(SourceTypeProfiles.FIELD))
                .map(field -> SourceTypeMeta.attribute(field instanceof final String text
                        ? text
                        : null))
                .filter(Objects::nonNull)
                .findFirst();
    }

    /// @param build A build, or null.
    /// @return The survey states of the build's survey documents (one a feed); none without a build, or where they
    /// can't be read.
    List<Map<String, Object>> surveyStatesInBuild(final String build) {
        final List<Map<String, Object>> found = new ArrayList<>();
        if (build == null) {
            return found;
        }
        try {
            for (final WriteGuard.BuildDoc doc : guard.folderContents(build)) {
                if (DocumentationDoc.TYPE.equals(doc.type()) && FeedDocNames.isNamed(doc.name(), FeedDocNames.SURVEY)) {
                    documentAccess.read(doc.docRef(), DocumentationDoc.class)
                            .map(read -> SurveyDoc.readState(BuildRecords.bodyText(read)))
                            .ifPresent(found::add);
                }
            }
        } catch (final RuntimeException e) {
            LOGGER.debug(() -> LogUtil.message("No survey read from build {}: {}", build, e.getMessage()));
            found.clear();
        }
        return found;
    }

    /// The build's latest translation mapping, for reading its records as the build's translation will: the one last
    /// sent this session for a translation XSLT of the build (by its uuid, or `build/name`), else the draft
    /// draft_translation_mapping made for the build this session, else the one kept with a translation XSLT of the
    /// build.
    ///
    /// @param context The call's context.
    /// @param build   The build.
    /// @return The mapping, as JSON maps and lists; empty when the build has none (or can't be listed).
    Optional<Map<String, Object>> latestMapping(final ToolCallContext context, final String build) {
        return mappingOf(context, build, true);
    }

    /// The build's saved translation mapping, which saving a redraft whole replaces: as [#latestMapping], but never
    /// the draft draft_translation_mapping made (the one last sent this session for a translation XSLT of the build,
    /// else the one kept with a translation XSLT of the build).
    ///
    /// @param context The call's context.
    /// @param build   The build.
    /// @return The mapping, as JSON maps and lists; empty when the build has no translation XSLT with a mapping (or
    /// can't be listed).
    Optional<Map<String, Object>> savedMapping(final ToolCallContext context, final String build) {
        return mappingOf(context, build, false);
    }

    // The latest mapping, the session's draft for the build taken before the kept ones where withDraft is true.
    private Optional<Map<String, Object>> mappingOf(final ToolCallContext context,
                                                    final String build,
                                                    final boolean withDraft) {
        if (NullSafe.isBlankString(build)) {
            return Optional.empty();
        }
        final List<Map<String, Object>> kept = new ArrayList<>();
        final List<WriteGuard.BuildDoc> xslts = new ArrayList<>();
        try {
            for (final WriteGuard.BuildDoc doc : guard.folderContents(build)) {
                if (!XsltDoc.TYPE.equals(doc.type())) {
                    continue;
                }
                final Optional<KeptMapping.Kept> found = documentAccess.read(doc.docRef(), XsltDoc.class)
                        .flatMap(xslt -> KeptMapping.readMapping(xslt.getDescription()));
                if (found.isPresent() && !"translation".equals(found.get().kind())) {
                    // An index or CEF plan's XSLT: not how the records are read into events.
                    continue;
                }
                xslts.add(doc);
                found.map(one -> one.payload().get("mapping"))
                        .filter(Map.class::isInstance)
                        .ifPresent(mapping -> kept.add(copy((Map<?, ?>) mapping)));
            }
        } catch (final RuntimeException e) {
            LOGGER.debug(() -> LogUtil.message("No translation XSLT read from build {}: {}", build, e.getMessage()));
        }
        for (final WriteGuard.BuildDoc doc : xslts) {
            final Optional<Map<String, Object>> sent = SentMappings.sent(context, doc.uuid())
                    .or(() -> SentMappings.sent(context, build + "/" + doc.name()));
            if (sent.isPresent()) {
                return sent;
            }
        }
        if (withDraft) {
            final Optional<Map<String, Object>> draft = SentMappings.sent(context, SentMappings.DRAFT + build);
            if (draft.isPresent()) {
                return draft;
            }
        }
        return kept.stream().findFirst();
    }

    /// The repeated group the build's catalogue of event types reads as its records (a reading's `for_each`), by the
    /// catalogue's own lookup ([CatalogueReading#keptElseLatest]): the reading given to an earlier
    /// catalogue_event_types call (kept in the source notes' confirmation), else the build's latest mapping's
    /// ([#latestMapping]).
    ///
    /// @param context The call's context.
    /// @param build   The build.
    /// @return The field holding the items; empty when the catalogue reads whole records (or the build has none).
    Optional<String> catalogueForEach(final ToolCallContext context, final String build) {
        if (NullSafe.isBlankString(build)) {
            return Optional.empty();
        }
        Map<String, Object> kept = null;
        try {
            for (final WriteGuard.BuildDoc doc : guard.folderContents(build)) {
                if (kept == null && DocumentationDoc.TYPE.equals(doc.type())
                    && FeedDocNames.isNamed(doc.name(), FeedDocNames.SOURCE_NOTES)) {
                    kept = documentAccess.read(doc.docRef(), DocumentationDoc.class)
                            .map(read -> notesOf(guard, documentAccess, build, read))
                            .map(notes -> JsonValues.map(notes.get(RecordSourceNotesTool.CONFIRMING)))
                            .map(confirming -> JsonValues.map(confirming.get(CatalogueEventTypesTool.READING)))
                            .orElse(null);
                }
            }
        } catch (final RuntimeException e) {
            LOGGER.debug(() -> LogUtil.message("No source notes read from build {}: {}", build, e.getMessage()));
        }
        return CatalogueReading.keptElseLatest(build, kept, () -> latestMapping(context, build))
                .flatMap(TranslationBuilds::forEachOf);
    }

    // A reading's or mapping's for_each, when it has one.
    private static Optional<String> forEachOf(final Map<String, Object> reading) {
        return reading != null && reading.get("for_each") instanceof final String forEach && !forEach.isBlank()
                ? Optional.of(forEach)
                : Optional.empty();
    }

    /// @param mapping A mapping.
    /// @param imports The imports it is to have.
    /// @return It with them.
    static TranslationMapping withImports(final TranslationMapping mapping, final List<String> imports) {
        return new TranslationMapping(mapping.input(), mapping.root(), mapping.record(), mapping.xmlNamespace(),
                mapping.jsonLayout(), mapping.jsonFields(), mapping.xmlFields(), mapping.wrapperFields(),
                mapping.dataNameJoin(), mapping.columns(), mapping.pairs(),
                mapping.extract(),
                mapping.forEach(), mapping.nilValues(), mapping.dropWhen(), mapping.common(), mapping.events(),
                mapping.unmatched(), mapping.ignoredFields(), mapping.logUnmappedFields(), mapping.style(), imports,
                mapping.shared(),
                mapping.functions(), mapping.module(), mapping.seenSourceTypes(), mapping.rawNames());
    }

    /// @param result A generator's result ([#generated]).
    /// @return Its problems, open to more.
    @SuppressWarnings("unchecked")
    static List<String> problems(final Map<String, Object> result) {
        return (List<String>) result.get("problems");
    }

    /// @param result A generator's result ([#generated]).
    /// @return Its warnings, open to more.
    @SuppressWarnings("unchecked")
    static List<String> warnings(final Map<String, Object> result) {
        return (List<String>) result.get("warnings");
    }

    // The translation mapping kept with an XSLT, or why there is none.
    private KeptMapping.Kept keptOrRefuse(final String uuid, final String otherwise) {
        final XsltDoc doc = translationDocs.readXslt(uuid);
        final Optional<KeptMapping.Kept> kept = KeptMapping.readMapping(doc.getDescription())
                .filter(found -> KeptMapping.TRANSLATION.equals(found.kind())
                                 && JsonValues.truthy(found.payload().get("mapping")));
        if (kept.isPresent()) {
            return kept.get();
        }
        throw new ToolRefusal(translationDocs.lostMapping(new DocRef(XsltDoc.TYPE, uuid, doc.getName()),
                doc.getDescription()).orElse(otherwise));
    }

    // The build's XSLT of that name.
    private Optional<String> xsltNamed(final String build, final String name) {
        try {
            return guard.folderContents(build).stream()
                    .filter(doc -> XsltDoc.TYPE.equals(doc.type()) && doc.name().equals(name))
                    .map(WriteGuard.BuildDoc::uuid)
                    .findFirst();
        } catch (final RuntimeException e) {
            // No such build yet: nothing saved in it.
            return Optional.empty();
        }
    }

    private static Map<String, Object> open(final Map<String, Object> generated) {
        final Map<String, Object> result = new LinkedHashMap<>(generated);
        result.put("problems", new ArrayList<>(NullSafe.list(problems(generated))));
        result.put("warnings", new ArrayList<>(NullSafe.list(warnings(generated))));
        return result;
    }

    @SuppressWarnings("unchecked")
    private static Map<String, Object> copy(final Map<?, ?> map) {
        return ToolJson.loads(ToolJson.dumps(map)) instanceof final Map<?, ?> copied
                ? (Map<String, Object>) copied
                : new LinkedHashMap<>((Map<String, Object>) map);
    }


    /// The build's saved Data Splitter, when it has exactly one: the sample check reads the sample with it, through
    /// Stroom's own parser, where no spec is given. Without one, the check would guess a spec from the sample's first
    /// format, so a stream of two formats would read only one, its records would have none of the mapping's fields, and
    /// the Unknown gate would have no records to show.
    ///
    /// @param given The build the call names, or null.
    /// @param uuid  The XSLT the call names, or null: its build where the call names none (otherwise a call naming only
    ///              the XSLT's uuid falls back to guessing the spec).
    /// @return The converter's name and XML; empty without a build, or with none or several Data Splitters.
    public Optional<Map.Entry<String, String>> dataSplitter(final String given, final String uuid) {
        final String build = NullSafe.isNonBlankString(given) || NullSafe.isBlankString(uuid)
                ? given
                : guard.buildOf(new DocRef(XsltDoc.TYPE, uuid)).orElse(null);
        if (NullSafe.isBlankString(build)) {
            return Optional.empty();
        }
        return dataSplitterIn(guard, documentAccess, build);
    }

    /// @param guard          Finds the build's documents.
    /// @param documentAccess Reads them, as the user.
    /// @param build          A build.
    /// @return The build's one Data Splitter, by its name and its data; empty where it has none, or several.
    static Optional<Map.Entry<String, String>> dataSplitterIn(final WriteGuard guard,
                                                              final DocumentAccess documentAccess,
                                                              final String build) {
        final List<Map.Entry<String, String>> found = new ArrayList<>();
        for (final WriteGuard.BuildDoc doc : guard.folderContents(build)) {
            if (TextConverterDoc.TYPE.equals(doc.type())) {
                documentAccess.read(doc.docRef(), TextConverterDoc.class)
                        .filter(converter -> converter.getConverterType() == TextConverterType.DATA_SPLITTER)
                        .filter(converter -> !NullSafe.isBlankString(converter.getData()))
                        .ifPresent(converter -> found.add(Map.entry(doc.name(), converter.getData())));
            }
        }
        return found.size() == 1
                ? Optional.of(found.getFirst())
                : Optional.empty();
    }

    /// The build's saved XML fragment wrapper (an XML_FRAGMENT text converter), when it has exactly one: the
    /// fragments are read in the namespaces it declares, as its XMLFragmentParser reads them.
    ///
    /// @param build The build, or null.
    /// @return The converter's code; empty without a build, or with none or several fragment wrappers.
    public Optional<String> fragmentWrapper(final String build) {
        if (NullSafe.isBlankString(build)) {
            return Optional.empty();
        }
        final List<String> found = new ArrayList<>();
        for (final WriteGuard.BuildDoc doc : guard.folderContents(build)) {
            if (TextConverterDoc.TYPE.equals(doc.type())) {
                documentAccess.read(doc.docRef(), TextConverterDoc.class)
                        .filter(converter -> converter.getConverterType() == TextConverterType.XML_FRAGMENT)
                        .map(TextConverterDoc::getData)
                        .filter(NullSafe::isNonBlankString)
                        .ifPresent(found::add);
            }
        }
        return found.size() == 1
                ? Optional.of(found.getFirst())
                : Optional.empty();
    }

    // --------------------------------------------------------------------------------


    /// The mapping changes= apply to.
    ///
    /// @param mapping The mapping, as JSON maps and lists.
    /// @param basedOn What it was, when it was the session's draft ([#ON_THE_DRAFT]), else null.
    /// @param earlier The mapping from before the changes it holds (the saved XSLT's, else the draft), or null.
    /// @param fromAnEarlierSession When it was drafted (or sent) in an earlier session of the user's, kept with the
    ///                             build, as the call's result says; null when it is this session's (or the XSLT's).
    record Base(Map<String, Object> mapping,
                String basedOn,
                Map<String, Object> earlier,
                String fromAnEarlierSession) {

    }

    /// A mapping to regenerate from.
    ///
    /// @param mapping       The mapping, as JSON maps and lists.
    /// @param schemaVersion The event-logging version it was saved for, or null.
    record Kept(Map<String, Object> mapping, String schemaVersion) {

    }
}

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

import stroom.ai.impl.ElicitationSchema;
import stroom.ai.impl.tools.AbstractBuiltInTool;
import stroom.ai.impl.tools.JsonValues;
import stroom.ai.impl.tools.ToolCall;
import stroom.ai.impl.tools.ToolCallContext;
import stroom.ai.impl.tools.ToolName;
import stroom.ai.impl.tools.ToolRefusal;
import stroom.ai.impl.tools.ToolText;
import stroom.ai.impl.tools.catalogue.Catalogue;
import stroom.ai.impl.tools.catalogue.CatalogueCheckResult;
import stroom.ai.impl.tools.catalogue.CatalogueOrder;
import stroom.ai.impl.tools.catalogue.CatalogueSample;
import stroom.ai.impl.tools.catalogue.DocumentedFlags;
import stroom.ai.impl.tools.catalogue.DocumentedMatches;
import stroom.ai.impl.tools.catalogue.DocumentedReconcile;
import stroom.ai.impl.tools.catalogue.EventType;
import stroom.ai.impl.tools.draft.DocumentedFields;
import stroom.ai.impl.tools.draft.SourceNotes;
import stroom.ai.impl.tools.sample.SourceTypeRegistry;
import stroom.ai.impl.tools.sample.SourceTypeRows;
import stroom.ai.impl.tools.sample.SourceTypeScope;
import stroom.data.shared.StreamTypeNames;
import stroom.mcp.impl.tools.manual.DocumentedManual;
import stroom.mcp.impl.tools.manual.ExtractionEntry;
import stroom.mcp.impl.tools.manual.ManualLookup;
import stroom.mcp.impl.tools.manual.ManualPages;
import stroom.mcp.impl.tools.manual.SectionConflicts;
import stroom.util.logging.LambdaLogger;
import stroom.util.logging.LambdaLoggerFactory;
import stroom.util.logging.LogUtil;
import stroom.util.shared.NullSafe;

import jakarta.inject.Provider;

import java.time.Instant;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.function.LongSupplier;

/// Documented event types the build's sample has no record of: an event type catalogued from the vendor's documentation
/// (`basis: documentation`) that no sampled record has is put to the user in a form once the catalogue is checked
/// (`catalogue_event_types`, listing or `confirm=true`): search the whole feed for it, keep it as documented but not
/// seen yet, or leave it out, for all of them or each. The search ([DocumentedSearch]) reads the feed newest first, a
/// step a call; a call that finds nothing asks whether to search further. A type found in the build's source types has
/// its records join the build's sample ([#joined], [#joinedStreams]: the catalogue checks them, the translation is
/// checked on their streams and stepping steps them; the survey's pinned sample and its gate are untouched). One found
/// only under another source type is moved out of this group's catalogue onto that source type's registry row
/// ([#REGISTRY_KEY]), so that group's build starts with it ([#carryFromRegistry]). One found nowhere is put to the user
/// again with the near misses of its conditions, to keep or leave out. Without forms, each question is asked in the
/// chat and answered by `documented=`.
///
/// An event type the user named in the chat (`basis: user_named`) is searched for alike, the forms speaking of the
/// event types the user named rather than the documentation's.
///
/// What is decided and found is kept with the catalogue's confirmation in the source notes ([#KEY]).
final class DocumentedTypes {

    /// The confirmation's key for what is decided and found of the documented event types.
    static final String KEY = "documented";
    /// The argument giving the user's answer in the chat, where no form could ask it.
    static final String ARG = "documented";
    /// The argument giving the agent's alignment of the documentation with the confirmed event types.
    static final String ALIGNMENT_ARG = "documented_alignment";
    /// The documented types merged with confirmed ones, by TypeId: the confirmed one's TypeId.
    static final String MERGED = "merged";
    /// The documented types the agent has sent its alignment for, by TypeId.
    static final String ALIGNED = "aligned";
    /// The label-to-field lookup: each `label`, `field` and where the field is (`records`, `example` or neither).
    static final String LABELS = "labels";
    /// The documentation's examples, by TypeId: each `text`, `pristine`, `recognised` and `missing_fields`.
    static final String EXAMPLES = "examples";
    /// The merged event types whose description differs from the vendor's in more than punctuation, case or spacing,
    /// by TypeId: each `from` (`logged`, the records' own message, or `catalogue`, the confirmed text), `current`,
    /// `vendor`, the agent's `suggested`, whether the agent was `asked` for one, and the user's `chosen`
    /// (`current`, `vendor` or `suggested`).
    static final String DESCRIPTIONS = "descriptions";
    /// The event types whose Description is the chosen text, fixed, in place of their records' message.
    static final String FIXED_DESCRIPTIONS = "fixed_descriptions";
    /// The question putting the differing descriptions to the user.
    static final String DESCRIPTIONS_QUESTION = "Which description for each merged event type?";
    static final String SUGGESTED_OPTION = "Suggested (recommended)";
    static final String LOGGED_OPTION = "Logged (current)";
    static final String CURRENT_OPTION = "Current";
    static final String VENDOR_OPTION = "Vendor";
    static final String ALL_SUGGESTED = "Suggested for all (recommended)";
    static final String ALL_CURRENT = "Current for all";
    static final String ALL_VENDOR = "Vendor's for all";
    /// The question putting the agent's looser matches to the user.
    static final String SAME_QUESTION = "Are these documented event types the confirmed ones named?";
    static final String MERGE_OPTION = "Yes, the same event types (recommended)";
    static final String APART_OPTION = "No, keep them apart";
    /// A registry row's documented event types found under it by another group's search.
    static final String REGISTRY_KEY = "documented_event_types";
    /// Each type's decision, by TypeId.
    static final String DECISIONS = "decisions";
    /// The search's state ([DocumentedSearch]).
    static final String SEARCH = "search";
    /// The types moved to another source type's registry row, by TypeId.
    static final String MOVED = "moved";
    /// The TypeIds carried in from the registry.
    static final String FROM_REGISTRY = "from_registry";
    /// A decision: search the feed.
    static final String SEARCHING = "search";
    /// A decision: keep it as documented, not seen yet.
    static final String KEEP = "keep";
    /// A decision: leave it out of the catalogue.
    static final String LEAVE_OUT = "leave_out";
    /// A decision: its records were found in the build's scope, and join the sample.
    static final String FOUND = "found";
    /// A decision: found only under another source type, and moved to its registry row.
    static final String MOVED_TO = "moved";
    /// The question put first.
    static final String DECIDE_QUESTION = "Search the feed for the documented event types the sample has no record "
                                          + "of?";
    /// The question put after a call that found nothing.
    static final String FURTHER_QUESTION = "Search further for the documented event types not found yet?";
    // The keys of the marks of the types listed before each form ([ShownAgain#asking]).
    private static final String DECIDE_SHOWN = "documented_decide_shown";
    private static final String SETTLE_SHOWN = "documented_settle_shown";
    private static final String FURTHER_SHOWN = "documented_further_shown";
    private static final String DESCRIPTIONS_SHOWN = "documented_descriptions_shown";
    private static final String CONFLICTS_SHOWN = "documented_conflicts_shown";
    // The result's list of the event types the manual's sections describe differently, and the alignment's part the
    // agent suggests a text for each in.
    private static final String CONFLICTING = "conflicting";
    private static final String CONFLICTS_ARG_SAID = "conflicts: [{type_id, suggested}] for each in " + CONFLICTING
                                                     + ", a text drawing on the sections' (the user chooses a "
                                                     + "section's or yours)";
    // A conflict's keys, and the choice of its first section.
    private static final String VALUE = "value";
    private static final String TEXTS = "texts";
    private static final String SECTION = "section";
    private static final String HEADING = "heading";
    private static final String CONFLICTS_ARG = "conflicts";
    // An unverified type's keys: whether the manual documents its value for others too, and its notes.
    private static final String SHARED = "shared";
    private static final String NOTES = "notes";
    private static final String FIRST = "first";
    // The longest a section's heading is said in an option.
    private static final int HEADING_SAID = 40;
    // Whether a page of the keep-or-leave form chose to search, the search waiting for the last page.
    private static final String SEARCH_AFTER_PAGES = "search_after_pages";
    // The result's page of documented event types, where there are several.
    private static final String PAGE = "page";
    // How many pages of the documented types were aligned, decided and settled before those left, by step.
    private static final String PAGES_DONE = "pages_done";
    private static final String ALIGNING = "aligned";
    private static final String DECIDING = "decided";
    private static final String SETTLING = "settled";
    // The result's list of the merged types whose description differs from the vendor's, and the alignment's part
    // the agent suggests a description for each in.
    private static final String DIFFER = "description_differs";
    private static final String DESCRIPTIONS_ARG_SAID = "descriptions: [{type_id, suggested}] for each in "
                                                        + DIFFER + ", a description drawing on both (the user "
                                                        + "chooses the current one, the vendor's or yours)";
    // A differing description's keys and its choices.
    private static final String FROM = "from";
    private static final String FROM_LOGGED = "logged";
    private static final String FROM_CATALOGUE = "catalogue";
    private static final String CURRENT = "current";
    private static final String VENDOR = "vendor";
    private static final String SUGGESTED = "suggested";
    private static final String ASKED = "asked";
    private static final String CHOSEN = "chosen";
    private static final String MESSAGE_FIELD = "field";
    // The longest a description is said in a line to the agent.
    private static final int DESCRIPTION_SAID = 160;
    /// The event types the manual's sections describe differently, by TypeId: each `value`, the sections' `texts`
    /// (each `section`, `heading`, `title`, `description` and `labels`), the agent's `suggested`, whether the
    /// agent was `asked` for one, and the user's `chosen` (`suggested` or a section's id).
    static final String CONFLICTS = "section_conflicts";
    /// Why documented event types are kept unverified, from the manual's extraction, by TypeId: each `shared` (true
    /// where the manual documents its value for other event types too) and its `notes` (likely documentation
    /// errors). The catalogue's own flags ([DocumentedFlags]) are read from it whenever asked, not kept.
    static final String UNVERIFIED = "unverified";
    /// The question putting the sections' differing texts to the user.
    static final String CONFLICTS_QUESTION = "Which text for each event type the manual describes differently?";
    static final String ALL_FIRST = "First section's for all";
    /// The question put once the search is done or stopped.
    static final String SETTLE_QUESTION = "Keep the documented event types not found, or leave them out?";
    /// The answers.
    static final String SEARCH_OPTION = "Search the feed for them (recommended)";
    static final String KEEP_OPTION = "Keep them as documented, not seen yet";
    /// The answer keeping them, where the user named some of them.
    static final String KEEP_NAMED_OPTION = "Keep them, not seen yet";
    static final String LEAVE_OPTION = "Leave them out of the catalogue";
    static final String EACH_OPTION = "Choose for each one";
    static final String FURTHER_OPTION = "Search further";
    static final String STOP_OPTION = "Stop searching";
    static final String EACH_SEARCH = "Search the feed";
    static final String EACH_KEEP = "Keep, not seen yet";
    static final String EACH_LEAVE = "Leave out";

    private static final LambdaLogger LOGGER = LambdaLoggerFactory.getLogger(DocumentedTypes.class);
    private static final String STATUS = CatalogueEventTypesTool.STATUS;
    private static final String HINT = "hint";
    private static final String CALLS = "calls";
    private static final String LAST_FOUND = "last_found";
    private static final String STOPPED = "stopped";
    private static final String NO_FEED = "no_feed";
    private static final String STREAMS_KEPT = "streams";

    private final Consent consent;
    private final RecordSourceNotesTool notes;
    private final TranslationBuilds builds;
    private final BuildPlan plan;
    private final Provider<BuildRecords> buildRecords;
    private final LongSupplier clock;
    private Provider<? extends FeedParts> parts;
    private Provider<SourceTypeRegistries> registries;
    private ManualLookup manuals = ManualLookup.NONE;

    /// @param consent      Asks the user.
    /// @param notes        The build's source notes.
    /// @param builds       The builds: their surveys and scopes.
    /// @param plan         The build's plan: the feeds it works from.
    /// @param buildRecords The build records: the feeds' samples' stream types.
    /// @param clock        The time now, in milliseconds.
    DocumentedTypes(final Consent consent,
                    final RecordSourceNotesTool notes,
                    final TranslationBuilds builds,
                    final BuildPlan plan,
                    final Provider<BuildRecords> buildRecords,
                    final LongSupplier clock) {
        this.consent = consent;
        this.notes = notes;
        this.builds = builds;
        this.plan = plan;
        this.buildRecords = buildRecords;
        this.clock = clock;
    }

    /// @param parts Lists and reads a feed's streams at the survey's depth; null where nothing can be searched.
    void setFeedParts(final Provider<? extends FeedParts> parts) {
        this.parts = parts;
    }

    /// @param registries The feeds' source type registries; null where none can be written.
    void setRegistries(final Provider<SourceTypeRegistries> registries) {
        this.registries = registries;
    }

    /// @param manuals Finds the manual a build's documented event types come from, its outline paging them and its
    ///                sections' differing texts put to the user; [ManualLookup#NONE] (the default) pages by count.
    void setManuals(final ManualLookup manuals) {
        this.manuals = Objects.requireNonNullElse(manuals, ManualLookup.NONE);
    }

    /// The search's step: the question put, a call's search made, or nothing (every documented event type the
    /// sample has no record of decided, or none).
    ///
    /// @param calling The call.
    /// @param read    The records the catalogue was checked against, and how they were read.
    /// @param unseen  The documented event types still unmatched.
    /// @return The call's result, where something was asked, decided or searched; empty to go on.
    Optional<Map<String, Object>> step(final CatalogueEventTypesTool.Calling calling,
                                       final CatalogueReading.Records read,
                                       final List<EventType> unseen) {
        if (unseen.isEmpty()) {
            return Optional.empty();
        }
        final Map<String, Object> state = state(calling.notesNow());
        final Map<String, Object> decisions = JsonValues.mapOrEmpty(state.get(DECISIONS));
        final List<EventType> pending = unseen.stream()
                .filter(type -> decisions.get(type.typeId()) == null)
                .toList();
        if (!pending.isEmpty()) {
            return Optional.of(decide(calling, read, pending, state));
        }
        final List<EventType> searching = unseen.stream()
                .filter(type -> SEARCHING.equals(decisions.get(type.typeId())))
                .toList();
        if (searching.isEmpty()) {
            return Optional.empty();
        }
        final Map<String, Object> search = JsonValues.mapOrEmpty(state.get(SEARCH));
        if (done(search)) {
            return Optional.of(settle(calling, searching, state));
        }
        if (DocumentedSearch.number(search.get(CALLS)) > 0 && !Boolean.TRUE.equals(search.get(LAST_FOUND))) {
            return Optional.of(further(calling, read, searching, state));
        }
        return Optional.of(search(calling, read, calling.catalogue(), searching, state, List.of()));
    }

    /// The documented step, once the sampled event types and the catch-all are confirmed: the documented event types
    /// the sample has no record of laid beside the confirmed ones. Those logged under another spelling of their
    /// documented value are merged with the confirmed type without asking ([DocumentedReconcile#exactMatches]); the
    /// rest are laid out for the agent to align ([#ALIGNMENT_ARG]: the looser matches it proposes put to the user in
    /// one form, the documentation's field labels aligned with record fields, and its examples read as the build's
    /// parser reads records, a pristine one checked as a record of its type); then the feed is searched for those
    /// still unmatched, which are kept or left out ([#step]).
    ///
    /// @param calling The call, with the catalogue and notes as they are now.
    /// @param read    The records the catalogue was checked against, and how they were read.
    /// @param check   The catalogue's check.
    /// @return The call's result.
    Map<String, Object> stage(final CatalogueEventTypesTool.Calling calling,
                              final CatalogueReading.Records read,
                              final CatalogueCheckResult check) {
        final Map<String, Object> state = state(calling.notesNow());
        suggestionsGiven(calling);
        final Set<String> heldIds = held(calling.catalogue(), check, calling.notesNow());
        final List<EventType> confirmed = calling.catalogue().eventTypes().stream()
                .filter(type -> type.confirmed() && !heldIds.contains(type.typeId()))
                .toList();
        List<EventType> unseen = heldTypes(calling.catalogue(), heldIds);
        final List<DocumentedReconcile.Match> exact = DocumentedReconcile.exactMatches(unseen, confirmed,
                read.sample());
        final List<String> merged = new ArrayList<>();
        CatalogueEventTypesTool.Calling now = calling;
        if (!exact.isEmpty()) {
            final Map<String, String> pairs = new LinkedHashMap<>();
            exact.forEach(match -> {
                pairs.put(match.documented(), match.sampled());
                merged.add(match.said() + ": merged; its condition keeps the logged value");
            });
            now = merge(now, pairs, state, read, merged);
            unseen = heldTypes(now.catalogue(), heldIds);
        }
        final DocumentedManual manual = manuals.manual(now.build(), now.notesNow());
        if (flagged(state, now.catalogue(), manual)) {
            record(now, now.catalogue(), state);
            now = now.with(notes.notesOf(now.build()), now.catalogue());
        }
        final Optional<ManualPages.Page> page = unaligned(unseen, state, manual);
        if (page.isPresent()) {
            // A page at a time: each page aligned before the next is laid out.
            final Map<String, Object> given = JsonValues.mapOrEmpty(AbstractBuiltInTool.argsMap(now.call())
                    .get(ALIGNMENT_ARG));
            if (AbstractBuiltInTool.argsMap(now.call()).get(ALIGNMENT_ARG) == null) {
                return alignmentAsked(now, read, page.get(), unseen.size(), confirmed, merged, state);
            }
            pageDone(state, ALIGNING, page.get());
            final Aligned aligned = align(now, read, unseen, page.get(), given, state, merged);
            if (aligned.result() != null) {
                return aligned.result();
            }
            now = aligned.calling();
            unseen = heldTypes(now.catalogue(), heldIds);
            final Optional<ManualPages.Page> next = unaligned(unseen, state, manual);
            if (next.isPresent()) {
                return alignmentAsked(now, read, next.get(), unseen.size(), confirmed, merged, state);
            }
        }
        final Aligned resolved = conflicted(now, state, heldIds, manual, merged);
        if (resolved.result() != null) {
            return resolved.result();
        }
        now = resolved.calling();
        final Aligned described = described(now, state, merged);
        if (described.result() != null) {
            return described.result();
        }
        now = described.calling();
        final Optional<Map<String, Object>> searched = step(now, read, unseen);
        if (searched.isPresent()) {
            final Map<String, Object> result = new LinkedHashMap<>(searched.get());
            if (!merged.isEmpty()) {
                result.put(MERGED, merged);
            }
            return result;
        }
        final Map<String, Object> result = new LinkedHashMap<>();
        result.put(STATUS, "documented_reconciled");
        if (!merged.isEmpty()) {
            result.put(MERGED, merged);
        }
        result.put(HINT, (merged.isEmpty()
                ? ""
                : "Tell the user which documented event types are confirmed ones by another name (merged). ")
                         + "Every documented event type is reconciled, found, kept or left out: "
                         + ToolName.CATALOGUE_EVENT_TYPES.id() + " confirm=true puts those kept to the user, "
                         + "their mappings inferred from the documentation.");
        result.put("next", CatalogueEventTypesTool.next(now.build(), Map.of(CatalogueEventTypesTool.CONFIRM_ARG,
                true), "puts what is left to the user"));
        return result;
    }

    /// The documented event types held back from the catalogue's sets: those the sample has no record of
    /// ([#unseen]), not confirmed, and not decided by the user yet (or being searched for).
    ///
    /// @param catalogue The catalogue.
    /// @param check     Its check.
    /// @param notes     The build's source notes, or null.
    /// @return Their TypeIds.
    static Set<String> held(final Catalogue catalogue,
                            final CatalogueCheckResult check,
                            final Map<String, Object> notes) {
        final Map<String, Object> decisions = JsonValues.mapOrEmpty(state(notes).get(DECISIONS));
        final Set<String> out = new LinkedHashSet<>();
        unseen(catalogue, check).stream()
                .filter(type -> !type.confirmed() && (decisions.get(type.typeId()) == null
                                                      || SEARCHING.equals(decisions.get(type.typeId()))))
                .forEach(type -> out.add(type.typeId()));
        return out;
    }

    /// The result once the sampled event types and the catch-all are confirmed, documented event types left: the
    /// next call starts the documented step.
    ///
    /// @param build        The build.
    /// @param confirmedNow The event types this call confirmed.
    /// @return The result.
    static Map<String, Object> sampledConfirmed(final String build, final List<String> confirmedNow) {
        final Map<String, Object> result = new LinkedHashMap<>();
        result.put(STATUS, "sampled_confirmed");
        if (!confirmedNow.isEmpty()) {
            result.put("confirmed_now", confirmedNow);
        }
        result.put(HINT, "The sampled event types and the catch-all are confirmed. Documented event types the sample "
                         + "has no record of are left: " + ToolName.CATALOGUE_EVENT_TYPES.id()
                         + " confirm=true lays them beside the confirmed ones (the documented step).");
        result.put("next", CatalogueEventTypesTool.next(build, Map.of(CatalogueEventTypesTool.CONFIRM_ARG, true),
                "starts the documented step"));
        return result;
    }

    /// What the Events documentation says of each event type kept as documented though not seen in the data.
    ///
    /// @param notes The build's source notes, or null.
    /// @return By TypeId, e.g. "from the vendor documentation, not seen in the data (unverified)"; none for none.
    static Map<String, String> keptUnseenSaid(final Map<String, Object> notes) {
        final Catalogue catalogue = notes == null
                ? null
                : SourceNotes.catalogue(notes);
        if (catalogue == null) {
            return Map.of();
        }
        final Map<String, Object> decisions = JsonValues.mapOrEmpty(state(notes).get(DECISIONS));
        final Map<String, String> flags = unverifiedSaid(notes);
        final Map<String, String> out = new LinkedHashMap<>();
        catalogue.eventTypes().stream()
                .filter(type -> EventType.searchedFor(type.basis()) && KEEP.equals(decisions.get(type.typeId())))
                .forEach(type -> out.put(type.typeId(), (EventType.USER_NAMED.equals(type.basis())
                        ? "named by the user"
                        : "from the vendor documentation") + ", not seen in the data (" + (flags.containsKey(
                        type.typeId())
                        ? "unverified: " + flags.get(type.typeId())
                        : checkedByExample(notes, type.typeId())
                                ? "checked against the documentation's example"
                                : "unverified") + ")"));
        return out;
    }

    /// Why documented event types are kept unverified: a value other documented types share with no field given that
    /// tells them apart ([DocumentedFlags#sharedValues], or the manual's extraction says so), the documentation's
    /// likely errors in their values ([DocumentedFlags#documentationErrors]) and those the extraction noted
    /// ([#UNVERIFIED]).
    ///
    /// @param notes The build's source notes, or null.
    /// @return The notes of each documented event type of the catalogue that has any, joined, by TypeId, in the
    /// catalogue's order.
    static Map<String, String> unverifiedSaid(final Map<String, Object> notes) {
        final Catalogue catalogue = notes == null
                ? null
                : SourceNotes.catalogue(notes);
        if (catalogue == null) {
            return Map.of();
        }
        final List<EventType> documented = documentedOf(catalogue);
        final Map<String, List<String>> shared = DocumentedFlags.sharedValues(documented);
        final Map<String, Object> kept = JsonValues.mapOrEmpty(state(notes).get(UNVERIFIED));
        final Map<String, String> out = new LinkedHashMap<>();
        for (final EventType type : documented) {
            final List<String> said = new ArrayList<>();
            if (shared.containsKey(type.typeId())) {
                said.add("its value is shared with " + String.join(", ", shared.get(type.typeId())) + " and nothing "
                         + "given tells them apart: never translated by that value alone");
            }
            final Map<String, Object> flagged = JsonValues.mapOrEmpty(kept.get(type.typeId()));
            if (Boolean.TRUE.equals(flagged.get(SHARED)) && !shared.containsKey(type.typeId())
                && type.recognisedBy().stream().anyMatch(DocumentedFlags::valueAlone)) {
                said.add("the manual documents its value for other event types too and nothing given tells them "
                         + "apart: never translated by that value alone");
            }
            DocumentedFlags.documentationErrors(type, documented).forEach(said::add);
            JsonValues.strings(flagged.get(NOTES)).stream().filter(note -> !said.contains(note)).forEach(said::add);
            if (!said.isEmpty()) {
                out.put(type.typeId(), String.join("; ", said));
            }
        }
        return out;
    }

    /// The documented event types never translated by their value alone: those sharing it with other documented types
    /// ([DocumentedFlags#sharedValues]), and those the manual's extraction says share it, while they are still
    /// recognised by it alone (no field given that tells them apart).
    ///
    /// @param notes The build's source notes, or null.
    /// @return Their TypeIds, in the catalogue's order.
    static List<String> sharedValues(final Map<String, Object> notes) {
        final Catalogue catalogue = notes == null
                ? null
                : SourceNotes.catalogue(notes);
        if (catalogue == null) {
            return List.of();
        }
        final List<EventType> documented = documentedOf(catalogue);
        final Map<String, List<String>> shared = DocumentedFlags.sharedValues(documented);
        final Map<String, Object> kept = JsonValues.mapOrEmpty(state(notes).get(UNVERIFIED));
        return documented.stream()
                .filter(type -> shared.containsKey(type.typeId())
                                || Boolean.TRUE.equals(JsonValues.mapOrEmpty(kept.get(type.typeId())).get(SHARED))
                                   && type.recognisedBy().stream().anyMatch(DocumentedFlags::valueAlone))
                .map(EventType::typeId)
                .toList();
    }

    // The catalogue's documented (or user-named) event types, not drop rules.
    private static List<EventType> documentedOf(final Catalogue catalogue) {
        return catalogue.eventTypes().stream()
                .filter(type -> EventType.searchedFor(type.basis()) && !type.drop())
                .toList();
    }

    // The manual's extraction's flags of the documented types (a shared value, a likely documentation error) kept in
    // the state; true if they changed.
    private static boolean flagged(final Map<String, Object> state,
                                   final Catalogue catalogue,
                                   final DocumentedManual manual) {
        final Map<String, Object> kept = JsonValues.mapOrEmpty(state.get(UNVERIFIED));
        final Map<String, Object> now = new LinkedHashMap<>();
        final List<EventType> documented = documentedOf(catalogue);
        for (final ExtractionEntry entry : manual.entries()) {
            if (!entry.unverified()) {
                continue;
            }
            documented.stream()
                    .filter(type -> DocumentedManual.testsFor(type, entry.value()))
                    .forEach(type -> {
                        final Map<String, Object> flags = new LinkedHashMap<>(JsonValues.mapOrEmpty(now.get(
                                type.typeId())));
                        if (entry.sharedValue()) {
                            flags.put(SHARED, true);
                        }
                        if (!entry.documentationError().isBlank()) {
                            final List<String> said = new ArrayList<>(JsonValues.strings(flags.get(NOTES)));
                            if (!said.contains(entry.documentationError())) {
                                said.add(entry.documentationError());
                            }
                            flags.put(NOTES, said);
                        }
                        now.put(type.typeId(), flags);
                    });
        }
        if (now.equals(kept) || now.isEmpty() && !manual.hasOutline()) {
            return false;
        }
        if (now.isEmpty()) {
            state.remove(UNVERIFIED);
        } else {
            state.put(UNVERIFIED, now);
        }
        return true;
    }

    /// @param notes The build's source notes, or null.
    /// @return The fields the label-to-field lookup names, in its order.
    static List<String> labelFields(final Map<String, Object> notes) {
        final List<String> out = new ArrayList<>();
        JsonValues.maps(state(notes).get(LABELS)).forEach(entry -> {
            final String field = JsonValues.text(entry.get("field"));
            if (!field.isBlank() && !out.contains(field)) {
                out.add(field);
            }
        });
        return out;
    }

    /// @param notes The build's source notes, or null.
    /// @return The texts of the documentation's pristine examples (each read as a record of the feed).
    static List<String> pristineExamples(final Map<String, Object> notes) {
        final List<String> out = new ArrayList<>();
        JsonValues.mapOrEmpty(state(notes).get(EXAMPLES)).values().forEach(examples -> JsonValues.maps(examples)
                .stream()
                .filter(example -> Boolean.TRUE.equals(example.get("pristine")))
                .forEach(example -> out.add(JsonValues.text(example.get("text")))));
        return out;
    }

    /// @param notes The build's source notes, or null.
    /// @return The fields the documentation's pristine examples name, as the feed's records are read; null where the
    /// documentation wasn't aligned (no documented step), so the draft checks nothing against them.
    static List<String> pristineFields(final Map<String, Object> notes) {
        if (JsonValues.strings(state(notes).get(ALIGNED)).isEmpty()) {
            return null;
        }
        final Set<String> out = new LinkedHashSet<>();
        JsonValues.mapOrEmpty(state(notes).get(EXAMPLES)).values().forEach(examples -> JsonValues.maps(examples)
                .stream()
                .filter(example -> Boolean.TRUE.equals(example.get("pristine")))
                .forEach(example -> out.addAll(JsonValues.strings(example.get("fields")))));
        return new ArrayList<>(out);
    }

    /// @param notes  The build's source notes, or null.
    /// @param typeId An event type's TypeId.
    /// @return True when the documentation has a pristine example of it that its conditions recognise.
    static boolean checkedByExample(final Map<String, Object> notes, final String typeId) {
        return JsonValues.maps(JsonValues.mapOrEmpty(state(notes).get(EXAMPLES)).get(typeId)).stream()
                .anyMatch(example -> Boolean.TRUE.equals(example.get("pristine"))
                                     && Boolean.TRUE.equals(example.get("recognised")));
    }

    // The held types of a catalogue, in its order.
    private static List<EventType> heldTypes(final Catalogue catalogue, final Set<String> held) {
        return catalogue.eventTypes().stream().filter(type -> held.contains(type.typeId())).toList();
    }

    // The first page of the documented types not aligned yet, if any.
    private static Optional<ManualPages.Page> unaligned(final List<EventType> unseen,
                                                        final Map<String, Object> state,
                                                        final DocumentedManual manual) {
        final Set<String> aligned = new LinkedHashSet<>(JsonValues.strings(state.get(ALIGNED)));
        final List<EventType> open = unseen.stream().filter(type -> !aligned.contains(type.typeId())).toList();
        return ManualPages.pages(open, manual).stream().findFirst().map(page -> counted(page, state, ALIGNING));
    }

    // The first page of what is left, numbered after the pages of the step done before it.
    private static ManualPages.Page counted(final ManualPages.Page page,
                                            final Map<String, Object> state,
                                            final String step) {
        return page.after((int) DocumentedSearch.number(JsonValues.mapOrEmpty(state.get(PAGES_DONE)).get(step)));
    }

    // A page of the step done (taken, before it is recorded): counted where more follow, the count let go after the
    // last.
    private static void pageDone(final Map<String, Object> state,
                                 final String step,
                                 final ManualPages.Page page) {
        final Map<String, Object> done = new LinkedHashMap<>(JsonValues.mapOrEmpty(state.get(PAGES_DONE)));
        if (page.more()) {
            done.put(step, page.number());
        } else {
            done.remove(step);
        }
        if (done.isEmpty()) {
            state.remove(PAGES_DONE);
        } else {
            state.put(PAGES_DONE, done);
        }
    }

    // A page in a few words for the agent and the user, or empty where there is only one page.
    private static String pageSaid(final ManualPages.Page page) {
        return page.paged()
                ? " (" + page.said() + ")"
                : "";
    }

    // Documented types merged with confirmed ones: each documented one taken out, the confirmed one's description
    // compared with the vendor's ([#described(EventType, EventType, CatalogueReading.Records, Map, List)]), recorded.
    private CatalogueEventTypesTool.Calling merge(final CatalogueEventTypesTool.Calling calling,
                                                  final Map<String, String> pairs,
                                                  final Map<String, Object> state,
                                                  final CatalogueReading.Records read,
                                                  final List<String> said) {
        final Map<String, EventType> byId = new LinkedHashMap<>();
        calling.catalogue().eventTypes().forEach(type -> byId.put(type.typeId(), type));
        final Map<String, Object> descriptions = JsonValues.deepCopy(new LinkedHashMap<>(JsonValues.mapOrEmpty(
                state.get(DESCRIPTIONS))));
        final List<EventType> types = new ArrayList<>();
        for (final EventType type : calling.catalogue().eventTypes()) {
            if (pairs.containsKey(type.typeId())) {
                continue;
            }
            final EventType documented = pairs.entrySet().stream()
                    .filter(pair -> pair.getValue().equals(type.typeId()))
                    .map(pair -> byId.get(pair.getKey()))
                    .filter(Objects::nonNull)
                    .findFirst()
                    .orElse(null);
            types.add(documented == null
                    ? type
                    : described(type, documented, read, descriptions, said));
        }
        if (!descriptions.isEmpty()) {
            state.put(DESCRIPTIONS, descriptions);
        }
        final Map<String, Object> mergedBefore = new LinkedHashMap<>(JsonValues.mapOrEmpty(state.get(MERGED)));
        mergedBefore.putAll(pairs);
        state.put(MERGED, mergedBefore);
        final Catalogue catalogue = calling.catalogue().withEventTypes(types);
        record(calling, catalogue, state);
        return calling.with(notes.notesOf(calling.build()), catalogue);
    }

    // The documented types laid beside the confirmed ones, for the agent to align.
    private Map<String, Object> alignmentAsked(final CatalogueEventTypesTool.Calling calling,
                                               final CatalogueReading.Records read,
                                               final ManualPages.Page page,
                                               final int unseen,
                                               final List<EventType> confirmed,
                                               final List<String> merged,
                                               final Map<String, Object> state) {
        final Map<String, Object> result = new LinkedHashMap<>();
        result.put(STATUS, "documented_step");
        if (!merged.isEmpty()) {
            result.put(MERGED, merged);
        }
        // The merged types whose description differs from the vendor's: the agent suggests one for each with its
        // alignment, asked once.
        final Map<String, Object> descriptions = JsonValues.deepCopy(new LinkedHashMap<>(JsonValues.mapOrEmpty(
                state.get(DESCRIPTIONS))));
        final List<String> differ = open(calling, descriptions);
        if (!differ.isEmpty()) {
            differ.forEach(typeId -> description(descriptions, typeId).put(ASKED, true));
            state.put(DESCRIPTIONS, descriptions);
            record(calling, calling.catalogue(), state);
            result.put(DIFFER, differ.stream().map(typeId -> differSaid(typeId, description(descriptions, typeId)))
                    .toList());
        }
        if (page.paged()) {
            result.put(PAGE, page.said());
        }
        result.putAll(DocumentedReconcile.layout(page.types(), confirmed, read.sample()));
        result.put("confirmed", confirmed.stream().map(EventType::typeId).toList());
        result.put(HINT, "The sampled event types are confirmed. " + unseen + " documented event type(s) have "
                         + "no record in the sample" + (page.paged()
                ? "; " + page.types().size() + " of them on this " + page.said() + ", each page aligned "
                  + "before the next is laid out (only this page's types in same and examples; labels on any page)"
                : "") + " (documented: each with the sampled values closest to its "
                         + "conditions'). Align the documentation with what the records hold, then call "
                         + ToolName.CATALOGUE_EVENT_TYPES.id() + " confirm=true " + ALIGNMENT_ARG + "={same: "
                         + "[{documented, sampled}] for a documented type that is a confirmed one by another name "
                         + "(put to the user in one form), labels: [{label, field}] for each field label the "
                         + "documentation uses that a record field holds (by its values, then its name, then its "
                         + "section), the field as record_fields names it (e.g. 'Subject: Account Name' -> "
                         + "EventData/Data[@Name='SubjectUserName']), examples: [{type_id, "
                         + "text}] for each example of a documented type the documentation gives (a raw line, or "
                         + "what an annotated or reformatted one shows), read as the feed's records are"
                         + (differ.isEmpty()
                ? ""
                : ", " + DESCRIPTIONS_ARG_SAID) + "}; {} where there is nothing. The feed is then searched for "
                         + "those still unmatched.");
        result.put("next", CatalogueEventTypesTool.next(calling.build(), Map.of(CatalogueEventTypesTool.CONFIRM_ARG,
                true, ALIGNMENT_ARG, "<the alignment>"), page.more()
                ? "aligns this page; then the next is laid out"
                : "aligns them; then the feed is searched for the rest"));
        return result;
    }

    // The agent's alignment taken: its looser matches put to the user in one form and merged if agreed, the labels
    // and examples recorded (each example read as a record of the feed and checked); a result where the user must
    // be asked in the chat.
    private Aligned align(final CatalogueEventTypesTool.Calling calling,
                          final CatalogueReading.Records read,
                          final List<EventType> unseen,
                          final ManualPages.Page page,
                          final Map<String, Object> given,
                          final Map<String, Object> state,
                          final List<String> merged) {
        final Map<String, EventType> byId = new LinkedHashMap<>();
        calling.catalogue().eventTypes().forEach(type -> byId.put(type.typeId().toLowerCase(Locale.ROOT), type));
        final Map<String, String> same = new LinkedHashMap<>();
        for (final Map<String, Object> pair : JsonValues.maps(given.get("same"))) {
            final EventType documented = byId.get(JsonValues.text(pair.get("documented")).toLowerCase(Locale.ROOT));
            final EventType sampled = byId.get(JsonValues.text(pair.get("sampled")).toLowerCase(Locale.ROOT));
            if (documented == null || !unseen.contains(documented) || sampled == null || unseen.contains(sampled)) {
                throw new ToolRefusal(ALIGNMENT_ARG + ".same pairs a documented event type with no record in the "
                                      + "sample (documented) with a confirmed one: " + pair + " doesn't.");
            }
            if (!page.holds(documented)) {
                throw new ToolRefusal(notOnPage(documented, page));
            }
            same.put(documented.typeId(), sampled.typeId());
        }
        CatalogueEventTypesTool.Calling now = calling;
        if (!same.isEmpty()) {
            final Optional<Boolean> agreed = sameAgreed(calling, same);
            if (agreed.isEmpty()) {
                return new Aligned(calling, inChat(calling, SAME_QUESTION, sameMessage(same), same.keySet().stream()
                        .map(byId::get).filter(Objects::nonNull).toList(), "merge or apart"));
            }
            if (agreed.get()) {
                same.forEach((documented, sampled) -> merged.add(documented + " is " + sampled + ": merged, as the "
                                                                + "user agreed"));
                now = merge(now, same, state, read, merged);
            }
        }
        final List<Map<String, Object>> labels = new ArrayList<>();
        final Set<String> recordFields = new LinkedHashSet<>(JsonValues.strings(DocumentedReconcile.layout(
                List.of(), List.of(), read.sample()).get("record_fields")).stream()
                .map(line -> line.contains(": ")
                        ? line.substring(0, line.indexOf(": "))
                        : line)
                .toList());
        final Map<String, Object> examples = new LinkedHashMap<>(JsonValues.mapOrEmpty(state.get(EXAMPLES)));
        final List<String> examplesSaid = new ArrayList<>();
        final Set<String> exampleFields = new LinkedHashSet<>();
        for (final Map<String, Object> example : JsonValues.maps(given.get(EXAMPLES))) {
            final EventType type = byId.get(JsonValues.text(example.get("type_id")).toLowerCase(Locale.ROOT));
            final String text = JsonValues.text(example.get("text"));
            if (type == null || !unseen.contains(type) || text.isBlank()) {
                throw new ToolRefusal(ALIGNMENT_ARG + ".examples are each {type_id of a documented event type with no "
                                      + "record in the sample, text}: " + example + " isn't.");
            }
            if (!page.holds(type)) {
                throw new ToolRefusal(notOnPage(type, page));
            }
            final DocumentedReconcile.ExampleCheck checked = DocumentedReconcile.checkExample(type, exampleSample(
                    read, text));
            exampleFields.addAll(checked.fields());
            final Map<String, Object> kept = new LinkedHashMap<>();
            kept.put("text", text);
            kept.put("pristine", checked.pristine());
            kept.put("recognised", checked.recognised());
            kept.put("missing_fields", checked.missingFields());
            kept.put("fields", checked.fields());
            final List<Map<String, Object>> ofType = new ArrayList<>(JsonValues.maps(examples.get(type.typeId())));
            ofType.add(kept);
            examples.put(type.typeId(), ofType);
            examplesSaid.add(type.typeId() + ": " + exampleSaid(checked));
        }
        final List<String> labelsSaid = new ArrayList<>();
        for (final Map<String, Object> label : JsonValues.maps(given.get(LABELS))) {
            final String labelText = JsonValues.text(label.get("label"));
            final String givenField = JsonValues.text(label.get("field"));
            final String field = labelField(labelText, givenField, recordFields, exampleFields, labelsSaid);
            final Map<String, Object> entry = new LinkedHashMap<>();
            entry.put("label", labelText);
            entry.put("field", field);
            entry.put("in", recordFields.contains(field)
                    ? "records"
                    : exampleFields.contains(field)
                            ? "example"
                            : "neither");
            labels.add(entry);
        }
        final List<Map<String, Object>> lookup = new ArrayList<>(JsonValues.maps(state.get(LABELS)));
        // A label given again on a later page, to the same field, is kept once.
        labels.stream().filter(label -> !lookup.contains(label)).forEach(lookup::add);
        state.put(LABELS, lookup);
        state.put(EXAMPLES, examples);
        final Set<String> aligned = new LinkedHashSet<>(JsonValues.strings(state.get(ALIGNED)));
        page.types().forEach(type -> aligned.add(type.typeId()));
        state.put(ALIGNED, new ArrayList<>(aligned));
        record(now, now.catalogue(), state);
        now = now.with(notes.notesOf(now.build()), now.catalogue());
        if (!examplesSaid.isEmpty()) {
            merged.add("Examples: " + String.join("; ", examplesSaid));
        }
        if (!labelsSaid.isEmpty()) {
            merged.add("Labels: " + String.join("; ", labelsSaid));
        }
        return new Aligned(now, null);
    }

    // A refusal of a documented type the alignment gives that is not on the page laid out.
    private static String notOnPage(final EventType type, final ManualPages.Page page) {
        return ALIGNMENT_ARG + " gives " + type.typeId() + ", which is not on the " + page.said() + " laid out: "
               + "give same and examples for this page's types only; its own page follows.";
    }

    // The field a label is given for: as given where the records or an example hold it; else the one field (of the
    // records, then the examples) whose last part is the given name, any case or punctuation, said as taken; else as
    // given, said as in neither with the fields ending in its name as the likely ones.
    private static String labelField(final String label,
                                     final String given,
                                     final Set<String> recordFields,
                                     final Set<String> exampleFields,
                                     final List<String> said) {
        if (recordFields.contains(given) || exampleFields.contains(given)) {
            return given;
        }
        // The same path but for its elements' namespace prefixes: the field as the records or the example name it.
        final List<String> same = new ArrayList<>(recordFields.stream()
                .filter(field -> DocumentedFields.plain(field).equals(DocumentedFields.plain(given)))
                .toList());
        if (same.isEmpty()) {
            same.addAll(exampleFields.stream()
                    .filter(field -> DocumentedFields.plain(field).equals(DocumentedFields.plain(given)))
                    .toList());
        }
        if (same.size() == 1) {
            said.add("'" + label + "' -> " + given + " taken as " + same.getFirst() + ", the same path as named");
            return same.getFirst();
        }
        final String name = DocumentedReconcile.normalised(DocumentedFields.lastPart(given));
        // Only a bare name (no path) is taken up by the one field ending in it: a path given stays as given.
        final boolean bare = !given.contains("/") && !given.contains(".");
        final List<String> ending = new ArrayList<>(endingIn(recordFields, name));
        if (ending.isEmpty()) {
            ending.addAll(endingIn(exampleFields, name));
        }
        if (bare && ending.size() == 1 && !name.isEmpty()) {
            said.add("'" + label + "' -> " + given + " taken as " + ending.getFirst() + ", the one field ending in "
                     + "that name");
            return ending.getFirst();
        }
        said.add("'" + label + "' -> " + given + " is in neither the records nor a pristine example"
                 + (ending.isEmpty() || name.isEmpty()
                ? ""
                : "; likely one of " + String.join(", ", ending))
                 + ": give the field as record_fields names it");
        return given;
    }

    // The fields whose last part is the name, normalised.
    private static List<String> endingIn(final Set<String> fields, final String name) {
        return fields.stream()
                .filter(field -> DocumentedReconcile.normalised(DocumentedFields.lastPart(field)).equals(name))
                .toList();
    }

    // The user's answer to the agent's looser matches: one form for all; empty where it must be asked in the chat.
    private Optional<Boolean> sameAgreed(final CatalogueEventTypesTool.Calling calling,
                                         final Map<String, String> same) {
        final Object given = AbstractBuiltInTool.argsMap(calling.call()).get(ARG);
        if (given != null && consent.takesChatAnswer(calling.context(), ToolName.CATALOGUE_EVENT_TYPES.id(),
                SAME_QUESTION)) {
            final String plain = String.valueOf(given).strip().toLowerCase(Locale.ROOT);
            if (!List.of("merge", "apart").contains(plain)) {
                throw new ToolRefusal(ARG + " is the user's answer: merge or apart, not '" + given + "'.");
            }
            return Optional.of("merge".equals(plain));
        }
        final Optional<String> chosen = consent.choose(calling.call(), calling.context().formTitled(
                "Documented types"), ToolName.CATALOGUE_EVENT_TYPES.id(), sameMessage(same), List.of(MERGE_OPTION,
                APART_OPTION), SAME_QUESTION);
        return chosen.map(MERGE_OPTION::equals);
    }

    private static String sameMessage(final Map<String, String> same) {
        final List<String> lines = new ArrayList<>();
        same.forEach((documented, sampled) -> lines.add(documented + " (documented) is " + sampled));
        return "The documentation names " + same.size() + " event type(s) the sample holds under another name:\n"
               + Consent.firstLines(lines, "the list in the chat") + "\nAre they the same event types?";
    }

    // --------------------------------------------------------------------------------
    // The descriptions of merged event types


    /// @param notes The build's source notes, or null.
    /// @return The event types whose Description is the chosen text, fixed, in place of their records' message (the
    /// user chose the vendor's description, or the agent's suggestion, over the message logged).
    static List<String> fixedDescriptions(final Map<String, Object> notes) {
        return JsonValues.strings(state(notes).get(FIXED_DESCRIPTIONS));
    }

    /// @param notes     The build's source notes, or null.
    /// @param catalogue The catalogue as it stands.
    /// @return True while a merged event type's description that differs from the vendor's is not chosen yet: the
    /// documented step goes on until the user has chosen.
    static boolean descriptionsOpen(final Map<String, Object> notes, final Catalogue catalogue) {
        return JsonValues.mapOrEmpty(state(notes).get(DESCRIPTIONS)).entrySet().stream()
                .anyMatch(entry -> JsonValues.mapOrEmpty(entry.getValue()).get(CHOSEN) == null
                                   && catalogue.eventType(entry.getKey()) != null);
    }

    // The agent's suggested descriptions checked before anything is done: each {type_id of an event type of the
    // catalogue, suggested}.
    private static void suggestionsGiven(final CatalogueEventTypesTool.Calling calling) {
        final Map<String, Object> alignment = JsonValues.mapOrEmpty(AbstractBuiltInTool.argsMap(calling.call())
                .get(ALIGNMENT_ARG));
        for (final Map<String, Object> given : JsonValues.maps(alignment.get(DESCRIPTIONS))) {
            final String typeId = JsonValues.text(given.get("type_id"));
            if (calling.catalogue().eventTypes().stream().noneMatch(type -> type.typeId().equalsIgnoreCase(typeId))
                || JsonValues.text(given.get(SUGGESTED)).isBlank()) {
                throw new ToolRefusal(ALIGNMENT_ARG + ".descriptions are each {type_id of a merged event type in "
                                      + DIFFER + ", suggested}: " + given + " isn't.");
            }
        }
    }

    // A confirmed event type merged with a documented one, its description compared with the vendor's by where it
    // comes from: the records' own message where it varies is kept, not compared; a message every record has the
    // same of, or the confirmed text, is kept where it is the vendor's but for punctuation, case or spacing (taken
    // where the type had none), else put to the user, kept until they choose.
    private static EventType described(final EventType type,
                                       final EventType documented,
                                       final CatalogueReading.Records read,
                                       final Map<String, Object> descriptions,
                                       final List<String> said) {
        final String vendor = NullSafe.nonBlankStringElse(documented.description(), documented.title());
        if (NullSafe.isBlankString(vendor)) {
            return type;
        }
        final DocumentedReconcile.DescriptionSource source = read == null
                ? DocumentedReconcile.DescriptionSource.FIXED
                : DocumentedReconcile.descriptionSource(type, read.sample(), JsonValues.mapOrEmpty(NullSafe.map(
                        read.draft()).get("mapping")));
        if (source.varies()) {
            said.add(type.typeId() + "'s description is its records' own message (" + source.field() + "), which "
                     + "varies: kept, not compared with the vendor's");
            return type;
        }
        final String current = source.fixed()
                ? type.description()
                : source.value();
        if (NullSafe.isBlankString(current)) {
            said.add(type.typeId() + " takes the vendor's description: it had none");
            return type.withDescription(vendor);
        }
        if (DocumentedReconcile.normalised(current).equals(DocumentedReconcile.normalised(vendor))) {
            said.add(type.typeId() + "'s description kept: the vendor's but for punctuation, case or spacing");
            return type;
        }
        final Map<String, Object> entry = new LinkedHashMap<>();
        entry.put(FROM, source.fixed()
                ? FROM_CATALOGUE
                : FROM_LOGGED);
        if (!source.fixed()) {
            entry.put(MESSAGE_FIELD, source.field());
        }
        entry.put(CURRENT, current);
        entry.put(VENDOR, vendor);
        descriptions.put(type.typeId(), entry);
        said.add(type.typeId() + "'s description differs from the vendor's: put to the user");
        return type;
    }

    // The merged types whose description differs from the vendor's, not chosen yet: the agent's suggestions taken
    // (asked for once where none were given), then all put to the user in one form, a row each (one choice for all
    // where there are more than a form holds), and the choices applied. A result where the agent or the user must be
    // asked.
    private Aligned described(final CatalogueEventTypesTool.Calling calling,
                              final Map<String, Object> state,
                              final List<String> merged) {
        final Map<String, Object> descriptions = JsonValues.deepCopy(new LinkedHashMap<>(JsonValues.mapOrEmpty(
                state.get(DESCRIPTIONS))));
        final List<String> open = open(calling, descriptions);
        if (open.isEmpty()) {
            return new Aligned(calling, null);
        }
        final Object alignment = AbstractBuiltInTool.argsMap(calling.call()).get(ALIGNMENT_ARG);
        for (final Map<String, Object> given : JsonValues.maps(JsonValues.mapOrEmpty(alignment).get(DESCRIPTIONS))) {
            final String typeId = JsonValues.text(given.get("type_id"));
            // A suggestion for a type whose description turned out the vendor's is passed over.
            open.stream().filter(one -> one.equalsIgnoreCase(typeId)).findFirst().ifPresent(one -> description(
                    descriptions, one).put(SUGGESTED, JsonValues.text(given.get(SUGGESTED)).strip()));
        }
        if (alignment != null) {
            open.forEach(typeId -> description(descriptions, typeId).put(ASKED, true));
        }
        final List<String> unasked = open.stream()
                .filter(typeId -> !Boolean.TRUE.equals(description(descriptions, typeId).get(ASKED)))
                .toList();
        state.put(DESCRIPTIONS, descriptions);
        if (!unasked.isEmpty()) {
            unasked.forEach(typeId -> description(descriptions, typeId).put(ASKED, true));
            record(calling, calling.catalogue(), state);
            return new Aligned(calling, suggestionsAsked(calling, descriptions, unasked, merged));
        }
        final String table = descriptionsTable(open, descriptions);
        final String message = open.size() + " merged event type(s) have a description that differs from the "
                               + "vendor's (table above). Choose the current one, the vendor's or the suggested "
                               + "one for each.";
        final ShownAgain.Asking asking = asking(calling, DESCRIPTIONS_QUESTION, DESCRIPTIONS_SHOWN, table, message,
                "a short form asks the user which description to keep for each.");
        if (asking.showsFirst()) {
            record(calling, calling.catalogue(), state);
            final Map<String, Object> showing = new LinkedHashMap<>(asking.showing());
            if (!merged.isEmpty()) {
                showing.put(MERGED, merged);
            }
            return new Aligned(calling, showing);
        }
        final boolean answeredInChat = AbstractBuiltInTool.argsMap(calling.call()).get(ARG) != null
                                       && consent.takesChatAnswer(calling.context(),
                ToolName.CATALOGUE_EVENT_TYPES.id(), DESCRIPTIONS_QUESTION);
        final Optional<Map<String, String>> chosen = descriptionChoices(calling, asking.message(), open, descriptions);
        if (chosen.isEmpty()) {
            record(calling, calling.catalogue(), state);
            final Map<String, Object> result = inChat(calling, DESCRIPTIONS_QUESTION, open.size() + " merged event "
                    + "type(s) have a description that differs from the vendor's:\n" + table + "\nChoose the current "
                    + "one, the vendor's or the suggested one for each.", open.stream()
                    .map(typeId -> calling.catalogue().eventType(typeId)).filter(Objects::nonNull).toList(),
                    "current, vendor or suggested (all of them), or '<TypeId>=current|vendor|suggested, ...' for "
                    + "each");
            result.put(DIFFER, open.stream().map(typeId -> differSaid(typeId, description(descriptions, typeId)))
                    .toList());
            if (!merged.isEmpty()) {
                result.put(MERGED, merged);
            }
            return new Aligned(calling, result);
        }
        final Set<String> fixed = new LinkedHashSet<>(JsonValues.strings(state.get(FIXED_DESCRIPTIONS)));
        final Map<String, String> texts = new LinkedHashMap<>();
        chosen.get().forEach((typeId, choice) -> {
            final Map<String, Object> entry = description(descriptions, typeId);
            entry.put(CHOSEN, choice);
            final boolean logged = FROM_LOGGED.equals(entry.get(FROM));
            if (CURRENT.equals(choice)) {
                fixed.remove(typeId);
                merged.add(typeId + "'s description: the current one kept, as the user chose" + (logged
                        ? " (its records' message)"
                        : ""));
                return;
            }
            texts.put(typeId, JsonValues.text(entry.get(choice)));
            if (logged) {
                fixed.add(typeId);
            }
            merged.add(typeId + "'s description: " + (VENDOR.equals(choice)
                    ? "the vendor's"
                    : "the suggested one") + ", as the user chose" + (logged
                    ? ", written as fixed text in place of its records' message (" + entry.get(MESSAGE_FIELD)
                      + "), which is kept as Data"
                    : ""));
        });
        final Catalogue catalogue = calling.catalogue().withEventTypes(calling.catalogue().eventTypes().stream()
                .map(type -> texts.containsKey(type.typeId())
                        ? type.withDescription(texts.get(type.typeId()))
                        : type)
                .toList());
        state.put(DESCRIPTIONS, descriptions);
        state.put(FIXED_DESCRIPTIONS, new ArrayList<>(fixed));
        record(calling, catalogue, state);
        if (answeredInChat) {
            return new Aligned(calling, chosenInChat(calling, merged, "descriptions"));
        }
        return new Aligned(calling.with(notes.notesOf(calling.build()), catalogue), null);
    }

    // The call's result once the user's answer in the chat is taken: the call stops there, so the answer
    // (`documented=`) isn't taken for the question that follows too.
    private static Map<String, Object> chosenInChat(final CatalogueEventTypesTool.Calling calling,
                                                    final List<String> merged,
                                                    final String chosen) {
        final Map<String, Object> result = new LinkedHashMap<>();
        result.put(STATUS, "documented_" + chosen + "_chosen");
        result.put(MERGED, merged);
        result.put(HINT, "The user chose the " + chosen + ". Next: " + ToolName.CATALOGUE_EVENT_TYPES.id()
                         + " confirm=true goes on with the documented event types.");
        result.put("next", CatalogueEventTypesTool.next(calling.build(), Map.of(
                CatalogueEventTypesTool.CONFIRM_ARG, true), "goes on with the documented event types"));
        return result;
    }

    // --------------------------------------------------------------------------------
    // The event types the manual's sections describe differently


    // The documented types two sections of the manual describe differently, not chosen yet: the agent's suggestions
    // taken (asked for once where none were given), then all put to the user in one table and form, a row each (one
    // choice for all where there are more than a form holds), and the choices applied. A result where the agent or
    // the user must be asked.
    private Aligned conflicted(final CatalogueEventTypesTool.Calling calling,
                               final Map<String, Object> state,
                               final Set<String> heldIds,
                               final DocumentedManual manual,
                               final List<String> merged) {
        final Map<String, Object> conflicts = JsonValues.deepCopy(new LinkedHashMap<>(JsonValues.mapOrEmpty(
                state.get(CONFLICTS))));
        final List<EventType> held = heldTypes(calling.catalogue(), heldIds);
        for (final SectionConflicts.Conflict conflict : SectionConflicts.of(manual)) {
            held.stream()
                    .filter(type -> DocumentedManual.testsFor(type, conflict.value()))
                    .findFirst()
                    .filter(type -> !conflicts.containsKey(type.typeId()))
                    .ifPresent(type -> conflicts.put(type.typeId(), conflictEntry(conflict, manual)));
        }
        final List<String> open = conflicts.keySet().stream()
                .filter(typeId -> description(conflicts, typeId).get(CHOSEN) == null
                                  && calling.catalogue().eventType(typeId) != null)
                .toList();
        if (open.isEmpty()) {
            return new Aligned(calling, null);
        }
        final Object alignment = AbstractBuiltInTool.argsMap(calling.call()).get(ALIGNMENT_ARG);
        for (final Map<String, Object> given : JsonValues.maps(JsonValues.mapOrEmpty(alignment).get(CONFLICTS_ARG))) {
            final String typeId = JsonValues.text(given.get("type_id"));
            final String suggested = JsonValues.text(given.get(SUGGESTED)).strip();
            if (typeId.isBlank() || suggested.isBlank()) {
                throw new ToolRefusal(ALIGNMENT_ARG + "." + CONFLICTS_ARG + " are each {type_id of an event type in "
                                      + CONFLICTING + ", suggested}: " + given + " isn't.");
            }
            // A suggestion for a type chosen already, or not in conflict, is passed over.
            open.stream().filter(one -> one.equalsIgnoreCase(typeId)).findFirst().ifPresent(one -> description(
                    conflicts, one).put(SUGGESTED, suggested));
        }
        // Asked for once: a type the agent suggested a text for unasked isn't asked again.
        final List<String> unasked = open.stream()
                .filter(typeId -> !Boolean.TRUE.equals(description(conflicts, typeId).get(ASKED))
                                  && description(conflicts, typeId).get(SUGGESTED) == null)
                .toList();
        state.put(CONFLICTS, conflicts);
        if (!unasked.isEmpty()) {
            unasked.forEach(typeId -> description(conflicts, typeId).put(ASKED, true));
            record(calling, calling.catalogue(), state);
            return new Aligned(calling, conflictSuggestionsAsked(calling, conflicts, unasked, merged));
        }
        final String table = conflictsTable(open, conflicts);
        final String message = open.size() + " event type(s) are described differently by sections of the manual "
                               + "(table above). Choose a section's text or the suggested one for each.";
        final ShownAgain.Asking asking = asking(calling, CONFLICTS_QUESTION, CONFLICTS_SHOWN, table, message,
                "a short form asks the user which text to keep for each.");
        if (asking.showsFirst()) {
            record(calling, calling.catalogue(), state);
            final Map<String, Object> showing = new LinkedHashMap<>(asking.showing());
            if (!merged.isEmpty()) {
                showing.put(MERGED, merged);
            }
            return new Aligned(calling, showing);
        }
        final boolean answeredInChat = AbstractBuiltInTool.argsMap(calling.call()).get(ARG) != null
                                       && consent.takesChatAnswer(calling.context(),
                ToolName.CATALOGUE_EVENT_TYPES.id(), CONFLICTS_QUESTION);
        final Optional<Map<String, String>> chosen = conflictChoices(calling, asking.message(), open, conflicts);
        if (chosen.isEmpty()) {
            record(calling, calling.catalogue(), state);
            final Map<String, Object> result = inChat(calling, CONFLICTS_QUESTION, open.size() + " event type(s) "
                    + "are described differently by sections of the manual:\n" + table + "\nChoose a section's text "
                    + "or the suggested one for each.", open.stream()
                    .map(typeId -> calling.catalogue().eventType(typeId)).filter(Objects::nonNull).toList(),
                    "suggested or first (all of them), or '<TypeId>=suggested|<section id>, ...' for each");
            result.put(CONFLICTING, open.stream().map(typeId -> conflictSaid(typeId, description(conflicts,
                    typeId))).toList());
            if (!merged.isEmpty()) {
                result.put(MERGED, merged);
            }
            return new Aligned(calling, result);
        }
        final Map<String, EventType> chosenTypes = new LinkedHashMap<>();
        chosen.get().forEach((typeId, choice) -> {
            final Map<String, Object> entry = description(conflicts, typeId);
            entry.put(CHOSEN, choice);
            final EventType type = calling.catalogue().eventType(typeId);
            if (SUGGESTED.equals(choice)) {
                chosenTypes.put(typeId, type.withDescription(JsonValues.text(entry.get(SUGGESTED))));
                merged.add(typeId + "'s text: the suggested one, as the user chose");
                return;
            }
            final Map<String, Object> text = sectionText(entry, choice);
            final String title = JsonValues.text(text.get("title"));
            final String description = JsonValues.text(text.get("description"));
            chosenTypes.put(typeId, type.copy()
                    .title(title.isBlank()
                            ? type.title()
                            : title)
                    .description(description.isBlank()
                            ? NullSafe.nonBlankStringElse(title, type.description())
                            : description)
                    .build());
            merged.add(typeId + "'s text: section " + choice + "'s (" + text.get(HEADING) + "), as the user chose");
        });
        final Catalogue catalogue = calling.catalogue().withEventTypes(calling.catalogue().eventTypes().stream()
                .map(type -> chosenTypes.getOrDefault(type.typeId(), type))
                .toList());
        state.put(CONFLICTS, conflicts);
        record(calling, catalogue, state);
        if (answeredInChat) {
            return new Aligned(calling, chosenInChat(calling, merged, "texts"));
        }
        return new Aligned(calling.with(notes.notesOf(calling.build()), catalogue), null);
    }

    // A conflict as kept in the state: its value and each section's text.
    private static Map<String, Object> conflictEntry(final SectionConflicts.Conflict conflict,
                                                     final DocumentedManual manual) {
        final List<Map<String, Object>> texts = new ArrayList<>();
        for (final ExtractionEntry entry : conflict.entries()) {
            final Map<String, Object> text = new LinkedHashMap<>();
            text.put(SECTION, entry.section());
            text.put(HEADING, manual.section(entry.section())
                    .map(section -> section.title().isBlank()
                            ? section.id()
                            : section.title())
                    .orElse(entry.section()));
            text.put("title", entry.title());
            text.put("description", entry.description());
            text.put(LABELS, entry.labels());
            texts.add(text);
        }
        final Map<String, Object> out = new LinkedHashMap<>();
        out.put(VALUE, conflict.value());
        out.put(TEXTS, texts);
        return out;
    }

    // A section's text of a conflict, by the section's id (any case); the first section's for `first`.
    private static Map<String, Object> sectionText(final Map<String, Object> entry, final String section) {
        final List<Map<String, Object>> texts = JsonValues.maps(entry.get(TEXTS));
        if (FIRST.equals(section)) {
            return texts.getFirst();
        }
        return texts.stream()
                .filter(text -> JsonValues.text(text.get(SECTION)).equalsIgnoreCase(section))
                .findFirst()
                .orElseThrow(() -> new ToolRefusal(ARG + ": " + entry.get(VALUE) + " is described in sections "
                                                   + texts.stream().map(text -> text.get(SECTION)).toList()
                                                   + ", not " + section + "."));
    }

    // A section's text in a line: its title, description and labels.
    private static String textSaid(final Map<String, Object> text) {
        final String title = JsonValues.text(text.get("title"));
        final String description = JsonValues.text(text.get("description"));
        final List<String> labels = JsonValues.strings(text.get(LABELS));
        return title + (description.isBlank()
                ? ""
                : (title.isBlank()
                        ? ""
                        : ": ") + description) + (labels.isEmpty()
                ? ""
                : " (labels: " + String.join(", ", labels) + ")");
    }

    // A conflict in a line, for the agent.
    private static String conflictSaid(final String typeId, final Map<String, Object> entry) {
        return typeId + " (" + entry.get(VALUE) + "): " + String.join("; ", JsonValues.maps(entry.get(TEXTS))
                .stream()
                .map(text -> text.get(SECTION) + " '" + ToolText.head(textSaid(text), DESCRIPTION_SAID) + "'")
                .toList());
    }

    // The agent asked for its suggested texts, where it gave none.
    private static Map<String, Object> conflictSuggestionsAsked(final CatalogueEventTypesTool.Calling calling,
                                                                final Map<String, Object> conflicts,
                                                                final List<String> typeIds,
                                                                final List<String> merged) {
        final Map<String, Object> result = new LinkedHashMap<>();
        result.put(STATUS, "documented_conflicts");
        if (!merged.isEmpty()) {
            result.put(MERGED, merged);
        }
        result.put(CONFLICTING, typeIds.stream().map(typeId -> conflictSaid(typeId, description(conflicts,
                typeId))).toList());
        result.put(HINT, "Sections of the manual describe these event types differently (" + CONFLICTING + "): "
                         + "each is kept once. Call " + ToolName.CATALOGUE_EVENT_TYPES.id() + " confirm=true "
                         + ALIGNMENT_ARG + "={" + CONFLICTS_ARG_SAID + "}; the user then chooses in one form.");
        result.put("next", CatalogueEventTypesTool.next(calling.build(), Map.of(CatalogueEventTypesTool.CONFIRM_ARG,
                true, ALIGNMENT_ARG, "{conflicts: [...]}"), "takes the suggestions; then puts the texts to the "
                                                            + "user"));
        return result;
    }

    // The differing texts as the table shown before their form: a row a section's text, then the suggested one.
    private static String conflictsTable(final List<String> typeIds, final Map<String, Object> conflicts) {
        final List<String> lines = new ArrayList<>();
        lines.add("### Event types the manual's sections describe differently (" + typeIds.size() + ")");
        lines.add("");
        lines.add("One text is kept for each.");
        lines.add("");
        lines.add("| Event type | Section | Text |");
        lines.add("| --- | --- | --- |");
        typeIds.forEach(typeId -> {
            final Map<String, Object> entry = description(conflicts, typeId);
            String first = "`" + CatalogueTables.cell(typeId) + "` (" + CatalogueTables.cell(JsonValues.text(
                    entry.get(VALUE))) + ")";
            for (final Map<String, Object> text : JsonValues.maps(entry.get(TEXTS))) {
                lines.add("| " + first + " | " + CatalogueTables.cell(text.get(SECTION) + ": " + text.get(HEADING))
                          + " | " + CatalogueTables.cell(textSaid(text)) + " |");
                first = "";
            }
            if (entry.get(SUGGESTED) != null) {
                lines.add("|  | Suggested | " + CatalogueTables.cell(JsonValues.text(entry.get(SUGGESTED))) + " |");
            }
        });
        return String.join("\n", lines);
    }

    // The user's choice for each conflict: in the chat where no form could ask it, else in one form (a row each where
    // a form holds them all, else one choice for all); empty where it must be asked in the chat. Each choice is
    // `suggested` or a section's id.
    private Optional<Map<String, String>> conflictChoices(final CatalogueEventTypesTool.Calling calling,
                                                          final String message,
                                                          final List<String> typeIds,
                                                          final Map<String, Object> conflicts) {
        final ToolCall call = calling.call();
        final ToolCallContext context = calling.context();
        final Object given = AbstractBuiltInTool.argsMap(call).get(ARG);
        if (given != null && consent.takesChatAnswer(context, ToolName.CATALOGUE_EVENT_TYPES.id(),
                CONFLICTS_QUESTION)) {
            return Optional.of(conflictsInChat(given, typeIds, conflicts));
        }
        final Map<String, String> out = new LinkedHashMap<>();
        if (typeIds.size() <= ElicitationSchema.MAX_FIELDS) {
            final Map<String, Consent.Question> questions = new LinkedHashMap<>();
            final Map<String, Map<String, String>> sectionsByOption = new LinkedHashMap<>();
            typeIds.forEach(typeId -> {
                final Map<String, Object> entry = description(conflicts, typeId);
                final Map<String, String> options = new LinkedHashMap<>();
                if (entry.get(SUGGESTED) != null) {
                    options.put(SUGGESTED_OPTION, SUGGESTED);
                }
                JsonValues.maps(entry.get(TEXTS)).forEach(text -> options.put("Section " + text.get(SECTION) + ": "
                                                                              + ToolText.head(JsonValues.text(
                        text.get(HEADING)), HEADING_SAID), JsonValues.text(text.get(SECTION))));
                sectionsByOption.put(typeId, options);
                questions.put(typeId, new Consent.Question(typeId, List.copyOf(options.keySet())));
            });
            final Optional<Map<String, String>> picked = consent.chooseEach(call, context.formTitled(
                    "Documented types"), ToolName.CATALOGUE_EVENT_TYPES.id(), message, questions);
            if (picked.isEmpty()) {
                return Optional.empty();
            }
            picked.get().forEach((typeId, option) -> out.put(typeId, sectionsByOption.get(typeId).get(option)));
            return out.size() == typeIds.size()
                    ? Optional.of(out)
                    : Optional.empty();
        }
        final boolean anySuggested = typeIds.stream()
                .anyMatch(typeId -> description(conflicts, typeId).get(SUGGESTED) != null);
        final List<String> options = new ArrayList<>();
        if (anySuggested) {
            options.add(ALL_SUGGESTED);
        }
        options.addAll(List.of(ALL_FIRST, EACH_OPTION));
        final Optional<String> chosen = consent.choose(call, context.formTitled("Documented types"),
                ToolName.CATALOGUE_EVENT_TYPES.id(), message, options, CONFLICTS_QUESTION);
        if (chosen.isEmpty() || EACH_OPTION.equals(chosen.get())) {
            // A row each is more than a form holds: asked in the chat.
            return Optional.empty();
        }
        typeIds.forEach(typeId -> {
            final Map<String, Object> entry = description(conflicts, typeId);
            out.put(typeId, ALL_SUGGESTED.equals(chosen.get()) && entry.get(SUGGESTED) != null
                    ? SUGGESTED
                    : JsonValues.text(JsonValues.maps(entry.get(TEXTS)).getFirst().get(SECTION)));
        });
        return Optional.of(out);
    }

    // The user's choices in the chat: one for all (suggested, or first), or one each (suggested, or a section's id);
    // the suggested one only where there is one.
    private static Map<String, String> conflictsInChat(final Object given,
                                                       final List<String> typeIds,
                                                       final Map<String, Object> conflicts) {
        final Set<String> allowed = new LinkedHashSet<>(List.of(SUGGESTED, FIRST));
        typeIds.forEach(typeId -> JsonValues.maps(description(conflicts, typeId).get(TEXTS))
                .forEach(text -> allowed.add(JsonValues.text(text.get(SECTION)).toLowerCase(Locale.ROOT))));
        final Map<String, String> out = new LinkedHashMap<>();
        inChatAnswers(given, typeIds, allowed).forEach((typeId, answer) -> {
            final Map<String, Object> entry = description(conflicts, typeId);
            if (SUGGESTED.equals(answer)) {
                if (entry.get(SUGGESTED) == null) {
                    throw new ToolRefusal(ARG + ": " + typeId + " has no suggested text: a section's id, as the user "
                                          + "said.");
                }
                out.put(typeId, SUGGESTED);
                return;
            }
            out.put(typeId, JsonValues.text(sectionText(entry, answer).get(SECTION)));
        });
        return out;
    }

    // The TypeIds of the differing descriptions not chosen yet whose type is in the catalogue, in order.
    private static List<String> open(final CatalogueEventTypesTool.Calling calling,
                                     final Map<String, Object> descriptions) {
        return descriptions.keySet().stream()
                .filter(typeId -> description(descriptions, typeId).get(CHOSEN) == null
                                  && calling.catalogue().eventType(typeId) != null)
                .toList();
    }

    // A differing description's entry, to change in place: the descriptions are a deep copy of those kept, each entry
    // a map of its own (one put in since, a copy put back).
    @SuppressWarnings("unchecked")
    private static Map<String, Object> description(final Map<String, Object> descriptions, final String typeId) {
        final Object kept = descriptions.get(typeId);
        if (kept instanceof LinkedHashMap<?, ?>) {
            return (Map<String, Object>) kept;
        }
        final Map<String, Object> entry = new LinkedHashMap<>(JsonValues.mapOrEmpty(kept));
        descriptions.put(typeId, entry);
        return entry;
    }

    // A differing description in a line, for the agent.
    private static String differSaid(final String typeId, final Map<String, Object> entry) {
        return typeId + ": current (" + (FROM_LOGGED.equals(entry.get(FROM))
                ? "logged in " + entry.get(MESSAGE_FIELD)
                : "confirmed") + ") '" + ToolText.head(JsonValues.text(entry.get(CURRENT)), DESCRIPTION_SAID)
               + "'; vendor '" + ToolText.head(JsonValues.text(entry.get(VENDOR)), DESCRIPTION_SAID) + "'";
    }

    // The agent asked for its suggested descriptions, where it gave none with its alignment.
    private static Map<String, Object> suggestionsAsked(final CatalogueEventTypesTool.Calling calling,
                                                        final Map<String, Object> descriptions,
                                                        final List<String> typeIds,
                                                        final List<String> merged) {
        final Map<String, Object> result = new LinkedHashMap<>();
        result.put(STATUS, "documented_descriptions");
        if (!merged.isEmpty()) {
            result.put(MERGED, merged);
        }
        result.put(DIFFER, typeIds.stream().map(typeId -> differSaid(typeId, description(descriptions, typeId)))
                .toList());
        result.put(HINT, "These merged event types' descriptions differ from the vendor's in more than punctuation, "
                         + "case or spacing (" + DIFFER + "). Call " + ToolName.CATALOGUE_EVENT_TYPES.id()
                         + " confirm=true " + ALIGNMENT_ARG + "={" + DESCRIPTIONS_ARG_SAID + "}; the user then "
                         + "chooses in one form.");
        result.put("next", CatalogueEventTypesTool.next(calling.build(), Map.of(CatalogueEventTypesTool.CONFIRM_ARG,
                true, ALIGNMENT_ARG, "{descriptions: [...]}"), "takes the suggestions; then puts the descriptions "
                                                                + "to the user"));
        return result;
    }

    // The differing descriptions as the table shown before their form.
    private static String descriptionsTable(final List<String> typeIds, final Map<String, Object> descriptions) {
        final List<String> lines = new ArrayList<>();
        lines.add("### Descriptions that differ from the vendor's (" + typeIds.size() + ")");
        lines.add("");
        lines.add("A logged message replaced by another text is written as fixed text, the message kept as Data.");
        lines.add("");
        lines.add("| Event type | Current | Vendor's | Suggested |");
        lines.add("| --- | --- | --- | --- |");
        typeIds.forEach(typeId -> {
            final Map<String, Object> entry = description(descriptions, typeId);
            lines.add("| `" + CatalogueTables.cell(typeId) + "` | " + (FROM_LOGGED.equals(entry.get(FROM))
                    ? "Logged: "
                    : "Confirmed: ") + CatalogueTables.cell(JsonValues.text(entry.get(CURRENT))) + " | "
                      + CatalogueTables.cell(JsonValues.text(entry.get(VENDOR))) + " | "
                      + CatalogueTables.cell(JsonValues.text(entry.get(SUGGESTED))) + " |");
        });
        return String.join("\n", lines);
    }

    // The user's choice for each differing description: in the chat where no form could ask it, else in one form (a
    // row each where a form holds them all, else one choice for all); empty where it must be asked in the chat.
    private Optional<Map<String, String>> descriptionChoices(final CatalogueEventTypesTool.Calling calling,
                                                             final String message,
                                                             final List<String> typeIds,
                                                             final Map<String, Object> descriptions) {
        final ToolCall call = calling.call();
        final ToolCallContext context = calling.context();
        final Object given = AbstractBuiltInTool.argsMap(call).get(ARG);
        if (given != null && consent.takesChatAnswer(context, ToolName.CATALOGUE_EVENT_TYPES.id(),
                DESCRIPTIONS_QUESTION)) {
            return Optional.of(descriptionsInChat(given, typeIds, descriptions));
        }
        final Map<String, String> out = new LinkedHashMap<>();
        if (typeIds.size() <= ElicitationSchema.MAX_FIELDS) {
            final Map<String, Consent.Question> questions = new LinkedHashMap<>();
            typeIds.forEach(typeId -> questions.put(typeId, new Consent.Question(typeId, rowOptions(description(
                    descriptions, typeId)))));
            final Optional<Map<String, String>> picked = consent.chooseEach(call, context.formTitled(
                    "Documented types"), ToolName.CATALOGUE_EVENT_TYPES.id(), message, questions);
            if (picked.isEmpty()) {
                return Optional.empty();
            }
            picked.get().forEach((typeId, option) -> out.put(typeId, choiceOf(option)));
            return out.size() == typeIds.size()
                    ? Optional.of(out)
                    : Optional.empty();
        }
        final boolean anySuggested = typeIds.stream()
                .anyMatch(typeId -> description(descriptions, typeId).get(SUGGESTED) != null);
        final List<String> options = new ArrayList<>();
        if (anySuggested) {
            options.add(ALL_SUGGESTED);
        }
        options.addAll(List.of(ALL_CURRENT, ALL_VENDOR, EACH_OPTION));
        final Optional<String> chosen = consent.choose(call, context.formTitled("Documented types"),
                ToolName.CATALOGUE_EVENT_TYPES.id(), message, options, DESCRIPTIONS_QUESTION);
        if (chosen.isEmpty() || EACH_OPTION.equals(chosen.get())) {
            // A row each is more than a form holds: asked in the chat.
            return Optional.empty();
        }
        typeIds.forEach(typeId -> out.put(typeId, ALL_VENDOR.equals(chosen.get())
                ? VENDOR
                : ALL_SUGGESTED.equals(chosen.get()) && description(descriptions, typeId).get(SUGGESTED) != null
                        ? SUGGESTED
                        : CURRENT));
        return Optional.of(out);
    }

    // The user's choices in the chat: one for all, or one each; the suggested one only where there is one.
    private static Map<String, String> descriptionsInChat(final Object given,
                                                          final List<String> typeIds,
                                                          final Map<String, Object> descriptions) {
        final Map<String, String> out = new LinkedHashMap<>();
        inChatAnswers(given, typeIds, Set.of(CURRENT, FROM_LOGGED, VENDOR, SUGGESTED)).forEach((typeId, answer) -> {
            final String choice = FROM_LOGGED.equals(answer)
                    ? CURRENT
                    : answer;
            if (SUGGESTED.equals(choice) && description(descriptions, typeId).get(SUGGESTED) == null) {
                throw new ToolRefusal(ARG + ": " + typeId + " has no suggested description: current or vendor, as "
                                      + "the user said.");
            }
            out.put(typeId, choice);
        });
        return out;
    }

    // A row's options: the suggestion first (the recommended, as the suggested placements' form applies them), then
    // the current one, then the vendor's.
    private static List<String> rowOptions(final Map<String, Object> entry) {
        final List<String> out = new ArrayList<>();
        if (entry.get(SUGGESTED) != null) {
            out.add(SUGGESTED_OPTION);
        }
        out.add(FROM_LOGGED.equals(entry.get(FROM))
                ? LOGGED_OPTION
                : CURRENT_OPTION);
        out.add(VENDOR_OPTION);
        return out;
    }

    private static String choiceOf(final String option) {
        return switch (option) {
            case SUGGESTED_OPTION -> SUGGESTED;
            case VENDOR_OPTION -> VENDOR;
            default -> CURRENT;
        };
    }

    // An example read as the build reads its records; null where it can't be.
    private static CatalogueSample exampleSample(final CatalogueReading.Records read,
                                                 final String text) {
        try {
            return CatalogueSample.read(read.sample().reading(), List.of(
                    text.endsWith("\n")
                            ? text
                            : text + "\n"), read.splitter(), read.sample().stringTruncateLength(),
                    read.sample().variantField());
        } catch (final RuntimeException e) {
            LOGGER.debug(() -> LogUtil.message("Example not read as a record: {}", e.getMessage()));
            return null;
        }
    }

    private static String exampleSaid(final DocumentedReconcile.ExampleCheck checked) {
        if (!checked.pristine()) {
            return "not read as a record of the feed (annotated, reformatted or cut): take what it shows (field "
                   + "names, values, structure); the type stays unverified. An example is a check only: never "
                   + "uploaded to the feed or stepped";
        }
        return "read as a record of the feed: a check record only (never seen data, never uploaded to the feed or "
               + "stepped)" + (checked.recognised()
                ? ", recognised by its conditions"
                : ", NOT recognised by its conditions: correct them (op: change)") + (checked.missingFields()
                .isEmpty()
                ? ""
                : "; its placements read fields it hasn't: " + String.join(", ", checked.missingFields()));
    }

    /// The documented event types of a catalogue no record of the check's has: `basis: documentation` or
    /// `user_named` ([EventType#searchedFor]), not drop rules.
    ///
    /// @param catalogue The catalogue.
    /// @param check     Its check.
    /// @return Them, in the catalogue's order.
    static List<EventType> unseen(final Catalogue catalogue, final CatalogueCheckResult check) {
        final Set<String> notInSample = new LinkedHashSet<>(CatalogueTables.notInSample(check));
        return catalogue.eventTypes().stream()
                .filter(type -> EventType.searchedFor(type.basis()) && !type.drop()
                                && notInSample.contains(type.typeId()))
                .toList();
    }

    /// The records the documented search found of documented event types in the build's scope, to join its sample.
    ///
    /// @param notes The build's source notes, or null.
    /// @return Each `[stream, part, record]`.
    static List<List<Long>> joined(final Map<String, Object> notes) {
        final Map<String, Object> state = state(notes);
        final Map<String, Object> search = JsonValues.mapOrEmpty(state.get(SEARCH));
        final List<List<Long>> out = new ArrayList<>();
        JsonValues.mapOrEmpty(state.get(DECISIONS)).forEach((typeId, decision) -> {
            if (FOUND.equals(decision)) {
                DocumentedSearch.locations(search, typeId).stream()
                        .filter(at -> !out.contains(at))
                        .forEach(out::add);
            }
        });
        return out;
    }

    /// @param notes The build's source notes, or null.
    /// @return The streams holding the records [#joined] gives, in the order first named.
    static List<Long> joinedStreams(final Map<String, Object> notes) {
        final List<Long> out = new ArrayList<>();
        joined(notes).forEach(at -> {
            if (!out.contains(at.getFirst())) {
                out.add(at.getFirst());
            }
        });
        return out;
    }

    /// What the plan says while documented event types have no record in the sample and the user hasn't settled
    /// them: chosen to keep, left out, found, or moved (a search under way, or done and not settled, still shows).
    ///
    /// @param build The build.
    /// @param notes Its source notes (its group's view).
    /// @return Why the catalogue step shows; empty when none is unsettled.
    static Optional<String> unsettledSaid(final String build, final Map<String, Object> notes) {
        final Catalogue catalogue = SourceNotes.catalogue(notes);
        if (catalogue == null) {
            return Optional.empty();
        }
        final Map<String, Object> records = JsonValues.mapOrEmpty(CatalogueEventTypesTool.confirming(notes)
                .get(RecordSourceNotesTool.RECORDS));
        final Map<String, Object> decisions = JsonValues.mapOrEmpty(state(notes).get(DECISIONS));
        final List<String> unsettled = catalogue.eventTypes().stream()
                .filter(type -> EventType.searchedFor(type.basis()) && !type.drop())
                .filter(type -> records.get(type.typeId()) instanceof final Number count && count.longValue() == 0)
                .map(EventType::typeId)
                .filter(typeId -> decisions.get(typeId) == null || SEARCHING.equals(decisions.get(typeId)))
                .toList();
        if (unsettled.isEmpty()) {
            return Optional.empty();
        }
        return Optional.of(unsettled.size() + " documented event type(s) have no record in the sample and the user "
                           + "hasn't settled them (" + String.join(", ", unsettled) + "): "
                           + ToolName.CATALOGUE_EVENT_TYPES.id() + " build=" + build
                           + " confirm=true asks them whether to search the feed for them, keep them or leave them "
                           + "out");
    }

    /// Carries in the documented event types another group's search found under this build's source types, from
    /// their registry rows ([#REGISTRY_KEY]): each added to the catalogue (proposed, its basis the documentation's)
    /// with its records joining the sample, once; one left out since isn't carried in again.
    ///
    /// @param calling The call.
    /// @return What was carried in, said, with the notes as they are now; empty where nothing was.
    Optional<Carried> carryFromRegistry(final CatalogueEventTypesTool.Calling calling) {
        if (registries == null) {
            return Optional.empty();
        }
        final Optional<SourceTypeScope> scope = builds.scope(calling.build());
        if (scope.isEmpty()) {
            return Optional.empty();
        }
        final Map<String, Object> state = state(calling.notesNow());
        final Set<String> carriedBefore = new LinkedHashSet<>(JsonValues.strings(state.get(FROM_REGISTRY)));
        final Set<String> names = scope.get().names();
        final List<EventType> types = new ArrayList<>(calling.catalogue().eventTypes());
        final Map<String, Object> decisions = new LinkedHashMap<>(JsonValues.mapOrEmpty(state.get(DECISIONS)));
        final Map<String, Object> search = new LinkedHashMap<>(JsonValues.mapOrEmpty(state.get(SEARCH)));
        final Map<String, Object> found = new LinkedHashMap<>(JsonValues.mapOrEmpty(search.get(
                DocumentedSearch.TYPES)));
        final List<String> said = new ArrayList<>();
        for (final String feed : feeds(calling.build())) {
            final Optional<SourceTypeRegistries.Found> registry = registry(calling.build(), feed);
            if (registry.isEmpty()) {
                continue;
            }
            for (final Map<String, Object> row : JsonValues.maps(registry.get().state().get("rows"))) {
                final String rowName = JsonValues.text(row.get("name"));
                if (names != null && names.stream().noneMatch(rowName::equalsIgnoreCase)) {
                    continue;
                }
                for (final Map<String, Object> entry : JsonValues.maps(row.get(REGISTRY_KEY))) {
                    final String typeId = JsonValues.text(entry.get(CatalogueProposals.TYPE_ID));
                    if (typeId.isBlank() || carriedBefore.contains(typeId)
                        || types.stream().anyMatch(type -> typeId.equalsIgnoreCase(type.typeId()))) {
                        continue;
                    }
                    final Catalogue.Read parsed = Catalogue.parse(Map.of("event_types", List.of(
                            JsonValues.mapOrEmpty(entry.get("event_type")))));
                    if (parsed.catalogue() == null || parsed.catalogue().eventTypes().isEmpty()) {
                        LOGGER.debug(() -> LogUtil.message("Documented event type {} on row {} doesn't read: {}",
                                typeId, rowName, parsed.errors()));
                        continue;
                    }
                    types.add(parsed.catalogue().eventTypes().getFirst());
                    carriedBefore.add(typeId);
                    decisions.put(typeId, FOUND);
                    final Map<String, Object> findings = new LinkedHashMap<>();
                    findings.put(DocumentedSearch.IN_SCOPE, JsonValues.mapOrEmpty(entry.get("found")));
                    findings.put(DocumentedSearch.LOCATIONS, JsonValues.listOrEmpty(entry.get(
                            DocumentedSearch.LOCATIONS)));
                    found.put(typeId, findings);
                    said.add(typeId + " (found by build '" + JsonValues.text(entry.get("from_build")) + "' under "
                             + rowName + ")");
                }
            }
        }
        if (said.isEmpty()) {
            return Optional.empty();
        }
        search.put(DocumentedSearch.TYPES, found);
        final Map<String, Object> next = new LinkedHashMap<>(state);
        next.put(DECISIONS, decisions);
        next.put(SEARCH, search);
        next.put(FROM_REGISTRY, new ArrayList<>(carriedBefore));
        final Catalogue catalogue = calling.catalogue().withEventTypes(CatalogueOrder.ordered(types));
        record(calling, catalogue, next);
        return Optional.of(new Carried("Carried in from the source type registry: " + String.join(", ", said)
                                       + ". Another group's documented search found them under this build's "
                                       + "source types; their records join the sample.",
                notes.notesOf(calling.build())));
    }


    // --------------------------------------------------------------------------------
    // The questions


    // What to do with the documented event types not decided yet: asked in a form (all, or each), else in the chat.
    private Map<String, Object> decide(final CatalogueEventTypesTool.Calling calling,
                                       final CatalogueReading.Records read,
                                       final List<EventType> undecided,
                                       final Map<String, Object> state) {
        // A page at a time: the types of the manual's first sections not decided yet, at most a page's.
        final ManualPages.Page page = counted(ManualPages.pages(undecided, manuals.manual(calling.build(),
                calling.notesNow())).getFirst(), state, DECIDING);
        final List<EventType> pending = page.types();
        final String paged = pageSaid(page);
        // Each with why it would be kept unverified, where there is more to say than its not being seen.
        final Map<String, String> flags = unverifiedSaid(calling.notesNow());
        final List<String> lines = pending.stream()
                .map(type -> line(type) + (flags.containsKey(type.typeId())
                        ? " (unverified: " + flags.get(type.typeId()) + ")"
                        : ""))
                .toList();
        final String message = listedBy(pending) + " " + pending.size() + " event type(s) the build's sample "
                               + "has no record of" + paged + ":\n" + Consent.firstLines(lines, "the list in the chat")
                               + "\n"
                               + "Search the whole feed for them (newest streams first, in steps), keep them "
                               + (documentedOnly(pending)
                ? "as documented "
                : "") + "but not seen yet, or leave them out of the catalogue?";
        final String question = question(DECIDE_QUESTION, pending);
        // The types listed in the chat before the form, its message short (form wording short, supporting detail in the
        // chat before the form).
        final ShownAgain.Asking asking = asking(calling, question, DECIDE_SHOWN, "### " + listedBy(pending) + " "
                                                                                + pending.size() + " event type(s) "
                                                                                + "the build's sample has no record "
                                                                                + "of" + paged + "\n\n"
                                                                                + listed(lines),
                listedBy(pending) + " " + pending.size() + " event type(s) the build's sample has no record of "
                + "(listed above" + (page.paged()
                        ? "; " + page.said()
                        : "") + "). Search the whole feed for them, keep them " + (documentedOnly(pending)
                        ? "as documented "
                        : "") + "but not seen yet, or leave them out of the catalogue?");
        if (asking.showsFirst()) {
            return asking.showing();
        }
        final Optional<Map<String, String>> chosen = answers(calling, question, asking.message(), pending,
                List.of(SEARCH_OPTION, keepOption(pending), LEAVE_OPTION, EACH_OPTION),
                List.of(EACH_SEARCH, EACH_KEEP, EACH_LEAVE));
        if (chosen.isEmpty()) {
            return inChat(calling, question, message, pending, "search, keep or leave_out (all of them), "
                                                                       + "or '<TypeId>=search|keep|leave_out, ...' "
                                                                       + "for each");
        }
        final Map<String, Object> decisions = new LinkedHashMap<>(JsonValues.mapOrEmpty(state.get(DECISIONS)));
        decisions.putAll(chosen.get());
        final Map<String, Object> next = new LinkedHashMap<>(state);
        next.put(DECISIONS, decisions);
        final Catalogue catalogue = withoutLeftOut(calling.catalogue(), chosen.get());
        final List<String> said = decidedSaid(chosen.get());
        final List<EventType> toSearch = pending.stream()
                .filter(type -> SEARCHING.equals(chosen.get().get(type.typeId())))
                .toList();
        pageDone(next, DECIDING, page);
        if (page.more()) {
            // More pages to decide: the search, if any page chose it, waits for the last.
            if (!toSearch.isEmpty()) {
                next.put(SEARCH_AFTER_PAGES, true);
            }
            record(calling, catalogue, next);
            return pageDecided(calling, page, said);
        }
        final boolean searchAfterPages = Boolean.TRUE.equals(next.remove(SEARCH_AFTER_PAGES));
        if (!toSearch.isEmpty() || searchAfterPages) {
            // A search begun before is begun again from the newest stream for these (its findings kept): they
            // weren't looked for in the streams it read.
            final Map<String, Object> before = JsonValues.mapOrEmpty(state.get(SEARCH));
            if (!before.isEmpty()) {
                final Map<String, Object> fresh = new LinkedHashMap<>();
                if (before.get(DocumentedSearch.TYPES) != null) {
                    fresh.put(DocumentedSearch.TYPES, before.get(DocumentedSearch.TYPES));
                }
                next.put(SEARCH, fresh);
            }
            final List<EventType> searching = new ArrayList<>(toSearch);
            JsonValues.mapOrEmpty(state.get(DECISIONS)).forEach((typeId, decision) -> {
                if (SEARCHING.equals(decision)) {
                    catalogue.eventTypes().stream()
                            .filter(type -> type.typeId().equals(typeId) && !searching.contains(type))
                            .forEach(searching::add);
                }
            });
            return search(calling, read, catalogue, searching, next, said);
        }
        record(calling, catalogue, next);
        final Map<String, Object> result = new LinkedHashMap<>();
        result.put(STATUS, "documented_decided");
        result.put("decided", said);
        result.put(HINT, "The user decided: " + String.join("; ", said) + ". Next: "
                + ToolName.CATALOGUE_EVENT_TYPES.id() + " confirm=true puts "
                         + "the catalogue's sets to them.");
        result.put("next", CatalogueEventTypesTool.next(calling.build(), Map.of(CatalogueEventTypesTool.CONFIRM_ARG,
                true), "puts the next set of event types to the user"));
        return result;
    }

    // A page of the keep-or-leave form decided, more to follow.
    private static Map<String, Object> pageDecided(final CatalogueEventTypesTool.Calling calling,
                                                   final ManualPages.Page page,
                                                   final List<String> said) {
        final Map<String, Object> result = new LinkedHashMap<>();
        result.put(STATUS, "documented_decided");
        result.put(PAGE, page.said());
        result.put("decided", said);
        result.put(HINT, "The user decided " + page.said() + ": " + String.join("; ", said) + ". Next: "
                         + ToolName.CATALOGUE_EVENT_TYPES.id() + " confirm=true puts the next page to them.");
        result.put("next", CatalogueEventTypesTool.next(calling.build(), Map.of(CatalogueEventTypesTool.CONFIRM_ARG,
                true), "puts the next page of documented event types to the user"));
        return result;
    }

    // A call that found nothing: whether to search further, asked; searched further, or stopped.
    private Map<String, Object> further(final CatalogueEventTypesTool.Calling calling,
                                        final CatalogueReading.Records read,
                                        final List<EventType> searching,
                                        final Map<String, Object> state) {
        final Map<String, Object> search = JsonValues.mapOrEmpty(state.get(SEARCH));
        final String message = "The last search step found no record of " + searching.size() + " " + kindSaid(searching)
                               + ": " + String.join(", ", searching.stream().map(EventType::typeId).toList())
                               + ". " + progressSaid(search) + " Search further, carrying on from where it "
                               + "stopped, or stop searching?";
        final ToolCall call = calling.call();
        final ToolCallContext context = calling.context();
        final Object given = AbstractBuiltInTool.argsMap(call).get(ARG);
        final Optional<String> chosen;
        final String question = question(FURTHER_QUESTION, searching);
        if (given != null && consent.takesChatAnswer(context, ToolName.CATALOGUE_EVENT_TYPES.id(), question)) {
            chosen = Optional.of(furtherInChat(given));
        } else {
            // The types listed in the chat before the form, its message short.
            final ShownAgain.Asking asking = asking(calling, question, FURTHER_SHOWN, "Not found by the last search "
                                                                                      + "step:\n\n"
                                                                                      + listed(searching.stream()
                    .map(EventType::typeId).toList()), "The last search step found no record of " + searching.size()
                                                       + " " + kindSaid(searching) + " (listed above). "
                                                       + progressSaid(search) + ". Search further, or stop?");
            if (asking.showsFirst()) {
                return asking.showing();
            }
            chosen = consent.choose(call, context.formTitled("Search further"), ToolName.CATALOGUE_EVENT_TYPES.id(),
                    asking.message(),
                    List.of(FURTHER_OPTION, STOP_OPTION), question);
        }
        if (chosen.isEmpty()) {
            return inChat(calling, question, message, searching, "further or stop");
        }
        if (FURTHER_OPTION.equals(chosen.get())) {
            return search(calling, read, calling.catalogue(), searching, state, List.of());
        }
        final Map<String, Object> stopped = new LinkedHashMap<>(search);
        stopped.put(STOPPED, true);
        final Map<String, Object> next = new LinkedHashMap<>(state);
        next.put(SEARCH, stopped);
        record(calling, calling.catalogue(), next);
        final Map<String, Object> result = new LinkedHashMap<>();
        result.put(STATUS, "documented_stopped");
        // The first page's near misses, as the form that settles them pages them.
        result.put("documented", report(ManualPages.pages(searching, manuals.manual(calling.build(),
                calling.notesNow())).getFirst().types(), stopped, Map.of()));
        result.put(HINT, "The user stopped the search. Show them each type's near misses (documented: the values of "
                         + "its conditions' fields closest to those expected, as the conditions were written from "
                         + "the documentation and may be wrong); then " + ToolName.CATALOGUE_EVENT_TYPES.id()
                         + " confirm=true asks whether to keep "
                         + "them as documented but not seen yet, or leave them out. If a near miss shows a condition "
                         + "is wrong, propose the corrected condition (op: change) instead.");
        result.put("next", CatalogueEventTypesTool.next(calling.build(), Map.of(CatalogueEventTypesTool.CONFIRM_ARG,
                true), "asks the user whether to keep or leave out the types not found"));
        return result;
    }

    // The search done or stopped: whether to keep the types not found or leave them out, asked (all, or each).
    private Map<String, Object> settle(final CatalogueEventTypesTool.Calling calling,
                                       final List<EventType> notFound,
                                       final Map<String, Object> state) {
        // A page at a time, as the types were decided.
        final ManualPages.Page page = counted(ManualPages.pages(notFound, manuals.manual(calling.build(),
                calling.notesNow())).getFirst(), state, SETTLING);
        final List<EventType> searching = page.types();
        final String paged = pageSaid(page);
        final Map<String, Object> search = JsonValues.mapOrEmpty(state.get(SEARCH));
        final List<String> lines = new ArrayList<>();
        for (final EventType type : searching) {
            final List<Map<String, Object>> near = JsonValues.maps(DocumentedSearch.findings(search, type.typeId())
                    .get(DocumentedSearch.NEAR_MISSES));
            lines.add(type.typeId() + (near.isEmpty()
                    ? ""
                    : ": " + DocumentedMatches.said(near.getFirst())));
        }
        final boolean documented = documentedOnly(searching);
        final String message = searching.size() + " " + kindSaid(searching) + " were not found in the feed ("
                               + progressSaid(search) + ")" + paged + ":\n"
                               + Consent.firstLines(lines, "the near misses in the chat") + "\n"
                               + (documented
                ? "Their conditions were written from the documentation and may be wrong. Keep them as documented "
                  + "but not seen yet"
                : "Their conditions may be wrong. Keep them but not seen yet") + ", or leave them out of the "
                               + "catalogue?";
        final String question = question(SETTLE_QUESTION, searching);
        // The types and their near misses in the chat before the form, its message short.
        final ShownAgain.Asking asking = asking(calling, question, SETTLE_SHOWN, "### " + searching.size() + " "
                                                                                + kindSaid(searching) + " not found "
                                                                                + "in the feed ("
                                                                                + progressSaid(search) + ")" + paged
                                                                                + "\n\n" + listed(lines),
                searching.size() + " " + kindSaid(searching) + " were not found in the feed (listed above" + (page
                        .paged()
                        ? "; " + page.said()
                        : "") + "). "
                + (documented
                        ? "Keep them as documented but not seen yet"
                        : "Keep them but not seen yet") + ", or leave them out of the catalogue?");
        if (asking.showsFirst()) {
            return asking.showing();
        }
        final Optional<Map<String, String>> chosen = answers(calling, question, asking.message(), searching,
                List.of(keepOption(searching), LEAVE_OPTION, EACH_OPTION), List.of(EACH_KEEP, EACH_LEAVE));
        if (chosen.isEmpty()) {
            final Map<String, Object> result = inChat(calling, question, message, searching,
                    "keep or leave_out (all of them), or '<TypeId>=keep|leave_out, ...' for each");
            result.put("documented", report(searching, search, Map.of()));
            return result;
        }
        final Map<String, Object> decisions = new LinkedHashMap<>(JsonValues.mapOrEmpty(state.get(DECISIONS)));
        decisions.putAll(chosen.get());
        final Map<String, Object> next = new LinkedHashMap<>(state);
        next.put(DECISIONS, decisions);
        pageDone(next, SETTLING, page);
        final Catalogue catalogue = withoutLeftOut(calling.catalogue(), chosen.get());
        record(calling, catalogue, next);
        final List<String> said = decidedSaid(chosen.get());
        if (page.more()) {
            return pageDecided(calling, page, said);
        }
        final Map<String, Object> result = new LinkedHashMap<>();
        result.put(STATUS, "documented_settled");
        result.put("decided", said);
        result.put(HINT, "The user decided: " + String.join("; ", said) + ". Next: "
                + ToolName.CATALOGUE_EVENT_TYPES.id() + " confirm=true puts "
                         + "the catalogue's sets to them.");
        result.put("next", CatalogueEventTypesTool.next(calling.build(), Map.of(CatalogueEventTypesTool.CONFIRM_ARG,
                true), "puts the next set of event types to the user"));
        return result;
    }

    // The user's answer to a question of all or each type: in the chat where no form could ask it, else in a form
    // (all of them, or a question each); empty where it must be asked in the chat.
    private Optional<Map<String, String>> answers(final CatalogueEventTypesTool.Calling calling,
                                                  final String question,
                                                  final String message,
                                                  final List<EventType> types,
                                                  final List<String> options,
                                                  final List<String> each) {
        final ToolCall call = calling.call();
        final ToolCallContext context = calling.context();
        final Object given = AbstractBuiltInTool.argsMap(call).get(ARG);
        if (given != null && consent.takesChatAnswer(context, ToolName.CATALOGUE_EVENT_TYPES.id(), question)) {
            return Optional.of(inChatAnswers(given, types, options.contains(SEARCH_OPTION)));
        }
        final Optional<String> chosen = consent.choose(call, context.formTitled("Documented types"),
                ToolName.CATALOGUE_EVENT_TYPES.id(), message,
                options, question);
        if (chosen.isEmpty()) {
            return Optional.empty();
        }
        final Map<String, String> out = new LinkedHashMap<>();
        if (!EACH_OPTION.equals(chosen.get())) {
            types.forEach(type -> out.put(type.typeId(), decision(chosen.get())));
            return Optional.of(out);
        }
        final Map<String, Consent.Question> questions = new LinkedHashMap<>();
        types.forEach(type -> questions.put(type.typeId(), new Consent.Question(line(type), each)));
        final Optional<Map<String, String>> picked = consent.chooseEach(call, context.formTitled("Documented types"),
                ToolName.CATALOGUE_EVENT_TYPES.id(), question + " (each)",
                questions);
        if (picked.isEmpty()) {
            return Optional.empty();
        }
        picked.get().forEach((typeId, answer) -> out.put(typeId, decision(answer)));
        return out.size() == types.size()
                ? Optional.of(out)
                : Optional.empty();
    }

    // The form's one short message, its detail shown first ([ShownAgain#asking]); nothing shown where the answer was
    // given in the chat.
    private ShownAgain.Asking asking(final CatalogueEventTypesTool.Calling calling,
                                     final String question,
                                     final String key,
                                     final String detail,
                                     final String message) {
        return asking(calling, question, key, detail, message, "a short form asks the user about the documented "
                                                               + "event types not found.");
    }

    // As above, saying what follows the detail.
    private ShownAgain.Asking asking(final CatalogueEventTypesTool.Calling calling,
                                     final String question,
                                     final String key,
                                     final String detail,
                                     final String message,
                                     final String follows) {
        final Object given = AbstractBuiltInTool.argsMap(calling.call()).get(ARG);
        if (given != null && consent.takesChatAnswer(calling.context(), ToolName.CATALOGUE_EVENT_TYPES.id(),
                question)) {
            return new ShownAgain.Asking(null, message);
        }
        return ShownAgain.asking(calling.call(), calling.context(), consent, buildRecords.get(), calling.build(), key,
                detail, calling.startedMs(), follows, message);
    }

    // Lines as a Markdown list.
    private static String listed(final List<String> lines) {
        return "- " + String.join("\n- ", lines);
    }

    // The question to ask in the chat: no form could be shown.
    private Map<String, Object> inChat(final CatalogueEventTypesTool.Calling calling,
                                       final String question,
                                       final String message,
                                       final List<EventType> types,
                                       final String answers) {
        consent.askInChat(calling.context(), ToolName.CATALOGUE_EVENT_TYPES.id(), question);
        final Map<String, Object> result = new LinkedHashMap<>();
        result.put(STATUS, "needs_documented_choice");
        result.put("question", question);
        result.put("event_types", types.stream().map(DocumentedTypes::line).toList());
        result.put(HINT, consent.whyInChat(calling.context(), ToolName.CATALOGUE_EVENT_TYPES.id(), question)
                + ": ask the user in the chat. "
                         + message + " Then call again with " + ARG + "=" + answers + ", as they answer.");
        result.put("next", CatalogueEventTypesTool.next(calling.build(), Map.of(CatalogueEventTypesTool.CONFIRM_ARG,
                true, ARG, "<their answer>"), "takes the user's answer"));
        return result;
    }

    // The user's answer in the chat, for every type: one answer for all, or one each.
    private static Map<String, String> inChatAnswers(final Object given,
                                                     final List<EventType> types,
                                                     final boolean searchAllowed) {
        return inChatAnswers(given, types.stream().map(EventType::typeId).toList(), searchAllowed
                ? Set.of(SEARCHING, KEEP, LEAVE_OUT)
                : Set.of(KEEP, LEAVE_OUT));
    }

    // The user's answer in the chat, for every one of the TypeIds: one answer for all, or one each, each allowed.
    private static Map<String, String> inChatAnswers(final Object given,
                                                     final List<String> typeIds,
                                                     final Set<String> allowed) {
        final Map<String, String> out = new LinkedHashMap<>();
        if (given instanceof final String text && text.contains("=")) {
            // One each, as text: `Create-Archive=keep, Delete-Backup=leave_out`.
            final Map<String, Object> each = new LinkedHashMap<>();
            for (final String pair : text.split("[,;\\n]")) {
                final int at = pair.indexOf('=');
                if (at > 0) {
                    each.put(pair.substring(0, at).strip(), pair.substring(at + 1).strip());
                }
            }
            return inChatAnswers(each, typeIds, allowed);
        }
        if (given instanceof final Map<?, ?> each) {
            for (final String typeId : typeIds) {
                final Object answer = each.entrySet().stream()
                        .filter(entry -> typeId.equalsIgnoreCase(String.valueOf(entry.getKey())))
                        .map(Map.Entry::getValue)
                        .findFirst()
                        .orElse(null);
                if (answer == null) {
                    throw new ToolRefusal(ARG + " names no answer for " + typeId + ": give one for each of "
                                          + typeIds + " (" + allowed.stream().sorted().toList()
                                          + "), as the user said.");
                }
                out.put(typeId, allowedAnswer(String.valueOf(answer), allowed));
            }
            return out;
        }
        final String all = allowedAnswer(String.valueOf(given), allowed);
        typeIds.forEach(typeId -> out.put(typeId, all));
        return out;
    }

    private static String allowedAnswer(final String answer, final Set<String> allowed) {
        final String plain = answer.strip().toLowerCase(Locale.ROOT).replace(' ', '_');
        if (!allowed.contains(plain)) {
            throw new ToolRefusal(ARG + " is the user's answer: one of " + allowed.stream().sorted().toList()
                                  + ", not '" + answer + "'.");
        }
        return plain;
    }

    private static String furtherInChat(final Object given) {
        final String plain = String.valueOf(given).strip().toLowerCase(Locale.ROOT);
        if (List.of("further", SEARCHING, "search_further", "yes").contains(plain)) {
            return FURTHER_OPTION;
        }
        if (List.of("stop", "no").contains(plain)) {
            return STOP_OPTION;
        }
        throw new ToolRefusal(ARG + " is the user's answer: further or stop, not '" + given + "'.");
    }

    // An option's decision.
    private static String decision(final String option) {
        return switch (option) {
            case SEARCH_OPTION, EACH_SEARCH -> SEARCHING;
            case LEAVE_OPTION, EACH_LEAVE -> LEAVE_OUT;
            default -> KEEP;
        };
    }


    // --------------------------------------------------------------------------------
    // The search


    // A call's search for the types: their findings recorded, those found in the build's scope joining its sample,
    // those found only under another source type moved to its registry row, and what was found said.
    private Map<String, Object> search(final CatalogueEventTypesTool.Calling calling,
                                       final CatalogueReading.Records read,
                                       final Catalogue catalogue,
                                       final List<EventType> types,
                                       final Map<String, Object> state,
                                       final List<String> decided) {
        final List<String> feeds = feeds(calling.build());
        final Map<String, Object> before = new LinkedHashMap<>(JsonValues.mapOrEmpty(state.get(SEARCH)));
        final Map<String, Object> next = new LinkedHashMap<>(state);
        final Map<String, Object> result = new LinkedHashMap<>();
        if (!decided.isEmpty()) {
            result.put("decided", decided);
        }
        if (feeds.isEmpty() || parts == null) {
            // Nothing to search: the types not found are put to the user to keep or leave out.
            before.put(NO_FEED, true);
            next.put(SEARCH, before);
            record(calling, catalogue, next);
            result.put(STATUS, "documented_searched");
            result.put(HINT, "There is no feed to search for the build's records (a build of uploaded samples only): "
                             + ToolName.CATALOGUE_EVENT_TYPES.id()
                             + " confirm=true asks the user whether to keep the documented event types not "
                             + "seen, or leave them out.");
            result.put("next", CatalogueEventTypesTool.next(calling.build(), Map.of(
                    CatalogueEventTypesTool.CONFIRM_ARG, true), "asks the user about the types not found"));
            return result;
        }
        final SourceTypeScope scope = builds.scope(calling.build()).orElse(null);
        final DocumentedSearch.Step step = new DocumentedSearch(parts.get()).search(calling.context(),
                new DocumentedSearch.Where(feeds, streamType(calling.build(), feeds.getFirst())),
                new DocumentedSearch.Reading(read.sample().reading(), read.splitter(),
                        read.sample().stringTruncateLength(), read.sample().variantField()), scope, types, before);
        final Map<String, Object> search = new LinkedHashMap<>(step.state());
        search.put(CALLS, DocumentedSearch.number(before.get(CALLS)) + 1);
        search.put(LAST_FOUND, !step.foundNow().isEmpty());
        final Map<String, Object> decisions = new LinkedHashMap<>(JsonValues.mapOrEmpty(next.get(DECISIONS)));
        final Map<String, Object> moved = new LinkedHashMap<>(JsonValues.mapOrEmpty(next.get(MOVED)));
        final List<EventType> kept = new ArrayList<>(catalogue.eventTypes());
        final Map<String, Object> movedNow = new LinkedHashMap<>();
        for (final EventType type : types) {
            if (DocumentedSearch.inScope(search, type.typeId()) > 0) {
                decisions.put(type.typeId(), FOUND);
                continue;
            }
            final Map<String, Object> elsewhere = DocumentedSearch.elsewhere(search, type.typeId());
            final List<String> rows = registered(elsewhere, scope);
            if (rows.isEmpty()) {
                continue;
            }
            final Optional<String> failed = moveToRegistry(calling, feeds, type, rows, elsewhere);
            if (failed.isPresent()) {
                movedNow.put(type.typeId(), Map.of("not_moved", failed.get()));
                continue;
            }
            decisions.put(type.typeId(), MOVED_TO);
            final Map<String, Object> to = new LinkedHashMap<>();
            to.put("source_types", rows);
            to.put(DocumentedSearch.RECORDS, rows.stream()
                    .mapToLong(row -> DocumentedSearch.number(JsonValues.mapOrEmpty(elsewhere.get(row))
                            .get(DocumentedSearch.RECORDS)))
                    .sum());
            moved.put(type.typeId(), to);
            movedNow.put(type.typeId(), to);
            kept.removeIf(one -> one.typeId().equals(type.typeId()));
        }
        next.put(DECISIONS, decisions);
        next.put(SEARCH, search);
        if (!moved.isEmpty()) {
            next.put(MOVED, moved);
        }
        record(calling, catalogue.withEventTypes(kept), next);
        // Every type found or moved said; of those not found yet, the first page only (as the form that settles them
        // pages them), the rest counted.
        // In the catalogue's order, as the form that settles them pages them.
        final List<EventType> notYet = catalogue.eventTypes().stream()
                .filter(types::contains)
                .filter(type -> !FOUND.equals(decisions.get(type.typeId()))
                                && !MOVED_TO.equals(decisions.get(type.typeId())))
                .toList();
        final Optional<ManualPages.Page> firstNotYet = ManualPages.pages(notYet, manuals.manual(calling.build(),
                calling.notesNow())).stream().findFirst();
        final List<EventType> said = types.stream()
                .filter(type -> !notYet.contains(type) || firstNotYet.map(page -> page.holds(type)).orElse(false))
                .toList();
        result.put(STATUS, "documented_searched");
        result.put("documented", report(said, search, movedNow));
        firstNotYet.filter(ManualPages.Page::paged).ifPresent(page -> result.put("not_found_yet",
                notYet.size() + " not found yet; only the " + page.types().size() + " of the first page ("
                + page.said() + ") listed in documented, the rest put to the user a page at a time"));
        result.put("search", searchSaid(step, search));
        result.put(HINT, searchedHint(types, search, decisions, movedNow, step, firstNotYet.orElse(null)));
        result.put("next", CatalogueEventTypesTool.next(calling.build(), Map.of(CatalogueEventTypesTool.CONFIRM_ARG,
                true), DocumentedSearch.finished(search)
                ? "asks the user whether to keep or leave out the types not found, then puts the sets to them"
                : step.foundNow().isEmpty()
                        ? "asks the user whether to search further"
                        : "carries on the search for the types not found yet, or puts the sets to the user"));
        return result;
    }

    // The source types of a type's records found elsewhere that are rows of the registry (not a value no row
    // matches).
    private static List<String> registered(final Map<String, Object> elsewhere, final SourceTypeScope scope) {
        if (scope == null) {
            return List.of();
        }
        return elsewhere.keySet().stream()
                .filter(name -> scope.rows().stream().map(SourceTypeRows.Row::name).anyMatch(name::equals))
                .toList();
    }

    // The type moved onto each source type's registry row (in the build's registry, a working copy of the one
    // beside the feed where that is where it is): empty once written, else why not.
    private Optional<String> moveToRegistry(final CatalogueEventTypesTool.Calling calling,
                                            final List<String> feeds,
                                            final EventType type,
                                            final List<String> rows,
                                            final Map<String, Object> elsewhere) {
        if (registries == null) {
            return Optional.of("the source type registry can't be written here");
        }
        for (final String feed : feeds) {
            final Optional<SourceTypeRegistries.Found> found = registry(calling.build(), feed);
            if (found.isEmpty()) {
                continue;
            }
            final Map<String, Object> registry = new LinkedHashMap<>(found.get().state());
            final List<Map<String, Object>> written = new ArrayList<>();
            boolean any = false;
            for (final Map<String, Object> row : JsonValues.maps(registry.get("rows"))) {
                final Map<String, Object> copy = new LinkedHashMap<>(row);
                final String name = JsonValues.text(row.get("name"));
                if (rows.contains(name)) {
                    final List<Map<String, Object>> entries = new ArrayList<>(JsonValues.maps(row.get(REGISTRY_KEY)));
                    entries.removeIf(entry -> type.typeId().equalsIgnoreCase(JsonValues.text(entry.get(
                            CatalogueProposals.TYPE_ID))));
                    entries.add(registryEntry(calling.build(), type, JsonValues.mapOrEmpty(elsewhere.get(name))));
                    copy.put(REGISTRY_KEY, entries);
                    any = true;
                }
                written.add(copy);
            }
            if (!any) {
                continue;
            }
            registry.put("rows", written);
            try {
                registries.get().writeRegistry(calling.context().session(), calling.build(), feed, found.get(),
                        SourceTypeRegistry.render(registry));
                return Optional.empty();
            } catch (final ToolRefusal e) {
                return Optional.of(e.getMessage());
            } catch (final RuntimeException e) {
                LOGGER.debug(() -> LogUtil.message("The registry of {} wasn't written: {}", feed, e.getMessage()), e);
                return Optional.of("the registry of feed '" + feed + "' couldn't be written: " + e.getMessage());
            }
        }
        return Optional.of("no registry row of " + rows + " was found to record it on");
    }

    // A documented event type as a registry row keeps it: the event type (proposed again, for that group's user),
    // what was found, where, and by which build.
    private Map<String, Object> registryEntry(final String build,
                                              final EventType type,
                                              final Map<String, Object> found) {
        final Map<String, Object> json = new LinkedHashMap<>(type.toJson());
        json.put("status", EventType.PROPOSED);
        final Map<String, Object> entry = new LinkedHashMap<>();
        entry.put(CatalogueProposals.TYPE_ID, type.typeId());
        entry.put("title", type.title());
        entry.put("event_type", json);
        final Map<String, Object> counts = new LinkedHashMap<>();
        counts.put(DocumentedSearch.RECORDS, DocumentedSearch.number(found.get(DocumentedSearch.RECORDS)));
        counts.put(DocumentedSearch.STREAMS, JsonValues.listOrEmpty(found.get(DocumentedSearch.STREAMS)));
        entry.put("found", counts);
        entry.put(DocumentedSearch.LOCATIONS, JsonValues.listOrEmpty(found.get(DocumentedSearch.LOCATIONS)));
        entry.put("from_build", build);
        entry.put("at", Instant.ofEpochMilli(clock.getAsLong()).toString());
        return entry;
    }

    // Each type as the result says it: found (where), moved (where), or not found yet (with its near misses).
    private static List<Map<String, Object>> report(final List<EventType> types,
                                                    final Map<String, Object> search,
                                                    final Map<String, Object> movedNow) {
        final List<Map<String, Object>> out = new ArrayList<>();
        for (final EventType type : types) {
            final Map<String, Object> findings = DocumentedSearch.findings(search, type.typeId());
            final Map<String, Object> entry = new LinkedHashMap<>();
            entry.put(CatalogueProposals.TYPE_ID, type.typeId());
            entry.put("title", type.title());
            final long inScope = DocumentedSearch.inScope(search, type.typeId());
            final Map<String, Object> elsewhere = DocumentedSearch.elsewhere(search, type.typeId());
            entry.put("found", inScope > 0
                    ? "in the build's source types"
                    : movedNow.get(type.typeId()) instanceof final Map<?, ?> moved && moved.get("not_moved") == null
                            ? "only under another source type: moved there"
                            : elsewhere.isEmpty()
                                    ? "not yet"
                                    : "only under another source type");
            if (inScope > 0) {
                entry.put(DocumentedSearch.IN_SCOPE, counts(JsonValues.mapOrEmpty(findings.get(
                        DocumentedSearch.IN_SCOPE))));
            }
            if (!elsewhere.isEmpty()) {
                final Map<String, Object> said = new LinkedHashMap<>();
                elsewhere.forEach((sourceType, counted) -> said.put(sourceType, counts(JsonValues.mapOrEmpty(
                        counted))));
                entry.put(DocumentedSearch.ELSEWHERE, said);
            }
            if (movedNow.get(type.typeId()) != null) {
                entry.put("moved", movedNow.get(type.typeId()));
            }
            if (inScope == 0 && elsewhere.isEmpty()) {
                entry.put(DocumentedSearch.NEAR_MISSES, JsonValues.maps(findings.get(DocumentedSearch.NEAR_MISSES))
                        .stream()
                        .map(DocumentedMatches::said)
                        .toList());
            }
            out.add(entry);
        }
        return out;
    }

    private static Map<String, Object> counts(final Map<String, Object> counted) {
        final Map<String, Object> out = new LinkedHashMap<>();
        out.put(DocumentedSearch.RECORDS, DocumentedSearch.number(counted.get(DocumentedSearch.RECORDS)));
        out.put(STREAMS_KEPT, JsonValues.listOrEmpty(counted.get(DocumentedSearch.STREAMS)));
        return out;
    }

    // How far the search has read, for the result.
    private static Map<String, Object> searchSaid(final DocumentedSearch.Step step, final Map<String, Object> search) {
        final Map<String, Object> out = new LinkedHashMap<>();
        out.put("streams_read_now", step.streamsRead());
        out.put("records_read_now", step.recordsRead());
        out.put(DocumentedSearch.STREAMS_READ, DocumentedSearch.number(search.get(DocumentedSearch.STREAMS_READ)));
        out.put(DocumentedSearch.RECORDS_READ, DocumentedSearch.number(search.get(DocumentedSearch.RECORDS_READ)));
        out.put("streams_left", step.moreLeft()
                ? "more than " + DocumentedSearch.LEFT_COUNTED
                : search.get(DocumentedSearch.LEFT) == null
                        ? "not counted (the call's time ran out)"
                        : search.get(DocumentedSearch.LEFT));
        out.put("finished", DocumentedSearch.finished(search));
        if (step.stopped()) {
            out.put("stopped_by", "the call's time limit: the next call carries on from where it stopped");
        }
        return out;
    }

    // What the agent tells the user of a call's search, and does next.
    private static String searchedHint(final List<EventType> types,
                                       final Map<String, Object> search,
                                       final Map<String, Object> decisions,
                                       final Map<String, Object> movedNow,
                                       final DocumentedSearch.Step step,
                                       final ManualPages.Page firstNotYet) {
        final List<String> found = new ArrayList<>();
        final List<String> moved = new ArrayList<>();
        final List<String> notYet = new ArrayList<>();
        for (final EventType type : types) {
            final Object decision = decisions.get(type.typeId());
            if (FOUND.equals(decision)) {
                found.add(type.typeId());
            } else if (MOVED_TO.equals(decision)) {
                moved.add(type.typeId() + " (to " + JsonValues.strings(JsonValues.mapOrEmpty(movedNow.get(
                        type.typeId())).get("source_types")) + ")");
            } else {
                notYet.add(type.typeId());
            }
        }
        final StringBuilder sb = new StringBuilder("Tell the user where each documented event type was found (" +
                                                   "documented). ");
        if (!found.isEmpty()) {
            sb.append("Found in the build's source types: ").append(String.join(", ", found))
                    .append(": their records join the build's sample, so the catalogue checks them and stepping steps "
                            + "them. ");
        }
        if (!moved.isEmpty()) {
            sb.append("Found only under another source type, so moved out of this group's catalogue onto that source "
                      + "type's registry entry (that group's build starts with it): ").append(String.join(", ",
                    moved)).append(". ");
        }
        if (!notYet.isEmpty()) {
            final boolean paged = firstNotYet != null && firstNotYet.paged();
            sb.append("Not found yet: ").append(paged
                    ? notYet.size() + ", the first page's " + String.join(", ", firstNotYet.types().stream()
                    .map(EventType::typeId).toList()) + " and the rest a page at a time"
                    : String.join(", ", notYet)).append(" (").append(progressSaid(search)).append("). ");
            sb.append(DocumentedSearch.finished(search)
                    ? "Every stream is read: show the user their near misses; " + ToolName.CATALOGUE_EVENT_TYPES.id()
                    + " confirm=true then asks "
                      + "whether to keep or leave them out."
                    : step.foundNow().isEmpty()
                            ? ToolName.CATALOGUE_EVENT_TYPES.id()
                            + " confirm=true asks the user whether to search further."
                            : ToolName.CATALOGUE_EVENT_TYPES.id() + " confirm=true carries on searching for them.");
        } else {
            sb.append(ToolName.CATALOGUE_EVENT_TYPES.id())
                    .append(" confirm=true checks the catalogue again and puts its sets to the user.");
        }
        return sb.toString();
    }

    // How far a search has read, in words.
    private static String progressSaid(final Map<String, Object> search) {
        if (Boolean.TRUE.equals(search.get(NO_FEED))) {
            return "no feed to search";
        }
        final long left = DocumentedSearch.number(search.get(DocumentedSearch.LEFT));
        return String.format(Locale.ROOT, "%,d stream(s) and %,d record(s) read, newest first; ",
                DocumentedSearch.number(search.get(DocumentedSearch.STREAMS_READ)),
                DocumentedSearch.number(search.get(DocumentedSearch.RECORDS_READ)))
               + (DocumentedSearch.finished(search)
                ? "every stream read"
                : search.get(DocumentedSearch.LEFT) == null
                        ? "older streams left"
                        : left > DocumentedSearch.LEFT_COUNTED
                                ? "more than " + String.format(Locale.ROOT, "%,d", DocumentedSearch.LEFT_COUNTED)
                                  + " streams left"
                                : String.format(Locale.ROOT, "%,d stream(s) left", left));
    }

    // Whether the search is done: every stream read, stopped by the user, or no feed to search.
    private static boolean done(final Map<String, Object> search) {
        return Boolean.TRUE.equals(search.get(STOPPED)) || Boolean.TRUE.equals(search.get(NO_FEED))
               || DocumentedSearch.finished(search);
    }


    // --------------------------------------------------------------------------------


    // The feeds the build's records come from: its surveys', else those it works from.
    private List<String> feeds(final String build) {
        final List<String> out = new ArrayList<>();
        for (final Map<String, Object> state : builds.surveyStatesInBuild(build)) {
            final String feed = JsonValues.text(state.get("feed"));
            if (!feed.isBlank() && !out.contains(feed)) {
                out.add(feed);
            }
        }
        if (out.isEmpty()) {
            NullSafe.list(plan.worksFrom(build)).forEach(feed -> {
                if (!out.contains(feed)) {
                    out.add(feed);
                }
            });
        }
        return out;
    }

    // The stream type the build's sample of the feed is of: its kept sample's, else Raw Events.
    private String streamType(final String build, final String feed) {
        try {
            return buildRecords.get().surveySample(build, feed)
                    .map(kept -> JsonValues.text(kept.get(SurveySamples.STREAM_TYPE)))
                    .filter(type -> !type.isBlank())
                    .orElse(StreamTypeNames.RAW_EVENTS);
        } catch (final RuntimeException e) {
            return StreamTypeNames.RAW_EVENTS;
        }
    }

    private Optional<SourceTypeRegistries.Found> registry(final String build, final String feed) {
        try {
            return registries.get().registry(build, feed);
        } catch (final RuntimeException e) {
            LOGGER.debug(() -> LogUtil.message("No registry read for feed {}: {}", feed, e.getMessage()));
            return Optional.empty();
        }
    }

    // The catalogue and what is decided and found recorded in the build's source notes.
    private void record(final CatalogueEventTypesTool.Calling calling,
                        final Catalogue catalogue,
                        final Map<String, Object> state) {
        final Map<String, Object> confirming = CatalogueEventTypesTool.confirming(calling.notesNow());
        confirming.put(KEY, state);
        notes.recordCatalogue(calling.context(), calling.build(), calling.source(), catalogue, confirming);
    }

    // What is decided and found, as the notes keep it: a copy.
    private static Map<String, Object> state(final Map<String, Object> notes) {
        return new LinkedHashMap<>(JsonValues.mapOrEmpty(CatalogueEventTypesTool.confirming(NullSafe.map(notes))
                .get(KEY)));
    }

    private static Catalogue withoutLeftOut(final Catalogue catalogue, final Map<String, String> decisions) {
        return catalogue.withEventTypes(catalogue.eventTypes().stream()
                .filter(type -> !LEAVE_OUT.equals(decisions.get(type.typeId())))
                .toList());
    }

    private static List<String> decidedSaid(final Map<String, String> decisions) {
        final Map<String, List<String>> byDecision = new LinkedHashMap<>();
        decisions.forEach((typeId, decision) -> byDecision.computeIfAbsent(decision, k -> new ArrayList<>())
                .add(typeId));
        final List<String> out = new ArrayList<>();
        byDecision.forEach((decision, typeIds) -> out.add(switch (decision) {
            case SEARCHING -> "search the feed for " + String.join(", ", typeIds);
            case LEAVE_OUT -> "leave out " + String.join(", ", typeIds);
            default -> "keep " + String.join(", ", typeIds) + " as documented, not seen yet";
        }));
        return out;
    }

    // Whether every type is the documentation's, none named by the user: the forms speak of the documentation then.
    private static boolean documentedOnly(final List<EventType> types) {
        return types.stream().allMatch(type -> EventType.DOCUMENTATION.equals(type.basis()));
    }

    // Whether every type was named by the user in the chat.
    private static boolean namedOnly(final List<EventType> types) {
        return types.stream().allMatch(type -> EventType.USER_NAMED.equals(type.basis()));
    }

    // Who lists the types, starting the first form's message.
    private static String listedBy(final List<EventType> types) {
        if (documentedOnly(types)) {
            return "The documentation lists";
        }
        return namedOnly(types)
                ? "You named"
                : "The documentation lists, or you named,";
    }

    // The types spoken of in a form, with "event type(s)".
    private static String kindSaid(final List<EventType> types) {
        if (documentedOnly(types)) {
            return "documented event type(s)";
        }
        return namedOnly(types)
                ? "event type(s) you named"
                : "documented or named event type(s)";
    }

    // A question as asked of the types: its documented wording where every one is the documentation's.
    private static String question(final String documented, final List<EventType> types) {
        if (documentedOnly(types)) {
            return documented;
        }
        final String named = namedOnly(types)
                ? "the event types you named"
                : "the documented or named event types";
        return documented.replace("the documented event types the sample", named + " that the sample")
                .replace("the documented event types", named);
    }

    // The answer keeping the types, in plain words for them.
    private static String keepOption(final List<EventType> types) {
        return documentedOnly(types)
                ? KEEP_OPTION
                : KEEP_NAMED_OPTION;
    }

    // A type in a line: its TypeId and title, the TypeId alone for a type proposed without one.
    private static String line(final EventType type) {
        return type.typeId() + (NullSafe.isBlankString(type.title())
                ? ""
                : " (" + type.title() + ")");
    }


    // --------------------------------------------------------------------------------


    /// Documented event types carried in from the registry.
    ///
    /// @param said  What was carried in, in words.
    /// @param notes The build's source notes now.
    record Carried(String said, Map<String, Object> notes) {

    }


    // --------------------------------------------------------------------------------


    // The call after the agent's alignment, or the result asking the user in the chat.
    private record Aligned(CatalogueEventTypesTool.Calling calling, Map<String, Object> result) {

    }
}

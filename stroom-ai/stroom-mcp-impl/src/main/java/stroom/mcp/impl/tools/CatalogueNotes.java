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
import stroom.ai.impl.tools.ToolSession;
import stroom.ai.impl.tools.ToolText;
import stroom.ai.impl.tools.catalogue.Catalogue;
import stroom.ai.impl.tools.catalogue.CatalogueDiff;
import stroom.ai.impl.tools.catalogue.TimelineRoles;
import stroom.ai.impl.tools.documents.DocumentAccess;
import stroom.ai.impl.tools.draft.GroupCatalogues;
import stroom.ai.impl.tools.draft.SourceNotes;
import stroom.docref.DocRef;
import stroom.documentation.shared.DocumentationDoc;
import stroom.explorer.shared.ExplorerNode;
import stroom.util.logging.LambdaLogger;
import stroom.util.logging.LambdaLoggerFactory;
import stroom.util.logging.LogUtil;
import stroom.util.shared.NullSafe;

import jakarta.inject.Inject;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/// The build's catalogue of event types in its source notes doc, for the lifecycle after the first build: a feed's
/// next version starts from the promoted catalogue (the promoted notes doc carried into the build as a working copy,
/// which promotion writes back over it), what changed since is read against that promoted doc, and a hand edit read
/// back from the XSLT (rebuild_mapping) is written into the catalogue. Only the notes' catalogue keys (`event_types`,
/// `catch_all`, `scope`) are written; the rest of the notes, and their storage, are record_source_notes'.
///
/// An aggregated feed's notes hold one catalogue a source type group ([GroupCatalogues]): a build reads and writes only
/// its own group's ([BuildCatalogueGroup]), a new group's starting empty, the source-wide notes shared, and the other
/// groups' catalogues there to compare with ([#otherGroups]).
class CatalogueNotes {

    private static final LambdaLogger LOGGER = LambdaLoggerFactory.getLogger(CatalogueNotes.class);

    // The notes block of a source notes doc ([SourceNotes#block]).
    private static final Pattern BLOCK = Pattern.compile("<!-- stroom-mcp source notes\n.*?\n-->", Pattern.DOTALL);
    // How many folders up from a promoted pipeline its source's notes are looked for: its role folder (Events), the
    // source's own folder, a version's folder above.
    private static final int FOLDERS_UP = 3;
    // The most event types named of a catalogue dropped with an old source type field.
    private static final int DROPPED_SAID = 10;

    private final WriteGuard guard;
    private final DocumentAccess documentAccess;
    private final DocumentWrites documentWrites;
    private final FeedNames feedNames;

    /// @param guard          Finds the build's documents and creates them.
    /// @param documentAccess Reads documents and the explorer tree, as the user.
    /// @param documentWrites Reads and writes Documentation docs.
    /// @param feedNames      Finds feeds by name.
    @Inject
    CatalogueNotes(final WriteGuard guard,
                   final DocumentAccess documentAccess,
                   final DocumentWrites documentWrites,
                   final FeedNames feedNames) {
        this.guard = guard;
        this.documentAccess = documentAccess;
        this.documentWrites = documentWrites;
        this.feedNames = feedNames;
    }

    /// @param build A build.
    /// @return Its catalogue (its source notes doc's), or empty when it has none.
    Optional<Catalogue> catalogue(final String build) {
        return notesDoc(build).map(doc -> notesOf(build, doc.docRef())).map(SourceNotes::catalogue);
    }

    /// The other source type groups' catalogues in the build's notes (a feed's notes keep one a group,
    /// [GroupCatalogues]), as carried in from the feed's notes.
    ///
    /// @param build A build.
    /// @return Each other group's catalogue; none for a build without notes, or a feed of no other group.
    List<GroupCatalogues.Other> otherGroups(final String build) {
        return notesDoc(build).map(doc -> GroupCatalogues.others(notesOf(build, doc.docRef())))
                .orElse(List.of());
    }

    /// The catalogue the build's notes were carried from: the promoted notes doc its notes are a working copy of.
    ///
    /// @param build A build.
    /// @return The promoted catalogue, or empty when the build's notes aren't a promoted doc's working copy, or it
    /// holds none.
    Optional<Catalogue> promoted(final String build) {
        return notesDoc(build)
                .flatMap(doc -> guard.copyOf(doc.docRef()))
                .flatMap(documentAccess::findDocRef)
                .map(ref -> notesOf(build, ref))
                .map(SourceNotes::catalogue);
    }

    /// What changed in the build's catalogue since the promoted one it started from, for catalogue_event_types'
    /// listing and the build's review.
    ///
    /// @param build A build.
    /// @return The event types added, changed and removed ([CatalogueDiff]); empty when the build didn't start from
    /// a promoted catalogue.
    Optional<CatalogueDiff.Diff> changedSincePromoted(final String build) {
        final Optional<Catalogue> promoted = promoted(build);
        return promoted.map(was -> CatalogueDiff.between(was, catalogue(build).orElse(null)));
    }

    /// A next version's build starts from the promoted catalogue: the source notes beside the promoted pipeline (in
    /// its folder or one above, where promotion put them) carried into the build as a working copy, unless the build
    /// has notes of its own already.
    ///
    /// @param build            The build of the next version.
    /// @param promotedPipeline The promoted pipeline the next version is of.
    /// @return What was carried, said; empty when nothing was (the build has notes, or none were found).
    Optional<String> carryInto(final String build, final DocRef promotedPipeline) {
        return StaleSaves.retried("Source notes of " + build, () -> {
            synchronized (guard.notesLock(build)) {
                return carriedInto(build, promotedPipeline);
            }
        });
    }

    private Optional<String> carriedInto(final String build, final DocRef promotedPipeline) {
        try {
            if (notesDoc(build).isPresent()) {
                return Optional.empty();
            }
            return promotedNotes(promotedPipeline).map(promoted -> carried(build, promoted));
        } catch (final RuntimeException e) {
            LOGGER.debug(() -> LogUtil.message("No source notes carried into build {}: {}", build, e.getMessage()),
                    e);
            return Optional.empty();
        }
    }

    /// A next version's build starts from the promoted catalogue whether or not copy_pipeline has run (otherwise an
    /// agent cataloguing the next version before copying the pipeline finds no catalogue and starts over, the confirmed
    /// event types lost): the source notes beside a promoted feed the build works from carried in as [#carryInto]
    /// carries them, unless the build has notes of its own already, so a later copy_pipeline carries nothing more.
    ///
    /// @param build The build.
    /// @param feeds The existing feeds it works from.
    /// @return What was carried, said; empty when nothing was (the build has notes, or none were found).
    Optional<String> carryBesideFeeds(final String build, final List<String> feeds) {
        return StaleSaves.retried("Source notes of " + build, () -> {
            synchronized (guard.notesLock(build)) {
                return carriedBesideFeeds(build, feeds);
            }
        });
    }

    private Optional<String> carriedBesideFeeds(final String build, final List<String> feeds) {
        try {
            if (feeds.isEmpty() || notesDoc(build).isPresent()) {
                return Optional.empty();
            }
            for (final String feed : feeds) {
                for (final DocRef ref : feedNames.feedsNamed(feed)) {
                    if (guard.buildOf(ref).isPresent()) {
                        // A feed of a build is no promoted feed.
                        continue;
                    }
                    final Optional<DocRef> promoted = promotedNotes(ref)
                            .filter(notes -> guard.buildOf(notes).isEmpty());
                    if (promoted.isPresent()) {
                        return Optional.of(carried(build, promoted.get()));
                    }
                }
            }
            return Optional.empty();
        } catch (final RuntimeException e) {
            LOGGER.debug(() -> LogUtil.message("No source notes carried into build {} from feeds {}: {}", build,
                    feeds, e.getMessage()), e);
            return Optional.empty();
        }
    }

    // The promoted notes carried into the build as a working copy (written back at promotion): what was carried,
    // said.
    private String carried(final String build, final DocRef promoted) {
        final DocRef copy = guard.create(DocumentationDoc.TYPE, promoted.getName(), build, promoted.getUuid(), false,
                null);
        documentWrites.copyFields(promoted, copy, BuildDocumentation.DOC_FIELDS);
        // A translation already copied into the build links to the promoted notes.
        SourceNotesLinks.linkTranslations(guard, documentAccess, build);
        final Map<String, Object> view = notesOf(build, copy);
        final Catalogue catalogue = SourceNotes.catalogue(view);
        final String group = JsonValues.text(view.get(GroupCatalogues.VIEW_GROUP));
        final List<GroupCatalogues.Other> others = GroupCatalogues.others(view);
        return "the source notes '" + promoted.getName() + "' carried into the build (a working copy, written back "
               + "at promotion)" + (catalogue == null
                ? group.isEmpty()
                        ? ""
                        : ", its source-wide notes shared; source type group '" + group + "' starts with a "
                          + "catalogue of its own, empty"
                : ", so " + (group.isEmpty()
                        ? "its catalogue"
                        : "the catalogue of source type group '" + group + "'") + " starts from the promoted one: "
                  + catalogue.eventTypes().size() + " event type(s)") + (others.isEmpty()
                ? ""
                : "; the other groups' catalogues (" + String.join(", ", others.stream()
                        .map(other -> "'" + NullSafe.nonBlankStringElse(other.group(), "the feed's") + "'")
                        .toList()) + ") stay as they are, for comparison only");
    }

    /// Writes the catalogue into the build's source notes, its other notes kept: the doc the build has, else a new
    /// one named for the feed, `<feed> - Source notes`.
    ///
    /// @param session   The session (the doc must be the build's).
    /// @param build     The build.
    /// @param feed      The build's feed, for a new doc's name (and its text, for notes naming no source).
    /// @param catalogue The catalogue.
    void write(final ToolSession session, final String build, final String feed, final Catalogue catalogue) {
        write(session, build, feed, catalogue, null);
    }

    /// As [#write(ToolSession, String, String, Catalogue)], with how the catalogue reads its records kept in the
    /// notes' confirmation (as a reading catalogue_event_types was given is): a translation described in place has
    /// no mapping in the build for it to read them by.
    ///
    /// @param session   The session (the doc must be the build's).
    /// @param build     The build.
    /// @param feed      The build's feed, for a new doc's name (and its text, for notes naming no source).
    /// @param catalogue The catalogue.
    /// @param reading   The reading keys, or null to keep the reading the notes have.
    void write(final ToolSession session,
               final String build,
               final String feed,
               final Catalogue catalogue,
               final Map<String, Object> reading) {
        write(session, build, feed, catalogue, reading, true);
    }

    /// Records in the build's catalogue the rules of its translation that keep records of their own as Unknown on
    /// purpose ([Catalogue#keptUnknown()]), as the translation saved has them, so a later draft from the catalogue (a
    /// next version's, from the promoted notes) keeps them (otherwise a heartbeat rule, say, is lost). Nothing else of
    /// the catalogue or its confirmation changes.
    ///
    /// @param session The session (the notes must be the build's).
    /// @param build   The build.
    /// @param rules   The translation's rules kept as Unknown
    ///                ([stroom.ai.impl.tools.catalogue.CatalogueFromMapping#keptUnknown]).
    /// @return True if the catalogue was written; false when the build has no catalogue, or it records them already.
    boolean recordKeptUnknown(final ToolSession session,
                              final String build,
                              final List<Catalogue.KeptUnknown> rules) {
        return StaleSaves.retried("Source notes of " + build, () -> {
            synchronized (guard.notesLock(build)) {
                final Optional<Catalogue> catalogue = catalogue(build);
                if (catalogue.isEmpty() || catalogue.get().keptUnknown().equals(rules)) {
                    return false;
                }
                write(session, build, build, catalogue.get().withKeptUnknown(rules), null, false);
                return true;
            }
        });
    }

    // Writes the catalogue; recount: the records last counted left out, for the next check to count again.
    private void write(final ToolSession session,
                       final String build,
                       final String feed,
                       final Catalogue catalogue,
                       final Map<String, Object> reading,
                       final boolean recount) {
        // One read-add-write of the notes at a time, whichever tool makes it (record_source_notes takes the same
        // lock): the other's changes read before this one wrote would be lost.
        // Across nodes, where the lock doesn't reach, a save another came between is refused and made again.
        StaleSaves.retried("Source notes of " + build, () -> {
            synchronized (guard.notesLock(build)) {
                written(session, build, feed, catalogue, reading, recount);
            }
        });
    }

    private void written(final ToolSession session,
                         final String build,
                         final String feed,
                         final Catalogue catalogue,
                         final Map<String, Object> reading,
                         final boolean recount) {
        final Optional<WriteGuard.BuildDoc> there = notesDoc(build);
        final String name = there.map(WriteGuard.BuildDoc::name)
                .orElse(FeedDocNames.name(feed, FeedDocNames.SOURCE_NOTES));
        final String text = there.map(doc -> documentWrites.text(doc.docRef())).orElse("");
        final Map<String, Object> notes = new LinkedHashMap<>(NullSafe.map(BuildCatalogueGroup.view(guard,
                documentAccess, build, SourceNotes.readNotes(text))));
        if (NullSafe.isBlankString(ToolText.str(notes.getOrDefault("summary", "")))) {
            // A doc written by hand: its prose under the heading kept as the summary.
            prose(text).ifPresent(summary -> notes.put("summary", summary));
        }
        // Written as catalogue_event_types writes it: the JSON block and the "Event types" table together.
        // The records last counted are left out: the catalogue changed by hand, they are counted again by the next
        // check.
        final Map<String, Object> given = new LinkedHashMap<>(TimelineRoles.filled(catalogue).toJson());
        // Written whole, so none left (the translation keeps none now) takes out those recorded before.
        given.put(Catalogue.KEPT_UNKNOWN, catalogue.keptUnknown().stream().map(Catalogue.KeptUnknown::toJson)
                .toList());
        final Map<String, Object> confirming = new LinkedHashMap<>(NullSafe.map(JsonValues.map(
                notes.get(RecordSourceNotesTool.CONFIRMING))));
        if (recount) {
            confirming.remove(RecordSourceNotesTool.RECORDS);
        }
        if (reading != null) {
            confirming.put(CatalogueEventTypesTool.READING, reading);
        }
        given.put(RecordSourceNotesTool.CONFIRMING, confirming);
        // A catalogue the tool made stays so (its catch-all still the user's to confirm through it); any other is
        // read back from a hand-written translation. Only the rules kept as Unknown recorded: where it came from
        // stays as it was.
        if (!recount && notes.containsKey(RecordSourceNotesTool.MADE_BY)) {
            given.put(RecordSourceNotesTool.MADE_BY, notes.get(RecordSourceNotesTool.MADE_BY));
        } else if (recount) {
            given.put(RecordSourceNotesTool.MADE_BY, RecordSourceNotesTool.madeByTheTool(notes)
                    ? RecordSourceNotesTool.MADE_BY_TOOL
                    : RecordSourceNotesTool.MADE_BY_READ_BACK);
        }
        final String written = RecordSourceNotesTool.textWithCatalogue(NullSafe.nonBlankStringElse(
                ToolText.str(notes.getOrDefault("source", "")), NullSafe.nonBlankStringElse(feed, build)), notes,
                given);
        if (there.isPresent()) {
            guard.checkInBuild(session, there.get().docRef());
            documentWrites.writeText(there.get().docRef(), written);
        } else {
            guard.createFilled(DocumentationDoc.TYPE, name, build, ref -> documentWrites.writeText(ref, written),
                    false, null);
            // Notes made after the translation was written: its XSLT links to them now.
            SourceNotesLinks.linkTranslations(guard, documentAccess, build);
        }
    }

    /// Drops from the build's source notes every catalogue recorded under another source type field than the one the
    /// build's survey keeps now (otherwise, the field switched, the old group's catalogue is offered back as another
    /// group's): its event types and drop rules were told apart by the old field's values. A catalogue recorded with no
    /// source type field is kept.
    ///
    /// @param session The session (the notes must be the build's).
    /// @param build   The build.
    /// @param field   The source type field the build's survey keeps now.
    /// @return What was dropped, said for the agent; empty when nothing was.
    Optional<String> dropRecordedUnderOtherFields(final ToolSession session, final String build, final String field) {
        return StaleSaves.retried("Source notes of " + build, () -> {
            synchronized (guard.notesLock(build)) {
                return droppedUnderOtherFields(session, build, field);
            }
        });
    }

    private Optional<String> droppedUnderOtherFields(final ToolSession session,
                                                     final String build,
                                                     final String field) {
        final Optional<WriteGuard.BuildDoc> there = notesDoc(build);
        if (there.isEmpty() || NullSafe.isBlankString(field)) {
            return Optional.empty();
        }
        final String text = documentWrites.text(there.get().docRef());
        final Map<String, Object> stored = SourceNotes.readNotes(text);
        if (stored == null) {
            return Optional.empty();
        }
        final List<Map<String, Object>> kept = new ArrayList<>();
        final List<Map<String, Object>> dropped = new ArrayList<>();
        for (final Map<String, Object> entry : GroupCatalogues.entries(stored)) {
            if (recordedUnderAnother(entry, field)) {
                dropped.add(entry);
            } else {
                kept.add(entry);
            }
        }
        // Notes from before the list kept one catalogue at their top.
        final boolean top = recordedUnderAnother(stored, field);
        if (top) {
            dropped.add(stored);
        }
        if (dropped.isEmpty()) {
            return Optional.empty();
        }
        final Map<String, Object> remaining = new LinkedHashMap<>(stored);
        remaining.remove(GroupCatalogues.CATALOGUES);
        if (!kept.isEmpty()) {
            remaining.put(GroupCatalogues.CATALOGUES, kept);
        }
        if (top) {
            GroupCatalogues.ENTRY_KEYS.forEach(remaining::remove);
        }
        final Map<String, Object> view = NullSafe.map(BuildCatalogueGroup.view(guard, documentAccess, build,
                remaining));
        final String written = RecordSourceNotesTool.textWithCatalogue(NullSafe.nonBlankStringElse(
                ToolText.str(view.getOrDefault("source", "")), build), view, Map.of());
        guard.checkInBuild(session, there.get().docRef());
        documentWrites.writeText(there.get().docRef(), written);
        return Optional.of(droppedSaid(dropped, field));
    }

    /// @param dropped The catalogues dropped (entries of the notes' list, or the notes themselves).
    /// @param field   The source type field the build's survey keeps now.
    /// @return What the agent is told of them: each group's event types and drop rules by TypeId, the list capped.
    static String droppedSaid(final List<Map<String, Object>> dropped, final String field) {
        final List<String> named = new ArrayList<>();
        final List<String> groups = new ArrayList<>();
        final List<String> was = new ArrayList<>();
        for (final Map<String, Object> entry : dropped) {
            final String group = JsonValues.text(entry.get(GroupCatalogues.GROUP));
            if (!group.isBlank()) {
                groups.add("'" + group + "'");
            }
            final String old = JsonValues.text(JsonValues.mapOrEmpty(entry.get("scope")).get("source_type_field"));
            if (!was.contains(old)) {
                was.add(old);
            }
            for (final Map<String, Object> type : JsonValues.maps(entry.get(SourceNotes.EVENT_TYPES))) {
                named.add(JsonValues.text(type.get("type_id")) + (Boolean.TRUE.equals(type.get("drop"))
                        ? " (drop rule)"
                        : ""));
            }
        }
        final String listed = named.isEmpty()
                ? "no event types"
                : String.join(", ", named.subList(0, Math.min(DROPPED_SAID, named.size())))
                  + (named.size() > DROPPED_SAID
                        ? " and " + (named.size() - DROPPED_SAID) + " more"
                        : "");
        return "The catalogue recorded under the old source type field " + String.join(", ", was.stream()
                .map(old -> "'" + old + "'")
                .toList()) + (groups.isEmpty()
                ? ""
                : " (group " + String.join(", ", groups) + ")") + " was dropped: " + listed + ". Their records "
               + "were told apart by the old field's values; propose the event types again for the build's source "
               + "types by '" + field + "'.";
    }

    // Whether a catalogue (an entry of the notes' list, or notes keeping one at their top) was recorded under a
    // source type field other than the one given.
    private static boolean recordedUnderAnother(final Map<String, Object> catalogue, final String field) {
        final String recorded = JsonValues.text(JsonValues.mapOrEmpty(catalogue.get("scope"))
                .get("source_type_field"));
        return !recorded.isBlank() && !recorded.equals(field);
    }

    /// @param build A build.
    /// @return Its source notes doc, or empty when it has none.
    Optional<DocRef> notesDocRef(final String build) {
        return notesDoc(build).map(WriteGuard.BuildDoc::docRef);
    }

    /// @param pipeline A pipeline (or feed) outside any build.
    /// @return The source notes doc beside it: in its folder, or one of the few above it; empty when there is none.
    Optional<DocRef> notesBeside(final DocRef pipeline) {
        try {
            return promotedNotes(pipeline);
        } catch (final RuntimeException e) {
            LOGGER.debug(() -> LogUtil.message("No source notes found beside {}: {}", pipeline, e.getMessage()), e);
            return Optional.empty();
        }
    }

    /// @param pipeline A pipeline (or feed) outside any build.
    /// @return The notes of the source notes doc beside it ([#notesBeside]); empty when there is none.
    Map<String, Object> notesReadBeside(final DocRef pipeline) {
        return notesBeside(pipeline).map(ref -> NullSafe.map(SourceNotes.readNotes(documentWrites.text(ref))))
                .orElse(Map.of());
    }

    /// @param text  A notes doc's text.
    /// @param block The notes block to hold.
    /// @return The text with that block in place of its own, or after it when it has none.
    static String withBlock(final String text, final String block) {
        final Matcher found = BLOCK.matcher(text);
        if (found.find()) {
            return text.substring(0, found.start()) + block + text.substring(found.end());
        }
        return text.stripTrailing() + "\n\n" + block + "\n";
    }

    // A notes doc's prose: what is under its heading, before its first section or its block.
    private static Optional<String> prose(final String text) {
        final List<String> kept = new ArrayList<>();
        for (final String line : text.lines().toList()) {
            if (line.startsWith("## ") || line.startsWith("<!--")) {
                break;
            }
            if (!line.startsWith("# ")) {
                kept.add(line);
            }
        }
        final String prose = String.join("\n", kept).strip();
        return prose.isEmpty()
                ? Optional.empty()
                : Optional.of(prose);
    }

    // The build's source notes doc (one a build), at its top.
    private Optional<WriteGuard.BuildDoc> notesDoc(final String build) {
        return guard.folderContents(build).stream()
                .filter(doc -> DocumentationDoc.TYPE.equals(doc.type())
                               && FeedDocNames.isNamed(doc.name(), FeedDocNames.SOURCE_NOTES))
                .findFirst();
    }

    // A notes doc's notes as the build reads them: its source type group's catalogue ([BuildCatalogueGroup]).
    private Map<String, Object> notesOf(final String build, final DocRef ref) {
        return NullSafe.map(BuildCatalogueGroup.view(guard, documentAccess, build,
                SourceNotes.readNotes(documentWrites.text(ref))));
    }

    // The source notes doc beside a promoted pipeline (or feed): in its folder, or one of the folders above it.
    private Optional<DocRef> promotedNotes(final DocRef promoted) {
        Optional<DocRef> folder = documentAccess.parent(promoted);
        for (int up = 0; up < FOLDERS_UP && folder.isPresent(); up++) {
            final Optional<DocRef> notes = documentAccess.children(folder.get()).stream()
                    .map(ExplorerNode::getDocRef)
                    .filter(Objects::nonNull)
                    .filter(child -> DocumentationDoc.TYPE.equals(child.getType())
                                     && FeedDocNames.isNamed(child.getName(), FeedDocNames.SOURCE_NOTES))
                    .findFirst();
            if (notes.isPresent()) {
                return notes;
            }
            folder = documentAccess.parent(folder.get());
        }
        return Optional.empty();
    }
}

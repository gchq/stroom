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

import stroom.ai.impl.extraction.ExtractionChange;
import stroom.ai.impl.tools.AbstractBuiltInTool;
import stroom.ai.impl.tools.JsonValues;
import stroom.ai.impl.tools.ToolCall;
import stroom.ai.impl.tools.ToolCallContext;
import stroom.ai.impl.tools.ToolName;
import stroom.ai.impl.tools.ToolRefusal;
import stroom.ai.impl.tools.catalogue.DocumentedReconcile;
import stroom.ai.impl.tools.catalogue.EventType;
import stroom.ai.impl.tools.catalogue.Way;
import stroom.ai.impl.tools.draft.SourceNotes;
import stroom.ai.impl.tools.generation.Condition;
import stroom.ai.impl.workspace.ToolDeadline;
import stroom.mcp.impl.tools.manual.DocumentedManual;
import stroom.mcp.impl.tools.manual.ExtractionEntry;
import stroom.mcp.impl.tools.manual.ManualLookup;
import stroom.mcp.impl.tools.manual.ManualOutline;
import stroom.mcp.impl.tools.manual.ManualSection;
import stroom.mcp.impl.tools.manual.SectionKind;
import stroom.util.shared.NullSafe;

import java.time.Duration;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/// A long manual read a section at a time through `catalogue_event_types` `section`: the section's text with the
/// build's recorded fields above it, the user's pick of the chapters whose event types apply (one form of the
/// chapters with event sections, finer picks in the chat), and which sections are done, kept by Stroom in the source
/// notes ([#KEY]) so a later call, session or agent carries on from the next one. Also the [ManualLookup] the
/// documented step pages by.
final class ManualSections implements ManualLookup {

    /// The source notes' key of the manuals read by section, by Reference doc name.
    static final String KEY = "manual_sections";
    /// catalogue_event_types' argument: a section's id.
    static final String SECTION_ARG = "section";
    /// catalogue_event_types' argument: the user's pick of chapters, given in the chat.
    static final String SECTIONS_ARG = "sections";
    /// The pick's question.
    static final String PICK_QUESTION = "Which chapters' event types apply?";
    /// Every chapter, in [#SECTIONS_ARG].
    static final String ALL = "all";
    /// The result's key of how far the agent is through a manual.
    static final String PROGRESS = "manual_progress";

    private static final String UUID = "uuid";
    private static final String THRESHOLD_CHARS = "threshold_chars";
    private static final String PICKED = "picked";
    private static final String LEFT_OUT = "left_out";
    private static final String DONE = "done";
    private static final String SHA256 = "sha256";
    private static final String TYPES = "types";
    // A manual's sections extracted by a side call: by section id, the section's hash, the model and the entries'
    // flags (a shared value, a likely documentation error), so the documented step flags their types.
    private static final String EXTRACTED = "extracted";
    private static final String BY = "by";
    private static final String FLAGGED = "flagged";
    private static final String ALL_OPTION = "All chapters";
    private static final Pattern ID = Pattern.compile("\\bs\\d+\\b");
    private static final Pattern GIVEN = Pattern.compile("^(?:(.+):)?(s\\d+)$");
    // The most outlines kept: a manual's is worked out again only when its text changes.
    private static final int MOST_OUTLINES = 4;
    // The most characters of the recorded fields and summary given above a section.
    private static final int MOST_SHARED_CHARS = 3_000;
    private static final int MOST_TITLE_CHARS = 80;

    private final RecordSourceNotesTool notes;
    private final Consent consent;
    private volatile Duration extractionWait = Duration.ofSeconds(FocusedLooks.WAIT_SECONDS);
    private final Map<String, ManualOutline> outlines = new LinkedHashMap<>(MOST_OUTLINES, 0.75f, true) {
        @Override
        protected boolean removeEldestEntry(final Map.Entry<String, ManualOutline> eldest) {
            return size() > MOST_OUTLINES;
        }
    };

    /// @param notes   Reads and writes the build's source notes, and reads its Reference docs.
    /// @param consent Asks the user the pick.
    ManualSections(final RecordSourceNotesTool notes, final Consent consent) {
        this.notes = notes;
        this.consent = consent;
    }

    /// @param wait How long a section's side-call extraction is waited for.
    void setExtractionWait(final Duration wait) {
        this.extractionWait = wait;
    }

    /// A manual's entry in [#KEY], as record_source_notes makes it once the manual is whole.
    ///
    /// @param uuid           Its Reference doc's UUID.
    /// @param headerChars    The characters of the doc's heading, before the manual's text.
    /// @param thresholdChars The threshold it was read by section past.
    /// @return The entry.
    static Map<String, Object> entry(final String uuid, final int headerChars, final int thresholdChars) {
        final Map<String, Object> out = new LinkedHashMap<>();
        out.put(UUID, uuid);
        out.put(KeptManuals.HEADER_CHARS, headerChars);
        out.put(THRESHOLD_CHARS, thresholdChars);
        return out;
    }

    /// The manuals read by section after a call keeps some: each kept one's pick and sections done carried over from
    /// the earlier entry of its name where it is the same doc.
    ///
    /// @param earlier The notes' [#KEY] as it was, or null.
    /// @param kept    The entries of the manuals kept in this call, by name.
    /// @return The notes' [#KEY].
    static Map<String, Object> merged(final Object earlier, final Map<String, Object> kept) {
        final Map<String, Object> out = new LinkedHashMap<>(JsonValues.mapOrEmpty(earlier));
        kept.forEach((name, entry) -> {
            final Map<String, Object> was = JsonValues.mapOrEmpty(out.get(name));
            final Map<String, Object> now = new LinkedHashMap<>(JsonValues.mapOrEmpty(entry));
            if (JsonValues.text(was.get(UUID)).equals(JsonValues.text(now.get(UUID)))) {
                for (final String key : List.of(PICKED, LEFT_OUT, DONE, EXTRACTED)) {
                    if (was.get(key) != null) {
                        now.put(key, was.get(key));
                    }
                }
            }
            out.put(name, now);
        });
        return out;
    }

    /// @param value A JSON number, or anything else.
    /// @return Its whole value; 0 for anything not a number.
    static int number(final Object value) {
        return value instanceof final Number number
                ? number.intValue()
                : 0;
    }

    @Override
    public DocumentedManual manual(final String build, final Map<String, Object> notesNow) {
        final List<Held> held = held(NullSafe.map(notesNow));
        if (held.isEmpty()) {
            return DocumentedManual.NONE;
        }
        // The first manual read by section: the one the documented step pages by.
        final Held manual = held.getFirst();
        final Map<String, EventType> types = new LinkedHashMap<>();
        SourceNotes.catalogue(NullSafe.map(notesNow)).eventTypes().forEach(type -> types.putIfAbsent(type.typeId(),
                type));
        final List<ExtractionEntry> entries = new ArrayList<>();
        JsonValues.mapOrEmpty(manual.entry().get(DONE)).forEach((section, done) -> {
            for (final String typeId : JsonValues.strings(JsonValues.mapOrEmpty(done).get(TYPES))) {
                final EventType type = types.get(typeId);
                if (type == null) {
                    continue;
                }
                final List<String> values = values(type);
                for (final String value : values.isEmpty()
                        ? List.of(typeId)
                        : values) {
                    final ExtractionEntry flags = flags(manual, section, value);
                    entries.add(new ExtractionEntry(section, value, type.title(), type.description(), List.of(),
                            List.of(), List.of(), flags != null && flags.sharedValue(), flags == null
                                    ? null
                                    : flags.documentationError()));
                }
            }
        });
        return new DocumentedManual(manual.outline().sections(), entries);
    }

    /// What a catalogue_event_types call naming a section does before any proposals are checked: the pick asked
    /// where the section needs it; a section read (no proposals given); a section marked done empty (proposals=[]).
    ///
    /// @param call      The call.
    /// @param context   Its context.
    /// @param build     The build.
    /// @param given     The section given (`s12`, or `<Reference doc UUID or name>:s12` with several manuals).
    /// @param proposals The proposals given, or null where none were given.
    /// @return The result to give, or empty where the proposals go on to be checked as any are.
    Optional<Map<String, Object>> beforeProposals(final ToolCall call,
                                                  final ToolCallContext context,
                                                  final String build,
                                                  final String given,
                                                  final List<Map<?, ?>> proposals) {
        final Map<String, Object> notesNow = notes.notesOf(build);
        final Located located = located(build, notesNow, given);
        final boolean needsPick = proposals != null || located.section().kind() == SectionKind.EVENT_REFERENCE;
        Held manual = located.manual();
        if (needsPick && !manual.entry().containsKey(PICKED)) {
            final Optional<Map<String, Object>> asked = pick(call, context, build, notesNow, manual);
            if (asked.isPresent()) {
                return asked;
            }
            manual = located(build, notes.notesOf(build), given).manual();
        }
        final ManualSection section = located.section();
        if (needsPick && !picked(manual, section)) {
            throw new ToolRefusal(section.id() + " (" + title(section) + ") is in a part of '" + manual.name()
                                  + "' the user left out: its event types aren't kept. "
                                  + next(manual).map(nextOne -> "The next section to read: " + nextOne + ".")
                                          .orElse("Every section picked is done."));
        }
        if (proposals == null) {
            return Optional.of(read(context, build, notesNow, manual, section));
        }
        if (proposals.isEmpty()) {
            final Map<String, Object> out = new LinkedHashMap<>();
            out.put("section", section.id());
            out.put("done", "none of its event types to propose");
            out.put(PROGRESS, done(context, build, given, List.of()));
            return Optional.of(out);
        }
        return Optional.empty();
    }

    /// Marks a section done, with the event types proposed from it.
    ///
    /// @param context   The call's context.
    /// @param build     The build.
    /// @param given     The section given.
    /// @param proposals The proposals recorded from it.
    /// @return How far the agent is through the manual now ([#PROGRESS]).
    Map<String, Object> done(final ToolCallContext context,
                             final String build,
                             final String given,
                             final List<Map<?, ?>> proposals) {
        final Map<String, Object> notesNow = notes.notesOf(build);
        final Located located = located(build, notesNow, given);
        final Map<String, Object> entry = new LinkedHashMap<>(located.manual().entry());
        final Map<String, Object> done = new LinkedHashMap<>(JsonValues.mapOrEmpty(entry.get(DONE)));
        final Map<String, Object> was = JsonValues.mapOrEmpty(done.get(located.section().id()));
        final Set<String> types = new LinkedHashSet<>(located.section().sha256().equals(was.get(SHA256))
                ? JsonValues.strings(was.get(TYPES))
                : List.of());
        proposals.stream()
                .filter(proposal -> !CatalogueProposals.REMOVE.equals(JsonValues.text(proposal.get(
                        CatalogueProposals.OP))))
                .map(proposal -> JsonValues.text(proposal.get(CatalogueProposals.TYPE_ID)))
                .filter(typeId -> !typeId.isBlank())
                .forEach(types::add);
        final Map<String, Object> now = new LinkedHashMap<>();
        now.put(SHA256, located.section().sha256());
        now.put(TYPES, List.copyOf(types));
        done.put(located.section().id(), now);
        entry.put(DONE, done);
        write(context, build, notesNow, located.manual().name(), entry);
        return progress(new Held(located.manual().name(), entry, located.manual().outline()));
    }

    /// @param build    The build.
    /// @param notesNow Its source notes.
    /// @return How far the agent is through its first manual read by section, where it has one not yet done.
    Optional<Map<String, Object>> progress(final String build, final Map<String, Object> notesNow) {
        if (JsonValues.mapOrEmpty(NullSafe.map(notesNow).get(KEY)).isEmpty()) {
            return Optional.empty();
        }
        return held(notesNow).stream()
                .map(ManualSections::progress)
                .filter(progress -> progress.containsKey("next"))
                .findFirst();
    }

    // The section's text, the fields the agent recorded above it, and how far the agent is; in the chat, an event
    // section's types extracted by a side call in place of its text.
    private Map<String, Object> read(final ToolCallContext context,
                                     final String build,
                                     final Map<String, Object> notesNow,
                                     final Held manual,
                                     final ManualSection section) {
        final Map<String, Object> out = new LinkedHashMap<>();
        out.put("manual", manual.name());
        final Map<String, Object> about = new LinkedHashMap<>();
        about.put("id", section.id());
        about.put("heading", String.join(" > ", section.headingPath()));
        about.put("kind", section.kind().id());
        about.put("lines", (section.startLine() + 1) + "-" + section.endLine());
        about.put("chars", section.chars());
        out.put("section", about);
        final String shared = shared(notesNow);
        if (!shared.isEmpty()) {
            // The shared reference, so a section's codes and labels read as the field reference says.
            out.put("recorded_fields", shared);
        }
        final int from = manual.outline().contextLine(section);
        if (from < section.startLine()) {
            out.put("before", manual.outline().text(from, section.startLine()).strip());
        }
        final String text = manual.outline().text(section);
        final List<String> fields = JsonValues.maps(notesNow.get("fields")).stream()
                .map(field -> JsonValues.text(field.get("field")))
                .filter(name -> !name.isBlank())
                .toList();
        // Not counted against the call's time limit, as other side calls aren't.
        final Optional<SectionExtraction.Extracted> extracted = ToolDeadline.paused(() -> SectionExtraction.of(
                context.sideCalls(), section, text, shared, fields, extractionWait));
        if (extracted.isPresent() && extracted.get().failed() == null) {
            return extracted(context, build, manual, section, text, extracted.get(), out);
        }
        extracted.ifPresent(failed -> out.put("extraction_failed", "No side call's extraction (" + failed.failed()
                                                                  + "): read the text yourself."));
        out.put("text", text);
        final Map<String, Object> progress = progress(manual);
        out.put(PROGRESS, progress);
        out.put("hint", switch (section.kind()) {
            case FIELD_REFERENCE, GLOSSARY -> "Record its fields and conventions (labels, time format, how values "
                                              + "are written) through record_source_notes fields and summary: they "
                                              + "come above every section after. ";
            default -> "";
        } + "Propose the event types it documents: " + ToolName.CATALOGUE_EVENT_TYPES.id() + " build=" + build
                        + " section=" + section.id() + " proposals=[...] (basis documentation), or proposals=[] "
                        + "where it documents none. Then read the next.");
        return out;
    }

    // The section's event types as a side call extracted them, in place of its text; the model and the entries'
    // flags kept in the notes.
    private Map<String, Object> extracted(final ToolCallContext context,
                                          final String build,
                                          final Held manual,
                                          final ManualSection section,
                                          final String text,
                                          final SectionExtraction.Extracted extracted,
                                          final Map<String, Object> out) {
        final Map<String, Object> now = new LinkedHashMap<>();
        now.put(SHA256, section.sha256());
        now.put(BY, extracted.by());
        now.put(FLAGGED, extracted.entries().stream()
                .filter(ExtractionEntry::unverified)
                .map(one -> {
                    final Map<String, Object> flag = new LinkedHashMap<>();
                    flag.put("value", one.value());
                    if (one.sharedValue()) {
                        flag.put("shared_value", true);
                    }
                    if (!one.documentationError().isBlank()) {
                        flag.put("documentation_error", one.documentationError());
                    }
                    return flag;
                })
                .toList());
        // Written by this call's thread once the side call is done, the notes read again under their lock: the side
        // call itself writes nothing, and an entry another call wrote while it ran is kept.
        final Map<String, Object> entry = new LinkedHashMap<>(manual.entry());
        notes.changeManualSections(context, build, sections -> {
            final Map<String, Object> current = new LinkedHashMap<>(JsonValues.mapOrEmpty(sections.get(
                    manual.name())));
            if (current.isEmpty()) {
                return sections;
            }
            final Map<String, Object> all = new LinkedHashMap<>(JsonValues.mapOrEmpty(current.get(EXTRACTED)));
            all.put(section.id(), now);
            current.put(EXTRACTED, all);
            sections.put(manual.name(), current);
            entry.clear();
            entry.putAll(current);
            return sections;
        });
        out.put("text_chars", text.length());
        out.put(EXTRACTED, extracted.entries().stream().map(one -> SectionExtraction.said(one, text)).toList());
        out.put("extracted_by", extracted.by());
        if (!extracted.leftOut().isEmpty()) {
            out.put("extraction_left_out", extracted.leftOut());
        }
        out.put(PROGRESS, progress(new Held(manual.name(), entry, manual.outline())));
        out.put("hint", "The section's event types as a side call (" + extracted.by() + ") extracted them, its "
                        + "text not shown: map each to a proposal (TypeId, action, placements; recognised_by as "
                        + "given, else the field its value is in; examples from example_texts; basis "
                        + "documentation): " + ToolName.CATALOGUE_EVENT_TYPES.id() + " build=" + build + " section="
                        + section.id() + " proposals=[...], or proposals=[] where none apply. Then read the next.");
        return out;
    }

    // The flags a side call's extraction gave the value in the section, where it is still of the section's text.
    private static ExtractionEntry flags(final Held manual, final String sectionId, final String value) {
        final Map<String, Object> extracted = JsonValues.mapOrEmpty(JsonValues.mapOrEmpty(manual.entry().get(
                EXTRACTED)).get(sectionId));
        final boolean current = manual.outline().sections().stream()
                .anyMatch(section -> section.id().equals(sectionId) && section.sha256().equals(extracted.get(
                        SHA256)));
        if (!current) {
            return null;
        }
        final String plain = DocumentedReconcile.normalised(value);
        return JsonValues.maps(extracted.get(FLAGGED)).stream()
                .filter(flag -> DocumentedReconcile.normalised(JsonValues.text(flag.get("value"))).equals(plain))
                .findFirst()
                .map(flag -> new ExtractionEntry(sectionId, value, null, null, null, null, null,
                        JsonValues.truthy(flag.get("shared_value")), JsonValues.text(flag.get(
                        "documentation_error"))))
                .orElse(null);
    }

    // The build's recorded summary and fields, short, as given above each section.
    private static String shared(final Map<String, Object> notesNow) {
        final StringBuilder out = new StringBuilder(JsonValues.text(notesNow.get("summary")).strip());
        for (final Map<String, Object> field : JsonValues.maps(notesNow.get("fields"))) {
            final String path = JsonValues.text(field.get("event_logging_path"));
            final String line = JsonValues.text(field.get("field")) + ": " + JsonValues.text(field.get("meaning"))
                                + (path.isEmpty()
                    ? ""
                    : " (" + path + ")");
            if (out.length() + line.length() + 1 > MOST_SHARED_CHARS) {
                out.append("\n...");
                break;
            }
            out.append(out.isEmpty()
                    ? ""
                    : "\n").append(line);
        }
        return out.toString();
    }

    // The pick, asked in a form; given back where the form couldn't ask it and the call gave no answer from the chat.
    private Optional<Map<String, Object>> pick(final ToolCall call,
                                               final ToolCallContext context,
                                               final String build,
                                               final Map<String, Object> notesNow,
                                               final Held manual) {
        final List<ManualOutline.Chapter> chapters = manual.outline().chapters().stream()
                .filter(chapter -> chapter.eventSections() > 0)
                .toList();
        final List<String> given = NullSafe.list(AbstractBuiltInTool.stringListArg(call, SECTIONS_ARG));
        final List<String> picked = new ArrayList<>();
        final List<String> leftOut = new ArrayList<>();
        if (!given.isEmpty() && consent.takesChatAnswer(context, ToolName.CATALOGUE_EVENT_TYPES.id(),
                PICK_QUESTION)) {
            for (final String id : given) {
                final String plain = id.strip();
                final boolean out = plain.startsWith("-");
                final String named = out
                        ? plain.substring(1).strip()
                        : plain;
                if (!ALL.equalsIgnoreCase(named) && manual.outline().sections().stream()
                        .noneMatch(section -> section.id().equals(named))) {
                    throw new ToolRefusal(SECTIONS_ARG + ": '" + id + "' is no section of '" + manual.name()
                                          + "': give 'all', chapters by their first section's id, and '-s12' to "
                                          + "leave one out. Nothing was recorded.");
                }
                (out
                        ? leftOut
                        : picked).add(ALL.equalsIgnoreCase(named)
                        ? ALL
                        : named);
            }
        } else {
            final Map<String, String> options = new LinkedHashMap<>();
            final Map<String, String> ids = new LinkedHashMap<>();
            options.put(ALL_OPTION, "every chapter's event types");
            ids.put(ALL_OPTION, ALL);
            for (final ManualOutline.Chapter chapter : chapters) {
                final String option = chapter.id() + " " + cut(chapter.title());
                options.put(option, chapter.eventSections() + " event sections");
                ids.put(option, chapter.id());
            }
            final Optional<Consent.Picked> answer = consent.pick(call, context.formTitled("Manual chapters"),
                    ToolName.CATALOGUE_EVENT_TYPES.id(), "Which chapters of '" + manual.name() + "' describe events "
                                                         + "your organisation logs? The event types of chapters "
                                                         + "left out aren't kept (such as those needing a licence "
                                                         + "or setting you don't have).", PICK_QUESTION, options,
                    "Sections to leave out (ids, optional)", null);
            if (answer.isEmpty()) {
                consent.askInChat(context, ToolName.CATALOGUE_EVENT_TYPES.id(), PICK_QUESTION);
                final Map<String, Object> out = new LinkedHashMap<>();
                out.put("status", "needs_choice");
                out.put("manual", manual.name());
                out.put("chapters", chapters.stream()
                        .map(chapter -> chapter.id() + " " + cut(chapter.title()) + ": " + chapter.eventSections()
                                        + " event sections")
                        .toList());
                out.put("hint", consent.whyInChat(context, ToolName.CATALOGUE_EVENT_TYPES.id(), PICK_QUESTION)
                                + ": ask the user in the chat which of these chapters describe events their "
                                + "organisation logs (event types of those left out aren't kept), then call again "
                                + "as now with " + SECTIONS_ARG + "=['all'] or the chapters' ids, '-s12' leaving "
                                + "out one section.");
                return Optional.of(out);
            }
            answer.get().chosen().forEach(option -> picked.add(ids.get(option)));
            final Matcher matcher = ID.matcher(answer.get().text());
            while (matcher.find()) {
                leftOut.add(matcher.group());
            }
        }
        final Map<String, Object> entry = new LinkedHashMap<>(manual.entry());
        entry.put(PICKED, picked.contains(ALL)
                ? List.of(ALL)
                : List.copyOf(picked));
        entry.put(LEFT_OUT, List.copyOf(leftOut));
        write(context, build, notesNow, manual.name(), entry);
        return Optional.empty();
    }

    private void write(final ToolCallContext context,
                       final String build,
                       final Map<String, Object> notesNow,
                       final String name,
                       final Map<String, Object> entry) {
        notes.recordManualSections(context, build, withEntry(notesNow, name, entry));
    }

    private static Map<String, Object> withEntry(final Map<String, Object> notesNow,
                                                 final String name,
                                                 final Map<String, Object> entry) {
        final Map<String, Object> all = new LinkedHashMap<>(JsonValues.mapOrEmpty(notesNow.get(KEY)));
        all.put(name, entry);
        return all;
    }

    // How far the agent is through a manual's picked event sections.
    private static Map<String, Object> progress(final Held manual) {
        final Map<String, Object> out = new LinkedHashMap<>();
        out.put("manual", manual.name());
        if (!manual.entry().containsKey(PICKED)) {
            out.put("event_sections", manual.outline().countsByKind().get(SectionKind.EVENT_REFERENCE));
            out.put("next", "the user's pick of chapters, asked with the first event section read");
            return out;
        }
        final List<ManualSection> picked = manual.outline().sections().stream()
                .filter(section -> section.kind() == SectionKind.EVENT_REFERENCE)
                .filter(section -> picked(manual, section))
                .toList();
        final long done = picked.stream().filter(section -> isDone(manual, section)).count();
        out.put(PICKED, String.join(", ", JsonValues.strings(manual.entry().get(PICKED))));
        out.put("done", "sections done " + done + " of " + picked.size() + " event-reference sections picked");
        next(manual).ifPresent(next -> out.put("next", next));
        return out;
    }

    // The first event section picked and not done, as "id heading (lines, chars)".
    private static Optional<String> next(final Held manual) {
        return manual.outline().sections().stream()
                .filter(section -> section.kind() == SectionKind.EVENT_REFERENCE)
                .filter(section -> picked(manual, section))
                .filter(section -> !isDone(manual, section))
                .findFirst()
                .map(section -> section.id() + " " + title(section) + " (" + section.chars() + " chars)");
    }

    private static boolean isDone(final Held manual, final ManualSection section) {
        return section.sha256().equals(JsonValues.mapOrEmpty(JsonValues.mapOrEmpty(manual.entry().get(DONE))
                .get(section.id())).get(SHA256));
    }

    // True if the user's pick takes in the section: all or its chapter or itself picked, neither left out.
    private static boolean picked(final Held manual, final ManualSection section) {
        final List<String> picked = JsonValues.strings(manual.entry().get(PICKED));
        final List<String> leftOut = JsonValues.strings(manual.entry().get(LEFT_OUT));
        final String chapter = chapterOf(manual.outline(), section);
        if (leftOut.contains(section.id()) || leftOut.contains(chapter)) {
            return false;
        }
        return picked.contains(ALL) || picked.contains(section.id()) || picked.contains(chapter);
    }

    // The id of the chapter the section is in, or "" for one before the first chapter.
    private static String chapterOf(final ManualOutline outline, final ManualSection section) {
        final List<ManualSection> sections = outline.sections();
        final int at = sections.indexOf(section);
        for (final ManualOutline.Chapter chapter : outline.chapters()) {
            final int first = indexOf(sections, chapter.id());
            if (at >= first && at < first + chapter.sections()) {
                return chapter.id();
            }
        }
        return "";
    }

    private static int indexOf(final List<ManualSection> sections, final String id) {
        for (int i = 0; i < sections.size(); i++) {
            if (sections.get(i).id().equals(id)) {
                return i;
            }
        }
        return -1;
    }

    private static String title(final ManualSection section) {
        final List<String> path = section.headingPath();
        return cut(String.join(" > ", path.subList(Math.max(0, path.size() - 2), path.size())));
    }

    private static String cut(final String text) {
        return text.length() <= MOST_TITLE_CHARS
                ? text
                : text.substring(0, MOST_TITLE_CHARS - 3) + "...";
    }

    // The manual and section a given section names.
    private Located located(final String build, final Map<String, Object> notesNow, final String given) {
        final Matcher matcher = GIVEN.matcher(NullSafe.string(given).strip());
        if (!matcher.matches()) {
            throw new ToolRefusal(SECTION_ARG + " is a section's id from the manual's outline, such as 's12', not '"
                                  + given + "'.");
        }
        final List<Held> held = held(notesNow);
        if (held.isEmpty()) {
            throw new ToolRefusal("Build " + build + " holds no manual read by section: " + SECTION_ARG + " is for a "
                                  + "manual record_source_notes said is read by section.");
        }
        final String which = matcher.group(1);
        final Held manual;
        if (which == null) {
            if (held.size() > 1) {
                throw new ToolRefusal("Build " + build + " holds " + held.size() + " manuals read by section ("
                                      + String.join(", ", held.stream().map(Held::name).toList()) + "): give "
                                      + SECTION_ARG + " as '<manual name>:s12'.");
            }
            manual = held.getFirst();
        } else {
            manual = held.stream()
                    .filter(one -> one.name().equals(which) || JsonValues.text(one.entry().get(UUID)).equals(which))
                    .findFirst()
                    .orElseThrow(() -> new ToolRefusal("No manual '" + which + "' read by section: "
                                                       + held.stream().map(Held::name).toList() + "."));
        }
        final String id = matcher.group(2);
        final ManualSection section = manual.outline().sections().stream()
                .filter(one -> one.id().equals(id))
                .findFirst()
                .orElseThrow(() -> new ToolRefusal("'" + manual.name() + "' has no section " + id + ": its sections "
                                                   + "are s1 to s" + manual.outline().sections().size() + "."));
        return new Located(manual, section);
    }

    // The build's manuals read by section, each outlined from its Reference doc as it is now.
    private List<Held> held(final Map<String, Object> notesNow) {
        final List<Held> out = new ArrayList<>();
        JsonValues.mapOrEmpty(notesNow.get(KEY)).forEach((name, value) -> {
            final Map<String, Object> entry = JsonValues.mapOrEmpty(value);
            notes.documentationText(JsonValues.text(entry.get(UUID))).ifPresent(body -> {
                final int header = Math.clamp(number(entry.get(KeptManuals.HEADER_CHARS)), 0, body.length());
                out.add(new Held(name, entry, outline(body.substring(header))));
            });
        });
        return out;
    }

    private ManualOutline outline(final String manual) {
        final String key = ExtractionChange.sha256(manual);
        synchronized (outlines) {
            return outlines.computeIfAbsent(key, ignored -> ManualOutline.of(manual));
        }
    }

    // The values an event type's conditions test a field for, not negated.
    private static List<String> values(final EventType type) {
        final List<String> out = new ArrayList<>();
        for (final Way way : NullSafe.list(type.recognisedBy())) {
            for (final Condition condition : NullSafe.list(way.when())) {
                if (condition.field() != null && !condition.not()) {
                    if (condition.equalTo() != null) {
                        out.add(condition.equalTo());
                    }
                    out.addAll(NullSafe.list(condition.oneOf()));
                }
            }
        }
        return out;
    }

    /// A manual read by section: its Reference doc's name, its notes entry and its outline.
    private record Held(String name, Map<String, Object> entry, ManualOutline outline) {

    }

    /// A section given, and the manual it is in.
    private record Located(Held manual, ManualSection section) {

    }
}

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
import stroom.ai.impl.tools.ToolCaller;
import stroom.ai.impl.tools.ToolName;
import stroom.ai.impl.tools.ToolRefusal;
import stroom.ai.impl.tools.ToolRunContext;
import stroom.ai.impl.tools.catalogue.Catalogue;
import stroom.ai.impl.tools.catalogue.DocumentedReconcile;
import stroom.ai.impl.tools.catalogue.EventType;
import stroom.ai.impl.tools.catalogue.Way;
import stroom.ai.impl.tools.draft.SourceNotes;
import stroom.ai.impl.tools.generation.Condition;
import stroom.ai.impl.workspace.ToolDeadline;
import stroom.mcp.impl.tools.manual.DocumentedManual;
import stroom.mcp.impl.tools.manual.ExamplePointer;
import stroom.mcp.impl.tools.manual.ExtractionEntry;
import stroom.mcp.impl.tools.manual.ManualExtraction;
import stroom.mcp.impl.tools.manual.ManualLookup;
import stroom.mcp.impl.tools.manual.ManualOutline;
import stroom.mcp.impl.tools.manual.ManualSection;
import stroom.mcp.impl.tools.manual.SectionKind;
import stroom.util.shared.NullSafe;

import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Collection;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.function.UnaryOperator;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.regex.PatternSyntaxException;

/// A long manual read a section at a time through `catalogue_event_types` `section`: the section's text with the
/// build's recorded fields above it, the user's pick of the chapters whose event types apply (one form of the
/// chapters with event sections, finer picks in the chat), and which sections are done. What Stroom keeps of it is in
/// the manual's parsed-documentation cache ([#cacheName]), a Documentation doc beside its Reference doc, per feed: the
/// doc and the text's hash, the pick, and each section done by its hash, with the event types it gave, their examples
/// by pointer and the model that extracted them, so a later call, session, build or agent carries on from the next
/// section, and a changed manual's unchanged sections stay done. The source notes name the manuals read by section
/// ([#KEY]). Also the [ManualLookup] the documented step pages by.
final class ManualSections implements ManualLookup {

    /// The source notes' key of the manuals read by section: each one's Reference doc UUID, by its name.
    static final String KEY = "manual_sections";
    /// The key of a Reference doc's UUID.
    static final String UUID = "uuid";
    /// catalogue_event_types' argument: a section's id.
    static final String SECTION_ARG = "section";
    /// catalogue_event_types' argument: the user's pick of chapters, given in the chat.
    static final String SECTIONS_ARG = "sections";
    /// catalogue_event_types' argument: the sections the user asked to be extracted again.
    static final String RE_EXTRACT_ARG = "re_extract";
    /// A proposal's key, with section: its examples, each `{line, lines}` in the section.
    static final String EXAMPLES = "examples";
    /// The pick's question.
    static final String PICK_QUESTION = "Which chapters' event types apply?";
    /// Every chapter, in [#SECTIONS_ARG]; every section, in [#RE_EXTRACT_ARG].
    static final String ALL = "all";
    /// The result's key of how far the agent is through a manual.
    static final String PROGRESS = "manual_progress";

    private static final String REFERENCE = "reference";
    // The fewest letters and digits a message run together with another in one table cell is taken from.
    private static final int MIN_RUN_TOGETHER = 4;
    private static final String REFERENCE_UUID = "reference_uuid";
    private static final String TEXT_SHA256 = "text_sha256";
    private static final String VERSION = "extraction_version";
    private static final String THRESHOLD_CHARS = "threshold_chars";
    // The user's pick: "all", chapters by title, sections by hash.
    private static final String PICKED = "picked";
    // What the user left out: chapters by title, sections by hash.
    private static final String LEFT_OUT = "left_out";
    // The sections done, by hash: each one's id then, the event types it gave, their examples and who extracted them.
    private static final String DONE = "done";
    // The sections a side call extracted, by hash: each one's id then, the model and the entries' flags (a shared
    // value, a likely documentation error), so the documented step flags their types.
    private static final String EXTRACTED = "extracted";
    private static final String FLAGGED = "flagged";
    private static final String ID = "id";
    private static final String TYPES = "types";
    private static final String BY = "by";
    private static final String AT = "at";
    private static final String LINE = "line";
    private static final String LINES = "lines";
    private static final String PARSED = " - Parsed";
    private static final String ALL_OPTION = "All chapters";
    private static final Pattern ID_PATTERN = Pattern.compile("\\bs\\d+\\b");
    private static final Pattern GIVEN = Pattern.compile("^(?:(.+):)?(s\\d+)$");
    private static final Pattern TOKEN_SPLIT = Pattern.compile("[^\\p{L}\\p{N}_.\\-/]+");
    // The most outlines kept: a manual's is worked out again only when its text changes.
    private static final int MOST_OUTLINES = 4;
    // The most characters of the recorded fields and summary given above a section.
    private static final int MOST_SHARED_CHARS = 3_000;
    private static final int MOST_TITLE_CHARS = 80;
    // The most event types of changed sections named in the progress.
    private static final int MOST_CHANGED_NAMED = 20;
    // The most messages or sections named in a section's refusal or listing.
    private static final int MOST_NAMED = 4;

    private final RecordSourceNotesTool notes;
    private final Consent consent;
    private volatile Duration extractionWait = Duration.ofSeconds(FocusedLooks.WAIT_SECONDS);
    private final Map<String, Outlined> outlines = new LinkedHashMap<>(MOST_OUTLINES, 0.75f, true) {
        @Override
        protected boolean removeEldestEntry(final Map.Entry<String, Outlined> eldest) {
            return size() > MOST_OUTLINES;
        }
    };

    /// @param notes   Reads and writes the build's source notes, its Reference docs and their caches.
    /// @param consent Asks the user the pick.
    ManualSections(final RecordSourceNotesTool notes, final Consent consent) {
        this.notes = notes;
        this.consent = consent;
    }

    /// @param wait How long a section's side-call extraction is waited for.
    void setExtractionWait(final Duration wait) {
        this.extractionWait = wait;
    }

    /// @param referenceName A Reference doc's name.
    /// @return The name of its parsed-documentation cache, `<Reference doc name> - Parsed` (a reference doc's name
    /// still, so promotion puts it beside the feed with the manual).
    static String cacheName(final String referenceName) {
        return referenceName + PARSED;
    }

    /// A manual's cache once record_source_notes keeps it whole: the doc and where the manual starts in it, its text's
    /// hash, the threshold and the extraction version, what the cache held kept (the pick, and the sections done by
    /// hash, so a changed manual's unchanged sections stay done); the sections done dropped where the extraction
    /// version has changed.
    ///
    /// @param earlier The cache as it was, or empty.
    /// @param manual  The manual kept.
    /// @return The cache.
    static Map<String, Object> cached(final Map<String, Object> earlier, final Kept manual) {
        final Map<String, Object> out = new LinkedHashMap<>(earlier);
        if (number(earlier.get(VERSION)) != ManualExtraction.VERSION) {
            out.remove(DONE);
        }
        out.put(REFERENCE_UUID, manual.uuid());
        out.put(TEXT_SHA256, ExtractionChange.sha256(manual.manual()));
        out.put(VERSION, ManualExtraction.VERSION);
        out.put(KeptManuals.HEADER_CHARS, manual.headerChars());
        out.put(THRESHOLD_CHARS, manual.thresholdChars());
        return out;
    }

    /// @param referenceName The Reference doc's name.
    /// @param cache         The cache.
    /// @return The cache doc's text: a heading, what it is, and the cache as the block the tools read back.
    static String cacheText(final String referenceName, final Map<String, Object> cache) {
        return "# " + cacheName(referenceName) + "\n\nWhat Stroom AI extracted from '" + referenceName + "' a section "
               + "at a time: the user's pick of its chapters, the sections done (by their text's hash), the event "
               + "types each gave with their examples by line, and which model extracted them. Kept and read back by "
               + "the tools.\n\n" + SourceNotes.block(cache) + "\n";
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
        final List<Held> held = held(build, NullSafe.map(notesNow));
        if (held.isEmpty()) {
            return DocumentedManual.NONE;
        }
        // The first manual read by section: the one the documented step pages by.
        final Held manual = held.getFirst();
        final Map<String, EventType> types = new LinkedHashMap<>();
        NullSafe.list(NullSafe.get(SourceNotes.catalogue(NullSafe.map(notesNow)), Catalogue::eventTypes))
                .forEach(type -> types.putIfAbsent(type.typeId(), type));
        // A type's own values: those the fewest types test (not a field every type of a service tests, say).
        final Map<String, Integer> testedBy = new HashMap<>();
        types.values().forEach(type -> new LinkedHashSet<>(values(type)).forEach(value -> testedBy.merge(value, 1,
                Integer::sum)));
        final List<ExtractionEntry> entries = new ArrayList<>();
        for (final ManualSection section : manual.outline().sections()) {
            final Map<String, Object> done = doneOf(manual, section);
            final Map<String, Object> examples = JsonValues.mapOrEmpty(done.get(EXAMPLES));
            for (final String typeId : JsonValues.strings(done.get(TYPES))) {
                final EventType type = types.get(typeId);
                if (type == null) {
                    continue;
                }
                final List<ExamplePointer> pointers = JsonValues.maps(examples.get(typeId)).stream()
                        .map(pointer -> new ExamplePointer(section.id(), number(pointer.get(LINE)),
                                Math.max(1, number(pointer.get(LINES)))))
                        .toList();
                final List<String> values = own(values(type), testedBy);
                for (final String value : values.isEmpty()
                        ? List.of(typeId)
                        : values) {
                    final ExtractionEntry flags = flags(manual, section, value);
                    entries.add(new ExtractionEntry(section.id(), value, type.title(), type.description(),
                            List.of(), List.of(), pointers, flags != null && flags.sharedValue(), flags == null
                                    ? null
                                    : flags.documentationError()));
                }
            }
        }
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
        if (manual.cache().containsKey(PICKED)
            && !NullSafe.list(AbstractBuiltInTool.stringListArg(call, SECTIONS_ARG)).isEmpty()) {
            // The pick is the user's, made once: chapters given after it would otherwise go unheeded, unsaid.
            final List<String> leftOut = JsonValues.strings(manual.cache().get(LEFT_OUT));
            throw new ToolRefusal("Nothing recorded: the user's pick of chapters of '" + manual.name() + "' is made "
                                  + "(picked: " + cut(String.join(", ", JsonValues.strings(manual.cache().get(PICKED))))
                                  + (leftOut.isEmpty()
                    ? ""
                    : "; left out: " + cut(String.join(", ", leftOut))) + "), and " + SECTIONS_ARG
                                  + "= doesn't change it. Read the section without " + SECTIONS_ARG + "=.");
        }
        if (needsPick && !manual.cache().containsKey(PICKED)) {
            final Optional<Map<String, Object>> asked = pick(call, context, build, manual);
            if (asked.isPresent()) {
                return asked;
            }
            manual = located(build, notes.notesOf(build), given).manual();
        }
        final ManualSection section = located.section();
        if (needsPick && !picked(manual, section)) {
            throw new ToolRefusal(section.id() + " (" + title(section) + ") is in a part of '" + manual.name()
                                  + "' the user left out: its event types aren't kept. "
                                  + next(manual, owned(notes.notesOf(build), manual.outline()))
                                          .map(nextOne -> "The next section to read: " + nextOne + ".")
                                          .orElse("Every section picked is done."));
        }
        if (proposals == null) {
            return Optional.of(read(context, build, notesNow, manual, section));
        }
        if (proposals.isEmpty()) {
            final Map<String, Object> out = new LinkedHashMap<>();
            out.put("section", section.id());
            out.put("done", "none of its event types to propose");
            out.put(PROGRESS, done(context, build, given, List.of(), Map.of()));
            return Optional.of(out);
        }
        return Optional.empty();
    }

    /// The event types proposed with a section, whatever basis they are given, whose rules also recognise messages
    /// only other event sections of the manual give: one event type per documented message, each sent with its own
    /// section. A message the section gives too (one two sections both give) is the section's; a value no section
    /// gives (one only the sample has) is unaffected.
    ///
    /// @param build     The build.
    /// @param given     The section given.
    /// @param proposals The proposals given with it.
    /// @return Why nothing is recorded, naming the other sections reached, for the refusal; empty where every
    /// documented proposal keeps to the section.
    Optional<String> beyondSection(final String build, final String given, final List<Map<?, ?>> proposals) {
        final Map<String, Object> notesNow = notes.notesOf(build);
        final Located located = located(build, notesNow, given);
        final ManualOutline outline = located.manual().outline();
        final Outlined outlined = outlined(outline);
        final int at = outline.sections().indexOf(located.section());
        final List<String> reaching = new ArrayList<>();
        for (final Map<?, ?> proposal : proposals) {
            final String op = JsonValues.text(proposal.get(CatalogueProposals.OP));
            final String typeId = JsonValues.text(proposal.get(CatalogueProposals.TYPE_ID));
            // A type sent with a section comes from it, whatever basis it is given (none is the agent's own).
            final boolean adds = CatalogueProposals.ADD.equals(op) || CatalogueAcrossGroups.ADOPT.equals(op);
            final boolean changesRule = CatalogueProposals.CHANGE.equals(op) && proposal.get("recognised_by") != null;
            if (!(adds || changesRule)) {
                continue;
            }
            final List<Test> tests = tests(JsonValues.maps(proposal.get("recognised_by")));
            final Set<String> values = new LinkedHashSet<>();
            final Set<String> sections = new LinkedHashSet<>();
            outlined.messages().forEach((value, where) -> {
                if (!where.contains(at) && tests.stream().anyMatch(test -> test.recognises(value))) {
                    values.add(value);
                    where.forEach(index -> sections.add(outline.sections().get(index).id()));
                }
            });
            if (!values.isEmpty()) {
                reaching.add(typeId + " recognises " + some(values) + " of " + some(sections));
            }
        }
        return reaching.isEmpty()
                ? Optional.empty()
                : Optional.of("Nothing recorded: one event type per documented message, each sent with its own "
                              + "section. " + String.join("; ", reaching) + ".");
    }

    /// The event types proposed with a section whose rule recognises none of the messages the section gives: a
    /// section's event types are those of its own messages, so one recognising none of them was sent with the wrong
    /// section (or describes a message the manual doesn't). A message spelt another way (case, spaces or punctuation
    /// apart) counts as the section's. A type the sample's records have a value of, a proposal giving no rule, and a
    /// section giving no messages are unaffected.
    ///
    /// @param build        The build.
    /// @param given        The section given.
    /// @param proposals    The proposals sent with it.
    /// @param sampleValues Every value of the sample's records.
    /// @return Why they aren't recorded, naming the section's messages, for the refusal; empty where none is wrong.
    Optional<String> noneOfSection(final String build,
                                   final String given,
                                   final List<Map<?, ?>> proposals,
                                   final Set<String> sampleValues) {
        final Located located = located(build, notes.notesOf(build), given);
        final Set<String> own = located.manual().outline().messages(located.section());
        if (own.isEmpty()) {
            return Optional.empty();
        }
        final Set<String> ownLetters = new HashSet<>();
        own.forEach(message -> ownLetters.add(lettersAndDigits(message)));
        final List<String> elsewhere = new ArrayList<>();
        for (final Map<?, ?> proposal : proposals) {
            if (!givesRule(proposal)) {
                continue;
            }
            final List<String> values = values(proposal);
            if (values.stream().anyMatch(sampleValues::contains)) {
                continue;
            }
            final List<Test> tests = tests(JsonValues.maps(proposal.get("recognised_by")));
            final boolean recognisesOwn = own.stream()
                    .anyMatch(message -> tests.stream().anyMatch(test -> test.recognises(message)))
                    || values.stream().anyMatch(value -> ownLetters.contains(lettersAndDigits(value))
                                                        || runTogetherIn(lettersAndDigits(value), ownLetters));
            if (!recognisesOwn) {
                elsewhere.add(JsonValues.text(proposal.get(CatalogueProposals.TYPE_ID)));
            }
        }
        return elsewhere.isEmpty()
                ? Optional.empty()
                : Optional.of("Nothing recorded: " + some(elsewhere) + " recognise" + (elsewhere.size() == 1
                        ? "s"
                        : "") + " none of the messages " + located.section().id() + " gives (" + some(own)
                              + "): a section's event types are those of its own messages; send each other one with "
                              + "the section that gives its message.");
    }

    // Whether a value (by its letters and digits) starts or ends a longer message: a table cell running two messages
    // together with no separator gives each of them.
    private static boolean runTogetherIn(final String value, final Set<String> messages) {
        return value.length() >= MIN_RUN_TOGETHER
               && messages.stream().anyMatch(message -> message.length() > value.length()
                                                        && (message.startsWith(value) || message.endsWith(value)));
    }

    // A message by its letters and digits alone, lower case.
    private static String lettersAndDigits(final String message) {
        return message.toLowerCase(Locale.ROOT).replaceAll("[^a-z0-9]", "");
    }

    /// @param build The build.
    /// @param given The section given.
    /// @return The section's documented messages no event type of the catalogue recognises as its own (one
    /// recognising none of the section's other messages), said for the agent to add one type each; empty where none.
    Optional<String> withoutOwnType(final String build, final String given) {
        final Map<String, Object> notesNow = notes.notesOf(build);
        final Located located = located(build, notesNow, given);
        final Set<String> own = located.manual().outline().messages(located.section());
        if (own.isEmpty()) {
            return Optional.empty();
        }
        final List<List<Test>> types = catalogueTests(notesNow);
        final List<String> without = own.stream()
                .filter(value -> types.stream().noneMatch(tests -> tests.stream().anyMatch(test ->
                        test.recognises(value)) && own.stream().filter(other -> !other.equals(value))
                        .noneMatch(other -> tests.stream().anyMatch(test -> test.recognises(other)))))
                .toList();
        return without.isEmpty()
                ? Optional.empty()
                : Optional.of(some(without) + ": no event type of its own yet; add one each.");
    }

    // The value tests of each event type of the catalogue.
    private static List<List<Test>> catalogueTests(final Map<String, Object> notesNow) {
        return NullSafe.list(NullSafe.get(SourceNotes.catalogue(notesNow), Catalogue::eventTypes)).stream()
                .map(type -> tests(NullSafe.list(type.recognisedBy()).stream()
                        .map(way -> Map.<String, Object>of("when", NullSafe.list(way.when()).stream()
                                .map(ManualSections::asMap)
                                .toList()))
                        .toList()))
                .toList();
    }

    // A catalogue condition as a proposal gives it.
    private static Map<String, Object> asMap(final Condition condition) {
        final Map<String, Object> out = new HashMap<>();
        out.put("equals", condition.equalTo());
        out.put("one_of", condition.oneOf());
        out.put("matches", condition.matches());
        out.put("starts_with", condition.startsWith());
        out.put("contains", condition.contains());
        out.put("not", condition.not());
        return out;
    }

    // The value tests of a rule's ways, not negated.
    private static List<Test> tests(final List<Map<String, Object>> ways) {
        final List<Test> out = new ArrayList<>();
        for (final Map<String, Object> way : ways) {
            for (final Map<String, Object> condition : JsonValues.maps(way.get("when"))) {
                if (!Boolean.TRUE.equals(condition.get("not"))) {
                    out.add(Test.of(condition));
                }
            }
        }
        return out;
    }

    // At most a few of the items, with how many more.
    private static String some(final Collection<String> items) {
        return String.join(", ", items.stream().limit(MOST_NAMED).toList()) + (items.size() > MOST_NAMED
                ? " and " + (items.size() - MOST_NAMED) + " more"
                : "");
    }

    /// The examples proposals from a section give by pointer, each checked to lie in the section.
    ///
    /// @param build     The build.
    /// @param given     The section given.
    /// @param proposals The proposals, as given.
    /// @return Each event type's examples (`{line, lines}`, lines in the section from 1), by TypeId.
    /// @throws ToolRefusal if a pointer isn't in the section.
    Map<String, List<Map<String, Object>>> examples(final String build,
                                                    final String given,
                                                    final List<Map<?, ?>> proposals) {
        final ManualSection section = located(build, notes.notesOf(build), given).section();
        final int sectionLines = section.endLine() - section.startLine();
        final Map<String, List<Map<String, Object>>> out = new LinkedHashMap<>();
        for (int i = 0; i < proposals.size(); i++) {
            final Map<?, ?> proposal = proposals.get(i);
            if (proposal.get(EXAMPLES) == null) {
                continue;
            }
            final List<Map<String, Object>> pointers = new ArrayList<>();
            final List<Map<String, Object>> examples = JsonValues.maps(proposal.get(EXAMPLES));
            for (int j = 0; j < examples.size(); j++) {
                final String at = "proposals[" + i + "]." + EXAMPLES + "[" + j + "]";
                final int line = number(examples.get(j).get(LINE));
                final int lines = examples.get(j).get(LINES) == null
                        ? 1
                        : number(examples.get(j).get(LINES));
                if (line < 1 || lines < 1 || line + lines - 1 > sectionLines) {
                    throw new ToolRefusal(at + ": {line, lines} are lines of section " + section.id() + " from 1, "
                                          + "within its " + sectionLines + " lines; " + line + " and " + lines
                                          + " aren't. Nothing was recorded.");
                }
                final Map<String, Object> pointer = new LinkedHashMap<>();
                pointer.put(LINE, line);
                pointer.put(LINES, lines);
                pointers.add(pointer);
            }
            out.computeIfAbsent(JsonValues.text(proposal.get(CatalogueProposals.TYPE_ID)), ignored ->
                    new ArrayList<>()).addAll(pointers);
        }
        return out;
    }

    /// @param proposals Proposals given with a section.
    /// @return The same without their examples (kept in the cache, not the catalogue).
    static List<Map<?, ?>> withoutExamples(final List<Map<?, ?>> proposals) {
        return proposals.stream()
                .map(proposal -> {
                    if (!proposal.containsKey(EXAMPLES)) {
                        return proposal;
                    }
                    final Map<Object, Object> copy = new LinkedHashMap<>(proposal);
                    copy.remove(EXAMPLES);
                    return (Map<?, ?>) copy;
                })
                .toList();
    }

    /// Marks a section done, with the event types proposed from it, their examples, and who extracted them.
    ///
    /// @param context   The call's context.
    /// @param build     The build.
    /// @param given     The section given.
    /// @param proposals The proposals recorded from it.
    /// @param examples  Their examples by TypeId ([#examples]).
    /// @return How far the agent is through the manual now ([#PROGRESS]).
    Map<String, Object> done(final ToolCallContext context,
                             final String build,
                             final String given,
                             final List<Map<?, ?>> proposals,
                             final Map<String, List<Map<String, Object>>> examples) {
        final Located located = located(build, notes.notesOf(build), given);
        final ManualSection section = located.section();
        final Map<String, Object> cache = update(context, build, located.manual(), now -> {
            final Map<String, Object> done = new LinkedHashMap<>(JsonValues.mapOrEmpty(now.get(DONE)));
            final Map<String, Object> was = JsonValues.mapOrEmpty(done.get(section.sha256()));
            final Set<String> types = new LinkedHashSet<>(JsonValues.strings(was.get(TYPES)));
            proposals.stream()
                    .filter(proposal -> !CatalogueProposals.REMOVE.equals(JsonValues.text(proposal.get(
                            CatalogueProposals.OP))))
                    .map(proposal -> JsonValues.text(proposal.get(CatalogueProposals.TYPE_ID)))
                    .filter(typeId -> !typeId.isBlank())
                    .forEach(types::add);
            final Map<String, Object> pointers = new LinkedHashMap<>(JsonValues.mapOrEmpty(was.get(EXAMPLES)));
            examples.forEach((typeId, given2) -> {
                if (!given2.isEmpty()) {
                    pointers.put(typeId, given2);
                }
            });
            final Map<String, Object> entry = new LinkedHashMap<>();
            entry.put(ID, section.id());
            entry.put(TYPES, List.copyOf(types));
            if (!pointers.isEmpty()) {
                entry.put(EXAMPLES, pointers);
            }
            entry.put(BY, by(context));
            entry.put(AT, Instant.now().toString());
            done.put(section.sha256(), entry);
            now.put(DONE, done);
            return now;
        });
        return progress(build, located.manual().withCache(cache));
    }

    /// Clears the sections the user asked to be extracted again, so they are read and proposed afresh (a weaker
    /// model's extraction, say): their event types stay in the catalogue, and those whose proposals change go back to
    /// the user.
    ///
    /// @param context The call's context.
    /// @param build   The build.
    /// @param given   `all` or sections' ids (`<manual>:s12` with several manuals).
    /// @return The result: what was cleared, and the progress.
    Map<String, Object> reExtract(final ToolCallContext context, final String build, final List<String> given) {
        final Map<String, Object> notesNow = notes.notesOf(build);
        final List<Held> held = held(build, notesNow);
        if (held.isEmpty()) {
            throw new ToolRefusal("Build " + build + " holds no manual read by section: " + RE_EXTRACT_ARG + " is for "
                                  + "one record_source_notes said is read by section.");
        }
        final Map<Held, Set<String>> cleared = new LinkedHashMap<>();
        for (final String one : given) {
            if (ALL.equalsIgnoreCase(one.strip())) {
                held.forEach(manual -> cleared.computeIfAbsent(manual, ignored -> new LinkedHashSet<>())
                        .addAll(manual.outline().sections().stream().map(ManualSection::sha256).toList()));
            } else {
                final Located located = located(build, notesNow, one);
                cleared.computeIfAbsent(held.stream()
                        .filter(manual -> manual.name().equals(located.manual().name()))
                        .findFirst()
                        .orElse(located.manual()), ignored -> new LinkedHashSet<>()).add(located.section().sha256());
            }
        }
        int count = 0;
        Map<String, Object> progress = Map.of();
        for (final Map.Entry<Held, Set<String>> entry : cleared.entrySet()) {
            final Held manual = entry.getKey();
            count += (int) entry.getValue().stream()
                    .filter(JsonValues.mapOrEmpty(manual.cache().get(DONE))::containsKey)
                    .count();
            final Map<String, Object> cache = update(context, build, manual, now -> {
                final Map<String, Object> done = new LinkedHashMap<>(JsonValues.mapOrEmpty(now.get(DONE)));
                entry.getValue().forEach(done::remove);
                now.put(DONE, done);
                return now;
            });
            progress = progress(build, manual.withCache(cache));
        }
        final Map<String, Object> out = new LinkedHashMap<>();
        out.put(RE_EXTRACT_ARG, count + " section(s) to extract again: read each and propose its event types again "
                                + "(section=, proposals=); a type whose proposal changes goes back to the user to "
                                + "confirm, the rest stay as they are.");
        out.put(PROGRESS, progress);
        return out;
    }

    /// The documented event types proposed without a section that the user's pick leaves out: those whose values the
    /// manual's event sections give only in chapters or sections left out. A type whose values no event section gives
    /// can't be placed, and is kept.
    ///
    /// @param build     The build.
    /// @param proposals The proposals given.
    /// @return Why they aren't kept, for the refusal; empty where none is left out (or no pick is made).
    Optional<String> leftOutDocumented(final String build, final List<Map<?, ?>> proposals) {
        final List<Held> held = held(build, notes.notesOf(build)).stream()
                .filter(manual -> manual.cache().containsKey(PICKED))
                .toList();
        if (held.isEmpty()) {
            return Optional.empty();
        }
        final Map<String, Integer> testedBy = new HashMap<>();
        proposals.forEach(proposal -> new LinkedHashSet<>(values(proposal)).forEach(value -> testedBy.merge(value, 1,
                Integer::sum)));
        NullSafe.list(NullSafe.get(SourceNotes.catalogue(notes.notesOf(build)), Catalogue::eventTypes))
                .forEach(type -> new LinkedHashSet<>(values(type)).forEach(value -> testedBy.merge(value, 1,
                        Integer::sum)));
        final List<String> leftOut = new ArrayList<>();
        for (final Map<?, ?> proposal : proposals) {
            final String op = JsonValues.text(proposal.get(CatalogueProposals.OP));
            if (!(CatalogueProposals.ADD.equals(op) || CatalogueAcrossGroups.ADOPT.equals(op))
                || !EventType.DOCUMENTATION.equals(JsonValues.text(proposal.get(EventType.BASIS)))) {
                continue;
            }
            final List<String> values = own(values(proposal), testedBy);
            for (final Held manual : held) {
                final Outlined outlined = outlined(manual.outline());
                final Set<Integer> where = new LinkedHashSet<>();
                values.forEach(value -> where.addAll(outlined.sectionsGiving(value)));
                if (!where.isEmpty() && where.stream()
                        .map(index -> manual.outline().sections().get(index))
                        .noneMatch(section -> picked(manual, section))) {
                    leftOut.add(JsonValues.text(proposal.get(CatalogueProposals.TYPE_ID)) + " (" + where.stream()
                            .limit(3)
                            .map(index -> manual.outline().sections().get(index).id())
                            .toList() + ")");
                    break;
                }
            }
        }
        return leftOut.isEmpty()
                ? Optional.empty()
                : Optional.of("Nothing recorded: " + String.join(", ", leftOut) + " are documented only in parts of "
                              + "the manual the user left out, so their event types aren't kept. Send the proposals "
                              + "without them.");
    }

    /// The documented event types proposed without a section whose values a manual read by section gives in event
    /// sections not done yet (in the user's pick, or before it is made): a manual read by section gives its
    /// documented event types through its sections, so they aren't kept until those sections are done or the pick
    /// leaves them out. A type the sample's records have a value of, or whose values no event section gives, is
    /// unaffected, as is a build whose manuals are read whole.
    ///
    /// @param build        The build.
    /// @param proposals    The proposals given, without a section.
    /// @param sampleValues Every value of the sample's records.
    /// @return Why they aren't kept, naming the next section to read, for the refusal; empty where none waits on a
    /// section.
    Optional<String> unsectionedDocumented(final String build,
                                           final List<Map<?, ?>> proposals,
                                           final Set<String> sampleValues) {
        final List<Held> held = held(build, notes.notesOf(build));
        if (held.isEmpty()) {
            return Optional.empty();
        }
        final Map<String, Integer> testedBy = new HashMap<>();
        proposals.forEach(proposal -> new LinkedHashSet<>(values(proposal)).forEach(value -> testedBy.merge(value, 1,
                Integer::sum)));
        NullSafe.list(NullSafe.get(SourceNotes.catalogue(notes.notesOf(build)), Catalogue::eventTypes))
                .forEach(type -> new LinkedHashSet<>(values(type)).forEach(value -> testedBy.merge(value, 1,
                        Integer::sum)));
        final List<String> waiting = new ArrayList<>();
        Held first = null;
        for (final Map<?, ?> proposal : proposals) {
            // Checked by its values whatever its basis (none is taken as the agent's own).
            if (!givesRule(proposal)) {
                continue;
            }
            final List<String> values = own(values(proposal), testedBy);
            if (values.stream().anyMatch(sampleValues::contains)) {
                continue;
            }
            for (final Held manual : held) {
                final Outlined outlined = outlined(manual.outline());
                final Set<Integer> where = new LinkedHashSet<>();
                values.forEach(value -> where.addAll(outlined.sectionsGiving(value)));
                final List<String> unread = where.stream()
                        .map(index -> manual.outline().sections().get(index))
                        .filter(section -> toRead(manual, section))
                        .map(ManualSection::id)
                        .toList();
                if (!unread.isEmpty()) {
                    waiting.add(JsonValues.text(proposal.get(CatalogueProposals.TYPE_ID)) + " ("
                                + unread.stream().limit(3).toList() + ")");
                    if (first == null) {
                        first = manual;
                    }
                    break;
                }
            }
        }
        if (waiting.isEmpty()) {
            return Optional.empty();
        }
        final Held manual = first;
        final String next = manual.outline().sections().stream()
                .filter(section -> toRead(manual, section))
                .findFirst()
                .map(ManualSection::id)
                .orElseThrow();
        return Optional.of("Nothing recorded: " + String.join(", ", waiting) + " are documented in sections of '"
                           + manual.name() + "' not done yet: a section is done once its proposals go with section=, "
                           + "or proposals=[] if it has none; reading it isn't enough. Next: "
                           + ToolName.CATALOGUE_EVENT_TYPES.id() + " section=" + next
                           + (manual.cache().containsKey(PICKED)
                ? ""
                : " (the user's pick of chapters is asked with it)") + "; the sample's event types go as they are.");
    }

    /// The event types proposed without a section, while a manual is read by section, whose rules recognise more
    /// than one documented message of it (its event sections' messages, [ManualOutline#messages]): one event type per
    /// documented message, each sent with its own section. A message spelt two ways (by case or spaces) is one.
    ///
    /// @param build     The build.
    /// @param proposals The proposals given, without a section.
    /// @return Why nothing is recorded, naming the messages each recognises, for the refusal; empty where none
    /// recognises more than one, or no manual is read by section.
    Optional<String> manyMessages(final String build, final List<Map<?, ?>> proposals) {
        final List<Held> held = held(build, notes.notesOf(build));
        if (held.isEmpty()) {
            return Optional.empty();
        }
        final List<String> many = new ArrayList<>();
        for (final Map<?, ?> proposal : proposals) {
            if (!givesRule(proposal)) {
                continue;
            }
            final List<Test> tests = tests(JsonValues.maps(proposal.get("recognised_by")));
            final Map<String, String> recognised = new LinkedHashMap<>();
            for (final Held manual : held) {
                outlined(manual.outline()).messages().keySet().stream()
                        .filter(value -> tests.stream().anyMatch(test -> test.recognises(value)))
                        .forEach(value -> recognised.putIfAbsent(spelling(value), value));
            }
            if (recognised.size() > 1) {
                many.add(JsonValues.text(proposal.get(CatalogueProposals.TYPE_ID)) + " recognises "
                         + some(recognised.values()));
            }
        }
        return many.isEmpty()
                ? Optional.empty()
                : Optional.of("Nothing recorded: one event type per documented message, each sent with its own "
                              + "section. " + String.join("; ", many) + ".");
    }

    /// @param build The build.
    /// @return Why the catalogue isn't confirmed, naming the next section and how many remain, for the refusal: a
    /// manual read by section whose picked event sections (every event section before the pick) aren't all done,
    /// a section whose messages all have an event type of their own already (one a section done gave) not waited
    /// for; empty where they are, or no manual is read by section.
    Optional<String> sectionsNotDone(final String build) {
        final Map<String, Object> notesNow = notes.notesOf(build);
        for (final Held manual : held(build, notesNow)) {
            final Set<String> owned = owned(notesNow, manual.outline());
            final List<ManualSection> remaining = manual.outline().sections().stream()
                    .filter(section -> toRead(manual, section))
                    .filter(section -> !covered(manual.outline().messages(section), owned))
                    .toList();
            if (!remaining.isEmpty()) {
                return Optional.of("Nothing confirmed: " + remaining.size() + " event section(s) of '"
                                   + manual.name() + "' aren't done yet: a section is done once its proposals go "
                                   + "with section=, or proposals=[] if it has none. Next: "
                                   + ToolName.CATALOGUE_EVENT_TYPES.id() + " section=" + remaining.getFirst().id()
                                   + (manual.cache().containsKey(PICKED)
                        ? ""
                        : " (the user's pick of chapters is asked with it)") + ".");
            }
        }
        return Optional.empty();
    }

    // The spellings of the manual's messages an event type of the catalogue recognises as its own: that type
    // recognising no other message of the manual.
    private Set<String> owned(final Map<String, Object> notesNow, final ManualOutline outline) {
        final Set<String> messages = outlined(outline).messages().keySet();
        final Set<String> out = new HashSet<>();
        for (final List<Test> tests : catalogueTests(notesNow)) {
            final Set<String> recognised = new HashSet<>();
            for (final String value : messages) {
                if (tests.stream().anyMatch(test -> test.recognises(value))) {
                    recognised.add(spelling(value));
                }
            }
            if (recognised.size() == 1) {
                out.addAll(recognised);
            }
        }
        return out;
    }

    // True if a section gives messages and each has an event type of its own.
    private static boolean covered(final Set<String> messages, final Set<String> owned) {
        return !messages.isEmpty() && messages.stream().allMatch(message -> owned.contains(spelling(message)));
    }

    // True if the proposal gives an event type's rule: an add, an adoption, or a change of its rule.
    private static boolean givesRule(final Map<?, ?> proposal) {
        final String op = JsonValues.text(proposal.get(CatalogueProposals.OP));
        return CatalogueProposals.ADD.equals(op) || CatalogueAcrossGroups.ADOPT.equals(op)
               || CatalogueProposals.CHANGE.equals(op) && proposal.get("recognised_by") != null;
    }

    // A message as one however spelt: lower case, without spaces.
    private static String spelling(final String message) {
        return message.toLowerCase(Locale.ROOT).replaceAll("\\s+", "");
    }

    // True if an event section is still to read: in the user's pick (or the pick not made yet) and not done.
    private static boolean toRead(final Held manual, final ManualSection section) {
        return section.kind() == SectionKind.EVENT_REFERENCE
               && (!manual.cache().containsKey(PICKED) || picked(manual, section))
               && doneOf(manual, section).isEmpty();
    }

    /// @param build    The build.
    /// @param notesNow Its source notes.
    /// @return How far the agent is through its first manual read by section, where it has one not yet done.
    Optional<Map<String, Object>> progress(final String build, final Map<String, Object> notesNow) {
        if (JsonValues.mapOrEmpty(NullSafe.map(notesNow).get(KEY)).isEmpty()) {
            return Optional.empty();
        }
        return held(build, notesNow).stream()
                .map(manual -> progress(build, manual))
                .filter(progress -> progress.containsKey("next") || progress.containsKey("changed"))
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
        final Map<String, Object> done = doneOf(manual, section);
        if (!done.isEmpty()) {
            out.put("done_before", "by " + JsonValues.text(done.get(BY)) + ": " + String.join(", ",
                    JsonValues.strings(done.get(TYPES))));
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
        out.put(PROGRESS, progress(build, manual));
        out.put("hint", switch (section.kind()) {
            case FIELD_REFERENCE, GLOSSARY -> "Record its fields and conventions (labels, time format, how values "
                                              + "are written) through record_source_notes fields and summary: they "
                                              + "come above every section after. ";
            default -> "";
        } + "Propose the event types it documents: " + ToolName.CATALOGUE_EVENT_TYPES.id() + " build=" + build
                        + " section=" + section.id() + " proposals=[...] (basis documentation; each one's examples "
                        + "as {line, lines} of the text above, from 1), or proposals=[] where it documents none. "
                        + "Then read the next.");
        return out;
    }

    // The section's event types as a side call extracted them, in place of its text; the model and the entries'
    // flags kept in the manual's cache.
    private Map<String, Object> extracted(final ToolCallContext context,
                                          final String build,
                                          final Held manual,
                                          final ManualSection section,
                                          final String text,
                                          final SectionExtraction.Extracted extracted,
                                          final Map<String, Object> out) {
        final Map<String, Object> now = new LinkedHashMap<>();
        now.put(ID, section.id());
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
        // Written by this call's thread once the side call is done, the cache read again under its lock: the side
        // call itself writes nothing, and what another call wrote while it ran is kept.
        final Map<String, Object> cache = update(context, build, manual, current -> {
            final Map<String, Object> all = new LinkedHashMap<>(JsonValues.mapOrEmpty(current.get(EXTRACTED)));
            all.put(section.sha256(), now);
            current.put(EXTRACTED, all);
            return current;
        });
        out.put("text_chars", text.length());
        out.put(EXTRACTED, extracted.entries().stream().map(one -> SectionExtraction.said(one, text)).toList());
        out.put("extracted_by", extracted.by());
        if (!extracted.leftOut().isEmpty()) {
            out.put("extraction_left_out", extracted.leftOut());
        }
        out.put(PROGRESS, progress(build, manual.withCache(cache)));
        out.put("hint", "The section's event types as a side call (" + extracted.by() + ") extracted them, its "
                        + "text not shown: map each to a proposal (TypeId, action, placements; recognised_by as "
                        + "given, else the field its value is in; examples as pointers from the entries'; basis "
                        + "documentation): " + ToolName.CATALOGUE_EVENT_TYPES.id() + " build=" + build + " section="
                        + section.id() + " proposals=[...], or proposals=[] where none apply. Then read the next.");
        return out;
    }

    // The flags a side call's extraction gave the value in the section, where it is still of the section's text (kept
    // by its hash).
    private static ExtractionEntry flags(final Held manual, final ManualSection section, final String value) {
        final Map<String, Object> extracted = JsonValues.mapOrEmpty(JsonValues.mapOrEmpty(manual.cache().get(
                EXTRACTED)).get(section.sha256()));
        final String plain = DocumentedReconcile.normalised(value);
        return JsonValues.maps(extracted.get(FLAGGED)).stream()
                .filter(flag -> DocumentedReconcile.normalised(JsonValues.text(flag.get("value"))).equals(plain))
                .findFirst()
                .map(flag -> new ExtractionEntry(section.id(), value, null, null, null, null, null,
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
                final String kept = ALL.equalsIgnoreCase(named)
                        ? ALL
                        : keyOf(manual.outline(), named).orElseThrow(() -> new ToolRefusal(SECTIONS_ARG + ": '" + id
                                + "' is no section of '" + manual.name() + "': give 'all', chapters by their first "
                                + "section's id, and '-s12' to leave one out. Nothing was recorded."));
                (out
                        ? leftOut
                        : picked).add(kept);
            }
        } else {
            final Map<String, String> options = new LinkedHashMap<>();
            final Map<String, String> titles = new LinkedHashMap<>();
            options.put(ALL_OPTION, "every chapter's event types");
            titles.put(ALL_OPTION, ALL);
            for (final ManualOutline.Chapter chapter : chapters) {
                final String option = chapter.id() + " " + cut(chapter.title());
                options.put(option, chapter.eventSections() + " event sections");
                titles.put(option, chapter.title());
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
            answer.get().chosen().forEach(option -> picked.add(titles.get(option)));
            final Matcher matcher = ID_PATTERN.matcher(answer.get().text());
            while (matcher.find()) {
                keyOf(manual.outline(), matcher.group()).ifPresent(leftOut::add);
            }
        }
        update(context, build, manual, now -> {
            now.put(PICKED, picked.contains(ALL)
                    ? List.of(ALL)
                    : List.copyOf(picked));
            now.put(LEFT_OUT, List.copyOf(leftOut));
            return now;
        });
        return Optional.empty();
    }

    // How the pick keeps a section's id: a chapter's first section's as the chapter's title (so a changed manual's
    // renumbered sections keep it), any other section's as its hash.
    private static Optional<String> keyOf(final ManualOutline outline, final String id) {
        final Optional<ManualOutline.Chapter> chapter = outline.chapters().stream()
                .filter(one -> one.id().equals(id))
                .findFirst();
        if (chapter.isPresent()) {
            return Optional.of(chapter.get().title());
        }
        return outline.sections().stream()
                .filter(section -> section.id().equals(id))
                .findFirst()
                .map(ManualSection::sha256);
    }

    // The cache read again, changed and written, one change at a time.
    private Map<String, Object> update(final ToolCallContext context,
                                       final String build,
                                       final Held manual,
                                       final UnaryOperator<Map<String, Object>> change) {
        final String name = cacheName(manual.name());
        return StaleSaves.retried(name + " of " + build, () -> {
            synchronized (notes.docLock(build, name)) {
                final Optional<RecordSourceNotesTool.Parsed> now = notes.parsed(build, manual.uuid(), name);
                final Map<String, Object> changed = change.apply(new LinkedHashMap<>(now
                        .map(RecordSourceNotesTool.Parsed::json)
                        .orElse(manual.cache())));
                notes.writeParsed(context, build, name, cacheText(manual.name(), changed), now
                        .map(RecordSourceNotesTool.Parsed::copyOf)
                        .orElse(null));
                return changed;
            }
        });
    }

    // Who extracted a section: the chat's model, else the client over /mcp.
    private static String by(final ToolCallContext context) {
        if (context == null) {
            return "unknown";
        }
        final Optional<String> model = context.runContext()
                .map(ToolRunContext::getModelDoc)
                .map(doc -> NullSafe.nonBlankStringElse(doc.getModelId(), doc.getName()));
        if (model.isPresent()) {
            return model.get();
        }
        final ToolCaller caller = context.caller();
        return caller != null && caller.kind() == ToolCaller.Kind.EXTERNAL_CLIENT
                ? "agent over /mcp (" + caller.name() + ")"
                : NullSafe.nonBlankStringElse(NullSafe.get(caller, ToolCaller::name), "unknown");
    }

    // How far the agent is through a manual's picked event sections, a section whose messages each have an event
    // type of their own counted done, as the confirm counts it.
    private Map<String, Object> progress(final String build, final Held manual) {
        final Map<String, Object> out = new LinkedHashMap<>();
        out.put("manual", manual.name());
        if (!manual.cache().containsKey(PICKED)) {
            out.put("event_sections", manual.outline().countsByKind().get(SectionKind.EVENT_REFERENCE));
            out.put("next", "the user's pick of chapters, asked with the first event section read");
            return out;
        }
        final List<ManualSection> picked = manual.outline().sections().stream()
                .filter(section -> section.kind() == SectionKind.EVENT_REFERENCE)
                .filter(section -> picked(manual, section))
                .toList();
        final Set<String> owned = owned(notes.notesOf(build), manual.outline());
        final long done = picked.stream()
                .filter(section -> !doneOf(manual, section).isEmpty()
                                   || covered(manual.outline().messages(section), owned))
                .count();
        out.put(PICKED, cut(String.join(", ", JsonValues.strings(manual.cache().get(PICKED)))));
        out.put("done", "sections done " + done + " of " + picked.size() + " event-reference sections picked");
        next(manual, owned).ifPresent(next -> out.put("next", next));
        final Set<String> by = new LinkedHashSet<>();
        manual.outline().sections().forEach(section -> {
            final String who = JsonValues.text(doneOf(manual, section).get(BY));
            if (!who.isEmpty()) {
                by.add(who);
            }
        });
        if (!by.isEmpty()) {
            out.put("extracted_by", List.copyOf(by));
        }
        changed(manual).ifPresent(changed -> out.put("changed", changed));
        return out;
    }

    // The sections done that the manual no longer has as they were (it changed since), and their event types not yet
    // given again by a section done now.
    private static Optional<String> changed(final Held manual) {
        final Map<String, Object> done = JsonValues.mapOrEmpty(manual.cache().get(DONE));
        final Set<String> current = new LinkedHashSet<>();
        manual.outline().sections().forEach(section -> current.add(section.sha256()));
        final Set<String> givenNow = new LinkedHashSet<>();
        final Set<String> givenBefore = new LinkedHashSet<>();
        int sections = 0;
        for (final Map.Entry<String, Object> entry : done.entrySet()) {
            final List<String> types = JsonValues.strings(JsonValues.mapOrEmpty(entry.getValue()).get(TYPES));
            if (current.contains(entry.getKey())) {
                givenNow.addAll(types);
            } else {
                sections++;
                givenBefore.addAll(types);
            }
        }
        givenBefore.removeAll(givenNow);
        if (sections == 0 || givenBefore.isEmpty()) {
            return Optional.empty();
        }
        return Optional.of(sections + " section(s) extracted before have changed in the manual; read its sections "
                           + "not done and propose their event types again. Not yet given again: "
                           + String.join(", ", givenBefore.stream().limit(MOST_CHANGED_NAMED).toList())
                           + (givenBefore.size() > MOST_CHANGED_NAMED
                ? " and " + (givenBefore.size() - MOST_CHANGED_NAMED) + " more"
                : ""));
    }

    // The first event section picked and not done, as "id heading (chars)": one whose messages each have an event
    // type of their own (owned, by spelling) is passed over.
    private static Optional<String> next(final Held manual, final Set<String> owned) {
        return manual.outline().sections().stream()
                .filter(section -> section.kind() == SectionKind.EVENT_REFERENCE)
                .filter(section -> picked(manual, section))
                .filter(section -> doneOf(manual, section).isEmpty())
                .filter(section -> !covered(manual.outline().messages(section), owned))
                .findFirst()
                .map(section -> section.id() + " " + title(section) + " (" + section.chars() + " chars)");
    }

    // The section's entry of those done, by its text's hash; empty where it isn't done.
    private static Map<String, Object> doneOf(final Held manual, final ManualSection section) {
        return JsonValues.mapOrEmpty(JsonValues.mapOrEmpty(manual.cache().get(DONE)).get(section.sha256()));
    }

    // True if the user's pick takes in the section: all or its chapter or itself picked, neither left out.
    private static boolean picked(final Held manual, final ManualSection section) {
        final List<String> picked = JsonValues.strings(manual.cache().get(PICKED));
        final List<String> leftOut = JsonValues.strings(manual.cache().get(LEFT_OUT));
        final String chapter = chapterOf(manual.outline(), section);
        if (leftOut.contains(section.sha256()) || leftOut.contains(chapter)) {
            return false;
        }
        return picked.contains(ALL) || picked.contains(section.sha256()) || picked.contains(chapter);
    }

    // The title of the chapter the section is in, or "" for one before the first chapter.
    private static String chapterOf(final ManualOutline outline, final ManualSection section) {
        final List<ManualSection> sections = outline.sections();
        final int at = sections.indexOf(section);
        for (final ManualOutline.Chapter chapter : outline.chapters()) {
            final int first = indexOf(sections, chapter.id());
            if (at >= first && at < first + chapter.sections()) {
                return chapter.title();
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
        final List<Held> held = held(build, notesNow);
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
                    .filter(one -> one.name().equals(which) || one.uuid().equals(which))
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

    // The build's manuals read by section, each outlined from its Reference doc as it is now, with its cache.
    private List<Held> held(final String build, final Map<String, Object> notesNow) {
        final List<Held> out = new ArrayList<>();
        JsonValues.mapOrEmpty(notesNow.get(KEY)).forEach((name, value) -> {
            final String uuid = JsonValues.text(JsonValues.mapOrEmpty(value).get(UUID));
            final Optional<RecordSourceNotesTool.Parsed> parsed = notes.parsed(build, uuid, cacheName(name));
            if (parsed.isEmpty()) {
                return;
            }
            notes.documentationText(uuid).ifPresent(body -> {
                final Map<String, Object> cache = parsed.get().json();
                final int header = Math.clamp(number(cache.get(KeptManuals.HEADER_CHARS)), 0, body.length());
                out.add(new Held(name, uuid, outlined(body.substring(header)).outline(), cache));
            });
        });
        return out;
    }

    private Outlined outlined(final String manual) {
        final String key = ExtractionChange.sha256(manual);
        synchronized (outlines) {
            return outlines.computeIfAbsent(key, ignored -> new Outlined(ManualOutline.of(manual)));
        }
    }

    private Outlined outlined(final ManualOutline outline) {
        synchronized (outlines) {
            return outlines.values().stream()
                    .filter(one -> one.outline() == outline)
                    .findFirst()
                    .orElseGet(() -> new Outlined(outline));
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

    // The values a proposal's conditions test for, not negated, as given.
    private static List<String> values(final Map<?, ?> proposal) {
        final List<String> out = new ArrayList<>();
        for (final Map<String, Object> way : JsonValues.maps(proposal.get("recognised_by"))) {
            for (final Map<String, Object> condition : JsonValues.maps(way.get("when"))) {
                if (Boolean.TRUE.equals(condition.get("not"))) {
                    continue;
                }
                if (condition.get("equals") != null) {
                    out.add(JsonValues.text(condition.get("equals")));
                }
                out.addAll(JsonValues.strings(condition.get("one_of")));
            }
        }
        return out;
    }

    /// @param values   The values a type's conditions test.
    /// @param testedBy How many types test each value.
    /// @return Those the fewest types test: the type's own, rather than one every type of a service tests too.
    static List<String> own(final List<String> values, final Map<String, Integer> testedBy) {
        final int fewest = values.stream()
                .mapToInt(value -> testedBy.getOrDefault(value, 1))
                .min()
                .orElse(0);
        return values.stream()
                .filter(value -> testedBy.getOrDefault(value, 1) == fewest)
                .distinct()
                .toList();
    }

    // A value as the manual's words are looked up: lower case, without the punctuation that ends a sentence.
    private static String plain(final String value) {
        return value.strip().toLowerCase(Locale.ROOT).replaceAll("[.,;:]+$", "");
    }

    /// A manual kept whole by record_source_notes and read by section.
    ///
    /// @param uuid           Its Reference doc's UUID.
    /// @param headerChars    The characters of the doc's heading, before the manual's text.
    /// @param thresholdChars The threshold it was read by section past.
    /// @param manual         Its text.
    record Kept(String uuid, int headerChars, int thresholdChars, String manual) {

    }

    /// A manual read by section: its Reference doc's name and UUID, its outline and its cache.
    private record Held(String name, String uuid, ManualOutline outline, Map<String, Object> cache) {

        private Held withCache(final Map<String, Object> changed) {
            return new Held(name, uuid, outline, changed);
        }
    }

    /// A section given, and the manual it is in.
    private record Located(Held manual, ManualSection section) {

    }

    /// One condition's test of a value: equals, one_of, matches (found anywhere, as XPath's), starts_with or contains.
    private record Test(String equalTo, List<String> oneOf, Pattern matches, String startsWith, String contains) {

        private static Test of(final Map<String, Object> condition) {
            Pattern pattern = null;
            if (condition.get("matches") != null) {
                try {
                    pattern = Pattern.compile(JsonValues.text(condition.get("matches")));
                } catch (final PatternSyntaxException e) {
                    pattern = null;
                }
            }
            return new Test(condition.get("equals") == null
                    ? null
                    : JsonValues.text(condition.get("equals")), JsonValues.strings(condition.get("one_of")), pattern,
                    condition.get("starts_with") == null
                            ? null
                            : JsonValues.text(condition.get("starts_with")), condition.get("contains") == null
                    ? null
                    : JsonValues.text(condition.get("contains")));
        }

        private boolean recognises(final String value) {
            return value.equalsIgnoreCase(NullSafe.string(equalTo).strip())
                   || oneOf.stream().anyMatch(one -> value.equalsIgnoreCase(one.strip()))
                   || matches != null && matches.matcher(value).find()
                   || startsWith != null && !startsWith.isEmpty() && value.startsWith(startsWith)
                   || contains != null && !contains.isEmpty() && value.contains(contains);
        }
    }

    /// An outline, and the event sections each word of the manual is in (made when first looked up).
    private static final class Outlined {

        private final ManualOutline outline;
        private Map<String, Set<Integer>> byWord;
        private Map<String, Set<Integer>> messages;

        private Outlined(final ManualOutline outline) {
            this.outline = outline;
        }

        private ManualOutline outline() {
            return outline;
        }

        // Every message value an event section gives, with the indexes of the sections giving it.
        private synchronized Map<String, Set<Integer>> messages() {
            if (messages == null) {
                messages = new LinkedHashMap<>();
                final List<ManualSection> sections = outline.sections();
                for (int i = 0; i < sections.size(); i++) {
                    final int index = i;
                    outline.messages(sections.get(i)).forEach(value -> messages.computeIfAbsent(value,
                            ignored -> new LinkedHashSet<>()).add(index));
                }
            }
            return messages;
        }

        // The indexes of the event sections whose text gives the value: a word, or a phrase in the text.
        private synchronized Set<Integer> sectionsGiving(final String value) {
            final String plain = plain(value);
            if (plain.isEmpty()) {
                return Set.of();
            }
            final List<ManualSection> sections = outline.sections();
            if (TOKEN_SPLIT.matcher(plain).find()) {
                final Set<Integer> out = new LinkedHashSet<>();
                for (int i = 0; i < sections.size(); i++) {
                    if (sections.get(i).kind() == SectionKind.EVENT_REFERENCE
                        && outline.text(sections.get(i)).toLowerCase(Locale.ROOT).contains(plain)) {
                        out.add(i);
                    }
                }
                return out;
            }
            if (byWord == null) {
                byWord = new HashMap<>();
                for (int i = 0; i < sections.size(); i++) {
                    if (sections.get(i).kind() != SectionKind.EVENT_REFERENCE) {
                        continue;
                    }
                    for (final String word : TOKEN_SPLIT.split(outline.text(sections.get(i)))) {
                        if (!word.isEmpty()) {
                            byWord.computeIfAbsent(plain(word), ignored -> new LinkedHashSet<>()).add(i);
                        }
                    }
                }
            }
            return byWord.getOrDefault(plain, Set.of());
        }
    }
}

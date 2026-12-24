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
import stroom.ai.impl.tools.ToolText;
import stroom.ai.impl.tools.catalogue.CatalogueCheck;
import stroom.ai.impl.tools.catalogue.CatalogueCheckResult;
import stroom.ai.impl.tools.catalogue.CatalogueDiff;
import stroom.ai.impl.tools.catalogue.EventType;
import stroom.util.shared.NullSafe;

import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.regex.Pattern;

/// A set of event types as the user confirms it (never a table of hundreds of rows, never many forms): whatever its
/// number and confidence, a short summary: a table by action (the action element each is written under), at most a few
/// event types an action each with their records and how they are recognised, then the event types worth a look in a
/// table of the same columns with why. Every row is in the source notes' "Event types" table, which the summary and its
/// form refer to.
///
/// **Worth a look** is a generic rule, explainable to the user in a few words, with no knowledge of any source: an
/// event type is listed when
///
/// * it changed since the user last saw the set, whoever changed it, and the set is shown again (`changed since shown:
///   title, recognised by`): they check their amendment landed;
/// * no record of the sample is of it (from documentation, say): nothing has shown its conditions hold;
/// * its records are translated as no event at all: no action element, or an action of `Other` or `Unknown` (the
///   event-logging schema's own words for an action it can't name), or a TypeId whose verb is `Unknown`;
/// * it is the only event type under its (named) action element in a set of [#LONE_FROM] or more where some
///   other element is shared: in a large set an element chosen once stands out as the likeliest slip, whereas
///   in a small set every element is lone and the summary names each type already;
/// * it has no description of its own: its records' Description then comes only from a message they hold, and
///   records without one have none;
/// * a word of one of its Data fields' names, or of a condition's value, names an element of the schema other than
///   the one it is written as (the check's field-name notes; never a refusal);
/// * its TypeId's verb is itself an action element of the schema, other than the one it is written as
///   (`Move-MailToDeletedItems` as Update; never a refusal: the verb may be the source's word);
/// * the agent said why it doubts it (`doubt`);
/// * the review ([FocusedJudge]) asks whether another action element fits it better, and it is still written under
///   the one questioned: with how to answer, said once (left out where a rule names that element already, and added
///   to the agent's doubt where the doubt names it);
/// * it is of a medium or low set: the agent isn't sure of any of those, so every one is worth a look, with why (its
///   `doubt`, which a medium or low proposal must give; and why records that look like several event types are one,
///   where it is recognised in more than one way or by more than plain values).
///
/// A drop rule (an event type with `drop: true`: its records left untranslated, no event written) is no event type:
/// counted apart, and listed in its own section, "Drop rules (not translated)", each with how its records are
/// recognised and how many there are, and why it is worth a look where it is (amended, not in the sample, doubtful).
///
/// At most [#MOST_LISTED] rows are listed, the rest counted, so a medium or low set of hundreds is still a summary:
/// the amended first (the user is checking those), then those a rule above or the agent's doubt picks out, then
/// those doubtful by their confidence alone, each in the catalogue's order. Every row is in the source notes either
/// way, so the order only chooses which rows the chat shows; the user can ask about any of them
/// (`catalogue_event_types` `explain=`).
final class CatalogueSummary {

    /// The fewest event types in a set for an action element only one of them is written under to be worth a look.
    static final int LONE_FROM = 10;
    /// The most event types an action's rows name, the commonest first.
    static final int MOST_A_ACTION = 5;
    /// The most characters of how an event type is recognised a row shows.
    static final int MOST_RECOGNISED_CHARS = 80;
    // Alphabetical for the user: case aside, then as written.
    private static final Comparator<String> ALPHABETICAL = String.CASE_INSENSITIVE_ORDER
            .thenComparing(Comparator.naturalOrder());
    /// The header of the table of event types by action.
    static final String BY_ACTION_HEADER = "| Action | Event type | Records | Recognised by |";
    /// The header of the table of event types worth a look: the same columns, then why.
    static final String UNUSUAL_HEADER = BY_ACTION_HEADER + " Worth a look because |";
    /// The most event types worth a look listed row by row; the rest counted.
    static final int MOST_LISTED = 10;
    /// The most event types confirmed already named in the line saying them; the rest counted.
    static final int MOST_CONFIRMED_NAMED = 10;

    private static final String HIGH = "high";
    private static final String NO_ELEMENT = "no action element";
    /// What a drop rule's records become, and the heading of the drop rules' section.
    static final String DROPPED = "drop rules (not translated)";
    private static final Set<String> NO_EVENT_WORDS = Set.of("other", "unknown");

    private CatalogueSummary() {
        // Static only.
    }

    /// The summary the chat shows before a set's form, before any amendment.
    ///
    /// @param set      The event types put to the user, of one confidence, in the catalogue's order.
    /// @param check    The check of their catalogue (for their records), or null.
    /// @param notesDoc Where every row is: a link to the source notes doc, or its name quoted.
    /// @return The summary, Markdown.
    static String summary(final List<EventType> set, final CatalogueCheckResult check, final String notesDoc) {
        return summary(set, check, notesDoc, Amendments.NONE);
    }

    /// The summary the chat shows before a set's form.
    ///
    /// @param set        The event types put to the user, of one confidence, in the catalogue's order.
    /// @param check      The check of their catalogue (for their records), or null.
    /// @param notesDoc   Where every row is: a link to the source notes doc, or its name quoted (before it exists).
    /// @param amendments What the user's amendments to this set changed, so far ([Amendments#NONE] before any).
    /// @return The summary, Markdown.
    static String summary(final List<EventType> set,
                          final CatalogueCheckResult check,
                          final String notesDoc,
                          final Amendments amendments) {
        return summary(set, check, notesDoc, amendments, List.of());
    }

    /// The summary the chat shows before a set's form, with the event types the catalogue holds confirmed already said
    /// in one line, so the user knows the form doesn't ask about them again (otherwise a set put to them after others
    /// were confirmed leaves the earlier ones unsaid).
    ///
    /// @param set              The event types put to the user, of one confidence, in the catalogue's order.
    /// @param check            The check of their catalogue (for their records), or null.
    /// @param notesDoc         Where every row is: a link to the source notes doc, or its name quoted.
    /// @param amendments       What the user's amendments to this set changed, so far.
    /// @param alreadyConfirmed The TypeIds of the catalogue's event types confirmed already, none of the set, in the
    ///                         catalogue's order.
    /// @return The summary, Markdown.
    static String summary(final List<EventType> set,
                          final CatalogueCheckResult check,
                          final String notesDoc,
                          final Amendments amendments,
                          final List<String> alreadyConfirmed) {
        return summary(set, check, notesDoc, amendments, alreadyConfirmed, Map.of());
    }

    /// The summary the chat shows before a set's form, with the review's questions of action elements among why an
    /// event type is worth a look.
    ///
    /// @param set              The event types put to the user, of one confidence, in the catalogue's order.
    /// @param check            The check of their catalogue (for their records), or null.
    /// @param notesDoc         Where every row is: a link to the source notes doc, or its name quoted.
    /// @param amendments       What the user's amendments to this set changed, so far.
    /// @param alreadyConfirmed The TypeIds of the catalogue's event types confirmed already, none of the set, in the
    ///                         catalogue's order.
    /// @param reviewQuestions  By TypeId, the review's question whether another action element fits better.
    /// @return The summary, Markdown.
    static String summary(final List<EventType> set,
                          final CatalogueCheckResult check,
                          final String notesDoc,
                          final Amendments amendments,
                          final List<String> alreadyConfirmed,
                          final Map<String, ReviewQuestion> reviewQuestions) {
        final String confidence = confidenceOf(set);
        final boolean doubtful = !HIGH.equals(confidence);
        final List<EventType> drops = set.stream().filter(EventType::drop).toList();
        final List<EventType> types = set.stream().filter(type -> !type.drop()).toList();
        final List<Unusual> unusual = worthALook(types, check, amendments, reviewQuestions);
        // Those the table lists are only in the table, not in the table by action as well (otherwise an event type can
        // be in both).
        final List<Unusual> listed = unusual.subList(0, Math.min(MOST_LISTED, unusual.size()));
        final Set<EventType> inTable = new HashSet<>();
        listed.forEach(one -> inTable.add(one.type()));
        final List<EventType> rest = types.stream()
                .filter(type -> !inTable.contains(type))
                .toList();
        final List<String> lines = new ArrayList<>();
        // Where every row is, for both tables; then each table under a header of its own, as Worth a look's. A medium
        // or low set is the agent's doubt, each with why (not "medium-confidence ... each is doubtful" said of event
        // types the agent gave no reason to doubt).
        lines.add("Each event type, row by row, is in the source notes " + notesDoc + "; ask about any of them in "
                  + "the chat.");
        lines.add("");
        if (!types.isEmpty()) {
            // The set's confidence heads it always, its table by action or not (otherwise a medium set, every one worth
            // a look, shows only Worth a look, its confidence unsaid).
            lines.add("#### " + (doubtful
                    ? "Event types the agent isn't sure of"
                    : capitalised(confidence) + "-confidence event types"));
            lines.add("");
        }
        if (!rest.isEmpty()) {
            // A table by action, each event type a row of its own, sorted by action, then event type, alphabetically.
            lines.add(BY_ACTION_HEADER);
            lines.add("| --- | --- | --- | --- |");
            final List<Group> byAction = new ArrayList<>(groups(rest, check));
            byAction.sort(Comparator.comparing(Group::whatHappened, ALPHABETICAL));
            for (final Group group : byAction) {
                lines.addAll(rows(group, check));
            }
            lines.add("");
        }
        if (!drops.isEmpty()) {
            lines.addAll(dropRules(drops, check, amendments, doubtful));
        }
        final List<String> removed = amendments.removed().stream()
                .filter(typeId -> set.stream().noneMatch(type -> typeId.equalsIgnoreCase(type.typeId())))
                .toList();
        if (!removed.isEmpty()) {
            lines.add("Removed since shown: " + String.join(", ", removed) + ".");
            lines.add("");
        }
        if (!alreadyConfirmed.isEmpty()) {
            lines.add(alreadyConfirmed(alreadyConfirmed));
            lines.add("");
        }
        if (types.isEmpty()) {
            return String.join("\n", lines).stripTrailing();
        }
        if (unusual.isEmpty()) {
            lines.add("Worth a look: none. Every one is in the sample, written as an event under its action "
                      + "element, with a description of its own.");
            return String.join("\n", lines);
        }
        // Their confidence in the count too.
        lines.add("#### Worth a look (" + unusual.size() + " " + confidence.toLowerCase(Locale.ROOT)
                  + "-confidence event type" + plural(unusual.size()) + ")");
        lines.add("");
        lines.add(UNUSUAL_HEADER);
        lines.add("| --- | --- | --- | --- | --- |");
        for (final Unusual one : listed) {
            final EventType type = one.type();
            // The same columns as the table by action, then why.
            lines.add(row(whatHappened(type), type, String.valueOf(CatalogueTables.records(type, check)))
                      + " "
                      + CatalogueTables.cell(String.join("; ", one.why())) + " |");
        }
        if (unusual.size() > MOST_LISTED) {
            lines.add("");
            lines.add("And " + (unusual.size() - MOST_LISTED) + " more worth a look, in the source notes "
                      + notesDoc + ".");
        }
        return String.join("\n", lines);
    }

    /// @param typeIds The TypeIds of event types confirmed already.
    /// @return Them in one line, at most [#MOST_CONFIRMED_NAMED] named: `Already confirmed, not asked again: 2
    /// (Authenticate-Logon, Authenticate-Logoff).`
    static String alreadyConfirmed(final List<String> typeIds) {
        final List<String> named = typeIds.subList(0, Math.min(MOST_CONFIRMED_NAMED, typeIds.size()));
        final String more = typeIds.size() > named.size()
                ? " and " + (typeIds.size() - named.size()) + " more"
                : "";
        return "Already confirmed, not asked again: " + typeIds.size() + " (" + String.join(", ", named) + more
               + ").";
    }

    /// Event types and drop rules counted apart, in words: `2 event types and 1 drop rule`, `3 event types`,
    /// `1 drop rule`.
    ///
    /// @param types How many event types (drop rules aside).
    /// @param drops How many drop rules.
    /// @return The count in words.
    static String counted(final int types, final int drops) {
        return counted(types, drops, "");
    }

    // Counted, the first noun qualified (`2 high-confidence event types and 1 drop rule`).
    private static String counted(final int types, final int drops, final String qualifier) {
        final String typesSaid = types + " " + qualifier + "event type" + plural(types);
        final String dropsSaid = drops + " " + (types == 0
                ? qualifier
                : "") + "drop rule" + plural(drops);
        if (drops == 0) {
            return typesSaid;
        }
        return types == 0
                ? dropsSaid
                : typesSaid + " and " + dropsSaid;
    }

    /// @param set Event types, drop rules among them.
    /// @return Them counted apart, in words ([#counted]).
    static String counted(final List<EventType> set) {
        final int drops = (int) set.stream().filter(EventType::drop).count();
        return counted(set.size() - drops, drops);
    }

    // The drop rules' own section: each one, how its records are recognised, how many, and why it is worth a look.
    private static List<String> dropRules(final List<EventType> drops,
                                          final CatalogueCheckResult check,
                                          final Amendments amendments,
                                          final boolean doubtful) {
        final List<String> lines = new ArrayList<>();
        lines.add("#### " + heading(DROPPED) + " (" + drops.size() + ")");
        lines.add("");
        lines.add("Their records are left untranslated, no event written.");
        lines.add("");
        for (final EventType type : drops) {
            final List<String> parts = new ArrayList<>();
            parts.add("recognised by " + CatalogueTables.recognisedBy(type));
            if (check != null) {
                final int records = records(type, check);
                parts.add(records == 0
                        ? "no record of it in the sample"
                        : records + " record" + plural(records));
            }
            final List<String> amended = amendments.of(type.typeId());
            if (!amended.isEmpty()) {
                parts.add("changed since shown: " + String.join(", ", amended));
            }
            if (doubtful) {
                parts.add(doubtSaid(type));
            } else if (type.doubt() != null) {
                parts.add("doubtful: " + type.doubt());
            }
            lines.add("- `" + type.typeId() + "`" + (NullSafe.isBlankString(type.title())
                    ? ""
                    : " " + type.title()) + ": " + String.join("; ", parts));
        }
        lines.add("");
        return lines;
    }

    /// @param text A heading's text.
    /// @return It with its first letter a capital ("" as it is).
    static String heading(final String text) {
        return text.isEmpty()
                ? text
                : Character.toUpperCase(text.charAt(0)) + text.substring(1);
    }

    /// The event types of a set worth a look, by the rule in this class's description, in the order listed: the
    /// amended first, then those a rule or the agent's doubt picks out, then those doubtful by their confidence
    /// alone, each in the set's order.
    ///
    /// @param set        The event types, of one confidence.
    /// @param check      Their catalogue's check (for their records), or null when unchecked.
    /// @param amendments What the user's amendments to the set changed so far.
    /// @return Those worth a look, each with why.
    static List<Unusual> worthALook(final List<EventType> set,
                                    final CatalogueCheckResult check,
                                    final Amendments amendments) {
        return worthALook(set, check, amendments, Map.of());
    }

    /// The event types of a set worth a look, as [#worthALook(List, CatalogueCheckResult, Amendments)], an event type
    /// still written under the action element the review questioned among them.
    ///
    /// @param set             The event types, of one confidence.
    /// @param check           Their catalogue's check (for their records), or null when unchecked.
    /// @param amendments      What the user's amendments to the set changed so far.
    /// @param reviewQuestions By TypeId, the review's question whether another action element fits better.
    /// @return Those worth a look, each with why.
    static List<Unusual> worthALook(final List<EventType> set,
                                    final CatalogueCheckResult check,
                                    final Amendments amendments,
                                    final Map<String, ReviewQuestion> reviewQuestions) {
        final boolean doubtful = !HIGH.equals(confidenceOf(set));
        final Map<EventType, List<String>> byRule = new LinkedHashMap<>();
        unusual(set, check).forEach(one -> byRule.put(one.type(), one.why()));
        final List<List<Unusual>> tiers = List.of(new ArrayList<>(), new ArrayList<>(), new ArrayList<>());
        for (final EventType type : set) {
            final List<String> why = new ArrayList<>();
            final List<String> amended = amendments.of(type.typeId());
            if (!amended.isEmpty()) {
                why.add("changed since shown: " + String.join(", ", amended));
            }
            if (doubtful) {
                why.add(doubtSaid(type));
                if (oneTypeBecauseAdds(type)) {
                    why.add("one event type because " + type.oneTypeBecause().strip());
                }
            } else if (type.doubt() != null) {
                why.add("doubtful: " + type.doubt());
            }
            final List<String> rules = new ArrayList<>(byRule.getOrDefault(type, List.of()));
            why.addAll(rules);
            reviewAsks(type, reviewQuestions.get(type.typeId()), why).ifPresent(asked -> {
                why.add(asked);
                rules.add(asked);
            });
            if (why.isEmpty()) {
                continue;
            }
            final int tier = !amended.isEmpty()
                    ? 0
                    : !rules.isEmpty() || type.doubt() != null || NullSafe.isNonBlankString(type.oneTypeBecause())
                            ? 1
                            : 2;
            tiers.get(tier).add(new Unusual(type, List.copyOf(why)));
        }
        final List<Unusual> out = new ArrayList<>();
        tiers.forEach(out::addAll);
        return out;
    }

    // The review's question of the type's action element, where it is still written under the element questioned and
    // nothing else said asks the same: said with how to answer. Where a rule names the same element already, nothing
    // (one row, said once); where the agent's doubt names it, how to answer is added to the doubt instead.
    private static Optional<String> reviewAsks(final EventType type,
                                               final ReviewQuestion question,
                                               final List<String> why) {
        if (question == null || type.drop() || !question.written().equals(type.eventDetail())) {
            return Optional.empty();
        }
        final String answer = CatalogueCheck.acceptOrType(type.typeId(), question.shouldBe());
        if (why.stream().anyMatch(said -> said.endsWith(answer))) {
            return Optional.empty();
        }
        if (type.doubt() != null && namesElement(type.doubt(), question.shouldBe())) {
            for (int at = 0; at < why.size(); at++) {
                if (why.get(at).contains(type.doubt())) {
                    why.set(at, ToolText.strip(why.get(at).strip(), ".") + answer);
                    return Optional.empty();
                }
            }
        }
        final String reason = ToolText.strip(question.why().strip(), ".");
        return Optional.of("the review asks whether " + question.shouldBe() + " fits better than "
                           + question.written() + (reason.isEmpty()
                ? ""
                : " (" + reason + ")") + answer);
    }

    // Whether text names an action element as a word of its own, in any case (a nested one by its last step).
    private static boolean namesElement(final String text, final String element) {
        final String name = element.substring(element.lastIndexOf('/') + 1);
        return Pattern.compile("\\b" + Pattern.quote(name) + "\\b", Pattern.CASE_INSENSITIVE).matcher(text).find();
    }

    // Why a medium or low event type is doubted: the agent's doubt, which every proposal of one gives; its confidence
    // where none was given (one recorded before).
    private static String doubtSaid(final EventType type) {
        return type.doubt() != null
                ? type.doubt()
                : type.confidence() + " confidence";
    }

    // Whether why records that look like several event types are one adds to what the row shows: where it is recognised
    // in more than one way, or by more than plain values ("one event type because Operation Send" beside a row
    // recognised by Operation = Send says nothing new).
    private static boolean oneTypeBecauseAdds(final EventType type) {
        if (NullSafe.isBlankString(type.oneTypeBecause())) {
            return false;
        }
        return type.recognisedBy().size() != 1 || type.recognisedBy().getFirst().when().stream()
                .anyMatch(condition -> condition.equalTo() == null || condition.not());
    }

    /// The set grouped by what happened: one group an action element (the drop rules a group of their own, [#DROPPED]),
    /// in the order each element first comes in the set.
    ///
    /// @param set   The event types.
    /// @param check Their catalogue's check (for their records), or null.
    /// @return The groups.
    static List<Group> groups(final List<EventType> set, final CatalogueCheckResult check) {
        final Map<String, List<EventType>> byWhat = new LinkedHashMap<>();
        for (final EventType type : set) {
            byWhat.computeIfAbsent(whatHappened(type), ignored -> new ArrayList<>()).add(type);
        }
        final List<Group> out = new ArrayList<>();
        byWhat.forEach((what, types) -> out.add(new Group(what, List.copyOf(types),
                types.stream().mapToInt(type -> records(type, check)).sum())));
        return out;
    }

    /// The event types of the set worth a look by the generic rules in this class's description (neither the
    /// amendments, the agent's doubt nor the set's confidence), in the set's order.
    ///
    /// @param set   The event types.
    /// @param check Their catalogue's check (for their records), or null when unchecked (no record counted then).
    /// @return Those worth a look, each with why.
    static List<Unusual> unusual(final List<EventType> set, final CatalogueCheckResult check) {
        final List<Group> groups = groups(set, check);
        final boolean shared = groups.stream().anyMatch(group -> group.types().size() > 1);
        final List<Unusual> out = new ArrayList<>();
        for (final EventType type : set) {
            final List<String> why = new ArrayList<>();
            if (check != null && notInSample(type, check)) {
                why.add("no record of it in the sample");
            }
            if (type.drop()) {
                why.add("a drop rule: its records are left untranslated");
            } else if (NullSafe.isBlankString(type.eventDetail())) {
                why.add("no action element: its records are written as Unknown");
            } else if (noEventWord(type.action())) {
                why.add("its action is " + type.action());
            } else if (noEventWord(verbOf(type.typeId()))) {
                why.add("its TypeId's verb is " + verbOf(type.typeId()));
            }
            final String what = whatHappened(type);
            if (set.size() >= LONE_FROM && shared && !type.drop() && NullSafe.isNonBlankString(type.eventDetail())
                && groups.stream()
                    .anyMatch(group -> group.whatHappened().equals(what) && group.types().size() == 1)) {
                why.add("the only one under " + what);
            }
            if (NullSafe.isBlankString(type.description())) {
                why.add("no description of its own");
            }
            if (check != null) {
                check.worthALookOf(type.typeId()).forEach(reason -> why.add(CatalogueCheck.forTheUser(reason)));
            }
            if (!why.isEmpty()) {
                out.add(new Unusual(type, List.copyOf(why)));
            }
        }
        return out;
    }

    // A group's rows: its action in the first, each event type in its own with its records and how it is recognised,
    // alphabetically, at most MOST_A_ACTION, then how many more.
    private static List<String> rows(final Group group, final CatalogueCheckResult check) {
        final List<EventType> listed = group.types().stream()
                .sorted(Comparator.comparing(EventType::typeId, ALPHABETICAL))
                .limit(MOST_A_ACTION)
                .toList();
        final List<String> rows = new ArrayList<>();
        for (final EventType type : listed) {
            rows.add(row(rows.isEmpty()
                    ? group.whatHappened()
                    : "", type, String.valueOf(records(type, check))));
        }
        final int more = group.types().size() - listed.size();
        if (more > 0) {
            final int moreRecords = group.records() - listed.stream().mapToInt(type -> records(type, check)).sum();
            rows.add("|  | " + CatalogueTables.cell("and " + more + " more") + " | " + moreRecords + " |  |");
        }
        return rows;
    }

    // An event type's row: its action (or none, under the one before), TypeId and title, records, and how it is
    // recognised, cut short where long (the whole is in the source notes).
    private static String row(final String action, final EventType type, final String records) {
        return "| " + CatalogueTables.cell(action) + " | "
               + CatalogueTables.cell("`" + type.typeId() + "` " + NullSafe.string(type.title())).strip() + " | "
               + records + " | " + CatalogueTables.cell(shortened(CatalogueTables.recognisedBy(type))) + " |";
    }

    private static String shortened(final String text) {
        final String whole = NullSafe.string(text);
        if (whole.length() <= MOST_RECOGNISED_CHARS) {
            return whole;
        }
        final int cut = whole.lastIndexOf(' ', MOST_RECOGNISED_CHARS);
        return whole.substring(0, cut > MOST_RECOGNISED_CHARS / 2
                ? cut
                : MOST_RECOGNISED_CHARS) + " …";
    }

    private static String capitalised(final String text) {
        return text.isEmpty()
                ? text
                : Character.toUpperCase(text.charAt(0)) + text.substring(1);
    }

    // What happened, for grouping: the action element; the drop rules together.
    private static String whatHappened(final EventType type) {
        if (type.drop()) {
            return DROPPED;
        }
        return NullSafe.isBlankString(type.eventDetail())
                ? NO_ELEMENT
                : type.eventDetail();
    }

    // True if no sampled record is, or may be, of an event type (one a condition can't be checked on may be, so it
    // isn't wrongly said to be out of the sample).
    private static boolean notInSample(final EventType type, final CatalogueCheckResult check) {
        final CatalogueCheckResult.Count count = check.counts().get(type.typeId());
        return count == null || count.none() && count.droppedFirst() == 0;
    }

    private static int records(final EventType type, final CatalogueCheckResult check) {
        if (check == null) {
            return 0;
        }
        final CatalogueCheckResult.Count count = check.counts().get(type.typeId());
        return count == null
                ? 0
                : count.records();
    }

    private static String confidenceOf(final List<EventType> set) {
        return set.isEmpty()
                ? HIGH
                : NullSafe.nonBlankStringElse(set.getFirst().confidence(), HIGH);
    }

    private static boolean noEventWord(final String word) {
        return word != null && NO_EVENT_WORDS.contains(word.strip().toLowerCase(Locale.ROOT));
    }

    private static String verbOf(final String typeId) {
        if (typeId == null) {
            return null;
        }
        final int dash = typeId.indexOf('-');
        return dash < 0
                ? typeId
                : typeId.substring(0, dash);
    }

    private static String plural(final int count) {
        return count == 1
                ? ""
                : "s";
    }


    // --------------------------------------------------------------------------------


    /// Event types of a set under one action element.
    ///
    /// @param whatHappened The action element (or the dropped ones', or those with none).
    /// @param types        The event types, in the set's order.
    /// @param records      Their records in the sample, together.
    record Group(String whatHappened, List<EventType> types, int records) {

    }


    // --------------------------------------------------------------------------------


    /// An event type worth a look, and why.
    ///
    /// @param type The event type.
    /// @param why  Why it is worth a look, in words.
    record Unusual(EventType type, List<String> why) {

    }


    // --------------------------------------------------------------------------------


    /// The review's question whether another action element fits an event type better, kept in the confirmation's
    /// marks from the check until the set is put to the user.
    ///
    /// @param written  The action element the type was written as when reviewed.
    /// @param shouldBe The action element the review asks about.
    /// @param why      The review's reason.
    record ReviewQuestion(String written, String shouldBe, String why) {

        private static final String WRITTEN = "written";
        private static final String SHOULD_BE = "should_be";
        private static final String WHY = "why";

        /// Blank for null.
        ReviewQuestion {
            written = NullSafe.string(written);
            shouldBe = NullSafe.string(shouldBe);
            why = NullSafe.string(why);
        }

        /// @param json The questions by TypeId as [#toJson] wrote them, or null.
        /// @return Them, by TypeId; none for null, and none of an entry with no element asked about.
        static Map<String, ReviewQuestion> allFromJson(final Object json) {
            final Map<String, ReviewQuestion> out = new LinkedHashMap<>();
            JsonValues.mapOrEmpty(json).forEach((typeId, value) -> {
                final Map<String, Object> one = JsonValues.mapOrEmpty(value);
                final ReviewQuestion question = new ReviewQuestion(ToolText.str(one.get(WRITTEN)),
                        ToolText.str(one.get(SHOULD_BE)), ToolText.str(one.get(WHY)));
                if (!question.shouldBe().isBlank()) {
                    out.put(typeId, question);
                }
            });
            return out;
        }

        /// @return It as JSON, for the confirmation's marks.
        Map<String, Object> toJson() {
            final Map<String, Object> out = new LinkedHashMap<>();
            out.put(WRITTEN, written);
            out.put(SHOULD_BE, shouldBe);
            out.put(WHY, why);
            return out;
        }
    }


    // --------------------------------------------------------------------------------


    /// What the user's amendments to a set changed (as the agent proposed them), kept while the set is put to them
    /// again, so the amended event types are worth a look.
    ///
    /// @param changed What changed of each event type, by TypeId, in words ([CatalogueDiff]'s: `title`,
    ///                `recognised by`), or `added` for one the amendments added.
    /// @param removed The TypeIds the amendments removed.
    record Amendments(Map<String, List<String>> changed, List<String> removed) {

        /// No amendment.
        static final Amendments NONE = new Amendments(Map.of(), List.of());

        private static final String CHANGED = "changed";
        private static final String REMOVED = "removed";
        private static final String ADDED = "added";

        /// Copies what is given.
        Amendments {
            changed = Collections.unmodifiableMap(new LinkedHashMap<>(NullSafe.map(changed)));
            removed = List.copyOf(NullSafe.list(removed));
        }

        /// @param typeId An event type's TypeId.
        /// @return What the amendments changed of it, in words; empty when nothing.
        List<String> of(final String typeId) {
            if (typeId == null) {
                return List.of();
            }
            return changed.entrySet().stream()
                    .filter(entry -> typeId.equalsIgnoreCase(entry.getKey()))
                    .map(Map.Entry::getValue)
                    .findFirst()
                    .orElse(List.of());
        }

        /// @param diff What the amendments' proposals changed.
        /// @return These amendments and those changes together: an event type removed then added again counts as
        /// changed, one added then removed as never there.
        Amendments with(final CatalogueDiff.Diff diff) {
            final Map<String, List<String>> now = new LinkedHashMap<>(changed);
            final Set<String> gone = new LinkedHashSet<>(removed);
            diff.added().forEach(typeId -> {
                if (gone.remove(typeId)) {
                    now.put(typeId, List.of(CHANGED));
                } else {
                    now.put(typeId, List.of(ADDED));
                }
            });
            diff.changed().forEach(one -> {
                final Set<String> what = new LinkedHashSet<>(now.getOrDefault(one.typeId(), List.of()));
                what.addAll(one.what());
                now.put(one.typeId(), List.copyOf(what));
            });
            diff.removed().forEach(typeId -> {
                if (!ADDED.equals(String.join("", now.getOrDefault(typeId, List.of())))) {
                    gone.add(typeId);
                }
                now.remove(typeId);
            });
            return new Amendments(now, List.copyOf(gone));
        }

        /// @param json The amendments as [#toJson] wrote them, or null.
        /// @return Them; [#NONE] for null.
        static Amendments fromJson(final Map<String, Object> json) {
            if (json == null) {
                return NONE;
            }
            final Map<String, List<String>> changed = new LinkedHashMap<>();
            JsonValues.mapOrEmpty(json.get(CHANGED)).forEach((typeId, what) -> changed.put(typeId,
                    JsonValues.strings(what)));
            return new Amendments(changed, JsonValues.strings(json.get(REMOVED)));
        }

        /// @return Them as JSON, for the confirmation in the source notes.
        Map<String, Object> toJson() {
            final Map<String, Object> out = new LinkedHashMap<>();
            out.put(CHANGED, changed);
            out.put(REMOVED, removed);
            return out;
        }

        /// @return True when nothing was changed.
        boolean none() {
            return changed.isEmpty() && removed.isEmpty();
        }
    }
}

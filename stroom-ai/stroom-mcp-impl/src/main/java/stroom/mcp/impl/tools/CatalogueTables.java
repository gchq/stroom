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

import stroom.ai.impl.tools.catalogue.Catalogue;
import stroom.ai.impl.tools.catalogue.CatalogueCheckResult;
import stroom.ai.impl.tools.catalogue.EventType;
import stroom.ai.impl.tools.catalogue.KindGroups;
import stroom.ai.impl.tools.catalogue.Placement;
import stroom.ai.impl.tools.catalogue.TimelineRoles;
import stroom.ai.impl.tools.catalogue.Way;
import stroom.ai.impl.tools.generation.Condition;
import stroom.util.shared.NullSafe;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;

/// The catalogue of event types as the user reads it, in the design's words (source type, event type, record,
/// recognised by, drop rule, uncatalogued records): the table a set of event types is confirmed by, shown in the chat
/// (the form refers to it: forms are short plain text), and the source notes' "Event types" part, a section per action
/// element, the uncatalogued records last. How a record of an event type is recognised is said in words
/// (`logger_name is …SecurityEventLogger and eventType is "Password change"`), never as the conditions' JSON.
final class CatalogueTables {

    /// The table a set of event types is confirmed by.
    static final String SET_HEADER = "| Event type | Recognised by | Records | Translated as |";
    /// The source notes' table of the catalogue.
    static final String NOTES_HEADER = "| Event type | What happened | Recognised by | Records | Translated as | "
                                       + "Status | Timeline role |";
    private static final String NOTES_SEPARATOR = "| --- | --- | --- | --- | --- | --- | --- |";
    /// The catch-all's row's TypeId (the uncatalogued records' events).
    static final String UNKNOWN = "Unknown";
    /// The key the uncatalogued records the catch-all writes are kept under in the notes' records ([#recordsOf]):
    /// none a TypeId or a drop rule's label can be (found in review, 2026-11-27: kept under [#UNKNOWN], a drop rule
    /// labelled so had its count overwritten).
    static final String UNCATALOGUED_KEY = "#uncatalogued";
    /// The key the uncatalogued records the build's mapping's own drop rules drop are kept under.
    static final String UNCATALOGUED_DROPPED_KEY = "#uncatalogued_dropped";

    // A value longer than this is shortened in words: a qualified name to its last part, any other cut.
    private static final int LONG_VALUE = 40;
    private static final int CUT = 60;
    // The most kinds of uncatalogued record the catch-all's form says, the rest counted.
    private static final int KINDS_SHOWN = 30;

    private CatalogueTables() {
        // Static only.
    }

    /// @param types The event types of the set, in the order shown.
    /// @param check The check of the catalogue they are in (for their records), or null.
    /// @return The set's table, Markdown.
    static String setTable(final List<EventType> types, final CatalogueCheckResult check) {
        final List<String> lines = new ArrayList<>(List.of(SET_HEADER, "| --- | --- | --- | --- |"));
        for (final EventType type : types) {
            lines.add("| " + cell("`" + type.typeId() + "` " + nonNull(type.title())) + " | "
                      + cell(recognisedBy(type)) + " | " + records(type, check) + " | " + cell(translatedAs(type))
                      + " |");
        }
        return String.join("\n", lines);
    }

    /// The source notes' "Event types" part, for people (decided by the user 2026-11-20): a section per action
    /// element (the drop rules one of their own, "Drop rules (not translated)"), as the chat's summaries group them
    /// and in their order, each a table of its event types (TypeId and title, what happened, how a record is
    /// recognised in words, records, what it is translated as (decided by the
    /// user 2026-11-20), the status in short words, and the timeline role in plain words, marked where proposed
    /// (decided by the user 2026-12-08)), then the
    /// uncatalogued records in a section of their own. It holds every event type, so the chat need show only a
    /// summary of a large set. Descriptions are never cut.
    ///
    /// @param catalogue A catalogue.
    /// @param records   The records of the sample each event type recognises, by TypeId, as last checked (empty
    ///                  when unknown: a hand edit read back).
    /// @return The part's lines.
    static List<String> notesTable(final Catalogue catalogue, final Map<String, ?> records) {
        return notesTable(catalogue, records, null);
    }

    /// As [#notesTable(Catalogue, Map)], for a source type group's catalogue of a feed's notes, which holds one a
    /// group: its heading names the group.
    ///
    /// @param catalogue A catalogue.
    /// @param records   The records of the sample each event type recognises, by TypeId, as last checked.
    /// @param forGroup  The source type group the catalogue is for; null or blank for a feed's one catalogue.
    /// @return The part's lines.
    static List<String> notesTable(final Catalogue catalogue, final Map<String, ?> records, final String forGroup) {
        final List<String> lines = new ArrayList<>(List.of(NullSafe.isBlankString(forGroup)
                ? "## Event types"
                : "## Event types: source type group '" + forGroup + "'", ""));
        for (final CatalogueSummary.Group group : CatalogueSummary.groups(catalogue.eventTypes(), null)) {
            lines.addAll(List.of("### " + heading(group.whatHappened()), "", NOTES_HEADER, NOTES_SEPARATOR));
            for (final EventType type : group.types()) {
                lines.add("| " + cell("`" + nonNull(type.typeId()) + "` " + nonNull(type.title())) + " | "
                          + cell(NullSafe.isBlankString(type.description())
                        ? "-"
                        : type.description()) + " | " + cell(recognisedBy(type)) + " | "
                          + recordsKept(records.get(type.typeId())) + " | " + cell(translatedAs(type)
                                                                                  + placedAs(type)) + " | "
                          + cell(status(type)) + " | " + cell(timelineRole(type)) + " |");
            }
            lines.add("");
        }
        final Catalogue.CatchAll catchAll = catalogue.catchAll();
        lines.addAll(List.of("### Uncatalogued records", "", NOTES_HEADER, NOTES_SEPARATOR));
        lines.add("| `" + UNKNOWN + "` Uncatalogued records | - | records no event type recognises | "
                  + uncataloguedKept(catalogue, records) + " | " + uncataloguedAs(catchAll) + ", their fields kept as "
                  + "Data | "
                  + cell(catchAll.confirmed()
                ? "confirmed by the user" + (catchAll.allowUnknown() == null
                        ? ""
                        : ": " + catchAll.allowUnknown())
                : "proposed") + " | - |");
        lines.add("");
        return lines;
    }

    // The uncatalogued records the catch-all writes, as kept in the notes, with those the build's mapping drops;
    // notes kept before the reserved key keep them under Unknown, unless an event type is labelled so.
    private static String uncataloguedKept(final Catalogue catalogue, final Map<String, ?> records) {
        Object count = records.get(UNCATALOGUED_KEY);
        if (count == null && catalogue.eventTypes().stream().noneMatch(type -> UNKNOWN.equals(type.typeId()))) {
            count = records.get(UNKNOWN);
        }
        if (!(count instanceof final Number number)) {
            return "";
        }
        return number.longValue() + (records.get(UNCATALOGUED_DROPPED_KEY) instanceof final Number dropped
                                     && dropped.longValue() > 0
                ? " (" + dropped.longValue() + " more dropped by the build's mapping's drop rules)"
                : "");
    }

    // A group's heading: its action element as it is, the others' words with a capital.
    private static String heading(final String whatHappened) {
        return whatHappened.isEmpty()
                ? whatHappened
                : Character.toUpperCase(whatHappened.charAt(0)) + whatHappened.substring(1);
    }

    // What the uncatalogued records are written as: Unknown events, or the event the user said.
    private static String uncataloguedAs(final Catalogue.CatchAll catchAll) {
        final Catalogue.CatchAll.Translation own = catchAll.translation();
        return own == null || NullSafe.isBlankString(own.eventDetail())
                ? "Unknown events"
                : cell(own.typeId() + " events (" + own.eventDetail() + ")");
    }

    // An event type's timeline role in the plain words the set's roles table says it, marked where it is the
    // agent's proposal (decided by the user 2026-12-08: that table names at most three event types a role); "-" for
    // none, as for a drop rule.
    private static String timelineRole(final EventType type) {
        final EventType settled = TimelineRoles.settled(type);
        if (settled.drop() || settled.timelineRole() == null) {
            return "-";
        }
        return TimelineRoles.plain(settled) + (TimelineRoles.FROM_PROPOSED.equals(settled.timelineRoleFrom())
                ? " (proposed)"
                : "");
    }

    // An event type's status in short words: confirmed or proposed, its confidence, where it came from.
    private static String status(final EventType type) {
        final String from = switch (nonNull(type.basis())) {
            case EventType.USER_CONFIRMED -> "the user's";
            case EventType.DOCUMENTATION -> "from the documentation";
            case EventType.USER_NAMED -> "named by the user";
            case EventType.DRAFT -> "from the draft's seed";
            default -> "from the agent's knowledge";
        };
        return (type.confirmed()
                ? "confirmed"
                : "proposed") + "; " + nonNull(type.confidence()) + "; " + from;
    }

    /// @param type An event type.
    /// @return How a record of it is recognised, in words: its ways joined by "or", each its conditions by "and";
    /// `every record` for a sole event type.
    static String recognisedBy(final EventType type) {
        if (type.recognisedBy().isEmpty()) {
            return "every record";
        }
        final List<String> ways = new ArrayList<>();
        for (final Way way : type.recognisedBy()) {
            ways.add(way.when().isEmpty()
                    ? "every record"
                    : String.join(" and ", way.when().stream().map(CatalogueTables::words).toList()));
        }
        return String.join("; or ", ways);
    }

    /// @param condition A condition.
    /// @return It in words: `action is login`, `message starts with "Request:"`, `eventType isn't "Logon"`.
    static String words(final Condition condition) {
        final String field = condition.field() != null
                ? condition.field()
                : condition.xpath();
        final boolean not = condition.not();
        if (condition.equalTo() != null) {
            return field + (not
                    ? " isn't "
                    : " is ") + value(condition.equalTo());
        }
        if (condition.oneOf() != null) {
            return field + (not
                    ? " is none of "
                    : " is one of ") + String.join(", ", condition.oneOf().stream()
                    .map(CatalogueTables::value)
                    .toList());
        }
        if (condition.matches() != null) {
            return field + (not
                    ? " doesn't match "
                    : " matches ") + "`" + condition.matches() + "`";
        }
        if (condition.startsWith() != null) {
            return field + (not
                    ? " doesn't start with "
                    : " starts with ") + quoted(condition.startsWith());
        }
        if (condition.contains() != null) {
            return field + (not
                    ? " doesn't contain "
                    : " contains ") + quoted(condition.contains());
        }
        if (condition.inDictionary() != null) {
            return field + (not
                    ? " isn't in the dictionary "
                    : " is in the dictionary ") + condition.inDictionary();
        }
        return field + (Boolean.TRUE.equals(condition.present())
                ? " has a value"
                : " has no value");
    }

    /// @param type An event type.
    /// @return What its records are translated as: its action element and Action, who acted and what was acted on.
    static String translatedAs(final EventType type) {
        final List<String> parts = new ArrayList<>();
        parts.add(nonNull(type.eventDetail()).isEmpty()
                ? UNKNOWN
                : type.eventDetail() + (type.action() == null
                        ? ""
                        : " " + type.action()));
        if (type.drop()) {
            parts.set(0, "drop rule (not translated)");
        }
        if (type.success() != null) {
            parts.add("outcome " + type.success());
        }
        if (type.actor() != null) {
            parts.add("who acted: " + type.actor());
        }
        if (type.affected() != null) {
            parts.add("acted on: " + type.affected() + (type.affectedAs() == null
                    ? ""
                    : " (" + type.affectedAs() + ")"));
        }
        return String.join(", ", parts);
    }

    /// @param type An event type.
    /// @return Its typed placements in words, after what it is translated as (`; typed: event.Subject ->
    /// Email/Subject, ...`); "" when it has none of its own.
    static String placedAs(final EventType type) {
        if (type.placements().isEmpty()) {
            return "";
        }
        return "; typed: " + String.join("; ", type.placements().stream().map(Placement::said).toList());
    }

    // A count kept in the notes, said as the set's table says it: a number, or the words kept where some records
    // may be the type's or are dropped first.
    private static String recordsKept(final Object count) {
        if (count instanceof final String said) {
            return cell(said);
        }
        if (!(count instanceof final Number number)) {
            return "";
        }
        return number.longValue() == 0
                ? "0 (not in the sample)"
                : String.valueOf(number.longValue());
    }

    /// @param check A check.
    /// @return The records of the sample each event type recognises, by TypeId (a number, or in words where some may
    /// be its or are dropped first: [#records(CatalogueCheckResult.Count)]), and the uncatalogued ones the catch-all
    /// writes under [#UNCATALOGUED_KEY] (those the build's mapping drops under [#UNCATALOGUED_DROPPED_KEY]): as the
    /// source notes keep them for their table.
    static Map<String, Object> recordsOf(final CatalogueCheckResult check) {
        final Map<String, Object> out = new LinkedHashMap<>();
        for (final String typeId : check.order()) {
            final CatalogueCheckResult.Count count = check.counts().get(typeId);
            if (count != null) {
                out.put(typeId, count.mayBe() == 0 && count.droppedFirst() == 0
                        ? count.records()
                        : records(count));
            }
        }
        // The records the catch-all writes, as its form says (found in review, 2026-11-27: every uncatalogued
        // record was kept, those the mapping drops among them).
        out.put(UNCATALOGUED_KEY, check.uncatalogued().unknown());
        if (check.uncatalogued().dropped() > 0) {
            out.put(UNCATALOGUED_DROPPED_KEY, check.uncatalogued().dropped());
        }
        return out;
    }

    /// @param type  An event type.
    /// @param check The check of its catalogue, or null.
    /// @return Its records in the sample, for a table's Records column: blank when unchecked.
    static String records(final EventType type, final CatalogueCheckResult check) {
        if (check == null) {
            return "";
        }
        final CatalogueCheckResult.Count count = check.counts().get(type.typeId());
        if (count == null) {
            return "";
        }
        return cell(records(count));
    }

    /// @param count An event type's count.
    /// @return It in words: `0 (not in the sample)` only where none is or may be its; those that may be said so
    /// (`3 may be (a condition on usr can't be checked here)`), never as 0; those the build's mapping's drop_when
    /// drops first after.
    static String records(final CatalogueCheckResult.Count count) {
        if (count.none() && count.droppedFirst() == 0) {
            return "0 (not in the sample)";
        }
        final List<String> parts = new ArrayList<>();
        if (count.mayBe() == 0) {
            parts.add(String.valueOf(count.records()));
        } else {
            parts.add((count.records() == 0
                    ? count.mayBe() + " may be"
                    : count.records() + "; " + count.mayBe() + " more may be") + " (" + count.mayBeBecause() + ")");
        }
        if (count.droppedFirst() > 0) {
            parts.add(count.droppedFirst() + " of its records are dropped first by " + count.droppedFirstBy());
        }
        return String.join("; ", parts);
    }

    // A value said: short ones as they are (quoted when they hold spaces), a long qualified name by its last part.
    private static String value(final String value) {
        String shown = value;
        if (value.length() > LONG_VALUE) {
            final int dot = value.lastIndexOf('.');
            shown = dot > 0 && value.indexOf(' ') < 0 && value.length() - dot - 1 <= LONG_VALUE
                    ? "…" + value.substring(dot + 1)
                    : value.substring(0, Math.min(CUT, value.length())) + "…";
        }
        return shown.indexOf(' ') >= 0 || shown.isEmpty()
                ? quoted(shown)
                : shown;
    }

    private static String quoted(final String text) {
        return "\"" + text + "\"";
    }

    /// @param text A table cell's text.
    /// @return It as a cell: no line breaks, its pipes escaped.
    static String cell(final String text) {
        return nonNull(text).replace("\r", " ").replace("\n", " ").replace("|", "\\|");
    }

    private static String nonNull(final String text) {
        return text == null
                ? ""
                : text;
    }

    /// @param check A check.
    /// @return The TypeIds it counts no record for, in its order: event types not in the sample.
    static List<String> notInSample(final CatalogueCheckResult check) {
        final List<String> out = new ArrayList<>();
        for (final String typeId : check.order()) {
            final CatalogueCheckResult.Count count = check.counts().get(typeId);
            if (count != null && count.none() && count.droppedFirst() == 0) {
                out.add(typeId);
            }
        }
        return out;
    }

    /// @param check A check.
    /// @return The uncatalogued records' kinds, said for the catch-all's form, short (decided by the user,
    /// 2026-12-14): `4 with Operation=Set-Mailbox; always MailboxGuid; sometimes ClientIP (3)` each
    /// ([CatalogueCheckResult.Shape#said]), at most [#KINDS_SHOWN], the rest counted in a last line.
    static List<String> uncataloguedShapes(final CatalogueCheckResult check) {
        final List<CatalogueCheckResult.Shape> shapes = check.uncatalogued().shapes();
        final List<String> out = new ArrayList<>();
        shapes.stream().limit(KINDS_SHOWN).forEach(shape -> out.add(shape.said()));
        if (shapes.size() > KINDS_SHOWN) {
            final List<CatalogueCheckResult.Shape> rest = shapes.subList(KINDS_SHOWN, shapes.size());
            out.add("and " + rest.size() + " more kinds of record (" + rest.stream()
                    .mapToInt(CatalogueCheckResult.Shape::records)
                    .sum() + " records)");
        }
        return out;
    }

    /// @param check A check.
    /// @return The fields every uncatalogued record has, said once before their kinds: `In every record: a, b`
    /// (at most [KindGroups#FIELDS_SHOWN] fields); empty where there are none.
    static Optional<String> uncataloguedCommon(final CatalogueCheckResult check) {
        final List<String> common = check.uncatalogued().common();
        return common.isEmpty() || check.uncatalogued().shapes().isEmpty()
                ? Optional.empty()
                : Optional.of("In every record: " + KindGroups.listed(common));
    }

    /// @param json A JSON value's keys, as a map.
    /// @param key  A key.
    /// @return Its value as text, or null.
    static String text(final Map<?, ?> json, final String key) {
        final Object value = json == null
                ? null
                : json.get(key);
        return value == null
                ? null
                : String.valueOf(value);
    }
}

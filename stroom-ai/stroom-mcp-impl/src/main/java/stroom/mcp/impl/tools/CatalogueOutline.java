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
import stroom.ai.impl.tools.LargeResults;
import stroom.ai.impl.tools.ToolCaller;
import stroom.ai.impl.tools.ToolText;
import stroom.ai.impl.tools.catalogue.CatalogueCheckResult;
import stroom.ai.impl.workspace.SessionWorkspace;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;

/// A catalogue_event_types result too large for a client outside Stroom ([LargeResults]): seen in eval case 68 (300
/// event types) on Haiku, results of 61,000 to 93,000 characters, the catalogue, its check's counts and the event
/// types not in the sample listed in full beside the set's table. Outlined: those not in the sample counted, the
/// check's counts (problems, overlaps, uncatalogued records and the rest kept whole), and the catalogue by status;
/// the set's summary (`table`, [CatalogueSummary]), which the user must be shown whole, is cut last of all, by lines,
/// saying so and where the rest is. The summary is bounded in rows (at most [CatalogueSummary#MOST_LISTED]) but not
/// in lines or characters: a group a line for every action element of the set, the TypeIds removed as amended, and
/// each row's conditions and doubt, as long as the agent wrote them. Still past the limit once the rest is cut, the
/// parts it keeps are shortened in turn, what the agent acts on least first: the event types that may be several but
/// block nothing (to their TypeIds), the uncatalogued shapes' examples, then the overlaps, the refused proposals and
/// the unplaced elements (each to its first entries that fit, saying how many more), the summary last (seen in eval
/// case 170 on Haiku, 2026-12-18: 33 event types, the kept parts alone 51,000 to 60,000 characters).
final class CatalogueOutline {

    private static final String TABLE = "table";
    private static final String EVENT_TYPES = "event_types";
    private static final String STATUS = "status";
    private static final String EXAMPLES = "examples";
    // The most characters of TypeIds listed in an outline.
    private static final int TYPE_ID_CHARS = 1_500;
    // Room kept beside a cut summary for what is said of it.
    private static final int TABLE_NOTE_ROOM = 600;

    private CatalogueOutline() {
        // Static only.
    }

    /// Gives a catalogue_event_types result in outline when it is too large for the caller ([LargeResults#apply]).
    ///
    /// @param caller    Who called the tool.
    /// @param workspace The session's workspace, if it has one.
    /// @param build     The build.
    /// @param result    The result, changed in place.
    /// @param limit     The most characters it is given whole in.
    /// @return True if it was given in outline.
    static boolean outlineIfLarge(final ToolCaller caller,
                                  final Optional<SessionWorkspace> workspace,
                                  final String build,
                                  final Map<String, Object> result,
                                  final int limit) {
        return LargeResults.of(CatalogueEventTypesTool.NAME, build)
                .keep(TABLE, "recorded", "not_recorded", "refused", "source_notes", "listing", "proposed_listing",
                        "survey", "carried", "since_promoted", "amendments", "amended", "check.problems",
                        "check.overlaps", "check.several", "check.not_checked", "check.uncatalogued", "check.unparsed",
                        "check." + CatalogueCheckResult.ELEMENTS_BY_DETAIL, "check." + CatalogueCheckResult.OBJECTS_ALL)
                .outline("not_in_sample", CatalogueOutline::notInSample)
                .outline("check", CatalogueOutline::check)
                .outline("catalogue", CatalogueOutline::catalogue)
                .outline("confirmed_now", (value, room) -> typeIds(JsonValues.strings(value), "confirmed now"))
                .cutTheRest()
                // Still past the limit: what it keeps, what the agent acts on least first (eval case 170).
                .lastResort("check.several", CatalogueOutline::severalBlocking)
                .lastResort("check.uncatalogued", CatalogueOutline::uncataloguedWithoutExamples)
                .lastResort("check.overlaps", LargeResults.firstEntries("check.overlaps"))
                .lastResort("refused", LargeResults.firstEntries("refused"))
                .lastResort("check.unplaced", LargeResults.firstEntries("check.unplaced"))
                .outline(TABLE, CatalogueOutline::table)
                .apply(caller, workspace, result, limit);
    }

    // The event types that may be several: those blocking confirmation whole, the others by their TypeIds (seen in
    // eval case 170: 33 such, none blocking, each with its field's 8 values, 10,500 characters).
    private static Object severalBlocking(final Object value, final LargeResults.Room room) {
        final List<Object> shown = new ArrayList<>();
        final List<String> notBlocking = new ArrayList<>();
        for (final Map<String, Object> several : JsonValues.maps(value)) {
            if (JsonValues.truthy(several.get("blocking"))) {
                shown.add(several);
            } else {
                notBlocking.add(ToolText.str(several.get("type_id")));
            }
        }
        if (notBlocking.isEmpty()) {
            return value;
        }
        shown.add(typeIds(notBlocking, "may be several, none blocking confirmation (each with its field's values in "
                                       + "the saved file)"));
        return shown;
    }

    // The uncatalogued records without their shapes' example records (the rest in the saved file).
    private static Object uncataloguedWithoutExamples(final Object value, final LargeResults.Room room) {
        final Map<String, Object> uncatalogued = JsonValues.map(value);
        if (uncatalogued == null) {
            return value;
        }
        final List<Object> shapes = new ArrayList<>();
        boolean cut = false;
        for (final Object shape : JsonValues.listOrEmpty(uncatalogued.get("shapes"))) {
            if (shape instanceof final Map<?, ?> map && map.containsKey(EXAMPLES)) {
                final Map<String, Object> copy = new LinkedHashMap<>();
                map.forEach((k, v) -> copy.put(String.valueOf(k), v));
                copy.remove(EXAMPLES);
                shapes.add(copy);
                cut = true;
            } else {
                shapes.add(shape);
            }
        }
        if (!cut) {
            return value;
        }
        final Map<String, Object> outlined = new LinkedHashMap<>(uncatalogued);
        outlined.put("shapes", shapes);
        outlined.put(EXAMPLES, "left out of each shape here: in the saved file");
        return outlined;
    }

    // "Create-Account: not in the sample (kept, and said so in the review)", each: counted, their TypeIds listed.
    private static Object notInSample(final Object value, final LargeResults.Room room) {
        final List<String> typeIds = JsonValues.strings(value).stream()
                .map(said -> said.contains(":")
                        ? said.substring(0, said.indexOf(':'))
                        : said)
                .toList();
        return typeIds(typeIds, "not in the sample (kept, and said so in the review)");
    }

    // The check, its counts a record count an event type (or, past a third of the room, in total), its order left
    // out (the counts' own); the rest, which the agent acts on, whole.
    private static Object check(final Object value, final LargeResults.Room room) {
        final Map<String, Object> check = JsonValues.map(value);
        if (check == null) {
            return value;
        }
        final Map<String, Object> outlined = new LinkedHashMap<>(check);
        final Map<String, Object> counts = JsonValues.mapOrEmpty(check.get("counts"));
        final Map<String, Object> records = new LinkedHashMap<>();
        int total = 0;
        int none = 0;
        for (final Map.Entry<String, Object> entry : counts.entrySet()) {
            final Object count = entry.getValue() instanceof final Map<?, ?> map
                    ? map.get("records")
                    : entry.getValue();
            final int n = count instanceof final Number number
                    ? number.intValue()
                    : 0;
            records.put(entry.getKey(), n);
            total += n;
            if (n == 0) {
                none++;
            }
        }
        if (LargeResults.length(records) <= room.target() / 3) {
            outlined.put("counts", records);
        } else {
            final Map<String, Object> said = new LinkedHashMap<>();
            said.put(EVENT_TYPES, counts.size());
            said.put("records", total);
            said.put("event_types_with_none", none);
            outlined.put("counts", said);
        }
        outlined.remove("order");
        return outlined;
    }

    // The catalogue: its event types counted by status, their TypeIds listed (so far as they fit), the catch-all's
    // status as it is.
    private static Object catalogue(final Object value, final LargeResults.Room room) {
        final Map<String, Object> catalogue = JsonValues.map(value);
        if (catalogue == null) {
            return value;
        }
        final Map<String, Object> outlined = new LinkedHashMap<>();
        final List<Map<String, Object>> types = JsonValues.maps(catalogue.get(EVENT_TYPES));
        final Map<String, Integer> byStatus = new LinkedHashMap<>();
        final List<String> unconfirmed = new ArrayList<>();
        for (final Map<String, Object> type : types) {
            final String status = ToolText.str(type.get(STATUS));
            byStatus.merge(status, 1, Integer::sum);
            if (!"confirmed".equals(status)) {
                unconfirmed.add(ToolText.str(type.get("type_id")));
            }
        }
        outlined.put(EVENT_TYPES, types.size());
        outlined.put("by_status", byStatus);
        if (!unconfirmed.isEmpty()) {
            outlined.put("not_confirmed", typeIds(unconfirmed, "not confirmed yet"));
        }
        catalogue.forEach((key, v) -> {
            if (!EVENT_TYPES.equals(key)) {
                outlined.put(key, v);
            }
        });
        return outlined;
    }

    // The set's summary, which the user must be shown whole: as it is when it fits; else its first lines that fit
    // (its first, which says what the set is, always), then a line saying it is cut, how many lines are left and how
    // to read them for the user (the saved file holds the summary a line a list entry).
    private static Object table(final Object value, final LargeResults.Room room) {
        if (!(value instanceof final String summary) || LargeResults.length(summary) <= room.target()) {
            return value;
        }
        final List<String> lines = summary.lines().toList();
        final StringBuilder sb = new StringBuilder();
        int shown = 0;
        // Counted as JSON: each line as JSON gives it, and its newline escaped (two characters, not the one in the
        // text; seen once the set's actions became a table, a row a short line: 1,400 of them ran over).
        long used = 0;
        for (final String line : lines) {
            final long cost = LargeResults.length(line) + 2;
            if (shown >= 1 && used + cost > room.target() - TABLE_NOTE_ROOM) {
                break;
            }
            sb.append(line).append('\n');
            used += cost;
            shown++;
        }
        if (shown >= lines.size()) {
            return value;
        }
        return sb.append('\n')
                .append("(This summary is too large to give whole here: these are the first ").append(shown)
                .append(" of its ").append(lines.size()).append(" lines. Show the user all of it, as it is: these ")
                .append("lines, then the other ").append(lines.size() - shown).append(", read with jq (path=")
                .append(room.saved()).append(", query='.table[").append(shown).append(":][]', raw=true).)")
                .toString();
    }

    // TypeIds counted and listed, so far as they fit.
    private static String typeIds(final List<String> typeIds, final String what) {
        final String listed = String.join(", ", typeIds);
        final int cut = listed.lastIndexOf(", ", TYPE_ID_CHARS);
        return typeIds.size() + " event type(s) " + what + ": " + (listed.length() <= TYPE_ID_CHARS
                ? listed
                : listed.substring(0, cut > 0
                        ? cut
                        : TYPE_ID_CHARS) + " ... (the rest in the saved file)");
    }
}

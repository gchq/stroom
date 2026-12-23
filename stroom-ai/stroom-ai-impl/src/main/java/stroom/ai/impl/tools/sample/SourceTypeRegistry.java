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

package stroom.ai.impl.tools.sample;

import stroom.ai.impl.tools.FeedDocNames;
import stroom.ai.impl.tools.JsonValues;
import stroom.ai.impl.tools.ToolText;
import stroom.ai.impl.tools.indexing.FeedIndexes;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Collectors;

/// The source type registry of an aggregated feed: a Documentation doc, `<feed> - Source types`, with a part for people
/// (an account of the feed and a table, a row a source type) and a machine block the tools read and write
/// (`<!-- stroom-mcp source types {...} -->`), never shown as text. Its format is what is stored, so it changes only
/// in ways a registry already kept still reads.
///
/// The block is JSON: `feed`, `field` (the source type field: a record's, `meta:<Attribute>` for a part's meta
/// attribute, [SourceTypeMeta], a reading into held values, [SourceTypeReading]: `event>logger_name`, or a
/// combination of readings, `system + event>logger_name`; a registry naming a field reads it as a reading of that
/// field alone), `field_by`, `environment` and `system_name`
/// (the feed's, the default for each row), `updated`, `scope` (the build that chose it, `group` (the build's one
/// source type group), `source_types`, `by`, `at`), and `rows` in the order they are tried, each `name`, `match`
/// (`value`, `pattern`, `member`, `none` for the records with no value, the `(no value)` row, or `tuple` for a
/// combination's row), `value` (the value, the pattern, a list's item, or a `tuple` row's parts, `= Teams + *`;
/// empty for `none`), `separator` (a `member` row's, or a `tuple` row's with an item part: what the list is split
/// on), `system_name`, `status` (`translated`, `parked`, `dropped` or `new`), `decided` (`by`, `at`, `reason`),
/// `group`, `pipeline` and `output_feed` (empty until a source type group handles it; `group_xslt` names the
/// group's XSLT, `uuid` and `name`, once build_translation_xslt saves it), `references` (the reference data its
/// group looks up: `feed` and `loader_pipeline`) and `profile`.
///
/// Each source type group has a pipeline of its own. A row's `pipeline` names its group's: `name` (`<feed> <group>`
/// until create_pipeline makes it, then the pipeline's), `uuid` (once made) and `new_version` (true while a new
/// version of a promoted pipeline is still to be copied, copy_pipeline). `output_feed` is the feed its Events go to:
/// absent for the raw feed's own, `""` while one of its own is still to be made. `modules` names the feed's `helpers`
/// and `common` modules (`uuid`, `name`), so a later build finds them beside the feed. Every UUID is the build's
/// document while a build changes it (a working copy), and the original's once promoted. `indexing` and `indexes` are
/// the feed's shared indexing decisions and its groups' indexes ([FeedIndexes]).
public final class SourceTypeRegistry {

    /// Translated by a source type group.
    public static final String TRANSLATED = "translated";
    /// Left for a later build.
    public static final String PARKED = "parked";
    /// Never to be translated, on the user's word.
    public static final String DROPPED = "dropped";
    /// Seen after the registry was made, not yet placed by the user.
    public static final String NEW = "new";
    /// The statuses a row may have.
    public static final List<String> STATUSES = List.of(TRANSLATED, PARKED, DROPPED, NEW);

    private static final String OPEN = "<!-- stroom-mcp source types ";
    private static final Pattern BLOCK = Pattern.compile("<!-- stroom-mcp source types (\\{.*?\\}) -->",
            Pattern.DOTALL);
    private static final Pattern WHITESPACE = Pattern.compile("\\s+");
    // A census profile's basis: `profiled from 1037 of 1764 records, 2 stream(s)`.
    private static final Pattern PROFILED = Pattern.compile("profiled from (\\d+) of (\\d+) records");

    private SourceTypeRegistry() {
        // Static only.
    }

    /// @param feed A feed's name.
    /// @return The name of its registry.
    public static String docName(final String feed) {
        return FeedDocNames.name(feed, FeedDocNames.SOURCE_TYPES);
    }

    /// @param markdown A registry's text, or null.
    /// @return What its machine block holds, or null when it has none (or it isn't JSON).
    @SuppressWarnings("unchecked")
    public static Map<String, Object> read(final String markdown) {
        final Matcher found = BLOCK.matcher(markdown == null
                ? ""
                : markdown);
        if (!found.find()) {
            return null;
        }
        try {
            final Object registry = ToolJson.loads(found.group(1));
            return registry instanceof Map
                    ? (Map<String, Object>) registry
                    : null;
        } catch (final ToolJson.JsonDecodeException e) {
            return null;
        }
    }

    /// @param registry A registry's machine block.
    /// @return Its rows, in the order they are tried.
    public static List<SourceTypeRows.Row> rows(final Map<String, Object> registry) {
        final List<SourceTypeRows.Row> out = new ArrayList<>();
        JsonValues.listOrEmpty(registry.get("rows")).forEach(item -> out.add(SourceTypeRows.Row.of(
                JsonValues.mapOrEmpty(item))));
        return out;
    }

    /// Writes the registry document.
    ///
    /// @param registry Its machine block.
    /// @return Its Markdown: an account of the feed, a table a row a source type, and the block.
    public static String render(final Map<String, Object> registry) {
        final String feed = JsonValues.text(registry.get("feed"));
        final List<Map<String, Object>> rows = JsonValues.maps(registry.get("rows"));
        final List<String> lines = new ArrayList<>(List.of("# " + docName(feed), "", account(registry, rows), "",
                "Rows are tried in order: the first whose match fits a record's " + code(registry.get("field"))
                + " value takes it (= a value exactly, ~ an anchored pattern on the value" + listSaid(rows) + ")."
                + metaSaid(registry.get("field")) + readingSaid(registry.get("field"))
                + " Shares are estimates from the records the survey read.", "",
                "| # | Source type | Match | System | Records | Bytes | Message | Top kinds | Signals | Suggested | "
                + "Status | Examples | Decided |",
                "| --- | --- | --- | --- | --- | --- | --- | --- | --- | --- | --- | --- | --- |"));
        int n = 1;
        for (final Map<String, Object> row : rows) {
            final Map<String, Object> profile = JsonValues.mapOrEmpty(row.get("profile"));
            final Map<String, Object> decided = JsonValues.mapOrEmpty(row.get("decided"));
            lines.add("| " + n++ + " | " + cell(row.get("name")) + " | "
                      + cell(SourceTypeRows.Row.of(row).said()) + " | "
                      + cell(firstSet(row.get("system_name"), registry.get("system_name"), "-")) + " | "
                      + cell(records(profile)) + " | " + cell(percent(profile.get("bytes_share_percent"))) + " | "
                      + cell(formats(profile)) + " | " + cell(kinds(profile)) + " | " + cell(signals(profile))
                      + " | " + cell(profile.get("suggested_category") == null
                    ? "-"
                    : profile.get("suggested_category") + " (" + profile.get("confidence") + ")") + " | "
                      + cell(status(row)) + " | " + cell(examples(profile)) + " | "
                      + cell(decided.isEmpty()
                    ? "-"
                    : JsonValues.text(decided.get("by")) + ", " + JsonValues.text(decided.get("at"))
                      + (decided.get("reason") == null
                    ? ""
                    : ": " + decided.get("reason"))) + " |");
        }
        lines.addAll(indexes(registry));
        lines.addAll(List.of("", "## Registry state", "",
                "Read and written by the Stroom AI tools; do not edit.", "",
                OPEN + block(registry) + " -->", ""));
        return String.join("\n", lines);
    }

    // How a list-member row matches, where the registry has one: by its item of the value read as a list.
    private static String listSaid(final List<Map<String, Object>> rows) {
        return rows.stream()
                .filter(row -> SourceTypeRows.MEMBER.equals(row.get("match")))
                .findFirst()
                .map(row -> ", " + SourceTypeRows.MEMBER_SIGN + " an item of the value read as a list split on '"
                            + SourceTypeRows.Row.of(row).separatorOrDefault() + "', exactly once stripped")
                .orElse("");
    }

    // Where the field is a part's meta attribute: every record of a part has the part's value.
    private static String metaSaid(final Object field) {
        final String attribute = SourceTypeMeta.attribute(JsonValues.text(field));
        return attribute == null
                ? ""
                : " The field is the stream meta attribute " + code(attribute) + " (stroom:meta): each part of a "
                  + "stream has one value for all its records, so a source type group passes over a whole part at "
                  + "once.";
    }

    // Where the field is a reading into held values: what it reads, and that plain text gives no value.
    private static String readingSaid(final Object field) {
        final String text = JsonValues.text(field);
        if (!SourceTypeReading.isReading(text)) {
            return "";
        }
        final SourceTypeReading reading = SourceTypeReading.cached(text);
        if (reading != null && reading.isTuple()) {
            return " The source type is read by a combination of " + reading.parts().size() + " readings, in this "
                   + "order: " + String.join("; ", reading.parts().stream().map(SourceTypeReading::said).toList())
                   + ". A row matches each part in turn (= exactly, ~ an anchored pattern, "
                   + SourceTypeRows.MEMBER_SIGN + " an item of a list, * any value); a record with a part of no "
                   + "value is matched by a row with * for that part, else by the " + SourceTypeRows.NO_VALUE
                   + " row where there is one.";
        }
        return reading == null
                ? ""
                : " The value is read as " + reading.said() + ", the first reading with a value giving it; a held "
                  + "value of plain text (or none) gives no value, matched by the " + SourceTypeRows.NO_VALUE
                  + " row where there is one.";
    }

    // The account of the feed: its field, how many source types, which in what state and why.
    private static String account(final Map<String, Object> registry, final List<Map<String, Object>> rows) {
        final StringBuilder out = new StringBuilder("Feed **" + JsonValues.text(registry.get("feed"))
                                                    + "** aggregates " + rows.size() + " source type(s), told apart "
                                                    + "by the " + (SourceTypeReading.isCombination(JsonValues.text(
                registry.get("field")))
                ? "combination "
                : "field ") + code(registry.get("field")) + ".");
        out.append(" Environment: ").append(firstSet(registry.get("environment"), null, "not set"))
                .append("; System Name by default: ").append(firstSet(registry.get("system_name"), null,
                        "not set")).append('.');
        // Each status's source types, a parked or dropped one's with the reason it was given (not a lone
        // "Why: left for a later build." at the end of the paragraph, after the build's scope, not saying of what).
        for (final String status : STATUSES) {
            final Map<String, List<String>> byReason = new LinkedHashMap<>();
            rows.stream()
                    .filter(row -> status.equals(row.get("status")))
                    .forEach(row -> byReason.computeIfAbsent(PARKED.equals(status) || DROPPED.equals(status)
                            ? JsonValues.text(JsonValues.mapOrEmpty(row.get("decided")).get("reason")).strip()
                            : "", k -> new ArrayList<>()).add(JsonValues.text(row.get("name"))));
            if (!byReason.isEmpty()) {
                out.append(' ').append(Character.toUpperCase(status.charAt(0))).append(status.substring(1))
                        .append(": ").append(byReason.entrySet().stream()
                                .map(e -> String.join(", ", e.getValue()) + (e.getKey().isEmpty()
                                        ? ""
                                        : " (" + ToolText.rstrip(e.getKey(), ".") + ")"))
                                .collect(Collectors.joining("; "))).append('.');
            }
        }
        final Map<String, Object> scope = JsonValues.mapOrEmpty(registry.get("scope"));
        if (!scope.isEmpty()) {
            final String group = JsonValues.text(scope.get("group"));
            out.append(" Build '").append(JsonValues.text(scope.get("build"))).append("' covers ")
                    .append(group.isEmpty()
                            ? ""
                            : "source type group '" + group + "': ")
                    .append(String.join(", ", JsonValues.strings(scope.get("source_types"))))
                    .append(" (chosen by ").append(JsonValues.text(scope.get("by"))).append(", ")
                    .append(JsonValues.text(scope.get("at"))).append(").");
        }
        return out.toString();
    }

    // The feed's shared indexing decisions and each group's index, where any are recorded.
    private static List<String> indexes(final Map<String, Object> registry) {
        final Map<String, Object> indexing = FeedIndexes.indexing(registry);
        final Map<String, Object> indexes = JsonValues.mapOrEmpty(registry.get(FeedIndexes.INDEXES));
        if (indexing.isEmpty() && indexes.isEmpty()) {
            return List.of();
        }
        // The groups translated whose index isn't recorded yet (otherwise the section names no index, and
        // nothing says why).
        final Set<String> indexed = new LinkedHashSet<>();
        FeedIndexes.indexes(registry).forEach(entry -> FeedIndexes.groupsOf(entry).forEach(indexed::add));
        final Set<String> unindexed = new LinkedHashSet<>();
        JsonValues.maps(registry.get("rows")).stream()
                .filter(row -> TRANSLATED.equals(row.get("status")))
                .map(row -> JsonValues.text(row.get("group")))
                .filter(group -> !group.isBlank() && indexed.stream().noneMatch(group::equalsIgnoreCase))
                .forEach(unindexed::add);
        final List<String> lines = new ArrayList<>(List.of("", "## Indexes", ""));
        if (!indexing.isEmpty()) {
            final Map<String, Object> naming = JsonValues.mapOrEmpty(indexing.get("naming"));
            final Map<String, Object> decided = JsonValues.mapOrEmpty(indexing.get("decided"));
            lines.add("Shared by every build of the feed: backend " + firstSet(indexing.get("backend"), null,
                    "not chosen") + ", fields named " + (naming.get("like_index") != null
                    ? "after the index " + JsonValues.text(naming.get("like_index"))
                    : "by the " + firstSet(naming.get("convention"), null, "(not chosen)") + " convention")
                      + " (decided by " + firstSet(decided.get("by"), null, "-") + ", "
                      + firstSet(decided.get("at"), null, "-") + "). Each source type group has an index of "
                      + "its own, unless the user chose to share one.");
            lines.add("");
        }
        FeedIndexes.indexes(registry).forEach(entry -> {
            final List<String> feeds = JsonValues.strings(entry.get("output_feeds"));
            // Counted as the index's template maps them: a field of objects is a field per item.
            final long fields = FeedIndexes.recordedFields(entry).stream()
                    .mapToLong(field -> field.leaves().size())
                    .sum();
            lines.add("* Index " + code(entry.get("index")) + " (" + firstSet(entry.get("backend"), null, "-") + "), "
                      + fields + " field(s), for group(s) "
                      + firstSet(String.join(", ", FeedIndexes.groupsOf(entry)), null, "-") + (feeds.isEmpty()
                    ? ""
                    : "; it indexes the Events in feed(s) " + String.join(", ", feeds)) + ".");
        });
        if (!unindexed.isEmpty()) {
            lines.add("* Group(s) " + String.join(", ", unindexed) + ": no index recorded yet. A group's index (its "
                      + "name, cluster and fields) is recorded here when the build that made it is promoted; until "
                      + "then its indexing pipeline's documentation names it.");
        }
        return lines;
    }

    // A row's status, with the source type group translating it where one does, the group's pipeline and the feed
    // its Events go to.
    private static String status(final Map<String, Object> row) {
        final Object group = row.get("group");
        if (row.get("status") == null) {
            return null;
        }
        final StringBuilder out = new StringBuilder(JsonValues.text(row.get("status")));
        if (group != null && !JsonValues.text(group).isBlank()) {
            out.append(" by group ").append(JsonValues.text(group));
        }
        final Map<String, Object> pipeline = JsonValues.mapOrEmpty(row.get("pipeline"));
        if (!pipeline.isEmpty()) {
            final String name = JsonValues.text(pipeline.get("name"));
            out.append(", in ").append(name.isBlank()
                    ? "its group's pipeline"
                    : "pipeline " + name).append(pipeline.get("uuid") == null
                    ? " (to be made)"
                    : "");
            if (JsonValues.truthy(pipeline.get("new_version"))) {
                out.append(", a new version of it to be made");
            }
        }
        final Object feed = row.get("output_feed");
        if (feed != null) {
            out.append(", to ").append(JsonValues.text(feed).isBlank()
                    ? "an output feed of its own (to be made)"
                    : "feed " + JsonValues.text(feed));
        }
        return out.toString();
    }

    private static String records(final Map<String, Object> profile) {
        if (profile.isEmpty()) {
            return "-";
        }
        final long read = profile.get("records_read") instanceof final Number n
                ? n.longValue()
                : 0;
        if (read == 0) {
            return JsonValues.text(profile.get("rests_on"));
        }
        if (Boolean.TRUE.equals(profile.get("census"))) {
            // Counted, not estimated: every record of the build's sample read (not "1764 read, about
            // 1748 in the streams read", an earlier profile's estimate below the count).
            return percent(profile.get("share_percent")) + " (" + JsonValues.text(profile.get("rests_on")) + ")";
        }
        final long estimate = profile.get("records_estimate") instanceof final Number n
                ? Math.max(read, n.longValue())
                : read;
        return "about " + percent(profile.get("share_percent")) + " (" + read + " read, about " + estimate
               + " in the streams read" + (read < SourceTypeProfiles.FEW_RECORDS
                ? "; " + profile.get("rests_on")
                : "") + ")";
    }

    private static String percent(final Object value) {
        return value == null
                ? "-"
                : JsonValues.text(value) + "%";
    }

    private static String formats(final Map<String, Object> profile) {
        final Map<String, Object> formats = JsonValues.mapOrEmpty(profile.get("formats"));
        if (formats.isEmpty()) {
            return "-";
        }
        final List<String> said = new ArrayList<>();
        formats.forEach((format, n) -> said.add(format + " " + n));
        final Object failed = profile.get("failed_to_parse");
        return profiledOf(profile) + String.join(", ", said)
               + (failed instanceof final Number number && number.longValue() > 0
                ? "; " + number + " failed to parse"
                : "");
    }

    private static String kinds(final Map<String, Object> profile) {
        final List<String> said = new ArrayList<>();
        JsonValues.maps(profile.get("top_kinds")).forEach(kind -> said.add(JsonValues.text(kind.get("kind")) + " "
                                                                           + JsonValues.text(kind.get("records"))));
        return said.isEmpty()
                ? "-"
                : profiledOf(profile) + String.join(", ", said);
    }

    // What a profile's counts are of, where it profiled fewer records than the row counts (otherwise, e.g.,
    // MailItemsAccessed 427, of the 1037 records profiled, sits beside the survey's 698 of its own, neither saying
    // what it counted): "of 1037 profiled: ".
    private static String profiledOf(final Map<String, Object> profile) {
        final Matcher basis = PROFILED.matcher(JsonValues.text(profile.get("profile_basis")));
        if (!basis.find() || basis.group(1).equals(basis.group(2))) {
            return "";
        }
        return "of " + basis.group(1) + " profiled: ";
    }

    private static String signals(final Map<String, Object> profile) {
        final List<String> said = new ArrayList<>();
        JsonValues.maps(profile.get("signals")).forEach(signal -> said.add(JsonValues.text(signal.get("signal"))
                                                                           + " " + percent(signal.get(
                "share_percent"))));
        return said.isEmpty()
                ? "-"
                : String.join(", ", said);
    }

    private static String examples(final Map<String, Object> profile) {
        final List<String> said = new ArrayList<>();
        JsonValues.maps(profile.get("examples")).forEach(location -> said.add(JsonValues.text(location.get("stream"))
                                                                              + ":" + JsonValues.text(location.get(
                "part")) + ":" + JsonValues.text(location.get("record"))));
        return said.isEmpty()
                ? "-"
                : String.join(", ", said);
    }

    // The block's JSON on one line, a `-->` in a value written so it can't end the comment.
    private static String block(final Map<String, Object> registry) {
        return ToolJson.dumps(registry).replace("-->", "--\\u003e");
    }

    private static String code(final Object value) {
        return "`" + JsonValues.text(value).replace("`", "'") + "`";
    }

    private static String cell(final Object value) {
        final String flat = WHITESPACE.matcher(value == null
                ? "-"
                : JsonValues.text(value)).replaceAll(" ").replace("|", "\\|");
        return ToolText.len(flat) <= 160
                ? flat
                : ToolText.head(flat, 159) + "…";
    }


    // The first of the values set, as text; otherwise the text given.
    private static String firstSet(final Object value, final Object fallback, final String otherwise) {
        if (value != null && !JsonValues.text(value).isBlank()) {
            return JsonValues.text(value);
        }
        return fallback != null && !JsonValues.text(fallback).isBlank()
                ? JsonValues.text(fallback)
                : otherwise;
    }
}

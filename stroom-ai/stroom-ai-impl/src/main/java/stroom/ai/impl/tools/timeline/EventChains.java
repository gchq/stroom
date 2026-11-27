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

package stroom.ai.impl.tools.timeline;

import stroom.ai.impl.tools.catalogue.TimelinePeriod;
import stroom.ai.impl.tools.sequence.EqlQueryWriter;
import stroom.ai.impl.workspace.WorkspaceException;
import stroom.util.shared.NullSafe;

import java.time.Duration;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/// A timeline skill's `## Event chains` section: what was learned of each source, so the next run applies it
/// rather than infers it again (before the schema's pairs and inference). A line an entry:
///
/// ```markdown
/// ## Event chains
/// - Proxy: pair Tunnel-Up -> Tunnel-Down by Session/Id
/// - Endpoint: pair Process/Execute -> Process/Terminate by ProcessId label Command
/// - Windows: Lock-Workstation is idle
/// ```
///
/// A pair's `by` is the key path the two are matched by (none: the host alone), its `label` the key path that labels
/// its spans; a type's role is `active` (active from here), `idle` (idle from here), `open`, `close`, `action`,
/// `ignore` (left out of the timeline), or `period_start <kind>` / `period_end <kind>` (optionally `by <key>`;
/// [stroom.ai.impl.tools.catalogue.TimelinePeriod]). The source is an index's name (or `any`).
///
/// A chain line (`- Endpoint: chain File/Read -> Archive/Create -> Upload within 1h`) is a staging chain: its steps'
/// event types one after another by one person, all within the window after the first, as `sequence_query`'s steps
/// are. Not the timeline's: `compare_activity`'s population screen run under the skill counts each person's
/// completed chains a day, a daily feature of its own (DESIGN item 8). Between [#MIN_CHAIN_STEPS] and
/// [#MAX_CHAIN_STEPS] steps; the window as `sequence_query`'s `maxspan` is written, at most 24 hours.
///
/// A chain may span several indexes (decided by the user 2026-11-27): a step written `<index>:<type>` is of that
/// index (`- any: chain Endpoint:File/Read -> Endpoint:Archive/Create -> Proxy:Upload within 1h`), a step with no
/// index the line's (so the line's source must be an index, not `any`, where any step names one). Each index's
/// steps are read from it, and the people's events merged by person.
public final class EventChains {

    /// The section's heading, as a skill's sections are keyed (lower case).
    public static final String SECTION = "event chains";
    /// The roles a line may give a type.
    public static final List<String> ROLES = List.of("active", "idle", "focus", "open", "close", "action", "ignore",
            "period_start", "period_end");
    /// The source of a line for every source.
    public static final String ANY = "any";
    /// The fewest steps a chain has.
    public static final int MIN_CHAIN_STEPS = 2;
    /// The most steps a chain has.
    public static final int MAX_CHAIN_STEPS = 5;
    private static final Pattern CHAIN = Pattern.compile(
            "^\\s*[-*]\\s*(.+?):\\s*chain\\s+(.+?)\\s+within\\s+(\\S.*?)\\s*$", Pattern.CASE_INSENSITIVE);
    private static final Pattern PAIR = Pattern.compile(
            "^\\s*[-*]\\s*(.+?):\\s*pair\\s+(.+?)\\s*->\\s*(.+?)(?:\\s+by\\s+(\\S+))?(?:\\s+label\\s+(\\S+))?\\s*$",
            Pattern.CASE_INSENSITIVE);
    private static final Pattern ROLE = Pattern.compile(
            "^\\s*[-*]\\s*(.+?):\\s*(.+?)\\s+is\\s+((?:period_start|period_end)\\s+\\S.*?(?=\\s*$)"
            + "|(?:active|idle|focus|open|close|action|ignore)\\b).*$",
            Pattern.CASE_INSENSITIVE);
    private static final Pattern BULLET = Pattern.compile("^\\s*[-*]\\s+\\S.*$");
    private static final Pattern SECTION_HEADING = Pattern.compile("^##\\s+event chains\\s*#*\\s*$",
            Pattern.CASE_INSENSITIVE);
    private static final Pattern NEXT_SECTION = Pattern.compile("^##?\\s+\\S");

    private EventChains() {
        // Static only.
    }

    // A role line's role as text: a period's with its kind and key as given (a key path keeps its case), else the
    // role's name.
    private static String roleText(final String given) {
        return TimelinePeriod.parse(given)
                .map(TimelinePeriod.RoleText::text)
                .orElse(given.strip().toLowerCase(Locale.ROOT));
    }

    /// @param section The section's text (below its heading), or null.
    /// @return Its entries, and its bullet lines that aren't one.
    public static Parsed parse(final String section) {
        final List<Entry> entries = new ArrayList<>();
        final List<Chain> chains = new ArrayList<>();
        final List<String> unread = new ArrayList<>();
        for (final String line : NullSafe.string(section).split("\\R")) {
            final String plain = line.replace("`", "");
            final Matcher chain = CHAIN.matcher(plain);
            final Matcher pair = PAIR.matcher(plain);
            final Matcher role = ROLE.matcher(plain);
            if (chain.matches()) {
                final Optional<Chain> read = Chain.read(chain.group(1).strip(), chain.group(2), chain.group(3));
                if (read.isPresent()) {
                    chains.add(read.get());
                } else {
                    unread.add(line.strip());
                }
            } else if (pair.matches()) {
                entries.add(Entry.pair(pair.group(1).strip(), pair.group(2).strip(), pair.group(3).strip(),
                        pair.group(4), pair.group(5)));
            } else if (role.matches()) {
                entries.add(Entry.role(role.group(1).strip(), role.group(2).strip(), roleText(role.group(3))));
            } else if (BULLET.matcher(line).matches()) {
                unread.add(line.strip());
            }
        }
        return new Parsed(entries, chains, unread);
    }

    /// The skill with entries added to its `## Event chains` section (made, before its `## Output`, or at its end,
    /// if it has none); a line it has already is not added again.
    ///
    /// @param skillMarkdown One skill's text, from its heading.
    /// @param entries       The entries to add.
    /// @return Its text with them.
    public static String withEntries(final String skillMarkdown, final List<Entry> entries) {
        final List<String> lines = new ArrayList<>(List.of(NullSafe.string(skillMarkdown).split("\\R", -1)));
        int heading = -1;
        for (int i = 0; i < lines.size(); i++) {
            if (SECTION_HEADING.matcher(lines.get(i)).matches()) {
                heading = i;
                break;
            }
        }
        final List<String> wanted = entries.stream().map(Entry::line).distinct().toList();
        if (heading < 0) {
            int at = lines.size();
            for (int i = 0; i < lines.size(); i++) {
                if (lines.get(i).strip().toLowerCase(Locale.ROOT).matches("^##\\s+output\\s*$")) {
                    at = i;
                    break;
                }
            }
            while (at > 0 && at == lines.size() && lines.get(at - 1).isBlank()) {
                at--;
            }
            final List<String> section = new ArrayList<>();
            if (at > 0 && !lines.get(at - 1).isBlank()) {
                section.add("");
            }
            section.add("## Event chains");
            section.add("");
            section.addAll(wanted);
            section.add("");
            lines.addAll(at, section);
            return String.join("\n", lines).stripTrailing() + "\n";
        }
        int end = heading + 1;
        while (end < lines.size() && !NEXT_SECTION.matcher(lines.get(end)).find()) {
            end++;
        }
        final List<String> existing = lines.subList(heading + 1, end).stream().map(String::strip).toList();
        int insertAt = end;
        while (insertAt > heading + 1 && lines.get(insertAt - 1).isBlank()) {
            insertAt--;
        }
        final List<String> added = wanted.stream().filter(line -> !existing.contains(line)).toList();
        lines.addAll(insertAt, added);
        return String.join("\n", lines).stripTrailing() + "\n";
    }


    // --------------------------------------------------------------------------------


    /// One entry.
    ///
    /// @param source The index (by name), or [#ANY].
    /// @param start  A pair's start type, else null.
    /// @param end    A pair's end type, else null.
    /// @param by     A pair's key path, or null for the host alone.
    /// @param label  A pair's label path, or null.
    /// @param type   A role line's type, else null.
    /// @param role   A role line's role (one of [#ROLES]), else null.
    public record Entry(String source, String start, String end, String by, String label, String type, String role) {

        /// @param source The index.
        /// @param start  The start type.
        /// @param end    The end type.
        /// @param by     The key path, or null.
        /// @param label  The label path, or null.
        /// @return A pair's entry.
        public static Entry pair(final String source,
                                 final String start,
                                 final String end,
                                 final String by,
                                 final String label) {
            return new Entry(source, start, end, blank(by), blank(label), null, null);
        }

        /// @param source The index.
        /// @param type   The type.
        /// @param role   Its role.
        /// @return A role's entry.
        public static Entry role(final String source, final String type, final String role) {
            return new Entry(source, null, null, null, null, type, role);
        }

        /// @return True if it is a pair's.
        public boolean isPair() {
            return start != null;
        }

        /// @return It as a line of the section.
        public String line() {
            if (isPair()) {
                return "- " + source + ": pair " + start + " -> " + end + (by == null
                        ? ""
                        : " by " + by) + (label == null
                        ? ""
                        : " label " + label);
            }
            return "- " + source + ": " + type + " is " + role;
        }

        /// @param sourceName An index's name.
        /// @return True if it applies to that source.
        public boolean appliesTo(final String sourceName) {
            return ANY.equalsIgnoreCase(source) || source.equalsIgnoreCase(sourceName);
        }

        private static String blank(final String text) {
            return text == null || text.isBlank()
                    ? null
                    : text.strip();
        }
    }


    // --------------------------------------------------------------------------------


    /// A staging chain: event types one after another by one person, within a window after the first.
    ///
    /// @param source The index (by name), or [#ANY].
    /// @param steps  Its steps' event types, in order (a type, or for a source typed by the event-logging schema
    ///               `Element/Action`).
    /// @param within How long after its first event its last may be.
    public record Chain(String source, List<String> steps, Duration within) {

        /// The prefix of a chain's daily feature.
        public static final String FEATURE = "chain:";

        /// Copies the steps.
        public Chain {
            steps = List.copyOf(steps);
        }

        /// @param source The index.
        /// @param steps  The steps, `->`-separated.
        /// @param within The window as written.
        /// @return The chain, or empty if it can't be read (too few or too many steps, an empty step, a window that
        /// isn't one or is over 24 hours).
        static Optional<Chain> read(final String source, final String steps, final String within) {
            final List<String> each = new ArrayList<>();
            for (final String step : steps.split("->", -1)) {
                each.add(step.strip());
            }
            if (each.size() < MIN_CHAIN_STEPS || each.size() > MAX_CHAIN_STEPS
                || each.stream().anyMatch(String::isEmpty)) {
                return Optional.empty();
            }
            final boolean named = each.stream().anyMatch(step -> step.contains(":"));
            for (final String step : each) {
                final int colon = step.indexOf(':');
                if (colon >= 0 && (step.substring(0, colon).isBlank() || step.substring(colon + 1).isBlank())) {
                    // An index with no type, or a type with no index.
                    return Optional.empty();
                }
                if (colon < 0 && named && ANY.equalsIgnoreCase(source)) {
                    // A step of no index on a line for every index, beside steps naming theirs.
                    return Optional.empty();
                }
            }
            try {
                return Optional.of(new Chain(source, each, EqlQueryWriter.maxspan(within)));
            } catch (final WorkspaceException e) {
                return Optional.empty();
            }
        }

        /// @return Its daily feature's name, e.g. `chain:File/Read -> Upload within 1h`.
        public String feature() {
            return FEATURE + String.join(" -> ", steps) + " within " + EqlQueryWriter.maxspanText(within);
        }

        /// @return It as a line of the section.
        public String line() {
            return "- " + source + ": chain " + String.join(" -> ", steps) + " within "
                   + EqlQueryWriter.maxspanText(within);
        }

        /// @param sourceName An index's name.
        /// @return True if it is a chain of one index that applies to that source (a chain across indexes applies to
        /// none alone: [#acrossIndexes]).
        public boolean appliesTo(final String sourceName) {
            return !acrossIndexes() && (ANY.equalsIgnoreCase(source) || source.equalsIgnoreCase(sourceName));
        }

        /// @param step A step's position.
        /// @return The index it is of: the one it names (`<index>:<type>`), else the line's.
        public String stepSource(final int step) {
            final String text = steps.get(step);
            final int colon = text.indexOf(':');
            return colon < 0
                    ? source
                    : text.substring(0, colon).strip();
        }

        /// @param step A step's position.
        /// @return Its event type, without the index it names.
        public String stepType(final int step) {
            final String text = steps.get(step);
            final int colon = text.indexOf(':');
            return colon < 0
                    ? text
                    : text.substring(colon + 1).strip();
        }

        /// @return The steps' event types, in order, without the indexes they name.
        public List<String> stepTypes() {
            final List<String> out = new ArrayList<>();
            for (int i = 0; i < steps.size(); i++) {
                out.add(stepType(i));
            }
            return out;
        }

        /// @return True if any step names its index (`<index>:<type>`): a chain whose steps may be of several
        /// indexes, counted across them.
        public boolean acrossIndexes() {
            return steps.stream().anyMatch(step -> step.contains(":"));
        }

        /// @return The indexes its steps are of, each once, in order (the line's alone for a chain of one index).
        public List<String> indexes() {
            final List<String> out = new ArrayList<>();
            for (int i = 0; i < steps.size(); i++) {
                final String index = stepSource(i);
                if (out.stream().noneMatch(index::equalsIgnoreCase)) {
                    out.add(index);
                }
            }
            return out;
        }
    }


    // --------------------------------------------------------------------------------


    /// A section read.
    ///
    /// @param entries Its entries (pairs and roles, the timeline's).
    /// @param chains  Its chains (the population screen's).
    /// @param unread  Its bullet lines that aren't an entry or a chain.
    public record Parsed(List<Entry> entries, List<Chain> chains, List<String> unread) {

        /// Copies the lists.
        public Parsed {
            entries = List.copyOf(entries);
            chains = List.copyOf(chains);
            unread = List.copyOf(unread);
        }

        /// @param entries Its entries.
        /// @param unread  Its bullet lines that aren't an entry.
        public Parsed(final List<Entry> entries, final List<String> unread) {
            this(entries, List.of(), unread);
        }

        /// @return The entries by source, in order.
        public Map<String, List<Entry>> bySource() {
            final Map<String, List<Entry>> out = new LinkedHashMap<>();
            entries.forEach(entry -> out.computeIfAbsent(entry.source(), s -> new ArrayList<>()).add(entry));
            return out;
        }
    }
}

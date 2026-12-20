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

package stroom.ai.impl.tools.skills;

import stroom.ai.impl.tools.ToolDefinition;
import stroom.ai.impl.tools.ToolName;
import stroom.ai.impl.tools.ToolSchema;
import stroom.ai.impl.tools.ToolSchema.AnyOfSchema;
import stroom.ai.impl.tools.ToolSchema.ArraySchema;
import stroom.ai.impl.tools.ToolSchema.BooleanSchema;
import stroom.ai.impl.tools.ToolSchema.EnumSchema;
import stroom.ai.impl.tools.ToolSchema.IntegerSchema;
import stroom.ai.impl.tools.ToolSchema.ObjectSchema;
import stroom.ai.impl.tools.ToolSchema.StringSchema;
import stroom.ai.impl.tools.instructions.AccountRules;
import stroom.ai.impl.tools.instructions.CharacterisePolicy;
import stroom.ai.impl.tools.instructions.IdentityIndexes;
import stroom.ai.impl.tools.instructions.IdentityLine;
import stroom.ai.impl.tools.instructions.InstructionRules;
import stroom.ai.impl.tools.instructions.ScoringPolicy;
import stroom.ai.impl.tools.skills.SkillDoc.ExampleCall;
import stroom.ai.impl.tools.skills.SkillDoc.Parameter;
import stroom.ai.impl.tools.skills.SkillDoc.Skill;
import stroom.ai.impl.tools.skills.SkillDoc.Step;
import stroom.ai.impl.tools.timeline.EventChains;
import stroom.ai.impl.tools.timeline.TimelineChainCheck;
import stroom.ai.impl.tools.timeline.TimelineOldNames;
import stroom.ai.impl.tools.timeline.TimelineReadNotes;
import stroom.ai.impl.workspace.Findings;
import stroom.util.json.JsonUtil;
import stroom.util.shared.NullSafe;

import java.util.ArrayList;
import java.util.Collection;
import java.util.Comparator;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.function.Consumer;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Collectors;

/// The checks on a skill, as `check_skill` makes them and as a skill is checked when it is read to run: problems
/// (it won't work as written) and suggestions (it would work better changed), each with a proposed fix. What the
/// checks need of Stroom (the tools, the reader's policies, data sources, other skills, how the skill was used) is
/// asked of [Facts], so the rules are tested on their own.
final class SkillChecks {

    /// The fewest phrasings a "When to use" should have.
    static final int MIN_PHRASINGS = 2;
    /// How alike two skills' words must be (shared over all, 0 to 1) to be near-duplicates.
    static final double NEAR_DUPLICATE = 0.5;
    /// How many times a skill offered and never chosen is pointed out.
    static final int OFTEN_OFFERED = 5;
    /// The chart kind the chat draws itself; anything else is a dashboard's.
    static final String CHAT_CHART = "gantt";
    /// The fixes for a timeline that reads the Events XML or traces streams for what the indexes don't map.
    static final String TIMELINE_READS_FIX = "Name the field in the skill's source (propose_skill), add a ## Fields "
                                             + "line to the index's AGENTS doc (propose_instructions), or map the "
                                             + "path in the index plan of the pipelines feeding it.";
    /// A skill's section of the fields its timeline keeps, as its sections are keyed.
    static final String KEEP_FIELDS = InstructionRules.KEEP_FIELDS_SECTION.toLowerCase(Locale.ROOT);
    /// A skill's section of how a person's other accounts are told, as its sections are keyed.
    static final String ACCOUNTS = InstructionRules.ACCOUNTS_SECTION.toLowerCase(Locale.ROOT);
    /// The tool whose scoring a skill's `## Scoring` sets.
    static final String COMPARE_TOOL = ToolName.COMPARE_ACTIVITY.id();
    /// The compare_activity argument naming the skill being run.
    static final String COMPARE_SKILL_ARG = "skill";
    /// The tool a timeline skill's steps call, whose fields its Event chains are checked by.
    static final String TIMELINE_TOOL = ToolName.ACTIVITY_TIMELINE.id();
    /// The activity_timeline argument naming the skill being run.
    static final String TIMELINE_SKILL_ARG = "skill";
    /// The most data sources named like a missing one that its fix gives.
    static final int MAX_LIKE = 3;

    private static final Set<String> DATA_SOURCE_KEYS = Set.of("index", "data_source", "dataSource");
    private static final Pattern FROM = Pattern.compile("(?i)\\bfrom\\s+(\"([^\"]+)\"|'([^']+)'|([^\\s,()]+))");
    private static final Pattern ISO_DATE = Pattern.compile("\\b\\d{4}-\\d{2}-\\d{2}(T[\\d:.]+Z?)?\\b");
    private static final Pattern WORD = Pattern.compile("[A-Za-z][A-Za-z0-9]+");
    // A column a table expression reads, e.g. `${StreamId}`.
    private static final Pattern COLUMN_REFERENCE = Pattern.compile("\\$\\{([^}]+)}");
    private static final Pattern TOOL_NAME = Pattern.compile("\\b([a-z]+(?:_[a-z]+)+)\\b");
    private static final Pattern CHART_WORDS = Pattern.compile(
            "(?i)\\b(pie|bar|line|area|scatter|heat ?map|network|graph|sankey|treemap|histogram|map|xychart"
            + "(?:-beta)?)\\s+(chart|diagram|plot)?");
    private static final Pattern MERMAID = Pattern.compile("(?s)```mermaid\\s*\\n\\s*([A-Za-z-]+)");
    private static final Set<String> STOP_WORDS = Set.of("the", "and", "for", "with", "from", "that", "this",
            "each", "its", "into", "then", "them", "they", "their", "what", "which", "when", "where", "who", "all",
            "any", "are", "was", "has", "have", "use", "using", "used", "give", "gives", "given", "one", "two",
            "per", "not", "but", "out", "how", "than", "more", "most", "find", "show", "call", "tool", "step");

    private SkillChecks() {
        // Static only.
    }

    /// @param skill The skill.
    /// @param doc   The doc it is in, for its history, or null for a draft.
    /// @param facts What the checks need of Stroom.
    /// @return The problems, then the suggestions.
    static List<Finding> check(final Skill skill, final SkillDoc doc, final Facts facts) {
        final List<Finding> findings = new ArrayList<>();
        structure(skill, findings);
        parameters(skill, findings);
        calls(skill, facts, findings);
        if (doc != null && doc.isEditedSinceLatestEntry()) {
            final int version = doc.latestEntry().map(SkillDoc.HistoryEntry::version).orElse(0);
            findings.add(Finding.problem("hand_edit", "The doc has been changed by hand since its latest history "
                                                      + "entry (version " + version + ").",
                    "Record it: propose_skill action=record (adds an entry with how: user)."));
        }
        vagueSteps(skill, facts, findings);
        hardCodedValues(skill, findings);
        charts(skill, findings);
        whenToUse(skill, findings);
        nearDuplicates(skill, facts, findings);
        usage(skill, facts, findings);
        eventChains(skill, facts, findings);
        keptFields(skill, facts, findings);
        accounts(skill, facts, findings);
        scoring(skill, findings);
        characterise(skill, facts, findings);
        timelineReads(skill, facts, findings);
        oldTimelineNames(skill, findings);
        findingsWritten(skill, findings);
        findings.sort(Comparator.comparing(Finding::kind));
        return List.copyOf(findings);
    }

    // A skill whose output names skill-findings.csv writes it in the findings convention: a step's write_file (its
    // content's first line) or table (its out, with the columns its select or groupBy and aggregates give) writes
    // those columns.
    private static void findingsWritten(final Skill skill, final List<Finding> findings) {
        final String text = skill.output() + "\n" + NullSafe.string(skill.sections().get(SkillDoc.STEPS));
        if (!text.toLowerCase(Locale.ROOT).contains(Findings.FILE_NAME)) {
            return;
        }
        final String fix = "Write it with write_file (its first line " + String.join(",", Findings.COLUMNS)
                           + ") or table (out=.../" + Findings.FILE_NAME + ", select those columns).";
        boolean written = false;
        for (final ExampleCall call : skill.calls()) {
            final Optional<FindingsWrite> write = findingsWrite(call);
            if (write.isEmpty()) {
                continue;
            }
            written = true;
            if (!write.get().columns().isEmpty()) {
                Findings.columnProblem(write.get().columns()).ifPresent(problem -> findings.add(Finding.problem(
                        "findings_columns", "Step " + call.step() + " writes " + Findings.FILE_NAME + ", but "
                                            + problem + ".", fix)));
            }
            evidenceDropped(call, skill.calls()).ifPresent(problem -> findings.add(Finding.problem(
                    "findings_evidence", "Step " + call.step() + " writes " + Findings.FILE_NAME + ", but " + problem
                                         + ", and every finding must cite its evidence.",
                    "Carry the events' StreamId and EventId through to " + Findings.EVIDENCE + " (e.g. an "
                    + "aggregate joining(concat(${StreamId}, ':', ${EventId}), ';', 50) where the events are "
                    + "grouped), or, for a finding of an absence, cite the timeline as " + Findings.TIMELINE
                    + "<folder>.")));
        }
        if (!written) {
            findings.add(Finding.problem("findings_not_written", "Its output names " + Findings.FILE_NAME + ", but "
                                                                 + "no step's example call writes it.", fix));
        }
    }

    // Where a findings write loses its evidence, as far as its call and the step making its input tell: a write_file
    // row with none; a table whose evidence is a constant naming no event or timeline, or comes from a column its
    // input's step groups away or leaves out (a group by with no aggregate of StreamId or EventId for it, or a select
    // without it). Empty where it keeps it, or the calls can't tell.
    private static Optional<String> evidenceDropped(final ExampleCall call, final List<ExampleCall> calls) {
        final Map<String, Object> arguments = NullSafe.map(call.arguments());
        if (ToolName.WRITE_FILE.id().equals(call.tool())) {
            final String content = arguments.get("content") instanceof final String text
                    ? text
                    : "";
            final List<String> lines = content.lines().toList();
            if (lines.size() < 2) {
                return Optional.empty();
            }
            final int at = List.of(lines.getFirst().split(",", -1)).stream().map(String::strip).toList()
                    .indexOf(Findings.EVIDENCE);
            if (at < 0) {
                return Optional.empty();
            }
            for (final String line : lines.subList(1, lines.size())) {
                final String[] cells = line.split(",", -1);
                if (!line.isBlank() && (cells.length <= at || cells[at].isBlank())) {
                    return Optional.of("a row of its content cites no " + Findings.EVIDENCE);
                }
            }
            return Optional.empty();
        }
        if (!"table".equals(call.tool())) {
            return Optional.empty();
        }
        String expression = null;
        if (arguments.get("eval") instanceof final List<?> evals) {
            for (final Object eval : evals) {
                if (eval instanceof final Map<?, ?> map && Findings.EVIDENCE.equals(map.get("as"))) {
                    expression = String.valueOf(map.get("expression"));
                }
            }
        }
        final List<String> used = new ArrayList<>();
        if (expression == null) {
            used.add(Findings.EVIDENCE);
        } else {
            final Matcher columns = COLUMN_REFERENCE.matcher(expression);
            while (columns.find()) {
                used.add(columns.group(1));
            }
            if (used.isEmpty() && !expression.contains(Findings.TIMELINE)) {
                return Optional.of("its " + Findings.EVIDENCE + " is the constant " + expression);
            }
        }
        // The step whose out is this one's input.
        final Object input = arguments.get("path");
        final Optional<ExampleCall> producer = calls.stream()
                .filter(one -> one.step() < call.step() && "table".equals(one.tool()) && input != null
                               && input.equals(NullSafe.map(one.arguments()).get("out")))
                .reduce((first, second) -> second);
        if (producer.isEmpty() || used.stream().anyMatch(column -> column.equalsIgnoreCase("StreamId")
                                                                   || column.equalsIgnoreCase("EventId"))) {
            return Optional.empty();
        }
        final Map<String, Object> made = NullSafe.map(producer.get().arguments());
        final List<String> groupBy = strings(made.get("group_by"));
        final List<String> select = strings(made.get("select"));
        for (final String column : used) {
            if (!groupBy.isEmpty()) {
                final boolean grouped = groupBy.contains(column);
                final boolean aggregated = made.get("aggregates") instanceof final List<?> aggregates
                                           && aggregates.stream().anyMatch(aggregate ->
                        aggregate instanceof final Map<?, ?> map && column.equals(map.get("as"))
                        && (String.valueOf(map.get("expression")) + map.get("column")).matches(
                                "(?is).*(StreamId|EventId|evidence).*"));
                if (!grouped && !aggregated) {
                    return Optional.of("step " + producer.get().step() + " groups its input by " + String.join(
                            ", ", groupBy) + " with no aggregate of the events' StreamId and EventId as " + column);
                }
            } else if (!select.isEmpty() && !select.contains(column)) {
                return Optional.of("step " + producer.get().step() + " selects no " + column + " column");
            }
        }
        return Optional.empty();
    }

    // The call's write of a findings file, with the columns it writes (none where they can't be told from the call:
    // a table with no select or groupBy); empty where it writes no findings file.
    private static Optional<FindingsWrite> findingsWrite(final ExampleCall call) {
        final Map<String, Object> arguments = NullSafe.map(call.arguments());
        if (ToolName.WRITE_FILE.id()
                .equals(call.tool()) && Findings.isFindings(String.valueOf(arguments.get("path")))) {
            final String content = NullSafe.string(arguments.get("content") instanceof final String text
                    ? text
                    : null);
            final String header = content.lines().findFirst().orElse("");
            return Optional.of(new FindingsWrite(header.isBlank()
                    ? List.of()
                    : List.of(header.split(",", -1))));
        }
        if ("table".equals(call.tool()) && Findings.isFindings(String.valueOf(arguments.get("out")))) {
            final List<String> select = strings(arguments.get("select"));
            if (!select.isEmpty()) {
                return Optional.of(new FindingsWrite(select));
            }
            final List<String> groupBy = strings(arguments.get("group_by"));
            if (groupBy.isEmpty()) {
                return Optional.of(new FindingsWrite(List.of()));
            }
            final List<String> columns = new ArrayList<>(groupBy);
            if (arguments.get("aggregates") instanceof final List<?> aggregates) {
                aggregates.forEach(aggregate -> {
                    if (aggregate instanceof final Map<?, ?> map && map.get("as") instanceof final String as) {
                        columns.add(as);
                    }
                });
            }
            return Optional.of(new FindingsWrite(columns));
        }
        return Optional.empty();
    }

    private static List<String> strings(final Object value) {
        return value instanceof final List<?> list
                ? list.stream().map(String::valueOf).toList()
                : List.of();
    }

    // A timeline skill's Event chains: each line an entry, each source an index the reader can use, and the entries
    // still true of recent data (their types seen, a pair's key held and alternating).
    private static void eventChains(final Skill skill, final Facts facts, final List<Finding> findings) {
        final String section = skill.sections().get(EventChains.SECTION);
        if (section == null) {
            return;
        }
        final EventChains.Parsed parsed = EventChains.parse(section);
        for (final String line : parsed.unread()) {
            findings.add(Finding.problem("event_chains", "Event chains line '" + line + "' isn't an entry, so the "
                                                         + "timeline leaves it out.",
                    "Write it as '- <index>: pair <start type> -> <end type> by <key path>', '- <index>: <type> "
                    + "is active|idle|focus|open|close|action|ignore' or '- <index>: chain <type> -> <type> within "
                    + "<window>' (a step of another index written <index>:<type>, every step so where the line is "
                    + "'- any:'; " + EventChains.MIN_CHAIN_STEPS + " to " + EventChains.MAX_CHAIN_STEPS + " steps, "
                    + "the window at most 24h, e.g. 1h)."));
        }
        // A chain is the population screen's (compare_activity under the skill), so its index must be one the
        // reader can use, and a skill with chains but no compare_activity step naming it never counts them.
        for (final EventChains.Chain chain : parsed.chains()) {
            // A chain across indexes: each step's index (a step written <index>:<type>, else the line's).
            final List<String> indexes = chain.acrossIndexes()
                    ? chain.indexes()
                    : List.of(chain.source());
            for (final String index : indexes) {
                if (!EventChains.ANY.equalsIgnoreCase(index) && !facts.dataSource(index).usable()) {
                    findings.add(Finding.problem("event_chains", "Event chains line '" + chain.line().substring(2)
                                                                 + "' names '" + index + "'" + (chain.acrossIndexes()
                            ? " as a step's index"
                            : "") + ", which isn't a data source you can use.",
                            "Name the index as list_data_sources gives it" + (chain.acrossIndexes()
                                    ? ", each step as <index>:<type>"
                                    : "") + "."));
                }
            }
        }
        if (!parsed.chains().isEmpty() && skill.calls().stream().noneMatch(call -> call.problem() == null
                && COMPARE_TOOL.equals(call.tool()) && call.arguments().get(COMPARE_SKILL_ARG) != null)) {
            findings.add(Finding.problem("event_chains", "The skill's chains are counted only by a population "
                                                         + "screen run under it, and no compare_activity step "
                                                         + "names the skill.",
                    "Add a compare_activity step with scope population and skill '" + skill.name() + "', or "
                    + "remove the chain lines."));
        }
        final List<EventChains.Entry> usable = new ArrayList<>();
        for (final Map.Entry<String, List<EventChains.Entry>> source : parsed.bySource().entrySet()) {
            if (EventChains.ANY.equalsIgnoreCase(source.getKey()) || facts.dataSource(source.getKey()).usable()) {
                usable.addAll(source.getValue());
            } else {
                findings.add(Finding.problem("event_chains", "Event chains name '" + source.getKey() + "', which "
                                                             + "isn't a data source you can use.",
                        "Name the index as list_data_sources gives it."));
            }
        }
        final List<Map<String, Object>> timelineCalls = skill.calls().stream()
                .filter(call -> call.problem() == null && TIMELINE_TOOL.equals(call.tool()))
                .map(ExampleCall::arguments)
                .toList();
        for (final String problem : facts.eventChains(usable, TimelineChainCheck.GivenFields.of(timelineCalls))) {
            findings.add(Finding.problem("event_chains", problem, "Correct the entry, or remove it so the timeline "
                                                                  + "infers the pair again."));
        }
    }

    // A skill's Accounts: each line one the tools read (a domain's shapes, a never line, an exception).
    private static void accounts(final Skill skill, final Facts facts, final List<Finding> findings) {
        final String section = skill.sections().get(ACCOUNTS);
        if (section == null) {
            return;
        }
        for (final String why : AccountRules.unread(section)) {
            findings.add(Finding.problem("accounts", "Accounts line " + why + ", so the tools leave it out.",
                    "Write '- domain <domain>: <label> <shape>' (the shape holding " + AccountRules.USER
                    + " once), '- " + AccountRules.ANY_DOMAIN + ": ...', '- " + AccountRules.NEVER + ": <glob>', '- "
                    + AccountRules.NOT_LINKED + ": <account>', '- " + AccountRules.LINKED + ": <account> to "
                    + "<account>' or '- identity: <type> <name> {<uuid>}, person <field>, accounts <field>'."));
        }
        // An identity source (overriding the AGENTS doc's for the skill's runs): its index resolved, its fields
        // checked.
        final IdentityLine identity = IdentityLine.first(section, null).orElse(null);
        if (identity == null || facts.identityIndexes() == IdentityIndexes.NONE) {
            return;
        }
        final IdentityIndexes.Resolved resolved = IdentityIndexes.resolve(identity, facts.identityIndexes());
        if (!resolved.resolved()) {
            findings.add(Finding.problem("identity_source", "Accounts line '" + identity.text() + "': "
                                                            + resolved.problem() + ", so its runs can't read it.",
                    NullSafe.string(resolved.fix())));
        } else if (resolved.offered() != null) {
            findings.add(Finding.suggestion("identity_source", "Accounts line '" + identity.text() + "': "
                                                               + (resolved.notes().isEmpty()
                    ? "write it in full, so it keeps working if the index is renamed or another takes its name"
                    : String.join("; ", resolved.notes())) + ".",
                    "Write it as '" + resolved.offered() + "'."));
        }
    }

    // A skill's Scoring: each line one compare_activity reads (features, weights, threshold, window, extra, working
    // hours, exception, rank, peers), none turning a guard off; and its compare_activity steps naming the skill, so
    // the policy is applied.
    private static void scoring(final Skill skill, final List<Finding> findings) {
        final String section = skill.sections().get(ScoringPolicy.SECTION);
        if (section == null) {
            return;
        }
        // A template's line still to fill is said as its placeholder (unfilled_placeholder), not as a line unread.
        final String filled = section.lines()
                .filter(line -> !SkillDoc.PLACEHOLDER.matcher(line).find())
                .collect(Collectors.joining("\n"));
        for (final String why : ScoringPolicy.unread(filled)) {
            findings.add(Finding.problem("scoring", "Scoring line " + why + ", so compare_activity leaves it out.",
                    "Write '- features: <groups>' (" + String.join(", ", ScoringPolicy.FEATURES) + "), '- weight "
                    + "<group>: <n>', '- threshold: <z>' (at least " + ScoringPolicy.MIN_THRESHOLD + "), '- "
                    + "window: <n> days against <m>', '- extra: <field>:<value>', '- working hours: <days> "
                    + "<from>-<to>', '- exception: <from>..<to>: <reason>', '- rank: top <n> features' or 'any "
                    + "over <z>', or '- peers: <field>'; the guards can't be changed."));
        }
        final boolean named = skill.calls().stream()
                .filter(call -> call.problem() == null && COMPARE_TOOL.equals(call.tool()))
                .allMatch(call -> call.arguments().get(COMPARE_SKILL_ARG) != null);
        if (!named) {
            findings.add(Finding.problem("scoring", "A compare_activity step doesn't name the skill, so it scores "
                                                    + "under the default, not this Scoring.",
                    "Add \"" + COMPARE_SKILL_ARG + "\": \"" + skill.name() + "\" to each compare_activity call."));
        }
    }

    // A skill's steps naming a timeline's view, lanes, table, file or column by the name it had before the levels were
    // renamed (themes, tasks, activities and events): still read, but pointed at the new name.
    private static void oldTimelineNames(final Skill skill, final List<Finding> findings) {
        for (final SkillDoc.Step step : skill.steps()) {
            final Set<TimelineOldNames.Renamed> renamed = new LinkedHashSet<>();
            step.calls().stream()
                    .filter(call -> call.problem() == null)
                    .forEach(call -> renamed.addAll(TimelineOldNames.inCall(call.tool(), call.arguments())));
            renamed.addAll(TimelineOldNames.inText(step.text()));
            for (final TimelineOldNames.Renamed one : renamed) {
                findings.add(Finding.problem("old_timeline_name", "Step " + step.number() + " names the timeline's "
                                                                  + one.what() + " '" + one.old() + "', as an "
                                                                  + "older Stroom named it.",
                        "Use '" + one.now() + "' instead (the timeline's tiers are themes, tasks, activities and "
                        + "events, from the broadest): propose_skill with the step changed."));
            }
        }
    }

    // A skill's Characterise: each line one the timeline reads (use, ignore, transform with operations it knows, by
    // event type with roles it knows); each field one the data sources its timeline steps name have, where their
    // fields are known; and its activity_timeline steps naming the skill, so the lines are applied.
    private static void characterise(final Skill skill, final Facts facts, final List<Finding> findings) {
        final String section = skill.sections().get(CharacterisePolicy.SECTION);
        if (section == null) {
            return;
        }
        for (final String why : CharacterisePolicy.unread(section)) {
            findings.add(Finding.problem("characterise", "Characterise line " + why + ", so activity_timeline "
                                                         + "leaves it out.",
                    "Write '- use: <fields>', '- ignore: <fields>', '- transform <field>: <operation>; ...' ("
                    + String.join(", ", CharacterisePolicy.OPERATIONS) + ") or '- by event type <type>: <role> "
                    + "<field>, ...' (" + String.join(", ", CharacterisePolicy.ROLES) + ")."));
        }
        final CharacterisePolicy policy = CharacterisePolicy.parse(section, null);
        if (policy.isEmpty()) {
            return;
        }
        final List<ExampleCall> timelineCalls = skill.calls().stream()
                .filter(call -> call.problem() == null && TIMELINE_TOOL.equals(call.tool()))
                .toList();
        if (timelineCalls.stream().anyMatch(call -> call.arguments().get(TIMELINE_SKILL_ARG) == null)) {
            findings.add(Finding.problem("characterise", "An activity_timeline step doesn't name the skill, so it "
                                                         + "characterises without this Characterise section.",
                    "Add \"" + TIMELINE_SKILL_ARG + "\": \"" + skill.name() + "\" to each activity_timeline call."));
        }
        final Set<String> known = new LinkedHashSet<>();
        boolean anyKnown = false;
        for (final String name : timelineSources(timelineCalls)) {
            final DataSource dataSource = facts.dataSource(name);
            if (dataSource.usable() && dataSource.fields() != null) {
                known.addAll(dataSource.fields());
                anyKnown = true;
            }
        }
        if (!anyKnown) {
            return;
        }
        // An Action's Events XML path is no index's field: the labels read it from the XML.
        final List<String> missing = policy.fields().stream()
                .filter(field -> !hasStandIn(field) && !known.contains(field)
                                 && !CharacterisePolicy.isActionPath(field))
                .toList();
        if (!missing.isEmpty()) {
            findings.add(Finding.problem("characterise", "Characterise names " + String.join(", ", missing)
                                                         + ", which none of the data sources its timeline steps "
                                                         + "read has, so activity_timeline passes over "
                                                         + (missing.size() == 1
                    ? "it."
                    : "them."), "Name fields the indexes have (describe_data_source)."));
        }
    }

    // The data sources the timeline calls name by an index key, each once, stand-ins left out.
    private static List<String> timelineSources(final List<ExampleCall> calls) {
        final Set<String> out = new LinkedHashSet<>();
        for (final ExampleCall call : calls) {
            walk(call.arguments(), node -> {
                for (final String key : DATA_SOURCE_KEYS) {
                    if (node.get(key) instanceof final String name && !isStandIn(name) && !hasStandIn(name)) {
                        out.add(name.strip());
                    }
                }
            });
        }
        return List.copyOf(out);
    }

    // A timeline skill's Fields to keep: each line a source and its fields, at most InstructionRules.MAX_KEPT_FIELDS,
    // each source an index the reader can use and each field one it has (a line for every source, *, only read).
    private static void keptFields(final Skill skill, final Facts facts, final List<Finding> findings) {
        final String section = skill.sections().get(KEEP_FIELDS);
        if (section == null) {
            return;
        }
        for (final String line : InstructionRules.unreadKeptFields(section)) {
            findings.add(Finding.problem("kept_fields", "Fields to keep line '" + line + "' isn't '- <index>: "
                                                        + "<field>, <field>', so the timeline leaves it out.",
                    "Write the index (or * for every source) and its fields."));
        }
        for (final InstructionRules.KeepFieldsRule rule : InstructionRules.keptFieldsIn(section)) {
            if (rule.fields().size() > InstructionRules.MAX_KEPT_FIELDS) {
                findings.add(Finding.problem("kept_fields", "Fields to keep names " + rule.fields().size()
                                                            + " fields for '" + rule.source() + "'; the timeline "
                                                            + "keeps at most " + InstructionRules.MAX_KEPT_FIELDS
                                                            + " of a source.",
                        "Keep the " + InstructionRules.MAX_KEPT_FIELDS + " that matter most."));
            }
            if (InstructionRules.ANY_SOURCE.equals(rule.source()) || hasStandIn(rule.source())) {
                continue;
            }
            final DataSource dataSource = facts.dataSource(rule.source());
            if (!dataSource.usable()) {
                findings.add(Finding.problem("kept_fields", "Fields to keep names '" + rule.source() + "', which "
                                                            + "isn't a data source you can use.",
                        missingDataSourceFix(rule.source(), facts)));
                continue;
            }
            final List<String> missing = dataSource.fields() == null
                    ? List.of()
                    : rule.fields().stream()
                            .filter(field -> !hasStandIn(field) && !dataSource.fields().contains(field))
                            .toList();
            if (!missing.isEmpty()) {
                findings.add(Finding.problem("kept_fields", "Fields to keep names " + String.join(", ", missing)
                                                            + ", which '" + rule.source() + "' doesn't have, so "
                                                            + "the timeline can't keep " + (missing.size() == 1
                        ? "it"
                        : "them") + ".", "Name fields the index has (describe_data_source)."));
            }
        }
    }

    // A timeline skill whose runs would read, or did read, the Events XML or trace streams for what its indexes don't
    // map: suggestions (it still runs), each with the ways to map it.
    private static void timelineReads(final Skill skill, final Facts facts, final List<Finding> findings) {
        final List<Map<String, Object>> timelineCalls = skill.calls().stream()
                .filter(call -> call.problem() == null && TIMELINE_TOOL.equals(call.tool()))
                .map(ExampleCall::arguments)
                .toList();
        if (timelineCalls.isEmpty()) {
            return;
        }
        final TimelineReads reads = facts.timelineReads(skill.name(), timelineCalls);
        for (final String note : reads.planned()) {
            findings.add(Finding.suggestion("timeline_reads_xml", note, TIMELINE_READS_FIX));
        }
        final TimelineReadNotes.Seen seen = reads.seen();
        if (seen != null && seen.any()) {
            final List<String> parts = new ArrayList<>();
            if (seen.xmlEvents() > 0) {
                parts.add("read the Events XML of " + seen.xmlEvents() + " event(s) for what the indexes don't map ("
                          + String.join("; ", seen.pathsByIndex().entrySet().stream()
                        .map(entry -> "'" + entry.getKey() + "': " + String.join(", ", entry.getValue()))
                        .toList()) + ")");
            }
            if (seen.traced() + seen.fromXml() + seen.notRead() > 0) {
                parts.add("read fields the feeding plans differ on for " + (seen.traced() + seen.fromXml()
                                                                             + seen.notRead())
                          + " event(s): " + seen.traced() + " by their streams traced to their indexing pipelines, "
                          + seen.fromXml() + " from their Events XML, " + seen.notRead() + " not read");
            }
            findings.add(Finding.suggestion("timeline_read_xml_in_runs", "Its last " + seen.runs() + " run(s) in "
                                                                         + "your chats " + String.join(", and ",
                    parts) + ".", TIMELINE_READS_FIX));
        }
    }

    /// @param findings Findings.
    /// @return Only the problems.
    static List<Finding> problems(final List<Finding> findings) {
        return findings.stream().filter(finding -> finding.kind() == Kind.PROBLEM).toList();
    }

    /// @param findings Findings.
    /// @return The findings as text, a line each, the problems first; "No problems or suggestions." if none.
    static String describe(final List<Finding> findings) {
        if (findings.isEmpty()) {
            return "No problems or suggestions.";
        }
        final StringBuilder sb = new StringBuilder();
        for (final Finding finding : findings) {
            sb.append("- ").append(finding.kind() == Kind.PROBLEM
                            ? "Problem"
                            : "Suggestion")
                    .append(" (").append(finding.rule()).append("): ").append(finding.message());
            if (NullSafe.isNonBlankString(finding.fix())) {
                sb.append(" Fix: ").append(finding.fix());
            }
            sb.append('\n');
        }
        return sb.toString().stripTrailing();
    }

    // ------------------------------------------------------------------------------------------------
    // Structure and parameters

    private static void structure(final Skill skill, final List<Finding> findings) {
        if (skill.description().isBlank()) {
            findings.add(Finding.problem("no_description", "It has no description.",
                    "Add a paragraph under '# " + skill.name() + "' saying what it does, in a sentence or two: "
                    + "it is what the agent is shown to choose it."));
        }
        if (skill.steps().isEmpty()) {
            findings.add(Finding.problem("no_steps", "It has no steps.",
                    "Add '## Steps' with numbered steps, an example call in fenced JSON where a tool is used."));
        }
        for (final String placeholder : skill.placeholders()) {
            findings.add(Finding.problem("unfilled_placeholder", "The template's placeholder [[" + placeholder
                                                                 + "]] is still to fill.",
                    "Put in what it stands for at this site (e.g. an index, its role conditions)."));
        }
    }

    private static void parameters(final Skill skill, final List<Finding> findings) {
        for (final String used : skill.used()) {
            if (skill.parameter(used).isEmpty()) {
                findings.add(Finding.problem("undeclared_parameter", "{" + used + "} is used but not listed under "
                                                                     + "'## Parameters'.",
                        "Add '- " + used + " (required): <what it is>' (or '(default <value>)') to '## "
                        + "Parameters'."));
            }
        }
        for (final Parameter parameter : skill.parameters()) {
            if (!skill.used().contains(parameter.name())) {
                findings.add(Finding.problem("unused_parameter", "Parameter '" + parameter.name() + "' is listed "
                                                                 + "but no step uses it.",
                        "Use {" + parameter.name() + "} where it goes in a step or example call, or remove it."));
            }
            if (!parameter.stated()) {
                findings.add(Finding.suggestion("parameter_unstated", "Parameter '" + parameter.name() + "' doesn't "
                                                                      + "say whether it is required or its "
                                                                      + "default, so it is taken as required.",
                        "Write it as '- " + parameter.name() + " (required): ...' or '- " + parameter.name()
                        + " (default <value>): ...'."));
            }
        }
    }

    // ------------------------------------------------------------------------------------------------
    // Example calls

    private static void calls(final Skill skill, final Facts facts, final List<Finding> findings) {
        for (final ExampleCall call : skill.calls()) {
            final String where = "Step " + call.step() + "'s example call";
            if (call.problem() != null) {
                findings.add(Finding.problem("bad_call", where + " can't be read: " + call.problem() + ".",
                        "Write it as {\"tool\": \"<name>\", \"arguments\": {...}} in a ```json block."));
                continue;
            }
            final Optional<ToolDefinition> definition = facts.tool(call.tool());
            if (definition.isEmpty()) {
                findings.add(Finding.problem("unknown_tool", where + " uses '" + call.tool() + "', which isn't a "
                                                             + "tool.",
                        closestTool(call.tool(), facts)
                                .map(name -> "Did you mean '" + name + "'?")
                                .orElse("Use one of the tools you are offered.")));
                continue;
            }
            if (!facts.allowed(call.tool())) {
                findings.add(Finding.problem("tool_not_allowed", where + " uses '" + call.tool() + "', which your "
                                                                 + "tool policies don't allow.",
                        "Ask an administrator for the policy, or do the step another way."));
            }
            final List<String> offSchema = new ArrayList<>();
            // An old timeline name the tool still reads is said once, by oldTimelineNames, with its new name.
            schema(TimelineOldNames.normalised(call.tool(), call.arguments()), definition.get().parameters(), "",
                    offSchema);
            if (!offSchema.isEmpty()) {
                findings.add(Finding.problem("call_off_schema", where + " doesn't fit " + call.tool() + "'s "
                                                                + "parameters: " + String.join("; ", offSchema)
                                                                + ".",
                        "Correct the arguments to " + call.tool() + "'s parameters: "
                        + String.join(", ", definition.get().parameters().properties().keySet()) + "."));
            }
            dataSources(call, facts, findings);
        }
    }

    /// Checks arguments against a tool's schema, as far as a skill's example call can be: a value that is a
    /// parameter (`"{days}"`) or a template's placeholder fits any type.
    ///
    /// @param value  The value.
    /// @param schema Its schema.
    /// @param path   Where it is, for the messages (empty at the top).
    /// @param out    What doesn't fit, added to.
    static void schema(final Object value, final ToolSchema schema, final String path, final List<String> out) {
        if (value == null || isStandIn(value)) {
            return;
        }
        final String at = path.isEmpty()
                ? "the arguments"
                : "'" + path + "'";
        switch (schema) {
            case final ObjectSchema object -> {
                if (!(value instanceof final Map<?, ?> map)) {
                    out.add(at + " should be an object");
                    return;
                }
                if (object.properties().isEmpty()) {
                    return;
                }
                for (final Map.Entry<?, ?> entry : map.entrySet()) {
                    final String key = String.valueOf(entry.getKey());
                    final ToolSchema property = object.properties().get(key);
                    if (property == null) {
                        out.add("'" + join(path, key) + "' isn't a parameter");
                    } else {
                        schema(entry.getValue(), property, join(path, key), out);
                    }
                }
                for (final String required : NullSafe.list(object.required())) {
                    if (!map.containsKey(required)) {
                        out.add("'" + join(path, required) + "' is required");
                    }
                }
            }
            case final ArraySchema array -> {
                if (!(value instanceof final List<?> list)) {
                    out.add(at + " should be a list");
                    return;
                }
                for (int i = 0; i < list.size(); i++) {
                    if (array.items() != null) {
                        schema(list.get(i), array.items(), path + "[" + i + "]", out);
                    }
                }
            }
            case final StringSchema ignored -> {
                if (!(value instanceof String)) {
                    out.add(at + " should be text");
                }
            }
            case final IntegerSchema ignored -> {
                if (!(value instanceof Integer || value instanceof Long)) {
                    out.add(at + " should be a whole number");
                }
            }
            case final BooleanSchema ignored -> {
                if (!(value instanceof Boolean)) {
                    out.add(at + " should be true or false");
                }
            }
            case final EnumSchema enumSchema -> {
                if (!enumSchema.values().contains(String.valueOf(value))) {
                    out.add(at + " should be one of " + String.join(", ", enumSchema.values()));
                }
            }
            case final AnyOfSchema anyOf -> anyOf(value, anyOf, path, at, out);
        }
    }

    // A value of any of several forms fits if it fits one. Where none fits, the first form of its kind (an object
    // for an object) says what of it doesn't; else it should be one of the forms.
    private static void anyOf(final Object value,
                              final AnyOfSchema anyOf,
                              final String path,
                              final String at,
                              final List<String> out) {
        List<String> ofItsKind = null;
        for (final ToolSchema form : anyOf.anyOf()) {
            final List<String> misfits = new ArrayList<>();
            schema(value, form, path, misfits);
            if (misfits.isEmpty()) {
                return;
            }
            if (ofItsKind == null && ofKind(value, form)) {
                ofItsKind = misfits;
            }
        }
        if (ofItsKind != null) {
            out.addAll(ofItsKind);
        } else {
            out.add(at + " should be " + String.join(" or ", anyOf.anyOf().stream()
                    .map(SkillChecks::kind)
                    .toList()));
        }
    }

    // True if the value is of the form's kind (an object for an object, a list for a list), whatever it holds.
    private static boolean ofKind(final Object value, final ToolSchema form) {
        return switch (form) {
            case final ObjectSchema ignored -> value instanceof Map<?, ?>;
            case final ArraySchema ignored -> value instanceof List<?>;
            case final AnyOfSchema nested -> nested.anyOf().stream().anyMatch(inner -> ofKind(value, inner));
            default -> false;
        };
    }

    // What a form is, as a message says it.
    private static String kind(final ToolSchema form) {
        return switch (form) {
            case final ObjectSchema ignored -> "an object";
            case final ArraySchema ignored -> "a list";
            case final StringSchema ignored -> "text";
            case final IntegerSchema ignored -> "a whole number";
            case final BooleanSchema ignored -> "true or false";
            case final EnumSchema enumSchema -> "one of " + String.join(", ", enumSchema.values());
            case final AnyOfSchema nested -> String.join(" or ", nested.anyOf().stream()
                    .map(SkillChecks::kind)
                    .toList());
        };
    }

    private static void dataSources(final ExampleCall call, final Facts facts, final List<Finding> findings) {
        final String where = "Step " + call.step() + "'s example call";
        walk(call.arguments(), node -> {
            for (final String key : DATA_SOURCE_KEYS) {
                if (node.get(key) instanceof final String name && !isStandIn(name) && !hasStandIn(name)) {
                    final DataSource dataSource = facts.dataSource(name.strip());
                    if (!dataSource.usable()) {
                        findings.add(Finding.problem("missing_data_source", where + " names data source '" + name
                                                                            + "', which doesn't exist or you "
                                                                            + "can't Use.",
                                missingDataSourceFix(name.strip(), facts)));
                    } else {
                        NullSafe.consume(dataSource.fields(), known -> fieldsOf(node).stream()
                                .filter(field -> !hasStandIn(field) && !known.contains(field))
                                .distinct()
                                .forEach(field -> findings.add(Finding.problem("missing_field", where
                                        + " uses field '" + field + "', which data source '" + name
                                        + "' doesn't have.", "Use one of its fields (describe_data_source)."))));
                    }
                }
            }
            if (node.get("query") instanceof final String query) {
                final Matcher from = FROM.matcher(query);
                if (from.find()) {
                    final String name = first(from.group(2), from.group(3), from.group(4));
                    if (!hasStandIn(name) && !facts.dataSource(name).usable()) {
                        findings.add(Finding.problem("missing_data_source", where + "'s query is from '" + name
                                                                            + "', which doesn't exist or you "
                                                                            + "can't Use.",
                                missingDataSourceFix(name, facts)));
                    }
                }
            }
        });
    }

    // The fix for a data source that is missing: the data sources the reader can use named like it, if any are.
    private static String missingDataSourceFix(final String name, final Facts facts) {
        final List<String> like = facts.dataSourcesLike(name);
        final String fix = "Use a data source list_data_sources gives, or make it a parameter.";
        if (like.isEmpty()) {
            return fix;
        }
        return "Likely replacement: " + String.join(" or ", like.stream().map(other -> "'" + other + "'").toList())
               + ", a data source you can use named like it (check it holds the same data before changing the skill "
               + "to it). Otherwise: " + fix;
    }

    /// Data sources named like a missing one: those whose names (in lower case, letters and digits only) start with
    /// its name or that its name starts with, nearest in length first, then those a letter or so from it (an edit
    /// for every five letters). None for a name of under three letters.
    ///
    /// @param missing The missing data source's name.
    /// @param names   The names of the data sources the reader can use.
    /// @return Up to [#MAX_LIKE] of them.
    static List<String> likeNamed(final String missing, final Collection<String> names) {
        final String wanted = letters(missing);
        if (wanted.length() < 3 || names == null) {
            return List.of();
        }
        final int maxEdits = Math.max(1, wanted.length() / 5);
        final List<String> prefixed = new ArrayList<>();
        final List<String> near = new ArrayList<>();
        for (final String name : names) {
            final String other = letters(name);
            if (other.length() < 3 || other.equals(wanted)) {
                continue;
            }
            if (other.startsWith(wanted) || wanted.startsWith(other)) {
                prefixed.add(name);
            } else if (edits(wanted, other) <= maxEdits) {
                near.add(name);
            }
        }
        prefixed.sort(Comparator.comparingInt((String name) -> Math.abs(letters(name).length() - wanted.length()))
                .thenComparing(Comparator.naturalOrder()));
        near.sort(Comparator.comparingInt((String name) -> edits(wanted, letters(name)))
                .thenComparing(Comparator.naturalOrder()));
        final List<String> out = new ArrayList<>(prefixed);
        out.addAll(near);
        return out.stream().limit(MAX_LIKE).toList();
    }

    private static String letters(final String name) {
        return NullSafe.string(name).toLowerCase(Locale.ROOT).replaceAll("[^a-z0-9]", "");
    }

    // The fewest single-letter insertions, deletions and substitutions turning one into the other.
    private static int edits(final String a, final String b) {
        int[] previous = new int[b.length() + 1];
        for (int j = 0; j <= b.length(); j++) {
            previous[j] = j;
        }
        for (int i = 1; i <= a.length(); i++) {
            final int[] current = new int[b.length() + 1];
            current[0] = i;
            for (int j = 1; j <= b.length(); j++) {
                final int substitution = previous[j - 1] + (a.charAt(i - 1) == b.charAt(j - 1)
                        ? 0
                        : 1);
                current[j] = Math.min(substitution, Math.min(previous[j], current[j - 1]) + 1);
            }
            previous = current;
        }
        return previous[b.length()];
    }

    // The fields an object of a call's arguments names: its fields, by, field and where conditions' fields.
    private static List<String> fieldsOf(final Map<?, ?> node) {
        final List<String> fields = new ArrayList<>();
        for (final String key : List.of("fields", "by")) {
            if (node.get(key) instanceof final List<?> list) {
                list.stream().filter(String.class::isInstance).map(String.class::cast).forEach(fields::add);
            }
        }
        if (node.get("field") instanceof final String field) {
            fields.add(field);
        }
        if (node.get("where") instanceof final List<?> conditions) {
            for (final Object condition : conditions) {
                if (condition instanceof final Map<?, ?> map && map.get("field") instanceof final String field) {
                    fields.add(field);
                }
            }
        }
        return fields;
    }

    // ------------------------------------------------------------------------------------------------
    // Suggestions

    private static void vagueSteps(final Skill skill, final Facts facts, final List<Finding> findings) {
        for (final Step step : skill.steps()) {
            if (step.number() == 0 || !step.calls().isEmpty()) {
                continue;
            }
            final Matcher named = TOOL_NAME.matcher(step.text());
            boolean namesTool = false;
            while (named.find() && !namesTool) {
                namesTool = facts.tool(named.group(1)).isPresent();
            }
            if (!namesTool) {
                final Optional<String> tool = facts.closestByPurpose(words(step.text()));
                findings.add(Finding.suggestion("vague_step", "Step " + step.number() + " names no tool and has "
                                                              + "no example call, so it may be done differently "
                                                              + "each time.",
                        tool.map(name -> "Say how, e.g. with " + example(name, facts) + ".")
                                .orElse("Say which tool does it, with an example call.")));
            }
        }
    }

    private static void hardCodedValues(final Skill skill, final List<Finding> findings) {
        final String asked = String.join(" ", skill.whenToUse()).toLowerCase(Locale.ROOT);
        final Set<String> seen = new HashSet<>();
        for (final ExampleCall call : skill.calls()) {
            walkValues(call.arguments(), value -> {
                if (hasStandIn(value) || !seen.add(value)) {
                    return;
                }
                final Matcher date = ISO_DATE.matcher(value);
                if (date.find()) {
                    findings.add(Finding.suggestion("hard_coded_value", "Step " + call.step() + " has the time '"
                                                                        + date.group() + "' written in.",
                            "Make the period a parameter (e.g. '- days (default 7): ...' and "
                            + "\"time_from\": \"day()-{days}d\")."));
                    return;
                }
                for (final String quoted : quotedLiterals(value)) {
                    if (quoted.length() > 2 && asked.contains(quoted.toLowerCase(Locale.ROOT))) {
                        findings.add(hardCoded(call, quoted));
                    }
                }
                if (value.length() > 2 && !value.contains(" ") && asked.contains(value.toLowerCase(Locale.ROOT))) {
                    findings.add(hardCoded(call, value));
                }
            });
        }
    }

    private static Finding hardCoded(final ExampleCall call, final String value) {
        return Finding.suggestion("hard_coded_value", "Step " + call.step() + " has '" + value + "' written in, "
                                                      + "which the 'When to use' phrasings ask about: it varies "
                                                      + "with the question.",
                "Make it a parameter: '- <name> (required): ...' and {<name>} in place of '" + value + "'.");
    }

    private static void charts(final Skill skill, final List<Finding> findings) {
        final String text = skill.output() + "\n" + NullSafe.string(skill.sections().get(SkillDoc.STEPS));
        final Set<String> kinds = new LinkedHashSet<>();
        final Matcher mermaid = MERMAID.matcher(text);
        while (mermaid.find()) {
            if (!CHAT_CHART.equalsIgnoreCase(mermaid.group(1))) {
                kinds.add(mermaid.group(1));
            }
        }
        final String output = skill.output().toLowerCase(Locale.ROOT);
        if (output.contains("chat") && !output.contains("dashboard")) {
            final Matcher chart = CHART_WORDS.matcher(skill.output());
            while (chart.find()) {
                if (chart.group(2) != null || chart.group(1).toLowerCase(Locale.ROOT).contains("map")) {
                    kinds.add(chart.group().strip());
                }
            }
        }
        for (final String kind : kinds) {
            findings.add(Finding.suggestion("chart_outside_subset", "Its output is a " + kind + " in the chat, but "
                                                                    + "the chat draws only timelines (" + CHAT_CHART
                                                                    + ").",
                    "Make it a dashboard ('## Output' saying so), or a timeline where that shows the same."));
        }
    }

    private static void whenToUse(final Skill skill, final List<Finding> findings) {
        final long words = skill.whenToUse().stream().mapToLong(line -> words(line).size()).sum();
        if (skill.whenToUse().size() < MIN_PHRASINGS || words < 6) {
            findings.add(Finding.suggestion("thin_when_to_use", "Its 'When to use' has " + skill.whenToUse().size()
                                                                + " phrasing(s): it is what the agent matches a "
                                                                + "question against.",
                    "List at least " + MIN_PHRASINGS + " ways people ask for it, in their words, under '## When to "
                    + "use'."));
        }
    }

    private static void nearDuplicates(final Skill skill, final Facts facts, final List<Finding> findings) {
        final Set<String> own = words(skill.name() + " " + skill.description());
        for (final OtherSkill other : facts.otherSkills()) {
            if (other.name().equalsIgnoreCase(skill.name()) && other.isSame()) {
                continue;
            }
            final double alike = alike(own, words(other.name() + " " + other.description()));
            if (alike >= NEAR_DUPLICATE) {
                findings.add(Finding.suggestion("near_duplicate", "It is much like '" + other.name() + "' (in "
                                                                  + other.folder() + ").",
                        "Merge them, or say in each description how they differ."));
            }
        }
    }

    private static void usage(final Skill skill, final Facts facts, final List<Finding> findings) {
        final SkillUsage.Counts counts = facts.usage(skill.name());
        if (counts == null) {
            return;
        }
        if (counts.offered() >= OFTEN_OFFERED && counts.chosen() == 0) {
            findings.add(Finding.suggestion("offered_never_chosen", "It was offered for " + counts.offered()
                                                                    + " of your questions and never chosen.",
                    "Its description or 'When to use' may mislead: say more exactly what it does and when."));
        }
        if (!counts.askedNotOffered().isEmpty()) {
            findings.add(Finding.suggestion("asked_not_offered", "It was asked for by name " + counts
                    .askedNotOffered().size() + " time(s) when its description and 'When to use' didn't match the "
                                                                 + "question, e.g. '" + counts.askedNotOffered()
                                                                         .getFirst() + "'.",
                    "Add how they asked to '## When to use'."));
        }
    }

    // ------------------------------------------------------------------------------------------------
    // Helpers

    /// @param text Some text.
    /// @return Its words of three letters or more, in lower case, without common ones.
    static Set<String> words(final String text) {
        final Set<String> words = new LinkedHashSet<>();
        final Matcher matcher = WORD.matcher(NullSafe.string(text));
        while (matcher.find()) {
            final String word = matcher.group().toLowerCase(Locale.ROOT);
            if (word.length() > 2 && !STOP_WORDS.contains(word)) {
                words.add(word);
            }
        }
        return words;
    }

    /// @return How alike two sets of words are: those shared over all of them, 0 to 1.
    static double alike(final Set<String> a, final Set<String> b) {
        if (a.isEmpty() || b.isEmpty()) {
            return 0;
        }
        final Set<String> shared = new HashSet<>(a);
        shared.retainAll(b);
        final Set<String> all = new HashSet<>(a);
        all.addAll(b);
        return (double) shared.size() / all.size();
    }

    private static boolean isStandIn(final Object value) {
        return value instanceof final String text
               && (SkillDoc.PARAMETER_USE.matcher(text.strip()).matches()
                   || SkillDoc.PLACEHOLDER.matcher(text.strip()).matches());
    }

    private static boolean hasStandIn(final String text) {
        return SkillDoc.PARAMETER_USE.matcher(text).find() || SkillDoc.PLACEHOLDER.matcher(text).find();
    }

    private static List<String> quotedLiterals(final String text) {
        final List<String> literals = new ArrayList<>();
        final Matcher matcher = Pattern.compile("'([^']+)'|\"([^\"]+)\"").matcher(text);
        while (matcher.find()) {
            literals.add(first(matcher.group(1), matcher.group(2)));
        }
        return literals;
    }

    private static String first(final String... values) {
        for (final String value : values) {
            if (value != null) {
                return value;
            }
        }
        return "";
    }

    private static String join(final String path, final String key) {
        return path.isEmpty()
                ? key
                : path + "." + key;
    }

    private static Optional<String> closestTool(final String name, final Facts facts) {
        final Set<String> parts = Set.of(name.toLowerCase(Locale.ROOT).split("_"));
        return facts.toolNames().stream()
                .filter(candidate -> Set.of(candidate.split("_")).stream().anyMatch(parts::contains))
                .max(Comparator.comparingDouble(candidate -> alike(parts, Set.of(candidate.split("_")))));
    }

    private static String example(final String tool, final Facts facts) {
        final Map<String, Object> arguments = new LinkedHashMap<>();
        facts.tool(tool).ifPresent(definition -> NullSafe.list(definition.parameters().required())
                .forEach(required -> arguments.put(required, "...")));
        final Map<String, Object> call = new LinkedHashMap<>();
        call.put("tool", tool);
        call.put("arguments", arguments);
        return JsonUtil.writeValueAsString(call, false);
    }

    @SuppressWarnings("unchecked")
    private static void walk(final Object value, final Consumer<Map<String, Object>> visitor) {
        if (value instanceof final Map<?, ?> map) {
            visitor.accept((Map<String, Object>) map);
            map.values().forEach(child -> walk(child, visitor));
        } else if (value instanceof final List<?> list) {
            list.forEach(child -> walk(child, visitor));
        }
    }

    private static void walkValues(final Object value, final Consumer<String> visitor) {
        if (value instanceof final Map<?, ?> map) {
            map.values().forEach(child -> walkValues(child, visitor));
        } else if (value instanceof final List<?> list) {
            list.forEach(child -> walkValues(child, visitor));
        } else if (value instanceof final String text) {
            visitor.accept(text);
        }
    }


    // --------------------------------------------------------------------------------


    /// What the checks need of Stroom, as the reader sees it.
    interface Facts {

        /// @param name A tool's name.
        /// @return Its definition, if it is a tool (a group's `activate_` tool counts, with any arguments).
        Optional<ToolDefinition> tool(String name);

        /// @return The names of the tools.
        Set<String> toolNames();

        /// @param name A tool's name.
        /// @return True if the reader's tool policies allow it.
        boolean allowed(String name);

        /// @param dataSource A data source's name or uuid.
        /// @return Whether the reader can Use it (it exists), and its fields.
        DataSource dataSource(String dataSource);

        /// @param name A data source's name that the reader can't use.
        /// @return The data sources they can use named like it ([SkillChecks#likeNamed(String, Collection)]); none by
        /// default.
        default List<String> dataSourcesLike(final String name) {
            return List.of();
        }

        /// @param words A step's words.
        /// @return The tool whose description shares most of them, if any does.
        Optional<String> closestByPurpose(Set<String> words);

        /// @return The other skills the reader can read, for near-duplicates.
        List<OtherSkill> otherSkills();

        /// @param skill A skill's name.
        /// @return How it was used in the reader's chats, or null if that isn't known.
        SkillUsage.Counts usage(String skill);

        /// @param entries A timeline skill's Event chains entries, of data sources the reader can use.
        /// @param given   The fields the skill's own timeline calls give (its user field first).
        /// @return What recent data says is wrong with them (types not seen, a key not held, a pair no longer
        /// alternating); none by default.
        default List<String> eventChains(final List<EventChains.Entry> entries,
                                         final TimelineChainCheck.GivenFields given) {
            return List.of();
        }

        /// @return Finds the index an Accounts identity line refers to; [IdentityIndexes#NONE] by default (not
        /// checked).
        default IdentityIndexes identityIndexes() {
            return IdentityIndexes.NONE;
        }

        /// @param skill         The skill's name.
        /// @param timelineCalls Its timeline calls' arguments.
        /// @return Where its timeline would read, or its recent runs did read, the Events XML or trace streams
        /// rather than read the indexes' fields; nothing by default.
        default TimelineReads timelineReads(final String skill, final List<Map<String, Object>> timelineCalls) {
            return TimelineReads.NONE;
        }
    }

    /// Where a timeline skill reads other than its indexes' fields.
    ///
    /// @param planned What its sources' fields say a run would read so, a note each ([TimelineReadNotes#planned]).
    /// @param seen    What its recent runs in the reader's chats read so, or null if not known.
    record TimelineReads(List<String> planned, TimelineReadNotes.Seen seen) {

        /// Nothing known.
        static final TimelineReads NONE = new TimelineReads(List.of(), null);

        /// Copies the list.
        TimelineReads {
            planned = List.copyOf(NullSafe.list(planned));
        }
    }

    /// A data source an example call names.
    ///
    /// @param usable True if it exists and the reader can Use it.
    /// @param fields Its fields, or null if they aren't known.
    record DataSource(boolean usable, Set<String> fields) {

    }

    /// Another skill, as the checks compare it.
    ///
    /// @param name        Its name.
    /// @param description Its description.
    /// @param folder      Its folder.
    /// @param isSame      True if it is the skill being checked itself.
    record OtherSkill(String name, String description, String folder, boolean isSame) {

    }

    /// Problem or suggestion.
    enum Kind {
        PROBLEM,
        SUGGESTION
    }

    /// A problem or suggestion, with its proposed fix.
    ///
    /// @param kind    Which.
    /// @param rule    The rule, e.g. `unknown_tool`.
    /// @param message What was found.
    /// @param fix     The proposed fix.
    record Finding(Kind kind, String rule, String message, String fix) {

        static Finding problem(final String rule, final String message, final String fix) {
            return new Finding(Kind.PROBLEM, rule, message, fix);
        }

        static Finding suggestion(final String rule, final String message, final String fix) {
            return new Finding(Kind.SUGGESTION, rule, message, fix);
        }
    }


    /// A step's write of a findings file.
    ///
    /// @param columns The columns it writes, or none where they can't be told from the call.
    private record FindingsWrite(List<String> columns) {

    }
}

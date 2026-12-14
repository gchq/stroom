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

import stroom.ai.api.AiService;
import stroom.ai.impl.BuiltInToolsTestWiring;
import stroom.ai.impl.tools.AbstractBuiltInTool;
import stroom.ai.impl.tools.ToolDefinition;
import stroom.ai.impl.tools.ToolSchema;
import stroom.ai.impl.tools.ToolSchema.ArraySchema;
import stroom.ai.impl.tools.ToolSchema.ObjectSchema;
import stroom.ai.impl.tools.instructions.IdentityIndexes;
import stroom.ai.impl.tools.instructions.IdentityLine;
import stroom.ai.impl.tools.skills.SkillChecks.DataSource;
import stroom.ai.impl.tools.skills.SkillChecks.Finding;
import stroom.ai.impl.tools.skills.SkillChecks.Kind;
import stroom.ai.impl.tools.skills.SkillChecks.OtherSkill;
import stroom.ai.impl.tools.skills.SkillDoc.Skill;
import stroom.ai.impl.tools.timeline.EventChains;
import stroom.ai.impl.tools.timeline.TimelineChainCheck;
import stroom.ai.impl.tools.timeline.TimelineReadNotes;

import org.junit.jupiter.api.Test;
import org.mockito.Mockito;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.Set;

import static org.assertj.core.api.Assertions.assertThat;

class TestSkillChecks {

    // What every old timeline name's fix ends with.
    private static final String FIX_END = " (the timeline's tiers are themes, tasks, activities and events, from "
                                          + "the broadest): propose_skill with the step changed.";

    private static final ToolDefinition SEARCH = ToolDefinition.builder()
            .name("search_events")
            .description("Searches the events in an index for conditions on its fields.")
            .parameters(ObjectSchema.builder()
                    .addStringProperty("index", "The index.")
                    .addIntegerProperty("limit", "Hits.")
                    .addBooleanProperty("all_streams", "All.")
                    .addProperty("where", ArraySchema.builder().items(ObjectSchema.builder()
                            .addStringProperty("field", "The field.")
                            .addStringProperty("value", "The value.")
                            .addEnumProperty("condition", List.of("EQUALS", "CONTAINS"), "How.")
                            .required("field")
                            .build()).build())
                    .addProperty("fields", AbstractBuiltInTool.stringArraySchema("Fields."))
                    .required("index")
                    .build())
            .build();
    private static final ToolDefinition RUN = ToolDefinition.builder()
            .name("run_stroomql")
            .description("Runs a StroomQL query.")
            .parameters(ObjectSchema.builder().addStringProperty("query", "The query.").required("query").build())
            .build();
    private static final ToolDefinition CONFIG = ToolDefinition.builder()
            .name("config_properties")
            .description("Reads configuration properties.")
            .parameters(ObjectSchema.builder().build())
            .build();

    private final List<OtherSkill> others = new ArrayList<>();
    private final Map<String, SkillUsage.Counts> usage = new LinkedHashMap<>();

    @Test
    void aTimelineSkillsEventChainsAreCheckedLineIndexAndRecentData() {
        final Skill skill = SkillDoc.parse("""
                # User activity timeline

                Builds a timeline of one user's activity.

                ## Steps

                1. Build it.

                ## Event chains

                - Proxy: pair Tun-Ascend -> Tun-Recede by Tunnel/Id
                - Gone: Lock-Workstation is idle
                - Proxy: tunnels come and go
                """).skills().getFirst();
        final List<List<String>> checked = new ArrayList<>();
        final SkillChecks.Facts permissive = SkillTestFacts.permissive();
        final SkillChecks.Facts facts = new DelegatingFacts(permissive) {
            @Override
            public DataSource dataSource(final String dataSource) {
                return new DataSource("Proxy".equals(dataSource), null);
            }

            @Override
            public List<String> eventChains(final List<EventChains.Entry> entries,
                                            final TimelineChainCheck.GivenFields given) {
                checked.add(entries.stream().map(EventChains.Entry::line).toList());
                return List.of("'Proxy: pair Tun-Ascend -> Tun-Recede by Tunnel/Id' no longer alternates: 40% of 5 "
                               + "key(s) in the last 7 days.");
            }
        };

        final List<Finding> findings = SkillChecks.check(skill, null, facts).stream()
                .filter(finding -> "event_chains".equals(finding.rule()))
                .toList();

        assertThat(findings).extracting(Finding::message).containsExactlyInAnyOrder(
                "Event chains line '- Proxy: tunnels come and go' isn't an entry, so the timeline leaves it out.",
                "Event chains name 'Gone', which isn't a data source you can use.",
                "'Proxy: pair Tun-Ascend -> Tun-Recede by Tunnel/Id' no longer alternates: 40% of 5 key(s) in the "
                + "last 7 days.");
        assertThat(findings).allSatisfy(finding -> assertThat(finding.kind()).isEqualTo(Kind.PROBLEM));
        // Only the usable source's entries are checked against its data.
        assertThat(checked).containsExactly(List.of("- Proxy: pair Tun-Ascend -> Tun-Recede by Tunnel/Id"));
    }

    @Test
    void aSkillsChainLinesAreCheckedForTheirIndexAndAScreenUnderTheSkill() {
        final String chains = """

                ## Event chains

                - Proxy: chain collect -> package -> upload within 1h
                - Gone: chain usb_mount -> file_copy within 30m
                - Proxy: chain upload within 1h
                """;
        final SkillChecks.Facts facts = new DelegatingFacts(SkillTestFacts.permissive()) {
            @Override
            public DataSource dataSource(final String dataSource) {
                return new DataSource("Proxy".equals(dataSource), null);
            }
        };
        final Skill unscreened = SkillDoc.parse("""
                # Staging chains

                Finds staging chains.

                ## Steps

                1. Look.
                """ + chains).skills().getFirst();
        final Skill screened = SkillDoc.parse("""
                # Staging chains

                Finds staging chains.

                ## Steps

                1. Screen everyone:
                   ```json
                   {"tool": "compare_activity", "arguments": {"scope": "population", "skill": "Staging chains"}}
                   ```
                """ + chains).skills().getFirst();

        final List<String> without = SkillChecks.check(unscreened, null, facts).stream()
                .filter(finding -> "event_chains".equals(finding.rule()))
                .map(Finding::message)
                .toList();
        final List<String> with = SkillChecks.check(screened, null, facts).stream()
                .filter(finding -> "event_chains".equals(finding.rule()))
                .map(Finding::message)
                .toList();

        assertThat(without).containsExactlyInAnyOrder(
                "Event chains line '- Proxy: chain upload within 1h' isn't an entry, so the timeline leaves it out.",
                "Event chains line 'Gone: chain usb_mount -> file_copy within 30m' names 'Gone', which isn't a "
                + "data source you can use.",
                "The skill's chains are counted only by a population screen run under it, and no compare_activity "
                + "step names the skill.");
        assertThat(with).hasSize(2).noneMatch(message -> message.startsWith("The skill's chains"));
    }

    @Test
    void aFindingsStepWhoseInputLosesTheEventsIdsIsAProblem() {
        final String header = """
                # Data moved

                Finds data moved.

                ## Steps

                """;
        final String grouped = """
                1. Spans:
                   ```json
                   {"tool": "table", "arguments": {"path": "/outputs/timelines/{user}/events.csv",
                    "group_by": ["span"], "aggregates": [{"function": "sum", "column": "BytesOut",
                    "as": "bytes_out"}%s], "out": "/outputs/s/spans.csv"}}
                   ```
                2. Findings:
                   ```json
                   {"tool": "table", "arguments": {"path": "/outputs/s/spans.csv",
                    "eval": [{"as": "evidence", "expression": "${events}"}], "select": ["indicator", "person",
                    "time", "end", "source", "evidence", "why", "confidence", "skill"],
                    "out": "/outputs/s/skill-findings.csv"}}
                   ```

                ## Output

                The skill-findings.csv.
                """;
        final Skill dropped = SkillDoc.parse(header + grouped.formatted("")).skills().getFirst();
        final Skill kept = SkillDoc.parse(header + grouped.formatted(", {\"expression\": \"joining(concat("
                                                                     + "${StreamId}, ':', ${EventId}), ';', 50)\", "
                                                                     + "\"as\": \"events\"}")).skills().getFirst();
        final Skill constant = SkillDoc.parse(header + """
                1. Findings:
                   ```json
                   {"tool": "table", "arguments": {"path": "/outputs/timelines/{user}/periods.csv",
                    "eval": [{"as": "evidence", "expression": "''"}], "select": ["indicator", "person", "time",
                    "end", "source", "evidence", "why", "confidence", "skill"],
                    "out": "/outputs/s/skill-findings.csv"}}
                   ```
                2. An absence:
                   ```json
                   {"tool": "write_file", "arguments": {"path": "/outputs/s/skill-findings.csv",
                    "content": "indicator,person,time,end,source,evidence,why,confidence,skill\\nno_badge,{user},,,\
                Site,,never badged,low,s\\n"}}
                   ```

                ## Output

                The skill-findings.csv.
                """).skills().getFirst();

        assertThat(evidence(dropped)).containsExactly("Step 2 writes skill-findings.csv, but step 1 groups its input "
                                                      + "by span with no aggregate of the events' StreamId and "
                                                      + "EventId as events, and every finding must cite its "
                                                      + "evidence.");
        assertThat(evidence(kept)).isEmpty();
        assertThat(evidence(constant)).containsExactly("Step 1 writes skill-findings.csv, but its evidence is the "
                                                       + "constant '', and every finding must cite its evidence.",
                "Step 2 writes skill-findings.csv, but a row of its content cites no evidence, and every finding "
                + "must cite its evidence.");
    }

    @Test
    void aChainAcrossIndexesHasEachStepsIndexChecked() {
        final SkillChecks.Facts facts = new DelegatingFacts(SkillTestFacts.permissive()) {
            @Override
            public DataSource dataSource(final String dataSource) {
                return new DataSource(List.of("Proxy", "Endpoint").contains(dataSource), null);
            }
        };
        final Skill skill = SkillDoc.parse("""
                # Staging chains

                Finds staging chains.

                ## Steps

                1. Screen everyone:
                   ```json
                   {"tool": "compare_activity", "arguments": {"scope": "population", "skill": "Staging chains"}}
                   ```

                ## Event chains

                - any: chain Endpoint:collect -> Gone:package -> Proxy:upload within 1h
                - any: chain Endpoint:collect -> Proxy:upload within 1h
                """).skills().getFirst();

        final List<String> found = SkillChecks.check(skill, null, facts).stream()
                .filter(finding -> "event_chains".equals(finding.rule()))
                .map(Finding::message)
                .toList();

        assertThat(found).containsExactly("Event chains line 'any: chain Endpoint:collect -> Gone:package -> "
                                          + "Proxy:upload within 1h' names 'Gone' as a step's index, which isn't a "
                                          + "data source you can use.");
    }

    @Test
    void aStepNamingATimelinesViewLanesTableFileOrColumnByItsOldNameIsAProblemWithTheNewOne() {
        // Renamed by the user 2026-11-29: the tiers are themes, tasks, activities and events, from the broadest.
        final Skill skill = SkillDoc.parse("""
                # Working on

                What a user was working on.

                ## Steps

                1. Build the timeline:
                   ```json
                   {"tool": "activity_timeline",
                    "arguments": {"entity": "{user}", "view": "activities", "lanes": "activity"}}
                   ```
                2. Count each theme's events in /outputs/timelines/{user}/activities.csv:
                   ```json
                   {"tool": "table",
                    "arguments": {"path": "/outputs/timelines/{user}/events.csv", "group_by": ["activity"]}}
                   ```
                3. Draw the spans by activity_label from activity-levels.csv, then put it on a dashboard:
                   ```json
                   {"tool": "propose_timeline_dashboard", "arguments": {"entity": "{user}", "table": "activities"}}
                   ```
                4. Build the detail view:
                   ```json
                   {"tool": "activity_timeline", "arguments": {"entity": "{user}", "view": "detail"}}
                   ```
                5. Build the actions view:
                   ```json
                   {"tool": "activity_timeline", "arguments": {"entity": "{user}", "view": "actions"}}
                   ```
                6. Count each task's events:
                   ```json
                   {"tool": "table",
                    "arguments": {"path": "/outputs/timelines/{user}/events.csv", "group_by": ["merged"]}}
                   ```
                """).skills().getFirst();

        final List<Finding> findings = SkillChecks.check(skill, null, SkillTestFacts.permissive()).stream()
                .filter(finding -> "old_timeline_name".equals(finding.rule()))
                .toList();

        assertThat(findings).extracting(Finding::message).containsExactly(
                "Step 1 names the timeline's view 'activities', as an older Stroom named it.",
                "Step 1 names the timeline's lanes 'activity', as an older Stroom named it.",
                "Step 2 names the timeline's column 'activity', as an older Stroom named it.",
                "Step 2 names the timeline's table 'activities.csv', as an older Stroom named it.",
                "Step 3 names the timeline's table 'activities', as an older Stroom named it.",
                "Step 3 names the timeline's table 'activity-levels.csv', as an older Stroom named it.",
                "Step 3 names the timeline's column 'activity_label', as an older Stroom named it.",
                "Step 4 names the timeline's view 'detail', as an older Stroom named it.",
                "Step 5 names the timeline's view 'actions', as an older Stroom named it.",
                "Step 6 names the timeline's column 'merged', as an older Stroom named it.");
        assertThat(findings).extracting(Finding::fix).containsExactly(
                "Use 'levels' instead" + FIX_END, "Use 'theme' instead" + FIX_END, "Use 'theme' instead" + FIX_END,
                "Use 'themes.csv' instead" + FIX_END, "Use 'levels' instead" + FIX_END,
                "Use 'levels.csv' instead" + FIX_END, "Use 'theme_label' instead" + FIX_END,
                "Use 'spans' instead" + FIX_END, "Use 'spans' instead" + FIX_END, "Use 'task' instead" + FIX_END);
        assertThat(findings).allSatisfy(finding -> assertThat(finding.kind()).isEqualTo(Kind.PROBLEM));
    }

    @Test
    void aStepNamingTheNewNamesOrTheWordActivityInPassingIsNotFlagged() {
        final Skill skill = SkillDoc.parse("""
                # Working on

                What a user was working on, from their activity.

                ## Steps

                1. Build the timeline, then compare_activity for the user's activity over the period:
                   ```json
                   {"tool": "activity_timeline",
                    "arguments": {"entity": "{user}", "view": "levels", "lanes": "theme"}}
                   ```
                2. Count each theme's events in daily-activity.csv and themes.csv:
                   ```json
                   {"tool": "table",
                    "arguments": {"path": "/outputs/timelines/{user}/events.csv", "group_by": ["theme", "task"],
                                  "title": "Each theme's activity"}}
                   ```
                3. Put the levels on a dashboard:
                   ```json
                   {"tool": "propose_timeline_dashboard", "arguments": {"entity": "{user}", "table": "levels"}}
                   ```
                4. Query the activity index:
                   ```json
                   {"tool": "run_stroomql", "arguments": {"query": "from activity select activity"}}
                   ```
                5. Build the spans view:
                   ```json
                   {"tool": "activity_timeline", "arguments": {"entity": "{user}", "view": "spans"}}
                   ```
                """).skills().getFirst();

        assertThat(SkillChecks.check(skill, null, SkillTestFacts.permissive()))
                .noneMatch(finding -> "old_timeline_name".equals(finding.rule()));
    }

    @Test
    void aSkillsScoringLinesTheToolsCantReadOrThatTurnAGuardOffAreProblems() {
        final Skill skill = SkillDoc.parse("""
                # Leaver review

                Reviews a leaver.

                ## Steps

                1. Compare:
                   ```json
                   {"tool": "compare_activity", "arguments": {"skill": "Leaver review", "person": "p1"}}
                   ```

                ## Scoring

                - threshold: 2
                - features: volume, rhythm
                - leave: off
                """).skills().getFirst();

        final List<Finding> findings = SkillChecks.check(skill, null, SkillTestFacts.permissive()).stream()
                .filter(finding -> "scoring".equals(finding.rule()))
                .toList();

        assertThat(findings).extracting(Finding::message).containsExactly(
                "Scoring line '- threshold: 2' is under the least threshold of 2.5 (chance departures would read as "
                + "indicators): give 2.5 or more, so compare_activity leaves it out.",
                "Scoring line '- leave: off' would change a guard (leave): the guards (leave, data gaps, quiet runs, "
                + "source-wide change, population-wide change, coverage, exclusions watched) always apply and a "
                + "skill only adds to them, so compare_activity leaves it out.");
        assertThat(findings).allSatisfy(finding -> assertThat(finding.kind()).isEqualTo(Kind.PROBLEM));
        assertThat(findings.getFirst().fix()).contains("'- threshold: <z>' (at least 2.5)");
    }

    @Test
    void aTemplatesScoringLineStillToFillIsAPlaceholderToFillNotALineTheToolsCantRead() {
        final Skill skill = SkillDoc.parse("""
                # Print volume

                Reviews a person's printing.

                ## Steps

                1. Compare:
                   ```json
                   {"tool": "compare_activity", "arguments": {"skill": "Print volume", "person": "p1"}}
                   ```

                ## Scoring

                - working hours: [[the site's working days and hours, e.g. Mon-Fri 08:00-18:00]]
                - threshold: 2
                """).skills().getFirst();

        final List<Finding> findings = SkillChecks.check(skill, null, SkillTestFacts.permissive());

        // The line to fill is said once, as a placeholder; a line that is wrong is still said.
        assertThat(findings).filteredOn(finding -> "scoring".equals(finding.rule())).extracting(Finding::message)
                .singleElement().asString().startsWith("Scoring line '- threshold: 2' is under the least threshold");
        assertThat(findings).filteredOn(finding -> "unfilled_placeholder".equals(finding.rule())).hasSize(1);
    }

    @Test
    void aSkillWithScoringWhoseCompareStepDoesntNameItIsAProblem() {
        final Skill skill = SkillDoc.parse("""
                # Leaver review

                Reviews a leaver.

                ## Steps

                1. Compare:
                   ```json
                   {"tool": "compare_activity", "arguments": {"person": "p1"}}
                   ```

                ## Scoring

                - threshold: 4.5
                """).skills().getFirst();

        final List<Finding> findings = SkillChecks.check(skill, null, SkillTestFacts.permissive()).stream()
                .filter(finding -> "scoring".equals(finding.rule()))
                .toList();

        assertThat(findings).singleElement().satisfies(finding -> {
            assertThat(finding.message()).contains("doesn't name the skill");
            assertThat(finding.fix()).isEqualTo("Add \"skill\": \"Leaver review\" to each compare_activity call.");
        });
    }

    @Test
    void aSkillsAccountsLinesTheToolsCantReadAreProblems() {
        final Skill skill = SkillDoc.parse("""
                # Privileged use

                Looks at one person's admin accounts.

                ## Steps

                1. Build it.

                ## Accounts

                - domain CORP: admin {user}_a
                - never: svc_*
                - domain CORP: {user}{user}
                """).skills().getFirst();

        final List<Finding> findings = SkillChecks.check(skill, null, SkillTestFacts.permissive()).stream()
                .filter(finding -> "accounts".equals(finding.rule()))
                .toList();

        assertThat(findings).extracting(Finding::message).containsExactly(
                "Accounts line '- domain CORP: {user}{user}': '{user}{user}' has {user} more than once, so the "
                + "tools leave it out.");
    }

    @Test
    void aSkillsIdentityLineIsResolvedAndOfferedInFull() {
        final Skill skill = SkillDoc.parse("""
                # Contractor review

                Looks at contractors' accounts.

                ## Steps

                1. Build it.

                ## Accounts

                - identity: Contractors, person Persona.Id, accounts Persona.Accounts.Name
                """).skills().getFirst();
        final Skill gone = SkillDoc.parse("""
                # Contractor review

                Looks at contractors' accounts.

                ## Steps

                1. Build it.

                ## Accounts

                - identity: Lucene Index Gone, person P, accounts A
                """).skills().getFirst();
        final SkillChecks.Facts facts = contractorsFacts();

        final List<Finding> offered = SkillChecks.check(skill, null, facts).stream()
                .filter(finding -> "identity_source".equals(finding.rule()))
                .toList();
        final List<Finding> unresolved = SkillChecks.check(gone, null, facts).stream()
                .filter(finding -> "identity_source".equals(finding.rule()))
                .toList();

        assertThat(offered).extracting(Finding::kind).containsExactly(Kind.SUGGESTION);
        assertThat(offered.getFirst().fix()).isEqualTo("Write it as '- identity: Elastic Index Contractors {c-uuid}, "
                                                       + "person Persona.Id, accounts Persona.Accounts.Name'.");
        assertThat(unresolved).extracting(Finding::kind).containsExactly(Kind.PROBLEM);
        assertThat(unresolved.getFirst().message()).contains("No Lucene Index named Gone can be used by you");
    }

    @Test
    void aSkillsFieldsToKeepAreCheckedForTheirSourcesAndTheFieldsTheyHave() {
        final Skill skill = SkillDoc.parse("""
                # User activity timeline

                Builds a timeline of one user's activity.

                ## Steps

                1. Build it.

                ## Fields to keep

                - Proxy: bytes_out, bytes_typo
                - Gone: bytes_out
                - *: anything
                - [[index]]: [[field]]
                - Proxy: ``
                - Proxy: f1, f2, f3, f4, f5, f6, f7, f8, f9, f10, f11
                """).skills().getFirst();
        final SkillChecks.Facts facts = new DelegatingFacts(SkillTestFacts.permissive()) {
            @Override
            public DataSource dataSource(final String dataSource) {
                return new DataSource("Proxy".equals(dataSource), Set.of("bytes_out", "f1", "f2", "f3", "f4", "f5",
                        "f6", "f7", "f8", "f9", "f10", "f11"));
            }
        };

        final List<Finding> findings = SkillChecks.check(skill, null, facts).stream()
                .filter(finding -> "kept_fields".equals(finding.rule()))
                .toList();

        assertThat(findings).extracting(Finding::message).containsExactlyInAnyOrder(
                "Fields to keep line '- Proxy: ``' isn't '- <index>: <field>, <field>', so the timeline leaves it "
                + "out.",
                "Fields to keep names bytes_typo, which 'Proxy' doesn't have, so the timeline can't keep it.",
                "Fields to keep names 'Gone', which isn't a data source you can use.",
                "Fields to keep names 11 fields for 'Proxy'; the timeline keeps at most 10 of a source.");
        assertThat(findings).allSatisfy(finding -> assertThat(finding.kind()).isEqualTo(Kind.PROBLEM));
    }

    @Test
    void aSkillsCharacteriseLinesAreCheckedForWhatTheTimelineReadsAndTheFieldsItsSourcesHave() {
        final Skill skill = SkillDoc.parse("""
                # User activity timeline

                Builds a timeline of one user's activity.

                ## Steps

                1. Build it:
                   ```json
                   {"tool": "activity_timeline", "arguments": {"entity": "{user}", "sources": [{"index": "Proxy", \
                "user": "user"}], "skill": "User activity timeline"}}
                   ```
                2. Again, without the skill:
                   ```json
                   {"tool": "activity_timeline", "arguments": {"entity": "{user}", "sources": [{"index": "Proxy", \
                "user": "user"}]}}
                   ```

                ## Characterise

                - use: url, url_typo, [[field]]
                - transform url: replace /(a*)*/ with x
                - by event type Search: colour url
                - transform EventDetail/*/Action: lowercase
                """).skills().getFirst();
        final SkillChecks.Facts facts = new DelegatingFacts(SkillTestFacts.permissive()) {
            @Override
            public DataSource dataSource(final String dataSource) {
                return new DataSource("Proxy".equals(dataSource), Set.of("url", "user"));
            }
        };

        final List<Finding> findings = SkillChecks.check(skill, null, facts).stream()
                .filter(finding -> "characterise".equals(finding.rule()))
                .toList();

        assertThat(findings).extracting(Finding::message).containsExactlyInAnyOrder(
                "Characterise line '- transform url: replace /(a*)*/ with x': 'replace /(a*)*/ with x' repeats a "
                + "group that repeats itself (e.g. (a+)+), which can take very long, so activity_timeline leaves it "
                + "out.",
                "Characterise line '- by event type Search: colour url': 'colour url' isn't '<role> <field>' (the "
                + "role one of application, title, object, text, action), so activity_timeline leaves it out.",
                "An activity_timeline step doesn't name the skill, so it characterises without this Characterise "
                + "section.",
                "Characterise names url_typo, which none of the data sources its timeline steps read has, so "
                + "activity_timeline passes over it.");
        assertThat(findings).allSatisfy(finding -> assertThat(finding.kind()).isEqualTo(Kind.PROBLEM));
        // No timeline step naming a source: only the lines' form is checked.
        final Skill alone = SkillDoc.parse("""
                # Notes

                Builds a timeline.

                ## Steps

                1. Build it.

                ## Characterise

                - ignore: anything
                """).skills().getFirst();
        assertThat(SkillChecks.check(alone, null, facts)).noneMatch(finding -> "characterise".equals(
                finding.rule()));
    }

    @Test
    void aTimelineSkillsEventChainsAreCheckedByTheFieldsItsOwnTimelineCallGives() {
        final Skill skill = skill("""
                ## Steps

                1. Build it:
                   ```json
                   {"tool": "activity_timeline", "arguments": {"entity": "{user}", "user_field": "UserName", \
                "sources": [{"index": "Proxy", "user": "Account", "host": "Host"}, {"index": "VPN", \
                "user": "{account}"}]}}
                   ```

                ## Event chains

                - Proxy: Lock-Workstation is idle
                - VPN: Tun-Up is active
                """);
        final List<TimelineChainCheck.GivenFields> given = new ArrayList<>();
        final SkillChecks.Facts facts = new DelegatingFacts(SkillTestFacts.permissive()) {
            @Override
            public List<String> eventChains(final List<EventChains.Entry> entries,
                                            final TimelineChainCheck.GivenFields fields) {
                given.add(fields);
                return List.of();
            }
        };

        SkillChecks.check(skill, null, facts);

        // A source's own user field first, then the call's userField; a parameter isn't a field.
        assertThat(given).singleElement().satisfies(fields -> {
            assertThat(fields.users("proxy")).containsExactly("Account", "UserName");
            assertThat(fields.hosts("Proxy")).containsExactly("Host");
            assertThat(fields.users("VPN")).containsExactly("UserName");
            assertThat(fields.users("Elsewhere")).containsExactly("UserName");
        });
    }

    @Test
    void aSkillWhoseOutputNamesFindingsWritesTheirColumns() {
        final String header = "indicator,person,time,end,source,evidence,why,confidence,skill";
        final Skill kept = skill("""
                ## Steps

                1. Write the findings:
                   ```json
                   {"tool": "write_file", "arguments": {"path": "/outputs/skill-findings.csv", "content": "%s\\n"}}
                   ```

                ## Output

                The indicators in skill-findings.csv.
                """.formatted(header));
        assertThat(rules(SkillChecks.check(kept, null, SkillTestFacts.permissive()), Kind.PROBLEM))
                .doesNotContain("findings_columns", "findings_not_written");

        final Skill scored = skill("""
                ## Steps

                1. Rank them:
                   ```json
                   {"tool": "table", "arguments": {"path": "/outputs/x.csv", "select": ["indicator", "person", \
                "score"], "out": "/outputs/skill-findings.csv"}}
                   ```

                ## Output

                The indicators in skill-findings.csv.
                """);
        final List<Finding> found = SkillChecks.check(scored, null, SkillTestFacts.permissive());
        assertThat(found).filteredOn(finding -> "findings_columns".equals(finding.rule())).singleElement()
                .satisfies(finding -> {
                    assertThat(finding.kind()).isEqualTo(Kind.PROBLEM);
                    assertThat(finding.message()).startsWith("Step 1 writes skill-findings.csv, but it lacks time, "
                                                             + "end, source, evidence, why, confidence, skill")
                            .contains("score");
                });

        final Skill unwritten = skill("""
                ## Steps

                1. Look at them.

                ## Output

                A skill-findings.csv of the indicators.
                """);
        assertThat(rules(SkillChecks.check(unwritten, null, SkillTestFacts.permissive()), Kind.PROBLEM))
                .contains("findings_not_written");
    }

    @Test
    void aMissingDataSourcesFixNamesALikelyReplacement() {
        final Skill skill = skill("""
                ## Steps

                1. Count them:
                   ```json
                   {"tool": "run_stroomql", "arguments": {"query": "from Logons where UserId = 'x'"}}
                   ```
                2. Then by index:
                   ```json
                   {"tool": "run_stroomql", "arguments": {"index": "Gone", "query": "select x"}}
                   ```
                """);

        final List<Finding> findings = SkillChecks.check(skill, null, SkillTestFacts.missingDataSource("Logons",
                        List.of("Logons-V2")))
                .stream()
                .filter(finding -> "missing_data_source".equals(finding.rule()))
                .toList();

        assertThat(findings).singleElement().satisfies(finding -> {
            assertThat(finding.message()).contains("query is from 'Logons'");
            assertThat(finding.fix()).contains("Likely replacement: 'Logons-V2'", "the same data");
        });
    }

    @Test
    void dataSourcesNamedLikeAMissingOneStartWithItOrAreAnEditAway() {
        assertThat(SkillChecks.likeNamed("Logons", List.of("Firewall", "Logins", "Logons-V2", "Lo", "Logons",
                "logons_archive", "Proxy logons")))
                .containsExactly("Logons-V2", "logons_archive", "Logins");
        assertThat(SkillChecks.likeNamed("Logons-V2", List.of("Logons"))).containsExactly("Logons");
        assertThat(SkillChecks.likeNamed("ab", List.of("abc", "ab1"))).isEmpty();
        assertThat(SkillChecks.likeNamed("Logons", List.of())).isEmpty();
    }

    @Test
    void aGoodSkillHasNoProblemsOrSuggestions() {
        final List<Finding> findings = check(skill("""
                ## When to use
                - "build a timeline of a user's activity"
                - "what did this user do last week?"

                ## Parameters
                - user (required): the account.
                - days (default 7): how far back.

                ## Steps
                1. Find the events:
                   ```json
                   {"tool": "search_events", "arguments": {"index": "Endpoint", "where": [{"field": "UserId", \
                "value": "{user}"}], "limit": "{days}"}}
                   ```

                ## Output
                A table in the chat."""));

        assertThat(findings).isEmpty();
        assertThat(SkillChecks.describe(findings)).isEqualTo("No problems or suggestions.");
    }

    @Test
    void structureAndParameterProblemsAreFound() {
        final List<Finding> findings = check(SkillDoc.parse("""
                # Broken

                ## Parameters
                - host (required): the host.

                ## Output
                {user}'s table."""
        ).skills().getFirst());

        assertThat(rules(findings, Kind.PROBLEM)).containsExactlyInAnyOrder("no_description", "no_steps",
                "undeclared_parameter", "unused_parameter");
        assertThat(findings).filteredOn(finding -> finding.rule().equals("undeclared_parameter")).singleElement()
                .satisfies(finding -> assertThat(finding.fix()).contains("- user (required)"));
    }

    @Test
    void callsAreCheckedAgainstTheToolsAndTheirSchemas() {
        final List<Finding> findings = check(skill("""
                ## Steps
                1. A tool that isn't one:
                   ```json
                   {"tool": "search_event", "arguments": {}}
                   ```
                2. A tool the policies deny:
                   ```json
                   {"tool": "config_properties", "arguments": {}}
                   ```
                3. Off the schema:
                   ```json
                   {"tool": "search_events", "arguments": {"limt": 3, "limit": "ten", "all_streams": "yes", \
                "where": [{"value": "x", "condition": "LIKE"}]}}
                   ```"""));

        assertThat(rules(findings, Kind.PROBLEM)).contains("unknown_tool", "tool_not_allowed", "call_off_schema");
        assertThat(findings).filteredOn(finding -> finding.rule().equals("unknown_tool")).singleElement()
                .satisfies(finding -> assertThat(finding.fix()).isEqualTo("Did you mean 'search_events'?"));
        assertThat(findings).filteredOn(finding -> finding.rule().equals("call_off_schema")).singleElement()
                .satisfies(finding -> assertThat(finding.message()).contains("'limt' isn't a parameter",
                        "'limit' should be a whole number", "'all_streams' should be true or false",
                        "'where[0].condition' should be one of EQUALS, CONTAINS", "'where[0].field' is required",
                        "'index' is required"));
    }

    @Test
    void aSkillsLogonFormsAndTransformsAreCheckedAgainstTheToolsTheyArePassedTo() {
        final Map<String, ToolDefinition> real = new LinkedHashMap<>();
        new BuiltInToolsTestWiring(Mockito.mock(AiService.class)).tools().forEach(tool -> real.put(
                tool.definition().name(), tool.definition()));
        final SkillChecks.Facts facts = new DelegatingFacts(facts()) {
            @Override
            public Optional<ToolDefinition> tool(final String name) {
                return Optional.ofNullable(real.get(name));
            }

            @Override
            public boolean allowed(final String name) {
                return true;
            }
        };

        final List<Finding> findings = SkillChecks.check(skill("""
                ## Steps
                1. Compare them:
                   ```json
                   {"tool": "compare_activity",
                    "arguments": {"logon_ids": ["{user}"], "logon_forms": ["strip_domains"]}}
                   ```
                2. Their sequences:
                   ```json
                   {"tool": "sequence_query", "arguments": {"logon_ids": ["{user}"], "logon_forms": ["file_name"], \
                "steps": []}}
                   ```
                3. Their timeline:
                   ```json
                   {"tool": "activity_timeline", "arguments": {"entity": "{user}", "logon_forms": ["lowercase"], \
                "sources": [{"index": "Endpoint", "transform": ["lower"]}]}}
                   ```"""), null, facts);

        assertThat(findings).filteredOn(finding -> finding.rule().equals("call_off_schema"))
                .extracting(Finding::message)
                .anySatisfy(message -> assertThat(message).contains("compare_activity",
                        "'logon_forms[0]' should be one of strip_domain, lowercase"))
                .anySatisfy(message -> assertThat(message).contains("sequence_query",
                        "'logon_forms[0]' should be one of strip_domain, lowercase"))
                .anySatisfy(message -> assertThat(message).contains("activity_timeline",
                        "'sources[0].transform[0]' should be one of lowercase, strip_domain, file_name")
                        .doesNotContain("'logon_forms"));
    }

    @Test
    void aSkillsTimelineCallMayReadEachEventsXmlButNotAnUnknownMode() {
        final Map<String, ToolDefinition> real = new LinkedHashMap<>();
        new BuiltInToolsTestWiring(Mockito.mock(AiService.class)).tools().forEach(tool -> real.put(
                tool.definition().name(), tool.definition()));
        final SkillChecks.Facts facts = new DelegatingFacts(facts()) {
            @Override
            public Optional<ToolDefinition> tool(final String name) {
                return Optional.ofNullable(real.get(name));
            }

            @Override
            public boolean allowed(final String name) {
                return true;
            }
        };

        final List<Finding> fits = SkillChecks.check(skill("""
                ## Steps
                1. Their timeline, each event classified from its own XML:
                   ```json
                   {"tool": "activity_timeline", "arguments": {"entity": "{user}", "sources": ["Endpoint"], \
                "read_events_xml": "each"}}
                   ```"""), null, facts);
        final List<Finding> misfits = SkillChecks.check(skill("""
                ## Steps
                1. Their timeline:
                   ```json
                   {"tool": "activity_timeline", "arguments": {"entity": "{user}", "sources": ["Endpoint"], \
                "read_events_xml": "all"}}
                   ```"""), null, facts);

        assertThat(fits).extracting(Finding::rule).doesNotContain("call_off_schema");
        assertThat(misfits).filteredOn(finding -> finding.rule().equals("call_off_schema")).singleElement()
                .satisfies(finding -> assertThat(finding.message()).contains(
                        "'read_events_xml' should be one of as_needed, each"));
    }

    @Test
    void aTimelineSkillThatReadsTheEventsXmlOrTracesStreamsIsGivenSuggestionsNotProblems() {
        final List<List<Map<String, Object>>> asked = new ArrayList<>();
        final SkillChecks.Facts facts = new DelegatingFacts(facts()) {
            @Override
            public SkillChecks.TimelineReads timelineReads(final String skill,
                                                           final List<Map<String, Object>> timelineCalls) {
                asked.add(timelineCalls);
                return new SkillChecks.TimelineReads(List.of("'Endpoint': its feeding pipelines' index plans put "
                                                             + "the host in different fields"),
                        new TimelineReadNotes.Seen(2, 7, Map.of("Endpoint", Set.of("EventDetail/TypeId")), 4, 1,
                                2));
            }
        };

        final List<Finding> findings = SkillChecks.check(skill("""
                ## Steps
                1. Build it:
                   ```json
                   {"tool": "activity_timeline", "arguments": {"entity": "{user}", "sources": ["Endpoint"]}}
                   ```"""), null, facts);

        assertThat(asked).singleElement().satisfies(calls -> assertThat(calls).singleElement()
                .satisfies(call -> assertThat(call).containsEntry("sources", List.of("Endpoint"))));
        assertThat(findings).filteredOn(finding -> finding.rule().startsWith("timeline_read"))
                .allSatisfy(finding -> {
                    assertThat(finding.kind()).isEqualTo(Kind.SUGGESTION);
                    assertThat(finding.fix()).contains("propose_skill", "## Fields", "propose_instructions",
                            "index plan");
                })
                .extracting(Finding::message)
                .containsExactlyInAnyOrder("'Endpoint': its feeding pipelines' index plans put the host in "
                                           + "different fields",
                        "Its last 2 run(s) in your chats read the Events XML of 7 event(s) for what the indexes "
                        + "don't map ('Endpoint': EventDetail/TypeId), and read fields the feeding plans differ on "
                        + "for 7 event(s): 4 by their streams traced to their indexing pipelines, 1 from their "
                        + "Events XML, 2 not read.");
        // A skill with no timeline call isn't asked about.
        asked.clear();
        SkillChecks.check(skill("## Steps\n1. Count them with `table`.\n"), null, facts);
        assertThat(asked).isEmpty();
    }

    @Test
    void aParameterOrPlaceholderFitsAnyType() {
        final List<String> out = new ArrayList<>();

        SkillChecks.schema(Map.of("index", "[[endpoint index]]", "limit", "{days}", "all_streams", "{all}"),
                SEARCH.parameters(), "", out);

        assertThat(out).isEmpty();
    }

    @Test
    void aValueOfAnyOfSeveralFormsFitsIfItFitsOne() {
        // As activity_timeline's sources: an index's name, or a source object.
        final ToolSchema sources = ObjectSchema.builder()
                .addProperty("sources", ArraySchema.builder()
                        .items(ToolSchema.AnyOfSchema.of(null, new ToolSchema.StringSchema(null),
                                ObjectSchema.builder()
                                        .addStringProperty("index", "The index.")
                                        .addStringProperty("user", "Its user field.")
                                        .required("index")
                                        .build()))
                        .build())
                .build();
        final List<String> out = new ArrayList<>();

        SkillChecks.schema(Map.of("sources", List.of("Endpoint", Map.of("index", "Proxy", "user", "UserId"),
                "{index}")), sources, "", out);
        assertThat(out).isEmpty();

        // A number is neither; an object of its kind says what of it doesn't fit.
        SkillChecks.schema(Map.of("sources", List.of(3, Map.of("user", "UserId", "usr", "x"))), sources, "", out);
        assertThat(out).containsExactly("'sources[0]' should be text or an object",
                "'sources[1].usr' isn't a parameter", "'sources[1].index' is required");
    }

    @Test
    void missingDataSourcesAndFieldsAreFound() {
        final List<Finding> findings = check(skill("""
                ## Steps
                1. Search:
                   ```json
                   {"tool": "search_events", "arguments": {"index": "Endpoint", "where": [{"field": "UserNme", \
                "value": "x"}], "fields": ["Host"]}}
                   ```
                2. Query:
                   ```json
                   {"tool": "run_stroomql", "arguments": {"query": "from \\"Gone Index\\" select a"}}
                   ```
                3. A placeholder isn't looked up:
                   ```json
                   {"tool": "run_stroomql", "arguments": {"query": "from \\"[[identity index]]\\" select a"}}
                   ```"""));

        assertThat(findings).filteredOn(finding -> finding.rule().equals("missing_field"))
                .extracting(Finding::message)
                .singleElement().asString().contains("'UserNme'");
        assertThat(findings).filteredOn(finding -> finding.rule().equals("missing_data_source"))
                .extracting(Finding::message)
                .singleElement().asString().contains("'Gone Index'");
        assertThat(rules(findings, Kind.PROBLEM)).contains("unfilled_placeholder");
    }

    @Test
    void anEditByHandIsAProblemOfferedToRecord() {
        final String text = SkillDoc.parse("").withSkill(TestSkillDoc.TIMELINE, new SkillDoc.HistoryEntry(1,
                "2026-11-23", "jsmith", SkillDoc.HOW_AGENT, "User activity timeline", "Created", null));
        final SkillDoc edited = SkillDoc.parse(text + "\nChanged by hand.\n");

        final List<Finding> findings = SkillChecks.check(edited.skills().getFirst(), edited, facts());

        assertThat(findings).filteredOn(finding -> finding.rule().equals("hand_edit")).singleElement()
                .satisfies(finding -> {
                    assertThat(finding.message()).contains("version 1");
                    assertThat(finding.fix()).contains("record");
                });
    }

    @Test
    void suggestionsAreMadeWithFixes() {
        final List<Finding> findings = check(SkillDoc.parse("""
                # Timeline

                Builds a timeline of jsmith's activity.

                ## When to use
                - "timeline of jsmith"

                ## Steps
                1. Search the events:
                   ```json
                   {"tool": "search_events", "arguments": {"index": "Endpoint", "where": [{"field": "UserId", \
                "value": "jsmith"}], "time_from": "2026-11-01"}}
                   ```
                2. Look at what was found in the index's events, and search them again.

                ## Output
                A pie chart in the chat.
                ```mermaid
                pie
                ```"""
        ).skills().getFirst());

        assertThat(rules(findings, Kind.SUGGESTION)).contains("hard_coded_value", "vague_step",
                "chart_outside_subset", "thin_when_to_use");
        assertThat(findings).filteredOn(finding -> finding.rule().equals("vague_step")).singleElement()
                .satisfies(finding -> assertThat(finding.fix()).contains("\"tool\":\"search_events\"",
                        "\"index\":\"...\""));
        assertThat(findings).filteredOn(finding -> finding.rule().equals("hard_coded_value"))
                .extracting(Finding::message)
                .anySatisfy(message -> assertThat(message).contains("'2026-11-01'"))
                .anySatisfy(message -> assertThat(message).contains("'jsmith'"));
        assertThat(findings).filteredOn(finding -> finding.rule().equals("chart_outside_subset"))
                .extracting(Finding::message)
                .anySatisfy(message -> assertThat(message).contains("pie"));
        assertThat(findings.getFirst().kind()).as("problems first").isEqualTo(Kind.PROBLEM);
    }

    @Test
    void aTimelineInTheChatOrAChartOnADashboardIsFine() {
        assertThat(rules(check(skill("""
                ## Steps
                1. Draw it with `run_stroomql`.

                ## Output
                A timeline in the chat (```mermaid gantt), and a pie chart on a dashboard.""")), Kind.SUGGESTION))
                .doesNotContain("chart_outside_subset");
    }

    @Test
    void aNearDuplicateIsPointedOut() {
        others.add(new OtherSkill("User activity timeline", "Builds a timeline of one user's activity over a "
                                                            + "period.", "/Security", false));

        assertThat(rules(check(skill("")), Kind.SUGGESTION)).contains("near_duplicate");
    }

    @Test
    void howItWasUsedIsReported() {
        usage.put("user activity timeline", new SkillUsage.Counts(6, 0, List.of("run the user activity timeline "
                                                                                + "for bob")));

        assertThat(rules(check(skill("")), Kind.SUGGESTION)).contains("offered_never_chosen", "asked_not_offered");
    }

    // A skill named "User activity timeline", with a description, and the sections given.
    private static Skill skill(final String sections) {
        return SkillDoc.parse("# User activity timeline\n\nBuilds a timeline of one user's activity.\n\n" + sections)
                .skills().getFirst();
    }

    private List<Finding> check(final Skill skill) {
        return SkillChecks.check(skill, null, facts());
    }

    // Facts finding one identity index, Contractors.
    private static SkillChecks.Facts contractorsFacts() {
        return new DelegatingFacts(SkillTestFacts.permissive()) {
            @Override
            public IdentityIndexes identityIndexes() {
                return (type, nameOrUuid) -> "Contractors".equals(nameOrUuid)
                        ? List.of(new IdentityIndexes.Candidate(IdentityLine.ELASTIC, "Contractors", "c-uuid",
                        Set.of("Persona.Id", "Persona.Accounts.Name")))
                        : List.of();
            }
        };
    }

    private static List<String> rules(final List<Finding> findings, final Kind kind) {
        return findings.stream().filter(finding -> finding.kind() == kind).map(Finding::rule).toList();
    }

    private SkillChecks.Facts facts() {
        final Map<String, ToolDefinition> tools = Map.of(SEARCH.name(), SEARCH, RUN.name(), RUN, CONFIG.name(),
                CONFIG);
        return new SkillChecks.Facts() {
            @Override
            public Optional<ToolDefinition> tool(final String name) {
                return Optional.ofNullable(tools.get(name));
            }

            @Override
            public Set<String> toolNames() {
                return tools.keySet();
            }

            @Override
            public boolean allowed(final String name) {
                return !CONFIG.name().equals(name);
            }

            @Override
            public DataSource dataSource(final String dataSource) {
                return "Endpoint".equals(dataSource)
                        ? new DataSource(true, Set.of("UserId", "Host", "EventTime"))
                        : new DataSource(false, null);
            }

            @Override
            public Optional<String> closestByPurpose(final Set<String> words) {
                return words.contains("search") || words.contains("index")
                        ? Optional.of(SEARCH.name())
                        : Optional.empty();
            }

            @Override
            public List<OtherSkill> otherSkills() {
                return others;
            }

            @Override
            public SkillUsage.Counts usage(final String skill) {
                return usage.get(skill.toLowerCase(Locale.ROOT));
            }
        };
    }


    // --------------------------------------------------------------------------------


    // Facts that ask another for everything, for a test to change one answer.
    private static class DelegatingFacts implements SkillChecks.Facts {

        private final SkillChecks.Facts delegate;

        DelegatingFacts(final SkillChecks.Facts delegate) {
            this.delegate = delegate;
        }

        @Override
        public Optional<ToolDefinition> tool(final String name) {
            return delegate.tool(name);
        }

        @Override
        public Set<String> toolNames() {
            return delegate.toolNames();
        }

        @Override
        public boolean allowed(final String name) {
            return delegate.allowed(name);
        }

        @Override
        public DataSource dataSource(final String dataSource) {
            return delegate.dataSource(dataSource);
        }

        @Override
        public Optional<String> closestByPurpose(final Set<String> words) {
            return delegate.closestByPurpose(words);
        }

        @Override
        public List<OtherSkill> otherSkills() {
            return delegate.otherSkills();
        }

        @Override
        public SkillUsage.Counts usage(final String skill) {
            return delegate.usage(skill);
        }
    }

    private static List<String> evidence(final Skill skill) {
        return SkillChecks.check(skill, null, SkillTestFacts.permissive()).stream()
                .filter(finding -> "findings_evidence".equals(finding.rule()))
                .map(Finding::message)
                .toList();
    }
}

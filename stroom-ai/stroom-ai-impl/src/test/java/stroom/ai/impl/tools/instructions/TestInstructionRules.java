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

package stroom.ai.impl.tools.instructions;

import stroom.ai.impl.tools.catalogue.TimelinePeriod;
import stroom.ai.impl.tools.catalogue.TimelineRole;
import stroom.ai.impl.tools.instructions.AgentInstructions.InstructionDoc;
import stroom.ai.impl.tools.instructions.InstructionRules.ComponentRule;
import stroom.ai.impl.tools.instructions.InstructionRules.ComponentRules;
import stroom.ai.impl.tools.instructions.InstructionRules.FieldMappingLayout;
import stroom.ai.impl.tools.instructions.InstructionRules.FieldRule;
import stroom.ai.impl.tools.instructions.InstructionRules.RequiredImport;
import stroom.ai.impl.tools.instructions.InstructionRules.SourcesRule;
import stroom.ai.impl.tools.instructions.InstructionRules.TypeRoleRule;

import org.junit.jupiter.api.Test;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;

import static org.assertj.core.api.Assertions.assertThat;

/// The sections of AGENTS docs the tools apply themselves.
class TestInstructionRules {

    private static final String AGENTS = """
            # Standing instructions

            ## Fields
            - Host names are lower case.

            ## Required imports
            - Raw Events to Events: `Stream-Meta-V1`
            - indexing: Common-Index-V1, Lookups-V2
            - something else: Ignored-V1

            ## Naming
            - translation: not an import
            """;

    @Test
    void theRequiredImportsSectionIsReadPerStage() {
        // Asked for by the user: every Raw Events to Events translation imports a Stream-Meta-V1 translation.
        final Map<String, List<RequiredImport>> found = InstructionRules.requiredImports(List.of(
                doc("/", AGENTS),
                doc("/Feeds/Acme", "## Required imports\n- translation: Stream-Meta-V1, Acme-V1")));

        assertThat(found).containsOnlyKeys(InstructionRules.TRANSLATION, InstructionRules.INDEXING);
        assertThat(found.get(InstructionRules.TRANSLATION)).containsExactly(
                new RequiredImport("Stream-Meta-V1", "/"),
                new RequiredImport("Acme-V1", "/Feeds/Acme"));
        assertThat(found.get(InstructionRules.INDEXING)).containsExactly(
                new RequiredImport("Common-Index-V1", "/"),
                new RequiredImport("Lookups-V2", "/"));
        assertThat(InstructionRules.requiredImports(List.of(doc("/", "## Fields\n- translation: X")))).isEmpty();
    }

    @Test
    void agentsDocsSayWhichComponentTemplatesToIncludeOrExclude() {
        // Asked for by the user: standing instructions about component templates are followed, the more specific
        // last.
        final ComponentRules rules = InstructionRules.componentRules(List.of(
                doc("/", "## Component templates\n- include: org-base, ilm-90d\n- exclude: legacy\n"),
                doc("/Feeds/Acme", "## Component templates\n- never: ilm-90d\n- note: not a rule\n")));

        assertThat(rules.include()).extracting(ComponentRule::name).containsExactly("org-base");
        assertThat(rules.exclude()).extracting(ComponentRule::name).containsExactlyInAnyOrder("ilm-90d", "legacy");
        assertThat(rules.exclude()).contains(new ComponentRule("ilm-90d", "/Feeds/Acme"));
    }

    @Test
    void agentsDocsSayHowTheFieldMappingIsLaidOut() {
        // Asked for by the user: by event type by default, configurable in an AGENTS doc; the more specific doc
        // wins.
        assertThat(InstructionRules.fieldMappingLayout(List.of(doc("/", "## Component templates\n- include: x\n"))))
                .isEmpty();
        assertThat(InstructionRules.fieldMappingLayout(List.of(
                doc("/", "## Documentation\n- field mapping: compact\n"),
                doc("/Feeds/Acme", "# Notes\n\n## Documentation\n- Field mapping: by event type\n"))))
                .contains(new FieldMappingLayout(InstructionRules.BY_EVENT_TYPE, "/Feeds/Acme"));
        assertThat(InstructionRules.fieldMappingLayout(List.of(
                doc("", "## Documentation\n- field mapping: one table"))))
                .hasValueSatisfying(layout -> assertThat(layout.layout()).isEqualTo(InstructionRules.COMPACT));
    }

    @Test
    void linesOfTheAppliedSectionsThatNameNothingKnownArePointedOut() {
        assertThat(InstructionRules.problems("""
                # Standing instructions
                - anything: goes outside the sections
                ## Required imports
                - translation: Stream-Meta-V1
                - indexng: Common-Index-V1
                ## Component templates
                - include: org-base
                - sometimes: legacy
                ## Documentation
                - field mapping: sideways
                ## Naming
                - feeds: UPPER-CASE
                """)).containsExactly(
                "'## Required imports' line '- indexng: Common-Index-V1' names none the tools know (cef, events, "
                + "forwarding, indexing, raw event to event, raw event to record, raw events to events, raw events "
                + "to records, records, reference, reference data, translation, translations), so it would be left "
                + "out",
                "'## Component templates' line '- sometimes: legacy' names none the tools know (add, always, drop, "
                + "exclude, include, never, omit, use), so it would be left out",
                "'## Documentation' line '- field mapping: sideways' names no layout the tools know (by event type, "
                + "by_event_type, compact, one table, per event type, single table)");
        assertThat(InstructionRules.problems("## Required imports\n- `Translation`: Stream-Meta-V1\n")).isEmpty();
    }

    @Test
    void theFieldsSectionNamesEachThingsFieldsTheMostSpecificDocWinning() {
        // A site standard (the root's), and an index folder that writes its user differently.
        final Map<String, FieldRule> fields = InstructionRules.fields(List.of(
                doc("/", "## Fields\n- user: Initiator.Id, user.name\n- host: HostName\n- Host names are lower "
                         + "case.\n"),
                doc("/Indexes/Proxy", "## Fields\n- `User`: SrcUser\n- event type: `Vendor.EventId`\n- person id: "
                                      + "user.id\n- target person: user.target.id\n- Target user: "
                                      + "user.target.name\n- category: url.category\n- Country: "
                                      + "source.geo.country_iso_code, Country\n")));

        assertThat(fields).containsOnlyKeys(InstructionRules.USER_FIELD, InstructionRules.HOST_FIELD,
                InstructionRules.EVENT_TYPE_FIELD, InstructionRules.PERSON_FIELD,
                InstructionRules.TARGET_PERSON_FIELD, InstructionRules.TARGET_USER_FIELD,
                InstructionRules.CATEGORY_FIELD, InstructionRules.COUNTRY_FIELD);
        assertThat(fields.get(InstructionRules.CATEGORY_FIELD).fields()).containsExactly("url.category");
        assertThat(fields.get(InstructionRules.COUNTRY_FIELD).fields()).containsExactly(
                "source.geo.country_iso_code", "Country");
        assertThat(fields.get(InstructionRules.TARGET_PERSON_FIELD).fields()).containsExactly("user.target.id");
        assertThat(fields.get(InstructionRules.TARGET_USER_FIELD).fields()).containsExactly("user.target.name");
        assertThat(fields.get(InstructionRules.PERSON_FIELD).fields()).containsExactly("user.id");
        assertThat(fields.get(InstructionRules.USER_FIELD)).isEqualTo(new FieldRule(List.of("SrcUser"),
                "/Indexes/Proxy"));
        assertThat(fields.get(InstructionRules.HOST_FIELD)).isEqualTo(new FieldRule(List.of("HostName"), "/"));
        assertThat(fields.get(InstructionRules.EVENT_TYPE_FIELD).fields()).containsExactly("Vendor.EventId");
    }

    @Test
    void aFieldsLineNamingNothingKnownOrNoFieldTheIndexesHaveIsPointedOut() {
        final String text = "## Fields\n- user: Initiator.ID\n- host: HostName, host.name\n- colour: Red\n";

        assertThat(InstructionRules.problems(text)).singleElement().asString()
                .startsWith("'## Fields' line '- colour: Red' names none the tools know (action, application, "
                            + "category, country, domain, element, event code, event detail, event type, feed, "
                            + "host, message, object, person, person id, process, run as, session, session id, "
                            + "target person, target person id, target user, text, title, user, window title)");
        assertThat(InstructionRules.fieldProblems(text, Set.of("Initiator.Id", "HostName")))
                .containsExactly("'## Fields' line for user names no field the data sources where the doc applies "
                                 + "have (Initiator.ID)");
        // No fields known: nothing is said.
        assertThat(InstructionRules.fieldProblems(text, Set.of())).isEmpty();
    }

    @Test
    void theEventTypesSectionGivesEachTypesRoleTheMostSpecificDocWinning() {
        final Map<String, TypeRoleRule> found = InstructionRules.eventTypes(List.of(
                doc("/", """
                        ## Event types
                        - win-focus: focus
                        - Tun-Ascend: Active
                        - `Process/Execute`: open
                        - odd-one: sideways
                        Prose is left to the agent.
                        """),
                doc("/Indexes", "## Event types\n- tun-ascend: idle\n")));

        assertThat(found).containsOnlyKeys("win-focus", "Process/Execute", "tun-ascend");
        assertThat(found.get("win-focus")).isEqualTo(new TypeRoleRule(TimelineRole.FOCUS, "/"));
        assertThat(found.get("tun-ascend")).isEqualTo(new TypeRoleRule(TimelineRole.IDLE, "/Indexes"));
        assertThat(InstructionRules.eventTypes(List.of())).isEmpty();
        assertThat(InstructionRules.problems("## Event types\n- odd-one: sideways\n")).singleElement().asString()
                .startsWith("'## Event types' line '- odd-one: sideways' names no role the tools know");
    }

    @Test
    void theExclusionsSectionGivesEachTypeAndObjectExactOrAPrefixFromEveryDoc() {
        final List<InstructionRules.ExclusionRule> found = InstructionRules.exclusions(List.of(
                doc("/", """
                        ## Exclusions
                        - web.get: https://telemetry.example.net/*
                        - `process.start`: `C:\\ops\\inventory.ps1`
                        - doc.edit:
                        - web.get: *
                        Prose is left to the agent.
                        """),
                doc("/Indexes", "## Exclusions\n- Beacon: ping\n")));

        assertThat(found).containsExactly(
                new InstructionRules.ExclusionRule("web.get", "https://telemetry.example.net/*", "/"),
                new InstructionRules.ExclusionRule("process.start", "C:\\ops\\inventory.ps1", "/"),
                new InstructionRules.ExclusionRule("Beacon", "ping", "/Indexes"));
        final InstructionRules.ExclusionRule prefix = found.getFirst();
        assertThat(prefix.matches("WEB.GET", "https://telemetry.example.net/v1/beacon")).isTrue();
        assertThat(prefix.matches("web.get", "https://supplier.example.com/")).isFalse();
        assertThat(prefix.matches("web.get", null)).isFalse();
        assertThat(found.get(1).matches("process.start", "C:\\ops\\inventory.ps1 -x")).isFalse();
        // A whole type is an Event types line's ignore, so a line naming no object is left out and said.
        assertThat(InstructionRules.problems("## Exclusions\n- web.get: *\n")).singleElement().asString()
                .startsWith("'## Exclusions' line '- web.get: *' names no object");
        assertThat(InstructionRules.typedSection("## Exclusions")).isEqualTo(InstructionRules.EXCLUSIONS_SECTION);
    }

    @Test
    void theCharacteriseSectionGivesEachKindOfLineTheMostSpecificDocWinning() {
        final CharacterisePolicy found = InstructionRules.characterise(List.of(
                doc("/", """
                        ## Characterise
                        - ignore: url.query
                        - transform url.full: query names only
                        Prose is left to the agent.

                        ## Notes
                        - use: not read
                        """),
                doc("/Indexes", "### Characterise\n- use: url.full\n- transform url.full: lowercase\n"),
                doc("/Indexes/Other", "## Fields\n- user: UserId\n")));

        assertThat(found.use()).containsExactly("url.full");
        assertThat(found.ignore()).containsExactly("url.query");
        assertThat(found.apply("url.full", "A?b=C")).isEqualTo("a?b=c");
        assertThat(found.from()).containsExactly("the AGENTS doc in /Indexes", "the AGENTS doc in /");
        assertThat(InstructionRules.characterise(List.of(doc("/", "## Fields\n- user: UserId\n"))))
                .isSameAs(CharacterisePolicy.NONE);
        assertThat(InstructionRules.problems("## Characterise\n- keep: url.full\n")).containsExactly(
                "'## Characterise' line '- keep: url.full' names no key the tools know (use, ignore, transform "
                + "<field>, by event type <type>), so it would be left out");
        assertThat(InstructionRules.typedSection("## Characterise")).isEqualTo(
                InstructionRules.CHARACTERISE_SECTION);
    }

    @Test
    void theFieldsToKeepSectionGivesEachSourceAndItsFieldsFromEveryDoc() {
        final List<InstructionRules.KeepFieldsRule> found = InstructionRules.keptFields(List.of(
                doc("/", """
                        ## Fields
                        - user: UserId

                        ## Fields to keep
                        - `*`: bytes_out
                        - Proxy: `destination.domain`, bytes_in
                        - Proxy:
                        Prose is left to the agent.

                        ## Notes
                        - Proxy: not kept
                        """),
                doc("/Indexes", "### Fields to keep\n- proxy-uuid: url\n")));

        assertThat(found).containsExactly(
                new InstructionRules.KeepFieldsRule(InstructionRules.ANY_SOURCE, List.of("bytes_out"), "/"),
                new InstructionRules.KeepFieldsRule("Proxy", List.of("destination.domain", "bytes_in"), "/"),
                new InstructionRules.KeepFieldsRule("proxy-uuid", List.of("url"), "/Indexes"));
        assertThat(found.getFirst().appliesTo("Anything", "any-uuid")).isTrue();
        assertThat(found.get(1).appliesTo("PROXY", "x")).isTrue();
        assertThat(found.get(1).appliesTo("Endpoint", "x")).isFalse();
        assertThat(found.get(2).appliesTo("Proxy", "proxy-uuid")).isTrue();
        // The Fields section above it is read as before, ending at its heading.
        assertThat(InstructionRules.fields(List.of(doc("/", "## Fields\n- user: UserId\n## Fields to keep\n- "
                                                            + "Proxy: user: x\n"))).get(InstructionRules.USER_FIELD)
                .fields()).containsExactly("UserId");
        assertThat(InstructionRules.problems("## Fields to keep\n- Proxy:\n")).isEmpty();
        assertThat(InstructionRules.problems("## Fields to keep\n- Proxy: `` \n")).singleElement().asString()
                .startsWith("'## Fields to keep' line '- Proxy: ``' names no source or field");
        assertThat(InstructionRules.typedSection("## Fields to keep"))
                .isEqualTo(InstructionRules.KEEP_FIELDS_SECTION);
        assertThat(InstructionRules.typedSection("## Fields")).isEqualTo(InstructionRules.FIELDS_SECTION);
    }

    @Test
    void anEventTypesLineGivesAPeriodRoleWithItsKindAndOneWithNoKindIsAProblem() {
        final Map<String, TypeRoleRule> found = InstructionRules.eventTypes(List.of(doc("/", """
                ## Event types
                - Badge-In: period_start on_site by Location/Building
                - Badge-Out: period_end
                """)));

        assertThat(found).containsOnlyKeys("Badge-In");
        assertThat(found.get("Badge-In")).isEqualTo(new TypeRoleRule(TimelineRole.PERIOD_START, "/",
                new TimelinePeriod("on_site", "Location/Building")));
        assertThat(InstructionRules.problems("## Event types\n- Badge-Out: period_end\n")).singleElement()
                .asString().contains("period_start <kind>");
        assertThat(InstructionRules.eventTypesTextSection(Map.of("Vpn-Up", "period_start remote_session")))
                .isEqualTo("## Event types\n\n- Vpn-Up: period_start remote_session\n");
    }

    @Test
    void theEventTypesLinesOfferedAreASectionTheToolsReadBack() {
        final Map<String, TimelineRole> roles = new LinkedHashMap<>();
        roles.put("Tun-Ascend", TimelineRole.ACTIVE);
        roles.put("Tun-Recede", TimelineRole.IDLE);

        final String section = InstructionRules.eventTypesSection(roles);

        assertThat(section).isEqualTo("## Event types\n\n- Tun-Ascend: active\n- Tun-Recede: idle\n");
        assertThat(InstructionRules.eventTypes(List.of(doc("/", section)))).containsOnlyKeys("Tun-Ascend",
                "Tun-Recede");
        assertThat(InstructionRules.eventTypesSection(Map.of())).isEmpty();
    }

    @Test
    void theSourcesSectionNamesADefaultPerToolAndAnUnknownKeyIsAProblem() {
        final Optional<SourcesRule> found = InstructionRules.sources(List.of(
                doc("/", "## Sources\n- timeline: Endpoint events, `Proxy events`\n"),
                doc("/Other", "## Notes\n- timeline: not a source\n")), InstructionRules.TIMELINE_SOURCES);

        assertThat(found).contains(new SourcesRule(List.of("Endpoint events", "Proxy events"), "/"));
        assertThat(InstructionRules.sources(List.of(doc("/", AGENTS)), InstructionRules.TIMELINE_SOURCES))
                .isEmpty();
        assertThat(InstructionRules.problems("## Sources\n- timelines: A\n")).singleElement().asString()
                .startsWith("'## Sources' line '- timelines: A' names none the tools know (timeline)");
    }

    private static InstructionDoc doc(final String folder, final String text) {
        return new InstructionDoc(null, folder, text, List.of());
    }
}

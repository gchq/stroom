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

import stroom.ai.impl.tools.ToolName;
import stroom.ai.impl.tools.instructions.InstructionRules;
import stroom.ai.impl.tools.instructions.ScoringPolicy;
import stroom.ai.impl.tools.skills.SkillChecks.Finding;
import stroom.ai.impl.tools.skills.SkillDoc.Skill;
import stroom.ai.impl.tools.skills.SkillRunPlan.Way;
import stroom.ai.impl.tools.skills.SkillTemplates.Template;
import stroom.ai.impl.tools.timeline.EventChains;

import org.junit.jupiter.api.Test;

import java.time.Duration;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.regex.Matcher;

import static org.assertj.core.api.Assertions.assertThat;

class TestSkillTemplates {

    private static final List<String> CHANNELS = List.of("removable-media", "external-email", "print-volume");
    // What a site fills each of the channel templates' placeholders with, as a user would from their indexes.
    private static final Map<String, String> FILLS = Map.ofEntries(
            Map.entry("the index of device and file events, by name", "Endpoint"),
            Map.entry("the endpoint index", "Endpoint"),
            Map.entry("the mail index, by name", "Mail"),
            Map.entry("the print index, by name", "Print"),
            Map.entry("the event type field", "event.code"),
            Map.entry("the host field", "host.name"),
            Map.entry("the device field", "device.name"),
            Map.entry("the file name field", "file.name"),
            Map.entry("its value for removable media attached, the Events schema's Install of Media", "usb.insert"),
            Map.entry("its value for a file written to removable media, the Events schema's Copy to Media",
                    "usb.copy"),
            Map.entry("the removable media attached type", "usb.insert"),
            Map.entry("the file written to removable media type", "usb.copy"),
            Map.entry("its value for mail sent, the Events schema's Send of an Email", "mail.send"),
            Map.entry("the mail sent type", "mail.send"),
            Map.entry("the archive created type", "file.archive"),
            Map.entry("the recipient domain field", "email.to.domain"),
            Map.entry("the attachment count field", "email.attachments.count"),
            Map.entry("the attachments' size field", "email.attachments.file.size"),
            Map.entry("its value for a print job, the Events schema's Print", "print.job"),
            Map.entry("the print job type", "print.job"),
            Map.entry("the pages field", "print.pages"),
            Map.entry("the field of the repository a printed document came from", "file.directory"),
            Map.entry("the site's working days and hours, e.g. Mon-Fri 08:00-18:00", "Mon-Fri 08:00-18:00"));

    @Test
    void eachTemplateIsASkillWithPlaceholdersToFillAndNoOtherProblem() {
        assertThat(SkillTemplates.all()).extracting(Template::name).containsExactlyElementsOf(SkillTemplates.NAMES);
        for (final Template template : SkillTemplates.all()) {
            assertThat(template.skill().description()).as(template.name()).isNotBlank();
            assertThat(template.skill().placeholders()).as(template.name()).isNotEmpty();
            final List<Finding> problems = SkillChecks.problems(SkillChecks.check(template.skill(), null,
                    SkillTestFacts.permissive()));
            assertThat(problems).as(template.name()).extracting(Finding::rule).containsOnly("unfilled_placeholder");
        }
    }

    @Test
    void eachTemplatesExampleCallsNameToolsThatExist() {
        // The checks above treat every name as a tool, so a renamed or merged tool would go unnoticed here.
        for (final Template template : SkillTemplates.all()) {
            assertThat(template.skill().calls()).as(template.name()).isNotEmpty();
            assertThat(template.skill().calls()).as(template.name())
                    .allSatisfy(call -> assertThat(ToolName.of(call.tool())).as("step %s: %s", call.step(),
                            call.tool()).isPresent());
        }
    }

    @Test
    void aTemplateIsFoundByItsNameOrItsSkillsName() {
        assertThat(SkillTemplates.find("User activity timeline")).map(Template::name)
                .contains("user-activity-timeline");
        assertThat(SkillTemplates.find("nope")).isEmpty();
    }

    @Test
    void theInsiderReviewsIncludeWhatWasDoneToThePersonWordedAsDoneToThem() {
        for (final String name : List.of("leaver-review", "privileged-user-review", "alert-triage")) {
            final String text = SkillTemplates.find(name).orElseThrow().text();
            assertThat(text).as(name).contains("\"include_targets\": true")
                    .contains("include_targets true")
                    .containsIgnoringCase("done to them")
                    .contains("never as their own acts");
        }
        // Off elsewhere: the comparison template compares the person's own activity.
        assertThat(SkillTemplates.find("activity-comparison").orElseThrow().text()).doesNotContain("include_targets");
    }

    @Test
    void eachChannelTemplateFilledInIsCleanRunsByCodeAndCanBeScreened() {
        for (final String name : CHANNELS) {
            final Skill skill = filled(name);
            assertThat(skill.placeholders()).as(name).isEmpty();
            assertThat(SkillChecks.problems(SkillChecks.check(skill, null, SkillTestFacts.permissive())))
                    .as(name).isEmpty();
            // Every step a full call, so run_skill runs it for each person by code, no model.
            final SkillRunPlan plan = SkillRunPlan.of(skill);
            assertThat(plan.way()).as(name + ": " + plan.problems()).isEqualTo(Way.CODE);
            // The first call compares the person with their baseline under the skill's Scoring, which is read whole,
            // so a population screen under the skill scores the same features.
            assertThat(plan.calls().getFirst().tool()).as(name).isEqualTo("compare_activity");
            assertThat(plan.calls().getFirst().arguments()).as(name).containsEntry("skill", skill.name());
            final String scoring = skill.sections().get(ScoringPolicy.SECTION);
            assertThat(ScoringPolicy.unread(scoring)).as(name).isEmpty();
            assertThat(scoring).as(name).contains("- working hours: Mon-Fri 08:00-18:00");
            // The last call writes the findings in the convention.
            assertThat(plan.calls().getLast().tool()).as(name).isEqualTo("table");
            assertThat(String.valueOf(plan.calls().getLast().arguments().get("out"))).as(name)
                    .endsWith("/skill-findings.csv");
            assertThat(skill.parameter("person")).as(name).hasValueSatisfying(person ->
                    assertThat(person.required()).isTrue());
            assertThat(skill.whenToUse()).as(name).hasSizeGreaterThanOrEqualTo(3);
            assertThat(skill.output().replaceAll("\\s+", " ")).as(name).contains("skill-findings.csv")
                    .contains("never a conclusion")
                    .contains("Never intent or guilt");
        }
    }

    @Test
    void theRemovableMediaTemplateChainsADeviceAttachedToAFileWrittenAndLeavesApprovedDevicesOut() {
        final Skill skill = filled("removable-media");
        final EventChains.Parsed chains = EventChains.parse(skill.sections().get(EventChains.SECTION));
        assertThat(chains.unread()).isEmpty();
        assertThat(chains.chains()).singleElement().satisfies(chain -> {
            assertThat(chain.source()).isEqualTo("Endpoint");
            assertThat(chain.steps()).containsExactly("usb.insert", "usb.copy");
            assertThat(chain.within()).isEqualTo(Duration.ofMinutes(30));
        });
        assertThat(ScoringPolicy.parse(skill.sections().get(ScoringPolicy.SECTION), "test").features())
                .containsExactly("volume", "novelty", "rhythm");
        final SkillRunPlan plan = SkillRunPlan.of(skill);
        assertThat(plan.calls()).extracting(SkillRunPlan.PlannedCall::tool)
                .containsExactly("compare_activity", "sequence_query", "table");
        assertThat(skill.parameter("approved_devices")).hasValueSatisfying(parameter ->
                assertThat(parameter.defaultValue()).isEqualTo("none"));
        final String findings = SkillRunPlan.arguments(plan.calls().getLast(), Map.of("person", "P1",
                "approved_devices", "Backup drive BK-0042"));
        assertThat(findings).contains("\"op\":\"not_in\",\"value\":\"Backup drive BK-0042\"")
                .contains("s1_device.name").contains("s1_StreamId");
    }

    @Test
    void theExternalEmailTemplateLeavesTheOrganisationAndPartnersOutAndKeepsPersonalMailApart() {
        final Skill skill = filled("external-email");
        assertThat(skill.parameter("internal_domains")).hasValueSatisfying(parameter ->
                assertThat(parameter.required()).isTrue());
        final EventChains.Parsed chains = EventChains.parse(skill.sections().get(EventChains.SECTION));
        assertThat(chains.unread()).isEmpty();
        assertThat(chains.chains()).singleElement().satisfies(chain -> {
            assertThat(chain.acrossIndexes()).isTrue();
            assertThat(chain.indexes()).containsExactly("Endpoint", "Mail");
        });
        assertThat(InstructionRules.unreadKeptFields(skill.sections().get("fields to keep"))).isEmpty();
        final SkillRunPlan plan = SkillRunPlan.of(skill);
        assertThat(plan.calls()).extracting(SkillRunPlan.PlannedCall::tool)
                .containsExactly("compare_activity", "activity_timeline", "table", "table", "table");
        final Map<String, String> values = Map.of("person", "P1", "internal_domains", "corp.example",
                "partner_domains", "partner.example", "personal_domains", "webmail.example", "time_zone", "UTC");
        assertThat(SkillRunPlan.arguments(plan.calls().get(2), values))
                .contains("\"op\":\"not_in\",\"value\":\"corp.example, partner.example\"");
        // Mail to a personal domain is one finding, to any other external domain another, each file gathered.
        assertThat(SkillRunPlan.arguments(plan.calls().get(3), values))
                .contains("\"op\":\"in\",\"value\":\"webmail.example\"").contains("mail_to_personal_domain");
        assertThat(SkillRunPlan.arguments(plan.calls().get(4), values))
                .contains("\"op\":\"not_in\",\"value\":\"webmail.example\"").contains("mail_to_external_domain");
    }

    @Test
    void thePrintTemplateScoresPagesAgainstPeersAndFindsLargePrintingOutsideWorkingHours() {
        final Skill skill = filled("print-volume");
        assertThat(skill.sections()).doesNotContainKey(EventChains.SECTION);
        assertThat(ScoringPolicy.parse(skill.sections().get(ScoringPolicy.SECTION), "test").features())
                .contains("peers");
        final SkillRunPlan plan = SkillRunPlan.of(skill);
        assertThat(plan.calls().getFirst().arguments()).containsEntry("peers", true)
                .containsEntry("sum_fields", List.of("print.pages"));
        assertThat(SkillRunPlan.arguments(plan.calls().get(2), Map.of("person", "P1", "day_starts", "8",
                "day_ends", "18", "time_zone", "UTC"))).contains("lessThan(toInteger(formatDate(${time}, 'H')), 8)")
                .contains("greaterThanOrEqualTo(toInteger(formatDate(${time}, 'H')), 18)");
        assertThat(SkillRunPlan.arguments(plan.calls().getLast(), Map.of("person", "P1", "min_pages", "100")))
                .contains("\"op\":\">=\",\"value\":\"100\"");
    }

    @Test
    void theTemplatesHoldNoProductSpecificContent() {
        for (final Template template : SkillTemplates.all()) {
            assertThat(template.text().toLowerCase(Locale.ROOT)).as(template.name())
                    .doesNotContain("sysmon", "windows security", "microsoft", "4624", "crowdstrike");
        }
    }

    // A channel template with each placeholder filled as a site would.
    private static Skill filled(final String name) {
        final Matcher placeholder = SkillDoc.PLACEHOLDER.matcher(SkillTemplates.find(name).orElseThrow().text());
        final StringBuilder sb = new StringBuilder();
        while (placeholder.find()) {
            final String fill = FILLS.get(placeholder.group(1));
            assertThat(fill).as(name + ": [[" + placeholder.group(1) + "]]").isNotNull();
            placeholder.appendReplacement(sb, Matcher.quoteReplacement(fill));
        }
        placeholder.appendTail(sb);
        return SkillDoc.parse(sb.toString()).skills().getFirst();
    }
}

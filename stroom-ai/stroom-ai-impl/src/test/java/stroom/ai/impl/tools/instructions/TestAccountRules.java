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

import stroom.ai.impl.tools.instructions.AccountRules.Kind;
import stroom.ai.impl.tools.instructions.AccountRules.Line;
import stroom.ai.impl.tools.instructions.AccountRules.Link;
import stroom.ai.impl.tools.instructions.AccountRules.Shape;
import stroom.ai.impl.tools.instructions.AgentInstructions.InstructionDoc;
import stroom.docref.DocRef;

import org.junit.jupiter.api.Test;

import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.tuple;

/// The `## Accounts` lines: each kind read with its domain, shapes, globs or links, the lines the tools can't read
/// named with why, and how accounts, domains and shapes compare.
class TestAccountRules {

    private static final String FROM = "the AGENTS doc in /Indexes";

    @Test
    void eachKindOfLineIsReadWithWhereItIsWritten() {
        final List<Line> lines = AccountRules.parse("""
                Prose about the accounts is left to the agent.
                - domain CORP: admin {user}_a, admin adm-{user}
                - Domain `corp.example`: {user}-ops
                - any domain: privileged {user}.admin
                - never: svc_*, *-shared
                - not linked: jsmith_a
                - linked: jdoe-ops to jdoe, CORP\\ops7 to asingh
                """, FROM);

        assertThat(lines).extracting(Line::kind, Line::domain).containsExactly(
                tuple(Kind.DOMAIN, "CORP"),
                tuple(Kind.DOMAIN, "corp.example"),
                tuple(Kind.ANY_DOMAIN, null),
                tuple(Kind.NEVER, null),
                tuple(Kind.NOT_LINKED, null),
                tuple(Kind.LINKED, null));
        assertThat(lines.getFirst().shapes()).containsExactly(new Shape("admin", "{user}_a"),
                new Shape("admin", "adm-{user}"));
        assertThat(lines.get(1).shapes()).containsExactly(new Shape(null, "{user}-ops"));
        assertThat(lines.get(2).shapes()).containsExactly(new Shape("privileged", "{user}.admin"));
        assertThat(lines.get(3).names()).containsExactly("svc_*", "*-shared");
        assertThat(lines.get(4).names()).containsExactly("jsmith_a");
        assertThat(lines.get(5).links()).containsExactly(new Link("jdoe-ops", "jdoe"), new Link("CORP\\ops7",
                "asingh"));
        assertThat(lines).allSatisfy(line -> assertThat(line.from()).isEqualTo(FROM));
        assertThat(lines.getFirst().cited()).isEqualTo("'- domain CORP: admin {user}_a, admin adm-{user}' ("
                                                       + FROM + ")");
        assertThat(AccountRules.unread("- domain CORP: admin {user}_a\nProse.\n")).isEmpty();
    }

    @Test
    void aLineTheToolsCantReadIsLeftOutAndSaysWhy() {
        final String text = """
                - domain CORP: admin
                - domain CORP: {user}{user}
                - domain CORP: admin {user}?x
                - any domain: {user}_*
                - never: {user}_a
                - not linked: jsmith_*
                - linked: jdoe-ops
                - owner: jsmith
                - domain CORP:
                """;

        assertThat(AccountRules.parse(text, FROM)).isEmpty();
        assertThat(AccountRules.unread(text)).containsExactly(
                "'- domain CORP: admin': 'admin' has no {user} (a shape is an optional label and the account's text "
                + "around {user})",
                "'- domain CORP: {user}{user}': '{user}{user}' has {user} more than once",
                "'- domain CORP: admin {user}?x': 'admin {user}?x' has a wildcard: a shape is {user} with the "
                + "same text around it each time",
                "'- any domain: {user}_*': '{user}_*' has a wildcard: a shape is {user} with the same text around "
                + "it each time",
                "'- never: {user}_a': '{user}_a' holds {user}: a never line is a glob of whole accounts",
                "'- not linked: jsmith_*': 'jsmith_*' isn't one account: a not linked line names accounts",
                "'- linked: jdoe-ops': 'jdoe-ops' isn't '<account> to <account>'",
                "'- owner: jsmith' names no key the tools know (domain <domain>, any domain, never, not linked, "
                + "linked, identity)",
                "'- domain CORP:' isn't '- <key>: <value>'");
        // One bad item leaves out the whole line, so a rule is never half applied.
        assertThat(AccountRules.parse("- domain CORP: admin {user}_a, admin\n", FROM)).isEmpty();
        assertThat(AccountRules.problem("Prose: not a bullet")).isNull();
    }

    @Test
    void anAccountsDomainIsReadFromHowItIsWritten() {
        assertThat(AccountRules.domainOf("CORP\\jsmith")).isEqualTo("CORP");
        assertThat(AccountRules.domainOf("jsmith@corp.example")).isEqualTo("corp.example");
        assertThat(AccountRules.domainOf("jsmith")).isNull();
        assertThat(AccountRules.domainOf("jsmith@")).isNull();
        assertThat(AccountRules.bareOf("CORP\\jsmith_a")).isEqualTo("jsmith_a");
        assertThat(AccountRules.bareOf("jsmith_a@corp.example")).isEqualTo("jsmith_a");
        assertThat(AccountRules.bareOf(" jsmith ")).isEqualTo("jsmith");

        assertThat(AccountRules.sameDomain("CORP", "corp")).isTrue();
        assertThat(AccountRules.sameDomain("CORP", "corp.example")).isTrue();
        assertThat(AccountRules.sameDomain("corp.example", "CORP")).isTrue();
        assertThat(AccountRules.sameDomain("corp.example", "corp.other")).isFalse();
        assertThat(AccountRules.sameDomain("CORP", "LAB")).isFalse();
        assertThat(AccountRules.sameDomain("CORP", null)).isFalse();

        assertThat(AccountRules.sameAccount("JSmith", "jsmith")).isTrue();
        assertThat(AccountRules.sameAccount("CORP\\jsmith", "jsmith")).isTrue();
        assertThat(AccountRules.sameAccount("CORP\\jsmith", "LAB\\jsmith")).isFalse();
        assertThat(AccountRules.sameAccount("jsmith", "jsmith1")).isFalse();
        assertThat(AccountRules.sameAccount(null, "jsmith")).isFalse();
    }

    @Test
    void aShapeGivesTheAccountOfABaseAndTheBaseOfAnAccount() {
        final Shape suffix = new Shape("admin", "{user}_a");
        final Shape prefix = new Shape(null, "adm-{user}");

        assertThat(suffix.apply("jsmith")).isEqualTo("jsmith_a");
        assertThat(suffix.baseOf("JSmith_A")).contains("JSmith");
        assertThat(suffix.baseOf("_a")).isEmpty();
        assertThat(suffix.baseOf("jsmith")).isEmpty();
        assertThat(prefix.baseOf("adm-jsmith")).contains("jsmith");
        assertThat(prefix.baseOf("jsmith-adm")).isEmpty();
        assertThat(suffix.text()).isEqualTo("admin {user}_a");
        assertThat(prefix.text()).isEqualTo("adm-{user}");

        // The shape an account is of a person's, for offering a rule.
        assertThat(Shape.of("jsmith_a", "jsmith")).contains(new Shape(null, "{user}_a"));
        assertThat(Shape.of("ADM-JSmith", "jsmith")).contains(new Shape(null, "ADM-{user}"));
        assertThat(Shape.of("jsmith", "jsmith")).isEmpty();
        assertThat(Shape.of("bob_a", "jsmith")).isEmpty();
    }

    @Test
    void aNeverLineMatchesAnAccountWithOrWithoutItsDomainWhateverTheCase() {
        final Line never = AccountRules.parse("- never: svc_*, *-shared\n", FROM).getFirst();

        assertThat(never.never("svc_backup")).isTrue();
        assertThat(never.never("CORP\\SVC_Backup")).isTrue();
        assertThat(never.never("desk-shared@corp.example")).isTrue();
        assertThat(never.never("jsmith")).isFalse();
        assertThat(never.never(null)).isFalse();
        assertThat(AccountRules.parse("- not linked: svc_x\n", FROM).getFirst().never("svc_x")).isFalse();
    }

    @Test
    void theAgentsDocsAccountsSectionsAreReadMostGeneralFirstAndItsBadLinesAreProblems() {
        final List<Line> lines = InstructionRules.accounts(List.of(
                doc("/", """
                        ## Accounts
                        - any domain: {user}_a

                        ## Fields
                        - domain: user.domain
                        - run as: RunAsUser
                        """),
                doc("/Indexes", "### Accounts\n- never: svc_*\n")));

        assertThat(lines).extracting(Line::text, Line::from).containsExactly(
                tuple("- any domain: {user}_a", "the AGENTS doc in /"),
                tuple("- never: svc_*", "the AGENTS doc in /Indexes"));
        assertThat(InstructionRules.fields(List.of(doc("/", "## Fields\n- domain: user.domain\n- run as: "
                                                            + "RunAsUser\n")))).containsOnlyKeys(
                InstructionRules.DOMAIN_FIELD, InstructionRules.RUN_AS_FIELD);
        assertThat(InstructionRules.problems("## Accounts\n- domain CORP: admin\n")).singleElement().asString()
                .startsWith("'## Accounts' line '- domain CORP: admin': 'admin' has no {user}")
                .endsWith(", so it would be left out");
        assertThat(InstructionRules.problems("## Accounts\n- domain CORP: admin {user}_a\n")).isEmpty();
        assertThat(InstructionRules.typedSection("## Accounts")).isEqualTo(InstructionRules.ACCOUNTS_SECTION);
    }

    private static InstructionDoc doc(final String folder, final String text) {
        return new InstructionDoc(new DocRef("Documentation", folder + "-uuid", "AGENTS"), folder, text, List.of());
    }
}

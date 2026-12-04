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

import stroom.ai.impl.tools.instructions.AgentInstructions.InstructionDoc;
import stroom.ai.impl.tools.instructions.IdentityIndexes.Candidate;
import stroom.ai.impl.tools.instructions.IdentityIndexes.Resolved;
import stroom.ai.impl.tools.instructions.InstructionChecks.Facts;
import stroom.ai.impl.tools.instructions.InstructionChecks.Finding;
import stroom.ai.impl.tools.instructions.InstructionChecks.Kind;

import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Optional;
import java.util.Set;

import static org.assertj.core.api.Assertions.assertThat;

class TestIdentityLine {

    private static final String UUID = "7f3c2a1e-0000-4000-8000-000000000001";
    private static final String OTHER_UUID = "7f3c2a1e-0000-4000-8000-000000000002";
    private static final Set<String> NESTED_FIELDS = Set.of("Persona", "Persona.Id", "Persona.Accounts",
            "Persona.Accounts.Name", "Persona.Accounts.Privileged", "Persona.Status", "DumpTime");

    @Test
    void aLineGivesTheIndexByTypeNameAndUuidAndTheSitesFields() {
        final IdentityLine line = IdentityLine.parse("- identity: Elastic Index Identities {" + UUID + "}, person "
                                                     + "Persona.Id, accounts Persona.Accounts.Name, privileged "
                                                     + "Persona.Accounts.Privileged",
                "the AGENTS doc in /").orElseThrow();

        assertThat(line.type()).isEqualTo(IdentityLine.ELASTIC);
        assertThat(line.name()).isEqualTo("Identities");
        assertThat(line.uuid()).isEqualTo(UUID);
        assertThat(line.personField()).isEqualTo("Persona.Id");
        assertThat(line.accountsField()).isEqualTo("Persona.Accounts.Name");
        assertThat(line.privilegedField()).isEqualTo("Persona.Accounts.Privileged");
        assertThat(line.dumps()).isFalse();
        assertThat(line.paths()).containsExactly("Persona.Id", "Persona.Accounts.Name",
                "Persona.Accounts.Privileged");
        assertThat(line.cited()).endsWith("(the AGENTS doc in /)");
    }

    @Test
    void theTypeIsWrittenAsStroomNamesItOrAsShownInAnyCaseOrLeftOut() {
        assertThat(type("- identity: ElasticIndex Identities, person P, accounts A")).isEqualTo(IdentityLine.ELASTIC);
        assertThat(type("- identity: elastic index Identities, person P, accounts A")).isEqualTo(IdentityLine.ELASTIC);
        assertThat(type("- identity: Index Staff, person P, accounts A")).isEqualTo(IdentityLine.LUCENE);
        assertThat(type("- identity: LUCENE INDEX Staff, person P, accounts A")).isEqualTo(IdentityLine.LUCENE);
        final IdentityLine untyped = IdentityLine.parse("- identity: Identities, person P, accounts A", null)
                .orElseThrow();
        assertThat(untyped.type()).isNull();
        assertThat(untyped.name()).isEqualTo("Identities");
        // A uuid alone, in braces or bare.
        assertThat(IdentityLine.parse("- identity: {" + UUID + "}, person P, accounts A", null).orElseThrow().uuid())
                .isEqualTo(UUID);
        assertThat(IdentityLine.parse("- identity: " + UUID + ", person P, accounts A", null).orElseThrow().name())
                .isNull();
    }

    @Test
    void aDumpNamesItsPeopleArrayAndTimeTheFieldsUnderItOrRelativeToIt() {
        final IdentityLine line = IdentityLine.parse("- identity: Elastic Index Directory, person Id, accounts "
                                                     + "Persona.Accounts.Name, people Persona, time DumpTime",
                null).orElseThrow();

        assertThat(line.dumps()).isTrue();
        assertThat(line.path(line.personField())).isEqualTo("Persona.Id");
        assertThat(line.path(line.accountsField())).isEqualTo("Persona.Accounts.Name");
        assertThat(line.relative("Persona.Accounts.Name")).isEqualTo("Accounts.Name");
        assertThat(line.paths()).containsExactly("Persona.Id", "Persona.Accounts.Name", "DumpTime");
    }

    @Test
    void privilegedIsATrueValueOrTheLinesOwn() {
        final IdentityLine plain = IdentityLine.parse("- identity: X, person P, accounts A, privileged Priv", null)
                .orElseThrow();
        assertThat(plain.privileged(true)).isTrue();
        assertThat(plain.privileged("Yes")).isTrue();
        assertThat(plain.privileged("Admin")).isFalse();
        assertThat(plain.privileged(null)).isFalse();

        final IdentityLine own = IdentityLine.parse("- identity: X, person P, accounts A, privileged Type = Admin, "
                                                    + "people Persona", null).orElseThrow();
        assertThat(own.privilegedField()).isEqualTo("Type");
        assertThat(own.privileged("admin")).isTrue();
        assertThat(own.privileged(true)).isFalse();
        assertThat(own.written(IdentityLine.ELASTIC, "X", UUID)).isEqualTo("- identity: Elastic Index X {" + UUID
                                                                          + "}, person P, accounts A, privileged "
                                                                          + "Type = Admin, people Persona");
    }

    @Test
    void aLineStillGivingTheRemovedStatusOptionIsAProblemSayingSo() {
        // The tools no longer infer who has left (decided by the user 2026-11-27): an old line is fixed, not read
        // with its status silently ignored.
        for (final String status : List.of("status Persona.Status", "status S left Gone|Moved on", "Status S")) {
            final String line = "- identity: X, person P, accounts A, " + status;
            assertThat(IdentityLine.problem(line)).contains("'" + status + "' option was removed")
                    .contains("take it out of the line");
            assertThat(IdentityLine.parse(line, null)).isEmpty();
            assertThat(AccountRules.problem(line)).contains("option was removed");
        }
    }

    @Test
    void badLinesAreProblemsAndNeverRead() {
        assertThat(IdentityLine.problem("- identity: , person P, accounts A")).contains("names no index");
        assertThat(IdentityLine.problem("- identity: Elastic Index, person P, accounts A")).contains("names no index");
        assertThat(IdentityLine.problem("- identity: X, accounts A")).contains("has no person field");
        assertThat(IdentityLine.problem("- identity: X, person P")).contains("has no accounts field");
        assertThat(IdentityLine.problem("- identity: X, person P, accounts A, owner O"))
                .contains("'owner O' isn't one of person, accounts");
        assertThat(IdentityLine.problem("- identity: X, person, accounts A")).contains("'person' names no field");
        assertThat(IdentityLine.problem("- identity: X, person P, person Q, accounts A")).contains("person twice");
        assertThat(IdentityLine.problem("- identity: X, person P Q, accounts A")).contains("a key and one field");
        assertThat(IdentityLine.problem("- identity: X, person P, accounts A, privileged = y"))
                .contains("privileged is");
        assertThat(IdentityLine.parse("- identity: X, person P", null)).isEmpty();
        // Not an identity line: none of its business.
        assertThat(IdentityLine.problem("- never: svc_*")).isNull();
        // The Accounts section's own check says so too.
        assertThat(AccountRules.problem("- identity: X, person P")).contains("has no accounts field");
        assertThat(AccountRules.problem("- identity: X, person P, accounts A")).isNull();
        assertThat(AccountRules.parse("- identity: X, person P, accounts A\n- never: svc_*", null)).hasSize(1);
    }

    @Test
    void theMostSpecificDocsLineIsTheOneInForce() {
        final InstructionDoc root = doc("/", "## Accounts\n- identity: Elastic Index Root, person P, accounts A\n");
        final InstructionDoc site = doc("/Site", "## Accounts\n- identity: Lucene Index Site, person P, accounts A\n");
        final InstructionDoc none = doc("/Site/Feeds", "## Accounts\n- never: svc_*\n");

        assertThat(InstructionRules.identity(List.of(root, site, none))).map(IdentityLine::name).contains("Site");
        assertThat(InstructionRules.identity(List.of(root, none))).map(IdentityLine::from)
                .contains("the AGENTS doc in /");
        assertThat(InstructionRules.identity(List.of(none))).isEmpty();
    }

    @Test
    void aLineResolvesByItsUuidTheUuidWinningWhereTheNameIsStale() {
        final IdentityIndexes indexes = (type, nameOrUuid) -> UUID.equals(nameOrUuid)
                ? List.of(new Candidate(IdentityLine.ELASTIC, "People", UUID, NESTED_FIELDS))
                : List.of();
        final IdentityLine line = line("- identity: Elastic Index Identities {" + UUID + "}, person Persona.Id, "
                                       + "accounts Persona.Accounts.Name");

        final Resolved resolved = IdentityIndexes.resolve(line, indexes);

        assertThat(resolved.resolved()).isTrue();
        assertThat(resolved.index().name()).isEqualTo("People");
        assertThat(resolved.notes()).containsExactly("The uuid " + UUID + " wins: the index is now named People, "
                                                     + "not Identities");
        assertThat(resolved.offered()).isEqualTo("- identity: Elastic Index People {" + UUID + "}, person "
                                                 + "Persona.Id, accounts Persona.Accounts.Name");
    }

    @Test
    void aNameNoIndexOrSeveralHaveIsAProblemWhoseFixIsTheUuid() {
        final IdentityIndexes two = (type, nameOrUuid) -> List.of(
                new Candidate(IdentityLine.ELASTIC, "People", UUID, Set.of()),
                new Candidate(IdentityLine.LUCENE, "People", OTHER_UUID, Set.of()));

        final Resolved several = IdentityIndexes.resolve(line("- identity: People, person P, accounts A"), two);
        final Resolved none = IdentityIndexes.resolve(line("- identity: Gone, person P, accounts A"),
                IdentityIndexes.NONE);
        final Resolved noUuid = IdentityIndexes.resolve(line("- identity: Elastic Index People {" + OTHER_UUID
                                                             + "}, person P, accounts A"), (type, nameOrUuid) ->
                "People".equals(nameOrUuid)
                        ? List.of(new Candidate(IdentityLine.ELASTIC, "People", UUID, Set.of()))
                        : List.of());

        assertThat(several.resolved()).isFalse();
        assertThat(several.problem()).isEqualTo("2 indexes are named People (Elastic Index People {" + UUID
                                                + "}; Lucene Index People {" + OTHER_UUID + "})");
        assertThat(several.fix()).contains("by its uuid", "{" + UUID + "}");
        assertThat(none.problem()).isEqualTo("No index named Gone can be used by you");
        assertThat(none.fix()).contains("{<uuid>}");
        assertThat(noUuid.problem()).isEqualTo("No Elastic Index with the uuid " + OTHER_UUID + " can be used by "
                                               + "you");
        assertThat(noUuid.fix()).contains("{" + UUID + "}");
    }

    @Test
    void aLineWithoutItsTypeIsOfferedInFullAndItsFieldsAreChecked() {
        final IdentityIndexes one = (type, nameOrUuid) -> List.of(new Candidate(IdentityLine.ELASTIC, "People",
                UUID, NESTED_FIELDS));

        final Resolved untyped = IdentityIndexes.resolve(line("- identity: People, person Persona.Id, accounts "
                                                              + "Persona.Accounts.Name"), one);
        final Resolved missing = IdentityIndexes.resolve(line("- identity: Elastic Index People {" + UUID + "}, "
                                                              + "person Persona.Id, accounts Persona.Login, people "
                                                              + "Staff"), one);
        final Resolved dump = IdentityIndexes.resolve(line("- identity: Elastic Index People {" + UUID + "}, "
                                                           + "person Id, accounts Accounts.Name, people Persona, "
                                                           + "time DumpTime"), one);

        assertThat(untyped.resolved()).isTrue();
        assertThat(untyped.offered()).isEqualTo("- identity: Elastic Index People {" + UUID + "}, person "
                                                + "Persona.Id, accounts Persona.Accounts.Name");
        assertThat(missing.problem()).isEqualTo("Elastic Index People {" + UUID + "} has no field Staff.Persona.Id, "
                                                + "Staff.Persona.Login, Staff");
        assertThat(dump.resolved()).isTrue();
        assertThat(dump.offered()).isNull();
    }

    @Test
    void checkAgentsDocResolvesTheLineAndOffersItWrittenInFull() {
        final IdentityIndexes one = (type, nameOrUuid) -> "People".equals(nameOrUuid) || UUID.equals(nameOrUuid)
                ? List.of(new Candidate(IdentityLine.ELASTIC, "People", UUID, NESTED_FIELDS))
                : List.of();
        final Facts facts = new Facts(List.of(), List.of(), one);

        final List<Finding> untyped = InstructionChecks.check(null, """
                ## Accounts
                - identity: People, person Persona.Id, accounts Persona.Accounts.Name
                """, facts, false);
        final List<Finding> gone = InstructionChecks.check(null, """
                ## Accounts
                - identity: Elastic Index Staff, person Persona.Id, accounts Persona.Accounts.Name
                """, facts, false);
        final List<Finding> badField = InstructionChecks.check(null, """
                ## Accounts
                - identity: Elastic Index People {%s}, person Persona.Id, accounts Login
                """.formatted(UUID), facts, false);
        final List<Finding> fine = InstructionChecks.check(null, """
                ## Accounts
                - identity: Elastic Index People {%s}, person Persona.Id, accounts Persona.Accounts.Name
                """.formatted(UUID), facts, false);
        final List<Finding> unread = InstructionChecks.check(null, """
                ## Accounts
                - identity: People, person Persona.Id
                """, Facts.NONE, false);
        final List<Finding> withStatus = InstructionChecks.check(null, """
                ## Accounts
                - identity: Elastic Index People {%s}, person Persona.Id, accounts Persona.Accounts.Name, status S
                """.formatted(UUID), facts, false);

        assertThat(untyped).singleElement().satisfies(finding -> {
            assertThat(finding.kind()).isEqualTo(Kind.SUGGESTION);
            assertThat(finding.rule()).isEqualTo("identity_source");
            assertThat(finding.message()).contains("names no type");
            assertThat(finding.edits()).singleElement().satisfies(edit -> assertThat(edit.text()).isEqualTo(
                    "- identity: Elastic Index People {" + UUID + "}, person Persona.Id, accounts "
                    + "Persona.Accounts.Name"));
        });
        assertThat(gone).singleElement().satisfies(finding -> {
            assertThat(finding.kind()).isEqualTo(Kind.PROBLEM);
            assertThat(finding.message()).contains("No Elastic Index named Staff can be used by you");
            assertThat(finding.fix()).contains("{<uuid>}");
        });
        assertThat(badField).singleElement().satisfies(finding -> assertThat(finding.message())
                .contains("has no field Login"));
        assertThat(fine).isEmpty();
        assertThat(unread).singleElement().satisfies(finding -> {
            assertThat(finding.rule()).isEqualTo("unknown_accounts_line");
            assertThat(finding.message()).contains("has no accounts field");
            assertThat(finding.fix()).startsWith("- identity: <type> <name> {<uuid>}");
        });
        assertThat(withStatus).singleElement().satisfies(finding -> {
            assertThat(finding.kind()).isEqualTo(Kind.PROBLEM);
            assertThat(finding.message()).contains("'status S' option was removed");
            assertThat(finding.fix()).doesNotContain("status");
        });
    }

    private static String type(final String text) {
        return IdentityLine.parse(text, null).map(IdentityLine::type).orElse("unread");
    }

    private static IdentityLine line(final String text) {
        final Optional<IdentityLine> line = IdentityLine.parse(text, null);
        assertThat(line).as(IdentityLine.problem(text)).isPresent();
        return line.orElseThrow();
    }

    private static InstructionDoc doc(final String folder, final String text) {
        return new InstructionDoc(null, folder, text, List.of());
    }
}

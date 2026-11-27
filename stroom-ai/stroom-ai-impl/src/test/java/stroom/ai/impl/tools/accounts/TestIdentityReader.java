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

package stroom.ai.impl.tools.accounts;

import stroom.ai.api.ElasticDocumentPages;
import stroom.ai.api.ElasticDocumentPages.Hit;
import stroom.ai.api.ElasticDocumentPages.Page;
import stroom.ai.api.ElasticDocumentPages.PageRequest;
import stroom.ai.api.ElasticEsql;
import stroom.ai.impl.tools.accounts.Identity.Person;
import stroom.ai.impl.tools.accounts.Identity.Row;
import stroom.ai.impl.tools.instructions.IdentityIndexes.Candidate;
import stroom.ai.impl.tools.instructions.IdentityLine;
import stroom.query.api.ExpressionOperator;
import stroom.query.api.ExpressionTerm;

import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.mockito.Mockito;

import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.tuple;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.when;

class TestIdentityReader {

    private static final Candidate ELASTIC = new Candidate(IdentityLine.ELASTIC, "People", "people-uuid", Set.of());
    private static final Candidate LUCENE = new Candidate(IdentityLine.LUCENE, "Staff", "staff-uuid", Set.of());
    private static final Instant MAY_1 = Instant.parse("2026-05-01T00:00:00Z");
    private static final Instant MAY_2 = Instant.parse("2026-05-02T00:00:00Z");
    private static final Instant END = Instant.parse("2026-05-03T00:00:00Z");

    @Test
    void aPersonADocumentWithNestedAccountsIsReadByANestedMatchEachAccountItsOwnPrivilegedValue() {
        final ElasticDocumentPages documents = Mockito.mock(ElasticDocumentPages.class);
        when(documents.nestedFields(ELASTIC.docRef())).thenReturn(Set.of("Persona.Accounts"));
        when(documents.page(any())).thenReturn(new Page(List.of(new Hit("1", Map.of("Persona", Map.of(
                "Id", "P1", "Status", "Active", "Accounts", List.of(Map.of("Name", "jsmith"),
                        Map.of("Name", "CORP\\jsmith_a", "Privileged", true)))))), null, "{}", 1));
        final IdentityLine line = line("- identity: Elastic Index People, person Persona.Id, accounts "
                                       + "Persona.Accounts.Name, privileged Persona.Accounts.Privileged");

        final Identity identity = new IdentityReader(documents, null, null).read(line, ELASTIC, List.of("JSmith"),
                END, null, null);

        final ArgumentCaptor<PageRequest> asked = ArgumentCaptor.forClass(PageRequest.class);
        Mockito.verify(documents).page(asked.capture());
        assertThat(asked.getValue().matches()).singleElement().satisfies(match -> {
            assertThat(match.field()).isEqualTo("Persona.Accounts.Name");
            assertThat(match.values()).containsExactly("JSmith", "jsmith");
        });
        assertThat(asked.getValue().fields()).containsExactly("Persona.Id", "Persona.Accounts.Name",
                "Persona.Accounts.Privileged");
        final Person person = identity.person("p1").orElseThrow();
        assertThat(person.accounts()).extracting(Identity.Held::account, Identity.Held::privileged)
                .containsExactly(tuple("jsmith", false),
                        tuple("CORP\\jsmith_a", true));
        assertThat(identity.holders("jsmith_a")).singleElement().satisfies(holding ->
                assertThat(holding.person().id()).isEqualTo("P1"));
        assertThat(identity.otherAccounts(List.of("jsmith"))).containsExactly("CORP\\jsmith_a", "jsmith_a");
    }

    @Test
    void aFlatElasticIndexIsReadByEsqlTheHoldersThenEveryRowOfThePeopleFound() {
        final ElasticDocumentPages documents = Mockito.mock(ElasticDocumentPages.class);
        when(documents.nestedFields(ELASTIC.docRef())).thenReturn(Set.of());
        final ElasticEsql esql = Mockito.mock(ElasticEsql.class);
        final List<ElasticEsql.Column> columns = List.of(new ElasticEsql.Column("PersonId", "keyword"),
                new ElasticEsql.Column("Login", "keyword"), new ElasticEsql.Column("Admin", "boolean"));
        when(esql.query(any())).thenReturn(
                result(columns, List.of(List.of("P1", "jsmith", false))),
                result(columns, List.of(List.of("P1", "jsmith", false), List.of("P1", "jsmith_a", true))));
        final IdentityLine line = line("- identity: Elastic Index People, person PersonId, accounts Login, "
                                       + "privileged Admin");

        final Identity identity = new IdentityReader(documents, esql, null).read(line, ELASTIC, List.of("jsmith"),
                END, null, null);

        final ArgumentCaptor<ElasticEsql.Request> asked = ArgumentCaptor.forClass(ElasticEsql.Request.class);
        Mockito.verify(esql, Mockito.times(2)).query(asked.capture());
        assertThat(asked.getAllValues().get(0).pipeline()).isEqualTo("| WHERE TO_LOWER(TO_STRING(`Login`)) IN "
                                                                     + "(\"jsmith\") | KEEP `PersonId`, `Login`, "
                                                                     + "`Admin` | LIMIT 10000");
        assertThat(asked.getAllValues().get(1).pipeline()).startsWith("| WHERE TO_LOWER(TO_STRING(`PersonId`)) IN "
                                                                      + "(\"p1\")");
        Mockito.verify(documents, Mockito.never()).page(any());
        assertThat(identity.person("P1").orElseThrow().accounts()).extracting(Identity.Held::account)
                .containsExactly("jsmith", "jsmith_a");
        assertThat(identity.holders("jsmith_a").getFirst().held().privileged()).isTrue();
    }

    @Test
    void aLuceneIndexIsReadByStroomsSearchExactlyInEachFormEveryoneByAWildcard() {
        final List<ExpressionOperator> asked = new ArrayList<>();
        final IdentityReader.LuceneSearch lucene = (index, expression, fields, max) -> {
            asked.add(expression);
            assertThat(index).isEqualTo(LUCENE.docRef());
            assertThat(fields).containsExactly("PersonId", "Login");
            return List.of(Map.of("PersonId", "P1", "Login", "jsmith"), Map.of("PersonId", "P1", "Login",
                    "jsmith_a"), Map.of("PersonId", "P2", "Login", "adoe"));
        };
        final IdentityLine line = line("- identity: Lucene Index Staff, person PersonId, accounts Login");

        final Identity one = new IdentityReader(null, null, lucene).read(line, LUCENE, List.of("CORP\\JSmith"),
                END, null, null);
        final Identity everyone = new IdentityReader(null, null, lucene).read(line, LUCENE, null, END, null, null);

        assertThat(asked.getFirst().getChildren()).extracting(item -> ((ExpressionTerm) item).getValue())
                .containsExactly("CORP\\JSmith", "corp\\jsmith", "JSmith", "jsmith");
        assertThat(asked.get(1).getChildren()).extracting(item -> ((ExpressionTerm) item).getValue())
                .containsExactly("P1", "P2");
        // Everyone: the expression left to the search (every row).
        assertThat(asked.get(2)).isNull();
        assertThat(one.people()).hasSize(2);
        assertThat(everyone.people()).extracting(Person::id).containsExactly("P1", "P2");
    }

    @Test
    void aDumpIsReadAsOfTheLatestBeforeTheEndEarlierDumpsSayingWhenPeopleAndAccountsAppearedAsFactsOnly() {
        final ElasticDocumentPages documents = Mockito.mock(ElasticDocumentPages.class);
        when(documents.nestedFields(ELASTIC.docRef())).thenReturn(Set.of("Persona", "Persona.Accounts"));
        when(documents.page(any())).thenReturn(new Page(List.of(
                new Hit("d2", Map.of("DumpTime", MAY_2.toString(), "Persona", List.of(
                        person("P1", "jsmith", "jsmith_a"), person("P3", "bnew")))),
                new Hit("d1", Map.of("DumpTime", MAY_1.toEpochMilli(), "Persona", List.of(
                        person("P1", "jsmith"), person("P2", "gone", "gone_a"))))), null, "{}", 1));
        final IdentityLine line = line("- identity: Elastic Index Directory, person Id, accounts Accounts.Name, "
                                       + "people Persona, time DumpTime");

        final Identity identity = new IdentityReader(documents, null, null).read(line, ELASTIC, null, END, null,
                null);

        final ArgumentCaptor<PageRequest> asked = ArgumentCaptor.forClass(PageRequest.class);
        Mockito.verify(documents).page(asked.capture());
        assertThat(asked.getValue().range().to()).isEqualTo(END);
        assertThat(asked.getValue().sort().getFirst().descending()).isTrue();
        assertThat(asked.getValue().fields()).containsExactly("Persona.Id", "Persona.Accounts.Name", "DumpTime");
        assertThat(identity.asOf()).isEqualTo(MAY_2);
        final Person jsmith = identity.person("P1").orElseThrow();
        assertThat(jsmith.firstSeen()).isEqualTo(MAY_1);
        assertThat(jsmith.held("jsmith_a").orElseThrow().firstSeen()).isEqualTo(MAY_2);
        assertThat(jsmith.held("jsmith").orElseThrow().firstSeen()).isEqualTo(MAY_1);
        // In an earlier dump and not the latest: still holding their last dump's accounts, never taken to have left
        // (decided by the user 2026-11-27); the dumps they were in stated as a fact.
        final Person gone = identity.person("P2").orElseThrow();
        assertThat(gone.lastSeen()).isEqualTo(MAY_1);
        assertThat(gone.accountNames()).containsExactly("gone", "gone_a");
        assertThat(identity.holders("gone_a")).singleElement().satisfies(holding ->
                assertThat(holding.person().id()).isEqualTo("P2"));
        assertThat(identity.seen(gone)).isEqualTo(" (in its dump of " + MAY_1 + "; the latest is of " + MAY_2 + ")");
        assertThat(identity.seen(jsmith)).isEqualTo(" (in its dumps of " + MAY_1 + " to " + MAY_2 + ")");
        assertThat(identity.person("P3").orElseThrow().firstSeen()).isEqualTo(MAY_2);
    }

    @Test
    void aDumpForOnePersonKeepsOnlyThePeopleHoldingTheirAccounts() {
        final ElasticDocumentPages documents = Mockito.mock(ElasticDocumentPages.class);
        when(documents.page(any())).thenReturn(new Page(List.of(new Hit("d1", Map.of("DumpTime", MAY_1.toString(),
                "Persona", List.of(person("P1", "jsmith", "jsmith_a"), person("P2", "adoe"))))), null, "{}", 1));
        final IdentityLine line = line("- identity: Elastic Index Directory, person Id, accounts Accounts.Name, "
                                       + "people Persona, time DumpTime");

        final Identity identity = new IdentityReader(documents, null, null).read(line, ELASTIC, List.of("jsmith"),
                END, null, null);

        assertThat(identity.people()).extracting(Person::id).containsExactly("P1");
    }

    @Test
    void blankRowsAreLeftOutAndAnAccountIsHeldOnce() {
        final IdentityLine line = line("- identity: X, person P, accounts A");

        final Identity identity = Identity.of(line, "X", List.of(new Row("P1", "a1", null, null),
                new Row("P2", "a2", null, null), new Row(" ", "a3", null, null),
                new Row("P1", "a1", null, null)), List.of("a note"));

        assertThat(identity.person("P1").orElseThrow().accounts()).hasSize(1);
        assertThat(identity.seen(identity.person("P1").orElseThrow())).isEmpty();
        assertThat(identity.people()).hasSize(2);
        assertThat(identity.holders("a3")).isEmpty();
        assertThat(identity.notes()).containsExactly("a note");
        // Accounts held by two people tie them to no one person.
        final Identity shared = Identity.of(line, "X", List.of(new Row("P1", "duty", null, null),
                new Row("P2", "duty", null, null)), List.of());
        assertThat(shared.personOf(List.of("duty"))).isEmpty();
        assertThat(shared.otherAccounts(List.of("duty"))).isEmpty();
    }

    @Test
    void valuesAreReadThroughObjectsArraysAndDottedKeys() {
        assertThat(IdentityReader.values(Map.of("a", List.of(Map.of("b", "x"), Map.of("b", List.of("y", "z")))),
                "a.b")).containsExactly("x", "y", "z");
        assertThat(IdentityReader.values(Map.of("a.b", "x"), "a.b")).containsExactly("x");
        assertThat(IdentityReader.values(Map.of("a", Map.of("c", 1)), "a.b")).isEmpty();
        assertThat(IdentityReader.time("1777593600000")).isEqualTo(Instant.ofEpochMilli(1777593600000L));
        assertThat(IdentityReader.time("2026-05-01T10:00:00+10:00")).isEqualTo(MAY_1);
        assertThat(IdentityReader.time("not a time")).isNull();
    }

    // --------------------------------------------------------------------------------

    private static Map<String, Object> person(final String id, final String... accounts) {
        return Map.of("Id", id, "Accounts", List.of(accounts).stream().map(name -> Map.of("Name", name)).toList());
    }

    private static ElasticEsql.Result result(final List<ElasticEsql.Column> columns, final List<List<Object>> rows) {
        return ElasticEsql.Result.builder()
                .query("q")
                .indexName("people")
                .columns(columns)
                .rows(rows)
                .tookMs(1)
                .limit(10_000)
                .version("9.5.0")
                .build();
    }

    private static IdentityLine line(final String text) {
        return IdentityLine.parse(text, "the AGENTS doc in /").orElseThrow(() -> new AssertionError(
                IdentityLine.problem(text)));
    }
}

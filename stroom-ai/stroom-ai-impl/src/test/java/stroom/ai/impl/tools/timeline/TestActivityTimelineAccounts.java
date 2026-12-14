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

import stroom.ai.api.ElasticDocumentPages;
import stroom.ai.api.ElasticEsql;
import stroom.ai.api.ElasticKeyStreams.Side;
import stroom.ai.impl.AiAuditLog;
import stroom.ai.impl.AiWorkspaceConfig;
import stroom.ai.impl.FakeTabWorkspace;
import stroom.ai.impl.ReleaseInlineMocks;
import stroom.ai.impl.TabSnapshots;
import stroom.ai.impl.tools.FormAnswers;
import stroom.ai.impl.tools.ModelSideCalls;
import stroom.ai.impl.tools.SessionLimits;
import stroom.ai.impl.tools.ToolCallContext;
import stroom.ai.impl.tools.ToolCaller;
import stroom.ai.impl.tools.ToolCalls;
import stroom.ai.impl.tools.ToolSession;
import stroom.ai.impl.tools.UserQuestions;
import stroom.ai.impl.tools.accounts.AccountLinksKept;
import stroom.ai.impl.tools.accounts.IdentitySources;
import stroom.ai.impl.tools.documents.DocumentAccess;
import stroom.ai.impl.tools.instructions.AccountRules;
import stroom.ai.impl.tools.instructions.AgentInstructions;
import stroom.ai.impl.tools.instructions.IdentityIndexes;
import stroom.ai.impl.tools.instructions.IdentityLine;
import stroom.ai.impl.tools.instructions.IndexFieldNames;
import stroom.ai.impl.tools.instructions.InstructionRules;
import stroom.ai.impl.tools.instructions.InstructionRules.FieldRule;
import stroom.ai.impl.tools.query.DataSourceAccess;
import stroom.ai.impl.tools.query.DataSourceDocumentation;
import stroom.ai.impl.tools.query.IndexDataChecks;
import stroom.ai.impl.tools.query.IndexSearches;
import stroom.ai.impl.tools.sequence.InMemoryKeyStreams;
import stroom.ai.impl.tools.sequence.JoinKeys;
import stroom.ai.impl.tools.skills.SkillCatalogue;
import stroom.ai.impl.tools.streams.IndexingTrace;
import stroom.ai.impl.tools.streams.StreamProvenance;
import stroom.ai.impl.workspace.SessionWorkspace;
import stroom.ai.impl.workspace.WorkspacePath;
import stroom.docref.DocRef;
import stroom.query.api.datasource.FindFieldCriteria;
import stroom.query.api.datasource.QueryField;
import stroom.query.impl.QueryService;
import stroom.search.elastic.shared.ElasticIndexDoc;
import stroom.util.json.JsonUtil;
import stroom.util.shared.ResultPage;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.api.io.TempDir;
import org.mockito.Mockito;

import java.nio.file.Path;
import java.time.Instant;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.tuple;

/// A person's other accounts in `activity_timeline` over [InMemoryKeyStreams], where the source is read by logon id:
/// an admin account on their host near in time on two days linked by its behaviour, an account they ran as linked by
/// the elevation, a name match alone left out and put to the user, an `## Accounts` rule's link never seen together
/// worth a look, a never line blocking, the user's word kept for the chat, and the lines offered. A linked account's
/// events are in lanes of their own, labelled by the account.
@ExtendWith(ReleaseInlineMocks.class)
@SuppressWarnings("unchecked")
class TestActivityTimelineAccounts {

    private static final int CHAT = 1;
    private static final DocRef ENDPOINT = new DocRef(ElasticIndexDoc.TYPE, "endpoint-uuid", "Endpoint");
    private static final String FOLDER = "/outputs/timelines/jsmith/";

    @TempDir
    Path tempDir;

    private final InMemoryKeyStreams streams = new InMemoryKeyStreams();
    private final DataSourceAccess dataSourceAccess = Mockito.mock(DataSourceAccess.class);
    private final QueryService queryService = Mockito.mock(QueryService.class);
    private final AgentInstructions agentInstructions = Mockito.mock(AgentInstructions.class);
    private FakeTabWorkspace files;
    private ActivityTimelineTool tool;
    private List<Map<String, Object>> endpoint;
    private int eventId;

    @BeforeEach
    void setUp() {
        files = new FakeTabWorkspace(tempDir);
        Mockito.when(files.workspace().readLines(Mockito.anyInt(), Mockito.any(WorkspacePath.class),
                Mockito.anyLong(), Mockito.anyInt())).thenAnswer(invocation -> files.content(
                invocation.<WorkspacePath>getArgument(1).path()).orElse("").lines().toList());
        Mockito.when(dataSourceAccess.find(Mockito.anyString())).thenAnswer(invocation ->
                ENDPOINT.getName().equals(invocation.getArgument(0))
                        ? List.of(ENDPOINT)
                        : List.of());
        final Map<String, String> mapping = Map.of("EventTime", "date", "UserName", "keyword", "Computer",
                "keyword", "Process", "keyword", "WindowTitle", "keyword", "Action", "keyword", "RunAs", "keyword",
                "StreamId", "long", "EventId", "long");
        Mockito.when(queryService.findFields(Mockito.any())).thenAnswer(invocation -> {
            final List<QueryField> fields = new ArrayList<>();
            mapping.forEach((name, type) -> fields.add("date".equals(type)
                    ? QueryField.createDate(name)
                    : "long".equals(type)
                            ? QueryField.createId(name)
                            : QueryField.createKeyword(name)));
            invocation.<FindFieldCriteria>getArgument(0);
            return new ResultPage<>(fields);
        });
        // The site's ## Fields name the field holding the account a user ran as.
        Mockito.when(agentInstructions.fieldsRuled(Mockito.any(), Mockito.any())).thenReturn(Map.of(
                InstructionRules.RUN_AS_FIELD, new FieldRule(List.of("RunAs"), "/")));
        endpoint = streams.add(ENDPOINT, "EventTime", mapping);
        tool = new ActivityTimelineTool(files.workspace(), () -> streams, dataSourceAccess, () -> queryService,
                Mockito.mock(AiAuditLog.class), Mockito.mock(TimelineEventXml.class),
                new TimelineFields(agentInstructions, dataSourceAccess, Optional.empty(),
                        () -> Mockito.mock(DataSourceDocumentation.class)),
                new TimelineSourceChoice(dataSourceAccess, () -> Mockito.mock(TabSnapshots.class),
                        IndexDataChecks.allHoldData()),
                () -> Mockito.mock(SkillCatalogue.class), Mockito.mock(DocumentAccess.class), agentInstructions,
                () -> Mockito.mock(ElasticEsql.class), () -> Mockito.mock(DataSourceDocumentation.class),
                () -> Mockito.mock(StreamProvenance.class), () -> Mockito.mock(IndexingTrace.class));

        for (final String day : List.of("10", "11")) {
            event("jsmith", day, "09:00", "ws-01", "WINWORD.EXE", "Q3 Proposal.docx - Word", null);
            // Their admin account on their host minutes later, both days: its behaviour links it.
            event("jsmith_a", day, "09:05", "ws-01", "mmc.exe", "Computer Management", null);
            event("jsmith", day, "09:20", "ws-01", "chrome.exe", "News - Google Chrome", null);
        }
        // Someone else's account holding their name, on another host, hours away: a name match alone.
        event("jsmith1", "10", "14:00", "ws-09", "EXCEL.EXE", "Budget.xlsx - Excel", null);
        // Another person on their host: no name in common, so never looked for.
        event("bob", "10", "09:10", "ws-01", "EXCEL.EXE", "Sales.xlsx - Excel", null);
        // They ran as another account, which then worked on a server.
        event("jsmith", "11", "10:00", "ws-01", "runas.exe", "Run as", "ops7");
        event("ops7", "11", "10:01", "srv-01", "cmd.exe", "Administrator: cmd", null);
    }

    @Test
    void anAccountLinkedByBehaviourOrElevationIsInLanesOfItsOwnAndANameMatchAloneIsLeftOut() {
        final Map<String, Object> result = json(mcp(), arguments(Map.of()));

        final Map<String, Object> found = (Map<String, Object>) result.get("other_accounts_found");
        assertThat((List<Map<String, Object>>) found.get("linked")).extracting(one -> one.get("account"),
                one -> one.get("by")).containsExactlyInAnyOrder(
                tuple("jsmith_a", "on the same host as jsmith within 15 minutes on 2 days"),
                tuple("ops7", "1 event(s) naming both (one ran as the other)"));
        assertThat((List<Map<String, Object>>) found.get("not_linked")).singleElement().satisfies(one -> {
            assertThat(one).containsEntry("account", "jsmith1");
            assertThat(String.valueOf(one.get("by"))).startsWith("a name match alone (jsmith in jsmith1)");
        });
        assertThat(String.valueOf(found.get("to_ask"))).contains("jsmith1", TimelineAccounts.ACCOUNT_LINKS_ARG);
        // jsmith1's event is left out; bob's was never read.
        assertThat(result).containsEntry("events_read", 8L);
        assertThat((List<String>) result.get("hosts")).contains("ws-01", "ws-01 (jsmith_a)", "srv-01 (ops7)")
                .noneMatch(host -> host.contains("jsmith1") || host.contains("ws-09"));
        final String sessions = files.content(FOLDER + ActivityTimelineTool.SESSIONS_FILE).orElseThrow();
        assertThat(sessions).contains(",ws-01 (jsmith_a),mmc.exe,").contains(",srv-01 (ops7),cmd.exe,")
                .doesNotContain("Sales.xlsx").doesNotContain("Budget.xlsx");
        // The name candidates were found by one aggregate of the user field (any case), the account ran as by one
        // of the user and run as fields; the source read once for all of them.
        assertThat(streams.keyed()).extracting(Side::filter).anySatisfy(filter -> assertThat(filter.toString())
                .contains("*jsmith*"));
        assertThat(streams.keyed()).anySatisfy(side -> assertThat(side.keys()).extracting(key -> key.field())
                .containsExactly("UserName", "RunAs"));
        assertThat(streams.scanned()).hasSize(1).allSatisfy(side -> assertThat(side.terms().getFirst())
                .containsExactlyInAnyOrder("jsmith", "jsmith_a", "jsmith1", "ops7"));
        // The evidence's links are kept for the chat's later calls.
        assertThat(AccountLinksKept.read(workspace()).linkedTo(List.of("jsmith")))
                .containsExactlyInAnyOrder("jsmith_a", "ops7");
        assertThat((Map<String, Object>) ((List<Map<String, Object>>) result.get("sources")).getFirst()
                .get("accounts")).containsOnlyKeys("jsmith", "jsmith_a", "ops7");
    }

    @Test
    void anAccountOthersAlsoRunAsInThePeriodIsSharedAndNeverLinkedToThePerson() {
        // Another person also ran as ops7 (a built-in administrator account, say) in the period.
        event("bob", "10", "11:00", "ws-07", "runas.exe", "Run as", "ops7");

        final Map<String, Object> result = json(mcp(), arguments(Map.of()));

        final Map<String, Object> found = (Map<String, Object>) result.get("other_accounts_found");
        assertThat((List<Map<String, Object>>) found.get("linked")).extracting(one -> one.get("account"))
                .containsExactly("jsmith_a");
        assertThat(String.valueOf(found.get("notes"))).contains("Endpoint: ops7 was also run as by 1 other "
                                                                + "account(s) in the period (bob): a shared "
                                                                + "account, linked to no one person.");
        assertThat((List<String>) result.get("hosts")).noneMatch(host -> host.contains("ops7"));
        assertThat(AccountLinksKept.read(workspace()).linkedTo(List.of("jsmith"))).containsExactly("jsmith_a");
        // Found by one aggregate of the run as and user fields, ops7 as its terms.
        assertThat(streams.keyed()).anySatisfy(side -> {
            assertThat(side.keys()).extracting(key -> key.field()).containsExactly("RunAs", "UserName");
            assertThat(side.terms().getFirst()).containsExactly("ops7");
        });
    }

    @Test
    void anAgentsDocsRuleLinksAsWrittenFlaggingAPairNeverSeenTogetherAndANeverLineBlocks() {
        Mockito.when(agentInstructions.accountsRuled(Mockito.any(), Mockito.any())).thenReturn(AccountRules.parse("""
                - domain corp.example: admin adm-{user}
                - never: svc_*
                """, "the AGENTS doc in /Indexes"));
        // An admin account of the rule's shape, on a server days later: never seen with them.
        event("adm-jsmith@corp.example", "12", "22:00", "srv-07", "ssh", "root shell", null);
        event("svc_jsmith", "10", "09:06", "ws-01", "backup.exe", "Backup", null);

        final Map<String, Object> result = json(mcp(), arguments(Map.of("time_to", "2026-11-13T00:00:00Z")));

        final Map<String, Object> found = (Map<String, Object>) result.get("other_accounts_found");
        assertThat((List<Map<String, Object>>) found.get("linked")).anySatisfy(one -> assertThat(one)
                .containsEntry("account", "adm-jsmith@corp.example").containsEntry("label", "admin")
                .containsEntry("by", "the line '- domain corp.example: admin adm-{user}' (the AGENTS doc in "
                                     + "/Indexes)")
                .containsEntry("worth_a_look", "linked by a rule, but never seen with jsmith in the period (no host "
                                               + "shared, never within 15 minutes): worth a look"));
        assertThat((List<Map<String, Object>>) found.get("not_linked")).anySatisfy(one -> assertThat(one)
                .containsEntry("account", "svc_jsmith")
                .containsEntry("by", "the line '- never: svc_*' (the AGENTS doc in /Indexes): never a person's own"));
        assertThat((List<String>) result.get("hosts")).contains("srv-07 (admin adm-jsmith@corp.example)");
    }

    @Test
    void aLogonIdGivenInTheCallThatARuleWouldLinkIsStillLabelledLinked() {
        // Case 124: the model passed the admin account itself, which the ## Accounts rule links.
        Mockito.when(agentInstructions.accountsRuled(Mockito.any(), Mockito.any())).thenReturn(AccountRules.parse("""
                - any domain: admin {user}_a
                """, "the AGENTS doc in /Indexes"));

        final Map<String, Object> result = json(mcp(), arguments(Map.of(ActivityTimelineTool.LOGON_IDS_ARG,
                List.of("jsmith_a"))));

        final Map<String, Object> found = (Map<String, Object>) result.get("other_accounts_found");
        assertThat(found).as(String.valueOf(result)).isNotNull();
        assertThat((List<Map<String, Object>>) found.get("linked")).anySatisfy(one -> assertThat(one)
                .containsEntry("account", "jsmith_a").containsEntry("to", "jsmith").containsEntry("label", "admin")
                .containsEntry("by", "the line '- any domain: admin {user}_a' (the AGENTS doc in /Indexes)"));
        assertThat((List<String>) result.get("hosts")).contains("ws-01", "ws-01 (admin jsmith_a)");
    }

    @Test
    void aLogonIdGivenInTheCallThatNothingWouldLinkStaysTheirOwn() {
        Mockito.when(agentInstructions.accountsRuled(Mockito.any(), Mockito.any())).thenReturn(AccountRules.parse("""
                - any domain: admin {user}_a
                """, "the AGENTS doc in /Indexes"));

        final Map<String, Object> result = json(mcp(), arguments(Map.of(ActivityTimelineTool.LOGON_IDS_ARG,
                List.of("bob"))));

        final Map<String, Object> found = (Map<String, Object>) result.get("other_accounts_found");
        assertThat((List<Map<String, Object>>) found.get("linked")).noneMatch(one -> "bob".equals(
                one.get("account")));
        // bob's event is the person's own: on its host's lane, not one of a linked account.
        assertThat((List<String>) result.get("hosts")).noneMatch(host -> host.contains("(bob)"));
        assertThat((Map<String, Object>) ((List<Map<String, Object>>) result.get("sources")).getFirst()
                .get("accounts")).containsKey("bob");
    }

    @Test
    void aNameCandidateTheUserConfirmsInTheChatsFormIsLinkedAndKeptForTheChat() {
        final FormAnswers answers = FormAnswers.answering(Map.of("account_1", TimelineAccounts.THEIRS));

        final String text = text(chat(answers), arguments(Map.of()));

        assertThat(answers.asked()).singleElement().asString().startsWith("These accounts hold jsmith's name, but "
                                                                         + "nothing shows they are theirs");
        assertThat(text).contains("- jsmith1: linked to jsmith, by the user's answer in this chat (theirs)");
        assertThat(AccountLinksKept.read(workspace()).answered("jsmith1", List.of("jsmith"))).hasValueSatisfying(
                entry -> assertThat(entry.linked()).isTrue());
        // A later call in the chat isn't asked again: the answer is kept.
        final FormAnswers again = FormAnswers.answering(Map.of());
        assertThat(text(chat(again), arguments(Map.of()))).contains("ws-09 (jsmith1)");
        assertThat(again.asked()).isEmpty();
    }

    @Test
    void theUsersWordGivenInTheCallComesFirstAndARejectedLinkOffersANotLinkedLine() {
        final Map<String, Object> result = json(mcp(), arguments(Map.of(TimelineAccounts.ACCOUNT_LINKS_ARG,
                Map.of("jsmith_a", false, "jsmith1", true))));

        final Map<String, Object> found = (Map<String, Object>) result.get("other_accounts_found");
        assertThat((List<Map<String, Object>>) found.get("not_linked")).anySatisfy(one -> assertThat(one)
                .containsEntry("account", "jsmith_a").containsEntry("by", "the user's answer in this chat (not "
                                                                          + "theirs)"));
        assertThat((List<Map<String, Object>>) found.get("linked")).anySatisfy(one -> assertThat(one)
                .containsEntry("account", "jsmith1"));
        final Map<String, Object> offered = (Map<String, Object>) found.get("accounts_lines_to_offer");
        assertThat((List<Map<String, Object>>) offered.get("lines")).extracting(one -> one.get("line"))
                .containsExactly("- not linked: jsmith_a");
        assertThat(String.valueOf(offered.get("how"))).contains("propose_instructions", "Edit");
        assertThat((List<String>) result.get("hosts")).doesNotContain("ws-01 (jsmith_a)").contains("ws-09 (jsmith1)");
        // A rejected account isn't read again in the chat.
        streams.scanned().clear();
        json(mcp(), arguments(Map.of()));
        assertThat(streams.scanned().getFirst().terms().getFirst()).doesNotContain("jsmith_a");
    }

    @Test
    void accountLinksThatArentAccountsWithTrueOrFalseAreRefused() {
        assertThat(text(mcp(), arguments(Map.of(TimelineAccounts.ACCOUNT_LINKS_ARG, List.of("jsmith_a")))))
                .isEqualTo("Error: account_links is an object of accounts, each true (the person's, as the user "
                           + "says) or false (not theirs).");
        assertThat(text(mcp(), arguments(Map.of(TimelineAccounts.ACCOUNT_LINKS_ARG, Map.of("jsmith_a",
                "maybe"))))).isEqualTo("Error: account_links: 'jsmith_a' needs true (the person's) or false (not "
                                       + "theirs).");
    }

    @Test
    void anIdentitySourceLinksEveryAccountThePersonHoldsAndAnotherPersonsAccountIsNotTheirs() {
        identitySource();
        event("ops-js", "10", "16:00", "srv-02", "psql", "db shell", null);

        final Map<String, Object> result = json(mcp(), arguments(Map.of()));

        final Map<String, Object> found = (Map<String, Object>) result.get("other_accounts_found");
        assertThat((List<Map<String, Object>>) found.get("linked")).anySatisfy(one -> assertThat(one)
                .containsEntry("account", "ops-js")
                .containsEntry("by", "the identity source '- identity: Elastic Index People {people-uuid}, person "
                                     + "Persona.Id, accounts Persona.Accounts.Name' (the AGENTS doc in /): held by "
                                     + "person P1"));
        assertThat((List<Map<String, Object>>) found.get("not_linked")).anySatisfy(one -> {
            assertThat(one).containsEntry("account", "jsmith1");
            assertThat(String.valueOf(one.get("by"))).endsWith("held by person P2, not P1");
        });
        // Nothing left to ask: the source settled the name match.
        assertThat(found).doesNotContainKey("to_ask");
        assertThat((List<String>) result.get("hosts")).contains("srv-02 (ops-js)");
        assertThat(streams.scanned().getFirst().terms().getFirst()).contains("ops-js");
    }

    @Test
    void aLogonIdGivenInTheCallThatTheIdentitySourceWouldLinkIsStillLabelledLinked() {
        // Case 125: the model passed the account the identity source holds as the person's itself.
        identitySource();
        event("ops-js", "10", "16:00", "srv-02", "psql", "db shell", null);

        final Map<String, Object> result = json(mcp(), arguments(Map.of(ActivityTimelineTool.LOGON_IDS_ARG,
                List.of("ops-js"))));

        final Map<String, Object> found = (Map<String, Object>) result.get("other_accounts_found");
        assertThat((List<Map<String, Object>>) found.get("linked")).anySatisfy(one -> assertThat(one)
                .containsEntry("account", "ops-js").containsEntry("to", "jsmith")
                .containsEntry("by", "the identity source '- identity: Elastic Index People {people-uuid}, person "
                                     + "Persona.Id, accounts Persona.Accounts.Name' (the AGENTS doc in /): held by "
                                     + "person P1"));
        assertThat((List<String>) result.get("hosts")).contains("srv-02 (ops-js)");
    }

    @Test
    void withoutAnIdentityLineIndexesAreLookedAtOnlyWhenAskedAndOneFoundIsOnlyOffered() {
        final DocRef people = new DocRef(ElasticIndexDoc.TYPE, "people-uuid", "People");
        Mockito.when(dataSourceAccess.listUsable()).thenReturn(List.of(ENDPOINT, people));
        final IndexFieldNames indexFieldNames = Mockito.mock(IndexFieldNames.class);
        Mockito.when(indexFieldNames.fields(people)).thenReturn(Set.of("PersonId", "Login"));
        final TimelineFields fields = Mockito.mock(TimelineFields.class);
        Mockito.when(fields.find(Mockito.any(), Mockito.eq(people), Mockito.eq(InstructionRules.PERSON_FIELD),
                Mockito.any(), Mockito.any())).thenReturn(Optional.of(new TimelineFields.Found("PersonId",
                TimelineFields.Origin.CONVENTION, null)));
        Mockito.when(fields.find(Mockito.any(), Mockito.eq(people), Mockito.eq(InstructionRules.USER_FIELD),
                Mockito.any(), Mockito.any())).thenReturn(Optional.of(new TimelineFields.Found("Login",
                TimelineFields.Origin.CONVENTION, null)));
        Mockito.when(fields.find(Mockito.any(), Mockito.eq(people), Mockito.eq(InstructionRules.HOST_FIELD),
                Mockito.any(), Mockito.any())).thenReturn(Optional.empty());
        final ElasticDocumentPages documents = Mockito.mock(ElasticDocumentPages.class);
        tool.setIdentitySources(new IdentitySources(agentInstructions, indexFieldNames, dataSourceAccess,
                () -> documents, () -> Mockito.mock(ElasticEsql.class), Mockito.mock(IndexSearches.class),
                () -> fields));

        // Not asked: no index is looked at for one to offer (decided by the user 2026-11-27).
        final Map<String, Object> unasked = json(mcp(), arguments(Map.of()));
        assertThat(String.valueOf(unasked.get("other_accounts_found"))).doesNotContain("- identity:");
        Mockito.verify(indexFieldNames, Mockito.never()).fields(people);
        Mockito.verify(fields, Mockito.never()).find(Mockito.any(), Mockito.eq(people), Mockito.any(), Mockito.any(),
                Mockito.any());

        // Asked ("find"): the indexes looked at, and the one found offered.
        final Map<String, Object> result = json(mcp(), arguments(Map.of(IdentitySources.IDENTITY_ARG, "Find")));

        final Map<String, Object> found = (Map<String, Object>) result.get("other_accounts_found");
        final Map<String, Object> offered = (Map<String, Object>) found.get("accounts_lines_to_offer");
        assertThat((List<Map<String, Object>>) offered.get("lines")).anySatisfy(one -> {
            assertThat(one).containsEntry("line", "- identity: Elastic Index People {people-uuid}, person "
                                                  + "PersonId, accounts Login");
            assertThat(String.valueOf(one.get("why"))).contains("isn't used unasked");
        });
        // Never read unasked.
        Mockito.verifyNoInteractions(documents);
    }

    @Test
    void anIdentityLineGivenForTheCallThatCantBeReadIsRefused() {
        tool.setIdentitySources(new IdentitySources(agentInstructions, Mockito.mock(IndexFieldNames.class),
                dataSourceAccess, () -> Mockito.mock(ElasticDocumentPages.class),
                () -> Mockito.mock(ElasticEsql.class), Mockito.mock(IndexSearches.class),
                () -> Mockito.mock(TimelineFields.class)));

        assertThat(text(mcp(), arguments(Map.of(IdentitySources.IDENTITY_ARG, "People, person PersonId"))))
                .startsWith("Error: identity: '- identity: People, person PersonId' has no accounts field");
    }

    @Test
    void aSourceReadByPersonIdLooksForNoOtherAccounts() {
        // Where the index has a person field, every account carrying the person id is theirs already.
        final TimelineReader.Source source = new TimelineReader.Source("Endpoint", ENDPOINT, "PersonId",
                JoinKeys.Kind.TEXT, List.of(), "Computer", null, null, null, null, null, true, List.of(), false,
                List.of(), List.of("P10001"), PersonScope.By.PERSON);

        final TimelineAccounts.Prepared prepared = new TimelineAccounts(streams).prepare(new TimelineAccounts.Asked(
                        List.of("jsmith"), List.of(), Map.of(), Map.of(), Map.of(), null), List.of(source), null,
                Instant.now().plusSeconds(60), () -> false);

        assertThat(prepared.sources()).containsExactly(source);
        assertThat(prepared.found()).isEmpty();
        assertThat(streams.keyed()).isEmpty();
    }

    // ------------------------------------------------------------------------------------------------

    @Test
    void lanesByAccountShowEachLinkedAccountAcrossHostsAndAPairItsHostWithoutTheAccount() {
        json(mcp(), arguments(Map.of("lanes", "account")));
        assertThat(spanColumn("lane")).containsExactlyInAnyOrder("jsmith", "jsmith_a", "ops7");
        assertThat(spanColumn("account")).containsExactlyInAnyOrder("jsmith", "jsmith_a", "ops7");

        json(mcp(), arguments(Map.of("lanes", "host+account")));
        assertThat(spanColumn("lane")).containsExactlyInAnyOrder("ws-01 / jsmith", "ws-01 / jsmith_a",
                "srv-01 / ops7");

        // By host, as before: a linked account's host with the account.
        json(mcp(), arguments(Map.of()));
        assertThat(spanColumn("lane")).containsExactlyInAnyOrder("ws-01", "ws-01 (jsmith_a)", "srv-01 (ops7)");
    }

    @Test
    void linkedAccountsAreRecommendedFirstWhileTheLanesStayByHost() {
        // The spans view's lanes (the levels view, the default since 2026-11-30, has its own).
        final Map<String, Object> result = json(mcp(), arguments(Map.of("view", "spans")));

        final Map<String, Object> lanes = (Map<String, Object>) ((Map<String, Object>) result.get("view"))
                .get("lanes");
        assertThat(lanes).containsEntry("by", "host");
        assertThat((List<String>) lanes.get("recommended")).first().isEqualTo("account");
        assertThat(String.valueOf(lanes.get("said"))).startsWith("Lanes by host (3 lanes). Recommended: account (3 "
                                                                 + "accounts: jsmith, jsmith_a, ops7)");
        assertThat(spanColumn("lane")).containsExactlyInAnyOrder("ws-01", "ws-01 (jsmith_a)", "srv-01 (ops7)");
    }

    // The distinct values of a column of the person's own focus spans in spans.csv.
    private List<String> spanColumn(final String column) {
        final List<String> lines = files.content(FOLDER + ActivityTimelineTool.SPANS_FILE).orElseThrow().lines()
                .toList();
        final List<String> header = List.of(lines.getFirst().split(",", -1));
        return lines.subList(1, lines.size()).stream()
                .map(line -> List.of(line.split(",", -1)))
                .filter(cells -> "focus".equals(cells.get(header.indexOf("kind"))))
                .map(cells -> cells.get(header.indexOf(column)))
                .distinct()
                .toList();
    }

    // The site's identity source: jsmith holds ops-js (no name in common, never run as); jsmith1 is P2's.
    private void identitySource() {
        final IdentityLine line = IdentityLine.parse("- identity: Elastic Index People {people-uuid}, person "
                                                     + "Persona.Id, accounts Persona.Accounts.Name",
                "the AGENTS doc in /").orElseThrow();
        Mockito.when(agentInstructions.identityRuled(Mockito.any(), Mockito.any())).thenReturn(Optional.of(line));
        final IndexFieldNames indexFieldNames = Mockito.mock(IndexFieldNames.class);
        Mockito.when(indexFieldNames.identityIndexes()).thenReturn((type, nameOrUuid) -> List.of(
                new IdentityIndexes.Candidate(IdentityLine.ELASTIC, "People", "people-uuid", Set.of())));
        final ElasticDocumentPages documents = Mockito.mock(ElasticDocumentPages.class);
        Mockito.when(documents.nestedFields(Mockito.any())).thenReturn(Set.of("Persona.Accounts"));
        Mockito.when(documents.page(Mockito.any())).thenReturn(new ElasticDocumentPages.Page(List.of(
                new ElasticDocumentPages.Hit("1", Map.of("Persona", Map.of("Id", "P1", "Accounts", List.of(
                        Map.of("Name", "jsmith"), Map.of("Name", "ops-js"))))),
                new ElasticDocumentPages.Hit("2", Map.of("Persona", Map.of("Id", "P2", "Accounts", List.of(
                        Map.of("Name", "jsmith1")))))), null, "{}", 1));
        tool.setIdentitySources(new IdentitySources(agentInstructions, indexFieldNames, dataSourceAccess,
                () -> documents, () -> Mockito.mock(ElasticEsql.class), Mockito.mock(IndexSearches.class),
                () -> Mockito.mock(TimelineFields.class)));
    }

    private SessionWorkspace workspace() {
        return new SessionWorkspace(files.workspace(), CHAT);
    }

    private Map<String, Object> arguments(final Map<String, Object> more) {
        final Map<String, Object> arguments = new LinkedHashMap<>();
        arguments.put("entity", "jsmith");
        arguments.put("time_from", "2026-11-10T00:00:00Z");
        arguments.put("time_to", "2026-11-12T00:00:00Z");
        arguments.put("sources", new ArrayList<>(List.of(endpointSource())));
        arguments.putAll(more);
        return arguments;
    }

    private static Map<String, Object> endpointSource() {
        final Map<String, Object> source = new LinkedHashMap<>();
        source.put("index", "Endpoint");
        source.put("user", "UserName");
        source.put("host", "Computer");
        source.put("process", "Process");
        source.put("title", "WindowTitle");
        source.put("roles", Map.of("focus", Map.of("where", List.of(Map.of("field", "Action", "value",
                "focus")))));
        return source;
    }

    private void event(final String user,
                       final String day,
                       final String time,
                       final String host,
                       final String process,
                       final String title,
                       final String runAs) {
        final Map<String, Object> event = new LinkedHashMap<>();
        event.put("EventTime", Instant.parse("2026-11-" + day + "T" + time + ":00Z").toEpochMilli());
        event.put("UserName", user);
        event.put("Computer", host);
        event.put("Action", "focus");
        event.put("Process", process);
        event.put("WindowTitle", title);
        if (runAs != null) {
            event.put("RunAs", runAs);
        }
        event.put("StreamId", 7L);
        event.put("EventId", (long) ++eventId);
        endpoint.add(event);
    }

    private ToolCallContext mcp() {
        return ToolCallContext.builder(new ToolSession(ToolSession.Kind.MCP, "mcp-1",
                        new ToolCaller(ToolCaller.Kind.EXTERNAL_CLIENT, "A client")))
                .workspace(workspace())
                .userQuestions(UserQuestions.NONE)
                .limits(SessionLimits.lookedUp(AiWorkspaceConfig::new))
                .build();
    }

    private ToolCallContext chat(final UserQuestions questions) {
        return ToolCallContext.builder(ToolSession.chat(CHAT))
                .workspace(workspace())
                .userQuestions(questions)
                .limits(SessionLimits.lookedUp(AiWorkspaceConfig::new))
                .sideCalls(ModelSideCalls.NONE)
                .build();
    }

    private String text(final ToolCallContext context, final Map<String, Object> arguments) {
        return tool.execute(ToolCalls.call(ActivityTimelineTool.NAME, JsonUtil.writeValueAsString(arguments, false)),
                context).text();
    }

    private Map<String, Object> json(final ToolCallContext context, final Map<String, Object> arguments) {
        final String text = text(context, arguments);
        assertThat(text).as(text).startsWith("{");
        return (Map<String, Object>) longs(JsonUtil.readValue(text, Map.class));
    }

    // The value with every whole number as a Long, as JSON reads small ones as Integers.
    private static Object longs(final Object value) {
        if (value instanceof final Integer number) {
            return number.longValue();
        } else if (value instanceof final Map<?, ?> map) {
            final Map<Object, Object> copy = new LinkedHashMap<>();
            map.forEach((key, item) -> copy.put(key, longs(item)));
            return copy;
        } else if (value instanceof final List<?> list) {
            return list.stream().map(TestActivityTimelineAccounts::longs).toList();
        }
        return value;
    }
}

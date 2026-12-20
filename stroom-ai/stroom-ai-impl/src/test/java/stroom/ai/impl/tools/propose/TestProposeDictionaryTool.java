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

package stroom.ai.impl.tools.propose;

import stroom.ai.impl.AiWorkspaceConfig;
import stroom.ai.impl.FakeTabWorkspace;
import stroom.ai.impl.TabSnapshots;
import stroom.ai.impl.TabSnapshots.StoredPart;
import stroom.ai.impl.TabSnapshots.StoredTabSnapshot;
import stroom.ai.impl.TabSnapshots.UnsavedPart;
import stroom.ai.impl.UserActions;
import stroom.ai.impl.tools.ToolCall;
import stroom.ai.impl.tools.ToolCalls;
import stroom.ai.impl.tools.ToolName;
import stroom.ai.impl.tools.ToolResult;
import stroom.ai.impl.tools.ToolRunContext;
import stroom.ai.impl.tools.ToolSession;
import stroom.ai.impl.tools.documents.DocumentAccess;
import stroom.ai.impl.tools.query.StroomSearchSettings;
import stroom.ai.impl.workspace.WorkspacePath;
import stroom.ai.shared.AiTabSnapshotPart;
import stroom.dictionary.api.WordListProvider;
import stroom.dictionary.shared.WordList;
import stroom.docref.DocRef;
import stroom.util.json.JsonUtil;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.mockito.Mockito;

import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.OptionalInt;

import static org.assertj.core.api.Assertions.assertThat;

/// propose_dictionary: the words read in code from a column of a workspace table in each area the agent reads, what
/// was dropped, the Lucene clause limit and size cap, the button for a new Dictionary, and the replacement of the
/// own words of the Dictionary in the attached tab.
class TestProposeDictionaryTool {

    private static final int CHAT = 4;
    private static final String DICTIONARY_UUID = "5b0c1d2e-3f40-4a5b-8c6d-7e8f9a0b1c2d";
    private static final DocRef DICTIONARY = new DocRef("Dictionary", DICTIONARY_UUID, "Top hosts");
    private static final DocRef IMPORTED = new DocRef("Dictionary", "6c1d2e3f-4051-4b6c-9d7e-8f9a0b1c2d3e",
            "Known hosts");
    private static final String HOSTS_CSV = "/outputs/queries/hosts.csv";

    @TempDir
    Path tempDir;

    private final TabSnapshots tabSnapshots = Mockito.mock(TabSnapshots.class);
    private final DocumentAccess documentAccess = Mockito.mock(DocumentAccess.class);
    private final StroomSearchSettings searchSettings = Mockito.mock(StroomSearchSettings.class);
    private final WordListProvider wordListProvider = Mockito.mock(WordListProvider.class);
    private final ToolRunContext runContext = new ToolRunContext(null, null, () -> false);
    private final List<Map<String, Object>> offered = new ArrayList<>();
    private FakeTabWorkspace files;
    private ProposeDictionaryTool tool;

    @BeforeEach
    void setUp() {
        files = new FakeTabWorkspace(tempDir);
        write(HOSTS_CSV, "host,events\nFW1 ,90\nfw2,80\n,70\nfw1,60\n\"web 1\",50\n");
        Mockito.when(searchSettings.maxBooleanClauseCount()).thenReturn(OptionalInt.of(1024));
        Mockito.when(documentAccess.canView(DICTIONARY)).thenReturn(true);
        Mockito.when(documentAccess.canEdit(DICTIONARY)).thenReturn(true);
        Mockito.when(wordListProvider.getCombinedWordList(DICTIONARY)).thenReturn(WordList.EMPTY);
        tool = new ProposeDictionaryTool(files.workspace(), tabSnapshots, documentAccess, searchSettings,
                () -> wordListProvider);
    }

    @Test
    void aColumnsWordsAreReadInCodeTrimmedWithoutBlanksOrRepeatsInOrder() {
        final String result = call(Map.of("path", HOSTS_CSV, "column", "HOST", "name", "Top hosts",
                "description", "The busiest hosts."));

        assertThat(result)
                .startsWith("Read 4 words from column 'host' (5 rows; 1 blank value dropped): 'FW1', 'fw2', "
                            + "'fw1', 'web 1'.")
                .contains("'Create dictionary…' button for 'Top hosts'")
                .doesNotContain("Warning");
        assertThat(takeUserActions()).singleElement().satisfies(action -> assertThat(action)
                .containsEntry("action", UserActions.CREATE_DICTIONARY)
                .containsEntry("name", "Top hosts")
                .containsEntry("request", "FW1\nfw2\nfw1\nweb 1\n")
                .containsEntry("words", 4)
                .containsEntry("first", "'FW1', 'fw2', 'fw1', 'web 1'")
                .containsEntry("description", "The busiest hosts.")
                .doesNotContainKey("warning"));
    }

    @Test
    void repeatsAndValuesHoldingALineBreakAreCountedAsDropped() {
        write("/outputs/repeats.csv", "ip\n10.0.0.1\n10.0.0.1\n\"10.0.0.2\n10.0.0.3\"\n 10.0.0.1 \n");

        assertThat(call(Map.of("path", "/outputs/repeats.csv", "column", "ip", "name", "IPs")))
                .startsWith("Read 1 word from column 'ip' (4 rows; 2 repeats, 1 value holding a line break "
                            + "dropped): '10.0.0.1'.");
    }

    @Test
    void wordsAreReadFromEveryAreaTheAgentReads() {
        // A pasted list saved as a table attachment, a snapshot of a tab's results, and a dictionary's words as
        // read_document saves them.
        write("/attachments/7.md", "| value |\n| --- |\n| alpha |\n| beta |\n");
        write("/tabs/results/2-table.md", "| Host | Count |\n| --- | --- |\n| db1 | 3 |\n");
        write("/documents/" + DICTIONARY_UUID + "/words.md", "| Word | Source |\n| --- | --- |\n| gamma | own |\n");

        assertThat(call(Map.of("path", "/attachments/7.md", "column", "value", "name", "Pasted")))
                .startsWith("Read 2 words from column 'value' (2 rows): 'alpha', 'beta'.");
        assertThat(call(Map.of("path", "/tabs/results/2-table.md", "column", "host", "name", "Results")))
                .startsWith("Read 1 word from column 'Host' (1 row): 'db1'.");
        assertThat(call(Map.of("path", "/documents/" + DICTIONARY_UUID + "/words.md", "column", "Word",
                "name", "Copy"))).startsWith("Read 1 word from column 'Word' (1 row): 'gamma'.");
        assertThat(takeUserActions()).hasSize(3);
    }

    @Test
    void moreWordsThanALuceneSearchMayHaveClausesAreOfferedWithAWarning() {
        Mockito.when(searchSettings.maxBooleanClauseCount()).thenReturn(OptionalInt.of(3));

        final String result = call(Map.of("path", HOSTS_CSV, "column", "host", "name", "Top hosts"));

        final String warning = "It has 4 words, more than the 3 clauses a search of a Lucene index may have "
                               + "(stroom.search.maxBooleanClauseCount), so an `in dictionary` condition on it "
                               + "finds nothing in a Lucene index. Elasticsearch indexes are fine.";
        assertThat(result).endsWith(" Warning: " + warning);
        assertThat(takeUserActions()).singleElement().satisfies(action -> assertThat(action)
                .containsEntry("warning", warning));

        // A limit that can't be read gives no warning.
        Mockito.when(searchSettings.maxBooleanClauseCount()).thenReturn(OptionalInt.empty());
        assertThat(call(Map.of("path", HOSTS_CSV, "column", "host", "name", "Top hosts")))
                .doesNotContain("Warning");
    }

    @Test
    void moreWordsThanTheCapAreRefused() {
        Mockito.when(files.workspace().limits())
                .thenReturn(JsonUtil.readValue("{\"maxDictionaryWords\": 3}", AiWorkspaceConfig.class));

        assertThat(call(Map.of("path", HOSTS_CSV, "column", "host", "name", "Top hosts")))
                .startsWith("Read 4 words from column 'host'")
                .contains("more than the 3 words a proposed dictionary may have "
                          + "(stroom.ai.workspace.maxDictionaryWords), so no button was offered");
        assertThat(takeUserActions()).isEmpty();
    }

    @Test
    void aMissingColumnFileOrATableThatIsntOneIsRefused() {
        write("/outputs/survey.json", "{\"host\": \"fw1\"}\n");
        write("/outputs/notes.md", "# Notes\n\nfw1 is busy.\n");
        write("/outputs/blank.csv", "host\n \n");

        assertThat(call(Map.of("path", HOSTS_CSV, "column", "hostname", "name", "X")))
                .isEqualTo("Error: There is no column 'hostname'. The columns are: host, events.");
        assertThat(call(Map.of("path", "/outputs/missing.csv", "column", "host", "name", "X")))
                .isEqualTo("Error: There is no file at /outputs/missing.csv.");
        assertThat(call(Map.of("path", "/outputs/survey.json", "column", "host", "name", "X")))
                .startsWith("Error: /outputs/survey.json is not a table");
        assertThat(call(Map.of("path", "/outputs/notes.md", "column", "host", "name", "X")))
                .startsWith("Error: /outputs/notes.md is not a table");
        assertThat(call(Map.of("path", "/outputs/blank.csv", "column", "host", "name", "X")))
                .isEqualTo("Read 0 words from column 'host' (1 row; 1 blank value dropped). There are no words, "
                           + "so no button was offered.");
        assertThat(call(Map.of("path", HOSTS_CSV, "column", "host")))
                .startsWith("Error: Give a name for the dictionary");
        assertThat(call(Map.of("path", HOSTS_CSV, "column", " ", "name", "X")))
                .isEqualTo("Error: Give the column whose values are the words.");
        assertThat(takeUserActions()).isEmpty();
    }

    @Test
    void aButtonIsOnlyOfferedInAChatRun() {
        final ToolResult result = tool.execute(new ToolCall("c1", ToolName.PROPOSE_DICTIONARY.id(),
                JsonUtil.writeValueAsString(Map.of("path", HOSTS_CSV, "column", "host", "name", "X"))),
                ToolCalls.inChat(CHAT, files.workspace()));

        assertThat(result.text()).isEqualTo("Error: a button can only be offered while answering a question in "
                                            + "a chat.");
        assertThat(tool.isChatOnly()).isTrue();
        assertThat(tool.isReadOnly()).isTrue();
    }

    @Test
    void theAttachedDictionarysOwnWordsAreReplacedInItsEditorKeepingItsImports() {
        tab(DICTIONARY, "fw1\nold1\n");
        Mockito.when(wordListProvider.getCombinedWordList(DICTIONARY)).thenReturn(WordList.builder(false)
                .addWord("imported1", IMPORTED)
                .addWord("fw2", IMPORTED)
                .addWord("fw1", DICTIONARY)
                .addWord("old1", DICTIONARY)
                .build());

        final String result = call(Map.of("path", HOSTS_CSV, "column", "host", "replace", true,
                "description", "Today's busiest hosts."));

        assertThat(result)
                .contains("'Apply to dictionary' button for Dictionary 'Top hosts': 4 words in place of its 2 own "
                          + "words (3 added, 1 removed); the words it imports (2) stay, as only its own words "
                          + "change.")
                .contains("unsaved, for them to save");
        assertThat(takeUserActions()).singleElement().satisfies(action -> assertThat(action)
                .containsEntry("action", UserActions.APPLY_DICTIONARY_CHANGE)
                .containsEntry("request", "FW1\nfw2\nfw1\nweb 1\n")
                .containsEntry("base", "fw1\nold1\n")
                .containsEntry("base_hash", ProposeCodeChangeTool.sha256("fw1\nold1\n"))
                .containsEntry("snapshot_hash", "snap-hash")
                .containsEntry("added", 3)
                .containsEntry("removed", 1)
                .containsEntry("summary", "Today's busiest hosts."));
        Mockito.verify(documentAccess).logView(Mockito.eq(ToolSession.chat(CHAT)), Mockito.eq(DICTIONARY),
                Mockito.contains(ToolName.PROPOSE_DICTIONARY.id()));
    }

    @Test
    void theLuceneWarningOfAReplacementCountsTheWordsItImports() {
        Mockito.when(searchSettings.maxBooleanClauseCount()).thenReturn(OptionalInt.of(5));
        tab(DICTIONARY, "old1\n");
        Mockito.when(wordListProvider.getCombinedWordList(DICTIONARY)).thenReturn(WordList.builder(false)
                .addWord("imported1", IMPORTED)
                .addWord("imported2", IMPORTED)
                // Also one of the new words, so not counted twice.
                .addWord("fw2", IMPORTED)
                .build());

        assertThat(call(Map.of("path", HOSTS_CSV, "column", "host", "replace", true)))
                .contains("Warning: It has 6 words, more than the 5 clauses");
    }

    @Test
    void onlyADictionaryTheUserCanEditInTheAttachedTabCanHaveItsWordsReplaced() {
        final Map<String, Object> replace = Map.of("path", HOSTS_CSV, "column", "host", "replace", true);

        Mockito.when(tabSnapshots.forLatestQuestion(CHAT)).thenReturn(Optional.empty());
        assertThat(call(replace)).isEqualTo(ProposeDictionaryTool.NOT_A_DICTIONARY);

        tab(new DocRef("Query", "query-uuid", "Q"), "from v select a");
        assertThat(call(replace)).isEqualTo(ProposeDictionaryTool.NOT_A_DICTIONARY);

        tab(DICTIONARY, "old1\n");
        Mockito.when(documentAccess.canView(DICTIONARY)).thenReturn(false);
        assertThat(call(replace)).isEqualTo(DocumentAccess.NO_PERMISSION);

        Mockito.when(documentAccess.canView(DICTIONARY)).thenReturn(true);
        Mockito.when(documentAccess.canEdit(DICTIONARY)).thenReturn(false);
        assertThat(call(replace)).isEqualTo("The user can't edit Dictionary 'Top hosts', so its words can't be "
                                            + "replaced. Leave out replace to offer a new Dictionary instead.");

        // The same words, in the same order, are nothing to propose.
        Mockito.when(documentAccess.canEdit(DICTIONARY)).thenReturn(true);
        tab(DICTIONARY, " FW1\nfw2\n\nfw1\nweb 1\n");
        assertThat(call(replace)).endsWith("They are the dictionary's own words already, so there is nothing to "
                                           + "propose.");
        assertThat(takeUserActions()).isEmpty();
    }

    private void write(final String path, final String content) {
        files.workspace().write(CHAT, WorkspacePath.parse(path), content, null);
    }

    private void tab(final DocRef docRef, final String words) {
        final StoredTabSnapshot snapshot = new StoredTabSnapshot(5, 1, docRef, "/", docRef.getName(), null, false,
                null, "snap-hash", 0L, List.of(new StoredPart(AiTabSnapshotPart.DATA, "text/plain",
                "/tabs/1/words.txt", 10, 10, false)), List.of(), null);
        Mockito.when(tabSnapshots.forLatestQuestion(CHAT)).thenReturn(Optional.of(snapshot));
        Mockito.when(tabSnapshots.part(CHAT, snapshot, AiTabSnapshotPart.DATA))
                .thenReturn(Optional.of(new UnsavedPart(words, false, "/tabs/1/words.txt")));
    }

    // Runs a call as part of the agent run, keeping the user actions its result offers for takeUserActions.
    private String call(final Map<String, Object> arguments) {
        final ToolResult result = runContext.run(() -> tool.execute(new ToolCall("c1", ToolName.PROPOSE_DICTIONARY.id(),
                JsonUtil.writeValueAsString(new LinkedHashMap<>(arguments))), ToolCalls.inChat(CHAT,
                files.workspace())));
        result.userActions().forEach(action -> offered.add(action.toMap()));
        return result.text();
    }

    // The user actions offered by the calls since this was last called, as the chat shows them.
    private List<Map<String, Object>> takeUserActions() {
        final List<Map<String, Object>> taken = List.copyOf(offered);
        offered.clear();
        return taken;
    }
}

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

import stroom.ai.impl.TabSnapshots;
import stroom.ai.impl.TabSnapshots.StoredTabSnapshot;
import stroom.ai.impl.TabSnapshots.UnsavedPart;
import stroom.ai.impl.UserActions;
import stroom.ai.impl.tools.AbstractWorkspaceTool;
import stroom.ai.impl.tools.ToolCall;
import stroom.ai.impl.tools.ToolCallContext;
import stroom.ai.impl.tools.ToolDefinition;
import stroom.ai.impl.tools.ToolDescription;
import stroom.ai.impl.tools.ToolName;
import stroom.ai.impl.tools.ToolPermissions;
import stroom.ai.impl.tools.ToolResult;
import stroom.ai.impl.tools.ToolSchema.ObjectSchema;
import stroom.ai.impl.tools.ToolUserAction;
import stroom.ai.impl.tools.documents.DocumentAccess;
import stroom.ai.impl.tools.propose.DictionaryWords.Words;
import stroom.ai.impl.tools.query.StroomSearchSettings;
import stroom.ai.impl.workspace.ChatWorkspace;
import stroom.ai.impl.workspace.WorkspaceException;
import stroom.ai.shared.AiTabSnapshotPart;
import stroom.ai.shared.AiToolCategory;
import stroom.dictionary.api.WordListProvider;
import stroom.dictionary.shared.DictionaryDoc;
import stroom.dictionary.shared.Word;
import stroom.docref.DocRef;
import stroom.security.shared.DocumentPermission;
import stroom.util.logging.LambdaLogger;
import stroom.util.logging.LambdaLoggerFactory;
import stroom.util.logging.LogUtil;
import stroom.util.shared.NullSafe;

import jakarta.inject.Inject;
import jakarta.inject.Provider;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.OptionalInt;
import java.util.Set;
import java.util.concurrent.atomic.AtomicInteger;

/// `propose_dictionary` - offers the user a button for a Dictionary of the values of a column of a table in the
/// chat's workspace (e.g. the hosts of a grouped query's results), read in code ([DictionaryWords]) so the model never
/// copies them. It writes nothing itself:
///
/// - a new Dictionary: "Create dictionary…" opens Stroom's New Dictionary dialog with the suggested name; once the
///   user creates it there (which checks their permission to create it in the folder they choose), it is saved with
///   the words, opened and attached to the chat;
/// - with `replace`, while the attached tab is a Dictionary the user may edit: "Apply to dictionary" puts the words
///   in place of the dictionary's own words in its editor, unsaved, with Undo apply; its imports stay.
///
/// A list longer than `maxDictionaryWords` is refused. One longer than Stroom's Lucene clause limit is offered with
/// a warning, as a search of a Lucene index with `in dictionary` on it finds nothing past that limit.
public class ProposeDictionaryTool extends AbstractWorkspaceTool {

    private static final LambdaLogger LOGGER = LambdaLoggerFactory.getLogger(ProposeDictionaryTool.class);

    static final String COLUMN_ARG = "column";
    static final String NAME_ARG = "name";
    static final String DESCRIPTION_ARG = "description";
    static final String REPLACE_ARG = "replace";
    static final int MAX_NAME_CHARS = 200;
    static final int MAX_DESCRIPTION_CHARS = 500;
    /// How many of the words the button and the result show.
    static final int FIRST_WORDS = 5;
    static final String NOT_A_DICTIONARY = "No Dictionary tab is attached to the chat, so its words can't be "
                                           + "replaced. Leave out replace to offer a new Dictionary, or ask the "
                                           + "user to attach the Dictionary's tab (+ by the chat's input) and ask "
                                           + "again.";

    private static final AtomicInteger SEQUENCE = new AtomicInteger();

    private final TabSnapshots tabSnapshots;
    private final DocumentAccess documentAccess;
    private final StroomSearchSettings searchSettings;
    private final Provider<WordListProvider> wordListProviderProvider;

    /// @param workspace                The chats' workspaces, which the tool reads.
    /// @param tabSnapshots             The tab the user attached, for a replacement.
    /// @param documentAccess           Checks the user may view and edit the attached Dictionary.
    /// @param searchSettings           Stroom's Lucene clause limit.
    /// @param wordListProviderProvider Reads the words the attached Dictionary imports.
    @Inject
    public ProposeDictionaryTool(final ChatWorkspace workspace,
                                 final TabSnapshots tabSnapshots,
                                 final DocumentAccess documentAccess,
                                 final StroomSearchSettings searchSettings,
                                 final Provider<WordListProvider> wordListProviderProvider) {
        super(ToolName.PROPOSE_DICTIONARY, workspace);
        this.tabSnapshots = tabSnapshots;
        this.documentAccess = documentAccess;
        this.searchSettings = searchSettings;
        this.wordListProviderProvider = wordListProviderProvider;
    }

    @Override
    public ToolPermissions permissions() {
        return ToolPermissions.builder()
                .checksDocuments(DocumentPermission.VIEW, DocumentPermission.EDIT)
                .note("Replacing words needs View and Edit on the attached Dictionary; a new one is created by the "
                      + "user in Stroom's New dialog, which checks they may create it there.")
                .build();
    }

    @Override
    public boolean isChatOnly() {
        // It offers the user a button in the chat.
        return true;
    }

    @Override
    public AiToolCategory category() {
        return AiToolCategory.CONTENT;
    }

    @Override
    public boolean readsUntrustedContent() {
        // The result shows the first of the words, read from a table of data.
        return true;
    }

    @Override
    public ToolDefinition definition() {
        return ToolDefinition.builder(toolName())
                .description(ToolDescription.builder()
                        .chatOnly("Offers the user a 'Create dictionary…' button for a new Dictionary of the values "
                                  + "of a column of a workspace table, which Stroom reads (trimmed, blanks and "
                                  + "repeats dropped, order kept). It creates nothing itself: the button opens "
                                  + "Stroom's New Dictionary dialog with your name; the user's dictionary is then "
                                  + "saved, opened and attached. With replace, while the attached tab is a "
                                  + "Dictionary, it offers 'Apply to dictionary' instead, putting the words in place "
                                  + "of its own words in the editor, unsaved (its imports stay). Shape the column "
                                  + "first (e.g. lowerCase() in the query, or the table tool) rather than writing "
                                  + "words out. A query or dashboard condition can then use "
                                  + "`in dictionary \"Name\"`. save_dictionary is only for a translation build's "
                                  + "dictionaries.")
                        .build())
                .parameters(ObjectSchema.builder()
                        .addStringProperty(PATH_ARG, ToolDescription.builder()
                                .general("The table")
                                .chatOnly(", e.g. /outputs/queries/hosts.csv or /attachments/3.md")
                                .general(".")
                                .build())
                        .addStringProperty(COLUMN_ARG, "The column whose values are the words.")
                        .addStringProperty(NAME_ARG, "The name to suggest for a new Dictionary.")
                        .addStringProperty(DESCRIPTION_ARG, "Optional. A sentence saying what the words are, shown "
                                                            + "with the button.")
                        .addBooleanProperty(REPLACE_ARG, ToolDescription.builder()
                                .chatOnly("True to replace the own words of the Dictionary in the attached tab.")
                                .build())
                        .required(PATH_ARG, COLUMN_ARG)
                        .build())
                .build();
    }

    @Override
    protected ToolResult run(final ToolCall request, final ToolCallContext context) {
        final boolean replace = booleanArg(request, REPLACE_ARG, false);
        final String name = stringArg(request, NAME_ARG);
        final String description = stringArg(request, DESCRIPTION_ARG);
        if (!replace && (name == null || name.length() > MAX_NAME_CHARS
                         || name.chars().anyMatch(Character::isISOControl))) {
            throw new WorkspaceException("Give a name for the dictionary, of at most " + MAX_NAME_CHARS
                                         + " characters on one line.");
        }
        if (description != null && description.length() > MAX_DESCRIPTION_CHARS) {
            throw new WorkspaceException("The description may be at most " + MAX_DESCRIPTION_CHARS
                                         + " characters.");
        }
        if (context.runContext().isEmpty()) {
            return ToolResult.text("Error: a button can only be offered while answering a question in a chat.");
        }
        final Words words = DictionaryWords.read(sessionWorkspace(context), pathArg(request, PATH_ARG),
                stringArg(request, COLUMN_ARG));
        final String read = describeRead(words);
        if (words.words().isEmpty()) {
            return ToolResult.text(read + " There are no words, so no button was offered.");
        }
        final int max = limits(context).getMaxDictionaryWords();
        if (words.words().size() > max) {
            return ToolResult.text(read + " That is more than the " + max + " words a proposed dictionary may have "
                                   + "(stroom.ai.workspace.maxDictionaryWords), so no button was offered. Narrow "
                                   + "the list first, or join on it with the table tool instead of a dictionary.");
        }
        if (words.text().length() > UserActions.MAX_CODE_CHARS) {
            return ToolResult.text(read + " The words come to more than " + UserActions.MAX_CODE_CHARS
                                   + " characters, more than a button can hold, so none was offered. Narrow the "
                                   + "list first.");
        }
        return replace
                ? replace(context, words, read, description)
                : create(words, read, name, description);
    }

    private ToolResult create(final Words words, final String read, final String name, final String description) {
        final String warning = luceneWarning(words.words().size()).orElse(null);
        final Map<String, Object> arguments = new LinkedHashMap<>();
        arguments.put("name", name);
        arguments.put("request", words.text());
        arguments.put("words", words.words().size());
        arguments.put("first", words.first(FIRST_WORDS));
        NullSafe.consume(description, text -> arguments.put("description", text));
        NullSafe.consume(warning, text -> arguments.put("warning", text));
        final ToolUserAction action = new ToolUserAction("create-dictionary-" + SEQUENCE.incrementAndGet(),
                UserActions.CREATE_DICTIONARY, arguments);
        return ToolResult.text(read + " The user has been offered a 'Create dictionary…' button for '" + name
                               + "'. Nothing is created until they click it and confirm Stroom's New Dictionary "
                               + "dialog, which lets them choose the folder (and may change the name); then it is "
                               + "saved with the words, opens in a new tab and is attached to the chat. Tell them "
                               + "about the button rather than saying the dictionary was created."
                               + (warning == null
                ? ""
                : " Warning: " + warning)).withUserAction(action);
    }

    private ToolResult replace(final ToolCallContext context,
                               final Words words,
                               final String read,
                               final String description) {
        final int chatId = context.session().requireChatId(ToolName.PROPOSE_DICTIONARY.id());
        final StoredTabSnapshot tab = tabSnapshots.forLatestQuestion(chatId).orElse(null);
        final DocRef dictionary = NullSafe.get(tab, StoredTabSnapshot::docRef);
        if (dictionary == null || !DictionaryDoc.TYPE.equals(dictionary.getType())) {
            return ToolResult.text(NOT_A_DICTIONARY);
        }
        if (!documentAccess.canView(dictionary)) {
            return ToolResult.text(DocumentAccess.NO_PERMISSION);
        }
        if (!documentAccess.canEdit(dictionary)) {
            return ToolResult.text("The user can't edit Dictionary '" + dictionary.getName() + "', so its words "
                                   + "can't be replaced. Leave out replace to offer a new Dictionary instead.");
        }
        final UnsavedPart base = tabSnapshots.part(chatId, tab, AiTabSnapshotPart.DATA).orElse(null);
        if (base == null || base.cut()) {
            return ToolResult.text("The tab's words aren't in its snapshot in full, so they can't be replaced here. "
                                   + "Leave out replace to offer a new Dictionary instead.");
        }
        final List<String> current = DictionaryWords.clean("", base.text().lines().toList()).words();
        if (current.equals(words.words())) {
            return ToolResult.text(read + " They are the dictionary's own words already, so there is nothing to "
                                   + "propose.");
        }
        final Set<String> before = new HashSet<>(current);
        final Set<String> after = new HashSet<>(words.words());
        final int added = (int) words.words().stream().filter(word -> !before.contains(word)).count();
        final int removed = (int) current.stream().filter(word -> !after.contains(word)).count();
        final ImportedWords imported = importedWords(dictionary, after);
        final String warning = luceneWarning(words.words().size() + imported.extra()).orElse(null);
        final String proposed = ProposeCodeChangeTool.withLineEndingOf(base.text(), words.text());

        final Map<String, Object> arguments = new LinkedHashMap<>();
        arguments.put("doc", ProposeCodeChangeTool.docRefMap(dictionary));
        arguments.put("request", proposed);
        arguments.put("base", base.text());
        arguments.put("base_hash", ProposeCodeChangeTool.sha256(base.text()));
        NullSafe.consume(tab.hash(), hash -> arguments.put("snapshot_hash", hash));
        arguments.put("added", added);
        arguments.put("removed", removed);
        arguments.put("words", words.words().size());
        arguments.put("first", words.first(FIRST_WORDS));
        NullSafe.consume(description, text -> arguments.put("summary", text));
        NullSafe.consume(warning, text -> arguments.put("warning", text));
        final ToolUserAction action = new ToolUserAction("apply-dictionary-change-" + SEQUENCE.incrementAndGet(),
                UserActions.APPLY_DICTIONARY_CHANGE, arguments);
        documentAccess.logView(context.session(), dictionary, "Proposed new words for it with the "
                + ToolName.PROPOSE_DICTIONARY.id()
                                                              + " tool");
        return ToolResult.text(read + " The user has been shown an 'Apply to dictionary' button for Dictionary '"
                               + dictionary.getName() + "': " + count(words.words().size(), "word")
                               + " in place of its " + count(current.size(), "own word") + " (" + added + " added, "
                               + removed + " removed)"
                               + imported.said() + ". Nothing changes until they click it, which puts the words in "
                               + "the tab's editor, unsaved, for them to save; they can undo it. Tell them about "
                               + "the button rather than saying the dictionary was changed."
                               + (warning == null
                ? ""
                : " Warning: " + warning)).withUserAction(action);
    }

    // What was read, for the result.
    private static String describeRead(final Words words) {
        final StringBuilder sb = new StringBuilder("Read ").append(count(words.words().size(), "word"))
                .append(" from column '").append(words.column()).append("' (").append(count(words.rows(), "row"));
        final String dropped = words.dropped();
        if (!dropped.isEmpty()) {
            sb.append("; ").append(dropped);
        }
        sb.append(')');
        if (!words.words().isEmpty()) {
            sb.append(": ").append(words.first(FIRST_WORDS));
        }
        return sb.append('.').toString();
    }

    // A count of something, e.g. "1 word" or "3 words".
    private static String count(final int count, final String what) {
        return count + " " + what + (count == 1
                ? ""
                : "s");
    }

    /// @param count How many words a search with the dictionary would use, its imports' included.
    /// @return The warning for more words than a search of a Lucene index may have clauses, or empty if there
    /// aren't, or the limit can't be read.
    private Optional<String> luceneWarning(final int count) {
        final OptionalInt limit = searchSettings.maxBooleanClauseCount();
        if (limit.isEmpty() || count <= limit.getAsInt()) {
            return Optional.empty();
        }
        return Optional.of("It has " + count + " words, more than the " + limit.getAsInt() + " clauses "
                                   + "a search of a Lucene index may have (stroom.search.maxBooleanClauseCount), so "
                                   + "an `in dictionary` condition on it finds nothing in a Lucene index. "
                                   + "Elasticsearch indexes are fine.");
    }

    // The words the dictionary imports, as saved and as the user may read them, that its new own words don't have.
    private ImportedWords importedWords(final DocRef dictionary, final Set<String> own) {
        try {
            final Set<String> imported = new HashSet<>();
            for (final Word word : wordListProviderProvider.get().getCombinedWordList(dictionary).getWordList()) {
                if (!dictionary.getUuid().equals(word.getSourceUuid())) {
                    imported.add(word.getWord());
                }
            }
            final int extra = (int) imported.stream().filter(word -> !own.contains(word)).count();
            return new ImportedWords(imported.isEmpty()
                    ? ""
                    : "; the words it imports (" + imported.size() + ") stay, as only its own words change", extra);
        } catch (final RuntimeException e) {
            LOGGER.debug(() -> LogUtil.message("Unable to read the words {} imports: {}", dictionary,
                    e.getMessage()), e);
            return new ImportedWords("; any words it imports stay, as only its own words change", 0);
        }
    }


    // --------------------------------------------------------------------------------


    // What the result says of the words a dictionary imports, and how many of them its new own words don't have.
    private record ImportedWords(String said, int extra) {

    }
}

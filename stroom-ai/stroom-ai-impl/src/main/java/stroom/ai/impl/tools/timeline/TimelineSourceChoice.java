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

import stroom.ai.impl.McpElicitations;
import stroom.ai.impl.TabSnapshots;
import stroom.ai.impl.tools.FormPlaceholders;
import stroom.ai.impl.tools.ToolCall;
import stroom.ai.impl.tools.ToolCallContext;
import stroom.ai.impl.tools.UserQuestions;
import stroom.ai.impl.tools.query.AttachedSources;
import stroom.ai.impl.tools.query.DataSourceAccess;
import stroom.ai.impl.tools.query.IndexDataCheck;
import stroom.ai.impl.tools.query.SourceFilters;
import stroom.ai.impl.workspace.WorkspaceException;
import stroom.docref.DocRef;
import stroom.search.elastic.shared.ElasticIndexDoc;
import stroom.util.shared.NullSafe;

import io.modelcontextprotocol.spec.McpSchema.ElicitResult;
import jakarta.inject.Inject;
import jakarta.inject.Provider;

import java.time.Instant;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.function.Function;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/// Which data sources an activity timeline reads when neither the call nor a skill names them: asked in a chat's
/// form (with a table or dashboard attached, first its query or its sources ([AttachedSources]), then all supported
/// data sources, or the user's own words, matched to the indexes and shown to confirm); with no form, the attached
/// table's query or dashboard's sources, else all supported, said in the result. A table's time range is the period
/// only where its query is what is read. Supported: every Elastic Index the user can use that holds documents in the
/// period (where the call gives none, at any time); those holding none are left out, said in the result but not the
/// form, and those that couldn't be checked (a cluster that can't be reached or refuses) are left out unnamed.
class TimelineSourceChoice {

    /// The form's key.
    static final String FORM = "timeline-sources";
    /// The confirming form's key.
    static final String CONFIRM_FORM = "timeline-sources-confirm";
    static final String CHOICE = "sources";
    static final String OTHER = "other";
    static final String INDEXES = "indexes";
    static final String ALL = "All supported data sources";
    static final String OWN_WORDS = "Other data sources";
    static final String DASHBOARD = "The attached dashboard's sources";
    static final String TABLE = "The attached table's query";
    private static final Set<String> ELASTIC = Set.of(ElasticIndexDoc.TYPE);
    // A box's mark naming the choice that shows it.
    private static final String TYPED_FOR = "x-stroom-typed-for";
    private static final Pattern WORD = Pattern.compile("[A-Za-z][A-Za-z0-9]{2,}");

    private final DataSourceAccess dataSourceAccess;
    private final AttachedSources attachedSources;
    private final IndexDataCheck indexDataCheck;

    /// @param dataSourceAccess Lists the Elastic Indexes the user can use.
    /// @param attachedSources  Gives the table or dashboard attached to the chat.
    /// @param indexDataCheck   Says which of them hold documents (in the period, where one is given).
    @Inject
    TimelineSourceChoice(final DataSourceAccess dataSourceAccess,
                         final AttachedSources attachedSources,
                         final IndexDataCheck indexDataCheck) {
        this.dataSourceAccess = dataSourceAccess;
        this.attachedSources = attachedSources;
        this.indexDataCheck = indexDataCheck;
    }

    /// For tests: a dashboard attached, never a table.
    ///
    /// @param dataSourceAccess     Lists the Elastic Indexes the user can use.
    /// @param tabSnapshotsProvider Gives the dashboard attached to the chat's question.
    /// @param indexDataCheck       Says which of them hold documents (in the period, where one is given).
    TimelineSourceChoice(final DataSourceAccess dataSourceAccess,
                         final Provider<TabSnapshots> tabSnapshotsProvider,
                         final IndexDataCheck indexDataCheck) {
        this(dataSourceAccess, new AttachedSources(tabSnapshotsProvider, null, dataSourceAccess, null),
                indexDataCheck);
    }

    /// @param context The call's context.
    /// @return The table or dashboard attached to the chat, of Elastic Indexes, if any.
    AttachedSources.Attached attached(final ToolCallContext context) {
        return attachedSources == null
                ? AttachedSources.Attached.NONE
                : attachedSources.find(context, ELASTIC, ELASTIC);
    }

    /// @return Every Elastic Index the user can use, by name.
    List<DocRef> usable() {
        return dataSourceAccess.listUsable().stream()
                .filter(doc -> ElasticIndexDoc.TYPE.equals(doc.getType()))
                .toList();
    }

    /// The supported indexes: every Elastic Index the user can use that holds documents in the period, or at any
    /// time where no period is given. One that couldn't be checked is left out too, and not named: a timeline would
    /// fail on it.
    ///
    /// @param from    The period's start, or null where the call gives no period.
    /// @param to      The period's end, or null where the call gives no period.
    /// @param context The call's context, for its progress and stop.
    /// @return Those supported, and those left out holding none (those not checked aren't listed).
    /// @throws WorkspaceException if the user can use none, or none holds documents (in the period).
    IndexDataCheck.Checked supported(final Instant from, final Instant to, final ToolCallContext context) {
        final List<DocRef> usable = usable();
        if (usable.isEmpty()) {
            throw new WorkspaceException("You can't use any Elastic Index, so there is nothing to build a timeline "
                                         + "from.");
        }
        context.progress().report("Checking " + usable.size() + " Elastic Index(es) for documents"
                                  + inPeriod(from, to));
        final IndexDataCheck.Checked checked = indexDataCheck.checkAll(usable, from, to, context.stopped());
        final List<DocRef> unchecked = checked.unchecked().stream().map(IndexDataCheck.Holding::doc).toList();
        final List<DocRef> kept = checked.kept().stream().filter(doc -> !unchecked.contains(doc)).toList();
        if (kept.isEmpty()) {
            throw new WorkspaceException(noneSupported(usable.size(), checked, from, to));
        }
        return new IndexDataCheck.Checked(kept, checked.empty(), List.of());
    }

    // Why there is nothing to read: the empty ones named, those that couldn't be checked counted, with the first's
    // reason.
    private static String noneSupported(final int usable,
                                        final IndexDataCheck.Checked checked,
                                        final Instant from,
                                        final Instant to) {
        final StringBuilder sb = new StringBuilder("None of the ").append(usable)
                .append(" Elastic Index(es) you can use holds documents").append(inPeriod(from, to));
        if (!checked.unchecked().isEmpty()) {
            sb.append(" that could be checked");
        }
        sb.append(", so there is nothing to build a timeline from");
        final List<String> why = new ArrayList<>();
        if (!checked.empty().isEmpty()) {
            why.add(IndexDataCheck.describe(checked.empty()));
        }
        if (!checked.unchecked().isEmpty()) {
            why.add(checked.unchecked().size() + " couldn't be checked (" + checked.unchecked().getFirst().why()
                    + ")");
        }
        if (!why.isEmpty()) {
            sb.append(": ").append(String.join("; ", why));
        }
        return sb.append('.').toString();
    }

    // How the check's period is worded: ` in the period`, or nothing where none is given.
    private static String inPeriod(final Instant from, final Instant to) {
        return from == null && to == null
                ? ""
                : " in the period";
    }

    /// Asks the user which sources to read, or takes them all where they can't be asked.
    ///
    /// @param request  The call.
    /// @param context  The call's context.
    /// @param toolName The tool asking.
    /// @param from     The period's start, or null where the call gives no period.
    /// @param to       The period's end, or null where the call gives no period.
    /// @return The indexes chosen and how.
    Chosen choose(final ToolCall request,
                  final ToolCallContext context,
                  final String toolName,
                  final Instant from,
                  final Instant to) {
        return choose(request, context, toolName, from, to, attached(context), from, to);
    }

    /// Asks the user which sources to read, the attached table's query or dashboard's sources first; where they
    /// can't be asked, takes those attached, else all supported. A table's time range is the period only where its
    /// query is what is read (decided by the user 2026-11-28): the other choices, and the check of every supported
    /// index, are over the call's period (at any time where it gives none).
    ///
    /// @param request   The call.
    /// @param context   The call's context.
    /// @param toolName  The tool asking.
    /// @param from      The period's start, or null where the call gives no period.
    /// @param to        The period's end, or null where the call gives no period.
    /// @param attached  The table or dashboard attached to the chat.
    /// @param tableFrom The period's start where the attached table's query is read: its time range's where the call
    ///                  gives no period, else `from`.
    /// @param tableTo   The period's end where the attached table's query is read, likewise.
    /// @return The indexes chosen and how, and whether the table's query is what is read.
    Chosen choose(final ToolCall request,
                  final ToolCallContext context,
                  final String toolName,
                  final Instant from,
                  final Instant to,
                  final AttachedSources.Attached attached,
                  final Instant tableFrom,
                  final Instant tableTo) {
        final String passedOver = NullSafe.isBlankString(attached.problem())
                ? ""
                : " " + attached.problem();
        final boolean canAsk = context.session().isChat() && context.userQuestions().canAsk();
        if (!canAsk && attached.present()) {
            final Chosen taken = attached.table()
                    ? attachedOnly(attached, tableFrom, tableTo, context)
                    : attachedOnly(attached, from, to, context);
            if (taken != null) {
                return taken;
            }
        }
        final IndexDataCheck.Checked checked = supported(from, to, context);
        final List<DocRef> supported = checked.kept();
        final String notes = checked.notes() + passedOver;
        if (!canAsk) {
            return new Chosen(supported, true, "all supported data sources (" + supported.size() + " Elastic "
                                               + "Index(es) you can use holding documents" + inPeriod(from, to)
                                               + "): no form could ask which" + notes
                                               + (attached.present()
                    ? " (" + attached.how() + " hold none" + (attached.table()
                    ? inPeriod(tableFrom, tableTo)
                    : inPeriod(from, to)) + ")"
                    : ""));
        }
        final List<DocRef> offered = attached.sources().stream()
                .filter(supported::contains)
                .toList();
        final String first = offered.isEmpty()
                ? null
                : (attached.table()
                        ? TABLE
                        : DASHBOARD) + " (" + String.join(", ", offered.stream().map(DocRef::getName).toList()) + ")";
        final List<String> choices = new ArrayList<>();
        if (first != null) {
            choices.add(first);
        }
        choices.add(ALL);
        choices.add(OWN_WORDS);
        final Map<String, Object> form = new LinkedHashMap<>();
        form.put("type", "object");
        final Map<String, Object> properties = new LinkedHashMap<>();
        properties.put(CHOICE, Map.of("type", "string", "title", "Which data sources?", "enum", choices,
                "default", choices.getFirst()));
        // Shown only by the last choice (decided by the user 2026-12-18: never a box standing alone under the
        // options).
        properties.put(OTHER, Map.of("type", "string", "title", "Other: which, in your words",
                "description", "e.g. web proxy logs and Windows events", FormPlaceholders.KEY,
                "The data sources, in your words", TYPED_FOR, Map.of("field", CHOICE, "options",
                        List.of(OWN_WORDS))));
        form.put("properties", properties);
        form.put("required", List.of(CHOICE));
        final ElicitResult answer = context.formTitled("Data sources").userQuestions().ask(toolName,
                UserQuestions.formCallId(request.id(),
                FORM), "Which data sources should the timeline read? Supported: the " + supported.size()
                       + " Elastic Index(es) you can use holding documents" + inPeriod(from, to) + "."
                       + (first == null
                ? ""
                : " The first choice is " + (attached.table()
                        ? AttachedSources.TABLE
                        : AttachedSources.DASHBOARD) + "."), form);
        McpElicitations.unlessSentInstead(answer, "Which data sources should the timeline read?", toolName, "");
        if (answer.action() != ElicitResult.Action.ACCEPT) {
            throw new WorkspaceException("The user didn't choose the data sources, so no timeline was built: ask "
                                         + "which to use, or give sources.");
        }
        final Map<String, Object> content = NullSafe.map(answer.content());
        final String choice = String.valueOf(content.get(CHOICE));
        if (first != null && choice.equals(first)) {
            return new Chosen(offered, false, attached.how() + ", as the user chose" + tableNote(attached),
                    attached.filters(), attached.table(), new Answer(Answer.Kind.ATTACHED, uuids(offered),
                    attached.how()));
        }
        if (ALL.equals(choice)) {
            return new Chosen(supported, true, "all supported data sources, as the user chose" + notes,
                    SourceFilters.NONE, false, new Answer(Answer.Kind.ALL, List.of(), "all supported data sources"));
        }
        final String words = String.valueOf(Objects.requireNonNullElse(content.get(OTHER), "")).strip();
        return confirm(request, context, toolName, words, supported, notes);
    }

    // The attached sources alone where no form can ask, those holding no documents in the period (or that couldn't
    // be checked) left out; null where none is left, for the usual choice.
    private Chosen attachedOnly(final AttachedSources.Attached attached,
                                final Instant from,
                                final Instant to,
                                final ToolCallContext context) {
        context.progress().report("Checking " + attached.how() + " for documents" + inPeriod(from, to));
        final IndexDataCheck.Checked checked = indexDataCheck.checkAll(attached.sources(), from, to,
                context.stopped());
        final List<DocRef> unchecked = checked.unchecked().stream().map(IndexDataCheck.Holding::doc).toList();
        final List<DocRef> kept = checked.kept().stream().filter(doc -> !unchecked.contains(doc)).toList();
        if (kept.isEmpty()) {
            return null;
        }
        final String notes = new IndexDataCheck.Checked(kept, checked.empty(), List.of()).notes();
        return new Chosen(kept, false, attached.how() + ": no form could ask which" + notes + tableNote(attached),
                attached.filters(), attached.table());
    }

    // What the result says of a table's query used, after the how; nothing for a dashboard's sources.
    private static String tableNote(final AttachedSources.Attached attached) {
        final String note = attached.tableNote();
        return note == null
                ? ""
                : ". " + note;
    }

    // The indexes the user's words name, shown to confirm.
    private Chosen confirm(final ToolCall request,
                           final ToolCallContext context,
                           final String toolName,
                           final String words,
                           final List<DocRef> supported,
                           final String notes) {
        final Matched matched = match(words, supported, this::documentation);
        final Map<String, DocRef> byLabel = labels(matched.listed().isEmpty()
                ? supported
                : matched.listed());
        final List<String> preselected = byLabel.entrySet().stream()
                .filter(entry -> matched.preselected().contains(entry.getValue()))
                .map(Map.Entry::getKey)
                .toList();
        final Map<String, Object> field = new LinkedHashMap<>();
        field.put("type", "array");
        field.put("title", "These data sources?");
        field.put("items", Map.of("type", "string", "enum", List.copyOf(byLabel.keySet())));
        field.put("default", preselected);
        final Map<String, Object> form = new LinkedHashMap<>();
        form.put("type", "object");
        form.put("properties", Map.of(INDEXES, field));
        form.put("required", List.of(INDEXES));
        final ElicitResult answer = context.formTitled("Confirm data sources").userQuestions().ask(toolName,
                UserQuestions.formCallId(request.id(),
                CONFIRM_FORM), matched.listed().isEmpty()
                ? "No data source's name or documentation matches '" + words + "'. Which of these?"
                : "The data sources matching '" + words + "'. Read these?", form);
        McpElicitations.unlessSentInstead(answer, "Read these data sources?", toolName, "");
        if (answer.action() != ElicitResult.Action.ACCEPT) {
            throw new WorkspaceException("The user didn't confirm the data sources, so no timeline was built.");
        }
        final Object picked = NullSafe.map(answer.content()).get(INDEXES);
        final List<DocRef> chosen = new ArrayList<>();
        if (picked instanceof final List<?> list) {
            list.forEach(label -> NullSafe.consume(byLabel.get(String.valueOf(label)), chosen::add));
        } else if (picked != null) {
            NullSafe.consume(byLabel.get(String.valueOf(picked)), chosen::add);
        }
        if (chosen.isEmpty()) {
            throw new WorkspaceException("The user chose no data source, so no timeline was built.");
        }
        return new Chosen(chosen, false, "the data sources matching the user's words '" + words + "', as they "
                                         + "confirmed" + notes, SourceFilters.NONE, false,
                new Answer(Answer.Kind.CONFIRMED, uuids(chosen), "the data sources matching their words '" + words
                                                                 + "'"));
    }

    /// The sources the user chose in a form earlier in the chat, for a later call naming none, so they aren't asked
    /// again (chat 202, 2026-11-30): all supported, checked again over this call's period; those their words named,
    /// as they confirmed them; or those of the attachment, while it still gives them. Never asked where no form can
    /// ask: the caller takes the usual way.
    ///
    /// @param earlier  The user's earlier answer.
    /// @param context  The call's context.
    /// @param from     The period's start, or null where the call gives no period.
    /// @param to       The period's end, or null where the call gives no period.
    /// @param attached The table or dashboard attached to the chat now.
    /// @return The indexes chosen and how, no answer to keep; null where the answer gives none now (its indexes
    /// can't be used, or the attachment is gone), for the form to ask afresh.
    /// @throws WorkspaceException as [#supported] does, where all supported were chosen.
    Chosen reuse(final Answer earlier,
                 final ToolCallContext context,
                 final Instant from,
                 final Instant to,
                 final AttachedSources.Attached attached) {
        final String how = "as the user chose earlier in this chat (" + earlier.said();
        return switch (earlier.kind()) {
            case ALL -> {
                final IndexDataCheck.Checked checked = supported(from, to, context);
                yield new Chosen(checked.kept(), true, how + ")" + checked.notes());
            }
            case CONFIRMED -> {
                final List<DocRef> still = usable().stream()
                        .filter(doc -> earlier.indexes().contains(doc.getUuid()))
                        .toList();
                yield still.isEmpty()
                        ? null
                        : new Chosen(still, false, how + ": " + String.join(", ",
                                still.stream().map(DocRef::getName).toList()) + ")");
            }
            case ATTACHED -> {
                final List<DocRef> still = attached.sources().stream()
                        .filter(doc -> earlier.indexes().contains(doc.getUuid()))
                        .toList();
                yield still.isEmpty()
                        ? null
                        : new Chosen(still, false, how + ")" + tableNote(attached), attached.filters(),
                                attached.table());
            }
        };
    }

    private static List<String> uuids(final List<DocRef> docs) {
        return docs.stream().map(DocRef::getUuid).toList();
    }

    private String documentation(final DocRef doc) {
        try {
            return dataSourceAccess.documentation(doc).orElse("");
        } catch (final RuntimeException e) {
            return "";
        }
    }

    /// The indexes some words name: by their names and documentation. A word most of the indexes match (e.g.
    /// "events") says nothing of which, so only the others' matches are chosen beforehand.
    ///
    /// @param words         The user's words.
    /// @param supported     The indexes.
    /// @param documentation Each index's documentation.
    /// @return Those any word matches, and those a telling word matches.
    static Matched match(final String words,
                         final List<DocRef> supported,
                         final Function<DocRef, String> documentation) {
        final Set<String> wanted = new LinkedHashSet<>();
        final Matcher matcher = WORD.matcher(NullSafe.string(words));
        while (matcher.find()) {
            wanted.add(stem(matcher.group().toLowerCase(Locale.ROOT)));
        }
        final Map<DocRef, Set<String>> hits = new LinkedHashMap<>();
        final Map<String, Integer> indexesPerWord = new LinkedHashMap<>();
        for (final DocRef doc : supported) {
            final Set<String> theirs = new LinkedHashSet<>();
            final Matcher own = WORD.matcher(doc.getName() + " " + NullSafe.string(documentation.apply(doc)));
            while (own.find()) {
                theirs.add(stem(own.group().toLowerCase(Locale.ROOT)));
            }
            final Set<String> shared = new LinkedHashSet<>(wanted);
            shared.retainAll(theirs);
            if (!shared.isEmpty()) {
                hits.put(doc, shared);
                shared.forEach(word -> indexesPerWord.merge(word, 1, Integer::sum));
            }
        }
        final List<DocRef> preselected = new ArrayList<>();
        hits.forEach((doc, shared) -> {
            if (supported.size() < 3 || shared.stream().anyMatch(word -> indexesPerWord.get(word) * 2
                                                                         <= supported.size())) {
                preselected.add(doc);
            }
        });
        return new Matched(List.copyOf(hits.keySet()), preselected);
    }

    private static String stem(final String word) {
        return word.length() > 3 && word.endsWith("s")
                ? word.substring(0, word.length() - 1)
                : word;
    }

    // Each index by a label naming it, its uuid's start added where two share a name.
    private static Map<String, DocRef> labels(final List<DocRef> docs) {
        final Map<String, Integer> names = new LinkedHashMap<>();
        docs.forEach(doc -> names.merge(doc.getName(), 1, Integer::sum));
        final Map<String, DocRef> out = new LinkedHashMap<>();
        for (final DocRef doc : docs) {
            out.put(names.get(doc.getName()) > 1
                    ? doc.getName() + " (" + doc.getUuid().substring(0, Math.min(8, doc.getUuid().length())) + ")"
                    : doc.getName(), doc);
        }
        return out;
    }

    // --------------------------------------------------------------------------------


    /// The sources chosen.
    ///
    /// @param indexes    The indexes.
    /// @param all        True if they are all supported: those without the user's events are left out, listed.
    /// @param how        How they were chosen, for the result.
    /// @param filters    The filter each is read under (an attached table's query on its data source); none for none.
    /// @param readsTable True if the attached table's query is what is read: its time range is then the period,
    ///                   where the call gives none.
    /// @param answer     The user's answer in a form, kept for the chat's later calls; null where none was asked.
    record Chosen(List<DocRef> indexes,
                  boolean all,
                  String how,
                  SourceFilters filters,
                  boolean readsTable,
                  Answer answer) {

        /// Copies the list; no filters for null.
        Chosen {
            indexes = List.copyOf(indexes);
            filters = Objects.requireNonNullElse(filters, SourceFilters.NONE);
        }

        /// Not asked in a form.
        ///
        /// @param indexes    The indexes.
        /// @param all        True if they are all supported.
        /// @param how        How they were chosen, for the result.
        /// @param filters    The filter each is read under; none for null.
        /// @param readsTable True if the attached table's query is what is read.
        Chosen(final List<DocRef> indexes,
               final boolean all,
               final String how,
               final SourceFilters filters,
               final boolean readsTable) {
            this(indexes, all, how, filters, readsTable, null);
        }

        /// Read under no filter.
        ///
        /// @param indexes The indexes.
        /// @param all     True if they are all supported.
        /// @param how     How they were chosen, for the result.
        Chosen(final List<DocRef> indexes, final boolean all, final String how) {
            this(indexes, all, how, SourceFilters.NONE, false);
        }
    }


    // --------------------------------------------------------------------------------


    /// The user's answer to the sources' form, as resolved: kept for the chat ([TimelineSourceAnswers]).
    ///
    /// @param kind    Which choice.
    /// @param indexes The uuids of the indexes chosen (none for all supported, checked again each call).
    /// @param said    How the result names the choice, e.g. "all supported data sources".
    record Answer(Kind kind, List<String> indexes, String said) {

        /// Copies the list.
        Answer {
            indexes = List.copyOf(NullSafe.list(indexes));
        }

        /// The choices kept.
        enum Kind {
            /// All supported data sources.
            ALL,
            /// Those the user's words named, as they confirmed.
            CONFIRMED,
            /// The attached table's query or dashboard's sources.
            ATTACHED
        }
    }


    // --------------------------------------------------------------------------------


    /// The indexes some words name.
    ///
    /// @param listed      Those any word matches.
    /// @param preselected Those a telling word matches.
    record Matched(List<DocRef> listed, List<DocRef> preselected) {

        /// Copies the lists.
        Matched {
            listed = List.copyOf(listed);
            preselected = List.copyOf(preselected);
        }
    }
}

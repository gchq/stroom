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

package stroom.query.impl;

import stroom.docref.DocRef;
import stroom.query.api.Column;
import stroom.query.api.DateTimeSettings;
import stroom.query.api.ExpressionItem;
import stroom.query.api.ExpressionOperator;
import stroom.query.api.ExpressionTerm;
import stroom.query.api.ExpressionTerm.Condition;
import stroom.query.api.Query;
import stroom.query.api.ResultRequest;
import stroom.query.api.SearchRequest;
import stroom.query.api.TableSettings;
import stroom.query.api.TimeRange;
import stroom.query.api.datasource.FieldType;
import stroom.query.api.datasource.FindFieldCriteria;
import stroom.query.api.datasource.IndexField;
import stroom.query.api.datasource.QueryField;
import stroom.query.api.datasource.QueryFieldProvider;
import stroom.query.check.SavedQueryContent;
import stroom.query.check.SavedQueryContent.Kind;
import stroom.query.check.SavedQueryContentProvider;
import stroom.query.common.v2.DateExpressionParser;
import stroom.query.common.v2.ExpressionContextFactory;
import stroom.query.common.v2.IndexFieldCache;
import stroom.query.impl.StroomQLFixes.FixListener;
import stroom.query.language.SearchRequestFactory;
import stroom.query.language.functions.ExpressionContext;
import stroom.query.language.functions.ExpressionParser;
import stroom.query.language.functions.FieldIndex;
import stroom.query.language.functions.ParamFactory;
import stroom.query.language.functions.ref.CompileHints;
import stroom.security.api.SecurityContext;
import stroom.task.api.TaskTerminatedException;
import stroom.util.logging.LambdaLogger;
import stroom.util.logging.LambdaLoggerFactory;
import stroom.util.logging.LogUtil;
import stroom.util.shared.NullSafe;
import stroom.util.shared.PageRequest;
import stroom.util.shared.ResultPage;

import jakarta.inject.Inject;
import jakarta.inject.Provider;

import java.text.ParseException;
import java.time.DateTimeException;
import java.time.ZonedDateTime;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.Consumer;
import java.util.function.Function;
import java.util.function.Predicate;

/// Reads every query, expression, expression tree and time range that is saved by the grammar of StroomQL, as they
/// are read when they are used, and lists each that doesn't read, with why, and each that reads but may mean
/// something other than what its author meant. It fixes what is saved, where what is saved means the same after the
/// fix, when it is asked to, by [StroomQLFixes].
public class StroomQLChecker {

    private static final LambdaLogger LOGGER = LambdaLoggerFactory.getLogger(StroomQLChecker.class);

    private static final int NANOS_PER_MILLI = 1_000_000;

    private final Set<SavedQueryContentProvider> providers;
    private final SearchRequestFactory searchRequestFactory;
    private final ExpressionContextFactory expressionContextFactory;
    private final Provider<QueryFieldProvider> queryFieldProviderProvider;
    private final Provider<IndexFieldCache> indexFieldCacheProvider;
    private final QueryStore queryStore;
    private final SecurityContext securityContext;

    /// @param providers                  The providers of what is saved.
    /// @param searchRequestFactory       Reads queries, as a search does.
    /// @param expressionContextFactory   Makes the context that a query is read in.
    /// @param queryFieldProviderProvider Gives the fields of data sources, to tell which terms are of dates.
    /// @param queryStore                 Gives the query of a query document that a dashboard refers to.
    /// @param securityContext            Lets everything be read.
    @Inject
    public StroomQLChecker(final Set<SavedQueryContentProvider> providers,
                           final SearchRequestFactory searchRequestFactory,
                           final ExpressionContextFactory expressionContextFactory,
                           final Provider<QueryFieldProvider> queryFieldProviderProvider,
                           final Provider<IndexFieldCache> indexFieldCacheProvider,
                           final QueryStore queryStore,
                           final SecurityContext securityContext) {
        this.providers = providers;
        this.searchRequestFactory = searchRequestFactory;
        this.expressionContextFactory = expressionContextFactory;
        this.queryFieldProviderProvider = queryFieldProviderProvider;
        this.indexFieldCacheProvider = indexFieldCacheProvider;
        this.queryStore = queryStore;
        this.securityContext = securityContext;
    }

    /// Checks everything that is saved, as it is saved, and changes nothing.
    ///
    /// @return What doesn't read and what may mean something else, sorted by what it is saved in.
    public List<Finding> check() {
        return securityContext.asProcessingUserResult(() -> {
            final List<Finding> findings = new ArrayList<>();
            final Map<DocRef, DataSourceFields> fieldsOfDataSources = new HashMap<>();
            forEachProvider("check", findings, provider ->
                    provider.forEach(content -> check(content, fieldsOfDataSources, findings)));
            sort(findings);
            return findings;
        });
    }

    /// Works out the fixes of everything that is saved, where what is saved means the same after them, and makes
    /// them if asked to, saving each document whose parts are fixed. What is found is of what is saved as it is
    /// after the fixes, so what they fix isn't found, other than for a document that couldn't be saved, which is
    /// found as it is. Each fix is logged.
    ///
    /// @param save Whether to save the fixes, or only to list them.
    /// @return The fixes, made or that would be made, what is still found, sorted by what it is saved in, and
    ///         whether every part could be read, fixed where it needed to be, and saved.
    public Report fix(final boolean save) {
        return fix(save, docRef -> true, info -> {
        });
    }

    /// Works out the fixes of the documents that `docs` accepts, as [#fix(boolean)] does for every document, and
    /// makes them if asked to. The parts of any other document are read but neither checked nor changed, so are
    /// neither found nor saved. What is being read is told to `progress`, once for each document, chosen or not,
    /// which may stop the work by throwing [TaskTerminatedException]; the work then ends with [Stopped], which
    /// holds the fixes of the documents saved before the stop.
    ///
    /// @param save     Whether to save the fixes, or only to list them.
    /// @param docs     Which documents to check and fix.
    /// @param progress Is told what is being read, as each document is reached.
    /// @return The fixes of those documents, made or that would be made, what is still found in them and in what
    ///         couldn't be read at all, sorted by what it is saved in, and whether every part of them could be read,
    ///         fixed where it needed to be, and saved.
    /// @throws Stopped If `progress` asked to stop.
    public Report fix(final boolean save,
                      final Predicate<DocRef> docs,
                      final Consumer<String> progress) {
        return securityContext.asProcessingUserResult(() -> {
            final List<Finding> findings = new ArrayList<>();
            final List<Fix> fixes = new ArrayList<>();
            final Map<DocRef, DataSourceFields> fieldsOfDataSources = new HashMap<>();
            // The parts of the document being given, as they were saved, as each document's parts are given
            // together and then it is saved, so that a document that can't be saved is checked as it is.
            final List<SavedQueryContent> partsOfDoc = new ArrayList<>();
            final AtomicBoolean complete = new AtomicBoolean(true);
            final AtomicInteger partsRead = new AtomicInteger();
            // The document whose parts are being given, chosen or not, so progress is told once for each.
            final AtomicReference<DocRef> docRead = new AtomicReference<>();
            // Set once progress asks to stop, so that every later part throws too, even where a provider catches
            // what reading a document throws and gives it as unreadable.
            final AtomicBoolean stopped = new AtomicBoolean(false);
            final Consumer<SavedQueryContentProvider> action = provider -> provider.rewrite(content -> {
                if (stopped.get()) {
                    throw new TaskTerminatedException();
                }
                partsRead.incrementAndGet();
                if (!Objects.equals(docRead.get(), content.doc())) {
                    // Told for every document, chosen or not, so that a fix of a few documents can still be
                    // stopped and still shows it is running while it reads the rest. The documents before this one
                    // have been saved, so are in the fixes if a stop ends the work here.
                    docRead.set(content.doc());
                    try {
                        progress.accept(LogUtil.message("Reading {} '{}', {} parts read so far",
                                NullSafe.get(content.doc(), DocRef::getType),
                                NullSafe.get(content.doc(), DocRef::getName),
                                partsRead.get()));
                    } catch (final TaskTerminatedException e) {
                        stopped.set(true);
                        throw e;
                    }
                }
                if (!docs.test(content.doc())) {
                    return content;
                }
                if (!partsOfDoc.isEmpty() && !partsOfDoc.getFirst().doc().equals(content.doc())) {
                    partsOfDoc.clear();
                }
                switch (content.kind()) {
                    case UNSAVED -> {
                        // Its fixes were listed before it was saved, but weren't made, and what is found is of it
                        // as it is.
                        complete.set(false);
                        fixes.removeIf(fix -> content.doc().equals(fix.doc()));
                        findings.removeIf(finding -> content.doc().equals(finding.doc()));
                        partsOfDoc.forEach(part -> check(part, fieldsOfDataSources, findings));
                        findings.add(Finding.error(content, "It was fixed but couldn't be saved, so is as it was: "
                                                            + content.text()));
                        return content;
                    }
                    case UNREADABLE -> complete.set(false);
                    case EXPRESSION_TREE -> {
                        if (content.tree() != null && fieldsOfTree(content, fieldsOfDataSources).error() != null) {
                            // Its date terms can't be told, so can't be fixed until its fields can be read.
                            complete.set(false);
                        }
                    }
                    default -> {
                        // Nothing that stops it being fixed.
                    }
                }
                partsOfDoc.add(content);
                final SavedQueryContent fixed = fixed(content, fieldsOfDataSources, fixes);
                check(fixed, fieldsOfDataSources, findings);
                return save
                        ? fixed
                        : content;
            });
            final boolean providersRead;
            try {
                providersRead = forEachProvider("fix", findings, action);
            } catch (final TaskTerminatedException e) {
                // The fixes listed are those of the documents saved before the stop.
                throw new Stopped(finish(save, fixes, findings, false));
            }
            return finish(save, fixes, findings, providersRead && complete.get());
        });
    }

    // Logs the fixes if they were made, and sorts what was found.
    private static Report finish(final boolean save,
                                 final List<Fix> fixes,
                                 final List<Finding> findings,
                                 final boolean complete) {
        if (save) {
            fixes.forEach(fix -> LOGGER.info(() -> LogUtil.message("Fixed {} {} ({}){}: '{}' is now '{}'",
                    fix.doc().getType(), fix.doc().getName(), fix.doc().getUuid(),
                    fix.part() == null
                            ? ""
                            : ", " + fix.part(),
                    fix.was(), fix.now())));
        }
        sort(findings);
        fixes.sort(Comparator.comparing((Fix fix) -> fix.doc().getType())
                .thenComparing(fix -> fix.doc().getName(), Comparator.nullsFirst(Comparator.naturalOrder())));
        return new Report(fixes, findings, complete);
    }

    // Gives each provider to an action, and lists a provider that fails as an error, so the rest are still read.
    // Says whether none failed.
    private boolean forEachProvider(final String what,
                                    final List<Finding> findings,
                                    final Consumer<SavedQueryContentProvider> action) {
        boolean allRead = true;
        for (final SavedQueryContentProvider provider : providers) {
            try {
                action.accept(provider);
            } catch (final TaskTerminatedException e) {
                throw e;
            } catch (final RuntimeException e) {
                allRead = false;
                LOGGER.error(() -> LogUtil.message("Unable to {} what {} gives: {}", what,
                        provider.getClass().getSimpleName(), e.getMessage()), e);
                findings.add(new Finding(null, provider.getClass().getSimpleName(), Severity.ERROR,
                        "What it saves couldn't all be read to " + what + " it: " + e.getMessage()));
            }
        }
        return allRead;
    }

    private static void sort(final List<Finding> findings) {
        findings.sort(Comparator.comparing((Finding finding) -> NullSafe.get(finding.doc(), DocRef::getType),
                        Comparator.nullsFirst(Comparator.naturalOrder()))
                .thenComparing(finding -> NullSafe.get(finding.doc(), DocRef::getName),
                        Comparator.nullsFirst(Comparator.naturalOrder())));
    }

    /// Gives a part of something saved with the fixes that are certain, noting each in `fixes`.
    ///
    /// @param content             The part.
    /// @param fieldsOfDataSources The types of the fields of each data source that have been looked up.
    /// @param fixes               Takes each fix.
    /// @return The part, fixed, or `content` itself if nothing was.
    SavedQueryContent fixed(final SavedQueryContent content,
                            final Map<DocRef, DataSourceFields> fieldsOfDataSources,
                            final List<Fix> fixes) {
        final FixListener listener = (was, now) -> fixes.add(new Fix(content.doc(), content.part(), was, now));
        try {
            return switch (content.kind()) {
                case EXPRESSION_TREE -> {
                    final Map<String, FieldType> types = content.tree() == null
                            ? null
                            : fieldsOfTree(content, fieldsOfDataSources).types();
                    if (types == null) {
                        yield content;
                    }
                    final ExpressionOperator unquoted = StroomQLFixes.unquoteDateTerms(content.tree(), types,
                            listener);
                    final ExpressionOperator tree = StroomQLTermTyping.type(unquoted, types,
                            indexFields(content), listener);
                    yield tree == content.tree()
                            ? content
                            : content.withTree(tree);
                }
                case TIME_RANGE -> {
                    if (content.timeRange() == null) {
                        yield content;
                    }
                    final TimeRange timeRange = StroomQLFixes.unquoteTimeRange(content.timeRange(), listener);
                    yield timeRange == content.timeRange()
                            ? content
                            : content.withTimeRange(timeRange);
                }
                case QUERY -> fixedText(content, StroomQLTextFixes.fixQuery(content.text(), listener));
                case EXPRESSION -> fixedText(content, StroomQLTextFixes.fixExpression(content.text(), listener));
                case UNREADABLE, UNSAVED -> content;
            };
        } catch (final RuntimeException e) {
            // What can't be fixed is left as it is, and the check of it says why.
            LOGGER.debug(e::getMessage, e);
            return content;
        }
    }

    private static SavedQueryContent fixedText(final SavedQueryContent content, final String text) {
        return Objects.equals(text, content.text())
                ? content
                : content.withText(text);
    }

    /// Checks one part of something saved.
    ///
    /// @param content             The part.
    /// @param fieldsOfDataSources The types of the fields of each data source that have been looked up.
    /// @param findings            Takes what is found.
    void check(final SavedQueryContent content,
               final Map<DocRef, DataSourceFields> fieldsOfDataSources,
               final List<Finding> findings) {
        try {
            switch (content.kind()) {
                case QUERY -> checkQuery(content, fieldsOfDataSources, findings);
                case EXPRESSION -> checkExpression(content, fieldsOfDataSources, findings);
                case EXPRESSION_TREE -> checkTree(content, fieldsOfDataSources, findings);
                case TIME_RANGE -> checkTimeRange(content, findings);
                case UNREADABLE -> findings.add(Finding.error(content,
                        "It couldn't be read to check it: " + content.text()));
                case UNSAVED -> findings.add(Finding.error(content,
                        "It couldn't be saved: " + content.text()));
            }
        } catch (final RuntimeException e) {
            LOGGER.debug(e::getMessage, e);
            findings.add(Finding.error(content, "It couldn't be checked: " + e.getMessage()));
        }
    }

    private void checkQuery(final SavedQueryContent content,
                            final Map<DocRef, DataSourceFields> fieldsOfDataSources,
                            final List<Finding> findings) {
        final String query = content.text();
        if (NullSafe.isBlankString(query)) {
            return;
        }
        // The hints that are given while the query is compiled: what is probably a mistake, though it still runs.
        final CompileHints hints = new CompileHints();
        try {
            if (AndOrWithoutBrackets.usesParam(query)) {
                // It reads by the grammar, as usesParam says, and the rest can only be read with the values of its
                // parameters, which a dashboard or a query document gives when it is run.
                LOGGER.debug("Only the grammar of a query that uses param() is checked");
            } else {
                final SearchRequest request = read(query, hints);
                typeRefusals(request, fieldsOfDataSources, hints)
                        .forEach(refusal -> findings.add(Finding.error(content, refusal)));
            }
        } catch (final RuntimeException e) {
            findings.add(Finding.error(content, e.getMessage()));
            return;
        }
        hints.list().forEach(hint -> findings.add(Finding.warning(content, hint)));
        AndOrWithoutBrackets.inQuery(query).forEach(warning -> findings.add(Finding.warning(content, warning)));
    }

    // Why each column of a query is refused when it is compiled with the types that its data source declares for its
    // fields, as a search compiles it. A column that is refused without the types too is left to the search, as it
    // may only compile with what the search gives it.
    private List<String> typeRefusals(final SearchRequest request,
                                      final Map<DocRef, DataSourceFields> fieldsOfDataSources,
                                      final CompileHints hints) {
        final List<String> refusals = new ArrayList<>();
        final DocRef dataSource = NullSafe.get(request, SearchRequest::getQuery, Query::getDataSource);
        if (dataSource == null) {
            return refusals;
        }
        final Map<String, FieldType> types = fieldsOfDataSources.computeIfAbsent(dataSource, this::fieldsOf).types();
        if (types.isEmpty()) {
            return refusals;
        }
        for (final ResultRequest resultRequest : NullSafe.list(request.getResultRequests())) {
            for (final TableSettings table : NullSafe.list(resultRequest.getMappings())) {
                for (final Column column : NullSafe.list(NullSafe.get(table, TableSettings::getColumns))) {
                    final String expression = NullSafe.get(column, Column::getExpression);
                    if (!NullSafe.isBlankString(expression) && compiles(expression, Map.of())) {
                        final String refusal = refusal(expression, types, hints);
                        if (refusal != null) {
                            refusals.add("Column '" + column.getName() + "': " + refusal);
                        }
                    }
                }
            }
        }
        return refusals;
    }

    private static boolean compiles(final String expression, final Map<String, FieldType> types) {
        // The hints are those of compiling with the types, so these are not kept.
        return refusal(expression, types, new CompileHints()) == null;
    }

    // Why an expression is refused when it is compiled with the given types of fields, or null if it isn't. The
    // hints of compiling it are given to the given hints.
    private static String refusal(final String expression,
                                  final Map<String, FieldType> types,
                                  final CompileHints hints) {
        final FieldIndex fieldIndex = new FieldIndex();
        types.forEach(fieldIndex::setFieldType);
        try {
            new ExpressionParser(new ParamFactory(new HashMap<>()))
                    .parse(contextWith(hints), fieldIndex, expression);
            return null;
        } catch (final ParseException | RuntimeException e) {
            return Objects.requireNonNullElse(e.getMessage(), e.getClass().getSimpleName());
        }
    }

    // The context that an expression is compiled with here, which gives its hints to the given hints.
    private static ExpressionContext contextWith(final CompileHints hints) {
        return new ExpressionContext().copy().hints(hints).build();
    }

    // Reads a query as a search does, with no parameters, so throws why it doesn't read.
    private SearchRequest read(final String query) {
        return read(query, new CompileHints());
    }

    // Reads a query as a search does, with no parameters, so throws why it doesn't read. The hints of compiling it
    // are given to the given hints.
    private SearchRequest read(final String query, final CompileHints hints) {
        final SearchRequest sampleRequest = new SearchRequest(
                null, null, Query.builder().build(), null, null, false, null);
        final ExpressionContext expressionContext = expressionContextFactory.createContext(sampleRequest)
                .copy()
                .hints(hints)
                .build();
        return searchRequestFactory.create(query, sampleRequest, expressionContext);
    }

    // The data source of the query that a tree's terms are of, or null if it can't be worked out, as the query uses
    // param() or doesn't read, which the check of the query itself says.
    private DocRef dataSourceOfQuery(final SavedQueryContent content) {
        try {
            final String query = content.text() != null
                    ? content.text()
                    : queryStore.readDocument(content.queryRef()).getQuery();
            if (NullSafe.isBlankString(query) || AndOrWithoutBrackets.usesParam(query)) {
                return null;
            }
            return NullSafe.get(read(query), SearchRequest::getQuery, Query::getDataSource);
        } catch (final RuntimeException e) {
            LOGGER.debug(e::getMessage, e);
            return null;
        }
    }

    private void checkExpression(final SavedQueryContent content,
                                 final Map<DocRef, DataSourceFields> fieldsOfDataSources,
                                 final List<Finding> findings) {
        final String expression = content.text();
        if (NullSafe.isBlankString(expression)) {
            return;
        }
        // An expression is compiled with the types that its data source declares for its fields, so one that uses a
        // field as a type it isn't, as text as a number, is listed. A data source whose fields can't be read leaves
        // its fields untyped, so they aren't checked.
        final FieldIndex fieldIndex = new FieldIndex();
        if (content.dataSource() != null) {
            fieldsOfDataSources.computeIfAbsent(content.dataSource(), this::fieldsOf)
                    .types()
                    .forEach(fieldIndex::setFieldType);
        }
        final CompileHints hints = new CompileHints();
        try {
            new ExpressionParser(new ParamFactory(new HashMap<>()))
                    .parse(contextWith(hints), fieldIndex, expression);
        } catch (final ParseException | RuntimeException e) {
            findings.add(Finding.error(content, e.getMessage()));
            return;
        }
        hints.list().forEach(hint -> findings.add(Finding.warning(content, hint)));
        AndOrWithoutBrackets.inExpression(expression)
                .forEach(warning -> findings.add(Finding.warning(content, warning)));
    }

    private void checkTree(final SavedQueryContent content,
                           final Map<DocRef, DataSourceFields> fieldsOfDataSources,
                           final List<Finding> findings) {
        if (content.tree() == null) {
            return;
        }
        final TreeFields fields = fieldsOfTree(content, fieldsOfDataSources);
        if (fields.error() != null) {
            findings.add(Finding.warning(content, "Its date terms weren't checked, as the fields of "
                                                  + describe(fields.dataSource()) + " couldn't be read: "
                                                  + fields.error()));
        } else if (fields.types() != null) {
            checkItem(content, content.tree(), fields.types(), findings);
            StroomQLTermTyping.notes(content.tree(), fields.types(), indexFields(content))
                    .forEach(note -> findings.add(Finding.warning(content, note)));
        }
    }

    // Gives the field of a name of the index that a tree searches, or null if the tree's data source isn't an index,
    // hasn't got the field, or its field can't be looked up.
    private Function<String, IndexField> indexFields(final SavedQueryContent content) {
        final DocRef dataSource = content.fields() != null
                ? null
                : dataSourceOfTree(content);
        if (dataSource == null) {
            return field -> null;
        }
        final Map<String, IndexField> looked = new HashMap<>();
        return field -> looked.computeIfAbsent(field, name -> {
            try {
                return indexFieldCacheProvider.get().get(dataSource, name);
            } catch (final RuntimeException e) {
                LOGGER.debug(e::getMessage, e);
                return null;
            }
        });
    }

    // The types of the fields that the terms of a tree are of. They aren't known if there is no data source, when no
    // term can be told to be a date term, or if its fields couldn't be read.
    private TreeFields fieldsOfTree(final SavedQueryContent content,
                                    final Map<DocRef, DataSourceFields> fieldsOfDataSources) {
        if (content.fields() != null) {
            return new TreeFields(typesOf(content.fields()), null, null);
        }
        final DocRef dataSource = dataSourceOfTree(content);
        if (dataSource == null) {
            return new TreeFields(null, null, null);
        }
        // A data source whose fields can't be read is tried once, as the lookup may be slow, as of a remote index.
        final DataSourceFields fields = fieldsOfDataSources.computeIfAbsent(dataSource, this::fieldsOf);
        return fields.error() != null
                ? new TreeFields(null, dataSource, fields.error())
                : new TreeFields(fields.types(), dataSource, null);
    }

    // The data source whose fields the terms of a tree are of, or null if it isn't known.
    private DocRef dataSourceOfTree(final SavedQueryContent content) {
        if (content.dataSource() != null) {
            return content.dataSource();
        }
        return content.text() != null || content.queryRef() != null
                ? dataSourceOfQuery(content)
                : null;
    }

    private void checkItem(final SavedQueryContent content,
                           final ExpressionItem item,
                           final Map<String, FieldType> types,
                           final List<Finding> findings) {
        if (item == null || !item.enabled()) {
            return;
        }
        if (item instanceof final ExpressionOperator operator) {
            for (final ExpressionItem child : NullSafe.list(operator.getChildren())) {
                checkItem(content, child, types, findings);
            }
        } else if (item instanceof final ExpressionTerm term
                   && !term.hasLiteral()
                   && FieldType.DATE.equals(types.get(term.getField()))) {
            // A literal was written by StroomQL, so reads, and a condition item is read when it is saved.
            checkDateTerm(content, term, findings);
        }
    }

    private void checkDateTerm(final SavedQueryContent content,
                               final ExpressionTerm term,
                               final List<Finding> findings) {
        final Condition condition = term.getCondition();
        final String value = term.getValue();
        // Only these read their value as dates, as in ExpressionPredicateFactory.createDateTermPredicate; the others,
        // as contains and matches regex, read it as text.
        if (!StroomQLFixes.DATE_CONDITIONS.contains(condition) || NullSafe.isBlankString(value)) {
            return;
        }
        if (StroomQLFixes.hasParam(value)) {
            // Its value is only known when it is used.
            return;
        }
        final String[] values = Condition.BETWEEN.equals(condition) || Condition.IN.equals(condition)
                ? DateExpressionParser.splitValues(value)
                : new String[]{value};
        final List<Long> dates = new ArrayList<>();
        for (final String one : values) {
            try {
                // A term of a tree is compared in milliseconds, as in ExpressionPredicateFactory.getTermDate.
                dates.add(readDate(one, true));
            } catch (final RuntimeException e) {
                findings.add(Finding.error(content, "The date term '" + one.trim() + "' of '" + term.getField()
                                                    + "': " + e.getMessage()));
            }
        }
        // As ExpressionPredicateFactory's DateBetween refuses them.
        if (Condition.BETWEEN.equals(condition)) {
            if (values.length != 2) {
                findings.add(Finding.error(content, "The between term of '" + term.getField() + "' needs two dates, "
                                                    + "from and to, but has " + values.length + ": " + value));
            } else if (dates.size() == 2 && dates.getFirst() >= dates.getLast()) {
                findings.add(Finding.error(content, "The between term of '" + term.getField() + "' has a first "
                                                    + "date that isn't before its second: " + value));
            }
        }
    }

    private void checkTimeRange(final SavedQueryContent content, final List<Finding> findings) {
        final TimeRange timeRange = content.timeRange();
        if (timeRange == null) {
            return;
        }
        for (final String end : new String[]{timeRange.getFrom(), timeRange.getTo()}) {
            if (!NullSafe.isBlankString(end) && !StroomQLFixes.hasParam(end)) {
                try {
                    readDate(end, false);
                } catch (final RuntimeException e) {
                    findings.add(Finding.error(content, "The end '" + end.trim() + "' of the time range: "
                                                        + e.getMessage()));
                }
            }
        }
    }

    // Reads a date term to its milliseconds, or throws why it doesn't read, in words for its author.
    private static long readDate(final String value, final boolean wholeMillis) {
        final String trimmed = value.trim();
        try {
            final ZonedDateTime dateTime = DateExpressionParser.parse(trimmed, DateTimeSettings.builder().build())
                    .orElseThrow(() -> new DateTimeException("There is no date"));
            if (wholeMillis && dateTime.getNano() % NANOS_PER_MILLI != 0) {
                throw new DateTimeException("It has a part of a millisecond, which can't be compared");
            }
            return dateTime.toInstant().toEpochMilli();
        } catch (final RuntimeException e) {
            final String unquoted = StroomQLFixes.unquote(trimmed);
            if (!NullSafe.isBlankString(unquoted) && readsAsDate(unquoted, wholeMillis)) {
                throw new DateTimeException("A date term isn't quoted, so take the quotes off, as " + unquoted, e);
            }
            throw e;
        }
    }

    /// Whether a date term or an end of a time range reads, as it is read when it is used.
    ///
    /// @param value       The date term.
    /// @param wholeMillis Whether it must be a whole millisecond, as a date term of a tree must.
    /// @return Whether it reads.
    static boolean readsAsDate(final String value, final boolean wholeMillis) {
        try {
            readDate(value, wholeMillis);
            return true;
        } catch (final RuntimeException e) {
            return false;
        }
    }

    private DataSourceFields fieldsOf(final DocRef dataSource) {
        try {
            final FindFieldCriteria criteria = new FindFieldCriteria(
                    PageRequest.unlimited(),
                    FindFieldCriteria.DEFAULT_SORT_LIST,
                    dataSource);
            final ResultPage<QueryField> page = queryFieldProviderProvider.get().findFields(criteria);
            return new DataSourceFields(typesOf(NullSafe.list(NullSafe.get(page, ResultPage::getValues))), null);
        } catch (final RuntimeException e) {
            LOGGER.debug(e::getMessage, e);
            return new DataSourceFields(Map.of(), Objects.requireNonNullElse(e.getMessage(),
                    e.getClass().getSimpleName()));
        }
    }

    private static Map<String, FieldType> typesOf(final List<QueryField> fields) {
        final Map<String, FieldType> types = new HashMap<>();
        for (final QueryField field : fields) {
            if (field != null && field.getFldName() != null && field.getFldType() != null) {
                types.put(field.getFldName(), field.getFldType());
            }
        }
        return types;
    }

    private static String describe(final DocRef docRef) {
        return NullSafe.getOrElse(docRef, DocRef::getName, "?") + " (" + NullSafe.get(docRef, DocRef::getType)
               + ")";
    }

    /// Something found by the checker.
    ///
    /// @param doc      What it is saved in, or null if it is about a whole provider.
    /// @param part     Where it is in what it is saved in, or null if it is the whole of it.
    /// @param severity Whether it doesn't read or may mean something else.
    /// @param message  What is wrong, in words for the author.
    public record Finding(DocRef doc, String part, Severity severity, String message) {

        /// Makes a finding of a part that doesn't read.
        ///
        /// @param content The part.
        /// @param message Why it doesn't read.
        /// @return The finding.
        static Finding error(final SavedQueryContent content, final String message) {
            return new Finding(content.doc(), content.part(), Severity.ERROR, message);
        }

        /// Makes a finding of a part that reads but may mean something else.
        ///
        /// @param content The part.
        /// @param message What it may mean.
        /// @return The finding.
        static Finding warning(final SavedQueryContent content, final String message) {
            return new Finding(content.doc(), content.part(), Severity.WARNING, message);
        }
    }

    /// A fix of a part of something saved.
    ///
    /// @param doc  What it is saved in.
    /// @param part Where it is in what it is saved in, or null if it is the whole of it.
    /// @param was  What was saved, in words.
    /// @param now  What is saved after the fix, in words.
    public record Fix(DocRef doc, String part, String was, String now) {

    }

    /// What fixing everything that is saved fixed, or would fix, and what is still found.
    ///
    /// @param fixes    The fixes.
    /// @param findings What is found, after the fixes.
    /// @param complete Whether every part could be read, and saved if it was fixed, and the fields of every data
    ///                 source that a tree's terms are of could be read, so that nothing is left that a later run
    ///                 could fix.
    public record Report(List<Fix> fixes, List<Finding> findings, boolean complete) {

    }

    /// The types of the fields that the terms of a tree are of.
    ///
    /// @param types      The types, by name, or null if they aren't known.
    /// @param dataSource The data source they are of, or null if they are given or there is none.
    /// @param error      Why the fields of the data source couldn't be read, or null if they could.
    private record TreeFields(Map<String, FieldType> types, DocRef dataSource, String error) {

    }

    /// The types of the fields of a data source, by name, or why they couldn't be read.
    ///
    /// @param types The types, or none if they couldn't be read.
    /// @param error Why they couldn't be read, or null if they could.
    record DataSourceFields(Map<String, FieldType> types, String error) {

    }

    /// How bad something found is.
    public enum Severity {
        /// It doesn't read, so it fails when it is used.
        ERROR,
        /// It reads, but may mean something other than what its author meant.
        WARNING
    }

    /// A fix or check stopped before it ended, holding what was done before the stop: the fixes of the documents
    /// saved by then, if the fixes were being made.
    public static class Stopped extends TaskTerminatedException {

        private final transient Report report;

        /// @param report What was done before the stop.
        public Stopped(final Report report) {
            this.report = report;
        }

        /// @return What was done before the stop.
        public Report report() {
            return report;
        }
    }
}

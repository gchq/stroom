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
import stroom.index.shared.IndexFieldImpl;
import stroom.query.api.ExpressionItem;
import stroom.query.api.ExpressionOperator;
import stroom.query.api.ExpressionOperator.Op;
import stroom.query.api.ExpressionTerm;
import stroom.query.api.ExpressionTerm.Condition;
import stroom.query.api.TimeRange;
import stroom.query.api.datasource.AnalyzerType;
import stroom.query.api.datasource.FieldType;
import stroom.query.api.datasource.QueryField;
import stroom.query.api.datasource.QueryFieldProvider;
import stroom.query.check.SavedQueryContent;
import stroom.query.check.SavedQueryContentProvider;
import stroom.query.common.v2.ExpressionContextFactory;
import stroom.query.common.v2.IndexFieldCache;
import stroom.query.impl.StroomQLChecker.DataSourceFields;
import stroom.query.impl.StroomQLChecker.Finding;
import stroom.query.impl.StroomQLChecker.Fix;
import stroom.query.impl.StroomQLChecker.Report;
import stroom.query.impl.StroomQLChecker.Severity;
import stroom.query.language.DataSourceResolver;
import stroom.query.language.SearchRequestFactory;
import stroom.query.language.functions.ExpressionContext;
import stroom.query.shared.QueryDoc;
import stroom.security.api.SecurityContext;
import stroom.task.api.TaskTerminatedException;
import stroom.util.shared.ResultPage;

import org.junit.jupiter.api.Test;
import org.mockito.Mockito;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.Supplier;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class TestStroomQLChecker {

    private static final DocRef DOC = new DocRef("Query", "uuid-1", "My query");
    private static final DocRef DATA_SOURCE = new DocRef("Index", "index-1", "Events");
    private static final DocRef QUERY_REF = new DocRef(QueryDoc.TYPE, "query-1", "Saved query");
    private static final QueryStore QUERY_STORE = Mockito.mock(QueryStore.class);
    private static final List<QueryField> FIELDS = List.of(
            QueryField.createDate("EventTime"),
            QueryField.createText("UserId"));

    static {
        Mockito.when(QUERY_STORE.readDocument(QUERY_REF))
                .thenReturn(QueryDoc.builder().uuid("query-1").query("from Events select UserId").build());
    }

    /// A query that reads gives nothing.
    @Test
    void testQueryThatReads() {
        assertThat(check(SavedQueryContent.query(DOC, null, "from Events select UserId"))).isEmpty();
    }

    /// A query that doesn't read gives an error with the grammar's message.
    @Test
    void testQueryThatDoesNotRead() {
        final List<Finding> findings = check(SavedQueryContent.query(DOC, null, "from Events selec UserId"));
        assertThat(findings).hasSize(1);
        assertThat(findings.getFirst().severity()).isEqualTo(Severity.ERROR);
        assertThat(findings.getFirst().doc()).isEqualTo(DOC);
        assertThat(findings.getFirst().message()).isNotBlank();
    }

    /// A query with `and` and `or` and no brackets between them reads, but is warned of.
    @Test
    void testQueryWithAndOrWithoutBrackets() {
        final List<Finding> findings = check(SavedQueryContent.query(DOC, null,
                "from Events where UserId = 'a' and UserId = 'b' or UserId = 'c' select UserId"));
        assertThat(findings).extracting(Finding::severity).containsExactly(Severity.WARNING);
        assertThat(findings.getFirst().message())
                .contains("(UserId = 'a' and UserId = 'b') or UserId = 'c'");
    }

    /// A hint that is given while a query is compiled is listed as a warning, as the query still runs.
    @Test
    void testHintsOfCompilingAQuery() {
        final SearchRequestFactory searchRequestFactory = Mockito.mock(SearchRequestFactory.class);
        Mockito.when(searchRequestFactory.create(Mockito.anyString(), Mockito.any(), Mockito.any()))
                .thenAnswer(invocation -> {
                    final ExpressionContext expressionContext = invocation.getArgument(2);
                    expressionContext.getHints().add("One hint");
                    expressionContext.getHints().add("Another hint");
                    return invocation.getArgument(1);
                });
        final StroomQLChecker checker = new StroomQLChecker(Set.of(), searchRequestFactory,
                new ExpressionContextFactory(), () -> null, () -> null, QUERY_STORE,
                Mockito.mock(SecurityContext.class));
        final List<Finding> findings = new ArrayList<>();

        checker.check(SavedQueryContent.query(DOC, "query", "from Events select UserId"), new HashMap<>(), findings);

        assertThat(findings).containsExactly(
                new Finding(DOC, "query", Severity.WARNING, "One hint"),
                new Finding(DOC, "query", Severity.WARNING, "Another hint"));
    }

    /// A blank query is not checked.
    @Test
    void testBlankQuery() {
        assertThat(check(SavedQueryContent.query(DOC, null, "  "))).isEmpty();
    }

    /// A column expression that doesn't read gives an error that says where it is.
    @Test
    void testExpressionThatDoesNotRead() {
        final List<Finding> findings = check(SavedQueryContent.expression(DOC, "column 'Count'", "count(("));
        assertThat(findings).hasSize(1);
        assertThat(findings.getFirst().severity()).isEqualTo(Severity.ERROR);
        assertThat(findings.getFirst().part()).isEqualTo("column 'Count'");
    }

    /// A column expression that reads gives nothing, unless it mixes `and` and `or`.
    @Test
    void testExpressions() {
        assertThat(check(SavedQueryContent.expression(DOC, null, "concat(${UserId}, 'x')"))).isEmpty();
        assertThat(check(SavedQueryContent.expression(DOC, null, "if(1 = 1 and 2 = 2 or 3 = 3, 'a', 'b')")))
                .extracting(Finding::severity)
                .containsExactly(Severity.WARNING);
    }

    /// A column expression is compiled with the types that its data source declares for its fields, so one that uses
    /// a text field as a number is an error, and without a data source its fields aren't checked.
    @Test
    void testExpressionOfTypedFields() {
        final List<Finding> findings = check(SavedQueryContent.expression(DOC, "column 'Twice'", "${UserId} * 2",
                DATA_SOURCE));
        assertThat(findings).extracting(Finding::severity).containsExactly(Severity.ERROR);
        assertThat(findings.getFirst().message()).contains("but is given a string");
        assertThat(check(SavedQueryContent.expression(DOC, null, "${UserId} * 2"))).isEmpty();
        assertThat(check(SavedQueryContent.expression(DOC, null, "toLong(${UserId}) * 2", DATA_SOURCE))).isEmpty();
        assertThat(check(SavedQueryContent.expression(DOC, null, "getYear(${EventTime})", DATA_SOURCE))).isEmpty();
    }

    /// The columns of a query are compiled with the types that its data source declares for its fields.
    @Test
    void testQueryOfTypedFields() {
        final List<Finding> findings = check(SavedQueryContent.query(DOC, null,
                "from Events eval Twice = UserId * 2 select Twice"));
        assertThat(findings).extracting(Finding::severity).containsExactly(Severity.ERROR);
        assertThat(findings.getFirst().message()).contains("Twice").contains("but is given a string");
        assertThat(check(SavedQueryContent.query(DOC, null,
                "from Events eval Year = getYear(EventTime) select Year"))).isEmpty();
    }

    /// Every refused column of a query is listed, and its warnings are kept.
    @Test
    void testQueryWithTwoRefusedColumns() {
        final List<Finding> findings = check(SavedQueryContent.query(DOC, null,
                "from Events where UserId = 'a' and UserId = 'b' or UserId = 'c' "
                + "eval Twice = UserId * 2 eval Year = getYear(UserId) select Twice, Year"));
        assertThat(findings).extracting(Finding::severity)
                .containsExactly(Severity.ERROR, Severity.ERROR, Severity.WARNING);
        assertThat(findings.get(0).message()).contains("Twice");
        assertThat(findings.get(1).message()).contains("Year");
    }

    /// A date term that doesn't read gives an error, and one that does gives nothing.
    @Test
    void testDateTerms() {
        assertThat(check(tree(term("EventTime", Condition.GREATER_THAN, "day() - 1d")))).isEmpty();
        assertThat(check(tree(term("EventTime", Condition.GREATER_THAN, "2024-01-01T00:00:00Z")))).isEmpty();

        final List<Finding> findings = check(tree(term("EventTime", Condition.GREATER_THAN, "yesterday")));
        assertThat(findings).hasSize(1);
        assertThat(findings.getFirst().severity()).isEqualTo(Severity.ERROR);
        assertThat(findings.getFirst().message()).contains("'yesterday'").contains("EventTime");
    }

    /// A quoted datetime in a date term is refused by the reader, so is an error.
    @Test
    void testQuotedDateTerm() {
        final List<Finding> findings = check(tree(term("EventTime", Condition.EQUALS, "'2024-01-01T00:00:00Z'")));
        assertThat(findings).extracting(Finding::severity).containsExactly(Severity.ERROR);
        assertThat(findings.getFirst().message()).contains("take the quotes off, as 2024-01-01T00:00:00Z");

        // Double quotes too, in a time range.
        assertThat(check(SavedQueryContent.timeRange(DOC, null, new TimeRange(null, "\"day()\"", null))))
                .extracting(Finding::message)
                .singleElement()
                .asString()
                .contains("take the quotes off, as day()");

        // Quoted text that doesn't read without its quotes either says why it doesn't read.
        assertThat(check(tree(term("EventTime", Condition.EQUALS, "'yesterday'"))))
                .extracting(Finding::message)
                .singleElement()
                .asString()
                .doesNotContain("quotes off");
    }

    /// Each value of a between or in term is read on its own.
    @Test
    void testBetweenAndIn() {
        assertThat(check(tree(term("EventTime", Condition.BETWEEN, "day() - 1d, day()")))).isEmpty();
        assertThat(check(tree(term("EventTime", Condition.BETWEEN, "day(), never"))))
                .extracting(Finding::message)
                .singleElement()
                .asString()
                .contains("'never'");
        assertThat(check(tree(term("EventTime", Condition.IN, "bad1, bad2")))).hasSize(2);
    }

    /// Terms of fields that aren't dates, disabled terms, terms with a parameter and literals aren't read as dates.
    @Test
    void testTermsNotRead() {
        assertThat(check(tree(term("UserId", Condition.EQUALS, "12345")))).isEmpty();
        assertThat(check(tree(ExpressionTerm.builder()
                .field("EventTime")
                .condition(Condition.EQUALS)
                .value("yesterday")
                .enabled(false)
                .build()))).isEmpty();
        assertThat(check(tree(term("EventTime", Condition.EQUALS, "${from}")))).isEmpty();
        assertThat(check(tree(term("EventTime", Condition.IS_NULL, "yesterday")))).isEmpty();
        assertThat(check(tree(ExpressionTerm.builder()
                .field("EventTime")
                .condition(Condition.EQUALS)
                .literal("2024-01-01T00:00:00Z")
                .build()))).isEmpty();
    }

    /// The terms of a disabled operator aren't read.
    @Test
    void testDisabledOperator() {
        final ExpressionOperator operator = ExpressionOperator.builder()
                .enabled(false)
                .addTerm(term("EventTime", Condition.EQUALS, "yesterday"))
                .build();
        assertThat(check(SavedQueryContent.tree(DOC, null, operator, FIELDS))).isEmpty();
    }

    /// The fields of a data source are looked up once, and give the types of its terms.
    @Test
    void testDataSourceFields() {
        final AtomicInteger lookups = new AtomicInteger();
        final StroomQLChecker checker = checker(Set.of(), criteria -> {
            lookups.incrementAndGet();
            return ResultPage.createUnboundedList(FIELDS);
        });
        final ExpressionOperator operator = ExpressionOperator.builder()
                .addTerm(term("EventTime", Condition.EQUALS, "yesterday"))
                .build();
        final List<Finding> findings = new ArrayList<>();
        final Map<DocRef, StroomQLChecker.DataSourceFields> cache = new HashMap<>();
        checker.check(SavedQueryContent.tree(DOC, null, operator, DATA_SOURCE), cache, findings);
        checker.check(SavedQueryContent.tree(DOC, null, operator, DATA_SOURCE), cache, findings);
        assertThat(findings).hasSize(2);
        assertThat(lookups).hasValue(1);
    }

    /// If the fields of a data source can't be read, a warning says the date terms weren't checked.
    @Test
    void testDataSourceFieldsNotRead() {
        final AtomicInteger lookups = new AtomicInteger();
        final StroomQLChecker checker = checker(Set.of(), criteria -> {
            lookups.incrementAndGet();
            throw new RuntimeException("No such index");
        });
        final List<Finding> findings = new ArrayList<>();
        final Map<DocRef, StroomQLChecker.DataSourceFields> cache = new HashMap<>();
        final SavedQueryContent content = SavedQueryContent.tree(DOC, null, ExpressionOperator.builder()
                .addTerm(term("EventTime", Condition.EQUALS, "yesterday"))
                .build(), DATA_SOURCE);
        checker.check(content, cache, findings);
        checker.check(content, cache, findings);
        assertThat(findings).extracting(Finding::severity).containsExactly(Severity.WARNING, Severity.WARNING);
        assertThat(findings.getFirst().message()).contains("No such index");
        // A lookup that fails isn't tried again.
        assertThat(lookups).hasValue(1);
    }

    /// The value of a term of a date field with a condition that reads it as text, as contains or matches regex, is
    /// not read as a date.
    @Test
    void testTextConditionsOfDateFields() {
        assertThat(check(tree(term("EventTime", Condition.CONTAINS, "2024")))).isEmpty();
        assertThat(check(tree(term("EventTime", Condition.MATCHES_REGEX, "^2024")))).isEmpty();
        assertThat(check(tree(term("EventTime", Condition.STARTS_WITH, "2024-")))).isEmpty();
        assertThat(check(tree(term("EventTime", Condition.NOT_EQUALS, "yesterday")))).hasSize(1);
        assertThat(check(tree(term("EventTime", Condition.LESS_THAN_OR_EQUAL_TO, "yesterday")))).hasSize(1);
    }

    /// A query that uses param() is read only by the grammar, as its values are given when it is run.
    @Test
    void testQueryWithParam() {
        assertThat(check(SavedQueryContent.query(DOC, null, "from param('DS') select UserId"))).isEmpty();
        assertThat(check(SavedQueryContent.query(DOC, null,
                "from Events where UserId = param('user') select UserId"))).isEmpty();
        // It must still read by the grammar.
        assertThat(check(SavedQueryContent.query(DOC, null, "from param('DS') selec UserId")))
                .extracting(Finding::severity)
                .containsExactly(Severity.ERROR);
        // And its and/or warnings are still given.
        assertThat(check(SavedQueryContent.query(DOC, null,
                "from Events where UserId = param('a') and UserId = 'b' or UserId = 'c' select UserId")))
                .extracting(Finding::severity)
                .containsExactly(Severity.WARNING);
    }

    /// Something that couldn't be read is listed as an error.
    @Test
    void testUnreadable() {
        assertThat(check(SavedQueryContent.unreadable(DOC, "Broken JSON")))
                .singleElement()
                .satisfies(finding -> {
                    assertThat(finding.severity()).isEqualTo(Severity.ERROR);
                    assertThat(finding.doc()).isEqualTo(DOC);
                    assertThat(finding.message()).contains("Broken JSON");
                });
    }

    /// A between term needs two dates, the first before the second, as a search refuses it otherwise.
    @Test
    void testBetweenNeedsTwoDatesInOrder() {
        assertThat(check(tree(term("EventTime", Condition.BETWEEN, "day()"))))
                .extracting(Finding::message)
                .singleElement()
                .asString()
                .contains("needs two dates");
        assertThat(check(tree(term("EventTime", Condition.BETWEEN, "now(), day() - 1d"))))
                .extracting(Finding::message)
                .singleElement()
                .asString()
                .contains("isn't before its second");
        assertThat(check(tree(term("EventTime", Condition.BETWEEN, "2024-01-01T00:00:00Z, 2024-01-01T00:00:00Z"))))
                .hasSize(1);
        // A value that doesn't read is said once, not again as out of order.
        assertThat(check(tree(term("EventTime", Condition.BETWEEN, "never, day()")))).hasSize(1);
        assertThat(check(tree(term("EventTime", Condition.BETWEEN, "${from}, ${to}")))).isEmpty();
    }

    /// A date term of a tree is compared in milliseconds, so a part of one is refused, but an end of a time range
    /// is read to the millisecond.
    @Test
    void testPartOfAMillisecond() {
        assertThat(check(tree(term("EventTime", Condition.GREATER_THAN, "2024-01-01T00:00:00.0000001Z"))))
                .extracting(Finding::message)
                .singleElement()
                .asString()
                .contains("part of a millisecond");
        assertThat(check(tree(term("EventTime", Condition.GREATER_THAN, "2024-01-01T00:00:00.001Z")))).isEmpty();
        assertThat(check(SavedQueryContent.timeRange(DOC, null,
                new TimeRange(null, "2024-01-01T00:00:00.0000001Z", null)))).isEmpty();
    }

    /// The terms of a tree of a query, as an embedded query's selection handlers are, are of the query's data
    /// source, of a query that is given or of a query document.
    @Test
    void testTreeOfQuery() {
        final ExpressionOperator operator = ExpressionOperator.builder()
                .addTerm(term("EventTime", Condition.EQUALS, "yesterday"))
                .build();
        final List<DocRef> lookedUp = new ArrayList<>();
        final StroomQLChecker checker = checker(Set.of(), criteria -> {
            lookedUp.add(criteria.getDataSourceRef());
            return ResultPage.createUnboundedList(FIELDS);
        });

        final List<Finding> findings = new ArrayList<>();
        checker.check(SavedQueryContent.treeOfQuery(DOC, "h", operator, "from Events select UserId", null),
                new HashMap<>(), findings);
        checker.check(SavedQueryContent.treeOfQuery(DOC, "h", operator, null, QUERY_REF),
                new HashMap<>(), findings);
        assertThat(findings).extracting(Finding::severity).containsExactly(Severity.ERROR, Severity.ERROR);
        assertThat(lookedUp).extracting(DocRef::getName).containsExactly("Events", "Events");

        // A query that uses param(), or doesn't read, or a query document that can't be read, gives no data
        // source, so no term can be told to be a date term.
        final List<Finding> none = new ArrayList<>();
        checker.check(SavedQueryContent.treeOfQuery(DOC, "h", operator, "from param('DS') select UserId", null),
                new HashMap<>(), none);
        checker.check(SavedQueryContent.treeOfQuery(DOC, "h", operator, "from Events selec UserId", null),
                new HashMap<>(), none);
        checker.check(SavedQueryContent.treeOfQuery(DOC, "h", operator, null,
                new DocRef(QueryDoc.TYPE, "missing", "Missing")), new HashMap<>(), none);
        assertThat(none).isEmpty();
    }

    /// Quotes with nothing in them aren't told to be taken off.
    @Test
    void testEmptyQuotes() {
        assertThat(check(SavedQueryContent.timeRange(DOC, null, new TimeRange(null, "''", null))))
                .extracting(Finding::message)
                .singleElement()
                .asString()
                .doesNotContain("quotes off");
    }

    /// A tree with no data source and no fields can't be told to have date terms, so gives nothing.
    @Test
    void testTreeWithNoFields() {
        assertThat(check(SavedQueryContent.tree(DOC, null, ExpressionOperator.builder()
                .addTerm(term("EventTime", Condition.EQUALS, "yesterday"))
                .build(), (DocRef) null))).isEmpty();
    }

    /// Each end of a time range is read as a date term; blank ends are left out.
    @Test
    void testTimeRange() {
        assertThat(check(SavedQueryContent.timeRange(DOC, "time range",
                new TimeRange(null, "day() - 1w", null)))).isEmpty();
        final List<Finding> findings = check(SavedQueryContent.timeRange(DOC, "time range",
                new TimeRange(null, "last week", "now()")));
        assertThat(findings).hasSize(1);
        assertThat(findings.getFirst().message()).contains("'last week'");
    }

    /// Every provider is read, one that fails is listed as an error, and the findings are sorted by document.
    @Test
    void testCheckAll() {
        final SavedQueryContentProvider good = rewriter -> {
            rewriter.apply(SavedQueryContent.query(new DocRef("Query", "2", "Zeta"), null, "from x selec y"));
            rewriter.apply(SavedQueryContent.query(new DocRef("Query", "3", "Alpha"), null, "from x selec y"));
        };
        final SavedQueryContentProvider bad = rewriter -> {
            throw new RuntimeException("Broken store");
        };
        final List<Finding> findings = checker(Set.of(good, bad), criteria -> ResultPage.empty()).check();
        assertThat(findings).hasSize(3);
        assertThat(findings.getFirst().doc()).isNull();
        assertThat(findings.getFirst().message()).contains("Broken store");
        assertThat(findings.get(1).doc().getName()).isEqualTo("Alpha");
        assertThat(findings.get(2).doc().getName()).isEqualTo("Zeta");
    }

    /// A date term in quotes that reads without them has them taken off, one of between or in on its own, and the
    /// rest of the tree is kept as it was. What doesn't read without quotes, a term that is disabled and a term with
    /// a parameter are left as they are, and what doesn't read is still found.
    @Test
    void testFixQuotedDateTerms() {
        final ExpressionTerm disabled = term("EventTime", Condition.EQUALS, "'2024-01-01T00:00:00Z'").copy()
                .enabled(false)
                .build();
        final ExpressionTerm param = term("EventTime", Condition.EQUALS, "'${from}'");
        final ExpressionTerm text = term("UserId", Condition.EQUALS, "'2024-01-01T00:00:00Z'");
        final ExpressionOperator tree = ExpressionOperator.builder()
                .addTerm(term("EventTime", Condition.EQUALS, "'2024-01-01T00:00:00Z'"))
                .addOperator(ExpressionOperator.builder()
                        .op(Op.OR)
                        .addTerm(term("EventTime", Condition.BETWEEN, "\"day() - 1d\",day()"))
                        .addTerm(term("EventTime", Condition.EQUALS, "'yesterday'"))
                        .build())
                .addTerm(disabled)
                .addTerm(param)
                .addTerm(text)
                .build();
        final List<Fix> fixes = new ArrayList<>();
        final List<Finding> findings = new ArrayList<>();
        final StroomQLChecker checker = checker(Set.of(), criteria -> ResultPage.createUnboundedList(FIELDS));
        final Map<DocRef, DataSourceFields> fieldsOfDataSources = new HashMap<>();

        final SavedQueryContent fixed = checker.fixed(SavedQueryContent.tree(DOC, "filter", tree, FIELDS),
                fieldsOfDataSources, fixes);
        checker.check(fixed, fieldsOfDataSources, findings);

        // Once the quotes are off, 9c's typing makes the terms that read typed.
        assertThat(fixed.tree()).isEqualTo(ExpressionOperator.builder()
                .addTerm(term("EventTime", Condition.EQUALS, null).copy().literal("2024-01-01T00:00:00Z").build())
                .addOperator(ExpressionOperator.builder()
                        .op(Op.OR)
                        .addTerm(term("EventTime", Condition.BETWEEN, null).copy()
                                .literal("(day() - 1d, day())")
                                .build())
                        .addTerm(term("EventTime", Condition.EQUALS, "'yesterday'"))
                        .build())
                .addTerm(disabled)
                .addTerm(param)
                .addTerm(text)
                .build());
        assertThat(fixes).containsExactly(
                new Fix(DOC, "filter", "EventTime = '2024-01-01T00:00:00Z'", "EventTime = 2024-01-01T00:00:00Z"),
                new Fix(DOC, "filter", "EventTime between \"day() - 1d\",day()",
                        "EventTime between day() - 1d, day()"),
                new Fix(DOC, "filter", "EventTime = 2024-01-01T00:00:00Z",
                        "EventTime = 2024-01-01T00:00:00Z (typed)"),
                new Fix(DOC, "filter", "EventTime between day() - 1d, day()",
                        "EventTime between (day() - 1d, day()) (typed)"));
        assertThat(findings).extracting(Finding::message).singleElement().asString().contains("'yesterday'");
    }

    /// A tree with nothing to fix, or whose fields aren't known, is given back as it was.
    @Test
    void testFixNothing() {
        final StroomQLChecker checker = checker(Set.of(), criteria -> ResultPage.createUnboundedList(FIELDS));
        final List<Fix> fixes = new ArrayList<>();
        final SavedQueryContent content = tree(term("EventTime", Condition.EQUALS, "${from}"));
        assertThat(checker.fixed(content, new HashMap<>(), fixes)).isSameAs(content);
        final SavedQueryContent noFields = SavedQueryContent.tree(DOC, null, ExpressionOperator.builder()
                .addTerm(term("EventTime", Condition.EQUALS, "'day()'"))
                .build(), (DocRef) null);
        assertThat(checker.fixed(noFields, new HashMap<>(), fixes)).isSameAs(noFields);
        final SavedQueryContent query = SavedQueryContent.query(DOC, null, "from Events select UserId");
        assertThat(checker.fixed(query, new HashMap<>(), fixes)).isSameAs(query);
        assertThat(fixes).isEmpty();
    }

    /// An end of a time range in quotes that reads without them has them taken off.
    @Test
    void testFixTimeRange() {
        final StroomQLChecker checker = checker(Set.of(), criteria -> ResultPage.empty());
        final List<Fix> fixes = new ArrayList<>();

        final SavedQueryContent fixed = checker.fixed(SavedQueryContent.timeRange(DOC, "time range",
                new TimeRange("Range", "'day() - 1w'", "now()")), new HashMap<>(), fixes);

        assertThat(fixed.timeRange()).isEqualTo(new TimeRange("Range", "day() - 1w", "now()"));
        assertThat(fixes).containsExactly(new Fix(DOC, "time range", "from 'day() - 1w'", "from day() - 1w"));
    }

    /// The old terms of a tree are typed where the typed term finds the same rows, and those that are left, as a
    /// `!=` and `=` on an analysed field of the index, are listed with why.
    @Test
    void testFixTypesOldTerms() {
        final ExpressionOperator tree = ExpressionOperator.builder()
                .addTerm(ExpressionTerm.equals("Count", "10"))
                .addTerm(ExpressionTerm.equals("Message", "failed login"))
                .addTerm(ExpressionTerm.builder().field("Count").condition(Condition.NOT_EQUALS).value("5").build())
                .build();
        final List<SavedQueryContent> given = new ArrayList<>();
        final SavedQueryContentProvider provider = rewriter ->
                given.add(rewriter.apply(SavedQueryContent.tree(DOC, "expression", tree, DATA_SOURCE)));
        final StroomQLChecker checker = checker(Set.of(provider),
                criteria -> ResultPage.createUnboundedList(List.of(
                        QueryField.createLong("Count"),
                        QueryField.createText("Message"))),
                (docRef, fieldName) -> DATA_SOURCE.equals(docRef) && "Message".equals(fieldName)
                        ? IndexFieldImpl.builder()
                                .fldName("Message")
                                .fldType(FieldType.TEXT)
                                .analyzerType(AnalyzerType.STANDARD)
                                .build()
                        : null);

        final Report report = checker.fix(true);

        assertThat(report.fixes()).extracting(Fix::now).containsExactly("Count = 10 (typed)");
        final List<ExpressionItem> children = given.getFirst().tree().getChildren();
        assertThat(((ExpressionTerm) children.get(0)).getLiteral()).isEqualTo("10");
        assertThat(((ExpressionTerm) children.get(1)).hasLiteral()).isFalse();
        assertThat(((ExpressionTerm) children.get(2)).hasLiteral()).isFalse();
        assertThat(report.findings()).extracting(Finding::severity).containsOnly(Severity.WARNING);
        assertThat(report.findings()).extracting(Finding::message).satisfiesExactly(
                message -> assertThat(message).startsWith("'Message = failed login' is left").contains("use has"),
                message -> assertThat(message).startsWith("'Count != 5' is left"));
        assertThat(report.complete()).isTrue();
    }

    /// A query and an expression have their text fixed, and are found to be right as fixed.
    @Test
    void testFixText() {
        final SavedQueryContent query = SavedQueryContent.query(DOC, null,
                "from Events where UserId = 'a' and UserId = 'b' or UserId = 'c' "
                + "eval Hour = floorTime(EventTime, 'PT1H') select Hour");
        final SavedQueryContent expression = SavedQueryContent.expression(DOC, "column 'Missing'",
                "if(${UserId} = null(), 'none', ${UserId})");
        final List<SavedQueryContent> given = new ArrayList<>();
        final SavedQueryContentProvider provider = rewriter -> {
            given.add(rewriter.apply(query));
            given.add(rewriter.apply(expression));
        };

        final Report report = checker(Set.of(provider), criteria -> ResultPage.empty()).fix(true);

        assertThat(given).extracting(SavedQueryContent::text).containsExactly(
                "from Events where (UserId = 'a' and UserId = 'b') or UserId = 'c' "
                + "eval Hour = floorTime(EventTime, toDuration('PT1H')) select Hour",
                "if(${UserId} is null, 'none', ${UserId})");
        assertThat(report.fixes()).extracting(Fix::now).containsExactly(
                "(UserId = 'a' and UserId = 'b') or UserId = 'c'",
                "floorTime(EventTime, toDuration('PT1H'))",
                "${UserId} is null");
        assertThat(report.findings()).isEmpty();
        assertThat(report.complete()).isTrue();
    }

    /// Fixes are listed, and the parts given back fixed, only when they are to be saved. What is found is of the
    /// parts as fixed.
    @Test
    void testFixSavesOnlyWhenAsked() {
        final SavedQueryContent quoted = SavedQueryContent.timeRange(DOC, null, new TimeRange(null, "'day()'", null));
        final List<SavedQueryContent> given = new ArrayList<>();
        final SavedQueryContentProvider provider = rewriter -> given.add(rewriter.apply(quoted));
        final StroomQLChecker checker = checker(Set.of(provider), criteria -> ResultPage.empty());

        final Report listed = checker.fix(false);
        assertThat(listed.fixes()).containsExactly(new Fix(DOC, null, "from 'day()'", "from day()"));
        assertThat(listed.findings()).isEmpty();
        assertThat(given.getLast()).isSameAs(quoted);

        final Report made = checker.fix(true);
        assertThat(made.fixes()).isEqualTo(listed.fixes());
        assertThat(given.getLast().timeRange().getFrom()).isEqualTo("day()");
    }

    /// The fixes of something that can't be saved aren't listed as made, what is found in it is of it as it is
    /// saved, and it is listed as an error, so the fixes aren't complete.
    @Test
    void testFixUnsaved() {
        final DocRef other = new DocRef("Query", "uuid-2", "Other");
        final SavedQueryContentProvider provider = rewriter -> {
            rewriter.apply(SavedQueryContent.timeRange(other, null, new TimeRange(null, "'day()'", null)));
            rewriter.apply(SavedQueryContent.timeRange(DOC, null, new TimeRange(null, "'day()'", null)));
            rewriter.apply(SavedQueryContent.unsaved(DOC, "Changed by someone else"));
        };

        final Report report = checker(Set.of(provider), criteria -> ResultPage.empty()).fix(true);

        assertThat(report.fixes()).extracting(Fix::doc).containsExactly(other);
        assertThat(report.findings()).allSatisfy(finding -> {
            assertThat(finding.doc()).isEqualTo(DOC);
            assertThat(finding.severity()).isEqualTo(Severity.ERROR);
        });
        assertThat(report.findings()).extracting(Finding::message).satisfiesExactlyInAnyOrder(
                message -> assertThat(message).contains("take the quotes off, as day()"),
                message -> assertThat(message).contains("couldn't be saved").contains("Changed by someone else"));
        assertThat(report.complete()).isFalse();
    }

    /// The fixes are complete when everything could be read, saved and fixed, and not when a part couldn't be read,
    /// a provider failed, or the fields of a tree's data source couldn't be read.
    @Test
    void testFixComplete() {
        final SavedQueryContent quoted = SavedQueryContent.timeRange(DOC, null, new TimeRange(null, "'day()'", null));
        assertThat(checker(Set.of(rewriter -> rewriter.apply(quoted)), criteria -> ResultPage.empty()).fix(true)
                .complete()).isTrue();

        assertThat(checker(Set.of(rewriter -> rewriter.apply(SavedQueryContent.unreadable(DOC, "Bad JSON"))),
                criteria -> ResultPage.empty()).fix(true).complete()).isFalse();

        assertThat(checker(Set.of(rewriter -> {
            throw new IllegalStateException("Broken store");
        }), criteria -> ResultPage.empty()).fix(true).complete()).isFalse();

        final SavedQueryContent treeOfUnreadableSource = SavedQueryContent.tree(DOC, null,
                ExpressionOperator.builder().addTerm(term("EventTime", Condition.EQUALS, "'day()'")).build(),
                DATA_SOURCE);
        assertThat(checker(Set.of(rewriter -> rewriter.apply(treeOfUnreadableSource)), criteria -> {
            throw new IllegalStateException("Elasticsearch can't be reached");
        }).fix(true).complete()).isFalse();
    }

    /// Only the documents the filter accepts are checked, fixed and saved; the parts of the others are given back
    /// as they are and nothing is found in them.
    @Test
    void testFixOnlyChosenDocuments() {
        final DocRef other = new DocRef("Query", "uuid-2", "Other");
        final SavedQueryContent chosen = SavedQueryContent.timeRange(DOC, null, new TimeRange(null, "'day()'", null));
        final SavedQueryContent notChosen = SavedQueryContent.timeRange(other, null,
                new TimeRange(null, "'day()'", null));
        final List<SavedQueryContent> given = new ArrayList<>();
        final SavedQueryContentProvider provider = rewriter -> {
            given.add(rewriter.apply(chosen));
            given.add(rewriter.apply(notChosen));
        };

        final Report report = checker(Set.of(provider), criteria -> ResultPage.empty())
                .fix(true, DOC::equals, info -> {
                });

        assertThat(report.fixes()).extracting(Fix::doc).containsExactly(DOC);
        assertThat(given.getFirst().timeRange().getFrom()).isEqualTo("day()");
        assertThat(given.getLast()).isSameAs(notChosen);
        assertThat(report.complete()).isTrue();
    }

    /// Progress is told once for each document reached, with how many parts have been read, chosen or not, so
    /// that a fix of a few documents still shows it is running, and can be stopped, while it reads the rest.
    @Test
    void testFixTellsProgress() {
        final DocRef other = new DocRef("Query", "uuid-2", "Other");
        final DocRef third = new DocRef("Dashboard", "uuid-3", "Third");
        final SavedQueryContentProvider provider = rewriter -> {
            rewriter.apply(SavedQueryContent.timeRange(DOC, "first", new TimeRange(null, null, null)));
            rewriter.apply(SavedQueryContent.timeRange(DOC, "second", new TimeRange(null, null, null)));
            rewriter.apply(SavedQueryContent.timeRange(other, null, new TimeRange(null, null, null)));
            rewriter.apply(SavedQueryContent.timeRange(third, null, new TimeRange(null, null, null)));
        };
        final List<String> progress = new ArrayList<>();

        checker(Set.of(provider), criteria -> ResultPage.empty())
                .fix(false, docRef -> !other.equals(docRef), progress::add);

        assertThat(progress).containsExactly(
                "Reading Query 'My query', 1 parts read so far",
                "Reading Query 'Other', 3 parts read so far",
                "Reading Dashboard 'Third', 4 parts read so far");
    }

    /// A stop reached once a document has been saved ends the fix with the fixes of the documents saved, even
    /// though the provider catches what reading the next document throws, as providers that save each document
    /// as they go do.
    @Test
    void testFixStoppedAfterSaving() {
        final DocRef other = new DocRef("Query", "uuid-2", "Other");
        final List<DocRef> saved = new ArrayList<>();
        final SavedQueryContentProvider provider = rewriter -> SavedQueryContentProvider.rewriteDocs(
                List.of(DOC, other),
                docRef -> new TimeRange(null, "'day()'", null),
                (docRef, range, parts) -> {
                    final SavedQueryContent now = parts.apply(SavedQueryContent.timeRange(docRef, null, range));
                    return now.timeRange();
                },
                range -> saved.add(DOC),
                rewriter);
        final List<String> progress = new ArrayList<>();

        assertThatThrownBy(() -> checker(Set.of(provider), criteria -> ResultPage.empty())
                .fix(true, docRef -> true, info -> {
                    progress.add(info);
                    if (progress.size() == 2) {
                        throw new TaskTerminatedException();
                    }
                }))
                .isInstanceOfSatisfying(StroomQLChecker.Stopped.class, stopped -> {
                    assertThat(stopped.report().fixes()).extracting(Fix::doc).containsExactly(DOC);
                    assertThat(stopped.report().complete()).isFalse();
                });
        assertThat(saved).containsExactly(DOC);
    }

    /// A stop asked for by the progress ends the fix, rather than being listed as a provider that failed.
    @Test
    void testFixStopped() {
        final SavedQueryContentProvider provider = rewriter ->
                rewriter.apply(SavedQueryContent.timeRange(DOC, null, new TimeRange(null, "'day()'", null)));
        final StroomQLChecker checker = checker(Set.of(provider), criteria -> ResultPage.empty());

        assertThatThrownBy(() -> checker.fix(true, docRef -> true, info -> {
            throw new TaskTerminatedException();
        })).isInstanceOf(TaskTerminatedException.class);
    }

    private static ExpressionTerm term(final String field, final Condition condition, final String value) {
        return ExpressionTerm.builder().field(field).condition(condition).value(value).build();
    }

    private static SavedQueryContent tree(final ExpressionTerm term) {
        return SavedQueryContent.tree(DOC, null, ExpressionOperator.builder().addTerm(term).build(), FIELDS);
    }

    private static List<Finding> check(final SavedQueryContent content) {
        final List<Finding> findings = new ArrayList<>();
        checker(Set.of(), criteria -> ResultPage.createUnboundedList(FIELDS))
                .check(content, new HashMap<>(), findings);
        return findings;
    }

    private static StroomQLChecker checker(final Set<SavedQueryContentProvider> providers,
                                           final QueryFieldProvider queryFieldProvider) {
        return checker(providers, queryFieldProvider, (docRef, fieldName) -> null);
    }

    @SuppressWarnings("unchecked")
    private static StroomQLChecker checker(final Set<SavedQueryContentProvider> providers,
                                           final QueryFieldProvider queryFieldProvider,
                                           final IndexFieldCache indexFieldCache) {
        final SecurityContext securityContext = Mockito.mock(SecurityContext.class);
        Mockito.when(securityContext.asProcessingUserResult(Mockito.any()))
                .thenAnswer(invocation -> ((Supplier<Object>) invocation.getArgument(0)).get());
        Mockito.when(securityContext.useAsReadResult(Mockito.any()))
                .thenAnswer(invocation -> ((Supplier<Object>) invocation.getArgument(0)).get());
        final DataSourceResolver dataSourceResolver = Mockito.mock(DataSourceResolver.class);
        Mockito.when(dataSourceResolver.resolveDataSourceRef(Mockito.anyString()))
                .thenAnswer(invocation -> new DocRef("Index", invocation.getArgument(0), invocation.getArgument(0)));
        final SearchRequestFactory searchRequestFactory = new SearchRequestFactory(
                (keywordGroup, parentTableSettings) -> null,
                dataSourceResolver,
                () -> queryFieldProvider,
                securityContext);
        return new StroomQLChecker(providers, searchRequestFactory, new ExpressionContextFactory(),
                () -> queryFieldProvider, () -> indexFieldCache, QUERY_STORE, securityContext);
    }
}

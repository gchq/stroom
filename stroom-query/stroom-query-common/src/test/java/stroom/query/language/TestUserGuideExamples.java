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

package stroom.query.language;

import stroom.docref.DocRef;
import stroom.query.api.DateTimeSettings;
import stroom.query.api.Query;
import stroom.query.api.QueryKey;
import stroom.query.api.ResultRequest;
import stroom.query.api.SearchRequest;
import stroom.query.api.UserTimeZone;
import stroom.query.api.datasource.QueryField;
import stroom.query.language.cases.CaseTable;
import stroom.query.language.functions.ExpressionContext;
import stroom.security.mock.MockSecurityContext;
import stroom.util.shared.ResultPage;

import org.junit.jupiter.api.DynamicTest;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.TestFactory;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import java.util.stream.Stream;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/// Runs each example of StroomQL in the user's guide, `stroom-query-common/docs/stroom_ql.md`, so that the guide
/// never shows what Stroom doesn't take.
///
/// An example is a block of the guide that is fenced as `stroomql`. It is compiled as a search compiles it. An
/// example that is not a whole query is made one: `from Events` is put before one that doesn't start with `from`,
/// `select UserId` is put after one that has no `select`, or before its `show`, and one that reads a window and
/// has no `window` is given one. A block that shows several ways of writing one clause, as three `sort by` lines, is
/// an example for each line.
///
/// The guide is written for the language as it will be when the plan of
/// `stroom-query-language/docs/types-and-comparisons-plan.md` is done, so an example of a rule that is not built
/// yet doesn't compile. Each of those is listed in [#NOT_DUE], by a piece of its text, with the stage that builds
/// its rule. An example that is listed must not compile, and one that isn't must, so the list is taken down as the
/// stages are built. By the last stage it holds only examples of rules of the follow-up issue.
class TestUserGuideExamples {

    private static final String GUIDE = "docs/stroom_ql.md";
    private static final String FENCE = "```";
    private static final String STROOM_QL = "stroomql";
    private static final String TRIPLE_QUOTE = "\"\"\"";
    // The clauses that a query has once. A block with one of them on several lines shows several ways of writing it.
    private static final Set<String> SINGLE_CLAUSES = Set.of(
            "from", "where", "filter", "window", "group", "having", "sort", "select", "limit", "show");
    // The functions that read the windows of a query.
    private static final Set<String> READS_A_WINDOW = Set.of("lag(", "lead(", "windowStart()", "windowEnd()");
    // The stage of an example whose rule is left to the follow-up issue.
    private static final int FOLLOW_UP = Integer.MAX_VALUE;

    // The examples that don't compile yet: a piece of the text of each, the stage of the plan that builds its rule,
    // the rule, and a part of the message that the example is refused with today.
    private static final List<NotDue> NOT_DUE = List.of(
            new NotDue("window EventTime by P1D", 12, "A window whose size is a period",
                    "Expected the size of the window as a duration"),
            new NotDue("date('2024-07-01')", 12, "date() and datetime()", "Unknown function 'date'"),
            new NotDue("startOfDay()", 15, "startOfDay()", "Unknown function 'startOfDay'"),
            new NotDue("floorClock(", 15, "floorClock()", "Unknown function 'floorClock'"),
            new NotDue("formatDuration(Elapsed, '{h} hours, {m} minutes')", 16, "Patterns with placeholders",
                    "has a letter 'o' that is not a unit"),
            new NotDue("parseDatetime(", 16, "parseDatetime() with a pattern and a reference",
                    "Unknown function 'parseDatetime'"),
            new NotDue("having count() > 5\nsort by UserId ignoring case", FOLLOW_UP, "sort by after having",
                    "Unexpected token SORT after HAVING"),
            new NotDue("FirstName, count\nlimit 10", FOLLOW_UP, "limit after select",
                    "Unexpected token LIMIT after SELECT"),
            new NotDue("'admin' in Groups", FOLLOW_UP, "A value in a list that is a field",
                    "'admin' is text, as quotes only make a name"),
            new NotDue("percentile(", FOLLOW_UP, "percentile()", "Unknown function 'percentile'"));

    private static final List<QueryField> FIELDS = List.of(
            QueryField.createDate("EventTime"),
            QueryField.createText("UserId"));

    private final SearchRequestFactory factory = new SearchRequestFactory(
            (show, parentTableSettings) -> parentTableSettings,
            new GuideResolver(),
            () -> criteria -> ResultPage.createUnboundedList(FIELDS),
            MockSecurityContext.getInstance());

    @TestFactory
    Stream<DynamicTest> examples() throws IOException {
        return readExamples()
                .stream()
                .map(example -> DynamicTest.dynamicTest(example.name(), () -> test(example)));
    }

    // A piece of text that is in no example is of an example that the guide no longer has.
    @Test
    void everyListedExampleIsInTheGuide() throws IOException {
        final List<Example> examples = readExamples();
        assertThat(examples).isNotEmpty();
        assertThat(NOT_DUE).allSatisfy(notDue ->
                assertThat(examples)
                        .as("An example of the guide with the text '%s'", notDue.text())
                        .anyMatch(example -> example.text().contains(notDue.text())));
    }

    // An example of a stage that is built is no longer waited for, so the list is taken down stage by stage.
    @Test
    void noListedExampleIsOfAStageThatIsBuilt() {
        assertThat(NOT_DUE).allSatisfy(notDue ->
                assertThat(notDue.stage())
                        .as("The stage of the example with the text '%s'", notDue.text())
                        .isGreaterThan(CaseTable.CURRENT_STAGE));
    }

    private void test(final Example example) {
        final List<NotDue> notDue = NOT_DUE.stream()
                .filter(entry -> example.text().contains(entry.text()))
                .toList();
        if (notDue.isEmpty()) {
            // Throws why the example doesn't compile.
            assertThat(compile(example.query())).as(example.name()).isNotNull();
        } else {
            // It is refused for what it is listed for, and for nothing else, as a slip in the example would be. An
            // example that waits for several rules is refused for the first of them that the compiler meets.
            assertThatThrownBy(() -> compile(example.query()))
                    .as("%s is listed as not due, for %s, but it compiles: take it off the list of this test if "
                        + "every rule that it shows is built", example.name(), notDue)
                    .isInstanceOf(RuntimeException.class)
                    .satisfies(e -> assertThat(notDue)
                            .as("%s is refused, but for none of the reasons that it is listed for: %s",
                                    example.name(), e.getMessage())
                            .anyMatch(entry -> e.getMessage() != null && e.getMessage().contains(entry.refusal())));
        }
    }

    private SearchRequest compile(final String query) {
        final DateTimeSettings dateTimeSettings = DateTimeSettings.builder()
                .timeZone(UserTimeZone.utc())
                .referenceTime(Instant.parse("2024-07-01T12:00:00Z").toEpochMilli())
                .build();
        final SearchRequest in = new SearchRequest(
                null,
                new QueryKey("guide"),
                Query.builder().build(),
                new ArrayList<ResultRequest>(0),
                dateTimeSettings,
                false);
        final ExpressionContext expressionContext = ExpressionContext.builder()
                .dateTimeSettings(dateTimeSettings)
                .maxStringLength(100)
                .build();
        return factory.create(query, in, expressionContext);
    }

    private static List<Example> readExamples() throws IOException {
        final List<String> lines = Files.readAllLines(guide(), StandardCharsets.UTF_8);
        final List<Example> examples = new ArrayList<>();
        List<String> block = null;
        int blockLine = 0;
        for (int i = 0; i < lines.size(); i++) {
            final String line = lines.get(i).strip();
            if (block != null) {
                if (line.startsWith(FENCE)) {
                    addExamples(examples, block, blockLine);
                    block = null;
                } else {
                    block.add(line);
                }
            } else if (line.equals(FENCE + STROOM_QL)) {
                block = new ArrayList<>();
                blockLine = i + 1;
            }
        }
        assertThat(block).as("The last block of the guide is closed").isNull();
        return examples;
    }

    // Adds the block as one example, or as an example for each of its lines if it writes one clause several times.
    private static void addExamples(final List<Example> examples, final List<String> block, final int blockLine) {
        final List<String> clauseLines = linesOutsideText(block);
        final boolean severalWays = SINGLE_CLAUSES.stream().anyMatch(clause ->
                clauseLines.stream().filter(line -> line.startsWith(clause + " ")).count() > 1);
        if (severalWays) {
            for (int i = 0; i < block.size(); i++) {
                if (!block.get(i).isBlank()) {
                    examples.add(new Example(blockLine + 1 + i, block.get(i)));
                }
            }
        } else {
            examples.add(new Example(blockLine, String.join("\n", block)));
        }
    }

    // The lines of a block that are not inside text in triple quotes, as the SQL of a sql clause is, whose own
    // clauses are not those of the query.
    private static List<String> linesOutsideText(final List<String> block) {
        final List<String> lines = new ArrayList<>();
        boolean inText = false;
        for (final String line : block) {
            if (!inText) {
                lines.add(line);
            }
            if (count(line, TRIPLE_QUOTE) % 2 == 1) {
                inText = !inText;
            }
        }
        return lines;
    }

    private static int count(final String line, final String text) {
        int count = 0;
        int index = line.indexOf(text);
        while (index >= 0) {
            count++;
            index = line.indexOf(text, index + text.length());
        }
        return count;
    }

    // The guide, from the folder of this module, which is where its tests are run, or from the root of the project.
    private static Path guide() {
        final Path inModule = Path.of(GUIDE);
        if (Files.isRegularFile(inModule)) {
            return inModule;
        }
        return Path.of("stroom-query", "stroom-query-common").resolve(GUIDE);
    }


    // --------------------------------------------------------------------------------


    // An example of the guide.
    private record Example(int line, String text) {

        private String name() {
            return "Line " + line + ": " + text.lines().findFirst().orElse("");
        }

        // The example as a whole query.
        private String query() {
            final List<String> lines = new ArrayList<>(text.lines().toList());
            if (!text.startsWith("from ")) {
                lines.addFirst("from Events");
            }
            // A function of a window needs a window.
            if (READS_A_WINDOW.stream().anyMatch(text::contains) && !hasClause(lines, "window")) {
                lines.add(1, "window EventTime by 1h");
            }
            if (!hasClause(lines, "select")) {
                // A show comes after the select that it shows.
                final int show = lines.indexOf(lines.stream()
                        .filter(line -> line.startsWith("show "))
                        .findFirst()
                        .orElse(null));
                lines.add(show < 0
                        ? lines.size()
                        : show, "select UserId");
            }
            return String.join("\n", lines);
        }

        private static boolean hasClause(final List<String> lines, final String clause) {
            return linesOutsideText(lines).stream().anyMatch(line -> line.startsWith(clause + " "));
        }
    }


    // --------------------------------------------------------------------------------


    // An example that doesn't compile yet: a piece of its text, the stage that builds its rule, the rule, and a part
    // of the message that it is refused with until then.
    private record NotDue(String text, int stage, String rule, String refusal) {

    }


    // --------------------------------------------------------------------------------


    // Finds any data source by its name. The one that the guide gives a native query takes one.
    private static final class GuideResolver extends DataSourceResolver {

        private GuideResolver() {
            super(() -> null, () -> null);
        }

        @Override
        public DocRef resolveDataSourceRef(final String name) {
            return new DocRef(name, name, name);
        }

        @Override
        public boolean takesNativeQuery(final DocRef dataSourceRef) {
            return "Reporting DB".equals(dataSourceRef.getName());
        }
    }
}

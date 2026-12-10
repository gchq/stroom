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

package stroom.ai.impl.tools.query;

import stroom.ai.api.ElasticEsql.Reason;
import stroom.ai.api.ElasticEsql.Refusal;

import org.junit.jupiter.api.Test;

import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;

class TestEsqlRefusals {

    // The queries as the service sends them: FROM and the KEEP on the first line, each stage on its own.
    private static final String FIRST_LINE = "FROM logs | KEEP `user.name`, `dest`, `ip`, `StreamId`, `EventId`";
    private static final String INDEXED = FIRST_LINE + "\n"
                                          + "| WHERE action == \"send\"\n"
                                          + "| EVAL dest = SPLIT(recipient, \"@\")\n"
                                          + "| STATS n = COUNT(*), users = COUNT_DISTINCT(user.name) BY dest[2]\n"
                                          + "| SORT n DESC\n"
                                          + "| LIMIT 10000";

    @Test
    void anIndexIsQuotedAndExplained() {
        // As chat 205's refusal of 'BY dest[2]'.
        final String message = "Elasticsearch refused the query: line 4:64: mismatched input '[' expecting {<EOF>, "
                               + "'|', 'and', '::', ',', '.', 'or', '+', '-', '*', '/', '%'}";

        final String told = EsqlQueryTool.refusal(new Refusal(Reason.REFUSED, message, null, INDEXED), List.of());

        assertThat(told).startsWith(message + ". Line 4:64 is at `[`, in `user.name) BY dest[2]`.")
                .endsWith(EsqlRefusals.INDEXING_HINT);
    }

    @Test
    void aSingleQuotedStringIsToldItTakesDoubleQuotes() {
        // As chat 205's refusal of a 'sam.taylor' string in single quotes.
        final String query = FIRST_LINE + "\n| WHERE user.name == 'sam.taylor'\n| LIMIT 10000";
        final String message = "Elasticsearch refused the query: line 2:22: token recognition error at: '''";

        final String told = EsqlQueryTool.refusal(new Refusal(Reason.REFUSED, message, null, query), List.of());

        assertThat(told).endsWith(EsqlRefusals.SINGLE_QUOTE_HINT);
        assertThat(EsqlRefusals.hint("line 2:22: token recognition error at: '#'")).isEmpty();
    }

    @Test
    void anotherDialectsFunctionIsNamedInEsql() {
        final String query = FIRST_LINE + "\n| WHERE action == \"send\"\n| MV_EXPAND recipient\n"
                             + "| EVAL dest = recipient, domain = SUBSTRING(dest, POSITION(\"@\", dest) + 1)";
        final String told = EsqlQueryTool.refusal(new Refusal(Reason.REFUSED, "Elasticsearch refused the query: "
                                                                              + "line 4:51: Unknown function "
                                                                              + "[POSITION]", null, query), List.of());

        assertThat(told).contains("Line 4:51 is at `POSITION`, in `SUBSTRING(dest, POSITION(\"@\", dest) + 1)`.")
                .endsWith("ES|QL has no POSITION: use LOCATE(string, substring), the substring's position from 1 "
                          + "(0 if it isn't there): the string first.");
        assertThat(EsqlRefusals.hint("line 2:9: Unknown function [substr], did you mean any of [substring]?"))
                .contains("ES|QL has no SUBSTR: use SUBSTRING(string, start, length), start from 1.");
        // Elasticsearch's own suggestion stands where the table has none; else the function list.
        assertThat(EsqlRefusals.hint("line 2:9: Unknown function [FOO], did you mean [floor]?")).isEmpty();
        assertThat(EsqlRefusals.hint("line 2:9: Unknown function [FOO]")).contains(EsqlRefusals.FUNCTION_LIST_HINT);
    }

    @Test
    void aRangeComparedAsAnIpIsExplained() {
        final String query = FIRST_LINE + "\n| WHERE ip == \"203.0.113.0/24\"\n| STATS n = COUNT(*)";
        final String told = EsqlQueryTool.refusal(new Refusal(Reason.REFUSED, "Elasticsearch refused the query: "
                                                                              + "line 2:15: Cannot convert string "
                                                                              + "[203.0.113.0/24] to [IP], error "
                                                                              + "['203.0.113.0/24' is not an IP "
                                                                              + "string literal.]", null, query),
                List.of());

        assertThat(told).contains("Line 2:15 is at `\"203.0.113.0/24\"`, in `WHERE ip == \"203.0.113.0/24\"`.")
                .endsWith("test it with CIDR_MATCH(field, \"203.0.113.0/24\") (several ranges may follow).");
    }

    @Test
    void aNumberInConcatIsMadeAString() {
        final String query = FIRST_LINE + "\n| WHERE action == \"send\"\n| EVAL eid = CONCAT(StreamId, \":\", "
                             + "EventId)";
        final String told = EsqlQueryTool.refusal(new Refusal(Reason.REFUSED, "Elasticsearch refused the query: "
                                                                              + "line 3:14: argument of "
                                                                              + "[CONCAT(StreamId, \":\", EventId)] "
                                                                              + "must be [string], found value "
                                                                              + "[StreamId] type [long]", null,
                query), List.of());

        assertThat(told).contains("Line 3:14 is at `CONCAT`, in `EVAL eid = CONCAT(StreamId, \":\", EventId`.")
                .endsWith("CONCAT takes strings: make the long one a string with TO_STRING(StreamId).");
    }

    @Test
    void theExcerptIsCutAtTokenEdges() {
        final String line = "| EVAL a_long_name = TO_LOWER(another_long_name), more = CONCAT(first_name, last_name)";
        final String said = EsqlRefusals.excerpt("line 2:58: x", FIRST_LINE + "\n" + line).orElseThrow();

        // The place is the CONCAT; no word is cut in two.
        assertThat(said).startsWith("Line 2:58 is at `CONCAT`, in `");
        final String around = said.substring(said.indexOf(", in `") + 6, said.length() - 2);
        assertThat(line).contains(around);
        assertThat(around).contains("CONCAT").hasSizeLessThanOrEqualTo(EsqlRefusals.EXCERPT_LENGTH)
                .doesNotStartWith("ong").doesNotStartWith("_name");
        assertThat(line.indexOf(around)).satisfies(at -> assertThat(at == 0
                                                                    || !Character.isLetterOrDigit(line.charAt(at - 1))
                                                                       && line.charAt(at - 1) != '_').isTrue());
    }

    @Test
    void noExcerptWithoutAPlaceInTheCallersStages() {
        // No position, none past the query, none on the FROM line written for the caller, none without the query.
        assertThat(EsqlRefusals.excerpt("Elasticsearch refused the query: x", INDEXED)).isEmpty();
        assertThat(EsqlRefusals.excerpt("line 9:1: x", INDEXED)).isEmpty();
        assertThat(EsqlRefusals.excerpt("line 2:400: x", INDEXED)).isEmpty();
        assertThat(EsqlRefusals.excerpt("line 1:20: Unknown column [x]", INDEXED)).isEmpty();
        assertThat(EsqlRefusals.excerpt("line 4:64: x", null)).isEmpty();
        assertThat(EsqlQueryTool.refusal(new Refusal(Reason.REFUSED, "Elasticsearch refused the query: line 4:64: "
                                                                     + "mismatched input '['"), List.of()))
                .doesNotContain("Line 4:64 is at")
                .contains(EsqlRefusals.INDEXING_HINT);
    }

    @Test
    void aQuotedNameWithABackquoteIsQuotedWhole() {
        final String said = EsqlRefusals.excerpt("line 2:8: x", FIRST_LINE + "\n| KEEP `a``b`, c").orElseThrow();

        assertThat(said).startsWith("Line 2:8 is at `` `a` ``");
    }
}

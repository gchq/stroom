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

import stroom.query.api.Column;
import stroom.query.api.DateTimeSettings;
import stroom.query.api.Query;
import stroom.query.api.QueryKey;
import stroom.query.api.ResultRequest;
import stroom.query.api.SearchRequest;
import stroom.query.api.Sort;
import stroom.query.api.Sort.SortDirection;
import stroom.query.api.Sort.SortNulls;
import stroom.query.api.TableSettings;
import stroom.query.api.UserTimeZone;
import stroom.query.api.datasource.QueryField;
import stroom.query.api.token.TokenException;
import stroom.query.language.functions.ExpressionContext;
import stroom.security.mock.MockSecurityContext;
import stroom.util.shared.ResultPage;

import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/// The `sort by` clause of StroomQL, as parsed into a [SearchRequest].
///
/// Every data source has text fields `Name`, `Nulls`, `First` and `Case`.
class TestSearchRequestFactorySort {

    private final SearchRequestFactory factory = new SearchRequestFactory(
            (keywordGroup, parentTableSettings) -> null,
            MockDataSourceResolver.getInstance(),
            () -> criteria -> ResultPage.createUnboundedList(List.of(
                    QueryField.createText("Name"),
                    QueryField.createText("Nulls"),
                    QueryField.createText("First"),
                    QueryField.createText("Case"))),
            MockSecurityContext.getInstance());

    // A sort made in a query says that case matters, and leaves nulls where its direction puts them.
    @Test
    void aSortIsCaseSensitive() {
        assertThat(sort("from events sort by Name select Name"))
                .isEqualTo(new Sort(0, SortDirection.ASCENDING, true, null));
        assertThat(sort("from events sort by Name desc select Name"))
                .isEqualTo(new Sort(0, SortDirection.DESCENDING, true, null));
    }

    @Test
    void ignoringCase() {
        assertThat(sort("from events sort by Name ignoring case select Name"))
                .isEqualTo(new Sort(0, SortDirection.ASCENDING, false, null));
        assertThat(sort("from events sort by Name DESC Ignoring Case select Name"))
                .isEqualTo(new Sort(0, SortDirection.DESCENDING, false, null));
    }

    @Test
    void nullsFirstOrLast() {
        assertThat(sort("from events sort by Name nulls last select Name"))
                .isEqualTo(new Sort(0, SortDirection.ASCENDING, true, SortNulls.LAST));
        assertThat(sort("from events sort by Name desc nulls first ignoring case select Name"))
                .isEqualTo(new Sort(0, SortDirection.DESCENDING, false, SortNulls.FIRST));
        assertThat(sort("from events sort by Name asc ignoring case nulls last select Name"))
                .isEqualTo(new Sort(0, SortDirection.ASCENDING, false, SortNulls.LAST));
    }

    // The direction can come after the options, as it reads naturally.
    @Test
    void directionAfterTheOptions() {
        assertThat(sort("from events sort by Name nulls last desc select Name"))
                .isEqualTo(new Sort(0, SortDirection.DESCENDING, true, SortNulls.LAST));
        assertThat(sort("from events sort by Name ignoring case DESCENDING select Name"))
                .isEqualTo(new Sort(0, SortDirection.DESCENDING, false, null));
        assertThat(sort("from events sort by Name nulls first asc ignoring case select Name"))
                .isEqualTo(new Sort(0, SortDirection.ASCENDING, false, SortNulls.FIRST));
    }

    // Fields named as the words still sort, and each item of a sort has its own options.
    @Test
    void fieldsNamedAsTheWords() {
        final TableSettings table = table(
                "from events sort by Nulls nulls first, First desc, Case ignoring case select Nulls, First, Case");
        assertThat(column(table, "Nulls").getSort()).isEqualTo(new Sort(0, SortDirection.ASCENDING, true,
                SortNulls.FIRST));
        assertThat(column(table, "First").getSort()).isEqualTo(new Sort(1, SortDirection.DESCENDING, true, null));
        assertThat(column(table, "Case").getSort()).isEqualTo(new Sort(2, SortDirection.ASCENDING, false, null));
    }

    @Test
    void mistakesAreRefused() {
        assertRefused("from events sort by Name nulls select Name", "expected 'nulls first' or 'nulls last'");
        assertRefused("from events sort by Name nulls middle select Name", "expected 'nulls first' or 'nulls last'");
        assertRefused("from events sort by Name ignoring select Name", "expected 'ignoring case'");
        assertRefused("from events sort by Name ignoring width select Name", "expected 'ignoring case'");
        assertRefused("from events sort by Name nulls first nulls last select Name", "'nulls' is given twice");
        assertRefused("from events sort by Name ignoring case ignoring case select Name",
                "'ignoring case' is given twice");
        assertRefused("from events sort by Name sideways select Name", "expected sort direction 'asc' or 'desc'");
        assertRefused("from events sort by Name desc nulls last asc select Name", "The sort direction is given twice");
    }

    private void assertRefused(final String stroomQl, final String message) {
        assertThatThrownBy(() -> table(stroomQl))
                .as(stroomQl)
                .isInstanceOf(TokenException.class)
                .hasMessageContaining(message);
    }

    private Sort sort(final String stroomQl) {
        return column(table(stroomQl), "Name").getSort();
    }

    private Column column(final TableSettings tableSettings, final String name) {
        return tableSettings
                .getColumns()
                .stream()
                .filter(column -> name.equals(column.getName()))
                .findFirst()
                .orElseThrow();
    }

    private TableSettings table(final String stroomQl) {
        final DateTimeSettings utc = DateTimeSettings.builder().timeZone(UserTimeZone.utc()).referenceTime(0L).build();
        final SearchRequest in = new SearchRequest(
                null,
                new QueryKey("test"),
                Query.builder().build(),
                new ArrayList<ResultRequest>(0),
                utc,
                false);
        final ExpressionContext expressionContext = ExpressionContext
                .builder()
                .dateTimeSettings(utc)
                .maxStringLength(100)
                .build();
        return factory.create(stroomQl, in, expressionContext).getResultRequests().getFirst().getMappings().getFirst();
    }
}

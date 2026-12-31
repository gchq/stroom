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

package stroom.query.common.v2;

import stroom.query.api.DateTimeSettings;
import stroom.query.api.Query;
import stroom.query.api.QueryKey;
import stroom.query.api.ResultRequest;
import stroom.query.api.SearchRequest;
import stroom.query.api.datasource.QueryField;
import stroom.query.language.MockDataSourceResolver;
import stroom.query.language.SearchRequestFactory;
import stroom.query.language.functions.ExpressionContext;
import stroom.query.language.functions.FieldIndex;
import stroom.query.language.functions.Val;
import stroom.query.language.functions.ValString;
import stroom.security.mock.MockSecurityContext;
import stroom.util.shared.ErrorMessage;
import stroom.util.shared.ResultPage;
import stroom.util.shared.Severity;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

import static org.assertj.core.api.Assertions.assertThat;

class TestCoprocessorsImpl {

    private ExecutorService executor;
    private CoprocessorsImpl coprocessors;

    @BeforeEach
    void setUp() {
        executor = Executors.newCachedThreadPool();
    }

    @AfterEach
    void tearDown() {
        if (coprocessors != null) {
            coprocessors.clear();
        }
        executor.close();
    }

    // What an aggregate leaves out of every row of a node is reported once, with the count and the first error,
    // when the node's coprocessors complete, and not before.
    @Test
    void whatIsLeftOutIsReportedOnceWhenTheNodeCompletes() {
        coprocessors = create("from events select sum(10 / toLong(n)) as total");
        final FieldIndex fieldIndex = coprocessors.getFieldIndex();
        for (final String n : List.of("0", "2", "0", "5")) {
            final Val[] row = new Val[fieldIndex.size()];
            row[fieldIndex.getPos("n")] = ValString.create(n);
            coprocessors.accept(row);
        }
        assertThat(warnings()).isEmpty();

        coprocessors.getCompletionState().signalComplete();

        assertThat(warnings()).singleElement().asString()
                .isEqualTo("Values left out of sum(10/toLong(${n})) as errors: 2, the first: Can't divide by zero");
    }

    @Test
    void nothingLeftOutReportsNothing() {
        coprocessors = create("from events select sum(toLong(n)) as total");
        final FieldIndex fieldIndex = coprocessors.getFieldIndex();
        final Val[] row = new Val[fieldIndex.size()];
        row[fieldIndex.getPos("n")] = ValString.create("1");
        coprocessors.accept(row);

        coprocessors.getCompletionState().signalComplete();

        assertThat(warnings()).isEmpty();
    }

    private List<String> warnings() {
        final List<String> warnings = new ArrayList<>();
        for (final ErrorMessage message : coprocessors.getErrorConsumer().getErrorMessages()) {
            if (Severity.WARNING.equals(message.getSeverity())) {
                warnings.add(message.getMessage());
            }
        }
        return warnings;
    }

    private CoprocessorsImpl create(final String stroomQl) {
        final SearchResultStoreConfig config = new SearchResultStoreConfig();
        final MapDataStoreFactory dataStoreFactory = new MapDataStoreFactory(() -> config);
        final CoprocessorsFactory factory = new CoprocessorsFactory(dataStoreFactory, new ExpressionContextFactory(),
                () -> Sizes.create(1_000_000), () -> executor, null);
        final SearchRequest request = parse(stroomQl).copy().key(new QueryKey(UUID.randomUUID().toString())).build();
        return factory.create(request, DataStoreSettings.createBasicSearchResultStoreSettings());
    }

    private static SearchRequest parse(final String stroomQl) {
        final SearchRequestFactory factory = new SearchRequestFactory(
                (keywordGroup, parentTableSettings) -> null,
                MockDataSourceResolver.getInstance(),
                () -> criteria -> ResultPage.createUnboundedList(List.of(QueryField.createText("n"))),
                MockSecurityContext.getInstance());
        final DateTimeSettings dateTimeSettings = DateTimeSettings.builder().referenceTime(0L).build();
        final SearchRequest in = new SearchRequest(
                null, null, Query.builder().build(), new ArrayList<ResultRequest>(0), dateTimeSettings, false);
        final ExpressionContext expressionContext = ExpressionContext.builder()
                .dateTimeSettings(dateTimeSettings)
                .maxStringLength(100)
                .build();
        return factory.create(stroomQl, in, expressionContext);
    }
}

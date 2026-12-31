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

package stroom.analytics.impl;

import stroom.docref.DocRef;
import stroom.query.api.datasource.QueryField;
import stroom.query.language.DataSourceResolver;
import stroom.query.language.SearchRequestFactory;
import stroom.security.api.SecurityContext;
import stroom.util.shared.ResultPage;

import org.mockito.Mockito;

import java.util.List;
import java.util.function.Supplier;

/// Makes the factory of search requests for the tests of the time zones of rules and reports, so that they compile
/// the text of a query as a run does. Every data source has a date field `EventTime` and a text field `Name`.
final class RuleZoneTestFactory {

    private RuleZoneTestFactory() {
    }

    /// @return A factory of search requests that resolves any name to a data source.
    @SuppressWarnings("unchecked")
    static SearchRequestFactory searchRequestFactory() {
        final SecurityContext securityContext = Mockito.mock(SecurityContext.class);
        Mockito.when(securityContext.useAsReadResult(Mockito.any()))
                .thenAnswer(invocation -> ((Supplier<Object>) invocation.getArgument(0)).get());
        final DataSourceResolver dataSourceResolver = Mockito.mock(DataSourceResolver.class);
        Mockito.when(dataSourceResolver.resolveDataSourceRef(Mockito.anyString()))
                .thenAnswer(invocation -> new DocRef("Index", invocation.getArgument(0), invocation.getArgument(0)));
        return new SearchRequestFactory(
                (show, parentTableSettings) -> parentTableSettings,
                dataSourceResolver,
                () -> criteria -> ResultPage.createUnboundedList(List.of(
                        QueryField.createDate("EventTime"),
                        QueryField.createText("Name"))),
                securityContext);
    }
}

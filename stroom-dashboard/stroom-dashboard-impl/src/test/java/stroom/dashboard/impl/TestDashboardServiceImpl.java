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

package stroom.dashboard.impl;

import stroom.dashboard.shared.DashboardSearchRequest;
import stroom.dashboard.shared.Search;
import stroom.dashboard.shared.ValidateExpressionResult;
import stroom.docref.DocRef;
import stroom.query.api.datasource.QueryField;
import stroom.query.common.v2.DataSourceFieldTypes;
import stroom.query.common.v2.DataSourceProviderRegistry;
import stroom.security.api.SecurityContext;
import stroom.security.shared.DocumentPermission;
import stroom.util.shared.PermissionException;
import stroom.util.shared.ResultPage;

import org.junit.jupiter.api.Test;
import org.mockito.Mockito;

import java.util.List;
import java.util.function.Supplier;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.when;

class TestDashboardServiceImpl {

    private static final DocRef DATA_SOURCE = new DocRef("LuceneIndex", "ds-uuid", "index");

    private final SecurityContext securityContext = Mockito.mock(SecurityContext.class);
    private final DataSourceProviderRegistry registry = Mockito.mock(DataSourceProviderRegistry.class);
    private final DashboardServiceImpl service = new DashboardServiceImpl(
            null, null, null, null, null, null, securityContext,
            null, null, null, null, null, null, null, null, null, new DataSourceFieldTypes(() -> registry));

    /// An expression is validated against the types that its data source declares for its fields, as a search
    /// checks it, and without a data source its fields aren't checked.
    @Test
    void validateExpressionWithTheTypesOfTheDataSource() {
        when(registry.getFieldInfo(any())).thenReturn(ResultPage.createUnboundedList(
                List.of(QueryField.createText("UserId"))));

        final ValidateExpressionResult refused = service.validateExpression("${UserId} * 2", DATA_SOURCE);
        assertThat(refused.isOk()).isFalse();
        assertThat(refused.getString()).contains("but is given a string");
        assertThat(service.validateExpression("toLong(${UserId}) * 2", DATA_SOURCE).isOk()).isTrue();
        assertThat(service.validateExpression("${UserId} * 2").isOk()).isTrue();
    }

    @Test
    void downloadQueryRequiresUsePermissionOnTheDataSource() {
        // secureResult(supplier) just runs the supplier (login is assumed by the wrapper).
        when(securityContext.secureResult(any(Supplier.class)))
                .thenAnswer(invocation -> ((Supplier<?>) invocation.getArgument(0)).get());
        when(securityContext.hasDocumentPermission(DATA_SOURCE, DocumentPermission.USE))
                .thenReturn(false);

        final DashboardSearchRequest request = DashboardSearchRequest.builder()
                .search(Search.builder().dataSourceRef(DATA_SOURCE).build())
                .build();

        assertThatThrownBy(() -> service.downloadQuery(request))
                .isInstanceOf(PermissionException.class);
    }
}

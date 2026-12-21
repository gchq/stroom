/*
 * Copyright 2021 Crown Copyright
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

import stroom.dashboard.shared.ColumnValues;
import stroom.dashboard.shared.ColumnValuesRequest;
import stroom.dashboard.shared.DashboardDoc;
import stroom.dashboard.shared.DashboardSearchRequest;
import stroom.dashboard.shared.DashboardSearchResponse;
import stroom.dashboard.shared.DownloadSearchResultsRequest;
import stroom.dashboard.shared.ValidateExpressionResult;
import stroom.docref.DocRef;
import stroom.util.shared.ResourceGeneration;

public interface DashboardService {

    DashboardDoc read(DocRef docRef);

    DashboardDoc update(DashboardDoc doc);

    ValidateExpressionResult validateExpression(String expressionString);

    /// Validates an expression against the types that its data source declares for its fields, as a search does.
    ///
    /// @param expressionString The expression.
    /// @param dataSourceRef    The data source whose fields it uses, or `null` if none is known.
    /// @return Whether it is valid, with the expression as it is read, or why it isn't.
    ValidateExpressionResult validateExpression(String expressionString, DocRef dataSourceRef);

    ResourceGeneration downloadQuery(DashboardSearchRequest request);

    ResourceGeneration downloadSearchResults(DownloadSearchResultsRequest request);

    DashboardSearchResponse search(DashboardSearchRequest request);

//    Boolean destroy(DestroySearchRequest request);

    ColumnValues getColumnValues(ColumnValuesRequest request);

    String getBestNode(String nodeName, DashboardSearchRequest request);
}

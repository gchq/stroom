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

package stroom.quickfilter.shared;

import stroom.util.shared.ResourcePaths;
import stroom.util.shared.RestResource;

import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.Parameter;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.ws.rs.Consumes;
import jakarta.ws.rs.POST;
import jakarta.ws.rs.Path;
import jakarta.ws.rs.Produces;
import jakarta.ws.rs.core.MediaType;
import org.fusesource.restygwt.client.DirectRestService;

/// Filters the rows of a list that only the browser has, such as the fields of an Elasticsearch index or the
/// members of a floor map's cluster, by the text of its quick filter, read as every quick filter is, so the browser
/// needn't read it.
@Tag(name = "Quick Filter")
@Path(QuickFilterResource.BASE_PATH)
@Produces(MediaType.APPLICATION_JSON)
@Consumes(MediaType.APPLICATION_JSON)
public interface QuickFilterResource extends RestResource, DirectRestService {

    String BASE_PATH = "/quickFilter" + ResourcePaths.V1;

    /// The most rows that one request may filter.
    int MAX_ROWS = 100_000;

    /// Says which rows match a quick filter.
    ///
    /// @param request The text of the filter, the list's fields and its rows.
    /// @return The indexes of the rows that match, or the mistake in the filter.
    @POST
    @Path("/filter")
    @Operation(
            summary = "Say which of the rows of a list match the text of its quick filter",
            operationId = "filterQuickFilterRows")
    QuickFilterRowsResult filter(@Parameter(description = "request", required = true)
                                 QuickFilterRowsRequest request);
}

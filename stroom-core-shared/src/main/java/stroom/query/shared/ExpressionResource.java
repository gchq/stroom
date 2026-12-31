/*
 * Copyright 2024 Crown Copyright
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

package stroom.query.shared;

import stroom.dashboard.shared.ValidateExpressionResult;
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

@Tag(name = "Expressions")
@Path(ExpressionResource.BASE_PATH)
@Produces(MediaType.APPLICATION_JSON)
@Consumes(MediaType.APPLICATION_JSON)
public interface ExpressionResource extends RestResource, DirectRestService {

    String BASE_PATH = "/expression" + ResourcePaths.V1;

    @POST
    @Path("/validate")
    @Operation(
            summary = "Validate an expression",
            operationId = "validate")
    ValidateExpressionResult validate(
            @Parameter(description = "request", required = true) ValidateExpressionRequest request);

    /**
     * Quick filter text to the expression tree it means, for the Advanced Query dialog to edit.
     * The canonical parser lives here on the server rather than on the client so the two cannot
     * drift - see docs/query-filter-surface-syntax-spec.md §11.
     */
    @POST
    @Path("/parseQuickFilter")
    @Operation(
            summary = "Parse quick filter text into an expression tree",
            operationId = "parseQuickFilter")
    ParseQuickFilterResult parseQuickFilter(
            @Parameter(description = "request", required = true) ParseQuickFilterRequest request);

    /**
     * The inverse: an expression tree back to quick filter text, or the reason it has none.
     */
    @POST
    @Path("/formatQuickFilter")
    @Operation(
            summary = "Write an expression tree as quick filter text",
            operationId = "formatQuickFilter")
    FormatQuickFilterResult formatQuickFilter(
            @Parameter(description = "request", required = true) FormatQuickFilterRequest request);

    /// Reads a condition of an expression tree written in StroomQL, as the editor of an expression gives it,
    /// giving the names of the fields that it uses, or why it can't be read, as when it names a field that the data
    /// source hasn't.
    ///
    /// @param request The condition and its data source.
    /// @return Its fields, or why it can't be read.
    @POST
    @Path("/readCondition")
    @Operation(
            summary = "Read a condition written in StroomQL, giving the fields that it uses",
            operationId = "readCondition")
    ReadConditionResult readCondition(
            @Parameter(description = "request", required = true) ReadConditionRequest request);


}

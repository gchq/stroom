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

package stroom.query.shared;

import stroom.docref.DocRef;
import stroom.util.shared.ResourcePaths;
import stroom.util.shared.RestResource;

import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.Parameter;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.ws.rs.Consumes;
import jakarta.ws.rs.GET;
import jakarta.ws.rs.POST;
import jakarta.ws.rs.Path;
import jakarta.ws.rs.Produces;
import jakarta.ws.rs.core.MediaType;
import org.fusesource.restygwt.client.DirectRestService;

import java.util.List;

/// The problems that the check of StroomQL finds in what is saved, for the Saved Query Problems screen. Only an
/// administrator may use it, as it shows the queries of every document. A check or fix runs as a server task; each
/// call returns at once, with what is running, and the screen asks again until it has ended.
@Tag(name = "Saved Query Problems")
@Path(SavedQueryProblemsResource.BASE_PATH)
@Produces(MediaType.APPLICATION_JSON)
@Consumes(MediaType.APPLICATION_JSON)
public interface SavedQueryProblemsResource extends RestResource, DirectRestService {

    String BASE_PATH = "/savedQueryProblems" + ResourcePaths.V1;

    /// @return What the last check found, and what is running.
    @GET
    @Operation(
            summary = "Get what the last check of saved StroomQL found, and what is running",
            operationId = "getSavedQueryProblems")
    SavedQueryProblems get();

    /// Starts a check of everything saved, unless a check or fix is running.
    ///
    /// @return What the last check found, and what is running.
    @POST
    @Path("/refresh")
    @Operation(
            summary = "Start a check of everything saved for StroomQL",
            operationId = "refreshSavedQueryProblems")
    SavedQueryProblems refresh();

    /// Starts making the fixes of the given documents, unless a check or fix is running.
    ///
    /// @param docRefs The documents.
    /// @return What the last check found, and what is running.
    @POST
    @Path("/fix")
    @Operation(
            summary = "Start making the fixes of the given documents",
            operationId = "fixSavedQueryProblems")
    SavedQueryProblems fix(@Parameter(description = "docRefs", required = true) List<DocRef> docRefs);

    /// Starts making every fix, unless a check or fix is running.
    ///
    /// @return What the last check found, and what is running.
    @POST
    @Path("/fixAll")
    @Operation(
            summary = "Start making every fix of saved StroomQL",
            operationId = "fixAllSavedQueryProblems")
    SavedQueryProblems fixAll();
}

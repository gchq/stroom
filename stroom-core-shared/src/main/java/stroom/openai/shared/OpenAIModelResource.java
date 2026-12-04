/*
 * Copyright 2020 Crown Copyright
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

package stroom.openai.shared;

import stroom.util.shared.FetchWithUuid;
import stroom.util.shared.ResourcePaths;
import stroom.util.shared.RestResource;
import stroom.util.shared.http.HttpClientConfig;

import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.Parameter;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.ws.rs.Consumes;
import jakarta.ws.rs.GET;
import jakarta.ws.rs.POST;
import jakarta.ws.rs.PUT;
import jakarta.ws.rs.Path;
import jakarta.ws.rs.PathParam;
import jakarta.ws.rs.Produces;
import jakarta.ws.rs.core.MediaType;
import org.fusesource.restygwt.client.DirectRestService;

@Tag(name = "OpenAI Model")
@Path("/openAIModel" + ResourcePaths.V1)
@Produces(MediaType.APPLICATION_JSON)
@Consumes(MediaType.APPLICATION_JSON)
public interface OpenAIModelResource extends RestResource, DirectRestService, FetchWithUuid<OpenAIModelDoc> {

    @GET
    @Path("/{uuid}")
    @Operation(
            summary = "Fetch an OpenAI model doc by its UUID",
            operationId = "fetchOpenAIModel")
    OpenAIModelDoc fetch(@PathParam("uuid") String uuid);

    @PUT
    @Path("/{uuid}")
    @Operation(
            summary = "Update an OpenAI model doc",
            operationId = "updateOpenAIModel")
    OpenAIModelDoc update(
            @PathParam("uuid") String uuid,
            @Parameter(description = "doc", required = true) OpenAIModelDoc doc);

    @POST
    @Path("/validate")
    @Operation(
            summary = "Validate OpenAI model",
            operationId = "validateOpenAIModel")
    OpenAIModelTestResponse validateModel(
            @Parameter(description = "openAIModelDoc", required = true) OpenAIModelDoc openAIModelDoc);

    @POST
    @Path("/listModelIds")
    @Operation(
            summary = "List the IDs of the models the model's endpoint serves, to suggest for its model ID",
            operationId = "listOpenAIModelIds")
    ListModelIdsResponse listModelIds(
            @Parameter(description = "request", required = true) ListModelIdsRequest request);

    @POST
    @Path("/testMcpToolServer")
    @Operation(
            summary = "Connect to an MCP tool server and list the tools it would offer",
            operationId = "testMcpToolServer")
    OpenAIModelTestResponse testMcpToolServer(
            @Parameter(description = "request", required = true) TestMcpToolServerRequest request);

    @POST
    @Path("/listMcpTools")
    @Operation(
            summary = "Connect to an MCP tool server and list all its tools, with their documentation and whether "
                      + "its tool policies enable them",
            operationId = "listMcpTools")
    ListMcpToolsResponse listMcpTools(
            @Parameter(description = "request", required = true) TestMcpToolServerRequest request);

    @POST
    @Path("/getDefaultHttpClientConfig")
    @Operation(
            summary = "Get default HTTP client configuration",
            operationId = "getDefaultHttpClientConfig")
    HttpClientConfig getDefaultHttpClientConfig();
}

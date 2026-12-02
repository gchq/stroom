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

package stroom.config.global.shared;

import stroom.ui.config.shared.UserPreferences;
import stroom.ui.config.shared.UserPreferencesSectionRequest;
import stroom.util.shared.ResourcePaths;
import stroom.util.shared.RestResource;

import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.ws.rs.Consumes;
import jakarta.ws.rs.GET;
import jakarta.ws.rs.POST;
import jakarta.ws.rs.Path;
import jakarta.ws.rs.Produces;
import jakarta.ws.rs.core.MediaType;
import org.fusesource.restygwt.client.DirectRestService;

@Tag(name = "Preferences")
@Path(UserPreferencesResource.BASE_PATH)
@Produces(MediaType.APPLICATION_JSON)
@Consumes(MediaType.APPLICATION_JSON)
public interface UserPreferencesResource
        extends RestResource, DirectRestService {

    String BASE_PATH = "/preferences" + ResourcePaths.V1;

    @GET
    @Operation(
            summary = "Fetch user preferences.",
            operationId = "fetchUserPreferences")
    UserPreferences fetch();

    /// @return The default preferences: for each one, the default set by an administrator, else the built-in one.
    ///         The Stroom AI settings are not among them, as their defaults are kept in the Stroom AI configuration.
    @GET
    @Path("default")
    @Operation(
            summary = "Fetch the default user preferences.",
            operationId = "fetchDefaultUserPreferences")
    UserPreferences fetchDefault();

    @POST
    @Operation(
            summary = "Update user preferences",
            operationId = "updateUserPreferences")
    boolean update(UserPreferences userPreferences);

    @POST
    @Path("setDefaultUserPreferences")
    @Operation(
            summary = "Sets the default preferences for all users",
            operationId = "setDefaultUserPreferences")
    UserPreferences setDefaultUserPreferences(UserPreferences userPreferences);

    @POST
    @Path("resetToDefaultUserPreferences")
    @Operation(
            summary = "Resets preferences to the defaults",
            operationId = "resetToDefaultUserPreferences")
    UserPreferences resetToDefaultUserPreferences();

    /// Makes the values of one section of the preferences given the default for everyone who has not chosen
    /// their own, leaving the other sections' defaults as they are. The caller's own values of that section are
    /// cleared, as they are now the default. Needs the Manage Properties permission. Not for the Stroom AI
    /// section, whose defaults are kept in the Stroom AI configuration.
    ///
    /// @param request The section, and the preferences to take its values from.
    /// @return The caller's preferences afterwards.
    @POST
    @Path("setSectionAsDefault")
    @Operation(
            summary = "Sets one section of the default preferences for all users",
            operationId = "setUserPreferencesSectionAsDefault")
    UserPreferences setSectionAsDefault(UserPreferencesSectionRequest request);

    /// Clears the caller's own values of one section of the preferences, so that they follow the default,
    /// leaving their other sections as they are.
    ///
    /// @param request The section.
    /// @return The caller's preferences afterwards.
    @POST
    @Path("resetSectionToDefault")
    @Operation(
            summary = "Resets one section of the user's preferences to the default",
            operationId = "resetUserPreferencesSectionToDefault")
    UserPreferences resetSectionToDefault(UserPreferencesSectionRequest request);

    /// Clears every user's own values of one section of the preferences, so that everyone follows the default
    /// for it, leaving their other sections as they are. Needs the Manage Properties permission.
    ///
    /// @param request The section.
    /// @return How many users' preference records were changed.
    @POST
    @Path("resetSectionForAllUsers")
    @Operation(
            summary = "Resets one section of every user's preferences to the default",
            operationId = "resetUserPreferencesSectionForAllUsers")
    Integer resetSectionForAllUsers(UserPreferencesSectionRequest request);
}

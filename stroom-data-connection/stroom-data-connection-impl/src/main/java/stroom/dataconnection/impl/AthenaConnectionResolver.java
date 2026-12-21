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

package stroom.dataconnection.impl;

import stroom.aws.common.AwsIdentityResolver;
import stroom.aws.common.ResolvedAwsIdentity;
import stroom.aws.common.shared.AwsCaller;
import stroom.dataconnection.shared.AthenaConnectionSettings;

import jakarta.inject.Inject;
import jakarta.inject.Provider;
import jakarta.inject.Singleton;

/// Turns the Amazon Athena settings of a Data Connection into a [ResolvedAthenaConnection].
///
/// It checks the settings against the administrator's controls, applies defaults and resolves the
/// AWS identity: the `aws` configuration must allow it, and a stored credential is looked up as
/// the current user, who needs only `Use` permission on it. So this must run in the user's
/// security context on every use.
@Singleton
public class AthenaConnectionResolver {

    private final Provider<DataConnectionConfig> configProvider;
    private final Provider<AwsIdentityResolver> identityResolverProvider;

    /// Creates the resolver. Guice supplies every argument.
    @Inject
    AthenaConnectionResolver(final Provider<DataConnectionConfig> configProvider,
                             final Provider<AwsIdentityResolver> identityResolverProvider) {
        this.configProvider = configProvider;
        this.identityResolverProvider = identityResolverProvider;
    }

    /// Resolves the settings into everything needed to run a query.
    ///
    /// @param settings The Athena settings of a Data Connection.
    /// @return The resolved connection.
    /// @throws IllegalArgumentException If the settings break the administrator's controls.
    /// @throws stroom.aws.common.AwsIdentityException If the `aws` configuration refuses the identity,
    ///                                  or none is chosen.
    /// @throws stroom.util.shared.PermissionException If the credential does not exist or the
    ///                                  current user may not use it.
    public ResolvedAthenaConnection resolve(final AthenaConnectionSettings settings) {
        AthenaConnectionValidator.validate(settings, configProvider.get());

        final ResolvedAwsIdentity identity = identityResolverProvider.get()
                .resolveAsCurrentUser(settings.getIdentity(), AwsCaller.ATHENA);

        return new ResolvedAthenaConnection(
                settings.getRegion().trim(),
                AthenaConnectionValidator.workGroup(settings),
                AthenaConnectionValidator.orDefault(settings.getCatalog(), AthenaConnectionSettings.DEFAULT_CATALOG),
                AthenaConnectionValidator.orDefault(settings.getDatabase(),
                        AthenaConnectionSettings.DEFAULT_DATABASE),
                AthenaConnectionValidator.orDefault(settings.getOutputLocation(), null),
                ConnectionRules.nonNegative(settings.getResultReuseMinutes(), 0),
                identity);
    }
}

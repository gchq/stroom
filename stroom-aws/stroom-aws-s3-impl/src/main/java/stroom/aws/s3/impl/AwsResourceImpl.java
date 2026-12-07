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

package stroom.aws.s3.impl;

import stroom.aws.common.AwsConfig;
import stroom.aws.common.AwsIdentityRules;
import stroom.aws.common.shared.AwsCaller;
import stroom.aws.common.shared.AwsIdentityCheck;
import stroom.aws.common.shared.AwsIdentityCheckRequest;
import stroom.aws.common.shared.AwsResource;
import stroom.event.logging.rs.api.AutoLogged;
import stroom.event.logging.rs.api.AutoLogged.OperationType;

import jakarta.inject.Inject;
import jakarta.inject.Provider;
import jakarta.ws.rs.BadRequestException;

/// Checks AWS identities for the screens that edit them, with the same rules every AWS call uses,
/// so a screen and a call never disagree. Any signed-in user may call it: it returns the allowed
/// profile names but no secret, and never the role ARN patterns.
@AutoLogged(OperationType.UNLOGGED)
public class AwsResourceImpl implements AwsResource {

    private final Provider<AwsIdentityRules> rulesProvider;
    private final Provider<AwsConfig> awsConfigProvider;

    /// Creates the resource. Guice supplies every argument.
    @Inject
    AwsResourceImpl(final Provider<AwsIdentityRules> rulesProvider,
                    final Provider<AwsConfig> awsConfigProvider) {
        this.rulesProvider = rulesProvider;
        this.awsConfigProvider = awsConfigProvider;
    }

    @Override
    public AwsIdentityCheck checkIdentity(final AwsIdentityCheckRequest request) {
        if (request == null || request.getCaller() == null) {
            throw new BadRequestException("A request with a caller is required");
        }
        final AwsCaller caller = request.getCaller();
        final AwsConfig config = awsConfigProvider.get();
        return new AwsIdentityCheck(
                config.isAllowDefaultCredentials(),
                config.getAllowedProfiles(),
                rulesProvider.get().findProblems(request.getIdentity(), caller));
    }
}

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

import stroom.aws.common.AwsIdentityRules;
import stroom.aws.common.shared.AwsCaller;
import stroom.aws.common.shared.AwsIdentityCheck;
import stroom.aws.common.shared.AwsIdentityCheckRequest;
import stroom.aws.common.shared.AwsResource;
import stroom.aws.s3.shared.S3ClientConfig;
import stroom.event.logging.rs.api.AutoLogged;
import stroom.event.logging.rs.api.AutoLogged.OperationType;
import stroom.security.api.SecurityContext;
import stroom.security.shared.AppPermission;
import stroom.util.json.JsonUtil;
import stroom.util.logging.LambdaLogger;
import stroom.util.logging.LambdaLoggerFactory;
import stroom.util.shared.NullSafe;
import stroom.util.shared.PermissionException;

import jakarta.inject.Inject;
import jakarta.inject.Provider;
import jakarta.ws.rs.BadRequestException;

import java.util.ArrayList;
import java.util.List;

/// Checks AWS identities for the screens that edit them, with the same rules every AWS call uses,
/// so a screen and a call never disagree.
///
/// Any signed-in user may check a document's identity. The answer holds no secret, but it does
/// give the allowed profile names, and whether a role ARN matches an allowed pattern, so the
/// patterns can be found by trying ARNs. Only a user who may manage volumes can check an S3
/// volume's identity, as the answer then names every profile on the node.
@AutoLogged(OperationType.UNLOGGED)
public class AwsResourceImpl implements AwsResource {

    private static final LambdaLogger LOGGER = LambdaLoggerFactory.getLogger(AwsResourceImpl.class);

    static final String INVALID_SETTINGS = "The S3 client settings below are not valid, so the AWS " +
                                           "identity they would use cannot be checked.";
    // Far more than any real S3 client settings, to bound the work an unchecked caller can cause.
    static final int MAX_SETTINGS_LENGTH = 64 * 1024;

    private final Provider<AwsIdentityRules> rulesProvider;
    private final Provider<SecurityContext> securityContextProvider;

    /// Creates the resource. Guice supplies every argument.
    @Inject
    AwsResourceImpl(final Provider<AwsIdentityRules> rulesProvider,
                    final Provider<SecurityContext> securityContextProvider) {
        this.rulesProvider = rulesProvider;
        this.securityContextProvider = securityContextProvider;
    }

    @Override
    public AwsIdentityCheck checkIdentity(final AwsIdentityCheckRequest request) {
        if (request == null || request.getCaller() == null) {
            throw new BadRequestException("A request with a caller is required");
        }
        if (NullSafe.string(request.getS3ClientConfigJson()).length() > MAX_SETTINGS_LENGTH) {
            throw new BadRequestException("The S3 client settings are too long to check");
        }
        if (request.getCaller() == AwsCaller.S3_VOLUME
            && !securityContextProvider.get().hasAppPermission(AppPermission.MANAGE_VOLUMES_PERMISSION)) {
            throw new PermissionException(securityContextProvider.get().getUserRef(),
                    "Only a user who may manage volumes can check an S3 volume's AWS identity");
        }
        final AwsIdentityRules rules = rulesProvider.get();
        return new AwsIdentityCheck(
                rules.isDefaultAllowed(request.getCaller()),
                rules.profilesFor(request.getCaller()),
                findProblems(request));
    }

    // With S3 client settings, also checks the settings, and the older inline credentials when no
    // identity is chosen, adding the warning for a secret key held in the document.
    private List<String> findProblems(final AwsIdentityCheckRequest request) {
        final AwsIdentityRules rules = rulesProvider.get();
        final String json = request.getS3ClientConfigJson();
        if (json == null) {
            return rules.findProblems(request.getIdentity(), request.getCaller());
        }
        final S3ClientConfig s3ClientConfig;
        try {
            s3ClientConfig = NullSafe.isBlankString(json)
                    ? null
                    : JsonUtil.readValue(json, S3ClientConfig.class);
        } catch (final RuntimeException e) {
            LOGGER.debug("findProblems() - unreadable S3 client settings", e);
            return List.of(INVALID_SETTINGS);
        }
        final List<String> problems = new ArrayList<>(
                rules.findS3Problems(s3ClientConfig, request.getIdentity(), request.getCaller()));
        problems.addAll(rules.findS3Warnings(s3ClientConfig, request.getIdentity(), request.getCaller()));
        return List.copyOf(problems);
    }
}

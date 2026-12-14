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

import stroom.aws.common.AwsConfig;
import stroom.aws.common.AwsIdentityResolver;
import stroom.aws.common.AwsIdentityRules;
import stroom.aws.common.shared.AwsIdentity;
import stroom.aws.common.shared.AwsIdentitySource;
import stroom.credentials.api.StoredSecrets;
import stroom.node.api.NodeInfo;
import stroom.security.api.SecurityContext;
import stroom.util.shared.UserRef;

import org.mockito.Mockito;

import java.util.List;

/// AWS identities and identity resolvers for Athena tests.
final class AwsTestIdentities {

    /// The subject ID of the user tests run as.
    static final String SUBJECT_ID = "jbloggs";
    /// The node tests run on.
    static final String NODE_NAME = "node1a";
    /// Stroom's default AWS identity.
    static final AwsIdentity DEFAULT = AwsIdentity.builder()
            .source(AwsIdentitySource.DEFAULT)
            .build();

    private AwsTestIdentities() {
        // Static methods only.
    }

    /// @param credentialName The name of a stored credential.
    /// @return An identity using it.
    static AwsIdentity credential(final String credentialName) {
        return AwsIdentity.builder()
                .source(AwsIdentitySource.CREDENTIAL)
                .credentialName(credentialName)
                .build();
    }

    /// @param storedSecrets The Credentials store.
    /// @return A resolver whose `aws` configuration allows Stroom's default identity and nothing else.
    static AwsIdentityResolver allowingDefault(final StoredSecrets storedSecrets) {
        return resolver(new AwsConfig(true, List.of(), List.of()), storedSecrets);
    }

    /// @param config        The `aws` configuration.
    /// @param storedSecrets The Credentials store.
    /// @return A resolver running as [#SUBJECT_ID] on [#NODE_NAME].
    static AwsIdentityResolver resolver(final AwsConfig config, final StoredSecrets storedSecrets) {
        final SecurityContext securityContext = Mockito.mock(SecurityContext.class);
        Mockito.when(securityContext.getUserRef()).thenReturn(UserRef.builder()
                .uuid("user-uuid")
                .subjectId(SUBJECT_ID)
                .build());
        final NodeInfo nodeInfo = Mockito.mock(NodeInfo.class);
        Mockito.when(nodeInfo.getThisNodeName()).thenReturn(NODE_NAME);
        return new AwsIdentityResolver(new AwsIdentityRules(() -> config), storedSecrets, securityContext, nodeInfo);
    }
}

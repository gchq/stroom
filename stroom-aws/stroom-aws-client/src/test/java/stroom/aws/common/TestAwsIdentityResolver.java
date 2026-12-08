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

package stroom.aws.common;

import stroom.aws.common.shared.AwsCaller;
import stroom.aws.common.shared.AwsIdentity;
import stroom.aws.common.shared.AwsIdentitySource;
import stroom.credentials.api.StoredSecret;
import stroom.credentials.api.StoredSecrets;
import stroom.credentials.shared.AwsKeySecret;
import stroom.credentials.shared.Credential;
import stroom.credentials.shared.CredentialType;
import stroom.credentials.shared.Secret;
import stroom.credentials.shared.UsernamePasswordSecret;
import stroom.node.api.NodeInfo;
import stroom.security.api.SecurityContext;
import stroom.util.shared.PermissionException;
import stroom.util.shared.UserRef;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.Mockito;

import java.util.List;
import java.util.function.Supplier;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class TestAwsIdentityResolver {

    private static final String ROLE = "arn:aws:iam::123456789012:role/StroomAthenaReadOnly";
    private static final AwsKeySecret AWS_KEY = new AwsKeySecret("AKIAEXAMPLE", "s3cret");

    private StoredSecrets storedSecrets;
    private SecurityContext securityContext;
    private AwsIdentityResolver resolver;

    @BeforeEach
    void setUp() {
        storedSecrets = Mockito.mock(StoredSecrets.class);
        securityContext = Mockito.mock(SecurityContext.class);
        final NodeInfo nodeInfo = Mockito.mock(NodeInfo.class);
        Mockito.when(nodeInfo.getThisNodeName()).thenReturn("node1a");
        Mockito.when(securityContext.getUserRef()).thenReturn(UserRef.builder()
                .uuid("user-uuid")
                .subjectId("jbloggs")
                .build());
        final AwsConfig config = new AwsConfig(true, List.of("athena-readonly"), List.of(".*"));
        resolver = new AwsIdentityResolver(
                new AwsIdentityRules(() -> config),
                storedSecrets,
                securityContext,
                nodeInfo);
    }

    @Test
    void credentialIsLookedUpAsTheCurrentUser() {
        Mockito.when(storedSecrets.get("athena-key")).thenReturn(storedSecret("cred-uuid", AWS_KEY));

        final ResolvedAwsIdentity resolved = resolver.resolveAsCurrentUser(credential(), AwsCaller.ATHENA);

        assertThat(resolved.awsKey()).isEqualTo(AWS_KEY);
        assertThat(resolved.credentialUuid()).isEqualTo("cred-uuid");
        assertThat(resolved.roleSessionName()).isEqualTo("stroom-user-jbloggs");
        Mockito.verify(securityContext, Mockito.never()).asProcessingUserResult(Mockito.any());
    }

    @Test
    void credentialIsOnlyLookedUpForAStoredCredential() {
        final AwsIdentity identity = AwsIdentity.builder()
                .source(AwsIdentitySource.PROFILE)
                .profileName("athena-readonly")
                .credentialName("athena-key")
                .build();

        final ResolvedAwsIdentity resolved = resolver.resolveAsCurrentUser(identity, AwsCaller.ATHENA);

        assertThat(resolved.awsKey()).isNull();
        assertThat(resolved.credentialUuid()).isNull();
        // Cleaned of the fields the source does not use.
        assertThat(resolved.identity().getCredentialName()).isNull();
        Mockito.verifyNoInteractions(storedSecrets);
    }

    @Test
    void refusedIdentityIsNotLookedUp() {
        final AwsIdentity identity = AwsIdentity.builder()
                .source(AwsIdentitySource.CREDENTIAL)
                .credentialName("athena-key")
                .roleArn(ROLE)
                .externalId("x")
                .build();

        assertThatThrownBy(() -> resolver.resolveAsCurrentUser(identity, AwsCaller.ATHENA))
                .isInstanceOf(AwsIdentityException.class)
                .extracting(e -> ((AwsIdentityException) e).getProblems())
                .isEqualTo(List.of(AwsIdentityRules.BAD_EXTERNAL_ID));
        Mockito.verifyNoInteractions(storedSecrets);
    }

    @Test
    void permissionRefusedAndMissingCredentialLookTheSame() {
        Mockito.when(storedSecrets.get("athena-key")).thenThrow(new PermissionException(null, "No Use"));
        Mockito.when(storedSecrets.get("missing")).thenReturn(null);

        assertThatThrownBy(() -> resolver.resolveAsCurrentUser(credential(), AwsCaller.ATHENA))
                .isInstanceOf(PermissionException.class)
                .hasMessageContaining("Unable to use credential 'athena-key'. It does not exist, or you do " +
                                      "not have permission to use it.");
        assertThatThrownBy(() -> resolver.resolveAsCurrentUser(
                credential().copy().credentialName("missing").build(), AwsCaller.ATHENA))
                .isInstanceOf(PermissionException.class)
                .hasMessageContaining("Unable to use credential 'missing'. It does not exist");
    }

    @Test
    void credentialMustHoldAnAwsKey() {
        Mockito.when(storedSecrets.get("athena-key"))
                .thenReturn(storedSecret("cred-uuid", new UsernamePasswordSecret("user", "pass")));

        assertThatThrownBy(() -> resolver.resolveAsCurrentUser(credential(), AwsCaller.ATHENA))
                .isInstanceOf(AwsIdentityException.class)
                .hasMessage("Credential 'athena-key' does not hold an AWS access key.");
    }

    /// An expired credential (with stroom.credentials.refuseExpiredCredentials set) is refused as
    /// the identity is, with the expiry message, and an import keeps the identity without it.
    @Test
    void expiredCredentialRefusedAndLeftOutOfAnImport() {
        Mockito.when(storedSecrets.get("athena-key")).thenThrow(new IllegalStateException(
                "Credential 'athena-key' expired at 2026-01-01T00:00:00Z so it can't be used."));

        assertThatThrownBy(() -> resolver.resolveAsCurrentUser(credential(), AwsCaller.ATHENA))
                .isInstanceOf(AwsIdentityException.class)
                .hasMessage("Credential 'athena-key' expired at 2026-01-01T00:00:00Z so it can't be used.");
        assertThatThrownBy(() -> resolver.checkCurrentUserCanUse(credential()))
                .isInstanceOf(AwsIdentityException.class);
        assertThat(resolver.identityToImport(credential(), null, true))
                .isEqualTo(credential().copy().credentialName(null).build());
    }

    /// Saving settings that background work uses later checks the saving user may use the
    /// credential, but not the rules, which only warn on save.
    @Test
    void savingUserMustBeAbleToUseTheCredential() {
        Mockito.when(storedSecrets.get("athena-key")).thenReturn(storedSecret("cred-uuid", AWS_KEY));
        Mockito.when(storedSecrets.get("other-key")).thenThrow(new PermissionException(null, "No Use"));
        Mockito.when(storedSecrets.get("password"))
                .thenReturn(storedSecret("pw-uuid", new UsernamePasswordSecret("user", "pass")));
        final AwsIdentityResolver refusingEverything = new AwsIdentityResolver(
                new AwsIdentityRules(AwsConfig::new), storedSecrets, securityContext, Mockito.mock(NodeInfo.class));

        refusingEverything.checkCurrentUserCanUse(credential().copy().roleArn(ROLE).build());
        assertThatThrownBy(() -> refusingEverything.checkCurrentUserCanUse(
                credential().copy().credentialName("other-key").build()))
                .isInstanceOf(PermissionException.class)
                .hasMessageContaining("Unable to use credential 'other-key'");
        assertThatThrownBy(() -> refusingEverything.checkCurrentUserCanUse(
                credential().copy().credentialName("password").build()))
                .isInstanceOf(AwsIdentityException.class)
                .hasMessage("Credential 'password' does not hold an AWS access key.");
        Mockito.verify(securityContext, Mockito.never()).asProcessingUserResult(Mockito.any());
    }

    /// Use is needed only when the identity, or the settings beside it, change, so a user who may
    /// not use the credential can still save other changes.
    @Test
    void useIsCheckedOnSaveOnlyWhenWhereTheKeyIsSentChanges() {
        final AwsIdentity other = credential().copy().credentialName("other-key").build();

        resolver.checkCurrentUserCanUseIfChanged(other, other, false);
        // Whitespace the screen trims is no change.
        resolver.checkCurrentUserCanUseIfChanged(other, other.copy().roleArn(" ").build(), false);
        Mockito.verifyNoInteractions(storedSecrets);

        assertThatThrownBy(() -> resolver.checkCurrentUserCanUseIfChanged(other, other, true))
                .isInstanceOf(PermissionException.class)
                .hasMessageContaining("Unable to use credential 'other-key'");
        assertThatThrownBy(() -> resolver.checkCurrentUserCanUseIfChanged(other, credential(), false))
                .isInstanceOf(PermissionException.class);
        assertThatThrownBy(() -> resolver.checkCurrentUserCanUseIfChanged(other, null, false))
                .isInstanceOf(PermissionException.class);
    }

    /// A content pack is often imported before its credentials exist, so the import keeps the
    /// identity without a credential the user cannot use, rather than being refused.
    @Test
    void importLeavesOutACredentialTheUserCannotUse() {
        final AwsIdentity other = credential().copy().credentialName("other-key").roleArn(ROLE).build();
        Mockito.when(storedSecrets.get("athena-key")).thenReturn(storedSecret("cred-uuid", AWS_KEY));

        assertThat(resolver.identityToImport(other, null, true))
                .isEqualTo(other.copy().credentialName(null).build());
        assertThat(resolver.identityToImport(other, other, false))
                .as("unchanged, so kept")
                .isSameAs(other);
        assertThat(resolver.identityToImport(credential(), null, true)).isEqualTo(credential());
    }

    @Test
    void identitiesWithoutAStoredCredentialNeedNoUse() {
        resolver.checkCurrentUserCanUse(null);
        resolver.checkCurrentUserCanUse(AwsIdentity.builder().source(AwsIdentitySource.DEFAULT).build());
        resolver.checkCurrentUserCanUse(AwsIdentity.builder().source(AwsIdentitySource.CREDENTIAL).build());
        // A credential name left from another source is not used, so not checked.
        resolver.checkCurrentUserCanUse(AwsIdentity.builder()
                .source(AwsIdentitySource.PROFILE)
                .profileName("p")
                .credentialName("athena-key")
                .build());

        Mockito.verifyNoInteractions(storedSecrets);
    }

    @Test
    void forNodeChecksAsTheCurrentUserButNamesTheSessionAfterTheNode() {
        Mockito.when(storedSecrets.get("athena-key")).thenReturn(storedSecret("cred-uuid", AWS_KEY));

        final ResolvedAwsIdentity resolved = resolver.resolveAsCurrentUserForNode(credential(), AwsCaller.S3);

        assertThat(resolved.roleSessionName()).isEqualTo("stroom-node-node1a");
        Mockito.verify(securityContext, Mockito.never()).asProcessingUserResult(Mockito.any());
    }

    @SuppressWarnings("unchecked")
    @Test
    void backgroundLooksUpAsTheProcessingUser() {
        Mockito.when(storedSecrets.get("athena-key")).thenReturn(storedSecret("cred-uuid", AWS_KEY));
        Mockito.when(securityContext.asProcessingUserResult(Mockito.any()))
                .thenAnswer(invocation -> ((Supplier<Object>) invocation.getArgument(0)).get());

        final ResolvedAwsIdentity resolved = resolver.resolveForBackground(credential(), AwsCaller.S3);

        assertThat(resolved.awsKey()).isEqualTo(AWS_KEY);
        assertThat(resolved.roleSessionName()).isEqualTo("stroom-node-node1a");
        Mockito.verify(securityContext).asProcessingUserResult(Mockito.any());
    }

    @Test
    void sessionNamesThatFitAreKept() {
        final String user = AwsIdentityResolver.USER_SESSION_PREFIX;
        assertThat(AwsIdentityResolver.sessionName(user, "jbloggs@example.org"))
                .isEqualTo("stroom-user-jbloggs@example.org");
        final String longest = "x".repeat(AwsIdentityResolver.MAX_SESSION_NAME_LENGTH - user.length());
        assertThat(AwsIdentityResolver.sessionName(user, longest)).isEqualTo(user + longest);
        assertThat(AwsIdentityResolver.sessionName(user, null)).isEqualTo("stroom-user-");
    }

    /// A user named after a node must not get the node's session name.
    @Test
    void userAndNodeWithTheSameNameGetDifferentSessionNames() {
        assertThat(AwsIdentityResolver.sessionName(AwsIdentityResolver.USER_SESSION_PREFIX, "node1a"))
                .isEqualTo("stroom-user-node1a");
        assertThat(AwsIdentityResolver.sessionName(AwsIdentityResolver.NODE_SESSION_PREFIX, "node1a"))
                .isEqualTo("stroom-node-node1a");
    }

    @Test
    void sessionNamesThatAreChangedGetAHash() {
        final String user = AwsIdentityResolver.USER_SESSION_PREFIX;
        final String cleaned = AwsIdentityResolver.sessionName(user, "CN=Joe Bloggs/O=Org");

        assertThat(cleaned)
                .startsWith("stroom-user-CN=Joe-Bloggs-O=Org-")
                .hasSize("stroom-user-CN=Joe-Bloggs-O=Org-".length() + AwsIdentityResolver.HASH_LENGTH)
                .matches("[\\w+=,.@-]+");
        // Two names that clean to the same text stay apart.
        assertThat(AwsIdentityResolver.sessionName(user, "alice smith"))
                .isNotEqualTo(AwsIdentityResolver.sessionName(user, "alice/smith"))
                .isNotEqualTo(AwsIdentityResolver.sessionName(user, "alice-smith"));
    }

    @Test
    void sessionNamesThatAreCutGetAHash() {
        final String common = "x".repeat(100);
        final String first = AwsIdentityResolver.sessionName(AwsIdentityResolver.USER_SESSION_PREFIX, common + "1");
        final String second = AwsIdentityResolver.sessionName(AwsIdentityResolver.USER_SESSION_PREFIX, common + "2");

        assertThat(first)
                .hasSize(AwsIdentityResolver.MAX_SESSION_NAME_LENGTH)
                .startsWith("stroom-user-xxx");
        assertThat(first).isNotEqualTo(second);
    }

    @Test
    void resolvedIdentityLeavesSecretsOutOfToString() {
        Mockito.when(storedSecrets.get("athena-key"))
                .thenReturn(storedSecret("cred-uuid", new AwsKeySecret("ASIAEXAMPLE", "s3cret", "tok3n")));

        final ResolvedAwsIdentity resolved = resolver.resolveAsCurrentUser(credential(), AwsCaller.ATHENA);

        assertThat(resolved.toString())
                .contains("athena-key")
                .doesNotContain("s3cret")
                .doesNotContain("tok3n");
    }

    @Test
    void poolKeyStandsForTheIdentityNotTheKey() {
        Mockito.when(storedSecrets.get("athena-key")).thenReturn(storedSecret("cred-uuid", AWS_KEY));

        final ResolvedAwsIdentity resolved = resolver.resolveAsCurrentUser(
                credential().copy().roleArn(ROLE).build(), AwsCaller.ATHENA);

        assertThat(resolved.poolKey())
                .extracting(ResolvedAwsIdentity.PoolKey::source,
                        ResolvedAwsIdentity.PoolKey::credentialUuid,
                        ResolvedAwsIdentity.PoolKey::roleArn,
                        ResolvedAwsIdentity.PoolKey::roleSessionName)
                .containsExactly(AwsIdentitySource.CREDENTIAL, "cred-uuid", ROLE, "stroom-user-jbloggs");
        assertThat(resolved.poolKey().awsKey()).isEqualTo(AWS_KEY);
        assertThat(resolved.poolKey().toString()).doesNotContain(AWS_KEY.getSecretAccessKey());
    }

    @Test
    void poolKeyChangesWhenTheCredentialsKeyIsReplaced() {
        Mockito.when(storedSecrets.get("athena-key"))
                .thenReturn(storedSecret("cred-uuid", AWS_KEY))
                .thenReturn(storedSecret("cred-uuid", new AwsKeySecret("AKIAEXAMPLE", "n3wSecret")));

        final ResolvedAwsIdentity before = resolver.resolveAsCurrentUser(credential(), AwsCaller.ATHENA);
        final ResolvedAwsIdentity after = resolver.resolveAsCurrentUser(credential(), AwsCaller.ATHENA);

        assertThat(after.poolKey()).isNotEqualTo(before.poolKey());
    }

    @Test
    void poolKeyHasNoKeyWithoutAStoredCredential() {
        final ResolvedAwsIdentity resolved = resolver.resolveAsCurrentUser(
                AwsIdentity.builder().source(AwsIdentitySource.DEFAULT).build(), AwsCaller.ATHENA);

        assertThat(resolved.poolKey().awsKey()).isNull();
    }

    private static AwsIdentity credential() {
        return AwsIdentity.builder()
                .source(AwsIdentitySource.CREDENTIAL)
                .credentialName("athena-key")
                .build();
    }

    private static StoredSecret storedSecret(final String uuid, final Secret secret) {
        final Credential credential = new Credential(
                uuid, "athena-key", null, null, null, null, CredentialType.AWS_KEY, null, null);
        return new StoredSecret(credential, secret, null);
    }
}

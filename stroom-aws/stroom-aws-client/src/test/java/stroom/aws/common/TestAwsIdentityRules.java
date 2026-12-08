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

import stroom.aws.common.shared.AwsAnonymousCredentials;
import stroom.aws.common.shared.AwsAssumeRole;
import stroom.aws.common.shared.AwsAssumeRoleClientConfig;
import stroom.aws.common.shared.AwsAssumeRoleRequest;
import stroom.aws.common.shared.AwsBasicCredentials;
import stroom.aws.common.shared.AwsCaller;
import stroom.aws.common.shared.AwsCredentials;
import stroom.aws.common.shared.AwsDefaultCredentials;
import stroom.aws.common.shared.AwsEnvironmentVariableCredentials;
import stroom.aws.common.shared.AwsIdentity;
import stroom.aws.common.shared.AwsIdentitySource;
import stroom.aws.common.shared.AwsPolicyDescriptorType;
import stroom.aws.common.shared.AwsProfileCredentials;
import stroom.aws.common.shared.AwsProvidedContext;
import stroom.aws.common.shared.AwsSessionCredentials;
import stroom.aws.common.shared.AwsSystemPropertyCredentials;
import stroom.aws.common.shared.AwsTag;
import stroom.aws.common.shared.AwsWebCredentials;
import stroom.aws.s3.shared.AwsHttpConfig;
import stroom.aws.s3.shared.S3ClientConfig;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;
import org.junit.jupiter.params.provider.NullAndEmptySource;
import org.junit.jupiter.params.provider.ValueSource;

import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;

class TestAwsIdentityRules {

    private static final String ROLE = "arn:aws:iam::123456789012:role/StroomAthenaReadOnly";
    private static final String ROLE_PATTERN = "^arn:aws:iam::123456789012:role/StroomAthena.*$";

    private static AwsIdentityRules rules(final boolean allowDefault,
                                          final List<String> profiles,
                                          final List<String> rolePatterns) {
        final AwsConfig config = new AwsConfig(allowDefault, profiles, rolePatterns);
        return new AwsIdentityRules(() -> config);
    }

    private static AwsIdentityRules nothingAllowed() {
        return rules(false, List.of(), List.of());
    }

    private static AwsIdentityRules everythingAllowed() {
        return rules(true, List.of("athena-readonly"), List.of(ROLE_PATTERN));
    }

    private static AwsIdentity identity(final AwsIdentitySource source) {
        return AwsIdentity.builder()
                .source(source)
                .credentialName("athena-key")
                .profileName("athena-readonly")
                .build();
    }

    // --------------------------------------------------------------------------------
    // Shared identity

    @Test
    void noIdentityIsRefused() {
        assertThat(everythingAllowed().findProblems((AwsIdentity) null, AwsCaller.S3))
                .containsExactly(AwsIdentityRules.NO_SOURCE);
        assertThat(everythingAllowed().findProblems(AwsIdentity.builder().build(), AwsCaller.S3))
                .containsExactly(AwsIdentityRules.NO_SOURCE);
    }

    @ParameterizedTest
    @EnumSource(AwsCaller.class)
    void storedCredentialNeedsNoConfiguration(final AwsCaller caller) {
        assertThat(nothingAllowed().findProblems(identity(AwsIdentitySource.CREDENTIAL), caller))
                .isEmpty();
    }

    @ParameterizedTest
    @ValueSource(strings = {"", "  "})
    void storedCredentialMustBeChosen(final String credentialName) {
        final AwsIdentity identity = AwsIdentity.builder()
                .source(AwsIdentitySource.CREDENTIAL)
                .credentialName(credentialName)
                .build();

        assertThat(nothingAllowed().findProblems(identity, AwsCaller.ATHENA))
                .containsExactly(AwsIdentityRules.NO_CREDENTIAL);
    }

    @Test
    void defaultIdentityTurnedOff() {
        assertThat(nothingAllowed().findProblems(identity(AwsIdentitySource.DEFAULT), AwsCaller.ATHENA))
                .containsExactly(AwsIdentityRules.DEFAULT_TURNED_OFF);
        assertThat(everythingAllowed().findProblems(identity(AwsIdentitySource.DEFAULT), AwsCaller.ATHENA))
                .isEmpty();
    }

    @Test
    void noProfilesAllowed() {
        assertThat(nothingAllowed().findProblems(identity(AwsIdentitySource.PROFILE), AwsCaller.ATHENA))
                .containsExactly(AwsIdentityRules.NO_PROFILES_ALLOWED);
    }

    @Test
    void profileNotListed() {
        final AwsIdentityRules rules = rules(false, List.of("other"), List.of());

        assertThat(rules.findProblems(identity(AwsIdentitySource.PROFILE), AwsCaller.ATHENA))
                .containsExactly("The profile 'athena-readonly' is not in aws.allowedProfiles. AWS calls will " +
                                 "fail until an administrator adds it.");
    }

    @Test
    void profileNamesMatchExactlyAfterTrimming() {
        final AwsIdentity identity = AwsIdentity.builder()
                .source(AwsIdentitySource.PROFILE)
                .profileName(" athena-readonly ")
                .build();

        assertThat(everythingAllowed().findProblems(identity, AwsCaller.ATHENA)).isEmpty();
        assertThat(rules(false, List.of("athena"), List.of()).findProblems(identity, AwsCaller.ATHENA))
                .hasSize(1);
    }

    @Test
    void profileMustBeNamed() {
        final AwsIdentity identity = AwsIdentity.builder()
                .source(AwsIdentitySource.PROFILE)
                .build();

        assertThat(everythingAllowed().findProblems(identity, AwsCaller.ATHENA))
                .containsExactly(AwsIdentityRules.NO_PROFILE_NAME);
    }

    @Test
    void anonymousOnlyForS3() {
        final AwsIdentity identity = identity(AwsIdentitySource.ANONYMOUS);

        assertThat(nothingAllowed().findProblems(identity, AwsCaller.S3)).isEmpty();
        assertThat(nothingAllowed().findProblems(identity, AwsCaller.ATHENA))
                .containsExactly(AwsIdentityRules.ANONYMOUS_FOR_ATHENA);
    }

    @Test
    void anonymousIgnoresRole() {
        final AwsIdentity identity = identity(AwsIdentitySource.ANONYMOUS)
                .copy()
                .roleArn(ROLE)
                .externalId("x")
                .build();

        assertThat(nothingAllowed().findProblems(identity, AwsCaller.S3)).isEmpty();
    }

    @Test
    void noRolesAllowed() {
        final AwsIdentity identity = identity(AwsIdentitySource.CREDENTIAL).copy().roleArn(ROLE).build();

        assertThat(nothingAllowed().findProblems(identity, AwsCaller.ATHENA))
                .containsExactly(AwsIdentityRules.NO_ROLES_ALLOWED);
    }

    @Test
    void roleMustMatchAPattern() {
        final String otherRole = "arn:aws:iam::123456789012:role/Admin";
        final AwsIdentity identity = identity(AwsIdentitySource.CREDENTIAL).copy().roleArn(otherRole).build();

        assertThat(everythingAllowed().findProblems(identity, AwsCaller.ATHENA))
                .containsExactly("The role '" + otherRole + "' does not match any pattern in " +
                                 "aws.allowedRoleArns. Ask an administrator to allow it.");
        assertThat(everythingAllowed().findProblems(
                identity.copy().roleArn(ROLE).build(), AwsCaller.ATHENA))
                .isEmpty();
    }

    @Test
    void patternMustMatchTheWholeArn() {
        final AwsIdentityRules rules = rules(false, List.of(), List.of("role/StroomAthena"));
        final AwsIdentity identity = identity(AwsIdentitySource.CREDENTIAL).copy().roleArn(ROLE).build();

        assertThat(rules.findProblems(identity, AwsCaller.ATHENA)).hasSize(1);
    }

    @Test
    void badPatternAllowsNothingButOthersStillWork() {
        final AwsIdentityRules rules = rules(false, List.of(), List.of("(((", ROLE_PATTERN));
        final AwsIdentity identity = identity(AwsIdentitySource.CREDENTIAL).copy().roleArn(ROLE).build();

        assertThat(rules.findProblems(identity, AwsCaller.ATHENA)).isEmpty();
        assertThat(rules(false, List.of(), List.of("(((")).findProblems(identity, AwsCaller.ATHENA))
                .hasSize(1);
    }

    @Test
    void roleAddsToBaseIdentityProblems() {
        final AwsIdentity identity = identity(AwsIdentitySource.DEFAULT).copy().roleArn(ROLE).build();

        assertThat(nothingAllowed().findProblems(identity, AwsCaller.ATHENA))
                .containsExactly(AwsIdentityRules.DEFAULT_TURNED_OFF, AwsIdentityRules.NO_ROLES_ALLOWED);
    }

    @Test
    void externalIdNeedsARole() {
        final AwsIdentity identity = identity(AwsIdentitySource.CREDENTIAL).copy().externalId("ext-1").build();

        assertThat(everythingAllowed().findProblems(identity, AwsCaller.ATHENA))
                .containsExactly(AwsIdentityRules.EXTERNAL_ID_WITHOUT_ROLE);
    }

    @ParameterizedTest
    @ValueSource(strings = {"a", "has space", "has*star"})
    void externalIdCharactersAndLength(final String externalId) {
        final AwsIdentity identity = identity(AwsIdentitySource.CREDENTIAL)
                .copy()
                .roleArn(ROLE)
                .externalId(externalId)
                .build();

        assertThat(everythingAllowed().findProblems(identity, AwsCaller.ATHENA))
                .containsExactly(AwsIdentityRules.BAD_EXTERNAL_ID);
    }

    @Test
    void externalIdLimits() {
        final AwsIdentity identity = identity(AwsIdentitySource.CREDENTIAL).copy().roleArn(ROLE).build();

        assertThat(everythingAllowed().findProblems(
                identity.copy().externalId("ab").build(), AwsCaller.ATHENA))
                .isEmpty();
        assertThat(everythingAllowed().findProblems(
                identity.copy().externalId("Stroom_+=,.@:/-1").build(), AwsCaller.ATHENA))
                .isEmpty();
        assertThat(everythingAllowed().findProblems(
                identity.copy().externalId("x".repeat(1224)).build(), AwsCaller.ATHENA))
                .isEmpty();
        assertThat(everythingAllowed().findProblems(
                identity.copy().externalId("x".repeat(1225)).build(), AwsCaller.ATHENA))
                .containsExactly(AwsIdentityRules.BAD_EXTERNAL_ID);
    }

    @Test
    void fieldsOfOtherSourcesAreIgnored() {
        final AwsIdentity identity = AwsIdentity.builder()
                .source(AwsIdentitySource.CREDENTIAL)
                .credentialName("athena-key")
                // Not allowed, but not used by a stored credential.
                .profileName("not-allowed")
                .build();

        assertThat(nothingAllowed().findProblems(identity, AwsCaller.ATHENA)).isEmpty();
    }

    @Test
    void cleanKeepsOnlyTheSourcesFields() {
        final AwsIdentity identity = AwsIdentity.builder()
                .source(AwsIdentitySource.PROFILE)
                .credentialName("athena-key")
                .profileName(" athena-readonly ")
                .roleArn(" " + ROLE + " ")
                .externalId("  ")
                .build();

        assertThat(AwsIdentityRules.clean(identity))
                .isEqualTo(AwsIdentity.builder()
                        .source(AwsIdentitySource.PROFILE)
                        .profileName("athena-readonly")
                        .roleArn(ROLE)
                        .build());
        assertThat(AwsIdentityRules.clean(null)).isNull();
    }

    // --------------------------------------------------------------------------------
    // Older inline form

    @Test
    void inlineDefaultChainIsTheDefaultIdentity() {
        final List<AwsCredentials> serverIdentities = List.of(
                new AwsDefaultCredentials(),
                new AwsEnvironmentVariableCredentials(),
                new AwsSystemPropertyCredentials());
        assertThat(nothingAllowed().findProblems((AwsCredentials) null, null))
                .containsExactly(AwsIdentityRules.DEFAULT_TURNED_OFF);
        for (final AwsCredentials credentials : serverIdentities) {
            assertThat(nothingAllowed().findProblems(credentials, null))
                    .containsExactly(AwsIdentityRules.DEFAULT_TURNED_OFF);
            assertThat(everythingAllowed().findProblems(credentials, null)).isEmpty();
        }
    }

    @Test
    void inlineKeysAndAnonymousAreAllowed() {
        assertThat(nothingAllowed().findProblems(new AwsBasicCredentials("AKIA", "secret"), null)).isEmpty();
        assertThat(nothingAllowed().findProblems(
                new AwsSessionCredentials("ASIA", "secret", "token"), null)).isEmpty();
        assertThat(nothingAllowed().findProblems(new AwsAnonymousCredentials(), null)).isEmpty();
    }

    @Test
    void inlineProfileIsChecked() {
        assertThat(nothingAllowed().findProblems(new AwsProfileCredentials("athena-readonly", null), null))
                .containsExactly(AwsIdentityRules.NO_PROFILES_ALLOWED);
        assertThat(everythingAllowed().findProblems(new AwsProfileCredentials("athena-readonly", null), null))
                .isEmpty();
    }

    @Test
    void inlineProfileWithNoNameIsTheDefaultIdentity() {
        assertThat(nothingAllowed().findProblems(new AwsProfileCredentials(null, null), null))
                .containsExactly(AwsIdentityRules.DEFAULT_TURNED_OFF);
    }

    @Test
    void inlineFilePathsAreRefused() {
        assertThat(everythingAllowed().findProblems(
                new AwsProfileCredentials("athena-readonly", "/etc/aws/credentials"), null))
                .containsExactly(AwsIdentityRules.PROFILE_FILE_REFUSED);
        assertThat(everythingAllowed().findProblems(webCredentials(ROLE, "/var/run/token"), null))
                .containsExactly(AwsIdentityRules.TOKEN_FILE_REFUSED);
    }

    /// A chosen session name could copy a user's Athena session name, and IAM can grant on it.
    @Test
    void inlineWebIdentitySessionNameIsRefused() {
        assertThat(everythingAllowed().findProblems(
                new AwsWebCredentials(ROLE, "stroom-jbloggs", null, null, null, null, null), null))
                .containsExactly(AwsIdentityRules.WEB_SESSION_NAME_REFUSED);
    }

    @Test
    void inlineWebIdentityIsTheDefaultIdentityAndItsRoleIsChecked() {
        assertThat(nothingAllowed().findProblems(webCredentials(ROLE, null), null))
                .containsExactly(AwsIdentityRules.DEFAULT_TURNED_OFF, AwsIdentityRules.NO_ROLES_ALLOWED);
        assertThat(everythingAllowed().findProblems(webCredentials(ROLE, null), null)).isEmpty();
        assertThat(rules(true, List.of(), List.of()).findProblems(webCredentials(null, null), null)).isEmpty();
    }

    @Test
    void inlineAssumeRoleIsChecked() {
        final AwsAssumeRole assumeRole = assumeRole(ROLE, null);
        final AwsBasicCredentials keys = new AwsBasicCredentials("AKIA", "secret");

        assertThat(nothingAllowed().findProblems(keys, assumeRole))
                .containsExactly(AwsIdentityRules.NO_ROLES_ALLOWED);
        assertThat(everythingAllowed().findProblems(keys, assumeRole)).isEmpty();
    }

    /// Without a role ARN the SDK would fail at the first AWS call, so it is said before then.
    @ParameterizedTest
    @NullAndEmptySource
    @ValueSource(strings = {"  "})
    void inlineAssumeRoleNeedsARoleArn(final String roleArn) {
        assertThat(everythingAllowed().findProblems(new AwsBasicCredentials("AKIA", "secret"),
                assumeRole(roleArn, null)))
                .containsExactly(AwsIdentityRules.NO_INLINE_ROLE_ARN);
    }

    @Test
    void inlineStsClientCredentialsAreChecked() {
        final AwsAssumeRole assumeRole = assumeRole(ROLE, new AwsProfileCredentials("other", null));
        final AwsBasicCredentials keys = new AwsBasicCredentials("AKIA", "secret");

        assertThat(everythingAllowed().findProblems(keys, assumeRole))
                .containsExactly("The profile 'other' is not in aws.allowedProfiles. AWS calls will fail " +
                                 "until an administrator adds it.");
    }

    @Test
    void inlineProblemsAreNotRepeated() {
        final AwsAssumeRole assumeRole = assumeRole(ROLE, new AwsDefaultCredentials());

        assertThat(rules(false, List.of(), List.of(ROLE_PATTERN)).findProblems(new AwsDefaultCredentials(),
                assumeRole))
                .containsExactly(AwsIdentityRules.DEFAULT_TURNED_OFF);
    }

    @Test
    void inlineOuterCredentialsAreNotCheckedWhenTheStsClientHasItsOwn() {
        // The factory assumes the role with the STS client's keys and never uses the default chain.
        final AwsAssumeRole assumeRole = assumeRole(ROLE, new AwsBasicCredentials("AKIA", "secret"));

        assertThat(rules(false, List.of(), List.of(ROLE_PATTERN)).findProblems(null, assumeRole)).isEmpty();
    }

    @Test
    void inlineStsClientCredentialsAreNotCheckedWithoutARoleRequest() {
        final AwsAssumeRole assumeRole = new AwsAssumeRole(
                new AwsAssumeRoleClientConfig(new AwsDefaultCredentials(), null, null),
                null);

        assertThat(nothingAllowed().findProblems(new AwsBasicCredentials("AKIA", "secret"), assumeRole))
                .isEmpty();
    }

    @Test
    void inlineStsEndpointIsRefusedWithTheServersIdentity() {
        final AwsIdentityRules rules = everythingAllowed();
        final String endpoint = "https://sts.example.org";

        assertThat(rules.findProblems(new AwsDefaultCredentials(), assumeRole(ROLE, null, endpoint)))
                .containsExactly(AwsIdentityRules.STS_ENDPOINT_REFUSED);
        assertThat(rules.findProblems(new AwsBasicCredentials("AKIA", "secret"),
                assumeRole(ROLE, new AwsProfileCredentials("athena-readonly", null), endpoint)))
                .containsExactly(AwsIdentityRules.STS_ENDPOINT_REFUSED);
        assertThat(rules.findProblems(null,
                assumeRole(ROLE, new AwsBasicCredentials("AKIA", "secret"), endpoint)))
                .isEmpty();
    }

    @Test
    void inlineRequestFieldsThatCanWidenARoleAreRefused() {
        final AwsAssumeRoleRequest request = new AwsAssumeRoleRequest(
                ROLE,
                "session",
                List.of(new AwsPolicyDescriptorType("arn:aws:iam::aws:policy/ReadOnlyAccess")),
                "{}",
                900,
                List.of(new AwsTag("team", "secops")),
                List.of("team"),
                "ext-1",
                null,
                null,
                "someone",
                List.of(new AwsProvidedContext("arn:aws:iam::aws:contextProvider/IdentityCenter", "x")));

        assertThat(everythingAllowed().findProblems(new AwsBasicCredentials("AKIA", "secret"),
                new AwsAssumeRole(null, request)))
                .containsExactly(
                        AwsIdentityRules.wideningField("roleSessionName"),
                        AwsIdentityRules.wideningField("tags"),
                        AwsIdentityRules.wideningField("transitiveTagKeys"),
                        AwsIdentityRules.wideningField("sourceIdentity"),
                        AwsIdentityRules.wideningField("providedContexts"));
    }

    @Test
    void inlineRequestFieldsThatOnlyNarrowARoleAreAllowed() {
        final AwsAssumeRoleRequest request = new AwsAssumeRoleRequest(
                ROLE,
                " ",
                List.of(new AwsPolicyDescriptorType("arn:aws:iam::aws:policy/ReadOnlyAccess")),
                "{}",
                900,
                List.of(),
                List.of(),
                "ext-1",
                null,
                null,
                " ",
                List.of());

        assertThat(everythingAllowed().findProblems(new AwsBasicCredentials("AKIA", "secret"),
                new AwsAssumeRole(null, request)))
                .isEmpty();
    }

    @Test
    void inlineSecretKeysGiveAWarning() {
        final AwsIdentityRules rules = nothingAllowed();

        assertThat(rules.findWarnings(new AwsBasicCredentials("AKIA", "secret"), null))
                .containsExactly(AwsIdentityRules.INLINE_SECRET_KEY);
        assertThat(rules.findWarnings(new AwsSessionCredentials("ASIA", "secret", "token"), null))
                .containsExactly(AwsIdentityRules.INLINE_SECRET_KEY);
        assertThat(rules.findWarnings(null,
                assumeRole(ROLE, new AwsBasicCredentials("AKIA", "secret"))))
                .containsExactly(AwsIdentityRules.INLINE_SECRET_KEY);
        assertThat(rules.findWarnings(new AwsProfileCredentials("p", null), null)).isEmpty();
        assertThat(rules.findWarnings(null, null)).isEmpty();
    }

    // --------------------------------------------------------------------------------
    // S3 Config documents and S3 volumes

    @Test
    void s3IdentityIsCheckedAndInlineSettingsAreIgnored() {
        final S3ClientConfig withInlineKey = S3ClientConfig.builder()
                .credentials(new AwsDefaultCredentials())
                .build();

        assertThat(nothingAllowed().findS3Problems(S3ClientConfig.builder().build(),
                identity(AwsIdentitySource.DEFAULT), AwsCaller.S3))
                .containsExactly(AwsIdentityRules.DEFAULT_TURNED_OFF);
        assertThat(nothingAllowed().findS3Problems(null, identity(AwsIdentitySource.ANONYMOUS), AwsCaller.S3))
                .isEmpty();
        // The inline default chain is not checked, as the identity is used instead, but the two
        // together are refused.
        assertThat(nothingAllowed().findS3Problems(withInlineKey, identity(AwsIdentitySource.CREDENTIAL), AwsCaller.S3))
                .containsExactly(AwsIdentityRules.BOTH_FORMS);
    }

    @Test
    void s3BothFormsAreRefusedForAnAssumeRoleToo() {
        final S3ClientConfig config = S3ClientConfig.builder()
                .assumeRole(assumeRole(ROLE, null))
                .build();

        assertThat(everythingAllowed().findS3Problems(config, identity(AwsIdentitySource.CREDENTIAL), AwsCaller.S3))
                .containsExactly(AwsIdentityRules.BOTH_FORMS);
    }

    @Test
    void s3WithoutIdentityChecksTheInlineSettings() {
        assertThat(nothingAllowed().findS3Problems(S3ClientConfig.builder().build(), null, AwsCaller.S3))
                .containsExactly(AwsIdentityRules.DEFAULT_TURNED_OFF);
        assertThat(nothingAllowed().findS3Problems(null, null, AwsCaller.S3))
                .containsExactly(AwsIdentityRules.DEFAULT_TURNED_OFF);
        assertThat(nothingAllowed().findS3Problems(S3ClientConfig.builder()
                .credentials(new AwsBasicCredentials("AKIA", "secret"))
                .build(), null, AwsCaller.S3)).isEmpty();
    }

    /// A request signed with the server's identity, sent to another host, could be replayed to AWS.
    @Test
    void s3EndpointOverrideIsRefusedWithTheServersIdentity() {
        final String endpoint = "https://minio.example.org";
        final AwsIdentityRules rules = everythingAllowed();
        final S3ClientConfig withEndpoint = S3ClientConfig.builder()
                .endpointOverride(endpoint)
                .build();

        assertThat(rules.findS3Problems(withEndpoint, identity(AwsIdentitySource.DEFAULT), AwsCaller.S3))
                .containsExactly(AwsIdentityRules.S3_ENDPOINT_REFUSED);
        assertThat(rules.findS3Problems(withEndpoint, identity(AwsIdentitySource.PROFILE), AwsCaller.S3))
                .containsExactly(AwsIdentityRules.S3_ENDPOINT_REFUSED);
        assertThat(rules.findS3Problems(withEndpoint, identity(AwsIdentitySource.CREDENTIAL), AwsCaller.S3)).isEmpty();
        assertThat(rules.findS3Problems(withEndpoint, identity(AwsIdentitySource.ANONYMOUS), AwsCaller.S3)).isEmpty();
        // Inline: the default chain, a profile, and a role assumed with them, are the server's.
        assertThat(rules.findS3Problems(withEndpoint, null, AwsCaller.S3))
                .containsExactly(AwsIdentityRules.S3_ENDPOINT_REFUSED);
        assertThat(rules.findS3Problems(withEndpoint.copy()
                .credentials(new AwsProfileCredentials("athena-readonly", null))
                .build(), null, AwsCaller.S3))
                .containsExactly(AwsIdentityRules.S3_ENDPOINT_REFUSED);
        assertThat(rules.findS3Problems(withEndpoint.copy()
                .assumeRole(assumeRole(ROLE, null))
                .build(), null, AwsCaller.S3))
                .containsExactly(AwsIdentityRules.S3_ENDPOINT_REFUSED);
        // A key in the document, or a role assumed with one, is not the server's.
        assertThat(rules.findS3Problems(withEndpoint.copy()
                .credentials(new AwsBasicCredentials("AKIA", "secret"))
                .build(), null, AwsCaller.S3)).isEmpty();
        assertThat(rules.findS3Problems(withEndpoint.copy()
                .assumeRole(assumeRole(ROLE, new AwsBasicCredentials("AKIA", "secret")))
                .build(), null, AwsCaller.S3)).isEmpty();
        assertThat(rules.findS3Problems(withEndpoint.copy()
                .credentials(new AwsAnonymousCredentials())
                .build(), null, AwsCaller.S3)).isEmpty();
    }

    @Test
    void s3EndpointWithARoleAssumedWithTheServersIdentity() {
        final String endpoint = "https://minio.example.org";
        final AwsIdentityRules rules = everythingAllowed();

        // The role is assumed with the STS client's own credentials, here the server's identity,
        // although the outer credentials are a key.
        assertThat(rules.findS3Problems(S3ClientConfig.builder()
                .endpointOverride(endpoint)
                .credentials(new AwsBasicCredentials("AKIA", "secret"))
                .assumeRole(assumeRole(ROLE, new AwsDefaultCredentials()))
                .build(), null, AwsCaller.S3))
                .contains(AwsIdentityRules.S3_ENDPOINT_REFUSED);
        // A stored credential assuming a role is not the server's identity.
        assertThat(rules.findS3Problems(S3ClientConfig.builder()
                .endpointOverride(endpoint)
                .build(), AwsIdentity.builder()
                .source(AwsIdentitySource.CREDENTIAL)
                .credentialName("athena-key")
                .roleArn(ROLE)
                .build(), AwsCaller.S3)).isEmpty();
    }

    /// Trusting all certificates lets anyone on the way read, and replay, signed requests.
    @Test
    void s3TrustAllIsRefusedWithTheServersIdentity() {
        final S3ClientConfig trustAll = S3ClientConfig.builder()
                .httpConfiguration(new AwsHttpConfig(null, true, null))
                .build();
        final S3ClientConfig checked = S3ClientConfig.builder()
                .httpConfiguration(new AwsHttpConfig(null, false, null))
                .build();
        final AwsIdentityRules rules = everythingAllowed();

        assertThat(rules.findS3Problems(trustAll, identity(AwsIdentitySource.DEFAULT), AwsCaller.S3))
                .containsExactly(AwsIdentityRules.S3_TRUST_ALL_REFUSED);
        assertThat(rules.findS3Problems(trustAll, identity(AwsIdentitySource.PROFILE), AwsCaller.S3))
                .containsExactly(AwsIdentityRules.S3_TRUST_ALL_REFUSED);
        assertThat(rules.findS3Problems(trustAll, null, AwsCaller.S3))
                .containsExactly(AwsIdentityRules.S3_TRUST_ALL_REFUSED);
        assertThat(rules.findS3Problems(trustAll, identity(AwsIdentitySource.CREDENTIAL), AwsCaller.S3)).isEmpty();
        assertThat(rules.findS3Problems(checked, identity(AwsIdentitySource.DEFAULT), AwsCaller.S3)).isEmpty();
    }

    @Test
    void s3BlankEndpointOverrideIsUnset() {
        assertThat(everythingAllowed().findS3Problems(S3ClientConfig.builder()
                .endpointOverride(" ")
                .build(), identity(AwsIdentitySource.DEFAULT), AwsCaller.S3)).isEmpty();
    }

    @Test
    void s3SecretKeyWarningOnlyWithoutIdentity() {
        final S3ClientConfig withKey = S3ClientConfig.builder()
                .credentials(new AwsBasicCredentials("AKIA", "secret"))
                .build();

        assertThat(nothingAllowed().findS3Warnings(withKey, null, AwsCaller.S3))
                .containsExactly(AwsIdentityRules.INLINE_SECRET_KEY);
        assertThat(nothingAllowed().findS3Warnings(withKey, identity(AwsIdentitySource.CREDENTIAL), AwsCaller.S3))
                .isEmpty();
        assertThat(nothingAllowed().findS3Warnings(null, null, AwsCaller.S3)).isEmpty();
    }

    /// Settings with no key of their own sign with the server's identity, which nothing in them
    /// names, so a warning says so when it is allowed. When it is not, a problem says so instead.
    @Test
    void s3SettingsWithoutAKeyWarnThatTheServersIdentityIsUsed() {
        final S3ClientConfig noKey = S3ClientConfig.builder()
                .region("eu-west-2")
                .build();
        final S3ClientConfig roleAssumedWithTheServersIdentity = S3ClientConfig.builder()
                .credentials(new AwsBasicCredentials("AKIA", "secret"))
                .assumeRole(assumeRole(ROLE, new AwsDefaultCredentials()))
                .build();
        final S3ClientConfig anonymous = S3ClientConfig.builder()
                .credentials(new AwsAnonymousCredentials())
                .build();

        assertThat(everythingAllowed().findS3Warnings(noKey, null, AwsCaller.S3))
                .containsExactly(AwsIdentityRules.S3_SETTINGS_USE_SERVER_IDENTITY);
        assertThat(everythingAllowed().findS3Warnings(roleAssumedWithTheServersIdentity, null, AwsCaller.S3))
                .contains(AwsIdentityRules.S3_SETTINGS_USE_SERVER_IDENTITY);
        assertThat(everythingAllowed().findS3Warnings(anonymous, null, AwsCaller.S3)).isEmpty();
        assertThat(everythingAllowed().findS3Warnings(noKey, identity(AwsIdentitySource.DEFAULT), AwsCaller.S3))
                .isEmpty();
        assertThat(nothingAllowed().findS3Warnings(noKey, null, AwsCaller.S3)).isEmpty();
        assertThat(nothingAllowed().findS3Problems(noKey, null, AwsCaller.S3)).isNotEmpty();
    }

    /// Only a user who may manage volumes can change one, so the allow lists do not apply to
    /// volumes, but every other rule does.
    @Test
    void s3VolumeIsNotLimitedByTheAllowLists() {
        final S3ClientConfig noKey = S3ClientConfig.builder().region("eu-west-2").build();
        final AwsIdentity profileWithRole = identity(AwsIdentitySource.PROFILE).copy()
                .profileName("anything")
                .roleArn("arn:aws:iam::123456789012:role/Anything")
                .build();

        assertThat(nothingAllowed().findS3Problems(noKey, null, AwsCaller.S3_VOLUME)).isEmpty();
        assertThat(nothingAllowed().findS3Problems(noKey, identity(AwsIdentitySource.DEFAULT),
                AwsCaller.S3_VOLUME)).isEmpty();
        assertThat(nothingAllowed().findS3Problems(noKey, profileWithRole, AwsCaller.S3_VOLUME)).isEmpty();
        assertThat(nothingAllowed().findS3Problems(noKey.copy()
                .assumeRole(assumeRole(ROLE, new AwsProfileCredentials("other", null)))
                .build(), null, AwsCaller.S3_VOLUME)).isEmpty();
        // As for documents, the settings' own warning still says the server's identity is used.
        assertThat(nothingAllowed().findS3Warnings(noKey, null, AwsCaller.S3_VOLUME))
                .containsExactly(AwsIdentityRules.S3_SETTINGS_USE_SERVER_IDENTITY);
        assertThat(nothingAllowed().isDefaultAllowed(AwsCaller.S3_VOLUME)).isTrue();
        assertThat(nothingAllowed().isDefaultAllowed(AwsCaller.S3)).isFalse();
    }

    /// The rules that protect the server's identity from a replayed request still apply to volumes.
    @Test
    void s3VolumeStillRefusesFilesEndpointsAndTrustAll() {
        final S3ClientConfig noKey = S3ClientConfig.builder().region("eu-west-2").build();

        assertThat(nothingAllowed().findS3Problems(noKey.copy()
                .endpointOverride("https://elsewhere.example.com")
                .build(), identity(AwsIdentitySource.DEFAULT), AwsCaller.S3_VOLUME))
                .containsExactly(AwsIdentityRules.S3_ENDPOINT_REFUSED);
        assertThat(nothingAllowed().findS3Problems(noKey.copy()
                .credentials(new AwsProfileCredentials("p", "/etc/aws/credentials"))
                .build(), null, AwsCaller.S3_VOLUME))
                .containsExactly(AwsIdentityRules.PROFILE_FILE_REFUSED);
        assertThat(nothingAllowed().findProblems(AwsIdentity.builder().source(AwsIdentitySource.CREDENTIAL).build(),
                AwsCaller.S3_VOLUME))
                .containsExactly(AwsIdentityRules.NO_CREDENTIAL);
    }

    private static AwsWebCredentials webCredentials(final String roleArn, final String tokenFile) {
        return new AwsWebCredentials(roleArn, null, tokenFile, null, null, null, null);
    }

    private static AwsAssumeRole assumeRole(final String roleArn, final AwsCredentials stsCredentials) {
        return assumeRole(roleArn, stsCredentials, null);
    }

    private static AwsAssumeRole assumeRole(final String roleArn,
                                            final AwsCredentials stsCredentials,
                                            final String endpointOverride) {
        final AwsAssumeRoleRequest request = new AwsAssumeRoleRequest(
                roleArn, null, null, null, null, null, null, null, null, null, null, null);
        final AwsAssumeRoleClientConfig clientConfig = stsCredentials == null && endpointOverride == null
                ? null
                : new AwsAssumeRoleClientConfig(stsCredentials, null, endpointOverride);
        return new AwsAssumeRole(clientConfig, request);
    }
}

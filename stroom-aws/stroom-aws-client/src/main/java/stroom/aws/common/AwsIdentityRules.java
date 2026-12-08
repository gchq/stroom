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
import stroom.aws.common.shared.AwsProfileCredentials;
import stroom.aws.common.shared.AwsSessionCredentials;
import stroom.aws.common.shared.AwsSystemPropertyCredentials;
import stroom.aws.common.shared.AwsWebCredentials;
import stroom.aws.s3.shared.AwsHttpConfig;
import stroom.aws.s3.shared.S3ClientConfig;
import stroom.util.logging.LambdaLogger;
import stroom.util.logging.LambdaLoggerFactory;
import stroom.util.logging.LogUtil;
import stroom.util.shared.NullSafe;

import jakarta.inject.Inject;
import jakarta.inject.Provider;
import jakarta.inject.Singleton;
import software.amazon.awssdk.profiles.ProfileFile;

import java.util.ArrayList;
import java.util.Collection;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;
import java.util.regex.Pattern;
import java.util.regex.PatternSyntaxException;

/// Checks AWS identities against the `aws` configuration: whether Stroom's default identity, a
/// profile or a role may be used, and whether the identity's own settings are complete.
///
/// The checks are made on every use, so a change to the configuration applies to the next AWS call,
/// and by the identity screens, which show the same messages as warnings.
@Singleton
public class AwsIdentityRules {

    private static final LambdaLogger LOGGER = LambdaLoggerFactory.getLogger(AwsIdentityRules.class);

    static final String DEFAULT_TURNED_OFF = "Stroom's default AWS identity is turned off. AWS calls will " +
                                             "fail until an administrator turns on aws.allowDefaultCredentials.";
    static final String NO_PROFILES_ALLOWED = "No AWS profiles are allowed. An administrator must add the " +
                                              "profile to aws.allowedProfiles.";
    static final String NO_ROLES_ALLOWED = "Assuming a role is turned off. An administrator must add a " +
                                           "pattern to aws.allowedRoleArns.";
    static final String BAD_EXTERNAL_ID = "The external ID may only hold letters, digits and +=,.@:/- and be " +
                                          "2 to 1,224 characters long.";
    static final String NO_INLINE_ROLE_ARN = "The S3 client settings have an assumeRole request with no " +
                                             "roleArn. Set assumeRole.request.roleArn, or remove assumeRole.";
    static final String EXTERNAL_ID_WITHOUT_ROLE = "An external ID is only used when assuming a role. Enter a " +
                                                   "role ARN or clear the external ID.";
    static final String NO_CREDENTIAL = "Choose a credential holding an AWS access key.";
    static final String NO_PROFILE_NAME = "Choose an AWS profile.";
    static final String NO_SOURCE = "Choose an AWS identity.";
    static final String ANONYMOUS_FOR_ATHENA = "Athena cannot be used without credentials. Choose another " +
                                               "AWS identity.";
    static final String PROFILE_FILE_REFUSED = "An S3 configuration may not name a file on the Stroom server, " +
                                               "so profileFilePath is refused. Remove it and add the profile " +
                                               "to the server's AWS config files.";
    static final String TOKEN_FILE_REFUSED = "An S3 configuration may not name a file on the Stroom server, " +
                                             "so webIdentityTokenFile is refused. Remove it to use the " +
                                             "server's own web identity token.";
    static final String WEB_SESSION_NAME_REFUSED = "An S3 configuration may not set roleSessionName, as IAM " +
                                                   "policies can grant access on it and it could copy a " +
                                                   "user's. Remove it: Stroom names the session itself.";
    static final String STS_ENDPOINT_REFUSED = "An S3 configuration may not set " +
                                               "assumeRole.clientConfig.endpointOverride when the STS client " +
                                               "uses the server's own AWS identity. Remove it, or give the " +
                                               "STS client its own credentials.";
    /// Why a document with both an AWS identity and the older inline settings is refused.
    public static final String BOTH_FORMS = "An S3 configuration may not set credentials or assumeRole in its " +
                                     "settings when an AWS identity is chosen. Remove them from the settings.";
    static final String S3_ENDPOINT_REFUSED = "An S3 configuration may not set endpointOverride when its " +
                                              "requests are signed with the server's own AWS identity or an " +
                                              "AWS profile, as they would go to another host. Remove it, or " +
                                              "use a stored credential.";
    static final String S3_TRUST_ALL_REFUSED = "An S3 configuration may not set " +
                                               "httpConfiguration.trustAllCertificatesEnabled when its " +
                                               "requests are signed with the server's own AWS identity or an " +
                                               "AWS profile, as anyone on the way could read them. Remove it, " +
                                               "or use a stored credential.";
    static final String S3_SETTINGS_USE_SERVER_IDENTITY = "These S3 settings hold no access key of their " +
                                                          "own, so requests are signed with the " +
                                                          "server's own AWS identity or an AWS profile " +
                                                          "on it.";
    static final String INLINE_SECRET_KEY = "This AWS secret key is stored in the document, where anyone who " +
                                            "can read it can see it. Put it in a credential and choose AWS " +
                                            "Identity: Stored credential.";

    // The characters and length STS accepts in an external ID.
    private static final Pattern EXTERNAL_ID_PATTERN = Pattern.compile("[\\w+=,.@:/-]{2,1224}");

    private final Provider<AwsConfig> awsConfigProvider;

    /// @param awsConfigProvider Gives the current `aws` configuration.
    @Inject
    public AwsIdentityRules(final Provider<AwsConfig> awsConfigProvider) {
        this.awsConfigProvider = awsConfigProvider;
    }

    /// Finds what stops an identity being used by a feature.
    ///
    /// Fields that do not belong to the identity's source are ignored, as [#clean] drops them. The
    /// `aws` properties that allow the default identity, profiles and roles do not apply to S3
    /// volumes; see [AwsCaller#S3_VOLUME].
    ///
    /// @param identity The identity, which may be `null`.
    /// @param caller   The kind of feature that will use it.
    /// @return The problems, in the words the screens show, or an empty list if it may be used.
    public List<String> findProblems(final AwsIdentity identity, final AwsCaller caller) {
        final AwsIdentity cleaned = clean(identity);
        final AwsConfig config = allowListsFor(caller);
        final List<String> problems = new ArrayList<>();
        final AwsIdentitySource source = NullSafe.get(cleaned, AwsIdentity::getSource);
        switch (source) {
            case null -> problems.add(NO_SOURCE);
            case CREDENTIAL -> {
                if (cleaned.getCredentialName() == null) {
                    problems.add(NO_CREDENTIAL);
                }
            }
            case PROFILE -> checkProfile(cleaned.getProfileName(), config, problems);
            case DEFAULT -> checkDefault(config, problems);
            case ANONYMOUS -> {
                if (caller == AwsCaller.ATHENA) {
                    problems.add(ANONYMOUS_FOR_ATHENA);
                }
            }
        }
        if (cleaned != null) {
            if (cleaned.getRoleArn() != null) {
                checkRole(cleaned.getRoleArn(), config, problems);
            }
            checkExternalId(cleaned, problems);
        }
        return List.copyOf(problems);
    }

    /// Finds what stops the older inline S3 credentials and role settings being used.
    ///
    /// The SDK's default chain and the environment, system property and web identity types all
    /// reach the server's own identity, so they are checked as the default identity. A named
    /// profile is checked as that profile, and a profile with no name as the default identity. A
    /// document may not name a file on the server.
    ///
    /// Only the credentials that will be used are checked, as [AwsCredentialsProviderFactory] uses
    /// them: with a role request, the STS client's own credentials if set, otherwise `credentials`;
    /// without one, `credentials`. An STS endpoint override is refused when the STS client would
    /// sign with the server's own identity, as a signed request sent to another host could be
    /// replayed to AWS to get the role's credentials. Session tags, transitive tag keys, a source
    /// identity and provided contexts are refused, as IAM policies can grant access on them.
    ///
    /// @param credentials The inline credentials, or `null` for the SDK's default chain.
    /// @param assumeRole  The inline role settings, or `null`.
    /// @return The problems, each once, or an empty list if they may be used.
    public List<String> findProblems(final AwsCredentials credentials, final AwsAssumeRole assumeRole) {
        return findInlineProblems(credentials, assumeRole, awsConfigProvider.get());
    }

    // As findProblems, with the allow lists to check against, or null for none.
    private List<String> findInlineProblems(final AwsCredentials credentials,
                                            final AwsAssumeRole assumeRole,
                                            final AwsConfig config) {
        final Set<String> problems = new LinkedHashSet<>();
        final AwsAssumeRoleRequest request = NullSafe.get(assumeRole, AwsAssumeRole::getRequest);
        if (request == null) {
            checkInlineCredentials(credentials, config, problems);
        } else {
            final AwsAssumeRoleClientConfig clientConfig = assumeRole.getClientConfig();
            final AwsCredentials configuredStsCredentials = NullSafe.get(
                    clientConfig,
                    AwsAssumeRoleClientConfig::getCredentials);
            final AwsCredentials stsCredentials = configuredStsCredentials != null
                    ? configuredStsCredentials
                    : credentials;
            checkInlineCredentials(stsCredentials, config, problems);
            if (NullSafe.isNonBlankString(request.getRoleArn())) {
                checkRole(request.getRoleArn().trim(), config, problems);
            } else {
                problems.add(NO_INLINE_ROLE_ARN);
            }
            checkWideningRequestFields(request, problems);
            final String endpointOverride = NullSafe.get(
                    clientConfig,
                    AwsAssumeRoleClientConfig::getEndpointOverride);
            if (NullSafe.isNonBlankString(endpointOverride) && reachesServerIdentity(stsCredentials)) {
                problems.add(STS_ENDPOINT_REFUSED);
            }
        }
        return List.copyOf(problems);
    }

    /// Finds what stops an S3 Config document or S3 volume being used: its AWS identity, or its
    /// older inline settings if it has no identity, and its endpoint override.
    ///
    /// A document may not have both an identity and inline `credentials` or `assumeRole`. The S3
    /// endpoint override, and trusting all certificates, are refused when requests would be signed
    /// with the server's own identity or a profile, directly or through a role assumed with it, as
    /// a signed request sent to another host, or read on the way, could be replayed to AWS. This
    /// applies to S3 volumes too, though the allow lists do not.
    ///
    /// @param config   The S3 client settings, or `null` for none.
    /// @param identity The AWS identity, or `null` to use the inline settings.
    /// @param caller   [AwsCaller#S3] or [AwsCaller#S3_VOLUME].
    /// @return The problems, each once, or an empty list if it may be used.
    public List<String> findS3Problems(final S3ClientConfig config,
                                       final AwsIdentity identity,
                                       final AwsCaller caller) {
        final Set<String> problems = new LinkedHashSet<>();
        final AwsCredentials credentials = NullSafe.get(config, S3ClientConfig::getCredentials);
        final AwsAssumeRole assumeRole = NullSafe.get(config, S3ClientConfig::getAssumeRole);
        final boolean signsAsServer;
        if (identity != null) {
            if (credentials != null || assumeRole != null) {
                problems.add(BOTH_FORMS);
            }
            problems.addAll(findProblems(identity, caller));
            final AwsIdentitySource source = identity.getSource();
            signsAsServer = source == AwsIdentitySource.PROFILE || source == AwsIdentitySource.DEFAULT;
        } else {
            problems.addAll(findInlineProblems(credentials, assumeRole, allowListsFor(caller)));
            signsAsServer = reachesServerIdentity(signingCredentials(credentials, assumeRole));
        }
        if (signsAsServer) {
            if (NullSafe.isNonBlankString(NullSafe.get(config, S3ClientConfig::getEndpointOverride))) {
                problems.add(S3_ENDPOINT_REFUSED);
            }
            if (Boolean.TRUE.equals(NullSafe.get(
                    config,
                    S3ClientConfig::getHttpConfiguration,
                    AwsHttpConfig::getTrustAllCertificatesEnabled))) {
                problems.add(S3_TRUST_ALL_REFUSED);
            }
        }
        return List.copyOf(problems);
    }

    /// Finds what is unsafe or easily missed, though allowed, about an S3 Config document or S3
    /// volume's older inline settings: a secret key held in them, or no key at all, so that the
    /// server's own identity or a profile signs requests. With an identity those settings are not
    /// used.
    ///
    /// @param config   The S3 client settings, or `null` for none.
    /// @param identity The AWS identity, or `null` to use the inline settings.
    /// @param caller   [AwsCaller#S3] or [AwsCaller#S3_VOLUME].
    /// @return The warnings, or an empty list.
    public List<String> findS3Warnings(final S3ClientConfig config,
                                       final AwsIdentity identity,
                                       final AwsCaller caller) {
        if (identity != null || config == null) {
            return List.of();
        }
        final AwsCredentials credentials = config.getCredentials();
        final AwsAssumeRole assumeRole = config.getAssumeRole();
        final List<String> warnings = new ArrayList<>(findWarnings(credentials, assumeRole));
        // Allowed, but easily missed, as nothing in the settings names the server's identity.
        // When not allowed, a problem says so instead.
        if (reachesServerIdentity(signingCredentials(credentials, assumeRole))
            && findInlineProblems(credentials, assumeRole, allowListsFor(caller)).isEmpty()) {
            warnings.add(S3_SETTINGS_USE_SERVER_IDENTITY);
        }
        return List.copyOf(warnings);
    }

    /// Finds what is unsafe, though allowed, about the older inline S3 credentials: a secret key
    /// held in the document itself.
    ///
    /// @param credentials The inline credentials, or `null`.
    /// @param assumeRole  The inline role settings, or `null`.
    /// @return The warnings, or an empty list.
    public List<String> findWarnings(final AwsCredentials credentials, final AwsAssumeRole assumeRole) {
        final AwsCredentials stsCredentials = NullSafe.get(
                assumeRole,
                AwsAssumeRole::getClientConfig,
                AwsAssumeRoleClientConfig::getCredentials);
        if (holdsSecretKey(credentials) || holdsSecretKey(stsCredentials)) {
            return List.of(INLINE_SECRET_KEY);
        }
        return List.of();
    }

    /// Gives an identity with only the fields its source uses, trimmed, with blank fields as
    /// `null`: the credential name for a stored credential, the profile name for a profile, and the
    /// role ARN, with its external ID, for any source but anonymous.
    ///
    /// @param identity The identity, which may be `null`.
    /// @return The cleaned identity, or `null` if `identity` is `null`.
    public static AwsIdentity clean(final AwsIdentity identity) {
        if (identity == null) {
            return null;
        }
        final AwsIdentitySource source = identity.getSource();
        final boolean anonymous = source == AwsIdentitySource.ANONYMOUS;
        final String roleArn = anonymous
                ? null
                : trimToNull(identity.getRoleArn());
        return AwsIdentity.builder()
                .source(source)
                .credentialName(source == AwsIdentitySource.CREDENTIAL
                        ? trimToNull(identity.getCredentialName())
                        : null)
                .profileName(source == AwsIdentitySource.PROFILE
                        ? trimToNull(identity.getProfileName())
                        : null)
                .roleArn(roleArn)
                // An external ID with no role is kept, so the check can report it.
                .externalId(anonymous
                        ? null
                        : trimToNull(identity.getExternalId()))
                .build();
    }

    private void checkInlineCredentials(final AwsCredentials credentials,
                                        final AwsConfig config,
                                        final Set<String> problems) {
        final List<String> found = new ArrayList<>();
        switch (credentials) {
            case null -> checkDefault(config, found);
            case final AwsDefaultCredentials ignored -> checkDefault(config, found);
            case final AwsEnvironmentVariableCredentials ignored -> checkDefault(config, found);
            case final AwsSystemPropertyCredentials ignored -> checkDefault(config, found);
            case final AwsWebCredentials web -> {
                checkDefault(config, found);
                if (NullSafe.isNonBlankString(web.getRoleArn())) {
                    checkRole(web.getRoleArn().trim(), config, found);
                }
                if (NullSafe.isNonBlankString(web.getWebIdentityTokenFile())) {
                    found.add(TOKEN_FILE_REFUSED);
                }
                if (NullSafe.isNonBlankString(web.getRoleSessionName())) {
                    found.add(WEB_SESSION_NAME_REFUSED);
                }
            }
            case final AwsProfileCredentials profile -> {
                if (NullSafe.isNonBlankString(profile.getProfileFilePath())) {
                    found.add(PROFILE_FILE_REFUSED);
                } else if (NullSafe.isBlankString(profile.getProfileName())) {
                    // The SDK then uses AWS_PROFILE or the 'default' profile: the server's own identity.
                    checkDefault(config, found);
                } else {
                    checkProfile(profile.getProfileName().trim(), config, found);
                }
            }
            case final AwsBasicCredentials ignored -> {
                // Allowed, with a warning from findWarnings.
            }
            case final AwsSessionCredentials ignored -> {
                // Allowed, with a warning from findWarnings.
            }
            case final AwsAnonymousCredentials ignored -> {
                // Reaches no identity.
            }
        }
        problems.addAll(found);
    }

    /// Whether a feature may use the server's own identity from the SDK's default chain.
    ///
    /// @param caller The kind of feature.
    /// @return True if it may.
    public boolean isDefaultAllowed(final AwsCaller caller) {
        final AwsConfig config = allowListsFor(caller);
        return config == null || config.isAllowDefaultCredentials();
    }

    /// The AWS profiles a feature may use: those in `aws.allowedProfiles`, or for an S3 volume
    /// every profile in the node's own AWS config and credentials files.
    ///
    /// @param caller The kind of feature.
    /// @return The profile names.
    public List<String> profilesFor(final AwsCaller caller) {
        final AwsConfig config = allowListsFor(caller);
        if (config != null) {
            return config.getAllowedProfiles();
        }
        try {
            return ProfileFile.defaultProfileFile()
                    .profiles()
                    .keySet()
                    .stream()
                    .sorted()
                    .toList();
        } catch (final RuntimeException e) {
            LOGGER.debug(() -> LogUtil.message("profilesFor() - unable to read the AWS profile files: {}",
                    e.getMessage()), e);
            return List.of();
        }
    }

    // The aws properties that allow the server's identities, or null for none, as for an S3
    // volume, which only a user who may manage volumes can change.
    private AwsConfig allowListsFor(final AwsCaller caller) {
        return caller == AwsCaller.S3_VOLUME
                ? null
                : awsConfigProvider.get();
    }

    private static void checkDefault(final AwsConfig config, final Collection<String> problems) {
        if (config != null && !config.isAllowDefaultCredentials()) {
            problems.add(DEFAULT_TURNED_OFF);
        }
    }

    private static void checkProfile(final String profileName,
                                     final AwsConfig config,
                                     final Collection<String> problems) {
        if (profileName == null) {
            problems.add(NO_PROFILE_NAME);
        } else if (config == null) {
            // Any profile, as for an S3 volume.
            return;
        } else if (config.getAllowedProfiles().isEmpty()) {
            problems.add(NO_PROFILES_ALLOWED);
        } else if (!config.getAllowedProfiles().contains(profileName)) {
            problems.add("The profile '" + profileName + "' is not in aws.allowedProfiles. AWS calls will " +
                         "fail until an administrator adds it.");
        }
    }

    private static void checkRole(final String roleArn,
                                  final AwsConfig config,
                                  final Collection<String> problems) {
        if (config == null) {
            // Any role, as for an S3 volume.
            return;
        }
        final List<String> patterns = NullSafe.list(config.getAllowedRoleArns())
                .stream()
                .filter(NullSafe::isNonBlankString)
                .toList();
        if (patterns.isEmpty()) {
            problems.add(NO_ROLES_ALLOWED);
        } else if (!matchesAny(roleArn, patterns)) {
            problems.add("The role '" + roleArn + "' does not match any pattern in aws.allowedRoleArns. " +
                         "Ask an administrator to allow it.");
        }
    }

    private static boolean matchesAny(final String roleArn, final List<String> patterns) {
        for (final String pattern : patterns) {
            try {
                if (Pattern.compile(pattern).matcher(roleArn).matches()) {
                    return true;
                }
            } catch (final PatternSyntaxException e) {
                // Reported at config load by @ValidRegex. A bad pattern allows nothing.
                LOGGER.debug(() -> LogUtil.message(
                        "Ignoring invalid pattern '{}' in aws.allowedRoleArns: {}", pattern, e.getMessage()));
            }
        }
        return false;
    }

    private static void checkExternalId(final AwsIdentity identity, final List<String> problems) {
        final String externalId = identity.getExternalId();
        if (externalId != null) {
            if (identity.getRoleArn() == null) {
                problems.add(EXTERNAL_ID_WITHOUT_ROLE);
            } else if (!EXTERNAL_ID_PATTERN.matcher(externalId).matches()) {
                problems.add(BAD_EXTERNAL_ID);
            }
        }
    }

    // Session tags, source identity and provided contexts can be what an IAM policy grants access
    // on, so a document author could use them to reach more than the role was allowed for.
    // Policies and policy ARNs can only narrow a session, so they stay allowed.
    private static void checkWideningRequestFields(final AwsAssumeRoleRequest request,
                                                   final Collection<String> problems) {
        // The session name too, as a chosen one could copy a user's Athena session name.
        if (NullSafe.isNonBlankString(request.getRoleSessionName())) {
            problems.add(wideningField("roleSessionName"));
        }
        if (NullSafe.hasItems(request.getTags())) {
            problems.add(wideningField("tags"));
        }
        if (NullSafe.hasItems(request.getTransitiveTagKeys())) {
            problems.add(wideningField("transitiveTagKeys"));
        }
        if (NullSafe.isNonBlankString(request.getSourceIdentity())) {
            problems.add(wideningField("sourceIdentity"));
        }
        if (NullSafe.hasItems(request.getProvidedContexts())) {
            problems.add(wideningField("providedContexts"));
        }
    }

    /// Words the refusal of an inline role request field that could widen what the role may do.
    /// Package-private for testing.
    ///
    /// @param field The name of the field under `assumeRole.request`.
    /// @return The problem to report.
    static String wideningField(final String field) {
        return "An S3 configuration may not set assumeRole.request." + field + ", as IAM policies can " +
               "grant access on it. Remove it.";
    }

    // The credentials that, in the end, sign the S3 client's requests: those a role is assumed
    // with, if there is a role, as the role's session comes from them.
    private static AwsCredentials signingCredentials(final AwsCredentials credentials,
                                                    final AwsAssumeRole assumeRole) {
        final AwsAssumeRoleRequest request = NullSafe.get(assumeRole, AwsAssumeRole::getRequest);
        if (request == null) {
            return credentials;
        }
        final AwsCredentials stsCredentials = NullSafe.get(
                assumeRole,
                AwsAssumeRole::getClientConfig,
                AwsAssumeRoleClientConfig::getCredentials);
        return stsCredentials != null
                ? stsCredentials
                : credentials;
    }

    private static boolean reachesServerIdentity(final AwsCredentials credentials) {
        return !(holdsSecretKey(credentials) || credentials instanceof AwsAnonymousCredentials);
    }

    private static boolean holdsSecretKey(final AwsCredentials credentials) {
        return credentials instanceof AwsBasicCredentials || credentials instanceof AwsSessionCredentials;
    }

    private static String trimToNull(final String value) {
        return NullSafe.isBlankString(value)
                ? null
                : value.trim();
    }
}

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
import stroom.aws.common.shared.AwsDefaultCredentials;
import stroom.aws.common.shared.AwsEnvironmentVariableCredentials;
import stroom.aws.common.shared.AwsIdentity;
import stroom.aws.common.shared.AwsPolicyDescriptorType;
import stroom.aws.common.shared.AwsProfileCredentials;
import stroom.aws.common.shared.AwsProvidedContext;
import stroom.aws.common.shared.AwsSystemPropertyCredentials;
import stroom.aws.common.shared.AwsTag;
import stroom.aws.common.shared.AwsWebCredentials;
import stroom.credentials.shared.AwsKeySecret;
import stroom.util.logging.LambdaLogger;
import stroom.util.logging.LambdaLoggerFactory;
import stroom.util.shared.NullSafe;

import software.amazon.awssdk.auth.credentials.AnonymousCredentialsProvider;
import software.amazon.awssdk.auth.credentials.AwsBasicCredentials;
import software.amazon.awssdk.auth.credentials.AwsCredentialsProvider;
import software.amazon.awssdk.auth.credentials.AwsSessionCredentials;
import software.amazon.awssdk.auth.credentials.DefaultCredentialsProvider;
import software.amazon.awssdk.auth.credentials.EnvironmentVariableCredentialsProvider;
import software.amazon.awssdk.auth.credentials.ProfileCredentialsProvider;
import software.amazon.awssdk.auth.credentials.StaticCredentialsProvider;
import software.amazon.awssdk.auth.credentials.SystemPropertyCredentialsProvider;
import software.amazon.awssdk.auth.credentials.WebIdentityTokenFileCredentialsProvider;
import software.amazon.awssdk.http.apache5.Apache5HttpClient;
import software.amazon.awssdk.profiles.ProfileFile;
import software.amazon.awssdk.regions.Region;
import software.amazon.awssdk.services.sts.StsClient;
import software.amazon.awssdk.services.sts.StsClientBuilder;
import software.amazon.awssdk.services.sts.auth.StsAssumeRoleCredentialsProvider;
import software.amazon.awssdk.services.sts.model.AssumeRoleRequest;
import software.amazon.awssdk.services.sts.model.PolicyDescriptorType;
import software.amazon.awssdk.services.sts.model.ProvidedContext;
import software.amazon.awssdk.services.sts.model.Tag;

import java.net.URI;
import java.nio.file.Path;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.function.Supplier;

/// Builds AWS SDK credentials providers, for every Stroom and Stroom-Proxy AWS caller.
///
/// A role is assumed with an [StsAssumeRoleCredentialsProvider], which renews the role's
/// session on a background thread before it expires, so long-lived clients keep working. Its
/// STS client is owned by the returned provider, which the caller must close with the client it
/// builds.
///
/// This needs no Stroom services, so Stroom-Proxy can use it. It does not check identities against
/// the `aws` configuration: [AwsIdentityResolver] and [AwsIdentityRules] do that in Stroom.
public final class AwsCredentialsProviderFactory {

    private static final LambdaLogger LOGGER = LambdaLoggerFactory.getLogger(AwsCredentialsProviderFactory.class);

    // STS requires a session name. Used when an inline assumeRole request gives none.
    static final String DEFAULT_ROLE_SESSION_NAME = "stroom";

    private AwsCredentialsProviderFactory() {
        // Static methods only.
    }

    /// Builds a credentials provider for a resolved identity, for a client that is kept and used
    /// for a long time. An assumed role's session is renewed on a background thread before it ends.
    ///
    /// @param resolved The identity, already checked and with its credential looked up.
    /// @param region   The AWS region for the STS client when a role is assumed, or `null` for the
    ///                 SDK's default region.
    /// @return The provider, which the caller must close.
    public static CloseableAwsCredentialsProvider create(final ResolvedAwsIdentity resolved,
                                                         final String region) {
        return create(resolved, region, true);
    }

    /// Builds a credentials provider for a resolved identity.
    ///
    /// @param resolved          The identity, already checked and with its credential looked up.
    /// @param region            The AWS region for the STS client when a role is assumed, or
    ///                          `null` for the SDK's default region.
    /// @param renewInBackground Whether an assumed role's session is renewed on a background thread
    ///                          before it ends. Use `false` for a client made for one request, so
    ///                          no thread is started only to be stopped; the session is then renewed
    ///                          on the caller's thread if it ends while in use.
    /// @return The provider, which the caller must close.
    public static CloseableAwsCredentialsProvider create(final ResolvedAwsIdentity resolved,
                                                         final String region,
                                                         final boolean renewInBackground) {
        LOGGER.debug("create() - resolved: {}, region: {}, renewInBackground: {}",
                resolved, region, renewInBackground);
        final AwsIdentity identity = resolved.identity();
        final AwsCredentialsProvider base = switch (identity.getSource()) {
            case CREDENTIAL -> createStaticProvider(resolved.awsKey());
            case PROFILE -> ProfileCredentialsProvider.builder()
                    .profileName(identity.getProfileName())
                    .build();
            case DEFAULT -> DefaultCredentialsProvider.builder().build();
            case ANONYMOUS -> AnonymousCredentialsProvider.create();
        };
        final List<AutoCloseable> resources = new ArrayList<>();
        addIfCloseable(base, resources);

        if (identity.getRoleArn() == null) {
            return new CloseableAwsCredentialsProvider(base, resources);
        }
        final AssumeRoleRequest.Builder requestBuilder = AssumeRoleRequest.builder()
                .roleArn(identity.getRoleArn())
                .roleSessionName(resolved.roleSessionName());
        NullSafe.consume(identity.getExternalId(), requestBuilder::externalId);

        return closeOnFailure(resources, () ->
                assumeRole(createStsClient(base, region, null), requestBuilder.build(), renewInBackground, resources));
    }

    /// Builds a credentials provider from the older inline credentials and role settings, as used by
    /// S3 Config documents and the YAML of S3 event receipt and Stroom-Proxy.
    ///
    /// An assumed role's session is renewed on a background thread before it ends, unless the role
    /// settings give an MFA token code. STS accepts a token code only once, so that session cannot be
    /// renewed and ends when it expires.
    ///
    /// @param credentials The inline credentials, or `null` for the SDK's default chain.
    /// @param assumeRole  The inline role settings, or `null` to use the credentials themselves.
    /// @param region      The AWS region for the STS client when a role is assumed, unless the role
    ///                    settings name one, or `null` for the SDK's default region.
    /// @return The provider, which the caller must close.
    public static CloseableAwsCredentialsProvider create(final stroom.aws.common.shared.AwsCredentials credentials,
                                                         final AwsAssumeRole assumeRole,
                                                         final String region) {
        LOGGER.debug("create() - credentials: {}, assumeRole: {}, region: {}",
                credentials, assumeRole, region);
        final List<AutoCloseable> resources = new ArrayList<>();
        final AwsAssumeRoleRequest request = NullSafe.get(assumeRole, AwsAssumeRole::getRequest);
        if (request == null) {
            final AwsCredentialsProvider base = createInlineProvider(credentials);
            addIfCloseable(base, resources);
            return new CloseableAwsCredentialsProvider(base, resources);
        }

        // The STS client's own credentials may differ from those given for the client itself.
        final AwsAssumeRoleClientConfig clientConfig = assumeRole.getClientConfig();
        // NullSafe.getOrElse refuses a null default, and both of these may be null.
        final stroom.aws.common.shared.AwsCredentials configuredStsCredentials = NullSafe.get(
                clientConfig,
                AwsAssumeRoleClientConfig::getCredentials);
        final stroom.aws.common.shared.AwsCredentials stsCredentials = configuredStsCredentials != null
                ? configuredStsCredentials
                : credentials;
        final AwsCredentialsProvider stsBase = createInlineProvider(stsCredentials);
        addIfCloseable(stsBase, resources);
        return closeOnFailure(resources, () -> assumeInlineRole(stsBase, clientConfig, request, region, resources));
    }

    private static CloseableAwsCredentialsProvider assumeInlineRole(final AwsCredentialsProvider stsBase,
                                                                    final AwsAssumeRoleClientConfig clientConfig,
                                                                    final AwsAssumeRoleRequest request,
                                                                    final String region,
                                                                    final List<AutoCloseable> resources) {
        final String configuredRegion = NullSafe.get(clientConfig, AwsAssumeRoleClientConfig::getRegion);
        final String stsRegion = NullSafe.isNonBlankString(configuredRegion)
                ? configuredRegion
                : region;
        final String endpointOverride = NullSafe.get(clientConfig, AwsAssumeRoleClientConfig::getEndpointOverride);
        // Built before the STS client, so a bad request leaves nothing more to close.
        final AssumeRoleRequest assumeRoleRequest = createAssumeRoleRequest(request);
        final StsClient stsClient = createStsClient(stsBase, stsRegion, endpointOverride);
        // A one-time MFA code would be refused on renewal, so don't keep trying in the background.
        final boolean renewInBackground = NullSafe.isBlankString(assumeRoleRequest.tokenCode());
        return assumeRole(stsClient, assumeRoleRequest, renewInBackground, resources);
    }

    private static CloseableAwsCredentialsProvider assumeRole(final StsClient stsClient,
                                                              final AssumeRoleRequest request,
                                                              final boolean renewInBackground,
                                                              final List<AutoCloseable> resources) {
        final StsAssumeRoleCredentialsProvider roleProvider;
        try {
            roleProvider = StsAssumeRoleCredentialsProvider.builder()
                    .stsClient(stsClient)
                    .refreshRequest(request)
                    // A long-lived client renews on a background thread, not on the caller's, which
                    // may be an async client's event loop.
                    .asyncCredentialUpdateEnabled(renewInBackground)
                    .build();
        } catch (final RuntimeException e) {
            stsClient.close();
            throw e;
        }
        // Close the role provider before the STS client it uses, and both before the base.
        final List<AutoCloseable> ordered = new ArrayList<>();
        ordered.add(roleProvider);
        ordered.add(stsClient);
        ordered.addAll(resources);
        return new CloseableAwsCredentialsProvider(roleProvider, ordered);
    }

    // If building fails, closes what was already built, then rethrows.
    private static CloseableAwsCredentialsProvider closeOnFailure(
            final List<AutoCloseable> resources,
            final Supplier<CloseableAwsCredentialsProvider> builder) {
        try {
            return builder.get();
        } catch (final RuntimeException e) {
            new CloseableAwsCredentialsProvider(AnonymousCredentialsProvider.create(), resources).close();
            throw e;
        }
    }

    private static StsClient createStsClient(final AwsCredentialsProvider base,
                                             final String region,
                                             final String endpointOverride) {
        final StsClientBuilder builder = StsClient.builder()
                .credentialsProvider(base)
                // Several HTTP clients are on Stroom's class path, so name the one to use.
                .httpClientBuilder(Apache5HttpClient.builder());
        if (NullSafe.isNonBlankString(region)) {
            builder.region(Region.of(region));
        }
        if (NullSafe.isNonBlankString(endpointOverride)) {
            builder.endpointOverride(URI.create(endpointOverride));
        }
        return builder.build();
    }

    private static AwsCredentialsProvider createStaticProvider(final AwsKeySecret awsKey) {
        if (NullSafe.isBlankString(awsKey.getSessionToken())) {
            return StaticCredentialsProvider.create(AwsBasicCredentials.create(
                    awsKey.getAccessKeyId(),
                    awsKey.getSecretAccessKey()));
        }
        return StaticCredentialsProvider.create(AwsSessionCredentials.create(
                awsKey.getAccessKeyId(),
                awsKey.getSecretAccessKey(),
                awsKey.getSessionToken()));
    }

    private static AwsCredentialsProvider createInlineProvider(
            final stroom.aws.common.shared.AwsCredentials credentials) {
        return switch (credentials) {
            case null -> DefaultCredentialsProvider.builder().build();
            case final AwsAnonymousCredentials ignored -> AnonymousCredentialsProvider.create();
            case final stroom.aws.common.shared.AwsBasicCredentials basic -> createStaticProvider(
                    new AwsKeySecret(basic.getAccessKeyId(), basic.getSecretAccessKey()));
            case final AwsDefaultCredentials ignored -> DefaultCredentialsProvider.builder().build();
            case final AwsEnvironmentVariableCredentials ignored -> EnvironmentVariableCredentialsProvider.create();
            case final AwsProfileCredentials profile -> createInlineProfileProvider(profile);
            case final stroom.aws.common.shared.AwsSessionCredentials session -> createStaticProvider(
                    new AwsKeySecret(session.getAccessKeyId(),
                            session.getSecretAccessKey(),
                            session.getSessionToken()));
            case final AwsSystemPropertyCredentials ignored -> SystemPropertyCredentialsProvider.create();
            case final AwsWebCredentials web -> createInlineWebProvider(web);
        };
    }

    private static AwsCredentialsProvider createInlineProfileProvider(final AwsProfileCredentials profile) {
        final ProfileCredentialsProvider.Builder builder = ProfileCredentialsProvider.builder();
        if (NullSafe.isNonBlankString(profile.getProfileFilePath())) {
            builder.profileFile(ProfileFile.builder()
                    .content(Path.of(profile.getProfileFilePath()))
                    .type(ProfileFile.Type.CREDENTIALS)
                    .build());
        }
        if (NullSafe.isNonBlankString(profile.getProfileName())) {
            // Trimmed, as AwsIdentityRules checks it trimmed.
            builder.profileName(profile.getProfileName().trim());
        }
        return builder.build();
    }

    private static AwsCredentialsProvider createInlineWebProvider(final AwsWebCredentials web) {
        final WebIdentityTokenFileCredentialsProvider.Builder builder = WebIdentityTokenFileCredentialsProvider
                .builder();
        // Trimmed, as AwsIdentityRules checks it trimmed.
        NullSafe.consume(web.getRoleArn(), roleArn -> builder.roleArn(roleArn.trim()));
        NullSafe.consumeNonBlankString(web.getRoleSessionName(), builder::roleSessionName);
        // Blank is taken as unset, so the SDK's own default (such as AWS_WEB_IDENTITY_TOKEN_FILE) is used.
        NullSafe.consumeNonBlankString(web.getWebIdentityTokenFile(), true, file ->
                builder.webIdentityTokenFile(Path.of(file)));
        NullSafe.consume(web.getAsyncCredentialUpdateEnabled(), builder::asyncCredentialUpdateEnabled);
        NullSafe.consumeNonBlankString(web.getPrefetchTime(), true, time ->
                builder.prefetchTime(Duration.parse(time)));
        NullSafe.consumeNonBlankString(web.getStaleTime(), true, time ->
                builder.staleTime(Duration.parse(time)));
        NullSafe.consumeNonBlankString(web.getSessionDuration(), true, time ->
                builder.roleSessionDuration(Duration.parse(time)));
        return builder.build();
    }

    private static AssumeRoleRequest createAssumeRoleRequest(final AwsAssumeRoleRequest config) {
        final AssumeRoleRequest.Builder builder = AssumeRoleRequest.builder();
        // Trimmed, as AwsIdentityRules checks it trimmed.
        NullSafe.consume(config.getRoleArn(), roleArn -> builder.roleArn(roleArn.trim()));
        builder.roleSessionName(NullSafe.isNonBlankString(config.getRoleSessionName())
                ? config.getRoleSessionName()
                : DEFAULT_ROLE_SESSION_NAME);
        NullSafe.consume(config.getPolicyArns(), policyArns ->
                builder.policyArns(policyArns.stream()
                        .map(AwsCredentialsProviderFactory::createPolicyDescriptorType)
                        .toList()));
        NullSafe.consume(config.getPolicy(), builder::policy);
        NullSafe.consume(config.getDurationSeconds(), builder::durationSeconds);
        NullSafe.consume(config.getTags(), tags ->
                builder.tags(tags.stream()
                        .map(AwsCredentialsProviderFactory::createStsTag)
                        .toList()));
        NullSafe.consume(config.getTransitiveTagKeys(), builder::transitiveTagKeys);
        NullSafe.consume(config.getExternalId(), builder::externalId);
        NullSafe.consumeNonBlankString(config.getSerialNumber(), true, builder::serialNumber);
        NullSafe.consumeNonBlankString(config.getTokenCode(), true, builder::tokenCode);
        NullSafe.consume(config.getSourceIdentity(), builder::sourceIdentity);
        NullSafe.consume(config.getProvidedContexts(), providedContexts ->
                builder.providedContexts(providedContexts.stream()
                        .map(AwsCredentialsProviderFactory::createProvidedContext)
                        .toList()));
        return builder.build();
    }

    private static PolicyDescriptorType createPolicyDescriptorType(final AwsPolicyDescriptorType type) {
        return PolicyDescriptorType.builder()
                .arn(type.getArn())
                .build();
    }

    private static Tag createStsTag(final AwsTag awsTag) {
        return Tag.builder()
                .key(awsTag.getKey())
                .value(awsTag.getValue())
                .build();
    }

    private static ProvidedContext createProvidedContext(final AwsProvidedContext context) {
        return ProvidedContext.builder()
                .contextAssertion(context.getContextAssertion())
                .providerArn(context.getProviderArn())
                .build();
    }

    private static void addIfCloseable(final AwsCredentialsProvider provider, final List<AutoCloseable> resources) {
        if (provider instanceof final AutoCloseable closeable) {
            resources.add(closeable);
        }
    }
}

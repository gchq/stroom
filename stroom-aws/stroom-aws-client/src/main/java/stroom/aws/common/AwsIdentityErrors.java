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

import stroom.aws.common.shared.AwsIdentity;
import stroom.util.logging.LambdaLogger;
import stroom.util.logging.LambdaLoggerFactory;
import stroom.util.logging.LogUtil;
import stroom.util.shared.NullSafe;

import software.amazon.awssdk.awscore.exception.AwsErrorDetails;
import software.amazon.awssdk.awscore.exception.AwsServiceException;
import software.amazon.awssdk.core.exception.SdkClientException;
import software.amazon.awssdk.services.sts.model.StsException;

import java.util.List;

/// Turns the AWS SDK's failures to get credentials for an identity into messages a user can act
/// on, naming the identity and what to change.
public final class AwsIdentityErrors {

    private static final LambdaLogger LOGGER = LambdaLoggerFactory.getLogger(AwsIdentityErrors.class);

    // The STS error code when the base identity may not assume the role.
    private static final String ACCESS_DENIED = "AccessDenied";
    // The SDK's words when a profile is not in the node's AWS config or credentials files.
    private static final String PROFILE_MISSING_TEXT = "Profile file contained no credentials for profile";
    // The SDK's words when a provider, or every provider in a chain, finds no credentials.
    private static final String NO_CREDENTIALS_TEXT = "Unable to load credentials";

    private AwsIdentityErrors() {
        // Static methods only.
    }

    /// Gives a message for a failure to get credentials, or the failure itself if it is anything
    /// else, such as an error from the service being called.
    ///
    /// @param resolved The identity the call was made with.
    /// @param e        What the AWS call threw.
    /// @return An [AwsIdentityException] with the cause kept, or `e` unchanged.
    public static RuntimeException translate(final ResolvedAwsIdentity resolved, final RuntimeException e) {
        final AwsIdentity identity = resolved.identity();
        final StsException stsException = findCause(e, StsException.class);
        if (stsException != null && identity.getRoleArn() != null) {
            // AWS's text names the principal that asked, which can be the node's own identity, so
            // it is only logged.
            LOGGER.warn(() -> LogUtil.message("Unable to assume the role '{}' as {}: {}",
                    identity.getRoleArn(), describeBase(identity), awsMessage(stsException)));
            // Only a refusal is the trust policy's doing; an expired key or throttling is not.
            final String advice = isAccessDenied(stsException)
                    ? "The role's trust policy must allow it, and the base identity's policies must allow "
                      + "sts:AssumeRole on it."
                    : "AWS gave the error code '" + errorCode(stsException) + "'. The Stroom log has the "
                      + "details.";
            return failure("Stroom could not assume the role '" + identity.getRoleArn() + "' as "
                           + describeBase(identity) + ". " + advice, e);
        }
        final SdkClientException clientException = findCause(e, SdkClientException.class);
        final String message = clientException == null
                ? null
                : clientException.getMessage();
        if (message == null) {
            return e;
        }
        if (message.contains(PROFILE_MISSING_TEXT) && identity.getProfileName() != null) {
            return failure("The AWS profile '" + identity.getProfileName() + "' is not defined on node '"
                           + resolved.nodeName() + "'. Ask an administrator to add it to every node's AWS "
                           + "config.", e);
        }
        if (message.contains(NO_CREDENTIALS_TEXT) || message.contains(PROFILE_MISSING_TEXT)) {
            // The SDK's text lists the node's profile names and is long, so it is only logged.
            LOGGER.debug(() -> LogUtil.message("No AWS credentials for {}: {}", describeBase(identity), message));
            return failure("No AWS credentials were found for " + describeBase(identity) + ".", e);
        }
        return e;
    }

    /// Describes where an identity's base credentials come from, for messages.
    ///
    /// @param identity The identity.
    /// @return Words such as `the AWS profile 'athena-readonly'`.
    public static String describeBase(final AwsIdentity identity) {
        return switch (identity.getSource()) {
            case null -> "no AWS identity";
            case CREDENTIAL -> "the stored credential '" + identity.getCredentialName() + "'";
            case PROFILE -> "the AWS profile '" + identity.getProfileName() + "'";
            case DEFAULT -> "Stroom's default AWS identity";
            case ANONYMOUS -> "no credentials";
        };
    }

    /// Describes an identity, with its role if it has one, for messages and connection tests.
    ///
    /// @param identity The identity.
    /// @return Words such as `the role 'arn:...' assumed as the AWS profile 'athena-readonly'`.
    public static String describe(final AwsIdentity identity) {
        if (identity.getRoleArn() == null) {
            return describeBase(identity);
        }
        return "the role '" + identity.getRoleArn() + "' assumed as " + describeBase(identity);
    }

    // The AWS error message, or else the exception's own, or else its class, so never null.
    private static String awsMessage(final AwsServiceException e) {
        if (e.awsErrorDetails() != null && e.awsErrorDetails().errorMessage() != null) {
            return e.awsErrorDetails().errorMessage();
        }
        return e.getMessage() != null
                ? e.getMessage()
                : e.toString();
    }

    private static boolean isAccessDenied(final AwsServiceException e) {
        return ACCESS_DENIED.equals(errorCode(e));
    }

    // The AWS error code, or the HTTP status code if there is none.
    private static String errorCode(final AwsServiceException e) {
        final String code = NullSafe.get(e.awsErrorDetails(), AwsErrorDetails::errorCode);
        return code != null
                ? code
                : String.valueOf(e.statusCode());
    }

    private static AwsIdentityException failure(final String message, final Throwable cause) {
        return new AwsIdentityException(List.of(message), cause);
    }

    private static <T extends Throwable> T findCause(final Throwable throwable, final Class<T> type) {
        Throwable current = throwable;
        // Guard against a cause loop.
        for (int depth = 0; current != null && depth < 20; depth++) {
            if (type.isInstance(current)) {
                return type.cast(current);
            }
            current = current.getCause();
        }
        return null;
    }
}

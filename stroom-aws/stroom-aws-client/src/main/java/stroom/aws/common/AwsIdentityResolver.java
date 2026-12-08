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
import stroom.importexport.shared.ImportState;
import stroom.node.api.NodeInfo;
import stroom.security.api.SecurityContext;
import stroom.util.logging.LambdaLogger;
import stroom.util.logging.LambdaLoggerFactory;
import stroom.util.logging.LogUtil;
import stroom.util.shared.Message;
import stroom.util.shared.NullSafe;
import stroom.util.shared.PermissionException;
import stroom.util.shared.Severity;
import stroom.util.shared.UserRef;

import jakarta.inject.Inject;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.HexFormat;
import java.util.List;
import java.util.Objects;

/// Turns an [AwsIdentity] into a [ResolvedAwsIdentity]: checks it against the rules, looks up its
/// stored credential and names its role session.
///
/// Only Stroom binds this, as Stroom-Proxy has no Credentials store or security context.
public class AwsIdentityResolver {

    private static final LambdaLogger LOGGER = LambdaLoggerFactory.getLogger(AwsIdentityResolver.class);

    // A user and a node may have the same name, so each has its own prefix, and a trust policy
    // can tell them apart.
    static final String USER_SESSION_PREFIX = "stroom-user-";
    static final String NODE_SESSION_PREFIX = "stroom-node-";
    // STS's limit on a role session name.
    static final int MAX_SESSION_NAME_LENGTH = 64;
    // The hex characters of hash added to a name that had to be changed.
    static final int HASH_LENGTH = 8;

    private final AwsIdentityRules rules;
    private final StoredSecrets storedSecrets;
    private final SecurityContext securityContext;
    private final NodeInfo nodeInfo;

    /// @param rules           The rules from the `aws` configuration.
    /// @param storedSecrets   The Credentials store.
    /// @param securityContext The current user.
    /// @param nodeInfo        This node, for background session names.
    @Inject
    public AwsIdentityResolver(final AwsIdentityRules rules,
                               final StoredSecrets storedSecrets,
                               final SecurityContext securityContext,
                               final NodeInfo nodeInfo) {
        this.rules = rules;
        this.storedSecrets = storedSecrets;
        this.securityContext = securityContext;
        this.nodeInfo = nodeInfo;
    }

    /// Resolves an identity for a call made for the current user, such as an Athena query. The
    /// user must have `Use` permission on a stored credential, and the role session is named
    /// after the user.
    ///
    /// @param identity The identity.
    /// @param caller   The kind of feature making the call.
    /// @return The resolved identity.
    /// @throws AwsIdentityException If the rules refuse the identity, or its credential has expired.
    /// @throws PermissionException  If the credential does not exist or the user may not use it.
    public ResolvedAwsIdentity resolveAsCurrentUser(final AwsIdentity identity, final AwsCaller caller) {
        final String subjectId = NullSafe.get(securityContext.getUserRef(), UserRef::getSubjectId);
        return resolve(identity, caller, sessionName(USER_SESSION_PREFIX, subjectId), this::lookUp);
    }

    /// Resolves an identity for work this node does for the current user, such as `S3Appender`
    /// running a pipeline task as its run-as user. The user must have `Use` permission on a stored
    /// credential, but the role session is named after the node, so clients can be shared.
    ///
    /// @param identity The identity.
    /// @param caller   The kind of feature making the call.
    /// @return The resolved identity.
    /// @throws AwsIdentityException If the rules refuse the identity, or its credential has expired.
    /// @throws PermissionException  If the credential does not exist or the user may not use it.
    public ResolvedAwsIdentity resolveAsCurrentUserForNode(final AwsIdentity identity, final AwsCaller caller) {
        return resolve(identity, caller, nodeSessionName(), this::lookUp);
    }

    /// Resolves an identity for background work by no real user, such as an S3 volume. The
    /// credential is looked up as the processing user, as `Use` was checked when the volume was
    /// saved, and the role session is named after the node.
    ///
    /// @param identity The identity.
    /// @param caller   The kind of feature making the call.
    /// @return The resolved identity.
    /// @throws AwsIdentityException If the rules refuse the identity, or its credential has expired.
    /// @throws PermissionException  If the credential does not exist.
    public ResolvedAwsIdentity resolveForBackground(final AwsIdentity identity, final AwsCaller caller) {
        return resolve(identity, caller, nodeSessionName(), name ->
                securityContext.asProcessingUserResult(() -> lookUp(name)));
    }

    /// Checks that the current user may use an identity's stored credential, for saving settings
    /// that background work later uses as the processing user, such as an S3 volume. The rules
    /// are not checked, as on every screen they warn rather than block a save.
    ///
    /// @param identity The identity, or `null` for none.
    /// @throws PermissionException  If the credential does not exist or the user may not use it.
    /// @throws AwsIdentityException If the credential does not hold an AWS access key, or has expired.
    public void checkCurrentUserCanUse(final AwsIdentity identity) {
        final AwsIdentity cleaned = AwsIdentityRules.clean(identity);
        if (cleaned != null
            && cleaned.getSource() == AwsIdentitySource.CREDENTIAL
            && cleaned.getCredentialName() != null) {
            awsKeyOf(cleaned.getCredentialName(), lookUp(cleaned.getCredentialName()));
        }
    }

    /// Checks, when settings are saved, that the user may use the stored credential they name, if
    /// they changed where it is sent: the identity, or the settings beside it, such as the bucket,
    /// endpoint or Athena output location. Otherwise a user with only Edit on the settings could
    /// send the key, or the work of others who may use it, wherever they chose. Saving with both
    /// unchanged, e.g. to change a volume's status, needs no Use.
    ///
    /// @param identity         The identity being saved, or `null` for none.
    /// @param storedIdentity   The identity as stored, or `null` for none or a new item.
    /// @param settingsChanged  Whether the settings beside the identity changed, or the item is new.
    /// @throws PermissionException  If the credential does not exist or the user may not use it.
    /// @throws AwsIdentityException If the credential does not hold an AWS access key, or has expired.
    public void checkCurrentUserCanUseIfChanged(final AwsIdentity identity,
                                                final AwsIdentity storedIdentity,
                                                final boolean settingsChanged) {
        if (settingsChanged
            || !Objects.equals(AwsIdentityRules.clean(identity), AwsIdentityRules.clean(storedIdentity))) {
            checkCurrentUserCanUse(identity);
        }
    }

    /// The identity to keep when a document is imported. The rule is the one
    /// [#checkCurrentUserCanUseIfChanged] applies on save, but an import is not refused: if the
    /// user cannot use the credential, or it does not exist yet, as is usual when a content pack is
    /// first imported, the identity is kept without the credential, so it is refused at use until
    /// someone who may use a credential chooses one.
    ///
    /// @param identity        The identity being imported, or `null` for none.
    /// @param storedIdentity  The identity as stored, or `null` for none or a new document.
    /// @param settingsChanged Whether the settings beside the identity changed, or the document is new.
    /// @return The identity to import: the one given, or a copy without its credential name.
    public AwsIdentity identityToImport(final AwsIdentity identity,
                                        final AwsIdentity storedIdentity,
                                        final boolean settingsChanged) {
        try {
            checkCurrentUserCanUseIfChanged(identity, storedIdentity, settingsChanged);
            return identity;
        } catch (final PermissionException | AwsIdentityException e) {
            LOGGER.debug(() -> LogUtil.message("identityToImport() - credential left out: {}", e.getMessage()));
            return identity.copy()
                    .credentialName(null)
                    .build();
        }
    }

    /// Adds the warning given when [#identityToImport] leaves a credential out to a document's
    /// import state, once, as the confirmation and the import itself both look at the document.
    ///
    /// @param importState    The document's import state.
    /// @param credentialName The credential left out.
    /// @param documentName   The document imported.
    public static void warnCredentialLeftOut(final ImportState importState,
                                             final String credentialName,
                                             final String documentName) {
        final Message warning = new Message(Severity.WARNING, "The credential '" + credentialName + "' of '"
                + documentName + "' was not imported, as you cannot use it or it does not exist. Choose its "
                + "credential once it exists.");
        if (!importState.getMessageList().contains(warning)) {
            importState.getMessageList().add(warning);
        }
    }

    /// Makes a role session name STS accepts from a name: the prefix and the name, with any
    /// character STS refuses replaced by `-`, within 64 characters. If the name had to be changed
    /// or cut, a short hash of it is added, so different names stay different.
    ///
    /// @param prefix [#USER_SESSION_PREFIX] or [#NODE_SESSION_PREFIX].
    /// @param name   The user's subject ID or the node name, which may be `null`.
    /// @return The session name.
    static String sessionName(final String prefix, final String name) {
        final String original = NullSafe.string(name);
        final String cleaned = original.replaceAll("[^\\w+=,.@-]", "-");
        final String sessionName = prefix + cleaned;
        if (cleaned.equals(original) && sessionName.length() <= MAX_SESSION_NAME_LENGTH) {
            return sessionName;
        }
        final String suffix = "-" + sha256Hex(original).substring(0, HASH_LENGTH);
        final int maxLength = MAX_SESSION_NAME_LENGTH - suffix.length();
        return (sessionName.length() > maxLength
                ? sessionName.substring(0, maxLength)
                : sessionName)
               + suffix;
    }

    private static String sha256Hex(final String text) {
        try {
            final byte[] hash = MessageDigest.getInstance("SHA-256")
                    .digest(text.getBytes(StandardCharsets.UTF_8));
            return HexFormat.of().formatHex(hash);
        } catch (final NoSuchAlgorithmException e) {
            // Every Java platform must have SHA-256.
            throw new IllegalStateException(e);
        }
    }

    private String nodeSessionName() {
        return sessionName(NODE_SESSION_PREFIX, nodeInfo.getThisNodeName());
    }

    private ResolvedAwsIdentity resolve(final AwsIdentity identity,
                                        final AwsCaller caller,
                                        final String sessionName,
                                        final CredentialLookUp credentialLookUp) {
        final List<String> problems = rules.findProblems(identity, caller);
        if (!problems.isEmpty()) {
            throw new AwsIdentityException(problems);
        }
        final AwsIdentity cleaned = AwsIdentityRules.clean(identity);
        if (cleaned.getSource() == AwsIdentitySource.CREDENTIAL) {
            final StoredSecret storedSecret = credentialLookUp.lookUp(cleaned.getCredentialName());
            final AwsKeySecret awsKey = awsKeyOf(cleaned.getCredentialName(), storedSecret);
            return new ResolvedAwsIdentity(
                    cleaned, awsKey, storedSecret.uuid(), sessionName, nodeInfo.getThisNodeName());
        }
        return new ResolvedAwsIdentity(cleaned, null, null, sessionName, nodeInfo.getThisNodeName());
    }

    private static AwsKeySecret awsKeyOf(final String credentialName, final StoredSecret storedSecret) {
        if (!(storedSecret.secret() instanceof final AwsKeySecret awsKey)) {
            throw new AwsIdentityException(List.of("Credential '" + credentialName
                                                   + "' does not hold an AWS access key."));
        }
        return awsKey;
    }

    // Throws if the current user does not have Use permission on the credential. A credential
    // that does not exist gives the same error, so names cannot be probed. A credential that has
    // expired, when stroom.credentials.refuseExpiredCredentials is set, is refused as the identity
    // is (AwsIdentityException, with the expiry message), so an import keeps the identity without
    // it rather than failing.
    private StoredSecret lookUp(final String credentialName) {
        final StoredSecret storedSecret;
        try {
            storedSecret = storedSecrets.get(credentialName);
        } catch (final PermissionException e) {
            throw cannotUse(credentialName);
        } catch (final IllegalStateException e) {
            // StoredSecrets.get() refuses an expired credential with an IllegalStateException
            throw new AwsIdentityException(List.of(e.getMessage()), e);
        }
        if (storedSecret == null) {
            throw cannotUse(credentialName);
        }
        return storedSecret;
    }

    private static PermissionException cannotUse(final String credentialName) {
        return new PermissionException(null, "Unable to use credential '" + credentialName
                                             + "'. It does not exist, or you do not have permission to use it.");
    }


    // --------------------------------------------------------------------------------


    // Looks up a stored credential by name, as some user.
    @FunctionalInterface
    private interface CredentialLookUp {

        StoredSecret lookUp(String credentialName);
    }
}

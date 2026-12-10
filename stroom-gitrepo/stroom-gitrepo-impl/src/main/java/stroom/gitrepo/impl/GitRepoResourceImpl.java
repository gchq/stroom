/*
 * Copyright 2016-2025 Crown Copyright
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

package stroom.gitrepo.impl;

import stroom.docref.DocRef;
import stroom.docstore.api.DocumentResourceHelper;
import stroom.event.logging.rs.api.AutoLogged;
import stroom.event.logging.rs.api.AutoLogged.OperationType;
import stroom.gitrepo.api.GitRepoStorageService;
import stroom.gitrepo.api.GitRepoStore;
import stroom.gitrepo.impl.db.jooq.tables.GitRepo;
import stroom.gitrepo.shared.GitRepoDoc;
import stroom.gitrepo.shared.GitRepoPushDto;
import stroom.gitrepo.shared.GitRepoResource;
import stroom.gitrepo.shared.GitRepoResponse;
import stroom.security.api.SecurityContext;
import stroom.security.shared.DocumentPermission;
import stroom.util.http.HttpClientUtil;
import stroom.util.logging.LambdaLogger;
import stroom.util.logging.LambdaLoggerFactory;
import stroom.util.logging.LogUtil;
import stroom.util.shared.EntityServiceException;
import stroom.util.shared.Message;
import stroom.util.shared.NullSafe;
import stroom.util.shared.PermissionException;
import stroom.util.shared.Severity;
import stroom.util.shared.http.HttpClientConfig;
import stroom.util.shared.time.SimpleDuration;
import stroom.util.shared.time.TimeUnit;

import jakarta.inject.Inject;
import jakarta.inject.Provider;
import org.jspecify.annotations.Nullable;

import java.util.ArrayList;
import java.util.List;
import java.util.Objects;

/**
 * Server-side code to respond to REST requests for the GitRepo.
 */
@AutoLogged
class GitRepoResourceImpl implements GitRepoResource {

    private static final LambdaLogger LOGGER = LambdaLoggerFactory.getLogger(GitRepoResourceImpl.class);

    /**
     * Applies to the connect, request and read timeouts of a new configuration. Long enough that a slow
     * server does not fail a fetch, short enough that an unreachable one does not hang a scheduled push.
     * It bounds each wait, not the whole transfer, so a large clone is not affected.
     */
    private static final SimpleDuration DEFAULT_TIMEOUT = SimpleDuration
            .builder()
            .time(2)
            .timeUnit(TimeUnit.MINUTES)
            .build();

    private volatile HttpClientConfig defaultHttpClientConfig;

    private final Provider<GitRepoStore> gitRepoStoreProvider;
    private final Provider<DocumentResourceHelper> documentResourceHelperProvider;
    private final Provider<GitRepoStorageService> gitRepoStorageServiceProvider;
    private final Provider<GitRepoEventLog> gitRepoEventLogProvider;
    private final Provider<SecurityContext> securityContextProvider;

    /**
     * Injected constructor.
     */
    @Inject
    GitRepoResourceImpl(final Provider<GitRepoStore> gitRepoStoreProvider,
                        final Provider<DocumentResourceHelper> documentResourceHelperProvider,
                        final Provider<GitRepoStorageService> gitRepoStorageServiceProvider,
                        final Provider<GitRepoEventLog> gitRepoEventLogProvider,
                        final Provider<SecurityContext> securityContextProvider) {
        this.gitRepoStoreProvider = gitRepoStoreProvider;
        this.documentResourceHelperProvider = documentResourceHelperProvider;
        this.gitRepoStorageServiceProvider = gitRepoStorageServiceProvider;
        this.gitRepoEventLogProvider = gitRepoEventLogProvider;
        this.securityContextProvider = securityContextProvider;
    }

    @Override
    public GitRepoDoc fetch(final String uuid) {
        return documentResourceHelperProvider.get().read(gitRepoStoreProvider.get(), getDocRef(uuid));
    }

    @Override
    public GitRepoDoc update(final String uuid, final GitRepoDoc doc) {
        if (doc.getUuid() == null || !doc.getUuid().equals(uuid)) {
            throw new EntityServiceException("The document UUID must match the update UUID");
        }
        return documentResourceHelperProvider.get().update(gitRepoStoreProvider.get(), doc);
    }

    /**
     * Called on the server when a REST request is received from the
     * UI for a Git Push. Pushes the stored Git repo document, not the
     * settings in the request, which are only used for its UUID.
     *
     * @param gitRepoPushDto The DTO holding the info.
     * @return a GitRepoResponse with all the messages about
     * whether it worked.
     */
    // GitRepoStorageService logs the push, and this logs a request that fails
    // before reaching it, as the response hides any failure from automatic logging
    @AutoLogged(OperationType.MANUALLY_LOGGED)
    @Override
    public GitRepoResponse pushToGit(final GitRepoPushDto gitRepoPushDto) {
        final GitRepoDoc requestedDoc = NullSafe.get(gitRepoPushDto, GitRepoPushDto::getGitRepoDoc);
        final GitRepoDoc gitRepoDoc;
        try {
            gitRepoDoc = readStoredDoc(requestedDoc, DocumentPermission.EDIT);
        } catch (final RuntimeException e) {
            gitRepoEventLogProvider.get().push(uuidOnly(requestedDoc), false, null, e);
            return failureResponse(e);
        }

        GitRepoResponse response;
        try {
            LOGGER.debug(() -> LogUtil.message("Pushing to Git repo: '{}'",
                    GitRepoEventLog.removeUserInfo(gitRepoDoc.getUrl())));
            final List<Message> messages = gitRepoStorageServiceProvider.get()
                    .exportDoc(gitRepoDoc,
                            gitRepoPushDto.getCommitMessage(),
                            true);
            response = this.createResponse("Success:", messages);
        } catch (final Exception e) {
            // The message may quote the URL, so the stack trace, which can't be
            // cleaned, is only logged at debug
            final String message = LogUtil.message("Error pushing to Git URL '{}': {}",
                    GitRepoEventLog.removeUserInfo(gitRepoDoc.getUrl()),
                    GitRepoEventLog.removeCredentials(String.valueOf(e.getMessage()), gitRepoDoc.getUrl()));
            if (isRefusal(e)) {
                // Expected when a user lacks a permission, so not an error
                LOGGER.warn(message);
            } else {
                LOGGER.error(message);
            }
            LOGGER.debug(() -> "Stack trace of the error pushing to Git", e);
            response = failureResponse(e);
        }
        return response;
    }

    /**
     * Called on the server when a REST request is received from the
     * UI for a Git Pull. Pulls into the stored Git repo document, not the
     * settings in the request, which are only used for its UUID.
     *
     * @param gitRepoDoc The doc holding git repo info.
     * @return a GitRepoRespose with all the messages about
     * whether it worked.
     */
    // GitRepoStorageService logs the pull, and this logs a request that fails
    // before reaching it, as the response hides any failure from automatic logging
    @AutoLogged(OperationType.MANUALLY_LOGGED)
    @Override
    public GitRepoResponse pullFromGit(final GitRepoDoc gitRepoDoc) {
        final GitRepoDoc storedDoc;
        try {
            storedDoc = readStoredDoc(gitRepoDoc, DocumentPermission.EDIT);
        } catch (final RuntimeException e) {
            gitRepoEventLogProvider.get().pull(uuidOnly(gitRepoDoc), true, null, e);
            return failureResponse(e);
        }

        GitRepoResponse response;
        try {
            LOGGER.info(() -> LogUtil.message("Pulling from Git repo: {}",
                    GitRepoEventLog.removeUserInfo(storedDoc.getUrl())));
            final List<Message> messages = gitRepoStorageServiceProvider.get()
                    .importDoc(storedDoc, false, true);
            // Documents that failed to import fail the pull, as in its audit event
            response = hasErrors(messages)
                    ? createResponse(false, "Pull finished with errors:", messages)
                    : createResponse("Success: ", messages);
        } catch (final Exception e) {
            response = failureResponse(e);
        }
        return response;
    }

    /**
     * Called to determine whether updates are available for a Git repository.
     * Checks the stored Git repo document, as a pull would use, not the
     * settings in the request, which are only used for its UUID.
     * @param gitRepoDoc The git repository to check.
     * @return A response with a message in it saying whether updates
     * could be applied, plus diffs.
     */
    // GitRepoStorageService logs the check, and this logs a request that fails
    // before reaching it, as the response hides any failure from automatic logging
    @AutoLogged(OperationType.MANUALLY_LOGGED)
    @Override
    public GitRepoResponse areUpdatesAvailable(final GitRepoDoc gitRepoDoc) {
        final GitRepoDoc storedDoc;
        try {
            storedDoc = readStoredDoc(gitRepoDoc, DocumentPermission.VIEW);
        } catch (final RuntimeException e) {
            gitRepoEventLogProvider.get().checkForUpdates(uuidOnly(gitRepoDoc), true, null, e);
            return failureResponse(e);
        }

        final List<String> messages = new ArrayList<>();
        final boolean updatesAvailable;
        try {
            updatesAvailable = gitRepoStorageServiceProvider.get().areUpdatesAvailable(messages, storedDoc, true);
        } catch (final Exception e) {
            // Audited by the service
            return failureResponse(e);
        }

        return updatesAvailable
                ? this.createResponseForUpdates("Updates are available:\n", messages)
                : new GitRepoResponse(true, "No updates available");
    }

    /// Reads the stored Git repo document named by the UUID of the one in a
    /// request, so a push or pull, and its audit event, use the saved settings
    /// rather than what the client sent.
    ///
    /// @param requestedDoc The document in the request, or null.
    /// @param permission   The permission the user needs on it: EDIT to push or
    ///                     pull, as they replace content, VIEW to check for updates.
    /// @return The stored document.
    /// @throws EntityServiceException if the request names no document or it
    /// doesn't exist.
    /// @throws PermissionException if the user lacks the permission.
    private GitRepoDoc readStoredDoc(@Nullable final GitRepoDoc requestedDoc,
                                     final DocumentPermission permission) {
        final String uuid = NullSafe.get(requestedDoc, GitRepoDoc::getUuid);
        if (NullSafe.isBlankString(uuid)) {
            throw new EntityServiceException("No Git repository given");
        }
        final GitRepoDoc storedDoc = documentResourceHelperProvider.get()
                .read(gitRepoStoreProvider.get(), getDocRef(uuid));
        if (storedDoc == null) {
            throw new EntityServiceException("Git repository " + uuid + " not found");
        }
        final SecurityContext securityContext = securityContextProvider.get();
        if (!securityContext.hasDocumentPermission(storedDoc.asDocRef(), permission)) {
            throw new PermissionException(securityContext.getUserRef(),
                    "You need " + permission.getDisplayValue() + " permission on this Git repository");
        }
        return storedDoc;
    }

    /// Makes a document holding only the UUID of the one in a request, for the
    /// audit event of a request that failed before the stored one was read.
    /// The rest of the request isn't trusted.
    ///
    /// @param requestedDoc The document in the request, or null.
    /// @return A document with only the UUID, which is empty if there was none.
    private static GitRepoDoc uuidOnly(@Nullable final GitRepoDoc requestedDoc) {
        return GitRepoDoc.builder()
                .uuid(NullSafe.getOrElse(requestedDoc, GitRepoDoc::getUuid, ""))
                .build();
    }

    /// Whether a push failed because it was refused, e.g. the user can't see
    /// everything it would replace, rather than because something went wrong.
    ///
    /// @param e Why the push failed.
    /// @return true if it was refused.
    static boolean isRefusal(final Exception e) {
        return e instanceof PermissionException
               || e instanceof GitRepoStorageServiceImpl.PushRefusedException;
    }

    private static GitRepoResponse failureResponse(final Exception e) {
        return new GitRepoResponse(false,
                Objects.requireNonNullElse(e.getMessage(), e.getClass().getSimpleName()));
    }

    private DocRef getDocRef(final String uuid) {
        return DocRef.builder()
                .uuid(uuid)
                .type(GitRepoDoc.TYPE)
                .build();
    }

    /**
     * Converts the response from the exportDoc method into something we can
     * send back to the UI and show to the user.
     *
     * @param message The message to show at the top of list of messages.
     * @param messages The collection of messages for the export process.
     * @return the response for the UI. Never returns null.
     */
    private GitRepoResponse createResponse(final String message,
                                           final List<Message> messages) {
        return createResponse(true, message, messages);
    }

    private static boolean hasErrors(final List<Message> messages) {
        return messages.stream()
                .anyMatch(message -> message.getSeverity().greaterThanOrEqual(Severity.ERROR));
    }

    private GitRepoResponse createResponse(final boolean ok,
                                           final String message,
                                           final List<Message> messages) {
        Objects.requireNonNull(messages);
        final StringBuilder buf = new StringBuilder(message);
        buf.append("\n");
        for (final Message m : messages) {
            buf.append(m);
            buf.append("\n");
        }

        return new GitRepoResponse(ok, buf.toString());
    }

    /**
     * Converts the response from the exportDoc method into something we can
     * send back to the UI and show to the user.
     * @param message The message to show at the top of list of messages.
     * @param messages The collection of messages for the export process.
     * @return the response for the UI. Never returns null.
     */
    private GitRepoResponse createResponseForUpdates(final String message,
                                                     final List<String> messages) {
        Objects.requireNonNull(messages);
        final StringBuilder buf = new StringBuilder(message);
        buf.append("\n");
        for (final String s : messages) {
            buf.append(s);
            buf.append("\n");
        }

        return new GitRepoResponse(true, buf.toString());
    }


    @Override
    @AutoLogged(OperationType.UNLOGGED)
    public HttpClientConfig getDefaultHttpClientConfig() {
        // Reading the JVM's enabled ciphers and protocols means opening a socket, so hold on to the result.
        // It cannot change while the process is running.
        HttpClientConfig config = defaultHttpClientConfig;
        if (config == null) {
            config = HttpClientUtil.createDefaultHttpClientConfig(DEFAULT_TIMEOUT);
            defaultHttpClientConfig = config;
        }
        return config;
    }

}

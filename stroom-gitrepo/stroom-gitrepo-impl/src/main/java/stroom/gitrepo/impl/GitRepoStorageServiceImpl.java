/*
 * Copyright 2025 Crown Copyright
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

import stroom.credentials.api.HttpConfigResolver;
import stroom.credentials.api.StoredSecret;
import stroom.credentials.api.StoredSecrets;
import stroom.credentials.shared.AccessTokenSecret;
import stroom.credentials.shared.Credential;
import stroom.credentials.shared.SshKeySecret;
import stroom.credentials.shared.UsernamePasswordSecret;
import stroom.docref.DocRef;
import stroom.explorer.api.ExplorerNodeService;
import stroom.explorer.api.ExplorerService;
import stroom.explorer.shared.ExplorerConstants;
import stroom.explorer.shared.ExplorerNode;
import stroom.gitrepo.api.GitRepoStorageService;
import stroom.gitrepo.shared.GitRepoDoc;
import stroom.importexport.api.ExportSummary;
import stroom.importexport.api.ImportExportSerializer;
import stroom.importexport.shared.ImportSettings;
import stroom.importexport.shared.ImportSettings.ImportMode;
import stroom.importexport.shared.ImportState;
import stroom.security.api.SecurityContext;
import stroom.security.shared.DocumentPermission;
import stroom.util.http.HttpClientConfiguration;
import stroom.util.http.HttpClientUtil;
import stroom.util.io.PathCreator;
import stroom.util.jersey.HttpClientProviderCache;
import stroom.util.logging.LambdaLogger;
import stroom.util.logging.LambdaLoggerFactory;
import stroom.util.logging.LogUtil;
import stroom.util.shared.Message;
import stroom.util.shared.NullSafe;
import stroom.util.shared.Severity;

import jakarta.inject.Inject;
import jakarta.inject.Provider;
import jakarta.inject.Singleton;
import org.eclipse.jgit.api.CloneCommand;
import org.eclipse.jgit.api.Git;
import org.eclipse.jgit.api.PushCommand;
import org.eclipse.jgit.api.Status;
import org.eclipse.jgit.api.TransportCommand;
import org.eclipse.jgit.api.TransportConfigCallback;
import org.eclipse.jgit.api.errors.GitAPIException;
import org.eclipse.jgit.lib.ObjectId;
import org.eclipse.jgit.lib.ObjectReader;
import org.eclipse.jgit.lib.Repository;
import org.eclipse.jgit.revwalk.RevCommit;
import org.eclipse.jgit.transport.PushResult;
import org.eclipse.jgit.transport.RemoteRefUpdate;
import org.eclipse.jgit.transport.UsernamePasswordCredentialsProvider;
import org.eclipse.jgit.treewalk.CanonicalTreeParser;
import org.jspecify.annotations.NonNull;
import org.jspecify.annotations.Nullable;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.IOException;
import java.io.OutputStream;
import java.nio.file.FileVisitResult;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.nio.file.SimpleFileVisitor;
import java.nio.file.attribute.BasicFileAttributes;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicReference;
import java.util.stream.Collectors;

/**
 * Class to call the ImportExport mechanism to handle the import and export to
 * local Git repositories, then to sync the local repo with a remote repo.
 */
@Singleton
public class GitRepoStorageServiceImpl implements GitRepoStorageService {

    private static final LambdaLogger LOGGER = LambdaLoggerFactory.getLogger(GitRepoStorageServiceImpl.class);

    /**
     * The tree model to find parents of the event item.
     */
    private final ExplorerService explorerService;

    /**
     * Finds children of an ExplorerNode
     */
    private final ExplorerNodeService explorerNodeService;

    /**
     * Provides the ability to import and export stuff to disk.
     */
    private final ImportExportSerializer importExportSerializer;

    /**
     * Where we get configuration from.
     */
    private final Provider<GitRepoConfig> config;

    /**
     * Object to create paths for local storage.
     */
    private final PathCreator pathCreator;

    /**
     * Where to write changes of the GitRepoDoc
     */
    private final GitRepoDao gitRepoDao;

    /**
     * Provides credential information
     */
    private final StoredSecrets storedSecrets;
    private final HttpConfigResolver httpConfigResolver;
    private final HttpClientProviderCache httpClientProviderCache;

    // Logs an audit event for each push and pull
    private final GitRepoEventLog gitRepoEventLog;

    // Checks the user can see everything a push would replace on the remote
    private final SecurityContext securityContext;

    // Stops the scheduled push reporting the same failure every minute
    private final ScheduledPushFailures scheduledPushFailures;

    /**
     * System temporary directory for SSH home and SSH directories. Not used.
     */
    private static final File tempDir;

    /**
     * Name of the Git repository directory. We need to ensure we don't delete
     * this!
     */
    private static final String GIT_REPO_DIRNAME = ".git";

    /**
     * Name of any README file. We don't delete this.
     */
    private static final String GIT_README_MD = "README.md";

    /**
     * The username to use in the commit to Git
     */
    private static final String GIT_USERNAME = "Stroom";

    /**
     * The email address to use in the commit to Git - empty string
     */
    private static final String GIT_EMAIL = "";

    /**
     * Empty string
     */
    private static final String EMPTY = "";

    /**
     * Name of the system property holding the temporary directory.
     */
    private static final String TEMPDIR_PROPERTY_NAME = "java.io.tmpdir";

    /**
     * Default value of temporary directory (shouldn't be needed but just in case)
     */
    private static final String DEFAULT_TEMPDIR = "/tmp";

    /*
     * Initialise the temp directory
     */
    static {
        tempDir = Paths.get(System.getProperty(TEMPDIR_PROPERTY_NAME, DEFAULT_TEMPDIR)).toFile();
    }

    /**
     * Constructor so we can log when this object is constructed.
     * Called by injection system.
     */
    @SuppressWarnings("unused")
    @Inject
    public GitRepoStorageServiceImpl(final ExplorerService explorerService,
                                     final ExplorerNodeService explorerNodeService,
                                     final ImportExportSerializer importExportSerializer,
                                     final Provider<GitRepoConfig> config,
                                     final PathCreator pathCreator,
                                     final GitRepoDao gitRepoDao,
                                     final StoredSecrets storedSecrets,
                                     final HttpConfigResolver httpConfigResolver,
                                     final HttpClientProviderCache httpClientProviderCache,
                                     final GitRepoEventLog gitRepoEventLog,
                                     final SecurityContext securityContext,
                                     final ScheduledPushFailures scheduledPushFailures) {
        this.explorerService = explorerService;
        this.explorerNodeService = explorerNodeService;
        this.importExportSerializer = importExportSerializer;
        this.config = config;
        this.pathCreator = pathCreator;
        this.gitRepoDao = gitRepoDao;
        this.storedSecrets = storedSecrets;
        this.httpConfigResolver = httpConfigResolver;
        this.httpClientProviderCache = httpClientProviderCache;
        this.gitRepoEventLog = gitRepoEventLog;
        this.securityContext = securityContext;
        this.scheduledPushFailures = scheduledPushFailures;
    }

    /**
     * Called by pressing the Git Settings 'Push to Git' button.
     * Synchronised to avoid multiple threads writing to the same
     * directory structure.
     *
     * @param gitRepoDoc    The document that we're pushing the button on.
     *                      Must not be null.
     * @param commitMessage The Git commit message. Must not be null.
     * @param calledFromUi  True if the method is being called from the UI over
     *                      REST, false if being called from a Job.
     *                      Affects how some errors are handled.
     * @return The export summary. Might return if the export hasn't yet taken
     * place.
     * @throws IOException if something goes wrong
     */
    @Override
    public synchronized List<Message> exportDoc(final GitRepoDoc gitRepoDoc,
                                                final String commitMessage,
                                                final boolean calledFromUi)
            throws IOException {
        // Set once the push has been audited, e.g. a commit was pushed, so a
        // later failure isn't audited as a failed push
        final AtomicBoolean pushLogged = new AtomicBoolean();
        try {
            final List<Message> messages = exportDocToGit(gitRepoDoc, commitMessage, calledFromUi, pushLogged);
            if (!calledFromUi) {
                scheduledPushFailures.succeeded(gitRepoDoc.getUuid());
            }
            return messages;
        } catch (final IOException | RuntimeException e) {
            // The UI shows the user every failure, and the REST resource logs it.
            // The job runs every minute, so it only reports a failure that is new,
            // or that hasn't been reported for an hour.
            final String failure = firstLine(e, gitRepoDoc);
            if (calledFromUi || scheduledPushFailures.shouldReport(gitRepoDoc.getUuid(), failure)) {
                if (!pushLogged.get()) {
                    gitRepoEventLog.push(gitRepoDoc, !calledFromUi, null, e);
                }
                if (!calledFromUi) {
                    LOGGER.error(() -> LogUtil.message("Scheduled push of Git repo '{}' failed: {}",
                            gitRepoDoc.getName(), failure));
                }
            } else {
                LOGGER.debug(() -> LogUtil.message("Scheduled push of Git repo '{}' failed again: {}",
                        gitRepoDoc.getName(), failure));
            }
            throw e;
        }
    }

    /// The first line of an error, without credentials, to log it and to
    /// tell whether a scheduled push keeps failing the same way.
    ///
    /// @param e          The error.
    /// @param gitRepoDoc The Git repo, whose URL is removed from the error.
    /// @return The first line of the error message, or the error's type.
    private static String firstLine(final Exception e, final GitRepoDoc gitRepoDoc) {
        final String message = Objects.requireNonNullElse(e.getMessage(), e.getClass().getSimpleName());
        final String cleaned = GitRepoEventLog.removeCredentials(message, gitRepoDoc.getUrl());
        final int lineEnd = cleaned.indexOf('\n');
        return lineEnd < 0
                ? cleaned
                : cleaned.substring(0, lineEnd);
    }

    /// Does the work of exportDoc().
    ///
    /// @param gitRepoDoc    The document that we're pushing.
    /// @param commitMessage The Git commit message.
    /// @param calledFromUi  True if called from the UI, false if from a Job.
    /// @param pushLogged    Set once the push has been audited.
    /// @return Messages about the export.
    /// @throws IOException if something goes wrong.
    private List<Message> exportDocToGit(final GitRepoDoc gitRepoDoc,
                                         final String commitMessage,
                                         final boolean calledFromUi,
                                         final AtomicBoolean pushLogged)
            throws IOException {
        LOGGER.debug(() -> LogUtil.message("Exporting document '{}' to Git; UUID is '{}'",
                GitRepoEventLog.removeUserInfo(gitRepoDoc.getUrl()), gitRepoDoc.getUuid()));
        final List<Message> messages = new ArrayList<>();

        final DocRef gitRepoDocRef = GitRepoDoc.getDocRef(gitRepoDoc.getUuid());
        final Optional<ExplorerNode> optGitRepoExplorerNode = explorerService.getFromDocRef(gitRepoDocRef);
        final ExplorerNode gitRepoExplorerNode = optGitRepoExplorerNode.orElseThrow(() ->
                new IOException("No explorer node found for Git repo '" + gitRepoDoc.getName() + "'"));

        // Work out where the GitRepo node is in the explorer tree
        final List<ExplorerNode> gitRepoNodePath = this.explorerNodeService.getPath(gitRepoDocRef);
        gitRepoNodePath.add(gitRepoExplorerNode);

        // Only try to do anything if the settings exist
        if (!gitRepoDoc.getUrl().isEmpty()) {
            commitAndPush(gitRepoDoc,
                    commitMessage,
                    calledFromUi,
                    gitRepoNodePath,
                    gitRepoExplorerNode,
                    messages,
                    pushLogged);
        } else {
            if (calledFromUi) {
                throw new IOException("Git repository URL isn't configured; cannot push");
            } else {
                LOGGER.warn("{}: Git URL isn't configured; not pushing", gitRepoDoc.getName());
            }
        }

        return messages;
    }

    /// Exports the Git repository's content to a local clone, then commits
    /// and pushes any changes to the remote. Logs an audit event for a
    /// push that pushes a commit.
    ///
    /// @param gitRepoDoc          The Git repository to push.
    /// @param commitMessage       The Git commit message.
    /// @param calledFromUi        True if called from the UI, false if from a Job.
    /// @param gitRepoNodePath     The path to the GitRepo node, including that node.
    /// @param gitRepoExplorerNode The GitRepo node.
    /// @param messages            Messages for the user are added to this list.
    /// @param pushLogged          Set once the push has been audited.
    /// @throws IOException if the export, commit or push fails.
    private void commitAndPush(final GitRepoDoc gitRepoDoc,
                               final String commitMessage,
                               final boolean calledFromUi,
                               final List<ExplorerNode> gitRepoNodePath,
                               final ExplorerNode gitRepoExplorerNode,
                               final List<Message> messages,
                               final AtomicBoolean pushLogged)
            throws IOException {
        // Find the path to the root of the local Git repository
        final Path localDir = pathCreator.toAppPath(config.get().getLocalDir());
        try (final AutoDeletingTempDirectory gitWorkDir
                = new AutoDeletingTempDirectory(localDir, "gitrepo-")) {

            // Create Git object for the gitWork directory
            try (final Git git = this.gitConstructForPush(gitRepoDoc, gitWorkDir.getDirectory())) {

                // The export directory is somewhere within the gitWorkDir,
                // defined by the path the user specified
                final Path exportDir = addDirectoryToPath(gitWorkDir.getDirectory(),
                        Paths.get(gitRepoDoc.getPath()));
                this.ensureDirectoryExists(exportDir);

                // Delete all the files that are currently in the repo
                // so we can overwrite any changes and detect deletions.
                // We keep the README.md and the .git/ directory.
                this.deleteFileTree(exportDir, true);

                // Export everything from Stroom to local git repo dir
                final ExportSummary exportSummary = this.export(gitRepoNodePath,
                        gitRepoExplorerNode,
                        exportDir);
                messages.addAll(exportSummary.getMessages());
                // A document missing from the export would be deleted from the
                // remote, so nothing is pushed unless everything exported
                final IOException exportErrors = errorsAsException(exportSummary.getMessages());
                if (exportErrors != null) {
                    throw new PushRefusedException("Export to disk failed, so nothing was pushed: "
                                                   + exportErrors.getMessage());
                }
                addMessage(messages, Severity.INFO, "Export to disk successful");

                // Has anything changed against the remote?
                final Status gitStatus = git.status().call();
                if (!gitStatus.isClean()) {

                    this.gitStatusToMessages(gitStatus, messages);

                    // Add everything to commit & commit locally
                    // Match already tracked files - detects deletions
                    git.add().setUpdate(true).addFilepattern(".").call();
                    // Match new files
                    git.add().setUpdate(false).addFilepattern(".").call();

                    final RevCommit gitCommit = git.commit()
                            .setCommitter(GIT_USERNAME, GIT_EMAIL)
                            .setMessage(commitMessage)
                            .call();
                    addMessage(messages, Severity.INFO, "Local commit successful");

                    // Push to remote
                    final PushCommand pushCommand = git.push();
                    setGitCreds(gitRepoDoc, pushCommand);
                    checkPushAccepted(pushCommand.call());
                    addMessage(messages, Severity.INFO, "Pushed to Git");
                    pushLogged.set(true);

                    gitRepoEventLog.push(gitRepoDoc, !calledFromUi, gitCommit.getName(), null);

                    // Store the commit version
                    gitRepoDao.storeHash(gitRepoDoc.getUuid(), gitCommit.getName());
                } else {
                    // Jobs don't need to know that this didn't do anything
                    if (calledFromUi) {
                        // Nothing went wrong, so the user's push is audited and
                        // reported as a success
                        gitRepoEventLog.nothingToPush(gitRepoDoc);
                        pushLogged.set(true);
                        addMessage(messages, Severity.INFO, "No changes, so nothing was pushed to Git");
                    } else {
                        LOGGER.debug(() -> LogUtil.message("{}: No local changes; not pushing to Git",
                                gitRepoDoc.getName()));
                    }
                }
            } catch (final GitAPIException e) {
                this.throwException("Couldn't commit and push Git", e, messages, gitRepoDoc.getUrl());
            } catch (final PushRefusedException e) {
                // Already says why, without the messages of every exported document
                throw e;
            } catch (final IOException e) {
                this.throwException("Error pushing to Git", e, messages, gitRepoDoc.getUrl());
            }
        }
    }

    /**
     * Adds a message to the list of messages, logging the message at the appropriate level.
     *
     * @param messages The list of messages
     * @param severity How severe the issue is
     * @param message  The message to add / log.
     */
    private void addMessage(final List<Message> messages,
                            final Severity severity,
                            final String message) {
        Objects.requireNonNull(messages);
        Objects.requireNonNull(severity);

        switch (severity) {
            case Severity.INFO:
                LOGGER.info(message);
                break;
            case Severity.WARNING:
                LOGGER.warn(message);
                break;
            case Severity.ERROR:
            case Severity.FATAL_ERROR:
                LOGGER.error(message);
        }

        messages.add(new Message(severity, message));
    }

    /**
     * Puts the git status into the messages to send back to the user.
     *
     * @param gitStatus The status of the repo after export.
     * @param messages  The list of messages to return to the user.
     */
    private void gitStatusToMessages(final Status gitStatus,
                                     final List<Message> messages) {
        for (final String filename : gitStatus.getUncommittedChanges()) {
            addMessage(messages, Severity.INFO, "Changed: " + filename);
        }
        for (final String dirname : gitStatus.getUntrackedFolders()) {
            addMessage(messages, Severity.INFO, "New folder: " + dirname);
        }
        for (final String filename : gitStatus.getUntracked()) {
            addMessage(messages, Severity.INFO, "New file: " + filename);
        }
        for (final String filename : gitStatus.getMissing()) {
            addMessage(messages, Severity.INFO, "Deleted: " + filename);
        }
        for (final String filename : gitStatus.getModified()) {
            addMessage(messages, Severity.INFO, "Modified: " + filename);
        }
    }

    /**
     * Called when the user presses the Pull from Git button in the UI, or
     * when the content store installs or upgrades a content pack.
     * Synchronised to avoid multiple threads writing to the same
     * directory structure.
     *
     * @param gitRepoDoc        The document holding the Git repo settings
     * @param isMockEnvironment Whether ExplorerTree is missing, during testing.
     * @param calledFromUi      True if called from the UI, false if from the content store.
     * @return A list of messages about the import
     * @throws IOException if something goes wrong
     */
    @Override
    public synchronized List<Message> importDoc(
            final GitRepoDoc gitRepoDoc,
            final boolean isMockEnvironment,
            final boolean calledFromUi)
            throws IOException {
        // Set to the commit once it has been cloned
        final AtomicReference<String> pulledCommit = new AtomicReference<>();
        final List<Message> messages;
        try {
            messages = importDocFromGit(gitRepoDoc, isMockEnvironment, pulledCommit);
        } catch (final IOException | RuntimeException e) {
            gitRepoEventLog.pull(gitRepoDoc, calledFromUi, pulledCommit.get(), e);
            throw e;
        }
        // Documents that failed to import make the pull a failure, though the
        // others were imported
        final IOException importErrors = errorsAsException(messages);
        gitRepoEventLog.pull(gitRepoDoc, calledFromUi, pulledCommit.get(), importErrors);
        // Only a pull that imported everything is up to date with the commit,
        // so a failed one still shows updates are available
        if (importErrors == null && pulledCommit.get() != null) {
            gitRepoDao.storeHash(gitRepoDoc.getUuid(), pulledCommit.get());
        }
        return messages;
    }

    /// Does the work of importDoc().
    ///
    /// @param gitRepoDoc        The document holding the Git repo settings.
    /// @param isMockEnvironment Whether ExplorerTree is missing, during testing.
    /// @param pulledCommit      Set to the ID of the commit once it has been cloned.
    /// @return Messages about the import.
    /// @throws IOException if something goes wrong.
    private List<Message> importDocFromGit(final GitRepoDoc gitRepoDoc,
                                           final boolean isMockEnvironment,
                                           final AtomicReference<String> pulledCommit)
            throws IOException {
        final List<Message> messages = new ArrayList<>();

        final DocRef gitRepoDocRef = GitRepoDoc.getDocRef(gitRepoDoc.getUuid());

        if (!isMockEnvironment) {
            final Optional<ExplorerNode> optGitRepoExplorerNode = explorerService.getFromDocRef(gitRepoDocRef);
            if (optGitRepoExplorerNode.isPresent()) {
                final ExplorerNode gitRepoExplorerNode = optGitRepoExplorerNode.get();

                // Work out where the GitRepo node is in the explorer tree
                final List<ExplorerNode> gitRepoNodePath = this.explorerNodeService.getPath(gitRepoDocRef);
                gitRepoNodePath.add(gitRepoExplorerNode);
            }
        }

        // Only try to do anything if the settings exist
        if (!gitRepoDoc.getUrl().isEmpty()) {
            // Find the path to the root of the local Git repository
            final Path localDir = pathCreator.toAppPath(config.get().getLocalDir());
            try (final AutoDeletingTempDirectory gitWorkDir = new AutoDeletingTempDirectory(localDir, "gitrepo-")) {

                // Grab everything from server - it won't be too big
                pulledCommit.set(this.gitCloneForPull(gitRepoDoc, gitWorkDir.getDirectory()));
                addMessage(messages, Severity.INFO, "Cloned from Git repository");

                // ImportSettings.auto() is used in a few places. This consists of
                // .importMode(ImportMode.IGNORE_CONFIRMATION)
                // .enableFilters(true)
                // We want to make sure that the import goes to the root of the
                // gitRepoDocRef rather than where it might have been in the
                // original export.

                final List<ImportState> importStates = new ArrayList<>();
                final ImportSettings importSettings = ImportSettings.builder()
                        .importMode(ImportMode.IGNORE_CONFIRMATION)
                        .enableFilters(false)
                        .useImportFolders(true)
                        .useImportNames(true)
                        .rootDocRef(gitRepoDocRef)
                        .isMockEnvironment(isMockEnvironment)
                        .build();

                // Set (remote) directory
                final Path pathToImport;
                if (gitRepoDoc.getPath() != null && !gitRepoDoc.getPath().isEmpty()) {
                    pathToImport = addDirectoryToPath(gitWorkDir.getDirectory(), Paths.get(gitRepoDoc.getPath()));
                    // Sanity check to avoid mystery import failures
                    if (!pathToImport.toFile().exists()) {
                        throw new IOException("The path to import '"
                                              + gitRepoDoc.getPath()
                                              + "' doesn't exist within the Git repository.");
                    }
                } else {
                    pathToImport = gitWorkDir.getDirectory();
                }

                final Set<DocRef> docRefs = importExportSerializer.read(
                        pathToImport,
                        importStates,
                        importSettings);

                for (final DocRef docRef : docRefs) {
                    // ImportExportSerializerImpl adds the System docref to the returned set,
                    // but we don't use that here, so ignore it
                    if (!docRef.equals(ExplorerConstants.SYSTEM_DOC_REF)) {
                        addMessage(messages, Severity.INFO, "Imported '" + docRef.getName() + "'");
                    }
                }
                addImportErrors(importStates, messages);
                addMessage(messages, Severity.INFO, "Completed Git Pull");
            }
        } else {
            throw new IOException("Git repository URL isn't configured; cannot pull");
        }

        return messages;
    }

    /// Adds a message for each error the import recorded against a document,
    /// as the import carries on past them.
    ///
    /// @param importStates The import's record of each document.
    /// @param messages     Where to add the messages.
    void addImportErrors(final List<ImportState> importStates,
                                final List<Message> messages) {
        for (final ImportState importState : importStates) {
            for (final Message message : importState.getMessageList()) {
                if (message.getSeverity().greaterThanOrEqual(Severity.ERROR)) {
                    final String name = NullSafe.getOrElse(
                            importState.getDocRef(), DocRef::getName, importState.getSourcePath());
                    addMessage(messages, message.getSeverity(),
                            "Failed to import '" + name + "': " + message.getMessage());
                }
            }
        }
    }

    /// Makes an exception from the error messages of an export or import, to
    /// refuse a push or audit a pull as failed.
    ///
    /// @param messages The messages about the export or import.
    /// @return null if there are no errors, otherwise an exception holding them.
    static @Nullable IOException errorsAsException(final List<Message> messages) {
        final String errors = messages.stream()
                .filter(message -> message.getSeverity().greaterThanOrEqual(Severity.ERROR))
                .map(Message::getMessage)
                .collect(Collectors.joining(", "));
        return errors.isEmpty()
                ? null
                : new IOException(errors);
    }

    /// Checks the remote accepted every ref update in a push. JGit doesn't
    /// throw when the remote rejects an update, e.g. a non-fast-forward or a
    /// protected branch, so a rejected push would otherwise look like it worked.
    ///
    /// @param pushResults The results of the push.
    /// @throws IOException if the remote didn't accept every update.
    static void checkPushAccepted(final Iterable<PushResult> pushResults) throws IOException {
        final List<String> rejections = new ArrayList<>();
        for (final PushResult pushResult : pushResults) {
            for (final RemoteRefUpdate update : pushResult.getRemoteUpdates()) {
                final RemoteRefUpdate.Status status = update.getStatus();
                if (status != RemoteRefUpdate.Status.OK && status != RemoteRefUpdate.Status.UP_TO_DATE) {
                    final String reason = update.getMessage() == null
                            ? ""
                            : " (" + update.getMessage() + ")";
                    rejections.add(update.getRemoteName() + ": " + status + reason);
                }
            }
        }
        if (!rejections.isEmpty()) {
            throw new IOException("The remote didn't accept the push: " + String.join(", ", rejections));
        }
    }

    /**
     * Creates an exception with as much context info as possible for display
     * to the user in the UI.
     *
     * @param errorMessage The message that describes the problem. Must not
     *                     be null.
     * @param cause        The exception that caused this error. Can be null if no
     *                     triggering exception.
     * @param messages     Any messages from the export. Never null. Can be empty.
     * @param url          The Git repo URL, whose user name and password are
     *                     removed from the error.
     * @throws IOException to indicate to the caller that an error has occurred.
     */
    private void throwException(final String errorMessage,
                                final Exception cause,
                                final List<Message> messages,
                                final String url)
            throws IOException {

        // JGit's messages may quote the URL, password included
        final String causes = cause == null
                ? null
                : GitRepoEventLog.removeCredentials(walkExceptions(cause), url);
        // Reported by exportDoc() or the REST resource, which know whether to
        LOGGER.debug(() -> LogUtil.message("{}, {}, {}", errorMessage, causes, messages));
        final StringBuilder buf = new StringBuilder(errorMessage);

        if (causes != null) {
            buf.append("\n    ");
            buf.append(causes);
        }
        if (!messages.isEmpty()) {
            buf.append("\n\nAdditional information:");
            for (final Message m : messages) {
                buf.append("\n    ");
                buf.append(m);
            }
        }
        throw new IOException(buf.toString(), cause);
    }

    /**
     * Ensures that the given path exists. The path is assumed to be all
     * directories - there is no terminal filename at the end.
     *
     * @param path The path of directories that should exist.
     * @throws IOException If the directories could not be created.
     */
    private void ensureDirectoryExists(final Path path)
            throws IOException {

        if (!path.toFile().exists()) {
            if (!path.toFile().mkdirs()) {
                throw new IOException("Could not create directories '"
                                      + path
                                      + "' for Git document");
            }
        }
    }

    /**
     * Deletes a file tree recursively. Does not delete any .git
     * directories nor any README.md.
     *
     * @param root         Delete everything under this directory. Must not be null.
     * @param keepGitStuff If true then keep Git key files - .git/, README.md.
     *                     If false then delete everything.
     * @throws IOException if something goes wrong.
     */
    private void deleteFileTree(final Path root, final boolean keepGitStuff)
            throws IOException {

        Files.walkFileTree(root, new SimpleFileVisitor<>() {
            @Override
            public @NonNull FileVisitResult preVisitDirectory(@NonNull final Path dir,
                                                              @NonNull final BasicFileAttributes attrs) {

                // Ignore any .git subtree
                if (keepGitStuff && dir.endsWith(GIT_REPO_DIRNAME)) {
                    return FileVisitResult.SKIP_SUBTREE;
                } else {
                    return FileVisitResult.CONTINUE;
                }
            }

            @Override
            public @NonNull FileVisitResult visitFile(@NonNull final Path p,
                                                      @NonNull final BasicFileAttributes attrs)
                    throws IOException {

                // Don't delete README files
                if (!(keepGitStuff && p.endsWith(GIT_README_MD))) {
                    Files.delete(p);
                }
                return FileVisitResult.CONTINUE;
            }

            @Override
            public @NonNull FileVisitResult postVisitDirectory(@NonNull final Path dir,
                                                               final IOException ex)
                    throws IOException {

                // Don't delete the root dir or the .git dir
                if (!dir.equals(root) && !(keepGitStuff && dir.endsWith(GIT_REPO_DIRNAME))) {
                    Files.delete(dir);
                }
                return FileVisitResult.CONTINUE;
            }
        });
    }

    /**
     * Finds all the children of a GitRepo node, down to the next GitRepo node.
     * Runs recursively.
     *
     * @param node    The root node of the search.
     * @param docRefs The set of DocRefs that were found.
     */
    private void recurseExplorerNodes(final ExplorerNode node, final Set<DocRef> docRefs) {
        if (!node.getType().equals(GitRepoDoc.TYPE)) {
            docRefs.add(node.getDocRef());
        }
        final List<ExplorerNode> children = this.explorerNodeService.getChildren(node.getDocRef());
        for (final ExplorerNode child : children) {
            // Don't recurse any child GitRepoDoc nodes
            if (!child.getType().equals(GitRepoDoc.TYPE)) {
                this.recurseExplorerNodes(child, docRefs);
            }
        }
    }

    /// Refuses a push by a user who can't see every document under the Git
    /// repo. The export leaves such documents out, so the push would delete
    /// them from the remote.
    ///
    /// @param docRefs The documents under the Git repo.
    /// @throws PushRefusedException if the user can't VIEW one or more of them.
    private void checkCanViewAll(final Set<DocRef> docRefs) throws PushRefusedException {
        final long hidden = docRefs.stream()
                .filter(docRef -> !securityContext.hasDocumentPermission(docRef, DocumentPermission.VIEW))
                .count();
        if (hidden > 0) {
            throw new PushRefusedException("You can't view " + hidden + " of the documents under this Git repository, "
                                  + "so pushing would delete them from the remote. Nothing was pushed.");
        }
    }

    /**
     * Exports the given node to the given export directory in the standard
     * Stroom import/export format (unzipped).
     *
     * @param node      The root node to export.
     * @param exportDir The directory to export to.
     * @return The export summary.
     * @throws PushRefusedException if the user can't see every document under the node.
     */
    private ExportSummary export(final List<ExplorerNode> gitRepoNodePath,
                                 final ExplorerNode node,
                                 final Path exportDir) throws PushRefusedException {
        final Set<DocRef> docRefs = new HashSet<>();
        this.recurseExplorerNodes(node, docRefs);
        checkCanViewAll(docRefs);
        final Set<String> docTypesToIgnore = Set.of(GitRepoDoc.TYPE);

        // No ExportDocument event per item: a push re-exports every item,
        // changed or not, and the push itself is logged instead
        return importExportSerializer.writeWithoutDocumentEvents(
                gitRepoNodePath,
                exportDir,
                docRefs,
                docTypesToIgnore,
                true);
    }

    /**
     * Applies the document's credentials and its HTTP client configuration to a Git command.
     * <p>
     * Note that the transport callback is set whether or not the repository has credentials. A public
     * repository on a server with a private CA presents nothing to authenticate with and still has to trust
     * the certificate, so the TLS configuration cannot live inside the credentials branch below.
     * </p>
     *
     * @param gitRepoDoc       Where we get the credential ID from. Must not be null.
     * @param transportCommand Where to put the credentials. Accepts any kind of TransportCommand.
     */
    private void setGitCreds(final GitRepoDoc gitRepoDoc, final TransportCommand<?, ?> transportCommand)
            throws IOException {
        TransportConfigCallback sshCallback = null;

        if (gitRepoDoc.needsCredentials()) {
            final String credentialsId = gitRepoDoc.getCredentialName();

            try {
                // Grab the credentials from the database
                final StoredSecret storedSecret = storedSecrets.get(credentialsId);
                final Credential credential = storedSecret.credential();

                // Note any field of the secrets might be null so handle that
                switch (credential.getCredentialType()) {
                    case USERNAME_PASSWORD -> {
                        if (storedSecret.secret() instanceof final UsernamePasswordSecret usernamePasswordSecret) {
                            String username = usernamePasswordSecret.getUsername();
                            if (username == null) {
                                username = EMPTY;
                            }
                            String password = usernamePasswordSecret.getPassword();
                            if (password == null) {
                                password = EMPTY;
                            }
                            transportCommand.setCredentialsProvider(
                                    new UsernamePasswordCredentialsProvider(username, password));
                        }
                    }
                    case ACCESS_TOKEN -> {
                        if (storedSecret.secret() instanceof final AccessTokenSecret accessTokenSecret) {
                            String accessToken = accessTokenSecret.getAccessToken();
                            if (accessToken == null) {
                                accessToken = EMPTY;
                            }
                            transportCommand.setCredentialsProvider(
                                    new UsernamePasswordCredentialsProvider(GIT_USERNAME, accessToken));
                        }
                    }
                    case SSH_KEY -> {
                        if (storedSecret.secret() instanceof final SshKeySecret sshKeySecret) {
                            sshCallback = new CredentialsJgitSshTransportCallback(
                                    storedSecret, sshKeySecret, tempDir);
                        }
                    }
                    default -> throw new IOException("Unknown type of credentials: " + credential.getCredentialType());
                }
            } catch (final IOException e) {
                throw new IOException("Error getting Git credentials: " + e.getMessage(), e);
            }
        }

        // A TransportCommand holds only one transport callback, so SSH and HTTP have to share it.
        transportCommand.setTransportConfigCallback(new GitRepoTransportConfigCallback(
                sshCallback,
                httpClientProviderCache,
                resolveHttpClientConfiguration(gitRepoDoc),
                HttpClientUtil.headers(gitRepoDoc.getHttpClientConfiguration())));
    }

    /**
     * Resolves the document's HTTP client configuration, turning any key store names it holds into real key
     * stores from the secret store.
     *
     * @return The configuration, or null if the document has none, in which case JGit's own HTTP stack is
     * left in place - which is what every repository created before this setting existed will get.
     */
    private HttpClientConfiguration resolveHttpClientConfiguration(final GitRepoDoc gitRepoDoc) {
        if (gitRepoDoc.getHttpClientConfiguration() == null) {
            return null;
        }
        return httpConfigResolver.resolve(gitRepoDoc.getHttpClientConfiguration());
    }

    /**
     * Creates a git object by cloning the remote repository.
     * Note that the returned object is auto-closeable (try with resources).
     *
     * @param gitWorkDir The directory that is the root of the repo.
     * @return An auto-closeable Git object to use when accessing the repo.
     * @throws IOException if something goes wrong.
     */
    private Git gitConstructForPush(final GitRepoDoc gitRepoDoc, final Path gitWorkDir)
            throws IOException, GitAPIException {

        this.ensureDirectoryExists(gitWorkDir);

        // Wipe everything from the local git Work dir
        this.deleteFileTree(gitWorkDir, false);

        // Clone the remote repo
        // Note depth is 1 - we only want the latest items not the history
        LOGGER.debug(() -> LogUtil.message("Cloning repository '{}' to '{}' for push",
                GitRepoEventLog.removeUserInfo(gitRepoDoc.getUrl()), gitWorkDir));
        final CloneCommand cloneCommand = Git.cloneRepository()
                .setURI(gitRepoDoc.getUrl())
                .setDirectory(gitWorkDir.toFile())
                .setDepth(1)
                .setBranch(gitRepoDoc.getBranch())
                .setCloneAllBranches(false);

        setGitCreds(gitRepoDoc, cloneCommand);

        return cloneCommand.call();
    }

    /**
     * Clones the Git repository represented by gitRepoDoc
     * into the local gitWorkDir.
     *
     * @param gitRepoDoc Holds the settings of the Git Repo.
     * @param gitWorkDir Where to put the Git repo files.
     * @throws IOException If something goes wrong.
     */
    private String gitCloneForPull(final GitRepoDoc gitRepoDoc,
                                   final Path gitWorkDir)
            throws IOException {
        LOGGER.info(() -> LogUtil.message("Cloning repository '{}' to '{}' for pull",
                GitRepoEventLog.removeUserInfo(gitRepoDoc.getUrl()), gitWorkDir));

        // Delete everything under gitWork (including all git stuff)
        this.ensureDirectoryExists(gitWorkDir);
        this.deleteFileTree(gitWorkDir, false);

        final String gitCommit = gitRepoDoc.getCommit();
        if (gitCommit == null || gitCommit.isEmpty()) {
            // No commit data so just do clone
            final CloneCommand cloneCommand = Git.cloneRepository()
                    .setURI(gitRepoDoc.getUrl())
                    .setDirectory(gitWorkDir.toFile())
                    .setDepth(1)
                    .setBranch(gitRepoDoc.getBranch())
                    .setCloneAllBranches(false);
            setGitCreds(gitRepoDoc, cloneCommand);

            try (final Git git = cloneCommand.call()) {

                // The caller stores the commit once the import has worked
                return this.gitGetCurrentRevCommitName(git);

            } catch (final GitAPIException e) {
                final String url = GitRepoEventLog.removeUserInfo(gitRepoDoc.getUrl());
                final String errors = GitRepoEventLog.removeCredentials(walkExceptions(e), gitRepoDoc.getUrl());
                LOGGER.error(() -> LogUtil.message("Git error cloning repository '{}': {}", url, errors));
                LOGGER.debug(() -> "Stack trace of the error cloning the Git repository", e);
                throw new IOException("Git error cloning repository " + url + ":\n" + errors, e);
            }
        } else {
            // We want a particular commit so get everything - all commits
            final CloneCommand cloneCommand = Git.cloneRepository()
                    .setURI(gitRepoDoc.getUrl())
                    .setDirectory(gitWorkDir.toFile())
                    .setBranch(gitRepoDoc.getBranch());
            setGitCreds(gitRepoDoc, cloneCommand);

            try (final Git git = cloneCommand.call()) {
                // Ok that worked; now find the commit in the repo
                git.checkout()
                        .setName(gitCommit)
                        .call();

                // The caller stores the commit once the import has worked
                return this.gitGetCurrentRevCommitName(git);

            } catch (final GitAPIException e) {
                LOGGER.error(() -> LogUtil.message("Error cloning git commit '{}': {}", gitCommit,
                        GitRepoEventLog.removeCredentials(walkExceptions(e), gitRepoDoc.getUrl())));
                LOGGER.debug(() -> "Stack trace of the error cloning the Git commit", e);
                throw new IOException("Git error cloning / checking out commit '"
                                      + gitCommit
                                      + "':\n"
                                      + GitRepoEventLog.removeCredentials(walkExceptions(e), gitRepoDoc.getUrl()),
                                      e);
            }

        }
    }

    /**
     * Generates an error message by walking the causes of an exception.
     *
     * @param e The root exception to look at.
     * @return The error messages from all the causes of the exception.
     */
    String walkExceptions(final Exception e) {
        final StringBuilder buf = new StringBuilder(e.getMessage());
        Throwable cause = e.getCause();
        while (cause != null) {
            buf.append(":\n");
            buf.append(cause.getMessage());
            cause = cause.getCause();
        }

        return buf.toString();
    }

    /**
     * Determines whether updates are available, by looking at the latest
     * commit in the downloaded data from Git and comparing it to the stored
     * value.
     *
     * @param messages   A list of messages to add to. Can be null.
     *                   If present then a diff will be inserted as a sequence of messages.
     * @param gitWorkDir The directory that is the root of the repo.
     * @return An auto-closeable Git object to use when accessing the repo.
     * @throws IOException if something goes wrong.
     */
    private boolean gitUpdatesAvailable(final List<String> messages,
                                        final GitRepoDoc gitRepoDoc,
                                        final Path gitWorkDir)
            throws IOException, GitAPIException {

        this.ensureDirectoryExists(gitWorkDir);

        // Wipe everything from the local git Work dir
        this.deleteFileTree(gitWorkDir, false);

        // Clone the remote repo
        // Note depth is 1 - we only want the latest items not the history
        LOGGER.debug(() -> LogUtil.message(
                "Cloning repository '{}' to '{}' for whether updates are available",
                GitRepoEventLog.removeUserInfo(gitRepoDoc.getUrl()),
                gitWorkDir));

        // Depth to clone - as little as possible to save bandwidth
        int gitCloneDepth = 1;
        if (messages != null) {
            gitCloneDepth = Integer.MAX_VALUE;
        }

        final CloneCommand cloneCommand = Git.cloneRepository()
                .setURI(gitRepoDoc.getUrl())
                .setDirectory(gitWorkDir.toFile())
                .setDepth(gitCloneDepth)
                .setBranch(gitRepoDoc.getBranch())
                .setCloneAllBranches(false);
        setGitCreds(gitRepoDoc, cloneCommand);

        try (final Git git = cloneCommand.call()) {

            final String newGitCommitName = this.gitGetCurrentRevCommitName(git);
            final String oldGitCommitName = gitRepoDao.getHash(gitRepoDoc.getUuid());

            LOGGER.debug(() -> LogUtil.message("Stroom commit: {}; git commit available: {}; match: {}",
                    oldGitCommitName,
                    newGitCommitName,
                    Objects.equals(oldGitCommitName, newGitCommitName)));
            if (messages != null) {
                if (oldGitCommitName == null) {
                    messages.add("Nothing downloaded; remote content available");
                } else {
                    this.generateGitDiff(messages,
                            git,
                            oldGitCommitName,
                            newGitCommitName);
                }
            }
            return !Objects.equals(oldGitCommitName, newGitCommitName);
        }
    }

    /**
     * Returns the current commit name for the currently cloned code
     * - whatever is in the local Git repo on disk.
     *
     * @param git The Git instance to query. Must not be null.
     * @return The string that identifies the commit. Never null.
     * @throws GitAPIException if something goes wrong.
     */
    private String gitGetCurrentRevCommitName(final Git git) throws GitAPIException {
        return git
                .log()
                .setMaxCount(1)
                .call()
                .iterator().next().getName();
    }

    /**
     * Populates the messages with a diff between the two commit hashes.
     *
     * @param messages            The list of messages to add to. Must not be null.
     * @param git                 Represents the Git repo. Must not be null.
     * @param gitRemoteCommitName The hash of the commit we've already got.
     *                            Might be null.
     * @param repoCommitName      The latest hash available in the remote store.
     */
    private void generateGitDiff(final List<String> messages,
                                 final Git git,
                                 final String gitRemoteCommitName,
                                 final String repoCommitName)
            throws IOException {

        // Git/jgit magic to covert a hash into a tree-ish thing
        final String HASH_SUFFIX = "^{tree}";

        // Don't show context lines to avoid UI clutter
        final int NUMBER_OF_CONTEXT_LINES = 0;

        try {
            try (final ObjectReader objReader = git.getRepository().newObjectReader()) {
                final Repository repo = git.getRepository();

                // Parser for the old version
                final CanonicalTreeParser oldTreeIter = new CanonicalTreeParser();
                final ObjectId oldTree = repo.resolve(gitRemoteCommitName + HASH_SUFFIX);
                oldTreeIter.reset(objReader, oldTree);

                // Parser for the new version
                final CanonicalTreeParser newTreeIter = new CanonicalTreeParser();
                final ObjectId newTree = repo.resolve(repoCommitName + HASH_SUFFIX);
                newTreeIter.reset(objReader, newTree);

                // Generate diffs
                final OutputStream diffStream = new ByteArrayOutputStream();
                git.diff()
                        .setOldTree(oldTreeIter)
                        .setNewTree(newTreeIter)
                        .setSourcePrefix("Current/")
                        .setDestinationPrefix("Content Pack/")
                        .setContextLines(NUMBER_OF_CONTEXT_LINES)
                        .setOutputStream(diffStream)
                        .call();
                messages.add(diffStream.toString());
            }
        } catch (final GitAPIException e) {
            LOGGER.error("Error generating a diff: {}", e, e);
            throw new IOException("Error generating a diff for updates: " + walkExceptions(e), e);

        } catch (final IOException e) {
            LOGGER.error("Error generating a diff: {}", e, e);
            throw e;
        }
    }

    @Override
    public boolean areUpdatesAvailable(final List<String> messages,
                                       final GitRepoDoc gitRepoDoc,
                                       final boolean calledFromUi) throws IOException {
        try {
            final boolean updatesAvailable = checkForUpdates(messages, gitRepoDoc);
            gitRepoEventLog.checkForUpdates(gitRepoDoc, calledFromUi, updatesAvailable, null);
            return updatesAvailable;
        } catch (final IOException | RuntimeException e) {
            gitRepoEventLog.checkForUpdates(gitRepoDoc, calledFromUi, null, e);
            throw e;
        }
    }

    /// Does the work of areUpdatesAvailable().
    ///
    /// @param messages   List of messages; used to return the diff. Can be null.
    /// @param gitRepoDoc The thing we want to check for updates. Must not be null.
    /// @return true if updates are available, false if not.
    /// @throws IOException if something goes wrong.
    private boolean checkForUpdates(final List<String> messages, final GitRepoDoc gitRepoDoc) throws IOException {
        LOGGER.debug(() -> LogUtil.message("Checking if updates are available for '{}'",
                GitRepoEventLog.removeUserInfo(gitRepoDoc.getUrl())));

        if (!gitRepoDoc.getUrl().isEmpty()) {
            final Path localDir = pathCreator.toAppPath(config.get().getLocalDir());
            try (final AutoDeletingTempDirectory gitWorkDir = new AutoDeletingTempDirectory(localDir, "gitrepo-")) {

                try {
                    return this.gitUpdatesAvailable(messages, gitRepoDoc, gitWorkDir.getDirectory());

                } catch (final GitAPIException e) {
                    // The message may quote the URL, so the stack trace, which
                    // can't be cleaned, is only logged at debug
                    final String cause = GitRepoEventLog.removeCredentials(walkExceptions(e), gitRepoDoc.getUrl());
                    LOGGER.error(() -> LogUtil.message("Error checking for updates for GitRepo '{}': {}",
                            gitRepoDoc.getName(), cause));
                    LOGGER.debug(() -> "Stack trace of the error checking for updates", e);
                    throw new IOException("Error checking for updates: " + cause, e);
                }
            }
        } else {
            return false;
        }
    }

    /**
     * Safely adds a subdirectory to the parent path given.
     * Ensures that the real path to the resulting 'subdirectory' starts
     * with the real path 'parent'.
     * Note that the 'parent' of the directory you are trying to resolve must
     * already exist on disk, so this isn't a general purpose function.
     * <p>
     * Package public static to allow testing.
     *
     * @param parent       The path that subDirectory should be under. Assumed to
     *                     be safe. Must not be null. Must exist on disk.
     * @param subDirectory The subdirectory path that should be under path.
     *                     Might not be safe so must be checked.
     *                     Must not be null. Might not exist on disk.
     * @return The path on disk to the subdirectory.
     */
    static Path addDirectoryToPath(final Path parent, final Path subDirectory)
            throws IOException {
        Objects.requireNonNull(parent);
        Objects.requireNonNull(subDirectory);

        final Path realPath;
        try {
            realPath = parent.toRealPath();
        } catch (final IOException e) {
            throw new IOException("Parent directory '" + parent + "' does not exist: ");
        }

        final Path subDirPath = realPath.resolve(subDirectory);
        final Path canonicalSubDirPath = subDirPath.toFile().getCanonicalFile().toPath();

        if (!canonicalSubDirPath.startsWith(realPath)) {
            throw new IOException("Invalid sub directory: '" + subDirectory);
        }
        return canonicalSubDirPath;
    }

    /**
     * Class to ensure that the temporary directory gets deleted (if possible).
     */
    public static class AutoDeletingTempDirectory implements AutoCloseable {

        /**
         * The directory that will automatically be deleted.
         */
        private final Path directory;

        /**
         * Constructor.
         *
         * @param location Where to create the temporary directory.
         * @param prefix   The start of the directory name.
         */
        public AutoDeletingTempDirectory(final Path location, final String prefix)
                throws IOException {
            // Try to create parent directories
            if (!location.toFile().exists()) {
                if (!location.toFile().mkdirs()) {
                    throw new IOException("Could not create directories for Git repository");
                }
            }

            // Create the temporary directory
            this.directory = Files.createTempDirectory(location, prefix);
        }

        /**
         * @return The temporary directory.
         */
        public Path getDirectory() {
            return directory;
        }

        /**
         * Automatically deletes the temporary directory.
         *
         * @throws IOException if something goes wrong.
         */
        @Override
        public void close() throws IOException {

            Files.walkFileTree(directory, new SimpleFileVisitor<>() {
                @Override
                public @NonNull FileVisitResult preVisitDirectory(@NonNull final Path dir,
                                                                  @NonNull final BasicFileAttributes attrs) {
                    return FileVisitResult.CONTINUE;
                }

                @Override
                public @NonNull FileVisitResult visitFile(@NonNull final Path p,
                                                          @NonNull final BasicFileAttributes attrs)
                        throws IOException {

                    Files.delete(p);
                    return FileVisitResult.CONTINUE;
                }

                @Override
                public @NonNull FileVisitResult postVisitDirectory(@NonNull final Path dir,
                                                                   final IOException ex)
                        throws IOException {

                    Files.delete(dir);
                    return FileVisitResult.CONTINUE;
                }
            });
        }
    }

    /// Refuses a push before anything is committed, saying why. Not wrapped
    /// with the messages of every exported document.
    static class PushRefusedException extends IOException {

        PushRefusedException(final String message) {
            super(message);
        }
    }
}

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

package stroom.contentstore.impl;

import stroom.contentstore.shared.ContentStoreContentPack;
import stroom.contentstore.shared.ContentStoreContentPackWithDynamicState;
import stroom.contentstore.shared.ContentStoreCreateGitRepoRequest;
import stroom.contentstore.shared.ContentStoreMetadata;
import stroom.contentstore.shared.ContentStoreResource;
import stroom.contentstore.shared.ContentStoreResponse;
import stroom.contentstore.shared.ContentStoreResponse.Status;
import stroom.contentstore.shared.ContentStoreValueResponse;
import stroom.docref.DocRef;
import stroom.event.logging.rs.api.AutoLogged;
import stroom.explorer.api.ExplorerService;
import stroom.explorer.shared.ExplorerNode;
import stroom.explorer.shared.PermissionInheritance;
import stroom.gitrepo.api.GitRepoStorageService;
import stroom.gitrepo.api.GitRepoStore;
import stroom.gitrepo.shared.GitRepoDoc;
import stroom.security.api.SecurityContext;
import stroom.security.shared.AppPermission;
import stroom.security.shared.DocumentPermission;
import stroom.util.logging.LambdaLogger;
import stroom.util.logging.LambdaLoggerFactory;
import stroom.util.logging.LogUtil;
import stroom.util.shared.DocPath;
import stroom.util.shared.EntityServiceException;
import stroom.util.shared.Message;
import stroom.util.shared.NullSafe;
import stroom.util.shared.PageRequest;
import stroom.util.shared.PermissionException;
import stroom.util.shared.ResultPage;
import stroom.util.shared.Severity;
import stroom.util.yaml.YamlUtil;

import jakarta.inject.Inject;
import jakarta.inject.Provider;
import tools.jackson.core.JacksonException;
import tools.jackson.dataformat.yaml.YAMLMapper;

import java.io.BufferedInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.net.MalformedURLException;
import java.net.URI;
import java.net.URISyntaxException;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;

/**
 * REST server-side implementation for the ContentStore stuff.
 */
@SuppressWarnings("unused")
@AutoLogged
public class ContentStoreResourceImpl implements ContentStoreResource {

    private static final LambdaLogger LOGGER = LambdaLoggerFactory.getLogger(ContentStoreResourceImpl.class);

    /**
     * The size of the buffer used to copy stuff around
     */
    private static final int IO_BUF_SIZE = 4096;

    /**
     * Where we get configuration from
     */
    private final Provider<ContentStoreConfig> config;

    /**
     * The store used to create a GitRepo
     */
    private final Provider<GitRepoStore> gitRepoStore;

    /**
     * Provides access to the Explorer Tree
     */
    private final Provider<ExplorerService> explorerService;

    /**
     * Allows this system to automatically pull content
     */
    private final Provider<GitRepoStorageService> gitRepoStorageService;

    /**
     * Checks the user may install and upgrade content packs
     */
    private final Provider<SecurityContext> securityContext;

    /**
     * Allows test code to set a test content store file to use
     */
    private List<String> overrideContentStoreUrls = null;

    /**
     * Allows test code to override Git URLs
     */
    private Map<String, String> overrideGitUrls = null;

    /**
     * Injected constructor.
     *
     * @param config                Where to get configuration data from.
     * @param gitRepoStore          How to create the GitRepoDoc.
     * @param explorerService       How to interact with the Explorer Tree
     * @param gitRepoStorageService How to pull content from Git
     * @param securityContext       Checks the user may install content packs
     */
    @SuppressWarnings("unused")
    @Inject
    public ContentStoreResourceImpl(final Provider<ContentStoreConfig> config,
                                    final Provider<GitRepoStore> gitRepoStore,
                                    final Provider<ExplorerService> explorerService,
                                    final Provider<GitRepoStorageService> gitRepoStorageService,
                                    final Provider<SecurityContext> securityContext) {
        this.config = config;
        this.gitRepoStore = gitRepoStore;
        this.explorerService = explorerService;
        this.gitRepoStorageService = gitRepoStorageService;
        this.securityContext = securityContext;
    }

    /**
     * Method to reset the URLs for use when testing.
     * Ignores the configured or default URLs and adds the given file relative to the given directory.
     * Useful when we want to use a file in the root of the source tree.
     *
     * @param rootDir  The root directory, generated by
     *                 ProjectPathUtil.getRepoRoot().
     * @param filename The name of the file that holds the content store,
     *                 relative to the configFile. Must not be null.
     */
    public synchronized void addTestFileContentStoreUrl(final Path rootDir, final String filename) {
        final URI fileUri = rootDir.resolve(filename).toUri();
        if (overrideContentStoreUrls == null) {
            overrideContentStoreUrls = new ArrayList<>();
        }
        overrideContentStoreUrls.add(fileUri.toString());
    }

    /**
     * Method to reset the URLs for use when testing.
     * Ignores the configured or default URLs and adds the given URL.
     *
     * @param contentStoreUri The URL to add to any other test URLs. Must not be null.
     */
    public synchronized void addTestUriContentStoreUrl(final String contentStoreUri) {
        if (overrideContentStoreUrls == null) {
            overrideContentStoreUrls = new ArrayList<>();
        }
        overrideContentStoreUrls.add(contentStoreUri);
    }

    /**
     * Method to use when testing. Allows the repository URLs in the content pack to be
     * overridden.
     *
     * @param originalUrl The gitUrl that we want to put elsewhere
     * @param newUrl      The new URL that we want to use
     */
    public synchronized void remapGitUrl(final String originalUrl, final String newUrl) {
        if (overrideGitUrls == null) {
            overrideGitUrls = new HashMap<>();
        }
        overrideGitUrls.put(originalUrl, newUrl);
    }

    /**
     * REST method to return the list of content packs to the client.
     *
     * @return A list of content packs. Never returns null but may
     * return an empty list.
     */
    @SuppressWarnings("unused")
    @Override
    public ResultPage<ContentStoreContentPackWithDynamicState> list(final PageRequest pageRequest) {

        // Pull out the existing GitRepos so we know what exists
        final List<DocRef> existingDocRefs = gitRepoStore.get().list();
        final ArrayList<GitRepoDoc> installedGitRepoDocs = new ArrayList<>(existingDocRefs.size());
        for (final DocRef docRef : existingDocRefs) {
            // Not sure if store can return null, but handle it just in case...
            final GitRepoDoc doc = gitRepoStore.get().readDocument(docRef);
            if (doc != null) {
                installedGitRepoDocs.add(doc);
            }
        }

        final List<ContentStoreContentPackWithDynamicState> contentPacksWithState = new ArrayList<>();
        for (final ContentStoreContentPack contentPack : loadConfiguredContentPacks()) {
            // Store the icon URL for access later
            IconPassthroughServlet.addIdToUrl(contentPack.getId(), contentPack.getIconUrl());

            // Check if content pack is installed or upgradable
            final ContentStoreContentPackWithDynamicState cpWithState =
                    new ContentStoreContentPackWithDynamicState(contentPack);
            cpWithState.checkInstallationStatus(installedGitRepoDocs);
            contentPacksWithState.add(cpWithState);
        }

        return ResultPage.createPageLimitedList(contentPacksWithState, pageRequest);
    }

    /// Downloads the content packs of every configured content store. A store
    /// that can't be read is logged and left out.
    ///
    /// @return The content packs, each holding the metadata of its content store.
    List<ContentStoreContentPack> loadConfiguredContentPacks() {
        // Allow tests to override the URLs used for the content store
        final List<String> contentStoreUrls;
        final Map<String, String> gitUrlOverrides;
        synchronized (this) {
            if (NullSafe.hasItems(overrideContentStoreUrls)) {
                contentStoreUrls = new ArrayList<>(overrideContentStoreUrls);
            } else {
                contentStoreUrls = config.get().getContentStoreUrls();
            }
            gitUrlOverrides = overrideGitUrls == null
                    ? Map.of()
                    : new HashMap<>(overrideGitUrls);
        }

        // Grab YAML describing the content store
        final YAMLMapper mapper = YamlUtil.getMapper();
        final List<ContentStoreContentPack> contentPacks = new ArrayList<>();

        for (final String contentStoreUrl : contentStoreUrls) {

            try {
                final URI uri = new URI(contentStoreUrl);
                final ContentStore contentStore;
                try (final InputStream inputStream = new BufferedInputStream(uri.toURL().openStream())) {
                    contentStore = mapper.readValue(inputStream, ContentStore.class);
                }
                // Fill in any extra data needed by the content packs
                for (final ContentStoreContentPack contentPack : contentStore.getContentPacks()) {
                    // Add the content store metadata
                    contentPack.setContentStoreMetadata(contentStore.getMeta());

                    // If testing then override the gitUrl value to point elsewhere
                    // This allows us to use a file: git repo as a cache to speed things up
                    final String gitUrl = contentPack.getGitUrl();
                    final String overrideGitUrl = gitUrlOverrides.get(gitUrl);
                    if (overrideGitUrl != null) {
                        LOGGER.debug("Overriding GitURL '{}' with '{}'", gitUrl, overrideGitUrl);
                        contentPack.overrideGitUrl(overrideGitUrl);
                    }
                    contentPacks.add(contentPack);
                }

            } catch (final URISyntaxException | MalformedURLException e) {
                LOGGER.error("Cannot parse App Store URL '{}'.", contentStoreUrl, e);
            } catch (final JacksonException e) {
                // Includes a store file that can't be parsed, e.g. with no meta section
                LOGGER.error("Cannot parse App Store URL '{}': {}", contentStoreUrl, e.getMessage(), e);
            } catch (final IOException e) {
                LOGGER.error("Cannot connect to App Store URL '{}'.", contentStoreUrl, e);
            }
        }
        return contentPacks;
    }

    /// Finds a content pack sent by the client in the configured content
    /// stores, so its Git settings, Explorer path and name come from the
    /// server, not the client. Only the content store owner ID and pack ID of
    /// the client's copy are used.
    ///
    /// @param requested The content pack in the request.
    /// @return The configured content pack.
    /// @throws EntityServiceException if no configured content store has it.
    private ContentStoreContentPack findConfiguredContentPack(final ContentStoreContentPack requested) {
        final String ownerId = NullSafe.get(requested,
                ContentStoreContentPack::getContentStoreMetadata,
                ContentStoreMetadata::getOwnerId);
        final String packId = NullSafe.get(requested, ContentStoreContentPack::getId);
        return loadConfiguredContentPacks().stream()
                .filter(configured -> Objects.equals(configured.getId(), packId)
                                      && Objects.equals(NullSafe.get(configured,
                        ContentStoreContentPack::getContentStoreMetadata,
                        ContentStoreMetadata::getOwnerId), ownerId))
                .findFirst()
                .orElseThrow(() -> {
                    // Expected if the content store has changed, so not an error
                    LOGGER.warn("Refused content pack '{}' of content store '{}' as no configured "
                                + "content store has it", packId, ownerId);
                    return new EntityServiceException("Content pack '" + packId
                                                      + "' isn't in any configured content store, "
                                                      + "or the content store can't be reached");
                });
    }

    /// Refuses a user who may not install, upgrade or check content packs for
    /// updates. Installing creates and replaces content, as an import does.
    ///
    /// @throws PermissionException if the user lacks Import Configuration.
    private void checkCanImport() {
        final SecurityContext securityContext = this.securityContext.get();
        if (!securityContext.hasAppPermission(AppPermission.IMPORT_CONFIGURATION)) {
            LOGGER.warn(() -> LogUtil.message(
                    "Refused content store request from '{}' without the {} permission",
                    securityContext.getUserRef(), AppPermission.IMPORT_CONFIGURATION.getDisplayValue()));
            throw new PermissionException(securityContext.getUserRef(),
                    "You need the " + AppPermission.IMPORT_CONFIGURATION.getDisplayValue()
                    + " permission to install, upgrade or check content packs for updates");
        }
    }

    /**
     * Checks to see if a GitRepo exists that matches the content pack.
     * Not a full check to see if there is a match; just compare
     * content store owner ID and content pack ID.
     *
     * @param contentPack The content pack to check for a match.
     * @return true if the GitRepo already exists; false if not.
     */
    @Override
    public boolean exists(final ContentStoreContentPack contentPack) {
        final List<DocRef> existingDocRefs = gitRepoStore.get().list();
        for (final DocRef existingDocRef : existingDocRefs) {
            final GitRepoDoc existingGitRepoDoc = gitRepoStore.get().readDocument(existingDocRef);
            if (contentPack.matches(existingGitRepoDoc)) {
                return true;
            }
        }
        return false;
    }

    /**
     * Creates a GitRepoDoc from a Content Pack.
     *
     * @param createGitRepoRequest The request holding the content pack
     *                             that holds the data for the GitRepoDoc.
     */
    @Override
    public ContentStoreResponse create(final ContentStoreCreateGitRepoRequest createGitRepoRequest) {
        // Thrown, so automatic logging audits a refusal as a failure
        checkCanImport();
        // Only the credential is the user's choice; everything else comes
        // from the configured content store
        final ContentStoreContentPack contentPack = findConfiguredContentPack(
                createGitRepoRequest.getContentPack());

        boolean isMockEnvironment = false;

        // Return value
        ContentStoreResponse response;

        final List<Message> messages = new ArrayList<>();

        if (this.exists(contentPack)) {
            LOGGER.error("Content pack already exists within Stroom");
            response = new ContentStoreResponse(ContentStoreResponse.Status.ALREADY_EXISTS,
                    "Content pack already exists");
        } else {
            try {
                // Put the document into the Explorer Tree
                final DocPath docPathToGitRepo = DocPath.fromPathString(contentPack.getStroomPath());
                final ExplorerNode parentNode = explorerService.get().ensureFolderPath(docPathToGitRepo,
                        PermissionInheritance.DESTINATION);
                final ExplorerNode gitRepoNode = explorerService.get().create(
                        GitRepoDoc.TYPE,
                        contentPack.getGitRepoName(),
                        parentNode,
                        PermissionInheritance.DESTINATION);

                final DocRef docRef;
                if (gitRepoNode == null) {
                    LOGGER.warn("In a Mock environment? No explorer node; creating GitRepo directly.");
                    isMockEnvironment = true;
                    docRef = gitRepoStore.get().createDocument(contentPack.getGitRepoName());
                } else {
                    // Update the GitRepoDoc
                    docRef = gitRepoNode.getDocRef();
                }
                GitRepoDoc gitRepoDoc = gitRepoStore.get().readDocument(docRef);
                gitRepoDoc = contentPack.updateSettingsIn(gitRepoDoc);

                // Add credentials if necessary
                if (contentPack.getGitNeedsAuth()) {
                    messages.add(new Message(Severity.INFO, "Adding credentials for pull"));
                    gitRepoDoc = gitRepoDoc.copy().credentialName(createGitRepoRequest.getCredentialName()).build();
                }

                // Write doc to DB
                gitRepoStore.get().writeDocument(gitRepoDoc);

                // Do the pull
                final List<Message> pullMessages = gitRepoStorageService.get().importDoc(
                        gitRepoDoc,
                        isMockEnvironment,
                        false);
                messages.addAll(pullMessages);

                // Tell the user it worked
                response = this.createOkResponse("Created", contentPack, messages);

            } catch (final IOException e) {
                response = this.createErrResponse(
                        "Error pulling files from Content Pack: " + e.getMessage(),
                        messages,
                        e);
            } catch (final RuntimeException e) {
                response = this.createErrResponse(
                        "Error creating Content Pack: " + e.getMessage(),
                        messages,
                        e);
            }
        }

        return response;
    }

    /**
     * Creates the response to send back to the client if everything went ok.
     *
     * @param operation   String describing what we've done - Created, Upgraded etc.
     * @param contentPack The content pack we were trying to import.
     * @param messages    The list of messages to send back.
     * @return The response to send back. Never null.
     */
    private ContentStoreResponse createOkResponse(
            final String operation,
            final ContentStoreContentPack contentPack,
            final List<Message> messages) {

        final StringBuilder buf = new StringBuilder(operation);
        buf.append(" '");
        buf.append(contentPack.getUiName());
        buf.append("'");
        // The pack is installed, so the status stays OK, but documents that
        // failed to import must not look like a clean install
        if (hasErrors(messages)) {
            buf.append(" with errors");
        }
        buf.append("\n");
        for (final Message m : messages) {
            buf.append('\n');
            buf.append(m);
        }

        return new ContentStoreResponse(ContentStoreResponse.Status.OK, buf.toString());
    }

    /// Refuses an upgrade of a content pack whose Git repo the user can't edit.
    ///
    /// @param gitRepoDoc The installed Git repo of the content pack.
    /// @throws PermissionException if the user lacks Edit on it.
    private void checkCanEdit(final GitRepoDoc gitRepoDoc) {
        final SecurityContext securityContext = this.securityContext.get();
        if (!securityContext.hasDocumentPermission(gitRepoDoc.asDocRef(), DocumentPermission.EDIT)) {
            LOGGER.warn(() -> LogUtil.message("Refused upgrade of content pack Git repo '{}' by '{}' without Edit",
                    gitRepoDoc.getName(), securityContext.getUserRef()));
            throw new PermissionException(securityContext.getUserRef(),
                    "You need Edit permission on the Git repository of this content pack to upgrade it");
        }
    }

    private static boolean hasErrors(final List<Message> messages) {
        return messages.stream().anyMatch(m -> m.getSeverity().greaterThanOrEqual(Severity.ERROR));
    }

    /**
     * Returns the response if something goes wrong.
     *
     * @param errorMessage The error message to send back.
     * @param messages     List of messages. Can be null or empty.
     * @param cause        The exception, if any. Can be null.
     * @return The response. Never null.
     */
    private ContentStoreResponse createErrResponse(
            final String errorMessage,
            final List<Message> messages,
            final Exception cause) {

        final StringBuilder buf = new StringBuilder(errorMessage);
        if (cause != null) {
            buf.append("\n    ");
            buf.append(cause.getMessage());
        }
        if (messages != null && !messages.isEmpty()) {
            buf.append("\n\nAdditional information:");
            for (final Message m : messages) {
                buf.append("\n    ");
                buf.append(m);
            }
        }

        LOGGER.error("Error creating Content Pack: \n{}",
                buf,
                cause);

        return new ContentStoreResponse(Status.GENERAL_ERR, buf.toString());
    }

    @Override
    public ContentStoreValueResponse<Boolean> checkContentUpgradeAvailable(final ContentStoreContentPack contentPack) {
        // Thrown, so automatic logging audits a refusal as a failure. The
        // client's pack is only used to find the installed Git repo, whose
        // stored settings are checked.
        checkCanImport();

        try {
            // Find a matching GitRepoDoc
            GitRepoDoc gitRepoDoc = null;
            final List<DocRef> existingDocRefs = gitRepoStore.get().list();
            for (final DocRef existingDocRef : existingDocRefs) {
                final GitRepoDoc existingGitRepoDoc = gitRepoStore.get().readDocument(existingDocRef);
                if (contentPack.matches(existingGitRepoDoc)) {
                    gitRepoDoc = existingGitRepoDoc;
                    break;
                }
            }

            // Check if updates are available for this doc
            Boolean retval = Boolean.FALSE;
            if (gitRepoDoc != null) {
                retval = gitRepoStorageService.get().areUpdatesAvailable(null, gitRepoDoc, false);
            }

            return new ContentStoreValueResponse<>(
                    true,
                    retval,
                    null);

        } catch (final IOException e) {

            final StringBuilder buf =
                    new StringBuilder("Error checking whether the content pack \"");
            buf.append(contentPack.getUiName());
            buf.append("\" can be upgraded:\n    ");
            buf.append(e.getMessage());

            LOGGER.error("{}",
                    buf,
                    e);

            return new ContentStoreValueResponse<>(false,
                    null,
                    buf.toString());
        }
    }

    @Override
    public ContentStoreResponse upgradeContentPack(final ContentStoreContentPack requestedContentPack) {
        // Thrown, so automatic logging audits a refusal as a failure
        checkCanImport();
        // The new Git settings come from the configured content store, not the client
        final ContentStoreContentPack contentPack = findConfiguredContentPack(requestedContentPack);

        final ArrayList<Message> messages = new ArrayList<>();
        try {
            // Find a matching GitRepoDoc
            GitRepoDoc gitRepoDoc = null;
            final List<DocRef> existingDocRefs = gitRepoStore.get().list();
            for (final DocRef existingDocRef : existingDocRefs) {
                final GitRepoDoc existingGitRepoDoc = gitRepoStore.get().readDocument(existingDocRef);
                if (contentPack.matches(existingGitRepoDoc)) {
                    gitRepoDoc = existingGitRepoDoc;
                    break;
                }
            }

            if (gitRepoDoc == null) {
                throw new IOException("Cannot upgrade Content Pack as it is not installed");
            }
            // The pull replaces the Git repo's content, so it needs Edit, as a
            // pull from the Git repo settings does. Thrown, so automatic
            // logging audits it as a failure.
            checkCanEdit(gitRepoDoc);

            // Do a pack upgrade
            // i.e. copy settings from Content Pack into GitRepo
            final GitRepoDoc upgradedDoc = contentPack.updateSettingsIn(gitRepoDoc);

            // Pull down any new content
            messages.addAll(this.gitRepoStorageService.get().importDoc(upgradedDoc, false, false));

            // Save the new settings only once everything is imported, so later
            // pulls and checks for updates use them, and a failed upgrade still
            // shows the pack as upgradable so it can be tried again
            if (!hasErrors(messages)) {
                gitRepoStore.get().writeDocument(upgradedDoc);
            }

            return createOkResponse("Upgraded", contentPack, messages);

        } catch (final IOException e) {
            return this.createErrResponse("Error upgrading content pack",
                    messages,
                    e);
        }

    }

}

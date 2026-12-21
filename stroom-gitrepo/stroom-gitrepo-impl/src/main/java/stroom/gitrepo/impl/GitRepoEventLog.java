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

package stroom.gitrepo.impl;

import stroom.event.logging.api.StroomEventLoggingService;
import stroom.gitrepo.shared.GitRepoDoc;
import stroom.util.logging.LambdaLogger;
import stroom.util.logging.LambdaLoggerFactory;
import stroom.util.shared.NullSafe;

import event.logging.ExportEventAction;
import event.logging.ImportEventAction;
import event.logging.MultiObject;
import event.logging.OtherObject;
import event.logging.Outcome;
import event.logging.Resource;
import event.logging.ViewEventAction;
import event.logging.util.EventLoggingUtil;
import jakarta.inject.Inject;
import org.eclipse.jgit.transport.URIish;
import org.jspecify.annotations.Nullable;

import java.net.URISyntaxException;
import java.util.Objects;
import java.util.regex.Pattern;

/// Logs audit events for pushes of a Git repository, from the UI or from the
/// scheduled job, and for pulls and checks for updates, from the UI or the
/// content store.
public class GitRepoEventLog {

    private static final LambdaLogger LOGGER = LambdaLoggerFactory.getLogger(GitRepoEventLog.class);

    static final String TYPE_ID = "GitRepoPush";

    static final String PULL_TYPE_ID = "GitRepoPull";

    static final String CHECK_FOR_UPDATES_TYPE_ID = "GitRepoCheckForUpdates";

    // Ends the description of a push from the UI that found nothing to push
    static final String NOTHING_TO_PUSH = ": nothing to push";

    // Names the Git repo in a request that didn't say which one
    static final String UNKNOWN_REPO = "(not given)";

    // Logged in place of a URL that can't be parsed, as it may hold a password
    static final String UNREADABLE_URL = "(URL not shown as it cannot be parsed)";

    // The most characters of an error message to put in the event
    static final int MAX_DESCRIPTION_LENGTH = 1_000;

    // Put in place of a password or token found in an error message
    static final String MASK = "***";

    private static final String FILE_SCHEME = "file";
    private static final String PARAGRAPH_BREAK = "\n\n";

    // Shorter passwords and user names are left in error messages as they are
    // too likely to match ordinary words; the URL forms are still removed
    private static final int MIN_PASSWORD_LENGTH_TO_MASK = 4;
    private static final int MIN_TOKEN_LENGTH_TO_MASK = 8;

    // The user info of any URL in a piece of text, up to the last '@' before the
    // next '/' or white space, so a password holding an '@' is removed whole
    private static final Pattern URL_USER_INFO_IN_TEXT =
            Pattern.compile("([A-Za-z][A-Za-z0-9+.-]*://)[^\\s/]*@");

    private final StroomEventLoggingService eventLoggingService;

    /// Injected constructor.
    ///
    /// @param eventLoggingService Where to log the events.
    @Inject
    public GitRepoEventLog(final StroomEventLoggingService eventLoggingService) {
        this.eventLoggingService = eventLoggingService;
    }

    /// Logs a push of a Git repository.
    ///
    /// @param gitRepoDoc The Git repository that was pushed. When a request
    ///                   fails before the stored document is found, only its
    ///                   UUID may be known.
    /// @param scheduled  True if the scheduled job pushed it, false if a user did.
    /// @param commit     The ID of the commit that was pushed, or null if the
    ///                   push failed before a commit was pushed.
    /// @param e          Why the push failed, or null if it succeeded.
    public void push(final GitRepoDoc gitRepoDoc,
                     final boolean scheduled,
                     @Nullable final String commit,
                     @Nullable final Exception e) {
        logPush(gitRepoDoc, scheduled, commit, e, "");
    }

    /// Logs a push from the UI that found nothing to push. Nothing went wrong,
    /// so the event is a success without a commit.
    ///
    /// @param gitRepoDoc The Git repository the user pushed.
    public void nothingToPush(final GitRepoDoc gitRepoDoc) {
        logPush(gitRepoDoc, false, null, null, NOTHING_TO_PUSH);
    }

    /// Logs a pull of a Git repository.
    ///
    /// @param gitRepoDoc   The Git repository that was pulled. When a request
    ///                     fails before the stored document is found, only its
    ///                     UUID may be known.
    /// @param calledFromUi True if a user pulled from the Git repo settings,
    ///                     false if the content store pulled it to install or
    ///                     upgrade a content pack.
    /// @param commit       The ID of the commit that was pulled, or null if the
    ///                     pull failed before it was cloned.
    /// @param e            Why the pull failed, or null if it succeeded.
    public void pull(final GitRepoDoc gitRepoDoc,
                     final boolean calledFromUi,
                     @Nullable final String commit,
                     @Nullable final Exception e) {
        try {
            final String url = removeUserInfo(gitRepoDoc.getUrl());
            final ImportEventAction.Builder<Void> action = ImportEventAction.builder()
                    .withSource(MultiObject.builder()
                            .addResource(Resource.builder()
                                    .withURL(url)
                                    .build())
                            .build())
                    .withDestination(MultiObject.builder()
                            .addObject(toOtherObject(gitRepoDoc))
                            .build())
                    .addData(EventLoggingUtil.createData("Branch", gitRepoDoc.getBranch()))
                    .addData(EventLoggingUtil.createData("Path", gitRepoDoc.getPath()))
                    .withOutcome(createOutcome(gitRepoDoc.getUrl(), e));
            if (commit != null) {
                action.addData(EventLoggingUtil.createData("Commit", commit));
            }

            eventLoggingService.log(
                    PULL_TYPE_ID,
                    (calledFromUi ? "Pull" : "Content store pull")
                    + " of Git repo " + describe(gitRepoDoc, "from", url),
                    action.build());

        } catch (final RuntimeException ex) {
            LOGGER.error("Unable to create event!", ex);
        }
    }

    /// Logs a check for updates of a Git repository, which fetches from the
    /// remote and compares it with the commit last pulled.
    ///
    /// @param gitRepoDoc       The Git repository that was checked. When a
    ///                         request fails before the stored document is
    ///                         found, only its UUID may be known.
    /// @param calledFromUi     True if a user checked from the Git repo settings,
    ///                         false if the content store checked an installed
    ///                         content pack.
    /// @param updatesAvailable Whether updates were found, or null if the
    ///                         check failed.
    /// @param e                Why the check failed, or null if it succeeded.
    public void checkForUpdates(final GitRepoDoc gitRepoDoc,
                                final boolean calledFromUi,
                                @Nullable final Boolean updatesAvailable,
                                @Nullable final Exception e) {
        try {
            final String url = removeUserInfo(gitRepoDoc.getUrl());
            final ViewEventAction.Builder<Void> action = ViewEventAction.builder()
                    .addObject(toOtherObject(gitRepoDoc))
                    .addResource(Resource.builder()
                            .withURL(url)
                            .build())
                    .addData(EventLoggingUtil.createData("Branch", gitRepoDoc.getBranch()))
                    .addData(EventLoggingUtil.createData("Path", gitRepoDoc.getPath()))
                    .withOutcome(createOutcome(gitRepoDoc.getUrl(), e));
            if (updatesAvailable != null) {
                action.addData(EventLoggingUtil.createData("UpdatesAvailable", updatesAvailable.toString()));
            }

            eventLoggingService.log(
                    CHECK_FOR_UPDATES_TYPE_ID,
                    (calledFromUi ? "Check for updates" : "Content store check for updates")
                    + " of Git repo " + describe(gitRepoDoc, "from", url),
                    action.build());

        } catch (final RuntimeException ex) {
            LOGGER.error("Unable to create event!", ex);
        }
    }

    private void logPush(final GitRepoDoc gitRepoDoc,
                         final boolean scheduled,
                         @Nullable final String commit,
                         @Nullable final Exception e,
                         final String descriptionSuffix) {
        try {
            final String url = removeUserInfo(gitRepoDoc.getUrl());
            final ExportEventAction.Builder<Void> action = ExportEventAction.builder()
                    .withSource(MultiObject.builder()
                            .addObject(toOtherObject(gitRepoDoc))
                            .build())
                    .withDestination(MultiObject.builder()
                            .addResource(Resource.builder()
                                    .withURL(url)
                                    .build())
                            .build())
                    .addData(EventLoggingUtil.createData("Branch", gitRepoDoc.getBranch()))
                    .addData(EventLoggingUtil.createData("Path", gitRepoDoc.getPath()))
                    .withOutcome(createOutcome(gitRepoDoc.getUrl(), e));
            if (commit != null) {
                action.addData(EventLoggingUtil.createData("Commit", commit));
            }

            eventLoggingService.log(
                    TYPE_ID,
                    (scheduled ? "Scheduled push" : "Push")
                    + " of Git repo " + describe(gitRepoDoc, "to", url)
                    + descriptionSuffix,
                    action.build());

        } catch (final RuntimeException ex) {
            LOGGER.error("Unable to create event!", ex);
        }
    }

    private static OtherObject toOtherObject(final GitRepoDoc gitRepoDoc) {
        return OtherObject.builder()
                .withId(gitRepoDoc.getUuid())
                .withType(GitRepoDoc.TYPE)
                .withName(gitRepoDoc.getName())
                .build();
    }

    /// Describes the Git repo for an event: its quoted name, or its UUID if
    /// the name isn't known, then the URL if there is one.
    ///
    /// @param gitRepoDoc The Git repository.
    /// @param preposition The word before the URL, e.g. "to".
    /// @param url         The URL without user info, or "" if there is none.
    /// @return The description.
    static String describe(final GitRepoDoc gitRepoDoc,
                           final String preposition,
                           final String url) {
        final String repo;
        if (!NullSafe.isBlankString(gitRepoDoc.getName())) {
            repo = "\"" + gitRepoDoc.getName() + "\"";
        } else if (!NullSafe.isBlankString(gitRepoDoc.getUuid())) {
            repo = gitRepoDoc.getUuid();
        } else {
            repo = UNKNOWN_REPO;
        }
        return url.isEmpty()
                ? repo
                : repo + " " + preposition + " " + url;
    }

    /// Removes any user name or password from a URL so it can't reach the audit log.
    /// Uses JGit's parser, as JGit uses it to find the user name and password.
    ///
    /// @param url The URL, which may be null.
    /// @return The URL without user info, an empty string if the URL is blank,
    /// or a placeholder if a network URL can't be parsed.
    static String removeUserInfo(@Nullable final String url) {
        if (NullSafe.isBlankString(url)) {
            return "";
        }
        try {
            final URIish uri = new URIish(url);
            // A network URL that JGit finds no host in may still hold a password
            if (uri.getHost() == null
                && uri.getScheme() != null
                && !FILE_SCHEME.equals(uri.getScheme())) {
                return UNREADABLE_URL;
            }
            return uri.setUser(null).setPass(null).toString();
        } catch (final URISyntaxException e) {
            // The parser's message quotes the URL, which may hold a password
            LOGGER.debug("Can't parse Git URL for the audit event");
            return UNREADABLE_URL;
        }
    }

    /// Creates the outcome of the push for the event.
    ///
    /// @param url The URL of the Git repository, which may hold a user name and
    ///            password that must be kept out of the description.
    /// @param e   Why the push failed, or null if it succeeded.
    /// @return null if it succeeded, otherwise a failed outcome holding the
    /// first paragraph of the error message, without credentials, cut to a
    /// maximum length.
    static @Nullable Outcome createOutcome(@Nullable final String url,
                                           @Nullable final Exception e) {
        if (e == null) {
            return null;
        }
        String description = removeCredentials(
                Objects.requireNonNullElse(e.getMessage(), e.getClass().getSimpleName()),
                url);
        final int paragraphEnd = description.indexOf(PARAGRAPH_BREAK);
        if (paragraphEnd >= 0) {
            description = description.substring(0, paragraphEnd);
        }
        if (description.length() > MAX_DESCRIPTION_LENGTH) {
            description = description.substring(0, MAX_DESCRIPTION_LENGTH) + "...";
        }
        return EventLoggingUtil.createOutcome(false, description);
    }

    /// Removes the user name and password of the Git repository's URL from a
    /// piece of text, such as an error message from JGit, which may quote the URL.
    ///
    /// @param text The text to clean.
    /// @param url  The URL of the Git repository, or null.
    /// @return The text without the URL's user name or password.
    static String removeCredentials(final String text,
                                    @Nullable final String url) {
        String cleaned = text;
        if (!NullSafe.isBlankString(url)) {
            cleaned = cleaned.replace(url, removeUserInfo(url));
            try {
                final URIish uri = new URIish(url);
                final String pass = uri.getPass();
                if (pass != null && pass.length() >= MIN_PASSWORD_LENGTH_TO_MASK) {
                    cleaned = cleaned.replace(pass, MASK);
                }
                // An access token is often given as the user name of an HTTP URL
                final String user = uri.getUser();
                if (user != null
                    && user.length() >= MIN_TOKEN_LENGTH_TO_MASK
                    && uri.getScheme() != null
                    && uri.getScheme().startsWith("http")) {
                    cleaned = cleaned.replace(user, MASK);
                }
            } catch (final URISyntaxException e) {
                // The URL itself has already been replaced
            }
        }
        return URL_USER_INFO_IN_TEXT.matcher(cleaned).replaceAll("$1");
    }
}

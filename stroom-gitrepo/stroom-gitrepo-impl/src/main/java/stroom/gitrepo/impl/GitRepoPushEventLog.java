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
import event.logging.MultiObject;
import event.logging.OtherObject;
import event.logging.Outcome;
import event.logging.Resource;
import event.logging.util.EventLoggingUtil;
import jakarta.inject.Inject;
import org.eclipse.jgit.transport.URIish;
import org.jspecify.annotations.Nullable;

import java.net.URISyntaxException;
import java.util.Objects;

/// Logs an audit event for each scheduled push of a Git repository.
/// A push from the UI is logged by the REST resource instead.
public class GitRepoPushEventLog {

    private static final LambdaLogger LOGGER = LambdaLoggerFactory.getLogger(GitRepoPushEventLog.class);

    static final String TYPE_ID = "GitRepoPush";

    // Logged in place of a URL that can't be parsed, as it may hold a password
    static final String UNREADABLE_URL = "(URL not shown as it cannot be parsed)";

    // The most characters of an error message to put in the event
    static final int MAX_DESCRIPTION_LENGTH = 1_000;

    private static final String FILE_SCHEME = "file";
    private static final String PARAGRAPH_BREAK = "\n\n";

    private final StroomEventLoggingService eventLoggingService;

    /// Injected constructor.
    ///
    /// @param eventLoggingService Where to log the events.
    @Inject
    public GitRepoPushEventLog(final StroomEventLoggingService eventLoggingService) {
        this.eventLoggingService = eventLoggingService;
    }

    /// Logs a scheduled push of a Git repository.
    ///
    /// @param gitRepoDoc The Git repository that was pushed.
    /// @param commit     The ID of the commit that was pushed, or null if the
    ///                   push failed before a commit was pushed.
    /// @param e          Why the push failed, or null if it succeeded.
    public void scheduledPush(final GitRepoDoc gitRepoDoc,
                              @Nullable final String commit,
                              @Nullable final Exception e) {
        try {
            final String url = removeUserInfo(gitRepoDoc.getUrl());
            final ExportEventAction.Builder<Void> action = ExportEventAction.builder()
                    .withSource(MultiObject.builder()
                            .addObject(OtherObject.builder()
                                    .withId(gitRepoDoc.getUuid())
                                    .withType(gitRepoDoc.getType())
                                    .withName(gitRepoDoc.getName())
                                    .build())
                            .build())
                    .withDestination(MultiObject.builder()
                            .addResource(Resource.builder()
                                    .withURL(url)
                                    .build())
                            .build())
                    .addData(EventLoggingUtil.createData("Branch", gitRepoDoc.getBranch()))
                    .addData(EventLoggingUtil.createData("Path", gitRepoDoc.getPath()))
                    .withOutcome(createOutcome(e));
            if (commit != null) {
                action.addData(EventLoggingUtil.createData("Commit", commit));
            }

            eventLoggingService.log(
                    TYPE_ID,
                    "Scheduled push of Git repo \"" + gitRepoDoc.getName() + "\" to " + url,
                    action.build());

        } catch (final RuntimeException ex) {
            LOGGER.error("Unable to create event!", ex);
        }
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
            LOGGER.debug("Can't parse Git URL for the audit event: {}", e.getMessage());
            return UNREADABLE_URL;
        }
    }

    /// Creates the outcome of the push for the event.
    ///
    /// @param e Why the push failed, or null if it succeeded.
    /// @return null if it succeeded, otherwise a failed outcome holding the
    /// first paragraph of the error message, cut to a maximum length.
    static @Nullable Outcome createOutcome(@Nullable final Exception e) {
        if (e == null) {
            return null;
        }
        String description = Objects.requireNonNullElse(e.getMessage(), e.getClass().getSimpleName());
        final int paragraphEnd = description.indexOf(PARAGRAPH_BREAK);
        if (paragraphEnd >= 0) {
            description = description.substring(0, paragraphEnd);
        }
        if (description.length() > MAX_DESCRIPTION_LENGTH) {
            description = description.substring(0, MAX_DESCRIPTION_LENGTH) + "...";
        }
        return EventLoggingUtil.createOutcome(false, description);
    }
}

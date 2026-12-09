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
import event.logging.Resource;
import event.logging.util.EventLoggingUtil;
import jakarta.inject.Inject;
import org.jspecify.annotations.Nullable;

import java.util.regex.Pattern;

/// Logs an audit event for each scheduled push of a Git repository.
/// A push from the UI is logged by the REST resource instead.
public class GitRepoPushEventLog {

    private static final LambdaLogger LOGGER = LambdaLoggerFactory.getLogger(GitRepoPushEventLog.class);

    static final String TYPE_ID = "GitRepoPush";

    // Matches the user info in a URL such as https://user:secret@host/repo.git
    private static final Pattern URL_USER_INFO = Pattern.compile("(?<=//)[^/@]*@");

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
    ///                   push failed before a commit was made.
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
                    .withOutcome(EventLoggingUtil.createOutcome(e));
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
    ///
    /// @param url The URL, which may be null.
    /// @return The URL without user info, or an empty string if the URL is null.
    static String removeUserInfo(@Nullable final String url) {
        return NullSafe.isBlankString(url)
                ? ""
                : URL_USER_INFO.matcher(url).replaceFirst("");
    }
}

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

package stroom.gitrepo.api;

import stroom.gitrepo.shared.GitRepoDoc;
import stroom.util.shared.Message;

import java.io.IOException;
import java.util.List;

/**
 * Class to call the ImportExport mechanism to handle the import and export to
 * local Git repositories, then to sync the local repo with a remote repo.
 */
public interface GitRepoStorageService {

    /**
     * Called by pressing the Git Settings 'Push to Git' button.
     * @param gitRepoDoc    The document that we're pushing the button on.
     *                      Must not be null.
     * @param commitMessage The Git commit message. Must not be null.
     * @param calledFromUi True if the method is being called from the UI over
     *                     REST, false if being called from a Job.
     *                     Affects how some errors are handled.
     * @return The export summary. Might return if the export hasn't yet taken
     * place.
     * @throws IOException if something goes wrong
     */
    List<Message> exportDoc(GitRepoDoc gitRepoDoc,
                            final String commitMessage,
                            boolean calledFromUi)
        throws IOException;

    /**
     * Called when the user presses the Pull from Git button in the UI, or
     * when the content store installs or upgrades a content pack.
     * Logs an audit event for the pull.
     *
     * @param gitRepoDoc The document holding the Git repo settings
     * @param isMockEnvironment Whether we're in a Mock environment during testing
     *                          thus ExplorerTree isn't there.
     * @param calledFromUi True if called from the Git repo settings in the UI,
     *                     false if called by the content store.
     * @return A list of messages about the import, including an error for
     * each document that failed to import.
     * @throws IOException if something goes wrong
     */
    List<Message> importDoc(GitRepoDoc gitRepoDoc,
                            boolean isMockEnvironment,
                            boolean calledFromUi) throws IOException;

    /**
     * Checks if any updates are available in the Git Repo, and logs an audit
     * event for the check.
     * @param messages List to add messages to. Can be null if extra
     *                 info isn't needed.
     * @param gitRepoDoc The thing we want to check for updates. Must not be null.
     * @param calledFromUi True if a user is checking from the Git repo settings,
     *                     false if the content store is checking a content pack.
     * @return true if updates are available, false if not.
     * @throws IOException if something goes wrong.
     */
    boolean areUpdatesAvailable(List<String> messages,
                                GitRepoDoc gitRepoDoc,
                                boolean calledFromUi) throws IOException;

}

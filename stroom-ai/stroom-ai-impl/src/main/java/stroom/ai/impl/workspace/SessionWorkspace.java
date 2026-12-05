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

package stroom.ai.impl.workspace;

import stroom.ai.impl.workspace.ChatWorkspace.Entry;

import java.nio.file.Path;
import java.time.Instant;
import java.time.ZoneOffset;
import java.time.format.DateTimeFormatter;
import java.util.Collections;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.Predicate;
import java.util.function.Supplier;

/// The workspace of one session, as a tool call sees it: the files of a [ChatWorkspace] for one chat, so a tool
/// doesn't need to know which chat it is called in, and can only reach that chat's files. The workspace is still
/// held by chat (see [ChatWorkspace]).
///
/// One is made for each tool call, and it keeps the files written through it (and not since deleted), so the
/// call's result can say which files it wrote (see [#written()]).
///
/// A chat's workspace lasts as long as the chat. An MCP session's lasts only as long as the session
/// ([#forItsSessionOnly]), so a file missing from its `/outputs/` is said to be gone with an earlier session, and
/// which tool to call again to make it ([#earlierSessionNote]): seen in eval case 56, an agent in a new session ran
/// jq on a result an earlier session had saved, then listed `/outputs`, before calling the tool again.
public final class SessionWorkspace {

    private static final DateTimeFormatter FILE_TIME = DateTimeFormatter.ofPattern("yyyyMMdd-HHmmss");
    private static final int MAX_NAME_TRIES = 1000;
    // The paths held by calls for files they are about to write, by chat, for every session on this node: each call
    // has its own SessionWorkspace, so the holds are shared between them. The value is when the path was held.
    private static final ConcurrentHashMap<Hold, Instant> HELD = new ConcurrentHashMap<>();

    private final ChatWorkspace workspace;
    private final int chatId;
    // The paths this call holds, released when it writes them or when it ends.
    private final Set<WorkspacePath> holds = ConcurrentHashMap.newKeySet();
    // The files written through this, in the order first written, less any since deleted.
    private final Set<WorkspacePath> written = Collections.synchronizedSet(new LinkedHashSet<>());
    // For a workspace that lasts only as long as its session, whether a name is a tool's (a folder of /outputs/
    // named for the tool that writes it); null for one that lasts (a chat's).
    private final Predicate<String> toolNames;

    /// @param workspace The workspaces of all chats.
    /// @param chatId    The chat whose workspace this is.
    public SessionWorkspace(final ChatWorkspace workspace, final int chatId) {
        this(workspace, chatId, null);
    }

    private SessionWorkspace(final ChatWorkspace workspace, final int chatId, final Predicate<String> toolNames) {
        this.workspace = Objects.requireNonNull(workspace, "workspace");
        this.chatId = chatId;
        this.toolNames = toolNames;
    }

    /// @param workspace The workspaces of all chats.
    /// @param chatId    The (hidden) chat holding the session's workspace.
    /// @param toolNames Whether a name is a tool's, to name the tool that writes a folder of `/outputs/`.
    /// @return The workspace of a session it lasts only as long as (an MCP session's): a file missing from its
    ///         `/outputs/` is said to be gone with an earlier session ([#earlierSessionNote]).
    public static SessionWorkspace forItsSessionOnly(final ChatWorkspace workspace,
                                                     final int chatId,
                                                     final Predicate<String> toolNames) {
        return new SessionWorkspace(workspace, chatId, Objects.requireNonNull(toolNames, "toolNames"));
    }

    /// @param path A path in the workspace with no file (or no files below it).
    /// @return For a workspace that lasts only as long as its session and a path in `/outputs/`, a sentence (with
    ///         a leading space) saying files from an earlier session are gone and, when the path's first folder is
    ///         named for a tool, to call it again; else empty.
    public String earlierSessionNote(final WorkspacePath path) {
        if (toolNames == null || path.area() != WorkspacePath.Area.OUTPUTS) {
            return "";
        }
        final String folder = path.segments().isEmpty()
                ? null
                : path.segments().getFirst();
        return folder != null && toolNames.test(folder)
                ? " Files from an earlier session are gone: call " + folder + " again to make it anew."
                : " Files from an earlier session are gone.";
    }

    /// @return The id of the chat whose workspace this is: a chat's own, or the hidden chat holding an MCP
    /// session's workspace.
    public int chatId() {
        return chatId;
    }

    /// @return A workspace of the same chat for another call (e.g. a step one call makes), keeping its own record
    /// of the files written through it ([#written()]).
    public SessionWorkspace forAnotherCall() {
        return new SessionWorkspace(workspace, chatId, toolNames);
    }

    /// A new file's path for a tool's output, named by the time: `<prefix>-<yyyyMMdd-HHmmss><extension>`, or with
    /// `-2`, `-3` and so on before the extension when a file is already at that path in this chat's workspace, or
    /// another call has the path for a file it is about to write. The path is held for this call until it writes a
    /// file there or ends ([#releaseHolds()]), so calls made at once, in the same second, each get their own path,
    /// and a call that fails first leaves no gap in the names.
    ///
    /// @param prefix    The path up to the time, e.g. `/outputs/queries/query`.
    /// @param extension The extension, with its dot, e.g. `.md`.
    /// @return The path, held for this call.
    public WorkspacePath newFile(final String prefix, final String extension) {
        return newFile(prefix, extension, Instant.now());
    }

    // As newFile(prefix, extension), at a given time.
    WorkspacePath newFile(final String prefix, final String extension, final Instant now) {
        final String base = prefix + "-" + FILE_TIME.format(now.atZone(ZoneOffset.UTC));
        for (int n = 1; n <= MAX_NAME_TRIES; n++) {
            final WorkspacePath path = WorkspacePath.parse(n == 1
                    ? base + extension
                    : base + "-" + n + extension);
            if (workspace.find(chatId, path).isEmpty() && hold(path, now)) {
                if (workspace.find(chatId, path).isEmpty()) {
                    return path;
                }
                // Written by another call between the check and the hold.
                release(path);
            }
        }
        throw new WorkspaceException("There is no free name for a new file at " + base + extension + ".");
    }

    /// @param dir The directory (or area, or the root) to list.
    /// @return The files at or below it, in path order.
    public List<Entry> list(final WorkspacePath dir) {
        return workspace.list(chatId, dir);
    }

    /// @param path A file's path.
    /// @return The file's id.
    /// @throws WorkspaceException if there is no such file.
    public int fileId(final WorkspacePath path) {
        return withEarlierSessionNote(() -> workspace.fileId(chatId, path));
    }

    /// @param path A file's path.
    /// @return The file's id, if there is a file at the path.
    public Optional<Integer> find(final WorkspacePath path) {
        return workspace.find(chatId, path);
    }

    /// @param path     A file's path.
    /// @param fromLine The first line to read, from 0.
    /// @param max      The most lines to read.
    /// @return Lines of the file.
    public List<String> readLines(final WorkspacePath path, final long fromLine, final int max) {
        return withEarlierSessionNote(() -> workspace.readLines(chatId, path, fromLine, max));
    }

    /// @param path A file's path.
    /// @return How many lines the file has.
    public long lineCount(final WorkspacePath path) {
        return withEarlierSessionNote(() -> workspace.lineCount(chatId, path));
    }

    /// @param path A file's path.
    /// @return The file's size in bytes.
    public long size(final WorkspacePath path) {
        return withEarlierSessionNote(() -> workspace.size(chatId, path));
    }

    /// @param path A file's path.
    /// @return The file's source document (for files made from it to record), or null.
    public String sourceDocUuid(final WorkspacePath path) {
        return withEarlierSessionNote(() -> workspace.sourceDocUuid(chatId, path));
    }

    /// @param path A file's path.
    /// @return This node's local copy of the file, for reading it all (e.g. to query it).
    public Path localFile(final WorkspacePath path) {
        return withEarlierSessionNote(() -> workspace.localFile(chatId, path));
    }

    /// Writes a file, replacing any already at the path.
    ///
    /// @param path          Where to write it; must be in a writable area.
    /// @param content       The content.
    /// @param sourceDocUuid The UUID of the document the content came from, or null.
    /// @return The file's id.
    public int write(final WorkspacePath path, final String content, final String sourceDocUuid) {
        final int fileId = workspace.write(chatId, path, content, sourceDocUuid);
        written.add(path);
        release(path);
        return fileId;
    }

    /// Writes a file from content already in a (temporary) file, replacing any already at the path.
    ///
    /// @param path          Where to write it; must be in a writable area.
    /// @param content       A file holding the content.
    /// @param sourceDocUuid The UUID of the document the content came from, or null.
    /// @return The file's id.
    public int write(final WorkspacePath path, final Path content, final String sourceDocUuid) {
        final int fileId = workspace.write(chatId, path, content, sourceDocUuid);
        written.add(path);
        release(path);
        return fileId;
    }

    /// Writes the results of a query (see [ChatWorkspace#writeQueryResult]).
    ///
    /// @param path          Where to write it; must be in a writable area.
    /// @param content       A file holding the results.
    /// @param sourceDocUuid The UUID of the data source the results came from, or null.
    /// @return The file's id.
    public int writeQueryResult(final WorkspacePath path, final Path content, final String sourceDocUuid) {
        final int fileId = workspace.writeQueryResult(chatId, path, content, sourceDocUuid);
        written.add(path);
        release(path);
        return fileId;
    }

    /// Writes a page a population screen keeps for a re-screen (see [ChatWorkspace#writeKeptPage]).
    ///
    /// @param path    Where to write it; must be in a population screen's pages folder.
    /// @param content A file holding the content.
    /// @return The file's id.
    public int writeKeptPage(final WorkspacePath path, final Path content) {
        final int fileId = workspace.writeKeptPage(chatId, path, content);
        written.add(path);
        release(path);
        return fileId;
    }

    /// Writes a page a population screen keeps for a re-screen, from text (see [ChatWorkspace#writeKeptPage]).
    ///
    /// @param path    Where to write it; must be in a population screen's pages folder.
    /// @param content The content.
    /// @return The file's id.
    public int writeKeptPage(final WorkspacePath path, final String content) {
        final int fileId = workspace.writeKeptPage(chatId, path, content);
        written.add(path);
        release(path);
        return fileId;
    }

    /// Saves the content of a Stroom document a tool has read (see [ChatWorkspace#writeDocument]).
    ///
    /// @param path          Where to save it; must be a file in /documents/.
    /// @param content       The content.
    /// @param sourceDocUuid The UUID of the document the content came from.
    /// @return The file's id.
    public int writeDocument(final WorkspacePath path, final String content, final String sourceDocUuid) {
        final int fileId = workspace.writeDocument(chatId, path, content, sourceDocUuid);
        written.add(path);
        release(path);
        return fileId;
    }

    /// Saves part of what the user sees in a tab (see [ChatWorkspace#writeTabFile]).
    ///
    /// @param path          Where to save it; must be a file in /tabs/.
    /// @param content       A file holding the content, which is copied.
    /// @param sourceDocUuid The UUID of the document the content came from.
    /// @return The file's id.
    public int writeTabFile(final WorkspacePath path, final Path content, final String sourceDocUuid) {
        final int fileId = workspace.writeTabFile(chatId, path, content, sourceDocUuid);
        written.add(path);
        release(path);
        return fileId;
    }

    /// Saves part of what the user sees in a tab, from text (see [ChatWorkspace#writeTabFile]).
    ///
    /// @param path          Where to save it; must be a file in /tabs/.
    /// @param content       The content.
    /// @param sourceDocUuid The UUID of the document the content came from.
    /// @return The file's id.
    public int writeTabFile(final WorkspacePath path, final String content, final String sourceDocUuid) {
        final int fileId = workspace.writeTabFile(chatId, path, content, sourceDocUuid);
        written.add(path);
        release(path);
        return fileId;
    }

    /// Deletes a file.
    ///
    /// @param path The file's path; must be in a writable area.
    public void delete(final WorkspacePath path) {
        withEarlierSessionNote(() -> {
            workspace.delete(chatId, path);
            return null;
        });
        written.remove(path);
    }

    // Runs a read of a file, a missing file's error saying, where the workspace lasts only as long as its session,
    // that an earlier session's files are gone.
    private <T> T withEarlierSessionNote(final Supplier<T> read) {
        try {
            return read.get();
        } catch (final NoSuchWorkspaceFileException e) {
            final String note = earlierSessionNote(e.path());
            if (note.isEmpty()) {
                throw e;
            }
            throw new NoSuchWorkspaceFileException(e.path(), e.getMessage() + note);
        }
    }

    /// @return The files written through this (i.e. by the call it was made for) that are still there, in the
    /// order they were first written.
    public List<WorkspacePath> written() {
        synchronized (written) {
            return List.copyOf(written);
        }
    }

    /// @return A new temporary file for a tool to write its output to before it is stored.
    public Path tempFile() {
        return workspace.tempFile();
    }

    /// @param path A path.
    /// @throws WorkspaceException if the path is not a file in a writable area.
    public void checkWritable(final WorkspacePath path) {
        workspace.checkWritable(path);
    }

    /// Releases the paths this call holds for files it hasn't written ([#newFile]), as the call ends, whether it
    /// failed or wrote nothing there, so the next call may have them.
    public void releaseHolds() {
        List.copyOf(holds).forEach(this::release);
    }

    // Holds a path for this call; false if another call holds it.
    private boolean hold(final WorkspacePath path, final Instant now) {
        if (HELD.putIfAbsent(new Hold(chatId, path.path()), now) == null) {
            holds.add(path);
            return true;
        }
        return false;
    }

    // Releases this call's hold on a path, if it has one (never another call's).
    private void release(final WorkspacePath path) {
        if (holds.remove(path)) {
            HELD.remove(new Hold(chatId, path.path()));
        }
    }


    // --------------------------------------------------------------------------------


    // A chat's hold on a path.
    private record Hold(int chatId, String path) {

    }
}

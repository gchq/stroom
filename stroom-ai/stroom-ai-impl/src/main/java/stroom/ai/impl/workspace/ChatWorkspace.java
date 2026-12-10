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

import stroom.ai.api.AiService;
import stroom.ai.impl.AiConfig;
import stroom.ai.impl.AiWorkspaceConfig;
import stroom.ai.impl.AiWorkspaceDao;
import stroom.ai.impl.AiWorkspaceDao.FileInfo;
import stroom.ai.impl.downloads.DownloadFile;
import stroom.ai.impl.downloads.DownloadOffer;
import stroom.ai.impl.downloads.DownloadOffers;
import stroom.ai.impl.workspace.WorkspacePath.Area;
import stroom.ai.shared.AiAttachmentStatus;
import stroom.ai.shared.AiAttachmentType;
import stroom.ai.shared.AiChat;
import stroom.util.io.TempDirProvider;
import stroom.util.logging.LambdaLogger;
import stroom.util.logging.LambdaLoggerFactory;
import stroom.util.shared.ModelStringUtil;
import stroom.util.shared.NullSafe;

import jakarta.inject.Inject;
import jakarta.inject.Provider;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.function.Supplier;
import java.util.regex.Pattern;

/// A chat's workspace, as the agent's tools see it: files under virtual paths ([WorkspacePath]) in areas with
/// their own access ({@code /attachments} is read-only, {@code /outputs} can be written), within size limits.
///
/// Everything goes through here and [WorkspaceStore], so every file is checked before it is used (S6), every
/// path is checked strictly, and a tool can only ever reach the workspace of the chat it is called in. Memory
/// ({@code /memories}) is held separately, see AiMemoryService.
public class ChatWorkspace {

    private static final LambdaLogger LOGGER = LambdaLoggerFactory.getLogger(ChatWorkspace.class);
    // A population screen's pages folder (the population's own, or one of its folders a set of conditions): the
    // only files held apart from the chat's and user's caps.
    // The most of the largest offered files a full chat's refusal lists.
    private static final int MAX_LARGEST_OFFERED = 5;
    private static final Pattern KEPT_PAGES_PATH = Pattern.compile(
            "^/outputs/compare/population/(?:[^/]+/)?pages/[^/]+(?:/[^/]+)*$");

    private final AiWorkspaceDao workspaceDao;
    private final WorkspaceStore workspaceStore;
    private final AiService aiService;
    private final Provider<AiConfig> aiConfigProvider;
    private final TempDirProvider tempDirProvider;

    @Inject
    ChatWorkspace(final AiWorkspaceDao workspaceDao,
                  final WorkspaceStore workspaceStore,
                  final AiService aiService,
                  final Provider<AiConfig> aiConfigProvider,
                  final TempDirProvider tempDirProvider) {
        this.workspaceDao = workspaceDao;
        this.workspaceStore = workspaceStore;
        this.aiService = aiService;
        this.aiConfigProvider = aiConfigProvider;
        this.tempDirProvider = tempDirProvider;
    }

    /// @return The workspace limits.
    public AiWorkspaceConfig limits() {
        return NullSafe.getOrElse(aiConfigProvider.get(), AiConfig::getWorkspace, new AiWorkspaceConfig());
    }

    /// Does some work within the tool time limit.
    ///
    /// @throws ToolTimeoutException if it runs past the limit.
    public <T> T withTimeLimit(final Supplier<T> work) {
        return withTimeLimit(limits().getToolTimeLimit().getDuration(), work);
    }

    /// Does some work within a time limit.
    ///
    /// @throws ToolTimeoutException if it runs past the limit.
    public <T> T withTimeLimit(final Duration limit, final Supplier<T> work) {
        return ToolDeadline.run(limit, work);
    }

    /// @param chatId The chat.
    /// @param dir    The directory (or area, or the root) to list.
    /// @return The files at or below it, in path order.
    public List<Entry> list(final int chatId, final WorkspacePath dir) {
        rejectMemories(dir);
        final List<Entry> entries = new ArrayList<>();
        for (final FileInfo info : workspaceDao.listFiles(chatId)) {
            final WorkspacePath path = tryParse(info.path());
            if (path != null && dir.contains(path)) {
                entries.add(new Entry(path, info.sizeBytes(), info.status() == AiAttachmentStatus.UNAVAILABLE
                        ? NullSafe.nonBlankStringElse(info.errorMessage(), "removed")
                        : null));
            }
        }
        return entries;
    }

    /// @param chatId The chat.
    /// @param path   A file's path.
    /// @return The file's id.
    /// @throws WorkspaceException if there is no such file.
    /// @throws WorkspaceFileUnavailableException if its content is no longer held or may no longer be used.
    public int fileId(final int chatId, final WorkspacePath path) {
        rejectMemories(path);
        if (!path.isFile()) {
            throw new WorkspaceException(path + " is a directory. Give the path of a file.");
        }
        final int fileId = find(chatId, path)
                .orElseThrow(() -> noFile(chatId, path));
        workspaceStore.checkAvailable(fileId);
        return fileId;
    }

    // No file at the path: a directory, when files lie below it (seen: grep on /outputs/turn-1 said "There is no
    // file", and the agent took the directory for missing).
    private WorkspaceException noFile(final int chatId, final WorkspacePath path) {
        final int below = list(chatId, path).size();
        if (below > 0) {
            return new WorkspaceException(path + " is a directory (" + below + " file(s) below it), not a file. "
                                          + "List it with ls " + path + "/ and give a file's path.");
        }
        return new NoSuchWorkspaceFileException(path, "There is no file " + path
                                                     + ". List the workspace to see what there is.");
    }

    /// @return The file's id, if the chat has a file at the path.
    public Optional<Integer> find(final int chatId, final WorkspacePath path) {
        return workspaceDao.findFile(chatId, path.path());
    }

    /// @return Lines of a file, from 0.
    public List<String> readLines(final int chatId, final WorkspacePath path, final long fromLine, final int max) {
        return workspaceStore.readLines(fileId(chatId, path), fromLine, max);
    }

    /// @return How many lines a file has.
    public long lineCount(final int chatId, final WorkspacePath path) {
        return workspaceStore.lineCount(fileId(chatId, path));
    }

    /// @return The file's size in bytes.
    public long size(final int chatId, final WorkspacePath path) {
        return workspaceDao.getSize(fileId(chatId, path));
    }

    /// @return The file's source document (for files made from it to record), or null.
    public String sourceDocUuid(final int chatId, final WorkspacePath path) {
        return workspaceDao.getFileInfo(fileId(chatId, path))
                .map(FileInfo::sourceDocUuid)
                .orElse(null);
    }

    /// @return This node's local copy of a file, for reading it all (e.g. to query it).
    public Path localFile(final int chatId, final WorkspacePath path) {
        return workspaceStore.localFile(fileId(chatId, path));
    }

    /// Writes a file, replacing any already at the path.
    ///
    /// @param chatId        The chat.
    /// @param path          Where to write it; must be in a writable area.
    /// @param content       The content.
    /// @param sourceDocUuid The UUID of the document the content came from, or null.
    /// @return The file's id.
    public int write(final int chatId, final WorkspacePath path, final String content, final String sourceDocUuid) {
        final Path temp = tempFile();
        try {
            Files.writeString(temp, content, StandardCharsets.UTF_8);
            return write(chatId, path, temp, sourceDocUuid);
        } catch (final IOException e) {
            throw new UncheckedIOException(e);
        } finally {
            deleteQuietly(temp);
        }
    }

    /// Writes a file from content already in a (temporary) file, replacing any already at the path.
    ///
    /// @return The file's id.
    public int write(final int chatId, final WorkspacePath path, final Path content, final String sourceDocUuid) {
        checkWritable(path);
        return store(chatId, path, content, sourceDocUuid);
    }

    /// Writes the results of a query (run_stroomql), replacing any file already at the path: as [#write(int,
    /// WorkspacePath, Path, String)], held to `maxQueryResultFileBytes` in place of `maxFileBytes` where that is
    /// larger, so a query that groups can write up to `maxGroupedQueryRows` rows. The chat's and the user's caps
    /// still apply.
    ///
    /// @param chatId        The chat.
    /// @param path          Where to write it; must be in a writable area.
    /// @param content       A file holding the results.
    /// @param sourceDocUuid The UUID of the data source the results came from, or null.
    /// @return The file's id.
    public int writeQueryResult(final int chatId,
                                final WorkspacePath path,
                                final Path content,
                                final String sourceDocUuid) {
        checkWritable(path);
        final AiWorkspaceConfig limits = limits();
        return store(chatId, path, content, sourceDocUuid, AiAttachmentType.WORKSPACE_FILE,
                Math.max(limits.getMaxFileBytes(), limits.getMaxQueryResultFileBytes()));
    }

    /// Writes a page a population screen keeps for a re-screen, replacing any already at the path (decided by the user
    /// 2026-11-27): held apart from the chat's and the user's caps (`maxChatBytes`, `maxUserBytes`), as the screen
    /// caps the pages it keeps on its own (`maxKeptPagesBytes`); the file cap still applies. Only a path in a
    /// screen's pages folder ([#isKeptPagesPath]) may be written so; a file an ordinary write put there is replaced
    /// by the kept page, never kept as an ordinary file.
    ///
    /// @param chatId  The chat.
    /// @param path    Where to write it; must be in a population screen's pages folder.
    /// @param content A file holding the content.
    /// @return The file's id.
    /// @throws WorkspaceException if the path isn't in a screen's pages folder, or the file is over the file cap.
    public int writeKeptPage(final int chatId, final WorkspacePath path, final Path content) {
        checkWritable(path);
        if (!isKeptPagesPath(path)) {
            throw new WorkspaceException(path + " is not in a population screen's pages folder.");
        }
        final long size;
        try {
            size = Files.size(content);
        } catch (final IOException e) {
            throw new UncheckedIOException(e);
        }
        checkFileLimit(size);
        Optional<Integer> existing = find(chatId, path);
        if (existing.isPresent()
            && workspaceDao.getType(existing.get()).orElse(null) != AiAttachmentType.KEPT_PAGES) {
            // An ordinary file at the path: removed, so the page is held as a kept page, not as it.
            workspaceDao.deleteFile(existing.get());
            workspaceStore.deleteLocalCopy(existing.get());
            existing = Optional.empty();
        }
        if (existing.isPresent()) {
            workspaceStore.replaceContent(existing.get(), path.path(), null, content);
            return existing.get();
        }
        return workspaceStore.createFile(chatId, AiAttachmentType.KEPT_PAGES, path.path(), null, null, content);
    }

    /// As [#writeKeptPage(int, WorkspacePath, Path)], from text.
    ///
    /// @return The file's id.
    public int writeKeptPage(final int chatId, final WorkspacePath path, final String content) {
        final Path temp = tempFile();
        try {
            Files.writeString(temp, content, StandardCharsets.UTF_8);
            return writeKeptPage(chatId, path, temp);
        } catch (final IOException e) {
            throw new UncheckedIOException(e);
        } finally {
            deleteQuietly(temp);
        }
    }

    /// @param path A path.
    /// @return True if it is in a population screen's pages folder (`/outputs/compare/population/pages/...`, or
    /// `pages/` in one of its folders a set of conditions), the only files [#writeKeptPage] writes.
    public static boolean isKeptPagesPath(final WorkspacePath path) {
        return path != null && path.isFile() && KEPT_PAGES_PATH.matcher(path.path()).matches();
    }

    /// Saves the content of a Stroom document a tool has read, in the read-only [Area#DOCUMENTS] area, replacing
    /// any file already at the path. The file records the document as its source, so the user's access to the
    /// document is checked again whenever the file is used.
    ///
    /// @param chatId        The chat.
    /// @param path          Where to save it; must be a file in [Area#DOCUMENTS].
    /// @param content       The content.
    /// @param sourceDocUuid The UUID of the document the content came from.
    /// @return The file's id.
    public int writeDocument(final int chatId,
                             final WorkspacePath path,
                             final String content,
                             final String sourceDocUuid) {
        if (!path.isFile() || path.area() != Area.DOCUMENTS) {
            throw new WorkspaceException(path + " is not a file in /documents/.");
        }
        final Path temp = tempFile();
        try {
            Files.writeString(temp, content, StandardCharsets.UTF_8);
            return store(chatId, path, temp, sourceDocUuid);
        } catch (final IOException e) {
            throw new UncheckedIOException(e);
        } finally {
            deleteQuietly(temp);
        }
    }

    /// Saves part of what the user sees in a tab (e.g. a snapshot of its results), in the read-only [Area#TABS]
    /// area, replacing any file already at the path. The file records the document its content came from, so the
    /// user's access to it is checked again whenever the file is used.
    ///
    /// @param chatId        The chat.
    /// @param path          Where to save it; must be a file in [Area#TABS].
    /// @param content       A file holding the content, which is copied.
    /// @param sourceDocUuid The UUID of the document the content came from.
    /// @return The file's id.
    public int writeTabFile(final int chatId,
                            final WorkspacePath path,
                            final Path content,
                            final String sourceDocUuid) {
        if (!path.isFile() || path.area() != Area.TABS) {
            throw new WorkspaceException(path + " is not a file in /tabs/.");
        }
        return store(chatId, path, content, sourceDocUuid, AiAttachmentType.TAB_SNAPSHOT);
    }

    /// As [#writeTabFile(int, WorkspacePath, Path, String)], from text.
    ///
    /// @return The file's id.
    public int writeTabFile(final int chatId,
                            final WorkspacePath path,
                            final String content,
                            final String sourceDocUuid) {
        final Path temp = tempFile();
        try {
            Files.writeString(temp, content, StandardCharsets.UTF_8);
            return writeTabFile(chatId, path, temp, sourceDocUuid);
        } catch (final IOException e) {
            throw new UncheckedIOException(e);
        } finally {
            deleteQuietly(temp);
        }
    }

    // Stores a file at a path already checked, within the limits.
    private int store(final int chatId, final WorkspacePath path, final Path content, final String sourceDocUuid) {
        return store(chatId, path, content, sourceDocUuid, AiAttachmentType.WORKSPACE_FILE);
    }

    // Stores a file of a type at a path already checked, within the limits.
    private int store(final int chatId,
                      final WorkspacePath path,
                      final Path content,
                      final String sourceDocUuid,
                      final AiAttachmentType type) {
        return store(chatId, path, content, sourceDocUuid, type, limits().getMaxFileBytes());
    }

    // As above, with the largest the file may be.
    private int store(final int chatId,
                      final WorkspacePath path,
                      final Path content,
                      final String sourceDocUuid,
                      final AiAttachmentType type,
                      final long maxFileBytes) {
        final long size;
        try {
            size = Files.size(content);
        } catch (final IOException e) {
            throw new UncheckedIOException(e);
        }
        final Optional<Integer> existing = find(chatId, path);
        if (existing.isPresent()
            && workspaceDao.getType(existing.get()).orElse(null) == AiAttachmentType.KEPT_PAGES) {
            throw new WorkspaceException(path + " is a page a population screen keeps for a re-screen, written "
                                         + "only by the screen. Write to another path.");
        }
        checkLimits(chatId, existing.orElse(null), size, maxFileBytes);
        if (existing.isPresent()) {
            workspaceStore.replaceContent(existing.get(), path.path(), sourceDocUuid, content);
            LOGGER.debug(() -> "Replaced " + path + " in chatId=" + chatId);
            return existing.get();
        }
        final int fileId = workspaceStore.createFile(chatId, type, path.path(), null, sourceDocUuid, content);
        LOGGER.debug(() -> "Wrote " + path + " in chatId=" + chatId);
        return fileId;
    }

    /// Deletes a file.
    public void delete(final int chatId, final WorkspacePath path) {
        checkWritable(path);
        final int fileId = find(chatId, path)
                .orElseThrow(() -> new NoSuchWorkspaceFileException(path, "There is no file " + path + "."));
        workspaceDao.deleteFile(fileId);
        workspaceStore.deleteLocalCopy(fileId);
    }

    /// @return A new temporary file for a tool to write its output to before it is stored.
    public Path tempFile() {
        try {
            final Path dir = tempDirProvider.get().resolve("ai-workspace-tmp");
            Files.createDirectories(dir);
            return Files.createTempFile(dir, "tool", ".tmp");
        } catch (final IOException e) {
            throw new UncheckedIOException(e);
        }
    }

    /// Deletes a temporary file, ignoring any problem.
    public static void deleteQuietly(final Path path) {
        try {
            Files.deleteIfExists(path);
        } catch (final IOException e) {
            LOGGER.debug(() -> "Unable to delete " + path, e);
        }
    }

    /// @throws WorkspaceException if the path is not a file in a writable area.
    public void checkWritable(final WorkspacePath path) {
        rejectMemories(path);
        if (!path.isFile()) {
            throw new WorkspaceException(path + " is not a file path. Write to a file, e.g. /outputs/result.csv.");
        }
        if (!path.area().isWritable()) {
            throw new WorkspaceException(path + " is read-only. Write to /outputs/ instead.");
        }
    }

    /// @throws WorkspaceException if writing a file of the size would go over a limit.
    void checkLimits(final int chatId, final Integer replacingFileId, final long newSize) {
        checkLimits(chatId, replacingFileId, newSize, limits().getMaxFileBytes());
    }

    // As above, with the largest the file may be.
    private void checkLimits(final int chatId,
                             final Integer replacingFileId,
                             final long newSize,
                             final long maxFileBytes) {
        final AiWorkspaceConfig limits = limits();
        checkFileLimit(newSize, maxFileBytes);
        final long replacing = replacingFileId != null
                ? workspaceDao.getSize(replacingFileId)
                : 0;
        final long chatTotal = workspaceDao.getTotalSize(chatId) - replacing + newSize;
        if (chatTotal > limits.getMaxChatBytes()) {
            throw new WorkspaceException("This chat's workspace would hold " + chatTotal + " bytes, but may hold at "
                                         + "most " + limits.getMaxChatBytes() + ". Delete files in /outputs/ "
                                         + "that are no longer needed." + largestOffered(chatId));
        }
        final String owner = NullSafe.get(aiService.getChat(chatId), AiChat::getUserUuid);
        if (owner != null) {
            final long userTotal = workspaceDao.getTotalSizeForUser(owner) - replacing + newSize;
            if (userTotal > limits.getMaxUserBytes()) {
                throw new WorkspaceException("Your chat workspaces would hold " + userTotal + " bytes, but may "
                                             + "hold at most " + limits.getMaxUserBytes() + " in all. Delete "
                                             + "files, or chats, that are no longer needed.");
            }
        }
    }

    // The largest files offered for download in the chat that are still there, for the user (or agent) to choose
    // what to delete when the chat is full (decided by the user 2026-12-04: nothing is deleted for them); empty if
    // there are none.
    private String largestOffered(final int chatId) {
        final Map<String, String> names = new LinkedHashMap<>();
        for (final DownloadOffer offer : DownloadOffers.in(aiService.getMessages(chatId))) {
            for (final DownloadFile file : offer.files()) {
                names.put(file.path(), file.name());
            }
        }
        final List<Offered> offered = new ArrayList<>();
        names.forEach((path, name) -> workspaceDao.findFile(chatId, path)
                .ifPresent(fileId -> offered.add(new Offered(path, name, workspaceDao.getSize(fileId)))));
        if (offered.isEmpty()) {
            return "";
        }
        offered.sort(Comparator.comparingLong(Offered::sizeBytes).reversed());
        final StringBuilder sb = new StringBuilder(" The largest files offered for download in this chat:");
        offered.stream()
                .limit(MAX_LARGEST_OFFERED)
                .forEach(file -> sb.append("\n- ").append(file.name()).append(" (")
                        .append(ModelStringUtil.formatIECByteSizeString(file.sizeBytes(), true)).append(", ")
                        .append(file.path()).append(')'));
        return sb.toString();
    }

    // The file cap, which every file is held to.
    private void checkFileLimit(final long newSize) {
        checkFileLimit(newSize, limits().getMaxFileBytes());
    }

    private static void checkFileLimit(final long newSize, final long maxFileBytes) {
        if (newSize > maxFileBytes) {
            throw new WorkspaceException("The file would be " + newSize + " bytes, but files may be at most "
                                         + maxFileBytes + " bytes. Write less, e.g. filter or "
                                         + "summarise the data first.");
        }
    }

    private static void rejectMemories(final WorkspacePath path) {
        if (path.area() == Area.MEMORIES) {
            throw new WorkspaceException("Memory is not a workspace file. Use the memory tool for "
                                         + path + ".");
        }
    }

    private static WorkspacePath tryParse(final String path) {
        try {
            return WorkspacePath.parse(path);
        } catch (final WorkspaceException e) {
            return null;
        }
    }

    // A file offered for download, with its size now.
    private record Offered(String path, String name, long sizeBytes) {

    }

    /// A file in the workspace.
    ///
    /// @param path        Its path.
    /// @param sizeBytes   Its size.
    /// @param unavailable Why its content has gone, or null if it is available.
    public record Entry(WorkspacePath path, long sizeBytes, String unavailable) {

    }
}

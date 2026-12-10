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


package stroom.ai.impl.downloads;

import stroom.ai.api.AiService;
import stroom.ai.impl.AiActivityExport;
import stroom.ai.impl.downloads.DownloadConversion.DocumentLinks;
import stroom.ai.impl.workspace.ChatWorkspace;
import stroom.ai.impl.workspace.SourceDocAccess;
import stroom.ai.impl.workspace.SourceDocAccess.Access;
import stroom.ai.impl.workspace.WorkspaceException;
import stroom.ai.impl.workspace.WorkspacePath;
import stroom.ai.impl.workspace.WorkspacePath.Area;
import stroom.ai.shared.AiChatMessage;
import stroom.ai.shared.DownloadAiFilesRequest;
import stroom.config.common.UriFactory;
import stroom.docref.DocRef;
import stroom.resource.api.ResourceStore;
import stroom.util.logging.LambdaLogger;
import stroom.util.logging.LambdaLoggerFactory;
import stroom.util.shared.Message;
import stroom.util.shared.ModelStringUtil;
import stroom.util.shared.ResourceGeneration;
import stroom.util.shared.ResourceKey;
import stroom.util.shared.Severity;

import jakarta.inject.Inject;
import jakarta.inject.Provider;

import java.io.BufferedOutputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.OutputStream;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.SecureRandom;
import java.util.ArrayList;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.zip.ZipEntry;
import java.util.zip.ZipOutputStream;

/// Files Stroom AI's chat offers for download (decided by the user 2026-12-04): `offer_downloads` records an offer
/// of files in the chat's `/outputs/` ([#offer]), and the chat's cards download them ([#download]).
///
/// A download names no path, only the chat, the offer and which of its files: the offer is found in the chat's own
/// messages, only the chat's owner may download (chats aren't shared), the user's access to each file's sources is
/// checked again, and a file that has changed since it was offered (its hash) is refused, never served as it was:
/// no copies are kept.
///
/// A client of Stroom's MCP endpoint (`/mcp`) reads each file of an offer made in its session as a resource
/// ([#read]): the same checks and conversion, the file given whole as text, up to [#MAX_READ_BYTES].
public class AiDownloads {

    private static final LambdaLogger LOGGER = LambdaLoggerFactory.getLogger(AiDownloads.class);

    /// The most files an offer holds.
    public static final int MAX_FILES = 20;
    /// What a download of a file that is no longer there, or has changed, is refused with.
    public static final String NO_LONGER_AVAILABLE = "No longer available: ask Stroom AI again";
    /// The most a file may be, as it downloads, to be read whole ([#read]), e.g. as an MCP resource, whose content
    /// is sent in one response: the same as the largest file a workspace holds by default.
    public static final long MAX_READ_BYTES = 20L * 1024 * 1024;
    /// The hex digits of an offer's id.
    static final int ID_LENGTH = 12;

    private static final SecureRandom RANDOM = new SecureRandom();
    // The media types of the files served as they are, by extension (DownloadConversion#AS_IS_EXTENSIONS).
    private static final Map<String, String> AS_IS_MEDIA_TYPES = Map.of(
            "json", "application/json",
            "jsonl", "application/jsonl",
            "xml", "application/xml",
            "xsd", "application/xml",
            "xsl", "application/xslt+xml",
            "xslt", "application/xslt+xml",
            "txt", "text/plain");

    private final ChatWorkspace workspace;
    private final AiService aiService;
    private final SourceDocAccess sourceDocAccess;
    private final Provider<UriFactory> uriFactoryProvider;
    private final Provider<ResourceStore> resourceStoreProvider;

    @Inject
    public AiDownloads(final ChatWorkspace workspace,
                final AiService aiService,
                final SourceDocAccess sourceDocAccess,
                final Provider<UriFactory> uriFactoryProvider,
                final Provider<ResourceStore> resourceStoreProvider) {
        this.workspace = workspace;
        this.aiService = aiService;
        this.sourceDocAccess = sourceDocAccess;
        this.uriFactoryProvider = uriFactoryProvider;
        this.resourceStoreProvider = resourceStoreProvider;
    }

    /// Offers files of a chat's `/outputs/` for download.
    ///
    /// @param chatId     The chat.
    /// @param requested  The files, each its path, the name the agent gave and how it asked it to be served.
    /// @param bundleName The name of the zip of them all, or null for [DownloadOffer#DEFAULT_BUNDLE_NAME].
    /// @return The offer, to keep with the call's result.
    /// @throws WorkspaceException if there are no files or too many, a path isn't a file in `/outputs/` or isn't
    /// there, a file is offered twice, or a file can't be served as asked.
    public DownloadOffer offer(final int chatId, final List<Requested> requested, final String bundleName) {
        if (requested == null || requested.isEmpty() || requested.size() > MAX_FILES) {
            throw new WorkspaceException("files lists the files to offer, 1 to " + MAX_FILES + " of them.");
        }
        final Map<String, Requested> byPath = new LinkedHashMap<>();
        for (final Requested file : requested) {
            final WorkspacePath path = WorkspacePath.parse(file.path());
            if (!path.isFile() || path.area() != Area.OUTPUTS) {
                throw new WorkspaceException(file.path() + " is not a file in /outputs/: only files in /outputs/ "
                                             + "can be offered for download.");
            }
            if (byPath.putIfAbsent(path.path(), file) != null) {
                throw new WorkspaceException(path + " is listed twice: offer each file once.");
            }
        }
        // The names first, so a document's links to the others can be counted in its size.
        final Set<String> taken = DownloadNames.newTaken();
        final Map<String, String> names = new LinkedHashMap<>();
        final Map<String, DownloadKind> kinds = new LinkedHashMap<>();
        for (final Map.Entry<String, Requested> entry : byPath.entrySet()) {
            final WorkspacePath path = WorkspacePath.parse(entry.getKey());
            final Path local = workspace.localFile(chatId, path);
            final DownloadKind kind = DownloadConversion.kind(entry.getValue().as(), path.path(), local);
            final String extension = kind.getExtension() != null
                    ? kind.getExtension()
                    : DownloadNames.extensionOf(path.path());
            final String given = entry.getValue().name() == null || entry.getValue().name().isBlank()
                    ? stem(path)
                    : entry.getValue().name();
            names.put(path.path(), DownloadNames.unique(extension.isEmpty()
                    ? DownloadNames.sanitise(given)
                    : DownloadNames.withExtension(given, extension), taken));
            kinds.put(path.path(), kind);
        }
        final DocumentLinks links = documentLinks(aiService.getMessages(chatId), names);
        final List<DownloadFile> files = new ArrayList<>();
        for (final String pathText : byPath.keySet()) {
            final WorkspacePath path = WorkspacePath.parse(pathText);
            final Path local = workspace.localFile(chatId, path);
            final DownloadKind kind = kinds.get(pathText);
            final DownloadConversion.Converted converted = DownloadConversion.measure(kind, pathText, local, links);
            files.add(new DownloadFile(pathText, names.get(pathText), kind, converted.bytes(), converted.rows(),
                    converted.sections(), DownloadConversion.hash(local),
                    sources(workspace.sourceDocUuid(chatId, path))));
        }
        final String bundle = bundleName == null || bundleName.isBlank()
                ? DownloadOffer.DEFAULT_BUNDLE_NAME
                : DownloadNames.sanitise(bundleName);
        return new DownloadOffer(newId(), chatId, bundle, files);
    }

    /// Makes a download of an offer's file, or of all its files as a zip, for the current user.
    ///
    /// @param request The chat, the offer's id and the file (or all).
    /// @return The file to download, or why it is refused.
    public Download download(final DownloadAiFilesRequest request) {
        final int chatId = request.getChatId();
        final String notOwner = ownerRefusal(chatId);
        if (notOwner != null) {
            return Download.refused(null, List.of(), notOwner);
        }
        final List<AiChatMessage> messages = aiService.getMessages(chatId);
        final Optional<DownloadOffer> found = DownloadOffers.find(messages, chatId, request.getOfferId());
        if (found.isEmpty()) {
            return Download.refused(null, List.of(), NO_LONGER_AVAILABLE + ": the offer is not in this chat.");
        }
        final DownloadOffer offer = found.get();
        final List<DownloadFile> files;
        if (request.isAll()) {
            files = offer.files();
        } else if (request.getFileIndex() >= 0 && request.getFileIndex() < offer.files().size()) {
            files = List.of(offer.files().get(request.getFileIndex()));
        } else {
            return Download.refused(offer, List.of(), "The offer has no file " + request.getFileIndex() + ".");
        }
        final Map<String, Path> locals = new LinkedHashMap<>();
        for (final DownloadFile file : files) {
            final String refusal = check(chatId, file, locals);
            if (refusal != null) {
                return Download.refused(offer, files, refusal);
            }
        }
        final DocumentLinks links = documentLinks(messages, offer);
        final ResourceStore resourceStore = resourceStoreProvider.get();
        final String fileName = request.isAll()
                ? offer.bundleName() + ".zip"
                : files.getFirst().name();
        final ResourceKey key = resourceStore.createTempFile(fileName);
        final Path temp = resourceStore.getTempFile(key);
        try (final OutputStream out = new BufferedOutputStream(Files.newOutputStream(temp))) {
            if (request.isAll()) {
                writeZip(files, locals, links, out);
            } else {
                final DownloadFile file = files.getFirst();
                DownloadConversion.convert(file.kind(), file.path(), locals.get(file.path()), links, out);
            }
        } catch (final IOException e) {
            resourceStore.deleteTempFile(key);
            throw new UncheckedIOException(e);
        } catch (final RuntimeException e) {
            resourceStore.deleteTempFile(key);
            throw e;
        }
        return new Download(new ResourceGeneration(key, new ArrayList<>()), offer, files, null);
    }

    /// Reads one file of an offer whole, converted as it downloads, for the current user: with the same checks as a
    /// download ([#download]), its owner only, its sources' access and its hash, and refused if it is bigger than
    /// [#MAX_READ_BYTES] as it downloads. The caller has found the offer where it was kept (e.g. an MCP session's
    /// offers), so it isn't looked for in the chat's messages.
    ///
    /// @param offer     An offer.
    /// @param fileIndex Which of its files.
    /// @return The file's text, or why it is refused.
    public Read read(final DownloadOffer offer, final int fileIndex) {
        if (fileIndex < 0 || fileIndex >= offer.files().size()) {
            return Read.refused(null, "The offer has no file " + fileIndex + ".");
        }
        final DownloadFile file = offer.files().get(fileIndex);
        final int chatId = offer.chatId();
        final String notOwner = ownerRefusal(chatId);
        if (notOwner != null) {
            return Read.refused(file, notOwner);
        }
        final Map<String, Path> locals = new LinkedHashMap<>();
        final String refusal = check(chatId, file, locals);
        if (refusal != null) {
            return Read.refused(file, refusal);
        }
        if (isTooLargeToRead(file)) {
            return Read.refused(file, tooLargeToRead(file));
        }
        final DocumentLinks links = documentLinks(aiService.getMessages(chatId), offer);
        final ByteArrayOutputStream out = new ByteArrayOutputStream((int) file.sizeBytes());
        DownloadConversion.convert(file.kind(), file.path(), locals.get(file.path()), links, out);
        return new Read(file, out.toString(StandardCharsets.UTF_8), null);
    }

    /// @param file A file of an offer.
    /// @return True if it is too big to be read whole ([#read]).
    public static boolean isTooLargeToRead(final DownloadFile file) {
        return file.sizeBytes() > MAX_READ_BYTES;
    }

    /// @param file A file of an offer, too big to be read whole.
    /// @return What says so: its size and the most that can be read.
    public static String tooLargeToRead(final DownloadFile file) {
        return file.name() + " is too large to be read whole (" + ModelStringUtil.formatIECByteSizeString(
                file.sizeBytes(), true) + " as it downloads; at most " + ModelStringUtil.formatIECByteSizeString(
                MAX_READ_BYTES, true) + ").";
    }

    /// @param file A file of an offer.
    /// @return Its media type, as it downloads: `text/csv` for a table, `text/markdown` for a document, and for a
    /// file served as it is, its type by its extension (`text/plain` for one not known).
    public static String mediaType(final DownloadFile file) {
        return switch (file.kind()) {
            case TABLE -> "text/csv";
            case DOCUMENT -> "text/markdown";
            case FILE -> AS_IS_MEDIA_TYPES.getOrDefault(DownloadNames.extensionOf(file.name()), "text/plain");
        };
    }

    // Why the current user may not have a chat's files, or null if they may: it isn't theirs.
    private String ownerRefusal(final int chatId) {
        try {
            aiService.verifyOwnership(chatId);
            return null;
        } catch (final RuntimeException e) {
            LOGGER.debug(() -> "Download refused for chatId=" + chatId, e);
            return "Only the chat's owner can download its files.";
        }
    }

    // Why a file of an offer can't be downloaded now, or null if it can (its local copy put in locals).
    private String check(final int chatId, final DownloadFile file, final Map<String, Path> locals) {
        final WorkspacePath path;
        try {
            path = WorkspacePath.parse(file.path());
        } catch (final WorkspaceException e) {
            return file.name() + ": " + NO_LONGER_AVAILABLE + ".";
        }
        if (!path.isFile() || path.area() != Area.OUTPUTS) {
            return file.name() + ": " + NO_LONGER_AVAILABLE + ".";
        }
        final Set<String> sourceUuids = new LinkedHashSet<>();
        file.sources().forEach(source -> sourceUuids.add(source.uuid()));
        final Optional<Integer> fileId = workspace.find(chatId, path);
        if (fileId.isEmpty()) {
            return file.name() + ": " + NO_LONGER_AVAILABLE + " (it has been removed since it was offered).";
        }
        try {
            final String current = workspace.sourceDocUuid(chatId, path);
            if (current != null) {
                sourceUuids.add(current);
            }
        } catch (final WorkspaceException e) {
            // Checked below, from the sources the offer recorded.
            LOGGER.debug(() -> "Unable to read the source of " + path, e);
        }
        for (final String uuid : sourceUuids) {
            final Access access = sourceDocAccess.access(uuid);
            if (access != Access.ALLOWED) {
                final String source = file.sources().stream()
                        .filter(recorded -> uuid.equals(recorded.uuid()))
                        .findFirst()
                        .map(DownloadSource::describe)
                        .orElse(uuid);
                return access == Access.DENIED
                        ? file.name() + ": you no longer have access to '" + source + "', which it came from."
                        : file.name() + ": your access to '" + source + "', which it came from, couldn't be checked "
                          + "just now; try again.";
            }
        }
        final Path local;
        try {
            local = workspace.localFile(chatId, path);
        } catch (final WorkspaceException e) {
            LOGGER.debug(() -> "Unable to read " + path, e);
            return file.name() + ": " + NO_LONGER_AVAILABLE + ".";
        }
        if (!Files.exists(local) || !DownloadConversion.hash(local).equals(file.hash())) {
            return file.name() + ": " + NO_LONGER_AVAILABLE + " (it has changed since it was offered).";
        }
        locals.put(file.path(), local);
        return null;
    }

    // All the files as a zip, each converted as it is written.
    private static void writeZip(final List<DownloadFile> files,
                                 final Map<String, Path> locals,
                                 final DocumentLinks links,
                                 final OutputStream out) throws IOException {
        final ZipOutputStream zip = new ZipOutputStream(out);
        for (final DownloadFile file : files) {
            zip.putNextEntry(new ZipEntry(file.name()));
            DownloadConversion.convert(file.kind(), file.path(), locals.get(file.path()), links, zip);
            zip.closeEntry();
        }
        zip.finish();
    }

    // What a document of an offer needs: the chat's charts, Stroom's URL and the files offered with it.
    private DocumentLinks documentLinks(final List<AiChatMessage> messages, final DownloadOffer offer) {
        final Map<String, String> names = new LinkedHashMap<>();
        offer.files().forEach(file -> names.put(file.path(), file.name()));
        return documentLinks(messages, names);
    }

    // What a document's conversion needs: the chat's charts, Stroom's URL and the files offered with it.
    private DocumentLinks documentLinks(final List<AiChatMessage> messages, final Map<String, String> offered) {
        final Map<String, String> charts = AiActivityExport.charts(messages);
        return new DocumentLinks(charts::get, stroomUrl(), offered);
    }

    // Stroom's public URL for its UI, or null if it can't be found (links are then left as they are).
    private String stroomUrl() {
        try {
            return DocumentLinks.withSlash(uriFactoryProvider.get().uiUri("").toString());
        } catch (final RuntimeException e) {
            LOGGER.debug("Unable to find Stroom's public URL", e);
            return null;
        }
    }

    // The source a file records, as it is now.
    private List<DownloadSource> sources(final String sourceDocUuid) {
        if (sourceDocUuid == null || sourceDocUuid.isBlank()) {
            return List.of();
        }
        final Optional<DocRef> docRef = sourceDocAccess.find(sourceDocUuid);
        return List.of(new DownloadSource(sourceDocUuid,
                docRef.map(DocRef::getType).orElse(null),
                docRef.map(DocRef::getName).orElse(null)));
    }

    // A file's name without its extension, for one the agent gave no name for.
    private static String stem(final WorkspacePath path) {
        final String name = path.segments().getLast();
        final int dot = name.lastIndexOf('.');
        return dot > 0
                ? name.substring(0, dot)
                : name;
    }

    private static String newId() {
        final byte[] bytes = new byte[ID_LENGTH / 2];
        RANDOM.nextBytes(bytes);
        return HexFormat.of().formatHex(bytes);
    }

    /// A file the agent asked to offer.
    ///
    /// @param path The file's workspace path.
    /// @param name The name the agent gave it, or null.
    /// @param as   How the agent asked it to be served (`table` or `document`), or null to infer it.
    public record Requested(String path, String name, String as) {

    }

    /// A file of an offer read whole ([#read]), or refused.
    ///
    /// @param file    The file, or null if the offer has no such file.
    /// @param text    Its content as it downloads, or null if refused.
    /// @param refusal Why it was refused, or null if it wasn't.
    public record Read(DownloadFile file, String text, String refusal) {

        static Read refused(final DownloadFile file, final String refusal) {
            return new Read(file, null, refusal);
        }

        /// @return True if it was refused.
        public boolean isRefused() {
            return refusal != null;
        }
    }

    /// A download made, or refused.
    ///
    /// @param generation The file to download (or, if refused, no file and a message saying why).
    /// @param offer      The offer, or null if it wasn't found.
    /// @param files      The files of the offer asked for.
    /// @param refusal    Why it was refused, or null if it wasn't.
    public record Download(ResourceGeneration generation,
                           DownloadOffer offer,
                           List<DownloadFile> files,
                           String refusal) {

        static Download refused(final DownloadOffer offer, final List<DownloadFile> files, final String refusal) {
            return new Download(new ResourceGeneration(null, List.of(new Message(Severity.ERROR, refusal))), offer,
                    files, refusal);
        }

        /// @return True if it was refused.
        public boolean isRefused() {
            return refusal != null;
        }
    }
}

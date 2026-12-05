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


package stroom.ai.impl.tools.workspace;

import stroom.ai.impl.downloads.AiDownloads;
import stroom.ai.impl.downloads.AiDownloads.Requested;
import stroom.ai.impl.downloads.DownloadFile;
import stroom.ai.impl.downloads.DownloadKind;
import stroom.ai.impl.downloads.DownloadOffer;
import stroom.ai.impl.tools.AbstractWorkspaceTool;
import stroom.ai.impl.tools.ToolCall;
import stroom.ai.impl.tools.ToolCallContext;
import stroom.ai.impl.tools.ToolDefinition;
import stroom.ai.impl.tools.ToolDescription;
import stroom.ai.impl.tools.ToolResult;
import stroom.ai.impl.tools.ToolSchema.ArraySchema;
import stroom.ai.impl.tools.ToolSchema.ObjectSchema;
import stroom.ai.impl.workspace.ChatWorkspace;
import stroom.ai.impl.workspace.WorkspaceException;
import stroom.ai.shared.AiDownloadMarkers;
import stroom.ai.shared.AiToolCategory;
import stroom.util.shared.ModelStringUtil;

import jakarta.inject.Inject;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;

/// `offer_downloads`: offers files of the chat's `/outputs/` to the user for download, as cards in the chat
/// (decided by the user 2026-12-04): a table as CSV, a document as Markdown, JSON, XML and text as they are, and all
/// of them as a zip. The offer is kept with the result ([DownloadOffer]); the agent is given only a marker of it
/// ([AiDownloadMarkers]) to put in its answer, where the chat shows the cards.
///
/// Over /mcp (decided by the user 2026-12-05) the offer is checked and made the same way, but there are no cards: the
/// session keeps the offer, and the call's result links each file as an MCP resource the client reads whole
/// (`resources/read`, see [AiDownloads#read]), outside the model's context. There is no zip over /mcp.
public class OfferDownloadsTool extends AbstractWorkspaceTool {

    public static final String NAME = "offer_downloads";
    static final String FILES_ARG = "files";
    static final String NAME_ARG = "name";
    static final String AS_ARG = "as";
    static final String BUNDLE_NAME_ARG = "bundle_name";
    /// What the result tells the agent to do with the offer's marker, after the marker.
    public static final String PLACE_MARKER = " on a line of its own in your reply where the files are to be "
                                              + "offered: the chat shows a card per file there, with a download "
                                              + "button (the offer is kept with this result). Don't list the files "
                                              + "again or link to them.";

    private final AiDownloads downloads;

    /// @param workspace The chats' workspaces.
    /// @param downloads Makes the offer.
    @Inject
    public OfferDownloadsTool(final ChatWorkspace workspace, final AiDownloads downloads) {
        super(workspace);
        this.downloads = downloads;
    }

    @Override
    public AiToolCategory category() {
        return AiToolCategory.CORE;
    }

    @Override
    public boolean readsUntrustedContent() {
        // The result holds only the names given, the paths and counts, never what the files hold.
        return false;
    }

    @Override
    public ToolDefinition definition() {
        return ToolDefinition.builder()
                .name(NAME)
                .description(ToolDescription.builder()
                        .general("Offers files")
                        .chatOnly(" in /outputs/")
                        .general(" to the user to download")
                        .chatOnly(": gives a [downloads:<id>] line to put in your reply, where the chat shows a "
                                  + "card per file with a download button (and Download all, a zip, for two or "
                                  + "more)")
                        .general(". A table (a .csv or "
                                 + ".tsv file, or a file that is only one Markdown table, e.g. a query's results) "
                                 + "downloads as CSV; JSON, JSON Lines, XML and text as they are; anything else "
                                 + "as a Markdown document, its charts, Stroom links and the other files' paths "
                                 + "made to work outside the chat.")
                        .build())
                .parameters(ObjectSchema.builder()
                        .addProperty(FILES_ARG, ArraySchema.builder()
                                .items(ObjectSchema.builder()
                                        .addStringProperty(PATH_ARG, ToolDescription.builder()
                                                .general("The file")
                                                .chatOnly(", in /outputs/")
                                                .general(".")
                                                .build())
                                        .addStringProperty(NAME_ARG, "What to call it, descriptive, without an "
                                                                     + "extension (e.g. Windows event counts by "
                                                                     + "hostname).")
                                        .addEnumProperty(AS_ARG, List.of("table", "document"), "Serve it as a "
                                                + "table (CSV) or a document (Markdown); default from the file.")
                                        .required(PATH_ARG, NAME_ARG)
                                        .build())
                                .description("The files, 1 to " + AiDownloads.MAX_FILES + ".")
                                .build())
                        // Only the chat has the zip.
                        .addStringProperty(BUNDLE_NAME_ARG, ToolDescription.builder()
                                .chatOnly("The name of the zip of them all (default "
                                          + DownloadOffer.DEFAULT_BUNDLE_NAME + ").")
                                .build())
                        .required(FILES_ARG)
                        .build())
                .build();
    }

    @Override
    protected ToolResult run(final ToolCall request, final ToolCallContext context) {
        // A chat's own; else the hidden chat holding the MCP session's workspace, where its files are.
        final int chatId = context.session().chatId()
                .orElseGet(() -> sessionWorkspace(context).chatId());
        final DownloadOffer offer = downloads.offer(chatId, requested(request),
                stringArg(request, BUNDLE_NAME_ARG));
        final String text = context.session().isChat()
                ? result(offer)
                : resultForClient(offer);
        return ToolResult.text(text).withDownloads(offer);
    }

    // The files asked for.
    private static List<Requested> requested(final ToolCall request) {
        final Object value = argsMap(request).get(FILES_ARG);
        if (!(value instanceof final List<?> list)) {
            throw new WorkspaceException(FILES_ARG + " lists the files to offer, each {\"path\": a file in "
                                         + "/outputs/, \"name\": what to call it}.");
        }
        final List<Requested> requested = new ArrayList<>();
        for (final Object item : list) {
            if (item instanceof final Map<?, ?> map && map.get(PATH_ARG) != null) {
                requested.add(new Requested(String.valueOf(map.get(PATH_ARG)), text(map.get(NAME_ARG)),
                        text(map.get(AS_ARG))));
            } else if (item instanceof final String path) {
                requested.add(new Requested(path, null, null));
            } else {
                throw new WorkspaceException("Each of " + FILES_ARG + " is {\"path\": a file in /outputs/, "
                                             + "\"name\": what to call it}, not " + item + ".");
            }
        }
        return requested;
    }

    private static String text(final Object value) {
        return value == null
                ? null
                : String.valueOf(value);
    }

    // What the agent is told: the marker to put in its reply, and what each file downloads as.
    static String result(final DownloadOffer offer) {
        final StringBuilder sb = new StringBuilder("Put ")
                .append(AiDownloadMarkers.marker(offer.id()))
                .append(PLACE_MARKER)
                .append("\n\nOffered:");
        for (final DownloadFile file : offer.files()) {
            sb.append("\n- ").append(file.name()).append(": ").append(describe(file))
                    .append(" (from ").append(file.path()).append(')');
        }
        if (offer.files().size() > 1) {
            sb.append("\nDownload all gives them as ").append(offer.bundleName()).append(".zip.");
        }
        return sb.toString();
    }

    // What a client over /mcp is told: each file is linked as a resource, unless it is too big to be read whole.
    static String resultForClient(final DownloadOffer offer) {
        final StringBuilder sb = new StringBuilder("Offered: each file is attached to this result as a resource "
                                                   + "link, which the client reads whole (resources/read), as it "
                                                   + "downloads. Don't repeat their content in your reply.");
        for (final DownloadFile file : offer.files()) {
            sb.append("\n- ").append(file.name()).append(": ").append(describe(file))
                    .append(" (from ").append(file.path()).append(')');
            if (AiDownloads.isTooLargeToRead(file)) {
                sb.append(": not attached, ").append(AiDownloads.tooLargeToRead(file));
            }
        }
        return sb.toString();
    }

    /// @param file A file of an offer.
    /// @return What it downloads as, e.g. "table, 1234 row(s), 56.0K".
    public static String describe(final DownloadFile file) {
        final String size = ModelStringUtil.formatIECByteSizeString(file.sizeBytes(), true);
        if (file.kind() == DownloadKind.TABLE) {
            return "table, " + file.rows() + " row(s), " + size;
        } else if (file.kind() == DownloadKind.DOCUMENT) {
            return "document, " + file.sections() + " section(s), " + size;
        }
        return "file, " + size;
    }
}

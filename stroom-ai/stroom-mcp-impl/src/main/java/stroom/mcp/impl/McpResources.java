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

package stroom.mcp.impl;

import stroom.ai.impl.AiAuditLog;
import stroom.ai.impl.downloads.AiDownloads;
import stroom.ai.impl.downloads.AiDownloads.Read;
import stroom.ai.impl.downloads.DownloadFile;
import stroom.ai.impl.downloads.DownloadOffer;
import stroom.ai.impl.tools.instructions.AgentKnowledge;

import io.modelcontextprotocol.spec.McpError;
import io.modelcontextprotocol.spec.McpSchema;
import io.modelcontextprotocol.spec.McpSchema.ListResourceTemplatesResult;
import io.modelcontextprotocol.spec.McpSchema.ListResourcesResult;
import io.modelcontextprotocol.spec.McpSchema.ReadResourceResult;
import io.modelcontextprotocol.spec.McpSchema.Resource;
import io.modelcontextprotocol.spec.McpSchema.ResourceTemplate;
import io.modelcontextprotocol.spec.McpSchema.TextResourceContents;
import jakarta.inject.Inject;
import jakarta.inject.Provider;

import java.net.URLDecoder;
import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.regex.Pattern;

/// The MCP resources Stroom serves on `/mcp`: the working guides (`stroom://guide/<name>`, and their index,
/// `stroom://guides`) and the field convention profiles (`stroom://conventions/<name>`), from [AgentKnowledge]. Each
/// guide and profile is listed as a resource of its own, as well as by the two templates, for clients that don't read
/// templates.
///
/// It also serves the files offered for download in a session (`offer_downloads`), each at
/// `stroom://downloads/<offer id>/<name>`, to that session only: they are found among the session's own offers, so
/// any other URI, or another session's, is not found, without saying whether it exists. A file is read as it
/// downloads in the chat ([AiDownloads#read]), with the same checks, and audited as a download is. They aren't
/// listed: the call's result links each one.
class McpResources {

    static final String GUIDES_URI = "stroom://guides";
    static final String GUIDE_PREFIX = "stroom://guide/";
    static final String CONVENTION_PREFIX = "stroom://conventions/";
    static final String DOWNLOAD_PREFIX = "stroom://downloads/";
    static final String GUIDE_TEMPLATE = GUIDE_PREFIX + "{name}";
    static final String CONVENTION_TEMPLATE = CONVENTION_PREFIX + "{name}";
    static final String MARKDOWN = "text/markdown";
    static final String YAML = "text/yaml";
    /// The guide template's description, which names every guide.
    static final String GUIDE_DESCRIPTION = "Working guides: event-logging, xslt, mapping, data-splitter, "
                                            + "json-input, reference-data, indexing, cef, documentation, "
                                            + "agent-instructions, visualisation, aggregated-feeds, joins, skills, "
                                            + "analytics.";
    static final String GUIDES_DESCRIPTION = "Index of the working guides.";
    static final String CONVENTION_DESCRIPTION = "A field convention profile.";

    private static final Pattern OFFER_ID = Pattern.compile("[0-9a-f]{12}");

    private final AgentKnowledge knowledge;
    private final Provider<AiDownloads> downloadsProvider;
    private final Provider<AiAuditLog> auditLogProvider;

    @Inject
    McpResources(final AgentKnowledge knowledge,
                 final Provider<AiDownloads> downloadsProvider,
                 final Provider<AiAuditLog> auditLogProvider) {
        this.knowledge = knowledge;
        this.downloadsProvider = downloadsProvider;
        this.auditLogProvider = auditLogProvider;
    }

    /// @return The resources: the guides' index, each guide and each convention profile.
    ListResourcesResult list() {
        final List<Resource> resources = new ArrayList<>();
        resources.add(Resource.builder(GUIDES_URI, "guides")
                .description(GUIDES_DESCRIPTION)
                .mimeType(MARKDOWN)
                .build());
        for (final String name : knowledge.guideNames()) {
            resources.add(Resource.builder(GUIDE_PREFIX + name, "guide/" + name)
                    .title(knowledge.guideTitle(name).orElse(name))
                    .description("A working guide: " + knowledge.guideTitle(name).orElse(name) + ".")
                    .mimeType(MARKDOWN)
                    .build());
        }
        for (final String name : knowledge.conventionNames()) {
            resources.add(Resource.builder(CONVENTION_PREFIX + name, "conventions/" + name)
                    .description(CONVENTION_DESCRIPTION)
                    .mimeType(YAML)
                    .build());
        }
        return new ListResourcesResult(resources, null);
    }

    /// @return The resource templates: a guide by name, and a convention profile by name.
    ListResourceTemplatesResult templates() {
        return new ListResourceTemplatesResult(List.of(
                ResourceTemplate.builder(GUIDE_TEMPLATE, "guide")
                        .description(GUIDE_DESCRIPTION)
                        .mimeType(MARKDOWN)
                        .build(),
                ResourceTemplate.builder(CONVENTION_TEMPLATE, "convention")
                        .description(CONVENTION_DESCRIPTION)
                        .mimeType(YAML)
                        .build()), null);
    }

    /// @param session The session reading it, whose user is the current user.
    /// @param uri     A resource's URI, e.g. `stroom://guide/xslt`, or a file offered in the session.
    /// @return Its text.
    /// @throws McpError if there is no such resource, saying what there is, or an offered file can't be read now,
    /// saying why.
    ReadResourceResult read(final McpSession session, final String uri) {
        if (uri != null && uri.startsWith(DOWNLOAD_PREFIX)) {
            return readDownload(session, uri);
        }
        if (GUIDES_URI.equals(uri)) {
            return text(uri, MARKDOWN, guidesIndex());
        }
        if (uri != null && uri.startsWith(GUIDE_PREFIX)) {
            final String name = uri.substring(GUIDE_PREFIX.length());
            return knowledge.guide(name)
                    .map(text -> text(uri, MARKDOWN, text))
                    .orElseThrow(() -> notFound("No guide '" + name + "'. Guides: "
                                                + String.join(", ", knowledge.guideNames())));
        }
        if (uri != null && uri.startsWith(CONVENTION_PREFIX)) {
            final String name = uri.substring(CONVENTION_PREFIX.length());
            return knowledge.convention(name)
                    .map(text -> text(uri, YAML, text))
                    .orElseThrow(() -> notFound("No convention '" + name + "'"));
        }
        throw notFound(unknown(uri));
    }

    /// @return The guides' index: each guide's URI and title.
    String guidesIndex() {
        final List<String> lines = new ArrayList<>(List.of("# Guides", ""));
        for (final String name : knowledge.guideNames()) {
            lines.add("- `" + GUIDE_PREFIX + name + "`: " + knowledge.guideTitle(name).orElse(""));
        }
        return String.join("\n", lines);
    }

    /// @param offer An offer made in a session.
    /// @param file  One of its files.
    /// @return The file's URI, by which the session reads it: its offer's id and its name as it downloads.
    static String downloadUri(final DownloadOffer offer, final DownloadFile file) {
        return DOWNLOAD_PREFIX + offer.id() + "/"
               + URLEncoder.encode(file.name(), StandardCharsets.UTF_8).replace("+", "%20");
    }

    /// @param uri A URI.
    /// @return The offer and file name it gives, if it is the URI of an offered file ([#downloadUri]): an offer's id
    /// and one file name, never a path.
    static Optional<DownloadRef> parseDownloadUri(final String uri) {
        if (uri == null || !uri.startsWith(DOWNLOAD_PREFIX)) {
            return Optional.empty();
        }
        final String rest = uri.substring(DOWNLOAD_PREFIX.length());
        final int slash = rest.indexOf('/');
        if (slash < 0 || rest.indexOf('/', slash + 1) >= 0) {
            return Optional.empty();
        }
        final String offerId = rest.substring(0, slash);
        final String name;
        try {
            name = URLDecoder.decode(rest.substring(slash + 1), StandardCharsets.UTF_8);
        } catch (final IllegalArgumentException e) {
            return Optional.empty();
        }
        if (!OFFER_ID.matcher(offerId).matches()
            || name.isBlank()
            || ".".equals(name)
            || "..".equals(name)
            || name.contains("/")
            || name.contains("\\")) {
            return Optional.empty();
        }
        return Optional.of(new DownloadRef(offerId, name));
    }

    // A file offered in the session, read as it downloads; any other is not found, as one that isn't there.
    private ReadResourceResult readDownload(final McpSession session, final String uri) {
        final Optional<DownloadRef> ref = parseDownloadUri(uri);
        final Optional<DownloadOffer> offer = ref.flatMap(found -> session.offer(found.offerId()));
        if (offer.isEmpty()) {
            throw notFound(unknown(uri));
        }
        final List<String> names = offer.get().names();
        final int index = names.indexOf(ref.get().name());
        if (index < 0) {
            throw notFound(unknown(uri));
        }
        final Read read = downloadsProvider.get().read(offer.get(), index);
        // Each read, or refusal, is a View event, as each download in the chat is.
        auditLogProvider.get().downloadRead(session.toolSession(), offer.get().chatId(), offer.get().id(),
                offer.get().files().get(index), read.refusal());
        if (read.isRefused()) {
            throw notFound(read.refusal());
        }
        return text(uri, AiDownloads.mediaType(read.file()), read.text());
    }

    private static String unknown(final String uri) {
        return "Unknown resource: " + uri;
    }

    private static ReadResourceResult text(final String uri, final String mimeType, final String text) {
        return new ReadResourceResult(List.of(new TextResourceContents(uri, mimeType, text)));
    }

    private static McpError notFound(final String message) {
        return McpError.builder(McpSchema.ErrorCodes.RESOURCE_NOT_FOUND)
                .message(message)
                .build();
    }


    /// A file offered in a session, as its URI gives it.
    ///
    /// @param offerId The offer's id.
    /// @param name    The file's name, as it downloads.
    record DownloadRef(String offerId, String name) {

    }
}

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

package stroom.mcp.impl.tools;

import stroom.ai.impl.AiConfig;
import stroom.ai.impl.McpEndpointConfig;
import stroom.ai.impl.tools.AbstractBuiltInTool;
import stroom.ai.impl.tools.StroomLinks;
import stroom.ai.impl.tools.ToolCall;
import stroom.ai.impl.tools.ToolCallContext;
import stroom.ai.impl.tools.ToolDefinition;
import stroom.ai.impl.tools.ToolName;
import stroom.ai.impl.tools.ToolPermissions;
import stroom.ai.impl.tools.ToolRefusal;
import stroom.ai.impl.tools.ToolResult;
import stroom.ai.impl.tools.ToolSchema.ArraySchema;
import stroom.ai.impl.tools.ToolSchema.ObjectSchema;
import stroom.ai.impl.tools.sample.SampleTexts;
import stroom.ai.impl.workspace.SessionWorkspace;
import stroom.ai.impl.workspace.WorkspaceException;
import stroom.ai.impl.workspace.WorkspacePath;
import stroom.ai.impl.workspace.WorkspacePath.Area;
import stroom.ai.shared.AiToolCategory;
import stroom.config.common.UriFactory;
import stroom.docref.DocRef;
import stroom.meta.api.StandardHeaderArguments;
import stroom.security.api.SecurityContext;
import stroom.security.shared.AppPermission;
import stroom.security.shared.DocumentPermission;
import stroom.util.logging.LambdaLogger;
import stroom.util.logging.LambdaLoggerFactory;
import stroom.util.logging.LogUtil;
import stroom.util.shared.NullSafe;

import jakarta.inject.Inject;
import jakarta.inject.Provider;

import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/// `upload_sample` - sends sample data into a build's feed as the user, as the real source's data is received. Text the
/// user pasted is sent at once ([FeedUploads]); files on the user's disk are given a command each, for the user's
/// terminal, that posts the file to `/mcp/upload` as the user ([SampleUploads]), never through the model.
class UploadSampleTool extends AbstractBuiltInTool {

    private static final LambdaLogger LOGGER = LambdaLoggerFactory.getLogger(UploadSampleTool.class);

    static final String FEED_ARG = "feed";
    static final String SAMPLE_ARG = "sample";
    static final String FILES_ARG = "files";
    static final String HEADERS_ARG = "headers";
    static final String STREAM_TYPE_ARG = "stream_type";
    static final String EFFECTIVE_TIME_ARG = "effective_time";
    static final String CONTEXT_ARG = "context";
    static final String PARTS_ARG = "parts";
    static final String WORKSPACE_FILE_ARG = "workspace_file";
    static final String RAW_REFERENCE = "Raw Reference";
    /// A reference sample's default effective time.
    static final String ALWAYS_EFFECTIVE = "2000-01-01T00:00:00.000Z";

    private final BuildFeeds buildFeeds;
    private final WriteGuard guard;
    private final BuildRecords records;
    private final BuildPlan plan;
    private final FeedUploads feedUploads;
    private final SampleUploads sampleUploads;
    private final SecurityContext securityContext;
    private final Provider<AiConfig> aiConfigProvider;
    private final Provider<UriFactory> uriFactoryProvider;

    @Inject
    UploadSampleTool(final BuildFeeds buildFeeds,
                     final WriteGuard guard,
                     final BuildRecords records,
                     final BuildPlan plan,
                     final FeedUploads feedUploads,
                     final SampleUploads sampleUploads,
                     final SecurityContext securityContext,
                     final Provider<AiConfig> aiConfigProvider,
                     final Provider<UriFactory> uriFactoryProvider) {
        super(ToolName.UPLOAD_SAMPLE);
        this.buildFeeds = buildFeeds;
        this.guard = guard;
        this.records = records;
        this.plan = plan;
        this.feedUploads = feedUploads;
        this.sampleUploads = sampleUploads;
        this.securityContext = securityContext;
        this.aiConfigProvider = aiConfigProvider;
        this.uriFactoryProvider = uriFactoryProvider;
    }

    @Override
    public AiToolCategory category() {
        return AiToolCategory.PROCESSING;
    }

    @Override
    public boolean isReadOnly() {
        // A stream in the build's feed.
        return false;
    }

    @Override
    public boolean changesOnlyItsBuild() {
        // Through WriteGuard, only what is in the build's folder.
        return true;
    }

    @Override
    public ToolPermissions permissions() {
        return ToolPermissions.builder()
                .requires(AppPermission.IMPORT_DATA_PERMISSION)
                .checksDocuments(DocumentPermission.VIEW, DocumentPermission.EDIT)
                .note("Data is stored as the user, as Stroom's own Upload stores it: they need Import Data and "
                      + "Edit on the feed, and the data must pass Stroom's receipt checks. Files (files=) are "
                      + "posted to /mcp/upload, which needs Use MCP Tools.")
                .build();
    }

    @Override
    public ToolDefinition definition() {
        return ToolDefinition.builder(toolName())
                .description(BuildPlan.onboardingLabel(ToolName.UPLOAD_SAMPLE.id())
                             + "Send sample data to a feed as the real source's data is received (Stroom's receipt "
                             + "checks, then stored as the user, as Stroom's Upload stores it), and return the "
                             + "receipt id and the raw stream it created. Upload each sample file as its own call, "
                             + "so each becomes a stream and every file is stepped. Only upload to feeds in a build "
                             + "(test feeds for updates), never to a production feed whose processor filters would "
                             + "pick the data up. Sample files on the user's disk go with files=: a command per file "
                             + "for the user's terminal sends each from their disk, whole, not through you. sample= "
                             + "is only for text the user pasted into the chat; workspace_file= sends a file in "
                             + "this session's workspace, read by the server.")
                .parameters(ObjectSchema.builder()
                        .addStringProperty(FEED_ARG, "Feed name, e.g. one created with create_feed.")
                        .addStringProperty(SAMPLE_ARG, "The raw data to send, exactly as the source produces it. "
                                                       + "Only for text the user pasted into the chat, exactly as "
                                                       + "pasted. A sample file on the user's disk goes with "
                                                       + "files= instead, whatever its size: your reader may cut "
                                                       + "it (VS Code's read_file cuts a line at 2,000 "
                                                       + "characters), and an agent that passed files' text "
                                                       + "uploaded 2 of each file's 985 records.")
                        .addProperty(FILES_ARG, stringArraySchema("The sample files on the user's disk, every one, "
                                                                  + "whatever their size: their paths as the "
                                                                  + "user's terminal sees them, e.g. "
                                                                  + "'sample-data/fortios/001_1.json'. Nothing is "
                                                                  + "sent now: you get a short-lived curl command "
                                                                  + "per file to run in the user's terminal, which "
                                                                  + "sends the file from their disk to Stroom whole, "
                                                                  + "as them (signed in with their Stroom API key), "
                                                                  + "and prints its stream id."))
                        .addStringProperty(WORKSPACE_FILE_ARG, "A file in this session's workspace to send in place "
                                                               + "of sample, e.g. '/outputs/sample.log': read by "
                                                               + "the server, so its text never passes through "
                                                               + "you.")
                        .addProperty(HEADERS_ARG, ObjectSchema.builder()
                                .description("Extra receipt headers, e.g. {'MyHost': 'ws01'}; readable in XSLT with "
                                             + "stroom:meta().")
                                .build())
                        .addStringProperty(CONTEXT_ARG, "Context data sent with sample, as the source sends it "
                                                        + "(only when the user gives it, or asks to enrich from it): "
                                                        + "stored as the stream's Context child, which a pipeline "
                                                        + "reference with stream_type 'Context' reads.")
                        .addProperty(PARTS_ARG, ArraySchema.builder()
                                .description("Or several parts of one stream, each with its own context data: "
                                             + "[{sample, context}], in order (in place of sample and context).")
                                .items(ObjectSchema.builder()
                                        .addStringProperty(SAMPLE_ARG, "The part's raw data.")
                                        .addStringProperty(CONTEXT_ARG, "Its context data.")
                                        .required(SAMPLE_ARG, CONTEXT_ARG)
                                        .build())
                                .build())
                        .addStringProperty(STREAM_TYPE_ARG, "'Raw Events', or 'Raw Reference' for a reference "
                                                            + "feed.")
                        .addStringProperty(EFFECTIVE_TIME_ARG, "Reference data only: from when it applies (ISO 8601 "
                                                               + "UTC). A lookup uses the reference data in effect "
                                                               + "at the event stream's time. Default: "
                                                               + ALWAYS_EFFECTIVE + ", a table that always applied, "
                                                               + "so it covers sample events uploaded before it.")
                        .required(FEED_ARG)
                        .build())
                .build();
    }

    @Override
    public ToolResult execute(final ToolCall call, final ToolCallContext context) {
        try {
            return JsonResults.of(upload(call, context));
        } catch (final ToolRefusal e) {
            return JsonResults.refused(e);
        }
    }

    /// How sample files reach the feed: upload_sample's commands, or the user in the Stroom UI.
    ///
    /// No curl to Stroom's datafeed is given here for the user: with 'Bearer <their token or API key>', an agent
    /// may run it from its own terminal (PowerShell's curl alias, then Invoke-WebRequest, then a 401) before it
    /// calls upload_sample, and the agent has no token for the datafeed.
    ///
    /// @param links How the caller links to Stroom.
    /// @param feed  The feed.
    /// @return What the agent is told to do next with the user's sample files.
    static String sentByUser(final StroomLinks links, final DocRef feed) {
        return "Next: upload_sample feed=" + feed.getName() + " files=[their paths], and run the command it gives "
               + "for each file in the user's terminal: it sends the file from their disk whole, and prints its "
               + "stream_id. Never send files to Stroom's datafeed yourself (you have no token for it), and don't "
               + "pass their text through you. Only if there is no terminal, the user uploads them in Stroom (the "
               + "feed, " + links.documentTarget(feed) + ", its Data tab, Upload), and stream_meta feeds=['"
               + feed.getName() + "'] gives each stream id. Either way, carry on with stream_ids.";
    }

    private Map<String, Object> upload(final ToolCall call, final ToolCallContext context) {
        final String feed = stringArg(call, FEED_ARG);
        if (feed == null) {
            throw new ToolRefusal("Give feed");
        }
        final List<String> files = stringListArg(call, FILES_ARG);
        final String workspaceFile = stringArg(call, WORKSPACE_FILE_ARG);
        final String given = rawArg(call, SAMPLE_ARG);
        if (workspaceFile != null && (!NullSafe.isEmptyString(given) || !files.isEmpty()
                                      || argsMap(call).get(PARTS_ARG) != null)) {
            throw new ToolRefusal("Give workspace_file alone, not with sample, files or parts: each is the sample "
                                  + "in another way");
        }
        final String sample = workspaceFile == null
                ? given
                : workspaceText(context, workspaceFile);
        final String sampleArg = workspaceFile == null
                ? SAMPLE_ARG
                : WORKSPACE_FILE_ARG;
        final Map<String, String> headers = headers(call);
        final String streamType = NullSafe.nonBlankStringElse(stringArg(call, STREAM_TYPE_ARG), "Raw Events");
        String effectiveTime = stringArg(call, EFFECTIVE_TIME_ARG);
        if (RAW_REFERENCE.equals(streamType) && effectiveTime == null) {
            // A directory uploaded without one would take effect when it arrived, after the event samples, whose
            // lookups would then find no reference data.
            effectiveTime = ALWAYS_EFFECTIVE;
        }
        final List<ContextSamples.Part> parts = ContextSamples.parts(sample, rawArg(call, CONTEXT_ARG),
                argsMap(call).get(PARTS_ARG));
        if (!parts.isEmpty()) {
            if (!files.isEmpty()) {
                throw new ToolRefusal("Context data goes with sample (or parts); files on the user's disk with "
                                      + "context are a .zip of NNN.dat and NNN.ctx pairs, sent with files=");
            }
            return withContext(context, feed, parts, streamType, effectiveTime, headers);
        }
        if (!files.isEmpty() && NullSafe.isEmptyString(sample)) {
            final Map<String, String> fileHeaders = new LinkedHashMap<>();
            if (effectiveTime != null) {
                fileHeaders.put(StandardHeaderArguments.EFFECTIVE_TIME, effectiveTime);
            }
            fileHeaders.putAll(headers);
            return commands(context, feed, files, streamType, fileHeaders);
        }
        if (NullSafe.isEmptyString(sample)) {
            throw new ToolRefusal(workspaceFile == null
                    ? "Give files (the sample files' paths on the user's disk), sample (only text the user pasted "
                      + "into the chat) or workspace_file (a file in this session's workspace)"
                    : "workspace_file '" + workspaceFile + "' is empty: there is no sample in it to send");
        }
        SampleTexts.checkSample(sample, sampleArg);
        checkImportData(feed);
        // Before anything waits for them: a path no command can carry safely is refused.
        FeedUploads.checkPaths(files);
        final DocRef match = buildFeeds.buildFeed(context.session(), feed);
        if (buildFeeds.sampleFiles(match)) {
            // Where the terminal command fails, the agent may otherwise upload a few records of each file as text.
            throw new ToolRefusal("Feed " + feed + "'s samples are files on the user's disk (it was given commands "
                                  + "for them): text isn't taken for it. Call upload_sample with files=[their "
                                  + "paths] for fresh commands, and run each in the user's terminal exactly as "
                                  + "given (copy it whole; don't retype or edit it).");
        }
        final Map<String, String> receipt = new LinkedHashMap<>();
        receipt.put(StandardHeaderArguments.TYPE, streamType);
        if (effectiveTime != null) {
            receipt.put(StandardHeaderArguments.EFFECTIVE_TIME, effectiveTime);
        }
        receipt.putAll(headers);
        final byte[] data = sample.getBytes(StandardCharsets.UTF_8);
        final FeedUploads.Sent sent = feedUploads.send(feed, streamType, receipt, workspaceFile == null
                        ? SAMPLE_ARG
                        : WorkspacePath.parse(workspaceFile).segments().getLast(),
                new ByteArrayInputStream(data), workspaceFile == null
                        ? Math.max(sampleUploads.maxBytes(), data.length)
                        : sampleUploads.maxBytes());
        rememberUpload(match, sent);
        final Map<String, Object> result = new LinkedHashMap<>();
        result.put("feed", feed);
        if (sent.streamId() == null) {
            result.put("receipt_id", sent.receiptId());
            result.put("stream_id", null);
            result.put("hint", "Stroom accepted the data but the stream is not visible yet; check stream_meta "
                               + "feeds=['" + feed + "'] shortly.");
            return result;
        }
        result.putAll(sent.toMap());
        result.put("hint", "One stream per sample file: upload the next file, or go on with the plan (next).");
        return plan.withNext(context, plan.buildOf(match).orElse(null), result);
    }

    // The text of a file in the session's workspace (a sample the agent has there, e.g. a chat's attachment or a
    // file it wrote, is sent without its text passing through the model). Only the
    // session's own workspace: WorkspacePath refuses '..' and anything outside its small character set, and its
    // paths name the session's own files, never files on disk.
    private String workspaceText(final ToolCallContext context, final String given) {
        final SessionWorkspace workspace = context.workspace().orElseThrow(() -> new ToolRefusal(
                "workspace_file reads a file in this session's workspace, which it has none of: give sample or "
                + "files"));
        final WorkspacePath path;
        try {
            path = WorkspacePath.parse(given);
        } catch (final WorkspaceException e) {
            throw new ToolRefusal("workspace_file '" + given + "' isn't a path in this session's workspace ("
                                  + e.getMessage() + "): give a file's path, e.g. '/outputs/sample.log'");
        }
        if (!path.isFile() || (path.area() != Area.OUTPUTS && path.area() != Area.ATTACHMENTS)) {
            throw new ToolRefusal("workspace_file is a file in /outputs/ or /attachments/ of this session's "
                                  + "workspace, e.g. '/outputs/sample.log', not '" + given + "'");
        }
        try {
            final long size = workspace.size(path);
            if (size > sampleUploads.maxBytes()) {
                throw new ToolRefusal("workspace_file '" + path + "' is " + size + " bytes, over the "
                                      + sampleUploads.maxMb() + " MB a sample may be: send part of it");
            }
            return Files.readString(workspace.localFile(path), StandardCharsets.UTF_8);
        } catch (final WorkspaceException e) {
            throw new ToolRefusal("workspace_file '" + path + "' can't be read: " + e.getMessage());
        } catch (final IOException | UncheckedIOException e) {
            throw new ToolRefusal("workspace_file '" + path + "' can't be read as UTF-8 text: a sample sent from "
                                  + "the workspace is text");
        }
    }

    // Sample text with context data: one stream, a part (and its Context child) each.
    private Map<String, Object> withContext(final ToolCallContext context,
                                            final String feed,
                                            final List<ContextSamples.Part> parts,
                                            final String streamType,
                                            final String effectiveTime,
                                            final Map<String, String> headers) {
        checkImportData(feed);
        final DocRef match = buildFeeds.buildFeed(context.session(), feed);
        if (buildFeeds.sampleFiles(match)) {
            throw new ToolRefusal("Feed " + feed + "'s samples are files on the user's disk: text isn't taken for "
                                  + "it. A file with context data is a .zip of NNN.dat and NNN.ctx pairs, sent with "
                                  + "files=.");
        }
        final Map<String, String> receipt = new LinkedHashMap<>();
        receipt.put(StandardHeaderArguments.TYPE, streamType);
        if (effectiveTime != null) {
            receipt.put(StandardHeaderArguments.EFFECTIVE_TIME, effectiveTime);
        }
        receipt.putAll(headers);
        final byte[] data = ContextSamples.zip(parts);
        final FeedUploads.Sent sent = feedUploads.send(feed, streamType, receipt, ContextSamples.FILE_NAME,
                new ByteArrayInputStream(data), Math.max(sampleUploads.maxBytes(), data.length));
        rememberUpload(match, sent);
        final Map<String, Object> result = new LinkedHashMap<>();
        result.put("feed", feed);
        result.putAll(sent.toMap());
        result.put("parts", parts.size());
        result.put("context", true);
        if (sent.streamId() == null) {
            result.put("hint", "Stroom accepted the data but the stream is not visible yet; check stream_meta "
                               + "feeds=['" + feed + "'] shortly.");
            return result;
        }
        result.put("hint", "One stream of " + parts.size() + " part(s), each with its Context child: fetch_events "
                           + "stream_id=" + sent.streamId() + " child_type='Context' reads them (first_record the "
                           + "part). propose_context_lookup finds how the records' fields pick out a context entry.");
        return plan.withNext(context, plan.buildOf(match).orElse(null), result);
    }

    // A stream the upload made in a build's feed, kept in the build's record as the build's: promotion's tidy-up
    // takes it for a sample, and no other stream uploaded to the feed. Not kept, it is left at promotion, so a failure
    // here doesn't fail the upload.
    private void rememberUpload(final DocRef feed, final FeedUploads.Sent sent) {
        if (sent.streamId() == null) {
            return;
        }
        try {
            guard.buildOf(feed).ifPresent(build -> records.addUploadedStream(build, feed, sent.streamId()));
        } catch (final RuntimeException e) {
            LOGGER.warn(() -> LogUtil.message("Stream {} uploaded to {} not kept as the build's: {}",
                    sent.streamId(), feed.getName(), e.getMessage()), e);
        }
    }

    // upload_sample with files=: the files waiting for this user, and a curl command per file, for their terminal.
    private Map<String, Object> commands(final ToolCallContext context,
                                         final String feed,
                                         final List<String> files,
                                         final String streamType,
                                         final Map<String, String> headers) {
        checkImportData(feed);
        // Before anything waits for them: a path no command can carry safely is refused.
        FeedUploads.checkPaths(files);
        final DocRef match = buildFeeds.buildFeed(context.session(), feed);
        checkUploadsReachable(context, match);
        final String build = guard.buildOf(match).orElse(null);
        final SampleUploads.Pending pending = sampleUploads.issue(securityContext.getUserRef().getUuid(), feed,
                match.getUuid(), streamType, headers, build, files);
        if (build != null) {
            records.update(build, match, entry -> entry.put(BuildFeeds.SAMPLE_FILES, true));
        }
        final String url = uriFactoryProvider.get().publicUri(SampleUploads.PATH + "/" + pending.id()).toString();
        final long minutes = Math.max(1, (pending.expiresMs() - sampleUploads.now()) / 60_000);
        final Map<String, Object> result = new LinkedHashMap<>();
        result.put("feed", feed);
        result.put("expires_in_minutes", minutes);
        result.put("max_mb", sampleUploads.maxMb());
        result.put("commands", FeedUploads.commands(url, files));
        result.put("hint", "Run each file's command in the user's terminal (powershell on Windows, else bash), from "
                           + "the folder its path is relative to; they approve it. It sends the file as them: "
                           + "with their Stroom API key (or token) in " + FeedUploads.KEY_VARIABLE + ", which they "
                           + "set in that terminal first; never ask for the key in the chat, and never put it in "
                           + "the command. Pass the command to the terminal exactly as given, copied whole: don't "
                           + "retype or edit it. Each prints JSON with the stream_id. The commands last " + minutes
                           + " minute(s), each file once: if they run out, call upload_sample with files= again. "
                           + "If curl.exe reports CRYPT_E_NO_REVOCATION_CHECK (Windows can't reach the "
                           + "certificate's revocation list), add --ssl-no-revoke; never --insecure, which drops the "
                           + "TLS check altogether. Once every file has its stream_id: build_status build="
                           + plan.buildOf(match).orElse("<the build>") + " gives the next step. Don't read or pass "
                           + "the files' text yourself.");
        return result;
    }

    // The commands post to /mcp/upload, which is off with the MCP endpoint and needs Use MCP Tools.
    private void checkUploadsReachable(final ToolCallContext context, final DocRef feed) {
        final boolean enabled = NullSafe.getOrElse(aiConfigProvider.get(), AiConfig::getMcpEndpoint,
                McpEndpointConfig::isEnabled, true);
        final String why;
        if (!enabled) {
            why = "is turned off";
        } else if (!securityContext.hasAppPermission(AppPermission.USE_MCP_TOOLS)) {
            why = "needs the '" + AppPermission.USE_MCP_TOOLS.getDisplayValue() + "' permission, which the user "
                  + "doesn't have";
        } else {
            return;
        }
        throw new ToolRefusal("The commands post the files to Stroom's MCP endpoint (" + SampleUploads.PATH + "), "
                              + "which " + why + ": the user uploads the files in Stroom instead (the feed, "
                              + context.links().documentTarget(feed) + ", its Data tab, Upload, each file as its "
                              + "own stream), and stream_meta feeds=['" + feed.getName() + "'] gives each stream "
                              + "id.");
    }

    private void checkImportData(final String feed) {
        if (!securityContext.hasAppPermission(AppPermission.IMPORT_DATA_PERMISSION)) {
            throw new ToolRefusal("Sending data to feed " + feed + " needs the '"
                                  + AppPermission.IMPORT_DATA_PERMISSION.getDisplayValue() + "' permission, which "
                                  + "the user doesn't have: ask an administrator for it.");
        }
    }

    private static Map<String, String> headers(final ToolCall call) {
        final Map<String, String> headers = new LinkedHashMap<>();
        if (argsMap(call).get(HEADERS_ARG) instanceof final Map<?, ?> given) {
            given.forEach((name, value) -> {
                if (name != null && value != null) {
                    headers.put(String.valueOf(name), String.valueOf(value));
                }
            });
        }
        return headers;
    }
}

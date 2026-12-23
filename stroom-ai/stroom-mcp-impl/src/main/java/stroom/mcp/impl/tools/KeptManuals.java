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

import stroom.ai.impl.AiCompactionConfig;
import stroom.ai.impl.extraction.ExtractionChange;
import stroom.ai.impl.tools.JsonValues;
import stroom.ai.impl.tools.ToolCallContext;
import stroom.ai.impl.tools.ToolName;
import stroom.ai.impl.tools.ToolRefusal;
import stroom.ai.impl.tools.ToolRunContext;
import stroom.ai.impl.workspace.SessionWorkspace;
import stroom.ai.impl.workspace.WorkspaceException;
import stroom.ai.impl.workspace.WorkspacePath;
import stroom.ai.impl.workspace.WorkspacePath.Area;
import stroom.mcp.impl.tools.manual.ManualOutline;
import stroom.mcp.impl.tools.manual.ManualSection;
import stroom.mcp.impl.tools.manual.ManualThreshold;
import stroom.mcp.impl.tools.manual.SectionKind;
import stroom.openai.shared.OpenAIModelDoc;
import stroom.util.json.JsonUtil;
import stroom.util.logging.LambdaLogger;
import stroom.util.logging.LambdaLoggerFactory;
import stroom.util.logging.LogUtil;
import stroom.util.shared.NullSafe;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.TreeMap;

/// The vendor manuals `record_source_notes` keeps: Stroom holds every one, whatever its size, so the model never
/// sends a manual's text back. A manual comes as a file in the session's workspace (a chat's attachment, read by
/// path), as numbered parts the agent sends once each (over /mcp), whole as text, or as a Documentation doc already in
/// Stroom. Once a manual is whole, it is outlined ([ManualOutline]) and said to be read whole or, past the threshold
/// for the model ([ManualThreshold]), a section at a time.
final class KeptManuals {

    private static final LambdaLogger LOGGER = LambdaLoggerFactory.getLogger(KeptManuals.class);

    /// The notes block's key for the manuals sent in parts: by Reference doc name, how many parts, the length of
    /// the doc's heading and each part received (its characters and SHA-256).
    static final String DOCUMENT_PARTS = "document_parts";
    /// The folder a long manual's outline is saved in, for jq.
    static final String FOLDER = "/outputs/record_source_notes/";
    /// The most field-reference or glossary sections a result lists; the rest are in the saved outline.
    static final int MOST_LISTED = 40;
    /// The most bytes a manual read from the workspace may have.
    static final long MAX_FILE_BYTES = 64L * 1024 * 1024;

    private static final String PARTS = "parts";
    /// The key of the characters of a Reference doc's heading, before the manual's text.
    static final String HEADER_CHARS = "header_chars";
    private static final String RECEIVED = "received";
    private static final int MOST_NAME_CHARS = 100;

    private KeptManuals() {
        // Static only.
    }

    /// @param context The call's context.
    /// @param given   A workspace path, as the agent gave it.
    /// @param where   Where in the call it was given, e.g. `documents[0].path`.
    /// @return The file's text: read by the server, so it never passes through the model.
    /// @throws ToolRefusal if there is no such text file in the session's workspace.
    static String workspaceText(final ToolCallContext context, final String given, final String where) {
        final SessionWorkspace workspace = context.workspace().orElseThrow(() -> new ToolRefusal(
                where + " is a file in this session's workspace, which it has none of: send the manual's text in "
                + "numbered parts (part, parts), each once"));
        final WorkspacePath path;
        try {
            path = WorkspacePath.parse(given);
        } catch (final WorkspaceException e) {
            throw new ToolRefusal(where + " '" + given + "' isn't a path in this session's workspace ("
                                  + e.getMessage() + "), e.g. '/attachments/12.md'");
        }
        if (!path.isFile() || !List.of(Area.ATTACHMENTS, Area.OUTPUTS, Area.DOCUMENTS).contains(path.area())) {
            throw new ToolRefusal(where + " is a file in /attachments/, /outputs/ or /documents/ of this "
                                  + "session's workspace, e.g. '/attachments/12.md', not '" + given + "'");
        }
        final String text;
        try {
            final long size = workspace.size(path);
            if (size > MAX_FILE_BYTES) {
                throw new ToolRefusal(where + " '" + path + "' is " + size + " bytes, over the "
                                      + MAX_FILE_BYTES / 1024 / 1024 + " MB a manual read from the workspace may be");
            }
            text = Files.readString(workspace.localFile(path), StandardCharsets.UTF_8);
        } catch (final WorkspaceException e) {
            throw new ToolRefusal(where + " '" + path + "' can't be read: " + e.getMessage());
        } catch (final IOException | UncheckedIOException e) {
            throw new ToolRefusal(notText(where, path.toString()));
        }
        if (text.startsWith("%PDF") || text.indexOf(0) >= 0) {
            throw new ToolRefusal(notText(where, path.toString()));
        }
        if (text.isBlank()) {
            throw new ToolRefusal(where + " '" + path + "' is empty");
        }
        return text;
    }

    private static String notText(final String where, final String path) {
        return where + " '" + path + "' isn't text: a manual is kept as text or Markdown only. Ask the user to "
               + "convert it (a PDF to text or Markdown) and attach that.";
    }

    /// Adds a part of a manual sent in numbered parts to its Reference doc's text: the parts held so far, in their
    /// order, after the doc's heading. A part sent again with the same text changes nothing.
    ///
    /// @param existing The Reference doc's text now, or null if it isn't made yet.
    /// @param entry    The manual's entry in [#DOCUMENT_PARTS], or null for none yet.
    /// @param header   The doc's heading, used when the doc is made.
    /// @param part     The part, from 1.
    /// @param parts    How many parts there are.
    /// @param text     The part's text, verbatim.
    /// @param where    Where in the call it was given, for a refusal.
    /// @return The doc's text and entry after it.
    static Assembled withPart(final String existing,
                              final Map<String, Object> entry,
                              final String header,
                              final int part,
                              final int parts,
                              final String text,
                              final String where) {
        final Map<String, Object> earlier = NullSafe.map(entry);
        final Map<Integer, Map<String, Object>> received = new TreeMap<>();
        JsonValues.mapOrEmpty(earlier.get(RECEIVED)).forEach((number, held) -> received.put(
                Integer.parseInt(number), JsonValues.mapOrEmpty(held)));
        final Object total = earlier.get(PARTS);
        if (total instanceof final Number number && number.intValue() != parts && !received.isEmpty()) {
            throw new ToolRefusal(where + ": this document was begun in " + number.intValue() + " parts, not "
                                  + parts + ": send the rest as parts of " + number.intValue()
                                  + ", or give it another title to begin again");
        }
        final boolean begun = existing != null && !received.isEmpty();
        final String headerText = begun
                ? existing.substring(0, Math.min(existing.length(), intOf(earlier.get(HEADER_CHARS))))
                : header;
        final Map<Integer, String> texts = begun
                ? held(existing.substring(headerText.length()), received, where)
                : new TreeMap<>();
        final String hash = ExtractionChange.sha256(text);
        final boolean already = received.containsKey(part) && hash.equals(received.get(part).get("sha256"));
        if (!already) {
            texts.put(part, text);
            final Map<String, Object> one = new LinkedHashMap<>();
            one.put("chars", text.length());
            one.put("sha256", hash);
            received.put(part, one);
        }
        final Map<String, Object> out = new LinkedHashMap<>();
        out.put(PARTS, parts);
        out.put(HEADER_CHARS, headerText.length());
        final Map<String, Object> byNumber = new LinkedHashMap<>();
        received.forEach((number, held) -> byNumber.put(String.valueOf(number), held));
        out.put(RECEIVED, byNumber);
        final List<Integer> missing = new ArrayList<>();
        for (int i = 1; i <= parts; i++) {
            if (!received.containsKey(i)) {
                missing.add(i);
            }
        }
        final String manual = String.join("", texts.values());
        return new Assembled(headerText + manual, out, already, missing, missing.isEmpty()
                ? manual
                : null);
    }

    // The parts the doc holds, cut from its text by their lengths, in part order.
    private static Map<Integer, String> held(final String body,
                                             final Map<Integer, Map<String, Object>> received,
                                             final String where) {
        final Map<Integer, String> texts = new TreeMap<>();
        int at = 0;
        for (final Map.Entry<Integer, Map<String, Object>> held : received.entrySet()) {
            final int chars = intOf(held.getValue().get("chars"));
            if (at + chars > body.length()) {
                throw changedSince(where);
            }
            texts.put(held.getKey(), body.substring(at, at + chars));
            at += chars;
        }
        if (at != body.length()) {
            throw changedSince(where);
        }
        return texts;
    }

    private static ToolRefusal changedSince(final String where) {
        return new ToolRefusal(where + ": the Reference doc this document's parts are kept in was changed since "
                               + "they were sent, so a part can't be put in its place: give the document another "
                               + "title and send every part again");
    }

    private static int intOf(final Object value) {
        return value instanceof final Number number
                ? number.intValue()
                : 0;
    }

    /// The most characters a manual may have for the model to read it whole: the context window the agent gave,
    /// else the chat's model's, else Stroom's default ([ManualThreshold#DEFAULT_WINDOW_TOKENS]).
    ///
    /// @param context       The call's context.
    /// @param contextTokens The agent's context window in tokens as it gave it, or null.
    /// @param config        The compaction settings (the reply reserve).
    /// @return The threshold and what it was worked out from.
    static Threshold threshold(final ToolCallContext context,
                               final Integer contextTokens,
                               final AiCompactionConfig config) {
        if (contextTokens != null && contextTokens > 0) {
            return new Threshold(ManualThreshold.longManualChars(contextTokens, config),
                    "your context window of " + contextTokens + " tokens");
        }
        return threshold(contextTokens, context.runContext()
                .map(ToolRunContext::getModelDoc)
                .map(OpenAIModelDoc::getMaxContextWindowTokens)
                .orElse(0), config);
    }

    /// @param contextTokens The agent's context window in tokens as it gave it, or null.
    /// @param window        The chat's model's context window, or 0 when not known (over /mcp).
    /// @param config        The compaction settings (the reply reserve).
    /// @return The threshold and what it was worked out from: the given window, else the chat model's, else the
    /// default.
    static Threshold threshold(final Integer contextTokens, final int window, final AiCompactionConfig config) {
        if (contextTokens != null && contextTokens > 0) {
            return new Threshold(ManualThreshold.longManualChars(contextTokens, config),
                    "your context window of " + contextTokens + " tokens");
        }
        if (window > 0) {
            return new Threshold(ManualThreshold.longManualChars(window, config),
                    "the chat's model's context window of " + window + " tokens");
        }
        return new Threshold(ManualThreshold.longManualChars(0, config),
                "a " + ManualThreshold.DEFAULT_WINDOW_TOKENS + "-token context window, Stroom's default where the "
                + "model's isn't known (give context_tokens for yours)");
    }

    /// How the model is to read a whole manual kept in Stroom: whole, or past the threshold a section at a time from
    /// its outline, which is saved to the workspace for jq.
    ///
    /// @param name      The Reference doc's name.
    /// @param uuid      Its UUID.
    /// @param manual    The manual's text (without the doc's heading).
    /// @param threshold The threshold for the model.
    /// @param workspace The session's workspace, to save a long manual's outline in, or null.
    /// @return What the result says of it.
    static Map<String, Object> reading(final String name,
                                       final String uuid,
                                       final String manual,
                                       final Threshold threshold,
                                       final SessionWorkspace workspace) {
        final Map<String, Object> out = new LinkedHashMap<>();
        out.put("name", name);
        out.put("uuid", uuid);
        out.put("chars", manual.length());
        if (!ManualThreshold.isLong(manual.length(), threshold.chars())) {
            out.put("read", "whole");
            return out;
        }
        out.put("read", "by section");
        out.put("threshold_chars", threshold.chars());
        final ManualOutline outline = ManualOutline.of(manual);
        final Map<String, Object> summary = new LinkedHashMap<>();
        summary.put("sections", outline.sections().size());
        final Map<String, Object> byKind = new LinkedHashMap<>();
        outline.countsByKind().forEach((kind, count) -> byKind.put(kind.id(), count));
        summary.put("by_kind", byKind);
        // Only the chapters holding what the agent reads (event, field-reference or glossary sections): a long
        // manual's other chapters (installation, troubleshooting) would cost the result without use.
        summary.put("chapters", outline.chapters().stream()
                .filter(chapter -> chapter.kinds().keySet().stream().anyMatch(kind -> kind != SectionKind.OTHER))
                .map(chapter -> chapter.id() + " " + chapter.title() + ": " + chapter.sections() + " sections, "
                                + chapter.chars() + " chars, " + chapter.eventSections() + " event_reference")
                .toList());
        summary.put(SectionKind.FIELD_REFERENCE.id(), lines(outline, SectionKind.FIELD_REFERENCE, MOST_LISTED));
        summary.put(SectionKind.GLOSSARY.id(), lines(outline, SectionKind.GLOSSARY, MOST_LISTED));
        // The event sections only by jq on the saved outline, or a section at a time from catalogue_event_types: a
        // list of hundreds would be as long as the manual's threshold.
        final String saved = saved(name, uuid, outline, workspace);
        if (saved != null) {
            summary.put("saved", saved);
        }
        out.put("outline", summary);
        out.put("how", "Past the " + threshold.chars() + " characters read whole with " + threshold.basis()
                       + ": never read it whole or send it back. Stroom gives it a section at a time: "
                       + ToolName.CATALOGUE_EVENT_TYPES.id() + " section=<id> (its text, the fields you recorded "
                       + "above it). Read the field_reference and glossary sections first and record their fields "
                       + "here. Then the event sections: the user picks the chapters that apply, and each section's "
                       + "reply names the next; propose each section's event types with section=<id> "
                       + "proposals=[...] (proposals=[] where it has none) before reading the next."
                       + (saved == null
                ? ""
                : " The whole outline is in " + saved + " (jq '.sections[] | select(.kind==\"event_reference\")')."));
        return out;
    }

    // A kind's sections, one line each: id, heading, lines (from 1) and size.
    private static List<String> lines(final ManualOutline outline, final SectionKind kind, final int most) {
        return outline.sections().stream()
                .filter(section -> section.kind() == kind)
                .limit(most)
                .map(KeptManuals::line)
                .toList();
    }

    private static String line(final ManualSection section) {
        final List<String> path = section.headingPath();
        return section.id() + " " + String.join(" > ", path.subList(Math.max(0, path.size() - 2), path.size()))
               + " (lines " + (section.startLine() + 1) + "-" + section.endLine() + ", " + section.chars()
               + " chars)";
    }

    // The whole outline saved for jq, or null where the session has no workspace or it can't be written.
    private static String saved(final String name,
                                final String uuid,
                                final ManualOutline outline,
                                final SessionWorkspace workspace) {
        if (workspace == null) {
            return null;
        }
        final String slug = name.replaceAll("[^A-Za-z0-9._]+", "-")
                .replaceAll("^[-.]+|-+$", "")
                .toLowerCase(Locale.ROOT);
        try {
            final WorkspacePath path = WorkspacePath.parse(FOLDER + slug.substring(0, Math.min(MOST_NAME_CHARS,
                    slug.length())) + "-outline.json");
            workspace.write(path, JsonUtil.writeValueAsString(outline.toJson(), false), uuid);
            return path.toString();
        } catch (final RuntimeException e) {
            LOGGER.debug(() -> LogUtil.message("A manual's outline not saved: {}", e.getMessage()), e);
            return null;
        }
    }

    /// A manual's Reference doc text after a part is added.
    ///
    /// @param body    The doc's text: its heading, then the parts held, in order.
    /// @param entry   The manual's entry in [#DOCUMENT_PARTS].
    /// @param already True if the part was held already, with the same text: nothing changed.
    /// @param missing The parts still to send, in order.
    /// @param manual  The whole manual's text once every part is held, else null.
    record Assembled(String body, Map<String, Object> entry, boolean already, List<Integer> missing, String manual) {

    }

    /// The most characters a manual may have for the model to read it whole, and what it was worked out from.
    ///
    /// @param chars The threshold in characters.
    /// @param basis The context window it is from, in words.
    record Threshold(int chars, String basis) {

    }
}

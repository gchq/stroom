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

package stroom.ai.impl.tools.documents;

import stroom.ai.impl.tools.AbstractWorkspaceTool;
import stroom.ai.impl.tools.ToolCall;
import stroom.ai.impl.tools.ToolCallContext;
import stroom.ai.impl.tools.ToolDefinition;
import stroom.ai.impl.tools.ToolDescription;
import stroom.ai.impl.tools.ToolName;
import stroom.ai.impl.tools.ToolPermissions;
import stroom.ai.impl.tools.ToolResult;
import stroom.ai.impl.tools.ToolSchema;
import stroom.ai.impl.tools.ToolSchema.ObjectSchema;
import stroom.ai.impl.workspace.ChatWorkspace;
import stroom.ai.impl.workspace.SessionWorkspace;
import stroom.ai.impl.workspace.WorkspaceException;
import stroom.ai.impl.workspace.WorkspacePath;
import stroom.ai.shared.AiToolCategory;
import stroom.docref.DocRef;
import stroom.explorer.shared.ExplorerNode;
import stroom.security.shared.DocumentPermission;
import stroom.util.json.JsonUtil;
import stroom.util.logging.LambdaLogger;
import stroom.util.logging.LambdaLoggerFactory;

import jakarta.inject.Inject;

import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;

/// `document_documentation` - the Markdown on a Stroom document's Documentation tab, read as the user. The tab edits
/// the document's own `description` field, which each type declares for itself, so the document is read through
/// its type's handler and the field taken from it. A document the user can't view is refused without saying
/// whether it exists.
public class DocumentDocumentationTool extends AbstractWorkspaceTool {

    static final String UUID_ARG = "uuid";
    // The type of a Documentation document.
    private static final String DOCUMENTATION_TYPE = "Documentation";
    /// The field the Documentation tab edits.
    static final String DESCRIPTION_FIELD = "description";
    // The field holding a Documentation document's own text.
    private static final String DOCUMENTATION_FIELD = "documentation";

    private static final LambdaLogger LOGGER = LambdaLoggerFactory.getLogger(DocumentDocumentationTool.class);

    private final DocumentAccess documentAccess;

    @Inject
    DocumentDocumentationTool(final ChatWorkspace workspace, final DocumentAccess documentAccess) {
        super(ToolName.DOCUMENT_DOCUMENTATION, workspace);
        this.documentAccess = documentAccess;
    }

    @Override
    public ToolPermissions permissions() {
        return ToolPermissions.builder()
                .checksDocuments(DocumentPermission.VIEW)
                .build();
    }

    @Override
    public AiToolCategory category() {
        return AiToolCategory.CORE;
    }

    @Override
    public ToolDefinition definition() {
        return ToolDefinition.builder(toolName())
                .description(ToolDescription.builder()
                        .general("Reads the documentation of a Stroom document given its UUID: the Markdown on its "
                                 + "Documentation tab, or 'none' if it has none.")
                        .chatOnly(" Use read_document for the document's content (including a Documentation "
                                  + "document's text).")
                        .build())
                .parameters(ObjectSchema.builder()
                        .addStringProperty(UUID_ARG, "The document's UUID.")
                        .required(UUID_ARG)
                        .build())
                .build();
    }

    @Override
    protected ToolResult run(final ToolCall request, final ToolCallContext context) {
        final SessionWorkspace workspace = sessionWorkspace(context);
        final String uuid = stringArg(request, UUID_ARG);
        if (uuid == null) {
            throw new WorkspaceException("Give the document's uuid.");
        }
        final ExplorerNode node = documentAccess.find(uuid).orElse(null);
        if (node == null) {
            return ToolResult.text(DocumentAccess.NO_PERMISSION);
        }
        final DocRef docRef = node.getDocRef();
        documentAccess.logView(context.session(), docRef, "Documentation read by the "
                + ToolName.DOCUMENT_DOCUMENTATION.id() + " tool");
        final Optional<Object> doc = documentAccess.read(docRef);
        if (doc.isEmpty()) {
            return ToolResult.text("Error: " + ReadDocumentTool.describe(docRef) + " couldn't be read.");
        }
        // What the build tools keep hidden in it (an XSLT's mapping, a build's pending changes) is theirs, not the
        // documentation: left out, as read_document leaves it out.
        // A Documentation document's documentation is its own text (otherwise a vendor reference kept beside the feed
        // reads as "none", the agent then reading it with read_document).
        final String documentation = description(doc.get())
                .filter(text -> !text.isBlank())
                .or(() -> DOCUMENTATION_TYPE.equals(docRef.getType())
                        ? field(doc.get(), DOCUMENTATION_FIELD)
                        : Optional.empty())
                .map(DocumentDocumentationTool::withoutKeptBlocks)
                .orElse(null);
        final String elsewhere = documentedBeside(docRef);
        if (documentation == null || documentation.isBlank()) {
            return ToolResult.text(elsewhere.isEmpty()
                    ? "none"
                    : "none on its Documentation tab." + elsewhere);
        }
        if (documentation.length() <= limits(context).getMaxCharsPerRead()) {
            return ToolResult.text(
                    "Documentation of " + ReadDocumentTool.describe(docRef) + ":" + elsewhere + "\n\n"
                    + documentation.strip());
        }
        final WorkspacePath path = ReadDocumentTool.documentPath(docRef, "documentation.md");
        workspace.writeDocument(path, documentation, docRef.getUuid());
        return ToolResult.text(
                "The documentation of " + ReadDocumentTool.describe(docRef) + " is too large to show in full ("
                + size(documentation.length()) + "), so it has been saved to " + path + "." + elsewhere + "\n\n"
                + ReadDocumentTool.previewNote(documentation));
    }

    // A Documentation document of the same name in the same folder is the document's documentation, as the tools
    // write a pipeline's: said, so its own tab (which may hold only what the server keeps) isn't taken for all of it.
    // Otherwise an agent reads an indexing pipeline's tab, holding only the agreed index template, as its documentation
    // lost, and rewrites the Documentation document over and over.
    private String documentedBeside(final DocRef docRef) {
        if (DOCUMENTATION_TYPE.equals(docRef.getType()) || docRef.getName() == null) {
            return "";
        }
        return documentAccess.parent(docRef)
                .map(documentAccess::children)
                .orElse(List.of())
                .stream()
                .map(ExplorerNode::getDocRef)
                .filter(sibling -> DOCUMENTATION_TYPE.equals(sibling.getType())
                                   && docRef.getName().equals(sibling.getName()))
                .findFirst()
                .map(sibling -> " Its documentation is the Documentation document '" + sibling.getName()
                                + "' beside it (uuid " + sibling.getUuid() + "): read it with read_document. This "
                                + "tab holds only what is kept with the " + docRef.getType().toLowerCase(Locale.ROOT)
                                + " itself.")
                .orElse("");
    }

    // The text without the build tools' hidden blocks; as it is when it has none.
    private static String withoutKeptBlocks(final String text) {
        final String without = KeptMapping.withoutBlock(text, null);
        return without.strip().equals(text.strip())
                ? text
                : without;
    }

    /// @param doc A document, as its handler read it.
    /// @return Its `description` field, which its Documentation tab edits, if it has one.
    public static Optional<String> description(final Object doc) {
        return field(doc, DESCRIPTION_FIELD);
    }

    // A text field of a document, as its JSON has it.
    private static Optional<String> field(final Object doc, final String name) {
        try {
            final Map<?, ?> fields = JsonUtil.readValue(JsonUtil.writeValueAsString(doc), Map.class);
            final Object value = fields == null
                    ? null
                    : fields.get(name);
            return value instanceof final String text
                    ? Optional.of(text)
                    : Optional.empty();
        } catch (final RuntimeException e) {
            LOGGER.debug(() -> "Unable to read the " + name + " of " + doc, e);
            return Optional.empty();
        }
    }
}

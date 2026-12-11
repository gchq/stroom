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

import stroom.ai.impl.tools.AbstractBuiltInTool;
import stroom.ai.impl.tools.ToolCall;
import stroom.ai.impl.tools.ToolCallContext;
import stroom.ai.impl.tools.ToolDefinition;
import stroom.ai.impl.tools.ToolPermissions;
import stroom.ai.impl.tools.ToolRefusal;
import stroom.ai.impl.tools.ToolResult;
import stroom.ai.impl.tools.ToolSchema.ObjectSchema;
import stroom.ai.impl.tools.documents.DocumentAccess;
import stroom.ai.impl.tools.generation.ModuleChecks;
import stroom.ai.impl.tools.processing.XsltStages;
import stroom.ai.impl.tools.validation.EventSchema;
import stroom.ai.impl.tools.validation.EventsNamespaces;
import stroom.ai.impl.tools.validation.HeldSchemas;
import stroom.ai.impl.tools.validation.XmlTrees;
import stroom.ai.impl.tools.validation.XmlTrees.NotWellFormedException;
import stroom.ai.impl.tools.validation.XsltChecks;
import stroom.ai.impl.tools.validation.XsltCompileCheck;
import stroom.ai.impl.tools.validation.XsltSafety;
import stroom.ai.shared.AiToolCategory;
import stroom.docref.DocRef;
import stroom.docstore.api.DocFinder;
import stroom.pipeline.shared.XsltDoc;
import stroom.security.shared.DocumentPermission;
import stroom.util.logging.LambdaLogger;
import stroom.util.logging.LambdaLoggerFactory;
import stroom.util.shared.NullSafe;
import stroom.xmlschema.shared.XmlSchemaDoc;

import jakarta.inject.Inject;
import jakarta.inject.Provider;
import org.w3c.dom.Element;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;

/// `check_xslt` - checks an XSLT before it is saved or stepped: well-formed, an xsl:stylesheet with a version, only
/// real stroom: functions, expressions that select nothing for want of the input's namespace, event-logging elements
/// the schema has no place for, schema locations Stroom doesn't hold, imports that aren't XSLT documents, and anything
/// that reads the environment, files or the network. Built on the checks of [XsltChecks] and [XsltSafety].
///
/// Read as the user: the XML schemas and the imported XSLTs are looked for among those the user may view. It
/// compiles the XSLT as Stroom compiles it ([XsltCompileCheck]), so code that would fail every record is caught
/// before it is saved; what it does to records is found by stepping the pipeline.
class CheckXsltTool extends AbstractBuiltInTool {

    private static final LambdaLogger LOGGER = LambdaLoggerFactory.getLogger(CheckXsltTool.class);

    static final String NAME = "check_xslt";
    static final String XSLT_ARG = "xslt";
    static final String SCHEMA_VERSION_ARG = "schema_version";
    static final String INPUT_NAMESPACE_ARG = "input_namespace";
    static final String REPLACES_ARG = "replaces";

    private final HeldSchemas heldSchemas;
    private final Provider<DocFinder> docFinderProvider;
    private final DocumentAccess documentAccess;
    private final XsltCompileCheck compileCheck;
    private final Provider<EventVersions> eventVersionsProvider;

    /// @param heldSchemas           The XML schemas this Stroom holds.
    /// @param docFinderProvider     Finds the XSLTs an XSLT imports, by name.
    /// @param documentAccess        Says which of them the user may view.
    /// @param compileCheck          Compiles an XSLT as Stroom compiles it.
    /// @param eventVersionsProvider The XML schema document chosen for the build, where a version is held in more
    ///                              than one.
    @Inject
    CheckXsltTool(final HeldSchemas heldSchemas,
                  final Provider<DocFinder> docFinderProvider,
                  final DocumentAccess documentAccess,
                  final XsltCompileCheck compileCheck,
                  final Provider<EventVersions> eventVersionsProvider) {
        this.heldSchemas = heldSchemas;
        this.docFinderProvider = docFinderProvider;
        this.documentAccess = documentAccess;
        this.compileCheck = compileCheck;
        this.eventVersionsProvider = eventVersionsProvider;
    }

    @Override
    public boolean asksConsent() {
        // Its calls may ask the user's consent (Consent), so its definition offers shown_id.
        return true;
    }

    @Override
    public ToolDefinition definition() {
        return ToolDefinition.builder()
                .name(NAME)
                .description(BuildPlan.onboardingLabel(NAME)
                             + "Check an XSLT before saving or stepping it: well-formed, an xsl:stylesheet with a "
                             + "version, the stroom namespace declared and only real stroom: functions used (an "
                             + "unknown one comes back with the nearest real name), match and select expressions "
                             + "that would select nothing because the input's namespace is not declared, "
                             + "event-logging elements the schema has no place for (e.g. EventDetail/ServerEvent; "
                             + "not in an XSLT reading Events and writing no Events or Event, e.g. a flattener), "
                             + "an xsi:schemaLocation naming a schema this Stroom doesn't hold (file:///, three "
                             + "slashes, say), and xsl:import / xsl:include targets that exist as XSLT documents in "
                             + "Stroom. Calls that read the environment, files or network (doc(), unparsed-text(), "
                             + "environment-variable() and the like), instructions that read or write a document "
                             + "by URI (xsl:result-document, xsl:evaluate, ...) and imports by URL are refused, as "
                             + "are stroom:http-call(), stroom:fetch-json() and stroom:ask-ai(). stroom:host-name() "
                             + "and stroom:host-address() (DNS lookups) only warn: saving or stepping the XSLT asks "
                             + "the user to agree to them. When all that passes, it is compiled as Stroom compiles "
                             + "it, with Stroom's own functions and its imports, so an undeclared variable or a "
                             + "wrong call is found before stepping. An aggregated feed's source type group (marked "
                             + "<mcp:module kind=\"group\">) has its own names prefixed with its mode; imports (by "
                             + "name, or uuid='…', name='…') must not cycle, import one module twice in the one "
                             + "stylesheet (a group importing the helpers beside the common module, which imports "
                             + "them) or nest more than "
                             + ModuleChecks.MAX_IMPORT_DEPTH + " deep.")
                .parameters(ObjectSchema.builder()
                        .addStringProperty(XSLT_ARG, "Full XSLT document text.")
                        .addStringProperty(SCHEMA_VERSION_ARG, "Event-logging version the output must follow, "
                                                               + "one this Stroom holds. Defaults to the Version the "
                                                               + "XSLT writes on Events, else the newest this Stroom "
                                                               + "holds.")
                        .addStringProperty(INPUT_NAMESPACE_ARG, "The namespace of the XSLT's input when known ('' "
                                                                + "for a source's XML in no namespace, whose own "
                                                                + "records/record elements are then not taken for "
                                                                + "a Data Splitter's records:2).")
                        .addStringProperty(REPLACES_ARG, "The uuid of the saved XSLT this code is to replace: what "
                                                         + "it already calls (the site's own code) is allowed, as "
                                                         + "saving allows it.")
                        .required(XSLT_ARG)
                        .build())
                .build();
    }

    @Override
    public AiToolCategory category() {
        return AiToolCategory.CONTENT;
    }

    @Override
    public ToolPermissions permissions() {
        return ToolPermissions.builder()
                .checksDocuments(DocumentPermission.VIEW)
                .build();
    }

    @Override
    public ToolResult execute(final ToolCall call, final ToolCallContext context) {
        final String xslt = rawArg(call, XSLT_ARG);
        if (NullSafe.isBlankString(xslt)) {
            return JsonResults.refused("Give xslt: the full XSLT document text.");
        }
        final String replaces = stringArg(call, REPLACES_ARG);
        String previous = null;
        if (NullSafe.isNonBlankString(replaces)) {
            previous = documentAccess.read(new DocRef(XsltDoc.TYPE, replaces.strip()), XsltDoc.class)
                    .map(XsltDoc::getData)
                    .orElse(null);
            if (previous == null) {
                return JsonResults.refused("No XSLT you may view has uuid '" + replaces.strip() + "' (replaces).");
            }
        }
        return JsonResults.of(check(xslt, stringArg(call, SCHEMA_VERSION_ARG), rawArg(call, INPUT_NAMESPACE_ARG),
                eventVersionsProvider.get().chosenDocs(context, null), previous));
    }

    /// What check_xslt warns of a DNS lookup: it is not refused, but saving or stepping the XSLT asks the user to
    /// agree to it ([LookupAgreements]).
    ///
    /// @param lookup A DNS lookup the XSLT calls.
    /// @return The warning.
    static String lookupWarning(final XsltSafety.Lookup lookup) {
        return lookup.said() + " calls " + lookup.function() + ", which " + XsltSafety.LOOKUP_EFFECT + ": saving "
               + "the XSLT, or stepping it as draft code, asks the user to agree to it first (unless the XSLT it "
               + "replaces already calls it)";
    }

    /// @param text           An XSLT's text, as sent.
    /// @param schemaVersion  The event-logging version its output must follow, or null.
    /// @param inputNamespace The namespace of its input when known ("" for none), or null.
    /// @return `ok`, `errors` and `warnings`, and for a well-formed XSLT `imports` and `stroom_functions`.
    Map<String, Object> check(final String text, final String schemaVersion, final String inputNamespace) {
        return check(text, schemaVersion, inputNamespace, Map.of());
    }

    /// As [#check(String, String, String)], reading the event-logging schema from the XML schema document the
    /// user chose where this Stroom holds the version in more than one.
    ///
    /// @param text           An XSLT's text, as sent.
    /// @param schemaVersion  The event-logging version its output must follow, or null.
    /// @param inputNamespace The namespace of its input when known ("" for none), or null.
    /// @param chosenDocs     The UUID of the document chosen, by system id ([EventVersions#chosenDocs]).
    /// @return As [#check(String, String, String)] gives it.
    Map<String, Object> check(final String text,
                              final String schemaVersion,
                              final String inputNamespace,
                              final Map<String, String> chosenDocs) {
        return check(text, schemaVersion, inputNamespace, chosenDocs, null);
    }

    /// As [#check(String, String, String, Map)], with what the saved XSLT it replaces already calls (code the site
    /// wrote by hand, say an indexing XSLT's stroom:http-call() for a dense vector field's embeddings) allowed, as
    /// saving allows it ([XsltSafety#keptBy(String, String)]): a warning, not an error, and the XSLT still compiled.
    ///
    /// @param text           An XSLT's text, as sent.
    /// @param schemaVersion  The event-logging version its output must follow, or null.
    /// @param inputNamespace The namespace of its input when known ("" for none), or null.
    /// @param chosenDocs     The UUID of the document chosen, by system id ([EventVersions#chosenDocs]).
    /// @param previous       The text of the saved XSLT it replaces, or null.
    /// @return As [#check(String, String, String)] gives it.
    Map<String, Object> check(final String text,
                              final String schemaVersion,
                              final String inputNamespace,
                              final Map<String, String> chosenDocs,
                              final String previous) {
        final XsltChecks.Unescaped unescaped = XsltChecks.unescaped(text);
        final String xslt = unescaped.text();
        final Element root;
        try {
            root = XmlTrees.parse(xslt);
        } catch (final NotWellFormedException e) {
            final Map<String, Object> result = new LinkedHashMap<>();
            result.put("ok", false);
            result.put("errors", List.of("Not well-formed XML (line " + e.getLine() + "): " + e.getMessage()));
            result.put("warnings", unescaped.warnings());
            return result;
        }
        final List<String> errors = new ArrayList<>();
        final List<String> warnings = new ArrayList<>(unescaped.warnings());
        if (!XmlTrees.isXsl(root, "stylesheet") && !XmlTrees.isXsl(root, "transform")) {
            errors.add("Root element must be xsl:stylesheet");
        }
        if (NullSafe.isEmptyString(XmlTrees.attribute(root, "version"))) {
            errors.add("xsl:stylesheet needs a version attribute (Stroom supports 2.0 and 3.0)");
        }
        final XsltChecks.FunctionProblems functions = XsltChecks.functionProblems(xslt, root);
        errors.addAll(functions.errors());
        final Set<String> kept = XsltSafety.keptBy(xslt, previous);
        XsltSafety.unsafeInXslt(xslt).forEach(unsafe -> {
            if (kept.contains(unsafe.why())) {
                warnings.add(unsafe.why() + " (kept: the XSLT it replaces already calls it)");
            } else {
                errors.add(unsafe.why());
            }
        });
        XsltSafety.lookupsInXslt(xslt).forEach(lookup -> warnings.add(lookupWarning(lookup)));
        errors.addAll(XsltChecks.namespaceProblems(root, inputNamespace, heldSchemas.forks().stream()
                .map(fork -> NullSafe.string(fork.getNamespaceURI()).strip())
                .distinct()
                .toList()));
        if (xslt.contains("schemaLocation")) {
            try {
                errors.addAll(heldSchemas.locationProblems(root));
            } catch (final ToolRefusal e) {
                warnings.add("Schema locations not checked: " + e.getMessage());
            }
        }
        warnings.addAll(XsltChecks.unguardedJson(root));
        eventElementProblems(root, xslt, schemaVersion, chosenDocs, errors, warnings);
        final List<String> imports = imports(root);
        final List<String> missing = imports.stream()
                .filter(href -> !isXsltDocument(href))
                .toList();
        if (!missing.isEmpty()) {
            errors.add("xsl:import/include targets not found as XSLT documents: " + String.join(", ", missing));
        }
        errors.addAll(importNamespaceProblems(xslt, imports));
        // An aggregated feed's source type group: its names prefixed with its mode; and any XSLT's imports don't
        // cycle, import a module twice in one stylesheet (a group importing the helpers beside the common module) or
        // nest too deep.
        errors.addAll(ModuleChecks.groupProblems(xslt));
        if (missing.isEmpty()) {
            errors.addAll(ModuleChecks.importProblems(xslt, null, href -> resolved(href)
                    .map(doc -> new ModuleChecks.Imported(doc.getUuid(), doc.getName(), NullSafe.string(
                            doc.getData())))));
        }
        // Compiled only once the rest passes, so a fault isn't reported twice (e.g. a missing import), and only
        // with imports the user can view.
        if (errors.isEmpty()) {
            compileCheck.compile(xslt).errors().forEach(error -> errors.add("Does not compile: " + error));
        }
        final Map<String, Object> result = new LinkedHashMap<>();
        result.put("ok", errors.isEmpty());
        result.put("errors", errors);
        result.put("warnings", warnings);
        result.put("imports", imports);
        result.put("stroom_functions", new ArrayList<>(functions.calls()));
        return result;
    }

    // The event-logging elements the XSLT writes where the schema has no place for them, as errors; a warning when
    // the schema can't be read. Not for an output ([XsltStages#isOutput]: reading Events, writing no Events or
    // Event): seen in a reference environment, a flattener's data pairs, written in the fork's namespace for the
    // next XSLT, were each refused as no element of the fork.
    private void eventElementProblems(final Element root,
                                      final String xslt,
                                      final String schemaVersion,
                                      final Map<String, String> chosenDocs,
                                      final List<String> errors,
                                      final List<String> warnings) {
        final List<XmlSchemaDoc> forks = heldSchemas.forks();
        if (XsltStages.isOutput(xslt, eventsNamespaces(forks))) {
            return;
        }
        // An environment's fork: checked against the fork's own schema (the document chosen for the build, else the
        // one this Stroom holds for the namespace).
        for (final XmlSchemaDoc fork : forks) {
            final String namespace = NullSafe.string(fork.getNamespaceURI()).strip();
            if (XmlTrees.named(root, namespace, "*").isEmpty()) {
                continue;
            }
            final List<XmlSchemaDoc> inNamespace = forks.stream()
                    .filter(doc -> namespace.equals(NullSafe.string(doc.getNamespaceURI()).strip()))
                    .toList();
            final XmlSchemaDoc doc = inNamespace.stream()
                    .filter(held -> held.getUuid().equals(chosenDocs.get(held.getSystemId().strip())))
                    .findFirst()
                    .orElse(inNamespace.getFirst());
            try {
                errors.addAll(XsltChecks.eventElementProblems(root, heldSchemas.eventSchema(doc)));
            } catch (final ToolRefusal e) {
                warnings.add("Element names of the fork " + namespace + " not checked: " + e.getMessage());
            }
            return;
        }
        final List<Element> written = XmlTrees.named(root, XsltChecks.EVT, "*");
        if (written.isEmpty()) {
            return;
        }
        final Optional<Element> events = written.stream()
                .filter(element -> "Events".equals(element.getLocalName()))
                .findFirst();
        final EventSchema schema;
        try {
            final String version = NullSafe.isNonBlankString(schemaVersion)
                    ? schemaVersion
                    : events.map(element -> XmlTrees.attribute(element, "Version"))
                            .filter(NullSafe::isNonEmptyString)
                            .orElseGet(() -> heldSchemas.translationVersion(null, xslt));
            final String chosen = chosenDocs.get(HeldSchemas.eventLoggingSystemId(version));
            schema = chosen == null
                    ? heldSchemas.eventSchema(version)
                    : heldSchemas.eventSchema(version, chosen);
        } catch (final ToolRefusal e) {
            warnings.add("Event-logging element names not checked: " + e.getMessage());
            return;
        }
        errors.addAll(XsltChecks.eventElementProblems(root, schema));
    }

    // The Events namespaces: event-logging:3's and the forks'.
    private static Set<String> eventsNamespaces(final List<XmlSchemaDoc> forks) {
        final Set<String> namespaces = new LinkedHashSet<>();
        namespaces.add(XsltChecks.EVT);
        forks.stream()
                .map(fork -> NullSafe.string(fork.getNamespaceURI()).strip())
                .filter(namespace -> !namespace.isEmpty())
                .forEach(namespaces::add);
        return namespaces;
    }

    // An import writing Events in another namespace than the XSLT itself: their output mixes namespaces, and the
    // schema filter refuses it. Seen in testing: the agent moved a translation to event-logging:3 and dropped the
    // environment's common import, which writes its fork, to make it validate.
    private List<String> importNamespaceProblems(final String xslt, final List<String> imports) {
        final List<XmlSchemaDoc> forks = heldSchemas.forks();
        if (forks.isEmpty() || imports.isEmpty()) {
            return List.of();
        }
        final Set<String> known = eventsNamespaces(forks);
        final Set<String> eventElements = heldSchemas.eventElementNames();
        final Optional<String> own = EventsNamespaces.writtenBy(xslt, known, eventElements);
        if (own.isEmpty()) {
            return List.of();
        }
        final List<String> problems = new ArrayList<>();
        for (final String href : imports) {
            final Optional<String> theirs = importedXslt(href).flatMap(text -> EventsNamespaces.writtenBy(text,
                    known, eventElements));
            if (theirs.isPresent() && !theirs.get().equals(own.get())) {
                problems.add("The import '" + href + "' writes Events elements in namespace " + theirs.get()
                             + ", but this XSLT writes them in " + own.get() + ": the output would mix the two, and "
                             + "the schema filter refuses it. Write this XSLT in " + theirs.get() + " (as the "
                             + "import does), or ask the user which import writes " + own.get() + ". Don't drop an "
                             + "import the environment requires to get round this.");
            }
        }
        return problems;
    }

    // The text of the XSLT an href names, as Stroom resolves it (by name, else the UUID in it), if the user may view
    // it.
    private Optional<String> importedXslt(final String href) {
        return resolved(href).map(XsltDoc::getData);
    }

    // The XSLT an href names, as Stroom resolves it: the one of that name, else the one whose UUID it holds
    // (`uuid='…', name='…'`, as an aggregated feed's modules import each other); read as the user.
    private Optional<XsltDoc> resolved(final String href) {
        return XsltImports.resolve(docFinderProvider.get(), documentAccess, href);
    }

    // The xsl:import and xsl:include hrefs, in document order.
    private static List<String> imports(final Element root) {
        return XmlTrees.descendantsAndSelf(root).stream()
                .filter(element -> XmlTrees.isXsl(element, "import") || XmlTrees.isXsl(element, "include"))
                .map(element -> XmlTrees.attribute(element, "href"))
                .filter(NullSafe::isNonEmptyString)
                .toList();
    }

    // Whether the XSLT an href names exists and the user may view it: Stroom imports by name, else by the UUID in
    // the href.
    private boolean isXsltDocument(final String href) {
        try {
            final boolean named = NullSafe.list(docFinderProvider.get().findByName(XsltDoc.TYPE, href, false))
                    .stream()
                    .filter(docRef -> href.equals(docRef.getName()))
                    .anyMatch(documentAccess::canView);
            return named || resolved(href).isPresent();
        } catch (final RuntimeException e) {
            LOGGER.debug("Unable to find the XSLT {}", href, e);
            return false;
        }
    }
}

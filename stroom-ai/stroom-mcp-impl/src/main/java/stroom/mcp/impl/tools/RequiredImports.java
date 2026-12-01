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

import stroom.ai.impl.tools.JsonValues;
import stroom.ai.impl.tools.ToolRefusal;
import stroom.ai.impl.tools.ToolSession;
import stroom.ai.impl.tools.ToolText;
import stroom.ai.impl.tools.documents.DocumentAccess;
import stroom.ai.impl.tools.generation.ImportClosure;
import stroom.ai.impl.tools.instructions.AgentInstructions;
import stroom.ai.impl.tools.instructions.InstructionRules;
import stroom.ai.impl.tools.instructions.InstructionRules.RequiredImport;
import stroom.ai.impl.tools.sample.ToolJson;
import stroom.ai.impl.tools.validation.EventSchema;
import stroom.docstore.api.DocFinder;
import stroom.pipeline.shared.XsltDoc;
import stroom.util.logging.LambdaLogger;
import stroom.util.logging.LambdaLoggerFactory;
import stroom.util.logging.LogUtil;
import stroom.util.shared.NullSafe;

import jakarta.inject.Inject;
import jakarta.inject.Provider;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.TreeSet;
import java.util.regex.Pattern;
import java.util.stream.Collectors;

/// The shared XSLTs standing instructions require each stage's XSLTs to import.
class RequiredImports {

    private static final LambdaLogger LOGGER = LambdaLoggerFactory.getLogger(RequiredImports.class);

    /// The stage of an XSLT of each build role.
    static final Map<String, String> ROLE_STAGE = Map.of(
            "Events", InstructionRules.TRANSLATION,
            "Records", InstructionRules.RECORDS,
            "Indexing", InstructionRules.INDEXING,
            "Reference", InstructionRules.REFERENCE,
            "CEF", InstructionRules.CEF);

    private static final Pattern EVENTS = Pattern.compile("<(?:\\w+:)?Events[\\s/>]");
    private static final Pattern TEXT_OUTPUT = Pattern.compile("<xsl:output[^>]*method=\"text\"");
    private static final Pattern ARRAY = Pattern.compile("<(?:\\w+:)?array[\\s/>]");
    private static final Pattern RECORDS = Pattern.compile("<(?:\\w+:)?records[\\s/>]");

    private final AgentInstructions agentInstructions;
    private final Provider<WriteGuard> guardProvider;
    private final Provider<DocFinder> docFinderProvider;
    private final DocumentAccess documentAccess;
    // The build records, for the AGENTS rules the user chose; none in tests that make this themselves.
    private Provider<BuildRecords> recordsProvider;

    /// @param agentInstructions The AGENTS docs, and the imports they require.
    /// @param guardProvider     Finds the build's folder.
    /// @param docFinderProvider Finds a required import by name.
    /// @param documentAccess    Reads it, as the user.
    @Inject
    RequiredImports(final AgentInstructions agentInstructions,
                    final Provider<WriteGuard> guardProvider,
                    final Provider<DocFinder> docFinderProvider,
                    final DocumentAccess documentAccess) {
        this.agentInstructions = agentInstructions;
        this.guardProvider = guardProvider;
        this.docFinderProvider = docFinderProvider;
        this.documentAccess = documentAccess;
    }

    /// Where the user's choices for a build's conflicting AGENTS docs are kept (set by injection; none in tests that
    /// make this themselves).
    ///
    /// @param records The build records.
    @Inject
    void setRecords(final Provider<BuildRecords> records) {
        this.recordsProvider = records;
    }

    /// @param session The session, for the audit log.
    /// @param stage   The stage, e.g. [InstructionRules#TRANSLATION].
    /// @param build   The build, or null.
    /// @param feeds   The feeds the work is for, or none.
    /// @return The imports standing instructions require of this stage's XSLTs, for the build and its feeds;
    /// none when the instructions can't be read.
    List<RequiredImport> requiredFor(final ToolSession session,
                                     final String stage,
                                     final String build,
                                     final List<String> feeds) {
        final List<String> folders = new ArrayList<>();
        if (NullSafe.isNonBlankString(build)) {
            try {
                guardProvider.get().buildFolder(build, false).ifPresent(folder -> folders.add(folder.path()));
            } catch (final RuntimeException e) {
                LOGGER.debug(() -> LogUtil.message("No folder for build {}: {}", build, e.getMessage()));
            }
        }
        try {
            final List<RequiredImport> merged = agentInstructions.importsRequired(session, stage, folders,
                    NullSafe.list(feeds));
            // The imports the user chose for a build of several feeds whose folders' AGENTS docs differ on them
            // (compare_feeds, decided by the user 2026-11-25), in place of the merge.
            return recordsProvider == null || NullSafe.isBlankString(build)
                    ? merged
                    : AgentsConflicts.importsChosen(recordsProvider.get().agentsChoices(build), stage, merged);
        } catch (final RuntimeException e) {
            LOGGER.debug(() -> LogUtil.message("Unable to read the required imports: {}", e.getMessage()), e);
            return List.of();
        }
    }

    /// Each required import, with what it offers: its named templates (called with shared entries where they
    /// write) and template rules (which apply without a call); with functions (a translation, whose xpaths can
    /// call them), its xsl:functions and the functions entry that binds their prefix. A required import may
    /// define functions an agent told only of its templates never calls (e.g. geo:lookup-ip() in GeoIP-V1).
    ///
    /// @param required  The required imports.
    /// @param functions True to say what functions each offers.
    /// @return A note on each.
    List<Map<String, Object>> importNotes(final List<RequiredImport> required, final boolean functions) {
        final List<Map<String, Object>> out = new ArrayList<>();
        for (final RequiredImport r : required) {
            final Map<String, Object> note = new LinkedHashMap<>();
            note.put("import", r.href());
            note.put("required_by", "the AGENTS doc in " + root(r.from()));
            try {
                final Optional<XsltDoc> found = named(r.href());
                if (found.isEmpty()) {
                    note.put("problem", "no XSLT named '" + r.href() + "' in Stroom: the import will fail until it "
                                        + "exists");
                } else {
                    describe(note, NullSafe.string(found.get().getData()), functions);
                }
            } catch (final RuntimeException e) {
                LOGGER.debug(() -> LogUtil.message(
                        "Unable to read the required import {}: {}",
                        r.href(),
                        e.getMessage()),
                        e);
            }
            out.add(note);
        }
        return out;
    }

    /// The required imports an XSLT pulls in but whose named templates it calls none of: the import alone writes
    /// nothing where a template must be called (asked for by the user: `Stream-Meta-V1` imported, and the event's
    /// Meta still written by hand, or not at all). An import of template rules or functions only is left alone. Read
    /// over the stylesheet the XSLT compiles into ([ImportClosure]): a source type group whose feed's common module
    /// imports the library and calls its template calls it too.
    ///
    /// @param required The required imports.
    /// @param closure  The XSLT's import closure.
    /// @param schema   The event-logging schema it writes, to place each template's entry; null for one written
    ///                 to an index, or when not known.
    /// @param keys     True for an indexing XSLT, whose templates write a document's keys.
    /// @return A warning for each, naming the shared entries to add.
    List<String> uncalled(final List<RequiredImport> required,
                          final ImportClosure closure,
                          final EventSchema schema,
                          final boolean keys) {
        final List<String> out = new ArrayList<>();
        final Set<String> called = closure.called();
        for (final RequiredImport r : required) {
            final Optional<ImportClosure.Document> found = closure.reached(r.href());
            if (found.isEmpty()) {
                // Not pulled in at all: refused when saved (refuseWithout), the generator adds it.
                continue;
            }
            final Set<String> offered = found.get().templates();
            if (!offered.isEmpty() && offered.stream().noneMatch(called::contains)) {
                final List<String> entries = placed(r.href(), found.get().text(), schema, keys).stream()
                        .map(Placed::said)
                        .toList();
                out.add(ToolText.repr(r.href()) + " is imported (the AGENTS doc in " + root(r.from())
                        + " requires it), but none of its named templates " + ToolText.list(new TreeSet<>(offered))
                        + " is called: add " + String.join(" or ", entries) + " to the mapping's (or plan's) shared "
                        + "entries where it writes, unless the user says this XSLT needs none of them.");
            }
        }
        return out;
    }

    /// The named templates of the imports standing instructions require of a stage, as calls a draft makes (asked
    /// for by the user, 2026-12-01: a draft pre-filled the shared calls the stage's pipelines make, never those of a
    /// required import, so the save was then warned of an import none of whose templates is called). Only a
    /// template writing one element, at the shallowest place outside EventDetail the schema has for it (no other as
    /// shallow), and needing no parameter, is a call; any other is a note naming the entry to add.
    ///
    /// @param session The session, for the audit log.
    /// @param stage   The stage, [InstructionRules#TRANSLATION].
    /// @param build   The build, or null.
    /// @param schema  The event-logging schema the draft writes.
    /// @param notes   The entries left to the agent, added to.
    /// @return The calls.
    List<SiblingSharedCalls.Call> draftCalls(final ToolSession session,
                                             final String stage,
                                             final String build,
                                             final EventSchema schema,
                                             final List<String> notes) {
        final List<SiblingSharedCalls.Call> calls = new ArrayList<>();
        for (final RequiredImport r : requiredFor(session, stage, build, List.of())) {
            final Optional<XsltDoc> doc = named(r.href());
            if (doc.isEmpty()) {
                continue;
            }
            for (final Placed placed : placed(r.href(), NullSafe.string(doc.get().getData()), schema, false)) {
                final String by = "the AGENTS doc in " + root(r.from());
                if (placed.at() != null && placed.required().isEmpty()) {
                    calls.add(new SiblingSharedCalls.Call(r.href(), placed.template(), List.of(placed.at()),
                            Map.of(), List.of(), by));
                } else {
                    notes.add(ToolText.repr(r.href()) + " is required by " + by + ": its template "
                              + placed.template() + " writes " + ToolText.list(placed.writes()) + ". Add "
                              + placed.said() + " to the mapping's shared entries, unless the user says this one "
                              + "needs none of them.");
                }
            }
        }
        return calls;
    }

    /// An XSLT of a stage whose standing instructions require shared imports, without them, is refused (asked for
    /// by the user): generated ones get them from the generator; one written by hand must add them. An import
    /// reached through another document the XSLT imports counts ([ImportClosure]): a source type group imports
    /// only its feed's common module, which imports the site's libraries, and importing one again in the group is a
    /// double import Saxon refuses.
    ///
    /// @param session The session, for the audit log.
    /// @param code    The XSLT.
    /// @param build   Its build.
    /// @param role    Its role, or null to tell it from the code ([#xsltRole(String)]).
    /// @throws ToolRefusal if it lacks one.
    void refuseWithout(final ToolSession session, final String code, final String build, final String role) {
        final String stage = ROLE_STAGE.get(NullSafe.nonBlankStringElse(role, NullSafe.string(xsltRole(code))));
        if (stage == null) {
            return;
        }
        final List<RequiredImport> required = requiredFor(session, stage, build, List.of());
        if (required.isEmpty()) {
            return;
        }
        final ImportClosure closure = closure(code, Map.of());
        final List<RequiredImport> missing = required.stream()
                .filter(r -> !closure.reaches(r.href()))
                .toList();
        if (missing.isEmpty()) {
            return;
        }
        final Set<String> from = new TreeSet<>();
        missing.forEach(r -> from.add(root(r.from())));
        throw new ToolRefusal("Standing instructions require every " + stage + " XSLT to import "
                              + missing.stream().map(r -> ToolText.repr(r.href()))
                                      .collect(Collectors.joining(", "))
                              + " (the AGENTS doc in " + String.join(", ", from) + "): add "
                              + missing.stream().map(r -> "<xsl:import href=\"" + r.href() + "\"/>")
                                      .collect(Collectors.joining(" "))
                              + " first in the stylesheet (or import a module that imports it), or build it from a "
                              + "mapping (build_translation_xslt adds them)");
    }

    /// @param code    An XSLT.
    /// @param unsaved The code of modules not saved yet, by the href that imports them.
    /// @return Every document it pulls in, found as Stroom's resolver finds them, as the user.
    ImportClosure closure(final String code, final Map<String, String> unsaved) {
        return ImportClosure.of(code, XsltImports.resolver(docFinderProvider.get(), documentAccess, unsaved));
    }

    /// @param hrefs   What a stylesheet not generated yet will import.
    /// @param unsaved The code of modules not saved yet, by the href that imports them.
    /// @return Every document it will pull in.
    ImportClosure closureOf(final List<String> hrefs, final Map<String, String> unsaved) {
        return ImportClosure.ofHrefs(hrefs, XsltImports.resolver(docFinderProvider.get(), documentAccess, unsaved));
    }

    /// The build subfolder an XSLT belongs in, from what it writes: Events (a translation), reference data, CEF
    /// lines or Kafka records, or documents for an index.
    ///
    /// @param code An XSLT.
    /// @return Its role, or null when it can't be told (the build's top).
    static String xsltRole(final String code) {
        final String text = NullSafe.string(code);
        if (EVENTS.matcher(text).find()) {
            return "Events";
        }
        if (text.contains("<referenceData") || text.contains("reference-data:2")) {
            return "Reference";
        }
        if (text.contains("kafka-records") || TEXT_OUTPUT.matcher(text).find()) {
            return "CEF";
        }
        final boolean records = RECORDS.matcher(text).find();
        if (ARRAY.matcher(text).find() || (records && text.contains("event-logging:"))) {
            // Documents for an index, from Events.
            return "Indexing";
        }
        if (records) {
            // Records from a source's own: written as a Records stream.
            return "Records";
        }
        return null;
    }

    private void describe(final Map<String, Object> note, final String data, final boolean functions) {
        final Map<String, Object> described = SharedXslt.describe(data);
        final Map<String, Object> named = new LinkedHashMap<>();
        if (described.get("templates") instanceof final Map<?, ?> templates) {
            templates.forEach((name, about) -> named.put(String.valueOf(name), about instanceof final Map<?, ?> map
                    ? map.get("writes")
                    : null));
        }
        note.put("named_templates", named);
        note.put("template_rules", described.get("template_rules") instanceof final List<?> rules
                ? rules.size()
                : 0);
        if (functions && described.get("functions") instanceof final Map<?, ?> offered && !offered.isEmpty()) {
            final Map<String, Object> shown = new LinkedHashMap<>();
            final Map<List<String>, Boolean> entries = new LinkedHashMap<>();
            offered.forEach((name, about) -> {
                final Map<?, ?> function = about instanceof final Map<?, ?> map
                        ? map
                        : Map.of();
                final Map<String, Object> kept = new LinkedHashMap<>();
                for (final String key : List.of("params", "returns")) {
                    if (function.containsKey(key)) {
                        kept.put(key, function.get(key));
                    }
                }
                shown.put(String.valueOf(name), kept);
                if (JsonValues.truthy(function.get("prefix")) && JsonValues.truthy(function.get("namespace"))) {
                    entries.put(List.of(String.valueOf(function.get("prefix")),
                            String.valueOf(function.get("namespace"))), true);
                }
            });
            note.put("functions", shown);
            final List<Map<String, Object>> bound = new ArrayList<>();
            entries.keySet().forEach(entry -> {
                final Map<String, Object> binding = new LinkedHashMap<>();
                binding.put("href", note.get("import"));
                binding.put("prefix", entry.get(0));
                binding.put("namespace", entry.get(1));
                bound.add(binding);
            });
            note.put("functions_entries", bound);
        }
    }

    // The XSLT an href names, as Stroom's resolver finds it (by name, else by the UUID in it), the user may view.
    Optional<XsltDoc> named(final String href) {
        return XsltImports.resolve(docFinderProvider.get(), documentAccess, href);
    }

    // Each named template of a required import, with the shared entry that calls it: placed where the one element
    // it writes goes ([#placeOf]), else its at left for the agent.
    private static List<Placed> placed(final String href,
                                       final String text,
                                       final EventSchema schema,
                                       final boolean keys) {
        final List<Placed> out = new ArrayList<>();
        if (!(SharedXslt.describe(text).get("templates") instanceof final Map<?, ?> templates)) {
            return out;
        }
        templates.forEach((name, about) -> {
            final Map<?, ?> details = about instanceof final Map<?, ?> map
                    ? map
                    : Map.of();
            final List<String> writes = JsonValues.listOrEmpty(details.get("writes")).stream()
                    .map(String::valueOf)
                    .toList();
            final List<String> required = new ArrayList<>();
            if (details.get("params") instanceof final Map<?, ?> params) {
                params.forEach((param, kind) -> {
                    if ("required".equals(kind)) {
                        required.add(String.valueOf(param));
                    }
                });
            }
            out.add(new Placed(href, String.valueOf(name), writes, placeOf(writes, schema, keys), required));
        });
        return out;
    }

    // Where a template writing one element goes: an indexing template's key as it is; an Event's element at the
    // shallowest path the schema has for it outside EventDetail (Meta, EventSource/Device), where no other is as
    // shallow (Meta is an object's too, deeper down). Null when not one.
    private static String placeOf(final List<String> writes, final EventSchema schema, final boolean keys) {
        if (writes.size() != 1) {
            return null;
        }
        if (keys) {
            return writes.getFirst();
        }
        if (schema == null) {
            return null;
        }
        final List<String> outside = schema.pathsNamed(writes.getFirst()).stream()
                .map(path -> path.startsWith("Event/")
                        ? path.substring("Event/".length())
                        : path)
                .filter(path -> !path.equals("EventDetail") && !path.startsWith("EventDetail/"))
                .toList();
        final int shallowest = outside.stream().mapToInt(RequiredImports::depth).min().orElse(0);
        final List<String> found = outside.stream().filter(path -> depth(path) == shallowest).toList();
        return found.size() == 1
                ? found.getFirst()
                : null;
    }

    private static int depth(final String path) {
        return path.split("/", -1).length;
    }

    // The folder of an AGENTS doc, the top of the tree as "(root)".
    private static String root(final String from) {
        return NullSafe.isBlankString(from) || "/".equals(from.strip())
                ? "(root)"
                : from;
    }


    // --------------------------------------------------------------------------------


    // A required import's named template, and the shared entry calling it (at null where it can't be placed).
    private record Placed(String href, String template, List<String> writes, String at, List<String> required) {

        // The entry, as JSON in a sentence: {"href": ..., "template": ..., "at": ...}, its at said where unknown and
        // its required parameters as with_params.
        private String said() {
            final Map<String, Object> entry = new LinkedHashMap<>();
            entry.put("href", href);
            entry.put("template", template);
            entry.put("at", at != null
                    ? at
                    : writes.size() == 1
                            ? "<the path of " + writes.getFirst() + " below Event>"
                            : "<the element it writes, below Event>");
            if (!required.isEmpty()) {
                final Map<String, Object> params = new LinkedHashMap<>();
                required.forEach(param -> params.put(param, "<this source's value>"));
                entry.put("with_params", params);
            }
            return ToolJson.dumps(entry);
        }
    }
}

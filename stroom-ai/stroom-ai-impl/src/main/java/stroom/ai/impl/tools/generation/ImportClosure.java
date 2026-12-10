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

package stroom.ai.impl.tools.generation;

import stroom.ai.impl.tools.validation.XmlTrees;
import stroom.ai.impl.tools.validation.XsltVersionHistory;
import stroom.util.shared.NullSafe;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Deque;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.function.Function;

/// Every document an XSLT pulls in, through its `xsl:import`s and `xsl:include`s and theirs, breadth-first to
/// [ModuleChecks#MAX_IMPORT_DEPTH], each found as Stroom's resolver finds it (by name, else by the UUID in the href)
/// and kept once by its UUID: the one stylesheet they compile into. What the checks of shared XSLTs read in place of
/// the XSLT's own text: a source type group imports only its feed's common module, which imports the site's
/// libraries and calls their templates; a hand-written XSLT may reach a library through another.
///
/// Named templates are global to the stylesheet, so a template defined anywhere in it can be called from anywhere
/// in it.
public final class ImportClosure {

    private static final String XSL = XmlTrees.XSL;

    private final Function<String, Optional<ModuleChecks.Imported>> resolve;
    private final Map<String, Optional<ModuleChecks.Imported>> resolved = new HashMap<>();
    private final Map<String, Document> documents = new LinkedHashMap<>();
    private final List<String> unresolved = new ArrayList<>();
    private final List<String> rootCalls = new ArrayList<>();
    // The calls made in each document's named templates, by template name (every definition's), and in its rules.
    private final Map<String, Set<String>> callsIn = new HashMap<>();
    private final List<String> ruleCalls = new ArrayList<>();

    private ImportClosure(final Function<String, Optional<ModuleChecks.Imported>> resolve) {
        this.resolve = resolve;
    }

    /// @param xslt    An XSLT's text.
    /// @param resolve Finds the document an href names, as Stroom's resolver does.
    /// @return The documents it pulls in.
    public static ImportClosure of(final String xslt,
                                   final Function<String, Optional<ModuleChecks.Imported>> resolve) {
        final ImportClosure closure = new ImportClosure(resolve);
        final String text = NullSafe.string(xslt);
        parse(text).ifPresent(root -> closure.rootCalls.addAll(calls(root)));
        closure.walk(ModuleChecks.hrefs(text));
        return closure;
    }

    /// The documents a stylesheet not written yet would pull in: one importing these hrefs (a generated XSLT's,
    /// worked out before it is generated).
    ///
    /// @param hrefs   What it will import, in order.
    /// @param resolve Finds the document an href names, as Stroom's resolver does.
    /// @return The documents it pulls in; it calls nothing itself.
    public static ImportClosure ofHrefs(final List<String> hrefs,
                                        final Function<String, Optional<ModuleChecks.Imported>> resolve) {
        final ImportClosure closure = new ImportClosure(resolve);
        closure.walk(NullSafe.list(hrefs));
        return closure;
    }

    /// A resolver over texts already read (an import's text by its href, as written where it is imported): each
    /// href its own document.
    ///
    /// @param texts Each document's text, by href.
    /// @return Finds a document among them by its href.
    public static Function<String, Optional<ModuleChecks.Imported>> byHref(final Map<String, String> texts) {
        final Map<String, String> known = NullSafe.map(texts);
        return href -> known.get(href) == null
                ? Optional.empty()
                : Optional.of(new ModuleChecks.Imported(href, href, known.get(href)));
    }

    /// @return The documents pulled in, breadth-first (direct imports first), each once.
    public List<Document> documents() {
        return List.copyOf(documents.values());
    }

    /// @return The hrefs that named no document (or one that couldn't be read), in the order met.
    public List<String> unresolved() {
        return List.copyOf(unresolved);
    }

    /// @param href An href, as any XSLT might import it (by name or by doc ref).
    /// @return The document of the closure it names: the same document by UUID, however each names it; else, for an
    /// href that names nothing, one imported by that very href.
    public Optional<Document> reached(final String href) {
        if (href == null) {
            return Optional.empty();
        }
        final Optional<ModuleChecks.Imported> found = lookUp(href);
        if (found.isPresent()) {
            return Optional.ofNullable(documents.get(found.get().uuid()));
        }
        return documents.values().stream()
                .filter(document -> href.equals(document.href()))
                .findFirst();
    }

    /// @param href An href, as any XSLT might import it.
    /// @return True if the stylesheet pulls that document in, directly or through another; for an href that names
    /// no document, true if the stylesheet imports that very href (which then fails as it does).
    public boolean reaches(final String href) {
        return reached(href).isPresent()
               || (href != null && lookUp(href).isEmpty() && unresolved.contains(href));
    }

    /// @param template A named template's name.
    /// @return The first document (breadth-first) that defines it.
    public Optional<Document> definer(final String template) {
        return documents.values().stream()
                .filter(document -> document.templates().contains(template))
                .findFirst();
    }

    /// @return The named templates the stylesheet runs: those its own text calls, those the template rules of the
    /// documents it pulls in call, and those each of these calls in turn (a group calling its common module's
    /// part, which calls a site library's template).
    public Set<String> called() {
        final Set<String> out = new LinkedHashSet<>();
        final Deque<String> queue = new ArrayDeque<>(rootCalls);
        queue.addAll(ruleCalls);
        while (!queue.isEmpty()) {
            final String name = queue.removeFirst();
            if (out.add(name)) {
                queue.addAll(callsIn.getOrDefault(name, Set.of()));
            }
        }
        return out;
    }

    /// @return The named templates the documents pulled in define.
    public Set<String> templates() {
        final Set<String> out = new LinkedHashSet<>();
        documents.values().forEach(document -> out.addAll(document.templates()));
        return out;
    }

    private void walk(final List<String> hrefs) {
        // Each href with the href of the direct import it was reached through, and its depth.
        final Deque<List<Object>> queue = new ArrayDeque<>();
        hrefs.forEach(href -> queue.addLast(List.of(href, href, 1)));
        while (!queue.isEmpty()) {
            final List<Object> next = queue.removeFirst();
            final String href = (String) next.get(0);
            final String via = (String) next.get(1);
            final int depth = (Integer) next.get(2);
            final Optional<ModuleChecks.Imported> found = lookUp(href);
            if (found.isEmpty()) {
                if (!unresolved.contains(href)) {
                    unresolved.add(href);
                }
                continue;
            }
            final ModuleChecks.Imported imported = found.get();
            if (documents.containsKey(imported.uuid())) {
                continue;
            }
            final String text = NullSafe.string(imported.text());
            final Set<String> defined = new LinkedHashSet<>();
            parse(text).ifPresent(root -> {
                for (final XmlElement template : root.childElements(XSL, "template")) {
                    final String name = template.get("name");
                    if (NullSafe.isNonBlankString(name)) {
                        defined.add(name);
                        callsIn.computeIfAbsent(name, key -> new LinkedHashSet<>()).addAll(calls(template));
                    } else {
                        ruleCalls.addAll(calls(template));
                    }
                }
            });
            documents.put(imported.uuid(), new Document(href, imported.uuid(), imported.name(), text, via, depth,
                    Set.copyOf(defined)));
            if (depth < ModuleChecks.MAX_IMPORT_DEPTH) {
                ModuleChecks.hrefs(text).forEach(inner -> queue.addLast(List.of(inner, via, depth + 1)));
            }
        }
    }

    private Optional<ModuleChecks.Imported> lookUp(final String href) {
        return resolved.computeIfAbsent(href, key -> {
            try {
                return resolve.apply(key);
            } catch (final RuntimeException e) {
                return Optional.empty();
            }
        });
    }

    private static List<String> calls(final XmlElement element) {
        return element.iterElements(XSL, "call-template").stream()
                .map(call -> call.get("name"))
                .filter(NullSafe::isNonBlankString)
                .toList();
    }

    private static Optional<XmlElement> parse(final String text) {
        if (NullSafe.isBlankString(text)) {
            return Optional.empty();
        }
        try {
            return Optional.of(XmlParser.parse(XsltVersionHistory.strip(text)));
        } catch (final XmlParser.XmlParseException e) {
            // Unreadable: its imports are still followed (read from its text), its templates aren't known.
            return Optional.empty();
        }
    }


    // --------------------------------------------------------------------------------


    /// A document the stylesheet pulls in.
    ///
    /// @param href      The href it was first reached by, as written where it is imported.
    /// @param uuid      Its UUID.
    /// @param name      Its name.
    /// @param text      Its code.
    /// @param via       The href of the stylesheet's own import it was reached through (its own href, imported
    ///                  directly).
    /// @param depth     1 for a direct import, 2 for one that imports, and so on.
    /// @param templates The named templates it defines.
    public record Document(String href, String uuid, String name, String text, String via, int depth,
                           Set<String> templates) {

    }
}

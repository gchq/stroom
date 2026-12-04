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

import stroom.ai.impl.tools.ToolText;
import stroom.ai.impl.tools.generation.ImportClosure;
import stroom.ai.impl.tools.generation.ModuleChecks;
import stroom.ai.impl.tools.validation.EventsNamespaces;
import stroom.ai.impl.tools.validation.XmlTrees;

import org.w3c.dom.Attr;
import org.w3c.dom.Element;
import org.w3c.dom.Node;

import java.util.ArrayList;
import java.util.Collections;
import java.util.HashSet;
import java.util.IdentityHashMap;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.TreeSet;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/// Shared XSLTs: documents a pipeline's XSLT pulls in with `xsl:import` or `xsl:include`, and what it uses them
/// for.
///
/// An environment often keeps common steps in one XSLT that every translation (or indexing) XSLT imports, e.g. a
/// named template writing EventSource/Device from stroom:meta() attributes, or Event/Meta with the stream's GUID.
/// New XSLTs should call the same templates where their siblings do, for maintainability, and must then not write
/// those elements themselves: a second EventSource/Device fails schema validation, a second JSON key is a
/// duplicate field.
///
/// Read here from the XSLT text: each named template a shared document defines and the elements (or JSON keys) it
/// writes at its top level, and each call to one of them in a calling XSLT, with the elements it sits inside. The
/// call's place is the path of the element it writes, below Event (EventSource/Device, Meta) or below the
/// document's map for an indexing XSLT (a key such as guid).
final class SharedXslt {

    static final String XSL = XmlTrees.XSL;
    static final String EVT = "event-logging:3";
    static final String FN = "http://www.w3.org/2005/xpath-functions";
    static final String RECORDS = "records:2";
    /// The key of a function's look-ups through Stroom ([#functionsOf]).
    static final String STROOM_CALLS = "stroom_calls";

    private static final Set<String> FLOW = Set.of("if", "choose", "when", "otherwise", "for-each",
            "for-each-group", "variable", "sequence", "where-populated");
    private static final Pattern META = Pattern.compile("stroom:meta\\(\\s*'([^']+)'\\s*\\)");
    // Stroom's XSLT function namespace.
    private static final String STROOM_NAMESPACE = "stroom";
    // A call of one of Stroom's look-up functions, by any prefix.
    private static final Pattern STROOM_CALL = Pattern.compile(
            "(?<![\\w.-])([A-Za-z_][\\w.-]*):(lookup|bitmap-lookup|http-call)\\s*\\(");

    private SharedXslt() {
    }

    /// @param xslt An XSLT's text.
    /// @return The hrefs it imports or includes (Stroom resolves each to the XSLT document of that name).
    static List<String> importsOf(final String xslt) {
        return XmlTrees.tryParse(xslt).map(SharedXslt::importsOf).orElse(List.of());
    }

    private static List<String> importsOf(final Element root) {
        final List<String> hrefs = new ArrayList<>();
        for (final Element element : XmlTrees.descendantsAndSelf(root)) {
            if ((XmlTrees.is(element, XSL, "import") || XmlTrees.is(element, XSL, "include"))
                && nonEmpty(XmlTrees.attribute(element, "href"))) {
                hrefs.add(element.getAttribute("href"));
            }
        }
        return hrefs;
    }

    /// What a shared XSLT does, read from its text: each named template with the elements (or JSON keys) it writes
    /// at its top level and in full, the stream meta it reads (stroom:meta) and its parameters (required="yes" or
    /// optional); and the template rules it supplies (match, mode), which apply without a call.
    ///
    /// @param xslt A shared XSLT's text.
    /// @return What it does, or `{unreadable: true}` if it doesn't parse.
    static Map<String, Object> describe(final String xslt) {
        final Optional<Element> parsed = XmlTrees.tryParse(xslt);
        if (parsed.isEmpty()) {
            return new LinkedHashMap<>(Map.of("unreadable", true));
        }
        final Element root = parsed.get();
        final Map<String, Object> templates = new LinkedHashMap<>();
        final List<Map<String, Object>> rules = new ArrayList<>();
        for (final Element template : XmlTrees.named(root, XSL, "template")) {
            final List<String> meta = metaRead(template);
            final String name = XmlTrees.attribute(template, "name");
            if (nonEmpty(name)) {
                // Without required="yes", a parameter the call doesn't pass is its default (empty if none given).
                final Map<String, Object> params = new LinkedHashMap<>();
                for (final Element param : XmlTrees.children(template)) {
                    if (XmlTrees.is(param, XSL, "param")) {
                        params.put(XmlTrees.attribute(param, "name"),
                                "yes".equals(XmlTrees.attribute(param, "required"))
                                ? "required"
                                : "optional");
                    }
                }
                final Map<String, Object> about = new LinkedHashMap<>();
                about.put("writes", written(template));
                about.put("paths", paths(template, List.of()));
                if (!meta.isEmpty()) {
                    about.put("reads_meta", meta);
                }
                if (!params.isEmpty()) {
                    about.put("params", params);
                }
                templates.put(name, about);
            } else {
                final Map<String, Object> rule = new LinkedHashMap<>();
                rule.put("match", XmlTrees.attribute(template, "match"));
                if (nonEmpty(XmlTrees.attribute(template, "mode"))) {
                    rule.put("mode", template.getAttribute("mode"));
                }
                final List<String> writes = paths(template, List.of());
                rule.put("writes", writes.subList(0, Math.min(10, writes.size())));
                if (!meta.isEmpty()) {
                    rule.put("reads_meta", meta);
                }
                rules.add(rule);
            }
        }
        final Map<String, Object> result = new LinkedHashMap<>();
        result.put("templates", templates);
        if (!rules.isEmpty()) {
            result.put("template_rules", rules);
        }
        final Map<String, Map<String, Object>> functions = functionsOf(root);
        if (!functions.isEmpty()) {
            result.put("functions", functions);
        }
        final List<String> imports = importsOf(root);
        if (!imports.isEmpty()) {
            result.put("imports", imports);
        }
        return result;
    }

    /// The xsl:functions a stylesheet defines: name -> its prefix's namespace, parameters and return type, for a
    /// mapping's functions entry (href, prefix, namespace) and the calls that pass the right arguments.
    ///
    /// @param root A stylesheet's root, or null.
    /// @return Its functions by name.
    static Map<String, Map<String, Object>> functionsOf(final Element root) {
        final Map<String, Map<String, Object>> functions = new LinkedHashMap<>();
        if (root == null) {
            return functions;
        }
        final Map<String, Element> bodies = new LinkedHashMap<>();
        for (final Element function : XmlTrees.named(root, XSL, "function")) {
            final String name = Objects.requireNonNullElse(XmlTrees.attribute(function, "name"), "");
            final String prefix = name.contains(":")
                    ? name.substring(0, name.indexOf(':'))
                    : null;
            final List<String> params = new ArrayList<>();
            for (final Element param : XmlTrees.children(function)) {
                if (XmlTrees.is(param, XSL, "param")) {
                    final String as = XmlTrees.attribute(param, "as");
                    params.add(nonEmpty(as)
                            ? XmlTrees.attribute(param, "name") + " as " + as
                            : XmlTrees.attribute(param, "name"));
                }
            }
            final Map<String, Object> about = new LinkedHashMap<>();
            about.put("prefix", prefix);
            about.put("namespace", prefix == null
                    ? function.lookupNamespaceURI(null)
                    : function.lookupNamespaceURI(prefix));
            about.put("params", params);
            if (nonEmpty(XmlTrees.attribute(function, "as"))) {
                about.put("returns", function.getAttribute("as"));
            }
            functions.put(name, about);
            bodies.put(name, function);
        }
        // What each looks up through Stroom, itself or through another of these functions it calls.
        final Map<String, Set<String>> stroom = new LinkedHashMap<>();
        bodies.forEach((name, body) -> stroom.put(name, stroomCalls(body)));
        boolean grew = true;
        while (grew) {
            grew = false;
            for (final Map.Entry<String, Element> body : bodies.entrySet()) {
                for (final String other : bodies.keySet()) {
                    if (!other.equals(body.getKey()) && calls(body.getValue(), other)
                        && stroom.get(body.getKey()).addAll(stroom.get(other))) {
                        grew = true;
                    }
                }
            }
        }
        stroom.forEach((name, called) -> {
            if (!called.isEmpty()) {
                functions.get(name).put(STROOM_CALLS, List.copyOf(called));
            }
        });
        return functions;
    }

    /// A function's look-ups through Stroom, as [#functionsOf] gives them, in words for a listing of what an XSLT
    /// looks up: `ref:lookup (in 'COMMON'), which calls stroom:http-call`.
    ///
    /// @param function The function's name, as called.
    /// @param href     The XSLT that defines it.
    /// @param about    What [#functionsOf] (or [#functionCalls]) says of it.
    /// @return It in words; empty where it looks nothing up through Stroom.
    static Optional<String> lookupThrough(final String function, final String href, final Map<?, ?> about) {
        final List<String> called = about == null || !(about.get(STROOM_CALLS) instanceof final List<?> list)
                ? List.of()
                : list.stream().map(String::valueOf).toList();
        if (called.isEmpty()) {
            return Optional.empty();
        }
        return Optional.of(function + " (in '" + href + "'), which calls " + String.join(", ", called));
    }

    // The Stroom look-up functions an element's expressions call (stroom:lookup, stroom:bitmap-lookup,
    // stroom:http-call), by any prefix bound to Stroom's namespace, each as stroom:<name>.
    private static Set<String> stroomCalls(final Element body) {
        final Set<String> called = new TreeSet<>();
        for (final Element element : XmlTrees.descendantsAndSelf(body)) {
            for (final Attr attribute : XmlTrees.attributes(element)) {
                final Matcher matcher = STROOM_CALL.matcher(attribute.getValue());
                while (matcher.find()) {
                    if (STROOM_NAMESPACE.equals(element.lookupNamespaceURI(matcher.group(1)))) {
                        called.add("stroom:" + matcher.group(2));
                    }
                }
            }
        }
        return called;
    }

    // True where an element's expressions call a function of that name.
    private static boolean calls(final Element body, final String function) {
        final Pattern call = Pattern.compile("(?<![\\w:.-])" + Pattern.quote(function) + "\\s*\\(");
        for (final Element element : XmlTrees.descendantsAndSelf(body)) {
            for (final Attr attribute : XmlTrees.attributes(element)) {
                if (call.matcher(attribute.getValue()).find()) {
                    return true;
                }
            }
        }
        return false;
    }

    /// @param xslt      A calling XSLT's text.
    /// @param functions The shared functions, by name.
    /// @return Each shared function it calls: how often, and one call as written (its select or test).
    static List<Map<String, Object>> functionCalls(final String xslt,
                                                   final Map<String, Map<String, Object>> functions) {
        final Optional<Element> parsed = XmlTrees.tryParse(xslt);
        if (parsed.isEmpty()) {
            return List.of();
        }
        final Map<String, Map<String, Object>> own = functionsOf(parsed.get());
        final List<Map<String, Object>> calls = new ArrayList<>();
        functions.forEach((name, about) -> {
            final Pattern call = Pattern.compile(Pattern.quote(name) + "\\s*\\(");
            final List<String> where = new ArrayList<>();
            for (final Element element : XmlTrees.descendantsAndSelf(parsed.get())) {
                for (final String value : XmlTrees.attributes(element).stream().map(Attr::getValue).toList()) {
                    if (call.matcher(value).find()) {
                        where.add(value);
                    }
                }
            }
            if (!where.isEmpty()) {
                final Map<String, Object> entry = new LinkedHashMap<>();
                entry.put("function", name);
                entry.putAll(about);
                entry.put("calls", where.size());
                entry.put("example", shorten(where.getFirst(), 200));
                if (own.containsKey(name)) {
                    entry.put("own_copy", "the calling XSLT defines its own, which wins over the import");
                }
                calls.add(entry);
            }
        });
        return calls;
    }

    /// @param xslt A shared XSLT's text.
    /// @return The named templates it defines, each with the elements (or JSON keys) it writes at its top level.
    static Map<String, List<String>> templatesOf(final String xslt) {
        final Map<String, List<String>> templates = new LinkedHashMap<>();
        XmlTrees.tryParse(xslt).ifPresent(root -> {
            for (final Element template : XmlTrees.named(root, XSL, "template")) {
                if (nonEmpty(XmlTrees.attribute(template, "name"))) {
                    templates.put(template.getAttribute("name"), written(template));
                }
            }
        });
        return templates;
    }

    /// The JSON values a shared indexing template writes.
    ///
    /// @param xslt     A shared XSLT's text.
    /// @param template A named template in it.
    /// @return Each dotted key path it writes, with the element writing it (string, number, boolean); none if the
    /// XSLT doesn't parse or has no such template.
    static Map<String, String> jsonValues(final String xslt, final String template) {
        final Map<String, String> out = new LinkedHashMap<>();
        XmlTrees.tryParse(xslt).flatMap(root -> XmlTrees.descendantsAndSelf(root).stream()
                        .filter(element -> XmlTrees.is(element, XSL, "template")
                                           && Objects.equals(XmlTrees.attribute(element, "name"), template))
                        .findFirst())
                .ifPresent(found -> jsonValues(found, List.of(), out));
        return out;
    }

    private static void jsonValues(final Element element, final List<String> prefix, final Map<String, String> out) {
        for (final Element child : XmlTrees.children(element)) {
            final String namespace = child.getNamespaceURI();
            final String key = XmlTrees.attribute(child, "key");
            if (XSL.equals(namespace) && FLOW.contains(child.getLocalName())) {
                jsonValues(child, prefix, out);
            } else if (FN.equals(namespace) && ("map".equals(child.getLocalName())
                                                || "array".equals(child.getLocalName()))) {
                final List<String> deeper = new ArrayList<>(prefix);
                if (nonEmpty(key)) {
                    deeper.add(key);
                }
                jsonValues(child, deeper, out);
            } else if (FN.equals(namespace) && nonEmpty(key)) {
                final List<String> path = new ArrayList<>(prefix);
                path.add(key);
                out.put(String.join(".", path), child.getLocalName());
            }
        }
    }

    /// As [#callsOf(String, Map, Set)], no fork of the event-logging schema held.
    ///
    /// @param xslt      A calling XSLT's text.
    /// @param templates The shared named templates, each with what it writes.
    /// @return Each call in the XSLT to one of them: `{template, within, writes, at, with_params}`.
    static List<Map<String, Object>> callsOf(final String xslt, final Map<String, List<String>> templates) {
        return callsOf(xslt, templates, Set.of());
    }

    /// @param xslt             A calling XSLT's text.
    /// @param templates        The shared named templates, each with what it writes.
    /// @param eventsNamespaces The Events namespaces this Stroom holds (its forks'), beside those the XSLT itself
    ///                         names ([EventsNamespaces#eventsNamespacesOf]): an element in one, by whatever prefix,
    ///                         is an Event's.
    /// @return Each call in the XSLT to one of them: `{template, within, writes, at, with_params}`.
    static List<Map<String, Object>> callsOf(final String xslt,
                                             final Map<String, List<String>> templates,
                                             final Set<String> eventsNamespaces) {
        return XmlTrees.tryParse(xslt)
                .map(root -> callsIn(root, templates, eventsNamespaces))
                .orElse(List.of());
    }

    // Each call to one of the templates below an element of a parsed XSLT (its root, or one named template).
    private static List<Map<String, Object>> callsIn(final Element scope,
                                                     final Map<String, List<String>> templates,
                                                     final Set<String> eventsNamespaces) {
        final Set<String> namespaces = new HashSet<>(eventsNamespaces);
        namespaces.addAll(EventsNamespaces.eventsNamespacesOf(scope.getOwnerDocument().getDocumentElement()));
        final List<Map<String, Object>> calls = new ArrayList<>();
        for (final Element call : XmlTrees.named(scope, XSL, "call-template")) {
            final String name = XmlTrees.attribute(call, "name");
            if (name == null || !templates.containsKey(name)) {
                continue;
            }
            final List<String> within = within(call, Collections.newSetFromMap(new IdentityHashMap<>()),
                    namespaces);
            final List<String> writes = templates.get(name);
            final Map<String, Object> passed = new LinkedHashMap<>();
            for (final Element withParam : XmlTrees.children(call)) {
                if (XmlTrees.is(withParam, XSL, "with-param") && nonEmpty(XmlTrees.attribute(withParam, "name"))) {
                    final String select = XmlTrees.attribute(withParam, "select");
                    passed.put(withParam.getAttribute("name"), nonEmpty(select)
                            ? select
                            : XmlTrees.text(withParam));
                }
            }
            final Map<String, Object> entry = new LinkedHashMap<>();
            entry.put("template", name);
            entry.put("within", String.join("/", within));
            entry.put("writes", writes);
            entry.put("at", writes.stream()
                    .map(written -> join(within, written))
                    .toList());
            if (!passed.isEmpty()) {
                entry.put("with_params", passed);
            }
            calls.add(entry);
        }
        return calls;
    }

    /// How an XSLT uses the shared documents it imports. One entry per call, and one per import whose templates it
    /// does not call by name (template rules or xsl:apply-imports).
    ///
    /// @param xslt   A calling XSLT's text.
    /// @param shared Each href of the documents it pulls in (its imports, and theirs), with the shared XSLT's text
    ///               (null when it could not be read).
    /// @return How it uses each.
    static List<Map<String, Object>> usage(final String xslt, final Map<String, String> shared) {
        return usage(xslt, shared, Set.of());
    }

    /// As [#usage(String, Map)], the calls placed in Events of the namespaces this Stroom holds too.
    ///
    /// @param xslt             A calling XSLT's text.
    /// @param shared           Each href of the documents it pulls in, with the shared XSLT's text (null when it
    ///                         could not be read).
    /// @param eventsNamespaces The Events namespaces this Stroom holds (its forks').
    /// @return How it uses each.
    static List<Map<String, Object>> usage(final String xslt,
                                           final Map<String, String> shared,
                                           final Set<String> eventsNamespaces) {
        return usage(xslt, ImportClosure.of(xslt, ImportClosure.byHref(shared)), eventsNamespaces);
    }

    /// How an XSLT uses the shared documents of the stylesheet it compiles into ([ImportClosure]): each call of a
    /// template any of them defines, with the document defining it (as imported where it is); and the calls those
    /// templates make in turn, placed where the outer call puts them (a source type group calls its feed's common
    /// module's part, which calls a site library's template: the library's call, at the part's place). One entry
    /// per call, and one per direct import none of whose documents' templates or functions it calls (template rules
    /// or xsl:apply-imports).
    ///
    /// @param xslt             A calling XSLT's text.
    /// @param closure          What it pulls in.
    /// @param eventsNamespaces The Events namespaces this Stroom holds (its forks').
    /// @return How it uses each.
    static List<Map<String, Object>> usage(final String xslt,
                                           final ImportClosure closure,
                                           final Set<String> eventsNamespaces) {
        final List<Map<String, Object>> uses = new ArrayList<>();
        // Each template once, from the first document defining it, and that document's root and details.
        final Map<String, List<String>> templates = new LinkedHashMap<>();
        final Map<String, ImportClosure.Document> definers = new LinkedHashMap<>();
        final Map<String, Element> roots = new LinkedHashMap<>();
        for (final ImportClosure.Document document : closure.documents()) {
            XmlTrees.tryParse(document.text()).ifPresent(root -> roots.put(document.uuid(), root));
            templatesOf(document.text()).forEach((name, writes) -> {
                if (!templates.containsKey(name)) {
                    templates.put(name, writes);
                    definers.put(name, document);
                }
            });
        }
        final Set<String> used = new HashSet<>();
        for (final Map<String, Object> call : callsOf(xslt, templates, eventsNamespaces)) {
            nested(call, List.of(), templates, definers, roots, eventsNamespaces, new HashSet<>(), uses, used);
        }
        for (final ImportClosure.Document document : closure.documents()) {
            final List<Map<String, Object>> functions = functionCalls(xslt,
                    functionsOf(roots.get(document.uuid())));
            for (final Map<String, Object> function : functions) {
                final Map<String, Object> entry = new LinkedHashMap<>();
                entry.put("href", document.href());
                entry.put("template", null);
                entry.putAll(function);
                uses.add(entry);
                used.add(document.via());
            }
        }
        final Set<String> direct = new LinkedHashSet<>(importsOf(xslt));
        for (final String href : direct) {
            if (used.contains(href)) {
                continue;
            }
            final boolean found = closure.documents().stream().anyMatch(document -> href.equals(document.via()));
            final Map<String, Object> entry = new LinkedHashMap<>();
            entry.put("href", href);
            entry.put("template", null);
            entry.put("note", !found
                    ? "not found as an XSLT document"
                    : "imported, but none of its named templates or functions is called: it supplies template "
                      + "rules or xsl:apply-imports");
            uses.add(entry);
        }
        return uses;
    }

    // One call's entry, with the document defining its template; then the calls that template makes of the others,
    // each placed below where this call writes.
    private static void nested(final Map<String, Object> call,
                               final List<String> outer,
                               final Map<String, List<String>> templates,
                               final Map<String, ImportClosure.Document> definers,
                               final Map<String, Element> roots,
                               final Set<String> eventsNamespaces,
                               final Set<String> stack,
                               final List<Map<String, Object>> uses,
                               final Set<String> used) {
        final String name = String.valueOf(call.get("template"));
        final ImportClosure.Document document = definers.get(name);
        final List<String> within = new ArrayList<>(outer);
        within.addAll(ToolText.split(Objects.toString(call.get("within"), ""), "/"));
        within.removeIf(String::isEmpty);
        final List<String> writes = templates.get(name);
        final Map<String, Object> entry = new LinkedHashMap<>();
        entry.put("href", document.href());
        entry.putAll(call);
        entry.put("within", String.join("/", within));
        entry.put("at", writes.stream().map(written -> join(within, written)).toList());
        if (describe(document.text()).get("templates") instanceof final Map<?, ?> details
            && details.get(name) instanceof final Map<?, ?> about) {
            about.forEach((key, value) -> {
                if (!"writes".equals(key)) {
                    entry.put(String.valueOf(key), value);
                }
            });
        }
        uses.add(entry);
        used.add(document.via());
        final Element root = roots.get(document.uuid());
        if (root == null || !stack.add(name) || stack.size() > ModuleChecks.MAX_IMPORT_DEPTH) {
            return;
        }
        // Inside its own template: where it writes, the calls it makes sit.
        XmlTrees.named(root, XSL, "template").stream()
                .filter(template -> name.equals(XmlTrees.attribute(template, "name")))
                .findFirst()
                .ifPresent(template -> {
                    for (final Map<String, Object> inner : callsIn(template, templates, eventsNamespaces)) {
                        nested(inner, within, templates, definers, roots, eventsNamespaces, stack, uses, used);
                    }
                });
        stack.remove(name);
    }

    // The names of the elements an XSLT fragment writes at its top level: event-logging elements by name, JSON
    // (xpath-functions) values by key; looking through xsl:if, xsl:choose and the like, not into xsl:attribute.
    private static List<String> written(final Element element) {
        final Set<String> names = new LinkedHashSet<>();
        for (final Element child : XmlTrees.children(element)) {
            final String namespace = child.getNamespaceURI();
            if (XSL.equals(namespace)) {
                if (FLOW.contains(child.getLocalName())) {
                    names.addAll(written(child));
                } else if ("element".equals(child.getLocalName())) {
                    names.add(localPart(child.getAttribute("name")));
                }
            } else if (FN.equals(namespace) && nonEmpty(XmlTrees.attribute(child, "key"))) {
                names.add(child.getAttribute("key"));
            } else if (RECORDS.equals(namespace) && "data".equals(child.getLocalName())
                       && nonEmpty(XmlTrees.attribute(child, "name"))) {
                names.add(child.getAttribute("name"));
            } else if (!FN.equals(namespace)) {
                names.add(child.getLocalName());
            }
        }
        names.remove("");
        return List.copyOf(names);
    }

    // Every element path (or JSON key path) an XSLT fragment writes, e.g. Device/HostName, Device/IPAddress.
    private static List<String> paths(final Element element, final List<String> prefix) {
        final Set<String> paths = new LinkedHashSet<>();
        for (final Element child : XmlTrees.children(element)) {
            final String namespace = child.getNamespaceURI();
            if (XSL.equals(namespace)) {
                if (FLOW.contains(child.getLocalName())) {
                    paths.addAll(paths(child, prefix));
                } else if ("element".equals(child.getLocalName())) {
                    final List<String> here = with(prefix, localPart(child.getAttribute("name")));
                    paths.addAll(orSelf(paths(child, here), here));
                }
                continue;
            }
            if (FN.equals(namespace)) {
                final String name = XmlTrees.attribute(child, "key");
                if ("map".equals(child.getLocalName()) || "array".equals(child.getLocalName())) {
                    final List<String> here = nonEmpty(name)
                            ? with(prefix, name)
                            : prefix;
                    final List<String> below = paths(child, here);
                    if (!below.isEmpty()) {
                        paths.addAll(below);
                    } else if (nonEmpty(name)) {
                        paths.add(String.join("/", here));
                    }
                } else if (nonEmpty(name)) {
                    paths.add(String.join("/", with(prefix, name)));
                }
                continue;
            }
            if (RECORDS.equals(namespace) && "data".equals(child.getLocalName())
                && nonEmpty(XmlTrees.attribute(child, "name"))) {
                paths.add(child.getAttribute("name"));
                continue;
            }
            final List<String> here = with(prefix, child.getLocalName());
            paths.addAll(orSelf(paths(child, here), here));
        }
        return List.copyOf(paths);
    }

    // The literal elements (or JSON keys) a call sits inside, outermost first, below Event or the document map.
    // A call in a template of its own (a mode, or a named template) continues from where that template is applied:
    // seen live, shared templates called in a networkSource mode applied inside Network/Connect/Source.
    private static List<String> within(final Element call, final Set<Element> seen, final Set<String> namespaces) {
        final List<String> path = new ArrayList<>();
        Node node = call.getParentNode();
        while (node instanceof final Element element) {
            if (XmlTrees.is(element, XSL, "template")) {
                final Element caller = caller(element, seen, namespaces);
                if (caller != null) {
                    final Set<Element> seenHere = Collections.newSetFromMap(new IdentityHashMap<>());
                    seenHere.addAll(seen);
                    seenHere.add(element);
                    final List<String> outer = new ArrayList<>(within(caller, seenHere, namespaces));
                    outer.addAll(path.reversed());
                    return outer;
                }
                break;
            }
            if (isEventsElement(element, namespaces)) {
                if ("Event".equals(element.getLocalName()) || "Events".equals(element.getLocalName())) {
                    break;
                }
                path.add(element.getLocalName());
            } else if (FN.equals(element.getNamespaceURI()) && nonEmpty(XmlTrees.attribute(element, "key"))) {
                path.add(element.getAttribute("key"));
            }
            node = element.getParentNode();
        }
        return path.reversed();
    }

    // Where a part's template is run from: the first apply-templates of its mode, or call of its name, that is
    // inside an element (the record's own templates, with no element around the call, don't count).
    private static Element caller(final Element template, final Set<Element> seen, final Set<String> namespaces) {
        if (seen.contains(template)) {
            return null;
        }
        final Element root = template.getOwnerDocument().getDocumentElement();
        final List<Element> found;
        final String name = XmlTrees.attribute(template, "name");
        final String mode = XmlTrees.attribute(template, "mode");
        if (nonEmpty(name)) {
            found = XmlTrees.named(root, XSL, "call-template").stream()
                    .filter(candidate -> name.equals(candidate.getAttribute("name")))
                    .toList();
        } else if (nonEmpty(mode) && !"#default".equals(mode)) {
            found = XmlTrees.named(root, XSL, "apply-templates").stream()
                    .filter(candidate -> mode.equals(candidate.getAttribute("mode")))
                    .toList();
        } else {
            return null;
        }
        for (final Element candidate : found) {
            Node node = candidate.getParentNode();
            while (node instanceof final Element element && !XmlTrees.is(element, XSL, "template")) {
                if (isEventsElement(element, namespaces) || FN.equals(element.getNamespaceURI())) {
                    return candidate;
                }
                node = element.getParentNode();
            }
        }
        return null;
    }

    // An element written in an Events namespace: event-logging:3, an environment's fork's (held, or named by the
    // XSLT itself).
    private static boolean isEventsElement(final Element element, final Set<String> namespaces) {
        final String namespace = element.getNamespaceURI();
        return namespace != null && namespaces.contains(namespace);
    }

    // The stream meta a template reads, by its stroom:meta() calls.
    private static List<String> metaRead(final Element template) {
        final List<String> texts = new ArrayList<>();
        for (final Element element : XmlTrees.descendantsAndSelf(template)) {
            texts.addAll(XmlTrees.attributes(element).stream().map(Attr::getValue).toList());
        }
        texts.add(template.getTextContent());
        final Set<String> names = new TreeSet<>();
        for (final String text : texts) {
            final Matcher matcher = META.matcher(Objects.requireNonNullElse(text, ""));
            while (matcher.find()) {
                names.add(matcher.group(1));
            }
        }
        return List.copyOf(names);
    }

    private static List<String> with(final List<String> prefix, final String name) {
        final List<String> path = new ArrayList<>(prefix);
        path.add(name);
        return path;
    }

    private static List<String> orSelf(final List<String> below, final List<String> here) {
        return below.isEmpty()
                ? List.of(String.join("/", here))
                : below;
    }

    private static String join(final List<String> within, final String name) {
        final List<String> path = new ArrayList<>(within);
        path.add(name);
        return String.join("/", path);
    }

    private static String localPart(final String name) {
        final String value = Objects.requireNonNullElse(name, "");
        return value.substring(value.lastIndexOf(':') + 1);
    }

    private static boolean nonEmpty(final String value) {
        return value != null && !value.isEmpty();
    }

    private static String shorten(final String value, final int max) {
        return value.length() > max
                ? value.substring(0, max)
                : value;
    }
}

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

package stroom.ai.impl.tools.sample;

import java.util.ArrayList;
import java.util.Collections;
import java.util.IdentityHashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.function.Predicate;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/// The one reader of the paths the tools name XML fields by, for a record's own XML and XML held in a field alike
/// (decided by the user 2026-12-01: one path evaluator for conditions and values, held or not), as the generated
/// XPath selects them:
///
/// * steps by local name (`Data`, `*:Data`, `e:Data` alike) or `*`, separated by `/`, or `//` for any depth below;
/// * predicates on an attribute's value (`Data[@Name='TargetUserName']`, either quote) or a position (`Data[2]`),
///   one or more a step;
/// * an attribute (`@Name`, `@*:Name`) as the last step: in a record, `@Name` one in no namespace and `@*:Name` one
///   of that local name in any, as XPath reads them; in a held value, any of that local name (the generated XPath
///   reads held XML by local name);
/// * `.` for the node itself.
///
/// A record's path starts at its children (the record's own step left out); a held value's path starts at its
/// document, so its first step is the root's (`EventData/Data`), or each fragment's where the value is fragments
/// with no single root. Anything else (a function, a union, a predicate on text) is not a path read here.
public final class XmlPaths {

    private static final Pattern NAME = Pattern.compile("(?:(?:[\\w.-]+|\\*):)?(?<local>[\\w.-]+|\\*)");
    private static final Pattern PREDICATE = Pattern.compile("\\[\\s*(?:@(?<prefix>(?:[\\w.-]+|\\*):)?(?<attr>[\\w.-]+)"
                                                             + "\\s*=\\s*(?<q>['\"])(?<value>.*?)\\k<q>"
                                                             + "|(?<position>[1-9]\\d*))\\s*]");

    private XmlPaths() {
        // Static only.
    }

    /// @param path A path.
    /// @return Its steps, each with the separator before it (`/` or `//`, none before the first unless the path
    /// starts with one), split outside predicates and quotes; null when it isn't a path read here.
    public static List<Step> steps(final String path) {
        if (path == null) {
            return null;
        }
        final List<Step> out = new ArrayList<>();
        int at = 0;
        while (at < path.length()) {
            boolean anywhere = false;
            if (path.startsWith("//", at)) {
                anywhere = true;
                at += 2;
            } else if (path.charAt(at) == '/') {
                at++;
            }
            final int end = stepEnd(path, at);
            final Step step = Step.of(path.substring(at, end), anywhere);
            if (step == null) {
                return null;
            }
            out.add(step);
            at = end;
        }
        return out;
    }

    // Where a step ends: the next slash outside brackets and quotes, or the path's end.
    private static int stepEnd(final String path, final int from) {
        int depth = 0;
        char quote = 0;
        for (int i = from; i < path.length(); i++) {
            final char c = path.charAt(i);
            if (quote != 0) {
                if (c == quote) {
                    quote = 0;
                }
            } else if (c == '\'' || c == '"') {
                quote = c;
            } else if (c == '[') {
                depth++;
            } else if (c == ']') {
                depth--;
            } else if (c == '/' && depth == 0) {
                return i;
            }
        }
        return path.length();
    }

    /// The nodes a path selects in a record, its steps from the record's children.
    ///
    /// @param record  An XML record.
    /// @param path    The path.
    /// @param inScope Whether an element an unprefixed name step selects is in the namespace the step reads (an XSLT's
    ///                xpath-default-namespace); `*:name` and `*` steps select any.
    /// @return The nodes in document order (each an element, or an attribute's value as text); null when the path
    /// isn't one read here.
    public static List<Object> select(final XmlTree.Element record,
                                      final String path,
                                      final Predicate<XmlTree.Element> inScope) {
        final List<Step> steps = steps(path);
        return steps == null
                ? null
                : run(record, record.elements(), steps, inScope, false);
    }

    /// The nodes a path selects in a held value's document, its first step the root's (each fragment's, for
    /// fragments with no single root), every step by local name.
    ///
    /// @param tops The document's top elements: its root, or its fragments.
    /// @param path The path.
    /// @return The nodes in document order (each an element, or an attribute's value as text); null when the path
    /// isn't one read here.
    public static List<Object> selectInDocument(final List<XmlTree.Element> tops, final String path) {
        final List<Step> steps = steps(path);
        return steps == null
                ? null
                : run(null, tops, steps, element -> true, true);
    }

    /// @param nodes Nodes a path selected.
    /// @return Their string values: an element's text and its descendants', in document order, as XPath's string()
    /// gives it; an attribute's value.
    public static List<String> values(final List<Object> nodes) {
        final List<String> out = new ArrayList<>();
        for (final Object node : nodes) {
            out.add(node instanceof final XmlTree.Element element
                    ? stringValue(element)
                    : (String) node);
        }
        return out;
    }

    /// @param element An element.
    /// @return Its string value: its text and its descendants', in document order (comments and processing
    /// instructions left out).
    public static String stringValue(final XmlTree.Element element) {
        return String.join("", element.itertext());
    }

    // The steps run from the context (a record, or null for a held value's document), whose first step selects among
    // the tops.
    private static List<Object> run(final XmlTree.Element context,
                                    final List<XmlTree.Element> tops,
                                    final List<Step> steps,
                                    final Predicate<XmlTree.Element> inScope,
                                    final boolean byLocalName) {
        // Null: still at the context (the record, or the document), the first step's candidates the tops.
        List<XmlTree.Element> nodes = null;
        for (int i = 0; i < steps.size(); i++) {
            final Step step = steps.get(i);
            if (step.attribute()) {
                if (i != steps.size() - 1) {
                    return null;
                }
                return attributes(owners(context, tops, nodes, step.anywhere()), step, byLocalName);
            }
            if (step.self()) {
                if (nodes == null && context != null) {
                    nodes = List.of(context);
                }
                continue;
            }
            nodes = matching(candidates(tops, nodes, step.anywhere()), step, inScope, byLocalName);
        }
        final List<Object> out = new ArrayList<>();
        if (nodes == null) {
            if (context != null) {
                out.add(context);
            }
            return out;
        }
        out.addAll(nodes);
        return out;
    }

    // The elements a step tests, each with the element it is a child of: the tops (or every element of them, for
    // //), else the nodes' children (or every element below them).
    private static List<XmlTree.Element> candidates(final List<XmlTree.Element> tops,
                                                    final List<XmlTree.Element> nodes,
                                                    final boolean anywhere) {
        if (nodes == null) {
            if (!anywhere) {
                return tops;
            }
            final List<XmlTree.Element> all = new ArrayList<>();
            tops.forEach(top -> all.addAll(top.iter()));
            return all;
        }
        final Set<XmlTree.Element> seen = Collections.newSetFromMap(new IdentityHashMap<>());
        final List<XmlTree.Element> out = new ArrayList<>();
        for (final XmlTree.Element node : nodes) {
            final List<XmlTree.Element> all = node.iter();
            final List<XmlTree.Element> below = anywhere
                    ? all.subList(1, all.size())
                    : node.elements();
            below.stream().filter(seen::add).forEach(out::add);
        }
        return out;
    }

    // The candidates the step's name and predicates select, a position counted among those of one parent.
    private static List<XmlTree.Element> matching(final List<XmlTree.Element> candidates,
                                                  final Step step,
                                                  final Predicate<XmlTree.Element> inScope,
                                                  final boolean byLocalName) {
        final List<XmlTree.Element> named = candidates.stream()
                .filter(element -> step.anyName() || element.localName().equals(step.name()))
                .filter(element -> step.anyNamespace() || inScope.test(element))
                .toList();
        List<XmlTree.Element> kept = named;
        for (final Test test : step.tests()) {
            if (test.position() > 0) {
                final Map<XmlTree.Element, Integer> counts = new IdentityHashMap<>();
                final List<XmlTree.Element> at = new ArrayList<>();
                for (final XmlTree.Element element : kept) {
                    final int n = counts.merge(element.parent() == null
                            ? element
                            : element.parent(), 1, Integer::sum);
                    if (n == test.position()) {
                        at.add(element);
                    }
                }
                kept = at;
            } else {
                kept = kept.stream().filter(element -> test.value().equals(attribute(element, test.attribute(),
                        byLocalName || test.anyNamespace()))).toList();
            }
        }
        return kept;
    }

    // The elements whose attributes an attribute step reads.
    private static List<XmlTree.Element> owners(final XmlTree.Element context,
                                                final List<XmlTree.Element> tops,
                                                final List<XmlTree.Element> nodes,
                                                final boolean anywhere) {
        if (nodes != null) {
            return anywhere
                    ? candidatesAndSelves(nodes)
                    : nodes;
        }
        if (context == null) {
            return anywhere
                    ? candidates(tops, null, true)
                    : List.of();
        }
        return anywhere
                ? context.iter()
                : List.of(context);
    }

    private static List<XmlTree.Element> candidatesAndSelves(final List<XmlTree.Element> nodes) {
        final Set<XmlTree.Element> seen = Collections.newSetFromMap(new IdentityHashMap<>());
        final List<XmlTree.Element> out = new ArrayList<>();
        nodes.forEach(node -> node.iter().stream().filter(seen::add).forEach(out::add));
        return out;
    }

    private static List<Object> attributes(final List<XmlTree.Element> owners,
                                           final Step step,
                                           final boolean byLocalName) {
        final List<Object> out = new ArrayList<>();
        for (final XmlTree.Attribute attribute : owners.stream().flatMap(owner -> owner.attributes.stream()).toList()) {
            if ((step.anyName() || attribute.localName().equals(step.name()))
                && (byLocalName || step.anyNamespace() || attribute.namespace() == null)) {
                out.add(attribute.value());
            }
        }
        return out;
    }

    /// @param element     An element.
    /// @param name        An attribute's local name.
    /// @param anyNamespace Whether one in any namespace counts, else only one in none.
    /// @return The value of its first attribute of that local name; null for none.
    public static String attribute(final XmlTree.Element element, final String name, final boolean anyNamespace) {
        for (final XmlTree.Attribute attribute : element.attributes) {
            if (attribute.localName().equals(name) && (anyNamespace || attribute.namespace() == null)) {
                return attribute.value();
            }
        }
        return null;
    }

    /// @param element An element.
    /// @return Its attributes by the step that reads each, in document order: `@name` for one in no namespace,
    /// `@*:name` for one in a namespace (the first of a step given twice).
    public static Map<String, String> attributeSteps(final XmlTree.Element element) {
        final Map<String, String> out = new LinkedHashMap<>();
        element.attributes.forEach(attribute -> out.putIfAbsent(attribute.namespace() == null
                ? "@" + attribute.localName()
                : "@*:" + attribute.localName(), attribute.value()));
        return out;
    }


    // --------------------------------------------------------------------------------


    /// One step of a path.
    ///
    /// @param anywhere     Whether `//` comes before it (any depth below).
    /// @param attribute    Whether it selects an attribute.
    /// @param self         Whether it is `.`.
    /// @param name         The local name it selects, or `*`.
    /// @param anyNamespace Whether it selects its name in any namespace (`*:name`, `*`, `@*:name`).
    /// @param tests        Its predicates.
    public record Step(boolean anywhere, boolean attribute, boolean self, String name, boolean anyNamespace,
                       List<Test> tests) {

        private static Step of(final String text, final boolean anywhere) {
            if (".".equals(text)) {
                return new Step(anywhere, false, true, ".", true, List.of());
            }
            if (text.startsWith("@")) {
                final Matcher m = NAME.matcher(text.substring(1));
                return m.matches()
                        ? new Step(anywhere, true, false, m.group("local"), text.contains(":"), List.of())
                        : null;
            }
            final int bracket = text.indexOf('[');
            final String head = bracket < 0
                    ? text
                    : text.substring(0, bracket);
            final Matcher m = NAME.matcher(head);
            if (!m.matches()) {
                return null;
            }
            final List<Test> tests = new ArrayList<>();
            int at = bracket < 0
                    ? text.length()
                    : bracket;
            while (at < text.length()) {
                final Matcher p = PREDICATE.matcher(text);
                p.region(at, text.length());
                if (!p.lookingAt()) {
                    return null;
                }
                tests.add(p.group("position") != null
                        ? new Test(null, null, Integer.parseInt(p.group("position")), false)
                        : new Test(p.group("attr"), p.group("value"), 0, p.group("prefix") != null));
                at = p.end();
            }
            final String local = m.group("local");
            return new Step(anywhere, false, false, local, "*".equals(local) || head.contains(":"), List.copyOf(tests));
        }

        /// @return Whether it selects any name (`*`).
        public boolean anyName() {
            return "*".equals(name);
        }
    }


    /// A step's predicate: an attribute's value, or a position.
    ///
    /// @param attribute    The attribute's local name, or null for a position.
    /// @param value        The value it must have.
    /// @param position     The position (from 1), or 0 for an attribute's value.
    /// @param anyNamespace Whether the attribute is read in any namespace (`@*:name`), else in none.
    public record Test(String attribute, String value, int position, boolean anyNamespace) {

    }
}

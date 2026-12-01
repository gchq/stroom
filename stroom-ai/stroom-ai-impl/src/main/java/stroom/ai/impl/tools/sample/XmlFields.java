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

import stroom.ai.impl.tools.ToolText;

import java.util.ArrayList;
import java.util.Collection;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;

/// The one flattener of XML into fields (decided by the user 2026-12-01), for a record's own XML (standalone), XML
/// held in a field (xml_fields) and the profiler alike: the same paths, a held value's with its field before them.
///
/// * One path a node: `System/Computer`, `System/TimeCreated/@SystemTime`; a held value's from its root, its field
///   first (`EventData/EventData/Data`), a record's from below the record (its own step left out). `//` is only
///   reader syntax ([XmlPaths]), never a field.
/// * Siblings of one name are told apart by whichever attribute does, found by shape ([#layout]): their paths keyed
///   by its value (`EventData/Data[@Name='TargetUserName']`), the attribute itself not a field of its own. Siblings
///   no attribute tells apart share their path, each value kept ([ToolJson.Repeated]), as JSON's repeated keys are.
/// * Attributes by local name, never `{namespace}name`: `Op/@kind` for one in no namespace, `Op/@*:kind` for one in a
///   namespace, as the generated XPath reads them.
/// * An element's value: a leaf's text as Stroom's XML parser keeps it (its leading and trailing spaces too; a blank
///   leaf an empty value, or no field where its attributes are what it holds); an element of mixed content (text
///   beside its child elements) its whole string value, as XPath's string() gives it; an element holding only
///   elements is no field.
public final class XmlFields {

    // The most held values kept parsed.
    private static final int CACHED = 2_048;
    private static final Map<String, Optional<Held>> PARSED = new ConcurrentHashMap<>();
    // The root a held value of fragments (no single root) is read in, as XPath's parse-xml-fragment() reads them.
    private static final String FRAGMENTS_START = "<mcp-fragments>";
    private static final String FRAGMENTS_END = "</mcp-fragments>";

    private XmlFields() {
        // Static only.
    }

    /// @param records XML records.
    /// @return Each record's fields ([#flat]), the attributes telling siblings apart found over them all.
    public static List<Map<String, Object>> flats(final List<XmlTree.Element> records) {
        final Layout layout = layout(records.stream().map(XmlTree.Element::elements).toList());
        final List<Map<String, Object>> out = new ArrayList<>();
        records.forEach(record -> out.add(flat(record, layout)));
        return out;
    }

    /// @param record An XML record.
    /// @param layout The attributes telling siblings apart ([#layout]).
    /// @return Its fields by path, from below the record: its attributes (`@id`), then each node below it, a
    /// repeated path's values a [ToolJson.Repeated].
    public static Map<String, Object> flat(final XmlTree.Element record, final Layout layout) {
        final Map<String, Object> out = new LinkedHashMap<>();
        XmlPaths.attributeSteps(record).forEach((step, value) -> SampleProfiler.putRepeated(out, step, value));
        siblings("", "", record.elements(), layout, Objects.requireNonNullElse(record.namespace(), ""), out);
        return out;
    }

    /// @param field  The field holding the XML.
    /// @param held   Its value, parsed ([#held(Object)]).
    /// @param layout The attributes telling siblings apart, found over the field's values ([#layout]).
    /// @return Its fields by path: `<field>/<root>/...` (each fragment's, for fragments with no single root).
    public static Map<String, Object> heldFlat(final String field, final Held held, final Layout layout) {
        final Map<String, Object> out = new LinkedHashMap<>();
        siblings(field, "", held.tops(), layout, null, out);
        return out;
    }

    /// The attributes that tell siblings of one name apart, by shape alone (decided by the user 2026-12-01, the tests
    /// of a name/value list's names, [NameValueLists]): of the siblings of one name and path, where some parent has
    /// two or more,
    ///
    /// * every one has the attribute, its value unique within each parent;
    /// * its values are words or identifiers (most hold a letter and are longer than a code), not numbers;
    /// * across the sample its values recur: some value is found under two parents (where there are two or more);
    /// * the siblings hold something besides it (text, another attribute or elements), so keying them loses nothing.
    ///
    /// Where several attributes pass, the one of the fewest distinct values does, else the first.
    ///
    /// @param tops Each record's (or held value's) top elements: the record's children, or the held value's root or
    ///             fragments.
    /// @return The layout.
    public static Layout layout(final Collection<List<XmlTree.Element>> tops) {
        final Map<String, Group> groups = new LinkedHashMap<>();
        for (final List<XmlTree.Element> top : tops) {
            survey("", top, groups);
        }
        final Map<String, String> keys = new LinkedHashMap<>();
        groups.forEach((path, group) -> {
            final String key = group.key();
            if (key != null) {
                keys.put(path, key);
            }
        });
        return new Layout(keys);
    }

    /// @param values A field's values.
    /// @return The layout of the XML they hold ([#layout]), those that hold none skipped.
    public static Layout heldLayout(final Collection<?> values) {
        final List<List<XmlTree.Element>> tops = new ArrayList<>();
        for (final Object value : values) {
            held(value).ifPresent(held -> tops.add(held.tops()));
        }
        return layout(tops);
    }

    /// XML held in a field, read as the generated XSLT's `mcp:parse-xml` reads it: a whole document, else fragments
    /// with no single root (`<A>1</A><B>2</B>`, as XPath's parse-xml-fragment() reads them); text that isn't XML
    /// gives nothing.
    ///
    /// @param value The field's value.
    /// @return Its XML, or empty.
    public static Optional<Held> held(final Object value) {
        if (!(value instanceof final String text)) {
            return Optional.empty();
        }
        final String stripped = ToolText.strip(text);
        if (!stripped.startsWith("<")) {
            return Optional.empty();
        }
        final Optional<Held> cached = PARSED.get(stripped);
        if (cached != null) {
            return cached;
        }
        final Optional<Held> parsed = parse(stripped);
        if (PARSED.size() >= CACHED) {
            PARSED.clear();
        }
        PARSED.put(stripped, parsed);
        return parsed;
    }

    private static Optional<Held> parse(final String text) {
        try {
            return Optional.of(new Held(List.of(XmlTree.parse(text)), false, false));
        } catch (final XmlTree.XmlException e) {
            // Fragments, read in a root of their own: no prefix they leave undeclared is declared for them, as
            // parse-xml-fragment() declares none.
            try {
                final XmlTree.Element root = XmlTree.parse(FRAGMENTS_START + XmlTree.withoutDeclaration(text)
                                                           + FRAGMENTS_END);
                final boolean withText = root.children.stream().anyMatch(node -> node instanceof final XmlTree.Text t
                                                                                  && !ToolText.isBlank(t.text()));
                return root.elements().isEmpty()
                        ? Optional.empty()
                        : Optional.of(new Held(root.elements(), true, withText));
            } catch (final XmlTree.XmlException notFragments) {
                return Optional.empty();
            }
        }
    }

    // Each sibling under its path, keyed where the layout says, then what is below it.
    // A record's element in a namespace other than the record's is stepped to as `*:name`, as the XSLT, reading the
    // record's namespace by default, must (2026-12-01 probe X6: `Root/User` in another namespace read as nothing);
    // a held value's elements are read by local name throughout (namespace null).
    private static void siblings(final String base,
                                 final String generic,
                                 final List<XmlTree.Element> children,
                                 final Layout layout,
                                 final String namespace,
                                 final Map<String, Object> out) {
        for (final XmlTree.Element child : children) {
            final String genericPath = join(generic, child.localName());
            final String key = layout.keys().get(genericPath);
            final String name = namespace == null || namespace.equals(Objects.requireNonNullElse(child.namespace(),
                    ""))
                    ? child.localName()
                    : "*:" + child.localName();
            final String step = name + predicate(child, key);
            final String path = join(base, step);
            final String keyed = step.length() > name.length()
                    ? key
                    : null;
            XmlPaths.attributeSteps(child).forEach((attribute, value) -> {
                if (!attribute.equals(keyed)) {
                    SampleProfiler.putRepeated(out, path + "/" + attribute, value);
                }
            });
            final String value = value(child);
            if (value != null) {
                SampleProfiler.putRepeated(out, path, value);
            }
            siblings(path, genericPath, child.elements(), layout, namespace, out);
        }
    }

    /// @param element An element.
    /// @return Its value as a field: a leaf's text (a blank one empty, or none where it has attributes), a mixed
    /// one's whole string value; null for an element holding only elements.
    public static String value(final XmlTree.Element element) {
        if (element.elements().isEmpty()) {
            final String text = XmlPaths.stringValue(element);
            if (!ToolText.isBlank(text)) {
                return text;
            }
            // A blank leaf: an empty value, unless its attributes are what it holds (`<data name="a" value="b"/>`).
            return element.attributes.isEmpty()
                    ? ""
                    : null;
        }
        for (final XmlTree.Node node : element.children) {
            if (node instanceof final XmlTree.Text text && !ToolText.isBlank(text.text())) {
                return XmlPaths.stringValue(element);
            }
        }
        return null;
    }

    // The predicate keying a sibling by the attribute telling it apart, or none (no such attribute, or a value no XPath
    // literal holds).
    private static String predicate(final XmlTree.Element element, final String key) {
        if (key == null) {
            return "";
        }
        final String value = XmlPaths.attributeSteps(element).get(key);
        if (value == null) {
            return "";
        }
        if (value.indexOf('\'') < 0) {
            return "[" + key + "='" + value + "']";
        }
        return value.indexOf('"') < 0
                ? "[" + key + "=\"" + value + "\"]"
                : "";
    }

    private static String join(final String base, final String step) {
        return base.isEmpty()
                ? step
                : base + "/" + step;
    }

    // The siblings of each name under each parent, counted by their generic path (local names, no keys).
    private static void survey(final String generic,
                               final List<XmlTree.Element> children,
                               final Map<String, Group> groups) {
        final Map<String, List<XmlTree.Element>> byName = new LinkedHashMap<>();
        children.forEach(child -> byName.computeIfAbsent(child.localName(), ignored -> new ArrayList<>())
                .add(child));
        byName.forEach((name, siblings) -> {
            final String path = join(generic, name);
            groups.computeIfAbsent(path, ignored -> new Group()).add(siblings);
            siblings.forEach(sibling -> survey(path, sibling.elements(), groups));
        });
    }


    // --------------------------------------------------------------------------------


    /// XML held in a field, parsed.
    ///
    /// @param tops      Its root, or its fragments where it has no single root.
    /// @param fragments Whether it is fragments.
    /// @param withText  Whether text stands between the fragments (prose with markup in it, more likely than data).
    public record Held(List<XmlTree.Element> tops, boolean fragments, boolean withText) {

        /// @return Whether it is structured data: a document, or fragments with nothing but white space between them.
        public boolean elementsOnly() {
            return !withText;
        }
    }


    /// The attributes telling siblings apart, by the siblings' path (local names, no keys: `EventData/Data`).
    ///
    /// @param keys Each keyed path's attribute, as its step reads it (`@Name`, or `@*:Name` for one in a namespace).
    public record Layout(Map<String, String> keys) {

        /// A layout keying nothing.
        public static final Layout NONE = new Layout(Map.of());
    }


    // The siblings of one path, over the sample: how each attribute could tell them apart.
    private static final class Group {

        private final Map<String, Tally> attributes = new LinkedHashMap<>();
        private int parents;
        private boolean several;

        private void add(final List<XmlTree.Element> siblings) {
            parents++;
            if (siblings.size() > 1) {
                several = true;
            }
            final Set<String> names = new LinkedHashSet<>();
            siblings.forEach(sibling -> names.addAll(XmlPaths.attributeSteps(sibling).keySet()));
            for (final String name : names) {
                attributes.computeIfAbsent(name, ignored -> new Tally()).add(name, siblings);
            }
        }

        // The attribute telling the siblings apart, or null.
        private String key() {
            if (!several) {
                return null;
            }
            String best = null;
            int fewest = Integer.MAX_VALUE;
            for (final Map.Entry<String, Tally> entry : attributes.entrySet()) {
                final Tally tally = entry.getValue();
                if (tally.tellsApart(parents) && tally.byValue.size() < fewest) {
                    best = entry.getKey();
                    fewest = tally.byValue.size();
                }
            }
            return best;
        }
    }


    // One attribute over a path's siblings: in how many parents every sibling has it, whether its values are unique
    // within each, the parents each value is found under, and whether the siblings hold anything besides it.
    private static final class Tally {

        private final Map<String, Integer> byValue = new LinkedHashMap<>();
        private int everywhere;
        private boolean unique = true;
        private boolean more;

        private void add(final String name, final List<XmlTree.Element> siblings) {
            final Set<String> seen = new LinkedHashSet<>();
            boolean all = true;
            for (final XmlTree.Element sibling : siblings) {
                final String value = XmlPaths.attributeSteps(sibling).get(name);
                if (value == null) {
                    all = false;
                    continue;
                }
                if (!seen.add(value)) {
                    unique = false;
                }
                if (!sibling.elements().isEmpty() || XmlPaths.attributeSteps(sibling).size() > 1
                    || !ToolText.isBlank(XmlPaths.stringValue(sibling))) {
                    more = true;
                }
            }
            if (all) {
                everywhere++;
            }
            seen.forEach(value -> byValue.merge(value, 1, Integer::sum));
        }

        private boolean tellsApart(final int parents) {
            return everywhere == parents && unique && more && NameValueLists.wordy(byValue.keySet())
                   && (parents < 2 || byValue.values().stream().anyMatch(count -> count > 1));
        }
    }
}

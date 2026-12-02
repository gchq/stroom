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

import stroom.ai.impl.tools.sample.NameValueLists;
import stroom.ai.impl.tools.sample.ToolJson;
import stroom.ai.impl.tools.validation.LockedSaxon;
import stroom.ai.impl.tools.validation.XmlTrees;

import net.sf.saxon.s9api.Axis;
import net.sf.saxon.s9api.QName;
import net.sf.saxon.s9api.SaxonApiException;
import net.sf.saxon.s9api.XPathCompiler;
import net.sf.saxon.s9api.XPathExecutable;
import net.sf.saxon.s9api.XPathSelector;
import net.sf.saxon.s9api.XdmAtomicValue;
import net.sf.saxon.s9api.XdmItem;
import net.sf.saxon.s9api.XdmNode;
import net.sf.saxon.s9api.XdmNodeKind;
import net.sf.saxon.s9api.XdmSequenceIterator;
import net.sf.saxon.s9api.XdmValue;

import java.util.ArrayList;
import java.util.Collection;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.TreeMap;
import java.util.TreeSet;
import java.util.regex.Pattern;

/// An old/new list's property value written as Data (decided by the user 2026-12-02): by its shape, generic, the
/// same in the generated XSLT ([#functions(String, String, String)]) and in the tools' own view of it
/// ([#written(String, Object)]).
///
/// The value is read as JSON where it is JSON: a JSON array or object as parsed, or text that is JSON (JSON in a
/// JSON string read again, to the fixed point, as the XSLT's `mcp:json-to-xml` reads it). Then:
///
/// * a single value, or a list of one single value, is `<Data Name="<property>" Value="<value>"/>`, as before;
/// * an object is a Data holding a Data per key, named by the key as spelt (its leading underscores dropped, as
///   every Data Name: [DataNames#inElement(List, int)], 2026-12-02);
/// * a list of objects of one name/value shape (two or more items, each of the same two text keys, one of them a
///   name: its values unique in the list, each holding a letter and at least two characters long; the first such
///   key in the items' order) is a Data holding a Data per item, named by its name and holding its value;
/// * any other list (of objects, of single values, of both) is a Data holding a Data per item, named by its
///   position (1, 2, ...);
/// * nothing with text below (`[]`, `{}`, null, blanks) is nothing: a property with no value on its side isn't
///   written;
/// * text that isn't JSON is written as it is;
/// * an object or list [#MAX_DEPTH] levels below the property's Data is written as its JSON text
///   (`xml-to-json`), or for JSON as parsed by Stroom's JSON parser its values joined with `, `.
///
/// A name/value list's shape is told one value at a time here (the translation sees no other record), so the
/// names recurring over the sample can't be asked of it.
public final class ChangeData {

    /// The most levels of Data below a property's Data: an object or a list below them is written as its JSON
    /// text.
    public static final int MAX_DEPTH = 3;

    private static final String FN = "http://www.w3.org/2005/xpath-functions";
    private static final String STROOM_JSON = "http://www.w3.org/2013/XSL/json";
    private static final String XSL = XmlTrees.XSL;
    private static final QName KEY = new QName("key");
    private static final QName TEXT = new QName("text");
    private static final QName NODE = new QName("node");
    private static final String MAP = "map";
    private static final String ARRAY = "array";
    private static final String STRING = "string";
    private static final int MIN_NAME_LENGTH = 2;
    private static final Pattern LETTER = Pattern.compile("\\p{L}");
    private static final Pattern JSON_START = Pattern.compile("^[ \\t\\r\\n]*[\\[{\"]");
    private static final Pattern JSON_ONE_VALUE = Pattern.compile(NameValueLists.JSON_ONE_VALUE_REGEX, Pattern.DOTALL);
    private static final Pattern JSON_HELD = Pattern.compile("^[ \\t\\r\\n]*[\\[{]");
    // XPath's normalize-space whitespace.
    private static final Pattern NOT_SPACE = Pattern.compile("[^ \\t\\r\\n]");
    private static final String STRUCTURE = "local-name($node) = ('map', 'array')";
    // How deep a record is searched for a list's items.
    private static final int MAX_READ_DEPTH = 32;

    private ChangeData() {
        // Static only.
    }

    /// The XSLT functions writing a property's value: `mcp:<entry>($name, $value)` (the value an item's key on its
    /// side: an element, an attribute or text) and the recursive `mcp:<node>($name, $node, $depth)` it calls.
    ///
    /// @param ns    The namespace the Data are written in.
    /// @param entry The name of the function called (without `mcp:`).
    /// @param node  The name of the function writing one JSON node (without `mcp:`).
    /// @param name  The name of the function naming a Data among those of its element (without `mcp:`):
    ///              [#nameFunction(String)].
    /// @return The two functions.
    public static List<XmlElement> functions(final String ns, final String entry, final String node,
                                             final String name) {
        final String nodeCall = "mcp:" + node;
        final String nameCall = "mcp:" + name;
        final XmlElement first = XmlElement.create(XSL, "function", "name", "mcp:" + entry, "as", "element()?");
        first.append(new XmlComment(XsltComments.comment("An old/new list's property's value as Data: a single "
                                                         + "value its Value; JSON (as parsed, or as text) by its "
                                                         + "shape, nested")));
        first.addElement(XSL, "param", "name", "name", "as", "xs:string");
        first.addElement(XSL, "param", "name", "value", "as", "item()?");
        final String parsed = "$value instance of element() and local-name($value) = ('map', 'array') and "
                              + "namespace-uri($value) = ('" + FN + "', '" + STROOM_JSON + "')";
        first.addElement(XSL, "variable", "name", "parsed", "select", parsed);
        // XML holding elements, as before: its values joined.
        first.addElement(XSL, "variable", "name", "text", "select", "if (not($parsed) and $value instance of "
                                                                     + "element() and $value/*) then string-join("
                                                                     + "$value//*[not(*)], ', ') else string("
                                                                     + "$value)");
        first.addElement(XSL, "variable", "name", "tree", "select", "if ($parsed) then $value else if (matches("
                                                                     + "$text, '^\\s*[\\[{\"]')) then "
                                                                     + "mcp:json-to-xml($text)/* else ()");
        final XmlElement choose = first.addElement(XSL, "choose");
        choose.addElement(XSL, "when", "test", "$tree").addElement(XSL, "sequence", "select",
                nodeCall + "($name, $tree, 0)");
        choose.addElement(XSL, "when", "test", "normalize-space($text)").addElement(ns, "Data", "Name", "{$name}",
                "Value", "{$text}");

        final XmlElement second = XmlElement.create(XSL, "function", "name", nodeCall, "as", "element()?");
        second.append(new XmlComment(XsltComments.comment("A JSON node as Data: an object a Data per key, a list "
                                                          + "of one value that value, a name/value list a Data per "
                                                          + "name, any other list a Data per position; below "
                                                          + MAX_DEPTH + " levels its JSON text")));
        second.addElement(XSL, "param", "name", "name", "as", "xs:string");
        second.addElement(XSL, "param", "name", "node", "as", "element()");
        second.addElement(XSL, "param", "name", "depth", "as", "xs:integer");
        second.addElement(XSL, "variable", "name", "items", "select", "$node/*");
        final XmlElement which = second.addElement(XSL, "choose");
        which.addElement(XSL, "when", "test", "not(normalize-space(string-join($node//text(), '')))");
        final XmlElement deep = which.addElement(XSL, "when", "test", STRUCTURE + " and $depth ge " + MAX_DEPTH)
                .addElement(ns, "Data", "Name", "{$name}");
        final XmlElement value = deep.addElement(XSL, "attribute", "name", "Value");
        final String joined = "string-join($node//*[not(*)][normalize-space(.)], ', ')";
        // xml-to-json reads json-to-xml's nodes only, not Stroom's JSON parser's.
        final String text = "if (namespace-uri($node) = '" + FN + "') then xml-to-json($node) else " + joined;
        final XmlElement attempt = value.addElement(XSL, "try", "select", text);
        attempt.addElement(XSL, "catch", "select", joined);
        final XmlElement object = which.addElement(XSL, "when", "test", "local-name($node) = 'map'")
                .addElement(ns, "Data", "Name", "{$name}");
        object.addElement(XSL, "for-each", "select", "$items").addElement(XSL, "sequence", "select",
                nodeCall + "(" + nameCall + "(string(@key), $items/string(@key), position()), ., $depth + 1)");
        which.addElement(XSL, "when", "test", "local-name($node) = 'array' and count($items) = 1 and not("
                                              + "local-name($items) = ('map', 'array'))")
                .addElement(XSL, "sequence", "select", nodeCall + "($name, $items, $depth)");
        final XmlElement list = which.addElement(XSL, "when", "test", "local-name($node) = 'array'");
        list.addElement(XSL, "variable", "name", "keys", "select", "$items[1]/*/string(@key)");
        list.addElement(XSL, "variable", "name", "pairs", "select", "count($items) ge 2 and count($keys) = 2 and "
                                                                    + "$keys[1] ne $keys[2] and (every $item in "
                                                                    + "$items satisfies (local-name($item) = 'map' "
                                                                    + "and count($item/*) = 2 and $item/*/@key = "
                                                                    + "$keys[1] and $item/*/@key = $keys[2] and "
                                                                    + "(every $key in $item/* satisfies "
                                                                    + "local-name($key) = 'string')))");
        list.addElement(XSL, "variable", "name", "named", "select", "if ($pairs) then (for $key in $keys return "
                                                                    + "if (count(distinct-values($items/*[@key = "
                                                                    + "$key])) = count($items) and (every $text in "
                                                                    + "$items/*[@key = $key] satisfies (matches("
                                                                    + "$text, '\\p{L}') and string-length($text) "
                                                                    + "ge " + MIN_NAME_LENGTH + "))) then $key "
                                                                    + "else ())[1] else ()");
        final XmlElement listData = list.addElement(ns, "Data", "Name", "{$name}");
        final XmlElement byShape = listData.addElement(XSL, "choose");
        final XmlElement eachPair = byShape.addElement(XSL, "when", "test", "exists($named)")
                .addElement(XSL, "for-each", "select", "$items");
        eachPair.addElement(XSL, "variable", "name", "pair", "select", "string(*[@key ne $named])");
        eachPair.addElement(XSL, "if", "test", "normalize-space($pair)").addElement(ns, "Data", "Name",
                "{" + nameCall + "(string(*[@key = $named]), $items/string(*[@key = $named]), position())}", "Value",
                "{$pair}");
        byShape.addElement(XSL, "otherwise").addElement(XSL, "for-each", "select", "$items")
                .addElement(XSL, "sequence", "select", nodeCall + "(string(position()), ., $depth + 1)");
        which.addElement(XSL, "otherwise").addElement(ns, "Data", "Name", "{$name}", "Value", "{$node}");
        return List.of(first, second);
    }

    /// The XSLT function naming a Data among the Data of its element, as [DataNames#inElement(List, int)] names it:
    /// `mcp:<name>($name, $names, $at)`, the name as its source spells it, the element's names so spelt in order, and
    /// its position among them.
    ///
    /// @param name The function's name (without `mcp:`).
    /// @return The function.
    public static XmlElement nameFunction(final String name) {
        final XmlElement function = XmlElement.create(XSL, "function", "name", "mcp:" + name, "as", "xs:string");
        function.append(new XmlComment(XsltComments.comment("A Data's Name without its leading underscores (Stroom's "
                                                            + "Elasticsearch indexing drops a key starting with _), '"
                                                            + DataNames.UNNAMED + "' for underscores only, numbered "
                                                            + "(_2, _3) where that makes another Name of its "
                                                            + "element")));
        function.addElement(XSL, "param", "name", "name", "as", "xs:string");
        function.addElement(XSL, "param", "name", "names", "as", "xs:string*");
        function.addElement(XSL, "param", "name", "at", "as", "xs:integer");
        function.addElement(XSL, "variable", "name", "dropped", "select", DataNames.DROPPED_XPATH);
        function.addElement(XSL, "variable", "name", "clashes", "select", "(if ($dropped = $names) then 1 else 0) "
                                                                          + "+ count(distinct-values(subsequence("
                                                                          + "$names, 1, $at - 1)[starts-with(., '_')"
                                                                          + " and . ne $name and "
                                                                          + DataNames.DROPPED_XPATH.replace("$name",
                ".") + " eq $dropped]))");
        function.addElement(XSL, "sequence", "select", "if (not(starts-with($name, '_'))) then $name else if "
                                                       + "($clashes eq 0) then $dropped else concat($dropped, '_', "
                                                       + "$clashes + 1)");
        return function;
    }

    /// @param entry     The name of the function written by [#functions(String, String, String, String)] (without
    ///                  `mcp:`).
    /// @param nameXpath The xpath of the property's name, relative to the item.
    /// @param sideXpath The xpath of the item's key on its side, relative to the item.
    /// @return The call writing the item's Data.
    public static String call(final String entry, final String nameXpath, final String sideXpath) {
        return "mcp:" + entry + "(" + nameXpath + ", (" + sideXpath + ")[1])";
    }

    /// The Data a property's value is written as, as the XSLT writes it ([ChangeData]).
    ///
    /// @param name  The property's name.
    /// @param value Its value on the side written, as a record holds it: text, a number, a boolean, null, or a JSON
    ///              list or object as Stroom's JSON parser reads it.
    /// @return Its Data, or empty where nothing is written.
    public static Optional<Node> written(final String name, final Object value) {
        return written(name, value, false);
    }

    /// As [#written(String, Object)], for a value of JSON read from text (a list a field holds as JSON text, read
    /// by the XSLT through `json-to-xml`) or not.
    ///
    /// @param name  The property's name.
    /// @param value Its value on the side written.
    /// @param held  True where its list is in JSON a field holds as text.
    /// @return Its Data, or empty where nothing is written.
    public static Optional<Node> written(final String name, final Object value, final boolean held) {
        return writtenAs(DataNames.dataName(name), value, held);
    }

    private static Optional<Node> writtenAs(final String name, final Object value, final boolean held) {
        if (value instanceof List || value instanceof Map) {
            return Optional.ofNullable(tree(ToolJson.dumps(value))).flatMap(tree -> node(name, tree, 0, held));
        }
        final String text = value == null
                ? ""
                : String.valueOf(value);
        if (JSON_ONE_VALUE.matcher(text).matches() && !NOT_SPACE.matcher(textOf(decoded(text))).find()) {
            // The items written are those with a value on the side, unwrapped as a property placed by name is
            // ([ListChange#perPropertyXpath(Collection)]): a JSON string holding JSON that doesn't parse has none.
            return Optional.empty();
        }
        final XdmNode tree = JSON_START.matcher(text).find()
                ? decoded(text)
                : null;
        if (tree != null) {
            return node(name, tree, 0, true);
        }
        return NOT_SPACE.matcher(text).find()
                ? Optional.of(new Node(name, text, List.of(), false))
                : Optional.empty();
    }

    /// @param side An item's value on one side ([#sideValues(Object, String, String, Collection)]).
    /// @return True if some object or list in it is written as its JSON text, [#MAX_DEPTH] levels down.
    public static boolean cut(final Side side) {
        return written(side.name(), side.value(), side.held()).map(Node::anyCut).orElse(false);
    }

    /// The sample check's word on the values cut at the cap (decided by the user 2026-12-02: below it the JSON text
    /// is written, and the check says so): for each old/new list a Data per property writes, the properties some
    /// record's value of nests deeper than [#MAX_DEPTH] levels.
    ///
    /// @param mapping The mapping.
    /// @param records The sample's records, as the tools read them (maps; others are passed over).
    /// @return A warning per list with such properties, none where there are none.
    public static List<String> cutWarnings(final TranslationMapping mapping, final List<Object> records) {
        final Map<String, Set<String>> cut = new TreeMap<>();
        for (final FieldMapping entry : mapping.everyEntry()) {
            if (!entry.dataPerChange()) {
                continue;
            }
            final ListChange change = entry.change();
            for (final Object record : records) {
                if (!(record instanceof Map)) {
                    continue;
                }
                final List<Side> sides = new ArrayList<>();
                sideValues(record, change.nameKey(), change.sideKey(), sides);
                sides.stream().filter(ChangeData::cut).forEach(side -> cut.computeIfAbsent(change.list(),
                        ignored -> new TreeSet<>()).add(side.name()));
            }
        }
        return cut.entrySet().stream()
                .map(list -> "Old/new list " + list.getKey() + ": the values of " + String.join(", ",
                        list.getValue()) + " nest more than " + MAX_DEPTH + " levels of Data deep; below the "
                             + "third level each object or list is written as its JSON text")
                .toList();
    }

    /// The values of an old/new list's items on one side, wherever a record holds them: in its keys, its lists'
    /// items and the JSON its text holds (read to the fixed point), each item an object holding the name key and the
    /// side's key.
    ///
    /// @param record  A record, as the tools read it (a map of its keys).
    /// @param nameKey The items' key holding each property's name.
    /// @param sideKey The items' key holding the side's value.
    /// @param out     Where each item's name and value are added.
    public static void sideValues(final Object record,
                                  final String nameKey,
                                  final String sideKey,
                                  final Collection<Side> out) {
        collect(record, nameKey, sideKey, out, false, 0);
    }

    // ---------------------------------------------------------------------------------------------------------------

    private static void collect(final Object value,
                                final String nameKey,
                                final String sideKey,
                                final Collection<Side> out,
                                final boolean held,
                                final int depth) {
        if (depth > MAX_READ_DEPTH) {
            return;
        }
        final Object one = ToolJson.first(value);
        if (one instanceof final Map<?, ?> map) {
            if (map.containsKey(nameKey) && map.containsKey(sideKey)) {
                out.add(new Side(String.valueOf(ToolJson.first(map.get(nameKey))),
                        Objects.requireNonNullElse(ToolJson.first(map.get(sideKey)), ""), held));
                return;
            }
            map.values().forEach(inner -> collect(inner, nameKey, sideKey, out, held, depth + 1));
        } else if (one instanceof final List<?> list) {
            list.forEach(inner -> collect(inner, nameKey, sideKey, out, held, depth + 1));
        } else if (one instanceof final String text && JSON_HELD.matcher(text).find()) {
            try {
                collect(ToolJson.loadsAsWritten(text.strip()), nameKey, sideKey, out, true, depth + 1);
            } catch (final ToolJson.JsonDecodeException e) {
                // Not JSON: no list in it.
            }
        } else if (one instanceof final String text && text.strip().startsWith("\"")) {
            try {
                final Object inner = ToolJson.loadsAsWritten(text.strip());
                if (inner instanceof final String json && JSON_HELD.matcher(json).find()) {
                    collect(inner, nameKey, sideKey, out, true, depth + 1);
                }
            } catch (final ToolJson.JsonDecodeException e) {
                // Not JSON: no list in it.
            }
        }
    }

    // As the XSLT's mcp:json-to-xml reads JSON text: json-to-xml(), a JSON string whose text is an array or an
    // object read again (to the fixed point), anything that doesn't parse nothing.
    private static XdmNode decoded(final String text) {
        if (!NOT_SPACE.matcher(text).find()) {
            return null;
        }
        final XdmNode root = tree(text);
        if (root == null) {
            return null;
        }
        if (STRING.equals(root.getNodeName().getLocalName()) && JSON_HELD.matcher(root.getStringValue()).find()) {
            return decoded(root.getStringValue());
        }
        return root;
    }

    // The root element json-to-xml() makes of a JSON text, or null where it isn't JSON.
    private static XdmNode tree(final String text) {
        try {
            final XPathSelector selector = Compiled.JSON_TO_XML.load();
            selector.setVariable(TEXT, new XdmAtomicValue(text));
            final XdmItem document = selector.evaluateSingle();
            return document instanceof final XdmNode node
                    ? elements(node).stream().findFirst().orElse(null)
                    : null;
        } catch (final SaxonApiException e) {
            return null;
        }
    }

    private static Optional<Node> node(final String name, final XdmNode node, final int depth, final boolean fn) {
        if (!NOT_SPACE.matcher(textOf(node)).find()) {
            return Optional.empty();
        }
        final String kind = node.getNodeName().getLocalName();
        final boolean structure = MAP.equals(kind) || ARRAY.equals(kind);
        final List<XdmNode> items = elements(node);
        if (structure && depth >= MAX_DEPTH) {
            return Optional.of(new Node(name, fn
                    ? jsonText(node)
                    : joined(node), List.of(), true));
        }
        if (MAP.equals(kind)) {
            final List<String> keys = items.stream().map(item -> item.getAttributeValue(KEY)).toList();
            final List<Node> children = new ArrayList<>();
            for (int i = 0; i < items.size(); i++) {
                node(DataNames.inElement(keys, i), items.get(i), depth + 1, fn).ifPresent(children::add);
            }
            return Optional.of(new Node(name, null, children, false));
        }
        if (ARRAY.equals(kind)) {
            if (items.size() == 1 && !isStructure(items.getFirst())) {
                return node(name, items.getFirst(), depth, fn);
            }
            final String named = nameKey(items);
            final List<String> names = named == null
                    ? List.of()
                    : items.stream()
                            .map(item -> elements(item).stream()
                                    .filter(key -> named.equals(key.getAttributeValue(KEY)))
                                    .findFirst()
                                    .map(XdmNode::getStringValue)
                                    .orElse(""))
                            .toList();
            final List<Node> children = new ArrayList<>();
            for (int i = 0; i < items.size(); i++) {
                final XdmNode item = items.get(i);
                if (named == null) {
                    node(String.valueOf(i + 1), item, depth + 1, fn).ifPresent(children::add);
                } else {
                    final List<XdmNode> keys = elements(item);
                    final XdmNode nameNode = named.equals(keys.get(0).getAttributeValue(KEY))
                            ? keys.get(0)
                            : keys.get(1);
                    final XdmNode valueNode = nameNode == keys.get(0)
                            ? keys.get(1)
                            : keys.get(0);
                    if (NOT_SPACE.matcher(valueNode.getStringValue()).find()) {
                        children.add(new Node(DataNames.inElement(names, i), valueNode.getStringValue(), List.of(),
                                false));
                    }
                }
            }
            return Optional.of(new Node(name, null, children, false));
        }
        return Optional.of(new Node(name, node.getStringValue(), List.of(), false));
    }

    // The name key of a list of name/value items ([ChangeData]), or null where its items aren't.
    private static String nameKey(final List<XdmNode> items) {
        if (items.size() < 2) {
            return null;
        }
        final List<String> keys = elements(items.getFirst()).stream().map(key -> key.getAttributeValue(KEY))
                .toList();
        if (keys.size() != 2 || keys.get(0).equals(keys.get(1))) {
            return null;
        }
        for (final XdmNode item : items) {
            final List<XdmNode> pair = elements(item);
            if (!MAP.equals(item.getNodeName().getLocalName()) || pair.size() != 2
                || pair.stream().anyMatch(key -> !STRING.equals(key.getNodeName().getLocalName()))
                || !pair.stream().map(key -> key.getAttributeValue(KEY)).toList().containsAll(keys)) {
                return null;
            }
        }
        for (final String key : keys) {
            final List<String> names = items.stream()
                    .flatMap(item -> elements(item).stream())
                    .filter(inner -> key.equals(inner.getAttributeValue(KEY)))
                    .map(XdmNode::getStringValue)
                    .toList();
            if (names.stream().distinct().count() == items.size()
                && names.stream().allMatch(text -> LETTER.matcher(text).find()
                                                   && text.codePointCount(0, text.length()) >= MIN_NAME_LENGTH)) {
                return key;
            }
        }
        return null;
    }

    private static boolean isStructure(final XdmNode node) {
        final String kind = node.getNodeName().getLocalName();
        return MAP.equals(kind) || ARRAY.equals(kind);
    }

    private static List<XdmNode> elements(final XdmNode node) {
        final List<XdmNode> out = new ArrayList<>();
        final XdmSequenceIterator<XdmNode> children = node.axisIterator(Axis.CHILD);
        while (children.hasNext()) {
            final XdmNode child = children.next();
            if (child.getNodeKind() == XdmNodeKind.ELEMENT) {
                out.add(child);
            }
        }
        return out;
    }

    // Its text nodes' text, joined; none for none.
    private static String textOf(final XdmNode node) {
        return node == null
                ? ""
                : node.getStringValue();
    }

    private static String jsonText(final XdmNode node) {
        try {
            final XPathSelector selector = Compiled.XML_TO_JSON.load();
            selector.setVariable(NODE, node);
            final XdmValue json = selector.evaluate();
            return json.size() == 0
                    ? joined(node)
                    : json.itemAt(0).getStringValue();
        } catch (final SaxonApiException e) {
            return joined(node);
        }
    }

    // Its leaves' values with text, joined with ", " (as Stroom's JSON parser's, which xml-to-json can't read).
    private static String joined(final XdmNode node) {
        final List<String> leaves = new ArrayList<>();
        leaves(node, leaves);
        return String.join(", ", leaves);
    }

    private static void leaves(final XdmNode node, final List<String> out) {
        final List<XdmNode> children = elements(node);
        if (children.isEmpty()) {
            if (NOT_SPACE.matcher(node.getStringValue()).find()) {
                out.add(node.getStringValue());
            }
            return;
        }
        children.forEach(child -> leaves(child, out));
    }

    // ---------------------------------------------------------------------------------------------------------------

    /// A Data a property's value is written as.
    ///
    /// @param name     Its Name.
    /// @param value    Its Value, or null for none (a Data holding Data).
    /// @param children The Data it holds.
    /// @param cut      True where it is an object or list written as its JSON text, [#MAX_DEPTH] levels down.
    public record Node(String name, String value, List<Node> children, boolean cut) {

        /// @return True if it, or a Data it holds, is written as JSON text for its depth.
        public boolean anyCut() {
            return cut || children.stream().anyMatch(Node::anyCut);
        }

        /// @return It as `Name=Value`, `Name{child, ...}`, or `Name` for neither.
        public String render() {
            if (!children.isEmpty()) {
                return name + "{" + String.join(", ", children.stream().map(Node::render).toList()) + "}";
            }
            return value == null
                    ? name
                    : name + "=" + value;
        }
    }

    /// An old/new list item's value on one side, as a record holds it.
    ///
    /// @param name  The property's name.
    /// @param value Its value.
    /// @param held  True where the list is in JSON held as text.
    public record Side(String name, Object value, boolean held) {

    }

    // The XPath expressions the tools' view evaluates, compiled once.
    private static final class Compiled {

        private static final XPathExecutable JSON_TO_XML = compile("json-to-xml($text)", TEXT);
        private static final XPathExecutable XML_TO_JSON = compile("xml-to-json($node)", NODE);

        private static XPathExecutable compile(final String xpath, final QName variable) {
            try {
                final XPathCompiler compiler = LockedSaxon.xpath(null);
                compiler.declareVariable(variable);
                return compiler.compile(xpath);
            } catch (final SaxonApiException e) {
                throw new IllegalStateException(xpath, e);
            }
        }
    }
}

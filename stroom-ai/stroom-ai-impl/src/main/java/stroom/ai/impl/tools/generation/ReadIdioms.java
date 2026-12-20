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

import stroom.ai.impl.tools.ToolText;
import stroom.ai.impl.tools.sample.JsonFieldNames;

import java.math.BigInteger;
import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.regex.Pattern;

/// An expression read for what the generator writes (its shapes, [ReadShapes]): which input it reads, and how.
///
/// Entries are built as JSON-like maps, their keys in a fixed order, so the mapping read back is the one the reader
/// fixtures pin.
final class ReadIdioms {

    private static final Pattern WORD_KEY = Pattern.compile("\\w+", Pattern.UNICODE_CHARACTER_CLASS);
    private static final Pattern NOT_ALPHANUMERIC = Pattern.compile("[^A-Za-z0-9]+");
    private static final Pattern NOT_WORD = Pattern.compile("\\W+", Pattern.UNICODE_CHARACTER_CLASS);
    private static final Set<String> PLAIN_SOURCES = Set.of("field", "any_of");
    // The operators and functions whose result is one boolean or number, never nodes: an xpath entry of one is kept
    // as its string, as xsl:value-of writes it, since the generator tests an entry's value with normalize-space(.).
    private static final Set<String> ATOMIC_OPERATORS = Set.of("=", "!=", "<", "<=", ">", ">=", "eq", "ne", "lt",
            "le", "gt", "ge", "is", "<<", ">>", "and", "or", "+", "-", "*", "div", "idiv", "mod");
    private static final Set<String> ATOMIC_CALLS = Set.of("not", "true", "false", "boolean", "exists", "empty",
            "contains", "starts-with", "ends-with", "matches", "count", "number", "sum", "string-length", "round",
            "floor", "ceiling", "abs");
    // What a max_length cap doesn't go with (FieldMapping refuses them with it), or doesn't cut (a default is
    // written uncut, outside it).
    private static final List<String> CAP_REFUSES = List.of("value", "map", "time_format", "fill_template",
            "mask_names", "max_length", "default");
    // The tests of a value against a text, by shape, with the condition key each is read as.
    private static final Map<String, String> TEXT_TESTS = textTests();
    /// What the rebuild puts in place of a group's item ([MappingRebuild]), followed by its depth: read as a field
    /// whose first name it is, so a read of the item reads as a read of the record would.
    static final String ITEM_SENTINEL = "mcp_item_";
    // In an XML input (no field shapes): a group's item, and the path read below it.
    private static final Pattern XML_ITEM_PATH = Pattern.compile(ITEM_SENTINEL
                                                                 + "\\d+(/@?[A-Za-z_][A-Za-z0-9_.-]*)*");
    private static final List<String> TIMES = List.of("time, zone", "time", "time, ms", "epoch_ms", "epoch_s",
            "epoch_us", "epoch_ns", "windows_filetime", "time, zone, untrimmed", "time, untrimmed",
            "epoch_ms, untrimmed", "epoch_s, untrimmed", "epoch_us, untrimmed", "epoch_ns, untrimmed",
            "windows_filetime, untrimmed", "epoch_s, truncated", "epoch_s, rounded", "epoch_us, rounded",
            "epoch_ns, rounded", "time, zone, " + ReadShapes.REPLACE_TRIMMED, "time, " + ReadShapes.REPLACE_TRIMMED,
            "epoch_ms, " + ReadShapes.REPLACE_TRIMMED, "epoch_s, " + ReadShapes.REPLACE_TRIMMED,
            "epoch_us, " + ReadShapes.REPLACE_TRIMMED, "epoch_ns, " + ReadShapes.REPLACE_TRIMMED,
            "windows_filetime, " + ReadShapes.REPLACE_TRIMMED);

    private final XsltReading reading;
    private final String kind;
    private final XPathTreeParser parser;
    // The mapping's extract list, added to as extracted values are read.
    private final List<Map<String, Object>> extracts;
    // Dictionaries: the stylesheet variables holding them, by kind (their Dictionary doc's name, and map or list).
    private final Map<String, List<String>> dictionaries = new LinkedHashMap<>();

    /// @param reading  The XSLT read.
    /// @param kind     The input: data_splitter, json, xml or xml_fragments.
    /// @param extracts The mapping's extract entries (as JSON-like maps), added to as extracted values are read.
    ReadIdioms(final XsltReading reading, final String kind, final List<Map<String, Object>> extracts) {
        this.reading = reading;
        this.kind = kind;
        this.parser = reading.parser();
        this.extracts = extracts;
        reading.globals().forEach((name, select) -> {
            final XPathNode node = XsltReader.parseOrNull(select, parser);
            for (final String dictionaryKind : List.of("map", "list")) {
                final XPathMatch match = unify("dictionary " + dictionaryKind, node);
                if (match != null) {
                    dictionaries.put(name, List.of(match.string(1), dictionaryKind));
                }
            }
        });
    }

    /// @return The extract entries, with those read.
    List<Map<String, Object>> extracts() {
        return extracts;
    }

    private static XPathMatch unify(final String shape, final XPathNode node) {
        return unify(ReadShapes.SHAPES.get(shape), node);
    }

    private static XPathMatch unify(final XPathNode shape, final XPathNode node) {
        return node == null
                ? null
                : XPathTrees.unify(shape, node).orElse(null);
    }

    // --- inputs ---------------------------------------------------------------------------------------------------

    /// @param given An expression.
    /// @return The input field it reads (its first value, or as it is), or the name of a value an extraction gives;
    /// null if it is neither.
    String fieldOf(final XPathNode given) {
        final XPathNode normal = XPathTrees.normal(given);
        // A first value's input, unless it is a node of no children (not counted as given).
        final XPathNode first = XPathTrees.firstOf(normal).orElse(null);
        final XPathNode node = XsltReader.truthy(first)
                ? first
                : normal;
        if ("data_splitter".equals(kind)) {
            for (int depth = 2; depth < ReadShapes.SPLITTER_SLASHED.size() + 2; depth++) {
                final XPathMatch match = unify(ReadShapes.SPLITTER_SLASHED.get(depth - 2), node);
                if (match != null) {
                    final List<String> names = new ArrayList<>();
                    for (int n = 1; n <= depth; n++) {
                        names.add(match.string(n));
                    }
                    final String name = String.join("/", names);
                    if (name.equals(match.string(depth + 1))) {
                        return name;
                    }
                }
            }
        }
        final List<XPathNode> fields = ReadShapes.FIELDS.getOrDefault(kind, List.of());
        final List<XPathNode> exact = ReadShapes.EXACT_FIELDS.getOrDefault(kind, List.of());
        for (int depth = 1; depth <= fields.size(); depth++) {
            XPathMatch match = unify(fields.get(depth - 1), node);
            if (match == null && depth <= exact.size()) {
                // Read by its names exactly: a hand-written XSLT's read, or a clash's field's.
                match = unify(exact.get(depth - 1), node);
            }
            if (match != null) {
                final List<String> names = new ArrayList<>();
                for (int n = 1; n <= depth; n++) {
                    names.add(match.string(n));
                }
                return "json".equals(kind)
                        ? JsonFieldNames.of(names)
                        : String.join(ReadShapes.SEPARATOR.get(kind), names);
            }
        }
        if (fields.isEmpty() && XML_ITEM_PATH.matcher(node.text()).matches()) {
            return node.text();
        }
        return extracted(node);
    }

    // A value an extraction gives: a pairs entry's (a key of a text's map of pairs, URL-decoded or not), a key=value
    // function's (key="..." in a text field) or an analyze-string group.
    private String extracted(final XPathNode node) {
        final String paired = pairsValue(node);
        if (paired != null) {
            return paired;
        }
        final String function = "call".equals(node.symbol()) && node.valueText().startsWith("mcp:")
                ? node.valueText().substring(4)
                : null;
        if (function != null && reading.keyed().containsKey(function) && node.size() == 2
            && "(string)".equals(XPathTrees.normal(node.get(1)).symbol())) {
            final XsltReading.KeyedFunction keyed = reading.keyed().get(function);
            // A rule's condition passes the text as normalize-space(...) when the mapping has no nil values (the
            // generator's own form there, which regenerating writes again).
            final XPathNode called = call(node.get(0), "normalize-space");
            final XPathNode text = XsltReader.truthy(called)
                    ? called
                    : node.get(0);
            final String source = fieldOf(text);
            if (XsltReader.truthy(source)) {
                final String key = XPathTrees.normal(node.get(1)).valueText();
                // A key of several words ('Source IP') is named in snake case, as the generator reads it back.
                final String name = WORD_KEY.matcher(key).matches()
                        ? key
                        : ToolText.strip(NOT_ALPHANUMERIC.matcher(key).replaceAll("_"), "_").toLowerCase(Locale.ROOT);
                return extraction(source, keyed.before() + key + keyed.after(), keyed.flags(), List.of(name))
                        .getFirst();
            }
        }
        for (final String shape : List.of("group, flags", "group")) {
            final XPathMatch match = unify(shape, node);
            if (match != null && "(integer)".equals(XPathTrees.normal(match.expr(2)).symbol())) {
                final String source = fieldOf(match.expr(1));
                if (XsltReader.truthy(source)) {
                    final String regex = match.string(1);
                    final String flags = "group, flags".equals(shape)
                            ? match.string(2)
                            : null;
                    String base = ToolText.strip(NOT_WORD.matcher(source).replaceAll("_"), "_");
                    if (base.isEmpty()) {
                        base = "text";
                    }
                    final List<String> named = new ArrayList<>();
                    for (int n = 1; n <= regexGroups(regex); n++) {
                        named.add(base + "_" + n);
                    }
                    // The entry's own names: a group past them is named onto them.
                    final List<String> names = extraction(source, regex, flags, named);
                    final int nr = ((BigInteger) XPathTrees.normal(match.expr(2)).value()).intValue();
                    while (names.size() < nr) {
                        names.add(names.getFirst() + "_" + (names.size() + 1));
                    }
                    // names[nr - 1], a negative position counted from the end: group 0 is the last name.
                    final int at = nr - 1 < 0
                            ? names.size() + nr - 1
                            : nr - 1;
                    final String found = at >= 0 && at < names.size()
                            ? names.get(at)
                            : null;
                    return XsltReader.truthy(found)
                            ? found
                            : null;
                }
            }
        }
        return null;
    }

    // The field a pairs entry gives, where the node reads it as the generator writes it ([PairMap#lookup], in
    // Stroom's decode-url where the entry has url_decode): the entry (its text read and its style) read back, the
    // key added to it; null where the node is no such value.
    private String pairsValue(final XPathNode given) {
        XPathNode node = unwrapped(given);
        boolean decoded = false;
        if ("for".equals(node.symbol()) && node.size() == 3 && node.get(2).toString().contains("stroom:decode-url(")) {
            node = unwrapped(node.get(1));
            decoded = true;
        }
        // The lookup with its time (`m('uid')[2]`), or without where the first value is read (`[1]` taken off).
        int occurrence = 1;
        if ("[".equals(node.symbol()) && node.size() == 2 && "(integer)".equals(node.get(1).symbol())) {
            occurrence = ((BigInteger) node.get(1).value()).intValue();
            node = unwrapped(node.get(0));
        }
        if (!"(".equals(node.symbol()) || node.size() != 2 || !"(string)".equals(node.get(1).symbol())) {
            return null;
        }
        final XPathNode call = unwrapped(node.get(0));
        if (!"call".equals(call.symbol()) || !reading.pairs().contains(call.valueText()) || call.size() != 2
            || !"(string)".equals(call.get(1).symbol())) {
            return null;
        }
        final String source = fieldOf(call.get(0));
        if (!XsltReader.truthy(source)) {
            return null;
        }
        final String style = call.get(1).valueText();
        final String key = Pairs.writtenKey(node.get(1).valueText(), occurrence);
        return pairsEntry(source, style, key, decoded);
    }

    // A node without the parentheses round it.
    private static XPathNode unwrapped(final XPathNode node) {
        XPathNode out = node;
        while ("(".equals(out.symbol()) && out.size() == 1) {
            out = out.get(0);
        }
        return out;
    }

    // The pairs entry reading the text in the style (the kept one, or a new one), the key added to it: the field
    // its value is.
    @SuppressWarnings("unchecked")
    private String pairsEntry(final String source, final String style, final String key, final boolean decoded) {
        Map<String, Object> found = null;
        for (final Map<String, Object> entry : extracts) {
            if (entry.containsKey("keys") && Objects.equals(entry.get("field"), source)
                && Objects.equals(Objects.requireNonNullElse(entry.get("style"), PairMap.MIXED), style)
                && Pairs.URL_DECODE.equals(entry.get("transform")) == decoded) {
                found = entry;
            }
        }
        if (found == null) {
            found = new LinkedHashMap<>();
            found.put("field", source);
            if (!PairMap.MIXED.equals(style)) {
                found.put("style", style);
            }
            found.put("keys", new ArrayList<>());
            if (decoded) {
                found.put("transform", Pairs.URL_DECODE);
            }
            extracts.add(found);
        }
        final List<Object> keys = (List<Object>) found.get("keys");
        if (!keys.contains(key)) {
            keys.add(key);
        }
        final KeyValuePairs entry = KeyValuePairs.fromJson(found);
        return entry.fieldNames().get(entry.keys().indexOf(key));
    }

    // How many groups a regular expression has, counted as the generator's check counts them ([XPathRegex]).
    private static int regexGroups(final String regex) {
        try {
            return Math.max(1, XPathRegex.groups(regex));
        } catch (final XPathRegex.XPathRegexException e) {
            return 1;
        }
    }

    // The extract entry for this regex on this field (the kept one, or a new one), and its names.
    @SuppressWarnings("unchecked")
    private List<String> extraction(final String source,
                                    final String regex,
                                    final String flags,
                                    final List<String> names) {
        for (final Map<String, Object> entry : extracts) {
            if (Objects.equals(entry.get("regex"), regex) && Objects.equals(entry.get("field"), source)) {
                return (List<String>) entry.get("names");
            }
        }
        final Map<String, Object> entry = new LinkedHashMap<>();
        entry.put("field", source);
        entry.put("regex", regex);
        entry.put("names", names);
        if (XsltReader.truthy(flags)) {
            entry.put("flags", flags);
        }
        extracts.add(entry);
        return names;
    }

    /// @param node An expression.
    /// @return An input, as a mapping entry gives it: a field, the first of several (any_of), a reference data
    /// lookup, a dictionary value; or null.
    Map<String, Object> sourceOf(final XPathNode node) {
        final String field = fieldOf(node);
        if (XsltReader.truthy(field)) {
            return entry("field", field);
        }
        // A single-valued input written where only its having a value matters (a map key, say): the input itself.
        XPathMatch match = unify("has value", node);
        if (match != null && XPathTrees.firstOf(match.expr(1)).isEmpty()
            && ("data_splitter".equals(kind) || "json".equals(kind)) && reading.nilValues().isEmpty()) {
            final String inner = fieldOf(match.expr(1));
            if (XsltReader.truthy(inner)) {
                return entry("field", inner);
            }
        }
        match = unify("any of", node);
        if (match != null) {
            final List<XPathNode> parts = XPathTrees.items(match.expr(1));
            final List<String> fields = parts.stream().map(this::fieldOf).toList();
            if (parts.size() > 1 && fields.stream().allMatch(XsltReader::truthy)) {
                return entry("any_of", fields);
            }
        }
        final Map<String, Object> lookup = lookupOf(node);
        if (lookup != null) {
            return lookup;
        }
        match = unify("dictionary", node);
        if (match != null && dictionaries.containsKey(match.expr(1).valueText())
            && "map".equals(dictionaries.get(match.expr(1).valueText()).get(1))) {
            final Map<String, Object> inner = sourceOf(match.expr(2));
            if (inner != null && !inner.isEmpty() && PLAIN_SOURCES.containsAll(inner.keySet())) {
                final Map<String, Object> out = new LinkedHashMap<>(inner);
                out.put("dictionary", dictionaries.get(match.expr(1).valueText()).getFirst());
                return out;
            }
        }
        return null;
    }

    private Map<String, Object> lookupOf(final XPathNode node) {
        final List<XPathNode> shapes = new ArrayList<>();
        shapes.add(ReadShapes.SHAPES.get("lookup"));
        shapes.addAll(ReadShapes.LOOKUP_BELOW);
        for (int depth = 0; depth < shapes.size(); depth++) {
            final XPathMatch match = unify(shapes.get(depth), node);
            if (match != null) {
                final String key = fieldOf(match.expr(1));
                final Map<String, Object> lookup = new LinkedHashMap<>();
                lookup.put("map", match.string(1));
                if (XsltReader.truthy(key)) {
                    lookup.put("field", key);
                } else {
                    lookup.put("xpath", portable(XPathTrees.normal(match.expr(1)).text()));
                }
                if (depth > 0) {
                    final List<String> steps = new ArrayList<>();
                    for (int n = 2; n < depth + 2; n++) {
                        steps.add(match.expr(n).valueText());
                    }
                    lookup.put("path", String.join("/", steps));
                }
                return entry("lookup", lookup);
            }
        }
        return null;
    }

    // --- values ---------------------------------------------------------------------------------------------------

    /// @param leaf An element read.
    /// @return The entry writing it, and whether it had to keep the expression as it is (an xpath entry).
    Entry entry(final LeafReading leaf) {
        final Map<String, Object> base = new LinkedHashMap<>();
        base.put("path", leaf.path());
        if (XsltReader.truthy(leaf.dataName())) {
            base.put("data_name", leaf.dataName());
            if (leaf.dataParent() != null) {
                base.put("data_parent", leaf.dataParent());
            }
        }
        if (leaf.value() != null) {
            base.put("value", leaf.value());
            return new Entry(base, false);
        }
        final String text = inline(Objects.requireNonNullElse(leaf.expr(), ""));
        final XPathNode node = XsltReader.parseOrNull(text, parser);
        if (node == null) {
            base.put("xpath", text);
            return new Entry(base, true);
        }
        // First: a map of one key is its value, guarded by the key.
        final Map<String, Object> found = idiom(node, leaf.guard());
        if (found != null && !found.isEmpty()) {
            base.putAll(found);
            return new Entry(base, false);
        }
        final XPathNode normal = XPathTrees.normal(node);
        if ("(string)".equals(normal.symbol())) {
            // A string, passed as a parameter, say.
            base.put("value", normal.valueText());
            return new Entry(base, false);
        }
        // A boolean or number (data[@name='result']/@value = 'ok', say) as the string xsl:value-of wrote: seen in
        // the e2e suite's hand-written CSV translation (2026-11-26), whose regenerated XSLT didn't compile
        // (normalize-space() of a boolean), so the read-back wrote no Events. Kept as written: normal() takes the
        // brackets off a nested list (x = ('a', 'b')), which its text can't lose.
        base.put("xpath", atomic(normal)
                ? "string(" + portable(XPathTrees.unbracketed(node).text()) + ")"
                : portable(keptText(normal)));
        return new Entry(base, true);
    }

    // Whether an expression gives one boolean or number: a comparison, and/or, arithmetic, or a call of a function
    // that gives one.
    private static boolean atomic(final XPathNode node) {
        if (ATOMIC_OPERATORS.contains(node.symbol())) {
            return node.size() == 2 || "-".equals(node.symbol()) && node.size() == 1;
        }
        if ("call".equals(node.symbol())) {
            final String name = node.valueText();
            return ATOMIC_CALLS.contains(name.substring(name.indexOf(':') + 1));
        }
        return false;
    }

    // An expression kept as an xpath entry, without the [1] the generator puts after an entry's value (its first, as
    // an entry without repeat writes), there or after a default's value: regenerating adds it again, so the mapping
    // reads back as it was.
    private String keptText(final XPathNode normal) {
        final Optional<XPathNode> first = XPathTrees.firstOf(normal);
        if (first.isPresent()) {
            return XPathTrees.normal(first.get()).text();
        }
        final XPathMatch match = unify("default", normal);
        if (match != null) {
            final Optional<XPathNode> value = XPathTrees.firstOf(XPathTrees.normal(match.expr(2)));
            if (value.isPresent()) {
                return XPathText.defaultText(XPathTrees.normal(match.expr(1)).text(),
                        XPathTrees.normal(value.get()).text(), match.string(1));
            }
        }
        return normal.text();
    }

    private Map<String, Object> idiom(final XPathNode node, final String guard) {
        final Map<String, Object> capped = capped(node);
        if (capped != null) {
            return capped;
        }
        final Map<String, Object> found = sourceOf(node);
        if (found != null && !found.isEmpty()) {
            return found;
        }
        XPathMatch match = unify("default", node);
        if (match != null) {
            final Map<String, Object> inner = idiom(match.expr(2), null);
            final XPathNode called = call(match.expr(1), "normalize-space", "exists");
            final XPathNode has = XsltReader.truthy(called)
                    ? called
                    : match.expr(1);
            final Map<String, Object> source = sourceOf(has);
            if (inner != null && !inner.isEmpty() && source != null && !source.isEmpty()
                && source.entrySet().stream().allMatch(e -> Objects.equals(inner.get(e.getKey()), e.getValue()))
                && !inner.containsKey("default")) {
                final Map<String, Object> out = new LinkedHashMap<>(inner);
                out.put("default", match.string(1));
                return out;
            }
        }
        final Map<String, Object> mapped = inlineMap(node, guard);
        if (mapped != null && !mapped.isEmpty()) {
            return mapped;
        }
        for (final String shape : List.of("map lookup, as read", "map lookup, default", "map lookup")) {
            match = unify(shape, node);
            if (match != null && reading.maps().containsKey(match.expr(1).valueText())) {
                final Map<String, Object> inner = "map lookup, as read".equals(shape)
                        ? convertedOrXpath(match.expr(2))
                        : converted(match.expr(2));
                if (inner != null && !inner.isEmpty()) {
                    final Map<String, Object> out = new LinkedHashMap<>(inner);
                    out.put("map", reading.maps().get(match.expr(1).valueText()));
                    if ("map lookup, default".equals(shape)) {
                        out.put("default", match.string(1));
                    }
                    if ("map lookup, as read".equals(shape)) {
                        // A value the map doesn't hold written as read (keep_unmapped).
                        out.put("keep_unmapped", true);
                    }
                    return out;
                }
            }
        }
        for (final String shape : TIMES) {
            match = unify(shape, node);
            if (match != null) {
                final Map<String, Object> inner = converted(match.expr(1));
                if (inner != null && !inner.isEmpty()) {
                    final String format = shape.startsWith("epoch") || shape.startsWith("windows_filetime")
                            ? shape.split(",")[0]
                            : match.string(1);
                    final String zone = shape.startsWith("time, zone") || "time, ms".equals(shape)
                            ? match.string(2)
                            : null;
                    final Map<String, Object> out = new LinkedHashMap<>(inner);
                    out.put("time_format", format);
                    if (XsltReader.truthy(zone)) {
                        out.put("timezone", zone);
                    }
                    return out;
                }
            }
        }
        return converted(node);
    }

    // An input read as an idiom, else as the xpath entry it is (a stream meta header's read, say), as an element's
    // whole value is kept when it is no idiom.
    private Map<String, Object> convertedOrXpath(final XPathNode node) {
        final Map<String, Object> inner = converted(node);
        if (inner != null && !inner.isEmpty()) {
            return inner;
        }
        return Map.of("xpath", portable(keptText(XPathTrees.normal(node))));
    }

    // A value cut to its max_length (capText): the entry it cuts, with the length. Null when it isn't one, or what it
    // cuts isn't an input max_length goes with (a value, a map, a time, a template or a mask, as FieldMapping
    // refuses).
    private Map<String, Object> capped(final XPathNode node) {
        final XPathMatch match = unify("max length", node);
        final XPathNode length = match == null
                ? null
                : XPathTrees.normal(match.expr(2));
        if (length == null || !"(integer)".equals(length.symbol())
            || !(length.value() instanceof final BigInteger cap) || cap.signum() <= 0
            || cap.bitLength() >= Integer.SIZE) {
            return null;
        }
        Map<String, Object> inner = idiom(match.expr(1), null);
        final Optional<XPathNode> first = XPathTrees.firstOf(match.expr(1));
        if ((inner == null || inner.isEmpty()) && first.isPresent()) {
            // A lookup's (or a dictionary's) value: one value already, cut as the generator's first of it.
            inner = idiom(first.get(), null);
        }
        if (inner == null || inner.isEmpty() || CAP_REFUSES.stream().anyMatch(inner::containsKey)) {
            return null;
        }
        final Map<String, Object> out = new LinkedHashMap<>(inner);
        out.put("max_length", cap.intValueExact());
        return out;
    }

    // An input, transformed or not.
    private Map<String, Object> converted(final XPathNode node) {
        final Map<String, Object> found = sourceOf(node);
        if (found != null && !found.isEmpty()) {
            return found;
        }
        for (final Map.Entry<String, XPathNode> transform : ReadShapes.TRANSFORMS.entrySet()) {
            final XPathMatch match = unify(transform.getValue(), node);
            if (match != null) {
                final Map<String, Object> inner = sourceOf(match.expr(1));
                if (inner != null && !inner.isEmpty() && PLAIN_SOURCES.containsAll(inner.keySet())) {
                    final Map<String, Object> out = new LinkedHashMap<>(inner);
                    out.put("transform", transform.getKey());
                    return out;
                }
            }
        }
        return null;
    }

    // X = ('a', 'b'): the input and the keys (oneOfText).
    private KeysListed keysListed(final XPathNode node) {
        final XPathMatch match = unify("one of", node);
        final List<String> listed = match != null
                ? XPathTrees.strings(match.expr(2)).orElse(null)
                : null;
        return listed != null && !listed.isEmpty()
                ? new KeysListed(XPathTrees.normal(match.expr(1)), listed)
                : null;
    }

    // A value map written inline (mapStepText, key after key): its keys, and its default or its last key.
    private Map<String, Object> inlineMap(final XPathNode node, final String guard) {
        final Map<String, String> pairs = new LinkedHashMap<>();
        XPathNode rest = XPathTrees.normal(node);
        XPathNode key = null;
        while (true) {
            final XPathMatch match = unify("map step", rest);
            if (match == null) {
                break;
            }
            final XPathNode step = XPathTrees.normal(match.expr(1));
            if (key != null && !step.key().equals(key.key())) {
                return null;
            }
            key = step;
            pairs.put(match.string(1), match.string(2));
            rest = XPathTrees.normal(match.expr(2));
        }
        if (!"(string)".equals(rest.symbol())) {
            return null;
        }
        // Without a default the generator writes the last key's value as the final else, the element guarded by
        // the keys (oneOfText): the keys that guard names beyond the steps are the last key and any key giving the
        // same value (no test of their own, since chat 248), not a default. A map whose keys all give one value is
        // then no steps at all: the value, guarded by its keys.
        final KeysListed keys = XsltReader.truthy(guard)
                ? keysListed(XsltReader.parseOrNull(guard, parser))
                : null;
        if (keys != null && (key == null || keys.input().key().equals(key.key()))) {
            key = keys.input();
            final List<String> extra = keys.listed().stream().filter(listed -> !pairs.containsKey(listed)).toList();
            final Map<String, Object> inner = converted(key);
            if (inner != null && !inner.isEmpty() && !extra.isEmpty()
                && keys.listed().size() == pairs.size() + extra.size()) {
                // In the guard's order, the map's own.
                final String last = rest.valueText();
                final Map<String, String> map = new LinkedHashMap<>();
                keys.listed().forEach(listed -> map.put(listed, pairs.getOrDefault(listed, last)));
                final Map<String, Object> out = new LinkedHashMap<>(inner);
                out.put("map", map);
                return out;
            }
        }
        if (pairs.isEmpty()) {
            return null;
        }
        final Map<String, Object> inner = converted(key);
        if (inner == null || inner.isEmpty()) {
            return null;
        }
        final Map<String, Object> out = new LinkedHashMap<>(inner);
        out.put("map", pairs);
        out.put("default", rest.valueText());
        return out;
    }

    /// @param given An expression.
    /// @return It with the XSLT's own single-expression functions replaced by their bodies (mcp:data aside).
    String inline(final String given) {
        String text = given;
        for (int round = 0; round < 5; round++) {
            final XPathNode tree = XsltReader.parseOrNull(text, parser);
            if (tree == null) {
                return text;
            }
            final List<XPathTrees.Replacement> calls = new ArrayList<>();
            for (final XPathNode node : tree.walk()) {
                final XsltReading.Function function = "call".equals(node.symbol())
                        ? reading.functions().get(node.valueText())
                        : null;
                if (function != null && function.params().size() == node.size()) {
                    final Map<String, String> bound = new LinkedHashMap<>();
                    for (int i = 0; i < node.size(); i++) {
                        bound.put(function.params().get(i), node.get(i).text());
                    }
                    calls.add(new XPathTrees.Replacement(node, "(" + XsltReader.resolve(function.body(), bound,
                            parser) + ")"));
                }
            }
            if (calls.isEmpty()) {
                break;
            }
            text = XPathTrees.splice(text, calls);
        }
        return text;
    }

    /// @param given An expression.
    /// @return It as it reads in a regenerated XSLT: its stylesheet variables written in, and JSON read through
    /// json-to-xml() (the generator puts its guarded helper back).
    String portable(final String given) {
        String text = given;
        XPathNode tree = XsltReader.parseOrNull(text, parser);
        if (tree != null) {
            final List<XPathTrees.Replacement> maps = new ArrayList<>();
            for (final XPathNode variable : XsltReader.variables(tree)) {
                final Map<String, String> map = reading.maps().get(variable.valueText());
                if (map != null) {
                    final List<String> entries = new ArrayList<>();
                    map.forEach((key, value) -> entries.add(XPathText.literal(key) + ": " + XPathText.literal(value)));
                    maps.add(new XPathTrees.Replacement(variable, "map{" + String.join(", ", entries) + "}"));
                }
            }
            if (!maps.isEmpty()) {
                text = XPathTrees.splice(text, maps);
            }
        }
        text = XsltReader.resolve(text, reading.globals(), parser);
        tree = XsltReader.parseOrNull(text, parser);
        if (tree != null) {
            final List<XPathTrees.Replacement> helper = new ArrayList<>();
            for (final XPathNode node : tree.walk()) {
                if ("call".equals(node.symbol()) && "mcp:json-to-xml".equals(node.value())) {
                    helper.add(new XPathTrees.Replacement(node, node.text().substring("mcp:".length())));
                }
            }
            if (!helper.isEmpty()) {
                text = XPathTrees.splice(text, helper);
            }
        }
        return text;
    }

    private static Map<String, String> textTests() {
        final Map<String, String> out = new LinkedHashMap<>();
        out.put("matches", "matches");
        out.put("starts with", "starts_with");
        out.put("contains", "contains");
        return Collections.unmodifiableMap(out);
    }

    // --- conditions -----------------------------------------------------------------------------------------------

    /// @param test A rule's test.
    /// @return Its conditions, and whether any had to be kept as the expression itself.
    Conditions conditions(final String test) {
        final XPathNode tree = XsltReader.parseOrNull(test, parser);
        if (tree == null) {
            final Map<String, Object> raw = new LinkedHashMap<>();
            raw.put("xpath", "self::*[" + test + "]");
            raw.put("present", true);
            return new Conditions(List.of(raw), true);
        }
        final List<Map<String, Object>> out = new ArrayList<>();
        boolean raw = false;
        for (final XPathNode part : XPathTrees.terms(tree, "and")) {
            final XPathNode negated = call(part, "not");
            final XPathNode body = negated != null
                    ? XPathTrees.unbracketed(negated)
                    : part;
            Map<String, Object> found = comparison(body);
            if (found != null && negated != null) {
                // not(test): the test must not hold.
                found.put("not", true);
            }
            if (found == null || found.isEmpty()) {
                final XPathNode called = call(body, "exists", "normalize-space");
                final XPathNode inner = XsltReader.truthy(called)
                        ? called
                        : body;
                final String field = fieldOf(inner);
                if (XsltReader.truthy(field)) {
                    found = new LinkedHashMap<>();
                    found.put("field", fieldOf(inner));
                    found.put("present", negated == null);
                }
            }
            if ((found == null || found.isEmpty()) && byHand()) {
                // Written by hand: kept as written, as a test of its truth. A present test of the record
                // (self::*[...]) is false for a record of no text of its own (records:2's, an XML element of
                // attributes), the generator's present test reading its text (found reading XSLTs written by hand,
                // 2026-11-24).
                found = new LinkedHashMap<>();
                found.put("xpath", "string(boolean(" + portable(part.text()) + "))");
                found.put("equals", "true");
                raw = true;
            } else if (found == null || found.isEmpty()) {
                found = new LinkedHashMap<>();
                found.put("xpath", "self::*[" + portable(part.text()) + "]");
                found.put("present", true);
                raw = true;
            } else if (found.containsKey("xpath")) {
                raw = true;
            }
            out.add(found);
        }
        return new Conditions(out, raw);
    }

    // A condition on one field: equal to a value (equalsText), one of several (oneOfText, its values in brackets),
    // matching a regex, or in a dictionary.
    private Map<String, Object> comparison(final XPathNode node) {
        XPathMatch match = unify("in dictionary", node);
        if (match != null && XsltReader.truthy(fieldOf(match.expr(1)))
            && dictionaries.containsKey(match.expr(2).valueText())) {
            return entry("field", fieldOf(match.expr(1)), "in_dictionary",
                    dictionaries.get(match.expr(2).valueText()).getFirst());
        }
        for (final Map.Entry<String, String> test : TEXT_TESTS.entrySet()) {
            match = unify(test.getKey(), node);
            if (match != null && XsltReader.truthy(fieldOf(match.expr(1)))) {
                return entry("field", fieldOf(match.expr(1)), test.getValue(), match.string(1));
            }
            if (match != null && byHand() && subject(match.expr(1)) != null) {
                return entry("xpath", subject(match.expr(1)), test.getValue(), match.string(1));
            }
        }
        // equalsText and oneOfText differ only by the brackets around the values: told apart as written.
        final XPathNode written = XPathTrees.unbracketed(node);
        final boolean bracketed = "=".equals(written.symbol()) && written.size() == 2
                                  && "(".equals(written.get(1).symbol());
        match = bracketed
                ? null
                : unify("equals", node);
        if (match != null && XsltReader.truthy(fieldOf(match.expr(1)))) {
            return entry("field", fieldOf(match.expr(1)), "equals", match.string(1));
        }
        if (match != null && byHand() && subject(match.expr(1)) != null) {
            // Written by hand: a value no field reads (an attribute of plain XML, say, or a call), compared as written.
            return entry("xpath", subject(match.expr(1)), "equals", match.string(1));
        }
        final KeysListed keys = keysListed(node);
        if (keys != null && XsltReader.truthy(fieldOf(keys.input()))) {
            return entry("field", fieldOf(keys.input()), "one_of", keys.listed());
        }
        return null;
    }

    // Whether the XSLT was written by hand (HandLayouts laid it out): its tests are read as the generator would write
    // them, the generator's own XSLTs read as before.
    private boolean byHand() {
        return reading.notes().stream().anyMatch(note -> note.startsWith(HandLayouts.HAND));
    }

    // What a test compares, as an xpath condition's input: a path of the record (or a call of one), never a
    // variable left unresolved or a literal; null when it is neither.
    private String subject(final XPathNode node) {
        final String text = node.text();
        if (text == null || text.isBlank() || text.contains("$") || text.startsWith("'") || text.startsWith("\"")
            || text.startsWith("/")) {
            return null;
        }
        return portable(text);
    }

    // name(x): x as written, when node is a call of one of these functions with one argument.
    private static XPathNode call(final XPathNode node, final String... names) {
        final XPathNode top = XPathTrees.unbracketed(node);
        if ("call".equals(top.symbol()) && List.of(names).contains(top.valueText()) && top.size() == 1) {
            return top.get(0);
        }
        return null;
    }

    private static Map<String, Object> entry(final String key, final Object value) {
        final Map<String, Object> out = new LinkedHashMap<>();
        out.put(key, value);
        return out;
    }

    private static Map<String, Object> entry(final String key, final Object value, final String other,
                                             final Object otherValue) {
        final Map<String, Object> out = entry(key, value);
        out.put(other, otherValue);
        return out;
    }


    // --------------------------------------------------------------------------------


    /// An entry read, and whether it is kept as the expression itself (an xpath entry).
    ///
    /// @param json The entry, as JSON-like values.
    /// @param raw  Whether it is an xpath entry: not read as an idiom.
    record Entry(Map<String, Object> json, boolean raw) {

    }


    // --------------------------------------------------------------------------------


    /// A rule's conditions read, and whether any is kept as the expression itself.
    ///
    /// @param when The conditions, as JSON-like values.
    /// @param raw  Whether any is an xpath condition: not read as an idiom.
    record Conditions(List<Map<String, Object>> when, boolean raw) {

    }


    // --------------------------------------------------------------------------------


    private record KeysListed(XPathNode input, List<String> listed) {

    }
}

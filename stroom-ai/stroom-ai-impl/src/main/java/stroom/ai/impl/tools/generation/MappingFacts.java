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
import stroom.ai.impl.tools.validation.XmlTrees;

import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.TreeSet;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Collectors;
import java.util.stream.Stream;

/// What a translation mapping says, as the generator, checks and documentation work it out: the action element a rule
/// writes, which rules are kept as Unknown, what the xpaths read and call, and a mapping's mistakes the schema can't
/// catch (a function call given as a field, a time pattern Java would refuse).
public final class MappingFacts {

    /// The XML Schema instance namespace.
    public static final String XSI = "http://www.w3.org/2001/XMLSchema-instance";
    /// The XML Schema namespace.
    public static final String XS = "http://www.w3.org/2001/XMLSchema";
    /// The XPath functions namespace.
    public static final String FN = "http://www.w3.org/2005/xpath-functions";
    /// The XPath map functions namespace.
    public static final String MAP_NS = "http://www.w3.org/2005/xpath-functions/map";
    /// The namespace of the generated XSLT's own functions (`mcp:`).
    public static final String MCP_NS = "stroom-mcp:functions";
    /// Prefixes the generated XSLT binds itself, or XPath's own: a functions entry may not rebind one to another
    /// namespace.
    public static final Map<String, String> KNOWN_PREFIXES = knownPrefixes();
    /// Why a field name that is an expression isn't a field ([#functionCall(String)]).
    public static final String EXPRESSION = "is an expression, not an input field: give it as xpath (an XPath "
                                            + "expression on the record) instead, or name the input field itself.";
    /// A prefixed function call in an xpath: its prefix is the first group.
    public static final Pattern FUNCTION_PREFIX = Pattern.compile(
            "(?<![\\w.:$@-])([A-Za-z_][\\w.-]*):[A-Za-z_][\\w.-]*\\s*\\(", Pattern.UNICODE_CHARACTER_CLASS);

    private static final Pattern CALL = Pattern.compile("^\\s*(?:[A-Za-z_][\\w.-]*:)?([A-Za-z_][\\w.-]*)\\s*\\(",
            Pattern.UNICODE_CHARACTER_CLASS);
    // A name, one bare word in parentheses and nothing after: a W3C extended log's cs(User-Agent) as much as a call
    // of a function on a field (lower-case(user)); a field when the name is no function XPath has.
    private static final Pattern NAMED_LIKE_CALL = Pattern.compile("^([A-Za-z_][\\w.-]*)\\([\\w.-]+\\)$",
            Pattern.UNICODE_CHARACTER_CLASS);
    private static final Set<String> TEXT_FUNCTIONS = Set.of("extract", "regex", "match", "matches", "replace",
            "substring", "substring-before", "substring-after", "analyze-string", "tokenize");
    private static final List<String> NOT_ACTION = List.of("TypeId", "Description", "Classification", "Purpose");
    private static final Pattern LITERALS = Pattern.compile("'[^']*'|\"[^\"]*\"");
    private static final Pattern BOUND_VARIABLE = Pattern.compile("\\b(?:for|let|some|every)\\s+\\$([\\w.-]+)",
            Pattern.UNICODE_CHARACTER_CLASS);
    private static final Pattern VARIABLE = Pattern.compile("\\$([A-Za-z_][\\w.-]*)", Pattern.UNICODE_CHARACTER_CLASS);
    private static final Pattern LAST_WORD = Pattern.compile("([\\w.-]+)$", Pattern.UNICODE_CHARACTER_CLASS);
    private static final Pattern ROOTED = Pattern.compile("/+(?:[^\\s,()\\[\\]]|\\[[^\\[\\]]*\\])*",
            Pattern.UNICODE_CHARACTER_CLASS);
    // The words after which a `/` starts a path: XPath's word operators (XPathTreeParser's), and the keywords a
    // clause ends with.
    private static final Set<String> OPERATORS = Stream.concat(XPathTreeParser.WORD_OPERATORS.stream(),
            Stream.of("return", "then", "else", "in", "satisfies")).collect(Collectors.toUnmodifiableSet());
    // The fields entry's keys that may lose the value it reads ([#keepsOriginal(Map)]).
    private static final String TRANSFORM = "transform";
    private static final String MAP = "map";
    private static final Pattern CALL_START = Pattern.compile("[\\w:.-]+\\(", Pattern.UNICODE_CHARACTER_CLASS);
    // Pattern letters of Java's SimpleDateFormat and DateTimeFormatter; any other letter must be quoted.
    private static final String PATTERN_LETTERS = "GuyDMLdQqYwWEecFaHkKhmsSAnNVzOXxZp";
    // An epoch time described in words rather than named (epoch_s and the like).
    private static final Pattern EPOCH_WORDS = Pattern.compile("\\b(?:epoch|unix)\\b");

    private MappingFacts() {
        // Static only.
    }

    private static Map<String, String> knownPrefixes() {
        final Map<String, String> prefixes = new LinkedHashMap<>();
        prefixes.put("xsl", XmlTrees.XSL);
        prefixes.put("xsi", XSI);
        prefixes.put("xs", XS);
        prefixes.put("stroom", "stroom");
        prefixes.put("fn", FN);
        prefixes.put("map", MAP_NS);
        prefixes.put("array", "http://www.w3.org/2005/xpath-functions/array");
        prefixes.put("math", "http://www.w3.org/2005/xpath-functions/math");
        prefixes.put("mcp", MCP_NS);
        return Collections.unmodifiableMap(prefixes);
    }

    /// Why a field name that is a function call isn't one. A model may give every field as `extract(EventData/Data,
    /// 'Action: \[([^\]]+)\]')`, written into the XSLT as XPath; each step then fails to compile ("Cannot find a
    /// 2-argument function named extract()") until the agent gives up.
    ///
    /// A name that is a word and one bare word in parentheses, with nothing after, whose first word is no function
    /// XPath has, is a field's name, not a call: the W3C extended log format names its header fields so (`cs(Referer)`,
    /// `rs(Content-Type)`), and Data Splitter writes them as they are. Otherwise the draft's own mapping refuses them,
    /// and the agent writes the mapping by hand. A standard function (`lower-case(user)`), a kind test, a constructor,
    /// a text function, a prefixed call or one with anything more in it is still a call. A name so written that no
    /// sample record has (a made-up `lower(x)`) is refused by the sample check instead ([#namedLikeCall(String)]).
    ///
    /// @param name A field name.
    /// @return Why it is no field, or null if it is not a call.
    public static String functionCall(final String name) {
        final Matcher found = CALL.matcher(Objects.requireNonNullElse(name, ""));
        if (!found.lookingAt() || namedLikeCall(name)) {
            return null;
        }
        if (TEXT_FUNCTIONS.contains(found.group(1))) {
            return "is a function call, not an input field. To take values out of a text field with a regular "
                   + "expression, add an entry to the mapping's extract list, {\"field\": \"<the text field>\", "
                   + "\"regex\": \"<one group per value>\", \"names\": [\"<a name per group>\"]}, and use those names "
                   + "as fields.";
        }
        return EXPRESSION;
    }

    /// Whether a name is written like a call of one bare word whose first word is no function XPath has
    /// (`cs(Referer)`, but also a made-up `lower(x)`): [#functionCall(String)] takes it for a field's name, which the
    /// sample check ([stroom.ai.impl.tools.draft.LocalCheck]) looks for in the records, refusing it as an expression
    /// where no record has it.
    ///
    /// @param name A field name.
    /// @return True if it is written so.
    public static boolean namedLikeCall(final String name) {
        final Matcher named = NAMED_LIKE_CALL.matcher(Objects.requireNonNullElse(name, ""));
        if (!named.matches()) {
            return false;
        }
        final String function = named.group(1);
        return !TEXT_FUNCTIONS.contains(function) && !XPathFunctions.isStandard(function)
               && !XPathFunctions.KIND_TESTS.contains(function) && !XPathFunctions.CONSTRUCTORS.contains(function);
    }

    /// @param paths A rule's paths.
    /// @return The action element they write, where the rule's Data goes: `EventDetail/Authenticate`, or
    /// `EventDetail/Network/Permit` (Network's action is an element of its own); null if none.
    public static String actionHome(final List<String> paths) {
        for (final String path : paths) {
            final List<String> parts = ToolText.split(ToolText.strip(path, "/"), "/");
            if (parts.size() >= 3 && "EventDetail".equals(parts.get(0)) && !NOT_ACTION.contains(parts.get(1))) {
                return String.join("/", "Network".equals(parts.get(1)) && parts.size() >= 4
                        ? parts.subList(0, 3)
                        : parts.subList(0, 2));
            }
        }
        return null;
    }

    /// @param mapping A mapping.
    /// @param rule    One of its rules.
    /// @return True if the rule's events get EventDetail/Unknown (its own fields, or the common ones it doesn't
    /// drop).
    public static boolean writesUnknown(final TranslationMapping mapping, final EventRule rule) {
        return rule.fields().stream().anyMatch(MappingFacts::isUnknown)
               || (!rule.drop() && mapping.common().stream().anyMatch(MappingFacts::isUnknown));
    }

    private static boolean isUnknown(final FieldMapping entry) {
        return entry.strippedPath().startsWith("EventDetail/Unknown");
    }

    /// @param mapping A mapping.
    /// @return The rules kept as Unknown: allow_unknown on a rule that writes Unknown (on any other rule it means
    /// nothing).
    public static List<EventRule> keptUnknown(final TranslationMapping mapping) {
        return mapping.events().stream()
                .filter(rule -> rule.allowUnknown() != null && !rule.allowUnknown().isEmpty())
                .filter(rule -> writesUnknown(mapping, rule))
                .toList();
    }

    /// Whether the mapping reads an input field (or a name from extract) anywhere: an output's field, any_of or
    /// lookup key, a condition, an extraction's source, or by name in an xpath (as JSON held in a string is read).
    ///
    /// @param mapping A mapping.
    /// @param name    A field name.
    /// @return True if it reads it.
    public static boolean readsInput(final TranslationMapping mapping, final String name) {
        final List<FieldMapping> entries = mapping.everyEntry();
        final List<Condition> conditions = conditions(mapping);
        final Set<String> names = new HashSet<>();
        for (final FieldMapping entry : entries) {
            names.add(entry.field());
            if (entry.isGroup()) {
                names.addAll(entry.group().forEach().fields());
            }
            if (entry.anyOf() != null) {
                names.addAll(entry.anyOf());
            }
            if (entry.join() != null) {
                names.addAll(entry.join());
            }
            if (entry.lookup() != null) {
                names.addAll(entry.lookup().keyFieldNames());
            }
            if (entry.fillTemplate() != null) {
                names.add(entry.fillTemplate().valuesField());
            }
            // The list a pair or a change reads (otherwise lists read by pairs are said to be read by nothing, their
            // xpaths naming the list's keys one by one).
            if (entry.pair() != null) {
                names.add(entry.pair().list());
            }
            if (entry.change() != null) {
                names.add(entry.change().list());
            }
        }
        conditions.forEach(condition -> names.add(condition.field()));
        mapping.extract().forEach(extraction -> names.add(extraction.field()));
        if (names.contains(name)) {
            return true;
        }
        // An item of an XML name/value list a Data per pair reads (`EventData/Data[@Name='LogonType']`).
        final boolean pairItem = entries.stream()
                .anyMatch(entry -> entry.dataPerPair() && ListPair.nameReadBy(name, entry.pair().list(),
                        entry.pair().nameKey()) != null);
        if (pairItem) {
            return true;
        }
        final List<String> xpaths = new ArrayList<>();
        entries.forEach(entry -> xpaths.add(entry.xpath()));
        entries.stream().filter(entry -> entry.lookup() != null).forEach(entry -> xpaths.add(entry.lookup().xpath()));
        conditions.forEach(condition -> xpaths.add(condition.xpath()));
        mapping.extract().forEach(extraction -> xpaths.add(extraction.xpath()));
        xpaths.add(mapping.forEach());
        // $name too: not a working read (the generator declares no such variable, see variable_reads), but what was
        // meant; otherwise "extract names ['kv'], which nothing reads" is the only word on an xpath of $kv that failed
        // every record.
        final Pattern read = Pattern.compile("['\"]" + Pattern.quote(name) + "['\"]|\\$" + Pattern.quote(name)
                                             + "(?![\\w.-])", Pattern.UNICODE_CHARACTER_CLASS);
        return xpaths.stream().anyMatch(xpath -> xpath != null && !xpath.isEmpty() && read.matcher(xpath).find());
    }

    private static List<Condition> conditions(final TranslationMapping mapping) {
        final List<Condition> out = new ArrayList<>();
        mapping.events().forEach(rule -> out.addAll(rule.when()));
        mapping.dropWhen().forEach(rule -> out.addAll(rule.when()));
        return out;
    }

    /// @param expression An XPath expression.
    /// @return It with its string literals' contents made spaces, at the same length.
    static String blanked(final String expression) {
        final Matcher matcher = LITERALS.matcher(expression);
        final StringBuilder sb = new StringBuilder();
        while (matcher.find()) {
            final String literal = matcher.group();
            matcher.appendReplacement(sb, Matcher.quoteReplacement(literal.charAt(0)
                                                                   + " ".repeat(literal.length() - 2)
                                                                   + literal.charAt(literal.length() - 1)));
        }
        matcher.appendTail(sb);
        return sb.toString();
    }

    /// @param expression An XPath expression.
    /// @param names      Names.
    /// @return The names it reads as variables (`$kv`) without binding them itself (for, let, some, every), in the
    /// order it reads them.
    public static List<String> variableReads(final String expression, final Set<String> names) {
        final String code = blanked(expression);
        final Set<String> bound = new HashSet<>();
        final Matcher binding = BOUND_VARIABLE.matcher(code);
        while (binding.find()) {
            bound.add(binding.group(1));
        }
        final Set<String> read = new LinkedHashSet<>();
        final Matcher variable = VARIABLE.matcher(code);
        while (variable.find()) {
            read.add(variable.group(1));
        }
        return read.stream().filter(name -> names.contains(name) && !bound.contains(name)).toList();
    }

    /// The first path in an XPath expression that starts at the document root (`/x`, `//x`) rather than at the
    /// context node. A `/` after a step (`a/b`, `)/b`, `.//b`) continues a path; at the start, or after an operator,
    /// a bracket or a comma, it starts one. String literals are not read.
    ///
    /// @param expression An XPath expression.
    /// @return The path, or null if it has none.
    public static String rootedPath(final String expression) {
        final String code = blanked(expression);
        for (int at = code.indexOf('/'); at >= 0; at = code.indexOf('/', at + 1)) {
            if (at > 0 && code.charAt(at - 1) == '/') {
                continue;       // the second slash of a //
            }
            final String before = ToolText.rstrip(code.substring(0, at));
            if (startsPath(before)) {
                final Matcher end = ROOTED.matcher(code.substring(at));
                if (end.lookingAt()) {
                    return expression.substring(at, at + end.end());
                }
            }
        }
        return null;
    }

    private static boolean startsPath(final String before) {
        if (before.isEmpty() || "([,|=<>+!{".indexOf(before.charAt(before.length() - 1)) >= 0) {
            return true;
        }
        final Matcher word = LAST_WORD.matcher(before);
        if (!word.find() || !OPERATORS.contains(word.group(1))) {
            return false;
        }
        final int previous = before.length() - word.group(1).length() - 1;
        return previous >= 0 && (before.charAt(previous) == ' ' || before.charAt(previous) == ')');
    }

    /// @param expression An XPath expression.
    /// @return True if it is one function call, such as `concat(a, '-', b)`, which a predicate can follow without
    /// brackets; `a or b` or `x | y` would need them.
    public static boolean isCall(final String expression) {
        final String text = ToolText.strip(expression);
        final Matcher start = CALL_START.matcher(text);
        if (!start.lookingAt()) {
            return false;
        }
        int depth = 0;
        char quote = 0;
        for (int n = start.end() - 1; n < text.length(); n++) {
            final char ch = text.charAt(n);
            if (quote != 0) {
                if (ch == quote) {
                    quote = 0;
                }
            } else if (ch == '\'' || ch == '"') {
                quote = ch;
            } else if (ch == '(') {
                depth++;
            } else if (ch == ')') {
                depth--;
                if (depth == 0) {
                    return n == text.length() - 1;
                }
            }
        }
        return false;
    }

    /// @param mapping A mapping.
    /// @return The function prefixes its xpaths can call: the XSLT's own and those its functions entries bind.
    public static Map<String, String> mappingNamespaces(final TranslationMapping mapping) {
        final Map<String, String> out = new LinkedHashMap<>(KNOWN_PREFIXES);
        mapping.functions().forEach(functions -> out.put(functions.prefix(), functions.namespace()));
        return out;
    }

    /// @param mapping A mapping.
    /// @return Every xpath it gives: fields' and lookups', conditions', extractions', for_each and shared templates'
    /// parameters.
    public static List<String> mappingXpaths(final TranslationMapping mapping) {
        final List<FieldMapping> entries = mapping.everyEntry();
        final List<String> found = new ArrayList<>();
        entries.forEach(entry -> found.add(entry.xpath()));
        entries.stream().filter(entry -> entry.lookup() != null).forEach(entry -> found.add(entry.lookup().xpath()));
        conditions(mapping).forEach(condition -> found.add(condition.xpath()));
        mapping.extract().forEach(extraction -> found.add(extraction.xpath()));
        found.add(mapping.forEach());
        mapping.shared().forEach(template -> found.addAll(template.withParams().values()));
        return found.stream().filter(xpath -> xpath != null && !xpath.isEmpty()).toList();
    }

    /// @param path A path below Event.
    /// @return It with its action element as `*` (Network's own action too): `EventDetail/Network/Deny/Source` is
    /// `EventDetail/Network/*/Source`, `EventDetail/Authenticate/Data` is `EventDetail/*/Data`.
    public static String actionFree(final String path) {
        final List<String> steps = new ArrayList<>(ToolText.split(ToolText.strip(path, "/"), "/"));
        final int at = steps.indexOf("EventDetail");
        if (at < 0 || steps.size() <= at + 1 || NOT_ACTION.contains(steps.get(at + 1))) {
            return path;
        }
        final boolean network = "Network".equals(steps.get(at + 1));
        steps.set(at + 1, network
                ? "Network"
                : "*");
        if (network && steps.size() > at + 2) {
            steps.set(at + 2, "*");
        }
        return String.join("/", steps);
    }

    /// Whether an entry may lose the value it reads on the way to the element, so the field's Data copy is no copy and
    /// is kept beside it: a transform, or a map (several values to one, a default for the values it doesn't name, or
    /// with no default, no element for them: e.g. allow/deny to Permitted true/false, a reset left with none). In a
    /// mapping change, the catalogue's placements and the written-twice warnings alike: a time format, a lookup, a
    /// dictionary or a default alone gives the field's value in the element's terms, and takes its Data copy's place,
    /// as an entry written as it is does.
    ///
    /// @param entry A translation mapping's fields entry (or a catalogue placement), as JSON-like values.
    /// @return True if the element doesn't keep the value whole.
    public static boolean keepsOriginal(final Map<String, ?> entry) {
        final Object given = entry.get(TRANSFORM);
        final boolean transforms = given != null && !(given instanceof final String text && text.isBlank())
                                   && !(given instanceof final Map<?, ?> map && map.isEmpty());
        if (transforms) {
            return true;
        }
        return entry.get(MAP) instanceof final Map<?, ?> map && !map.isEmpty();
    }

    /// As [#keepsOriginal(Map)], for an entry read.
    ///
    /// @param entry A translation mapping's fields entry.
    /// @return True if the element doesn't keep the value whole.
    public static boolean keepsOriginal(final FieldMapping entry) {
        return entry.transform() != null || entry.hasMap();
    }

    /// @param jsonFields The mapping's json_fields.
    /// @param fieldName  A field's name.
    /// @return The longest of the json_fields the field is a key of (its name below it, as [JsonFieldNames]
    /// spells it), or null.
    public static String heldJsonField(final List<String> jsonFields, final String fieldName) {
        if (fieldName == null || jsonFields == null) {
            return null;
        }
        return jsonFields.stream()
                .filter(field -> JsonFieldNames.below(field, fieldName) != null)
                .max(Comparator.comparingInt(String::length))
                .orElse(null);
    }

    /// @param jsonFields The mapping's json_fields.
    /// @param fieldName  A field's name.
    /// @return Every one of the json_fields the field is a key of, the outermost first (`a`, then `a.k`, for
    /// `a.k.x`): a key is read through each in turn, so one unreadable leaves nothing inside it readable. Empty if
    /// none.
    public static List<String> heldJsonFields(final List<String> jsonFields, final String fieldName) {
        if (fieldName == null || jsonFields == null) {
            return List.of();
        }
        return jsonFields.stream()
                .filter(field -> JsonFieldNames.below(field, fieldName) != null)
                .sorted(Comparator.comparingInt(String::length))
                .toList();
    }

    /// The transforms that decode a value a Data Splitter keeps as written (a CSV's doubled quote, key=value's
    /// backslash-escaped quote).
    public static final List<String> UNESCAPES = List.of("unescape_quotes", "unescape_backslashes");

    /// @param mapping   The mapping.
    /// @param fieldName A field's name.
    /// @return The transform decoding the field's values ([#UNESCAPES]) the first of the mapping's entries reading
    /// the field gives it, or null: a condition on the field compares its values so decoded.
    public static String unescapeOf(final TranslationMapping mapping, final String fieldName) {
        if (fieldName == null) {
            return null;
        }
        return unescapes(mapping).get(fieldName);
    }

    /// [#unescapeOf] for every field at once, for what tests many conditions of one mapping.
    ///
    /// @param mapping The mapping.
    /// @return Each field an entry decodes ([#UNESCAPES]), with the transform the first entry reading it gives it.
    public static Map<String, String> unescapes(final TranslationMapping mapping) {
        final Map<String, String> out = new HashMap<>();
        for (final FieldMapping entry : mapping.allEntries()) {
            if (entry.field() != null && entry.transform() != null && UNESCAPES.contains(entry.transform())) {
                out.putIfAbsent(entry.field(), entry.transform());
            }
        }
        return Map.copyOf(out);
    }

    /// The innermost held field a field is read through, of either kind (held values read to a fixed point, JSON in XML
    /// in JSON...): the longer of the json_fields and xml_fields it is below.
    ///
    /// @param jsonFields The mapping's json_fields.
    /// @param xmlFields  The mapping's xml_fields.
    /// @param fieldName  A field's name.
    /// @return The held field and its kind, or null for a field no held field holds.
    public static HeldField heldField(final List<String> jsonFields,
                                      final List<String> xmlFields,
                                      final String fieldName) {
        final String xml = heldXmlField(xmlFields, fieldName);
        final String json = heldJsonField(jsonFields, fieldName);
        if (xml != null && (json == null || xml.length() > json.length())) {
            return new HeldField(xml, true);
        }
        return json == null
                ? null
                : new HeldField(json, false);
    }

    /// What a field of a mapping is (the registry of a record's fields, from which list and pair shapes are read per
    /// kind).
    ///
    /// @param mapping   The mapping.
    /// @param fieldName A field's name.
    /// @return Its kind: a key of the record's own JSON, a key of JSON a field holds, a node of the record's own XML,
    /// a node of XML a field holds, or a field of another input (a Data Splitter's name).
    public static FieldKind fieldKind(final TranslationMapping mapping, final String fieldName) {
        final HeldField held = heldField(mapping.jsonFields(), mapping.xmlFields(), fieldName);
        if (held != null) {
            return held.xml()
                    ? FieldKind.HELD_XML_NODE
                    : FieldKind.HELD_JSON_KEY;
        }
        return switch (mapping.input()) {
            case "json" -> FieldKind.JSON_KEY;
            case "xml", "xml_fragments" -> FieldKind.XML_NODE;
            default -> FieldKind.FIELD;
        };
    }

    /// @param xmlFields The mapping's xml_fields.
    /// @param fieldName A field's name.
    /// @return The longest of the xml_fields the field is a path into (the field, then `/`), or null.
    public static String heldXmlField(final List<String> xmlFields, final String fieldName) {
        if (fieldName == null || xmlFields == null) {
            return null;
        }
        return xmlFields.stream()
                .filter(field -> fieldName.startsWith(field + "/"))
                .max(Comparator.comparingInt(String::length))
                .orElse(null);
    }

    /// @param condition A condition.
    /// @return It as a reader says it: `action = accept`, `type in traffic, event`, `message starts with
    /// 'Request:'`, `eventType isn't Logon` (with not).
    public static String conditionWords(final Condition condition) {
        final String source = (condition.field() != null
                ? condition.field()
                : condition.xpath()) + ("record".equals(condition.scope())
                ? " (of the record)"
                : "");
        final boolean not = condition.not();
        if (condition.equalTo() != null) {
            return source + (not
                    ? " isn't "
                    : " = ") + condition.equalTo();
        }
        if (condition.oneOf() != null) {
            return source + (not
                    ? " isn't any of "
                    : " in ") + String.join(", ", condition.oneOf());
        }
        if (condition.matches() != null) {
            return source + (not
                    ? " doesn't match "
                    : " matches ") + condition.matches();
        }
        if (condition.startsWith() != null) {
            return source + (not
                    ? " doesn't start with "
                    : " starts with ") + XPathText.literal(condition.startsWith());
        }
        if (condition.contains() != null) {
            return source + (not
                    ? " doesn't contain "
                    : " contains ") + XPathText.literal(condition.contains());
        }
        if (condition.inDictionary() != null) {
            return source + (not
                    ? " not in the dictionary "
                    : " in the dictionary ") + condition.inDictionary();
        }
        return source + " " + (Boolean.TRUE.equals(condition.present())
                ? "present"
                : "empty");
    }

    /// @param pattern A Java time pattern.
    /// @return The unquoted letters Java would reject in it (the T in `yyyy-MM-ddTHH:mm:ss`), with the pattern
    /// fixed; for an epoch time described in words (`epoch seconds`), the name to write instead; null if it has
    /// no problem.
    public static String patternProblem(final String pattern) {
        final String epoch = epochName(pattern);
        if (epoch != null) {
            // Otherwise 'epoch seconds' is told to quote its letters, "ep'o'ch sec'o'nds", which isn't a time at all.
            return "time_format " + ToolText.repr(pattern) + " describes an epoch time: write it as " + epoch
                   + " (epoch_s, epoch_ms, epoch_us or epoch_ns for seconds, milli-, micro- or nanoseconds; "
                   + "windows_filetime for Windows FILETIME)";
        }
        boolean quoted = false;
        final Set<String> bad = new TreeSet<>();
        final StringBuilder fixed = new StringBuilder();
        for (final int cp : pattern.codePoints().toArray()) {
            if (cp == '\'') {
                quoted = !quoted;
            } else if (!quoted && Character.isLetter(cp) && PATTERN_LETTERS.indexOf(cp) < 0) {
                bad.add(Character.toString(cp));
                fixed.append('\'').appendCodePoint(cp).append('\'');
                continue;
            }
            fixed.appendCodePoint(cp);
        }
        if (bad.isEmpty()) {
            return null;
        }
        return "time_format " + ToolText.repr(pattern) + " has unquoted letters " + ToolText.list(bad)
               + "; quote them, e.g. " + ToolText.repr(fixed.toString());
    }

    // The epoch time format a pattern describes in words (epoch seconds, unix time in ms), or null.
    private static String epochName(final String pattern) {
        final String words = pattern.strip().toLowerCase(Locale.ROOT);
        if (words.contains("filetime") || words.contains("file time")) {
            return "windows_filetime";
        }
        if (!EPOCH_WORDS.matcher(words).find()) {
            return null;
        }
        if (words.contains("nano") || words.matches(".*\\bns\\b.*")) {
            return "epoch_ns";
        }
        if (words.contains("micro") || words.matches(".*\\bus\\b.*")) {
            return "epoch_us";
        }
        if (words.contains("milli") || words.matches(".*\\bms\\b.*")) {
            return "epoch_ms";
        }
        return "epoch_s";
    }

    /// @param mapping A mapping.
    /// @return The namespace the XSLT reads its input in. XML fragments that declare none take the wrapper's default,
    /// records:2 (fragments read with no namespace select nothing, and every record comes out empty).
    public static String inputNamespace(final TranslationMapping mapping) {
        return switch (mapping.input()) {
            case "xml_fragments" -> mapping.xmlNamespace().isEmpty()
                    ? "records:2"
                    : mapping.xmlNamespace();
            case "data_splitter" -> "records:2";
            case "json" -> "http://www.w3.org/2013/XSL/json";
            default -> mapping.xmlNamespace();
        };
    }


    // --------------------------------------------------------------------------------


    /// A held field a field is read through.
    ///
    /// @param field The held field (one of the json_fields or xml_fields).
    /// @param xml   Whether it holds XML, else JSON.
    public record HeldField(String field, boolean xml) {

    }


    /// What a mapping's field is.
    public enum FieldKind {
        /// A key of the record's own JSON (`event.user`).
        JSON_KEY,
        /// A key of JSON a field holds (`payload.user`, payload in json_fields).
        HELD_JSON_KEY,
        /// A node of the record's own XML (`EventData/Data[@Name='TargetUserName']`).
        XML_NODE,
        /// A node of XML a field holds (`payload/Root/User`, payload in xml_fields).
        HELD_XML_NODE,
        /// A field of another input: a Data Splitter's name, an extracted value.
        FIELD
    }
}

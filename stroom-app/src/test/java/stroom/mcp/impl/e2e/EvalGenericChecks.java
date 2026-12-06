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

package stroom.mcp.impl.e2e;

import stroom.ai.impl.tools.sample.SourceTypeFields;

import org.w3c.dom.Element;
import org.w3c.dom.Node;
import org.w3c.dom.NodeList;

import java.util.ArrayList;
import java.util.BitSet;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/// The checks scored on every build case's Events, whatever the case expects ([EvalScore#scoreEvents]), each a
/// fault seen in testing on 2026-12-01 that no case's own expectations caught. Each finds the events at fault and
/// says a few of them; none fails on events it can't read.
///
/// - [#pathNamedData]: a Data element named by a path or a selector (`EventData/Data/@Name`,
///   `event.EventData//Data`), not by the item's own name.
/// - [#valuesWrittenTwice]: one source node's value written as Data under two Names in one event (a field read
///   twice).
/// - [#unreadPairs]: `k=v` pairs, `[k = v]` brackets or `{k=v,...}` braces left unread in a text some of whose pairs
///   were read (markup's attributes not pairs; a text holding pairs by its shape, not prose quoting one).
/// - [#bodiesWrittenWhole]: a text whose pairs were read into the event written whole as well.
/// - [#repeatedValues]: the values of a repeated item, each in the events the case says.
final class EvalGenericChecks {

    /// The most events (or names) a check names when it fails.
    static final int EXAMPLES = 5;

    private static final String EVT = "event-logging:3";
    private static final String DATA = "Data";
    // A Data Name that is a path or a selector rather than a name.
    private static final Pattern PATH_NAME = Pattern.compile("[/@\\[]");
    // A value too common to say two Names read the same field: short, a small number, or a truth value.
    private static final Pattern TRIVIAL = Pattern.compile("(?i)-?\\d{1,5}(\\.\\d+)?|true|false|yes|no|null|none|n/a");
    private static final int SHORTEST_VALUE = 4;
    // A Name shaped as a path or selector: steps separated by '/' or '.', an attribute or a predicate.
    private static final Pattern PATH_SHAPED = Pattern.compile("[/.@\\[]");
    // A numbered copy's suffix: a separator and digits.
    private static final Pattern COPY_SUFFIX = Pattern.compile("[_\\- ]\\d+$");
    // A selector's predicate, and the name one selects by.
    private static final Pattern PREDICATE = Pattern.compile("\\[[^\\]]*]");
    private static final Pattern SELECTED_NAME = Pattern.compile("\\[@[A-Za-z]+\\s*=\\s*['\"]([^'\"]+)['\"]\\s*]");
    // A path's steps: separated by '/' or '.'; an empty one, of '//', any number of steps.
    private static final Pattern STEP_SEPARATOR = Pattern.compile("[/.]");
    // Markup in a text, raw or escaped: a tag, a processing instruction or a comment. Its attributes are the
    // markup's, not pairs of the text (seen in cases 133 and 143: an EventData element's xmlns and Name, an HTML
    // body's id).
    private static final Pattern MARKUP = Pattern.compile("<!--.*?-->|<[?!/]?[A-Za-z_][\\w:.-]*(?:\\s[^<>]*)?/?>"
                                                          + "|&lt;[?!/]?[A-Za-z_][\\w:.-]*(?:\\s.*?)?/?&gt;",
            Pattern.DOTALL);
    // A key=value pair, its value quoted or up to a space, comma, semicolon, ampersand or closing bracket; the
    // key may be bracketed with spaces round the equals sign (`[Remote ip = 10.0.0.1]`).
    private static final Pattern EQUALS_PAIR = Pattern.compile(
            "([A-Za-z_][\\w.()-]*(?: [A-Za-z_][\\w.()-]*)?)\\s*=\\s*(\"([^\"]*)\"|'([^']*)'|[^\\s,;&\\]}{\"']+)");
    // A JSON member with a plain value.
    private static final Pattern JSON_MEMBER = Pattern.compile(
            "\"([A-Za-z_][\\w.-]*)\"\\s*:\\s*(\"([^\"\\\\]*)\"|-?\\d+(?:\\.\\d+)?|true|false)");
    // An address with a query: one word holding a '?'.
    private static final Pattern ADDRESS = Pattern.compile("\\S*\\?\\S*");
    // The shortest text a body may be.
    private static final int SHORTEST_BODY = 20;
    // The least share of a text's characters (outside its markup, whitespace aside) its pairs cover for the text to
    // hold pairs by its shape: prose quoting a snippet holds a pair or two among its words (seen in cases 56 and 143:
    // a mail body's `"n": 1e3` and `@id='1'`, their '1' some other element's text).
    private static final double PAIRS_SHARE = 0.5;

    private EvalGenericChecks() {
        // Static only.
    }

    /// Data elements named by a path or a selector: a Name holding `/`, `@` or `[` (and so `//`).
    ///
    /// @param events The events.
    /// @return The Names at fault, each once, in the order found.
    static List<String> pathNamedData(final List<Element> events) {
        final Set<String> found = new LinkedHashSet<>();
        for (final Element event : events) {
            for (final Element data : dataElements(event)) {
                final String name = data.getAttribute("Name");
                if (PATH_NAME.matcher(name).find()) {
                    found.add(name);
                }
            }
        }
        return List.copyOf(found);
    }

    /// Values written as Data under two different Names in one event: the same value (not a short or common one)
    /// where the Names are one source node's ([#related]: `EventID` and `event_id`; `src` and `src_2`; a selector and
    /// its alias). Two Names that are two nodes holding the same value (`System/Channel` and
    /// `RenderingInfo/Channel`, `ItemName` and `DatasetName`) aren't the value read twice, however long it is. A
    /// path and a plain name that is its last step are one node only where both Data sit in one element: a plain
    /// name in an element of its own (a repeated item's, the item's `userPrincipalName` in its `Group`) is that
    /// item's field, not the record's path beside the action (`initiatedBy.user.userPrincipalName`) — case 76's
    /// actor adding themselves to a group.
    ///
    /// @param events The events.
    /// @return Each fault, `<TypeId>: <Name> and <Name> = <value>`, each once, in the order found.
    static List<String> valuesWrittenTwice(final List<Element> events) {
        final Set<String> found = new LinkedHashSet<>();
        for (final Element event : events) {
            // Each value's Names, each with the elements holding a Data of that Name and value.
            final Map<String, Map<String, Set<Node>>> namesByValue = new LinkedHashMap<>();
            for (final Element data : dataElements(event)) {
                final String value = data.getAttribute("Value").strip();
                if (value.length() < SHORTEST_VALUE || TRIVIAL.matcher(value).matches()) {
                    continue;
                }
                namesByValue.computeIfAbsent(value, key -> new LinkedHashMap<>())
                        .computeIfAbsent(data.getAttribute("Name"), key -> new LinkedHashSet<>())
                        .add(data.getParentNode());
            }
            namesByValue.forEach((value, parentsByName) -> {
                final List<String> names = List.copyOf(parentsByName.keySet());
                for (int i = 0; i < names.size(); i++) {
                    for (int j = i + 1; j < names.size(); j++) {
                        if (oneSourceField(names.get(i), parentsByName.get(names.get(i)),
                                names.get(j), parentsByName.get(names.get(j)))) {
                            found.add(typeId(event) + ": " + names.get(i) + " and " + names.get(j) + " = "
                                      + shortened(value));
                        }
                    }
                }
            });
        }
        return List.copyOf(found);
    }

    /// Pairs left unread in a body some of whose pairs were read: in a text of the event (an element's own text or
    /// a Data Value) holding `k=v` pairs (quoted, bracketed `[k = v]` or in braces `{k=v,...}`) or JSON members by
    /// its shape ([#shapedPairs]: a JSON object, or pairs covering at least half of it, not prose quoting one), at
    /// least one of which was read, those that weren't. A pair is read when its key is the Name of a Data of the
    /// event (compared without case or punctuation) or its value is some other element's text or Data Value.
    ///
    /// @param events The events.
    /// @return Each fault, `<TypeId>: <key>=<value> in "<text>"`, each once, in the order found.
    static List<String> unreadPairs(final List<Element> events) {
        final Set<String> found = new LinkedHashSet<>();
        for (final Element event : events) {
            final Facts facts = facts(event);
            for (final Text text : facts.texts()) {
                final List<Pair> pairs = shapedPairs(text.value());
                final List<Pair> read = pairs.stream().filter(pair -> facts.reads(pair, text)).toList();
                if (read.isEmpty()) {
                    continue;
                }
                for (final Pair pair : pairs) {
                    if (!read.contains(pair)) {
                        found.add(typeId(event) + ": " + pair.key() + "=" + shortened(pair.value()) + " in \""
                                  + shortened(text.value()) + "\"");
                    }
                }
            }
        }
        return List.copyOf(found);
    }

    /// Bodies written whole beside their parts: a text of the event (an element's own text or a Data Value, 20
    /// characters or more) holding pairs by its shape ([#shapedPairs]), two or more of which were read into the
    /// event elsewhere.
    ///
    /// @param events The events.
    /// @return Each fault, `<TypeId>: <where> "<text>"`, each once, in the order found.
    static List<String> bodiesWrittenWhole(final List<Element> events) {
        final Set<String> found = new LinkedHashSet<>();
        for (final Element event : events) {
            final Facts facts = facts(event);
            for (final Text text : facts.texts()) {
                if (text.value().length() < SHORTEST_BODY) {
                    continue;
                }
                final long read = shapedPairs(text.value()).stream()
                        .filter(pair -> facts.readElsewhere(pair, text))
                        .count();
                if (read >= 2) {
                    found.add(typeId(event) + ": " + text.where() + " \"" + shortened(text.value()) + "\"");
                }
            }
        }
        return List.copyOf(found);
    }

    /// The values of a repeated item the case says the events hold (`expected.repeated_values`: each `select`ing
    /// events as `expected.typed` does, and listing `values` every one of them must hold, as an element's text or a
    /// Data Value; with `name`, as the Value of a Data of that Name): every value of the item, not only its first.
    ///
    /// @param events  The events.
    /// @param entries The case's entries.
    /// @return Each fault: an entry selecting no event, or an event lacking a value.
    static List<String> repeatedValues(final List<Element> events, final List<Map<String, Object>> entries) {
        final List<String> found = new ArrayList<>();
        for (final Map<String, Object> entry : entries) {
            final Map<String, Object> selector = EvalCases.map(entry.get("select"));
            final List<Element> selected = events.stream()
                    .filter(event -> EvalScore.selected(event, selector))
                    .toList();
            if (selected.isEmpty()) {
                found.add("no event selected by " + selector);
                continue;
            }
            final String name = entry.get("name") == null
                    ? null
                    : String.valueOf(entry.get("name"));
            for (final Element event : selected) {
                final Set<String> held = name == null
                        ? allTexts(event)
                        : dataValues(event, name);
                final List<String> missing = EvalCases.strings(entry.get("values")).stream()
                        .filter(value -> !held.contains(value))
                        .toList();
                if (!missing.isEmpty()) {
                    found.add(typeId(event) + " selected by " + selector + " lacks " + (name == null
                            ? ""
                            : "Data '" + name + "' = ") + missing);
                }
            }
        }
        return found;
    }

    /// @param found What a check found.
    /// @return Its first few, for a problem's text.
    static List<String> examples(final List<String> found) {
        return found.subList(0, Math.min(EXAMPLES, found.size()));
    }

    // --------------------------------------------------------------------------------

    // Whether two Names are one source node's: the same name without case, separators or a numbered copy's suffix
    // (`EventID` and `event_id`, `src` and `src_2`); a path or selector whose last name is the other, a plain name
    // (`ad.policyname` and `policyname`, `Data[@Name='IpAddress']` and `IpAddress`), a key of JSON's underscored path
    // among them (`initiatedBy_user_userPrincipalName` and `userPrincipalName`), or its concatenated path
    // (`eventMailboxOwnerUPN` and `MailboxOwnerUPN`); two selectors of one name; or two
    // paths to one node, a `//` standing for any steps (`event.EventData//Data` and `event.EventData/EventData/Data`),
    // not two nodes of one name (`System/Channel` and `RenderingInfo/Channel`). Distinct names that merely hold one
    // another (auditd's `AUID` and `ID`) are not one node's.
    static boolean related(final String name, final String other) {
        final String a = plain(name);
        final String b = plain(other);
        if (a.isEmpty() || b.isEmpty()) {
            return false;
        }
        if (a.equals(b)) {
            return true;
        }
        final boolean aPath = PATH_SHAPED.matcher(name).find();
        final boolean bPath = PATH_SHAPED.matcher(other).find();
        if (aPath && bPath) {
            if (SELECTED_NAME.matcher(name).find() || SELECTED_NAME.matcher(other).find()) {
                return plain(lastName(name)).equals(plain(lastName(other)));
            }
            return oneNode(steps(name), steps(other));
        }
        if (aPath) {
            return plain(lastName(name)).equals(b);
        }
        if (bPath) {
            return plain(lastName(other)).equals(a);
        }
        return underscoredPathOf(name, other) || underscoredPathOf(other, name)
               || concatenatedPathOf(name, other) || concatenatedPathOf(other, name);
    }

    // Whether a Name is a key of JSON's concatenated path whose last keys spell the other Name, its first letter made
    // upper case (`eventMailboxOwnerUPN` and `MailboxOwnerUPN`, `sourceIpAddress` and `ipAddress`): a path's keys are
    // joined in the source's key style, TitleCase and camelCase keys concatenated (decided by the user 2026-12-07). The
    // other Name starts a new word of the path (after a lower-case letter or a digit), so `AUID` doesn't hold `ID`.
    private static boolean concatenatedPathOf(final String path, final String name) {
        final String whole = path.strip();
        final String part = name.strip();
        if (part.isEmpty() || whole.length() <= part.length()) {
            return false;
        }
        final String capitalised = Character.toUpperCase(part.charAt(0)) + part.substring(1);
        final char before = whole.charAt(whole.length() - part.length() - 1);
        return whole.endsWith(capitalised) && (Character.isLowerCase(before) || Character.isDigit(before));
    }

    // Whether a Name is a key of JSON's underscored path whose last keys spell the other Name as it is
    // (`initiatedBy_user_userPrincipalName` and `userPrincipalName`): a key of JSON's Data is named by its path below
    // the field holding the JSON, its keys joined by underscores (decided by the user 2026-12-06), so the underscores
    // stand where a path's dots stood.
    private static boolean underscoredPathOf(final String path, final String name) {
        final String plainName = name.strip();
        return !plainName.isEmpty() && path.strip().length() > plainName.length() + 1
               && path.strip().endsWith("_" + plainName);
    }

    // Whether two Data Names, written in the elements given, read one source field: related Names ([#related]),
    // where a path and a plain name (its last step) share an element. A plain name written in an element of its own
    // is read from that element's item, so it is not the path's node.
    private static boolean oneSourceField(final String name,
                                          final Set<Node> parents,
                                          final String other,
                                          final Set<Node> otherParents) {
        if (!related(name, other)) {
            return false;
        }
        final boolean pathAndPlainName = PATH_SHAPED.matcher(name).find() != PATH_SHAPED.matcher(other).find()
                                         || underscoredPathOf(name, other) || underscoredPathOf(other, name)
                                         || concatenatedPathOf(name, other) || concatenatedPathOf(other, name);
        return !pathAndPlainName || parents.stream().anyMatch(otherParents::contains);
    }

    // Whether two paths' steps reach one node: one's steps, a `//` (an empty step) standing for any number of
    // steps, matching the end of the other's (either may start lower down: `Event/System/Channel` and
    // `System/Channel`).
    private static boolean oneNode(final List<String> path, final List<String> other) {
        return endsAs(path, other) || endsAs(other, path);
    }

    private static boolean endsAs(final List<String> pattern, final List<String> steps) {
        for (int start = 0; start <= steps.size(); start++) {
            if (matchesFrom(pattern, 0, steps, start)) {
                return true;
            }
        }
        return false;
    }

    private static boolean matchesFrom(final List<String> pattern, final int i, final List<String> steps, final int j) {
        if (i == pattern.size()) {
            return j == steps.size();
        }
        if (pattern.get(i).isEmpty()) {
            for (int k = j; k <= steps.size(); k++) {
                if (matchesFrom(pattern, i + 1, steps, k)) {
                    return true;
                }
            }
            return false;
        }
        return j < steps.size() && pattern.get(i).equals(steps.get(j)) && matchesFrom(pattern, i + 1, steps, j + 1);
    }

    // A path's steps, each without case, separators or '@', a `//` one empty step (runs of them one).
    private static List<String> steps(final String path) {
        final List<String> steps = new ArrayList<>();
        for (final String step : STEP_SEPARATOR.split(PREDICATE.matcher(path.strip()).replaceAll(""), -1)) {
            final String plainStep = normalised(step);
            if (!plainStep.isEmpty() || steps.isEmpty() || !steps.getLast().isEmpty()) {
                steps.add(plainStep);
            }
        }
        if (!steps.isEmpty() && steps.getLast().isEmpty()) {
            steps.removeLast();
        }
        return steps;
    }

    // A Name without case, separators or a numbered copy's suffix (`_2`, `-3`, ` 4`).
    private static String plain(final String name) {
        return normalised(COPY_SUFFIX.matcher(name.strip()).replaceFirst(""));
    }

    // A path's or selector's last name: its last step's, or the name its predicate selects by (`Data[@Name='X']`).
    private static String lastName(final String path) {
        final Matcher selected = SELECTED_NAME.matcher(path);
        String last = null;
        while (selected.find()) {
            last = selected.group(1);
        }
        if (last != null) {
            return last;
        }
        final String[] steps = PREDICATE.matcher(path).replaceAll("").split("[/.]");
        for (int i = steps.length - 1; i >= 0; i--) {
            final String step = steps[i].replace("@", "").strip();
            if (!step.isEmpty()) {
                return step;
            }
        }
        return path;
    }

    private static String normalised(final String name) {
        return name.toLowerCase(Locale.ROOT).replaceAll("[^a-z0-9]", "");
    }

    // The pairs a text holds by its shape: a JSON object's members, as the tools read a message held as JSON
    // ([SourceTypeFields#format], from its start); else its pairs where they cover at least half of the text, so
    // that the text is pairs (a k=v body, a trace's bracketed pairs); none in prose that merely quotes a pair or two,
    // whatever other elements its values happen to match.
    private static List<Pair> shapedPairs(final String text) {
        final List<Pair> pairs = pairs(text);
        if (pairs.isEmpty() || isJsonObject(text)) {
            return pairs;
        }
        return pairsShare(text) >= PAIRS_SHARE
                ? pairs
                : List.of();
    }

    // Whether the text is a JSON object from its start, as the tools read a message held as JSON.
    private static boolean isJsonObject(final String text) {
        if (!text.strip().startsWith("{")) {
            return false;
        }
        final SourceTypeFields.Held held = SourceTypeFields.format(text);
        return SourceTypeFields.JSON.equals(held.format()) && !held.failed();
    }

    // The share of the text's characters, outside its markup and whitespace aside, its pairs cover.
    private static double pairsShare(final String given) {
        final String text = MARKUP.matcher(given).replaceAll(" ");
        final BitSet covered = new BitSet(text.length());
        for (final Pattern pattern : List.of(EQUALS_PAIR, JSON_MEMBER)) {
            final Matcher matcher = pattern.matcher(text);
            while (matcher.find()) {
                covered.set(matcher.start(), matcher.end());
            }
        }
        int characters = 0;
        int inPairs = 0;
        for (int i = 0; i < text.length(); i++) {
            if (!Character.isWhitespace(text.charAt(i))) {
                characters++;
                if (covered.get(i)) {
                    inPairs++;
                }
            }
        }
        return characters == 0
                ? 0
                : (double) inPairs / characters;
    }

    // The pairs a text holds: key=value pairs, then JSON members, outside its markup (a tag's attributes are the
    // tag's); none in an address (one word holding a '?': its query is the address's, a value of its own).
    private static List<Pair> pairs(final String given) {
        final List<Pair> pairs = new ArrayList<>();
        if (ADDRESS.matcher(given).matches()) {
            return pairs;
        }
        final String text = MARKUP.matcher(given).replaceAll(" ");
        final Matcher equals = EQUALS_PAIR.matcher(text);
        while (equals.find()) {
            pairs.add(new Pair(equals.group(1).strip(), unquoted(equals.group(2), equals.group(3),
                    equals.group(4))));
        }
        final Matcher json = JSON_MEMBER.matcher(text);
        while (json.find()) {
            pairs.add(new Pair(json.group(1), json.group(3) != null
                    ? json.group(3)
                    : json.group(2)));
        }
        return pairs.stream().filter(pair -> !pair.value().isBlank()).toList();
    }

    private static String unquoted(final String value, final String doubleQuoted, final String singleQuoted) {
        if (doubleQuoted != null) {
            return doubleQuoted;
        }
        return singleQuoted != null
                ? singleQuoted
                : value;
    }

    // What an event holds: its texts (each element's own text, each Data Value, with where it is) and its Data
    // Names.
    private static Facts facts(final Element event) {
        final List<Text> texts = new ArrayList<>();
        final Set<String> names = new LinkedHashSet<>();
        final NodeList all = event.getElementsByTagNameNS(EVT, "*");
        for (int i = 0; i < all.getLength(); i++) {
            final Element element = (Element) all.item(i);
            if (DATA.equals(element.getLocalName())) {
                names.add(normalised(element.getAttribute("Name")));
                final String value = element.getAttribute("Value").strip();
                if (!value.isEmpty()) {
                    texts.add(new Text("Data '" + element.getAttribute("Name") + "'", value));
                }
            } else {
                final String value = directText(element).strip();
                if (!value.isEmpty()) {
                    texts.add(new Text(element.getLocalName(), value));
                }
            }
        }
        return new Facts(texts, names);
    }

    private static List<Element> dataElements(final Element event) {
        final List<Element> data = new ArrayList<>();
        final NodeList all = event.getElementsByTagNameNS(EVT, DATA);
        for (int i = 0; i < all.getLength(); i++) {
            data.add((Element) all.item(i));
        }
        return data;
    }

    private static Set<String> allTexts(final Element event) {
        final Set<String> texts = new LinkedHashSet<>();
        facts(event).texts().forEach(text -> texts.add(text.value()));
        return texts;
    }

    private static Set<String> dataValues(final Element event, final String name) {
        final Set<String> values = new LinkedHashSet<>();
        for (final Element data : dataElements(event)) {
            if (name.equals(data.getAttribute("Name"))) {
                values.add(data.getAttribute("Value").strip());
            }
        }
        return values;
    }

    private static String typeId(final Element event) {
        final NodeList ids = event.getElementsByTagNameNS(EVT, "TypeId");
        return ids.getLength() == 0
                ? "(no TypeId)"
                : ids.item(0).getTextContent().strip();
    }

    // The element's own text before its first child.
    private static String directText(final Element element) {
        final StringBuilder sb = new StringBuilder();
        for (Node node = element.getFirstChild(); node != null && node.getNodeType() != Node.ELEMENT_NODE;
                node = node.getNextSibling()) {
            if (node.getNodeType() == Node.TEXT_NODE || node.getNodeType() == Node.CDATA_SECTION_NODE) {
                sb.append(node.getNodeValue());
            }
        }
        return sb.toString();
    }

    private static String shortened(final String text) {
        final String oneLine = text.replaceAll("\\s+", " ");
        return oneLine.length() > 80
                ? oneLine.substring(0, 80) + "…"
                : oneLine;
    }

    /// A pair in a text.
    ///
    /// @param key   Its key, as written.
    /// @param value Its value, unquoted.
    private record Pair(String key, String value) {

    }

    /// A text of an event.
    ///
    /// @param where The element holding it, or the Data's Name.
    /// @param value The text.
    private record Text(String where, String value) {

    }

    /// What an event holds.
    ///
    /// @param texts Its texts.
    /// @param names Its Data Names, without case or punctuation.
    private record Facts(List<Text> texts, Set<String> names) {

        // A pair is read when its key names a Data of the event, or its value is read elsewhere.
        boolean reads(final Pair pair, final Text in) {
            return names.contains(normalised(pair.key())) || readElsewhere(pair, in);
        }

        // Whether the pair's value is another text of the event, whole.
        boolean readElsewhere(final Pair pair, final Text in) {
            final String value = pair.value().strip();
            return texts.stream().anyMatch(text -> text != in && text.value().equals(value));
        }
    }
}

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
import stroom.ai.impl.tools.sample.FieldNames;
import stroom.ai.impl.tools.sample.PositionalColumns;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.regex.Pattern;
import java.util.stream.Collectors;
import java.util.stream.Stream;

/// A translation mapping: which input field (or constant) goes to which event-logging path, per kind of event,
/// from which [XsltGenerator] writes the translation XSLT. Its JSON is kept in the XSLT doc's description, so its
/// form must stay readable: a mapping saved by any earlier save still reads.
///
/// Read with [#fromJson(Map)], which validates it (with the [MappingError] wording the agent is shown and the model
/// fixtures pin), and turns each pairs entry into an extract entry ([Extraction#pairs()]), each rule's data list into
/// Data entries, a meta entry into the xpath reading it, and Data Names into the style's `data_names`. Written with
/// [#toJson(DumpMode)].
///
/// @param input        What the XSLT reads: `data_splitter`, `json`, `xml` or `xml_fragments`.
/// @param root         Root element to match, or null for the input's default.
/// @param record       Record elements under the root, or null for the input's default.
/// @param xmlNamespace `xml_namespace`: xml and xml_fragments, the records' namespace, if any.
/// @param jsonLayout   `json_layout`: json input only, `array` or `lines`.
/// @param jsonFields   `json_fields`: input fields holding JSON text.
/// @param xmlFields    `xml_fields`: input fields holding XML text.
/// @param wrapperFields `wrapper_fields`: JSON objects (the JSON input's keys, or keys of JSON a field holds) that
///                     wrap the source's own fields: their keys' Data are named from below them, as a key of held
///                     JSON is named from below its holder ([DataNaming], decided by the user 2026-12-07). For
///                     naming only: the keys are read as any other key is.
/// @param dataNameJoin `data_name_join`: how a JSON path's keys are joined into a Data Name, in the source's own key
///                     style ([DataNameJoin], decided by the user 2026-12-07); underscores when not given.
/// @param columns      data_splitter input: the names of a record's unnamed data elements, by position (a
///                     positional Data Splitter's cells, [stroom.ai.impl.tools.sample.PositionalColumns]); "" for a
///                     position not read. The mapping's fields use the names; the XSLT reads `data[n]`.
/// @param pairs        Key/value pairs in a text field; always empty once validated (each becomes an extract
///                     entry, written back as pairs).
/// @param extract      Fields parsed out of text fields with regular expressions, and the pairs entries.
/// @param forEach      `for_each`: when one record holds several events, the field or XPath selecting the items.
/// @param nilValues    `nil_values`: values the source writes for 'none', e.g. `-`.
/// @param dropWhen     `drop_when`: records (items) to leave untranslated, tried before the event rules.
/// @param common       Fields every event gets.
/// @param events       Event kinds, tried in order (at least one).
/// @param unmatched    Records no rule matches: `warn` or `skip`.
/// @param ignoredFields `ignored_fields`: input fields left out of the events on purpose. Any other field a record
///                      has that no rule reads is logged (WARN) once a stream, with its name, so processing reports
///                      what the sample the mapping was drafted from lacked (seen in testing: a field only some
///                      records had was never mapped, and nothing said so). Data Splitter and JSON input only.
/// @param logUnmappedFields `log_unmapped_fields`: whether those fields are logged (default true). Written into the
///                      XSLT as its variable log_unmapped_fields, so it can be turned off in Stroom's editor as well,
///                      and read back from there.
/// @param style        How the XSLT is written.
/// @param imports      Shared XSLTs imported (xsl:import).
/// @param shared       Named templates from shared XSLTs, called in their element's place.
/// @param functions    Shared XSLTs whose xsl:functions the xpaths call.
/// @param module       What makes it one module of an aggregated feed's translation (a source type group's, or the
///                     feed's common module), or null for a whole translation.
/// @param seenSourceTypes `seen_source_types`: a whole translation's, on a feed whose survey confirmed a source
///                     type field: the values seen, a value outside them logged once a stream; null for none.
/// @param rawNames     `raw_names`: json and data_splitter input, the fields read by their names exactly as the
///                     records spell them ([RawName]): where two of a record's names normalise alike, each is read
///                     by its own spelling; every other field is read by its name normalised (decided by the user
///                     2026-12-13).
public record TranslationMapping(String input,
                                 String root,
                                 String record,
                                 String xmlNamespace,
                                 String jsonLayout,
                                 List<String> jsonFields,
                                 List<String> xmlFields,
                                 List<String> wrapperFields,
                                 DataNameJoin dataNameJoin,
                                 List<String> columns,
                                 List<KeyValuePairs> pairs,
                                 List<Extraction> extract,
                                 String forEach,
                                 List<String> nilValues,
                                 List<DropRule> dropWhen,
                                 List<FieldMapping> common,
                                 List<EventRule> events,
                                 String unmatched,
                                 List<String> ignoredFields,
                                 boolean logUnmappedFields,
                                 XsltStyle style,
                                 List<String> imports,
                                 List<SharedTemplate> shared,
                                 List<SharedFunctions> functions,
                                 SourceTypeModule module,
                                 SeenSourceTypes seenSourceTypes,
                                 List<RawName> rawNames) {

    /// The key of the fields read by their names as the records spell them ([#rawNames()]).
    public static final String RAW_NAMES = "raw_names";
    /// The keys of a mapping that say how a record is read, not how it is translated: what conditions are
    /// evaluated over. Used where a reading is kept or checked apart from the rules (the catalogue's reading, a
    /// draft's ways, the inputs' digests); each is read by [#fromJson].
    public static final List<String> READING_KEYS = List.of("input", "root", "record", "xml_namespace", "json_layout",
            "json_fields", "xml_fields", "columns", "pairs", "extract", "nil_values", "for_each");
    /// The kinds of input.
    public static final List<String> INPUTS = List.of("data_splitter", "json", "xml", "xml_fragments");
    // What makes for_each an XPath rather than a field: a predicate, a call, a step or a literal.
    private static final Pattern FOR_EACH_XPATH = Pattern.compile("[\\[(/'\"]");

    /// Fills in the defaults for nulls.
    public TranslationMapping {
        xmlNamespace = Objects.requireNonNullElse(xmlNamespace, "");
        jsonLayout = Objects.requireNonNullElse(jsonLayout, "array");
        jsonFields = copy(jsonFields);
        xmlFields = copy(xmlFields);
        wrapperFields = copy(wrapperFields);
        dataNameJoin = Objects.requireNonNullElse(dataNameJoin, DataNameJoin.UNDERSCORE);
        columns = copy(columns);
        pairs = copy(pairs);
        extract = copy(extract);
        nilValues = copy(nilValues);
        dropWhen = copy(dropWhen);
        common = copy(common);
        events = copy(events);
        unmatched = Objects.requireNonNullElse(unmatched, "warn");
        ignoredFields = copy(ignoredFields);
        style = Objects.requireNonNullElse(style, XsltStyle.DEFAULT);
        imports = copy(imports);
        shared = copy(shared);
        functions = copy(functions);
        rawNames = copy(rawNames);
    }

    /// @param json A mapping as JSON-like values (maps, lists, strings, numbers, booleans and nulls), e.g. as
    ///             kept in an XSLT doc's description.
    /// @return It validated, with the model's own checks.
    /// @throws MappingValidationException if it doesn't validate, with every error found.
    public static TranslationMapping fromJson(final Map<String, Object> json) {
        return parse(json);
    }

    /// @param json A mapping as JSON-like values, which may be anything (an error says what it should be).
    /// @return It validated, with the model's own checks.
    /// @throws MappingValidationException if it doesn't validate, with every error found.
    public static TranslationMapping parse(final Object json) {
        final ModelReader reader = new ModelReader();
        return reader.orThrow("TranslationMapping", read(reader, json, List.of()));
    }

    /// Reads one from JSON-like values: lax types, defaults and the model's own checks, every error collected.
    ///
    /// @param reader The reader, collecting the errors.
    /// @param input  The value given.
    /// @param loc    Where it is.
    /// @return It, or null (with the errors noted) if it doesn't validate.
    static TranslationMapping read(final ModelReader reader, final Object input, final List<Object> loc) {
        final ModelReader.Fields fields = reader.fields(input, loc, "TranslationMapping");
        if (fields == null) {
            return null;
        }
        final String inputKind = fields.requiredLiteral("input", INPUTS);
        final String root = fields.optionalString("root");
        final String record = fields.optionalString("record");
        final String xmlNamespace = fields.string("xml_namespace", "");
        final String jsonLayout = fields.literal("json_layout", "array", List.of("array", "lines"));
        // Record fields named as the tools name them: white space normalised (FieldNames).
        final List<String> jsonFields = fields.fieldNames("json_fields");
        final List<String> xmlFields = fields.fieldNames("xml_fields");
        final List<String> wrapperFields = fields.fieldNames(DataNaming.WRAPPER_FIELDS);
        // How a rule's data list names its Data: by what the fields are (keys of JSON, decided by the user
        // 2026-12-06), and which objects wrap the source's own fields (2026-12-07).
        final DataNameJoin dataNameJoin = DataNameJoin.of(fields.literal(DataNameJoin.KEY,
                DataNameJoin.UNDERSCORE.value(), DataNameJoin.VALUES));
        final DataNaming naming = new DataNaming("json".equals(inputKind), jsonFields, xmlFields, wrapperFields,
                dataNameJoin);
        final TranslationMapping mapping = new TranslationMapping(
                inputKind,
                root,
                record,
                xmlNamespace,
                jsonLayout,
                jsonFields,
                xmlFields,
                wrapperFields,
                dataNameJoin,
                fields.fieldNames("columns"),
                fields.models("pairs", (value, at) -> KeyValuePairs.read(reader, value, at)),
                fields.models("extract", (value, at) -> Extraction.read(reader, value, at)),
                forEachField(fields.optionalString("for_each")),
                fields.strings("nil_values"),
                fields.models("drop_when", (value, at) -> DropRule.read(reader, value, at)),
                fields.models("common", (value, at) -> FieldMapping.read(reader, value, at)),
                fields.requiredModels("events", (value, at) -> EventRule.read(reader, value, at, naming), 1),
                fields.literal("unmatched", "warn", List.of("warn", "skip")),
                fields.fieldNames("ignored_fields"),
                fields.bool("log_unmapped_fields", true),
                fields.model("style", (value, at) -> XsltStyle.read(reader, value, at), XsltStyle.DEFAULT),
                fields.strings("imports"),
                fields.models("shared", (value, at) -> SharedTemplate.read(reader, value, at)),
                fields.models("functions", (value, at) -> SharedFunctions.read(reader, value, at)),
                fields.optionalModel("module", (value, at) -> SourceTypeModule.read(reader, value, at)),
                fields.optionalModel("seen_source_types", (value, at) -> SeenSourceTypes.read(reader, value, at)),
                fields.models(RAW_NAMES, (value, at) -> RawName.read(reader, value, at)));
        if (!fields.ok()) {
            return null;
        }
        final String wrapperProblem = mapping.wrapperProblem();
        if (wrapperProblem != null) {
            fields.valueError(wrapperProblem);
            return null;
        }
        final String columnsProblem = mapping.columnsProblem();
        if (columnsProblem != null) {
            fields.valueError(columnsProblem);
            return null;
        }
        final String catchAllProblem = catchAllProblem(mapping.events);
        if (catchAllProblem != null) {
            fields.valueError(catchAllProblem);
            return null;
        }
        final String pairProblem = mapping.listPairProblem();
        if (pairProblem != null) {
            fields.valueError(pairProblem);
            return null;
        }
        return mapping.withPairsAsExtract().withoutLeadingUnderscores().withDataNamesInStyle().withListsRead()
                .withListPairsExcepted().withListChangesExcepted();
    }

    // for_each's field named as the tools name a record's fields (white space normalised); an XPath as given (its
    // string literals are its own).
    private static String forEachField(final String given) {
        return given == null || FOR_EACH_XPATH.matcher(given).find()
                ? given
                : FieldNames.normalise(given);
    }

    // wrapper_fields name JSON objects: keys of the JSON input, or of JSON a field holds (json_fields); never a field
    // holding JSON as text (json_fields names it), nor XML. Whether each is an object in the records is the sample
    // check's (LocalCheck). Null when they are fine.
    private String wrapperProblem() {
        for (final String wrapper : wrapperFields) {
            final String said = "wrapper_fields '" + wrapper + "'";
            if (wrapper.isBlank()) {
                return "wrapper_fields: a wrapper is a JSON object's field name, not blank";
            }
            if (jsonFields.contains(wrapper)) {
                return said + " holds JSON as text, which json_fields names already: wrapper_fields are JSON "
                       + "objects";
            }
            final MappingFacts.HeldField held = MappingFacts.heldField(jsonFields, xmlFields, wrapper);
            if (xmlFields.contains(wrapper) || (held != null && held.xml())) {
                return said + " is XML: wrapper_fields are JSON objects";
            }
            if (held == null && !"json".equals(input)) {
                return said + " isn't a key of JSON: wrapper_fields are JSON objects, of the json input or of "
                       + "JSON a field holds (json_fields)";
            }
            if (!DataNaming.jsonPath(wrapper)) {
                return said + " is a path into XML or a selector: name the JSON object's field, e.g. 'event'";
            }
        }
        return null;
    }

    // columns name a Data Splitter's unnamed data by position: each a name a field can have, once; "" for a position
    // not read. Null when they are fine.
    private String columnsProblem() {
        if (columns.isEmpty()) {
            return null;
        }
        if (!"data_splitter".equals(input)) {
            return "columns name a Data Splitter's unnamed data by position: for data_splitter input, not " + input;
        }
        final Set<String> seen = new LinkedHashSet<>();
        for (final String name : columns) {
            final String problem = PositionalColumns.nameProblem(name);
            if (problem != null) {
                return "columns: " + problem;
            }
            if (!name.isEmpty() && !seen.add(name)) {
                return "columns: '" + name + "' names two positions";
            }
        }
        return null;
    }

    // A pair (ListPair) or a change (ListChange) reads a list of the JSON input's records, the XML input's, or one in
    // JSON or XML a field holds (decided by the user 2026-12-01: a list's shape is the field's, whatever holds it); a
    // Data Splitter's has no list shape. Null when every pair and change can be read.
    private String listPairProblem() {
        for (final FieldMapping entry : everyEntry()) {
            final ListChange change = entry.change();
            if (change != null && !ListItems.readable(input, listItems(change.list()))) {
                return "'" + entry.path() + "': change reads an old/new list of JSON or XML (the records', or a "
                       + "field's held through json_fields or xml_fields); this mapping's input is " + input
                       + ": read the values with an xpath";
            }
            final ListPair pair = entry.pair();
            if (pair != null && !ListItems.readable(input, listItems(pair.list()))) {
                return "'" + entry.path() + "': pair reads a name/value list of JSON or XML (the records', or a "
                       + "field's held through json_fields or xml_fields); this mapping's input is " + input
                       + ": read the pair with an xpath";
            }
        }
        return null;
    }

    // Where a list field's items are ([ListItems]), or null for the JSON input's own.
    private ListItems listItems(final String list) {
        return ListItems.of(input, jsonFields, xmlFields, list);
    }

    // Each pair and change at the record's level (not a group's field's, whose list is a key of its item) read from
    // where its list is: JSON or XML a field holds, or the XML input's elements.
    private TranslationMapping withListsRead() {
        final boolean any = Stream.concat(common.stream(), events.stream().flatMap(rule -> rule.fields().stream()))
                .anyMatch(entry -> (entry.pair() != null && listItems(entry.pair().list()) != null)
                                   || (entry.change() != null && listItems(entry.change().list()) != null));
        if (!any) {
            return this;
        }
        final List<EventRule> rules = events.stream()
                .map(rule -> rule.withFields(listsRead(rule.fields())))
                .toList();
        return new TranslationMapping(input, root, record, xmlNamespace, jsonLayout, jsonFields, xmlFields,
                wrapperFields, dataNameJoin, columns, pairs,
                extract, forEach, nilValues, dropWhen, listsRead(common), rules, unmatched,
                ignoredFields, logUnmappedFields, style, imports, shared, functions, module, seenSourceTypes,
                rawNames);
    }

    private List<FieldMapping> listsRead(final List<FieldMapping> entries) {
        return entries.stream()
                .map(entry -> {
                    if (entry.pair() != null) {
                        final ListItems items = listItems(entry.pair().list());
                        return items == null
                                ? entry
                                : entry.withPairFrom(items);
                    }
                    if (entry.change() != null) {
                        final ListItems items = listItems(entry.change().list());
                        return items == null
                                ? entry
                                : entry.withChangeFrom(items);
                    }
                    return entry;
                })
                .toList();
    }

    // Each Data per pair (ListPair) without the pairs its event's other entries (its rule's and the common ones)
    // read from the same list by name: each pair written once (decided by the user 2026-11-23).
    private TranslationMapping withListPairsExcepted() {
        final boolean any = Stream.concat(common.stream(), events.stream().flatMap(rule -> rule.fields().stream()))
                .anyMatch(FieldMapping::dataPerPair);
        if (!any) {
            return this;
        }
        final List<EventRule> rules = events.stream()
                .map(rule -> rule.withFields(excepted(rule.fields(), rule.fields())))
                .toList();
        return new TranslationMapping(input, root, record, xmlNamespace, jsonLayout, jsonFields, xmlFields,
                wrapperFields, dataNameJoin, columns, pairs,
                extract, forEach, nilValues, dropWhen, excepted(common, List.of()), rules, unmatched,
                ignoredFields, logUnmappedFields, style, imports, shared, functions, module, seenSourceTypes,
                rawNames);
    }

    // Each Data per property (ListChange) without the properties its event's other entries (its rule's and the common
    // ones, a group's fields too) read from the same list by name: each property written once, in its typed element
    // on both sides (decided by the user 2026-11-23).
    private TranslationMapping withListChangesExcepted() {
        if (everyEntry().stream().noneMatch(FieldMapping::dataPerChange)) {
            return this;
        }
        final List<EventRule> rules = events.stream()
                .map(rule -> {
                    final List<FieldMapping> all = new ArrayList<>(common);
                    all.addAll(rule.fields());
                    return rule.withFields(changesExcepted(rule.fields(), changesRead(all)));
                })
                .toList();
        return new TranslationMapping(input, root, record, xmlNamespace, jsonLayout, jsonFields, xmlFields,
                wrapperFields, dataNameJoin, columns, pairs,
                extract, forEach, nilValues, dropWhen, changesExcepted(common, changesRead(common)), rules, unmatched,
                ignoredFields, logUnmappedFields, style, imports, shared, functions, module, seenSourceTypes,
                rawNames);
    }

    // The properties read by name from each list (ListChange), over the entries and their groups' fields.
    private static Map<String, Set<String>> changesRead(final List<FieldMapping> entries) {
        final Map<String, Set<String>> out = new LinkedHashMap<>();
        FieldGroup.everyEntry(entries).stream()
                .filter(entry -> entry.change() != null && !entry.change().perProperty())
                .forEach(entry -> out.computeIfAbsent(entry.change().list(), ignored -> new LinkedHashSet<>())
                        .add(entry.change().name()));
        return out;
    }

    // The entries, each Data per property (a group's fields' too) without the properties read by name.
    private static List<FieldMapping> changesExcepted(final List<FieldMapping> entries,
                                                      final Map<String, Set<String>> read) {
        return entries.stream()
                .map(entry -> {
                    if (entry.group() != null) {
                        return entry.withGroupFields(changesExcepted(entry.group().fields(), read));
                    }
                    return entry.dataPerChange()
                            ? entry.withChangesExcept(read.getOrDefault(entry.change().list(), Set.of()))
                            : entry;
                })
                .toList();
    }

    private List<FieldMapping> excepted(final List<FieldMapping> entries, final List<FieldMapping> others) {
        final List<FieldMapping> all = new ArrayList<>(common);
        all.addAll(others);
        return entries.stream()
                .map(entry -> {
                    if (!entry.dataPerPair()) {
                        return entry;
                    }
                    final Set<String> read = new LinkedHashSet<>();
                    all.stream()
                            .filter(other -> other.pair() != null && !other.dataPerPair()
                                             && other.pair().list().equals(entry.pair().list()))
                            .forEach(other -> read.add(other.pair().name()));
                    // An XML list's item read by its key (`EventData/Data[@Name='TargetUserName']`), placed there.
                    if (entry.pair().source() != null && entry.pair().source().xml()) {
                        FieldGroup.everyEntry(all).forEach(other -> {
                            final String name = ListPair.nameReadBy(other.field(), entry.pair().list(),
                                    entry.pair().nameKey());
                            if (name != null) {
                                read.add(name);
                            }
                        });
                    }
                    return entry.withPairsExcept(read);
                })
                .toList();
    }

    // The catch-all rule (catch_all) is one at most, and last: it takes what every rule before it leaves. A line
    // format's catch-all (its only conditions on the variant field) is one a format, the last of the rules testing
    // its format's condition; every line format's on the same variant field.
    private static String catchAllProblem(final List<EventRule> events) {
        final List<String> catchAll = events.stream()
                .filter(rule -> rule.catchAll() && rule.variantField() == null)
                .map(EventRule::name)
                .toList();
        if (catchAll.size() > 1) {
            return "Rules " + ToolText.list(catchAll) + " are each marked catch_all: one rule at most takes the "
                   + "records no other rule does";
        }
        if (catchAll.size() == 1 && !events.getLast().name().equals(catchAll.getFirst())) {
            return "Rule " + ToolText.repr(catchAll.getFirst()) + " is marked catch_all but isn't last: the rule for "
                   + "the records no other rule takes goes last";
        }
        final Set<String> variantFields = new LinkedHashSet<>();
        for (int n = 0; n < events.size(); n++) {
            final EventRule rule = events.get(n);
            if (rule.variantField() == null) {
                continue;
            }
            variantFields.add(rule.variantField());
            for (final EventRule after : events.subList(n + 1, events.size())) {
                if (!after.drop() && after.when().containsAll(rule.when())) {
                    return "Rule " + ToolText.repr(rule.name()) + " is marked catch_all but isn't the last of its "
                           + "line format's rules (" + ToolText.repr(after.name()) + " comes after it): a line "
                           + "format's rule for the records no other rule of the format takes goes last of them";
                }
            }
        }
        if (variantFields.size() > 1) {
            return "The line formats' catch_all rules test different fields (" + variantFields.stream()
                    .map(ToolText::repr).collect(Collectors.joining(", ")) + "): each tests the one variant field, "
                   + "its format's value";
        }
        return null;
    }

    // Each pairs entry an extract entry ([Extraction#pairs()]): the generator, the checks and the kept mapping see
    // extract alone, and it is written back as pairs. A text another extraction gives is read after that one.
    private TranslationMapping withPairsAsExtract() {
        if (pairs.isEmpty()) {
            return this;
        }
        return new TranslationMapping(input, root, record, xmlNamespace, jsonLayout, jsonFields, xmlFields,
                wrapperFields, dataNameJoin, columns, List.of(),
                Extraction.withPairs(extract, pairs), forEach, nilValues, dropWhen, common, events, unmatched,
                ignoredFields, logUnmappedFields, style, imports, shared,
                functions, module, seenSourceTypes, rawNames);
    }

    // Data Names without leading underscores (decided by the user 2026-12-02: Stroom's Elasticsearch indexing drops
    // any key starting with _), applied to the mapping itself as the style is: each name dropped to its DataNames
    // name, numbered where that makes another Data's name at the same path (DataNames.inElement), each data_parent's
    // Data too.
    private TranslationMapping withoutLeadingUnderscores() {
        if (everyEntry().stream().noneMatch(TranslationMapping::underscored)) {
            return this;
        }
        final List<EventRule> rules = events.stream()
                .map(rule -> rule.withFields(underscoresDropped(rule.fields())))
                .toList();
        return new TranslationMapping(input, root, record, xmlNamespace, jsonLayout, jsonFields, xmlFields,
                wrapperFields, dataNameJoin, columns, pairs,
                extract, forEach, nilValues, dropWhen, underscoresDropped(common), rules, unmatched,
                ignoredFields, logUnmappedFields, style, imports,
                shared, functions, module, seenSourceTypes, rawNames);
    }

    private static boolean underscored(final FieldMapping entry) {
        return entry.dataName() != null && entry.dataName().startsWith("_")
               || entry.dataParent() != null && Arrays.stream(entry.dataParent().split("/", -1))
                       .anyMatch(name -> name.startsWith("_"));
    }

    // The entries' Data Names dropped, told apart among the Data of one element: those at the same path below the
    // same data_parent.
    private static List<FieldMapping> underscoresDropped(final List<FieldMapping> entries) {
        final Map<String, List<String>> byElement = new LinkedHashMap<>();
        for (final FieldMapping entry : entries) {
            if (entry.dataName() != null && !entry.dataName().isEmpty()) {
                byElement.computeIfAbsent(element(entry), ignored -> new ArrayList<>()).add(entry.dataName());
            }
        }
        final Map<String, Integer> seen = new HashMap<>();
        final List<FieldMapping> out = new ArrayList<>();
        for (final FieldMapping entry : entries) {
            FieldMapping dropped = entry;
            if (entry.dataName() != null && !entry.dataName().isEmpty()) {
                final String element = element(entry);
                final int at = seen.merge(element, 1, Integer::sum) - 1;
                dropped = dropped.withDataName(DataNames.inElement(byElement.get(element), at));
            }
            if (entry.dataParent() != null) {
                dropped = dropped.withDataParent(Arrays.stream(entry.dataParent().split("/", -1))
                        .map(DataNames::dataName)
                        .collect(Collectors.joining("/")));
            }
            if (dropped.isGroup()) {
                dropped = dropped.withGroupFields(underscoresDropped(dropped.group().fields()));
            }
            out.add(dropped);
        }
        return out;
    }

    // The element an entry's Data is written in: its path, below its data_parent's Data.
    private static String element(final FieldMapping entry) {
        return entry.strippedPath() + "|" + (entry.dataParent() == null
                ? ""
                : Arrays.stream(entry.dataParent().split("/", -1))
                        .map(DataNames::dataName)
                        .collect(Collectors.joining("/")));
    }

    // Applied to the mapping itself, so the XSLT, the documentation's tables and the sample checks all use the names
    // the events will hold, and the kept mapping holds them.
    private TranslationMapping withDataNamesInStyle() {
        if ("as_given".equals(style.dataNames())) {
            return this;
        }
        final List<EventRule> rules = events.stream()
                .map(rule -> rule.withFields(namedInStyle(rule.fields())))
                .toList();
        return new TranslationMapping(input, root, record, xmlNamespace, jsonLayout, jsonFields, xmlFields,
                wrapperFields, dataNameJoin, columns, pairs,
                extract, forEach, nilValues, dropWhen, namedInStyle(common), rules, unmatched,
                ignoredFields, logUnmappedFields, style, imports,
                shared, functions, module, seenSourceTypes, rawNames);
    }

    private List<FieldMapping> namedInStyle(final List<FieldMapping> entries) {
        return entries.stream()
                .map(entry -> entry.dataName() == null || entry.dataName().isEmpty()
                        ? entry
                        : entry.withDataName(XsltNames.dataNameIn(entry.dataName(), style.dataNames())))
                .map(this::parentInStyle)
                .map(entry -> entry.isGroup()
                        ? entry.withGroupFields(namedInStyle(entry.group().fields()))
                        : entry)
                .toList();
    }

    // The Data an entry is written in (data_parent) named in the style too, as its own.
    private FieldMapping parentInStyle(final FieldMapping entry) {
        if (entry.dataParent() == null) {
            return entry;
        }
        final String parent = Arrays.stream(entry.dataParent().split("/", -1))
                .map(name -> XsltNames.dataNameIn(name, style.dataNames()))
                .collect(Collectors.joining("/"));
        return entry.withDataParent(parent);
    }

    /// @param events The event rules.
    /// @return This mapping with those rules.
    public TranslationMapping withEvents(final List<EventRule> events) {
        return new TranslationMapping(input, root, record, xmlNamespace, jsonLayout, jsonFields, xmlFields,
                wrapperFields, dataNameJoin, columns, pairs,
                extract, forEach, nilValues, dropWhen, common, events, unmatched,
                ignoredFields, logUnmappedFields, style, imports, shared,
                functions, module, seenSourceTypes, rawNames);
    }

    /// @param ignored The input fields left out of the events on purpose (`ignored_fields`).
    /// @return This mapping with those.
    public TranslationMapping withIgnoredFields(final List<String> ignored) {
        return new TranslationMapping(input, root, record, xmlNamespace, jsonLayout, jsonFields, xmlFields,
                wrapperFields, dataNameJoin, columns, pairs,
                extract, forEach, nilValues, dropWhen, common, events, unmatched, ignored, logUnmappedFields, style,
                imports, shared, functions, module, seenSourceTypes, rawNames);
    }

    /// @param log Whether fields no rule reads are logged.
    /// @return This mapping with that set.
    public TranslationMapping withLogUnmappedFields(final boolean log) {
        return new TranslationMapping(input, root, record, xmlNamespace, jsonLayout, jsonFields, xmlFields,
                wrapperFields, dataNameJoin, columns, pairs,
                extract, forEach, nilValues, dropWhen, common, events, unmatched, ignoredFields, log, style, imports,
                shared, functions, module, seenSourceTypes, rawNames);
    }

    /// @param module The module it is of an aggregated feed's translation, or null for a whole translation.
    /// @return This mapping as that module.
    public TranslationMapping withModule(final SourceTypeModule module) {
        return new TranslationMapping(input, root, record, xmlNamespace, jsonLayout, jsonFields, xmlFields,
                wrapperFields, dataNameJoin, columns, pairs,
                extract, forEach, nilValues, dropWhen, common, events, unmatched, ignoredFields, logUnmappedFields,
                style, imports, shared, functions, module, seenSourceTypes, rawNames);
    }

    /// @param seen The source types the survey saw, for a whole translation, or null for none.
    /// @return This mapping with those.
    public TranslationMapping withSeenSourceTypes(final SeenSourceTypes seen) {
        return new TranslationMapping(input, root, record, xmlNamespace, jsonLayout, jsonFields, xmlFields,
                wrapperFields, dataNameJoin, columns, pairs,
                extract, forEach, nilValues, dropWhen, common, events, unmatched, ignoredFields, logUnmappedFields,
                style, imports, shared, functions, module, seen, rawNames);
    }

    /// @param raw The fields read by their names as the records spell them ([RawName]).
    /// @return This mapping with those.
    public TranslationMapping withRawNames(final List<RawName> raw) {
        return new TranslationMapping(input, root, record, xmlNamespace, jsonLayout, jsonFields, xmlFields,
                wrapperFields, dataNameJoin, columns, pairs,
                extract, forEach, nilValues, dropWhen, common, events, unmatched, ignoredFields, logUnmappedFields,
                style, imports, shared, functions, module, seenSourceTypes, raw);
    }

    /// @param common The fields every event gets.
    /// @param shared The named templates of shared XSLTs called in their element's place.
    /// @return This mapping with those.
    public TranslationMapping withCommonAndShared(final List<FieldMapping> common, final List<SharedTemplate> shared) {
        return new TranslationMapping(input, root, record, xmlNamespace, jsonLayout, jsonFields, xmlFields,
                wrapperFields, dataNameJoin, columns, pairs,
                extract, forEach, nilValues, dropWhen, common, events, unmatched, ignoredFields, logUnmappedFields,
                style, imports, shared, functions, module, seenSourceTypes, rawNames);
    }

    /// @return Every field mapping: the common ones, then each rule's.
    public List<FieldMapping> allEntries() {
        final List<FieldMapping> out = new ArrayList<>(common);
        events.forEach(rule -> out.addAll(rule.fields()));
        return out;
    }

    /// @return Every field mapping, the fields of groups too (at any depth, paths as given: a group's relative to
    /// it), for what reads input fields by name.
    public List<FieldMapping> everyEntry() {
        return FieldGroup.everyEntry(allEntries());
    }

    /// @param mode How to write it.
    /// @return It as JSON, as the mode says, keys in the model's field order; [DumpMode#COMPACT] is the form kept in
    /// a document's description.
    public Map<String, Object> toJson(final DumpMode mode) {
        return mode.builder()
                .put("input", input, null)
                .put("root", root, null)
                .put("record", record, null)
                .put("xml_namespace", xmlNamespace, "")
                .put("json_layout", jsonLayout, "array")
                .put("json_fields", jsonFields, List.of())
                .put("xml_fields", xmlFields, List.of())
                // Added after mappings were first kept: written only when given, so the others are as they were.
                .putIfSet(DataNaming.WRAPPER_FIELDS, wrapperFields.isEmpty()
                        ? null
                        : wrapperFields)
                .putIfSet(DataNameJoin.KEY, dataNameJoin == DataNameJoin.UNDERSCORE
                        ? null
                        : dataNameJoin.value())
                // Added after mappings were first kept: written only when given, so the others are as they were.
                .putIfSet("columns", columns.isEmpty()
                        ? null
                        : columns)
                .models("pairs", Stream.concat(pairs.stream(), extract.stream()
                        .filter(Extraction::isPairs)
                        .map(Extraction::pairs)).toList(), pair -> pair.toJson(mode))
                .models("extract", extract.stream().filter(extraction -> !extraction.isPairs()).toList(),
                        extraction -> extraction.toJson(mode))
                .put("for_each", forEach, null)
                .put("nil_values", nilValues, List.of())
                .models("drop_when", dropWhen, rule -> rule.toJson(mode))
                .models("common", common, entry -> entry.toJson(mode))
                .models("events", events, rule -> rule.toJson(mode))
                .put("unmatched", unmatched, "warn")
                .put("ignored_fields", ignoredFields, List.of())
                .put("log_unmapped_fields", logUnmappedFields, true)
                .model("style", style, XsltStyle.DEFAULT, given -> given.toJson(mode))
                .put("imports", imports, List.of())
                .models("shared", shared, template -> template.toJson(mode))
                .models("functions", functions, function -> function.toJson(mode))
                .putIfSet("module", module == null
                        ? null
                        : module.toJson(mode))
                .putIfSet("seen_source_types", seenSourceTypes == null
                        ? null
                        : seenSourceTypes.toJson(mode))
                // Added after mappings were first kept: written only when given.
                .putIfSet(RAW_NAMES, rawNames.isEmpty()
                        ? null
                        : rawNames.stream().map(raw -> raw.toJson(mode)).toList())
                .build();
    }

    private static <T> List<T> copy(final List<T> list) {
        return List.copyOf(Objects.requireNonNullElse(list, List.of()));
    }
}

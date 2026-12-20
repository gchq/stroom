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
import stroom.ai.impl.tools.sample.HeldText;
import stroom.ai.impl.tools.sample.JsonFieldNames;
import stroom.ai.impl.tools.sample.SourceTypeFields;
import stroom.ai.impl.tools.sample.SourceTypeMeta;
import stroom.ai.impl.tools.sample.SourceTypeReading;
import stroom.ai.impl.tools.sample.SourceTypeRows;
import stroom.ai.impl.tools.sample.SplitterSpec;
import stroom.ai.impl.tools.sample.ToolJson;
import stroom.ai.impl.tools.validation.EventSchema;
import stroom.ai.impl.tools.validation.XmlTrees;
import stroom.util.shared.NullSafe;

import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.IdentityHashMap;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.TreeSet;
import java.util.function.UnaryOperator;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Collectors;

/// Writes an event-logging translation XSLT from a [TranslationMapping], stable to the byte (the golden XSLTs pin it).
///
/// The mapping says which input field (or constant) goes to which event-logging path, per event type. This writes
/// the XSLT: the right input namespace, a template per record that picks the event kind, elements in schema order,
/// time conversion with stroom:format-date, value maps, and guards so empty inputs leave elements out rather than
/// writing empty ones. Each event kind has its own template (by default a template rule with a mode, applied to the
/// record), and elements that come out the same in several kinds (EventTime, EventSource, ...) are written once, in
/// a template of their own, as is a conversion several elements use (an xsl:function). Shared XSLTs are imported for
/// their named templates and functions. A field read several times in a template (in enclosing guards as well as
/// its own element) goes into a variable holding its non-blank values, declared in the rule that uses it, so guards
/// read `$src_ip or $src_port`; one read only by its element stays inline. Value maps shared by several elements,
/// or too long to read as an if, are declared once as xsl:map variables and read with the lookup operator,
/// `$action_to_success?($action)`, which gives nothing rather than an error for an empty input. Names, the layout and
/// these thresholds follow the mapping's [XsltStyle], which a style guide in the AGENTS docs, or the user, can set.
///
/// Mistakes the schema can catch (unknown paths, invalid constants, two alternatives of a choice) come back as
/// problems per mapping entry instead of as XSLT for the model to debug.
public final class XsltGenerator {

    /// The event-logging namespace.
    public static final String EVT = "event-logging:3";
    /// The comment the documentation run puts in each Event, naming the rule that wrote it; never in saved XSLT.
    public static final String RULE_MARK = "stroom-mcp rule: ";
    /// The processing instruction the documentation run writes in each Event, holding the name of the rule that
    /// wrote it: what Stroom's stepping keeps (it drops comments); never in saved XSLT.
    public static final String RULE_INSTRUCTION = "stroom-mcp-rule";
    /// Values listed per element (EventSource table) or per TypeId (Descriptions) in the documentation.
    public static final int DOC_VALUES_SHOWN = 3;
    /// Logged for each record no rule matches (WARN), then the values the rules test: "No event mapping matched
    /// record 5 (action=view | type=)".
    public static final String UNMATCHED = "No event mapping matched record ";
    /// Logged (WARN) once a stream for each field a record has that no rule reads, nor ignored_fields lists: the
    /// line is this, the field's name and [#UNREAD_FIELD_END].
    public static final String UNREAD_FIELD = "No rule reads field ";
    /// The end of an [#UNREAD_FIELD] line.
    public static final String UNREAD_FIELD_END = " (map it, or list it in ignored_fields to leave it out)";
    /// Logged (INFO) for each record a kept-Unknown rule takes; `{rule}` is the rule's name.
    public static final String KEPT_UNKNOWN = "Kept as Unknown by rule '{rule}': record ";
    /// Logged (WARN) where an entry without `repeat` reads several values from its own xpath (a split list, say): the
    /// first is written. The line starts `Several values (n) for <path>, ` and ends with the record's number.
    public static final String SEVERAL_VALUES = "only the first written (repeat: true writes each): record ";
    /// How many of the fields the rules test the log lines carry.
    public static final int LOGGED_FIELDS = 4;
    /// The variable holding the record's number (`stroom:record-no()`), read once for every record.
    public static final String RECORD_NO = "record-no";
    /// What makes the record's number be read for every record: Stroom's split filter queues a location per record
    /// and only moves on when a location function is called, so reading it only for the records the log lines are
    /// written for gave a later record's number, then none once the queue ran over (seen in testing: every
    /// unmatched record of a 160 MB stream logged without a number, so review_coverage found none of them). A
    /// predicate Saxon can't settle without the value, so the variable isn't left unread; it selects nothing.
    public static final String READ_RECORD_NO = "$" + RECORD_NO + "[string(.) = '#']";
    /// The named template that logs a record's fields no rule reads, called by the rules that translate their records:
    /// not a rule's own template, nor a shared one, for those reading an XSLT back.
    public static final String UNREAD_TEMPLATE = "mcp_unread_fields";
    /// The named template that logs a record of a kind, once a stream for each (the rule and the values the rules
    /// test): called by the rules kept as Unknown, and by the catch-all rules (those taking what rules before them
    /// leave), so a whole feed's Unknown records and its kinds no rule names are found from its Error streams.
    public static final String LOG_KIND_TEMPLATE = "mcp_log_kind";
    /// Logged (INFO), once a stream for each kind, for a record a catch-all rule takes; `{rule}` is the rule's name.
    public static final String CAUGHT = "Caught by rule '{rule}': record ";
    /// The XSLT's variable that turns the logging of fields no rule reads on (true(), the default) or off.
    public static final String LOG_UNMAPPED = "log_unmapped_fields";
    /// Logged (WARN) by a source type group for each record whose held field (xml_fields, json_fields) holds text
    /// that doesn't parse (a truncated SOAP body, say), which would otherwise read as empty values, unsaid: the line
    /// is `<group's mode>: <field>`, this, the format, then [#NOT_PARSED_END] and the record's number.
    public static final String NOT_PARSED = " did not parse as ";
    /// The end of a [#NOT_PARSED] line, before the record's number.
    public static final String NOT_PARSED_END = " (truncated, or not that format): its values are left out: record ";
    /// What a source type group's XSLT generated before 2026-11-15 logged (INFO), once a document, for the records it
    /// passed over: this, the count, then [#PASSED_OVER_END]. No longer written: a line a document made Stroom write an
    /// Error stream for every raw stream each group processed. The build tools tell the records passed over from the
    /// feed's registry instead; the line is still taken out of what older XSLTs log, never counted as a fault.
    public static final String PASSED_OVER = "Passed over ";
    /// The end of a [#PASSED_OVER] line.
    public static final String PASSED_OVER_END = " record(s) not of this group's source types";
    /// Logged (INFO) by a whole translation of a feed whose survey confirmed a source type field (its mapping's
    /// `seen_source_types`), once a stream for each value of the field none seen matches: this, the value,
    /// [#UNSEEN_SOURCE_TYPE_IN], the field, then [#UNSEEN_SOURCE_TYPE_END]. A prompt to survey the feed again, not a
    /// fault: the records are translated by the rules as any other.
    public static final String UNSEEN_SOURCE_TYPE = "New source type '";
    /// What follows the value in an [#UNSEEN_SOURCE_TYPE] line, before the field.
    public static final String UNSEEN_SOURCE_TYPE_IN = "' in ";
    /// The end of an [#UNSEEN_SOURCE_TYPE] line.
    public static final String UNSEEN_SOURCE_TYPE_END = ", not seen when this feed was surveyed: survey the feed "
                                                        + "again to cover it";
    /// How a rule's warning that required elements are left out when their inputs are empty goes on after its list.
    static final String REQUIRED_LEFT_OUT = " are left out when their input fields are empty, which makes the "
                                            + "event invalid.";
    private static final Pattern REQUIRED_LEFT_OUT_WARNING = Pattern.compile(
            "^\\[([^\\]]+)\\] required \\[('[^\\]]*')\\](" + Pattern.quote(REQUIRED_LEFT_OUT) + ".*)$",
            Pattern.DOTALL);
    // The rule the common module's parts are written from: the wrapper's entries alone.
    private static final String COMMON_RULE = "common";
    // The attributes a variable is read in, and a read of one: $ and the name characters after it (as a variable's
    // pattern in tidyVariables reads them).
    private static final List<String> READ_ATTRIBUTES = List.of("test", "select", "Value");
    private static final Pattern NAME_READ = Pattern.compile("\\$([\\w.-]+)", Pattern.UNICODE_CHARACTER_CLASS);
    private static final Pattern NAME_CHARACTERS = Pattern.compile("[\\w.-]+", Pattern.UNICODE_CHARACTER_CLASS);
    // The field names a template's xpaths read, Data Splitter's and JSON's: data[@name='x'], *[@key='x'].
    // The transform giving a user's domain.
    private static final String DOMAIN = "domain";
    private static final Pattern DATA_NAME_READ = Pattern.compile("@name\\)?\\s*=\\s*(['\"])([^'\"]+)\\1");
    // What a JSON field's path is followed by in the paths of the fields below it (JsonFieldNames).
    private static final List<String> JSON_BELOW = List.of(".", "['");
    // What a Data Splitter's data's path is followed by in the paths of the data inside it.
    private static final List<String> DATA_BELOW = List.of("/");
    private static final Pattern JSON_KEY_READ = Pattern.compile("@key\\)?\\s*=\\s*(['\"])([^'\"]+)\\1");
    /// A json-to-xml call in a mapping's xpath (bare, fn: or stroom:), read through the guarded mcp:json-to-xml.
    public static final Pattern JSON_CALL = Pattern.compile("(?<![\\w:-])(?:fn:|stroom:)?json-to-xml\\(",
            Pattern.UNICODE_CHARACTER_CLASS);
    /// The JSONParser's records: an array's maps, with or without the parser's root map (addRootObject) around the
    /// array; or, for JSON lines, the maps the parser's root map wraps the top-level objects in.
    public static final Map<String, String> JSON_RECORDS = Map.of("array", "/array/map | /map/array/map",
            "lines", "/map/map");
    /// The guarded json-to-xml: an empty value, or one that isn't JSON, gives nothing rather than stopping the
    /// pipeline ("empty sequence" fatal errors, seen in a test environment). JSON encoded twice (a JSON string whose
    /// text is a JSON object or array) is read again, so its keys are read as any JSON's.
    public static final String SAFE_JSON = "<xsl:function xmlns:xsl=\"" + XmlTrees.XSL + "\" xmlns:mcp=\""
                                           + MappingFacts.MCP_NS + "\" name=\"mcp:json-to-xml\" as=\"node()?\">"
                                           + "<xsl:param name=\"text\" as=\"item()*\"/>"
                                           + "<xsl:variable name=\"json\" select=\"string(($text)[1])\"/>"
                                           + "<xsl:if test=\"normalize-space($json)\"><xsl:try>"
                                           + "<xsl:variable name=\"parsed\" select=\"json-to-xml($json)\"/>"
                                           + "<xsl:sequence select=\"if ($parsed/*[local-name() = 'string'] and "
                                           + "matches($parsed/*, '^\\s*[\\[{]')) then mcp:json-to-xml(string("
                                           + "$parsed/*)) else $parsed\"/><xsl:catch/></xsl:try></xsl:if>"
                                           + "</xsl:function>";
    /// XML held in a field, read safely: an empty value, or one that isn't XML, gives nothing rather than stopping
    /// the pipeline. Fragments with no single root (`<A>1</A><B>2</B>`) are read as fragments (parse-xml-fragment),
    /// each at the top of the document, as the tools read them.
    public static final String SAFE_XML = "<xsl:function xmlns:xsl=\"" + XmlTrees.XSL + "\" xmlns:mcp=\""
                                          + MappingFacts.MCP_NS + "\" name=\"mcp:parse-xml\" as=\"node()?\">"
                                          + "<xsl:param name=\"text\" as=\"item()*\"/>"
                                          + "<xsl:variable name=\"xml\" select=\"string(($text)[1])\"/>"
                                          + "<xsl:if test=\"starts-with(normalize-space($xml), '&lt;')\"><xsl:try>"
                                          + "<xsl:sequence select=\"parse-xml($xml)\"/><xsl:catch><xsl:try>"
                                          + "<xsl:sequence select=\"parse-xml-fragment($xml)\"/><xsl:catch/>"
                                          + "</xsl:try></xsl:catch></xsl:try></xsl:if></xsl:function>";

    private static final String XSL = XmlTrees.XSL;
    private static final Map<String, String> DEFAULT_ROOT = Map.of("data_splitter", "records", "json", "/",
            "xml_fragments", "/");
    private static final Map<String, String> DEFAULT_RECORD = Map.of("data_splitter", "record");
    private static final Set<String> NO_VARIABLES = Set.of("choose", "apply-templates", "call-template",
            "analyze-string");
    private static final Pattern VARIABLE_ONLY = Pattern.compile("\\$[\\w.-]+", Pattern.UNICODE_CHARACTER_CLASS);
    // A name its key's words joined by _ (Source_IP from 'Source IP: (...)'), in the key's own case or not.
    private static final Pattern SNAKE_KEY = Pattern.compile("[A-Za-z0-9]+(_[A-Za-z0-9]+)*");
    private static final Pattern WORD_KEY = Pattern.compile("[A-Za-z0-9_]+");
    private static final Pattern NOT_ALPHANUMERIC = Pattern.compile("[^A-Za-z0-9]+");
    private static final Pattern FOR_EACH_XPATH = Pattern.compile("[/\\[(*@$]");
    private static final Pattern EQUALS_AFTER = Pattern.compile("\\s*!?=", Pattern.UNICODE_CHARACTER_CLASS);
    // The scope of an input read from a group's item: an expression of the loop's variables, read where it is.
    private static final String ITEM_SCOPE = "mcp-group-item";
    // A split's pieces, trimmed: a short regex over each piece, never one over the whole text.
    private static final String TRIM = XPathText.trimmedText(".");
    // The XSLT's own function writing a record's time zone as Stroom reads one.
    private static final String ZONE_FUNCTION = "zone";
    // The name of the function giving a JSON field's values (XPathText.VALUES_FUNCTION), without its prefix and
    // before a group's mode: no other function of the generator's takes it.
    private static final String VALUES_NAME = XPathText.VALUES_FUNCTION.substring("mcp:".length());
    private static final Map<String, String> EPOCH_FUNCTIONS = Map.of("epoch_ms", "from-epoch-ms",
            "epoch_s", "from-epoch-s", "epoch_us", "from-epoch-us", "epoch_ns", "from-epoch-ns",
            "windows_filetime", "from-filetime");

    private final TranslationMapping m;
    private final EventSchema schema;
    private final boolean markRules;
    private final XsltStyle style;
    private final List<String> problems = new ArrayList<>();
    private final List<String> warnings = new ArrayList<>();
    private final EventTrees eventTrees;
    // selector -> variable name, the same in every template
    private final Map<String, String> names = new LinkedHashMap<>();
    // those holding an xpath entry rather than a field
    private final Set<String> xpathNames = new HashSet<>();
    // variables the template being written uses: name -> select
    private Map<String, String> scope = new LinkedHashMap<>();
    // value map items -> name of the stylesheet variable holding it
    private final Map<List<List<String>>, String> maps = new LinkedHashMap<>();
    // Fields an extraction parses out of a text field: name -> (extraction, capture group). Each extraction's
    // analyze-string() result is held in a variable (parts) declared ahead of the fields read from it.
    private final Map<String, Derived> derived = new LinkedHashMap<>();
    private final Map<Extraction, String> parts = new IdentityHashMap<>();
    private final Set<String> keep = new LinkedHashSet<>();
    // variables holding text an extraction reads
    private final Set<String> extractedTexts = new HashSet<>();
    // Dictionary docs read at run time: (name, 'map' for key=value lines, 'set' for a list) -> variable.
    private final Map<List<String>, String> dicts = new LinkedHashMap<>();
    private final Set<String> referenceMaps = new HashSet<>();
    // for_each: the templates run with an item as context; $record (a tunnel parameter) is the record.
    private final boolean itemMode;
    // Whether a rule that translates its records calls the check of fields no rule reads (see warnOfUnreadFields).
    private boolean unreadCalled;
    // Whether a rule calls the template that logs its records' kinds (LOG_KIND_TEMPLATE).
    private boolean logKindCalled;
    private boolean usesRecord;
    // whether log lines give the record's number
    private boolean logsRecordNo;
    private final Set<List<List<String>>> xslMaps = new HashSet<>();
    private final Map<Conversion, String> ownFunctions;
    // The functions a filled template or a mask's names are written with, and whether the mapping has either.
    private final RenderXslt render;
    private final boolean fillsTemplates;
    private final boolean namesMasks;
    private final Map<Extraction, Keyed> keyed = new IdentityHashMap<>();
    // The function reading a text's pairs into a map ([PairMap]), where a pairs entry is.
    private final String pairsFunction;
    private final Map<Shape, String> keyedFunctions = new LinkedHashMap<>();
    private final boolean dataFunctionWanted;
    // Whether a time reads its zone from a field or the stream's meta (mcp:zone).
    private final boolean zoneFunctionWanted;
    private final String dataFunction;
    private boolean dataFunctionUsed;
    // Whether a condition reads a JSON field's values through mcp:values, declared then; and its name, with its
    // prefix (a group's its mode first).
    private boolean valuesFunctionUsed;
    private final String valuesFunction;
    // The functions writing an old/new list's property values as Data (ChangeData), where a Data per property is.
    private final boolean changeFunctionWanted;
    private final String changeFunction;
    private final String changeNodeFunction;
    // The function naming a Data among those of its element (leading underscores dropped, 2026-12-02), where a Data
    // per pair or per property is, and the variables holding the items those Data are written from.
    private final boolean dataNameFunctionWanted;
    private final String dataNameFunction;
    private final String pairItems;
    private final String changeItems;
    // Every name a Data per pair's or per property's items variable is given ([#itemsVariable]).
    private final Set<String> itemsVariables = new HashSet<>();
    private final Map<List<String>, List<Run>> dataPlans = new HashMap<>();
    private final Map<List<String>, String> dataTemplates = new HashMap<>();
    private final Map<FieldMapping, String> tokenCache = new IdentityHashMap<>();
    private final Map<EventNode, String> keys = new IdentityHashMap<>();
    private final Set<String> shared = new HashSet<>();
    private final Map<String, List<String>> users = new HashMap<>();
    private final Map<String, NamedTemplate> templates = new LinkedHashMap<>();
    private final Map<List<String>, List<String>> dataUsers = new HashMap<>();
    private final Map<String, String> ruleNames = new LinkedHashMap<>();
    private final List<RuleTemplate> ruleTemplates = new ArrayList<>();
    private final List<Map<String, Object>> summary = new ArrayList<>();
    private int repeatTokens;
    // The groups whose loops are being written (or checked), innermost last: what their fields' item reads read.
    private final List<Frame> frames = new ArrayList<>();
    // A group's item (and a zip's list) -> the variable holding it in the group's loop, one name for the stylesheet.
    private final Map<String, String> loopNames = new HashMap<>();
    // Record-level inputs a group's loop reads, held in variables declared outside the loop: selector -> name.
    private final Map<String, String> groupInputs = new HashMap<>();
    // The namespace the Events are written in: the schema's, event-logging:3 or an environment's fork's.
    private final String ns;
    // A source type group's or the common module's: what it is, the prefix of every name it declares, and the shared
    // calls that are the common module's parts (a rule writing the element itself writes its own).
    private final SourceTypeModule module;
    private final String prefix;
    private final Set<SharedTemplate> commonParts = Collections.newSetFromMap(new IdentityHashMap<>());
    // The common module's default System Name, its System part's parameter's, or null.
    private String systemDefault;

    private XsltGenerator(final TranslationMapping mapping,
                          final EventSchema schema,
                          final boolean markRules,
                          final List<SharedTemplate> commonCalls) {
        this.m = mapping;
        this.module = mapping.module();
        this.prefix = module == null
                ? null
                : XsltNames.styleName(module.mode(), mapping.style().naming());
        this.commonParts.addAll(commonCalls);
        this.schema = schema;
        this.ns = schema == null
                ? EVT
                : schema.namespace();
        this.markRules = markRules;
        this.style = mapping.style();
        this.itemMode = mapping.forEach() != null && !mapping.forEach().isEmpty();
        this.eventTrees = new EventTrees(this, mapping, schema, problems, warnings);
        final String naming = style.naming();
        // Each regex extraction numbered as the mapping's extract list has it, the pairs entries apart.
        int regexes = 0;
        for (final Extraction extraction : mapping.extract()) {
            if (extraction.isPairs()) {
                eventTrees.checkPairs(extraction.pairs());
            } else {
                eventTrees.checkExtraction(regexes++, extraction);
            }
            // Named for what it extracts (srcip_parts), not numbered after its source: seen as body_parts_3, _5,
            // _4 and _6 for four extractions of one field, declared out of order. A pairs entry's map is named for
            // its text (message_pairs).
            final String first = extraction.names().stream().filter(name -> !name.isEmpty()).findFirst().orElse(null);
            final String base = extraction.isPairs()
                    ? XsltNames.styleName(or(extraction.field(), "text") + "-pairs", naming)
                    : XsltNames.styleName(or(first, or(extraction.field(), "text")) + "-parts", naming);
            final String partsName = XsltNames.uniqueName(base, keep, naming);
            parts.put(extraction, partsName);
            keep.add(partsName);
            for (int nr = 1; nr <= extraction.names().size(); nr++) {
                final String name = extraction.names().get(nr - 1);
                if (derived.containsKey(name)) {
                    note(problems, "extract: '" + name + "' is the name of two extracted fields");
                } else if (!name.isEmpty()) {
                    derived.put(name, new Derived(extraction, nr));
                }
            }
        }
        // A value map becomes an xsl:map when several elements use it or it is too long to read as an if.
        final Map<List<List<String>>, Set<String>> paths = new LinkedHashMap<>();
        for (final FieldMapping entry : mapping.allEntries()) {
            if (entry.hasMap()) {
                paths.computeIfAbsent(items(entry), ignored -> new HashSet<>()).add(entry.strippedPath());
            }
        }
        paths.forEach((items, used) -> {
            if (used.size() > 1 || items.size() > style.inlineMapMaxKeys()) {
                xslMaps.add(items);
            }
        });
        // A map keeping the values it doesn't hold is always an xsl:map, read with the input as its fallback.
        mapping.allEntries().stream()
                .filter(entry -> entry.hasMap() && entry.keepUnmapped())
                .forEach(entry -> xslMaps.add(items(entry)));
        eventTrees.checkFunctions();
        eventTrees.checkXpaths(derived.keySet());
        eventTrees.checkReachable();
        this.valuesFunction = "mcp:" + own(VALUES_NAME);
        this.ownFunctions = chooseFunctions();
        chooseKeyed();
        // mcp:data writes a Data entry only when its value is present: one line a Data entry instead of an xsl:if
        // and two reads of the value (seen: 135 of them, 31 KB of a 50 KB translation).
        this.zoneFunctionWanted = mapping.allEntries().stream().anyMatch(entry -> entry.zoneSource() != null);
        this.dataFunctionWanted = "function".equals(style.dataEntries()) && mapping.allEntries().stream()
                .anyMatch(entry -> isSet(entry.dataName()) && entry.value() == null && !entry.isGroup()
                                   && !(entry.hasMap() || entry.defaultValue() != null || entry.transform() != null
                                        || entry.maxLength() != null || isSet(entry.timeFormat())
                                        || entry.repeat()));
        final Set<String> taken = new HashSet<>(ownFunctions.values());
        taken.addAll(keyedFunctions.values());
        taken.add("json-to-xml");
        taken.add(own(VALUES_NAME));
        this.dataFunction = XsltNames.uniqueName(own(XsltNames.styleName("data", naming)), taken, naming);
        taken.add(dataFunction);
        this.changeFunctionWanted = mapping.everyEntry().stream().anyMatch(FieldMapping::dataPerChange);
        this.changeFunction = XsltNames.uniqueName(own(XsltNames.styleName("change-data", naming)), taken, naming);
        taken.add(changeFunction);
        this.changeNodeFunction = XsltNames.uniqueName(own(XsltNames.styleName("change-data-node", naming)), taken,
                naming);
        taken.add(changeNodeFunction);
        this.dataNameFunctionWanted = mapping.everyEntry().stream()
                .anyMatch(entry -> entry.dataPerPair() || entry.dataPerChange());
        this.dataNameFunction = XsltNames.uniqueName(own(XsltNames.styleName("data-name", naming)), taken, naming);
        taken.add(dataNameFunction);
        this.pairsFunction = XsltNames.uniqueName(own(XsltNames.styleName("pairs", naming)), taken, naming);
        this.pairItems = own(XsltNames.styleName("data-pairs", naming));
        this.changeItems = own(XsltNames.styleName("data-changes", naming));
        this.render = new RenderXslt(base -> own(XsltNames.styleName(base, naming)));
        this.fillsTemplates = mapping.allEntries().stream().anyMatch(entry -> entry.fillTemplate() != null);
        this.namesMasks = mapping.allEntries().stream().anyMatch(entry -> entry.maskNames() != null);
    }

    /// The XSLT for a mapping.
    ///
    /// @param given     The mapping (a field a map sends to its default kept as Data too: [MappedCodes]).
    /// @param schema    The event-logging schema the events are written in.
    /// @param version   Its version, e.g. `4.1.0`, written in the Events element.
    /// @param markRules True to put a comment naming the rule in each Event, for the documentation run (stepping
    ///                  with draft code, nothing saved): the Field mapping tables then know exactly which rule wrote
    ///                  what.
    /// @return What was generated: the XSLT, or the problems that stopped it.
    public static Generated generate(final TranslationMapping given,
                                     final EventSchema schema,
                                     final String version,
                                     final boolean markRules) {
        // A code a map sends to its default kept as Data too (decided by the user 2026-12-02).
        final TranslationMapping mapping = MappedCodes.kept(given, schema);
        final SourceTypeModule module = mapping.module();
        final XsltGenerator generator;
        final String xslt;
        if (module != null && module.isCommon()) {
            final SystemParam system = SystemParam.of(mapping);
            generator = new XsltGenerator(system.mapping(), schema, markRules, List.of());
            generator.systemDefault = system.defaultName();
            xslt = generator.commonStylesheet(SourceTypeModule.commonParts(mapping));
        } else if (module != null && module.isGroup()) {
            // The common module's parts called in their elements' place, after the group's own shared calls: a rule
            // that writes one of those elements itself writes its own.
            final List<SharedTemplate> parts = partCalls(module);
            final List<SharedTemplate> shared = new ArrayList<>(mapping.shared());
            shared.addAll(parts);
            generator = new XsltGenerator(mapping.withCommonAndShared(mapping.common(), shared), schema, markRules,
                    parts);
            groupProblems(module, mapping).forEach(problem -> note(generator.problems, problem));
            xslt = generator.problems.isEmpty()
                    ? generator.stylesheet(version)
                    : null;
            if (xslt != null && generator.problems.isEmpty()) {
                // The generator's own check of what it wrote: its names prefixed with its mode.
                ModuleChecks.groupProblems(xslt).forEach(problem -> note(generator.problems, problem));
            }
        } else {
            generator = new XsltGenerator(mapping, schema, markRules, List.of());
            xslt = generator.stylesheet(version);
        }
        final Set<String> dictionaries = new TreeSet<>();
        generator.dicts.keySet().forEach(key -> dictionaries.add(key.getFirst()));
        return new Generated(generator.problems.isEmpty(), List.copyOf(generator.problems),
                List.copyOf(generator.warnings), generator.summary, generator.problems.isEmpty()
                ? xslt
                : null, List.copyOf(new TreeSet<>(generator.referenceMaps)), List.copyOf(dictionaries),
                generator.itemMode
                        ? mapping.forEach()
                        : null, generator.eventTrees.conditionalByRule());
    }

    /// @param mapping The mapping.
    /// @param schema  The event-logging schema.
    /// @param version Its version.
    /// @return What was generated, without rule marks.
    public static Generated generate(final TranslationMapping mapping, final EventSchema schema, final String version) {
        return generate(mapping, schema, version, false);
    }

    // --- source type groups and the common module ---

    /// @param use A shared template the mapping calls.
    /// @return True if it is one of the feed's common module's parts a source type group calls: a rule mapping its
    /// element itself writes its own instead.
    boolean isCommonPart(final SharedTemplate use) {
        return commonParts.contains(use);
    }

    // A name the module declares (a template, a mode, a function, a global variable): prefixed with its mode, so two
    // groups imported into one stylesheet never meet; as it is for a whole translation.
    private String own(final String name) {
        return prefix == null
                ? name
                : XsltNames.styleName(prefix + "-" + name, style.naming());
    }

    // The common module's parts as calls of its named templates: the System part given the group's System Name where
    // it takes one.
    private static List<SharedTemplate> partCalls(final SourceTypeModule module) {
        if (module.common() == null) {
            return List.of();
        }
        final List<SharedTemplate> calls = new ArrayList<>();
        for (final SourceTypeModule.CommonPart part : module.parts()) {
            final Map<String, String> params = new LinkedHashMap<>();
            if (part.params().contains(SourceTypeModule.SYSTEM_PARAM) && isSet(module.systemName())) {
                params.put(SourceTypeModule.SYSTEM_PARAM, XPathText.literal(module.systemName()));
            }
            calls.add(new SharedTemplate(module.common(), part.template(), part.at(), params));
        }
        return calls;
    }

    // The mode the records are handed to: event, or a group's own.
    private String recordMode() {
        return prefix == null
                ? "event"
                : prefix;
    }

    // The mode with for_each the items are handed to.
    private String itemModeName() {
        return own("item");
    }

    // The named template logging fields no rule reads, the one logging kinds, and the variable switching the first.
    private String unreadTemplate() {
        return own(UNREAD_TEMPLATE);
    }

    private String logKindTemplate() {
        return own(LOG_KIND_TEMPLATE);
    }

    private String logUnmapped() {
        return own(LOG_UNMAPPED);
    }

    // The keys stroom:put keeps a stream's once-only log lines under: a group's apart from every other group's.
    private String onceKey(final String kind) {
        return "'mcp-" + kind + ":" + (prefix == null
                ? ""
                : prefix + ":") + "'";
    }

    // --- checks made before writing ---

    // The conversions an entry's value goes through that could be a function: its transform, its time format.
    private static List<Conversion> conversions(final FieldMapping entry) {
        final List<Conversion> found = new ArrayList<>();
        if (entry.transform() != null && XPathText.FUNCTION_TRANSFORMS.contains(entry.transform())) {
            found.add(Conversion.transform(entry.transform()));
        }
        if (isSet(entry.timeFormat()) && !entry.hasMap() && !entry.repeat() && entry.zoneSource() == null) {
            found.add(Conversion.time(entry.timeFormat(), entry.timezone()));
        }
        return found;
    }

    // The conversions used by style.function_min_uses elements or more -> their function's name.
    private Map<Conversion, String> chooseFunctions() {
        final long least = style.functionMinUses();
        if (least == 0) {
            return Map.of();
        }
        final Map<Conversion, Set<String>> places = new LinkedHashMap<>();
        for (final FieldMapping entry : m.allEntries()) {
            for (final Conversion conversion : conversions(entry)) {
                places.computeIfAbsent(conversion, ignored -> new HashSet<>())
                        .add(entry.strippedPath() + "[" + or(entry.dataKey(), "") + "]");
            }
        }
        final Map<Conversion, String> out = new LinkedHashMap<>();
        final String naming = style.naming();
        places.entrySet().stream()
                .filter(entry -> entry.getValue().size() >= least)
                .map(Map.Entry::getKey)
                .sorted(Comparator.comparing(Conversion::repr))
                .forEach(conversion -> {
                    final String base = conversion.isTime()
                            ? EPOCH_FUNCTIONS.getOrDefault(conversion.value(), "parse-time")
                            : conversion.value();
                    final Set<String> taken = new HashSet<>(out.values());
                    taken.add("json-to-xml");
                    taken.add(own(VALUES_NAME));
                    out.put(conversion, XsltNames.uniqueName(own(XsltNames.styleName(base, naming)), taken, naming));
                });
        return out;
    }

    // Extractions that differ only by the key they find in one text field (key="..." for each of thirty keys): one
    // function a shape, called with the key, in place of a variable a key, declared again in every template that
    // reads it (seen: 52 of them, each declared in four rules, in 93 KB of XSLT).
    private void chooseKeyed() {
        final Map<Shape, List<Keyed>> shapes = new LinkedHashMap<>();
        final Map<Shape, List<Extraction>> members = new LinkedHashMap<>();
        for (final Extraction ex : m.extract()) {
            final List<String> given = ex.names().stream().filter(name -> !name.isEmpty()).toList();
            if (ex.isPairs() || ex.names().size() != 1 || given.isEmpty()
                || (ex.field() != null && derived.containsKey(ex.field()))) {
                continue;
            }
            final String key = given.getFirst();
            List<int[]> found = finds(Pattern.compile("(?<![\\w\\\\])" + Pattern.quote(key) + "(?!\\w)",
                    Pattern.UNICODE_CHARACTER_CLASS), ex.regex());
            if (found.isEmpty() && SNAKE_KEY.matcher(key).matches()) {
                // Or the key as the text writes it, the name its words joined by _: Source_IP from 'Source IP:
                // (...)', as draft_translation_mapping names a text's keys.
                final String words = String.join("[ _-]", ToolText.split(key, "_"));
                final int flags = Pattern.CASE_INSENSITIVE | Pattern.UNICODE_CASE | Pattern.UNICODE_CHARACTER_CLASS;
                found = finds(Pattern.compile("(?<![\\w\\\\])" + words + "(?![\\w])", flags), ex.regex());
            }
            if (!WORD_KEY.matcher(key).matches() || found.size() != 1) {
                continue;
            }
            final int at = found.getFirst()[0];
            final int end = found.getFirst()[1];
            final String written = ex.regex().substring(at, end);
            final Shape shape = new Shape(ex.field(), ex.xpath(), ex.scope(), ex.flags(), ex.regex().substring(0, at),
                    ex.regex().substring(end));
            shapes.computeIfAbsent(shape, ignored -> new ArrayList<>()).add(new Keyed(null, written));
            members.computeIfAbsent(shape, ignored -> new ArrayList<>()).add(ex);
        }
        final String naming = style.naming();
        final Set<String> taken = new HashSet<>(ownFunctions.values());
        taken.add("json-to-xml");
        taken.add(own(VALUES_NAME));
        for (final Map.Entry<Shape, List<Keyed>> entry : shapes.entrySet()) {
            if (entry.getValue().size() < 3) {
                continue;
            }
            final String after = entry.getKey().suffix();
            final String base = after.startsWith("=\"") || after.startsWith("=\\\"")
                    ? "quoted-value"
                    : after.startsWith("=")
                            ? "value"
                            : "keyed-value";
            final String name = XsltNames.uniqueName(own(XsltNames.styleName(base, naming)), taken, naming);
            taken.add(name);
            keyedFunctions.put(entry.getKey(), name);
            final List<Extraction> extractions = members.get(entry.getKey());
            for (int i = 0; i < extractions.size(); i++) {
                keyed.put(extractions.get(i), new Keyed(name, entry.getValue().get(i).key()));
            }
        }
    }

    private static List<int[]> finds(final Pattern pattern, final String text) {
        final List<int[]> out = new ArrayList<>();
        final Matcher matcher = pattern.matcher(text);
        while (matcher.find()) {
            out.add(new int[]{matcher.start(), matcher.end()});
        }
        return out;
    }

    private static void note(final List<String> bucket, final String message) {
        if (!bucket.contains(message)) {
            bucket.add(message);
        }
    }

    // The comment over a rule's template: which records it handles, the event it writes, and the input it reads.
    // Seen: only the rule's name (<!-- traffic_allow -->), so the template had to be read to know.
    private String ruleHeader(final EventRule rule, final boolean isConditional) {
        final String records;
        if (!rule.when().isEmpty()) {
            records = "records where " + rule.when().stream().map(MappingFacts::conditionWords)
                    .collect(Collectors.joining(" and "));
        } else {
            records = isConditional
                    ? "records no other rule matches"
                    : "every record";
        }
        final String home = MappingFacts.actionHome(rule.fields().stream().map(FieldMapping::path).toList());
        final List<FieldMapping> entries = new ArrayList<>(rule.fields());
        entries.addAll(m.common());
        final FieldMapping typeId = entries.stream()
                .filter(entry -> "EventDetail/TypeId".equals(entry.strippedPath()))
                .findFirst()
                .orElse(null);
        final String element = home == null
                ? null
                : home.startsWith("EventDetail/")
                        ? home.substring("EventDetail/".length())
                        : home;
        String writes = element != null
                ? ("AEIOU".indexOf(element.charAt(0)) >= 0
                ? "an"
                : "a") + " " + element + " event"
                : "an event";
        if (typeId != null && typeId.value() != null) {
            writes += " (TypeId " + typeId.value() + ")";
        } else if (typeId != null && isSet(typeId.field())) {
            writes += " (TypeId from " + typeId.field() + ")";
        }
        final List<String> read = new ArrayList<>();
        for (final FieldMapping entry : rule.fields()) {
            final List<String> inputs = new ArrayList<>();
            if (isSet(entry.field())) {
                inputs.add(entry.field());
            }
            if (entry.anyOf() != null) {
                inputs.addAll(entry.anyOf());
            }
            if (entry.join() != null) {
                inputs.addAll(entry.join());
            }
            inputs.stream().filter(name -> !read.contains(name)).forEach(read::add);
        }
        final Set<String> sources = new TreeSet<>();
        read.stream().filter(derived::containsKey)
                .forEach(name -> sources.add(or(derived.get(name).extraction().field(), "an xpath")));
        String reads = "";
        if (!read.isEmpty()) {
            reads = " from " + String.join(", ", read.subList(0, Math.min(10, read.size()))) + (read.size() > 10
                    ? ", ..."
                    : "");
            if (!sources.isEmpty()) {
                reads += read.stream().allMatch(derived::containsKey)
                        ? " (extracted from " + String.join(", ", sources) + ")"
                        : " (" + read.stream().filter(derived::containsKey).collect(Collectors.joining(", "))
                          + " extracted from " + String.join(", ", sources) + ")";
            }
        }
        final String why = isSet(rule.allowUnknown())
                ? " Unknown on purpose: " + rule.allowUnknown() + "."
                : "";
        return XsltComments.comment("Rule '" + rule.name() + "': " + records + ". Writes " + writes + reads + "."
                                    + why);
    }

    // Whether a rule tests a JSON field: the XSLT then has the function giving its values (mcp:values).
    private boolean readsValues(final List<EventRule> rules) {
        return rules.stream().flatMap(rule -> rule.when().stream()).anyMatch(this::isJsonField);
    }

    // Whether a pairs entry is read: the XSLT then has the function reading a text's pairs.
    private boolean readsPairs() {
        return m.extract().stream().anyMatch(Extraction::isPairs);
    }

    private String partsName(final Extraction ex) {
        return parts.get(ex);
    }

    // Declare the variable holding the extraction's analyze-string() result in the template being written, before
    // anything that reads it (an extraction of an extracted field declares its source's first).
    private void declareParts(final Extraction ex) {
        if (keyed.containsKey(ex)) {
            return;     // read through its shape's function, no variable of its own
        }
        final String name = partsName(ex);
        if (scope.containsKey(name)) {
            return;
        }
        if (ex.field() != null && derived.containsKey(ex.field())) {
            declareParts(derived.get(ex.field()).extraction());
        }
        // The text read once, as the field's own variable ($body), however many extractions read it: seen as
        // string((*[@key='body'])[1]) written out for each of four.
        final String text = ref(ex.field(), ex.xpath(), "text", ex.scope());
        extractedTexts.add(text.substring(1));
        scope.put(name, ex.isPairs()
                ? PairMap.call("mcp:" + pairsFunction, text, ex.pairs().style())
                : XPathText.partsText(text, ex.regex(), ex.flags()));
    }

    // --- input addressing ---

    // The selector for an input, relative to the context node: the record, or with for_each the item, where scope
    // 'record' reads the record through $record instead.
    private String source(final String fieldName, final String xpath, final String inputScope) {
        if (ITEM_SCOPE.equals(inputScope)) {
            return xpath;
        }
        if (fieldName != null && derived.containsKey(fieldName)) {
            final Derived found = derived.get(fieldName);
            final Extraction ex = found.extraction();
            if (keyed.containsKey(ex)) {
                final Keyed function = keyed.get(ex);
                return "mcp:" + function.function() + "(" + ref(ex.field(), ex.xpath(), "text", ex.scope()) + ", "
                       + XPathText.literal(function.key()) + ")";
            }
            // Declared in the template being written, whatever reads it (a variable, any_of, a lookup or dictionary
            // key, a repeat): a named template shared between rules has its own scope.
            declareParts(ex);
            if (ex.isPairs()) {
                // The value its key is given that time, from the map of the text's pairs.
                final Pairs.PairKey key = ex.pairs().pairKeys().get(found.nr() - 1);
                final String value = PairMap.lookup("$" + partsName(ex), key.key(), key.occurrence());
                return ex.pairs().urlDecoded()
                        ? XPathText.transformExpression(Pairs.URL_DECODE, value)
                        : value;
            }
            return XPathText.groupText("$" + partsName(ex), found.nr());
        }
        // The innermost held field the name is read through, of either kind: JSON held in an element of held XML is
        // read through the XML first (seen in the probe of 2026-12-01: a key of JSON in held XML read as an XML step).
        final MappingFacts.HeldField innermost = xpath == null
                ? MappingFacts.heldField(m.jsonFields(), m.xmlFields(), fieldName)
                : null;
        final String xmlHeld = innermost != null && innermost.xml()
                ? innermost.field()
                : null;
        if (xmlHeld != null) {
            // A path into the XML a field holds, read through the guarded helper (an empty field, or one that isn't
            // XML, gives nothing), its steps matched by local name: the XML's own namespaces don't matter.
            final String base = source(xmlHeld, null, inputScope);
            return "mcp:parse-xml((" + base + ")[1])" + XPathText.xmlSteps(fieldName.substring(xmlHeld.length()));
        }
        final String held = innermost != null && !innermost.xml()
                ? innermost.field()
                : null;
        if (held != null) {
            // A key of the JSON a field holds: read through the guarded helper, so an empty field, or one that isn't
            // JSON, gives nothing (seen: a whole JSON line written into TypeId, and fatal "empty sequence" errors).
            final String base = source(held, null, inputScope);
            final List<String> jsonKeys = JsonFieldNames.keys(JsonFieldNames.below(held, fieldName));
            return "mcp:json-to-xml((" + base + ")[1])/*" + jsonKeys.stream()
                    .map(key -> "/" + XPathText.jsonKeyStep(key))
                    .collect(Collectors.joining());
        }
        final String selector;
        if (xpath != null) {
            // JSON held in a field, read safely: an empty value, or one that isn't JSON, gives nothing rather than
            // stopping the pipeline ("empty sequence" fatal errors, seen in a test environment).
            selector = JSON_CALL.matcher(xpath).replaceAll(Matcher.quoteReplacement("mcp:json-to-xml("));
        } else {
            selector = XPathText.fieldText(m, fieldName);
        }
        if (itemMode && "record".equals(inputScope)) {
            usesRecord = true;
            return xpath != null
                    ? "$record/(" + selector + ")"
                    : "$record/" + selector;
        }
        return selector;
    }

    // The nodes an input has several of: a JSON array's members, else the input's own nodes.
    // The values a repeat writes one by one (decided by the user 2026-12-01: one shape a field, whatever holds it): a
    // JSON array's members (the record's, held JSON's, or the array a field's text is), XML's repeated elements as
    // they are (the record's or held XML's), else the input's own nodes.
    private String itemsOf(final String fieldName, final String xpath, final String inputScope) {
        final String selector = source(fieldName, xpath, inputScope);
        if (xpath != null || fieldName == null || derived.containsKey(fieldName)) {
            return selector;
        }
        if (m.jsonFields().contains(fieldName)) {
            return heldArray(selector);
        }
        final MappingFacts.FieldKind kind = MappingFacts.fieldKind(m, fieldName);
        return kind == MappingFacts.FieldKind.JSON_KEY || kind == MappingFacts.FieldKind.HELD_JSON_KEY
                ? selector + "/*"
                : selector;
    }

    // The members of the JSON array a field's text is (a top-level array held as text, double encoded or not).
    private static String heldArray(final String text) {
        return "mcp:json-to-xml((" + text + ")[1])/*/*";
    }

    private String entryRef(final FieldMapping entry) {
        final Source given = sourceOf(entry);
        return ref(given.field(), given.xpath(), label(entry), given.scope());
    }

    private String entryHas(final FieldMapping entry) {
        final Source given = sourceOf(entry);
        return has(given.field(), given.xpath(), label(entry), given.scope());
    }

    private String dictVariable(final String name, final String kind) {
        final List<String> key = List.of(name, kind);
        if (!dicts.containsKey(key)) {
            final String naming = style.naming();
            final String base = own(XsltNames.styleName(name + "-" + ("map".equals(kind)
                    ? "map"
                    : "list"), naming));
            final Set<String> taken = new HashSet<>(names.values());
            taken.addAll(maps.values());
            taken.addAll(keep);
            taken.addAll(dicts.values());
            dicts.put(key, XsltNames.uniqueName(base, taken, naming));
        }
        return dicts.get(key);
    }

    private String keyExpression(final String fieldName, final String xpath, final String inputScope) {
        return XPathText.keyText(source(fieldName, xpath, inputScope));
    }

    // A lookup's key: its field or xpath, or its key_fields made one key as the reference generator makes it.
    private String lookupKey(final Lookup lookup, final String inputScope) {
        if (lookup.keyFields() != null) {
            return LookupKeys.keyText(lookup.keyFields().stream()
                    .map(field -> source(field, null, inputScope))
                    .toList());
        }
        return keyExpression(lookup.field(), lookup.xpath(), inputScope);
    }

    // The value a fill_template or mask_names entry writes, from its input's first value: the template filled, or the
    // mask's names (joined, unless the entry repeats one element a name).
    private String renderedText(final FieldMapping entry, final Source input) {
        final String one = "(" + source(input.field(), input.xpath(), input.scope()) + ")[1]";
        if (entry.fillTemplate() != null) {
            final FillTemplate fill = entry.fillTemplate();
            return render.fillText(one, fill.pattern(), templateValues(entry));
        }
        final List<String> table = maskTable(entry);
        final String names = render.namesText(one, table.get(0), table.get(1));
        return entry.repeat()
                ? names
                : "string-join(" + names + ", " + XPathText.literal(entry.separator() == null
                        ? ", "
                        : entry.separator()) + ")";
    }

    // The values a template's placeholders are filled from, in order.
    private String templateValues(final FieldMapping entry) {
        final FillTemplate fill = entry.fillTemplate();
        return "(" + source(fill.field(), fill.xpath(), entry.scope()) + ")";
    }

    // A mask_names table's masks and names, two sequences: static, or each entry of a looked-up value.
    private List<String> maskTable(final FieldMapping entry) {
        final MaskNames mask = entry.maskNames();
        if (mask.names() != null) {
            return RenderXslt.staticTable(mask.names());
        }
        referenceMaps.add(mask.lookup().map());
        return RenderXslt.lookedUpTable(XPathText.lookupText(mask.lookup().map(), lookupKey(mask.lookup(),
                entry.scope()), mask.lookup().path()), mask.mask(), mask.name());
    }

    // What stepping is told of a rendered value: the placeholders the record's values leave unfilled, or the bits of
    // its mask no name covers (or a mask that isn't a number). A log call writes nothing, so the output is the same.
    private void warnOfRendered(final XmlElement parent, final FieldMapping entry) {
        if (entry.fillTemplate() == null && entry.maskNames() == null) {
            return;
        }
        final Source input = inputOf(entry);
        final String one = "(" + source(input.field(), input.xpath(), input.scope()) + ")[1]";
        final String problem;
        final String said;
        if (entry.fillTemplate() != null) {
            problem = render.unfilledText(one, entry.fillTemplate().pattern(), templateValues(entry));
            said = "'no value for placeholder(s) ', string-join(" + problem + ", ', ')";
        } else {
            final List<String> table = maskTable(entry);
            problem = render.problemText(one, table.get(0), table.get(1));
            said = problem;
        }
        parent.addElement(XSL, "if", "test", "exists(" + problem + ")")
                .addElement(XSL, "sequence", "select", "stroom:log('WARN', concat("
                                                       + XPathText.literal(entry.strippedPath() + ": ") + ", " + said
                                                       + ", ', record ', stroom:record-no()))");
    }

    /// The entry's input as (field, xpath, scope): a field as it is; any_of, lookup and dictionary as the XPath that
    /// computes them (scope already applied), so the rest of the generator treats them like any computed value.
    ///
    /// @param entry A field mapping.
    /// @return Its input, rendered as the entry says (a template filled, a mask's names).
    Source sourceOf(final FieldMapping entry) {
        final Source input = inputOf(entry);
        if (entry.fillTemplate() == null && entry.maskNames() == null) {
            return input;
        }
        return new Source(null, renderedText(entry, input), null);
    }

    // The entry's input as it is, before a template is filled or a mask named.
    private Source inputOf(final FieldMapping entry) {
        if (!frames.isEmpty() && !"record".equals(entry.scope())) {
            final Source item = itemSourceOf(entry);
            if (item != null) {
                return item;
            }
        }
        final String entryScope = entry.scope();
        if (entry.lookup() != null) {
            referenceMaps.add(entry.lookup().map());
            final String key = lookupKey(entry.lookup(), entryScope);
            // The value's elements are in no namespace, while the stylesheet's default XPath namespace is the
            // input's: *:name selects them whatever that is, at any depth below the value.
            return new Source(null, XPathText.lookupText(entry.lookup().map(), key, entry.lookup().path()), null);
        }
        final String keySource = hasAnyOf(entry)
                ? XPathText.anyOfText(entry.anyOf().stream().map(field -> source(field, null, entryScope)).toList(),
                        nil())
                : null;
        if (isSet(entry.dictionary())) {
            final String key = XPathText.keyText(keySource != null
                    ? keySource
                    : source(entry.field(), null, entryScope));
            return new Source(null, XPathText.dictionaryLookupText(dictVariable(entry.dictionary(), "map"), key), null);
        }
        if (hasAnyOf(entry)) {
            return new Source(null, keySource, null);
        }
        if (entry.join() != null) {
            return new Source(null, XPathText.joinText(entry.join().stream()
                    .map(field -> source(field, null, entryScope))
                    .toList(), entry.joinSeparator(), nil()), null);
        }
        return new Source(entry.field(), entry.xpath(), entryScope);
    }

    private static boolean hasAnyOf(final FieldMapping entry) {
        return entry.anyOf() != null && !entry.anyOf().isEmpty();
    }

    // The entry's one value, transformed as asked and cut to its max_length; src is the variable or selector holding
    // its values.
    private String scalar(final FieldMapping entry, final String src) {
        final String one = src + "[1]";
        final String name = entry.transform() == null
                ? null
                : ownFunctions.get(Conversion.transform(entry.transform()));
        return XPathText.capText(name != null
                ? "mcp:" + name + "(" + one + ")"
                : XPathText.transformExpression(entry.transform(), one), entry.maxLength());
    }

    // The one value an entry without repeat writes, maps or tests as a key: the first with text, transformed if asked.
    // Seen in testing: several values (a field given again, an xpath giving several) were written joined with
    // spaces where the entry had no transform, and only the first where it had one.
    private String one(final FieldMapping entry, final String src) {
        if (entry.transform() != null || entry.maxLength() != null) {
            return scalar(entry, src);
        }
        // A lookup, a dictionary, any_of (its first value) and join (one string) give one value already.
        final boolean single = entry.lookup() != null || isSet(entry.dictionary()) || hasAnyOf(entry)
                               || entry.join() != null;
        return single
                ? src
                : src + "[1]";
    }

    // A variable holding the input's non-blank values, declared at the top of the template being written, so each
    // selector appears once per template. Named after the field, or for an xpath after `label`.
    private String ref(final String fieldName, final String xpath, final String label, final String inputScope) {
        if (ITEM_SCOPE.equals(inputScope)) {
            // Read where it is, inside the group's loop: a variable declared at the template's top couldn't see it.
            return "(" + xpath + ")[normalize-space(.)]" + nil();
        }
        final String raw = source(fieldName, xpath, inputScope);
        if (!names.containsKey(raw)) {
            final String naming = style.naming();
            final String base = XsltNames.styleName(xpath != null
                    ? label
                    : fieldName, naming);
            final Set<String> taken = new HashSet<>(names.values());
            taken.addAll(maps.values());
            taken.addAll(keep);
            names.put(raw, XsltNames.uniqueName(base, taken, naming));
        }
        final String name = names.get(raw);
        if (xpath != null) {
            xpathNames.add(name);
        }
        if (!frames.isEmpty()) {
            // Read in a group's loop, where the context is the item: kept a variable, never written back inline.
            keep.add(name);
        }
        if (fieldName != null && derived.containsKey(fieldName)) {
            declareParts(derived.get(fieldName).extraction());
        }
        final boolean wrap = (xpath != null && !MappingFacts.isCall(raw)) || "xml".equals(m.input())
                             || "xml_fragments".equals(m.input());
        // A value the source writes for "none" (syslog's -) counts as empty, as a blank one does.
        scope.putIfAbsent(name, (wrap
                ? "(" + raw + ")[normalize-space(.)]"
                : raw + "[normalize-space(.)]") + nil());
        return "$" + name;
    }

    private String nil() {
        return m.nilValues().isEmpty()
                ? ""
                : "[not(normalize-space(.) = (" + m.nilValues().stream().map(XPathText::literal)
                        .collect(Collectors.joining(", ")) + "))]";
    }

    // Test that the input has a value. Fields select nodes, which are true when present; an xpath may give a number
    // or boolean, which XPath would test by its value, so that needs exists().
    private String has(final String fieldName, final String xpath, final String label, final String inputScope) {
        final String v = ref(fieldName, xpath, label, inputScope);
        return xpath == null
                ? v
                : "exists(" + v + ")";
    }

    // The rule's test; raw: with the input's own selectors, for the summary returned to the model.
    private String condition(final Condition c, final boolean raw) {
        final String src;
        if (raw) {
            src = c.field() != null && derived.containsKey(c.field())
                    ? c.field()
                    : source(c.field(), c.xpath(), c.scope());
        } else if (isJsonField(c)) {
            // A JSON field's values one by one, so an array's items are compared each (any item; not: none), each
            // with text (mcp:values) and no nil value, as the field's own values are.
            valuesFunctionUsed = true;
            src = decoded(c, XPathText.valuesText(valuesFunction, ref(c.field(), c.xpath(), "condition", c.scope()))
                             + nil());
        } else {
            src = decoded(c, ref(c.field(), c.xpath(), "condition", c.scope()));
        }
        final String test = valueTest(c, src, raw);
        if (test != null) {
            return c.not()
                    ? XPathText.notText(test)
                    : test;
        }
        final String has;
        if (raw) {
            has = "exists(" + src + "[normalize-space(.)])";
        } else if (isJsonField(c)) {
            has = "exists(" + src + ")";
        } else {
            has = has(c.field(), c.xpath(), "condition", c.scope());
        }
        return Boolean.TRUE.equals(c.present())
                ? has
                : XPathText.notText(has);
    }

    // A condition's values as the mapping decodes the field (its unescape transform: a Data Splitter keeps a CSV's
    // doubled quote and key=value's escaped quote as written), so conditions compare decoded values.
    private String decoded(final Condition c, final String src) {
        final String unescape = c.xpath() == null && !ITEM_SCOPE.equals(c.scope())
                ? MappingFacts.unescapeOf(m, c.field())
                : null;
        return unescape == null
                ? src
                : src + "/" + XPathText.transformExpression(unescape, ".");
    }

    // Whether a condition's field is a key of JSON (the JSON input's, or JSON a field holds), whose value may be an
    // array: not an xpath, a derived field, an item's or a path into held XML.
    private boolean isJsonField(final Condition c) {
        if (c.field() == null || c.xpath() != null || derived.containsKey(c.field())
            || ITEM_SCOPE.equals(c.scope())) {
            return false;
        }
        // Read through the innermost held field, of either kind: a key of JSON held in an element of held XML is JSON.
        final MappingFacts.HeldField held = MappingFacts.heldField(m.jsonFields(), m.xmlFields(), c.field());
        return held == null
                ? "json".equals(m.input())
                : !held.xml();
    }

    // A condition's test of the input's value (all but present), before any not; null for present.
    private String valueTest(final Condition c, final String src, final boolean raw) {
        if (c.equalTo() != null) {
            return XPathText.equalsText(src, c.equalTo());
        }
        if (c.oneOf() != null) {
            return XPathText.oneOfText(src, c.oneOf());
        }
        if (c.matches() != null) {
            return XPathText.matchesText(src, c.matches());
        }
        if (c.startsWith() != null) {
            return XPathText.startsWithText(src, c.startsWith());
        }
        if (c.contains() != null) {
            return XPathText.containsText(src, c.contains());
        }
        if (c.inDictionary() != null) {
            if (raw) {
                return src + " in dictionary " + XPathText.literal(c.inDictionary());
            }
            return XPathText.inDictionaryText(src, dictVariable(c.inDictionary(), "set"));
        }
        return null;
    }

    // --- values ---

    private static String label(final FieldMapping entry) {
        if (entry.lookup() != null) {
            return entry.lookup().map();
        }
        if (isSet(entry.dictionary())) {
            return (isSet(entry.field())
                    ? entry.field()
                    : entry.anyOf().getFirst()) + "-" + entry.dictionary();
        }
        if (hasAnyOf(entry)) {
            return entry.anyOf().getFirst();
        }
        if (entry.join() != null) {
            return String.join("-", entry.join());
        }
        final List<String> steps = ToolText.split(entry.strippedPath(), "/");
        return String.join("-", steps.subList(Math.max(0, steps.size() - 2), steps.size()));
    }

    private static List<List<String>> items(final FieldMapping entry) {
        return entry.map().entrySet().stream().map(item -> List.of(item.getKey(), item.getValue())).toList();
    }

    // A stylesheet-level variable holding the entry's value map, declared once however many elements use it. Named
    // after the input and the first element it fills, e.g. $action_to_success.
    private String mapRef(final FieldMapping entry, final String src) {
        final List<List<String>> items = items(entry);
        if (!maps.containsKey(items)) {
            final String naming = style.naming();
            final List<String> steps = ToolText.split(entry.strippedPath(), "/");
            final String base = own(XsltNames.styleName((src.startsWith("$")
                    ? src.substring(1)
                    : "item") + "-to-" + steps.getLast(), naming));
            final Set<String> taken = new HashSet<>(names.values());
            taken.addAll(maps.values());
            taken.addAll(keep);
            maps.put(items, XsltNames.uniqueName(base, taken, naming));
        }
        return "$" + maps.get(items);
    }

    // Whether the entry's value map is declared as an xsl:map rather than written inline as an if.
    private boolean asXslMap(final FieldMapping entry) {
        return xslMaps.contains(items(entry));
    }

    private String leafTest(final FieldMapping entry) {
        if (entry.isGroup()) {
            return groupTest(entry);
        }
        if (entry.value() != null || entry.defaultValue() != null) {
            return null;
        }
        if (entry.dataPerChange() && entry.change().after()) {
            // The object changed is written in After whatever the list holds: the schema requires After.
            return null;
        }
        if (entry.dataPerChange() && entry.change().source() != null && entry.change().source().xml()) {
            // XML items (Prop Name="..." Old="..."/) have no text of their own: whether any is written, not whether
            // any has text (seen 2026-12-02: the Before of an XML list's attribute values never written).
            return "exists(" + (frames.isEmpty()
                    ? source(null, entry.xpath(), null)
                    : itemXpath(entry.item(), entry.xpath())) + ")";
        }
        if (entry.repeat() && !entry.hasMap()) {
            // Several values (a key given again, as rcpt= once per recipient): whether any has text. Seen in eval
            // case 50: normalize-space() over them all, which takes one, failed every record with two recipients.
            // exists(), as an xpath may give strings (tokenize), and two or more strings have no effective boolean
            // value: seen in testing, a split group list failed every record holding two groups.
            final Source given = sourceOf(entry);
            return "exists((" + source(given.field(), given.xpath(), given.scope()) + ")[normalize-space(.)])";
        }
        if (entry.hasMap() && !entry.keepUnmapped()) {
            final String src = entryRef(entry);
            final String key = one(entry, src);
            if (asXslMap(entry)) {
                return "exists(" + mapRef(entry, src) + "?(" + key + "))";
            }
            return key + " = (" + entry.map().keySet().stream().map(XPathText::literal)
                    .collect(Collectors.joining(", ")) + ")";
        }
        if (entry.metaFallback() != null) {
            return "(" + entryHas(entry) + ") or exists(" + metaFallbackText(entry) + ")";
        }
        if (DOMAIN.equals(entry.transform()) && !entry.repeat()) {
            // A domain only where the value has one: a user's Id with no @ nor \ is the whole value, and the domain
            // transform gives it whole too (chat 211: a Domain the same as the Id).
            return entryHas(entry) + " and " + XPathText.hasDomain("(" + entryRef(entry) + ")[1]");
        }
        return entryHas(entry);
    }

    // The first of the entry's meta_fallback attributes the stream has a value for (none if it has none).
    private static String metaFallbackText(final FieldMapping entry) {
        return "(" + entry.metaFallback().stream()
                .map(name -> "string(stroom:meta(" + XPathText.literal(name) + "))")
                .collect(Collectors.joining(", ")) + ")[normalize-space(.)][1]";
    }

    private String valueExpression(final FieldMapping entry) {
        if (entry.repeat()) {
            // Written inside xsl:for-each over the values: the current value, transformed and cut if asked.
            return entry.transform() != null || entry.maxLength() != null
                    ? scalar(entry, ".")
                    : ".";
        }
        final String src = entryRef(entry);
        final String key = one(entry, src);
        if (entry.hasMap() && entry.keepUnmapped()) {
            // A value the map doesn't hold is written as read (decided by the user 2026-12-17).
            final String lookup = XPathText.mapLookupElseReadText(mapRef(entry, src), key);
            return entry.defaultValue() != null
                    ? XPathText.defaultText(entryHas(entry), lookup, entry.defaultValue())
                    : lookup;
        }
        if (entry.hasMap() && asXslMap(entry)) {
            // The lookup operator takes any number of keys, so an empty input gives no value rather than an error.
            return XPathText.mapLookupText(mapRef(entry, src), key, entry.defaultValue());
        }
        if (entry.hasMap()) {
            final List<Map.Entry<String, String>> mapped = new ArrayList<>(entry.map().entrySet());
            // Without a default the element is only written when the input is one of the keys, so the last key
            // needs no test of its own.
            final String last = entry.defaultValue() != null
                    ? entry.defaultValue()
                    : mapped.removeLast().getValue();
            String expression = XPathText.literal(last);
            for (int i = mapped.size() - 1; i >= 0; i--) {
                // A key giving the value the chain ends with needs no test either: the keys are distinct, so it falls
                // through to that value (seen in chat 248: one System/Name for two source types, written as
                // "if (... = 'ExchangeOnline') then 'Microsoft 365' else 'Microsoft 365'").
                if (mapped.get(i).getValue().equals(last)) {
                    continue;
                }
                expression = XPathText.mapStepText(key, mapped.get(i).getKey(), mapped.get(i).getValue(), expression);
            }
            return expression;
        }
        final String format = entry.timeFormat();
        final String zone = entry.timezone();
        // A time is converted from one value, whatever the source.
        final String one = entry.transform() != null
                ? scalar(entry, src)
                : src + "[1]";
        final String expression;
        if (isSet(format) && entry.zoneSource() != null) {
            // The zone read record by record (asked for by the user): from a field or the stream's meta, mapped,
            // normalised and defaulted by mcp:zone.
            expression = "stroom:format-date(" + XPathText.trimmedText(one) + ", " + XPathText.literal(format) + ", "
                         + zoneText(entry.zoneSource()) + ")";
        } else if (isSet(format) && ownFunctions.containsKey(Conversion.time(format, zone))) {
            expression = "mcp:" + ownFunctions.get(Conversion.time(format, zone)) + "(" + one + ")";
        } else if (isSet(format)) {
            expression = XPathText.timeExpression(format, zone, one);
        } else {
            expression = key;
        }
        if (entry.defaultValue() != null && entry.metaFallback() != null) {
            // The order the user gave (a record field, else a header, else a value): the stream's header where the
            // input gives none, the default only where the stream has none of them either.
            return "if (" + entryHas(entry) + ") then " + expression + " else (" + metaFallbackText(entry) + ", "
                   + XPathText.literal(entry.defaultValue()) + ")[1]";
        }
        if (entry.defaultValue() != null) {
            return XPathText.defaultText(entryHas(entry), expression, entry.defaultValue());
        }
        if (entry.metaFallback() != null) {
            // A record whose input gives none (a stand-in for none left out) takes the stream's, as the user chose.
            return "if (" + entryHas(entry) + ") then " + expression + " else " + metaFallbackText(entry);
        }
        return expression;
    }

    private void writeValue(final XmlElement element, final FieldMapping entry) {
        if (entry.value() != null) {
            element.setText(entry.value());
        } else if (entry.rollover()) {
            writeRolledOver(element, entry);
        } else if (isSet(entry.timeFallback())) {
            writeWithFallback(element, entry);
        } else {
            warnOfSeveral(element, entry);
            if (!entry.repeat()) {
                warnOfRendered(element, entry);
            }
            element.addElement(XSL, "value-of", "select", valueExpression(entry));
        }
    }

    // A time of day on a date that doesn't move on by itself (a header's date joined with each line's time): a time
    // earlier than the one before it on the same date is the next day. The stream's last time and the days added are
    // one value kept with stroom:put, read before and written after, the put's argument depending on both, so
    // Saxon's lazy evaluation can't reorder them. A new date (a new header) starts again at no days. Stroom's own
    // completion of a dateless time moves it back a month instead.
    private void writeRolledOver(final XmlElement element, final FieldMapping entry) {
        final String key = XPathText.literal("mcp-rollover:" + entry.strippedPath());
        element.addElement(XSL, "variable", "name", "mcp_iso", "select", "string(" + valueExpression(entry) + ")");
        final XmlElement choose = element.addElement(XSL, "choose");
        choose.addElement(XSL, "when", "test", "$mcp_iso = ''");
        final XmlElement otherwise = choose.addElement(XSL, "otherwise");
        otherwise.addElement(XSL, "variable", "name", "mcp_state", "select",
                "tokenize(string(stroom:get(" + key + ")), '\\|')");
        otherwise.addElement(XSL, "variable", "name", "mcp_days", "select",
                "if (count($mcp_state) lt 2 or substring($mcp_state[1], 1, 10) ne substring($mcp_iso, 1, 10)) then 0 "
                + "else xs:integer($mcp_state[2]) + (if ($mcp_iso lt $mcp_state[1]) then 1 else 0)");
        otherwise.addElement(XSL, "value-of", "select", "stroom:put(" + key + ", concat($mcp_iso, '|', $mcp_days))");
        otherwise.addElement(XSL, "value-of", "select",
                "if ($mcp_days eq 0) then $mcp_iso else format-dateTime(xs:dateTime($mcp_iso) + $mcp_days * "
                + "xs:dayTimeDuration('P1D'), '[Y0001]-[M01]-[D01]T[H01]:[m01]:[s01].[f001]Z')");
    }

    // A time that doesn't parse (Stroom's format-date gives nothing) written as the stream meta time the user agreed
    // to, with a warning naming the record, in place of an empty time the schema refuses.
    private void writeWithFallback(final XmlElement element, final FieldMapping entry) {
        element.addElement(XSL, "variable", "name", "mcp_time", "select", "string(" + valueExpression(entry) + ")");
        final XmlElement choose = element.addElement(XSL, "choose");
        choose.addElement(XSL, "when", "test", "$mcp_time != ''").addElement(XSL, "value-of", "select", "$mcp_time");
        final XmlElement otherwise = choose.addElement(XSL, "otherwise");
        otherwise.addElement(XSL, "sequence", "select", "stroom:log('WARN', concat("
                                                        + XPathText.literal(entry.strippedPath() + ": the time didn't "
                                                                            + "parse, so the stream's "
                                                                            + entry.timeFallback()
                                                                            + " is written, record ")
                                                        + ", stroom:record-no()))");
        otherwise.addElement(XSL, "value-of", "select", "stroom:meta(" + XPathText.literal(entry.timeFallback()) + ")");
    }

    // A warning logged where an entry without repeat reads several values from its own xpath: the first is written.
    // Seen in testing: a group list split with tokenize() but not repeated; a field gives one value per name, and
    // lookups, joins and any_of read one already. The log call writes nothing, so the output is the same.
    private void warnOfSeveral(final XmlElement parent, final FieldMapping entry) {
        if (entry.repeat() || entry.value() != null || !isSet(entry.xpath())) {
            return;
        }
        final String values = entryRef(entry);
        parent.addElement(XSL, "if", "test", "count(" + values + ") gt 1")
                .addElement(XSL, "sequence", "select", "stroom:log('WARN', concat('Several values (', count("
                                                       + values + "), ') for ', "
                                                       + XPathText.literal(entry.strippedPath() + ", "
                                                                           + SEVERAL_VALUES)
                                                       + ", stroom:record-no()))");
    }

    // --- XSLT ---

    /// @param node An element of a rule's tree.
    /// @return The test that it has a value to write (any of the inputs below it has one), or null if it is always
    /// written.
    String testOf(final EventNode node) {
        if (node.shared != null) {
            return null;     // the shared template decides; its parent is written whatever the record holds
        }
        if (node.group != null && (frames.isEmpty() || frames.getLast().node() != node)) {
            return groupTest(node.group);     // from outside: whether it has items
        }
        if (node.leaf != null) {
            return leafTest(node.leaf);
        }
        final List<String> tests = new ArrayList<>();
        for (final EventNode kid : node.kids.values()) {
            tests.add(testOf(kid));
        }
        for (final EventNode.DataEntry entry : node.data) {
            tests.add(leafTest(entry.entry()));
        }
        if (tests.isEmpty() || tests.contains(null)) {
            return null;
        }
        return anyOf(tests);
    }

    // Tests joined by or, each once; one narrowing another of them (`$user and matches(...)`, a Domain's beside its
    // Id's `$user`) left out, as the other holds wherever it does.
    private static String anyOf(final List<String> tests) {
        final Set<String> distinct = new LinkedHashSet<>(tests);
        return distinct.stream()
                .filter(test -> distinct.stream().noneMatch(other -> test.startsWith(other + " and ")))
                .collect(Collectors.joining(" or "));
    }

    private void emit(final XmlElement parent, final EventNode node, final String enclosing, final boolean inline) {
        final List<Item> list = new ArrayList<>();
        int n = 0;
        for (final EventNode kid : node.kids.values()) {
            list.add(new Item(kid.child.index(), 0, n++, kid, null));
        }
        n = 0;
        for (final EventNode.DataEntry entry : node.data) {
            list.add(new Item(entry.child().index(), 1, n++, null, entry));
        }
        list.sort(Comparator.comparingInt(Item::index).thenComparingInt(Item::isData).thenComparingInt(Item::n));
        final Map<Integer, Run> runs = new HashMap<>();
        if (frames.isEmpty()) {
            // A group's Data read its item: written in its loop, never as a template of their own.
            for (final Run run : dataPlan(node)) {
                runs.put(run.start(), run);
            }
        }
        int dataAt = -1;
        int skip = 0;
        final Set<String> containers = new HashSet<>();
        for (final Item item : list) {
            if (item.data() != null) {
                dataAt++;
                if (skip > 0) {
                    skip--;
                    continue;
                }
                final FieldMapping data = item.data().entry();
                if (data.dataParent() != null) {
                    // Its container, with every entry of the node's written in it, where the first of them goes.
                    final String outer = data.dataParent().split("/", 2)[0];
                    if (containers.add(outer)) {
                        emitContainer(parent, outer, node.data.stream()
                                .map(EventNode.DataEntry::entry)
                                .filter(e -> e.dataParent() != null && outer.equals(e.dataParent().split("/", 2)[0]))
                                .toList(), enclosing);
                    }
                    continue;
                }
                if (runs.containsKey(dataAt)) {
                    // Data entries other rules write the same way, in a row: their template, in their place.
                    final Run run = runs.get(dataAt);
                    final List<FieldMapping> entries = node.data.subList(dataAt, Math.min(node.data.size(),
                            dataAt + run.length())).stream().map(EventNode.DataEntry::entry).toList();
                    invoke(parent, dataTemplate(run.tokens(), entries));
                    skip = run.length() - 1;
                    continue;
                }
                emitData(parent, item.data().entry(), enclosing);
            } else if (item.node().shared != null) {
                final XmlElement call = parent.addElement(XSL, "call-template", "name",
                        item.node().shared.template());
                item.node().shared.withParams().forEach((name, select) -> call.addElement(XSL, "with-param",
                        "name", name, "select", select));
            } else if (item.node().group != null) {
                emitGroup(parent, item.node());
            } else if (item.node().repeat != null) {
                // One element per value: the loop stands in for the guard, and the leaf below reads the current
                // value.
                // A repeated mask's unnamed bits are said once, before the loop.
                warnOfRendered(parent, item.node().repeat);
                final XmlElement loop = parent.addElement(XSL, "for-each", "select", repeatItems(item.node().repeat));
                emitElement(loop, item.node(), testOf(item.node()), true);
            } else if (!inline && shareable(item.node()) && shared.contains(key(item.node()))) {
                invoke(parent, templateFor(item.node()));
            } else {
                emitElement(parent, item.node(), enclosing, inline);
            }
        }
    }

    // A Data element holding Data entries (their data_parent's outermost Name): written only when one of them has a
    // value, each inside it, an entry with a deeper data_parent in a container of its own there.
    private void emitContainer(final XmlElement parent,
                               final String name,
                               final List<FieldMapping> entries,
                               final String enclosing) {
        // A repeated entry's test is already exists() over its values with text (leafTest): wrapping it again made
        // exists(false), always true, and wrote an empty container.
        final List<String> tests = entries.stream()
                .map(this::leafTest)
                .toList();
        final String test = tests.contains(null)
                ? null
                : anyOf(tests);
        final boolean guarded = isSet(test) && !test.equals(enclosing);
        final XmlElement holder = guarded
                ? parent.addElement(XSL, "if", "test", test)
                : parent;
        final XmlElement container = holder.addElement(ns, "Data", "Name", name);
        final Set<String> inner = new HashSet<>();
        for (final FieldMapping entry : entries) {
            final String[] parents = entry.dataParent().split("/", 2);
            if (parents.length == 1) {
                emitData(container, entry, guarded
                        ? test
                        : enclosing);
            } else {
                final String next = parents[1].split("/", 2)[0];
                if (inner.add(next)) {
                    emitContainer(container, next, entries.stream()
                            .filter(e -> e.dataParent().contains("/"))
                            .map(e -> e.withDataParent(e.dataParent().split("/", 2)[1]))
                            .filter(e -> next.equals(e.dataParent().split("/", 2)[0]))
                            .toList(), guarded
                            ? test
                            : enclosing);
                }
            }
        }
    }

    // A Data entry: mcp:data(name, value) when its guard is only that the value is present, else an xsl:if around
    // the element (or a loop over repeated values).
    private void emitData(final XmlElement parent, final FieldMapping entry, final String enclosing) {
        if (entry.isGroup()) {
            emitDataGroup(parent, entry);
            return;
        }
        if (entry.dataPerPair()) {
            emitDataPerPair(parent, entry);
            return;
        }
        if (entry.dataPerChange()) {
            emitDataPerChange(parent, entry);
            return;
        }
        final XmlElement holder;
        if (entry.repeat()) {
            warnOfRendered(parent, entry);
            holder = parent.addElement(XSL, "for-each", "select", repeatItems(entry));
        } else {
            final String test = leafTest(entry);
            final boolean guarded = isSet(test) && !test.equals(enclosing);
            if (entry.value() == null && dataFunctionWanted && guarded) {
                // The values' variable, passed whole: the function writes the first.
                final String expression = valueExpression(entry);
                final String values = expression.endsWith("[1]")
                        ? expression.substring(0, expression.length() - 3)
                        : expression;
                if (VARIABLE_ONLY.matcher(values).matches()
                    && (test.equals(values) || test.equals("exists(" + values + ")"))) {
                    dataFunctionUsed = true;
                    warnOfSeveral(parent, entry);
                    warnOfRendered(parent, entry);
                    parent.addElement(XSL, "sequence", "select", "mcp:" + dataFunction + "("
                                                                 + XPathText.literal(entry.dataName()) + ", "
                                                                 + values + ")");
                    return;
                }
            }
            holder = guarded
                    ? parent.addElement(XSL, "if", "test", test)
                    : parent;
            warnOfSeveral(holder, entry);
            warnOfRendered(holder, entry);
        }
        final XmlElement element = holder.addElement(ns, "Data", "Name", entry.dataName());
        if (entry.value() != null) {
            // A literal element's attributes are value templates: a brace in a constant is doubled.
            element.set("Value", entry.value().replace("{", "{{").replace("}", "}}"));
        } else {
            final String expression = valueExpression(entry);
            if ("interpolated".equals(style.dataValues()) && expression.indexOf('{') < 0
                && expression.indexOf('}') < 0) {
                element.set("Value", "{" + expression + "}");
            } else {
                element.addElement(XSL, "attribute", "name", "Value", "select", expression);
            }
        }
    }

    // A name/value list's Data per pair (ListPair, 2026-11-23): a loop over the pairs it writes, each a Data named by
    // its pair's name, holding its value.
    private void emitDataPerPair(final XmlElement parent, final FieldMapping entry) {
        final ListPair pair = entry.pair();
        final String items = itemsVariable(parent, pairItems);
        parent.addElement(XSL, "variable", "name", items, "select", source(null, entry.xpath(), null));
        final XmlElement loop = parent.addElement(XSL, "for-each", "select", "$" + items);
        final XmlElement element = loop.addElement(ns, "Data");
        element.addElement(XSL, "attribute", "name", "Name", "select", dataNameCall(pair.nameOfItem(), items));
        element.addElement(XSL, "attribute", "name", "Value", "select", pair.valueOfItem());
    }

    // The Name of a Data written in a loop over the items a variable holds: the item's name, as the element's Data
    // are named (leading underscores dropped, ChangeData.nameFunction).
    private String dataNameCall(final String nameOfItem, final String items) {
        return "mcp:" + dataNameFunction + "(" + nameOfItem + ", (for $item in $" + items + " return $item/"
               + nameOfItem + "), position())";
    }

    // An old/new list's Data per property on its side (ListChange, 2026-11-23): a loop over the properties it writes,
    // each a Data named by its property, holding its old value (Before) or its new value (After): a single value
    // unwrapped, a structured one nested Data by its shape (ChangeData, 2026-12-02). In a group's fields the list is
    // a key of the item.
    private void emitDataPerChange(final XmlElement parent, final FieldMapping entry) {
        final ListChange change = entry.change();
        final String items = frames.isEmpty()
                ? source(null, entry.xpath(), null)
                : itemXpath(entry.item(), entry.xpath());
        final String variable = itemsVariable(parent, changeItems);
        parent.addElement(XSL, "variable", "name", variable, "select", items);
        final XmlElement loop = parent.addElement(XSL, "for-each", "select", "$" + variable);
        loop.addElement(XSL, "sequence", "select", ChangeData.call(changeFunction, dataNameCall(change.nameOfItem(),
                variable), change.sideOfItem()));
    }

    // The name of a Data per pair's (or per property's) items variable: the base, numbered past those the element
    // written into declares already (chat 211: the catch-all's Data per pair of two lists declared one name twice,
    // the second shadowing the first, so an Unknown event lost one list's pairs and wrote the other's twice).
    private String itemsVariable(final XmlElement parent, final String base) {
        final Set<String> taken = new HashSet<>();
        parent.iterElements(XSL, "variable").forEach(variable -> taken.add(variable.get("name")));
        final String name = XsltNames.uniqueName(base, taken, style.naming());
        itemsVariables.add(name);
        return name;
    }

    // A Data entry written out in full, as a template would hold it: equal tokens write the same Data.
    private String dataToken(final FieldMapping entry) {
        if (entry.repeat() || entry.dataParent() != null || entry.isGroup()) {
            if (!tokenCache.containsKey(entry)) {
                tokenCache.put(entry, "#repeat-" + repeatTokens++);     // a loop over values: never shared
            }
            return tokenCache.get(entry);
        }
        if (!tokenCache.containsKey(entry)) {
            final XmlElement holder = XmlElement.create(null, "fragment");
            inScope(holder, () -> emitData(holder, entry, null));
            tokenCache.put(entry, XmlSerialiser.toXml(holder));
        }
        return tokenCache.get(entry);
    }

    private List<String> tokens(final EventNode node) {
        return node.data.stream().map(entry -> dataToken(entry.entry())).toList();
    }

    // Runs of Data entries several rules write the same way, in a row, data_run_min or more: each written once as a
    // template. Greedily, the run saving most first; each rule keeps its Data in order, so its Events don't change
    // (asked for by the user: a FortiGate translation wrote the same thirty Data entries in four rules).
    private void chooseDataRuns(final List<Rooted> roots) {
        if ("inline".equals(style.layout())) {
            return;
        }
        final List<List<String>> lists = new ArrayList<>();
        final List<List<String>> writers = new ArrayList<>();
        final Map<List<String>, Integer> index = new HashMap<>();
        for (final Rooted rooted : roots) {
            collectData(rooted.root(), rooted.rule().name(), lists, writers, index);
        }
        final int[] counts = writers.stream().mapToInt(List::size).toArray();
        final List<DataRuns.Choice> choices = DataRuns.choose(lists, counts, style.dataRunMin());
        for (final DataRuns.Choice choice : choices) {
            final DataRuns.Spot first = choice.spots().getFirst();
            final List<String> best = List.copyOf(lists.get(first.list()).subList(first.start(),
                    first.start() + choice.length()));
            final List<String> runUsers = new ArrayList<>();
            for (final DataRuns.Spot spot : choice.spots()) {
                dataPlans.computeIfAbsent(lists.get(spot.list()), ignored -> new ArrayList<>())
                        .add(new Run(spot.start(), choice.length(), best));
                writers.get(spot.list()).stream().filter(u -> !runUsers.contains(u)).forEach(runUsers::add);
            }
            dataUsers.put(best, runUsers);
        }
    }

    private void collectData(final EventNode node,
                             final String rule,
                             final List<List<String>> lists,
                             final List<List<String>> writers,
                             final Map<List<String>, Integer> index) {
        if (node.group != null) {
            return;     // its Data read its items: written in its loop
        }
        for (final EventNode kid : node.kids.values()) {
            collectData(kid, rule, lists, writers, index);
        }
        if (!node.data.isEmpty()) {
            final List<String> tokens = tokens(node);
            if (!index.containsKey(tokens)) {
                index.put(tokens, lists.size());
                lists.add(tokens);
                writers.add(new ArrayList<>());
            }
            final List<String> those = writers.get(index.get(tokens));
            if (!those.contains(rule)) {
                those.add(rule);
            }
        }
    }

    private List<Run> dataPlan(final EventNode node) {
        if (node.data.isEmpty() || dataPlans.isEmpty()) {
            return List.of();
        }
        return dataPlans.getOrDefault(tokens(node), List.of());
    }

    // The template writing a run of Data entries, named after its first and last, made once.
    private String dataTemplate(final List<String> run, final List<FieldMapping> entries) {
        if (!dataTemplates.containsKey(run)) {
            final String naming = style.naming();
            final Set<String> taken = takenTemplateNames();
            final List<String> words = new ArrayList<>();
            for (final FieldMapping entry : List.of(entries.getFirst(), entries.getLast())) {
                final String word = ToolText.strip(NOT_ALPHANUMERIC.matcher(or(entry.dataName(), "")).replaceAll("-"),
                        "-").toLowerCase(Locale.ROOT);
                words.add(word.isEmpty()
                        ? "data"
                        : word);
            }
            final String name = XsltNames.uniqueName(own(XsltNames.styleName("data-" + words.get(0) + "-to-"
                                                                             + words.get(1), naming)), taken, naming);
            final XmlElement template = newTemplate(name);
            dataTemplates.put(run, name);
            final String key = "data run " + name;
            templates.put(key, new NamedTemplate(name, template));
            users.put(key, dataUsers.getOrDefault(run, List.of()));
            inScope(template, () -> entries.forEach(entry -> emitData(template, entry, null)));
        }
        return dataTemplates.get(run);
    }

    private Set<String> takenTemplateNames() {
        final Set<String> taken = new HashSet<>();
        templates.values().forEach(template -> taken.add(template.name()));
        m.shared().forEach(use -> taken.add(use.template()));
        taken.addAll(ruleNames.values());
        taken.add(recordMode());
        taken.add(itemModeName());
        return taken;
    }

    private String repeatItems(final FieldMapping entry) {
        final Source given = sourceOf(entry);
        return itemsOf(given.field(), given.xpath(), given.scope());
    }

    private void emitElement(final XmlElement parent,
                             final EventNode node,
                             final String enclosing,
                             final boolean inline) {
        // Working out the guard reads every field below; declare them only if the guard is written.
        final Map<String, String> outer = scope;
        scope = new LinkedHashMap<>();
        final String test = testOf(node);
        final Map<String, String> used = scope;
        scope = outer;
        // EventDetail/Unknown is never guarded: the schema requires an action element, so leaving it out when its
        // Data are all empty fails the Event, where Unknown (all of whose content is optional) written empty is valid.
        // Seen: text records with no stack trace, their Unknown's only Data the trace's, written with no action
        // element.
        final boolean unknown = node.leaf == null && "Unknown".equals(node.child.name())
                                && "EventDetail".equals(parent.localName());
        final boolean guarded = !unknown && isSet(test) && !test.equals(enclosing);
        if (guarded) {
            used.forEach(scope::putIfAbsent);
        }
        final XmlElement holder = guarded
                ? parent.addElement(XSL, "if", "test", test)
                : parent;
        final XmlElement element = holder.addElement(ns, node.child.name());
        if (node.leaf != null) {
            writeValue(element, node.leaf);
        } else {
            emit(element, node, isSet(test)
                    ? test
                    : enclosing, inline);
        }
    }

    // --- groups: an element written once per item ---

    // A group's element, once per item: a loop over the items (nested loops for nested groups, as deep as the mapping
    // nests them, never a recursion following the input), the item held in the loop's variable, which its fields'
    // reads read.
    private void emitGroup(final XmlElement parent, final EventNode node) {
        final XmlElement loop = openLoop(parent, node.group, node);
        try {
            emitElement(loop, node, null, true);
        } finally {
            frames.removeLast();
        }
    }

    // A Data group: a Data element of its Name per item, holding its Data entries (written only when one has a
    // value), as data_parent's container is.
    private void emitDataGroup(final XmlElement parent, final FieldMapping entry) {
        final XmlElement loop = openLoop(parent, entry, null);
        try {
            final List<String> tests = entry.group().fields().stream().map(this::leafTest).toList();
            final String test = tests.contains(null)
                    ? null
                    : anyOf(tests);
            final XmlElement holder = isSet(test)
                    ? loop.addElement(XSL, "if", "test", test)
                    : loop;
            final XmlElement container = holder.addElement(ns, "Data", "Name", entry.dataName());
            for (final FieldMapping field : entry.group().fields()) {
                emitData(container, field, test);
            }
        } finally {
            frames.removeLast();
        }
    }

    // The loop over a group's items, its item in a variable, the group pushed as the innermost frame (the caller
    // pops it). A zip's lists are held in variables declared before the loop, which runs over their positions.
    private XmlElement openLoop(final XmlElement parent, final FieldMapping entry, final EventNode node) {
        final FieldGroup group = entry.group();
        final ItemSource source = group.forEach();
        final Map<String, String> lists = new LinkedHashMap<>();
        final String items;
        if (ItemSource.ZIP.equals(source.kind())) {
            for (final Map.Entry<String, String> list : source.zip().entrySet()) {
                final String variable = loopName(group.itemName() + "-" + list.getKey());
                parent.addElement(XSL, "variable", "name", variable, "select", listOf(source, list.getValue()));
                lists.put(list.getKey(), "$" + variable);
            }
            items = "1 to count(" + lists.values().iterator().next() + ")";
        } else {
            items = itemsOf(source);
        }
        final String variable = loopName(group.itemName());
        final XmlElement loop = parent.addElement(XSL, "for-each", "select", items);
        loop.addElement(XSL, "variable", "name", variable, "select", ".");
        frames.add(new Frame(entry, variable, lists, node));
        return loop;
    }

    // The variable a loop holds its item (or a zip one of its lists) in: one name for the stylesheet, taken by no
    // field's variable.
    private String loopName(final String base) {
        return loopNames.computeIfAbsent(base, ignored -> {
            final String naming = style.naming();
            final Set<String> taken = new HashSet<>(names.values());
            taken.addAll(maps.values());
            taken.addAll(keep);
            taken.addAll(dicts.values());
            taken.addAll(loopNames.values());
            final String name = XsltNames.uniqueName(XsltNames.styleName(base, naming), taken, naming);
            keep.add(name);
            return name;
        });
    }

    // Whether a group has items: exists() over them, a zip's first list (they are as long as one another).
    private String groupTest(final FieldMapping entry) {
        final ItemSource source = entry.group().forEach();
        if (ItemSource.ZIP.equals(source.kind())) {
            return "exists(" + listOf(source, source.zip().values().iterator().next()) + ")";
        }
        return "exists(" + itemsOf(source) + ")";
    }

    // A group's items, read where the loop is: a split's pieces (trimmed, empty ones and nil values dropped), or an
    // array's members (a JSON array's, one object as one item; an XML or Data Splitter element repeated).
    private String itemsOf(final ItemSource source) {
        if (ItemSource.SPLIT.equals(source.kind())) {
            return "(" + pieces(base(source, source.split(), false), source.on()) + ")[normalize-space(.)]" + nil();
        }
        return members(base(source, source.array(), true));
    }

    // One of a zip's lists: its field split on 'on' (every piece kept, empty ones too, so positions pair), or its
    // values.
    private String listOf(final ItemSource source, final String field) {
        if (source.on() != null) {
            return "(" + pieces(base(source, field, false), source.on()) + ")";
        }
        return members(base(source, field, "json".equals(m.input())));
    }

    /// @param values    The values split.
    /// @param separator The separator, a literal.
    /// @return Each value's text split on a literal separator (Saxon's q flag: no regex over the whole value), each
    /// piece trimmed: a split group's items (before empty pieces are dropped), or a zip's list.
    static String pieces(final String values, final String separator) {
        return "(" + values + ") ! tokenize(string(.), " + XPathText.literal(separator) + ", 'q') ! " + TRIM;
    }

    // An array's members: a JSON array's (one object, not in an array, as one item), else the nodes as they are.
    private String members(final String values) {
        return "json".equals(m.input())
                ? jsonMembers(values)
                : values;
    }

    /// @param values A JSON input.
    /// @return Its members: an array's, or one object (not in an array) as one.
    static String jsonMembers(final String values) {
        return "(" + values + ")/(if (self::*:array) then * else .)";
    }

    // Where a source's field is read: the record (a group in none, or scope record) or an item. Elements: a Data
    // Splitter's data elements rather than their values, which an array's members are.
    private String base(final ItemSource source, final String field, final boolean elements) {
        final boolean record = source.readsRecord() || (frames.isEmpty() && source.item() == null)
                               || derived.containsKey(field);
        if (!record) {
            final String read = keyOf(frameOf(source.item()), field);
            return elements
                    ? withoutValue(read)
                    : read;
        }
        final String held = source(field, null, source.readsRecord()
                ? "record"
                : null);
        // An array a field's text is (json_fields): its parsed array, whose members are the items.
        final String read = elements && m.jsonFields().contains(field)
                ? "mcp:json-to-xml((" + held + ")[1])/*"
                : held;
        final String selector = elements && !derived.containsKey(field)
                ? withoutValue(read)
                : read;
        if (frames.isEmpty()) {
            return selector;     // read where the loop starts, with the record as context
        }
        if (!groupInputs.containsKey(selector)) {
            final String naming = style.naming();
            final Set<String> taken = new HashSet<>(names.values());
            taken.addAll(maps.values());
            taken.addAll(keep);
            taken.addAll(dicts.values());
            taken.addAll(groupInputs.values());
            groupInputs.put(selector, XsltNames.uniqueName(XsltNames.styleName(field, naming), taken, naming));
        }
        final String name = groupInputs.get(selector);
        keep.add(name);
        scope.putIfAbsent(name, selector);
        return "$" + name;
    }

    // A Data Splitter field's data elements, not their values.
    private String withoutValue(final String read) {
        return "data_splitter".equals(m.input()) && read.endsWith("/@value")
                ? read.substring(0, read.length() - "/@value".length())
                : read;
    }

    // The frame of the group whose item is named (null or "" for the innermost).
    private Frame frameOf(final String item) {
        if (item == null || item.isEmpty()) {
            return frames.getLast();
        }
        for (int i = frames.size() - 1; i >= 0; i--) {
            if (item.equals(frames.get(i).group().group().itemName())) {
                return frames.get(i);
            }
        }
        return frames.getLast();     // refused when the mapping is read
    }

    // The item itself: a split's piece, an array's member (a Data Splitter element's value).
    private String selfOf(final Frame frame) {
        final String variable = "$" + frame.variable();
        return ItemSource.ARRAY.equals(frame.group().group().forEach().kind()) && "data_splitter".equals(m.input())
                ? variable + "/@value"
                : variable;
    }

    // A key of the item: a zip's value of that name at the item's position, or an array member's key (a dotted path
    // of JSON keys, an XML path, a Data Splitter data name).
    private String keyOf(final Frame frame, final String key) {
        final String variable = "$" + frame.variable();
        final ItemSource source = frame.group().group().forEach();
        if (ItemSource.ZIP.equals(source.kind()) && frame.lists().containsKey(key)) {
            return frame.lists().get(key) + "[" + variable + "]";
        }
        if (ItemSource.SPLIT.equals(source.kind())) {
            return variable;     // refused when the mapping is read: a piece of text has no keys
        }
        return variable + "/" + XPathText.fieldText(m, key);
    }

    // A field of a group read from its item (or an outer group's): its key, or the item itself.
    private String itemField(final String item, final String key) {
        if (key != null && derived.containsKey(key)) {
            return source(key, null, null);     // an extraction is of the record
        }
        final Frame frame = frameOf(item);
        return key == null
                ? selfOf(frame)
                : keyOf(frame, key);
    }

    // A group field's input, read from the item: as sourceOf gives one, its reads an expression of the loop's
    // variables (ITEM_SCOPE), so it is read where it is. Null for a constant.
    private Source itemSourceOf(final FieldMapping entry) {
        final String item = entry.item();
        if (entry.lookup() != null) {
            final Lookup lookup = entry.lookup();
            referenceMaps.add(lookup.map());
            final String key;
            if (lookup.keyFields() != null) {
                key = LookupKeys.keyText(lookup.keyFields().stream().map(field -> itemField(item, field)).toList());
            } else {
                key = XPathText.keyText(lookup.xpath() != null
                        ? itemXpath(item, lookup.xpath())
                        : itemField(item, lookup.field()));
            }
            return new Source(null, XPathText.lookupText(lookup.map(), key, lookup.path()), ITEM_SCOPE);
        }
        final String keySource = hasAnyOf(entry)
                ? XPathText.anyOfText(entry.anyOf().stream().map(field -> itemField(item, field)).toList(), nil())
                : null;
        if (isSet(entry.dictionary())) {
            final String key = XPathText.keyText(keySource != null
                    ? keySource
                    : itemField(item, entry.field()));
            return new Source(null, XPathText.dictionaryLookupText(dictVariable(entry.dictionary(), "map"), key),
                    ITEM_SCOPE);
        }
        if (keySource != null) {
            return new Source(null, keySource, ITEM_SCOPE);
        }
        if (entry.join() != null) {
            return new Source(null, XPathText.joinText(entry.join().stream().map(field -> itemField(item, field))
                    .toList(), entry.joinSeparator(), nil()), ITEM_SCOPE);
        }
        if (entry.field() != null || item != null) {
            return new Source(null, itemField(item, entry.field()), ITEM_SCOPE);
        }
        if (entry.xpath() != null) {
            return new Source(null, itemXpath(item, entry.xpath()), ITEM_SCOPE);
        }
        return null;
    }

    // An xpath of a group's field, read with the item as its context.
    private String itemXpath(final String item, final String xpath) {
        return "$" + frameOf(item).variable() + " ! (" + JSON_CALL.matcher(xpath)
                .replaceAll(Matcher.quoteReplacement("mcp:json-to-xml(")) + ")";
    }

    // Before the rule's Event, the check that each zip's lists are as long as one another: a record whose lists
    // differ is logged (ERROR) with the lists' lengths and its number, and its event isn't written, as pairing them
    // by position would pair the wrong values. Returns where the Event goes.
    private XmlElement zipGuard(final XmlElement home, final EventNode tree) {
        final List<String> checks = zipChecks(tree);
        if (checks.isEmpty()) {
            return home;
        }
        logsRecordNo = true;
        final String found = "(" + String.join(", ", checks) + ")[1]";
        final XmlElement choose = home.addElement(XSL, "choose");
        choose.addElement(XSL, "when", "test", "exists(" + found + ")")
                .addElement(XSL, "sequence", "select", "stroom:log('ERROR', concat(" + found + ", "
                                                       + XPathText.literal(", so the event is not written: record ")
                                                       + ", stroom:record-no()))");
        return choose.addElement(XSL, "otherwise");
    }

    // The checks of the zips of the groups in the tree.
    private List<String> zipChecks(final EventNode node) {
        final List<String> out = new ArrayList<>();
        if (node.group != null) {
            out.addAll(zipChecks(node.group));
            return out;
        }
        node.data.stream().filter(data -> data.entry().isGroup())
                .forEach(data -> out.addAll(zipChecks(data.entry())));
        node.kids.values().forEach(kid -> out.addAll(zipChecks(kid)));
        return out;
    }

    // A group's zip check (the lists' lengths, as text, if they differ, else nothing), and those of the zips inside
    // it, each for every item of the groups around it.
    private List<String> zipChecks(final FieldMapping entry) {
        final List<String> out = new ArrayList<>();
        final ItemSource source = entry.group().forEach();
        final boolean zip = ItemSource.ZIP.equals(source.kind());
        if (zip) {
            final List<String> counts = source.zip().values().stream()
                    .map(field -> "count(" + listOf(source, field) + ")")
                    .toList();
            final List<String> said = new ArrayList<>();
            final List<String> lists = List.copyOf(source.zip().values());
            for (int i = 0; i < lists.size(); i++) {
                said.add(XPathText.literal((i == 0
                        ? ""
                        : ", ") + lists.get(i) + " ") + ", " + counts.get(i));
            }
            out.add("if (count(distinct-values((" + String.join(", ", counts) + "))) gt 1) then concat("
                    + XPathText.literal(entry.strippedPath() + ": the lists zipped by position differ in length (")
                    + ", " + String.join(", ", said) + ", ')') else ()");
        }
        final List<FieldMapping> inner = entry.group().fields().stream().filter(FieldMapping::isGroup)
                .filter(XsltGenerator::hasZip).toList();
        if (inner.isEmpty()) {
            return out;
        }
        final Map<String, String> lists = new LinkedHashMap<>();
        if (zip) {
            source.zip().forEach((name, field) -> lists.put(name, "(" + listOf(source, field) + ")"));
        }
        final String items = zip
                ? "1 to count(" + lists.values().iterator().next() + ")"
                : itemsOf(source);
        final String variable = "mcp_i" + frames.size();
        frames.add(new Frame(entry, variable, lists, null));
        try {
            final List<String> below = new ArrayList<>();
            inner.forEach(group -> below.addAll(zipChecks(group)));
            out.add("(for $" + variable + " in " + items + " return (" + String.join(", ", below) + "))");
        } finally {
            frames.removeLast();
        }
        return out;
    }

    private static boolean hasZip(final FieldMapping entry) {
        return FieldGroup.everyEntry(List.of(entry)).stream()
                .anyMatch(group -> group.isGroup() && ItemSource.ZIP.equals(group.group().forEach().kind()));
    }


    // --- named templates for fragments that repeat ---

    // Elements with children, or leaves read from the record; constant leaves aren't worth a template.
    private static boolean shareable(final EventNode node) {
        if (node.shared != null || node.group != null) {      // already a call, or a group's loop
            return false;
        }
        return node.leaf == null || node.leaf.value() == null;
    }

    // The node's path and the node written out in full with its guard, so equal keys mean the same element with the
    // same output for any record. Only the same path is shared: an EventSource/Client/IPAddress and a
    // Destination/Device/IPAddress read from one field stay apart, as they mean different things. The action element
    // alone may differ (Network's Deny and Permit, Authenticate and View): a Source, a Destination or a Data list below
    // it means the same whichever it is (seen: four Network rules each writing the same Source, Destination and
    // thirty Data, 93 KB of XSLT).
    private String key(final EventNode node) {
        if (!keys.containsKey(node)) {
            final XmlElement holder = XmlElement.create(null, "fragment");
            inScope(holder, () -> emitElement(holder, node, null, true));
            keys.put(node, MappingFacts.actionFree(node.path) + "\n" + XmlSerialiser.toXml(holder));
        }
        return keys.get(node);
    }

    // Keep a variable only where it helps. Every field is first read into one at the top of the template; a field
    // read fewer than style.variable_min_reads times goes back inline, and a variable whose reads all sit in one rule
    // (one xsl:when) is declared at the start of that rule instead of the top.
    private void tidyVariables(final XmlElement template) {
        final List<XmlElement> branches = new ArrayList<>();
        for (final XmlElement choose : template.childElements(XSL, "choose")) {
            branches.addAll(choose.childElements());
        }
        final Map<XmlNode, XmlElement> homes = new IdentityHashMap<>();
        for (final XmlElement branch : branches) {
            for (final XmlNode below : branch.iter()) {
                if (below != branch) {
                    homes.put(below, branch);
                }
            }
        }
        final Map<String, String> raw = new HashMap<>();
        names.forEach((selector, name) -> raw.put(name, selector));
        // Where each name is read, found once and kept as reads are inlined (each variable used to scan every
        // element, and each inlining every selector: quadratic in the fields a template reads).
        final Map<String, Set<Read>> readers = new HashMap<>();
        for (final XmlElement el : template.iterElements()) {
            for (final String attribute : READ_ATTRIBUTES) {
                indexRead(readers, new Read(el, attribute));
            }
        }
        final Map<String, Set<String>> rawReaders = new HashMap<>();
        raw.forEach((other, selector) -> indexRawRead(rawReaders, other, selector));
        final Map<XmlElement, Integer> placed = new IdentityHashMap<>();
        for (final XmlElement variable : template.childElements(XSL, "variable")) {
            final String name = variable.get("name");
            final String select = variable.get("select");
            // A Data per pair's or per property's items are no field's value: never inlined (eval case 134,
            // 2026-12-02: one at a shared template's top was, its selector unknown, and generation failed).
            if (keep.contains(name) || itemsVariables.contains(name)) {
                continue;
            }
            final Pattern pattern = Pattern.compile("\\$" + Pattern.quote(name) + "(?![\\w.-])",
                    Pattern.UNICODE_CHARACTER_CLASS);
            // A Data element's Value="{...}" (style data_values interpolated) reads it too.
            final List<Read> reads = new ArrayList<>();
            // Every read of a name of name characters alone is indexed: a match of the pattern is a $ followed by
            // the name, then no name character, so the name is the whole run of name characters after the $.
            final List<Read> candidates = NAME_CHARACTERS.matcher(name).matches()
                    ? List.copyOf(readers.getOrDefault(name, Set.of()))
                    : template.iterElements().stream()
                            .flatMap(el -> READ_ATTRIBUTES.stream().map(attribute -> new Read(el, attribute)))
                            .toList();
            for (final Read read : candidates) {
                final XmlElement el = read.element();
                final String value = el.get(read.attribute());
                if (el != variable && within(el, template) && value != null
                    && pattern.matcher(readText(read.attribute(), value)).find()
                    && (!"Value".equals(read.attribute()) || el.is(ns, "Data"))) {
                    reads.add(read);
                }
            }
            // Text two extractions read stays a variable, whatever the style's threshold: each is a regex over it.
            int parsed = 0;
            if (extractedTexts.contains(name)) {
                final Pattern analysed = Pattern.compile("analyze-string\\(string\\(\\$" + Pattern.quote(name)
                                                         + "\\[1\\]\\)");
                for (final Read read : reads) {
                    parsed += count(analysed, read.element().get(read.attribute()));
                }
            }
            // Inlined into a value template, a brace in the expression would be read as one: it stays a variable.
            final String selector = raw.get(name);
            final boolean braced = reads.stream().anyMatch(read -> "Value".equals(read.attribute()))
                                   && (selector.indexOf('{') >= 0 || selector.indexOf('}') >= 0);
            final int readCount = reads.stream()
                    .mapToInt(read -> count(pattern, readText(read.attribute(), read.element().get(read.attribute()))))
                    .sum();
            if (parsed < 2 && !braced && readCount < style.variableMinReads()) {
                template.remove(variable);
                inline(name, select, pattern, reads, raw, rawReaders);
                reads.forEach(read -> indexRead(readers, read));
                continue;
            }
            final Set<XmlElement> rules = Collections.newSetFromMap(new IdentityHashMap<>());
            boolean outside = false;
            for (final Read read : reads) {
                final XmlElement home = homes.get(read.element());
                if (home == null) {
                    outside = true;
                } else {
                    rules.add(home);
                }
            }
            if (rules.size() == 1 && !outside) {
                // A rule's own test sits on its xsl:when, outside the branch, so it counts as the template's.
                final XmlElement branch = rules.iterator().next();
                final int at = placed.getOrDefault(branch, 0);
                branch.insert(at, variable);
                placed.put(branch, at + 1);
            }
        }
    }

    // A variable read too few times, written back where it is read.
    private void inline(final String name,
                        final String select,
                        final Pattern pattern,
                        final List<Read> reads,
                        final Map<String, String> raw,
                        final Map<String, Set<String>> rawReaders) {
        final String selector = raw.get(name);
        final String plain = !xpathNames.contains(name) || MappingFacts.isCall(selector)
                ? selector
                : "(" + selector + ")";
        // A key=value function gives one string at most (as="xs:string?"), so its test reads as normalize-space().
        final boolean oneValue = m.nilValues().isEmpty() && keyed.values().stream()
                .anyMatch(function -> selector.startsWith("mcp:" + function.function() + "(")
                                      && selector.endsWith(")"));
        // A test of whether the input has a value keeps the predicate: any input may give several values (a key
        // given again in a Data Splitter's record, an XML path, an xpath), which normalize-space() would refuse.
        // Seen: a present condition on a repeated key failed every record holding it twice.
        final String hasValue = oneValue
                ? XPathText.hasValueText(selector)
                : select;
        // The first value, as $name[1] reads it: in brackets, as a [1] after a path takes the first of each step's
        // nodes (every data element's @value) rather than the first of all. An xpath's selector is in brackets
        // already, and a key=value function gives one string at most.
        final String values = oneValue || xpathNames.contains(name)
                ? plain
                : "(" + selector + ")";
        for (final Read read : reads) {
            final String value = read.element().get(read.attribute());
            // Matched in the text with only its reads' $ left, written from the text itself.
            final Matcher matcher = pattern.matcher(readText(read.attribute(), value));
            final StringBuilder sb = new StringBuilder();
            int last = 0;
            while (matcher.find()) {
                // Only a test of whether the field has a value needs blank values left out. A value (after its
                // guard, or after 'then'), a comparison and a [1] read the selector as it is.
                final String after = value.substring(matcher.end());
                final String before = ToolText.rstrip(value.substring(0, matcher.start()));
                sb.append(value, last, matcher.start());
                last = matcher.end();
                if (after.startsWith("[1]")) {
                    sb.append(values);
                    continue;
                }
                if (before.endsWith(valuesFunction + "(") && after.startsWith(")")) {
                    // The values function leaves blank values out itself (an array of blank items has blank text):
                    // the field's nil values still left out, as the field's own are.
                    sb.append(plain).append(nil());
                    continue;
                }
                final boolean asIs = "Value".equals(read.attribute())
                                     || ("select".equals(read.attribute())
                                         && value.startsWith("mcp:" + dataFunction + "("))
                                     || (before.isEmpty() && after.isEmpty() && "select".equals(read.attribute()))
                                     || after.startsWith("[")
                                     || EQUALS_AFTER.matcher(after).lookingAt()
                                     || before.endsWith("then");
                sb.append(asIs
                        ? plain
                        : hasValue);
            }
            sb.append(value, last, value.length());
            read.element().set(read.attribute(), sb.toString());
        }
        // A variable still to be inlined may read this one: its selector reads the input itself from now on, or
        // inlining it would bring back a variable no longer declared (seen: $msg, the text a key=value function
        // parses, read by $srcip and inlined first).
        // Only the selectors reading it change (all are checked if its name isn't indexed).
        final List<String> readers = NAME_CHARACTERS.matcher(name).matches()
                ? List.copyOf(rawReaders.getOrDefault(name, Set.of()))
                : List.copyOf(raw.keySet());
        for (final String other : readers) {
            final String inlined = replaceReads(raw.get(other), pattern, plain);
            raw.put(other, inlined);
            indexRawRead(rawReaders, other, inlined);
        }
    }

    // Notes the names an attribute reads ($name): a superset of those it reads, checked when used.
    private static void indexRead(final Map<String, Set<Read>> readers, final Read read) {
        final String value = read.element().get(read.attribute());
        if (value != null) {
            final Matcher matcher = NAME_READ.matcher(readText(read.attribute(), value));
            while (matcher.find()) {
                readers.computeIfAbsent(matcher.group(1), ignored -> new LinkedHashSet<>()).add(read);
            }
        }
    }

    // Notes the names a variable's selector reads.
    private static void indexRawRead(final Map<String, Set<String>> rawReaders,
                                     final String variable,
                                     final String selector) {
        final Matcher matcher = NAME_READ.matcher(variableReadText(selector, false));
        while (matcher.find()) {
            rawReaders.computeIfAbsent(matcher.group(1), ignored -> new LinkedHashSet<>()).add(variable);
        }
    }

    // An attribute's text with only the $ of its variable reads left (see variableReadText): a Data's Value is a value
    // template, the other attributes read are XPath.
    private static String readText(final String attribute, final String value) {
        return variableReadText(value, "Value".equals(attribute));
    }

    // An xpath with each read the pattern matches (outside its string literals) replaced by the replacement.
    private static String replaceReads(final String xpath, final Pattern pattern, final String replacement) {
        final Matcher matcher = pattern.matcher(variableReadText(xpath, false));
        final StringBuilder sb = new StringBuilder();
        int last = 0;
        while (matcher.find()) {
            sb.append(xpath, last, matcher.start()).append(replacement);
            last = matcher.end();
        }
        return sb.append(xpath, last, xpath.length()).toString();
    }

    /// The text with each `$` that doesn't start a variable read written as a space, so a match of `$name` in it is a
    /// read, at the same place in the text. A `$` inside an XPath string literal (`'...'` with `''` for a quote, or
    /// `"..."` with `""`) is a literal's text, not a read (seen in testing, 2026-12-09: a JSON key `$id`, written
    /// `*[@key='$id']`, took the variable `$id`'s selector when it was inlined, an XPath syntax error); so is one in a
    /// value template's text outside its braces.
    ///
    /// @param text          An XPath, or a value template (`Value="text {xpath} text"`).
    /// @param valueTemplate Whether the text is a value template: XPath only inside its braces, `{{` and `}}` a brace.
    /// @return The text, the same length, with only its variable reads' `$` left.
    static String variableReadText(final String text, final boolean valueTemplate) {
        if (text.indexOf('$') < 0) {
            return text;
        }
        final char[] chars = text.toCharArray();
        // Braces open (always one for an XPath), and the quote of the literal the scan is in (0 if none).
        int depth = valueTemplate
                ? 0
                : 1;
        char quote = 0;
        for (int i = 0; i < chars.length; i++) {
            final char c = chars[i];
            final boolean doubled = i + 1 < chars.length && chars[i + 1] == c;
            if (quote != 0) {
                if (c == quote && doubled) {
                    i++;
                } else if (c == quote) {
                    quote = 0;
                } else if (c == '$') {
                    chars[i] = ' ';
                }
            } else if (depth == 0) {
                if (c == '{' && doubled) {
                    i++;
                } else if (c == '{') {
                    depth = 1;
                } else if (c == '$') {
                    chars[i] = ' ';
                }
            } else if (c == '\'' || c == '"') {
                quote = c;
            } else if (valueTemplate && c == '{') {
                depth++;
            } else if (valueTemplate && c == '}') {
                depth--;
            }
        }
        return new String(chars);
    }

    private static int count(final Pattern pattern, final String text) {
        final Matcher matcher = pattern.matcher(text);
        int n = 0;
        while (matcher.find()) {
            n++;
        }
        return n;
    }

    // Run write for a template's body, then declare the variables it used at the top of the template.
    private void inScope(final XmlElement template, final Runnable write) {
        final Map<String, String> outer = scope;
        scope = new LinkedHashMap<>();
        try {
            write.run();
            int n = 0;
            for (final Map.Entry<String, String> variable : scope.entrySet()) {
                template.insert(n++, XmlElement.create(XSL, "variable", "name", variable.getKey(), "select",
                        variable.getValue()));
            }
        } finally {
            scope = outer;
        }
    }

    // Pick the fragments to write once as named templates: the largest that still occurs more than once, counting a
    // template's body once however often it is called, until none repeats.
    private void chooseShared(final List<Rooted> roots) {
        for (final Rooted rooted : roots) {
            countShared(rooted.root(), rooted.rule().name(), new LinkedHashMap<>(), null);
        }
        while (true) {
            final Map<String, Integer> counts = new LinkedHashMap<>();
            final Set<String> seen = new HashSet<>();
            for (final Rooted rooted : roots) {
                countShared(rooted.root(), rooted.rule().name(), counts, seen);
            }
            String longest = null;
            int longestLength = -1;
            for (final Map.Entry<String, Integer> counted : counts.entrySet()) {
                if (counted.getValue() > 1 && !shared.contains(counted.getKey())) {
                    final int length = counted.getKey().codePointCount(0, counted.getKey().length());
                    if (length > longestLength) {
                        longest = counted.getKey();
                        longestLength = length;
                    }
                }
            }
            if (longest == null) {
                return;
            }
            shared.add(longest);
        }
    }

    private void countShared(final EventNode node, final String rule, final Map<String, Integer> counts,
                             final Set<String> seen) {
        for (final EventNode kid : node.kids.values()) {
            if (!shareable(kid)) {
                continue;
            }
            final String k = key(kid);
            counts.merge(k, 1, Integer::sum);
            if (seen == null) {
                final List<String> those = users.computeIfAbsent(k, ignored -> new ArrayList<>());
                if (!those.contains(rule)) {
                    those.add(rule);
                }
            } else if (shared.contains(k)) {
                if (seen.contains(k)) {
                    continue;
                }
                seen.add(k);
            }
            countShared(kid, rule, counts, seen);
        }
    }

    private String templateFor(final EventNode node) {
        final String k = key(node);
        if (!templates.containsKey(k)) {
            // The element's name, or as much of its path as tells it apart, e.g. authenticate_user; variants of one
            // path are numbered.
            final String naming = style.naming();
            // Not a shared template's name either: the importing XSLT's own template would override it.
            final Set<String> taken = takenTemplateNames();
            final List<String> steps = ToolText.split(node.path, "/");
            final List<String> pathParts = steps.subList(1, steps.size());
            final List<String> candidates = new ArrayList<>();
            for (int n = 1; n <= pathParts.size(); n++) {
                candidates.add(own(XsltNames.styleName(String.join("-", pathParts.subList(pathParts.size() - n,
                        pathParts.size())), naming)));
            }
            final String name = candidates.stream().filter(candidate -> !taken.contains(candidate)).findFirst()
                    .orElseGet(() -> XsltNames.uniqueName(candidates.getLast(), taken, naming));
            final XmlElement template = newTemplate(name);
            templates.put(k, new NamedTemplate(name, template));
            inScope(template, () -> emitElement(template, node, null, false));
        }
        return templates.get(k).name();
    }

    // A template of the layout's kind: a template rule with its own mode, or a named template.
    private XmlElement newTemplate(final String name) {
        if ("modes".equals(style.layout())) {
            return XmlElement.create(XSL, "template", "match", "node()", "mode", name);
        }
        return XmlElement.create(XSL, "template", "name", name);
    }

    // Run a template of the layout's kind on the record (or item): it keeps the context, and $record.
    private void invoke(final XmlElement parent, final String name) {
        if ("modes".equals(style.layout())) {
            parent.addElement(XSL, "apply-templates", "select", ".", "mode", name);
        } else {
            parent.addElement(XSL, "call-template", "name", name);
        }
    }

    private String stylesheet(final String version) {
        eventTrees.checkInput();
        // Drop conditions are rules without an event, tried first.
        final List<EventRule> rules = new ArrayList<>();
        m.dropWhen().forEach(drop -> rules.add(EventRule.of("drop: " + drop.reason(), drop.when(), true, List.of())));
        rules.addAll(m.events());
        final List<Rooted> trees = new ArrayList<>();
        for (final EventRule rule : rules) {
            trees.add(new Rooted(rule, rule.drop()
                    ? null
                    : eventTrees.tree(rule)));
        }
        eventTrees.writtenTwiceWarnings();
        // Each event kind's template, named before the shared parts' templates are, which avoid these names.
        if (!"inline".equals(style.layout())) {
            final Set<String> taken = new HashSet<>();
            m.shared().forEach(use -> taken.add(use.template()));
            taken.add(recordMode());
            taken.add(itemModeName());
            for (final EventRule rule : m.events()) {
                if (!rule.drop()) {
                    final String name = XsltNames.uniqueName(own(XsltNames.styleName("event-type-" + rule.name(),
                            style.naming())), taken, style.naming());
                    ruleNames.put(rule.name(), name);
                    taken.add(name);
                }
            }
        }
        final List<String> catchAll = rules.subList(0, rules.size() - 1).stream()
                .filter(rule -> rule.when().isEmpty())
                .map(EventRule::name)
                .toList();
        if (catchAll.size() == 1 && rules.size() >= 2 && rules.get(rules.size() - 2).when().isEmpty()
            && rules.getLast().catchAll()) {
            // A sole event type, recognised by every record: the catch-all after it would catch nothing.
            note(problems, "Rule " + ToolText.repr(catchAll.getFirst()) + " has no conditions, so it takes every "
                           + "record and the catch-all rule " + ToolText.repr(rules.getLast().name())
                           + " after it catches nothing: leave the catch-all rule out");
        } else if (!catchAll.isEmpty()) {
            note(problems, "Rules " + ToolText.list(catchAll) + " have no conditions, so the rules after them "
                           + "never run; put the rule without conditions last");
        }
        eventTrees.dataWithAHome(rules);
        final List<String> unread = new ArrayList<>();
        for (final Extraction ex : m.extract()) {
            ex.names().stream().filter(name -> !name.isEmpty() && !MappingFacts.readsInput(m, name))
                    .forEach(unread::add);
        }
        if (!unread.isEmpty()) {
            note(warnings, "extract names " + ToolText.list(unread) + ", which nothing reads: map each to the "
                           + "element that means it (a Data entry if nothing else fits), or leave it out of names "
                           + "('').");
        }
        final boolean usesDictMap = m.allEntries().stream().anyMatch(entry -> isSet(entry.dictionary()));
        // A change (ListChange), and the unwrap_json transform, unwrap values held as JSON text with the guarded
        // json-to-xml.
        final boolean callsJson = JSON_CALL.matcher(ToolJson.dumps(m.toJson(DumpMode.WITHOUT_NONE))).find()
                                  || m.everyEntry().stream().anyMatch(entry -> entry.change() != null
                                                                               || FieldMapping.UNWRAP_JSON.equals(
                                          entry.transform()));
        final boolean usesJson = !m.jsonFields().isEmpty() || !m.xmlFields().isEmpty() || callsJson
                                 || !ownFunctions.isEmpty() || !keyedFunctions.isEmpty() || zoneFunctionWanted
                                 || readsPairs() || readsValues(rules)
                                 || dataFunctionWanted || module != null || fillsTemplates || namesMasks
                                 || watchesSourceTypes();     // the mcp prefix: its own functions
        final Map<String, String> bound = new LinkedHashMap<>();
        m.functions().forEach(functions -> bound.put(functions.prefix(), functions.namespace()));
        final XmlElement sheet = XmlElement.create(XSL, "stylesheet", namespaces(usesDictMap, usesJson, bound));
        sheet.set("version", "3.0");
        sheet.set("xpath-default-namespace", MappingFacts.inputNamespace(m));
        // Imports come first in a stylesheet: one per document, for its named templates or its functions. A group
        // imports the feed's common module first (which imports the helpers and the site's libraries: a chain, each
        // module imported once in the stylesheet), or the helpers where it has no common module.
        final Set<String> hrefs = new LinkedHashSet<>();
        if (module != null) {
            if (isSet(module.common())) {
                hrefs.add(module.common());
            } else {
                Optional.ofNullable(module.helpers()).filter(XsltGenerator::isSet).ifPresent(hrefs::add);
            }
        }
        m.shared().forEach(use -> hrefs.add(use.href()));
        m.functions().forEach(functions -> hrefs.add(functions.href()));
        hrefs.addAll(m.imports());
        hrefs.forEach(href -> sheet.addElement(XSL, "import", "href", href));
        final List<String> own = new ArrayList<>(List.of("stroom", "xs"));
        if (!m.extract().isEmpty()) {
            own.add("fn");
        }
        if (usesDictMap) {
            own.add("map");
        }
        if (usesJson) {
            own.add("mcp");
        }
        final List<String> excluded = new ArrayList<>(own);
        bound.keySet().stream().filter(prefix -> !own.contains(prefix)).forEach(excluded::add);
        sheet.set("exclude-result-prefixes", String.join(" ", excluded));
        if (module != null) {
            // A group is its pipeline's XSLT: it writes the Events, translating its own source types' records and
            // passing over the rest; its generated helpers come from the feed's helpers module, never inline.
            sheet.append(moduleMarker());
            groupRoot(sheet, version);
        } else {
            if (!m.jsonFields().isEmpty() || callsJson) {
                sheet.append(XmlParser.parse(SAFE_JSON));
            }
            if (!m.xmlFields().isEmpty()) {
                sheet.append(XmlParser.parse(SAFE_XML));
            }
            final XmlElement rootTemplate = sheet.addElement(XSL, "template", "match", rootMatch(m));
            final XmlElement events = rootTemplate.addElement(ns, "Events", "Version", version);
            // The schema's own system id where it is known (an environment's fork has one of its own), else
            // event-logging's for the version.
            events.set(MappingFacts.XSI, "schemaLocation", schemaLocation(schema, version));
            events.addElement(XSL, "apply-templates", "select", recordsSelect(m), "mode", "event");
            if (watchesSourceTypes()) {
                logUnseenSourceTypes(events);
            }
        }
        final List<Rooted> written = trees.stream().filter(rooted -> rooted.root() != null).toList();
        chooseShared(written);
        chooseDataRuns(written);
        if (module != null) {
            sheet.append(new XmlComment(XsltComments.comment("Source type group '" + module.name() + "' ("
                                                             + String.join(", ", module.sourceTypes())
                                                             + "): each record of its source types, in mode "
                                                             + recordMode())));
            if (!module.byPart()) {
                // A part's meta attribute tells a whole part at once (the root template): no record is passed over
                // one by one.
                groupPassOver(sheet);
            }
        }
        XmlElement recordTemplate = sheet.addElement(XSL, "template", "match", "*", "mode", recordMode());
        final XmlElement eventTemplate = recordTemplate;
        XmlElement apply = null;
        if (itemMode) {
            // One record, several events: each item is handed to the rules with the record as a tunnel parameter.
            final String select = FOR_EACH_XPATH.matcher(m.forEach()).find()
                    ? m.forEach()
                    : itemsOf(m.forEach(), null, null);
            apply = recordTemplate.addElement(XSL, "apply-templates", "select", select, "mode", itemModeName());
            apply.addElement(XSL, "with-param", "name", "record", "select", ".", "tunnel", "yes");
            recordTemplate = sheet.addElement(XSL, "template", "match", "*", "mode", itemModeName());
        }
        final XmlElement body = recordTemplate;
        inScope(body, () -> {
            if (module != null && !itemMode) {
                checkHeldFormats(body);
            }
            writeRules(body, rules, trees);
        });
        tidyVariables(body);
        final List<XmlElement> others = new ArrayList<>();
        ruleTemplates.forEach(template -> others.add(template.template()));
        templates.values().forEach(template -> others.add(template.template()));
        others.forEach(this::tidyVariables);
        final List<XmlElement> all = new ArrayList<>();
        all.add(body);
        all.addAll(others);
        if ("just_in_time".equals(style.variables())) {
            all.forEach(XsltGenerator::justInTime);
        }
        if (usesRecord) {
            for (final XmlElement template : all) {
                if (XmlSerialiser.toXml(template).contains("$record")) {
                    template.insert(0, XmlElement.create(XSL, "param", "name", "record", "tunnel", "yes"));
                }
            }
        }
        // The guarded json-to-xml, which the check of fields no rule reads parses held JSON with: declared, or the
        // helpers' (a group's).
        warnOfUnreadFields(sheet, eventTemplate, all, !m.jsonFields().isEmpty() || callsJson || module != null);
        logKinds(sheet);
        if (logsRecordNo) {
            readRecordNo(eventTemplate, apply, body);
        }
        declareMaps(sheet);
        if (!referenceMaps.isEmpty()) {
            note(warnings, "Lookups read reference map(s) " + ToolText.list(new TreeSet<>(referenceMaps)) + ": "
                           + "the pipeline needs the feed that loads each as a pipeline reference (create_pipeline "
                           + "references, or update_pipeline (references=...)); find_reference_data lists the maps and "
                           + "their feeds.");
        }
        // Called with the record as context, so they read its fields just as the event rules do.
        for (final RuleTemplate template : ruleTemplates) {
            sheet.append(new XmlComment(template.header()));
            sheet.append(template.template());
        }
        for (final Map.Entry<String, NamedTemplate> template : templates.entrySet()) {
            final List<String> those = users.get(template.getKey());
            sheet.append(new XmlComment(XsltComments.comment(template.getValue().name() + ": shared by the rule"
                                                             + (those.size() > 1
                    ? "s"
                    : "") + " " + those.stream().map(ToolText::repr).collect(Collectors.joining(", ")))));
            sheet.append(template.getValue().template());
        }
        ownFunctions().forEach(sheet::append);
        if (module != null) {
            groupFunctions(sheet);
        } else if (watchesSourceTypes()) {
            seenFunctions(sheet);
        }
        return XmlSerialiser.toPrettyDocument(sheet);
    }

    // --- a source type group's own pipeline XSLT: its records told from the rest ---

    // What stops a group's XSLT being written: no source type field or rows to tell its records by, a source type no
    // row has, a pattern the two dialects don't both read; a shared call the group would import itself.
    private static List<String> groupProblems(final SourceTypeModule module, final TranslationMapping mapping) {
        final List<String> out = new ArrayList<>();
        final String group = "Source type group '" + module.name() + "'";
        if (!isSet(module.field())) {
            out.add(group + " has no source type field to tell its records by: record_source_types confirms it");
        } else if (SourceTypeReading.isReading(module.field())) {
            SourceTypeReading.problem(module.field()).ifPresent(why -> out.add(group + "'s source type reading '"
                                                                               + module.field() + "' isn't one: "
                                                                               + why));
        }
        if (module.sourceTypes().isEmpty()) {
            out.add(group + " translates no source type");
        }
        final List<String> names = module.rows().stream().map(SourceTypeModule.Row::name).toList();
        module.sourceTypes().stream()
                .filter(type -> !names.contains(type))
                .forEach(type -> out.add(group + " translates source type '" + type + "', which the registry has no "
                                         + "row for"));
        final List<SourceTypeRows.Row> rows = module.toolRows();
        // Checked against the rows' own values: what both dialects must agree on.
        final List<String> values = module.rows().stream()
                .filter(row -> SourceTypeRows.VALUE.equals(row.match()))
                .map(SourceTypeModule.Row::value)
                .toList();
        SourceTypeRows.problems(rows, values, SourceTypeReading.partsOf(module.field()))
                .forEach(problem -> out.add("Registry row " + problem));
        if (isSet(module.common())) {
            mapping.shared().stream()
                    .filter(use -> !module.common().equals(use.href()))
                    .forEach(use -> out.add(group + " calls shared template " + use.template() + " of "
                                            + use.href() + " itself: a group imports only the feed's common module, "
                                            + "which imports the site's libraries (an XSLT imported twice in one "
                                            + "stylesheet is refused), so the call belongs in the common module"));
        }
        return out;
    }

    // The group's root template: the Events, each record handed to the group's mode (its own translated, the rest
    // passed over, in document order, so each record's number is read in turn). Nothing is logged of the records
    // passed over: a line a document made Stroom write an Error stream for every raw stream each group processed (the
    // build tools tell them from the feed's registry instead).
    // A group whose source type field is a part's meta attribute reads it once a document (a document is of one
    // part, and stroom:meta() reads the part's): a part of the group's has every record handed to its mode, any other
    // part's records are passed over whole, none judged one by one.
    private void groupRoot(final XmlElement sheet, final String version) {
        final String records = recordsSelect(m);
        final XmlElement root = sheet.addElement(XSL, "template", "match", rootMatch(m));
        final XmlElement events = root.addElement(ns, "Events", "Version", version);
        events.set(MappingFacts.XSI, "schemaLocation", schemaLocation(schema, version));
        if (module.byPart()) {
            events.append(new XmlComment(XsltComments.comment("The part's source type, read once from its meta ("
                                                              + SourceTypeMeta.attribute(module.field()) + "): a "
                                                              + "part not of the group's is passed over whole")));
            final String inGroup = own(XsltNames.styleName("part-in-group", style.naming()));
            events.addElement(XSL, "variable", "name", inGroup, "select", groupFunction("in-group") + "()");
            events.addElement(XSL, "if", "test", "$" + inGroup)
                    .addElement(XSL, "apply-templates", "select", records, "mode", recordMode());
        } else {
            events.addElement(XSL, "apply-templates", "select", records, "mode", recordMode());
        }
    }

    // A record of any other source type (or none): not written, its number read as the group's records' are, so
    // Stroom moves on to the next record's location and the group's log lines name the right records (seen in
    // testing: a record passed over without it left later lines naming an earlier record).
    private void groupPassOver(final XmlElement sheet) {
        final XmlElement template = sheet.addElement(XSL, "template", "match", "*[not(" + groupFunction("in-group")
                                                                               + "(.))]", "mode", recordMode(),
                "priority", "1");
        template.append(new XmlComment(" Not of this group's source types: not written "));
        template.addElement(XSL, "variable", "name", RECORD_NO, "select", "stroom:record-no()");
        template.addElement(XSL, "sequence", "select", READ_RECORD_NO);
    }

    // The functions telling a group's records: the source type a record is of (the registry's rows in order, = a
    // value, ~ an anchored pattern), its value of the source type field as the tools read it, and whether it is one
    // of the group's.
    private void groupFunctions(final XmlElement sheet) {
        // A part's meta attribute is read once a part, so the functions take no record.
        final boolean byPart = module.byPart();
        final XmlElement inGroup = sheet.addElement(XSL, "function", "name", groupFunction("in-group"), "as",
                "xs:boolean");
        inGroup.append(new XmlComment(XsltComments.comment(byPart
                ? "True for a part of the group's source types"
                : "True for a record of the group's source types")));
        if (!byPart) {
            inGroup.addElement(XSL, "param", "name", "record", "as", "element()");
        }
        inGroup.addElement(XSL, "sequence", "select", groupFunction("source-type") + (byPart
                ? "()"
                : "($record)") + " = (" + literals(module.sourceTypes()) + ")");
        final XmlElement type = sheet.addElement(XSL, "function", "name", groupFunction("source-type"), "as",
                "xs:string");
        type.append(new XmlComment(XsltComments.comment("The source type " + (byPart
                ? "a part"
                : "a record") + " is of: the first registry row its " + module.field() + " matches (= a value, ~ an "
                                                        + "anchored pattern, " + SourceTypeRows.MEMBER_SIGN + " an "
                                                        + "item of a list), '' for none")));
        if (!byPart) {
            type.addElement(XSL, "param", "name", "record", "as", "element()");
        }
        type.addElement(XSL, "variable", "name", "value", "select", groupFunction("source-type-value") + (byPart
                ? "()"
                : "($record)"));
        final boolean combination = SourceTypeReading.isCombination(module.field());
        if (combination) {
            SourceTypeTupleXslt.declareParts(type);
        }
        final XmlElement choose = type.addElement(XSL, "choose");
        for (final SourceTypeModule.Row row : module.rows()) {
            choose.addElement(XSL, "when", "test", rowTest(row.match(), row.value(), row.separator(), combination))
                    .addElement(XSL, "sequence", "select", XPathText.literal(row.name()));
        }
        choose.addElement(XSL, "otherwise").addElement(XSL, "sequence", "select", "''");
        // As the tools read it (SourceTypeFields.valueOf): stripped of XML's white space around it, '' for none or a
        // nil value, so processing and the survey count the same records as each source type.
        sourceValueFunction(sheet, this::groupFunction, module.field());
    }

    // A function reading the source type field's value as the tools read it (SourceTypeFields.valueOf): stripped of
    // XML's white space around it, '' for none or a nil value. A record's field takes the record; a part's meta
    // attribute (stroom:meta(), the current part's) takes none; a reading into held values reads them as the tools
    // do (SourceTypeReadingXslt).
    private void sourceValueFunction(final XmlElement sheet,
                                     final UnaryOperator<String> namer,
                                     final String given) {
        final String field = alsoInLineKeptWhole(given);
        if (SourceTypeReading.isCombination(field)) {
            SourceTypeTupleXslt.write(sheet, namer, SourceTypeReading.of(field), m.input());
            return;
        }
        if (SourceTypeReading.isReading(field)) {
            SourceTypeReadingXslt.write(sheet, namer, SourceTypeReading.of(field), m.input());
            return;
        }
        final String name = namer.apply("source-type-value");
        final String attribute = SourceTypeMeta.attribute(field);
        final XmlElement value = sheet.addElement(XSL, "function", "name", name, "as", "xs:string");
        value.append(new XmlComment(XsltComments.comment((attribute == null
                ? "A record's " + field
                : "The part's meta attribute " + attribute) + " as the tools read it: stripped (controls, white "
                                                         + "space), and '' for none or a nil value")));
        final String read;
        if (attribute == null) {
            value.addElement(XSL, "param", "name", "record", "as", "element()");
            // An XML record's field read as the survey names it (a leaf or Element@attribute anywhere below it).
            read = SourceTypeReadingXslt.XML_INPUTS.contains(m.input())
                    ? SourceTypeReadingXslt.fieldRead(m.input(), field)
                    : "string(($record/" + XPathText.fieldText(m, field) + ")[1])";
        } else {
            read = "string(stroom:meta(" + XPathText.literal(attribute) + "))";
        }
        value.addElement(XSL, "variable", "name", "stripped", "select", XPathText.trimmedText("replace(" + read
                + ", " + XPathText.literal(HeldText.CONTROL) + ", '')", XPathText.XML_SPACE, XPathText.XML_SPACE));
        value.addElement(XSL, "sequence", "select", "if (lower-case($stripped) = ("
                                                    + literals(SourceTypeFields.NIL_VALUES)
                                                    + ")) then '' else $stripped");
    }

    // The source type field, read also inside the line a Data Splitter keeps whole (its catch-all's field, parsed in
    // the XSLT as held JSON or XML) where the mapping reads that line so: the survey read such a line in its own
    // format (decided 2026-12-04: a format per source type, structured events in a mixed feed one a line), so a name
    // it read at the record's top is read inside the line too. Seen: a feed's JSON lines, kept whole by the Data
    // Splitter of its delimited lines, passed over by their own group's pipeline as of no source type. A field
    // stepping into held values already, a part's meta attribute and a combination are kept as they are.
    private String alsoInLineKeptWhole(final String field) {
        final boolean heldLine = m.jsonFields().contains(SplitterSpec.UNPARSED)
                                 || m.xmlFields().contains(SplitterSpec.UNPARSED);
        if (field == null || !heldLine || !"data_splitter".equals(m.input())
            || SourceTypeReading.isCombination(field) || SourceTypeMeta.attribute(field) != null) {
            return field;
        }
        final List<String> readings = new ArrayList<>();
        for (final String reading : SourceTypeReading.plain(field).split(Pattern.quote(SourceTypeReading.OR.strip()))) {
            readings.add(reading.strip());
        }
        final List<String> inLine = readings.stream()
                .filter(reading -> !reading.contains(SourceTypeReading.HELD) && !SplitterSpec.UNPARSED.equals(reading))
                .map(reading -> SplitterSpec.UNPARSED + SourceTypeReading.HELD + reading)
                .filter(reading -> !readings.contains(reading))
                .toList();
        final List<String> all = new ArrayList<>(readings);
        inLine.stream().limit(Math.max(0, SourceTypeReading.MAX_ALTERNATIVES - readings.size())).forEach(all::add);
        return String.join(SourceTypeReading.OR, all);
    }

    // A registry row's test of $value: equal to the value, matched by the anchored pattern, or a list holding the
    // item (split on the separator, each item stripped of XML's white space, compared exactly), as the tools match it
    // (SourceTypeRows.Row.matches); a combination's key part by part, its parts in $parts (SourceTypeTupleXslt).
    private static String rowTest(final String match,
                                  final String value,
                                  final String separator,
                                  final boolean combination) {
        if (SourceTypeRows.NONE.equals(match)) {
            return combination
                    ? SourceTypeTupleXslt.noValueTest()
                    : "$value = ''";
        }
        if (SourceTypeRows.TUPLE.equals(match)) {
            return SourceTypeTupleXslt.rowTest(value, separator);
        }
        if (SourceTypeRows.PATTERN.equals(match)) {
            return "matches($value, " + XPathText.literal(value) + ")";
        }
        if (SourceTypeRows.MEMBER.equals(match)) {
            return "some $item in " + itemsOf("$value", separator) + " satisfies $item = " + XPathText.literal(value);
        }
        return "$value = " + XPathText.literal(value);
    }

    /// @param value     An XPath expression of a value that may be a list.
    /// @param separator Its separator, or null for [SourceTypeRows#DEFAULT_SEPARATOR].
    /// @return An XPath expression of its items, each stripped of XML's white space, as [SourceTypeRows#items]
    /// reads them.
    static String itemsOf(final String value, final String separator) {
        final String split = SourceTypeRows.escape(separator == null || separator.isEmpty()
                ? SourceTypeRows.DEFAULT_SEPARATOR
                : separator);
        return "(for $part in tokenize(" + value + ", " + XPathText.literal(split) + ") return "
               + XPathText.trimmedText("$part", XPathText.XML_SPACE, XPathText.XML_SPACE) + ")";
    }

    // --- a whole translation on a feed whose survey confirmed a source type field: values it didn't see ---

    // Whether the XSLT logs the source type values its survey didn't see: a whole translation (no module) whose
    // mapping keeps those seen.
    private boolean watchesSourceTypes() {
        return module == null && m.seenSourceTypes() != null && isSet(m.seenSourceTypes().field())
               && (!SourceTypeReading.isReading(m.seenSourceTypes().field())
                   || SourceTypeReading.problem(m.seenSourceTypes().field()).isEmpty());
    }

    // Each value of the source type field in the document that none seen matches, logged (INFO) once a stream (a
    // stroom:put key a value), after the records are translated as any other.
    private void logUnseenSourceTypes(final XmlElement events) {
        final String field = m.seenSourceTypes().field();
        // A part's meta attribute: one value a document, read once.
        final String values = SourceTypeMeta.isMeta(field)
                ? "(" + seenFunction("source-type-value") + "())"
                : "distinct-values((" + recordsSelect(m) + ")/" + seenFunction("source-type-value") + "(.))";
        final XmlElement each = events.addElement(XSL, "for-each", "select", values + "[. ne '' and not("
                                                                             + seenFunction("seen-source-type")
                                                                             + "(.))]");
        final String key = "concat(" + onceKey("unseen") + ", .)";
        final XmlElement first = each.addElement(XSL, "if", "test", "not(string(stroom:get(" + key + ")))");
        first.addElement(XSL, "value-of", "select", "stroom:put(" + key + ", 'y')");
        first.addElement(XSL, "sequence", "select", "stroom:log('INFO', concat(" + XPathText.literal(
                UNSEEN_SOURCE_TYPE) + ", ., " + XPathText.literal(UNSEEN_SOURCE_TYPE_IN + field
                                                                  + UNSEEN_SOURCE_TYPE_END) + "))");
    }

    // The functions telling a value the survey didn't see: a record's value of the source type field as the tools
    // read it, and whether a value is one seen (equal to a value, or matching an anchored pattern).
    private void seenFunctions(final XmlElement sheet) {
        final SeenSourceTypes seen = m.seenSourceTypes();
        sourceValueFunction(sheet, this::seenFunction, seen.field());
        final XmlElement known = sheet.addElement(XSL, "function", "name", seenFunction("seen-source-type"), "as",
                "xs:boolean");
        known.append(new XmlComment(XsltComments.comment("True for a value of " + seen.field() + " seen when the "
                                                         + "feed was surveyed")));
        known.addElement(XSL, "param", "name", "value", "as", "xs:string");
        final List<String> tests = new ArrayList<>();
        if (SourceTypeReading.isCombination(seen.field())) {
            // A key with a part of no value is a record of no value, never a new source type.
            SourceTypeTupleXslt.declareParts(known);
            tests.add("$" + SourceTypeTupleXslt.PARTS + " = ''");
            seen.tuples().forEach(tuple -> tests.add("(" + SourceTypeTupleXslt.rowTest(tuple, seen.separator())
                                                     + ")"));
        }
        if (!seen.values().isEmpty()) {
            tests.add("$value = (" + literals(seen.values()) + ")");
        }
        seen.patterns().forEach(pattern -> tests.add("matches($value, " + XPathText.literal(pattern) + ")"));
        if (!seen.members().isEmpty()) {
            tests.add("(some $item in " + itemsOf("$value", seen.separator()) + " satisfies $item = ("
                      + literals(seen.members()) + "))");
        }
        known.addElement(XSL, "sequence", "select", tests.isEmpty()
                ? "false()"
                : String.join(" or ", tests));
    }

    // A function telling values the survey didn't see, in the mcp namespace.
    private String seenFunction(final String name) {
        return "mcp:" + XsltNames.styleName(name, style.naming());
    }

    // A function of the group's own, in the mcp namespace, its name prefixed with the group's mode.
    private String groupFunction(final String name) {
        return "mcp:" + own(XsltNames.styleName(name, style.naming()));
    }

    private static String literals(final List<String> values) {
        return values.stream().map(XPathText::literal).collect(Collectors.joining(", "));
    }

    /// @param mapping A mapping.
    /// @return What its root template matches: the mapping's root, else its input's default.
    static String rootMatch(final TranslationMapping mapping) {
        return isSet(mapping.root())
                ? mapping.root()
                : DEFAULT_ROOT.getOrDefault(mapping.input(), "");
    }

    /// @param mapping A mapping.
    /// @return The records below the root, as its root template selects them.
    static String recordsSelect(final TranslationMapping mapping) {
        String records = isSet(mapping.record())
                ? mapping.record()
                : "json".equals(mapping.input())
                        ? JSON_RECORDS.get(mapping.jsonLayout())
                        : DEFAULT_RECORD.getOrDefault(mapping.input(), "");
        if ("xml_fragments".equals(mapping.input()) && !isSet(mapping.root())) {
            records = "*/" + mapping.record();   // the fragments sit under the wrapper's root, whatever its namespace
        }
        return records;
    }

    /// @param schema  The event-logging schema, or null.
    /// @param version Its version.
    /// @return The Events' xsi:schemaLocation: the schema's namespace and its own system id where it is known (an
    /// environment's fork has one of its own), else event-logging's for the version.
    public static String schemaLocation(final EventSchema schema, final String version) {
        final String namespace = schema == null
                ? EVT
                : schema.namespace();
        return namespace + " " + NullSafe.nonBlankStringElse(NullSafe.get(schema, EventSchema::systemId),
                "file://event-logging-v" + version + ".xsd");
    }

    // The module's mark, a user-defined data element Saxon ignores: what the module is, its mode and a group's
    // source types, for the checks and the stepping tools.
    private XmlElement moduleMarker() {
        final XmlElement marker = XmlElement.create(MappingFacts.MCP_NS, ModuleChecks.MARKER, "kind", module.kind(),
                "name", module.name(), "mode", prefix);
        module.sourceTypes().forEach(type -> marker.addElement(MappingFacts.MCP_NS, ModuleChecks.SOURCE_TYPE)
                .setText(type));
        return marker;
    }

    // A group's held fields (xml_fields, json_fields) whose text doesn't parse, logged (WARN) a record each with the
    // group, the field and the record's number: a truncated SOAP body read as empty values would otherwise go unsaid.
    // Error triage counts the lines, so the processing checks say how many records of the group failed to parse.
    private void checkHeldFormats(final XmlElement template) {
        final Map<String, List<String>> held = new LinkedHashMap<>();
        m.xmlFields().forEach(field -> held.put(field, List.of("XML", "mcp:parse-xml")));
        m.jsonFields().forEach(field -> held.putIfAbsent(field, List.of("JSON", "mcp:json-to-xml")));
        held.forEach((field, how) -> {
            final String read = "(" + source(field, null, null) + ")[1]";
            final XmlElement check = template.addElement(XSL, "if", "test", "normalize-space(" + read + ") and empty("
                                                                            + how.get(1) + "(" + read + "))");
            logsRecordNo = true;
            check.addElement(XSL, "sequence", "select", "stroom:log('WARN', concat(" + XPathText.literal(prefix
                    + ": " + field + NOT_PARSED + how.getFirst() + NOT_PARSED_END) + ", $" + RECORD_NO + "))");
        });
    }

    // The feed's common module: a named template a part, each writing its element from the wrapper's entries (or
    // calling the site's shared template for it), called by every group of the feed with the record as context.
    private String commonStylesheet(final List<SourceTypeModule.CommonPart> parts) {
        eventTrees.checkInput();
        for (final FieldMapping entry : m.common()) {
            if (SourceTypeModule.partOf(entry.strippedPath()) == null && m.shared().stream()
                    .noneMatch(use -> entry.strippedPath().startsWith(ToolText.strip(use.at(), "/") + "/"))) {
                note(problems, "common module: " + entry.strippedPath() + " is not in a part the common module "
                               + "writes (" + String.join(", ", SourceTypeModule.PART_ROOTS) + ", or a shared call's "
                               + "element): map it in the source type groups that write it");
            }
        }
        // The wrapper's entries alone, as one rule's tree: what the schema says of the rest of the Event (an action
        // element, a user) is the groups' to write, and not checked here.
        final int before = problems.size();
        final EventNode tree = eventTrees.tree(EventRule.of(COMMON_RULE, List.of(), false, List.of()));
        eventTrees.writtenTwiceWarnings();
        final List<String> found = new ArrayList<>(problems.subList(before, problems.size()));
        problems.subList(before, problems.size()).clear();
        found.stream()
                .filter(problem -> !problem.startsWith("[" + COMMON_RULE + "] ") || parts.stream()
                        .anyMatch(part -> problem.contains("Event/" + part.at())))
                .forEach(problem -> note(problems, problem));
        final boolean usesDictMap = m.allEntries().stream().anyMatch(entry -> isSet(entry.dictionary()));
        final Map<String, String> bound = new LinkedHashMap<>();
        m.functions().forEach(functions -> bound.put(functions.prefix(), functions.namespace()));
        final XmlElement sheet = XmlElement.create(XSL, "stylesheet", namespaces(usesDictMap, true, bound));
        sheet.set("version", "3.0");
        sheet.set("xpath-default-namespace", MappingFacts.inputNamespace(m));
        final Set<String> hrefs = new LinkedHashSet<>();
        Optional.ofNullable(module.helpers()).filter(XsltGenerator::isSet).ifPresent(hrefs::add);
        m.shared().forEach(use -> hrefs.add(use.href()));
        m.functions().forEach(functions -> hrefs.add(functions.href()));
        hrefs.addAll(m.imports());
        hrefs.forEach(href -> sheet.addElement(XSL, "import", "href", href));
        final List<String> excluded = new ArrayList<>(List.of("stroom", "xs"));
        if (!m.extract().isEmpty()) {
            excluded.add("fn");
        }
        if (usesDictMap) {
            excluded.add("map");
        }
        excluded.add("mcp");
        bound.keySet().stream().filter(name -> !excluded.contains(name)).forEach(excluded::add);
        sheet.set("exclude-result-prefixes", String.join(" ", excluded));
        sheet.append(moduleMarker());
        for (final SourceTypeModule.CommonPart part : parts) {
            EventNode node = tree;
            for (final String step : ToolText.split(part.at(), "/")) {
                node = node == null
                        ? null
                        : node.kids.get(step);
            }
            if (node == null) {
                continue;
            }
            final EventNode written = node;
            final XmlElement template = XmlElement.create(XSL, "template", "name", part.template());
            if (written.shared != null) {
                // The site's shared template, made in this one place for every group.
                final XmlElement call = template.addElement(XSL, "call-template", "name", written.shared.template());
                written.shared.withParams().forEach((name, select) -> call.addElement(XSL, "with-param", "name", name,
                        "select", select));
            } else {
                inScope(template, () -> emitElement(template, written, null, false));
                tidyVariables(template);
                if ("just_in_time".equals(style.variables())) {
                    justInTime(template);
                }
            }
            if (part.params().contains(SourceTypeModule.SYSTEM_PARAM)) {
                template.insert(0, XmlElement.create(XSL, "param", "name", SourceTypeModule.SYSTEM_PARAM, "select",
                        XPathText.literal(or(systemDefault, ""))));
            }
            sheet.append(new XmlComment(XsltComments.comment(part.template() + ": " + part.at() + ", as every "
                                                             + "source type group of the feed writes it"
                                                             + (part.params().isEmpty()
                    ? ""
                    : " (a group's System Name passed as " + SourceTypeModule.SYSTEM_PARAM + ")"))));
            sheet.append(template);
        }
        declareMaps(sheet);
        ownFunctions().forEach(sheet::append);
        return XmlSerialiser.toPrettyDocument(sheet);
    }

    private Map<String, String> namespaces(final boolean usesDictMap,
                                           final boolean usesJson,
                                           final Map<String, String> bound) {
        final Map<String, String> namespaces = new LinkedHashMap<>();
        namespaces.put(null, ns);
        namespaces.put("xsl", XSL);
        namespaces.put("xsi", MappingFacts.XSI);
        namespaces.put("stroom", "stroom");
        namespaces.put("xs", MappingFacts.XS);
        if (!m.extract().isEmpty()) {
            namespaces.put("fn", MappingFacts.FN);
        }
        if (usesDictMap) {
            namespaces.put("map", MappingFacts.MAP_NS);
        }
        if (usesJson) {
            namespaces.put("mcp", MappingFacts.MCP_NS);
        }
        namespaces.putAll(bound);
        return namespaces;
    }

    private void declareMaps(final XmlElement sheet) {
        // After the imports, which come first in a stylesheet.
        int n = leading(sheet, "import");
        for (final Map.Entry<List<List<String>>, String> map : maps.entrySet()) {
            final XmlElement variable = XmlElement.create(XSL, "variable", "name", map.getValue(), "as",
                    "map(xs:string, xs:string)");
            final XmlElement entries = variable.addElement(XSL, "map");
            for (final List<String> item : map.getKey()) {
                entries.addElement(XSL, "map-entry", "key", XPathText.literal(item.get(0)), "select",
                        XPathText.literal(item.get(1)));
            }
            sheet.insert(n++, variable);
        }
        for (final Map.Entry<List<String>, String> dictionary : dicts.entrySet()) {
            sheet.insert(n++, XmlElement.create(XSL, "variable", "name", dictionary.getValue(), "select",
                    XPathText.dictionaryText(dictionary.getKey().get(0), dictionary.getKey().get(1))));
        }
    }

    // The record's number read once, first, for every record ([#READ_RECORD_NO]); after the variables are tidied, so
    // it isn't moved into the branch that logs. Declared first, and read after the template's other leading
    // variables, so a template that declares its variables at its start still does. With items, read for the record
    // and handed to the items' template.
    // A record's fields that no rule reads, nor ignored_fields lists, logged (WARN) once a stream each, with the
    // field's name: what the sample the mapping was drafted from lacked, reported by processing (seen in testing: a
    // field only some records had was never mapped, and nothing said so). WARN, not INFO: Stroom writes at most
    // 1,000 lines of each severity to a stream's Error stream, and a stream's kept-Unknown lines (INFO, one a record)
    // used them all, so a field first seen later went unreported (seen in the e2e suite). Error triage classes these
    // lines benign, so stepping stays clean though many a mapping leaves fields out (a syslog header's, say).
    // Read from the mapping's read paths ([ReadPaths]), or, where they aren't every read, from the templates written:
    // the names their xpaths read. Data Splitter and JSON records only, whose fields are named.
    private void warnOfUnreadFields(final XmlElement sheet,
                                    final XmlElement eventTemplate,
                                    final List<XmlElement> templates,
                                    final boolean parsesJson) {
        if (!checksUnreadFields()) {
            return;
        }
        if (itemMode) {
            // Its rules run on the items, the fields are the record's: checked once for the record.
            eventTemplate.addElement(XSL, "call-template", "name", unreadTemplate());
        } else if (!unreadCalled) {
            // Every rule leaves its records untranslated.
            return;
        }
        final boolean data = "data_splitter".equals(m.input());
        final Set<String> paths = readPaths();
        final Set<String> read = seesEveryRead()
                ? recordReads(paths, data, eventTemplate, templates)
                : templateReads(eventTemplate, templates, data);
        final String attribute = data
                ? "@name"
                : "@key";
        final String value = data
                ? "@value"
                : ".";
        // Read normalised, as the fields are (FieldNames); a clash's spellings read exactly are read so too.
        final String known = read.isEmpty()
                ? ""
                : "[not(normalize-space(" + attribute + ") = (" + read.stream().map(FieldNames::normalise)
                        .distinct().map(XPathText::literal).collect(Collectors.joining(", ")) + "))]";
        final String nils = m.nilValues().isEmpty()
                ? ""
                : "[not(normalize-space(" + value + ") = (" + m.nilValues().stream().map(XPathText::literal)
                        .collect(Collectors.joining(", ")) + "))]";
        final String nilValues = m.nilValues().isEmpty()
                ? ""
                : "[not(normalize-space(.) = (" + m.nilValues().stream().map(XPathText::literal)
                        .collect(Collectors.joining(", ")) + "))]";
        // A Data Splitter's data with a value, or holding data with one (the probe of 2026-12-15: data holding only
        // data, with no value of its own, was never logged, its data with it).
        final String filled = data
                ? "[descendant-or-self::data/@value[normalize-space(.)]" + nilValues + "]"
                : "[normalize-space(string(.))]" + nils;
        // Turned off and on in the XSLT itself, by its variable near the top (asked for by the user): a team that
        // doesn't want the Error streams can stop them in Stroom's editor.
        final int top = leading(sheet, "import", "output", "strip-space", "preserve-space", "key", "param",
                "variable");
        sheet.insert(top, XmlElement.create(XSL, "variable", "name", logUnmapped(), "as", "xs:boolean", "select",
                m.logUnmappedFields()
                        ? "true()"
                        : "false()"));
        sheet.insert(top, new XmlComment(XsltComments.comment("Fields of the source no rule reads are logged (WARN, "
                                                              + "once a stream) to the Error stream: false() to "
                                                              + "stop it (the mapping's log_unmapped_fields)")));
        final XmlElement template = XmlElement.create(XSL, "template", "name", unreadTemplate());
        final XmlElement each = template.addElement(XSL, "if", "test", "$" + logUnmapped())
                .addElement(XSL, "for-each", "select", (data
                ? "data"
                : "*") + "[" + attribute + "]" + known + filled);
        each.addElement(XSL, "variable", "name", "mcp_unread", "select", "concat(" + onceKey("unread") + ", "
                                                                         + attribute + ")");
        final XmlElement first = each.addElement(XSL, "if", "test", "not(string(stroom:get($mcp_unread)))");
        first.addElement(XSL, "value-of", "select", "stroom:put($mcp_unread, 'y')");
        // Once a stream, by name: no record's number, which every record would then read (see READ_RECORD_NO).
        first.addElement(XSL, "sequence", "select", "stroom:log('WARN', concat(" + XPathText.literal(UNREAD_FIELD)
                                                    + ", " + attribute + ", " + XPathText.literal(UNREAD_FIELD_END)
                                                    + "))");
        if (data && seesEveryRead()) {
            warnOfUnreadNestedData(each.parent(), nils, nilValues, paths, parsesJson);
        } else if (seesEveryRead()) {
            warnOfUnreadNestedFields(each.parent(), nils, paths, parsesJson);
        }
        sheet.append(new XmlComment(XsltComments.comment(unreadTemplate() + ": a field of the record no rule reads, "
                                                         + "logged once a stream (ignored_fields: left out on "
                                                         + "purpose); called by the rules that translate their "
                                                         + "records")));
        sheet.append(template);
    }

    // Whether the mapping's read paths ([ReadPaths]) are every read of a record's fields: not where its shared
    // templates or functions read fields they can't see, nor for items (for_each), whose rules read the items'.
    private boolean seesEveryRead() {
        return !itemMode && m.shared().isEmpty() && m.functions().isEmpty();
    }

    // The paths the mapping reads ([ReadPaths]), with what a group's record test (the source type field) and the
    // common module's parts read.
    private Set<String> readPaths() {
        final Set<String> paths = new TreeSet<>(ReadPaths.of(m));
        if (module != null) {
            Optional.ofNullable(module.field()).filter(XsltGenerator::isSet).ifPresent(paths::add);
            module.parts().forEach(part -> paths.addAll(part.reads()));
        }
        return paths;
    }

    // A record's own fields the paths read, whole or in part (decided by the user 2026-12-15: every field left out
    // of the Events is flagged): a JSON path's first key, a Data Splitter name (and the data holding it, for a name
    // with a slash, read as nested data too: XPathText#fieldText). Only a path's first key: the probe of 2026-12-15
    // found Role at the top taken as read as Actor.Role was, and pid as SYSCALL/pid was, when every name any template
    // read counted. And only one a template written names too (as the templates' reads are, at any depth): an entry
    // of common every rule's own entry replaces is read by none. Read whatever the templates name: ignored_fields
    // (left out on purpose) and what a group's record test and the common module's parts read (written in another
    // document). A clash's field read by its raw spelling (raw_names) reads that spelling. An extraction's field
    // (extract, pairs) is no field of the record: a record's field so named is read by no rule.
    private Set<String> recordReads(final Set<String> paths,
                                    final boolean data,
                                    final XmlElement eventTemplate,
                                    final List<XmlElement> templates) {
        final Set<String> written = templateNames(eventTemplate, templates, data).stream()
                .map(FieldNames::normalise)
                .collect(Collectors.toSet());
        final Set<String> always = new HashSet<>(m.ignoredFields());
        if (module != null) {
            Optional.ofNullable(module.field()).filter(XsltGenerator::isSet).ifPresent(always::add);
            module.parts().forEach(part -> always.addAll(part.reads()));
        }
        final Set<String> named = new TreeSet<>(always);
        paths.stream()
                .filter(path -> !derived.containsKey(path))
                .forEach(named::add);
        m.rawNames().stream()
                .filter(raw -> paths.contains(raw.field()))
                .forEach(raw -> named.add(raw.raw()));
        final Set<String> out = new TreeSet<>();
        for (final String path : named) {
            final String own = outermostHeld(path);
            final List<String> names = data
                    ? List.of(own, ToolText.split(own, "/").getFirst())
                    : List.of(JsonFieldNames.keys(own).getFirst());
            names.stream()
                    .filter(name -> always.contains(path) || written.contains(FieldNames.normalise(name)))
                    .forEach(out::add);
        }
        return out;
    }

    // The outermost held field (json_fields, xml_fields) a path is read through, or the path itself where none is: a
    // key of held JSON, or a node of held XML, is read from its field's text (`json.user` of a Data Splitter's json,
    // `payload//User` of a JSON record's payload).
    private String outermostHeld(final String path) {
        String own = path;
        MappingFacts.HeldField held = MappingFacts.heldField(m.jsonFields(), m.xmlFields(), own);
        while (held != null) {
            own = held.field();
            held = MappingFacts.heldField(m.jsonFields(), m.xmlFields(), own);
        }
        return own;
    }

    // Where the read paths aren't every read ([#seesEveryRead()]): every name the templates written read, at any
    // depth, as the record's own (a name a nested field shares taken as read too), with ignored_fields and what a
    // group's record test and the common module's parts read.
    private Set<String> templateReads(final XmlElement eventTemplate,
                                      final List<XmlElement> templates,
                                      final boolean data) {
        final Set<String> read = new TreeSet<>(m.ignoredFields());
        if (module != null) {
            Optional.ofNullable(module.field()).filter(XsltGenerator::isSet)
                    .ifPresent(field -> read.add(ToolText.split(ToolText.split(field, ".").getFirst(), "/")
                            .getFirst()));
            module.parts().forEach(part -> read.addAll(part.reads()));
        }
        read.addAll(templateNames(eventTemplate, templates, data));
        return read;
    }

    // Every name the templates written read (`@key='x'`, `@name='x'`), at any depth.
    private static Set<String> templateNames(final XmlElement eventTemplate,
                                             final List<XmlElement> templates,
                                             final boolean data) {
        final Pattern named = data
                ? DATA_NAME_READ
                : JSON_KEY_READ;
        final Set<String> read = new TreeSet<>();
        final List<XmlElement> scanned = new ArrayList<>(templates);
        // With for_each, the record's own template reads the items' field.
        scanned.add(eventTemplate);
        for (final XmlElement template : scanned) {
            final Matcher matcher = named.matcher(XmlSerialiser.toXml(template));
            while (matcher.find()) {
                read.add(matcher.group(2));
            }
        }
        return read;
    }

    // The fields nested in a JSON record's objects and lists that no rule reads, by their dotted paths (chat 211: a
    // folder's items, a moved item's message id, a member's role were in no Event, and nothing said so, as only the
    // record's own keys were checked, against every key name any template read). Below the record's keys some rule
    // reads part of: each leaf whose path no read path is, nor starts with; a list's items are its own path's. A leaf
    // some path reads below holds JSON as text (json_fields, or an xpath's json-to-xml): its parsed keys are checked
    // so too, by its path and theirs (the probe of 2026-12-15: a held field's unread keys were never logged, and
    // event.Payload, read in part, was logged whole), and the leaf itself only where it holds no JSON (then nothing
    // reads it); a leaf some path reads below as XML (xml_fields) isn't checked. Parsed once more for the check, a
    // record each, as the rules read held JSON where they read it. Not where the mapping's shared templates or
    // functions read fields this can't see, nor for items (for_each): see seesEveryRead.
    private void warnOfUnreadNestedFields(final XmlElement holder,
                                          final String nils,
                                          final Set<String> paths,
                                          final boolean parsesJson) {
        final Set<String> heldXml = heldXmlReadBelow(paths);
        final Set<String> partly = new TreeSet<>(ReadPaths.partlyRead(paths));
        // A record's own key held as XML, read below it (Payload/msg/sender is one key to partlyRead): checked too,
        // so one that isn't XML is logged (heldXmlUnchecked).
        heldXml.stream()
                .map(JsonFieldNames::keys)
                .filter(keys -> keys.size() == 1)
                .map(List::getFirst)
                .forEach(partly::add);
        if (partly.isEmpty()) {
            return;
        }
        holder.addElement(XSL, "variable", "name", "mcp_record", "select", ".");
        holder.addElement(XSL, "variable", "name", "mcp_read", "as", "xs:string*", "select", "("
                + paths.stream().map(XPathText::literal).collect(Collectors.joining(", ")) + ")");
        // The key itself too: one holding text, not an object, is held JSON or nothing's.
        final XmlElement each = holder.addElement(XSL, "for-each", "select", "*[normalize-space(@key) = ("
                + partly.stream().map(XPathText::literal).collect(Collectors.joining(", "))
                + ")]/descendant-or-self::*[not(*)][normalize-space(.)]" + nils);
        each.addElement(XSL, "variable", "name", "mcp_path", "select", "replace("
                + spelledKeys("ancestor-or-self::*[@key][. >> $mcp_record]") + ", '^\\.', '')");
        final XmlElement choose = XmlElement.create(XSL, "choose");
        heldXmlUnchecked(choose, "$mcp_path", ".", heldXml);
        if (parsesJson) {
            heldJsonUnread(choose, "$mcp_path", nils, JSON_BELOW, heldXml);
        }
        if (choose.children().isEmpty()) {
            logUnread(each, "$mcp_path", JSON_BELOW);
        } else {
            each.append(choose);
            logUnread(choose.addElement(XSL, "otherwise"), "$mcp_path", JSON_BELOW);
        }
    }

    // The data nested in a Data Splitter record's data that no rule reads, by their names joined by slashes (the
    // probe of 2026-12-15: with SYSCALL/exe and SYSCALL/pid read, SYSCALL/uid was never logged), as the JSON check
    // does a record's keys: below the record's data some path reads part of (a name with a slash read as nested
    // data, or a key of the JSON a field holds), each data with a value whose path no read path is, nor starts with;
    // not data holding data some path reads (its data are checked one by one), nor data holding only data (its data
    // are). Data some path reads below as JSON's keys has its parsed keys checked, as a JSON record's held JSON. The
    // data itself too: one holding no data (src, beside a heading src/ip read) is checked by its name.
    private void warnOfUnreadNestedData(final XmlElement holder,
                                        final String nils,
                                        final String nilValues,
                                        final Set<String> paths,
                                        final boolean parsesJson) {
        final Set<String> partly = new TreeSet<>();
        for (final String path : paths) {
            final String name = ToolText.split(outermostHeld(path), "/").getFirst();
            if (!name.equals(path) && !paths.contains(name)) {
                partly.add(name);
            }
        }
        if (partly.isEmpty()) {
            return;
        }
        holder.addElement(XSL, "variable", "name", "mcp_read", "as", "xs:string*", "select", "("
                + paths.stream().map(XPathText::literal).collect(Collectors.joining(", ")) + ")");
        final XmlElement each = holder.addElement(XSL, "for-each", "select", "data[normalize-space(@name) = ("
                + partly.stream().map(XPathText::literal).collect(Collectors.joining(", "))
                + ")]/descendant-or-self::data[@name][normalize-space(@value)]" + nils);
        each.addElement(XSL, "variable", "name", "mcp_path", "select",
                "string-join(ancestor-or-self::data/normalize-space(@name), '/')");
        final XmlElement choose = each.addElement(XSL, "choose");
        final Set<String> heldXml = heldXmlReadBelow(paths);
        heldXmlUnchecked(choose, "$mcp_path", "@value", heldXml);
        if (parsesJson) {
            heldJsonUnread(choose, "$mcp_path", nilValues, DATA_BELOW, heldXml);
        }
        choose.addElement(XSL, "when", "test", "data and (" + readBelow("$mcp_path", DATA_BELOW) + ")")
                .append(new XmlComment(" its data are checked one by one "));
        logUnread(choose.addElement(XSL, "otherwise"), "$mcp_path", DATA_BELOW);
    }

    // The fields held as XML (xml_fields) that some path reads below, at any depth of held fields: each read in part
    // through its parsed nodes, so not checked as a field no rule reads (external report of 2026-12-20: a CSV column
    // held as XML, read as payload/msg/sender, was logged as read by no rule, giving a correct parse an Error stream).
    private Set<String> heldXmlReadBelow(final Set<String> paths) {
        final Set<String> out = new TreeSet<>();
        for (final String path : paths) {
            MappingFacts.HeldField held = MappingFacts.heldField(m.jsonFields(), m.xmlFields(), path);
            while (held != null) {
                if (held.xml()) {
                    out.add(held.field());
                }
                held = MappingFacts.heldField(m.jsonFields(), m.xmlFields(), held.field());
            }
        }
        return out;
    }

    // The one place a field held as XML is left out of the unread checks (the record's keys, a Data Splitter
    // record's data, the keys of held JSON): where the path is a held XML field some path reads below
    // ([#heldXmlReadBelow]) and its value parses as XML, its nodes aren't checked (TOOLS.md: one read below as XML
    // isn't checked). A value that isn't XML falls through to be logged whole, as held JSON that isn't JSON is (decided
    // by the user 2026-12-20): nothing can read it.
    private static void heldXmlUnchecked(final XmlElement choose,
                                         final String path,
                                         final String value,
                                         final Set<String> heldXml) {
        if (heldXml.isEmpty()) {
            return;
        }
        choose.addElement(XSL, "when", "test", path + " = (" + heldXml.stream().map(XPathText::literal)
                        .collect(Collectors.joining(", ")) + ") and exists(mcp:parse-xml(" + value + "))")
                .append(new XmlComment(" XML held as text: not checked "));
    }

    // A leaf some path reads below as JSON's keys: the JSON it holds, parsed, each of its leaves checked by its path
    // below the leaf's (a key holding XML some path reads below left out: heldXmlUnchecked); the leaf itself where it
    // holds no JSON.
    private void heldJsonUnread(final XmlElement choose,
                                final String path,
                                final String nils,
                                final List<String> below,
                                final Set<String> heldXml) {
        final XmlElement held = choose.addElement(XSL, "when", "test", readBelow(path, JSON_BELOW));
        held.addElement(XSL, "variable", "name", "mcp_held", "select", "mcp:json-to-xml(" + (below.equals(JSON_BELOW)
                ? "."
                : "@value") + ")");
        final XmlElement parsed = held.addElement(XSL, "choose");
        final XmlElement keys = parsed.addElement(XSL, "when", "test", "$mcp_held")
                .addElement(XSL, "for-each", "select", "$mcp_held//*[not(*)][normalize-space(.)]" + nils);
        keys.addElement(XSL, "variable", "name", "mcp_held_path", "select", "concat(" + path + ", "
                + spelledKeys("ancestor-or-self::*[@key]") + ")");
        if (heldXml.isEmpty()) {
            logUnread(keys, "$mcp_held_path", JSON_BELOW);
        } else {
            final XmlElement key = keys.addElement(XSL, "choose");
            heldXmlUnchecked(key, "$mcp_held_path", ".", heldXml);
            logUnread(key.addElement(XSL, "otherwise"), "$mcp_held_path", JSON_BELOW);
        }
        logUnread(parsed.addElement(XSL, "otherwise"), path, below);
    }

    // The keys of the JSON elements selected, as the mapping spells a field (JsonFieldNames): each dotted, a key that
    // is empty, holds a dot, a slash or `['`, or starts with `[` in brackets and quotes, a quote in it doubled; so a
    // read path matches it (before, keys joined by dots matched no bracketed spelling: every `value['@odata.id']`
    // read was reported unread). Each with its dot first.
    private static String spelledKeys(final String elements) {
        return "string-join(for $k in " + elements + "/normalize-space(@key) return if ($k = '' or "
               + "contains($k, '.') or contains($k, '/') or starts-with($k, '[') or contains($k, \"['\")) then "
               + "concat(\"['\", replace($k, \"'\", \"''\"), \"']\") else concat('.', $k), '')";
    }

    // Whether some read path is below the path, after one of the separators.
    private static String readBelow(final String path, final List<String> separators) {
        return "some $read in $mcp_read satisfies (" + separators.stream()
                .map(separator -> "starts-with($read, concat(" + path + ", " + XPathText.literal(separator) + "))")
                .collect(Collectors.joining(" or ")) + ")";
    }

    // The field at the path logged, once a stream, unless a read path is it, or holds it (the path starts with the
    // read path and one of the separators).
    private void logUnread(final XmlElement parent, final String path, final List<String> separators) {
        final XmlElement unread = parent.addElement(XSL, "if", "test", "not(some $read in $mcp_read satisfies ("
                + path + " = $read" + separators.stream()
                .map(separator -> " or starts-with(" + path + ", concat($read, " + XPathText.literal(separator) + "))")
                .collect(Collectors.joining()) + "))");
        unread.addElement(XSL, "variable", "name", "mcp_unread", "select", "concat(" + onceKey("unread") + ", "
                                                                           + path + ")");
        final XmlElement first = unread.addElement(XSL, "if", "test", "not(string(stroom:get($mcp_unread)))");
        first.addElement(XSL, "value-of", "select", "stroom:put($mcp_unread, 'y')");
        first.addElement(XSL, "sequence", "select", "stroom:log('WARN', concat(" + XPathText.literal(UNREAD_FIELD)
                                                    + ", " + path + ", " + XPathText.literal(UNREAD_FIELD_END) + "))");
    }

    private static void readRecordNo(final XmlElement eventTemplate,
                                     final XmlElement apply,
                                     final XmlElement rulesTemplate) {
        eventTemplate.insert(leading(eventTemplate, "param"), XmlElement.create(XSL, "variable", "name", RECORD_NO,
                "select", "stroom:record-no()"));
        eventTemplate.insert(leading(eventTemplate, "param", "variable"), XmlElement.create(XSL, "sequence",
                "select", READ_RECORD_NO));
        if (apply != null) {
            apply.addElement(XSL, "with-param", "name", RECORD_NO, "select", "$" + RECORD_NO, "tunnel", "yes");
            rulesTemplate.insert(0, XmlElement.create(XSL, "param", "name", RECORD_NO, "tunnel", "yes"));
        }
    }

    // The index, among a template's children, after its leading xsl elements of these names (and the white space
    // and comments between them).
    private static int leading(final XmlElement template, final String... names) {
        final Set<String> wanted = Set.of(names);
        final List<XmlNode> children = template.children();
        int after = 0;
        for (int i = 0; i < children.size(); i++) {
            if (children.get(i) instanceof final XmlElement element) {
                if (!XSL.equals(element.namespace()) || !wanted.contains(element.localName())) {
                    break;
                }
                after = i + 1;
            }
        }
        return after;
    }

    // The call logging a record of the rule's kind: once a stream for each kind (its group: the rule and the values the
    // rules test), the first record's line as it was, not the records run together on one line, so no line is longer
    // than a record's.
    private void logKind(final XmlElement holder, final EventRule rule, final String text, final List<String> tested) {
        final XmlElement call = holder.addElement(XSL, "call-template", "name", logKindTemplate());
        call.addElement(XSL, "with-param", "name", "group", "select", "concat(" + XPathText.literal(rule.name()
                                                                                                + "|") + ", "
                                                                          + testedValues(tested) + ")");
        call.addElement(XSL, "with-param", "name", "line", "select", logged(text.replace("{rule}", rule.name()),
                tested));
        logKindCalled = true;
    }

    // The template that logs a record of a kind, once a stream for each kind (its group), as fields no rule reads are
    // logged.
    private void logKinds(final XmlElement sheet) {
        if (!logKindCalled) {
            return;
        }
        final XmlElement template = XmlElement.create(XSL, "template", "name", logKindTemplate());
        template.addElement(XSL, "param", "name", "group");
        template.addElement(XSL, "param", "name", "line");
        final XmlElement first = template.addElement(XSL, "if", "test",
                "not(string(stroom:get(concat(" + onceKey("kind") + ", $group))))");
        first.addElement(XSL, "value-of", "select", "stroom:put(concat(" + onceKey("kind") + ", $group), 'y')");
        first.addElement(XSL, "sequence", "select", "stroom:log('INFO', $line)");
        sheet.append(new XmlComment(XsltComments.comment(logKindTemplate() + ": a record a rule keeps as Unknown on "
                                                         + "purpose, or a catch-all rule takes, logged once a "
                                                         + "stream for each kind (the rule and the values the rules "
                                                         + "test)")));
        sheet.append(template);
    }

    // The values the rules test, joined, for a kept-Unknown record's kind ('' when the rules test none).
    private String testedValues(final List<String> tested) {
        if (tested.isEmpty()) {
            return "''";
        }
        final List<String> values = tested.stream()
                .map(field -> "string((" + ref(field, null, "condition", null) + ")[1])")
                .toList();
        return "string-join((" + String.join(", ", values) + "), '|')";
    }

    // The values the rules test, put in the log lines: a whole feed's missed records are then grouped from its Error
    // streams alone, however large the feed, without reading the raw records.
    private String logged(final String text, final List<String> tested) {
        logsRecordNo = true;
        final List<String> logParts = new ArrayList<>(List.of(XPathText.literal(text), "$" + RECORD_NO));
        if (!tested.isEmpty()) {
            final List<String> values = tested.stream()
                    .map(field -> "concat(" + XPathText.literal(field + "=") + ", string((" + ref(field, null,
                            "condition", null) + ")[1]))")
                    .toList();
            logParts.addAll(List.of("' ('", "string-join((" + String.join(", ", values) + "), ' | ')", "')'"));
        }
        return "concat(" + String.join(", ", logParts) + ")";
    }

    // Whether the translation checks for fields no rule reads: its records' fields are named.
    private boolean checksUnreadFields() {
        return "data_splitter".equals(m.input()) || "json".equals(m.input());
    }

    private void writeRules(final XmlElement recordTemplate, final List<EventRule> rules, final List<Rooted> trees) {
        final boolean isConditional = rules.stream().anyMatch(rule -> !rule.when().isEmpty());
        final List<String> tested = new ArrayList<>(rules.stream()
                .flatMap(rule -> rule.when().stream())
                .map(Condition::field)
                .filter(XsltGenerator::isSet)
                .distinct()
                .toList());
        final List<String> logged = tested.subList(0, Math.min(LOGGED_FIELDS, tested.size()));
        final XmlElement body = isConditional
                ? recordTemplate.addElement(XSL, "choose")
                : recordTemplate;
        // Each rule's test and whether it leaves its records untranslated, in order, for the check of fields no rule
        // reads.
        final List<String> tests = new ArrayList<>();
        final List<Boolean> drops = new ArrayList<>();
        // A mapping marking its catch-all (catch_all) says which it is; one marking none (hand-written, or saved
        // before the flag) has it inferred.
        final boolean flagged = m.events().stream().anyMatch(EventRule::catchAll);
        for (final Rooted rooted : trees) {
            final EventRule rule = rooted.rule();
            // Each condition is a comparison or a call, which bind tighter than and: no brackets needed.
            final String test = rule.when().stream().map(c -> condition(c, false)).collect(Collectors.joining(" and "));
            final XmlElement holder = isConditional
                    ? (test.isEmpty()
                    ? body.addElement(XSL, "otherwise")
                    : body.addElement(XSL, "when", "test", test))
                    : body;
            tests.add(test);
            drops.add(rule.drop());
            final List<List<Condition>> earlier = rules.subList(0, rules.indexOf(rule)).stream()
                    .filter(before -> !before.drop())
                    .map(EventRule::when)
                    .toList();
            if (!rule.drop() && checksUnreadFields() && !itemMode) {
                unreadCalled = true;
                if (!isConditional) {
                    holder.addElement(XSL, "call-template", "name", unreadTemplate());
                }
            }
            final Object when = rule.when().isEmpty()
                    ? "every record"
                    : rule.when().stream().map(c -> condition(c, true)).toList();
            if (rule.drop()) {
                holder.append(new XmlComment(" " + rule.name() + ": left untranslated on purpose "));
                final Map<String, Object> entry = new LinkedHashMap<>();
                entry.put("event", rule.name());
                entry.put("when", when);
                entry.put("dropped", true);
                summary.add(entry);
            } else {
                writeRule(rule, rooted.root(), holder, isConditional, logged, isConditional
                                                                              && catchAll(rule, earlier, flagged));
                final Set<String> fields = new TreeSet<>();
                final List<FieldMapping> entries = new ArrayList<>(m.common());
                entries.addAll(rule.fields());
                FieldGroup.leaves(entries).stream().map(FieldGroup.Leaf::entry)
                        .forEach(e -> fields.add(e.strippedPath() + (isSet(e.dataName())
                                ? "[" + e.dataKey() + "]"
                                : "")));
                final Map<String, Object> entry = new LinkedHashMap<>();
                entry.put("event", rule.name());
                entry.put("when", when);
                entry.put("fields", List.copyOf(fields));
                summary.add(entry);
            }
            if (test.isEmpty() && isConditional) {
                break;
            }
        }
        if (isConditional && rules.stream().allMatch(rule -> !rule.when().isEmpty()) && "warn".equals(m.unmatched())) {
            final XmlElement otherwise = body.addElement(XSL, "otherwise");
            otherwise.addElement(XSL, "sequence", "select", "stroom:log('WARN', " + logged(UNMATCHED, logged) + ")");
        }
        if (isConditional && unreadCalled && checksUnreadFields() && !itemMode) {
            unreadCheckBefore(recordTemplate, body, tests, drops);
        }
    }

    // Whether a rule is a catch-all: the rule marked catch_all, when the mapping marks one; else inferred, as it takes
    // what the rules before it leave, being the one with no conditions after rules with them, or one whose conditions
    // are fewer than an earlier rule's, all of them that rule's (variant=cef, after variant=cef and
    // cef_name=APPFW_SQL).
    private static boolean catchAll(final EventRule rule, final List<List<Condition>> earlier, final boolean flagged) {
        if (flagged) {
            return rule.catchAll();
        }
        if (earlier.isEmpty()) {
            return false;
        }
        return rule.when().isEmpty()
               || earlier.stream().anyMatch(before -> before.size() > rule.when().size()
                                                      && before.containsAll(rule.when()));
    }

    // The check of fields no rule reads, called once before the rules (asked for by the user: a call in each rule's
    // branch was unsightly, and a branch added by hand would miss it), for every record but those a rule leaves
    // untranslated on purpose (seen in the e2e suite: their fields reported as read by no rule). A drop rule takes a
    // record when its test holds and no translating rule before it does.
    private void unreadCheckBefore(final XmlElement recordTemplate,
                                          final XmlElement rules,
                                          final List<String> tests,
                                          final List<Boolean> drops) {
        final List<String> dropped = new ArrayList<>();
        final List<String> translatingBefore = new ArrayList<>();
        for (int i = 0; i < tests.size(); i++) {
            final String test = tests.get(i).isEmpty()
                    ? "true()"
                    : "(" + tests.get(i) + ")";
            if (drops.get(i)) {
                dropped.add(translatingBefore.isEmpty()
                        ? test
                        : "(" + test + " and not(" + String.join(" or ", translatingBefore) + "))");
            } else {
                translatingBefore.add(test);
            }
        }
        final int at = recordTemplate.children().indexOf(rules);
        final XmlElement call = XmlElement.create(XSL, "call-template", "name", unreadTemplate());
        if (dropped.isEmpty()) {
            recordTemplate.insert(at, call);
        } else {
            final XmlElement guard = XmlElement.create(XSL, "if", "test", "not(" + String.join(" or ", dropped) + ")");
            guard.append(call);
            recordTemplate.insert(at, guard);
        }
        recordTemplate.insert(at, new XmlComment(XsltComments.comment("Fields of the record no rule reads are "
                                                                      + "logged (" + unreadTemplate() + ")"
                                                                      + (dropped.isEmpty()
                ? ""
                : ", but for records left untranslated on purpose"))));
    }

    private void writeRule(final EventRule rule,
                           final EventNode tree,
                           final XmlElement holder,
                           final boolean isConditional,
                           final List<String> tested,
                           final boolean catchAll) {
        final String name = ruleNames.get(rule.name());
        final XmlElement home;
        if (name != null) {
            // The kind's own template, run on the record; its variables are declared in it.
            invoke(holder, name);
            home = newTemplate(name);
            ruleTemplates.add(new RuleTemplate(ruleHeader(rule, isConditional), home));
        } else {
            home = holder;
        }
        if (isSet(rule.allowUnknown())) {
            final String reason = rule.allowUnknown().replace("--", "-");
            home.append(new XmlComment(" " + rule.name() + ": EventDetail/Unknown on purpose: " + reason + " "));
            // Logged (INFO, into the raw stream's Error stream) so a whole feed's Unknown records are found from its
            // Error streams, not by sampling its Events: once a stream for each kind, the rule and the values the
            // rules test (asked for by the user: a line a record filled the Error stream), the first record's line
            // as it was, not the records run together on one line, so no line is longer than a record's.
            // The rule marked catch_all logs what it catches as a catch-all, Unknown on purpose or not: uncatalogued
            // records, which review_coverage reads by their Caught by lines.
            logKind(holder, rule, rule.catchAll() && catchAll
                    ? CAUGHT
                    : KEPT_UNKNOWN, tested);
        } else if (catchAll) {
            // A catch-all rule's records logged as a kept-Unknown rule's are (asked for by the user: seen in chat 163,
            // two kinds of event no one had seen went through a catch-all into Alerts, and nothing said so), so
            // review_coverage finds the kinds it takes for the user to classify.
            logKind(holder, rule, CAUGHT, tested);
        }
        final Runnable write = () -> {
            final XmlElement event = zipGuard(home, tree).addElement(ns, "Event");
            if (markRules) {
                // A processing instruction the output carries: a comment in the stylesheet is not copied to the
                // output, and one written (xsl:comment) Stroom's stepping drops, so every event was left to the guess
                // by its elements (seen in testing, an event with an element added by hand fitted no rule).
                event.addElement(XSL, "processing-instruction", "name", RULE_INSTRUCTION).setText(rule.name());
            }
            emit(event, tree, null, false);
        };
        if (name != null) {
            inScope(home, write);
        } else {
            write.run();
        }
    }

    // A record's zone from its source: the value (blank-trimmed), each mapped value its zone, then mcp:zone.
    private String zoneText(final ZoneSource source) {
        final String value = "normalize-space(string((" + (source.field() != null
                ? XPathText.fieldText(m, source.field())
                : "stroom:meta(" + XPathText.literal(source.meta()) + ")") + ")[1]))";
        String mapped = value;
        if (source.map() != null) {
            final List<Map.Entry<String, String>> entries = new ArrayList<>(source.map().entrySet());
            for (int i = entries.size() - 1; i >= 0; i--) {
                mapped = XPathText.mapStepText(value, entries.get(i).getKey(), entries.get(i).getValue(), mapped);
            }
        }
        return "mcp:" + ZONE_FUNCTION + "(" + mapped + ", " + XPathText.literal(source.defaultZone()) + ")";
    }

    // The XSLT's own functions, one per repeated conversion: a value in, the converted value out.
    private List<XmlElement> ownFunctions() {
        final List<XmlElement> out = new ArrayList<>(render.functions(fillsTemplates, namesMasks));
        if (zoneFunctionWanted && module == null) {
            // A module's comes from the feed's helpers module.
            out.add(zoneFunction());
        }
        if (changeFunctionWanted) {
            out.addAll(ChangeData.functions(ns, changeFunction, changeNodeFunction, dataNameFunction));
        }
        if (dataNameFunctionWanted) {
            out.add(ChangeData.nameFunction(dataNameFunction));
        }
        if (dataFunctionUsed) {
            final XmlElement function = XmlElement.create(XSL, "function", "name", "mcp:" + dataFunction, "as",
                    "element()?");
            function.append(new XmlComment(XsltComments.comment("A Data entry, Name and Value, when the value is "
                                                                + "present" + (m.nilValues().isEmpty()
                    ? " (not blank)"
                    : " (not blank, nor " + String.join(", ", m.nilValues()) + ")"))));
            function.addElement(XSL, "param", "name", "name", "as", "xs:string");
            function.addElement(XSL, "param", "name", "value", "as", "item()*");
            final XmlElement present = function.addElement(XSL, "if", "test", "exists($value[normalize-space(.)]"
                                                                              + nil() + ")");
            present.addElement(ns, "Data", "Name", "{$name}", "Value", "{$value[1]}");
            out.add(function);
        }
        if (valuesFunctionUsed) {
            out.add(valuesFunction(valuesFunction));
        }
        if (readsPairs()) {
            out.add(PairMap.function("mcp:" + pairsFunction, m.extract().stream()
                    .filter(Extraction::isPairs)
                    .map(ex -> ex.pairs().style())
                    .toList()));
        }
        for (final Map.Entry<Shape, String> entry : keyedFunctions.entrySet()) {
            final Shape shape = entry.getKey();
            final XmlElement function = XmlElement.create(XSL, "function", "name", "mcp:" + entry.getValue(), "as",
                    "xs:string?");
            function.append(new XmlComment(XsltComments.comment("The value of a key in the text: the regex "
                                                                + shape.prefix() + "<key>" + shape.suffix()
                                                                + ", its first group")));
            function.addElement(XSL, "param", "name", "text", "as", "item()*");
            function.addElement(XSL, "param", "name", "key", "as", "xs:string");
            function.addElement(XSL, "sequence", "select", XPathText.keyedText(shape.prefix(), shape.suffix(),
                    shape.flags()));
            out.add(function);
        }
        for (final Map.Entry<Conversion, String> entry : ownFunctions.entrySet()) {
            final Conversion conversion = entry.getKey();
            final String body = conversion.isTime()
                    ? XPathText.timeExpression(conversion.value(), conversion.timezone(), "$value")
                    : XPathText.transformExpression(conversion.value(), "$value");
            final XmlElement function = XmlElement.create(XSL, "function", "name", "mcp:" + entry.getValue(), "as",
                    "xs:string?");
            // Any one item, as the inline expression takes it: a node's text, or a number from an xpath.
            function.addElement(XSL, "param", "name", "value", "as", "item()?");
            function.addElement(XSL, "sequence", "select", body);
            out.add(function);
        }
        return out;
    }

    /// @param name Its name, with its prefix ([XPathText#VALUES_FUNCTION], a group's with its mode).
    /// @return The function giving a JSON field's values one by one, blank ones left out
    /// (`mcp:values($field)`): an array's items, or the field itself.
    static XmlElement valuesFunction(final String name) {
        final XmlElement function = XmlElement.create(XSL, "function", "name", name, "as",
                "node()*");
        function.append(new XmlComment(XsltComments.comment("A field's values: an array's items, or the field "
                                                            + "itself; blanks left out")));
        function.addElement(XSL, "param", "name", "field", "as", "node()*");
        function.addElement(XSL, "sequence", "select", "$field" + XPathText.ITEMS_STEP + "[normalize-space(.)]");
        return function;
    }

    /// @return The function writing a record's time zone as Stroom reads one (`mcp:zone(value, default)`): a whole
    /// translation's own, or the feed's helpers module's for a source type group.
    static XmlElement zoneFunction() {
        // As ZoneSource.asGiven writes a zone: an offset Stroom can't read but whose meaning is plain (+5, +5:30,
        // +10.5, after any UTC/GMT/UT) as it reads it; blank, the default; anything else as it is.
        final XmlElement function = XmlElement.create(XSL, "function", "name", "mcp:" + ZONE_FUNCTION, "as",
                "xs:string");
        function.append(new XmlComment(XsltComments.comment("A record's time zone as Stroom reads one: the "
                                                            + "default where the record gives none")));
        function.addElement(XSL, "param", "name", "value", "as", "xs:string");
        function.addElement(XSL, "param", "name", "default", "as", "xs:string");
        // A UTC, GMT or UT prefix only before an offset (XPath's replace refuses a regex matching nothing).
        function.addElement(XSL, "variable", "name", "prefix", "select",
                "if (matches($value, '^(UTC|GMT|UT)[+-]')) then replace($value, '^(UTC|GMT|UT)[+-].*$', '$1') "
                + "else ''");
        function.addElement(XSL, "variable", "name", "offset", "select",
                "substring($value, string-length($prefix) + 1)");
        function.addElement(XSL, "sequence", "select", "if ($value = '') then $default "
                + "else if (matches($offset, '^[+-]\\d(:\\d\\d)?$')) then concat($prefix, "
                + "substring($offset, 1, 1), '0', substring($offset, 2, 1), ':', "
                + "if (string-length($offset) gt 2) then substring($offset, 4, 2) else '00') "
                + "else if (matches($offset, '^[+-]\\d{1,2}\\.(5|25|75)$')) then concat($prefix, "
                + "substring($offset, 1, 1), format-number(xs:integer(substring-before(substring($offset, 2), "
                + "'.')), '00'), ':', "
                + "if (ends-with($offset, '.25')) then '15' else if (ends-with($offset, '.75')) then '45' else "
                + "'30') "
                + "else $value");
        return function;
    }

    /// Each of the template's variables declared just before the first element that reads it, inside the innermost
    /// element holding every read (asked for by the user: hoisted to the template's start, thirty of them, the XSLT
    /// was hard to read against their use). Last first, so a variable another reads is placed before that one.
    ///
    /// @param template A template.
    public static void justInTime(final XmlElement template) {
        final List<XmlElement> variables = template.iterElements(XSL, "variable");
        for (int v = variables.size() - 1; v >= 0; v--) {
            final XmlElement variable = variables.get(v);
            final Pattern pattern = Pattern.compile("\\$" + Pattern.quote(or(variable.get("name"), ""))
                                                    + "(?![\\w.-])", Pattern.UNICODE_CHARACTER_CLASS);
            // Only the reads under its parent: another variable of the same
            // name elsewhere has reads of its own (seen in chat 187: two groups' `item` in one View, each taking the
            // other's reads, both moved out of their loops, so each read the record).
            final List<XmlElement> reads = new ArrayList<>();
            for (final XmlElement el : inScope(variable)) {
                if (el.attributes().stream().anyMatch(attribute -> pattern.matcher(attribute.value()).find())) {
                    reads.add(el);
                }
            }
            if (reads.isEmpty()) {
                continue;
            }
            final List<List<XmlElement>> chains = reads.stream().map(read -> chain(read, template)).toList();
            XmlElement common = template;
            final int shortest = chains.stream().mapToInt(List::size).min().orElse(0);
            for (int level = 0; level < shortest; level++) {
                final XmlElement at = chains.getFirst().get(level);
                final int depth = level;
                if (chains.stream().allMatch(chain -> chain.get(depth) == at)) {
                    common = at;
                } else {
                    break;
                }
            }
            // The first read in document order as it is now (a variable moved already reads from where it went).
            final XmlElement first = reads.getFirst();
            final List<XmlElement> path = chain(first, template);
            final int commonAt = indexOf(path, common);
            XmlElement parent;
            XmlNode child;
            if (common == first || path.size() <= commonAt + 1) {
                parent = first.parent();
                child = first;
            } else {
                parent = common;
                child = path.get(commonAt + 1);
            }
            while (parent != null && parent != template && XSL.equals(parent.namespace())
                   && NO_VARIABLES.contains(parent.localName())) {
                child = parent;
                parent = parent.parent();
            }
            // Never into a loop it isn't in already (a group's): there its value would be read from the loop's item.
            final XmlElement origin = variable.parent();
            for (XmlElement at = parent; at != null && at != template; at = at.parent()) {
                if (at.is(XSL, "for-each") && !within(origin, at)) {
                    child = at;
                    parent = at.parent();
                }
            }
            if (parent == null) {
                continue;
            }
            variable.parent().remove(variable);
            parent.insert(parent.indexOf(child), variable);
        }
    }

    // The elements a variable's reads are looked for in: everything under its parent (not only after it: a styled
    // template's variables are put at its start in reverse order before being placed), but not under another
    // parent, so a loop's variable is never taken out of its loop by another loop's reads of the same name.
    private static List<XmlElement> inScope(final XmlElement variable) {
        final XmlElement parent = variable.parent();
        if (parent == null) {
            return List.of();
        }
        final List<XmlElement> out = new ArrayList<>(parent.iterElements());
        out.remove(parent);
        out.remove(variable);
        return out;
    }

    // Whether the element is the ancestor or the element itself.
    private static boolean within(final XmlElement element, final XmlElement ancestor) {
        for (XmlElement at = element; at != null; at = at.parent()) {
            if (at == ancestor) {
                return true;
            }
        }
        return false;
    }

    private static List<XmlElement> chain(final XmlElement element, final XmlElement template) {
        final List<XmlElement> out = new ArrayList<>();
        for (XmlElement at = element; at != null; at = at.parent()) {
            out.addFirst(at);
            if (at == template) {
                break;
            }
        }
        return out;
    }

    private static int indexOf(final List<XmlElement> path, final XmlElement element) {
        for (int i = 0; i < path.size(); i++) {
            if (path.get(i) == element) {
                return i;
            }
        }
        return -1;
    }

    private static String or(final String value, final String otherwise) {
        return value == null || value.isEmpty()
                ? otherwise
                : value;
    }

    private static boolean isSet(final String text) {
        return text != null && !text.isEmpty();
    }

    // --------------------------------------------------------------------------------


    /// Required elements of a rule that are left out when their input fields are empty: drop from the warnings what
    /// the sample check found filled in every record of the rule (see
    /// [stroom.ai.impl.tools.draft.LocalCheck#requiredFilled]).
    ///
    /// @param warnings The warnings, changed in place.
    /// @param filled   The required elements every sample record of their rule fills, by rule.
    public static void withoutRequiredFilled(final List<String> warnings, final Map<String, Set<String>> filled) {
        if (filled.isEmpty()) {
            return;
        }
        final List<String> out = new ArrayList<>();
        for (final String warning : warnings) {
            final Matcher found = REQUIRED_LEFT_OUT_WARNING.matcher(warning);
            if (!found.matches() || !filled.containsKey(found.group(1))) {
                out.add(warning);
                continue;
            }
            final List<String> left = new ArrayList<>();
            final Matcher quoted = Pattern.compile("'([^']*)'").matcher(found.group(2));
            while (quoted.find()) {
                if (!filled.get(found.group(1)).contains(quoted.group(1))) {
                    left.add(quoted.group(1));
                }
            }
            if (!left.isEmpty()) {
                out.add("[" + found.group(1) + "] required " + ToolText.list(left) + found.group(3));
            }
        }
        warnings.clear();
        warnings.addAll(out);
    }

    /// The required elements each rule's warning says are left out when their inputs are empty
    /// ([#REQUIRED_LEFT_OUT]), as the warnings stand (after [#withoutRequiredFilled], say).
    ///
    /// @param warnings The warnings.
    /// @return The elements, by rule, in the order warned; none for no such warning.
    public static Map<String, List<String>> requiredLeftOut(final List<String> warnings) {
        final Map<String, List<String>> out = new LinkedHashMap<>();
        for (final String warning : warnings) {
            final Matcher found = REQUIRED_LEFT_OUT_WARNING.matcher(warning);
            if (!found.matches()) {
                continue;
            }
            final Matcher quoted = Pattern.compile("'([^']*)'").matcher(found.group(2));
            while (quoted.find()) {
                out.computeIfAbsent(found.group(1), ignored -> new ArrayList<>()).add(quoted.group(1));
            }
        }
        return out;
    }

    /// What [XsltGenerator#generate(TranslationMapping, EventSchema, String, boolean)] gives.
    ///
    /// @param ok            True if there are no problems.
    /// @param problems      What stops the XSLT being written, per mapping entry.
    /// @param warnings      What may be wrong.
    /// @param events        Per rule: its name, `when` (its conditions with the input's selectors, or `every
    ///                      record`), and `fields` (the paths it writes) or `dropped`.
    /// @param xslt          The XSLT, or null when there are problems.
    /// @param referenceMaps `reference_maps`: the reference maps lookups read, sorted.
    /// @param dictionaries  The Dictionary docs read, sorted.
    /// @param items         `items`: the mapping's for_each, or null.
    /// @param requiredOnInput Each rule's required elements written only when their inputs have a value (paths
    ///                      below Event), by rule, for the sample check to count the records that leave them out
    ///                      (not in [#toMap()]).
    public record Generated(boolean ok,
                            List<String> problems,
                            List<String> warnings,
                            List<Map<String, Object>> events,
                            String xslt,
                            List<String> referenceMaps,
                            List<String> dictionaries,
                            String items,
                            Map<String, List<String>> requiredOnInput) {

        /// @return It as a map, keys in the order the golden files pin: `ok`, `problems`, `warnings`, `events`, `xslt`,
        /// `reference_maps`, `dictionaries` and, with for_each, `items`.
        public Map<String, Object> toMap() {
            final Map<String, Object> map = new LinkedHashMap<>();
            map.put("ok", ok);
            map.put("problems", problems);
            map.put("warnings", warnings);
            map.put("events", events);
            map.put("xslt", xslt);
            map.put("reference_maps", referenceMaps);
            map.put("dictionaries", dictionaries);
            if (items != null) {
                map.put("items", items);
            }
            return map;
        }
    }


    // --------------------------------------------------------------------------------


    private record Derived(Extraction extraction, int nr) {

    }

    private record Keyed(String function, String key) {

    }

    private record Shape(String field, String xpath, String scope, String flags, String prefix, String suffix) {

    }

    /// An entry's input.
    ///
    /// @param field The input field, or null.
    /// @param xpath The XPath computing it, or null.
    /// @param scope With for_each, `record` for the record's input.
    record Source(String field, String xpath, String scope) {

    }

    private record Run(int start, int length, List<String> tokens) {

    }

    private record NamedTemplate(String name, XmlElement template) {

    }

    private record RuleTemplate(String header, XmlElement template) {

    }

    private record Rooted(EventRule rule, EventNode root) {

    }

    private record Read(XmlElement element, String attribute) {

    }

    private record Item(int index, int isData, int n, EventNode node, EventNode.DataEntry data) {

    }

    // A group whose loop is being written (or checked): its entry, the variable holding its item, a zip's lists
    // (name -> the expression of the list), and its element's node (null for a Data group, or a check).
    private record Frame(FieldMapping group, String variable, Map<String, String> lists, EventNode node) {

    }

    // The common module's System Name made its System part's parameter: the value its mapping gives is the
    // parameter's default, which each group's own replaces.
    private record SystemParam(TranslationMapping mapping, String defaultName) {

        static SystemParam of(final TranslationMapping common) {
            final List<FieldMapping> entries = new ArrayList<>();
            String found = null;
            for (final FieldMapping entry : common.common()) {
                if ("EventSource/System/Name".equals(entry.strippedPath()) && entry.value() != null) {
                    found = entry.value();
                    final Map<String, Object> json = new LinkedHashMap<>(entry.toJson(DumpMode.WITHOUT_NONE));
                    json.remove("value");
                    json.put("xpath", "$" + SourceTypeModule.SYSTEM_PARAM);
                    entries.add(FieldMapping.fromJson(json));
                } else {
                    entries.add(entry);
                }
            }
            return new SystemParam(found == null
                    ? common
                    : common.withCommonAndShared(entries, common.shared()), found);
        }
    }

    // A conversion that could be a function of the XSLT's own: a transform, or a time format and zone.
    private record Conversion(boolean isTime, String value, String timezone) {

        /// @param transform A transform.
        /// @return It as a conversion.
        static Conversion transform(final String transform) {
            return new Conversion(false, transform, null);
        }

        /// @param format   A time format.
        /// @param timezone Its zone, or null.
        /// @return It as a conversion.
        static Conversion time(final String format, final String timezone) {
            return new Conversion(true, format, timezone);
        }

        /// @return Its key as text, e.g. `('time', 'yyyy', 'UTC')`: the XSLT's functions are in this key's order,
        /// which the golden XSLTs pin.
        String repr() {
            return isTime
                    ? "('time', " + ToolText.repr(value) + ", " + ToolText.repr(timezone) + ")"
                    : "('transform', " + ToolText.repr(value) + ")";
        }
    }
}

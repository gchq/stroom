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
import stroom.ai.impl.tools.generation.PairScanner;

import java.math.BigInteger;
import java.util.ArrayList;
import java.util.Collection;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.TreeSet;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.BiFunction;
import java.util.function.Function;
import java.util.function.Predicate;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/// Groups records into shapes, one per kind of event, across the streams of a survey; `known` signatures (from an
/// earlier survey) are recognised.
///
/// A feed's streams rarely show every event type in one stream, so the agent samples stream after stream and
/// groups records into shapes until a few more streams add nothing new. A shape is signed by:
///
/// - JSON, XML, key=value: which fields a record has, plus the values of fields that usually name the event
///   (action, event, type, category, logger and similar). A message-like field (body, message, msg...) is
///   unwrapped: JSON inside it (after any text prefix or byte order mark) is signed the same way, and key=value
///   pairs in it keep the values of naming keys (type="LOGIN", or Action: [Login]). Its text is masked as below only
///   when nothing else names the event, so a wrapper (e.g. syslog shipped as JSON) doesn't hide the kinds. A field
///   of free text by another name (a Windows event's Data) is read for naming pairs too, never masked.
/// - Delimited: the values of those naming columns, or of the low-variety columns when none is named that way.
/// - CEF: the header's vendor, product, signature id and name.
/// - Lines of no one format (mixed, or unknown text): a line that is a whole JSON object by its fields, as a JSON
///   line; one that ends in a JSON object after a text prefix (a time and level) by that object's fields, the prefix
///   left out, as a message field's JSON is.
/// - Syslog and other text: the message with its variable parts masked (numbers, addresses, quoted strings),
///   merged with other messages that differ only in a few words (user names, hosts), in the style of Drain.
///
/// Records are grouped by kind of event, not by signature (with optional fields every wide record would otherwise be a
/// shape of its own, the survey never covering and its document growing by kilobytes a record): a structured record by
/// its kind key ([KindKeys#kindKey]), else by its fields ([KindKeys#fieldsKey], at most [#MOST_FIELD_SET_KINDS] such
/// kinds); a delimited, CEF or text record by its signature, which says its kind already. A shape here is a kind.
///
/// A shape is JSON, as the survey doc keeps it: `signature` (its key), `known`, `count`, `examples` (each `text`,
/// `location`: `stream`, `part`, `record`, and its field blocks), `streams`, its field blocks' records and the
/// blocks no example has ([KindEntries]); for an aggregated feed, `source_values` too (the source type field's values
/// its records had). The fields are told in blocks of identical presence ([FieldBlocks]); a record with a field its
/// kind didn't have in an earlier survey ([#seed]) is something new, as a new kind is.
///
/// For a build with a scope over an aggregated feed's source types ([SourceTypeScope]), only the scope's records
/// make shapes: the others are passed over, told to the observer (the source type profiles count them) and nothing
/// more.
public final class Shapes {

    /// A shape's key for the source type field's values its records had.
    public static final String SOURCE_VALUES = "source_values";
    /// A shape's key for where its records are, a record in each of a few streams (`stream`, `part`, `record`): the
    /// streams the catalogue reads are the fewest that hold every shape.
    public static final String LOCATIONS = "locations";
    /// The most locations a shape keeps, each in another stream.
    public static final int LOCATIONS_A_SHAPE = 3;
    /// The most kinds keyed by their fields (structured records with no kind value) a survey keeps apart: past them,
    /// such records are one kind, [#OTHER_FIELD_SETS].
    public static final int MOST_FIELD_SET_KINDS = 30;
    /// The key of structured records with no kind value past [#MOST_FIELD_SET_KINDS] field sets.
    public static final String OTHER_FIELD_SETS = "fields:(other field sets)";
    /// The most kinds a survey keeps apart: past them, records of a kind not seen before are one kind,
    /// [#OTHER_KINDS].
    public static final int MOST_KINDS = 1_000;
    /// The key of records of kinds past [#MOST_KINDS].
    public static final String OTHER_KINDS = "(other kinds)";
    /// The most names of the fields new to a kind said for it.
    public static final int MOST_NEW_FIELD_NAMES = 10;

    /// A field or column that usually names the kind of event.
    public static final Pattern NAMING = ToolText.re(
            "(^|[._-])(type|event|event_?type|event_?name|event_?id|action|category|activity|operation|op|kind|"
            + "result_?type|msg_?id|message_?id|log_?type|subtype|logger|logger_?name)$", Pattern.CASE_INSENSITIVE);
    /// A field holding the message itself, whose content may name the event.
    public static final Pattern MESSAGE = ToolText.re("(^|[._-])(body|message|msg|log|text|payload)$",
            Pattern.CASE_INSENSITIVE);
    /// A merged word of a text template.
    public static final String WILD = "<*>";

    static final Pattern TOKEN_WITH_DIGIT = ToolText.re("\\S*\\d\\S*");

    // A bracketed label: a short word of letters (`[SEGTrap]`, `[required]`), no digits (a pid, a time).
    private static final String LABEL = "\\[[A-Za-z][A-Za-z_.-]{0,31}\\]";
    // A word's leading chain of one or more bracketed labels: `[SEGTrap]` of itself, `[TECHSUPPORT][SSO]` of
    // `[TECHSUPPORT][SSO][Remote`.
    private static final Pattern LEADING_LABELS = Pattern.compile("^(?:" + LABEL + ")+");
    // What a quoted string other than a text message's body is masked to.
    private static final String QUOTED_VALUE = "<s>";
    // Quoted strings, double then single quoted, the order the masks take them in.
    private static final List<Pattern> QUOTED = List.of(ToolText.re("\"([^\"]*)\""), ToolText.re("'([^']*)'"));
    // The least share of a text message's length (trimmed, quotes included) a quoted string takes to be the message's
    // body rather than a value in it: half, so the quoted part is at least as long as everything around it, as a whole
    // message quoted after a short header is, while a value quoted among a message's words (`Group(s) "VPN-Finance"`
    // in a line of a dozen words) is not.
    private static final double BODY_SHARE = 0.5;
    private static final int DEPTH = 3;
    // The most of a held text's keys of pairs its signature lists, the rest counted (`,+3`): a JSON object's keys are
    // listed whole, but a text of pairs may hold a long tail of keys, one or two a record.
    private static final int MAX_HELD_KEYS = 24;
    // The most characters of a kind value, not a qualified name, a record is signed by: longer, it reads as a message.
    private static final int SHORT_VALUE = 60;
    // A key of pairs a reading can name (HeldText#KEY).
    private static final Pattern KEY = Pattern.compile(HeldText.KEY);
    private static final List<Map.Entry<Pattern, String>> MASKS = List.of(
            Map.entry(ToolText.re("\"[^\"]*\""), QUOTED_VALUE),
            Map.entry(ToolText.re("'[^']*'"), QUOTED_VALUE),
            Map.entry(ToolText.re("\\b[\\w.+-]+@[\\w-]+\\.[\\w.]+\\b"), "<email>"),
            Map.entry(ToolText.re("\\b(?:\\d{1,3}\\.){3}\\d{1,3}(?::\\d+)?\\b"), "<ip>"),
            Map.entry(ToolText.re("\\b[0-9a-fA-F]{8}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{12}\\b"),
                    "<uuid>"),
            Map.entry(ToolText.re("\\b(?:0x)?[0-9a-fA-F]{12,}\\b"), "<hex>"));
    private static final Pattern SYSLOG_5424_PARTS = ToolText.re(
            "^<\\d+>1 \\S+ \\S+ (\\S+) \\S+ \\S+ (?:" + SyslogHeaders.STRUCTURED_DATA + ") ?(.*)$");
    private static final Pattern SYSLOG_3164_PARTS = ToolText.re(
            "^(?:<\\d+>)?\\w{3} [ \\d]\\d \\d{2}:\\d{2}:\\d{2} \\S+ ([^:\\[\\s]+)(?:\\[\\d+\\])?: ?(.*)$");
    private static final List<String> CEF_FIELDS = List.of("version", "vendor", "product", "device_version",
            "signature_id", "name", "severity");

    private final Map<String, Map<String, Object>> shapes = new LinkedHashMap<>();
    private final int examples;
    // Text templates by program and word count.
    private final Map<List<Object>, List<List<String>>> templates = new LinkedHashMap<>();
    // The fields that tell structured records' kinds apart, chosen once for the survey (KindFields), or null to
    // choose by name in each part as before.
    private List<String> kindFields;
    // Where the kind fields held in a record's string fields are read (KindFields#valueIn), found once.
    private final KindFields.Readings kindReadings = new KindFields.Readings();
    // The part last signed on the adding thread, and its kind fields (kindFieldsFor).
    private RecordSplitter.Chunk kindsChunk;
    private List<String> kindsOfChunk;
    // The fields taken by their names as kind fields (no kind field chosen) whose values turned out each a record's
    // own (KindFields#valuesPerRecord): no longer signed by. Read by the survey's workers as they sign records.
    private final Set<String> notKinds = ConcurrentHashMap.newKeySet();
    // The values of each field taken by its name as a kind field, as the records were added (on the adding thread).
    private final Map<String, NamedValues> namedValues = new HashMap<>();
    // Told of every record added (the source type profiles), or null.
    private RecordObserver observer;
    // The records that make shapes (a build's scope), or null for every one.
    private Predicate<Map<String, Object>> scope;
    // The source type field's value of a record, kept with its shape, or null.
    private Function<Map<String, Object>, String> sourceValue;
    // The records the scope passed over.
    private long passedOver;
    // The fields of each part laid over its records (a source type field read from a part's meta), or null.
    private BiFunction<Long, Integer, Map<String, Object>> partFields;
    // The part being read, and its fields.
    private long atStream = -1;
    private int atPart = -1;
    private Map<String, Object> atFields = Map.of();
    // The records that may list word:value items (UnreadItems#mayListItems) kept by signature, and keepListing's
    // limits (each 0 to keep none), with how many are kept in all and past each shape's first.
    private final Map<String, List<String>> listing = new HashMap<>();
    private int listingEach;
    private int listingMore;
    private int listingMost;
    private int listingKept;
    private int listingMoreKept;
    // The record fields that are one name once white space is normalised, by that name: each spelling, as read, in
    // the order first seen (FieldNames#clashesOf), from the records in scope.
    private final Map<String, Set<String>> nameClashes = new LinkedHashMap<>();
    // The fields of the records added, in blocks of identical presence (seeded from an earlier survey's).
    private FieldBlocks fieldBlocks = new FieldBlocks();
    // The blocks split by the records added, as new block to the block it split from, in the order made.
    private final Map<Integer, Integer> splitsMade = new LinkedHashMap<>();
    // True once an earlier survey's fields are known (seed): only then is a field new to a known kind told.
    private boolean fieldsTracked;
    // The blocks each kind known from an earlier survey had.
    private final Map<String, Set<Integer>> knownBlocks = new HashMap<>();
    // The fields new to each kind known from an earlier survey (at most MOST_NEW_FIELD_NAMES named), and how many.
    private final Map<String, Set<String>> newFieldNames = new LinkedHashMap<>();
    private final Map<String, Integer> newFieldCounts = new LinkedHashMap<>();

    /// Shapes with none known, keeping two examples each.
    public Shapes() {
        this(List.of(), 2);
    }

    /// @param known    Signatures from an earlier survey, recognised as known.
    /// @param examples The most examples kept a shape.
    public Shapes(final List<String> known, final int examples) {
        this.examples = examples;
        for (final String signature : known == null
                ? List.<String>of()
                : known) {
            addShape(signature, true);
            if (signature.startsWith("text:")) {
                final String rest = signature.substring(5);
                final int bar = rest.indexOf('|');
                final String program = bar < 0
                        ? rest
                        : rest.substring(0, bar);
                final String template = bar < 0
                        ? ""
                        : rest.substring(bar + 1);
                final List<String> tokens = new ArrayList<>(ToolText.split(template, " "));
                templates.computeIfAbsent(List.of(program, tokens.size()), k -> new ArrayList<>()).add(tokens);
            }
        }
    }

    /// Signs structured records by these fields' values from now on, in every part, rather than by the fields each
    /// part's names or values suggest (otherwise a CSV mail log's kind columns can be chosen afresh in each part, its
    /// kinds shifting from part to part, and the survey never covers).
    ///
    /// @param fields The kind fields ([KindFields]): empty or [KindFields#ONE_KIND] for one kind; null to choose
    ///               in each part.
    public void useKindFields(final List<String> fields) {
        this.kindsChunk = null;
        this.kindFields = fields == null
                ? null
                : KindFields.oneKind(fields)
                        ? List.of()
                        : List.copyOf(fields);
    }

    /// Knows an earlier survey's fields: its field blocks and the blocks of each of its kinds, so a field new to a
    /// known kind is told ([#newFields()]).
    ///
    /// @param state An earlier survey's state ([SurveyDoc]), or null for none.
    public void seed(final Map<String, Object> state) {
        if (state == null) {
            return;
        }
        fieldsTracked = true;
        fieldBlocks = FieldBlocks.of(state.get(SurveyDoc.FIELD_BLOCKS), state.get(SurveyDoc.FIELDS_UNTRACKED)
                instanceof final Number untracked
                ? untracked.longValue()
                : 0L);
        stroom.ai.impl.tools.JsonValues.mapOrEmpty(state.get("shapes")).forEach((key, kind) -> {
            if (kind instanceof final Map<?, ?> map) {
                knownBlocks.put(key, new HashSet<>(KindEntries.blocksOf(map)));
            }
        });
    }

    /// @return The fields of the records added (and of an earlier survey's, when seeded), in blocks.
    public FieldBlocks fieldBlocks() {
        return fieldBlocks;
    }

    /// @return The blocks split by the records added, as new block to the block it split from, in the order made:
    /// an earlier survey's kinds split as these did ([KindEntries#split]).
    public Map<Integer, Integer> splits() {
        return splitsMade;
    }

    /// @return True if an earlier survey's fields were known ([#seed]), so a field new to a known kind is told.
    public boolean fieldsTracked() {
        return fieldsTracked;
    }

    /// @return The fields new to each kind an earlier survey knew, by its key: at most [#MOST_NEW_FIELD_NAMES] named,
    /// then how many others (`and 12 others`).
    public Map<String, String> newFields() {
        final Map<String, String> out = new LinkedHashMap<>();
        newFieldNames.forEach((key, names) -> {
            final int others = newFieldCounts.getOrDefault(key, 0) - names.size();
            out.put(key, String.join(", ", names) + (others > 0
                    ? " and " + others + " others"
                    : ""));
        });
        return out;
    }

    /// Tells an observer of every record added from now on, wherever it was read from (a head, a window, a part read
    /// deeper): the survey's source type profiles count the same records the shapes do.
    ///
    /// @param observer The observer, or null for none.
    public void observe(final RecordObserver observer) {
        this.observer = observer;
    }

    /// Only the records this tells are in a build's scope make shapes from now on; the others are passed over (told
    /// to the observer, and counted by [#passedOver()]).
    ///
    /// @param inScope Whether a record (its fields, flattened; null for one with none) is in the scope; null for every
    ///                record.
    public void scope(final Predicate<Map<String, Object>> inScope) {
        this.scope = inScope;
    }

    /// Keeps with each shape the source type field's values its records had, so a later build can tell which source
    /// types a shape is of.
    ///
    /// @param value A record's source type field value (null when it has none); null to keep none.
    public void keepSourceValues(final Function<Map<String, Object>, String> value) {
        this.sourceValue = value;
    }

    /// Keeps, from now on, the records each shape counts that may list word:value items
    /// ([UnreadItems#mayListItems]), so a shape's rare records are looked at, not only its examples ([#listing]);
    /// never more than `most` in all, however many shapes there are (a feed has shown some 15,000), the deeper a
    /// shape's record the more room left for other shapes' first:
    ///
    /// - a shape's first, while fewer than `most` are kept in all;
    /// - its second to its `each`th, while fewer than three quarters of `most` are;
    /// - any past its `each`th, while fewer than half of `most` are, and fewer than `more` past their `each` are.
    ///
    /// So a quarter of `most` is left for shapes first seen late, each keeping one; a shape seen once `most` are kept
    /// keeps none (its examples are still looked at).
    ///
    /// @param each The records each shape keeps first.
    /// @param more The most records all shapes keep past their first `each` together.
    /// @param most The most records kept in all.
    public void keepListing(final int each, final int more, final int most) {
        this.listingEach = each;
        this.listingMore = more;
        this.listingMost = most;
    }

    /// @return How many records [#keepListing] keeps in all.
    public int listingKept() {
        return listingKept;
    }

    /// @param signature A shape's signature.
    /// @return The records it counted that may list word:value items, as [#keepListing] keeps them, in the order
    /// read.
    public List<String> listing(final String signature) {
        return listing.getOrDefault(signature, List.of());
    }

    /// Lays each part's fields over its records from now on, as the scope, the observer and the source type values
    /// read them (never as they are signed): a source type field read from a part's meta ([SourceTypeMeta]).
    ///
    /// @param fields A part's fields, by stream and part, read once a part; null for none.
    public void usePartFields(final BiFunction<Long, Integer, Map<String, Object>> fields) {
        this.partFields = fields;
        this.atStream = -1;
        this.atPart = -1;
        this.atFields = Map.of();
    }

    /// The part whose records are judged from now on ([#inScope]): set by [#add] too.
    ///
    /// @param streamId The stream.
    /// @param part     The part.
    public void at(final long streamId, final int part) {
        if (partFields == null || streamId == atStream && part == atPart) {
            return;
        }
        atStream = streamId;
        atPart = part;
        atFields = Objects.requireNonNullElse(partFields.apply(streamId, part), Map.of());
    }

    /// @param chunk A part's records.
    /// @param index A record's index.
    /// @return True if the record makes shapes: there is no scope, or it is in the scope.
    public boolean inScope(final RecordSplitter.Chunk chunk, final int index) {
        return scope == null || scope.test(view(chunk, index));
    }

    // A record's fields as the scope, the observer and the source type values read them: the part's laid over its
    // own.
    private Map<String, Object> view(final RecordSplitter.Chunk chunk, final int index) {
        return SourceTypeMeta.withPart(chunk.parsedAt(index), atFields);
    }

    /// @return The records added that the scope passed over.
    public long passedOver() {
        return passedOver;
    }

    /// @return The shapes by signature, in the order first seen: each `signature`, `known`, `count`, `examples`
    /// and `streams`.
    public Map<String, Map<String, Object>> shapes() {
        return shapes;
    }

    private Map<String, Object> addShape(final String signature, final boolean known) {
        return shapes.computeIfAbsent(signature, k -> SampleProfiler.map("signature", signature, "known", known,
                "count", 0, "examples", new ArrayList<Map<String, Object>>(), "streams", new ArrayList<Long>(),
                LOCATIONS, new ArrayList<Map<String, Object>>(), KindEntries.BLOCKS,
                new LinkedHashMap<String, Object>()));
    }

    /// The kind a record of this signature is of: its kind key for a structured record with kind values, else its
    /// fields' key (up to [#MOST_FIELD_SET_KINDS] of them, then [#OTHER_FIELD_SETS]); any other record's signature;
    /// past [#MOST_KINDS] kinds, [#OTHER_KINDS] for one not seen before.
    ///
    /// @param signature A record's signature.
    /// @return Its kind's key.
    public String kindOf(final String signature) {
        final String key;
        if (structured(signature)) {
            final String kind = KindKeys.kindKey(signature);
            if (kind != null) {
                key = kind;
            } else {
                final String fields = KindKeys.fieldsKey(signature);
                key = shapes.containsKey(fields) || fieldSetKinds() < MOST_FIELD_SET_KINDS
                        ? fields
                        : OTHER_FIELD_SETS;
            }
        } else {
            key = signature;
        }
        return shapes.containsKey(key) || shapes.size() < MOST_KINDS
                ? key
                : OTHER_KINDS;
    }

    // A structured record's signature, which may hold kind pairs.
    private static boolean structured(final String signature) {
        return signature.startsWith("fields:") || signature.startsWith("json:") || signature.startsWith("kv:");
    }

    // The kinds keyed by their fields, the overflow aside.
    private long fieldSetKinds() {
        return shapes.keySet().stream()
                .filter(key -> structured(key) && !OTHER_FIELD_SETS.equals(key))
                .count();
    }

    /// @param chunk A part's records.
    /// @param index A record's index.
    /// @return The record's signature: `row:...` for delimited records, `fields:...` for structured ones, `cef:...`
    /// for CEF, `text:<program>|<template>` for text.
    public String signature(final RecordSplitter.Chunk chunk, final int index) {
        if (chunk != kindsChunk) {
            kindsChunk = chunk;
            kindsOfChunk = kindFieldsFor(chunk);
        }
        return sign(chunk, index, false, kindsOfChunk);
    }

    // The kind fields a part's records are signed by: none (chosen by name) for a part whose records hold none of them,
    // as a part of another envelope format does (a feed's source types may write different envelopes, each signed
    // within its own format; otherwise the kind field `action` of a feed's JSON arrays, laid over its delimited lines,
    // which have no such column, signs every one of them alike).
    private List<String> kindFieldsFor(final RecordSplitter.Chunk chunk) {
        if (kindFields == null || kindFields.isEmpty()) {
            return kindFields;
        }
        for (final Map<String, Object> parsed : chunk.parsed()) {
            if (parsed != null && kindFields.stream().anyMatch(field -> parsed.containsKey(field)
                                                                       || kindValue(parsed, field) != null)) {
                return kindFields;
            }
        }
        return null;
    }

    /// What a survey's workers read of a record beside its stream, before it is added ([#add]): its signature where
    /// that is told by the record alone (any but a text template, which widens with the records before it), and what
    /// the observer reads of it ([RecordObserver#observe]) where the record's fields are its own (no part's fields laid
    /// over them). Changes nothing here, so it can be read on any thread while records are added on another (the
    /// survey's signing and profiling run off the call's own thread).
    ///
    /// @param chunk    A part's records.
    /// @param index    A record's index.
    /// @param watching The observer the records will be added with, or null for none.
    /// @return What was read of it.
    public Prepared prepare(final RecordSplitter.Chunk chunk, final int index, final RecordObserver watching) {
        return prepare(chunk, index, watching, kindFieldsFor(chunk));
    }

    /// What [#prepare(RecordSplitter.Chunk, int, RecordObserver)] reads of each of a part's records, the part's
    /// kind fields told once.
    ///
    /// @param chunk    A part's records.
    /// @param indices  The records' indices.
    /// @param watching The observer the records will be added with, or null for none.
    /// @return What was read of each, by index.
    public Map<Integer, Prepared> prepare(final RecordSplitter.Chunk chunk,
                                          final List<Integer> indices,
                                          final RecordObserver watching) {
        final List<String> kinds = kindFieldsFor(chunk);
        final Map<Integer, Prepared> out = new HashMap<>();
        for (final int index : indices) {
            out.put(index, prepare(chunk, index, watching, kinds));
        }
        return out;
    }

    private Prepared prepare(final RecordSplitter.Chunk chunk,
                             final int index,
                             final RecordObserver watching,
                             final List<String> kinds) {
        String signature;
        try {
            signature = sign(chunk, index, true, kinds);
        } catch (final TextTemplate e) {
            signature = null;
        }
        final Object observed = watching == null || partFields != null
                ? null
                : watching.observe(chunk.parsedAt(index), chunk.records().get(index));
        return new Prepared(signature, observed);
    }

    // A record's signature; stateless, a text template signed throws TextTemplate instead.
    private String sign(final RecordSplitter.Chunk chunk,
                        final int index,
                        final boolean stateless,
                        final List<String> kinds) {
        final Map<String, Object> parsed = chunk.parsedAt(index);
        if (RecordSplitter.DELIMITED.equals(chunk.format())
            || (!chunk.namingColumns().isEmpty() && parsed != null)) {
            final List<String> columns = kinds != null && parsed != null
                    ? kinds
                    : chunk.namingColumns();
            if (columns.isEmpty()) {
                return "row:all";
            }
            final List<String> values = new ArrayList<>();
            columns.forEach(c -> values.add(c + "=" + ToolText.str(parsed == null
                    ? ""
                    : parsed.containsKey(c)
                            ? parsed.get(c)
                            : Objects.requireNonNullElse(kindValue(parsed, c), ""))));
            return "row:" + String.join(", ", values);
        }
        if (parsed != null) {
            return "fields:" + fields(parsed, 0, stateless, kinds);
        }
        // A record of several lines is signed by its first: the entry, not its stack trace.
        final String record = chunk.records().get(index).split("\n", 2)[0];
        if (SampleProfiler.CEF_FORMAT.equals(chunk.format())) {
            final Map<String, String> header = cefHeader(record);
            if (header != null) {
                // The header names the kind of event: masked as text, 200 lines of 5 kinds came out as 3 shapes, one
                // per count of extension keys, the signature ids masked as numbers.
                return "cef:" + String.join("|", header.get("vendor"), header.get("product"),
                        header.get("signature_id"), header.get("name"));
            }
        }
        final String[] parts = syslogParts(record);
        if (SampleProfiler.MIXED_LINES.equals(chunk.format()) || RecordSplitter.UNKNOWN_TEXT.equals(chunk.format())) {
            // Lines of no one format: JSON after a text prefix (a time and level, a syslog header) signed by its
            // fields, as a message field's is, not masked as text, which would make every such line with as many keys
            // one shape.
            final Map<String, Object> json = prefixedJson(parts[1]);
            if (json != null) {
                return "json:" + fields(json, 0, stateless, kinds);
            }
        }
        return text(parts[0], parts[1], stateless);
    }

    // The fields of the JSON object a message ends with, after a text prefix; null when it doesn't end with one.
    private static Map<String, Object> prefixedJson(final String message) {
        final String text = ToolText.rstrip(message);
        final int start = text.indexOf('{');
        if (start < 0 || !text.endsWith("}")) {
            return null;
        }
        try {
            final Object json = ToolJson.loads(text.substring(start));
            return json instanceof Map
                    ? SampleProfiler.flatten(json)
                    : null;
        } catch (final ToolJson.JsonDecodeException e) {
            return null;
        }
    }

    // A kind field's value in a record, its own or held (KindFields#valueIn).
    private Object kindValue(final Map<String, Object> parsed, final String kind) {
        return KindFields.valueIn(parsed, kind, kindReadings);
    }

    private static String lastPart(final String key) {
        final int at = key.lastIndexOf('@');
        return at < 0
                ? key
                : key.substring(at + 1);
    }

    private String fields(final Map<String, Object> parsed,
                          final int depth,
                          final boolean stateless,
                          final List<String> kinds) {
        final List<String> keys = new ArrayList<>(parsed.keySet());
        keys.sort(ToolText::compare);
        final List<String> naming = new ArrayList<>();
        // A field taken by its name whose value is a record's own (an id, a time) names no kind: left out, though
        // its message is read as if it were there (as a shape signed by it before is merged: withoutPairs).
        boolean ownLeftOut = false;
        for (final String key : keys) {
            final Object value = parsed.get(key);
            final boolean chosen = depth == 0 && kinds != null;
            final boolean kindField = chosen
                    ? kinds.contains(key)
                    : ToolText.search(NAMING, lastPart(key));
            if (kindField && namingValue(value)) {
                if (!chosen && (depth == 0 && notKinds.contains(key) || KindFields.ownValue(ToolText.str(value)))) {
                    ownLeftOut = true;
                } else {
                    naming.add(key + "=" + ToolText.str(value));
                }
            }
        }
        if (depth == 0 && kinds != null) {
            // A kind field inside the structured data a string field holds (`event.logger_name` with `event` a JSON
            // string): read there, as KindFields considers held names.
            for (final String kind : kinds) {
                if (!parsed.containsKey(kind) && kindValue(parsed, kind) instanceof final String value
                    && signsBy(value)) {
                    naming.add(kind + "=" + value);
                }
            }
        }
        naming.sort(ToolText::compare);
        String signature = String.join(",", keys) + (naming.isEmpty()
                ? ""
                : " | " + String.join(", ", naming));
        String message = null;
        for (final String key : keys) {
            if (ToolText.search(MESSAGE, lastPart(key)) && parsed.get(key) instanceof final String text
                && !ToolText.isBlank(text)) {
                message = key;
                break;
            }
        }
        boolean drain = naming.isEmpty() && !ownLeftOut;
        if (message == null) {
            // Free text under another name: e.g. Secret Server's audit detail in a Windows event's Data, every record
            // alike but for the kind of event inside it. Read for naming pairs only.
            for (final String key : keys) {
                if (freeText(parsed.get(key))
                    && (message == null || ToolText.len((String) parsed.get(key))
                                           > ToolText.len((String) parsed.get(message)))) {
                    message = key;
                }
            }
            drain = false;
        }
        if (message != null && depth < DEPTH) {
            final String inner = inner((String) parsed.get(message), depth + 1, drain, stateless, kinds);
            if (inner != null) {
                signature += " > " + message + ": " + inner;
            }
        }
        return signature;
    }

    // A value a record is signed by, as a kind field's: a scalar [#signsBy].
    private static boolean namingValue(final Object value) {
        return (value instanceof String || value instanceof Long || value instanceof Integer
                || value instanceof BigInteger || value instanceof Boolean)
               && signsBy(ToolText.str(value));
    }

    // A kind value short enough to sign a record by: at most SHORT_VALUE characters, or a qualified name up to
    // KindFields' limit (KindFields#qualifiedName), as KindFields takes it for a kind (otherwise a logger's Java class
    // past 60 characters is left out of the signature, and two loggers writing alike messages become one shape).
    private static boolean signsBy(final String value) {
        return ToolText.len(value) <= SHORT_VALUE || KindFields.qualifiedName(value);
    }

    // A value that reads as a sentence or message rather than a code or name.
    private static boolean freeText(final Object value) {
        return value instanceof final String text && ToolText.len(text) >= 40 && ToolText.count(text, " ") >= 5;
    }

    // The shape of a message field's content: JSON in it, naming key=value pairs, or (only when nothing else
    // names the event) its masked text.
    private String inner(final String value,
                         final int depth,
                         final boolean drain,
                         final boolean stateless,
                         final List<String> kinds) {
        final String text = ToolText.strip(value.replace("﻿", ""));
        final String decoded = SampleProfiler.decodedString(text);
        if (decoded != null) {
            // JSON encoded twice: a JSON string holding the JSON text.
            return inner(decoded, depth, drain, stateless, kinds);
        }
        final int start = text.indexOf('{');
        if (start >= 0) {
            Object json = null;
            try {
                json = ToolJson.loads(text.substring(start));
            } catch (final ToolJson.JsonDecodeException e) {
                // Not JSON.
            }
            if (json instanceof Map) {
                return "json:" + fields(SampleProfiler.flatten(json), depth, stateless, kinds);
            }
        }
        // Read by the one pair reader the draft and the checks read pairs by, from a syslog line's message, never its
        // header (whose `app: ` reads as a pair: HeldText#pairsText).
        final PairScanner.Scan scan = PairScanner.scan(HeldText.pairsText(text));
        final Set<String> pairs = new TreeSet<>(ToolText::compare);
        final Set<String> keys = new TreeSet<>(ToolText::compare);
        for (final PairScanner.Pair pair : scan.pairs()) {
            if (pair.strong() && pair.nested() == null && KEY.matcher(pair.key()).matches()) {
                keys.add(pair.key());
            }
            if (ToolText.search(NAMING, pair.key()) && !ToolText.isBlank(pair.value())
                && signsBy(pair.value())) {
                pairs.add(pair.key() + "=" + ToolText.strip(pair.value()));
            }
        }
        // A text of pairs is signed by its keys, as a held JSON object is by its own (otherwise a held text's kinds
        // show only by keys named like kind fields), then by the values of those named so; a text with fewer pairs by
        // those values alone. Where nothing names the event (no naming pair, nothing before it), its masked text signs
        // it: its words before the pairs (`AUTH ok`, `AUTH fail`) may be all that tells two kinds with the same keys
        // apart.
        if (keys.size() >= HeldText.MIN_PAIRS && (!drain || !pairs.isEmpty())) {
            return "kv:" + String.join(",", keys.stream().limit(MAX_HELD_KEYS).toList()) + (keys.size() > MAX_HELD_KEYS
                    ? ",+" + (keys.size() - MAX_HELD_KEYS)
                    : "") + (pairs.isEmpty()
                    ? ""
                    : " | " + String.join(", ", pairs));
        }
        if (!pairs.isEmpty()) {
            return "kv:" + String.join(", ", pairs);
        }
        if (!drain) {
            return null;
        }
        final String[] parts = heldParts(text);
        return text(parts[0], parts[1], stateless);
    }

    private String text(final String program, final String message, final boolean stateless) {
        if (stateless) {
            throw TextTemplate.INSTANCE;
        }
        final List<String> tokens = mask(unquoteBody(message));
        final List<List<String>> bucket = templates.computeIfAbsent(List.of(program, tokens.size()),
                k -> new ArrayList<>());
        for (final List<String> template : bucket) {
            int same = 0;
            for (int i = 0; i < Math.min(template.size(), tokens.size()); i++) {
                if (template.get(i).equals(tokens.get(i))) {
                    same++;
                }
            }
            if (!tokens.isEmpty() && same / (double) tokens.size() >= 0.6
                && template.getFirst().equals(tokens.getFirst()) && !labelsDiffer(template, tokens)) {
                final List<String> merged = new ArrayList<>();
                for (int i = 0; i < Math.min(template.size(), tokens.size()); i++) {
                    merged.add(template.get(i).equals(tokens.get(i))
                            ? template.get(i)
                            : WILD);
                }
                final String old = "text:" + program + "|" + String.join(" ", template);
                final String renamed = "text:" + program + "|" + String.join(" ", merged);
                if (!renamed.equals(old)) {
                    rename(old, renamed);
                }
                template.clear();
                template.addAll(merged);
                return renamed;
            }
        }
        bucket.add(new ArrayList<>(tokens));
        return "text:" + program + "|" + String.join(" ", tokens);
    }

    // Whether two templates differ in a bracketed label (`[SEGTrap]` and `[SEGDeliver]`): a word a log puts in brackets
    // to say what a line is, so lines differing in one are different shapes, never merged into one with the label a
    // wildcard (otherwise a mail gateway's [SEGTrap], [SEGDeliver] and [SEGQuarantine] lines, 89% of its records, are
    // surveyed as one shape). A word that starts with a chain of labels differs by its chain the same way: a body
    // `[TECHSUPPORT][SSO][Remote ip = ...]` is another shape than `[TECHSUPPORT][LOGIN][Remote ip = ...]`, though the
    // chain and what follows it are one word. Words without a leading label are compared by the merge as before.
    private static boolean labelsDiffer(final List<String> template, final List<String> tokens) {
        for (int i = 0; i < Math.min(template.size(), tokens.size()); i++) {
            final String labels = leadingLabels(template.get(i));
            final String otherLabels = leadingLabels(tokens.get(i));
            if (!labels.isEmpty() && !otherLabels.isEmpty() && !labels.equals(otherLabels)) {
                return true;
            }
        }
        return false;
    }

    // A word's leading chain of bracketed labels, or "" when it starts with none.
    private static String leadingLabels(final String token) {
        final Matcher m = LEADING_LABELS.matcher(token);
        return m.find()
                ? m.group()
                : "";
    }

    // A text message with its body unquoted. A quoted string taking at least BODY_SHARE of the message is its body,
    // and its words sign the record as an unquoted message's do, rather than one `<s>` for every body (otherwise every
    // record of a device that quotes its whole message after a header is surveyed as one kind). Other quoted strings
    // are values, masked as mask() masks them, as is a blank quoted string. Double quoted strings are taken first, then
    // single quoted ones in what is left, as the masks take them.
    private static String unquoteBody(final String message) {
        String text = message;
        for (final Pattern quoted : QUOTED) {
            final int length = text.trim().length();
            final Matcher m = quoted.matcher(text);
            final StringBuilder unquoted = new StringBuilder();
            while (m.find()) {
                final boolean body = !ToolText.isBlank(m.group(1)) && m.group().length() >= BODY_SHARE * length;
                m.appendReplacement(unquoted, Matcher.quoteReplacement(body
                        ? m.group(1)
                        : QUOTED_VALUE));
            }
            m.appendTail(unquoted);
            text = unquoted.toString();
        }
        return text;
    }

    // A text template widened: rename the shapes that end in it (a message inside a record ends its signature),
    // merging into a shape that already has the new name.
    private void rename(final String old, final String renamed) {
        for (final String key : new ArrayList<>(shapes.keySet())) {
            if (!key.endsWith(old)) {
                continue;
            }
            moveShape(key, key.substring(0, key.length() - old.length()) + renamed);
        }
    }

    // A shape given another signature, merged into a shape that already has it: counts add up, streams, source type
    // values, locations and the records kept that may list items are joined, and examples are kept up to the most.
    @SuppressWarnings("unchecked")
    private void moveShape(final String key, final String name) {
        final Map<String, Object> shape = shapes.remove(key);
        final Map<String, Object> into = shapes.get(name);
        final Set<Integer> known = knownBlocks.remove(key);
        if (known != null) {
            knownBlocks.computeIfAbsent(name, k -> new HashSet<>()).addAll(known);
        }
        final List<String> listed = listing.remove(key);
        if (listed != null) {
            listing.computeIfAbsent(name, k -> new ArrayList<>()).addAll(listed);
        }
        if (into == null) {
            final Map<String, Object> moved = new LinkedHashMap<>(shape);
            moved.put("signature", name);
            shapes.put(name, moved);
            return;
        }
        into.put("count", (int) into.get("count") + (int) shape.get("count"));
        into.put("known", (boolean) into.get("known") || (boolean) shape.get("known"));
        final List<Long> streams = (List<Long>) into.get("streams");
        final List<Map<String, Object>> locations = (List<Map<String, Object>>) into.get(LOCATIONS);
        for (final Map<String, Object> location : (List<Map<String, Object>>) shape.getOrDefault(LOCATIONS,
                List.of())) {
            if (locations.size() < LOCATIONS_A_SHAPE && !streams.contains((Long) location.get("stream"))) {
                locations.add(location);
            }
        }
        for (final Long stream : (List<Long>) shape.get("streams")) {
            if (!streams.contains(stream)) {
                streams.add(stream);
            }
        }
        for (final String value : (List<String>) shape.getOrDefault(SOURCE_VALUES, List.of())) {
            into.put(SOURCE_VALUES, SourceTypeScope.withValue((List<String>) into.get(SOURCE_VALUES), value));
        }
        KindEntries.addCounts(into, shape);
        final List<Map<String, Object>> kept = (List<Map<String, Object>>) into.get("examples");
        for (final Map<String, Object> example : (List<Map<String, Object>>) shape.get("examples")) {
            final String text = exampleKey(example.get("text"));
            if (kept.stream().noneMatch(e -> text.equals(exampleKey(e.get("text"))))) {
                KindEntries.offer(into, example, examples);
            }
        }
        KindEntries.addUncovered(into, shape);
    }

    // Counts the values of the fields a structured record is signed by for their names (no kind field chosen for its
    // part), its own fields only: a field whose values turn out each a record's own (KindFields#valuesPerRecord) is
    // no kind field from then on, and the shapes signed by it so far are merged. Returns true if one turned out so.
    private boolean countNamed(final RecordSplitter.Chunk chunk, final int index) {
        final Map<String, Object> parsed = chunk.parsedAt(index);
        if (kindsOfChunk != null || parsed == null || RecordSplitter.DELIMITED.equals(chunk.format())
            || !chunk.namingColumns().isEmpty()) {
            return false;
        }
        final Set<String> found = new TreeSet<>();
        parsed.forEach((key, value) -> {
            if (!notKinds.contains(key) && ToolText.search(NAMING, lastPart(key)) && namingValue(value)
                && !KindFields.ownValue(ToolText.str(value))) {
                final NamedValues values = namedValues.computeIfAbsent(key, k -> new NamedValues());
                values.add(ToolText.str(value));
                if (KindFields.valuesPerRecord(values.records, values.distinct.size())) {
                    found.add(key);
                }
            }
        });
        if (found.isEmpty()) {
            return false;
        }
        notKinds.addAll(found);
        found.forEach(namedValues::remove);
        for (final String key : new ArrayList<>(shapes.keySet())) {
            final String without = kindWithout(key, shapes.get(key), found, fieldBlocks);
            if (!without.equals(key)) {
                moveShape(key, without);
            }
        }
        return true;
    }

    /// Takes these fields as no kind fields from now on, as an earlier survey found them ([#notKinds()]): a record is
    /// signed by none of their values where it is signed by the names of its fields.
    ///
    /// @param fields Fields, as the records spell them (null for none).
    public void notKinds(final Collection<String> fields) {
        if (fields != null) {
            notKinds.addAll(fields);
        }
    }

    /// @return The fields named like kind fields whose values turned out each a record's own (an id, a counter), so
    /// records are no longer signed by them, sorted.
    public List<String> notKinds() {
        return List.copyOf(new TreeSet<>(notKinds));
    }

    /// A structured record's signature without these fields' naming pairs (`fields:a,b | a=x, b=y` to
    /// `fields:a,b | a=x`): the shape such a record would have had were the fields never signed by. Others (rows,
    /// text, CEF) are as they are.
    ///
    /// @param signature A shape's signature.
    /// @param fields    The fields whose pairs are taken out.
    /// @return The signature without them; itself where it holds none.
    public static String withoutPairs(final String signature, final Set<String> fields) {
        if (fields.isEmpty() || !(signature.startsWith("fields:") || signature.startsWith("json:"))) {
            return signature;
        }
        final int bar = signature.indexOf(" | ");
        final int content = signature.indexOf(" > ");
        if (bar < 0 || content >= 0 && bar > content) {
            // No naming pairs of its own: a bar after a message field's content is the content's.
            return signature;
        }
        final String rest = signature.substring(bar + 3);
        final int message = rest.indexOf(" > ");
        final String naming = message < 0
                ? rest
                : rest.substring(0, message);
        final List<String> kept = new ArrayList<>();
        boolean removed = false;
        for (final String pair : naming.split(", ")) {
            final int eq = pair.indexOf('=');
            if (eq > 0 && fields.contains(pair.substring(0, eq))) {
                removed = true;
            } else {
                kept.add(pair);
            }
        }
        if (!removed) {
            return signature;
        }
        return signature.substring(0, bar) + (kept.isEmpty()
                ? ""
                : " | " + String.join(", ", kept)) + (message < 0
                ? ""
                : rest.substring(message));
    }

    /// A kind's key without these fields' pairs, as a kind of records never signed by them would be keyed: a kind key
    /// with the others' pairs (`Operation=Send, MessageId=7` to `Operation=Send`); one with none left keyed by the
    /// fields every one of its records has ([KindKeys#fieldsKey]); any other key as [#withoutPairs] takes it.
    ///
    /// @param key    A kind's key.
    /// @param kind   The kind (its field blocks' records), or null.
    /// @param fields The fields whose pairs are taken out.
    /// @param blocks The survey's field blocks.
    /// @return The key without them; itself where it holds none.
    public static String kindWithout(final String key,
                                     final Map<String, Object> kind,
                                     final Set<String> fields,
                                     final FieldBlocks blocks) {
        final List<String> pairs = KindKeys.pairs(key);
        if (pairs.isEmpty()) {
            return withoutPairs(key, fields);
        }
        final List<String> kept = pairs.stream()
                .filter(pair -> !fields.contains(pair.substring(0, pair.indexOf('='))))
                .toList();
        if (kept.size() == pairs.size()) {
            return key;
        }
        if (!kept.isEmpty()) {
            return String.join(", ", kept);
        }
        final List<String> always = kind == null
                ? List.of()
                : new ArrayList<>(blocks.fieldsOf(KindEntries.always(kind)));
        always.sort(ToolText::compare);
        return KindKeys.fieldsKey("fields:" + String.join(",", always));
    }

    /// Counts a record. Examples keep where the record is (stream, part, record index), so it can be stepped in
    /// place.
    ///
    /// @param chunk    A part's records.
    /// @param index    The record's index.
    /// @param streamId The stream it is in.
    /// @param part     The part it is in.
    /// @return True if it started a shape not seen before (known ones included).
    public boolean add(final RecordSplitter.Chunk chunk, final int index, final long streamId, final int part) {
        return add(chunk, index, streamId, part, 0);
    }

    /// As [#add(RecordSplitter.Chunk, int, long, int)], for records read from further into the part than its
    /// start: a window of it ([stroom.ai.impl.tools.streams.StreamReader#readWindows]).
    ///
    /// @param chunk       Records read from a part.
    /// @param index       The record's index among them.
    /// @param streamId    The stream it is in.
    /// @param part        The part it is in.
    /// @param firstRecord The index, in the part, of the chunk's first record.
    /// @return True if it started a shape not seen before (known ones included).
    public boolean add(final RecordSplitter.Chunk chunk,
                       final int index,
                       final long streamId,
                       final int part,
                       final long firstRecord) {
        return add(chunk, index, streamId, part, firstRecord, null);
    }

    /// As [#add(RecordSplitter.Chunk, int, long, int, long)], with what was read of the record beforehand
    /// ([#prepare]), the same as would be read of it now.
    ///
    /// @param chunk       Records read from a part.
    /// @param index       The record's index among them.
    /// @param streamId    The stream it is in.
    /// @param part        The part it is in.
    /// @param firstRecord The index, in the part, of the chunk's first record.
    /// @param prepared    What was read of it beforehand, or null for nothing.
    /// @return True if it started a shape not seen before (known ones included).
    @SuppressWarnings("unchecked")
    public boolean add(final RecordSplitter.Chunk chunk,
                       final int index,
                       final long streamId,
                       final int part,
                       final long firstRecord,
                       final Prepared prepared) {
        at(streamId, part);
        // What the observer read beforehand stands only for a record's own fields, with none of a part's laid over.
        final Object observed = prepared == null || !atFields.isEmpty()
                ? null
                : prepared.observed();
        if (!inScope(chunk, index)) {
            // Outside the build's scope: counted by source type, never signed (a text template signed would widen
            // the scope's templates).
            passedOver++;
            if (observer != null) {
                observer.added(view(chunk, index), chunk.records().get(index), chunk.format(), streamId, part,
                        firstRecord + index, observed);
            }
            return false;
        }
        if (chunk != kindsChunk) {
            kindsChunk = chunk;
            kindsOfChunk = kindFieldsFor(chunk);
        }
        // Signed beforehand on another thread, perhaps by a field found since to be no kind field.
        final String signed = withoutPairs(prepared != null && prepared.signature() != null
                ? prepared.signature()
                : signature(chunk, index), notKinds);
        final String signature = kindOf(countNamed(chunk, index)
                ? withoutPairs(signed, notKinds)
                : signed);
        final boolean isNew = !shapes.containsKey(signature);
        final Map<String, Object> shape = addShape(signature, false);
        shape.put("count", (int) shape.get("count") + 1);
        final Set<Integer> blocks = placeFields(chunk.parsedAt(index));
        KindEntries.count(shape, blocks);
        final boolean newField = !isNew && newToKnownKind(signature, blocks);
        final List<Long> streams = (List<Long>) shape.get("streams");
        if (!streams.contains(streamId)) {
            streams.add(streamId);
            final List<Map<String, Object>> locations = (List<Map<String, Object>>) shape.get(LOCATIONS);
            if (locations.size() < LOCATIONS_A_SHAPE) {
                locations.add(SampleProfiler.map("stream", streamId, "part", part, "record",
                        recordNumber(firstRecord + index)));
            }
        }
        noteNameClashes(chunk, index);
        final String text = chunk.records().get(index);
        final List<Map<String, Object>> kept = (List<Map<String, Object>>) shape.get("examples");
        final String key = exampleKey(text);
        if (kept.stream().noneMatch(e -> key.equals(exampleKey(e.get("text"))))) {
            // Examples chosen to cover the kind's fields between them.
            KindEntries.offer(shape, SampleProfiler.map("text", text, "location",
                    SampleProfiler.map("stream", streamId, "part", part, "record", recordNumber(firstRecord + index)),
                    KindEntries.BLOCKS, new ArrayList<>(blocks)), examples);
        }
        keepListing(signature, text);
        if (sourceValue != null) {
            final String value = sourceValue.apply(view(chunk, index));
            if (value != null) {
                shape.put(SOURCE_VALUES, SourceTypeScope.withValue((List<String>) shape.get(SOURCE_VALUES), value));
            }
        }
        if (observer != null) {
            observer.added(view(chunk, index), text, chunk.format(), streamId, part, firstRecord + index, observed);
        }
        return isNew || newField;
    }

    // Places a record's fields in blocks, the kinds' blocks split as the blocks did; none for a record of no fields.
    private Set<Integer> placeFields(final Map<String, Object> parsed) {
        if (parsed == null || parsed.isEmpty()) {
            return Set.of();
        }
        final FieldBlocks.Placed placed = fieldBlocks.place(parsed.keySet());
        if (!placed.splits().isEmpty()) {
            splitsMade.putAll(placed.splits());
            shapes.values().forEach(kind -> KindEntries.split(kind, placed.splits()));
            knownBlocks.values().forEach(known -> placed.splits().forEach((made, from) -> {
                if (known.contains(from)) {
                    known.add(made);
                }
            }));
        }
        return placed.blocks();
    }

    // True if a record of a kind an earlier survey knew has a field the kind didn't have then: noted by name.
    private boolean newToKnownKind(final String key, final Set<Integer> blocks) {
        final Set<Integer> known = knownBlocks.get(key);
        if (!fieldsTracked || known == null || known.containsAll(blocks)) {
            return false;
        }
        final Set<String> names = newFieldNames.computeIfAbsent(key, k -> new LinkedHashSet<>());
        int found = 0;
        for (final int block : blocks) {
            if (!known.contains(block)) {
                for (final String field : fieldBlocks.fieldsOf(block)) {
                    found++;
                    if (names.size() < MOST_NEW_FIELD_NAMES) {
                        names.add(field);
                    }
                }
                // Told once: the kind has the block now.
                known.add(block);
            }
        }
        newFieldCounts.merge(key, found, Integer::sum);
        return true;
    }

    /// @return The record fields added that are one name once white space is normalised, each with its spellings as
    /// read, the one read under the normalised name first; in the order first seen.
    public List<FieldNames.Clash> nameClashes() {
        final List<FieldNames.Clash> out = new ArrayList<>();
        nameClashes.forEach((name, spellings) -> out.add(new FieldNames.Clash(name, List.copyOf(spellings))));
        return out;
    }

    // A record's fields that are one name once white space is normalised, kept with those of the records before.
    private void noteNameClashes(final RecordSplitter.Chunk chunk, final int index) {
        final Map<String, Object> parsed = chunk.parsedAt(index);
        if (parsed == null || parsed.isEmpty()) {
            return;
        }
        final boolean json = SampleProfiler.JSON_ARRAY.equals(chunk.format())
                             || SampleProfiler.JSON_LINES.equals(chunk.format())
                             || SampleProfiler.JSON_OBJECT.equals(chunk.format());
        for (final FieldNames.Clash clash : FieldNames.clashesOf(parsed.keySet(), json)) {
            nameClashes.computeIfAbsent(clash.name(), name -> new LinkedHashSet<>()).addAll(clash.spellings());
        }
    }

    // A record kept as one that may list word:value items, where its shape keeps it (keepListing).
    private void keepListing(final String signature, final String text) {
        if (listingEach <= 0 || !UnreadItems.mayListItems(text)) {
            return;
        }
        final List<String> kept = listing.get(signature);
        final int had = kept == null
                ? 0
                : kept.size();
        final boolean keep;
        if (had == 0) {
            keep = listingKept < listingMost;
        } else if (had < listingEach) {
            keep = listingKept < listingMost * 3 / 4;
        } else {
            keep = listingKept < listingMost / 2 && listingMoreKept < listingMore;
            if (keep) {
                listingMoreKept++;
            }
        }
        if (keep) {
            listing.computeIfAbsent(signature, k -> new ArrayList<>()).add(text);
            listingKept++;
        }
    }

    /// What tells an example apart from another of the same record: a JSON record's value, written one way, so the same
    /// record as the stream holds it and as an example kept by an older survey holds it (written again with
    /// [ToolJson#dumps(Object)]: non-ASCII escaped, numbers re-spelt) are one; any other text, itself.
    ///
    /// Whether one signature is another's text template widened: the same words, each the same or a merged word
    /// ([#WILD]) where the other has a word, and at least one so. survey_feed counts records of the wider as of the
    /// kind it widened (known), not a new kind.
    ///
    /// @param wider    A signature.
    /// @param narrower Another.
    /// @return True if `wider` widens `narrower`.
    public static boolean widens(final String wider, final String narrower) {
        if (wider == null || narrower == null || wider.equals(narrower) || !wider.contains(WILD)) {
            return false;
        }
        final String[] wide = wider.split(" ", -1);
        final String[] narrow = narrower.split(" ", -1);
        if (wide.length != narrow.length) {
            return false;
        }
        for (int i = 0; i < wide.length; i++) {
            if (!wide[i].equals(narrow[i]) && !WILD.equals(wide[i])) {
                return false;
            }
        }
        return true;
    }

    /// @param text An example's text, or null.
    /// @return Its key.
    public static String exampleKey(final Object text) {
        final String said = String.valueOf(text);
        if (!said.startsWith("{")) {
            return said;
        }
        try {
            return ToolJson.dumps(ToolJson.loads(said));
        } catch (final ToolJson.JsonDecodeException e) {
            return said;
        }
    }

    // A record's index as a location gives it: a whole number, as before records were read from further in.
    private static Number recordNumber(final long index) {
        return index <= Integer.MAX_VALUE
                ? (Number) (int) index
                : (Number) index;
    }

    /// As [#add(RecordSplitter.Chunk, int, long, int)], for part 0.
    ///
    /// @param chunk    A part's records.
    /// @param index    The record's index.
    /// @param streamId The stream it is in.
    /// @return True if it started a shape not seen before (known ones included).
    public boolean add(final RecordSplitter.Chunk chunk, final int index, final long streamId) {
        return add(chunk, index, streamId, 0);
    }

    /// Masks a message's variable parts: quoted strings, e-mail and IP addresses, UUIDs, long hex numbers, and any
    /// word with a digit in it.
    ///
    /// @param message A message.
    /// @return Its words, masked.
    public static List<String> mask(final String message) {
        String masked = message;
        for (final Map.Entry<Pattern, String> entry : MASKS) {
            masked = ToolText.sub(entry.getKey(), entry.getValue(), masked);
        }
        final List<String> tokens = new ArrayList<>();
        for (final String token : ToolText.split(masked)) {
            tokens.add(ToolText.fullmatch(TOKEN_WITH_DIGIT, token) && !token.startsWith("<")
                    ? "<n>"
                    : token);
        }
        return tokens;
    }

    // (program, message) for syslog lines, of the source's own header inside any relay's or collector's; ("",
    // line) otherwise.
    private static String[] syslogParts(final String line) {
        final String own = SyslogHeaders.innermost(line);
        Matcher m = ToolText.matchAt(SYSLOG_5424_PARTS, own);
        if (m == null) {
            m = ToolText.matchAt(SYSLOG_3164_PARTS, own);
        }
        return m != null
                ? new String[]{m.group(1), m.group(2)}
                : new String[]{"", line};
    }

    // (program, message) for a message field's text: a syslog line, or what follows the host in an RFC 5424 header
    // (a shipper that read the header up to the host: app, process id, message id, structured data, message).
    private static String[] heldParts(final String text) {
        if (SyslogHeaders.isTail(text)) {
            final Matcher m = SyslogHeaders.tailOf(text);
            return new String[]{m.group(1), Objects.requireNonNullElse(m.group(5), "")};
        }
        return syslogParts(text);
    }

    /// A CEF record's header fields (after any syslog prefix), its pipes escaped as `\|` inside a field.
    ///
    /// @param line A line.
    /// @return `version`, `vendor`, `product`, `device_version`, `signature_id`, `name` and `severity`, or null when
    /// the line has no whole CEF header.
    public static Map<String, String> cefHeader(final String line) {
        final int start = line.indexOf("CEF:");
        if (start < 0) {
            return null;
        }
        final List<String> fields = new ArrayList<>();
        final StringBuilder current = new StringBuilder();
        boolean escaped = false;
        for (final char ch : line.substring(start + 4).toCharArray()) {
            if (escaped) {
                current.append(ch);
                escaped = false;
            } else if (ch == '\\') {
                escaped = true;
            } else if (ch == '|' && fields.size() < CEF_FIELDS.size()) {
                fields.add(ToolText.strip(current.toString()));
                current.setLength(0);
            } else {
                current.append(ch);
            }
        }
        if (fields.size() != CEF_FIELDS.size()) {
            return null;
        }
        final Map<String, String> header = new LinkedHashMap<>();
        for (int i = 0; i < fields.size(); i++) {
            header.put(CEF_FIELDS.get(i), fields.get(i));
        }
        return header;
    }

    /// @param counts Counts by key.
    /// @param key    A key.
    /// @return The key's share of the counts, as a percentage to one decimal place.
    public static double share(final Map<String, ? extends Number> counts, final String key) {
        final long total = counts.values().stream().mapToLong(Number::longValue).sum();
        final Number count = counts.get(key);
        return total == 0
                ? 0.0
                : ToolText.round(100.0 * (count == null
                        ? 0
                        : count.longValue()) / total, 1);
    }


    // --------------------------------------------------------------------------------


    /// Told of each record the shapes count.
    @FunctionalInterface
    public interface RecordObserver {

        /// @param parsed   The record's fields (flattened), or null for a record with none (text).
        /// @param text     The record's text.
        /// @param format   The format of the part it was read from.
        /// @param streamId The stream it is in.
        /// @param part     The part it is in.
        /// @param record   Its index in the part.
        /// @param observed What [#observe] read of it beforehand, or null for nothing.
        void added(Map<String, Object> parsed,
                   String text,
                   String format,
                   long streamId,
                   int part,
                   long record,
                   Object observed);

        /// What the observer reads of a record before it is added, on any thread: nothing by default.
        ///
        /// @param parsed The record's own fields (flattened), or null for a record with none.
        /// @param text   The record's text.
        /// @return What it read, or null for nothing.
        default Object observe(final Map<String, Object> parsed, final String text) {
            return null;
        }
    }

    /// What was read of a record before it is added ([#prepare]).
    ///
    /// @param signature Its signature where the record alone tells it, else null.
    /// @param observed  What the observer read of it, or null.
    public record Prepared(String signature, Object observed) {

    }

    // A text template would be signed: not told by the record alone.
    private static final class TextTemplate extends RuntimeException {

        private static final TextTemplate INSTANCE = new TextTemplate();

        private TextTemplate() {
            super(null, null, false, false);
        }
    }

    // The values a field taken by its name held, and in how many records.
    private static final class NamedValues {

        // The most different values counted: a field past it is long found to be no kind field.
        private static final int MOST = 10_000;

        private final Set<String> distinct = new HashSet<>();
        private long records;

        private void add(final String value) {
            records++;
            if (distinct.size() < MOST) {
                distinct.add(value);
            }
        }
    }
}

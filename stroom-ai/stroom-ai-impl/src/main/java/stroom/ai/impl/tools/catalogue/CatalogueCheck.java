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

package stroom.ai.impl.tools.catalogue;

import stroom.ai.impl.tools.JsonValues;
import stroom.ai.impl.tools.ToolName;
import stroom.ai.impl.tools.ToolText;
import stroom.ai.impl.tools.catalogue.CatalogueCheckResult.ByField;
import stroom.ai.impl.tools.catalogue.CatalogueCheckResult.Count;
import stroom.ai.impl.tools.catalogue.CatalogueCheckResult.Overlap;
import stroom.ai.impl.tools.catalogue.CatalogueCheckResult.Several;
import stroom.ai.impl.tools.catalogue.CatalogueCheckResult.Shape;
import stroom.ai.impl.tools.catalogue.CatalogueCheckResult.ShapeCount;
import stroom.ai.impl.tools.catalogue.CatalogueCheckResult.TellingField;
import stroom.ai.impl.tools.catalogue.CatalogueCheckResult.Uncatalogued;
import stroom.ai.impl.tools.catalogue.CatalogueCheckResult.Unparsed;
import stroom.ai.impl.tools.catalogue.CatalogueValidation.Problem;
import stroom.ai.impl.tools.draft.CutSourceTypes;
import stroom.ai.impl.tools.draft.LocalCheck;
import stroom.ai.impl.tools.draft.SourceNotes;
import stroom.ai.impl.tools.generation.Condition;
import stroom.ai.impl.tools.generation.Extraction;
import stroom.ai.impl.tools.generation.KeyValuePairs;
import stroom.ai.impl.tools.generation.MappingFacts;
import stroom.ai.impl.tools.generation.PairMap;
import stroom.ai.impl.tools.generation.Pairs;
import stroom.ai.impl.tools.generation.XPathText;
import stroom.ai.impl.tools.query.FieldMatches;
import stroom.ai.impl.tools.sample.JsonFieldNames;
import stroom.ai.impl.tools.sample.KindFields;
import stroom.ai.impl.tools.sample.NameValueLists;
import stroom.ai.impl.tools.sample.NameValueLists.NameValueList;
import stroom.ai.impl.tools.sample.RecordSplitter;
import stroom.ai.impl.tools.sample.SampleProfiler;
import stroom.ai.impl.tools.sample.Shapes;
import stroom.ai.impl.tools.validation.EventSchema;
import stroom.ai.impl.workspace.ToolDeadline;
import stroom.util.shared.NullSafe;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.BitSet;
import java.util.Collection;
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
import java.util.Optional;
import java.util.Set;
import java.util.TreeMap;
import java.util.TreeSet;
import java.util.function.Predicate;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/// The catalogue's check (`catalogue_event_types` `proposals=`): the whole catalogue against every record of the
/// scope, read as processing will read them. Pure: the records in, the check's JSON out ([CatalogueCheckResult]).
///
/// * **Counts** per event type and per way of recognising it.
/// * **Overlaps** between different event types, refused: the record, both types and the fields whose values tell
///   their other records apart ([TellingFields]). Two ways of recognising one type may overlap.
/// * **Uncatalogued records** (no event type recognises them), by kind ([KindGroups]), with examples that
///   differ most; not refused.
/// * **Unparsed**: records whose held values, read by a condition, don't parse (counted, and among the uncatalogued
///   records where no event type recognises them, as processing writes them to the catch-all).
/// * **May be**: records a condition can't be told on here (an xpath, a dictionary, a record-scope test, a field an
///   extraction gives), none failing, counted apart from those recognised and those not
///   ([stroom.ai.impl.tools.draft.Verdict]).
/// * **May be several event types**: a type whose own records split by a field of their own ([KindFields] over
///   them, its conditions' fields aside) or come in clearly different shapes; blocking for the draft's seed unless
///   it says why it is one.
/// * **Problems**: the catalogue's own ([CatalogueValidation]), and what its records show: a field no record has; a
///   regex over its time budget (timed in Saxon's engine, as processing runs it); a regex or `contains` over values
///   longer than [#LONG_VALUE] where `starts_with` or `contains` recognises the same records; an event type
///   recognised by every record of a line format that shares it;
///   an `equals` or `one_of` naming a value that differs from at least [#UNIQUE_WRITTEN_VALUES] of the field's
///   values only in a part that varies (an id, a number, an address, a quoted string: [Shapes#mask]), with
///   `starts_with` or a `matches` with a named group suggested; a description naming the event type's record count
///   or the scope's (a note about the build, written into every event's Description).
/// * **Worth a look, never refused** (the user's choice for long values decides):
///   a condition processing's string cut decides otherwise than read whole on a sampled record, read inside a held
///   field it leaves unreadable or on a value it shortens; and one that can read past the cut ([#readsPastCut]) on
///   a field that may hold values past it, though no sampled record goes otherwise.
/// * **Order**: the catalogue's ([CatalogueOrder]).
///
/// Each tested field is read once a record and each condition tested once a distinct value ([RecordIndex]), so
/// hundreds of event types over thousands of records take a time near the records' reading.
public final class CatalogueCheck {

    /// A value longer than this is long: a regex over it reads it all (processing's JSONParser cuts strings here by
    /// default).
    public static final int LONG_VALUE = LocalCheck.JSON_PARSER_CUT;

    /// The fewest of a field's values written alike, differing only in a part that varies, for a value of them named
    /// by an `equals` or `one_of` to be refused ([#uniqueValues]): two may be two event types' own messages.
    static final int UNIQUE_WRITTEN_VALUES = 3;

    // What a reason an event type is named otherwise says after where its records are written (namedOtherwise).
    private static final String ACCEPT_OR_TYPE = ": accept, or type '";
    // What Update's After holds, said where an event type named Update is written as another action element.
    private static final String UPDATE = "Update";
    private static final String UPDATE_AFTER = " (Update's After holds the object as it is after the change, so a "
                                               + "record naming the changed object fills it, with no before or after "
                                               + "values needed)";
    // How such a reason starts when its TypeId names the other action element.
    private static final String NAMED = "named ";
    // The most records of an event type read for whether it may be several, and of a shape for its examples.
    private static final int SEVERAL_READ = 2_000;
    private static final int EXAMPLES_READ = 200;
    // The most examples a shape keeps.
    private static final int EXAMPLES = 5;
    // The most characters of a value an example gives.
    private static final int EXAMPLE_VALUE = 100;
    // The most overlaps given their telling fields.
    private static final int TOLD_OVERLAPS = 50;
    // Two shapes whose fields share less than this of their union are clearly different.
    private static final double DIFFERENT_SHAPES = 0.5;
    // A shape of an event type's records counts when it has at least this share of them (and two records).
    private static final double SHAPE_SHARE = 0.1;
    // The characters an XPath regex gives a meaning; escaped, each is itself.
    private static final String META = ".\\?*+{}()[]|^$";
    // A part Shapes.mask puts in place of a variable one.
    private static final Pattern MASKED_PART = ToolText.re("<(?:s|email|ip|uuid|hex|n)>");
    // A whole number in text, with or without thousands separators (214, 1,444), not part of a word or a decimal.
    private static final Pattern NUMBER = Pattern.compile("(?<![\\w.,])\\d{1,3}(?:,\\d{3})+(?![\\w,]|\\.\\d)"
                                                          + "|(?<![\\w.,])\\d+(?![\\w,]|\\.\\d)");
    // The smallest record count a description is checked for: a smaller number is as likely the event's own.
    private static final int MIN_COUNT_SAID = 10;
    private static final String ESCAPABLE = ".\\?*+{}()[]|^$-";
    // An escaped character of a regex, and a repetition with no upper bound.
    private static final Pattern ESCAPED = Pattern.compile("\\\\.");
    private static final Pattern UNBOUNDED = Pattern.compile("[*+]|\\{\\d*,\\}");
    // A value at least this share of the cut long is near it: the field may hold values past it.
    private static final double NEAR_CUT = 0.9;

    private CatalogueCheck() {
        // Static only.
    }

    /// @param catalogue The catalogue.
    /// @param sample    The scope's records, as processing reads them.
    /// @param schema    The event-logging schema the event types' meanings are checked against, or null to skip
    ///                  those checks.
    /// @return What the check found.
    public static CatalogueCheckResult check(final Catalogue catalogue,
                                             final CatalogueSample sample,
                                             final EventSchema schema) {
        return check(catalogue, sample, schema, Drafted.NONE);
    }

    /// As [#check(Catalogue, CatalogueSample, EventSchema)], knowing what the draft writes ([Drafted]): its common
    /// fields aren't counted as an event type's Data, its common user is Authenticate's where an event type names no
    /// actor, and what its own rule taking most of a type's records writes below the action element counts for the
    /// elements the schema requires, as the translation writes them all.
    ///
    /// @param catalogue The catalogue.
    /// @param sample    The scope's records, as processing reads them.
    /// @param schema    The event-logging schema, or null to skip the schema's checks.
    /// @param drafted   What the draft writes: in common, and its own rules.
    /// @return What the check found.
    public static CatalogueCheckResult check(final Catalogue catalogue,
                                             final CatalogueSample sample,
                                             final EventSchema schema,
                                             final Drafted drafted) {
        return check(catalogue, sample, schema, drafted, Set.of());
    }

    /// As [#check(Catalogue, CatalogueSample, EventSchema, Drafted)], knowing the fields whose values may be long
    /// though none sampled here is (the long values the draft's profile or the user's choice saw): a condition there
    /// that can read past the cut is worth a look ([#readsPastCut]).
    ///
    /// @param catalogue  The catalogue.
    /// @param sample     The scope's records, as processing reads them.
    /// @param schema     The event-logging schema, or null to skip the schema's checks.
    /// @param drafted    What the draft writes: in common, and its own rules.
    /// @param longFields The fields whose values were seen longer than processing's cut elsewhere.
    /// @return What the check found.
    public static CatalogueCheckResult check(final Catalogue catalogue,
                                             final CatalogueSample sample,
                                             final EventSchema schema,
                                             final Drafted drafted,
                                             final Set<String> longFields) {
        return check(catalogue, sample, schema, drafted, longFields, Set.of());
    }

    /// As [#check(Catalogue, CatalogueSample, EventSchema, Drafted, Set)], knowing the build's kind fields (the
    /// survey's): the uncatalogued records are grouped by their values, with those the catalogue's event types are
    /// recognised by ([KindGroups]).
    ///
    /// @param catalogue  The catalogue.
    /// @param sample     The scope's records, as processing reads them.
    /// @param schema     The event-logging schema, or null to skip the schema's checks.
    /// @param drafted    What the draft writes: in common, and its own rules.
    /// @param longFields The fields whose values were seen longer than processing's cut elsewhere.
    /// @param kindFields The fields the survey told the kinds of event apart by, as the records spell them; none to
    ///                   take them from the catalogue's event types alone (then by name).
    /// @return What the check found.
    public static CatalogueCheckResult check(final Catalogue catalogue,
                                             final CatalogueSample sample,
                                             final EventSchema schema,
                                             final Drafted drafted,
                                             final Set<String> longFields,
                                             final Collection<String> kindFields) {
        return new Run(catalogue, new RecordIndex(sample), schema, drafted, longFields, kindFields).result();
    }

    /// The kind fields the uncatalogued records are grouped by ([KindGroups]): those given (the survey's), then the
    /// fields the catalogue's event types test for a value (`equals`, `one_of`), but the build's source type field.
    ///
    /// @param catalogue The catalogue.
    /// @param known     The survey's kind fields.
    /// @return The fields, in that order.
    public static List<String> kindFields(final Catalogue catalogue, final Collection<String> known) {
        final String sourceTypeField = catalogue.scope().sourceTypeField();
        final Set<String> out = new LinkedHashSet<>(known);
        for (final EventType type : catalogue.eventTypes()) {
            for (final Way way : type.recognisedBy()) {
                for (final Condition condition : way.when()) {
                    if (condition.field() != null && (condition.equalTo() != null || condition.oneOf() != null)
                        && !CatalogueValidation.onSourceTypeField(sourceTypeField, condition.field())) {
                        out.add(condition.field());
                    }
                }
            }
        }
        if (sourceTypeField != null) {
            out.removeIf(field -> CatalogueValidation.onSourceTypeField(sourceTypeField, field));
        }
        return List.copyOf(out);
    }

    /// The event types given with their conditions on the build's source type field left out where they aren't
    /// needed, in a group of several source types: a way's conditions on the field are stripped when its other
    /// conditions alone recognise the same records among the scope's (the group's) records. One needed to tell event
    /// types apart (its other conditions recognising more records without it, or none left without it) is kept. So an
    /// event type of `Workload = X` and `Operation = Y`, where Operation alone identifies it, loses the first. Nothing
    /// is stripped in a group of one (such a condition is refused there) or from a type not given.
    ///
    /// @param catalogue The catalogue.
    /// @param sample    The scope's records, as processing reads them.
    /// @param typeIds   The event types to look at (those just proposed).
    /// @return The catalogue with the conditions stripped, and what was stripped, said per event type.
    public static Stripped withoutRedundantSourceTypeConditions(final Catalogue catalogue,
                                                               final CatalogueSample sample,
                                                               final Collection<String> typeIds) {
        if (catalogue.scope().sourceTypes().size() < 2 || typeIds.isEmpty()) {
            return new Stripped(catalogue, List.of());
        }
        final Run run = new Run(catalogue, new RecordIndex(sample), null, Drafted.NONE);
        final List<EventType> types = new ArrayList<>();
        final List<String> said = new ArrayList<>();
        for (final EventType type : catalogue.eventTypes()) {
            if (!typeIds.contains(type.typeId())) {
                types.add(type);
                continue;
            }
            final List<Way> ways = new ArrayList<>();
            final List<String> stripped = new ArrayList<>();
            for (final Way way : type.recognisedBy()) {
                final SourceTypeNeed need = run.sourceTypeNeed(way);
                if (need != null && need.redundant()) {
                    ways.add(need.without());
                    stripped.add(need.said());
                } else {
                    ways.add(way);
                }
            }
            if (stripped.isEmpty()) {
                types.add(type);
            } else {
                types.add(type.withRecognisedBy(ways));
                said.add(type.typeId() + ": " + String.join("; ", stripped));
            }
        }
        return said.isEmpty()
                ? new Stripped(catalogue, List.of())
                : new Stripped(catalogue.withEventTypes(types), said);
    }

    /// Whether a condition's verdict on a value can depend on what lies past processing's string cut: one that can
    /// read a value's end. A negated condition, a `contains`, and a `matches`
    /// (XPath's matches() finds the pattern anywhere) do, unless the regex is anchored at the start and reads at
    /// most a bounded length without `$`; an `equals`, `one_of`, `starts_with` or `in_dictionary` naming values
    /// shorter than the cut, and `present`, don't. Worked out from the condition's test alone.
    ///
    /// @param c   The condition.
    /// @param cut The length processing cuts strings at.
    /// @return True when its verdict can depend on what lies past the cut.
    public static boolean readsPastCut(final Condition c, final int cut) {
        if (c.not()) {
            return true;
        }
        if (c.contains() != null) {
            return true;
        }
        if (c.matches() != null) {
            return !boundedFromStart(c.matches());
        }
        if (c.equalTo() != null && c.equalTo().length() >= cut) {
            return true;
        }
        if (c.startsWith() != null && c.startsWith().length() >= cut) {
            return true;
        }
        return c.oneOf() != null && c.oneOf().stream().anyMatch(value -> value != null && value.length() >= cut);
    }

    // A regex anchored at the start that reads at most a bounded length: no repetition without a bound, no
    // back-reference, and no end anchor. Escaped characters are passed over.
    private static boolean boundedFromStart(final String regex) {
        if (!regex.startsWith("^")) {
            return false;
        }
        final String plain = ESCAPED.matcher(regex).replaceAll("x");
        return !UNBOUNDED.matcher(plain).find() && !plain.contains("$");
    }

    /// A few records of each event type given, from the scope's records as processing reads them, for the user who
    /// asks what an event type's records look like while confirming it (`catalogue_event_types` `explain=`): each
    /// record's text shortened, and the values the type's conditions test as they were read. Pure, as the check is.
    ///
    /// @param sample The scope's records, as processing reads them.
    /// @param types  The event types.
    /// @param most   The most records given an event type.
    /// @return The records of each, by TypeId (an event type without one by its place, `#0`), in the records' order.
    public static Map<String, List<Example>> examples(final CatalogueSample sample,
                                                      final List<EventType> types,
                                                      final int most) {
        final RecordIndex index = new RecordIndex(sample);
        final Run run = new Run(new Catalogue(types, null, null), index, null, Drafted.NONE);
        final Map<String, List<Example>> out = new LinkedHashMap<>();
        for (int t = 0; t < types.size(); t++) {
            final EventType type = types.get(t);
            final BitSet recognised = run.recognised(type);
            final Set<String> tested = new LinkedHashSet<>();
            type.recognisedBy().forEach(way -> way.when().forEach(c -> {
                if (c.field() != null) {
                    tested.add(c.field());
                }
            }));
            final List<Example> examples = new ArrayList<>();
            for (int n = recognised.nextSetBit(0);
                 n >= 0 && examples.size() < most;
                 n = recognised.nextSetBit(n + 1)) {
                final Map<String, String> values = new LinkedHashMap<>();
                for (final String field : tested) {
                    final String value = index.text(n, field);
                    if (value != null) {
                        values.put(field, shortened(value, EXAMPLE_VALUE));
                    }
                }
                examples.add(new Example(n, CatalogueCheckResult.excerpt(index.recordText(n), false), values));
            }
            out.put(NullSafe.isBlankString(type.typeId())
                    ? "#" + t
                    : type.typeId(), List.copyOf(examples));
        }
        return out;
    }

    /// The records each event type recognises over indexed records, as the check counts them (by any of its ways,
    /// every condition holding; every record for one with none), the catalogue's other checks aside.
    ///
    /// @param index The records, indexed.
    /// @param types The event types.
    /// @return The records each recognises, by its place in `types`.
    static List<BitSet> recognised(final RecordIndex index, final List<EventType> types) {
        final Run run = new Run(new Catalogue(types, null, null), index, null, Drafted.NONE);
        final List<BitSet> out = new ArrayList<>();
        types.forEach(type -> out.add(run.recognised(type)));
        return out;
    }

    private static String shortened(final String text, final int most) {
        return text.length() <= most
                ? text
                : text.substring(0, most) + "…";
    }

    // The literal text an anchored regex starts with (`^Request:` gives `Request:`), or null.
    static String anchoredPrefix(final String regex) {
        if (regex == null || !regex.startsWith("^") || regex.indexOf('|') >= 0) {
            return null;
        }
        final String text = literalRun(regex, 1)[0];
        return text.isEmpty()
                ? null
                : text;
    }

    // The longest literal text a regex holds wherever it matches (`Fault>` of `<\w+:Fault>`), or null.
    static String longestLiteral(final String regex) {
        if (regex == null || regex.indexOf('|') >= 0) {
            return null;
        }
        String best = "";
        int at = 0;
        while (at < regex.length()) {
            final String[] run = literalRun(regex, at);
            if (run[0].length() > best.length()) {
                best = run[0];
            }
            at = Math.max(at + 1, skipToken(regex, Integer.parseInt(run[1])));
        }
        return best.isEmpty()
                ? null
                : best;
    }

    // The literal characters from a place in a regex, and where they end: a character followed by ?, * or { is
    // optional, so not among them.
    private static String[] literalRun(final String regex, final int from) {
        final StringBuilder out = new StringBuilder();
        int at = from;
        while (at < regex.length()) {
            final char c = regex.charAt(at);
            final char literal;
            final int next;
            if (c == '\\') {
                if (at + 1 >= regex.length() || ESCAPABLE.indexOf(regex.charAt(at + 1)) < 0) {
                    break;
                }
                literal = regex.charAt(at + 1);
                next = at + 2;
            } else if (META.indexOf(c) >= 0) {
                break;
            } else {
                literal = c;
                next = at + 1;
            }
            if (next < regex.length() && "?*{".indexOf(regex.charAt(next)) >= 0) {
                break;
            }
            out.append(literal);
            at = next;
            if (at < regex.length() && regex.charAt(at) == '+') {
                break;
            }
        }
        return new String[]{out.toString(), String.valueOf(at)};
    }

    // Past the regex token at a place: a character class, a count, an escape, or one character.
    private static int skipToken(final String regex, final int at) {
        if (at >= regex.length()) {
            return at;
        }
        final char c = regex.charAt(at);
        if (c == '\\') {
            return at + 2;
        }
        final char close = c == '['
                ? ']'
                : c == '{'
                        ? '}'
                        : 0;
        if (close == 0) {
            return at + 1;
        }
        for (int i = at + 1; i < regex.length(); i++) {
            if (regex.charAt(i) == '\\') {
                i++;
            } else if (regex.charAt(i) == close) {
                return i + 1;
            }
        }
        return regex.length();
    }


    // A value as it is written, its variable parts masked (Shapes.mask), when it has both a variable part and fixed
    // text; else null: a code (all fixed text, as "Login", or all variable, as "4624") is no pattern.
    private static String writtenForm(final String value) {
        if (value == null || value.isBlank()) {
            return null;
        }
        final List<String> tokens = Shapes.mask(value);
        boolean variable = false;
        boolean fixed = false;
        for (final String token : tokens) {
            final String rest = MASKED_PART.matcher(token).replaceAll("");
            variable |= rest.length() < token.length();
            fixed |= rest.chars().anyMatch(Character::isLetter);
        }
        return variable && fixed
                ? String.join(" ", tokens)
                : null;
    }


    // --------------------------------------------------------------------------------


    // The whole numbers a text holds, separators taken out.
    private static Set<Long> numbersIn(final String text) {
        final Set<Long> out = new HashSet<>();
        final Matcher matcher = NUMBER.matcher(NullSafe.string(text));
        while (matcher.find()) {
            final String digits = matcher.group().replace(",", "");
            if (digits.length() <= 18) {
                out.add(Long.parseLong(digits));
            }
        }
        return out;
    }

    /// The event types whose TypeId's verb (the part before its first `-`) is itself the name of an action element
    /// of the schema (a child of EventDetail, or a sibling of a nested one's), but not the one its records are written
    /// as (`Move-MailToDeletedItems` written as Update). Worth a look only, never refused: a verb may be the source's
    /// word for what the element written means (an `Update-InboxRule` for a rule created).
    ///
    /// @param types  The event types.
    /// @param schema The event-logging schema the action elements are read from.
    /// @return Each such event type, with why.
    static List<Problem> verbsOtherThanWritten(final List<EventType> types, final EventSchema schema) {
        final FieldNameNotes names = new FieldNameNotes(schema);
        final List<Problem> out = new ArrayList<>();
        for (final EventType type : types) {
            if (type.drop() || NullSafe.isBlankString(type.typeId()) || NullSafe.isBlankString(type.eventDetail())) {
                continue;
            }
            final String written = ToolText.strip(type.eventDetail().strip(), "/");
            // Any word of it, not only the first: TypeIds are written object first too (Account-Create). One naming the
            // element it is written as (Process-Create as Process) is fine.
            final List<String> words = FieldMatches.words(type.typeId());
            if (ToolText.split(written, "/").stream()
                    .anyMatch(step -> words.contains(step.toLowerCase(Locale.ROOT)))) {
                continue;
            }
            // Another action element, a nested one's siblings among them (Deny for Network/Permit).
            final Map<String, String> others = names.otherActions(written);
            words.stream()
                    .map(others::get)
                    .filter(Objects::nonNull)
                    .findFirst()
                    .ifPresent(verb -> out.add(new Problem(type.typeId(), -1, namedOtherwise(type.typeId(),
                            "named " + verb, written, verb))));
        }
        return out;
    }

    /// The plain reason an event type named for one action element but written as another is worth a look, saying
    /// how to change it (rather than the TypeId's and a condition's notes joined into one long cell, with no word on
    /// what to do). Accepting the set as it is settles it.
    ///
    /// @param typeId  The event type's TypeId.
    /// @param said    What names the other action element: `named Move`, or `recognised by Operation
    ///                'MoveToDeletedItems'`.
    /// @param written The action element its records are written as (`Update`).
    /// @param other   The action element named (`Move`).
    /// @return The reason, e.g. `named Move, written as Update: accept, or type 'Move-MailItems as Move'`.
    public static String namedOtherwise(final String typeId,
                                        final String said,
                                        final String written,
                                        final String other) {
        return said + ", written as " + written + (UPDATE.equals(other)
                ? UPDATE_AFTER
                : "") + acceptOrType(typeId, other);
    }

    /// How the user answers a question of an event type's action element in the set's form, said after the question.
    ///
    /// @param typeId The event type's TypeId.
    /// @param other  The action element asked about (`Move`).
    /// @return E.g. `: accept, or type 'Move-MailItems as Move'`, which [#isNamedOtherwise] knows.
    public static String acceptOrType(final String typeId, final String other) {
        return ACCEPT_OR_TYPE + typeId + " as " + other + "'";
    }

    /// A reason an event type is worth a look as the user's table says it: short, without the agent's note on what
    /// Update's After holds.
    ///
    /// @param reason A reason an event type is worth a look, as the check gives the agent.
    /// @return The reason for the user.
    public static String forTheUser(final String reason) {
        return reason == null
                ? null
                : reason.replace(UPDATE_AFTER, "");
    }

    /// @param reason A reason an event type is worth a look.
    /// @return True if it is one [#namedOtherwise] gave: named for one action element, written as another.
    public static boolean isNamedOtherwise(final String reason) {
        return reason != null && reason.contains(ACCEPT_OR_TYPE);
    }

    // One reason an event type is named otherwise per action element it is named for: its TypeId's where both its
    // TypeId and a condition's value name it, each in the first's place.
    static List<Problem> oneNamedOtherwise(final List<Problem> worthALook) {
        final Map<String, Integer> at = new HashMap<>();
        final List<Problem> out = new ArrayList<>();
        for (final Problem problem : worthALook) {
            final String reason = problem.problem();
            if (!isNamedOtherwise(reason)) {
                out.add(problem);
                continue;
            }
            final String key = NullSafe.string(problem.typeId()).toLowerCase(Locale.ROOT) + "\n"
                               + reason.substring(reason.indexOf(ACCEPT_OR_TYPE));
            final Integer earlier = at.get(key);
            if (earlier == null) {
                at.put(key, out.size());
                out.add(problem);
            } else if (reason.startsWith(NAMED)) {
                out.set(earlier, problem);
            }
        }
        return out;
    }

    /// @param schema The event-logging schema.
    /// @return The action elements: the children of EventDetail in its largest choice (Authenticate, View, ...
    /// Unknown), as the schema of the build's version has them; none when it has no EventDetail.
    static List<String> actionElements(final EventSchema schema) {
        final List<EventSchema.Child> chain;
        try {
            chain = schema.resolve("EventDetail");
        } catch (final RuntimeException e) {
            return List.of();
        }
        if (chain.isEmpty()) {
            return List.of();
        }
        final Map<Integer, List<String>> byChoice = new LinkedHashMap<>();
        for (final EventSchema.Child child : schema.children(chain.getLast().decl())) {
            if (child.choice() != null) {
                byChoice.computeIfAbsent(child.choice(), ignored -> new ArrayList<>()).add(child.name());
            }
        }
        return byChoice.values().stream()
                .max(Comparator.comparingInt(List::size))
                .orElse(List.of());
    }


    // One check of a catalogue over the records.
    private static final class Run {

        private final Catalogue catalogue;
        private final RecordIndex index;
        private final EventSchema schema;
        private final List<EventType> types;
        private final int size;
        private final List<List<BitSet>> byWay = new ArrayList<>();
        private final List<BitSet> byType = new ArrayList<>();
        // The records each event type may recognise: those it surely does, and those a condition of its can't be
        // told on here (none failing).
        private final List<BitSet> byTypePossible = new ArrayList<>();
        private final List<String> keys = new ArrayList<>();
        // By condition, and whether it is a drop rule's (a cut is said of a drop rule's records as dropped or not).
        private final Map<Map.Entry<Condition, Boolean>, List<String>> conditionProblems = new HashMap<>();
        // By condition: what processing's cut does to it, if anything (CutFound).
        private final Map<Condition, Optional<CutFound>> cutsFound = new HashMap<>();
        // The fields whose values were seen longer than the cut outside this sample.
        private final Set<String> longFields;
        // The conditions read inside a held field the cut leaves unreadable, each once a way.
        private final List<CatalogueCheckResult.HeldCut> heldCuts = new ArrayList<>();
        // By field: how many of its values are written each way, their variable parts masked (uniqueValues).
        private final Map<String, Map<String, Integer>> writtenAlike = new HashMap<>();
        private final Predicate<String> onSourceType;
        private final Drafted drafted;
        // The survey's kind fields, given.
        private final List<String> knownKindFields;

        private Run(final Catalogue catalogue,
                    final RecordIndex index,
                    final EventSchema schema,
                    final Drafted drafted) {
            this(catalogue, index, schema, drafted, Set.of());
        }

        private Run(final Catalogue catalogue,
                    final RecordIndex index,
                    final EventSchema schema,
                    final Drafted drafted,
                    final Set<String> longFields) {
            this(catalogue, index, schema, drafted, longFields, Set.of());
        }

        private Run(final Catalogue catalogue,
                    final RecordIndex index,
                    final EventSchema schema,
                    final Drafted drafted,
                    final Set<String> longFields,
                    final Collection<String> kindFields) {
            this.knownKindFields = List.copyOf(kindFields);
            this.catalogue = catalogue;
            this.drafted = drafted;
            this.longFields = Set.copyOf(longFields);
            this.index = index;
            this.schema = schema;
            this.types = catalogue.eventTypes();
            this.size = index.size();
            final String sourceTypeField = catalogue.scope().sourceTypeField();
            this.onSourceType = field -> CatalogueValidation.onSourceTypeField(sourceTypeField, field);
        }

        private CatalogueCheckResult result() {
            final List<Problem> problems = new ArrayList<>(CatalogueValidation.problems(catalogue, schema));
            final List<Problem> notChecked = new ArrayList<>();
            final Map<String, Count> counts = new LinkedHashMap<>();
            // The mapping's own drop_when drops records before any event rule takes them.
            final DropSets dropsFirst = drops(Drafted.Drop::first);
            for (int t = 0; t < types.size(); t++) {
                // A cancelled call, or one past its time, stops here (an MCP cancel interrupts the thread).
                ToolDeadline.check();
                final EventType type = types.get(t);
                final List<BitSet> ways = new ArrayList<>();
                final BitSet all = new BitSet(size);
                final BitSet possible = new BitSet(size);
                if (type.recognisedBy().isEmpty()) {
                    all.set(0, size);
                    possible.set(0, size);
                }
                for (int w = 0; w < type.recognisedBy().size(); w++) {
                    final BitSet way = way(type.recognisedBy().get(w));
                    ways.add(way);
                    all.or(way);
                    possible.or(possible(type.recognisedBy().get(w)));
                    for (final Condition c : type.recognisedBy().get(w).when()) {
                        for (final String problem : conditionProblems(c, type.drop())) {
                            problems.add(new Problem(type.typeId(), w, problem));
                        }
                        final Optional<String> unchecked = notChecked(c);
                        if (unchecked.isPresent()) {
                            notChecked.add(new Problem(type.typeId(), w, unchecked.get()));
                        }
                        if (unchecked.isEmpty() && !index.overBudget(c)) {
                            final int at = w;
                            cutFound(c).ifPresent(found -> heldCuts.add(new CatalogueCheckResult.HeldCut(
                                    type.typeId(), at, c.field(), found.held(), found.records(), found.decided(),
                                    found.holdsOnCut(), type.drop(), found.kind())));
                        }
                    }
                }
                byWay.add(ways);
                byType.add(all);
                byTypePossible.add(possible);
                final String key = key(type, t, counts);
                keys.add(key);
                counts.put(key, count(type, ways, all, possible, dropsFirst));
            }
            problems.addAll(soleOfLineFormat());
            problems.addAll(sourceTypeCut());
            problems.addAll(countsInDescriptions(counts));
            final List<Problem> unplaced = new ArrayList<>();
            final Map<String, CatalogueCheckResult.Typing> typing = new LinkedHashMap<>();
            final List<Problem> worthALook = new ArrayList<>();
            heldCuts.forEach(cut -> worthALook.add(new Problem(cut.typeId(), cut.way(), cutSaid(cut))));
            worthALook.addAll(sourceTypeNotes());
            worthALook.addAll(CatalogueValidation.neverTogether(catalogue));
            if (schema != null) {
                placements(problems, unplaced, notChecked, typing, worthALook);
                worthALook.addAll(verbsOtherThanWritten(types, schema));
            }
            final BitSet unparsedRecords = new BitSet(size);
            final Unparsed unparsed = unparsed(unparsedRecords);
            return new CatalogueCheckResult(counts, overlaps(), uncatalogued(unparsedRecords), unparsed, several(),
                    distinct(problems), distinct(notChecked),
                    CatalogueOrder.ordered(types).stream().map(EventType::typeId).toList(), distinct(unplaced),
                    typing, distinct(oneNamedOtherwise(worthALook)), heldCuts);
        }

        // The conditions on the build's source type field in a group of several source types: allowed there (within a
        // group the field tells its source types' records apart), each said as needed (its way's other conditions alone
        // recognising more records, or none left without it) or not.
        private List<Problem> sourceTypeNotes() {
            final List<Problem> out = new ArrayList<>();
            if (catalogue.scope().sourceTypes().size() < 2) {
                return out;
            }
            for (final EventType type : types) {
                for (int n = 0; n < type.recognisedBy().size(); n++) {
                    final SourceTypeNeed need = sourceTypeNeed(type.recognisedBy().get(n));
                    if (need != null) {
                        out.add(new Problem(type.typeId(), n, need.said()));
                    }
                }
            }
            return out;
        }

        // Whether a way needs its conditions on the source type field: null for a way with none.
        private SourceTypeNeed sourceTypeNeed(final Way way) {
            final List<Condition> on = way.when().stream().filter(c -> onSourceType.test(c.field())).toList();
            if (on.isEmpty()) {
                return null;
            }
            final List<Condition> others = way.when().stream().filter(c -> !onSourceType.test(c.field())).toList();
            final String fields = String.join(", ", on.stream().map(Condition::field).distinct().toList());
            final String group = "this group of " + catalogue.scope().sourceTypes().size() + " source types";
            final String head = "condition on " + fields + ": the build's source type field, ";
            // A capture name names a matches condition's groups: one on the field stays with its way.
            final boolean namesIt = !way.names().isEmpty() && on.stream().anyMatch(c -> c.matches() != null);
            if (others.isEmpty() || namesIt) {
                return new SourceTypeNeed(false, way, head + "kept: needed in " + group + ", as "
                                                      + (others.isEmpty()
                        ? "its way has no other condition"
                        : "its regex's capture names name it"));
            }
            final Way without = new Way(others, way.names());
            final BitSet with = way(way);
            if (with.isEmpty()) {
                // No checked record of it (a documented type not in the sample, say): nothing shows it isn't needed.
                return new SourceTypeNeed(false, way, head + "kept: no checked record shows whether it is needed in "
                                                      + group);
            }
            final BitSet alone = way(without);
            final boolean same = with.equals(alone) && possible(way).equals(possible(without));
            if (same) {
                return new SourceTypeNeed(true, without, head + "not needed in " + group + ": its other "
                                                         + "conditions alone recognise the same " + with.cardinality()
                                                         + " records, so it is left out");
            }
            final int more = Math.max(0, alone.cardinality() - with.cardinality());
            return new SourceTypeNeed(false, way, head + "kept: needed in " + group + ", as its other conditions "
                                                  + "alone recognise " + more + " more records");
        }

        // An event type's count: the records it surely recognises, less those the mapping's own drop_when drops
        // first (in processing it runs before any event rule, so a type's count must not hold records its draft's
        // drop_when drops), and apart from them those it may recognise ([Verdict]: counted, and said as may be, never
        // as recognised or not). A drop rule's own records are dropped either way.
        private Count count(final EventType type,
                            final List<BitSet> ways,
                            final BitSet all,
                            final BitSet possible,
                            final DropSets dropsFirst) {
            final BitSet dropped = new BitSet(size);
            if (!type.drop()) {
                dropped.or(all);
                dropped.and(dropsFirst.sure());
            }
            final BitSet kept = (BitSet) all.clone();
            kept.andNot(dropped);
            final List<Integer> byWayKept = new ArrayList<>();
            for (final BitSet way : ways) {
                final BitSet one = (BitSet) way.clone();
                one.andNot(dropped);
                byWayKept.add(one.cardinality());
            }
            final BitSet mayBe = (BitSet) possible.clone();
            mayBe.andNot(all);
            if (!type.drop()) {
                mayBe.andNot(dropsFirst.sure());
            }
            return new Count(kept.cardinality(), byWayKept, mayBe.cardinality(), mayBe.isEmpty()
                    ? null
                    : because(type.recognisedBy().stream().map(Way::when).toList(), mayBe),
                    dropped.cardinality(), dropped.isEmpty()
                    ? null
                    : dropsFirst.namesOver(dropped));
        }

        // Why records may be recognised by conditions, in words: the first condition that can't be told on one of
        // them (`a condition on usr can't be checked here`).
        private String because(final List<List<Condition>> conditionSets, final BitSet records) {
            for (final List<Condition> when : conditionSets) {
                for (final Condition c : when) {
                    if (!LocalCheck.evaluable(c) || index.unknown(c).intersects(records)) {
                        return "a condition on " + (c.field() == null
                                ? c.xpath()
                                : c.field()) + " can't be checked here";
                    }
                }
            }
            return "a condition can't be checked here";
        }

        // A description holding a number that is the event type's record count in the sample or the scope's: a note
        // about the build, not what happened, and the description is written into every event of the type ("... 214
        // in-scope records" in every event's EventDetail/Description). Counts under MIN_COUNT_SAID are passed over: a
        // small number is as likely the event's own (2-step, 3 attempts).
        private List<Problem> countsInDescriptions(final Map<String, Count> counts) {
            final List<Problem> out = new ArrayList<>();
            for (int t = 0; t < types.size(); t++) {
                final EventType type = types.get(t);
                final Count count = counts.get(keys.get(t));
                final Set<Long> said = numbersIn(type.description());
                final List<String> named = new ArrayList<>();
                if (count != null && count.records() >= MIN_COUNT_SAID && said.contains((long) count.records())) {
                    named.add(count.records() + ", its record count in the sample");
                }
                if (size >= MIN_COUNT_SAID && said.contains((long) size)
                    && (count == null || count.records() != size)) {
                    named.add(size + ", the scope's record count");
                }
                if (!named.isEmpty()) {
                    out.add(new Problem(type.typeId(), -1, "its description names " + String.join(" and ", named)
                                                           + ": it is written into every event of the type "
                                                           + "(EventDetail/Description), so it says what happened, "
                                                           + "never counts or notes about the build (those go in "
                                                           + "basis)"));
                }
            }
            return out;
        }

        // Each event type's placements checked against the schema and its records, the elements the schema
        // requires that nothing writes, the placements whose values aren't checked, and how many of its fields are
        // typed ([PlacementCheck]).
        private void placements(final List<Problem> problems,
                                final List<Problem> unplaced,
                                final List<Problem> notChecked,
                                final Map<String, CatalogueCheckResult.Typing> typing,
                                final List<Problem> worthALook) {
            final PlacementCheck check = new PlacementCheck(schema, index, this::missing, catalogue, drafted,
                    when -> way(new Way(when, List.of())));
            for (int t = 0; t < types.size(); t++) {
                final EventType type = types.get(t);
                final PlacementCheck.Checked checked = check.check(type, byType.get(t));
                checked.problems().forEach(problem -> problems.add(new Problem(type.typeId(), -1, problem)));
                checked.unplaced().forEach(problem -> unplaced.add(new Problem(type.typeId(), -1, problem)));
                checked.notChecked().forEach(said -> notChecked.add(new Problem(type.typeId(), -1, said)));
                checked.worthALook().forEach(said -> worthALook.add(new Problem(type.typeId(), -1, said)));
                if (checked.typing() != null) {
                    typing.put(keys.get(t), checked.typing());
                }
            }
        }

        // An event type's key in the counts: its TypeId, or its place where it has none (or shares one).
        private static String key(final EventType type, final int at, final Map<String, Count> counts) {
            final String typeId = type.typeId() == null || type.typeId().isBlank()
                    ? "#" + at
                    : type.typeId();
            return counts.containsKey(typeId)
                    ? typeId + "#" + at
                    : typeId;
        }

        private static List<Problem> distinct(final List<Problem> problems) {
            return List.copyOf(new LinkedHashSet<>(problems));
        }

        // The records an event type recognises, by any of its ways (every record for one with none).
        private BitSet recognised(final EventType type) {
            final BitSet all = new BitSet(size);
            if (type.recognisedBy().isEmpty()) {
                all.set(0, size);
            }
            type.recognisedBy().forEach(way -> all.or(way(way)));
            return all;
        }

        // The records a way recognises: every condition holds (none can't be told). Its conditions that look values
        // up come first; the others are tested over the records those leave, its regexes last, and not at all when
        // one runs past its budget.
        private BitSet way(final Way way) {
            final BitSet out = new BitSet(size);
            out.set(0, size);
            final List<Condition> rest = new ArrayList<>();
            final List<Condition> regexes = new ArrayList<>();
            for (final Condition c : way.when()) {
                if (RecordIndex.looksUp(c) || !LocalCheck.evaluable(c)) {
                    out.and(index.verdicts(c).holds());
                } else if (c.matches() != null) {
                    regexes.add(c);
                } else {
                    rest.add(c);
                }
            }
            // Those that read every value tested over the records the values looked up leave.
            for (final Condition c : rest) {
                out.and(index.holdsWithin(c, out));
            }
            for (final Condition c : regexes) {
                if (index.overBudget(c)) {
                    out.clear();
                } else {
                    out.and(index.holdsWithin(c, out));
                }
            }
            return out;
        }

        // The records a way may recognise: no condition fails (each holds, or can't be told here). Its regexes last,
        // none when one runs past its budget (refused as a problem).
        private BitSet possible(final Way way) {
            final BitSet out = new BitSet(size);
            out.set(0, size);
            final List<Condition> rest = new ArrayList<>();
            final List<Condition> regexes = new ArrayList<>();
            for (final Condition c : way.when()) {
                if (RecordIndex.looksUp(c) || !LocalCheck.evaluable(c)) {
                    out.and(index.possibleWithin(c, out));
                } else if (c.matches() != null) {
                    regexes.add(c);
                } else {
                    rest.add(c);
                }
            }
            for (final Condition c : rest) {
                out.and(index.possibleWithin(c, out));
            }
            for (final Condition c : regexes) {
                if (index.overBudget(c)) {
                    out.clear();
                } else {
                    out.and(index.possibleWithin(c, out));
                }
            }
            return out;
        }

        // What the records show of a condition, said once however many ways have it (a drop rule's apart).
        private List<String> conditionProblems(final Condition c, final boolean drop) {
            final Map.Entry<Condition, Boolean> key = Map.entry(c, drop);
            final List<String> known = conditionProblems.get(key);
            if (known != null) {
                return known;
            }
            final List<String> out = new ArrayList<>();
            final String field = c.field();
            if (notChecked(c).isPresent()) {
                // Said as not checked ([#notChecked]), not refused.
                conditionProblems.put(key, out);
                return out;
            }
            if (index.overBudget(c)) {
                out.add("the regex of " + field + " ran past " + index.sample().regexBudget().toMillis() + " ms over "
                        + "the sample's records and was stopped: it backtracks, and would take as long in processing "
                        + "for every stream; tell the records apart by a short anchored pattern, or by starts_with or "
                        + "contains");
            } else {
                if (!index.unknown(c).isEmpty()) {
                    out.add("the regex of " + field + " can't be run over " + index.unknown(c).cardinality()
                            + " record(s): it overflows the stack, as it would in processing; tell the records apart "
                            + "by a simpler pattern, or by starts_with or contains");
                }
                if (!index.anyHas(field)) {
                    out.add(missing(field));
                }
                longValues(c).ifPresent(out::add);
                uniqueValues(c).ifPresent(out::add);
            }
            conditionProblems.put(key, out);
            return out;
        }

        // Why a condition can't be checked against the records here (an xpath, a dictionary, a record-scope test, a
        // field an extraction gives), so the records it may recognise are counted apart (may_be): said, not refused,
        // never silently skipped. Empty when it can be.
        private Optional<String> notChecked(final Condition c) {
            final String field = c.field();
            if (!LocalCheck.evaluable(c)) {
                return Optional.of("the condition on " + (field == null
                        ? c.xpath()
                        : field) + " can't be checked against the records here (an xpath, a dictionary or a "
                                   + "record-scope field), so the records it may recognise are counted apart, as "
                                   + "may be");
            }
            if (index.untold(field)) {
                return Optional.of("the condition on " + field + ", a field an extraction gives, can't be checked "
                                   + "against the records here, so the records it may recognise are counted apart, "
                                   + "as may be");
            }
            return Optional.empty();
        }

        // A field no record has, with the record fields its name could have meant.
        private String missing(final String field) {
            if (index.sample().records().isEmpty() && index.sample().unread() != null) {
                return "no record was read from the sample (" + index.sample().unread() + "), so the field " + field
                       + " can't be checked: read the records as the build's text converter reads them";
            }
            final Optional<String> unreadKey = unreadPairsKey(field);
            if (unreadKey.isPresent()) {
                return unreadKey.get();
            }
            final String last = lastName(field);
            final Set<String> names = new LinkedHashSet<>(index.fieldNames());
            names.addAll(index.extractedHeldNames());
            final List<String> close = names.stream()
                    .filter(name -> !name.equals(field) && lastName(name).equalsIgnoreCase(last))
                    .limit(3)
                    .toList();
            return "no record has the field " + field + (close.isEmpty()
                    ? ""
                    : " (the records have " + String.join(", ", close) + ")") + ": " + heldJsonAbove(field)
                    .orElse("name a field as the records spell it");
        }

        // A field that is a key in the text a pairs entry reads, though not among that entry's keys (a draft leaves out
        // the keys only one record shows, so a rare kind's keys are often missing): that adding the key to the entry
        // makes it a field, rather than that no record has it. Empty when no pairs entry's text holds it as a key.
        private Optional<String> unreadPairsKey(final String field) {
            for (final Extraction extraction : index.sample().reading().extract()) {
                final KeyValuePairs pairs = extraction.pairs();
                if (pairs == null || pairs.field() == null || pairs.fieldNames().contains(field)) {
                    continue;
                }
                String key = null;
                int records = 0;
                for (int n = 0; n < index.size(); n++) {
                    final String found = keyNaming(PairMap.read(index.text(n, pairs.field()), pairs.style()), field);
                    if (found != null) {
                        key = found;
                        records++;
                    }
                }
                if (key != null) {
                    return Optional.of(field + " is a key in '" + pairs.field() + "' (" + records + " record(s)) that "
                                       + "the mapping's pairs entry on '" + pairs.field() + "' doesn't read, as it "
                                       + "isn't among that entry's keys: add '" + key + "' to its keys and " + field
                                       + " is a field of its own (the pairs entry is in "
                                       + ToolName.CATALOGUE_EVENT_TYPES.id() + "'s reading while the source has no "
                                       + "mapping, otherwise in the mapping, changed by "
                                       + ToolName.BUILD_TRANSLATION_XSLT.id() + " changes.pairs, which replaces "
                                       + "the pairs whole: give the entry's keys as well)");
                }
            }
            return Optional.empty();
        }

        // The key, as the text writes it, whose value is the field (named as a pairs entry names a key's value:
        // 'Source IP' gives Source_IP), with a value in the pairs read; null when none is.
        private static String keyNaming(final Map<String, List<String>> read, final String field) {
            for (final Map.Entry<String, List<String>> pair : read.entrySet()) {
                final String key = pair.getKey();
                if ((key.equals(field) || Pairs.occurrenceName(key, 1).equals(field))
                    && pair.getValue().stream().anyMatch(value -> value != null && !value.isBlank())) {
                    return key;
                }
            }
            return null;
        }

        // A field below one holding JSON text the reading doesn't read keys from (a message holding JSON in a few
        // records only, so never put in json_fields): how to read it. The nearest such field above wins. A name/value
        // list is read by pair, never by a group (its pairs' fields are not refused with for_each advice).
        private Optional<String> heldJsonAbove(final String field) {
            final List<String> json = index.sample().reading().jsonFields();
            for (int dot = field.lastIndexOf('.'); dot > 0; dot = field.lastIndexOf('.', dot - 1)) {
                final String above = field.substring(0, dot);
                if (!index.fieldNames().contains(above)) {
                    continue;
                }
                final RecordIndex.HeldJson held = index.heldJson(above);
                if (held.lists() > 0) {
                    final Optional<NameValueList> pairs = NameValueLists.detect(index.heldValues(above));
                    if (pairs.isPresent()) {
                        return Optional.of(pairsSaid(above, field.substring(dot + 1), pairs.get()));
                    }
                    return Optional.of(above + " holds a list in " + held.lists() + " record(s): place it with "
                                       + "for_each (for_each: {array: '" + above + "'}), its items' keys read in "
                                       + "the group");
                }
                if (held.objects() > 0 && !json.contains(above)) {
                    return Optional.of(above + " holds JSON in " + held.objects() + " record(s), not read as "
                                       + "JSON: give reading.json_fields: ['" + above + "'] (the mapping's "
                                       + "json_fields), and its keys are fields of their own (" + above
                                       + ".<key>)");
                }
            }
            return Optional.empty();
        }

        // A name/value list in words, for a field named below it: its pairs are Data, each named by its pair's name.
        private String pairsSaid(final String list, final String name, final NameValueList pairs) {
            final Map<String, Integer> names = NameValueLists.namesIn(index.heldValues(list), pairs.nameKey());
            return list + " is a name/value list (names: " + NameValueLists.said(names, NameValueLists.NAMES_SHOWN)
                   + "): its pairs are Data, each named by its pair's name, with kept_as_data '" + list
                   + "' (every pair) or '" + list + "." + name + "' (that one); a pair whose name means an element "
                   + "goes there by name, {path: '<element>', pair: {list: '" + list
                   + "', name: '" + name + "'}}";
        }

        private static String lastName(final String field) {
            final String[] parts = field.split("[./>@\\[\\]']+");
            return parts.length == 0
                    ? field
                    : parts[parts.length - 1];
        }

        // A regex or contains over long values where starts_with or contains recognises the same records: refused for
        // its cost (the regex guard: no regex over whole long values), not for the cut, so suggested only
        // where the cheaper test recognises the same records and at least one of them (one recognising none, as a
        // tail past the cut does, would agree with any test that recognises none).
        private Optional<String> longValues(final Condition c) {
            if (c.matches() == null && c.contains() == null) {
                return Optional.empty();
            }
            final int longRecords = recordsWithLongValues(c.field());
            if (longRecords == 0) {
                return Optional.empty();
            }
            final String what = c.matches() != null
                    ? "the regex of " + c.field()
                    : "contains over " + c.field();
            final List<Map.Entry<String, String>> instead = new ArrayList<>();
            if (c.matches() != null) {
                final String prefix = anchoredPrefix(c.matches());
                if (prefix != null) {
                    instead.add(Map.entry("starts_with", prefix));
                }
                final String literal = longestLiteral(c.matches());
                if (literal != null) {
                    instead.add(Map.entry("contains", literal));
                }
            } else {
                instead.add(Map.entry("starts_with", c.contains()));
            }
            for (final Map.Entry<String, String> test : instead) {
                final Map<String, Object> json = new LinkedHashMap<>();
                json.put("field", c.field());
                json.put(test.getKey(), test.getValue());
                if (c.not()) {
                    json.put("not", true);
                }
                final BitSet holds = index.verdicts(c).holds();
                if (!holds.isEmpty() && index.verdicts(Condition.fromJson(json)).holds().equals(holds)) {
                    return Optional.of(what + " reads values longer than " + String.format("%,d",
                            LONG_VALUE) + " characters (" + longRecords + " record(s)), and " + test.getKey() + " '"
                                                 + test.getValue() + "' recognises the same records: use "
                                                 + test.getKey());
                }
            }
            return Optional.empty();
        }

        private int recordsWithLongValues(final String field) {
            int out = 0;
            for (final List<String> values : index.values(field)) {
                // Processing's cut leaves a long value at the cut's length: still a long value.
                if (values.stream().anyMatch(value -> value.length() >= LONG_VALUE)) {
                    out++;
                }
            }
            return out;
        }

        // An equals or one_of naming a value that differs from others of the field only in a part that varies (a
        // message holding an object's id, a different one each record): at least UNIQUE_WRITTEN_VALUES of the
        // field's values are written alike once their variable parts are masked (Shapes.mask: quoted strings,
        // addresses, UUIDs, long hex numbers, words with a digit), keeping some fixed text. Such an event type
        // recognises next to no records, and in processing every new value is uncatalogued. A code is never
        // refused, however rare and however varied its field (a sample of one record an event type, each its own
        // EventID or action): it is all fixed text, or all variable part.
        private Optional<String> uniqueValues(final Condition c) {
            final List<String> named = c.equalTo() != null
                    ? List.of(c.equalTo())
                    : c.oneOf();
            if (named == null || named.isEmpty()) {
                return Optional.empty();
            }
            final Map<String, Integer> written = writtenAlike.computeIfAbsent(c.field(), field -> {
                final Map<String, Integer> byWritten = new HashMap<>();
                for (final String value : index.variety(field).recordsByValue().keySet()) {
                    final String form = writtenForm(value);
                    if (form != null) {
                        byWritten.merge(form, 1, Integer::sum);
                    }
                }
                return byWritten;
            });
            for (final String value : named) {
                final String form = writtenForm(XPathText.literalText(value));
                final int alike = form == null
                        ? 0
                        : written.getOrDefault(form, 0);
                if (alike >= UNIQUE_WRITTEN_VALUES) {
                    return Optional.of("'" + value + "' is one of " + alike + " values of the field " + c.field()
                            + " that differ only in a part that varies (written '" + form + "'): an event type "
                            + "recognised by one of them recognises next to no records, and in processing every "
                            + "record with a new value would be uncatalogued; recognise the event type by what its "
                            + "values share: starts_with their fixed start, or matches with a regex whose named "
                            + "group (names) keeps the part that varies");
                }
            }
            return Optional.empty();
        }

        // What processing's string cut does to a condition, if anything; never a refusal (a drop rule on
        // event.logger_name would otherwise be refused over and over for records whose event was cut, the agent sent to
        // an argument only draft_translation_mapping takes): read inside a held JSON field the cut leaves unreadable
        // ([#heldCut]); on a value the cut shortens, where its verdict on some record goes otherwise ([#plainCut]);
        // else on a field that may hold values past the cut, a condition that can read past it ([#mayCut]). Empty when
        // there is none.
        private Optional<CutFound> cutFound(final Condition c) {
            return cutsFound.computeIfAbsent(c, condition -> {
                final Optional<CutFound> held = heldCut(condition);
                if (held.isPresent()) {
                    return held;
                }
                final Optional<CutFound> plain = plainCut(condition);
                return plain.isPresent()
                        ? plain
                        : mayCut(condition);
            });
        }

        // A condition read inside a held JSON field (json_fields) that processing's cut leaves unreadable on some
        // records, where that decides it on at least one of them: none of the field's keys are there, so a condition
        // on one never holds (a negated one always does), as mcp:json-to-xml of the cut text gives nothing.
        private Optional<CutFound> heldCut(final Condition condition) {
            final BitSet differing = index.differing();
            int unreadable = 0;
            int decided = 0;
            String held = null;
            boolean holdsOnCut = false;
            for (int n = differing.nextSetBit(0); n >= 0; n = differing.nextSetBit(n + 1)) {
                final String cutHeld = index.cutHeld(condition.field(), n);
                if (cutHeld == null) {
                    continue;
                }
                unreadable++;
                if (held == null) {
                    held = cutHeld;
                }
                final Boolean cut = index.holdsAt(condition, n);
                final Boolean whole = cut == null
                        ? null
                        : index.holdsWhole(condition, n);
                if (whole != null && !whole.equals(cut)) {
                    decided++;
                    holdsOnCut = cut;
                }
            }
            return decided == 0
                    ? Optional.empty()
                    : Optional.of(new CutFound(CatalogueCheckResult.HeldCut.HELD, held, unreadable, decided,
                            holdsOnCut));
        }

        // A condition on a value the cut shortens whose verdict on some record read whole differs from processing's.
        private Optional<CutFound> plainCut(final Condition condition) {
            final BitSet differing = index.differing();
            int shortened = 0;
            int decided = 0;
            boolean holdsOnCut = false;
            final int length = index.sample().stringTruncateLength();
            for (int n = differing.nextSetBit(0); n >= 0; n = differing.nextSetBit(n + 1)) {
                if (index.cutHeld(condition.field(), n) != null) {
                    continue;
                }
                final String whole = LocalCheck.valueOf(index.sample().whole().get(n), condition.field());
                if (whole != null && whole.length() > length) {
                    shortened++;
                }
                final Boolean cut = index.holdsAt(condition, n);
                final Boolean read = cut == null
                        ? null
                        : index.holdsWhole(condition, n);
                if (read != null && !read.equals(cut)) {
                    decided++;
                    holdsOnCut = cut;
                }
            }
            return decided == 0
                    ? Optional.empty()
                    : Optional.of(new CutFound(CatalogueCheckResult.HeldCut.CUT, condition.field(),
                            Math.max(shortened, decided), decided, holdsOnCut));
        }

        // A condition that can read past the cut ([CatalogueCheck#readsPastCut]) on a field that may hold values past
        // it (one sampled at or near the cut, or seen longer than it elsewhere), though no sampled record's verdict
        // goes otherwise: the sample may not hold the records that would. A field inside a held field is the held
        // field's to say ([#heldCut]); only a JSON input's strings are cut.
        private Optional<CutFound> mayCut(final Condition condition) {
            final CatalogueSample sample = index.sample();
            final int length = sample.stringTruncateLength();
            if (sample.whole() == null || length <= 0 || condition.field() == null
                || !MappingFacts.heldJsonFields(sample.reading().jsonFields(), condition.field()).isEmpty()
                || !readsPastCut(condition, length)) {
                return Optional.empty();
            }
            int near = 0;
            for (final Object record : sample.whole()) {
                final String value = LocalCheck.valueOf(record, condition.field());
                if (value != null && value.length() >= length * NEAR_CUT) {
                    near++;
                }
            }
            return near == 0 && !longFields.contains(condition.field())
                    ? Optional.empty()
                    : Optional.of(new CutFound(CatalogueCheckResult.HeldCut.MAY, condition.field(), near, 0, false));
        }

        // What the cut does to a condition, said: the records it couldn't be checked on, which way processing decides
        // them, and that the user's choice for long values decides them.
        private String cutSaid(final CatalogueCheckResult.HeldCut cut) {
            final String choice = "Recorded, worth a look: the user's choice for long values, asked by "
                                  + "draft_translation_mapping, decides ";
            if (CatalogueCheckResult.HeldCut.MAY.equals(cut.kind())) {
                return "the condition on " + cut.field() + " may depend on what lies past the cut: it can read a "
                       + "value's end, and " + cut.field() + (cut.records() > 0
                        ? " is at or near " + truncateLength() + " on " + cut.records() + " sample record(s)"
                        : " was seen longer than " + truncateLength() + " outside this sample") + ", though no "
                       + "sampled record goes otherwise as processing cuts it. " + choice + "it (kept whole, the "
                       + "condition reads every value whole)";
            }
            final String decided = cut.holdsOnCut()
                    ? "holds on them" + (cut.drop()
                    ? ", so this drop rule drops them"
                    : "")
                    : "doesn't hold on them" + (cut.drop()
                            ? ", so this drop rule keeps them"
                            : "");
            if (CatalogueCheckResult.HeldCut.CUT.equals(cut.kind())) {
                return "'" + cut.field() + "' is longer than " + truncateLength() + " on " + cut.records() + " sample "
                       + "record(s), so the condition on it couldn't be checked on them as written: on "
                       + cut.decided() + " of them it goes otherwise as processing cuts the value, which " + decided
                       + ". " + choice + "those records (kept whole, the condition reads them whole; cut, it reads "
                       + "their first " + String.format("%,d", index.sample().stringTruncateLength())
                       + " characters)";
            }
            return "'" + cut.held() + "' is longer than " + truncateLength() + " on " + cut.records() + " sample "
                   + "record(s), so in processing none of its keys (" + NullSafe.nonBlankStringElse(
                    JsonFieldNames.below(cut.held(), cut.field()), cut.field()) + " among them) can be read there: the "
                   + "condition on " + cut.field() + " couldn't be checked on them, and in processing it " + (cut
                    .holdsOnCut()
                    ? "holds on them whatever they hold"
                    : "never holds on them") + (cut.drop()
                    ? cut.holdsOnCut()
                            ? ", so this drop rule drops them whatever they hold"
                            : ", so this drop rule never drops them"
                    : "") + " (on " + cut.decided() + " of them otherwise than read whole). " + choice + "those "
                   + "records (kept whole, the condition reads them; cut, it can't)";
        }

        private String truncateLength() {
            return "stringTruncateLength (" + String.format("%,d", index.sample().stringTruncateLength())
                   + " characters)";
        }

        // An event type (not a drop rule) some of whose records have a source type processing can't read once it
        // cuts their strings ([CutSourceTypes]): the group's pipeline passes them over untranslated, whatever this
        // check counts them as (logons with long stack traces, refused on event.eventType, recognised instead by a
        // contains on the cut text, would be passed over in processing).
        private List<Problem> sourceTypeCut() {
            final String field = catalogue.scope().sourceTypeField();
            final List<Object> whole = index.sample().whole();
            final List<Problem> out = new ArrayList<>();
            if (field == null || field.isBlank() || whole == null) {
                return out;
            }
            final BitSet lost = new BitSet(size);
            final BitSet differing = index.differing();
            for (int n = differing.nextSetBit(0); n >= 0; n = differing.nextSetBit(n + 1)) {
                if (CutSourceTypes.lost(field, whole.get(n), index.sample().records().get(n))) {
                    lost.set(n);
                }
            }
            if (lost.isEmpty()) {
                return out;
            }
            for (int t = 0; t < types.size(); t++) {
                if (types.get(t).drop()) {
                    continue;
                }
                final BitSet its = (BitSet) byType.get(t).clone();
                its.and(lost);
                if (!its.isEmpty()) {
                    out.add(new Problem(types.get(t).typeId(), -1, CutSourceTypes.said(field, its.cardinality(),
                            index.sample().stringTruncateLength())));
                }
            }
            return out;
        }

        // An event type recognised by every record of a line format (its conditions only on the variant field) that
        // another event type recognises records of: only the line format's only event type is recognised that way.
        private List<Problem> soleOfLineFormat() {
            final String variantField = index.sample().variantField();
            final List<Problem> out = new ArrayList<>();
            if (variantField == null) {
                return out;
            }
            for (int t = 0; t < types.size(); t++) {
                final EventType type = types.get(t);
                for (int w = 0; w < type.recognisedBy().size(); w++) {
                    final List<Condition> when = type.recognisedBy().get(w).when();
                    if (when.isEmpty() || !when.stream().allMatch(c -> variantField.equals(c.field()))) {
                        continue;
                    }
                    final BitSet format = byWay.get(t).get(w);
                    for (int u = 0; u < types.size(); u++) {
                        final BitSet shared = (BitSet) byType.get(u).clone();
                        shared.and(format);
                        if (u != t && !shared.isEmpty()) {
                            final int first = shared.nextSetBit(0);
                            out.add(new Problem(type.typeId(), w, "it is recognised by every record of its line "
                                    + "format (" + variantField + " is " + index.variant(first) + "), which only "
                                    + "the line format's only event type is: " + types.get(u).typeId()
                                    + " recognises " + shared.cardinality() + " of its records; tell them apart"));
                        }
                    }
                }
            }
            return out;
        }

        // Records two event types recognise, one a pair of types (its first record), in the records' order.
        private List<Overlap> overlaps() {
            final int[] first = new int[size];
            Arrays.fill(first, -1);
            final Map<Integer, List<Integer>> shared = new TreeMap<>();
            for (int t = 0; t < types.size(); t++) {
                final BitSet own = byType.get(t);
                for (int n = own.nextSetBit(0); n >= 0; n = own.nextSetBit(n + 1)) {
                    if (first[n] < 0) {
                        first[n] = t;
                    } else {
                        final int at = n;
                        shared.computeIfAbsent(n, key -> new ArrayList<>(List.of(first[at]))).add(t);
                    }
                }
            }
            final Map<List<Integer>, int[]> pairs = new LinkedHashMap<>();
            shared.forEach((record, sharing) -> {
                for (int i = 0; i < sharing.size(); i++) {
                    for (int j = i + 1; j < sharing.size(); j++) {
                        final int[] seen = pairs.computeIfAbsent(List.of(sharing.get(i), sharing.get(j)),
                                pair -> new int[]{record, 0});
                        seen[1]++;
                    }
                }
            });
            final List<Overlap> out = new ArrayList<>();
            for (final Map.Entry<List<Integer>, int[]> pair : pairs.entrySet()) {
                final int a = pair.getKey().get(0);
                final int b = pair.getKey().get(1);
                final List<TellingField> telling = out.size() < TOLD_OVERLAPS
                        ? TellingFields.between(index, keys.get(a), byType.get(a), keys.get(b), byType.get(b),
                        this::notToTell)
                        : List.of();
                out.add(new Overlap(pair.getValue()[0], index.recordText(pair.getValue()[0]),
                        List.of(keys.get(a), keys.get(b)), telling, pair.getValue()[1], fix(a, b, telling)));
            }
            return out;
        }

        // The condition that tells two overlapping event types apart, added to the broader one (the one recognising
        // more records), negated: one of the narrower's own equals or one_of tests, else a telling field's value in
        // the shared records, whichever holds on every record they share and on none of the broader's own (a broad
        // 'level present' type overlapping a logger's, the agent may never find not: true). Null when none does.
        private Overlap.Fix fix(final int a, final int b, final List<TellingField> telling) {
            final boolean aBroader = byType.get(a).cardinality() >= byType.get(b).cardinality();
            final int broader = aBroader
                    ? a
                    : b;
            final int narrower = aBroader
                    ? b
                    : a;
            final BitSet shared = (BitSet) byType.get(broader).clone();
            shared.and(byType.get(narrower));
            final BitSet own = (BitSet) byType.get(broader).clone();
            own.andNot(byType.get(narrower));
            final List<Map<String, Object>> candidates = new ArrayList<>();
            final Set<String> tested = new HashSet<>();
            types.get(broader).recognisedBy().forEach(way -> way.when().forEach(c -> tested.add(c.field())));
            for (final Way way : types.get(narrower).recognisedBy()) {
                for (final Condition c : way.when()) {
                    if (c.field() != null && !c.not() && !tested.contains(c.field())
                        && (c.equalTo() != null || c.oneOf() != null)) {
                        final Map<String, Object> json = new LinkedHashMap<>();
                        json.put("field", c.field());
                        if (c.equalTo() != null) {
                            json.put("equals", c.equalTo());
                        } else {
                            json.put("one_of", c.oneOf());
                        }
                        candidates.add(json);
                    }
                }
            }
            final int first = shared.nextSetBit(0);
            for (final TellingField field : telling) {
                final List<String> values = first < 0 || index.untold(field.field())
                        ? List.of()
                        : index.values(field.field()).get(first);
                if (values.size() == 1) {
                    candidates.add(new LinkedHashMap<>(Map.of("field", field.field(), "equals", values.getFirst())));
                }
            }
            for (final Map<String, Object> candidate : candidates) {
                final Condition test = Condition.fromJson(candidate);
                if (!LocalCheck.evaluable(test) || index.untold(test.field())) {
                    continue;
                }
                final BitSet holds = index.verdicts(test).holds();
                final BitSet missed = (BitSet) shared.clone();
                missed.andNot(holds);
                if (missed.isEmpty() && !holds.intersects(own)) {
                    final Map<String, Object> negated = new LinkedHashMap<>(candidate);
                    negated.put("not", true);
                    return new Overlap.Fix(keys.get(broader), negated);
                }
            }
            return null;
        }

        // A field never offered to tell event types apart: the build's source type field.
        private boolean notToTell(final String field) {
            return onSourceType.test(field);
        }

        // The records whose held values, read by a condition, don't parse, and why.
        private Unparsed unparsed(final BitSet into) {
            final Set<String> fields = new LinkedHashSet<>();
            types.forEach(type -> type.recognisedBy().forEach(way -> way.when().stream()
                    .filter(LocalCheck::evaluable)
                    .forEach(c -> fields.add(c.field()))));
            final Set<String> why = new LinkedHashSet<>();
            for (final String field : fields) {
                for (int n = 0; n < size; n++) {
                    final String problem = index.unparsed(field, n);
                    if (problem != null) {
                        into.set(n);
                        why.add(problem);
                    }
                }
            }
            return into.isEmpty()
                    ? Unparsed.NONE
                    : new Unparsed(into.cardinality(), List.copyOf(why));
        }

        // The records no event type recognises, nor may, by kind, commonest first: those whose held values don't
        // parse among them, as processing writes them to the catch-all (left out, the catch-all's form would never
        // count them); and those an event type may recognise said apart, by type.
        private Uncatalogued uncatalogued(final BitSet unparsedRecords) {
            final BitSet left = new BitSet(size);
            left.set(0, size);
            byTypePossible.forEach(left::andNot);
            final List<CatalogueCheckResult.MayBe> mayBe = mayBe();
            if (left.isEmpty() && mayBe.isEmpty()) {
                return Uncatalogued.NONE;
            }
            final DropSets drops = drops(drop -> true);
            final BitSet dropped = (BitSet) drops.sure().clone();
            dropped.and(left);
            final BitSet mayBeDropped = (BitSet) drops.possible().clone();
            mayBeDropped.andNot(drops.sure());
            mayBeDropped.and(left);
            final BitSet unparsedLeft = (BitSet) unparsedRecords.clone();
            unparsedLeft.and(left);
            final List<Integer> at = new ArrayList<>();
            final List<String> texts = new ArrayList<>();
            final List<Map<String, Object>> parsed = new ArrayList<>();
            for (int n = left.nextSetBit(0); n >= 0; n = left.nextSetBit(n + 1)) {
                at.add(n);
                texts.add(index.recordText(n));
                parsed.add(index.shapeView(n));
            }
            // Grouped by kind value, not by every field they have (with optional fields, 88 of 88 records may each be
            // a shape of its own, and the catch-all would be asked again for each new combination of fields of a kind
            // it was confirmed for).
            final KindGroups.Grouped grouped = KindGroups.of(texts, parsed, kindFields());
            final List<Shape> shapes = new ArrayList<>();
            for (final KindGroups.Group group : grouped.groups()) {
                final List<Integer> members = group.members().stream().map(at::get).toList();
                shapes.add(new Shape(group.key(), members.size(),
                        examples(members).stream().map(index::recordText).toList(), group.byKind(), group.always(),
                        group.sometimes()));
            }
            return new Uncatalogued(left.cardinality(), shapes, dropped.cardinality(), mayBeDropped.cardinality(),
                    mayBeDropped.isEmpty()
                            ? null
                            : because(drafted.drops().stream().map(Drafted.Drop::when).toList(), mayBeDropped),
                    unparsedLeft.cardinality(), mayBe, grouped.common());
        }

        // The kind fields the uncatalogued records are grouped by.
        private List<String> kindFields() {
            return CatalogueCheck.kindFields(catalogue, knownKindFields);
        }

        // The records no event type surely recognises that one may, by event type, in the catalogue's order.
        private List<CatalogueCheckResult.MayBe> mayBe() {
            final BitSet unsure = new BitSet(size);
            unsure.set(0, size);
            byType.forEach(unsure::andNot);
            final List<CatalogueCheckResult.MayBe> out = new ArrayList<>();
            for (int t = 0; t < types.size(); t++) {
                final BitSet may = (BitSet) byTypePossible.get(t).clone();
                may.and(unsure);
                if (!may.isEmpty()) {
                    out.add(new CatalogueCheckResult.MayBe(keys.get(t), may.cardinality(),
                            because(types.get(t).recognisedBy().stream().map(Way::when).toList(), may)));
                }
            }
            return out;
        }

        // The records the build's mapping's own drop rules (those given) drop, and may drop: every condition of one
        // of them holds, or none fails (one can't be told here), each rule's apart too.
        private DropSets drops(final Predicate<Drafted.Drop> which) {
            final BitSet sure = new BitSet(size);
            final BitSet possible = new BitSet(size);
            final List<Map.Entry<String, BitSet>> each = new ArrayList<>();
            for (final Drafted.Drop drop : drafted.drops()) {
                if (!which.test(drop)) {
                    continue;
                }
                final BitSet holds = new BitSet(size);
                holds.set(0, size);
                final BitSet may = new BitSet(size);
                may.set(0, size);
                for (final Condition c : drop.when()) {
                    final RecordIndex.Verdicts verdicts = index.verdicts(c);
                    holds.and(verdicts.holds());
                    final BitSet either = (BitSet) verdicts.holds().clone();
                    either.or(verdicts.unknown());
                    may.and(either);
                }
                sure.or(holds);
                possible.or(may);
                each.add(Map.entry(drop.name(), holds));
            }
            return new DropSets(sure, possible, each);
        }

        // A shape's examples: its first record, then each time the one that differs most from those chosen.
        private List<Integer> examples(final List<Integer> members) {
            final List<Integer> pool = members.subList(0, Math.min(EXAMPLES_READ, members.size()));
            final List<Integer> out = new ArrayList<>(List.of(pool.getFirst()));
            while (out.size() < Math.min(EXAMPLES, pool.size())) {
                int best = -1;
                int bestDistance = -1;
                for (final int candidate : pool) {
                    if (out.contains(candidate)) {
                        continue;
                    }
                    int nearest = Integer.MAX_VALUE;
                    for (final int chosen : out) {
                        nearest = Math.min(nearest, distance(candidate, chosen));
                    }
                    if (nearest > bestDistance) {
                        bestDistance = nearest;
                        best = candidate;
                    }
                }
                out.add(best);
            }
            return out;
        }

        // How many fields two records differ in (one has it and the other not, or their values differ).
        private int distance(final int one, final int two) {
            final Set<String> fields = new LinkedHashSet<>(index.flat(one).keySet());
            fields.addAll(index.flat(two).keySet());
            int out = 0;
            for (final String field : fields) {
                if (!Objects.equals(index.text(one, field), index.text(two, field))) {
                    out++;
                }
            }
            return out;
        }

        // The event types whose records may be several: they split by a field of their own, or come in clearly
        // different shapes; not one said to be one (one_type_because).
        private List<Several> several() {
            final List<Several> out = new ArrayList<>();
            for (int t = 0; t < types.size(); t++) {
                final EventType type = types.get(t);
                final BitSet own = byType.get(t);
                if (type.oneTypeBecause() != null && !type.oneTypeBecause().isBlank() || own.cardinality() < 2) {
                    continue;
                }
                final List<Integer> members = new ArrayList<>();
                for (int n = own.nextSetBit(0); n >= 0 && members.size() < SEVERAL_READ; n = own.nextSetBit(n + 1)) {
                    members.add(n);
                }
                final ByField byField = byField(type, members);
                final List<ShapeCount> shapes = differentShapes(members);
                if (byField != null || !shapes.isEmpty()) {
                    out.add(new Several(keys.get(t), byField, shapes, EventType.DRAFT.equals(type.basis())));
                }
            }
            return out;
        }

        // The field of their own an event type's records split by: KindFields' first candidate over them alone, the
        // fields its conditions test (and the source type's, and the line format's) left out; named like a kind field
        // first.
        private ByField byField(final EventType type, final List<Integer> members) {
            final Set<String> tested = new LinkedHashSet<>();
            type.recognisedBy().forEach(way -> {
                way.when().forEach(c -> tested.add(c.field()));
                tested.addAll(way.names());
            });
            final String variantField = index.sample().variantField();
            final Predicate<String> left = field -> !tested.contains(field) && !field.equals(variantField)
                                                    && !onSourceType.test(field);
            final List<Map<String, Object>> views = new ArrayList<>();
            for (final int n : members) {
                final Map<String, Object> view = new LinkedHashMap<>();
                index.flat(n).forEach((field, value) -> {
                    if (left.test(field)) {
                        view.put(field, value);
                    }
                });
                views.add(view);
            }
            final List<KindFields.Candidate> candidates = KindFields.candidates(views).candidates().stream()
                    .filter(candidate -> candidate.values().size() >= 2)
                    .filter(candidate -> candidate.records() * 2L > members.size())
                    .sorted(Comparator.comparing((KindFields.Candidate candidate) -> !candidate.named()))
                    .toList();
            if (candidates.isEmpty()) {
                return null;
            }
            final String field = candidates.getFirst().field();
            final Map<String, Integer> counts = new HashMap<>();
            for (final int n : members) {
                final String value = index.text(n, field);
                if (value != null && !value.isBlank()) {
                    counts.merge(value.strip(), 1, Integer::sum);
                }
            }
            final Map<String, Integer> ordered = new LinkedHashMap<>();
            counts.entrySet().stream()
                    .sorted(Map.Entry.<String, Integer>comparingByValue().reversed()
                            .thenComparing(Map.Entry.comparingByKey()))
                    .forEach(entry -> ordered.put(entry.getKey(), entry.getValue()));
            return new ByField(field, ordered);
        }

        // An event type's records' shapes, by the fields they have, when two that count (a tenth of its records, and
        // two) share less than half their fields.
        private List<ShapeCount> differentShapes(final List<Integer> members) {
            final Map<Set<String>, Integer> byFields = new LinkedHashMap<>();
            for (final int n : members) {
                byFields.merge(new TreeSet<>(index.flat(n).keySet()), 1, Integer::sum);
            }
            final int least = Math.max(2, (int) Math.ceil(members.size() * SHAPE_SHARE));
            final List<Map.Entry<Set<String>, Integer>> counted = byFields.entrySet().stream()
                    .filter(entry -> entry.getValue() >= least)
                    .sorted(Map.Entry.<Set<String>, Integer>comparingByValue().reversed())
                    .toList();
            boolean different = false;
            for (int i = 0; i < counted.size() && !different; i++) {
                for (int j = i + 1; j < counted.size() && !different; j++) {
                    different = shared(counted.get(i).getKey(), counted.get(j).getKey()) < DIFFERENT_SHAPES;
                }
            }
            return different
                    ? counted.stream()
                    .map(entry -> new ShapeCount("fields:" + String.join(",", entry.getKey()), entry.getValue()))
                    .toList()
                    : List.of();
        }

        // The share of two sets of fields' union both have.
        private static double shared(final Set<String> one, final Set<String> two) {
            final Set<String> union = new LinkedHashSet<>(one);
            union.addAll(two);
            int both = 0;
            for (final String field : one) {
                if (two.contains(field)) {
                    both++;
                }
            }
            return union.isEmpty()
                    ? 1
                    : (double) both / union.size();
        }


        // --------------------------------------------------------------------------------


        // The records drop rules drop (sure), and may drop (possible: those too), and each rule's own, by its name.
        private record DropSets(BitSet sure, BitSet possible, List<Map.Entry<String, BitSet>> each) {

            // The rules that drop any of some records, in words.
            private String namesOver(final BitSet records) {
                final Set<String> names = new LinkedHashSet<>();
                each.forEach(rule -> {
                    if (rule.getValue().intersects(records)) {
                        names.add(rule.getKey());
                    }
                });
                return String.join(", ", names);
            }
        }
    }


    // --------------------------------------------------------------------------------


    /// A record of an event type, as the user is shown it when they ask about the event type.
    ///
    /// @param record The record's index in the scope's records (from 0).
    /// @param text   The record's text, shortened.
    /// @param values The values the event type's conditions test, by field, as read (shortened).
    public record Example(int record, String text, Map<String, String> values) {

        /// Copies the values given.
        public Example {
            values = Collections.unmodifiableMap(new LinkedHashMap<>(values));
        }

        /// @return It as JSON: `record`, `text` and `values` (left out when none).
        public Map<String, Object> toJson() {
            final Map<String, Object> out = new LinkedHashMap<>();
            out.put("record", record);
            out.put("text", text);
            if (!values.isEmpty()) {
                out.put("values", values);
            }
            return out;
        }
    }


    // --------------------------------------------------------------------------------


    /// What the draft writes, as far as the catalogue's check needs it: what every event writes in common (those
    /// fields aren't an event type's Data, its user is Authenticate's where an event type names no actor, and the
    /// elements its entries write below an action element are written for each event of that element), and
    /// the draft's own rules, whose fields an event type's rule starts from (the one taking most of its records), as
    /// the translation writes them ([stroom.ai.impl.tools.draft.CatalogueTranslation]).
    ///
    /// @param commonFields The fields the common entries read.
    /// @param commonUser   The field EventSource/User/Id is read from, or null.
    /// @param commonPaths  The paths the common entries write, below Event (`EventDetail/Authenticate/User/Id`).
    /// @param rules        The draft's own rules with conditions, in order.
    /// @param changeSides  The user's answers of which key of each old/new list holds the value before the change
    ///                     (kept with the build), by the list; none where none were given.
    /// @param drops        The build's mapping's own drop rules (`drop_when`, and events rules with `drop: true`):
    ///                     the uncatalogued records they drop are counted apart from those the catch-all writes as
    ///                     Unknown ([Uncatalogued#dropped]), and the records `drop_when` drops first are not an event
    ///                     type's ([Count#droppedFirst]). The catalogue's own drop rules aside (they are its event
    ///                     types with `drop: true`).
    public record Drafted(Set<String> commonFields,
                          String commonUser,
                          List<String> commonPaths,
                          List<Rule> rules,
                          Map<String, String> changeSides,
                          List<Drop> drops) {

        /// Nothing drafted.
        public static final Drafted NONE = new Drafted(Set.of(), null, List.of(), List.of(), Map.of(), List.of());

        /// Copies the parts.
        public Drafted {
            commonFields = Set.copyOf(Objects.requireNonNullElse(commonFields, Set.of()));
            commonPaths = List.copyOf(Objects.requireNonNullElse(commonPaths, List.of()));
            rules = List.copyOf(Objects.requireNonNullElse(rules, List.of()));
            changeSides = Map.copyOf(Objects.requireNonNullElse(changeSides, Map.of()));
            drops = List.copyOf(Objects.requireNonNullElse(drops, List.of()));
        }

        /// What the draft writes, with no drop rules of its own.
        ///
        /// @param commonFields The fields the common entries read.
        /// @param commonUser   The field EventSource/User/Id is read from, or null.
        /// @param commonPaths  The paths the common entries write, below Event.
        /// @param rules        The draft's own rules with conditions, in order.
        /// @param changeSides  The user's answers of which key of each old/new list holds the value before the
        ///                     change, by the list.
        public Drafted(final Set<String> commonFields,
                       final String commonUser,
                       final List<String> commonPaths,
                       final List<Rule> rules,
                       final Map<String, String> changeSides) {
            this(commonFields, commonUser, commonPaths, rules, changeSides, List.of());
        }

        /// @param sides The user's answers of which key of each old/new list holds the value before the change, by
        ///              the list ([stroom.ai.impl.tools.sample.NameValueLists#nestedName] for a list inside an
        ///              array's items).
        /// @return It with those answers, which the check's old/new lists follow as the draft does.
        public Drafted withChangeSides(final Map<String, String> sides) {
            return new Drafted(commonFields, commonUser, commonPaths, rules, sides, drops);
        }

        /// @param fields Fields read for every event elsewhere: by the feed's common module, which a source type
        ///               group's translation imports (the event time, say).
        /// @return It with those fields among the common entries' too, so no event type is told to account for them.
        public Drafted withCommonFields(final Set<String> fields) {
            final Set<String> all = new LinkedHashSet<>(commonFields);
            all.addAll(Objects.requireNonNullElse(fields, Set.of()));
            return new Drafted(all, commonUser, commonPaths, rules, changeSides, drops);
        }

        /// @param mapping Another mapping of the build (JSON; its latest, built or sent), or null.
        /// @return It with that mapping's drop rules too ([#dropsOf]), each once (by its conditions and where it
        /// runs).
        public Drafted withDropsOf(final Map<String, Object> mapping) {
            final List<Drop> all = new ArrayList<>(drops);
            for (final Drop drop : dropsOf(mapping)) {
                if (all.stream().noneMatch(one -> one.first() == drop.first() && one.when().equals(drop.when()))) {
                    all.add(drop);
                }
            }
            return new Drafted(commonFields, commonUser, commonPaths, rules, changeSides, all);
        }

        /// A mapping's own drop rules: each `drop_when` rule but those the catalogue's drop rules wrote (their
        /// reason [SourceNotes#DROPPED_REASON]'s: the catalogue holds them, as it now is), and each events rule with
        /// `drop: true`. A rule whose conditions don't read is left out.
        ///
        /// @param mapping A mapping (JSON), or null.
        /// @return Each rule, in the mapping's order.
        public static List<Drop> dropsOf(final Map<String, Object> mapping) {
            final Map<String, Object> json = NullSafe.map(mapping);
            final List<Drop> out = new ArrayList<>();
            for (final Map<String, Object> drop : JsonValues.maps(json.get("drop_when"))) {
                final String reason = ToolText.str(drop.get("reason"));
                if (!reason.startsWith(SourceNotes.DROPPED_REASON)) {
                    conditionsOf(drop).ifPresent(when -> out.add(new Drop("drop_when '" + reason + "'", true,
                            when)));
                }
            }
            for (final Map<String, Object> rule : JsonValues.maps(json.get("events"))) {
                if (JsonValues.truthy(rule.get("drop"))) {
                    conditionsOf(rule).ifPresent(when -> out.add(new Drop("rule '" + ToolText.str(rule.get("name"))
                                                                          + "' (drop: true)", false, when)));
                }
            }
            return out;
        }

        // A rule's conditions; empty when it has none or they don't read.
        private static Optional<List<Condition>> conditionsOf(final Map<String, Object> rule) {
            final List<Map<String, Object>> when = JsonValues.maps(rule.get("when"));
            if (when.isEmpty()) {
                return Optional.empty();
            }
            try {
                return Optional.of(when.stream().map(Condition::fromJson).toList());
            } catch (final IllegalArgumentException e) {
                return Optional.empty();
            }
        }

        /// @param mapping A draft's mapping (JSON): `common`, `events` and `drop_when`, or null.
        /// @return What it writes, and what it drops ([#dropsOf]).
        public static Drafted of(final Map<String, Object> mapping) {
            final Map<String, Object> json = NullSafe.map(mapping);
            final Set<String> fields = new LinkedHashSet<>();
            final List<String> commonPaths = new ArrayList<>();
            String user = null;
            for (final Map<String, Object> entry : JsonValues.maps(json.get("common"))) {
                commonPaths.add(ToolText.strip(String.valueOf(entry.get("path")), "/"));
                if (entry.get("field") instanceof final String field && !field.isBlank()) {
                    fields.add(field);
                    if ("EventSource/User/Id".equals(ToolText.strip(String.valueOf(entry.get("path")), "/"))) {
                        user = field;
                    }
                }
                JsonValues.strings(entry.get("any_of")).forEach(fields::add);
            }
            final List<String> heldJson = JsonValues.strings(json.get("json_fields"));
            final List<Rule> rules = new ArrayList<>();
            for (final Map<String, Object> rule : JsonValues.maps(json.get("events"))) {
                final List<Map<String, Object>> when = JsonValues.maps(rule.get("when"));
                if (when.isEmpty()) {
                    continue;
                }
                try {
                    final List<Condition> conditions = when.stream().map(Condition::fromJson).toList();
                    final List<String> paths = new ArrayList<>();
                    final Set<String> typed = new LinkedHashSet<>();
                    for (final Map<String, Object> entry : JsonValues.maps(rule.get("fields"))) {
                        final String path = ToolText.strip(String.valueOf(entry.get("path")), "/");
                        paths.add(path);
                        if (!isData(path)) {
                            typed.addAll(new Placement(entry).reads(heldJson));
                        }
                    }
                    rules.add(new Rule(conditions, paths, typed));
                } catch (final IllegalArgumentException e) {
                    // A rule whose conditions don't read takes no records here.
                }
            }
            return new Drafted(fields, user, commonPaths, rules, Map.of(), dropsOf(json));
        }

        /// @param mapping A mapping (JSON), or null.
        /// @return Whether it writes fields of the records: a common entry or an events rule's entry reading one
        /// (the build's own mapping the catalogue's checks then judge, not a fresh draft's).
        public static boolean writesFields(final Map<String, Object> mapping) {
            final Map<String, Object> json = NullSafe.map(mapping);
            final List<Map<String, Object>> entries = new ArrayList<>(JsonValues.maps(json.get("common")));
            JsonValues.maps(json.get("events")).forEach(rule -> entries.addAll(JsonValues.maps(rule.get("fields"))));
            return entries.stream().anyMatch(entry -> !new Placement(entry).reads().isEmpty());
        }

        // Whether an entry's path is Data: the Data element itself, at any depth.
        private static boolean isData(final String path) {
            return "Data".equals(path) || path.endsWith("/Data");
        }


        // --------------------------------------------------------------------------------


        /// One of the draft's own rules.
        ///
        /// @param when  Its conditions.
        /// @param paths The paths its fields write, below Event.
        /// @param typed The fields its entries read into elements other than Data: typed by the rule an event type's
        ///              translation starts from (otherwise extracted fields the rule wrote at their elements would
        ///              be counted as Data).
        public record Rule(List<Condition> when, List<String> paths, Set<String> typed) {

            /// Copies the parts.
            public Rule {
                when = List.copyOf(when);
                paths = List.copyOf(paths);
                typed = Set.copyOf(Objects.requireNonNullElse(typed, Set.of()));
            }
        }


        // --------------------------------------------------------------------------------


        /// One of the build's mapping's own drop rules.
        ///
        /// @param name  It in words: `drop_when 'heartbeats'`, `rule 'noise' (drop: true)`.
        /// @param first True for a `drop_when` rule, which drops records before any event rule takes them; false for
        ///              an events rule with `drop: true`, which a draft from the catalogue puts after the event types'
        ///              rules, so it drops only uncatalogued records.
        /// @param when  Its conditions.
        public record Drop(String name, boolean first, List<Condition> when) {

            /// Copies the list.
            public Drop {
                when = List.copyOf(when);
            }
        }
    }


    // --------------------------------------------------------------------------------


    // What processing's cut does to a condition (HeldCut's kinds): the field cut (the held one, or its own), the
    // records it is cut or near the cut on, of them those where the condition goes otherwise than read whole, and
    // whether it holds on them as cut.
    private record CutFound(String kind, String held, int records, int decided, boolean holdsOnCut) {

    }


    // --------------------------------------------------------------------------------


    /// A catalogue with its unneeded conditions on the source type field stripped
    /// ([#withoutRedundantSourceTypeConditions]).
    ///
    /// @param catalogue The catalogue, as stripped.
    /// @param said      What was stripped, one entry per event type; none where nothing was.
    public record Stripped(Catalogue catalogue, List<String> said) {

        /// Copies the list.
        public Stripped {
            said = List.copyOf(said);
        }
    }

    // Whether a way needs its conditions on the source type field: the way without them, and what is said of them.
    private record SourceTypeNeed(boolean redundant, Way without, String said) {

    }
}

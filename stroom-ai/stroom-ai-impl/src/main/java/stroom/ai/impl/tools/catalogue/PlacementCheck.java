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

import stroom.ai.impl.tools.IpAddresses;
import stroom.ai.impl.tools.JsonValues;
import stroom.ai.impl.tools.ToolText;
import stroom.ai.impl.tools.catalogue.CatalogueCheckResult.DataToAccount;
import stroom.ai.impl.tools.catalogue.CatalogueCheckResult.Typing;
import stroom.ai.impl.tools.draft.LocalCheck;
import stroom.ai.impl.tools.draft.VendorCode;
import stroom.ai.impl.tools.generation.Condition;
import stroom.ai.impl.tools.generation.Extraction;
import stroom.ai.impl.tools.generation.FieldMapping;
import stroom.ai.impl.tools.generation.ListItems;
import stroom.ai.impl.tools.generation.MappingError;
import stroom.ai.impl.tools.generation.MappingFacts;
import stroom.ai.impl.tools.generation.MappingValidationException;
import stroom.ai.impl.tools.generation.Pairs;
import stroom.ai.impl.tools.generation.TranslationMapping;
import stroom.ai.impl.tools.generation.XPathText;
import stroom.ai.impl.tools.sample.BinaryText;
import stroom.ai.impl.tools.sample.HeldText;
import stroom.ai.impl.tools.sample.JsonFieldNames;
import stroom.ai.impl.tools.sample.NameValueLists;
import stroom.ai.impl.tools.sample.NameValueLists.ChangeList;
import stroom.ai.impl.tools.sample.NameValueLists.NameValueList;
import stroom.ai.impl.tools.sample.SampleProfiler;
import stroom.ai.impl.tools.sample.TimePatterns;
import stroom.ai.impl.tools.sample.ToolJson;
import stroom.ai.impl.tools.validation.CloseMatches;
import stroom.ai.impl.tools.validation.EventSchema;
import stroom.ai.impl.tools.validation.EventSchema.Child;
import stroom.util.shared.NullSafe;

import org.w3c.dom.Element;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.BitSet;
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
import java.util.function.Function;
import java.util.function.Predicate;
import java.util.function.UnaryOperator;
import java.util.regex.Pattern;
import java.util.stream.Collectors;

/// The checks of an event type's typed placements ([Placement]) against the schema and the records, as the
/// catalogue reads them, and what the schema requires of its action element:
///
/// * **Problems** (refused where the proposals bring them): a path the schema hasn't below the action element (with
///   what it allows there), one under Data, one that holds elements rather than a value; a field no record has, with
///   the record fields it may have meant (by its last name, then by spelling); a field holding several values in a
///   record placed where one goes, without `repeat` or `for_each`, or a `for_each` writing an element the schema has
///   once; values that, converted as the translation converts them (transform, map, default, time_format), the
///   element's type, values or pattern refuse, named with the fix; a pair of a list that isn't a name/value list
///   ([NameValueLists]) or has no pair of its name (naming those it has), and a for_each group over a name/value list
///   (each setting would be one element, its value in an element meaning something else); a change on an action element
///   with no Before and After, of a list that isn't an old/new list ([NameValueLists#changes(java.util.Collection)]),
///   with keys that aren't its items', or no property of its name, and a for_each group over an old/new list (its path
///   checked in both snapshots, its values both sides'); an actor that isn't a field of the records: one no record has,
///   or an object holding fields of its own (naming them).
/// * **Not checked** (said, never refused): the values of a placement read by an xpath or a lookup, which only the
///   translation reads; its path, and a lookup's key field, are checked as the others are.
/// * **Unplaced** (refuses confirmation, never proposals): an element the schema requires of the action element (or
///   of an element placed below it) that nothing the catalogue gives writes, e.g. Update/After, Send/Destination,
///   the object View needs: derived from the schema, element by element.
/// * **Typing**: how many fields its records' events type and keep as Data, and the Data fields the agent hasn't
///   accounted for yet, placed or kept as Data with why ([CatalogueCheckResult.DataToAccount]): listed with the
///   schema's elements, never refused.
///
/// The values are converted here as [stroom.ai.impl.tools.generation.XPathText#transformExpression] writes each
/// transform in the XSLT.
final class PlacementCheck {

    private static final String EVENT_DETAIL = "EventDetail/";
    private static final String DATA = "Data";
    private static final String SYSTEM = "System";
    private static final String UNKNOWN = "Unknown";
    private static final String IP_ADDRESS = "/IPAddress";
    // The most distinct values a placement's check reads, and names when they fail.
    private static final int VALUES_READ = 2_000;
    private static final int SHOWN = 3;
    private static final int LEAVES_SHOWN = 8;
    // The most of a choice's members named where an element required below one of them is left empty.
    private static final int CHOICES_SHOWN = 20;
    // What could be typed: the longest example, the most groups of the schema's elements, and the most elements in
    // one (every Data field is listed: the result shown cuts a long list, CatalogueCheckResult.DataToAccount).
    private static final int EXAMPLE_LENGTH = 30;
    private static final int HOMES_SHOWN = 14;
    // The most elements said for one nested in another (a Source's Device).
    private static final int NESTED_LEAVES_SHOWN = 8;
    private static final String BOOLEAN = "boolean";
    private static final List<String> BOOLEAN_VALUES = List.of("true", "false");
    // How deep the elements below an object are said in check.objects_all.
    private static final int OBJECT_DEPTH = 3;
    // EventSource's objects listed (those partly written first), and the most leaves of each.
    private static final int SOURCE_GROUPS = 4;
    private static final int SOURCE_LEAVES_SHOWN = 8;
    // The most of an item's keys named, and the most arrays of objects kept as Data listed.
    private static final int ITEM_KEYS_SHOWN = 6;
    private static final int ARRAYS_SHOWN = 4;
    private static final List<String> PREFERRED_LEAVES = List.of("Id", "Name", "EmailAddress", "Path", "Title",
            "HostName", "IPAddress");
    private static final Pattern DATE_TIME = Pattern.compile(
            "-?\\d{4,}-\\d{2}-\\d{2}T\\d{2}:\\d{2}:\\d{2}(\\.\\d+)?(Z|[+-]\\d{2}:\\d{2})?");
    private static final Pattern INTEGER = Pattern.compile("[+-]?\\d+");
    private static final Pattern DECIMAL = Pattern.compile("[+-]?(\\d+(\\.\\d*)?|\\.\\d+)");
    private static final Set<String> INTEGER_TYPES = Set.of("integer", "int", "long", "short", "byte",
            "nonNegativeInteger", "positiveInteger", "nonPositiveInteger", "negativeInteger", "unsignedInt",
            "unsignedLong", "unsignedShort", "unsignedByte");
    private static final Set<String> NON_NEGATIVE = Set.of("nonNegativeInteger", "positiveInteger", "unsignedInt",
            "unsignedLong", "unsignedShort", "unsignedByte");
    private static final Set<String> DECIMAL_TYPES = Set.of("decimal", "double", "float");
    private static final Pattern STRIP_DOMAIN_BACKSLASH = Pattern.compile("^[^\\\\]*\\\\");
    private static final Pattern STRIP_DOMAIN_AT = Pattern.compile("@.*$");
    private static final Pattern DOMAIN = Pattern.compile("^(?:([^\\\\]*)\\\\.*|[^@]*@(.*))$");
    private static final Pattern NOT_DIGIT = Pattern.compile("[^0-9]");
    private static final Pattern CONTROL = Pattern.compile("\\p{Cc}\\[[0-9;]*[A-Za-z]|[\\p{Cc}&&[^\\t\\n\\r]]");
    private static final Pattern ESCAPED = Pattern.compile("\\\\([\"\\\\])");
    private static final Pattern SPACES = Pattern.compile("\\s+");

    private final EventSchema schema;
    // Each action element's objects with their leaves (check.objects_all), worked out once per action element.
    private final Map<String, Map<String, String>> objectLinesByDetail = new HashMap<>();
    private final RecordIndex index;
    private final UnaryOperator<String> missing;
    private final Set<String> common;
    private final String commonUser;
    private final List<String> commonPaths;
    private final Set<String> nil;
    private final Catalogue catalogue;
    private final List<CatalogueCheck.Drafted.Rule> rules;
    private final Function<List<Condition>, BitSet> recognises;
    private List<BitSet> byRule;
    // Each list field told a name/value list (or not), over every record holding it.
    private final Map<String, Optional<NameValueList>> nameValueLists = new HashMap<>();
    // Each list field told an old/new list (or not), over every record holding it; a list inside an array's items by
    // the array and its key.
    private final Map<List<String>, Optional<ChangeList>> changeLists = new HashMap<>();
    // The user's answers of which key of each old/new list holds the value before the change, by the list.
    private final Map<String, String> changeSides;
    private final FieldNameNotes nameNotes;

    /// @param schema    The event-logging schema.
    /// @param index     The scope's records.
    /// @param missing   Why a field no record has is refused, with the fields it may have meant.
    /// @param catalogue The catalogue the event types are of.
    /// @param drafted    What the draft writes: in common, and its own rules.
    /// @param recognises The records conditions recognise, as the check evaluates them.
    PlacementCheck(final EventSchema schema,
                   final RecordIndex index,
                   final UnaryOperator<String> missing,
                   final Catalogue catalogue,
                   final CatalogueCheck.Drafted drafted,
                   final Function<List<Condition>, BitSet> recognises) {
        this.schema = schema;
        this.index = index;
        this.missing = missing;
        this.catalogue = catalogue;
        this.rules = drafted.rules();
        this.changeSides = drafted.changeSides();
        this.recognises = recognises;
        this.nameNotes = new FieldNameNotes(schema);
        final TranslationMapping reading = index.sample().reading();
        this.common = new HashSet<>(drafted.commonFields());
        final List<String> paths = new ArrayList<>(drafted.commonPaths());
        String user = drafted.commonUser();
        for (final FieldMapping entry : NullSafe.list(reading.common())) {
            paths.add(ToolText.strip(entry.path(), "/"));
            if (entry.field() != null) {
                this.common.add(entry.field());
                if (user == null && "EventSource/User/Id".equals(ToolText.strip(entry.path(), "/"))) {
                    user = entry.field();
                }
            }
            this.common.addAll(NullSafe.list(entry.anyOf()));
        }
        this.commonUser = user;
        this.commonPaths = List.copyOf(paths);
        this.nil = new HashSet<>(NullSafe.list(reading.nilValues()));
    }

    /// @param type       An event type.
    /// @param recognised The records it recognises.
    /// @return Its placements' problems, the schema's required elements nothing writes, what isn't checked, and its
    /// typing.
    Checked check(final EventType type, final BitSet recognised) {
        final List<String> problems = new ArrayList<>();
        final List<String> unplaced = new ArrayList<>();
        final List<String> notChecked = new ArrayList<>();
        final String detail = detail(type);
        if (detail == null || type.drop()) {
            return new Checked(problems, unplaced, notChecked, null, List.of());
        }
        final String label = "event type " + type.typeId();
        final Map<String, String> fill = new LinkedHashMap<>();
        final List<String> written = new ArrayList<>();
        // What is written in EventSource, from the root: the common entries', the placements' there, the draft's.
        final Set<String> sourceWritten = new LinkedHashSet<>();
        for (final Placement given : type.allPlacements()) {
            final boolean implied = !type.placements().contains(given);
            final Placement placement = implied
                    ? impliedLeaf(type, given)
                    : given;
            if (placement == null) {
                // affected_as isn't an object under the element: the meaning's check says so.
                continue;
            }
            final String said = label + ": " + (implied
                    ? "affected " + given.field() + " (" + given.path() + ")"
                    : "placement '" + placement.path() + "'");
            final int before = problems.size();
            placementProblems(said, detail, placement, recognised, problems);
            if (problems.size() == before) {
                emptyProblem(type, placement, recognised).ifPresent(problem -> problems.add(said + ": " + problem));
            }
            if (problems.size() == before && placement.readElsewhere()) {
                notChecked.add(said + ": its values aren't checked here (read by an xpath or a lookup, which only "
                               + "the translation reads); its path is checked");
            }
            if (problems.size() == before || implied) {
                written.addAll(placement.writes(detail));
                if (placement.inEventSource()) {
                    sourceWritten.addAll(placement.writesFromRoot(detail));
                }
            }
            if (placement.field() != null && recognised.cardinality() > 0) {
                fill.put(placement.field(), filled(placement.field(), recognised) + " of "
                                            + recognised.cardinality());
            } else if (placement.pair() != null && recognised.cardinality() > 0) {
                fill.put(pairFillKey(placement.pair()), pairFilled(placement, recognised) + " of "
                                                        + recognised.cardinality());
            } else if (placement.group() && recognised.cardinality() > 0 && groupList(placement) != null) {
                fill.put(groupList(placement), groupFilled(groupList(placement), recognised) + " of "
                                               + recognised.cardinality());
            }
        }
        actorProblem(type, recognised).ifPresent(problem -> problems.add(label + ": " + problem));
        keptProblems(type).forEach(problem -> problems.add(label + ": " + problem));
        written.addAll(givenElsewhere(type, detail));
        written.addAll(drafted(detail, recognised));
        commonPaths.stream().filter(path -> path.startsWith(Placement.EVENT_SOURCE)).forEach(sourceWritten::add);
        draftedFromRoot(recognised).stream()
                .filter(path -> path.startsWith(Placement.EVENT_SOURCE))
                .forEach(sourceWritten::add);
        unplaced.addAll(required(label, detail, written));
        final List<String> worthALook = new ArrayList<>();
        final Typing typing = typing(type, detail, recognised, fill, written, sourceWritten, worthALook);
        return new Checked(problems, unplaced, notChecked, typing, worthALook);
    }

    // The action element, as the translation writes it; null for none, Unknown, or one the schema hasn't.
    private String detail(final EventType type) {
        if (NullSafe.isBlankString(type.eventDetail())) {
            return null;
        }
        final String detail = ToolText.strip(type.eventDetail().strip(), "/");
        if (detail.isEmpty() || UNKNOWN.equals(detail)) {
            return null;
        }
        try {
            schema.resolve(EVENT_DETAIL + detail);
        } catch (final IllegalArgumentException e) {
            return null;
        }
        return detail;
    }

    // affected and affected_as as a placement at the leaf the translation writes; null where it isn't one.
    private Placement impliedLeaf(final EventType type, final Placement implied) {
        final String leaf = EventMeaning.affected(schema, "", type.eventDetail(), type.affectedAs()).path();
        return leaf == null
                ? null
                : Placement.affected(implied.field(), leaf);
    }

    // What the translation writes below the action element besides the placements: the Action, the outcome, the
    // user authenticating (who acted, else the common user), the common entries written below it, and the Data left
    // over.
    private List<String> givenElsewhere(final EventType type, final String detail) {
        final List<String> out = new ArrayList<>();
        out.add(DATA);
        if (NullSafe.isNonBlankString(type.action())) {
            out.add("Action");
        }
        if (NullSafe.isNonBlankString(type.success())) {
            out.add("Outcome/Success");
        }
        final String user = NullSafe.isNonBlankString(type.actor())
                ? type.actor()
                : commonUser;
        if ("Authenticate".equals(detail) && user != null) {
            out.add("User/Id");
        }
        final String prefix = EVENT_DETAIL + detail + "/";
        commonPaths.stream()
                .filter(path -> path.startsWith(prefix))
                .map(path -> path.substring(prefix.length()))
                .forEach(out::add);
        return out;
    }

    // What the draft's own rule taking most of the type's records (each record the first rule's that takes it)
    // writes below the action element: the translation's rule starts from its fields.
    private List<String> drafted(final String detail, final BitSet recognised) {
        final String prefix = EVENT_DETAIL + detail + "/";
        return draftedFromRoot(recognised).stream()
                .filter(path -> path.startsWith(prefix))
                .map(path -> path.substring(prefix.length()))
                .toList();
    }

    // The paths, from the root, the draft's own rule taking most of the records writes.
    private List<String> draftedFromRoot(final BitSet recognised) {
        final CatalogueCheck.Drafted.Rule rule = draftedRule(recognised);
        return rule == null
                ? List.of()
                : rule.paths();
    }

    // The draft's own rule taking most of the records (each record the first rule's that takes it), or null.
    private CatalogueCheck.Drafted.Rule draftedRule(final BitSet recognised) {
        if (rules.isEmpty() || recognised.isEmpty()) {
            return null;
        }
        if (byRule == null) {
            byRule = rules.stream().map(rule -> recognises.apply(rule.when())).toList();
        }
        final int[] taken = new int[rules.size()];
        for (int n = recognised.nextSetBit(0); n >= 0; n = recognised.nextSetBit(n + 1)) {
            for (int r = 0; r < rules.size(); r++) {
                if (byRule.get(r).get(n)) {
                    taken[r]++;
                    break;
                }
            }
        }
        int best = -1;
        for (int r = 0; r < rules.size(); r++) {
            if (taken[r] > 0 && (best < 0 || taken[r] > taken[best])) {
                best = r;
            }
        }
        return best < 0
                ? null
                : rules.get(best);
    }

    // --------------------------------------------------------------------------------
    // One placement


    private void placementProblems(final String said,
                                   final String detail,
                                   final Placement placement,
                                   final BitSet recognised,
                                   final List<String> problems) {
        // A path in EventSource is read from the event's root; the others below the action element.
        final boolean source = placement.inEventSource();
        final String base = source
                ? ""
                : EVENT_DETAIL + detail + "/";
        final String given = source
                ? placement.path()
                : placement.pathBelow(detail);
        if (given == null || given.isEmpty()) {
            problems.add(said + ": its path is below its action element, " + detail + " (e.g. 'Email/Subject', "
                         + "or 'EventDetail/" + detail + "/Email/Subject'), or in EventSource (e.g. "
                         + "'EventSource/Client/Name')");
            return;
        }
        if (placement.snapshots()) {
            if (source || !schema.hasPath(base + "After")) {
                problems.add(said + ": change writes the Before and After snapshots of an Update, which " + detail
                             + " hasn't: read a property's new value by its name with pair, e.g. {path: "
                             + "'<element>', pair: {list: '<list>', name: '<name>', value_key: '<the key of the new "
                             + "value>'}}");
                return;
            }
            if (!recognised.isEmpty()) {
                final String changeProblem = changeProblem(placement);
                if (changeProblem != null) {
                    problems.add(said + ": " + changeProblem);
                    return;
                }
            }
        }
        // A change's values are checked where they go in After (Before has the same elements).
        final String below = placement.snapshots()
                ? "After/" + placement.snapshotPath(detail)
                : given;
        if (placement.pair() != null && !recognised.isEmpty()) {
            // No sampled record of it: its pair's list can't be looked for here (its form is checked).
            final String pairProblem = pairProblem(placement);
            if (pairProblem != null) {
                problems.add(said + ": " + pairProblem);
                return;
            }
        }
        if (placement.eventSourceData()) {
            // A Data of an element of EventSource (a logger's name at EventSource/System/Data): one field kept there,
            // any value.
            final String problem = sourceDataProblem(placement);
            if (problem != null) {
                problems.add(said + ": " + problem);
                return;
            }
        }
        final String form = formProblem(completed(placement), detail);
        if (form != null) {
            problems.add(said + ": " + form);
            return;
        }
        final Map<String, Child> leaves = new LinkedHashMap<>();
        // A Data in EventSource is checked above; it takes any value.
        final List<String> paths;
        if (placement.eventSourceData()) {
            paths = List.of();
        } else if (source) {
            paths = placement.writesFromRoot(detail);
        } else {
            paths = placement.writes(detail);
        }
        for (final String path : paths) {
            final String problem = pathProblem(base, path, leaves);
            if (problem != null) {
                problems.add(said + ": " + problem);
                return;
            }
            if (source && commonPaths.contains(path) && !recognised.isEmpty()) {
                // The rule's entry would take the common entry's place for this event type's records only: refused,
                // so what every event gives there is changed in one place, the common entry. Not for an event type no
                // sampled record has (kept from the documentation): its own reading there is its rule's, as the
                // common entry's may read a field its records haven't.
                problems.add(said + ": the common entries already write " + path + " for every event: leave it to "
                             + "them (or change the common entry), or place the field at another element of "
                             + "EventSource");
                return;
            }
        }
        // The group's own element must repeat in its parent: one higher up that repeats (Payload/Email for
        // Payload/Email/From) would make each item another of it, not another From.
        if (placement.group() && !schema.repeatsInPlace(base + below)) {
            problems.add(said + ": for_each writes " + below + " once per item, but the schema has one " + below
                         + " in an event: put the group on an element that repeats (e.g. Email/To), or place one "
                         + "value, or leave the field as Data");
            return;
        }
        if (recognised.isEmpty()) {
            // No sampled record of it (one from documentation): its fields can't be looked for here.
            return;
        }
        boolean inputsOk = true;
        for (final String input : placement.inputs()) {
            if (!index.untold(input) && !index.anyHas(input)) {
                problems.add(said + ": " + nearest(input));
                inputsOk = false;
            }
        }
        if (!inputsOk) {
            return;
        }
        if (placement.group()) {
            final String pairs = groupOfPairsProblem(below, placement);
            if (pairs != null) {
                problems.add(said + ": " + pairs);
                return;
            }
            final String items = groupItemsProblem(below, placement, recognised);
            if (items != null) {
                problems.add(said + ": " + items);
                return;
            }
            final String changes = groupChangeListProblem(below, placement);
            if (changes != null) {
                problems.add(said + ": " + changes);
                return;
            }
        } else {
            final String items = itemsProblem(below, placement, recognised);
            if (items != null) {
                problems.add(said + ": " + items);
                return;
            }
            final String repeated = repetitionProblem(base, below, placement, recognised);
            if (repeated != null) {
                problems.add(said + ": " + repeated);
                return;
            }
        }
        valueProblems(said, base, below, completed(placement), recognised, leaves).ifPresent(problems::add);
    }

    // A placement whose field none of the event type's records hold (other event types' records may): it writes nothing
    // for any of them, so it is refused. Its default written instead, a field whose values can't be told here, one its
    // records hold empty (a reason only failures give, such as a resultReason), and an event type with a way no sampled
    // record takes (that way's records, unseen, may hold it, such as a session end) aside.
    private Optional<String> emptyProblem(final EventType type, final Placement placement, final BitSet recognised) {
        final String field = placement.field();
        if (field == null || recognised.isEmpty() || placement.entry().get("default") != null || index.untold(field)
            || !index.anyHas(field) || held(field, recognised)
            || type.recognisedBy().stream().anyMatch(way -> recognises.apply(way.when()).isEmpty())) {
            return Optional.empty();
        }
        return Optional.of(field + " fills 0 of its " + recognised.cardinality() + " records in the sample, so it "
                           + "writes nothing for any of them: place a field its records hold, or leave it out");
    }

    // Whether any of the records given holds the field, empty or not.
    private boolean held(final String field, final BitSet recognised) {
        final List<List<String>> values = index.values(field);
        for (int n = recognised.nextSetBit(0); n >= 0; n = recognised.nextSetBit(n + 1)) {
            if (!values.get(n).isEmpty()) {
                return true;
            }
        }
        return false;
    }

    // The mapping's own reading of the entry (its for_each form, its conversions); null when it reads.
    private static String formProblem(final Placement placement, final String detail) {
        try {
            FieldMapping.fromJson(placement.mappingEntry(detail));
            return null;
        } catch (final MappingValidationException e) {
            final List<String> said = new ArrayList<>();
            for (final MappingError error : e.errors()) {
                said.add((error.dotted().isEmpty()
                        ? ""
                        : error.dotted() + ": ") + error.message().replaceFirst("^Value error, ", ""));
            }
            return String.join("; ", said);
        } catch (final IllegalArgumentException e) {
            return e.getMessage();
        }
    }

    // Why a placement at a Data of an element of EventSource isn't one; null when it is: the schema gives that
    // element a Data (EventSource/System/Data in 4.1.0, not 3.5.2), and it reads one field of the records, the Data
    // named after it.
    private String sourceDataProblem(final Placement placement) {
        final String path = placement.path();
        final List<Child> chain;
        try {
            chain = schema.resolve(path);
        } catch (final IllegalArgumentException e) {
            return e.getMessage();
        }
        if (chain.stream().limit(chain.size() - 1).anyMatch(child -> DATA.equals(child.name()))) {
            return path + " is inside a Data: place the field at the Data of an element of EventSource (e.g. "
                   + "EventSource/System/Data)";
        }
        if (placement.field() == null) {
            return "a Data in EventSource keeps one field of the records, named after it: give field (and no value, "
                   + "xpath, lookup, pair or change)";
        }
        return null;
    }

    // A path below the base (the action element's, or the root for EventSource's) the schema has, to a leaf, not
    // under Data; null when it is one.
    private String pathProblem(final String base, final String path, final Map<String, Child> leaves) {
        final String full = base + path;
        final List<Child> chain;
        try {
            chain = schema.resolve(full);
        } catch (final IllegalArgumentException e) {
            return e.getMessage();
        }
        if (chain.stream().anyMatch(child -> DATA.equals(child.name()))) {
            return path + " is Data: a placement types a field, and the fields no placement takes are kept as Data "
                   + "anyway; place it at a typed element, or leave it out";
        }
        final Element decl = chain.getLast().decl();
        if (!schema.isLeaf(decl)) {
            final List<String> names = new ArrayList<>();
            leafNames(decl, path, 2, names);
            // The leaves a value most often goes in first.
            names.sort(Comparator.comparingInt(name -> PREFERRED_LEAVES.contains(name.substring(
                    name.lastIndexOf('/') + 1))
                    ? 0
                    : 1));
            return path + " holds elements, not a value: name its leaf, one of " + String.join(", ",
                    names.subList(0, Math.min(LEAVES_SHOWN, names.size())));
        }
        leaves.put(path, chain.getLast());
        return null;
    }

    private void leafNames(final Element decl, final String at, final int depth, final List<String> out) {
        for (final Child child : schema.children(decl)) {
            if (DATA.equals(child.name()) || "Meta".equals(child.name())) {
                continue;
            }
            if (schema.isLeaf(child.decl())) {
                out.add(at + "/" + child.name());
            } else if (depth > 1) {
                leafNames(child.decl(), at + "/" + child.name(), depth - 1, out);
            }
        }
    }

    // An actor that isn't a field of the records (as classify_kinds refuses it; an object of the records such as
    // initiatedBy.user, recorded unchecked, would leave the draft writing the common user in its place): refused, with
    // the fields it may have meant. Unchecked for an event type with no sampled record, and for a field the records'
    // reading can't tell here, as a placement's field is.
    private Optional<String> actorProblem(final EventType type, final BitSet recognised) {
        final String actor = NullSafe.isNonBlankString(type.actor())
                ? type.actor().strip()
                : null;
        if (actor == null || recognised.isEmpty() || index.untold(actor)) {
            return Optional.empty();
        }
        // An object, as the records' flat view spells its fields (initiatedBy.user.id).
        final List<String> inside = new ArrayList<>();
        if (!index.fieldNames().contains(actor) && !index.extractedHeldNames().contains(actor)) {
            index.fieldNames().stream().filter(name -> name.startsWith(actor + ".")).forEach(inside::add);
        }
        if (!inside.isEmpty()) {
            return Optional.of("actor '" + actor + "' holds fields of its own, not who acted: name the one that "
                               + "is (" + String.join(", ", inside) + ")");
        }
        // Objects as read: a list of things, each with keys of its own.
        if (itemKeys(actor, recognised, false) != null) {
            return Optional.of("actor '" + actor + "' holds items with fields of their own, not who acted: name the "
                               + "field of the records that is");
        }
        return index.anyHas(actor)
                ? Optional.empty()
                : Optional.of("actor '" + actor + "': " + nearest(actor));
    }

    // A field no record has, with the record fields it may have meant: by its last name, else by spelling.
    private String nearest(final String field) {
        final String said = missing.apply(field);
        if (said.contains("(the records have")) {
            return said;
        }
        final List<String> close = CloseMatches.closeMatches(field, index.fieldNames(), SHOWN,
                CloseMatches.DEFAULT_CUTOFF);
        return close.isEmpty()
                ? said
                : said.replace(": name a field", " (the records have " + String.join(", ", close) + "): name a "
                                                 + "field");
    }

    // A field whose values are items with fields of their own (objects, as the records read them) placed at a
    // leaf: why it is refused, or null. An array of {Name, Value} placed at Configuration/Name would write each item
    // as its key and value run together ("NameFW to personal").
    private String itemsProblem(final String below, final Placement placement, final BitSet recognised) {
        final String field = placement.field();
        if (field == null) {
            return null;
        }
        final ItemKeys found = itemKeys(field, recognised, false);
        if (found == null) {
            return null;
        }
        final Optional<ChangeList> changes = changeList(field);
        if (changes.isPresent()) {
            return field + " is an old/new list (" + namesSaid(changes.get().names()) + "): " + below + " takes one "
                   + "value, so each property's name and values would be written run together: read the property "
                   + "whose name means " + below + " by its name, " + changeExample(field, changes.get(), below);
        }
        final Optional<NameValueList> pairs = nameValueList(field);
        if (pairs.isPresent()) {
            return field + " is a name/value list (" + namesSaid(pairs.get().names()) + "): " + below + " takes one "
                   + "value, so each pair would be written as its name and value run together: read the pair whose "
                   + "name means " + below + " by its name, e.g. {path: '" + below + "', pair: {list: '" + field
                   + "', name: '" + pairs.get().names().keySet().iterator().next() + "'}}, or leave it as Data (a "
                   + "Data per pair, each named by its pair's name)";
        }
        final Map<?, ?> first = found.first();
        final List<String> named = found.keys();
        final int slash = below.lastIndexOf('/');
        final String parent = slash < 0
                ? below
                : below.substring(0, slash);
        final String leaf = below.substring(slash + 1);
        final String key = String.valueOf(first.keySet().iterator().next());
        final String other = named.stream().filter(name -> !name.equals(key)).findFirst().orElse(key);
        final String group = "{path: '" + parent + "', for_each: {array: '" + field + "'}, fields: [{path: '" + leaf
                             + "', field: '" + key + "'}, ...]}";
        final String pick = jsonXpath(field, key, ToolText.str(first.get(key)), other);
        return field + "'s items have fields of their own (" + cappedTo(named, ITEM_KEYS_SHOWN) + "): " + below
               + " takes one value, so each item would be written as its fields' text run together: give a for_each "
               + "group with fields, e.g. " + group + ", or an xpath picking one item" + (pick == null
                ? " (e.g. the item whose " + key + " is '" + ToolText.str(first.get(key)) + "')"
                : ", e.g. {path: '" + below + "', xpath: \"" + pick + "\"}") + ", or leave it as Data";
    }

    // A group's field reading its item whole (item: true) where the group's items are objects with fields of their
    // own: why it is refused, or null. With the leaf placement refused, an agent may write
    // {path: 'Configuration', for_each: {array: 'event.Parameters'}, fields: [{path: 'Name', item: true}]}, which
    // writes each {Name, Value} item to Configuration/Name as its fields' text run together again.
    private String groupItemsProblem(final String below, final Placement placement, final BitSet recognised) {
        final Map<String, Object> entry = placement.entry();
        final Object array = JsonValues.mapOrEmpty(entry.get(Placement.FOR_EACH)).get("array");
        if (!(array instanceof final String field) || field.isBlank()) {
            return null;
        }
        final List<String> whole = JsonValues.maps(entry.get(Placement.FIELDS)).stream()
                .filter(PlacementCheck::readsItemWhole)
                .map(inner -> ToolText.strip(ToolText.str(inner.get(Placement.PATH)).strip(), "/"))
                .toList();
        if (whole.isEmpty()) {
            return null;
        }
        final ItemKeys found = itemKeys(field, recognised, true);
        if (found == null) {
            return null;
        }
        final String leaf = whole.getFirst();
        final String at = leaf.isEmpty()
                ? below
                : below + "/" + leaf;
        final String key = keyFor(leaf, found.keys());
        return field + "'s items have fields of their own (" + cappedTo(found.keys(), ITEM_KEYS_SHOWN) + "): "
               + "{path: '" + leaf + "', item: true} writes each item whole at " + at + ", its fields' text run "
               + "together: read a key of the item instead, e.g. {path: '" + leaf + "', field: '" + key + "'}, a "
               + "field of the group for each key an element of the schema means, or leave the rest as Data";
    }

    // A group's field writing its item's old/new list whole at a typed element (a key read with field, or a group over
    // it): why it is refused, or null. The list's properties go to Data per property of each snapshot's object whatever
    // the placement says, so only one read by its name is typed; at Data the list is written per property, as the draft
    // writes a list read whole as Data.
    private String groupChangeListProblem(final String below, final Placement placement) {
        final Object array = JsonValues.mapOrEmpty(placement.entry().get(Placement.FOR_EACH)).get("array");
        if (!(array instanceof final String field) || field.isBlank()) {
            return null;
        }
        for (final Map<String, Object> inner : JsonValues.maps(placement.entry().get(Placement.FIELDS))) {
            final String leaf = ToolText.strip(ToolText.str(inner.get(Placement.PATH)).strip(), "/");
            final Object forEach = JsonValues.mapOrEmpty(inner.get(Placement.FOR_EACH)).get("array");
            final Object key = forEach instanceof String
                    ? forEach
                    : inner.containsKey(Placement.CHANGE) || inner.containsKey(Placement.PAIR)
                            ? null
                            : inner.get(Placement.FIELD);
            if (!(key instanceof final String list) || DATA.equals(leaf) || leaf.endsWith("/" + DATA)) {
                continue;
            }
            final Optional<ChangeList> changes = nestedChangeList(field, list);
            if (changes.isPresent()) {
                return "each item's " + list + " is an old/new list (" + namesSaid(changes.get().names()) + "): "
                       + below + "/" + leaf + " takes one value, so its properties' names and values would be "
                       + "written run together. Its properties are written as Data of each item's object in Before "
                       + "and After; read one whose name means " + below + "/" + leaf + " by its name, e.g. {path: '"
                       + leaf + "', change: {list: '" + list + "', name: '" + changes.get().names().keySet()
                               .iterator().next() + "'}}";
            }
        }
        return null;
    }

    // A group's field that reads its own item whole: item: true, no key of it, no group of its own, not the record.
    private static boolean readsItemWhole(final Map<String, Object> field) {
        return Boolean.TRUE.equals(field.get("item")) && !(field.get(Placement.FIELD) instanceof String)
               && !field.containsKey(Placement.FOR_EACH) && !"record".equals(field.get("scope"));
    }

    // The item's key to read at a leaf, for an example: the one of the leaf's name (any case), else the first.
    private static String keyFor(final String leaf, final List<String> keys) {
        final String name = leaf.substring(leaf.lastIndexOf('/') + 1);
        return keys.stream()
                .filter(key -> key.equalsIgnoreCase(name))
                .findFirst()
                .orElse(keys.getFirst());
    }

    // The keys of a field's items where most of the recognised records holding it hold objects (arrays of them only,
    // where arrays is true): read from the records as they are, as the index's values are each item's text (its
    // fields' run together); null where they don't.
    private ItemKeys itemKeys(final String field, final BitSet recognised, final boolean arrays) {
        final List<Object> records = index.sample().records();
        final Set<String> keys = new LinkedHashSet<>();
        Map<?, ?> first = null;
        int objects = 0;
        int held = 0;
        for (int n = recognised.nextSetBit(0); n >= 0 && n < records.size() && held < VALUES_READ;
             n = recognised.nextSetBit(n + 1)) {
            if (!(records.get(n) instanceof final Map<?, ?> record) || record.get(field) == null) {
                continue;
            }
            held++;
            final Object value = record.get(field);
            if (arrays && !isArray(value)) {
                continue;
            }
            final List<Map<?, ?>> items = objects(value);
            if (!items.isEmpty()) {
                objects++;
                for (final Map<?, ?> item : items) {
                    item.keySet().forEach(key -> keys.add(String.valueOf(key)));
                    if (first == null && !item.isEmpty()) {
                        first = item;
                    }
                }
            }
        }
        if (first == null || objects * 2 <= held) {
            return null;
        }
        return new ItemKeys(new ArrayList<>(keys), first);
    }

    // A list as read, or JSON text holding one.
    private static boolean isArray(final Object value) {
        return value instanceof List<?>
               || value instanceof final String text && ToolText.strip(text).startsWith("[");
    }

    // The objects a value holds: itself, or an array's items that are objects (as read, or JSON text holding
    // them); none for any other value.
    private static List<Map<?, ?>> objects(final Object value) {
        Object read = value;
        if (value instanceof final String string) {
            final String text = ToolText.strip(string);
            if (!text.startsWith("{") && !text.startsWith("[")) {
                return List.of();
            }
            try {
                read = SampleProfiler.loadsDecoded(text);
            } catch (final ToolJson.JsonDecodeException e) {
                return List.of();
            }
        }
        if (read instanceof final Map<?, ?> map) {
            return List.of(map);
        }
        final List<Map<?, ?>> out = new ArrayList<>();
        if (read instanceof final List<?> list) {
            list.stream().filter(Map.class::isInstance).forEach(item -> out.add((Map<?, ?>) item));
        }
        return out;
    }

    // An xpath reading one item of a JSON input's array of objects (the item whose key is the value) and the other
    // key of it, as the JSONParser writes the record; null for a field of another input, or held JSON.
    private String jsonXpath(final String field, final String key, final String value, final String other) {
        final TranslationMapping reading = index.sample().reading();
        if (!"json".equals(reading.input()) || inHeldJson(reading, field) || value.indexOf('\'') >= 0) {
            return null;
        }
        final StringBuilder out = new StringBuilder();
        for (final String step : JsonFieldNames.keys(field)) {
            if (step.indexOf('\'') >= 0) {
                return null;
            }
            out.append(out.isEmpty()
                    ? ""
                    : "/").append(XPathText.jsonKeyStep(step));
        }
        return out + "/*[" + XPathText.jsonKeyStep(key) + " = '" + value + "']/" + XPathText.jsonKeyStep(other);
    }

    // Several values in a record placed where the schema has one, or without repeat: why, or null.
    private String repetitionProblem(final String base,
                                     final String below,
                                     final Placement placement,
                                     final BitSet recognised) {
        final String field = placement.field();
        if (field == null || JsonValues.truthy(placement.entry().get("repeat"))) {
            return null;
        }
        final List<List<String>> values = index.values(field);
        int several = 0;
        List<String> example = null;
        for (int n = recognised.nextSetBit(0); n >= 0; n = recognised.nextSetBit(n + 1)) {
            final List<String> held = values.get(n).stream().filter(value -> !value.isBlank()).toList();
            if (held.size() > 1) {
                several++;
                if (example == null) {
                    example = held.subList(0, Math.min(SHOWN, held.size()));
                }
            }
        }
        if (several == 0) {
            return null;
        }
        final String head = field + " holds several values in " + several + " of its records (e.g. "
                            + ToolText.repr(example) + ")";
        return schema.takesSeveralInPlace(base + below)
                ? head + ", and only the first is written: give repeat: true (one " + below + " a value), or leave "
                  + "it as Data"
                : head + ", but " + below + " takes one: place them with for_each on an element that repeats (e.g. "
                  + "{path: 'Email/To', for_each: {array: '" + field + "'}, fields: [{path: 'EmailAddress', item: "
                  + "true}]}), or leave it as Data";
    }

    // --------------------------------------------------------------------------------
    // Values


    private Optional<String> valueProblems(final String said,
                                                     final String base,
                                                     final String below,
                                                     final Placement placement,
                                                     final BitSet recognised,
                                                     final Map<String, Child> leaves) {
        if (placement.group()) {
            final List<String> items = items(placement, recognised);
            for (final Map<String, Object> field : JsonValues.maps(placement.entry().get(Placement.FIELDS))) {
                final String own = ToolText.strip(ToolText.str(field.get(Placement.PATH)).strip(), "/");
                final String path = own.isEmpty()
                        ? below
                        : below + "/" + own;
                final List<String> values;
                if (field.get(Placement.VALUE) != null) {
                    values = List.of(ToolText.str(field.get(Placement.VALUE)));
                } else if (Boolean.TRUE.equals(field.get("item")) && field.get(Placement.FIELD) == null) {
                    values = items;
                } else if (field.get(Placement.XPATH) != null || field.get(Placement.LOOKUP) != null) {
                    // Read by the translation only: said as not checked.
                    continue;
                } else if ("record".equals(field.get("scope"))
                           && field.get(Placement.FIELD) instanceof final String read) {
                    values = values(read, recognised, true);
                } else {
                    // A key of an item: not read here.
                    continue;
                }
                final String problem = invalid(base + path, path, leaves.get(path), field, values);
                if (problem != null) {
                    return Optional.of(said + ": " + problem);
                }
            }
            return Optional.empty();
        }
        final Map<String, Object> entry = placement.entry();
        final List<String> values;
        if (entry.get(Placement.VALUE) != null) {
            values = List.of(ToolText.str(entry.get(Placement.VALUE)));
        } else if (placement.field() != null) {
            values = values(placement.field(), recognised, JsonValues.truthy(entry.get("repeat")));
        } else if (entry.get("any_of") != null) {
            values = anyOf(JsonValues.strings(entry.get("any_of")), recognised);
        } else if (placement.pair() != null) {
            values = pairValues(placement, recognised);
        } else if (placement.change() != null) {
            values = changeValues(placement, recognised);
        } else {
            // A join's parts each a value of its own, an xpath's and a lookup's values the translation's: not read
            // here.
            return Optional.empty();
        }
        final String problem = invalid(base + below, below, leaves.get(below), entry, values);
        return problem == null
                ? Optional.empty()
                : Optional.of(said + ": " + problem);
    }

    // A field's values in the records, the first of each (every one with repeat), blank and nil values aside.
    private List<String> values(final String field, final BitSet recognised, final boolean every) {
        final Set<String> out = new LinkedHashSet<>();
        final List<List<String>> held = index.values(field);
        for (int n = recognised.nextSetBit(0); n >= 0 && out.size() < VALUES_READ; n = recognised.nextSetBit(n + 1)) {
            for (final String value : held.get(n)) {
                if (value.isBlank() || nil.contains(ToolText.strip(value))) {
                    continue;
                }
                out.add(value);
                if (!every) {
                    break;
                }
            }
        }
        return List.copyOf(out);
    }

    private List<String> anyOf(final List<String> fields, final BitSet recognised) {
        final Set<String> out = new LinkedHashSet<>();
        for (int n = recognised.nextSetBit(0); n >= 0 && out.size() < VALUES_READ; n = recognised.nextSetBit(n + 1)) {
            for (final String field : fields) {
                final String first = index.values(field).get(n).stream()
                        .filter(value -> !value.isBlank() && !nil.contains(ToolText.strip(value)))
                        .findFirst()
                        .orElse(null);
                if (first != null) {
                    out.add(first);
                    break;
                }
            }
        }
        return List.copyOf(out);
    }

    // A group's items: split's pieces, an array's values (zip's not read here).
    private List<String> items(final Placement placement, final BitSet recognised) {
        final Map<String, Object> source = JsonValues.mapOrEmpty(placement.entry().get(Placement.FOR_EACH));
        if (source.get("split") instanceof final String field) {
            final String on = ToolText.str(source.get("on"));
            final Set<String> out = new LinkedHashSet<>();
            for (final String value : values(field, recognised, true)) {
                for (final String piece : value.split(Pattern.quote(on), -1)) {
                    if (!piece.isBlank()) {
                        out.add(piece.strip());
                    }
                }
            }
            return List.copyOf(out);
        }
        if (source.get("array") instanceof final String field) {
            return values(field, recognised, true).stream()
                    .filter(value -> !value.startsWith("{"))
                    .toList();
        }
        return List.of();
    }

    // Why the values, converted as the translation converts them, the element refuses; null when it takes them.
    private String invalid(final String full,
                           final String path,
                           final Child leaf,
                           final Map<String, Object> entry,
                           final List<String> given) {
        if (leaf == null || given.isEmpty()) {
            return null;
        }
        final String transform = entry.get("transform") instanceof final String t
                ? t
                : null;
        final Map<String, String> map = new LinkedHashMap<>();
        JsonValues.mapOrEmpty(entry.get("map")).forEach((key, value) -> map.put(key, ToolText.str(value)));
        final String fallback = entry.get("default") == null
                ? null
                : ToolText.str(entry.get("default"));
        final List<String> values = new ArrayList<>();
        for (final String value : given) {
            final String converted = transformed(transform, value);
            if (!map.isEmpty()) {
                final String mapped = map.containsKey(converted)
                        ? map.get(converted)
                        : fallback;
                if (mapped != null) {
                    values.add(mapped);
                }
            } else {
                values.add(converted);
            }
        }
        if (entry.get("time_format") instanceof final String format) {
            final String problem = TimePatterns.checkTimeFormat(format, values);
            return problem == null
                    ? null
                    : problem + ": give the time_format its values are written in, or leave the field as Data";
        }
        final Element decl = leaf.decl();
        final List<String> allowed = schema.enumeration(decl);
        final List<Pattern> patterns = LocalCheck.schemaPatterns(schema, full);
        final String type = NullSafe.nonBlankStringElse(schema.baseType(decl), "string");
        final List<String> bad = new ArrayList<>();
        for (final String value : values) {
            if (!valid(value, allowed, patterns, type)) {
                bad.add(value);
            }
        }
        if (bad.isEmpty()) {
            return null;
        }
        final String head = bad.size() + " of its " + values.size() + " distinct value(s) aren't valid for " + path
                            + " (" + takes(allowed, decl, type) + "): " + ToolText.repr(bad.subList(0,
                Math.min(SHOWN, bad.size())));
        if (entry.get(Placement.VALUE) != null) {
            return head + ": give a value the element takes";
        }
        final String split = addressPortSplit(full, path, entry, values);
        if (split != null) {
            return head + ": " + split;
        }
        return head + ": " + fix(bad, allowed, type) + ", or leave the field as Data (no placement)";
    }

    // An IP address element given addresses with ports, every one: the extract that splits them into the address
    // and the port, and where each goes (otherwise the addresses are refused with no word of splitting them); null
    // otherwise.
    private String addressPortSplit(final String full,
                                    final String path,
                                    final Map<String, Object> entry,
                                    final List<String> values) {
        if (!full.endsWith(IP_ADDRESS) || !(entry.get(Placement.FIELD) instanceof final String field)
            || !IpAddresses.addressPorts(values)) {
            return null;
        }
        final String port = path.substring(0, path.length() - IP_ADDRESS.length()) + "/Port";
        return "its values are an address and a port: split them with an extract in the reading ("
               + IpAddresses.splitExtract(field, values) + "), then place " + field + IpAddresses.ADDRESS_SUFFIX
               + " at " + path + (schema.hasPath(full.substring(0, full.length() - IP_ADDRESS.length()) + "/Port")
                ? " and " + field + IpAddresses.PORT_SUFFIX + " at " + port
                : "");
    }

    private boolean valid(final String value,
                          final List<String> allowed,
                          final List<Pattern> patterns,
                          final String type) {
        if (allowed != null) {
            return allowed.contains(value);
        }
        if (!patterns.isEmpty() && patterns.stream().noneMatch(p -> p.matcher(ToolText.strip(value)).matches())) {
            return false;
        }
        final String stripped = ToolText.strip(value);
        if ("dateTime".equals(type)) {
            return DATE_TIME.matcher(stripped).matches();
        }
        if ("boolean".equals(type)) {
            return List.of("true", "false", "1", "0").contains(stripped);
        }
        if (INTEGER_TYPES.contains(type)) {
            if (!INTEGER.matcher(stripped).matches()) {
                return false;
            }
            return !NON_NEGATIVE.contains(type) || !stripped.startsWith("-")
                                                   && !("positiveInteger".equals(type)
                                                        && stripped.replace("+", "").matches("0+"));
        }
        if (DECIMAL_TYPES.contains(type)) {
            return DECIMAL.matcher(stripped).matches();
        }
        return true;
    }

    private String takes(final List<String> allowed, final Element decl, final String type) {
        if (allowed != null) {
            return "one of " + String.join(", ", allowed.subList(0, Math.min(LEAVES_SHOWN * 2, allowed.size())));
        }
        if (!"string".equals(type)) {
            return "an xs:" + type;
        }
        if (!schema.patterns(decl).isEmpty()) {
            return "a value of the schema's pattern";
        }
        return "an xs:" + type;
    }

    private static String fix(final List<String> bad, final List<String> allowed, final String type) {
        if (allowed != null) {
            return "give map: {" + bad.stream().limit(SHOWN).map(value -> "'" + value + "': <one of those>")
                    .reduce((a, b) -> a + ", " + b).orElse("") + "} (and default for the rest)";
        }
        if ("dateTime".equals(type)) {
            final String inferred = TimePatterns.inferTimePattern(ToolText.strip(bad.getFirst()));
            return "give time_format" + (inferred == null
                    ? " (the Java pattern its values are written in)"
                    : ": '" + inferred + "'");
        }
        if ("boolean".equals(type)) {
            return "give map: {" + bad.stream().limit(SHOWN).map(value -> "'" + value + "': true|false")
                    .reduce((a, b) -> a + ", " + b).orElse("") + "}";
        }
        if (INTEGER_TYPES.contains(type) || DECIMAL_TYPES.contains(type)) {
            return "give transform: digits, or map, or split the number out of the text (for_each split)";
        }
        return "give a transform (lower, upper, trim, strip_domain, domain, digits) or map";
    }

    /// @param transform A transform, or null.
    /// @param value     A value.
    /// @return The value transformed as the XSLT transforms it.
    static String transformed(final String transform, final String value) {
        if (transform == null) {
            return value;
        }
        return switch (transform) {
            case "lower" -> value.toLowerCase(Locale.ROOT);
            case "upper" -> value.toUpperCase(Locale.ROOT);
            case "trim" -> SPACES.matcher(value.strip()).replaceAll(" ");
            case "strip_domain" -> STRIP_DOMAIN_AT.matcher(STRIP_DOMAIN_BACKSLASH.matcher(value).replaceFirst(""))
                    .replaceFirst("");
            case "domain" -> DOMAIN.matcher(value).matches()
                    ? DOMAIN.matcher(value).replaceFirst("$1$2")
                    : value;
            case "digits" -> NOT_DIGIT.matcher(value).replaceAll("");
            case "strip_control" -> CONTROL.matcher(value).replaceAll("");
            case "clean" -> HeldText.clean(value);
            case "unescape_quotes" -> value.replace("\"\"", "\"");
            case "unescape_backslashes" -> ESCAPED.matcher(value).replaceAll("$1");
            case Pairs.URL_DECODE -> Pairs.urlDecoded(value);
            case FieldMapping.LEAVE_OUT -> BinaryText.leftOut(value);
            default -> value;
        };
    }

    // --------------------------------------------------------------------------------
    // What the schema requires


    // The elements the schema requires below the action element (and below each element written there) that
    // nothing written gives: each said with what it needs.
    private List<String> required(final String label, final String detail, final List<String> written) {
        final Node root = new Node();
        for (final String path : written) {
            Node node = root;
            for (final String step : path.split("/")) {
                if (!step.isEmpty()) {
                    node = node.kids.computeIfAbsent(step, ignored -> new Node());
                }
            }
        }
        final List<String> out = new ArrayList<>();
        final Element decl = schema.resolve(EVENT_DETAIL + detail).getLast().decl();
        walk(label, EVENT_DETAIL + detail, decl, root, out, new HashSet<>());
        return out;
    }

    // hinted: the choices whose other members were named already in this check, so each is named once.
    private void walk(final String label,
                      final String at,
                      final Element decl,
                      final Node node,
                      final List<String> out,
                      final Set<String> hinted) {
        if (schema.isLeaf(decl)) {
            return;
        }
        final List<Child> allowed = schema.children(decl);
        for (final Child child : allowed) {
            if (child.required() && !node.kids.containsKey(child.name())) {
                out.add(label + ": " + at + "/" + child.name() + " is required by the schema, and nothing the "
                        + "catalogue gives is written there: " + placementFor(below(at + "/" + child.name()),
                        child.decl()) + " from what the records hold" + otherChoices(at, hinted));
            }
        }
        for (final Child child : EventSchema.missingInBranch(allowed, node.kids::containsKey)) {
            out.add(label + ": " + at + "/" + child.name() + " is required by the schema beside " + String.join(
                    ", ", allowed.stream()
                            .filter(other -> other.sameBranch(child) && node.kids.containsKey(other.name()))
                            .map(Child::name)
                            .toList()) + ", and nothing the catalogue gives is written there: "
                    + placementFor(below(at + "/" + child.name()), child.decl()) + " from what the records hold");
        }
        for (final Map.Entry<Integer, List<EventSchema.Branch>> choice : schema.requiredChoices().entrySet()) {
            // A branch begun but not complete is said above, by what it lacks.
            if (allowed.stream().anyMatch(child -> choice.getKey().equals(child.choice()))
                && EventSchema.names(choice.getValue()).stream().noneMatch(node.kids::containsKey)) {
                final List<String> branches = choice.getValue().stream().map(PlacementCheck::said).toList();
                out.add(label + ": " + at + " needs one of " + String.join(", ", branches.subList(0,
                        Math.min(LEAVES_SHOWN * 2, branches.size()))) + " (what the event is of), and "
                        + "nothing the catalogue gives is written there: give a placement at the one the "
                        + "value is (e.g. {path: '" + below(at + "/<that element>") + "/<its element>', field: "
                        + "<the field that holds it>})" + otherChoices(at, hinted));
            }
        }
        for (final Child child : allowed) {
            final Node kid = node.kids.get(child.name());
            if (kid != null && !DATA.equals(child.name())) {
                walk(label, at + "/" + child.name(), child.decl(), kid, out, hinted);
            }
        }
    }

    // The placement a required element nothing writes asks for: a leaf by its own path, an element holding others
    // by what it takes, every leaf of it and of an element nested in it (`Source: Application, …; Source/Device: Id,
    // Name, HostName, IPAddress, …`), the example naming none of them (an example {path: 'Source/Device/Id'} gets
    // copied, and the addresses placed in Device/Id).
    private String placementFor(final String path, final Element decl) {
        if (decl == null || schema.isLeaf(decl)) {
            return "give a placement (e.g. {path: '" + path + "', field: <the field that holds it>})";
        }
        final List<String> nested = new ArrayList<>();
        final List<String> groups = new ArrayList<>();
        groups.add(path + ": " + homesIn(path, decl, nested));
        groups.addAll(nested);
        groups.removeIf(group -> group.endsWith(": "));
        return "give a placement at the element below it that means the value (" + String.join("; ", groups)
               + "; e.g. {path: '" + path + "/<that element>', field: <the field that holds it>})";
    }

    // Where an element required at or below `at` is left empty below a member of a choice the catalogue's
    // placements took: the choice's other members, at the shallowest such choice below the action element, so a
    // placement can go straight to one (a Move's folder placed through Source/Association would have its required
    // Objects said to be empty one level deeper each round, when Move/Source offers Folder itself).
    // "" where no choice the placements took is on the path, or its members were named already.
    private String otherChoices(final String at, final Set<String> hinted) {
        final String rest = below(at);
        if (rest.isEmpty()) {
            return "";
        }
        final List<Child> chain = schema.resolve(at);
        final String[] steps = rest.split("/");
        final int first = chain.size() - steps.length;
        for (int i = Math.max(first, 1); i < chain.size(); i++) {
            final Child taken = chain.get(i);
            if (taken.choice() == null) {
                continue;
            }
            final List<Child> members = schema.children(chain.get(i - 1).decl()).stream()
                    .filter(child -> taken.choice().equals(child.choice()))
                    .toList();
            // The choice's branches: a member of its own, or several a sequence gives together (event-logging 3.x's
            // EventSource: [Device, Client, Server], Door).
            final Map<Integer, List<String>> byBranch = new LinkedHashMap<>();
            members.forEach(child -> byBranch.computeIfAbsent(child.branch(), ignored -> new ArrayList<>())
                    .add(child.name()));
            final String parent = String.join("/", Arrays.copyOfRange(steps, 0, i - first));
            if (byBranch.size() < 2 || parent.isEmpty() || !hinted.add(parent)) {
                return "";
            }
            final List<String> names = byBranch.values().stream()
                    .map(branch -> said(new EventSchema.Branch(branch, List.of())))
                    .toList();
            // No example member: the first that needs nothing more (Banner, for a folder) only misled.
            final String other = members.stream()
                    .anyMatch(child -> !child.sameBranch(taken) && needsNothingMore(child.decl()))
                    ? "; a placement there may go straight to the one the value is (e.g. " + parent
                      + "/<that element>/Id), not through " + taken.name()
                    : "";
            return ". " + parent + " takes one of: " + String.join(", ", names.subList(0, Math.min(CHOICES_SHOWN,
                    names.size()))) + (names.size() > CHOICES_SHOWN
                    ? " and " + (names.size() - CHOICES_SHOWN) + " more"
                    : "") + other;
        }
        return "";
    }

    // A branch of a choice as a message lists it: its member, or its members in brackets ([Device, Client, Server]).
    private static String said(final EventSchema.Branch branch) {
        return branch.members().size() == 1
                ? branch.members().getFirst()
                : "[" + String.join(", ", branch.members()) + "]";
    }

    // True for an element one leaf below it fills: it is a leaf, or it requires no element and no choice of its own.
    private boolean needsNothingMore(final Element decl) {
        if (decl == null || schema.isLeaf(decl)) {
            return true;
        }
        final List<Child> children = schema.children(decl);
        return children.stream().noneMatch(Child::required)
               && schema.requiredChoices().keySet().stream()
                       .noneMatch(id -> children.stream().anyMatch(child -> id.equals(child.choice())));
    }

    // A path below the action element, for an example: what follows `EventDetail/<element>/`.
    private static String below(final String path) {
        final String[] steps = path.split("/");
        // EventDetail, the element (one step, or Network/Permit's two), then the rest.
        final int skip = steps.length > 2 && "Network".equals(steps[1])
                ? 3
                : 2;
        return String.join("/", Arrays.copyOfRange(steps, Math.min(skip, steps.length), steps.length));
    }

    // The rest of a path to a leaf under an element, for an example: `/Id`, `/User/Id`.
    private String example(final Element decl) {
        return example(decl, new HashSet<>());
    }

    // The example below an element, never through one it is already below: a search's advanced query holds And, Or
    // and Not, which hold themselves and need nothing more, so the walk would go round them without end (a
    // StackOverflowError).
    private String example(final Element decl, final Set<Element> walked) {
        if (decl == null || schema.isLeaf(decl) || !walked.add(decl)) {
            return "";
        }
        final List<Child> children = schema.children(decl);
        for (final String leaf : List.of("Id", "Name", "Path", "EmailAddress", "Title")) {
            if (children.stream().anyMatch(child -> child.name().equals(leaf) && schema.isLeaf(child.decl()))) {
                return "/" + leaf;
            }
        }
        // One that needs nothing more first: the first of a multi-object choice is Association, which needs objects
        // of its own, so an example through it would lead one level deeper each round.
        final List<Child> candidates = children.stream()
                .filter(child -> !DATA.equals(child.name()) && !"Meta".equals(child.name()))
                .toList();
        final Child first = candidates.stream()
                .filter(child -> needsNothingMore(child.decl()))
                .findFirst()
                .orElse(candidates.isEmpty()
                        ? null
                        : candidates.getFirst());
        return first == null
                ? ""
                : "/" + first.name() + example(first.decl(), walked);
    }

    // --------------------------------------------------------------------------------
    // Typing


    // The key a pair's fill is said by: its list and its name, as a pair typed is said.
    static String pairFillKey(final Map<String, Object> pair) {
        return Typing.pairKey(pair.get("list"), pair.get("name"));
    }

    // A group's array (for_each's), or null for a group over a split field or a zip.
    private static String groupList(final Placement placement) {
        final Object array = JsonValues.mapOrEmpty(placement.entry().get(Placement.FOR_EACH)).get("array");
        return array instanceof final String list && !list.isBlank()
                ? list
                : null;
    }

    // How many of the records hold the placement's pair with a value (a pair named in only some, e.g. an inbox rule's
    // MoveToFolder, fills its element in only those).
    private int pairFilled(final Placement placement, final BitSet recognised) {
        final String list = ToolText.str(placement.pair().get("list"));
        final String name = ToolText.str(placement.pair().get("name"));
        final Optional<NameValueList> found = pairList(list, name, placement.pair().get("value_key"));
        if (found.isEmpty()) {
            return 0;
        }
        int out = 0;
        for (int n = recognised.nextSetBit(0); n >= 0; n = recognised.nextSetBit(n + 1)) {
            final BitSet one = new BitSet();
            one.set(n);
            final boolean holds = heldBy(list, one).stream()
                    .flatMap(value -> objects(value).stream())
                    .anyMatch(item -> {
                        final String held = NameValueLists.valueOf(item, found.get().nameKey(),
                                found.get().valueKey());
                        return name.equals(item.get(found.get().nameKey())) && held != null && !held.isBlank()
                               && !nil.contains(ToolText.strip(held));
                    });
            if (holds) {
                out++;
            }
        }
        return out;
    }

    // How many of the records hold the group's array with at least one item.
    private int groupFilled(final String list, final BitSet recognised) {
        int out = 0;
        for (int n = recognised.nextSetBit(0); n >= 0; n = recognised.nextSetBit(n + 1)) {
            final BitSet one = new BitSet();
            one.set(n);
            final boolean holds = heldBy(list, one).stream().anyMatch(value ->
                    value instanceof final List<?> items && !items.isEmpty() || !objects(value).isEmpty());
            if (holds) {
                out++;
            }
        }
        return out;
    }

    private int filled(final String field, final BitSet recognised) {
        final List<List<String>> values = index.values(field);
        int out = 0;
        for (int n = recognised.nextSetBit(0); n >= 0; n = recognised.nextSetBit(n + 1)) {
            if (values.get(n).stream().anyMatch(value -> !value.isBlank())) {
                out++;
            }
        }
        return out;
    }

    // How many of the fields its records hold are typed and kept as Data, as the translation will write them: those
    // its placements, who acted and its outcome read are typed; those common to every event aren't counted.
    private Typing typing(final EventType type,
                          final String detail,
                          final BitSet recognised,
                          final Map<String, String> fill,
                          final List<String> written,
                          final Set<String> sourceWritten,
                          final List<String> worthALook) {
        if (recognised.cardinality() == 0) {
            return null;
        }
        final Set<String> typed = new LinkedHashSet<>();
        // Those placed and not kept as Data too: a vendor code among them isn't Data either.
        final Set<String> placedOnly = new HashSet<>();
        type.allPlacements().forEach(placement -> {
            typed.addAll(placement.reads());
            if (!placement.alsoData()) {
                placedOnly.addAll(placement.reads());
            }
            if (placement.pair() != null) {
                // One pair of a list typed: counted as a field typed, the list's other pairs still Data.
                typed.add(placement.pair().get("list") + " (" + placement.pair().get("name") + ")");
            }
            if (placement.change() != null) {
                // One property of an old/new list typed in both snapshots: as a pair's.
                typed.add(placement.change().get("list") + " (" + placement.change().get("name") + ")");
            }
        });
        // What the rule its translation starts from writes at elements of their own: the build's mapping's, else
        // the draft's.
        final CatalogueCheck.Drafted.Rule rule = draftedRule(recognised);
        if (rule != null) {
            typed.addAll(rule.typed());
            placedOnly.addAll(rule.typed());
        }
        if (NullSafe.isNonBlankString(type.actor())) {
            typed.add(type.actor());
        }
        if (NullSafe.isNonBlankString(type.success()) && !"true".equalsIgnoreCase(type.success())
            && !"false".equalsIgnoreCase(type.success())) {
            typed.add(type.success());
        }
        final Set<String> codes = new HashSet<>();
        type.recognisedBy().forEach(way -> codes.addAll(VendorCode.fields(way, catalogue)));
        final Set<String> names = index.fieldNames();
        final Set<String> sources = readInParts();
        final Set<String> data = new LinkedHashSet<>();
        for (final String name : names) {
            if (typed.contains(name) && (!codes.contains(name) || placedOnly.contains(name)) || common.contains(name)
                || parent(name, names) || sources.contains(name)) {
                continue;
            }
            if (filled(name, recognised) > 0) {
                data.add(name);
            }
        }
        final int typedCount = (int) typed.stream().filter(field -> !common.contains(field)).count();
        // The Data fields to account for (decision 6): the vendor's code is Data by design, and those kept with why
        // are accounted for.
        final Set<String> toAccount = new LinkedHashSet<>(data);
        toAccount.removeAll(codes);
        int kept = (int) toAccount.stream().filter(type.keptAsData()::containsKey).count();
        toAccount.removeAll(type.keptAsData().keySet());
        // A name/value list is accounted for once each of its pairs is: kept as Data by its pair's name, or placed by
        // the pair form.
        for (final String field : List.copyOf(toAccount)) {
            if (nameValueList(field).isPresent() && !keptPairs(type, field).isEmpty()
                && unaccountedPairs(type, field, recognised).isEmpty()) {
                toAccount.remove(field);
                kept++;
            }
        }
        worthALook.addAll(nameNotes.notes(type, detail, toAccount, field -> wordy(field, recognised)));
        final DataToAccount account = toAccount.isEmpty()
                ? null
                : new DataToAccount(dataFields(toAccount, codes, recognised), sourceHomes(sourceWritten),
                        arraysOfObjects(type, detail, toAccount, codes, recognised), detail, elementLines(detail),
                        objectLinesByDetail.computeIfAbsent(detail, this::objectLines));
        final Set<String> valued = new LinkedHashSet<>(data);
        typed.stream().filter(names::contains).forEach(valued::add);
        final Map<String, List<String>> values = fieldValues(valued, recognised);
        values.putAll(pairValues(valued, recognised));
        values.putAll(itemValues(valued, recognised));
        return new Typing(typedCount, data.size(), fill, kept, account, values);
    }

    // Each name/value list's pairs' distinct values in the records, and each old/new list's properties' new values,
    // keyed as a pair's fill is (`<list> (<name>)`): what a pair placed writes, for the vetting to judge it by (the
    // list's own values run each pair's name and value together, e.g. 'NameFW to personal').
    private Map<String, List<String>> pairValues(final Set<String> fields, final BitSet recognised) {
        final Map<String, List<String>> out = new LinkedHashMap<>();
        for (final String list : fields) {
            final Optional<NameValueList> told = pairReading(list);
            if (told.isEmpty()) {
                continue;
            }
            final Map<String, Set<String>> byName = new LinkedHashMap<>();
            heldBy(list, recognised).stream()
                    .flatMap(value -> objects(value).stream())
                    .forEach(item -> {
                        final String held = NameValueLists.valueOf(item, told.get().nameKey(), told.get().valueKey());
                        if (item.get(told.get().nameKey()) instanceof final String name && held != null
                            && !held.isBlank() && !nil.contains(ToolText.strip(held))) {
                            byName.computeIfAbsent(name, key -> new LinkedHashSet<>()).add(held);
                        }
                    });
            byName.forEach((name, held) -> out.put(Typing.pairKey(list, name),
                    List.copyOf(held).subList(0, Math.min(held.size(), Typing.MOST_VALUES + 1))));
        }
        return out;
    }

    // The list a pair placed on the field with no value key reads: a name/value list, else an old/new list read on its
    // new side (as NameValueLists.forPair reads it); empty for any other field.
    private Optional<NameValueList> pairReading(final String list) {
        final Optional<NameValueList> told = nameValueList(list);
        if (told.isPresent()) {
            return told;
        }
        return changeList(list).map(changes -> new NameValueList(changes.nameKey(), changes.newKey(),
                changes.names()));
    }

    // Each array of objects' items' keys' distinct values in the records, keyed as Typing.itemKey says them: what a
    // group's field reading that key writes, for the vetting to judge a group by (the array's own values run each
    // item's keys together, e.g. 'al@acme.comAlMember'). A key holding an object or a list is left out.
    private Map<String, List<String>> itemValues(final Set<String> fields, final BitSet recognised) {
        final Map<String, List<String>> out = new LinkedHashMap<>();
        for (final String array : fields) {
            if (itemKeys(array, recognised, true) == null) {
                continue;
            }
            final Map<String, Set<String>> byKey = new LinkedHashMap<>();
            for (final Object value : heldBy(array, recognised)) {
                for (final Map<?, ?> item : objects(value)) {
                    item.forEach((key, held) -> {
                        if (held != null && !(held instanceof Map<?, ?>) && !(held instanceof List<?>)) {
                            final String text = String.valueOf(held);
                            if (!text.isBlank() && !nil.contains(ToolText.strip(text))) {
                                byKey.computeIfAbsent(String.valueOf(key), ignored -> new LinkedHashSet<>())
                                        .add(text);
                            }
                        }
                    });
                }
            }
            byKey.forEach((key, held) -> out.put(Typing.itemKey(array, key),
                    List.copyOf(held).subList(0, Math.min(held.size(), Typing.MOST_VALUES + 1))));
        }
        return out;
    }

    // Each field's distinct values in the records, at most Typing.MOST_VALUES and one more where it holds more.
    private Map<String, List<String>> fieldValues(final Set<String> fields, final BitSet recognised) {
        final Map<String, List<String>> out = new LinkedHashMap<>();
        for (final String field : fields) {
            final List<String> values = values(field, recognised, true);
            if (!values.isEmpty()) {
                out.put(field, values.subList(0, Math.min(values.size(), Typing.MOST_VALUES + 1)));
            }
        }
        return out;
    }

    // Whether a field's values in the records hold words: not only numbers or true/false (a count or a flag).
    private boolean wordy(final String field, final BitSet recognised) {
        return values(field, recognised, true).stream()
                .anyMatch(value -> !INTEGER.matcher(value.strip()).matches()
                                   && !DECIMAL.matcher(value.strip()).matches()
                                   && !"true".equalsIgnoreCase(value.strip())
                                   && !"false".equalsIgnoreCase(value.strip()));
    }

    // The fields its kept_as_data names that no record has: each refused with the fields it may have meant, as a
    // placement's field is. A pair of a name/value list named below it ('<list>.<pair name>') is kept as Data by its
    // pair's name, as the list kept is, and refused naming the pairs it has where it has none of that name.
    private List<String> keptProblems(final EventType type) {
        final List<String> out = new ArrayList<>();
        type.keptAsData().keySet().stream()
                .filter(field -> !index.untold(field) && !index.anyHas(field))
                .forEach(field -> {
                    final Optional<Map.Entry<String, String>> pair = pairBelow(field);
                    if (pair.isEmpty()) {
                        out.add(EventType.KEPT_AS_DATA + " '" + field + "': " + nearest(field));
                        return;
                    }
                    final String list = pair.get().getKey();
                    final Map<String, Integer> names = NameValueLists.namesIn(heldBy(list, everyRecord()),
                            nameValueList(list).orElseThrow().nameKey());
                    if (!names.containsKey(pair.get().getValue())) {
                        out.add(EventType.KEPT_AS_DATA + " '" + field + "': " + list + " is a name/value list with "
                                + "no pair named '" + pair.get().getValue() + "' (its pairs: " + namesSaid(names)
                                + "): keep one it has, or the list");
                    }
                });
        return out;
    }

    // A field named as a pair of a name/value list the records hold ('<list>.<pair name>'): the list and the pair's
    // name; the nearest list above wins.
    private Optional<Map.Entry<String, String>> pairBelow(final String field) {
        for (int dot = field.lastIndexOf('.'); dot > 0; dot = field.lastIndexOf('.', dot - 1)) {
            final String above = field.substring(0, dot);
            if (index.fieldNames().contains(above) && nameValueList(above).isPresent()) {
                return Optional.of(Map.entry(above, field.substring(dot + 1)));
            }
        }
        return Optional.empty();
    }

    // The names of a list's pairs the event type keeps as Data by name ('<list>.<pair name>').
    private static List<String> keptPairs(final EventType type, final String list) {
        return type.keptAsData().keySet().stream()
                .filter(field -> field.startsWith(list + "."))
                .map(field -> field.substring(list.length() + 1))
                .toList();
    }

    // The names of a list's pairs in the records given that the event type neither places nor keeps by name.
    private Map<String, Integer> unaccountedPairs(final EventType type, final String list, final BitSet recognised) {
        final Map<String, Integer> names = new LinkedHashMap<>(NameValueLists.namesIn(heldBy(list, recognised),
                nameValueList(list).orElseThrow().nameKey()));
        placedPairs(type, list).forEach(names::remove);
        keptPairs(type, list).forEach(names::remove);
        return names;
    }

    // The fields whose text the reading's extractions read into fields of their own: their parts (the text left
    // over among them) are the fields, so the text itself is no Data field (a body read by an extraction is not
    // counted as Data beside its parts). JSON and XML a field holds are passed over as
    // parents of their keys.
    private Set<String> readInParts() {
        final TranslationMapping reading = index.sample().reading();
        final Set<String> out = new HashSet<>();
        NullSafe.list(reading.extract()).stream()
                .map(Extraction::field)
                .filter(Objects::nonNull)
                .forEach(out::add);
        return out;
    }

    // The fields kept as Data, but the vendor codes recognising the type (Data keeps those by design): those most
    // the event type's own first (filled in its records far more than in the source's records at large), so the
    // fields every record carries alike come last (otherwise the list may begin with the twelve fields every audit
    // record holds, Id, OrganizationId, RecordType..., and the subject, folders and members the schema has homes for
    // are cut off as "... more"); each with its fill rate and a short example value. Every one is listed (with the
    // list cut at 12 in the saved listing too, the agent reads raw records again and again to find the rest it has to
    // account for); the result shown cuts a long list (CatalogueCheckResult.DataToAccount).
    private List<String> dataFields(final Set<String> data, final Set<String> codes, final BitSet recognised) {
        final int records = recognised.cardinality();
        final Map<String, Integer> fills = new LinkedHashMap<>();
        final Map<String, Double> ownness = new LinkedHashMap<>();
        data.stream()
                .filter(field -> !codes.contains(field))
                .forEach(field -> {
                    final int filledHere = filled(field, recognised);
                    fills.put(field, filledHere);
                    ownness.put(field, (double) filledHere / records - everywhere(field));
                });
        final List<String> out = new ArrayList<>();
        fills.entrySet().stream()
                .sorted(Comparator.comparing((Map.Entry<String, Integer> entry) -> ownness.get(entry.getKey()))
                        .reversed()
                        .thenComparing(Map.Entry.<String, Integer>comparingByValue().reversed()))
                .forEach(entry -> {
                    final List<String> example = values(entry.getKey(), recognised, false);
                    out.add(entry.getKey() + " (" + entry.getValue() + "/" + records + (example.isEmpty()
                            ? ""
                            : ", e.g. " + ToolText.repr(shortened(example.getFirst()))) + ")");
                });
        return out;
    }

    // The fields kept as Data whose values are arrays of objects, each with its items' keys (capped): a for_each
    // group types each item where the schema repeats an element for it (TeamMemberAdded's members, each with UPN and
    // DisplayName, would otherwise stay Data, as nothing says a group could type them). A name/value list is listed
    // apart, with its pairs' names (otherwise each {Name, Value} pair is written as a View/Object, its value in
    // Description, as the group suggestion says each item could be typed): its pairs are Data, each named by its
    // pair's name, but those whose names mean an element, read by the pair form.
    //
    // An old/new list is listed apart too, with its properties' names: written as Before and After
    // snapshots under an Update, each property Data of the object, but those whose names mean an element, read by the
    // change form for both; elsewhere one side's value read as a pair. An array of objects each holding an old/new
    // list (targets, each with its changed properties) says so, with the group writing each target in both.
    private List<String> arraysOfObjects(final EventType type,
                                         final String detail,
                                         final Set<String> data,
                                         final Set<String> codes,
                                         final BitSet recognised) {
        final boolean snapshots = schema.hasPath(EVENT_DETAIL + detail + "/After");
        final List<String> out = new ArrayList<>();
        final List<String> pairLists = new ArrayList<>();
        int found = 0;
        boolean groupSaid = false;
        for (final String field : data) {
            if (codes.contains(field)) {
                continue;
            }
            final ItemKeys items = itemKeys(field, recognised, true);
            if (items == null) {
                continue;
            }
            found++;
            if (out.size() + pairLists.size() >= ARRAYS_SHOWN) {
                continue;
            }
            final Optional<ChangeList> changes = changeList(field);
            if (changes.isPresent()) {
                final Map<String, Integer> names = new LinkedHashMap<>(NameValueLists.namesIn(heldBy(field,
                        recognised), changes.get().nameKey()));
                placedChanges(type, field).forEach(names::remove);
                if (!names.isEmpty()) {
                    out.add(changeSaid(field, changes.get(), names, snapshots, changeSides.containsKey(field)));
                }
                continue;
            }
            if (nameValueList(field).isPresent()) {
                final Map<String, Integer> names = unaccountedPairs(type, field, recognised);
                if (!names.isEmpty()) {
                    pairLists.add(field + ": a name/value list; names: " + namesSaid(names));
                }
                continue;
            }
            out.add(field + ": items with " + cappedTo(items.keys(), ITEM_KEYS_SHOWN) + (groupSaid
                    ? ""
                    : " — a for_each group on an element the schema repeats types each")
                    + nestedChangesSaid(field, items.keys(), snapshots));
            groupSaid = true;
        }
        if (!pairLists.isEmpty()) {
            pairLists.set(0, pairLists.getFirst() + " — its pairs are Data, each named by its pair's name; a pair "
                             + "whose name means an element goes there by name, e.g. {path: 'Configuration/Name', "
                             + "pair: {list: '<list>', name: '<name>'}}");
            out.addAll(pairLists);
        }
        if (found > ARRAYS_SHOWN) {
            out.add("… " + (found - ARRAYS_SHOWN) + " more");
        }
        return out;
    }

    // An old/new list in words: its keys, its properties' names (capped), and how its properties are typed.
    private static String changeSaid(final String field,
                                     final ChangeList changes,
                                     final Map<String, Integer> names,
                                     final boolean snapshots,
                                     final boolean answered) {
        final String head = field + ": an old/new list (old values in " + changes.oldKey() + ", new in "
                            + changes.newKey() + (answered
                ? ", as the user said"
                : ", by the keys' names, else the items' order: give old_key and new_key where the values say "
                  + "otherwise") + "); properties: "
                            + namesSaid(names);
        final String name = names.keySet().iterator().next();
        return head + (snapshots
                ? " — written as Before and After snapshots, each property Data of the object; a property whose name "
                  + "means an element goes there in both by name, e.g. {path: 'User/Name', change: {list: '" + field
                  + "', name: '" + name + "'}}"
                : " — a property whose new value means an element is read by name, e.g. {path: '<element>', pair: "
                  + "{list: '" + field + "', name: '" + name + "', value_key: '" + changes.newKey() + "'}}");
    }

    // The old/new lists inside an array's items (targets, each with the properties changed), in words; "" for none.
    private String nestedChangesSaid(final String field, final List<String> keys, final boolean snapshots) {
        for (final String key : keys) {
            final Optional<ChangeList> changes = nestedChangeList(field, key);
            if (changes.isPresent()) {
                final String name = changes.get().names().keySet().iterator().next();
                return "; each item's " + key + " is an old/new list (properties: " + namesSaid(
                        changes.get().names()) + ")" + (snapshots
                        ? ": a for_each group over " + field + " at the object of both snapshots writes each item "
                          + "in Before and After, e.g. {path: 'User', for_each: {array: '" + field + "'}, fields: "
                          + "[{path: 'Id', field: '<its id>'}, {path: 'Name', change: {list: '" + key + "', name: '"
                          + name + "'}}]} (its other properties Data of each)"
                        : "");
            }
        }
        return "";
    }

    // The names of a list's properties the event type's placements read by the change form.
    private static List<String> placedChanges(final EventType type, final String field) {
        return type.allPlacements().stream()
                .map(Placement::change)
                .filter(change -> change != null && field.equals(change.get("list")))
                .map(change -> ToolText.str(change.get("name")))
                .toList();
    }

    // The names of a list's pairs the event type's placements read.
    private static List<String> placedPairs(final EventType type, final String field) {
        return type.allPlacements().stream()
                .map(Placement::pair)
                .filter(pair -> pair != null && field.equals(pair.get("list")))
                .map(pair -> ToolText.str(pair.get("name")))
                .toList();
    }

    private static String namesSaid(final Map<String, Integer> names) {
        return NameValueLists.said(names, NameValueLists.NAMES_SHOWN);
    }

    // --------------------------------------------------------------------------------
    // Pairs of name/value lists

    // A field told a name/value list over every record holding it, or empty.
    private Optional<NameValueList> nameValueList(final String field) {
        return nameValueLists.computeIfAbsent(field, key -> {
            final BitSet all = new BitSet();
            all.set(0, index.sample().records().size());
            return NameValueLists.detect(heldBy(key, all));
        });
    }

    // The field's values in the records given (those holding it); a json_fields field's text read as the JSON it
    // holds, as the generator reads it (a column holding an array of targets as text, say).
    private List<Object> heldBy(final String field, final BitSet recognised) {
        final List<Object> records = index.sample().records();
        final boolean heldText = NullSafe.list(index.sample().reading().jsonFields()).contains(field);
        final List<Object> out = new ArrayList<>();
        for (int n = recognised.nextSetBit(0); n >= 0 && n < records.size(); n = recognised.nextSetBit(n + 1)) {
            if (records.get(n) instanceof final Map<?, ?> record && record.get(field) != null) {
                out.add(heldText && record.get(field) instanceof final String text
                        ? parsedOrText(text)
                        : record.get(field));
            }
        }
        return out;
    }

    // JSON text as the JSON it holds (encoded twice too), else the text.
    private static Object parsedOrText(final String text) {
        try {
            return SampleProfiler.loadsDecoded(text);
        } catch (final ToolJson.JsonDecodeException e) {
            return text;
        }
    }

    // Whether a field is one the reading's json_fields hold as JSON text, or a key inside one, however its key is
    // spelt (`msg.params`, `msg['rule.params']`): the record's own tree has no such element.
    private static boolean inHeldJson(final TranslationMapping reading, final String field) {
        final List<String> held = NullSafe.list(reading.jsonFields());
        return held.contains(field) || MappingFacts.heldJsonField(held, field) != null;
    }

    // Why a pair's or change's list can't be read where it is, as the generator reads it ([ListItems]): a list of the
    // JSON input's records, the XML input's, or JSON or XML a field holds reads; a Data Splitter's has no list shape.
    // Null when it reads (so a held column's lists are not refused here while the generator reads them).
    private String unreadable(final String form, final String list) {
        final TranslationMapping reading = index.sample().reading();
        if (ListItems.readable(reading.input(), listItems(list))) {
            return null;
        }
        return form + " of JSON or XML (the records', or a field's held through json_fields or xml_fields); "
               + list + " is a field of a " + reading.input() + " input (read a value of it with an xpath)";
    }

    // Whether a list's items are XML elements (the XML input's, or XML a field holds).
    private boolean xmlList(final String list) {
        final ListItems items = listItems(list);
        return items != null && items.xml();
    }

    private ListItems listItems(final String list) {
        final TranslationMapping reading = index.sample().reading();
        return ListItems.of(reading.input(), NullSafe.list(reading.jsonFields()), NullSafe.list(reading.xmlFields()),
                list);
    }

    // Why a placement's pair can't be read: the input isn't JSON's own, the list no record has, isn't a name/value
    // list, its keys aren't the items', or no pair has the name. Null when it reads.
    private String pairProblem(final Placement placement) {
        final Map<String, Object> pair = placement.pair();
        final String list = ToolText.str(pair.get("list"));
        final String name = ToolText.str(pair.get("name"));
        final String unreadable = unreadable("pair reads a name/value list", list);
        if (unreadable != null) {
            return unreadable;
        }
        if (xmlList(list)) {
            // XML's list shape isn't told here: its form alone is checked.
            return null;
        }
        if (!index.untold(list) && !index.anyHas(list)) {
            return nearest(list);
        }
        final Optional<NameValueList> found = pairList(list, name, pair.get("value_key"));
        if (found.isEmpty()) {
            return list + " isn't a name/value list holding a pair named '" + name + "' (its items aren't each a "
                   + "name and its value): place its items with a for_each group, or read one with an xpath";
        }
        final NameValueList pairs = found.get();
        final Object nameKey = pair.get("name_key");
        final Object valueKey = pair.get("value_key");
        if (nameKey != null && !pairs.nameKey().equals(nameKey) || valueKey != null && !pairs.valueKey().equals(
                valueKey)) {
            return list + "'s pairs are named by " + pairs.nameKey() + " and hold their values in "
                   + pairs.valueKey() + ": give those as name_key and value_key, or leave them out";
        }
        if (!pairs.names().containsKey(name)) {
            final List<String> close = CloseMatches.closeMatches(name, pairs.names().keySet(), SHOWN,
                    CloseMatches.DEFAULT_CUTOFF);
            return list + " has no pair named '" + name + "' in the sample" + (close.isEmpty()
                    ? ""
                    : " (did you mean " + String.join(", ", close) + "?)") + "; its names: "
                   + namesSaid(pairs.names());
        }
        return null;
    }

    // The list a pair by its name reads: told by shape (an old/new list read on the side its value key names, else
    // its new values), else (a sample too small to tell) by its name.
    private Optional<NameValueList> pairList(final String list, final String name, final Object valueKey) {
        final Optional<NameValueList> told = nameValueList(list);
        if (told.isPresent()) {
            return told;
        }
        return NameValueLists.forPair(heldBy(list, everyRecord()), name, valueKey instanceof final String key
                ? key
                : null);
    }

    private BitSet everyRecord() {
        final BitSet all = new BitSet();
        all.set(0, index.sample().records().size());
        return all;
    }

    // The placement with its pair's keys, as the list's items have them (as given where they can't be read here: no
    // record holds the list, the form alone checked, with stand-in keys where none are given).
    private Placement completed(final Placement placement) {
        if (placement.snapshots()) {
            return withChangeKeys(placement);
        }
        final Map<String, Object> pair = placement.pair();
        if (pair == null) {
            return placement;
        }
        return pairList(ToolText.str(pair.get("list")), ToolText.str(pair.get("name")), pair.get("value_key"))
                .map(pairs -> placement.withPairKeys(pairs.nameKey(), pairs.valueKey()))
                .orElseGet(() -> placement.withPairKeys(Objects.toString(pair.get("name_key"), "name"),
                        Objects.toString(pair.get("value_key"), "value")));
    }

    // A for_each group over a name/value list: why it is refused, or null. It would write each {Name, Value} pair as
    // a View/Object, Name the pair's name and Description its value, a setting's value in an element meaning
    // something else.
    private String groupOfPairsProblem(final String below, final Placement placement) {
        final Object array = JsonValues.mapOrEmpty(placement.entry().get(Placement.FOR_EACH)).get("array");
        if (!(array instanceof final String field) || field.isBlank()) {
            return null;
        }
        final Optional<ChangeList> changes = changeList(field);
        if (changes.isPresent()) {
            return field + " is an old/new list (" + namesSaid(changes.get().names()) + "): each item is a "
                   + "property's change, named by its " + changes.get().nameKey() + ", not one thing " + below
                   + " means. Read the property whose name means an element by its name, "
                   + changeExample(field, changes.get(), "User/Name") + "; the other properties are Data of the "
                   + "snapshots' object, each named by its property";
        }
        return nameValueList(field)
                .map(pairs -> field + " is a name/value list (" + namesSaid(pairs.names()) + "): each item is a "
                              + "setting, named by its " + pairs.nameKey() + ", not one thing " + below + " means, "
                              + "so a group would put each setting's value in an element meaning something else. "
                              + "Read the pair whose name means an element by its name, e.g. {path: '<element>', "
                              + "pair: {list: '" + field + "', name: '" + pairs.names().keySet().iterator().next()
                              + "'}}; the other pairs are Data, each named by its pair's name")
                .orElse(null);
    }

    // The values of a placement's pair in the records given.
    private List<String> pairValues(final Placement placement, final BitSet recognised) {
        final String list = ToolText.str(placement.pair().get("list"));
        final String name = ToolText.str(placement.pair().get("name"));
        final Optional<NameValueList> found = pairList(list, name, placement.pair().get("value_key"));
        if (found.isEmpty()) {
            return List.of();
        }
        final Set<String> out = new LinkedHashSet<>();
        for (final Object value : heldBy(list, recognised)) {
            for (final Map<?, ?> item : objects(value)) {
                final String held = NameValueLists.valueOf(item, found.get().nameKey(), found.get().valueKey());
                if (name.equals(item.get(found.get().nameKey())) && held != null && !held.isBlank()
                    && !nil.contains(ToolText.strip(held)) && out.size() < VALUES_READ) {
                    out.add(held);
                }
            }
        }
        return List.copyOf(out);
    }

    // --------------------------------------------------------------------------------
    // Properties of old/new lists

    // A field told an old/new list over every record holding it, or empty.
    private Optional<ChangeList> changeList(final String field) {
        return changeLists.computeIfAbsent(List.of(field), key -> NameValueLists.changes(heldBy(field,
                everyRecord())).map(list -> list.oriented(changeSides.get(field))));
    }

    // A key of an array's items told an old/new list over every item holding it, or empty.
    private Optional<ChangeList> nestedChangeList(final String array, final String key) {
        return changeLists.computeIfAbsent(List.of(array, key), ignored -> NameValueLists.changes(
                NameValueLists.heldIn(heldBy(array, everyRecord()), key)).map(list -> list.oriented(
                changeSides.get(NameValueLists.nestedName(array, key)))));
    }

    // A change placement's example, for a message.
    private static String changeExample(final String field, final ChangeList changes, final String at) {
        return "e.g. {path: '" + at + "', change: {list: '" + field + "', name: '" + changes.names().keySet()
                .iterator().next() + "'}} (an Update's Before and After: old and new value)";
    }

    // Why a placement's changes can't be read: the input isn't JSON's own, a list no record has, isn't an old/new
    // list, its keys aren't the items', or no property has the name. Null when they read.
    private String changeProblem(final Placement placement) {
        final String array = placement.group()
                ? ToolText.str(JsonValues.mapOrEmpty(placement.entry().get(Placement.FOR_EACH)).get("array"))
                : null;
        final List<Map<String, Object>> changes = new ArrayList<>();
        if (placement.change() != null) {
            changes.add(placement.change());
        }
        JsonValues.maps(placement.entry().get(Placement.FIELDS)).stream()
                .filter(field -> field.get(Placement.CHANGE) instanceof Map)
                .forEach(field -> changes.add(JsonValues.mapOrEmpty(field.get(Placement.CHANGE))));
        for (final Map<String, Object> change : changes) {
            final String list = ToolText.str(change.get("list"));
            final String read = array == null
                    ? list
                    : array;
            final String unreadable = unreadable("change reads an old/new list", read);
            if (unreadable != null) {
                return unreadable;
            }
            if (xmlList(read)) {
                // XML's list shape isn't told here: its form alone is checked.
                continue;
            }
            if (array == null && !index.untold(list) && !index.anyHas(list)) {
                return nearest(list);
            }
            final Optional<ChangeList> found = array == null
                    ? changeList(list)
                    : nestedChangeList(array, list);
            if (found.isEmpty()) {
                return (array == null
                        ? list
                        : array + "'s items' " + list) + " isn't an old/new list (its items aren't each a "
                       + "property's name with its old and new values): place its items with a for_each group, or "
                       + "read one with an xpath";
            }
            final ChangeList keys = found.get();
            final Set<String> three = Set.of(keys.nameKey(), keys.oldKey(), keys.newKey());
            for (final String key : List.of("name_key", "old_key", "new_key")) {
                if (change.get(key) != null && !three.contains(ToolText.str(change.get(key)))) {
                    return list + "'s items name each property by " + keys.nameKey() + " and hold its values in "
                           + keys.oldKey() + " and " + keys.newKey() + " (old first, by the keys' names, else the "
                           + "items' order): give those as name_key, old_key and new_key, or leave them out";
                }
            }
            final String name = change.get("name") instanceof final String named
                    ? named
                    : null;
            if (name != null && !keys.names().containsKey(name)) {
                final List<String> close = CloseMatches.closeMatches(name, keys.names().keySet(), SHOWN,
                        CloseMatches.DEFAULT_CUTOFF);
                return list + " has no property named '" + name + "' in the sample" + (close.isEmpty()
                        ? ""
                        : " (did you mean " + String.join(", ", close) + "?)") + "; its properties: "
                       + namesSaid(keys.names());
            }
        }
        return null;
    }

    // The placement with its changes' keys, as the lists' items have them: a key given kept, the rest the sample's
    // (stand-ins where the list can't be read here, the form alone checked).
    private Placement withChangeKeys(final Placement placement) {
        final String array = placement.group()
                ? ToolText.str(JsonValues.mapOrEmpty(placement.entry().get(Placement.FOR_EACH)).get("array"))
                : null;
        final Map<String, List<String>> keys = new LinkedHashMap<>();
        for (final String list : placement.changeLists()) {
            final Optional<ChangeList> found = array == null
                    ? changeList(list)
                    : nestedChangeList(array, list);
            keys.put(list, found.map(changes -> List.of(changes.nameKey(), changes.oldKey(), changes.newKey()))
                    .orElse(List.of("name", "old_value", "new_value")));
        }
        return placement.withChangeKeys(keys);
    }

    // The values of a placement's change in the records given: the property's old and new values, unwrapped.
    private List<String> changeValues(final Placement placement, final BitSet recognised) {
        final Map<String, Object> change = placement.change();
        final String list = ToolText.str(change.get("list"));
        final String name = ToolText.str(change.get("name"));
        final String nameKey = ToolText.str(change.get("name_key"));
        final Set<String> out = new LinkedHashSet<>();
        for (final Object value : heldBy(list, recognised)) {
            for (final Map<?, ?> item : objects(value)) {
                if (!name.equals(item.get(nameKey))) {
                    continue;
                }
                for (final String side : List.of("old_key", "new_key")) {
                    final String held = NameValueLists.changeText(item.get(ToolText.str(change.get(side))));
                    if (!held.isBlank() && !nil.contains(ToolText.strip(held)) && out.size() < VALUES_READ) {
                        out.add(held);
                    }
                }
            }
        }
        return List.copyOf(out);
    }

    // The share of all the source's records (every event type's) that hold a value of the field.
    private double everywhere(final String field) {
        final List<List<String>> values = index.values(field);
        if (values.isEmpty()) {
            return 0;
        }
        final long filled = values.stream()
                .filter(record -> record.stream().anyMatch(value -> !value.isBlank()))
                .count();
        return (double) filled / values.size();
    }

    private static String shortened(final String value) {
        final String one = SPACES.matcher(value.strip()).replaceAll(" ");
        return one.length() <= EXAMPLE_LENGTH
                ? one
                : one.substring(0, EXAMPLE_LENGTH) + "…";
    }

    // The action element's children, one line each in the schema's order (groups per event type, each object of a
    // Source or Destination by its Id alone and cut after the first few, hide Outcome and an object's Path and Name;
    // one line a child gets markedly more fields boxed). Said once per action element, not per event type.
    private List<String> elementLines(final String detail) {
        final Element action;
        try {
            action = schema.resolve(EVENT_DETAIL + detail).getLast().decl();
        } catch (final IllegalArgumentException e) {
            return List.of();
        }
        final List<String> out = new ArrayList<>();
        final List<Child> objects = new ArrayList<>();
        for (final Child child : schema.children(action)) {
            if (DATA.equals(child.name()) || "Meta".equals(child.name())) {
                continue;
            }
            if (child.choice() != null && schema.isObject(child.decl())) {
                objects.add(child);
            } else {
                out.add(childLine(child));
            }
        }
        if (!objects.isEmpty()) {
            out.addFirst(CatalogueCheckResult.ONE_OF_THE_OBJECTS + objectsSaid(objects));
        }
        return out;
    }

    // A child of the action element: its name, whether it must be given or repeats, then what it holds.
    private String childLine(final Child child) {
        final List<String> flags = new ArrayList<>();
        if (child.required()) {
            flags.add("required");
        }
        if (child.repeatable()) {
            flags.add("repeats");
        }
        final String said = flags.isEmpty()
                ? child.name()
                : child.name() + " (" + String.join(", ", flags) + ")";
        if (schema.isLeaf(child.decl())) {
            final List<String> values = valuesOf(child.decl());
            return values.isEmpty()
                    ? said
                    : said + ": one of " + String.join("|", values);
        }
        return said + ": " + holds(child.decl());
    }

    // What an element holds: its leaves (with their values where the schema lists them), the elements below it by
    // their leaves, and the objects it may hold named once.
    private String holds(final Element decl) {
        final List<String> leaves = new ArrayList<>();
        final List<String> nested = new ArrayList<>();
        final List<Child> objects = new ArrayList<>();
        for (final Child child : schema.children(decl)) {
            if (DATA.equals(child.name()) || "Meta".equals(child.name())) {
                continue;
            }
            if (schema.isLeaf(child.decl())) {
                leaves.add(leafSaid(child));
            } else if (schema.isObject(child.decl())) {
                objects.add(child);
            } else {
                final List<String> inner = leavesOf(child.decl());
                if (!inner.isEmpty()) {
                    nested.add(child.name() + "/{" + String.join(", ", inner) + "}");
                }
            }
        }
        final List<String> parts = new ArrayList<>();
        if (!leaves.isEmpty()) {
            parts.add(String.join(", ", leaves));
        }
        if (!nested.isEmpty()) {
            parts.add(String.join(", ", nested));
        }
        if (!objects.isEmpty()) {
            parts.add(CatalogueCheckResult.ONE_OR_MORE_OF_THE_OBJECTS + objectsSaid(objects));
        }
        return String.join("; ", parts);
    }

    // Objects named once: each one's leaves are said once for the whole check, in check.objects_all.
    private String objectsSaid(final List<Child> objects) {
        return String.join(", ", objects.stream().map(Child::name).toList())
               + CatalogueCheckResult.OBJECTS_SAID_END;
    }

    // The objects the action element may hold, each with its own leaves, and first what every one of them has
    // (with only File's leaves given, the leaves of the other objects are boxed far less often than those shown; with
    // each object's own leaves said once, nearly as often). Said once per check.
    private Map<String, String> objectLines(final String detail) {
        final Element action;
        try {
            action = schema.resolve(EVENT_DETAIL + detail).getLast().decl();
        } catch (final IllegalArgumentException e) {
            return Map.of();
        }
        final Map<String, Element> objects = new LinkedHashMap<>();
        objectsBelow(action, objects, 0);
        if (objects.isEmpty()) {
            return Map.of();
        }
        final List<String> shared = new ArrayList<>(schema.children(objects.values().iterator().next()).stream()
                .map(Child::name)
                .toList());
        objects.values().forEach(decl -> shared.retainAll(schema.children(decl).stream().map(Child::name).toList()));
        final Map<String, String> kinds = new HashMap<>();
        objects.forEach((name, decl) -> kinds.putIfAbsent(Objects.requireNonNullElse(schema.typeName(decl), name),
                name));
        final Map<String, String> out = new LinkedHashMap<>();
        if (!shared.isEmpty()) {
            out.put(CatalogueCheckResult.EVERY_OBJECT, described(objects.values().iterator().next(), shared::contains,
                    Set.of(), kinds, 0));
        }
        final Set<String> sharedSet = Set.copyOf(shared);
        // The groups every object has (Classification, Groups, Permissions, Tags): left out below the first level too.
        final Set<String> sharedGroups = schema.children(objects.values().iterator().next()).stream()
                .filter(child -> sharedSet.contains(child.name()) && !schema.isLeaf(child.decl()))
                .map(Child::name)
                .collect(Collectors.toUnmodifiableSet());
        objects.forEach((name, decl) -> {
            final String own = described(decl, child -> !sharedSet.contains(child), sharedGroups, kinds, 0);
            out.put(name, own.isEmpty()
                    ? CatalogueCheckResult.ONLY_WHAT_EVERY_OBJECT_HAS
                    : own);
        });
        return out;
    }

    // The objects an element may hold as one of a choice, looking through the elements holding them (Source,
    // Destination, Results) but not into the objects themselves.
    private void objectsBelow(final Element decl, final Map<String, Element> out, final int depth) {
        for (final Child child : schema.children(decl)) {
            if (DATA.equals(child.name()) || "Meta".equals(child.name()) || schema.isLeaf(child.decl())) {
                continue;
            }
            if (child.choice() != null && schema.isObject(child.decl())) {
                out.putIfAbsent(child.name(), child.decl());
            } else if (!schema.isObject(child.decl()) && depth < OBJECT_DEPTH) {
                objectsBelow(child.decl(), out, depth + 1);
            }
        }
    }

    // What an element holds, in full: its leaves (with their values where the schema lists them), an object it holds
    // by its kind (`From (a User)`), elements holding objects as such, and the elements below it by what they hold;
    // below the first level, the groups every object has (skip) are left out, being said once.
    private String described(final Element decl, final Predicate<String> keep, final Set<String> skip,
                             final Map<String, String> kinds, final int depth) {
        final List<String> parts = new ArrayList<>();
        for (final Child child : schema.children(decl)) {
            if (DATA.equals(child.name()) || "Meta".equals(child.name()) || !keep.test(child.name())
                || (depth > 0 && skip.contains(child.name()))) {
                continue;
            }
            final String kind = kinds.get(schema.typeName(child.decl()));
            if (kind != null && !schema.isLeaf(child.decl())) {
                parts.add(child.name() + " (a " + kind + ")");
                continue;
            }
            if (schema.isLeaf(child.decl())) {
                parts.add(leafSaid(child));
            } else if (schema.isObject(child.decl())) {
                parts.add(child.name() + " (a " + kindOf(child) + ")");
            } else if (schema.children(child.decl()).stream()
                    .anyMatch(inner -> inner.choice() != null && schema.isObject(inner.decl()))) {
                parts.add(child.name() + " (objects)");
            } else if (depth < OBJECT_DEPTH) {
                final String inner = described(child.decl(), ignored -> true, skip, kinds, depth + 1);
                if (!inner.isEmpty()) {
                    parts.add(child.name() + "/{" + inner + "}");
                }
            }
        }
        return String.join(", ", parts);
    }

    // A leaf by its name, with the values it takes where there are few: `Reason{IncorrectPassword|...}`,
    // `Success{true|false}`.
    private String leafSaid(final Child child) {
        final List<String> values = valuesOf(child.decl());
        return values.isEmpty()
                ? child.name()
                : child.name() + "{" + String.join("|", values) + "}";
    }

    // The values a leaf takes: those the schema lists, or true and false for a boolean (with Success shown bare, a
    // source's Result tends to go to Outcome/Description as text; shown as Success{true|false}, it doesn't). None for
    // any other leaf.
    private List<String> valuesOf(final Element decl) {
        final List<String> values = NullSafe.list(schema.enumeration(decl));
        if (values.isEmpty() && BOOLEAN.equals(schema.baseType(decl))) {
            return BOOLEAN_VALUES;
        }
        return values;
    }

    // An object's kind: its schema type's name without the ComplexType ending, else its own name.
    private String kindOf(final Child child) {
        final String type = schema.typeName(child.decl());
        return NullSafe.isNonBlankString(type)
                ? type.replaceFirst("ComplexType$", "")
                : child.name();
    }

    private List<String> leavesOf(final Element decl) {
        return schema.children(decl).stream()
                .filter(child -> !DATA.equals(child.name()) && schema.isLeaf(child.decl()))
                .map(Child::name)
                .toList();
    }

    // EventSource's elements nothing writes yet for the event type (so the client application's name isn't kept as
    // Data beside the Client/IPAddress written): each object's leaves not written, those partly
    // written first, objects whose open leaves are alike listed together (`EventSource/{Device,Server}: ...`), then
    // EventSource's own leaves. Not System: the draft's own (system_name, environment).
    private List<String> sourceHomes(final Set<String> sourceWritten) {
        final String at = ToolText.strip(Placement.EVENT_SOURCE, "/");
        final Element source;
        try {
            source = schema.resolve(at).getLast().decl();
        } catch (final IllegalArgumentException e) {
            return List.of();
        }
        // The open leaves -> the objects that have them, partly written ones first.
        final Map<List<String>, List<String>> partly = new LinkedHashMap<>();
        final Map<List<String>, List<String>> unwritten = new LinkedHashMap<>();
        final List<String> leaves = new ArrayList<>();
        for (final Child child : schema.children(source)) {
            final String path = at + "/" + child.name();
            if (DATA.equals(child.name()) || "Meta".equals(child.name()) || SYSTEM.equals(child.name())) {
                continue;
            }
            if (schema.isLeaf(child.decl())) {
                if (!sourceWritten.contains(path)) {
                    leaves.add(child.name());
                }
                continue;
            }
            final List<String> open = new ArrayList<>();
            for (final Child inner : schema.children(child.decl())) {
                if (!DATA.equals(inner.name()) && !"Meta".equals(inner.name()) && schema.isLeaf(inner.decl())
                    && !sourceWritten.contains(path + "/" + inner.name())) {
                    open.add(inner.name());
                }
            }
            final boolean touched = sourceWritten.stream().anyMatch(written -> written.startsWith(path + "/"));
            if (!open.isEmpty()) {
                (touched
                        ? partly
                        : unwritten).computeIfAbsent(open, ignored -> new ArrayList<>()).add(child.name());
            }
        }
        final List<String> out = new ArrayList<>();
        for (final Map<List<String>, List<String>> objects : List.of(partly, unwritten)) {
            objects.forEach((open, names) -> {
                if (out.size() < SOURCE_GROUPS) {
                    out.add(at + "/" + (names.size() == 1
                            ? names.getFirst()
                            : "{" + String.join(",", names) + "}") + ": " + cappedTo(open, SOURCE_LEAVES_SHOWN));
                }
            });
        }
        if (!leaves.isEmpty()) {
            out.add(at + ": " + cappedTo(leaves, SOURCE_LEAVES_SHOWN));
        }
        return out;
    }

    // An element's children: its leaves by name first, then those holding others, each with the leaf a value most
    // often goes in. A child outside a choice that names something of its own (a Source's Device) is said as a
    // group of its own in `nested` instead, with all its leaves (`Source/Device/Id` alone hides Device's IPAddress,
    // and the addresses get placed in Device/Id); one level only, so the list stays short.
    private String homesIn(final String name, final Element decl, final List<String> nested) {
        final List<String> leaves = new ArrayList<>();
        final List<String> holding = new ArrayList<>();
        // Each nested child's leaves -> the children that have them, said together (`Email/{From,To}: ...`).
        final Map<String, List<String>> own = new LinkedHashMap<>();
        for (final Child child : schema.children(decl)) {
            if (DATA.equals(child.name()) || "Meta".equals(child.name())) {
                continue;
            }
            if (schema.isLeaf(child.decl())) {
                leaves.add(child.name());
            } else if (child.choice() == null && identifiable(child.decl())) {
                own.computeIfAbsent(homesIn(child.decl(), NESTED_LEAVES_SHOWN), ignored -> new ArrayList<>())
                        .add(child.name());
            } else {
                holding.add(child.name() + example(child.decl()));
            }
        }
        own.forEach((its, names) -> nested.add(name + "/" + (names.size() == 1
                ? names.getFirst()
                : "{" + String.join(",", names) + "}") + ": " + its));
        leaves.addAll(holding);
        return capped(leaves);
    }

    // An element's children as [#homesIn(String, Element, List)] says them, those holding others by their example,
    // the most said given.
    private String homesIn(final Element decl, final int most) {
        final List<String> leaves = new ArrayList<>();
        final List<String> holding = new ArrayList<>();
        for (final Child child : schema.children(decl)) {
            if (DATA.equals(child.name()) || "Meta".equals(child.name())) {
                continue;
            }
            if (schema.isLeaf(child.decl())) {
                leaves.add(child.name());
            } else {
                holding.add(child.name() + example(child.decl()));
            }
        }
        leaves.addAll(holding);
        return cappedTo(leaves, most);
    }

    // True for an element that names something of its own: one holding a leaf an example would go to (an Id, a
    // Name...), as a Device or a User does, and a classification or a list of tags doesn't.
    private boolean identifiable(final Element decl) {
        return !schema.isLeaf(decl) && schema.children(decl).stream()
                .anyMatch(child -> PREFERRED_LEAVES.contains(child.name()) && schema.isLeaf(child.decl()));
    }

    private static String capped(final List<String> names) {
        return cappedTo(names, HOMES_SHOWN);
    }

    private static String cappedTo(final List<String> names, final int most) {
        return String.join(", ", names.subList(0, Math.min(most, names.size())))
               + (names.size() > most
                ? ", … " + (names.size() - most) + " more"
                : "");
    }

    // A field whose own fields the records hold too (a held document's, an object's): counted by them.
    private static boolean parent(final String name, final Set<String> names) {
        for (final String other : names) {
            if (other.length() > name.length() + 1 && other.startsWith(name)
                && ".>/[".indexOf(other.charAt(name.length())) >= 0) {
                return true;
            }
        }
        return false;
    }


    // --------------------------------------------------------------------------------


    /// An event type's placements checked.
    ///
    /// @param problems   What is refused where the proposals bring it.
    /// @param unplaced   The schema's required elements nothing writes: refuse confirmation.
    /// @param notChecked The placements whose values aren't checked here (an xpath's, a lookup's): said only.
    /// @param typing     How many fields are typed and kept as Data, or null when its records aren't in the sample.
    /// @param worthALook What its Data fields' and conditions' words name of the schema's other elements
    ///                   ([FieldNameNotes]): said only.
    record Checked(List<String> problems,
                   List<String> unplaced,
                   List<String> notChecked,
                   Typing typing,
                   List<String> worthALook) {

    }


    // --------------------------------------------------------------------------------


    // The keys a field's items have, each once, in the order first seen, and the first item with any.
    private record ItemKeys(List<String> keys, Map<?, ?> first) {

    }


    // An element written, by its children's names.
    private static final class Node {

        private final Map<String, Node> kids = new LinkedHashMap<>();
    }
}

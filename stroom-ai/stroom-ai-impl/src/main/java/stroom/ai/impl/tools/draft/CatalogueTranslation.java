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

package stroom.ai.impl.tools.draft;

import stroom.ai.impl.tools.IpAddresses;
import stroom.ai.impl.tools.JsonValues;
import stroom.ai.impl.tools.ToolRefusal;
import stroom.ai.impl.tools.ToolText;
import stroom.ai.impl.tools.catalogue.Catalogue;
import stroom.ai.impl.tools.catalogue.CatalogueOrder;
import stroom.ai.impl.tools.catalogue.EventType;
import stroom.ai.impl.tools.catalogue.Placement;
import stroom.ai.impl.tools.catalogue.TypeIds;
import stroom.ai.impl.tools.catalogue.Way;
import stroom.ai.impl.tools.generation.Condition;
import stroom.ai.impl.tools.generation.DataNames;
import stroom.ai.impl.tools.generation.DataNaming;
import stroom.ai.impl.tools.generation.DumpMode;
import stroom.ai.impl.tools.generation.ListChange;
import stroom.ai.impl.tools.generation.MappingFacts;
import stroom.ai.impl.tools.generation.XPathFieldReads;
import stroom.ai.impl.tools.sample.NameValueLists;
import stroom.ai.impl.tools.sample.NameValueLists.ChangeList;
import stroom.util.shared.NullSafe;

import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.HashSet;
import java.util.IdentityHashMap;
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
import java.util.regex.Pattern;
import java.util.stream.Stream;

/// The translation's rules from the catalogue of event types (the source notes' `event_types`): one rule per (event
/// type, way of recognising it), in the catalogue's order ([CatalogueOrder#ways]), its `when` the way's conditions;
/// then the rules the catalogue records as keeping records of their own as Unknown on purpose
/// ([Catalogue.KeptUnknown]: heartbeats, say), each as it was; then the catch-all's rule for uncatalogued records
/// (Unknown, their fields kept as Data, `catch_all`), left out after a sole event type, which takes every record; an
/// event type the user dropped is a `drop_when` rule per way.
/// The catalogue comes first and the XSLT follows from it.
///
/// A rule's fields are built from the draft's own rule that took the way's records in the sample (what the draft
/// read stays: severity, names, addresses), then what the catalogue says over it:
///
/// * TypeId fixed: the event type's (Verb-Object), else the default ([TypeIds#defaultTypeId]).
/// * The vendor's code as Data: every `equals`/`one_of` field of the way but the source type field, named after
///   the field's last segment (`System/EventID` is `EventID`), so searching by the code still works.
/// * Description: the record's own message, alone, where the records carry one; else the event type's description
///   (the vendor documentation's text, or the agent's) as fixed text.
/// * The action element's Action and outcome, who acted (a field naming a person, not an address), what was acted
///   on (`affected_as`), the user authenticating for Authenticate.
/// * The fields left over that the way's own records hold, as Data of the action element.
final class CatalogueTranslation {

    /// The catch-all's rule's name.
    static final String CATCH_ALL_NAME = "uncatalogued";
    /// The catch-all's TypeId.
    static final String CATCH_ALL_TYPE_ID = "Unknown";
    /// The catch-all's agreement when the catch-all was confirmed with no reason of its own.
    static final String CATCH_ALL_AGREED = "records no event type recognises (uncatalogued records): the catch-all "
                                          + "confirmed with the catalogue";
    /// Why a field is left out of every rule.
    static final String EMPTY_EVERYWHERE = "empty in every sampled record, so left out of the rules";

    private static final String EVENT_DETAIL = "EventDetail/";
    private static final String TYPE_ID = "EventDetail/TypeId";
    private static final String DESCRIPTION = "EventDetail/Description";
    private static final String UNKNOWN = "Unknown";
    private static final String FIELD = "field";
    private static final String PATH = "path";
    private static final String VALUE = "value";
    private static final String DATA_NAME = "data_name";
    private static final String FIELDS = "fields";
    private static final String WHEN = "when";
    private static final String NAME = "name";
    // The children of the schema's UserComplexType that identify the user (each optional, any one of them).
    private static final Set<String> USER_IDENTIFIERS = Set.of("Id", "Name", "EmailAddress");
    private static final Pattern NOT_NAME = Pattern.compile("[^A-Za-z0-9]+");
    // Where a word starts inside a name written in camel case (SearchQuery, HTTPRequest, Win32Process).
    private static final Pattern WORD_START = Pattern.compile("(?<=[a-z0-9])(?=[A-Z])|(?<=[A-Z])(?=[A-Z][a-z])");
    // The longest a rule name's part telling one of a type's ways apart is.
    private static final int MAX_TOLD_APART = 24;

    private final Map<String, Object> mapping;
    private final List<String> names;
    // Each field's Data Name, worked out when first asked for.
    private Map<String, String> dataNames;
    private final Map<String, List<String>> values;
    private final Catalogue catalogue;
    private final List<Map<String, Object>> detailFields;
    private final DetailCheck detailCheck;
    private final List<Map<String, Object>> records;
    private final WayCheck check;
    private final List<Map<String, Object>> sampled;
    private final List<String> unread = new ArrayList<>();
    // The user's answers of which key of each old/new list holds the value before the change, by the list.
    private final Map<String, String> changeSides;
    // The build's existing mapping's rules, whose names a rule it already has keeps.
    private final List<Map<String, Object>> existingRules;
    // The build's existing mapping's own drop_when entries (not the catalogue's, nor a format's), kept as they are.
    private final List<Map<String, Object>> existingDrops;
    // The names no rule new to the build is given: those kept, and the catch-all's.
    private final Set<String> reserved = new HashSet<>();
    // The catch-all's name: the existing mapping's, else the default.
    private String catchAllName = CATCH_ALL_NAME;
    // The pipeline's stringTruncateLength: the records' drops are counted over them cut so, as processing (and the
    // catalogue's check) reads them.
    private final int stringCut;
    // The fields the plain draft leaves out of every rule on purpose (SourceNotes.NOT_MAPPED): never Data here.
    private final Set<String> notMapped;
    // The fields the build's vendor documentation has: read for an event type no sampled record has.
    private final DocumentedFields documented;
    // What an event type no sampled record has reads that the sample can't check: the documented fields and xpaths
    // kept for its rule.
    private final List<String> unchecked = new ArrayList<>();
    // The fields an event type kept from the documentation reads that neither the records nor a pristine example
    // name: the draft is refused, each said with the fields it likely is.
    private final List<String> unnamed = new ArrayList<>();
    // True for XML input: a documented field is read by an xpath of local names, as the documented event may hold
    // it in another namespace than the records' own.
    private final boolean xmlInput;
    // The event types whose Description is their description as fixed text in place of their records' message, as
    // the user chose.
    private final Set<String> fixedDescriptions;

    @SuppressWarnings("checkstyle:ParameterNumber")
    private CatalogueTranslation(final Map<String, Object> mapping,
                                 final List<String> names,
                                 final Map<String, List<String>> values,
                                 final Catalogue catalogue,
                                 final List<Map<String, Object>> detailFields,
                                 final DetailCheck detailCheck,
                                 final List<Map<String, Object>> records,
                                 final PairMatches matches,
                                 final Map<String, String> changeSides,
                                 final List<Map<String, Object>> existingRules,
                                 final List<Map<String, Object>> existingDrops,
                                 final int stringCut,
                                 final Set<String> notMapped,
                                 final DocumentedFields documented,
                                 final Set<String> fixedDescriptions) {
        this.mapping = mapping;
        this.documented = documented;
        this.fixedDescriptions = Set.copyOf(fixedDescriptions);
        this.xmlInput = List.of("xml", "xml_fragments").contains(ToolText.str(mapping.get("input")));
        this.stringCut = stringCut;
        this.notMapped = Set.copyOf(notMapped);
        this.changeSides = Map.copyOf(changeSides);
        this.existingRules = NullSafe.list(existingRules);
        this.existingDrops = NullSafe.list(existingDrops);
        this.names = new ArrayList<>(names);
        this.values = new LinkedHashMap<>(values);
        this.catalogue = catalogue;
        this.detailFields = detailFields;
        this.detailCheck = detailCheck;
        this.records = NullSafe.list(records);
        this.check = WayCheck.of(mapping, matches);
        this.sampled = JsonValues.maps(mapping.get("events")).stream()
                .filter(rule -> JsonValues.truthy(rule.get(WHEN)))
                .toList();
    }

    /// Replaces the draft's rules with the catalogue's, in place.
    ///
    /// @param mapping        The draft's mapping: `common`, `events` (the draft's own rules, whose fields a way's
    ///                       rule starts from), `extract`, `drop_when`. Changed in place.
    /// @param names          The records' fields.
    /// @param values         Each field's values.
    /// @param catalogue      The catalogue.
    /// @param catchAllReason The catch-all's agreement (allow_unknown), or null when it isn't agreed yet.
    /// @param detailFields   The source notes' entries placing fields under an action element.
    /// @param detailCheck    Why an `event_detail` can't be an action element, or null.
    /// @param records        The sample's records, as the draft reads them.
    /// @param matches        The call's regex matches, each regex's first in a text found once.
    /// @param changeSides    The user's answers of which key of each old/new list holds the value before the change,
    ///                       by the list ([SourceNotes#CHANGE_SIDES]); none where none were given.
    /// @param existingRules  The build's existing mapping's `events` rules ([SourceNotes#EXISTING_RULES]): a rule
    ///                       the build already has keeps its name there ([KeptRuleNames]); none for a new build.
    /// @return What was done: `events` (each rule, said), `not_in_sample` (TypeIds no sampled record has),
    /// `uncatalogued` (how many sampled records no event type recognises), `dropped` and `unread_fields`.
    @SuppressWarnings("checkstyle:ParameterNumber")
    static Map<String, Object> apply(final Map<String, Object> mapping,
                                     final List<String> names,
                                     final Map<String, List<String>> values,
                                     final Catalogue catalogue,
                                     final String catchAllReason,
                                     final List<Map<String, Object>> detailFields,
                                     final DetailCheck detailCheck,
                                     final List<Map<String, Object>> records,
                                     final PairMatches matches,
                                     final Map<String, String> changeSides,
                                     final List<Map<String, Object>> existingRules) {
        return apply(mapping, names, values, catalogue, catchAllReason, detailFields, detailCheck, records, matches,
                changeSides, existingRules, List.of());
    }

    /// Replaces the draft's rules with the catalogue's, in place, as [#apply(Map, List, Map, Catalogue, String, List,
    /// DetailCheck, List, PairMatches, Map, List)] does, keeping the build's existing mapping's own drops: its
    /// `drop_when` entries given, and its `events` rules with `drop: true` (among existingRules), each in its place and
    /// order. Otherwise a fresh draft from the catalogue loses them, so processing changes between drafts with no one
    /// told.
    ///
    /// @param mapping        The draft's mapping, changed in place.
    /// @param names          The records' fields.
    /// @param values         Each field's values.
    /// @param catalogue      The catalogue.
    /// @param catchAllReason Why the catch-all writes Unknown, or null.
    /// @param detailFields   The notes' action element entries.
    /// @param detailCheck    The schema's check of an action element.
    /// @param records        The sample's records, as the draft reads them.
    /// @param matches        The call's regex matches.
    /// @param changeSides    The user's answers of which key of each old/new list holds the value before.
    /// @param existingRules  The build's existing mapping's `events` rules; none for a new build.
    /// @param existingDrops  The build's existing mapping's own `drop_when` entries ([SourceNotes#EXISTING_DROPS]);
    ///                       none for a new build.
    /// @return What was done, as the other form says, and `kept_drops`: the existing drops kept, said.
    @SuppressWarnings("checkstyle:ParameterNumber")
    static Map<String, Object> apply(final Map<String, Object> mapping,
                                     final List<String> names,
                                     final Map<String, List<String>> values,
                                     final Catalogue catalogue,
                                     final String catchAllReason,
                                     final List<Map<String, Object>> detailFields,
                                     final DetailCheck detailCheck,
                                     final List<Map<String, Object>> records,
                                     final PairMatches matches,
                                     final Map<String, String> changeSides,
                                     final List<Map<String, Object>> existingRules,
                                     final List<Map<String, Object>> existingDrops) {
        return apply(mapping, names, values, catalogue, catchAllReason, detailFields, detailCheck, records, matches,
                changeSides, existingRules, existingDrops, LocalCheck.JSON_PARSER_CUT);
    }

    /// As [#apply(Map, List, Map, Catalogue, String, List, DetailCheck, List, PairMatches, Map, List, List)], the
    /// records the mapping's own drop rules drop counted over them cut at the pipeline's stringTruncateLength, as
    /// processing reads them and as the catalogue's check counts them (otherwise a drop rule testing past the cut is
    /// counted as dropping here, and as not dropping in the catch-all's form).
    ///
    /// @param mapping        The draft's mapping, changed in place.
    /// @param names          The records' fields.
    /// @param values         Each field's values.
    /// @param catalogue      The catalogue.
    /// @param catchAllReason Why the catch-all writes Unknown, or null.
    /// @param detailFields   The notes' action element entries.
    /// @param detailCheck    The schema's check of an action element.
    /// @param records        The sample's records, as the draft reads them (whole).
    /// @param matches        The call's regex matches.
    /// @param changeSides    The user's answers of which key of each old/new list holds the value before.
    /// @param existingRules  The build's existing mapping's `events` rules; none for a new build.
    /// @param existingDrops  The build's existing mapping's own `drop_when` entries; none for a new build.
    /// @param stringCut      The pipeline's stringTruncateLength ([LocalCheck#JSON_PARSER_CUT] by default); 0 or
    ///                       less where nothing is cut.
    /// @return What was done, as the other forms say.
    @SuppressWarnings("checkstyle:ParameterNumber")
    static Map<String, Object> apply(final Map<String, Object> mapping,
                                     final List<String> names,
                                     final Map<String, List<String>> values,
                                     final Catalogue catalogue,
                                     final String catchAllReason,
                                     final List<Map<String, Object>> detailFields,
                                     final DetailCheck detailCheck,
                                     final List<Map<String, Object>> records,
                                     final PairMatches matches,
                                     final Map<String, String> changeSides,
                                     final List<Map<String, Object>> existingRules,
                                     final List<Map<String, Object>> existingDrops,
                                     final int stringCut) {
        return apply(mapping, names, values, catalogue, catchAllReason, detailFields, detailCheck, records, matches,
                changeSides, existingRules, existingDrops, stringCut, Set.of());
    }

    /// As [#apply(Map, List, Map, Catalogue, String, List, DetailCheck, List, PairMatches, Map, List, List, int)],
    /// leaving out of every rule's Data (the catch-all's too) and of the Description the fields the plain draft leaves
    /// out on purpose: held texts read into their parts, the other paths of held-XML nodes, a wrapped line, a record
    /// key ([SourceNotes#NOT_MAPPED]). Otherwise rules from the catalogue write held XML, JSON and pairs texts whole as
    /// Data, and held-XML nodes' `//` aliases as Data of their own, where the draft's note says the text itself isn't
    /// mapped.
    ///
    /// @param mapping        The draft's mapping, changed in place.
    /// @param names          The records' fields.
    /// @param values         Each field's values.
    /// @param catalogue      The catalogue.
    /// @param catchAllReason Why the catch-all writes Unknown, or null.
    /// @param detailFields   The notes' action element entries.
    /// @param detailCheck    The schema's check of an action element.
    /// @param records        The sample's records, as the draft reads them (whole).
    /// @param matches        The call's regex matches.
    /// @param changeSides    The user's answers of which key of each old/new list holds the value before.
    /// @param existingRules  The build's existing mapping's `events` rules; none for a new build.
    /// @param existingDrops  The build's existing mapping's own `drop_when` entries; none for a new build.
    /// @param stringCut      The pipeline's stringTruncateLength; 0 or less where nothing is cut.
    /// @param notMapped      The fields the plain draft leaves out of every rule on purpose; none for none.
    /// @return What was done, as the other forms say.
    @SuppressWarnings("checkstyle:ParameterNumber")
    static Map<String, Object> apply(final Map<String, Object> mapping,
                                     final List<String> names,
                                     final Map<String, List<String>> values,
                                     final Catalogue catalogue,
                                     final String catchAllReason,
                                     final List<Map<String, Object>> detailFields,
                                     final DetailCheck detailCheck,
                                     final List<Map<String, Object>> records,
                                     final PairMatches matches,
                                     final Map<String, String> changeSides,
                                     final List<Map<String, Object>> existingRules,
                                     final List<Map<String, Object>> existingDrops,
                                     final int stringCut,
                                     final Set<String> notMapped) {
        return apply(mapping, names, values, catalogue, catchAllReason, detailFields, detailCheck, records, matches,
                changeSides, existingRules, existingDrops, stringCut, notMapped, DocumentedFields.NONE);
    }

    /// As [#apply(Map, List, Map, Catalogue, String, List, DetailCheck, List, PairMatches, Map, List, List, int,
    /// Set)], an event type no sampled record has reading the fields its vendor documentation has that the records
    /// haven't: its actor's and placements' fields at their paths there (for XML input, by an xpath of local names),
    /// its own placements in EventSource in place of the common entries' for its rule, each said in
    /// `unchecked_fields` (unchecked by the sample). A field the documentation hasn't is left out, said, as before.
    ///
    /// @param mapping        The draft's mapping, changed in place.
    /// @param names          The records' fields.
    /// @param values         Each field's values.
    /// @param catalogue      The catalogue.
    /// @param catchAllReason Why the catch-all writes Unknown, or null.
    /// @param detailFields   The notes' action element entries.
    /// @param detailCheck    The schema's check of an action element.
    /// @param records        The sample's records, as the draft reads them (whole).
    /// @param matches        The call's regex matches.
    /// @param changeSides    The user's answers of which key of each old/new list holds the value before.
    /// @param existingRules  The build's existing mapping's `events` rules; none for a new build.
    /// @param existingDrops  The build's existing mapping's own `drop_when` entries; none for a new build.
    /// @param stringCut      The pipeline's stringTruncateLength; 0 or less where nothing is cut.
    /// @param notMapped      The fields the plain draft leaves out of every rule on purpose; none for none.
    /// @param documented     The fields the build's vendor documentation has ([DocumentedFields#NONE] for none).
    /// @return What was done, as the other forms say, and `unchecked_fields` where any.
    @SuppressWarnings("checkstyle:ParameterNumber")
    static Map<String, Object> apply(final Map<String, Object> mapping,
                                     final List<String> names,
                                     final Map<String, List<String>> values,
                                     final Catalogue catalogue,
                                     final String catchAllReason,
                                     final List<Map<String, Object>> detailFields,
                                     final DetailCheck detailCheck,
                                     final List<Map<String, Object>> records,
                                     final PairMatches matches,
                                     final Map<String, String> changeSides,
                                     final List<Map<String, Object>> existingRules,
                                     final List<Map<String, Object>> existingDrops,
                                     final int stringCut,
                                     final Set<String> notMapped,
                                     final DocumentedFields documented) {
        return apply(mapping, names, values, catalogue, catchAllReason, detailFields, detailCheck, records, matches,
                changeSides, existingRules, existingDrops, stringCut, notMapped, documented, Set.of());
    }

    /// As [#apply(Map, List, Map, Catalogue, String, List, DetailCheck, List, PairMatches, Map, List, List, int,
    /// Set, DocumentedFields)], an event type the user chose a description for over its records' message (the
    /// vendor's, or one drawing on both, in the catalogue's documented step) writing that description as fixed text
    /// in place of the message, which is kept as Data.
    ///
    /// @param mapping           The draft's mapping, changed in place.
    /// @param names             The records' fields.
    /// @param values            Each field's values.
    /// @param catalogue         The catalogue.
    /// @param catchAllReason    Why the catch-all writes Unknown, or null.
    /// @param detailFields      The notes' action element entries.
    /// @param detailCheck       The schema's check of an action element.
    /// @param records           The sample's records, as the draft reads them (whole).
    /// @param matches           The call's regex matches.
    /// @param changeSides       The user's answers of which key of each old/new list holds the value before.
    /// @param existingRules     The build's existing mapping's `events` rules; none for a new build.
    /// @param existingDrops     The build's existing mapping's own `drop_when` entries; none for a new build.
    /// @param stringCut         The pipeline's stringTruncateLength; 0 or less where nothing is cut.
    /// @param notMapped         The fields the plain draft leaves out of every rule on purpose; none for none.
    /// @param documented        The fields the build's vendor documentation has ([DocumentedFields#NONE] for none).
    /// @param fixedDescriptions The TypeIds whose Description is their description, fixed
    ///                          ([SourceNotes#FIXED_DESCRIPTIONS]).
    /// @return What was done, as the other forms say.
    @SuppressWarnings("checkstyle:ParameterNumber")
    static Map<String, Object> apply(final Map<String, Object> mapping,
                                     final List<String> names,
                                     final Map<String, List<String>> values,
                                     final Catalogue catalogue,
                                     final String catchAllReason,
                                     final List<Map<String, Object>> detailFields,
                                     final DetailCheck detailCheck,
                                     final List<Map<String, Object>> records,
                                     final PairMatches matches,
                                     final Map<String, String> changeSides,
                                     final List<Map<String, Object>> existingRules,
                                     final List<Map<String, Object>> existingDrops,
                                     final int stringCut,
                                     final Set<String> notMapped,
                                     final DocumentedFields documented,
                                     final Set<String> fixedDescriptions) {
        return new CatalogueTranslation(mapping, names, values, catalogue, detailFields, detailCheck, records,
                matches, changeSides, existingRules, existingDrops, stringCut, notMapped, documented,
                fixedDescriptions).apply(catchAllReason);
    }

    // The Name of a field's Data: the item it holds, told apart from another field's of the same item name over the
    // records' fields (never a path). A key of JSON by its path below the field holding the JSON, told apart from
    // another Data of its event only where one is named alike (DataNames.apartInEvents, once the draft is made).
    private String dataName(final String field) {
        final DataNaming naming = naming();
        if (naming.keysBelowHolder(field) != null) {
            return DataNames.itemName(field, naming);
        }
        if (dataNames == null) {
            dataNames = DataNames.itemNames(names);
        }
        return dataNames.getOrDefault(field, DataNames.itemName(field));
    }

    // What the mapping's fields are, as their Data are named: keys of JSON named by their path below the field holding
    // the JSON.
    private DataNaming naming() {
        return DataNaming.of(mapping);
    }

    // What an entry writes: its path, and a Data's name with it (several Data share a path).
    private static String writtenKey(final Map<String, Object> entry) {
        final String path = ToolText.str(entry.get(PATH));
        return entry.get(DATA_NAME) == null
                ? path
                : path + "[" + entry.get(DATA_NAME) + "]";
    }

    /// @param fieldName A field's name, as conditions name it.
    /// @param naming    What the mapping's fields are.
    /// @return The Data name the vendor's code in it is written under ([VendorCode#dataName(String, DataNaming)]).
    static String vendorCodeName(final String fieldName, final DataNaming naming) {
        return VendorCode.dataName(fieldName, naming);
    }

    @SuppressWarnings("unchecked")
    private Map<String, Object> apply(final String catchAllReason) {
        final List<Map<String, Object>> common = (List<Map<String, Object>>) mapping.computeIfAbsent("common",
                key -> new ArrayList<>());
        // Each rule writes its own TypeId: not one read from a field for every record.
        common.removeIf(entry -> TYPE_ID.equals(entry.get(PATH)));
        captured();
        // The fields empty in every sampled record, each said once among those not read.
        List.copyOf(names).forEach(this::emptyEverywhere);
        final List<String> rest = rest(common);
        final List<Map<String, Object>> rules = new ArrayList<>();
        final List<String> keptDrops = new ArrayList<>();
        final List<Map<String, Object>> drops = withExistingDrops(JsonValues.maps(mapping.get("drop_when")),
                keptDrops);
        // The draft's events rules with drop: true, kept ahead of the catch-all (the events list is replaced): they
        // drop the records no event type recognises, as they did, so the catch-all's count of what the mapping's drop
        // rules drop is true (otherwise a draft's drop: true rule is discarded, yet its records are said to be dropped,
        // and the applied draft writes them as Unknown).
        final List<Map<String, Object>> keptDropRules = dropRules(JsonValues.maps(mapping.get("events")));
        // The existing mapping's own drop: true rules the draft doesn't have, each kept where it was.
        final List<Map.Entry<Integer, Map<String, Object>>> existingDropRules = existingDropRules(keptDropRules);
        // The mapping's own drop rules (the draft's), before the catalogue's are added: the uncatalogued records
        // they drop are counted apart from those the catch-all writes as Unknown.
        final List<List<Condition>> ownDrops = Stream.of(drops.stream(), keptDropRules.stream(),
                        existingDropRules.stream().map(Map.Entry::getValue))
                .flatMap(Function.identity())
                .map(drop -> WayCheck.conditions(drop.get(WHEN)))
                .filter(when -> when != null && !when.isEmpty())
                .toList();
        final List<String> said = new ArrayList<>();
        final List<String> notInSample = new ArrayList<>();
        final List<String> dropped = new ArrayList<>();
        final Set<String> ruleNames = new LinkedHashSet<>();
        final Set<Map<String, Object>> recognised = Collections.newSetFromMap(new IdentityHashMap<>());
        boolean sole = false;
        final Set<String> seenTypes = new LinkedHashSet<>();
        final List<CatalogueOrder.WayOf> ways = ways();
        final List<CatalogueOrder.WayOf> written = ways.stream().filter(wayOf -> !wayOf.type().drop()).toList();
        final KeptRuleNames kept = keptNames(written);
        for (final CatalogueOrder.WayOf wayOf : ways) {
            final EventType type = wayOf.type();
            final String typeId = typeId(type);
            final List<Map<String, Object>> own = check.recognised(wayOf.way().when(), records);
            recognised.addAll(own);
            if (!own.isEmpty()) {
                seenTypes.add(typeId);
            }
            if (type.drop()) {
                if (!wayOf.way().when().isEmpty()) {
                    final Map<String, Object> drop = new LinkedHashMap<>();
                    drop.put("reason", SourceNotes.DROPPED_REASON + ": " + typeId);
                    drop.put(WHEN, whenJson(wayOf.way()));
                    if (!drops.contains(drop)) {
                        drops.add(drop);
                    }
                    dropped.add(typeId);
                }
                continue;
            }
            final Map<String, Object> rule = rule(type, typeId, wayOf.way(), own, common, rest);
            rule.put(NAME, name(kept.nameOf(written.indexOf(wayOf)), typeId, wayOf, ruleNames));
            if (wayOf.way().when().isEmpty()) {
                sole = true;
                rule.remove(WHEN);
            }
            rules.add(rule);
            said.add(typeId + " (" + (wayOf.way().when().isEmpty()
                    ? "every record"
                    : String.join(" and ", wayOf.way().when().stream().map(MappingFacts::conditionWords).toList()))
                     + ") -> " + detail(type));
        }
        for (final EventType type : catalogue.eventTypes()) {
            final String typeId = typeId(type);
            if (!type.drop() && !seenTypes.contains(typeId) && !records.isEmpty()) {
                notInSample.add(typeId);
            }
        }
        if (!sole) {
            // After every event type's rules: only what none recognises is dropped, as before the catch-all.
            keptDropRules.forEach(rule -> {
                rule.put(NAME, unique(ToolText.str(rule.get(NAME)), ruleNames));
                rules.add(rule);
            });
        }
        for (final Map.Entry<Integer, Map<String, Object>> existing : existingDropRules) {
            // In its place among the rules (before a sole rule taking every record, which would leave it unreached).
            final Map<String, Object> rule = new LinkedHashMap<>(existing.getValue());
            rule.put(NAME, unique(ToolText.str(rule.get(NAME)), ruleNames));
            rules.add(Math.min(existing.getKey(), sole
                    ? Math.max(0, rules.size() - 1)
                    : rules.size()), rule);
            keptDrops.add("rule '" + rule.get(NAME) + "' (drop: true)");
        }
        final List<String> keptUnknown = new ArrayList<>();
        int keptAt = sole
                ? soleAt(rules)
                : rules.size();
        for (final Catalogue.KeptUnknown keptRule : catalogue.keptUnknown()) {
            // Before the catch-all (or a sole rule taking every record, which would leave it unreached).
            recognised.addAll(check.recognised(keptRule.when(), records));
            final Map<String, Object> rule = keptUnknownRule(keptRule, common);
            rule.put(NAME, unique(NullSafe.nonBlankStringElse(keptRule.name(), "kept_unknown"), ruleNames));
            rules.add(keptAt++, rule);
            keptUnknown.add(rule.get(NAME) + " (" + String.join(" and ", keptRule.when().stream()
                    .map(MappingFacts::conditionWords).toList()) + ") -> Unknown, as agreed: "
                            + keptRule.allowUnknown());
        }
        if (!sole) {
            rules.add(catchAll(common, catchAllReason));
        }
        if (!unnamed.isEmpty()) {
            throw new ToolRefusal("An event type kept from the vendor documentation, with no sampled record, reads a "
                                  + "field neither the records nor a pristine example of the documentation name: "
                                  + String.join("; ", unnamed) + ". Give each as record_fields names it (or as the "
                                  + "pristine example read as a record of the feed names it) in the event type's "
                                  + "placements or actor (catalogue_event_types), then draft again.");
        }
        mapping.put("events", rules);
        if (drops.isEmpty()) {
            mapping.remove("drop_when");
        } else {
            mapping.put("drop_when", drops);
        }
        final Map<String, Object> applied = new LinkedHashMap<>();
        applied.put("events", said);
        applied.put("not_in_sample", notInSample);
        // Uncatalogued: no event type's way recognises them, nor may (a condition that can't be told here); those
        // the mapping's own drop rules drop, or may drop, counted apart, as the catalogue's check counts them.
        final List<Map<String, Object>> uncatalogued = sole
                ? List.of()
                : records.stream().filter(record -> !recognised.contains(record)).toList();
        int droppedByMapping = 0;
        int mayBeDropped = 0;
        for (final Map<String, Object> record : uncatalogued) {
            final Map<String, Object> asProcessed = asProcessed(record);
            Verdict byOwnDrops = Verdict.DOESNT;
            for (final List<Condition> when : ownDrops) {
                byOwnDrops = byOwnDrops.or(check.verdict(when, asProcessed));
            }
            if (byOwnDrops == Verdict.HOLDS) {
                droppedByMapping++;
            } else if (byOwnDrops == Verdict.UNKNOWN) {
                mayBeDropped++;
            }
        }
        applied.put("uncatalogued", uncatalogued.size() - droppedByMapping - mayBeDropped);
        if (droppedByMapping > 0) {
            applied.put("uncatalogued_dropped", droppedByMapping);
        }
        if (mayBeDropped > 0) {
            applied.put("uncatalogued_may_be_dropped", mayBeDropped);
        }
        applied.put("dropped", dropped);
        applied.put("unread_fields", unread);
        if (!unchecked.isEmpty()) {
            applied.put("unchecked_fields", unchecked);
        }
        if (!keptDrops.isEmpty()) {
            applied.put("kept_drops", keptDrops);
        }
        if (!keptUnknown.isEmpty()) {
            applied.put("kept_unknown", keptUnknown);
        }
        return applied;
    }

    // Where the sole rule taking every record is among the rules: the first without conditions.
    private static int soleAt(final List<Map<String, Object>> rules) {
        for (int n = 0; n < rules.size(); n++) {
            if (!rules.get(n).containsKey(WHEN)) {
                return n;
            }
        }
        return rules.size();
    }

    // A rule the catalogue records as keeping its records as Unknown on purpose: its conditions, its TypeId (Unknown
    // by default) and Description, the records' fields as Unknown's Data (as the catch-all keeps them), and the
    // user's agreement.
    private Map<String, Object> keptUnknownRule(final Catalogue.KeptUnknown kept,
                                                final List<Map<String, Object>> common) {
        final List<Map<String, Object>> fields = new ArrayList<>();
        fields.add(entry(PATH, TYPE_ID, VALUE, NullSafe.nonBlankStringElse(kept.typeId(), CATCH_ALL_TYPE_ID)));
        if (NullSafe.isNonBlankString(kept.description())) {
            fields.add(entry(PATH, DESCRIPTION, VALUE, kept.description()));
        }
        fields.addAll(unknownData(common, EVENT_DETAIL + UNKNOWN + "/Data"));
        final Map<String, Object> rule = new LinkedHashMap<>();
        rule.put(WHEN, whenJson(new Way(kept.when(), List.of())));
        rule.put(FIELDS, fields);
        rule.put("allow_unknown", NullSafe.nonBlankStringElse(kept.allowUnknown(), CATCH_ALL_AGREED));
        if (kept.keepUnknown()) {
            rule.put("keep_unknown", true);
        }
        return rule;
    }

    // A record as processing reads it: a JSON input's strings cut at the pipeline's stringTruncateLength.
    @SuppressWarnings("unchecked")
    private Map<String, Object> asProcessed(final Map<String, Object> record) {
        if (stringCut <= 0 || !"json".equals(mapping.get("input"))) {
            return record;
        }
        return (Map<String, Object>) LocalCheck.cutStrings(record, stringCut);
    }

    // The draft's drop_when with the existing mapping's own drops: in the existing order, each of the draft's that
    // matches an existing one (by its reason or conditions) in that one's place, then the draft's others.
    private List<Map<String, Object>> withExistingDrops(final List<Map<String, Object>> fresh,
                                                        final List<String> kept) {
        if (existingDrops.isEmpty()) {
            return new ArrayList<>(fresh);
        }
        final List<Map<String, Object>> out = new ArrayList<>();
        for (final Map<String, Object> existing : existingDrops) {
            final Map<String, Object> same = fresh.stream()
                    .filter(drop -> sameDrop(drop, existing))
                    .findFirst()
                    .orElse(null);
            if (same == null) {
                out.add(new LinkedHashMap<>(existing));
                kept.add("drop_when '" + ToolText.str(existing.get("reason")) + "'");
            } else if (!out.contains(same)) {
                out.add(same);
            }
        }
        fresh.stream().filter(drop -> !out.contains(drop)).forEach(out::add);
        return out;
    }

    private static boolean sameDrop(final Map<String, Object> one, final Map<String, Object> other) {
        return Objects.equals(one.get("reason"), other.get("reason")) || Objects.equals(one.get(WHEN),
                other.get(WHEN));
    }

    // The existing mapping's drop: true rules (with conditions) that none of the draft's has the conditions of, each
    // with its position among the existing rules.
    private List<Map.Entry<Integer, Map<String, Object>>> existingDropRules(
            final List<Map<String, Object>> fresh) {
        final List<Map.Entry<Integer, Map<String, Object>>> out = new ArrayList<>();
        for (int n = 0; n < existingRules.size(); n++) {
            final Map<String, Object> rule = existingRules.get(n);
            if (JsonValues.truthy(rule.get("drop")) && JsonValues.truthy(rule.get(WHEN))
                && fresh.stream().noneMatch(own -> Objects.equals(own.get(WHEN), rule.get(WHEN)))) {
                out.add(Map.entry(n, rule));
            }
        }
        return out;
    }

    // The rules of an events list that drop their records (drop: true) by conditions that read, each a copy; one
    // with no conditions (it would take every record) is left out, as the catalogue's rules settle those records.
    private static List<Map<String, Object>> dropRules(final List<Map<String, Object>> events) {
        final List<Map<String, Object>> out = new ArrayList<>();
        for (final Map<String, Object> rule : events) {
            final List<Condition> when = JsonValues.truthy(rule.get("drop"))
                    ? WayCheck.conditions(rule.get(WHEN))
                    : null;
            if (when != null && !when.isEmpty()) {
                final Map<String, Object> kept = new LinkedHashMap<>(rule);
                if (NullSafe.isBlankString(ToolText.str(kept.get(NAME)))) {
                    kept.put(NAME, "drop");
                }
                out.add(kept);
            }
        }
        return out;
    }

    // Every way of recognising the event types, in the catalogue's order, then a sole event type's (recognised by
    // every record: no way given), which takes every record, so last.
    private List<CatalogueOrder.WayOf> ways() {
        final List<CatalogueOrder.WayOf> ways = new ArrayList<>(CatalogueOrder.ways(catalogue));
        catalogue.eventTypes().stream()
                .filter(type -> type.recognisedBy().isEmpty())
                .forEach(type -> ways.add(new CatalogueOrder.WayOf(type, 0, new Way(List.of(), List.of()))));
        return ways;
    }

    // One rule for one way of recognising an event type: the draft's own rule that took the way's records first, so
    // what the draft read stays (otherwise a catalogue rule writes one fixed description over each record's message,
    // and loses the severity, names and addresses the sample's rule had), then what the catalogue says over it.
    private Map<String, Object> rule(final EventType type,
                                     final String typeId,
                                     final Way way,
                                     final List<Map<String, Object>> own,
                                     final List<Map<String, Object>> common,
                                     final List<String> rest) {
        final String detail = detail(type);
        final String prefix = EVENT_DETAIL + detail + "/";
        final List<Map<String, Object>> fields = new ArrayList<>();
        final Map<String, Object> like = covering(own);
        if (like != null) {
            for (final Map<String, Object> field : JsonValues.maps(like.get(FIELDS))) {
                final String path = ToolText.str(field.get(PATH));
                if (TYPE_ID.equals(path)) {
                    continue;
                }
                if (field.get(FIELD) instanceof final String read && emptyEverywhere(read)
                    && !placedByType(type, read, heldJson())) {
                    // Empty in every sampled record: nothing to write (a time field empty in all 1,547 records would
                    // otherwise be drafted into several rules, each then warned of).
                    continue;
                }
                if (path.startsWith(EVENT_DETAIL) && path.chars().filter(c -> c == '/').count() >= 2
                    && !path.startsWith(prefix)) {
                    // Under another action element (Unknown, or the draft's guess): its Data move to the event type's;
                    // its other children are that element's, not this one's.
                    if (path.endsWith("/Data") && JsonValues.truthy(field.get(DATA_NAME))) {
                        final Map<String, Object> moved = new LinkedHashMap<>(field);
                        moved.put(PATH, prefix + "Data");
                        fields.add(moved);
                    }
                    continue;
                }
                fields.add(new LinkedHashMap<>(field));
            }
        }
        fields.addFirst(entry(PATH, TYPE_ID, VALUE, typeId));
        description(type, own, common, fields);
        if (NullSafe.isNonBlankString(type.action())) {
            put(fields, entry(PATH, prefix + "Action", VALUE, type.action()));
        }
        success(type, prefix, fields);
        // Who acted, where the catalogue says: only a field of the records, and not one holding addresses (otherwise a
        // firewall's source address is given as the actor of records naming no user).
        // No sampled record of it (one kept from the documentation): its fields can't be read from the records.
        final boolean unsampled = own.isEmpty() && !records.isEmpty();
        final String actor = person(type.actor());
        // How the actor is read: its field, else (no sampled record) as the documentation has it.
        Map<String, Object> actorReading = actor == null
                ? null
                : entry(FIELD, actor);
        if (actor == null && NullSafe.isNonBlankString(type.actor()) && unsampled) {
            checkNamed(type, "actor", type.actor());
        }
        if (actor == null && NullSafe.isNonBlankString(type.actor())) {
            actorReading = field(type.actor()) == null && unsampled
                    ? documentedReading(type.actor())
                    : null;
            if (actorReading != null) {
                unchecked.add(typeId + ": actor '" + type.actor() + "' read as the documentation has it ("
                              + readingWords(actorReading) + ")");
            } else {
                unread.add(typeId + ": actor '" + type.actor() + "'" + (field(type.actor()) == null
                        ? " isn't a field of the records"
                        : " holds addresses, not a user"));
            }
        }
        if (actorReading != null) {
            put(fields, at("EventSource/User/Id", actorReading));
        }
        final Set<String> placed = placements(type, typeId, detail, fields, pathsOf(common), unsampled);
        itemsLeftOver(type, detail, placed, fields);
        final Map<String, Object> user = actorReading != null
                ? actorReading
                : common.stream()
                        .filter(entry -> "EventSource/User/Id".equals(entry.get(PATH)) && JsonValues.truthy(
                                entry.get(FIELD)))
                        .map(entry -> entry(FIELD, ToolText.str(entry.get(FIELD))))
                        .findFirst()
                        .orElse(null);
        if ("Authenticate".equals(detail) && user != null && !hasPath(fields, "EventDetail/Authenticate/User/Id")
            && fields.stream().map(field -> ToolText.str(field.get(PATH))).noneMatch(path -> givesWho(prefix,
                path))) {
            // Unless a placement gives who (or what) authenticated: one of the schema's choice.
            // The schema wants the user authenticating: the one the event is about.
            fields.add(at("EventDetail/Authenticate/User/Id", user));
        }
        final Set<String> readHere = readBy(fields);
        fields.addAll(detailFields.stream()
                .filter(field -> ToolText.str(field.get(PATH)).startsWith(prefix)
                                 && !hasPath(fields, ToolText.str(field.get(PATH))))
                // Where another source type group placed the field: only where the event type doesn't read it.
                .filter(field -> !JsonValues.truthy(field.get(FieldPlacements.OFFERED))
                                 || !readHere.contains(ToolText.str(field.get(FIELD))))
                .map(CatalogueTranslation::withoutOffered)
                .toList());
        // The vendor's code, as Data named after its field, so searching by it still works.
        final Set<String> read = readBy(fields);
        read.addAll(placed);
        for (final String code : vendorCodeFields(way)) {
            if (placed.contains(code)) {
                // Placed (written to an element, not also_data): the element holds it, searched there.
                continue;
            }
            if (atGenerator(code, common) || atGenerator(code, fields)) {
                // What emitted the event, its Generator: searched there, so the code is kept without a Data copy.
                read.add(code);
                continue;
            }
            final String dataName = vendorCodeName(code, naming());
            fields.removeIf(field -> code.equals(field.get(FIELD)) && JsonValues.truthy(field.get(DATA_NAME))
                                     && ToolText.str(field.get(PATH)).endsWith("/Data"));
            fields.add(entry(PATH, prefix + "Data", DATA_NAME, dataName, FIELD, code));
            read.add(code);
        }
        // The fields left over that the way's own records hold (all of them where the sample has none), and the
        // names its pattern's groups read, as Data: not one the rule already reads.
        final List<String> leftOver = new ArrayList<>(heldBy(own, rest));
        way.names().stream().filter(name -> !leftOver.contains(name)).forEach(leftOver::add);
        for (final String name : leftOver) {
            if (!read.contains(name) && !emptyEverywhere(name)) {
                fields.add(entry(PATH, prefix + "Data", DATA_NAME, dataName(name), FIELD, name));
                read.add(name);
            }
        }
        // A placed field the placement keeps as Data too (also_data, or one converting the value), once: each field
        // of the records it reads, whatever reads it (a field, any_of, an xpath).
        for (final Placement placement : type.allPlacements()) {
            if (UNKNOWN.equals(detail) || !keepsData(placement)) {
                continue;
            }
            for (final String kept : placement.reads(heldJson())) {
                if (field(kept) != null && fields.stream()
                        .noneMatch(field -> kept.equals(field.get(FIELD)) && field.get(DATA_NAME) != null)) {
                    fields.add(entry(PATH, prefix + "Data", DATA_NAME, dataName(kept), FIELD, kept));
                }
            }
        }
        final Map<String, Object> rule = new LinkedHashMap<>();
        rule.put(NAME, typeId);
        rule.put(WHEN, whenJson(way));
        rule.put(FIELDS, fields);
        // Unknown is not agreed here: build_translation_xslt puts it to the user with the records it catches.
        return rule;
    }

    // The catch-all's rule: Unknown, every field of the records not read in common kept as Data; or, when the
    // catalogue's catch-all has its own translation (a hand-written last rule writing a real event, read back by
    // rebuild_mapping), that event, the fields kept as Data of its action element.
    private Map<String, Object> catchAll(final List<Map<String, Object>> common, final String reason) {
        final Catalogue.CatchAll.Translation own = catalogue.catchAll().translation();
        final String detail = own == null || NullSafe.isBlankString(own.eventDetail())
                ? UNKNOWN
                : ToolText.strip(own.eventDetail().strip(), "/").split("/")[0];
        final String data = EVENT_DETAIL + detail + "/Data";
        final Set<String> inCommon = readBy(common);
        final List<Map<String, Object>> fields = new ArrayList<>();
        fields.add(entry(PATH, TYPE_ID, VALUE, own == null || NullSafe.isBlankString(own.typeId())
                ? CATCH_ALL_TYPE_ID
                : own.typeId()));
        if (own != null && NullSafe.isNonBlankString(own.action())) {
            fields.add(entry(PATH, EVENT_DETAIL + detail + "/Action", VALUE, own.action()));
        }
        if (own != null && NullSafe.isNonBlankString(own.description())) {
            fields.add(entry(PATH, DESCRIPTION, VALUE, own.description()));
        }
        if (UNKNOWN.equals(detail)) {
            fields.addAll(unknownData(common, data));
        } else {
            for (final String name : names) {
                if (!inCommon.contains(name) && !notMapped.contains(name)
                    && !NullSafe.isEmptyCollection(values.get(name)) && !emptyEverywhere(name)) {
                    fields.add(entry(PATH, data, DATA_NAME, dataName(name), FIELD, name));
                }
            }
        }
        final Map<String, Object> rule = new LinkedHashMap<>();
        rule.put(NAME, catchAllName);
        rule.put(FIELDS, fields);
        if (reason != null && UNKNOWN.equals(detail)) {
            rule.put("allow_unknown", reason);
        }
        rule.put("catch_all", true);
        return rule;
    }

    // The records' fields an Unknown rule keeps as Data: each field not read in common, not left out on purpose and
    // holding a value; the first field where every one is read in common, as an Unknown with no Data has no action
    // element's content.
    private List<Map<String, Object>> unknownData(final List<Map<String, Object>> common, final String data) {
        final Set<String> inCommon = readBy(common);
        final List<Map<String, Object>> out = new ArrayList<>();
        for (final String name : names) {
            if (!inCommon.contains(name) && !notMapped.contains(name) && !NullSafe.isEmptyCollection(values.get(name))
                && !emptyEverywhere(name)) {
                out.add(entry(PATH, data, DATA_NAME, dataName(name), FIELD, name));
            }
        }
        if (out.isEmpty() && !names.isEmpty()) {
            final String first = names.stream().filter(name -> !notMapped.contains(name)).findFirst()
                    .orElse(names.getFirst());
            out.add(entry(PATH, data, DATA_NAME, dataName(first), FIELD, first));
        }
        return out;
    }

    // The event type's typed placements ([Placement]), `affected`'s included, as entries of the rule in place of any
    // with their paths; the entries of other sources reading a placed field below the action element (the draft's
    // Data of it, say) taken out, as each field is written once (kept as Data too only where the placement says
    // also_data, or converts the value). A placement reading a field the records haven't is left out, said; for an
    // event type no sampled record has (unsampled), one reading a field the vendor documentation has is read at its
    // path there, its own placements in EventSource take the common entries' place for its rule, and its xpaths are
    // kept, each said as unchecked by the sample. The fields placed (not also kept as Data) are returned.
    private Set<String> placements(final EventType type,
                                   final String typeId,
                                   final String detail,
                                   final List<Map<String, Object>> fields,
                                   final Set<String> commonPaths,
                                   final boolean unsampled) {
        final Set<String> placed = new LinkedHashSet<>();
        if (UNKNOWN.equals(detail)) {
            return placed;
        }
        final String prefix = EVENT_DETAIL + detail + "/";
        final Set<Map<String, Object>> written = Collections.newSetFromMap(new IdentityHashMap<>());
        for (final Placement given : type.allPlacements()) {
            if (!given.inEventSource() && given.pathBelow(detail) == null) {
                continue;
            }
            if (unsampled && given.field() != null) {
                checkNamed(type, "placement '" + given.path() + "'", given.field());
            }
            final Placement placement = unsampled
                    ? documentedPlacement(typeId, given)
                    : given;
            if (!unsampled && placement.inEventSource() && !placement.eventSourceData()
                && placement.writesFromRoot(detail).stream().anyMatch(commonPaths::contains)) {
                // The common entries write it for every event (the catalogue's check refuses such a placement).
                unread.add(typeId + ": placement '" + placement.path() + "' is written by the common entries for "
                           + "every event, so left out");
                continue;
            }
            // Read as the documentation has it: not a field of the records, as said.
            final boolean documentedRead = placement != given;
            if (placement.field() != null && field(placement.field()) == null && !documentedRead) {
                unread.add(typeId + ": " + (type.placements().contains(given)
                        ? "placement '" + placement.path() + "' reads '" + placement.field() + "', which"
                        : "affected '" + placement.field() + "'") + " isn't a field of the records");
                continue;
            }
            final Placement paired = withPairKeys(placement);
            if (paired == null) {
                unread.add(typeId + ": placement '" + placement.path() + "' reads a pair of '"
                           + placement.pair().get("list") + "', which isn't a name/value list of the records");
                continue;
            }
            final Placement keyed = withChangeKeys(paired);
            if (keyed == null) {
                unread.add(typeId + ": placement '" + placement.path() + "' reads a change of "
                           + String.join(", ", placement.changeLists()) + ", which isn't an old/new list of the "
                           + "records");
                continue;
            }
            // A change is two entries, its Before snapshot's and its After's; one only where the event type places
            // the other snapshot's object itself (each snapshot's object as its own placement says).
            final List<Map<String, Object>> entries = new ArrayList<>(keyed.mappingEntries(detail));
            if (entries.size() > 1 && otherSidePlaced(type, keyed, detail)) {
                entries.removeIf(entry -> !keyed.fullPath(detail).equals(entry.get(PATH)));
            }
            if (keyed.eventSourceData()) {
                // A Data of an element of EventSource (a logger's name at EventSource/System/Data): named as the
                // vendor's code is, as every route names a field's Data.
                final String dataName = vendorCodeName(keyed.field(), naming());
                entries.forEach(entry -> entry.put(DATA_NAME, dataName));
            }
            // What it writes: an element by its path, a Data by its path and name (another Data there is kept).
            final Set<String> paths = new HashSet<>();
            entries.forEach(entry -> paths.add(writtenKey(entry)));
            // What it reads, an xpath's fields too (otherwise a key of JSON held in a field, placed by an xpath, is
            // kept as Data as well).
            final Set<String> inputs = placement.reads(heldJson());
            // Another placement of the same field is kept: a field may be typed in two places.
            fields.removeIf(existing -> {
                final String path = ToolText.str(existing.get(PATH));
                return paths.contains(writtenKey(existing))
                       || !written.contains(existing) && path.startsWith(prefix)
                          && existing.get(FIELD) instanceof final String read && inputs.contains(read)
                          && !(keepsData(placement) && path.endsWith("/Data"));
            });
            fields.addAll(entries);
            written.addAll(entries);
            if (keyed.pair() != null && placement.alsoData()) {
                // The pair kept as Data too, named by its name: the list's Data per pair leaves it out.
                fields.add(entry(PATH, prefix + "Data", DATA_NAME, ToolText.str(keyed.pair().get(NAME)), "pair",
                        keyed.pair()));
            }
            if (!keepsData(placement)) {
                placed.addAll(inputs);
            }
        }
        return placed;
    }

    // The keys of a placed group's items its fields don't read, kept as Data (otherwise a folder's items, a moved
    // item's message id and parent folder, a member's role, an attendee's role and times are in no Event, not even as
    // Data, as the array counts as placed whole). Inside each item's own element, where the schema lets it hold Data
    // (the item's Folder holds its FolderItems, not a Data group beside the folders matched to them only by position);
    // else as a Data group over the same array at the action element. A group reading each item whole, or keeping the
    // array as Data too, has none. An old/new list inside the items of a group in an Update's snapshot is the
    // snapshots' ([SnapshotChanges] writes it as a Data per property of each), not Data again (otherwise the targets'
    // property changes are written as their raw JSON text in a Data group at the Update beside the snapshots).
    private void itemsLeftOver(final EventType type,
                               final String detail,
                               final Set<String> placed,
                               final List<Map<String, Object>> fields) {
        if (UNKNOWN.equals(detail)) {
            return;
        }
        // The keys read of each array's items, over every group placing them (a Source's and a Destination's, say);
        // null where one reads each item whole. And the elements those groups write, in the catalogue's order.
        final Map<String, Set<String>> readOf = new LinkedHashMap<>();
        final Map<String, List<String>> elementsOf = new HashMap<>();
        final Set<String> inSnapshots = new HashSet<>();
        for (final Placement placement : type.allPlacements()) {
            final Map<String, Object> forEach = JsonValues.mapOrEmpty(placement.entry().get(Placement.FOR_EACH));
            if (!placement.group() || !(forEach.get("array") instanceof final String array)
                || forEach.containsKey("item") || forEach.containsKey("scope") || !placed.contains(array)) {
                continue;
            }
            final String element = placement.fullPath(detail);
            elementsOf.computeIfAbsent(array, unused -> new ArrayList<>()).add(element);
            if (inSnapshot(element)) {
                inSnapshots.add(array);
            }
            final Set<String> read = keepsData(placement)
                    ? null
                    : itemKeysRead(JsonValues.maps(placement.entry().get(Placement.FIELDS)));
            if (read == null) {
                readOf.put(array, null);
            } else if (!readOf.containsKey(array) || readOf.get(array) != null) {
                readOf.computeIfAbsent(array, unused -> new HashSet<>()).addAll(read);
            }
        }
        readOf.forEach((array, read) -> {
            if (read == null) {
                return;
            }
            final List<String> held = values.getOrDefault(array, List.of());
            final Set<String> snapshotted = inSnapshots.contains(array)
                    ? NameValueLists.heldChanges(held).map(change -> Set.of(change.getKey())).orElse(Set.of())
                    : Set.of();
            final Predicate<String> unread = key -> Stream.concat(read.stream(), snapshotted.stream())
                    .noneMatch(name -> key.equals(name) || key.startsWith(name + "."));
            final List<String> keys = ListFields.arrayKeys(held).stream().filter(unread).toList();
            final List<String> lists = ListFields.listKeysGrouped(held, ListFields.nestedListKeys(held)).stream()
                    .filter(unread)
                    .toList();
            if (keys.isEmpty() && lists.isEmpty()) {
                return;
            }
            // Written once: a Data group over the array the draft's rule had is this one's.
            fields.removeIf(field -> array.equals(JsonValues.mapOrEmpty(field.get(Placement.FOR_EACH)).get("array"))
                                     && ToolText.str(field.get(PATH)).endsWith("/Data"));
            final Map<String, Object> host = holdingData(fields, array, elementsOf.get(array));
            if (host == null) {
                fields.add(ListFields.arrayGroup(EVENT_DETAIL + detail + "/Data", array, keys, lists, held,
                        naming()));
                return;
            }
            // The first group's element taking Data holds them, once (another group over the same array, a Move's
            // Destination beside its Source, would write them again).
            final List<Map<String, Object>> inside = new ArrayList<>(JsonValues.maps(host.get(FIELDS)));
            final String as = host.get("as") instanceof final String name && !name.isBlank()
                    ? name
                    : "item";
            inside.addAll(ListFields.itemData(keys, lists, held, as, naming().join()));
            host.put(FIELDS, inside);
        });
    }

    // Whether an element is below an Update's Before or After: a group there over items holding an old/new list has
    // the list written per property of each snapshot ([SnapshotChanges], whose test of a group this is).
    private static boolean inSnapshot(final String element) {
        return element.startsWith(EVENT_DETAIL + "Update/") && ListChange.sideOf(element) != null;
    }

    // The rule's entry of the first group over the array (in the elements' order) whose element the schema lets hold
    // Data; null where none does, or the schema isn't known.
    private Map<String, Object> holdingData(final List<Map<String, Object>> fields,
                                            final String array,
                                            final List<String> elements) {
        if (detailCheck == null) {
            return null;
        }
        for (final String element : NullSafe.list(elements)) {
            if (!detailCheck.takesData(element)) {
                continue;
            }
            for (final Map<String, Object> field : fields) {
                if (element.equals(field.get(PATH))
                    && array.equals(JsonValues.mapOrEmpty(field.get(Placement.FOR_EACH)).get("array"))) {
                    return field;
                }
            }
        }
        return null;
    }

    // The keys of each item a group's fields read: a field's (of the group's own item), any_of's and join's, a
    // group's inside it, a pair's or change's list, an xpath's; null where a field reads the item whole.
    private static Set<String> itemKeysRead(final List<Map<String, Object>> fields) {
        final Set<String> out = new HashSet<>();
        for (final Map<String, Object> field : fields) {
            final Object item = field.get("item");
            if (item != null && !Boolean.TRUE.equals(item) || field.containsKey("scope")) {
                // An outer group's item, or the record: no key of this group's item.
                continue;
            }
            final Object key = field.get(FIELD);
            if (Boolean.TRUE.equals(item) && !(key instanceof String)) {
                return null;
            }
            if (key instanceof final String name) {
                out.add(name);
            }
            out.addAll(JsonValues.strings(field.get("any_of")));
            out.addAll(JsonValues.strings(field.get("join")));
            final Object array = JsonValues.mapOrEmpty(field.get(Placement.FOR_EACH)).get("array");
            if (array instanceof final String name) {
                out.add(name);
            }
            for (final String list : List.of(Placement.PAIR, Placement.CHANGE)) {
                if (JsonValues.mapOrEmpty(field.get(list)).get("list") instanceof final String name) {
                    out.add(name);
                }
            }
            if (field.get("xpath") instanceof final String xpath) {
                out.addAll(XPathFieldReads.fields(xpath));
            }
        }
        return out;
    }

    // Whether a placement keeps the fields it reads as Data too: it says also_data, or it loses the value on the way,
    // a transform or a map ([MappingFacts#keepsOriginal(Map)]: the element doesn't hold the field as it is, as
    // a mapping change decides it too).
    private static boolean keepsData(final Placement placement) {
        return placement.alsoData() || MappingFacts.keepsOriginal(placement.entry());
    }

    // Whether a placement of both snapshots names its own (`After/User`), and another of the event type's places the
    // same object over the same items in the other (`Before/User`): a model may place each snapshot's targets apart,
    // each then written in both, the second's fields over the first's.
    private static boolean otherSidePlaced(final EventType type, final Placement placement, final String detail) {
        final String side = sideGiven(placement, detail);
        if (side == null) {
            return false;
        }
        final String object = placement.snapshotPath(detail);
        final Object array = JsonValues.mapOrEmpty(placement.entry().get(Placement.FOR_EACH)).get("array");
        return type.allPlacements().stream()
                .filter(other -> other != placement)
                .anyMatch(other -> {
                    final String otherSide = sideGiven(other, detail);
                    return otherSide != null && !otherSide.equals(side)
                           && object.equals(other.snapshotPath(detail))
                           && Objects.equals(array, JsonValues.mapOrEmpty(other.entry().get(Placement.FOR_EACH))
                                   .get("array"));
                });
    }

    // The snapshot a placement's path names first below the action element (`Before`, `After`), or null.
    private static String sideGiven(final Placement placement, final String detail) {
        final String below = placement.pathBelow(detail);
        if (below == null) {
            return null;
        }
        final String first = below.split("/", 2)[0];
        return ListChange.BEFORE.equals(first) || ListChange.AFTER.equals(first)
                ? first
                : null;
    }

    // A placement with its pair's keys as the records' list has them (the mapping's entry names them); as it is
    // without a pair; null where the list isn't a name/value list of the records.
    private Placement withPairKeys(final Placement placement) {
        if (placement.pair() == null) {
            return placement;
        }
        final String valueKey = placement.pair().get("value_key") instanceof final String given
                ? given
                : null;
        return NameValueLists.forPair(values.getOrDefault(ToolText.str(placement.pair().get("list")), List.of()),
                        ToolText.str(placement.pair().get(NAME)), valueKey)
                .map(pairs -> placement.withPairKeys(pairs.nameKey(), pairs.valueKey()))
                .orElse(null);
    }

    // A placement with its changes' keys as the records' lists have them (the mapping's entries name them; a key
    // given kept); as it is without a change; null where a list isn't an old/new list of the records (a group's, a
    // key of its array's items).
    private Placement withChangeKeys(final Placement placement) {
        if (!placement.snapshots()) {
            return placement;
        }
        final String array = placement.group()
                ? ToolText.str(JsonValues.mapOrEmpty(placement.entry().get(Placement.FOR_EACH)).get("array"))
                : null;
        final Map<String, List<String>> keys = new LinkedHashMap<>();
        for (final String list : placement.changeLists()) {
            final List<String> held = values.getOrDefault(array == null
                    ? list
                    : array, List.of());
            final Optional<ChangeList> found = NameValueLists.changes(array == null
                    ? held
                    : NameValueLists.heldIn(held, list));
            if (found.isEmpty()) {
                return null;
            }
            final ChangeList sided = found.get().oriented(changeSides.get(array == null
                    ? list
                    : NameValueLists.nestedName(array, list)));
            keys.put(list, List.of(sided.nameKey(), sided.oldKey(), sided.newKey()));
        }
        return placement.withChangeKeys(keys);
    }

    // The paths the entries write.
    private static Set<String> pathsOf(final List<Map<String, Object>> entries) {
        final Set<String> out = new HashSet<>();
        entries.forEach(entry -> out.add(ToolText.strip(ToolText.str(entry.get(PATH)), "/")));
        return out;
    }

    // Whether a placement of the event type names the field.
    private static boolean placedByType(final EventType type, final String field, final List<String> heldJson) {
        return type.allPlacements().stream().anyMatch(placement -> placement.reads(heldJson).contains(field));
    }

    // The mapping's json_fields: fields holding JSON as text, whose keys an xpath reads only through json-to-xml.
    private List<String> heldJson() {
        return JsonValues.strings(mapping.get("json_fields"));
    }

    // Whether the field is empty in every sampled record (no value, or only the mapping's nil_values): left out of the
    // rules, said once among the fields not read.
    private boolean emptyEverywhere(final String name) {
        if (!values.containsKey(name)) {
            // A name an extraction gives: its values aren't known here.
            return false;
        }
        // A value the mapping reads as none is no value: its nil_values, and JSON's null (which the draft's records
        // hold as the text null, and processing reads as no value).
        final Set<String> nil = new LinkedHashSet<>(JsonValues.strings(mapping.get("nil_values")));
        if ("json".equals(mapping.get("input"))) {
            nil.add("null");
        }
        final Predicate<Object> held = value -> hasText(value) && !nil.contains(ToolText.strip(ToolText.str(value)));
        final boolean empty = values.get(name).stream().noneMatch(held)
                              && records.stream().noneMatch(record -> held.test(record.get(name)));
        if (empty) {
            final String said = name + ": " + EMPTY_EVERYWHERE;
            if (!unread.contains(said)) {
                unread.add(said);
            }
        }
        return empty;
    }

    // The Description: the records' own message where they carry one (in common, the covering rule, or a field of
    // free text a person wrote), alone; else the event type's description as fixed text. Where the user chose the
    // type's description over the message, that, fixed, the message kept as Data.
    private void description(final EventType type,
                             final List<Map<String, Object>> own,
                             final List<Map<String, Object>> common,
                             final List<Map<String, Object>> fields) {
        final Optional<Map<String, Object>> ownMessage = Stream.concat(fields.stream(), common.stream())
                .filter(entry -> DESCRIPTION.equals(entry.get(PATH))
                                 && (JsonValues.truthy(entry.get(FIELD)) || JsonValues.truthy(entry.get("xpath"))
                                     || JsonValues.truthy(entry.get("any_of"))))
                .findFirst();
        if (type.typeId() != null && fixedDescriptions.contains(type.typeId())
            && NullSafe.isNonBlankString(type.description())) {
            fields.removeIf(entry -> DESCRIPTION.equals(entry.get(PATH)));
            put(fields, entry(PATH, DESCRIPTION, VALUE, type.description()));
            if (ownMessage.isPresent() && ownMessage.get().get(FIELD) instanceof final String message
                && fields.stream().noneMatch(entry -> message.equals(entry.get(FIELD)))) {
                fields.add(entry(PATH, EVENT_DETAIL + detail(type) + "/Data", DATA_NAME, dataName(message), FIELD,
                        message));
            }
            return;
        }
        if (ownMessage.isPresent()) {
            messageElseOwnText(type, own, ownMessage.get(), fields);
            return;
        }
        // A field of free text a person wrote about each event (a ticket's comment) is the event's message before the
        // catalogue's words for it (otherwise every ticket event is described as 'A ticket is closed', its comment kept
        // as Data).
        final String freeText = names.stream()
                .filter(name -> DraftMapping.FREE_TEXT.matcher(name).matches() && !notMapped.contains(name)
                                && !NullSafe.isEmptyCollection(values.get(name))
                                && (own.isEmpty() || own.stream().anyMatch(record -> hasText(record.get(name)))))
                .findFirst()
                .orElse(null);
        if (freeText != null) {
            final Map<String, Object> message = fields.stream()
                    .filter(field -> freeText.equals(field.get(FIELD)))
                    .findFirst()
                    .map(field -> (Map<String, Object>) new LinkedHashMap<>(field))
                    .orElseGet(() -> entry(FIELD, freeText));
            fields.removeIf(field -> freeText.equals(field.get(FIELD)));
            message.put(PATH, DESCRIPTION);
            message.remove(DATA_NAME);
            if (NullSafe.isNonBlankString(type.description())
                && own.stream().anyMatch(record -> !hasText(record.get(freeText)))) {
                // Some of the way's records have it empty or missing: the type's own text where they do, as
                // messageElseOwnText gives it (otherwise those events have no Description).
                message.put("default", type.description());
            }
            put(fields, message);
        } else if (NullSafe.isNonBlankString(type.description())) {
            put(fields, entry(PATH, DESCRIPTION, VALUE, type.description()));
        }
    }

    // The message read from a field that not every record of the way holds (FortiGate's msg, say, in common, held by
    // none of the traffic records, which would have no Description at all): the type's own text where none of them
    // holds it, else the message with the type's text as its default.
    private static void messageElseOwnText(final EventType type,
                                           final List<Map<String, Object>> own,
                                           final Map<String, Object> message,
                                           final List<Map<String, Object>> fields) {
        if (!(message.get(FIELD) instanceof final String field) || own.isEmpty()
            || NullSafe.isBlankString(type.description())
            || own.stream().allMatch(record -> hasText(record.get(field)))) {
            return;
        }
        if (own.stream().noneMatch(record -> hasText(record.get(field)))) {
            put(fields, entry(PATH, DESCRIPTION, VALUE, type.description()));
        } else {
            final Map<String, Object> withDefault = new LinkedHashMap<>(message);
            withDefault.put("default", type.description());
            put(fields, withDefault);
        }
    }

    // The outcome: true or false as given, else a field of the records holding it.
    private void success(final EventType type, final String prefix, final List<Map<String, Object>> fields) {
        final String success = type.success();
        if (success == null || success.isBlank()) {
            return;
        }
        final String path = prefix + "Outcome/Success";
        if ("true".equalsIgnoreCase(success) || "false".equalsIgnoreCase(success)) {
            put(fields, entry(PATH, path, VALUE, success.toLowerCase(Locale.ROOT)));
        } else if (field(success) != null) {
            fields.removeIf(field -> path.equals(field.get(PATH)));
            fields.add(entry(PATH, path, FIELD, success));
        }
    }

    // Whether a placement's path under the action element gives who (or what) authenticated: a Device or Group, or a
    // User's identifying element (UserComplexType's Id, Name or EmailAddress). A User's descriptive child (its Domain,
    // say) doesn't: the user it describes is still to be given.
    private static boolean givesWho(final String prefix, final String path) {
        if (path.startsWith(prefix + "Device/") || path.startsWith(prefix + "Group/")) {
            return true;
        }
        if (!path.startsWith(prefix + "User/")) {
            return false;
        }
        final String child = path.substring((prefix + "User/").length()).split("/")[0];
        return USER_IDENTIFIERS.contains(child);
    }

    // The draft's own rule that took most of the way's records; null when none did.
    private Map<String, Object> covering(final List<Map<String, Object>> own) {
        final Map<Map<String, Object>, Integer> taken = new LinkedHashMap<>();
        for (final Map<String, Object> record : own) {
            for (final Map<String, Object> rule : sampled) {
                final List<Condition> when = WayCheck.conditions(rule.get(WHEN));
                if (when != null && check.recognises(when, record)) {
                    taken.merge(rule, 1, Integer::sum);
                    break;
                }
            }
        }
        Map<String, Object> best = null;
        int most = 0;
        for (final Map.Entry<Map<String, Object>, Integer> entry : taken.entrySet()) {
            if (entry.getValue() > most) {
                best = entry.getKey();
                most = entry.getValue();
            }
        }
        return best;
    }

    // The fields of the rest the records hold: all of them when there are none.
    private static List<String> heldBy(final List<Map<String, Object>> own, final List<String> rest) {
        if (own.isEmpty()) {
            return rest;
        }
        return rest.stream().filter(name -> own.stream().anyMatch(record -> hasText(record.get(name)))).toList();
    }

    // The fields no common entry nor the notes' action element entries read, with values (a way's own code fields
    // are written as the vendor's code, and not again).
    private List<String> rest(final List<Map<String, Object>> common) {
        final Set<String> taken = readBy(common);
        // A placement offered from another source type group is taken only by the rules that write it.
        detailFields.stream()
                .filter(entry -> !JsonValues.truthy(entry.get(FieldPlacements.OFFERED)))
                .forEach(entry -> taken.add(ToolText.str(entry.get(FIELD))));
        return names.stream()
                .filter(name -> !taken.contains(name) && !notMapped.contains(name)
                                && !NullSafe.isEmptyCollection(values.get(name)))
                .toList();
    }

    // Whether entries read the field, whole, as EventSource/Generator.
    private static boolean atGenerator(final String field, final List<Map<String, Object>> entries) {
        return entries.stream().anyMatch(entry -> "EventSource/Generator".equals(entry.get(PATH))
                                                  && field.equals(entry.get(FIELD)));
    }

    // The fields a way tests for a code (equals, one_of; not a not), but the source type field.
    private List<String> vendorCodeFields(final Way way) {
        return VendorCode.fields(way, catalogue);
    }

    // The fields pattern conditions' capture groups name: an extract entry each (once), so the rules can read them.
    @SuppressWarnings("unchecked")
    private void captured() {
        for (final EventType type : catalogue.eventTypes()) {
            for (final Way way : type.recognisedBy()) {
                final Condition pattern = way.when().stream()
                        .filter(condition -> condition.matches() != null && condition.field() != null)
                        .findFirst()
                        .orElse(null);
                if (pattern == null || way.names().isEmpty()) {
                    continue;
                }
                final Map<String, Object> extract = entry(FIELD, pattern.field(), "regex", pattern.matches(),
                        "names", new ArrayList<>(way.names()));
                final List<Object> extracts = (List<Object>) mapping.computeIfAbsent("extract",
                        key -> new ArrayList<>());
                if (!extracts.contains(extract)) {
                    extracts.add(extract);
                }
                way.names().stream().filter(name -> !names.contains(name)).forEach(names::add);
            }
        }
    }

    // The action element: the event type's, unless the schema has no such element (then Unknown, said).
    private String detail(final EventType type) {
        String detail = ToolText.strip(NullSafe.nonBlankStringElse(type.eventDetail(), UNKNOWN).strip(), "/");
        if (detail.isEmpty()) {
            detail = UNKNOWN;
        }
        if (!UNKNOWN.equals(detail) && detailCheck != null && NullSafe.isNonEmptyString(detailCheck.apply(detail))) {
            return UNKNOWN;
        }
        return detail;
    }

    private static String typeId(final EventType type) {
        return NullSafe.isNonBlankString(type.typeId())
                ? type.typeId()
                : TypeIds.defaultFor(type);
    }

    /// A rule's name: its TypeId's words in snake case (SearchQuery, Search-Query: search_query), and for a second or
    /// later way of the type, what tells the way apart from the type's other ways (the values its equals and one_of
    /// conditions test that no other way of the type tests: search_query_qa), else its number (search_query_2), as also
    /// where that would be another rule's name. Otherwise a rule searchquery_2, named nowhere else, is read as an event
    /// type of its own in the documentation.
    ///
    /// @param typeId The event type's TypeId.
    /// @param type   The event type.
    /// @param way    Which of the type's ways the rule is for, 0 the first.
    /// @param taken  The names of the rules named so far.
    /// @return The rule's name (not yet made unique among the rules).
    static String ruleName(final String typeId, final EventType type, final int way, final Set<String> taken) {
        final String name = slug(typeId);
        final String base = name.isEmpty()
                ? "event"
                : name;
        if (way == 0) {
            return base;
        }
        final String told = toldApartBy(type, way);
        final String named = base + "_" + told;
        return told.isEmpty() || taken.contains(named) || CATCH_ALL_NAME.equals(named)
                ? base + "_" + (way + 1)
                : named;
    }

    // What tells one of an event type's ways apart, as a name's part: the values its equals and one_of conditions
    // test that none of the type's other ways tests, in snake case and cut short; "" when there are none.
    private static String toldApartBy(final EventType type, final int way) {
        final List<Way> ways = type.recognisedBy();
        if (way < 0 || way >= ways.size()) {
            return "";
        }
        final List<String> values = new ArrayList<>();
        for (final Condition condition : ways.get(way).when()) {
            final boolean sharedWithAnother = ways.stream()
                    .filter(other -> other != ways.get(way))
                    .anyMatch(other -> other.when().contains(condition));
            if (condition.not() || sharedWithAnother) {
                continue;
            }
            if (condition.equalTo() != null) {
                values.add(condition.equalTo());
            } else if (condition.oneOf() != null) {
                values.addAll(condition.oneOf());
            }
        }
        final String told = slug(String.join(" ", values));
        return told.length() <= MAX_TOLD_APART
                ? told
                : ToolText.strip(told.substring(0, MAX_TOLD_APART), "_");
    }

    /// A text as a rule name's part: its words lower case, joined by _ (a lower case letter or digit followed by a
    /// capital, and the last of a run of capitals followed by a lower case letter, start a word).
    ///
    /// @param text The text, e.g. a TypeId (`Search-Query`, `SearchQuery`).
    /// @return Its words in snake case (`search_query`), "" if it has none.
    static String slug(final String text) {
        final String words = WORD_START.matcher(text).replaceAll("_");
        return ToolText.strip(NOT_NAME.matcher(words).replaceAll("_"), "_").toLowerCase(Locale.ROOT);
    }

    // The names the build's existing mapping gives the rules written, matched by what each is for; every one kept,
    // and the catch-all's, kept from the rules new to the build.
    private KeptRuleNames keptNames(final List<CatalogueOrder.WayOf> written) {
        reserved.add(CATCH_ALL_NAME);
        if (existingRules.isEmpty()) {
            return KeptRuleNames.none();
        }
        final KeptRuleNames kept = KeptRuleNames.of(existingRules, written.stream()
                .map(wayOf -> new KeptRuleNames.Wanted(typeId(wayOf.type()), wayOf.way().when()))
                .toList());
        if (kept.catchAll() != null) {
            catchAllName = kept.catchAll();
        }
        reserved.addAll(kept.all());
        return kept;
    }

    // A rule's name: the one the build's existing mapping gives it, where it has one no rule named so far has; else
    // as new to the build ([#ruleName]), never a name kept for another rule.
    private String name(final String kept,
                        final String typeId,
                        final CatalogueOrder.WayOf wayOf,
                        final Set<String> ruleNames) {
        if (kept != null && !ruleNames.contains(kept) && !kept.equals(catchAllName)) {
            ruleNames.add(kept);
            return kept;
        }
        final Set<String> taken = new HashSet<>(ruleNames);
        taken.addAll(reserved);
        return unique(ruleName(typeId, wayOf.type(), wayOf.index(), taken), ruleNames);
    }

    private String unique(final String name, final Set<String> taken) {
        String out = name;
        while (taken.contains(out) || reserved.contains(out) || catchAllName.equals(out)) {
            out = out + "_";
        }
        taken.add(out);
        return out;
    }

    private static List<Object> whenJson(final Way way) {
        return new ArrayList<>(way.when().stream().map(condition -> (Object) condition.toJson(DumpMode.COMPACT))
                .toList());
    }

    // The fields entries read, as a placement of the same form reads them ([Placement#reads(Collection)]: a field,
    // any_of's, join's, a lookup's key, a group's array and an xpath's), or as Data under that name.
    // A detail entry as the mapping takes it: without the mark of a placement offered from another group.
    private static Map<String, Object> withoutOffered(final Map<String, Object> entry) {
        if (!entry.containsKey(FieldPlacements.OFFERED)) {
            return entry;
        }
        final Map<String, Object> out = new LinkedHashMap<>(entry);
        out.remove(FieldPlacements.OFFERED);
        return out;
    }

    private Set<String> readBy(final List<Map<String, Object>> entries) {
        final Set<String> read = new LinkedHashSet<>();
        for (final Map<String, Object> entry : entries) {
            if (TYPE_ID.equals(entry.get(PATH))) {
                continue;
            }
            read.addAll(new Placement(entry).reads(heldJson()));
            if (entry.get(DATA_NAME) != null) {
                read.add(ToolText.str(entry.get(DATA_NAME)));
            }
        }
        return read;
    }

    // The field, when the records have it; else null.
    private String field(final String name) {
        return name != null && !name.isBlank() && names.contains(name)
                ? name
                : null;
    }

    // The field, when the records have it and it names a person or account: not one whose values are addresses.
    private String person(final String name) {
        final String known = field(name);
        if (known == null) {
            return null;
        }
        final List<String> held = NullSafe.list(values.get(known));
        return !held.isEmpty() && held.stream().allMatch(IpAddresses::isAddress)
                ? null
                : known;
    }

    // A field an event type kept from the documentation (no sampled record) reads, once the documentation was aligned:
    // one neither the records nor a pristine example name is kept to refuse the draft, with the fields it likely is.
    private void checkNamed(final EventType type, final String what, final String name) {
        if (!documented.checks() || !EventType.DOCUMENTATION.equals(type.basis()) || field(name) != null
            || documented.exampleNames(name)) {
            return;
        }
        final List<String> likely = documented.likely(name, names);
        unnamed.add(type.typeId() + ": " + what + " reads '" + name + "'" + (likely.isEmpty()
                ? ""
                : " (likely " + String.join(" or ", likely) + ")"));
    }

    // A placement of an event type no sampled record has, as its rule reads it: one reading a field the records
    // haven't but the vendor documentation has, read at its path there; else as given. Each read so, and each xpath,
    // said as unchecked by the sample.
    private Placement documentedPlacement(final String typeId, final Placement placement) {
        if (placement.field() != null && field(placement.field()) == null) {
            final Map<String, Object> reading = documentedReading(placement.field());
            if (reading == null) {
                return placement;
            }
            final Map<String, Object> entry = new LinkedHashMap<>(placement.entry());
            entry.remove(FIELD);
            entry.putAll(reading);
            unchecked.add(typeId + ": placement '" + placement.path() + "' reads '" + placement.field()
                          + "' as the documentation has it (" + readingWords(reading) + ")");
            return new Placement(entry);
        }
        if (placement.entry().get(Placement.XPATH) instanceof final String xpath) {
            unchecked.add(typeId + ": placement '" + placement.path() + "' reads xpath " + xpath);
        }
        return placement;
    }

    // How a field the vendor documentation has is read: at its path there, for XML input by an xpath of local names
    // (the documented event may hold it in another namespace, as Windows' UserData does); null where the
    // documentation hasn't it.
    private Map<String, Object> documentedReading(final String name) {
        // As a pristine example names it, read as a record of the feed.
        final String path = documented.exampleNames(name)
                ? name.strip()
                : documented.pathOf(name);
        if (path == null) {
            return null;
        }
        return xmlInput
                ? entry(Placement.XPATH, anyNamespace(path))
                : entry(FIELD, path);
    }

    // A path of an XML record's field as an xpath selecting it in any namespace: each element step by its local name
    // (`UserData/LogFileCleared/SubjectUserName` is `*:UserData/*:LogFileCleared/*:SubjectUserName`).
    static String anyNamespace(final String path) {
        final List<String> steps = new ArrayList<>();
        final StringBuilder step = new StringBuilder();
        int depth = 0;
        for (final char c : path.toCharArray()) {
            if (c == '/' && depth == 0) {
                steps.add(step.toString());
                step.setLength(0);
                continue;
            }
            if (c == '[') {
                depth++;
            } else if (c == ']') {
                depth--;
            }
            step.append(c);
        }
        steps.add(step.toString());
        return String.join("/", steps.stream()
                .map(part -> anyNamespaceStep(part))
                .toList());
    }

    // An element step by its local name; an attribute, a wildcard, a context step or a prefixed name as it is.
    private static String anyNamespaceStep(final String step) {
        final int predicate = step.indexOf('[');
        final String name = predicate < 0
                ? step
                : step.substring(0, predicate);
        return name.isEmpty() || name.startsWith("@") || name.startsWith("*") || name.startsWith(".")
               || name.contains(":")
                ? step
                : "*:" + step;
    }

    private static String readingWords(final Map<String, Object> reading) {
        return reading.get(Placement.XPATH) instanceof final String xpath
                ? "xpath " + xpath
                : "field " + reading.get(FIELD);
    }

    // A reading (field or xpath) as an entry at a path.
    private static Map<String, Object> at(final String path, final Map<String, Object> reading) {
        final Map<String, Object> out = new LinkedHashMap<>();
        out.put(PATH, path);
        out.putAll(reading);
        return out;
    }

    // An entry in place of any with its path (and Data name), where it was; else last.
    private static void put(final List<Map<String, Object>> fields, final Map<String, Object> entry) {
        for (int i = 0; i < fields.size(); i++) {
            if (Objects.equals(fields.get(i).get(PATH), entry.get(PATH))
                && Objects.equals(fields.get(i).get(DATA_NAME), entry.get(DATA_NAME))) {
                fields.set(i, entry);
                return;
            }
        }
        fields.add(entry);
    }

    private static boolean hasPath(final List<Map<String, Object>> fields, final String path) {
        return fields.stream().anyMatch(existing -> Objects.equals(existing.get(PATH), path));
    }

    private static boolean hasText(final Object value) {
        return value != null && !ToolText.isBlank(ToolText.str(value));
    }

    private static Map<String, Object> entry(final Object... keysAndValues) {
        final Map<String, Object> entry = new LinkedHashMap<>();
        for (int i = 0; i + 1 < keysAndValues.length; i += 2) {
            entry.put(String.valueOf(keysAndValues[i]), keysAndValues[i + 1]);
        }
        return entry;
    }
}

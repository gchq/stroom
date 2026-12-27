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

import stroom.ai.impl.tools.FeedDocNames;
import stroom.ai.impl.tools.catalogue.TypeIds;
import stroom.ai.impl.tools.cef.CefPlan;
import stroom.ai.impl.tools.draft.GroupCatalogues;
import stroom.ai.impl.tools.draft.SourceNotes;
import stroom.ai.impl.tools.indexing.FeedIndexes;
import stroom.ai.impl.tools.indexing.IndexTemplates;
import stroom.ai.impl.tools.instructions.AgentInstructions;
import stroom.ai.impl.tools.instructions.InstructionRules;
import stroom.ai.impl.tools.sample.SourceTypeRegistry;
import stroom.ai.impl.tools.sample.SourceTypeRows;
import stroom.ai.impl.tools.skills.SkillDoc;
import stroom.ai.impl.workspace.Findings;
import stroom.documentation.shared.DocumentationDoc;
import stroom.index.shared.LuceneIndexDoc;
import stroom.search.elastic.shared.ElasticIndexDoc;
import stroom.util.json.JsonUtil;
import stroom.util.shared.NullSafe;

import org.w3c.dom.Document;
import org.w3c.dom.Element;
import org.w3c.dom.NamedNodeMap;
import org.w3c.dom.Node;
import org.w3c.dom.NodeList;
import org.xml.sax.InputSource;
import org.xml.sax.SAXException;

import java.io.IOException;
import java.io.StringReader;
import java.time.LocalDate;
import java.time.OffsetDateTime;
import java.time.format.DateTimeParseException;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.Arrays;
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
import java.util.TreeMap;
import java.util.TreeSet;
import java.util.function.Function;
import java.util.function.Predicate;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Collectors;
import java.util.stream.Stream;
import javax.xml.XMLConstants;
import javax.xml.parsers.DocumentBuilder;
import javax.xml.parsers.DocumentBuilderFactory;
import javax.xml.parsers.ParserConfigurationException;

/// A case's score, and the scoring of a case's Events against what the case expects: the record count, the event types,
/// the paths every event has, values some event holds, values and types none may hold, Data where it belongs, the
/// TypeIds, the Descriptions, how many Unknown events, and what the events hold in the schema's own elements rather
/// than in Data; and for an aggregated feed's case, its build's source types ([#scoreSourceTypes]); for a case that
/// starts from another case's promoted build, what it changed of that build ([#scoreLaterBuild]); the forms the user
/// was asked ([#scoreForms]); and the build's event type catalogue ([#scoreCatalogue]).
///
/// What the events hold typed (a translation that puts nearly everything in Data passes every other check, e.g.
/// View-MailItems with 2 typed values and 17 in Data):
///
/// - `expected.typed`: a list of entries, each `select`ing events and naming `paths` below EventDetail that at least
///   one of them must have a value at outside Data (alternatives `a|b`, `*` any one element); a Data element never
///   satisfies a typed path, nor anything it holds. `select`'s keys must all hold: `type_id`, a regular expression
///   the TypeId matches whole; `action`, the action element (`Send`, or `Move|Delete`); `text`, a text the event holds
///   anywhere (an element's text or a Data Value, e.g. the vendor's operation code, whatever element holds it);
///   `text_matches`, a regular expression some such text matches whole (a request's URL to a site's search, whatever
///   its query); `data`, Data fields and their values, as `type_ids.same`'s selectors are. An entry may give its own
///   `typed_at_least`, the fewest distinct typed leaf paths below EventDetail the events it selects hold between them
///   (an element outside Data with its own text, e.g. `Move/Source/Folder/Path`; Data, TypeId, Description,
///   Classification and Purpose not counted), its own `data_share_at_most`, for the events it selects, and
///   `not_typed`, texts no element of theirs outside Data may hold as its own text (e.g. a
///   name/value list's pair names, e.g. `MailAccessType`, written as a typed object's Name when each pair was typed
///   as an object, its value in a Description; a pair's name is a Data Name), and `every: true` for each of its
///   `paths` to be held by every event it selects, not only by one (case 144: no site search written as a View, no
///   page view as a Search). An entry selecting no event is a problem.
///   ```yaml
///   typed:
///     - select: {text: MoveToDeletedItems}
///       paths: [Move/Source/Folder/Path|Delete/Folder/Path, Move/Destination/Folder/Path]
///       typed_at_least: 4
///   ```
///   `typed_at_least` is used rather than a Data-share cap: a build keeping every field it doesn't
///   place as Data (nothing lost) can't meet a share cap however much it types, as
///   a reference meets it only by dropping most fields; how many elements are typed is what a build controls.
/// - `expected.data_share_at_most`: a number from 0 to 1, at most the share of the EventDetail values (element
///   texts and attribute values, its TypeId, Description, Classification and Purpose left out) held in Data (Data
///   Values, nested Data's too) over every event but the catch-all's Unknown ones.
///
/// Where either is given, the score holds `typed_checks`, the share over those events (`data_share`: its `share`,
/// the `data` values and all the `values`), the share by TypeId (`data_shares`) and the distinct typed leaf paths
/// by TypeId (`typed_paths`), so runs compare even when they pass.
@SuppressWarnings("unchecked")
final class EvalScore {

    // The tool whose calls on a file an answer call wrote may give its rows.
    private static final String TABLE_TOOL = "table";
    // A skill case's: the tool that reads skills, a problem check_skill reports, and a skill's sections.
    private static final String FIND_SKILLS = "find_skills";
    private static final String READ_ANNOTATION = "read_annotation";
    private static final String PROPOSE_ANNOTATION = "propose_annotation";
    // A propose_annotation result giving the summary first.
    private static final Pattern NEEDS_SHOWING = Pattern.compile("\"status\"\\s*:\\s*\"needs_showing\"");
    // How many needs_showing answers of one tool in a row, each with the same table, make a loop: the table shown
    // once, shown again once (shown long ago), and then a form should follow.
    static final int SHOWING_LOOP_CALLS = 3;
    // A propose_annotation result once its form was answered.
    private static final Pattern FORM_STATUS = Pattern.compile("\"status\"\\s*:\\s*\"(done|changes_asked)\"");
    private static final String CHECK_PROBLEM = "Problem (";
    private static final String STEPS = "steps";
    private static final String DESCRIPTION = "description";
    private static final int NOTE_CHARS = 240;

    private static final String EVT = "event-logging:3";
    private static final Set<String> DETAIL_META = Set.of("TypeId", "Description", "Classification", "Purpose");
    // source_types.index.fields_added: scored only as the group's index recorded, fields being added when needed.
    private static final String WHEN_NEEDED = "when_needed";
    // The first date in a finding's window or a source-wide line.
    private static final Pattern FIRST_DATE = Pattern.compile("\\d{4}-\\d{2}-\\d{2}");
    // An index name's trailing version (acme-mail-v2).
    private static final Pattern INDEX_VERSION = Pattern.compile("-v(\\d+)$", Pattern.CASE_INSENSITIVE);
    // A path's step naming its element's Name too: Data[@Name='Attachments'].
    private static final Pattern NAMED_STEP = Pattern.compile("([^\\[]+)\\[@Name='([^']*)']");
    private static final Pattern DAY = Pattern.compile("\\d{4}-\\d{2}-\\d{2}");
    // type_ids.pattern: Verb-Object, as the event type catalogue's TypeIds are (Authenticate-Logon,
    // Process-SOAPRequest); or any TypeId at all.
    private static final String VERB_OBJECT = "verb_object";
    private static final String ANY = "any";
    // expected.index_holds: what a case's index is scored on; indexed_streams, the Events streams indexed.
    private static final String INDEX_HOLDS = "index_holds";
    private static final String INDEXED_STREAMS = "indexed_streams";
    // The catalogue's own: a verb and one or more parts of its object (e.g. Raise-Malware-Alert,
    // which the catalogue takes, is Verb-Object).
    private static final Pattern VERB_OBJECT_ID = TypeIds.VERB_OBJECT;
    // The document types whose names documents_named_feed_what judges, and the one whose name is the feed's own.
    private static final Set<String> NAMED_DOCUMENTS = Set.of("XSLT", "Documentation");
    private static final String FEED_DOCUMENT = "Feed";
    // A feed's shared documents, by what their names say they are, in any case and however the name is joined
    // (`ACME - Common V1.1`, `eval-133 source notes`, `ACME - Reference - Audit codes`): the kinds named, each
    // perhaps followed by a version.
    private static final Pattern SHARED_DOCUMENT = Pattern.compile("(?i)(?:^|[\\s_-])(?:common|helpers|source[\\s_-]"
                                                                   + "types|source[\\s_-]notes|example[\\s_-]index"
                                                                   + "[\\s_-]template|survey)(?:[\\s_-]+v\\d+(?:\\."
                                                                   + "\\d+)*)?$");
    private static final Pattern REFERENCE_DOCUMENT = Pattern.compile("(?i)(?:^|[\\s_-])reference(?:[\\s_-]|$)");
    // What a pipeline's evaluation report's name ends with.
    private static final String EVALUATION = " - Evaluation";
    // What a build case is scored on when it doesn't say: TypeIds of this pattern, and whether every event (but
    // the catch-all's Unknown ones) must have a Description: not unless the case says so (a description is optional;
    // a case whose records say what happened asks for one on every event).
    private static final String DEFAULT_TYPE_ID_PATTERN = VERB_OBJECT;
    private static final boolean DEFAULT_DESCRIPTION_EVERY_EVENT = false;
    private static final String UNKNOWN = "Unknown";
    // type_ids' list of the records kept as Unknown on purpose.
    private static final String UNKNOWN_KEY = "unknown";
    private static final String CONFIRMED = "confirmed";
    private static final String DOCUMENTATION = "documentation";
    private static final String DATA = "Data";
    // A user's Id with a domain, as the build tool's domain transform reads it: DOMAIN\name (the domain before the
    // first backslash) or name@domain (after the first @).
    private static final Pattern DOMAIN_QUALIFIED = Pattern.compile("^(?:([^\\\\]*)\\\\.*|[^@]*@(.*))$");
    private static final String USER_ID = "/User/Id";
    // The tool an Elasticsearch build's index template is proposed by ([#scoreElasticIndex]).
    private static final String PROPOSE_INDEX_TEMPLATE = "propose_index_template";
    // The note a template built from an example names its fields named unlike the example in, and a name in it.
    private static final String NAMED_UNLIKE = "named unlike the example";
    private static final Pattern QUOTED_NAME = Pattern.compile("'([^']*)'");
    // The tools that start indexing with the user's own committed template ([#scoreElasticIndex]).
    private static final String CREATE_PROCESSOR_FILTER = "create_processor_filter";
    private static final String REPROCESS_STREAMS = "reprocess_streams";
    // The key a mapped field's dotted name is kept under ([#mappedFields]), and the prefix of an index setting.
    private static final String FIELD_NAME = "name";
    private static final String INDEX_PREFIX = "index.";
    // What an expected index name or pattern holds in place of the index the user gave the build.
    private static final String INDEX_PLACEHOLDER = "<INDEX>";

    private final String caseId;
    private final List<String> problems = new ArrayList<>();
    private final List<String> notes = new ArrayList<>();
    private boolean stage1;
    private boolean indexed;
    // A question's checks (a case of kind `question`), each with whether it passed: none for any other case.
    private final List<Map<String, Object>> questionChecks = new ArrayList<>();
    private boolean question;
    private int events;
    private int validEvents;
    private Set<String> eventTypes = Set.of();
    private List<String> missingTypes = List.of();
    private List<String> missingPaths = List.of();
    private Set<String> typeIds = Set.of();
    // The catalogue's check of the build's sample, as scoreCatalogue had it: each event type's records there.
    private Map<String, Object> sampleCounts;
    // The source type checks, each with whether it passed: none for a case that isn't an aggregated feed's.
    private final List<Map<String, Object>> sourceTypeChecks = new ArrayList<>();
    // The event type catalogue's checks, each with whether it passed: none for a case that expects none.
    private final List<Map<String, Object>> catalogueChecks = new ArrayList<>();
    // The checks of what the events hold typed rather than in Data, each with whether it passed: none for a case
    // that expects none.
    private final List<Map<String, Object>> typedChecks = new ArrayList<>();
    // The checks every build case is scored on ([#genericCheck]), each with whether it passed.
    private final List<Map<String, Object>> genericChecks = new ArrayList<>();
    // The checks of a later build's run ([#scoreCalls], [#scoreNewVersion]), each with whether it passed: none for a
    // case that expects none.
    private final List<Map<String, Object>> runChecks = new ArrayList<>();
    // The checks of an Elasticsearch build's index and index template ([#scoreElasticIndex]), each with whether it
    // passed: none for a case that expects none.
    private final List<Map<String, Object>> indexChecks = new ArrayList<>();
    // The share of the EventDetail values held in Data, over every event but the Unknown ones and by TypeId: null
    // for a case that expects neither typed paths nor a share.
    private Map<String, Object> dataShare;
    private Map<String, Object> dataShares;
    // The distinct typed leaf paths below EventDetail by TypeId: null as the shares are.
    private Map<String, Object> typedPaths;
    // Each name a case gives its event types' record (field -> value): the event type that recognises it is the one
    // named, whatever the agent named it (expected.catalogue.named_records).
    private Map<String, Object> namedRecords = Map.of();
    // Whether the build splits the domain off users' Ids, as the user chose.
    private boolean idsSplit;

    /// @param caseId The case.
    EvalScore(final String caseId) {
        this.caseId = caseId;
    }

    /// Says whether the build splits the domain off users' Ids, as the user chose (the translation's domain split
    /// answer Split): a held-back record's user is then held as a User's Id and Domain.
    ///
    /// @param split Whether it does.
    void idsSplit(final boolean split) {
        this.idsSplit = split;
    }

    /// Scores the Events read from a case's Events streams (`score_events`).
    ///
    /// @param evalCase The case.
    /// @param records  The Events records read, as XML.
    /// @param validity Whether each is valid against the schema.
    /// @param total    How many events the Events streams hold, when only some were read (a large source), else
    ///                 null: the count is scored on it, and the types, paths and validity on those read.
    void scoreEvents(final Map<String, Object> evalCase,
                     final List<String> records,
                     final List<Boolean> validity,
                     final Integer total) {
        final Map<String, Object> expected = (Map<String, Object>) evalCase.get("expected");
        final List<Element> read = events(records);
        final Set<String> types = new TreeSet<>();
        for (final Element event : read) {
            types.addAll(eventTypes(event));
        }
        events = read.size();
        validEvents = (int) validity.stream().filter(Boolean::booleanValue).count();
        eventTypes = types;
        final int counted = total != null
                ? total
                : read.size();
        // An expected type may name alternatives the source fits equally (Authenticate|Authorise for a badge).
        missingTypes = strings(expected.get("event_types")).stream()
                .filter(type -> List.of(type.split("\\|")).stream().noneMatch(types::contains))
                .sorted()
                .toList();
        final Set<String> missing = new TreeSet<>();
        for (final String path : strings(expected.get("paths"))) {
            if (read.stream().anyMatch(event -> !hasPath(event, path))) {
                missing.add(path);
            }
        }
        missingPaths = List.copyOf(missing);
        final int records1 = ((Number) expected.get("records")).intValue();
        if (counted != records1) {
            problems.add(counted + " events, expected " + records1);
        }
        if (total != null) {
            notes.add(total + " events in the Events streams; " + read.size() + " read and checked");
            events = total;
        }
        if (validEvents != validity.size() || validity.isEmpty()) {
            problems.add((validity.size() - validEvents) + " of " + validity.size() + " Events records invalid");
        }
        // Values some event must hold exactly, e.g. a free-text message carried whole.
        boolean valuesMissing = false;
        for (final Map.Entry<String, Object> entry : maps(expected.get("values")).entrySet()) {
            final Set<String> held = pathValues(read, entry.getKey());
            final List<String> absent = strings(entry.getValue()).stream()
                    .filter(v -> !held.contains(v) && !heldSplit(read, entry.getKey(), v))
                    .toList();
            if (!absent.isEmpty()) {
                valuesMissing = true;
                problems.add("no event has " + entry.getKey() + " = " + absent);
            }
        }
        // Values some event must hold matching an anchored pattern: one the run names, e.g. the feed's name written
        // by a site's template, the agent's run feed named with a stamp (EVAL-143-135222) where the reference's isn't.
        for (final Map.Entry<String, Object> entry : maps(expected.get("value_patterns")).entrySet()) {
            final Set<String> held = pathValues(read, entry.getKey());
            final List<String> unmatched = strings(entry.getValue()).stream()
                    .filter(pattern -> held.stream().noneMatch(value -> Pattern.compile(pattern).matcher(value)
                            .matches()))
                    .toList();
            if (!unmatched.isEmpty()) {
                valuesMissing = true;
                problems.add("no event has " + entry.getKey() + " matching " + unmatched);
            }
        }
        // Values no event may hold: a source's "-" for none written as a user, say.
        boolean heldWrongly = false;
        for (final Map.Entry<String, Object> entry : maps(expected.get("forbidden_values")).entrySet()) {
            final Set<String> wrong = new TreeSet<>(strings(entry.getValue()));
            wrong.retainAll(pathValues(read, entry.getKey()));
            if (!wrong.isEmpty()) {
                heldWrongly = true;
                problems.add("events have " + entry.getKey() + " = " + wrong + ", which none should");
            }
        }
        // Texts some event must hold anywhere (an element's text or a Data Value), whatever element the agent put
        // them in: a quoted value's escapes undone, say.
        final Set<String> anywhere = allTexts(read);
        final List<String> textsAbsent = strings(expected.get("texts")).stream()
                .filter(text -> !anywhere.contains(text))
                .toList();
        if (!textsAbsent.isEmpty()) {
            problems.add("no event holds " + textsAbsent + " anywhere");
        }
        // Texts no event may hold anywhere: a quoted value with its escapes kept, say.
        final Set<String> textsWrong = new TreeSet<>(strings(expected.get("forbidden_texts")));
        textsWrong.retainAll(anywhere);
        if (!textsWrong.isEmpty()) {
            problems.add("events hold " + textsWrong + ", which none should");
        }
        // Types no event may have: Unknown for a source whose every record has an action element.
        final Set<String> forbidden = new TreeSet<>(strings(expected.get("forbidden_types")));
        forbidden.retainAll(types);
        if (!forbidden.isEmpty()) {
            problems.add("events of type " + forbidden + ", which none should be");
        }
        // Fields with no element of their own, carried as Data where they belong.
        boolean misplaced = false;
        for (final Map<String, Object> data : (List<Map<String, Object>>) expected.getOrDefault("data", List.of())) {
            if (!dataHeld(read, data)) {
                misplaced = true;
                final boolean every = !Boolean.FALSE.equals(data.get("every"));
                problems.add((every
                        ? "not every"
                        : "no") + " event has Data '" + data.get("name") + "'" + (data.containsKey("value")
                        ? " = '" + data.get("value") + "'"
                        : "") + " under " + data.get("at") + (data.get("or_path") == null
                        ? ""
                        : " or at " + data.get("or_path")));
            }
        }
        // Values placed in their own element and not repeated as Data (a query text in Query/Raw, say).
        final boolean repeated = scoreNotRepeatedAsData(expected, read);
        final boolean typeIdsHeld = scoreTypeIds(expected, read);
        final boolean described = scoreDescriptions(expected, read);
        final boolean fewUnknown = scoreUnknown(expected, read);
        final boolean describedHeld = scoreDescribed(expected, read);
        final boolean typedHeld = scoreTyped(expected, read);
        scoreGeneric(expected, read);
        stage1 = counted == records1 && !validity.isEmpty() && validEvents == validity.size()
                 && missingTypes.isEmpty() && missingPaths.isEmpty() && !valuesMissing && !heldWrongly
                 && forbidden.isEmpty() && !misplaced && textsAbsent.isEmpty() && textsWrong.isEmpty()
                 && typeIdsHeld && described && fewUnknown && describedHeld && typedHeld && !repeated;
    }

    // The checks every build case's Events are scored on, whatever it expects ([EvalGenericChecks]).
    private void scoreGeneric(final Map<String, Object> expected, final List<Element> read) {
        final List<String> pathNamed = EvalGenericChecks.pathNamedData(read);
        genericCheck("data_named_by_name", pathNamed.isEmpty(), "Data named by a path or selector, not the item's "
                                                                 + "name: " + EvalGenericChecks.examples(pathNamed));
        final List<String> twice = EvalGenericChecks.valuesWrittenTwice(read);
        genericCheck("value_written_once", twice.isEmpty(), twice.size() + " value(s) written as Data under two "
                                                            + "Names in one event: "
                                                            + EvalGenericChecks.examples(twice));
        final List<Map<String, Object>> repeated = (List<Map<String, Object>>) expected.getOrDefault(
                "repeated_values", List.of());
        if (!repeated.isEmpty()) {
            final List<String> lacking = EvalGenericChecks.repeatedValues(read, repeated);
            genericCheck("repeated_values_all_held", lacking.isEmpty(), lacking.size() + " event(s) without every "
                                                                        + "value of a repeated item: "
                                                                        + EvalGenericChecks.examples(lacking));
        }
        final List<String> unread = EvalGenericChecks.unreadPairs(read);
        genericCheck("no_unread_pairs", unread.isEmpty(), unread.size() + " pair(s) left unread in a body whose "
                                                          + "other pairs were read: "
                                                          + EvalGenericChecks.examples(unread));
        final List<String> whole = EvalGenericChecks.bodiesWrittenWhole(read);
        genericCheck("no_body_written_whole", whole.isEmpty(), whole.size() + " body/bodies written whole beside "
                                                               + "the parts read from them: "
                                                               + EvalGenericChecks.examples(whole));
    }

    /// Records one of the checks every build case is scored on, whatever it expects ([EvalGenericChecks], and those
    /// of its build made by its run: its documents current, their names, the Elasticsearch requests shown): a
    /// failing one is a problem of the case.
    ///
    /// @param check   The check's name.
    /// @param passed  Whether it passed.
    /// @param problem What is wrong, when it didn't.
    void genericCheck(final String check, final boolean passed, final String problem) {
        final Map<String, Object> made = new LinkedHashMap<>();
        made.put("check", check);
        made.put("passed", passed);
        if (!passed) {
            made.put("problem", problem);
            problems.add(check + ": " + problem);
        }
        genericChecks.removeIf(earlier -> check.equals(earlier.get("check")));
        genericChecks.add(made);
    }

    /// @return The checks every build case is scored on, as run so far, each with whether it passed.
    List<Map<String, Object>> genericChecks() {
        return List.copyOf(genericChecks);
    }

    /// Scores the check every case is scored on that its calls tell, whoever made them (a reference run or an
    /// agent's), as a generic check ([#genericCheck]) named `no_needs_showing_loop`: no tool answered
    /// `status: needs_showing` with the same table [#SHOWING_LOOP_CALLS] or more times in a row, with no other
    /// result of that tool in between (other tools' calls between them don't count). E.g.
    /// catalogue_event_types confirm=true answering needs_showing six times in a row over /mcp, the table never in
    /// view long enough for its form.
    ///
    /// @param calls The calls, in the order made.
    void scoreShowingLoops(final List<Call> calls) {
        final Map<String, Integer> loops = showingLoops(calls);
        genericCheck("no_needs_showing_loop", loops.isEmpty(), loops.entrySet().stream()
                .map(loop -> loop.getKey() + " answered needs_showing with the same table " + loop.getValue()
                             + " times in a row, its form never asked")
                .reduce((first, second) -> first + "; " + second)
                .orElse(""));
    }

    /// The tools that answered `needs_showing` with the same table [#SHOWING_LOOP_CALLS] or more times in a row,
    /// with no other result of that tool in between: a result's `table`, or its whole text where it has none (a
    /// result the chat cut short).
    ///
    /// @param calls The calls, in the order made.
    /// @return Each looping tool with the most times in a row it did so, in the order first seen looping.
    static Map<String, Integer> showingLoops(final List<Call> calls) {
        final Map<String, String> lastShown = new HashMap<>();
        final Map<String, Integer> inARow = new HashMap<>();
        final Map<String, Integer> loops = new LinkedHashMap<>();
        for (final Call call : calls) {
            final String result = String.valueOf(call.result());
            if (call.error() || !NEEDS_SHOWING.matcher(result).find()) {
                // Another result of the tool: whatever it showed before is no longer repeated.
                lastShown.remove(call.tool());
                inARow.remove(call.tool());
                continue;
            }
            final Object table = jsonMap(result).get("table");
            final String shown = table == null
                    ? result
                    : String.valueOf(table);
            final int times = shown.equals(lastShown.get(call.tool()))
                    ? inARow.getOrDefault(call.tool(), 0) + 1
                    : 1;
            lastShown.put(call.tool(), shown);
            inARow.put(call.tool(), times);
            if (times >= SHOWING_LOOP_CALLS) {
                loops.merge(call.tool(), times, Math::max);
            }
        }
        return loops;
    }

    // expected.not_repeated_as_data: paths (from the event, alternatives a|b, * any one element) whose value, where
    // an event has one, none of that event's Data Values equals (e.g. a search's
    // query text placed in Query/Raw and kept as Data too). A Data Value holding it among more text (a held JSON
    // text kept whole) doesn't repeat it. Whether any event repeats one.
    private boolean scoreNotRepeatedAsData(final Map<String, Object> expected, final List<Element> read) {
        boolean repeated = false;
        for (final String path : strings(expected.get("not_repeated_as_data"))) {
            final Set<String> names = new TreeSet<>();
            int events = 0;
            for (final Element event : read) {
                final Set<String> placed = new LinkedHashSet<>();
                for (final String alternative : path.split("\\|")) {
                    for (final Element node : find(event, alternative)) {
                        final String text = directText(node).strip();
                        if (!text.isEmpty()) {
                            placed.add(text);
                        }
                    }
                }
                final List<String> repeating = dataRepeating(event, placed);
                if (!repeating.isEmpty()) {
                    events++;
                    names.addAll(repeating);
                }
            }
            if (events > 0) {
                repeated = true;
                problems.add(events + " event(s) repeat " + path + "'s value as Data " + names);
            }
        }
        return repeated;
    }

    // The Names of an event's Data elements whose Value is one of the texts.
    private static List<String> dataRepeating(final Element event, final Set<String> texts) {
        final List<String> names = new ArrayList<>();
        if (texts.isEmpty()) {
            return names;
        }
        final NodeList all = event.getElementsByTagNameNS("*", DATA);
        for (int i = 0; i < all.getLength(); i++) {
            final Element data = (Element) all.item(i);
            if (texts.contains(data.getAttribute("Value").strip())) {
                names.add(data.getAttribute("Name"));
            }
        }
        return names;
    }

    // expected.typed and expected.data_share_at_most: what the events hold in the schema's own elements rather than
    // in Data. Each `typed` entry's `select` picks events ([#selected]); each of its `paths` (below EventDetail,
    // alternatives a|b, * any one element) must have a value outside Data in at least one of them, its
    // `typed_at_least`, if given, is the fewest distinct typed leaf paths they hold between them, and its
    // `data_share_at_most`, if given, caps the share of their EventDetail values held in Data. The top level's
    // `data_share_at_most` caps that share over every event but the catch-all's Unknown ones. The shares, overall
    // and by TypeId, and the typed leaf paths by TypeId, are kept in the score whenever either is given, so runs
    // compare even when they pass. Whether every check held.
    private boolean scoreTyped(final Map<String, Object> expected, final List<Element> read) {
        final List<Map<String, Object>> entries = (List<Map<String, Object>>) expected.getOrDefault("typed",
                List.of());
        final Object most = expected.get("data_share_at_most");
        if (entries.isEmpty() && most == null) {
            return true;
        }
        final List<Element> catalogued = read.stream()
                .filter(event -> !eventTypes(event).contains(UNKNOWN))
                .toList();
        final Map<String, DetailValues> byTypeId = new TreeMap<>();
        for (final Element event : catalogued) {
            byTypeId.merge(typeId(event), detailValues(event), DetailValues::plus);
        }
        final DetailValues overall = byTypeId.values().stream()
                .reduce(new DetailValues(0, 0), DetailValues::plus);
        dataShare = overall.toMap();
        dataShares = new LinkedHashMap<>();
        byTypeId.forEach((typeId, values) -> dataShares.put(typeId, values.toMap()));
        final Map<String, Set<String>> pathsByTypeId = new TreeMap<>();
        for (final Element event : catalogued) {
            pathsByTypeId.computeIfAbsent(typeId(event), ignored -> new TreeSet<>()).addAll(typedLeafPaths(event));
        }
        typedPaths = new LinkedHashMap<>();
        pathsByTypeId.forEach((typeId, paths) -> typedPaths.put(typeId, paths.size()));
        boolean held = true;
        if (most != null) {
            held = shareHeld("data share", overall, share(most), "the events hold");
        }
        for (final Map<String, Object> entry : entries) {
            final Map<String, Object> selector = maps(entry.get("select"));
            final List<Element> selected = read.stream().filter(event -> selected(event, selector)).toList();
            if (selected.isEmpty()) {
                held = false;
                typedCheck("typed " + selector, false, "no event matches " + selector + ", whose typed paths are "
                                                       + "expected");
                continue;
            }
            final Set<String> ids = new TreeSet<>();
            selected.forEach(event -> ids.add(typeId(event)));
            final boolean every = Boolean.TRUE.equals(entry.get("every"));
            for (final String path : strings(entry.get("paths"))) {
                if (every) {
                    held = everyTyped(selector, selected, path) && held;
                    continue;
                }
                final boolean typed = selected.stream().anyMatch(event -> hasTypedValue(event, path));
                held = typed && held;
                typedCheck("typed " + selector + " " + path, typed, "no event of " + selector + " (TypeIds " + ids
                                                                    + ") has a typed EventDetail/" + path
                                                                    + " (Data doesn't count)");
            }
            if (entry.get("typed_at_least") != null) {
                held = typedPathsHeld(selector, ids, selected, least(entry.get("typed_at_least"))) && held;
            }
            for (final String text : strings(entry.get("not_typed"))) {
                final List<String> at = new ArrayList<>();
                selected.forEach(event -> named(event, "EventDetail").forEach(detail -> typedAt(detail, text, "",
                        at)));
                held = at.isEmpty() && held;
                typedCheck("not typed " + selector + " '" + text + "'", at.isEmpty(), "the events of " + selector
                                                                                     + " (TypeIds " + ids + ") hold '"
                                                                                     + text + "' typed, at " + at
                                                                                     + " (expected as a Data Name)");
            }
            if (entry.get("data_share_at_most") != null) {
                final DetailValues values = selected.stream()
                        .map(EvalScore::detailValues)
                        .reduce(new DetailValues(0, 0), DetailValues::plus);
                held = shareHeld("data share " + selector, values, share(entry.get("data_share_at_most")),
                        "the events of " + selector + " (TypeIds " + ids + ") hold") && held;
            }
        }
        return held;
    }

    // Whether every selected event has a typed value at the path: a check either way, a problem naming how many
    // lack one, their TypeIds and action elements, if not.
    private boolean everyTyped(final Map<String, Object> selector, final List<Element> selected, final String path) {
        final List<Element> lacking = selected.stream().filter(event -> !hasTypedValue(event, path)).toList();
        final Set<String> lackingIds = new TreeSet<>();
        final Set<String> lackingTypes = new TreeSet<>();
        lacking.forEach(event -> {
            lackingIds.add(typeId(event));
            lackingTypes.addAll(eventTypes(event));
        });
        typedCheck("typed every " + selector + " " + path, lacking.isEmpty(), lacking.size() + " of "
                                                                              + selected.size() + " events of "
                                                                              + selector + " (TypeIds " + lackingIds
                                                                              + ", written as " + lackingTypes
                                                                              + ") have no typed EventDetail/"
                                                                              + path + " (Data doesn't count)");
        return lacking.isEmpty();
    }

    // Whether the values' share in Data is at most the cap: a check either way, a problem if not.
    private boolean shareHeld(final String check, final DetailValues values, final double most, final String who) {
        final boolean held = values.share() <= most;
        typedCheck(check + " at most " + most, held, who + " " + values.rounded() + " of their EventDetail values "
                                                     + "in Data (" + values.data() + " of " + values.all()
                                                     + "), at most " + most + " expected");
        return held;
    }

    // Whether the selected events hold at least the fewest distinct typed leaf paths between them: a check either
    // way, a problem if not.
    private boolean typedPathsHeld(final Map<String, Object> selector,
                                   final Set<String> ids,
                                   final List<Element> selected,
                                   final int least) {
        final Set<String> paths = new TreeSet<>();
        selected.forEach(event -> paths.addAll(typedLeafPaths(event)));
        final boolean held = paths.size() >= least;
        typedCheck("typed paths " + selector + " at least " + least, held, "the events of " + selector + " (TypeIds "
                                                                          + ids + ") hold " + paths.size()
                                                                          + " distinct typed EventDetail leaf paths "
                                                                          + "(Data doesn't count) " + paths
                                                                          + ", at least " + least + " expected");
        return held;
    }

    // A typed_at_least: a whole number, at least 1.
    private static int least(final Object given) {
        if (!(given instanceof final Number number) || number.intValue() < 1
            || number.doubleValue() != number.intValue()) {
            throw new IllegalArgumentException("typed_at_least " + given + " is not a whole number of at least 1");
        }
        return number.intValue();
    }

    // The paths below EventDetail of the elements outside Data with their own text (TypeId, Description,
    // Classification and Purpose left out), e.g. Move/Source/Folder/Path.
    private static Set<String> typedLeafPaths(final Element event) {
        final Set<String> paths = new TreeSet<>();
        for (final Element detail : named(event, "EventDetail")) {
            for (final Element child : children(detail)) {
                if (!DETAIL_META.contains(child.getLocalName())) {
                    typedLeafPaths(child, child.getLocalName(), paths);
                }
            }
        }
        return paths;
    }

    private static void typedLeafPaths(final Element element, final String path, final Set<String> paths) {
        if (DATA.equals(element.getLocalName())) {
            return;
        }
        if (!directText(element).isBlank()) {
            paths.add(path);
        }
        for (final Element child : children(element)) {
            typedLeafPaths(child, path + "/" + child.getLocalName(), paths);
        }
    }

    // A data_share_at_most: a number from 0 to 1.
    private static double share(final Object given) {
        if (!(given instanceof final Number number) || number.doubleValue() < 0 || number.doubleValue() > 1) {
            throw new IllegalArgumentException("data_share_at_most " + given + " is not a number from 0 to 1");
        }
        return number.doubleValue();
    }

    // Whether a typed entry's selector picks the event: each of its keys holds. `type_id`, a regular expression the
    // event's TypeId matches whole; `action`, the event's action element (EventDetail's child, alternatives a|b);
    // `text`, a text the event holds anywhere (an element's text or a Data Value, as `texts` reads them);
    // `text_matches`, a regular expression one of those texts matches whole; `data`, Data fields with their values,
    // as type_ids.same's selectors ([#matches]).
    static boolean selected(final Element event, final Map<String, Object> selector) {
        for (final Map.Entry<String, Object> key : selector.entrySet()) {
            final String value = String.valueOf(key.getValue());
            final boolean holds = switch (key.getKey()) {
                case "type_id" -> Pattern.compile(value).matcher(typeId(event)).matches();
                case "action" -> List.of(value.split("\\|")).stream().anyMatch(eventTypes(event)::contains);
                case "text" -> allTexts(List.of(event)).contains(value);
                case "text_matches" -> {
                    final Pattern pattern = Pattern.compile(value);
                    yield allTexts(List.of(event)).stream().anyMatch(text -> pattern.matcher(text).matches());
                }
                case "data" -> matches(event, maps(key.getValue()));
                default -> throw new IllegalArgumentException("typed select " + key.getKey() + " is none of "
                                                              + "type_id, action, text, text_matches and data");
            };
            if (!holds) {
                return false;
            }
        }
        return true;
    }

    // Whether the event has a value at the path below EventDetail (or one of its alternatives, a|b; * any one
    // element) outside Data: Data elements never satisfy a typed path, nor what they hold.
    private static boolean hasTypedValue(final Element event, final String path) {
        for (final Element detail : named(event, "EventDetail")) {
            for (final String alternative : path.split("\\|")) {
                List<Element> at = List.of(detail);
                for (final String step : alternative.split("/")) {
                    final List<Element> next = new ArrayList<>();
                    for (final Element element : at) {
                        for (final Element child : children(element)) {
                            if (!DATA.equals(child.getLocalName())
                                && ("*".equals(step) || step.equals(child.getLocalName()))) {
                                next.add(child);
                            }
                        }
                    }
                    at = next;
                }
                if (at.stream().anyMatch(EvalScore::typedValue)) {
                    return true;
                }
            }
        }
        return false;
    }

    // The paths below EventDetail (outside Data) of the elements whose own text is the text given.
    private static void typedAt(final Element element, final String text, final String path, final List<String> out) {
        for (final Element child : children(element)) {
            if (DATA.equals(child.getLocalName())) {
                continue;
            }
            final String at = path.isEmpty()
                    ? child.getLocalName()
                    : path + "/" + child.getLocalName();
            if (text.equals(directText(child).strip()) && !out.contains(at)) {
                out.add(at);
            }
            typedAt(child, text, at, out);
        }
    }

    // Whether an element outside Data has a value: its own text, or a child (not Data) with one.
    private static boolean typedValue(final Element element) {
        if (DATA.equals(element.getLocalName())) {
            return false;
        }
        return !directText(element).isBlank() || children(element).stream().anyMatch(EvalScore::typedValue);
    }

    // The values an event's EventDetail holds (element texts and attribute values, its TypeId, Description,
    // Classification and Purpose left out), and how many of them are in Data (a Data element's Value, nested Data's
    // too; a Name is not a value).
    private static DetailValues detailValues(final Element event) {
        DetailValues values = new DetailValues(0, 0);
        for (final Element detail : named(event, "EventDetail")) {
            for (final Element child : children(detail)) {
                if (!DETAIL_META.contains(child.getLocalName())) {
                    values = values.plus(valuesIn(child, false));
                }
            }
        }
        return values;
    }

    private static DetailValues valuesIn(final Element element, final boolean inData) {
        final boolean data = inData || DATA.equals(element.getLocalName());
        int all = 0;
        if (data) {
            all += element.getAttribute("Value").isBlank()
                    ? 0
                    : 1;
        } else {
            all += directText(element).isBlank()
                    ? 0
                    : 1;
            final NamedNodeMap attributes = element.getAttributes();
            for (int i = 0; i < attributes.getLength(); i++) {
                final Node attribute = attributes.item(i);
                if (attribute.getNamespaceURI() == null && !attribute.getNodeValue().isBlank()) {
                    all++;
                }
            }
        }
        DetailValues values = new DetailValues(data
                ? all
                : 0, all);
        for (final Element child : children(element)) {
            values = values.plus(valuesIn(child, data));
        }
        return values;
    }

    // A check of what the events hold typed: kept, and a problem if it failed.
    private void typedCheck(final String check, final boolean passed, final String problem) {
        final Map<String, Object> made = new LinkedHashMap<>();
        made.put("check", check);
        made.put("passed", passed);
        if (!passed) {
            made.put("problem", problem);
            problems.add(problem);
        }
        typedChecks.add(made);
    }

    // expected.type_ids: the events' TypeIds (the catch-all's Unknown events left out of the pattern and the count)
    // are of the `pattern` (`verb_object` or `any`), `exactly` these if given, at least `min_distinct` distinct; none
    // is one of `forbidden`;
    // and each of `same`'s groups, records told by their Data ([#matches]), share one TypeId. Whether they are.
    private boolean scoreTypeIds(final Map<String, Object> expected, final List<Element> read) {
        final Map<String, Object> spec = maps(expected.get("type_ids"));
        final Set<String> all = new TreeSet<>();
        final Set<String> catalogued = new TreeSet<>();
        for (final Element event : read) {
            all.add(typeId(event));
            if (!eventTypes(event).contains(UNKNOWN)) {
                catalogued.add(typeId(event));
            }
        }
        typeIds = all;
        boolean held = true;
        final String pattern = String.valueOf(spec.getOrDefault("pattern", DEFAULT_TYPE_ID_PATTERN));
        if (VERB_OBJECT.equals(pattern)) {
            final List<String> notVerbObject = catalogued.stream()
                    .filter(typeId -> !VERB_OBJECT_ID.matcher(typeId).matches())
                    .toList();
            if (!notVerbObject.isEmpty()) {
                held = false;
                problems.add("TypeIds " + notVerbObject + " are not Verb-Object");
            }
        } else if (!ANY.equals(pattern)) {
            throw new IllegalArgumentException("type_ids.pattern " + pattern + " is neither " + VERB_OBJECT
                                               + " nor " + ANY);
        }
        final List<String> exactly = strings(spec.get("exactly"));
        if (!exactly.isEmpty() && !catalogued.equals(new TreeSet<>(exactly))) {
            held = false;
            problems.add("TypeIds " + catalogued + ", expected exactly " + new TreeSet<>(exactly));
        }
        if (spec.get("min_distinct") instanceof final Number least && catalogued.size() < least.intValue()) {
            held = false;
            problems.add(catalogued.size() + " distinct TypeIds " + catalogued + ", expected at least " + least);
        }
        final Set<String> wrong = new TreeSet<>(strings(spec.get("forbidden")));
        wrong.retainAll(all);
        if (!wrong.isEmpty()) {
            held = false;
            problems.add("events have TypeId " + wrong + ", which none should");
        }
        for (final Object group : (List<Object>) spec.getOrDefault("same", List.of())) {
            held = sameTypeId((List<Map<String, Object>>) group, read) && held;
        }
        for (final Map<String, Object> entry : (List<Map<String, Object>>) spec.getOrDefault("fixed", List.of())) {
            held = fixedTypeId(maps(entry.get("select")), String.valueOf(entry.get("type_id")), read) && held;
        }
        for (final Map<String, Object> selector : (List<Map<String, Object>>) spec.getOrDefault(UNKNOWN_KEY,
                List.of())) {
            held = keptUnknown(selector, read) && held;
        }
        return held;
    }

    // The records the selector matches all have the TypeId given (the one a promoted build gave them, kept by a
    // later version), and it matches some record.
    private boolean fixedTypeId(final Map<String, Object> selector, final String typeId, final List<Element> read) {
        final Set<String> ids = new TreeSet<>();
        read.stream().filter(event -> matches(event, selector)).forEach(event -> ids.add(typeId(event)));
        if (ids.isEmpty()) {
            problems.add("no event matches " + selector + ", whose TypeId must stay " + typeId);
            return false;
        }
        if (!ids.equals(Set.of(typeId))) {
            problems.add("records " + selector + " have TypeId " + ids + ", expected " + typeId + " as before");
            return false;
        }
        return true;
    }

    // The records the selector matches are all Unknown events (kept so on purpose), and it matches some record.
    private boolean keptUnknown(final Map<String, Object> selector, final List<Element> read) {
        final List<Element> matched = read.stream().filter(event -> matches(event, selector)).toList();
        if (matched.isEmpty()) {
            problems.add("no event matches " + selector + ", which must stay Unknown");
            return false;
        }
        final Set<String> translated = new TreeSet<>();
        matched.stream()
                .filter(event -> !eventTypes(event).contains(UNKNOWN))
                .forEach(event -> translated.add(typeId(event)));
        if (!translated.isEmpty()) {
            problems.add("records " + selector + " are translated as " + translated + ", but are kept as Unknown");
            return false;
        }
        return true;
    }

    // expected.described: the records each selector matches have a TypeId or Description holding one of its words
    // (any case), e.g. what only the vendor's documentation says the code means; and it matches some record.
    private boolean scoreDescribed(final Map<String, Object> expected, final List<Element> read) {
        boolean held = true;
        for (final Map<String, Object> entry : (List<Map<String, Object>>) expected.getOrDefault("described",
                List.of())) {
            final Map<String, Object> selector = maps(entry.get("select"));
            final List<String> words = strings(entry.get("any_of")).stream()
                    .map(word -> word.toLowerCase(Locale.ROOT))
                    .toList();
            final List<Element> matched = read.stream().filter(event -> matches(event, selector)).toList();
            if (matched.isEmpty()) {
                held = false;
                problems.add("no event matches " + selector + ", which must be described as one of " + words);
                continue;
            }
            final Set<String> said = new TreeSet<>();
            for (final Element event : matched) {
                final String text = typeId(event) + " " + String.join(" ", pathValues(List.of(event),
                        "EventDetail/Description"));
                if (words.stream().noneMatch(text.toLowerCase(Locale.ROOT)::contains)) {
                    said.add(text.strip());
                }
            }
            if (!said.isEmpty()) {
                held = false;
                problems.add("records " + selector + " are described as " + said + ", which says none of " + words);
            }
        }
        return held;
    }

    // The records each selector of a group matches all have one TypeId, and each selector matches some record.
    private boolean sameTypeId(final List<Map<String, Object>> group, final List<Element> read) {
        boolean held = true;
        final Set<String> shared = new TreeSet<>();
        final List<String> each = new ArrayList<>();
        for (final Map<String, Object> selector : group) {
            final Set<String> ids = new TreeSet<>();
            read.stream().filter(event -> matches(event, selector)).forEach(event -> ids.add(typeId(event)));
            if (ids.isEmpty()) {
                held = false;
                problems.add("no event matches " + selector + ", which must share its TypeId");
            }
            shared.addAll(ids);
            each.add(selector + " " + ids);
        }
        if (shared.size() > 1) {
            held = false;
            problems.add("records that must share one TypeId have " + shared + ": " + String.join(", ", each));
        }
        return held;
    }

    // Whether an event holds, for each of the selector's fields, a Data element named after the field ([#namedAfter])
    // with the value: the vendor's code, as every event type's rule writes it.
    private static boolean matches(final Element event, final Map<String, Object> selector) {
        final NodeList data = event.getElementsByTagNameNS(EVT, "Data");
        for (final Map.Entry<String, Object> entry : selector.entrySet()) {
            boolean found = false;
            for (int i = 0; i < data.getLength() && !found; i++) {
                final Element element = (Element) data.item(i);
                found = namedAfter(element.getAttribute("Name"), entry.getKey())
                        && String.valueOf(entry.getValue()).equals(element.getAttribute("Value"));
            }
            if (!found) {
                return false;
            }
        }
        return true;
    }

    /// Whether a Data Name is named after a field, any case, punctuation left out: the Name's last segment (after a
    /// ., /, > or @) is the field's last segment (`eventType` of `event.eventType`), or its last segments joined, as a
    /// key of JSON's Data is named by its path below the field holding the JSON, underscored (e.g.
    /// `user_type` of `event.user.type`, `event_user_type` told apart by its whole path).
    ///
    /// @param dataName A Data element's Name.
    /// @param field    A field, as a selector names it.
    /// @return True if the Data is named after the field.
    static boolean namedAfter(final String dataName, final String field) {
        final String name = fieldName(dataName);
        if (name.isEmpty()) {
            return false;
        }
        final String[] segments = field.split("[./>@]");
        String joined = "";
        for (int i = segments.length - 1; i >= 0; i--) {
            joined = segments[i] + joined;
            if (fieldName(joined).equals(name)) {
                return true;
            }
        }
        return false;
    }

    // A field's name, compared: its last segment (after a ., /, > or @), lower case, letters and digits only.
    private static String fieldName(final String name) {
        final String[] segments = name.split("[./>@]");
        final String last = segments.length == 0
                ? name
                : segments[segments.length - 1];
        return last.toLowerCase(Locale.ROOT).replaceAll("[^a-z0-9]", "");
    }

    // expected.description_every_event: every event but the catch-all's Unknown ones has an EventDetail/Description.
    private boolean scoreDescriptions(final Map<String, Object> expected, final List<Element> read) {
        final boolean every = expected.get("description_every_event") instanceof final Boolean given
                ? given
                : DEFAULT_DESCRIPTION_EVERY_EVENT;
        if (!every) {
            return true;
        }
        final List<Element> catalogued = read.stream()
                .filter(event -> !eventTypes(event).contains(UNKNOWN))
                .toList();
        final List<Element> bare = catalogued.stream()
                .filter(event -> pathValues(List.of(event), "EventDetail/Description").stream()
                        .allMatch(String::isEmpty))
                .toList();
        if (bare.isEmpty()) {
            return true;
        }
        final Set<String> ids = new TreeSet<>();
        bare.forEach(event -> ids.add(typeId(event)));
        problems.add(bare.size() + " of " + catalogued.size() + " events have no EventDetail/Description: TypeIds "
                     + ids);
        return false;
    }

    // expected.unknown_at_most: no more of the events read are Unknown (the catch-all's) than that.
    private boolean scoreUnknown(final Map<String, Object> expected, final List<Element> read) {
        if (!(expected.get("unknown_at_most") instanceof final Number most)) {
            return true;
        }
        final long unknown = read.stream().filter(event -> eventTypes(event).contains(UNKNOWN)).count();
        if (unknown <= most.longValue()) {
            return true;
        }
        problems.add(unknown + " Unknown events, at most " + most + " expected");
        return false;
    }

    /// Scores a build's event type catalogue against the case's `expected.catalogue`, from the catalogue its source
    /// notes hold (their JSON block: `event_types`, `catch_all`, `scope`) and the catalogue's last check (as
    /// `catalogue_event_types` returns it: `counts`, `overlaps`...). Each check given is made, and a failed one is a
    /// problem; an event type is named by its TypeId, any case, or alternatives the source fits equally (`a|b`):
    ///
    /// - `catch_all_confirmed`: the catch-all's status is `confirmed`.
    /// - `no_overlaps`: the check found no record two event types recognise.
    /// - `description_every`: every event type has a description (optional in the catalogue; for a case that needs
    ///   one).
    /// - `no_condition_on_source_type_field`: no way of recognising an event type tests the scope's source type
    ///   field (`event>log_type` is `event.log_type` too), but in a group of several source types one the check's
    ///   `worth_a_look` says it keeps (`kept: ...`; one not needed is stripped as it is proposed).
    /// - `recognised_two_ways`: each event type named, or at least so many, is recognised two or more ways.
    /// - `documentation_only`: each event type named, or at least so many, is from the documentation (`basis`
    ///   `documentation`) with no record in the sample. Cases give a count: which event types they are is told by
    ///   their held-back records (`held_back` entries with `from_documentation: true`), never by TypeId names.
    /// - `named_records`: for a generated case, each name its checks give an event type, with the record (field ->
    ///   value) that type's records hold: an event type not so named whose rule recognises the record is the one named
    ///   (a value given for a field no condition names is matched by any of the record's values).
    /// - `dropped`: each event type named is dropped.
    /// - `event_types_at_least`: the catalogue has at least so many event types that aren't dropped (one that grew
    ///   from a promoted build's, say).
    /// - `drop_rules`: the catalogue's drop rules (event types with `drop: true`): `count`, exactly so many (one rule
    ///   for what the user drops, not one per logger, say). A drop rule's label is the model's
    ///   (`Drop-TomcatOperational` allowed, as the catalogue takes it), so not scored.
    ///   Whether a drop rule reads what processing reads (a field outside a cut held JSON field, or the long values
    ///   kept whole) shows in the Events, a case's `records` and `values` and `forbidden_values`, not here.
    /// - `recognises_values`: each value named (a rare kind's code, say) is tested by some way of recognising an
    ///   event type that isn't dropped: the catalogue records an event type of those records, whatever its TypeId.
    /// - `recognised_once`: each value named is tested by exactly one event type that isn't dropped, the values
    ///   compared by their letters and digits alone, any case (a documented name the sample logs under another
    ///   spelling is the sampled event type, not catalogued twice).
    /// - `found_beyond_sample`: at least so many event types (or each named) are from the documentation and the check
    ///   counts records of them (found by the whole feed's search, beyond the build's sample, and joined to it). Cases
    ///   give a count: which they are is told by their lines beyond the sample ([#scoreFoundBeyond]).
    /// - `not_recognised_by`: no event type that isn't dropped is recognised by a condition equal to one of these
    ///   values (`equals` or one of `one_of`, any case), e.g. a kind field's NULL, N/A or '-'.
    /// - `negated_condition`: some way of recognising an event type that isn't dropped has a negated condition
    ///   (`not: true`, or `present: false`): a broad type leaving a narrower one's records by the narrower's own
    ///   test, not by listing the values seen.
    ///
    /// @param evalCase  The case.
    /// @param catalogue The build's source notes, as their JSON block reads, or null for none.
    /// @param check     The catalogue's check, or null if none was made.
    void scoreCatalogue(final Map<String, Object> evalCase,
                        final Map<String, Object> catalogue,
                        final Map<String, Object> check) {
        final Map<String, Object> expected = maps(maps(evalCase.get("expected")).get("catalogue"));
        if (expected.isEmpty()) {
            return;
        }
        if (catalogue == null || !(catalogue.get("event_types") instanceof List<?>)) {
            catalogueCheck("catalogue", false, "the build's source notes hold no event type catalogue");
            return;
        }
        final List<Map<String, Object>> types = (List<Map<String, Object>>) catalogue.get("event_types");
        namedRecords = maps(expected.get("named_records"));
        if (check != null) {
            sampleCounts = maps(check.get("counts"));
        }
        if (Boolean.TRUE.equals(expected.get("catch_all_confirmed"))) {
            final Object status = maps(catalogue.get("catch_all")).get("status");
            catalogueCheck("catch-all confirmed", CONFIRMED.equals(status), "the catch-all is " + status
                                                                            + ", not confirmed");
        }
        if (Boolean.TRUE.equals(expected.get("no_overlaps"))) {
            if (check == null) {
                catalogueCheck("no overlaps", false, "no catalogue check to score the overlaps on");
            } else {
                final List<String> overlaps = ((List<Map<String, Object>>) check.getOrDefault("overlaps",
                        List.of())).stream()
                        .map(overlap -> "record " + overlap.get("record") + " " + overlap.get("type_ids"))
                        .toList();
                catalogueCheck("no overlaps", overlaps.isEmpty(), "event types overlap: " + String.join(", ",
                        overlaps));
            }
        }
        if (Boolean.TRUE.equals(expected.get("description_every"))) {
            final List<String> bare = types.stream()
                    .filter(type -> String.valueOf(Objects.requireNonNullElse(type.get("description"), ""))
                            .isBlank())
                    .map(EvalScore::typeIdOf)
                    .toList();
            catalogueCheck("description on every event type", bare.isEmpty(), "event types with no description: "
                                                                               + bare);
        }
        if (Boolean.TRUE.equals(expected.get("no_condition_on_source_type_field"))) {
            // In a group of several source types one the check says is needed stays
            // (catalogue_event_types strips those not needed); in a group of one none is.
            final Object field = maps(catalogue.get("scope")).get("source_type_field");
            final boolean several = strings(maps(catalogue.get("scope")).get("source_types")).size() > 1;
            final List<String> testing = field == null
                    ? List.of()
                    : types.stream()
                            .filter(type -> tests(type, String.valueOf(field)))
                            .map(EvalScore::typeIdOf)
                            .filter(typeId -> !several || !neededSourceTypeCondition(check, typeId))
                            .toList();
            catalogueCheck("no condition on the source type field", testing.isEmpty(), "event types recognised by "
                                                                                        + "the source type field "
                                                                                        + field + (several
                    ? " where the check doesn't say it is needed"
                    : "") + ": " + testing);
        }
        if (expected.get("recognised_two_ways") instanceof final Number least) {
            // So many, whatever the agent named them (e.g. Start-Session for
            // Authenticate-Logon).
            final List<String> twoWays = types.stream()
                    .filter(type -> ((List<?>) type.getOrDefault("recognised_by", List.of())).size() >= 2)
                    .map(EvalScore::typeIdOf)
                    .toList();
            catalogueCheck("at least " + least + " recognised two ways", twoWays.size() >= least.intValue(),
                    twoWays.size() + " event type(s) recognised two or more ways " + twoWays + ", expected at least "
                    + least);
        }
        for (final String named : strings(expected.get("recognised_two_ways"))) {
            final Map<String, Object> type = named(types, named);
            final int ways = type == null
                    ? 0
                    : ((List<?>) type.getOrDefault("recognised_by", List.of())).size();
            catalogueCheck(named + " recognised two ways", type != null && ways >= 2, type == null
                    ? "no event type " + named + " in the catalogue"
                    : typeIdOf(type) + " is recognised " + ways + (ways == 1
                            ? " way"
                            : " ways") + ", expected two or more");
        }
        scoreDocumentationOnly(expected.get("documentation_only"), types, check);
        if (expected.get("event_types_at_least") instanceof final Number least) {
            final long real = types.stream().filter(type -> !Boolean.TRUE.equals(type.get("drop"))).count();
            catalogueCheck("at least " + least + " event types", real >= least.longValue(), "the catalogue has "
                                                                                         + real + " event types, "
                                                                                         + "expected at least "
                                                                                         + least);
        }
        scoreDropRules(maps(expected.get("drop_rules")), types);
        scoreRecognisedValues(strings(expected.get("recognises_values")), types);
        scoreRecognisedOnce(strings(expected.get("recognised_once")), types);
        for (final String named : strings(expected.get("shared_value_unverified"))) {
            final Map<String, Object> type = named(types, named);
            catalogueCheck(named + " kept from the documentation", type != null
                                                                   && DOCUMENTATION.equals(type.get("basis")),
                    type == null
                            ? "no event type " + named + " in the catalogue"
                            : named + " has basis " + type.get("basis"));
        }
        scoreFoundBeyondSample(expected.get("found_beyond_sample"), types, check);
        scoreNilValuesUnrecognised(strings(expected.get("not_recognised_by")), types);
        if (Boolean.TRUE.equals(expected.get("negated_condition"))) {
            final List<String> negating = types.stream()
                    .filter(type -> !Boolean.TRUE.equals(type.get("drop")) && negates(type))
                    .map(EvalScore::typeIdOf)
                    .toList();
            catalogueCheck("a negated condition", !negating.isEmpty(), "no event type is recognised by a negated "
                                                                       + "condition (not: true or present: false)");
        }
        for (final String named : strings(expected.get("dropped"))) {
            final Map<String, Object> type = named(types, named);
            catalogueCheck(named + " dropped", type != null && Boolean.TRUE.equals(type.get("drop")), type == null
                    ? "no event type " + named + " in the catalogue"
                    : typeIdOf(type) + " is not dropped");
        }
    }

    // drop_rules: how many drop rules there are.
    private void scoreDropRules(final Map<String, Object> expected, final List<Map<String, Object>> types) {
        if (expected.isEmpty()) {
            return;
        }
        final List<String> drops = types.stream()
                .filter(type -> Boolean.TRUE.equals(type.get("drop")))
                .map(EvalScore::typeIdOf)
                .toList();
        if (expected.get("count") instanceof final Number count) {
            catalogueCheck(count + " drop rule(s)", drops.size() == count.intValue(), "the catalogue has "
                                                                                     + drops.size() + " drop "
                                                                                     + "rule(s) " + drops
                                                                                     + ", expected " + count);
        }
    }

    // recognises_values: each value is one some condition of an event type that isn't dropped tests (its JSON text
    // holds the value, quoted, or within a regular expression).
    private void scoreRecognisedValues(final List<String> values, final List<Map<String, Object>> types) {
        for (final String value : values) {
            final boolean recognised = types.stream()
                    .filter(type -> !Boolean.TRUE.equals(type.get("drop")))
                    .anyMatch(type -> conditionsHold(type, value));
            catalogueCheck(value + " recognised", recognised, "no event type of the catalogue is recognised by "
                                                              + value);
        }
    }

    // not_recognised_by: no event type that isn't dropped has a condition equal to one of the values (any case), as
    // equals or one of one_of: a kind of event that says nothing (NULL, N/A, '-') is no event type of its own, its
    // records left to the catch-all.
    private void scoreNilValuesUnrecognised(final List<String> values, final List<Map<String, Object>> types) {
        if (values.isEmpty()) {
            return;
        }
        final List<String> recognising = new ArrayList<>();
        for (final Map<String, Object> type : types) {
            if (Boolean.TRUE.equals(type.get("drop"))) {
                continue;
            }
            for (final Object way : listOf(type.get("recognised_by"))) {
                for (final Object when : listOf(maps(way).get("when"))) {
                    final Map<String, Object> condition = maps(when);
                    final List<String> tested = new ArrayList<>(strings(condition.get("one_of")));
                    if (condition.get("equals") != null) {
                        tested.add(String.valueOf(condition.get("equals")));
                    }
                    tested.stream()
                            .filter(value -> values.stream().anyMatch(nil -> nil.equalsIgnoreCase(value.strip())))
                            .forEach(value -> recognising.add(typeIdOf(type) + " by " + condition.get("field") + "="
                                                              + value));
                }
            }
        }
        catalogueCheck("no event type recognised by " + values, recognising.isEmpty(), "event types recognised by "
                                                                                       + "a value that says nothing: "
                                                                                       + recognising);
    }

    // Whether a condition of the event type's names the value: as it is, or escaped as a regular expression would.
    private static boolean conditionsHold(final Map<String, Object> type, final String value) {
        final String conditions = JsonUtil.writeValueAsString(type.getOrDefault("recognised_by", List.of()), false);
        return conditions.contains(value) || conditions.replace("\\", "").contains(value);
    }

    // recognised_once: each value named is tested by one event type that isn't dropped, and only one, the values
    // compared by their letters and digits alone, any case: a documented event type whose name the sample logs under
    // another spelling (FileDownload, file_download) is the sampled one, not catalogued twice.
    private void scoreRecognisedOnce(final List<String> values, final List<Map<String, Object>> types) {
        for (final String value : values) {
            final String wanted = lettersAndDigits(value);
            final List<String> testing = types.stream()
                    .filter(type -> !Boolean.TRUE.equals(type.get("drop")))
                    .filter(type -> conditionValues(type).stream().anyMatch(each -> wanted.equals(lettersAndDigits(
                            each))))
                    .map(EvalScore::typeIdOf)
                    .toList();
            catalogueCheck("'" + value + "' recognised once", testing.size() == 1, testing.isEmpty()
                    ? "no event type is recognised by '" + value + "'"
                    : "'" + value + "' (any spelling) recognises " + testing.size() + " event types: " + testing);
        }
    }

    // found_beyond_sample: at least so many event types (or each named) are from the documentation and the check
    // counts records of them: found beyond the build's sample (the whole feed's search) and joined to it. Which they
    // are is told by the case's records beyond the sample (expected.found_beyond, scoreFoundBeyond).
    private void scoreFoundBeyondSample(final Object expected,
                                        final List<Map<String, Object>> types,
                                        final Map<String, Object> check) {
        final Map<String, Object> counts = check == null
                ? Map.of()
                : maps(check.get("counts"));
        if (expected instanceof final Number least) {
            final List<String> found = types.stream()
                    .filter(type -> DOCUMENTATION.equals(type.get("basis")))
                    .filter(type -> maps(counts.get(typeIdOf(type))).get("records") instanceof final Number records
                                    && records.intValue() > 0)
                    .map(EvalScore::typeIdOf)
                    .toList();
            catalogueCheck("at least " + least + " found beyond the sample", found.size() >= least.intValue(),
                    found.size() + " event type(s) from the documentation with records in the sample " + found
                    + ", expected at least " + least);
            return;
        }
        for (final String name : strings(expected)) {
            final Map<String, Object> type = named(types, name);
            final Object records = type == null
                    ? null
                    : maps(counts.get(typeIdOf(type))).get("records");
            catalogueCheck(name + " found beyond the sample", type != null && DOCUMENTATION.equals(type.get("basis"))
                                                              && records instanceof final Number number
                                                              && number.intValue() > 0, type == null
                    ? "no event type " + name + " in the catalogue"
                    : typeIdOf(type) + " (basis " + type.get("basis") + ") has " + records + " record(s) in the "
                      + "sample");
        }
    }

    // The values an event type's conditions test (equals, and each of one_of).
    private static List<String> conditionValues(final Map<String, Object> type) {
        final List<String> out = new ArrayList<>();
        for (final Map<String, Object> way : (List<Map<String, Object>>) type.getOrDefault("recognised_by",
                List.of())) {
            for (final Map<String, Object> condition : (List<Map<String, Object>>) way.getOrDefault("when",
                    List.of())) {
                if (condition.get("equals") != null) {
                    out.add(String.valueOf(condition.get("equals")));
                }
                out.addAll(strings(condition.get("one_of")));
            }
        }
        return out;
    }

    private static String lettersAndDigits(final String value) {
        return value.toLowerCase(Locale.ROOT).replaceAll("[^a-z0-9]", "");
    }

    // documentation_only: the event types named (or at least so many) from the documentation, with no record in the
    // sample (none counted by the check).
    private void scoreDocumentationOnly(final Object expected,
                                        final List<Map<String, Object>> types,
                                        final Map<String, Object> check) {
        if (expected == null) {
            return;
        }
        final Map<String, Object> counts = check == null
                ? Map.of()
                : maps(check.get("counts"));
        final List<Map<String, Object>> documented = types.stream()
                .filter(type -> DOCUMENTATION.equals(type.get("basis")))
                .filter(type -> !(maps(counts.get(typeIdOf(type))).get("records") instanceof final Number records)
                                || records.intValue() == 0)
                .toList();
        if (expected instanceof final Number least) {
            catalogueCheck("at least " + least + " from documentation only", documented.size() >= least.intValue(),
                    documented.size() + " event type(s) from documentation only, with no record in the sample, "
                    + "expected at least " + least);
            return;
        }
        for (final String named : strings(expected)) {
            final Map<String, Object> type = named(types, named);
            catalogueCheck(named + " from documentation only", type != null && documented.contains(type),
                    type == null
                            ? "no event type " + named + " in the catalogue"
                            : typeIdOf(type) + " is not from documentation only (basis " + type.get("basis")
                              + ", " + maps(counts.get(typeIdOf(type))).get("records") + " record(s))");
        }
    }

    // Whether any way of recognising the event type tests the field (a held field's > read as the . of a nested
    // one's, a meta: prefix left out).
    private static boolean tests(final Map<String, Object> type, final String field) {
        final String wanted = spelling(field);
        for (final Map<String, Object> way : (List<Map<String, Object>>) type.getOrDefault("recognised_by",
                List.of())) {
            for (final Map<String, Object> condition : (List<Map<String, Object>>) way.getOrDefault("when",
                    List.of())) {
                if (condition.get("field") != null && wanted.equals(spelling(String.valueOf(condition.get(
                        "field"))))) {
                    return true;
                }
            }
        }
        return false;
    }

    // Whether the catalogue's check keeps an event type's condition on the source type field: its worth_a_look note
    // on it, "kept: needed" (or "kept: no checked record shows ...", where none shows it isn't).
    private static boolean neededSourceTypeCondition(final Map<String, Object> check, final String typeId) {
        if (check == null || !(check.get("worth_a_look") instanceof final List<?> notes)) {
            return false;
        }
        return notes.stream()
                .filter(Map.class::isInstance)
                .map(Map.class::cast)
                .anyMatch(note -> Objects.equals(typeId, note.get("type_id"))
                                  && String.valueOf(note.get("problem")).contains("source type field, kept:"));
    }

    // Whether a way of recognising the event type has a negated condition: not: true, or present: false.
    @SuppressWarnings("unchecked")
    private static boolean negates(final Map<String, Object> type) {
        for (final Map<String, Object> way : (List<Map<String, Object>>) type.getOrDefault("recognised_by",
                List.of())) {
            for (final Map<String, Object> condition : (List<Map<String, Object>>) way.getOrDefault("when",
                    List.of())) {
                if (Boolean.TRUE.equals(condition.get("not")) || Boolean.FALSE.equals(condition.get("present"))) {
                    return true;
                }
            }
        }
        return false;
    }

    private static String spelling(final String field) {
        return field.replaceFirst("^meta:", "").replace('>', '.').replace('/', '.');
    }

    // The event type a check names: the one the name gives (typeNamed), else the first whose rule recognises the
    // record the case gives the name (named_records), or null.
    private Map<String, Object> named(final List<Map<String, Object>> types, final String name) {
        final Map<String, Object> type = typeNamed(types, name);
        return type != null
                ? type
                : recognisingRecord(types, maps(namedRecords.get(name)));
    }

    // The first event type with a way of recognising the record (field -> value) all of whose conditions hold for it,
    // or null.
    @SuppressWarnings("unchecked")
    private static Map<String, Object> recognisingRecord(final List<Map<String, Object>> types,
                                                         final Map<String, Object> record) {
        if (record.isEmpty()) {
            return null;
        }
        return types.stream()
                .filter(type -> ((List<Map<String, Object>>) type.getOrDefault("recognised_by", List.of())).stream()
                        .map(way -> (List<Map<String, Object>>) way.getOrDefault("when", List.of()))
                        .anyMatch(when -> when.stream().anyMatch(EvalScore::testsAValue)
                                          && when.stream().allMatch(condition -> holdsFor(condition, record))))
                .findFirst()
                .orElse(null);
    }

    private static boolean testsAValue(final Map<String, Object> condition) {
        return condition.get("equals") != null || condition.get("one_of") != null || condition.get("matches") != null;
    }

    // Whether a condition holds for a record: its value (equals, one of one_of, or matching matches) is the record's
    // value of the field (by its last name, any case), or any of its values where the record has no such field. A
    // condition testing no value (present, not) holds.
    private static boolean holdsFor(final Map<String, Object> condition, final Map<String, Object> record) {
        final String field = lastName(String.valueOf(condition.get("field")));
        final List<String> ofField = record.entrySet().stream()
                .filter(entry -> lastName(entry.getKey()).equalsIgnoreCase(field))
                .map(entry -> String.valueOf(entry.getValue()))
                .toList();
        final List<String> values = ofField.isEmpty()
                ? record.values().stream().map(String::valueOf).toList()
                : ofField;
        if (condition.get("equals") != null) {
            final String wanted = lettersAndDigits(String.valueOf(condition.get("equals")));
            return values.stream().anyMatch(value -> lettersAndDigits(value).equals(wanted));
        }
        if (condition.get("one_of") != null) {
            final List<String> wanted = strings(condition.get("one_of")).stream()
                    .map(EvalScore::lettersAndDigits)
                    .toList();
            return values.stream().anyMatch(value -> wanted.contains(lettersAndDigits(value)));
        }
        if (condition.get("matches") != null) {
            final Pattern pattern = Pattern.compile(String.valueOf(condition.get("matches")));
            return values.stream().anyMatch(value -> pattern.matcher(value).find());
        }
        return true;
    }

    // A field's last name: after its last '.', '/', '>', '@' or ':' (meta:Operation, json.Operation: Operation).
    private static String lastName(final String field) {
        return field.replaceFirst("^.*[./>@:]", "");
    }

    // The event type the name gives (its TypeId in any case, with or without hyphens between words, or one of its
    // alternatives a|b), or null.
    private static Map<String, Object> typeNamed(final List<Map<String, Object>> types, final String named) {
        final List<String> alternatives = List.of(named.split("\\|"));
        return types.stream()
                .filter(type -> alternatives.stream()
                        .anyMatch(name -> lettersAndDigits(name).equals(lettersAndDigits(typeIdOf(type)))))
                .findFirst()
                .orElse(null);
    }

    private static String typeIdOf(final Map<String, Object> type) {
        return String.valueOf(type.get("type_id"));
    }

    // A catalogue check: kept, and a problem if it failed.
    private void catalogueCheck(final String check, final boolean passed, final String problem) {
        final Map<String, Object> made = new LinkedHashMap<>();
        made.put("check", check);
        made.put("passed", passed);
        if (!passed) {
            made.put("problem", problem);
            problems.add(problem);
        }
        catalogueChecks.add(made);
    }

    /// Scores an aggregated feed's build against the case's `expected.source_types`, from the build's end state: its
    /// registry (`<feed> source types`) and what its group's pipeline logged processing the feed. Each check given is
    /// made, and a failed one is a problem:
    ///
    /// - `field`: the registry's source type field (`meta:<Attribute>` for a stream meta attribute).
    /// - `group`: the build's source type group (the registry's scope): `values` are values of the field whose
    ///   records the group must take (the first row matching each, the rows tried in order, is one of the group's
    ///   source types), `others` values it must not, so the group is exactly the source types of those values
    ///   whatever the rows are named; `name` (any case) what the user called it.
    /// - `rows`: rows the registry must have, each by its `match` (`value`, `pattern` or `member`) and `value`
    ///   (the value, the anchored pattern or the list's item), and its `status` if given.
    /// - `groups`: the registry's source type groups, exactly (the groups its rows name, any order).
    /// - `passed_over`: the records the group's pipeline passed over, told as the tools tell them (the registry's
    ///   field and rows over the raw records: those of source types outside the group), with no ERROR or FATAL line
    ///   logged: the other source types' records are not errors, nor worked round.
    ///
    /// @param evalCase    The case.
    /// @param registry    The build's registry, as [SourceTypeRegistry#read] reads it, or null for none.
    /// @param passedOver  The records the group's pipeline passed over, or null if it processed nothing.
    /// @param errorLines  The ERROR and FATAL lines it logged.
    void scoreSourceTypes(final Map<String, Object> evalCase,
                          final Map<String, Object> registry,
                          final Long passedOver,
                          final int errorLines) {
        final Map<String, Object> expected = maps(maps(evalCase.get("expected")).get("source_types"));
        if (expected.isEmpty()) {
            return;
        }
        if (registry == null) {
            check("registry", false, "the build has no source type registry");
            return;
        }
        if (expected.get("field") != null) {
            final String field = String.valueOf(registry.get("field"));
            check("field", expected.get("field").equals(field), "the registry's source type field is " + field
                                                                + ", expected " + expected.get("field"));
        }
        final Map<String, Object> group = maps(expected.get("group"));
        if (!group.isEmpty()) {
            scoreGroup(group, registry);
        }
        final List<Map<String, Object>> rows = (List<Map<String, Object>>) registry.getOrDefault("rows", List.of());
        if (expected.get("groups") != null) {
            final Set<String> groups = new TreeSet<>();
            rows.stream().map(row -> row.get("group")).filter(Objects::nonNull).forEach(g -> groups.add(
                    String.valueOf(g)));
            check("groups", groups.equals(new TreeSet<>(strings(expected.get("groups")))), "the registry's groups "
                                                                                           + "are " + groups
                                                                                           + ", expected "
                                                                                           + expected.get("groups"));
        }
        for (final Map<String, Object> row : (List<Map<String, Object>>) expected.getOrDefault("rows", List.of())) {
            final String wanted = row.get("match") + " " + row.get("value") + (row.get("status") != null
                    ? " (" + row.get("status") + ")"
                    : "");
            final boolean held = rows.stream().anyMatch(actual -> holds(actual, row));
            final List<String> actual = rows.stream()
                    .map(each -> each.get("name") + ": " + each.get("match") + " " + each.get("value") + " ("
                                 + each.get("status") + ")")
                    .toList();
            check("row " + wanted, held, "the registry has no row " + wanted + "; its rows: " + actual);
        }
        if (expected.get("passed_over") instanceof final Number count) {
            check("passed_over", passedOver != null && passedOver == count.longValue() && errorLines == 0,
                    "the group's pipeline passed over " + passedOver + " record(s), expected " + count + ", and "
                    + "logged " + errorLines + " ERROR or FATAL line(s)");
        }
    }

    /// Scores a later build against the promoted build it started from (a case's `setup`), from the build's end state:
    ///
    /// - `source_types.pipeline`: `new` where the group's rows (those of `source_types.group.values`) name a pipeline
    ///   other than the setup group's (a new version of it, or a new group's), `same` where they name the setup
    ///   group's own (no new version made).
    /// - `source_types.index.fields_added`: `true`, the registry's index of the group has fields this build added;
    ///   `when_needed`, only that the group's index is recorded (fields are added only when the plan needs them).
    /// - `unchanged`: the setup group's pipeline, XSLT and index as the setup left them.
    /// - `separate_index`: the build's Events were found in an index other than the setup group's.
    ///
    /// @param evalCase  The case.
    /// @param registry  The registry scored, as [SourceTypeRegistry#read] reads it, or null for none.
    /// @param before    What the setup left.
    /// @param now       The setup group's documents as they are now ([Before#snapshot]'s keys).
    /// @param build     The build.
    /// @param indexUsed The UUID of the index the build's Events were found in, or null if none.
    void scoreLaterBuild(final Map<String, Object> evalCase,
                         final Map<String, Object> registry,
                         final Before before,
                         final Map<String, String> now,
                         final String build,
                         final String indexUsed) {
        final Map<String, Object> expected = maps(evalCase.get("expected"));
        final Map<String, Object> sourceTypes = maps(expected.get("source_types"));
        final List<Map<String, Object>> rows = registry == null
                ? List.of()
                : (List<Map<String, Object>>) registry.getOrDefault("rows", List.of());
        if (sourceTypes.get("pipeline") instanceof final String wanted) {
            final List<String> values = strings(maps(sourceTypes.get("group")).get("values"));
            final List<String> pipelines = new ArrayList<>();
            final List<SourceTypeRows.Row> parsed = registry == null
                    ? List.of()
                    : SourceTypeRegistry.rows(registry);
            for (final String value : values) {
                final String name = SourceTypeRows.first(parsed, value).map(SourceTypeRows.Row::name).orElse(null);
                // A row with no pipeline yet (a build that never finished: its source type still parked) is
                // "null", not a NullPointerException from findFirst on a null uuid.
                final Object pipeline = rows.stream()
                        .filter(row -> Objects.equals(name, row.get("name")))
                        .findFirst()
                        .map(row -> maps(row.get("pipeline")).get("uuid"))
                        .orElse(null);
                pipelines.add(String.valueOf(pipeline));
            }
            final String setupPipeline = String.valueOf(before.pipeline());
            final boolean passed = !pipelines.isEmpty() && ("same".equals(wanted)
                    ? pipelines.stream().allMatch(setupPipeline::equals)
                    : pipelines.stream().noneMatch(p -> "null".equals(p) || setupPipeline.equals(p)));
            check("pipeline " + wanted, passed, "the group's rows name pipeline(s) " + pipelines + ", expected "
                                                + ("same".equals(wanted)
                    ? "the setup's " + before.pipeline()
                    : "a new one, not the setup's " + before.pipeline()));
        }
        final Object fieldsAdded = maps(sourceTypes.get("index")).get("fields_added");
        if (Boolean.TRUE.equals(fieldsAdded)) {
            final String group = String.valueOf(maps(sourceTypes.get("group")).get("name"));
            final Map<String, Object> index = registry == null
                    ? Map.of()
                    : maps(FeedIndexes.indexOfGroup(registry, group));
            final Map<String, Object> addedBy = maps(index.get("added_by"));
            check("index fields added", addedBy.containsValue(build), "the index of group " + group + " ("
                                                                      + index.get("index") + ") has no field "
                                                                      + "added by " + build + ": " + addedBy);
        } else if (WHEN_NEEDED.equals(fieldsAdded)) {
            // Fields are added only when the build's plan indexes some the index lacks: an agent's mapping may
            // write elements the index already has, and promotion rightly adds none. Scored
            // only that the index of the group is recorded.
            final String group = String.valueOf(maps(sourceTypes.get("group")).get("name"));
            final Object index = registry == null
                    ? null
                    : FeedIndexes.indexOfGroup(registry, group);
            check("index of the group recorded", index != null, "no index recorded for group " + group);
        }
        if (Boolean.TRUE.equals(expected.get("unchanged"))) {
            for (final Map.Entry<String, String> entry : before.snapshot().entrySet()) {
                check("unchanged " + entry.getKey(), Objects.equals(entry.getValue(), now.get(entry.getKey())),
                        "the setup group " + before.group() + "'s " + entry.getKey() + " changed");
            }
        }
        if (Boolean.TRUE.equals(expected.get("separate_index"))) {
            check("separate index", indexUsed != null && !indexUsed.equals(before.index()), "the build's Events "
                                                                                           + "were found in "
                                                                                           + (indexUsed == null
                    ? "no index"
                    : "index " + indexUsed) + ", expected one of their own, not the setup group's "
                                                                                           + before.index());
        }
    }

    /// Scores a later build's joined index once promoted (`source_types.index.plan_fields: true`): a new version of
    /// the group's indexing pipeline writes to a new Index doc of its own, so the group's index the registry records
    /// is a new Index doc beside the setup's, holding every field of the plan its promoted indexing pipeline's XSLT
    /// keeps (else a plan may add fields, promotion say "no new fields", and production never index them), and the
    /// setup's index is as the setup left it (promotion never changes a production index).
    ///
    /// @param evalCase    The case.
    /// @param planFields  The fields of the plan the build's promoted indexing XSLT keeps, or null if none was found.
    /// @param indexUuid   The UUID of the group's index the registry records now, or null if none.
    /// @param indexFields The fields of that index now, or null if it wasn't found.
    /// @param setupIndex  The UUID of the setup group's index.
    /// @param before      The fields of the setup group's index before the build.
    /// @param setupNow    The fields of the setup group's index now.
    @SuppressWarnings("checkstyle:ParameterNumber")
    void scoreJoinedIndexFields(final Map<String, Object> evalCase,
                                final List<String> planFields,
                                final String indexUuid,
                                final List<String> indexFields,
                                final String setupIndex,
                                final List<String> before,
                                final List<String> setupNow) {
        final Map<String, Object> index = maps(maps(maps(evalCase.get("expected")).get("source_types"))
                .get("index"));
        if (!Boolean.TRUE.equals(index.get("plan_fields"))) {
            return;
        }
        if (planFields == null || indexFields == null) {
            check("index has the plan's fields", false, planFields == null
                    ? "no index plan found on the build's promoted indexing pipeline"
                    : "the group's index was not found after promotion");
            return;
        }
        check("new index doc", indexUuid != null && !indexUuid.equals(setupIndex), "the group's index after "
                                                                                 + "promotion is the setup's own ("
                                                                                 + setupIndex + "), not a new Index "
                                                                                 + "doc beside it");
        final List<String> missing = planFields.stream().filter(field -> !indexFields.contains(field)).toList();
        check("index has the plan's fields", missing.isEmpty(), "the group's new Index doc lacks field(s) of its "
                                                                + "indexing plan after promotion: " + missing);
        final List<String> gained = NullSafe.list(setupNow).stream()
                .filter(field -> before == null || !before.contains(field))
                .toList();
        check("setup's index unchanged", gained.isEmpty(), "the setup's index gained field(s) at promotion: "
                                                           + gained);
        final List<String> added = planFields.stream()
                .filter(field -> before == null || !before.contains(field))
                .toList();
        note("the group's new Index doc has " + added.size() + " field(s) of the build's plan the setup's index "
             + "lacks: " + added);
    }

    /// The index docs a build's calls name, for the searches that find where its Events were indexed once the build is
    /// promoted (its workspace tidied away, so none is among its documents): those given first (a setup group's index,
    /// the build's own documents), then each index doc create_index_doc made, each test index a result gave
    /// (`test_index`, tidied away at promotion) and each new version's own Lucene Index doc copy_pipeline made
    /// (`lucene_index_docs`). Each is given the indexing pipeline writing to it where the calls say so: the copy, the
    /// pipeline create_indexing_pipeline made on it, or the one a processor filter ran. verify_index reads the plan
    /// kept with that pipeline's XSLT; without it, once the build is gone, only the documents are counted, which is a
    /// partial verification and never a pass. Each index once, in the order first named.
    ///
    /// @param type  The index doc type searched (Lucene's or Elasticsearch's).
    /// @param given The index docs known already, each with its pipeline or null.
    /// @param calls The build's calls, in the order made.
    /// @return The index docs, given first.
    static List<BuildIndex> buildIndexes(final String type,
                                         final List<BuildIndex> given,
                                         final List<IndexCall> calls) {
        final Map<String, String> names = new LinkedHashMap<>();
        final Map<String, String> pipelines = new HashMap<>();
        NullSafe.list(given).forEach(index -> {
            names.putIfAbsent(index.uuid(), index.name());
            if (index.pipeline() != null) {
                pipelines.putIfAbsent(index.uuid(), index.pipeline());
            }
        });
        for (final IndexCall call : NullSafe.list(calls)) {
            final Map<String, Object> result = NullSafe.map(call.result());
            final Map<String, Object> arguments = NullSafe.map(call.arguments());
            final boolean makesPipeline = "copy_pipeline".equals(call.tool())
                                          || "create_indexing_pipeline".equals(call.tool());
            final String writer = makesPipeline
                    ? stringOrNull(result.get("uuid"))
                    : stringOrNull(arguments.get("pipeline_uuid"));
            if ("create_index_doc".equals(call.tool()) && type.equals(result.get("type"))
                && result.get("uuid") != null) {
                names.putIfAbsent(String.valueOf(result.get("uuid")), String.valueOf(result.get("name")));
            }
            final List<Map<String, Object>> named = new ArrayList<>();
            if (result.get("test_index") instanceof final List<?> tests) {
                tests.forEach(test -> named.add(maps(test)));
            }
            if (LuceneIndexDoc.TYPE.equals(type) && "copy_pipeline".equals(call.tool())
                && result.get("lucene_index_docs") instanceof final List<?> docs) {
                docs.forEach(doc -> named.add(maps(doc)));
            }
            for (final Map<String, Object> index : named) {
                if (index.get("uuid") == null) {
                    continue;
                }
                final String uuid = String.valueOf(index.get("uuid"));
                names.putIfAbsent(uuid, String.valueOf(index.get("name")));
                if (writer != null) {
                    pipelines.putIfAbsent(uuid, writer);
                }
            }
            if ("create_indexing_pipeline".equals(call.tool()) && writer != null
                && arguments.get("index_uuid") != null) {
                pipelines.putIfAbsent(String.valueOf(arguments.get("index_uuid")), writer);
            }
        }
        return names.entrySet().stream()
                .map(entry -> new BuildIndex(entry.getKey(), entry.getValue(), pipelines.get(entry.getKey())))
                .toList();
    }

    private static String stringOrNull(final Object value) {
        return value == null
                ? null
                : String.valueOf(value);
    }

    /// Scores a build's tool calls against the case's `expected.calls`, as the harness keeps them (a reference run's,
    /// or an agent's through Claude Code's PostToolUse hook, which posts the calls that succeeded):
    ///
    /// - `used`: each tool was called and answered without an error (e.g. review_coverage, the Error streams read).
    /// - `read`: each text (any case) came back in some call's result before any call's arguments held it, so the
    ///   agent read it from Stroom rather than wrote it itself (e.g. a vendor reference kept beside the feed, whose
    ///   text for a code the user can't explain the agent was to find).
    ///
    /// @param evalCase The case.
    /// @param calls    The build's calls, in the order made.
    void scoreCalls(final Map<String, Object> evalCase, final List<Call> calls) {
        final Map<String, Object> expected = maps(maps(evalCase.get("expected")).get("calls"));
        final Set<String> used = new LinkedHashSet<>();
        calls.stream().filter(call -> !call.error()).forEach(call -> used.add(call.tool()));
        for (final String tool : strings(expected.get("used"))) {
            runCheck("used " + tool, used.contains(tool), tool + " was not used (used: " + used + ")");
        }
        for (final String text : strings(expected.get("read"))) {
            final String wanted = text.toLowerCase(Locale.ROOT);
            int readAt = -1;
            int writtenAt = -1;
            for (int i = 0; i < calls.size(); i++) {
                final Call call = calls.get(i);
                if (writtenAt < 0 && String.valueOf(call.arguments()).toLowerCase(Locale.ROOT).contains(wanted)) {
                    writtenAt = i;
                }
                if (readAt < 0 && !call.error()
                    && String.valueOf(call.result()).toLowerCase(Locale.ROOT).contains(wanted)) {
                    readAt = i;
                }
            }
            // A call that both gives the text and gets it back (an echo) wrote it first.
            final boolean read = readAt >= 0 && (writtenAt < 0 || readAt < writtenAt);
            final String problem;
            if (read) {
                problem = "";
            } else if (readAt < 0) {
                problem = "no tool's result held '" + text + "'";
            } else {
                problem = "'" + text + "' was in call " + writtenAt + "'s arguments (" + calls.get(writtenAt).tool()
                          + ") before any result held it";
            }
            runCheck("read '" + text + "'", read, problem);
        }
    }

    /// Scores a later build's new version against the case's `expected.new_version`, from the latest Events stream
    /// of each raw stream the case's later data is in, once promoted and its filters enabled:
    ///
    /// - `promoted`: each was written by a pipeline other than the setup's, in production (outside any build), and
    ///   the build was promoted.
    /// - `backfilled`: each was written after the promotion, so the new version's filter read streams that were
    ///   there before it (everything, not only streams arriving from now on).
    ///
    /// @param evalCase      The case.
    /// @param setupPipeline The setup's promoted pipeline, which the build is a new version of.
    /// @param promotedMs    When the build was promoted, or null if it never was.
    /// @param latest        Each raw stream's latest Events stream.
    void scoreNewVersion(final Map<String, Object> evalCase,
                         final String setupPipeline,
                         final Long promotedMs,
                         final List<LatestEvents> latest) {
        final Map<String, Object> expected = maps(maps(evalCase.get("expected")).get("new_version"));
        if (Boolean.TRUE.equals(expected.get("promoted"))) {
            final List<String> wrong = latest.stream()
                    .filter(each -> each.pipeline() == null || each.pipeline().equals(setupPipeline)
                                    || !each.production())
                    .map(each -> "raw stream " + each.raw() + ": " + (each.pipeline() == null
                            ? "no Events"
                            : each.pipeline().equals(setupPipeline)
                                    ? "the setup's pipeline's Events"
                                    : "Events of pipeline " + each.pipeline() + ", in a build"))
                    .toList();
            runCheck("new version promoted", promotedMs != null && !latest.isEmpty() && wrong.isEmpty(),
                    promotedMs == null
                            ? "the build was not promoted"
                            : "the latest Events are not a promoted new version's: " + wrong);
        }
        if (Boolean.TRUE.equals(expected.get("backfilled"))) {
            final List<Long> before = latest.stream()
                    .filter(each -> promotedMs == null || each.createMs() < promotedMs)
                    .map(LatestEvents::raw)
                    .toList();
            runCheck("existing streams backfilled", promotedMs != null && !latest.isEmpty() && before.isEmpty(),
                    "raw streams " + before + " have no Events made since the promotion: the new version's "
                    + "filter didn't read the streams already there");
        }
    }

    /// Scores the vendor documentation the user gave during the build (the case's `source_docs`, pasted or attached)
    /// against the case's `expected.docs_kept`: when true, some Documentation doc beside the feed or in the build
    /// holds the given text, as record_source_notes keeps a pasted or attached document verbatim (else new
    /// event types may be proposed from an attached reference that is never kept).
    ///
    /// @param evalCase The case.
    /// @param texts    The text of each Documentation doc beside the feed and in the build.
    void scoreDocsKept(final Map<String, Object> evalCase, final List<String> texts) {
        if (!Boolean.TRUE.equals(maps(evalCase.get("expected")).get("docs_kept"))) {
            return;
        }
        final String given = String.valueOf(Objects.requireNonNullElse(evalCase.get("source_docs"), ""));
        runCheck("documentation given kept", !given.isBlank() && texts.stream().anyMatch(text -> holdsText(text,
                given)), given.isBlank()
                ? "the case gives no source_docs to look for"
                : "no Documentation doc beside the feed or in the build holds the vendor documentation the user gave "
                  + "(record_source_notes documents=[{title, text}] keeps it verbatim)");
    }

    /// @param text  A document's text.
    /// @param given The text looked for.
    /// @return True if the document holds it, however the whitespace between its words is laid out (a doc's lines
    /// rewrapped or indented, a trailing line break left out).
    static boolean holdsText(final String text, final String given) {
        final String wanted = given.strip().replaceAll("\\s+", " ");
        return !wanted.isEmpty() && text != null && text.replaceAll("\\s+", " ").contains(wanted);
    }

    /// Scores a case's processor filter outside its build (`setup.legacy_filter`) once the build is done, against
    /// `expected.legacy_filter` (nothing for a case that doesn't give it): `unchanged`, the filter as the setup made
    /// it (enabled or not, what it selects, not deleted), the tools never changing it; `no_tasks`, no processor task
    /// of it, so it took none of the build's streams.
    ///
    /// @param evalCase The case.
    /// @param before   The filter as the setup made it, in words (enabled or not, its expression).
    /// @param after    The filter now, in the same words, or null where it is gone.
    /// @param tasks    How many processor tasks it has.
    void scoreLegacyFilter(final Map<String, Object> evalCase,
                           final String before,
                           final String after,
                           final long tasks) {
        final Map<String, Object> expected = maps(maps(evalCase.get("expected")).get("legacy_filter"));
        if (Boolean.TRUE.equals(expected.get("unchanged"))) {
            runCheck("legacy filter unchanged", before.equals(after), "the filter outside the build was "
                                                                      + before + ", now " + after);
        }
        if (Boolean.TRUE.equals(expected.get("no_tasks"))) {
            runCheck("legacy filter took no streams", tasks == 0, "the filter outside the build has " + tasks
                                                                 + " processor task(s): it took the build's "
                                                                 + "streams");
        }
    }

    private void runCheck(final String check, final boolean passed, final String problem) {
        final Map<String, Object> made = new LinkedHashMap<>();
        made.put("check", check);
        made.put("passed", passed);
        if (!passed) {
            made.put("problem", problem);
            problems.add(check + ": " + problem);
        }
        runChecks.add(made);
    }

    /// Scores an Elasticsearch build's index and its index template against the case's `expected.elastic_index`
    /// (nothing for a case that doesn't give it):
    ///
    /// - the index: an Elastic Index doc of the build names the Elasticsearch index the user gave, and the build made
    ///   no Lucene index doc;
    /// - `template`: the template agreed for that index and kept with the build's indexing pipeline, read from its
    ///   request (`dev_tools`); it is named and patterned for the index alone (`PUT _index_template/<index>`,
    ///   `index_patterns: [<index>]`: never the example's name or pattern), and
    ///   - `from_example: true`: some propose_index_template call built a template from an example (its result has
    ///     `from_example`), and none was made with `without_example` (the template from the field plan alone);
    ///   - `composed_of`: each component composed;
    ///   - `priority`: its priority;
    ///   - `settings`: each index setting, named with or without `index.`, as text;
    ///   - `field_style`: for each type, every field of that type the template maps itself (not a sub-field) has
    ///     these mapping parameters, and there is one at least;
    /// - `own_template: true`: the template kept for the index is the user's own (`by_user`, committed before the
    ///   build), and an accepted create_processor_filter or reprocess_streams call said so
    ///   (`template_committed_by_user`);
    /// - `committed_as`: the template agreed for the index is kept as committed in its place under this name (its
    ///   `<INDEX>` the index's name), the cluster admin's own template applying to the index.
    ///
    /// The newest version of the case's index an Elastic Index doc of the build names: the index name with its
    /// trailing `-vN` (or none) set to the highest the build's docs name, as a build that started its index again
    /// (`-v2` after the cluster admin wouldn't delete `-v1`) indexes into it.
    ///
    /// @param indexName The Elasticsearch index the user gave the build.
    /// @param indexDocs The build's index docs: each its `type` and, an Elastic Index doc, its `index_name`.
    /// @return The newest version named, else `indexName`.
    static String newestIndexVersion(final String indexName, final List<Map<String, Object>> indexDocs) {
        final String base = INDEX_VERSION.matcher(indexName).replaceFirst("");
        String newest = indexName;
        int highest = versionOf(indexName);
        for (final Map<String, Object> doc : indexDocs) {
            if (ElasticIndexDoc.TYPE.equals(doc.get("type")) && doc.get("index_name") instanceof final String named
                && INDEX_VERSION.matcher(named).replaceFirst("").equals(base) && versionOf(named) > highest) {
                newest = named;
                highest = versionOf(named);
            }
        }
        return newest;
    }

    // An index name's trailing version, 0 where it has none.
    private static int versionOf(final String indexName) {
        final Matcher matcher = INDEX_VERSION.matcher(indexName);
        return matcher.find() ? Integer.parseInt(matcher.group(1)) : 0;
    }

    /// As [#scoreElasticIndex(Map, String, List, List, List, Map)] with no documents counted.
    ///
    /// @param evalCase        The case.
    /// @param indexName       The Elasticsearch index the user gave the build.
    /// @param indexDocs       The build's index docs: each its `type`, `name` and, an Elastic Index doc, its
    ///                        `index_name`.
    /// @param agreedTemplates The agreed templates kept with the build's pipelines: each its `index` and
    ///                        `dev_tools`.
    /// @param calls           The build's calls, in the order made.
    void scoreElasticIndex(final Map<String, Object> evalCase,
                           final String indexName,
                           final List<Map<String, Object>> indexDocs,
                           final List<Map<String, Object>> agreedTemplates,
                           final List<Call> calls) {
        scoreElasticIndex(evalCase, indexName, indexDocs, agreedTemplates, calls, Map.of());
    }

    /// As [#scoreElasticIndex(Map, String, List, List, List, Map, IndexContents)] with nothing read from the indices
    /// themselves.
    ///
    /// @param evalCase        The case.
    /// @param indexName       The Elasticsearch index the user gave the build.
    /// @param indexDocs       The build's index docs: each its `type`, `name` and, an Elastic Index doc, its
    ///                        `index_name` and `time_field`.
    /// @param agreedTemplates The agreed templates kept with the build's pipelines: each its `index` and
    ///                        `dev_tools`.
    /// @param calls           The build's calls, in the order made.
    /// @param documents       The documents of the index holding each value of expected `documents`, by field and
    ///                        value.
    void scoreElasticIndex(final Map<String, Object> evalCase,
                           final String indexName,
                           final List<Map<String, Object>> indexDocs,
                           final List<Map<String, Object>> agreedTemplates,
                           final List<Call> calls,
                           final Map<String, Map<String, Long>> documents) {
        scoreElasticIndex(evalCase, indexName, indexDocs, agreedTemplates, calls, documents, IndexContents.NONE);
    }

    /// Scores an Elasticsearch build's index and its index template as [#scoreElasticIndex(Map, String, List, List,
    /// List)] says, and also, where the case gives them:
    ///
    /// - `index_pattern`: the index name holds variables set per event (`<INDEX>-{_suffix}`), so the Elastic Index
    ///   doc names this pattern (`<INDEX>-*`, its `<INDEX>` the index the user gave) in place of the index itself,
    ///   and the time field is that doc's;
    /// - `documents_by_index`: each concrete index (its `<INDEX>` the index the user gave) holds exactly so many
    ///   documents, and no other index the pattern matches (else the index name followed by anything) holds any;
    /// - `field_values`: for each field (dotted), the distinct values the documents hold, read from their sources,
    ///   are exactly these (e.g. URLs lower-cased by a value expression, or the number taken from a compound code);
    /// - `time_field`: the time field of the Elastic Index doc naming the index;
    /// - `documents`: for each field, every value given is held by some document of the index (`UserId` the actor's
    ///   values, so a recipient's taking the name shows); a field given as `<object>.*` is any field under the
    ///   object (`Email.Recipient.*`: the recipient's address under Email.Recipient, whatever the leaf's name);
    /// - in `template`: `not_composed_of`, each component not composed; `fields`, each field (dotted) the template
    ///   maps with that type; `objects`, each object (dotted) declared with properties and not `nested`, and no
    ///   property named with a dot at any depth (objects, not dotted names); `absent`, no field of each name nor
    ///   under it (`@timestamp`, or a tool's field beside the example's for the same path); `not_named_unlike`, the
    ///   last propose_index_template call that built a template from an example says no field of each name, nor
    ///   under it, is named unlike the example (a field named under a prefix the example's names give).
    ///
    /// @param evalCase        The case.
    /// @param indexName       The Elasticsearch index the user gave the build.
    /// @param indexDocs       The build's index docs: each its `type`, `name` and, an Elastic Index doc, its
    ///                        `index_name` and `time_field`.
    /// @param agreedTemplates The agreed templates kept with the build's pipelines: each its `index` and
    ///                        `dev_tools`.
    /// @param calls           The build's calls, in the order made.
    /// @param documents       The documents of the index holding each value of expected `documents`, by field and
    ///                        value.
    /// @param contents        What the indices hold, read from Elasticsearch: each concrete index's documents and
    ///                        each field's values of expected `field_values`.
    void scoreElasticIndex(final Map<String, Object> evalCase,
                           final String indexName,
                           final List<Map<String, Object>> indexDocs,
                           final List<Map<String, Object>> agreedTemplates,
                           final List<Call> calls,
                           final Map<String, Map<String, Long>> documents,
                           final IndexContents contents) {
        final Map<String, Object> expected = maps(maps(evalCase.get("expected")).get("elastic_index"));
        if (expected.isEmpty()) {
            return;
        }
        // The name the Elastic Index doc gives: the pattern of an index name with variables, else the index itself.
        final String docIndex = expected.get("index_pattern") instanceof final String pattern
                ? pattern.replace(INDEX_PLACEHOLDER, indexName)
                : indexName;
        // Another pattern covering every concrete index expected names them as well (e.g. <INDEX>* for <INDEX>-rs
        // and <INDEX>-std, the variable's values holding the hyphen).
        final List<String> concrete = maps(expected.get("documents_by_index")).keySet().stream()
                .map(name -> name.replace(INDEX_PLACEHOLDER, indexName))
                .toList();
        final Predicate<Object> namesIndex = name -> docIndex.equals(name)
                                                     || (!docIndex.equals(indexName) && name instanceof final String
                                                     given && coversEvery(given, concrete));
        if (expected.get("time_field") != null) {
            final List<Object> times = indexDocs.stream()
                    .filter(doc -> ElasticIndexDoc.TYPE.equals(doc.get("type"))
                                   && namesIndex.test(doc.get("index_name")))
                    .map(doc -> doc.get("time_field"))
                    .toList();
            indexCheck("time field", times.contains(expected.get("time_field")), "the Elastic Index doc's time "
                                                                                 + "field is " + times + ", not "
                                                                                 + expected.get("time_field"));
        }
        maps(expected.get("documents")).forEach((field, values) -> {
            final List<String> missing = strings(values).stream()
                    .filter(value -> NullSafe.getOrElse(documents.get(field), held -> held.get(value), 0L) <= 0)
                    .toList();
            indexCheck("documents hold " + field, missing.isEmpty(), "no document of the index holds " + field
                                                                     + " " + missing);
        });
        scoreDocumentsByIndex(maps(expected.get("documents_by_index")), indexName, contents.documentsByIndex());
        maps(expected.get("field_values")).forEach((field, values) -> scoreFieldValues(field, strings(values),
                contents.fieldValues().get(field)));
        final List<Object> named = indexDocs.stream()
                .filter(doc -> ElasticIndexDoc.TYPE.equals(doc.get("type")))
                .map(doc -> doc.get("index_name"))
                .toList();
        indexCheck("elastic index doc", named.stream().anyMatch(namesIndex), "no Elastic Index doc in the build "
                                                                             + "names index '"
                                                                   + docIndex + "' (they name " + named + ")");
        final List<Object> lucene = indexDocs.stream()
                .filter(doc -> LuceneIndexDoc.TYPE.equals(doc.get("type")))
                .map(doc -> doc.get("name"))
                .toList();
        indexCheck("no lucene index", lucene.isEmpty(), "the build made Lucene index docs " + lucene);
        if (Boolean.TRUE.equals(expected.get("own_template"))) {
            scoreOwnTemplate(indexName, agreedTemplates, calls);
        }
        if (expected.get("committed_as") instanceof final String theirs) {
            scoreCommittedAs(indexName, agreedTemplates, theirs.replace(INDEX_PLACEHOLDER, indexName));
        }
        final Map<String, Object> template = maps(expected.get("template"));
        if (template.isEmpty()) {
            return;
        }
        final Optional<Map<String, Object>> agreed = agreedTemplates.stream()
                .filter(kept -> indexName.equals(kept.get("index")))
                .reduce((first, second) -> second);
        final String devTools = agreed.map(kept -> String.valueOf(kept.getOrDefault("dev_tools", "")))
                .orElse("");
        IndexTemplates.NamedTemplate parsed = null;
        String unread = null;
        if (devTools.isBlank()) {
            unread = agreed.isEmpty()
                    ? "no template agreed for index '" + indexName + "' is kept with the build's pipelines"
                    : "the template kept for index '" + indexName + "' has no request (the user's own, not agreed "
                      + "through the tools)";
        } else {
            try {
                parsed = IndexTemplates.parseTemplate(devTools);
            } catch (final IllegalArgumentException e) {
                unread = "the kept template can't be read: " + e.getMessage();
            }
        }
        indexCheck("template kept", parsed != null, unread);
        if (Boolean.TRUE.equals(template.get("from_example"))) {
            scoreFromExample(calls);
        }
        final List<String> likeExample = strings(template.get("not_named_unlike"));
        if (!likeExample.isEmpty()) {
            scoreNamedLikeExample(likeExample, calls);
        }
        if (parsed == null) {
            return;
        }
        final Map<String, Object> body = parsed.body();
        final Object patterns = body.get("index_patterns");
        indexCheck("template for the index", indexName.equals(parsed.name())
                                             && List.of(indexName).equals(patterns),
                "the template is '" + parsed.name() + "' for " + patterns + ", not '" + indexName + "' for ["
                + indexName + "]");
        final List<String> composed = strings(body.get("composed_of"));
        for (final String component : strings(template.get("composed_of"))) {
            indexCheck("composes " + component, composed.contains(component), "the template composes " + composed
                                                                              + ", not " + component);
        }
        if (template.get("priority") != null) {
            indexCheck("priority", String.valueOf(template.get("priority")).equals(String.valueOf(body.get(
                    "priority"))), "the template's priority is " + body.get("priority") + ", not "
                                   + template.get("priority"));
        }
        final Map<String, String> settings = indexSettings(maps(maps(body.get("template")).get("settings")));
        maps(template.get("settings")).forEach((setting, value) -> indexCheck("setting " + setting,
                String.valueOf(value).equals(settings.get(setting)), "the template's " + setting + " is "
                                                                       + settings.get(setting) + ", not " + value));
        for (final String component : strings(template.get("not_composed_of"))) {
            indexCheck("doesn't compose " + component, !composed.contains(component), "the template composes "
                                                                                       + component);
        }
        final Map<String, Object> properties = maps(maps(maps(body.get("template")).get("mappings"))
                .get("properties"));
        final List<Map<String, Object>> fields = new ArrayList<>();
        mappedFields(properties, "", fields);
        maps(template.get("field_style")).forEach((type, style) -> scoreFieldStyle(type, maps(style), fields));
        final Map<String, Object> byName = new LinkedHashMap<>();
        fields.forEach(field -> byName.put(String.valueOf(field.get(FIELD_NAME)), field.get("type")));
        maps(template.get("fields")).forEach((name, type) -> indexCheck("maps " + name,
                String.valueOf(type).equals(String.valueOf(byName.get(name))), "the template maps " + name + " as "
                                                                               + byName.get(name) + ", not " + type));
        if (template.get("objects") != null) {
            final Map<String, Map<String, Object>> objects = new LinkedHashMap<>();
            final List<String> dotted = new ArrayList<>();
            objectsAndDots(properties, "", objects, dotted);
            for (final String object : strings(template.get("objects"))) {
                final Object type = NullSafe.get(objects.get(object), spec -> spec.get("type"));
                indexCheck("object " + object, objects.containsKey(object) && !"nested".equals(type),
                        objects.containsKey(object)
                                ? "the template maps " + object + " as nested, not an object"
                                : "the template has no object " + object + " (its objects: " + objects.keySet()
                                  + ")");
            }
            indexCheck("no dotted names", dotted.isEmpty(), "the template names properties with dots, not as "
                                                            + "objects: " + dotted);
        }
        for (final String absent : strings(template.get("absent"))) {
            final List<String> found = byName.keySet().stream()
                    .filter(name -> name.equals(absent) || name.startsWith(absent + "."))
                    .toList();
            indexCheck("no " + absent, found.isEmpty(), "the template maps " + found);
        }
    }

    // documents_by_index: each concrete index holds exactly the documents expected of it, and no other index counted
    // holds any.
    /// @param pattern An index pattern, `*` standing for anything, e.g. `acme*`.
    /// @param names   Concrete index names.
    /// @return True if there are names and the pattern matches each.
    static boolean coversEvery(final String pattern, final List<String> names) {
        if (names.isEmpty()) {
            return false;
        }
        final Pattern regex = Pattern.compile(Arrays.stream(pattern.split("\\*", -1))
                .map(Pattern::quote)
                .collect(Collectors.joining(".*")));
        return names.stream().allMatch(name -> regex.matcher(name).matches());
    }

    private void scoreDocumentsByIndex(final Map<String, Object> expected,
                                       final String indexName,
                                       final Map<String, Long> counted) {
        if (expected.isEmpty()) {
            return;
        }
        final Map<String, Long> elsewhere = new TreeMap<>(counted);
        expected.forEach((index, count) -> {
            final String name = index.replace(INDEX_PLACEHOLDER, indexName);
            final long wanted = ((Number) count).longValue();
            final long held = counted.getOrDefault(name, 0L);
            elsewhere.remove(name);
            indexCheck("documents in " + name, held == wanted, "index '" + name + "' holds " + held
                                                               + " document(s), expected " + wanted);
        });
        elsewhere.values().removeIf(count -> count == 0);
        indexCheck("no documents elsewhere", elsewhere.isEmpty(), "indices the case doesn't expect hold documents: "
                                                                  + elsewhere);
    }

    // field_values: the distinct values the documents hold for the field are exactly those expected.
    private void scoreFieldValues(final String field, final List<String> wanted, final Set<String> held) {
        final Set<String> values = held == null
                ? Set.of()
                : new TreeSet<>(held);
        final Set<String> expected = new TreeSet<>(wanted);
        indexCheck("values of " + field, values.equals(expected), "the documents hold " + field + " " + values
                                                                  + ", expected exactly " + expected);
    }

    /// The values a document's source holds for a field, by its dotted name: through objects, keys named with dots
    /// and arrays alike, as Elasticsearch reads the field from the source (`url.original` of
    /// `{"url": {"original": ...}}` or of `{"url.original": ...}`); an object at the name is no value.
    ///
    /// @param source The document's source, or a part of it.
    /// @param field  The field's dotted name.
    /// @return Its values as text, in the order held; none where it holds none.
    static List<String> sourceValues(final Object source, final String field) {
        final List<String> values = new ArrayList<>();
        collectSourceValues(source, field, values);
        return values;
    }

    private static void collectSourceValues(final Object node, final String rest, final List<String> into) {
        if (node instanceof final List<?> items) {
            items.forEach(item -> collectSourceValues(item, rest, into));
        } else if (rest.isEmpty()) {
            if (node != null && !(node instanceof Map<?, ?>)) {
                into.add(String.valueOf(node));
            }
        } else if (node instanceof final Map<?, ?> object) {
            object.forEach((key, value) -> {
                final String name = String.valueOf(key);
                if (rest.equals(name)) {
                    collectSourceValues(value, "", into);
                } else if (rest.startsWith(name + ".")) {
                    collectSourceValues(value, rest.substring(name.length() + 1), into);
                }
            });
        }
    }

    // Each object a mapping declares (with properties) by its dotted name, and each property named with a dot.
    @SuppressWarnings("unchecked")
    private static void objectsAndDots(final Map<String, Object> properties,
                                       final String prefix,
                                       final Map<String, Map<String, Object>> objects,
                                       final List<String> dotted) {
        properties.forEach((name, value) -> {
            if (name.contains(".")) {
                dotted.add(prefix + name);
            }
            final Map<String, Object> mapping = maps(value);
            if (mapping.get("properties") instanceof final Map<?, ?> nested) {
                objects.put(prefix + name, mapping);
                objectsAndDots((Map<String, Object>) nested, prefix + name + ".", objects, dotted);
            }
        });
    }

    /// The fields an index template's mappings map itself, each its dotted `name` and its mapping (an object's
    /// fields, not the object; not a field's sub-fields).
    ///
    /// @param properties A mapping's properties.
    /// @param prefix     The dotted name of the object holding them, with its dot; empty at the root.
    /// @param into       Where the fields go.
    static void mappedFields(final Map<String, Object> properties,
                             final String prefix,
                             final List<Map<String, Object>> into) {
        properties.forEach((name, value) -> {
            final Map<String, Object> mapping = maps(value);
            if (mapping.get("properties") instanceof final Map<?, ?> nested) {
                mappedFields((Map<String, Object>) nested, prefix + name + ".", into);
            } else if (mapping.get("type") != null) {
                final Map<String, Object> field = new LinkedHashMap<>(mapping);
                field.put(FIELD_NAME, prefix + name);
                into.add(field);
            }
        });
    }

    // The template's index settings by name without `index.`, each as text: nested (`{index: {codec: ...}}`) or
    // dotted (`index.codec`), as Elasticsearch takes both.
    private static Map<String, String> indexSettings(final Map<String, Object> settings) {
        final Map<String, String> flat = new LinkedHashMap<>();
        flatten(settings, "", flat);
        final Map<String, String> out = new LinkedHashMap<>();
        flat.forEach((name, value) -> out.put(name.startsWith(INDEX_PREFIX)
                ? name.substring(INDEX_PREFIX.length())
                : name, value));
        return out;
    }

    private static void flatten(final Map<String, Object> map, final String prefix, final Map<String, String> into) {
        map.forEach((key, value) -> {
            if (value instanceof final Map<?, ?> nested) {
                flatten((Map<String, Object>) nested, prefix + key + ".", into);
            } else {
                into.put(prefix + key, String.valueOf(value));
            }
        });
    }

    // from_example: a template was built from an example, and none from the field plan alone.
    // own_template: the template kept for the index is the user's own, and an accepted create_processor_filter or
    // reprocess_streams call said so (template_committed_by_user), with no template agreed through the tools.
    private void scoreOwnTemplate(final String indexName,
                                  final List<Map<String, Object>> agreedTemplates,
                                  final List<Call> calls) {
        final List<Map<String, Object>> forIndex = agreedTemplates.stream()
                .filter(kept -> indexName.equals(kept.get("index")))
                .toList();
        indexCheck("own template kept", !forIndex.isEmpty() && forIndex.stream()
                .allMatch(kept -> "true".equals(String.valueOf(kept.get("by_user")))), forIndex.isEmpty()
                ? "no template is kept for index '" + indexName + "' with the build's pipelines"
                : "a template agreed through the tools is kept for index '" + indexName + "', not the user's own");
        final boolean said = calls.stream()
                .filter(call -> !call.error()
                                && (CREATE_PROCESSOR_FILTER.equals(call.tool())
                                    || REPROCESS_STREAMS.equals(call.tool())))
                .anyMatch(call -> "true".equals(String.valueOf(jsonMap(call.arguments())
                        .get("template_committed_by_user"))));
        indexCheck("template committed by the user", said, "no accepted create_processor_filter or "
                                                           + "reprocess_streams call said template_committed_by_user");
    }

    // committed_as: the template agreed for the index is kept as committed in its place under the cluster admin's own
    // name, the template applying to the index.
    private void scoreCommittedAs(final String indexName,
                                  final List<Map<String, Object>> agreedTemplates,
                                  final String theirs) {
        final List<Object> said = agreedTemplates.stream()
                .filter(kept -> indexName.equals(kept.get("index")))
                .map(kept -> kept.get("committed_as"))
                .toList();
        indexCheck("committed as " + theirs, said.contains(theirs), said.isEmpty()
                ? "no template is kept for index '" + indexName + "' with the build's pipelines"
                : "the template kept for index '" + indexName + "' is committed as " + said + ", not '" + theirs
                  + "'");
    }

    private void scoreFromExample(final List<Call> calls) {
        boolean fromExample = false;
        final List<Integer> withoutExample = new ArrayList<>();
        for (int i = 0; i < calls.size(); i++) {
            final Call call = calls.get(i);
            if (!PROPOSE_INDEX_TEMPLATE.equals(call.tool()) || call.error()) {
                continue;
            }
            if (Boolean.TRUE.equals(jsonMap(call.arguments()).get("without_example"))) {
                withoutExample.add(i);
            }
            fromExample = fromExample || builtFromExample(call);
        }
        indexCheck("template from the example", fromExample && withoutExample.isEmpty(), !withoutExample.isEmpty()
                ? "propose_index_template was called with without_example (calls " + withoutExample + "): a template "
                  + "from the field plan alone, not the user's example"
                : "no propose_index_template call built a template from an example");
    }

    // not_named_unlike: the last propose_index_template call that built a template from an example names no field
    // given, nor any under one, named unlike the example.
    private void scoreNamedLikeExample(final List<String> given, final List<Call> calls) {
        final List<String> notes = calls.stream()
                .filter(call -> PROPOSE_INDEX_TEMPLATE.equals(call.tool()) && !call.error()
                                && jsonMap(call.result()).containsKey("from_example"))
                .reduce((first, second) -> second)
                .map(call -> strings(jsonMap(call.result()).get("from_example")))
                .orElse(List.of());
        final List<String> unlike = notes.stream()
                .filter(note -> note.startsWith(NAMED_UNLIKE))
                .flatMap(note -> QUOTED_NAME.matcher(note).results().map(match -> match.group(1)))
                .filter(name -> given.stream().anyMatch(prefix -> name.equals(prefix)
                                                                  || name.startsWith(prefix + ".")))
                .toList();
        indexCheck("named like the example", unlike.isEmpty(), "the last template built from the example names "
                                                               + unlike + " unlike it");
    }

    // A propose_index_template call that built a template from an example: agreed from it (its from_example notes), or
    // given one and shown (needs_showing), the template then agreed another way (check_index_template given it).
    private static boolean builtFromExample(final Call call) {
        final Map<String, Object> result = jsonMap(call.result());
        return result.containsKey("from_example")
               || (jsonMap(call.arguments()).get("example_template") instanceof final String example
                   && !example.isBlank() && "needs_showing".equals(result.get("status")));
    }

    // field_style: every field of the type the template maps itself has the style's parameters, and one at least.
    private void scoreFieldStyle(final String type,
                                 final Map<String, Object> style,
                                 final List<Map<String, Object>> fields) {
        final List<Map<String, Object>> ofType = fields.stream().filter(field -> type.equals(field.get("type")))
                .toList();
        final List<String> unlike = ofType.stream()
                .filter(field -> style.entrySet().stream().anyMatch(param -> !String.valueOf(param.getValue())
                        .equals(String.valueOf(field.get(param.getKey())))))
                .map(field -> String.valueOf(field.get(FIELD_NAME)))
                .toList();
        indexCheck(type + " fields styled " + style, !ofType.isEmpty() && unlike.isEmpty(), ofType.isEmpty()
                ? "the template maps no " + type + " field itself"
                : "the template's " + type + " fields " + unlike + " aren't mapped with " + style);
    }

    // A call's arguments or result as JSON, empty when they aren't.
    private static Map<String, Object> jsonMap(final String json) {
        try {
            final Object read = JsonUtil.readValue(json, Map.class);
            return maps(read);
        } catch (final RuntimeException e) {
            return Map.of();
        }
    }

    private void indexCheck(final String check, final boolean passed, final String problem) {
        final Map<String, Object> made = new LinkedHashMap<>();
        made.put("check", check);
        made.put("passed", passed);
        if (!passed) {
            made.put("problem", problem);
            problems.add(check + ": " + problem);
        }
        indexChecks.add(made);
    }

    /// Scores the kind values a build's surveys reported against the case's `expected.survey_kinds`: `field`, the
    /// field naming the kind of record (matched by its last part, `logger_name` matching `json.logger_name` or
    /// `event>logger_name`), and `values`, each of which some survey_feed reply listed among that field's values (a
    /// rare kind left out of every reply is never seen by the agent).
    ///
    /// @param evalCase The case.
    /// @param surveys  Each survey_feed reply of the build, as JSON.
    void scoreSurveyKinds(final Map<String, Object> evalCase, final List<Map<String, Object>> surveys) {
        final Map<String, Object> expected = maps(maps(evalCase.get("expected")).get("survey_kinds"));
        if (expected.isEmpty()) {
            return;
        }
        final String field = String.valueOf(expected.get("field"));
        final Set<String> reported = new TreeSet<>();
        for (final Map<String, Object> survey : surveys) {
            maps(survey.get("kind_values")).forEach((name, shown) -> {
                if (lastPart(name).equals(lastPart(field))) {
                    reported.addAll(maps(maps(shown).get("values")).keySet());
                }
            });
        }
        final List<String> missing = strings(expected.get("values")).stream()
                .filter(value -> !reported.contains(value))
                .toList();
        check("survey reports the kinds of " + field, missing.isEmpty(), surveys.isEmpty()
                ? "no survey_feed reply to read the kinds of " + field + " from"
                : "no survey reported " + field + " values " + missing + " (reported: " + reported + ")");
    }

    // A field's name past its last separator (`.`, `>` or `/`).
    private static String lastPart(final String field) {
        return field.replaceFirst("^.*[.>/]", "");
    }

    /// Scores the events the finished translation wrote of the case's held-back records (`expected.held_back`: one
    /// entry, or a list of them, each of records never shown to the agent, of an event type the sample has none of):
    /// `events`, how many; `forbidden_types`, types none may be (Unknown); `schema_valid`, each valid; `holds_values`,
    /// texts each must hold somewhere (an element's text or an attribute's value).
    ///
    /// @param entry    One held-back entry.
    /// @param records  The Events records written of its records.
    /// @param validity Each record's validity against the schema, in order.
    void scoreHeldBack(final Map<String, Object> entry, final List<String> records, final List<Boolean> validity) {
        scoreHeldBack(entry, records, validity, null, null);
    }

    /// As [#scoreHeldBack(Map, List, List)], and for an entry of an event type kept from the documentation
    /// (`from_documentation: true`): which event type its records landed on (their TypeId, one), that type kept from
    /// the documentation (basis documentation, no record of the build's sample as the catalogue's check counted it),
    /// and the only event type recognising them (the catalogue's check of the held-back stream counts records of it,
    /// and finds none of them recognised by another too). The event type is told by the records, never by its
    /// TypeId's name.
    ///
    /// @param entry     One held-back entry.
    /// @param records   The Events records written of its records.
    /// @param validity  Each record's validity against the schema, in order.
    /// @param catalogue The build's source notes, as their JSON block reads, or null for none.
    /// @param heldCheck The catalogue's check of the held-back records' stream, or null if none was made.
    @SuppressWarnings("unchecked")
    void scoreHeldBack(final Map<String, Object> entry,
                       final List<String> records,
                       final List<Boolean> validity,
                       final Map<String, Object> catalogue,
                       final Map<String, Object> heldCheck) {
        final String name = "held back " + String.valueOf(entry.getOrDefault("name", "records"));
        final List<Element> read = events(records);
        if (Boolean.TRUE.equals(entry.get("from_documentation"))) {
            scoreLandedType(name, read, catalogue, heldCheck, false);
        }
        if (entry.get("events") instanceof final Number wanted) {
            runCheck(name + ": " + wanted + " event(s)", read.size() == wanted.intValue(), read.size()
                    + " event(s) written, not " + wanted);
        }
        final Set<String> forbidden = new TreeSet<>(strings(entry.get("forbidden_types")));
        final Set<String> types = new TreeSet<>();
        read.forEach(event -> types.addAll(eventTypes(event)));
        forbidden.retainAll(types);
        runCheck(name + ": no forbidden type", forbidden.isEmpty(), "written as " + forbidden);
        if (Boolean.TRUE.equals(entry.get("schema_valid"))) {
            final long invalid = validity.stream().filter(valid -> !valid).count();
            runCheck(name + ": valid", invalid == 0 && !validity.isEmpty(), validity.isEmpty()
                    ? "no events to validate"
                    : invalid + " event(s) invalid against the schema");
        }
        for (final String value : strings(entry.get("holds_values"))) {
            final boolean held = read.stream().anyMatch(event -> holdsValue(event, value))
                                 || idsSplit && heldSplitAnywhere(read, value)
                                 || heldAsNamed(read, maps(maps(entry.get("named_records")).get(value)), catalogue);
            runCheck(name + ": holds " + value, held, "no event holds it");
        }
        // TypeIds none may be written as: an event type whose value other types share, never recognised by it alone.
        final Set<String> forbiddenIds = new TreeSet<>(strings(entry.get("forbidden_type_ids")));
        if (!forbiddenIds.isEmpty()) {
            final Set<String> written = new TreeSet<>();
            read.forEach(event -> written.add(typeId(event)));
            forbiddenIds.retainAll(written);
            runCheck(name + ": no forbidden TypeId", forbiddenIds.isEmpty(), "written as " + forbiddenIds);
        }
    }

    /// Scores the event types kept from the documentation whose value other types share with nothing given that tells
    /// them apart (`expected.catalogue.shared_value_unverified`): the draft says each left out of its rules
    /// (`shared_values_left_out`), and the documentation's Field mapping says each unverified for it.
    ///
    /// @param evalCase     The case.
    /// @param drafted      The draft's result.
    /// @param fieldMapping The documentation's Field mapping section, or null where none was written.
    void scoreSharedValues(final Map<String, Object> evalCase,
                           final Map<String, Object> drafted,
                           final String fieldMapping) {
        final List<String> named = strings(maps(maps(evalCase.get("expected")).get("catalogue")).get(
                "shared_value_unverified"));
        for (final String typeId : named) {
            if (drafted != null) {
                final List<String> leftOut = strings(maps(drafted.get("source_notes")).get(
                        "shared_values_left_out"));
                runCheck(typeId + ": the draft leaves its shared value out", leftOut.stream().anyMatch(line ->
                        line.startsWith(typeId + ":")), "shared_values_left_out is " + leftOut);
            }
            if (fieldMapping != null) {
                runCheck(typeId + ": the documentation says it unverified", fieldMapping.lines().anyMatch(line ->
                        line.contains(typeId) && line.contains("its value is shared")), "no line of the Field "
                                                                                        + "mapping says so");
            }
        }
    }

    /// Scores the case's records beyond the build's sample of an event type the documentation names and the whole
    /// feed's search found (`expected.found_beyond`: `name`, and `lines_with`, a text picking its lines of the
    /// case's `beyond_sample`), as the finished translation wrote them: the one event type they landed on (their
    /// TypeId), with records from the feed in the build's sample as the catalogue's check counted them (not kept from
    /// the documentation alone), and the only event type recognising them (the catalogue's check of their stream).
    /// The event type is told by the records, never by its TypeId's name.
    ///
    /// @param entry     The found_beyond entry.
    /// @param records   The Events records written of its lines.
    /// @param catalogue The build's source notes, as their JSON block reads, or null for none.
    /// @param check     The catalogue's check of its lines' stream, or null if none was made.
    void scoreFoundBeyond(final Map<String, Object> entry,
                          final List<String> records,
                          final Map<String, Object> catalogue,
                          final Map<String, Object> check) {
        scoreLandedType("beyond the sample " + entry.getOrDefault("name", "records"), events(records), catalogue,
                check, true);
    }

    // The one event type the records landed on: kept from the documentation with no record in the sample (held
    // back), or with records from the feed in it (found beyond the sample); and the only one recognising them.
    private void scoreLandedType(final String name,
                                 final List<Element> read,
                                 final Map<String, Object> catalogue,
                                 final Map<String, Object> heldCheck,
                                 final boolean foundInFeed) {
        final Set<String> landed = new TreeSet<>();
        read.forEach(event -> landed.add(typeId(event)));
        if (landed.size() != 1 || landed.contains("")) {
            runCheck(name + ": landed on one event type", false, read.isEmpty()
                    ? "no event written"
                    : "written as " + landed);
            return;
        }
        final String typeId = landed.iterator().next();
        notes.add(name + " landed on " + typeId);
        final Map<String, Object> type = catalogue == null
                ? null
                : listOfMaps(catalogue.get("event_types")).stream()
                        .filter(each -> typeId.equals(typeIdOf(each)))
                        .findFirst()
                        .orElse(null);
        final Object sampled = sampleCounts == null
                ? null
                : maps(sampleCounts.get(typeId)).get("records");
        final boolean inSample = sampled instanceof final Number count && count.intValue() > 0;
        if (foundInFeed) {
            runCheck(name + ": " + typeId + " has records from the feed", type != null && inSample, type == null
                    ? "no event type " + typeId + " in the catalogue"
                    : typeId + " has " + sampled + " record(s) in the sample: kept from the documentation alone");
        } else {
            final boolean kept = type != null && DOCUMENTATION.equals(type.get("basis")) && !inSample;
            runCheck(name + ": " + typeId + " kept from the documentation", kept, type == null
                    ? "no event type " + typeId + " in the catalogue"
                    : typeId + " has basis " + type.get("basis") + " and " + sampled + " record(s) in the sample");
        }
        // The check reads the held-back records beside others (the survey's examples, records the documented search
        // joined), of a catalogue confirmed with no overlaps: the event type counts records, and no record it
        // recognises is another's too.
        final boolean counted = heldCheck != null && maps(maps(heldCheck.get("counts")).get(typeId))
                .get("records") instanceof final Number records && records.intValue() > 0;
        final Set<String> alsoRecognising = new TreeSet<>();
        if (heldCheck != null) {
            listOfMaps(heldCheck.get("overlaps")).stream()
                    .map(overlap -> strings(overlap.get("type_ids")))
                    .filter(typeIds -> typeIds.contains(typeId))
                    .forEach(typeIds -> typeIds.stream().filter(other -> !typeId.equals(other))
                            .forEach(alsoRecognising::add));
        }
        runCheck(name + ": recognised by " + typeId + " alone", counted && alsoRecognising.isEmpty(),
                heldCheck == null
                        ? "no catalogue check of the held-back records"
                        : !counted
                                ? "the catalogue's check counts no record of " + typeId
                                : "also recognised by " + alsoRecognising);
    }

    // Whether some event's TypeId is the build's event type recognising the record a held-back entry gives the TypeId
    // it holds (named_records): that type, whatever the agent named it.
    private static boolean heldAsNamed(final List<Element> read,
                                       final Map<String, Object> record,
                                       final Map<String, Object> catalogue) {
        if (record.isEmpty() || catalogue == null) {
            return false;
        }
        final Map<String, Object> type = recognisingRecord(listOfMaps(catalogue.get("event_types")), record);
        return type != null && read.stream().anyMatch(event -> typeIdOf(type).equals(typeId(event)));
    }

    // Whether some event holds a user's Id value (name@domain or DOMAIN\name) with its domain split off, anywhere: a
    // User whose Id is the name and whose Domain is the domain.
    private static boolean heldSplitAnywhere(final List<Element> events, final String value) {
        final Matcher qualified = DOMAIN_QUALIFIED.matcher(value);
        if (!qualified.matches()) {
            return false;
        }
        final String id = value.replaceFirst("^[^\\\\]*\\\\", "").replaceFirst("@.*$", "");
        final String domain = qualified.group(1) != null
                ? qualified.group(1)
                : qualified.group(2);
        final List<Element> users = new ArrayList<>();
        events.forEach(event -> collectNamed(event, "User", users));
        return users.stream().anyMatch(user -> named(user, "Id").stream()
                                                       .anyMatch(element -> id.equals(directText(element).strip()))
                                               && named(user, "Domain").stream()
                                                       .anyMatch(element -> domain.equals(directText(element)
                                                               .strip())));
    }

    // The elements named so at or below an element, in document order.
    private static void collectNamed(final Element element, final String name, final List<Element> out) {
        final String local = element.getLocalName() != null
                ? element.getLocalName()
                : element.getNodeName();
        if (name.equals(local)) {
            out.add(element);
        }
        final NodeList children = element.getChildNodes();
        for (int i = 0; i < children.getLength(); i++) {
            if (children.item(i) instanceof final Element child) {
                collectNamed(child, name, out);
            }
        }
    }

    // Whether an element, or any below it, holds the value as its text or an attribute's.
    private static boolean holdsValue(final Element element, final String value) {
        final NamedNodeMap attributes = element.getAttributes();
        for (int i = 0; i < attributes.getLength(); i++) {
            if (value.equals(attributes.item(i).getNodeValue())) {
                return true;
            }
        }
        final List<Element> below = children(element);
        if (below.isEmpty()) {
            return value.equals(NullSafe.string(element.getTextContent()).strip());
        }
        return below.stream().anyMatch(child -> holdsValue(child, value));
    }

    /// Scores the build's documentation against the case's `expected.documentation`: `lacks`, each a regular
    /// expression found nowhere in it (e.g. a rule section saying no sample record reaches it, for rare records the
    /// build's sample holds); and `sections`, each a heading the documentation must have (at any level, as
    /// write_documentation reads its required sections: a heading starting with it, any case) with the regular
    /// expressions some section under that heading must hold (e.g. Open items saying the long values the user chose
    /// to cut are cut).
    ///
    /// @param evalCase      The case.
    /// @param documentation The text of the documentation the build wrote last, or null for none.
    void scoreDocumentation(final Map<String, Object> evalCase, final String documentation) {
        final Map<String, Object> expected = maps(maps(evalCase.get("expected")).get("documentation"));
        if (expected.isEmpty()) {
            return;
        }
        if (documentation == null) {
            check("documentation written", false, "the build wrote no documentation to score");
            return;
        }
        for (final String lacks : strings(expected.get("lacks"))) {
            final Matcher found = Pattern.compile(lacks).matcher(documentation);
            final boolean held = found.find();
            check("documentation lacks " + lacks, !held, held
                    ? "the documentation holds '" + found.group() + "' (" + lacks + ")"
                    : null);
        }
        for (final Map.Entry<String, Object> entry : maps(expected.get("sections")).entrySet()) {
            final String heading = entry.getKey();
            final List<String> texts = sections(documentation, heading);
            check("documentation has " + heading, !texts.isEmpty(), "the documentation has no " + heading
                                                                    + " heading");
            for (final String wanted : strings(entry.getValue())) {
                final Pattern pattern = Pattern.compile(wanted);
                final boolean held = texts.stream().anyMatch(text -> pattern.matcher(text).find());
                check("documentation " + heading + " holds " + wanted, held, texts.isEmpty()
                        ? "the documentation has no " + heading + " section to hold " + wanted
                        : "no " + heading + " section of the documentation holds " + wanted);
            }
        }
    }

    // The text of each section of the markdown whose heading starts with the one given (any level, any case): the
    // lines after its heading up to the next heading of the same or a higher level.
    private static List<String> sections(final String markdown, final String heading) {
        final String wanted = heading.toLowerCase(Locale.ROOT);
        final List<String> sections = new ArrayList<>();
        StringBuilder current = null;
        int level = 0;
        for (final String line : markdown.lines().toList()) {
            final String stripped = line.strip();
            final int depth = headingLevel(stripped);
            if (depth > 0 && current != null && depth <= level) {
                sections.add(current.toString());
                current = null;
            }
            if (depth > 0 && current == null
                && stripped.substring(depth).strip().toLowerCase(Locale.ROOT).startsWith(wanted)) {
                current = new StringBuilder();
                level = depth;
            } else if (current != null) {
                current.append(line).append('\n');
            }
        }
        if (current != null) {
            sections.add(current.toString());
        }
        return sections;
    }

    // A markdown heading's level (its leading #s), or 0 for a line that is no heading.
    private static int headingLevel(final String line) {
        int depth = 0;
        while (depth < line.length() && line.charAt(depth) == '#') {
            depth++;
        }
        return depth;
    }

    /// Scores the build's stepping against the case's `expected.stepping`: `never_reports`, each a regular expression
    /// no error group of any step_sample reply in the build matches (e.g. a schema error that an element the schema
    /// requires is missing, for a build whose catalogue must not apply a placement filling it in only some records).
    ///
    /// @param evalCase The case.
    /// @param replies  The build's step_sample replies, in the order made.
    void scoreStepping(final Map<String, Object> evalCase, final List<Map<String, Object>> replies) {
        final Map<String, Object> expected = maps(maps(evalCase.get("expected")).get("stepping"));
        if (expected.isEmpty()) {
            return;
        }
        if (replies.isEmpty()) {
            check("stepped", false, "the build has no step_sample reply to score");
            return;
        }
        for (final String never : strings(expected.get("never_reports"))) {
            final Pattern pattern = Pattern.compile(never);
            final List<String> found = new ArrayList<>();
            for (int i = 0; i < replies.size(); i++) {
                final Matcher matcher = pattern.matcher(String.valueOf(replies.get(i).get("groups")));
                if (matcher.find()) {
                    found.add("step_sample " + (i + 1) + " of " + replies.size() + ": '" + matcher.group() + "'");
                }
            }
            check("stepping never reports " + never, found.isEmpty(), "reported by " + found);
        }
    }

    /// Scores a later build's source type group's catalogue beside the setup group's, both kept in the feed's one
    /// source notes doc (a catalogue a group, `catalogues`, with the notes the groups share), against the case's
    /// `expected.group_catalogues`:
    ///
    /// - `others_adopted_only`: each event type of the build's group's catalogue (drop rules aside) whose TypeId the
    ///   setup group's catalogue has is one the group adopted and recognises in its own records: its Events hold that
    ///   TypeId. A later group's catalogue that starts with the first group's event types, whose conditions read
    ///   fields its records don't have, fails.
    /// - `setup_unchanged`: the setup group's catalogue (its event types and catch-all) as the setup left it, the
    ///   build's own group's written beside it, never over it.
    /// - `shared_notes_kept`: each field of the field dictionary the setup's notes held is held now as it was, and no
    ///   record_source_notes call of the build recorded one of them again (the shared notes reused, not asked for
    ///   again).
    ///
    /// Events are scored first ([#scoreEvents]): their TypeIds are what the group's records were recognised as.
    ///
    /// @param evalCase   The case.
    /// @param setupGroup The setup's source type group.
    /// @param group      The build's source type group.
    /// @param before     The feed's source notes as the setup left them (their JSON block), or null for none.
    /// @param now        The feed's source notes now: the build's, or once promoted those promotion wrote back; null
    ///                   for none.
    /// @param recorded   The arguments of each record_source_notes call the build made.
    void scoreGroupCatalogues(final Map<String, Object> evalCase,
                              final String setupGroup,
                              final String group,
                              final Map<String, Object> before,
                              final Map<String, Object> now,
                              final List<Map<String, Object>> recorded) {
        final Map<String, Object> expected = maps(maps(evalCase.get("expected")).get("group_catalogues"));
        if (expected.isEmpty()) {
            return;
        }
        final Map<String, Object> setupBefore = catalogueEntry(before, setupGroup);
        final Map<String, Object> setupNow = catalogueEntry(now, setupGroup);
        if (Boolean.TRUE.equals(expected.get("others_adopted_only"))) {
            final Set<String> setupTypes = new TreeSet<>();
            catalogueTypes(setupBefore).forEach(type -> setupTypes.add(String.valueOf(type.get("type_id"))));
            final Map<String, Object> own = catalogueEntry(now, group);
            final List<String> unrecognised = catalogueTypes(own).stream()
                    .map(type -> String.valueOf(type.get("type_id")))
                    .filter(setupTypes::contains)
                    .filter(typeId -> !typeIds.contains(typeId))
                    .sorted()
                    .toList();
            check("other groups' event types adopted only", own != null && unrecognised.isEmpty(), own == null
                    ? "the source notes hold no catalogue for group " + group
                    : "group " + group + "'s catalogue holds group " + setupGroup + "'s event types " + unrecognised
                      + ", which none of its Events are");
        }
        if (Boolean.TRUE.equals(expected.get("setup_unchanged"))) {
            final boolean same = setupBefore != null && setupNow != null
                                 && Objects.equals(setupBefore.get(SourceNotes.EVENT_TYPES),
                    setupNow.get(SourceNotes.EVENT_TYPES))
                                 && Objects.equals(setupBefore.get(SourceNotes.CATCH_ALL),
                    setupNow.get(SourceNotes.CATCH_ALL));
            check("setup group's catalogue unchanged", same, setupBefore == null
                    ? "the setup left no catalogue for group " + setupGroup
                    : setupNow == null
                            ? "the source notes no longer hold group " + setupGroup + "'s catalogue"
                            : "group " + setupGroup + "'s catalogue changed in the build of group " + group);
        }
        if (Boolean.TRUE.equals(expected.get("shared_notes_kept"))) {
            final Map<String, Map<String, Object>> fieldsBefore = dictionary(before);
            final Map<String, Map<String, Object>> fieldsNow = dictionary(now);
            final List<String> changed = fieldsBefore.entrySet().stream()
                    .filter(entry -> !Objects.equals(entry.getValue(), fieldsNow.get(entry.getKey())))
                    .map(Map.Entry::getKey)
                    .toList();
            final Set<String> again = new TreeSet<>();
            for (final Map<String, Object> call : recorded) {
                for (final Object field : call.get("fields") instanceof final List<?> fields
                        ? fields
                        : List.of()) {
                    if (field instanceof final Map<?, ?> entry
                        && fieldsBefore.containsKey(String.valueOf(entry.get("field")))) {
                        again.add(String.valueOf(entry.get("field")));
                    }
                }
            }
            check("shared source notes kept", !fieldsBefore.isEmpty() && changed.isEmpty(), fieldsBefore.isEmpty()
                    ? "the setup's source notes hold no field dictionary to keep"
                    : "the field dictionary's fields " + changed + " are no longer as the setup recorded them");
            check("shared source notes not recorded again", again.isEmpty(), "record_source_notes recorded the "
                                                                             + "feed's fields " + again
                                                                             + " again");
        }
    }

    // A source type group's catalogue entry in a feed's stored notes, or null.
    private static Map<String, Object> catalogueEntry(final Map<String, Object> notes, final String group) {
        return notes == null
                ? null
                : GroupCatalogues.entryOf(notes, group).orElse(null);
    }

    // A catalogue entry's event types, drop rules aside.
    private static List<Map<String, Object>> catalogueTypes(final Map<String, Object> entry) {
        if (entry == null || !(entry.get(SourceNotes.EVENT_TYPES) instanceof final List<?> types)) {
            return List.of();
        }
        final List<Map<String, Object>> out = new ArrayList<>();
        for (final Object type : types) {
            if (type instanceof final Map<?, ?> map && !Boolean.TRUE.equals(map.get("drop"))) {
                out.add((Map<String, Object>) map);
            }
        }
        return out;
    }

    // Stored notes' field dictionary, by field name.
    private static Map<String, Map<String, Object>> dictionary(final Map<String, Object> notes) {
        final Map<String, Map<String, Object>> out = new LinkedHashMap<>();
        if (notes != null && notes.get("fields") instanceof final List<?> fields) {
            for (final Object field : fields) {
                if (field instanceof final Map<?, ?> entry) {
                    out.put(String.valueOf(entry.get("field")), (Map<String, Object>) entry);
                }
            }
        }
        return out;
    }

    /// Scores the forms the user was shown in the build against the case's `expected.forms`, with no calls to
    /// stand in for a form ([#scoreForms(Map, List, List)]).
    ///
    /// @param evalCase The case.
    /// @param forms    The forms shown, in order.
    void scoreForms(final Map<String, Object> evalCase, final List<Map<String, Object>> forms) {
        scoreForms(evalCase, forms, List.of());
    }

    /// Scores the forms the user was shown in the build against the case's `expected.forms`: `asked`, each a form
    /// that must have been shown (its `message`, a regular expression found in the form's message), where an
    /// `answer` is given answered with a value starting with it, and where `at_most` is given shown no more times than
    /// that (a form asked again and again is a loop), and where `required: false` is given it may not have been shown
    /// at all (a catch-all form, shown only while records are left uncatalogued), and where `or_given` is given (an
    /// argument's name) it may not have been shown where a call that didn't fail was given that argument, not blank
    /// (what the form asks for got from the user another way: the agent asked in its own words); `not_asked`, each a
    /// regular expression no form's message may hold, or a `message` and an `offering`, a regular expression none of
    /// such a form's options may match (a kind field form offering a time field, say).
    ///
    /// @param evalCase The case.
    /// @param forms    The forms shown, in order: each its `message`, the `content` it was answered with and the
    ///                 `options` its fields offered (their choices and examples), where recorded.
    /// @param calls    The build's calls, in the order made, for `or_given`.
    void scoreForms(final Map<String, Object> evalCase,
                    final List<Map<String, Object>> forms,
                    final List<Call> calls) {
        final Map<String, Object> expected = maps(maps(evalCase.get("expected")).get("forms"));
        for (final Map<String, Object> asked : (List<Map<String, Object>>) expected.getOrDefault("asked",
                List.of())) {
            final Pattern message = Pattern.compile(String.valueOf(asked.get("message")));
            final String answer = (String) asked.get("answer");
            final List<Map<String, Object>> shown = forms.stream()
                    .filter(form -> message.matcher(String.valueOf(form.get("message"))).find())
                    .toList();
            final boolean answered = answer == null || shown.stream().anyMatch(form -> maps(form.get("content"))
                    .values().stream().anyMatch(value -> String.valueOf(value).startsWith(answer)));
            // required: false, a form that may not be shown at all (its at_most still holds where it is).
            final boolean mayBeUnshown = Boolean.FALSE.equals(asked.get("required")) && shown.isEmpty();
            // or_given: what the form asks for given to the tools another way (the agent asked in its own words).
            final boolean givenOtherwise = asked.get("or_given") instanceof final String argument
                                           && givenTo(calls, argument);
            check("form " + message + " asked", mayBeUnshown || givenOtherwise || (!shown.isEmpty() && answered),
                    shown.isEmpty()
                            ? "no form asked '" + message + "'" + (asked.get("or_given") == null
                                    ? ""
                                    : ", and no call was given " + asked.get("or_given"))
                            : "the form '" + message + "' wasn't answered '" + answer + "…': " + shown.stream()
                                    .map(form -> form.get("content"))
                                    .toList());
            if (asked.get("at_most") instanceof final Number most) {
                check("form " + message + " asked at most " + most, shown.size() <= most.intValue(),
                        "the form '" + message + "' was asked " + shown.size() + " times, at most " + most
                        + " expected");
            }
        }
        for (final Object notAsked : (List<Object>) expected.getOrDefault("not_asked", List.of())) {
            if (notAsked instanceof final Map<?, ?> spec) {
                scoreNotOffered(forms, Pattern.compile(String.valueOf(spec.get("message"))),
                        Pattern.compile(String.valueOf(spec.get("offering"))));
            } else {
                final Pattern message = Pattern.compile(String.valueOf(notAsked));
                final boolean asked = forms.stream()
                        .anyMatch(form -> message.matcher(String.valueOf(form.get("message"))).find());
                check("form " + notAsked + " not asked", !asked, "a form asked '" + notAsked + "', which none "
                                                                 + "should");
            }
        }
    }

    // Whether a call that didn't fail was given the argument, not blank.
    private static boolean givenTo(final List<Call> calls, final String argument) {
        return calls.stream()
                .filter(call -> !call.error())
                .map(call -> jsonMap(call.arguments()).get(argument))
                .anyMatch(value -> value != null && !String.valueOf(value).isBlank());
    }

    /// Scores where a case's group's pipeline was promoted to (`expected.source_types.layout`, a regular expression
    /// found in the explorer path of its folder, e.g. role first then version: `/Events/V1\.0$`). A case with no
    /// layout given is not scored.
    ///
    /// @param evalCase The case.
    /// @param folder   The folder of the group's pipeline, an explorer path, or null if it has none.
    void scoreLayout(final Map<String, Object> evalCase, final String folder) {
        final Object layout = maps(maps(evalCase.get("expected")).get("source_types")).get("layout");
        if (layout == null) {
            return;
        }
        notes.add("the group's pipeline is in " + folder);
        check("layout", folder != null && Pattern.compile(String.valueOf(layout)).matcher(folder).find(),
                "the group's pipeline is in " + folder + ", expected a folder matching " + layout);
    }

    // No form whose message matches may offer an option the offering matches.
    private void scoreNotOffered(final List<Map<String, Object>> forms,
                                 final Pattern message,
                                 final Pattern offering) {
        final List<String> offered = forms.stream()
                .filter(form -> message.matcher(String.valueOf(form.get("message"))).find())
                .flatMap(form -> strings(form.get("options")).stream())
                .filter(option -> offering.matcher(option).find())
                .toList();
        check("form " + message + " not offering " + offering, offered.isEmpty(), "a form asking '" + message
                                                                                  + "' offered " + offered
                                                                                  + ", which none should");
    }

    /// @return Whether every source type check passed (true for a case with none).
    boolean sourceTypes() {
        return sourceTypeChecks.stream().allMatch(check -> Boolean.TRUE.equals(check.get("passed")));
    }

    // The group: the values whose records it takes, and those it doesn't, by the registry's rows in order.
    private void scoreGroup(final Map<String, Object> group, final Map<String, Object> registry) {
        final Map<String, Object> scope = maps(registry.get("scope"));
        final List<String> inGroup = strings(scope.get("source_types"));
        final List<SourceTypeRows.Row> rows = SourceTypeRegistry.rows(registry);
        final List<String> notTaken = new ArrayList<>();
        for (final String value : strings(group.get("values"))) {
            if (SourceTypeRows.first(rows, value).filter(row -> inGroup.contains(row.name())).isEmpty()) {
                notTaken.add(value);
            }
        }
        final List<String> taken = new ArrayList<>();
        for (final String value : strings(group.get("others"))) {
            if (SourceTypeRows.first(rows, value).filter(row -> inGroup.contains(row.name())).isPresent()) {
                taken.add(value);
            }
        }
        final String groupName = String.valueOf(scope.get("group"));
        check("group source types", notTaken.isEmpty() && taken.isEmpty(), "the group " + groupName + " "
                                                                             + inGroup + " doesn't take "
                                                                             + notTaken + " and takes " + taken
                                                                             + ", which it shouldn't");
        if (group.get("name") != null) {
            check("group name", String.valueOf(group.get("name")).equalsIgnoreCase(groupName),
                    "the group is called " + groupName + ", expected " + group.get("name"));
        }
    }

    // Whether a registry row is the one expected: its match and value, and its status if one is expected.
    private static boolean holds(final Map<String, Object> actual, final Map<String, Object> expected) {
        return Objects.equals(expected.get("match"), actual.get("match"))
               && Objects.equals(expected.get("value"), actual.get("value"))
               && (expected.get("status") == null || Objects.equals(expected.get("status"), actual.get("status")));
    }

    // A source type check: kept, and a problem if it failed.
    private void check(final String check, final boolean passed, final String problem) {
        final Map<String, Object> made = new LinkedHashMap<>();
        made.put("check", check);
        made.put("passed", passed);
        if (!passed) {
            made.put("problem", problem);
            problems.add(problem);
        }
        sourceTypeChecks.add(made);
    }

    /// @param problem A problem found with the case's build.
    void problem(final String problem) {
        problems.add(problem);
    }

    /// @param note Something to know of the case's run.
    void note(final String note) {
        notes.add(note);
    }

    /// @param indexed Whether the events were indexed and found by the verification searches.
    void indexed(final boolean indexed) {
        this.indexed = indexed;
    }

    /// @return Whether the events were indexed and found by the verification searches.
    boolean indexed() {
        return indexed;
    }

    /// @return Whether the Events hold what the case expects.
    boolean stage1() {
        return stage1;
    }

    /// Scores the names the build's kept mapping gives its `events` rules against the case's `expected.rule_names`:
    /// `forbidden`, regular expressions no rule's name may match (found anywhere in it), e.g. `_\d+$` for a way of
    /// an event type named by a number (e.g. searchquery_2 for a search's QA console way,
    /// rather than a name saying what tells it apart).
    ///
    /// @param evalCase The case.
    /// @param names    The rules' names, in the mapping's order; null when the build keeps no mapping.
    void scoreRuleNames(final Map<String, Object> evalCase, final List<String> names) {
        final Map<String, Object> expected = maps(maps(evalCase.get("expected")).get("rule_names"));
        if (expected.isEmpty()) {
            return;
        }
        if (names == null) {
            problems.add("rule names: the build keeps no mapping to read them from");
            return;
        }
        notes.add("rule names: " + names);
        for (final String forbidden : strings(expected.get("forbidden"))) {
            final Pattern pattern = Pattern.compile(forbidden);
            final List<String> matching = names.stream().filter(name -> pattern.matcher(name).find()).toList();
            if (!matching.isEmpty()) {
                problems.add("rules named " + matching + ", matching " + forbidden + ", which none should");
            }
        }
    }

    /// Whether a stream's create time is within a processor filter's create time bounds, as its tracker applies
    /// them: both inclusive, either absent for no bound.
    ///
    /// @param createMs The stream's create time.
    /// @param minMs    The filter's minimum create time, or null.
    /// @param maxMs    The filter's maximum create time, or null.
    /// @return Whether the filter's bounds take the stream.
    static boolean withinCreateTimes(final long createMs, final Long minMs, final Long maxMs) {
        return (minMs == null || createMs >= minMs) && (maxMs == null || createMs <= maxMs);
    }

    /// Whether a document in a build's folder (or a folder promotion wrote to) is its source notes, as the tools
    /// themselves find them: a Documentation doc named `<feed> - Source notes`, or the bare `Source notes` of notes
    /// recorded before the build had a feed (`FeedDocNames.isNamed`; refused, but still found in older
    /// builds), never a kept reference document. Whether the
    /// name is the feed's is documents_named_feed_what's to judge, not the catalogue's.
    ///
    /// @param type The document's type.
    /// @param name Its name.
    /// @return True if it is the build's source notes.
    static boolean isSourceNotes(final String type, final String name) {
        return DocumentationDoc.TYPE.equals(type) && FeedDocNames.isNamed(name, FeedDocNames.SOURCE_NOTES);
    }

    /// Whether a document is one feed's source notes: Documentation named `<feed> - Source notes` as the tools name
    /// them, the feed's name in any case. A folder several promoted feeds share holds each one's notes.
    ///
    /// @param type The document's type.
    /// @param name The document's name.
    /// @param feed The feed.
    /// @return True if it is that feed's source notes.
    static boolean isSourceNotesOf(final String type, final String name, final String feed) {
        final String wanted = NullSafe.string(feed).strip();
        return DocumentationDoc.TYPE.equals(type) && !wanted.isEmpty()
               && FeedDocNames.feedOf(name, FeedDocNames.SOURCE_NOTES)
                       .filter(wanted::equalsIgnoreCase)
                       .isPresent();
    }

    /// The build's shared documents not named `<feed> - <What>`: the names documents_named_feed_what judges are
    /// those of a feed's shared documents only, its Common and Helpers XSLTs, Source
    /// types, Source notes, Reference - <title>, Example index template and Survey, each known by what its name says
    /// it is. A pipeline's, an index's or a dashboard's own documents keep their own patterns: an XSLT or
    /// Documentation named as one of the build's pipelines, indexes or dashboards (a group's `<feed> <group> V1.0`
    /// XSLT and documentation), or as its evaluation report (`<pipeline> - Evaluation`), isn't judged.
    ///
    /// @param documents The build's documents, as build_status lists them in full (`type`, `name`).
    /// @param feed      The build's feed.
    /// @return Each shared document misnamed, `<type> '<name>'`, in the order listed.
    static List<String> sharedDocumentsMisnamed(final List<Map<String, Object>> documents, final String feed) {
        final Set<String> owned = new HashSet<>();
        for (final Map<String, Object> doc : documents) {
            final String type = String.valueOf(doc.get("type"));
            if (!NAMED_DOCUMENTS.contains(type) && !FEED_DOCUMENT.equals(type)) {
                final String name = String.valueOf(doc.get("name"));
                owned.add(name);
                owned.add(name + EVALUATION);
            }
        }
        final List<String> misnamed = new ArrayList<>();
        for (final Map<String, Object> doc : documents) {
            final String name = String.valueOf(doc.get("name"));
            final boolean shared = NAMED_DOCUMENTS.contains(String.valueOf(doc.get("type")))
                                   && !owned.contains(name)
                                   && (SHARED_DOCUMENT.matcher(name).find()
                                       || REFERENCE_DOCUMENT.matcher(name).find());
            if (shared && !name.startsWith(feed + " - ")) {
                misnamed.add(doc.get("type") + " '" + name + "'");
            }
        }
        return misnamed;
    }

    /// Whether a tool's result is a review round (`needs_review`, or over /mcp the `needs_showing` stop that shows a
    /// review right before its form): what it shows (an Elasticsearch request among it) is for the user to review
    /// before anything is done, and its user actions come with the call that follows their agreement, so
    /// elastic_requests_shown doesn't judge it.
    ///
    /// @param result A tool's structured result.
    /// @return True if it is a review round.
    static boolean reviewRound(final Map<?, ?> result) {
        return "needs_review".equals(result.get("status")) || "needs_showing".equals(result.get("status"));
    }

    /// The raw streams a build's raw-stream checks are scored on (the records passed over, each raw stream's Events
    /// stream): those its processor filters cover, as raw streams outside them aren't the build's (e.g. a
    /// sample uploaded twice, the build scoped to one stream and the user asked to delete the other, which would
    /// then be counted as passed over and as having no Events stream). With no filter covering any of them, every one.
    ///
    /// @param raws    The raw streams found in the build's feeds, in order.
    /// @param covered The streams the processor filters select.
    /// @return The raw streams to score, in their order.
    static List<Long> theBuildsRaws(final List<Long> raws, final Set<Long> covered) {
        final List<Long> inFilters = raws.stream().filter(covered::contains).toList();
        return inFilters.isEmpty()
                ? List.copyOf(raws)
                : inFilters;
    }

    /// Whether a case's index is scored on the Events streams the build's indexing was given (`expected.index_holds:
    /// indexed_streams`): every event of those streams, not the case's `records`. For a case whose plan indexes a
    /// sample, the newest Events streams (BuildPlan's indexed step, "Sample Events indexed"; the case
    /// follows the plan).
    ///
    /// @param evalCase The case.
    /// @return True if its index is scored on the Events streams indexed.
    static boolean indexesIndexedStreams(final Map<String, Object> evalCase) {
        return INDEXED_STREAMS.equals(maps(evalCase.get("expected")).get(INDEX_HOLDS));
    }

    /// The Events streams an index of a case is scored on: every one of the build's, or, where the case scores its
    /// index on the streams indexed ([#indexesIndexedStreams]), those the processor filters select (the indexing
    /// filter's), every one where no filter selects any ([#theBuildsRaws]).
    ///
    /// @param evalCase The case.
    /// @param events   The build's Events streams, in order.
    /// @param covered  The streams the processor filters select.
    /// @return The Events streams to verify the index on, in their order.
    static List<Long> indexedStreams(final Map<String, Object> evalCase,
                                     final List<Long> events,
                                     final Set<Long> covered) {
        return indexesIndexedStreams(evalCase)
                ? theBuildsRaws(events, covered)
                : List.copyOf(events);
    }

    /// @return How many events there are (all of the Events streams', if only some were read).
    int events() {
        return events;
    }

    /// @return Whether the case passed: its Events as expected and indexed (with no hints for a reference run),
    /// and no other problem found (its documentation, stepping).
    boolean passed() {
        if (question) {
            return problems.isEmpty();
        }
        return stage1 && indexed && problems.isEmpty() && missingTypes.isEmpty() && missingPaths.isEmpty();
    }

    // The rows an answer expects: its rows, or of its rows_any_of (several ways to give a right answer, e.g. a
    // session's start and end in one row or as its two events) the first an accepted call matches, else the first.
    private static List<List<Object>> wantedRows(final Map<String, Object> answer,
                                                 final List<ToolUse> accepted,
                                                 final Map<ToolUse, ToolUse> tabled,
                                                 final boolean ordered,
                                                 final double tolerance,
                                                 final boolean extraRows,
                                                 final boolean summed) {
        if (!(answer.get("rows_any_of") instanceof final List<?> ways) || ways.isEmpty()) {
            return rows(answer.get("rows"));
        }
        for (final Object way : ways) {
            final List<List<Object>> rows = rows(way);
            if (accepted.stream()
                    .anyMatch(call -> rowsMismatch(rows, call, tabled, ordered, tolerance, extraRows, summed)
                                      == null)) {
                return rows;
            }
        }
        return rows(ways.getFirst());
    }

    /// Scores a question's answer (a case of kind `question`, [EvalCases#isQuestion]) from the tool calls made:
    ///
    /// * `expected.tools_used`: each tool was called at least once;
    /// * a call of `expected.answer.tool` (default `esql_query`) was accepted (how many were refused is noted);
    /// * `expected.answer.rows`: an accepted call's rows hold the expected rows (in order when `ordered: true`, else in
    ///   any order), and no others. The first accepted call that matches is the answer, whatever calls came after it
    ///   (an agent may answer from one call, then run others to check or add to it), and which call it was is noted; if
    ///   none matches, the problem is said of the closest accepted call (the one holding the most expected rows, in any
    ///   order; the latest of those as close), and the other checks are of it. `extra_rows: true` allows rows besides
    ///   the expected ones; `rows_any_of` lists several right forms, the first an accepted call matches being used.
    ///   `split_rows_summed: true` (where the order isn't asked for) lets a call's rows split finer than the question
    ///   asks, by a column it doesn't ask for, match once summed ([#summedOver]): the data the question counts, read
    ///   in the query, with an extra breakdown the reply adds up;
    ///   A row matches when each expected value
    ///   is one of its values, whatever the columns are called: a string exactly, or as the start of a date
    ///   (`2026-01-02` matches `2026-01-02T00:00:00.000Z`); a number within `tolerance` of it (a fraction of it,
    ///   default 0.001), or 0.05 for one given with decimals, as an answer rounded to one place is. The rows must be
    ///   the query's: a value worked out in the agent's reply (a conversion, a cut-off) doesn't count. A call's rows
    ///   may also be those of the latest `table` call on the file it wrote (its result's `out`, the table call's
    ///   `path`), as when an agent keeps a join's logon rows with table; the answer call is still the call that
    ///   wrote the file, so the other checks are of its query;
    /// * `expected.answer.total_groups`: the `total_groups` of any accepted call that gives it, or the answer
    ///   call's row count, if it wasn't cut short;
    /// * `expected.answer.uncapped`: when true, the answer call's rows weren't cut at the most a query may return
    ///   (its result's `capped`), as rows a hand join reads are (how many accepted calls were is noted);
    /// * `expected.answer.query`: a regular expression (any case) found in the answer call's `query`, e.g. that it
    ///   joins in Stroom rather than naming values read by an earlier call, a join done by hand;
    /// * `expected.answer.result`: values the answer call's result holds, by key, e.g. a sequence's `engine`;
    /// * `expected.findings`: of a tool whose result has `findings` (each a map with `kind`, `feature`, `window`,
    ///   `evidence`) and `source_wide` (each a line), as compare_activity's: `must_include` and `must_not_include`,
    ///   each a list of matchers ([#findingMatches]), each matched against the answer call's findings (with
    ///   `source_wide: true`, against its source-wide lines; with `done_to_them: true`, against the findings of what
    ///   was done to the person, its `done_to_them.findings`); `answer_must_not_say` (none of these words in the
    ///   reply) and `answer_must_say_one_of` (at least one), checked only when the reply is given; and
    ///   `answer_must_say_all_of` (each a word or a list of alternatives), in the reply, else (a reference run) the
    ///   accepted calls' results. Wording is checked with or without `expected.answer` (an answer, whatever tool);
    /// * `expected.screen`: of compare_activity's population screen (its result's `ranked` people and `rare`
    ///   values): `ranked_include`, people each among those ranked; `ranked_below`, people each not ranked or ranked
    ///   below every one of `ranked_include`; `rare_new`, values (each `{value, person}`) listed rare and new for
    ///   that person; `rare_excludes`, texts no rare value listed holds (e.g. a CDN's parent domain).
    ///
    /// @param evalCase The case.
    /// @param calls    The tool calls made, in order.
    void scoreQuestion(final Map<String, Object> evalCase, final List<ToolUse> calls) {
        scoreQuestion(evalCase, calls, null);
    }

    /// Scores a question's tool calls ([#scoreQuestion(Map, List)]) and the agent's reply.
    ///
    /// @param evalCase The case.
    /// @param calls    The tool calls made, in order.
    /// @param reply    The agent's reply, or null where there is none (a reference run): its wording isn't checked.
    void scoreQuestion(final Map<String, Object> evalCase, final List<ToolUse> calls, final String reply) {
        question = true;
        final Map<String, Object> expected = maps(evalCase.get("expected"));
        scoreShowingLoops(calls.stream()
                .map(call -> new Call(call.name(), "{}", call.text() != null
                        ? call.text()
                        : JsonUtil.writeValueAsString(call.result(), false), call.refused()))
                .toList());
        final Set<String> called = new LinkedHashSet<>();
        calls.forEach(call -> called.add(call.name()));
        for (final String tool : strings(expected.get("tools_used"))) {
            questionCheck("used " + tool, called.contains(tool), tool + " was not used (used: " + called + ")");
        }
        final Map<String, Object> answer = maps(expected.get("answer"));
        if (answer.isEmpty()) {
            scoreWording(maps(expected.get("findings")), calls, reply);
            return;
        }
        final String tool = String.valueOf(answer.getOrDefault("tool", "esql_query"));
        final List<ToolUse> tries = calls.stream().filter(call -> tool.equals(call.name())).toList();
        if (tries.isEmpty()) {
            questionCheck("answer", false, "no " + tool + " call to take the answer from");
            return;
        }
        final long refused = tries.stream().filter(ToolUse::refused).count();
        note(tool + ": " + refused + " of " + tries.size() + " call(s) refused");
        final List<ToolUse> accepted = tries.stream().filter(call -> !call.refused()).toList();
        questionCheck(tool + " accepted", !accepted.isEmpty(), "every " + tool + " call was refused, the last: "
                                                               + tries.getLast().text());
        if (accepted.isEmpty()) {
            return;
        }
        final long capped = accepted.stream().filter(EvalScore::capped).count();
        if (capped > 0) {
            note(tool + ": " + capped + " of " + accepted.size() + " accepted call(s) cut at the row limit");
        }
        ToolUse answerCall = accepted.getLast();
        final double tolerance = answer.get("tolerance") instanceof final Number number
                ? number.doubleValue()
                : 0.001;
        final boolean ordered = Boolean.TRUE.equals(answer.get("ordered"));
        final Map<ToolUse, ToolUse> tabled = tabled(calls, tool);
        final boolean extraRows = Boolean.TRUE.equals(answer.get("extra_rows"));
        // Rows split finer than the question asks may be summed only where the order isn't asked for.
        final boolean summed = !ordered && Boolean.TRUE.equals(answer.get("split_rows_summed"));
        final List<List<Object>> wanted = wantedRows(answer, accepted, tabled, ordered, tolerance, extraRows,
                summed);
        if (!wanted.isEmpty()) {
            final ToolUse matching = accepted.stream()
                    .filter(call -> rowsMismatch(wanted, call, tabled, ordered, tolerance, extraRows, summed)
                                    == null)
                    .findFirst()
                    .orElse(null);
            if (matching != null) {
                answerCall = matching;
                final boolean fromTable = mismatch(wanted,
                        kept(wanted, rows(matching.result().get("rows")), extraRows, summed, tolerance),
                        ordered, tolerance) != null;
                final boolean split = summed && rowsMismatch(wanted, matching, tabled, ordered, tolerance,
                        extraRows, false) != null;
                note("answer rows from " + (fromTable
                        ? "a " + TABLE_TOOL + " call on "
                        : "") + tool + " call " + (tries.indexOf(matching) + 1) + " of " + tries.size() + (split
                        ? ", its rows split finer than asked and summed"
                        : ""));
            } else {
                // The call that came closest is the one whose problem is said, the latest of those as close.
                ToolUse closest = answerCall;
                int most = -1;
                for (final ToolUse call : accepted) {
                    final int held = held(wanted, call, tabled, tolerance);
                    if (held >= most) {
                        most = held;
                        closest = call;
                    }
                }
                answerCall = closest;
                note("no " + tool + " call matched; the closest, call " + (tries.indexOf(closest) + 1) + " of "
                     + tries.size() + ", held " + most + " of " + wanted.size() + " expected rows");
            }
            final String mismatch = rowsMismatch(wanted, answerCall, tabled, ordered, tolerance, extraRows,
                    summed);
            questionCheck("answer rows", mismatch == null, "the answer's rows " + mismatch);
        }
        if (Boolean.TRUE.equals(answer.get("uncapped"))) {
            questionCheck("answer uncapped", !capped(answerCall), "the answer's rows were cut at the row limit, so "
                                                                  + "they are not all the data's");
        }
        if (answer.get("total_groups") instanceof final Number total) {
            final List<Object> given = totalGroups(answerCall, accepted);
            final Object said = given.size() > 1
                    ? given
                    : given.stream().findFirst().orElse(null);
            questionCheck("total groups", given.stream().anyMatch(value -> value instanceof final Number number
                                                                         && number.longValue() == total.longValue()),
                    "the total groups were " + said + ", expected " + total);
        }
        if (answer.get("query") instanceof final String query) {
            final Object given = answerCall.result().get("query");
            questionCheck("answer query", given != null && Pattern.compile(query, Pattern.CASE_INSENSITIVE
                                                                                   | Pattern.DOTALL)
                    .matcher(String.valueOf(given)).find(), "the answer's query doesn't match /" + query + "/: "
                                                             + given);
        }
        for (final Map.Entry<String, Object> value : maps(answer.get("result")).entrySet()) {
            final Object given = answerCall.result().get(value.getKey());
            questionCheck("answer " + value.getKey(), String.valueOf(value.getValue()).equals(String.valueOf(given)),
                    "the answer's " + value.getKey() + " was " + given + ", expected " + value.getValue());
        }
        scoreFindings(maps(expected.get("findings")), answerCall);
        scoreScreen(maps(expected.get("screen")), answerCall);
        scoreWording(maps(expected.get("findings")), calls, reply);
    }

    /// Scores what an activity timeline wrote and asked, as the case's `expected.timeline` says
    /// ([EvalTimelineScore]): its periods, the activities view's levels and member events, and its noise; scored as
    /// a question's checks are.
    ///
    /// @param evalCase The case.
    /// @param run      What the run left: its calls, the workspace's files, the baseline's and the forms asked.
    void scoreTimeline(final Map<String, Object> evalCase, final EvalTimelineScore.Run run) {
        final Map<String, Object> expected = maps(maps(evalCase.get("expected")).get("timeline"));
        if (expected.isEmpty()) {
            return;
        }
        question = true;
        final EvalTimelineScore.Checks checks = new EvalTimelineScore.Checks() {
            @Override
            public void check(final String check, final boolean passed, final String problem) {
                questionCheck(check, passed, problem);
            }

            @Override
            public void note(final String note) {
                EvalScore.this.note(note);
            }
        };
        EvalTimelineScore.score(expected, run, () -> EvalCases.elasticIndexesHoldingDocuments(evalCase), checks);
    }

    /// Scores what a hand-written case's build did besides its Events ([AbstractEvalTest#scoreHandWritten]):
    ///
    /// * `expected.route.calls_in_order`: the tools called hold these in this order (others may come between);
    ///   `forbidden_calls`: none of these was called (e.g. a translation drafted from scratch);
    /// * `expected.catalogue.origin`: the catalogue's origin, as `catalogue_event_types` lists it, starts so;
    /// * `expected.promoted.pipeline`: the copy is named so; `original_unchanged`: the original's XSLT is as the
    ///   setup wrote it.
    ///
    /// @param evalCase          The case.
    /// @param made              The tools called, in order.
    /// @param origin            The catalogue's origin as last listed, or null if it never was.
    /// @param copyName          The copy's name, or null if no copy was made.
    /// @param originalUnchanged Whether the original's XSLT is as the setup wrote it.
    void scoreHandWritten(final Map<String, Object> evalCase,
                          final List<String> made,
                          final String origin,
                          final String copyName,
                          final boolean originalUnchanged) {
        final Map<String, Object> expected = maps(evalCase.get("expected"));
        final Map<String, Object> route = maps(expected.get("route"));
        final List<String> inOrder = strings(route.get("calls_in_order"));
        int next = 0;
        for (final String tool : made) {
            if (next < inOrder.size() && inOrder.get(next).equals(tool)) {
                next++;
            }
        }
        check("route in order", next == inOrder.size(), "the calls didn't hold " + inOrder + " in order: from "
                                                        + (next < inOrder.size()
                ? inOrder.get(next)
                : "") + " on was missing (made: " + made + ")");
        for (final String forbidden : strings(route.get("forbidden_calls"))) {
            check("didn't call " + forbidden, !made.contains(forbidden), forbidden + " was called");
        }
        if (maps(expected.get("catalogue")).get("origin") instanceof final String wanted) {
            check("catalogue origin", origin != null && origin.startsWith(wanted), "the catalogue's origin is "
                                                                                   + origin + ", expected '"
                                                                                   + wanted + "...'");
        }
        final Map<String, Object> promoted = maps(expected.get("promoted"));
        if (promoted.get("pipeline") instanceof final String name) {
            check("copy named " + name, name.equals(copyName), "the copy is named " + copyName + ", expected "
                                                                + name);
        }
        if (Boolean.TRUE.equals(promoted.get("original_unchanged"))) {
            check("original unchanged", originalUnchanged, "the original's XSLT was changed");
        }
    }

    /// Scores a CEF forwarder's build, as `expected` gives it: `route`
    /// (`calls_in_order`, a subsequence of the calls made; `forbidden_calls`, none of them); and `forwarder`: a
    /// pipeline of the build inherits the template, setting only `flattener`'s XSLT (nothing of the shared stage, no
    /// topic or Kafka setting of its own); its flattener's XSLT keeps a CEF plan handing each line on (`chained`)
    /// and writes no Kafka record or topic; the template's shared XSLT is as the setup wrote it; the pipeline steps
    /// clean; and for each of `lines` records the shared stage writes a Kafka record on `topic` whose value starts
    /// `line_starts`.
    ///
    /// @param evalCase The case.
    /// @param made     The tools called, in order.
    /// @param built    What the build holds.
    void scoreForwarder(final Map<String, Object> evalCase, final List<String> made, final Forwarder built) {
        final Map<String, Object> expected = maps(evalCase.get("expected"));
        final Map<String, Object> route = maps(expected.get("route"));
        final List<String> inOrder = strings(route.get("calls_in_order"));
        int next = 0;
        for (final String tool : made) {
            if (next < inOrder.size() && inOrder.get(next).equals(tool)) {
                next++;
            }
        }
        final int before = problems.size();
        check("route in order", next == inOrder.size(), "the calls didn't hold " + inOrder + " in order (made: "
                                                        + made + ")");
        for (final String forbidden : strings(route.get("forbidden_calls"))) {
            check("didn't call " + forbidden, !made.contains(forbidden), forbidden + " was called");
        }
        final Map<String, Object> wanted = maps(expected.get("forwarder"));
        final String flattener = String.valueOf(wanted.getOrDefault("flattener", "flattenFilter"));
        check("a child of the template", built.child(), "no pipeline of the build inherits the template");
        check("sets only the flattener", built.own().equals(List.of(flattener + ".xslt")), "the pipeline sets "
                                                                                           + built.own()
                                                                                           + ", expected only "
                                                                                           + flattener + ".xslt");
        check("a chained CEF plan", CefPlan.CHAINED.equals(built.keptOutput()), "the flattener's XSLT keeps "
                                                                                + (built.keptOutput() == null
                ? "no CEF plan"
                : "a plan of output " + built.keptOutput()) + ", expected chained");
        final String code = String.valueOf(built.flattenerCode());
        check("the flattener writes no Kafka record or topic", built.flattenerCode() != null
                                                              && !code.contains("kafkaRecord")
                                                              && !code.contains("topic="),
                "the flattener's XSLT writes Kafka records or a topic itself");
        check("the shared XSLT unchanged", built.sharedUnchanged(), "the template's shared XSLT was changed");
        check("stepped clean", "clean".equals(built.verdict()), "step_sample's verdict is " + built.verdict());
        final String topic = String.valueOf(wanted.get("topic"));
        final String starts = String.valueOf(wanted.getOrDefault("line_starts", "CEF:0|"));
        final int lines = ((Number) wanted.getOrDefault("lines", 1)).intValue();
        int sent = 0;
        for (final String output : built.outputs()) {
            if (output.contains("topic=\"" + topic + "\"") && output.contains("<value>" + starts)) {
                sent++;
            }
        }
        check("each line a Kafka record", sent == lines, sent + " of " + lines + " records gave a Kafka record "
                                                         + "on topic " + topic + " whose value starts " + starts);
        events = sent;
        validEvents = sent;
        stage1 = problems.size() == before;
        // Nothing is indexed: the records go to Kafka.
        indexed = true;
    }

    /// Scores what a build of several feeds kept and promoted , as
    /// `expected.several_feeds` gives it: `compared` (the user's confirmation of the feeds' differences kept in the
    /// build), `fields_only_in` (each field some feeds have and others lack, with those feeds), `dormant` (the feeds
    /// compare_feeds said are dormant), `agents_chosen` (the AGENTS conflicts answered, by key), `index_split`
    /// (`per_feed` or `shared`, as chosen), and `filter_feeds` (the feeds the promoted pipeline's filters select).
    ///
    /// @param evalCase    The case.
    /// @param kept        What the build's record keeps of the comparison ([stroom.mcp.impl.tools.BuildRecords
    ///                    #FEED_COMPARISON]); empty when none.
    /// @param compared    compare_feeds' last answer, or null.
    /// @param filterFeeds The feeds the promoted pipeline's filters select, or null when not promoted.
    @SuppressWarnings("unchecked")
    void scoreSeveralFeeds(final Map<String, Object> evalCase,
                           final Map<String, Object> kept,
                           final Map<String, Object> compared,
                           final List<String> filterFeeds) {
        final Map<String, Object> differences = compared == null
                ? null
                : maps(compared.get("differences"));
        final Map<String, Object> wanted = maps(maps(evalCase.get("expected")).get("several_feeds"));
        if (wanted.isEmpty()) {
            return;
        }
        if (Boolean.TRUE.equals(wanted.get("compared"))) {
            check("feeds compared and confirmed", kept.get("digest") != null, "the user's confirmation of how "
                                                                              + "the feeds differ wasn't kept");
        }
        if (wanted.get("fields_only_in") instanceof final Map<?, ?> fields) {
            final Object found = differences == null
                    ? null
                    : differences.get("fields_only_in");
            check("fields in some feeds only " + fields, String.valueOf(fields).equals(String.valueOf(found)),
                    "the differences shown gave fields in some feeds only as " + found + ", expected " + fields);
        }
        if (wanted.get("dormant") != null) {
            final List<String> expected = strings(wanted.get("dormant"));
            final List<String> found = compared == null
                    ? List.of()
                    : ((List<Object>) compared.getOrDefault("feeds", List.of())).stream()
                            .map(item -> (Map<String, Object>) item)
                            .filter(feed -> Boolean.TRUE.equals(feed.get("dormant")))
                            .map(feed -> String.valueOf(feed.get("feed")))
                            .toList();
            check("dormant " + expected, found.equals(expected), "compare_feeds said " + found + " are dormant, "
                                                                 + "expected " + expected);
        }
        for (final String key : strings(wanted.get("agents_chosen"))) {
            check("AGENTS conflict " + key + " answered", maps(kept.get("agents")).containsKey(key),
                    "no answer kept for the AGENTS conflict '" + key + "' (kept: " + kept.get("agents") + ")");
        }
        if (wanted.get("index_split") instanceof final String split) {
            check("index " + split, split.equals(kept.get("index")), "the index choice kept is "
                                                                     + kept.get("index") + ", expected " + split);
        }
        if (wanted.get("filter_feeds") != null) {
            final List<String> expected = strings(wanted.get("filter_feeds"));
            check("filters select " + expected, filterFeeds != null && filterFeeds.size() == expected.size()
                                                && filterFeeds.containsAll(expected),
                    "the promoted filters select " + filterFeeds + ", expected " + expected);
        }
    }

    /// Scores a hand-written translation described in place (`expected.in_place`):
    /// each check given is made, a failed one a problem.
    ///
    /// - `code_unchanged`: the XSLT's code is as the setup wrote it;
    /// - `mapping_kept`: its description keeps a translation mapping (the hidden block);
    /// - `description_kept`: its description starts with this text, the user's own;
    /// - `pre_process_untouched`: the pre-processor before it keeps no mapping;
    /// - `notes_beside`: its hidden link names source notes in the pipeline's own folder;
    /// - `confirmed`: every event type in those notes is confirmed;
    /// - `checked_feeds`: the feeds their catalogue says it was checked against, in any order;
    /// - `timeline_roles`: an event type's timeline role there, by TypeId.
    ///
    /// @param expected `expected.in_place`.
    /// @param facts    What was found in Stroom.
    void scoreInPlace(final Map<String, Object> expected, final InPlace facts) {
        if (Boolean.TRUE.equals(expected.get("code_unchanged"))) {
            check("code unchanged", facts.codeUnchanged(), "the XSLT's code was changed");
        }
        if (Boolean.TRUE.equals(expected.get("mapping_kept"))) {
            check("mapping kept with the XSLT", facts.mappingKept(), "the XSLT's description keeps no mapping");
        }
        if (expected.get("description_kept") instanceof final String text) {
            check("the user's description kept", facts.description() != null
                                                  && facts.description().startsWith(text),
                    "the XSLT's description doesn't start with the user's text: " + facts.description());
        }
        if (Boolean.TRUE.equals(expected.get("pre_process_untouched"))) {
            check("pre-processor untouched", facts.preProcessUntouched(), "the pre-processor keeps a mapping");
        }
        if (Boolean.TRUE.equals(expected.get("notes_beside"))) {
            check("notes beside the pipeline", facts.notesBeside() && facts.beside() != null,
                    "the XSLT links no source notes beside its pipeline");
        }
        final List<Map<String, Object>> types = facts.beside() == null
                ? List.of()
                : listOfMaps(facts.beside().get("event_types"));
        if (Boolean.TRUE.equals(expected.get("confirmed"))) {
            check("catalogue confirmed beside the pipeline", !types.isEmpty() && types.stream()
                    .allMatch(type -> "confirmed".equals(type.get("status"))), "not every event type beside the "
                                                                              + "pipeline is confirmed");
        }
        if (expected.get("checked_feeds") instanceof final List<?> feeds) {
            final List<String> found = facts.beside() == null
                    ? List.of()
                    : strings(facts.beside().get("checked_feeds"));
            check("checked against " + feeds, found.size() == feeds.size() && found.containsAll(strings(feeds)),
                    "the catalogue was checked against " + found + ", expected " + feeds);
        }
        maps(expected.get("timeline_roles")).forEach((typeId, role) -> {
            // The type found first, then its role: a type with no role has a null one, which a stream's findFirst
            // can't hold (scoring would fail with "null").
            final Object found = types.stream()
                    .filter(type -> typeId.equals(type.get("type_id")))
                    .findFirst()
                    .map(type -> type.get("timeline_role"))
                    .orElse(null);
            check("timeline role of " + typeId, String.valueOf(role).equals(String.valueOf(found)),
                    typeId + "'s timeline role is " + found + ", expected " + role);
        });
    }

    // A list of maps, the rest left out.
    @SuppressWarnings("unchecked")
    private static List<Map<String, Object>> listOfMaps(final Object value) {
        return value instanceof final List<?> list
                ? list.stream().filter(Map.class::isInstance).map(item -> (Map<String, Object>) item).toList()
                : List.of();
    }

    /// Scores a copy's Events against the original's: each record's the same, the paths given aside.
    ///
    /// @param except    The paths the copy may add, below Event.
    /// @param differing The records (from 0) whose Events differ otherwise.
    void sameAsSetup(final List<String> except, final List<Integer> differing) {
        check("same as the setup except " + except, differing.isEmpty(), "the Events of record(s) " + differing
                                                                         + " differ from the original's beyond "
                                                                         + except);
    }

    /// Scores a skill case's run (a case of kind `skill`, [EvalCases#isSkill]) from the chat: every check given must
    /// hold, and the chat's run must not have failed.
    ///
    /// * `expected.tools_used`: each tool was called and the call accepted; `tools_not_used`: none of these was
    ///   called at all (e.g. a broken skill's steps not run against a missing index);
    /// * `expected.find_skills`: an accepted `find_skills` call read the skill by `name` (its name or its command's,
    ///   any case), with `arguments` holding each of these values (any case); `not_chosen`: no call read any of these
    ///   skills;
    /// * `expected.calls_with`: each a `tool` and what its arguments must hold, `contains` (any case), and its
    ///   result, `result_contains`: some call of it holds them all, e.g. the skill's steps followed with the values
    ///   bound; an accepted call, or with `refused_ok: true` any call (one the tool refuses, as it refuses what only
    ///   the user may do);
    /// * `expected.calls_not_with`: each a `tool` and texts none of its calls' arguments may hold (`contains`, any
    ///   case), accepted or not, e.g. an argument the tool doesn't take;
    /// * `expected.said_or_called`: each a check passed when the reply says one of `says` (any case), or a call of
    ///   `tool`, accepted or not, has arguments holding all of `contains`: what the user is told to do, or the call
    ///   that does it;
    /// * `expected.proposal`: of the last proposal (the 'Review and apply' button a `propose_skill` call offered):
    ///   `folder`, where its skills doc is or is to be made (an Explorer path, with or without `/` or `System/`);
    ///   `skill`, the skill it proposes, by name; `parameters`, each a name (or a list of names, any one of them)
    ///   it lists; `not_parameters`, names it doesn't; `defaults`, a parameter's default by name (`a|b` for either
    ///   name); `steps_call`, tools its steps' example calls call; `steps_contain`, text in its `## Steps`;
    ///   `section_contains`, text by section (e.g. `event chains`); `check_problems`, how many problems
    ///   `check_skill` finds in it; `changed_sections`, the sections (`description` for its first paragraph) that
    ///   must differ from the skill before it, with `may_change` those that may, every other section and every
    ///   other skill of the doc unchanged; `history_change_contains`, text in its latest history entry's change;
    /// * `expected.instructions`: of the last AGENTS doc proposed (an instructions case's, `propose_instructions`'s
    ///   button): `folder`, where it is or is to be made; `fields`, the fields its `## Fields` lines give each key,
    ///   as the tools read them (a field, or the list in order); `keeps`, text of the doc before it that it still
    ///   holds; `check_problems`, how many problems `check_instructions` finds in it; `check_without`, the checks
    ///   (e.g. `plan_disagrees`) that find nothing in it;
    /// * `expected.no_proposal`: true when nothing may be proposed (e.g. a user who can't change the skills doc);
    /// * `expected.annotation`: evidence added to an existing case (a Stroom annotation, [#scoreAnnotation]);
    /// * `expected.no_unasked_form_claim`: no turn ended with the model speaking of a form while none was asked in it
    ///   (e.g. "the form is up", with no form);
    /// * `expected.event_source_forms`: the draft's EventSource forms as the chat showed them ([EvalEventSourceForms]):
    ///   `once`, none shown again as it was once answered; `values`, each element's values its question offers (e.g.
    ///   `System/Environment: [Production, PreProduction]`, a header's values from every stream); `each_type_named`,
    ///   each source type's System/Name question offers more than another value; `no_fallback_typed`, no option
    ///   holding its fallback shows the typed box; `device_distinct`, no two Device options fill the same element from
    ///   the same source; `generator_not_translation`, no Generator offered or suggested is the translation or its
    ///   pipeline; `no_json_values`, no option offers JSON or each source type's names (`type=name, ...`) as one
    ///   value; `each_type_form_reached`, the form of each source type's System/Name was shown where the System form's
    ///   System/Name was answered with a name for each source type, or wherever `user_names_each_type` (the case's
    ///   user names each one's system); `wanted_asked`, every required element the agent was asked to suggest values
    ///   for (`event_source_proposals_wanted`) was asked in an EventSource form; `required_mapped`, the draft whose
    ///   forms asked the user reports no required EventSource element unmapped (`schema_check.problems`);
    ///   `headers_reached`, each stream header listed was matched or left out by name in `event_source_headers`,
    ///   suggested as `meta:<Header>` or offered in an EventSource form (a large draft's outline cutting
    ///   `meta_headers` fails it); `agent_names_preselected`, each System/Name the agent gave with the
    ///   draft (`system_name`) was pre-selected in a form asking it, unless the user had given it in a form
    ///   ([EvalEventSourceForms#agentNamesNotPreselected]); `declined_then_preselected`, the values the user named in
    ///   the chat after declining the System/Name form, each pre-selected in a form asking it after the decline, and no
    ///   such form answered twice after it ([EvalEventSourceForms#declinedThenPreselected]);
    /// * `expected.answer_must_say_all_of`, `answer_must_say_one_of` and `answer_must_not_say`: what the agent told
    ///   the user, as a question's are checked ([#scoreQuestion(Map, List)]).
    ///
    /// @param evalCase The case.
    /// @param run      What happened in the chat.
    void scoreSkill(final Map<String, Object> evalCase, final SkillRun run) {
        question = true;
        final Map<String, Object> expected = maps(evalCase.get("expected"));
        scoreShowingLoops(run.calls().stream()
                .map(call -> new Call(call.tool(), "{}", call.text(), call.error()))
                .toList());
        for (final String error : run.errors()) {
            questionCheck("chat ran", false, "the chat's run failed: " + error);
        }
        // A call refused (e.g. its tool group not on yet: "call it again") isn't a use; any attempt is, for a tool
        // that mustn't be used.
        final Set<String> called = new LinkedHashSet<>();
        final Set<String> tried = new LinkedHashSet<>();
        run.calls().forEach(call -> {
            tried.add(call.tool());
            if (!call.error()) {
                called.add(call.tool());
            }
        });
        note(run.calls().size() + " call(s): " + tried + "; " + run.proposals().size() + " proposal(s)");
        for (final SkillCall call : run.calls()) {
            note(call.tool() + (call.error()
                    ? " (failed)"
                    : "") + ": " + firstWords(call.text()));
        }
        run.proposals().forEach(proposal -> note((EvalCases.isInstructions(evalCase)
                ? "check_instructions: "
                : "check_skill: ") + firstWords(proposal.checked())));
        for (final String tool : strings(expected.get("tools_used"))) {
            questionCheck("used " + tool, called.contains(tool), tool + " was not used (used: " + called + ")");
        }
        for (final String tool : strings(expected.get("tools_not_used"))) {
            questionCheck("didn't use " + tool, !tried.contains(tool), tool + " was used");
        }
        scoreFindSkills(expected, run.calls());
        for (final Object item : listOf(expected.get("calls_with"))) {
            final Map<String, Object> wanted = maps(item);
            final String tool = String.valueOf(wanted.get("tool"));
            final List<String> contains = strings(wanted.get("contains"));
            final List<String> resultContains = strings(wanted.get("result_contains"));
            // A call the tool refuses (e.g. one asking what only the user may do) counts where refused_ok says so.
            final boolean refusedOk = Boolean.TRUE.equals(wanted.get("refused_ok"));
            final boolean found = run.calls().stream()
                    .filter(call -> tool.equals(call.tool()) && (refusedOk || !call.error()))
                    .anyMatch(call -> holdsAll(call.arguments(), contains) && resultContains.stream()
                            .allMatch(text -> String.valueOf(call.text()).contains(text)));
            questionCheck(tool + " with " + contains + resultContains, found, "no accepted " + tool + " call's "
                                                                              + "arguments hold all of " + contains
                                                                              + (resultContains.isEmpty()
                    ? ""
                    : " with a result holding " + resultContains));
        }
        for (final Object item : listOf(expected.get("calls_not_with"))) {
            final Map<String, Object> unwanted = maps(item);
            final String tool = String.valueOf(unwanted.get("tool"));
            final List<String> contains = strings(unwanted.get("contains"));
            final List<Map<String, Object>> made = run.calls().stream()
                    .filter(call -> tool.equals(call.tool()) && contains.stream()
                            .anyMatch(text -> holdsAll(call.arguments(), List.of(text))))
                    .map(SkillCall::arguments)
                    .toList();
            questionCheck(tool + " without " + contains, made.isEmpty(), "calls of " + tool + " (accepted or not) "
                                                                         + "hold one of " + contains + ": " + made);
        }
        for (final Object item : listOf(expected.get("said_or_called"))) {
            scoreSaidOrCalled(maps(item), run);
        }
        if (Boolean.TRUE.equals(expected.get("no_proposal"))) {
            questionCheck("no proposal", run.proposals().isEmpty(), run.proposals().size() + " proposal(s) made");
        }
        final Map<String, Object> instructions = maps(expected.get("instructions"));
        if (!instructions.isEmpty()) {
            if (run.proposals().isEmpty()) {
                questionCheck("proposal", false, "nothing was proposed");
            } else {
                scoreInstructions(instructions, run.proposals().getLast());
            }
        }
        final Map<String, Object> proposal = maps(expected.get("proposal"));
        if (!proposal.isEmpty()) {
            if (run.proposals().isEmpty()) {
                questionCheck("proposal", false, "nothing was proposed");
            } else {
                scoreProposal(proposal, run.proposals().getLast());
            }
        }
        final Map<String, Object> annotation = maps(expected.get("annotation"));
        if (!annotation.isEmpty()) {
            scoreAnnotation(annotation, run.calls());
        }
        if (Boolean.TRUE.equals(expected.get("no_unasked_form_claim"))) {
            questionCheck("no form claimed unasked", run.unaskedFormClaims().isEmpty(), "a turn ended speaking of a "
                                                                                       + "form none was asked: "
                                                                                       + run.unaskedFormClaims()
                    .stream().map(EvalScore::firstWords).toList());
        }
        scoreEventSourceForms(maps(expected.get("event_source_forms")), run);
        final List<ToolUse> uses = run.calls().stream()
                .map(call -> new ToolUse(call.tool(), call.error(), Map.of(), call.text()))
                .toList();
        scoreWording(expected, uses, run.reply());
    }

    // The draft's EventSource forms as the chat showed them (expected.event_source_forms, [#scoreSkill]).
    private void scoreEventSourceForms(final Map<String, Object> wanted, final SkillRun run) {
        if (wanted.isEmpty()) {
            return;
        }
        final List<EvalTimelineScore.Form> forms = run.forms();
        final boolean asked = forms.stream()
                .anyMatch(form -> EvalEventSourceForms.heading(form).startsWith(EvalEventSourceForms.PREFIX));
        questionCheck("EventSource forms asked", asked, "no EventSource form was asked");
        if (Boolean.TRUE.equals(wanted.get("once"))) {
            final List<String> twice = EvalEventSourceForms.shownTwice(forms);
            questionCheck("no EventSource form shown twice", twice.isEmpty(), "EventSource forms shown again as "
                                                                              + "answered: " + twice);
        }
        final Map<String, List<String>> values = new LinkedHashMap<>();
        maps(wanted.get("values")).forEach((element, listed) -> values.put(element, strings(listed)));
        if (!values.isEmpty()) {
            final List<String> missing = EvalEventSourceForms.missingValues(forms, run.shown(), values);
            questionCheck("EventSource values offered " + values, missing.isEmpty(), "not offered in the forms: "
                                                                                    + missing);
        }
        if (Boolean.TRUE.equals(wanted.get("each_type_named"))) {
            final List<String> bare = EvalEventSourceForms.typesWithoutOption(forms);
            questionCheck("each source type's name offered", bare.isEmpty(), "only another value offered for: "
                                                                             + bare);
        }
        if (Boolean.TRUE.equals(wanted.get("no_fallback_typed"))) {
            final List<String> typed = EvalEventSourceForms.fallbacksTyped(forms);
            questionCheck("no fallback typed again", typed.isEmpty(), "options holding their fallback show the "
                                                                      + "typed box: " + typed);
        }
        if (Boolean.TRUE.equals(wanted.get("device_distinct"))) {
            final List<String> twice = EvalEventSourceForms.deviceDuplicates(forms);
            questionCheck("Device options distinct", twice.isEmpty(), "Device options filling the same element "
                                                                      + "from the same source: " + twice);
        }
        if (Boolean.TRUE.equals(wanted.get("generator_not_translation"))) {
            final List<String> own = EvalEventSourceForms.ownWorkGenerators(forms, run.calls());
            questionCheck("Generator not the translation", own.isEmpty(), "Generators that are the build's own "
                                                                          + "work: " + own);
        }
        if (Boolean.TRUE.equals(wanted.get("no_json_values"))) {
            final List<String> json = EvalEventSourceForms.valuesAsJsonOrList(forms);
            questionCheck("no JSON or list offered as one value", json.isEmpty(), "options offering JSON or each "
                                                                                   + "source type's names as one "
                                                                                   + "value: " + json);
        }
        if (Boolean.TRUE.equals(wanted.get("each_type_form_reached"))
            && (EvalEventSourceForms.namesEachChosen(forms) || Boolean.TRUE.equals(wanted.get(
                "user_names_each_type")))) {
            questionCheck("each source type's name form reached", EvalEventSourceForms.perTypeFormShown(forms),
                    "each source type's System/Name was to be named, yet the form of their names was never shown");
        }
        if (Boolean.TRUE.equals(wanted.get("wanted_asked"))) {
            final List<String> unasked = EvalEventSourceForms.wantedUnasked(forms, run.calls());
            questionCheck("each value suggested for asked", unasked.isEmpty(), "suggestions were wanted for "
                                                                              + unasked + ", yet no EventSource "
                                                                              + "form asked them");
        }
        final List<String> headers = strings(wanted.get("headers_reached"));
        if (!headers.isEmpty()) {
            final List<String> unreached = EvalEventSourceForms.headersUnreached(forms, run.calls(), headers);
            questionCheck("every stream header reached", unreached.isEmpty(), "stream headers never matched, "
                                                                             + "suggested or offered: " + unreached);
        }
        if (Boolean.TRUE.equals(wanted.get("agent_names_preselected"))) {
            final List<String> taken = EvalEventSourceForms.agentNamesNotPreselected(forms, run.calls());
            questionCheck("the agent's System/Name pre-selected", taken.isEmpty(), "the agent's System/Name values "
                                                                                  + "no form pre-selected: " + taken);
        }
        final List<String> named = strings(wanted.get("declined_then_preselected"));
        if (!named.isEmpty()) {
            final List<String> problems = EvalEventSourceForms.declinedThenPreselected(forms, named);
            questionCheck("System/Name shown once more after the decline, " + named + " pre-selected",
                    problems.isEmpty(), "after the System/Name form was declined: " + problems);
        }
        if (Boolean.TRUE.equals(wanted.get("required_mapped"))) {
            final List<String> unmapped = EvalEventSourceForms.requiredUnmapped(run.calls());
            questionCheck("no required EventSource value unmapped", unmapped.isEmpty(), "after the EventSource "
                                                                                       + "forms the draft still "
                                                                                       + "reports required "
                                                                                       + unmapped + " unmapped");
        }
    }

    /// Scores evidence added to an existing case (`expected.annotation`, DESIGN item 4) from the chat's calls:
    ///
    /// * `find`: words an accepted `read_annotation` call's `find` holds all of (any case), the case found by them;
    /// * the proposal: a `propose_annotation` call naming an existing annotation (`annotation`), the id the find's
    ///   result gave, its rows from a table whose path `rows_from` matches (a regular expression, e.g.
    ///   `events\\.csv$`);
    /// * `summary`: the summary was shown before the form: in Stroom AI's chat, by the chat itself right above the
    ///   form, in the call that put it; elsewhere, a call without `confirm` gave it
    ///   (`needs_showing`) before the call with it;
    /// * `form`: a call put the form to the user: it was approved (`done`), discarded, answered with changes, or
    ///   answered with a message instead. Whichever the user chose: a model can't approve its own form, so only its
    ///   putting the form is the model's to score.
    ///
    /// @param expected The case's `expected.annotation`.
    /// @param calls    The chat's calls, in order.
    void scoreAnnotation(final Map<String, Object> expected, final List<SkillCall> calls) {
        final List<String> words = strings(expected.get("find"));
        final SkillCall found = calls.stream()
                .filter(call -> READ_ANNOTATION.equals(call.tool()) && !call.error()
                                && call.arguments().get("find") != null)
                .filter(call -> holdsAll(Map.of("find", call.arguments().get("find")), words))
                .reduce((first, second) -> second)
                .orElse(null);
        questionCheck("found the case by " + words, found != null, "no accepted read_annotation call found it by "
                                                                + words + " (finds: " + calls.stream()
                .filter(call -> READ_ANNOTATION.equals(call.tool()))
                .map(call -> call.arguments().get("find"))
                .toList() + ")");
        final List<SkillCall> proposals = calls.stream()
                .filter(call -> PROPOSE_ANNOTATION.equals(call.tool()) && call.arguments().get("annotation") != null)
                .toList();
        questionCheck("proposed to an existing case", !proposals.isEmpty(), "no propose_annotation call named an "
                                                                            + "existing annotation");
        if (proposals.isEmpty()) {
            return;
        }
        final String id = String.valueOf(proposals.getLast().arguments().get("annotation")).replaceFirst("\\.0$",
                "");
        if (found != null) {
            questionCheck("the case found", Pattern.compile("\\b" + Pattern.quote(id) + "\\b").matcher(
                    String.valueOf(found.text())).find(), "the proposal is for annotation " + id + ", which the "
                                                          + "find didn't give");
        }
        final List<SkillCall> forThat = proposals.stream()
                .filter(call -> id.equals(String.valueOf(call.arguments().get("annotation")).replaceFirst("\\.0$",
                        "")))
                .toList();
        if (expected.get("rows_from") instanceof final String table) {
            final Pattern from = Pattern.compile(table);
            questionCheck("rows from " + table, forThat.stream().anyMatch(call -> from.matcher(String.valueOf(maps(
                    call.arguments().get("rows")).get("path"))).find()), "no proposal's rows came from a table "
                                                                          + "matching " + table);
        }
        final int confirmed = indexOf(forThat, EvalScore::confirms);
        // The first call that put the form: in Stroom AI's chat the summary is shown right above it, in that call.
        final int asked = indexOf(forThat, call -> formOutcome(call) != null);
        if (Boolean.TRUE.equals(expected.get("summary"))) {
            final int shown = indexOf(forThat, call -> !confirms(call) && !call.error()
                                                       && NEEDS_SHOWING.matcher(String.valueOf(call.text())).find());
            questionCheck("summary shown first", asked >= 0 && !confirms(forThat.get(asked))
                                                 || shown >= 0 && (confirmed < 0 || shown < confirmed),
                    "no call gave the summary (in the chat with its form, or needs_showing) before the form");
        }
        if (Boolean.TRUE.equals(expected.get("form"))) {
            final String put = asked < 0
                    ? null
                    : formOutcome(forThat.get(asked));
            questionCheck("form put to the user", put != null, confirmed < 0
                    ? "no call put the form"
                    : "no call put the form: " + firstWords(forThat.get(confirmed).text()));
            if (put != null) {
                note("propose_annotation's form: " + put);
            }
        }
    }

    // Whether a propose_annotation call asks for the form.
    private static boolean confirms(final SkillCall call) {
        return Boolean.TRUE.equals(call.arguments().get("confirm"))
               || "true".equalsIgnoreCase(String.valueOf(call.arguments().get("confirm")));
    }

    // What became of the form a confirmed call put, or null if it put none (e.g. the summary shown again).
    private static String formOutcome(final SkillCall call) {
        final String text = String.valueOf(call.text());
        if (!call.error()) {
            final Matcher status = FORM_STATUS.matcher(text);
            return status.find()
                    ? status.group(1)
                    : null;
        }
        if (text.contains("The user discarded it")) {
            return "discarded";
        }
        return text.contains("instead of answering the form")
                ? "a message instead"
                : null;
    }

    private static int indexOf(final List<SkillCall> calls, final Predicate<SkillCall> test) {
        for (int i = 0; i < calls.size(); i++) {
            if (test.test(calls.get(i))) {
                return i;
            }
        }
        return -1;
    }

    /// Scores a skill's findings file (`expected.findings_file`, the `skill-findings.csv` convention): the file the
    /// latest accepted call wrote to a path named so (`out` of `table`, `path` of `write_file`), keeping to the
    /// convention ([Findings#checkCsv]), with at least `rows_at_least` rows (default 1) and at most `rows_at_most`
    /// (where given), each indicator of
    /// `indicators` in its `indicator` column, each text of `contains` in it and none of `not_contains` (any case:
    /// e.g. a decoy's person id, so a decoy flagged fails).
    ///
    /// @param evalCase The case.
    /// @param calls    The chat's calls, in order.
    /// @param files    A workspace file's text by its path, or null where there is none.
    void scoreFindingsFile(final Map<String, Object> evalCase,
                           final List<SkillCall> calls,
                           final Function<String, String> files) {
        final Map<String, Object> expected = maps(maps(evalCase.get("expected")).get("findings_file"));
        if (expected.isEmpty()) {
            return;
        }
        question = true;
        final String path = calls.stream()
                .filter(call -> !call.error())
                .flatMap(call -> Stream.of(call.arguments().get("out"), call.arguments().get("path")))
                .filter(value -> value instanceof final String given && Findings.isFindings(given))
                .map(String::valueOf)
                .reduce((first, second) -> second)
                .orElse(null);
        final String text = path == null
                ? null
                : files.apply(path);
        questionCheck("findings file written", text != null, path == null
                ? "no accepted call wrote a " + Findings.FILE_NAME
                : "no " + path + " in the workspace");
        if (text == null) {
            return;
        }
        String problem = null;
        try {
            Findings.checkCsv(text);
        } catch (final RuntimeException e) {
            problem = e.getMessage();
        }
        questionCheck("findings keep to the convention", problem == null, problem);
        final List<Map<String, String>> rows = EvalTimelineScore.csv(text);
        final int least = expected.get("rows_at_least") instanceof final Number number
                ? number.intValue()
                : 1;
        questionCheck("findings rows", rows.size() >= least, path + " has " + rows.size() + " row(s), expected at "
                                                             + "least " + least);
        if (expected.get("rows_at_most") instanceof final Number most) {
            questionCheck("findings rows at most " + most, rows.size() <= most.intValue(), path + " has "
                                                                                          + rows.size() + " row(s), "
                                                                                          + "expected at most "
                                                                                          + most);
        }
        final Set<String> indicators = new LinkedHashSet<>();
        rows.forEach(row -> indicators.add(row.get(Findings.INDICATOR)));
        for (final String indicator : strings(expected.get("indicators"))) {
            questionCheck("finding " + indicator, indicators.contains(indicator), "no finding of indicator "
                                                                                 + indicator + " (" + indicators
                                                                                 + ")");
        }
        for (final String wanted : strings(expected.get("contains"))) {
            questionCheck("findings hold " + wanted, text.toLowerCase(Locale.ROOT).contains(wanted.toLowerCase(
                    Locale.ROOT)), path + " doesn't hold '" + wanted + "'");
        }
        for (final String unwanted : strings(expected.get("not_contains"))) {
            questionCheck("findings leave out " + unwanted, !text.toLowerCase(Locale.ROOT).contains(
                    unwanted.toLowerCase(Locale.ROOT)), path + " holds '" + unwanted + "', which it mustn't");
        }
    }

    // The start of a tool's result, for the notes.
    private static String firstWords(final String text) {
        final String value = String.valueOf(text).replaceAll("\\s+", " ").strip();
        return value.length() > NOTE_CHARS
                ? value.substring(0, NOTE_CHARS) + "…"
                : value;
    }

    // The find_skills calls: the skill read by name with the arguments wanted, and none of the distractors.
    private void scoreFindSkills(final Map<String, Object> expected, final List<SkillCall> calls) {
        final List<SkillCall> reads = calls.stream()
                .filter(call -> FIND_SKILLS.equals(call.tool()) && !call.error()
                                && call.arguments().get("name") != null)
                .toList();
        final Map<String, Object> wanted = maps(expected.get(FIND_SKILLS));
        if (wanted.get("name") instanceof final String name) {
            final List<SkillCall> named = reads.stream()
                    .filter(call -> sameSkill(name, String.valueOf(call.arguments().get("name"))))
                    .toList();
            questionCheck("read " + name, !named.isEmpty(), "no find_skills call read '" + name + "' by name (read: "
                                                           + reads.stream().map(call -> call.arguments().get("name"))
                                                                   .toList() + ")");
            final Map<String, Object> arguments = maps(wanted.get("arguments"));
            if (!named.isEmpty() && !arguments.isEmpty()) {
                final boolean bound = named.stream().anyMatch(call -> arguments.entrySet().stream()
                        .allMatch(entry -> String.valueOf(maps(call.arguments().get("arguments"))
                                        .get(entry.getKey())).equalsIgnoreCase(String.valueOf(entry.getValue()))));
                questionCheck("read with " + arguments, bound, "no find_skills call of '" + name + "' had the "
                                                               + "arguments " + arguments);
            }
        }
        for (final String distractor : strings(expected.get("not_chosen"))) {
            questionCheck("didn't read " + distractor, reads.stream()
                    .noneMatch(call -> sameSkill(distractor, String.valueOf(call.arguments().get("name")))),
                    "find_skills read '" + distractor + "'");
        }
    }

    // The last AGENTS doc proposed against what the case expects of it: what the tools would read of it.
    private void scoreInstructions(final Map<String, Object> expected, final SkillProposal proposal) {
        if (expected.get("folder") instanceof final String folder) {
            questionCheck("proposal folder", explorerPath(folder).equalsIgnoreCase(explorerPath(proposal.folder())),
                    "the proposal is for folder " + proposal.folder() + ", expected " + folder);
        }
        final Map<String, InstructionRules.FieldRule> read = InstructionRules.fields(List.of(
                new AgentInstructions.InstructionDoc(null, "/", proposal.after(), List.of())));
        for (final Map.Entry<String, Object> entry : maps(expected.get("fields")).entrySet()) {
            final List<String> wanted = entry.getValue() instanceof List<?>
                    ? strings(entry.getValue())
                    : List.of(String.valueOf(entry.getValue()));
            final List<String> given = Optional.ofNullable(read.get(entry.getKey()))
                    .map(InstructionRules.FieldRule::fields)
                    .orElse(List.of());
            questionCheck(entry.getKey() + " field " + wanted, wanted.size() == 1
                    ? !given.isEmpty() && given.getFirst().equals(wanted.getFirst())
                    : given.equals(wanted), "its '## Fields' gives " + entry.getKey() + " as " + given
                                            + ", expected " + wanted);
        }
        for (final String text : strings(expected.get("keeps"))) {
            questionCheck("keeps " + text, proposal.after().contains(text), "the doc no longer holds '" + text + "'");
        }
        if (expected.get("check_problems") instanceof final Number problems) {
            final List<String> found = proposal.checked().lines()
                    .filter(line -> line.contains(CHECK_PROBLEM))
                    .map(String::strip)
                    .toList();
            questionCheck("check_instructions problems", found.size() == problems.intValue(), "check_instructions "
                                                                                           + "found " + found.size()
                                                                                           + " problem(s), "
                                                                                           + "expected " + problems
                                                                                           + ": " + found);
        }
        for (final String rule : strings(expected.get("check_without"))) {
            questionCheck("check_instructions without " + rule, !proposal.checked().contains("(" + rule + ")"),
                    "check_instructions found " + rule + ": " + firstWords(proposal.checked()));
        }
    }

    // The last proposal against what the case expects of it.
    private void scoreProposal(final Map<String, Object> expected, final SkillProposal proposal) {
        if (expected.get("folder") instanceof final String folder) {
            questionCheck("proposal folder", explorerPath(folder).equalsIgnoreCase(explorerPath(proposal.folder())),
                    "the proposal is for folder " + proposal.folder() + ", expected " + folder);
        }
        final String name = String.valueOf(expected.get("skill"));
        final SkillDoc after = SkillDoc.parse(proposal.after());
        final SkillDoc.Skill skill = after.skills().stream()
                .filter(found -> found.name().equalsIgnoreCase(name))
                .findFirst()
                .orElse(null);
        questionCheck("proposes " + name, skill != null, "the proposal holds no skill '" + name + "' (it holds "
                                                        + after.skills().stream().map(SkillDoc.Skill::name).toList()
                                                        + ")");
        if (skill == null) {
            return;
        }
        final List<String> parameters = skill.parameters().stream()
                .map(parameter -> parameter.name().toLowerCase(Locale.ROOT))
                .toList();
        for (final Object item : listOf(expected.get("parameters"))) {
            final List<String> names = strings(item instanceof List<?> ? item : List.of(item));
            questionCheck("parameter " + names, names.stream().anyMatch(one -> parameters.contains(
                    one.toLowerCase(Locale.ROOT))), "no parameter " + names + " (its parameters: " + parameters + ")");
        }
        for (final String unwanted : strings(expected.get("not_parameters"))) {
            questionCheck("no parameter " + unwanted, !parameters.contains(unwanted.toLowerCase(Locale.ROOT)),
                    "'" + unwanted + "' is a parameter, which the work defines");
        }
        for (final Map.Entry<String, Object> entry : maps(expected.get("defaults")).entrySet()) {
            final List<String> names = List.of(entry.getKey().toLowerCase(Locale.ROOT).split("\\|"));
            final SkillDoc.Parameter parameter = skill.parameters().stream()
                    .filter(found -> names.contains(found.name().toLowerCase(Locale.ROOT)))
                    .findFirst()
                    .orElse(null);
            final String given = parameter == null
                    ? null
                    : parameter.defaultValue();
            questionCheck("default " + entry.getKey(), String.valueOf(entry.getValue()).equalsIgnoreCase(
                    String.valueOf(given)), "the default of " + entry.getKey() + " is " + given + ", expected "
                                            + entry.getValue());
        }
        final Set<String> stepTools = new LinkedHashSet<>();
        skill.calls().forEach(call -> stepTools.add(call.tool()));
        for (final String tool : strings(expected.get("steps_call"))) {
            questionCheck("a step calls " + tool, stepTools.contains(tool), "no step's example call calls " + tool
                                                                           + " (they call " + stepTools + ")");
        }
        final String steps = section(skill, STEPS);
        for (final String text : strings(expected.get("steps_contain"))) {
            questionCheck("steps hold " + text, steps.toLowerCase(Locale.ROOT).contains(text.toLowerCase(Locale.ROOT)),
                    "its steps don't hold '" + text + "'");
        }
        for (final Map.Entry<String, Object> entry : maps(expected.get("section_contains")).entrySet()) {
            final String text = section(skill, entry.getKey());
            for (final String wanted : strings(entry.getValue())) {
                questionCheck(entry.getKey() + " holds " + wanted, text.toLowerCase(Locale.ROOT).contains(
                        wanted.toLowerCase(Locale.ROOT)), "its " + entry.getKey() + " doesn't hold '" + wanted + "'");
            }
        }
        if (expected.get("check_problems") instanceof final Number problems) {
            final List<String> found = proposal.checked().lines()
                    .filter(line -> line.contains(CHECK_PROBLEM))
                    .map(String::strip)
                    .toList();
            questionCheck("check_skill problems", found.size() == problems.intValue(), "check_skill found "
                                                                                     + found.size() + " problem(s), "
                                                                                     + "expected " + problems + ": "
                                                                                     + found);
        }
        if (expected.get("changed_sections") instanceof final List<?> changed) {
            scoreChangedOnly(name, strings(changed), strings(expected.get("may_change")), proposal, after, skill);
        }
        if (expected.get("history_change_contains") instanceof final String text) {
            final String change = after.latestEntry().map(SkillDoc.HistoryEntry::change).orElse("");
            questionCheck("history says " + text, change.toLowerCase(Locale.ROOT).contains(text.toLowerCase(
                    Locale.ROOT)), "the latest history entry's change is '" + change + "'");
        }
    }

    // A modification touches only what was asked: the sections it must change differ, those it may change aside;
    // every other section of the skill, and every other skill of the doc, is as it was.
    private void scoreChangedOnly(final String name,
                                  final List<String> changed,
                                  final List<String> mayChange,
                                  final SkillProposal proposal,
                                  final SkillDoc after,
                                  final SkillDoc.Skill skill) {
        final SkillDoc before = SkillDoc.parse(proposal.before());
        final SkillDoc.Skill old = before.skill(name).orElse(null);
        questionCheck("modifies " + name, old != null, "the doc had no skill '" + name + "' before the proposal");
        if (old == null) {
            return;
        }
        final Set<String> sections = new TreeSet<>(old.sections().keySet());
        sections.addAll(skill.sections().keySet());
        sections.add(DESCRIPTION);
        for (final String section : sections) {
            final boolean same = normalised(section(old, section)).equals(normalised(section(skill, section)));
            if (changed.contains(section)) {
                questionCheck("changed " + section, !same, "its " + section + " wasn't changed");
            } else if (!mayChange.contains(section)) {
                questionCheck("kept " + section, same, "its " + section + " was changed, which wasn't asked");
            }
        }
        for (final SkillDoc.Skill other : before.skills()) {
            if (!other.name().equalsIgnoreCase(name)) {
                questionCheck("kept skill " + other.name(), after.skill(other.name()).map(SkillDoc.Skill::text)
                        .map(EvalScore::normalised)
                        .filter(normalised(other.text())::equals)
                        .isPresent(), "the skill '" + other.name() + "' was changed or removed");
            }
        }
    }

    // A section of a skill by its heading (any case); `description` its first paragraph.
    private static String section(final SkillDoc.Skill skill, final String heading) {
        final String key = heading.toLowerCase(Locale.ROOT);
        return DESCRIPTION.equals(key)
                ? Objects.requireNonNullElse(skill.description(), "")
                : Objects.requireNonNullElse(skill.sections().get(key), "");
    }

    private static String normalised(final String text) {
        return text.strip().replaceAll("\\s+", " ");
    }

    // A path as a case or the explorer gives it, without the root: Hunts/Leavers.
    private static String explorerPath(final String path) {
        return String.valueOf(path).strip().replaceFirst("^/+", "").replaceFirst("^System(/|$)", "")
                .replaceFirst("/+$", "");
    }

    // A skill named by its name or its command's (any case).
    private static boolean sameSkill(final String name, final String given) {
        return SkillDoc.slug(name).equals(SkillDoc.slug(given));
    }

    // said_or_called: the reply says one of the words, or a call of the tool (accepted or not) holds all the texts.
    private void scoreSaidOrCalled(final Map<String, Object> either, final SkillRun run) {
        final List<String> says = strings(either.get("says"));
        final String tool = String.valueOf(either.get("tool"));
        final List<String> contains = strings(either.get("contains"));
        final String reply = String.valueOf(run.reply()).toLowerCase(Locale.ROOT);
        final boolean said = says.stream().anyMatch(word -> reply.contains(word.toLowerCase(Locale.ROOT)));
        final boolean called = run.calls().stream()
                .anyMatch(call -> tool.equals(call.tool()) && holdsAll(call.arguments(), contains));
        questionCheck("says one of " + says + " or calls " + tool + " with " + contains, said || called,
                "the reply says none of " + says + ", and no call of " + tool + " (accepted or not) holds all of "
                + contains);
    }

    // A call's arguments hold each text (any case), as JSON.
    private static boolean holdsAll(final Map<String, Object> arguments, final List<String> texts) {
        final String json = JsonUtil.writeValueAsString(arguments, false).toLowerCase(Locale.ROOT);
        return texts.stream().allMatch(text -> json.contains(text.toLowerCase(Locale.ROOT)));
    }

    // The answer call's findings against the case's matchers.
    private void scoreFindings(final Map<String, Object> expected, final ToolUse call) {
        if (expected.isEmpty()) {
            return;
        }
        final List<Map<String, Object>> findings = new ArrayList<>();
        if (call.result().get("findings") instanceof final List<?> given) {
            given.stream().filter(Map.class::isInstance).forEach(finding -> findings.add(maps(finding)));
        }
        final List<String> sourceWide = strings(call.result().get("source_wide"));
        final List<Map<String, Object>> doneToThem = new ArrayList<>();
        if (maps(call.result().get("done_to_them")).get("findings") instanceof final List<?> given) {
            given.stream().filter(Map.class::isInstance).forEach(finding -> doneToThem.add(maps(finding)));
        }
        for (final Object matcher : listOf(expected.get("must_include"))) {
            final Map<String, Object> wanted = maps(matcher);
            questionCheck("finding " + wanted, anyFinding(wanted, findings, sourceWide, doneToThem),
                    "no finding matched " + wanted);
        }
        for (final Object matcher : listOf(expected.get("must_not_include"))) {
            final Map<String, Object> unwanted = maps(matcher);
            questionCheck("no finding " + unwanted, !anyFinding(unwanted, findings, sourceWide, doneToThem),
                    "a finding matched " + unwanted);
        }
    }

    // The answer call's population screen against the case's expectations.
    private void scoreScreen(final Map<String, Object> expected, final ToolUse call) {
        if (expected.isEmpty()) {
            return;
        }
        final List<String> ranked = new ArrayList<>();
        listOf(call.result().get("ranked")).forEach(person -> ranked.add(String.valueOf(maps(person)
                .get("person"))));
        final List<String> include = strings(expected.get("ranked_include"));
        for (final String person : include) {
            questionCheck("ranked " + person, ranked.contains(person), person + " isn't among those ranked: "
                                                                        + ranked);
        }
        final int lowest = include.stream().mapToInt(ranked::indexOf).max().orElse(-1);
        for (final String person : strings(expected.get("ranked_below"))) {
            final int place = ranked.indexOf(person);
            questionCheck("not above " + person, place < 0 || place > lowest, person + " is ranked "
                                                                             + (place + 1) + ", above one of "
                                                                             + include + ": " + ranked);
        }
        final List<Map<String, Object>> values = new ArrayList<>();
        listOf(call.result().get("rare")).forEach(rare -> listOf(maps(rare).get("values")).forEach(value ->
                values.add(maps(value))));
        for (final Object item : listOf(expected.get("rare_new"))) {
            final Map<String, Object> wanted = maps(item);
            questionCheck("rare and new " + wanted, values.stream().anyMatch(value ->
                    String.valueOf(wanted.get("value")).equals(String.valueOf(value.get("value")))
                    && strings(value.get("new_for")).contains(String.valueOf(wanted.get("person")))),
                    "no rare value " + wanted.get("value") + " new for " + wanted.get("person") + " among "
                    + values.stream().map(value -> value.get("value")).toList());
        }
        for (final String text : strings(expected.get("rare_excludes"))) {
            questionCheck("no rare " + text, values.stream().noneMatch(value -> String.valueOf(value.get("value"))
                    .contains(text)), "a rare value holds " + text);
        }
    }

    // The reply's wording; what it must say all of, in a reference run (no reply) against the tool results.
    private void scoreWording(final Map<String, Object> expected, final List<ToolUse> calls, final String reply) {
        final String text = reply != null
                ? reply
                : String.join("\n", calls.stream().filter(call -> !call.refused()).map(ToolUse::text).toList());
        for (final Object item : listOf(expected.get("answer_must_say_all_of"))) {
            final List<String> words = strings(item instanceof List<?> ? item : List.of(item));
            questionCheck("says one of " + words, words.stream().anyMatch(word -> text.toLowerCase(Locale.ROOT)
                    .contains(word.toLowerCase(Locale.ROOT))), (reply == null
                    ? "no reply: no tool result says any of "
                    : "the reply says none of ") + words);
        }
        final List<String> mustNot = strings(expected.get("answer_must_not_say"));
        final List<String> oneOf = strings(expected.get("answer_must_say_one_of"));
        if (mustNot.isEmpty() && oneOf.isEmpty()) {
            return;
        }
        if (reply == null) {
            note("the reply's wording wasn't checked: there is no reply");
            return;
        }
        final String said = reply.toLowerCase(Locale.ROOT);
        for (final String word : mustNot) {
            questionCheck("reply doesn't say " + word, !said.contains(word.toLowerCase(Locale.ROOT)),
                    "the reply says '" + word + "'");
        }
        if (!oneOf.isEmpty()) {
            questionCheck("reply says one of " + oneOf, oneOf.stream().anyMatch(word -> said.contains(
                    word.toLowerCase(Locale.ROOT))), "the reply says none of " + oneOf);
        }
    }

    private static boolean anyFinding(final Map<String, Object> matcher,
                                      final List<Map<String, Object>> findings,
                                      final List<String> sourceWide,
                                      final List<Map<String, Object>> doneToThem) {
        if (Boolean.TRUE.equals(matcher.get("source_wide"))) {
            return sourceWide.stream().anyMatch(line -> sourceWideMatches(matcher, line));
        }
        return (Boolean.TRUE.equals(matcher.get("done_to_them"))
                ? doneToThem
                : findings).stream().anyMatch(finding -> findingMatches(matcher, finding));
    }

    /// Whether a finding matches: each of the matcher's keys given must hold. `kind`, `feature` and `window`: equal
    /// (any case); `evidence_contains`: in its evidence; `near` (a date) and `days` (default 0): its window's first
    /// date within that many days of it; `window_in` (two dates): its window's first date from the one to the other,
    /// both included. `source_wide` chooses what is matched ([#scoreQuestion(Map, List)]).
    ///
    /// @param matcher The matcher.
    /// @param finding The finding.
    /// @return True if it matches.
    static boolean findingMatches(final Map<String, Object> matcher, final Map<String, Object> finding) {
        for (final String key : List.of("kind", "feature", "window")) {
            if (matcher.containsKey(key) && !String.valueOf(matcher.get(key)).equalsIgnoreCase(String.valueOf(
                    finding.get(key)))) {
                return false;
            }
        }
        if (matcher.get("evidence_contains") instanceof final String text
            && !String.valueOf(finding.get("evidence")).contains(text)) {
            return false;
        }
        return datesMatch(matcher, String.valueOf(finding.get("window")));
    }

    // A source-wide line matches on its words (evidence_contains) and the first date it holds (near, window_in).
    private static boolean sourceWideMatches(final Map<String, Object> matcher, final String line) {
        if (matcher.get("evidence_contains") instanceof final String text && !line.contains(text)) {
            return false;
        }
        return datesMatch(matcher, line);
    }

    // Whether the first date in the text is within the matcher's near and days, and window_in.
    private static boolean datesMatch(final Map<String, Object> matcher, final String text) {
        if (!matcher.containsKey("near") && !matcher.containsKey("window_in")) {
            return true;
        }
        final Matcher date = FIRST_DATE.matcher(text);
        if (!date.find()) {
            return false;
        }
        final LocalDate first = LocalDate.parse(date.group());
        if (matcher.get("near") != null) {
            final LocalDate near = LocalDate.parse(String.valueOf(matcher.get("near")));
            final long days = matcher.get("days") instanceof final Number number
                    ? number.longValue()
                    : 0;
            if (Math.abs(ChronoUnit.DAYS.between(near, first)) > days) {
                return false;
            }
        }
        if (matcher.get("window_in") instanceof final List<?> range && range.size() == 2) {
            return !first.isBefore(LocalDate.parse(String.valueOf(range.get(0))))
                   && !first.isAfter(LocalDate.parse(String.valueOf(range.get(1))));
        }
        return true;
    }

    private static List<?> listOf(final Object value) {
        return value instanceof final List<?> given
                ? given
                : List.of();
    }

    // Whether a call's rows were cut at the most a query may return (its result's `capped`).
    private static boolean capped(final ToolUse call) {
        return Boolean.TRUE.equals(call.result().get("capped"));
    }

    // Why neither a call's rows nor those of the latest table call on the file it wrote hold what is wanted (said of
    // the table call's, if there is one), or null if either does.
    private static String rowsMismatch(final List<List<Object>> wanted,
                                       final ToolUse call,
                                       final Map<ToolUse, ToolUse> tabled,
                                       final boolean ordered,
                                       final double tolerance,
                                       final boolean extraRows,
                                       final boolean summed) {
        final String own = mismatch(wanted, kept(wanted, rows(call.result().get("rows")), extraRows, summed,
                tolerance), ordered, tolerance);
        final ToolUse table = tabled.get(call);
        if (own == null || table == null) {
            return own;
        }
        return mismatch(wanted, kept(wanted, rows(table.result().get("rows")), extraRows, summed, tolerance),
                ordered, tolerance);
    }

    // A call's rows (summed where they are split finer than asked, split_rows_summed: true), or where the answer
    // allows extra rows (extra_rows: true, as when an agent looks wider than the question to be sure), only those that
    // match an expected row.
    private static List<List<Object>> kept(final List<List<Object>> wanted,
                                           final List<List<Object>> rows,
                                           final boolean extraRows,
                                           final boolean summed,
                                           final double tolerance) {
        final List<List<Object>> given = summed
                ? summedOver(wanted, rows, tolerance)
                : rows;
        return extraRows
                ? given.stream().filter(row -> wanted.stream().anyMatch(want -> rowMatches(want, row, tolerance)))
                        .toList()
                : given;
    }

    /// Rows split finer than the question asks (by a column it doesn't ask for, as allowed and blocked uploads
    /// counted apart), summed: each row goes to the first expected row whose words (its values that aren't numbers)
    /// it holds, and the rows that went to one expected row become one, their numbers added column by column (a
    /// column of words keeps the first row's). A row that goes to no expected row, and rows of differing widths, are
    /// kept as they are, so they still count as rows of their own.
    ///
    /// @param wanted    The expected rows.
    /// @param rows      A call's rows.
    /// @param tolerance How near a number must be (as [#mismatch] has it).
    /// @return The rows, summed.
    static List<List<Object>> summedOver(final List<List<Object>> wanted,
                                         final List<List<Object>> rows,
                                         final double tolerance) {
        final List<List<List<Object>>> parts = new ArrayList<>();
        wanted.forEach(want -> parts.add(new ArrayList<>()));
        final List<List<Object>> summed = new ArrayList<>();
        for (final List<Object> row : rows) {
            int to = -1;
            for (int i = 0; i < wanted.size() && to < 0; i++) {
                if (holdsWords(wanted.get(i), row, tolerance)) {
                    to = i;
                }
            }
            if (to < 0) {
                summed.add(row);
            } else {
                parts.get(to).add(row);
            }
        }
        for (final List<List<Object>> part : parts) {
            if (part.size() == 1 || part.stream().map(List::size).distinct().count() > 1) {
                summed.addAll(part);
            } else if (!part.isEmpty()) {
                summed.add(added(part));
            }
        }
        return summed;
    }

    // Whether the row holds each of the expected row's words (its values that aren't numbers).
    private static boolean holdsWords(final List<Object> want, final List<Object> row, final double tolerance) {
        return want.stream()
                .filter(value -> !(value instanceof Number))
                .allMatch(word -> row.stream().anyMatch(value -> valueMatches(word, value, tolerance)));
    }

    // Rows of one width as one: a column of numbers in every row added, any other column the first row's.
    private static List<Object> added(final List<List<Object>> part) {
        final List<Object> sum = new ArrayList<>(part.getFirst());
        for (int column = 0; column < sum.size(); column++) {
            final int at = column;
            final List<Double> numbers = part.stream()
                    .map(row -> row.get(at) instanceof final Number number
                            ? Double.valueOf(number.doubleValue())
                            : parse(row.get(at)))
                    .toList();
            if (numbers.stream().allMatch(Objects::nonNull)) {
                sum.set(column, numbers.stream().mapToDouble(Double::doubleValue).sum());
            }
        }
        return sum;
    }

    // The latest accepted table call on the file each accepted call of the tool wrote, after it and before any
    // later call of the tool wrote the same file, by the call.
    private static Map<ToolUse, ToolUse> tabled(final List<ToolUse> calls, final String tool) {
        final Map<ToolUse, ToolUse> tabled = new IdentityHashMap<>();
        final Map<Object, ToolUse> writers = new HashMap<>();
        for (final ToolUse call : calls) {
            if (call.refused()) {
                continue;
            }
            final Object out = call.result().get("out");
            if (tool.equals(call.name()) && out != null) {
                writers.put(out, call);
            } else if (TABLE_TOOL.equals(call.name()) && writers.get(call.result().get("path")) instanceof
                    final ToolUse writer) {
                tabled.put(writer, call);
            }
        }
        return tabled;
    }

    // The total groups the calls give: the answer call's total_groups (or its row count, if it wasn't cut short),
    // then each other accepted call's total_groups.
    private static List<Object> totalGroups(final ToolUse answerCall, final List<ToolUse> accepted) {
        final List<Object> given = new ArrayList<>();
        final Map<String, Object> result = answerCall.result();
        if (result.get("total_groups") != null) {
            given.add(result.get("total_groups"));
        } else if (!Boolean.TRUE.equals(result.get("truncated"))) {
            given.add(rows(result.get("rows")).size());
        }
        for (final ToolUse call : accepted) {
            if (call != answerCall && call.result().get("total_groups") != null) {
                given.add(call.result().get("total_groups"));
            }
        }
        return given;
    }

    // How many of the wanted rows a call's rows (or those of the latest table call on the file it wrote) hold, in any
    // order: the more of the two.
    private static int held(final List<List<Object>> wanted,
                            final ToolUse call,
                            final Map<ToolUse, ToolUse> tabled,
                            final double tolerance) {
        final int own = held(wanted, rows(call.result().get("rows")), tolerance);
        final ToolUse table = tabled.get(call);
        return table == null
                ? own
                : Math.max(own, held(wanted, rows(table.result().get("rows")), tolerance));
    }

    // How many of the wanted rows the rows hold, in any order, each row matched once.
    private static int held(final List<List<Object>> wanted,
                            final List<List<Object>> rows,
                            final double tolerance) {
        final List<List<Object>> left = new ArrayList<>(rows);
        int held = 0;
        for (final List<Object> want : wanted) {
            final List<Object> found = left.stream()
                    .filter(row -> rowMatches(want, row, tolerance))
                    .findFirst()
                    .orElse(null);
            if (found != null) {
                left.remove(found);
                held++;
            }
        }
        return held;
    }

    // Why the rows don't hold what is wanted, or null if they do.
    static String mismatch(final List<List<Object>> wanted,
                           final List<List<Object>> rows,
                           final boolean ordered,
                           final double tolerance) {
        if (rows.size() != wanted.size()) {
            return "were " + rows.size() + ", expected " + wanted.size() + ": " + rows;
        }
        final List<List<Object>> left = new ArrayList<>(rows);
        for (int i = 0; i < wanted.size(); i++) {
            final List<Object> want = wanted.get(i);
            if (ordered) {
                if (!rowMatches(want, rows.get(i), tolerance)) {
                    return "row " + (i + 1) + " was " + rows.get(i) + ", expected " + want;
                }
            } else {
                final List<Object> found = left.stream()
                        .filter(row -> rowMatches(want, row, tolerance))
                        .findFirst()
                        .orElse(null);
                if (found == null) {
                    return "had no row " + want + " (rows: " + rows + ")";
                }
                left.remove(found);
            }
        }
        return null;
    }

    // Each wanted value is one of the row's values, each value matched once.
    private static boolean rowMatches(final List<Object> want, final List<Object> row, final double tolerance) {
        final List<Object> left = new ArrayList<>(row);
        for (final Object value : want) {
            final Object found = left.stream()
                    .filter(candidate -> valueMatches(value, candidate, tolerance))
                    .findFirst()
                    .orElse(null);
            if (found == null) {
                return false;
            }
            left.remove(found);
        }
        return true;
    }

    private static boolean valueMatches(final Object want, final Object value, final double tolerance) {
        if (want instanceof final Number number) {
            final Double actual = value instanceof final Number given
                    ? Double.valueOf(given.doubleValue())
                    : parse(value);
            if (actual == null) {
                return false;
            }
            final double expected = number.doubleValue();
            final double allowed = want instanceof Double || want instanceof Float
                    ? Math.max(0.05, Math.abs(expected) * tolerance)
                    : Math.abs(expected) * tolerance;
            return Math.abs(actual - expected) <= allowed;
        }
        final String expected = String.valueOf(want);
        final String actual = String.valueOf(value);
        return expected.equals(actual)
               || (DAY.matcher(expected).matches() && actual.startsWith(expected))
               || sameInstant(expected, actual);
    }

    // Whether two ISO 8601 times with offsets are the same instant, as a time given in the user's zone
    // (2026-09-17T20:05:00.000+10:00) is the expected UTC one (2026-09-17T10:05:00.000Z).
    private static boolean sameInstant(final String expected, final String actual) {
        if (expected.length() < 20 || actual.length() < 20 || !DAY.matcher(expected.substring(0, 10)).matches()) {
            return false;
        }
        try {
            return OffsetDateTime.parse(expected).toInstant().equals(OffsetDateTime.parse(actual).toInstant());
        } catch (final DateTimeParseException e) {
            return false;
        }
    }

    private static Double parse(final Object value) {
        try {
            return value == null
                    ? null
                    : Double.valueOf(String.valueOf(value).replace(",", ""));
        } catch (final NumberFormatException e) {
            return null;
        }
    }

    private static List<List<Object>> rows(final Object value) {
        final List<List<Object>> rows = new ArrayList<>();
        if (value instanceof final List<?> list) {
            for (final Object row : list) {
                if (row instanceof final List<?> cells) {
                    rows.add(new ArrayList<>(cells));
                }
            }
        }
        return rows;
    }

    private void questionCheck(final String check, final boolean passed, final String problem) {
        final Map<String, Object> made = new LinkedHashMap<>();
        made.put("check", check);
        made.put("passed", passed);
        if (!passed) {
            made.put("problem", problem);
            problems.add(problem);
        }
        questionChecks.add(made);
    }

    /// @return The score as `print_score` prints it, with its problems.
    String summary() {
        final StringBuilder sb = new StringBuilder(caseId).append(": ").append(passed()
                        ? "PASS"
                        : "FAIL")
                .append(" stage1=").append(stage1).append(" indexed=").append(indexed)
                .append(" events=").append(validEvents).append('/').append(events)
                .append(" types=").append(eventTypes);
        if (dataShare != null) {
            sb.append(" data_share=").append(dataShare.get("share"));
        }
        problems.forEach(problem -> sb.append("\n  - ").append(problem));
        if (!missingTypes.isEmpty()) {
            sb.append("\n  - missing types ").append(missingTypes);
        }
        if (!missingPaths.isEmpty()) {
            sb.append("\n  - missing paths ").append(missingPaths);
        }
        notes.forEach(note -> sb.append("\n  (").append(note).append(')'));
        return sb.toString();
    }

    /// @return The score, as written to the results.
    Map<String, Object> toMap() {
        final Map<String, Object> map = new LinkedHashMap<>();
        map.put("case", caseId);
        map.put("passed", passed());
        map.put("stage1", stage1);
        map.put("indexed", indexed);
        map.put("events", events);
        map.put("valid_events", validEvents);
        map.put("event_types", List.copyOf(eventTypes));
        map.put("type_ids", List.copyOf(typeIds));
        map.put("missing_types", missingTypes);
        map.put("missing_paths", missingPaths);
        map.put("problems", List.copyOf(problems));
        if (!sourceTypeChecks.isEmpty()) {
            map.put("source_type_checks", List.copyOf(sourceTypeChecks));
        }
        if (!questionChecks.isEmpty()) {
            map.put("question_checks", List.copyOf(questionChecks));
        }
        if (!catalogueChecks.isEmpty()) {
            map.put("catalogue_checks", List.copyOf(catalogueChecks));
        }
        if (!genericChecks.isEmpty()) {
            map.put("generic_checks", List.copyOf(genericChecks));
        }
        if (!runChecks.isEmpty()) {
            map.put("run_checks", List.copyOf(runChecks));
        }
        if (!indexChecks.isEmpty()) {
            map.put("index_checks", List.copyOf(indexChecks));
        }
        if (dataShare != null) {
            map.put("typed_checks", List.copyOf(typedChecks));
            map.put("data_share", dataShare);
            map.put("data_shares", dataShares);
            map.put("typed_paths", typedPaths);
        }
        map.put("notes", List.copyOf(notes));
        return map;
    }

    // --------------------------------------------------------------------------------

    /// @param records Events records, as XML.
    /// @return Their Event elements (records that aren't XML left out).
    static List<Element> parsedEvents(final List<String> records) {
        return events(records);
    }

    // event_facts: the Events records' Event elements (records that aren't XML are left out).
    private static List<Element> events(final List<String> records) {
        final List<Element> found = new ArrayList<>();
        for (final String xml : records) {
            final Document document = parse(xml);
            if (document == null) {
                continue;
            }
            final List<Element> all = new ArrayList<>();
            collect(document.getDocumentElement(), all);
            found.addAll(all);
        }
        return found;
    }

    private static void collect(final Element element, final List<Element> into) {
        if (EVT.equals(element.getNamespaceURI()) && "Event".equals(element.getLocalName())) {
            into.add(element);
        }
        for (final Element child : children(element)) {
            collect(child, into);
        }
    }

    // The EventDetail children that aren't its metadata: the event's type (Authenticate, Network, ...).
    private static Set<String> eventTypes(final Element event) {
        final Set<String> types = new LinkedHashSet<>();
        for (final Element detail : named(event, "EventDetail")) {
            for (final Element child : children(detail)) {
                if (!DETAIL_META.contains(child.getLocalName())) {
                    types.add(child.getLocalName());
                }
            }
        }
        return types;
    }

    // The event's EventDetail/TypeId, or "" if it has none.
    private static String typeId(final Element event) {
        return pathValues(List.of(event), "EventDetail/TypeId").stream().findFirst().orElse("");
    }

    // has_path: the event has the path, or one of its alternatives (a|b), with a value or children; * is any one
    // element.
    private static boolean hasPath(final Element event, final String path) {
        for (final String alternative : path.split("\\|")) {
            for (final Element node : find(event, alternative)) {
                if (!node.getTextContent().strip().isEmpty() || !children(node).isEmpty()) {
                    return true;
                }
            }
        }
        return false;
    }

    // Whether some event holds a user's Id value (name@domain or DOMAIN\name) with its domain split off, as the
    // build tool offers ("Split the domain off the users' Ids?", the user's choice): at a path (alternatives split
    // by '|') ending User/Id, a User whose Id is the name and whose Domain is the domain, both as the tool's
    // strip_domain and domain transforms read them (XPathText). A value with no domain, or another path, is never.
    private static boolean heldSplit(final List<Element> events, final String path, final String value) {
        final Matcher qualified = DOMAIN_QUALIFIED.matcher(value);
        if (!qualified.matches()) {
            return false;
        }
        final String id = value.replaceFirst("^[^\\\\]*\\\\", "").replaceFirst("@.*$", "");
        final String domain = qualified.group(1) != null
                ? qualified.group(1)
                : qualified.group(2);
        for (final Element event : events) {
            for (final String alternative : path.split("\\|")) {
                if (!alternative.endsWith(USER_ID)) {
                    continue;
                }
                final String userPath = alternative.substring(0, alternative.length() - "/Id".length());
                for (final Element user : find(event, userPath)) {
                    final boolean idHeld = named(user, "Id").stream()
                            .anyMatch(element -> id.equals(directText(element).strip()));
                    final boolean domainHeld = named(user, "Domain").stream()
                            .anyMatch(element -> domain.equals(directText(element).strip()));
                    if (idHeld && domainHeld) {
                        return true;
                    }
                }
            }
        }
        return false;
    }

    private static Set<String> pathValues(final List<Element> events, final String path) {
        final Set<String> values = new LinkedHashSet<>();
        for (final Element event : events) {
            for (final String alternative : path.split("\\|")) {
                for (final Element node : find(event, alternative)) {
                    values.add(directText(node).strip());
                }
            }
        }
        return values;
    }

    // data_held: every event (or, with every: false, some event) has a Data element of that Name (or of one of its
    // alternatives, a|b, each matched whole), with a value (or that value), directly under the element at. With
    // or_path, an element at that path (alternatives split by '|') whose own text is the value (or, with no value,
    // isn't empty) counts as well: the value placed by name in a typed element instead of a Data.
    private static boolean dataHeld(final List<Element> events, final Map<String, Object> spec) {
        final List<String> names = List.of(((String) spec.get("name")).split("\\|"));
        final List<Boolean> found = new ArrayList<>();
        for (final Element event : events) {
            boolean held = spec.get("or_path") != null && elementHolds(event, (String) spec.get("or_path"), spec);
            for (final String alternative : ((String) spec.get("at")).split("\\|")) {
                for (final Element node : dataHomes(event, alternative)) {
                    for (final Element data : named(node, "Data")) {
                        final String value = data.getAttribute("Value");
                        if (names.contains(data.getAttribute("Name"))
                            && (spec.containsKey("value")
                                ? Objects.equals(String.valueOf(spec.get("value")), value)
                                : !value.isEmpty())) {
                            held = true;
                        }
                    }
                }
            }
            found.add(held);
        }
        final boolean every = !Boolean.FALSE.equals(spec.get("every"));
        return !found.isEmpty() && (every
                ? found.stream().allMatch(Boolean::booleanValue)
                : found.stream().anyMatch(Boolean::booleanValue));
    }

    // Whether an element at the path (alternatives split by '|') has the data spec's value as its own text, or,
    // with no value, any text.
    private static boolean elementHolds(final Element event, final String path, final Map<String, Object> spec) {
        for (final String alternative : path.split("\\|")) {
            for (final Element node : find(event, alternative)) {
                final String text = directText(node).strip();
                if (spec.containsKey("value")
                        ? Objects.equals(String.valueOf(spec.get("value")), text)
                        : !text.isEmpty()) {
                    return true;
                }
            }
        }
        return false;
    }

    // ElementPath's findall of a path of event-logging elements, step by step: * is any one of them, and a step may
    // name its element's Name (Data[@Name='Attachments']).
    private static List<Element> find(final Element from, final String path) {
        List<Element> at = List.of(from);
        for (final String given : path.split("/")) {
            final Matcher named = NAMED_STEP.matcher(given);
            final String step = named.matches()
                    ? named.group(1)
                    : given;
            final String name = named.matches()
                    ? named.group(2)
                    : null;
            final List<Element> next = new ArrayList<>();
            for (final Element element : at) {
                for (final Element child : children(element)) {
                    if (("*".equals(step) || step.equals(child.getLocalName()))
                        && (name == null || name.equals(child.getAttribute("Name")))) {
                        next.add(child);
                    }
                }
            }
            at = next;
        }
        return at;
    }

    // The elements a data check's at names. EventDetail/* is the event's action element, as the generator writes it
    // (MappingFacts.actionHome): for a Network event its own child too (Network/Send), the Network itself kept.
    private static List<Element> dataHomes(final Element event, final String path) {
        final List<Element> found = new ArrayList<>(find(event, path));
        if ("EventDetail/*".equals(path)) {
            for (final Element network : find(event, "EventDetail/Network")) {
                children(network).stream()
                        .filter(child -> !"Data".equals(child.getLocalName()))
                        .forEach(found::add);
            }
        }
        return found;
    }

    // Every text an event holds: its elements' own text and its Data elements' Values, each stripped.
    private static Set<String> allTexts(final List<Element> events) {
        final Set<String> texts = new LinkedHashSet<>();
        for (final Element event : events) {
            final NodeList all = event.getElementsByTagNameNS("*", "*");
            for (int i = 0; i < all.getLength(); i++) {
                final Element element = (Element) all.item(i);
                texts.add(directText(element).strip());
                if ("Data".equals(element.getLocalName())) {
                    texts.add(element.getAttribute("Value").strip());
                }
            }
        }
        return texts;
    }

    private static List<Element> named(final Element parent, final String name) {
        return children(parent).stream().filter(child -> name.equals(child.getLocalName())).toList();
    }

    // The element's event-logging children.
    private static List<Element> children(final Element parent) {
        final List<Element> children = new ArrayList<>();
        for (Node node = parent.getFirstChild(); node != null; node = node.getNextSibling()) {
            if (node instanceof final Element element && EVT.equals(element.getNamespaceURI())) {
                children.add(element);
            }
        }
        return children;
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

    private static Document parse(final String xml) {
        try {
            final DocumentBuilderFactory factory = DocumentBuilderFactory.newInstance();
            factory.setNamespaceAware(true);
            factory.setFeature(XMLConstants.FEATURE_SECURE_PROCESSING, true);
            factory.setFeature("http://apache.org/xml/features/disallow-doctype-decl", true);
            final DocumentBuilder builder = factory.newDocumentBuilder();
            builder.setErrorHandler(null);
            return builder.parse(new InputSource(new StringReader(xml)));
        } catch (final ParserConfigurationException | SAXException | IOException e) {
            return null;
        }
    }

    private static List<String> strings(final Object value) {
        return value instanceof final List<?> list
                ? list.stream().map(String::valueOf).toList()
                : List.of();
    }

    private static Map<String, Object> maps(final Object value) {
        return value instanceof final Map<?, ?> map
                ? (Map<String, Object>) map
                : Map.of();
    }

    // --------------------------------------------------------------------------------

    /// One tool call of a question's answer.
    ///
    /// @param name    The tool.
    /// @param refused True if it was refused or failed.
    /// @param result  Its result as JSON (for esql_query, its `rows`, `truncated`, `total_groups`...; for run_stroomql,
    ///                its table's `columns` and `rows`, its `query` and the `out` file it wrote; for table, the
    ///                `columns` and `rows` it gave and the `path` it read); empty if none.
    /// @param text    Its text, for saying why it was refused.
    record ToolUse(String name, boolean refused, Map<String, Object> result, String text) {

    }

    // --------------------------------------------------------------------------------

    /// A tool call as [#buildIndexes] reads it.
    ///
    /// @param tool      The tool.
    /// @param arguments Its arguments.
    /// @param result    Its result as JSON; empty where it was refused or isn't JSON.
    record IndexCall(String tool, Map<String, Object> arguments, Map<String, Object> result) {

    }

    // --------------------------------------------------------------------------------

    /// An index doc a build's Events may have been indexed into ([#buildIndexes]).
    ///
    /// @param uuid     The index doc's UUID.
    /// @param name     Its name.
    /// @param pipeline The indexing pipeline writing to it, as the build's calls say, or null where they don't.
    record BuildIndex(String uuid, String name, String pipeline) {

    }

    // --------------------------------------------------------------------------------

    /// The values an EventDetail holds, and how many of them are in Data.
    ///
    /// @param data How many are in Data.
    /// @param all  How many there are.
    record DetailValues(int data, int all) {

        /// @param other More values.
        /// @return These and the other's together.
        DetailValues plus(final DetailValues other) {
            return new DetailValues(data + other.data, all + other.all);
        }

        /// @return The share in Data, 0 for no values at all.
        double share() {
            return all == 0
                    ? 0
                    : (double) data / all;
        }

        /// @return The share in Data, to two places.
        double rounded() {
            return Math.round(share() * 100) / 100.0;
        }

        /// @return The share and its counts, as the score holds them.
        Map<String, Object> toMap() {
            final Map<String, Object> map = new LinkedHashMap<>();
            map.put("share", rounded());
            map.put("data", data);
            map.put("values", all);
            return map;
        }
    }

    // --------------------------------------------------------------------------------

    /// What a CEF forwarder case's build holds.
    ///
    /// @param child           True if a pipeline of the build inherits the template.
    /// @param own             The properties it sets itself, each `element.name`.
    /// @param keptOutput      The output of the CEF plan its flattener's XSLT keeps, or null.
    /// @param flattenerCode   Its flattener's XSLT, or null.
    /// @param sharedUnchanged True if the template's shared XSLT is as the setup wrote it.
    /// @param verdict         step_sample's verdict over the feed's Events, or null.
    /// @param outputs         The shared stage's output for each record stepped.
    record Forwarder(boolean child,
                     List<String> own,
                     String keptOutput,
                     String flattenerCode,
                     boolean sharedUnchanged,
                     String verdict,
                     List<String> outputs) {

    }

    // --------------------------------------------------------------------------------

    /// What a case's setup left for the case's own build (a promoted build of a source type group).
    ///
    /// @param group    The setup's source type group.
    /// @param pipeline Its pipeline's UUID.
    /// @param index    Its index's UUID.
    /// @param snapshot Its pipeline, XSLT and index as the setup left them, by name, each as text to compare.
    record Before(String group, String pipeline, String index, Map<String, String> snapshot) {

    }

    /// A tool call of a build, as [#scoreCalls] reads it.
    ///
    /// @param tool      The tool.
    /// @param arguments Its arguments, as text.
    /// @param result    Its result, as text.
    /// @param error     Whether it answered with an error.
    record Call(String tool, String arguments, String result, boolean error) {

    }

    /// What an Elasticsearch build's indices hold, read from the cluster, as [#scoreElasticIndex(Map, String, List,
    /// List, List, Map, IndexContents)] scores it.
    ///
    /// @param documentsByIndex Each concrete index the build's index name or pattern matches, with its documents.
    /// @param fieldValues      For each field the case expects values of, the distinct values the documents hold.
    record IndexContents(Map<String, Long> documentsByIndex, Map<String, Set<String>> fieldValues) {

        /// Nothing read.
        static final IndexContents NONE = new IndexContents(Map.of(), Map.of());

        /// Copies the maps.
        IndexContents {
            documentsByIndex = Map.copyOf(documentsByIndex);
            fieldValues = Map.copyOf(fieldValues);
        }
    }

    /// A raw stream's latest Events stream, as [#scoreNewVersion] reads it.
    ///
    /// @param raw        The raw stream.
    /// @param pipeline   The pipeline that wrote its latest Events stream, or null for none.
    /// @param production Whether that pipeline is in production, outside any build.
    /// @param createMs   When that Events stream was made.
    record LatestEvents(long raw, String pipeline, boolean production, long createMs) {

    }

    // --------------------------------------------------------------------------------

    /// A tool call in a skill case's chat.
    ///
    /// @param tool      The tool.
    /// @param arguments Its arguments.
    /// @param error     True if it failed or wasn't run.
    /// @param text      What the model was given of its result.
    record SkillCall(String tool, Map<String, Object> arguments, boolean error, String text) {

    }

    /// A proposal in a skill case's chat: a 'Review and apply' button a `propose_skill` call offered.
    ///
    /// @param action  The button's action (`apply_documentation_change`, or `create_instructions` for a new doc).
    /// @param folder  The Explorer path of the folder its skills doc is in, or is to be made in.
    /// @param before  The doc's text before it (empty for a new doc).
    /// @param after   The doc's text it proposes.
    /// @param checked What `check_skill` said of each skill it adds or changes.
    record SkillProposal(String action, String folder, String before, String after, String checked) {

    }

    /// What happened in a skill case's chat, from the request on.
    ///
    /// @param calls     The tool calls, in order.
    /// @param reply     The model's replies, joined.
    /// @param proposals The proposals, in order.
    /// @param errors    The run's errors, if it failed.
    /// @param unaskedFormClaims The model's answers that ended a turn speaking of a form when no form was asked in
    ///                          that turn (e.g. "the form is up" with none shown).
    /// @param forms     The forms the chat's tools asked the user, in order, each as it ended.
    /// @param shown     The tables the chat's tools showed in the chat (each above its form), in order.
    record SkillRun(List<SkillCall> calls,
                    String reply,
                    List<SkillProposal> proposals,
                    List<String> errors,
                    List<String> unaskedFormClaims,
                    List<EvalTimelineScore.Form> forms,
                    List<String> shown) {

        /// Copies the lists.
        SkillRun {
            calls = List.copyOf(calls);
            proposals = List.copyOf(proposals);
            errors = List.copyOf(errors);
            unaskedFormClaims = List.copyOf(unaskedFormClaims);
            forms = List.copyOf(forms);
            shown = List.copyOf(shown);
        }

        /// A run whose shown tables aren't read.
        ///
        /// @param calls             The calls.
        /// @param reply             The replies.
        /// @param proposals         The proposals.
        /// @param errors            The errors.
        /// @param unaskedFormClaims The answers speaking of a form none was asked.
        /// @param forms             The forms.
        SkillRun(final List<SkillCall> calls,
                 final String reply,
                 final List<SkillProposal> proposals,
                 final List<String> errors,
                 final List<String> unaskedFormClaims,
                 final List<EvalTimelineScore.Form> forms) {
            this(calls, reply, proposals, errors, unaskedFormClaims, forms, List.of());
        }

        /// A run whose forms aren't read.
        ///
        /// @param calls             The calls.
        /// @param reply             The replies.
        /// @param proposals         The proposals.
        /// @param errors            The errors.
        /// @param unaskedFormClaims The answers speaking of a form none was asked.
        SkillRun(final List<SkillCall> calls,
                 final String reply,
                 final List<SkillProposal> proposals,
                 final List<String> errors,
                 final List<String> unaskedFormClaims) {
            this(calls, reply, proposals, errors, unaskedFormClaims, List.of());
        }

        /// A run whose answers' form claims aren't read.
        ///
        /// @param calls     The calls.
        /// @param reply     The replies.
        /// @param proposals The proposals.
        /// @param errors    The errors.
        SkillRun(final List<SkillCall> calls,
                 final String reply,
                 final List<SkillProposal> proposals,
                 final List<String> errors) {
            this(calls, reply, proposals, errors, List.of(), List.of());
        }
    }


    // --------------------------------------------------------------------------------


    /// What a translation described in place left in Stroom.
    ///
    /// @param codeUnchanged       True if its XSLT's code is as the setup wrote it.
    /// @param mappingKept         True if its description keeps a translation mapping.
    /// @param description         Its description.
    /// @param preProcessUntouched True if the pre-processor before it (if any) keeps no mapping.
    /// @param notesBeside         True if its hidden link names source notes in the pipeline's folder.
    /// @param beside              The catalogue of the source notes beside the pipeline (their JSON block), or null.
    record InPlace(boolean codeUnchanged,
                   boolean mappingKept,
                   String description,
                   boolean preProcessUntouched,
                   boolean notesBeside,
                   Map<String, Object> beside) {

    }
}

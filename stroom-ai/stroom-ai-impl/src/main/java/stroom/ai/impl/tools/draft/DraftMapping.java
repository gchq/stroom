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
import stroom.ai.impl.tools.ToolText;
import stroom.ai.impl.tools.catalogue.Catalogue;
import stroom.ai.impl.tools.catalogue.CatalogueOrder;
import stroom.ai.impl.tools.catalogue.EventType;
import stroom.ai.impl.tools.generation.DataNameJoin;
import stroom.ai.impl.tools.generation.DataNames;
import stroom.ai.impl.tools.generation.DataNaming;
import stroom.ai.impl.tools.generation.FieldHomes;
import stroom.ai.impl.tools.generation.KeyValuePairs;
import stroom.ai.impl.tools.generation.PairMap;
import stroom.ai.impl.tools.generation.PairScanner;
import stroom.ai.impl.tools.generation.Pairs;
import stroom.ai.impl.tools.generation.XPathText;
import stroom.ai.impl.tools.generation.ZoneSource;
import stroom.ai.impl.tools.sample.FieldNames;
import stroom.ai.impl.tools.sample.HeldMarkup;
import stroom.ai.impl.tools.sample.HeldText;
import stroom.ai.impl.tools.sample.JsonFieldNames;
import stroom.ai.impl.tools.sample.JsonStringValues;
import stroom.ai.impl.tools.sample.KindFields;
import stroom.ai.impl.tools.sample.Placeholders;
import stroom.ai.impl.tools.sample.PositionalColumns;
import stroom.ai.impl.tools.sample.SampleProfiler;
import stroom.ai.impl.tools.sample.SampleTexts;
import stroom.ai.impl.tools.sample.SplitterDryRun;
import stroom.ai.impl.tools.sample.SplitterSpec;
import stroom.ai.impl.tools.sample.StroomInput;
import stroom.ai.impl.tools.sample.SyslogHeaders;
import stroom.ai.impl.tools.sample.TimePatterns;
import stroom.ai.impl.tools.sample.ToolJson;
import stroom.ai.impl.tools.sample.UnreadItems;
import stroom.ai.impl.tools.sample.XmlFields;
import stroom.ai.impl.tools.sample.XmlTree;
import stroom.ai.impl.workspace.SafePattern;
import stroom.util.shared.NullSafe;

import java.util.ArrayList;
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
import java.util.TreeMap;
import java.util.function.Function;
import java.util.function.Predicate;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Collectors;

/// A starting translation mapping, drafted from the sample.
///
/// A model asked to write a mapping from nothing tends to send back the field inventory instead. The draft gives it
/// a valid mapping to edit: the input kind from the profile, the obvious event-logging homes for fields by name
/// (time, host, addresses, ports, user, event type, message: [FieldHomes]), one rule per kind of event the naming
/// field shows, a text field's key/value pairs read through extract as fields of their own, and every other field
/// carried as Data, with notes on what a person or model must still decide: the action element for each kind of
/// event, the system name and environment, a time zone for naive timestamps. The result is checked like any
/// mapping, so a wrong guess shows up as a problem, not as a silent mistake.
///
/// The draft is the mapping's JSON (maps and lists, as [stroom.ai.impl.tools.generation.TranslationMapping#parse]
/// reads it), so it can be edited before it is validated.
public final class DraftMapping {

    /// What a draft's EventSource/System/Name says until the user names the system.
    public static final String SYSTEM_NAME_PLACEHOLDER = "TODO system name";
    /// What a draft's EventSource/System/Environment says until the user gives it.
    public static final String ENVIRONMENT_PLACEHOLDER = "TODO e.g. Prod";
    /// The Generator a draft writes where neither its records nor the source's name give one.
    public static final String GENERATOR_PLACEHOLDER = "TODO generator";

    private static final Pattern NAMING = ignoringCase("^(event_?type|eventtype|type|event|event_?name|event_?id|"
                                                       + "event_?code|eventid|action|activity|category|subtype|"
                                                       + "sub_?type|operation|op|logid|log_?type|msg_?id|kind|"
                                                       + "result_?type|act|device_?action)$");
    private static final Pattern AUTH = ignoringCase(
            "(login|logon|signin|sign_in|authenticat|logoff|logout|signout|sign_out|password)");
    private static final Pattern LOGOFF = ignoringCase("(logoff|logout|signout|sign_out)");
    private static final Pattern COMMAND = ignoringCase(
            "^(command|cmd|cmd_?line|command_?line|process_?command)$");
    // A kinds field's values past which it is an identifier, not kinds of event: the field's name already says kinds
    // (event id, type, action), so up to 200 (a source can have a hundred event types; a much lower limit drafts e.g. a
    // domain controller's 40 event ids as no kinds at all).
    private static final int MAX_KINDS = 200;
    // How deep JSON held in held JSON is read for keys of its own: JSON text in JSON text in JSON text.
    private static final int MAX_HELD_JSON_LEVELS = 3;
    // The records, or the share of a field's values, holding JSON objects for the field to be read as held JSON (JSON
    // in a few records' messages is still read).
    private static final int HELD_JSON_RECORDS = 3;
    private static final double HELD_JSON_SHARE = 0.05;
    // The record's own id, and how it is told: a name ending in id, a value in nine records in ten, every one
    // different, at least this long; from this many records.
    private static final String EVENT_ID = "EventSource/EventId";
    private static final Pattern ID_NAME = Pattern.compile("(?i:(^|[_.-])(id|uuid|guid))$|[a-z](Id|ID)$");
    private static final double ID_SHARE = 0.9;
    private static final int EVENT_ID_LENGTH = 8;
    private static final int MIN_ID_RECORDS = 3;
    // The most passes over JSON and XML held in each other.
    private static final int MAX_HELD_PASSES = 4;
    // The fewest fields a JSON object holds for the draft to ask if it is a wrapper (wrapper_fields).
    private static final int MIN_WRAPPED_FIELDS = 3;
    // The most wrappers in a chain of them, one inside another.
    private static final int MAX_WRAPPER_LEVELS = 3;
    // The records a naming field's values must each be in one of, a value a record, for it to read as an
    // identifier rather than kinds.
    private static final int EACH_ONCE_RECORDS = 5;
    // Values a kinds field may have without repeating (the limit before it was raised to 200): a sample's excerpt
    // may show each of a few dozen kinds once (e.g. a Windows excerpt's event ids).
    private static final int FEW_KINDS = 64;
    // A field tying records written of one change or action (a correlation id), by generic names.
    private static final Pattern CORRELATION = ignoringCase("(correlation_?id|corr_?id|correlation|op_?correlation_?id|"
                                                            + "activity_?id|transaction_?id)$");
    // A user field's name: who acted, or who (or what account) it was done to, by generic prefixes.
    private static final Pattern USER_FIELD = ignoringCase("(user|user_?name|user_?id|account|account_?name)$");
    private static final Pattern ACTOR = ignoringCase("^(subject|source|src|actor|initiator|caller|requester|acting|"
                                                      + "by(?=_)|s(?=user))");
    private static final Pattern AFFECTED = ignoringCase("^(target|dest|dst|member|object|affected|victim|"
                                                         + "d(?=user))");
    /// The draft's key for the kinds (or the whole sample) where two times could each be the event's: each with
    /// what tells them apart, for the agent to choose from.
    public static final String TIME_CANDIDATES = "time_candidates";
    /// The draft's key for the old/new lists it found: each list's name, keys (`old_key` as drafted),
    /// `by` (`user` where the user's answer set it, `order` where the proposal did: the keys' names, else their
    /// order) and an example item,
    /// for the draft's tool to ask the user which key holds the value before the change.
    public static final String CHANGE_LISTS = "change_lists";
    /// The draft result's chain of JSON objects that may only wrap the source's own fields, each inside the one
    /// before, for the user to say: `chain` (the objects' paths, outermost first),
    /// `chain_holds` (the fields each holds), `object` and `holds` (the outermost's), `fields` (the records'), and
    /// `examples` (a few keys: `field`, `names` (its Name with each choice, the whole chain left out first, then all
    /// but the innermost, and so on, its Name as now last), `below` (the first) and `whole` (the last)).
    public static final String WRAPPER_CANDIDATE = "wrapper_candidate";
    /// The key a drafted time entry carries while its time is one of several the agent must choose from: the
    /// fields, the one drafted first. build_translation_xslt refuses the mapping until it is removed.
    public static final String CHOOSE_FROM = "choose_from";
    // Records holding a time for it to be put to the agent beside another as the event's.
    private static final int CANDIDATE_SHARE = 90;
    private static final String BYTE_ORDER_MARK = String.valueOf((char) 0xFEFF);
    // The rest of a line after a syslog header that may be missing (DraftMapping#optionalHeader): at least one
    // character.
    private static final String SOME_OF_LINE = "([^\\n]+)$";
    // The fields a CEF or LEEF header names each kind of event in, best first: the format's own, so taken before a
    // field whose name only looks like a kind's (e.g. NetScaler's CEF would otherwise be split by act, blocked or
    // not, rather than by its name, APPFW_SQL...).
    private static final List<String> HEADER_KINDS = List.of("cef_name", "cef_signature_id", "leef_event_id");
    /// The draft's key for the variants whose times have no date and no header giving it: `field`, `variant_field`
    /// and `variants` (each variant's time format, e.g. `HH:mm:ss.SSS`), for the user to say where the date comes
    /// from.
    public static final String DATELESS_TIMES = "dateless_times";

    /// The draft's `time_zones` entry, in a fixed order (Map.of's order differs from one run to the next).
    ///
    /// @param examples  Some values of each time read with no zone, by field.
    /// @param zoneNames The zones a field of zone names holds.
    /// @param zoneField That field, or null.
    /// @return The entry.
    static Map<String, Object> timeZones(final Map<String, List<String>> examples,
                                         final List<String> zoneNames,
                                         final String zoneField) {
        final Map<String, Object> entry = new LinkedHashMap<>();
        entry.put("examples", examples);
        entry.put("zone_names", zoneNames);
        if (zoneField != null) {
            entry.put("zone_field", zoneField);
        }
        return entry;
    }

    /// The draft's key for times with no zone or offset: `examples` (some values of each such field, by field) and
    /// `zone_names` (the zones a field of zone names holds), for the user to say the zone the source writes in.
    public static final String TIME_ZONES = "time_zones";
    /// What the notes say of a time with no zone, until the user says which it is.
    public static final String NO_ZONE = "The zone the source writes it in is the user's to say: "
                                          + "draft_translation_mapping asks (time_zone=), and Stroom reads it as UTC "
                                          + "until then.";
    // An epoch time in seconds (ten digits, a fraction allowed) inside a record's key, and the replace that takes it
    // out.
    private static final Pattern KEY_EPOCH = Pattern.compile("(?<![\\d.])\\d{10}(?:\\.\\d{1,9})?(?![\\d])");
    // (XPath's regexes: plain groups, no (?:...).)
    private static final String KEY_EPOCH_REPLACE = "^\\D*(\\d{10}(\\.\\d{1,9})?).*$";
    /// The field the exception a record's stack trace starts with is extracted as.
    public static final String EXCEPTION_FIELD = "exception";
    /// The field its message is extracted as.
    public static final String EXCEPTION_MESSAGE_FIELD = "exception_message";
    // The exception a stack trace starts with (java.lang.IllegalStateException: boom), in XPath's regex dialect,
    // which the extraction runs in; the message to the end of its line.
    private static final String EXCEPTION_REGEX = "^([A-Za-z_$][\\w$]*(?:\\.[A-Za-z_$][\\w$]*)+(?:Exception|Error"
                                                  + "|Throwable))(?::\\s*(.*))?";
    private static final Pattern EXCEPTION = Pattern.compile(EXCEPTION_REGEX);
    // A key=, and a quoted value (its escaped quotes in it): for the keys a line gives more than once.
    private static final Pattern REPEATABLE_KEY = ToolText.re("(?:^|[\\s,;])([A-Za-z_][A-Za-z0-9_.-]*)=");
    private static final Pattern QUOTED_VALUE = ToolText.re("\"(?:\\\\.|[^\"\\\\])*+\"");
    // The info key the keys given more than once in a line are kept under.
    private static final String REPEATED_KEYS = "repeated_keys";
    // The info key the fields whose text is a JSON array are kept under.
    private static final String HELD_ARRAYS = "held_arrays";
    // The profile's key for the field of each record holding the items read as the records (a repeated group).
    private static final String FOR_EACH = "for_each";
    // The profile's key for the enclosing records' own fields, beside an item's: read with `scope: record`.
    private static final String RECORD_FIELDS = "record_fields";
    // The type of a value ending in a JSON object after words of its own.
    private static final String JSON_AFTER_WORDS = "embedded json after prefix";
    // The words and the JSON object a text ends with. No lookahead: the XSLT's regexes have none. The words hold no
    // brace: written as any text (`^(.*?)`), each place tried would take the rest of the text again, quadratic, and
    // Saxon stops at its backtracking limit on JSON cut short at 51 KB. The object starts at the first brace either
    // way.
    static final String JSON_TAIL = "^([^{]*?)\\s*(\\{.*\\})\\s*$";
    // What the JSON after a text's words is read out as: <field>.json.
    private static final String JSON_SUFFIX = ".json";
    // What the words before a text's structure (its pairs, its JSON) are read out as: <field>.text.
    private static final String TEXT_SUFFIX = ".text";
    // The most keys a text's pairs are drafted for.
    private static final int MAX_PAIR_KEYS = 60;
    // The most examples of a text's unread part given.
    private static final int LEFTOVER_SHOWN = 5;
    // The most keys left out of a text's pairs entries named.
    private static final int LEFT_OUT_SHOWN = 8;
    // The most characters of a message holding parts shown as its example.
    private static final int PARTS_EXAMPLE = 80;
    // The type of a value ending in XML after words of its own.
    private static final String XML_AFTER_WORDS = SampleProfiler.EMBEDDED_XML + " after prefix";
    // The XML a text ends with, after words of its own: from the first < opening an element (as
    // SampleProfiler.xmlStart finds it). No lookahead: the XSLT's regexes have none. Before it, text that can't
    // pass a < opening an element (a < before anything else is passed over): written as any text (`^.*?`), each
    // place tried would take the rest of the text again, quadratic, Saxon stopping at its backtracking limit on XML cut
    // short at 51 KB.
    static final String XML_TAIL = "^[^<]*(?:<+[^A-Za-z_?<][^<]*)*<*(<[A-Za-z_?].*>)\\s*$";
    private static final Pattern SOURCE_SIDE = ignoringCase("^(src|source|client|orig|origin)(_|$)");
    private static final Pattern DESTINATION_SIDE = ignoringCase(
            "^(dst|dest|destination|server|target|resp|responder)(_|$)");
    private static final Pattern KEY_SPLIT = Pattern.compile("[./]");
    // A time zone offset is a whole number of quarter hours, and at most 14 hours.
    private static final long QUARTER_HOUR_SECONDS = 900L;
    private static final long MAX_OFFSET_SECONDS = 14L * 3_600L;
    private static final Pattern CLOCK = ToolText.re("\\d{1,2}:\\d{2}(:\\d{2})?(\\.\\d+)?");
    private static final Pattern ZONE_NAME = ToolText.re("[A-Z][a-z]+/[A-Za-z_]+(?:/[A-Za-z_]+)?");
    private static final Pattern LETTER = ToolText.re("[A-Za-z]");
    private static final Pattern NOT_NAME = ToolText.re("[^A-Za-z0-9]+");
    private static final String TIME_ZONE_PATH = "EventSource/Device/Location/TimeZoneName";
    private static final String TIMESTAMP = "timestamp";
    private static final String TIMESTAMP_PREFIX = "timestamp (";
    private static final String DATA_SPLITTER = "data_splitter";
    // In a reading's info: the names given the columns of records read by position (withColumnsNamed).
    private static final String POSITIONAL_COLUMNS = "positional_columns";
    private static final String JSON_LINES = SampleProfiler.JSON_LINES;
    private static final String JSON_ARRAY = SampleProfiler.JSON_ARRAY;
    private static final String PATH = "path";
    private static final String FIELD = "field";
    private static final String DESCRIPTION = "EventDetail/Description";
    /// Names of free text a person writes about an event, e.g. a ticket's comment.
    public static final Pattern FREE_TEXT = Pattern.compile("(?i)(comments?|remarks?|notes?)");
    private static final String FIELDS = "fields";
    private static final String VALUE = "value";
    private static final String ANY_OF = "any_of";
    private static final String NAMES = "names";
    private static final String EXTRACT = "extract";
    private static final String PAIRS = "pairs";
    private static final String DATA_NAME = "data_name";
    private static final String GENERATOR = "EventSource/Generator";
    // Where a code naming the component that wrote the record belongs: it says
    // where the record came from, not what happened. The agent places it; the draft keeps it as the action's Data.
    static final String COMPONENT_HOME = "A component's name (a logger's class) belongs in EventSource/System/Data, "
                                         + "an appliance's module in EventSource/Device/Data, not the action's Data.";
    // Values naming what emitted the events: Generator's.
    private static final GeneratorValues.Verdict GENERATOR_NAMES = GeneratorValues.Verdict.NAMES;
    private static final String EVENTS = "events";
    /// The start of the note of a draft where no host field was recognised ([#noHostNote]).
    public static final String NO_HOST_NOTE = "No host field was recognised: ";
    private static final String DEVICE_HOST_NAME = "Device/HostName";
    private static final String DEVICE_NAME = "Device/Name";
    // Said when the draft has no catalogue of event types to follow.
    private static final String UNCATALOGUED_NOTE = "No catalogue of event types yet: these rules are the draft's own "
                                                    + "guesses from the sample's values, a draft to be catalogued. "
                                                    + "Catalogue the event types (catalogue_event_types) and draft "
                                                    + "again before building: the translation follows the catalogue.";

    private DraftMapping() {
        // Static only.
    }

    /// The note asking for EventSource/System/Name and Environment, where the draft has placeholders for them.
    ///
    /// @param offer What else may be given for System/Name, said in the note itself (a group of source types'
    ///              name each, so a cut list of notes can't drop it), or null for nothing more.
    /// @return The note.
    public static String systemNote(final String offer) {
        return "Ask the user for EventSource/System/Name and Environment (unless the standing instructions give "
               + "them): the draft has placeholders, which saving refuses. " + (offer == null
                ? ""
                : offer + " ") + "Both are required: if the user doesn't know one, use a value they agree to (such "
               + "as Unknown) and record it as an open item, rather than stopping.";
    }

    /// The note of a draft where no host field was recognised: each kind of device paired with its element, a host's
    /// name first (otherwise a host can be put in Device/Name, which the note named first), with what the schema says
    /// of HostName and Name, as write_documentation's `schemas_say` gives it.
    ///
    /// @param schemaSays What the schema says of a path below Event (e.g. `EventSource/Device/HostName`), or ""
    ///                   where it says nothing or can't be read.
    /// @return The note.
    public static String noHostNote(final Function<String, String> schemaSays) {
        final List<String> said = new ArrayList<>();
        for (final String element : List.of(DEVICE_HOST_NAME, DEVICE_NAME)) {
            final String says = NullSafe.string(schemaSays.apply("EventSource/" + element)).strip();
            if (!says.isEmpty()) {
                said.add(element + ": " + ToolText.repr(says));
            }
        }
        return NO_HOST_NOTE + "EventSource/Device is the device where the event happened, and the schema requires "
               + "it (an event without one fails validation: never offer to leave it out). Map a host's name (a "
               + "server, an appliance, a gateway) to " + DEVICE_HOST_NAME + ", its address to Device/IPAddress; "
               + DEVICE_NAME + " for something named rather than a network host (a door, a reader, a cloud "
               + "service); or a constant; stroom:meta('RemoteAddress'), the sender's address, only when the record "
               + "names none. The user's answer goes to build_translation_xslt in changes= as a common entry, e.g. "
               + "{\"common\":[{\"path\":\"EventSource/Device/Name\",\"value\":\"<it>\"}]}: a redraft "
               + "keeps it only where the feed's common module holds it (a group of an aggregated feed); otherwise "
               + "send it again." + (said.isEmpty()
                ? ""
                : " The schema says " + String.join("; ", said) + ".");
    }

    /// Puts what the schema says of Device/HostName and Device/Name into a draft's no-host note ([#noHostNote]),
    /// where it has one.
    ///
    /// @param drafted    What [#draft(Object, String, String, String, Map, DetailCheck, SplitterSpec)] returned;
    ///                   its notes are changed in place.
    /// @param schemaSays What the build's schema says of a path below Event, or "".
    public static void withSchemaSays(final Map<String, Object> drafted, final Function<String, String> schemaSays) {
        if (drafted.get("notes") instanceof final List<?> notes) {
            final String plain = noHostNote(path -> "");
            final List<Object> out = new ArrayList<>(notes);
            out.replaceAll(note -> plain.equals(note)
                    ? noHostNote(schemaSays)
                    : note);
            drafted.put("notes", out);
        }
    }

    private static Map<String, Object> dict(final Object... keysAndValues) {
        return JsonValues.dict(keysAndValues);
    }

    private static Pattern ignoringCase(final String regex) {
        return ToolText.ignoringCase(regex);
    }

    /// A valid mapping to edit, and what is left to decide.
    ///
    /// @param samples     The samples: a map by file name, a list of texts or `{name: text}` objects, or one text
    ///                    ([SampleTexts#asNamedSamples(Object, String)]).
    /// @param sourceName  The source's name ("" for none): the system name and generator when none is given.
    /// @param systemName  EventSource/System/Name, or null to leave it for the user to confirm.
    /// @param environment EventSource/System/Environment, or null to leave it for the user to confirm.
    /// @param sourceNotes The source notes from the user's documentation ([SourceNotes#readNotes(String)]), or
    ///                    null.
    /// @param detailCheck Why a catalogued event's `event_detail` can't be an action element
    ///                    ([SourceNotes#detailProblem]), or null.
    /// @param splitter    The Data Splitter the text is read with, when the agent settled on one (named columns
    ///                    for a file with no header, say); null to infer it.
    /// @return `mapping` (the draft), `source_notes` (what the notes changed, or null), `splitter` (the spec, or
    /// null), `format`, `records`, `kinds`, `notes`, `unmapped_fields` and `fields_seen`.
    @SuppressWarnings("checkstyle:ParameterNumber")
    public static Map<String, Object> draft(final Object samples,
                                            final String sourceName,
                                            final String systemName,
                                            final String environment,
                                            final Map<String, Object> sourceNotes,
                                            final DetailCheck detailCheck,
                                            final SplitterSpec splitter) {
        return draft(samples, sourceName, systemName, environment, sourceNotes, detailCheck, splitter, null);
    }

    /// [#draft(Object, String, String, String, Map, DetailCheck, SplitterSpec)] reading the items of a repeated group
    /// inside each record as its records, as the build's catalogue of event types reads them (its `for_each`): the
    /// mapping reads them `for_each`, its rules' conditions and fields relative to the item, the enclosing record's
    /// own fields (every item of it shares them) read with `scope: record`, and the sample's counts are of items.
    ///
    /// @param samples     The samples ([SampleTexts#asNamedSamples(Object, String)]).
    /// @param sourceName  The source's name ("" for none).
    /// @param systemName  EventSource/System/Name, or null.
    /// @param environment EventSource/System/Environment, or null.
    /// @param sourceNotes The source notes, or null.
    /// @param detailCheck Why a catalogued event's `event_detail` can't be an action element, or null.
    /// @param splitter    The Data Splitter the text is read with, or null to infer it.
    /// @param forEach     The field of a JSON record holding its items (an array of objects), or null to read the
    ///                    records as they are; a record holding no items under it gives no record (as for_each in
    ///                    processing gives it no event), unless no record of the sample holds any, when the
    ///                    records are read as they are.
    /// @return What [#draft(Object, String, String, String, Map, DetailCheck, SplitterSpec)] returns.
    @SuppressWarnings("checkstyle:ParameterNumber")
    public static Map<String, Object> draft(final Object samples,
                                            final String sourceName,
                                            final String systemName,
                                            final String environment,
                                            final Map<String, Object> sourceNotes,
                                            final DetailCheck detailCheck,
                                            final SplitterSpec splitter,
                                            final String forEach) {
        return draft(samples, sourceName, systemName, environment, sourceNotes, detailCheck, splitter, forEach,
                PairMatches.create());
    }

    /// [#draft(Object, String, String, String, Map, DetailCheck, SplitterSpec, String)] with the regex matches its call
    /// has already found, and those it finds kept for the rest of the call (the records' pairs, and the catalogue's
    /// ways placed on them): a call that reads the same records again (`catalogue_event_types`'s record index) finds
    /// them there.
    ///
    /// @param samples     The samples ([SampleTexts#asNamedSamples(Object, String)]).
    /// @param sourceName  The source's name ("" for none).
    /// @param systemName  EventSource/System/Name, or null.
    /// @param environment EventSource/System/Environment, or null.
    /// @param sourceNotes The source notes, or null.
    /// @param detailCheck Why a catalogued event's `event_detail` can't be an action element, or null.
    /// @param splitter    The Data Splitter the text is read with, or null to infer it.
    /// @param forEach     The field of a JSON record holding its items, or null.
    /// @param matches     The call's regex matches.
    /// @return What [#draft(Object, String, String, String, Map, DetailCheck, SplitterSpec)] returns.
    @SuppressWarnings("checkstyle:ParameterNumber")
    public static Map<String, Object> draft(final Object samples,
                                            final String sourceName,
                                            final String systemName,
                                            final String environment,
                                            final Map<String, Object> sourceNotes,
                                            final DetailCheck detailCheck,
                                            final SplitterSpec splitter,
                                            final String forEach,
                                            final PairMatches matches) {
        return draft(samples, sourceName, systemName, environment, sourceNotes, detailCheck, splitter, forEach,
                matches, SourceNotes.columnNames(sourceNotes));
    }

    /// [#draft(Object, String, String, String, Map, DetailCheck, SplitterSpec, String, PairMatches)] naming the columns
    /// of records read by position (a positional Data Splitter's) as given, rather than from the source notes: the
    /// catalogue's reading, drafted without the notes, names them as the translation's draft will.
    ///
    /// @param samples     The samples ([SampleTexts#asNamedSamples(Object, String)]).
    /// @param sourceName  The source's name ("" for none).
    /// @param systemName  EventSource/System/Name, or null.
    /// @param environment EventSource/System/Environment, or null.
    /// @param sourceNotes The source notes, or null.
    /// @param detailCheck Why a catalogued event's `event_detail` can't be an action element, or null.
    /// @param splitter    The Data Splitter the text is read with, or null to infer it.
    /// @param forEach     The field of a JSON record holding its items, or null.
    /// @param matches     The call's regex matches.
    /// @param columnNames The names of columns read by position, by position from 1 ([SourceNotes#columnNames]);
    ///                    the others `col1`, `col2`...
    /// @return What [#draft(Object, String, String, String, Map, DetailCheck, SplitterSpec)] returns.
    @SuppressWarnings("checkstyle:ParameterNumber")
    public static Map<String, Object> draft(final Object samples,
                                            final String sourceName,
                                            final String systemName,
                                            final String environment,
                                            final Map<String, Object> sourceNotes,
                                            final DetailCheck detailCheck,
                                            final SplitterSpec splitter,
                                            final String forEach,
                                            final PairMatches matches,
                                            final Map<Integer, String> columnNames) {
        final Map<String, String> named = SampleTexts.asNamedSamples(samples, null);
        return draft(named, records(named, splitter, forEach), sourceName, systemName, environment, sourceNotes,
                detailCheck, matches, columnNames);
    }

    /// [#draft(Object, String, String, String, Map, DetailCheck, SplitterSpec, String, PairMatches, Map)] of records
    /// read already ([#records(Map, SplitterSpec, String)]): a call that reads the same texts for more than the draft
    /// (`catalogue_event_types`'s evidence) splits them once. The records are copied first, as the draft adds the
    /// fields their pairs give to them.
    ///
    /// @param named       The samples by name, as the records were read from.
    /// @param split       The records, as [#records(Map, SplitterSpec, String)] read them from those samples.
    /// @param sourceName  The source's name ("" for none).
    /// @param systemName  EventSource/System/Name, or null.
    /// @param environment EventSource/System/Environment, or null.
    /// @param sourceNotes The source notes, or null.
    /// @param detailCheck Why a catalogued event's `event_detail` can't be an action element, or null.
    /// @param matches     The call's regex matches.
    /// @param columnNames The names of columns read by position, by position from 1.
    /// @return What [#draft(Object, String, String, String, Map, DetailCheck, SplitterSpec)] returns.
    @SuppressWarnings("checkstyle:ParameterNumber")
    public static Map<String, Object> draft(final Map<String, String> named,
                                            final Records split,
                                            final String sourceName,
                                            final String systemName,
                                            final String environment,
                                            final Map<String, Object> sourceNotes,
                                            final DetailCheck detailCheck,
                                            final PairMatches matches,
                                            final Map<Integer, String> columnNames) {
        return draft(named, split, sourceName, systemName, environment, sourceNotes, detailCheck, matches,
                columnNames, List.of(), null);
    }

    /// [#draft(Map, Records, String, String, String, Map, DetailCheck, PairMatches, Map)] with the JSON objects the
    /// user said wrap the source's own fields (`wrapper_fields`): kept in the mapping,
    /// their keys' Data named from below them as a key of held JSON is named from below its holder; a wrapper the
    /// records hold no object of is left out. And with the join of a JSON path's keys into a Data Name the build
    /// keeps (`data_name_join`), or, for none, the join of the style most of the records' keys are written in
    /// ([DataNameJoin#ofKeys]).
    ///
    /// @param named         The samples by name, as the records were read from.
    /// @param split         The records, as [#records(Map, SplitterSpec, String)] read them from those samples.
    /// @param sourceName    The source's name ("" for none).
    /// @param systemName    EventSource/System/Name, or null.
    /// @param environment   EventSource/System/Environment, or null.
    /// @param sourceNotes   The source notes, or null.
    /// @param detailCheck   Why a catalogued event's `event_detail` can't be an action element, or null.
    /// @param matches       The call's regex matches.
    /// @param columnNames   The names of columns read by position, by position from 1.
    /// @param wrapperFields The JSON objects wrapping the source's own fields (empty for none).
    /// @param join          The join of a JSON path's keys into a Data Name, or null to take the records' own style.
    /// @return What [#draft(Object, String, String, String, Map, DetailCheck, SplitterSpec)] returns, with
    /// [#WRAPPER_CANDIDATE] where one top-level object may be a wrapper.
    @SuppressWarnings("checkstyle:ParameterNumber")
    public static Map<String, Object> draft(final Map<String, String> named,
                                            final Records split,
                                            final String sourceName,
                                            final String systemName,
                                            final String environment,
                                            final Map<String, Object> sourceNotes,
                                            final DetailCheck detailCheck,
                                            final PairMatches matches,
                                            final Map<Integer, String> columnNames,
                                            final List<String> wrapperFields,
                                            final DataNameJoin join) {
        // Fields whose names normalise alike: each kept apart, under the user's name or one proposed (NameClashes).
        final List<FieldNames.Clash> clashes = NameClashes.of(split);
        final Map<String, String> renames = NameClashes.renames(sourceNotes);
        final Set<String> taken = new LinkedHashSet<>();
        split.records().forEach(record -> taken.addAll(record.keySet()));
        final Map<String, String> clashNames = NameClashes.names(clashes, renames, taken);
        final Map<String, Object> drafted = draftRead(named, NameClashes.renamed(split, clashNames), sourceName,
                systemName, environment, sourceNotes, detailCheck, matches, columnNames, wrapperFields, join);
        return NameClashes.noted(drafted, split, clashes, clashNames, renames);
    }

    @SuppressWarnings("checkstyle:ParameterNumber")
    private static Map<String, Object> draftRead(final Map<String, String> named,
                                                 final Records split,
                                                 final String sourceName,
                                                 final String systemName,
                                                 final String environment,
                                                 final Map<String, Object> sourceNotes,
                                                 final DetailCheck detailCheck,
                                                 final PairMatches matches,
                                                 final Map<Integer, String> columnNames,
                                                 final List<String> wrapperFields,
                                                 final DataNameJoin join) {
        final List<String> wrappers = List.copyOf(Objects.requireNonNullElse(wrapperFields, List.of()));
        final List<Map<String, Object>> copies = new ArrayList<>(split.records().size());
        split.records().forEach(record -> copies.add(new LinkedHashMap<>(record)));
        final Records read = withColumnsNamed(new Records(new LinkedHashMap<>(split.info()), copies, split.spec()),
                columnNames);
        final String source = sourceName == null
                ? ""
                : sourceName;
        final List<String> texts = List.copyOf(named.values());
        if (read.spec() != null && SplitterSpec.ALTERNATIVES.equals(read.spec().kind())) {
            return VariantDrafts.draft(read, (variant, records) -> new Drafting(records, texts, source, matches,
                    wrappers, join).draft(systemName, environment, sourceNotes, detailCheck));
        }
        final Optional<SplitterSpec.ConverterVariants> formats = read.spec() == null
                ? Optional.empty()
                : read.spec().converterVariants();
        if (formats.isPresent()) {
            return VariantDrafts.draft(read, formats.get(), (variant, records) -> new Drafting(records, texts, source,
                    matches, wrappers, join).draft(systemName, environment, sourceNotes, detailCheck));
        }
        final Map<String, Object> drafted = new Drafting(read, texts, source, matches, wrappers, join).draft(systemName,
                environment, sourceNotes, detailCheck);
        final String quotes = read.spec() == null
                ? null
                : named.values().stream().map(text -> SplitterDryRun.quotesInsideNote(read.spec(), text))
                        .filter(Objects::nonNull).findFirst().orElse(null);
        if (quotes != null && drafted.get("notes") instanceof final List<?> notes) {
            final List<Object> withQuotes = new ArrayList<>(notes);
            withQuotes.add(quotes);
            drafted.put("notes", withQuotes);
        }
        final String mixed = formatsNote(read.info());
        if (mixed != null) {
            final List<Object> withFormats = new ArrayList<>(drafted.get("notes") instanceof final List<?> notes
                    ? notes
                    : List.of());
            withFormats.addFirst(mixed);
            drafted.put("notes", withFormats);
        }
        return drafted;
    }

    // Records whose cells a Data Splitter writes unnamed (a positional spec, for records of over 100 columns): each
    // position named, from the user's or vendor's column list where it gives one, else col1, col2... for the model or
    // the user to rename; never a name guessed. The mapping's columns give the names
    // (Drafting.input), so the XSLT reads each position as its name.
    private static Records withColumnsNamed(final Records read, final Map<Integer, String> columnNames) {
        if (!PositionalColumns.positional(read.records())) {
            return read;
        }
        final List<String> names = PositionalColumns.names(columnNames, PositionalColumns.width(read.records()));
        final List<Map<String, Object>> records = new ArrayList<>();
        read.records().forEach(record -> records.add(PositionalColumns.named(record, names)));
        final Map<String, Object> info = new LinkedHashMap<>(read.info());
        info.put(POSITIONAL_COLUMNS, names);
        return new Records(info, records, read.spec());
    }

    // Texts of different formats are drafted together, as one reading, and said to be: the rules a reading of one gives
    // may match nothing in the others. Null for texts of one format.
    private static String formatsNote(final Map<String, Object> info) {
        if (!(info.get("files") instanceof final Map<?, ?> files) || files.size() < 2) {
            return null;
        }
        final Map<String, Object> byText = new LinkedHashMap<>();
        files.forEach((name, file) -> byText.put(String.valueOf(name), file instanceof final Map<?, ?> profile
                ? profile.get("format")
                : null));
        if (new HashSet<>(byText.values()).size() < 2) {
            return null;
        }
        final List<String> said = new ArrayList<>();
        byText.forEach((name, format) -> said.add(name + " is " + format));
        return "The texts are not one format: " + String.join(", ", said) + ". They are read together as one, so "
               + "a rule may match nothing in those of another format: draft each format's texts apart.";
    }

    /// The sample's records as the draft reads them.
    ///
    /// @param named The samples by name.
    /// @param given The Data Splitter spec to read text with, or null to infer one.
    /// @return The profile (merged across files), the records as flat name to value maps, and the splitter spec
    /// for text.
    public static Records records(final Map<String, String> named, final SplitterSpec given) {
        return records(named, given, null);
    }

    /// The sample's records as the draft reads them, a JSON record's items read as records where `forEach` names
    /// them ([#draft(Object, String, String, String, Map, DetailCheck, SplitterSpec, String)]).
    ///
    /// @param named   The samples by name.
    /// @param given   The Data Splitter spec to read text with, or null to infer one.
    /// @param forEach The field of a JSON record holding its items, or null.
    /// @return What [#records(Map, SplitterSpec)] returns; with items, the profile says the field holding them and
    /// the enclosing records' own fields.
    public static Records records(final Map<String, String> named, final SplitterSpec given, final String forEach) {
        // A model's JSON text keeps its file's byte order mark (a stream's is dropped as it is read): otherwise its
        // first line, read as JSON, isn't. Other text keeps it, as a Data Splitter reads it before the first name.
        final Map<String, String> unmarked = new LinkedHashMap<>();
        named.forEach((name, text) -> unmarked.put(name, text.startsWith(BYTE_ORDER_MARK + "{")
                                                          || text.startsWith(BYTE_ORDER_MARK + "[")
                ? text.substring(BYTE_ORDER_MARK.length())
                : text));
        // The texts read as one sample: a text too short to show its field separators on its own (a part of one record)
        // reads them as the others do.
        final Records read = StroomInput.together(List.copyOf(unmarked.values()), () ->
                recordsAsTheyAre(unmarked, given));
        final String format = String.valueOf(read.info().get("format"));
        if (forEach == null || forEach.isBlank() || !(JSON_ARRAY.equals(format) || JSON_LINES.equals(format))
            || JsonValues.truthy(read.info().get("malformed_lines"))) {
            return read;
        }
        return itemRecords(unmarked, read, forEach);
    }

    // Each JSON record's items (under forEach) as the records, each with its enclosing record's own fields beside
    // the item's (an item's field of the same name read first, as the item's); the records as they are when none
    // holds an item. A record holding none gives no record, as for_each in processing gives it no event.
    private static Records itemRecords(final Map<String, String> named, final Records read, final String forEach) {
        final List<Map<String, Object>> items = new ArrayList<>();
        final Set<String> itemFields = new LinkedHashSet<>();
        final Set<String> enclosingFields = new LinkedHashSet<>();
        for (final String text : named.values()) {
            for (final Object value : jsonValues(ToolText.strip(text))) {
                if (!(value instanceof final Map<?, ?> record)) {
                    continue;
                }
                final Map<String, Object> enclosing = asText(SampleProfiler.flatten(withoutKey(record, forEach)),
                        "");
                enclosingFields.addAll(enclosing.keySet());
                for (final Object item : LocalCheck.itemsOf(record, forEach)) {
                    final Map<String, Object> one = asText(SampleProfiler.flatten(item), "");
                    itemFields.addAll(one.keySet());
                    enclosing.forEach(one::putIfAbsent);
                    items.add(one);
                }
            }
        }
        if (items.isEmpty()) {
            return read;
        }
        enclosingFields.removeAll(itemFields);
        final Map<String, Object> info = new LinkedHashMap<>(read.info());
        info.put(FOR_EACH, forEach);
        info.put(RECORD_FIELDS, List.copyOf(enclosingFields));
        return new Records(info, items, read.spec());
    }

    private static Map<Object, Object> withoutKey(final Map<?, ?> record, final String key) {
        final Map<Object, Object> out = new LinkedHashMap<>(record);
        out.remove(key);
        return out;
    }

    private static Records recordsAsTheyAre(final Map<String, String> named, final SplitterSpec given) {
        if (named.isEmpty()) {
            throw new IllegalArgumentException("no samples");
        }
        final Map<String, Object> info = named.size() > 1
                ? SampleProfiler.profileMany(named, SampleProfiler.MAX_RECORDS)
                : SampleProfiler.profileNamed(named.keySet().iterator().next(), named.values().iterator().next(),
                        SampleProfiler.MAX_RECORDS);
        final String fmt = (String) info.get("format");
        final List<Map<String, Object>> records = new ArrayList<>();
        final Set<String> repeated = new LinkedHashSet<>();
        // The fields whose text (not the record's own JSON) is a JSON array, double encoded or not.
        final Set<String> heldArrays = new LinkedHashSet<>();
        // XML records, read together: the attribute keying siblings is found over them all.
        final List<XmlTree.Element> elements = new ArrayList<>();
        SplitterSpec spec = given;
        for (final String text : named.values()) {
            switch (fmt) {
                case SampleProfiler.JSON_OBJECT -> {
                    // The wrapper's array holds the records: the draft's fields are the items' (for_each reads
                    // them).
                    final Map.Entry<String, List<Object>> found = SampleProfiler.wrappedRecords(
                            StroomInput.asParsed(ToolText.strip(text)));
                    if (found != null) {
                        found.getValue().forEach(r -> records.add(asText(SampleProfiler.flatten(r), "")));
                    }
                }
                case JSON_ARRAY, JSON_LINES -> {
                    final boolean badLines = JSON_LINES.equals(fmt) && JsonValues.truthy(info.get("malformed_lines"));
                    // With lines that aren't JSON, the lines are read by a Data Splitter and their keys through
                    // json_fields: json.<key>.
                    final String prefix = badLines
                            ? "json."
                            : "";
                    for (final Object value : jsonValues(ToolText.strip(text))) {
                        if (value instanceof Map) {
                            final Map<String, Object> flat = SampleProfiler.flatten(value);
                            flat.forEach((name, inner) -> {
                                if (heldArray(inner)) {
                                    heldArrays.add(prefix + name);
                                }
                            });
                            records.add(asText(flat, prefix));
                        }
                    }
                    if (badLines && spec == null) {
                        spec = SplitterSpec.builder("regex").pattern(SampleProfiler.JSON_LINE_PATTERN)
                                .names(List.of("json")).build();
                    }
                }
                case SampleProfiler.XML, SampleProfiler.XML_FRAGMENTS -> elements.addAll(xmlElements(fmt, text));
                default -> {
                    if (spec == null) {
                        // Inferred over all the texts, not the first alone (a first text of one record could be read as
                        // a ',' header).
                        spec = SplitterDryRun.inferSpec(List.copyOf(named.values())).spec();
                    }
                    if (spec != null) {
                        // Every record, not those spread over a long sample: a field only a few hold is still
                        // a rule's Data.
                        SplitterDryRun.dryRunEvery(spec, text).records()
                                .forEach(r -> records.add(new LinkedHashMap<>(r)));
                    }
                    repeated.addAll(repeatedKeys(text));
                }
            }
        }
        for (final Map<String, Object> flat : LocalCheck.xmlFlats(elements)) {
            // Siblings no attribute tells apart, each value kept: a Data per value, as for a key given more than once.
            flat.forEach((name, value) -> {
                if (value instanceof ToolJson.Repeated) {
                    repeated.add(name);
                }
            });
            records.add(asText(flat, ""));
        }
        if (repeated.isEmpty() && heldArrays.isEmpty()) {
            return new Records(info, records, spec);
        }
        final Map<String, Object> withRepeated = new LinkedHashMap<>(info);
        if (!repeated.isEmpty()) {
            withRepeated.put(REPEATED_KEYS, List.copyOf(repeated));
        }
        if (!heldArrays.isEmpty()) {
            withRepeated.put(HELD_ARRAYS, List.copyOf(heldArrays));
        }
        return new Records(withRepeated, records, spec);
    }

    // The keys a line of text gives more than once (rcpt= once a recipient), outside quoted values: Stroom's Data
    // Splitter writes each as a data element of its own, and the dry run's record keeps the first.
    private static Set<String> repeatedKeys(final String text) {
        final Set<String> repeated = new LinkedHashSet<>();
        for (final String line : ToolText.splitlines(text)) {
            if (line.indexOf('=') < 0) {
                continue;
            }
            final Set<String> seen = new HashSet<>();
            final Matcher key = REPEATABLE_KEY.matcher(QUOTED_VALUE.matcher(line).replaceAll("\"\""));
            while (key.find()) {
                if (!seen.add(key.group(1))) {
                    repeated.add(key.group(1));
                }
            }
        }
        return repeated;
    }

    private static Map<String, Object> asText(final Map<String, Object> flat, final String prefix) {
        final Map<String, Object> out = new LinkedHashMap<>();
        flat.forEach((key, value) -> out.put(prefix + key, JsonValues.jsonText(value)));
        return out;
    }

    // The JSON values of a text, as Stroom's parser reads it: the characters XML 1.0 can't hold taken out first (a
    // raw form feed inside a string isn't JSON), as the profiler that told the format read it.
    private static List<Object> jsonValues(final String stripped) {
        final String parsed = StroomInput.asParsed(stripped);
        if (parsed.startsWith("[")) {
            return ToolJson.loads(parsed) instanceof final List<?> list
                    ? new ArrayList<>(list)
                    : List.of();
        }
        final List<Object> values = new ArrayList<>();
        for (final String line : ToolText.splitlines(parsed)) {
            final Object value = jsonOrNull(line);
            if (JsonValues.truthy(value)) {
                values.add(value);
            }
        }
        return values;
    }

    private static Object jsonOrNull(final String line) {
        if (ToolText.isBlank(line)) {
            return null;
        }
        try {
            // A line encoded twice (a JSON string holding the object) read as the object.
            return SampleProfiler.loadsDecoded(line);
        } catch (final ToolJson.JsonDecodeException e) {
            return null;
        }
    }

    private static List<XmlTree.Element> xmlElements(final String fmt, final String text) {
        if (SampleProfiler.XML_FRAGMENTS.equals(fmt)) {
            final List<XmlTree.Element> fragments = SampleProfiler.xmlFragments(text);
            return fragments == null
                    ? List.of()
                    : fragments;
        }
        try {
            return XmlTree.parse(ToolText.strip(text)).elements();
        } catch (final XmlTree.XmlException e) {
            // A big document read only to here: its complete records.
            final XmlTree.Pull cut = SampleProfiler.cutDocument(text);
            return cut == null
                    ? List.of()
                    : cut.records();
        }
    }

    /// Fields whose values hold key/value pairs, found by the one pair reader ([PairScanner]): two or more pairs whose
    /// shape says they are pairs ([PairScanner.Pair#strong]) in at least half of them, their keys read in one pass
    /// by pairs entries ([PairMap]), in order of first appearance. Keys seen once in
    /// five values or more are left out: in free text they are words before a colon, not keys. Each name is the key
    /// as the text spells it (`SHA256`, not `sha256`; [Pairs#keyName]), unique among
    /// the fields. A key is read by the [PairMap#MIXED] pass where that reads its values as the scanner does in the
    /// most of them, else by the pass of the style that does (an entry a style); pairs joined by `&` by their own
    /// pass, so they are URL-decoded. A key no pass reads as the scanner does is said, not drafted. A quoted value's
    /// own pairs are read where most values giving its key hold them (the format's nesting: auditd's
    /// `msg='op=login acct=alice res=success'`), not where a value's text happens to look like pairs (a mail's
    /// subject `ref=123 status=paid`). A key's later times are checked within one limit for all the fields; those
    /// left when it runs out are skipped and their keys said unread.
    ///
    /// @param values Each field's values.
    /// @param skip   Fields not to read (JSON or XML held in text).
    /// @return For each such field, its pairs entries and what they leave unread.
    public static Map<String, PairEntries> pairEntries(final Map<String, List<String>> values,
                                                       final Set<String> skip) {
        final Map<String, PairEntries> out = new LinkedHashMap<>();
        final Set<String> used = new HashSet<>();
        values.keySet().forEach(name -> used.add(name.toLowerCase(Locale.ROOT)));
        for (final Map.Entry<String, List<String>> entry : values.entrySet()) {
            final String field = entry.getKey();
            final List<String> vals = entry.getValue();
            if (skip.contains(field) || vals.isEmpty()) {
                continue;
            }
            final List<PairScanner.Scan> scans = vals.stream().map(PairScanner::scan).toList();
            // Weak pairs alone (key = value between words) aren't read for pairs: otherwise SQL's "SET credit_limit =
            // 5000 WHERE id = 42" is taken for pairs, and a log's message lost.
            if (scans.stream().filter(scan -> scan.strongPairs() >= 2).count() * 2 < vals.size()) {
                continue;
            }
            final PairEntries found = pairEntries(field, vals, scans, used);
            if (found != null) {
                out.put(field, found);
            }
        }
        return out;
    }

    // A field's pairs entries, an entry a style its keys are read in, and what they leave unread; null where no key
    // is read.
    private static PairEntries pairEntries(final String field,
                                           final List<String> vals,
                                           final List<PairScanner.Scan> scans,
                                           final Set<String> used) {
        final Set<String> nested = nestedHolders(scans);
        // Each key's styles, counted once a value, and its value in each value giving it.
        final Map<String, Map<String, Integer>> styles = new LinkedHashMap<>();
        final Map<String, Map<Integer, String>> given = new LinkedHashMap<>();
        // Each key's values given a second or later time in one value: by the time, then the value's index.
        final Map<String, Map<Integer, Map<Integer, String>>> again = new LinkedHashMap<>();
        for (int i = 0; i < scans.size(); i++) {
            final Map<String, Integer> seen = new HashMap<>();
            for (final PairScanner.Pair pair : scans.get(i).pairs()) {
                if (pair.nested() != null && !nested.contains(pair.nested())) {
                    continue;
                }
                final int time = seen.merge(pair.key(), 1, Integer::sum);
                if (time > 1) {
                    again.computeIfAbsent(pair.key(), k -> new TreeMap<>())
                            .computeIfAbsent(time, k -> new LinkedHashMap<>()).put(i, pair.value());
                    continue;
                }
                styles.computeIfAbsent(pair.key(), k -> new LinkedHashMap<>()).merge(pair.style(), 1, Integer::sum);
                given.computeIfAbsent(pair.key(), k -> new LinkedHashMap<>()).put(i, pair.value());
            }
        }
        final StyleReadings readings = new StyleReadings(vals);
        // Each style's keys, as the entry lists them, and the names given those not named by default.
        final Map<String, List<String>> keysByStyle = new LinkedHashMap<>();
        final Map<String, Map<String, String>> namesByStyle = new LinkedHashMap<>();
        final List<String> fields = new ArrayList<>();
        final Map<String, String> keys = new LinkedHashMap<>();
        final List<String> unread = new ArrayList<>();
        final List<String> leftOut = new ArrayList<>();
        for (final Map.Entry<String, Map<String, Integer>> style : styles.entrySet()) {
            if (fields.size() >= MAX_PAIR_KEYS) {
                break;
            }
            final String key = style.getKey();
            final int counted = style.getValue().values().stream().mapToInt(Integer::intValue).sum();
            if (counted < 2 && vals.size() >= 5) {
                leftOut.add(key);
                continue;
            }
            final String chosen = readingStyle(key, style.getValue(), given.get(key), readings);
            if (chosen == null) {
                unread.add(key);
                continue;
            }
            final String name = unique(Pairs.keyName(key), used);
            keys.put(name, key);
            fields.add(name);
            keysByStyle.computeIfAbsent(chosen, k -> new ArrayList<>()).add(key);
            if (!name.equals(Pairs.keyName(key))) {
                namesByStyle.computeIfAbsent(chosen, k -> new LinkedHashMap<>()).put(key, name);
            }
            // A key given more than once in a value: each later time a field of its own, numbered (uid, uid_2), `key#n`
            // in its entry, its Data named by the key and the number.
            again.getOrDefault(key, Map.of()).forEach((time, timed) -> {
                if (timed.size() < 2 && vals.size() >= 5 || fields.size() >= MAX_PAIR_KEYS) {
                    return;
                }
                final long read = timed.entrySet().stream()
                        .filter(value -> value.getValue().equals(readings.value(chosen, value.getKey(), key, time)))
                        .count();
                if (read * 2 <= timed.size()) {
                    return;
                }
                final String later = unique(Pairs.occurrenceName(key, time), used);
                final String written = Pairs.writtenKey(key, time);
                keys.put(later, key + "_" + time);
                fields.add(later);
                keysByStyle.get(chosen).add(written);
                if (!later.equals(Pairs.occurrenceName(key, time))) {
                    namesByStyle.computeIfAbsent(chosen, k -> new LinkedHashMap<>()).put(written, later);
                }
            });
        }
        if (keysByStyle.isEmpty()) {
            return null;
        }
        final List<Map<String, Object>> entries = new ArrayList<>();
        keysByStyle.forEach((style, listed) -> {
            final Map<String, Object> entry = dict(FIELD, field);
            if (!PairMap.MIXED.equals(style)) {
                entry.put("style", style);
            }
            entry.put("keys", new ArrayList<>(listed));
            if (namesByStyle.containsKey(style)) {
                entry.put("names", new LinkedHashMap<>(namesByStyle.get(style)));
            }
            entries.add(entry);
        });
        return unreadText(entries, fields, keys, unread, leftOut, scans);
    }

    // A field's name, numbered past those used (lower case), and then used.
    private static String unique(final String base, final Set<String> used) {
        String name = base;
        int n = 2;
        while (used.contains(name.toLowerCase(Locale.ROOT))) {
            name = base + "_" + n;
            n++;
        }
        used.add(name.toLowerCase(Locale.ROOT));
        return name;
    }

    // The keys of quoted values whose own pairs most values giving the key hold.
    private static Set<String> nestedHolders(final List<PairScanner.Scan> scans) {
        final Map<String, Integer> giving = new HashMap<>();
        final Map<String, Integer> holding = new HashMap<>();
        for (final PairScanner.Scan scan : scans) {
            final Set<String> held = new HashSet<>();
            scan.pairs().stream().filter(pair -> pair.nested() != null).forEach(pair -> held.add(pair.nested()));
            scan.pairs().stream()
                    .filter(pair -> Pairs.QUOTED.equals(pair.style()) || Pairs.SINGLE_QUOTED.equals(pair.style()))
                    .map(PairScanner.Pair::key)
                    .distinct()
                    .forEach(key -> {
                        giving.merge(key, 1, Integer::sum);
                        if (held.contains(key)) {
                            holding.merge(key, 1, Integer::sum);
                        }
                    });
        }
        final Set<String> nested = new HashSet<>();
        holding.forEach((key, count) -> {
            if (count * 2 > giving.get(key)) {
                nested.add(key);
            }
        });
        return nested;
    }

    // The style whose one-pass reading reads the key's value as the scanner read it in the most values giving it:
    // the mixed pass where it reads as many as any (so a text's keys are one entry), pairs joined by '&' by their own
    // (URL-decoded); else the styles the scanner read the key in, most first, then their kin
    // (listed beside equals, dashed beside dashed_quoted). Null where none reads one.
    private static String readingStyle(final String key,
                                       final Map<String, Integer> counts,
                                       final Map<Integer, String> given,
                                       final StyleReadings readings) {
        final List<String> candidates = new ArrayList<>(JsonValues.mostCommon(counts));
        for (final String style : List.copyOf(candidates)) {
            final List<String> kin = switch (style) {
                case Pairs.EQUALS -> List.of(Pairs.LISTED);
                case Pairs.LISTED -> List.of(Pairs.EQUALS);
                case Pairs.DASHED_QUOTED -> List.of(Pairs.DASHED);
                case Pairs.DASHED -> List.of(Pairs.DASHED_QUOTED);
                default -> List.of();
            };
            kin.stream().filter(other -> !candidates.contains(other)).forEach(candidates::add);
        }
        if (!Pairs.JOINED.get('&').equals(candidates.getFirst())) {
            candidates.addFirst(PairMap.MIXED);
        }
        String best = null;
        int bestRead = 0;
        for (final String style : candidates) {
            int read = 0;
            for (final Map.Entry<Integer, String> value : given.entrySet()) {
                if (value.getValue().equals(readings.value(style, value.getKey(), key, 1))) {
                    read++;
                }
            }
            if (read > bestRead) {
                best = style;
                bestRead = read;
            }
            if (read == given.size()) {
                break;
            }
        }
        return best;
    }

    // What the entries leave unread in each value: the characters of the pairs whose key is read, as the scanner
    // reads them.
    private static PairEntries unreadText(final List<Map<String, Object>> entries,
                                          final List<String> fields,
                                          final Map<String, String> keys,
                                          final List<String> unread,
                                          final List<String> leftOut,
                                          final List<PairScanner.Scan> scans) {
        final Set<String> read = new HashSet<>(keys.values());
        final List<List<String>> partsByValue = new ArrayList<>();
        final Set<String> firstKeys = new LinkedHashSet<>();
        double coverage = 0;
        int leftIn = 0;
        boolean prose = false;
        boolean proseFirst = false;
        for (final PairScanner.Scan scan : scans) {
            final BitSet covered = new BitSet();
            int first = -1;
            for (final PairScanner.Pair pair : scan.pairs()) {
                if (read.contains(pair.key())) {
                    covered.set(pair.start(), pair.end());
                    if (first < 0 && pair.nested() == null) {
                        first = pair.start();
                        firstKeys.add(pair.key());
                    }
                }
            }
            coverage += scan.coverage(covered);
            final List<String> parts = scan.leftover(covered);
            if (!parts.isEmpty()) {
                leftIn++;
            }
            partsByValue.add(parts);
            for (final String part : parts) {
                // A list of word:value items is said, never read as prose before the pairs (no new extract from it).
                if (PairScanner.Scan.isProse(part) && !scan.unreadItems().contains(part)) {
                    prose = true;
                    final int at = scan.text().indexOf(part);
                    proseFirst |= first < 0 || (at >= 0 && at < first);
                }
            }
        }
        final List<String> leftover = UnreadExamples.chosen(partsByValue, LEFTOVER_SHOWN, Set.copyOf(leftOut));
        return new PairEntries(entries, fields, coverage / scans.size(), leftover, leftIn, prose, proseFirst,
                List.copyOf(firstKeys), keys, unread, List.copyOf(leftOut));
    }

    // What a text's pairs leave unread, said for the model to read if it's wanted: nothing reads it otherwise.
    private static String leftoverNote(final PairEntries pairs) {
        final StringBuilder said = new StringBuilder();
        if (pairs.leftIn() > 0) {
            said.append("Its pairs leave text unread in ").append(pairs.leftIn()).append(pairs.leftIn() == 1
                    ? " value"
                    : " values").append(" (").append(Math.round(pairs.coverage() * 100)).append("% read), e.g. ")
                    .append(reprs(pairs.leftover())).append(": read what it says through extract if it's wanted. ");
        }
        if (!pairs.unread().isEmpty()) {
            said.append("No pairs style reads ").append(reprs(pairs.unread())).append(" as written: read ")
                    .append(pairs.unread().size() == 1
                            ? "it"
                            : "them").append(" through extract if wanted. ");
        }
        return said.toString();
    }

    // The keys only one value gives, left out of the pairs entries, each named once (the first few).
    private static String leftOutNote(final PairEntries pairs) {
        final List<String> leftOut = pairs.leftOut();
        if (leftOut.isEmpty()) {
            return "";
        }
        final int more = leftOut.size() - LEFT_OUT_SHOWN;
        final boolean one = leftOut.size() == 1;
        final String them = one
                ? "it"
                : "them";
        final String named = reprs(leftOut.stream().limit(LEFT_OUT_SHOWN).toList()) + (more > 0
                ? " (" + more + " more)"
                : "");
        final String wanted = one
                ? "it's"
                : "they're";
        return "Left out as only one record shows " + them + ": " + named + "; add " + them + " the same way if "
               + wanted + " wanted.";
    }

    // The regex reading the words before a text's first pair (all of a text with none), by the keys its values'
    // pairs start with. No lookahead: the XSLT's regexes have none. Never matching an empty text, which the XSLT's
    // analyze-string() refuses for every record (e.g. where every part is optional): a text
    // starting with a pair is the first alternative, its group left empty; any other has a character or more.
    static String proseRegex(final List<String> firstKeys) {
        final String keys = firstKeys.stream().map(Pairs::literal).collect(Collectors.joining("|"));
        final String pair = "(?:" + keys + ")(?: = |=|" + Pairs.COLON_MARK + ").*";
        return "^(?:\\s*" + pair + "|(.+?)\\s*(?:[\\s\\[({<,;|&]\\s*" + pair + ")?)$";
    }

    /// Each record given the values the extracts find in it, as the XSLT's analyze-string does (the first match).
    ///
    /// @param records  The records (changed in place).
    /// @param extracts Extract entries (`field`, `regex`, `names`).
    @SuppressWarnings("unchecked")
    public static void withPairs(final List<Map<String, Object>> records, final List<Map<String, Object>> extracts) {
        withPairs(records, extracts, PairMatches.create());
    }

    /// [#withPairs(List, List)] with the matches a call has already found kept for it, and those found here kept
    /// for the rest of the call.
    ///
    /// @param records  The records (changed in place).
    /// @param extracts Extract entries (`field`, `regex`, `names`).
    /// @param matches  The call's matches.
    @SuppressWarnings("unchecked")
    public static void withPairs(final List<Map<String, Object>> records,
                                 final List<Map<String, Object>> extracts,
                                 final PairMatches matches) {
        final List<Pattern> patterns = new ArrayList<>();
        extracts.forEach(ex -> patterns.add(ToolText.re((String) ex.get("regex"))));
        for (final Map<String, Object> record : records) {
            for (int i = 0; i < extracts.size(); i++) {
                final Map<String, Object> ex = extracts.get(i);
                // Through the guard (so regexes over sample values heed the chat's Stop).
                final String[] found = matches.firstMatch(patterns.get(i),
                        JsonValues.text(record.get((String) ex.get(FIELD))), true);
                if (found != null && found[0] != null && !ToolText.isBlank(found[0])) {
                    record.put(((List<String>) ex.get(NAMES)).getFirst(), found[0]);
                }
            }
        }
    }

    /// Each record given the values the pairs entries read in it, as the XSLT reads them ([PairMap]): each field the
    /// value its key is given its time, where it is not blank.
    ///
    /// @param records The records (changed in place).
    /// @param entries Pairs entries (`field`, `style`, `keys`, `names`).
    public static void withPairEntries(final List<Map<String, Object>> records,
                                       final List<Map<String, Object>> entries) {
        withPairEntries(records, entries, PairMatches.create());
    }

    /// [#withPairEntries(List, List)] with the readings a call has already made kept for it.
    ///
    /// @param records The records (changed in place).
    /// @param entries Pairs entries (`field`, `style`, `keys`, `names`).
    /// @param matches The call's matches.
    public static void withPairEntries(final List<Map<String, Object>> records,
                                       final List<Map<String, Object>> entries,
                                       final PairMatches matches) {
        withPairEntries(records, entries, matches, List.of());
    }

    // As withPairEntries(records, entries, matches), the fields put in each record in the order given (the order
    // the text first gives their keys), then any others.
    private static void withPairEntries(final List<Map<String, Object>> records,
                                        final List<Map<String, Object>> entries,
                                        final PairMatches matches,
                                        final List<String> order) {
        final List<KeyValuePairs> pairs = entries.stream().map(KeyValuePairs::fromJson).toList();
        for (final Map<String, Object> record : records) {
            final Map<String, String> found = new LinkedHashMap<>();
            order.forEach(field -> found.put(field, null));
            for (final KeyValuePairs entry : pairs) {
                final Map<String, List<String>> read = matches.pairs(JsonValues.text(record.get(entry.field())),
                        entry.style());
                final List<String> fields = entry.fieldNames();
                final List<Pairs.PairKey> keys = entry.pairKeys();
                for (int i = 0; i < keys.size(); i++) {
                    found.put(fields.get(i), PairMap.value(read, keys.get(i).key(), keys.get(i).occurrence()));
                }
            }
            found.forEach((field, value) -> {
                if (value != null && !ToolText.isBlank(value)) {
                    record.put(field, value);
                }
            });
        }
    }

    // A field's own name: the last part of a JSON key or XML path, without an attribute's @ (else an XML source's
    // action="login" attribute is not taken for the kind of event).
    private static String key(final String name) {
        final String[] parts = KEY_SPLIT.split(name, -1);
        String last = parts[parts.length - 1];
        while (last.startsWith("@")) {
            last = last.substring(1);
        }
        return FieldHomes.word(last);
    }

    /// A drafted mapping with each entry that carries a record's continuation (its stack trace) cut to its first
    /// lines, as the user chose: the whole trace is kept unless they choose less.
    ///
    /// @param mapping A drafted mapping, as JSON-like values.
    /// @param lines   The most lines of each trace to keep; 0 or less keeps it whole.
    /// @return How many entries were cut.
    @SuppressWarnings("unchecked")
    public static int withContinuationLines(final Map<String, Object> mapping, final int lines) {
        if (lines <= 0) {
            return 0;
        }
        final String cut = "string-join(tokenize(" + selector(mapping, SplitterSpec.CONTINUATION) + ", '\\n')"
                           + "[position() le " + lines + "], codepoints-to-string(10))";
        int changed = 0;
        final List<Map<String, Object>> entries = new ArrayList<>(
                (List<Map<String, Object>>) mapping.getOrDefault("common", List.of()));
        for (final Object rule : (List<Object>) mapping.getOrDefault(EVENTS, List.of())) {
            if (rule instanceof final Map<?, ?> map && map.get(FIELDS) instanceof final List<?> fields) {
                fields.forEach(field -> entries.add((Map<String, Object>) field));
            }
        }
        for (final Map<String, Object> entry : entries) {
            if (SplitterSpec.CONTINUATION.equals(entry.get(FIELD))) {
                entry.remove(FIELD);
                entry.put("xpath", cut);
                changed++;
            }
        }
        return changed;
    }

    // The XPath for an input field, as the generator writes it for the mapping's input kind.
    private static String selector(final Map<String, Object> mapping, final String field) {
        if (DATA_SPLITTER.equals(mapping.get("input"))) {
            // A column read by position: the record's data element at its place (XPathText.fieldText).
            final int column = JsonValues.strings(mapping.get("columns")).indexOf(field);
            if (column >= 0) {
                return "data[" + (column + 1) + "]/@value";
            }
            final List<String> steps = new ArrayList<>();
            for (final String part : field.split("/", -1)) {
                steps.add(XPathText.dataStep(part));
            }
            return String.join("/", steps) + "/@value";
        }
        if ("json".equals(mapping.get("input"))) {
            final List<String> steps = new ArrayList<>();
            for (final String part : field.split("\\.", -1)) {
                steps.add(XPathText.jsonKeyStep(part));
            }
            return String.join("/", steps);
        }
        return field;
    }

    // Where a field with no element of its own goes as Data: on a network action, the side it names (a
    // destination_key under Destination, a source_zone under Source); otherwise the action element itself.
    private static String dataHome(final String element, final String field) {
        if (element.startsWith("EventDetail/Network/")) {
            final String name = ToolText.lastPart(field, '.');
            if (ToolText.match(SOURCE_SIDE, name)) {
                return element + "/Source";
            }
            if (ToolText.match(DESTINATION_SIDE, name)) {
                return element + "/Destination";
            }
        }
        return element;
    }

    // Whether a value is text holding a JSON array (once or twice encoded): a field's text, not the record's own array
    // (a top-level array held as text would otherwise be read as nothing).
    private static boolean heldArray(final Object value) {
        if (!(value instanceof final String text)) {
            return false;
        }
        final String stripped = ToolText.strip(text);
        if (!stripped.startsWith("[") && !stripped.startsWith("\"")) {
            return false;
        }
        try {
            return SampleProfiler.loadsDecoded(stripped) instanceof List;
        } catch (final ToolJson.JsonDecodeException e) {
            return false;
        }
    }

    // Whether a text holds parts a rule may read out of it: two or more key/value pairs, or a JSON object after its
    // words.
    private static boolean holdsParts(final String text) {
        if (text == null) {
            return false;
        }
        if (PairScanner.scan(text).strongPairs() >= 2) {
            return true;
        }
        final int open = text.indexOf('{');
        final int close = text.lastIndexOf('}');
        return open >= 0 && close > open && jsonObject(text.substring(open, close + 1));
    }

    // Whether enough of a field's values are JSON objects for it to be read as held JSON.
    private static boolean holdsJson(final List<String> held) {
        final long objects = held.stream().filter(DraftMapping::jsonObject).count();
        return objects > 0 && (objects >= HELD_JSON_RECORDS || objects >= HELD_JSON_SHARE * held.size());
    }

    private static boolean jsonObject(final String text) {
        try {
            return SampleProfiler.loadsDecoded(text) instanceof Map;
        } catch (final ToolJson.JsonDecodeException e) {
            return false;
        }
    }

    // A field value that is XML, as text (a SOAP payload held in a JSON string), as the one reader reads it
    // (XmlFields.held): a whole document, or fragments with no single root and nothing but white space between them
    // (e.g. `<UserId>u</UserId><Op>x</Op>` held in a field must not be one Data value).
    private static boolean xmlElement(final String value) {
        return XmlFields.held(value).map(XmlFields.Held::elementsOnly).orElse(false);
    }

    private static String reprs(final List<String> names) {
        return String.join(", ", names.stream().map(ToolText::repr).toList());
    }


    // A text field holding a syslog line, or the end of an RFC 5424 header after its host, in most of its values (at
    // least four in five): how to read it; else null.
    private static HeldHeader heldHeader(final List<String> held) {
        final List<String> texts = held.stream().map(value -> ToolText.strip(value.replace(BYTE_ORDER_MARK, "")))
                .filter(value -> !value.isEmpty())
                .toList();
        if (texts.isEmpty()) {
            return null;
        }
        final HeldHeader lines = syslogLines(held, 0.8, false);
        if (lines != null) {
            return lines;
        }
        final long tails = texts.stream().filter(SyslogHeaders::isTail).count();
        if (tails >= 0.8 * texts.size() && texts.stream().anyMatch(SyslogHeaders::hasStructuredData)) {
            return new HeldHeader(SyslogHeaders.TAIL_5424, "s", SyslogHeaders.TAIL_5424_NAMES, "what follows the "
                                  + "host in an RFC 5424 syslog header (app, process id, message id, structured "
                                  + "data, message)", false);
        }
        return null;
    }

    // How a text field's syslog lines are read, by the format most of its lines are in, when at least the share of its
    // values given are lines in that format (and one is); else null. The header is optional however many of the values
    // are lines: a value that is no syslog line is read whole as the message, not matched by nothing and lost. Some
    // lines among other text: so described.
    private static HeldHeader syslogLines(final List<String> held, final double share, final boolean some) {
        final List<String> texts = held.stream().map(value -> ToolText.strip(value.replace(BYTE_ORDER_MARK, "")))
                .filter(value -> !value.isEmpty())
                .toList();
        final Map<String, Integer> formats = new LinkedHashMap<>();
        texts.forEach(text -> formats.merge(Objects.requireNonNullElse(SyslogHeaders.formatOf(text), ""), 1,
                Integer::sum));
        final Map.Entry<String, Integer> most = formats.entrySet().stream()
                .filter(entry -> !entry.getKey().isEmpty())
                .max(Map.Entry.comparingByValue())
                .orElse(null);
        if (most == null || most.getValue() < share * texts.size()) {
            return null;
        }
        final boolean rfc5424 = SampleProfiler.SYSLOG_5424_FORMAT.equals(most.getKey());
        final String regex = rfc5424
                ? SplitterDryRun.SYSLOG_5424
                : SplitterDryRun.SYSLOG_3164;
        final String rfc = rfc5424
                ? "RFC 5424"
                : "RFC 3164";
        final String whole = "a value that is no syslog line is its message whole";
        final String what;
        if (some) {
            what = "syslog lines (" + rfc + ") among other text, the lines' messages holding key/value pairs ("
                   + whole + ")";
        } else if (most.getValue() < texts.size()) {
            what = "a syslog line (" + rfc + ") in most values (" + whole + ")";
        } else {
            what = "a syslog line (" + rfc + ")";
        }
        return new HeldHeader(optionalHeader(regex), "", rfc5424
                ? SplitterDryRun.SYSLOG_5424_NAMES
                : SplitterDryRun.SYSLOG_3164_NAMES, what, true);
    }

    // A syslog line's regex (^, the header, then the rest of the line) with its header optional: a text that is no
    // syslog line matches too, the whole of it the rest, and its header's groups empty. The rest is one character
    // or more, as analyze-string() refuses a regex matching the empty text: a line with no message is its rest
    // whole.
    private static String optionalHeader(final String regex) {
        if (!regex.startsWith("^") || !regex.endsWith(SplitterDryRun.REST_OF_LINE)) {
            throw new IllegalArgumentException("Not a syslog line's regex: " + regex);
        }
        return "^(?:" + regex.substring(1, regex.length() - SplitterDryRun.REST_OF_LINE.length()) + ")?"
               + SOME_OF_LINE;
    }

    // --------------------------------------------------------------------------------


    /// The sample as the draft reads it.
    ///
    /// @param info    The profile (merged across files).
    /// @param records The records, as flat name to value maps (the values text).
    /// @param spec    The splitter spec text is read with, or null.
    public record Records(Map<String, Object> info, List<Map<String, Object>> records, SplitterSpec spec) {

    }

    /// A text field's key/value pairs, as pairs entries, and what they leave unread.
    ///
    /// @param entries    The pairs entries (`field`, `style`, `keys`, `names`), one a style.
    /// @param fields     The fields they give, in order.
    /// @param coverage   The share of the values' text the pairs read (separators and brackets aside), on average:
    ///                   1 when they read it all.
    /// @param leftover   Examples of the text they leave unread, each once.
    /// @param leftIn     How many values have text left unread.
    /// @param prose      Whether some of the text left is prose ([PairScanner.Scan#isProse]).
    /// @param proseFirst Whether prose comes before a value's first pair (or is all of a value).
    /// @param firstKeys  The keys of the values' first pairs.
    /// @param keys       Each field's key, as the text writes it.
    /// @param unread     Keys the scanner found that no pass reads as it does: the model's to read.
    /// @param leftOut    Keys only one value gives (of five or more), left out of the entries, in the order met.
    public record PairEntries(List<Map<String, Object>> entries,
                              List<String> fields,
                              double coverage,
                              List<String> leftover,
                              int leftIn,
                              boolean prose,
                              boolean proseFirst,
                              List<String> firstKeys,
                              Map<String, String> keys,
                              List<String> unread,
                              List<String> leftOut) {

    }

    // A field's values read in one pass of each style asked for, each read once.
    private static final class StyleReadings {

        private final List<String> values;
        private final Map<String, List<Map<String, List<String>>>> byStyle = new HashMap<>();

        private StyleReadings(final List<String> values) {
            this.values = values;
        }

        // The value the key is given the time asked for in the value at index, read in the style; null for none.
        private String value(final String style, final int index, final String key, final int occurrence) {
            final List<Map<String, List<String>>> read = byStyle.computeIfAbsent(style,
                    ignored -> values.stream().map(value -> PairMap.read(value, style)).toList());
            return PairMap.value(read.get(index), key, occurrence);
        }
    }

    // One draft being made: the sample's records and what has been decided so far.
    private static final class Drafting {

        private final Map<String, Object> info;
        private final List<Map<String, Object>> records;
        private final SplitterSpec spec;
        // The sample's texts the records were read from: a saved splitter's quoted values are found in them.
        private final List<String> texts;
        private final String sourceName;
        private final PairMatches matches;
        // The JSON objects the model marked as wrapping the source's own fields (wrapper_fields).
        private final List<String> wrapperFields;
        // The join of a JSON path's keys into a Data Name the build keeps, or null to take the records' style.
        private final DataNameJoin givenJoin;
        // The top-level object that may only wrap the source's own fields, for the user to say, or null.
        private Map<String, Object> wrapperCandidate;
        private final String fmt;
        private final List<String> notes = new ArrayList<>();
        private final Map<String, Object> mapping = new LinkedHashMap<>();
        private final List<Map<String, Object>> common = new ArrayList<>();
        private final Set<String> taken = new HashSet<>();
        // The fields the draft leaves out of every rule on purpose (held texts read into their parts, the other
        // paths of held-XML nodes, a wrapped line, a record key): a draft from the catalogue leaves them out too.
        private final Set<String> notMapped = new LinkedHashSet<>();
        private List<String> names = new ArrayList<>();
        private Map<String, List<String>> values = new LinkedHashMap<>();
        private Map<String, String> types = new LinkedHashMap<>();
        // The values of each time read with no zone or offset, and the zone names a field holds: for the user to
        // say the zone in.
        private final Map<String, List<String>> timeExamples = new LinkedHashMap<>();
        private final Set<String> zoneNames = new LinkedHashSet<>();
        // The field holding zone names, for each record's zone to be read from it.
        private String zoneFieldName;
        // The fields EventTime/TimeCreated is read from, and the time fields that could be the event's (an object's
        // times aside), best first.
        private final List<String> chosenTimes = new ArrayList<>();
        private final List<String> usableTimes = new ArrayList<>();
        // A field of times of day alone (FortiOS's time=), which a date-only field may be joined with, or null.
        private String clockField;
        private Set<String> containerFields = Set.of();
        // The headers' fields around the source's own (a relay's, a collector's): their times last.
        private Set<String> relayFields = Set.of();
        private final List<Map<String, Object>> timeCandidates = new ArrayList<>();
        // The fields holding XML that is a document (HeldMarkup), kept as one Data value each: never read further.
        private final Set<String> documents = new LinkedHashSet<>();
        // The fields whose values repeat in a record (a key given more than once, XML siblings no attribute tells
        // apart): a Data per value.
        private final Set<String> repeatedFields = new LinkedHashSet<>();
        // The fields whose text is a JSON array (a top-level array held as text, double encoded or not).
        private final Set<String> heldArrayFields = new LinkedHashSet<>();
        // Each field's Data Name, and the field names they were worked out for.
        private Map<String, String> dataNames;
        private List<String> dataNamesOf;
        // Each field a text's pairs give, with its key as the text writes it: its Data's Name.
        private final Map<String, String> pairKeys = new HashMap<>();
        // The source notes' catalogue of event types, or null: a held field's structure is measured within each.
        private Catalogue catalogue;

        /// @param read       The sample as the draft reads it.
        /// @param texts      The sample's texts the records were read from.
        /// @param sourceName The source's name.
        /// @param matches    The call's regex matches, kept for its other parts.
        /// @param wrappers   The JSON objects wrapping the source's own fields (wrapper_fields).
        /// @param join       The join of a JSON path's keys into a Data Name, or null to take the records' style.
        Drafting(final Records read,
                 final List<String> texts,
                 final String sourceName,
                 final PairMatches matches,
                 final List<String> wrappers,
                 final DataNameJoin join) {
            this.matches = matches;
            this.wrapperFields = wrappers;
            this.givenJoin = join;
            this.info = read.info();
            this.records = read.records();
            this.spec = read.spec();
            this.texts = texts;
            this.sourceName = sourceName;
            this.fmt = (String) info.get("format");
        }

        /// @param systemName  EventSource/System/Name, or null.
        /// @param environment EventSource/System/Environment, or null.
        /// @param sourceNotes The source notes, or null.
        /// @param detailCheck Why an event_detail can't be an action element, or null.
        /// @return What [DraftMapping#draft] returns.
        Map<String, Object> draft(final String systemName,
                                  final String environment,
                                  final Map<String, Object> sourceNotes,
                                  final DetailCheck detailCheck) {
            input();
            catalogue = SourceNotes.catalogue(sourceNotes);
            final Set<Set<String>> shapes = new HashSet<>();
            for (final Map<String, Object> record : records) {
                final Set<String> shape = new HashSet<>();
                record.forEach((k, v) -> {
                    if (v != null && !"".equals(v)) {
                        shape.add(k);
                    }
                });
                shapes.add(shape);
            }
            heldContinuation();
            survey();
            // JSON and XML held in each other, to a fixed point: JSON in an element of held XML, XML in a key of
            // held JSON, read in turn until a pass finds no field holding more.
            List<String> heldFields = new ArrayList<>();
            for (int pass = 0; pass < MAX_HELD_PASSES; pass++) {
                final int before = heldFields.size();
                heldFields = heldJson(heldFields);
                heldFields = heldXml(heldFields, false);
                if (heldFields.size() == before) {
                    break;
                }
            }
            heldArrays();
            heldFields = heldSyslog(heldFields);
            // A syslog line's message, read from the line, may hold XML too: read before its pairs (an element's
            // attributes aren't the text's pairs), and once more after them (a pair's value holding XML).
            heldFields = heldXml(heldFields, true);
            heldFields = heldJsonAfterWords(heldFields);
            heldFields = heldPairs(heldFields);
            heldFields = heldXml(heldFields, true);
            taken.addAll(heldFields);
            notMapped.addAll(heldFields);
            wrappers();
            dataNameJoin();
            wrappedLines();
            final String keyTime = keyedTime();
            final String timeField = keyTime != null
                    ? keyTime
                    : time();
            system(systemName, environment, timeField);
            homes(detailCheck);
            users();
            correlated();
            final Kinds kinds = kinds();
            final String naming = kinds.namings().isEmpty()
                    ? null
                    : kinds.namings().getFirst();
            final String command = commandOrOther(kinds, naming);
            shapesNote(shapes.size(), kinds.namings());
            kindsNote(kinds, naming, command);
            mapping.put("common", common);
            mapping.put(EVENTS, kinds.rules());
            List<String> rest = kinds.rest();
            Map<String, Object> applied = null;
            if (sourceNotes != null && !sourceNotes.isEmpty()
                && (JsonValues.truthy(sourceNotes.get(FIELDS)) || SourceNotes.catalogue(sourceNotes) != null)) {
                // The user's documentation says where fields belong, and the catalogue what each event type is and
                // how its records are recognised: they win over guesses from names.
                applied = SourceNotes.applyToDraft(mapping, names, values,
                        SourceNotes.withNotMapped(sourceNotes, notMapped), detailCheck, records, matches);
                rest = withNotes(applied, rest);
            }
            if (applied == null || !Boolean.TRUE.equals(applied.get(SourceNotes.CATALOGUED))) {
                notes.add(UNCATALOGUED_NOTE);
            }
            final List<String> unusedTimes = unusedTimes(rest);
            if (!unusedTimes.isEmpty()) {
                mapping.put("ignored_fields", unusedTimes);
                rest = rest.stream().filter(name -> !unusedTimes.contains(name)).toList();
                notes.add(reprs(unusedTimes) + " only repeat the time EventTime/TimeCreated reads, in every "
                          + "record: listed in ignored_fields, so processing doesn't log them as fields no rule "
                          + "reads. Mapping one (changes=) reads it all the same.");
            }
            nilValues();
            // Quoted CSV values with a doubled quote keep it doubled in Stroom: read with unescape_quotes, wherever
            // the spec nests the delimited spec (a syslog body, an alternatives part).
            EscapedQuotes.undouble(spec, records, texts, mapping, notes);
            EscapedQuotes.unescape(spec, records, texts, mapping, notes);
            // Pairs joined by '&' (a form body, a query string) are URL-encoded: read decoded by default.
            UrlEncodedPairs.decode(mapping, notes);
            repeatedKeys();
            // Fields holding lists (a comma list, a JSON array of objects): a Data per item, not the whole list.
            // An old/new list's old key as the user said for the build (put in the notes by the draft's tool), else
            // as proposed (the keys' names, else their order); each list found said, for the tool to ask of.
            final List<Map<String, Object>> changeLists = new ArrayList<>();
            notes.addAll(ListFields.propose(mapping, values, "json".equals(mapping.get("input")),
                    SourceNotes.changeSides(sourceNotes), changeLists));
            // XML element lists of names and values (the record's own, or held XML's): a Data per pair.
            final String xmlPairs = XmlPairs.apply(mapping);
            if (xmlPairs != null) {
                notes.add(xmlPairs);
            }
            // The records hold a JSON array as its text: a condition on one is written over its items.
            ArrayConditions.overItems(mapping);
            enclosingRecordScoped();
            wrapperCandidate();
            // Two Data of one event named alike from keys of JSON told apart by their whole paths.
            DataNames.apartInEvents(mapping);
            // Data Names without the leading underscores their sources spell them with.
            final String renamed = DataNames.renamedNote(mapping);
            if (renamed != null) {
                notes.add(renamed);
            }
            final Map<String, Object> result = new LinkedHashMap<>();
            result.put("mapping", mapping);
            result.put("source_notes", applied);
            result.put("splitter", spec == null
                    ? null
                    : spec.toMap());
            result.put("format", fmt);
            result.put("records", records.size());
            result.put("kinds", kinds.kinds());
            result.put("notes", notes);
            result.put("unmapped_fields", rest);
            if (!timeExamples.isEmpty() || !zoneNames.isEmpty()) {
                result.put(TIME_ZONES, timeZones(timeExamples, List.copyOf(zoneNames), zoneFieldName));
            }
            if (!timeCandidates.isEmpty()) {
                result.put(TIME_CANDIDATES, timeCandidates);
            }
            result.put("fields_seen", names);
            if (wrapperCandidate != null) {
                result.put(WRAPPER_CANDIDATE, wrapperCandidate);
            }
            if (!changeLists.isEmpty()) {
                result.put(CHANGE_LISTS, changeLists);
            }
            if ("json".equals(mapping.get("input"))) {
                // The values the JSONParser would cut, for the user's choice to keep them whole or cut them.
                final List<Map<String, Object>> longStrings = JsonStringValues.longStringsOf(info);
                if (!longStrings.isEmpty()) {
                    result.put(JsonStringValues.LONG_STRINGS, longStrings);
                }
            }
            return result;
        }

        // The JSON objects the user said wrap the source's own fields (wrapper_fields), kept in the mapping before any
        // Data is named: each an object of the records (keys below it, no value of its own), never a field holding JSON
        // as text; one the records hold no such object of (a build's answer, the sample changed) is left out.
        private void wrappers() {
            final List<String> heldJson = JsonValues.strings(mapping.get("json_fields"));
            final List<String> kept = wrapperFields.stream()
                    .filter(wrapper -> !heldJson.contains(wrapper) && !names.contains(wrapper)
                                       && names.stream().anyMatch(name -> JsonFieldNames.below(wrapper, name) != null))
                    .toList();
            if (!kept.isEmpty()) {
                mapping.put(DataNaming.WRAPPER_FIELDS, kept);
            }
        }

        // The join of a JSON path's keys into a Data Name: the build's, else the style
        // most of the records' keys of JSON are written in; kept in the mapping where it isn't underscores.
        private void dataNameJoin() {
            final DataNaming naming = DataNaming.of(mapping);
            final DataNameJoin join = givenJoin != null
                    ? givenJoin
                    : DataNameJoin.ofKeys(names.stream().filter(name -> naming.keysBelowHolder(name) != null).toList());
            if (join != DataNameJoin.UNDERSCORE) {
                mapping.put(DataNameJoin.KEY, join.value());
            }
        }

        // A chain of JSON objects, each inside the one before, that may only wrap the source's own fields: said, for
        // the user to answer, never marked here. From the records' top (below a
        // field holding JSON text, whose keys are named from below it already), the object holding at least 3 and
        // over half of the level's fields joins the chain, and the next level is inside it; up to 3.
        private void wrapperCandidate() {
            if (!wrapperFields.isEmpty() || !"json".equals(mapping.get("input"))) {
                return;
            }
            final List<String> heldJson = JsonValues.strings(mapping.get("json_fields"));
            final List<String> chain = new ArrayList<>();
            final List<Integer> holds = new ArrayList<>();
            String at = "";
            List<String> level = names;
            // Each pass goes a level down, so the loop ends; held JSON stepped into isn't a wrapper of the chain.
            while (chain.size() < MAX_WRAPPER_LEVELS) {
                final Optional<Map.Entry<String, Integer>> found = mostHeld(at, level, heldJson);
                if (found.isEmpty()) {
                    break;
                }
                final String object = found.get().getKey();
                level = level.stream().filter(name -> JsonFieldNames.below(object, name) != null).toList();
                at = object;
                if (!heldJson.contains(object)) {
                    chain.add(object);
                    holds.add(found.get().getValue());
                }
            }
            if (!chain.isEmpty()) {
                wrapperCandidate = candidate(chain, holds);
            }
        }

        // The object at a level (below `at`, "" for the top) holding at least 3 and over half of the level's fields:
        // an object of the records (no value of its own), or a field holding JSON text.
        private Optional<Map.Entry<String, Integer>> mostHeld(final String at,
                                                              final List<String> level,
                                                              final List<String> heldJson) {
            final List<String> atKeys = at.isEmpty()
                    ? List.of()
                    : JsonFieldNames.keys(at);
            final Map<String, Integer> below = new LinkedHashMap<>();
            for (final String name : level) {
                final List<String> keys = JsonFieldNames.keys(at.isEmpty()
                        ? name
                        : JsonFieldNames.below(at, name));
                if (keys.size() > 1) {
                    final List<String> path = new ArrayList<>(atKeys);
                    path.add(keys.getFirst());
                    below.merge(JsonFieldNames.of(path), 1, Integer::sum);
                }
            }
            return below.entrySet().stream()
                    .filter(entry -> heldJson.contains(entry.getKey()) || !names.contains(entry.getKey()))
                    .max(Map.Entry.comparingByValue())
                    .filter(entry -> entry.getValue() >= MIN_WRAPPED_FIELDS && entry.getValue() * 2 > level.size());
        }

        // The chain that may be wrappers: each one's share of the fields, and a few keys named with each choice (one
        // nested below the innermost first, so the user sees inner objects keep their names).
        private Map<String, Object> candidate(final List<String> chain, final List<Integer> holds) {
            final DataNaming naming = DataNaming.of(mapping);
            final List<DataNaming> choices = new ArrayList<>();
            for (int wrapped = chain.size(); wrapped >= 0; wrapped--) {
                choices.add(new DataNaming(naming.jsonInput(), naming.jsonFields(), naming.xmlFields(),
                        chain.subList(0, wrapped), naming.join()));
            }
            final String outermost = chain.getFirst();
            final String innermost = chain.getLast();
            final List<String> picked = new ArrayList<>();
            names.stream().filter(name -> JsonFieldNames.below(innermost, name) != null
                                          && JsonFieldNames.keys(JsonFieldNames.below(innermost, name)).size() > 1)
                    .findFirst().ifPresent(picked::add);
            names.stream().filter(name -> JsonFieldNames.below(innermost, name) != null && !picked.contains(name))
                    .findFirst().ifPresent(picked::add);
            names.stream().filter(name -> JsonFieldNames.below(outermost, name) != null && !picked.contains(name)
                                          && (chain.size() == 1 || JsonFieldNames.below(chain.get(1), name) == null))
                    .limit(Math.max(0, examplesShown(chain) - picked.size()))
                    .forEach(picked::add);
            final List<Map<String, Object>> examples = picked.stream()
                    .limit(examplesShown(chain))
                    .map(field -> {
                        final List<String> named = choices.stream()
                                .map(choice -> DataNames.itemName(field, choice))
                                .toList();
                        return dict("field", field, "names", named, "below", named.getFirst(), "whole",
                                named.getLast());
                    })
                    .toList();
            return dict("object", outermost, "holds", holds.getFirst(), "fields", names.size(), "chain",
                    List.copyOf(chain), "chain_holds", List.copyOf(holds), "examples", examples);
        }

        // Two keys for one object; three for a chain, one directly inside the outermost among them.
        private static int examplesShown(final List<String> chain) {
            return chain.size() == 1
                    ? 2
                    : 3;
        }

        // Records whose lines after the first (a stack trace) are kept as the continuation: the exception its first
        // line names, and its message, are fields of their own through extract; the trace itself is carried as Data,
        // whole unless the user chooses to keep less ([DraftMapping#withContinuationLines]).
        @SuppressWarnings("unchecked")
        private void heldContinuation() {
            boolean any = false;
            for (final Map<String, Object> record : records) {
                if (record.get(SplitterSpec.CONTINUATION) instanceof final String text) {
                    final Matcher matcher = EXCEPTION.matcher(text);
                    if (matcher.lookingAt()) {
                        any = true;
                        record.put(EXCEPTION_FIELD, matcher.group(1));
                        if (matcher.group(2) != null) {
                            record.put(EXCEPTION_MESSAGE_FIELD, matcher.group(2));
                        }
                    }
                }
            }
            if (!any) {
                return;
            }
            ((List<Map<String, Object>>) mapping.computeIfAbsent(EXTRACT, k -> new ArrayList<>()))
                    .add(dict(FIELD, SplitterSpec.CONTINUATION, "regex", EXCEPTION_REGEX, NAMES,
                            List.of(EXCEPTION_FIELD, EXCEPTION_MESSAGE_FIELD)));
            notes.add("Records run over several lines (stack traces): the exception the trace starts with and its "
                      + "message are fields of their own (" + EXCEPTION_FIELD + ", " + EXCEPTION_MESSAGE_FIELD
                      + ", through extract), and the trace is carried whole as Data '" + SplitterSpec.CONTINUATION
                      + "'. The exception is not a kind of event: rules come from the records' own fields.");
        }

        private void input() {
            if (JSON_LINES.equals(fmt) && JsonValues.truthy(info.get("malformed_lines"))) {
                // Some lines aren't JSON: Stroom's JSONParser would stop at the first, so a Data Splitter reads one
                // record a line and the mapping parses each (a line that isn't JSON gives no fields and is logged).
                mapping.put("input", DATA_SPLITTER);
                mapping.put("json_fields", new ArrayList<>(List.of("json")));
                notes.add(JsonValues.truthy(info.get("note"))
                        ? (String) info.get("note")
                        : "");
            } else if (JSON_ARRAY.equals(fmt) || JSON_LINES.equals(fmt)) {
                mapping.put("input", "json");
                mapping.put("json_layout", JSON_LINES.equals(fmt)
                        ? "lines"
                        : "array");
                if (info.get(FOR_EACH) != null) {
                    // The records are the items of a repeated group inside each record ([#itemRecords]).
                    mapping.put("for_each", info.get(FOR_EACH));
                }
            } else if (SampleProfiler.JSON_OBJECT.equals(fmt)) {
                mapping.put("input", "json");
                mapping.put("json_layout", "lines");
                mapping.put("for_each", info.get("records_key"));
            } else if (SampleProfiler.XML.equals(fmt)) {
                mapping.put("input", "xml");
                mapping.put("root", info.get("root"));
                mapping.put("record", info.get("record_element"));
                mapping.put("xml_namespace", JsonValues.truthy(info.get("namespace"))
                        ? info.get("namespace")
                        : "");
            } else if (SampleProfiler.XML_FRAGMENTS.equals(fmt)) {
                mapping.put("input", "xml_fragments");
                mapping.put("record", info.get("record_element"));
                mapping.put("xml_namespace", JsonValues.truthy(info.get("namespace"))
                        ? info.get("namespace")
                        : "records:2");
            } else {
                mapping.put("input", DATA_SPLITTER);
                if (info.get(POSITIONAL_COLUMNS) instanceof final List<?> columns) {
                    mapping.put("columns", columns);
                    notes.add("The Data Splitter writes the cells unnamed, by position: columns names them (col1, "
                              + "col2... where the source notes' field dictionary gives no column), and the fields "
                              + "use those names. Rename a column in columns and in the fields that read it.");
                }
                if (spec == null) {
                    notes.add("The text's format could not be inferred (" + fmt + "): build_data_splitter with a "
                              + "regex spec first, then name its fields here.");
                }
            }
            if ("json".equals(mapping.get("input"))) {
                // Read by Stroom's JSONParser: what it would cut is said here before processing, not found in a Warning
                // after it. A NUL isn't said: Stroom's XML writer removes it (stroom#6036), so there is nothing to map
                // (otherwise the agent spends calls adding strip_control for it).
                if (info.get(JsonStringValues.LONG_STRINGS_NOTE) instanceof final String note) {
                    notes.add(note);
                }
            }
        }

        // The fields the records hold, in the order first seen, their values and the commonest type of each.
        private void survey() {
            final Set<String> seen = new LinkedHashSet<>();
            records.forEach(record -> seen.addAll(record.keySet()));
            names = new ArrayList<>(seen);
            values = new LinkedHashMap<>();
            types = new LinkedHashMap<>();
            for (final String name : names) {
                final List<String> held = new ArrayList<>();
                for (final Map<String, Object> record : records) {
                    final Object value = record.get(name);
                    if (value != null && !"".equals(value)) {
                        held.add((String) value);
                    }
                }
                values.put(name, held);
                final Map<String, Integer> counted = new LinkedHashMap<>();
                held.forEach(v -> counted.merge(SampleProfiler.valueType(v), 1, Integer::sum));
                types.put(name, held.isEmpty()
                        ? "empty"
                        : namedTime(name, held).orElse(JsonValues.mostCommon(counted).getFirst()));
            }
        }

        // A field named as a time whose values are all one kind of number time (an epoch time, a FILETIME): typed
        // as that time. Only by name: such widths are otherwise counts and ids.
        private Optional<String> namedTime(final String name, final List<String> held) {
            if (held.isEmpty() || !EventTimes.namedAsTime(timeKey(name))) {
                return Optional.empty();
            }
            final Set<String> patterns = new HashSet<>();
            for (final String value : held) {
                final String pattern = TimePatterns.inferNamedTimePattern(value);
                if (pattern == null || !TimePatterns.isEpoch(pattern)) {
                    return Optional.empty();
                }
                patterns.add(pattern);
            }
            return patterns.size() == 1
                    ? Optional.of(TIMESTAMP_PREFIX + patterns.iterator().next() + ")")
                    : Optional.empty();
        }

        // Fields whose text is a JSON array (a top-level array held as text, double encoded or not, which would
        // otherwise be drafted as a list but read as nothing, its text not parsed): json_fields, so the translation
        // parses them; their
        // values read decoded here, so their list shape (values, objects, pairs) is drafted as the record's own
        // array's is. The field itself stays mapped: its items are.
        @SuppressWarnings("unchecked")
        private void heldArrays() {
            final Set<String> found = new LinkedHashSet<>(JsonValues.strings(info.get(HELD_ARRAYS)));
            found.addAll(heldArrayFields);
            final List<String> already = mapping.get("json_fields") instanceof final List<?> held
                    ? (List<String>) held
                    : List.of();
            final List<String> arrays = found.stream()
                    .filter(name -> !already.contains(name) && names.contains(name) && !values.get(name).isEmpty()
                                    && values.get(name).stream().allMatch(DraftMapping::heldArray))
                    .toList();
            if (arrays.isEmpty()) {
                return;
            }
            for (final Map<String, Object> record : records) {
                for (final String name : arrays) {
                    if (record.get(name) instanceof final String text && SampleProfiler.decodedString(text) != null) {
                        record.put(name, SampleProfiler.decodedString(text));
                    }
                }
            }
            survey();
            final List<String> all = new ArrayList<>(already);
            all.addAll(arrays);
            mapping.put("json_fields", all);
        }

        // The fields JSON and XML held in the records' fields give them, read as the checks read them (the one reader,
        // LocalCheck.withHeldFields), each value as the draft's records hold values: as text, a repeated one's first.
        // A field the record had before (its own array, already written as text here) is no held array (e.g.
        // event.Parameters, the record's own list, must not be put in json_fields beside a field holding JSON).
        private void readHeld(final List<String> json, final List<String> xml) {
            final List<Set<String>> before = records.stream()
                    .map(record -> Set.copyOf(record.keySet()))
                    .toList();
            LocalCheck.withHeldFields(new ArrayList<>(records), json, xml);
            for (int n = 0; n < records.size(); n++) {
                final Map<String, Object> record = records.get(n);
                final Set<String> own = before.get(n);
                record.forEach((name, value) -> {
                    if (value instanceof ToolJson.Repeated) {
                        repeatedFields.add(name);
                    } else if (!own.contains(name) && heldArray(value) && !(json.contains(name)
                                                                             || xml.contains(name))) {
                        heldArrayFields.add(name);
                    }
                });
                record.replaceAll((name, value) -> value instanceof String
                        ? value
                        : JsonValues.jsonText(value));
            }
        }

        // Fields holding JSON text: their keys are fields of their own (<field>.<key>, read through json_fields),
        // and the text itself is never mapped into an element (never a whole JSON line written into TypeId). An object
        // only: a JSON array in the record (e.g. "tags": ["vpn"]) is the record's own, not text holding
        // JSON.
        // JSON held in a key of held JSON (a JSON string inside the JSON text, encoded again) is held JSON too, its
        // keys fields of their own (<field>.<key>.<inner key>), each level listed after the one holding it, as the
        // XSLT reads it through each in turn (otherwise, where a key of an event's original JSON holds a JSON object as
        // text, its keys, one of them placed, are never fields and stay in one Data). A field holding JSON in only some
        // of its records (HELD_JSON_RECORDS of them, or HELD_JSON_SHARE of its values, e.g. a log's message holding
        // JSON in its rare security records only) is held JSON too: its text records read no keys, and where its
        // commonest values aren't JSON its text stays mapped.
        @SuppressWarnings("unchecked")
        private List<String> heldJson(final List<String> heldFields) {
            final List<String> already = mapping.get("json_fields") instanceof final List<?> held
                    ? (List<String>) held
                    : List.of();
            final List<String> jsonFields = new ArrayList<>();
            final List<String> someRecords = new ArrayList<>();
            for (int level = 0; level < MAX_HELD_JSON_LEVELS; level++) {
                final List<String> found = names.stream()
                        .filter(n -> !jsonFields.contains(n) && !already.contains(n) && holdsJson(values.get(n)))
                        .toList();
                if (found.isEmpty()) {
                    break;
                }
                found.stream()
                        .filter(n -> !"embedded json".equals(types.get(n)))
                        .forEach(someRecords::add);
                readHeld(found, List.of());
                survey();
                jsonFields.addAll(found);
            }
            if (jsonFields.isEmpty()) {
                return heldFields;
            }
            final List<String> allJson = new ArrayList<>(already);
            allJson.addAll(jsonFields);
            mapping.put("json_fields", allJson);
            final List<String> whole = jsonFields.stream()
                    .filter(n -> !someRecords.contains(n))
                    .toList();
            if (!whole.isEmpty()) {
                notes.add(reprs(whole) + " " + (whole.size() == 1
                        ? "holds"
                        : "hold") + " JSON: its keys are fields of their own, e.g. " + reprs(inside(whole))
                          + " (json_fields). The text itself isn't mapped.");
            }
            if (!someRecords.isEmpty()) {
                notes.add(reprs(someRecords) + " " + (someRecords.size() == 1
                        ? "holds"
                        : "hold") + " JSON in some records: its keys are fields of their own there, e.g. "
                          + reprs(inside(someRecords)) + " (json_fields); the text of the rest is mapped as it is.");
            }
            final List<String> out = new ArrayList<>(heldFields);
            out.addAll(whole);
            return out;
        }

        // Up to four fields read from inside the given held fields.
        private List<String> inside(final List<String> held) {
            return names.stream()
                    .filter(n -> !held.contains(n) && held.stream().anyMatch(j -> n.startsWith(j + ".")))
                    .limit(4)
                    .toList();
        }

        // Fields of words then JSON ("Session launched {...}", application lines):
        // the JSON is a field of its own through extract (<field>.json), its keys fields of their
        // own through json_fields, and the words before it, where they are prose, <field>.text; the text itself
        // isn't mapped. JSON in the middle of words is left to the model.
        @SuppressWarnings("unchecked")
        private List<String> heldJsonAfterWords(final List<String> heldFields) {
            final Set<String> skipped = new HashSet<>(heldFields);
            skipped.addAll(JsonValues.strings(mapping.get("json_fields")));
            skipped.addAll(JsonValues.strings(mapping.get("xml_fields")));
            skipped.addAll(documents);
            skipped.addAll(EventTimes.wrappedTexts(spec));
            final List<String> found = names.stream()
                    .filter(n -> !skipped.contains(n) && !values.get(n).isEmpty()
                                 && mostly(values.get(n), v -> JSON_AFTER_WORDS.equals(SampleProfiler.valueType(v))))
                    .toList();
            if (found.isEmpty()) {
                return heldFields;
            }
            final Pattern tail = ToolText.re(JSON_TAIL, Pattern.DOTALL);
            final List<String> jsonFields = new ArrayList<>();
            for (final String name : found) {
                final String json = name + JSON_SUFFIX;
                final boolean prose = values.get(name).stream().anyMatch(v -> {
                    final Matcher m = SafePattern.matcher(tail, v);
                    return m.find() && PairScanner.Scan.isProse(m.group(1));
                });
                final String words = prose
                        ? name + TEXT_SUFFIX
                        : "";
                for (final Map<String, Object> record : records) {
                    final Matcher m = SafePattern.matcher(tail, JsonValues.text(record.get(name)));
                    if (m.find()) {
                        record.put(json, m.group(2));
                        if (prose && !ToolText.isBlank(m.group(1))) {
                            record.put(words, m.group(1));
                        }
                    }
                }
                ((List<Map<String, Object>>) mapping.computeIfAbsent(EXTRACT, k -> new ArrayList<>())).add(dict(
                        FIELD, name, "regex", JSON_TAIL, "flags", "s", NAMES, new ArrayList<>(List.of(words, json))));
                jsonFields.add(json);
            }
            readHeld(jsonFields, List.of());
            survey();
            final List<String> allJson = new ArrayList<>(JsonValues.strings(mapping.get("json_fields")));
            allJson.addAll(jsonFields);
            mapping.put("json_fields", allJson);
            notes.add(reprs(found) + " " + (found.size() == 1
                    ? "holds"
                    : "hold") + " words then JSON: the JSON is read out through extract as " + reprs(jsonFields)
                      + ", its keys fields of their own (json_fields), and the words before it, where they say "
                      + "something, as '<field>" + TEXT_SUFFIX + "'. The text itself isn't mapped.");
            final List<String> out = new ArrayList<>(heldFields);
            out.addAll(found);
            out.addAll(jsonFields);
            return out;
        }

        // Fields holding XML text (a SOAP payload, a syslog message): their elements are fields of their own
        // (<field>/<path>, read through xml_fields), and the text itself is never mapped. With prefixed, XML after
        // words of the source's own ("EventLog: <Event>...") too: the XML is a field of its own through extract
        // (<field>.xml), read the same way. Only once a syslog line is read into its parts: a line's PRI and header
        // are words before XML too, and the line's own.
        @SuppressWarnings("unchecked")
        private List<String> heldXml(final List<String> heldFields, final boolean prefixed) {
            final List<String> already = mapping.get("xml_fields") instanceof final List<?> held
                    ? (List<String>) held
                    : List.of();
            final Set<String> skipped = new HashSet<>(heldFields);
            skipped.addAll(already);
            skipped.addAll(documents);
            skipped.addAll(EventTimes.wrappedTexts(spec));
            final List<String> candidates = names.stream()
                    .filter(n -> !skipped.contains(n) && !values.get(n).isEmpty()
                                 && already.stream().noneMatch(x -> n.startsWith(x + "/")))
                    .toList();
            final Function<Map<String, Object>, Object> typeOf = eventTypeOf();
            final List<String> wholes = candidates.stream()
                    .filter(n -> mostly(values.get(n), DraftMapping::xmlElement) && structured(n, records, typeOf))
                    .toList();
            final List<String> afterWords = prefixed
                    ? candidates.stream()
                            .filter(n -> !wholes.contains(n) && !documents.contains(n)
                                         && mostly(values.get(n), v ->
                                    XML_AFTER_WORDS.equals(SampleProfiler.valueType(v)))
                                         && structured(n, heldTails(n), typeOf))
                            .toList()
                    : List.of();
            if (wholes.isEmpty() && afterWords.isEmpty()) {
                return heldFields;
            }
            final List<String> xmlFields = new ArrayList<>(wholes);
            for (final String name : afterWords) {
                final String tail = name + ".xml";
                final Pattern pattern = ToolText.re(XML_TAIL, Pattern.DOTALL);
                for (final Map<String, Object> record : records) {
                    final Matcher found = SafePattern.matcher(pattern, JsonValues.text(record.get(name)));
                    if (found.find()) {
                        record.put(tail, found.group(1));
                    }
                }
                ((List<Map<String, Object>>) mapping.computeIfAbsent(EXTRACT, k -> new ArrayList<>())).add(dict(
                        FIELD, name, "regex", XML_TAIL, "flags", "s", NAMES, new ArrayList<>(List.of(tail))));
                xmlFields.add(tail);
            }
            readHeld(List.of(), xmlFields);
            survey();
            final List<String> allXml = new ArrayList<>(already);
            allXml.addAll(xmlFields);
            mapping.put("xml_fields", allXml);
            final List<String> inside = names.stream()
                    .filter(n -> xmlFields.stream().anyMatch(x -> n.startsWith(x + "/")))
                    .limit(4)
                    .toList();
            final List<String> holding = new ArrayList<>(wholes);
            holding.addAll(afterWords);
            notes.add(reprs(holding) + " " + (holding.size() == 1
                    ? "holds"
                    : "hold") + " XML" + (afterWords.isEmpty()
                    ? ""
                    : " (" + reprs(afterWords) + " after words of its own, the XML read out through extract as "
                      + reprs(afterWords.stream().map(n -> n + ".xml").toList()) + ")")
                      + ": its elements are fields of their own, e.g. " + reprs(inside)
                      + " (xml_fields; '<field>//<name>' for one anywhere below), read in the translation: not by "
                      + "regexes in the splitter or a second parser. The text itself isn't mapped.");
            final List<String> out = new ArrayList<>(heldFields);
            out.addAll(holding);
            out.addAll(xmlFields.stream().filter(n -> !out.contains(n)).toList());
            return out;
        }

        // Whether a field's XML is structured data, mapped through xml_fields; else (a document: HeldMarkup) it is
        // kept as one Data value, said in a note, and never read further.
        private boolean structured(final String field,
                                   final List<Map<String, Object>> read,
                                   final Function<Map<String, Object>, Object> typeOf) {
            final HeldMarkup.Verdict verdict = HeldMarkup.judge(field, read, typeOf);
            if (verdict.mapped()) {
                return true;
            }
            documents.add(field);
            notes.add(verdict.note(field));
            return false;
        }

        // The records with the XML after a field's words of its own in its place, as the extract reads it out.
        private List<Map<String, Object>> heldTails(final String field) {
            final Pattern pattern = ToolText.re(XML_TAIL, Pattern.DOTALL);
            final List<Map<String, Object>> out = new ArrayList<>();
            for (final Map<String, Object> record : records) {
                final Map<String, Object> copy = new LinkedHashMap<>(record);
                final Matcher found = SafePattern.matcher(pattern, JsonValues.text(record.get(field)));
                copy.put(field, found.find()
                        ? found.group(1)
                        : null);
                out.add(copy);
            }
            return out;
        }

        // The event type each record is of, the catalogue's first way recognising it (null for none), or null when
        // there's no catalogue: a held field's structure measured within each event type.
        private Function<Map<String, Object>, Object> eventTypeOf() {
            if (catalogue == null) {
                return null;
            }
            final List<CatalogueOrder.WayOf> ways = CatalogueOrder.ways(catalogue);
            if (ways.isEmpty()) {
                return null;
            }
            final WayCheck check = WayCheck.of(mapping, matches);
            return record -> ways.stream()
                    .filter(way -> check.recognises(way.way().when(), record))
                    .map(CatalogueOrder.WayOf::type)
                    .findFirst()
                    .orElse(null);
        }

        // Keys a line gives more than once (rcpt= once a recipient): each Data entry reading one writes every value
        // (repeat), not just the first.
        @SuppressWarnings("unchecked")
        private void repeatedKeys() {
            final Set<Object> keys = new LinkedHashSet<>(JsonValues.listOrEmpty(info.get(REPEATED_KEYS)));
            keys.addAll(repeatedFields);
            if (keys.isEmpty()) {
                return;
            }
            final List<Map<String, Object>> entries = new ArrayList<>(common);
            for (final Object rule : (List<Object>) mapping.getOrDefault(EVENTS, List.of())) {
                if (rule instanceof final Map<?, ?> map && map.get(FIELDS) instanceof final List<?> fields) {
                    fields.forEach(field -> entries.add((Map<String, Object>) field));
                }
            }
            final Set<String> repeated = new LinkedHashSet<>();
            for (final Map<String, Object> entry : entries) {
                if (entry.get(DATA_NAME) != null && keys.contains(entry.get(FIELD))) {
                    entry.put("repeat", true);
                    repeated.add((String) entry.get(FIELD));
                }
            }
            if (!repeated.isEmpty()) {
                notes.add(reprs(List.copyOf(repeated)) + " " + (repeated.size() == 1
                        ? "is"
                        : "are") + " given more than once in a record (once a value): " + (repeated.size() == 1
                        ? "its Data entry has"
                        : "their Data entries have") + " repeat: true, writing each value, not only the first.");
            }
        }

        // Whether the field's text holds pairs (two or more) that are each already a field of its record, in at
        // least four in five of the records holding it.
        private boolean pairsAlreadyRead(final String name) {
            int holding = 0;
            int read = 0;
            for (final Map<String, Object> record : records) {
                if (!(record.get(name) instanceof final String text) || text.isEmpty()) {
                    continue;
                }
                holding++;
                // A key inside a quoted value (a mail's subject, "ref=123 status=paid") is the value's text, not
                // a pair the splitter left unread.
                final Set<String> keys = new LinkedHashSet<>();
                PairScanner.scan(text).pairs().stream().filter(pair -> pair.nested() == null)
                        .forEach(pair -> keys.add(pair.key()));
                // The same values too: not a record's own fields that a text happens to name.
                if (keys.size() >= 2 && keys.stream().allMatch(key -> !key.equals(name)
                        && record.get(key) instanceof final String value && text.contains(key + "=")
                        && text.contains(value))) {
                    read++;
                }
            }
            return holding > 0 && read >= 0.8 * holding;
        }

        // Whether a body's text holds pairs whose values its parts hold already, in four in five of the
        // records holding it: the pairs are read, under the names the body gives them. A pair whose value no part
        // holds (a part named like a header field, the header's value kept) is read from the text again.
        private boolean pairsReadByBody(final String name, final List<String> parts) {
            int holding = 0;
            int read = 0;
            for (final Map<String, Object> record : records) {
                if (!(record.get(name) instanceof final String text) || text.isEmpty()) {
                    continue;
                }
                holding++;
                final List<PairScanner.Pair> pairs = PairScanner.scan(text).pairs().stream()
                        .filter(pair -> pair.nested() == null)
                        .toList();
                if (pairs.size() >= 2 && pairs.stream().allMatch(pair -> parts.stream()
                        .anyMatch(part -> !part.equals(name) && record.get(part) instanceof final String value
                                          && value.contains(pair.value())))) {
                    read++;
                }
            }
            return holding > 0 && read >= 0.8 * holding;
        }

        // Whether at least four in five of the values fit.
        private boolean mostly(final List<String> held, final Predicate<String> fits) {
            return held.stream().filter(fits).count() >= 0.8 * held.size();
        }

        // The fields a splitter spec reads further with a body, its parts' and bodies' too.
        private static Set<String> parsedFurther(final SplitterSpec at) {
            final Set<String> out = new LinkedHashSet<>();
            if (at == null) {
                return out;
            }
            if (at.body() != null && at.bodyField() != null) {
                out.add(at.bodyField());
                out.addAll(parsedFurther(at.body()));
            }
            (at.parts() == null
                    ? List.<SplitterSpec>of()
                    : at.parts()).forEach(part -> out.addAll(parsedFurther(part)));
            return out;
        }

        // Text holding a syslog line (a shipper's JSON around the source's own line: a container runtime's log, a
        // collector's message), or what follows the host in an RFC 5424 header (a shipper that read the header up to
        // the host into keys of its own, the rest kept as one value): the header's parts are fields
        // of their own through extract (<field>.time, <field>.app, ... <field>.message), any pairs in them read
        // after, and the text itself isn't mapped. A line's header is the source's, so its time and host are read
        // before the wrapper's.
        @SuppressWarnings("unchecked")
        private List<String> heldSyslog(final List<String> heldFields) {
            final List<String> out = new ArrayList<>(heldFields);
            final Set<String> skipped = new HashSet<>(heldFields);
            skipped.addAll(EventTimes.wrappedTexts(spec));
            // Nor a document held as XML (HeldMarkup): kept whole.
            skipped.addAll(documents);
            // Nor text the splitter reads further itself (e.g. a mail gateway's message, its words and pairs already
            // fields, must not be read again as a header's app, procid and msgid).
            skipped.addAll(parsedFurther(spec));
            final List<String> derived = new ArrayList<>();
            for (final String name : List.copyOf(names)) {
                // Text, or text ending in XML (a syslog line whose message is XML).
                final HeldHeader mostly = skipped.contains(name) || !"string".equals(type(name))
                                          && !XML_AFTER_WORDS.equals(type(name))
                        ? null
                        : heldHeader(values.get(name));
                // Else syslog lines among other text, their messages holding pairs: read the same way.
                final boolean someLines = mostly == null && !skipped.contains(name) && "string".equals(type(name));
                final HeldHeader header = someLines
                        ? pairedSyslogLines(name, values.get(name))
                        : mostly;
                if (header == null) {
                    continue;
                }
                final List<String> fields = header.names().stream().map(part -> name + "." + part).toList();
                if (fields.stream().anyMatch(names::contains)) {
                    // Names the record already has: not read again.
                    continue;
                }
                final Pattern pattern = ToolText.re(header.regex(), header.flags().contains("s")
                        ? Pattern.DOTALL
                        : 0);
                for (final Map<String, Object> record : records) {
                    final Matcher found = SafePattern.matcher(pattern, JsonValues.text(record.get(name)));
                    if (found.find()) {
                        for (int n = 1; n <= fields.size(); n++) {
                            if (found.group(n) != null && !ToolText.isBlank(found.group(n))) {
                                record.put(fields.get(n - 1), found.group(n));
                            }
                        }
                    }
                }
                final Map<String, Object> extract = dict(FIELD, name, "regex", header.regex(), NAMES,
                        new ArrayList<>(fields));
                if (!header.flags().isEmpty()) {
                    extract.put("flags", header.flags());
                }
                ((List<Map<String, Object>>) mapping.computeIfAbsent(EXTRACT, k -> new ArrayList<>())).add(extract);
                derived.addAll(fields);
                out.add(name);
                notes.add("'" + name + "' holds " + header.what() + ": its parts are fields of their own through "
                          + "extract (" + reprs(fields) + "), read before the record's other fields"
                          + (header.line()
                        ? " (the line's header is the source's, so its time and host come before the wrapper's)"
                        : "") + ". The text itself isn't mapped.");
            }
            if (!derived.isEmpty()) {
                // First in each record, so a name read by order (the time, the host) is the source's own.
                for (final Map<String, Object> record : records) {
                    final Map<String, Object> rest = new LinkedHashMap<>(record);
                    record.clear();
                    derived.stream().filter(rest::containsKey).forEach(field -> record.put(field, rest.get(field)));
                    rest.forEach(record::putIfAbsent);
                }
                survey();
            }
            return out;
        }

        // A text field too few of whose values are syslog lines for heldHeader (fewer than four in five), but whose
        // lines' messages hold the key/value pairs heldPairs finds (HeldText#pairsText): its header is read into
        // fields of its own all the same, so the pairs entry is on the message, and the XSLT reads the pairs the
        // draft found, not the header's `app: ` as a pair. The header is optional
        // in the regex: a value that is no syslog line is its message whole. Else null.
        private HeldHeader pairedSyslogLines(final String name, final List<String> held) {
            if (held.stream().allMatch(value -> value.equals(HeldText.pairsText(value))) || pairsAlreadyRead(name)
                || pairEntries(syslogMessages(Map.of(name, held)), Set.of()).isEmpty()) {
                return null;
            }
            return syslogLines(held, 0, true);
        }

        // The splitter's text that is a whole line it reads further as a syslog header (a relay's message holding
        // the source's line, a collector's line after its words): all of it is in the fields read from it.
        private void wrappedLines() {
            final List<String> wrapped = EventTimes.wrappedTexts(spec).stream().filter(names::contains).toList();
            if (wrapped.isEmpty()) {
                return;
            }
            taken.addAll(wrapped);
            notMapped.addAll(wrapped);
            final List<String> relays = EventTimes.relayFields(spec).stream()
                    .filter(name -> names.contains(name) && !wrapped.contains(name))
                    .toList();
            notes.add("The source's syslog line is wrapped (a relay's syslog header, or a collector's words, before "
                      + "it): " + reprs(wrapped) + " " + (wrapped.size() == 1
                    ? "is"
                    : "are") + " the source's whole line, read into its fields, and isn't mapped; the wrapper's "
                      + "fields (" + reprs(relays) + ") are read after the source's own (its time last), and left "
                      + "as Data.");
        }

        // Text holding key/value pairs: each key a field of its own, through extract (keys alike are written as
        // one function, called with the key), and so homed, ruled on and carried as Data like any field. The text
        // itself isn't mapped when every value had pairs.
        @SuppressWarnings("unchecked")
        private List<String> heldPairs(final List<String> heldFields) {
            final List<String> out = new ArrayList<>(heldFields);
            final Set<String> skipped = new HashSet<>(heldFields);
            // A relay's message, or a collector's line: the source's whole line, its pairs read from its own message.
            skipped.addAll(EventTimes.wrappedTexts(spec));
            // A document held as XML (HeldMarkup): its attributes aren't the record's pairs.
            skipped.addAll(documents);
            // The text the splitter read its pairs from (a syslog line's key=value message): its pairs are fields
            // already, so it isn't read again (which would give every key twice, the second read short) or mapped.
            final List<String> read = names.stream()
                    .filter(name -> !skipped.contains(name) && pairsAlreadyRead(name))
                    .toList();
            if (!read.isEmpty()) {
                skipped.addAll(read);
                out.addAll(read);
                notes.add(reprs(read) + " " + (read.size() == 1
                        ? "is"
                        : "are") + " the text the splitter read its key/value pairs from: they are fields "
                          + "already, so the text isn't read again or mapped.");
            }
            // Nor text whose pairs a body of the splitter's reads already, by names of its own (e.g. a sudo message's
            // TTY=, PWD=, USER= and COMMAND= read by the body's regex as tty, pwd, run_as and command, must not be read
            // again as TTY_2 ... COMMAND_2, every value written twice).
            final Map<String, List<String>> bodies = SplitterBodies.of(spec);
            final List<String> bodyRead = bodies.keySet().stream()
                    .filter(name -> !skipped.contains(name) && pairsReadByBody(name, bodies.get(name)))
                    .toList();
            if (!bodyRead.isEmpty()) {
                skipped.addAll(bodyRead);
                out.addAll(bodyRead);
                notes.add(reprs(bodyRead) + " " + (bodyRead.size() == 1
                        ? "is"
                        : "are") + " the text the splitter's body reads into fields: its key/value pairs "
                          + "are fields already, so the text isn't read again or mapped.");
            }
            // A syslog line's pairs are read from its message, never its header (whose `app: ` reads as a pair):
            // where too few of a field's values are syslog lines for the header to be read into fields of its own.
            final Map<String, PairEntries> paired = pairEntries(syslogMessages(values), skipped);
            paired.forEach((field, pairs) -> {
                withPairEntries(records, pairs.entries(), matches, pairs.fields());
                pairKeys.putAll(pairs.keys());
                // The text itself is never written whole beside its parts: only the prose before its pairs, a field of
                // its own.
                out.add(field);
                final String prose = pairs.proseFirst() && pairs.entries().stream().noneMatch(e -> e.get("style")
                        instanceof final String style && style.startsWith(Pairs.DASHED))
                        ? field + TEXT_SUFFIX
                        : null;
                ((List<Map<String, Object>>) mapping.computeIfAbsent(PAIRS, k -> new ArrayList<>()))
                        .addAll(pairs.entries());
                if (prose != null) {
                    final String regex = proseRegex(pairs.firstKeys());
                    final Map<String, Object> words = dict(FIELD, field, "regex", regex, "flags", "s", NAMES,
                            new ArrayList<>(List.of(prose)));
                    withPairs(records, List.of(words), matches);
                    ((List<Map<String, Object>>) mapping.computeIfAbsent(EXTRACT, k -> new ArrayList<>()))
                            .add(words);
                }
                final String shown = String.join(", ", pairs.fields().stream().limit(6)
                        .map(name -> "'" + name + "'")
                        .toList()) + (pairs.fields().size() > 6
                        ? " ..."
                        : "");
                notes.add(("'" + field + "' holds key/value pairs: " + pairs.fields().size() + " keys are fields of "
                          + "their own through pairs (" + shown + "), read in one pass, named as the text spells "
                          + "them. The text itself isn't mapped" + (prose == null
                        ? ""
                        : "; the words before its pairs are '" + prose + "'") + ". "
                          + leftoverNote(pairs)
                          + leftOutNote(pairs)).strip());
            });
            // Items written word:value, no space after the colon, listed in a text: read by no pairs entry, said so,
            // whether the text's other pairs are read or it is held as text.
            values.forEach((name, held) -> {
                if (!skipped.contains(name)) {
                    UnreadItems.note(name, held).ifPresent(note -> notes.add(note + " Read them through extract if "
                                                                             + "they're wanted."));
                }
            });
            if (!paired.isEmpty()) {
                survey();
            }
            return out;
        }

        // Each field's values with a syslog line's header left out (HeldText#pairsText): what its pairs are read
        // from.
        private static Map<String, List<String>> syslogMessages(final Map<String, List<String>> values) {
            final Map<String, List<String>> out = new LinkedHashMap<>();
            values.forEach((name, held) -> out.put(name, held.stream().map(HeldText::pairsText).toList()));
            return out;
        }

        // First, then the fields fitting the same test that the records lacking it hold: one record shape's time
        // field, then another's. Otherwise, with two JSON shapes in one sample, every event of the second is
        // without a time.
        private List<String> covering(final String first, final Predicate<String> fits) {
            final List<String> chosen = new ArrayList<>(List.of(first));
            List<Map<String, Object>> lacking = records.stream()
                    .filter(r -> !JsonValues.truthy(r.get(first)))
                    .toList();
            while (!lacking.isEmpty()) {
                final List<Map<String, Object>> without = lacking;
                final String more = names.stream()
                        .filter(n -> !taken.contains(n) && !chosen.contains(n) && fits.test(n)
                                     && without.stream().anyMatch(r -> JsonValues.truthy(r.get(n))))
                        .findFirst()
                        .orElse(null);
                if (more == null) {
                    break;
                }
                chosen.add(more);
                lacking = lacking.stream().filter(r -> !JsonValues.truthy(r.get(more))).toList();
            }
            return chosen;
        }

        private Map<String, Object> readFrom(final Map<String, Object> entry, final List<String> fields) {
            if (fields.size() > 1) {
                entry.remove(FIELD);
                entry.put(ANY_OF, new ArrayList<>(fields));
            }
            taken.addAll(fields);
            return entry;
        }

        private String type(final String name) {
            return types.get(name);
        }

        // The most precise time the records hold: a time whose values carry fractions of a second wins over one without
        // (otherwise e.g. a Bluecoat log's date and time columns are joined, dropping the milliseconds its epoch column
        // has). Read from the values and their patterns, not the fields' names.
        private boolean subSecond(final String name) {
            if (name == null) {
                return false;
            }
            final String kind = type(name);
            if (List.of("timestamp (epoch milliseconds)", "timestamp (epoch microseconds)",
                    "timestamp (epoch nanoseconds)").contains(kind)) {
                return true;
            }
            if ("timestamp (epoch seconds)".equals(kind)) {
                return values.get(name).stream().anyMatch(v -> v.contains("."));
            }
            return kind.startsWith(TIMESTAMP) && kind.contains("S");
        }

        private static String patternOf(final String type) {
            return type.substring(TIMESTAMP_PREFIX.length(), type.length() - 1);
        }

        // Records of lines tied by a key (auditd's msg=audit(1791709234.390:4506):): the key and each line's copy of
        // it are not fields of the event; an epoch in every key (the envelope's time) is the event's time. Returns
        // the key field when it gives the time, else null.
        private String keyedTime() {
            if (spec == null || spec.recordKey() == null) {
                return null;
            }
            final String keyField = spec.keyField();
            names.stream()
                    .filter(name -> name.equals(keyField) || name.endsWith("/" + keyField))
                    .forEach(name -> {
                        taken.add(name);
                        notMapped.add(name);
                    });
            if (spec.lineName() != null) {
                // Each line's own name, under itself (SYSCALL/type): the record's is the lead field.
                names.stream().filter(name -> name.endsWith("/" + spec.leadField())).forEach(taken::add);
            }
            final List<String> keys = values.getOrDefault(keyField, List.of()).stream()
                    .filter(value -> !ToolText.isBlank(value))
                    .toList();
            if (keys.isEmpty() || !keys.stream().allMatch(key -> ToolText.search(KEY_EPOCH, key))) {
                notes.add("Each record is the lines holding one '" + keyField + "' (left out of the fields, as each "
                          + "line's copy is); it holds no time: map EventTime/TimeCreated from a line's field.");
                return null;
            }
            common.add(dict(PATH, "EventTime/TimeCreated", "xpath", "replace(" + selector(mapping, keyField)
                                                                     + ", '" + KEY_EPOCH_REPLACE + "', '$1')",
                    "time_format", "epoch_s"));
            notes.add("Each record is the lines holding one '" + keyField + "' (e.g. " + keys.getFirst() + "): its "
                      + "epoch time is EventTime/TimeCreated, and it and each line's copy are left out of the fields; "
                      + "add the rest of it (an event serial) as Data if the events need it.");
            return keyField;
        }

        // Time: the timestamp-typed fields ranked by what their names say (an event's time, then one that may be,
        // then one whose name says nothing; an object's never), the record's own before its container's (a syslog
        // header's), in the order seen; a date-only field beside a time-of-day field (FortiOS's date= and time=)
        // is joined. The container's time is the fallback for records without their own.
        private String time() {
            containerFields = EventTimes.containerFields(spec);
            relayFields = EventTimes.relayFields(spec);
            final List<String> stamps = names.stream()
                    .filter(n -> type(n).startsWith(TIMESTAMP))
                    .toList();
            stamps.stream().filter(n -> EventTimes.rank(timeKey(n)) != EventTimes.Rank.OBJECT)
                    .sorted(Comparator.comparingInt(this::timeOrder))
                    .forEach(usableTimes::add);
            String timeField = usableTimes.isEmpty()
                    ? null
                    : usableTimes.getFirst();
            final String first = timeField;
            boolean dateOnly = timeField != null && !type(timeField).contains("H") && !type(timeField).contains("h")
                               && !type(timeField).contains("filetime");
            String clock = names.stream()
                    .filter(n -> !n.equals(first) && !values.get(n).isEmpty()
                                 && values.get(n).stream().allMatch(v -> ToolText.fullmatch(CLOCK, ToolText.strip(v))))
                    .findFirst()
                    .orElse(null);
            clockField = clock;
            final boolean chosenPrecise = timeField != null && dateOnly && clock != null
                    ? subSecond(clock)
                    : subSecond(timeField);
            if (timeField != null && !chosenPrecise) {
                // Not a container's time over the record's own.
                final String precise = usableTimes.stream()
                        .filter(n -> !n.equals(first) && subSecond(n)
                                     && (type(n).contains("H") || type(n).contains("epoch"))
                                     && (containerFields.contains(first) || !containerFields.contains(n))
                                     && (relayFields.contains(first) || !relayFields.contains(n)))
                        .findFirst()
                        .orElse(null);
                if (precise != null) {
                    notes.add("'" + precise + "' holds the time to a fraction of a second, so it is "
                              + "EventTime/TimeCreated rather than '" + timeField + "'" + (dateOnly && clock != null
                            ? " and '" + clock + "'"
                            : "") + ".");
                    timeField = precise;
                    dateOnly = false;
                    clock = null;
                }
            }
            if (timeField != null && dateOnly && clock != null) {
                joinedTime(timeField, clock);
                chosenTimes.addAll(List.of(timeField, clock));
            } else if (timeField != null) {
                timeField = ownOrContainersTime(timeField);
                candidatesOf(timeField, records, null, common.stream()
                        .filter(e -> "EventTime/TimeCreated".equals(e.get(PATH)))
                        .findFirst()
                        .orElse(null));
            }
            timesNote(stamps);
            timeZoneField();
            if (timeField == null) {
                // Not an else on the zone test above, which would say no timestamp was recognised for a draft that
                // mapped EventTime.
                notes.add("No timestamp field was recognised: map EventTime/TimeCreated yourself (time_format from "
                          + "the profile).");
            }
            return timeField;
        }

        // A field's own name for what it says of a time: an XML Data element's Name (Data[@Name='lastLogon']), else
        // its key.
        private static String timeKey(final String name) {
            // Without a byte order mark the file's first name carries (e.g. a BOM before 'time').
            return FieldHomes.keys(name).getFirst().replace(BYTE_ORDER_MARK, "");
        }

        // A time to the second or finer: not a date alone.
        private boolean fullTime(final String name) {
            final String type = type(name);
            return type.contains("H") || type.contains("h") || type.contains("epoch") || type.contains("filetime");
        }

        // Where the records' time is first in the order: an event's time, one that may be, one whose name says
        // nothing; the record's own before its container's; a container's without a year (RFC 3164's) after any
        // of the record's own; a date beside a time of day as an event's time.
        private int timeOrder(final String name) {
            EventTimes.Rank rank = EventTimes.rank(timeKey(name));
            final String type = type(name);
            final boolean dateOnly = !type.contains("H") && !type.contains("h") && !type.contains("epoch")
                                     && !type.contains("filetime");
            if (dateOnly && names.stream().anyMatch(n -> !n.equals(name) && clockField(n))) {
                rank = EventTimes.Rank.EVENT;
            }
            final boolean container = containerFields.contains(name);
            if (container && !type.contains("y") && !type.contains("epoch") && !type.contains("filetime")) {
                rank = EventTimes.Rank.PLAIN;
            }
            // A date alone, with no time of day to join, after every full time.
            final int dateAlone = dateOnly && rank != EventTimes.Rank.EVENT
                    ? 100
                    : 0;
            // A relay's or collector's time after any of the source's own: when it was passed on, not when it
            // happened.
            final int relay = relayFields.contains(name)
                    ? 50
                    : 0;
            return dateAlone + relay + rank.ordinal() * 2 + (container
                    ? 1
                    : 0);
        }

        private boolean clockField(final String name) {
            return !values.get(name).isEmpty()
                   && values.get(name).stream().allMatch(v -> ToolText.fullmatch(CLOCK, ToolText.strip(v)));
        }

        // The record's own time, with its container's for records without one, in one format reading both; where
        // none can (a number beside a pattern), the container's for every record. Returns the field chosen first.
        private String ownOrContainersTime(final String timeField) {
            final String outer = containerFields.contains(timeField)
                    ? null
                    : usableTimes.stream()
                            .filter(n -> containerFields.contains(n) && timeOrder(n) % 2 == 1
                                         && timeOrder(n) / 2 != EventTimes.Rank.PLAIN.ordinal())
                            .findFirst()
                            .orElse(null);
            if (outer == null) {
                fieldTime(timeField);
                return timeField;
            }
            final List<String> own = covering(timeField, n -> type(timeField).equals(type(n))
                                                              && !containerFields.contains(n)
                                                              && timeOrder(n) == timeOrder(timeField));
            final List<String> both = new ArrayList<>(values.get(outer));
            own.forEach(n -> both.addAll(values.get(n)));
            final String format = TimePatterns.combined(List.of(patternOf(type(timeField)), patternOf(type(outer))),
                    both);
            if (format == null) {
                notes.add("'" + timeField + "' (" + formatName(timeField) + ") and '" + outer + "' (" + formatName(
                        outer) + ") can't be read in one format, so EventTime/TimeCreated is '" + outer + "', the "
                          + "container's time, for every record; '" + timeField + "' is left as Data.");
                fieldTime(outer);
                return outer;
            }
            final List<String> fields = new ArrayList<>(own);
            fields.add(outer);
            final Map<String, Object> entry = dict(PATH, "EventTime/TimeCreated", ANY_OF, fields, "time_format",
                    TimePatterns.EPOCH_NAMES.getOrDefault(format, format));
            for (final String field : fields) {
                final String pattern = patternOf(type(field));
                if (!TimePatterns.isEpoch(pattern) && !TimePatterns.hasZone(pattern)) {
                    timeExamples.put(field, values.get(field).stream().limit(5).toList());
                    notes.add("'" + field + "' has no time zone or offset. " + NO_ZONE);
                }
            }
            common.add(entry);
            taken.addAll(fields);
            chosenTimes.addAll(fields);
            return timeField;
        }

        // The time fields EventTime/TimeCreated doesn't read, nor anything else (in rest), that only say again the
        // time it reads: in every record, the same instant (or the same shifted by a whole zone offset, a local copy
        // of a UTC time), a date and a time of day together counted as one (e.g. a proxy's date and time columns, left
        // unread beside its x-cs-timestamp, would otherwise be logged to the Error streams as fields no rule reads). A
        // time saying something else (a session's start, a log's receipt) stays to be
        // mapped, as does one named as a start or a creation (the sample's values may agree by chance), and any where
        // a record lacks the time EventTime reads.
        private List<String> unusedTimes(final List<String> rest) {
            if (chosenTimes.isEmpty()
                || !records.stream().allMatch(r -> chosenTimes.stream().anyMatch(f -> EventTimes.held(r, f)))) {
                return List.of();
            }
            final List<String> unused = new ArrayList<>();
            for (final String name : usableTimes) {
                if (chosenTimes.contains(name) || !rest.contains(name)) {
                    continue;
                }
                // A time named as a period's start or a creation may say something else, the sample's values aside.
                if (fullTime(name) && EventTimes.rank(timeKey(name)) != EventTimes.Rank.AMBIGUOUS
                    && sameTime(List.of(name))) {
                    unused.add(name);
                } else if (!fullTime(name) && clockField != null && !chosenTimes.contains(clockField)
                           && rest.contains(clockField) && sameTime(List.of(name, clockField))) {
                    unused.add(name);
                    unused.add(clockField);
                }
            }
            return unused.stream().distinct().toList();
        }

        // Whether these fields (one time, or a date and a time of day) hold the time EventTime reads in every record
        // that has them: the same instant, or one shifted by the same whole quarter hours in each.
        private boolean sameTime(final List<String> fields) {
            Long shift = null;
            int compared = 0;
            for (final Map<String, Object> record : records) {
                if (fields.stream().noneMatch(f -> EventTimes.held(record, f))) {
                    continue;
                }
                final Long theirs = instant(record, fields);
                final Long chosen = instant(record, chosenTimes.size() == 2 && !fullTime(chosenTimes.getFirst())
                        ? chosenTimes
                        : chosenTimes.stream().filter(f -> EventTimes.held(record, f)).limit(1).toList());
                if (theirs == null || chosen == null) {
                    return false;
                }
                // To the second: one may carry a fraction the other doesn't.
                final long gap = theirs / 1_000L - chosen / 1_000L;
                if (shift == null) {
                    shift = gap;
                }
                if (gap != shift || gap % QUARTER_HOUR_SECONDS != 0 || Math.abs(gap) > MAX_OFFSET_SECONDS) {
                    return false;
                }
                compared++;
            }
            return compared > 0;
        }

        // A record's time from one field, or a date and a time of day joined; null if it doesn't parse.
        private Long instant(final Map<String, Object> record, final List<String> fields) {
            if (fields.isEmpty() || fields.stream().anyMatch(f -> !EventTimes.held(record, f))) {
                return null;
            }
            if (fields.size() == 1) {
                return TimePatterns.epochMillis(patternOf(type(fields.getFirst())), String.valueOf(record.get(
                        fields.getFirst())));
            }
            final String clock = ToolText.strip(String.valueOf(record.get(fields.get(1)))).split("\\.", 2)[0];
            return TimePatterns.epochMillis(patternOf(type(fields.getFirst())) + " HH:mm" + (ToolText.count(clock,
                    ":") == 2
                    ? ":ss"
                    : ""), ToolText.strip(String.valueOf(record.get(fields.getFirst()))) + " " + clock);
        }

        // The time_format of a time field.
        private String formatName(final String name) {
            final String pattern = patternOf(type(name));
            return TimePatterns.EPOCH_NAMES.getOrDefault(pattern, pattern);
        }

        // Two or more times each as likely the event's as the one chosen, each in nearly every record and not the
        // same values: put to the agent, with what tells them apart (B10). rule is null for the whole sample.
        private void candidatesOf(final String chosen,
                                  final List<Map<String, Object>> scope,
                                  final String rule,
                                  final Map<String, Object> entry) {
            final List<String> alike = usableTimes.stream()
                    .filter(n -> timeOrder(n) == timeOrder(chosen) && !n.equals(chosen) && fullTime(n)
                                 && fullTime(chosen) && EventTimes.share(n, scope) >= CANDIDATE_SHARE
                                 && type(n).contains("H") == type(chosen).contains("H")
                                 && scope.stream().anyMatch(r -> EventTimes.held(r, n) && EventTimes.held(r, chosen)
                                                                 && !r.get(n).equals(r.get(chosen))))
                    .toList();
            if (alike.isEmpty() || (rule == null && EventTimes.share(chosen, scope) < CANDIDATE_SHARE)) {
                return;
            }
            final List<String> fields = new ArrayList<>(List.of(chosen));
            fields.addAll(alike);
            final Map<String, String> formats = new LinkedHashMap<>();
            final Map<String, String> keys = new LinkedHashMap<>();
            fields.forEach(n -> {
                formats.put(n, formatName(n));
                keys.put(n, timeKey(n));
            });
            final Map<String, Object> candidate = new LinkedHashMap<>();
            if (rule != null) {
                candidate.put("rule", rule);
            }
            candidate.put(FIELDS, EventTimes.evidence(fields, formats, scope, keys));
            timeCandidates.add(candidate);
            if (entry != null) {
                // The choice can't be left unmade (otherwise the agent keeps the draft's first without a word).
                entry.put(CHOOSE_FROM, new ArrayList<>(fields));
            }
            notes.add((rule == null
                    ? "The records' "
                    : "Rule '" + rule + "': its records' ") + reprs(fields) + " could each be the event's time; "
                      + "drafted with '" + chosen + "', its entry marked " + CHOOSE_FROM + ", which "
                      + "build_translation_xslt refuses until you choose. " + TIME_CANDIDATES + " says what tells "
                      + "them apart: choose one (changes=: the entry with its field, without " + CHOOSE_FROM + "), "
                      + "say which and why, and ask the user if unsure.");
        }

        // A kind whose records lack the common time: its own, from the times its records hold, best first, and a
        // choice put to the agent where two are alike.
        private void kindTime(final Map<String, Object> rule, final List<Map<String, Object>> ofKind) {
            if (chosenTimes.isEmpty() || ofKind.isEmpty()
                || ofKind.stream().allMatch(r -> chosenTimes.stream().anyMatch(f -> EventTimes.held(r, f)))) {
                return;
            }
            final String best = usableTimes.stream()
                    .filter(n -> !chosenTimes.contains(n) && ofKind.stream().anyMatch(r -> EventTimes.held(r, n)))
                    .findFirst()
                    .orElse(null);
            if (best == null) {
                return;
            }
            final String name = (String) rule.get("name");
            final Map<String, Object> entry = dict(PATH, "EventTime/TimeCreated", FIELD, best, "time_format",
                    formatName(best));
            final List<Map<String, Object>> fields = new ArrayList<>(JsonValues.maps(rule.get(FIELDS)));
            fields.removeIf(field -> best.equals(field.get(FIELD)));
            fields.addFirst(entry);
            rule.put(FIELDS, fields);
            final String pattern = patternOf(type(best));
            if (!TimePatterns.isEpoch(pattern) && !TimePatterns.hasZone(pattern)) {
                timeExamples.put(best, values.get(best).stream().limit(5).toList());
            }
            notes.add("Rule '" + name + "': its records have no " + reprs(chosenTimes) + ", so its time is '" + best
                      + "'.");
            candidatesOf(best, ofKind, name, entry);
        }

        // Every timestamp field, what it is taken for, and which EventTime/TimeCreated reads (B11): when there is
        // more than one, or the one chosen may not be the event's.
        private void timesNote(final List<String> stamps) {
            final boolean sure = chosenTimes.stream()
                    .allMatch(n -> EventTimes.rank(timeKey(n)) == EventTimes.Rank.EVENT || timeOrder(n) / 2 == 0);
            if (stamps.size() < 2 && sure) {
                return;
            }
            final List<String> said = new ArrayList<>();
            for (final String name : stamps) {
                final String where = containerFields.contains(name)
                        ? "the container's, "
                        : containerFields.isEmpty()
                                ? ""
                                : "the record's own, ";
                said.add("'" + name + "' (" + where + EventTimes.rank(timeKey(name)).said() + ", in "
                         + EventTimes.share(name, records) + "% of records, " + formatName(name) + ")");
            }
            notes.add("Timestamp fields: " + String.join("; ", said) + ". EventTime/TimeCreated reads " + (chosenTimes
                    .isEmpty()
                    ? "none of them"
                    : reprs(chosenTimes)) + ".");
        }

        private void joinedTime(final String timeField, final String clock) {
            final String datePattern = patternOf(type(timeField));
            final List<String> clocks = values.get(clock);
            String seconds = clocks.stream().allMatch(v -> ToolText.count(v, ":") == 2)
                    ? ":ss"
                    : "";
            // A fraction of a second the clock values carry is kept, at their width.
            final Set<Integer> widths = new LinkedHashSet<>();
            clocks.stream().filter(v -> v.contains("."))
                    .forEach(v -> widths.add(ToolText.len(ToolText.strip(v).split("\\.", 2)[1])));
            if (!seconds.isEmpty() && widths.size() == 1
                && clocks.stream().filter(v -> !ToolText.isBlank(v)).allMatch(v -> v.contains("."))) {
                seconds += "." + "S".repeat(widths.iterator().next());
            }
            common.add(dict(PATH, "EventTime/TimeCreated",
                    "xpath", "concat(" + selector(mapping, timeField) + ", ' ', " + selector(mapping, clock) + ")",
                    "time_format", datePattern + " HH:mm" + seconds));
            taken.add(timeField);
            taken.add(clock);
            notes.add("'" + timeField + "' and '" + clock + "' are joined for EventTime/TimeCreated. " + NO_ZONE);
        }

        @SuppressWarnings("unchecked")
        private void fieldTime(final String timeField) {
            final String pattern = patternOf(type(timeField));
            final Map<String, Object> entry = dict(PATH, "EventTime/TimeCreated", FIELD, timeField);
            final String timeType = type(timeField);
            // Only times alike: an object's never, nor a container's beside the record's own.
            final List<String> covered = covering(timeField, n -> timeType.equals(type(n))
                                                                  && usableTimes.contains(n)
                                                                  && timeOrder(n) == timeOrder(timeField));
            readFrom(entry, covered);
            chosenTimes.addAll(covered);
            if (TimePatterns.EPOCH_NAMES.containsKey(pattern)) {
                entry.put("time_format", TimePatterns.EPOCH_NAMES.get(pattern));
            } else {
                entry.put("time_format", pattern);
                if (!TimePatterns.hasZone(pattern)) {
                    // The zone the source writes in is the user's to say: never assumed.
                    timeExamples.put(timeField, values.get(timeField).stream().limit(5).toList());
                    notes.add("'" + timeField + "' has no time zone or offset. " + NO_ZONE);
                }
            }
            common.add(entry);
            taken.add(timeField);
            if (pattern.contains("VV") && entry.containsKey(FIELD)) {
                // The time names its region (Australia/Sydney): converted to UTC by it, and the zone kept with the
                // event, where the schema has it.
                ((List<Map<String, Object>>) mapping.computeIfAbsent(EXTRACT, k -> new ArrayList<>()))
                        .add(dict(FIELD, timeField, "regex", "([A-Z][a-z]+/[A-Za-z_]+)\\]?\\s*$", NAMES,
                                new ArrayList<>(List.of("time_zone"))));
                common.add(dict(PATH, TIME_ZONE_PATH, FIELD, "time_zone"));
                notes.add("'" + timeField + "' names its time zone: kept as " + TIME_ZONE_PATH + ".");
            }
        }

        private void timeZoneField() {
            final String zoneField = names.stream()
                    .filter(n -> !taken.contains(n) && !values.get(n).isEmpty()
                                 && values.get(n).stream().filter(v -> !ToolText.isBlank(v))
                                         .allMatch(v -> ToolText.fullmatch(ZONE_NAME, ToolText.strip(v))
                                                        // A zone Stroom reads, not any Word/Word (e.g. Windows'
                                                        // CategoryId, Logon/Logoff, taken for zone names).
                                                        && !ZoneSource.unreadable(ToolText.strip(v)))
                                 && values.get(n).stream().anyMatch(v -> !ToolText.isBlank(v)))
                    .findFirst()
                    .orElse(null);
            if (zoneField != null && common.stream().noneMatch(e -> TIME_ZONE_PATH.equals(e.get(PATH)))) {
                // A field of IANA zone names (by its values): the zone the source's times are in, kept with the
                // event.
                common.add(dict(PATH, TIME_ZONE_PATH, FIELD, zoneField));
                taken.add(zoneField);
                zoneFieldName = zoneField;
                zoneNames.addAll(new LinkedHashSet<>(values.get(zoneField).stream()
                        .filter(v -> !ToolText.isBlank(v))
                        .map(ToolText::strip)
                        .toList()));
                notes.add("'" + zoneField + "' holds time zone names: kept as " + TIME_ZONE_PATH + "; if the times "
                          + "have no zone of their own, read them in it (timezone on EventTime/TimeCreated).");
            }
        }

        // Only what the user (or a standing instruction) gives: otherwise the source's name goes in as the System/Name
        // unasked, and the user is never asked for either. A placeholder left in is refused on saving.
        private void system(final String systemName, final String environment, final String timeField) {
            common.add(dict(PATH, "EventSource/System/Name", VALUE, firstText(systemName, null,
                    SYSTEM_NAME_PLACEHOLDER)));
            common.add(dict(PATH, "EventSource/System/Environment", VALUE, firstText(environment, null,
                    ENVIRONMENT_PLACEHOLDER)));
            if (!LocalCheck.hasText(systemName) || !LocalCheck.hasText(environment)) {
                notes.add(systemNote(null));
            }
        }

        private static String firstText(final String first, final String second, final String otherwise) {
            if (LocalCheck.hasText(first)) {
                return first;
            }
            return LocalCheck.hasText(second)
                    ? second
                    : otherwise;
        }

        // The fields placed by their names (FieldHomes), each home only where the build's schema has its element
        // (event-logging 3.5.2 has no EventSource/SessionId): otherwise the field stays Data.
        private void homes(final DetailCheck detailCheck) {
            for (final FieldHomes.Home home : FieldHomes.HOMES) {
                if (detailCheck != null && !detailCheck.hasElement(home.path())) {
                    continue;
                }
                // A name that is a user only by its values (subject) fits the user home when they read as one.
                final boolean byValue = FieldHomes.USER_ID.equals(home.path());
                // An address home by name only where the values are addresses too (a field named for an address holding
                // a host name, or a service's name, fails the schema's IP pattern).
                final boolean address = home.path().endsWith("/IPAddress");
                // Generator by its name and its values' shape: the names of what
                // emitted the events, which may differ per record.
                final boolean generator = GENERATOR.equals(home.path());
                final Pattern regex = generator
                        ? FieldHomes.GENERATOR_NAMES
                        : home.regex();
                final Predicate<String> named = n -> !"empty".equals(type(n)) && (FieldHomes.matches(regex, n)
                        || byValue && FieldHomes.matches(FieldHomes.USER_BY_VALUE, n)
                           && FieldHomes.readsAsIdentifiers(values.get(n)));
                // A long rendering of many lines restating the fields (Windows' rendered Message) is no Description; a
                // short one-line one (Log Analytics' Activity) is.
                final boolean described = DESCRIPTION.equals(home.path());
                final Predicate<String> fits = n -> named.test(n) && (!address || addresses(values.get(n)))
                                                    && !(described && FieldHomes.longRenderings(values.get(n)))
                                                    && (!generator || generatorVerdict(n) == GENERATOR_NAMES);
                if (generator) {
                    generatorNotes(named, fits);
                }
                if (described) {
                    names.stream().filter(n -> !taken.contains(n) && named.test(n)
                                               && FieldHomes.longRenderings(values.get(n))).findFirst()
                            .ifPresent(n -> notes.add(ToolText.repr(n) + " is a long rendering of many lines (its "
                                                      + "values " + FieldHomes.LONG_RENDERING_LINES + " lines or "
                                                      + "more and " + FieldHomes.LONG_RENDERING_CHARACTERS
                                                      + " characters or more): not the event's Description, which "
                                                      + "the fields it restates and the event type's description "
                                                      + "say."));
                }
                if (address) {
                    // Not a name the Generator takes (a Windows event's Source).
                    final String unfit = names.stream().filter(n -> !taken.contains(n) && named.test(n)
                                                                    && !fits.test(n) && !generatorCandidate(n))
                            .findFirst()
                            .orElse(null);
                    if (unfit != null && !splitAddressPort(unfit, home.path(), fits)) {
                        notes.add("Worth a look: " + ToolText.repr(unfit) + " is named as " + home.path() + " would "
                                  + "be, but its values aren't IP addresses (e.g. "
                                  + ToolText.repr(values.get(unfit).getFirst()) + "): not placed there; map it to "
                                  + "the element that means it, or keep it as Data.");
                    }
                }
                final String field = names.stream()
                        .filter(n -> !taken.contains(n) && fits.test(n))
                        .findFirst()
                        .orElse(null);
                if (field == null) {
                    continue;
                }
                final List<String> fields = covering(field, fits);
                if (GENERATOR.equals(home.path()) && unfilledIn(fields, home.path())) {
                    continue;
                }
                common.add(readFrom(dict(PATH, home.path(), FIELD, field), fields));
            }
            eventId();
            descriptionNote();
            if (common.stream().noneMatch(e -> GENERATOR.equals(e.get(PATH)))) {
                common.add(dict(PATH, GENERATOR, VALUE, firstText(sourceName, null, GENERATOR_PLACEHOLDER)));
            }
            if (common.stream().noneMatch(e -> ((String) e.get(PATH)).startsWith("EventSource/Device/"))) {
                // Required by the schema ("Leave it empty" fails validation).
                notes.add(noHostNote(path -> ""));
            }
        }

        // A field named for an address whose values are every one an address with a port, where no field fits the
        // address's element: split by an extract as a text's pairs are read (<field>.address, <field>.port), the
        // address placed there and the port beside it (otherwise e.g. '203.0.113.10:443' is refused by the schema's IP
        // pattern). False, and nothing done, otherwise.
        @SuppressWarnings("unchecked")
        private boolean splitAddressPort(final String field, final String path, final Predicate<String> fits) {
            // A placeholder for none (`-`, `N/A`) is no value either way: the extract leaves it unread.
            final List<String> held = NullSafe.list(values.get(field)).stream()
                    .filter(value -> !Placeholders.isKnown(ToolText.strip(value)))
                    .toList();
            if (!IpAddresses.addressPorts(held) || names.stream().anyMatch(n -> !taken.contains(n) && fits.test(n))) {
                return false;
            }
            final String address = field + IpAddresses.ADDRESS_SUFFIX;
            final String port = field + IpAddresses.PORT_SUFFIX;
            final Map<String, Object> split = dict(FIELD, field, "regex", IpAddresses.splitRegex(held), NAMES,
                    new ArrayList<>(List.of(address, port)));
            withPairs(records, List.of(split), matches);
            ((List<Map<String, Object>>) mapping.computeIfAbsent(EXTRACT, k -> new ArrayList<>())).add(split);
            survey();
            taken.add(field);
            notMapped.add(field);
            common.add(readFrom(dict(PATH, path, FIELD, address), List.of(address)));
            final String portPath = path.substring(0, path.lastIndexOf('/')) + "/Port";
            final boolean portFree = common.stream().noneMatch(e -> portPath.equals(e.get(PATH)));
            if (portFree) {
                common.add(readFrom(dict(PATH, portPath, FIELD, port), List.of(port)));
            }
            notes.add(ToolText.repr(field) + " holds an address and a port (e.g. "
                      + ToolText.repr(held.getFirst()) + "): split through extract into '" + address + "' ("
                      + path + ")" + (portFree
                    ? " and '" + port + "' (" + portPath + ")"
                    : " and '" + port + "'") + "; the field itself isn't mapped.");
            return true;
        }

        // A field named as Generator might be ([FieldHomes#GENERATOR_NAMES]) whose values read as the names of
        // what emitted the events.
        private boolean generatorCandidate(final String name) {
            return !"empty".equals(type(name)) && FieldHomes.matches(FieldHomes.GENERATOR_NAMES, name)
                   && generatorVerdict(name) == GENERATOR_NAMES;
        }

        // What a field's values read as, for Generator: the build's source type field never is one (it says which
        // source type a record is, not what emitted it).
        private GeneratorValues.Verdict generatorVerdict(final String name) {
            final String sourceTypeField = catalogue == null || catalogue.scope() == null
                    ? null
                    : catalogue.scope().sourceTypeField();
            if (sourceTypeField != null && (name.equals(sourceTypeField)
                                            || name.equals(sourceTypeField.replace('>', '.'))
                                            || name.equals(sourceTypeField.replace('>', '/')))) {
                return GeneratorValues.Verdict.NOT_NAMES;
            }
            return GeneratorValues.of(values.get(name));
        }

        // Where Generator is unclear, the draft says so and leaves it to the agent and the user: a field named as it
        // whose values don't read as what emitted the events (a logger's class, a process's path), or more than one
        // field that might be it.
        private void generatorNotes(final Predicate<String> named, final Predicate<String> fits) {
            final List<String> candidates = names.stream().filter(n -> !taken.contains(n) && named.test(n)).toList();
            for (final String name : candidates) {
                final List<String> held = values.get(name);
                // A field of addresses (a firewall's source) is plainly no Generator: nothing to say.
                if (!fits.test(name) && !(!held.isEmpty() && addresses(held))) {
                    final GeneratorValues.Verdict verdict = generatorVerdict(name);
                    notes.add(ToolText.repr(name) + " would be " + GENERATOR + " by its name, but "
                              + verdict.why() + (held.isEmpty()
                            ? ""
                            : " (e.g. " + ToolText.repr(held.getFirst()) + ")")
                              + ": not drafted there. Generator is what emitted the event (an application, a "
                              + "service, an OS component), and may differ per record; if no field names it, it "
                              + "is a constant, so ask the user what writes these events."
                              + (verdict == GeneratorValues.Verdict.COMPONENT_PATHS
                            ? " " + COMPONENT_HOME
                            : ""));
                }
            }
            final List<String> fitting = candidates.stream().filter(fits).toList();
            if (fitting.size() > 1) {
                notes.add("More than one field may be " + GENERATOR + ": " + reprs(fitting) + "; the draft reads "
                          + ToolText.repr(fitting.getFirst()) + ". Map the one naming what emitted each event.");
            }
        }

        // The record's own id (EventSource/EventId), told by shape and the element's name alone: a field
        // whose name ends in id, holding a value in nine records in ten, every value different and id-like (at least
        // EVENT_ID_LENGTH characters, a digit among them: a GUID, a long number). One such field is drafted; several
        // are named for the agent to choose, none said nothing of.
        private void eventId() {
            if (common.stream().anyMatch(e -> EVENT_ID.equals(e.get(PATH))) || records.size() < MIN_ID_RECORDS) {
                return;
            }
            final List<String> ids = names.stream()
                    .filter(n -> !taken.contains(n) && ToolText.search(ID_NAME, DataNames.itemName(n))
                                 && recordId(values.get(n)))
                    .toList();
            if (ids.size() == 1) {
                common.add(dict(PATH, EVENT_ID, FIELD, ids.getFirst()));
                taken.add(ids.getFirst());
            } else if (ids.size() > 1) {
                notes.add("Fields that may each be the record's own id (EventSource/EventId): " + reprs(ids)
                          + ", every value different: map the one that identifies the record, if any.");
            }
        }

        // Whether values are a record id's: one in (nearly) every record, each different, id-like.
        private boolean recordId(final List<String> held) {
            if (held.size() < ID_SHARE * records.size() || new HashSet<>(held).size() != held.size()) {
                return false;
            }
            return held.stream().allMatch(value -> value.length() >= EVENT_ID_LENGTH
                                                   && value.chars().anyMatch(Character::isDigit)
                                                   && value.chars().noneMatch(Character::isWhitespace)
                                                   && !IpAddresses.isAddress(value));
        }

        // Whether most of a field's values (nine in ten) are IP addresses.
        private static boolean addresses(final List<String> held) {
            if (held == null || held.isEmpty()) {
                return true;
            }
            // A placeholder for none (`-`, `N/A`) is no value either way.
            final List<String> given = held.stream().map(ToolText::strip).filter(value -> !Placeholders.isKnown(value))
                    .toList();
            final long ips = given.stream().filter(IpAddresses::isAddress).count();
            return ips >= ID_SHARE * given.size();
        }

        // Whether the fields are empty in every sample record of some event type of the catalogue: the schema
        // requires Generator, and an entry reading them would leave it out of those events. E.g. 'app' (the window an
        // endpoint log's focus events name) drafted as the Generator of all 11 event types would be filled in two of
        // them; the draft's constant stands instead, and the note says why.
        private boolean unfilledIn(final List<String> fields, final String path) {
            final Function<Map<String, Object>, Object> typeOf = eventTypeOf();
            if (typeOf == null) {
                return false;
            }
            final Map<String, Boolean> filled = new LinkedHashMap<>();
            for (final Map<String, Object> record : records) {
                final Object type = typeOf.apply(record);
                if (type instanceof final EventType eventType) {
                    filled.merge(eventType.typeId(), fields.stream().anyMatch(f -> JsonValues.truthy(record.get(f))),
                            Boolean::logicalOr);
                }
            }
            final List<String> empty = filled.entrySet().stream()
                    .filter(entry -> !entry.getValue())
                    .map(Map.Entry::getKey)
                    .toList();
            if (empty.isEmpty()) {
                return false;
            }
            notes.add(reprs(fields) + " would be " + path + " by " + (fields.size() == 1
                    ? "its name"
                    : "their names") + ", but " + (fields.size() == 1
                    ? "is"
                    : "are") + " empty in every sample record of " + empty.size() + " of the " + filled.size()
                      + " event types (" + String.join(", ", empty.subList(0, Math.min(5, empty.size())))
                      + (empty.size() > 5
                    ? ", ..."
                    : "") + "): the schema requires " + path + ", so it is a constant instead (ask the user what "
                      + "writes these events, or keep the constant), and " + reprs(fields) + " is left for the "
                      + "rules whose records hold " + (fields.size() == 1
                    ? "it"
                    : "them") + ".");
            return true;
        }

        // Several user fields in a record (who acted, who it was done to): the actor's in EventSource/User where
        // their names say which is which (Subject*, Target*), and the agent asked to decide kind by kind.
        private void users() {
            final List<String> named = names.stream()
                    .filter(n -> !"empty".equals(type(n)) && !n.contains("//") && FieldHomes.keys(n).stream()
                            .anyMatch(k -> ToolText.search(USER_FIELD, k)))
                    .toList();
            // Only fields in a record together: one user in two shapes' fields (user, message.user) isn't several.
            final List<String> users = named.stream()
                    .filter(n -> records.stream().anyMatch(r -> JsonValues.truthy(r.get(n)) && named.stream()
                            .anyMatch(m -> !m.equals(n) && JsonValues.truthy(r.get(m)))))
                    .toList();
            if (users.size() < 2) {
                return;
            }
            final Map<String, Object> user = common.stream()
                    .filter(e -> "EventSource/User/Id".equals(e.get(PATH)) && e.get(FIELD) != null)
                    .findFirst()
                    .orElse(null);
            final String actor = users.stream().filter(n -> role(n).equals("actor")).findFirst().orElse(null);
            if (user != null && actor != null && !"actor".equals(role((String) user.get(FIELD)))) {
                // The field it replaces is left for the rules (as Data until the agent places it), not lost.
                taken.remove((String) user.get(FIELD));
                taken.add(actor);
                user.put(FIELD, actor);
            }
            final List<String> said = users.stream().map(n -> "'" + n + "' (" + role(n) + ")").toList();
            notes.add("Records hold several user fields: " + String.join(", ", said) + ". EventSource/User is who "
                      + "acted" + (user == null
                    ? ""
                    : " (drafted as '" + user.get(FIELD) + "')") + "; for each kind, decide which field is the "
                      + "actor and which the user or account acted on, and map that one in the action element (e.g. "
                      + "Authenticate/User/Id, or the object a Create, Update or Delete names), not as Data.");
        }

        // Records tied by a correlation id that two or more of them share (one change written as several records):
        // each mapped alone first, as drafted; pairing them is the agent's to propose once it knows the source.
        private void correlated() {
            for (final String name : names) {
                if (FieldHomes.keys(name).stream().noneMatch(k -> ToolText.search(CORRELATION, k))) {
                    continue;
                }
                final List<String> held = values.get(name);
                final long shared = JsonValues.counted(held).values().stream().filter(count -> count > 1).count();
                if (shared > 0) {
                    notes.add("'" + name + "' ties records together (" + shared + " of its values are in more than "
                              + "one record): such records may be one change written as several (a value removed "
                              + "and a value added, a request and its response). Each is mapped alone as drafted; "
                              + "keep the id as Data, and if the user wants them as one event, say how they pair "
                              + "before changing the rules.");
                    return;
                }
            }
        }

        // A user field's role by its name's prefix: actor, affected, or unsaid.
        private static String role(final String name) {
            for (final String key : FieldHomes.keys(name)) {
                if (ToolText.search(ACTOR, key)) {
                    return "actor";
                }
                if (ToolText.search(AFFECTED, key)) {
                    return "affected";
                }
            }
            return "unsaid";
        }

        // What the notes say of the event's message: where the draft put it, or, if it found none, a field of free text
        // that may be it (with neither said, the message, a CEF msg or a ticket's comment, can go into a Document's
        // Description or a Data entry).
        private void descriptionNote() {
            final Optional<Object> mapped = common.stream()
                    .filter(e -> DESCRIPTION.equals(e.get(PATH)) && e.get(FIELD) != null)
                    .map(e -> e.get(FIELD))
                    .findFirst();
            if (mapped.isPresent()) {
                // A message some of whose values hold pairs or JSON (fewer than the draft reads for all of them): where
                // a rule reads their parts, its Description is what they leave over, never the whole body (the note
                // must not say to keep it whole everywhere).
                final Optional<String> withParts = NullSafe.list(values.get(String.valueOf(mapped.get()))).stream()
                        .filter(DraftMapping::holdsParts)
                        .findFirst();
                if (withParts.isPresent()) {
                    notes.add("'" + mapped.get() + "' reads as each event's message, so it is " + DESCRIPTION
                              + ", the event's own description, rather than an object's Description or a Data entry. "
                              + "Some of its values hold key/value pairs or JSON (e.g. "
                              + ToolText.repr(ToolText.head(withParts.get(), PARTS_EXAMPLE)) + "): where a rule "
                              + "reads those parts, its Description is the prose they leave over (an extract group), "
                              + "else the event type's description, never the whole message.");
                    return;
                }
                notes.add("'" + mapped.get() + "' reads as each event's message, so it is " + DESCRIPTION
                          + ", the event's own description: keep it there in every rule, rather than in an "
                          + "object's Description or a Data entry.");
                return;
            }
            names.stream()
                    .filter(n -> FREE_TEXT.matcher(n).matches() && !"empty".equals(type(n)))
                    .findFirst()
                    .ifPresent(n -> notes.add("'" + n + "' reads as free text written about each event: if it says "
                                              + "what happened, map it to " + DESCRIPTION + ", the event's own "
                                              + "description, rather than to an object's Description or a Data "
                                              + "entry."));
        }

        // Kinds of event: the first naming field with a handful of values.
        private boolean namesKinds(final String name) {
            final Set<String> kinds = new HashSet<>(values.get(name));
            kinds.removeIf(HeldText::isNil);
            // By its own name or with its parent's (Winlogbeat's event.code is event_code).
            // And by its values: short codes or phrases, not messages or addresses (otherwise e.g. a Synology DSM
            // `event` field of sentences naming the user is drafted as a kind per user and action).
            return FieldHomes.keys(name).stream().anyMatch(k -> ToolText.match(NAMING, k)) && !kinds.isEmpty()
                   && kinds.size() <= MAX_KINDS && repeats(name, kinds.size())
                   && KindFields.messagesNotKinds(name, kinds).isEmpty();
        }

        // Past 64 values, kinds repeat: each value in two records or more on average. With a limit of 200, a mail
        // log's msgid (a message's id, a value a record) would be drafted as 200 kinds.
        private boolean repeats(final String name, final int kinds) {
            final long held = values.get(name).stream().filter(value -> !HeldText.isNil(value)).count();
            return kinds <= FEW_KINDS || kinds * 2L <= held;
        }

        // Whether each of the field's values is in one record only, over EACH_ONCE_RECORDS records or more: an
        // identifier's shape, such as a message's id. Fewer records each of another kind is usual (a firewall's
        // TRAFFIC and LOGIN), and a short excerpt may show each kind once (an event id each once), so it is only a
        // preference.
        private boolean eachOnce(final String name) {
            final List<String> held = values.get(name).stream()
                    .filter(value -> !HeldText.isNil(value))
                    .toList();
            return held.size() >= EACH_ONCE_RECORDS && new HashSet<>(held).size() == held.size();
        }

        // A field with only nil values names no kind (e.g. syslog's msgid, always '-', would be taken over an action
        // field).
        // One number, the same in every record, names no kind (a word may: SYSTEM, its actions split in another
        // field), e.g. a Windows EventID always 1000 would be taken over the category in the text's pairs (Event:
        // [User], [Secret]...).
        private boolean oneNumber(final String name) {
            final Set<String> kinds = new LinkedHashSet<>(values.get(name));
            kinds.removeIf(HeldText::isNil);
            return kinds.size() == 1 && !ToolText.search(LETTER, kinds.iterator().next());
        }

        private Object commonSource(final String path) {
            return common.stream()
                    .filter(e -> path.equals(e.get(PATH)))
                    .map(e -> JsonValues.truthy(e.get(FIELD))
                            ? e.get(FIELD)
                            : e.get(ANY_OF))
                    .findFirst()
                    .orElse(null);
        }

        // The CEF or LEEF header field with the most kinds (more than one, no more than rules are drafted for).
        private String headerKinds() {
            return HEADER_KINDS.stream()
                    .filter(n -> names.contains(n) && !taken.contains(n))
                    .filter(n -> {
                        final int count = kindCount(n);
                        return count > 1 && count <= MAX_KINDS;
                    })
                    .max(Comparator.comparingInt(this::kindCount))
                    .orElse(null);
        }

        private int kindCount(final String name) {
            final Set<String> kinds = new HashSet<>(values.get(name));
            kinds.removeIf(HeldText::isNil);
            return kinds.size();
        }

        // The draft's own rules (the seed catalogue_event_types offers): by the fields named like ones that tell
        // records apart.
        private Kinds kinds() {
            String naming = headerKinds();
            if (naming == null) {
                // A naming field whose values repeat before one with a value a record: otherwise a mail log's msgid
                // (each message's own id) is drafted as the kinds over its action (deliver, reject...).
                naming = names.stream()
                        .filter(n -> !taken.contains(n) && namesKinds(n) && !oneNumber(n) && !eachOnce(n))
                        .findFirst()
                        .orElse(null);
            }
            if (naming == null) {
                naming = names.stream()
                        .filter(n -> !taken.contains(n) && namesKinds(n) && !oneNumber(n))
                        .findFirst()
                        .orElse(null);
            }
            if (naming == null) {
                naming = names.stream().filter(n -> !taken.contains(n) && namesKinds(n)).findFirst().orElse(null);
            }
            if (naming == null) {
                // No field named like one: by how the fields' values behave, a field whose few values part the records
                // into groups of different fields, as the survey chooses its kind fields (KindFields; otherwise e.g. a
                // held text's `pxEventType` is drafted as one 'other' event). Not
                // before a named field: a protocol parts a firewall's records too (ports or none), but names no kind.
                final List<String> parting = KindFields.splitting(records, names.stream()
                        .filter(n -> !taken.contains(n))
                        .toList());
                if (!parting.isEmpty()) {
                    return kindsBy(parting);
                }
            }
            return kindsBy(naming == null
                    ? List.of()
                    : covering(naming, this::namesKinds));
        }

        // The kinds, each a value of the naming fields: rules a kind, and the fields left for Data.
        private Kinds kindsBy(final List<String> namings) {
            if (!namings.isEmpty()) {
                common.add(readFrom(dict(PATH, "EventDetail/TypeId", FIELD, namings.getFirst()), namings));
            }
            final List<String> rest = names.stream()
                    .filter(n -> !taken.contains(n) && !"empty".equals(type(n)))
                    .toList();
            // (naming field, kind): each shape's kinds, from the records the earlier naming fields leave out.
            final List<String[]> pairs = new ArrayList<>();
            for (int i = 0; i < namings.size(); i++) {
                final String n = namings.get(i);
                final List<String> earlier = namings.subList(0, i);
                final List<String> own = new ArrayList<>();
                for (final Map<String, Object> record : records) {
                    // A nil value (NULL, n/a, -) names no kind: such records are left to the catch-all.
                    if (JsonValues.truthy(record.get(n)) && !HeldText.isNil((String) record.get(n))
                        && earlier.stream().noneMatch(m -> JsonValues.truthy(record.get(m)))) {
                        own.add((String) record.get(n));
                    }
                }
                JsonValues.mostCommon(JsonValues.counted(own)).stream().limit(MAX_KINDS)
                        .forEach(v -> pairs.add(new String[]{n, v}));
            }
            final List<String> kinds = pairs.stream().map(pair -> pair[1]).toList();
            final List<Map<String, Object>> rules = new ArrayList<>();
            final List<String> recognised = new ArrayList<>();
            final Set<String> usedNames = new HashSet<>();
            final Object user = commonSource("EventSource/User/Id");
            final Object message = commonSource("EventDetail/Description");
            for (final String[] pair : pairs) {
                final int before = rules.size();
                kindRules(pair[0], pair[1], rest, user, message, usedNames, rules, recognised);
                if (rules.size() > before) {
                    kindTime(rules.getLast(), records.stream().filter(r -> pair[1].equals(r.get(pair[0]))).toList());
                }
            }
            if (!recognised.isEmpty()) {
                notes.add("Drafted from the sample's values (check them): " + String.join("; ", recognised) + ".");
            }
            return new Kinds(namings, rest, !pairs.isEmpty(), kinds, rules);
        }

        @SuppressWarnings({"checkstyle:ParameterNumber", "unchecked"})
        private void kindRules(final String naming,
                               final String kind,
                               final List<String> rest,
                               final Object user,
                               final Object message,
                               final Set<String> usedNames,
                               final List<Map<String, Object>> rules,
                               final List<String> recognised) {
            String name = ToolText.strip(NOT_NAME.matcher(kind).replaceAll("_"), "_").toLowerCase(Locale.ROOT);
            if (name.isEmpty()) {
                name = "event";
            }
            while (usedNames.contains(name)) {
                name += "_";
            }
            usedNames.add(name);
            final List<Map<String, Object>> ofKind = records.stream().filter(r -> kind.equals(r.get(naming))).toList();
            // A kind named as an authentication. No product's codes are known here (the tools
            // hold no one source's handling): what a code means comes from the agent, the user's documentation
            // (source notes) and the user.
            if (ToolText.search(AUTH, kind)) {
                final String action = ToolText.search(LOGOFF, kind)
                        ? "Logoff"
                        : "Logon";
                final List<Map<String, Object>> fields = new ArrayList<>();
                fields.add(dict(PATH, "EventDetail/Authenticate/Action", VALUE, action));
                if (JsonValues.truthy(user)) {
                    final Map<String, Object> entry = dict(PATH, "EventDetail/Authenticate/User/Id");
                    entry.putAll(ActionRules.read(user));
                    fields.add(entry);
                }
                fields.addAll(dataEntries("Authenticate", held(ofKind, rest)));
                rules.add(kindRule(name, naming, kind, fields));
                return;
            }
            // The kind's own records often show its actions in another field (a firewall's TRAFFIC: action ALLOW
            // or DENY; ADMIN: LOGIN_SUCCESS, LOGOUT, CONFIG_CHANGE): a rule per action, before the kind's own rule.
            ActionRules.Found found = ActionRules.actionRules(ofKind, names,
                    List.of(dict(FIELD, naming, "equals", kind)), name, user, message, Set.of(naming), null);
            if (found.rules().isEmpty()) {
                // The kind itself may be the action (CONNECT, DENY): split on the naming field.
                found = ActionRules.actionRules(ofKind, names, List.of(), "", user, message, Set.of(), naming);
            }
            for (final Map<String, Object> foundRule : found.rules()) {
                // The rest of the record is carried as the action element's Data, as the Unknown rule did.
                final List<Map<String, Object>> fields = (List<Map<String, Object>>) foundRule.get(FIELDS);
                final String firstPath = (String) fields.getFirst().get(PATH);
                final String[] parts = firstPath.split("/", -1);
                final int depth = Math.min(parts.length, firstPath.contains("Network")
                        ? 3
                        : 2);
                final String element = String.join("/", List.of(parts).subList(0, depth));
                final Set<Object> mapped = new HashSet<>();
                fields.forEach(f -> mapped.add(f.get(FIELD)));
                mapped.add(found.split());
                for (final String n : held(taken(ofKind, foundRule), rest)) {
                    if (!mapped.contains(n)) {
                        fields.add(dict(PATH, dataHome(element, n) + "/Data", DATA_NAME, dataName(n), FIELD, n));
                    }
                }
            }
            rules.addAll(found.rules());
            if (!found.rules().isEmpty()) {
                recognised.add(kind + ": " + ActionRules.described(found.rules()));
            }
            if (found.rules().isEmpty() || !found.left().isEmpty()) {
                final List<String> kept = held(ofKind, rest);
                // Its records holding none of the rest, the kind field: a rule with no action element fails the
                // mapping (e.g. with event phrases, the message mapped to Description and nothing left).
                rules.add(kindRule(name, naming, kind, dataEntries("Unknown", kept.isEmpty()
                        ? List.of(naming)
                        : kept)));
            }
        }

        // The fields of the rest a rule's records hold: what its Data carries (not the whole rest for every rule, or
        // e.g. 23 SecretServer rules each get the same 63 Data entries, a logon's checkout_id and old_role among them,
        // kept by the agent beside the elements it then maps them to).
        private static List<String> held(final List<Map<String, Object>> taken, final List<String> rest) {
            return rest.stream()
                    .filter(n -> taken.stream()
                            .anyMatch(r -> r.get(n) != null && !ToolText.isBlank(ToolText.str(r.get(n)))))
                    .toList();
        }

        // The records a drafted rule takes, by its conditions (each a field equal to a value, or one of values).
        @SuppressWarnings("unchecked")
        private static List<Map<String, Object>> taken(final List<Map<String, Object>> records,
                                                       final Map<String, Object> rule) {
            final List<Map<String, Object>> when = (List<Map<String, Object>>) rule.getOrDefault("when", List.of());
            return records.stream().filter(r -> when.stream().allMatch(c -> {
                final Object value = r.get(c.get(FIELD));
                final String text = value == null
                        ? null
                        : ToolText.str(value);
                final boolean not = Boolean.TRUE.equals(c.get("not"));
                if (c.get("equals") != null) {
                    return not != ToolText.str(c.get("equals")).equals(text);
                }
                if (c.get("one_of") instanceof final List<?> values) {
                    return not != values.stream().map(ToolText::str).toList().contains(text);
                }
                // Any other test (none the draft writes) is taken as holding.
                return true;
            })).toList();
        }

        // A rule for one kind: the records whose naming field holds it.
        private static Map<String, Object> kindRule(final String name, final String naming, final String kind,
                                                    final List<Map<String, Object>> fields) {
            return dict("name", name, "when", new ArrayList<>(List.of(dict(FIELD, naming, "equals", kind))), FIELDS,
                    fields);
        }

        private List<Map<String, Object>> dataEntries(final String action, final List<String> fields) {
            final List<Map<String, Object>> out = new ArrayList<>();
            fields.forEach(n -> out.add(dict(PATH, "EventDetail/" + action + "/Data", DATA_NAME, dataName(n), FIELD,
                    n)));
            return out;
        }

        // The Name of a field's Data: the item it holds (`TargetUserName`, never a path), told apart from another
        // field's of the same item name over all the records' fields. A key of JSON by its path below the field holding
        // the JSON, told apart from another
        // Data of its event only where one is named alike (DataNames.apartInEvents, once the draft is made).
        private String dataName(final String field) {
            final String key = pairKeys.get(field);
            if (key != null && !DataNames.selectorLike(key)) {
                return key;
            }
            final DataNaming naming = DataNaming.of(mapping);
            if (naming.keysBelowHolder(field) != null) {
                return DataNames.itemName(field, naming);
            }
            if (dataNames == null || dataNamesOf != names) {
                dataNames = DataNames.itemNames(names);
                dataNamesOf = names;
            }
            return dataNames.getOrDefault(field, DataNames.itemName(field));
        }

        // No field names kinds, but every record runs a command (sudo, a job scheduler): Process, not an Unknown
        // placeholder (else sudo is drafted as Unknown, then made Authorise by the agent). Otherwise the rule for
        // the rest. Returns the command field, or null.
        private String commandOrOther(final Kinds kinds, final String naming) {
            final List<Map<String, Object>> rules = kinds.rules();
            final String command = kinds.anyPairs()
                    ? null
                    : kinds.rest().stream().filter(n -> ToolText.match(COMMAND, key(n))).findFirst().orElse(null);
            if (command != null) {
                final List<Map<String, Object>> fields = new ArrayList<>();
                fields.add(dict(PATH, "EventDetail/TypeId", VALUE, "Command"));
                fields.add(dict(PATH, "EventDetail/Process/Action", VALUE, "Execute"));
                fields.add(dict(PATH, "EventDetail/Process/Type", VALUE, "Application"));
                fields.add(dict(PATH, "EventDetail/Process/Command", FIELD, command));
                kinds.rest().stream().filter(n -> !n.equals(command))
                        .forEach(n -> fields.add(dict(PATH, "EventDetail/Process/Data", DATA_NAME, dataName(n), FIELD,
                                n)));
                rules.add(dict("name", "command", FIELDS, fields));
                final boolean runsAs = common.stream().anyMatch(e -> "EventSource/RunAs/Id".equals(e.get(PATH)));
                notes.add("Every record runs a command ('" + command + "'): drafted as Process (Action Execute, Type "
                          + "Application)" + (runsAs
                        ? ", the account it runs as in EventSource/RunAs"
                        : "") + ". Check it, and split the program from its arguments (Process/Arguments) if you "
                          + "want them apart.");
                return command;
            }
            // The rest's Unknown carries what the record has left; with every field mapped already, the kind field
            // (an empty catch-all rule, which has no action element, would fail the whole mapping).
            List<Map<String, Object>> unknownData = dataEntries("Unknown", kinds.rest());
            if (unknownData.isEmpty()) {
                unknownData = dataEntries("Unknown", naming != null
                        ? List.of(naming)
                        : names.subList(0, Math.min(1, names.size())));
            }
            final List<Map<String, Object>> fields = new ArrayList<>();
            if (naming == null) {
                fields.add(dict(PATH, "EventDetail/TypeId", VALUE, "Other"));
            }
            fields.addAll(unknownData);
            // The rule for the records no other rule takes, flagged as the catalogue's catch-all is, so processing
            // logs what it catches (Caught by) from the flag, never by inference.
            rules.add(dict("name", "other", FIELDS, fields, "catch_all", true));
            return null;
        }

        private void shapesNote(final int shapes, final List<String> namings) {
            final List<String> shared = common.stream()
                    .filter(e -> JsonValues.truthy(e.get(ANY_OF)))
                    .map(e -> e.get(PATH) + " from " + String.join(" or ", anyOf(e)))
                    .toList();
            if (shapes > 1 && namings.size() + shared.size() > 0 && (namings.size() > 1 || !shared.isEmpty())) {
                notes.add("The sample's records come in " + shapes + " shapes (their fields differ): each element "
                          + "reads every shape's field in turn (" + String.join("; ", shared) + "), and each "
                          + "shape's kinds have rules. Check them against each file.");
            }
        }

        @SuppressWarnings("unchecked")
        private static List<String> anyOf(final Map<String, Object> entry) {
            return (List<String>) entry.get(ANY_OF);
        }

        private void kindsNote(final Kinds kinds, final String naming, final String command) {
            final boolean unknownKinds = kinds.rules().stream()
                    .anyMatch(r -> JsonValues.truthy(r.get("when")) && JsonValues.maps(r.get(FIELDS)).stream()
                            .anyMatch(f -> ((String) f.get(PATH)).startsWith("EventDetail/Unknown")));
            final String values = String.join(", ", kinds.kinds());
            if (!kinds.kinds().isEmpty() && !unknownKinds) {
                notes.add("One rule per value of " + String.join(" or ", kinds.namings().stream().map(ToolText::repr)
                        .toList()) + " (" + values + "), each with its action element; 'other' catches the rest. "
                          + "Work through the schema problems build_translation_xslt reports: each names what the "
                          + "element takes.");
            } else if (!kinds.kinds().isEmpty()) {
                notes.add("One rule per value of '" + naming + "' (" + values + "): replace each EventDetail/Unknown "
                          + "left by the action element that describes its records (Authenticate, Network, Process, "
                          + "View, Create, Update, Delete, Alert, Send, Receive...), and move its Data entries into "
                          + "that element (e.g. EventDetail/Alert/Data); 'other' catches the rest. Work through the "
                          + "schema problems build_translation_xslt reports: each names what the element takes. "
                          + "Unknown is for records no action element describes, not a way round a schema error; "
                          + "build_translation_xslt refuses it where the values show an action.");
            } else if (command == null) {
                notes.add("No field tells the event types apart: every record is one 'other' event with Unknown/Data. "
                          + "If the records are all one event type (the request or the sample says what), "
                          + "replace Unknown with the action element that describes it (a command run is Process, a "
                          + "logon Authenticate, a file read View...) and move its Data entries into that element; "
                          + "otherwise catalogue the event types (catalogue_event_types) once you know how they are "
                          + "told apart.");
            }
        }

        // With the items of a repeated group read as the records: every field of the enclosing record (not one of
        // the items' own) read with scope record, in entries, conditions and extractions alike, as for_each reads
        // fields relative to the item.
        private void enclosingRecordScoped() {
            final Set<String> enclosing = new HashSet<>(JsonValues.strings(info.get(RECORD_FIELDS)));
            if (enclosing.isEmpty()) {
                return;
            }
            recordScoped(mapping, "common", enclosing);
            recordScoped(mapping, EXTRACT, enclosing);
            recordScoped(mapping, PAIRS, enclosing);
            for (final Map<String, Object> rule : JsonValues.maps(mapping.get(EVENTS))) {
                recordScoped(rule, FIELDS, enclosing);
                recordScoped(rule, "when", enclosing);
            }
            for (final Map<String, Object> drop : JsonValues.maps(mapping.get("drop_when"))) {
                recordScoped(drop, "when", enclosing);
            }
        }

        // The entries under the key, those reading an enclosing record's field given scope record.
        private static void recordScoped(final Map<String, Object> holder,
                                         final String key,
                                         final Set<String> enclosing) {
            if (!(holder.get(key) instanceof final List<?> entries)) {
                return;
            }
            final List<Object> out = new ArrayList<>();
            boolean changed = false;
            for (final Object entry : entries) {
                if (entry instanceof final Map<?, ?> map && map.get(FIELD) instanceof final String field
                    && enclosing.contains(field) && map.get("scope") == null) {
                    final Map<String, Object> scoped = new LinkedHashMap<>();
                    map.forEach((name, value) -> scoped.put(String.valueOf(name), value));
                    scoped.put("scope", "record");
                    out.add(scoped);
                    changed = true;
                } else {
                    out.add(entry);
                }
            }
            if (changed) {
                holder.put(key, out);
            }
        }

        @SuppressWarnings("unchecked")
        private List<String> withNotes(final Map<String, Object> applied, final List<String> rest) {
            final List<String> appliedFields = (List<String>) applied.get(FIELDS);
            final List<String> appliedEvents = (List<String>) applied.getOrDefault(EVENTS, List.of());
            final List<String> said = (List<String>) applied.getOrDefault("unread_fields", List.of());
            final String emptySuffix = ": " + CatalogueTranslation.EMPTY_EVERYWHERE;
            final List<String> empty = said.stream()
                    .filter(field -> field.endsWith(emptySuffix))
                    .map(field -> field.substring(0, field.length() - emptySuffix.length()))
                    .toList();
            final List<String> unread = said.stream().filter(field -> !field.endsWith(emptySuffix)).toList();
            if (!empty.isEmpty()) {
                notes.add("Left out of the rules, as Data and typed alike, being empty in every sampled record: "
                          + String.join(", ", empty) + ".");
            }
            if (!unread.isEmpty()) {
                notes.add("The catalogue names what the draft couldn't use: " + String.join("; ", unread)
                          + ". The fields are " + reprs(names) + ": correct the event type (catalogue_event_types "
                          + "op change) if its user or object is one of them.");
            }
            final boolean catalogued = Boolean.TRUE.equals(applied.get(SourceNotes.CATALOGUED));
            if (catalogued) {
                notes.removeIf(n -> n.startsWith("One rule per value of") || n.startsWith("No field names the kind")
                                    || n.startsWith("Drafted from the sample's values"));
            }
            List<String> left = rest;
            if (!appliedFields.isEmpty() || catalogued) {
                final List<Map<String, Object>> drafted = JsonValues.maps(mapping.get("common"));
                left = rest.stream().filter(n -> drafted.stream().noneMatch(e -> n.equals(e.get(FIELD)))).toList();
            }
            if (!appliedFields.isEmpty()) {
                notes.addFirst("Drafted from the source documentation: " + String.join("; ", appliedFields) + ".");
            }
            if (catalogued) {
                notes.add(Math.min(1, notes.size()), "Drafted from the catalogue of event types: one rule per way "
                                                     + "each event type is recognised, then the catch-all for "
                                                     + "uncatalogued records: " + String.join("; ", appliedEvents)
                                                     + ".");
                final List<String> notInSample = (List<String>) applied.getOrDefault("not_in_sample", List.of());
                if (!notInSample.isEmpty()) {
                    notes.add("Event types no sampled record is recognised as (not in the sample): "
                              + String.join(", ", notInSample) + ".");
                }
                final List<String> unchecked = (List<String>) applied.getOrDefault("unchecked_fields", List.of());
                if (!unchecked.isEmpty()) {
                    notes.add("Read as the vendor documentation has them, for event types no sampled record has, "
                              + "unchecked by the sample (check them on a record of each type once one arrives): "
                              + String.join("; ", unchecked) + ".");
                }
                if (applied.get("uncatalogued") instanceof final Integer count && count > 0) {
                    notes.add(count + " sampled record(s) no event type recognises: the catch-all translates them "
                              + "as Unknown (uncatalogued records).");
                }
                final List<String> keptDrops = (List<String>) applied.getOrDefault("kept_drops", List.of());
                if (!keptDrops.isEmpty()) {
                    notes.add("Kept from the build's latest mapping, as they were: its own drop rules "
                              + String.join(", ", keptDrops) + ".");
                }
                if (applied.get("uncatalogued_dropped") instanceof final Integer count && count > 0) {
                    notes.add(count + " more sampled record(s) no event type recognises are dropped by the "
                              + "mapping's own drop rules (drop_when).");
                }
                if (applied.get("uncatalogued_may_be_dropped") instanceof final Integer count && count > 0) {
                    notes.add(count + " more sampled record(s) no event type recognises may be dropped by the "
                              + "mapping's own drop rules: a condition of theirs can't be checked here.");
                }
            }
            return left;
        }

        private void nilValues() {
            if (spec == null || !List.of("syslog", "cef", "key_value").contains(spec.kind())) {
                return;
            }
            // Syslog's NILVALUE, and many key=value logs' "none": otherwise written as a user called '-'.
            final Set<String> nil = new HashSet<>();
            records.forEach(r -> r.forEach((k, v) -> {
                if ("-".equals(ToolText.strip(ToolText.str(v))) && !"msgid".equals(k) && !"structured".equals(k)) {
                    nil.add(k);
                }
            }));
            if (!nil.isEmpty()) {
                mapping.put("nil_values", new ArrayList<>(List.of("-")));
                notes.add(ToolText.repr(nil.stream().sorted(ToolText::compare).toList()) + " hold '-' for none: "
                          + "nil_values ['-'] leaves those elements out rather than writing '-'.");
            }
        }
    }

    // What the kinds of event gave: the naming fields, the fields left for Data, whether any kind was found, the
    // kinds, and the rules so far.
    private record Kinds(List<String> namings,
                         List<String> rest,
                         boolean anyPairs,
                         List<String> kinds,
                         List<Map<String, Object>> rules) {

    }

    // How a text field's syslog header is read: the extraction's regex, flags and field names (each under the
    // field's own), what the notes call it, and whether it is a whole line (its time and host the source's).
    private record HeldHeader(String regex, String flags, List<String> names, String what, boolean line) {

    }
}

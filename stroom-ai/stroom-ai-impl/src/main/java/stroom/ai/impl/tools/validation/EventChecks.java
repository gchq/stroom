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

package stroom.ai.impl.tools.validation;

import stroom.ai.impl.tools.ToolRefusal;
import stroom.ai.impl.tools.ToolText;
import stroom.ai.impl.tools.validation.SchemaErrors.SchemaError;
import stroom.ai.impl.tools.validation.XmlTrees.NotWellFormedException;
import stroom.util.shared.NullSafe;

import jakarta.inject.Inject;
import org.w3c.dom.Element;
import org.w3c.dom.Node;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.regex.Pattern;

/// Checks of event XML: against the event-logging XSD this Stroom holds, and against the quality rules beyond the
/// schema. Their results are in the shape `check_events` gives.
public class EventChecks {

    /// The rule a value that looks to run on into the next field fails.
    public static final String OVER_CAPTURED = "over_captured";

    private static final Pattern ISO_TIME = Pattern.compile("^\\d{4}-\\d{2}-\\d{2}T\\d{2}:\\d{2}:\\d{2}(\\.\\d{3})?Z$");
    // EventDetail children that describe the event rather than being its action.
    private static final Set<String> DETAIL_META = Set.of("TypeId", "Description", "Classification", "Purpose");
    // Elements that hold an identifier: punctuation at either end of one is the extraction's, not the value's.
    private static final Set<String> IDENTIFIERS = Set.of("Id", "HostName", "IPAddress", "MACAddress", "Domain",
            "EmailAddress", "Port");
    // Punctuation an identifier doesn't end (or start) with: a sentence's full stop, a list's comma, a quote (not a
    // colon, which an IPv6 address may start or end with).
    private static final Pattern STRAY_ENDS = Pattern.compile("^[\"'.,;]|[\"'.,;]$");
    // A value that runs on into the next field: a closing quote, then a spaced dash and a key (as in
    // `"IdleTimeout" - Group(s) "Staff"`), or a spaced dash and a key, then a quoted value.
    private static final Pattern RUNS_ON = Pattern.compile("\"\\s+-\\s+[A-Za-z][\\w()]*"
                                                           + "|\\s-\\s+[A-Za-z][\\w()]*\\s+\"");
    // The most paths listed for each rule failed.
    private static final int MAX_PATHS = 10;

    private final HeldSchemas heldSchemas;

    /// @param heldSchemas The schemas this Stroom holds.
    @Inject
    public EventChecks(final HeldSchemas heldSchemas) {
        this.heldSchemas = heldSchemas;
    }

    /// Validates event XML against the event-logging XSD held in this Stroom, giving each error with its line,
    /// element path and message. A records:2 document (a Data Splitter's output, a Lucene indexing XSLT's) is
    /// validated against the records schema instead; any other XML (a source's own, say `<records>` with no
    /// namespace) is not Events, and is said to be so rather than failing every element.
    ///
    /// @param eventsXml     An `<Events>` document, e.g. step output.
    /// @param schemaVersion The event-logging version to validate against, e.g. `4.1.0`, or null for the version
    ///                      the document declares in xsi:schemaLocation or its Version, else the newest this
    ///                      Stroom holds.
    /// @return `valid`, `schema` (the system id, or null for XML that is not Events), `error_count` and `errors`
    /// (the first [HeldSchemas#MAX_ERRORS], each `line`, `path` and `message`).
    /// @throws ToolRefusal if it is not well-formed, or Stroom holds no such schema.
    public Map<String, Object> validateEvents(final String eventsXml, final String schemaVersion) {
        return validateEvents(eventsXml, schemaVersion, Map.of());
    }

    /// As [#validateEvents(String, String)], against the document the user chose where a schema's system id is
    /// held by more than one.
    ///
    /// @param eventsXml     An `<Events>` document, e.g. step output.
    /// @param schemaVersion The event-logging version to validate against, or null (see
    ///                      [#validateEvents(String, String)]).
    /// @param chosenDocs    The UUID of the document chosen, by system id; a system id not in it is validated
    ///                      against the first of its documents.
    /// @return As [#validateEvents(String, String)].
    /// @throws ToolRefusal if it is not well-formed, or Stroom holds no such schema.
    public Map<String, Object> validateEvents(final String eventsXml,
                                              final String schemaVersion,
                                              final Map<String, String> chosenDocs) {
        final Element root = XsltChecks.parse(eventsXml, "Events XML");
        final String namespace = root.getNamespaceURI();
        final String name = root.getLocalName();
        final Map<String, Object> result = new LinkedHashMap<>();
        // Events in no namespace are refused as before: the translation has left out its xmlns.
        final boolean events = EventsNamespaces.isEvents(root) && namespace != null;
        if (!events && !HeldSchemas.RECORDS_NS.equals(namespace)) {
            final Map<String, Object> error = new LinkedHashMap<>();
            error.put("line", null);
            error.put("path", "/" + name);
            error.put("message", notEventsMessage(name, namespace));
            result.put("valid", false);
            result.put("schema", null);
            result.put("error_count", 1);
            result.put("errors", List.of(error));
            return result;
        }
        final String systemId = systemId(eventsXml, root, schemaVersion);
        final List<SchemaError> errors;
        try {
            final String uuid = systemId == null
                    ? null
                    : chosenDocs.get(systemId);
            errors = uuid == null
                    ? heldSchemas.validate(systemId, eventsXml)
                    : heldSchemas.validate(systemId, uuid, eventsXml);
        } catch (final NotWellFormedException e) {
            throw WellFormedFaults.refusal(eventsXml, "Events XML", e);
        }
        result.put("valid", errors.isEmpty());
        result.put("schema", systemId);
        if (events && !EventsNamespaces.isStandard(namespace)) {
            // An environment's fork of the event-logging schema: validated against its own schema.
            result.put("namespace", namespace);
            result.put("namespace_note", "Validated against " + systemId + ", the schema this Stroom holds for "
                                         + "namespace " + namespace + ". " + EventsNamespaces.SCHEMA_GROUP_NOTE);
        }
        result.put("error_count", errors.size());
        result.put("errors", errors.stream()
                .limit(HeldSchemas.MAX_ERRORS)
                .map(SchemaError::toMap)
                .toList());
        return result;
    }

    /// Quality checks beyond the schema, per event: TimeCreated is a full UTC timestamp, System Name,
    /// Environment, Generator, Device and TypeId are present, EventDetail has exactly one action, no element
    /// is empty, no identifier has punctuation at an end (`stray_punctuation`), and no value runs on into the next
    /// field (`over_captured`).
    ///
    /// @param eventsXml An `<Events>` document (or one `<Event>`).
    /// @return `events_checked`, `ok`, `rules` (each rule failed, with `events_failing` and up to three
    /// `examples`), and `notes` when events have EventDetail/Unknown.
    /// @throws ToolRefusal if it is not well-formed.
    public static Map<String, Object> checkEventQuality(final String eventsXml) {
        return checkEventQuality(eventsXml, Set.of());
    }

    /// As [#checkEventQuality(String)], knowing the field values of the records the events were translated from,
    /// as the pipeline's parser read them: a value one of them holds whole is as its record held it, not run on
    /// into the next field, whatever its shape (seen 2026-12-04: an audit message holding " - " and quotes, read
    /// whole from its own NUL-separated field, held indexing).
    ///
    /// @param eventsXml   An `<Events>` document (or one `<Event>`).
    /// @param wholeValues The records' field values; none to judge by shape alone.
    /// @return As [#checkEventQuality(String)].
    /// @throws ToolRefusal if it is not well-formed.
    public static Map<String, Object> checkEventQuality(final String eventsXml, final Set<String> wholeValues) {
        return checkEventQuality(eventsXml, wholeValues, Set.of());
    }

    /// As [#checkEventQuality(String, Set)], leaving out the findings the user accepted: each finding of a rule at an
    /// element path accepted ([Accepted]) is listed under `accepted` (by rule, the events failing at each path), not
    /// under `rules`, and doesn't fail the check.
    ///
    /// @param eventsXml   An `<Events>` document (or one `<Event>`).
    /// @param wholeValues The records' field values; none to judge by shape alone.
    /// @param accepted    The findings the user accepted; none to accept none.
    /// @return As [#checkEventQuality(String)], each rule with the `paths` it fails at (up to ten), and `accepted`
    /// when any finding was accepted.
    /// @throws ToolRefusal if it is not well-formed.
    public static Map<String, Object> checkEventQuality(final String eventsXml,
                                                        final Set<String> wholeValues,
                                                        final Set<Accepted> accepted) {
        final Element root = XsltChecks.parse(eventsXml, "Events XML");
        final List<Element> events = "Events".equals(root.getLocalName())
                ? XmlTrees.children(root).stream()
                        .filter(child -> EventsNamespaces.sameNamespace(child, root)
                                         && "Event".equals(child.getLocalName()))
                        .toList()
                : List.of(root);
        final Map<String, Set<Integer>> failing = new TreeMap<>();
        final Map<String, Map<String, Set<Integer>>> failingPaths = new TreeMap<>();
        final Map<String, Map<String, Set<Integer>>> acceptedPaths = new TreeMap<>();
        final Map<String, List<Map<String, Object>>> examples = new TreeMap<>();
        final List<Integer> unknown = new ArrayList<>();
        for (int index = 0; index < events.size(); index++) {
            final Element event = events.get(index);
            for (final Finding finding : eventFindings(event, wholeValues)) {
                if (NullSafe.set(accepted).contains(Accepted.of(finding.rule(), finding.path()))) {
                    acceptedPaths.computeIfAbsent(finding.rule(), k -> new TreeMap<>())
                            .computeIfAbsent(finding.path(), k -> new LinkedHashSet<>()).add(index);
                    continue;
                }
                failing.computeIfAbsent(finding.rule(), k -> new LinkedHashSet<>()).add(index);
                failingPaths.computeIfAbsent(finding.rule(), k -> new TreeMap<>())
                        .computeIfAbsent(finding.path(), k -> new LinkedHashSet<>()).add(index);
                final List<Map<String, Object>> shown = examples.computeIfAbsent(finding.rule(),
                        k -> new ArrayList<>());
                if (shown.size() < 3) {
                    final Map<String, Object> example = new LinkedHashMap<>();
                    example.put("event", index);
                    example.put("message", finding.message());
                    shown.add(example);
                }
            }
            if (find(event, "EventDetail", "Unknown") != null) {
                unknown.add(index);
            }
        }
        final Map<String, Object> rules = new LinkedHashMap<>();
        failing.forEach((rule, indexes) -> {
            final Map<String, Object> entry = new LinkedHashMap<>();
            entry.put("events_failing", indexes.size());
            entry.put("paths", failingPaths.get(rule).keySet().stream().limit(MAX_PATHS).toList());
            entry.put("examples", examples.get(rule));
            rules.put(rule, entry);
        });
        final Map<String, Object> result = new LinkedHashMap<>();
        result.put("events_checked", events.size());
        result.put("ok", rules.isEmpty());
        result.put("rules", rules);
        if (!acceptedPaths.isEmpty()) {
            final Map<String, Object> acceptedSaid = new LinkedHashMap<>();
            acceptedPaths.forEach((rule, paths) -> {
                final Map<String, Object> byPath = new LinkedHashMap<>();
                paths.forEach((path, indexes) -> byPath.put(path, indexes.size()));
                acceptedSaid.put(rule, byPath);
            });
            result.put("accepted", acceptedSaid);
        }
        if (!unknown.isEmpty()) {
            // Advice, not a failure: Unknown is right for records no action element describes.
            result.put("notes", List.of(unknown.size() + " of " + events.size() + " events (e.g. "
                                        + ToolText.repr(unknown.subList(0, Math.min(3, unknown.size())))
                                        + ") have EventDetail/Unknown: what happened is not known. If those records "
                                        + "are an activity another action element describes (Alert, Authenticate, "
                                        + "Network, Process, Create, Update, Delete, View, ...), use it."));
        }
        return result;
    }

    /// @param event An Event element.
    /// @return Each quality rule it fails, with what is wrong.
    public static List<Finding> eventFindings(final Element event) {
        return eventFindings(event, Set.of());
    }

    /// @param event       An Event element.
    /// @param wholeValues The field values of the records the events were translated from (see
    ///                    [#checkEventQuality(String, Set)]); none to judge by shape alone.
    /// @return Each quality rule it fails, with what is wrong.
    public static List<Finding> eventFindings(final Element event, final Set<String> wholeValues) {
        final List<Finding> found = new ArrayList<>();
        final String created = XmlTrees.text(find(event, "EventTime", "TimeCreated"));
        if (!ISO_TIME.matcher(created).matches()) {
            found.add(new Finding("time_created", "Event/EventTime/TimeCreated",
                    "EventTime/TimeCreated is " + ToolText.repr(created) + ", not yyyy-MM-ddTHH:mm:ss.SSSZ"));
        }
        final Map<String, String[]> required = new LinkedHashMap<>();
        required.put("system_name", new String[]{"EventSource", "System", "Name"});
        required.put("system_environment", new String[]{"EventSource", "System", "Environment"});
        required.put("generator", new String[]{"EventSource", "Generator"});
        required.put("type_id", new String[]{"EventDetail", "TypeId"});
        required.forEach((rule, path) -> {
            if (XmlTrees.text(find(event, path)).isEmpty()) {
                found.add(new Finding(rule, "Event/" + String.join("/", path),
                        String.join("/", path) + " is missing or empty"));
            }
        });
        if (find(event, "EventSource", "Device") == null) {
            found.add(new Finding("device", "Event/EventSource/Device",
                    "EventSource/Device is missing (required by the schema; a cloud service's event names the "
                    + "service: stroom://guide/event-logging)"));
        }
        final Element detail = find(event, "EventDetail");
        final List<String> actions = detail == null
                ? List.of()
                : XmlTrees.children(detail).stream()
                        .map(Element::getLocalName)
                        .filter(name -> !DETAIL_META.contains(name))
                        .toList();
        if (actions.size() != 1) {
            found.add(new Finding("action", "Event/EventDetail",
                    "EventDetail should hold exactly one action element, found " + (actions.isEmpty()
                            ? "none"
                            : ToolText.list(actions))));
        }
        for (final Element node : XmlTrees.descendantsAndSelf(event)) {
            if (XmlTrees.isLeaf(node) && XmlTrees.text(node).isEmpty() && XmlTrees.attributes(node).isEmpty()) {
                found.add(new Finding("empty_element", findingPath(node, event),
                        path(node, event.getParentNode()) + " is empty"));
            }
            extractionFindings(node, event, wholeValues, found);
        }
        return found;
    }

    // Values the extraction took too little or too much of (from the chat 163 review: every user of a kind had a
    // trailing full stop, "frank.", and a logout method took the next field with it, `"IdleTimeout" - Group(s)
    // "Staff"`): an identifier with punctuation at an end, and any value (an element's, or a Data Value) that runs
    // on into the next field, unless a record held it whole (a field of its own, as the parser read it).
    private static void extractionFindings(final Element node,
                                           final Element event,
                                           final Set<String> wholeValues,
                                           final List<Finding> found) {
        final boolean leaf = XmlTrees.isLeaf(node);
        final String text = leaf
                ? XmlTrees.text(node)
                : "";
        if (leaf && IDENTIFIERS.contains(node.getLocalName()) && STRAY_ENDS.matcher(text).find()) {
            found.add(new Finding("stray_punctuation", findingPath(node, event),
                    path(node, event.getParentNode()) + " is " + ToolText.repr(text) + ": punctuation at an end of an "
                    + "identifier is likely the extraction's, not the value's"));
        }
        final String value = "Data".equals(node.getLocalName())
                ? node.getAttribute("Value")
                : text;
        if (RUNS_ON.matcher(value).find() && !wholeValues.contains(value.strip())) {
            found.add(new Finding(OVER_CAPTURED, findingPath(node, event),
                    path(node, event.getParentNode()) + " is " + ToolText.repr(value)
                    + ": it looks to run on into the next field"));
        }
    }

    // The system id to validate against.
    // Why a document isn't Events. One in an Events namespace with another root is a later stage's own form; seen
    // with a CEF forwarder: its flattener's pairs, in the namespace the shared Kafka XSLT reads, are no Events and
    // no translation's input.
    private String notEventsMessage(final String name, final String namespace) {
        final boolean eventsNamespace = namespace != null
                                        && (EventsNamespaces.isStandard(namespace)
                                            || !heldSchemas.forksIn(namespace).isEmpty());
        if (eventsNamespace) {
            return "Not an Events document: its root is <" + name + "> in namespace " + namespace + ", an Events "
                   + "namespace, but no <Events> or <Event>: a later stage's own form (e.g. a flattener's output "
                   + "for the next XSLT, in the namespace that XSLT reads), not Events. Only Events and Event "
                   + "elements are events: validate the translation's Events (step_pipeline's output of the "
                   + "translation).";
        }
        return "Not an Events document: its root is <" + name + "> in " + (namespace != null
                ? "namespace " + namespace
                : "no namespace") + ", neither Events (event-logging:3, or an environment's fork of it) nor "
               + "records:2 records. A source's own XML (records of its own, say) is the input to a translation: "
               + "validate what the translation writes (step_pipeline's output).";
    }

    private String systemId(final String eventsXml, final Element root, final String schemaVersion) {
        final String declared = HeldSchemas.declaredSystemId(eventsXml);
        if (HeldSchemas.RECORDS_NS.equals(root.getNamespaceURI())) {
            // Records are records: their own schema, whatever version they declare, else the one Stroom ships.
            return declared != null && declared.contains("records")
                    ? declared
                    : HeldSchemas.RECORDS_SYSTEM_ID;
        }
        if (!EventsNamespaces.isStandard(root.getNamespaceURI())) {
            // An environment's fork of the event-logging schema: the schema it declares, else the one this Stroom
            // holds for its namespace. An event-logging version names none of its schemas.
            return declared != null
                    ? declared
                    : forkSystemId(root.getNamespaceURI());
        }
        if (schemaVersion != null && !schemaVersion.isBlank()) {
            return HeldSchemas.eventLoggingSystemId(schemaVersion);
        }
        if (declared != null) {
            return declared;
        }
        final String version = root.getAttribute("Version");
        return HeldSchemas.eventLoggingSystemId(version.isEmpty()
                ? heldSchemas.eventVersions().getFirst()
                : version);
    }

    // The system id of the one schema this Stroom holds for a forked Events namespace.
    private String forkSystemId(final String namespace) {
        final List<String> held = heldSchemas.systemIdsIn(NullSafe.string(namespace));
        if (held.size() == 1) {
            return held.getFirst();
        }
        throw new ToolRefusal("The Events are in namespace " + namespace + ", not event-logging:3, and declare no "
                              + "xsi:schemaLocation, and this Stroom holds " + (held.isEmpty()
                ? "no XML schema for that namespace (that the user may view)"
                : held.size() + " XML schemas for it (" + ToolText.list(held) + ")") + ". Have the translation "
                              + "write xsi:schemaLocation naming the schema, as its other Events do.");
    }

    // The element at a path of Events children below node (in its namespace), or null.
    private static Element find(final Element node, final String... path) {
        Element current = node;
        for (final String step : path) {
            current = XmlTrees.children(current).stream()
                    .filter(child -> EventsNamespaces.sameNamespace(child, node) && step.equals(child.getLocalName()))
                    .findFirst()
                    .orElse(null);
            if (current == null) {
                return null;
            }
        }
        return current;
    }

    // The path a finding is accepted by: the element's path from the Event, a Data element's with its Name (Data
    // elements of one path hold different values).
    private static String findingPath(final Element node, final Element event) {
        final String path = path(node, event.getParentNode());
        return "Data".equals(node.getLocalName()) && node.hasAttribute("Name")
                ? path + "[@Name='" + node.getAttribute("Name") + "']"
                : path;
    }

    private static String path(final Element node, final Node stop) {
        final List<String> parts = new ArrayList<>();
        Node current = node;
        while (current instanceof final Element element && current != stop) {
            parts.addFirst(element.getLocalName());
            current = element.getParentNode();
        }
        return String.join("/", parts);
    }


    // --------------------------------------------------------------------------------


    /// A quality rule an event fails.
    ///
    /// @param rule    The rule, e.g. `time_created`.
    /// @param path    The element it fails at, from the Event (e.g. `Event/EventSource/User/UserDetails/Nationality`).
    /// @param message What is wrong.
    public record Finding(String rule, String path, String message) {

    }


    // --------------------------------------------------------------------------------


    /// A finding the user accepted: a quality rule at an element path, in any event. The path is compared with any
    /// position (`[2]`) left out, and without a leading or trailing `/`, so the same finding is the same in every
    /// event.
    ///
    /// @param rule The rule, e.g. `empty_element`.
    /// @param path The element path, e.g. `Event/EventSource/User/UserDetails/Nationality`.
    public record Accepted(String rule, String path) {

        private static final Pattern POSITION = Pattern.compile("\\[\\d+]");

        /// @param rule A rule.
        /// @param path An element path, as given.
        /// @return The finding, its rule trimmed and its path normalised.
        public static Accepted of(final String rule, final String path) {
            final String stripped = POSITION.matcher(NullSafe.string(path).strip()).replaceAll("");
            int start = 0;
            int end = stripped.length();
            while (start < end && stripped.charAt(start) == '/') {
                start++;
            }
            while (end > start && stripped.charAt(end - 1) == '/') {
                end--;
            }
            return new Accepted(NullSafe.string(rule).strip(), stripped.substring(start, end));
        }
    }
}

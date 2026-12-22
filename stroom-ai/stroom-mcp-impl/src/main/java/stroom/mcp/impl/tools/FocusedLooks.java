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

package stroom.mcp.impl.tools;

import stroom.ai.impl.tools.ModelSideCalls;
import stroom.ai.impl.tools.catalogue.Catalogue;
import stroom.ai.impl.tools.catalogue.CatalogueCheckResult;
import stroom.ai.impl.tools.catalogue.EventType;
import stroom.ai.impl.tools.validation.EventSchema;
import stroom.util.logging.LambdaLogger;
import stroom.util.logging.LambdaLoggerFactory;

import org.w3c.dom.Element;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.Callable;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/// A focused look at each event type with Data fields not yet accounted for: the type put to a model alone, a side call
/// each, with its action element's children, and asked where its fields go. A single focused call a type places every
/// key field far more reliably than the agent drafting every type at once, which misses outcomes and group changes;
/// told the look's placements, the agent seldom acts on them, so they are applied for it ([SuggestedPlacements]).
final class FocusedLooks {

    private static final LambdaLogger LOGGER = LambdaLoggerFactory.getLogger(FocusedLooks.class);

    /// The most event types looked at in one call.
    static final int MOST_TYPES = 40;
    /// How long a side call's answer is waited for.
    static final int WAIT_SECONDS = 240;
    // The most of the fields still open said in one result.
    private static final int MOST_OPEN_SAID = 60;
    private static final int MOST_ANSWER_TOKENS = 2_000;
    // An answer that places nothing, said in words: Data, none, null, nothing, n/a, keep or leave, alone or with
    // more said after it ("none (time is written elsewhere for every event)"); never an element's name (DataSources).
    private static final Pattern PLACES_NOTHING = Pattern.compile(
            "(?is)^(?:data|none|null|nothing|n/a|keep|leave)(?![\\w/]).*");
    private static final Pattern FIELD = Pattern.compile("^(.+?) \\(\\d+/\\d+");
    private static final Pattern DETAIL_PREFIX = Pattern.compile("^EventDetail/[A-Za-z]+/");
    // A path outside the action element, the event's own parts written elsewhere for every event (its time, its
    // source) or EventDetail's other children: never a placement below the action element.
    private static final Pattern OUTSIDE_ACTION = Pattern.compile(
            "(?i)^/?(?:Event/|EventTime|EventSource|EventDetail|EventChain)(?![\\w]).*");
    // Words after a path, outside any [predicate]: "EventTime/TimeCreated (outside the action element)".
    private static final Pattern COMMENTARY = Pattern.compile("\\s");
    private static final Pattern PREDICATE = Pattern.compile("\\[[^\\]]*]");
    private static final String EVENT_PREFIX = "event.";
    private static final String PLACEMENTS = "placements";
    private static final String LISTS = "lists";
    private static final String PAIRS = "pairs";
    private static final String FIELD_KEY = "field";
    private static final String PATH = "path";
    private static final String EACH = "each";
    private static final String FIELDS = "fields";
    private static final String MAP = "map";
    /// What the run calls this side call where it couldn't be had.
    static final String LOOK = "The focused look";
    private static final SideCallCache<Look> ASKED = new SideCallCache<>();
    /// Where a group's member and the group go, said to the look, the review and the vetting alike: without it, a
    /// member added to a role went to Authorise/Object and the role's name stayed Data, its name sitting in a list of
    /// changed properties.
    static final String GROUP_MEMBERSHIP = "Group membership: an account added to (or removed from) a group or role "
            + "is the action element's User (e.g. Authorise/User); the group or role is AddGroups/Group "
            + "(RemoveGroups/Group), its name at Group/Name, also when that name sits in a list of modified "
            + "properties.";
    // Only the fields placed are asked for: answering every field, most of them "Data", ran a type with many fields
    // past the answer's tokens. Each kind of placement is a list of rows of fixed keys, as a strict schema takes.
    static final String SYSTEM = "You place a log source's fields into the event-logging XML schema, holding only "
            + "the fields you would place. Leave out every field that stays as Data. Answer with one JSON object and "
            + "nothing else: {\"placements\": [...], \"lists\": [...], \"pairs\": [...]}, [] for any with none. "
            + "placements: {\"field\": <the field's name as given>, \"path\": <the path below the action element "
            + "where it goes, e.g. User/Id>, \"map\": [{\"value\": <the field's value>, \"to\": <the element's>}, "
            + "...] where the element takes set values (true or false, a listed value), else []}. A field under "
            + "Lists whose items have fields of their own, in lists: {\"field\": ..., \"each\": <the element "
            + "written once per item>, \"fields\": [{\"key\": <item key>, \"path\": <path below that element>}, "
            + "...]}; a name/value list, in pairs: {\"field\": ..., \"pairs\": [{\"name\": <pair name>, \"path\": "
            + "<path>}, ...]}. Keys and pairs left out stay Data. " + GROUP_MEMBERSHIP;
    /// The JSON schema of the answer [#SYSTEM] asks for.
    static final String SCHEMA = "{\"type\": \"object\", \"properties\": {"
            + "\"placements\": " + rowsOf("\"field\": {\"type\": \"string\"}, \"path\": {\"type\": \"string\"}, "
                                          + "\"map\": " + SideCallJson.rowsSchema("value", "to"),
            "\"field\", \"path\", \"map\"") + ", "
            + "\"lists\": " + rowsOf("\"field\": {\"type\": \"string\"}, \"each\": {\"type\": \"string\"}, "
                                     + "\"fields\": " + SideCallJson.rowsSchema("key", PATH),
            "\"field\", \"each\", \"fields\"") + ", "
            + "\"pairs\": " + rowsOf("\"field\": {\"type\": \"string\"}, \"pairs\": "
                                     + SideCallJson.rowsSchema("name", PATH), "\"field\", \"pairs\"")
            + "}, \"required\": [\"placements\", \"lists\", \"pairs\"], \"additionalProperties\": false}";

    private FocusedLooks() {
    }

    /// The fields the look places that are still open, said for the agent to act on (never blocking). After the look's
    /// placements are applied ([SuggestedPlacements]), these are the ones the check held back.
    ///
    /// @param sideCalls The session's side calls.
    /// @param build     The build, scoping the answers kept.
    /// @param catalogue The catalogue checked.
    /// @param check     Its check.
    /// @return By event type, where the look would place its fields still open, and those fields said as a thing to
    ///         act on; empty with no model to call or nothing open that the look places.
    static Optional<Map<String, Object>> of(final ModelSideCalls sideCalls,
                                            final String build,
                                            final Catalogue catalogue,
                                            final CatalogueCheckResult check) {
        return of(sideCalls, build, catalogue, check, Set.of(), new SideCallRun());
    }

    /// As [#of(ModelSideCalls, String, Catalogue, CatalogueCheckResult)], leaving out the placements the vetting set
    /// aside.
    ///
    /// @param sideCalls The session's side calls.
    /// @param build     The build, scoping the answers kept.
    /// @param catalogue The catalogue checked.
    /// @param check     Its check.
    /// @param setAside  The placements the vetting set aside, each `<TypeId> <path>` (its path as resolved).
    /// @return As the other.
    static Optional<Map<String, Object>> of(final ModelSideCalls sideCalls,
                                            final String build,
                                            final Catalogue catalogue,
                                            final CatalogueCheckResult check,
                                            final Set<String> setAside) {
        return of(sideCalls, build, catalogue, check, setAside, new SideCallRun());
    }

    /// As [#of(ModelSideCalls, String, Catalogue, CatalogueCheckResult)], leaving out the placements the vetting set
    /// aside: put to the user or rejected, they are not for the agent to place as the look says (otherwise the look's
    /// open list would tell the agent to place one the user had been asked about).
    ///
    /// @param sideCalls The session's side calls.
    /// @param build     The build, scoping the answers kept.
    /// @param catalogue The catalogue checked.
    /// @param check     Its check.
    /// @param setAside  The placements the vetting set aside, each `<TypeId> <path>` (its path as resolved).
    /// @param run       The tool call's side calls: a type whose look couldn't be had is recorded there, and isn't
    ///                  asked again in the call.
    /// @return As the other.
    static Optional<Map<String, Object>> of(final ModelSideCalls sideCalls,
                                            final String build,
                                            final Catalogue catalogue,
                                            final CatalogueCheckResult check,
                                            final Set<String> setAside,
                                            final SideCallRun run) {
        final Map<String, Map<String, Object>> looked = looked(sideCalls, build, catalogue, check, run);
        final Map<String, Object> byType = new LinkedHashMap<>();
        final List<String> open = new ArrayList<>();
        looked.forEach((typeId, placed) -> {
            final Map<String, String> paths = new LinkedHashMap<>();
            placed.forEach((field, to) -> asPlacements(field, to).forEach(placement -> {
                final String path = String.valueOf(placement.get("path"));
                if (!setAside(setAside, typeId, path)) {
                    paths.put(SuggestedPlacements.reads(placement), path);
                    open.add(typeId + ": " + SuggestedPlacements.said(placement));
                }
            }));
            if (!paths.isEmpty()) {
                byType.put(typeId, paths);
            }
        });
        if (byType.isEmpty()) {
            return Optional.empty();
        }
        final Map<String, Object> out = new LinkedHashMap<>();
        out.put("about", "Each event type's Data fields not yet accounted for were put to " + sideCalls.via()
                         + ", one event type at a time, with its action element's children. Where it would place "
                         + "them is below, by event type (fields it would keep as Data left out). Weigh each: place "
                         + "it (placements, with a map where the element takes set values) or keep it as Data with "
                         + "why (kept_as_data).");
        out.put("by_type", byType);
        out.put("open", "Not yet placed or kept, though the focused look places them (" + open.size() + "): "
                        + String.join("; ", open.subList(0, Math.min(MOST_OPEN_SAID, open.size())))
                        + (open.size() > MOST_OPEN_SAID
                ? "; and " + (open.size() - MOST_OPEN_SAID) + " more"
                : "")
                        + ". For each: place it as the look says (or better), or keep it as Data with why.");
        return Optional.of(out);
    }

    // Whether the vetting set the look's placement aside: its key as the look gave the path, or as it was resolved
    // (a key ending with the path the look gave, below the action element).
    private static boolean setAside(final Set<String> setAside, final String typeId, final String path) {
        final String key = typeId + " " + path;
        return setAside.contains(key) || setAside.stream()
                .anyMatch(one -> one.startsWith(typeId + " ") && one.endsWith("/" + path));
    }

    /// @param sideCalls The session's side calls.
    /// @param build     The build, scoping the answers kept.
    /// @param catalogue The catalogue checked.
    /// @param check     Its check.
    /// @return By event type, the placements the look makes for its fields not yet accounted for, each
    ///         `{path, field}` (and `map` where it gave one), the path below the action element; empty with no
    ///         model to call.
    static Map<String, List<Map<String, Object>>> placements(final ModelSideCalls sideCalls,
                                                            final String build,
                                                            final Catalogue catalogue,
                                                            final CatalogueCheckResult check) {
        return placements(sideCalls, build, catalogue, check, new SideCallRun());
    }

    /// As [#placements(ModelSideCalls, String, Catalogue, CatalogueCheckResult)], within a tool call's side calls.
    ///
    /// @param sideCalls The session's side calls.
    /// @param build     The build, scoping the answers kept.
    /// @param catalogue The catalogue checked.
    /// @param check     Its check.
    /// @param run       The tool call's side calls: a type whose look couldn't be had is recorded there (and has no
    ///                  placements), and isn't asked again in the call.
    /// @return As the other.
    static Map<String, List<Map<String, Object>>> placements(final ModelSideCalls sideCalls,
                                                            final String build,
                                                            final Catalogue catalogue,
                                                            final CatalogueCheckResult check,
                                                            final SideCallRun run) {
        final Map<String, List<Map<String, Object>>> out = new LinkedHashMap<>();
        looked(sideCalls, build, catalogue, check, run).forEach((typeId, placed) -> placed.forEach((field, to) ->
                out.computeIfAbsent(typeId, key -> new ArrayList<>()).addAll(asPlacements(field, to))));
        return out;
    }

    /// @param field The field the look was asked about.
    /// @param to    Where it places it: a path, `{path, map}`, a list's items `{each, fields}` or a name/value
    ///              list's pairs `{pairs}`.
    /// @return The placements it makes, each its path below the action element: `{path, field}` (and `map` where it
    ///         gave one); a group over the list's items, `{path, for_each: {array}, fields: [{path, field}]}`; or a
    ///         pair each, `{path, pair: {list, name}}`. None where it keeps the field as Data or can't be read.
    static List<Map<String, Object>> asPlacements(final String field, final Object to) {
        if (to instanceof final Map<?, ?> given && given.containsKey("each")) {
            return group(field, given);
        }
        if (to instanceof final Map<?, ?> given && given.containsKey("pairs")) {
            return pairs(field, given.get("pairs"));
        }
        final String path = pathOf(to);
        if (!placed(path)) {
            return List.of();
        }
        final Map<String, Object> placement = new LinkedHashMap<>();
        placement.put("path", path);
        placement.put("field", field);
        if (to instanceof final Map<?, ?> given && given.get("map") instanceof final Map<?, ?> map
            && !map.isEmpty()) {
            // A map's values as strings, as a placement takes them: a model answers true for "true" (otherwise each
            // such placement is refused, "map.Success: Input should be a valid string").
            final Map<String, String> asText = new LinkedHashMap<>();
            map.forEach((from, value) -> asText.put(String.valueOf(from), String.valueOf(value)));
            placement.put("map", asText);
        }
        return List.of(placement);
    }

    /// @param path Where a side call places a field, as [#pathOf] gives it.
    /// @return Whether it places the field below the action element: not blank; not an answer keeping it out of a
    ///         typed element ("Data", "none (time is written elsewhere)", "keep as Data"), which would otherwise be
    ///         taken as a path; not a path outside the action element ("EventTime/TimeCreated", "EventSource/User/Id":
    ///         written elsewhere for every event); and not a path with words said after it ("EventTime/TimeCreated
    ///         (outside the action element)"), whose words may qualify or undo it.
    static boolean placed(final String path) {
        return !path.isBlank()
               && !PLACES_NOTHING.matcher(path).matches()
               && !OUTSIDE_ACTION.matcher(path).matches()
               && !COMMENTARY.matcher(PREDICATE.matcher(path).replaceAll("")).find();
    }

    // A group over the list's items, the element written once per item holding each key placed (a key's path given
    // in full read below the group's element); none where no key is placed.
    private static List<Map<String, Object>> group(final String field, final Map<?, ?> given) {
        final String each = pathOf(given.get("each"));
        if (!placed(each) || !(given.get("fields") instanceof final Map<?, ?> keys)) {
            return List.of();
        }
        final List<Map<String, Object>> fields = new ArrayList<>();
        keys.forEach((key, leaf) -> {
            final String path = pathOf(leaf);
            final String below = path.startsWith(each + "/")
                    ? path.substring(each.length() + 1)
                    : path;
            if (placed(below)) {
                final Map<String, Object> one = new LinkedHashMap<>();
                one.put("path", below);
                one.put("field", String.valueOf(key));
                fields.add(one);
            }
        });
        if (fields.isEmpty()) {
            return List.of();
        }
        final Map<String, Object> placement = new LinkedHashMap<>();
        placement.put("path", each);
        placement.put("for_each", new LinkedHashMap<>(Map.of("array", field)));
        placement.put("fields", fields);
        return List.of(placement);
    }

    // A placement for each pair placed, read by its name.
    private static List<Map<String, Object>> pairs(final String field, final Object given) {
        if (!(given instanceof final Map<?, ?> byName)) {
            return List.of();
        }
        final List<Map<String, Object>> out = new ArrayList<>();
        byName.forEach((name, to) -> {
            final String path = pathOf(to);
            if (placed(path)) {
                final Map<String, Object> placement = new LinkedHashMap<>();
                placement.put("path", path);
                final Map<String, Object> pair = new LinkedHashMap<>();
                pair.put("list", field);
                pair.put("name", String.valueOf(name));
                placement.put("pair", pair);
                out.add(placement);
            }
        });
        return out;
    }

    /// @param to Where a side call places a field: a path, or `{path, map}`.
    /// @return The path, below the action element (an `EventDetail/<detail>/` start cut).
    static String pathOf(final Object to) {
        final Object path = to instanceof final Map<?, ?> given
                ? given.get("path")
                : to;
        return DETAIL_PREFIX.matcher(String.valueOf(path).strip()).replaceFirst("");
    }

    /// A side call's path as the schema has it below the action element (a model may give "Chat/SessionId" for
    /// Payload/Chat/SessionId, or "Send/Outcome/Success", each otherwise held back by the check): the action element's
    /// own name left off, and a path it has no place for taken as the one path below the action element its first step
    /// starts, the shallowest where only one is that shallow. A path given in another case (e.g. "object/Name" for
    /// Object/Name, otherwise held back by the check) is the schema's where each step names one child in any case.
    ///
    /// @param schema The build's schema; null where not known (the path is then as [#pathOf] gives it).
    /// @param detail The type's action element, e.g. `Send`.
    /// @param to     The side call's path, or an object with one.
    /// @return The path below the action element.
    static String pathUnder(final EventSchema schema, final String detail, final Object to) {
        final String path = pathOf(to);
        if (schema == null || detail == null || path.isBlank() || schema.hasPath(below(detail, path))) {
            return path;
        }
        final String cased = inSchemaCase(schema, detail, path);
        if (cased != null) {
            return cased;
        }
        final String own = detail + "/";
        if (path.startsWith(own) && schema.hasPath(below(detail, path.substring(own.length())))) {
            return path.substring(own.length());
        }
        // Where its first step is, the shallowest place the whole path fits, if only one is that shallow
        // (Payload/Chat over Payload/Association/Objects/Chat).
        final String base = "Event/" + below(detail, "");
        final int slash = path.indexOf('/');
        final String first = slash < 0
                ? path
                : path.substring(0, slash);
        final String rest = slash < 0
                ? ""
                : path.substring(slash);
        final List<String> fitting = schema.pathsNamed(first).stream()
                .filter(candidate -> candidate.startsWith(base))
                .map(candidate -> candidate.substring(base.length()) + rest)
                .filter(candidate -> schema.hasPath(below(detail, candidate)))
                .toList();
        if (fitting.isEmpty()) {
            return path;
        }
        final long shallowest = fitting.stream().mapToLong(FocusedLooks::depth).min().orElseThrow();
        final List<String> shallow = fitting.stream().filter(candidate -> depth(candidate) == shallowest).toList();
        return shallow.size() == 1
                ? shallow.getFirst()
                : path;
    }

    // The path with each step as the schema names the one child of its parent it stands for in any case; null
    // where a step stands for none, or for children of more than one name.
    private static String inSchemaCase(final EventSchema schema, final String detail, final String path) {
        final List<EventSchema.Child> chain;
        try {
            chain = schema.resolve(below(detail, ""));
        } catch (final IllegalArgumentException e) {
            return null;
        }
        if (chain.isEmpty()) {
            return null;
        }
        Element decl = chain.getLast().decl();
        final List<String> steps = new ArrayList<>();
        for (final String step : path.split("/", -1)) {
            final List<EventSchema.Child> matching = schema.children(decl).stream()
                    .filter(child -> child.name().equalsIgnoreCase(step))
                    .toList();
            if (matching.isEmpty() || matching.stream().map(EventSchema.Child::name).distinct().count() > 1) {
                return null;
            }
            steps.add(matching.getFirst().name());
            decl = matching.getFirst().decl();
        }
        final String cased = String.join("/", steps);
        return schema.hasPath(below(detail, cased))
                ? cased
                : null;
    }

    private static long depth(final String path) {
        return path.chars().filter(c -> c == '/').count();
    }

    private static String below(final String detail, final String path) {
        return "EventDetail/" + detail + "/" + path;
    }

    // By event type, each field the look places (not as Data) to where: asked in parallel, one side call a type, the
    // answers kept by model, build and question. A type whose look couldn't be had is recorded in the run, and isn't
    // asked again in it.
    private static Map<String, Map<String, Object>> looked(final ModelSideCalls sideCalls,
                                                           final String build,
                                                           final Catalogue catalogue,
                                                           final CatalogueCheckResult check,
                                                           final SideCallRun run) {
        final Map<String, Map<String, Object>> out = new LinkedHashMap<>();
        if (sideCalls == null || !sideCalls.available() || check == null || check.typing() == null) {
            return out;
        }
        final Map<String, EventType> types = new LinkedHashMap<>();
        if (catalogue != null) {
            catalogue.eventTypes().forEach(type -> types.put(type.typeId(), type));
        }
        final Map<String, Callable<Look>> asks = new LinkedHashMap<>();
        for (final Map.Entry<String, CatalogueCheckResult.Typing> entry : check.typing().entrySet()) {
            final CatalogueCheckResult.DataToAccount toAccount = entry.getValue().toAccount();
            if (toAccount == null || toAccount.data().isEmpty() || toAccount.detail() == null
                || asks.size() >= MOST_TYPES || run.failed(LOOK, entry.getKey()).isPresent()) {
                continue;
            }
            final String question = question(entry.getKey(), types.get(entry.getKey()), toAccount);
            final List<String> fields = fields(toAccount);
            asks.put(entry.getKey(), () -> run.answer(ASKED, sideCalls.via() + "\n" + build + "\n" + question,
                    key -> ask(sideCalls, question, fields)));
        }
        run.await(asks).forEach((typeId, answered) -> {
            final Look look = answered.value();
            if (look == null) {
                LOGGER.debug("No focused look at {}: {}", typeId, answered.failure());
                run.fail(LOOK, typeId, Objects.requireNonNullElse(answered.failure(), "no answer"));
                return;
            }
            if (!look.unmatched().isEmpty()) {
                run.note(typeId + ": the focused look named field(s) it wasn't asked about, left out: "
                         + String.join(", ", look.unmatched()) + ".");
            }
            if (!look.placed().isEmpty()) {
                out.put(typeId, look.placed());
            }
        });
        return out;
    }

    private static String question(final String typeId,
                                   final EventType type,
                                   final CatalogueCheckResult.DataToAccount toAccount) {
        final StringBuilder out = new StringBuilder();
        out.append("The event type is ").append(typeId);
        if (type != null && type.title() != null) {
            out.append(": ").append(type.title());
        }
        if (type != null && type.description() != null) {
            out.append(" (").append(type.description()).append(')');
        }
        out.append(". Its action element is EventDetail/").append(toAccount.detail())
                .append(", whose children are:\n");
        toAccount.elements().forEach(line -> out.append("- ").append(elementSaid(line)).append('\n'));
        // Each object by its name alone: said as "object" (and its leaves in check.objects_all), a model answered
        // the word for the element ('Authorise/object'), or put a list's members in a different one.
        final long named = toAccount.objects().keySet().stream()
                .filter(name -> !CatalogueCheckResult.EVERY_OBJECT.equals(name))
                .count();
        toAccount.objects().forEach((name, leaves) -> out.append("- ")
                .append(CatalogueCheckResult.EVERY_OBJECT.equals(name)
                        ? "every one of the " + named + " elements above has"
                        : name)
                .append(": ")
                .append(CatalogueCheckResult.ONLY_WHAT_EVERY_OBJECT_HAS.equals(leaves)
                        ? "only what every one has"
                        : leaves)
                .append('\n'));
        out.append("\nThe actor (EventSource/User), the time and the device that logged the event are written "
                   + "elsewhere already; place only this event's own fields. A field can be placed by a map from its "
                   + "values to the element's values. A field with no element that fits stays as Data.\n\n"
                   + "Fields (each with how many of the type's records hold it, and its values):\n");
        toAccount.data().forEach(line -> out.append("- ").append(line).append('\n'));
        // The lists as the check words them, with their items' keys or their pairs' names (without them the look places
        // a team's members flat, or nothing, and their values stay Data).
        final List<String> lists = toAccount.arrays().stream()
                .filter(line -> !line.contains(": an old/new list"))
                .map(line -> line.split(" — ", 2)[0])
                .toList();
        if (!lists.isEmpty()) {
            out.append("\nLists (fields whose values are lists of things):\n");
            lists.forEach(line -> out.append("- ").append(line).append('\n'));
        }
        return out.toString();
    }

    // An action element's child as the check says it, the objects it holds named without the word or where the
    // check says their leaves (both said to the agent, not to the look).
    private static String elementSaid(final String line) {
        if (line.startsWith(CatalogueCheckResult.ONE_OF_THE_OBJECTS)
            && line.endsWith(CatalogueCheckResult.OBJECTS_SAID_END)) {
            return "one of " + line.substring(CatalogueCheckResult.ONE_OF_THE_OBJECTS.length(),
                    line.length() - CatalogueCheckResult.OBJECTS_SAID_END.length())
                   + " (the element the action is on; each one's leaves below)";
        }
        return line.replace(CatalogueCheckResult.ONE_OR_MORE_OF_THE_OBJECTS, "one or more of ")
                .replace(CatalogueCheckResult.OBJECTS_SAID_END, " (each one's leaves below)");
    }

    private static List<String> fields(final CatalogueCheckResult.DataToAccount toAccount) {
        final List<String> out = new ArrayList<>();
        for (final String line : toAccount.data()) {
            final Matcher matcher = FIELD.matcher(line);
            out.add(matcher.find()
                    ? matcher.group(1)
                    : line);
        }
        return out;
    }

    // The fields asked about that the answer places somewhere other than Data: an answer that can't be read is asked
    // once more, then a SideCallException (never kept as one that places nothing).
    private static Look ask(final ModelSideCalls sideCalls, final String question, final List<String> fields) {
        return sideCalls.askReadable(new ModelSideCalls.Question(SYSTEM, question, MOST_ANSWER_TOKENS, SCHEMA),
                text -> read(text, fields));
    }

    /// Reads a look's answer: its placements, lists and pairs, each row's field matched to a field asked about (in
    /// any case, or with or without its `event.` start, where only one asked field matches so).
    ///
    /// @param text   The answer.
    /// @param fields The fields asked about.
    /// @return By field asked about, where the answer places it, as [#asPlacements] takes it, and the fields it named
    ///         that match none asked about; null where the answer can't be read (no JSON object, or none of the
    ///         answer's lists). An empty object places nothing.
    static Look read(final String text, final List<String> fields) {
        final Map<String, Object> answer = SideCallJson.object(text);
        if (answer == null || !(answer.isEmpty() || answer.get(PLACEMENTS) instanceof List
                                || answer.get(LISTS) instanceof List || answer.get(PAIRS) instanceof List)) {
            return null;
        }
        final Map<String, Object> placed = new LinkedHashMap<>();
        final List<String> unmatched = new ArrayList<>();
        for (final Map<?, ?> row : rows(answer.get(PLACEMENTS))) {
            final Map<String, String> map = SideCallJson.rows(row.get(MAP), "value", "to");
            final Object to;
            if (map == null || map.isEmpty()) {
                to = String.valueOf(row.get(PATH));
            } else {
                final Map<String, Object> mapped = new LinkedHashMap<>();
                mapped.put(PATH, String.valueOf(row.get(PATH)));
                mapped.put(MAP, map);
                to = mapped;
            }
            take(row, to, fields, placed, unmatched);
        }
        for (final Map<?, ?> row : rows(answer.get(LISTS))) {
            final Map<String, Object> group = new LinkedHashMap<>();
            group.put(EACH, String.valueOf(row.get(EACH)));
            group.put(FIELDS, Objects.requireNonNullElse(SideCallJson.rows(row.get(FIELDS), "key", PATH), Map.of()));
            take(row, group, fields, placed, unmatched);
        }
        for (final Map<?, ?> row : rows(answer.get(PAIRS))) {
            final Map<String, Object> pairs = new LinkedHashMap<>();
            pairs.put(PAIRS, Objects.requireNonNullElse(SideCallJson.rows(row.get(PAIRS), "name", PATH), Map.of()));
            take(row, pairs, fields, placed, unmatched);
        }
        return new Look(placed, List.copyOf(unmatched));
    }

    // A row's placement under the asked field it names (the first row for a field kept), where it places it; a name
    // matching no asked field noted as unmatched.
    private static void take(final Map<?, ?> row,
                             final Object to,
                             final List<String> fields,
                             final Map<String, Object> placed,
                             final List<String> unmatched) {
        final Object given = row.get(FIELD_KEY);
        if (given == null || String.valueOf(given).isBlank()) {
            return;
        }
        final String field = askedField(String.valueOf(given).strip(), fields);
        if (field == null) {
            unmatched.add(String.valueOf(given).strip());
        } else if (!placed.containsKey(field) && !asPlacements(field, to).isEmpty()) {
            placed.put(field, to);
        }
    }

    /// @param given  A field's name as an answer gives it.
    /// @param fields The fields asked about.
    /// @return The asked field it names: the one of its name; else the only one of its name in any case; else the
    ///         only one of its name with or without an `event.` start, in any case; null where none, or more than one,
    ///         matches.
    static String askedField(final String given, final List<String> fields) {
        if (fields.contains(given)) {
            return given;
        }
        final List<String> anyCase = fields.stream().filter(field -> field.equalsIgnoreCase(given)).toList();
        if (anyCase.size() == 1) {
            return anyCase.getFirst();
        }
        if (anyCase.size() > 1) {
            return null;
        }
        final String bare = withoutEventPrefix(given);
        final List<String> unprefixed = fields.stream()
                .filter(field -> withoutEventPrefix(field).equals(bare))
                .toList();
        return unprefixed.size() == 1
                ? unprefixed.getFirst()
                : null;
    }

    private static String withoutEventPrefix(final String field) {
        final String lower = field.toLowerCase(Locale.ROOT);
        return lower.startsWith(EVENT_PREFIX)
                ? lower.substring(EVENT_PREFIX.length())
                : lower;
    }

    private static List<Map<?, ?>> rows(final Object given) {
        final List<Map<?, ?>> out = new ArrayList<>();
        if (given instanceof final List<?> list) {
            list.forEach(item -> {
                if (item instanceof final Map<?, ?> row) {
                    out.add(row);
                }
            });
        }
        return out;
    }

    // The schema of a list of objects of the given properties, each required.
    private static String rowsOf(final String properties, final String required) {
        return "{\"type\": \"array\", \"items\": {\"type\": \"object\", \"properties\": {" + properties
               + "}, \"required\": [" + required + "], \"additionalProperties\": false}}";
    }


    // --------------------------------------------------------------------------------


    /// A look's answer, read.
    ///
    /// @param placed    By field asked about, where the look places it.
    /// @param unmatched The fields the answer named that match none asked about.
    record Look(Map<String, Object> placed, List<String> unmatched) {

    }
}

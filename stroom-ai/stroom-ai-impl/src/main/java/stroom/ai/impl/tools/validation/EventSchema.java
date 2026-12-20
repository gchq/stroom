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

import stroom.ai.impl.tools.ToolText;
import stroom.util.shared.NullSafe;

import org.w3c.dom.Element;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Deque;
import java.util.HashSet;
import java.util.IdentityHashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.function.Predicate;
import java.util.regex.Pattern;
import java.util.stream.Stream;

/// What the event-logging XSD allows below Event: element order, required elements, choices and values.
///
/// The checks use it to say which elements an XSLT writes where the schema has no place for them, and what an
/// element takes; the translation generator uses it to put elements in schema order, to reject paths the schema
/// does not have (with suggestions), and to check constants against enumerations.
///
/// It is read from the XSD's own text once, and everything it gives is worked out then, for every element below
/// Event (its children, whether it is a leaf, its type, patterns, values and description, and the paths below
/// Event), into maps that are never changed after: one is shared between threads ([HeldSchemas] keeps one per
/// version), and a DOM, which Xerces reads lazily (deferred node expansion), is not safe to read from several
/// threads at once. The declarations it gives ([#event()], [Child#decl()]) are handles to pass back to it; it
/// never reads them as DOM nodes again, except for one it didn't give (read under a lock).
public final class EventSchema {

    /// The XML Schema namespace.
    public static final String XS = "http://www.w3.org/2001/XMLSchema";

    // The particles of a content model the schema reads.
    private static final Set<String> PARTICLES = Set.of("sequence", "choice", "all", "group", "element");

    private static final Pattern SENTENCE_END = Pattern.compile("(?<!e\\.g)(?<!i\\.e)\\.\\s+(?=[A-Z])");
    private static final Pattern WILD_STEP = Pattern.compile("[\\w.-]+|\\*|@[\\w.-]+", Pattern.UNICODE_CHARACTER_CLASS);
    private static final Pattern PREDICATE = Pattern.compile("\\[[^\\]]*]");

    private final String version;
    private final String namespace;
    // The system id of the XML schema document it was read from, or null if not known.
    private final String systemId;
    private final Element event;
    // Read only under its own lock, for a declaration that isn't one of the schema's own.
    private final Reader reader;
    private final Map<Element, Decl> decls;
    private final Map<Integer, List<Branch>> requiredChoices;
    private final Map<String, List<String>> paths;
    private final Map<String, List<String>> values;

    private EventSchema(final Element root) {
        reader = new Reader(root);
        version = reader.version;
        namespace = NullSafe.nonBlankStringElse(XmlTrees.attribute(root, "targetNamespace"),
                HeldSchemas.EVENT_LOGGING_NS);
        systemId = null;
        event = reader.event;
        decls = Collections.unmodifiableMap(reader.everyDecl(event));
        requiredChoices = copied(reader.requiredChoices);
        final Map<String, List<String>> foundPaths = new LinkedHashMap<>();
        final Map<String, List<String>> foundValues = new LinkedHashMap<>();
        index(foundPaths, foundValues);
        paths = copied(foundPaths);
        values = copied(foundValues);
    }

    // A copy of another, read from a document of the given system id: everything it worked out is shared, as none
    // of it is ever changed.
    private EventSchema(final EventSchema other, final String systemId) {
        reader = other.reader;
        version = other.version;
        namespace = other.namespace;
        this.systemId = systemId;
        event = other.event;
        decls = other.decls;
        requiredChoices = other.requiredChoices;
        paths = other.paths;
        values = other.values;
    }

    /// @param xsd The event-logging XSD's text.
    /// @return What it allows.
    /// @throws XmlTrees.NotWellFormedException if it is not well-formed.
    /// @throws IllegalArgumentException        if it declares no Events holding Event.
    public static EventSchema parse(final String xsd) {
        return new EventSchema(XmlTrees.parse(xsd));
    }

    /// @return The schema's version attribute, e.g. `4.1.0`, or null.
    public String version() {
        return version;
    }

    /// @return The namespace its Events are in (the XSD's targetNamespace): `event-logging:3`, or an environment's
    /// fork's own (e.g. `file://xml/schema/accounting/events`).
    public String namespace() {
        return namespace;
    }

    /// @return The system id of the XML schema document it was read from (what an Events document names in its
    /// xsi:schemaLocation), or null if not known.
    public String systemId() {
        return systemId;
    }

    /// @param systemId The system id of the XML schema document it was read from.
    /// @return It, knowing that system id; this one if it already does.
    public EventSchema withSystemId(final String systemId) {
        return Objects.equals(this.systemId, systemId)
                ? this
                : new EventSchema(this, systemId);
    }

    /// @return True if its Events are in an environment's fork of the event-logging schema, not `event-logging:3`.
    public boolean isFork() {
        return !HeldSchemas.EVENT_LOGGING_NS.equals(namespace);
    }

    /// @return The declaration of Event.
    public Element event() {
        return event;
    }

    /// @return Each required choice's id, with its branches in the schema's order: one of them must be taken (see
    /// [Branch#takenBy(Predicate)]).
    public Map<Integer, List<Branch>> requiredChoices() {
        return requiredChoices;
    }

    /// @param branches A choice's branches.
    /// @return The names of all their members, in order.
    public static List<String> names(final List<Branch> branches) {
        return branches.stream()
                .flatMap(branch -> branch.members().stream())
                .toList();
    }

    /// @param branches A choice's branches.
    /// @return What an element may hold one of: a branch of one member by its name, one of several by the list of
    /// their names, e.g. `[[Device, Client, Server], Door]`.
    public static List<Object> oneOf(final List<Branch> branches) {
        return branches.stream()
                .map(branch -> branch.members().size() == 1
                        ? (Object) branch.members().getFirst()
                        : branch.members())
                .toList();
    }

    /// @param allowed An element's children (as [#children(Element)] gives them).
    /// @param present Whether a child of that name is given.
    /// @return The children required where their choice's branch is taken (a member of it is given) that are not
    /// given themselves: in event-logging 3.x, EventSource's Device, where only Client or Server is.
    public static List<Child> missingInBranch(final List<Child> allowed, final Predicate<String> present) {
        return allowed.stream()
                .filter(child -> child.requiredInBranch() && !child.required() && !present.test(child.name()))
                .filter(child -> allowed.stream()
                        .anyMatch(other -> other.sameBranch(child) && present.test(other.name())))
                .toList();
    }

    /// @param decl An element's declaration (local, or a reference to a global one).
    /// @return The elements it may hold, in its content model's order, each once.
    public List<Child> children(final Element decl) {
        return decl(decl).children();
    }

    /// The schema's description of the last element of a path (as [#resolve(String)] gives it): the first
    /// sentence of its own documentation, else its parent's (User for User/Id), else its type's.
    ///
    /// @param chain A path's chain of children.
    /// @return The description, or "" if there is none.
    public String describe(final List<Child> chain) {
        final Decl last = decl(chain.getLast().decl());
        final List<String> candidates = new ArrayList<>();
        candidates.add(last.sentence());
        if (chain.size() > 1) {
            candidates.add(decl(chain.get(chain.size() - 2).decl()).sentence());
        }
        candidates.add(last.complexSentence());
        candidates.add(last.simpleSentence());
        return candidates.stream()
                .filter(sentence -> !sentence.isEmpty())
                .findFirst()
                .orElse("");
    }

    /// @param decl An element's declaration.
    /// @return True if it holds text rather than elements.
    public boolean isLeaf(final Element decl) {
        return decl(decl).leaf();
    }

    /// @param decl A leaf's declaration.
    /// @return The built-in XSD type it ends up as, e.g. `dateTime`, `boolean`, `string`, or null.
    public String baseType(final Element decl) {
        return decl(decl).baseType();
    }

    /// @param decl A leaf's declaration.
    /// @return The XSD patterns its value must match (any one of them), from its simple type or the nearest type
    /// it restricts that has some; empty when it has none.
    public List<String> patterns(final Element decl) {
        return decl(decl).patterns();
    }

    /// @param decl A leaf's declaration.
    /// @return The values it allows, or null if it is not an enumeration.
    public List<String> enumeration(final Element decl) {
        return decl(decl).enumeration();
    }

    /// @param decl An element's declaration.
    /// @return The name of the complex type it is declared with, e.g. `UserComplexType`, or null for an inline
    /// type or a leaf.
    public String typeName(final Element decl) {
        return decl(decl).typeName();
    }

    /// @param decl An element's declaration.
    /// @return True if it is one of the objects a collection of them holds (the members of MultiObjectComplexType:
    /// Object, Folder, File, Email...).
    public boolean isObject(final Element decl) {
        return decl(decl).object();
    }

    /// A step that says which side of its parent what is below it is on: one of the parent's children that holds
    /// elements, where another of them holds the same type (a Move's Source and Destination, an Update's Before and
    /// After, an Authorise's AddGroups and RemoveGroups, a Network's Connect and Close).
    ///
    /// @param parent The parent's declaration.
    /// @param child  One of its children.
    /// @return True if the child is such a side.
    public boolean isSide(final Element parent, final Child child) {
        final Decl self = decl(child.decl());
        if (self.leaf() || self.children().isEmpty()) {
            return false;
        }
        return children(parent).stream()
                .filter(other -> !other.name().equals(child.name()))
                .map(other -> decl(other.decl()))
                .anyMatch(other -> !other.leaf() && !other.children().isEmpty()
                                   && other.typeKey().equals(self.typeKey()));
    }

    /// @param path A path below Event, e.g. `EventSource/User/Id` (a leading `Event/` is allowed).
    /// @return The chain of children it walks.
    /// @throws IllegalArgumentException if the schema has no such path, saying what is allowed where it stops,
    /// what it may have meant, where else the name exists, and which leaf takes it as a value.
    public List<Child> resolve(final String path) {
        final List<Child> chain = new ArrayList<>();
        Element decl = event;
        String walked = "Event";
        for (final String segment : segments(path)) {
            if ("Event".equals(segment) && chain.isEmpty()) {
                continue;
            }
            final List<Child> options = children(decl);
            final Child child = options.stream()
                    .filter(option -> option.name().equals(segment))
                    .findFirst()
                    .orElse(null);
            if (child == null) {
                throw new IllegalArgumentException(noChild(walked, segment, options));
            }
            chain.add(child);
            decl = child.decl();
            walked = walked + "/" + segment;
        }
        return chain;
    }

    /// Whether a path below Event can select several values in one event: an element anywhere on it the schema
    /// lets repeat (Data, say, or the Email holding a Payload/Email/From/EmailAddress), under a wildcard step any of
    /// the elements it stands for. A path the schema doesn't know, or an expression rather than a path, counts as
    /// one value. What an index field's multiplicity needs; to place values one element each, see
    /// [#repeatsInPlace(String)] and [#takesSeveralInPlace(String)].
    ///
    /// @param path A path below Event.
    /// @return True if it can select several values.
    public boolean canRepeat(final String path) {
        final String first = path.split(" ! ", -1)[0];
        final List<String> steps = segments(PREDICATE.matcher(first).replaceAll(""));
        if (steps.isEmpty() || steps.stream().anyMatch(step -> !WILD_STEP.matcher(step).matches())) {
            return false;
        }
        List<Element> current = List.of(event);
        for (final String step : steps) {
            if ("Event".equals(step) && current.size() == 1 && current.getFirst() == event) {
                continue;
            }
            if (step.startsWith("@")) {
                break;
            }
            final List<Child> children = current.stream()
                    .flatMap(decl -> children(decl).stream())
                    .filter(child -> "*".equals(step) || child.name().equals(step))
                    .toList();
            if (children.isEmpty()) {
                return false;
            }
            if (children.stream().anyMatch(Child::repeatable)) {
                return true;
            }
            current = children.stream().map(Child::decl).toList();
        }
        return false;
    }

    /// Whether the last element of a path below Event may itself occur more than once where it is: its own
    /// maxOccurs, or that of a sequence, choice or group reference around it in its parent's content model, allows
    /// more than one (View/Folder, Send/Payload/Email). An element higher up that repeats doesn't count: each Email
    /// of Send/Payload has one From. Under a wildcard step, any of the elements it stands for.
    ///
    /// @param path A plain path below Event, e.g. `EventDetail/Send/Payload/Email`.
    /// @return True if its last element may repeat in its parent; false for a path the schema doesn't know, or an
    /// expression rather than a path.
    public boolean repeatsInPlace(final String path) {
        final List<List<Child>> steps = steps(path);
        return steps != null && steps.getLast().stream().anyMatch(Child::repeatable);
    }

    /// Whether a leaf path below Event can be given several values in one event, one element a value: the leaf,
    /// or the element holding it, may occur more than once in its own parent (Data; Destination/User for
    /// Destination/User/EmailAddress). Not Payload/Email/From/EmailAddress: neither From nor its EmailAddress
    /// repeats in an Email, and an Email a value would be another email.
    ///
    /// @param path A plain path below Event to a leaf.
    /// @return True if a value an element can be written there; false for a path the schema doesn't know, or an
    /// expression rather than a path.
    public boolean takesSeveralInPlace(final String path) {
        final List<List<Child>> steps = steps(path);
        if (steps == null) {
            return false;
        }
        return steps.getLast().stream().anyMatch(Child::repeatable)
               || steps.size() > 1 && steps.get(steps.size() - 2).stream().anyMatch(Child::repeatable);
    }

    // The children each element step of a plain path stands for (several under a wildcard), up to any attribute
    // step; null for an expression, a path the schema doesn't have, or one with no element step.
    private List<List<Child>> steps(final String path) {
        final List<String> names = segments(PREDICATE.matcher(path.split(" ! ", -1)[0]).replaceAll(""));
        if (names.isEmpty() || names.stream().anyMatch(step -> !WILD_STEP.matcher(step).matches())) {
            return null;
        }
        final List<List<Child>> steps = new ArrayList<>();
        List<Element> current = List.of(event);
        for (final String step : names) {
            if ("Event".equals(step) && steps.isEmpty()) {
                continue;
            }
            if (step.startsWith("@")) {
                break;
            }
            final List<Child> children = current.stream()
                    .flatMap(decl -> children(decl).stream())
                    .filter(child -> "*".equals(step) || child.name().equals(step))
                    .toList();
            if (children.isEmpty()) {
                return null;
            }
            steps.add(children);
            current = children.stream().map(Child::decl).toList();
        }
        return steps.isEmpty()
                ? null
                : steps;
    }

    /// Whether the schema has an element at a path below Event: predicates are ignored, a wildcard step stands for
    /// any child, and a trailing attribute step is not judged (attributes aren't modelled). Otherwise an index
    /// plan written by hand could name sources no Event has, and nothing would say so.
    ///
    /// @param path A plain path below Event, e.g. `EventDetail/Network/*/Data[@Name='App']/@Value`.
    /// @return False only for a plain path one of whose element steps the schema has no place for; an expression
    /// rather than a path counts as known.
    public boolean hasPath(final String path) {
        final List<String> steps = segments(PREDICATE.matcher(path.split(" ! ", -1)[0]).replaceAll(""));
        if (steps.isEmpty() || steps.stream().anyMatch(step -> !WILD_STEP.matcher(step).matches())) {
            return true;
        }
        List<Element> current = List.of(event);
        for (final String step : steps) {
            if ("Event".equals(step) && current.size() == 1 && current.getFirst() == event) {
                continue;
            }
            if (step.startsWith("@")) {
                return true;
            }
            current = current.stream()
                    .flatMap(decl -> children(decl).stream())
                    .filter(child -> "*".equals(step) || child.name().equals(step))
                    .map(Child::decl)
                    .toList();
            if (current.isEmpty()) {
                return false;
            }
        }
        return true;
    }

    /// @return The names of the elements below Event (six levels down, as [#pathsNamed] knows them): what may be
    /// written inside an Event, e.g. `EventSource`, `Location`, `Device`.
    public Set<String> elementNames() {
        return paths.keySet();
    }

    /// @param name An element's name.
    /// @return The paths below Event whose last element is that name, shortest first.
    public List<String> pathsNamed(final String name) {
        return paths.getOrDefault(name, List.of());
    }

    /// @param value A value.
    /// @return The leaf paths whose enumeration allows it, e.g. `Logon` gives
    /// `Event/EventDetail/Authenticate/Action`.
    public List<String> pathsWithValue(final String value) {
        return values.getOrDefault(value, List.of());
    }

    // What the schema worked out for a declaration it gave; one it didn't is read from the DOM, under the lock.
    private Decl decl(final Element decl) {
        final Decl known = decls.get(decl);
        if (known != null) {
            return known;
        }
        synchronized (reader) {
            return reader.decl(decl);
        }
    }

    private String noChild(final String walked, final String segment, final List<Child> options) {
        final List<String> names = options.stream().map(Child::name).toList();
        final List<String> close = CloseMatches.closeMatches(segment, names, CloseMatches.DEFAULT_COUNT,
                CloseMatches.DEFAULT_CUTOFF);
        final List<String> named = pathsNamed(segment);
        final List<String> elsewhere = Stream.concat(
                        named.stream().filter(p -> p.startsWith(walked + "/")),
                        named.stream().filter(p -> !p.startsWith(walked + "/")))
                .limit(4)
                .toList();
        final List<String> valueOf = pathsWithValue(segment).stream().limit(3).toList();
        return "'" + walked + "' has no child '" + segment + "'."
               + (close.isEmpty()
                ? ""
                : " Did you mean " + ToolText.list(close) + "?")
               + (elsewhere.isEmpty()
                ? ""
                : " '" + segment + "' exists at: " + ToolText.list(elsewhere) + ".")
               + (valueOf.isEmpty()
                ? ""
                : " '" + segment + "' is a value of: " + ToolText.list(valueOf) + " (map a constant to it).")
               + " Allowed here: " + ToolText.list(names);
    }

    // The paths below Event (six levels down) by their last element's name, and the leaf paths by the values
    // their enumerations allow.
    private void index(final Map<String, List<String>> foundPaths, final Map<String, List<String>> foundValues) {
        final Deque<Queued> queue = new ArrayDeque<>();
        queue.add(new Queued(event, "Event", 0));
        while (!queue.isEmpty()) {
            final Queued next = queue.removeFirst();
            for (final Child child : children(next.decl())) {
                final String here = next.path() + "/" + child.name();
                foundPaths.computeIfAbsent(child.name(), k -> new ArrayList<>()).add(here);
                if (isLeaf(child.decl())) {
                    for (final String value : Objects.requireNonNullElse(enumeration(child.decl()),
                            List.<String>of())) {
                        foundValues.computeIfAbsent(value, k -> new ArrayList<>()).add(here);
                    }
                }
                if (next.level() < 6) {
                    queue.add(new Queued(child.decl(), here, next.level() + 1));
                }
            }
        }
    }

    // A map that can't be changed, of lists that can't be changed, in the same order.
    private static <K, V> Map<K, List<V>> copied(final Map<K, List<V>> map) {
        final Map<K, List<V>> copy = new LinkedHashMap<>();
        map.forEach((key, list) -> copy.put(key, List.copyOf(list)));
        return Collections.unmodifiableMap(copy);
    }

    private static List<String> segments(final String path) {
        final List<String> segments = new ArrayList<>();
        for (final String segment : path.split("/", -1)) {
            if (!segment.isEmpty()) {
                segments.add(segment);
            }
        }
        return segments;
    }


    // --------------------------------------------------------------------------------


    /// An element a content model allows.
    ///
    /// @param name             Its name.
    /// @param decl             Its declaration (local, or the global one it refers to).
    /// @param index            Its position in the parent's content model.
    /// @param required         True if it must appear (not optional, not in a choice).
    /// @param repeatable       True if it may appear more than once in its parent: its own maxOccurs, or that of
    ///                         anything around it in the parent's content model (a sequence, a choice, a group
    ///                         reference), allows more than one. Elements above the parent are not counted: an
    ///                         Email repeats in Send/Payload, its From doesn't (see [EventSchema#canRepeat(String)]
    ///                         for a path).
    /// @param choice           The id of the choice it belongs to, or null.
    /// @param alternative      True if that choice is one-of (neither it nor anything around it repeats), so an
    ///                         element holds only one of its branches; false for a member of a choice that repeats
    ///                         (its members may be mixed, each any number of times) or an element in no choice.
    /// @param branch           Which of that choice's branches it is in (0 for the first), or null when in no
    ///                         choice. A branch is one member of the choice, or a sequence of several: in
    ///                         event-logging 3.x, EventSource's choice of Device, Client and Server, or Door.
    /// @param requiredInBranch True if it must appear wherever its branch is taken (not optional within it, as
    ///                         Device in its branch); for an element in no choice, the same as `required`.
    public record Child(String name, Element decl, int index, boolean required, boolean repeatable,
                        Integer choice, boolean alternative, Integer branch, boolean requiredInBranch) {

        /// @param other Another child of the same parent.
        /// @return True if both are in the same branch of the same choice (it included): they may be given together.
        public boolean sameBranch(final Child other) {
            return choice != null && choice.equals(other.choice()) && Objects.equals(branch, other.branch());
        }

        /// @param other Another child of the same parent.
        /// @return True if an element may not hold both: they are in different branches of the same one-of choice.
        public boolean excludes(final Child other) {
            return alternative && other.alternative() && choice.equals(other.choice())
                   && !Objects.equals(branch, other.branch());
        }
    }

    /// One branch of a choice: the elements taking it may give, a member of the choice of its own or a sequence of
    /// them.
    ///
    /// @param members  Their names, in order.
    /// @param required The names of those that must appear when it is taken (Device, in event-logging 3.x's Device,
    ///                 Client and Server), each a member.
    public record Branch(List<String> members, List<String> required) {

        /// @param members  Their names, in order.
        /// @param required The names of those that must appear when it is taken.
        public Branch {
            members = List.copyOf(members);
            required = List.copyOf(required);
        }

        /// @param present Whether an element of that name is given.
        /// @return True if what is given takes it: each member it requires, or, when it requires none, any member.
        /// A branch any of whose members may be left out could be taken empty; it is still only counted when one is
        /// given, as an element is only written with something in it.
        public boolean takenBy(final Predicate<String> present) {
            return required.isEmpty()
                    ? members.stream().anyMatch(present)
                    : required.stream().allMatch(present);
        }
    }

    // What the schema gives for one declaration, worked out once.
    private record Decl(List<Child> children,
                        boolean leaf,
                        String typeName,
                        String typeKey,
                        boolean object,
                        String baseType,
                        List<String> patterns,
                        List<String> enumeration,
                        String sentence,
                        String complexSentence,
                        String simpleSentence) {

    }

    private record Found(String name, Element decl, boolean required, boolean repeatable, Integer choice,
                         boolean alternative, Integer branch, boolean requiredInBranch) {

    }

    // Where a particle sits in its type's content model: the choice and branch it is in (or nulls), whether
    // something above it may be left out (optional), whether something above it within its branch may
    // (branchOptional: the same as optional when in no choice), and whether something above it (a sequence, choice
    // or group reference) may occur more than once (repeats).
    private record Place(Integer choice, Integer branch, boolean optional, boolean branchOptional, boolean repeats) {

        private static final Place TOP = new Place(null, null, false, false, false);

        // Within a particle of the given occurrence.
        private Place within(final boolean mayBeLeftOut, final boolean mayRepeat) {
            return new Place(choice, branch, optional || mayBeLeftOut, branchOptional || mayBeLeftOut,
                    repeats || mayRepeat);
        }
    }

    private record Queued(Element decl, String path, int level) {

    }

    // Reads the XSD's DOM: only while the schema is made, and then only under its lock.
    private static final class Reader {

        private final String version;
        private final Map<String, Element> types = new LinkedHashMap<>();
        private final Map<String, Element> simple = new LinkedHashMap<>();
        private final Map<String, Element> groups = new LinkedHashMap<>();
        private final Map<String, Element> elements = new LinkedHashMap<>();
        private final Map<Element, List<Child>> childrenOf = new IdentityHashMap<>();
        private final Map<Element, Integer> choiceIds = new IdentityHashMap<>();
        private final Map<Integer, List<Branch>> requiredChoices = new LinkedHashMap<>();
        // The objects a collection of them holds: MultiObjectComplexType's members.
        private final Set<Element> objects = Collections.newSetFromMap(new IdentityHashMap<>());
        private final Element event;

        private Reader(final Element root) {
            version = XmlTrees.attribute(root, "version");
            for (final Element child : XmlTrees.children(root)) {
                if (!XS.equals(child.getNamespaceURI())) {
                    continue;
                }
                final String name = child.getAttribute("name");
                switch (child.getLocalName()) {
                    case "complexType" -> types.putIfAbsent(name, child);
                    case "simpleType" -> simple.putIfAbsent(name, child);
                    case "group" -> groups.putIfAbsent(name, child);
                    case "element" -> elements.putIfAbsent(name, child);
                    default -> {
                        // Nothing else is read.
                    }
                }
            }
            final Element events = elements.get("Events");
            if (events == null) {
                throw new IllegalArgumentException("It is not an event-logging schema: it declares no Events "
                                                   + "element");
            }
            event = children(events).stream()
                    .filter(child -> "Event".equals(child.name()))
                    .findFirst()
                    .map(Child::decl)
                    .orElseThrow(() -> new IllegalArgumentException("Its Events element holds no Event"));
            final Element multiObject = types.get("MultiObjectComplexType");
            if (multiObject != null) {
                final List<Found> members = new ArrayList<>();
                walkType(multiObject, members, Place.TOP);
                members.forEach(member -> objects.add(resolve(member.decl())));
            }
        }

        // Every declaration below Event (Event's own included), with what the schema gives for it.
        private Map<Element, Decl> everyDecl(final Element from) {
            final Map<Element, Decl> found = new IdentityHashMap<>();
            final Deque<Element> queue = new ArrayDeque<>();
            queue.add(from);
            while (!queue.isEmpty()) {
                final Element next = queue.removeFirst();
                if (found.containsKey(next)) {
                    continue;
                }
                final Decl decl = decl(next);
                found.put(next, decl);
                decl.children().forEach(child -> queue.add(child.decl()));
            }
            return found;
        }

        private Decl decl(final Element decl) {
            final Element resolved = resolve(decl);
            final Element complexType = complex(resolved);
            final String typeName = complexType != null && xs(resolved, "complexType") == null
                    ? local(XmlTrees.attribute(resolved, "type"))
                    : null;
            return new Decl(children(resolved),
                    complexType == null || xs(complexType, "simpleContent") != null,
                    typeName,
                    typeName != null
                            ? typeName
                            : inlineKey(resolved),
                    objects.contains(resolved),
                    baseType(resolved),
                    patterns(resolved),
                    enumeration(resolved),
                    firstSentence(resolved),
                    firstSentence(complexType),
                    firstSentence(simpleType(resolved)));
        }

        private List<Child> children(final Element decl) {
            final Element resolved = resolve(decl);
            final List<Child> known = childrenOf.get(resolved);
            if (known != null) {
                return known;
            }
            final List<Found> found = new ArrayList<>();
            final Element complexType = complex(resolved);
            if (complexType != null) {
                walkType(complexType, found, Place.TOP);
            }
            final Set<String> seen = new HashSet<>();
            final List<Child> out = new ArrayList<>();
            for (final Found entry : found) {
                if (seen.add(entry.name())) {
                    out.add(new Child(entry.name(), resolve(entry.decl()), out.size(), entry.required(),
                            entry.repeatable(), entry.choice(), entry.alternative(), entry.branch(),
                            entry.requiredInBranch()));
                }
            }
            final List<Child> children = List.copyOf(out);
            childrenOf.put(resolved, children);
            return children;
        }

        // An inline type by what it holds: each child's name and declared type, so two declared alike (an
        // Authorise's AddGroups and RemoveGroups, each with its own documentation) are the same.
        private String inlineKey(final Element resolved) {
            final StringBuilder key = new StringBuilder("inline:");
            for (final Child child : children(resolved)) {
                key.append(child.name()).append('=')
                        .append(Objects.requireNonNullElse(XmlTrees.attribute(child.decl(), "type"), ""))
                        .append(child.required()
                                ? "!"
                                : "?")
                        .append(child.repeatable()
                                ? "*"
                                : "")
                        .append(';');
            }
            return key.toString();
        }

        private String baseType(final Element resolved) {
            Element simpleType = simpleType(resolved);
            String name = local(XmlTrees.attribute(resolved, "type"));
            for (int i = 0; i < 10; i++) {
                if (simpleType == null) {
                    return name;
                }
                final Element restriction = xs(simpleType, "restriction");
                if (restriction == null) {
                    return "string";
                }
                name = local(XmlTrees.attribute(restriction, "base"));
                simpleType = simple.get(name);
            }
            return name;
        }

        private List<String> patterns(final Element decl) {
            Element simpleType = simpleType(decl);
            for (int i = 0; i < 10; i++) {
                if (simpleType == null) {
                    return List.of();
                }
                final Element restriction = xs(simpleType, "restriction");
                if (restriction == null) {
                    return List.of();
                }
                final List<String> found = xsAll(restriction, "pattern").stream()
                        .map(pattern -> pattern.getAttribute("value"))
                        .filter(value -> !value.isEmpty())
                        .toList();
                if (!found.isEmpty()) {
                    return found;
                }
                simpleType = simple.get(local(XmlTrees.attribute(restriction, "base")));
            }
            return List.of();
        }

        private List<String> enumeration(final Element decl) {
            Element simpleType = simpleType(decl);
            for (int i = 0; i < 10; i++) {
                if (simpleType == null) {
                    return null;
                }
                final Element restriction = xs(simpleType, "restriction");
                if (restriction == null) {
                    return null;
                }
                final List<String> found = xsAll(restriction, "enumeration").stream()
                        .map(value -> value.getAttribute("value"))
                        .toList();
                if (!found.isEmpty()) {
                    return found;
                }
                simpleType = simple.get(local(XmlTrees.attribute(restriction, "base")));
            }
            return null;
        }

        // A complex type's particles, where they sit in it.
        private void walkType(final Element complexType, final List<Found> out, final Place place) {
            for (final Element node : XmlTrees.children(complexType)) {
                final String tag = xsName(node);
                if ("complexContent".equals(tag) || "simpleContent".equals(tag)) {
                    for (final Element derivation : XmlTrees.children(node)) {
                        final Element base = types.get(local(XmlTrees.attribute(derivation, "base")));
                        if ("extension".equals(xsName(derivation)) && base != null) {
                            walkType(base, out, place);
                        }
                        walkType(derivation, out, place);
                    }
                } else if (PARTICLES.contains(tag)) {
                    particle(node, out, place);
                }
            }
        }

        // An element may occur more than once when its own maxOccurs allows it or when anything around it does: in
        // event-logging 4.x, View's objects are a choice of elements each maxOccurs 1, inside a reference to
        // MultiObjectGroup with maxOccurs unbounded, so each object may repeat and different ones may be mixed.
        private void particle(final Element node, final List<Found> out, final Place place) {
            final Place here = place.within(Integer.valueOf(0).equals(occurs(node, "minOccurs")),
                    occursMoreThanOnce(node));
            final String tag = xsName(node);
            if ("element".equals(tag)) {
                final String name = node.hasAttribute("name")
                        ? node.getAttribute("name")
                        : local(node.getAttribute("ref"));
                out.add(new Found(name, node, !here.optional() && place.choice() == null, here.repeats(),
                        place.choice(), place.choice() != null && !place.repeats(), place.branch(),
                        !here.branchOptional()));
            } else if ("sequence".equals(tag) || "all".equals(tag)) {
                for (final Element child : XmlTrees.children(node)) {
                    particle(child, out, here);
                }
            } else if ("choice".equals(tag)) {
                choice(node, out, place, here);
            } else if ("group".equals(tag)) {
                final Element group = node.hasAttribute("ref")
                        ? groups.get(local(node.getAttribute("ref")))
                        : node;
                if (group != null) {
                    for (final Element child : XmlTrees.children(group)) {
                        final String childTag = xsName(child);
                        if ("sequence".equals(childTag) || "choice".equals(childTag) || "all".equals(childTag)) {
                            particle(child, out, here);
                        }
                    }
                }
            }
        }

        // One of its branches (a choice that occurs once, in nothing that repeats: members of different branches
        // are alternatives, those of one branch, a sequence's, go together), or, when the choice or anything around
        // it repeats, any number of its members, mixed (they are passed repeats); either way a required choice needs
        // one of its branches taken, and no member is required on its own, only within its branch. A group's choice
        // is one node wherever the group is referred to, so whether its members are alternatives is worked out for
        // each place, from repeats, not kept by its id. A choice that repeats inside another choice is taken as part
        // of that one (its id, and its branch there), each member optional within the branch.
        private void choice(final Element node, final List<Found> out, final Place place, final Place here) {
            final boolean merged = here.repeats() && place.choice() != null;
            final Integer id = merged
                    ? place.choice()
                    : choiceIds.computeIfAbsent(node, k -> choiceIds.size());
            final List<Branch> branches = new ArrayList<>();
            int index = 0;
            for (final Element child : XmlTrees.children(node)) {
                if (!PARTICLES.contains(xsName(child))) {
                    continue;
                }
                final int before = out.size();
                final Place inBranch = merged
                        ? new Place(id, place.branch(), here.optional(), true, here.repeats())
                        : new Place(id, index, here.optional(), false, here.repeats());
                particle(child, out, inBranch);
                final List<Found> found = out.subList(before, out.size());
                if (!found.isEmpty()) {
                    branches.add(new Branch(found.stream().map(Found::name).toList(), found.stream()
                            .filter(entry -> id.equals(entry.choice()) && entry.requiredInBranch())
                            .map(Found::name)
                            .toList()));
                }
                index++;
            }
            if (!here.optional() && place.choice() == null) {
                requiredChoices.put(id, List.copyOf(branches));
            }
        }

        private Element resolve(final Element decl) {
            if (decl.hasAttribute("ref")) {
                return elements.getOrDefault(local(decl.getAttribute("ref")), decl);
            }
            return decl;
        }

        private Element complex(final Element decl) {
            final Element resolved = resolve(decl);
            final Element inline = xs(resolved, "complexType");
            return inline != null
                    ? inline
                    : types.get(local(XmlTrees.attribute(resolved, "type")));
        }

        private Element simpleType(final Element decl) {
            final Element resolved = resolve(decl);
            final Element inline = xs(resolved, "simpleType");
            return inline != null
                    ? inline
                    : simple.get(local(XmlTrees.attribute(resolved, "type")));
        }

        private static String firstSentence(final Element node) {
            if (node == null) {
                return "";
            }
            final Element annotation = xs(node, "annotation");
            final Element documentation = annotation == null
                    ? null
                    : xs(annotation, "documentation");
            final String text = documentation == null
                    ? ""
                    : String.join(" ", XmlTrees.text(documentation).split("\\s+")).strip();
            if (text.isEmpty()) {
                return "";
            }
            // A sentence ends at a full stop before a capital, not at 'e.g.' or 'i.e.'.
            final String first = SENTENCE_END.split(text, 2)[0];
            return stripTrailingFullStops(first) + ".";
        }

        private static String stripTrailingFullStops(final String text) {
            int end = text.length();
            while (end > 0 && text.charAt(end - 1) == '.') {
                end--;
            }
            return text.substring(0, end);
        }

        // True for maxOccurs unbounded or over 1.
        private static boolean occursMoreThanOnce(final Element node) {
            final Integer maximum = occurs(node, "maxOccurs");
            return maximum == null || maximum > 1;
        }

        private static Integer occurs(final Element node, final String attribute) {
            final String value = node.hasAttribute(attribute)
                    ? node.getAttribute(attribute)
                    : "1";
            return "unbounded".equals(value)
                    ? null
                    : Integer.valueOf(value);
        }

        private static String local(final String qName) {
            if (qName == null || qName.isEmpty()) {
                return null;
            }
            final int colon = qName.lastIndexOf(':');
            return colon >= 0
                    ? qName.substring(colon + 1)
                    : qName;
        }

        private static String xsName(final Element element) {
            return XS.equals(element.getNamespaceURI())
                    ? element.getLocalName()
                    : "";
        }

        private static Element xs(final Element parent, final String localName) {
            return XmlTrees.children(parent).stream()
                    .filter(child -> localName.equals(xsName(child)))
                    .findFirst()
                    .orElse(null);
        }

        private static List<Element> xsAll(final Element parent, final String localName) {
            return XmlTrees.children(parent).stream()
                    .filter(child -> localName.equals(xsName(child)))
                    .toList();
        }
    }
}

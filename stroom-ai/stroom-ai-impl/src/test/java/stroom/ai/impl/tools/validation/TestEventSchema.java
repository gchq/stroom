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

import stroom.ai.impl.tools.validation.EventSchema.Child;

import org.junit.jupiter.api.Test;
import org.w3c.dom.Element;
import org.w3c.dom.NodeList;

import java.io.IOException;
import java.io.InputStream;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Deque;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/// What the event-logging XSD allows below Event, read from the 4.1.0 schema.
class TestEventSchema {

    private static final EventSchema SCHEMA = EventSchema.parse(HeldSchemasWorld.XSD_4_1_0);

    @Test
    void testAPathResolvesToItsChainOfChildren() {
        final List<Child> chain = SCHEMA.resolve("Event/EventSource/User/Id");
        assertThat(chain).extracting(Child::name).containsExactly("EventSource", "User", "Id");
        assertThat(SCHEMA.isLeaf(chain.getLast().decl())).isTrue();
        assertThat(SCHEMA.resolve("")).isEmpty();
    }

    @Test
    void testAPathTheSchemaHasNotSaysWhatItMayHaveMeant() {
        assertThatThrownBy(() -> SCHEMA.resolve("EventSource/Usr"))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageStartingWith("'Event/EventSource' has no child 'Usr'. Did you mean ['User'")
                .hasMessageContaining(" Allowed here: [");
        // A value of an enumeration is said to be one.
        assertThatThrownBy(() -> SCHEMA.resolve("EventDetail/Authenticate/Logon"))
                .hasMessageContaining("'Logon' is a value of: ['Event/EventDetail/Authenticate/Action'");
    }

    @Test
    void testPathsNamedAreShortestFirst() {
        final List<String> users = SCHEMA.pathsNamed("User");
        assertThat(users.getFirst()).isEqualTo("Event/EventSource/User");
        assertThat(users).contains("Event/EventDetail/Authenticate/User");
        assertThat(SCHEMA.pathsNamed("Nowhere")).isEmpty();
    }

    @Test
    void testRepeatableElementsAreKnown() {
        assertThat(SCHEMA.canRepeat("EventDetail/Unknown/Data")).isTrue();
        assertThat(SCHEMA.canRepeat("EventTime/TimeCreated")).isFalse();
        assertThat(SCHEMA.canRepeat("concat(a, b)")).isFalse();
    }

    @Test
    void testAnElementInARepeatingGroupRepeats() {
        // View's objects: a choice whose members are each maxOccurs 1, inside a reference to MultiObjectGroup with
        // maxOccurs unbounded.
        assertThat(child("EventDetail/View", "Folder").repeatable()).isTrue();
        assertThat(child("EventDetail/Move/Source", "Email").repeatable()).isTrue();
        assertThat(child("EventDetail/Authorise", "User").repeatable()).isTrue();
        assertThat(SCHEMA.canRepeat("EventDetail/View/Folder/Path")).isTrue();
    }

    @Test
    void testAnElementRepeatsInItsOwnParentNotBecauseOfOneAbove() {
        // Send/Payload's Email repeats (MultiObjectGroup), but each Email has one From (maxOccurs 1 in
        // EmailComplexType's sequence).
        assertThat(child("EventDetail/Send/Payload", "Email").repeatable()).isTrue();
        assertThat(child("EventDetail/Send/Payload/Email", "From").repeatable()).isFalse();
        assertThat(child("EventDetail/Send/Payload/Email/From", "EmailAddress").repeatable()).isFalse();

        assertThat(SCHEMA.repeatsInPlace("EventDetail/Send/Payload/Email")).isTrue();
        assertThat(SCHEMA.repeatsInPlace("Event/EventDetail/View/Folder")).isTrue();
        assertThat(SCHEMA.repeatsInPlace("EventDetail/Send/Payload/Email/From")).isFalse();
        assertThat(SCHEMA.repeatsInPlace("EventDetail/View/Outcome")).isFalse();
        assertThat(SCHEMA.repeatsInPlace("EventDetail/*/Folder")).isTrue();
        assertThat(SCHEMA.repeatsInPlace("EventDetail/Nowhere")).isFalse();
        assertThat(SCHEMA.repeatsInPlace("concat(a, b)")).isFalse();

        // A value an element: the leaf or the element holding it repeats in its parent.
        assertThat(SCHEMA.takesSeveralInPlace("EventDetail/Send/Destination/User/EmailAddress")).isTrue();
        assertThat(SCHEMA.takesSeveralInPlace("EventDetail/Unknown/Data")).isTrue();
        assertThat(SCHEMA.takesSeveralInPlace("EventDetail/Send/Payload/Email/From/EmailAddress")).isFalse();
        assertThat(SCHEMA.takesSeveralInPlace("EventSource/User/Id")).isFalse();

        // A path can still select several values in one event (what an index field needs): an Email each.
        assertThat(SCHEMA.canRepeat("EventDetail/Send/Payload/Email/From/EmailAddress")).isTrue();
        assertThat(SCHEMA.canRepeat("EventDetail/*/Resource/HTTPMethod")).isTrue();
    }

    @Test
    void testMembersOfAChoiceInARepeatingGroupMayBeMixed() {
        final Child object = child("EventDetail/View", "Object");
        final Child folder = child("EventDetail/View", "Folder");
        assertThat(object.choice()).isNotNull().isEqualTo(folder.choice());
        assertThat(object.alternative()).isFalse();
        assertThat(folder.alternative()).isFalse();
        assertThat(object.required()).isFalse();
        // One of them is still needed.
        assertThat(EventSchema.names(SCHEMA.requiredChoices().get(folder.choice()))).contains("Object", "Folder");
    }

    @Test
    void testMembersOfAOneOfChoiceAreAlternatives() {
        // Network's Bind, Connect, Close...: a choice that occurs once, in nothing that repeats.
        final Child connect = child("EventDetail/Network", "Connect");
        final Child close = child("EventDetail/Network", "Close");
        assertThat(connect.choice()).isNotNull().isEqualTo(close.choice());
        assertThat(connect.alternative()).isTrue();
        assertThat(close.alternative()).isTrue();
        assertThat(connect.repeatable()).isFalse();
        // Its Data may repeat, but is still one of the choice's members.
        final Child data = child("EventDetail/Network", "Data");
        assertThat(data.repeatable()).isTrue();
        assertThat(data.alternative()).isTrue();
        // EventDetail's actions too.
        assertThat(child("EventDetail", "View").alternative()).isTrue();
        assertThat(child("EventDetail", "View").repeatable()).isFalse();
    }

    @Test
    void testAnElementThatOccursOnceInASequenceThatDoesNotRepeatOccursOnce() {
        // View's Outcome follows the repeating objects in a sequence that occurs once.
        final Child outcome = child("EventDetail/View", "Outcome");
        assertThat(outcome.repeatable()).isFalse();
        assertThat(outcome.choice()).isNull();
        assertThat(outcome.alternative()).isFalse();
        assertThat(child("EventTime", "TimeCreated").repeatable()).isFalse();
        assertThat(SCHEMA.canRepeat("EventDetail/View/Outcome/Success")).isFalse();
    }

    @Test
    void testAChoiceThatRepeatsItselfLetsItsMembersBeMixedIn352() {
        // 3.5.2's View holds its objects in a choice with maxOccurs unbounded.
        final EventSchema schema352 = EventSchema.parse(resource352());
        final Child object = child(schema352, "EventDetail/View", "Object");
        final Child folder = child(schema352, "EventDetail/View", "Folder");
        assertThat(folder.repeatable()).isTrue();
        assertThat(object.alternative()).isFalse();
        assertThat(folder.alternative()).isFalse();
        assertThat(child(schema352, "EventDetail/View", "Outcome").repeatable()).isFalse();
        assertThat(child(schema352, "EventDetail", "View").alternative()).isTrue();
    }

    @Test
    void testKnownPathsAreTold() {
        assertThat(SCHEMA.hasPath("EventSource/User/Id")).isTrue();
        assertThat(SCHEMA.hasPath("Event/EventTime/TimeCreated")).isTrue();
        // A wildcard step stands for any child; predicates and a trailing attribute aren't judged.
        assertThat(SCHEMA.hasPath("EventDetail/*/Data[@Name='x']/@Value")).isTrue();
        assertThat(SCHEMA.hasPath("EventDetail/Unknown/Data/@Value")).isTrue();
        // An element no Event has there.
        assertThat(SCHEMA.hasPath("EventSource/User/Mail")).isFalse();
        assertThat(SCHEMA.hasPath("EventDetail/*/Nonsense")).isFalse();
        // An expression rather than a path counts as known.
        assertThat(SCHEMA.hasPath("concat(a, b)")).isTrue();
    }

    @Test
    void testALeafsTypeAndValues() {
        final Child created = SCHEMA.resolve("EventTime/TimeCreated").getLast();
        assertThat(SCHEMA.baseType(created.decl())).isEqualTo("dateTime");
        assertThat(SCHEMA.enumeration(created.decl())).isNull();
        final Child action = SCHEMA.resolve("EventDetail/Authenticate/Action").getLast();
        assertThat(SCHEMA.enumeration(action.decl())).contains("Logon", "Logoff");
    }

    @Test
    void testTheDomIsNotReadOnceTheSchemaIsMade() {
        // Before, children, paths and values were worked out from the DOM as they were asked for, from whichever
        // thread asked (HeldSchemas shares one schema), and a Xerces DOM is not safe to read from several threads.
        // Here the DOM is emptied once the schema is made: nothing it gives changes.
        final EventSchema schema = EventSchema.parse(HeldSchemasWorld.XSD_4_1_0);
        final Map<String, Object> before = everything(schema);
        final NodeList all = schema.event().getOwnerDocument().getElementsByTagName("*");
        final List<Element> elements = new ArrayList<>();
        for (int i = 0; i < all.getLength(); i++) {
            elements.add((Element) all.item(i));
        }
        for (final Element element : elements) {
            while (element.getFirstChild() != null) {
                element.removeChild(element.getFirstChild());
            }
        }

        assertThat(everything(schema)).isEqualTo(before);
    }

    @Test
    void testOneSchemaGivesTheSameAnswersOnManyThreadsAtOnce() throws Exception {
        final EventSchema schema = EventSchema.parse(HeldSchemasWorld.XSD_4_1_0);
        final Map<String, Object> expected = everything(EventSchema.parse(HeldSchemasWorld.XSD_4_1_0));
        final ExecutorService executor = Executors.newFixedThreadPool(8);
        try {
            final CountDownLatch start = new CountDownLatch(1);
            final List<Future<Map<String, Object>>> answers = new ArrayList<>();
            for (int i = 0; i < 8; i++) {
                answers.add(executor.submit(() -> {
                    start.await();
                    return everything(schema);
                }));
            }
            start.countDown();
            for (final Future<Map<String, Object>> answer : answers) {
                assertThat(answer.get(60, TimeUnit.SECONDS)).isEqualTo(expected);
            }
        } finally {
            executor.shutdownNow();
        }
    }

    @Test
    void testAnXsdThatIsNotEventLoggingIsRefused() {
        assertThatThrownBy(() -> EventSchema.parse("<xs:schema xmlns:xs=\"http://www.w3.org/2001/XMLSchema\"/>"))
                .isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    void testMembersOfOneBranchOfAChoiceAreNotAlternativesIn342() {
        // event-logging 3.0.0-3.4.2: EventSource holds a choice of [Device, Client, Server] or [Door].
        final EventSchema schema342 = EventSchema.parse(generationResource("event-logging-v3.4.2.xsd"));
        final Child device = child(schema342, "EventSource", "Device");
        final Child client = child(schema342, "EventSource", "Client");
        final Child server = child(schema342, "EventSource", "Server");
        final Child door = child(schema342, "EventSource", "Door");
        assertThat(device.choice()).isNotNull().isEqualTo(door.choice());
        assertThat(device.alternative()).isTrue();
        assertThat(device.branch()).isEqualTo(client.branch()).isEqualTo(server.branch()).isEqualTo(0);
        assertThat(door.branch()).isEqualTo(1);
        assertThat(device.sameBranch(client)).isTrue();
        assertThat(device.excludes(client)).isFalse();
        assertThat(client.excludes(server)).isFalse();
        assertThat(device.excludes(door)).isTrue();
        assertThat(door.excludes(server)).isTrue();
    }

    @Test
    void testAMemberKeepsItsRequiredNessWithinItsBranch() {
        final EventSchema schema342 = EventSchema.parse(generationResource("event-logging-v3.4.2.xsd"));
        final Child device = child(schema342, "EventSource", "Device");
        // Not required on its own (Door may be given instead), but where its branch is taken.
        assertThat(device.required()).isFalse();
        assertThat(device.requiredInBranch()).isTrue();
        assertThat(child(schema342, "EventSource", "Client").requiredInBranch()).isFalse();
        assertThat(child(schema342, "EventSource", "Door").requiredInBranch()).isTrue();
        // An element in no choice: the same as required.
        assertThat(child(schema342, "EventSource", "Generator").required()).isTrue();
        assertThat(child(schema342, "EventSource", "Generator").requiredInBranch()).isTrue();
        assertThat(child(schema342, "EventSource", "Generator").branch()).isNull();
    }

    @Test
    void testARequiredChoiceListsItsBranches() {
        final EventSchema schema342 = EventSchema.parse(generationResource("event-logging-v3.4.2.xsd"));
        final List<EventSchema.Branch> branches = schema342.requiredChoices()
                .get(child(schema342, "EventSource", "Device").choice());
        assertThat(branches).containsExactly(
                new EventSchema.Branch(List.of("Device", "Client", "Server"), List.of("Device")),
                new EventSchema.Branch(List.of("Door"), List.of("Door")));
        assertThat(EventSchema.oneOf(branches)).containsExactly(List.of("Device", "Client", "Server"), "Door");
        assertThat(EventSchema.names(branches)).containsExactly("Device", "Client", "Server", "Door");

        // A branch is taken with each member it requires; Client alone does not take Device's.
        assertThat(branches.getFirst().takenBy(Set.of("Device")::contains)).isTrue();
        assertThat(branches.getFirst().takenBy(Set.of("Client", "Server")::contains)).isFalse();
        assertThat(branches.getLast().takenBy(Set.of("Door")::contains)).isTrue();
        // One requiring nothing is taken by any member.
        final EventSchema.Branch optional = new EventSchema.Branch(List.of("Rack", "Position"), List.of());
        assertThat(optional.takenBy(Set.of("Position")::contains)).isTrue();
        assertThat(optional.takenBy(Set.of()::contains)).isFalse();
    }

    @Test
    void testWhatABegunBranchLacks() {
        final EventSchema schema342 = EventSchema.parse(generationResource("event-logging-v3.4.2.xsd"));
        final List<Child> allowed = schema342.children(schema342.resolve("EventSource").getLast().decl());
        assertThat(EventSchema.missingInBranch(allowed, Set.of("Client")::contains))
                .extracting(Child::name)
                .containsExactly("Device");
        assertThat(EventSchema.missingInBranch(allowed, Set.of("Device", "Client")::contains)).isEmpty();
        // No branch begun: nothing said here (the required choice says it).
        assertThat(EventSchema.missingInBranch(allowed, Set.of("System")::contains)).isEmpty();
        assertThat(EventSchema.missingInBranch(allowed, Set.of("Door")::contains)).isEmpty();
    }

    @Test
    void testLocationsRackAndPositionAreOneBranchIn410() {
        final Child desk = child("EventSource/Device/Location", "Desk");
        final Child rack = child("EventSource/Device/Location", "Rack");
        final Child position = child("EventSource/Device/Location", "Position");
        assertThat(rack.sameBranch(position)).isTrue();
        assertThat(rack.excludes(position)).isFalse();
        assertThat(rack.excludes(desk)).isTrue();
        // The choice sits in an optional sequence, so it is not required, and neither member is within its branch.
        assertThat(SCHEMA.requiredChoices()).doesNotContainKey(rack.choice());
        assertThat(rack.requiredInBranch()).isFalse();
    }

    @Test
    void testAOneMemberBranchesChoiceIsUnchanged() {
        // EventDetail's actions: a branch each, each member excluding every other.
        final Child view = child("EventDetail", "View");
        final Child send = child("EventDetail", "Send");
        assertThat(view.branch()).isNotEqualTo(send.branch());
        assertThat(view.excludes(send)).isTrue();
        assertThat(SCHEMA.requiredChoices().get(view.choice()))
                .allSatisfy(branch -> assertThat(branch.members()).hasSize(1));
        // The members of a repeating choice (View's objects) are mixed: none excludes another.
        assertThat(child("EventDetail/View", "Object").excludes(child("EventDetail/View", "Folder"))).isFalse();
    }

    private static Child child(final String parent, final String name) {
        return child(SCHEMA, parent, name);
    }

    private static Child child(final EventSchema schema, final String parent, final String name) {
        return schema.children(schema.resolve(parent).getLast().decl()).stream()
                .filter(child -> name.equals(child.name()))
                .findFirst()
                .orElseThrow();
    }

    private static String resource352() {
        return generationResource("event-logging-v3.5.2.xsd");
    }

    private static String generationResource(final String name) {
        try (InputStream in = TestEventSchema.class.getResourceAsStream(
                "/stroom/ai/impl/tools/generation/" + name)) {
            return new String(Objects.requireNonNull(in).readAllBytes(), StandardCharsets.UTF_8);
        } catch (final IOException e) {
            throw new UncheckedIOException(e);
        }
    }

    // What the schema gives for every path below Event, four levels down: names, order, leaves, types, values,
    // patterns, descriptions, repeats, and the paths and values indexed.
    private static Map<String, Object> everything(final EventSchema schema) {
        final Map<String, Object> out = new LinkedHashMap<>();
        final Deque<String> queue = new ArrayDeque<>(List.of(""));
        while (!queue.isEmpty()) {
            final String path = queue.removeFirst();
            final List<Child> chain = schema.resolve(path);
            final Element decl = chain.isEmpty()
                    ? schema.event()
                    : chain.getLast().decl();
            final List<String> children = schema.children(decl).stream()
                    .map(child -> child.name() + "/" + child.index() + "/" + child.required() + "/"
                                  + child.repeatable() + "/" + (child.choice() != null))
                    .toList();
            out.put(path, List.of(children, schema.isLeaf(decl), String.valueOf(schema.baseType(decl)),
                    String.valueOf(schema.enumeration(decl)), schema.patterns(decl), chain.isEmpty()
                            ? ""
                            : schema.describe(chain), schema.canRepeat(path)));
            if (path.split("/").length < 4) {
                schema.children(decl).forEach(child -> queue.add(path.isEmpty()
                        ? child.name()
                        : path + "/" + child.name()));
            }
        }
        out.put("paths named User", schema.pathsNamed("User"));
        out.put("paths with Logon", schema.pathsWithValue("Logon"));
        out.put("required choices", schema.requiredChoices().size());
        return out;
    }
}

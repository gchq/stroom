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

package stroom.ai.impl.tools.timeline;

import stroom.ai.impl.tools.ModelSideCalls;
import stroom.ai.impl.tools.instructions.CharacterisePolicy;
import stroom.ai.impl.tools.timeline.ActivityCharacterisation.Characterised;
import stroom.ai.impl.tools.timeline.ActivityCharacterisation.Settings;
import stroom.ai.impl.tools.timeline.CharacteriseView.SourceRules;
import stroom.ai.impl.tools.timeline.EventXmlClassifier.Classified;
import stroom.ai.impl.tools.timeline.EventXmlClassifier.Route;
import stroom.ai.impl.tools.timeline.TimelineSessions.Event;
import stroom.ai.impl.tools.timeline.TimelineSessions.Options;
import stroom.ai.impl.tools.timeline.TimelineSessions.Role;
import stroom.ai.impl.tools.timeline.TimelineSessions.Session;
import stroom.ai.impl.tools.timeline.TimelineSessions.Timeline;
import stroom.util.json.JsonUtil;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.time.Instant;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.CopyOnWriteArrayList;

import static org.assertj.core.api.Assertions.assertThat;

/// What characterising sees of a timeline ([CharacteriseView]): each source's `## Characterise` lines applied to the
/// values the characterisation reads (fields used and ignored, values transformed, a type's roles) and to the text
/// signatures, never to the timeline's own events; with no lines, the timeline itself, characterised exactly as
/// before.
class TestCharacteriseView {

    private static final String SECRET_TITLE = "Project Falcon acquisition - Google Chrome";
    private static final String URL = "https://mail.example.com/inbox?session=Zx81Yy92Ww03Vv14&user=jo";

    private final List<Event> events = new ArrayList<>();
    private final List<ModelSideCalls.Question> asked = new CopyOnWriteArrayList<>();
    private Timeline timeline;
    private Map<String, Event> byId;

    @BeforeEach
    void setUp() {
        focus("09:00", "WINWORD.EXE", "Q3 Proposal.docx - Word");
        action("web", 1, "09:05", "chrome.exe", URL, null);
        action("msg", 2, "09:10", "Teams.exe", null, "RESET token Ab12Cd34Ef56Gh78Ij90Kl12 now");
        action("msg2", 2, "09:15", "Teams.exe", null, "RESET token Zz98Yy87Xx76Ww65Vv54Uu43 now");
        focus("09:20", "chrome.exe", SECRET_TITLE);
        idle("09:40");
        timeline = TimelineSessions.build(events, new Options(30 * 60_000L, at("18:00"), at("18:00"),
                ZoneOffset.UTC, List.of("Endpoint", "Proxy", "Messages"), Set.of()));
        byId = new LinkedHashMap<>();
        events.forEach(event -> byId.put(event.id(), event));
    }

    @Test
    void noLinesIsTheTimelineItselfCharacterisedExactlyAsWithoutAView() {
        final CharacteriseView view = CharacteriseView.of(rules(CharacterisePolicy.NONE, CharacterisePolicy.NONE,
                CharacterisePolicy.NONE), Map.of(), Map.of());

        assertThat(view).isSameAs(CharacteriseView.NONE);
        assertThat(view.timeline(timeline, byId)).isSameAs(timeline);
        assertThat(view.events(byId)).isSameAs(byId);
        assertThat(view.notes()).isEmpty();
        final Characterised without = characterise(timeline, byId);
        final List<ModelSideCalls.Question> askedWithout = List.copyOf(asked);
        asked.clear();
        final Characterised with = characterise(view.timeline(timeline, byId), view.events(byId))
                .withNotesFirst(view.notes());
        assertThat(with).isEqualTo(without);
        assertThat(asked).isEqualTo(askedWithout);
        // Lines left out only: said, but the timeline still seen as it is.
        final CharacteriseView unread = CharacteriseView.of(rules(CharacterisePolicy.NONE, CharacterisePolicy.NONE,
                CharacterisePolicy.parse("- keep: Body", "the skill 'Leaver review'")), Map.of(), Map.of());
        assertThat(unread.timeline(timeline, byId)).isSameAs(timeline);
        assertThat(unread.notes()).containsExactly("Characterise line '- keep: Body' names no key the tools know "
                                                   + "(use, ignore, transform <field>, by event type <type>), so "
                                                   + "it was left out.");
    }

    @Test
    void aTransformedTextIsWhatTheModelSeesAndItsSignatureCollapsesTokenisedValues() {
        final CharacteriseView view = CharacteriseView.of(rules(CharacterisePolicy.NONE, CharacterisePolicy.NONE,
                CharacterisePolicy.parse("- transform Body: mask tokens 16", "the AGENTS doc in /Chat")), Map.of(),
                Map.of());

        characterise(view.timeline(timeline, byId), view.events(byId));

        final String sent = sentItems();
        assertThat(sent).contains("RESET token <token> now").doesNotContain("Ab12Cd34", "Zz98Yy87");
        // The two messages differ only in their tokens: one question, for both.
        assertThat(sent).containsOnlyOnce("RESET token <token> now").contains("\"count\":2");
        // The timeline's own events are untouched.
        assertThat(byId.get("msg").text()).isEqualTo("RESET token Ab12Cd34Ef56Gh78Ij90Kl12 now");
        assertThat(view.notes()).containsExactly("Characterising shaped by the AGENTS doc in /Chat: transform Body: "
                                                 + "mask tokens 16 (Messages).");
    }

    @Test
    void withoutTheTransformEachTokenisedMessageIsAQuestionOfItsOwn() {
        characterise(timeline, byId);

        assertThat(sentItems()).contains("Ab12Cd34Ef56Gh78Ij90Kl12", "Zz98Yy87Xx76Ww65Vv54Uu43")
                .doesNotContain("\"count\":2");
    }

    @Test
    void anIgnoredFieldIsNeverGivenAndUseGivesOnlyItsFields() {
        final CharacteriseView view = CharacteriseView.of(rules(CharacterisePolicy.parse("- ignore: WindowTitle",
                        "the skill 'Leaver review'"), CharacterisePolicy.NONE,
                CharacterisePolicy.parse("- use: App", "the skill 'Leaver review'")), Map.of(), Map.of());

        final Timeline seen = view.timeline(timeline, byId);
        assertThat(seen.sessions()).allSatisfy(session -> assertThat(session.titles()).isEmpty());
        assertThat(seen.sessions()).extracting(Session::process).contains("WINWORD.EXE", "chrome.exe");
        assertThat(view.event(byId.get("msg"))).satisfies(event -> {
            assertThat(event.text()).isNull();
            assertThat(event.process()).isEqualTo("Teams.exe");
        });
        characterise(seen, view.events(byId));
        assertThat(asked).noneSatisfy(question -> assertThat(question.user()).contains("Falcon"));
        assertThat(asked).noneSatisfy(question -> assertThat(question.user()).contains("RESET"));
        // The timeline itself keeps them.
        assertThat(timeline.sessions()).anySatisfy(session -> assertThat(session.titles()).contains(SECRET_TITLE));
    }

    @Test
    void queryNamesOnlyKeepsAUrlsParameterNames() {
        final CharacteriseView view = CharacteriseView.of(rules(CharacterisePolicy.NONE,
                CharacterisePolicy.parse("- transform url: query names only", "the AGENTS doc in /Proxy"),
                CharacterisePolicy.NONE), Map.of(), Map.of());

        assertThat(view.event(byId.get("web")).object()).isEqualTo("https://mail.example.com/inbox?session&user");
        assertThat(byId.get("web").object()).isEqualTo(URL);
        // Another source's events are as they are.
        assertThat(view.event(byId.get("msg"))).isSameAs(byId.get("msg"));
    }

    @Test
    void aByEventTypeLineGivesATypesRoleItsFieldsValue() {
        final Map<String, Classified> classified = Map.of("web", new Classified(null, null, "Search", Role.ACTION,
                "search", null, null, null, Map.of(), Route.TYPE_FIELD));
        final Map<String, Map<String, String>> extras = Map.of("web", Map.of("query", "budget forecast"),
                "msg", Map.of("Subject", "Quarterly budget"));
        final CharacteriseView view = CharacteriseView.of(rules(CharacterisePolicy.NONE,
                CharacterisePolicy.parse("- by event type search: object query", "the AGENTS doc in /Proxy"),
                CharacterisePolicy.parse("- by event type message: text Subject", "the skill 'Leaver review'")),
                classified, extras);

        // By the type's TypeId, and by the kind its role gives.
        assertThat(view.event(byId.get("web")).object()).isEqualTo("budget forecast");
        assertThat(view.event(byId.get("msg")).text()).isEqualTo("Quarterly budget");
        // An event of the type without the field gives nothing for the role.
        assertThat(view.event(byId.get("msg2")).text()).isNull();
        characterise(view.timeline(timeline, byId), view.events(byId));
        assertThat(sentItems()).contains("Quarterly budget").doesNotContain("RESET");
    }

    @Test
    void aFieldNoSourceHasOrReadsIsSaid() {
        final CharacterisePolicy skill = CharacterisePolicy.parse("""
                - use: Body, Bodyy, Recipient
                - transform Recipient: lowercase
                """, "the skill 'Leaver review'");
        final List<SourceRules> rules = List.of(
                new SourceRules("Endpoint", Map.of(CharacterisePolicy.APPLICATION, "Process"),
                        Set.of("Process", "WindowTitle"), skill),
                new SourceRules("Proxy", Map.of(CharacterisePolicy.OBJECT, "url"), Set.of("url"), skill),
                new SourceRules("Messages", Map.of(CharacterisePolicy.TEXT, "Body"), Set.of("Body", "Recipient"),
                        skill));

        final CharacteriseView view = CharacteriseView.of(rules, Map.of(), Map.of());

        assertThat(view.notes()).containsExactly(
                "Characterising shaped by the skill 'Leaver review': use Body, Bodyy, Recipient; transform "
                + "Recipient: lowercase.",
                "Bodyy (the skill 'Leaver review'): no source it applies to has such a field, so the line passes "
                + "over it.",
                "Recipient (the skill 'Leaver review'): characterising reads no such field of Endpoint, Proxy, "
                + "Messages (it is no source's application, title, object, text, element, Action or event type "
                + "field), so the line does nothing; a by event type line gives it a role.");
    }

    @Test
    void aTransformALabelReadsIsNeverSaidToDoNothing() {
        final CharacterisePolicy agents = CharacterisePolicy.parse("""
                - transform event.action: replace /^ScreenLock$/ with Lock screen
                - transform EventDetail/Authenticate/Action: replace /^ScreenLock$/ with Lock screen
                - transform EventDetail/*/Action: lowercase
                - transform event.dataset: lowercase
                """, "the AGENTS doc in /Insider");
        final List<SourceRules> rules = List.of(new SourceRules("Endpoint", Map.of(CharacterisePolicy.APPLICATION,
                "process.name"), Set.of("process.name", "event.action", "event.dataset"), agents,
                Set.of("event.action")));

        final CharacteriseView view = CharacteriseView.of(rules, Map.of(), Map.of());

        // The index's Action field and the Events XML's Action paths are read for labels; another field isn't.
        assertThat(view.notes()).hasSize(2);
        assertThat(view.notes().getLast()).startsWith("event.dataset (the AGENTS doc in /Insider): characterising "
                                                      + "reads no such field");
    }

    // ------------------------------------------------------------------------------------------------

    private static List<SourceRules> rules(final CharacterisePolicy endpoint,
                                           final CharacterisePolicy proxy,
                                           final CharacterisePolicy messages) {
        return List.of(
                new SourceRules("Endpoint", Map.of(CharacterisePolicy.APPLICATION, "Process",
                        CharacterisePolicy.TITLE, "WindowTitle"), Set.of(), endpoint),
                new SourceRules("Proxy", Map.of(CharacterisePolicy.APPLICATION, "app",
                        CharacterisePolicy.OBJECT, "url"), Set.of(), proxy),
                new SourceRules("Messages", Map.of(CharacterisePolicy.APPLICATION, "App",
                        CharacterisePolicy.TEXT, "Body"), Set.of(), messages));
    }

    private Characterised characterise(final Timeline seen, final Map<String, Event> seenEvents) {
        return ActivityCharacterisation.characterise(seen, seenEvents, List.of("Endpoint", "Proxy", "Messages"),
                new Settings(500, 50, 1_000, false, 1, ZoneOffset.UTC, List.of(), Map.of(), null),
                model());
    }

    // The items sent to the model, every batch's.
    private String sentItems() {
        final StringBuilder sb = new StringBuilder();
        asked.stream()
                .filter(question -> question.user().contains("Items:\n"))
                .forEach(question -> sb.append(question.user().substring(question.user().indexOf("Items:\n"))));
        return sb.toString();
    }

    private ModelSideCalls model() {
        return new ModelSideCalls() {
            @Override
            public boolean available() {
                return true;
            }

            @Override
            public String via() {
                return "a stub";
            }

            @Override
            public Answer ask(final Question question) {
                asked.add(question);
                if (!question.user().contains("Items:\n")) {
                    return new Answer("{}", 1, 1);
                }
                final String items = question.user().substring(question.user().indexOf("Items:\n") + 7);
                final List<List<String>> answers = new ArrayList<>();
                for (final Object item : JsonUtil.readValue(items, List.class)) {
                    answers.add(List.of(String.valueOf(((Map<?, ?>) item).get("item")), "unclear", "low",
                            "can't tell"));
                }
                return new Answer(JsonUtil.writeValueAsString(Map.of("answers", answers), false), 1, 1);
            }
        };
    }

    private void focus(final String time, final String process, final String title) {
        events.add(new Event(at(time), 0, "f" + events.size(), Role.FOCUS, null, "ws-01", process, title, null,
                null, null, null, null));
    }

    private void idle(final String time) {
        events.add(new Event(at(time), 0, "i" + events.size(), Role.IDLE_START, null, "ws-01", null, null, null,
                null, null, null, null));
    }

    private void action(final String id, final int source, final String time, final String process,
                        final String object, final String text) {
        events.add(new Event(at(time), source, id, Role.ACTION, "message", "ws-01", process, null, null, object,
                text, null, null));
    }

    private static long at(final String time) {
        return Instant.parse("2026-11-10T" + time + ":00Z").toEpochMilli();
    }
}

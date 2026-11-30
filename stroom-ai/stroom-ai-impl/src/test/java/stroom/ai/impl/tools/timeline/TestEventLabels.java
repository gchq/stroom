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

import stroom.ai.impl.tools.instructions.CharacterisePolicy;
import stroom.ai.impl.tools.timeline.EventXmlClassifier.Classified;
import stroom.ai.impl.tools.timeline.EventXmlClassifier.Route;
import stroom.ai.impl.tools.timeline.TimelineSessions.Event;
import stroom.ai.impl.tools.timeline.TimelineSessions.Role;
import stroom.ai.impl.tools.timeline.TimelineSessions.Timeline;
import stroom.ai.impl.tools.timeline.TimelineSpans.Built;
import stroom.ai.impl.tools.timeline.TimelineSpans.Kind;
import stroom.ai.impl.tools.timeline.TimelineSpans.Span;

import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;

/// Events labelled in the imperative and spans by their events, in code (decided by the user 2026-11-28).
class TestEventLabels {

    private final Map<String, Event> events = new LinkedHashMap<>();
    private final Map<String, Classified> classified = new LinkedHashMap<>();
    private final Map<String, Map<String, String>> extras = new LinkedHashMap<>();

    @Test
    void anEventsActionIsItsElementElseItsActionLedByACapital() {
        final Event view = event("e1", "view", null, "Q3 board report", "https://intranet/board/q3", null);
        classify(view, "View", null, null);
        final Event execute = event("e2", "process execute", "OUTLOOK.EXE", null, null, null);
        classify(execute, "Process", "Execute", null);

        final EventLabels labels = labels(List.of());

        assertThat(labels.label(view)).isEqualTo("View Q3 board report");
        // The Action where it has one; what it acted on its application where it has no title, object or text.
        assertThat(labels.label(execute)).isEqualTo("Execute OUTLOOK.EXE");
    }

    @Test
    void anEventWithNoSchemaActionIsLedByItsKindElseItsTypeElseItsRole() {
        // The kind as the timeline knows it, its first letter a capital, the rest as it is.
        final Event copy = event("e1", "clipboard copy", "notepad.exe", null, "notes.txt", null);
        assertThat(labels(List.of()).label(copy)).isEqualTo("Clipboard copy notes.txt");
        // A source's own type where it has no kind.
        final Event typed = event("e2", null, null, "Forecast FY27.xlsx", null, null);
        classify(typed, null, null, "Focus-Window");
        assertThat(labels(List.of()).label(typed)).isEqualTo("Focus-Window Forecast FY27.xlsx");
        // Nothing but its role.
        final Event bare = new Event(0L, 0, "e3", Role.FOCUS, null, "ws-01", null, "Inbox", null, null, null, null,
                null);
        assertThat(labels(List.of()).label(bare)).isEqualTo("Focus Inbox");
    }

    @Test
    void theModelsKindLeadsAheadOfTheEventsActionButNotABySchemaKind() {
        // A kind the model gave an event code (a verb phrase) over the raw word an Events Action or element gives.
        final Event fetched = event("e1", "download file", null, null, "invoices.corp.example", null);
        classified.put("e1", new Classified("Network", "Get", "NET-7", Role.ACTION, "download file", null,
                "invoices.corp.example", "ws-01", Map.of(), Route.EVENT_CODE));
        // A kind the schema's element and Action give is no model's: the Action leads as before.
        final Event locked = event("e2", "authenticate screenlock", null, null, null, null);
        classify(locked, "Authenticate", "ScreenLock", null);
        // A kind of an event code the model classified, the code its only other word.
        final Event coded = event("e3", "copy to usb", null, null, "payroll.xlsx", null);
        classified.put("e3", new Classified(null, null, "4663", Role.ACTION, "copy to usb", null, "payroll.xlsx",
                "ws-01", Map.of(), Route.EVENT_CODE));
        // A blank kind leaves the Events Action to lead.
        final Event blank = event("e4", " ", null, null, "invoices.corp.example", null);
        classified.put("e4", new Classified("Network", "Get", null, Role.ACTION, " ", null,
                "invoices.corp.example", "ws-01", Map.of(), Route.EVENT_CODE));

        final EventLabels labels = labels(List.of());

        assertThat(labels.label(fetched)).isEqualTo("Download file invoices.corp.example");
        assertThat(labels.label(locked)).isEqualTo("ScreenLock");
        assertThat(labels.label(coded)).isEqualTo("Copy to usb payroll.xlsx");
        assertThat(labels.label(blank)).isEqualTo("Get invoices.corp.example");
    }

    @Test
    void aByEventTypeLinesActionFieldLeadsOverTheModelsKind() {
        final CharacterisePolicy policy = CharacterisePolicy.parse("""
                - by event type NET-7: action http.method
                """, "the skill 'Leaver review'");
        final Event fetched = event("e1", "download file", null, null, "invoices.corp.example", null);
        classified.put("e1", new Classified("Network", "Get", "NET-7", Role.ACTION, "download file", null,
                "invoices.corp.example", "ws-01", Map.of(), Route.EVENT_CODE));
        extras.put("e1", Map.of("http.method", "CONNECT"));

        // The skill author's field, as the data holds it.
        assertThat(labels(List.of(policy)).label(fetched)).isEqualTo("CONNECT invoices.corp.example");
    }

    @Test
    void aByEventTypeLinesActionFieldLeadsAndItsRolesNameTheThingTransformed() {
        final CharacterisePolicy policy = CharacterisePolicy.parse("""
                - by event type Mail-Out: action mail.verb, object mail.to
                - transform mail.to: lowercase
                """, "the skill 'Leaver review'");
        assertThat(policy.rolesOf("Mail-Out")).containsEntry(CharacterisePolicy.ACTION, "mail.verb");
        assertThat(policy.typeFields()).contains("mail.verb");
        final Event sent = event("e1", "message", "OUTLOOK.EXE", null, "Outbox", null);
        classify(sent, "Unknown", null, "Mail-Out");
        extras.put("e1", Map.of("mail.verb", "send", "mail.to", "J.Smith@External.com"));
        final Event other = event("e2", "message", "OUTLOOK.EXE", null, "Outbox", null);
        classify(other, "Unknown", null, "Mail-In");
        extras.put("e2", Map.of("mail.verb", "send", "mail.to", "J.Smith@External.com"));

        final EventLabels labels = labels(List.of(policy));

        // The line's action field over the schema's element; its object field over the source's, with the field's
        // transform, as the model is given it.
        assertThat(labels.label(sent)).isEqualTo("Send j.smith@external.com");
        // Another type's event is as without the line.
        assertThat(labels.label(other)).isEqualTo("Unknown Outbox");
        // Without the field's value, the event's own.
        extras.put("e1", Map.of());
        assertThat(labels.label(sent)).isEqualTo("Unknown Outbox");
    }

    @Test
    void whatAnEventActedOnIsItsTitleElseItsObjectCutFromTheMiddleWhenLong() {
        final String url = "https://sharepoint.example.com/sites/finance/" + "x".repeat(120) + "/budget-final.xlsx";
        final Event titled = event("e1", "view", null, "Budget", url, null);
        final Event untitled = event("e2", "view", null, null, url, null);
        final Event spoken = event("e3", "message", null, null, null, "can you   send me\nthe Q3 figures");

        final EventLabels labels = labels(List.of());

        assertThat(labels.label(titled)).isEqualTo("View Budget");
        final String thing = labels.thing(untitled);
        assertThat(thing).hasSize(EventLabels.THING_CHARS).startsWith("https://sharepoint.example.com")
                .endsWith("/budget-final.xlsx").contains("…");
        assertThat(labels.label(untitled)).isEqualTo("View " + thing);
        // A text on one line, where there is no title or object.
        assertThat(labels.label(spoken)).isEqualTo("Message can you send me the Q3 figures");
        assertThat(labels.label(null)).isEmpty();
    }

    @Test
    void aSpansLabelIsItsMainEventsWithItsCountAndAMixedOnesMainActions() {
        final List<Event> views = new ArrayList<>();
        for (int i = 0; i < 12; i++) {
            final Event event = event("v" + i, "view", "chrome.exe", "Q3 board report", null, null);
            classify(event, "View", null, null);
            views.add(event);
        }
        final List<Event> mixed = new ArrayList<>();
        for (int i = 0; i < 5; i++) {
            final Event event = event("m" + i, "view", "chrome.exe", i == 4
                    ? "Finance portal home"
                    : "Finance portal", null, null);
            classify(event, i < 3
                    ? "View"
                    : "Download", null, null);
            mixed.add(event);
        }

        final EventLabels labels = labels(List.of());

        assertThat(labels.span(views)).isEqualTo("View Q3 board report (12 events)");
        assertThat(labels.span(mixed)).isEqualTo("View/Download Finance portal (5 events)");
        assertThat(labels.span(views.subList(0, 1))).isEqualTo("View Q3 board report (1 event)");
        assertThat(labels.span(List.of())).isNull();
        // Where none of its events names a thing, what the span is labelled by in code.
        final Event tunnel = event("t1", "network", null, null, null, null);
        assertThat(labels.span(List.of(tunnel), "vpn.example.com")).isEqualTo("Network vpn.example.com (1 event)");
        assertThat(labels.span(views, "chrome.exe")).isEqualTo("View Q3 board report (12 events)");
        assertThat(labels.span(List.of(tunnel), "network")).isEqualTo("Network (1 event)");
        // More actions than are led with: the commonest, then '/…'.
        final Event sent = event("s1", "send", null, "Finance portal", null, null);
        final List<Event> three = new ArrayList<>(mixed);
        three.add(sent);
        assertThat(labels.span(three)).isEqualTo("View/Download/… Finance portal (6 events)");
        // A long thing cut to fit, the count kept.
        final Event longOne = event("l1", "view", null, "y".repeat(200), null, null);
        assertThat(labels.span(List.of(longOne))).hasSizeLessThanOrEqualTo(TimelineSpans.MAX_LABEL_CHARS)
                .startsWith("View y").endsWith("y (1 event)");
    }

    @Test
    void aSpansLeadActionIsItsCommonestIgnoringCaseATieGoingToTheFirstSeen() {
        // Decided by the user 2026-11-29: the chart's "By action" colours, the word the span's label leads with.
        final Event download = event("d1", "download", "chrome.exe", "Finance portal", null, null);
        final Event view = event("v1", "view", "chrome.exe", "Finance portal", null, null);
        final Event viewAgain = event("v2", "VIEW", "chrome.exe", "Finance portal", null, null);
        final Event downloadAgain = event("d2", "download", "chrome.exe", "Finance portal", null, null);
        final Event focus = new Event(0L, 0, "f1", Role.FOCUS, null, "ws-01", null, "Q3 Proposal.docx - Word", null,
                null, null, null, null);
        events.put("f1", focus);
        final EventLabels labels = labels(List.of());

        // Two of each: the action seen first; "View" and "VIEW" one, the first spelling kept.
        assertThat(labels.leadAction(List.of(download, view, viewAgain, downloadAgain))).isEqualTo("Download");
        assertThat(labels.leadAction(List.of(view, download, viewAgain))).isEqualTo("View");
        assertThat(labels.leadAction(List.of(viewAgain, view, download))).isEqualTo("VIEW");
        // As the span's label leads with it.
        assertThat(labels.span(List.of(view, download, viewAgain))).startsWith("View/Download ");
        // A focus counts only where nothing else was done.
        assertThat(labels.leadAction(List.of(focus, focus, download))).isEqualTo("Download");
        assertThat(labels.leadAction(List.of(focus))).isEqualTo("Focus");
        assertThat(labels.leadAction(List.of())).isNull();
        assertThat(labels.leadAction(null)).isNull();
    }

    @Test
    void someEventsActionCountsAreTheirsTheMostFirstCountedAsTheLeadActionIs() {
        // Decided by the user 2026-11-30: what the naming call offers a named theme or task to pick its action from.
        final Event view = event("v1", "view", "chrome.exe", "Finance portal", null, null);
        final Event viewAgain = event("v2", "VIEW", "chrome.exe", "Finance portal", null, null);
        final Event download = event("d1", "download", "chrome.exe", "Finance portal", null, null);
        final Event focus = new Event(0L, 0, "f1", Role.FOCUS, null, "ws-01", null, "Q3 Proposal.docx - Word", null,
                null, null, null, null);
        events.put("f1", focus);
        final EventLabels labels = labels(List.of());

        assertThat(labels.actionCounts(List.of(download, view, focus, viewAgain)))
                .containsExactly(Map.entry("View", 2), Map.entry("Download", 1));
        assertThat(labels.actionCounts(List.of(download, view)).keySet().iterator().next())
                .isEqualTo(labels.leadAction(List.of(download, view)));
        assertThat(labels.actionCounts(List.of(focus))).containsExactly(Map.entry("Focus", 1));
        assertThat(labels.actionCounts(List.of())).isEmpty();
        assertThat(labels.actionCounts(null)).isEmpty();
    }

    @Test
    void aSpanWithNothingToDescribeIsNamedForItsTier() {
        // The four tiers (decided by the user 2026-11-29: themes, tasks, activities and events): a span of the
        // finest level, an activity, with nothing to describe is labelled as one.
        final Event bare = bare("b1");
        final Event other = bare("b2");

        final EventLabels labels = labels(List.of());

        assertThat(labels.span(List.of(bare))).isEqualTo("Activity (1 event)");
        assertThat(labels.span(List.of(bare, other))).isEqualTo("Activity (2 events)");
        assertThat(labels.span(List.of(bare), " ")).isEqualTo("Activity (1 event)");
    }

    @Test
    void aThemeIsLabelledByWhatWasDoneAndWhatItsEventsShare() {
        // Chat 197 (2026-11-29): a theme code grouped was titled by its shared value alone ("ledger redesign").
        final Event view = event("t1", "view", "winword.exe", "Ledger redesign.docx - Word", null, null);
        final Event edit = event("t2", "edit", "winword.exe", "Ledger redesign.docx - Word", null, null);
        final Event again = event("t3", "view", "winword.exe", "Ledger redesign.docx - Word", null, null);
        final EventLabels labels = labels(List.of());

        assertThat(labels.theme(List.of(view, edit, again), "ledger redesign"))
                .isEqualTo("View/Edit ledger redesign (3 events)");
        // Nothing shared: as a span is labelled.
        assertThat(labels.theme(List.of(view), " ")).isEqualTo(labels.span(List.of(view)));
        assertThat(labels.theme(List.of(), "ledger redesign")).isNull();
        // A long shared value cut to fit.
        assertThat(labels.theme(List.of(view), "z".repeat(200)))
                .hasSizeLessThanOrEqualTo(TimelineSpans.MAX_LABEL_CHARS).startsWith("View z").endsWith("(1 event)");
    }

    @Test
    void aFocusLeadsASpanOnlyWhereItHasNothingElseDone() {
        final Event focus = new Event(0L, 0, "f1", Role.FOCUS, null, "ws-01", null, "Q3 Proposal.docx - Word", null,
                null, null, null, null);
        events.put("f1", focus);
        final Event copy = event("c1", "clipboard copy", "winword.exe", "Q3 Proposal.docx - Word", null, null);
        final EventLabels labels = labels(List.of());

        assertThat(labels.span(List.of(focus, copy))).isEqualTo("Clipboard copy Q3 Proposal.docx - Word (2 events)");
        assertThat(labels.span(List.of(focus))).isEqualTo("Focus Q3 Proposal.docx - Word (1 event)");
    }

    @Test
    void theSpansShownLabelsChangeButNotTheirLabelsLanesOrAPairsGivenText() {
        final Event view = event("v1", "view", "chrome.exe", "Q3 board report", null, null);
        classify(view, "View", null, null);
        final Event logon = event("p1", "authenticate logon", null, null, null, null);
        final Span period = new Span(1, Kind.ACTIVITY, 0L, 1L, "chrome.exe", "ws-01", "ws-01", "Proxy",
                List.of("v1"), "by: activity", "", false, Map.of("View", 1), "View ×1", "View", "View", "View");
        final Span given = new Span(2, Kind.PAIR, 0L, 1L, "logged on", "ws-01", "ws-01", "Proxy", List.of("p1"),
                "pair a to b (call)", "", true, Map.of(), "Logon", null, null, null);
        final Span unknown = new Span(3, Kind.KEY, 0L, 1L, "session 7", "ws-01", "ws-01", "Proxy",
                List.of("gone"), "key x", "", false, Map.of(), "", "Logon", null, null);
        assertThat(period.shownLabel()).isEqualTo("View · chrome.exe");
        final Built built = new Built(List.of(period, given, unknown), new Timeline(List.of(), List.of(), List.of(),
                List.of(), List.of(), List.of()), List.of(), List.of());

        final Built labelled = labels(List.of()).labelled(built, Map.of("v1", view, "p1", logon));

        assertThat(labelled.spans()).extracting(Span::shownLabel).containsExactly("View Q3 board report (1 event)",
                "logged on", "Logon · session 7");
        assertThat(labelled.spans()).extracting(Span::label).containsExactly("chrome.exe", "logged on",
                "session 7");
        assertThat(labelled.spans()).extracting(Span::lane).containsOnly("ws-01");
    }

    @Test
    void aTransformOnAByEventTypeLinesActionFieldChangesTheLabelsAction() {
        final CharacterisePolicy policy = CharacterisePolicy.parse("""
                - by event type NET-7: action http.method
                - transform http.method: replace /^CONNECT$/ with Visit
                """, "the skill 'Leaver review'");
        final Event fetched = event("e1", "download file", null, null, "invoices.corp.example", null);
        classified.put("e1", new Classified("Network", "Get", "NET-7", Role.ACTION, "download file", null,
                "invoices.corp.example", "ws-01", Map.of(), Route.EVENT_CODE));
        extras.put("e1", Map.of("http.method", "CONNECT"));
        final Event posted = event("e2", "download file", null, null, "invoices.corp.example", null);
        classified.put("e2", new Classified("Network", "Get", "NET-7", Role.ACTION, "download file", null,
                "invoices.corp.example", "ws-01", Map.of(), Route.EVENT_CODE));
        extras.put("e2", Map.of("http.method", "POST"));

        final EventLabels labels = labels(List.of(policy));

        assertThat(labels.label(fetched)).isEqualTo("Visit invoices.corp.example");
        // A value the regex doesn't match is as read.
        assertThat(labels.label(posted)).isEqualTo("POST invoices.corp.example");
    }

    @Test
    void aTransformOnTheSourcesFieldForARoleChangesTheLabelsThing() {
        final CharacterisePolicy policy = CharacterisePolicy.parse("""
                - transform window.title: replace / - Microsoft Word$/ with ""
                - transform url.original: query names only
                """, "the AGENTS doc in Insider");
        final Event titled = event("e1", "view", "winword.exe", "Q3 Proposal.docx - Microsoft Word", null, null);
        classify(titled, "View", null, null);
        final Event visited = event("e2", "view", null, null, "https://portal.example/report?id=42&user=dana",
                null);
        classify(visited, "View", null, null);
        final Event plain = event("e3", "view", null, "Q3 Proposal.docx - Microsoft Word", null, null);
        classify(plain, "View", null, null);
        final EventLabels labels = EventLabels.of(classified, extras, List.of(new EventLabels.SourceFields(policy,
                Map.of(CharacterisePolicy.TITLE, "window.title", CharacterisePolicy.OBJECT, "url.original"), null)));

        assertThat(labels.label(titled)).isEqualTo("View Q3 Proposal.docx");
        assertThat(labels.label(visited)).isEqualTo("View https://portal.example/report?id&user");
        // A source with no field for the role: the value as read.
        assertThat(labels(List.of(policy)).label(plain)).isEqualTo("View Q3 Proposal.docx - Microsoft Word");
        // The event itself, as the tables write it, is unchanged.
        assertThat(titled.title()).isEqualTo("Q3 Proposal.docx - Microsoft Word");
        assertThat(visited.object()).isEqualTo("https://portal.example/report?id=42&user=dana");
    }

    @Test
    void anIgnoredOrUnusedFieldStillLabelsTheEventWithItsTransform() {
        final CharacterisePolicy policy = CharacterisePolicy.parse("""
                - use: url.domain
                - ignore: http.method, window.title
                - by event type NET-7: action http.method
                - transform http.method: replace /^CONNECT$/ with Visit
                """, "the skill 'Leaver review'");
        final Event fetched = event("e1", "download file", null, "Invoices portal", null, null);
        classified.put("e1", new Classified("Network", "Get", "NET-7", Role.ACTION, "download file", null, null,
                "ws-01", Map.of(), Route.EVENT_CODE));
        extras.put("e1", Map.of("http.method", "CONNECT"));
        final EventLabels labels = EventLabels.of(classified, extras, List.of(new EventLabels.SourceFields(policy,
                Map.of(CharacterisePolicy.TITLE, "window.title"), null)));

        // Never given to the model, yet the label is whole.
        assertThat(policy.apply("http.method", "CONNECT")).isNull();
        assertThat(policy.apply("window.title", "Invoices portal")).isNull();
        assertThat(labels.label(fetched)).isEqualTo("Visit Invoices portal");
    }

    @Test
    void anActionReadFromTheEventsXmlIsTransformedByItsPathElseAnyElementsPath() {
        final CharacterisePolicy policy = CharacterisePolicy.parse("""
                - transform EventDetail/Authenticate/Action: replace /^ScreenLock$/ with Lock screen
                - transform EventDetail/*/Action: replace /^(Execute|ScreenLock)$/ with Run
                """, "the AGENTS doc in Insider");
        final Event locked = event("e1", "authenticate screenlock", null, null, null, null);
        classify(locked, "Authenticate", "ScreenLock", null);
        final Event executed = event("e2", "process execute", "OUTLOOK.EXE", null, null, null);
        classify(executed, "Process", "Execute", null);
        // Classified by its code's sampled XML: the Action is still the XML's.
        final Event sampled = event("e3", "authenticate screenlock", null, null, null, null);
        classified.put("e3", new Classified("Authenticate", "ScreenLock", "lock", Role.ACTION,
                "authenticate screenlock", null, null, "ws-01", Map.of(), Route.XML_CODE));
        // An element with no Action is no field's: as read.
        final Event viewed = event("e4", "view", null, "Q3 board report", null, null);
        classify(viewed, "View", null, null);

        final EventLabels labels = labels(List.of(policy));

        // The element's own path over any element's.
        assertThat(labels.label(locked)).isEqualTo("Lock screen");
        assertThat(labels.label(executed)).isEqualTo("Run OUTLOOK.EXE");
        assertThat(labels.label(sampled)).isEqualTo("Lock screen");
        assertThat(labels.label(viewed)).isEqualTo("View Q3 board report");
    }

    @Test
    void theIndexsElementActionAndEventTypeFieldsTransformTheActionTheyGive() {
        final CharacterisePolicy policy = CharacterisePolicy.parse("""
                - transform event.action: replace /^ScreenLock$/ with Lock screen
                - transform event.kind: replace /^Network$/ with Browse
                - transform event.code: replace /^4663$/ with Read object
                """, "the AGENTS doc in Insider");
        final TimelineClassification.Fields fields = new TimelineClassification.Fields("event.kind", "event.action",
                "event.code");
        final Event locked = event("e1", "authenticate screenlock", null, null, null, null);
        classified.put("e1", new Classified("Authenticate", "ScreenLock", null, Role.ACTION,
                "authenticate screenlock", null, null, "ws-01", Map.of(), Route.INDEX_FIELDS));
        extras.put("e1", Map.of("event.kind", "Authenticate", "event.action", "ScreenLock"));
        final Event browsed = event("e2", "network", null, null, "invoices.corp.example", null);
        classified.put("e2", new Classified("Network", null, null, Role.ACTION, "network", null,
                "invoices.corp.example", "ws-01", Map.of(), Route.INDEX_FIELDS));
        extras.put("e2", Map.of("event.kind", "Network"));
        // A code with no role but itself: its kind the code, as the event type field holds it.
        final Event coded = event("e3", "4663", null, null, "payroll.xlsx", null);
        classified.put("e3", new Classified(null, null, "4663", Role.ACTION, "4663", null, "payroll.xlsx", "ws-01",
                Map.of(), Route.TYPE_FIELD));
        extras.put("e3", Map.of("event.code", "4663"));
        // A kind decided elsewhere (not the field's value) is as given.
        final Event decided = event("e4", "file read", null, null, "payroll.xlsx", null);
        classified.put("e4", new Classified(null, null, "4663", Role.ACTION, "file read", null, "payroll.xlsx",
                "ws-01", Map.of(), Route.TYPE_FIELD));
        extras.put("e4", Map.of("event.code", "4663"));
        final EventLabels labels = EventLabels.of(classified, extras, List.of(new EventLabels.SourceFields(policy,
                Map.of(), fields)));

        assertThat(labels.label(locked)).isEqualTo("Lock screen");
        assertThat(labels.label(browsed)).isEqualTo("Browse invoices.corp.example");
        assertThat(labels.label(coded)).isEqualTo("Read object payroll.xlsx");
        assertThat(labels.label(decided)).isEqualTo("File read payroll.xlsx");
    }

    @Test
    void aTransformThatBlanksALabelsPartGivesWayToTheNext() {
        final CharacterisePolicy policy = CharacterisePolicy.parse("""
                - by event type NET-7: action http.method, title page.title
                - transform http.method: replace /^CONNECT$/ with ""
                - transform page.title: replace /^Untitled$/ with ""
                """, "the skill 'Leaver review'");
        final Event fetched = event("e1", "download file", null, "Invoices", "invoices.corp.example", null);
        classified.put("e1", new Classified("Network", "Get", "NET-7", Role.ACTION, "download file", null,
                "invoices.corp.example", "ws-01", Map.of(), Route.EVENT_CODE));
        extras.put("e1", Map.of("http.method", "CONNECT", "page.title", "Untitled"));

        // The model's kind where the line's action is blanked; the event's own title where the line's is.
        assertThat(labels(List.of(policy)).label(fetched)).isEqualTo("Download file Invoices");
    }

    @Test
    void aSpansLabelFollowsItsEventsTransformedLabelsButNotItsGroupingKey() {
        final CharacterisePolicy policy = CharacterisePolicy.parse("""
                - by event type NET-7: action http.method
                - transform http.method: replace /^CONNECT$/ with Visit
                """, "the skill 'Leaver review'");
        final Map<String, Event> byId = new LinkedHashMap<>();
        final List<String> ids = new ArrayList<>();
        for (int i = 0; i < 3; i++) {
            final String id = "n" + i;
            final Event event = event(id, "download file", null, null, "invoices.corp.example", null);
            classified.put(id, new Classified("Network", "Get", "NET-7", Role.ACTION, "download file", null,
                    "invoices.corp.example", "ws-01", Map.of(), Route.EVENT_CODE));
            extras.put(id, Map.of("http.method", "CONNECT"));
            byId.put(id, event);
            ids.add(id);
        }
        final Span span = new Span(1, Kind.ACTIVITY, 0L, 1L, "invoices.corp.example", "ws-01", "ws-01", "Proxy",
                ids, "by: destination", "", false, Map.of("download file", 3), "download file ×3", "download file",
                "download file", "download file");
        final Built built = new Built(List.of(span), new Timeline(List.of(), List.of(), List.of(), List.of(),
                List.of(), List.of()), List.of(), List.of());

        final EventLabels labels = labels(List.of(policy));
        final Built labelled = labels.labelled(built, byId);

        assertThat(labelled.spans()).extracting(Span::shownLabel)
                .containsExactly("Visit invoices.corp.example (3 events)");
        assertThat(labelled.spans()).extracting(Span::label).containsExactly("invoices.corp.example");
        // The action the chart colours by is the transformed one the label shows.
        assertThat(labels.leadAction(List.copyOf(byId.values()))).isEqualTo("Visit");
    }

    private EventLabels labels(final List<CharacterisePolicy> policies) {
        return EventLabels.of(classified, extras, policies.stream()
                .map(policy -> new EventLabels.SourceFields(policy, Map.of(), null))
                .toList());
    }

    private Event event(final String id,
                        final String kind,
                        final String process,
                        final String title,
                        final String object,
                        final String text) {
        final Event event = new Event(0L, 0, id, Role.ACTION, kind, "ws-01", process, title, null, object, text,
                null, null);
        events.put(id, event);
        return event;
    }

    // An event with no role, type, application, title or object: nothing to describe it by.
    private Event bare(final String id) {
        final Event event = new Event(0L, 0, id, null, null, "ws-01", null, null, null, null, null, null, null);
        events.put(id, event);
        return event;
    }

    private void classify(final Event event, final String element, final String action, final String typeId) {
        classified.put(event.id(), new Classified(element, action, typeId, Role.ACTION, event.kind(),
                event.process(), event.object(), event.host(), Map.of(), Route.XML));
    }
}

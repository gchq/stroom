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

package stroom.ai.impl.tools.sample;

import stroom.ai.impl.tools.JsonValues;
import stroom.ai.impl.tools.ToolRefusal;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.MethodSource;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.function.IntFunction;
import java.util.stream.Collectors;
import java.util.stream.IntStream;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class TestShapes {

    @Test
    void aKindFieldInsideAHeldJsonStringSignsTheRecordsByItsValue() {
        final Shapes shapes = new Shapes();
        shapes.useKindFields(List.of("event.logger_name"));
        final RecordSplitter.Chunk chunk = RecordSplitter.split(IntStream.range(0, 4)
                .mapToObj(i -> "{\"host\": \"h\", \"event\": \"{\\\"logger_name\\\": \\\"L" + (i % 2)
                               + "\\\"}\"}")
                .collect(Collectors.joining("\n")));

        assertThat(shapes.signature(chunk, 0)).isEqualTo("fields:event,host | event.logger_name=L0");
        assertThat(shapes.signature(chunk, 1)).isEqualTo("fields:event,host | event.logger_name=L1");
    }

    @Test
    void aKindFieldsQualifiedValueLongerThanSixtyCharactersStillSignsTheRecords() {
        // KindFields chooses a Java class path (a case management feed's loggers) as a kind field at up to 200
        // characters (KindFields#qualifiedName), but Shapes signs by a kind value only up to 60, so a logger of 61 or
        // more would be left out of the signature and its records signed by their masked message: two loggers writing
        // alike messages would become one shape.
        final String longer = "com.pega.pegarules.session.internal.async.agent.QueueProcessor";
        final String other = "com.pega.pegarules.integration.engine.internal.services.soap.SOAPService";
        assertThat(longer.length()).isGreaterThan(60);
        assertThat(KindFields.qualifiedName(longer)).isTrue();
        final Shapes shapes = new Shapes();
        shapes.useKindFields(List.of("event.logger_name"));
        final RecordSplitter.Chunk chunk = RecordSplitter.split(IntStream.range(0, 4)
                .mapToObj(i -> "{\"host\": \"h\", \"event\": \"{\\\"logger_name\\\": \\\"" + (i % 2 == 0
                        ? longer
                        : other) + "\\\", \\\"message\\\": \\\"Agent run finished: " + i + " items processed\\\"}\"}")
                .collect(Collectors.joining("\n")));

        assertThat(shapes.signature(chunk, 0)).contains("event.logger_name=" + longer);
        assertThat(shapes.signature(chunk, 1)).contains("event.logger_name=" + other);
    }

    @Test
    void eachShapeKeepsItsFirstRecordsThatMayListItemsThenAnyWhileAllKeepFewerThanTheMore() {
        // Two shapes (by action): a0 lists items in every record, a1 in its 3rd and 9th only; plain records never.
        final RecordSplitter.Chunk json = RecordSplitter.split(IntStream.range(0, 40)
                .mapToObj(i -> "{\"action\": \"a" + (i % 2) + "\", \"message\": \""
                               + (i % 2 == 0 || i == 5 || i == 17
                        ? "Case is Viewed: ViewedBy:u" + i + ", CaseID:T-" + i
                        : "Request " + i + " served, at 12:30:05") + "\"}")
                .collect(Collectors.joining("\n")));
        final Shapes shapes = new Shapes();
        shapes.useKindFields(List.of("action"));
        shapes.keepListing(2, 3, 2_000);
        for (int i = 0; i < 40; i++) {
            shapes.add(json, i, 1L);
        }

        // a0: its first 2, then 3 more (the most past the first together); a1: its 2, kept first whatever a0 kept.
        assertThat(shapes.listing("action=a0")).hasSize(5)
                .allSatisfy(text -> assertThat(text).contains("ViewedBy:"));
        assertThat(shapes.listing("action=a1")).hasSize(2)
                .anySatisfy(text -> assertThat(text).contains("ViewedBy:u17"));
        assertThat(shapes.listing("no such shape")).isEmpty();
    }

    @Test
    void recordsKeptAsListingItemsStayUnderTheMostLeavingRoomForShapesFirstSeenLate() {
        // 400 shapes read in turn, ten records each, every record listing items; then a rare shape's one record; then
        // 500 shapes of one record each.
        final List<String> lines = new ArrayList<>();
        for (int round = 0; round < 10; round++) {
            for (int shape = 0; shape < 400; shape++) {
                lines.add(listingRecord("c" + shape, round));
            }
        }
        lines.add(listingRecord("rare", 0));
        for (int shape = 0; shape < 500; shape++) {
            lines.add(listingRecord("late" + shape, 0));
        }
        final RecordSplitter.Chunk json = RecordSplitter.split(String.join("\n", lines));
        final Shapes shapes = new Shapes();
        shapes.useKindFields(List.of("action"));
        shapes.keepListing(5, 500, 2_000);
        for (int i = 0; i < lines.size(); i++) {
            shapes.add(json, i, 1L);
        }

        assertThat(shapes.listingKept()).isEqualTo(2_000);
        assertThat(shapes.shapes().keySet().stream().mapToInt(signature -> shapes.listing(signature).size()).sum())
                .isEqualTo(2_000);
        // Each common shape kept fewer than its five past three quarters of the most, none past its fifth.
        assertThat(shapes.listing("action=c0")).hasSize(4);
        assertThat(shapes.listing("action=c399")).hasSize(3);
        // The rare shape, and the late ones, kept their first while the quarter left for them lasted.
        assertThat(shapes.listing("action=rare")).singleElement()
                .satisfies(text -> assertThat(text).contains("ViewedBy:rare"));
        assertThat(shapes.listing("action=late0")).hasSize(1);
        assertThat(shapes.listing("action=late498")).hasSize(1);
        assertThat(shapes.listing("action=late499")).isEmpty();
    }

    @Test
    void noRecordIsKeptAsListingItemsUnlessAsked() {
        final Shapes shapes = new Shapes();
        shapes.useKindFields(List.of("action"));
        shapes.add(RecordSplitter.split("{\"action\": \"a\", \"message\": \"ViewedBy:u, CaseID:T\"}"), 0, 1L);

        assertThat(shapes.listing("action=a")).isEmpty();
    }

    @Test
    void aRecordPreparedBeforehandIsSignedAsItWouldBeWhenAdded() {
        final RecordSplitter.Chunk json = RecordSplitter.split(IntStream.range(0, 6)
                .mapToObj(i -> "{\"action\": \"a" + (i % 3) + "\", \"user\": \"u" + i + "\"}")
                .collect(Collectors.joining("\n")));
        final Shapes prepared = new Shapes();
        final Shapes direct = new Shapes();
        final Map<Integer, Shapes.Prepared> before = prepared.prepare(json, List.of(0, 1, 2, 3, 4, 5), null);
        for (int i = 0; i < 6; i++) {
            assertThat(before.get(i).signature()).isEqualTo(direct.signature(json, i));
            prepared.add(json, i, 1L, 0, 0, before.get(i));
            direct.add(json, i, 1L, 0, 0);
        }
        assertThat(prepared.shapes()).isEqualTo(direct.shapes());

        // A text template widens with the records before it: never signed beforehand.
        final RecordSplitter.Chunk text = RecordSplitter.split("Accepted password for alice from 10.0.0.1\n"
                                                               + "Accepted password for bob from 10.0.0.2\n");
        assertThat(new Shapes().prepare(text, List.of(0, 1), null).values())
                .allSatisfy(one -> assertThat(one.signature()).isNull());
    }

    @Test
    void aPartWhoseRecordsHoldNoneOfTheKindFieldsIsSignedByItsOwnNames() {
        // A feed of JSON arrays and delimited lines (each part signed within its own format): the JSON records' kind
        // field is no column of the delimited lines.
        final Shapes shapes = new Shapes();
        shapes.useKindFields(List.of("action"));
        final RecordSplitter.Chunk json = RecordSplitter.split("{\"action\": \"login\", \"user\": \"u1\"}\n"
                                                               + "{\"action\": \"logout\", \"user\": \"u2\"}\n");
        final RecordSplitter.Chunk delimited = RecordSplitter.split(IntStream.range(0, 12)
                .mapToObj(i -> "u" + i + ";AU" + (i % 3))
                .collect(Collectors.joining("\n", "User;Event\n", "\n")));

        assertThat(shapes.signature(json, 0)).endsWith("| action=login");
        assertThat(shapes.signature(delimited, 0)).isEqualTo("row:Event=AU0");
        assertThat(shapes.prepare(delimited, List.of(1), null).get(1).signature()).isEqualTo("row:Event=AU1");
    }

    private static final String SSH = """
            <38>1 2026-09-28T13:00:00.000Z bastion sshd 812 - - Accepted publickey for frank from 192.0.2.44 port \
            50122 ssh2
            <38>1 2026-09-28T13:02:10.000Z bastion sshd 815 - - Failed password for invalid user admin from \
            192.0.2.99 port 40022 ssh2
            <38>1 2026-09-28T13:04:55.000Z bastion sshd 820 - - Accepted password for grace from 192.0.2.45 port \
            50410 ssh2
            <38>1 2026-09-28T13:05:00.000Z bastion sshd 821 - - Accepted password for henry from 192.0.2.46 port \
            50411 ssh2""";

    private static Shapes shapesOf(final RecordSplitter.Chunk chunk, final List<String> known) {
        final Shapes shapes = new Shapes(known, 2);
        for (int i = 0; i < chunk.records().size(); i++) {
            shapes.add(chunk, i, 1);
        }
        return shapes;
    }

    private static Shapes shapesOf(final String text) {
        return shapesOf(RecordSplitter.split(text), List.of());
    }

    private static Map<String, Integer> counts(final Shapes shapes) {
        final Map<String, Integer> counts = new LinkedHashMap<>();
        shapes.shapes().forEach((signature, shape) -> counts.put(signature, (Integer) shape.get("count")));
        return counts;
    }

    private static String json(final Object... records) {
        return ToolJson.dumps(List.of(records));
    }

    @Test
    void aTemplateWidensAnotherWhereItHasAMergedWordForOneOfItsWords() {
        final String root = "text:CRON|session opened for user root by <n>";

        assertThat(Shapes.widens("text:CRON|session opened for user <*> by <n>", root)).isTrue();
        assertThat(Shapes.widens("text:CRON|session <*> for user <*> by <n>", root)).isTrue();
        // Not itself, not the other way round, not another word, nor another length.
        assertThat(Shapes.widens(root, root)).isFalse();
        assertThat(Shapes.widens(root, "text:CRON|session opened for user <*> by <n>")).isFalse();
        assertThat(Shapes.widens("text:CRON|session closed for user <*> by <n>", root)).isFalse();
        assertThat(Shapes.widens("text:CRON|session opened for user <*> by <n> now", root)).isFalse();
        assertThat(Shapes.widens(null, root)).isFalse();
    }

    @Test
    void syslogMessagesGroupByTemplateAcrossUsers() {
        final RecordSplitter.Chunk chunk = RecordSplitter.split(SSH);

        final Shapes shapes = shapesOf(chunk, List.of());

        assertThat(chunk.format()).isEqualTo("syslog rfc5424");
        final Map<String, Integer> templates = new LinkedHashMap<>();
        counts(shapes).forEach((signature, count) -> templates.put(signature.split("\\|", 2)[1], count));
        assertThat(templates).isEqualTo(Map.of("Accepted <*> for <*> from <ip> port <n> <n>", 3,
                "Failed password for invalid user admin from <ip> port <n> <n>", 1));
    }

    @Test
    void linesDifferingInABracketedLabelAreShapesOfTheirOwn() {
        // A mail gateway's [SEGTrap], [SEGDeliver] and [SEGQuarantine] lines, 89% of its records, must not be surveyed
        // as one shape, the label a wildcard.
        final String lines = String.join("\n",
                "Nov  9 00:02:23 svr01.example.com msw 2026-11-09 00:01:23.1 [1080890] [required] [SEGTrap] "
                + "id=\"q1\"; subject=\"Test\"; recipients=\"a@x.com\"",
                "Nov  9 00:02:24 svr01.example.com msw 2026-11-09 00:01:24.1 [1080891] [required] [SEGDeliver] "
                + "id=\"q2\"; subject=\"Test\"; recipients=\"a@x.com\"",
                "Nov  9 00:02:25 svr01.example.com msw 2026-11-09 00:01:25.1 [1080892] [required] [SEGTrap] "
                + "id=\"q3\"; subject=\"Other\"; recipients=\"b@x.com\"",
                "Nov  9 00:02:26 svr01.example.com msw 2026-11-09 00:01:26.1 [1080893] [required] [SEGQuarantine] "
                + "id=\"q4\"; subject=\"Test\"; recipients=\"a@x.com\"") + "\n";

        final Map<String, Integer> counts = counts(shapesOf(lines));

        assertThat(counts.keySet()).hasSize(3).noneMatch(signature -> signature.contains(Shapes.WILD + " id="));
        assertThat(counts.keySet()).anyMatch(signature -> signature.contains("[SEGTrap]"))
                .anyMatch(signature -> signature.contains("[SEGDeliver]"))
                .anyMatch(signature -> signature.contains("[SEGQuarantine]"));
    }

    // A trace line quoting its whole message after a short header, the kind of event in a chain of labels.
    private static String quotedTrace(final String labels, final String user, final int n) {
        return "Nov 20 08:00:2" + n + " ns01 vpnd: default SSLVPN Message 6039" + n + " 0 :  "
               + "\"vpn_csg.c:" + (5120 + n) + " [TECHSUPPORT]" + labels + "[Remote ip = 192.0.2." + (80 + n) + ":4024"
               + n + "][Username = " + user + "] [ICAUUID=0e533bbb-8a49-45f9-9502-fabbaa4a852" + n
               + "] Message = Session event {session-id=948" + n + ",vserver=203.0.113.10}\"";
    }

    private static Map<String, Integer> templates(final String lines) {
        final Map<String, Integer> templates = new LinkedHashMap<>();
        counts(shapesOf(lines + "\n")).forEach((signature, count) -> templates.put(signature.split("\\|", 2)[1],
                count));
        return templates;
    }

    private static String appLines(final String... messages) {
        return IntStream.range(0, messages.length)
                .mapToObj(i -> "Nov  9 00:02:2" + i + " host01 app: " + messages[i])
                .collect(Collectors.joining("\n"));
    }

    @Test
    void quotedBodiesStartingWithDifferentChainsOfLabelsAreShapesOfTheirOwn() {
        final String lines = String.join("\n",
                quotedTrace("[SSO]", "dee.ronan", 1),
                quotedTrace("[LOGIN]", "jun.sato", 2),
                quotedTrace("[LAUNCH]", "gus.pereira", 3),
                quotedTrace("[SSO]", "ivo.marsh", 4),
                quotedTrace("[LOGIN]", "hana.ito", 5),
                quotedTrace("[LAUNCH]", "cal.mendes", 6));

        final Map<String, Integer> templates = templates(lines);

        assertThat(templates.values()).containsExactly(2, 2, 2);
        assertThat(templates.keySet()).anyMatch(template -> template.contains("[TECHSUPPORT][SSO][Remote"))
                .anyMatch(template -> template.contains("[TECHSUPPORT][LOGIN][Remote"))
                .anyMatch(template -> template.contains("[TECHSUPPORT][LAUNCH][Remote"))
                .noneMatch(template -> template.contains("<s>"));
    }

    @Test
    void quotedBodiesWithTheSameChainOfLabelsAndOtherValuesAreOneShape() {
        final String lines = String.join("\n",
                quotedTrace("[LOGIN]", "jun.sato", 1),
                quotedTrace("[LOGIN]", "hana.ito", 2),
                quotedTrace("[LOGIN]", "cal.mendes", 3));

        assertThat(templates(lines).values()).containsExactly(3);
    }

    @Test
    void aShortQuotedValueInsideALongerMessageIsStillMasked() {
        final String lines = String.join("\n",
                "Nov 20 08:10:00 ns01 vpnd: default SSLVPN LOGIN 61100 0 : Context alice - SessionId: "
                + "12 - User alice - Client_ip 192.0.2.5 - Vserver 203.0.113.10:443 - Group(s) \"VPN-Finance\"",
                "Nov 20 08:11:00 ns01 vpnd: default SSLVPN LOGIN 61101 0 : Context bob - SessionId: "
                + "13 - User bob - Client_ip 192.0.2.6 - Vserver 203.0.113.10:443 - Group(s) \"VPN-Sales\"");

        final Map<String, Integer> templates = templates(lines);

        assertThat(templates.values()).containsExactly(2);
        assertThat(templates.keySet()).allMatch(template -> template.endsWith("Group(s) <s>"));
    }

    @Test
    void aQuotedStringIsTheBodyFromHalfTheMessage() {
        // "alice smith" is 13 of 23 characters of the first message, but 13 of 31 of the second.
        final Map<String, Integer> templates = templates(appLines("opened by \"alice smith\"",
                "opened session by \"alice smith\""));

        assertThat(templates.keySet()).containsExactlyInAnyOrder("opened by alice smith", "opened session by <s>");
    }

    @Test
    void aQuotedBodyWithoutLabelsIsSignedByItsWords() {
        final Map<String, Integer> templates = templates(appLines("\"Session opened for alice\"",
                "\"Session opened for bob\"", "\"Disk full on sda with 'ext4' mounted\""));

        assertThat(templates).isEqualTo(Map.of("Session opened for <*>", 2,
                "Disk full on sda with <s> mounted", 1));
    }

    @Test
    void aSingleQuotedBodyIsSignedByItsWords() {
        final Map<String, Integer> templates = templates(appLines("'Session opened for alice'",
                "'Session opened for bob'", "'Disk full on sda'"));

        assertThat(templates).isEqualTo(Map.of("Session opened for <*>", 2, "Disk full on sda", 1));
    }

    @Test
    void aBlankQuotedStringIsNoBody() {
        final Map<String, Integer> templates = templates(appLines("\"\"", "\"   \"", "\"\""));

        assertThat(templates).isEqualTo(Map.of("<s>", 3));
    }

    @Test
    void anUnbalancedQuoteIsLeftAsAWordOfTheMessage() {
        final Map<String, Integer> templates = templates(appLines("\"Session opened for alice",
                "\"Session opened for bob"));

        assertThat(templates).isEqualTo(Map.of("\"Session opened for <*>", 2));
    }

    @Test
    void wordsStartingWithDifferentSingleLabelsAreShapesOfTheirOwn() {
        final Map<String, Integer> templates = templates(appLines("trace [SSO]Remote login for alice ok",
                "trace [LOGIN]Remote login for bob ok", "trace [SSO]Remote login for carol ok"));

        assertThat(templates).isEqualTo(Map.of("trace [SSO]Remote login for <*> ok", 2,
                "trace [LOGIN]Remote login for bob ok", 1));
    }

    @Test
    void wordsWithTheSameLabelsOrNoneStillMerge() {
        final Map<String, Integer> templates = templates(appLines("[info] [auth] user alice logged in",
                "[info] [auth] user bob logged in", "[info] [auth]x user carol logged in"));

        assertThat(templates).isEqualTo(Map.of("[info] <*> user <*> logged in", 3));
    }

    @Test
    void aPartsFieldsAreLaidOverItsRecordsForTheScopeAndTheSourceValuesNeverForTheirShapes() {
        final RecordSplitter.Chunk chunk = RecordSplitter.split("{\"a\": \"x\", \"action\": \"login\"}\n"
                                                                + "{\"a\": \"y\", \"action\": \"login\"}\n");
        final Shapes plain = new Shapes();
        plain.add(chunk, 0, 1L, 0);
        final Shapes shapes = new Shapes();
        final Map<String, Object> seen = new LinkedHashMap<>();
        shapes.observe((parsed, text, format, stream, part, record, observed) -> seen.put(stream + ":" + part,
                parsed.get("meta:Role")));
        shapes.keepSourceValues(parsed -> SourceTypeFields.valueOf(parsed, "meta:Role"));
        shapes.usePartFields((stream, part) -> part == 0
                ? Map.of("meta:Role", "Directory")
                : Map.of());
        shapes.scope(parsed -> "Directory".equals(SourceTypeFields.valueOf(parsed, "meta:Role")));

        shapes.at(1L, 1);
        assertThat(shapes.inScope(chunk, 0)).isFalse();
        shapes.at(1L, 0);
        assertThat(shapes.inScope(chunk, 0)).isTrue();
        shapes.add(chunk, 0, 1L, 0);
        shapes.add(chunk, 1, 1L, 1);

        assertThat(shapes.passedOver()).isEqualTo(1);
        assertThat(seen).containsEntry("1:0", "Directory").containsEntry("1:1", null);
        // Signed as its records are, the part's field no field of theirs.
        assertThat(shapes.shapes().keySet()).isEqualTo(plain.shapes().keySet());
        assertThat(shapes.shapes().values()).singleElement().satisfies(shape -> assertThat(shape)
                .containsEntry(Shapes.SOURCE_VALUES, List.of("Directory")));
    }

    @Test
    void maskingHidesVariableParts() {
        assertThat(Shapes.mask("user \"Bob Smith\" from 10.1.2.3:443 took 250ms id 0x1f2e3d4c5b6a7980"))
                .containsExactly("user", "<s>", "from", "<ip>", "took", "<n>", "id", "<hex>");
    }

    @Test
    void jsonGroupsByFieldsAndNamingValues() {
        final String text = json(SampleProfiler.map("ts", "t", "user", "a", "action", "login"),
                SampleProfiler.map("ts", "t", "user", "b", "action", "login"),
                SampleProfiler.map("ts", "t", "user", "a", "action", "logout"),
                SampleProfiler.map("ts", "t", "path", "/x", "action", "read"));

        final Shapes shapes = shapesOf(text);

        assertThat(shapes.shapes()).hasSize(3);
        assertThat(shapes.shapes().get("action=login")).containsEntry("count", 2);
    }

    // Syslog shipped as JSON, whose body is an app prefix, a byte order mark and a JSON log record.
    private static Map<String, Object> wrapped(final String logger, final String message, final String host) {
        final Map<String, Object> record = SampleProfiler.map("timestamp", "t", "loggerName", logger, "level",
                "INFO", "message", message);
        return SampleProfiler.map("timestamp", "t", "hostname", host, "facility", 1L, "severity", 6L, "priority",
                14L, "version", 1L, "body", "keycloak 1234 " + logger + " - ﻿" + ToolJson.dumps(record));
    }

    @Test
    void wrappedMessagesAreUnwrappedToTheKindOfEvent() {
        final String text = json(
                wrapped("org.keycloak.events", "type=\"LOGIN\", realmId=r1, userId=u1, ipAddress=192.0.2.1", "kc-1"),
                wrapped("org.keycloak.events", "type=\"LOGIN\", realmId=r1, userId=u2, ipAddress=192.0.2.2", "kc-2"),
                wrapped("org.keycloak.events", "type=\"LOGIN_ERROR\", realmId=r1, error=\"invalid_user_credentials\"",
                        "kc-1"),
                wrapped("org.infinispan.CLUSTER", "ISPN000094: Received new cluster view 42", "kc-1"),
                wrapped("org.infinispan.CLUSTER", "ISPN000094: Received new cluster view 43", "kc-1"));

        final Map<String, Integer> kinds = counts(shapesOf(text));

        assertThat(kinds).isEqualTo(Map.of(
                "body.loggerName=org.keycloak.events, body.message.type=LOGIN", 2,
                "body.loggerName=org.keycloak.events, body.message.type=LOGIN_ERROR", 1,
                // A logger names these, so their free text isn't split further.
                "body.loggerName=org.infinispan.CLUSTER", 2));
    }

    @Test
    void freeTextBodiesAreMaskedWhenNothingElseNamesThem() {
        final String text = json(SampleProfiler.map("host", "a", "message", "Accepted password for frank from "
                                                                            + "192.0.2.44"),
                SampleProfiler.map("host", "b", "message", "Accepted password for grace from 192.0.2.45"),
                SampleProfiler.map("host", "a", "message", "Disk /dev/sda1 is 91% full"));

        final Shapes shapes = shapesOf(text);

        assertThat(counts(shapes).values()).containsExactlyInAnyOrder(1, 2);
        assertThat(shapes.shapes()).containsKey("fields:host,message > message: text:|Accepted password for <*> "
                                                + "from <ip>");
    }

    @Test
    void delimitedGroupsByNamingOrLowVarietyColumns() {
        final String named = "time,user,action\n" + IntStream.range(0, 8)
                .mapToObj(i -> "2026-09-28 08:0" + i + ":00,u" + i + "," + "abababab".charAt(i))
                .collect(Collectors.joining("\n"));
        final RecordSplitter.Chunk chunk = RecordSplitter.split(named);

        final Shapes shapes = shapesOf(chunk, List.of());

        assertThat(chunk.namingColumns()).containsExactly("action");
        assertThat(shapes.shapes().keySet()).containsExactlyInAnyOrder("row:action=a", "row:action=b");
        final List<String> rows = new ArrayList<>();
        for (int i = 0; i < 10; i++) {
            rows.add("2026-09-28T16:0" + i + ":00Z,user" + i + "," + (i % 2 == 0
                    ? "usb"
                    : "net") + ",/src,/dst");
        }
        final RecordSplitter.Chunk unnamed = RecordSplitter.split(String.join("\n", rows));
        assertThat(unnamed.header()).isNull();
        assertThat(unnamed.namingColumns()).isNotEmpty();
        assertThat(shapesOf(unnamed, List.of()).shapes()).hasSize(2);
    }

    @Test
    void xmlAndKeyValueRecords() {
        final RecordSplitter.Chunk xml = RecordSplitter.split("<audit xmlns=\"urn:x\"><entry><op>read</op><path>/a"
                                                              + "</path></entry><entry><op>delete</op><path>/b"
                                                              + "</path></entry><entry><op>read</op><path>/c</path>"
                                                              + "</entry></audit>");

        assertThat(xml.format()).isEqualTo("xml");
        assertThat(shapesOf(xml, List.of()).shapes()).hasSize(2);
        final String kv = IntStream.range(0, 3).mapToObj(i -> "2026-09-28T15:00:0" + i + "Z fw01 action="
                                                              + List.of("allow", "deny", "allow").get(i)
                                                              + " src=10.0.0." + i + " dst=8.8.8.8 dport=53")
                .collect(Collectors.joining("\n"));
        final RecordSplitter.Chunk pairs = RecordSplitter.split(kv);
        assertThat(pairs.format()).isEqualTo("key=value");
        assertThat(shapesOf(pairs, List.of()).shapes()).hasSize(2);
    }

    @Test
    void knownShapesAreRecognised() {
        final RecordSplitter.Chunk chunk = RecordSplitter.split(SSH);
        final List<String> known = new ArrayList<>(shapesOf(chunk, List.of()).shapes().keySet());

        final Shapes again = shapesOf(chunk, known);

        assertThat(again.shapes().values()).allMatch(shape -> (boolean) shape.get("known"));
    }

    @Test
    void aHeldTextOfPairsIsSignedByItsKeysAsHeldJsonIsByItsOwn() {
        // A held text's keys must show in its signature, not only where named like a kind field's, so its user, case
        // and operator do too. A syslog line's pairs are read from its message, not its header. (Where nothing names
        // the event, its masked text signs it as before.)
        final String text = json(
                SampleProfiler.map("logger", "CaseAudit", "msg", "2026-12-08 10:00:00,100 [exec-0] INFO  CaseAudit - "
                                                                 + "user=alice case=C-1 operator=op1 "
                                                                 + "pxEventType=transfer"),
                SampleProfiler.map("logger", "CaseAudit", "msg", "<13>Dec  8 10:00:00 app01 CaseAudit: user=bob "
                                                                 + "pxEventType=login action=login"));

        final RecordSplitter.Chunk chunk = RecordSplitter.split(text);
        final Shapes signer = new Shapes();
        final Set<String> signatures = Set.of(signer.signature(chunk, 0), signer.signature(chunk, 1));

        assertThat(shapesOf(text).shapes().keySet()).containsExactlyInAnyOrder("logger=CaseAudit",
                "logger=CaseAudit, msg.action=login");
        assertThat(signatures).containsExactlyInAnyOrder(
                "fields:logger,msg | logger=CaseAudit > msg: kv:case,operator,pxEventType,user",
                "fields:logger,msg | logger=CaseAudit > msg: kv:action,pxEventType,user | action=login");
    }

    @Test
    void theKindOfEventInsideFreeTextIsReadByItsNamingPairs() {
        // Secret Server's audit events: every one an identical Windows event but for the message in Data ("Event:
        // [User] Action: [Login]"); the survey must find the 32 kinds of event there are, not one.
        final String line = "<Event xmlns=\"http://schemas.microsoft.com/win/2004/08/events/event\"><System><EventID>"
                            + "1000</EventID></System><EventData><Data>Sep 27 2026 23:48:10 - User: domain.com\\"
                            + "Patel, Priya - [[SecretServer]] Event: [%s] Action: [%s] By User: domain.com\\"
                            + "priya.patel (Item Id: 219); Source IP: 192.0.2.45</Data></EventData></Event>";
        final List<String> lines = new ArrayList<>();
        for (final String[] kind : List.of(new String[]{"User", "Login"}, new String[]{"User", "Login Failed"},
                new String[]{"Secret", "View"}, new String[]{"User", "Login"})) {
            lines.add(String.format(line, kind[0], kind[1]));
        }

        final Map<String, Integer> found = counts(shapesOf(String.join("\n", lines)));

        assertThat(found).hasSize(3);
        assertThat(found.keySet()).contains("Data.Action=Login Failed, Data.Event=User, EventID=1000");
        // Free text that names nothing isn't masked into a shape of its own (only a field named as a message is).
        final String plain = IntStream.range(0, 3).mapToObj(n -> "<Event><Id>1</Id><Data>The quick brown fox "
                                                                 + "number " + n + " jumped over the lazy dog</Data>"
                                                                 + "</Event>")
                .collect(Collectors.joining("\n"));
        assertThat(shapesOf(plain).shapes().keySet()).containsExactly("fields:Data,Id");
    }

    @Test
    void cefRecordsAreGroupedByTheirHeader() {
        // Masked as text, CEF lines of 5 kinds came out as 3 shapes, one per count of extension keys, the signature
        // ids masked as numbers.
        final List<String[]> kinds = List.of(new String[]{"1001", "User authenticated"},
                new String[]{"1002", "Authentication failed"}, new String[]{"2001", "Web request allowed \\| proxy"});
        final List<String> lines = new ArrayList<>();
        for (int n = 0; n < 12; n++) {
            final String[] kind = kinds.get(n % 3);
            lines.add(String.format("<134>Oct  2 09:00:%02d swg01 CEF:0|Acme|SecureGateway|5.2|%s|%s|3|suser=u%d ",
                    n, kind[0], kind[1], n) + IntStream.range(0, n % 4).mapToObj(i -> "k" + i + "=v")
                              .collect(Collectors.joining(" ")));
        }
        final RecordSplitter.Chunk chunk = RecordSplitter.split(String.join("\n", lines));

        assertThat(chunk.format()).isEqualTo("cef");
        assertThat(shapesOf(chunk, List.of()).shapes().keySet()).containsExactlyInAnyOrder(
                "cef:Acme|SecureGateway|1001|User authenticated", "cef:Acme|SecureGateway|1002|Authentication failed",
                "cef:Acme|SecureGateway|2001|Web request allowed | proxy");
        assertThat(Shapes.cefHeader("no header here")).isNull();
        assertThat(Shapes.cefHeader("CEF:0|Acme|only|three")).isNull();
    }

    static List<String> pythonSurveyed() {
        return List.copyOf(SampleFixtures.pythonSurvey().keySet());
    }

    @ParameterizedTest
    @MethodSource("pythonSurveyed")
    void everySampleIsProfiledSplitAndSurveyedAsRecorded(final String name) {
        // The recorded results, over the formats sources send, the evaluation cases' samples and the heads of
        // each a survey of a big stream reads: the same formats, records and kinds of event.
        final Map<String, Object> python = SampleFixtures.pythonSurvey().get(name);
        final String text = SampleFixtures.corpusText(name);
        final boolean truncated = name.endsWith(":head");

        if (python.containsKey("profile_format")) {
            final Map<String, Object> profile = SampleProfiler.profile(text);
            assertThat(profile.get("format")).as(name).isEqualTo(python.get("profile_format"));
            assertThat(String.valueOf(profile.get("records"))).as(name)
                    .isEqualTo(String.valueOf(python.get("profile_records")));
        } else {
            // Text that starts as JSON and isn't: refused, as recorded.
            assertThatThrownBy(() -> SampleProfiler.profile(text)).as(name).isInstanceOf(ToolRefusal.class);
        }
        if (!python.containsKey("split_format")) {
            // A JSON line among JSON lines that doesn't parse: the split fails, and the survey says it couldn't
            // split the part.
            assertThatThrownBy(() -> RecordSplitter.split(text, RecordSplitter.MAX_RECORDS, truncated)).as(name)
                    .isInstanceOf(RuntimeException.class);
            return;
        }
        final RecordSplitter.Chunk chunk = RecordSplitter.split(text, RecordSplitter.MAX_RECORDS, truncated);
        assertThat(chunk.format()).as(name).isEqualTo(python.get("split_format"));
        assertThat((long) chunk.records().size()).as(name).isEqualTo(python.get("split_records"));
        if (python.containsKey("shapes")) {
            final Map<String, Object> shapes = new LinkedHashMap<>();
            shapesOf(chunk, List.of()).shapes().forEach((signature, shape) -> shapes.put(signature,
                    ((Integer) shape.get("count")).longValue()));
            assertThat(shapes).as(name).isEqualTo(byKind((Map<?, ?>) python.get("shapes")));
        }
    }

    // The recorded shapes, signed as the survey signs records, grouped by kind as the survey groups them
    // (Shapes#kindOf), the kinds in the order their first signature was recorded.
    private static Map<String, Object> byKind(final Map<?, ?> recorded) {
        final Shapes keyed = new Shapes();
        final Map<String, Object> out = new LinkedHashMap<>();
        recorded.forEach((signature, count) -> out.merge(keyed.kindOf(String.valueOf(signature)),
                ((Number) count).longValue(), (a, b) -> (Long) a + (Long) b));
        return out;
    }

    @Test
    void examplesSayWhereTheyAreAndShareIsAPercentage() {
        final RecordSplitter.Chunk chunk = RecordSplitter.split("{\"a\": 1}\n{\"a\": 2}\n{\"a\": 3}\n");
        final Shapes shapes = new Shapes(List.of(), 2);
        assertThat(shapes.add(chunk, 0, 7, 1)).isTrue();
        assertThat(shapes.add(chunk, 1, 7, 1)).isFalse();
        shapes.add(chunk, 2, 8, 1);

        final Map<String, Object> shape = shapes.shapes().get("fields:a");

        assertThat(shape).containsEntry("count", 3).containsEntry("streams", List.of(7L, 8L));
        assertThat((List<?>) shape.get("examples")).hasSize(2);
        assertThat(((Map<?, ?>) ((List<?>) shape.get("examples")).get(1)).get("location"))
                .isEqualTo(SampleProfiler.map("stream", 7L, "part", 1, "record", 1));
        assertThat(Shapes.share(Map.of("a", 2, "b", 1), "a")).isEqualTo(66.7);
        assertThat(Shapes.share(Map.of(), "a")).isEqualTo(0.0);
    }

    @Test
    void aRelayedLineIsSignedByTheSourcesOwnProgram() {
        // A relay's header before each source's line: signed by the source's program, not the relay's whole line.
        final String text = SSH.lines()
                .map(line -> "<13>Nov  9 10:00:01 relay01 " + line)
                .collect(Collectors.joining("\n"));

        final Map<String, Integer> counts = counts(shapesOf(text));

        assertThat(counts.keySet()).allSatisfy(signature -> assertThat(signature).startsWith("text:sshd|"));
        assertThat(counts.values()).containsExactlyInAnyOrder(3, 1);
    }

    @Test
    void aMessageFieldHoldingTheEndOfAnRfc5424HeaderIsSignedByItsAppAndMessage() {
        // A shipper's JSON: the header read up to the host, the rest one value, with no naming pairs in it.
        final String text = json(
                SampleProfiler.map("timestamp", "t", "hostname", "h", "body",
                        "mailer 11886 - [journald PRIORITY=\"6\" _PID=\"11886\"] delivered 3 messages to alice"),
                SampleProfiler.map("timestamp", "t", "hostname", "h", "body",
                        "mailer 11890 - [journald PRIORITY=\"6\" _PID=\"11890\"] delivered 12 messages to bob"),
                SampleProfiler.map("timestamp", "t", "hostname", "h", "body",
                        "indexer 11892 - [journald PRIORITY=\"6\" _PID=\"11892\"] indexed 40 messages"));

        final Map<String, Integer> counts = counts(shapesOf(text));

        assertThat(counts).hasSize(2);
        assertThat(counts.keySet()).anySatisfy(signature -> assertThat(signature)
                .endsWith("body: text:mailer|delivered <n> messages to <*>"));
    }

    @Test
    void jsonEncodedTwiceIsSignedAsJson() {
        final String text = json(
                SampleProfiler.map("ts", "t", "message", ToolJson.dumps(ToolJson.dumps(SampleProfiler.map(
                        "action", "login", "user", "a")))),
                SampleProfiler.map("ts", "t", "message", ToolJson.dumps(ToolJson.dumps(SampleProfiler.map(
                        "action", "logout", "user", "b")))));

        assertThat(counts(shapesOf(text)).keySet()).containsExactlyInAnyOrder(
                "message.action=login", "message.action=logout");
    }

    @Test
    void kindFieldsChosenOnceSignEveryPartAlike() {
        // A CSV mail log's kind columns must not be chosen afresh in each part (msg_act; then msg_act with direction;
        // then none, past eight values), 16 kinds from 3, the survey never covering.
        final Shapes shapes = new Shapes(List.of(), 1);
        shapes.useKindFields(List.of("msg_act"));
        addAll(shapes, csv(i -> List.of("allow", "quarantine", "reject").get(i % 3), i -> "inbound"));
        addAll(shapes, csv(i -> List.of("allow", "quarantine", "reject").get(i % 3),
                i -> i % 2 == 0 ? "inbound" : "outbound"));
        addAll(shapes, csv(i -> List.of("allow", "quarantine", "reject", "drop", "defer", "bounce", "encrypt",
                "redirect", "tag").get(i % 9), i -> "inbound"));

        assertThat(shapes.shapes().keySet()).containsExactlyInAnyOrder("row:msg_act=allow",
                "row:msg_act=quarantine", "row:msg_act=reject", "row:msg_act=drop", "row:msg_act=defer",
                "row:msg_act=bounce", "row:msg_act=encrypt", "row:msg_act=redirect", "row:msg_act=tag");
    }

    @Test
    void oneKindChosenSignsEveryRecordAlike() {
        final Shapes shapes = new Shapes(List.of(), 1);
        shapes.useKindFields(List.of(KindFields.ONE_KIND));
        addAll(shapes, csv(i -> List.of("allow", "quarantine").get(i % 2), i -> "inbound"));

        assertThat(shapes.shapes().keySet()).containsExactly("row:all");
    }

    @Test
    void aKindFieldChosenForJsonReplacesTheFieldsNamedLikeKinds() {
        // A message id named like a kind field (msg_id), one a message: not a kind once the kind field is chosen.
        final Shapes shapes = new Shapes(List.of(), 1);
        shapes.useKindFields(List.of("verdict"));
        final String text = json(
                SampleProfiler.map("msg_id", "a1", "verdict", "allow"),
                SampleProfiler.map("msg_id", "b2", "verdict", "allow"),
                SampleProfiler.map("msg_id", "c3", "verdict", "block"));
        final RecordSplitter.Chunk chunk = RecordSplitter.split(text);
        for (int i = 0; i < chunk.records().size(); i++) {
            shapes.add(chunk, i, 1L);
        }

        assertThat(shapes.shapes().keySet()).containsExactlyInAnyOrder("verdict=allow", "verdict=block");
    }

    @Test
    void recordsOutsideABuildsScopeArePassedOverButStillObserved() {
        final String text = "{\"source\": \"db\", \"event\": \"select\"}\n"
                            + "{\"source\": \"web\", \"event\": \"get\"}\n"
                            + "{\"source\": \"db\", \"event\": \"update\"}\n"
                            + "{\"source\": \"web\", \"event\": \"post\"}\n";
        final Shapes shapes = new Shapes();
        final List<Long> observed = new ArrayList<>();
        shapes.observe((parsed, record, format, stream, part, index, seen) -> observed.add(index));
        shapes.scope(parsed -> parsed != null && "db".equals(parsed.get("source")));
        shapes.keepSourceValues(parsed -> parsed == null
                ? null
                : String.valueOf(parsed.get("source")));
        final RecordSplitter.Chunk chunk = RecordSplitter.split(text);

        final List<Boolean> added = new ArrayList<>();
        for (int i = 0; i < chunk.records().size(); i++) {
            added.add(shapes.add(chunk, i, 7L, 0, 10));
        }

        assertThat(added).containsExactly(true, false, true, false);
        assertThat(shapes.inScope(chunk, 1)).isFalse();
        assertThat(shapes.passedOver()).isEqualTo(2);
        // The source type profiles count every record, where it is.
        assertThat(observed).containsExactly(10L, 11L, 12L, 13L);
        assertThat(String.join(" ", shapes.shapes().keySet())).contains("event=select", "event=update")
                .doesNotContain("event=get", "event=post");
        assertThat(shapes.shapes().values()).allSatisfy(shape -> assertThat(shape.get(Shapes.SOURCE_VALUES))
                .isEqualTo(List.of("db")));
    }

    private static void addAll(final Shapes shapes, final String text) {
        final RecordSplitter.Chunk chunk = RecordSplitter.split(text);
        for (int i = 0; i < chunk.records().size(); i++) {
            shapes.add(chunk, i, 1L);
        }
    }

    // A CSV mail log of 54 rows: its kind in msg_act and a direction, each by the row's index.
    private static String csv(final IntFunction<String> act,
                              final IntFunction<String> direction) {
        final List<String> lines = new ArrayList<>(List.of("timestamp,sender,subject,msg_act,direction"));
        for (int i = 0; i < 54; i++) {
            lines.add("2026-11-11T08:" + String.format("%02d", i) + ":04Z,u" + i + "@example.com,Subject " + i + ","
                      + act.apply(i) + "," + direction.apply(i));
        }
        return String.join("\n", lines) + "\n";
    }

    @Test
    void anExampleKeptWrittenAgainIsTheSameRecordAsItsTextAsTheStreamHoldsIt() {
        // Survey docs kept by an older survey hold a JSON array's examples written again by ToolJson.dumps; a survey
        // now reads them as the stream holds them, and must not take one record for two.
        final String asHeld = "{\"user\": \"José\", \"n\": 1}";

        assertThat(Shapes.exampleKey(asHeld)).isEqualTo(Shapes.exampleKey(ToolJson.dumps(ToolJson.loads(asHeld))));
        assertThat(Shapes.exampleKey("user=bob")).isEqualTo("user=bob");
        assertThat(Shapes.exampleKey("{cut")).isEqualTo("{cut");
    }

    @Test
    void jsonLinesAmongMixedLinesAreSignedByTheirKindValues() {
        // A feed of log text and JSON lines: its JSON lines with as many keys must not be signed as one masked text,
        // which made records of different loggers one shape.
        final Shapes shapes = new Shapes();
        final RecordSplitter.Chunk chunk = RecordSplitter.split(mixedWithJson(8));
        for (int i = 0; i < chunk.records().size(); i++) {
            shapes.add(chunk, i, 1);
        }
        final List<String> jsonSignatures = IntStream.range(0, chunk.records().size())
                .filter(i -> chunk.records().get(i).startsWith("{"))
                .mapToObj(i -> shapes.signature(chunk, i))
                .distinct()
                .toList();

        assertThat(chunk.format()).isEqualTo(SampleProfiler.MIXED_LINES);
        assertThat(jsonSignatures).hasSize(8).allMatch(signature -> signature.startsWith("fields:")
                                                                     && signature.contains("logger_name=com.example"));
    }

    @Test
    void jsonAfterATextPrefixAmongMixedLinesIsSignedByItsFields() {
        final List<String> lines = new ArrayList<>();
        for (int i = 0; i < 20; i++) {
            lines.add("<13>Oct 11 22:14:" + (10 + i) + " host1 app[42]: user=alice action=login");
            lines.add("2026-12-01 10:00:" + (10 + i) + ",123 INFO Something happened number " + i);
            lines.add("2026-12-01 10:00:" + (10 + i) + ",123 INFO {\"event_type\":\"" + (i % 2 == 0
                    ? "create"
                    : "delete") + "\",\"id\":" + i + "}");
        }
        final RecordSplitter.Chunk chunk = RecordSplitter.split(String.join("\n", lines) + "\n");
        final Shapes shapes = new Shapes();
        for (int i = 0; i < chunk.records().size(); i++) {
            shapes.add(chunk, i, 1);
        }

        assertThat(chunk.records().stream().filter(record -> record.endsWith("}")).toList()).hasSize(20);
        assertThat(shapes.shapes().keySet())
                .contains("event_type=create", "event_type=delete");
    }

    @Test
    void aBraceInTextThatIsNotJsonIsMaskedAsText() {
        final List<String> lines = new ArrayList<>();
        for (int i = 0; i < 20; i++) {
            lines.add("<13>Oct 11 22:14:" + (10 + i) + " host1 app[42]: user=alice action=login");
            lines.add("2026-12-01 10:00:" + (10 + i) + ",123 INFO Template {name} not found");
            lines.add("{\"broken\": " + i);
        }
        final RecordSplitter.Chunk chunk = RecordSplitter.split(String.join("\n", lines) + "\n");
        final Shapes shapes = new Shapes();
        for (int i = 0; i < chunk.records().size(); i++) {
            shapes.add(chunk, i, 1);
        }

        assertThat(shapes.shapes().keySet()).noneMatch(signature -> signature.startsWith("json:")
                                                                    || signature.startsWith("fields:"));
    }

    // Lines of syslog, log text and JSON objects, the JSON lines' logger_name one of `loggers` values.
    static String mixedWithJson(final int loggers) {
        final List<String> lines = new ArrayList<>();
        for (int i = 0; i < 20; i++) {
            lines.add("<13>Oct 11 22:14:" + (10 + i) + " host1 app[42]: user=alice action=login");
            lines.add("2026-12-01 10:00:" + (10 + i) + ",123 INFO Something happened number " + i);
        }
        for (int i = 0; i < 40; i++) {
            lines.add("{\"timestamp\":\"2026-12-01T10:00:" + (10 + i % 50) + "Z\",\"level\":\"INFO\","
                      + "\"logger_name\":\"com.example.app.Component" + (i % loggers) + ".Worker\","
                      + "\"thread\":\"t-" + i + "\",\"message\":\"step " + i + " done\"}");
        }
        return String.join("\n", lines) + "\n";
    }

    @Test
    @SuppressWarnings("unchecked")
    void aShapeKeepsARecordInEachOfAFewStreamsAsItsLocations() {
        final RecordSplitter.Chunk chunk = RecordSplitter.split("{\"action\": \"login\", \"user\": \"a\"}\n"
                                                                + "{\"action\": \"login\", \"user\": \"b\"}\n");
        final Shapes shapes = new Shapes(List.of(), 2);
        for (long stream = 1; stream <= 5; stream++) {
            for (int i = 0; i < chunk.records().size(); i++) {
                shapes.add(chunk, i, stream, 0, 10);
            }
        }

        final Map<String, Object> shape = shapes.shapes().values().iterator().next();

        // One a stream (its first record there), up to the most.
        assertThat((List<Map<String, Object>>) shape.get(Shapes.LOCATIONS)).hasSize(Shapes.LOCATIONS_A_SHAPE)
                .containsExactly(Map.of("stream", 1L, "part", 0, "record", 10),
                        Map.of("stream", 2L, "part", 0, "record", 10),
                        Map.of("stream", 3L, "part", 0, "record", 10));
    }

    @Test
    void aFieldNamedLikeAKindFieldHoldingARecordsOwnNumberIsNoKind() {
        // A per-message id beside the operation, a 13-digit number a record, would otherwise be taken by its name as a
        // kind field, making every message a kind of its own (252 of 266 kinds one record each).
        final Shapes shapes = shapesOf(RecordSplitter.split(auditLines("MessageId", i -> String.valueOf(
                6_100_214_132_535L + 7_919L * i))), List.of());

        assertThat(counts(shapes)).hasSize(3)
                .containsValues(80, 15, 5);
        assertThat(shapes.shapes().keySet()).noneMatch(signature -> signature.contains("MessageId="))
                .anyMatch(signature -> signature.endsWith("Operation=MessageSent"));
    }

    @Test
    void aFieldNamedLikeAKindFieldWhoseValuesAreNearlyEachRecordsOwnIsNoKind() {
        // Values a record's own by how many there are, whatever they look like: the shapes signed by them before
        // that showed are merged into one.
        final Shapes shapes = shapesOf(RecordSplitter.split(auditLines("MessageId", i -> "msg-" + i)), List.of());

        assertThat(counts(shapes)).hasSize(3)
                .containsValues(80, 15, 5);
        assertThat(shapes.notKinds()).containsExactly("event.MessageId");
        final Map<String, Object> sent = shapes.shapes().entrySet().stream()
                .filter(entry -> entry.getKey().endsWith("Operation=MessageSent"))
                .findFirst()
                .orElseThrow()
                .getValue();
        assertThat((List<?>) sent.get("examples")).hasSize(2);
        assertThat(sent.get("streams")).isEqualTo(List.of(1L));
    }

    @Test
    void aFieldNamedLikeAKindFieldKeptAsNoKindSignsNoLaterSurvey() {
        final Shapes shapes = new Shapes(List.of(), 2);
        shapes.notKinds(List.of("event.MessageId"));
        final RecordSplitter.Chunk chunk = RecordSplitter.split(auditLines("MessageId", i -> "msg-" + i));

        assertThat(shapes.signature(chunk, 0)).doesNotContain("MessageId=").endsWith("| Operation=MessageSent");
        assertThat(Shapes.withoutPairs("fields:Operation,event.MessageId | Operation=MessageSent, "
                                       + "event.MessageId=msg-1", Set.of("event.MessageId")))
                .isEqualTo("fields:Operation,event.MessageId | Operation=MessageSent");
        assertThat(Shapes.withoutPairs("fields:event.MessageId,message | event.MessageId=7 > message: text:x",
                Set.of("event.MessageId"))).isEqualTo("fields:event.MessageId,message > message: text:x");
        assertThat(Shapes.withoutPairs("row:MessageId=7", Set.of("MessageId"))).isEqualTo(
                "row:MessageId=7");
    }

    @Test
    void aKindFieldWhoseFirstFewRecordsEachShowAnotherKindStaysAKindField() {
        // Thirty records of thirty event ids: too few to say the values are each a record's own.
        final List<String> lines = new ArrayList<>();
        for (int i = 0; i < 30; i++) {
            lines.add("{\"event_id\": " + (4600 + i) + ", \"user\": \"u" + i + "\"}");
        }
        final Shapes shapes = shapesOf(String.join("\n", lines) + "\n");

        assertThat(counts(shapes)).hasSize(30);
        assertThat(shapes.notKinds()).isEmpty();
    }

    // Audit records as JSON lines: 80 messages sent, each with an id of its own (made by `id`) and a message body,
    // then 15 mails sent and 5 moved.
    private static String auditLines(final String idField, final IntFunction<String> id) {
        final List<String> lines = new ArrayList<>();
        for (int i = 0; i < 100; i++) {
            final String operation = i < 80
                    ? "MessageSent"
                    : i < 95
                            ? "Send"
                            : "MoveToDeletedItems";
            final Map<String, Object> event = new LinkedHashMap<>();
            if (i < 80) {
                event.put(idField, id.apply(i));
                event.put("Body", Map.of("Content", "<div><p>Message number " + i + " says the invoice was paid on "
                                                    + "the third, but the ledger shows it outstanding.</p></div>"));
            } else {
                event.put("Subject", "s" + i);
            }
            final Map<String, Object> record = new LinkedHashMap<>();
            record.put("Id", "id" + i);
            record.put("Operation", operation);
            record.put("Workload", "W");
            record.put("event", event);
            lines.add(ToolJson.dumps(record));
        }
        return String.join("\n", lines) + "\n";
    }

    // A JSON record of the action whose message lists word:value items.
    private static String listingRecord(final String action, final int n) {
        return "{\"action\": \"" + action + "\", \"message\": \"Case is Viewed: ViewedBy:" + action + "-" + n
               + ", CaseID:T-" + n + "\"}";
    }

    @Test
    void recordsOfOneKindWithDifferentOptionalFieldsAreOneKind() {
        // With optional fields, every wide record would otherwise be a shape of its own.
        final String text = json(SampleProfiler.map("Operation", "Send", "UserId", "a", "ClientIP", "1"),
                SampleProfiler.map("Operation", "Send", "UserId", "b", "Folder", "x"),
                SampleProfiler.map("Operation", "Send", "UserId", "c", "ClientIP", "2", "Folder", "y"),
                SampleProfiler.map("Operation", "Delete", "UserId", "d"));

        final Shapes shapes = shapesOf(text);

        assertThat(shapes.shapes().keySet()).containsExactly("Operation=Send", "Operation=Delete");
        assertThat(shapes.shapes().get("Operation=Send")).containsEntry("count", 3);
    }

    @Test
    void aKindsExamplesCoverItsFieldsAndItsBlocksAreCounted() {
        final String text = json(SampleProfiler.map("Operation", "Send", "UserId", "a"),
                SampleProfiler.map("Operation", "Send", "UserId", "b"),
                SampleProfiler.map("Operation", "Send", "UserId", "c"),
                SampleProfiler.map("Operation", "Send", "UserId", "d", "Folder", "x"));
        final Shapes shapes = new Shapes(List.of(), 2);

        addAll(shapes, text);

        final Map<String, Object> send = shapes.shapes().get("Operation=Send");
        assertThat(JsonValues.maps(send.get("examples")))
                .anySatisfy(example -> assertThat(String.valueOf(example.get("text"))).contains("Folder"));
        final Integer folder = shapes.fieldBlocks().blockOf("Folder");
        assertThat(JsonValues.mapOrEmpty(send.get(KindEntries.BLOCKS))).containsEntry(String.valueOf(folder), 1L);
        assertThat(KindEntries.always(send)).doesNotContain(folder);
    }

    @Test
    void aFieldNewToAKindAnEarlierSurveyKnewIsSomethingNew() {
        final Shapes first = new Shapes(List.of(), 2);
        addAll(first, json(SampleProfiler.map("Operation", "Send", "UserId", "a")));
        final Map<String, Object> state = SampleProfiler.map("shapes", first.shapes(), SurveyDoc.FIELD_BLOCKS,
                first.fieldBlocks().toState());
        final Shapes later = new Shapes(List.of("Operation=Send"), 2);
        later.seed(state);
        final RecordSplitter.Chunk chunk = RecordSplitter.split(json(SampleProfiler.map("Operation", "Send",
                "UserId", "b"), SampleProfiler.map("Operation", "Send", "UserId", "c", "Folder", "x")));

        final boolean same = later.add(chunk, 0, 2L);
        final boolean newField = later.add(chunk, 1, 2L);

        assertThat(same).isFalse();
        assertThat(newField).isTrue();
        assertThat(later.newFields()).isEqualTo(Map.of("Operation=Send", "Folder"));
    }

    @Test
    void withoutAnEarlierSurveysFieldsNewFieldsAreNotTold() {
        final Shapes shapes = new Shapes(List.of("Operation=Send"), 2);
        final RecordSplitter.Chunk chunk = RecordSplitter.split(json(SampleProfiler.map("Operation", "Send",
                "Folder", "x")));

        assertThat(shapes.add(chunk, 0, 1L)).isFalse();
        assertThat(shapes.fieldsTracked()).isFalse();
        assertThat(shapes.newFields()).isEmpty();
    }

    @Test
    void recordsWithNoKindValueAreKeptApartByFieldsUpToTheMostThenOneKind() {
        final List<Map<String, Object>> records = new ArrayList<>();
        for (int i = 0; i < Shapes.MOST_FIELD_SET_KINDS + 5; i++) {
            records.add(SampleProfiler.map("ts", "t", "f" + i, "v"));
        }

        final Shapes shapes = shapesOf(ToolJson.dumps(records));

        assertThat(shapes.shapes()).hasSize(Shapes.MOST_FIELD_SET_KINDS + 1);
        assertThat(shapes.shapes().get(Shapes.OTHER_FIELD_SETS)).containsEntry("count", 5);
    }

    @Test
    void aKindPairOfARecordsOwnValueIsDroppedAndItsKindsMerged() {
        // The existing guard (KindFields#valuesPerRecord): a field named like a kind field whose values turn out each
        // a record's own is no kind field, and the kinds keyed by it merge.
        final List<Map<String, Object>> records = new ArrayList<>();
        for (int i = 0; i < 60; i++) {
            records.add(SampleProfiler.map("action", "login", "event_type", "e" + i, "user", "u"));
        }

        final Shapes shapes = shapesOf(ToolJson.dumps(records));

        assertThat(shapes.notKinds()).contains("event_type");
        assertThat(shapes.shapes().keySet()).containsExactly("action=login");
        assertThat(shapes.shapes().get("action=login")).containsEntry("count", 60);
    }

    @Test
    void aKindKeyWithNoPairLeftIsKeyedByTheFieldsAllItsRecordsHave() {
        final Map<String, Object> kind = SampleProfiler.map("count", 2, KindEntries.BLOCKS,
                SampleProfiler.map("1", 2L, "2", 1L));
        final FieldBlocks blocks = new FieldBlocks();
        blocks.place(List.of("id", "user", "extra"));
        blocks.place(List.of("id", "user"));

        assertThat(Shapes.kindWithout("id=7", kind, Set.of("id"), blocks)).isEqualTo("fields:extra");
        assertThat(Shapes.kindWithout("action=x, id=7", kind, Set.of("id"), blocks)).isEqualTo("action=x");
        assertThat(Shapes.kindWithout("action=x", kind, Set.of("id"), blocks)).isEqualTo("action=x");
    }
}

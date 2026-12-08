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

import stroom.ai.impl.tools.generation.XPathRegex;
import stroom.ai.impl.workspace.StopSignals;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;

/// Structured data held in a string field, its format told per record (JSON, encoded once or twice; XML; a syslog
/// header; key=value pairs; else text), stepped into, and the names a discovery offers inside it.
class TestHeldText {

    @Test
    void eachFormatIsToldInOrderAndPlainTextIsNeverRead() {
        assertThat(HeldText.parse("{\"a\": 1}").format()).isEqualTo(HeldText.JSON);
        assertThat(HeldText.parse("\"{\\\"a\\\": 1}\"").format()).isEqualTo(HeldText.JSON);
        assertThat(HeldText.parse("﻿  <a x=\"1\"/>\n").format()).isEqualTo(HeldText.XML);
        assertThat(HeldText.parse("<?xml version=\"1.0\"?><a/>").format()).isEqualTo(HeldText.XML);
        assertThat(HeldText.parse("<34>Oct 11 22:14:15 host1 sshd[1]: hello").format()).isEqualTo(HeldText.SYSLOG);
        assertThat(HeldText.parse("<165>1 2026-11-18T10:00:00Z h app 1 ID - x").format()).isEqualTo(HeldText.SYSLOG);
        assertThat(HeldText.parse("a=1 b=2").format()).isEqualTo(HeldText.KEY_VALUE);
        assertThat(HeldText.parse("a=1,b=2;c=3").format()).isEqualTo(HeldText.KEY_VALUE);
        // One pair is text: a sentence may hold one.
        assertThat(HeldText.parse("failed with code=7").format()).isEqualTo(HeldText.TEXT);
        assertThat(HeldText.parse("User bob logged in").format()).isEqualTo(HeldText.TEXT);
        assertThat(HeldText.parse("").format()).isEqualTo(HeldText.TEXT);
        assertThat(HeldText.parse(null).format()).isEqualTo(HeldText.TEXT);
        // A JSON array, or a string holding no object, is no object to read.
        assertThat(HeldText.parse("[1, 2]").format()).isEqualTo(HeldText.TEXT);
        assertThat(HeldText.parse("\"just words\"").format()).isEqualTo(HeldText.TEXT);
    }

    @Test
    void aHeldJsonNumberIsReadAsWrittenAndNanOrInfinityIsNoJson() {
        // Found in review (2026-11-18): read as doubles (2.1, 1.0E10) where the group's XSLT (json-to-xml) reads
        // them as written, and NaN or Infinity (not JSON) were JSON to the tools alone.
        final SourceTypeReading.Step step = SourceTypeReading.of("event>n").paths().getFirst().held().getFirst();
        for (final String number : List.of("2.10", "1e10", "-1.5E+3", "-7", "0", "12345678901234567890", "1.0")) {
            assertThat(HeldText.read(HeldText.parse("{\"n\": " + number + "}"), step)).as(number)
                    .isEqualTo(number);
        }
        for (final String notJson : List.of("{\"n\": NaN}", "{\"n\": Infinity}", "{\"n\": -Infinity}",
                "\"{\\\"n\\\": NaN}\"")) {
            assertThat(HeldText.parse(notJson).format()).as(notJson).isNotEqualTo(HeldText.JSON);
        }
    }

    @Test
    void aHeldValueWithADoctypeIsNoXml() {
        // Found in review (2026-11-18): XML to the tools (DTDs not read) but not always to the group's XSLT
        // (parse-xml reads the DTD): both take it as no XML.
        assertThat(HeldText.parse("<!DOCTYPE a><a x=\"1\"/>").format()).isEqualTo(HeldText.TEXT);
        assertThat(HeldText.parse("<?xml version=\"1.0\"?>\n<!DOCTYPE a [<!ENTITY e \"x\">]><a>&e;</a>")
                .format()).isEqualTo(HeldText.TEXT);
    }

    @Test
    void malformedJsonOrXmlIsReadOnDownTheList() {
        // Cut off: no longer JSON, but pairs in it make it key=value; none make it text.
        assertThat(HeldText.parse("{\"cut\": x=1 y=2").format()).isEqualTo(HeldText.KEY_VALUE);
        assertThat(HeldText.parse("{\"logger_name\": \"com.x\"").format()).isEqualTo(HeldText.TEXT);
        assertThat(HeldText.parse("<a><b></a>").format()).isEqualTo(HeldText.TEXT);
        assertThat(HeldText.parse("<a/> trailing").format()).isEqualTo(HeldText.TEXT);
    }

    @Test
    void stepsReadEachFormatsNames() {
        assertThat(read("{\"p\": {\"q\": \"v\"}, \"n\": 3, \"b\": true, \"z\": null}", "p.q")).isEqualTo("v");
        assertThat(read("{\"n\": 3}", "n")).isEqualTo("3");
        assertThat(read("{\"b\": true}", "b")).isEqualTo("true");
        assertThat(read("{\"z\": null}", "z")).isNull();
        assertThat(read("{\"o\": {\"x\": 1}}", "o")).isNull();
        assertThat(read("{\"l\": [1]}", "l")).isNull();
        assertThat(read("<r a=\"1\"><x:b xmlns:x=\"u\" x:c=\"2\">t<i>u</i></x:b><b>second</b></r>", "b"))
                .isEqualTo("tu");
        assertThat(read("<r a=\"1\"><b c=\"2\"/></r>", "@a")).isEqualTo("1");
        assertThat(read("<r a=\"1\"><b c=\"2\"/></r>", "b.@c")).isEqualTo("2");
        assertThat(read("<r a=\"1\"><b c=\"2\"/></r>", "x:b.@c")).isEqualTo("2");
        assertThat(read("<ns:Root xmlns:ns=\"u\"/>", "#root")).isEqualTo("Root");
        assertThat(read("k=1 logger.name=\"a b\" k=2", "logger.name")).isEqualTo("a b");
        assertThat(read("k=1 j=2 k=3", "k")).isEqualTo("1");
        assertThat(read("<34>Oct 11 22:14:15 host1 sshd[123]: hello there", "host")).isEqualTo("host1");
        assertThat(read("<34>Oct 11 22:14:15 host1 sshd[123]: hello there", "app")).isEqualTo("sshd");
        assertThat(read("<34>Oct 11 22:14:15 host1 sshd[123]: hello there", "message")).isEqualTo("hello there");
        assertThat(read("Oct 11 22:14:15 host1 no program here", "app")).isEmpty();
        assertThat(read("<165>1 2026-11-18T10:00:00Z h2 auditd 7 ID - a=b", "app")).isEqualTo("auditd");
        assertThat(read("{\"a\": 1}", "#format")).isEqualTo(HeldText.JSON);
        assertThat(read("plain words", "#format")).isEqualTo(HeldText.TEXT);
    }

    @Test
    void aStepOfOneFormatReadsNothingInAnother() {
        assertThat(read("{\"k\": \"v\"}", "kv:k")).isNull();
        assertThat(read("k=v j=w", "kv:k")).isEqualTo("v");
        assertThat(read("k=v j=w", "json:k")).isNull();
        assertThat(read("<r k=\"v\"/>", "xml:@k")).isEqualTo("v");
        // A name a format can't hold reads nothing in it.
        assertThat(read("{\"k\": \"v\"}", "@k")).isNull();
        assertThat(read("{\"k\": \"v\"}", "#root")).isNull();
        assertThat(read("k=v j=w", "@k")).isNull();
        assertThat(read("k=v j=w", "not a key")).isNull();
        assertThat(read("k=v j=w", "not-a-key!")).isNull();
        assertThat(read("<34>Oct 11 22:14:15 host1 sshd: x", "pid")).isNull();
    }

    @Test
    void valuesAreStrippedAndNilValuesAreNone() {
        assertThat(HeldText.normalised(" \tv\n")).isEqualTo("v");
        assertThat(HeldText.normalised("N/A")).isNull();
        assertThat(HeldText.normalised("-")).isNull();
        assertThat(HeldText.normalised("  ")).isNull();
        assertThat(HeldText.normalised(null)).isNull();
    }

    @Test
    void valuesAreStrippedOfControlCharactersAsTheGroupsXsltStripsThem() {
        // Found testing awkward values (2026-11-18): a form feed in a source type's value written into its group's
        // XSLT made it not well-formed, and XPath's parse-json() reads it as U+FFFD; tab, new line and CR stay.
        assertThat(HeldText.normalised("page one\fpage two")).isEqualTo("page onepage two");
        assertThat(HeldText.normalised("\u001b[31mred\u001b[0m")).isEqualTo("[31mred[0m");
        assertThat(HeldText.normalised("x\u0080y\u007f\ufffd")).isEqualTo("xy");
        assertThat(HeldText.normalised("\f padded \u0007")).isEqualTo("padded");
        assertThat(HeldText.normalised("a\tb\r\nc")).isEqualTo("a\tb\r\nc");
        assertThat(HeldText.normalised("\u0000")).isNull();
    }

    @Test
    void theRegularExpressionsAreOnesXPathReadsToo() {
        for (final String regex : List.of(HeldText.AROUND, HeldText.SPACE_AROUND, HeldText.CONTROL, HeldText.PAIR,
                HeldText.SYSLOG_5424, HeldText.SYSLOG_3164, "^(?:" + HeldText.KEY + ")$")) {
            assertThat(XPathRegex.problem(regex)).as(regex).isEmpty();
        }
        // A key of one to four words (as `Remote ip = x` writes it); five words, or other characters, are none.
        assertThat(HeldText.isKey("Remote ip")).isTrue();
        assertThat(HeldText.isKey("one two three four five")).isFalse();
        assertThat(HeldText.isKey("not-a-key!")).isFalse();
        assertThat(HeldText.isKey("")).isFalse();
        assertThat(HeldText.isKey(null)).isFalse();
    }

    @Test
    void heldPairsJoinedByPipesOfferEveryKey() {
        // Found by a probe (2026-12-08): read a key at a time, each `|`-joined value ran on to the text's end, so it
        // disagreed with the scanner and every key but the last was skipped. One reader (the mixed pass) reads them
        // all.
        final Map<String, String> values = HeldText.expand(Map.of("msg", "user=gus|action=login|src=10.0.0.1"))
                .values();
        assertThat(values).containsEntry("msg>user", "gus").containsEntry("msg>action", "login")
                .containsEntry("msg>src", "10.0.0.1");
        final HeldText.Parsed parsed = HeldText.parse("user=gus|action=login|src=10.0.0.1");
        assertThat(HeldText.read(parsed, SourceTypeReading.Step.of("user"))).isEqualTo("gus");
    }

    @Test
    void aDiscoveryOffersTheNamesInsideHeldValuesThreeDeepAtMost() {
        final Map<String, Object> record = new LinkedHashMap<>();
        record.put("id", "1");
        final Map<String, Object> payload = new LinkedHashMap<>();
        payload.put("a", "1");
        payload.put("inner", ToolJson.dumps(Map.of("d", "<r k='v'><x>y</x></r>")));
        final Map<String, Object> event = new LinkedHashMap<>();
        event.put("logger_name", "com.x");
        event.put("payload", ToolJson.dumps(payload));
        record.put("event", ToolJson.dumps(event));
        record.put("text", "plain words here");

        final HeldText.Expansion expansion = HeldText.expand(record);

        assertThat(expansion.values()).containsEntry("event>logger_name", "com.x")
                .containsEntry("event>payload>a", "1")
                .containsKey("event>payload>inner>d");
        // A fourth held value inside is never stepped into.
        assertThat(expansion.values().keySet()).noneMatch(path -> path.startsWith("event>payload>inner>d>"));
        assertThat(expansion.formats()).containsEntry("event", HeldText.JSON)
                .containsEntry("event>payload", HeldText.JSON)
                .containsEntry("event>payload>inner", HeldText.JSON)
                .containsEntry("text", HeldText.TEXT)
                .containsEntry("id", HeldText.TEXT);
        // Every name offered reads, through a reading, the value the discovery found.
        expansion.values().forEach((path, value) -> assertThat(SourceTypeFields.valueOf(record, path)).as(path)
                .isEqualTo(value));
    }

    @Test
    void aDiscoveryOffersXmlElementsAttributesTheRootAndSyslogFields() {
        final Map<String, Object> record = new LinkedHashMap<>();
        record.put("xml", "<Log logger=\"com.x\"><Head><Id>7</Id></Head><Body>b</Body></Log>");
        record.put("line", "<34>Oct 11 22:14:15 host1 sshd[123]: k=1 j=2");

        final HeldText.Expansion expansion = HeldText.expand(record);

        assertThat(expansion.values()).containsEntry("xml>@logger", "com.x").containsEntry("xml>Head.Id", "7")
                .containsEntry("xml>Body", "b").containsEntry("xml>#root", "Log")
                .containsEntry("line>host", "host1").containsEntry("line>app", "sshd")
                .containsEntry("line>message>k", "1")
                .doesNotContainKey("line>message");
        expansion.values().forEach((path, value) -> assertThat(SourceTypeFields.valueOf(record, path)).as(path)
                .isEqualTo(value));
    }

    // Lines of the eval-1201 kv-bodies sample: NetScaler's bracketed spaced pairs, and an application's colon pairs
    // parted by |, a value holding spaces.
    private static final String NETSCALER_BODY = "\"ns_vpn_csg.c:5120 [TECHSUPPORT][LOGIN][Remote ip = "
                                                 + "192.0.2.83:40248][Username = jun.sato] [ICAUUID=0e533bbb-8a49] "
                                                 + "Message = Session created {session-id=9483,vserver=203.0.113.10}\"";
    private static final String COLON_BODY = "AUDIT | user: gus.pereira | action: logout | src: 203.0.113.81 | "
                                             + "result: success | detail: password expires in 5 days";

    @Test
    void heldPairsAreReadAsThePairScannerReadsThem() {
        // Lane 2b (2026-12-02): the held text's pairs read by one reader. Before, only `key=` after white space, `,`
        // or `;` was a pair: these were plain text, never read.
        assertThat(HeldText.parse(NETSCALER_BODY).format()).isEqualTo(HeldText.KEY_VALUE);
        assertThat(read(NETSCALER_BODY, "Username")).isEqualTo("jun.sato");
        assertThat(read(NETSCALER_BODY, "Remote ip")).isEqualTo("192.0.2.83:40248");
        assertThat(read(NETSCALER_BODY, "ICAUUID")).isEqualTo("0e533bbb-8a49");
        assertThat(read(NETSCALER_BODY, "Message")).isEqualTo("Session created");
        assertThat(read(NETSCALER_BODY, "vserver")).isEqualTo("203.0.113.10");
        assertThat(HeldText.parse(COLON_BODY).format()).isEqualTo(HeldText.KEY_VALUE);
        assertThat(read(COLON_BODY, "action")).isEqualTo("logout");
        assertThat(read(COLON_BODY, "detail")).isEqualTo("password expires in 5 days");
        // A key's first value, quoted or not, as before.
        assertThat(read("k=1 j=\"a b\" k=2", "j")).isEqualTo("a b");
        assertThat(read("k=1 j='a b' k=2", "j")).isEqualTo("a b");
    }

    @Test
    void aDiscoveryOffersTheHeldPairsThePairScannerReads() {
        final Map<String, Object> record = new LinkedHashMap<>();
        record.put("body", NETSCALER_BODY);
        record.put("audit", COLON_BODY);

        final HeldText.Expansion expansion = HeldText.expand(record);

        assertThat(expansion.values()).containsEntry("body>Username", "jun.sato")
                .containsEntry("body>Remote ip", "192.0.2.83:40248")
                .containsEntry("body>Message", "Session created")
                .containsEntry("audit>detail", "password expires in 5 days")
                .containsEntry("audit>user", "gus.pereira");
        // Each name offered reads, through a reading (as the group's XSLT reads it), what the scanner read.
        expansion.values().forEach((path, value) -> assertThat(SourceTypeFields.valueOf(record, path)).as(path)
                .isEqualTo(value));
    }

    @Test
    void aDiscoveryOffersEachKeyOfPairsJoinedByAmpersands() {
        // Repro 2026-12-03 note 6: a form body's values were read on past each '&', so only its last key, file, was
        // offered.
        final Map<String, Object> record = new LinkedHashMap<>();
        record.put("body", "name=Alice+Smith&email=alice%40example.org&comment=see+a%3Db+%26+c&file=QUJD%3D");
        record.put("query", "user=bob&role=admin");

        final HeldText.Expansion expansion = HeldText.expand(record);

        assertThat(expansion.values()).containsEntry("body>name", "Alice+Smith")
                .containsEntry("body>email", "alice%40example.org")
                .containsEntry("body>comment", "see+a%3Db+%26+c")
                .containsEntry("body>file", "QUJD%3D")
                .containsEntry("query>user", "bob")
                .containsEntry("query>role", "admin");
        expansion.values().forEach((path, value) -> assertThat(SourceTypeFields.valueOf(record, path)).as(path)
                .isEqualTo(value));
    }

    @Test
    void anUnquotedValueHoldingAnAmpersandAmongOtherPairsIsReadWhole() {
        // A URL's query string inside a value of pairs parted by spaces: read whole, as the scanner reads it.
        final Map<String, Object> record = new LinkedHashMap<>();
        record.put("body", "src=192.0.2.4 url=http://h/p?a=1&b=2 act=allow");
        record.put("msg", "q=tom&jerry x=1");

        final HeldText.Expansion expansion = HeldText.expand(record);

        assertThat(expansion.values()).containsEntry("body>url", "http://h/p?a=1&b=2")
                .containsEntry("body>act", "allow")
                .containsEntry("msg>q", "tom&jerry")
                .containsEntry("msg>x", "1");
        expansion.values().forEach((path, value) -> assertThat(SourceTypeFields.valueOf(record, path)).as(path)
                .isEqualTo(value));
    }

    @Test
    void aDiscoveryOffersNoPairTheReadingWouldReadOtherwise() {
        // A list parted by ; whose values hold spaces: the scanner reads `b` to the ;, the reading (its regexes
        // fixed, as the XSLT's are) to the space, so `b` isn't offered; `a` and `c` read alike.
        final Map<String, Object> record = new LinkedHashMap<>();
        record.put("list", "a=1;b=Nov 20 2026;c=3");

        final HeldText.Expansion expansion = HeldText.expand(record);

        assertThat(expansion.values()).containsEntry("list>a", "1").containsEntry("list>c", "3")
                .doesNotContainKey("list>b");
    }

    @Test
    void emptyTextTextWithoutPairsAndMarkupOfferNoPairs() {
        assertThat(HeldText.parse("   ").format()).isEqualTo(HeldText.TEXT);
        assertThat(HeldText.parse("Session launched for the user").format()).isEqualTo(HeldText.TEXT);
        final Map<String, Object> record = new LinkedHashMap<>();
        record.put("empty", "");
        record.put("words", "Session launched for the user");
        // Markup in text, not well-formed XML: its attributes are no pairs to the scanner, so none is offered.
        record.put("markup", "see <a href=\"https://x.example\">this</a> and <b class=\"y\">that");

        final HeldText.Expansion expansion = HeldText.expand(record);

        assertThat(expansion.values()).isEmpty();
        assertThat(expansion.formats()).containsEntry("empty", HeldText.TEXT).containsEntry("words", HeldText.TEXT);
    }

    @Test
    @Timeout(10)
    void aLongUrlIsReadForHeldPairsInLinearTime() {
        // A long run with no pair in it (seen in testing: a 250,000-character URL took seven minutes to profile with
        // an earlier key regex).
        final String run = "https://api.example.com/x" + "0123456789abcdef".repeat(15_625);
        final String text = "a=1 url=" + run + " b=2";

        assertThat(read(text, "url")).isEqualTo(run);
        assertThat(read(text, "b")).isEqualTo("2");
        assertThat(read(text, "missing")).isNull();
        final Map<String, Object> record = new LinkedHashMap<>();
        record.put("t", text);
        assertThat(HeldText.expand(record).values()).containsEntry("t>b", "2");
    }

    @Test
    @Timeout(value = 30, threadMode = Timeout.ThreadMode.SEPARATE_THREAD)
    void theChatsStopEndsReadingAHeldTextPartWay() {
        // Seen 2026-12-08: regexes over sample values ran deaf to the chat's Stop. Held pairs are read through the
        // guard now: each read below is stopped at its first check after the Stop.
        final String text = "user=alice src=10.0.0.1 action=login ".repeat(2_000);
        final HeldText.Parsed parsed = HeldText.parse(text);
        StopSignals.assertStopsOnRunStop(1, () -> HeldText.pairs(text));
        StopSignals.assertStopsOnRunStop(1, () -> HeldText.read(parsed, SourceTypeReading.Step.of("missing")));
        final Map<String, Object> record = new LinkedHashMap<>();
        record.put("t", text);
        StopSignals.assertStopsOnRunStop(1, () -> HeldText.expand(record));
    }

    private static String read(final String text, final String step) {
        return HeldText.read(HeldText.parse(text), SourceTypeReading.Step.of(step));
    }
}

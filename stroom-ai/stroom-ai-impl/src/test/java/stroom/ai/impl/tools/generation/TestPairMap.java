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

package stroom.ai.impl.tools.generation;

import stroom.ai.impl.tools.validation.XmlTrees;

import net.sf.saxon.s9api.Processor;
import net.sf.saxon.s9api.QName;
import net.sf.saxon.s9api.SaxonApiException;
import net.sf.saxon.s9api.XdmAtomicValue;
import net.sf.saxon.s9api.XdmMap;
import net.sf.saxon.s9api.XdmValue;
import net.sf.saxon.s9api.Xslt30Transformer;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;

import java.io.StringReader;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.stream.Stream;
import javax.xml.transform.stream.StreamSource;

import static org.assertj.core.api.Assertions.assertThat;

class TestPairMap {

    private static Xslt30Transformer xslt;

    @BeforeAll
    static void compileTheFunction() throws SaxonApiException {
        // The function as the generator writes it, and a public one calling it: the XSLT read the tools' way.
        final XmlElement function = PairMap.function("mcp:pairs", PairMap.STYLES);
        final String sheet = "<xsl:stylesheet version=\"3.0\" xmlns:xsl=\"" + XmlTrees.XSL + "\" "
                             + "xmlns:xs=\"http://www.w3.org/2001/XMLSchema\" "
                             + "xmlns:fn=\"http://www.w3.org/2005/xpath-functions\" xmlns:mcp=\""
                             + MappingFacts.MCP_NS + "\">" + XmlSerialiser.toXml(function)
                             + "<xsl:function name=\"mcp:read\" visibility=\"public\" "
                             + "as=\"map(xs:string, xs:string*)\"><xsl:param name=\"text\" as=\"xs:string\"/>"
                             + "<xsl:param name=\"style\" as=\"xs:string\"/>"
                             + "<xsl:sequence select=\"mcp:pairs($text, $style)\"/></xsl:function>"
                             + "</xsl:stylesheet>";
        xslt = new Processor(false).newXsltCompiler().compile(new StreamSource(new StringReader(sheet))).load30();
    }

    static Stream<Arguments> styled() {
        return Stream.of(
                Arguments.of("spaces", Pairs.EQUALS, "user=alice src=10.0.0.1 hop=a hop=b",
                        values("user", "alice", "src", "10.0.0.1", "hop", "a", "hop", "b")),
                Arguments.of("'; '", Pairs.SEPARATED.get(';'), "a=Nov 20 2026 07:55:11 GMT; b=x y ; c=",
                        values("a", "Nov 20 2026 07:55:11 GMT", "b", "x y", "c", "")),
                Arguments.of("';'", Pairs.SEPARATED.get(';'), "a=1;b=two words;a=3",
                        values("a", "1", "b", "two words", "a", "3")),
                Arguments.of("', '", Pairs.SEPARATED.get(','), "a=x, y=two words, z=",
                        values("a", "x", "y", "two words", "z", "")),
                Arguments.of("'|'", Pairs.JOINED.get('|'), "a=1|b=2|a=3", values("a", "1", "b", "2", "a", "3")),
                Arguments.of("'&'", Pairs.JOINED.get('&'), "q=a+b%20c&page=2", values("q", "a+b%20c", "page", "2")),
                Arguments.of("tab", Pairs.SEPARATED.get('\t'), "a=1 2\tb=x\tc=y z",
                        values("a", "1 2", "b", "x", "c", "y z")),
                Arguments.of("quoted values holding separators", Pairs.QUOTED, "a=\"x; y, z\" b=\"q=1 r=2\" c=\"\"",
                        values("a", "x; y, z", "b", "q=1 r=2", "c", "")),
                Arguments.of("escaped quotes kept", Pairs.QUOTED, "msg=\"say \\\"hi\\\"\"",
                        values("msg", "say \\\"hi\\\"")),
                Arguments.of("single quoted", Pairs.SINGLE_QUOTED, "a='x y' b='z'", values("a", "x y", "b", "z")),
                Arguments.of("key = value", Pairs.SPACED_EQUALS, "(cpu = 99, threshold = 90) Message = a b",
                        values("cpu", "99", "threshold", "90", "Message", "a b")),
                Arguments.of("Key: value", Pairs.COLON, "Source IP: 10.0.0.1; User Name: alice; Action: log in",
                        values("Source IP", "10.0.0.1", "User Name", "alice", "Action", "log in")),
                Arguments.of("Key:<tab>value", Pairs.COLON, "Account Name:\t\tSYSTEM\tLogon Type:\t3",
                        values("Account Name", "SYSTEM", "Logon Type", "3")),
                Arguments.of("Key: value, an apostrophe and letters not ASCII", PairMap.MIXED, "ViewedBy: x, "
                                                                                     + "Author's ID: z; Nom d'hôte: "
                                                                                     + "srv1; Größe=12",
                        values("ViewedBy", "x", "Author's ID", "z", "Nom d'hôte", "srv1", "Größe", "12")),
                Arguments.of("Key:value is no pair", PairMap.MIXED, "user:alice, src:10.0.0.1", values()),
                Arguments.of("Key: [value]", Pairs.BRACKETED, "Event: [Login] Group(s): [x] By User: [bob]",
                        values("Event", "Login", "By User", "bob")),
                Arguments.of("dashed parts", Pairs.DASHED, "Context a@b - SessionId: 120 - User bob - Group(s) "
                                                           + "Staff",
                        values("Context", "a@b", "SessionId", "120", "User", "bob", "Group(s)", "Staff")),
                Arguments.of("dashed quoted", Pairs.DASHED_QUOTED, "Context x - Group(s) \"Staff - North\"",
                        values("Group(s)", "Staff - North")),
                Arguments.of("a list", Pairs.LISTED, "rcpt=a@x,b@y;c@z from=d@w", values("rcpt", "a@x,b@y;c@z",
                        "from", "d@w")),
                Arguments.of("a key given many times", Pairs.EQUALS, "uid=0 " + "uid=1 ".repeat(25),
                        values(repeated("uid", 26))),
                Arguments.of("multi-line", PairMap.MIXED, "a=1 b=\"x\ny\"\nc: d e\nf = g",
                        values("a", "1", "b", "x\ny", "c", "d e", "f", "g")),
                Arguments.of("mixed", PairMap.MIXED, "user=\"Alice S\" src=10.0.0.1 [Remote ip = 1.2.3.4] By: [x] "
                                                     + "Message: hello world; q=a&r=b",
                        values("user", "Alice S", "src", "10.0.0.1", "Remote ip", "1.2.3.4", "By", "x", "Message",
                                "hello world", "q", "a", "r", "b")),
                Arguments.of("mixed pipes", PairMap.MIXED, "a=1|b=2|c=3", values("a", "1", "b", "2", "c", "3")),
                Arguments.of("keys holding regex specials", PairMap.MIXED, "a.b=1 c-d=2 e_f=3 Group(s): x",
                        values("a.b", "1", "c-d", "2", "e_f", "3")),
                Arguments.of("a key in another's quoted value", PairMap.MIXED, "detail=\"op=login\" op=logout",
                        values("detail", "op=login", "op", "logout")),
                Arguments.of("empty", PairMap.MIXED, "", values()));
    }

    @ParameterizedTest(name = "{0}")
    @MethodSource("styled")
    void eachStyleReadsItsPairsLeftToRightInJavaAndInTheXslt(final String name,
                                                             final String style,
                                                             final String text,
                                                             final Map<String, List<String>> expected)
            throws SaxonApiException {
        assertThat(PairMap.read(text, style)).isEqualTo(expected);
        assertThat(xsltRead(text, style)).isEqualTo(expected);
    }

    @ParameterizedTest(name = "{0}")
    @MethodSource("stroom.ai.impl.tools.generation.TestPairScanner#texts")
    void theXsltReadsWhatJavaReadsInEveryStyle(final String name,
                                               final String text,
                                               final Map<String, String> scanned,
                                               final List<String> leftover) throws SaxonApiException {
        for (final String style : PairMap.STYLES) {
            assertThat(xsltRead(text, style)).as(style).isEqualTo(PairMap.read(text, style));
        }
    }

    @ParameterizedTest(name = "{0}")
    @MethodSource("stroom.ai.impl.tools.generation.TestPairScanner#texts")
    void eachPairTheScannerReadsIsReadInItsStyleAsTheScannerReadsIt(final String name,
                                                                    final String text,
                                                                    final Map<String, String> scanned,
                                                                    final List<String> leftover) {
        // One reader (decided 2026-12-01): a key's value read in one pass of the style it is written in is the
        // value the scanner reads, the first time it is given.
        final Map<String, String> read = new LinkedHashMap<>();
        for (final PairScanner.Pair pair : PairScanner.scan(text).pairs()) {
            if (pair.nested() == null && scanned.get(pair.key()) != null && !read.containsKey(pair.key())) {
                read.put(pair.key(), PairMap.value(PairMap.read(text, pair.style()), pair.key(), 1));
            }
        }
        final Map<String, String> expected = new LinkedHashMap<>(scanned);
        expected.keySet().retainAll(read.keySet());
        assertThat(read).isEqualTo(expected);
    }

    @Test
    void theMixedStyleReadsWhatTheScannerReadsInTheStylesItHolds() {
        final String text = "user=\"Alice S\" src=10.0.0.1 [Remote ip = 1.2.3.4][Username = u] Action: [Login] "
                            + "By User: bob (Item Id: 219); Source IP: 192.0.2.45 q=a+b&page=2&n=3";
        final Map<String, List<String>> read = PairMap.read(text, PairMap.MIXED);
        for (final PairScanner.Pair pair : PairScanner.scan(text).pairs()) {
            assertThat(PairMap.value(read, pair.key(), 1)).as(pair.key()).isEqualTo(pair.value());
        }
    }

    @Test
    void aKeyIsReadEachTimeItIsGivenByItsNumber() {
        final Map<String, List<String>> read = PairMap.read("pam_unix(sshd:session): session opened for user "
                                                            + "gus(uid=1106) by (uid=0)", PairMap.MIXED);
        assertThat(PairMap.value(read, "uid", 1)).isEqualTo("1106");
        assertThat(PairMap.value(read, "uid", 2)).isEqualTo("0");
        assertThat(PairMap.value(read, "uid", 3)).isNull();
        assertThat(PairMap.value(read, "gid", 1)).isNull();
    }

    @Test
    void aKeyAndItsTimeAreWrittenKeyHashTime() {
        assertThat(Pairs.pairKey("uid")).isEqualTo(new Pairs.PairKey("uid", 1));
        assertThat(Pairs.pairKey("uid#2")).isEqualTo(new Pairs.PairKey("uid", 2));
        assertThat(Pairs.pairKey("Source IP#20")).isEqualTo(new Pairs.PairKey("Source IP", 20));
        assertThat(Pairs.pairKey("uid#0")).isNull();
        assertThat(Pairs.pairKey("uid#")).isNull();
        assertThat(Pairs.pairKey("u#id")).isNull();
        assertThat(Pairs.pairKey("#2")).isNull();
        assertThat(Pairs.pairKey("a#1#2")).isNull();
        assertThat(Pairs.pairKey(" ")).isNull();
        assertThat(Pairs.writtenKey("uid", 1)).isEqualTo("uid");
        assertThat(Pairs.writtenKey("uid", 2)).isEqualTo("uid#2");
        assertThat(Pairs.occurrenceName("Source IP", 2)).isEqualTo("Source_IP_2");
        assertThat(Pairs.occurrenceName("uid", 1)).isEqualTo("uid");
    }

    @Test
    void noKeyHoldsAHash() {
        // So `key#n` is never a key: neither the keys the tools read nor those a pass reads hold one.
        assertThat(Pairs.KEY.matcher("a#b").matches()).isFalse();
        for (final String style : PairMap.STYLES) {
            assertThat(PairMap.read("a#b=1 a#b: 2 a#b = 3 - a#b 4", style).keySet())
                    .as(style).allSatisfy(key -> assertThat(key).doesNotContain("#"));
        }
    }

    @Test
    @Timeout(20)
    void hostileTextsAreReadInLinearTime() {
        // The shapes that hung catalogue_event_types for hours on 2026-12-08, and others made to fail at the end:
        // each read in every style well within the limit.
        final List<String> texts = List.of(
                pega(50),
                "- Elapsed 5ms*pxRDBIOElapsed=0.1;pxBytes=2048\n  select a from t\n ".repeat(1_000),
                "a=\"" + "x y ".repeat(25_000),
                "k: [ab ".repeat(10_000),
                "Message: a" + ", ".repeat(50_000) + "b",
                "Message: a" + " ".repeat(100_000) + "b",
                "; Alpha Beta Gamma Delta Epsilon".repeat(3_000),
                ", A B C D E: ".repeat(5_000),
                "uid=1 ".repeat(20_000),
                "a=1&".repeat(5_000) + "=",
                "Context x - User" + " ".repeat(100_000) + "y - Group z",
                "a=\"" + "\\\"".repeat(50_000) + "\"",
                "msg=" + "x".repeat(100_000) + " b=2");
        for (final String text : texts) {
            for (final String style : PairMap.STYLES) {
                PairMap.read(text, style);
            }
        }
        assertThat(PairMap.read(pega(50), PairMap.MIXED).get("pxRDBIOElapsed")).hasSize(50);
    }

    @Test
    @Timeout(20)
    void hostileTextsAreReadInLinearTimeByTheXslt() throws SaxonApiException {
        for (final String text : List.of(pega(50), "a=\"" + "x y ".repeat(25_000), "k: [ab ".repeat(10_000),
                "uid=1 ".repeat(20_000), "Message: a" + ", ".repeat(50_000) + "b",
                "Account Name:" + "\t".repeat(50_000) + "x", ", Author's ".repeat(10_000) + "ID: 1",
                "Nom d'hôte: " + "é".repeat(100_000))) {
            assertThat(xsltRead(text, PairMap.MIXED)).isEqualTo(PairMap.read(text, PairMap.MIXED));
        }
    }

    // PEGA-like alert text: eight keys a time, given the times asked, with SQL between.
    private static String pega(final int times) {
        final StringBuilder text = new StringBuilder("2026-12-08 10:00:00,123 [exec-12] ALERT PEGA0005 Query time "
                                                     + "exceeds limit\n");
        for (int i = 0; i < times; i++) {
            text.append("* ");
            for (final String key : List.of("pxRDBIOElapsed", "pxBytesAllocated", "pxTotalReqCPU", "pxDBOpsCount",
                    "pxCommitElapsed", "pxListRowWithUnfilteredStreamCount", "pxRulesExecuted", "pxActivityCount")) {
                text.append(key).append('=').append(i).append('.').append(i * 7 % 13).append(';');
            }
            text.append(" SQL: select pzInsKey from pc_work where pyID = 'W-").append(28_000 + i).append("'\n");
        }
        return text.toString();
    }

    private static Map<String, List<String>> xsltRead(final String text, final String style)
            throws SaxonApiException {
        final XdmValue result = xslt.callFunction(new QName(MappingFacts.MCP_NS, "read"),
                new XdmValue[]{new XdmAtomicValue(text), new XdmAtomicValue(style)});
        final XdmMap map = (XdmMap) result;
        // A map's keys are unordered: put them in the order Java reads them, then any others.
        final Map<String, List<String>> java = PairMap.read(text, style);
        final Map<String, List<String>> out = new LinkedHashMap<>();
        final List<String> keys = new ArrayList<>(java.keySet());
        map.keySet().stream().map(XdmAtomicValue::getStringValue).filter(key -> !keys.contains(key))
                .forEach(keys::add);
        for (final String key : keys) {
            final XdmValue values = map.get(key);
            if (values != null) {
                final List<String> list = new ArrayList<>();
                values.forEach(item -> list.add(item.getStringValue()));
                out.put(key, list);
            }
        }
        return out;
    }

    private static String[] repeated(final String key, final int times) {
        final String[] out = new String[times * 2];
        for (int i = 0; i < times; i++) {
            out[i * 2] = key;
            out[i * 2 + 1] = String.valueOf(Math.min(i, 1));
        }
        return out;
    }

    private static Map<String, List<String>> values(final String... keysAndValues) {
        final Map<String, List<String>> map = new LinkedHashMap<>();
        for (int i = 0; i < keysAndValues.length; i += 2) {
            map.computeIfAbsent(keysAndValues[i], ignored -> new ArrayList<>()).add(keysAndValues[i + 1]);
        }
        return map;
    }
}

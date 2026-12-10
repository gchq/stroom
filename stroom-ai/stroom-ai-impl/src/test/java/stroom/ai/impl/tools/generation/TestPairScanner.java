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

import stroom.ai.impl.workspace.StopSignals;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.stream.Stream;

import static org.assertj.core.api.Assertions.assertThat;

/// The one pair reader (2026-12-01, root cause B): every way a text writes its pairs that it reads, what it leaves
/// to the model (said as left over), and the regexes it reads them by reading the same in Java and in the XSLT.
/// Cases from the probe of each reader's disagreements (1201E) and eval cases 136 and 140.
class TestPairScanner {

    private static final String NETSCALER_TRACE = "ns_vpn_csg.c:880 [TECHSUPPORT][LAUNCH][Remote ip = "
                                                  + "192.0.2.0:5678][Username = user0] [ICAUUID=abc-0] Message = "
                                                  + "Launch requested {sta-server=sta0.example.com,type=ica}";

    static Stream<Arguments> texts() {
        return Stream.of(
                Arguments.of("k=v", "user=alice0 src=10.0.0.0 action=login",
                        pairs("user", "alice0", "src", "10.0.0.0", "action", "login"), List.of()),
                Arguments.of("comma", "user=alice0, src=10.0.0.0, action=login",
                        pairs("user", "alice0", "src", "10.0.0.0", "action", "login"), List.of()),
                Arguments.of("semicolon", "user=alice0;src=10.0.0.0;action=login",
                        pairs("user", "alice0", "src", "10.0.0.0", "action", "login"), List.of()),
                Arguments.of("pipe", "user=alice0|src=10.0.0.0|action=login",
                        pairs("user", "alice0", "src", "10.0.0.0", "action", "login"), List.of()),
                Arguments.of("ampersand", "user=alice0&src=10.0.0.0&action=login",
                        pairs("user", "alice0", "src", "10.0.0.0", "action", "login"), List.of()),
                Arguments.of("tab", "user=alice0\tsrc=10.0.0.0\taction=login",
                        pairs("user", "alice0", "src", "10.0.0.0", "action", "login"), List.of()),
                Arguments.of("semicolons, values with spaces", "Start=Nov 20 2026 07:55:11 GMT;ad.policyname=Default "
                                                               + "Deny;n=1",
                        pairs("Start", "Nov 20 2026 07:55:11 GMT", "ad.policyname", "Default Deny", "n", "1"),
                        List.of()),
                Arguments.of("colon, pipes", "Time: 10:00:00 | User: alice0 | Action: login",
                        pairs("Time", "10:00:00", "User", "alice0", "Action", "login"), List.of()),
                Arguments.of("colon, commas", "User: alice0, Src: 10.0.0.0, Action: login",
                        pairs("User", "alice0", "Src", "10.0.0.0", "Action", "login"), List.of()),
                Arguments.of("colon, semicolons, multi-word keys", "Remote IP: 10.0.0.0; User Name: alice0; Action: "
                                                                   + "login",
                        pairs("Remote IP", "10.0.0.0", "User Name", "alice0", "Action", "login"), List.of()),
                Arguments.of("spaced equals, commas, multi-word keys", "Remote ip = 10.0.0.0, User name = alice0, "
                                                                       + "Action = login",
                        pairs("Remote ip", "10.0.0.0", "User name", "alice0", "Action", "login"), List.of()),
                Arguments.of("[k = v]", "[user = alice0][src = 10.0.0.0][action = login]",
                        pairs("user", "alice0", "src", "10.0.0.0", "action", "login"), List.of()),
                Arguments.of("[k: v]", "[user: alice0] [src: 10.0.0.0] [action: login]",
                        pairs("user", "alice0", "src", "10.0.0.0", "action", "login"), List.of()),
                Arguments.of("[k=v]", "[user=alice0] [src=10.0.0.0] [action=login]",
                        pairs("user", "alice0", "src", "10.0.0.0", "action", "login"), List.of()),
                Arguments.of("(k=v)", "(user=alice0) (src=10.0.0.0) (action=login)",
                        pairs("user", "alice0", "src", "10.0.0.0", "action", "login"), List.of()),
                Arguments.of("<k=v>", "<user=alice0> <src=10.0.0.0> <action=login>",
                        pairs("user", "alice0", "src", "10.0.0.0", "action", "login"), List.of()),
                Arguments.of("{k=v,k=v} after a word", "Event {user=alice0,src=10.0.0.0,action=login}",
                        pairs("user", "alice0", "src", "10.0.0.0", "action", "login"), List.of("Event")),
                Arguments.of("{k: v} after a word", "Event {user: alice0, src: 10.0.0.0, action: login}",
                        pairs("user", "alice0", "src", "10.0.0.0", "action", "login"), List.of("Event")),
                Arguments.of("Key: [v]", "User: [alice0] Src: [10.0.0.0] Action: [login]",
                        pairs("User", "alice0", "Src", "10.0.0.0", "Action", "login"), List.of()),
                Arguments.of("double quotes", "user=\"Alice Smith0\" src=10.0.0.0 action=login",
                        pairs("user", "Alice Smith0", "src", "10.0.0.0", "action", "login"), List.of()),
                Arguments.of("single quotes", "user='Alice Smith0' src=10.0.0.0 action=login",
                        pairs("user", "Alice Smith0", "src", "10.0.0.0", "action", "login"), List.of()),
                Arguments.of("escaped quotes kept", "msg=\"say \\\"hi\\\" 0\" src=10.0.0.0",
                        pairs("msg", "say \\\"hi\\\" 0", "src", "10.0.0.0"), List.of()),
                Arguments.of("escaped =", "msg=a\\=b0 src=10.0.0.0", pairs("msg", "a\\=b0", "src", "10.0.0.0"),
                        List.of()),
                Arguments.of("a value holding = and &", "url=http://x/?a=1&b=0 src=10.0.0.0",
                        pairs("url", "http://x/?a=1&b=0", "src", "10.0.0.0"), List.of()),
                Arguments.of("a list value", "groups=a,b0 src=10.0.0.0", pairs("groups", "a,b0", "src", "10.0.0.0"),
                        List.of()),
                Arguments.of("dashed", "Context alice0@10.0.0.0 - SessionId: 120 - User alice0 - Client_ip 10.0.0.0"
                                       + " - Nat_ip \"Mapped Ip\" - Vserver 10.1.1.1:443",
                        pairs("Context", "alice0@10.0.0.0", "SessionId", "120", "User", "alice0", "Client_ip",
                                "10.0.0.0", "Nat_ip", "Mapped Ip", "Vserver", "10.1.1.1:443"), List.of()),
                Arguments.of("dashed, a dash with no space before it, a header", "ns01 0-PPE-1 : default SSLVPN "
                                                                                + "LOGIN 61023 0 : "
                                                                                + "Context bea@198.51.100.163 - "
                                                                                + "SessionId: 107- User bea - "
                                                                                + "Group(s) \"Staff - North\"",
                        pairs("Context", "bea@198.51.100.163", "SessionId", "107", "User", "bea", "Group(s)",
                                "Staff - North"), List.of("ns01 0-PPE-1 : default SSLVPN LOGIN 61023 0")),
                Arguments.of("a trace's brackets and braces", NETSCALER_TRACE,
                        pairs("Remote ip", "192.0.2.0:5678", "Username", "user0", "ICAUUID", "abc-0", "Message",
                                "Launch requested", "sta-server", "sta0.example.com", "type", "ica"),
                        List.of("ns_vpn_csg.c:880", "TECHSUPPORT", "LAUNCH")),
                Arguments.of("snmp", "(cpu = 99, threshold = 90)", pairs("cpu", "99", "threshold", "90"), List.of()),
                Arguments.of("a query string in words", "GET /portal/search?q=kestrel+design&owner=jun.sato&page=4 "
                                                        + "HTTP/1.1",
                        pairs("q", "kestrel+design", "owner", "jun.sato", "page", "4"),
                        List.of("GET /portal/search", "HTTP/1.1")),
                Arguments.of("prose and pairs", "User alice0 logged in from the north gate src=10.0.0.0 action=login",
                        pairs("src", "10.0.0.0", "action", "login"),
                        List.of("User alice0 logged in from the north gate")),
                Arguments.of("a nested quoted list", "user=alice0 detail=\"op=login res=ok\" src=10.0.0.0",
                        pairs("user", "alice0", "detail", "op=login res=ok", "op", "login", "res", "ok", "src",
                                "10.0.0.0"), List.of()),
                Arguments.of("left to the model: a run-on value", "user=alice0 msg=Launch requested now src=10.0.0.0",
                        pairs("user", "alice0", "msg", "Launch", "src", "10.0.0.0"), List.of("requested now")),
                Arguments.of("left to the model: k:v", "user:alice0 src:10.0.0.0", pairs(),
                        List.of("user:alice0 src:10.0.0.0")),
                Arguments.of("left to the model: =>", "user => alice0, src => 10.0.0.0", pairs(),
                        List.of("user => alice0", "src => 10.0.0.0")),
                Arguments.of("HTML attributes are no pairs", "<a href=\"https://x\" class=\"y\">open</a> clicked",
                        pairs(), List.of("<a href=\"https://x\" class=\"y\">open</a> clicked")),
                Arguments.of("XML markup is no pairs", "Saved <e user=\"alice0\" src=\"10.0.0.0\"/>", pairs(),
                        List.of("Saved <e user=\"alice0\" src=\"10.0.0.0\"/>")),
                Arguments.of("JSON is no pairs", "Session launched {\"user\":\"alice0\",\"src\":\"10.0.0.0\"}",
                        pairs(), List.of("Session launched {\"user\":\"alice0\",\"src\":\"10.0.0.0\"}")),
                Arguments.of("colon, tabs after it", "Account Name:\t\tSYSTEM\tLogon Type:\t\t3\tAccount Domain:\tNT "
                                                     + "AUTHORITY",
                        pairs("Account Name", "SYSTEM", "Logon Type", "3", "Account Domain", "NT AUTHORITY"),
                        List.of()),
                Arguments.of("colon, an apostrophe inside a key's word", "ViewedBy: x, CaseID: T-1, CaseType: y, "
                                                                         + "Author's ID: z",
                        pairs("ViewedBy", "x", "CaseID", "T-1", "CaseType", "y", "Author's ID", "z"), List.of()),
                Arguments.of("colon, keys of letters not ASCII", "Nom d'hôte: srv1; Utilisateur: émile; Größe: 12",
                        pairs("Nom d'hôte", "srv1", "Utilisateur", "émile", "Größe", "12"), List.of()),
                Arguments.of("equals, a key of letters not ASCII", "usuário=joão ação=login",
                        pairs("usuário", "joão", "ação", "login"), List.of()),
                Arguments.of("quoted values keep their quotes' reading", "name='x y' user='bob' it's done",
                        pairs("name", "x y", "user", "bob"), List.of("it's done")),
                Arguments.of("empty", "", pairs(), List.of()));
    }

    @ParameterizedTest(name = "{0}")
    @MethodSource("texts")
    void eachWayATextWritesItsPairsIsRead(final String name,
                                          final String text,
                                          final Map<String, String> expected,
                                          final List<String> leftover) {
        final PairScanner.Scan scan = PairScanner.scan(text);
        final Map<String, String> read = new LinkedHashMap<>();
        scan.pairs().forEach(pair -> read.putIfAbsent(pair.key(), pair.value()));
        assertThat(read).as("pairs").isEqualTo(expected);
        assertThat(scan.leftover()).as("left over").isEqualTo(leftover);
    }

    @ParameterizedTest(name = "{0}")
    @MethodSource("repeated")
    void aKeyGivenAgainIsReadEachTimeInOnePass(final String name,
                                               final String text,
                                               final String key,
                                               final List<String> expected) {
        // Decided by the user 2026-12-02 (eval case 136: sshd's "user gus.pereira(uid=1106) by (uid=0)", the second
        // uid lost): each time a field of its own, `key#n` read from one pass (2026-12-08).
        final List<PairScanner.Pair> given = PairScanner.scan(text).pairs().stream()
                .filter(pair -> pair.key().equals(key))
                .toList();
        assertThat(given).extracting(PairScanner.Pair::value).as("scanned").isEqualTo(expected);
        final Map<String, List<String>> read = PairMap.read(text, given.getFirst().style());
        for (int time = 1; time <= expected.size(); time++) {
            assertThat(PairMap.value(read, key, time)).as(key + " time " + time).isEqualTo(expected.get(time - 1));
        }
        // Not a time it is given: nothing read.
        assertThat(PairMap.value(read, key, expected.size() + 1)).isNull();
    }

    static Stream<Arguments> repeated() {
        return Stream.of(
                Arguments.of("twice, in brackets", "pam_unix(sshd:session): session opened for user "
                                                   + "gus.pereira(uid=1106) by (uid=0)", "uid",
                        List.of("1106", "0")),
                Arguments.of("three times", "src=10.0.0.1 hop=a hop=b hop=c dst=10.0.0.2", "hop",
                        List.of("a", "b", "c")),
                Arguments.of("quoted", "name=\"a b\" other=1 name=\"c d\"", "name", List.of("a b", "c d")),
                Arguments.of("spaced", "[Remote ip = 10.0.0.1][Remote ip = 10.0.0.2] Message = done", "Remote ip",
                        List.of("10.0.0.1", "10.0.0.2")));
    }

    @Test
    void strongPairsAreThoseWhoseShapeSaysTheyArePairs() {
        // SQL in a message: weak, so not taken for pairs; a trace's brackets: strong.
        assertThat(PairScanner.scan("SET credit_limit = 5000 WHERE id = 42").strongPairs()).isZero();
        assertThat(PairScanner.scan("Message = Launch requested0 Status = ok Code = 7").strongPairs()).isZero();
        assertThat(PairScanner.scan("(cpu = 99, threshold = 90)").strongPairs()).isEqualTo(2);
        assertThat(PairScanner.scan(NETSCALER_TRACE).strongPairs()).isEqualTo(6);
    }

    @Test
    void coverageIsTheShareOfTheTextThePairsRead() {
        assertThat(PairScanner.scan("user=alice0 src=10.0.0.0").coverage()).isEqualTo(1.0);
        assertThat(PairScanner.scan("").coverage()).isEqualTo(1.0);
        assertThat(PairScanner.scan("nothing here").coverage()).isZero();
        assertThat(PairScanner.scan("words here user=alice0").coverage()).isBetween(0.3, 0.8);
    }

    @Test
    void proseIsWordsAPersonWrote() {
        assertThat(PairScanner.scan("User alice0 logged in src=10.0.0.0 action=login").prose())
                .containsExactly("User alice0 logged in");
        assertThat(PairScanner.scan(NETSCALER_TRACE).prose()).isEmpty();
        assertThat(PairScanner.Scan.isProse("TECHSUPPORT LAUNCH")).isFalse();
        assertThat(PairScanner.Scan.isProse("ns_vpn_csg.c:880")).isFalse();
        assertThat(PairScanner.Scan.isProse("Session launched")).isTrue();
    }

    @Test
    void colonItemsWithNoSpaceInAValueAreLeftOverNotRead() {
        // A case management feed's audit messages (2026-12-09): `k:v` with no space is never read as a pair
        // (decided by the user: timestamps and the like would be false pairs), but a value holding two or more
        // such items parted by `,` or `;` is said left over, so the tools tell the model it went unread.
        final String items = "ViewedBy:test.user@example.com.au, CaseID:T-3366123, CaseType:TestEvent, "
                             + "Author's ID:ABC123";
        final PairScanner.Scan scan = PairScanner.scan("Case is Viewed: " + items);

        assertThat(scan.pairs()).extracting(PairScanner.Pair::key).containsExactly("Case is Viewed");
        assertThat(scan.pairs().getFirst().value()).isEqualTo(items);
        assertThat(scan.leftover()).containsExactly(items);
        assertThat(scan.coverage()).isLessThan(0.5);
    }

    @Test
    void colonItemsInAValueAfterReadWordsAreLeftOverAlone() {
        // A `;` ends a colon pair's value, so a list in one is parted by commas.
        final PairScanner.Scan scan = PairScanner.scan("Note: a:1, b:2 then more words");

        assertThat(scan.pairs()).extracting(PairScanner.Pair::key).containsExactly("Note");
        assertThat(scan.leftover()).containsExactly("a:1, b:2");
        assertThat(scan.unreadItems()).containsExactly("a:1, b:2");
    }

    @Test
    void colonItemsInATextOfNoPairsAreListedUnread() {
        final PairScanner.Scan scan = PairScanner.scan("ViewedBy:a@b.example;CaseID:T-1 {x:1,y:2} k:v once");

        assertThat(scan.pairs()).isEmpty();
        assertThat(scan.unreadItems()).containsExactly("ViewedBy:a@b.example;CaseID:T-1", "x:1,y:2");
        assertThat(PairScanner.scan("user:alice src:10.0.0.1").unreadItems()).isEmpty();
    }

    @ParameterizedTest(name = "{0}")
    @MethodSource("noColonItems")
    void colonsThatAreNoItemsLeaveAReadValueRead(final String name, final String value) {
        // Times, addresses, paths and a single `word:x`: never said unread pairs.
        final PairScanner.Scan scan = PairScanner.scan("Detail: " + value);

        assertThat(scan.pairs()).extracting(PairScanner.Pair::key).containsExactly("Detail");
        assertThat(scan.leftover()).as(value).isEmpty();
        assertThat(scan.unreadItems()).as(value).isEmpty();
    }

    static Stream<Arguments> noColonItems() {
        return Stream.of(
                Arguments.of("a time", "12:30:05"),
                Arguments.of("an ISO time", "2026-12-09T12:30:05Z"),
                Arguments.of("an IPv6 address", "fe80::1:2"),
                Arguments.of("two IPv6 addresses", "fe80::1:2, fe80:0:0::3"),
                Arguments.of("a URL", "https://x.example/a"),
                Arguments.of("two URLs", "https://x.example/a, http://y.example/b"),
                Arguments.of("a Windows path", "C:\\Windows\\x"),
                Arguments.of("two Windows paths", "C:\\Windows\\x, D:\\data"),
                Arguments.of("a namespaced tag", "ns:tag"),
                Arguments.of("a date", "Mon Dec 09 12:30:05 2026"),
                Arguments.of("a MAC address", "00:1a:2b:3c:4d:5e"),
                Arguments.of("two MAC addresses", "aa:1a:2b:3c:4d:5e, bb:1a:2b:3c:4d:5f"),
                Arguments.of("a host and port", "host.example:8443"),
                Arguments.of("items parted by spaces alone", "user:alice src:10.0.0.1"));
    }

    @Test
    void aKeyWithAnApostropheAfterWordsIsItsLastWord() {
        // An apostrophe inside a word starts no key: between words (weak), only the word before the colon is one,
        // as in the XSLT's one pass.
        final String text = "Case closed by Author's ID: z";
        assertThat(PairScanner.scan(text).pairs()).extracting(PairScanner.Pair::key).containsExactly("ID");
        assertThat(PairMap.read(text, PairMap.MIXED)).containsOnlyKeys("ID");
    }

    @Test
    @Timeout(10)
    void hostileColonItemsAreFoundInLinearTime() {
        // The ReDoS of 2026-12-08: shapes made to fail at the end, each read within the limit.
        for (final String text : List.of(
                "Note: " + "a:1, ".repeat(40_000),
                "Note: " + "a".repeat(200_000) + ":",
                "Note: " + "ab cd ef gh, ".repeat(20_000) + "x:",
                "Note: " + "a:b".repeat(60_000),
                "Note: " + "Author's ".repeat(30_000) + "ID:1",
                "Note: " + ", ".repeat(100_000) + "a:1",
                "Note: " + "a:1,".repeat(30_000) + " b c d e f",
                "Account Name:" + "\t".repeat(100_000) + "x")) {
            PairScanner.scan(text).leftover();
            PairMap.read(text, PairMap.MIXED);
        }
    }

    @Test
    void anUnclosedQuoteIsReadAsAnyOtherCharacter() {
        // Seen in testing: an unclosed quote in a browser's name.
        final PairScanner.Scan scan = PairScanner.scan("Context a@b - Browser_type \"Mozilla/5.0 (X11) - User bob "
                                                       + "- Vserver 10.1.1.1:443");
        final Map<String, String> read = new LinkedHashMap<>();
        scan.pairs().forEach(pair -> read.put(pair.key(), pair.value()));
        assertThat(read).containsEntry("User", "bob").containsEntry("Vserver", "10.1.1.1:443");
    }

    @Test
    @Timeout(10)
    void aLongQuotedValueAndALongRunAreReadWithoutOverflowInLinearTime() {
        // Lane 2b (2026-12-02): a quoted value's regex repeated an alternation a character at a time, so Java's
        // regex recursed once a character and overflowed its stack on a 10,000-character value (a source type
        // reading of the awkward values' long one); and a long run with no = after it was searched for a key from
        // every position in it (the 250,000-character URL that once took seven minutes to profile).
        final String value = "L".repeat(50_000) + "\\\" escaped";
        final String single = "S".repeat(50_000);
        final Map<String, String> read = new LinkedHashMap<>();
        PairScanner.scan("msg=\"" + value + "\" a=1 b='" + single + "'")
                .pairs().forEach(pair -> read.put(pair.key(), pair.value()));
        assertThat(read).containsEntry("msg", value).containsEntry("a", "1").containsEntry("b", single);
        assertThat(PairMap.value(PairMap.read("x msg=\"" + value + "\"", Pairs.QUOTED), "msg", 1)).isEqualTo(value);
        final String run = "https://api.example.com/x" + "0123456789abcdef".repeat(15_625);
        read.clear();
        PairScanner.scan("a=1;url=" + run + ";b=2").pairs().forEach(pair -> read.put(pair.key(), pair.value()));
        assertThat(read).containsEntry("url", run).containsEntry("b", "2");
    }

    @Test
    @Timeout(value = 10, threadMode = Timeout.ThreadMode.SEPARATE_THREAD)
    void aKeyGivenDozensOfTimesIsReadInOnePass() {
        // Seen 2026-12-08: a catalogue call hung for over an hour reading a key's later times one regex a time; the
        // one pass reads every time at once.
        assertThat(PairMap.read(unreadLaterTimes(30), Pairs.DASHED)).isNotNull();
    }

    @Test
    @Timeout(value = 30, threadMode = Timeout.ThreadMode.SEPARATE_THREAD)
    void theChatsStopEndsAScanPartWay() {
        // A long text's scan reads through the guard too: stopped at the first check after the Stop.
        final String text = "user=alice src=10.0.0.1 action=login ".repeat(2_000);
        StopSignals.assertStopsOnRunStop(1, () -> PairScanner.scan(text));
    }

    /// A text giving `Elapsed` the given number of times, dashed in brackets a line each: the first is read by its
    /// regex, the later ones only by the scanner (each ends at its bracket, and the regex reads on to the line's
    /// end), so a later time's regex tries every way of choosing the earlier times before it gives up.
    ///
    /// @param times How many times `Elapsed` is given.
    /// @return The text.
    static String unreadLaterTimes(final int times) {
        final StringBuilder text = new StringBuilder("[x 1 - Elapsed 1ms - z 1] Note: a, Seen: b\n");
        for (int i = 2; i <= times; i++) {
            text.append("[x ").append(i).append(" - y ").append(i).append(" - Elapsed ").append(i)
                    .append("ms] Note: ").append(i).append(", Seen: ").append(i).append('\n');
        }
        return text.append("end of alert").toString();
    }

    private static Map<String, String> pairs(final String... keysAndValues) {
        final Map<String, String> map = new LinkedHashMap<>();
        for (int i = 0; i < keysAndValues.length; i += 2) {
            map.put(keysAndValues[i], keysAndValues[i + 1]);
        }
        return map;
    }
}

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

package stroom.ai.impl.tools.draft;

import stroom.ai.impl.tools.JsonValues;
import stroom.ai.impl.tools.generation.KeyValuePairs;
import stroom.ai.impl.tools.generation.XPathRegex;
import stroom.ai.impl.tools.generation.XsltGenerator;
import stroom.ai.impl.tools.sample.SampleProfiler;
import stroom.ai.impl.tools.sample.ToolJson;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.function.IntFunction;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Collectors;
import java.util.stream.IntStream;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;

/// The draft's reading of the key/value pairs and structure a text field holds, through the one pair reader: brackets
/// and braces enclose pairs, keys keep their spelling, JSON after words is read, and the text itself is never written
/// whole beside its parts, only the prose left over.
class TestDraftPairs extends DraftFixtures {

    private static final String BODY = "body";
    private static final String MESSAGE = "message";
    private static final String DESCRIPTION = "EventDetail/Description";

    // A NetScaler trace's body: bracketed [key = value] and [KEY=value] tags, "Message = text" to a brace, and
    // {k=v,k=v} braces.
    private static List<String> traces() {
        return IntStream.range(0, 6).mapToObj(n -> "ns_vpn_csg.c:88" + n + " [TECHSUPPORT][LAUNCH][Remote ip = 192.0.2."
                                                   + n + ":5678" + "][Username = user" + n + "] [ICAUUID=abc-" + n
                                                   + "] Message = Launch requested {sta-server=sta" + n
                                                   + ".example.com,type=ica}").toList();
    }

    // What the draft's pairs entries read from each value of a field, by name.
    private static Map<String, Object> read(final List<String> values, final String first) {
        final Map<String, List<String>> byField = new LinkedHashMap<>();
        byField.put(BODY, values);
        final Map<String, DraftMapping.PairEntries> found = DraftMapping.pairEntries(byField, Set.of());
        assertThat(found).as("pairs found in " + values.getFirst()).containsKey(BODY);
        final List<Map<String, Object>> records = new ArrayList<>();
        records.add(new LinkedHashMap<>(Map.of(BODY, first)));
        DraftMapping.withPairEntries(records, found.get(BODY).entries());
        final Map<String, Object> out = new LinkedHashMap<>(records.getFirst());
        out.remove(BODY);
        return out;
    }

    private static List<String> values(final IntFunction<String> value) {
        return IntStream.range(0, 6).mapToObj(value).toList();
    }

    @Test
    void bracketedAndBracedPairsAreReadAsPairs() {
        // A trace's pairs are read, not the whole body kept as one text.
        assertThat(read(traces(), traces().getFirst())).isEqualTo(Map.of("Remote_ip", "192.0.2.0:5678", "Username",
                "user0", "ICAUUID", "abc-0", "Message", "Launch requested", "sta_server", "sta0.example.com", "type",
                "ica"));
    }

    @Test
    void pairsPartedByEachSeparatorAreRead() {
        final Map<String, Object> expected = Map.of("user", "alice0", "src", "10.0.0.0", "action", "login");
        for (final String separator : List.of(" ", ", ", ";", "|", "&", "\t")) {
            final List<String> values = values(n -> "user=alice" + n + separator + "src=10.0.0." + n + separator
                                                    + "action=login");
            assertThat(read(values, values.getFirst())).as("parted by '" + separator + "'").isEqualTo(expected);
        }
    }

    @Test
    void enclosedPairsOfEveryBracketAreRead() {
        final Map<String, Object> expected = Map.of("user", "alice0", "src", "10.0.0.0", "action", "login");
        for (final String shape : List.of("[%s = %s]", "[%s: %s] ", "[%s=%s] ", "(%s=%s) ", "<%s=%s> ")) {
            final List<String> values = values(n -> String.format(shape, "user", "alice" + n)
                                                    + String.format(shape, "src", "10.0.0." + n)
                                                    + String.format(shape, "action", "login"));
            assertThat(read(values, values.getFirst())).as(shape).isEqualTo(expected);
        }
    }

    @Test
    void aValueRunsToItsSeparatorSpacesAndAll() {
        // CEF extensions as k=v;k=v, a value holding spaces read to its semicolon, not its first space.
        final List<String> values = values(n -> "PanOSSessionStartTime=Nov 20 2026 07:55:1" + n
                                                + " GMT;ad.policyname=Default Deny;ad.vd=root");
        assertThat(read(values, values.getFirst())).isEqualTo(Map.of("PanOSSessionStartTime",
                "Nov 20 2026 07:55:10 GMT", "ad_policyname", "Default Deny", "ad_vd", "root"));
    }

    @Test
    void quotedValuesAreReadToTheirClosingQuote() {
        final List<String> values = values(n -> "user='Alice Smith" + n + "' msg=\"say \\\"hi\\\" " + n
                                                + "\" src=10.0.0." + n);
        assertThat(read(values, values.getFirst())).isEqualTo(Map.of("user", "Alice Smith0", "msg",
                "say \\\"hi\\\" 0", "src", "10.0.0.0"));
    }

    @Test
    void keysKeepTheirSourceSpellingAsFieldAndDataNames() {
        // Keys keep their spelling: SHA256 and Browser_type, never sha256 or browser_type.
        final String text = IntStream.range(0, 6).mapToObj(n -> {
            final Map<String, Object> record = new LinkedHashMap<>();
            record.put("time", "2026-11-20T10:0" + n + ":00Z");
            record.put("host", "gw01");
            record.put(BODY, "SHA256=AB" + n + "CD Browser_type=Firefox SourceIP=10.0.0." + n + " Remote.Port=44" + n);
            return ToolJson.dumps(record);
        }).collect(Collectors.joining("\n"));
        final Map<String, Object> draft = DraftMapping.draft(List.of(text), "Gateway", "Gateway", "Test", null, null,
                null);
        final List<String> extracted = new ArrayList<>();
        JsonValues.maps(mappingOf(draft).get("pairs")).forEach(entry -> extracted.addAll(KeyValuePairs.fromJson(
                entry).fieldNames()));
        assertThat(extracted).contains("SHA256", "Browser_type", "SourceIP", "Remote_Port");
        final List<String> dataNames = new ArrayList<>();
        rules(draft).values().forEach(rule -> dataNames.addAll(dataNames(rule)));
        assertThat(dataNames).contains("SHA256", "Browser_type", "Remote.Port").doesNotContain("sha256",
                "browser_type");
    }

    @Test
    void pairsJoinedByAmpersandsAreReadUrlDecodedAndSaidSo() {
        // A form body's or query string's pairs are URL-encoded, so each is read decoded by default (otherwise
        // alice%40example.org is written as it is).
        final String text = IntStream.range(0, 6).mapToObj(n -> {
            final Map<String, Object> record = new LinkedHashMap<>();
            record.put("time", "2026-11-20T10:0" + n + ":00Z");
            record.put("host", "gw01");
            record.put(BODY, "name=Alice+Smith&email=alice" + n + "%40example.org&comment=see+a%3Db+%26+c");
            return ToolJson.dumps(record);
        }).collect(Collectors.joining("\n"));
        final Map<String, Object> draft = DraftMapping.draft(List.of(text), "Gateway", "Gateway", "Test", null, null,
                null);

        // The pairs entry reading them does it, for each of its keys.
        assertThat(JsonValues.maps(mappingOf(draft).get("pairs"))).containsExactly(Map.of("field", BODY, "style",
                "ampersands", "keys", List.of("name", "email", "comment"), "transform", "url_decode"));
        assertThat(JsonValues.strings(draft.get("notes"))).anyMatch(note -> note.contains("joined by '&'")
                                                                             && note.contains("url_decode")
                                                                             && note.contains("transform none"));
    }

    @Test
    void pairsJoinedOtherwiseAreReadAsWritten() {
        final String text = IntStream.range(0, 6).mapToObj(n -> {
            final Map<String, Object> record = new LinkedHashMap<>();
            record.put("time", "2026-11-20T10:0" + n + ":00Z");
            record.put("host", "gw01");
            record.put(BODY, "user=alice" + n + " url=/p?a=1&b=2 action=allow");
            return ToolJson.dumps(record);
        }).collect(Collectors.joining("\n"));
        final Map<String, Object> draft = DraftMapping.draft(List.of(text), "Gateway", "Gateway", "Test", null, null,
                null);

        rules(draft).values().forEach(rule -> JsonValues.maps(rule.get("fields"))
                .forEach(entry -> assertThat(entry.get("transform")).isNotEqualTo("url_decode")));
        assertThat(JsonValues.maps(mappingOf(draft).get("pairs")))
                .allSatisfy(entry -> assertThat(entry).doesNotContainKey("transform"));
        assertThat(JsonValues.strings(draft.get("notes"))).noneMatch(note -> note.contains("url_decode"));
    }

    @Test
    void keysAndFieldsStartingWithAnUnderscoreAreDataNamedWithoutIt() {
        // Stroom's Elasticsearch indexing drops any key starting with _.
        final String text = IntStream.range(0, 6).mapToObj(n -> {
            final Map<String, Object> record = new LinkedHashMap<>();
            record.put("time", "2026-11-20T10:0" + n + ":00Z");
            record.put("host", "gw01");
            record.put("_index", "logs-" + n);
            record.put(BODY, "Browser_type=Firefox Rule=r" + n);
            return ToolJson.dumps(record);
        }).collect(Collectors.joining("\n"));
        final Map<String, Object> draft = DraftMapping.draft(List.of(text), "Gateway", "Gateway", "Test", null, null,
                null);
        final List<String> dataNames = new ArrayList<>();
        rules(draft).values().forEach(rule -> dataNames.addAll(dataNames(rule)));
        assertThat(dataNames).contains("index", "Browser_type").noneMatch(name -> name.startsWith("_"));
        assertThat(JsonValues.strings(draft.get("notes"))).anyMatch(note -> note.contains("without leading "
                                                                                          + "underscores")
                                                                             && note.contains("'_index' -> 'index'"));
    }

    @Test
    void htmlAttributesAndXmlMarkupInTextAreNoPairs() {
        final Map<String, List<String>> byField = new LinkedHashMap<>();
        byField.put(BODY, values(n -> "<a href=\"https://x/" + n + "\" class=\"link\">open</a> clicked <img "
                                      + "src=\"a.png\" alt=\"x\"/>"));
        assertThat(DraftMapping.pairEntries(byField, Set.of())).isEmpty();
    }

    @Test
    void theTextLeftOverIsSaidAndAFullyReadBodyIsNotMapped() {
        final List<String> values = values(n -> "user=alice" + n + " msg=Launch requested now src=10.0.0." + n);
        final Map<String, List<String>> byField = new LinkedHashMap<>();
        byField.put(BODY, values);
        final DraftMapping.PairEntries pairs = DraftMapping.pairEntries(byField, Set.of()).get(BODY);
        // A run-on value is the model's to read: what's left is said.
        assertThat(pairs.leftover()).contains("requested now");
        assertThat(pairs.coverage()).isLessThan(1.0);
        final Map<String, List<String>> whole = new LinkedHashMap<>();
        whole.put(BODY, values(n -> "user=alice" + n + " src=10.0.0." + n));
        assertThat(DraftMapping.pairEntries(whole, Set.of()).get(BODY).coverage()).isEqualTo(1.0);
    }

    @Test
    void theSampleCheckSaysWhatAFieldsPairsLeaveUnread() {
        // Without a check saying what a text's pairs leave, a run-on value cut at its first space would be in no
        // event.
        final Map<String, Object> draft = DraftMapping.draft(List.of(lines(n -> "user=alice" + n + " msg=Launch "
                                                                                 + "requested now src=10.0.0." + n)),
                "Gateway", "Gateway", "Test", null, null, null);
        final Map<String, Object> mapping = TestDraftMapping.decided(mappingOf(draft));
        final List<Object> records = new ArrayList<>(LocalCheck.sampleRecords(mapping(mapping),
                lines(n -> "user=alice" + n + " msg=Launch requested now src=10.0.0." + n), null).records());
        final Map<String, Object> checked = LocalCheck.checkMapping(mapping(mapping), records);
        assertThat(JsonValues.strings(checked.get("warnings"))).anySatisfy(warning -> assertThat(warning)
                .startsWith("'" + MESSAGE + "': its extractions leave text unread in 6 of 6 sample records")
                .contains("requested now"));
        // A body its pairs read whole has nothing said.
        final Map<String, Object> whole = TestDraftMapping.decided(mappingOf(DraftMapping.draft(List.of(lines(n ->
                "user=alice" + n + " src=10.0.0." + n)), "Gateway", "Gateway", "Test", null, null, null)));
        final List<Object> wholeRecords = new ArrayList<>(LocalCheck.sampleRecords(mapping(whole),
                lines(n -> "user=alice" + n + " src=10.0.0." + n), null).records());
        assertThat(JsonValues.strings(LocalCheck.checkMapping(mapping(whole), wholeRecords).get("warnings")))
                .noneMatch(warning -> warning.contains("leave text unread"));
    }

    @Test
    void theSampleCheckReadsAKeyGivenAgainAsThatTimesPairOnly() {
        // A key given twice (uid, uid_2): the text between the two times is the other
        // entries' to read, not the second time's, so words there are still said.
        final IntFunction<String> body = n -> "uid=" + n + " user=alice" + n + " was here uid=0 src=10.0.0." + n;
        final Map<String, Object> mapping = TestDraftMapping.decided(mappingOf(DraftMapping.draft(
                List.of(lines(body)), "Gateway", "Gateway", "Test", null, null, null)));
        assertThat(JsonValues.maps(mapping.get("pairs"))).anySatisfy(entry -> assertThat(KeyValuePairs.fromJson(
                entry).fieldNames()).contains("uid_2"));
        final List<Object> records = new ArrayList<>(LocalCheck.sampleRecords(mapping(mapping), lines(body), null)
                .records());

        assertThat(JsonValues.strings(LocalCheck.checkMapping(mapping(mapping), records).get("warnings")))
                .anySatisfy(warning -> assertThat(warning).contains("leave text unread in 6 of 6 sample records",
                        "was here"));
    }

    @Test
    @Timeout(value = 10, threadMode = Timeout.ThreadMode.SEPARATE_THREAD)
    void aKeyGivenDozensOfTimesIsDraftedPromptly() {
        // Checking the later times of a key given dozens of times, each by a regex trying every way of choosing the
        // times before it, can hang a catalogue call for over an hour. A text's pairs are read in one pass, so the
        // draft returns promptly.
        final Map<String, List<String>> byField = new LinkedHashMap<>();
        byField.put(BODY, List.of(unreadLaterTimes(24), unreadLaterTimes(24)));
        assertThatCode(() -> DraftMapping.pairEntries(byField, Set.of())).doesNotThrowAnyException();
    }

    // A text giving Elapsed the given number of times, dashed in brackets a line each: the first is read by its
    // regex, the later ones only by the scanner (each ends at its bracket, where the regex reads on to the line's
    // end), so a later time's regex tries every way of choosing the earlier times before it gives up.
    private static String unreadLaterTimes(final int times) {
        final StringBuilder text = new StringBuilder("[x 1 - Elapsed 1ms - z 1] Note: a, Seen: b\n");
        for (int i = 2; i <= times; i++) {
            text.append("[x ").append(i).append(" - y ").append(i).append(" - Elapsed ").append(i)
                    .append("ms] Note: ").append(i).append(", Seen: ").append(i).append('\n');
        }
        return text.append("end of alert").toString();
    }

    @Test
    void recordsWithoutTheTextHaveNothingLeftUnread() {
        // Records of another source type lack the text a pairs entry reads, and the check must not fail on them.
        final String text = lines(n -> "user=alice" + n + " msg=Launch requested now src=10.0.0." + n) + "\n"
                            + "{\"time\": \"2026-11-20T10:09:00Z\", \"host\": \"gw9\"}";
        final Map<String, Object> mapping = TestDraftMapping.decided(mappingOf(DraftMapping.draft(List.of(text),
                "Gateway", "Gateway", "Test", null, null, null)));
        final List<Object> records = new ArrayList<>(LocalCheck.sampleRecords(mapping(mapping), text, null)
                .records());
        assertThat(JsonValues.strings(LocalCheck.checkMapping(mapping(mapping), records).get("warnings")))
                .anySatisfy(warning -> assertThat(warning).contains("leave text unread in 6 of 6 sample records"));
    }

    @Test
    void wordColonValueItemsInATextHeldAsTextAreSaidAndNotMapped() {
        // A case management feed's audit messages: one pair (the phrase) is fewer than a text of pairs
        // needs, so the message is text; its items, read by no pairs entry, are said, and nothing new is mapped.
        final Map<String, Object> draft = DraftMapping.draft(List.of(lines(n -> "Case is Viewed: ViewedBy:u" + n
                                                                                 + "@example.com, CaseID:T-" + n
                                                                                 + ", CaseType:Enquiry")),
                "Cases", "Cases", "Test", null, null, null);

        assertThat(JsonValues.strings(draft.get("notes"))).anySatisfy(note -> assertThat(note)
                .startsWith("'" + MESSAGE + "' holds items written word:value, no space after the colon, in 6 of 6 "
                            + "values (e.g. 'ViewedBy:u0@example.com, CaseID:T-0, CaseType:Enquiry')")
                .endsWith("Read them through extract if they're wanted."));
        assertThat(mappingOf(draft)).doesNotContainKey("pairs");
    }

    @Test
    void wordColonValueItemsInAPairsValueAreSaidLeftOverByTheDraftAndTheSampleCheck() {
        final IntFunction<String> body = n -> "user=alice" + n + " src=10.0.0." + n + " Note: ViewedBy:u" + n
                                              + ", CaseID:T-" + n;
        final Map<String, Object> draft = DraftMapping.draft(List.of(lines(body)), "Gateway", "Gateway", "Test", null,
                null, null);
        assertThat(JsonValues.strings(draft.get("notes"))).anySatisfy(note -> assertThat(note)
                .contains("Its pairs leave text unread in 6 values").contains("ViewedBy:u0, CaseID:T-0"));
        final Map<String, Object> mapping = TestDraftMapping.decided(mappingOf(draft));
        final List<Object> records = new ArrayList<>(LocalCheck.sampleRecords(mapping(mapping), lines(body), null)
                .records());
        assertThat(JsonValues.strings(LocalCheck.checkMapping(mapping(mapping), records).get("warnings")))
                .anySatisfy(warning -> assertThat(warning).contains("leave text unread in 6 of 6 sample records")
                        .contains("ViewedBy:u0, CaseID:T-0"));
    }

    // NetScaler messages of the shapes a survey of one sample showed: a header every message starts with, two common
    // kinds of record, then a login listing its groups and a failed login, each once, and two traces with a braced
    // tail.
    private static String netScalerLines() {
        final List<String> messages = new ArrayList<>();
        for (int n = 0; n < 8; n++) {
            messages.add("default SSLVPN LOGIN 3742" + n + " 0 : Context u" + n + "@192.0.2." + n + " - SessionId: " + n
                         + "- User u" + n + " - Client_ip 192.0.2." + n + " - Nat_ip \"Mapped Ip\" - Vserver "
                         + "203.0.113.10:443");
            messages.add("default SSLVPN TCPCONNSTAT 5868" + n + " 0 : Context u" + n + "@192.0.2." + n
                         + " - SessionId: " + n + "- User u" + n + " - Client_ip 192.0.2." + n
                         + " - Nat_ip \"Mapped Ip\" - Vserver 203.0.113.10:443 - Source 10.3.15." + n
                         + ":61341 - Destination 10.2.15.215:445 - Total_bytes_send 89403" + n + " - Access Allowed");
        }
        messages.add("default SSLVPN LOGIN 38309 0 : Context ivo@192.0.2.110 - SessionId: 980- User ivo"
                     + " - Client_ip 192.0.2.110 - Nat_ip \"Mapped Ip\" - Vserver 203.0.113.10:443"
                     + " - Browser_type \"CitrixReceiver/24.9.0 Windows/10.0\" - SSLVPN_client_type ClientlessAccess"
                     + " - Group(s) \"N/A\"");
        messages.add("default AAA LOGIN_FAILED 69765 0 : User ivo - Client_ip 203.0.113.107"
                     + " - Failure_reason \"User does not exist\""
                     + " - Browser Mozilla/5.0 (Macintosh; Intel Mac OS X 14_6) Safari/605.1.15");
        for (int n = 0; n < 2; n++) {
            messages.add("default SSLVPN Message 6486" + n + " 0 :  \"ns_vpn_csg.c:2214 [TECHSUPPORT][SSO]"
                         + "[Remote ip = 198.51.100.17" + n + ":49504][Username = dee" + n + "] [ICAUUID=f1d78c78-" + n
                         + "] Message = SSO credentials sent to backend"
                         + " {backend=https://storefront1.corp.example.org/Citrix/StoreWeb,method=form}\"");
        }
        return IntStream.range(0, messages.size()).mapToObj(n -> {
            final Map<String, Object> record = new LinkedHashMap<>();
            record.put("time", "2026-11-20T10:" + (10 + n) + ":00Z");
            record.put("host", "ns01");
            record.put(MESSAGE, messages.get(n));
            return ToolJson.dumps(record);
        }).collect(Collectors.joining("\n"));
    }

    @Test
    void theDraftNamesTheKeysOnlyOneRecordShowsAndExamplesTheTextLeftByEachKindOfRecord() {
        // Keys a rare kind of record gives once are left out of the pairs entries: said by name, or the model never
        // learns of them. The unread examples aren't all the header every record leaves.
        final Map<String, Object> draft = DraftMapping.draft(List.of(netScalerLines()), "Gateway", "Gateway", "Test",
                null, null, null);
        final String note = JsonValues.strings(draft.get("notes")).stream()
                .filter(text -> text.startsWith("'" + MESSAGE + "' holds key/value pairs"))
                .findFirst()
                .orElseThrow();

        assertThat(note).contains("Left out as only one record shows them: 'Browser_type', 'SSLVPN_client_type', "
                                  + "'Group(s)', 'Failure_reason', 'Browser'; add them the same way if they're "
                                  + "wanted.");
        // The trace's text beside the headers, not a stray quote.
        assertThat(note).contains("e.g. 'default SSLVPN LOGIN 37420 0', 'default SSLVPN TCPCONNSTAT 58680 0', "
                                  + "'\"ns_vpn_csg.c:2214', 'TECHSUPPORT', 'SSO':");
    }

    @Test
    void theKeysLeftOutAreNamedOnceAndCapped() {
        final Map<String, Object> draft = DraftMapping.draft(List.of(lines(n -> "user=alice" + n + " src=10.0.0." + n
                                                                                 + " k" + n + "a=1 k" + n + "b=2")),
                "Gateway", "Gateway", "Test", null, null, null);

        assertThat(JsonValues.strings(draft.get("notes"))).anySatisfy(note -> assertThat(note)
                .endsWith("Left out as only one record shows them: 'k0a', 'k0b', 'k1a', 'k1b', 'k2a', 'k2b', 'k3a', "
                          + "'k3b' (4 more); add them the same way if they're wanted."));
    }

    @Test
    void aTextWithNoKeyLeftOutSaysNothingOfOne() {
        final Map<String, Object> draft = DraftMapping.draft(List.of(lines(n -> "user=alice" + n + " src=10.0.0." + n)),
                "Gateway", "Gateway", "Test", null, null, null);

        assertThat(JsonValues.strings(draft.get("notes"))).anySatisfy(note -> assertThat(note)
                        .startsWith("'" + MESSAGE + "' holds key/value pairs"))
                .noneSatisfy(note -> assertThat(note).contains("only one record shows"));
    }

    @Test
    void theSampleChecksUnreadExamplesComeFromEachKindOfRecord() {
        // Not only the header every record leaves: the keys a rare login and a failed one give once are named too.
        final String text = netScalerLines();
        final Map<String, Object> mapping = TestDraftMapping.decided(mappingOf(DraftMapping.draft(List.of(text),
                "Gateway", "Gateway", "Test", null, null, null)));
        final List<Object> records = new ArrayList<>(LocalCheck.sampleRecords(mapping(mapping), text, null)
                .records());

        assertThat(JsonValues.strings(LocalCheck.checkMapping(mapping(mapping), records).get("warnings")))
                .anySatisfy(warning -> assertThat(warning)
                        .contains("leave text unread in 20 of 20 sample records", "'default SSLVPN LOGIN 37420 0'",
                                "'Browser_type ", "'Failure_reason "));
    }

    // JSON lines, each with a message holding the text the function gives.
    private static String lines(final IntFunction<String> message) {
        return IntStream.range(0, 6).mapToObj(n -> {
            final Map<String, Object> record = new LinkedHashMap<>();
            record.put("time", "2026-11-20T10:0" + n + ":00Z");
            record.put("host", "gw" + n);
            record.put(MESSAGE, message.apply(n));
            return ToolJson.dumps(record);
        }).collect(Collectors.joining("\n"));
    }

    // The fields the draft writes to Description, in common and the rules.
    private static List<Object> described(final Map<String, Object> draft) {
        final List<Object> out = new ArrayList<>();
        final Map<String, Object> mapping = mappingOf(draft);
        JsonValues.maps(mapping.get("common")).stream().filter(c -> DESCRIPTION.equals(c.get("path")))
                .forEach(c -> out.add(c.get("field")));
        JsonValues.maps(mapping.get("events")).forEach(rule -> JsonValues.maps(rule.get("fields")).stream()
                .filter(c -> DESCRIPTION.equals(c.get("path"))).forEach(c -> out.add(c.get("field"))));
        return out;
    }

    @Test
    void jsonAfterWordsIsReadOutAndItsWordsAreTheDescription() {
        // A message of words then JSON (as NetScaler writes) is not written whole to Description, its JSON never
        // read.
        final String text = lines(n -> "Session launched {\"user\":\"u" + n + "\",\"src\":\"10.0.0." + n
                                       + "\",\"app\":\"Desktop " + n + "\"}");
        assertThat(SampleProfiler.valueType("Session launched {\"user\":\"u1\"}"))
                .isEqualTo("embedded json after prefix");
        final Map<String, Object> draft = DraftMapping.draft(List.of(text), "Gateway", "Gateway", "Test", null, null,
                null);
        final Map<String, Object> mapping = mappingOf(draft);
        assertThat(JsonValues.strings(mapping.get("json_fields"))).as("notes: " + notes(draft))
                .contains(MESSAGE + ".json");
        assertThat(described(draft)).containsExactly(MESSAGE + ".text").doesNotContain(MESSAGE);
    }

    @Test
    void aBodyWhosePairsReadItAllHasNoRawTextDescription() {
        final Map<String, Object> draft = DraftMapping.draft(List.of(lines(n -> "user=alice" + n + " src=10.0.0." + n
                                                                                 + " action=login")), "Gateway",
                "Gateway", "Test", null, null, null);
        assertThat(described(draft)).doesNotContain(MESSAGE);
    }

    @Test
    void theProseBeforeABodysPairsIsTheDescriptionNotTheWholeBody() {
        final Map<String, Object> draft = DraftMapping.draft(List.of(lines(n -> "User alice" + n + " logged in from "
                                                                                 + "the north gate src=10.0.0." + n
                                                                                 + " action=login")), "Gateway",
                "Gateway", "Test", null, null, null);
        assertThat(described(draft)).containsExactly(MESSAGE + ".text");
        final XsltGenerator.Generated generated = TestDraftMapping.generate(mappingOf(draft), SCHEMA, "4.1.0");
        assertThat(generated.problems()).noneMatch(problem -> problem.contains(MESSAGE));
        assertThat(generated.warnings()).noneMatch(warning -> warning.contains("'" + MESSAGE + "'"));
    }

    @Test
    void theProseRegexNeverMatchesAnEmptyTextAndReadsTheWordsBeforeTheFirstPair() {
        // A prose regex whose every part is optional matches an empty text, which the XSLT's analyze-string()
        // refuses for every record it reads (a fatal error in Stroom).
        final Map<String, Object> draft = DraftMapping.draft(List.of(lines(n -> "User alice" + n + " logged in from "
                                                                                 + "the north gate src=10.0.0." + n
                                                                                 + " action=login")), "Gateway",
                "Gateway", "Test", null, null, null);
        final List<Map<String, Object>> extracts = JsonValues.maps(mappingOf(draft).get("extract"));
        assertThat(extracts).isNotEmpty().allSatisfy(extract -> assertThat(XPathRegex.matchesEmpty(
                (String) extract.get("regex"), (String) extract.get("flags"))).as(String.valueOf(extract)).isFalse());

        final Pattern prose = Pattern.compile(DraftMapping.proseRegex(List.of("src", "user")), Pattern.DOTALL);
        assertThat(prose.matcher("").find()).isFalse();
        assertThat(firstGroup(prose, "logged in from the gate src=10.0.0.1 action=login"))
                .isEqualTo("logged in from the gate");
        assertThat(firstGroup(prose, "[ok] (user=pat)")).isEqualTo("[ok]");
        assertThat(firstGroup(prose, "no pairs here")).isEqualTo("no pairs here");
        // A text starting with a pair has no prose.
        assertThat(firstGroup(prose, "user=pat src=10.0.0.1")).isNull();
        assertThat(firstGroup(prose, "  src: 10.0.0.1")).isNull();
    }

    // The regex's first group in a text, as the XSLT's analyze-string() reads it (the first match); null if none.
    private static String firstGroup(final Pattern regex, final String text) {
        final Matcher matcher = regex.matcher(text);
        return matcher.find()
                ? matcher.group(1)
                : null;
    }

    @Test
    void aLongMultiLineRenderingIsNoDescriptionAndAShortOneLineOneIs() {
        // A short one-line rendering (Log Analytics' Activity) kept as Description, a long multi-line
        // one (Windows' rendered Message) left out.
        final Map<String, Object> shortOne = DraftMapping.draft(List.of(lines(n -> "4624 - An account was "
                                                                                    + "successfully logged on " + n)),
                "Gateway", "Gateway", "Test", null, null, null);
        assertThat(described(shortOne)).containsExactly(MESSAGE);
        final String rendering = "An account was successfully logged on.\n\nSubject:\n\tSecurity ID:\t\tS-1-5-18\n"
                                 + "\tAccount Name:\t\tDC01$\n\tAccount Domain:\t\tCORP\n\tLogon ID:\t\t0x3E7";
        final Map<String, Object> longOne = DraftMapping.draft(List.of(lines(n -> rendering + n + "\n\nLogon "
                                                                                   + "Information:\n\tLogon Type:\t\t"
                                                                                   + "3\n\tRestricted Admin Mode:\t-"
                                                                                   + "\n\tVirtual Account:\t\tNo\n")),
                "Gateway", "Gateway", "Test", null, null, null);
        assertThat(described(longOne)).doesNotContain(MESSAGE);
    }
}

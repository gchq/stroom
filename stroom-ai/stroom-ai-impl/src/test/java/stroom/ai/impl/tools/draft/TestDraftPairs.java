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

/// The draft's reading of the key/value pairs and structure a text field holds, through the one pair reader
/// (2026-12-01, root cause B; the 1201E probe of each reader's disagreements, eval cases 136 and 140): brackets and
/// braces enclose pairs, keys keep their spelling (decision 11), JSON after words is read, and the text itself is
/// never written whole beside its parts, only the prose left over (decision 15).
class TestDraftPairs extends DraftFixtures {

    private static final String BODY = "body";
    private static final String MESSAGE = "message";
    private static final String DESCRIPTION = "EventDetail/Description";

    // A NetScaler trace's body: bracketed [key = value] and [KEY=value] tags, "Message = text" to a brace, and
    // {k=v,k=v} braces (eval case 136).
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
        // Note 9 (2026-12-01): none of a trace's pairs were read, the whole body kept as one text.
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
        // Eval case 136: CEF extensions as k=v;k=v, a value holding spaces read to its semicolon, not its first space.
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
        // Decided by the user 2026-12-01 (decision 11): SHA256 and Browser_type, never sha256 or browser_type.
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
        // Decided by the user 2026-12-03: a form body's or query string's pairs are URL-encoded, so each is read
        // decoded by default (found: alice%40example.org written as it is).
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
        // Decided by the user 2026-12-02: Stroom's Elasticsearch indexing drops any key starting with _.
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
        // Root cause B (2026-12-01): no check said what a text's pairs left, so a run-on value cut at its first
        // space was in no event.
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
        // A key given twice (decided by the user 2026-12-02: uid, uid_2): the text between the two times is the other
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
        // Seen 2026-12-08: a catalogue call hung for over an hour checking the later times of a key given dozens of
        // times, each by a regex trying every way of choosing the times before it. A text's pairs are now read in
        // one pass (decided by the user 2026-12-08), so the draft returns promptly.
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
        // Seen in eval case 136: records of another source type lack the text a pairs entry reads, and the check
        // failed on them.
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
        // A case management feed's audit messages (2026-12-09): one pair (the phrase) is fewer than a text of pairs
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
        // Note 3 (2026-12-01, NetScaler): a message of words then JSON was written whole to Description, its JSON
        // never read.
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
        // Seen in TestE2eMixedLines: every part of the prose regex was optional, so it matched an empty text, which
        // the XSLT's analyze-string() refuses for every record it reads (a fatal error in Stroom).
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
        // Decision 15: a short one-line rendering (Log Analytics' Activity) kept as Description, a long multi-line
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

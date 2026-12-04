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

import stroom.ai.impl.tools.sample.ToolJson;

import net.sf.saxon.s9api.Processor;
import net.sf.saxon.s9api.QName;
import net.sf.saxon.s9api.SaxonApiException;
import net.sf.saxon.s9api.XPathCompiler;
import net.sf.saxon.s9api.XPathSelector;
import net.sf.saxon.s9api.XdmAtomicValue;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Collectors;
import java.util.stream.Stream;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/// A mapping's pairs entry: a text field's key/value pairs, each key a field, written once for many keys. Seen in
/// testing: a Fortigate draft carried its body's 60 keys as 60 extract entries, a regex each, in a mapping of 50 KB
/// the agent had to send whole.
class TestPairs extends GenerationFixtures {

    private static final Map<String, Object> DRAFTS = json(resource("drafts.json"));

    static Stream<Arguments> stylesAndKeys() {
        return Pairs.STYLES.stream().flatMap(style -> Stream.of("srcip", "dst.port", "Source IP", "Item Id",
                        "Group(s)")
                .map(key -> Arguments.of(style, key)));
    }

    @ParameterizedTest
    @MethodSource("stylesAndKeys")
    void aPairsRegexIsReadBackAsItsStyleAndKey(final String style, final String key) {
        assertThat(Pairs.pairOf(Pairs.pairRegex(style, key))).contains(new Pairs.StyleAndKey(style, key));
    }

    @Test
    void aValueOfPairsJoinedByAmpersandsIsUrlDecodedAsStroomsDecodeUrlReadsIt() {
        assertThat(Pairs.urlDecoded("Alice+Smith")).isEqualTo("Alice Smith");
        assertThat(Pairs.urlDecoded("alice%40example.org")).isEqualTo("alice@example.org");
        assertThat(Pairs.urlDecoded("see+a%3Db+%26+c")).isEqualTo("see a=b & c");
        assertThat(Pairs.urlDecoded("caf%C3%A9")).isEqualTo("café");
        assertThat(Pairs.urlDecoded("plain")).isEqualTo("plain");
        assertThat(Pairs.urlDecoded("")).isEmpty();
        assertThat(Pairs.urlDecoded(null)).isNull();
        // A % decode-url can't read is left as written, + and all.
        assertThat(Pairs.urlDecoded("100%")).isEqualTo("100%");
        assertThat(Pairs.urlDecoded("100%+off")).isEqualTo("100%+off");
        assertThat(Pairs.urlDecoded("a%4")).isEqualTo("a%4");
        assertThat(Pairs.urlDecoded("a%zz")).isEqualTo("a%zz");
    }

    @Test
    void aRegexReadingPairsJoinedByAmpersandsIsKnown() {
        assertThat(Pairs.readsAmpersands(Pairs.pairRegex("ampersands", "email"))).isTrue();
        assertThat(Pairs.readsAmpersands(Pairs.occurrenceRegex("ampersands", "email", 2))).isTrue();
        assertThat(Pairs.readsAmpersands(Pairs.pairRegex("equals", "email"))).isFalse();
        assertThat(Pairs.readsAmpersands(Pairs.pairRegex("pipes", "email"))).isFalse();
        assertThat(Pairs.readsAmpersands("^(\\S+)$")).isFalse();
        assertThat(Pairs.readsAmpersands(null)).isFalse();
    }

    @Test
    void aKeysNameHasNoUnderscoreAtEitherEnd() {
        assertThat(Pairs.keyName("_type")).isEqualTo("type");
        assertThat(Pairs.keyName("__src ip_")).isEqualTo("src_ip");
        assertThat(Pairs.keyName("_")).isEqualTo(DataNames.UNNAMED);
    }

    @Test
    void aRegexOfAnotherShapeIsNoPair() {
        assertThat(Pairs.pairOf("^(\\S+) (\\S+)$")).isEmpty();
        assertThat(Pairs.pairOf(Pairs.pairRegex("equals", "srcip") + "x")).isEmpty();
    }

    // The kv mapping, without its extract entries, with the overrides.
    @SuppressWarnings("unchecked")
    private static Map<String, Object> mapping(final Object... overrides) {
        final Map<String, Object> mapping = new LinkedHashMap<>((Map<String, Object>) DRAFTS.get("kv"));
        mapping.put("extract", List.of());
        mapping.putAll(with(overrides));
        return mapping;
    }

    @Test
    void pairsBecomeAnExtractEntryAKey() {
        final TranslationMapping m = TranslationMapping.fromJson(mapping("pairs", json("""
                [{"field": "body", "style": "quoted", "keys": ["type", "user"]},
                 {"field": "body", "style": "equals", "keys": ["srcip", "Source IP"], "names": {"srcip": "source"}}]
                """)));
        assertThat(m.pairs()).isEmpty();
        assertThat(m.extract()).extracting(e -> List.of(e.field(), e.regex(), e.names())).containsExactly(
                List.of("body", Pairs.pairRegex("quoted", "type"), List.of("type")),
                List.of("body", Pairs.pairRegex("quoted", "user"), List.of("user")),
                List.of("body", Pairs.pairRegex("equals", "srcip"), List.of("source")),
                List.of("body", Pairs.pairRegex("equals", "Source IP"), List.of("Source_IP")));
    }

    @Test
    void pairsInATextAnExtractionGivesAreReadAfterIt() {
        final TranslationMapping m = TranslationMapping.fromJson(mapping("extract", json("""
                [{"field": "msg", "regex": "^(\\\\S+) (.*)$", "names": ["host", "rest"]}]"""), "pairs", json("""
                [{"field": "rest", "style": "equals", "keys": ["user"]},
                 {"field": "body", "style": "equals", "keys": ["a"]}]""")));
        assertThat(m.extract()).extracting(Extraction::names)
                .containsExactly(List.of("a"), List.of("host", "rest"), List.of("user"));
    }

    @Test
    void namesForKeysItLacksAreRefused() {
        assertThatThrownBy(() -> TranslationMapping.fromJson(mapping("pairs", json("""
                [{"field": "body", "style": "equals", "keys": ["a"], "names": {"other": "x"}}]"""))))
                .isInstanceOf(MappingValidationException.class)
                .hasMessageContaining("pairs names ['other'], which aren't among its keys");
    }

    @Test
    @SuppressWarnings("unchecked")
    void theDraftFoldsItsKeyValueExtractsIntoPairsAndMeansTheSame() {
        final Map<String, Object> drafted = MappingCompaction.compactRules((Map<String, Object>) DRAFTS.get(
                "fortigate"));
        assertThat(ToolJson.dumps(drafted)).isEqualTo(ToolJson.dumps(DRAFTS.get("fortigate_compact_rules")));
        final Map<String, Object> folded = MappingCompaction.compactPairs(drafted);
        assertThat(folded).doesNotContainKey("extract");
        final List<Map<String, Object>> pairs = (List<Map<String, Object>>) folded.get("pairs");
        assertThat(pairs.stream().map(p -> p.get("style")).collect(Collectors.toSet()))
                .isEqualTo(Set.of("quoted", "equals"));
        final List<String> keys = new ArrayList<>();
        pairs.forEach(p -> ((List<String>) p.get("keys")).forEach(keys::add));
        final List<String> expected = ((List<Map<String, Object>>) drafted.get("extract")).stream()
                .map(e -> Pairs.keyName(Pairs.pairOf((String) e.get("regex")).orElseThrow().key()))
                .sorted()
                .toList();
        assertThat(keys.stream().sorted().toList()).isEqualTo(expected);
        assertThat(ToolJson.dumps(pairs).length()).isLessThan(ToolJson.dumps(drafted.get("extract")).length() / 3);
        assertThat(entries(folded)).isEqualTo(entries(drafted));
    }

    private static List<String> entries(final Map<String, Object> mapping) {
        return TranslationMapping.fromJson(mapping).extract().stream()
                .map(e -> ToolJson.dumpsCompact(e.toJson(DumpMode.ALL)))
                .sorted()
                .toList();
    }

    @Test
    void extractEntriesOfOtherShapesStayAsWritten() {
        final Map<String, Object> own = json("{\"field\": \"msg\", \"regex\": \"^(\\\\S+) (.*)$\", \"names\": "
                                             + "[\"host\", \"rest\"]}");
        final Map<String, Object> readsDerived = Map.of("field", "rest", "regex", Pairs.pairRegex("equals", "user"),
                "names", List.of("user"));
        final Map<String, Object> flagged = Map.of("field", "body", "regex", Pairs.pairRegex("equals", "a"), "names",
                List.of("a"), "flags", "i");
        final Map<String, Object> paired = Map.of("field", "body", "regex", Pairs.pairRegex("equals", "b"), "names",
                List.of("bee"));
        final Map<String, Object> folded = MappingCompaction.compactPairs(Map.of("extract", List.of(own, readsDerived,
                flagged, paired)));
        assertThat(folded.get("extract")).isEqualTo(List.of(own, readsDerived, flagged));
        assertThat(folded.get("pairs")).isEqualTo(List.of(Map.of("field", "body", "style", "equals", "keys",
                List.of("b"), "names", Map.of("b", "bee"))));
    }

    @Test
    void pairsSentAsChangesReplaceTheKeptMappingsEntriesForTheirKeys() {
        // Seen in eval case 140: the kept mapping holds pairs as extract entries, a key each, so changes.pairs naming
        // the same keys again (over a text another extraction gives) were refused: "'devname' is the name of two
        // extracted fields", five calls running.
        final Map<String, Object> kept = TranslationMapping.fromJson(mapping("extract", json("""
                [{"field": "msg", "regex": "^(\\\\S+) (.*)$", "names": ["host", "rest"]}]"""), "pairs", json("""
                [{"field": "rest", "style": "quoted", "keys": ["devname", "user"]},
                 {"field": "body", "style": "equals", "keys": ["a"]}]"""))).toJson(DumpMode.COMPACT);
        assertThat(kept).doesNotContainKey("pairs");

        final MappingChanges.Applied applied = MappingChanges.applyChanges(kept, json("""
                {"pairs": [{"field": "rest", "style": "equals", "keys": ["devname", "user"],
                            "names": {"user": "account"}}]}"""));

        final TranslationMapping merged = TranslationMapping.fromJson(applied.merged());
        assertThat(merged.extract()).extracting(e -> List.of(e.field(), e.regex(), e.names())).containsExactly(
                List.of("body", Pairs.pairRegex("equals", "a"), List.of("a")),
                List.of("msg", "^(\\S+) (.*)$", List.of("host", "rest")),
                List.of("rest", Pairs.pairRegex("equals", "devname"), List.of("devname")),
                List.of("rest", Pairs.pairRegex("equals", "user"), List.of("account")));
        assertThat(XsltGenerator.generate(merged, SCHEMA, "4.1.0").problems())
                .noneMatch(problem -> problem.contains("is the name of two extracted fields"));
        assertThat(applied.done()).anyMatch(done -> done.contains("'rest'") && done.contains("devname"));
    }

    @Test
    void pairsSentAsChangesLeaveAnEntryOfAnotherShapeOfTheSameNameToBeRefused() {
        // Only an entry reading the same key of the same text as a pairs entry is the pairs entry's own: one of
        // another shape giving the same name is still two fields of one name.
        final Map<String, Object> kept = mapping("extract", json("""
                [{"field": "body", "regex": "^user (\\\\S+)", "names": ["user"]}]"""));

        final MappingChanges.Applied applied = MappingChanges.applyChanges(kept, json("""
                {"pairs": [{"field": "body", "style": "equals", "keys": ["user"]}]}"""));

        assertThat(XsltGenerator.generate(TranslationMapping.fromJson(applied.merged()), SCHEMA, "4.1.0")
                .problems()).contains("extract: 'user' is the name of two extracted fields");
    }

    @Test
    void dashedPairsAreReadByTheXsltAsTheDraftReadsThem() throws SaxonApiException {
        // A gateway's "Key value - Key value" bodies (seen in chat 163): the XSLT's analyze-string, which has no
        // lookahead, reads each key's value as the draft's Java regex does.
        // A quoted value is read to its closing quote, a spaced dash inside it kept (dashed_quoted).
        final String text = "Context grace@203.0.113.9 - SessionId: 2639 - User grace - Nat_ip \"Mapped Ip\" - "
                            + "LogoutMethod \"IdleTimeout\" - Group(s) \"Staff - North\" - Duration 00:10:02";
        final Map<String, String> expected = Map.of("Context", "grace@203.0.113.9", "SessionId", "2639", "User",
                "grace", "Nat_ip", "Mapped Ip", "LogoutMethod", "IdleTimeout", "Group(s)", "Staff - North",
                "Duration", "00:10:02");
        final XPathCompiler xpath = new Processor(false).newXPathCompiler();
        xpath.declareVariable(new QName("text"));
        xpath.declareVariable(new QName("regex"));
        for (final Map.Entry<String, String> key : expected.entrySet()) {
            final String regex = Pairs.pairRegex(key.getValue().equals("Mapped Ip") || key.getValue().startsWith("Idle")
                                                 || key.getValue().startsWith("Staff")
                    ? "dashed_quoted"
                    : "dashed", key.getKey());
            final Matcher java = Pattern.compile(regex).matcher(text);
            assertThat(java.find()).as(key.getKey()).isTrue();
            assertThat(java.group(1)).as(key.getKey()).isEqualTo(key.getValue());
            final XPathSelector selector = xpath.compile(
                    "string((analyze-string($text, $regex)//*:group[@nr = 1])[1])").load();
            selector.setVariable(new QName("text"), new XdmAtomicValue(text));
            selector.setVariable(new QName("regex"), new XdmAtomicValue(regex));
            assertThat(selector.evaluateSingle().getStringValue()).as(key.getKey()).isEqualTo(key.getValue());
        }
    }

    @Test
    void aTracesBracketedAndBracedPairsAreReadByTheirStylesInJavaAndTheXslt() throws SaxonApiException {
        // Eval case 136 (2026-12-01): its reference's spaced_equals pairs over a NetScaler trace's brackets read
        // nothing (the key after a '[' wasn't read), so the catalogue gate refused "no record has the field
        // ts_username"; and equals ran a value on into its closing brace or bracket.
        final String text = "[Remote ip = 192.0.2.172:14369][Username = fay.lindqvist] [ICAUUID=65cddec0-0966] Message"
                            + " = SSO credentials sent to backend {backend=https://storefront1.corp.example.org/"
                            + "Citrix/StoreWeb,method=form}";
        final Map<List<String>, String> expected = new LinkedHashMap<>();
        expected.put(List.of(Pairs.SPACED_EQUALS, "Remote ip"), "192.0.2.172:14369");
        expected.put(List.of(Pairs.SPACED_EQUALS, "Username"), "fay.lindqvist");
        expected.put(List.of(Pairs.SPACED_EQUALS, "Message"), "SSO credentials sent to backend");
        expected.put(List.of(Pairs.EQUALS, "ICAUUID"), "65cddec0-0966");
        expected.put(List.of(Pairs.EQUALS, "backend"), "https://storefront1.corp.example.org/Citrix/StoreWeb");
        expected.put(List.of(Pairs.EQUALS, "method"), "form");
        final XPathCompiler xpath = new Processor(false).newXPathCompiler();
        xpath.declareVariable(new QName("text"));
        xpath.declareVariable(new QName("regex"));
        final XPathSelector selector = xpath.compile(
                "string((analyze-string($text, $regex)//*:group[@nr = 1])[1])").load();
        for (final Map.Entry<List<String>, String> pair : expected.entrySet()) {
            final String regex = Pairs.pairRegex(pair.getKey().getFirst(), pair.getKey().getLast());
            final Matcher java = Pattern.compile(regex).matcher(text);
            assertThat(java.find()).as(pair.getKey().toString()).isTrue();
            assertThat(java.group(1)).as(pair.getKey().toString()).isEqualTo(pair.getValue());
            selector.setVariable(new QName("text"), new XdmAtomicValue(text));
            selector.setVariable(new QName("regex"), new XdmAtomicValue(regex));
            assertThat(selector.evaluateSingle().getStringValue()).as(pair.getKey() + " in XPath")
                    .isEqualTo(pair.getValue());
        }
    }

    @Test
    void keysAreNamedAsTheTextSpellsThem() {
        // Decided by the user 2026-12-01 (decision 11): never lower-cased.
        assertThat(Pairs.keyName("SHA256")).isEqualTo("SHA256");
        assertThat(Pairs.keyName("Browser_type")).isEqualTo("Browser_type");
        assertThat(Pairs.keyName("Source IP")).isEqualTo("Source_IP");
        assertThat(Pairs.keyName("Group(s)")).isEqualTo("Group_s");
        assertThat(Pairs.keyName("sta-server")).isEqualTo("sta_server");
    }

    @Test
    void theXsltFromPairsIsTheXsltFromTheirExtractEntries() {
        final TranslationMapping withPairs = TranslationMapping.fromJson(mapping("pairs", json("""
                [{"field": "body", "style": "quoted", "keys": ["user"]}]""")));
        final TranslationMapping asExtract = TranslationMapping.fromJson(mapping("extract", List.of(Map.of(
                "field", "body", "regex", Pairs.pairRegex("quoted", "user"), "names", List.of("user")))));
        final XsltGenerator.Generated a = XsltGenerator.generate(withPairs, SCHEMA, "4.1.0");
        final XsltGenerator.Generated b = XsltGenerator.generate(asExtract, SCHEMA, "4.1.0");
        assertThat(a.ok()).as(String.valueOf(a.problems())).isTrue();
        assertThat(a.xslt()).isEqualTo(b.xslt());
    }
}

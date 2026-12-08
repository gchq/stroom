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

import stroom.ai.impl.tools.draft.LocalCheck;

import org.junit.jupiter.api.Test;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/// A mapping's pairs entry: a text's key/value pairs, each key a field, read in one pass (decided by the user
/// 2026-12-08: a regex a key, a key's later times by a chained regex, hung a catalogue call for hours). Seen in
/// testing: a Fortigate draft carried its body's 60 keys as 60 extract entries, a regex each, in a mapping of 50 KB
/// the agent had to send whole.
class TestPairs extends XsltRuns {

    private static final Map<String, Object> DRAFTS = json(resource("drafts.json"));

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
    void aKeysNameHasNoUnderscoreAtEitherEnd() {
        assertThat(Pairs.keyName("_type")).isEqualTo("type");
        assertThat(Pairs.keyName("__src ip_")).isEqualTo("src_ip");
        assertThat(Pairs.keyName("_")).isEqualTo(DataNames.UNNAMED);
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
    void noKeyATextWritesHoldsAHash() {
        // So `key#n` is never a key (decided by the user 2026-12-08).
        assertThat(Pairs.KEY.matcher("a#b").matches()).isFalse();
        assertThat(Pairs.KEY.matcher("#").find()).isFalse();
        assertThat(Pairs.KEY.matcher("Group(s)").matches()).isTrue();
        assertThat(Pairs.KEY.matcher("Source IP").matches()).isTrue();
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
    void aPairsEntryIsOneExtractionItsKeysFieldsNamedByDefaultOrAsGiven() {
        final TranslationMapping m = TranslationMapping.fromJson(mapping("pairs", json("""
                [{"field": "body", "style": "quoted", "keys": ["type", "user"]},
                 {"field": "body", "keys": ["srcip", "Source IP", "uid#2", "Source IP#3"],
                  "names": {"srcip": "source"}}]
                """)));
        assertThat(m.pairs()).isEmpty();
        assertThat(m.extract()).allMatch(Extraction::isPairs).extracting(e -> List.of(e.field(), e.names()))
                .containsExactly(List.of("body", List.of("type", "user")),
                        List.of("body", List.of("source", "Source_IP", "uid_2", "Source_IP_3")));
        assertThat(m.extract().getLast().pairs().style()).isEqualTo(PairMap.MIXED);
        assertThat(m.extract().getLast().pairs().pairKeys()).contains(new Pairs.PairKey("uid", 2),
                new Pairs.PairKey("Source IP", 3));
    }

    @Test
    void theKeptMappingHoldsItsPairsEntriesAsWritten() {
        final List<Object> pairs = json("""
                [{"field": "body", "keys": ["user", "uid#2"]},
                 {"field": "body", "style": "ampersands", "keys": ["q"], "names": {"q": "query"},
                  "transform": "url_decode"}]""");
        final Map<String, Object> kept = TranslationMapping.fromJson(mapping("pairs", pairs))
                .toJson(DumpMode.COMPACT);
        assertThat(kept.get("pairs")).isEqualTo(pairs);
        assertThat(kept).doesNotContainKey("extract");
        // Read back, the same.
        assertThat(TranslationMapping.fromJson(kept).toJson(DumpMode.COMPACT)).isEqualTo(kept);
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
    void aPairsEntryThatIsNoneIsRefusedSayingWhy() {
        assertThatThrownBy(() -> TranslationMapping.fromJson(mapping("pairs", json("""
                [{"field": "body", "style": "equals", "keys": ["a"], "names": {"other": "x"}}]"""))))
                .isInstanceOf(MappingValidationException.class)
                .hasMessageContaining("pairs names ['other'], which aren't among its keys");
        assertThatThrownBy(() -> TranslationMapping.fromJson(mapping("pairs", json("""
                [{"field": "body", "keys": ["a#b"]}]"""))))
                .isInstanceOf(MappingValidationException.class)
                .hasMessageContaining("pairs keys: 'a#b' isn't a key")
                .hasMessageContaining("'key#n' reads the value the key is given the nth time");
        assertThatThrownBy(() -> TranslationMapping.fromJson(mapping("pairs", json("""
                [{"field": "body", "keys": ["uid", "uid#1"]}]"""))))
                .isInstanceOf(MappingValidationException.class)
                .hasMessageContaining("pairs keys: 'uid' is listed twice");
        assertThatThrownBy(() -> TranslationMapping.fromJson(mapping("pairs", json("""
                [{"field": "body", "xpath": "x", "keys": ["a"]}]"""))))
                .isInstanceOf(MappingValidationException.class)
                .hasMessageContaining("exactly one of field or xpath");
        assertThatThrownBy(() -> TranslationMapping.fromJson(mapping("pairs", json("""
                [{"field": "body", "style": "colons", "keys": ["a"]}]"""))))
                .isInstanceOf(MappingValidationException.class)
                .hasMessageContaining("style");
        assertThatThrownBy(() -> TranslationMapping.fromJson(mapping("pairs", json("""
                [{"field": "body", "keys": ["a"], "transform": "lower"}]"""))))
                .isInstanceOf(MappingValidationException.class)
                .hasMessageContaining("transform");
    }

    @Test
    void aKeyItsStyleNeverReadsIsWarnedOf() {
        final XsltGenerator.Generated generated = XsltGenerator.generate(TranslationMapping.fromJson(mapping(
                "pairs", json("""
                        [{"field": "body", "style": "equals", "keys": ["user", "Source IP"]}]"""))), SCHEMA, "4.1.0");
        assertThat(generated.warnings()).anySatisfy(warning -> assertThat(warning)
                .contains("pairs (body): style equals reads no key like ['Source IP']"));
    }

    @Test
    void pairsSentAsChangesReplaceTheEntryReadingTheSameTextInTheSameStyle() {
        final Map<String, Object> kept = TranslationMapping.fromJson(mapping("extract", json("""
                [{"field": "msg", "regex": "^(\\\\S+) (.*)$", "names": ["host", "rest"]}]"""), "pairs", json("""
                [{"field": "rest", "keys": ["devname", "user"]},
                 {"field": "body", "style": "equals", "keys": ["a"]}]"""))).toJson(DumpMode.COMPACT);

        final MappingChanges.Applied applied = MappingChanges.applyChanges(kept, json("""
                {"pairs": [{"field": "rest", "keys": ["devname", "user", "uid#2"], "names": {"user": "account"}},
                           {"field": "rest", "style": "semicolons", "keys": ["x"]}]}"""));

        assertThat(applied.merged().get("pairs")).isEqualTo(json("""
                [{"field": "body", "style": "equals", "keys": ["a"]},
                 {"field": "rest", "keys": ["devname", "user", "uid#2"], "names": {"user": "account"}},
                 {"field": "rest", "style": "semicolons", "keys": ["x"]}]"""));
        assertThat(applied.done()).contains("pairs over 'rest' (mixed) replaced",
                "pairs over 'rest' (semicolons) added");
        final Map<String, Object> removed = MappingChanges.applyChanges(applied.merged(), json("""
                {"pairs": [{"field": "body", "style": "equals", "remove": true}]}""")).merged();
        assertThat(removed.get("pairs")).asList().hasSize(2);
        assertThatThrownBy(() -> MappingChanges.applyChanges(removed, json("""
                {"pairs": [{"field": "body", "style": "equals", "remove": true}]}""")))
                .hasMessageContaining("which no pairs entry reads");
    }

    @Test
    void anOldPairRegexExtractStaysARegexExtraction() {
        // No compatibility (decided by the user 2026-12-08): an extract entry is read by its own regex.
        final TranslationMapping m = TranslationMapping.fromJson(mapping("extract", List.of(Map.of(
                "field", "body", "regex", "(?:^|[\\s,])user=([^\\s,;\"]*)", "names", List.of("user")))));
        assertThat(m.extract()).noneMatch(Extraction::isPairs);
        assertThat(m.toJson(DumpMode.COMPACT)).doesNotContainKey("pairs");
    }

    @Test
    void theXsltReadsAPairsEntrysMapOnceARecordAndEachKeyFromIt() {
        final Map<String, Object> json = baseJson();
        json.put("pairs", json("""
                [{"field": "body", "keys": ["user", "uid", "uid#2", "Source IP"], "names": {"user": "who"}},
                 {"field": "body", "style": "ampersands", "keys": ["q"], "transform": "url_decode"}]"""));
        json.put("events", List.of(rule("all", List.of(), json("""
                [{"path": "EventDetail/TypeId", "value": "Pairs"},
                 {"path": "EventDetail/Unknown/Data", "data_name": "who", "field": "who"},
                 {"path": "EventDetail/Unknown/Data", "data_name": "uid", "field": "uid"},
                 {"path": "EventDetail/Unknown/Data", "data_name": "uid_2", "field": "uid_2"},
                 {"path": "EventDetail/Unknown/Data", "data_name": "Source_IP", "field": "Source_IP"},
                 {"path": "EventDetail/Unknown/Data", "data_name": "q", "field": "q"}]"""))));
        final TranslationMapping mapping = TranslationMapping.fromJson(json);
        final XsltGenerator.Generated generated = XsltGenerator.generate(mapping, SCHEMA, "4.1.0");
        assertThat(generated.ok()).as(String.valueOf(generated.problems())).isTrue();
        final String xslt = generated.xslt();
        // One function, written once; a map a pairs entry, each key a lookup.
        assertThat(xslt).containsOnlyOnce("<xsl:function name=\"mcp:pairs\"")
                .contains("'mixed')\"/>", "'ampersands')\"/>", "_pairs('uid')[2]", "stroom:decode-url(")
                .doesNotContain("[\\s\\S]*?");
        final String body = "user=alice uid=1100 x=\"y uid=9\" (uid=0) Source IP: 192.0.2.1";
        final String records = "<records xmlns=\"records:2\"><record><data name=\"time\" "
                               + "value=\"2026-09-28T10:00:00.000Z\"/><data name=\"action\" value=\"x\"/>"
                               + "<data name=\"body\" value=\"" + body.replace("\"", "&quot;") + "\"/></record>"
                               + "</records>";
        final XmlElement event = children(transform(xslt.replace("stroom:decode-url(string($v))", "string($v)"),
                records), "Event").getFirst();
        final Map<String, String> data = new LinkedHashMap<>();
        event.iterElements().stream().filter(element -> "Data".equals(element.localName()))
                .forEach(element -> data.put(element.get("Name"), element.get("Value")));
        assertThat(data).containsEntry("who", "alice").containsEntry("uid", "1100").containsEntry("uid_2", "0")
                .containsEntry("Source_IP", "192.0.2.1");
        // The tools read what the XSLT reads.
        final Map<String, Object> record = new LinkedHashMap<>(Map.of("body", body));
        assertThat(LocalCheck.extractedValues(mapping, record)).containsEntry("who", "alice")
                .containsEntry("uid", "1100").containsEntry("uid_2", "0").containsEntry("Source_IP", "192.0.2.1");
        assertThat(LocalCheck.extractedValues(mapping, Map.of("body", "q=a%40b+c&r=1"))).containsEntry("q", "a@b c");
    }
}

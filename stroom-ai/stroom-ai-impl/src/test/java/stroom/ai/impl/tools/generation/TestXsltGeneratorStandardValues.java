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

import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/// A value map keeping the values it doesn't hold (`keep_unmapped`, decided by the user 2026-12-17): variants of one
/// EventSource value written as one, every other value written as read, generated as `($map?(v), v)[1]` and read back
/// the same.
class TestXsltGeneratorStandardValues extends XsltRuns {

    private static final String ORGANISATION = "EventSource/System/Organisation";
    private static final String HEADER = "Organisation";

    @Test
    void aVariantIsWrittenAsItsValueAndAValueTheMapDoesNotHoldPassesThroughAsRead() {
        final Map<String, Object> entry = entry(Map.of("field", "org"));
        final XsltGenerator.Generated generated = generate(entry);

        assertThat(generated.xslt()).contains("xsl:map");
        assertThat(organisations(generated.xslt(), List.of("Contoso Limited", "Contoso Ltd", "Fabrikam", ""),
                Map.of()))
                .as(generated.xslt())
                .containsExactly("Contoso Ltd", "Contoso Ltd", "Fabrikam", null);
    }

    @Test
    void aDefaultIsWrittenOnlyWhereTheInputIsEmptyNotForAValueTheMapDoesNotHold() {
        final XsltGenerator.Generated generated = generate(entry(Map.of("field", "org", "default", "Unknown")));

        assertThat(organisations(generated.xslt(), List.of("Contoso Limited", "Fabrikam", ""), Map.of()))
                .as(generated.xslt())
                .containsExactly("Contoso Ltd", "Fabrikam", "Unknown");
    }

    @Test
    void aHeaderReadIsStandardisedTooAndAnUnlistedHeaderValuePassesThrough() {
        final XsltGenerator.Generated generated = generate(entry(Map.of("meta", HEADER)));

        assertThat(organisations(generated.xslt(), List.of("x"), Map.of(HEADER, "Contoso Limited")))
                .as(generated.xslt())
                .containsExactly("Contoso Ltd");
        assertThat(organisations(generated.xslt(), List.of("x"), Map.of(HEADER, "Fabrikam")))
                .containsExactly("Fabrikam");
    }

    @Test
    void aHeadersFallbackIsWrittenWhereAPartLacksItAsTypedNotMapped() {
        // Decided by the user 2026-12-17 (chat 238): an optional value's header some parts lack takes a fallback,
        // typed by the user and written as typed, the standardising map applying only to the header's values.
        final XsltGenerator.Generated generated = generate(entry(Map.of("meta", HEADER, "default",
                "Contoso Limited")));

        assertThat(organisations(generated.xslt(), List.of("x"), Map.of()))
                .as(generated.xslt())
                .containsExactly("Contoso Limited");
        assertThat(organisations(generated.xslt(), List.of("x"), Map.of(HEADER, "Contoso Limited")))
                .containsExactly("Contoso Ltd");
    }

    @Test
    void valuesHoldingQuotesAmpersandsAndAngleBracketsAreMatchedAndWrittenWhole() {
        final Map<String, Object> entry = new LinkedHashMap<>();
        entry.put("path", ORGANISATION);
        entry.put("field", "org");
        entry.put("map", Map.of("O'Brien & \"Sons\" <Ltd>", "O'Brien and Sons", "A&B's", "A & B"));
        entry.put("keep_unmapped", true);
        final XsltGenerator.Generated generated = generate(entry);

        assertThat(organisations(generated.xslt(), List.of("O'Brien & \"Sons\" <Ltd>", "A&B's", "C\"D'E&F"),
                Map.of()))
                .as(generated.xslt())
                .containsExactly("O'Brien and Sons", "A & B", "C\"D'E&F");
    }

    @Test
    void theMapAndItsPassThroughAreReadBackFromTheXsltAsTheyWereWritten() {
        for (final Map<String, Object> source : List.of(Map.<String, Object>of("field", "org"),
                Map.<String, Object>of("field", "org", "default", "Unknown"),
                Map.<String, Object>of("meta", HEADER))) {
            final Map<String, Object> entry = entry(source);
            final TranslationMapping mapping = mappingWith(entry);
            final String code = XsltGenerator.generate(mapping, GenerationFixtures.SCHEMA, "4.1.0").xslt();

            final RebuiltMapping rebuilt = XsltReader.rebuild(code, null, null);

            assertThat(rebuilt.problems()).as("%s", rebuilt.summary()).isEmpty();
            assertThat(rebuilt.raw()).as("%s", code).isEmpty();
            final FieldMapping read = rebuilt.mapping().common().stream()
                    .filter(one -> ORGANISATION.equals(one.path()))
                    .findFirst()
                    .orElseThrow();
            final FieldMapping written = FieldMapping.fromJson(entry);
            assertThat(read.toJson(DumpMode.COMPACT)).as(code).isEqualTo(written.toJson(DumpMode.COMPACT));
            assertThat(XsltGenerator.generate(rebuilt.mapping(), GenerationFixtures.SCHEMA, "4.1.0").xslt())
                    .isEqualTo(code);
        }
    }

    @Test
    void keepUnmappedGoesWithAMapAndOneValue() {
        assertThatThrownBy(() -> FieldMapping.fromJson(Map.of("path", ORGANISATION, "field", "org",
                "keep_unmapped", true)))
                .hasMessageContaining("keep_unmapped goes with a map");
        assertThatThrownBy(() -> FieldMapping.fromJson(Map.of("path", ORGANISATION, "field", "org",
                "map", Map.of("a", "b"), "keep_unmapped", true, "repeat", true)))
                .hasMessageContaining("keep_unmapped");
    }

    @Test
    void aMapWithoutKeepUnmappedStillLeavesAValueItDoesNotHoldOut() {
        final Map<String, Object> entry = new LinkedHashMap<>(entry(Map.of("field", "org")));
        entry.remove("keep_unmapped");
        final XsltGenerator.Generated generated = generate(entry);

        assertThat(organisations(generated.xslt(), List.of("Contoso Limited", "Fabrikam"), Map.of()))
                .containsExactly("Contoso Ltd", null);
    }

    // System/Organisation's entry, its source given, standardising Contoso Limited as Contoso Ltd.
    private static Map<String, Object> entry(final Map<String, Object> source) {
        final Map<String, Object> entry = new LinkedHashMap<>();
        entry.put("path", ORGANISATION);
        entry.putAll(source);
        entry.put("map", Map.of("Contoso Limited", "Contoso Ltd"));
        entry.put("keep_unmapped", true);
        return entry;
    }

    private static TranslationMapping mappingWith(final Map<String, Object> entry) {
        final List<Object> common = new ArrayList<>(GenerationFixtures.BASE);
        common.add(entry);
        return GenerationFixtures.mapping(GenerationFixtures.with("common", common));
    }

    private static XsltGenerator.Generated generate(final Map<String, Object> entry) {
        final XsltGenerator.Generated generated = XsltGenerator.generate(mappingWith(entry),
                GenerationFixtures.SCHEMA, "4.1.0");
        assertThat(generated.problems()).isEmpty();
        return generated;
    }

    // Each Event's System/Organisation (null where it has none), a login record per org value, in a part carrying
    // the meta given.
    private static List<String> organisations(final String xslt,
                                              final List<String> orgs,
                                              final Map<String, String> partMeta) {
        final StringBuilder records = new StringBuilder("<records xmlns=\"records:2\">");
        for (final String org : orgs) {
            records.append("<record><data name=\"time\" value=\"2026-12-17T10:00:00.000Z\"/>")
                    .append("<data name=\"action\" value=\"login\"/><data name=\"user\" value=\"dave\"/>")
                    .append("<data name=\"result\" value=\"ok\"/><data name=\"org\" value=\"")
                    .append(escaped(org)).append("\"/></record>");
        }
        records.append("</records>");
        final XmlElement events = transform(xslt, records.toString(), Map.of(), null, partMeta);
        assertThat(invalid(events, GenerationFixtures.XSD)).as(xslt).isEmpty();
        return children(events, "Event").stream()
                .map(event -> find(event, ORGANISATION) == null
                        ? null
                        : text(event, ORGANISATION))
                .toList();
    }

    private static String escaped(final String value) {
        return value.replace("&", "&amp;").replace("<", "&lt;").replace(">", "&gt;").replace("\"", "&quot;");
    }
}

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

package stroom.mcp.impl.e2e;

import stroom.ai.impl.AiCompactionConfig;
import stroom.mcp.impl.tools.manual.ManualOutline;
import stroom.mcp.impl.tools.manual.ManualThreshold;
import stroom.mcp.impl.tools.manual.SectionKind;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.regex.Pattern;
import java.util.stream.Collectors;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

@SuppressWarnings("unchecked")
class TestEvalManuals {

    @ParameterizedTest
    @ValueSource(strings = {"167_jsonl_fleetdesk_manual_100_pages", "168_kv_gatehouse_manual_300_pages",
            "169_orbis_message_catalogue_manual_564_types"})
    void theManualIsAboutItsPagesAndDocumentsEveryEventType(final String id) {
        final Map<String, Object> evalCase = EvalCases.load(id);
        final Map<String, Object> spec = EvalCases.map(evalCase.get(EvalManuals.KEY));
        final EvalManuals.Manual manual = EvalManuals.generate(spec);
        final int pages = ((Number) spec.get("pages")).intValue();

        assertThat(manual.docs().length()).isBetween(pages * EvalManuals.PAGE_CHARS * 95 / 100,
                pages * EvalManuals.PAGE_CHARS * 110 / 100);
        assertThat(manual.types()).hasSize(switch (manual.kind()) {
            case "fleet_jsonl" -> 124;
            case "gateway_kv" -> 244;
            default -> 564;
        });
        assertThat(manual.types()).allSatisfy(type -> assertThat(manual.docs()).contains(type.docName()));
        assertThat(evalCase.get("source_docs")).isEqualTo(manual.docs());
    }

    @ParameterizedTest
    @ValueSource(strings = {"167_jsonl_fleetdesk_manual_100_pages", "168_kv_gatehouse_manual_300_pages",
            "169_orbis_message_catalogue_manual_564_types"})
    void theSampleHoldsTheSampledTypesAloneAndEveryRecordIsOneOfTheFeeds(final String id) {
        final Map<String, Object> evalCase = EvalCases.load(id);
        final EvalManuals.Manual manual = EvalManuals.generate(EvalCases.map(evalCase.get(EvalManuals.KEY)));
        final Pattern record = splitter(evalCase);
        final String sample = (String) evalCase.get("sample");
        final int sampled = ((Number) EvalCases.map(evalCase.get(EvalManuals.KEY)).get("sampled")).intValue();

        assertThat(manual.sampled()).hasSize(sampled).anySatisfy(type -> assertThat(type.isSignIn()).isTrue());
        assertThat(sample.lines()).hasSize(sampled * 2 + 1).allSatisfy(line -> assertThat(line).matches(record));
        assertThat(manual.types()).allSatisfy(type -> assertThat(sample.contains(logged(type)))
                .as(type.code()).isEqualTo(manual.sampled().contains(type)));
        assertThat(((String) evalCase.get("beyond_sample")).lines()).hasSize(4)
                .allSatisfy(line -> assertThat(line).matches(record))
                .anySatisfy(line -> assertThat(line).contains(logged(manual.beyondType())));
        assertThat(EvalCases.map(evalCase.get("expected"))).containsEntry("records", sampled * 2 + 1);
    }

    @ParameterizedTest
    @ValueSource(strings = {"167_jsonl_fleetdesk_manual_100_pages", "168_kv_gatehouse_manual_300_pages",
            "169_orbis_message_catalogue_manual_564_types"})
    void twoSampledTypesAreDocumentedUnderASpellingTheSameOnceNormalised(final String id) {
        final Map<String, Object> evalCase = EvalCases.load(id);
        final EvalManuals.Manual manual = EvalManuals.generate(EvalCases.map(evalCase.get(EvalManuals.KEY)));
        final List<EvalManuals.DocType> respelt = manual.types().stream()
                .filter(type -> !type.docName().equals(type.code()))
                .toList();

        assertThat(respelt).hasSize(2).allSatisfy(type -> {
            assertThat(manual.sampled()).contains(type);
            assertThat(normalised(type.docName())).isEqualTo(normalised(type.code()));
            assertThat((String) evalCase.get("sample")).doesNotContain(type.docName());
        });
        final Map<String, Object> catalogue = EvalCases.map(EvalCases.map(evalCase.get("reference"))
                .get("catalogue"));
        assertThat(catalogue).containsEntry("basis", "documentation");
        assertThat(EvalCases.maps(catalogue.get("event_types"))).hasSize(2)
                .extracting(type -> type.get("title"))
                .containsExactlyInAnyOrderElementsOf(respelt.stream().map(EvalManuals.DocType::docName).toList());
        assertThat(EvalCases.strings(EvalCases.map(EvalCases.map(evalCase.get("expected")).get("catalogue"))
                .get("recognised_once"))).containsAll(respelt.stream().map(EvalManuals.DocType::code).toList());
    }

    @ParameterizedTest
    @ValueSource(strings = {"167_jsonl_fleetdesk_manual_100_pages", "168_kv_gatehouse_manual_300_pages",
            "169_orbis_message_catalogue_manual_564_types"})
    void theAlignmentsExamplesAreTheManualsRawRecordsOfUnseenTypes(final String id) {
        final Map<String, Object> evalCase = EvalCases.load(id);
        final EvalManuals.Manual manual = EvalManuals.generate(EvalCases.map(evalCase.get(EvalManuals.KEY)));
        final Map<String, Object> alignment = EvalCases.map(EvalCases.map(evalCase.get("reference"))
                .get(CatalogueSteps.DOCUMENTED_ALIGNMENT));
        final Pattern record = splitter(evalCase);

        assertThat(EvalCases.maps(alignment.get("labels"))).isNotEmpty();
        assertThat(EvalCases.maps(alignment.get("examples"))).hasSizeBetween(1, 12).allSatisfy(example -> {
            final String text = (String) example.get("text");
            assertThat(manual.docs()).contains(text);
            assertThat(text).matches(record);
            final EvalManuals.DocType type = manual.types().stream()
                    .filter(each -> each.typeId().equals(example.get("type_id")))
                    .findFirst()
                    .orElseThrow();
            assertThat(manual.sampled()).doesNotContain(type);
            assertThat(text).contains(logged(type));
        });
    }

    @ParameterizedTest
    @ValueSource(strings = {"167_jsonl_fleetdesk_manual_100_pages", "168_kv_gatehouse_manual_300_pages",
            "169_orbis_message_catalogue_manual_564_types"})
    void theHeldBackRecordsAreOfTypesKeptUnseenAndRuledByTheReference(final String id) {
        final Map<String, Object> evalCase = EvalCases.load(id);
        final EvalManuals.Manual manual = EvalManuals.generate(EvalCases.map(evalCase.get(EvalManuals.KEY)));
        final Map<String, Object> expected = EvalCases.map(evalCase.get("expected"));
        final Pattern record = splitter(evalCase);
        final List<Map<String, Object>> rules = EvalCases.maps(EvalCases.map(EvalCases.map(evalCase
                .get("reference")).get("mapping")).get("events"));

        assertThat(manual.heldBack()).hasSize(6).allSatisfy(type -> {
            assertThat(manual.sampled()).doesNotContain(type);
            assertThat(type).isNotEqualTo(manual.beyondType());
        });
        assertThat(EvalCases.maps(expected.get("held_back"))).hasSize(6).allSatisfy(entry -> assertThat(
                ((String) entry.get("records")).strip()).matches(record));
        assertThat(EvalCases.strings(EvalCases.map(expected.get("catalogue")).get("documentation_only")))
                .containsExactlyElementsOf(manual.heldBack().stream().map(EvalManuals.DocType::typeId).toList());
        assertThat(rules).hasSize(manual.types().size());
        assertThat(rules.stream().map(rule -> rule.get("name")).distinct()).hasSize(rules.size());
        assertThat(EvalCases.map(evalCase.get("reference")).get("mapping")).isInstanceOf(Map.class);
    }

    @ParameterizedTest
    @ValueSource(strings = {"167_jsonl_fleetdesk_manual_100_pages", "168_kv_gatehouse_manual_300_pages",
            "169_orbis_message_catalogue_manual_564_types"})
    void theOutlinePutsEveryDocumentedTypeInAnEventSectionAndNoErrorMessages(final String id) {
        final Map<String, Object> evalCase = EvalCases.load(id);
        final EvalManuals.Manual manual = EvalManuals.generate(EvalCases.map(evalCase.get(EvalManuals.KEY)));
        final ManualOutline outline = ManualOutline.of(manual.docs());
        final String events = outline.sections().stream()
                .filter(section -> section.kind() == SectionKind.EVENT_REFERENCE)
                .map(outline::text)
                .collect(Collectors.joining("\n"));

        assertThat(manual.types()).allSatisfy(type -> assertThat(events).as(type.docName())
                .contains(type.docName()));
        assertThat(outline.sections()).filteredOn(section -> String.join(" ", section.headingPath())
                        .matches(".*(Error messages|System log messages).*"))
                .isNotEmpty()
                .allSatisfy(section -> assertThat(section.kind()).isNotEqualTo(SectionKind.EVENT_REFERENCE));
        assertThat(outline.chapters()).hasSizeGreaterThan(8);
        assertThat(outline.sections()).filteredOn(section -> section.kind() == SectionKind.FIELD_REFERENCE)
                .isNotEmpty();
        // Long enough that a 131k model reads it by section.
        assertThat(manual.docs().length()).isGreaterThan(ManualThreshold.longManualChars(
                ManualThreshold.DEFAULT_WINDOW_TOKENS, new AiCompactionConfig()));
    }

    @Test
    void aLongManualGoesInPartsThatJoinedAreTheManual() {
        final String docs = (String) EvalCases.load("167_jsonl_fleetdesk_manual_100_pages").get("source_docs");

        final List<String> parts = AbstractEvalTest.manualParts(docs);

        assertThat(parts).hasSizeGreaterThan(5).allSatisfy(part -> assertThat(part.length())
                .isLessThanOrEqualTo(AbstractEvalTest.MANUAL_PART_CHARS));
        assertThat(String.join("", parts)).isEqualTo(docs);
        assertThat(parts.subList(0, parts.size() - 1)).allSatisfy(part -> assertThat(part).endsWith("\n"));
        assertThat(AbstractEvalTest.manualParts("short")).containsExactly("short");
    }

    @Test
    void theGatewaysPairsReadEveryKeyItsRecordsWrite() {
        final Map<String, Object> evalCase = EvalCases.load("168_kv_gatehouse_manual_300_pages");
        final Map<String, Object> pairs = EvalCases.maps(EvalCases.map(EvalCases.map(evalCase.get("reference"))
                .get("mapping")).get("pairs")).getFirst();
        final List<String> keys = EvalCases.strings(pairs.get("keys"));

        assertThat(((String) evalCase.get("sample")).lines()).allSatisfy(line -> {
            for (final String pair : line.substring(line.indexOf(": ") + 2).split(" ")) {
                assertThat(keys).contains(pair.substring(0, pair.indexOf('=')));
            }
        });
    }

    @Test
    void aManualOfAKindNoGeneratorMakesIsRefused() {
        assertThatThrownBy(() -> EvalManuals.generate(Map.of("kind", "none", "seed", 1, "pages", 1, "sampled", 1)))
                .hasMessageContaining("No manual of kind none");
        assertThat(EvalCases.load("166_mixed_vendor_documented_vault_audit")).doesNotContainKey(EvalManuals.KEY);
    }

    // The case's splitter's pattern, a record of the feed.
    private static Pattern splitter(final Map<String, Object> evalCase) {
        return Pattern.compile((String) EvalCases.map(EvalCases.map(evalCase.get("reference")).get("splitter"))
                .get("pattern"));
    }

    // The type's logged value as its records write it.
    private static String logged(final EvalManuals.DocType type) {
        if (type.code().contains(".")) {
            return "evt=" + type.code() + " ";
        }
        return type.code().contains("_")
                ? "\"op\":\"" + type.code() + "\""
                : "|" + type.code() + "|";
    }

    private static String normalised(final String value) {
        return value.toLowerCase(Locale.ROOT).replaceAll("[^a-z0-9]", "");
    }
}

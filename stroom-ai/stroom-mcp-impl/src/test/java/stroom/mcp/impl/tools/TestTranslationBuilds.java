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

package stroom.mcp.impl.tools;

import stroom.ai.impl.tools.documents.KeptMapping;
import stroom.ai.impl.tools.generation.EventRule;
import stroom.ai.impl.tools.sample.ToolJson;
import stroom.docref.DocRef;
import stroom.pipeline.shared.XsltDoc;

import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;

/// The form that asks the user to keep records as Unknown events says which records in plain words: "rule
/// 'SEGOther': 1651 of 21503 sample records" and "as shown in the chat: e998d10dadc5" leave the user unsure which
/// events it means.
class TestTranslationBuilds {

    @Test
    void theCatchAllRuleIsNamedForTheRecordsItTakesWithWhatTheyHold() {
        final EventRule other = new EventRule("SEGOther", List.of(), List.of(), false, "no action in these lines",
                false, List.of(), false);
        final Map<String, Map<String, Object>> sampled = Map.of("SEGOther", Map.of("records", 1651, "sample",
                "module: dkim, spf, tls ...; level: info; e.g. msg: \"connection closed\""));

        final Map<String, Object> details = TranslationBuilds.unknownFormDetails(List.of(other), sampled, 21503);

        assertThat(details).containsExactly(Map.entry("Records no other rule matches (rule 'SEGOther')",
                "1,651 of 21,503 sample records, holding module: dkim, spf, tls ...; level: info"));
    }

    @Test
    void aRuleWhoseRecordsHoldNothingToShowGivesItsCountAlone() {
        final EventRule other = new EventRule("rest", List.of(), List.of(), false, "unknown", false, List.of(),
                false);

        final Map<String, Object> details = TranslationBuilds.unknownFormDetails(List.of(other),
                Map.of("rest", Map.of("records", 3, "sample", "")), "?");

        assertThat(details).containsExactly(Map.entry("Records no other rule matches (rule 'rest')",
                "3 of ? sample records"));
    }

    @Test
    void theSavedMappingIsTheXsltsNeverTheDraft() {
        // A redraft is compared with what saving it replaces: the build's XSLT's mapping, not the draft before it.
        final TranslationWorld world = new TranslationWorld();
        final Map<String, Object> kept = TranslationWorld.mapping();
        final DocRef xslt = world.inBuild("acme-v1", XsltDoc.TYPE, "ACME-Events");
        world.world.docs.put(xslt.getUuid(), world.xslt(xslt.getUuid()).copy()
                .description(KeptMapping.withMapping("Acme events", "translation", Map.of("mapping", kept)))
                .build());
        final Map<String, Object> draft = Map.of("input", "json", "events", List.of());
        SentMappings.remember(world.context(), SentMappings.DRAFT + "acme-v1", draft);

        assertThat(world.builds.latestMapping(world.context(), "acme-v1")).contains(draft);
        assertThat(world.builds.savedMapping(world.context(), "acme-v1").map(ToolJson::dumps))
                .contains(ToolJson.dumps(kept));
        assertThat(world.builds.savedMapping(world.context(), "acme-v2")).isEmpty();
    }

    @Test
    void theFixHintSaysARefusedCallsEntriesStayUntilRemoved() {
        // A call's problems naming an entry from the call before, which the agent thought gone, led it to give the
        // right entry beside it and be refused again.
        final String hint = TranslationBuilds.fixHint(null, "build", "name");

        assertThat(hint).contains("the same build and name", "stays until you change it or remove it",
                "\"remove\": true", "doesn't replace it");
    }
}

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

import org.junit.jupiter.api.Test;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;

class TestPromotionReview {

    @Test
    void theLayoutIsShownUnderAHeadingAsAListNeverACodeBlock() {
        assertThat(PromotionReview.layoutShown("acme-v1.0", "- **System/Feeds/Acme**\n"
                                                            + "  - ACME-Events (translation pipeline)\n"))
                .isEqualTo("Promoting build 'acme-v1.0' moves its documents into the folders below and creates its "
                           + "processing filters, turned off.\n\n#### Where the build's documents will go\n\n"
                           + "- **System/Feeds/Acme**\n  - ACME-Events (translation pipeline)")
                .doesNotContain("```");
    }

    @Test
    void howEveryNewFilterReadsIsShownOnceWhereWhatEachPipelineProcessesSaysItAlready() {
        final Map<String, Object> details = new LinkedHashMap<>();
        details.put("what each pipeline will process", List.of("ACME-Events: feed ACME (Raw Events)",
                PromotionProcessing.READS_EVERY_STREAM));
        details.put("new filters", PromotionProcessing.READS_EVERY_STREAM);

        final String shown = PromotionReview.layoutShown("acme-v1.0", "- **System/Feeds/Acme**", details);

        assertThat(shown.split(java.util.regex.Pattern.quote(PromotionProcessing.READS_EVERY_STREAM), -1))
                .hasSize(2);
        assertThat(shown).doesNotContain("#### New filters");
    }

    @Test
    void howEveryNewFilterReadsIsShownWhereNothingElseSaysIt() {
        final Map<String, Object> details = new LinkedHashMap<>();
        details.put("new filters", PromotionProcessing.READS_EVERY_STREAM);

        assertThat(PromotionReview.layoutShown("acme-v1.0", "- **System/Feeds/Acme**", details))
                .contains("#### New filters", PromotionProcessing.READS_EVERY_STREAM);
    }
}

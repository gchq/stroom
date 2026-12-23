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

import stroom.ai.impl.tools.StroomLinks;
import stroom.docref.DocRef;
import stroom.pipeline.shared.PipelineDoc;

import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;

class TestStroomLinksText {

    @Test
    void aPipelineIsAMarkdownLinkByItsNameOrPlainlyWithNone() {
        assertThat(StroomLinksText.pipeline(StroomLinks.CHAT, new DocRef(PipelineDoc.TYPE, "p", "ACME-Events")))
                .isEqualTo("[ACME-Events](?action=open-doc&docType=Pipeline&docUuid=p)");
        assertThat(StroomLinksText.pipeline(StroomLinks.CHAT, new DocRef(PipelineDoc.TYPE, "p")))
                .isEqualTo("[the pipeline](?action=open-doc&docType=Pipeline&docUuid=p)");
    }
}

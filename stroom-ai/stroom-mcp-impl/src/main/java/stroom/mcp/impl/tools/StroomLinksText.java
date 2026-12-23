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
import stroom.util.shared.NullSafe;

/// How a tool's hint names a pipeline for the agent to say to the user: as a Markdown link that opens it, so a
/// filter is never said by its id alone (`filter 191 on [ACME-V1.0-Events](link)`).
final class StroomLinksText {

    private StroomLinksText() {
        // Static only.
    }

    /// @param links    How the caller links to Stroom.
    /// @param pipeline A pipeline, its name given or not.
    /// @return E.g. `[ACME-V1.0-Events](?action=open-doc&docType=Pipeline&docUuid=…)`, or `[the pipeline](…)`
    /// with no name.
    static String pipeline(final StroomLinks links, final DocRef pipeline) {
        return "[" + NullSafe.nonBlankStringElse(pipeline.getName(), "the pipeline") + "]("
               + links.documentTarget(pipeline) + ")";
    }
}

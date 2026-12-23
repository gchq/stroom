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

package stroom.mcp.impl.tools.manual;

import stroom.ai.impl.extraction.ExtractionChange;
import stroom.ai.impl.tools.JsonValues;
import stroom.util.shared.NullSafe;

import java.util.LinkedHashMap;
import java.util.Map;

/// What a parsed-documentation cache (`<feed> - Reference - <title> - Parsed`) was made from: a Reference doc, its
/// text as it then was, and the extraction rules then in force. A cache whose key doesn't match the Reference doc's
/// now is out of date.
///
/// @param referenceUuid     The Reference doc's UUID.
/// @param textSha256        The SHA-256 of its text, lower-case hex.
/// @param extractionVersion The extraction rules' version ([ManualExtraction#VERSION]).
public record ParsedCacheKey(String referenceUuid, String textSha256, int extractionVersion) {

    /// @param referenceUuid     The Reference doc's UUID.
    /// @param textSha256        The SHA-256 of its text.
    /// @param extractionVersion The extraction rules' version.
    public ParsedCacheKey {
        if (NullSafe.isBlankString(referenceUuid) || NullSafe.isBlankString(textSha256)) {
            throw new IllegalArgumentException("A parsed-documentation cache's key needs the Reference doc's uuid "
                                               + "and its text's hash");
        }
    }

    /// @param referenceUuid The Reference doc's UUID.
    /// @param text          Its text now.
    /// @return The key a cache made of it now has, under the current rules.
    public static ParsedCacheKey of(final String referenceUuid, final String text) {
        return new ParsedCacheKey(referenceUuid, ExtractionChange.sha256(text), ManualExtraction.VERSION);
    }

    /// @return True if it was made under the current extraction rules.
    public boolean isCurrentVersion() {
        return extractionVersion == ManualExtraction.VERSION;
    }

    /// @return The key as the cache's JSON keeps it.
    public Map<String, Object> toJson() {
        final Map<String, Object> out = new LinkedHashMap<>();
        out.put("reference_uuid", referenceUuid);
        out.put("text_sha256", textSha256);
        out.put("extraction_version", extractionVersion);
        return out;
    }

    /// @param json A key as [#toJson()] writes it.
    /// @return The key.
    public static ParsedCacheKey fromJson(final Map<?, ?> json) {
        final Object version = json.get("extraction_version");
        return new ParsedCacheKey(JsonValues.text(json.get("reference_uuid")),
                JsonValues.text(json.get("text_sha256")),
                version instanceof final Number number
                        ? number.intValue()
                        : Integer.parseInt(String.valueOf(version).strip()));
    }
}

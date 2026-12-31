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

package stroom.quickfilter.shared;

import stroom.util.shared.SerialisationTestConstructor;
import stroom.util.shared.TokenError;

import com.fasterxml.jackson.annotation.JsonCreator;
import com.fasterxml.jackson.annotation.JsonInclude;
import com.fasterxml.jackson.annotation.JsonInclude.Include;
import com.fasterxml.jackson.annotation.JsonProperty;

import java.util.Collections;
import java.util.List;
import java.util.Objects;

/// Which rows of a list match its quick filter, or the mistake in the filter, when no row is said to.
@JsonInclude(Include.NON_NULL)
public class QuickFilterRowsResult {

    @JsonProperty
    private final List<Integer> matches;
    @JsonProperty
    private final TokenError filterError;

    /// A result.
    ///
    /// @param matches     The indexes of the rows that match, in order.
    /// @param filterError The mistake in the filter, or null for none.
    @JsonCreator
    public QuickFilterRowsResult(@JsonProperty("matches") final List<Integer> matches,
                                 @JsonProperty("filterError") final TokenError filterError) {
        this.matches = Objects.requireNonNullElse(matches, Collections.emptyList());
        this.filterError = filterError;
    }

    @SerialisationTestConstructor
    private QuickFilterRowsResult() {
        this(List.of(0), null);
    }

    /// @return The indexes of the rows that match, in order.
    public List<Integer> getMatches() {
        return matches;
    }

    /// @return The mistake in the filter, or null for none.
    public TokenError getFilterError() {
        return filterError;
    }

    @Override
    public String toString() {
        return "QuickFilterRowsResult{" +
               "matches=" + matches.size() +
               ", filterError=" + filterError +
               '}';
    }
}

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

package stroom.db.util;

import stroom.query.api.ExpressionTerm;

import org.jooq.Condition;

import java.util.function.Function;

/// Maps a term to a condition, and a term of a quick filter to one that compares text as a quick filter does.
public interface QuickFilterTermHandler extends Function<ExpressionTerm, Condition> {

    /// Maps a term of a quick filter, which ignores case and not accents, as Stroom does where it filters a list.
    ///
    /// @param term The term.
    /// @return The condition.
    Condition applyQuickFilter(ExpressionTerm term);
}

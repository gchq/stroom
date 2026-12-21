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

package stroom.query.language.filter;

import stroom.query.api.datasource.QueryField;

import java.util.List;
import java.util.Optional;

/// The fields of a list that a quick filter may name, and those that a term with no name looks in.
public interface FieldProvider {

    /// @return The fields a term with no name looks in, under `or`.
    List<QueryField> getDefaultFields();

    /// Finds the field that a name typed before `:` names.
    ///
    /// @param string The name, as typed.
    /// @return The field, or empty if it names none, in which case the text is part of the value.
    Optional<QueryField> getQualifiedField(String string);
}

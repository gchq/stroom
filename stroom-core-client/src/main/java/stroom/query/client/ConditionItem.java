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

package stroom.query.client;

import java.util.List;

/// A condition of an expression tree that isn't a field compared with a value, written in StroomQL. The tree shows
/// it as its text and can move, copy, disable or delete it, but has no editor for it yet.
public final class ConditionItem extends Item {

    private final String expression;
    private final List<String> fields;

    /// @param expression The condition, written in StroomQL.
    /// @param fields     The names of the fields that it uses, or null if it uses none.
    public ConditionItem(final String expression, final List<String> fields) {
        this.expression = expression;
        this.fields = fields;
    }

    /// @return The condition, written in StroomQL.
    public String getExpression() {
        return expression;
    }

    /// @return The names of the fields that it uses, or null if it uses none.
    public List<String> getFields() {
        return fields;
    }

    @Override
    public String toString() {
        return expression == null
                ? ""
                : expression;
    }
}

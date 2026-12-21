/*
 * Copyright 2020 Crown Copyright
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

package stroom.query.common.v2;

import stroom.query.api.Column;
import stroom.query.language.functions.Generator;
import stroom.query.language.functions.Type;

public class CompiledColumn {

    private final Column column;
    private final int groupDepth;
    private final Generator generator;
    private final boolean hasAggregate;
    private final boolean requiresChildData;
    private final Type staticType;

    /// @param column            The column.
    /// @param groupDepth        The depth of its group, or -1 if it isn't grouped by.
    /// @param generator         Makes its values.
    /// @param hasAggregate      True if its expression aggregates.
    /// @param requiresChildData True if its expression needs the rows of its group.
    /// @param staticType        The type of its values, or `null` for `any`, a type that isn't known until the
    ///                          query runs, so they can be of more than one kind.
    public CompiledColumn(final Column column,
                          final int groupDepth,
                          final Generator generator,
                          final boolean hasAggregate,
                          final boolean requiresChildData,
                          final Type staticType) {
        this.column = column;
        this.groupDepth = groupDepth;
        this.generator = generator;
        this.hasAggregate = hasAggregate;
        this.requiresChildData = requiresChildData;
        this.staticType = staticType;
    }

    public Column getColumn() {
        return column;
    }

    public int getGroupDepth() {
        return groupDepth;
    }

    public Generator getGenerator() {
        return generator;
    }

    /// @return True if the type of the column's values isn't known until the query runs, so they can be of more
    ///         than one kind, which are grouped by [GroupValues].
    public boolean isAnyType() {
        return staticType == null;
    }

    /// Gets the type of the column's values, as its expression is known to give it.
    ///
    /// @return The type, or `null` for `any`, a type that isn't known until the query runs.
    public Type getStaticType() {
        return staticType;
    }

    /**
     * Is this function an aggregating function or are any of the child
     * parameters used going to aggregate data.
     *
     * @return True if this function is an aggregating function or any child
     * parameters used will aggregate data.
     */
    public boolean hasAggregate() {
        return hasAggregate;
    }

    /**
     * If the function selects a child row return true.
     *
     * @return True is the function selects a child row.
     */
    public boolean requiresChildData() {
        return requiresChildData;
    }

    @Override
    public String toString() {
        return "CompiledField{" +
                "column=" + column +
                ", groupDepth=" + groupDepth +
                ", generator=" + generator +
                '}';
    }
}

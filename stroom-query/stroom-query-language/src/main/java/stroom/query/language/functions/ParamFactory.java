/*
 * Copyright 2023 Crown Copyright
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

package stroom.query.language.functions;

import java.util.Map;

public class ParamFactory {

    private final Map<String, Expression> expressionReference;

    public ParamFactory(final Map<String, Expression> expressionReference) {
        this.expressionReference = expressionReference;
    }

    /// Creates what a name stands for: an expression that it is the name of, or else a field, which is added to the
    /// fields of the expression.
    ///
    /// @param name       The name.
    /// @param fieldIndex The fields of the expression.
    /// @return The expression or the field.
    public Param createRef(final String name, final FieldIndex fieldIndex) {
        final Expression expression = expressionReference.get(name);
        if (expression != null) {
            return expression;
        }
        final int pos = fieldIndex.create(name);
        return new Ref(name, pos, fieldIndex.getType(name));
    }
}

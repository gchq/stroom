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

package stroom.query.language.functions;

import stroom.query.language.functions.ref.StoredValues;

import java.util.function.Supplier;

/// Combines conditions as `and` and `or` do, by the logic of three values, with errors first.
final class Logic {

    private Logic() {
        // Static methods only.
    }

    /// Combines conditions. Every one is worked out, so that an error in any is the result, the first first, even
    /// where the others decide it, as a mistake is always reported. Then the deciding value, `false` for `and` and
    /// `true` for `or`, if any is it, then null if any is null, and otherwise the other value.
    ///
    /// @param name              The name of the operator, for an error of a value that isn't a condition.
    /// @param generators        The conditions.
    /// @param storedValues      The values of the row.
    /// @param childDataSupplier The data of the rows of a group.
    /// @param deciding          The value that decides the result if any condition is it.
    /// @return True, false, null or an error.
    static Val combine(final String name,
                       final Generator[] generators,
                       final StoredValues storedValues,
                       final Supplier<ChildData> childDataSupplier,
                       final boolean deciding) {
        Val error = null;
        boolean decided = false;
        boolean hadNull = false;
        for (final Generator generator : generators) {
            if (generator != null) {
                final Val val;
                try {
                    val = generator.eval(storedValues, childDataSupplier);
                } catch (final RuntimeException e) {
                    return ValErr.create(e.getMessage());
                }
                if (val == null || val.type().isNull()) {
                    hadNull = true;
                } else if (val.type().isError()) {
                    if (error == null) {
                        error = val;
                    }
                } else if (error == null) {
                    try {
                        decided |= ArgTypes.condition(name, val) == deciding;
                    } catch (final RuntimeException e) {
                        error = ValErr.create(e.getMessage());
                    }
                }
            }
        }
        if (error != null) {
            return error;
        } else if (decided) {
            return ValBoolean.create(deciding);
        } else if (hadNull) {
            return ValNull.INSTANCE;
        }
        return ValBoolean.create(!deciding);
    }
}

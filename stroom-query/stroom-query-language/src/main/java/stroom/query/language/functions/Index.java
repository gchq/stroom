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

import com.fasterxml.jackson.databind.JsonNode;

import java.text.ParseException;
import java.util.function.Supplier;

/// A value picked from a list or JSON, written after it in brackets: `Groups[0]`, counting from 0, is a value of a
/// list, `Groups[-1]` its last, `doc['user']` a value of JSON by its name, and `doc['groups'][0]` one of a list of
/// JSON, which is JSON. One that isn't there, past the end or before the start, or JSON's null, is null.
@ArchitecturalFunction
class Index extends AbstractManyChildFunction {

    private static final String NOT_A_LIST = "Only a list or JSON has values to pick, as in x[0] or doc['name'], but "
                                             + "this is ";
    private static final String NOT_A_NUMBER = "A value of a list is picked by its number, from 0, as in x[0]";
    private static final String NOT_A_KEY = "A value is picked by its number, from 0, as in x[0], or from JSON by its "
                                            + "name in quotes, as in doc['name']";

    private Val constant;

    /// Creates the index.
    Index() {
        super("", 2, 2);
    }

    @Override
    public void setParams(final Param[] params) throws ParseException {
        super.setParams(params);
        final Type target = StaticTypes.valueOf(params[0]);
        final Type key = StaticTypes.valueOf(params[1]);
        if (target != null && target != Type.LIST && target != Type.JSON) {
            throw new ParseException(NOT_A_LIST + Casts.lowerArticle(target), 0);
        } else if (key != null && key != Type.LONG && (key != Type.STRING || target == Type.LIST)) {
            throw new ParseException(target == Type.LIST
                    ? NOT_A_NUMBER
                    : NOT_A_KEY, 0);
        }
        if (params[0] instanceof final Val list && params[1] instanceof final Val index) {
            constant = pick(list, index);
            if (constant instanceof final ValErr error) {
                throw new ParseException(error.getMessage(), 0);
            }
        }
    }

    @Override
    Type resultType() {
        final Type target = StaticTypes.valueOf(params[0]);
        if (target == Type.JSON) {
            return Type.JSON;
        } else if (params[0] instanceof final ListOf list) {
            // A value of a row whose type isn't known can widen the list, so its type is any then.
            return OneType.staticType(list.values());
        } else if (params[0] instanceof final ValList list) {
            return list.getElementType();
        }
        // The values of a list are known only for the row.
        return null;
    }

    @Override
    public Generator createGenerator() {
        return constant != null
                ? new StaticValueGen(constant)
                : super.createGenerator();
    }

    @Override
    protected Generator createGenerator(final Generator[] childGenerators) {
        return new Gen(childGenerators);
    }

    @Override
    public boolean hasAggregate() {
        return constant == null && super.hasAggregate();
    }

    @Override
    public void appendString(final StringBuilder sb) {
        appendParam(sb, params[0]);
        sb.append('[');
        appendParam(sb, params[1]);
        sb.append(']');
    }

    /// Picks a value of a list or JSON.
    ///
    /// @param target The list or JSON.
    /// @param key    The number of the value, from 0, or from -1 for the last, or the name of a value of JSON.
    /// @return The value, null if it isn't there, or an error if they can't be used.
    static Val pick(final Val target, final Val key) {
        if (target.type().isError()) {
            return target;
        } else if (key.type().isError()) {
            return key;
        } else if (!target.type().isValue() || !key.type().isValue()) {
            return ValNull.INSTANCE;
        } else if (target instanceof final ValList list) {
            if (StaticTypes.kind(key.type()) != Type.LONG) {
                return ValErr.create(NOT_A_NUMBER);
            }
            final long index = fromStart(key.toLong(), list.size());
            return index >= 0 && index < list.size()
                    ? list.getValues().get((int) index)
                    : ValNull.INSTANCE;
        } else if (target instanceof final ValJson json) {
            final JsonNode node = json.node();
            if (StaticTypes.kind(key.type()) == Type.LONG) {
                final long index = fromStart(key.toLong(), node.size());
                return node.isArray() && index >= 0 && index < node.size()
                        ? ValJson.create(node.get((int) index))
                        : ValNull.INSTANCE;
            } else if (key instanceof ValString) {
                return node.isObject()
                        ? ValJson.create(node.get(key.toString()))
                        : ValNull.INSTANCE;
            }
            return ValErr.create(NOT_A_KEY);
        }
        return ValErr.create(NOT_A_LIST + Casts.lowerArticle(target.type()));
    }

    // A negative number counts from the end, so -1 is the last value.
    private static long fromStart(final long index, final int size) {
        return index < 0
                ? index + size
                : index;
    }


    // --------------------------------------------------------------------------------


    private static final class Gen extends AbstractManyChildGenerator {

        Gen(final Generator[] childGenerators) {
            super(childGenerators);
        }

        @Override
        public Val eval(final StoredValues storedValues, final Supplier<ChildData> childDataSupplier) {
            return pick(childGenerators[0].eval(storedValues, childDataSupplier),
                    childGenerators[1].eval(storedValues, childDataSupplier));
        }
    }
}

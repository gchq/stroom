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

package stroom.query.language.functions;

import stroom.query.language.functions.ref.StoredValues;

import java.util.function.Supplier;

abstract class AbstractLink extends AbstractManyChildFunction {

    AbstractLink(final String name, final int minParams, final int maxParams) {
        super(name, minParams, maxParams);
    }

    abstract static class AbstractLinkGen extends AbstractManyChildGenerator {

        AbstractLinkGen(final Generator[] childGenerators) {
            super(childGenerators);
        }

        // A link leaves out a part that is null, as concat() does, and is the first error of its parts if any is
        // one, so that the error is reported, and not made part of the link. Each part is worked out once.
        @Override
        public Val eval(final StoredValues storedValues, final Supplier<ChildData> childDataSupplier) {
            final Val[] values = new Val[childGenerators.length];
            for (int i = 0; i < childGenerators.length; i++) {
                final Generator generator = childGenerators[i];
                values[i] = generator != null
                        ? generator.eval(storedValues, childDataSupplier)
                        : ValNull.INSTANCE;
                if (values[i].type().isError()) {
                    return values[i];
                }
            }
            return link(values);
        }

        /// Makes the link from the values of its parts, none of which is an error.
        ///
        /// @param values The value of each part, in the order of the arguments.
        /// @return The link.
        abstract Val link(Val[] values);

        /// Gets the value of a part, or null if the function wasn't given it.
        ///
        /// @param values The value of each part.
        /// @param index  The index of the part.
        /// @return The value, or null.
        static Val part(final Val[] values, final int index) {
            return index < values.length
                    ? values[index]
                    : ValNull.INSTANCE;
        }

        /// Adds a part to the query of a link's URL, as `?key=value` or `&key=value`, unless it is null.
        ///
        /// @param values The value of each part.
        /// @param sb     The query so far.
        /// @param index  The index of the part.
        /// @param key    The key to give it.
        void append(final Val[] values, final StringBuilder sb, final int index, final String key) {
            final Val val = part(values, index);
            if (val.type().isValue()) {
                sb.append(sb.isEmpty()
                        ? "?"
                        : "&");
                sb.append(key);
                sb.append("=");
                sb.append(getEscapedString(val));
            }
        }

        Val makeLink(final Val text, final Val url, final Val type) {
            if (text.type().isError()) {
                return text;
            }
            if (url.type().isError()) {
                return url;
            }
            if (type.type().isError()) {
                return type;
            }

            return makeLink(getEscapedString(text), getEscapedString(url), getEscapedString(type));
        }

        Val makeLink(final String text, final String url, final String type) {
            return makeLink(text, url, type, null);
        }

        Val makeLink(final String text, final String url, final String type, final String target) {
            final StringBuilder sb = new StringBuilder();
            sb.append("[");
            sb.append(text);
            sb.append("](");
            sb.append(url);
            sb.append(")");
            if (type != null && !type.isEmpty()) {
                sb.append("{");
                sb.append(type);
                sb.append("}");
            }
            if (target != null && !target.isEmpty()) {
                sb.append("<").append(target).append(">");
            }

            return ValString.create(sb.toString());
        }

        String getEscapedString(final Val val) {
            if (val.type().isValue()) {
                return EncodingUtil.encodeUrl(val.toString());
            }
            return "";
        }
    }
}

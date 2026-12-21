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

package stroom.search.solr.shared;

import stroom.query.api.datasource.FieldType;

/// The type of the values that Solr gives for a field of each of its own types, as `plong` or `pdate`.
public final class SolrNativeTypes {

    private SolrNativeTypes() {
        // Static methods only.
    }

    /// Gives the type of the values that Solr gives for a field of one of its own types: those of Solr's default
    /// schema, with a `p` for a point type or `t` for a trie type, and an `s` for one of many values, as `plongs`,
    /// whose first value is given.
    ///
    /// @param nativeType The name of Solr's type, or `null`.
    /// @return The type, or `null` if it isn't known, as for a type that a schema names for itself.
    public static FieldType fieldType(final String nativeType) {
        if (nativeType == null) {
            return null;
        }
        String name = nativeType.trim().toLowerCase();
        if (name.startsWith("text")) {
            return FieldType.TEXT;
        }
        if (name.endsWith("s")) {
            name = name.substring(0, name.length() - 1);
        }
        if (isNumberOrDate(name.substring(Math.min(1, name.length())))
            && (name.startsWith("p") || name.startsWith("t"))) {
            name = name.substring(1);
        }
        switch (name) {
            case "int":
                return FieldType.INTEGER;
            case "long":
                return FieldType.LONG;
            case "float":
                return FieldType.FLOAT;
            case "double":
                return FieldType.DOUBLE;
            case "date":
                return FieldType.DATE;
            case "boolean":
                return FieldType.BOOLEAN;
            case "string":
                return FieldType.TEXT;
            default:
                return null;
        }
    }

    private static boolean isNumberOrDate(final String name) {
        return "int".equals(name)
               || "long".equals(name)
               || "float".equals(name)
               || "double".equals(name)
               || "date".equals(name);
    }
}

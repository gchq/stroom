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

package stroom.ai.impl.tools.generation;

import stroom.ai.impl.tools.sample.JsonFieldNames;

import java.util.List;
import java.util.stream.Collectors;

/// Where the items of a list field (a name/value list's, an old/new list's) are, whatever holds them (decided by
/// the user 2026-12-01: one shape a field, read the same way from the record's own JSON or XML and from JSON or XML
/// a field holds): an XPath of the items relative to the record, and how an item's keys are read.
///
/// * JSON (the record's, or held): the items are a JSON array's members, a key `*[@key='Name']`.
/// * XML (the record's, or held): the items are the list's elements themselves (`EventData/Data`), a key an XPath
///   step from the item: `@Name` (an attribute), `.` (the item's text), or `Value` (a child element); in held XML
///   every step by local name.
///
/// @param items The items' XPath, relative to the record.
/// @param xml   Whether the items are XML elements, their keys steps.
/// @param held  Whether the list is in text a field holds (json_fields, xml_fields).
public record ListItems(String items, boolean xml, boolean held) {

    /// @param input      The mapping's input.
    /// @param jsonFields The mapping's json_fields.
    /// @param xmlFields  The mapping's xml_fields.
    /// @param list       The list field.
    /// @return Where its items are; null for a list of the JSON input's records themselves (read as it always was),
    /// or a list no shape here reads (a Data Splitter's).
    public static ListItems of(final String input,
                               final List<String> jsonFields,
                               final List<String> xmlFields,
                               final String list) {
        if (list == null) {
            return null;
        }
        if (jsonFields.contains(list)) {
            // The field's text is the array (a top-level array held as text).
            return new ListItems("json-to-xml((" + valueText(input, jsonFields, xmlFields, list) + ")[1])/*/*",
                    false, true);
        }
        final MappingFacts.HeldField held = MappingFacts.heldField(jsonFields, xmlFields, list);
        if (held != null) {
            final String base = valueText(input, jsonFields, xmlFields, held.field());
            if (held.xml()) {
                return new ListItems("mcp:parse-xml((" + base + ")[1])" + XPathText.xmlSteps(list.substring(
                        held.field().length())), true, true);
            }
            return new ListItems("json-to-xml((" + base + ")[1])/*" + keySteps(JsonFieldNames.keys(
                    JsonFieldNames.below(held.field(), list))) + "/*", false, true);
        }
        return switch (input) {
            case "xml", "xml_fragments" -> new ListItems(list, true, false);
            default -> null;
        };
    }

    /// @param input  The mapping's input.
    /// @param list   The list field.
    /// @return Whether a list of the input can be read as a pair or change list: the JSON input's, the XML input's,
    /// or one in JSON or XML a field holds.
    public static boolean readable(final String input, final ListItems list) {
        return list != null || "json".equals(input);
    }

    /// @param key An item's key: a JSON key, or for XML an XPath step (`@Name`, `.`, `Value`).
    /// @return The step reading it from the item.
    public String key(final String key) {
        if (!xml) {
            return "*[@key=" + XPathText.literal(key) + "]";
        }
        if (".".equals(key)) {
            return ".";
        }
        if (key.startsWith("@")) {
            return held
                    ? "@*:" + local(key.substring(1))
                    : key;
        }
        return held
                ? "*:" + local(key)
                : key;
    }

    private static String local(final String name) {
        return name.substring(name.indexOf(':') + 1);
    }

    // A field's value text, read through the held fields it is in, as the generator reads it.
    private static String valueText(final String input,
                                    final List<String> jsonFields,
                                    final List<String> xmlFields,
                                    final String field) {
        final MappingFacts.HeldField held = MappingFacts.heldField(jsonFields, xmlFields, field);
        if (held == null) {
            return XPathText.fieldText(input, field);
        }
        final String base = valueText(input, jsonFields, xmlFields, held.field());
        if (held.xml()) {
            return "mcp:parse-xml((" + base + ")[1])" + XPathText.xmlSteps(field.substring(held.field().length()));
        }
        return "json-to-xml((" + base + ")[1])/*" + keySteps(JsonFieldNames.keys(JsonFieldNames.below(held.field(),
                field)));
    }

    private static String keySteps(final List<String> keys) {
        return keys.stream().map(key -> "/*[@key=" + XPathText.literal(key) + "]").collect(Collectors.joining());
    }
}

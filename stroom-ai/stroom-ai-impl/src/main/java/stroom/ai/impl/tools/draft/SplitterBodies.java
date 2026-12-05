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

package stroom.ai.impl.tools.draft;

import stroom.ai.impl.tools.generation.XmlElement;
import stroom.ai.impl.tools.generation.XmlParser;
import stroom.ai.impl.tools.sample.SplitterSpec;
import stroom.util.logging.LambdaLogger;
import stroom.util.logging.LambdaLoggerFactory;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/// The fields a Data Splitter reads further into named parts of its own (a syslog line's message read by a body
/// regex naming its groups), with those parts' names: from a splitter spec's regex bodies, or from a saved Data
/// Splitter's XML, where a `<group value="$n">` reads the match a sibling `<data name="message" value="$n"/>` writes.
/// Parts named by the text itself (`<data name="$1" .../>`, a key/value body) aren't known from the splitter, and
/// aren't listed.
final class SplitterBodies {

    private static final LambdaLogger LOGGER = LambdaLoggerFactory.getLogger(SplitterBodies.class);

    private static final String GROUP = "group";
    private static final String DATA = "data";
    private static final String NAME = "name";
    private static final String VALUE = "value";
    private static final String REGEX = "regex";

    private SplitterBodies() {
        // Static only.
    }

    /// @param spec The splitter's spec, or null.
    /// @return Each field the splitter reads further into named parts, with the parts' names, in the order the
    /// splitter reads them; none for a spec with no such body.
    static Map<String, List<String>> of(final SplitterSpec spec) {
        final Map<String, List<String>> out = new LinkedHashMap<>();
        if (spec == null) {
            return out;
        }
        if (SplitterSpec.CONVERTER.equals(spec.kind())) {
            out.putAll(ofConverter(spec.converter()));
            return out;
        }
        if (spec.body() != null && spec.bodyField() != null && REGEX.equals(spec.body().kind())
            && !spec.body().names().isEmpty()) {
            out.put(spec.bodyField(), List.copyOf(spec.body().names()));
        }
        if (spec.body() != null) {
            out.putAll(of(spec.body()));
        }
        if (spec.parts() != null) {
            spec.parts().forEach(part -> out.putAll(of(part)));
        }
        return out;
    }

    /// @param converter A Data Splitter's XML.
    /// @return Each field its groups read further into parts named in the XML, with those names; none for XML that
    /// doesn't parse.
    static Map<String, List<String>> ofConverter(final String converter) {
        final Map<String, List<String>> out = new LinkedHashMap<>();
        final XmlElement root;
        try {
            root = XmlParser.parse(converter, true, true);
        } catch (final XmlParser.XmlParseException e) {
            LOGGER.debug("A Data Splitter that doesn't parse: no bodies read from it");
            return out;
        }
        for (final XmlElement group : root.iterElements()) {
            final String match = group.get(VALUE);
            final XmlElement parent = group.parent();
            if (!GROUP.equals(group.localName()) || match == null || parent == null) {
                continue;
            }
            final List<String> parts = literalNames(group);
            if (parts.isEmpty()) {
                continue;
            }
            for (final XmlElement sibling : parent.childElements()) {
                final String field = sibling.get(NAME);
                if (DATA.equals(sibling.localName()) && match.equals(sibling.get(VALUE)) && isLiteral(field)) {
                    out.computeIfAbsent(field, k -> new ArrayList<>()).addAll(parts);
                }
            }
        }
        return out;
    }

    // The names a group's data elements give literally, at any depth.
    private static List<String> literalNames(final XmlElement group) {
        final List<String> names = new ArrayList<>();
        for (final XmlElement element : group.iterElements()) {
            final String name = element.get(NAME);
            if (element != group && DATA.equals(element.localName()) && isLiteral(name) && !names.contains(name)) {
                names.add(name);
            }
        }
        return names;
    }

    // A name written as it is, not taken from a match (`$1`).
    private static boolean isLiteral(final String name) {
        return name != null && !name.isBlank() && !name.contains("$");
    }
}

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

package stroom.ai.impl.tools.sample;

import com.fasterxml.jackson.core.JsonFactory;
import com.fasterxml.jackson.core.JsonParser;
import com.fasterxml.jackson.core.JsonStreamContext;
import com.fasterxml.jackson.core.JsonToken;

import java.io.IOException;
import java.io.StringReader;
import java.util.ArrayDeque;
import java.util.Deque;
import java.util.HashMap;
import java.util.Map;
import java.util.Optional;
import javax.xml.stream.XMLInputFactory;
import javax.xml.stream.XMLStreamConstants;
import javax.xml.stream.XMLStreamException;
import javax.xml.stream.XMLStreamReader;

/// Where a document's records sit as Stroom's parser writes it, for a SplitFilter's `splitDepth` (its root element at
/// depth 1), and how many elements the one document holds, against the XSLT step's limit
/// (`stroom.pipeline.xslt.maxElements`, [#MAX_ELEMENTS] by default: past it, the step stops with a fatal error).
///
/// The records are the shallowest elements that repeat under one parent: the same name (and, for the JSON parser's
/// output, the same key: an array's items have none), e.g. an XML document's event elements, or a JSON array's
/// items.
public final class RecordDepth {

    /// The XSLT step's default limit on one document's elements (Stroom's `XsltConfig`).
    public static final long MAX_ELEMENTS = 1_000_000L;
    private static final JsonFactory JSON = new JsonFactory();

    private RecordDepth() {
        // Static only.
    }

    /// @param xml An XML document's text.
    /// @return Its records' depth and its element count, as far as it reads; empty if it isn't XML.
    public static Optional<Found> ofXml(final String xml) {
        final XMLInputFactory factory = XMLInputFactory.newFactory();
        factory.setProperty(XMLInputFactory.SUPPORT_DTD, false);
        factory.setProperty(XMLInputFactory.IS_SUPPORTING_EXTERNAL_ENTITIES, false);
        final Walk walk = new Walk();
        try {
            final XMLStreamReader reader = factory.createXMLStreamReader(new StringReader(xml));
            try {
                while (reader.hasNext()) {
                    final int event = reader.next();
                    if (event == XMLStreamConstants.START_ELEMENT) {
                        walk.start(reader.getLocalName() + keyOf(reader));
                    } else if (event == XMLStreamConstants.END_ELEMENT) {
                        walk.end();
                    }
                }
            } finally {
                reader.close();
            }
        } catch (final XMLStreamException | RuntimeException e) {
            // Read as far as it went: a document cut short still says where its records sit.
            if (walk.elements == 0) {
                return Optional.empty();
            }
        }
        return Optional.of(walk.found());
    }

    /// @param json    JSON text: a document, or several (JSON lines).
    /// @param addRoot Whether the JSON parser wraps it in a root map (its `addRootObject`, true by default).
    /// @return Its records' depth and its element count as the JSON parser writes it, as far as it reads; empty if
    /// it isn't JSON.
    public static Optional<Found> ofJson(final String json, final boolean addRoot) {
        final Walk walk = new Walk();
        if (addRoot) {
            walk.start("map");
        }
        try (final JsonParser parser = JSON.createParser(json)) {
            JsonToken token;
            while ((token = parser.nextToken()) != null) {
                // A value's key is its field's name inside an object; an array's items have none.
                final JsonStreamContext context = token == JsonToken.START_OBJECT || token == JsonToken.START_ARRAY
                        ? parser.getParsingContext().getParent()
                        : parser.getParsingContext();
                final String key = context != null && context.inObject()
                        ? "@" + context.getCurrentName()
                        : "";
                switch (token) {
                    case START_OBJECT -> walk.start("map" + key);
                    case START_ARRAY -> walk.start("array" + key);
                    case END_OBJECT, END_ARRAY -> walk.end();
                    case FIELD_NAME -> {
                        // The key of the value after it.
                    }
                    default -> {
                        walk.start("value" + key);
                        walk.end();
                    }
                }
            }
        } catch (final IOException | RuntimeException e) {
            if (walk.elements == (addRoot
                    ? 1
                    : 0)) {
                return Optional.empty();
            }
        }
        return Optional.of(walk.found());
    }

    // The JSON parser's output names a value by its key attribute: part of what tells siblings apart.
    private static String keyOf(final XMLStreamReader reader) {
        final String key = reader.getAttributeValue(null, "key");
        return key == null
                ? ""
                : "@" + key;
    }


    // --------------------------------------------------------------------------------


    /// Where a document's records sit and how big it is.
    ///
    /// @param depth    The depth of the shallowest elements that repeat under one parent (the root is 1), or 0 when
    ///                 none repeat.
    /// @param elements How many elements the document holds, as read.
    public record Found(int depth, long elements) {

        /// @return True if the one document holds more elements than the XSLT step's default limit.
        public boolean overLimit() {
            return elements > MAX_ELEMENTS;
        }
    }

    // A walk through a document's elements: how deep, how many, and the shallowest depth a name repeats at.
    private static final class Walk {

        private final Deque<Map<String, Integer>> children = new ArrayDeque<>();
        private long elements;
        private int recordDepth;

        private void start(final String identity) {
            elements++;
            final int depth = children.size() + 1;
            final Map<String, Integer> siblings = children.peek();
            if (siblings != null && siblings.merge(identity, 1, Integer::sum) == 2
                && (recordDepth == 0 || depth < recordDepth)) {
                recordDepth = depth;
            }
            children.push(new HashMap<>());
        }

        private void end() {
            if (!children.isEmpty()) {
                children.pop();
            }
        }

        private Found found() {
            return new Found(recordDepth, elements);
        }
    }
}

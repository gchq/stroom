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

package stroom.pipeline.reader;

import stroom.pipeline.DefaultLocationFactory;
import stroom.pipeline.errorhandler.ErrorReceiverProxy;
import stroom.pipeline.errorhandler.StoredErrorReceiver;

import java.io.IOException;
import java.io.Reader;
import java.io.StringReader;
import java.io.StringWriter;
import java.io.UncheckedIOException;
import java.util.Map;

/// Runs Stroom's own FindReplaceFilterElement over text, its properties set as a pipeline sets them (in this package,
/// for its insertFilter): what the tools' readers write is checked against what Stroom does with it.
public final class FindReplaceFilterRuns {

    private FindReplaceFilterRuns() {
        // Static only.
    }

    /// @param properties The element's properties, by name, as the tools write them (text and booleans).
    /// @param input      The text.
    /// @return The text as the filter gives it on.
    public static String run(final Map<String, Object> properties, final String input) {
        final FindReplaceFilterElement element = new FindReplaceFilterElement(new DefaultLocationFactory(),
                new ErrorReceiverProxy(new StoredErrorReceiver()));
        properties.forEach((name, value) -> {
            final String text = String.valueOf(value);
            switch (name) {
                case "find" -> element.setFind(text);
                case "replacement" -> element.setReplacement(text);
                case "regex" -> element.setRegex(Boolean.parseBoolean(text));
                case "escapeFind" -> element.setEscapeFind(Boolean.parseBoolean(text));
                case "escapeReplacement" -> element.setEscapeReplacement(Boolean.parseBoolean(text));
                case "dotAll" -> element.setDotAll(Boolean.parseBoolean(text));
                default -> throw new IllegalArgumentException("Not set in this run: " + name);
            }
        });
        final Reader reader = element.insertFilter(new StringReader(input));
        final StringWriter writer = new StringWriter();
        try {
            reader.transferTo(writer);
        } catch (final IOException e) {
            throw new UncheckedIOException(e);
        }
        return writer.toString();
    }
}

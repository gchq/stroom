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

import stroom.pipeline.DefaultLocationFactory;
import stroom.pipeline.errorhandler.ErrorHandlerAdaptor;
import stroom.pipeline.errorhandler.ErrorReceiver;
import stroom.pipeline.xml.converter.ds3.ConfigFilter;
import stroom.pipeline.xml.converter.ds3.DS3Parser;
import stroom.pipeline.xml.converter.ds3.RootFactory;
import stroom.pipeline.xml.converter.ds3.ref.VarMap;
import stroom.util.logging.LambdaLogger;
import stroom.util.logging.LambdaLoggerFactory;
import stroom.util.logging.LogUtil;
import stroom.util.shared.ElementId;
import stroom.util.shared.ErrorType;
import stroom.util.shared.Location;
import stroom.util.shared.Severity;
import stroom.util.xml.SAXParserFactoryFactory;

import org.xml.sax.Attributes;
import org.xml.sax.InputSource;
import org.xml.sax.XMLReader;
import org.xml.sax.helpers.DefaultHandler;

import java.io.StringReader;
import java.time.Duration;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Deque;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import javax.xml.parsers.SAXParserFactory;

/// A Data Splitter run by Stroom's own parser (the DSParser element's [DS3Parser]) on sample text: the records it
/// writes and the errors it reports. [SplitterDryRun] re-implements the subset of Data Splitter the generator
/// writes, and differs from Stroom where it hasn't followed it (seen in testing: records over the read buffer lost
/// in processing, and cells Stroom trims kept untrimmed); this is what processing will do. [#run(String, String)]
/// reads the converter without the schema check the pipeline also makes; [#run(DataSplitterSchema, String, List)]
/// makes it first, as the DSParser element does ([DataSplitterSchema]).
public final class StroomSplitterRun {

    private static final LambdaLogger LOGGER = LambdaLoggerFactory.getLogger(StroomSplitterRun.class);

    /// How long a run may take: Stroom's regexes can't be stopped part-way, so a run that takes longer is left
    /// to finish on its own (a daemon thread) and reported as too slow.
    public static final Duration TIME_LIMIT = Duration.ofSeconds(20);
    /// The most errors kept.
    public static final int MAX_ERRORS = 20;
    private static final SAXParserFactory PARSER_FACTORY = SAXParserFactoryFactory.newInstance();
    private static final ElementId ELEMENT_ID = new ElementId("dsParser");
    private static final ExecutorService RUNNER = Executors.newCachedThreadPool(runnable -> {
        final Thread thread = new Thread(runnable, "stroom-splitter-run");
        thread.setDaemon(true);
        return thread;
    });

    private StroomSplitterRun() {
        // Static only.
    }

    /// @param converter The Data Splitter's XML.
    /// @param text      The text to parse.
    /// @return What Stroom's parser made of it.
    public static Result run(final String converter, final String text) {
        return run(converter, text, TIME_LIMIT);
    }

    /// @param converter The Data Splitter's XML.
    /// @param text      The text to parse.
    /// @param limit     How long it may take.
    /// @return What Stroom's parser made of it; a converter Stroom can't read, or a run over the limit, as an error
    /// with no records.
    public static Result run(final String converter, final String text, final Duration limit) {
        final Future<Result> future = RUNNER.submit(() -> parse(converter, text));
        try {
            return future.get(limit.toMillis(), TimeUnit.MILLISECONDS);
        } catch (final TimeoutException e) {
            future.cancel(true);
            return Result.failed("Stroom's parser took over " + limit.toSeconds() + " s on the sample: a pattern "
                                 + "backtracks too much, so processing would be as slow");
        } catch (final InterruptedException e) {
            Thread.currentThread().interrupt();
            future.cancel(true);
            return Result.failed("Interrupted while Stroom's parser ran");
        } catch (final ExecutionException e) {
            final Throwable cause = e.getCause() == null
                    ? e
                    : e.getCause();
            LOGGER.debug(() -> LogUtil.message("Stroom's parser failed: {}", cause.getMessage()), cause);
            return Result.failed("Stroom couldn't run the converter: " + cause.getMessage());
        }
    }

    /// The converter checked against the Data Splitter schema, as the DSParser element checks it, then run on each
    /// text. A converter Stroom would not run at all (no namespace or schema location, no schema held) is not run:
    /// each text's result is that problem, with no records, as processing fails the stream. Schema errors that
    /// don't stop it come first among the first text's errors, as processing reports them before the records.
    ///
    /// @param schema    The Data Splitter schema.
    /// @param converter The Data Splitter's XML.
    /// @param texts     The texts to parse.
    /// @return What Stroom's parser made of each text, in order.
    public static List<Result> run(final DataSplitterSchema schema,
                                   final String converter,
                                   final List<String> texts) {
        final DataSplitterSchema.Check check = schema.check(converter);
        final List<Result> results = new ArrayList<>();
        for (final String text : texts) {
            if (check.fatal()) {
                results.add(new Result(List.of(), check.problems(), check.problems().size()));
                continue;
            }
            final Result run = run(converter, text);
            if (results.isEmpty() && !check.valid()) {
                final List<String> errors = new ArrayList<>(check.problems());
                errors.addAll(run.errors());
                results.add(new Result(run.records(), errors.subList(0, Math.min(MAX_ERRORS, errors.size())),
                        run.total() + check.problems().size(), run.repeats()));
            } else {
                results.add(run);
            }
        }
        return results;
    }

    /// Reads the converter as Stroom's parser does before it runs it: what it can't make of it (e.g. a regex
    /// pattern that doesn't compile, an unknown root element) without any text to run it on.
    ///
    /// @param converter The Data Splitter's XML.
    /// @return Why Stroom couldn't read it, or empty.
    public static Optional<String> unreadable(final String converter) {
        try {
            configure(converter);
            return Optional.empty();
        } catch (final Exception e) {
            LOGGER.debug(() -> LogUtil.message("Stroom can't read the converter: {}", e.getMessage()), e);
            return Optional.of("Stroom can't read the converter: " + e.getMessage());
        }
    }

    private static RootFactory configure(final String converter) throws Exception {
        final RootFactory factory = new RootFactory();
        final XMLReader configReader = PARSER_FACTORY.newSAXParser().getXMLReader();
        configReader.setContentHandler(new ConfigFilter(factory));
        configReader.parse(new InputSource(new StringReader(converter)));
        factory.compile();
        return factory;
    }

    private static Result parse(final String converter, final String text) throws Exception {
        final RootFactory factory = configure(converter);

        final Errors errors = new Errors();
        final Records records = new Records();
        final DS3Parser parser = new DS3Parser(factory.newInstance(new VarMap()), RootFactory.MIN_BUFFER_SIZE,
                factory.getBufferSize());
        parser.setContentHandler(records);
        parser.setErrorHandler(new ErrorHandlerAdaptor(ELEMENT_ID, new DefaultLocationFactory(), errors));
        parser.parse(new InputSource(new StringReader(text)));
        return new Result(records.records, errors.messages, errors.total, records.repeats);
    }


    // --------------------------------------------------------------------------------


    /// What Stroom's parser made of the text.
    ///
    /// @param records The records, each its data elements' names to values (the first, when a name is given
    ///                again; nested data by its own name; one with no name by its place, [PositionalColumns]), in
    ///                order.
    /// @param errors  The errors and warnings it reported (at most [#MAX_ERRORS]), each with its line and column.
    /// @param total   How many it reported in all.
    /// @param repeats Each record's values of a name it gives more than once (by the name it is read under), each
    ///                value in order, `records` holding the first; empty where none, by position as `records`.
    public record Result(List<Map<String, String>> records,
                         List<String> errors,
                         int total,
                         List<Map<String, List<String>>> repeats) {

        /// A result whose records give no name more than once.
        ///
        /// @param records The records.
        /// @param errors  The errors and warnings.
        /// @param total   How many it reported in all.
        public Result(final List<Map<String, String>> records, final List<String> errors, final int total) {
            this(records, errors, total, List.of());
        }

        /// @param n A record's position.
        /// @return Its names given more than once, each with its values in order ([#repeats()]); empty when none.
        public Map<String, List<String>> repeatsOf(final int n) {
            return n < repeats.size()
                    ? repeats.get(n)
                    : Map.of();
        }

        /// @param message Why there are no records.
        /// @return A result of no records, with the message as its error.
        static Result failed(final String message) {
            return new Result(List.of(), List.of(message), 1);
        }

        /// @return Whether it reported nothing.
        public boolean clean() {
            return total == 0;
        }
    }

    // The records the parser writes, in records:2.
    private static final class Records extends DefaultHandler {

        private final List<Map<String, String>> records = new ArrayList<>();
        // Each record's values of a path given more than once, in order (empty where none).
        private final List<Map<String, List<String>>> repeats = new ArrayList<>();
        // The data elements open, outermost first: a nested one is named by its path (SYSCALL/exe), as a mapping
        // field reads it.
        private final Deque<OpenData> open = new ArrayDeque<>();
        // How many data elements the record holds directly, so far: a data element with no name is kept by its
        // place among them.
        private int topLevel;
        private Map<String, String> current;
        private Map<String, List<String>> currentRepeats;

        @Override
        public void startElement(final String uri,
                                 final String localName,
                                 final String qName,
                                 final Attributes attributes) {
            final String name = localName == null || localName.isEmpty()
                    ? qName
                    : localName;
            if ("record".equals(name)) {
                current = new LinkedHashMap<>();
                currentRepeats = new LinkedHashMap<>();
                open.clear();
                topLevel = 0;
            } else if ("data".equals(name) && current != null) {
                final String dataName = attribute(attributes, "name");
                final String value = attribute(attributes, "value");
                final int place;
                if (open.isEmpty()) {
                    place = ++topLevel;
                } else {
                    open.peekLast().parent = true;
                    place = ++open.peekLast().children;
                }
                // A data element with no name (a cell past the heading, a positional spec's cells) is kept by its
                // place among its parent's data elements, as data[n] reads it.
                final String path = (open.isEmpty()
                        ? ""
                        : open.peekLast().path + "/") + (dataName == null || dataName.isEmpty()
                        ? PositionalColumns.key(place)
                        : dataName);
                final boolean added = !current.containsKey(path);
                if (!added && value != null) {
                    // Given again: Stroom writes a data element for each (a heading given twice, or two alike once
                    // Stroom trims them), each value kept.
                    currentRepeats.computeIfAbsent(path, again -> new ArrayList<>(List.of(current.get(again))))
                            .add(value);
                }
                current.putIfAbsent(path, value == null
                        ? ""
                        : value);
                open.addLast(new OpenData(path, value == null && added));
            }
        }

        // The record's repeated paths by the names they are read under (FieldNames).
        private Map<String, List<String>> readRepeats() {
            if (currentRepeats.isEmpty()) {
                return Map.of();
            }
            final Map<String, String> named = FieldNames.names(current.keySet());
            final Map<String, List<String>> out = new LinkedHashMap<>();
            currentRepeats.forEach((path, values) -> out.put(named.getOrDefault(path, path), List.copyOf(values)));
            return out;
        }

        // By index: Stroom's DataAttributes fails on a name it doesn't hold (an empty value has no value
        // attribute) rather than returning null.
        private static String attribute(final Attributes attributes, final String name) {
            for (int i = 0; i < attributes.getLength(); i++) {
                final String local = attributes.getLocalName(i);
                if (name.equals(local == null || local.isEmpty()
                        ? attributes.getQName(i)
                        : local)) {
                    return attributes.getValue(i);
                }
            }
            return null;
        }

        @Override
        public void endElement(final String uri, final String localName, final String qName) {
            final String name = localName == null || localName.isEmpty()
                    ? qName
                    : localName;
            if ("data".equals(name) && !open.isEmpty()) {
                final OpenData data = open.removeLast();
                if (data.parent && data.valueless) {
                    // Only a parent of other data (a line's name): its children are the fields.
                    current.remove(data.path);
                }
            }
            if ("record".equals(name) && current != null) {
                // Named as the tools read a record's fields: white space normalised, a name clashing with another
                // once normalised kept as written (FieldNames).
                records.add(FieldNames.normalised(current));
                repeats.add(readRepeats());
                current = null;
            }
        }

        // A data element open: its path, whether it had no value (and was the first by that path), and whether data
        // elements are nested in it.
        private static final class OpenData {

            private final String path;
            private final boolean valueless;
            private boolean parent;
            private int children;

            private OpenData(final String path, final boolean valueless) {
                this.path = path;
                this.valueless = valueless;
            }
        }
    }

    // The errors and warnings the parser reports.
    private static final class Errors implements ErrorReceiver {

        private final List<String> messages = Collections.synchronizedList(new ArrayList<>());
        private int total;

        @Override
        public void log(final Severity severity,
                        final Location location,
                        final ElementId elementId,
                        final String message,
                        final ErrorType errorType,
                        final Throwable e) {
            if (severity == null || severity.lessThan(Severity.WARNING)) {
                return;
            }
            total++;
            if (messages.size() < MAX_ERRORS) {
                messages.add((location == null
                        ? ""
                        : "line " + location.getLineNo() + ", column " + location.getColNo() + ": ")
                             + severity.getDisplayValue() + ": " + message);
            }
        }
    }
}

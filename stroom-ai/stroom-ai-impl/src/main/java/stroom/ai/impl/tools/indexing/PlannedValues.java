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

package stroom.ai.impl.tools.indexing;

import stroom.ai.impl.tools.validation.XsltExpressions;
import stroom.util.shared.NullSafe;

import net.sf.saxon.s9api.QName;
import net.sf.saxon.s9api.SaxonApiException;
import net.sf.saxon.s9api.XPathExecutable;
import net.sf.saxon.s9api.XPathSelector;
import net.sf.saxon.s9api.XdmItem;
import net.sf.saxon.s9api.XdmNode;
import net.sf.saxon.s9api.XdmNodeKind;
import net.sf.saxon.s9api.XdmValue;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.regex.Matcher;

/// The values an index plan's indexing XSLT writes for each event, read from the Events themselves by each field's
/// source path, as [ElasticDocument] and [IndexingXslt] write them: the events `drop_when` drops left out, the
/// stand-ins left out (or written as null) passed over, each field's value expression evaluated as the XSLT
/// evaluates it (the same function, compiled by [XsltExpressions]), a field of one value
/// written as all its source's values joined by a space (as `xsl:value-of` writes them), and a field of several
/// values as each (once each, for a union of paths). The index name's variables are evaluated the same way
/// ([#indexNames()]). So verify_index can count what a search of the index must find
/// without asking the index (an agent taking "every expected count from the index itself" would verify the index
/// against itself).
///
/// A field whose values aren't the Events' own (a shared template's call, StreamId and EventId, an analysed text
/// field, a date the index converts, an object made distinct by a key) has no values here: [#written] says why.
public final class PlannedValues {

    // An event's TypeId, as drop_when's report reads it.
    private static final String TYPE_ID = "string((EventDetail/TypeId)[1])";
    private static final QName DATA_NAME = new QName("Name");
    private static final QName DATA_VALUE = new QName("Value");

    private final FieldPlan plan;
    private final List<XdmNode> events;
    private final List<Integer> eventsPerRecord;
    private final int dropped;
    private final Map<String, int[]> byType;
    private final String unreadable;
    private final Map<String, XPathExecutable> compiled = new HashMap<>();
    private final Map<String, XsltExpressions.Compiled> functionsByNamespace = new HashMap<>();
    private PlanExpressions expressions;

    private PlannedValues(final FieldPlan plan,
                          final List<XdmNode> events,
                          final List<Integer> eventsPerRecord,
                          final int dropped,
                          final Map<String, int[]> byType,
                          final String unreadable) {
        this.plan = plan;
        this.events = events;
        this.eventsPerRecord = eventsPerRecord;
        this.dropped = dropped;
        this.byType = byType;
        this.unreadable = unreadable;
    }

    /// Reads Events records, each an `<Events>` document of one or more `<Event>`s, as the plan's XSLT reads them.
    ///
    /// @param plan    The index plan.
    /// @param records The records, in stream order; one that is null or isn't XML counts as a record of no events.
    /// @return The events the plan's XSLT indexes, or one that can't be read (its `drop_when` doesn't compile).
    public static PlannedValues of(final FieldPlan plan, final List<String> records) {
        final List<XdmNode> kept = new ArrayList<>();
        final List<Integer> perRecord = new ArrayList<>();
        int dropped = 0;
        final Map<String, XPathExecutable> drops = new HashMap<>();
        // Each TypeId's events read and those dropped, where drop_when is set.
        final Map<String, int[]> byType = new LinkedHashMap<>();
        for (final String record : NullSafe.list(records)) {
            final List<XdmNode> events = record == null
                    ? List.of()
                    : events(record);
            perRecord.add(events.size());
            for (final XdmNode event : events) {
                boolean drop = false;
                try {
                    if (!plan.dropWhen().isEmpty()) {
                        final XPathSelector test = executable(drops, namespace(event), dropTest(plan)).load();
                        test.setContextItem(event);
                        drop = test.effectiveBooleanValue();
                    }
                } catch (final SaxonApiException e) {
                    return new PlannedValues(plan, List.of(), perRecord, 0, Map.of(), "its drop_when can't be read ("
                                                                                      + e.getMessage() + ")");
                }
                if (!plan.dropWhen().isEmpty()) {
                    final int[] counts = byType.computeIfAbsent(typeId(drops, event), type -> new int[2]);
                    counts[0]++;
                    if (drop) {
                        counts[1]++;
                    }
                }
                if (drop) {
                    dropped++;
                } else {
                    kept.add(event);
                }
            }
        }
        return new PlannedValues(plan, kept, perRecord, dropped, byType, null);
    }

    // An event's TypeId, or empty for none.
    private static String typeId(final Map<String, XPathExecutable> cache, final XdmNode event) {
        try {
            final XPathSelector selector = executable(cache, namespace(event), TYPE_ID).load();
            selector.setContextItem(event);
            return selector.evaluateSingle().getStringValue().strip();
        } catch (final SaxonApiException | RuntimeException e) {
            return "";
        }
    }

    /// @return The events indexed (the drop_when ones left out).
    public int indexed() {
        return events.size();
    }

    /// @return The events drop_when drops.
    public int dropped() {
        return dropped;
    }

    /// Where the plan has a `drop_when`, each TypeId of the events read (empty for an event without one) with its
    /// events read and those `drop_when` drops, in the order first met.
    ///
    /// @return Each TypeId's events read and dropped; none without `drop_when`.
    public List<TypeDrops> dropsByType() {
        final List<TypeDrops> out = new ArrayList<>();
        byType.forEach((type, counts) -> out.add(new TypeDrops(type, counts[0], counts[1])));
        return out;
    }

    /// @return Why the events can't be read as the plan's XSLT reads them (its `drop_when` doesn't compile), or null
    /// when they can.
    public String unreadable() {
        return unreadable;
    }

    /// @return How many events each record held, in order.
    public List<Integer> eventsPerRecord() {
        return List.copyOf(eventsPerRecord);
    }

    /// Each indexed event's leaf values by path, as plan sources name them: an element's text by its steps
    /// (`EventDetail/Authenticate/Outcome/Reason`), a Data element's value by its Name
    /// (`EventDetail/Delete/Data[@Name='SessionId']/@Value`), nested Data below it the same way.
    ///
    /// @return One map per indexed event, in order, of each path to its values in document order.
    public List<Map<String, List<String>>> leaves() {
        final List<Map<String, List<String>>> out = new ArrayList<>();
        for (final XdmNode event : events) {
            final Map<String, List<String>> found = new LinkedHashMap<>();
            leaves(event, "", found);
            out.add(found);
        }
        return out;
    }

    /// @param fieldName A field of the index, as the plan names it (a field of objects' items as `users.login`).
    /// @return Each indexed event's values for it, in order (none for an event without it), or why they can't be
    /// read from the Events.
    public Written written(final String fieldName) {
        return read(fieldName, true);
    }

    /// As [#written], for whether each event has a value at all: a text or date field's values are read too, as
    /// the Events hold them.
    ///
    /// @param fieldName A field of the index, as the plan names it.
    /// @return Each indexed event's values for it, or why they can't be read from the Events.
    public Written present(final String fieldName) {
        return read(fieldName, false);
    }

    private Written read(final String fieldName, final boolean asSearched) {
        if (unreadable != null) {
            return Written.unknown("the plan's " + unreadable);
        }
        final Optional<PlannedField> field = plan.leafFields().stream()
                .filter(leaf -> leaf.name().equals(fieldName))
                .findFirst();
        if (field.isEmpty()) {
            return Written.unknown(fieldName + " isn't a field of the plan kept with the indexing XSLT (a shared "
                                   + "template's, or one the XSLT computes): its value can't be read from the "
                                   + "Events");
        }
        if (field.get().isConstant()) {
            // The value the user asked for, in every document: Elasticsearch fills it from the mapping, Lucene's
            // indexing XSLT writes it.
            final List<List<String>> every = events.stream()
                    .map(event -> List.of(field.get().constant()))
                    .toList();
            return new Written(constantSource(field.get()), every, null);
        }
        final String why = notTheEventsOwn(field.get(), asSearched);
        if (why != null) {
            return Written.unknown(why);
        }
        // A stand-in chosen for some fields only applies to those, as the indexing XSLT writes them.
        final List<String> leftOut = plan.standIns(Discovery.LEAVE_OUT, fieldName);
        final List<String> asNull = plan.isElasticsearch()
                ? plan.standIns(Discovery.NULL, fieldName)
                : List.of();
        final List<List<String>> out = new ArrayList<>();
        for (final XdmNode event : events) {
            final List<String> raw = new ArrayList<>();
            final List<String> values = new ArrayList<>();
            try {
                for (final XdmItem item : selected(field.get(), event)) {
                    final String value = item.getStringValue();
                    if (!leftOut.contains(normalised(value))) {
                        raw.add(value);
                        values.addAll(field.get().hasExpression()
                                ? evaluated(field.get().expression(), event, item)
                                : List.of(value));
                    }
                }
            } catch (final SaxonApiException e) {
                return Written.unknown("its source " + field.get().source() + " can't be read (" + e.getMessage()
                                       + ")");
            } catch (final XsltExpressions.Failure e) {
                return Written.unknown("its value " + field.get().expression() + " fails (" + e.getMessage() + ")");
            }
            out.add(asWritten(field.get(), raw, values, asNull));
        }
        return new Written(field.get().source(), out, null);
    }

    /// The index each indexed event's document goes to: the index name with each variable its value for the event,
    /// evaluated as the indexing XSLT evaluates it.
    ///
    /// @return Each index name with the events going to it, in the order first met; the index name alone (with
    /// every event) without variables.
    /// @throws XsltExpressions.Failure if a variable's expression fails on an event.
    public Map<String, Integer> indexNames() throws XsltExpressions.Failure {
        final Map<String, Integer> out = new LinkedHashMap<>();
        for (final XdmNode event : events) {
            final Map<String, String> values = new LinkedHashMap<>();
            for (final IndexVariable variable : plan.indexVariables()) {
                final List<String> given = functions(namespace(event))
                        .evaluate(expressions().definition(variable).name(), event);
                values.put(variable.name(), given.isEmpty()
                        ? variable.otherwise()
                        : given.getFirst());
            }
            final String name = IndexNamePatterns.VARIABLE.matcher(plan.indexName()).replaceAll(match ->
                    Matcher.quoteReplacement(values.getOrDefault(match.group(1), match.group())));
            out.merge(name, 1, Integer::sum);
        }
        return out;
    }

    /// What each field with a value expression writes over the indexed events, as a draft shows it: how many events
    /// it writes a value for, the first distinct values, and how many of its values are the source's own unchanged
    /// (a replace() whose pattern didn't match gives its input back).
    ///
    /// @param most The most distinct values to give of each.
    /// @return One per field with a value expression (an item of objects by its full name), in the plan's order.
    /// @throws XsltExpressions.Failure if an expression fails on an event's value.
    public List<Sampled> expressionSamples(final int most) throws XsltExpressions.Failure {
        final List<Sampled> out = new ArrayList<>();
        for (final PlannedField field : plan.leafFields()) {
            if (!field.hasExpression() || field.source().startsWith("@")) {
                continue;
            }
            int withValue = 0;
            int unchanged = 0;
            int given = 0;
            final Set<String> distinct = new LinkedHashSet<>();
            for (final XdmNode event : events) {
                boolean any = false;
                try {
                    for (final XdmItem item : selected(field, event)) {
                        final List<String> values = evaluated(field.expression(), event, item);
                        for (final String value : values) {
                            any = true;
                            given++;
                            if (value.equals(item.getStringValue())) {
                                unchanged++;
                            }
                            if (distinct.size() < most) {
                                distinct.add(value);
                            }
                        }
                    }
                } catch (final SaxonApiException e) {
                    // The source compiled when the plan was read; a source that can't be read gives nothing here.
                    break;
                }
                if (any) {
                    withValue++;
                }
            }
            out.add(new Sampled(field.name(), field.source(), field.expression(), withValue, events.size(), given,
                    unchanged, List.copyOf(distinct)));
        }
        return out;
    }

    // The nodes (or values) a field's source selects in an event.
    private XdmValue selected(final PlannedField field, final XdmNode event) throws SaxonApiException {
        final XPathSelector selector = executable(compiled, namespace(event), field.source()).load();
        selector.setContextItem(event);
        return selector.evaluate();
    }

    // The values a value expression gives from one value of its field's source.
    private List<String> evaluated(final String expression,
                                   final XdmNode event,
                                   final XdmItem value) throws XsltExpressions.Failure {
        return functions(namespace(event)).evaluate(expressions().definition(expression).name(), value);
    }

    private PlanExpressions expressions() {
        if (expressions == null) {
            expressions = PlanExpressions.of(plan);
        }
        return expressions;
    }

    // The plan's functions compiled for Events in a namespace, once.
    private XsltExpressions.Compiled functions(final String namespace) {
        return functionsByNamespace.computeIfAbsent(namespace, ns ->
                XsltExpressions.compile(ns, expressions().definitions(), expressions().declared()));
    }

    /// @param field A constant field.
    /// @return Where its values come from, as a finding says it.
    public static String constantSource(final PlannedField field) {
        return "the constant '" + field.constant() + "', in every document";
    }

    // The values the XSLT writes from those the source selects (raw), as its value expression gives them (values).
    private static List<String> asWritten(final PlannedField field,
                                          final List<String> raw,
                                          final List<String> values,
                                          final List<String> asNull) {
        if (raw.isEmpty()) {
            return List.of();
        }
        final List<String> transformed = values;
        if (transformed.isEmpty()) {
            return List.of();
        }
        if (!field.multiple()) {
            // A stand-in the user chose to write as null: the field is null, holding no value.
            if (asNull.contains(normalised(raw.getFirst()))) {
                return List.of();
            }
            return List.of(String.join(" ", transformed));
        }
        return FieldPlans.branches(field.source()).size() > 1
                ? List.copyOf(new LinkedHashSet<>(transformed))
                : transformed;
    }

    // Why a field's values aren't the Events' own, or null when they are.
    private String notTheEventsOwn(final PlannedField field, final boolean asSearched) {
        if (field.source().startsWith("@")) {
            return field.name() + " is written by Stroom (" + field.source() + "), not read from the Events";
        }
        if (field.isDynamic()) {
            return field.name() + " is mapped dynamically: one object of a nested Data's names and values, each name "
                   + "a field of its own (" + field.name() + ".<name>), not a value of its own";
        }
        if (!asSearched) {
            return null;
        }
        if ("text".equals(field.type())) {
            return field.name() + " is analysed text: the index holds its words, not the value the Events hold";
        }
        if ("date".equals(field.type())) {
            return field.name() + " is a date the index converts: its value there isn't the Events' text";
        }
        final boolean distinct = plan.fields().stream()
                .anyMatch(parent -> parent.isObjects() && NullSafe.isNonBlankString(parent.distinctBy())
                                    && field.name().startsWith(parent.name() + "."));
        if (distinct) {
            return field.name() + " is an item of objects made distinct by a key, which leaves some elements out";
        }
        return null;
    }

    private static String dropTest(final FieldPlan plan) {
        return String.join(" or ", plan.dropWhen().stream().map(test -> "(" + test + ")").toList());
    }

    private static XPathExecutable executable(final Map<String, XPathExecutable> cache,
                                              final String namespace,
                                              final String expression) throws SaxonApiException {
        final String key = namespace + "\n" + expression;
        XPathExecutable executable = cache.get(key);
        if (executable == null) {
            executable = XsltExpressions.xpath(namespace).compile(expression);
            cache.put(key, executable);
        }
        return executable;
    }

    // A record's Event elements, in the namespace of its Events.
    private static List<XdmNode> events(final String record) {
        final XdmNode document;
        try {
            document = XsltExpressions.parse(record);
        } catch (final SaxonApiException e) {
            return List.of();
        }
        final List<XdmNode> events = new ArrayList<>();
        for (final XdmNode node : document.children()) {
            if (node.getNodeKind() == XdmNodeKind.ELEMENT) {
                collect(node, events);
            }
        }
        return events;
    }

    private static void collect(final XdmNode element, final List<XdmNode> events) {
        if ("Event".equals(element.getNodeName().getLocalName())) {
            events.add(element);
            return;
        }
        for (final XdmNode child : element.children()) {
            if (child.getNodeKind() == XdmNodeKind.ELEMENT) {
                collect(child, events);
            }
        }
    }

    private static void leaves(final XdmNode element, final String prefix, final Map<String, List<String>> found) {
        for (final XdmNode child : element.children()) {
            if (child.getNodeKind() != XdmNodeKind.ELEMENT) {
                continue;
            }
            final String name = child.getNodeName().getLocalName();
            if ("Data".equals(name)) {
                final String at = prefix + "Data[@Name='" + NullSafe.string(child.getAttributeValue(DATA_NAME)) + "']";
                final String value = child.getAttributeValue(DATA_VALUE);
                if (value != null) {
                    found.computeIfAbsent(at + "/@Value", k -> new ArrayList<>()).add(value);
                }
                leaves(child, at + "/", found);
            } else if (hasElements(child)) {
                leaves(child, prefix + name + "/", found);
            } else {
                found.computeIfAbsent(prefix + name, k -> new ArrayList<>()).add(child.getStringValue());
            }
        }
    }

    private static boolean hasElements(final XdmNode element) {
        for (final XdmNode child : element.children()) {
            if (child.getNodeKind() == XdmNodeKind.ELEMENT) {
                return true;
            }
        }
        return false;
    }

    // The namespace the event's paths are read in: its own (event-logging:3, or an environment's fork), as the
    // XSLT's xpath-default-namespace is.
    private static String namespace(final XdmNode event) {
        return NullSafe.string(event.getNodeName().getNamespaceURI());
    }

    private static String normalised(final String value) {
        return String.join(" ", NullSafe.string(value).strip().split("\\s+"));
    }


    // --------------------------------------------------------------------------------


    /// What a field's value expression writes over the indexed events.
    ///
    /// @param field      The field's name (an item of objects by its full name).
    /// @param source     Its source.
    /// @param expression Its value expression.
    /// @param withValue  The events it writes a value for.
    /// @param events     The events indexed.
    /// @param values     The values it writes, in all.
    /// @param unchanged  Those of them that are the source's own value unchanged.
    /// @param examples   Its first distinct values.
    public record Sampled(String field,
                          String source,
                          String expression,
                          int withValue,
                          int events,
                          int values,
                          int unchanged,
                          List<String> examples) {

    }

    /// One TypeId's events read, and those `drop_when` drops.
    ///
    /// @param typeId  The TypeId, or empty for events without one.
    /// @param read    The events read of it.
    /// @param dropped Those `drop_when` drops.
    public record TypeDrops(String typeId, int read, int dropped) {

    }


    // --------------------------------------------------------------------------------


    /// A field's values, event by event, as the XSLT writes them.
    ///
    /// @param source   The source path they are read from.
    /// @param perEvent Each indexed event's values (none for an event without it); empty when unknown.
    /// @param unknown  Why they can't be read from the Events, or null.
    public record Written(String source, List<List<String>> perEvent, String unknown) {

        static Written unknown(final String why) {
            return new Written(null, List.of(), why);
        }

        /// @return True if the values were read from the Events.
        public boolean known() {
            return unknown == null;
        }
    }
}

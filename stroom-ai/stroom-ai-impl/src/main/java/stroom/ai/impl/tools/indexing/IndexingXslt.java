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

import stroom.ai.impl.tools.JsonValues;
import stroom.ai.impl.tools.ToolText;
import stroom.ai.impl.tools.generation.SharedTemplate;
import stroom.ai.impl.tools.generation.StyledXslt;
import stroom.ai.impl.tools.generation.XPathText;
import stroom.ai.impl.tools.generation.XmlElement;
import stroom.ai.impl.tools.generation.XmlSerialiser;
import stroom.ai.impl.tools.generation.XsltComments;
import stroom.ai.impl.tools.validation.XmlTrees;

import java.util.ArrayList;
import java.util.Collections;
import java.util.HashSet;
import java.util.IdentityHashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/// A field plan's draft indexing XSLT, reading Events (xpath-default-namespace the plan's Events namespace, by
/// default event-logging:3), written in the Events translation's style: each part of the record (or document) a
/// template of its own, with a comment saying what it writes, and an input a template reads often read once into a
/// variable ([StyledXslt]). The golden plans pin what it writes to the byte.
final class IndexingXslt {

    /// A plain path: steps of names, a predicate kept with its step.
    static final Pattern PLAIN = Pattern.compile("^[\\w@*.:-]+(\\[[^\\]]*\\])?(/[\\w@*.:-]+(\\[[^\\]]*\\])?)*$",
            Pattern.UNICODE_CHARACTER_CLASS | Pattern.UNIX_LINES);

    private static final String XSL = XmlTrees.XSL;
    private static final Pattern BRACED = Pattern.compile("\\{([^{}]+)\\}");
    private static final Pattern OR = Pattern.compile("\\s+or\\s+", Pattern.UNICODE_CHARACTER_CLASS);

    private IndexingXslt() {
        // Static only.
    }

    /// @param path A path.
    /// @return True if it is a plain path (`re.match` of [#PLAIN]).
    static boolean plain(final String path) {
        return PLAIN.matcher(path).lookingAt();
    }

    /// The variable holding the stand-ins for none the user chose to leave out.
    static final String LEFT_OUT = "stand-ins-left-out";
    /// The variable holding the stand-ins for none the user chose to write as null.
    static final String AS_NULL = "stand-ins-null";

    /// @param given   An Events plan (not a discovery one).
    /// @param version The XSLT version.
    /// @return The indexing XSLT.
    static String xslt(final FieldPlan given, final String version) {
        // Stand-ins for none the user chose to leave out are skipped wherever a field is read (its guard, its value,
        // its object's guard): each field's source passes over them.
        final FieldPlan plan = leavingOut(given);
        final Set<String> taken = new HashSet<>();
        final List<Part> parts;
        final List<String> shapes;
        final String head;
        final String record;
        final String close;
        final String open;
        final String shut;
        if (FieldPlan.LUCENE.equals(plan.backend())) {
            parts = luceneParts(plan);
            shapes = List.of();
            head = "xmlns=\"records:2\"";
            record = "<records xsi:schemaLocation=\"records:2 file://records-v2.0.xsd\" version=\"2.0\">";
            close = "</records>";
            open = "<record>";
            shut = "</record>";
        } else {
            final ElasticDocument document = new ElasticDocument(plan, taken);
            parts = document.parts();
            shapes = document.templates();
            head = "xmlns=\"http://www.w3.org/2005/xpath-functions\"";
            record = "<array xsi:schemaLocation=\"http://www.w3.org/2005/xpath-functions file://xpath-functions.xsd\">";
            close = "</array>";
            open = "<map>";
            shut = "</map>";
        }
        final String layout = plan.style().layout();
        final List<String> event = new ArrayList<>();
        final List<String> own = new ArrayList<>();
        for (final Part part : parts) {
            if (!part.separate() || "inline".equals(layout)) {
                event.addAll(part.lines());
                continue;
            }
            final String name = StyledXslt.partName(part.key(), plan.style(), taken);
            event.add("modes".equals(layout)
                    ? "      <xsl:apply-templates select=\".\" mode=\"" + name + "\" />"
                    : "      <xsl:call-template name=\"" + name + "\" />");
            final List<PlannedField> fields = plan.isElasticsearch()
                    ? plan.fields().stream()
                            .filter(f -> f.name().equals(part.key()) || f.name().startsWith(part.key() + "."))
                            .toList()
                    : plan.fields().stream()
                            .filter(f -> FieldPlans.steps(f.source()).getFirst().equals(part.key()))
                            .toList();
            final String said = String.join("; ", fields.stream().map(f -> f.name() + " from " + f.source()).toList());
            own.add("  <!--" + XsltComments.comment(name + ": " + said) + "-->\n"
                    + ("modes".equals(layout)
                    ? "  <xsl:template match=\"Event\" mode=\"" + name + "\">\n"
                    : "  <xsl:template name=\"" + name + "\">\n")
                    + String.join("\n", part.lines()) + "\n  </xsl:template>");
        }
        final List<String> after = new ArrayList<>(own);
        after.addAll(shapes);
        final String text = "<xsl:stylesheet xpath-default-namespace=\"" + plan.eventsNamespaceOrStandard() + "\" "
                            + head + "\n"
                            + "    xmlns:stroom=\"stroom\" xmlns:xsl=\"http://www.w3.org/1999/XSL/Transform\" "
                            + "xmlns:xsi=\"http://www.w3.org/2001/XMLSchema-instance\" version=\"" + version + "\">\n"
                            + plan.importLines() + standInVariables(plan)
                            + "  <xsl:template match=\"/Events\">\n"
                            + "    " + record + "\n"
                            + "      <xsl:apply-templates select=\"" + plan.events() + "\" />\n"
                            + "    " + close + "\n"
                            + "  </xsl:template>\n"
                            + "  <!--" + XsltComments.comment("Each Event: one " + (plan.isElasticsearch()
                                    ? "document"
                                    : "record") + " for the index " + plan.indexName()) + "-->\n"
                            + "  <xsl:template match=\"Event\">\n"
                            + "    " + open + "\n"
                            + String.join("\n", event) + "\n"
                            + "    " + shut + "\n"
                            + "  </xsl:template>\n"
                            + String.join("\n", after) + "\n"
                            + "</xsl:stylesheet>";
        final XmlElement sheet = StyledXslt.parse(text);
        // Read once into a variable where a template reads an input often (its guard, its value, its object's
        // guard).
        final Map<String, String> names = new LinkedHashMap<>();
        plan.fields().forEach(field -> names.put(field.source(), field.name()));
        for (final XmlElement template : sheet.childElements(XSL, "template")) {
            StyledXslt.variables(template, reads(template, names), plan.style(), new HashSet<>());
        }
        return StyledXslt.serialise(sheet);
    }

    // The plan with each field's source passing over the stand-ins left out. The values are in a variable, not the
    // path, as a value can hold a / (N/A), which would be taken for a step.
    private static FieldPlan leavingOut(final FieldPlan plan) {
        if (plan.standIns(Discovery.LEAVE_OUT).isEmpty()) {
            return plan;
        }
        return plan.withFields(plan.fields().stream()
                .map(field -> leavingOut(plan, field))
                .toList());
    }

    // A field whose value passes over the stand-ins left out: a field of objects its items' values (each of its
    // elements is still an object).
    private static PlannedField leavingOut(final FieldPlan plan, final PlannedField field) {
        if (field.isObjects()) {
            return field.copy()
                    .items(field.items().stream().map(item -> leavingOut(plan, field.name(), item)).toList())
                    .build();
        }
        return leavingOut(plan, null, field);
    }

    // A field, or an item of a field of objects (its parent's name given), passing over the stand-ins left out that
    // apply to it.
    private static PlannedField leavingOut(final FieldPlan plan, final String parent, final PlannedField field) {
        final String test = standInTest(plan, Discovery.LEAVE_OUT, LEFT_OUT, parent == null
                ? field.name()
                : parent + "." + field.name());
        if (field.isDynamic()) {
            // Its source is the nested Data, not a value: its values are written as they are.
            return field;
        }
        return JsonValues.truthy(field.source()) && test != null
                ? field.copy()
                        .source(field.source() + "[not(normalize-space(.) = " + test + ")]")
                        .build()
                : field;
    }

    /// What a field's value is compared with for the stand-ins of a treatment that apply to it: the variable holding
    /// those that apply to every field, and any that apply to it alone (the fields a stand-in was found in and asked
    /// about), written out.
    ///
    /// @param plan      The plan.
    /// @param treatment One of [Discovery#STAND_IN_TREATMENTS].
    /// @param variable  The variable holding the treatment's stand-ins that apply to every field.
    /// @param fieldName The field's name as the index holds it.
    /// @return The XPath sequence, e.g. `$stand-ins-left-out` or `('Unknown')`; null when none applies.
    static String standInTest(final FieldPlan plan,
                              final String treatment,
                              final String variable,
                              final String fieldName) {
        final List<String> everywhere = everyField(plan, treatment);
        final List<String> own = plan.standIns(treatment, fieldName).stream()
                .filter(value -> !everywhere.contains(value))
                .toList();
        final List<String> parts = new ArrayList<>();
        if (!everywhere.isEmpty()) {
            parts.add("$" + variable);
        }
        own.forEach(value -> parts.add(XPathText.literal(value)));
        if (parts.isEmpty()) {
            return null;
        }
        return parts.size() == 1 && !everywhere.isEmpty()
                ? parts.getFirst()
                : "(" + String.join(", ", parts) + ")";
    }

    // A treatment's stand-ins that apply to every field: those with no fields of their own.
    private static List<String> everyField(final FieldPlan plan, final String treatment) {
        return plan.standIns(treatment).stream()
                .filter(value -> !plan.standInFields().containsKey(value))
                .toList();
    }

    // The variables holding the stand-ins, before the templates; none without any.
    private static String standInVariables(final FieldPlan plan) {
        final StringBuilder sb = new StringBuilder();
        variable(sb, LEFT_OUT, everyField(plan, Discovery.LEAVE_OUT));
        if (plan.isElasticsearch()) {
            variable(sb, AS_NULL, everyField(plan, Discovery.NULL));
        }
        return sb.isEmpty()
                ? ""
                : "  <!--" + XsltComments.comment("Values the Events hold for none, indexed as the user chose")
                  + "-->\n" + sb;
    }

    private static void variable(final StringBuilder sb, final String name, final List<String> values) {
        if (!values.isEmpty()) {
            sb.append("  <xsl:variable name=\"").append(name).append("\" select=\"")
                    .append(XmlSerialiser.escapeAttribute("(" + String.join(", ", values.stream()
                            .map(XPathText::literal)
                            .toList()) + ")"))
                    .append("\" />\n");
        }
    }

    // Grouped as the Events are: what each part of the Event (EventTime, EventSource, EventDetail) gives.
    private static List<Part> luceneParts(final FieldPlan plan) {
        final Map<String, List<String>> groups = new LinkedHashMap<>();
        for (final PlannedField field : plan.fields()) {
            if (plan.writtenBy(field.name()) != null) {
                continue;
            }
            if (field.isConstant()) {
                // The one value the user asked for, in every record: Lucene has no field filled by its mapping.
                groups.computeIfAbsent("", key -> new ArrayList<>()).add("      <data name=\"" + field.name()
                        + "\" value=\"" + constantValue(field.constant()) + "\" />");
                continue;
            }
            final String first = FieldPlans.steps(field.source()).getFirst();
            // One data element per value: a field of several (repeated Data elements, say) is multi-valued in
            // Lucene, not one value of them joined by spaces (e.g. two ports indexed as "80 443").
            // A union's values each once (the same user as actor and as the one authenticated).
            final String each = FieldPlans.branches(field.source()).size() > 1
                    ? "distinct-values(" + field.source() + ")"
                    : field.source();
            final String one = "<data name=\"" + field.name() + "\" value=\"{" + FieldPlans.quoted(field.value(null))
                               + "}\" />";
            // Where the field's transform may give no value (hex_to_long), written only where it gives one.
            final String present = field.selected(field.source());
            final String line = field.multiple()
                    ? "      <xsl:for-each select=\"" + FieldPlans.quoted(field.selected(each)) + "\"><data name=\""
                      + field.name() + "\" value=\"{" + FieldPlans.quoted(field.value(".")) + "}\" /></xsl:for-each>"
                    : present.equals(field.source())
                            ? "      " + one
                            : "      <xsl:if test=\"" + FieldPlans.quoted(present) + "\">" + one + "</xsl:if>";
            groups.computeIfAbsent(first.startsWith("@")
                    ? ""
                    : first, key -> new ArrayList<>()).add(line);
        }
        final List<Part> parts = new ArrayList<>();
        groups.forEach((key, lines) -> parts.add(new Part(key, !key.isEmpty(), lines)));
        parts.add(new Part("", false, plan.shared().stream().map(use -> call(use, "      ")).toList()));
        return parts;
    }

    // A constant as a literal result element's attribute value: escaped, and its braces doubled, as an attribute
    // value template reads { and } as an expression's.
    private static String constantValue(final String value) {
        return XmlSerialiser.escapeAttribute(value).replace("{", "{{").replace("}", "}}");
    }

    /// @param use    A shared XSLT's named template.
    /// @param indent The line's indent.
    /// @return A call to it, with the parameters the environment passes it.
    static String call(final SharedTemplate use, final String indent) {
        if (use.withParams().isEmpty()) {
            return indent + "<xsl:call-template name=\"" + use.template() + "\" />";
        }
        final StringBuilder params = new StringBuilder();
        use.withParams().forEach((name, select) -> params.append("<xsl:with-param name=\"").append(name)
                .append("\" select=\"").append(FieldPlans.quoted(select)).append("\" />"));
        return indent + "<xsl:call-template name=\"" + use.template() + "\">" + params + "</xsl:call-template>";
    }

    // The inputs a template reads (a test's or select's paths, an attribute's {...}), each with the name a
    // variable holding it takes: the field reading it (a path relative to a template's element, the field whose
    // source ends with it), else its last step.
    private static Map<String, String> reads(final XmlElement template, final Map<String, String> names) {
        final Map<String, String> out = new LinkedHashMap<>();
        // What a loop's body reads is relative to each item, not the Event: never held in a variable of the
        // template's (e.g. a field of objects' Id read once as the Event's).
        final Set<XmlElement> inLoops = Collections.newSetFromMap(new IdentityHashMap<>());
        for (final XmlElement element : template.iterElements()) {
            if (element.is(XSL, "for-each") || element.is(XSL, "for-each-group")) {
                element.iterElements().stream().filter(inner -> inner != element).forEach(inLoops::add);
            }
        }
        for (final XmlElement element : template.iterElements()) {
            if (inLoops.contains(element)) {
                continue;
            }
            final List<String> values = new ArrayList<>();
            for (final XmlElement.Attribute attribute : element.attributes()) {
                if (XSL.equals(element.namespace())) {
                    if ("select".equals(attribute.key()) || "test".equals(attribute.key())) {
                        values.add(attribute.value());
                    }
                } else {
                    final Matcher matcher = BRACED.matcher(attribute.value());
                    while (matcher.find()) {
                        values.add(matcher.group(1));
                    }
                }
            }
            for (final String value : values) {
                for (final String given : OR.split(value.split(" ! ", -1)[0], -1)) {
                    final String piece = ToolText.strip(given);
                    if (".".equals(piece) || piece.isEmpty() || !plain(piece)) {
                        continue;
                    }
                    String name = names.get(piece);
                    if (!JsonValues.truthy(name)) {
                        name = names.entrySet().stream()
                                .filter(entry -> entry.getKey().endsWith("/" + piece))
                                .map(Map.Entry::getValue)
                                .findFirst()
                                .orElse(null);
                    }
                    if (!out.containsKey(piece)) {
                        out.put(piece, JsonValues.truthy(name)
                                ? name
                                : FieldPlans.steps(piece).getLast());
                    }
                }
            }
        }
        return out;
    }


    // --------------------------------------------------------------------------------


    /// One part of the record or document: what it is named after, whether it is a part of its own (a template),
    /// and its lines.
    ///
    /// @param key      The top-level field or object it writes (Lucene: the Event element its fields read).
    /// @param separate True if it is written by a template of its own (unless the layout is inline).
    /// @param lines    Its lines.
    record Part(String key, boolean separate, List<String> lines) {

    }
}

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

package stroom.ai.impl.tools.fielddoc;

import stroom.ai.impl.tools.JsonValues;
import stroom.ai.impl.tools.ToolText;
import stroom.ai.impl.tools.generation.DropRule;
import stroom.ai.impl.tools.generation.EventRule;
import stroom.ai.impl.tools.generation.Extraction;
import stroom.ai.impl.tools.generation.FieldGroup;
import stroom.ai.impl.tools.generation.FieldMapping;
import stroom.ai.impl.tools.generation.MappedCodes;
import stroom.ai.impl.tools.generation.MappingFacts;
import stroom.ai.impl.tools.generation.SharedTemplate;
import stroom.ai.impl.tools.generation.TranslationMapping;
import stroom.ai.impl.tools.generation.XmlComment;
import stroom.ai.impl.tools.generation.XmlElement;
import stroom.ai.impl.tools.generation.XmlInstruction;
import stroom.ai.impl.tools.generation.XmlNode;
import stroom.ai.impl.tools.generation.XmlParser;
import stroom.ai.impl.tools.generation.XsltGenerator;
import stroom.ai.impl.tools.indexing.NestedData;
import stroom.ai.impl.tools.validation.EventSchema;
import stroom.util.shared.NullSafe;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashSet;
import java.util.IdentityHashMap;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.TreeSet;
import java.util.function.Function;
import java.util.stream.Collectors;

/// The Field mapping section of an events pipeline's documentation, from its translation mapping: both halves of
/// each field mapping, where a value comes from (a field, a constant, a lookup, a transform) and what the sample's
/// events got. Events are matched to the rule that wrote them by a marker the generator puts in each Event for the
/// documentation run (never in saved XSLT), so the per-rule rows and counts are exact; events no rule of the
/// mapping wrote are reported rather than dropped.
public final class EventFieldDocs {

    private static final List<String> ALL_SECTIONS = List.of("EventTime", "EventSource", "EventDetail");
    private static final List<String> SOURCE_SECTIONS = List.of("EventTime", "EventSource");
    private static final List<String> DETAIL = List.of("EventDetail");
    private static final String TYPE_ID = "EventDetail/TypeId";
    private static final Set<String> TYPE_AND_DESCRIPTION = Set.of(TYPE_ID, "EventDetail/Description");
    // What keys a rule's own section (a rule whose TypeId isn't fixed), apart from a TypeId's.
    private static final String RULE_KEY = "rule:";
    private static final String TYPE_KEY = "type:";
    // Heads the placements suggested for an event type but not applied.
    private static final String SUGGESTED_HEAD = "Suggested, not applied";
    private static final String NOT_MAPPED = "not in the mapping (added by hand, or by a later step)";
    // The last column of every field table: why a field is mapped as it is, from what the build records.
    private static final String REASON_HEAD = "Mapping reason";
    private static final String DESCRIPTION = "EventDetail/Description";
    private static final Comparator<FieldKey> BY_PATH_AND_NAME = Comparator.comparing(FieldKey::path)
            .thenComparing(k -> Objects.requireNonNullElse(k.name(), ""));

    private EventFieldDocs() {
        // Static only.
    }

    /// `event_values`: an event's values in the given top-level sections, keyed as the mapping keys them (path
    /// and no name for an element, path to Data and its Name for a Data), every value of a repeated element in
    /// order.
    ///
    /// @param event    An Event element.
    /// @param sections The top-level sections, e.g. `EventSource`.
    /// @return The values by key.
    public static Map<FieldKey, List<String>> eventValues(final XmlElement event, final List<String> sections) {
        final Map<FieldKey, List<String>> found = new LinkedHashMap<>();
        for (final XmlElement section : event.childElements()) {
            if (sections.contains(section.localName())) {
                for (final XmlElement child : section.childElements()) {
                    walk(child, section.localName(), found);
                }
            }
        }
        return found;
    }

    /// `rule_of`: the rule the generator marked the event with for the documentation run.
    ///
    /// @param event An Event element.
    /// @return The rule's name, or null if the event has no marker.
    public static String ruleOf(final XmlElement event) {
        for (final XmlNode node : event.children()) {
            if (node instanceof final XmlInstruction instruction
                && XsltGenerator.RULE_INSTRUCTION.equals(instruction.target())) {
                return ToolText.strip(instruction.data());
            }
            if (node instanceof final XmlComment comment) {
                final String text = ToolText.strip(comment.text());
                if (text.startsWith(XsltGenerator.RULE_MARK)) {
                    return ToolText.strip(text.substring(XsltGenerator.RULE_MARK.length()));
                }
            }
        }
        return null;
    }

    /// `sampled_events`: the Event elements in translation outputs (one per record when stepping).
    ///
    /// @param outputs The outputs; one that doesn't parse is passed over.
    /// @return Their events, in order.
    public static List<XmlElement> sampledEvents(final List<String> outputs) {
        final List<XmlElement> events = new ArrayList<>();
        for (final String xml : outputs) {
            final XmlElement root;
            try {
                root = XmlParser.parse(xml);
            } catch (final XmlParser.XmlParseException e) {
                continue;
            }
            root.iterElements().stream().filter(e -> "Event".equals(e.localName())).forEach(events::add);
        }
        return events;
    }

    /// The events an XSLT edited by hand wrote, as it runs, each marked with the rule the mapping's own XSLT
    /// (generated with markers) gave the same record's event in the same place, so they are documented as the
    /// pipeline writes them and still by rule (else a hand edit making users distinct is documented from what
    /// the mapping generates, its duplicates and all). Where the two give a record different numbers of events, its
    /// events are left unmarked, for the rule their elements fit.
    ///
    /// @param running Each record's output from the XSLT as saved, by record key.
    /// @param marked  Each record's output from the mapping's XSLT with markers, by the same keys.
    /// @return The running XSLT's events, in order, marked where the records agree.
    public static List<XmlElement> runningEvents(final Map<String, String> running,
                                                 final Map<String, String> marked) {
        final List<XmlElement> out = new ArrayList<>();
        running.forEach((record, xml) -> {
            final List<XmlElement> events = sampledEvents(List.of(NullSafe.string(xml)));
            final List<XmlElement> markers = sampledEvents(List.of(NullSafe.string(marked.get(record))));
            if (events.size() == markers.size()) {
                for (int n = 0; n < events.size(); n++) {
                    final String rule = ruleOf(markers.get(n));
                    if (rule != null && ruleOf(events.get(n)) == null) {
                        events.get(n).insert(0, new XmlComment(XsltGenerator.RULE_MARK + rule));
                    }
                }
            }
            out.addAll(events);
        });
        return out;
    }

    /// [#fieldMappingMarkdown(TranslationMapping, EventSchema, List, String, Descriptions)] by event type, with no
    /// sample and no descriptions.
    ///
    /// @param mapping The translation mapping.
    /// @param schema  The event-logging schema.
    /// @return The section.
    public static String fieldMappingMarkdown(final TranslationMapping mapping, final EventSchema schema) {
        return fieldMappingMarkdown(mapping, schema, null, FieldDocs.BY_EVENT_TYPE, null);
    }

    /// `field_mapping_markdown`: the section: how the mapping reads records (items, drops, extractions), then, by
    /// event type (the default): a table of the fields common to every event type, and a
    /// section per event type with a table of the fields particular to it (XPath, description, From, and with a
    /// sample the values written). Compact: the EventSource table and an event types table, one row per rule with
    /// every EventDetail element in a cell.
    ///
    /// @param given     The translation mapping (read with the codes [MappedCodes] keeps, as the XSLT is written).
    /// @param schema    The event-logging schema.
    /// @param observed  The sample's events ([#sampledEvents(List)]), or null for no sample.
    /// @param layout    [FieldDocs#BY_EVENT_TYPE] or [FieldDocs#COMPACT].
    /// @param described The field descriptions, or null for none.
    /// @return The section's text, ending with a new line.
    public static String fieldMappingMarkdown(final TranslationMapping given,
                                              final EventSchema schema,
                                              final List<XmlElement> observed,
                                              final String layout,
                                              final Descriptions described) {
        return fieldMappingMarkdown(given, schema, observed, layout, described, Map.of());
    }

    /// [#fieldMappingMarkdown(TranslationMapping, EventSchema, List, String, Descriptions)], with what is said of
    /// some source fields in the rows of every field read from them (the user's choice to cut long values, say:
    /// said under Errors alone, a reader of the body's row would take its values as whole).
    ///
    /// @param given     The translation mapping.
    /// @param schema    The event-logging schema.
    /// @param observed  The sample's events, or null for no sample.
    /// @param layout    [FieldDocs#BY_EVENT_TYPE] or [FieldDocs#COMPACT].
    /// @param described The field descriptions, or null for none.
    /// @param notes     A sentence for each source field it is said of, by the field's name; none for none.
    /// @return The section's text, ending with a new line.
    public static String fieldMappingMarkdown(final TranslationMapping given,
                                              final EventSchema schema,
                                              final List<XmlElement> observed,
                                              final String layout,
                                              final Descriptions described,
                                              final Map<String, String> notes) {
        return fieldMappingMarkdown(given, schema, observed, layout, described, notes, Map.of());
    }

    /// The section with no Mapping reasons recorded, each Mapping reason cell empty but the TypeId's, which the mapping
    /// itself gives ([#fieldMappingMarkdown(TranslationMapping, EventSchema, List, String, Descriptions, Map, Map,
    /// MappingReasons)]).
    ///
    /// @param given     The translation mapping.
    /// @param schema    The event-logging schema.
    /// @param observed  The sample's events, or null for no sample.
    /// @param layout    [FieldDocs#BY_EVENT_TYPE] or [FieldDocs#COMPACT].
    /// @param described The field descriptions, or null for none.
    /// @param notes     A sentence for each source field it is said of, by the field's name; none for none.
    /// @param suggested By TypeId, each placement suggested but not applied, as said; none for none.
    /// @return The section's text, ending with a new line.
    public static String fieldMappingMarkdown(final TranslationMapping given,
                                              final EventSchema schema,
                                              final List<XmlElement> observed,
                                              final String layout,
                                              final Descriptions described,
                                              final Map<String, String> notes,
                                              final Map<String, List<String>> suggested) {
        return fieldMappingMarkdown(given, schema, observed, layout, described, notes, suggested,
                MappingReasons.NONE);
    }

    /// [#fieldMappingMarkdown(TranslationMapping, EventSchema, List, String, Descriptions, Map)], with the
    /// placements suggested for an event type but not applied listed under it, as "Suggested, not applied" (by
    /// event type, under its section; compact, after the event types table), and each field table's last column,
    /// Mapping reason: why a field is mapped as it is, from what the build records (a TypeId's recognising rules, a
    /// field kept as Data with why, a placement applied for the agent and where it came from, the user's choices),
    /// empty where nothing is recorded.
    ///
    /// @param given     The translation mapping.
    /// @param schema    The event-logging schema.
    /// @param observed  The sample's events, or null for no sample.
    /// @param layout    [FieldDocs#BY_EVENT_TYPE] or [FieldDocs#COMPACT].
    /// @param described The field descriptions, or null for none.
    /// @param notes     A sentence for each source field it is said of, by the field's name; none for none.
    /// @param suggested By TypeId, each placement suggested but not applied, as said; none for none.
    /// @param reasons   What the build records of why fields are mapped as they are, for each field table's last
    ///                  column, Mapping reason; null for none.
    /// @return The section's text, ending with a new line.
    public static String fieldMappingMarkdown(final TranslationMapping given,
                                              final EventSchema schema,
                                              final List<XmlElement> observed,
                                              final String layout,
                                              final Descriptions described,
                                              final Map<String, String> notes,
                                              final Map<String, List<String>> suggested,
                                              final MappingReasons reasons) {
        // The codes the generator keeps beside what a map with a default writes, as the XSLT has them.
        final MappedCodes.Kept keptCodes = MappedCodes.keep(given, schema);
        final TranslationMapping mapping = keptCodes.mapping();
        final Comparator<FieldMapping> order = order(schema);
        final List<EventRule> rules = mapping.events().stream().filter(r -> !r.drop()).toList();
        final Map<String, Map<FieldKey, FieldMapping>> effective = new LinkedHashMap<>();
        // A group's fields are rows of their own, each with the groups it is in, which its source names.
        final Map<FieldMapping, List<FieldMapping>> groups = new IdentityHashMap<>();
        for (final EventRule rule : rules) {
            final Map<FieldKey, FieldMapping> fields = new LinkedHashMap<>();
            for (final List<FieldMapping> entries : List.of(mapping.common(), rule.fields())) {
                for (final FieldGroup.Leaf leaf : FieldGroup.leaves(entries)) {
                    final FieldMapping entry = leaf.grouped()
                            ? leaf.entry()
                            : entries.stream().filter(e -> e.strippedPath().equals(leaf.entry().path())
                                                         && !e.isGroup()
                                                         && Objects.equals(e.dataKey(), leaf.entry().dataKey()))
                                    .findFirst().orElse(leaf.entry());
                    fields.put(FieldKey.of(entry), entry);
                    if (leaf.grouped()) {
                        groups.put(entry, leaf.groups());
                    }
                }
            }
            effective.put(rule.name(), fields);
        }

        // Attribution: the generator's marker, else the older guess; events no rule wrote are counted apart.
        final Map<String, List<XmlElement>> byRule = new LinkedHashMap<>();
        rules.forEach(r -> byRule.put(r.name(), new ArrayList<>()));
        final List<XmlElement> unexplained = new ArrayList<>();
        for (final XmlElement event : Objects.requireNonNullElse(observed, List.<XmlElement>of())) {
            String name = ruleOf(event);
            if (name == null) {
                name = attributeUnmarked(rules, effective, event);
            }
            if (name != null && byRule.containsKey(name)) {
                byRule.get(name).add(event);
            } else {
                unexplained.add(event);
            }
        }
        final Sample sample = new Sample(observed != null, observed == null
                ? 0
                : observed.size(), byRule, unexplained);

        final List<String> lines = new ArrayList<>(preamble(mapping, sample));
        final Descriptions descriptions = described == null
                ? new Descriptions()
                : described;
        final Context context = new Context(mapping, schema, rules, effective, sample, order, descriptions,
                groups, keptCodes.mappedAt(), Map.copyOf(Objects.requireNonNullElse(notes, Map.of())),
                Map.copyOf(Objects.requireNonNullElse(suggested, Map.of())),
                Objects.requireNonNullElse(reasons, MappingReasons.NONE));
        if (!FieldDocs.COMPACT.equals(layout)) {
            lines.addAll(byEventType(context));
            return String.join("\n", lines) + "\n";
        }
        lines.addAll(compactSources(context));
        lines.addAll(compactEventTypes(context));
        lines.addAll(compactSuggested(context));
        return String.join("\n", lines) + "\n";
    }

    // How the mapping reads records: items, kept as Unknown, drops, shared XSLTs, extractions.
    private static List<String> preamble(final TranslationMapping mapping, final Sample sample) {
        final List<String> lines = new ArrayList<>();
        if (JsonValues.truthy(mapping.forEach())) {
            lines.add("Each record holds several events: one per `" + mapping.forEach() + "` item. Sources marked "
                      + "\"of the record\" read the record round the items.");
            lines.add("");
        }
        final List<EventRule> kept = MappingFacts.keptUnknown(mapping);
        if (!kept.isEmpty()) {
            lines.add("### Kept as Unknown");
            lines.add("");
            for (final EventRule rule : kept) {
                final String conditions = FieldDocs.conditionsText(rule.when());
                // A catch-all the sample never reaches is a safety net, not events kept Unknown (otherwise read as a
                // decision about the sample, beside "0 of 1000" in the event types). The reason ends its sentence (not
                // "... confirmed with the catalogue None of the 84 sampled records reach it"), and the sample is not
                // counted again here: the counts line says it once.
                lines.add("- `" + rule.name() + "` (" + (conditions.isEmpty()
                        ? "records no other rule matches"
                        : conditions) + "): " + sentence(rule.allowUnknown())
                          + (sample.sampled() && sample.eventsOf(rule.name()).isEmpty()
                        ? " No sample record reaches it: it catches records the sample doesn't have."
                        : ""));
            }
            lines.add("");
        }
        if (!mapping.dropWhen().isEmpty()) {
            lines.add("### Left untranslated");
            lines.add("");
            for (final DropRule drop : mapping.dropWhen()) {
                lines.add("- " + FieldDocs.conditionsText(drop.when()) + ": " + drop.reason());
            }
            lines.add("");
        }
        if (!mapping.shared().isEmpty()) {
            lines.add("### Written by shared XSLTs");
            lines.add("");
            for (final SharedTemplate use : mapping.shared()) {
                lines.add("- `" + use.at() + "`: the named template `" + use.template() + "` of `" + use.href()
                          + "`" + (use.withParams().isEmpty()
                        ? ""
                        : ", given " + use.withParams().entrySet().stream()
                                .map(e -> "`" + e.getKey() + "` = `" + FieldDocs.readable(e.getValue()) + "`")
                                .collect(Collectors.joining(", "))));
            }
            lines.add("");
        }
        // The extractions (each field a regex parses, from what) are left to the XSLT, not listed, as a long list of
        // them is more than documentation needs.
        return lines;
    }

    // The fields common to every event type in one table, then a section per event type with a table of its own
    // fields. Common: an EventTime or EventSource element every rule writes from the same source; EventDetail is
    // always the event type's own.
    private static List<String> byEventType(final Context c) {
        final Sample sample = c.sample();
        final List<String> head = new ArrayList<>(List.of("XPath", "Description", "From"));
        if (sample.sampled()) {
            head.add("Sample values");
        }
        if (c.reasons().shown()) {
            head.add(REASON_HEAD);
        }
        final List<FieldKey> common = new ArrayList<>();
        if (!c.rules().isEmpty()) {
            final Map<FieldKey, FieldMapping> first = c.effective().get(c.rules().getFirst().name());
            first.forEach((k, entry) -> {
                if (!"EventDetail".equals(ToolText.split(k.path(), "/").getFirst()) && c.rules().stream()
                        .allMatch(r -> {
                            final FieldMapping theirs = c.effective().get(r.name()).get(k);
                            return theirs != null && c.source(theirs).equals(c.source(
                                    entry));
                        })) {
                    common.add(k);
                }
            });
            common.sort(Comparator.comparing(first::get, c.order()));
        }
        final List<XmlElement> every = sample.every();

        final List<String> lines = new ArrayList<>(List.of("### Common fields", "", sample.sampled()
                ? "Every event type writes these, from the same source. Sample values are what the sample's events "
                  + "were written, " + sample.total() + " events in all."
                : "Every event type writes these, from the same source.", ""));
        lines.addAll(FieldDocs.head(head));
        for (final FieldKey k : common) {
            lines.add(row(c, k, c.effective().get(c.rules().getFirst().name()).get(k), every, commonReason(c, k)));
        }
        final List<Map<String, FieldKey>> commonData = commonData(c);
        commonData.forEach(byRule -> lines.add(commonDataRow(c, byRule)));
        final Set<FieldKey> commonDataKeys = new HashSet<>();
        commonData.forEach(byRule -> commonDataKeys.addAll(byRule.values()));
        final Set<FieldKey> mapped = new HashSet<>();
        c.effective().values().forEach(fields -> mapped.addAll(fields.keySet()));
        if (sample.sampled()) {
            // In the events, but no rule of the mapping writes it.
            final Set<FieldKey> extra = new TreeSet<>(BY_PATH_AND_NAME);
            every.forEach(e -> eventValues(e, SOURCE_SECTIONS).keySet().stream()
                    .filter(k -> !mapped.contains(k))
                    .forEach(extra::add));
            extra.forEach(k -> lines.add(row(c, k, null, every, "")));
        }
        lines.addAll(List.of("", "### Event types", ""));
        final List<EventRule> dropped = c.mapping().events().stream().filter(EventRule::drop).toList();
        if (!dropped.isEmpty()) {
            lines.add("Left untranslated on purpose: " + dropped.stream().map(r -> {
                final String conditions = FieldDocs.conditionsText(r.when());
                return "`" + r.name() + "` (" + (conditions.isEmpty()
                        ? "every record"
                        : conditions) + ")";
            }).collect(Collectors.joining("; ")) + ".");
            lines.add("");
        }
        final Map<String, List<FieldKey>> own = new LinkedHashMap<>();
        for (final EventRule rule : c.rules()) {
            final Map<FieldKey, FieldMapping> fields = c.effective().get(rule.name());
            final List<FieldKey> keys = new ArrayList<>(fields.keySet().stream()
                    .filter(k -> !common.contains(k) && !commonDataKeys.contains(k))
                    .toList());
            keys.sort(Comparator.<FieldKey, Boolean>comparing(k -> !TYPE_AND_DESCRIPTION.contains(k.path()))
                    .thenComparing(fields::get, c.order()));
            own.put(rule.name(), keys);
        }
        // Judged on what they write besides TypeId and Description, which every event type has, and besides their
        // Data: what a kind of event is, not what it carries (with Data counted, SecretServer rules with the same Data
        // entries and few elements of their own, an Alert's and Process ones, would share one section). A rule that
        // writes only Data (an Unknown one) is judged on its Data, so such
        // rules still go together, apart from the rest. Each path is compared without the side an object is on
        // (FieldDocs.comparedPath), so a folder created and a folder moved write the same fields.
        // A catch-all no sample record reaches is summarised, not tabled, and its own fields are not asked to be
        // described (otherwise a long table of "(no sample record reaches this rule)", and rounds of field descriptions
        // spent on its fields alone).
        final List<String> summarised = c.rules().stream()
                .filter(rule -> unreachedCatchAll(c, rule, own.get(rule.name())))
                .map(EventRule::name)
                .toList();
        final Map<String, Set<String>> signatures = new LinkedHashMap<>();
        own.forEach((name, keys) -> {
            if (summarised.contains(name)) {
                return;
            }
            final List<FieldKey> judged = keys.stream()
                    .filter(k -> !TYPE_AND_DESCRIPTION.contains(k.path()))
                    .toList();
            final List<FieldKey> typed = judged.stream()
                    .filter(k -> !JsonValues.truthy(k.name()))
                    .toList();
            signatures.put(name, (typed.isEmpty()
                    ? judged
                    : typed).stream()
                    .map(k -> FieldDocs.comparedPath(k.xpath(), c.schema()))
                    .collect(Collectors.toCollection(LinkedHashSet::new)));
        });
        // A section per event type (its TypeId), not per rule: an event type recognised in several ways has a rule
        // per way, each listed under it with what recognises it (otherwise a second way's rule, searchquery_2, named
        // nowhere else, reads as an event type of its own). Event types with roughly the same
        // fields share a section, as their rules did.
        final Map<String, String> typeOf = new LinkedHashMap<>();
        final Map<String, String> typeNames = new LinkedHashMap<>();
        final Map<String, Set<String>> typeSignatures = new LinkedHashMap<>();
        signatures.forEach((name, fields) -> {
            final String typeId = fixedTypeId(c, name);
            // A rule whose TypeId isn't fixed (read from the record) is a section of its own name.
            final String key = typeId == null
                    ? RULE_KEY + name
                    : TYPE_KEY + typeId;
            typeOf.put(name, key);
            typeNames.putIfAbsent(key, typeId == null
                    ? name
                    : typeId);
            typeSignatures.computeIfAbsent(key, x -> new LinkedHashSet<>()).addAll(fields);
        });
        for (final List<String> types : FieldDocs.similarGroups(typeSignatures)) {
            final List<String> names = typeOf.keySet().stream()
                    .filter(name -> types.contains(typeOf.get(name)))
                    .toList();
            lines.addAll(eventTypeSection(c, types.stream().map(typeNames::get).toList(), names,
                    types.size() > 1
                            ? name -> fixedTypeId(c, name)
                            : name -> null, own, head));
        }
        // The catch-all is in every mapping, so a section for it when no sample record reached it would be in every
        // build's documentation; one sentence says what it does.
        for (final String name : summarised) {
            final EventRule rule = c.rules().stream().filter(r -> r.name().equals(name)).findFirst().orElseThrow();
            lines.addAll(List.of(unreachedSentence(FieldDocs.conditionsText(rule.when()), c.rules().size()), ""));
        }
        if (!sample.unexplained().isEmpty()) {
            lines.add(sample.unexplained().size() + " of the sample's " + sample.total() + " events were not written "
                      + "by a rule of this mapping (the XSLT was edited by hand, or a later step rewrote them): "
                      + unknownKinds(sample.unexplained()) + ".");
            lines.add("");
        }
        return lines;
    }

    // The TypeId a rule writes as a constant, or null when it reads it from the record (or writes none).
    private static String fixedTypeId(final Context c, final String rule) {
        final FieldMapping entry = c.effective().get(rule).get(new FieldKey(TYPE_ID, null));
        return entry == null || NullSafe.isBlankString(entry.value())
                ? null
                : entry.value();
    }

    // One heading for event types with roughly the same fields, by their TypeIds: each of their rules (one a way
    // of recognising an event type) with when it applies, named where there are several (with its event type's
    // TypeId, typeOfRule's, where the section has several), and a row per field.
    private static List<String> eventTypeSection(final Context c,
                                                 final List<String> types,
                                                 final List<String> names,
                                                 final Function<String, String> typeOfRule,
                                                 final Map<String, List<FieldKey>> own,
                                                 final List<String> head) {
        final Sample sample = c.sample();
        final List<String> said = new ArrayList<>();
        for (final String name : names) {
            final EventRule rule = c.rules().stream().filter(r -> r.name().equals(name)).findFirst().orElseThrow();
            final String conditions = FieldDocs.conditionsText(rule.when());
            final String when = !conditions.isEmpty()
                    ? "When " + conditions
                    : c.rules().size() > 1
                            ? "Any other record"
                            : "Every record";
            final String typeId = typeOfRule.apply(name);
            String line = (typeId == null
                    ? when
                    : MarkdownHtml.text(typeId) + ": " + Character.toLowerCase(when.charAt(0))
                      + when.substring(1)) + (names.size() > 1
                    ? " (rule " + name + ")"
                    : "");
            if (sample.sampled()) {
                final List<XmlElement> events = sample.eventsOf(name);
                line += events.isEmpty()
                        ? ": none in the sample"
                        : ": " + events.size() + " of the sample's " + sample.total() + " events";
            }
            said.add(line + ".");
        }
        said.add(typedAndData(names, own));
        final List<String> lines = new ArrayList<>(List.of("#### " + MarkdownHtml.text(String.join(", ", types)), "",
                String.join(" ", said), ""));
        lines.addAll(FieldDocs.head(head));
        // One row per field, the groups' own paths and sources together.
        final Map<String, List<Member>> rows = new LinkedHashMap<>();
        for (final String name : names) {
            final Map<FieldKey, FieldMapping> fields = c.effective().get(name);
            for (final FieldKey k : own.get(name)) {
                rows.computeIfAbsent(FieldDocs.anyActionPath(k.xpath()), x -> new ArrayList<>())
                        .add(new Member(name, k, fields.get(k)));
            }
            if (sample.sampled() && !sample.eventsOf(name).isEmpty()) {
                final Set<FieldKey> extra = new TreeSet<>(BY_PATH_AND_NAME);
                sample.eventsOf(name).forEach(e -> eventValues(e, DETAIL).keySet().stream()
                        .filter(k -> !fields.containsKey(k))
                        .forEach(extra::add));
                for (final FieldKey k : extra) {
                    // A Data the generator writes for each pair of a name/value list, named by the pair's name: a row
                    // of its own, read from the list (not each pair's row "not in the mapping", and the list's own row
                    // with no value).
                    final FieldMapping pairs = pairsAt(fields, k);
                    if (pairs != null) {
                        rows.remove(FieldDocs.anyActionPath(FieldKey.of(pairs).xpath()));
                    }
                    rows.computeIfAbsent(FieldDocs.anyActionPath(k.xpath()), x -> new ArrayList<>())
                            .add(new Member(name, k, pairs));
                }
            }
        }
        for (final List<Member> members : rows.values()) {
            final String typeSaid = typeDescription(c, members);
            if (names.size() == 1) {
                final Member member = members.getFirst();
                final String typeReason = typeReason(c, List.of(member), 1);
                lines.add(row(c, member.key(), member.entry(), sample.eventsOf(member.name()), typeSaid,
                        typeReason != null
                                ? typeReason
                                : reasonOf(c, member.name(), member.key(), member.entry())));
            } else {
                lines.add(mergedRow(c, members, names.size(), typeSaid));
            }
        }
        lines.add("");
        lines.addAll(suggestedOf(c, types));
        return lines;
    }

    // The entry writing a Data per pair of a name/value list at the key's path, where the key is one of its pairs
    // (named by the pair, not by the list); null otherwise.
    private static FieldMapping pairsAt(final Map<FieldKey, FieldMapping> fields, final FieldKey key) {
        if (!JsonValues.truthy(key.name())) {
            return null;
        }
        return fields.values().stream()
                .filter(EventFieldDocs::writesPairs)
                .filter(entry -> FieldKey.of(entry).path().equals(key.path()))
                .findFirst()
                .orElse(null);
    }

    private static boolean writesPairs(final FieldMapping entry) {
        return entry != null && entry.pair() != null && entry.pair().perPair();
    }

    // A row's source: a pair of a name/value list is read from the list; an entry's own else; not in the mapping
    // where no entry writes it.
    private static String sourceOf(final Context c, final FieldKey key, final FieldMapping entry) {
        if (entry == null) {
            return NOT_MAPPED;
        }
        if (writesPairs(entry) && !Objects.equals(key.name(), entry.dataName())) {
            return "pair of `" + entry.pair().list() + "`";
        }
        return c.source(entry);
    }

    // The description of a TypeId or Description row whose value each event type writes as a constant, said by the
    // tools: a description is kept one per path, so one the agent gave for the first event type's TypeId would be every
    // event type's (e.g. "The event type: View-MailItems" in all eight). Null for any other row, and for one read from
    // the record: the agent describes those.
    private static String typeDescription(final Context c, final List<Member> members) {
        final String path = members.getFirst().key().path();
        if (!TYPE_AND_DESCRIPTION.contains(path) || members.stream()
                .anyMatch(m -> m.entry() == null || NullSafe.isBlankString(m.entry().value()))) {
            return null;
        }
        final List<String> types = members.stream()
                .map(m -> fixedTypeId(c, m.name()))
                .filter(Objects::nonNull)
                .distinct()
                .toList();
        if (TYPE_ID.equals(path)) {
            return types.size() == 1
                    ? "The event type, " + types.getFirst() + "."
                    : "The event type: " + String.join(" or ", types) + ".";
        }
        return types.size() == 1
                ? "What a " + types.getFirst() + " event is, in words: the same text on every one."
                : "What the event type is, in words: one text for each event type.";
    }

    // How many elements each event type's rule types below its action element, and how many it keeps as Data (so events
    // that type almost nothing are seen): `Below the action element: 5 typed, 3 kept as Data.`, by event type where the
    // section has several.
    private static String typedAndData(final List<String> names, final Map<String, List<FieldKey>> own) {
        final List<String> counts = new ArrayList<>();
        for (final String name : names) {
            int typed = 0;
            int data = 0;
            for (final FieldKey key : own.getOrDefault(name, List.of())) {
                final String path = key.path();
                if (!path.startsWith("EventDetail/") || path.equals("EventDetail/TypeId")
                    || path.equals("EventDetail/Description")) {
                    continue;
                }
                if (isData(path)) {
                    data++;
                } else {
                    typed++;
                }
            }
            counts.add((names.size() > 1
                    ? name + " "
                    : "") + typed + " typed, " + data + " kept as Data");
        }
        return "Below the action element: " + String.join("; ", counts) + ".";
    }

    // Whether a rule is a catch-all no sample record reaches that writes EventDetail/Unknown, its own fields below
    // it all Data: summarised rather than tabled. Without a sample every rule is tabled, as nothing says the sample
    // lacks its records.
    private static boolean unreachedCatchAll(final Context c, final EventRule rule, final List<FieldKey> own) {
        if (!c.sample().sampled() || !c.sample().eventsOf(rule.name()).isEmpty()) {
            return false;
        }
        if (!rule.catchAll() && !(rule.when().isEmpty() && MappingFacts.keptUnknown(c.mapping()).contains(rule))) {
            return false;
        }
        final List<FieldKey> detail = detailKeys(own);
        return !detail.isEmpty() && detail.stream().allMatch(k -> k.path().startsWith("EventDetail/Unknown/")
                                                                  && isData(k.path()));
    }

    // The sentence for an unreached catch-all, in place of its section: what records it takes (those of no
    // listed event type, or with the conditions it has, those that meet them) and what it writes.
    private static String unreachedSentence(final String conditions, final int rules) {
        final String which = rules > 1
                ? "Records of no listed event type"
                : "Every record";
        final String when = conditions.isEmpty()
                ? ""
                : ", when " + conditions + ",";
        return which + when + (rules > 1
                ? " are"
                : " is") + " written as `EventDetail/Unknown`, " + (rules > 1
                ? "their"
                : "its") + " fields as Data.";
    }

    // The keys below the action element: EventDetail's, TypeId and Description aside.
    private static List<FieldKey> detailKeys(final List<FieldKey> own) {
        return NullSafe.list(own).stream()
                .filter(k -> k.path().startsWith("EventDetail/") && !TYPE_AND_DESCRIPTION.contains(k.path()))
                .toList();
    }

    private static boolean isData(final String path) {
        return path.endsWith("/Data") || path.contains("/Data/") || path.contains("/Data[");
    }

    // A field's row: its path, description, source, and with a sample the values written.
    // The Data every event type writes alike, each under its own action element: the same Name, from the same source.
    // With EventTime's and EventSource's alone as common fields, a Windows event's System/EventID and the like in each
    // of 23 SecretServer rules would be repeated in every event type's table and, outweighing what told the kinds
    // apart, put them all in one section.
    private static List<Map<String, FieldKey>> commonData(final Context c) {
        final List<Map<String, FieldKey>> out = new ArrayList<>();
        if (c.rules().size() < 2) {
            return out;
        }
        final Map<FieldKey, FieldMapping> first = c.effective().get(c.rules().getFirst().name());
        first.forEach((k, entry) -> {
            if (!JsonValues.truthy(k.name()) || !"EventDetail".equals(ToolText.split(k.path(), "/").getFirst())) {
                return;
            }
            final String anyAction = FieldDocs.anyActionPath(k.xpath());
            final Map<String, FieldKey> byRule = new LinkedHashMap<>();
            for (final EventRule rule : c.rules()) {
                c.effective().get(rule.name()).forEach((theirs, theirEntry) -> {
                    if (!byRule.containsKey(rule.name()) && anyAction.equals(FieldDocs.anyActionPath(theirs.xpath()))
                        && c.source(theirEntry).equals(c.source(entry))) {
                        byRule.put(rule.name(), theirs);
                    }
                });
            }
            if (byRule.size() == c.rules().size()) {
                out.add(byRule);
            }
        });
        return out;
    }

    // A Data every event type writes alike, as one row: under whichever action element the event has.
    private static String commonDataRow(final Context c, final Map<String, FieldKey> byRule) {
        final String firstRule = byRule.keySet().iterator().next();
        final FieldKey key = byRule.get(firstRule);
        final FieldMapping entry = c.effective().get(firstRule).get(key);
        final String path = FieldDocs.anyActionPath(key.xpath());
        final String source = c.source(entry);
        final List<String> found = new ArrayList<>();
        boolean several = false;
        int sampled = 0;
        for (final Map.Entry<String, FieldKey> member : byRule.entrySet()) {
            final List<XmlElement> events = c.sample().eventsOf(member.getKey());
            final Values got = valuesOf(events, member.getValue());
            found.addAll(got.values());
            several = several || got.several();
            sampled += events.size();
        }
        final List<String> values = new ArrayList<>(new LinkedHashSet<>(found));
        // The schema's words of the first rule's element, said of whichever the event has.
        final String said = described(c.schema(), key).replaceFirst("a Data element of \\w+",
                "a Data element of the event's action element");
        final List<String> cells = new ArrayList<>(List.of("`" + path + "`", withNotes(c, c.described().of(path,
                source, values, Descriptions.eventLogging(said), path, readFrom(entry), List.of(), null),
                readFrom(entry)), source));
        if (c.sample().sampled()) {
            cells.add(orWhyNone(FieldDocs.shown(values, true), sampled, byRule.size()) + (several
                    ? "\n(several per event)"
                    : ""));
        }
        final Map<String, String> reasons = new LinkedHashMap<>();
        byRule.forEach((rule, theirs) -> reasons.put(rule, reasonOf(c, rule, theirs,
                c.effective().get(rule).get(theirs))));
        withReason(c, cells, combined(reasons, c.rules().size()));
        return FieldDocs.row(cells);
    }

    private static String row(final Context c, final FieldKey key, final FieldMapping entry,
                              final List<XmlElement> events, final String reason) {
        return row(c, key, entry, events, null, reason);
    }

    // A field's row, its description the one given where it isn't null (a TypeId's, typeDescription), and its
    // Mapping reason.
    private static String row(final Context c, final FieldKey key, final FieldMapping entry,
                              final List<XmlElement> events, final String description, final String reason) {
        final String source = sourceOf(c, key, entry);
        final Values values = valuesOf(events, key);
        final String said = description != null
                ? description
                : c.described().of(key.xpath(), source, values.values(),
                        Descriptions.eventLogging(described(c.schema(), key)), key.xpath(), readFrom(entry),
                        List.of(), null);
        final List<String> cells = new ArrayList<>(List.of("`" + key.xpath() + "`", withNotes(c, said,
                readFrom(entry)), source));
        if (c.sample().sampled()) {
            cells.add(orWhyNone(FieldDocs.shown(values.values(), true), events.size(), 1) + (values.several()
                    ? "\n(several per event)"
                    : ""));
        }
        withReason(c, cells, reason);
        return FieldDocs.row(cells);
    }

    // A field of event types shown together: its paths and sources together, each source named by its type where
    // they differ or not every type writes it, and the values all of them got.
    private static String mergedRow(final Context c,
                                    final List<Member> members,
                                    final int grouped,
                                    final String description) {
        final FieldKey first = members.getFirst().key();
        final List<String[]> sources = members.stream()
                .map(m -> new String[]{m.name(), m.entry() != null
                        ? sourceOf(c, m.key(), m.entry())
                        : "not in the mapping"})
                .toList();
        final boolean same = sources.stream().map(s -> s[1]).distinct().count() == 1 && members.size() == grouped;
        final String source = same
                ? sources.getFirst()[1]
                : sources.stream().map(s -> s[1] + " (" + s[0] + ")").collect(Collectors.joining("\n"));
        final List<String> found = new ArrayList<>();
        boolean several = false;
        int sampled = 0;
        for (final Member member : members) {
            final List<XmlElement> events = c.sample().eventsOf(member.name());
            final Values got = valuesOf(events, member.key());
            found.addAll(got.values());
            several = several || got.several();
            sampled += events.size();
        }
        final List<String> values = new ArrayList<>(new LinkedHashSet<>(found));
        final List<String> paths = members.stream().map(m -> m.key().xpath()).toList();
        final String shown = FieldDocs.combinedPath(paths);
        final List<String> names = members.stream().flatMap(m -> readFrom(m.entry()).stream()).toList();
        final String typeReason = typeReason(c, members, grouped);
        // Asked by the row's own path, not its first type's: otherwise Process/Action's values are asked as
        // Authenticate/Action's, and Create's and Delete's Object as View/Object.
        final String said = description != null
                ? description
                : c.described().of(shown.replace("\n", " | "), source, values,
                        Descriptions.eventLogging(described(c.schema(), first)), first.xpath(), names,
                        new ArrayList<>(new LinkedHashSet<>(paths)), sources.stream().map(s -> s[1]).toList());
        final List<String> cells = new ArrayList<>(List.of(("`" + shown + "`").replace("\n", "`\n`"),
                withNotes(c, said, names),
                source));
        if (c.sample().sampled()) {
            cells.add(orWhyNone(FieldDocs.shown(values, true), sampled, members.size()) + (several
                    ? "\n(several per event)"
                    : ""));
        }
        if (typeReason != null) {
            withReason(c, cells, typeReason);
        } else {
            final Map<String, String> reasons = new LinkedHashMap<>();
            members.forEach(m -> reasons.put(m.name(), reasonOf(c, m.name(), m.key(), m.entry())));
            withReason(c, cells, combined(reasons, grouped));
        }
        return FieldDocs.row(cells);
    }

    // The Mapping reason of a TypeId row written as a constant: what recognises the event type, from each rule's own
    // conditions (the constant alone says nothing of why an event is of it), e.g. `Recognised by `Operation` = Send`.
    // The rules of one event type are its ways, joined with "or"; a row of several event types (or not all its rules')
    // names each line's event type and rules, as a merged row names its sources. Null for any other row, or a TypeId
    // read from the record; "" where nothing recognises it (the only rule, every record).
    private static String typeReason(final Context c, final List<Member> members, final int grouped) {
        if (members.isEmpty() || !TYPE_ID.equals(members.getFirst().key().path())) {
            return null;
        }
        final Map<String, List<EventRule>> byType = new LinkedHashMap<>();
        for (final Member member : members) {
            if (member.entry() == null || member.entry().value() == null) {
                return null;
            }
            final EventRule rule = c.rules().stream()
                    .filter(r -> r.name().equals(member.name()))
                    .findFirst()
                    .orElse(null);
            if (rule == null) {
                return null;
            }
            byType.computeIfAbsent(member.entry().value(), x -> new ArrayList<>()).add(rule);
        }
        final boolean named = byType.size() > 1 || members.size() < grouped;
        final List<String> lines = new ArrayList<>();
        byType.forEach((type, rules) -> {
            final List<String> ways = new ArrayList<>(new LinkedHashSet<>(rules.stream()
                    .filter(rule -> !rule.catchAll())
                    .map(rule -> FieldDocs.conditionsText(rule.when()))
                    .filter(way -> !way.isEmpty())
                    .toList()));
            final boolean catchAll = rules.stream().anyMatch(EventRule::catchAll);
            String said = ways.isEmpty()
                    ? ""
                    : "Recognised by " + String.join(" or ", ways);
            if (catchAll) {
                said += said.isEmpty()
                        ? "For the records no event type recognises"
                        : ", or for the records no event type recognises";
            }
            if (said.isEmpty()) {
                return;
            }
            lines.add(named
                    ? MarkdownHtml.text(type) + ": " + Character.toLowerCase(said.charAt(0)) + said.substring(1) + " ("
                      + rules.stream().map(EventRule::name).collect(Collectors.joining(", ")) + ")"
                    : said);
        });
        return String.join("\n", lines);
    }

    // A row's Mapping reason for one rule's entry, from what the build records: the event type's description
    // confirmed, its source field kept as Data with why, a placement applied for the agent, the user's choices. Each
    // said once, joined with "; "; "" where nothing is recorded (or the row is in no entry of the mapping).
    private static String reasonOf(final Context c, final String rule, final FieldKey key, final FieldMapping entry) {
        if (entry == null) {
            return "";
        }
        final MappingReasons recorded = c.reasons();
        final Set<String> said = new LinkedHashSet<>();
        final String typeId = rule == null
                ? null
                : fixedTypeId(c, rule);
        if (typeId != null) {
            final String confirmed = recorded.descriptions().get(typeId);
            if (DESCRIPTION.equals(key.path()) && confirmed != null && entry.value() != null
                && ToolText.strip(confirmed).equals(ToolText.strip(entry.value()))) {
                said.add("The event type's description, confirmed with the event types");
            }
            final Map<String, String> kept = recorded.keptAsData().getOrDefault(typeId, Map.of());
            if (isData(key.path())) {
                sourceFields(c, entry).stream()
                        .filter(kept::containsKey)
                        .forEach(field -> said.add("Kept as Data: " + MarkdownHtml.text(ToolText.strip(
                                ToolText.strip(kept.get(field)), "."))));
            }
            final String below = belowAction(key.path());
            recorded.placed().getOrDefault(typeId, Map.of()).forEach((path, why) -> {
                if (below.equals(path) || below.startsWith(path + "/") || below.startsWith(path + "[")) {
                    said.add(MarkdownHtml.text(why));
                }
            });
        }
        recorded.chosen().stream()
                .filter(chosen -> chosen.appliesTo(key.path(), entry))
                .forEach(chosen -> said.add(MarkdownHtml.text(chosen.reason())));
        return String.join("; ", said);
    }

    // The cells with the Mapping reason last, where the tables have the column.
    private static List<String> withReason(final Context c, final List<String> cells, final String reason) {
        if (c.reasons().shown()) {
            cells.add(reason);
        }
        return cells;
    }

    // The Mapping reason of a row of every rule (a common field): every rule's own.
    private static String commonReason(final Context c, final FieldKey key) {
        final Map<String, String> reasons = new LinkedHashMap<>();
        c.rules().forEach(rule -> reasons.put(rule.name(), reasonOf(c, rule.name(), key,
                c.effective().get(rule.name()).get(key))));
        return combined(reasons, c.rules().size());
    }

    // One Mapping reason for a row of several rules: theirs where every rule of the row's has the same one, else each
    // rule's that has one, named by its rule; "" where none has one.
    private static String combined(final Map<String, String> byRule, final int rules) {
        final Set<String> distinct = new LinkedHashSet<>(byRule.values());
        if (distinct.size() == 1 && byRule.size() == rules) {
            return distinct.iterator().next();
        }
        return byRule.entrySet().stream()
                .filter(e -> !e.getValue().isEmpty())
                .map(e -> e.getValue() + " (" + e.getKey() + ")")
                .collect(Collectors.joining("\n"));
    }

    // The source fields an entry reads: its own, and those its groups' items come from (a field read from each item
    // of a kept field is the kept field's).
    private static List<String> sourceFields(final Context c, final FieldMapping entry) {
        final List<String> fields = new ArrayList<>(readFrom(entry).stream().filter(Objects::nonNull).toList());
        c.groups().getOrDefault(entry, List.of()).forEach(group -> {
            if (group.group() != null && group.group().forEach() != null) {
                fields.addAll(group.group().forEach().fields());
            }
        });
        return fields;
    }

    // A path below the action element (EventDetail and the action's own step taken off), as placements are recorded;
    // any other path as it is.
    private static String belowAction(final String path) {
        final List<String> steps = ToolText.split(path, "/");
        if (steps.size() > 2 && "EventDetail".equals(steps.getFirst())) {
            return String.join("/", steps.subList(2, steps.size()));
        }
        return path;
    }

    // The EventSource and EventTime table, compact.
    private static List<String> compactSources(final Context c) {
        final Sample sample = c.sample();
        // Element -> from text -> rules that write it so.
        final Map<FieldKey, Map<String, List<String>>> sources = new LinkedHashMap<>();
        final Map<FieldKey, FieldMapping> entries = new LinkedHashMap<>();
        for (final EventRule rule : c.rules()) {
            c.effective().get(rule.name()).forEach((k, entry) -> {
                final String section = ToolText.split(k.path(), "/").getFirst();
                if ("EventSource".equals(section) || "EventTime".equals(section)) {
                    sources.computeIfAbsent(k, x -> new LinkedHashMap<>())
                            .computeIfAbsent(c.source(entry), x -> new ArrayList<>())
                            .add(rule.name());
                    entries.putIfAbsent(k, entry);
                }
            });
        }
        // Element -> value -> rules whose events had it.
        final Map<FieldKey, Map<String, List<String>>> seen = new LinkedHashMap<>();
        final Set<FieldKey> multi = new HashSet<>();
        sample.byRule().forEach((rule, events) -> {
            for (final XmlElement event : events) {
                eventValues(event, SOURCE_SECTIONS).forEach((k, values) -> {
                    if (values.size() > 1) {
                        multi.add(k);
                    }
                    for (final String value : values) {
                        final List<String> kinds = seen.computeIfAbsent(k, x -> new LinkedHashMap<>())
                                .computeIfAbsent(value, x -> new ArrayList<>());
                        if (!kinds.contains(rule)) {
                            kinds.add(rule);
                        }
                    }
                });
            }
        });
        final List<String> rulesSampled = sample.byRule().entrySet().stream()
                .filter(e -> !e.getValue().isEmpty())
                .map(Map.Entry::getKey)
                .toList();
        final List<String> lines = new ArrayList<>(List.of("### EventSource", "", sample.sampled()
                ? "Every event carries these. From is the mapping; Sample values are what the sample's events were "
                  + "written, " + sample.total() + " events in all."
                : "Every event carries these; From is the mapping.", ""));
        final List<String> head = new ArrayList<>(List.of("XPath", "Description", "From"));
        if (sample.sampled()) {
            head.add("Sample values");
        }
        withReason(c, head, REASON_HEAD);
        lines.addAll(FieldDocs.head(head));
        final List<FieldKey> keys = new ArrayList<>(sources.keySet());
        keys.sort(Comparator.comparing(entries::get, c.order()));
        for (final FieldKey k : keys) {
            final Map<String, List<String>> froms = sources.get(k);
            final String fromText = froms.size() == 1 && froms.values().iterator().next().size() == c.rules().size()
                    ? froms.keySet().iterator().next()
                    : froms.entrySet().stream()
                            .map(e -> e.getKey() + " (" + String.join(", ", e.getValue()) + ")")
                            .collect(Collectors.joining("\n"));
            String description;
            try {
                description = c.schema().describe(c.schema().resolve(k.path()));
            } catch (final RuntimeException e) {
                description = "";
            }
            final String xpath = xpath(entries.get(k), "");
            final Map<String, List<String>> values = Objects.requireNonNullElse(seen.get(k), Map.of());
            description = c.described().of(xpath, fromText, new ArrayList<>(values.keySet()),
                    Descriptions.eventLogging(description), xpath, readFrom(entries.get(k)), List.of(), null);
            final Map<String, String> reasons = new LinkedHashMap<>();
            froms.values().stream().flatMap(List::stream).distinct().forEach(rule -> reasons.put(rule,
                    reasonOf(c, rule, k, c.effective().get(rule).get(k))));
            final String reason = combined(reasons, c.rules().size());
            if (!sample.sampled()) {
                lines.add(FieldDocs.row(withReason(c, new ArrayList<>(List.of("`" + xpath + "`", description,
                        fromText)), reason)));
                continue;
            }
            final List<String> kinds = new ArrayList<>(new LinkedHashSet<>(values.values().stream()
                    .flatMap(List::stream)
                    .toList()));
            final int sampledEvents = froms.values().stream()
                    .flatMap(List::stream)
                    .distinct()
                    .mapToInt(rule -> sample.eventsOf(rule).size())
                    .sum();
            String shown = orWhyNone(FieldDocs.shown(new ArrayList<>(values.keySet()), true), sampledEvents,
                    (int) froms.values().stream().flatMap(List::stream).distinct().count());
            if (!values.isEmpty() && kinds.size() < rulesSampled.size()) {
                shown += "\n(" + String.join(", ", kinds) + " events only)";
            }
            if (multi.contains(k)) {
                shown += "\n(several per event)";
            }
            lines.add(FieldDocs.row(withReason(c, new ArrayList<>(List.of("`" + xpath + "`", description, fromText,
                    shown)), reason)));
        }
        final Set<FieldKey> unmapped = new TreeSet<>(Comparator.comparing(FieldKey::path)
                .thenComparing(k -> k.name() == null
                        ? ""
                        : "\u0001" + k.name()));
        seen.keySet().stream().filter(k -> !sources.containsKey(k)).forEach(unmapped::add);
        for (final FieldKey k : unmapped) {
            final String path = "`" + k.path() + (k.name() != null && !k.name().isEmpty()
                    ? "[@Name=" + ToolText.repr(k.name()) + "]/@Value"
                    : "") + "`";
            final List<String> cells = new ArrayList<>(List.of(path, "", NOT_MAPPED,
                    FieldDocs.shown(new ArrayList<>(seen.get(k).keySet()), true)));
            lines.add(FieldDocs.row(withReason(c, cells, "")));
        }
        return lines;
    }

    // The event types table, compact: one row per rule.
    private static List<String> compactEventTypes(final Context c) {
        final Sample sample = c.sample();
        final List<String> lines = new ArrayList<>(List.of("", "### Event types", "", sample.sampled()
                ? "One row per rule: its conditions, what it writes, how many of the sample's events it wrote, and "
                  + "each EventDetail element as path <- from = a sampled value."
                : "One row per rule: its conditions and what it writes, each EventDetail element as path <- from.",
                ""));
        final List<String> head = new ArrayList<>(List.of("Rule", "TypeId", "Description"));
        if (sample.sampled()) {
            head.add("Events");
        }
        head.add("EventDetail");
        withReason(c, head, REASON_HEAD);
        lines.addAll(FieldDocs.head(head));
        for (final EventRule rule : c.mapping().events()) {
            if (rule.drop()) {
                final String conditions = FieldDocs.conditionsText(rule.when());
                final List<String> cells = new ArrayList<>(List.of("**" + MarkdownHtml.text(rule.name()) + "**\n"
                        + (conditions.isEmpty()
                        ? "every record"
                        : conditions), "", "Left untranslated on purpose"));
                if (sample.sampled()) {
                    cells.add("0");
                }
                cells.add("");
                withReason(c, cells, "");
                lines.add(FieldDocs.row(cells));
                continue;
            }
            lines.add(compactRule(c, rule));
        }
        if (!sample.unexplained().isEmpty()) {
            lines.add("");
            lines.add(sample.unexplained().size() + " of the sample's " + sample.total() + " events were not written "
                      + "by a rule of this mapping (the XSLT was edited by hand, or a later step rewrote them): "
                      + unknownKinds(sample.unexplained()) + ".");
        }
        return lines;
    }

    // The placements suggested but not applied, compact: after the event types table, by TypeId.
    private static List<String> compactSuggested(final Context c) {
        if (c.suggested().isEmpty()) {
            return List.of();
        }
        final List<String> lines = new ArrayList<>(List.of("", SUGGESTED_HEAD + ":", ""));
        c.suggested().forEach((typeId, said) -> said.forEach(one -> lines.add("- " + MarkdownHtml.text(typeId)
                                                                             + ": " + MarkdownHtml.text(one))));
        return lines;
    }

    // The placements suggested for a section's event types but not applied, under the section: none where none.
    private static List<String> suggestedOf(final Context c, final List<String> types) {
        final List<String> said = new ArrayList<>();
        for (final String typeId : types) {
            c.suggested().getOrDefault(typeId, List.of()).forEach(one -> said.add("- " + (types.size() > 1
                    ? MarkdownHtml.text(typeId) + ": "
                    : "") + MarkdownHtml.text(one)));
        }
        if (said.isEmpty()) {
            return List.of();
        }
        final List<String> lines = new ArrayList<>(List.of(SUGGESTED_HEAD + " (each field still under Data):", ""));
        lines.addAll(said);
        lines.add("");
        return lines;
    }

    // One rule's row of the compact event types table.
    private static String compactRule(final Context c, final EventRule rule) {
        final Sample sample = c.sample();
        final boolean others = c.rules().stream().anyMatch(r -> r != rule);
        final String conditions = FieldDocs.conditionsText(rule.when());
        final String when = !conditions.isEmpty()
                ? conditions
                : others
                        ? "any other record"
                        : "every record";
        final Map<FieldKey, FieldMapping> fields = c.effective().get(rule.name());
        final List<XmlElement> events = sample.eventsOf(rule.name());
        final Map<FieldKey, List<String>> first = events.isEmpty()
                ? Map.of()
                : eventValues(events.getFirst(), DETAIL);
        final List<FieldMapping> detail = new ArrayList<>(fields.entrySet().stream()
                .filter(e -> e.getKey().path().startsWith("EventDetail/")
                             && !TYPE_AND_DESCRIPTION.contains(e.getKey().path()))
                .map(Map.Entry::getValue)
                .toList());
        detail.sort(c.order());
        final List<String> detailLines = new ArrayList<>();
        final List<FieldKey> keys = new ArrayList<>(fields.keySet());
        if (unreachedCatchAll(c, rule, keys)) {
            // Summarised, as by event type: a line per field of a rule no sample record reaches says nothing.
            final int count = detailKeys(keys).size();
            detailLines.add("each of its " + count + " field" + (count == 1
                    ? ""
                    : "s") + " as Data of `Unknown` (not listed: no sample record reaches it)");
            detail.clear();
        }
        // Each element's Mapping reason, by its path; the Description's first.
        final List<String> reasonLines = new ArrayList<>();
        final FieldKey descriptionKey = new FieldKey(DESCRIPTION, null);
        final String descriptionReason = reasonOf(c, rule.name(), descriptionKey, fields.get(descriptionKey));
        if (!descriptionReason.isEmpty()) {
            reasonLines.add("`Description`: " + descriptionReason);
        }
        for (final FieldMapping e : detail) {
            final FieldKey key = FieldKey.of(e);
            final String reason = reasonOf(c, rule.name(), key, e);
            if (!reason.isEmpty()) {
                reasonLines.add("`" + xpath(e, "EventDetail/") + "`: " + reason);
            }
            String line = "`" + xpath(e, "EventDetail/") + "` <- " + c.source(e);
            if (sample.sampled() && !events.isEmpty()) {
                final List<String> values = first.getOrDefault(key, List.of());
                line += values.isEmpty()
                        ? " = (empty)"
                        : " = " + values.subList(0, Math.min(values.size(), FieldDocs.VALUES_SHOWN)).stream()
                                .map(v -> FieldDocs.sampleValue(v, 80))
                                .collect(Collectors.joining(", "));
            }
            detailLines.add(line);
        }
        final List<String> cells = new ArrayList<>(List.of("**" + MarkdownHtml.text(rule.name()) + "**\n" + when,
                fromAndValues(c, fields.get(new FieldKey("EventDetail/TypeId", null)),
                        new FieldKey("EventDetail/TypeId", null), events),
                fromAndValues(c, fields.get(new FieldKey("EventDetail/Description", null)),
                        new FieldKey("EventDetail/Description", null), events)));
        if (sample.sampled()) {
            cells.add(events.isEmpty()
                    ? "0 of " + sample.total() + "\n(not in the sample)"
                    : events.size() + " of " + sample.total());
        }
        cells.add(String.join("\n", detailLines));
        withReason(c, cells, String.join("\n", reasonLines));
        return FieldDocs.row(cells);
    }

    // An element's source, and the values its events got (a constant needs no sample).
    private static String fromAndValues(final Context c, final FieldMapping entry, final FieldKey key,
                                        final List<XmlElement> events) {
        String text = entry != null
                ? c.source(entry)
                : "";
        if (c.sample().sampled() && !events.isEmpty() && !(entry != null && entry.value() != null)) {
            final List<String> values = new ArrayList<>(new LinkedHashSet<>(events.stream()
                    .flatMap(e -> eventValues(e, DETAIL).getOrDefault(key, List.of()).stream())
                    .toList()));
            text += values.isEmpty()
                    ? ""
                    : (text.isEmpty()
                            ? ""
                            : "\n") + FieldDocs.shown(values, true);
        }
        return text;
    }

    // For an event without a marker (an older XSLT): the first rule whose EventDetail elements include all the
    // event's and whose constants agree with it.
    private static String attributeUnmarked(final List<EventRule> rules,
                                            final Map<String, Map<FieldKey, FieldMapping>> effective,
                                            final XmlElement event) {
        final Map<FieldKey, List<String>> leaves = eventValues(event, DETAIL);
        for (final EventRule rule : rules) {
            final Map<FieldKey, FieldMapping> fields = effective.get(rule.name());
            if (fields.keySet().containsAll(leaves.keySet()) && fields.entrySet().stream().noneMatch(e ->
                    e.getValue().value() != null && leaves.containsKey(e.getKey())
                    && !leaves.get(e.getKey()).equals(List.of(e.getValue().value())))) {
                return rule.name();
            }
        }
        return null;
    }

    // The events' distinct values of a key, and whether any event had several.
    static Values valuesOf(final List<XmlElement> events, final FieldKey key) {
        final List<String> found = new ArrayList<>();
        boolean several = false;
        for (final XmlElement event : events) {
            final List<String> got = eventValues(event, ALL_SECTIONS).getOrDefault(key, List.of());
            several = several || got.size() > 1;
            found.addAll(got);
        }
        return new Values(new ArrayList<>(new LinkedHashSet<>(found)), several);
    }

    // The source fields a mapping entry reads (a null field kept).
    private static List<String> readFrom(final FieldMapping entry) {
        if (entry == null) {
            return List.of();
        }
        final List<String> names = new ArrayList<>();
        names.add(entry.field());
        names.addAll(Objects.requireNonNullElse(entry.anyOf(), List.of()));
        names.addAll(Objects.requireNonNullElse(entry.join(), List.of()));
        if (entry.lookup() != null) {
            names.addAll(entry.lookup().keyFieldNames());
        }
        if (entry.fillTemplate() != null && entry.fillTemplate().valuesField() != null) {
            names.add(entry.fillTemplate().valuesField());
        }
        return names;
    }

    // A row's description with what is said of the source fields it reads ([Context#notes]), each once.
    private static String withNotes(final Context c, final String description, final List<String> names) {
        final List<String> said = names.stream()
                .filter(Objects::nonNull)
                .map(c.notes()::get)
                .filter(Objects::nonNull)
                .distinct()
                .toList();
        if (said.isEmpty()) {
            return description;
        }
        final String text = NullSafe.string(description).strip();
        return (text.isEmpty()
                ? ""
                : sentence(text) + " ") + String.join(" ", said);
    }

    static String described(final EventSchema schema, final FieldKey key) {
        return FieldDocs.schemaDescription(schema, key.xpath());
    }

    // An entry's xpath below a prefix, with its Data name.
    private static String xpath(final FieldMapping entry, final String below) {
        final String path = FieldKey.of(entry).xpath();
        return path.startsWith(below)
                ? path.substring(below.length())
                : path;
    }

    /// The Sample values cell: the values shown, or, where the events gave none, why (so "(not in the sample)" isn't
    /// said alike in rows of rules no sample record reached and of fields the sampled events of a kind never hold).
    ///
    /// @param shown   The values, as shown, or "" for none.
    /// @param sampled The sampled events of the rules the row is of.
    /// @param rules   How many rules the row is of.
    /// @return The cell.
    static String orWhyNone(final String shown, final int sampled, final int rules) {
        if (!shown.isEmpty()) {
            return shown;
        }
        if (sampled == 0) {
            return rules > 1
                    ? "(no sample record reaches these rules)"
                    : "(no sample record reaches this rule)";
        }
        return "(no value in the " + sampled + " sampled event" + (sampled == 1
                ? ")"
                : "s)");
    }

    /// A reason given in the user's words, ending its sentence: a full stop added where it has none.
    ///
    /// @param text The reason, or null.
    /// @return It stripped, ending with `.`, `!` or `?`; "" for none.
    static String sentence(final String text) {
        final String stripped = ToolText.strip(NullSafe.string(text));
        if (stripped.isEmpty() || stripped.endsWith(".") || stripped.endsWith("!") || stripped.endsWith("?")) {
            return stripped;
        }
        return stripped + ".";
    }

    static String orNotSampled(final String shown) {
        return shown.isEmpty()
                ? "(not in the sample)"
                : shown;
    }

    // What the events no rule wrote are, by their action element, counted in first-seen order and written
    // `{'Kind': n, ...}`, the documentation's established form.
    private static String unknownKinds(final List<XmlElement> events) {
        final Map<String, Integer> kinds = new LinkedHashMap<>();
        for (final XmlElement event : events) {
            kinds.merge(unknownKind(event), 1, Integer::sum);
        }
        return ToolText.repr(kinds);
    }

    private static String unknownKind(final XmlElement event) {
        final List<XmlElement> details = event.childElements(event.namespace(), "EventDetail");
        if (details.isEmpty()) {
            return "?";
        }
        return details.getFirst().childElements().stream()
                .map(XmlElement::localName)
                .filter(name -> !"TypeId".equals(name) && !"Description".equals(name))
                .findFirst()
                .orElse("?");
    }

    // Schema order: the indices of a path's steps, then the Data name; a path the schema lacks last.
    private static Comparator<FieldMapping> order(final EventSchema schema) {
        return (a, b) -> {
            final int byPath = compareIndices(indices(schema, a), indices(schema, b));
            return byPath != 0
                    ? byPath
                    : Objects.requireNonNullElse(a.dataName(), "").compareTo(Objects.requireNonNullElse(b.dataName(),
                            ""));
        };
    }

    private static List<Integer> indices(final EventSchema schema, final FieldMapping entry) {
        try {
            return schema.resolve(entry.strippedPath()).stream().map(EventSchema.Child::index).toList();
        } catch (final RuntimeException e) {
            return List.of(999);
        }
    }

    private static int compareIndices(final List<Integer> a, final List<Integer> b) {
        for (int i = 0; i < Math.min(a.size(), b.size()); i++) {
            final int compared = Integer.compare(a.get(i), b.get(i));
            if (compared != 0) {
                return compared;
            }
        }
        return Integer.compare(a.size(), b.size());
    }

    // The predicate a Data holding Data adds to the path of what it holds: its Name, none for a position in a list
    // (its items pool).
    private static String inParent(final String name) {
        return NestedData.positional(name)
                ? ""
                : "[@Name='" + name + "']";
    }

    private static void walk(final XmlElement node, final String path, final Map<FieldKey, List<String>> found) {
        final String name = node.localName();
        final String here = path + "/" + name;
        final List<XmlElement> children = node.childElements();
        if ("Data".equals(name) && node.get("Name") != null && node.get("Value") == null
            && children.stream().anyMatch(child -> "Data".equals(child.localName()))) {
            // A Data holding Data (data_parent): its own are keyed
            // under it, e.g. Data[@Name='mentions']/Data and mention, as the mapping keys them. A position in a
            // list (nested Data) is no key of its own: the items pool, one field for all.
            for (final XmlElement child : children) {
                walk(child, here + inParent(node.get("Name")), found);
            }
            return;
        }
        if ("Data".equals(name) && node.get("Name") != null) {
            found.computeIfAbsent(new FieldKey(here, node.get("Name")), k -> new ArrayList<>())
                    .add(Objects.requireNonNullElse(node.get("Value"), ""));
        } else if (children.isEmpty()) {
            found.computeIfAbsent(new FieldKey(here, null), k -> new ArrayList<>())
                    .add(ToolText.strip(NullSafe.string(node.text())));
        }
        for (final XmlElement child : children) {
            walk(child, here, found);
        }
    }


    // --------------------------------------------------------------------------------


    /// A field as the mapping keys it: an element's path (below Event, no slashes round it), and for a Data entry
    /// its Name.
    ///
    /// @param path The path, e.g. `EventSource/User/Id` or `EventDetail/Authenticate/Data`.
    /// @param name A Data entry's Name, or null.
    public record FieldKey(String path, String name) {

        /// @param entry A field mapping.
        /// @return Its key.
        public static FieldKey of(final FieldMapping entry) {
            return new FieldKey(entry.strippedPath() + inParents(entry.dataParent()), entry.dataName());
        }

        // The Data an entry is written in, as the steps after its path's Data: [@Name='mentions']/Data.
        private static String inParents(final String dataParent) {
            if (!JsonValues.truthy(dataParent)) {
                return "";
            }
            final StringBuilder steps = new StringBuilder();
            for (final String parent : dataParent.split("/", -1)) {
                steps.append(inParent(parent)).append("/Data");
            }
            return steps.toString();
        }

        /// @return The xpath it is documented by, e.g. `EventDetail/Authenticate/Data[@Name='sid']/@Value`.
        public String xpath() {
            return path + (JsonValues.truthy(name)
                    ? "[@Name='" + name + "']/@Value"
                    : "");
        }
    }

    // A row of a field of event types shown together: the event type, the key and its entry (null when not
    // mapped).
    private record Member(String name, FieldKey key, FieldMapping entry) {

    }

    // A key's distinct values, and whether any event had several.
    record Values(List<String> values, boolean several) {

    }

    // The sample: whether there is one, how many events, which rule wrote each, and those no rule wrote.
    private record Sample(boolean sampled, int total, Map<String, List<XmlElement>> byRule,
                          List<XmlElement> unexplained) {

        /// @param rule A rule's name.
        /// @return The events it wrote.
        List<XmlElement> eventsOf(final String rule) {
            return byRule.getOrDefault(rule, List.of());
        }

        /// @return Every event a rule wrote, rule by rule.
        List<XmlElement> every() {
            return byRule.values().stream().flatMap(List::stream).toList();
        }
    }

    // What the tables are drawn from.
    private record Context(TranslationMapping mapping, EventSchema schema, List<EventRule> rules,
                           Map<String, Map<FieldKey, FieldMapping>> effective, Sample sample,
                           Comparator<FieldMapping> order, Descriptions described,
                           Map<FieldMapping, List<FieldMapping>> groups,
                           Map<FieldMapping, String> mappedAt,
                           Map<String, String> notes,
                           Map<String, List<String>> suggested,
                           MappingReasons reasons) {

        // An entry's source: a group's field's names its items; a kept code says what it was mapped to.
        String source(final FieldMapping entry) {
            final String keptAt = mappedAt.get(entry);
            if (keptAt != null) {
                return FieldDocs.sourceText(entry) + " as read (the code mapped at `" + keptAt + "`)";
            }
            return FieldDocs.sourceText(entry, groups.getOrDefault(entry, List.of()));
        }
    }
}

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

package stroom.mcp.impl.tools;

import stroom.ai.impl.tools.ToolArgs;
import stroom.ai.impl.tools.ToolRefusal;
import stroom.ai.impl.tools.ToolSchema;
import stroom.ai.impl.tools.ToolSchema.ArraySchema;
import stroom.ai.impl.tools.ToolSchema.ObjectSchema;
import stroom.ai.impl.tools.ToolText;
import stroom.ai.impl.tools.processing.MergedPipeline.ElementProperty;
import stroom.ai.impl.tools.sample.ToolJson;
import stroom.mcp.impl.tools.PipelineWrites.Layout;
import stroom.pipeline.shared.data.PipelineData;
import stroom.pipeline.shared.data.PipelineDataBuilder;
import stroom.pipeline.shared.data.PipelineElement;
import stroom.pipeline.shared.data.PipelineLink;
import stroom.util.shared.NullSafe;

import java.util.ArrayList;
import java.util.Collection;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/// The two named changes to a pipeline's structure the build's tools make, in the CHILD only (the template stays as it
/// is, so later fixes to it reach every source), as `replace_parser` swaps the parser:
/// - `readers`: reader elements inserted, in order, between what feeds the parser (Source) and the parser, e.g. a
///   FindReplaceFilter writing a sentinel for a control character that separates fields;
/// - `split`: a SplitFilter's splitDepth and splitCount set on the pipeline's own, or one inserted right after the
///   parser where the template has none.
///
/// A reader the build added can be removed again. Any other insert or relink is refused up front, naming what is
/// missing, the canvas step for the user, and how the build resumes ([#notBuildable]).
final class PipelineStructure {

    /// create_pipeline's and update_pipeline's argument for the readers.
    static final String READERS_ARG = "readers";
    /// create_pipeline's and update_pipeline's argument for the SplitFilter.
    static final String SPLIT_ARG = "split";
    /// update_pipeline's argument for readers the build added that are to go.
    static final String REMOVE_READERS_ARG = "remove_readers";
    /// The reader element types the tools insert, each with its properties (as their `*Element` classes in
    /// `stroom.pipeline.reader` declare them).
    static final Map<String, List<String>> READER_PROPERTIES = readerProperties();
    /// The readers that read the stream's bytes, not its characters: before any reader of characters.
    static final Set<String> BYTE_READERS = Set.of("BOMRemovalFilterInput");
    static final String SPLIT_FILTER = "SplitFilter";
    static final String FIND_REPLACE = "FindReplaceFilter";
    static final String SPLIT_DEPTH = "splitDepth";
    static final String ESCAPE_FIND = "escapeFind";
    static final String ESCAPE_REPLACEMENT = "escapeReplacement";
    static final String SPLIT_COUNT = "splitCount";
    /// The CombinedParser's property that takes the characters XML doesn't allow out of the text.
    static final String FIX_INVALID_CHARS = "fixInvalidChars";
    /// The schema of a reader, for the tools' descriptions.
    static final String READER_EXAMPLE = "[{\"type\": \"FindReplaceFilter\", \"find\": \"\\\\u0000\", "
                                         + "\"replacement\": \"\\\\u2400\", \"why\": \"NUL separates the "
                                         + "fields\"}]";

    // What a refused replacement is told to use instead.
    private static final String USE_A_PICTURE = "Use a printable Control Picture (U+2400-U+243F) no value holds, "
                                                + "e.g. \\u2400 (␀); profile_sample's readers give one.";
    private static final String SOURCE = "Source";
    private static final String WHY = "why";
    private static final String TYPE = "type";
    private static final String PROPERTIES = "properties";
    private static final Pattern WHOLE = Pattern.compile("\\d+");
    // A Java escape a FindReplaceFilter decodes (escapeReplacement true, its default), e.g. \\u2400.
    // The parsers that read text with a Data Splitter.
    private static final Set<String> TEXT_PARSERS = Set.of("DSParser", "CombinedParser");
    private static final Pattern JAVA_ESCAPE = Pattern.compile("\\\\u([0-9a-fA-F]{4})");

    private PipelineStructure() {
        // Static only.
    }

    /// @param types A pipeline's element types, by id.
    /// @param chain Its element ids in processing order.
    /// @return The id of its parser (the first in the chain).
    /// @throws ToolRefusal if it has none.
    static String parser(final Map<String, String> types, final List<String> chain) {
        return chain.stream()
                .filter(id -> PipelineWrites.PARSERS.contains(types.get(id)))
                .findFirst()
                .orElseThrow(() -> new ToolRefusal("The pipeline has no parser to put readers before or a "
                                                   + "SplitFilter after."));
    }

    /// Inserts the readers, in order, between what feeds the parser and the parser, relinked as replace_parser
    /// relinks: the link into the parser removed, the readers linked in its place.
    ///
    /// @param layout   The pipeline as it will be (the template merged, with the child's changes so far).
    /// @param delta    The child's changes, added to.
    /// @param readers  The readers.
    /// @param pipeline The pipeline's name, for a refusal.
    /// @return The readers' properties to set, and each reader as the form shows it.
    /// @throws ToolRefusal if they can't go there.
    static Change insertReaders(final Layout layout,
                                final Delta delta,
                                final List<ReaderRequest> readers,
                                final String pipeline) {
        if (readers.isEmpty()) {
            return Change.NONE;
        }
        final Map<String, String> types = layout.elements();
        final String parser = parser(types, layout.chain());
        final List<PipelineLink> into = layout.links().stream()
                .filter(link -> link.getTo().equals(parser))
                .toList();
        final String feeder;
        if (into.isEmpty()) {
            // A template from before Stroom drew its Source element: the parser is fed from Source.
            if (!types.containsKey(SOURCE)) {
                delta.addElement(new PipelineElement(SOURCE, SOURCE));
            }
            feeder = SOURCE;
        } else if (into.size() > 1) {
            throw notBuildable(pipeline, "readers before a parser fed by " + into.size() + " elements ("
                                         + ToolText.list(into.stream().map(PipelineLink::getFrom).toList()) + ")",
                    "link " + describe(readers) + " in, in that order, between what feeds " + parser + " and "
                    + parser);
        } else {
            feeder = into.getFirst().getFrom();
            delta.removeLink(into.getFirst());
        }
        String previousType = types.getOrDefault(feeder, SOURCE);
        if (!SOURCE.equals(previousType) && !READER_PROPERTIES.containsKey(previousType)) {
            throw notBuildable(pipeline, "readers before the parser, which " + feeder + " (" + previousType
                                         + ") feeds rather than Source or a reader", "link " + describe(readers)
                                                                                    + " in before " + parser);
        }
        final Set<String> taken = new HashSet<>(types.keySet());
        final List<PropertyValue> properties = new ArrayList<>();
        final List<String> shown = new ArrayList<>();
        final List<String> ids = new ArrayList<>();
        String from = feeder;
        for (final ReaderRequest reader : readers) {
            if (BYTE_READERS.contains(reader.type()) && !SOURCE.equals(previousType)
                && !BYTE_READERS.contains(previousType)) {
                throw new ToolRefusal(reader.type() + " reads the stream's bytes, so it goes before any reader of "
                                      + "characters (" + previousType + "): list it first in readers.");
            }
            final String id = uniqueId(PipelineWrites.elementId(reader.type()), taken);
            delta.addElement(new PipelineElement(id, reader.type()));
            delta.addLink(new PipelineLink(from, id));
            reader.properties().forEach((name, value) -> properties.add(PropertyValue.plain(id, name, value)));
            shown.add(id + " (" + reader.type() + ")" + reader.shownProperties() + ": " + reader.why());
            ids.add(id);
            from = id;
            previousType = reader.type();
        }
        delta.addLink(new PipelineLink(from, parser));
        return new Change(properties, shown, ids);
    }

    /// Sets splitDepth (and splitCount) on the pipeline's SplitFilter after the parser, or, where it has none,
    /// inserts one right after the parser, relinked as the readers are.
    ///
    /// @param layout   The pipeline as it will be.
    /// @param delta    The child's changes, added to.
    /// @param split    The split, or null.
    /// @param pipeline The pipeline's name, for a refusal.
    /// @return The SplitFilter's properties to set, and the change as the form shows it.
    /// @throws ToolRefusal if the parser feeds nothing.
    static Change split(final Layout layout, final Delta delta, final SplitRequest split, final String pipeline) {
        if (split == null) {
            return Change.NONE;
        }
        final Map<String, String> types = layout.elements();
        final List<String> chain = layout.chain();
        final String parser = parser(types, chain);
        final Optional<String> existing = chain.subList(chain.indexOf(parser), chain.size()).stream()
                .filter(id -> SPLIT_FILTER.equals(types.get(id)))
                .findFirst();
        final String id;
        final String what;
        if (existing.isPresent()) {
            id = existing.get();
            what = id + " (the pipeline's SplitFilter)";
        } else {
            final List<PipelineLink> out = layout.links().stream()
                    .filter(link -> link.getFrom().equals(parser))
                    .toList();
            if (out.isEmpty()) {
                throw notBuildable(pipeline, "a SplitFilter after a parser that feeds nothing",
                        "add a SplitFilter after " + parser + " and link it to the step that reads the records");
            }
            id = uniqueId(PipelineWrites.elementId(SPLIT_FILTER), new HashSet<>(types.keySet()));
            delta.addElement(new PipelineElement(id, SPLIT_FILTER));
            delta.addLink(new PipelineLink(parser, id));
            for (final PipelineLink link : out) {
                delta.removeLink(link);
                delta.addLink(new PipelineLink(id, link.getTo()));
            }
            what = id + " (a SplitFilter added after " + parser + ")";
        }
        final List<PropertyValue> properties = new ArrayList<>();
        properties.add(PropertyValue.plain(id, SPLIT_DEPTH, (long) split.depth()));
        if (split.count() != null) {
            properties.add(PropertyValue.plain(id, SPLIT_COUNT, (long) split.count()));
        }
        return new Change(properties, List.of(what + ": splitDepth " + split.depth() + (split.count() == null
                ? ""
                : ", splitCount " + split.count())), List.of(id));
    }

    /// Removes readers the build added (with readers=), linking what fed each to what it fed.
    ///
    /// @param layout   The pipeline as it is.
    /// @param own      The pipeline's own layer.
    /// @param delta    Its changes, made to its own layer.
    /// @param ids      The readers' element ids.
    /// @param pipeline The pipeline's name, for a refusal.
    /// @return The readers removed, as the form shows them.
    /// @throws ToolRefusal if one isn't a reader the build added.
    static Change removeReaders(final Layout layout,
                                final PipelineData own,
                                final Delta delta,
                                final List<String> ids,
                                final String pipeline) {
        if (ids.isEmpty()) {
            return Change.NONE;
        }
        final Map<String, String> added = new LinkedHashMap<>();
        NullSafe.list(NullSafe.get(own, PipelineData::getAddedElements))
                .forEach(element -> added.put(element.getId(), element.getType()));
        final List<String> shown = new ArrayList<>();
        // The pipeline's links as each removal leaves them.
        final List<PipelineLink> links = new ArrayList<>(layout.links());
        for (final String id : ids) {
            final String type = added.get(id);
            if (type == null || !READER_PROPERTIES.containsKey(type)) {
                if (layout.elements().containsKey(id)) {
                    throw notBuildable(pipeline, "removing " + id + " (" + layout.elements().get(id) + "), which "
                                                 + "the build didn't add (remove_readers removes only readers "
                                                 + "readers= added)", "remove " + id + " and link what fed it to "
                                                                      + "what it fed");
                }
                throw new ToolRefusal("No element '" + id + "' in this pipeline; the readers the build added are "
                                      + ToolText.list(added.entrySet().stream()
                        .filter(entry -> READER_PROPERTIES.containsKey(entry.getValue()))
                        .map(Map.Entry::getKey)
                        .toList()));
            }
            final List<PipelineLink> into = links.stream().filter(link -> link.getTo().equals(id)).toList();
            final List<PipelineLink> out = links.stream().filter(link -> link.getFrom().equals(id)).toList();
            delta.dropAddedElement(id);
            into.forEach(delta::removeLink);
            out.forEach(delta::removeLink);
            links.removeAll(into);
            links.removeAll(out);
            for (final PipelineLink in : into) {
                for (final PipelineLink next : out) {
                    final PipelineLink joined = new PipelineLink(in.getFrom(), next.getTo());
                    delta.addLink(joined);
                    links.add(joined);
                }
            }
            shown.add(id + " (" + type + ")");
        }
        return new Change(List.of(), shown, List.copyOf(ids));
    }

    /// The readers a pipeline's own layer added before its parser, with their properties, as readers= gives them:
    /// a new version carries them, as it carries the previous version's plain settings.
    ///
    /// @param layout The pipeline, merged.
    /// @param own    Its own layer.
    /// @param why    Why each is carried, for the form.
    /// @return The readers, in chain order.
    static List<ReaderRequest> addedReaders(final Layout layout, final PipelineData own, final String why) {
        final Set<String> added = new HashSet<>();
        NullSafe.list(NullSafe.get(own, PipelineData::getAddedElements)).stream()
                .filter(element -> READER_PROPERTIES.containsKey(element.getType()))
                .forEach(element -> added.add(element.getId()));
        final List<ReaderRequest> readers = new ArrayList<>();
        for (final String id : layout.chain()) {
            if (!added.contains(id)) {
                continue;
            }
            final Map<String, Object> properties = new LinkedHashMap<>();
            layout.properties().forEach((key, value) -> {
                if (id.equals(key.element()) && value != null) {
                    properties.put(key.name(), value);
                }
            });
            readers.add(new ReaderRequest(layout.elements().get(id), properties, why));
        }
        return readers;
    }

    /// The SplitFilter a pipeline's own layer added after its parser, as split= gives it: a new version carries it.
    ///
    /// @param layout The pipeline, merged.
    /// @param own    Its own layer.
    /// @return Its depth and count; null when its own layer added none.
    static SplitRequest addedSplit(final Layout layout, final PipelineData own) {
        final Optional<String> id = NullSafe.list(NullSafe.get(own, PipelineData::getAddedElements)).stream()
                .filter(element -> SPLIT_FILTER.equals(element.getType()))
                .map(PipelineElement::getId)
                .findFirst();
        if (id.isEmpty()) {
            return null;
        }
        final Object depth = layout.properties().get(new ElementProperty(id.get(), SPLIT_DEPTH));
        final Object count = layout.properties().get(new ElementProperty(id.get(), SPLIT_COUNT));
        if (depth == null) {
            return null;
        }
        final Map<String, Object> given = new LinkedHashMap<>();
        given.put("depth", depth);
        if (count != null) {
            given.put("count", count);
        }
        return SplitRequest.of(given, SPLIT_ARG);
    }

    /// Refuses a pipeline for a sample whose fields a control character separates when no FindReplaceFilter before
    /// its parser writes their sentinel: the splitter was built from the text as that reader gives it, and Stroom's
    /// parser would run the fields together. A FindReplaceFilter writing anything else (noise made a space, say) is
    /// not the reader (seen in a SAP onboarding test, 2026-12-11: any FindReplaceFilter passed the check).
    ///
    /// @param sampleReaders The readers the build's sample needs ([stroom.ai.impl.tools.sample.StroomInput#readers]).
    /// @param inherited     The properties the pipeline has before the call.
    /// @param given         The properties the call sets (the readers' among them).
    /// @param planned       The pipeline as it will be.
    /// @throws ToolRefusal if it lacks them.
    static void refuseMissingReaders(final List<Map<String, Object>> sampleReaders,
                                     final Map<ElementProperty, Object> inherited,
                                     final List<PropertyValue> given,
                                     final Layout planned) {
        if (sampleReaders.isEmpty()) {
            return;
        }
        final Map<String, String> types = planned.elements();
        final List<String> chain = planned.chain();
        final int parserAt = chain.indexOf(parser(types, chain));
        final Map<String, String> replacements = new LinkedHashMap<>();
        inherited.forEach((key, value) -> {
            if ("replacement".equals(key.name())) {
                replacements.put(key.element(), decoded(value));
            }
        });
        given.forEach(property -> {
            if ("replacement".equals(property.name())) {
                replacements.put(property.element(), decoded(property.value()));
            }
        });
        final List<String> readers = chain.subList(0, Math.max(0, parserAt)).stream()
                .filter(id -> FIND_REPLACE.equals(types.get(id)))
                .toList();
        final Set<String> written = new HashSet<>();
        readers.forEach(id -> written.add(replacements.getOrDefault(id, "")));
        final List<String> missing = sampleReaders.stream()
                .map(reader -> decoded(reader.get("replacement")))
                .filter(sentinel -> !sentinel.isEmpty() && !written.contains(sentinel))
                .map(sentinel -> sentinel + String.format(" (U+%04X)", sentinel.codePointAt(0)))
                .toList();
        if (missing.isEmpty()) {
            return;
        }
        throw new ToolRefusal("The build's sample separates its fields with a control character that Stroom's "
                              + "parser takes out, so the fields would run together: the splitter was built from "
                              + "the text as a FindReplaceFilter before the parser gives it, writing a sentinel no "
                              + "value holds (" + String.join(", ", missing) + ")" + (readers.isEmpty()
                ? ""
                : ", which " + String.join(", ", readers) + " doesn't write") + ". Call again with readers="
                              + ToolJson.dumps(sampleReaders) + " (as profile_sample gives them).");
    }

    /// @param planned A pipeline.
    /// @return Whether its parser reads text with a Data Splitter (a DSParser or a CombinedParser), as a sample
    /// whose fields a control character separates is read.
    static boolean readsText(final Layout planned) {
        return planned.chain().stream()
                .map(id -> planned.elements().get(id))
                .filter(PipelineWrites.PARSERS::contains)
                .findFirst()
                .filter(TEXT_PARSERS::contains)
                .isPresent();
    }

    // A FindReplaceFilter's replacement as it writes it: its Java escapes (backslash, u, four hex digits) decoded, as
    // the filter decodes them.
    private static String decoded(final Object value) {
        if (value == null) {
            return "";
        }
        final Matcher escape = JAVA_ESCAPE.matcher(String.valueOf(value));
        final StringBuilder out = new StringBuilder();
        while (escape.find()) {
            escape.appendReplacement(out, Matcher.quoteReplacement(new String(Character.toChars(
                    Integer.parseInt(escape.group(1), 16)))));
        }
        escape.appendTail(out);
        return out.toString();
    }

    /// What would take a field separator out after all, for a sample whose fields a control character separates:
    /// the CombinedParser's fixInvalidChars (it takes them out, as the parser does), an InvalidXMLCharFilterReader
    /// (it makes each one the same replacement character), or a FindReplaceFilter writing white space (values hold
    /// spaces).
    ///
    /// @param sampleReaders The readers the build's sample needs.
    /// @param inherited     The template's properties.
    /// @param given         The properties the call sets (the readers' among them).
    /// @param planned       The pipeline as it will be.
    /// @return A warning for each; none for a sample with no separator.
    static List<String> separatorWarnings(final List<Map<String, Object>> sampleReaders,
                                          final Map<ElementProperty, Object> inherited,
                                          final List<PropertyValue> given,
                                          final Layout planned) {
        if (sampleReaders.isEmpty()) {
            return List.of();
        }
        final List<String> warnings = new ArrayList<>();
        final Map<String, Object> set = new LinkedHashMap<>();
        inherited.forEach((key, value) -> set.put(key.element() + "." + key.name(), value));
        given.forEach(property -> set.put(property.dotted(), property.value()));
        set.forEach((dotted, value) -> {
            if (dotted.endsWith("." + FIX_INVALID_CHARS) && "true".equalsIgnoreCase(String.valueOf(value).strip())) {
                warnings.add(dotted + " is true: the parser then takes the control characters out of the text, the "
                             + "field separator among them, so don't rely on it; the readers' sentinel keeps the "
                             + "fields apart (set it false).");
            }
            if (dotted.endsWith(".replacement") && String.valueOf(value).isBlank()
                && FIND_REPLACE.equals(planned.elements().get(dotted.substring(0, dotted.lastIndexOf('.'))))) {
                warnings.add(dotted + " is white space: values hold spaces, so a field separator made a space "
                             + "can't be told from them; use the sentinel profile_sample gives.");
            }
        });
        planned.elements().forEach((id, type) -> {
            if ("InvalidXMLCharFilterReader".equals(type)) {
                warnings.add(id + " (InvalidXMLCharFilterReader) makes every control character the same "
                             + "replacement character, so put the separator's FindReplaceFilter before it.");
            }
        });
        return warnings;
    }

    /// Refuses a FindReplaceFilter's find or replacement given in set_properties as readers= refuses it
    /// ([ReaderRequest]): an empty find or replacement, or a replacement holding a character that isn't printable (a
    /// control character other than a tab or new line, which Stroom's Data Splitter drops, or a Private Use Area
    /// one), as written or as a `\\uXXXX` escape the filter decodes.
    ///
    /// @param types      Each element's type, by its id.
    /// @param properties The properties to set.
    /// @throws ToolRefusal if one is such a find or replacement.
    static void checkFindReplace(final Map<String, String> types, final List<PropertyValue> properties) {
        for (final PropertyValue property : properties) {
            if (!FIND_REPLACE.equals(types.get(property.element())) || property.docUuid() != null) {
                continue;
            }
            if ("find".equals(property.name())) {
                requireFind(property.value(), property.element());
            } else if ("replacement".equals(property.name())) {
                requireReplacement(property.value(), property.element());
            }
        }
    }

    // A FindReplaceFilter's find: given and not empty.
    private static void requireFind(final Object find, final String at) {
        if (find == null || String.valueOf(find).isEmpty()) {
            throw new ToolRefusal(at + ".find is required: the text (or regex, with regex: true) to replace");
        }
    }

    // A FindReplaceFilter's replacement: given, not empty (it would silently delete what is found: a field
    // separator, say), and printable.
    private static void requireReplacement(final Object replacement, final String at) {
        if (replacement == null || String.valueOf(replacement).isEmpty()) {
            throw new ToolRefusal(at + ".replacement is required and not empty: an empty replacement silently "
                                  + "deletes what is found, so a field separator would run the fields together. "
                                  + "For a separator, a sentinel no value holds (profile_sample's readers give "
                                  + "one); for noise between fields, a space.");
        }
        final String text = String.valueOf(replacement);
        final List<Integer> written = new ArrayList<>();
        text.codePoints().forEach(written::add);
        final Matcher escape = JAVA_ESCAPE.matcher(text);
        while (escape.find()) {
            written.add(Integer.parseInt(escape.group(1), 16));
        }
        for (final int c : written) {
            if (c < ' ' && c != '\t' && c != '\n') {
                // Seen 2026-12-04: NUL replaced by US still ran the fields together.
                throw new ToolRefusal(at + ".replacement holds " + String.format("U+%04X", c) + ", a control "
                                      + "character: Stroom's Data Splitter drops it (it drops every character "
                                      + "below a space but tab and new line before it splits), so the fields "
                                      + "would run together. " + USE_A_PICTURE);
            }
            if (!printable(c)) {
                throw new ToolRefusal(at + ".replacement holds " + String.format("U+%04X", c) + ", "
                                      + (Character.getType(c) == Character.PRIVATE_USE
                        ? "a Private Use Area character"
                        : "a character that isn't printable")
                                      + ": such a character may not survive the pipeline (a Private Use Area "
                                      + "sentinel was blanked, seen 2026-12-02). " + USE_A_PICTURE);
            }
        }
    }

    // Whether a replacement may write it: a tab or line break, or a character that is neither a control, a format
    // character, a lone surrogate, unassigned, a Private Use Area one nor a line or paragraph separator.
    private static boolean printable(final int c) {
        if (c == '\t' || c == '\n') {
            return true;
        }
        final int type = Character.getType(c);
        return type != Character.CONTROL && type != Character.FORMAT && type != Character.SURROGATE
               && type != Character.UNASSIGNED && type != Character.PRIVATE_USE
               && type != Character.LINE_SEPARATOR && type != Character.PARAGRAPH_SEPARATOR;
    }

    /// @return The schema of readers= ([ReaderRequest]).
    static ToolSchema readersSchema() {
        return ArraySchema.builder()
                .description("Readers to put before the parser, in order, in this pipeline only (the template is "
                             + "untouched), e.g. " + READER_EXAMPLE + ": for control characters that separate fields "
                             + "(profile_sample gives the readers). Each is shown to the user with why.")
                .items(ObjectSchema.builder()
                        .addEnumProperty(TYPE, List.copyOf(READER_PROPERTIES.keySet()), "The reader element.")
                        .addStringProperty(WHY, "Why it is there, shown to the user.")
                        .addStringProperty("find", "FindReplaceFilter: the text (or regex) replaced.")
                        .addStringProperty("replacement", "FindReplaceFilter: what replaces it; never empty.")
                        .addBooleanProperty("regex", "FindReplaceFilter: find is a regex.")
                        .required(TYPE, WHY)
                        .build())
                .build();
    }

    /// @return The schema of split= ([SplitRequest]).
    static ToolSchema splitSchema() {
        return ObjectSchema.builder()
                .description("The SplitFilter after the parser: set on the pipeline's own, or added where it has "
                             + "none. Needed when one document is past the XSLT step's element limit "
                             + "(profile_sample's split_warning, or the step's Max element count error).")
                .addIntegerProperty("depth", "splitDepth: where the records sit in the parser's output, the root "
                                             + "being 1 (profile_sample's split_depth).")
                .addIntegerProperty("count", "splitCount: records a chunk.")
                .required("depth")
                .build();
    }

    /// @param unknown  Element ids set_properties names that the pipeline doesn't have.
    /// @param types    The element types this Stroom has.
    /// @param elements The pipeline's element types, by id: an id of a type it has is a wrong id, said elsewhere.
    /// @param where    The pipeline's name, or how the user finds it.
    /// @throws ToolRefusal saying how a reader or SplitFilter is added (readers=, split=), or, for another element
    ///                     type, that the tools can't build it ([#notBuildable]); nothing if none is one.
    static void refuseUnknownElements(final Collection<String> unknown,
                                      final Collection<String> types,
                                      final Map<String, String> elements,
                                      final String where) {
        final Set<String> held = new HashSet<>(elements.values());
        for (final String id : unknown) {
            final String base = id.replaceFirst("\\d+$", "");
            if (held.stream().anyMatch(type -> PipelineWrites.elementId(type).equals(base))) {
                continue;
            }
            for (final String type : READER_PROPERTIES.keySet()) {
                if (PipelineWrites.elementId(type).equals(base)) {
                    throw new ToolRefusal("The pipeline has no " + id + " (" + type + "): set_properties sets only "
                                          + "elements it has. Add it with readers=[{type: '" + type + "', "
                                          + "<its properties>, why: ...}] (" + ToolText.list(
                            READER_PROPERTIES.get(type)) + "), which puts it before the parser.");
                }
            }
            if (PipelineWrites.elementId(SPLIT_FILTER).equals(base)) {
                throw new ToolRefusal("The pipeline has no " + id + " (SplitFilter): split={depth: <where the "
                                      + "records sit>, count: <records a chunk>} adds one after the parser.");
            }
            for (final String type : types) {
                if (!PipelineWrites.PARSERS.contains(type) && PipelineWrites.elementId(type).equals(base)) {
                    throw notBuildable(where, "a " + type + " element (" + id + ")", "add a " + type
                                                                                    + " where it belongs and set "
                                                                                    + "its properties");
                }
            }
        }
    }

    /// The refusal of a change to a pipeline's structure the tools can't make: said up front, rather than a chain of
    /// refusals.
    ///
    /// @param pipeline   The pipeline's name, or how the user finds it.
    /// @param missing    What the pipeline needs that the tools can't build.
    /// @param canvasStep What the user does on the pipeline's canvas.
    /// @return The refusal.
    static ToolRefusal notBuildable(final String pipeline, final String missing, final String canvasStep) {
        return new ToolRefusal("This needs " + missing + ", which create_pipeline and update_pipeline can't build: "
                               + "they insert only readers before the parser (readers=) and a SplitFilter after "
                               + "it (split=), and swap the parser (replace_parser). Ask the user to do it on the "
                               + "pipeline's canvas: open " + pipeline + " in Stroom, on its Structure tab "
                               + canvasStep + ", and save. Once the user says it is done, the build resumes with "
                               + "step_sample on the pipeline.");
    }

    // The first id not taken: the base, then base2, base3 ...
    private static String uniqueId(final String base, final Set<String> taken) {
        String id = base;
        int n = 2;
        while (taken.contains(id)) {
            id = base + n++;
        }
        taken.add(id);
        return id;
    }

    private static String describe(final List<ReaderRequest> readers) {
        return ToolText.list(readers.stream().map(ReaderRequest::type).toList());
    }

    private static Map<String, List<String>> readerProperties() {
        final Map<String, List<String>> properties = new LinkedHashMap<>();
        properties.put(FIND_REPLACE, List.of("find", "replacement", "regex", "escapeFind", "escapeReplacement",
                "maxReplacements", "dotAll", "bufferSize", "showReplacementCount"));
        properties.put("InvalidXMLCharFilterReader", List.of("xmlVersion", "warnOnReplacement"));
        properties.put("BOMRemovalFilterInput", List.of());
        properties.put("BadTextXMLFilterReader", List.of("tags"));
        return properties;
    }


    // --------------------------------------------------------------------------------


    /// A reader to insert before the parser.
    ///
    /// @param type       Its element type, one of [#READER_PROPERTIES].
    /// @param properties Its properties, by name, as given (FindReplaceFilter's find and replacement escaped as it
    ///                   unescapes them).
    /// @param why        Why it is there, shown to the user.
    record ReaderRequest(String type, Map<String, Object> properties, String why) {

        /// Reads the readers a call gives: a list of {type, why, and its properties (or `properties`: {...})}, one
        /// such object, or the list as JSON text.
        ///
        /// @param given    The argument, or null.
        /// @param argument The argument's name, for a refusal.
        /// @return The readers, in order.
        /// @throws ToolRefusal if one isn't a reader the tools insert, or its properties aren't its element's.
        static List<ReaderRequest> listOf(final Object given, final String argument) {
            final List<Object> items = ToolArgs.oneOrMore(given);
            final List<ReaderRequest> readers = new ArrayList<>();
            for (int i = 0; i < items.size(); i++) {
                final String at = argument + "[" + i + "]";
                if (!(items.get(i) instanceof final Map<?, ?> map)) {
                    throw new ToolRefusal(at + " is an object, e.g. " + READER_EXAMPLE);
                }
                readers.add(of(map, at));
            }
            return readers;
        }

        private static ReaderRequest of(final Map<?, ?> map, final String at) {
            final String given = map.get(TYPE) == null
                    ? null
                    : String.valueOf(map.get(TYPE)).strip();
            final String type = READER_PROPERTIES.keySet().stream()
                    .filter(known -> known.equalsIgnoreCase(given))
                    .findFirst()
                    .orElseThrow(() -> new ToolRefusal(at + ".type is one of " + ToolText.list(
                            List.copyOf(READER_PROPERTIES.keySet())) + ", not " + ToolText.repr(given)
                                                       + ": those are the readers the tools put before the parser. "
                                                       + "Another element is for the user to add on the pipeline's "
                                                       + "canvas (its Structure tab)."));
            final Object why = map.get(WHY);
            if (why == null || String.valueOf(why).isBlank()) {
                throw new ToolRefusal(at + ".why is required: the user is shown each reader and why it is there");
            }
            final Map<String, Object> properties = new LinkedHashMap<>();
            map.forEach((key, value) -> {
                final String name = String.valueOf(key);
                if (!TYPE.equals(name) && !WHY.equals(name) && !PROPERTIES.equals(name)) {
                    properties.put(name, value);
                }
            });
            if (map.get(PROPERTIES) instanceof final Map<?, ?> nested) {
                nested.forEach((key, value) -> properties.put(String.valueOf(key), value));
            }
            final List<String> allowed = READER_PROPERTIES.get(type);
            final List<String> unknown = properties.keySet().stream().filter(name -> !allowed.contains(name)).toList();
            if (!unknown.isEmpty()) {
                throw new ToolRefusal(at + ": " + type + " has no " + ToolText.list(unknown) + "; its properties "
                                      + "are " + ToolText.list(allowed));
            }
            if (FIND_REPLACE.equals(type)) {
                findReplace(properties, at);
            }
            return new ReaderRequest(type, properties, String.valueOf(why).strip());
        }

        // A FindReplaceFilter's find and replacement: both given, the replacement never empty (it would silently
        // delete what is found: a field separator, say). The filter runs find and replacement through commons-text's
        // unescapeJava while escapeFind and escapeReplacement are true (their default), which decodes \\u0000 but
        // turns any other escape \X into X (\x00 becomes x00, \d becomes d): a regex is written with escapeFind
        // false, taken as written (java.util.regex reads \x00 and \\u0000 itself), and a literal's characters
        // outside printable ASCII as \\uXXXX, which unescapeJava decodes, so the pipeline holds plain ASCII.
        private static void findReplace(final Map<String, Object> properties, final String at) {
            final Object find = properties.get("find");
            requireFind(find, at);
            final Object replacement = properties.get("replacement");
            requireReplacement(replacement, at);
            final boolean regex = isTrue(properties.get("regex"));
            if (regex) {
                if (isTrue(properties.get(ESCAPE_FIND)) && String.valueOf(find).matches("(?s).*\\\\[^u].*")) {
                    throw new ToolRefusal(at + ": escapeFind true runs the regex through unescapeJava first, which "
                                          + "turns \\x00 into x00 and \\d into d: leave escapeFind out (a regex "
                                          + "is written with it false) or false.");
                }
                properties.put(ESCAPE_FIND, false);
                properties.put("find", escaped(String.valueOf(find)));
            } else if (!isFalse(properties.get(ESCAPE_FIND))) {
                properties.put("find", escaped(String.valueOf(find)));
            }
            if (!isFalse(properties.get(ESCAPE_REPLACEMENT))) {
                properties.put("replacement", escaped(String.valueOf(replacement)));
            }
        }

        private static boolean isTrue(final Object value) {
            return value != null && "true".equalsIgnoreCase(String.valueOf(value).strip());
        }

        private static boolean isFalse(final Object value) {
            return value != null && "false".equalsIgnoreCase(String.valueOf(value).strip());
        }

        // Each character outside printable ASCII as a Java escape (\\u0000), as the filter unescapes it.
        private static String escaped(final String text) {
            final StringBuilder out = new StringBuilder(text.length());
            text.chars().forEach(c -> {
                if (c >= 0x20 && c < 0x7F) {
                    out.append((char) c);
                } else {
                    out.append(String.format("\\u%04x", c));
                }
            });
            return out.toString();
        }

        /// @return Its properties as the form shows them, e.g. ` find \\u0000 -> ␀`; empty for none.
        String shownProperties() {
            if (FIND_REPLACE.equals(type)) {
                return " " + properties.get("find") + " -> " + properties.get("replacement") + shownChar(
                        String.valueOf(properties.get("replacement"))) + (Boolean.TRUE.equals(regexFlag())
                        ? " (regex)"
                        : "");
            }
            if (properties.isEmpty()) {
                return "";
            }
            final List<String> each = new ArrayList<>();
            properties.forEach((name, value) -> each.add(name + " " + value));
            return " " + String.join(", ", each);
        }

        private Boolean regexFlag() {
            final Object regex = properties.get("regex");
            return regex != null && "true".equalsIgnoreCase(String.valueOf(regex).strip());
        }

        // The character a single escape stands for, e.g. " (␀)", so the user sees it.
        private static String shownChar(final String escapedText) {
            if (escapedText.length() == 6 && escapedText.startsWith("\\u")) {
                try {
                    final int c = Integer.parseInt(escapedText.substring(2), 16);
                    if (!Character.isISOControl(c)) {
                        return " (" + (char) c + ")";
                    }
                } catch (final NumberFormatException e) {
                    return "";
                }
            }
            return "";
        }
    }

    /// Where a SplitFilter cuts the parser's output: at the depth where the records sit, so many records a chunk.
    ///
    /// @param depth Its splitDepth: the root element is 1.
    /// @param count Its splitCount, or null to leave it as it is.
    record SplitRequest(int depth, Integer count) {

        /// @param given    The argument: {depth, count}, or a depth alone; null for none.
        /// @param argument The argument's name, for a refusal.
        /// @return The split, or null.
        /// @throws ToolRefusal if depth isn't a whole number of 1 or more, or count isn't.
        static SplitRequest of(final Object given, final String argument) {
            if (given == null || (given instanceof final String text && text.isBlank())) {
                return null;
            }
            Object read = given;
            if (given instanceof final String text && text.strip().startsWith("{")) {
                read = ToolArgs.literal(text.strip());
            }
            final Object depth;
            final Object count;
            if (read instanceof final Map<?, ?> map) {
                depth = map.containsKey("depth")
                        ? map.get("depth")
                        : map.get(SPLIT_DEPTH);
                count = map.containsKey("count")
                        ? map.get("count")
                        : map.get(SPLIT_COUNT);
            } else {
                depth = read;
                count = null;
            }
            final Integer readDepth = whole(depth);
            if (readDepth == null) {
                throw new ToolRefusal(argument + ".depth is required, a whole number of 1 or more: where the "
                                      + "records sit in the parser's output (the root element is 1), as "
                                      + "profile_sample's split_depth gives it");
            }
            final Integer readCount = whole(count);
            if (count != null && readCount == null) {
                throw new ToolRefusal(argument + ".count is a whole number of 1 or more: the records a chunk");
            }
            return new SplitRequest(readDepth, readCount);
        }

        private static Integer whole(final Object value) {
            if (value == null) {
                return null;
            }
            final String text = value instanceof final Number number && number.doubleValue() == Math.rint(
                    number.doubleValue())
                    ? String.valueOf(number.longValue())
                    : String.valueOf(value).strip().toLowerCase(Locale.ROOT);
            if (!WHOLE.matcher(text).matches() || text.length() > 9) {
                return null;
            }
            final int number = Integer.parseInt(text);
            return number >= 1
                    ? number
                    : null;
        }
    }

    /// A change to a pipeline's structure: the properties to set with it, and what the user is shown.
    ///
    /// @param properties The properties of the elements it adds or sets.
    /// @param shown      Each element, as the form shows it.
    /// @param ids        The elements' ids.
    record Change(List<PropertyValue> properties, List<String> shown, List<String> ids) {

        static final Change NONE = new Change(List.of(), List.of(), List.of());
    }

    /// A child's own changes to its structure: elements and links added and removed, over its pipeline data. A link
    /// removed that the child added is dropped from its added links (and the other way round), so the child's layer
    /// holds only what differs from its template.
    static final class Delta {

        private final PipelineDataBuilder builder;

        /// @param builder The child's pipeline data.
        Delta(final PipelineDataBuilder builder) {
            this.builder = builder;
        }

        /// @param element An element the child adds.
        void addElement(final PipelineElement element) {
            builder.getElements().getAddList().add(element);
        }

        /// @param id An element the child added, dropped with its properties.
        void dropAddedElement(final String id) {
            builder.getElements().getAddList().removeIf(element -> id.equals(element.getId()));
            builder.getProperties().getAddList().removeIf(property -> id.equals(property.getElement()));
        }

        /// @param link A link the pipeline is to have.
        void addLink(final PipelineLink link) {
            final List<PipelineLink> removed = builder.getLinks().getRemoveList();
            if (removed.contains(link)) {
                removed.remove(link);
            } else if (!builder.getLinks().getAddList().contains(link)) {
                builder.getLinks().getAddList().add(link);
            }
        }

        /// @param link A link the pipeline is not to have.
        void removeLink(final PipelineLink link) {
            final List<PipelineLink> added = builder.getLinks().getAddList();
            if (added.contains(link)) {
                added.remove(link);
            } else if (!builder.getLinks().getRemoveList().contains(link)) {
                builder.getLinks().getRemoveList().add(link);
            }
        }

        /// @return The child's pipeline data as it now is.
        PipelineData build() {
            return builder.build();
        }
    }
}

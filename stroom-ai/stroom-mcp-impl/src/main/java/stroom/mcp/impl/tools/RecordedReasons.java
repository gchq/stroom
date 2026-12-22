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

import stroom.ai.impl.tools.JsonValues;
import stroom.ai.impl.tools.catalogue.Catalogue;
import stroom.ai.impl.tools.catalogue.EventType;
import stroom.ai.impl.tools.catalogue.Placement;
import stroom.ai.impl.tools.documents.KeptMapping;
import stroom.ai.impl.tools.draft.SourceNotes;
import stroom.ai.impl.tools.fielddoc.MappingReasons;
import stroom.ai.impl.tools.generation.FieldMapping;
import stroom.util.shared.NullSafe;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.function.Predicate;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/// The Mapping reasons of the Events documentation's field tables ([MappingReasons]), derived only from what a build
/// already records: its source notes' catalogue (fields kept as Data with why, descriptions confirmed) and
/// confirmation marks (the placements applied for the agent and where each came from), its build record (the user's
/// time zone, time source, date source and EventSource answers) and what is kept with the XSLT (the user's domain
/// split of users' Ids). Nothing recorded, nothing said.
final class RecordedReasons {

    /// Said of a placement the focused look at the event type's fields suggested.
    static final String BY_LOOK = "Suggested by the focused look at the event type's fields";
    /// Said of a placement the placement review suggested.
    static final String BY_REVIEW = "Suggested by the placement review";
    /// Said of a placement both suggested.
    static final String BY_BOTH = "Suggested by the focused look and the placement review";
    /// Said of an Id the user chose to split the domain off.
    static final String SPLIT_DOMAIN = "The user chose to split the domain off users' Ids";
    /// Said of an Id the user chose to keep whole.
    static final String KEEP_DOMAIN = "The user chose to keep the domain on users' Ids";
    /// Said of an optional EventSource value the user chose to add.
    static final String OPTIONAL_ADDED = "The user chose to add this optional value";
    /// Said of a System/Name given for each source type.
    static final String NAMES_EACH = "The user chose each source type's system name";

    private static final String EVENT_SOURCE = "EventSource/";
    private static final String EVENT_TIME = "EventTime/";
    private static final String TIME_CREATED = "EventTime/TimeCreated";
    private static final Pattern META_READ = Pattern.compile("stroom:meta\\('([^']*)'\\)");

    private RecordedReasons() {
        // Static only.
    }

    /// @param notesNow    The build's source notes, or null.
    /// @param record      The build's record ([BuildRecords#load]), or null.
    /// @param description The description of the XSLT documented (what is kept with it), or null.
    /// @return The reasons they record; [MappingReasons#NONE]'s where they record none.
    static MappingReasons of(final Map<String, Object> notesNow,
                             final Map<String, Object> record,
                             final String description) {
        final Catalogue catalogue = notesNow == null
                ? null
                : SourceNotes.catalogue(notesNow);
        final Map<String, Map<String, String>> keptAsData = new LinkedHashMap<>();
        final Map<String, String> descriptions = new LinkedHashMap<>();
        if (catalogue != null) {
            for (final EventType type : catalogue.eventTypes()) {
                if (!type.keptAsData().isEmpty()) {
                    keptAsData.put(type.typeId(), type.keptAsData());
                }
                if (type.confirmed() && NullSafe.isNonBlankString(type.description())) {
                    descriptions.put(type.typeId(), type.description());
                }
            }
        }
        final List<MappingReasons.Chosen> chosen = new ArrayList<>();
        final Map<String, Object> kept = NullSafe.map(record);
        chosen.addAll(zoneChosen(kept));
        chosen.addAll(timesChosen(kept));
        chosen.addAll(eventSourceChosen(kept));
        chosen.addAll(domainsChosen(description));
        return new MappingReasons(keptAsData, placed(notesNow, catalogue), descriptions, chosen);
    }

    /// @param notesNow  The build's source notes, or null.
    /// @param catalogue Their catalogue, or null.
    /// @return By TypeId, the path (below the action element) of each placement applied for the agent that the
    ///         catalogue still has, with where it came from; one of an origin not known is left out.
    static Map<String, Map<String, String>> placed(final Map<String, Object> notesNow, final Catalogue catalogue) {
        final Map<String, Map<String, String>> out = new LinkedHashMap<>();
        if (notesNow == null || catalogue == null) {
            return out;
        }
        final Map<String, Object> confirming = CatalogueEventTypesTool.confirming(notesNow);
        final Map<String, Object> origins = JsonValues.mapOrEmpty(confirming.get(
                CatalogueEventTypesTool.APPLIED_ORIGIN));
        for (final String key : JsonValues.strings(confirming.get(CatalogueEventTypesTool.APPLIED_FOR_AGENT))) {
            final int space = key.lastIndexOf(' ');
            if (space <= 0) {
                continue;
            }
            final String typeId = key.substring(0, space);
            final String path = key.substring(space + 1);
            final EventType type = catalogue.eventType(typeId);
            final String reason = originReason(JsonValues.text(origins.get(key)), path);
            if (type != null && reason != null && placesAt(type, path)) {
                out.computeIfAbsent(typeId, x -> new LinkedHashMap<>()).put(path, reason);
            }
        }
        return out;
    }

    /// @param origin Where a placement applied for the agent came from, as kept (`look`, `review`, `look and
    ///               review`, `look <path>, review <path>`, `review: fixed value`), or null.
    /// @param path   The path it placed at.
    /// @return What its row says of it; null for an origin not known.
    static String originReason(final String origin, final String path) {
        if (origin == null) {
            return null;
        }
        if ("look".equals(origin)) {
            return BY_LOOK;
        }
        if ("review".equals(origin) || origin.startsWith("review:")) {
            return BY_REVIEW;
        }
        if ("look and review".equals(origin)) {
            return BY_BOTH;
        }
        final int review = origin.indexOf(", review ");
        if (origin.startsWith("look ") && review > 0) {
            // Each placed the field at a path of its own: the one at this path is that side's.
            if (origin.substring("look ".length(), review).equals(path)) {
                return BY_LOOK;
            }
            if (origin.substring(review + ", review ".length()).equals(path)) {
                return BY_REVIEW;
            }
        }
        return null;
    }

    // Whether the event type still places a field at the path (applied, it may have been moved or taken out since).
    private static boolean placesAt(final EventType type, final String path) {
        return type.allPlacements().stream().map(Placement::path).anyMatch(path::equals);
    }

    // The zone the user chose for times with none, in the EventTime rows read in it.
    private static List<MappingReasons.Chosen> zoneChosen(final Map<String, Object> record) {
        final Map<String, Object> chosen = JsonValues.mapOrEmpty(record.get(BuildRecords.TIME_ZONE));
        final String zone = JsonValues.text(chosen.get("zone"));
        if (NullSafe.isBlankString(zone)) {
            return List.of();
        }
        final boolean perRecord = zone.startsWith("field:") || zone.startsWith("meta:");
        final Predicate<FieldMapping> readIn = entry -> entry.strippedPath().startsWith(EVENT_TIME) && (perRecord
                ? entry.zoneSource() != null
                : zone.equals(entry.timezone()));
        return List.of(new MappingReasons.Chosen(null, readIn, perRecord
                ? "The user chose to read the zone of times with none from each record"
                : "The user chose " + zone + " for times with no zone"));
    }

    // Where records with no time, or times with no date, take it from, as the user chose.
    private static List<MappingReasons.Chosen> timesChosen(final Map<String, Object> record) {
        final Map<String, Object> choices = JsonValues.mapOrEmpty(record.get(BuildRecords.DRAFT_CHOICES));
        final List<MappingReasons.Chosen> out = new ArrayList<>();
        final String time = JsonValues.text(choices.get(TimeSources.TIME_SOURCE_ARG));
        final String meta = time == null
                ? null
                : TimeSources.STREAM_TIMES.get(time);
        if (meta != null) {
            out.add(new MappingReasons.Chosen(TIME_CREATED, entry -> meta.equals(metaOf(entry)),
                    "The user chose the time the stream " + ("ReceivedTime".equals(meta)
                            ? "was received"
                            : "was created") + " for records with no time"));
        }
        final String date = JsonValues.text(choices.get(TimeSources.DATE_SOURCE_ARG));
        if (NullSafe.isNonBlankString(date) && !"none".equals(date)) {
            out.add(new MappingReasons.Chosen(TIME_CREATED, FieldMapping::rollover,
                    "The user chose where the date of times with none comes from"));
        }
        return out;
    }

    // The EventSource values the user chose: each element's answer where the row still reads what it says, an
    // optional value they added, a System/Name for each source type.
    private static List<MappingReasons.Chosen> eventSourceChosen(final Map<String, Object> record) {
        final Map<String, Object> choices = JsonValues.mapOrEmpty(record.get(BuildRecords.DRAFT_CHOICES));
        final Map<String, Object> decided = JsonValues.mapOrEmpty(choices.get(EventSourceAnswers.OPTIONAL_DECIDED));
        final List<MappingReasons.Chosen> out = new ArrayList<>();
        decided.forEach((element, said) -> {
            if (EventSourceAnswers.ACCEPTED.equals(JsonValues.text(said))) {
                out.add(new MappingReasons.Chosen(EVENT_SOURCE + element, entry -> metaOf(entry) != null,
                        OPTIONAL_ADDED + " from the stream's header"));
                out.add(new MappingReasons.Chosen(EVENT_SOURCE + element, entry -> metaOf(entry) == null,
                        OPTIONAL_ADDED));
            }
        });
        EventSourceForm.kept(JsonValues.mapOrEmpty(choices.get(EventSourceForm.KEPT_KEY))).forEach((element,
                                                                                                    answer) -> {
            if (!decided.containsKey(element)) {
                out.add(new MappingReasons.Chosen(EVENT_SOURCE + element, entry -> reads(answer, entry),
                        elementReason(element)));
            }
        });
        final String systemName = JsonValues.text(JsonValues.mapOrEmpty(record.get(BuildRecords.SYSTEM))
                .get("system_name"));
        if (systemName != null && systemName.strip().startsWith("{")) {
            out.add(new MappingReasons.Chosen(EVENT_SOURCE + EventSourceForm.SYSTEM_NAME,
                    entry -> entry.value() == null, NAMES_EACH));
        }
        return out;
    }

    // Whether an entry reads what the answer says: its field, else its header, else its fixed value.
    private static boolean reads(final EventSourceForm.Answer answer, final FieldMapping entry) {
        if (answer.field() != null) {
            return answer.field().equals(entry.field())
                   || NullSafe.list(entry.anyOf()).contains(answer.field());
        }
        if (answer.header() != null) {
            return answer.header().equals(metaOf(entry));
        }
        return answer.value() != null && answer.value().equals(entry.value());
    }

    // The stream header an entry reads: as given, or as the mapping reads it once parsed (`stroom:meta('X')`); null
    // for none.
    private static String metaOf(final FieldMapping entry) {
        if (entry.meta() != null) {
            return entry.meta();
        }
        final Matcher matcher = META_READ.matcher(NullSafe.string(entry.xpath()));
        return matcher.matches()
                ? matcher.group(1)
                : null;
    }

    // What the row of an EventSource element the user answered says.
    private static String elementReason(final String element) {
        return switch (element) {
            case EventSourceForm.SYSTEM_NAME -> "The user chose the system name";
            case "System/Environment" -> "The user chose the environment";
            case EventSourceForm.GENERATOR -> "The user chose the Generator";
            default -> "The user chose this value";
        };
    }

    // The user's answer to splitting the domain off users' Ids, as kept with the XSLT: each field's Ids (and the
    // Domains beside them) split, or kept whole.
    private static List<MappingReasons.Chosen> domainsChosen(final String description) {
        final Map<String, Object> chosen = KeptMapping.readBlock(description, TranslationBuilds.DOMAIN_CHOSEN)
                .orElse(Map.of());
        final List<MappingReasons.Chosen> out = new ArrayList<>();
        chosen.forEach((key, answer) -> {
            final int arrow = key.indexOf(" -> ");
            if (arrow < 0) {
                return;
            }
            final String field = key.substring(0, arrow);
            final List<String> paths = List.of(key.substring(arrow + " -> ".length()).split(", ", -1));
            if (DomainSplits.SPLIT.equals(JsonValues.text(answer))) {
                final List<String> domains = paths.stream()
                        .filter(path -> path.endsWith("Id"))
                        .map(DomainSplits::domainPath)
                        .toList();
                out.add(new MappingReasons.Chosen(null, entry ->
                        ("strip_domain".equals(entry.transform()) && paths.contains(entry.strippedPath()))
                        || ("domain".equals(entry.transform()) && domains.contains(entry.strippedPath())),
                        SPLIT_DOMAIN));
            } else if (DomainSplits.KEEP.equals(JsonValues.text(answer))) {
                out.add(new MappingReasons.Chosen(null, entry -> paths.contains(entry.strippedPath())
                                                                 && Objects.equals(field, entry.field())
                                                                 && entry.transform() == null,
                        KEEP_DOMAIN));
            }
        });
        return out;
    }
}

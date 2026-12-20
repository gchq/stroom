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

package stroom.mcp.impl.e2e;

import stroom.util.shared.NullSafe;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/// The checks of the draft's EventSource forms as a chat showed them to the user (a case's
/// `expected.event_source_forms`, [EvalScore#scoreSkill]): read from the forms' messages and schemas alone, so they
/// hold for any source. Each method gives the problems it finds, none where the forms pass.
///
/// A form is an EventSource form where its heading starts `EventSource ` (e.g. `EventSource System`, [#heading]); its
/// questions are its schema's choice fields (those with `oneOf` options), each titled with the element it asks, whole
/// or its last part (e.g. `System/Name`, `Environment`, `Device`), or in the form of each source type's System/Name
/// (`EventSource System/Name for each source type`) with the source type; each option's title its label.
final class EvalEventSourceForms {

    /// How an EventSource form's heading starts.
    static final String PREFIX = "EventSource ";
    // The option taking a typed value, and the one leaving a question of a set out.
    private static final String OTHER = "Another value";
    private static final String LEAVE_OUT = "Leave this out";
    // The key on a typed field naming its choice field and the options that show it.
    private static final String TYPED_FOR = "x-stroom-typed-for";
    // How the form of each source type's System/Name starts.
    private static final String PER_TYPE_FORM = PREFIX + "System/Name for each source type";
    // An option holding its fallback already, e.g. "Header 'Environment', else 'Production' (proposed)".
    private static final Pattern FALLBACK = Pattern.compile(", else '");
    // How a Device set question's option names the element it fills, e.g. "Device/HostName: Header 'Hostname'".
    private static final Pattern ELEMENT_OPTION = Pattern.compile("^(Device/[A-Za-z/]+): (.+)$");
    // What a label ends with to say whose it is, not where it comes from.
    private static final Pattern WHOSE = Pattern.compile("\\s*\\((?:proposed|suggested|as given)\\)$");
    // The words of a Generator that is the build's own work, not the software that wrote the records.
    private static final Pattern OWN_WORK = Pattern.compile("(?i)\\b(?:translation|pipeline)s?\\b");
    // The System form's option naming each source type's system in a form of its own.
    private static final String EACH_SOURCE_TYPE = "A name for each source type";
    // Each source type's name given as one value, e.g. "ExchangeOnline=Exchange Online, MicrosoftTeams=Teams".
    private static final Pattern NAMES_LIST = Pattern.compile(
            "^[^=,\\s]+\\s*=\\s*[^=,]+(?:,\\s*[^=,\\s]+\\s*=\\s*[^=,]+)+$");
    private static final String GENERATOR = "Generator";
    private static final String DRAFT = "draft_translation_mapping";
    // The draft's argument of the agent's own System/Name.
    private static final String SYSTEM_NAME_ARG = "system_name";
    // The form of the values the schema doesn't require: its questions ask no required element.
    private static final String OPTIONAL_FORM = PREFIX + "optional values";
    // The elements a draft asked the agent to suggest values for, as its result gives them.
    private static final Pattern WANTED = Pattern.compile("\"event_source_proposals_wanted\"\\s*:\\s*\\[([^\\]]*)]");
    private static final Pattern QUOTED = Pattern.compile("\"([^\"]*)\"");
    // A required EventSource element the draft's schema check finds unmapped, e.g.
    // "[view_mail_items, ...] Event/EventSource/Device is required by the schema; map it".
    private static final Pattern REQUIRED_UNMAPPED = Pattern.compile(
            "\\bEventSource/([A-Za-z/]+) is required by the schema(?! beside)");
    private static final Set<String> ANSWERED = Set.of("ACCEPTED", "DECLINED");
    // A header an agent's suggestion reads, and one an option's label offers.
    private static final Pattern META_SOURCE = Pattern.compile("meta:([^\"',}\\]|]+)");
    private static final Pattern HEADER_OPTION = Pattern.compile("(?i)header '([^']+)'");
    // Where a heading ends in a message of a form with no title: at its place (` (1 of 4)`) or its colon.
    private static final Pattern HEADING_END = Pattern.compile(" \\(\\d+ of \\d+\\)|:");

    private EvalEventSourceForms() {
        // Static only.
    }

    /// An EventSource form shown again as it was once the user had answered it (accepted or declined): the same
    /// message and the same questions with the same options. A form put aside for the chat (superseded) and shown
    /// again, or asked again with the reason its answer was refused (another message), is no repeat.
    ///
    /// @param forms The chat's forms, in order.
    /// @return Each repeat's message, cut.
    static List<String> shownTwice(final List<EvalTimelineScore.Form> forms) {
        final Set<String> answered = new LinkedHashSet<>();
        final List<String> out = new ArrayList<>();
        for (final EvalTimelineScore.Form form : eventSourceForms(forms)) {
            final String key = form.message() + "\n" + questions(form);
            if (answered.contains(key)) {
                out.add(cut(form.message()));
            }
            if (ANSWERED.contains(String.valueOf(form.status()))) {
                answered.add(key);
            }
        }
        return out;
    }

    /// The values an element's question doesn't offer: each value must be in the label of an option of a question
    /// asking the element (titled with it, whole or its last part), in some EventSource form, or in a row of a table
    /// the chat showed naming the element (its first cell, e.g. `| System/Environment | Header 'Environment' |
    /// Production (4 parts), PreProduction (1 part) |`: since 2026-12-17 an option's label names a header's first
    /// value only, the others shown in the chat above the form), as a word of its own (so `Production` isn't found in
    /// `PreProduction`).
    ///
    /// @param forms  The chat's forms.
    /// @param shown  The tables the chat showed.
    /// @param values Each element's values, e.g. `System/Environment` to `[Production, PreProduction]`.
    /// @return Each value missing, with its element; or the element, where no form asked it.
    static List<String> missingValues(final List<EvalTimelineScore.Form> forms,
                                      final List<String> shown,
                                      final Map<String, List<String>> values) {
        final List<String> out = new ArrayList<>();
        values.forEach((element, wanted) -> {
            final List<String> labels = new ArrayList<>();
            for (final EvalTimelineScore.Form form : eventSourceForms(forms)) {
                questions(form).forEach((title, options) -> {
                    if (element.equals(title) || element.endsWith("/" + title)) {
                        labels.addAll(options);
                    }
                });
            }
            if (labels.isEmpty()) {
                out.add(element + " (no question)");
                return;
            }
            shown.forEach(table -> table.lines()
                    .filter(line -> line.startsWith("| " + element + " |"))
                    .forEach(labels::add));
            for (final String value : wanted) {
                final Pattern word = Pattern.compile("(?<![\\p{L}\\p{N}])" + Pattern.quote(value)
                                                     + "(?![\\p{L}\\p{N}])");
                if (labels.stream().noneMatch(label -> word.matcher(label).find())) {
                    out.add(element + ": " + value);
                }
            }
        });
        return out;
    }

    /// The source types whose own System/Name question (in the form of each source type's System/Name) offers
    /// nothing but another value (typed): the user has only a blank box to fill.
    ///
    /// @param forms The chat's forms.
    /// @return Each such question's title (its source type).
    static List<String> typesWithoutOption(final List<EvalTimelineScore.Form> forms) {
        final Set<String> out = new LinkedHashSet<>();
        for (final EvalTimelineScore.Form form : eventSourceForms(forms)) {
            if (!PER_TYPE_FORM.equals(heading(form))) {
                continue;
            }
            questions(form).forEach((title, options) -> {
                if (options.stream().allMatch(OTHER::equals)) {
                    out.add(title);
                }
            });
        }
        return List.copyOf(out);
    }

    /// The options that hold their fallback already (`..., else '...'`) yet show the typed box: the user is asked
    /// to type what the option gives.
    ///
    /// @param forms The chat's forms.
    /// @return Each such option's label.
    static List<String> fallbacksTyped(final List<EvalTimelineScore.Form> forms) {
        final Set<String> out = new LinkedHashSet<>();
        for (final EvalTimelineScore.Form form : eventSourceForms(forms)) {
            for (final Object field : properties(form).values()) {
                if (field instanceof final Map<?, ?> definition
                    && definition.get(TYPED_FOR) instanceof final Map<?, ?> typedFor
                    && typedFor.get("options") instanceof final List<?> revealing) {
                    revealing.stream()
                            .map(String::valueOf)
                            .filter(option -> FALLBACK.matcher(option).find())
                            .forEach(out::add);
                }
            }
        }
        return List.copyOf(out);
    }

    /// The Device form's options that fill the same element from the same source as another of its options: a
    /// question of an element (`Device/HostName`) and the Device set's question offering it again
    /// (`Device/HostName: Header 'Hostname'`), or one question offering it twice. What an option says of whose it is
    /// (proposed, suggested) is no difference.
    ///
    /// @param forms The chat's forms.
    /// @return Each repeat, as its element and source.
    static List<String> deviceDuplicates(final List<EvalTimelineScore.Form> forms) {
        final Set<String> out = new LinkedHashSet<>();
        for (final EvalTimelineScore.Form form : eventSourceForms(forms)) {
            if (!(PREFIX + "Device").equals(heading(form))) {
                continue;
            }
            final Set<String> filled = new LinkedHashSet<>();
            questions(form).forEach((title, options) -> {
                for (final String option : options) {
                    if (OTHER.equals(option) || LEAVE_OUT.equals(option)) {
                        continue;
                    }
                    final Matcher named = ELEMENT_OPTION.matcher(option);
                    final String fills = named.matches()
                            ? named.group(1) + " from " + whose(named.group(2))
                            : title + " from " + whose(option);
                    if (!filled.add(fills)) {
                        out.add(fills);
                    }
                }
            });
        }
        return List.copyOf(out);
    }

    /// The Generators offered or suggested that are the build's own work (its translation or pipeline), not the
    /// software that wrote or forwarded the records: the Generator question's options, and the agent's suggestions
    /// and choices for it in its draft calls.
    ///
    /// @param forms The chat's forms.
    /// @param calls The chat's calls.
    /// @return Each such Generator.
    static List<String> ownWorkGenerators(final List<EvalTimelineScore.Form> forms,
                                          final List<EvalScore.SkillCall> calls) {
        final Set<String> offered = new LinkedHashSet<>();
        for (final EvalTimelineScore.Form form : eventSourceForms(forms)) {
            questions(form).forEach((title, options) -> {
                if (GENERATOR.equals(title)) {
                    offered.addAll(options);
                }
            });
        }
        for (final EvalScore.SkillCall call : calls) {
            if (!"draft_translation_mapping".equals(call.tool())) {
                continue;
            }
            if (call.arguments().get("event_source_proposals") instanceof final Map<?, ?> proposals
                && proposals.get(GENERATOR) instanceof final List<?> suggested) {
                suggested.forEach(item -> offered.add(item instanceof final Map<?, ?> proposal
                        ? String.valueOf(proposal.get("source"))
                        : String.valueOf(item)));
            }
            if (call.arguments().get("event_source_choices") instanceof final Map<?, ?> choices
                && choices.get(GENERATOR) != null) {
                offered.add(String.valueOf(choices.get(GENERATOR)));
            }
        }
        return offered.stream()
                .filter(generator -> OWN_WORK.matcher(generator).find())
                .toList();
    }

    /// The options offering JSON (an object or array, `{...}` or `[...]`) or each source type's names as a list
    /// (`type=name, ...`) as one value (seen in Haiku eval 156, 2026-12-16: the System form's System/Name offered
    /// `'{"ExchangeOnline": "Exchange Online", "MicrosoftTeams": "Microsoft Teams"}' (suggested)`, and the user chose
    /// it, so the JSON text would be every event's System/Name). The value is read from the label without the
    /// element a Device option names, what it says of whose it is and its quotes.
    ///
    /// @param forms The chat's forms.
    /// @return Each such option's label.
    static List<String> valuesAsJsonOrList(final List<EvalTimelineScore.Form> forms) {
        final Set<String> out = new LinkedHashSet<>();
        for (final EvalTimelineScore.Form form : eventSourceForms(forms)) {
            questions(form).values().forEach(options -> options.stream()
                    .filter(option -> isJsonOrList(valueOf(option)))
                    .forEach(out::add));
        }
        return List.copyOf(out);
    }

    /// @param forms The chat's forms.
    /// @return Whether the System form's System/Name question was answered with a name for each source type.
    static boolean namesEachChosen(final List<EvalTimelineScore.Form> forms) {
        for (final EvalTimelineScore.Form form : eventSourceForms(forms)) {
            if (!(PREFIX + "System").equals(heading(form)) || form.content() == null) {
                continue;
            }
            for (final Map.Entry<?, ?> field : properties(form).entrySet()) {
                if (field.getValue() instanceof final Map<?, ?> definition
                    && ("System/Name".equals(definition.get("title")) || "Name".equals(definition.get("title")))
                    && EACH_SOURCE_TYPE.equals(form.content().get(String.valueOf(field.getKey())))) {
                    return true;
                }
            }
        }
        return false;
    }

    /// @param forms The chat's forms.
    /// @return Whether the form of each source type's System/Name was shown.
    static boolean perTypeFormShown(final List<EvalTimelineScore.Form> forms) {
        return eventSourceForms(forms).stream().anyMatch(form -> PER_TYPE_FORM.equals(heading(form)));
    }

    /// The required EventSource elements the agent was asked to suggest values for (an accepted draft's
    /// `event_source_proposals_wanted`) that no EventSource form asked (seen in Haiku eval 156, 2026-12-16: Device
    /// was wanted, then a header matched to Device/Location/Site left it unasked). An element is asked by a question
    /// titled with it, whole or its last part (`Environment`), or with one of its direct children (a Device set's
    /// `Device/HostName`); the optional values' form asks none.
    ///
    /// @param forms The chat's forms.
    /// @param calls The chat's calls.
    /// @return Each such element, in the order first wanted.
    static List<String> wantedUnasked(final List<EvalTimelineScore.Form> forms,
                                      final List<EvalScore.SkillCall> calls) {
        final Set<String> wanted = new LinkedHashSet<>();
        for (final EvalScore.SkillCall call : calls) {
            if (!DRAFT.equals(call.tool()) || call.error() || call.text() == null) {
                continue;
            }
            final Matcher list = WANTED.matcher(call.text());
            while (list.find()) {
                final Matcher item = QUOTED.matcher(list.group(1));
                while (item.find()) {
                    // A list cut short ends with "(N more in the saved file ...)": no element.
                    if (!item.group(1).startsWith("(")) {
                        wanted.add(item.group(1));
                    }
                }
            }
        }
        final Set<String> titles = new LinkedHashSet<>();
        for (final EvalTimelineScore.Form form : eventSourceForms(forms)) {
            if (!OPTIONAL_FORM.equals(heading(form))) {
                titles.addAll(questions(form).keySet());
            }
        }
        return wanted.stream()
                .filter(element -> titles.stream().noneMatch(title -> asks(title, element)))
                .toList();
    }

    /// The stream meta headers given that the agent never reached (decided by the user 2026-12-17; seen in chat 236:
    /// a large draft's outline cut its meta_headers to 3 of 7, so 4 were never matched nor asked): a header is
    /// reached where an accepted draft call names it in `event_source_headers` (matched to an element, or to "" for
    /// none), suggests it in `event_source_proposals` (`meta:<Header>`), or an EventSource form offers it in an
    /// option's label (`Header '<Header>' ...`). Any case.
    ///
    /// @param forms   The chat's forms.
    /// @param calls   The chat's calls.
    /// @param headers The headers the case's stream parts carry.
    /// @return Each header not reached, in the order given.
    static List<String> headersUnreached(final List<EvalTimelineScore.Form> forms,
                                         final List<EvalScore.SkillCall> calls,
                                         final List<String> headers) {
        final Set<String> reached = new LinkedHashSet<>();
        for (final EvalScore.SkillCall call : calls) {
            if (!DRAFT.equals(call.tool()) || call.error()) {
                continue;
            }
            if (call.arguments().get("event_source_headers") instanceof final Map<?, ?> matched) {
                matched.keySet().forEach(header -> reached.add(String.valueOf(header).strip()
                        .toLowerCase(Locale.ROOT)));
            }
            final Matcher meta = META_SOURCE.matcher(String.valueOf(call.arguments().get("event_source_proposals")));
            while (meta.find()) {
                reached.add(meta.group(1).strip().toLowerCase(Locale.ROOT));
            }
        }
        for (final EvalTimelineScore.Form form : eventSourceForms(forms)) {
            questions(form).values().forEach(options -> options.forEach(label -> {
                final Matcher header = HEADER_OPTION.matcher(label);
                while (header.find()) {
                    reached.add(header.group(1).toLowerCase(Locale.ROOT));
                }
            }));
        }
        return headers.stream()
                .filter(header -> !reached.contains(header.strip().toLowerCase(Locale.ROOT)))
                .toList();
    }

    /// The required EventSource elements the draft's schema check still finds unmapped after the EventSource forms:
    /// read from the last accepted draft call given `event_source_headers` or `event_source_proposals` (the call
    /// whose forms ask the user), its result's `schema_check.problems` (`Event/EventSource/<X> is required by the
    /// schema`).
    ///
    /// @param calls The chat's calls.
    /// @return Each such element, e.g. `Device`; none where no such call was made.
    static List<String> requiredUnmapped(final List<EvalScore.SkillCall> calls) {
        final EvalScore.SkillCall last = calls.stream()
                .filter(call -> DRAFT.equals(call.tool()) && !call.error() && call.text() != null)
                .filter(call -> call.arguments().get("event_source_headers") != null
                                || call.arguments().get("event_source_proposals") != null)
                .reduce((first, second) -> second)
                .orElse(null);
        if (last == null) {
            return List.of();
        }
        final Set<String> out = new LinkedHashSet<>();
        final Matcher unmapped = REQUIRED_UNMAPPED.matcher(last.text());
        while (unmapped.find()) {
            out.add(unmapped.group(1));
        }
        return List.copyOf(out);
    }

    /// The agent's own System/Name values (an accepted draft call's `system_name`: a name, or each source type's in
    /// an object) that no EventSource form pre-selected: they settle nothing where forms can be shown, so each is the
    /// default of a question asking System/Name, the System form's or that of each source type's name, for the user
    /// to confirm or change. A value the user gave in an accepted EventSource form
    /// (the agent giving back the user's own answer) needs no form. Any case, as a word of its own.
    ///
    /// @param forms The chat's forms.
    /// @param calls The chat's calls.
    /// @return Each such value.
    static List<String> agentNamesNotPreselected(final List<EvalTimelineScore.Form> forms,
                                                 final List<EvalScore.SkillCall> calls) {
        final Set<String> given = new LinkedHashSet<>();
        for (final EvalScore.SkillCall call : calls) {
            if (!DRAFT.equals(call.tool()) || call.error()) {
                continue;
            }
            final Object name = call.arguments().get(SYSTEM_NAME_ARG);
            if (name instanceof final Map<?, ?> each) {
                each.values().forEach(value -> given.add(String.valueOf(value).strip()));
            } else if (name instanceof final String text && !text.isBlank()) {
                given.add(text.strip());
            }
        }
        final List<String> defaults = new ArrayList<>();
        final List<String> answered = new ArrayList<>();
        for (final EvalTimelineScore.Form form : eventSourceForms(forms)) {
            defaults.addAll(nameDefaults(form));
            if ("ACCEPTED".equals(form.status()) && form.content() != null) {
                form.content().values().forEach(value -> answered.add(String.valueOf(value)));
            }
        }
        return given.stream()
                .filter(value -> noneHolds(defaults, value) && noneHolds(answered, value))
                .toList();
    }

    /// What is wrong of the System/Name forms after the user declined one (a declined form is shown once more when the
    /// agent gives a value it didn't hold, pre-selected): none declined; a value
    /// (each the user named in the chat) not pre-selected in a System/Name form after the decline; or a form asking
    /// System/Name answered more than once after it (the System form, or that of each source type's name).
    ///
    /// @param forms  The chat's forms.
    /// @param values The values the user named in the chat after declining.
    /// @return Each problem; none where the forms pass.
    static List<String> declinedThenPreselected(final List<EvalTimelineScore.Form> forms, final List<String> values) {
        final List<EvalTimelineScore.Form> asking = eventSourceForms(forms).stream()
                .filter(form -> !nameQuestions(form).isEmpty())
                .toList();
        int declined = -1;
        for (int i = 0; i < asking.size(); i++) {
            if ("DECLINED".equals(asking.get(i).status())) {
                declined = i;
                break;
            }
        }
        if (declined < 0) {
            return List.of("no form asking System/Name was declined");
        }
        final List<EvalTimelineScore.Form> after = asking.subList(declined + 1, asking.size());
        final List<String> defaults = new ArrayList<>();
        after.forEach(form -> defaults.addAll(nameDefaults(form)));
        final List<String> out = new ArrayList<>();
        values.stream()
                .filter(value -> noneHolds(defaults, value))
                .forEach(value -> out.add("'" + value + "' not pre-selected after the decline"));
        final Map<String, Integer> answers = new LinkedHashMap<>();
        after.stream()
                .filter(form -> ANSWERED.contains(String.valueOf(form.status())))
                .forEach(form -> answers.merge(heading(form), 1, Integer::sum));
        answers.forEach((heading, count) -> {
            if (count > 1) {
                out.add(heading + " answered " + count + " times after the decline");
            }
        });
        return out;
    }

    // Whether a question so titled asks the element: titled with it, whole or its last part, or with one of its
    // direct children (a deeper one, Device/Location/Site, is no Device value).
    private static boolean asks(final String title, final String element) {
        return title.equals(element)
               || element.endsWith("/" + title)
               || title.startsWith(element + "/") && title.indexOf('/', element.length() + 1) < 0;
    }

    // The keys of a form's questions asking System/Name: the System form's (titled System/Name or Name), or each of
    // the form of each source type's name.
    private static List<String> nameQuestions(final EvalTimelineScore.Form form) {
        final List<String> out = new ArrayList<>();
        final boolean perType = PER_TYPE_FORM.equals(heading(form));
        final boolean system = (PREFIX + "System").equals(heading(form));
        properties(form).forEach((key, field) -> {
            if (field instanceof final Map<?, ?> definition && definition.get("oneOf") instanceof List<?>
                && (perType || system && ("System/Name".equals(definition.get("title"))
                                          || "Name".equals(definition.get("title"))))) {
                out.add(String.valueOf(key));
            }
        });
        return out;
    }

    // The defaults (pre-selected options) of a form's questions asking System/Name: each one's label and its
    // description (a name for each source type pre-selected says each one's name there, e.g. "ExchangeOnline →
    // 'Exchange Online', MicrosoftTeams → 'Microsoft Teams'").
    private static List<String> nameDefaults(final EvalTimelineScore.Form form) {
        final List<String> out = new ArrayList<>();
        for (final String key : nameQuestions(form)) {
            if (properties(form).get(key) instanceof final Map<?, ?> definition && definition.get("default") != null) {
                final String chosen = String.valueOf(definition.get("default"));
                out.add(chosen);
                ((List<?>) definition.get("oneOf")).stream()
                        .filter(option -> option instanceof final Map<?, ?> choice
                                          && chosen.equals(String.valueOf(choice.get("const")))
                                          && choice.get("description") != null)
                        .forEach(option -> out.add(String.valueOf(((Map<?, ?>) option).get("description"))));
            }
        }
        return out;
    }

    // Whether no text holds the value as a word of its own, any case.
    private static boolean noneHolds(final List<String> texts, final String value) {
        final Pattern word = Pattern.compile("(?<![\\p{L}\\p{N}])" + Pattern.quote(value) + "(?![\\p{L}\\p{N}])",
                Pattern.CASE_INSENSITIVE | Pattern.UNICODE_CASE);
        return texts.stream().noneMatch(text -> word.matcher(text).find());
    }

    // An option's value: its label without the element a Device option names, whose it is, and its quotes.
    private static String valueOf(final String label) {
        final Matcher named = ELEMENT_OPTION.matcher(label);
        String value = WHOSE.matcher((named.matches()
                ? named.group(2)
                : label).strip()).replaceFirst("").strip();
        if (value.length() >= 2 && value.startsWith("'") && value.endsWith("'")) {
            value = value.substring(1, value.length() - 1).strip();
        }
        return value;
    }

    // JSON text (an object or array) or a list of type=name pairs.
    private static boolean isJsonOrList(final String value) {
        return (value.startsWith("{") && value.endsWith("}"))
               || (value.startsWith("[") && value.endsWith("]"))
               || NAMES_LIST.matcher(value).matches();
    }

    // The EventSource forms among the chat's, in order.
    private static List<EvalTimelineScore.Form> eventSourceForms(final List<EvalTimelineScore.Form> forms) {
        return forms.stream()
                .filter(form -> heading(form).startsWith(PREFIX))
                .toList();
    }

    // A form's questions: each choice field's title (else its key) and its options' labels, in order.
    private static Map<String, List<String>> questions(final EvalTimelineScore.Form form) {
        final Map<String, List<String>> out = new LinkedHashMap<>();
        properties(form).forEach((key, field) -> {
            if (field instanceof final Map<?, ?> definition && definition.get("oneOf") instanceof final List<?> oneOf) {
                final List<String> options = oneOf.stream()
                        .map(option -> option instanceof final Map<?, ?> choice
                                ? String.valueOf(choice.get("title") != null
                                        ? choice.get("title")
                                        : choice.get("const"))
                                : String.valueOf(option))
                        .toList();
                out.put(String.valueOf(definition.get("title") != null
                        ? definition.get("title")
                        : key), options);
            }
        });
        return out;
    }

    // A form's schema's fields, by key.
    private static Map<?, ?> properties(final EvalTimelineScore.Form form) {
        return form.schema() != null && form.schema().get("properties") instanceof final Map<?, ?> properties
                ? properties
                : Map.of();
    }

    // Where an option's value comes from, without what it says of whose it is.
    private static String whose(final String label) {
        return WHOSE.matcher(label.strip()).replaceFirst("").toLowerCase(Locale.ROOT);
    }

    private static String cut(final String text) {
        final String line = text.lines().findFirst().orElse("");
        return line.length() <= 80
                ? line
                : line.substring(0, 80) + "...";
    }

    /// @param form A form.
    /// @return Its heading: its schema's title (e.g. `EventSource System`; since 2026-12-17 the EventSource forms'
    /// messages don't repeat it), else, for a chat from before forms had titles, its message up to where it says the
    /// form's place or goes on (e.g. `EventSource System` of `EventSource System (1 of 4): ...`); empty for none.
    static String heading(final EvalTimelineScore.Form form) {
        if (form.schema() != null && form.schema().get("title") instanceof final String title && !title.isBlank()) {
            return title;
        }
        final String message = NullSafe.string(form.message());
        final Matcher place = HEADING_END.matcher(message);
        return place.find()
                ? message.substring(0, place.start())
                : message;
    }
}

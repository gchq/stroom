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

package stroom.ai.impl.tools;

import stroom.ai.impl.tools.ToolSchema.AnyOfSchema;
import stroom.ai.impl.tools.ToolSchema.ArraySchema;
import stroom.ai.impl.tools.ToolSchema.EnumSchema;
import stroom.ai.impl.tools.ToolSchema.ObjectSchema;
import stroom.util.json.JsonUtil;
import stroom.util.logging.LambdaLogger;
import stroom.util.logging.LambdaLoggerFactory;
import stroom.util.logging.LogUtil;
import stroom.util.shared.NullSafe;

import jakarta.inject.Singleton;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.Duration;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Map.Entry;
import java.util.Objects;
import java.util.Set;
import java.util.TreeMap;
import java.util.TreeSet;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.BiFunction;
import java.util.function.LongSupplier;
import java.util.regex.Pattern;
import java.util.stream.Collectors;

/// What every call of one of Stroom's tools goes through, in the chat and over MCP alike: the arguments are read
/// leniently, and calls that keep failing are stopped.
///
/// Lenient arguments. An argument named as the tool names one but for case, underscores or hyphens (streamId, STREAM_ID
/// for stream_id) is read as that one, and the result says so; failing that, a singular named for a list argument or a
/// plural for a singular one (stream_id for stream_ids), the singular's value read as a list of one and a list of one
/// as its item (step_sample given stream_id would otherwise be refused for no stream_ids). Only an argument the tool
/// doesn't take is read so, only as the one argument it plainly is (named alike to two, it is left), and only when that
/// one wasn't given too. Only the top-level arguments are read so, not keys inside an object argument. Other unknown
/// arguments are dropped, not fatal: a small model that invents a flag ("save_text_converter": "true") would otherwise
/// be stuck, so the tool is called without it and the result says which were ignored. But an unknown argument named
/// like a filter or scope ([#NARROWING_WORDS]) refuses the call instead: run without it, the call would cover more than
/// asked, and its result would read as an answer to what was asked (search_events given {index, streamId} would search
/// the whole index). A choice given with stray punctuation or in another case (",XML_FRAGMENT", "xml_fragment") is read
/// as the choice it plainly is, and the result says so: otherwise an agent may send ",XML_FRAGMENT" again and again,
/// refused each time. Text mangled by a Windows code page round trip ('â€”' for '—') is put back in every string
/// argument, and the result says so (see [MojibakeRepair]): otherwise an agent in VS Code may stall a terminal trying
/// to fix a doc body itself.
///
/// Repeated failures. An agent may call build_translation_xslt over a hundred times with near-identical mappings, each
/// a minute and more, adding backslashes to a regex that failed for another reason. Per session, a tool's failures in a
/// row are counted: from the fifth (and every fifth after) the reply says to step back, with what to do instead for
/// that tool, when a problem has come back in the run; when each was a new one, the agent is getting on, so only from
/// the tenth. So five build_translation_xslt failures in a row, each a different problem fixed in turn (when not a
/// list, a bare Purpose, mapping and changes together, one TypeId for two kinds, no name to save under), are not told
/// to start again from a clean mapping. The same call (tool and arguments) failing three times is answered from that
/// failure after, without running it again, for a tool whose answer to the same arguments can't change. A success
/// resets both.
///
/// Repeated reads. An agent may make the same read_file calls on three /outputs files about 14 times in 70 seconds, and
/// about 15 jq calls on the same file. A read of the workspace or of a data source's fields gives the same answer until
/// something is written, so from the third identical successful call (tool and arguments, as failures are compared) in
/// one agent run (or, outside one, the session), with nothing written in between, the result says so. The call still
/// runs and returns its result: reading again after the context is compacted is legitimate. Any call that writes to the
/// workspace, or of a tool that may change something, starts the count again, as does a gap of more than
/// [#SAME_READ_WINDOW] since the same call was last made: over a long MCP session or chat run, the same read asked for
/// each of several questions is reasonable, and what it reads (e.g. an index's fields) may have been changed outside
/// the tools meanwhile.
@Singleton
public class ToolCallGuard {

    private static final LambdaLogger LOGGER = LambdaLoggerFactory.getLogger(ToolCallGuard.class);

    /// Identical failing calls run; after that, answered from the last failure.
    static final int SAME_CALL_LIMIT = 3;
    /// Failed calls of one tool in a row before the reply says to step back (and every fifth after).
    static final int STREAK = 5;
    /// How long a session's failures are remembered.
    static final Duration TTL = Duration.ofMinutes(30);
    /// The most characters of a failure kept to repeat.
    static final int MAX_MESSAGE = 300;
    /// Identical successful reads, with nothing written in between, from which the result says so.
    static final int SAME_READ_LIMIT = 3;
    /// The longest gap between identical reads for them to be counted together.
    static final Duration SAME_READ_WINDOW = Duration.ofMinutes(5);
    /// Outside an agent run (over MCP), how long before a query of another data source still counts for the joins
    /// hint ([QueriedSources]).
    static final Duration JOIN_HINT_WINDOW = Duration.ofMinutes(10);

    // Answered from the last failure only where the same arguments give the same answer: the mapping and drafting
    // tools. Another tool's call may succeed once the user has changed something in Stroom.
    private static final Set<String> SAME_ANSWER = Set.of(ToolName.BUILD_TRANSLATION_XSLT.id(),
            ToolName.DRAFT_TRANSLATION_MAPPING.id(), ToolName.BUILD_DATA_SPLITTER.id(), ToolName.PROFILE_SAMPLE.id(),
            ToolName.CHECK_XSLT.id(), ToolName.CHECK_EVENTS.id(), ToolName.SAVE_TEXT_CONVERTER.id());
    // Reads whose answer to the same arguments can't change until something is written: the workspace's file
    // tools, and a data source's fields. (A tool's read-only marker isn't enough: it says the tool changes nothing in
    // Stroom, and a query's answer changes as data arrives.)
    private static final Set<String> SAME_UNTIL_WRITTEN = Set.of(ToolName.READ_FILE.id(), ToolName.JQ.id(),
            ToolName.GREP.id(), ToolName.LS.id(), ToolName.WC.id(), ToolName.XPATH.id(),
            ToolName.DESCRIBE_DATA_SOURCE.id());
    // Failures that may pass on their own, and are retried as they are: never counted. A cluster short of memory or
    // overloaded right now (HTTP 429, e.g. Elasticsearch's transient circuit breaker or a rejected execution) is one;
    // a query that needs more memory than allowed is not, and is counted, so it is changed rather than repeated.
    private static final Pattern TRANSIENT = Pattern.compile(
            "call again|timed? ?out|temporar|unavailable|could not connect|connection|\\b50[234]\\b|try again"
            + "|overloaded|short of memory|too many requests|\\b(?:HTTP|status):? ?429\\b",
            Pattern.CASE_INSENSITIVE);
    // The user's answer, not a failure: a form declined, unanswered or superseded (otherwise, told "no indexing for
    // now" as the backend form showed, get_field_conventions would be answered "The same arguments as a call that
    // already failed (2 times): change them. Step back...").
    private static final Pattern USERS_ANSWER = Pattern.compile(
            "^(The user made no choice|The user did not agree|The user chose not to answer|The user answered)");
    private static final Map<String, String> ADVICE = Map.of(
            ToolName.BUILD_TRANSLATION_XSLT.id(),
            "Start again from a clean mapping instead of patching this one: draft_translation_mapping with the "
            + "sample streams gives one. Change one thing at a time and read each problem in full: an extraction "
            + "regex that doesn't match says where it stops matching and what the text has there. A regex is "
            + "written once, as XPath reads it: only your call's JSON doubles its backslashes, nothing else escapes "
            + "it again. If the data is not what you expected, show the user a record and ask.",
            ToolName.CREATE_PIPELINE.id(),
            "find_pipeline_templates for the sample's parser (profile_sample names it), then create_pipeline from "
            + "that template; for XML fragments, replace_parser='XMLFragmentParser' with the wrapper converter from "
            + "profile_sample. If no template fits, ask the user which to use.",
            ToolName.STEP_SAMPLE.id(),
            "Read the groups' messages in full and fix their cause in the mapping (build_translation_xslt "
            + "uuid=...), not the same thing again. If a cause is not yours to fix (the data, a template element), "
            + "ask the user.");
    private static final String DEFAULT_ADVICE = "Step back: read the last error in full and change the approach, "
                                                 + "not the same arguments again. If it is unclear what is wrong, "
                                                 + "show the user what you have and ask.";
    // Stray characters round a choice that is plainly meant.
    private static final String STRAY = " \t\r\n,;:.'\"`()[]{}<>";
    // An unknown argument with any of these words in its name (split at underscores, hyphens and a lower case letter or
    // digit followed by a capital; a word's plural ending 's' dropped) would have narrowed the call: what to read
    // (stream, id, uuid, feed, index, pipeline, event, user, part, record), when (time, date, from, to, since, until,
    // start, end, range) or which (filter, query, where). Dropping one widens the call, so it is refused. Kept to whole
    // words, so an invented flag (verbose, explain, dry_run, format, save_text_converter, include_raw) is still only
    // dropped; a name run together in lower case (streamid) is not split, and is only dropped. A false refusal costs
    // one call, and says to leave the argument out if it narrows nothing; a false drop answers a question not asked.
    private static final Set<String> NARROWING_WORDS = Set.of("stream", "id", "uuid", "feed", "index", "pipeline",
            "event", "user", "part", "record", "time", "date", "from", "to", "since", "until", "start", "end", "range",
            "filter", "query", "where");
    private static final Pattern WORD_BREAK = Pattern.compile("[^A-Za-z0-9]+|(?<=[a-z0-9])(?=[A-Z])");
    // What an argument named alike is read as when it can't be: a list of several for a singular argument.
    private static final Object NOT_READ = new Object();

    private final Map<String, SessionFailures> sessions = new ConcurrentHashMap<>();
    private final LongSupplier clock;

    /// A guard on the system clock.
    public ToolCallGuard() {
        this(System::currentTimeMillis);
    }

    /// @param clock The time now, in milliseconds.
    ToolCallGuard(final LongSupplier clock) {
        this.clock = clock;
    }

    /// Makes a call through the guard. A result past [LargeResultLog#LOGGED_PAST_CHARS] characters is logged
    /// ([LargeResultLog]).
    ///
    /// @param tool    The tool.
    /// @param call    The call, as the model made it.
    /// @param context The call's context; its session is whose failures are counted.
    /// @param runner  Runs the tool with the call as read.
    /// @return What the tool returned, with notes on how its arguments were read and on repeated failures; or the
    /// last failure of the same call, without running it again; or, without running it, a refusal for an unknown
    /// argument that would have narrowed it.
    public ToolResult run(final StroomTool tool,
                          final ToolCall call,
                          final ToolCallContext context,
                          final BiFunction<ToolCall, ToolCallContext, ToolResult> runner) {
        final String name = call.name();
        final Read read = read(tool, call);
        final String digest = digest(read.call().arguments());
        final SessionFailures failures = failures(context);
        final String advice = ADVICE.getOrDefault(name, DEFAULT_ADVICE);
        synchronized (failures) {
            final SameCall same = failures.calls.get(new CallKey(name, digest));
            if (same != null && same.failures >= SAME_CALL_LIMIT && SAME_ANSWER.contains(name)) {
                same.failures++;
                return withNotes(ToolResult.error("Not run again: this exact call has already failed "
                                                  + (same.failures - 1) + " times, last with: " + same.message
                                                  + ". Running it again changes nothing. " + advice),
                        read.notes());
            }
        }
        final ToolResult result = read.refusal() != null
                ? ToolResult.error(read.refusal())
                : Objects.requireNonNullElseGet(runOnce(name, read.call(), context, runner),
                        () -> ToolResult.text(""));
        final String failure = failure(result);
        final int sameReads = sameReads(failures, tool, read.call(), context, new CallKey(name, digest),
                failure == null);
        final ToolResult noted;
        if (failure == null) {
            synchronized (failures) {
                failures.streaks.remove(name);
                failures.problems.remove(name);
                failures.calls.remove(new CallKey(name, digest));
            }
            final ToolResult repeated = sameReads >= SAME_READ_LIMIT
                    ? withRepeatNote(result, sameReadNote(sameReads, context))
                    : result;
            noted = withJoinHint(repeated, joinHint(failures, read.call(), context, result));
        } else {
            final String note = failed(failures, name, digest, failure, advice);
            noted = note == null
                    ? result
                    : withRepeatNote(result, note);
        }
        final ToolResult out = withNotes(noted, read.notes());
        LargeResultLog.logIfLarge(name, context.caller(), out);
        return out;
    }

    // Counts an identical successful read in the run, the count starting again in a new run, after any write, and
    // after a gap of more than SAME_READ_WINDOW since the same call. How many times it has now been made with nothing
    // written in between, or 0 for a call not counted.
    private int sameReads(final SessionFailures failures,
                          final StroomTool tool,
                          final ToolCall call,
                          final ToolCallContext context,
                          final CallKey key,
                          final boolean succeeded) {
        final ToolRunContext run = context.runContext().orElse(null);
        final boolean wrote = !tool.isReadOnly(call) || context.workspace()
                .map(workspace -> !workspace.written().isEmpty())
                .orElse(false);
        synchronized (failures) {
            if (failures.readsRun != run) {
                failures.readsRun = run;
                failures.reads.clear();
            }
            if (wrote) {
                failures.reads.clear();
                return 0;
            }
            if (!succeeded || !SAME_UNTIL_WRITTEN.contains(call.name())) {
                return 0;
            }
            final long now = clock.getAsLong();
            final SameRead same = failures.reads.computeIfAbsent(key, ignored -> new SameRead());
            if (same.times > 0 && now - same.lastMs > SAME_READ_WINDOW.toMillis()) {
                same.times = 0;
            }
            same.times++;
            same.lastMs = now;
            return same.times;
        }
    }

    // The joins hint for a successful query of a data source other than ones queried a little before, or null.
    private String joinHint(final SessionFailures failures,
                            final ToolCall call,
                            final ToolCallContext context,
                            final ToolResult result) {
        final String source = QueriedSources.named(QueriedSources.source(call.name(), arguments(call.arguments())),
                jsonObject(result.text()));
        if (source == null) {
            return null;
        }
        final List<String> others;
        synchronized (failures) {
            others = failures.sources.queried(context.runContext().orElse(null), source, clock.getAsLong(),
                    JOIN_HINT_WINDOW);
        }
        if (others.isEmpty()) {
            return null;
        }
        final String joinLine = QueriedSources.joinLines(others.getFirst(), source);
        return "Joining these rows with those of an earlier query (" + String.join(", ", others) + ")? "
               + (joinLine == null
                ? ""
                : "run_stroomql can join them in one query: " + joinLine + " ")
               + "See "
               + (context.session().isChat()
                ? "get_instructions guide=joins."
                : "stroom://guide/joins.");
    }

    // The joins hint: inside the result when it is one JSON object (as join_hint), else after its text.
    private static ToolResult withJoinHint(final ToolResult result, final String hint) {
        if (hint == null) {
            return result;
        }
        final Map<String, Object> body = jsonObject(result.text());
        if (body != null) {
            body.put("join_hint", hint);
            return withText(result, JsonUtil.writeValueAsString(body, false));
        }
        return withText(result, result.text() + "\n\n" + hint);
    }

    // What a read made again, with nothing written since, says.
    private static String sameReadNote(final int times, final ToolCallContext context) {
        final String scope = context.runContext().isPresent()
                ? "turn"
                : "session";
        return "You have made this same call " + times + " times in this " + scope + " with the same result; nothing "
               + "has been written since. Use what it returned, or try something different.";
    }

    // A call run, a stack overflow inside it (a regular expression recursing over a long value, say) answered as the
    // call's error rather than ending the chat's run. A mail gateway's 168 recipients can overflow the splitter's
    // regex, and the whole run would otherwise fail.
    private static ToolResult runOnce(final String name,
                                      final ToolCall call,
                                      final ToolCallContext context,
                                      final BiFunction<ToolCall, ToolCallContext, ToolResult> runner) {
        try {
            return runner.apply(call, context);
        } catch (final NeedsShowing showing) {
            // A form's detail shown first: the call's result, not a failure.
            return ToolResult.text(JsonUtil.writeValueAsString(showing.result(), false));
        } catch (final StackOverflowError e) {
            LOGGER.warn(() -> LogUtil.message("Tool '{}' overflowed the stack", name), e);
            return ToolResult.error("Error: " + name + " ran out of stack, most likely in a regular expression over "
                                    + "a very long value (one that repeats an alternation, such as (a|b)*, recurses "
                                    + "once a character). If you wrote the expression, take each run whole instead, "
                                    + "e.g. [^\"\\\\]*+(?:\\\\.[^\"\\\\]*+)*+ for a quoted value; otherwise "
                                    + "report it as a fault.");
        }
    }

    /// Reads a call's arguments leniently.
    ///
    /// @param tool The tool called.
    /// @param call The call, as the model made it.
    /// @return The call with its arguments read leniently, and what was changed; or the call as made, with a refusal,
    /// when an unknown argument would have narrowed it.
    static Read read(final StroomTool tool, final ToolCall call) {
        final Map<String, Object> arguments = arguments(call.arguments());
        if (arguments == null) {
            return new Read(call, List.of(), null);
        }
        final Map<String, ToolSchema> properties = NullSafe.getOrElse(tool.definition().parameters(),
                ObjectSchema::properties, Map.of());
        final List<String> unfolded = unfolded(arguments, properties);
        final List<String> renamed = renamed(arguments, properties);
        final List<String> readAs = new ArrayList<>();
        properties.forEach((key, property) -> {
            if (property instanceof final EnumSchema choice) {
                final String fixed = plainChoice(arguments.get(key), choice.values());
                if (fixed != null) {
                    readAs.add(key + " '" + arguments.get(key) + "' as '" + fixed + "'");
                    arguments.put(key, fixed);
                }
            }
        });
        final List<String> unknown = properties.isEmpty()
                ? List.of()
                : arguments.keySet().stream()
                        .filter(key -> !properties.containsKey(key))
                        .sorted()
                        .toList();
        final List<String> narrowing = unknown.stream()
                .filter(key -> narrows(key) && !givenAlike(key, arguments, properties))
                .toList();
        final List<String> ignored = unknown.stream()
                .filter(key -> !narrowing.contains(key))
                .toList();
        ignored.forEach(arguments::remove);
        int mended = 0;
        for (final Entry<String, Object> entry : arguments.entrySet()) {
            final Mended value = repaired(entry.getValue());
            entry.setValue(value.value());
            mended += value.count();
        }
        final Set<String> takes = new TreeSet<>(properties.keySet());
        final List<String> notes = new ArrayList<>();
        if (!unfolded.isEmpty()) {
            notes.add("Read the text of " + String.join(", ", unfolded) + " as the arguments it held: give each "
                      + "argument on its own, its list or object as JSON, not inside another's text.");
        }
        if (!renamed.isEmpty()) {
            notes.add("Read " + String.join(", ", renamed) + ": give " + (renamed.size() == 1
                    ? "it"
                    : "each") + " as named.");
        }
        if (!ignored.isEmpty()) {
            notes.add("Ignored unknown argument(s) " + ignored + ": this tool takes " + takes + ".");
        }
        if (!readAs.isEmpty()) {
            notes.add("Read " + String.join(", ", readAs) + ": give the choice exactly as listed.");
        }
        if (mended > 0) {
            notes.add(MojibakeRepair.note(mended));
        }
        if (!narrowing.isEmpty()) {
            // The call as made, so it is compared with others as made.
            return new Read(call, List.copyOf(notes), "Not run: unknown argument(s) " + narrowing + " look like they "
                                                       + "narrow the call, and running without them would cover more "
                                                       + "than asked. This tool takes " + takes + ": narrow the call "
                                                       + "with those, or leave the unknown ones out if they narrow "
                                                       + "nothing.");
        }
        return notes.isEmpty()
                ? new Read(call, List.of(), null)
                : new Read(new ToolCall(call.id(), call.name(), JsonUtil.writeValueAsString(arguments, false)),
                        List.copyOf(notes), null);
    }

    /// Reads each unknown argument named alike to one argument of the tool as that one ([#alike(String, Set)]),
    /// when that one wasn't given too. A singular read as a list argument is a list of it; a list read as a singular
    /// one is its one item, and a list of more is left unread. Top level only.
    ///
    /// @param arguments  The call's arguments; changed in place.
    /// @param properties The tool's arguments, by name.
    /// @return How each was read ("streamId as stream_id"), in name order; empty for none.
    static List<String> renamed(final Map<String, Object> arguments, final Map<String, ToolSchema> properties) {
        final List<String> renamed = new ArrayList<>();
        final List<String> unknown = arguments.keySet().stream()
                .filter(key -> !properties.isEmpty() && !properties.containsKey(key))
                .sorted()
                .toList();
        for (final String name : unknown) {
            final List<String> alike = alike(name, properties.keySet());
            if (alike.size() != 1 || arguments.containsKey(alike.getFirst())) {
                continue;
            }
            final String known = alike.getFirst();
            final boolean exact = normal(known).equals(normal(name));
            final Object value = exact
                    ? arguments.get(name)
                    : shaped(arguments.get(name), properties.get(known));
            if (value != NOT_READ) {
                arguments.remove(name);
                arguments.put(known, value);
                renamed.add(name + " as " + known);
            }
        }
        return renamed;
    }

    /// @param name  An argument's name the tool doesn't take.
    /// @param known The names of the arguments it does take.
    /// @return The arguments named as it is once case, underscores and hyphens are left out; or, if none, those
    /// named as its plural or its singular (an 's' added or dropped). Read as one only when there is just one.
    static List<String> alike(final String name, final Set<String> known) {
        final String normal = normal(name);
        final List<String> exact = known.stream()
                .filter(key -> normal(key).equals(normal))
                .sorted()
                .toList();
        if (!exact.isEmpty()) {
            return exact;
        }
        return known.stream()
                .filter(key -> normal(key).equals(normal + "s") || normal.equals(normal(key) + "s"))
                .sorted()
                .toList();
    }

    // An argument's name with its case, underscores, hyphens and white space left out.
    private static String normal(final String name) {
        return name.toLowerCase(Locale.ROOT).replaceAll("[_\\-\\s]", "");
    }

    // A value read as a singular or plural argument: a list of it for a list, its item for a singular given a list
    // of one, as it is otherwise; NOT_READ for a list of other than one for a singular.
    private static Object shaped(final Object value, final ToolSchema property) {
        if (property instanceof ArraySchema) {
            return value == null || value instanceof List<?>
                    ? value
                    : List.of(value);
        }
        if (value instanceof final List<?> list && !acceptsList(property)) {
            return list.size() == 1
                    ? list.getFirst()
                    : NOT_READ;
        }
        return value;
    }

    // True for a list argument, or one that may be a list.
    private static boolean acceptsList(final ToolSchema property) {
        return property instanceof ArraySchema
               || (property instanceof final AnyOfSchema anyOf && anyOf.anyOf().stream()
                .anyMatch(ToolCallGuard::acceptsList));
    }

    /// @param name An argument's name.
    /// @return True if a word of it names a filter or scope ([#NARROWING_WORDS]), so that the call without it would
    /// cover more than asked.
    static boolean narrows(final String name) {
        return WORD_BREAK.splitAsStream(name)
                .map(word -> word.toLowerCase(Locale.ROOT))
                .map(word -> word.length() > 2 && word.endsWith("s")
                        ? word.substring(0, word.length() - 1)
                        : word)
                .anyMatch(NARROWING_WORDS::contains);
    }

    // True if an unknown argument is named alike to one that was given, which narrows the call already.
    private static boolean givenAlike(final String name,
                                      final Map<String, Object> arguments,
                                      final Map<String, ToolSchema> properties) {
        return alike(name, properties.keySet()).stream().anyMatch(arguments::containsKey);
    }

    // True for a list or object argument, or one that may be either.
    private static boolean structured(final ToolSchema property) {
        return property instanceof ArraySchema
               || property instanceof ObjectSchema
               || (property instanceof final AnyOfSchema anyOf && anyOf.anyOf().stream()
                .anyMatch(ToolCallGuard::structured));
    }

    /// Unfolds arguments a model wrote inside another's text. A small model may give the table tool's eval as the text
    /// `[{"as": "t", ...}], "limit": 5, "path": "/outputs/topics.md"}`, the rest of the call after the list, so the
    /// tool would be refused for no path, again and again. Only a list or object argument is unfolded, and
    /// only when its text, read as `{"<name>": <text>`, is a JSON object: its value is then the argument, and the
    /// other arguments it held are added, unless given already. Plain JSON text is left to the tool.
    ///
    /// @param arguments  The call's arguments; changed in place.
    /// @param properties The tool's arguments, by name.
    /// @return The names of the arguments unfolded, in order; empty for none.
    static List<String> unfolded(final Map<String, Object> arguments, final Map<String, ToolSchema> properties) {
        final List<String> unfolded = new ArrayList<>();
        for (final String name : List.copyOf(arguments.keySet())) {
            final ToolSchema property = properties.get(name);
            if (!structured(property) || !(arguments.get(name) instanceof final String text)) {
                continue;
            }
            final String stripped = text.strip();
            if (!(stripped.startsWith("[") || stripped.startsWith("{")) || !stripped.endsWith("}")) {
                continue;
            }
            final Map<String, Object> held = arguments("{" + JsonUtil.writeValueAsString(name, false) + ": "
                                                       + stripped);
            if (held == null || !held.containsKey(name)) {
                continue;
            }
            arguments.put(name, held.get(name));
            held.forEach((other, value) -> {
                if (!other.equals(name)) {
                    arguments.putIfAbsent(other, value);
                }
            });
            unfolded.add(name);
        }
        return unfolded;
    }

    /// @param value   A value given for a choice.
    /// @param choices The choices.
    /// @return The choice the value plainly means, when it isn't one as given: stray punctuation round it, or
    /// another case. Null if it is one as given, or plainly none.
    static String plainChoice(final Object value, final List<String> choices) {
        if (!(value instanceof final String text) || NullSafe.isEmptyCollection(choices) || choices.contains(text)) {
            return null;
        }
        final String bare = ToolText.strip(text, STRAY);
        return choices.stream()
                .filter(bare::equals)
                .findFirst()
                .orElseGet(() -> choices.stream()
                        .filter(choice -> choice.toLowerCase(Locale.ROOT).equals(bare.toLowerCase(Locale.ROOT)))
                        .findFirst()
                        .orElse(null));
    }

    // Counts a failure; the note to add to it, if it is a repeat or one of a run.
    private String failed(final SessionFailures failures,
                          final String name,
                          final String digest,
                          final String message,
                          final String advice) {
        if (TRANSIENT.matcher(message).find() || USERS_ANSWER.matcher(message).find()) {
            return null;
        }
        synchronized (failures) {
            final SameCall same = failures.calls.computeIfAbsent(new CallKey(name, digest),
                    key -> new SameCall());
            same.failures++;
            same.message = message;
            final int streak = failures.streaks.merge(name, 1, Integer::sum);
            final Set<String> met = failures.problems.computeIfAbsent(name, key -> new HashSet<>());
            met.add(problem(message));
            // Each a new problem: getting on, so told later.
            final boolean eachNew = met.size() == streak;
            final int every = eachNew
                    ? 2 * STREAK
                    : STREAK;
            if (streak % every == 0) {
                return "That is " + streak + " failed " + name + " calls in a row" + (eachNew
                        ? ", each a new problem"
                        : "") + ". " + advice;
            }
            if (same.failures > 1) {
                return "The same arguments as a call that already failed (" + same.failures + " times): change "
                       + "them. " + advice;
            }
            return null;
        }
    }

    /// @param message What a failure said.
    /// @return It as failures are compared, to tell a problem come back from a new one: its numbers and quoted
    /// values left out (where a regex stops matching, a count of records).
    static String problem(final String message) {
        return NullSafe.string(message).replaceAll("\\d+", "#").replaceAll("'[^']*'", "''");
    }

    /// @param result What a tool returned.
    /// @return What a failure says: an error result's first line, or a result with ok false, or a mapping the tool
    /// couldn't read. Null if the call didn't fail.
    static String failure(final ToolResult result) {
        if (result.isError()) {
            final String text = result.text().strip();
            final String firstLine = text.isEmpty()
                    ? "error"
                    : text.lines().findFirst().orElse(text);
            return shorten(firstLine);
        }
        final Map<String, Object> body = jsonObject(result.text());
        if (body != null && (Boolean.FALSE.equals(body.get("ok")) || "needs_mapping".equals(body.get("status")))) {
            final String problems = body.get("problems") instanceof final List<?> list
                    ? list.stream().limit(2).map(String::valueOf).collect(Collectors.joining("; "))
                    : "";
            return shorten(problems.isEmpty()
                    ? "not ok"
                    : problems);
        }
        return null;
    }

    // A failed call's note: inside the result when it is one JSON object (as repeated), else after its text.
    private static ToolResult withRepeatNote(final ToolResult result, final String note) {
        final Map<String, Object> body = result.isError()
                ? null
                : jsonObject(result.text());
        if (body != null) {
            body.put("repeated", note);
            return withText(result, JsonUtil.writeValueAsString(body, false));
        }
        return withText(result, result.text() + "\n\n" + note);
    }

    // The notes on how the arguments were read: inside the result when it is one JSON object (as argument_notes,
    // first), else as text after it. A note after the JSON makes the reply unreadable as JSON to a client that joins
    // its texts (a survey result saved to a file, then refused by jq).
    private static ToolResult withNotes(final ToolResult result, final List<String> notes) {
        if (notes.isEmpty()) {
            return result;
        }
        final Map<String, Object> body = jsonObject(result.text());
        if (body != null) {
            final Map<String, Object> noted = new LinkedHashMap<>();
            noted.put("argument_notes", notes);
            noted.putAll(body);
            return withText(result, JsonUtil.writeValueAsString(noted, false));
        }
        return withText(result, result.text() + " " + String.join(" ", notes));
    }

    // The result with other text, and all else as it was.
    private static ToolResult withText(final ToolResult result, final String text) {
        final ToolResult base = result.isError()
                ? ToolResult.error(text)
                : ToolResult.text(text);
        ToolResult copy = base.withStructuredContent(result.structuredContent()).withResources(result.resources())
                .withChatOutline(result.chatOutline());
        for (final ToolUserAction action : result.userActions()) {
            copy = copy.withUserAction(action);
        }
        return copy;
    }

    private SessionFailures failures(final ToolCallContext context) {
        final long now = clock.getAsLong();
        sessions.values().removeIf(state -> now - state.usedMs > TTL.toMillis());
        final ToolSession session = context.session();
        final String key = session.kind() + ":" + NullSafe.nonBlankStringElse(session.id(), "none");
        final SessionFailures failures = sessions.computeIfAbsent(key, ignored -> new SessionFailures());
        failures.usedMs = now;
        return failures;
    }

    @SuppressWarnings("unchecked")
    private static Map<String, Object> arguments(final String json) {
        if (NullSafe.isBlankString(json)) {
            return null;
        }
        try {
            final Object parsed = JsonUtil.readValue(json, Object.class);
            return parsed instanceof final Map<?, ?> map
                    ? new LinkedHashMap<>((Map<String, Object>) map)
                    : null;
        } catch (final RuntimeException e) {
            // Not JSON: the tool says what is wrong with it.
            return null;
        }
    }

    @SuppressWarnings("unchecked")
    private static Map<String, Object> jsonObject(final String text) {
        final String stripped = NullSafe.string(text).strip();
        if (!stripped.startsWith("{")) {
            return null;
        }
        try {
            final Object parsed = JsonUtil.readValue(stripped, Object.class);
            return parsed instanceof final Map<?, ?> map
                    ? new LinkedHashMap<>((Map<String, Object>) map)
                    : null;
        } catch (final RuntimeException e) {
            return null;
        }
    }

    @SuppressWarnings("unchecked")
    private static Mended repaired(final Object value) {
        return switch (value) {
            case final String text -> {
                final MojibakeRepair.Repaired repaired = MojibakeRepair.repair(text);
                yield new Mended(repaired.text(), repaired.count());
            }
            case final List<?> list -> {
                final List<Object> out = new ArrayList<>();
                int count = 0;
                for (final Object item : list) {
                    final Mended mended = repaired(item);
                    out.add(mended.value());
                    count += mended.count();
                }
                yield new Mended(out, count);
            }
            case final Map<?, ?> map -> {
                final Map<String, Object> out = new LinkedHashMap<>();
                int count = 0;
                for (final Entry<String, Object> entry : ((Map<String, Object>) map).entrySet()) {
                    final Mended mended = repaired(entry.getValue());
                    out.put(entry.getKey(), mended.value());
                    count += mended.count();
                }
                yield new Mended(out, count);
            }
            case null, default -> new Mended(value, 0);
        };
    }

    private static String digest(final String arguments) {
        final Map<String, Object> parsed = arguments(arguments);
        // Keys sorted, so the same arguments in another order are the same call.
        final String canonical = parsed == null
                ? NullSafe.string(arguments)
                : JsonUtil.writeValueAsString(sorted(parsed), false);
        try {
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256")
                    .digest(canonical.getBytes(StandardCharsets.UTF_8)));
        } catch (final NoSuchAlgorithmException e) {
            throw new IllegalStateException(e);
        }
    }

    @SuppressWarnings("unchecked")
    private static Object sorted(final Object value) {
        if (value instanceof final Map<?, ?> map) {
            final Map<String, Object> out = new TreeMap<>();
            ((Map<String, Object>) map).forEach((key, item) -> out.put(key, sorted(item)));
            return out;
        }
        if (value instanceof final List<?> list) {
            return list.stream().map(ToolCallGuard::sorted).toList();
        }
        return value;
    }

    private static String shorten(final String text) {
        return text.length() > MAX_MESSAGE
                ? text.substring(0, MAX_MESSAGE)
                : text;
    }


    // --------------------------------------------------------------------------------


    /// A call as read: the arguments changed as needed, and notes saying how.
    ///
    /// @param call    The call to make.
    /// @param notes   What was changed, for the result; empty if nothing was.
    /// @param refusal Why the call is not to be made, or null to make it.
    record Read(ToolCall call, List<String> notes, String refusal) {

    }

    private record CallKey(String toolName, String digest) {

    }

    private record Mended(Object value, int count) {

    }

    // One call's failures in a row.
    private static final class SameCall {

        private int failures;
        private String message;
    }

    // A session's failures.
    private static final class SessionFailures {

        private final Map<CallKey, SameCall> calls = new LinkedHashMap<>();
        private final Map<String, Integer> streaks = new LinkedHashMap<>();
        // The problems a tool's run of failures has met, by tool, each as compared ([#problem(String)]).
        private final Map<String, Set<String>> problems = new LinkedHashMap<>();
        // Identical successful reads since the last write, in the run they were made in ([#readsRun]).
        private final Map<CallKey, SameRead> reads = new LinkedHashMap<>();
        private ToolRunContext readsRun;
        // The data sources queried, for the joins hint.
        private final QueriedSources sources = new QueriedSources();
        private volatile long usedMs;
    }

    // One read's identical calls with nothing written in between, and when it was last made.
    private static final class SameRead {

        private int times;
        private long lastMs;
    }
}

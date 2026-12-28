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

import stroom.ai.impl.tools.ToolSession;
import stroom.ai.impl.tools.indexing.FieldPlan;
import stroom.security.api.SecurityContext;
import stroom.util.logging.LambdaLogger;
import stroom.util.logging.LambdaLoggerFactory;
import stroom.util.logging.LogUtil;
import stroom.util.shared.NullSafe;
import stroom.util.shared.UserRef;

import jakarta.inject.Inject;
import jakarta.inject.Singleton;

import java.time.Duration;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.LongSupplier;

/// What the indexing tools remember for each user, in this node's memory: how the user chose in a form to name the
/// index's fields, the time field they picked for a discovery index, the component templates given, the index templates
/// shown for review, the plans drafted and the verification checks that passed. Each is a convenience: without it, the
/// user is asked again, or the agent gives the template or plan again.
@Singleton
class IndexingMemory {

    private static final LambdaLogger LOGGER = LambdaLoggerFactory.getLogger(IndexingMemory.class);

    /// How long a choice, a component template or a template shown is remembered.
    static final Duration CHOICE_TTL = Duration.ofHours(4);
    /// How long a passed verification check is remembered.
    static final Duration PASSED_TTL = Duration.ofHours(1);
    /// The most entries kept in each store: the oldest are forgotten first.
    static final int MAX_ENTRIES = 10_000;

    private final SecurityContext securityContext;
    private final LongSupplier clock;
    private final Map<String, Timed<Map<String, Object>>> naming = bounded();
    private final Map<String, Timed<String>> times = bounded();
    private final Map<String, Timed<Map<String, String>>> standIns = bounded();
    private final Map<String, Timed<Map<String, List<String>>>> standInFields = bounded();
    private final Map<String, Timed<Map<String, Object>>> components = bounded();
    private final Map<String, Timed<String>> shown = bounded();
    private final Map<String, Map<String, Object>> plans = bounded();
    private final Map<String, Map<String, Double>> planPopulations = bounded();
    private final Map<String, List<Long>> planStreams = bounded();
    private final Map<String, Map<String, Object>> planExamples = bounded();
    private final Map<String, Timed<Map<String, Map<String, Object>>>> passed = bounded();
    private final Map<String, Timed<Map<String, Object>>> carried = bounded();
    private final Map<String, ShownPlan> shownPlans = bounded();
    private final Map<String, String> confirmedPlans = bounded();

    /// @param securityContext Says who the user is.
    @Inject
    IndexingMemory(final SecurityContext securityContext) {
        this(securityContext, System::currentTimeMillis);
    }

    /// As the injected constructor, with the clock given, for tests.
    ///
    /// @param securityContext Says who the user is.
    /// @param clock           The time now, in milliseconds.
    IndexingMemory(final SecurityContext securityContext, final LongSupplier clock) {
        this.securityContext = securityContext;
        this.clock = clock;
    }

    /// Remembers how the user chose, in get_field_conventions' form, to name the index's fields: so
    /// draft_index_mapping doesn't ask them again. Otherwise, with ECS picked in the form and a draft made
    /// with convention=ecs but no without_example, the user is asked the same question again (and with it, would
    /// confirm it again).
    ///
    /// @param choice The choice: `convention` or `like_index`.
    void chooseNaming(final Map<String, Object> choice) {
        naming.put(user(), new Timed<>(new LinkedHashMap<>(choice), now()));
    }

    /// @return The user's own choice in the form, within [#CHOICE_TTL] (only a form's answer: one the agent relays
    /// isn't theirs); empty if none.
    Map<String, Object> namingChosen() {
        final Timed<Map<String, Object>> chosen = naming.get(user());
        return chosen != null && fresh(chosen, CHOICE_TTL)
                ? chosen.value()
                : Map.of();
    }

    /// Remembers the source field the user picked in the form as a discovery index's @timestamp.
    ///
    /// @param indexName The discovery index.
    /// @param field     The field.
    void chooseTime(final String indexName, final String field) {
        times.put(user() + "\n" + indexName, new Timed<>(field, now()));
    }

    /// Remembers what the user chose in the form to index a discovery index's stand-ins for none as, with what they
    /// chose before.
    ///
    /// @param indexName The discovery index.
    /// @param chosen    What each stand-in is indexed as, by value (see Discovery#STAND_IN_TREATMENTS).
    void chooseStandIns(final String indexName, final Map<String, String> chosen) {
        final Map<String, String> all = new LinkedHashMap<>(standInsChosen(indexName));
        all.putAll(chosen);
        standIns.put(user() + "\n" + indexName, new Timed<>(all, now()));
    }

    /// Remembers, for stand-ins the user chose how to index, the fields each was found in and asked about: its
    /// treatment applies to those only.
    ///
    /// @param indexName The index.
    /// @param scopes    The fields, by stand-in.
    void chooseStandInFields(final String indexName, final Map<String, List<String>> scopes) {
        final Map<String, List<String>> all = new LinkedHashMap<>(standInFieldsChosen(indexName));
        all.putAll(scopes);
        standInFields.put(user() + "\n" + indexName, new Timed<>(all, now()));
    }

    /// @param indexName The index.
    /// @return The fields each stand-in chosen applies to, by stand-in, within [#CHOICE_TTL].
    Map<String, List<String>> standInFieldsChosen(final String indexName) {
        final Timed<Map<String, List<String>>> chosen = standInFields.get(user() + "\n" + indexName);
        return chosen != null && fresh(chosen, CHOICE_TTL)
                ? chosen.value()
                : Map.of();
    }

    /// @param indexName A discovery index.
    /// @return What the user chose to index its stand-ins for none as, by value, within [#CHOICE_TTL].
    Map<String, String> standInsChosen(final String indexName) {
        final Timed<Map<String, String>> chosen = standIns.get(user() + "\n" + indexName);
        return chosen != null && fresh(chosen, CHOICE_TTL)
                ? chosen.value()
                : Map.of();
    }

    /// @param indexName A discovery index.
    /// @return The field the user picked as its @timestamp, within [#CHOICE_TTL].
    Optional<String> timeChosen(final String indexName) {
        final Timed<String> chosen = times.get(user() + "\n" + indexName);
        return chosen != null && fresh(chosen, CHOICE_TTL)
                ? Optional.of(chosen.value())
                : Optional.empty();
    }

    /// The component templates given now, by name, with those of names given earlier: kept so the agent needn't
    /// send them again. Re-sent call after call, the bodies come back corrupted (a GET response nested in
    /// another, an escaped string), and the user's template can never be agreed.
    ///
    /// @param parsed The component templates given now, by name.
    /// @param names  The names the template composes.
    /// @return Those of the names given before, with those given now.
    Map<String, Map<String, Object>> components(final Map<String, Map<String, Object>> parsed,
                                                final List<String> names) {
        final String user = user();
        final long now = now();
        parsed.forEach((name, body) -> components.put(user + "\n" + name, new Timed<>(body, now)));
        final Map<String, Map<String, Object>> out = new LinkedHashMap<>();
        for (final String name : names) {
            final Timed<Map<String, Object>> kept = components.get(user + "\n" + name);
            if (kept != null && fresh(kept, CHOICE_TTL)) {
                out.put(name, kept.value());
            }
        }
        out.putAll(parsed);
        return out;
    }

    /// Remembers the template a needs_review reply shows, by its review id, so the call after the review needn't
    /// send it again (retyped by the agent, the template and its components come back corrupted).
    ///
    /// @param devTools The template, as shown.
    void showTemplate(final String devTools) {
        shown.put(user() + "\n" + Consent.reviewId(devTools), new Timed<>(devTools, now()));
    }

    /// @param reviewed The review id given.
    /// @return The template this user was shown under that id, within [#CHOICE_TTL].
    Optional<String> shownTemplate(final Object reviewed) {
        if (reviewed == null) {
            return Optional.empty();
        }
        final Timed<String> found = shown.get(user() + "\n" + String.valueOf(reviewed).strip()
                .toLowerCase(Locale.ROOT));
        return found != null && fresh(found, CHOICE_TTL)
                ? Optional.of(found.value())
                : Optional.empty();
    }

    /// Keeps a plan drafted or amended, for changes= and the tools that take a plan. Otherwise, past the client's
    /// step cap, the agent loses its earlier extra_fields and spends calls recovering them, and pastes a 50-field
    /// plan inline time after time.
    ///
    /// @param plan The plan.
    void keepPlan(final FieldPlan plan) {
        final String key = user() + "\n" + plan.indexName();
        synchronized (plans) {
            // Last in the map: the plans are kept in the order last drafted or amended (save_xslt takes the latest).
            plans.remove(key);
            plans.put(key, plan.toJson());
        }
    }

    /// Remembers the plan's fields as the user was shown them, whole or as its changed rows, so a plan is shown whole
    /// once and an amendment only as what it changed, rather than the whole table again with every amendment.
    ///
    /// @param indexName The plan's index name.
    /// @param rows      Its rows as the user now knows them, by field name.
    /// @param whole     True when the whole table was shown now; false for its changed rows only.
    void showPlan(final String indexName, final Map<String, String> rows, final boolean whole) {
        final String key = user() + "\n" + indexName;
        final ShownPlan before = shownPlans.get(key);
        final long now = now();
        shownPlans.put(key, new ShownPlan(Map.copyOf(rows), now, whole || before == null
                ? now
                : before.wholeAtMs(), null));
    }

    /// @param indexName A plan's index name.
    /// @return The plan's rows as this user was last shown them (by field name), with when they were last shown
    /// and when the whole table was; empty when not shown within [#CHOICE_TTL].
    Optional<ShownPlan> shownPlan(final String indexName) {
        final ShownPlan shown = shownPlans.get(user() + "\n" + indexName);
        return shown != null && now() - shown.atMs() < CHOICE_TTL.toMillis()
                ? Optional.of(shown)
                : Optional.empty();
    }

    /// Notes the call that asked the plan's confirmation form, so the same call made again with the user's answer
    /// (however long they took) finds the plan still in view.
    ///
    /// @param indexName The plan's index name.
    /// @param callId    The call's id, or null (nothing noted).
    void planAskedBy(final String indexName, final String callId) {
        final String key = user() + "\n" + indexName;
        final ShownPlan shown = shownPlans.get(key);
        if (shown != null && callId != null) {
            shownPlans.put(key, new ShownPlan(shown.rows(), shown.atMs(), shown.wholeAtMs(), callId));
        }
    }

    /// Remembers that the user confirmed the plan for the index as it is (by its digest).
    ///
    /// @param indexName The plan's index name.
    /// @param digest    The digest of its fields as the user was shown them.
    void confirmPlan(final String indexName, final String digest) {
        confirmedPlans.put(user() + "\n" + indexName, digest);
    }

    /// @param indexName A plan's index name.
    /// @return The digest of the plan this user confirmed for the index, if any.
    Optional<String> planConfirmed(final String indexName) {
        return Optional.ofNullable(confirmedPlans.get(user() + "\n" + indexName));
    }

    /// @return The time now, in milliseconds, by this memory's clock.
    long nowMs() {
        return now();
    }

    /// Keeps how often the Events a plan was drafted from populate each path, so an amendment that gives no streams is
    /// checked against them without reading them again (otherwise a field added by changes= from a path no event has
    /// goes unchecked).
    ///
    /// @param indexName  The plan's index name.
    /// @param population The % of events each path (and each named Data entry) is populated in; null keeps
    ///                   nothing.
    void keepPlanPopulation(final String indexName, final Map<String, Double> population) {
        if (population != null) {
            planPopulations.put(user() + "\n" + indexName, Map.copyOf(population));
        }
    }

    /// @param indexName A plan's index name.
    /// @return How often the Events this user's plan for it was last checked against populate each path, or
    /// null.
    Map<String, Double> planPopulation(final String indexName) {
        return planPopulations.get(user() + "\n" + indexName);
    }

    /// Keeps which Events streams a plan was last checked against, so an amendment that gives none knows which
    /// translation wrote them (what it writes is never called absent from the sample).
    ///
    /// @param indexName The plan's index name.
    /// @param streamIds The Events streams; empty keeps nothing.
    void keepPlanStreams(final String indexName, final List<Long> streamIds) {
        if (streamIds != null && !streamIds.isEmpty()) {
            planStreams.put(user() + "\n" + indexName, List.copyOf(streamIds));
        }
    }

    /// Keeps the example index template (composed with its components) a plan was drafted from, so an amendment
    /// follows it too.
    ///
    /// @param indexName The plan's index name.
    /// @param example   The example's body; null forgets any kept (a plan drafted without one).
    void keepPlanExample(final String indexName, final Map<String, Object> example) {
        if (example == null) {
            planExamples.remove(user() + "\n" + indexName);
        } else {
            planExamples.put(user() + "\n" + indexName, example);
        }
    }

    /// @param indexName A plan's index name.
    /// @return The example index template this user's plan for it was drafted from, or null.
    Map<String, Object> planExample(final String indexName) {
        return planExamples.get(user() + "\n" + indexName);
    }

    /// @param indexName A plan's index name.
    /// @return The Events streams this user's plan for it was last checked against, or none.
    List<Long> planStreams(final String indexName) {
        return planStreams.getOrDefault(user() + "\n" + indexName, List.of());
    }

    /// Carries what this user's session knows of a plan to the plan's new index name: the Events it was drafted from
    /// and their population, the stand-ins and time field the user chose, and the rows the user was shown (so the
    /// plan under its new name isn't shown again). The confirmation isn't carried here: its digest names the index
    /// ([IndexPlans#carryOver]).
    ///
    /// @param from The index name the plan had.
    /// @param to   Its new index name.
    void carryPlan(final String from, final String to) {
        final String user = user();
        copy(planPopulations, user + "\n" + from, user + "\n" + to);
        copy(planStreams, user + "\n" + from, user + "\n" + to);
        copy(planExamples, user + "\n" + from, user + "\n" + to);
        copy(standIns, user + "\n" + from, user + "\n" + to);
        copy(standInFields, user + "\n" + from, user + "\n" + to);
        copy(times, user + "\n" + from, user + "\n" + to);
        copy(shownPlans, user + "\n" + from, user + "\n" + to);
    }

    private static <V> void copy(final Map<String, V> map, final String from, final String to) {
        final V value = map.get(from);
        if (value != null) {
            map.put(to, value);
        }
    }

    /// @return The plans this user drafted or amended, by index name, as kept (JSON).
    Map<String, Map<String, Object>> plans() {
        final String prefix = user() + "\n";
        final Map<String, Map<String, Object>> out = new LinkedHashMap<>();
        synchronized (plans) {
            plans.forEach((key, plan) -> {
                if (key.startsWith(prefix)) {
                    out.put(key.substring(prefix.length()), plan);
                }
            });
        }
        return out;
    }

    /// The plans this user drafted or amended, as save_xslt reads them (the plans are kept per user, so the session
    /// doesn't narrow them). A kept plan that no longer reads is left out.
    ///
    /// @param session The session asking.
    /// @return The plans, by index name.
    public Map<String, FieldPlan> drafted(final ToolSession session) {
        final Map<String, FieldPlan> drafted = new LinkedHashMap<>();
        plans().forEach((indexName, json) -> {
            try {
                drafted.put(indexName, FieldPlan.fromJson(json));
            } catch (final IllegalArgumentException e) {
                LOGGER.debug(() -> LogUtil.message(
                        "A kept plan for {} no longer reads: {}",
                        indexName,
                        e.getMessage()));
            }
        });
        return drafted;
    }

    /// The checks that passed earlier in a session, for these streams in this index as the indexing pipeline's
    /// current code wrote them: a store the run adds its own passes to. Kept by session, not by user: a pass in one
    /// chat is never taken for another's.
    ///
    /// @param key The session, the index, the streams, the documents expected, the pipeline and its code's digest.
    /// @return The checks that passed, by check key; changes to it are kept for [#PASSED_TTL].
    Map<String, Map<String, Object>> passedChecks(final String key) {
        final Timed<Map<String, Map<String, Object>>> found = passed.get(key);
        if (found != null && fresh(found, PASSED_TTL)) {
            return found.value();
        }
        final Map<String, Map<String, Object>> checks = new ConcurrentHashMap<>();
        passed.put(key, new Timed<>(checks, now()));
        return checks;
    }

    /// What a verification that ran out of time finished, for the next call of it to carry on from rather than do
    /// again: e.g. a documents check that passed, or the documents counted by stream and event type. Kept by session,
    /// as [#passedChecks] is, and only until a call of the verification finishes ([#forgetCarried]): a verification
    /// that finished counts the documents again when called again.
    ///
    /// @param key The session, the index, the streams, the documents expected, the pipeline and its code's digest.
    /// @return What it finished, by part; changes to it are kept for [#PASSED_TTL].
    Map<String, Object> carried(final String key) {
        final Timed<Map<String, Object>> found = carried.get(key);
        if (found != null && fresh(found, PASSED_TTL)) {
            return found.value();
        }
        final Map<String, Object> parts = new ConcurrentHashMap<>();
        carried.put(key, new Timed<>(parts, now()));
        return parts;
    }

    /// Forgets what a verification carried between calls, once a call of it has finished.
    ///
    /// @param key As [#carried].
    void forgetCarried(final String key) {
        carried.remove(key);
    }

    private String user() {
        try {
            return NullSafe.string(NullSafe.get(securityContext.getUserRef(), UserRef::getUuid));
        } catch (final RuntimeException e) {
            return "";
        }
    }

    private long now() {
        return clock.getAsLong();
    }

    private boolean fresh(final Timed<?> timed, final Duration ttl) {
        return now() - timed.atMs() < ttl.toMillis();
    }

    private static <V> Map<String, V> bounded() {
        return Collections.synchronizedMap(new LinkedHashMap<>(16, 0.75F, false) {
            @Override
            protected boolean removeEldestEntry(final Map.Entry<String, V> eldest) {
                return size() > MAX_ENTRIES;
            }
        });
    }


    // --------------------------------------------------------------------------------


    private record Timed<V>(V value, long atMs) {

    }

    /// A plan's fields as the user was shown them.
    ///
    /// @param rows      Its rows as the user knows them, by field name.
    /// @param atMs      When rows of it were last shown.
    /// @param wholeAtMs When the whole table was last shown.
    /// @param askedBy   The call that asked its confirmation form, or null.
    record ShownPlan(Map<String, String> rows, long atMs, long wholeAtMs, String askedBy) {

    }
}

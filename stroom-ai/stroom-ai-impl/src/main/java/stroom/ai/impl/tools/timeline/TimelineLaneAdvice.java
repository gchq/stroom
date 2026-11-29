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

package stroom.ai.impl.tools.timeline;

import stroom.ai.impl.tools.accounts.AccountLinking.Decision;
import stroom.ai.impl.tools.timeline.TimelineLanes.Candidate;
import stroom.ai.impl.tools.timeline.TimelineSpans.Span;
import stroom.util.shared.NullSafe;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/// What the detail view's lanes are recommended to be (decided by the user 2026-11-28). The default lanes (by host)
/// stay the default; where they collapse (one lane, or one lane holding at least [#COLLAPSED_SHARE] of the spans)
/// and the call names no lanes, the timeline's form asks how to lay them out, its recommendation first: by account
/// where the person has several accounts (linked ones, or the logon accounts of a source read by person id), else the
/// candidate with few values covering most events
/// ([TimelineLanes#candidates]). The result always names the recommendation, so an agent with no form has
/// something to offer.
final class TimelineLaneAdvice {

    /// The share of the spans one default lane holds for the default to count as collapsed.
    static final double COLLAPSED_SHARE = 0.9;
    /// The share of events a candidate covers at least to be recommended ("most events").
    static final double MOST_EVENTS = 0.5;
    /// The most candidates the form offers besides combined and keeping host.
    static final int OFFERED = TimelineLanes.CANDIDATES_SHOWN;
    /// The form's choice keeping the lanes by host.
    static final String KEEP_HOST = "keep host";
    /// None: nothing collapsed, nothing recommended.
    static final Advice NONE = new Advice(0, 0, "", 0, List.of(), List.of());

    private TimelineLaneAdvice() {
        // Static only.
    }

    /// Works out the advice for the default lanes.
    ///
    /// @param spans      The detail view's spans of the person's own activity, in their default (host) lanes.
    /// @param values     Each event's values of the lanes' parts.
    /// @param candidates The choices a recommendation is made from, in the order recommended.
    /// @param linked     The person's linked accounts' decisions.
    /// @param byAccount  True if a source read by person id gives each event its logon account (its account field),
    ///                   so the accounts the lanes by account draw are the person's own, as linked ones are.
    /// @return The advice.
    static Advice advise(final List<Span> spans,
                         final TimelineLanes.Values values,
                         final List<Candidate> candidates,
                         final List<Decision> linked,
                         final boolean byAccount) {
        final Map<String, Integer> byLane = new LinkedHashMap<>();
        NullSafe.list(spans).forEach(span -> byLane.merge(NullSafe.string(span.lane()), 1, Integer::sum));
        final Map.Entry<String, Integer> top = byLane.entrySet().stream()
                .max(Map.Entry.comparingByValue())
                .orElse(null);
        final List<Option> recommended = new ArrayList<>();
        final List<Option> others = new ArrayList<>();
        final List<String> accounts = accounts(values);
        if ((byAccount || !NullSafe.list(linked).isEmpty()) && accounts.size() > 1) {
            recommended.add(new Option(TimelineLanes.ACCOUNT, TimelineLanes.ACCOUNT + " (" + accounts.size()
                                                              + " accounts: " + String.join(", ", accounts) + ")"));
        }
        boolean fieldRecommended = false;
        for (final Candidate candidate : NullSafe.list(candidates)) {
            if (!candidate.fits()
                || TimelineLanes.HOST.equals(candidate.lanes())
                || TimelineLanes.ACCOUNT.equals(candidate.lanes())) {
                continue;
            }
            final Option option = new Option(candidate.lanes(), candidate.said());
            // Only the best is recommended (the candidates come the most events covered first); the rest are
            // offered after it.
            if (!fieldRecommended && candidate.coverage() >= MOST_EVENTS) {
                recommended.add(option);
                fieldRecommended = true;
            } else {
                others.add(option);
            }
        }
        return new Advice(NullSafe.list(spans).size(), byLane.size(), top == null
                ? ""
                : top.getKey(), top == null
                ? 0
                : top.getValue(), recommended, others.stream().limit(OFFERED).toList());
    }

    // The accounts the lanes by account would draw, the most events first.
    private static List<String> accounts(final TimelineLanes.Values values) {
        if (values == null) {
            return List.of();
        }
        final Map<String, Integer> counts = new LinkedHashMap<>();
        values.accounts().values().stream()
                .filter(account -> !NullSafe.isBlankString(account))
                .forEach(account -> counts.merge(account, 1, Integer::sum));
        return counts.entrySet().stream()
                .sorted(Map.Entry.<String, Integer>comparingByValue().reversed()
                        .thenComparing(Map.Entry.comparingByKey()))
                .map(Map.Entry::getKey)
                .toList();
    }


    // --------------------------------------------------------------------------------


    /// A choice of lanes offered.
    ///
    /// @param lanes The choice, as a call gives it (e.g. `application`).
    /// @param said  It as the form and the result say it, with its counts (e.g. `application (4 values, 98% of
    ///              events)`).
    record Option(String lanes, String said) {

    }


    // --------------------------------------------------------------------------------


    /// The advice for the default lanes.
    ///
    /// @param spans       The person's spans in the detail view.
    /// @param lanes       How many lanes the default (by host) draws for the person's own spans.
    /// @param topLane     The default lane holding the most spans.
    /// @param topSpans    Its spans.
    /// @param recommended What is recommended, the first first: account where the person has linked accounts, then
    ///                    the best candidate covering most events.
    /// @param others      The other candidates that fit one chart, offered after the recommendation.
    record Advice(int spans, int lanes, String topLane, int topSpans, List<Option> recommended, List<Option> others) {

        /// Copies the lists.
        Advice {
            recommended = List.copyOf(NullSafe.list(recommended));
            others = List.copyOf(NullSafe.list(others));
        }

        /// @return True if the default lanes are one, or one holds at least [#COLLAPSED_SHARE] of the spans.
        boolean collapsed() {
            return lanes > 0 && spans > 0 && (lanes == 1 || (double) topSpans / spans >= COLLAPSED_SHARE);
        }

        /// @return True if the form asks (where the call names no lanes and a form can be shown): the default
        /// collapses and there is something to recommend.
        boolean asks() {
            return collapsed() && !recommended.isEmpty();
        }

        /// @return Why the form asks, in plain words, e.g. `all 12 spans are on one host (ws-09), so the detail
        /// view would be one lane`.
        String why() {
            if (lanes == 1) {
                return "all " + spans + " span(s) are on one host (" + topLane + "), so the actions view would be "
                       + "one lane";
            }
            return Math.round(100.0 * topSpans / spans) + "% of the " + spans + " spans are on one host ("
                   + topLane + "), so the actions view would be nearly one lane";
        }

        /// @return The form's choices, in order: the recommendation (the default), the other candidates, combined,
        /// and keeping host.
        List<Option> choices() {
            final List<Option> choices = new ArrayList<>();
            for (int i = 0; i < recommended.size(); i++) {
                final Option option = recommended.get(i);
                choices.add(i == 0
                        ? new Option(option.lanes(), option.said() + " (recommended)")
                        : option);
            }
            choices.addAll(others);
            choices.add(new Option(TimelineLanes.COMBINED, TimelineLanes.COMBINED + " (one lane, each bar naming "
                                                           + "its host, source and account)"));
            choices.add(new Option(TimelineLanes.HOST, KEEP_HOST + " (" + lanes + " lane" + (lanes == 1
                    ? ""
                    : "s") + ")"));
            return List.copyOf(choices);
        }
    }
}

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

package stroom.ai.impl;

import stroom.util.shared.NullSafe;

import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/// A model call refused because the account's API usage limit is reached (a spend or usage limit, a quota), told
/// from the error's own message, whichever provider gave it: such a call isn't retried (asked again, it is refused
/// again until access is back), and the chat says once, in plain words, which checks were skipped because of it.
public final class UsageLimits {

    // A usage limit reached, as an error's message says it, e.g. "You have reached your specified API usage limits".
    private static final Pattern LIMIT = Pattern.compile("(?i)\\b(usage|spend(ing)?|quota|billing|credit)\\b"
                                                         + "[^.]{0,40}\\blimits?\\b|\\binsufficient_quota\\b"
                                                         + "|\\bquota\\b[^.]{0,30}\\b(exceeded|reached)\\b");
    // A side call a tool's result says couldn't be had, e.g. "The review couldn't be had for 1 event type(s)".
    private static final Pattern SKIPPED = Pattern.compile("(The [A-Za-z ]{2,40}?) couldn't be had for ([0-9]+ "
                                                           + "[a-z ]{2,30}?\\(s\\))");
    // How far after a skipped side call its reason is looked for.
    private static final int REASON_CHARS = 600;
    // The most causes of an exception looked at.
    private static final int MAX_DEPTH = 10;

    private UsageLimits() {
        // Static only.
    }

    /// @param message An error's message, or null.
    /// @return True if it says an API usage limit is reached.
    public static boolean reached(final String message) {
        return message != null && LIMIT.matcher(message).find();
    }

    /// @param e A model call's failure.
    /// @return True if it, or any of its causes, says an API usage limit is reached.
    public static boolean reached(final Throwable e) {
        Throwable cause = e;
        for (int depth = 0; cause != null && depth < MAX_DEPTH; depth++) {
            if (reached(cause.getMessage())) {
                return true;
            }
            cause = cause.getCause() == cause
                    ? null
                    : cause.getCause();
        }
        return false;
    }

    /// @param results The current turn's tool results, as stored.
    /// @return The checks (side calls) they say were skipped because an API usage limit was reached, each once, e.g.
    /// `the review (1 event type(s))`.
    public static List<String> skippedChecks(final List<String> results) {
        final Set<String> skipped = new LinkedHashSet<>();
        for (final String result : NullSafe.list(results)) {
            final Matcher matcher = SKIPPED.matcher(NullSafe.string(result));
            while (matcher.find()) {
                final String reason = result.substring(matcher.end(), Math.min(result.length(),
                        matcher.end() + REASON_CHARS));
                if (reached(reason)) {
                    final String what = matcher.group(1).strip();
                    skipped.add(what.substring(0, 1).toLowerCase(Locale.ROOT) + what.substring(1) + " ("
                                + matcher.group(2) + ")");
                }
            }
        }
        return new ArrayList<>(skipped);
    }

    /// @param error   The error that ended the turn.
    /// @param skipped The checks skipped because of the limit ([#skippedChecks]).
    /// @return The error, then once, in plain words, that the usage limit was reached, which checks were skipped,
    /// and that the user can ask to retry them once access is back.
    public static String said(final String error, final List<String> skipped) {
        final String plain = "The AI model's API usage limit has been reached, so this answer stopped here"
                             + (NullSafe.isEmptyCollection(skipped)
                ? ". Once access is back, ask me to carry on."
                : ", and these checks were skipped: " + String.join("; ", skipped) + ". Once access is back, ask "
                  + "me to retry them.");
        return NullSafe.isBlankString(error)
                ? plain
                : plain + "\n\n" + error;
    }
}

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

import stroom.ai.impl.tools.timeline.TimelineSessions.Session;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Random;

/// Random sessions for the characterisation's graph tests: each a window title naming one of a pool of documents
/// with words from a vocabulary, some shared by many sessions, starting one after another, some close in time.
final class SessionGraphInputs {

    private static final long START = 1_790_000_000_000L;

    private SessionGraphInputs() {
        // Static only.
    }

    /// @param random     The source of randomness, seeded for a repeatable set.
    /// @param count      The sessions.
    /// @param documents  The documents their titles name.
    /// @param vocabulary The words their titles have.
    /// @param skew       1 for each word as likely; more for a few common words and many rare ones.
    /// @return The sessions, numbered s1, s2, ... in time order.
    static List<Session> sessions(final Random random,
                                  final int count,
                                  final int documents,
                                  final int vocabulary,
                                  final double skew) {
        final List<Session> sessions = new ArrayList<>();
        long start = START;
        for (int i = 0; i < count; i++) {
            final long length = 60_000L * (1 + random.nextInt(9));
            final List<String> titles = new ArrayList<>();
            final int titleCount = 1 + random.nextInt(2);
            for (int t = 0; t < titleCount; t++) {
                titles.add(title(random, documents, vocabulary, skew));
            }
            final String process = random.nextInt(3) == 0
                    ? "chrome.exe"
                    : "WINWORD.EXE";
            sessions.add(new Session(i + 1, i, "ws-0" + random.nextInt(3), process, start, start + length, titles,
                    Map.of(), List.of(), List.of(), null, null, null));
            // Often the next starts within a couple of minutes, sometimes overlapping, sometimes much later.
            start += length + switch (random.nextInt(4)) {
                case 0 -> -30_000L;
                case 1 -> 60_000L * random.nextInt(3);
                case 2 -> 60_000L * (2 + random.nextInt(3));
                default -> 60_000L * 60 * random.nextInt(12);
            };
        }
        return sessions;
    }

    // A title: words (common ones often where skewed, so some are in many sessions), a word every title has, and a
    // document, with the application's suffix.
    private static String title(final Random random, final int documents, final int vocabulary, final double skew) {
        final StringBuilder title = new StringBuilder();
        final int words = 1 + random.nextInt(4);
        for (int w = 0; w < words; w++) {
            final int word = (int) (Math.pow(random.nextDouble(), skew) * vocabulary);
            title.append("word").append(word).append(' ');
        }
        title.append("project ");
        title.append("doc").append(random.nextInt(documents)).append(".docx - Word");
        return title.toString();
    }
}

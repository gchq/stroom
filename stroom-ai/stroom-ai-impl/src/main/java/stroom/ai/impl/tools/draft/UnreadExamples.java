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

package stroom.ai.impl.tools.draft;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/// The examples said of the text a field's pairs leave unread, chosen so one kind of text can't hide the rest.
///
/// Taking the first few parts met, a part every record leaves (a syslog header's words) fills every example, and the
/// keys and tails only a rare kind of record leaves are never named. So the parts are taken a record at a time, each
/// record's first part, then each one's second, and so on, a part only where its leading word is one not yet shown
/// and no key said elsewhere; then, where there is room, the other parts as they come. A part of marks alone (a stray
/// quote) is given only where there is room once every other part is. The parts chosen are given in the order they
/// were met.
final class UnreadExamples {

    // A part's leading word: what tells one kind of unread text from another (a key, a header's first word).
    private static final Pattern LEADING_WORD = Pattern.compile("[\\p{L}_][\\p{L}\\p{N}_]*");

    private UnreadExamples() {
        // Static only.
    }

    /// Chooses the examples, at most `cap`, of the parts each record leaves unread.
    ///
    /// @param partsByRecord Each record's unread parts, in the order the text gives them.
    /// @param cap           The most examples given.
    /// @param named         Keys said elsewhere already (the keys a draft leaves out): parts led by one are given
    ///                      only to fill the room the other kinds of part leave.
    /// @return The examples, each once, in the order the records give them.
    static List<String> chosen(final List<List<String>> partsByRecord, final int cap, final Set<String> named) {
        final Set<String> met = new LinkedHashSet<>();
        partsByRecord.forEach(met::addAll);
        final Set<String> namedWords = new HashSet<>();
        named.forEach(key -> namedWords.add(leadingWord(key)));
        final Set<String> chosen = new HashSet<>();
        final Set<String> shown = new HashSet<>(namedWords);
        final int longest = partsByRecord.stream().mapToInt(List::size).max().orElse(0);
        for (int round = 0; round < longest && chosen.size() < cap; round++) {
            for (final List<String> parts : partsByRecord) {
                if (chosen.size() >= cap) {
                    break;
                }
                if (round < parts.size()) {
                    final String part = parts.get(round);
                    if (!chosen.contains(part) && saysSomething(part) && shown.add(leadingWord(part))) {
                        chosen.add(part);
                    }
                }
            }
        }
        // Room left: the parts not yet chosen as they come, marks alone last.
        for (final boolean marksToo : new boolean[]{false, true}) {
            for (final String part : met) {
                if (chosen.size() >= cap) {
                    break;
                }
                if (marksToo || saysSomething(part)) {
                    chosen.add(part);
                }
            }
        }
        final List<String> out = new ArrayList<>();
        met.stream().filter(chosen::contains).forEach(out::add);
        return out;
    }

    // Whether a part holds a letter or a digit: a quote or a bracket alone says nothing.
    private static boolean saysSomething(final String part) {
        return part.codePoints().anyMatch(Character::isLetterOrDigit);
    }

    // A text's first word (letters, digits and underscores, starting with no digit), or the text itself where it has
    // none.
    private static String leadingWord(final String text) {
        final Matcher matcher = LEADING_WORD.matcher(text);
        return matcher.find()
                ? matcher.group()
                : text;
    }
}

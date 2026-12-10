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

import stroom.util.shared.NullSafe;

import java.util.Locale;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/// A text's signature (decided by the user, 2026-11-28; seen in chat 197: 9,374 loose items over a year, most of
/// them the same few commands and messages with other numbers in them): the text with what varies between near
/// duplicates masked, so they are asked about once. Format-level only, never a list of products: dates and times,
/// GUIDs, IP addresses, hex values and numbers masked; a path's folders that hold a digit (a version, a date, a
/// generated name) masked, its other folders and its file name kept; whitespace made one space, lowercased.
final class TextSignature {

    private static final Pattern DATE_TIME = Pattern.compile(
            "\\b\\d{4}-\\d{2}-\\d{2}[t ]\\d{2}:\\d{2}(:\\d{2}([.,]\\d+)?)?(z|[+-]\\d{2}:?\\d{2})?\\b");
    private static final Pattern GUID = Pattern.compile(
            "\\b[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}\\b");
    private static final Pattern IP_V4 = Pattern.compile("\\b\\d{1,3}(\\.\\d{1,3}){3}(:\\d{1,5})?\\b");
    // A full IPv6 address, or one shortened with '::' (never a clock time, which has no '::').
    private static final Pattern IP_V6 = Pattern.compile("(?<![\\w:])(([0-9a-f]{1,4}:){7}[0-9a-f]{1,4}"
                                                         + "|([0-9a-f]{1,4}:){1,7}(:[0-9a-f]{1,4}){1,7}"
                                                         + "|([0-9a-f]{1,4}:){1,7}:"
                                                         + "|::([0-9a-f]{1,4}(:[0-9a-f]{1,4}){0,6})?)(?![\\w:])");
    private static final Pattern DATE = Pattern.compile(
            "\\b(\\d{4}-\\d{2}-\\d{2}|\\d{1,2}[/.-]\\d{1,2}[/.-]\\d{2,4}|\\d{4}/\\d{1,2}/\\d{1,2})\\b");
    private static final Pattern TIME = Pattern.compile("\\b\\d{1,2}:\\d{2}(:\\d{2}([.,]\\d+)?)?\\b");
    private static final Pattern HEX = Pattern.compile("\\b(0x[0-9a-f]+|(?=[0-9a-f]*\\d)(?=[0-9a-f]*[a-f])"
                                                       + "[0-9a-f]{8,})\\b");
    // A path: two or more separators with something between them, a drive or root optional.
    private static final Pattern PATH = Pattern.compile("(?:[a-z]:)?(?:[\\\\/][^\\\\/\\s\"'<>|]+){2,}[\\\\/]?");
    private static final Pattern NUMBER = Pattern.compile("\\d+");
    private static final Pattern SPACES = Pattern.compile("\\s+");

    private TextSignature() {
        // Static only.
    }

    /// The signature of a text: the same for texts that differ only in their dates, times, ids, addresses,
    /// numbers and a path's generated folders.
    ///
    /// @param text A text, or null.
    /// @return Its signature; empty for none.
    static String of(final String text) {
        String masked = SPACES.matcher(NullSafe.string(text)).replaceAll(" ").strip().toLowerCase(Locale.ROOT);
        masked = DATE_TIME.matcher(masked).replaceAll("<time>");
        masked = GUID.matcher(masked).replaceAll("<guid>");
        masked = IP_V4.matcher(masked).replaceAll("<ip>");
        masked = maskIpV6(masked);
        masked = DATE.matcher(masked).replaceAll("<date>");
        masked = TIME.matcher(masked).replaceAll("<time>");
        masked = paths(masked);
        masked = HEX.matcher(masked).replaceAll("<hex>");
        return NUMBER.matcher(masked).replaceAll("<n>");
    }

    // IPv6 addresses masked: a match with at least two colons and a hex digit, so a lone '::' (a C++ name's scope)
    // stays.
    private static String maskIpV6(final String text) {
        final Matcher matcher = IP_V6.matcher(text);
        final StringBuilder sb = new StringBuilder();
        while (matcher.find()) {
            final String found = matcher.group();
            final boolean address = found.chars().filter(c -> c == ':').count() >= 2
                                    && found.chars().anyMatch(c -> Character.digit(c, 16) >= 0);
            matcher.appendReplacement(sb, Matcher.quoteReplacement(address
                    ? "<ip>"
                    : found));
        }
        matcher.appendTail(sb);
        return sb.toString();
    }

    // Each path's folders that hold a digit masked; its last part (the file name) kept, its numbers masked later.
    private static String paths(final String text) {
        final Matcher matcher = PATH.matcher(text);
        final StringBuilder sb = new StringBuilder();
        while (matcher.find()) {
            matcher.appendReplacement(sb, Matcher.quoteReplacement(path(matcher.group())));
        }
        matcher.appendTail(sb);
        return sb.toString();
    }

    private static String path(final String path) {
        final String[] parts = path.split("(?<=[\\\\/])", -1);
        final StringBuilder sb = new StringBuilder();
        for (int i = 0; i < parts.length; i++) {
            final String part = parts[i];
            final boolean folder = i < parts.length - 1 && (part.endsWith("/") || part.endsWith("\\"));
            if (folder && i > 0 && part.chars().anyMatch(Character::isDigit)) {
                sb.append("<var>").append(part.charAt(part.length() - 1));
            } else {
                sb.append(part);
            }
        }
        return sb.toString();
    }
}

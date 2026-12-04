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


package stroom.ai.impl.downloads;

import java.util.HashSet;
import java.util.Locale;
import java.util.Set;

/// The names files offered for download are saved as: the agent's descriptive name (e.g. "Windows event counts by
/// hostname"), made safe to save on any common file system, with the extension the tool decides
/// ([DownloadKind]): the agent never chooses the extension.
public final class DownloadNames {

    /// The most characters of a name, before its extension.
    static final int MAX_NAME_LENGTH = 100;
    /// The name of a file whose given name has nothing left once made safe.
    static final String FALLBACK_NAME = "download";
    // Characters no common file system allows in a name, or that mean something in a path.
    private static final String UNSAFE = "/\\:*?\"<>|";

    private DownloadNames() {
        // Static only.
    }

    /// @param given The name the agent gave, or null.
    /// @return It made safe as a file's name, without an extension: path separators, control characters and
    /// characters common file systems refuse made spaces, runs of spaces one, leading dots and spaces and trailing
    /// dots and spaces removed, and cut to [#MAX_NAME_LENGTH] characters; [#FALLBACK_NAME] if nothing is left.
    public static String sanitise(final String given) {
        if (given == null) {
            return FALLBACK_NAME;
        }
        final StringBuilder sb = new StringBuilder();
        given.codePoints().forEach(codePoint -> {
            if (Character.isISOControl(codePoint)
                || Character.getType(codePoint) == Character.FORMAT
                || Character.getType(codePoint) == Character.LINE_SEPARATOR
                || Character.getType(codePoint) == Character.PARAGRAPH_SEPARATOR
                || UNSAFE.indexOf(codePoint) >= 0) {
                sb.append(' ');
            } else {
                sb.appendCodePoint(codePoint);
            }
        });
        String name = sb.toString().replaceAll("\\s+", " ");
        name = name.replaceAll("^[ .]+", "").replaceAll("[ .]+$", "");
        if (name.codePointCount(0, name.length()) > MAX_NAME_LENGTH) {
            name = name.substring(0, name.offsetByCodePoints(0, MAX_NAME_LENGTH)).replaceAll("[ .]+$", "");
        }
        return name.isEmpty()
                ? FALLBACK_NAME
                : name;
    }

    /// @param given     The name the agent gave, or null.
    /// @param extension The extension the file is served with, without its dot.
    /// @return The name made safe ([#sanitise]), with the extension. An extension the agent put on the name
    /// already (e.g. "counts.csv" for a CSV) is not repeated.
    public static String withExtension(final String given, final String extension) {
        String name = sanitise(given);
        final String suffix = "." + extension.toLowerCase(Locale.ROOT);
        if (name.toLowerCase(Locale.ROOT).endsWith(suffix) && name.length() > suffix.length()) {
            name = name.substring(0, name.length() - suffix.length()).replaceAll("[ .]+$", "");
        }
        return name + suffix;
    }

    /// @param name  A file's name, with its extension.
    /// @param taken The names already used in the offer (ignoring case, as some file systems do); the name used
    ///              is added.
    /// @return The name, or, if it is taken, the first of "name (2).ext", "name (3).ext"... that isn't.
    public static String unique(final String name, final Set<String> taken) {
        final int dot = name.lastIndexOf('.');
        final String stem = dot > 0
                ? name.substring(0, dot)
                : name;
        final String extension = dot > 0
                ? name.substring(dot)
                : "";
        String candidate = name;
        int n = 2;
        while (taken.contains(candidate.toLowerCase(Locale.ROOT))) {
            candidate = stem + " (" + n + ")" + extension;
            n++;
        }
        taken.add(candidate.toLowerCase(Locale.ROOT));
        return candidate;
    }

    /// @return A new set for [#unique] to keep the names used in an offer.
    public static Set<String> newTaken() {
        return new HashSet<>();
    }

    /// @param path A workspace file's path.
    /// @return Its extension, lower case, without its dot; empty if it has none.
    public static String extensionOf(final String path) {
        final int slash = path.lastIndexOf('/');
        final int dot = path.lastIndexOf('.');
        return dot > slash + 1
                ? path.substring(dot + 1).toLowerCase(Locale.ROOT)
                : "";
    }
}

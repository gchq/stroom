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

package stroom.ai.impl.tools.generation;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/// The event-logging element an input field's name says it belongs in (a client address, a user, a host, a session
/// id). The draft ([stroom.ai.impl.tools.draft.DraftMapping]) maps a field to its home; the translation generator
/// warns of a Data entry whose name has a home the event doesn't map.
public final class FieldHomes {

    /// Each home, with the pattern (matched ignoring case) of the field names that belong there, in the order they
    /// are tried.
    public static final List<Home> HOMES = List.of(
            home("EventSource/Device/HostName", "^(host|hostname|host_?name|devname|device|device_?name"
                                                + "|device_?id|computer|server|node|sensor|appliance|probe|dvchost"
                                                + "|dvc_?host|switch|switch_?name)$"),
            // The device where the event happened, named rather than addressed: a door controller's door or reader
            // (seen: eval case 28, where the agent took the sender's address from stroom:meta instead).
            home("EventSource/Device/Name", "^(door|door_?name|reader|reader_?name)$"),
            home("EventSource/Device/MACAddress", "^(mac|mac_?address|src_?mac|client_?mac)$"),
            home("EventSource/Client/IPAddress", "^(ip|src_?ip|source_?ip|srcaddr|src_?addr|client_?ip"
                                                 + "|client_?addr(ess)?|remote_?addr|remote_?ip|source_?address"
                                                 + "|ip_?address|ipaddress|clientip|src|source)$"),
            home("EventSource/Client/Port", "^(src_?port|source_?port|client_?port|sport|spt)$"),
            home("EventSource/Server/IPAddress", "^(dst_?ip|dest_?ip|destination_?ip|dstaddr|dst_?addr|server_?ip"
                                                 + "|server_?addr(ess)?|target_?ip|destination_?address|dst|dest"
                                                 + "|destination)$"),
            home("EventSource/Server/Port", "^(dst_?port|dest_?port|destination_?port|server_?port|dport"
                                            + "|service_?port|dpt)$"),
            home("EventSource/User/Id", "^(user|username|user_?name|user_?id|userid|account|account_?name|login"
                                        + "|actor|principal|uid|target_?user_?name|suser|src_?user"
                                        + "|source_?user|holder|card_?holder|badge_?holder|badge_?user)$"),
            home("EventSource/RunAs/Id", "^(run_?as|run_?as_?user|effective_?user|euser|as_?user)$"),
            home("EventSource/SessionId", "^(session_?id|sessionid|session_?key)$"),
            home("EventSource/Generator", "^(generator|app|app_?name|application|program|process_?name|logger"
                                          + "|service|cef_?product)$"),
            home("EventDetail/Description", "^(message|msg|description|desc|text|summary|details)$"));

    /// Field names that are the event's user only when their values read as identifiers ([#readsAsIdentifiers]):
    /// in an access log `subject` is who acted, but a mail's or a certificate's subject is text (seen in testing: a
    /// mail log's subject line drafted as EventSource/User/Id). Not in the user home's pattern, so a Data entry so
    /// named isn't said to have a home either.
    public static final Pattern USER_BY_VALUE = Pattern.compile("^subject$",
            Pattern.CASE_INSENSITIVE | Pattern.UNICODE_CASE);
    /// The names of the fields the draft tries as EventSource/Generator: the Generator home's, and the words a
    /// record's source or provider goes by (a Windows event's Source, its System/Provider/@Name, an
    /// EventSourceName). Candidates only: their values decide (decided by the user 2026-12-02). Kept apart from the
    /// home's own pattern, which the kind-field and source-type checks read, so a provider's name stays a field
    /// that may tell kinds apart.
    public static final Pattern GENERATOR_NAMES = Pattern.compile("^(generator|app|app_?name|application|program"
                                                                  + "|process_?name|logger|service|cef_?product"
                                                                  + "|(event_?)?source(_?name)?"
                                                                  + "|provider(_?name)?)$",
            Pattern.CASE_INSENSITIVE | Pattern.UNICODE_CASE);
    /// The fewest lines of a long rendering ([#longRenderings]).
    public static final int LONG_RENDERING_LINES = 3;
    /// The fewest characters of a long rendering.
    public static final int LONG_RENDERING_CHARACTERS = 200;
    /// The home [#USER_BY_VALUE] names are tried for.
    public static final String USER_ID = "EventSource/User/Id";
    // The share of a field's values that must be one token each for them to read as identifiers.
    private static final double IDENTIFIER_SHARE = 0.8;
    private static final Pattern WHITESPACE = Pattern.compile("\\s");
    private static final Pattern WHITESPACE_RUN = Pattern.compile("\\s+");

    // A keyed sibling's name (2026-12-01: keyed by whichever attribute tells the siblings apart), its value its text
    // or another attribute.
    private static final Pattern DATA_NAME = Pattern.compile("\\[@(?:\\*:)?[\\w.-]+=(['\"])([^'\"]+)\\1\\]"
                                                             + "(/@(?:\\*:)?[\\w.-]+)?$");
    private static final Pattern PART_SEPARATOR = Pattern.compile("[./]");

    private FieldHomes() {
        // Static only.
    }

    private static Home home(final String path, final String pattern) {
        return new Home(path, pattern, Pattern.compile(pattern, Pattern.CASE_INSENSITIVE | Pattern.UNICODE_CASE));
    }

    /// The names a field may be known by: its own (the last part of a JSON key or XML path, without an attribute's
    /// `@`), the last two parts joined (`user.name` is `user_name`), and a keyed XML sibling's name
    /// (`EventData/Data[@Name='IpAddress']`, `Items/Item[@Name='UserId']/@Value`). White space in a name is read as
    /// `_` ([#word]), so `User Name` is known as `user_name`.
    ///
    /// @param name A field name.
    /// @return The names, lower case.
    public static List<String> keys(final String name) {
        final Matcher named = DATA_NAME.matcher(name);
        if (named.find()) {
            return List.of(word(named.group(2)));
        }
        final List<String> parts = new ArrayList<>();
        for (final String part : PART_SEPARATOR.split(name, -1)) {
            if (!part.isEmpty()) {
                // A step's namespace prefix (`*:User`, of an element in another namespace) is no part of its name.
                final String local = part.indexOf('[') < 0
                        ? part.substring(part.lastIndexOf(':') + 1)
                        : part;
                parts.add(word(lstripAt(local)));
            }
        }
        final List<String> out = new ArrayList<>();
        if (!parts.isEmpty()) {
            out.add(parts.getLast());
        }
        if (parts.size() > 1) {
            out.add(parts.get(parts.size() - 2) + "_" + parts.getLast());
        }
        return out;
    }

    /// @param regex A home's pattern.
    /// @param name  A field name.
    /// @return True if one of the names the field may be known by matches it (at its start).
    public static boolean matches(final Pattern regex, final String name) {
        return keys(name).stream().anyMatch(key -> regex.matcher(key).lookingAt());
    }

    /// Whether a field's values are long renderings of many lines (decided by the user 2026-12-01: Windows'
    /// rendered Message, which restates the event's fields, is no Description; a short one-line rendering such as Log
    /// Analytics' Activity is): most of them [#LONG_RENDERING_LINES] lines or more (blank ones aside) and
    /// [#LONG_RENDERING_CHARACTERS] characters or more.
    ///
    /// @param values The field's sample values, or null.
    /// @return True if most of them are.
    public static boolean longRenderings(final List<String> values) {
        if (values == null || values.isEmpty()) {
            return false;
        }
        final long longOnes = values.stream()
                .filter(value -> value != null && value.length() >= LONG_RENDERING_CHARACTERS
                                 && value.lines().filter(line -> !line.isBlank()).count() >= LONG_RENDERING_LINES)
                .count();
        return longOnes * 2 > values.size();
    }

    /// Whether a field's values read as identifiers (a user name, an account, a SID): at least four in five of
    /// those given are one token, without whitespace. Text such as a mail's subject line is mostly words.
    ///
    /// @param values The field's sample values (null or blank ones aside).
    /// @return True if there are values and they read as identifiers.
    public static boolean readsAsIdentifiers(final List<String> values) {
        if (values == null) {
            return false;
        }
        final List<String> given = values.stream()
                .filter(value -> value != null && !value.isBlank())
                .map(String::strip)
                .toList();
        if (given.isEmpty()) {
            return false;
        }
        final long tokens = given.stream()
                .filter(value -> !WHITESPACE.matcher(value).find())
                .count();
        return tokens >= IDENTIFIER_SHARE * given.size();
    }

    /// A name's words as the homes' patterns read them: lower case, each run of white space one `_` (leading and
    /// trailing white space dropped), so `User Name` and `Src  IP` read as `user_name` and `src_ip`.
    ///
    /// @param name A name, or a part of one.
    /// @return It so read.
    public static String word(final String name) {
        return WHITESPACE_RUN.matcher(name.strip()).replaceAll("_").toLowerCase(Locale.ROOT);
    }

    private static String lstripAt(final String part) {
        int start = 0;
        while (start < part.length() && part.charAt(start) == '@') {
            start++;
        }
        return part.substring(start);
    }


    // --------------------------------------------------------------------------------


    /// An element a field may belong in.
    ///
    /// @param path    The path below Event.
    /// @param pattern The pattern of the field names that belong there, as written.
    /// @param regex   The pattern, compiled ignoring case.
    public record Home(String path, String pattern, Pattern regex) {

    }
}

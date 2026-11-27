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

package stroom.ai.impl.tools.instructions;

import stroom.ai.impl.tools.Globs;
import stroom.util.shared.NullSafe;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Optional;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/// The `## Accounts` section of an AGENTS doc or a skill: how a person's other accounts (an admin account, an
/// account in another domain) are told, where those accounts don't carry the person's id. Each line is one of:
///
/// - `- domain <domain>: <shape>, <shape>`: shapes of a person's own accounts in one domain, each an optional label
///   and a pattern holding `{user}` once (the person's account without its domain), e.g. `admin {user}_a`; the
///   domain is read from the account (`CORP\x`, `x@corp.example`) or a `## Fields` `domain:` field;
/// - `- any domain: <shape>, ...`: the same for every account;
/// - `- never: <glob>, ...`: shapes never a person's own (never linked, still found shared);
/// - `- not linked: <account>, ...` and `- linked: <account> to <account>, ...`: exceptions;
/// - `- identity: ...`: an index tying a person id to the accounts the person holds ([IdentityLine]), read apart
///   (never one of [#parse]'s lines).
///
/// The precedence the tools apply ([Kind#precedence]): a link the user confirmed in the chat, then the exceptions,
/// then `never`, then a domain's shapes, then those of any domain. The shapes are the site's: none is built in.
public final class AccountRules {

    /// The placeholder of the person's account in a shape.
    public static final String USER = "{user}";
    /// The key of a line of shapes for every domain.
    public static final String ANY_DOMAIN = "any domain";
    /// The key of a line of shapes never a person's own.
    public static final String NEVER = "never";
    /// The key of a line of accounts never linked.
    public static final String NOT_LINKED = "not linked";
    /// The key of a line of accounts linked to another.
    public static final String LINKED = "linked";

    private static final String DOMAIN = "domain";
    private static final Pattern DOMAIN_KEY = Pattern.compile("^domain\\s+(\\S+)$", Pattern.CASE_INSENSITIVE);
    private static final Pattern LINK = Pattern.compile("^(\\S+)\\s+to\\s+(\\S+)$", Pattern.CASE_INSENSITIVE);
    private static final Pattern SPACE = Pattern.compile("\\s+");

    private AccountRules() {
        // Static only.
    }

    /// @param lines A section's lines, below its heading.
    /// @param from  Where they are written, as a result names it (e.g. "the AGENTS doc in /Indexes").
    /// @return Its lines the tools read, in order; a bullet they can't read is left out ([#unread] names those).
    public static List<Line> parse(final String lines, final String from) {
        final List<Line> out = new ArrayList<>();
        for (final String line : NullSafe.string(lines).split("\\R")) {
            read(line, from).ifPresent(out::add);
        }
        return out;
    }

    /// @param lines A section's lines, below its heading.
    /// @return Each bullet the tools can't read, with why, e.g. "'- domain CORP: admin' has no {user}".
    public static List<String> unread(final String lines) {
        final List<String> out = new ArrayList<>();
        for (final String line : NullSafe.string(lines).split("\\R")) {
            NullSafe.consume(problem(line), out::add);
        }
        return out;
    }

    /// @param line A line of the section.
    /// @return Why the tools can't read it, or null if they can or it isn't a bullet.
    public static String problem(final String line) {
        if (!isBullet(line)) {
            return null;
        }
        final Matcher bullet = InstructionRules.BULLET.matcher(line);
        if (!bullet.matches()) {
            return "'" + line.strip() + "' isn't '- <key>: <value>'";
        }
        final String key = InstructionRules.stripChars(bullet.group(1).strip(), "`*").strip();
        if (IdentityLine.isIdentity(line)) {
            // An identity source, read by IdentityLine.
            return IdentityLine.problem(line);
        }
        final List<String> items = items(bullet.group(2));
        final Kind kind = kind(key);
        if (kind == null) {
            return "'" + line.strip() + "' names no key the tools know (domain <domain>, " + ANY_DOMAIN + ", "
                   + NEVER + ", " + NOT_LINKED + ", " + LINKED + ", " + IdentityLine.KEY + ")";
        }
        if (items.isEmpty()) {
            return "'" + line.strip() + "' names nothing";
        }
        for (final String item : items) {
            final String why = switch (kind) {
                case DOMAIN, ANY_DOMAIN -> shapeProblem(item);
                case NEVER -> item.contains(USER)
                        ? "'" + item + "' holds " + USER + ": a never line is a glob of whole accounts"
                        : null;
                case NOT_LINKED -> item.contains("*") || item.contains(USER)
                        ? "'" + item + "' isn't one account: a not linked line names accounts"
                        : null;
                case LINKED -> LINK.matcher(item).matches()
                        ? null
                        : "'" + item + "' isn't '<account> to <account>'";
            };
            if (why != null) {
                return "'" + line.strip() + "': " + why;
            }
        }
        return null;
    }

    /// @param account An account, e.g. `CORP\jsmith`, `jsmith@corp.example` or `jsmith`.
    /// @return Its domain (`CORP`, `corp.example`), or null if it has none written.
    public static String domainOf(final String account) {
        final String text = NullSafe.trim(account);
        final int slash = text.indexOf('\\');
        if (slash > 0) {
            return text.substring(0, slash);
        }
        final int at = text.lastIndexOf('@');
        return at > 0 && at < text.length() - 1
                ? text.substring(at + 1)
                : null;
    }

    /// @param account An account.
    /// @return It without its domain: `jsmith` of `CORP\jsmith` or `jsmith@corp.example`.
    public static String bareOf(final String account) {
        final String text = NullSafe.trim(account);
        final int slash = text.indexOf('\\');
        if (slash > 0) {
            return text.substring(slash + 1);
        }
        final int at = text.lastIndexOf('@');
        return at > 0
                ? text.substring(0, at)
                : text;
    }

    /// @param ruleDomain    A line's domain, e.g. `CORP`.
    /// @param accountDomain An account's domain, e.g. `CORP` or `corp.example`; null for none.
    /// @return True if they are the same domain, whatever the case: the same text, or one a name with no dots and the
    /// other's first label (`CORP` and `corp.example`).
    public static boolean sameDomain(final String ruleDomain, final String accountDomain) {
        if (ruleDomain == null || accountDomain == null) {
            return false;
        }
        if (ruleDomain.equalsIgnoreCase(accountDomain)) {
            return true;
        }
        final boolean ruleDotted = ruleDomain.contains(".");
        final boolean accountDotted = accountDomain.contains(".");
        return ruleDotted != accountDotted && firstLabel(ruleDomain).equalsIgnoreCase(firstLabel(accountDomain));
    }

    /// @param a An account.
    /// @param b Another, or a line's account.
    /// @return True if they are the same account, whatever the case: the same text, or the same without a domain
    /// where either has none written.
    public static boolean sameAccount(final String a, final String b) {
        if (a == null || b == null) {
            return false;
        }
        if (a.strip().equalsIgnoreCase(b.strip())) {
            return true;
        }
        return (domainOf(a) == null || domainOf(b) == null) && bareOf(a).equalsIgnoreCase(bareOf(b));
    }

    private static Optional<Line> read(final String line, final String from) {
        if (!isBullet(line) || IdentityLine.isIdentity(line) || problem(line) != null) {
            return Optional.empty();
        }
        final Matcher bullet = InstructionRules.BULLET.matcher(line);
        if (!bullet.matches()) {
            return Optional.empty();
        }
        final String key = InstructionRules.stripChars(bullet.group(1).strip(), "`*").strip();
        final Kind kind = kind(key);
        final List<String> items = items(bullet.group(2));
        final String text = line.strip();
        return Optional.of(switch (kind) {
            case DOMAIN -> new Line(kind, domainKey(key), items.stream().map(AccountRules::shape).toList(), List.of(),
                    List.of(), text, from);
            case ANY_DOMAIN -> new Line(kind, null, items.stream().map(AccountRules::shape).toList(), List.of(),
                    List.of(), text, from);
            case NEVER, NOT_LINKED -> new Line(kind, null, List.of(), items, List.of(), text, from);
            case LINKED -> new Line(kind, null, List.of(), List.of(), items.stream().map(item -> {
                final Matcher link = LINK.matcher(item);
                return link.matches()
                        ? new Link(link.group(1), link.group(2))
                        : null;
            }).toList(), text, from);
        });
    }

    private static boolean isBullet(final String line) {
        final String text = NullSafe.string(line).strip();
        return text.startsWith("- ") || text.startsWith("* ");
    }

    private static Kind kind(final String key) {
        final String lower = SPACE.matcher(key.toLowerCase(Locale.ROOT)).replaceAll(" ");
        if (DOMAIN_KEY.matcher(lower).matches()) {
            return Kind.DOMAIN;
        }
        return switch (lower) {
            case ANY_DOMAIN -> Kind.ANY_DOMAIN;
            case NEVER -> Kind.NEVER;
            case NOT_LINKED -> Kind.NOT_LINKED;
            case LINKED -> Kind.LINKED;
            default -> null;
        };
    }

    private static String domainKey(final String key) {
        final Matcher matcher = DOMAIN_KEY.matcher(SPACE.matcher(key).replaceAll(" "));
        return matcher.matches()
                ? InstructionRules.stripChars(matcher.group(1), "`").strip()
                : key.substring(DOMAIN.length()).strip();
    }

    private static List<String> items(final String value) {
        final List<String> out = new ArrayList<>();
        for (final String item : NullSafe.string(value).split(",")) {
            final String text = SPACE.matcher(InstructionRules.stripChars(item.strip(), "`.").strip())
                    .replaceAll(" ");
            if (!text.isEmpty()) {
                out.add(InstructionRules.stripChars(text, "`").strip());
            }
        }
        return out;
    }

    // Why an item of a domain line isn't a shape: an optional label, then a pattern holding {user} once, with no
    // spaces or wildcards.
    private static String shapeProblem(final String item) {
        final String[] words = SPACE.split(item);
        final String pattern = words[words.length - 1];
        final int first = pattern.indexOf(USER);
        if (first < 0) {
            return "'" + item + "' has no " + USER + " (a shape is an optional label and the account's text around "
                   + USER + ")";
        }
        if (pattern.indexOf(USER, first + 1) >= 0) {
            return "'" + item + "' has " + USER + " more than once";
        }
        for (int i = 0; i < words.length - 1; i++) {
            if (words[i].contains(USER)) {
                return "'" + item + "' has " + USER + " in its label";
            }
        }
        if (pattern.contains("*") || pattern.contains("?")) {
            return "'" + item + "' has a wildcard: a shape is " + USER + " with the same text around it each time";
        }
        return null;
    }

    private static Shape shape(final String item) {
        final String[] words = SPACE.split(item);
        final String label = String.join(" ", List.of(words).subList(0, words.length - 1));
        return new Shape(label.isEmpty()
                ? null
                : label, words[words.length - 1]);
    }

    private static String firstLabel(final String domain) {
        final int dot = domain.indexOf('.');
        return dot < 0
                ? domain
                : domain.substring(0, dot);
    }


    // --------------------------------------------------------------------------------


    /// What a line is.
    public enum Kind {
        /// Shapes of a person's own accounts in one domain.
        DOMAIN(3),
        /// Shapes of a person's own accounts in every domain.
        ANY_DOMAIN(4),
        /// Shapes never a person's own.
        NEVER(2),
        /// Accounts never linked (an exception).
        NOT_LINKED(1),
        /// Accounts linked to another (an exception).
        LINKED(1);

        private final int precedence;

        Kind(final int precedence) {
            this.precedence = precedence;
        }

        /// @return Its place in the order the lines are applied, from 1 (the exceptions); a link the user confirmed
        /// in the chat comes before them all.
        public int precedence() {
            return precedence;
        }
    }


    // --------------------------------------------------------------------------------


    /// A shape of a person's own account: `{user}` with the same text around it each time, e.g. `{user}_a` or
    /// `adm-{user}`.
    ///
    /// @param label   What the account is, e.g. `admin`; null for none.
    /// @param pattern The pattern, holding [#USER] once.
    public record Shape(String label, String pattern) {

        /// @param base A person's account without its domain, e.g. `jsmith`.
        /// @return The account of this shape, e.g. `jsmith_a`.
        public String apply(final String base) {
            return pattern.replace(USER, NullSafe.string(base));
        }

        /// @param account An account without its domain, e.g. `jsmith_a`.
        /// @return The person's account it is of this shape for (`jsmith`), whatever the case; empty if it isn't
        /// this shape, or nothing is left for `{user}`.
        public Optional<String> baseOf(final String account) {
            final String text = NullSafe.string(account);
            final int at = pattern.indexOf(USER);
            final String before = pattern.substring(0, at);
            final String after = pattern.substring(at + USER.length());
            if (text.length() <= before.length() + after.length()
                || !text.regionMatches(true, 0, before, 0, before.length())
                || !text.regionMatches(true, text.length() - after.length(), after, 0, after.length())) {
                return Optional.empty();
            }
            return Optional.of(text.substring(before.length(), text.length() - after.length()));
        }

        /// @return It as a line writes it, e.g. `admin {user}_a`.
        public String text() {
            return label == null
                    ? pattern
                    : label + " " + pattern;
        }

        /// @param account An account without its domain, e.g. `jsmith_a`.
        /// @param base    The person's account without its domain, e.g. `jsmith`.
        /// @return The shape `account` is of `base` (`{user}_a`), or empty if the account doesn't hold the base once
        /// with text around it.
        public static Optional<Shape> of(final String account, final String base) {
            final String text = NullSafe.string(account);
            final String own = NullSafe.string(base);
            if (own.isEmpty() || text.length() <= own.length()) {
                return Optional.empty();
            }
            final int at = text.toLowerCase(Locale.ROOT).indexOf(own.toLowerCase(Locale.ROOT));
            if (at < 0) {
                return Optional.empty();
            }
            return Optional.of(new Shape(null, text.substring(0, at) + USER + text.substring(at + own.length())));
        }
    }


    // --------------------------------------------------------------------------------


    /// A `linked:` exception: one account linked to another.
    ///
    /// @param account The account linked, e.g. `jdoe-ops`.
    /// @param to      The person's account it is linked to, e.g. `jdoe`.
    public record Link(String account, String to) {

    }


    // --------------------------------------------------------------------------------


    /// One line of an `## Accounts` section.
    ///
    /// @param kind   What it is.
    /// @param domain Its domain, for [Kind#DOMAIN]; else null.
    /// @param shapes Its shapes, for [Kind#DOMAIN] and [Kind#ANY_DOMAIN]; else empty.
    /// @param names  Its globs ([Kind#NEVER]) or accounts ([Kind#NOT_LINKED]); else empty.
    /// @param links  Its links, for [Kind#LINKED]; else empty.
    /// @param text   The line as written, stripped, as a result names it.
    /// @param from   Where it is written, e.g. "the AGENTS doc in /Indexes" or "the skill 'Leavers'".
    public record Line(Kind kind,
                       String domain,
                       List<Shape> shapes,
                       List<String> names,
                       List<Link> links,
                       String text,
                       String from) {

        /// Copies the lists.
        public Line {
            shapes = List.copyOf(NullSafe.list(shapes));
            names = List.copyOf(NullSafe.list(names));
            links = List.copyOf(NullSafe.list(links));
        }

        /// @param account An account, e.g. `svc_backup` or `CORP\svc_backup`.
        /// @return True if a never line's glob matches it, with or without its domain, whatever the case.
        public boolean never(final String account) {
            if (kind != Kind.NEVER || account == null) {
                return false;
            }
            final String whole = account.strip().toLowerCase(Locale.ROOT);
            final String bare = bareOf(account).toLowerCase(Locale.ROOT);
            return names.stream()
                    .map(glob -> glob.toLowerCase(Locale.ROOT))
                    .anyMatch(glob -> Globs.matches(whole, glob) || Globs.matches(bare, glob));
        }

        /// @return It as a result names it, e.g. "'- never: svc_*' (the AGENTS doc in /Indexes)".
        public String cited() {
            return "'" + text + "'" + (from == null
                    ? ""
                    : " (" + from + ")");
        }
    }
}

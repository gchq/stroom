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

import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;

/// A `## Characterise` section ([CharacterisePolicy]): each kind of line read, each operation applied to a value as
/// written, the lines the tools can't read left out with why, and one policy over another a kind of line at a time.
class TestCharacterisePolicy {

    private static final String SKILL = "the skill 'Leaver review'";
    private static final String DOC = "the AGENTS doc in /Feeds";

    @Test
    void noSectionIsEmptyAndGivesEveryValueAsItIs() {
        assertThat(CharacterisePolicy.NONE.isEmpty()).isTrue();
        assertThat(CharacterisePolicy.parse(null, SKILL).isEmpty()).isTrue();
        assertThat(CharacterisePolicy.parse("Prose about the fields.\n", SKILL).isEmpty()).isTrue();
        assertThat(CharacterisePolicy.NONE.apply("url.full", "https://x.example/a?k=v")).isEqualTo(
                "https://x.example/a?k=v");
        // A value from no field (the Events XML's) is given too.
        assertThat(CharacterisePolicy.NONE.apply(null, "Report.docx")).isEqualTo("Report.docx");
    }

    @Test
    void useGivesOnlyItsFieldsAndIgnoreNeverGivesItsOwn() {
        final CharacterisePolicy policy = CharacterisePolicy.parse("""
                - use: url.full, `process.name`
                - use: message
                - ignore: url.query, message
                """, SKILL);

        assertThat(policy.problems()).isEmpty();
        assertThat(policy.use()).containsExactly("url.full", "process.name", "message");
        assertThat(policy.ignore()).containsExactly("url.query", "message");
        assertThat(policy.apply("url.full", "https://x.example/")).isEqualTo("https://x.example/");
        assertThat(policy.apply("title", "Inbox")).isNull();
        // Ignore wins over use; a value from no field isn't given where use names the fields.
        assertThat(policy.apply("message", "hello")).isNull();
        assertThat(policy.apply(null, "From the XML")).isNull();
        assertThat(CharacterisePolicy.parse("- ignore: url.query", SKILL).apply("url.full", "x")).isEqualTo("x");
        assertThat(CharacterisePolicy.parse("- ignore: url.query", SKILL).apply(null, "x")).isEqualTo("x");
    }

    @Test
    void queryNamesOnlyKeepsAQueryStringsNamesAndDropsTheirValues() {
        final CharacterisePolicy policy = CharacterisePolicy.parse("- transform url.full: query names only", DOC);

        assertThat(policy.apply("url.full", "https://mail.example.com/inbox?session=Zx81&user=jo&flag#top"))
                .isEqualTo("https://mail.example.com/inbox?session&user&flag#top");
        assertThat(policy.apply("url.full", "https://x.example/path")).isEqualTo("https://x.example/path");
        // Two values in one text, each its own.
        assertThat(policy.apply("url.full", "a?x=1 then b?y=2&z=3")).isEqualTo("a?x then b?y&z");
        assertThat(policy.apply("other", "a?x=1")).isEqualTo("a?x=1");
    }

    @Test
    void maskTokensMasksLongOpaqueRunsHoldingALetterAndADigit() {
        final CharacterisePolicy byDefault = CharacterisePolicy.parse("- transform text: mask tokens", DOC);
        final CharacterisePolicy eight = CharacterisePolicy.parse("- transform text: mask tokens 8", DOC);

        assertThat(byDefault.apply("text",
                "reset eyJhbGciOiJIUzI1NiIsInR5cCI6IkpXVCJ9.eyJzdWIiOiIxMjM0NTY3ODkwIn0 now"))
                .isEqualTo("reset <token>.<token> now");
        // Shorter than the length, or letters only (a long word), stays.
        assertThat(byDefault.apply("text", "code Ab12Cd34 and internationalisation")).isEqualTo(
                "code Ab12Cd34 and internationalisation");
        assertThat(eight.apply("text", "code Ab12Cd34 and 12345678 and Ab12")).isEqualTo(
                "code <token> and 12345678 and Ab12");
        // A masked value masked again is the same: its signature collapses.
        assertThat(eight.apply("text", eight.apply("text", "k=Zz99Yy88Xx77"))).isEqualTo("k=<token>");
    }

    @Test
    void cutMiddleLowercaseAndReplaceApplyInOrder() {
        final CharacterisePolicy policy = CharacterisePolicy.parse(
                "- transform path: replace /\\d{4}-\\d{2}-\\d{2}/ with <date>; lowercase; cut middle 20", DOC);

        assertThat(policy.problems()).isEmpty();
        assertThat(policy.transforms().get("path")).extracting(CharacterisePolicy.Operation::name).containsExactly(
                CharacterisePolicy.REPLACE, CharacterisePolicy.LOWERCASE, CharacterisePolicy.CUT_MIDDLE);
        assertThat(policy.apply("path", "D:\\Reports\\2026-11-28\\Board Pack FINAL.pdf"))
                .isEqualTo("d:\\reports…final.pdf")
                .hasSize(20);
        assertThat(policy.apply("path", "Short.PDF")).isEqualTo("short.pdf");
        // A regex holding ';' is the regex's; an empty text removes the match.
        final CharacterisePolicy semicolon = CharacterisePolicy.parse("- transform t: replace /a;b/ with \"\"; "
                                                                      + "lowercase", DOC);
        assertThat(semicolon.problems()).isEmpty();
        assertThat(semicolon.apply("t", "Xa;bY")).isEqualTo("xy");
        assertThat(semicolon.text()).isEqualTo("transform t: replace /a;b/ with \"\"; lowercase");
    }

    @Test
    void byEventTypeGivesATypesRolesTheirFields() {
        final CharacterisePolicy policy = CharacterisePolicy.parse("""
                - by event type Search: object `search.query`, title page.title
                - by event type Process/Execute: process process.command_line, message process.args
                """, DOC);

        assertThat(policy.problems()).isEmpty();
        assertThat(policy.rolesOf("search")).isEqualTo(Map.of(CharacterisePolicy.OBJECT, "search.query",
                CharacterisePolicy.TITLE, "page.title"));
        assertThat(policy.rolesOf("Process/Execute")).isEqualTo(Map.of(CharacterisePolicy.APPLICATION,
                "process.command_line", CharacterisePolicy.TEXT, "process.args"));
        assertThat(policy.rolesOf("View")).isEmpty();
        assertThat(policy.typeFields()).containsExactly("search.query", "page.title", "process.command_line",
                "process.args");
        assertThat(policy.fields()).containsExactlyElementsOf(policy.typeFields());
    }

    @Test
    void aLineTheToolsCantReadIsLeftOutWithWhy() {
        final List<String> problems = CharacterisePolicy.unread("""
                - use:
                - keep: url.full
                - transform url.full: parse the url
                - transform url.full: mask tokens 2
                - transform url.full: cut middle 3
                - transform url.full: replace /(a+)+/ with x
                - transform url.full: replace /[a/ with x
                - transform url.full: replace /x*/ with y
                - transform : lowercase
                - by event type Search: colour search.query
                - by event type Search:
                not a bullet, so prose
                """);

        assertThat(problems).containsExactly(
                "'- use:' isn't '- <key>: <value>'",
                "'- keep: url.full' names no key the tools know (use, ignore, transform <field>, by event type "
                + "<type>)",
                "'- transform url.full: parse the url': 'parse the url' is no operation the tools know (query names "
                + "only, mask tokens [<n>], cut middle <n>, lowercase, replace /<regex>/ with <text>)",
                "'- transform url.full: mask tokens 2': 'mask tokens 2' needs a length from 8 to 1000",
                "'- transform url.full: cut middle 3': 'cut middle 3' needs a length from 10 to 10000",
                "'- transform url.full: replace /(a+)+/ with x': 'replace /(a+)+/ with x' repeats a group that "
                + "repeats itself (e.g. (a+)+), which can take very long",
                "'- transform url.full: replace /[a/ with x': 'replace /[a/ with x' has a regex that isn't one "
                + "(Unclosed character class)",
                "'- transform url.full: replace /x*/ with y': 'replace /x*/ with y' has a regex that matches nothing "
                + "at all, so it would add the text everywhere",
                "'- transform : lowercase' names no key the tools know (use, ignore, transform <field>, by event "
                + "type <type>)",
                "'- by event type Search: colour search.query': 'colour search.query' isn't '<role> <field>' (the "
                + "role one of application, title, object, text, action)",
                "'- by event type Search:' isn't '- <key>: <value>'");
    }

    @Test
    void aLineGivenTwiceIsSaidAndTheLastUsed() {
        final CharacterisePolicy policy = CharacterisePolicy.parse("""
                - transform url: lowercase
                - transform url: query names only
                """, DOC);

        assertThat(policy.problems()).containsExactly("'- transform url: query names only': url is transformed "
                                                      + "twice; the last line is used");
        assertThat(policy.apply("url", "A?b=C")).isEqualTo("A?b");
    }

    @Test
    void aSkillsLinesOverrideTheAgentsDocsAKindOfLineAtATime() {
        final CharacterisePolicy agents = CharacterisePolicy.parse("""
                - use: url.full, message
                - ignore: url.query
                - transform url.full: query names only
                - transform message: lowercase
                - by event type Search: object search.query
                """, DOC);
        final CharacterisePolicy skill = CharacterisePolicy.parse("""
                - use: url.full
                - transform message: cut middle 10
                - by event type search: title page.title
                """, SKILL);

        final CharacterisePolicy both = skill.over(agents);

        assertThat(both.use()).containsExactly("url.full");
        assertThat(both.ignore()).containsExactly("url.query");
        assertThat(both.transforms().get("url.full")).extracting(CharacterisePolicy.Operation::name)
                .containsExactly(CharacterisePolicy.QUERY_NAMES_ONLY);
        assertThat(both.transforms().get("message")).extracting(CharacterisePolicy.Operation::name)
                .containsExactly(CharacterisePolicy.CUT_MIDDLE);
        assertThat(both.rolesOf("Search")).isEqualTo(Map.of(CharacterisePolicy.TITLE, "page.title"));
        assertThat(both.from()).containsExactly(SKILL, DOC);
        assertThat(both.fromOf("url.query")).isEqualTo(DOC);
        assertThat(both.fromOf("url.full")).isEqualTo(SKILL);
        assertThat(both.text()).isEqualTo("use url.full; ignore url.query; transform url.full: query names only; "
                                          + "transform message: cut middle 10; event type search: title "
                                          + "page.title");
        // Over nothing it is itself; nothing over it is it.
        assertThat(skill.over(CharacterisePolicy.NONE)).isSameAs(skill);
        assertThat(CharacterisePolicy.NONE.over(agents).text()).isEqualTo(agents.text());
    }

    @Test
    void anIgnoreIsAUnionThatASkillCanAddToButNeverTakeFrom() {
        final CharacterisePolicy agents = CharacterisePolicy.parse("""
                - ignore: url.query
                """, DOC);
        final CharacterisePolicy skill = CharacterisePolicy.parse("""
                - use: url.full, url.query
                - ignore: message
                """, SKILL);

        final CharacterisePolicy both = skill.over(agents);

        // The doc's ignored field stays ignored though the skill uses it and ignores another.
        assertThat(both.ignore()).containsExactly("message", "url.query");
        assertThat(both.gives("url.query")).isFalse();
        assertThat(both.gives("message")).isFalse();
        assertThat(both.gives("url.full")).isTrue();
        assertThat(both.fromOf("url.query")).isEqualTo(DOC);
        assertThat(both.fromOf("message")).isEqualTo(SKILL);
        assertThat(both.text()).isEqualTo("use url.full, url.query; ignore message, url.query");

        // Between AGENTS docs too: the more specific doc's ignore adds to the general one's.
        final CharacterisePolicy specific = CharacterisePolicy.parse("- ignore: message", DOC + " below");
        assertThat(specific.over(agents).ignore()).containsExactly("message", "url.query");
        assertThat(specific.over(agents).fromOf("url.query")).isEqualTo(DOC);
    }

    @Test
    void transformedAppliesAFieldsOperationsWhateverItsUseOrIgnore() {
        final CharacterisePolicy agents = CharacterisePolicy.parse("""
                - transform http.method: replace /^CONNECT$/ with Visit
                """, DOC);
        final CharacterisePolicy skill = CharacterisePolicy.parse("""
                - ignore: http.method
                - transform EventDetail/Authenticate/Action: replace /^ScreenLock$/ with Lock screen
                """, SKILL);

        final CharacterisePolicy both = skill.over(agents);

        // What a label shows: the doc's transform under the skill's lines, though the field is never given.
        assertThat(both.transformed("http.method", "CONNECT")).isEqualTo("Visit");
        assertThat(both.apply("http.method", "CONNECT")).isNull();
        assertThat(both.transformed("EventDetail/Authenticate/Action", "ScreenLock")).isEqualTo("Lock screen");
        // No line for the field, no field, or no value: as it is.
        assertThat(both.transformed("url.full", "CONNECT")).isEqualTo("CONNECT");
        assertThat(both.transformed(null, "CONNECT")).isEqualTo("CONNECT");
        assertThat(both.transformed("http.method", null)).isNull();
        assertThat(CharacterisePolicy.NONE.transformed("http.method", "CONNECT")).isEqualTo("CONNECT");
    }

    @Test
    void anActionsEventsXmlPathIsItsElementsOrAnyElements() {
        assertThat(CharacterisePolicy.actionPath("Authenticate")).isEqualTo("EventDetail/Authenticate/Action");
        assertThat(CharacterisePolicy.actionPath(" ")).isNull();
        assertThat(CharacterisePolicy.actionPath(null)).isNull();
        assertThat(CharacterisePolicy.isActionPath("EventDetail/Authenticate/Action")).isTrue();
        assertThat(CharacterisePolicy.isActionPath(CharacterisePolicy.ANY_ACTION_PATH)).isTrue();
        assertThat(CharacterisePolicy.isActionPath("EventDetail/Authenticate/User/Id")).isFalse();
        assertThat(CharacterisePolicy.isActionPath("event.action")).isFalse();
        assertThat(CharacterisePolicy.isActionPath(null)).isFalse();
        // A transform line names either, as written.
        final CharacterisePolicy policy = CharacterisePolicy.parse("""
                - transform `EventDetail/*/Action`: lowercase
                """, DOC);
        assertThat(policy.problems()).isEmpty();
        assertThat(policy.transforms()).containsOnlyKeys(CharacterisePolicy.ANY_ACTION_PATH);
    }
}

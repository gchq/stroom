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

import stroom.ai.impl.tools.ToolRefusal;
import stroom.ai.impl.tools.sample.SourceTypeRows;
import stroom.ai.impl.tools.sample.SourceTypeScope;

import org.junit.jupiter.api.Test;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/// EventSource/System/Name per source type of a build's scope: told from a name and from each variant's, refused
/// where a source type is left out, another named, or the source types aren't told by exact values of a record's
/// field; the values mapped as the rows are tried, the first winning.
class TestSourceTypeSystemNames {

    private static final List<SourceTypeRows.Row> ROWS = List.of(
            new SourceTypeRows.Row("mail", SourceTypeRows.VALUE, "Exchange"),
            new SourceTypeRows.Row("chat", SourceTypeRows.VALUE, "Chat"),
            new SourceTypeRows.Row("files", SourceTypeRows.VALUE, "Files"),
            new SourceTypeRows.Row("chat", SourceTypeRows.VALUE, "Exchange"),
            new SourceTypeRows.Row("chat", SourceTypeRows.VALUE, "Calls"));

    @Test
    void namesKeyedByTheScopesSourceTypesAreEachSourceTypesOwn() {
        final SourceTypeScope scope = scope("Workload", ROWS);

        assertThat(SourceTypeSystemNames.of(Map.of("mail", "Mail", "chat", "Chat"), scope))
                .containsOnly(Map.entry("mail", "Mail"), Map.entry("chat", "Chat"));
        // One name, or each variant's: not this.
        assertThat(SourceTypeSystemNames.of("Acme", scope)).isEmpty();
        assertThat(SourceTypeSystemNames.of(Map.of("cef", "SecureGate"), scope)).isEmpty();
        assertThat(SourceTypeSystemNames.of(null, scope)).isEmpty();
        // Not a group of several source types.
        assertThat(SourceTypeSystemNames.of(Map.of("mail", "Mail"), new SourceTypeScope("b", "Workload", ROWS,
                List.of("mail")))).isEmpty();
        assertThat(SourceTypeSystemNames.of(Map.of("mail", "Mail", "chat", "Chat"), null)).isEmpty();
    }

    @Test
    void eachValueIsMappedToTheSourceTypeOfItsFirstRow() {
        final Map<String, String> names = new LinkedHashMap<>();
        names.put("mail", "Mail");
        names.put("chat", "Chat");

        // Exchange is mail's (its first row); files is outside the scope.
        assertThat(SourceTypeSystemNames.byValue(scope("Workload", ROWS), names))
                .containsExactly(Map.entry("Exchange", "Mail"), Map.entry("Chat", "Chat"),
                        Map.entry("Calls", "Chat"));
    }

    @Test
    void eachSourceTypesValueAsTheRecordsWriteItIsItsNameWhereTheyWriteThatElseItsFirst() {
        // Decided by the user 2026-12-16 (chat 229): offered in each source type's tab of its System/Name.
        // Exchange is mail's (its first row), so chat's first value of its own is Chat.
        assertThat(SourceTypeSystemNames.written(scope("Workload", ROWS))).containsEntry("mail", "Exchange")
                .containsEntry("chat", "Chat");
        final List<SourceTypeRows.Row> named = List.of(new SourceTypeRows.Row("db", SourceTypeRows.VALUE, "mysql"),
                new SourceTypeRows.Row("web", SourceTypeRows.VALUE, "www"),
                new SourceTypeRows.Row("web", SourceTypeRows.VALUE, " web "));
        assertThat(SourceTypeSystemNames.written(scope("source", named))).containsExactly(Map.entry("db", "mysql"),
                Map.entry("web", "web"));
    }

    @Test
    void aSourceTypeLeftOutOrAnotherNamedIsRefused() {
        final SourceTypeScope scope = scope("Workload", ROWS);

        assertThatThrownBy(() -> SourceTypeSystemNames.of(Map.of("mail", "Mail"), scope))
                .isInstanceOf(ToolRefusal.class).hasMessageContaining("no name for ['chat']");
        assertThatThrownBy(() -> SourceTypeSystemNames.of(Map.of("mail", "Mail", "chat", " "), scope))
                .isInstanceOf(ToolRefusal.class).hasMessageContaining("no name for ['chat']");
        assertThatThrownBy(() -> SourceTypeSystemNames.of(Map.of("mail", "Mail", "chat", "Chat", "files", "F"),
                scope)).isInstanceOf(ToolRefusal.class).hasMessageContaining("'files'")
                .hasMessageContaining("chat, mail");
    }

    @Test
    void sourceTypesNotToldByExactValuesOfARecordsFieldTakeOneName() {
        final Map<String, String> both = Map.of("mail", "Mail", "chat", "Chat");
        final List<SourceTypeRows.Row> pattern = List.of(new SourceTypeRows.Row("mail", SourceTypeRows.VALUE, "M"),
                new SourceTypeRows.Row("chat", SourceTypeRows.PATTERN, "^Ch"));

        assertThatThrownBy(() -> SourceTypeSystemNames.of(both, scope("Workload", pattern)))
                .isInstanceOf(ToolRefusal.class).hasMessageContaining("chat isn't told by exact values")
                .hasMessageContaining("one name");
        assertThatThrownBy(() -> SourceTypeSystemNames.of(both, scope("meta:Product", ROWS)))
                .isInstanceOf(ToolRefusal.class).hasMessageContaining("meta attribute");
        assertThatThrownBy(() -> SourceTypeSystemNames.of(both, scope("event>logger", ROWS)))
                .isInstanceOf(ToolRefusal.class).hasMessageContaining("held values");
        // Nor offered when unnamed; offered where they can be.
        assertThat(SourceTypeSystemNames.canNameEach(scope("Workload", pattern))).isFalse();
        assertThat(SourceTypeSystemNames.canNameEach(scope("Workload", ROWS))).isTrue();
    }

    @Test
    void namesTypedAsEachSourceTypesAreReadAndCheckedAgainstTheGroup() {
        // The EventSource form's group row (decided by the user 2026-12-12): one name, or `type=name, ...`.
        assertThat(SourceTypeSystemNames.typed("chat=Teams, mail=Exchange", scope("Workload", ROWS)))
                .hasValue(Map.of("chat", "Teams", "mail", "Exchange"));
        assertThat(SourceTypeSystemNames.typed("Microsoft 365", scope("Workload", ROWS))).isEmpty();
        // A name holding '=' among words that aren't pairs is one name.
        assertThat(SourceTypeSystemNames.typed("Acme, a=b", scope("Workload", ROWS))).isEmpty();
        assertThatThrownBy(() -> SourceTypeSystemNames.typed("chat=Teams", scope("Workload", ROWS)))
                .isInstanceOf(ToolRefusal.class).hasMessageContaining("no name for ['mail']");
        assertThatThrownBy(() -> SourceTypeSystemNames.typed("web=Shop, db=Store", scope("Workload", ROWS)))
                .isInstanceOf(ToolRefusal.class).hasMessageContaining("aren't the build's source types");
    }

    @Test
    void theNamesAreWrittenFromTheSourceTypeFieldInTheSystemNamesPlace() {
        final Map<String, Object> mapping = new LinkedHashMap<>();
        mapping.put("common", List.of(Map.of("path", "EventTime/TimeCreated", "field", "time"),
                Map.of("path", "EventSource/System/Name", "value", "Mail")));

        SourceTypeSystemNames.apply(mapping, scope("Workload", ROWS), Map.of("mail", "Mail", "chat", "Chat"));

        // Read clean: a padded value, or one with control characters, which the group's XSLT tells by its row, gets
        // its name too, and no control character goes into the Event.
        assertThat((List<?>) mapping.get("common")).hasSize(2).last().isEqualTo(Map.of("path",
                "EventSource/System/Name", "field", "Workload", "transform", "clean", "map", Map.of("Exchange",
                        "Mail", "Chat", "Chat", "Calls", "Chat")));
    }

    @Test
    void namesAndValuesAreTakenAsTheEventHoldsThemWithoutControlCharacters() {
        // A name typed with control characters (a tab, a bell, an ANSI colour code's escapes) goes into the Event
        // without them (user, 2026-11-22).
        final SourceTypeScope scope = scope("Workload", ROWS);
        assertThat(SourceTypeSystemNames.of(Map.of("mail", " Mail\u0007\t", "chat", "\u001b[1mChat\u001b[0m"),
                scope)).containsOnly(Map.entry("mail", "Mail"), Map.entry("chat", "[1mChat[0m"));
        // Only control characters: no name.
        assertThatThrownBy(() -> SourceTypeSystemNames.of(Map.of("mail", "Mail", "chat", "\u0007\u0000"), scope))
                .isInstanceOf(ToolRefusal.class).hasMessageContaining("no name for ['chat']");

        // A row's value keyed as the entry's clean transform reads the field: its control characters out, trimmed.
        final List<SourceTypeRows.Row> rows = List.of(
                new SourceTypeRows.Row("mail", SourceTypeRows.VALUE, "Ex\u0007change "),
                new SourceTypeRows.Row("chat", SourceTypeRows.VALUE, "Chat\t\u001b"));
        assertThat(SourceTypeSystemNames.byValue(scope("Workload", rows), Map.of("mail", "Mail", "chat", "Chat")))
                .containsExactly(Map.entry("Exchange", "Mail"), Map.entry("Chat", "Chat"));
        assertThat(SourceTypeSystemNames.key("\u001b[31m Pega  DB\u0007\t")).isEqualTo("[31m Pega DB");
    }

    private static SourceTypeScope scope(final String field, final List<SourceTypeRows.Row> rows) {
        return new SourceTypeScope("b", field, rows, List.of("mail", "chat"));
    }
}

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


package stroom.ai.impl.tools.workspace;

import stroom.ai.impl.workspace.WorkspaceException;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/// Tests [JsonLinesTable]: a JSON Lines file read as a table, a row a line or a row an exploded object.
class TestJsonLinesTable {

    @TempDir
    Path tempDir;

    @Test
    void aRowALineItsValuesFlattenedByTheirPaths() throws IOException {
        final Path file = file("""
                {"StreamId":"7","EventId":1,"host":{"name":"ws-1"},"tags":["a","b, c"],"to":[{"n":"bob"}]}
                {"StreamId":"7","EventId":2.0,"extra":true}
                """);

        final JsonLinesTable.Table table = JsonLinesTable.read(file, null, List.of(), 100);

        assertThat(table.columns()).containsExactly("StreamId", "EventId", "host.name", "tags", "to", "extra");
        assertThat(table.rows()).containsExactly(List.of("7", "1", "ws-1", "a, b\\, c", "[{\"n\":\"bob\"}]", ""),
                List.of("7", "2", "", "", "", "true"));
        assertThat(table.said()).isEqualTo("Read 2 JSON line(s) as 2 row(s).");
    }

    @Test
    void anExplodedObjectCarriesTheLinesValuesItsAncestorsAndItsLeavesAClashPrefixed() throws IOException {
        final Path file = file("""
                {"EventId":"1","name":"line","resources":[{"name":"r1","grants":[{"role":"admin","name":"g1"}]},\
                {"name":"r2","grants":{"role":"read","name":"g2"}}]}
                """);

        final JsonLinesTable.Table table = JsonLinesTable.read(file, "resources[*].grants[*]",
                List.of("resources[*].name", "name"), 100);

        // A single object where an array is expected is walked as one; the grant's own name prefixed by its array.
        assertThat(table.columns()).containsExactly("EventId", "name", "resources[*].name", "role", "grants.name");
        assertThat(table.rows()).containsExactly(List.of("1", "line", "r1", "admin", "g1"),
                List.of("1", "line", "r2", "read", "g2"));
    }

    @Test
    void theRowsAreCappedAndTheCutSaid() throws IOException {
        final Path file = file("""
                {"a":[{"v":1},{"v":2},{"v":3}]}
                {"a":[{"v":4}]}
                """);

        final JsonLinesTable.Table table = JsonLinesTable.read(file, "a[*]", List.of(), 2);

        assertThat(table.rows()).hasSize(2);
        assertThat(table.cut()).isTrue();
        assertThat(table.said()).contains("Only the first 2 rows were made");
        // Within the cap: not cut.
        assertThat(JsonLinesTable.read(file, "a[*]", List.of(), 4).cut()).isFalse();
    }

    @Test
    void anArrayTwoLevelsDownIsExplodedCarryingAncestorsFromEachLevelAndCappedInRows() throws IOException {
        // Sites hold resources, which hold grants: the grant's row carries its site's and its resource's fields.
        final Path file = file("""
                {"EventId":"1","sites":[{"site":"s1","resources":[{"name":"r1","grants":[{"user":"bob"},\
                {"user":"ann"}]},{"name":"r2","grants":[{"user":"ann"}]}]},{"site":"s2","resources":[{"name":"r3",\
                "grants":[{"user":"carol"}]}]}]}
                {"EventId":"2","sites":[{"site":"s3","resources":[{"name":"r4","grants":[{"user":"dan"}]}]}]}
                """);

        final JsonLinesTable.Table table = JsonLinesTable.read(file, "sites[*].resources[*].grants[*]",
                List.of("sites[*].site", "sites[*].resources[*].name"), 100);

        assertThat(table.columns()).containsExactly("EventId", "sites[*].site", "sites[*].resources[*].name",
                "user");
        assertThat(table.rows()).containsExactly(List.of("1", "s1", "r1", "bob"), List.of("1", "s1", "r1", "ann"),
                List.of("1", "s1", "r2", "ann"), List.of("1", "s2", "r3", "carol"), List.of("2", "s3", "r4", "dan"));
        assertThat(table.cut()).isFalse();

        // Capped in rows (objects at the inner level), the cut said.
        final JsonLinesTable.Table capped = JsonLinesTable.read(file, "sites[*].resources[*].grants[*]",
                List.of("sites[*].site"), 3);
        assertThat(capped.rows()).containsExactly(List.of("1", "s1", "bob"), List.of("1", "s1", "ann"),
                List.of("1", "s1", "ann"));
        assertThat(capped.cut()).isTrue();
        assertThat(capped.said()).contains("Only the first 3 rows were made");
    }

    @Test
    void aCarriedFieldOfSeveralValuesIsJoinedAsSplitReadsIt() throws IOException {
        final Path file = file("{\"names\":[\"x, y\",\"z\"],\"a\":[{\"v\":1}]}\n");

        final JsonLinesTable.Table table = JsonLinesTable.read(file, "a[*]", List.of("names[*]"), 10);

        assertThat(table.rows()).containsExactly(List.of("x\\, y, z", "1"));
        assertThat(JoinedValues.split(table.rows().getFirst().getFirst())).containsExactly("x, y", "z");
    }

    @Test
    void anArrayOfValuesExplodesToAValueColumn() throws IOException {
        final JsonLinesTable.Table table = JsonLinesTable.read(file("{\"id\":1,\"tags\":[\"x\",\"y\"]}\n"),
                "tags", List.of(), 10);

        assertThat(table.columns()).containsExactly("id", "value");
        assertThat(table.rows()).containsExactly(List.of("1", "x"), List.of("1", "y"));
    }

    @Test
    void aPathThatIsntOneIsRefused() {
        assertThatThrownBy(() -> JsonLinesTable.parse("a[0].b", "explode"))
                .isInstanceOf(WorkspaceException.class).hasMessageContaining("explode 'a[0].b' isn't a path");
        assertThatThrownBy(() -> JsonLinesTable.parse("a..b", "with")).isInstanceOf(WorkspaceException.class);
        assertThat(JsonLinesTable.parse("resources[*].grants", "explode")).containsExactly(
                new JsonLinesTable.Step("resources", true), new JsonLinesTable.Step("grants", false));
        assertThat(JsonLinesTable.isJsonLines("/outputs/a.NDJSON")).isTrue();
        assertThat(JsonLinesTable.isJsonLines("/outputs/a.json")).isFalse();
    }

    private Path file(final String content) throws IOException {
        final Path file = tempDir.resolve("table.jsonl");
        Files.writeString(file, content, StandardCharsets.UTF_8);
        return file;
    }
}

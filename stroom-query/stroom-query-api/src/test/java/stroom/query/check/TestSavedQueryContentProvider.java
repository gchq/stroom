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

package stroom.query.check;

import stroom.docref.DocRef;
import stroom.query.check.SavedQueryContent.Kind;

import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;

class TestSavedQueryContentProvider {

    /// Each document that reads gives its parts. One that throws is given as unreadable, with why, and those after
    /// it are still read. One read as null is left out. Nothing is saved, as no part changed.
    @Test
    void testRewriteDocs() {
        final DocRef good = new DocRef("Query", "1", "Good");
        final DocRef broken = new DocRef("Query", "2", "Broken");
        final DocRef noMessage = new DocRef("Query", "3", "No message");
        final DocRef missing = new DocRef("Query", "4", "Missing");
        final DocRef last = new DocRef("Query", "5", "Last");
        final List<SavedQueryContent> contents = new ArrayList<>();
        final List<String> saved = new ArrayList<>();

        SavedQueryContentProvider.rewriteDocs(List.of(good, broken, noMessage, missing, last),
                docRef -> switch (docRef.getName()) {
                    case "Broken" -> throw new RuntimeException("Bad JSON");
                    case "No message" -> throw new IllegalStateException();
                    case "Missing" -> null;
                    default -> "from x select " + docRef.getUuid();
                },
                SavedQueryContentProviderTestUtil::rewriteQuery,
                saved::add,
                content -> {
                    contents.add(content);
                    return content;
                });

        assertThat(contents).extracting(SavedQueryContent::doc)
                .containsExactly(good, broken, noMessage, last);
        assertThat(contents).extracting(SavedQueryContent::kind)
                .containsExactly(Kind.QUERY, Kind.UNREADABLE, Kind.UNREADABLE, Kind.QUERY);
        assertThat(contents).extracting(SavedQueryContent::text)
                .containsExactly("from x select 1", "Bad JSON", "IllegalStateException", "from x select 5");
        assertThat(saved).isEmpty();
    }

    /// A document whose part is changed is saved as changed, and one that can't be saved is given as unsaved, with
    /// why, and the rest are still saved.
    @Test
    void testRewriteDocsSaves() {
        final DocRef first = new DocRef("Query", "1", "First");
        final DocRef refused = new DocRef("Query", "2", "Refused");
        final DocRef last = new DocRef("Query", "3", "Last");
        final List<SavedQueryContent> contents = new ArrayList<>();
        final List<String> saved = new ArrayList<>();

        SavedQueryContentProvider.rewriteDocs(List.of(first, refused, last),
                docRef -> docRef.getName() + ": from x select y",
                SavedQueryContentProviderTestUtil::rewriteQuery,
                query -> {
                    if (query.startsWith("Refused")) {
                        throw new RuntimeException("Changed by someone else");
                    }
                    saved.add(query);
                },
                content -> {
                    contents.add(content);
                    return content.kind() == Kind.QUERY
                            ? content.withText(content.text().replace("select y", "select z"))
                            : content;
                });

        assertThat(saved).containsExactly("First: from x select z", "Last: from x select z");
        assertThat(contents).extracting(SavedQueryContent::kind)
                .containsExactly(Kind.QUERY, Kind.QUERY, Kind.UNSAVED, Kind.QUERY);
        assertThat(contents.get(2).doc()).isEqualTo(refused);
        assertThat(contents.get(2).text()).isEqualTo("Changed by someone else");
    }

    /// The parts of one thing that throw are given as unreadable, and nothing is saved.
    @Test
    void testRewriteOneUnreadable() {
        final DocRef docRef = new DocRef("ProcessorFilter", "1", "Filter 1");
        final List<SavedQueryContent> contents = new ArrayList<>();

        SavedQueryContentProvider.rewriteOne(docRef, () -> {
            throw new IllegalStateException("Broken");
        }, content -> {
            contents.add(content);
            return content;
        });

        assertThat(contents).containsExactly(SavedQueryContent.unreadable(docRef, "Broken"));
    }

    /// forEach gives every part and saves nothing.
    @Test
    void testForEach() {
        final List<String> saved = new ArrayList<>();
        final SavedQueryContentProvider provider = rewriter -> SavedQueryContentProvider.rewriteDocs(
                List.of(new DocRef("Query", "1", "One")),
                docRef -> "from x select y",
                SavedQueryContentProviderTestUtil::rewriteQuery,
                saved::add,
                rewriter);
        final List<SavedQueryContent> contents = new ArrayList<>();

        provider.forEach(contents::add);

        assertThat(contents).extracting(SavedQueryContent::text).containsExactly("from x select y");
        assertThat(saved).isEmpty();
    }
}

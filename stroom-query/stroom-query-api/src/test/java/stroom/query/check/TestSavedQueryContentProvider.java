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
    /// it are still read. One read as null is left out.
    @Test
    void testForEachDoc() {
        final DocRef good = new DocRef("Query", "1", "Good");
        final DocRef broken = new DocRef("Query", "2", "Broken");
        final DocRef noMessage = new DocRef("Query", "3", "No message");
        final DocRef missing = new DocRef("Query", "4", "Missing");
        final DocRef last = new DocRef("Query", "5", "Last");
        final List<SavedQueryContent> contents = new ArrayList<>();

        SavedQueryContentProvider.forEachDoc(List.of(good, broken, noMessage, missing, last),
                docRef -> switch (docRef.getName()) {
                    case "Broken" -> throw new RuntimeException("Bad JSON");
                    case "No message" -> throw new IllegalStateException();
                    case "Missing" -> null;
                    default -> "from x select " + docRef.getUuid();
                },
                (docRef, query) -> contents.add(SavedQueryContent.query(docRef, null, query)),
                contents::add);

        assertThat(contents).extracting(SavedQueryContent::doc)
                .containsExactly(good, broken, noMessage, last);
        assertThat(contents).extracting(SavedQueryContent::kind)
                .containsExactly(Kind.QUERY, Kind.UNREADABLE, Kind.UNREADABLE, Kind.QUERY);
        assertThat(contents).extracting(SavedQueryContent::text)
                .containsExactly("from x select 1", "Bad JSON", "IllegalStateException", "from x select 5");
    }
}

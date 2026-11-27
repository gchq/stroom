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

import stroom.docref.DocRef;
import stroom.documentation.shared.DocumentationDoc;

import org.junit.jupiter.api.Test;

import java.time.Instant;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.util.Optional;
import java.util.concurrent.atomic.AtomicInteger;

import static org.assertj.core.api.Assertions.assertThat;

/// A written exclusion named with who last edited its doc and when.
class TestWrittenEdits {

    private static final DocRef DOC = new DocRef(DocumentationDoc.TYPE, "agents-uuid", "AGENTS");
    private static final long EDITED = Instant.parse("2026-11-20T23:30:00Z").toEpochMilli();

    @Test
    void aLineIsNamedWithItsDocsLastEditorAndDateInTheUsersZoneEachDocReadOnce() {
        final AtomicInteger reads = new AtomicInteger();
        final WrittenEdits edits = new WrittenEdits(doc -> {
            reads.incrementAndGet();
            return Optional.of(new WrittenEdits.Edit("jdoe", EDITED));
        }, ZoneId.of("Australia/Sydney"));

        assertThat(edits.said("the AGENTS doc in /Feeds", DOC)).isEqualTo("the AGENTS doc in /Feeds, last edited by "
                                                                          + "jdoe on 2026-11-21");
        assertThat(edits.said("the AGENTS doc in /Feeds", DOC)).endsWith("on 2026-11-21");
        assertThat(reads).hasValue(1);
    }

    @Test
    void aDocNotKnownUnreadableOrWithNoEditRecordedIsSaidAsItCan() {
        final WrittenEdits unreadable = new WrittenEdits(doc -> Optional.empty(), ZoneOffset.UTC);
        final WrittenEdits failing = new WrittenEdits(doc -> {
            throw new IllegalStateException("gone");
        }, ZoneOffset.UTC);
        final WrittenEdits nullReader = new WrittenEdits(doc -> null, ZoneOffset.UTC);

        assertThat(unreadable.said("the skill 'x'", null)).isEqualTo("the skill 'x'");
        assertThat(unreadable.said("the skill 'x'", DOC)).isEqualTo("the skill 'x'");
        assertThat(failing.said("the skill 'x'", DOC)).isEqualTo("the skill 'x'");
        assertThat(nullReader.said("the skill 'x'", DOC)).isEqualTo("the skill 'x'");
        assertThat(new WrittenEdits.Edit(null, null).said(ZoneOffset.UTC)).isEqualTo("last edit not recorded");
        assertThat(new WrittenEdits.Edit(" ", EDITED).said(ZoneOffset.UTC)).isEqualTo("last edited on 2026-11-20");
        assertThat(new WrittenEdits.Edit("jdoe", null).said(ZoneOffset.UTC)).isEqualTo("last edited by jdoe");
    }
}

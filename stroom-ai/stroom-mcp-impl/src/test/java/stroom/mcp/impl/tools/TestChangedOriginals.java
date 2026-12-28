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

import stroom.ai.impl.tools.time.ToolTimeZone;
import stroom.docref.DocRef;

import org.junit.jupiter.api.Test;
import org.mockito.Mockito;

import java.time.Instant;
import java.time.ZoneId;
import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;

/// What a promotion's approval says of an original changed in production since its working copy was taken.
class TestChangedOriginals {

    private static final String BUILD = "acme";

    private final BuildRecords buildRecords = Mockito.mock(BuildRecords.class);
    private final DocumentWrites writes = Mockito.mock(DocumentWrites.class);

    @Test
    void whenTheOriginalWasChangedIsSaidInTheUsersZone() {
        Mockito.when(buildRecords.entry(BUILD, "copy")).thenReturn(Map.of(BuildRecords.COPY_OF_VERSION, "v1"));
        Mockito.when(writes.fields(new DocRef("XSLT", "prod"))).thenReturn(Map.of("version", "v2",
                "updateUser", "john.smith",
                "updateTimeMs", Instant.parse("2026-10-21T09:30:00Z").toEpochMilli()));
        final ChangedOriginals changed = new ChangedOriginals(buildRecords, writes);
        final List<PromotionLayout.Step> plan = List.of(new PromotionLayout.Step(Map.of("type", "XSLT", "uuid",
                "copy", "name", "ACME"), PromotionLayout.WRITE_BACK, "prod", null));

        assertThat(changed.said(BUILD, plan, "System/backups", new ToolTimeZone(ZoneId.of("Australia/Sydney"),
                ToolTimeZone.Source.PREFERENCE, null))).singleElement().asString()
                .startsWith("XSLT 'ACME' was changed in production by john.smith on 2026-10-21 20:30 "
                            + "Australia/Sydney since it was copied");
        assertThat(changed.said(BUILD, plan, "System/backups", ToolTimeZone.UTC)).singleElement().asString()
                .contains("on 2026-10-21 09:30 UTC since it was copied");
    }

    @Test
    void anOriginalAsItWasWhenCopiedIsSaidNothingOf() {
        Mockito.when(buildRecords.entry(BUILD, "copy")).thenReturn(Map.of(BuildRecords.COPY_OF_VERSION, "v1"));
        Mockito.when(writes.fields(new DocRef("Documentation", "prod"))).thenReturn(Map.of("version", "v1",
                "updateUser", "john.smith"));
        final ChangedOriginals changed = new ChangedOriginals(buildRecords, writes);

        assertThat(changed.said(BUILD, writeBack(), "System/backups", ToolTimeZone.UTC)).isEmpty();
    }

    @Test
    void aCopyWithNoRecordedVersionSaysItsOriginalCantBeChecked() {
        // Before, a copy whose record held no copied version was said nothing of, as if its original were unchanged.
        Mockito.when(buildRecords.entry(BUILD, "copy")).thenReturn(Map.of("copy_of", "prod"));
        final ChangedOriginals changed = new ChangedOriginals(buildRecords, writes);

        assertThat(changed.said(BUILD, writeBack(), "System/backups", ToolTimeZone.UTC)).containsExactly(
                "Documentation 'ACME notes' may have been changed in production since it was copied (the version it "
                + "was copied at wasn't recorded, so it can't be checked): it is overwritten, its earlier version "
                + "kept as a backup in System/backups ('ACME notes backup <date and time>')");
        Mockito.verifyNoInteractions(writes);
    }

    @Test
    void onlyWriteBacksAreChecked() {
        final ChangedOriginals changed = new ChangedOriginals(buildRecords, writes);
        final List<PromotionLayout.Step> plan = List.of(new PromotionLayout.Step(Map.of("type", "Documentation",
                "uuid", "new", "name", "New notes"), PromotionLayout.MOVE, "System/Feeds", null));

        assertThat(changed.said(BUILD, plan, "System/backups", ToolTimeZone.UTC)).isEmpty();
        Mockito.verifyNoInteractions(buildRecords, writes);
    }

    // A working copy of production Documentation 'ACME notes' written back over it.
    private static List<PromotionLayout.Step> writeBack() {
        return List.of(new PromotionLayout.Step(Map.of("type", "Documentation", "uuid", "copy", "name",
                "ACME notes"), PromotionLayout.WRITE_BACK, "prod", null));
    }
}

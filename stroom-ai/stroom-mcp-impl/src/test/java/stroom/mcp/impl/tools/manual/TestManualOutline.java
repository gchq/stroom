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

package stroom.mcp.impl.tools.manual;

import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.stream.Collectors;

import static org.assertj.core.api.Assertions.assertThat;

class TestManualOutline {

    private static final String MANUAL = """
            # Acme Gate 3: Administration and Audit Guide

            Published by Acme.

            ## 1. About this guide

            Read chapter 3 for the audit trail.

            ## 2. Audit field reference

            | Label | What it holds |
            | --- | --- |
            | Acting user | The account that did it. |

            ## 3. Gate management

            ### 3.1 Overview

            How gates work.

            ### 3.2 Audit events

            Each event below is written when it happens.

            #### 3.2.1 Gate opened (GATE_OPENED)

            Written when a gate is opened.

                {"op":"GATE_OPENED","user":"jo"}

            ## 4. Error messages

            | Code | Severity | Message |
            | --- | --- | --- |
            | E1001 | Error | Disk full |

            ## Appendix A. Glossary

            Gate: a door.
            """;

    @Test
    void theManualIsCutAtItsHeadingsEachSectionUnderItsHeadingPath() {
        final ManualOutline outline = ManualOutline.of(MANUAL);

        assertThat(outline.sections()).extracting(ManualSection::title).containsExactly(
                "Acme Gate 3: Administration and Audit Guide", "1. About this guide", "2. Audit field reference",
                "3. Gate management", "3.1 Overview", "3.2 Audit events", "3.2.1 Gate opened (GATE_OPENED)",
                "4. Error messages", "Appendix A. Glossary");
        assertThat(outline.sections()).extracting(ManualSection::id).startsWith("s1", "s2", "s3");
        assertThat(outline.sections().get(6).headingPath()).containsExactly(
                "Acme Gate 3: Administration and Audit Guide", "3. Gate management", "3.2 Audit events",
                "3.2.1 Gate opened (GATE_OPENED)");
        // Nothing lost or repeated: the sections together are the manual.
        assertThat(outline.sections().stream().map(outline::text).collect(Collectors.joining("\n")))
                .isEqualTo(MANUAL);
        assertThat(outline.sections()).allSatisfy(section -> assertThat(section.chars())
                .isEqualTo(outline.text(section).length()));
    }

    @Test
    void eachSectionsKindIsGuessedFromItsHeadingsAndTables() {
        final Map<String, SectionKind> kinds = ManualOutline.of(MANUAL).sections().stream()
                .collect(Collectors.toMap(ManualSection::title, ManualSection::kind));

        assertThat(kinds).containsEntry("2. Audit field reference", SectionKind.FIELD_REFERENCE)
                .containsEntry("3.2.1 Gate opened (GATE_OPENED)", SectionKind.EVENT_REFERENCE)
                .containsEntry("3.2 Audit events", SectionKind.OTHER)
                .containsEntry("4. Error messages", SectionKind.OTHER)
                .containsEntry("Appendix A. Glossary", SectionKind.GLOSSARY)
                .containsEntry("3.1 Overview", SectionKind.OTHER);
    }

    @Test
    void aTableOfMessagesOrAnEventsTitleOverCodesIsAnEventReference() {
        assertThat(ManualOutline.guess(List.of("5.1 Area A: Sign-in"), List.of("| Message | Class | Text |",
                "| --- | --- | --- |", "| QA01 | AU | User logged on |"))).isEqualTo(SectionKind.EVENT_REFERENCE);
        assertThat(ManualOutline.guess(List.of("Audit events"), List.of("gate.open, gate.close and gate.lock are "
                                                                         + "written."))).isEqualTo(
                SectionKind.EVENT_REFERENCE);
        assertThat(ManualOutline.guess(List.of("Message QA 12"), List.of("Text: Thing changed.")))
                .isEqualTo(SectionKind.EVENT_REFERENCE);
        assertThat(ManualOutline.guess(List.of("10. System log messages"), List.of("| Code | Severity |",
                "| --- | --- |", "| SL001 | Error |"))).isEqualTo(SectionKind.OTHER);
        assertThat(ManualOutline.guess(List.of("3. Audit record layout"), List.of("| Position | Field | What it "
                                                                                 + "holds |", "| --- | --- | --- |",
                "| 1 | Time | When |"))).isEqualTo(SectionKind.FIELD_REFERENCE);
        assertThat(ManualOutline.guess(List.of(), List.of("Some words."))).isEqualTo(SectionKind.OTHER);
    }

    @Test
    void anEventSectionsMessagesAreItsEventColumnsCellsOrTheCodeItsHeadingNames() {
        final ManualOutline outline = ManualOutline.of("""
                # Guide

                ## 5. Messages by area

                ### 5.1 Area QA: Vendor Master

                | Message | Class | Text |
                | --- | --- | --- |
                | `QA01` | Change | Vendor created |
                | QA02 | Display | Vendor shown |

                ## 6. Long texts

                ### 6.1 QA01: Vendor created

                Diagnosis: the key is in A.

                ## 7. Configuration

                Set the profile parameter.
                """);

        assertThat(outline.sections().stream()
                .collect(Collectors.toMap(section -> section.headingPath().getLast(), outline::messages)))
                .containsEntry("5.1 Area QA: Vendor Master", java.util.Set.of("QA01", "QA02"))
                .containsEntry("6.1 QA01: Vendor created", java.util.Set.of("QA01"))
                .containsEntry("7. Configuration", java.util.Set.of());
    }

    @Test
    void aHeadingsDottedCodeWithAnUnderscoredPartIsItsMessageWhole() {
        final ManualOutline outline = ManualOutline.of("""
                # Guide

                ## 21. Audit Export management

                ### 21.3.4 Audit Export approved (audit_export.approve)

                Written when an audit export is approved.

                ### 21.3.5 Session started (session.login)

                Written when a user signs in.

                ### 21.3.6 Export failed (EXPORT_FAILED)

                Written when an export fails.
                """);

        assertThat(outline.sections().stream()
                .collect(Collectors.toMap(section -> section.headingPath().getLast(), outline::messages)))
                .containsEntry("21.3.4 Audit Export approved (audit_export.approve)",
                        java.util.Set.of("audit_export.approve"))
                .containsEntry("21.3.5 Session started (session.login)", java.util.Set.of("session.login"))
                .containsEntry("21.3.6 Export failed (EXPORT_FAILED)", java.util.Set.of("EXPORT_FAILED"));
    }

    @Test
    void aYearAfterAProductsNameOrVersionIsNoEventCodeAndARealNumericIdStillIs() {
        final List<String> prose = List.of("Install it, then restart the service.");

        assertThat(ManualOutline.guess(List.of("2.4 On Windows Server 2025"), prose)).isEqualTo(SectionKind.OTHER);
        assertThat(ManualOutline.guess(List.of("Release 2019 notes"), prose)).isEqualTo(SectionKind.OTHER);
        assertThat(ManualOutline.guess(List.of("Upgrading from version 2021"), prose)).isEqualTo(SectionKind.OTHER);
        assertThat(ManualOutline.guess(List.of("Event 4625"), prose)).isEqualTo(SectionKind.EVENT_REFERENCE);
        assertThat(ManualOutline.guess(List.of("4625 An account failed to log on"), prose))
                .isEqualTo(SectionKind.EVENT_REFERENCE);
        assertThat(ManualOutline.guess(List.of("Event 2020 (licence renewed)"), prose))
                .isEqualTo(SectionKind.EVENT_REFERENCE);
    }

    @Test
    void theChaptersAreTheShallowestHeadingsThereAreSeveralOf() {
        final List<ManualOutline.Chapter> chapters = ManualOutline.of(MANUAL).chapters();

        // The document's one title isn't a chapter.
        assertThat(chapters).extracting(ManualOutline.Chapter::title).containsExactly("1. About this guide",
                "2. Audit field reference", "3. Gate management", "4. Error messages", "Appendix A. Glossary");
        final ManualOutline.Chapter gates = chapters.get(2);
        assertThat(gates.sections()).isEqualTo(4);
        assertThat(gates.eventSections()).isEqualTo(1);
        assertThat(gates.toJson()).containsEntry("id", "s4").containsEntry("kinds", Map.of("event_reference", 1,
                "other", 3));
    }

    @Test
    void aLongRunWithoutHeadingsIsCutAtABlankLineNearTheLimitNeverInsideATableOrExample() {
        final String paragraph = "word ".repeat(199) + "end";
        final StringBuilder sb = new StringBuilder("## Long chapter\n\n");
        for (int i = 0; i < 12; i++) {
            sb.append(paragraph).append("\n\n");
        }
        sb.append("| A | B |\n| --- | --- |\n");
        for (int i = 0; i < 300; i++) {
            sb.append("| row ").append(i).append(" | value of the row |\n");
        }
        sb.append("\n    example line 1\n\n    example line 2\n\nThe end.\n");
        final ManualOutline outline = ManualOutline.of(sb.toString());

        assertThat(outline.sections()).hasSizeGreaterThan(1).allSatisfy(section -> {
            assertThat(section.headingPath()).containsExactly("Long chapter");
            final String text = outline.text(section);
            // Each table and example whole in one section.
            assertThat(text.contains("| row 0 |")).isEqualTo(text.contains("| row 299 |"));
            assertThat(text.contains("example line 1")).isEqualTo(text.contains("example line 2"));
        });
        assertThat(outline.sections().getFirst().chars()).isBetween(ManualOutline.RUN_CHARS / 2,
                ManualOutline.RUN_CHARS);
        assertThat(outline.sections().stream().map(outline::text).collect(Collectors.joining("\n")))
                .isEqualTo(sb.toString());
        // Only a piece's first carries the heading as a chapter's start.
        assertThat(outline.chapters()).singleElement().satisfies(chapter -> assertThat(chapter.sections())
                .isEqualTo(outline.sections().size()));
    }

    @Test
    void aHeadingInsideAFencedBlockIsNotAHeading() {
        final ManualOutline outline = ManualOutline.of("## Events\n\n```\n# not a heading\n```\n\n## Fields\n");

        assertThat(outline.sections()).extracting(ManualSection::title).containsExactly("Events", "Fields");
    }

    @Test
    void aPlainTextManualIsCutAtItsNumberedHeadings() {
        final ManualOutline outline = ManualOutline.of("Acme guide\n\n1 Introduction\n\nSome text.\n\n"
                                                       + "1.1 Scope\n\nMore text.\n\n2 Audit events\n\n"
                                                       + "Codes A1, B2 and C3.\n");

        assertThat(outline.sections()).extracting(ManualSection::title).containsExactly("", "1 Introduction",
                "1.1 Scope", "2 Audit events");
        assertThat(outline.sections().get(2).headingPath()).containsExactly("1 Introduction", "1.1 Scope");
        assertThat(outline.sections().get(3).kind()).isEqualTo(SectionKind.EVENT_REFERENCE);
        assertThat(outline.chapters()).hasSize(2);
    }

    @Test
    void aSectionsOverlapStartsAtTheParagraphBeforeIt() {
        final ManualOutline outline = ManualOutline.of(MANUAL);
        final ManualSection opened = outline.sections().get(6);

        assertThat(MANUAL.lines().toList().get(outline.contextLine(opened)))
                .isEqualTo("Each event below is written when it happens.");
        assertThat(outline.contextLine(outline.sections().getFirst())).isZero();
    }

    @Test
    void theSameTextGivesTheSameOutlineAndAChangedSectionAnotherHash() {
        final ManualOutline outline = ManualOutline.of(MANUAL);
        final ManualOutline changed = ManualOutline.of(MANUAL.replace("Gate: a door.", "Gate: a barrier."));

        assertThat(ManualOutline.of(MANUAL).toJson()).isEqualTo(outline.toJson());
        assertThat(changed.sections().getLast().sha256()).isNotEqualTo(outline.sections().getLast().sha256());
        assertThat(changed.sections().getFirst().sha256()).isEqualTo(outline.sections().getFirst().sha256());
        assertThat(outline.countsByKind()).containsEntry(SectionKind.EVENT_REFERENCE, 1)
                .containsEntry(SectionKind.GLOSSARY, 1);
    }
}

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

import stroom.ai.impl.tools.sample.SourceTypeFields;
import stroom.ai.impl.tools.sample.SourceTypeHeaders;

import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;

class TestSourceFieldForm {

    private static final String READ = "the first records of 5 streams spread over the build's sample (2,000 records)";

    // Chat 235 (2026-12-17): the form's message was about 900 characters, its option about 130; the detail moved to
    // a table before a short form.
    @Test
    void theAzureAuditCandidateIsARowOfTheTableAndAShortOptionAndMessage() {
        final SourceTypeFields.Candidate workload = workload();
        final SourceValueCounts.Counted counted = new SourceValueCounts.Counted(List.of(workload), 2_000, 5, 5);

        final String table = SourceFieldForm.table(List.of(workload), counted, azureRecords(), READ, false, true);

        assertThat(table.lines().toList()).containsExactly(
                "| Field | Values (share of 2,000 records) | Told apart by |",
                "| --- | --- | --- |",
                "| Workload | SharePoint 32%, ExchangeOnline 29%, AzureActiveDirectory 20%, MicrosoftTeams 11%, "
                + "+1 more | ObjectId, SiteUrl only in SharePoint, OneDrive; MailboxGuid only in ExchangeOnline |",
                "",
                "Read from " + READ + " so far.",
                "An indication only: every value found is put to you before the source types are recorded.");
        assertThat(SourceFieldForm.option(workload)).isEqualTo("Workload (5 values)");
        assertThat(SourceFieldForm.message("AZURE-AUDIT")).isEqualTo("Feed 'AZURE-AUDIT' looks like it mixes several "
                                                                    + "sources. Which field in the table above says "
                                                                    + "which source each record came from?");
        assertThat(SourceFieldForm.message("AZURE-AUDIT")).hasSizeLessThan(150);
    }

    @Test
    void underTheTableItSaysMoreMayBeReadOrWhatFollowsTheAnswerWhereTheValuesAreNoIndication() {
        final SourceTypeFields.Candidate workload = workload();
        final SourceValueCounts.Counted counted = new SourceValueCounts.Counted(List.of(workload), 2_000, 5, 5);

        assertThat(SourceFieldForm.table(List.of(workload), counted, List.of(), READ, true, false))
                .endsWith("You can ask for more streams or records to be read before answering.")
                .doesNotContain("An indication only");
        assertThat(SourceFieldForm.table(List.of(workload), counted, List.of(), READ, false, false))
                .endsWith("Once confirmed, each source type is profiled, and you choose the ones this build covers.");
    }

    @Test
    void streamsLeftUnreadForTheCallsTimeAreSaidAndNothingTellingTheValuesApartIsSaidPlainly() {
        final SourceTypeFields.Candidate candidate = candidate("source", counts("a", 30, "b", 10));

        final String table = SourceFieldForm.table(List.of(candidate),
                new SourceValueCounts.Counted(List.of(candidate), 40, 1, 5), List.of(), READ, false, true);

        assertThat(table).contains("| source | a 75%, b 25% | Only their messages' wording |",
                "Only 1 of 5 streams were read in time, so there may be more values.");
    }

    @Test
    void aCellsPipesAreEscapedAndManyValuesCutShort() {
        final SourceTypeFields.Candidate candidate = candidate("app", counts("x|1", 5, "x2", 4, "x3", 3, "x4", 2,
                "x5", 1, "x6", 1));

        final String table = SourceFieldForm.table(List.of(candidate),
                new SourceValueCounts.Counted(List.of(candidate), 16, 1, 1), List.of(), READ, false, false);

        assertThat(table).contains("| app | x\\|1 31%, x2 25%, x3 19%, x4 13%, +2 more |");
        assertThat(SourceFieldForm.option(candidate)).isEqualTo("app (6 values)");
    }

    @Test
    void aHeldReadingsValuesSayTheFormatsItReadsAndItsRecordsWithNoValue() {
        final SourceTypeFields.Candidate held = new SourceTypeFields.Candidate("event>logger_name",
                List.of("com.x.Auth", "com.x.Db"), counts("com.x.Auth", 1_200, "com.x.Db", 300), 1_500, 0.9, true,
                counts("xml", 300, "json", 1_200), 40);

        final String table = SourceFieldForm.table(List.of(held),
                new SourceValueCounts.Counted(List.of(held), 1_540, 1, 1), List.of(), READ, false, false);

        assertThat(table).contains("| event>logger_name | com.x.Auth 78%, com.x.Db 19%; read inside a held field "
                                   + "(json 1,200, xml 300); 40 records with no value |");
        assertThat(SourceFieldForm.option(held)).isEqualTo("event>logger_name (2 values)");
    }

    @Test
    void aPartsHeaderIsARowOfItsValuesPartsAndWhatTheyHold() {
        // Decided by the user 2026-12-18: a header offered where each value's parts share one record format.
        final Map<String, Integer> parts = counts("firewall", 6, "dns", 4);
        final Map<String, List<String>> formats = new LinkedHashMap<>();
        formats.put("firewall", List.of("cef"));
        formats.put("dns", List.of("key=value"));
        final SourceTypeHeaders.Header header = new SourceTypeHeaders.Header("LogType", parts, formats, 10);
        final SourceTypeFields.Candidate workload = workload();
        final SourceValueCounts.Counted counted = new SourceValueCounts.Counted(List.of(workload), 2_000, 5, 5);

        final String table = SourceFieldForm.table(List.of(workload, header.candidate()), counted, List.of(), READ,
                false, false, Map.of(header.field(), header));

        assertThat(table).contains("| meta:LogType | firewall 6 parts, dns 4 parts | Parts with LogType = firewall: "
                                   + "all cef; = dns: all key=value |", "| Workload | SharePoint 32%");
        assertThat(SourceFieldForm.option(header.candidate())).isEqualTo("meta:LogType (2 values)");
    }

    private static SourceTypeFields.Candidate workload() {
        return candidate("Workload", counts("SharePoint", 640, "ExchangeOnline", 580, "AzureActiveDirectory", 400,
                "MicrosoftTeams", 220, "OneDrive", 160));
    }

    // Each workload's records, SharePoint's and OneDrive's with fields of their own, ExchangeOnline's with another.
    private static List<Map<String, Object>> azureRecords() {
        final List<Map<String, Object>> records = new ArrayList<>();
        workload().counts().forEach((value, count) -> {
            for (int i = 0; i < count / 20; i++) {
                final Map<String, Object> record = new LinkedHashMap<>();
                record.put("Workload", value);
                record.put("Operation", "op" + i % 3);
                if (value.equals("SharePoint") || value.equals("OneDrive")) {
                    record.put("SiteUrl", "https://x/" + i);
                    record.put("ObjectId", "o" + i);
                } else if (value.equals("ExchangeOnline")) {
                    record.put("MailboxGuid", "g" + i);
                }
                records.add(record);
            }
        });
        return records;
    }

    private static SourceTypeFields.Candidate candidate(final String field, final Map<String, Integer> counts) {
        return new SourceTypeFields.Candidate(field, List.copyOf(counts.keySet()), counts,
                counts.values().stream().mapToInt(Integer::intValue).sum(), 0.9, true);
    }

    private static Map<String, Integer> counts(final Object... valuesAndCounts) {
        final Map<String, Integer> counts = new LinkedHashMap<>();
        for (int i = 0; i < valuesAndCounts.length; i += 2) {
            counts.put((String) valuesAndCounts[i], (Integer) valuesAndCounts[i + 1]);
        }
        return counts;
    }
}

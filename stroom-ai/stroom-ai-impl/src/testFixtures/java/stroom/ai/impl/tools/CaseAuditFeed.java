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

package stroom.ai.impl.tools;

import stroom.ai.impl.tools.sample.ToolJson;

import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Random;

/// Synthetic records shaped like a case management platform's log4j JSON seen in external testing (2026-12-09): JSON
/// lines, each record's `event` a JSON string naming its logger (`logger_name`, some 100 Java class paths on a long
/// tail), its appender (`appender_ref`, six) and its `message`, free text. What a case audit logger records (who
/// viewed or created which case) is only in its message, as colon pairs after a phrase: `Case is Viewed:
/// ViewedBy:a@b, CaseID:T-1, CaseType:x, Author's ID:y`; nothing structured says the action.
///
/// One stream of 20,000 records. The case audit loggers are rare at its start and common further in (users working
/// through cases later in the day): a record or two of each in its first 5,000 records, the rest past them. The
/// records are the same each time.
public final class CaseAuditFeed {

    /// The records in the stream: some 8 MB, four times what a survey or catalogue reads of a stream by default
    /// (`ai.sampling.maxCharsPerStream`, 2,000,000 characters, some 5,000 of these records).
    public static final int STREAM_RECORDS = 20_000;
    /// The records at the stream's start the case audit loggers are rare in (one or two each): about what a stream's
    /// sample holds.
    public static final int QUIET_START = 5_000;
    // The records each tail logger writes one to three of.
    private static final int TAIL_BLOCK = 5_000;
    /// The case audit logger whose records view a case.
    public static final String VIEW = auditLogger("RecordViewToAuditLog");
    /// The case audit loggers, by the action their message's phrase names, with their records over the feed.
    public static final Map<String, Integer> AUDIT_TOTALS = auditTotals();
    /// The action each case audit logger's message names (`Case is <action>:`), by logger.
    public static final Map<String, String> AUDIT_ACTIONS = auditActions();
    /// The dominant operational loggers, and their share of the records not otherwise given (in percent).
    public static final Map<String, Integer> DOMINANT = dominant();
    /// The appenders: the case audit loggers write to the first; the others spread over the rest.
    public static final List<String> APPENDERS = List.of("AUDIT", "PEGA", "SERVICES", "ALERT", "SECURITY",
            "PERFORMANCE");
    /// The long tail of other loggers, each writing one to three records in each 5,000.
    public static final List<String> TAIL = tail();

    private static final List<String> USERS = List.of("test.user@example.com.au", "anne.smith@example.com.au",
            "bob.jones@example.com.au", "carol.ng@example.com.au");
    private static final List<String> CASE_TYPES = List.of("TestEvent", "Complaint", "Enquiry", "Referral");
    private static final List<String> THREADS = List.of("PRPCWorkManager : 3", "http-nio-8443-exec-12",
            "Batch-Agent-7", "PegaRULES-MasterAgent");

    private CaseAuditFeed() {
        // Static only.
    }

    /// @return The stream's text, JSON lines.
    public static String stream() {
        final StringBuilder text = new StringBuilder();
        final List<String> loggers = loggers();
        for (int i = 0; i < loggers.size(); i++) {
            text.append(ToolJson.dumps(record(i, loggers.get(i)))).append('\n');
        }
        return text.toString();
    }

    /// @return Each of the stream's records' loggers, in order.
    public static List<String> loggers() {
        final Random random = new Random(20261209L);
        final String[] slots = new String[STREAM_RECORDS];
        // Each case audit logger: one record (two for the commonest) at the quiet start, the rest in bursts past it.
        final List<Integer> late = new ArrayList<>();
        for (int i = QUIET_START; i < STREAM_RECORDS; i++) {
            late.add(i);
        }
        Collections.shuffle(late, random);
        int lateAt = 0;
        int auditNumber = 0;
        for (final Map.Entry<String, Integer> audit : AUDIT_TOTALS.entrySet()) {
            final int total = audit.getValue();
            final int early = Math.min(total, auditNumber == 0
                    ? 2
                    : 1);
            for (int e = 0; e < early; e++) {
                slots[300 + auditNumber * 571 + e * 2_003] = audit.getKey();
            }
            for (int l = early; l < total; l++) {
                while (slots[late.get(lateAt)] != null) {
                    lateAt++;
                }
                slots[late.get(lateAt++)] = audit.getKey();
            }
            auditNumber++;
        }
        // The tail: each logger one to three records in each block of the stream, anywhere in it.
        for (int block = 0; block < STREAM_RECORDS; block += TAIL_BLOCK) {
            for (final String logger : TAIL) {
                final int records = 1 + random.nextInt(3);
                for (int r = 0; r < records; r++) {
                    int at = block + random.nextInt(TAIL_BLOCK);
                    while (slots[at] != null) {
                        at = (at + 1) % STREAM_RECORDS;
                    }
                    slots[at] = logger;
                }
            }
        }
        // The rest, the dominant loggers by their shares.
        final List<String> weighted = new ArrayList<>();
        DOMINANT.forEach((logger, share) -> {
            for (int s = 0; s < share; s++) {
                weighted.add(logger);
            }
        });
        for (int i = 0; i < STREAM_RECORDS; i++) {
            if (slots[i] == null) {
                slots[i] = weighted.get(random.nextInt(weighted.size()));
            }
        }
        return List.of(slots);
    }

    /// @param logger A logger.
    /// @param first  The records at the stream's start counted.
    /// @return The records it writes in the stream's first records.
    public static long recordsAtStart(final String logger, final int first) {
        return loggers().subList(0, Math.min(first, STREAM_RECORDS)).stream()
                .filter(logger::equals)
                .count();
    }

    /// @param action   The action its phrase names (`Viewed`).
    /// @param user     Who did it.
    /// @param caseId   The case.
    /// @param caseType The case's type.
    /// @param author   The author's id.
    /// @return A case audit message: `Case is Viewed: ViewedBy:user, CaseID:T-1, CaseType:x, Author's ID:y`.
    public static String auditMessage(final String action,
                                      final String user,
                                      final String caseId,
                                      final String caseType,
                                      final String author) {
        return "Case is " + action + ": " + action + "By:" + user + ", CaseID:" + caseId + ", CaseType:" + caseType
               + ", Author's ID:" + author;
    }

    private static Map<String, Object> record(final int i, final String logger) {
        final String time = "2026-12-01T%02d:%02d:%02d.%03dZ".formatted(8 + i / 3600 % 10, i / 60 % 60, i % 60,
                i * 7 % 1000);
        final Map<String, Object> event = new LinkedHashMap<>();
        event.put("timestamp", time);
        event.put("level", logger.startsWith("Rule_Obj_Activity")
                ? "INFO"
                : i % 23 == 0
                        ? "WARN"
                        : "INFO");
        event.put("thread_name", THREADS.get(i % THREADS.size()));
        event.put("logger_name", logger);
        event.put("appender_ref", appenderOf(logger));
        event.put("message", messageOf(logger, i));
        event.put("source_host", "pega-app0" + (i % 3 + 1));
        final Map<String, Object> record = new LinkedHashMap<>();
        record.put("@timestamp", time);
        record.put("host", "shipper0" + (i % 2 + 1));
        record.put("event", ToolJson.dumps(event));
        return record;
    }

    private static String appenderOf(final String logger) {
        if (AUDIT_TOTALS.containsKey(logger)) {
            return APPENDERS.getFirst();
        }
        return APPENDERS.get(1 + Math.floorMod(logger.hashCode(), APPENDERS.size() - 1));
    }

    private static String messageOf(final String logger, final int i) {
        final String action = AUDIT_ACTIONS.get(logger);
        if (action != null) {
            return auditMessage(action, USERS.get(i % USERS.size()), "T-" + (3_366_000 + i),
                    CASE_TYPES.get(i % CASE_TYPES.size()), "ABC" + (100 + i % 37));
        }
        return switch (Math.floorMod(logger.hashCode() + i, 4)) {
            case 0 -> "Requestor pool resized to " + (10 + i % 40) + " after load check";
            case 1 -> "Activity completed in " + (5 + i % 900) + " ms for requestor H" + (1000 + i % 77);
            case 2 -> "Connection to datasource pegadata reused, " + (i % 30) + " idle";
            default -> "Agent run finished: " + (i % 12) + " items processed";
        };
    }

    private static String auditLogger(final String activity) {
        return "Rule_Obj_Activity." + activity + "._baseclass.Action";
    }

    private static Map<String, Integer> auditTotals() {
        final Map<String, Integer> out = new LinkedHashMap<>();
        out.put(VIEW, 117);
        out.put(auditLogger("RecordCreateToAuditLog"), 48);
        out.put(auditLogger("RecordUpdateToAuditLog"), 30);
        out.put(auditLogger("RecordAssignToAuditLog"), 12);
        out.put(auditLogger("RecordResolveToAuditLog"), 8);
        out.put(auditLogger("RecordReopenToAuditLog"), 4);
        return Collections.unmodifiableMap(out);
    }

    private static Map<String, String> auditActions() {
        final Map<String, String> out = new LinkedHashMap<>();
        final List<String> actions = List.of("Viewed", "Created", "Updated", "Assigned", "Resolved", "Reopened");
        int at = 0;
        for (final String logger : auditTotals().keySet()) {
            out.put(logger, actions.get(at++));
        }
        return Collections.unmodifiableMap(out);
    }

    private static Map<String, Integer> dominant() {
        final Map<String, Integer> out = new LinkedHashMap<>();
        out.put("com.pega.pegarules.session.internal.mgmt.Executable", 50);
        out.put("com.pega.pegarules.data.internal.access.DatabaseImpl", 25);
        out.put("com.pega.pegarules.session.internal.async.agent.QueueProcessor", 15);
        out.put("com.pega.pegarules.web.impl.WebStandardImpl", 10);
        return Collections.unmodifiableMap(out);
    }

    // Ninety other loggers: services, activities and data pages.
    private static List<String> tail() {
        final List<String> out = new ArrayList<>();
        final List<String> areas = List.of("services.rest", "services.soap", "integration.connect", "data.paging",
                "session.internal.authorization", "decision.engine");
        for (int i = 0; i < 60; i++) {
            out.add("com.pega.pegarules." + areas.get(i % areas.size()) + ".Handler" + (char) ('A' + i % 26)
                    + (i / 26));
        }
        for (int i = 0; i < 30; i++) {
            out.add("Rule_Obj_Activity.Step" + (char) ('A' + i % 26) + (i / 26) + "._baseclass.Action");
        }
        return Collections.unmodifiableList(out);
    }
}

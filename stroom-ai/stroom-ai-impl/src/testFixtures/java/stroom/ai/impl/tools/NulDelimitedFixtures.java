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

/// Audit lines of 15 NUL-separated fields and no header (an ERP audit feed's shape, seen 2026-12-04): date, time,
/// instance, client, user, terminal, transaction, program, message id, audit class, severity, terminal address,
/// process id, parameter and message text, the messages holding commas, quotes and " - ". A stream's first part
/// may hold only a record or two, whose message is an odd one.
public final class NulDelimitedFixtures {

    /// The odd message of a short first part.
    public static final String ODD_MESSAGE = "User USER9, logged on - terminal WS-9, a, b, c - \"quoted, text\" - end";

    private static final String NUL = "\u0000";
    private static final String[][] KINDS = {
            {"AU1", "Logon", "Logon successful (type=A, method=A)"},
            {"AU2", "Logon", "Logon failed (reason=1, type=A) - user locked, \"try later\""},
            {"AU3", "Transaction start", "Transaction %s started, by 'dialog' user"},
            {"AUK", "RFC call", "Successful RFC call %s (function group = SRFC), dest=NONE"},
            {"AUW", "Report start", "Report RS_%s started - variant \"DEFAULT\", 3 lines"}};
    private static final String[] TCODES = {"SE16", "SU01", "SM59", "SE38", "PFCG", "VA01"};

    private NulDelimitedFixtures() {
        // Static only.
    }

    /// @param part    The part's index in its stream.
    /// @param records How many records it holds.
    /// @param odd     True for records whose message is [#ODD_MESSAGE].
    /// @return The part's text, each record a line ending in a new line.
    public static String part(final int part, final int records, final boolean odd) {
        final StringBuilder text = new StringBuilder();
        for (int record = 0; record < records; record++) {
            final String[] kind = KINDS[(record * 7 + part) % KINDS.length];
            final String tcode = TCODES[(record + part) % TCODES.length];
            final String message = odd
                    ? ODD_MESSAGE
                    : kind[2].formatted(tcode);
            text.append(String.join(NUL, "202612%02d".formatted(1 + part % 28),
                    "%02d%02d%02d".formatted((record / 3600) % 24, (record / 60) % 60, record % 60),
                    "sapprd%02d_PRD_00".formatted(part % 4), "%03d".formatted(100 + record % 3),
                    "USER%04d".formatted(record % 500), "WS-%04d".formatted(record % 900), tcode, "SAPL" + tcode,
                    kind[0], kind[1], record % 5 == 0
                            ? "High"
                            : "Medium", "10.1.%d.%d".formatted(part, record % 250),
                    Integer.toString(20000 + record), tcode + "&&" + part, message)).append('\n');
        }
        return text.toString();
    }
}

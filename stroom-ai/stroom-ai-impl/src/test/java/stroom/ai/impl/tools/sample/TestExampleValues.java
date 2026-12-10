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

package stroom.ai.impl.tools.sample;

import org.junit.jupiter.api.Test;

import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;

class TestExampleValues {

    private static final String PROSE = "The vendor says the invoice was paid on the third, but our ledger shows it "
                                        + "still outstanding.";

    @Test
    void aLongFreeTextValueIsCutAndTheRestOfTheRecordKeptAsWritten() {
        final String text = "{\"Operation\":  \"Send\", \"n\": 2.10, \"Body\": " + ToolJson.dumps(PROSE) + "}";

        final ExampleValues.Cut cut = ExampleValues.cut(text);

        assertThat(cut.values()).isEqualTo(1);
        assertThat(cut.text()).isEqualTo("{\"Operation\":  \"Send\", \"n\": 2.10, \"Body\": \"The vendor says the "
                                         + "invo… [cut from " + PROSE.length() + " characters]\"}");
        assertThat(ToolJson.loads(cut.text())).isInstanceOf(Map.class);
        // Cut once: what is left is no long free text.
        assertThat(ExampleValues.cut(cut.text())).isEqualTo(new ExampleValues.Cut(cut.text(), 0));
    }

    @Test
    void aMailBodyHoldingAFewPairsIsProseAndCut() {
        final String body = "G'day Sam,\r\n\r\nCAB approved the change for Saturday night. Rollback plan: section 4."
                            + "\r\n\r\nQuick reminder: passwords must not be sent by email, even internally.";

        assertThat(ExampleValues.freeText(body)).isTrue();
        assertThat(ExampleValues.cut("{\"Content\": " + ToolJson.dumps(body) + "}").values()).isEqualTo(1);
    }

    @Test
    void structuredDataAStringHoldsIsKeptWhole() {
        assertThat(ExampleValues.freeText("{\"logger_name\": \"com.example.Service\", \"note\": \"a b c d e f g h i j "
                                          + "k l m n o p\"}")).isFalse();
        assertThat(ExampleValues.freeText("user=alice action=login result=ok src=10.0.0.1 dst=10.0.0.2 "
                                          + "port=22 proto=tcp")).isFalse();
        assertThat(ExampleValues.freeText("<Event><System><EventID>4624</EventID><Computer>host.example</Computer>"
                                          + "<Channel>Security</Channel></System></Event>")).isFalse();
        assertThat(ExampleValues.freeText("<38>1 2026-09-28T13:04:55.000Z bastion sshd 820 - - Accepted password "
                                          + "for grace from 192.0.2.45 port 50410 ssh2")).isFalse();
        // Markup that is mostly words is a message body.
        assertThat(ExampleValues.freeText("<div><p>" + PROSE + "</p></div>")).isTrue();
    }

    @Test
    void shortValuesCodesKeysAndOtherRecordsAreLeftAsTheyAre() {
        assertThat(ExampleValues.freeText("a short note of six words")).isFalse();
        assertThat(ExampleValues.freeText("x".repeat(200))).isFalse();
        assertThat(ExampleValues.freeText(null)).isFalse();
        final String key = "{" + ToolJson.dumps(PROSE) + ": 1}";
        assertThat(ExampleValues.cut(key)).isEqualTo(new ExampleValues.Cut(key, 0));
        assertThat(ExampleValues.cut("2026-10-01 " + PROSE).values()).isZero();
        assertThat(ExampleValues.cut("{\"a\": " + ToolJson.dumps(PROSE)).values()).isZero();
        assertThat(ExampleValues.cut(null)).isEqualTo(new ExampleValues.Cut(null, 0));
    }
}

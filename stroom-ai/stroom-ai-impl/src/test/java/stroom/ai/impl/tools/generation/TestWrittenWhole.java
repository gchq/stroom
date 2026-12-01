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

package stroom.ai.impl.tools.generation;

import org.junit.jupiter.api.Test;

import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;

/// The warning of a text written whole beside parts of it read out (decided by the user 2026-12-01). Seen in chat
/// (user note 3): once the agent read a message's JSON keys out with extract, the message was still written whole
/// to Description, and nothing said so.
class TestWrittenWhole {

    private static List<String> warnings(final String mapping) {
        final XsltGenerator.Generated generated = XsltGenerator.generate(TranslationMapping.fromJson(
                GenerationFixtures.json(mapping)), GenerationFixtures.SCHEMA, "4.1.0");
        assertThat(generated.ok()).as(String.valueOf(generated.problems())).isTrue();
        return generated.warnings().stream().filter(warning -> warning.contains(" whole (")).toList();
    }

    private static String mapping(final String extract, final String jsonFields, final String common) {
        return """
                {"input": "json", "json_fields": %s,
                 "extract": %s,
                 "common": [{"path": "EventTime/TimeCreated", "field": "time"},
                            {"path": "EventSource/System/Name", "value": "Gateway"},
                            {"path": "EventSource/System/Environment", "value": "Test"},
                            {"path": "EventSource/Generator", "value": "Gateway"},
                            {"path": "EventSource/Device/HostName", "field": "host"}%s],
                 "events": [{"name": "other", "fields": [{"path": "EventDetail/TypeId", "value": "Session"},
                            {"path": "EventDetail/Unknown/Data", "data_name": "x", "field": "host"}]}]}"""
                .formatted(jsonFields, extract, common);
    }

    @Test
    void aMessageWrittenWholeBesideTheKeysReadOutOfItIsWarnedOfOnce() {
        final List<String> warnings = warnings(mapping("""
                [{"field": "message", "regex": "\\"user\\":\\"([^\\"]+)\\".*\\"src\\":\\"([^\\"]+)\\"",
                  "names": ["msg_user", "msg_src"]}]""", "[]", """
                , {"path": "EventSource/User/Id", "field": "msg_user"},
                  {"path": "EventSource/Client/IPAddress", "field": "msg_src"},
                  {"path": "EventDetail/Description", "field": "message"}"""));
        assertThat(warnings).singleElement().satisfies(warning -> assertThat(warning)
                .startsWith("[common] writes 'message' whole (EventDetail/Description) beside 2 of its parts")
                .contains("msg_user", "msg_src"));
    }

    @Test
    void theKeysOfJsonReadOutOfATextAreItsPartsToo() {
        final List<String> warnings = warnings(mapping("""
                [{"field": "message", "regex": "^(.*?)\\\\s*(\\\\{.*\\\\})\\\\s*$", "flags": "s",
                  "names": ["", "message.json"]}]""", "[\"message.json\"]", """
                , {"path": "EventSource/User/Id", "field": "message.json.user"},
                  {"path": "EventSource/Client/IPAddress", "field": "message.json.src"},
                  {"path": "EventDetail/Description", "field": "message"}"""));
        assertThat(warnings).singleElement().satisfies(warning -> assertThat(warning).contains("'message' whole"));
    }

    @Test
    void theProseLeftOverWrittenBesideThePartsIsNoWarning() {
        assertThat(warnings(mapping("""
                [{"field": "message", "regex": "^(.*?) user=(\\\\S+) src=(\\\\S+)$",
                  "names": ["message.text", "msg_user", "msg_src"]}]""", "[]", """
                , {"path": "EventSource/User/Id", "field": "msg_user"},
                  {"path": "EventSource/Client/IPAddress", "field": "msg_src"},
                  {"path": "EventDetail/Description", "field": "message.text"}"""))).isEmpty();
    }

    @Test
    void oneValueReadOutOfAWholeTextIsNoWarning() {
        // A message with one value pulled out of it (its user, say) is still the message.
        assertThat(warnings(mapping("""
                [{"field": "message", "regex": "user=(\\\\S+)", "names": ["msg_user"]}]""", "[]", """
                , {"path": "EventSource/User/Id", "field": "msg_user"},
                  {"path": "EventDetail/Description", "field": "message"}"""))).isEmpty();
    }
}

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

package stroom.ai.impl.tools.cef;

import stroom.ai.impl.tools.fielddoc.FieldDocs;

import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;

/// The CEF plan's documentation: an Event path is code, shown as it is; text from the data is escaped.
class TestCefDocs {

    private static final String PATH = "EventDetail/Authenticate/Data[@Name='R&D <ops>']/@Value";

    @Test
    void anEventPathInCodeIsShownAsItIsAndTheTextBesideItEscaped() {
        // The path was escaped inside its code span, so it showed as `...[@Name='R&amp;D &lt;ops&gt;']...`.
        final CefPlan plan = CefFixtures.drafted().plan();
        final List<Map<String, String>> notSent = new ArrayList<>(plan.notSent());
        notSent.add(Map.of("path", PATH, "event_type", "Authenticate", "why", "left out <b>by hand</b>"));
        final CefPlan withNotSent = plan.withNotSent(notSent);

        // Without the sample's Events: the Not sent section; with them: the event type's Fields not included.
        for (final String text : List.of(withNotSent.markdown(Map.of(), FieldDocs.BY_EVENT_TYPE, null),
                withNotSent.markdown(Map.of(), CefFixtures.events(), FieldDocs.BY_EVENT_TYPE, null))) {
            assertThat(text.lines().filter(line -> line.contains("R&D")))
                    .singleElement()
                    .asString()
                    .startsWith("| `" + PATH + "` | ")
                    .contains("left out &lt;b&gt;by hand&lt;/b&gt;")
                    .doesNotContain("<b>");
        }
    }
}

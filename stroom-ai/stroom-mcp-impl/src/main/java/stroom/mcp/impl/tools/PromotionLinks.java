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

import stroom.ai.impl.UserActions;
import stroom.ai.impl.tools.StroomLinks;
import stroom.docref.DocRef;

import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;

/// The buttons a promotion's card gives the user: what comes before enabling a new filter first (dropping the
/// build's test Elasticsearch index, or emptying its Lucene index), then a button opening each key artefact, so the
/// user manages the transition in Stroom: the promoted pipelines (their new filters, disabled), an earlier version's
/// pipelines (their filters), the index docs and the documentation. No button enables, disables or ends a filter:
/// that is the user's, in Stroom.
final class PromotionLinks {

    /// The most buttons a card shows, as Stroom AI's chat caps them.
    static final int MAX_CARD_ACTIONS = 20;
    // A link's id: the document's whole UUID, so two documents never share one.
    private static final String ID_PREFIX = "link-";

    private PromotionLinks() {
        // Static only.
    }

    /// The card's buttons: those coming before enabling a filter, in the order given, then a button opening each
    /// artefact, once each (a document the steps open already is not linked again), as many as the card has room for.
    ///
    /// @param links     How the caller links to Stroom.
    /// @param first     The steps before enabling the new filters, any of them null (left out).
    /// @param artefacts The artefacts to link, in order.
    /// @return The buttons, at most [#MAX_CARD_ACTIONS].
    static List<Map<String, Object>> card(final StroomLinks links,
                                          final List<Map<String, Object>> first,
                                          final List<Artefact> artefacts) {
        final List<Map<String, Object>> out = new ArrayList<>();
        final Set<String> opened = new LinkedHashSet<>();
        for (final Map<String, Object> step : first) {
            if (step != null && out.size() < MAX_CARD_ACTIONS) {
                out.add(step);
                if (UserActions.OPEN_DOCUMENT.equals(step.get("action"))
                    && step.get("doc") instanceof final Map<?, ?> doc) {
                    opened.add(String.valueOf(doc.get("uuid")));
                }
            }
        }
        for (final Artefact artefact : artefacts) {
            if (out.size() >= MAX_CARD_ACTIONS) {
                break;
            }
            if (opened.add(artefact.doc().getUuid())) {
                final Map<String, Object> open = UserActionEntries.openDocument(links, artefact.doc(),
                        artefact.why());
                open.put("id", ID_PREFIX + artefact.doc().getUuid());
                out.add(open);
            }
        }
        return out;
    }


    // --------------------------------------------------------------------------------


    /// A document the card links, and what the user finds there.
    ///
    /// @param doc The document, its type given.
    /// @param why What the user finds or does there.
    record Artefact(DocRef doc, String why) {

        /// @param doc The document, its type given.
        /// @param why What the user finds or does there.
        Artefact {
            Objects.requireNonNull(doc, "doc");
            Objects.requireNonNull(doc.getUuid(), "doc uuid");
        }
    }
}

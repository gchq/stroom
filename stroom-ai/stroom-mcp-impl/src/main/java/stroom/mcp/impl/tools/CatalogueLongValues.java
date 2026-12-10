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

import stroom.ai.impl.tools.catalogue.CatalogueSample;
import stroom.ai.impl.tools.draft.CutSourceTypes;
import stroom.util.shared.NullSafe;

import java.util.List;

/// Where catalogue_event_types asks the user's choice for long values itself (decided by the user 2026-12-07):
/// where processing's string cut hides the source type of some of the scope's records ([CutSourceTypes]), so its
/// group's pipeline can't route them, and the catalogue would refuse their event types.
final class CatalogueLongValues {

    private CatalogueLongValues() {
        // Static only.
    }

    /// @param sourceTypeField The build's source type field, or null.
    /// @param sample          The scope's records, as processing reads them and whole.
    /// @return True if some record's source type is read whole but lost as processing cuts its strings.
    static boolean sourceTypeCut(final String sourceTypeField, final CatalogueSample sample) {
        if (NullSafe.isBlankString(sourceTypeField) || sample == null || sample.whole() == null) {
            return false;
        }
        final List<Object> whole = sample.whole();
        final List<Object> cut = sample.records();
        for (int n = 0; n < whole.size() && n < cut.size(); n++) {
            if (CutSourceTypes.lost(sourceTypeField, whole.get(n), cut.get(n))) {
                return true;
            }
        }
        return false;
    }
}

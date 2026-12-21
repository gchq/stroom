/*
 * Copyright 2025 Crown Copyright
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

package stroom.planb.impl.dao;

import stroom.planb.impl.dao.histogram.HistogramDb;
import stroom.planb.impl.dao.metric.MetricDb;
import stroom.planb.impl.dao.rangestate.RangeStateDb;
import stroom.planb.impl.dao.session.SessionDb;
import stroom.planb.impl.dao.state.StateDb;
import stroom.planb.impl.dao.temporalrangestate.TemporalRangeStateDb;
import stroom.planb.impl.dao.temporalstate.TemporalStateDb;
import stroom.planb.impl.dao.trace.TraceDb;
import stroom.planb.shared.PlanBDocument;

import java.nio.file.Path;

public class PlanBDb {

    /** Opens a store with its secondary indexes. See the six-arg overload to open without them. */
    public static Db<?, ?> open(final PlanBDocument doc,
                                final Path targetPath,
                                final boolean readOnly) {
        return open(doc, targetPath, readOnly, true);
    }

    /**
     * @param withSecondaryIndexes whether to open the store's secondary indexes — those only sorted or
     *                             filtered queries read. Pass {@code false} for an env that is only written
     *                             and merged, to avoid maintaining them. A store type with no secondary
     *                             indexes ignores it.
     *                             <p><b>Must be consistent for every open of a given env.</b> Asking a
     *                             read-only env for a DBI it does not contain throws, so an env written
     *                             without its indexes cannot later be opened read-only with them. Opening
     *                             with {@code false} is always safe.
     */
    public static Db<?, ?> open(final PlanBDocument doc,
                                final Path targetPath,
                                final boolean readOnly,
                                final boolean withSecondaryIndexes) {
        switch (doc.getStateType()) {
            case STATE -> {
                return StateDb.create(
                        targetPath,
                        doc,
                        readOnly);
            }
            case TEMPORAL_STATE -> {
                return TemporalStateDb.create(
                        targetPath,
                        doc,
                        readOnly);
            }
            case RANGED_STATE -> {
                return RangeStateDb.create(
                        targetPath,
                        doc,
                        readOnly);
            }
            case TEMPORAL_RANGED_STATE -> {
                return TemporalRangeStateDb.create(
                        targetPath,
                        doc,
                        readOnly);
            }
            case SESSION -> {
                return SessionDb.create(
                        targetPath,
                        doc,
                        readOnly);
            }
            case HISTOGRAM -> {
                return HistogramDb.create(
                        targetPath,
                        doc,
                        readOnly);
            }
            case METRIC -> {
                return MetricDb.create(
                        targetPath,
                        doc,
                        readOnly);
            }
            case TRACE -> {
                return TraceDb.create(
                        targetPath,
                        doc,
                        readOnly,
                        withSecondaryIndexes);
            }

            default -> throw new RuntimeException("Unexpected Plan B store type: " + doc.getStateType());
        }
    }
}

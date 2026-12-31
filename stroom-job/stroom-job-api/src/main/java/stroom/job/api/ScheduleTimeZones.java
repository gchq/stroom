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

package stroom.job.api;

import stroom.docref.DocRef;
import stroom.util.shared.UserRef;

import java.time.ZoneId;

/// Gives the time zone that the schedule of a document, such as an analytic rule's, is read in, so that the times
/// that the schedule is shown to run at are those that it runs at.
public interface ScheduleTimeZones {

    /// @param owningDoc The document that the schedule is of.
    /// @param runAsUser The user that the schedule runs as, or null for the current user. A rule or a report never
    ///                  takes the zone of a user, so its schedules are in the same zone whoever they run as.
    /// @return The time zone that the schedule is read in, or null if the document's schedules are read in UTC.
    ZoneId zoneIdOf(DocRef owningDoc, UserRef runAsUser);
}

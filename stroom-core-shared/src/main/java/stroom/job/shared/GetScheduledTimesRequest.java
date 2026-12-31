/*
 * Copyright 2016 Crown Copyright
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

package stroom.job.shared;

import stroom.docref.DocRef;
import stroom.util.shared.UserRef;
import stroom.util.shared.scheduler.Schedule;

import com.fasterxml.jackson.annotation.JsonCreator;
import com.fasterxml.jackson.annotation.JsonInclude;
import com.fasterxml.jackson.annotation.JsonInclude.Include;
import com.fasterxml.jackson.annotation.JsonProperty;

@JsonInclude(Include.NON_NULL)
public class GetScheduledTimesRequest {

    @JsonProperty
    private final Schedule schedule;
    @JsonProperty
    private final Long scheduleReferenceTime;
    @JsonProperty
    private final ScheduleRestriction scheduleRestriction;
    @JsonProperty
    private final DocRef owningDoc;
    @JsonProperty
    private final UserRef runAsUser;

    /// A request for the times of a schedule that is read in UTC.
    ///
    /// @param schedule              The schedule.
    /// @param scheduleReferenceTime The time after which the next time is found, or null for now.
    /// @param scheduleRestriction   What the schedule may not do, or null for nothing.
    public GetScheduledTimesRequest(final Schedule schedule,
                                    final Long scheduleReferenceTime,
                                    final ScheduleRestriction scheduleRestriction) {
        this(schedule, scheduleReferenceTime, scheduleRestriction, null, null);
    }

    /// @param schedule              The schedule.
    /// @param scheduleReferenceTime The time after which the next time is found, or null for now.
    /// @param scheduleRestriction   What the schedule may not do, or null for nothing.
    /// @param owningDoc             The document that the schedule is of, such as an analytic rule, whose time zone
    ///                              the schedule is read in, or null for UTC.
    /// @param runAsUser             The user that the schedule runs as, whose time zone a document with none runs in,
    ///                              or null for the current user.
    @SuppressWarnings("checkstyle:lineLength")
    @JsonCreator
    public GetScheduledTimesRequest(@JsonProperty("schedule") final Schedule schedule,
                                    @JsonProperty("scheduleReferenceTime") final Long scheduleReferenceTime,
                                    @JsonProperty("scheduleRestriction") final ScheduleRestriction scheduleRestriction,
                                    @JsonProperty("owningDoc") final DocRef owningDoc,
                                    @JsonProperty("runAsUser") final UserRef runAsUser) {
        this.schedule = schedule;
        this.scheduleReferenceTime = scheduleReferenceTime;
        this.scheduleRestriction = scheduleRestriction;
        this.owningDoc = owningDoc;
        this.runAsUser = runAsUser;
    }

    public Schedule getSchedule() {
        return schedule;
    }

    public Long getScheduleReferenceTime() {
        return scheduleReferenceTime;
    }

    public ScheduleRestriction getScheduleRestriction() {
        return scheduleRestriction;
    }

    /// @return The document that the schedule is of, whose time zone it is read in, or null for UTC.
    public DocRef getOwningDoc() {
        return owningDoc;
    }

    /// @return The user that the schedule runs as, or null for the current user.
    public UserRef getRunAsUser() {
        return runAsUser;
    }
}

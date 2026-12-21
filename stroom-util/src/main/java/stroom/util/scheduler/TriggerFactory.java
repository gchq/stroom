/*
 * Copyright 2024 Crown Copyright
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

package stroom.util.scheduler;

import stroom.util.shared.scheduler.Schedule;

import java.time.ZoneId;

public class TriggerFactory {

    private TriggerFactory() {
        // Ignore.
    }

    public static Trigger create(final Schedule schedule) {
        return create(schedule, null);
    }

    /// @param schedule The schedule.
    /// @param zoneId   The time zone that the times of a cron schedule are read in, or null for UTC.
    /// @return The trigger of the schedule.
    public static Trigger create(final Schedule schedule, final ZoneId zoneId) {
        if (schedule == null || schedule.getType() == null) {
            throw new RuntimeException("Null schedule");
        }
        return switch (schedule.getType()) {
            case INSTANT -> new InstantTrigger();
            case FREQUENCY -> new FrequencyTrigger(schedule.getExpression());
            case CRON -> new CronTrigger(schedule.getExpression(), zoneId);
        };
    }
}

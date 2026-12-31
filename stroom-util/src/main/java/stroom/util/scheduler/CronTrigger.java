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

import org.quartz.CronScheduleBuilder;
import org.quartz.TriggerBuilder;

import java.time.Instant;
import java.time.ZoneId;
import java.util.Date;
import java.util.TimeZone;

public class CronTrigger implements Trigger {

    private static final TimeZone UTC = TimeZone.getTimeZone("UTC");

    private final org.quartz.CronTrigger cronTrigger;

    public CronTrigger(final String expression) {
        this(expression, null);
    }

    /// A trigger whose times are read in a time zone, so that `0 9 * * *` is 09:00 there, a time that the clocks
    /// skip being missed and one that happens twice being the first, as Quartz reads them.
    ///
    /// @param expression The cron expression.
    /// @param zoneId     The time zone that its times are read in, or null for UTC.
    public CronTrigger(final String expression, final ZoneId zoneId) {
        final String converted = QuartzCronUtil.convertLegacy(expression);
        final TimeZone timeZone = zoneId == null
                ? UTC
                : TimeZone.getTimeZone(zoneId);
        cronTrigger = TriggerBuilder.newTrigger()
                .withSchedule(CronScheduleBuilder.cronSchedule(converted).inTimeZone(timeZone))
                .startAt(Date.from(Instant.ofEpochMilli(0)))
                .build();
    }

    @Override
    public Instant getNextExecutionTimeAfter(final Instant afterTime) {
        final Date now = Date.from(afterTime);
        final Date next = cronTrigger.getFireTimeAfter(now);
        if (next == null) {
            return null;
        }
        return next.toInstant();
    }
}

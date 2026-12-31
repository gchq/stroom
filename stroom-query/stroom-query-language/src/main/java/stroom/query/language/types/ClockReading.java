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

package stroom.query.language.types;

import java.time.Duration;
import java.time.Instant;
import java.time.LocalDateTime;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.time.ZonedDateTime;
import java.time.zone.ZoneOffsetTransition;
import java.util.List;
import java.util.Objects;

/// The one rule that makes the reading of a clock in a time zone, a date and a time of day, an instant, as
/// "Reading a clock in a zone" in `stroom-query-language/docs/types-and-comparisons.md` has it. A reading that
/// happens twice, where the clocks go back, is the earlier. A reading that the clocks skip, where they go forward,
/// moves forward by the length of the gap. No other code decides this.
///
/// @param instant The instant.
/// @param kind    Whether the reading is one that the clocks skip, or one that happens twice.
/// @param local   The reading of the clock.
/// @param zone    The time zone of the clock.
public record ClockReading(Instant instant, Kind kind, LocalDateTime local, ZoneId zone) {

    /// Makes the reading of a clock in a time zone an instant.
    ///
    /// @param local The reading of the clock.
    /// @param zone  The time zone of the clock.
    /// @return The instant, and whether the reading is skipped or happens twice.
    public static ClockReading of(final LocalDateTime local, final ZoneId zone) {
        Objects.requireNonNull(local, "Null reading");
        Objects.requireNonNull(zone, "Null zone");
        final List<ZoneOffset> offsets = zone.getRules().getValidOffsets(local);
        final Kind kind = switch (offsets.size()) {
            case 0 -> Kind.SKIPPED;
            case 1 -> Kind.ONCE;
            default -> Kind.TWICE;
        };
        final Instant instant;
        if (kind == Kind.SKIPPED) {
            final ZoneOffsetTransition transition = zone.getRules().getTransition(local);
            final Duration gap = transition.getDuration();
            instant = local.plus(gap).toInstant(transition.getOffsetAfter());
        } else {
            // The first of two offsets is the earlier instant.
            instant = local.toInstant(offsets.getFirst());
        }
        return new ClockReading(instant, kind, local, zone);
    }

    /// Makes the reading of a clock that is a multiple of rounding one instant, as "Origins and clock changes" has
    /// it. A multiple that the clocks skip is the moment of the change, and one that happens twice is the earlier
    /// of the two.
    ///
    /// @param local The reading of the clock.
    /// @param zone  The time zone of the clock.
    /// @return The one instant of the multiple.
    public static Instant multiple(final LocalDateTime local, final ZoneId zone) {
        final ClockReading reading = of(local, zone);
        return reading.kind == Kind.SKIPPED
                ? zone.getRules().getTransition(local).getInstant()
                : reading.instant;
    }

    /// Makes the reading of a clock that a calendar step has moved an instant, as "Calendar steps" has it. A reading
    /// that the clocks skip moves forward by the length of the gap. One that happens twice keeps the offset that the
    /// datetime had before the step, where that is one of the two, and otherwise is the earlier.
    ///
    /// @param local  The reading of the clock after the step.
    /// @param zone   The time zone of the clock.
    /// @param offset The offset that the datetime had before the step.
    /// @return The instant.
    public static Instant stepped(final LocalDateTime local, final ZoneId zone, final ZoneOffset offset) {
        final ClockReading reading = of(local, zone);
        return reading.kind == Kind.TWICE && zone.getRules().isValidOffset(local, offset)
                ? local.toInstant(offset)
                : reading.instant;
    }

    /// Says what was done with a reading that the clocks skip or that happens twice, for the author of constant
    /// text, who may not know that the clocks change then.
    ///
    /// @return The hint, or `null` if the reading happens once.
    public String hint() {
        final ZonedDateTime taken = instant.atZone(zone);
        return switch (kind) {
            case ONCE -> null;
            case SKIPPED -> "The clocks of " + zone.getId() + " skip " + local + ", so it is read as "
                            + taken.toLocalDateTime() + taken.getOffset() + ", later by as much as the clocks go "
                            + "forward";
            case TWICE -> local + " happens twice in " + zone.getId() + ", where the clocks go back, so it is read "
                          + "as the earlier, " + taken.toLocalDateTime() + taken.getOffset();
        };
    }


    // --------------------------------------------------------------------------------


    /// What a reading of a clock is, where the clocks change.
    public enum Kind {
        /// The reading happens once.
        ONCE,
        /// The clocks skip the reading, as they go forward over it.
        SKIPPED,
        /// The reading happens twice, as the clocks go back over it.
        TWICE
    }
}

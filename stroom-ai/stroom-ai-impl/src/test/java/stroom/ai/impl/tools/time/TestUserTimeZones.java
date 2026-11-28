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

package stroom.ai.impl.tools.time;

import stroom.ai.impl.tools.ToolCallContext;
import stroom.ai.impl.tools.ToolCaller;
import stroom.ai.impl.tools.ToolRefusal;
import stroom.ai.impl.tools.ToolSession;
import stroom.ai.impl.tools.time.ToolTimeZone.Source;
import stroom.query.api.UserTimeZone;

import org.junit.jupiter.api.Test;

import java.time.ZoneId;
import java.time.ZoneOffset;
import java.util.concurrent.atomic.AtomicInteger;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class TestUserTimeZones {

    private static final ZoneId CANBERRA = ZoneId.of("Australia/Canberra");
    private static final ToolCaller MCP_CLIENT = new ToolCaller(ToolCaller.Kind.EXTERNAL_CLIENT, "client");

    @Test
    void defaultIsThePreferredZoneId() {
        final ToolTimeZone zone = UserTimeZones.resolve(null, chat("Europe/London",
                UserTimeZone.fromId("Australia/Canberra")));

        assertThat(zone.zone()).isEqualTo(CANBERRA);
        assertThat(zone.source()).isEqualTo(Source.PREFERENCE);
        assertThat(zone.note()).isNull();
        assertThat(zone.stated()).startsWith("Times are in Australia/Canberra (+1")
                .endsWith("), the user's Stroom time zone preference.");
        assertThat(zone.structured()).containsEntry("time_zone", "Australia/Canberra")
                .containsEntry("time_zone_source", "preference");
    }

    @Test
    void defaultIsThePreferredUtc() {
        final ToolTimeZone zone = UserTimeZones.resolve(null, chat("Australia/Canberra", UserTimeZone.utc()));

        assertThat(zone.isUtc()).isTrue();
        assertThat(zone.source()).isEqualTo(Source.PREFERENCE);
        assertThat(zone.stated()).isEqualTo("Times are in UTC, the user's Stroom time zone preference.");
    }

    @Test
    void defaultIsThePreferredOffset() {
        assertThat(UserTimeZones.resolve(null, mcp(UserTimeZone.fromOffset(5, 30))).zone())
                .isEqualTo(ZoneOffset.ofHoursMinutes(5, 30));
        assertThat(UserTimeZones.resolve(null, mcp(UserTimeZone.fromOffset(-3, -30))).zone())
                .isEqualTo(ZoneOffset.ofHoursMinutes(-3, -30));
        final ToolTimeZone zone = UserTimeZones.resolve(null, mcp(UserTimeZone.fromOffset(11, 0)));
        assertThat(zone.source()).isEqualTo(Source.PREFERENCE);
        assertThat(zone.stated()).isEqualTo("Times are in +11:00, the user's Stroom time zone preference.");
        // A zero offset is UTC.
        assertThat(UserTimeZones.resolve(null, mcp(UserTimeZone.fromOffset(0, 0))).isUtc()).isTrue();
    }

    @Test
    void defaultForAPreferenceOfLocalIsTheDevicesZone() {
        final ToolTimeZone zone = UserTimeZones.resolve(null, chat("Australia/Canberra", UserTimeZone.local()));

        assertThat(zone.zone()).isEqualTo(CANBERRA);
        assertThat(zone.source()).isEqualTo(Source.BROWSER);
        assertThat(zone.stated()).startsWith("Times are in Australia/Canberra (+1")
                .endsWith("), the user's device's time zone.");
        assertThat(UserTimeZones.resolve("", chat("+05:30", UserTimeZone.local())).zone())
                .isEqualTo(ZoneOffset.ofHoursMinutes(5, 30));
    }

    @Test
    void defaultForAPreferenceOfLocalOverMcpIsUtcAndSaysSo() {
        final ToolTimeZone zone = UserTimeZones.resolve(null, mcp(UserTimeZone.local()));

        assertThat(zone.isUtc()).isTrue();
        assertThat(zone.source()).isEqualTo(Source.FALLBACK);
        assertThat(zone.note()).isEqualTo(UserTimeZones.DEVICE_NOT_KNOWN);
        assertThat(zone.stated()).isEqualTo("Times are in UTC. " + UserTimeZones.DEVICE_NOT_KNOWN);
        assertThat(zone.structured()).containsEntry("time_zone", "UTC")
                .containsEntry("time_zone_source", "fallback")
                .containsEntry("time_zone_note", UserTimeZones.DEVICE_NOT_KNOWN);
    }

    @Test
    void defaultForAPreferenceOfLocalInAChatWhoseDevicesZoneIsntKnownIsUtcAndSaysSo() {
        assertThat(UserTimeZones.resolve(null, chat(null, UserTimeZone.local())).note())
                .isEqualTo(UserTimeZones.DEVICE_NOT_KNOWN);
        assertThat(UserTimeZones.resolve(null, chat("Not/AZone", UserTimeZone.local())).isUtc()).isTrue();
    }

    @Test
    void defaultWhenThePreferenceIsntKnownIsUtcAndSaysSo() {
        final ToolTimeZone zone = UserTimeZones.resolve(null, chat("Australia/Canberra", null));

        assertThat(zone.isUtc()).isTrue();
        assertThat(zone.source()).isEqualTo(Source.FALLBACK);
        assertThat(zone.note()).isEqualTo(UserTimeZones.PREFERENCE_NOT_KNOWN);
        assertThat(UserTimeZones.resolve(null, mcp()).note()).isEqualTo(UserTimeZones.PREFERENCE_NOT_KNOWN);
    }

    @Test
    void defaultForAPreferredZoneIdThatIsntOneIsUtcAndSaysSo() {
        final ToolTimeZone zone = UserTimeZones.resolve(null, mcp(UserTimeZone.fromId("Mars/Olympus")));

        assertThat(zone.isUtc()).isTrue();
        assertThat(zone.source()).isEqualTo(Source.FALLBACK);
        assertThat(zone.stated()).isEqualTo("Times are in UTC. "
                                            + UserTimeZones.preferenceNotAZone("Mars/Olympus"));
    }

    @Test
    void thePreferenceIsReadOncePerCall() {
        final AtomicInteger reads = new AtomicInteger();
        final ToolCallContext context = ToolCallContext.builder(ToolSession.chat(1))
                .preferredTimeZone(() -> {
                    reads.incrementAndGet();
                    return UserTimeZone.fromId("Australia/Canberra");
                })
                .build();

        UserTimeZones.resolve(null, context);
        UserTimeZones.resolve(null, context);
        UserTimeZones.resolve(null, context.forStepCall(null));

        assertThat(reads).hasValue(1);
        // Not read at all when the call gives its zone.
        final AtomicInteger unread = new AtomicInteger();
        UserTimeZones.resolve("UTC", ToolCallContext.builder(ToolSession.chat(1))
                .preferredTimeZone(() -> {
                    unread.incrementAndGet();
                    return UserTimeZone.utc();
                })
                .build());
        assertThat(unread).hasValue(0);
    }

    @Test
    void localIsTheDevicesZoneOrUtcSayingSo() {
        // Whatever the preference.
        assertThat(UserTimeZones.resolve("LOCAL", chat("Australia/Canberra", UserTimeZone.utc())).zone())
                .isEqualTo(CANBERRA);
        assertThat(UserTimeZones.resolve("local", mcp()).note()).isEqualTo(UserTimeZones.DEVICE_NOT_KNOWN);
    }

    @Test
    void aGivenZoneWinsOverThePreferenceAndTheDevices() {
        final ToolTimeZone zone = UserTimeZones.resolve("Europe/London", chat("Australia/Canberra",
                UserTimeZone.fromId("Asia/Tokyo")));

        assertThat(zone.zone()).isEqualTo(ZoneId.of("Europe/London"));
        assertThat(zone.source()).isEqualTo(Source.GIVEN);
        assertThat(UserTimeZones.resolve("UTC", chat("Australia/Canberra", UserTimeZone.local())).isUtc())
                .isTrue();
        assertThat(UserTimeZones.resolve("UTC", chat("Australia/Canberra", UserTimeZone.local())).source())
                .isEqualTo(Source.GIVEN);
    }

    @Test
    void givenUtcAndGmtAreUtc() {
        assertThat(UserTimeZones.resolve("UTC", mcp()).isUtc()).isTrue();
        assertThat(UserTimeZones.resolve("gmt", mcp()).isUtc()).isTrue();
        assertThat(UserTimeZones.resolve("Z", mcp()).isUtc()).isTrue();
        assertThat(UserTimeZones.resolve("+00:00", mcp()).isUtc()).isTrue();
        assertThat(UserTimeZones.resolve("UTC", mcp()).stated()).isEqualTo("Times are in UTC.");
    }

    @Test
    void givenZoneIdInAnyCase() {
        assertThat(UserTimeZones.resolve("Australia/Canberra", mcp()).zone()).isEqualTo(CANBERRA);
        assertThat(UserTimeZones.resolve("australia/canberra", mcp()).zone()).isEqualTo(CANBERRA);
        assertThat(UserTimeZones.resolve("Australia/Canberra", mcp()).source()).isEqualTo(Source.GIVEN);
    }

    @Test
    void givenOffsets() {
        assertThat(UserTimeZones.resolve("+11:00", mcp()).zone()).isEqualTo(ZoneOffset.ofHours(11));
        assertThat(UserTimeZones.resolve("-05:30", mcp()).zone()).isEqualTo(ZoneOffset.ofHoursMinutes(-5, -30));
        assertThat(UserTimeZones.resolve("+11", mcp()).zone()).isEqualTo(ZoneOffset.ofHours(11));
        assertThat(UserTimeZones.resolve("+11:00", mcp()).stated()).isEqualTo("Times are in +11:00.");
        assertThat(UserTimeZones.resolve("UTC+11:00", mcp()).zone().normalized()).isEqualTo(ZoneOffset.ofHours(11));
    }

    @Test
    void invalidZoneIsRefusedSayingWhatToGive() {
        assertThatThrownBy(() -> UserTimeZones.resolve("Mars/Olympus", mcp()))
                .isInstanceOf(ToolRefusal.class)
                .hasMessage("unknown time zone 'Mars/Olympus': give local, UTC, a zone id such as Europe/London, "
                            + "or an offset such as +01:00");
        assertThatThrownBy(() -> UserTimeZones.resolve("+25:00", mcp()))
                .isInstanceOf(ToolRefusal.class);
    }

    @Test
    void zoneAsStroomUserTimeZone() {
        assertThat(new ToolTimeZone(CANBERRA, Source.GIVEN, null).userTimeZone())
                .isEqualTo(UserTimeZone.fromId("Australia/Canberra"));
        assertThat(new ToolTimeZone(ZoneOffset.ofHoursMinutes(-5, -30), Source.GIVEN, null).userTimeZone())
                .isEqualTo(UserTimeZone.fromOffset(-5, -30));
        assertThat(ToolTimeZone.UTC.userTimeZone()).isEqualTo(UserTimeZone.utc());
        assertThat(ToolTimeZone.UTC.dateTimeSettings(1L).getReferenceTime()).isEqualTo(1L);
    }

    private static ToolCallContext chat(final String browserZone, final UserTimeZone preference) {
        return ToolCallContext.builder(ToolSession.chat(1))
                .localZoneId(browserZone)
                .preferredTimeZone(preference == null
                        ? null
                        : () -> preference)
                .build();
    }

    private static ToolCallContext mcp() {
        return ToolCallContext.builder(new ToolSession(ToolSession.Kind.MCP, "s1", MCP_CLIENT)).build();
    }

    private static ToolCallContext mcp(final UserTimeZone preference) {
        return ToolCallContext.builder(new ToolSession(ToolSession.Kind.MCP, "s1", MCP_CLIENT))
                .preferredTimeZone(() -> preference)
                .build();
    }
}

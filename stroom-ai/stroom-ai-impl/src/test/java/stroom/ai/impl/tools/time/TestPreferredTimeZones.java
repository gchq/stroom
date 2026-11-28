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

import stroom.query.api.UserTimeZone;
import stroom.security.api.SecurityContext;
import stroom.security.api.UserIdentity;
import stroom.ui.config.shared.UserPreferences;
import stroom.ui.config.shared.UserPreferencesService;

import org.junit.jupiter.api.Test;
import org.mockito.Mockito;

import java.util.concurrent.CompletableFuture;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.Supplier;

import static org.assertj.core.api.Assertions.assertThat;

class TestPreferredTimeZones {

    private final SecurityContext securityContext = Mockito.mock(SecurityContext.class);
    private final UserPreferencesService preferencesService = Mockito.mock(UserPreferencesService.class);
    private final PreferredTimeZones preferredTimeZones = new PreferredTimeZones(() -> preferencesService,
            () -> securityContext);

    @Test
    void thePreferenceIsReadAsTheUserCapturedWhenTheContextWasMadeOnAnyThread() throws Exception {
        final UserIdentity alice = Mockito.mock(UserIdentity.class);
        final AtomicReference<UserIdentity> runningAs = new AtomicReference<>();
        Mockito.when(securityContext.getUserIdentity()).thenReturn(alice);
        Mockito.when(securityContext.asUserResult(Mockito.any(UserIdentity.class), Mockito.<Supplier<Object>>any()))
                .thenAnswer(invocation -> {
                    runningAs.set(invocation.getArgument(0));
                    try {
                        return invocation.<Supplier<?>>getArgument(1).get();
                    } finally {
                        runningAs.set(null);
                    }
                });
        final AtomicReference<UserIdentity> readAs = new AtomicReference<>();
        Mockito.when(preferencesService.fetch()).thenAnswer(invocation -> {
            readAs.set(runningAs.get());
            return UserPreferences.builder().timeZone(UserTimeZone.fromId("Europe/London")).build();
        });

        final Supplier<UserTimeZone> supplier = preferredTimeZones.forCurrentUser();
        // Someone else's thread by the time it is read.
        Mockito.when(securityContext.getUserIdentity()).thenReturn(null);

        assertThat(CompletableFuture.supplyAsync(supplier).get()).isEqualTo(UserTimeZone.fromId("Europe/London"));
        assertThat(readAs).hasValue(alice);
    }

    @Test
    void preferencesWithoutAZoneHaveStroomsDefaultUtc() {
        Mockito.when(preferencesService.fetch()).thenReturn(new UserPreferences(null, null, null, null, null,
                null, null, null, null, null, null, null));

        assertThat(preferredTimeZones.forCurrentUser().get()).isEqualTo(UserTimeZone.utc());
    }

    @Test
    void aPreferenceThatCantBeReadIsNull() {
        Mockito.when(preferencesService.fetch()).thenThrow(new IllegalStateException("no database"));

        assertThat(preferredTimeZones.forCurrentUser().get()).isNull();
    }
}

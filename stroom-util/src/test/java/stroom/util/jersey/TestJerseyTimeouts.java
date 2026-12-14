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

package stroom.util.jersey;

import stroom.util.time.StroomDuration;

import jakarta.ws.rs.client.Invocation;
import jakarta.ws.rs.client.WebTarget;
import org.glassfish.jersey.client.ClientProperties;
import org.junit.jupiter.api.Test;
import org.mockito.Mockito;

import java.time.Duration;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class TestJerseyTimeouts {

    @Test
    void testToTimeoutMillis() {
        assertThat(JerseyTimeouts.toTimeoutMillis(StroomDuration.ofSeconds(60)))
                .isEqualTo(60_000);
        assertThat(JerseyTimeouts.toTimeoutMillis(StroomDuration.ZERO))
                .isZero();
    }

    @Test
    void testToTimeoutMillis_capped() {
        assertThat(JerseyTimeouts.toTimeoutMillis(StroomDuration.ofDays(365 * 100)))
                .isEqualTo(Integer.MAX_VALUE);
    }

    @Test
    void testToTimeoutMillis_negative() {
        assertThatThrownBy(() -> JerseyTimeouts.toTimeoutMillis(StroomDuration.of(Duration.ofSeconds(-1))))
                .isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    void testToTimeoutMillis_null() {
        assertThatThrownBy(() -> JerseyTimeouts.toTimeoutMillis(null))
                .isInstanceOf(NullPointerException.class);
    }

    @Test
    void testSetReadTimeout_webTarget() {
        final WebTarget webTarget = Mockito.mock(WebTarget.class);
        Mockito.when(webTarget.property(Mockito.anyString(), Mockito.any()))
                .thenReturn(webTarget);

        assertThat(JerseyTimeouts.setReadTimeout(webTarget, StroomDuration.ofSeconds(5)))
                .isSameAs(webTarget);
        Mockito.verify(webTarget).property(ClientProperties.READ_TIMEOUT, 5_000);
    }

    @Test
    void testSetReadAndConnectTimeout_builder() {
        final Invocation.Builder builder = Mockito.mock(Invocation.Builder.class);
        Mockito.when(builder.property(Mockito.anyString(), Mockito.any()))
                .thenReturn(builder);

        JerseyTimeouts.setReadTimeout(builder, StroomDuration.ofSeconds(10));
        JerseyTimeouts.setConnectTimeout(builder, StroomDuration.ofMillis(1_500));

        Mockito.verify(builder).property(ClientProperties.READ_TIMEOUT, 10_000);
        Mockito.verify(builder).property(ClientProperties.CONNECT_TIMEOUT, 1_500);
    }
}

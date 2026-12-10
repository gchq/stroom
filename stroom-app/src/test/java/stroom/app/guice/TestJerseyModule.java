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

package stroom.app.guice;

import stroom.cluster.api.ClusterConfig;
import stroom.config.app.Config;
import stroom.security.api.SecurityContext;
import stroom.security.api.UserIdentityFactory;
import stroom.test.common.SilentServer;
import stroom.util.io.SimplePathCreator;
import stroom.util.jersey.JerseyTimeouts;
import stroom.util.jersey.WebTargetFactory;
import stroom.util.shared.BuildInfo;
import stroom.util.time.StroomDuration;

import io.dropwizard.core.setup.Environment;
import jakarta.ws.rs.ProcessingException;
import jakarta.ws.rs.client.Invocation;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.api.Timeout.ThreadMode;
import org.junit.jupiter.api.io.TempDir;
import org.mockito.Mockito;

import java.nio.file.Path;
import java.time.Duration;
import java.time.Instant;
import java.util.Map;
import java.util.concurrent.atomic.AtomicReference;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class TestJerseyModule {

    private static final String PING_PATH = "/api/node/v1/ping/node2";

    @Test
    // SEPARATE_THREAD, as a blocked socket read ignores the interrupt of the default mode
    @Timeout(value = 10, threadMode = ThreadMode.SEPARATE_THREAD)
    void testInterNodeCallToSilentNodeTimesOut(@TempDir final Path tempDir) {
        final AtomicReference<ClusterConfig> clusterConfig = new AtomicReference<>(
                clusterConfig(StroomDuration.ofSeconds(1)));
        final WebTargetFactory webTargetFactory = createWebTargetFactory(tempDir, clusterConfig);

        try (final SilentServer silentServer = new SilentServer()) {
            final Duration elapsed = timeFailingCall(() ->
                    webTargetFactory.create(silentServer.getUrl() + PING_PATH)
                            .request()
                            .get()
                            .close());

            assertThat(elapsed)
                    .isGreaterThanOrEqualTo(Duration.ofMillis(900))
                    .isLessThan(Duration.ofSeconds(5));
        }
    }

    @Test
    // SEPARATE_THREAD, as a blocked socket read ignores the interrupt of the default mode
    @Timeout(value = 20, threadMode = ThreadMode.SEPARATE_THREAD)
    void testChangedReadTimeoutAppliesToNextCall(@TempDir final Path tempDir) {
        final AtomicReference<ClusterConfig> clusterConfig = new AtomicReference<>(
                clusterConfig(StroomDuration.ofSeconds(1)));
        final WebTargetFactory webTargetFactory = createWebTargetFactory(tempDir, clusterConfig);

        try (final SilentServer silentServer = new SilentServer()) {
            final Duration firstElapsed = timeFailingCall(() ->
                    webTargetFactory.create(silentServer.getUrl() + PING_PATH)
                            .request()
                            .get()
                            .close());

            clusterConfig.set(clusterConfig(StroomDuration.ofSeconds(3)));

            final Duration secondElapsed = timeFailingCall(() ->
                    webTargetFactory.create(silentServer.getUrl() + PING_PATH)
                            .request()
                            .get()
                            .close());

            assertThat(firstElapsed)
                    .isLessThan(Duration.ofMillis(2_500));
            assertThat(secondElapsed)
                    .isGreaterThanOrEqualTo(Duration.ofMillis(2_900));
        }
    }

    @Test
    // SEPARATE_THREAD, as a blocked socket read ignores the interrupt of the default mode
    @Timeout(value = 10, threadMode = ThreadMode.SEPARATE_THREAD)
    void testRequestReadTimeoutWinsOverConfig(@TempDir final Path tempDir) {
        final AtomicReference<ClusterConfig> clusterConfig = new AtomicReference<>(
                clusterConfig(StroomDuration.ofSeconds(1)));
        final WebTargetFactory webTargetFactory = createWebTargetFactory(tempDir, clusterConfig);

        try (final SilentServer silentServer = new SilentServer()) {
            final Duration elapsed = timeFailingCall(() -> {
                final Invocation.Builder builder = webTargetFactory.create(silentServer.getUrl() + PING_PATH)
                        .request();
                JerseyTimeouts.setReadTimeout(builder, StroomDuration.ofSeconds(3));
                builder.get().close();
            });

            assertThat(elapsed)
                    .isGreaterThanOrEqualTo(Duration.ofMillis(2_900))
                    .isLessThan(Duration.ofSeconds(8));
        }
    }

    private static Duration timeFailingCall(final Runnable call) {
        final Instant start = Instant.now();
        assertThatThrownBy(call::run)
                .isInstanceOf(ProcessingException.class);
        return Duration.between(start, Instant.now());
    }

    private static ClusterConfig clusterConfig(final StroomDuration clusterCallReadTimeout) {
        return new ClusterConfig(null, clusterCallReadTimeout, null, null, null, null);
    }

    private static WebTargetFactory createWebTargetFactory(final Path tempDir,
                                                           final AtomicReference<ClusterConfig> clusterConfig) {
        final Config config = new Config();
        config.setJerseyClients(Map.of());

        final JerseyClientFactoryImpl jerseyClientFactory = new JerseyClientFactoryImpl(
                config,
                () -> new BuildInfo(0L, "1.2.3", 0L),
                new Environment("test"),
                new SimplePathCreator(() -> tempDir, () -> tempDir));

        final SecurityContext securityContext = Mockito.mock(SecurityContext.class);
        final UserIdentityFactory userIdentityFactory = Mockito.mock(UserIdentityFactory.class);
        Mockito.when(userIdentityFactory.isServiceUser(Mockito.any()))
                .thenReturn(true);
        Mockito.when(userIdentityFactory.getServiceUserAuthHeaders())
                .thenReturn(Map.of());

        return new JerseyModule().provideJerseyRequestBuilder(
                jerseyClientFactory,
                securityContext,
                () -> userIdentityFactory,
                clusterConfig::get);
    }
}

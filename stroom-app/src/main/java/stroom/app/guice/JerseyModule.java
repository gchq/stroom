/*
 * Copyright 2016-2025 Crown Copyright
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

import stroom.app.HttpClientProviderCacheImpl;
import stroom.app.errors.NodeCallExceptionMapper;
import stroom.cluster.api.ClusterConfig;
import stroom.dropwizard.common.PermissionExceptionMapper;
import stroom.dropwizard.common.TokenExceptionMapper;
import stroom.security.api.SecurityContext;
import stroom.security.api.UserIdentity;
import stroom.security.api.UserIdentityFactory;
import stroom.security.openid.api.ClusterToken;
import stroom.util.guice.GuiceUtil;
import stroom.util.jersey.HttpClientProviderCache;
import stroom.util.jersey.JerseyClientFactory;
import stroom.util.jersey.JerseyClientName;
import stroom.util.jersey.JerseyTimeouts;
import stroom.util.jersey.WebTargetFactory;
import stroom.util.jersey.WebTargetProxy;
import stroom.util.logging.LambdaLogger;
import stroom.util.logging.LambdaLoggerFactory;
import stroom.util.logging.LogUtil;
import stroom.util.shared.NullSafe;

import com.google.inject.AbstractModule;
import com.google.inject.Provides;
import jakarta.inject.Provider;
import jakarta.inject.Singleton;
import jakarta.ws.rs.client.Client;
import jakarta.ws.rs.client.Invocation.Builder;
import jakarta.ws.rs.client.WebTarget;
import jakarta.ws.rs.core.MediaType;
import jakarta.ws.rs.ext.ExceptionMapper;

import java.util.Map;

public class JerseyModule extends AbstractModule {

    private static final LambdaLogger LOGGER = LambdaLoggerFactory.getLogger(JerseyModule.class);

    @Override
    protected void configure() {
        bind(JerseyClientFactory.class).to(JerseyClientFactoryImpl.class);
        bind(HttpClientProviderCache.class).to(HttpClientProviderCacheImpl.class);
        GuiceUtil.buildMultiBinder(binder(), ExceptionMapper.class)
                .addBinding(NodeCallExceptionMapper.class)
                .addBinding(PermissionExceptionMapper.class)
                .addBinding(TokenExceptionMapper.class);
    }

    /**
     * Provides a Jersey {@link WebTargetFactory} with added Authorization header containing the
     * user's access token.
     * Only use this when you want {@link WebTarget} with the Authorization header already added to it,
     * else just get a Client and create a {@link WebTarget} from that.
     * Every target it creates waits no longer than {@link ClusterConfig#getClusterCallReadTimeout()}
     * for a reply, unless the request sets its own read timeout.
     */
    @SuppressWarnings("unused") // Guice injected
    @Provides
    @Singleton
    WebTargetFactory provideJerseyRequestBuilder(final JerseyClientFactoryImpl jerseyClientFactory,
                                                 final SecurityContext securityContext,
                                                 final Provider<UserIdentityFactory> userIdentityFactoryProvider,
                                                 final Provider<ClusterConfig> clusterConfigProvider) {
        return url -> {
            final JerseyClientName clientName = JerseyClientName.STROOM;
            final Client client = jerseyClientFactory.getNamedClient(clientName);
            final WebTarget delegateWebTarget = client.target(url);
            // Read on each call so a change applies to the next call. A request can still set
            // its own, e.g. a short one for ping or a long one for a Plan B merge.
            JerseyTimeouts.setReadTimeout(
                    delegateWebTarget,
                    clusterConfigProvider.get().getClusterCallReadTimeout());
            LOGGER.debug("Building WebTarget for client: '{}', url: '{}'", clientName, url);

            return (WebTarget) new WebTargetProxy(delegateWebTarget) {
                @Override
                public Builder request() {
                    final Builder builder = super.request();
                    addAuthHeader(builder);
                    return builder;
                }

                @Override
                public Builder request(final String... acceptedResponseTypes) {
                    final Builder builder = super.request(acceptedResponseTypes);
                    addAuthHeader(builder);
                    return builder;
                }

                @Override
                public Builder request(final MediaType... acceptedResponseTypes) {
                    final Builder builder = super.request(acceptedResponseTypes);
                    addAuthHeader(builder);
                    return builder;
                }

                private void addAuthHeader(final Builder builder) {
                    final UserIdentity userIdentity = securityContext.getUserIdentity();

                    final UserIdentityFactory userIdentityFactory = userIdentityFactoryProvider.get();
                    // Always name the effective caller in the run-as header: a human user's uuid, or the
                    // processing-user sentinel for a genuine system/background call. The receiver requires
                    // this header on a cluster token, so an accidental omission fails closed rather than
                    // silently escalating to the processing user. (We can't use the human's own token as
                    // they may have an AWS token that we can't refresh, so we always authenticate the node
                    // as the proc user below and downscope via this header.)
                    final String runAsUser = userIdentityFactory.isServiceUser(userIdentity)
                            ? ClusterToken.PROCESSING_USER_SUBJECT
                            : securityContext.getUserRef().getUuid();
                    builder.header(UserIdentityFactory.RUN_AS_USER_HEADER, runAsUser);
                    // Always authenticate as the proc user
                    final Map<String, String> authHeaders = userIdentityFactory.getServiceUserAuthHeaders();

                    LOGGER.debug(() -> LogUtil.message("Adding auth headers to request, keys: '{}', userType: {}",
                            String.join(", ", NullSafe.map(authHeaders).keySet()),
                            NullSafe.get(userIdentity, Object::getClass, Class::getSimpleName)));

                    authHeaders.forEach(builder::header);
                }
            };
        };
    }
}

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

package stroom.aws.s3.impl;

import stroom.aws.s3.client.S3ClientPool;
import stroom.credentials.shared.Credential;
import stroom.docref.DocRef;
import stroom.util.entityevent.EntityAction;
import stroom.util.entityevent.EntityEvent;
import stroom.util.entityevent.EntityEventHandler;
import stroom.util.logging.LambdaLogger;
import stroom.util.logging.LambdaLoggerFactory;
import stroom.util.shared.NullSafe;

import jakarta.inject.Inject;
import jakarta.inject.Provider;
import jakarta.inject.Singleton;

/// Closes pooled S3 clients built from a stored credential when it is changed or deleted, on every
/// node, so the next use builds a client from the credential as it is now.
///
/// A client built from an old access key is never reused for a new one anyway, as the pool's key
/// holds a hash of the access key. This frees the old client, and any role session it holds,
/// straight away rather than when it expires from the pool. A node that misses the event, for
/// example as it was down, frees it when it expires.
@Singleton
@EntityEventHandler(type = Credential.TYPE, action = {EntityAction.UPDATE, EntityAction.DELETE})
class S3ClientCredentialEventHandler implements EntityEvent.Handler {

    private static final LambdaLogger LOGGER = LambdaLoggerFactory.getLogger(S3ClientCredentialEventHandler.class);

    private final Provider<S3ClientPool> s3ClientPoolProvider;

    @Inject
    S3ClientCredentialEventHandler(final Provider<S3ClientPool> s3ClientPoolProvider) {
        this.s3ClientPoolProvider = s3ClientPoolProvider;
    }

    @Override
    public void onChange(final EntityEvent event) {
        final String credentialUuid = NullSafe.get(event, EntityEvent::getDocRef, DocRef::getUuid);
        LOGGER.debug("onChange() - event: {}", event);
        if (credentialUuid != null) {
            s3ClientPoolProvider.get().evictClientsUsingCredential(credentialUuid);
        }
    }
}

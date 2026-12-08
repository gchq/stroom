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

/// Frees pooled S3 clients built from a stored credential when it is changed or deleted, on every
/// node. A credential's UPDATE event means "changed or deleted", as a delete is sent as an UPDATE;
/// DELETE is handled too.
///
/// Nothing depends on this for correctness. An operation resolves its identity once and keeps it to
/// its end, so a change applies from the next operation, which never gets a client built from an
/// old key, as the pool's key holds the access key itself. A client still in use is closed when its
/// last user returns it. A node that misses the event frees the old clients when they expire.
@Singleton
@EntityEventHandler(type = Credential.TYPE, action = {EntityAction.UPDATE, EntityAction.DELETE})
class S3ClientCredentialEventHandler implements EntityEvent.Handler {

    private static final LambdaLogger LOGGER = LambdaLoggerFactory.getLogger(S3ClientCredentialEventHandler.class);

    private final Provider<S3ClientPool> s3ClientPoolProvider;

    /// @param s3ClientPoolProvider Gives the node's pool of S3 clients.
    @Inject
    S3ClientCredentialEventHandler(final Provider<S3ClientPool> s3ClientPoolProvider) {
        this.s3ClientPoolProvider = s3ClientPoolProvider;
    }

    /// Evicts the clients built from the event's credential.
    ///
    /// @param event A credential's update or delete event, or `null`, which is ignored.
    @Override
    public void onChange(final EntityEvent event) {
        final String credentialUuid = NullSafe.get(event, EntityEvent::getDocRef, DocRef::getUuid);
        LOGGER.debug("onChange() - event: {}", event);
        if (credentialUuid != null) {
            s3ClientPoolProvider.get().evictClientsUsingCredential(credentialUuid);
        }
    }
}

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

package stroom.query.impl;

import stroom.docref.DocRef;
import stroom.event.logging.rs.api.AutoLogged;
import stroom.event.logging.rs.api.AutoLogged.OperationType;
import stroom.query.shared.SavedQueryProblems;
import stroom.query.shared.SavedQueryProblemsResource;
import stroom.security.api.SecurityContext;
import stroom.util.shared.PermissionException;

import jakarta.inject.Inject;
import jakarta.inject.Provider;

import java.util.List;
import java.util.function.Supplier;

/// The Saved Query Problems screen's calls, for administrators only, as they show the queries of every document.
/// The fixes are audited by the service, one event for each document fixed, so the calls themselves aren't.
@AutoLogged(OperationType.UNLOGGED)
public class SavedQueryProblemsResourceImpl implements SavedQueryProblemsResource {

    private final Provider<SavedQueryProblemsService> serviceProvider;
    private final Provider<SecurityContext> securityContextProvider;

    /// @param serviceProvider         Checks and fixes.
    /// @param securityContextProvider Tells whether the user is an administrator.
    @Inject
    SavedQueryProblemsResourceImpl(final Provider<SavedQueryProblemsService> serviceProvider,
                                   final Provider<SecurityContext> securityContextProvider) {
        this.serviceProvider = serviceProvider;
        this.securityContextProvider = securityContextProvider;
    }

    @Override
    public SavedQueryProblems get() {
        return asAdmin(() -> serviceProvider.get().get());
    }

    @Override
    public SavedQueryProblems refresh() {
        return asAdmin(() -> serviceProvider.get().refresh());
    }

    @Override
    public SavedQueryProblems fix(final List<DocRef> docRefs) {
        return asAdmin(() -> serviceProvider.get().fix(docRefs));
    }

    @Override
    public SavedQueryProblems fixAll() {
        return asAdmin(() -> serviceProvider.get().fixAll());
    }

    private SavedQueryProblems asAdmin(final Supplier<SavedQueryProblems> supplier) {
        final SecurityContext securityContext = securityContextProvider.get();
        if (!securityContext.isAdmin()) {
            throw new PermissionException(securityContext.getUserRef(),
                    "Only an administrator can see or fix the problems of saved queries, as they show the queries "
                    + "of every document");
        }
        return supplier.get();
    }
}

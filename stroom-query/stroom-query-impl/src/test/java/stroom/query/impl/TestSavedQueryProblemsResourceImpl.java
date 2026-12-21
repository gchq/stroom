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
import stroom.query.shared.SavedQueryProblems;
import stroom.security.api.SecurityContext;
import stroom.util.shared.PermissionException;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.Mockito;

import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

class TestSavedQueryProblemsResourceImpl {

    private SavedQueryProblemsService service;
    private SecurityContext securityContext;
    private SavedQueryProblemsResourceImpl resource;

    /// Makes the resource over a mock service.
    @BeforeEach
    void setUp() {
        service = Mockito.mock(SavedQueryProblemsService.class);
        securityContext = Mockito.mock(SecurityContext.class);
        resource = new SavedQueryProblemsResourceImpl(() -> service, () -> securityContext);
    }

    /// An administrator's calls reach the service.
    @Test
    void testAdmin() {
        when(securityContext.isAdmin()).thenReturn(true);
        final SavedQueryProblems problems = SavedQueryProblems.notChecked();
        when(service.get()).thenReturn(problems);
        when(service.refresh()).thenReturn(problems);
        when(service.fixAll()).thenReturn(problems);
        final List<DocRef> docRefs = List.of(new DocRef("Query", "uuid-1", "Query"));
        when(service.fix(docRefs)).thenReturn(problems);

        assertThat(resource.get()).isSameAs(problems);
        assertThat(resource.refresh()).isSameAs(problems);
        assertThat(resource.fix(docRefs)).isSameAs(problems);
        assertThat(resource.fixAll()).isSameAs(problems);
        verify(service).fix(docRefs);
    }

    /// Anyone else is refused every call, and nothing is checked or fixed.
    @Test
    void testNotAdmin() {
        when(securityContext.isAdmin()).thenReturn(false);

        assertThatThrownBy(resource::get).isInstanceOf(PermissionException.class)
                .hasMessageContaining("Only an administrator");
        assertThatThrownBy(resource::refresh).isInstanceOf(PermissionException.class);
        assertThatThrownBy(() -> resource.fix(List.of())).isInstanceOf(PermissionException.class);
        assertThatThrownBy(resource::fixAll).isInstanceOf(PermissionException.class);
        verifyNoInteractions(service);
    }
}

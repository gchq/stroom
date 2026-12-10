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

package stroom.mcp.impl.tools;

import stroom.ai.impl.tools.ToolRefusal;
import stroom.annotation.impl.AnnotationService;
import stroom.annotation.shared.Annotation;
import stroom.annotation.shared.ChangeComment;
import stroom.annotation.shared.FindAnnotationRequest;
import stroom.security.api.SecurityContext;
import stroom.security.api.UserService;
import stroom.security.shared.AppPermission;
import stroom.security.shared.DocumentPermission;
import stroom.ui.config.shared.UserPreferencesService;
import stroom.util.shared.PermissionException;
import stroom.util.shared.ResultPage;
import stroom.util.shared.UserRef;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.mockito.Mockito;

import java.util.List;
import java.util.Optional;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;

class TestAnnotationAccess {

    private final AnnotationService annotationService = Mockito.mock(AnnotationService.class);
    private final SecurityContext securityContext = Mockito.mock(SecurityContext.class);
    private final AnnotationAccess access = new AnnotationAccess(() -> annotationService,
            () -> Mockito.mock(UserService.class), () -> Mockito.mock(UserPreferencesService.class), securityContext);

    @BeforeEach
    void setUp() {
        Mockito.when(securityContext.hasAppPermission(AppPermission.ANNOTATIONS)).thenReturn(true);
    }

    @Test
    void casesAreFoundByWordsInTheirTitleSubjectOrStatusAndByAssignee() {
        assertThat(AnnotationAccess.filters("jsmith  leaver", null))
                .containsExactly("jsmith leaver", "subject:jsmith subject:leaver", "status:jsmith status:leaver");
        final UserRef lead = UserRef.builder().uuid("lead-uuid").build();
        assertThat(AnnotationAccess.filters("jsmith", lead))
                .containsExactly("jsmith assignedto:lead-uuid", "subject:jsmith assignedto:lead-uuid",
                        "status:jsmith assignedto:lead-uuid");
        assertThat(AnnotationAccess.filters(null, lead)).containsExactly("assignedto:lead-uuid");
        // Words are kept to what Stroom's quick filter reads as one value.
        assertThat(AnnotationAccess.filters("(jsmith) or:x", null).getFirst()).isEqualTo("jsmith orx");
        // The filter's operators aren't words to find.
        assertThat(AnnotationAccess.filters("jsmith or leaver", null).getFirst()).isEqualTo("jsmith leaver");
    }

    @Test
    void theFindsAreStroomsOwnOfWhatTheUserCanViewMergedNewestFirst() {
        final Annotation older = Annotation.builder().uuid("a").name("jsmith leaver").id(3L).build();
        final Annotation newer = Annotation.builder().uuid("b").name("leaver").subject("jsmith").id(8L).build();
        Mockito.when(annotationService.findAnnotations(any())).thenReturn(ResultPage.createUnboundedList(
                List.of(older)), ResultPage.createUnboundedList(List.of(newer, older)),
                ResultPage.createUnboundedList(List.of()));

        assertThat(access.find("jsmith", null)).containsExactly(newer, older);

        final ArgumentCaptor<FindAnnotationRequest> requests = ArgumentCaptor.forClass(FindAnnotationRequest.class);
        Mockito.verify(annotationService, Mockito.times(3)).findAnnotations(requests.capture());
        assertThat(requests.getAllValues()).allSatisfy(request ->
                assertThat(request.getRequiredPermission()).isEqualTo(DocumentPermission.VIEW));
    }

    @Test
    void stroomsRefusalIsSaidAsStroomSaysIt() {
        final Annotation annotation = Annotation.builder().uuid("a").name("x").id(3L).build();
        Mockito.when(annotationService.change(any())).thenThrow(new PermissionException(
                UserRef.builder().uuid("u").build(), "You do not have permission to edit this annotation"));

        assertThatThrownBy(() -> access.change(annotation, new ChangeComment("y")))
                .isInstanceOf(ToolRefusal.class)
                .hasMessage("You do not have permission to edit this annotation");

        Mockito.when(annotationService.getAnnotationById(4L)).thenReturn(Optional.empty());
        assertThatThrownBy(() -> access.get(4L)).hasMessage("There is no annotation #4 you can view.");

        Mockito.when(securityContext.hasAppPermission(AppPermission.ANNOTATIONS)).thenReturn(false);
        assertThatThrownBy(() -> access.get(3L)).hasMessageStartingWith("You do not have permission to use "
                                                                         + "annotations");
    }
}

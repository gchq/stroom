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
import stroom.annotation.shared.AbstractAnnotationChange;
import stroom.annotation.shared.Annotation;
import stroom.annotation.shared.AnnotationEntry;
import stroom.annotation.shared.AnnotationEntryType;
import stroom.annotation.shared.AnnotationTag;
import stroom.annotation.shared.AnnotationTagType;
import stroom.annotation.shared.ChangeAnnotationEntryRequest;
import stroom.annotation.shared.CreateAnnotationRequest;
import stroom.annotation.shared.EventId;
import stroom.annotation.shared.FindAnnotationRequest;
import stroom.annotation.shared.SingleAnnotationChangeRequest;
import stroom.entity.shared.ExpressionCriteria;
import stroom.query.api.ExpressionOperator;
import stroom.query.api.ExpressionTerm.Condition;
import stroom.security.api.SecurityContext;
import stroom.security.api.UserService;
import stroom.security.shared.AppPermission;
import stroom.security.shared.DocumentPermission;
import stroom.security.shared.FindUserContext;
import stroom.security.shared.FindUserCriteria;
import stroom.security.shared.User;
import stroom.security.shared.UserFields;
import stroom.ui.config.shared.UserPreferences;
import stroom.ui.config.shared.UserPreferencesService;
import stroom.util.shared.NullSafe;
import stroom.util.shared.PageRequest;
import stroom.util.shared.PermissionException;
import stroom.util.shared.UserRef;

import jakarta.inject.Inject;
import jakarta.inject.Provider;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.function.Supplier;
import java.util.regex.Pattern;

/// Annotations (Stroom's cases) as the AI tools read and change them: through Stroom's annotation service, as the
/// current user, so Stroom's own checks apply (the Annotations permission, and View or Edit on the annotation). A
/// check Stroom refuses is refused here with Stroom's reason ([ToolRefusal]).
class AnnotationAccess {

    /// The most annotations a search gives.
    static final int MAX_FOUND = 20;

    // The characters a word to find is kept to, so it is read as one value of Stroom's quick filter.
    private static final Pattern NOT_A_WORD_CHARACTER = Pattern.compile("[^\\p{L}\\p{N}_.@-]");
    // The quick filter's operators.
    private static final Set<String> FILTER_OPERATORS = Set.of("and", "or", "not");

    private final Provider<AnnotationService> annotationServiceProvider;
    private final Provider<UserService> userServiceProvider;
    private final Provider<UserPreferencesService> userPreferencesServiceProvider;
    private final SecurityContext securityContext;

    /// @param annotationServiceProvider      Stroom's annotations.
    /// @param userServiceProvider            Stroom's users, to find an assignee.
    /// @param userPreferencesServiceProvider The user's preferences, for their date and time format.
    /// @param securityContext                The current user.
    @Inject
    AnnotationAccess(final Provider<AnnotationService> annotationServiceProvider,
                     final Provider<UserService> userServiceProvider,
                     final Provider<UserPreferencesService> userPreferencesServiceProvider,
                     final SecurityContext securityContext) {
        this.annotationServiceProvider = annotationServiceProvider;
        this.userServiceProvider = userServiceProvider;
        this.userPreferencesServiceProvider = userPreferencesServiceProvider;
        this.securityContext = securityContext;
    }

    /// @throws ToolRefusal if the user doesn't hold the Annotations permission, saying so.
    void checkCanUse() {
        if (!securityContext.hasAppPermission(AppPermission.ANNOTATIONS)) {
            throw new ToolRefusal("You do not have permission to use annotations (the "
                                  + AppPermission.ANNOTATIONS.getDisplayValue() + " permission): ask an "
                                  + "administrator for it.");
        }
    }

    /// @param id An annotation's id.
    /// @return It, if the user can view it.
    /// @throws ToolRefusal if there is none the user can view.
    Annotation get(final long id) {
        checkCanUse();
        return stroom(() -> annotationServiceProvider.get().getAnnotationById(id))
                .orElseThrow(() -> new ToolRefusal("There is no annotation #" + id + " you can view."));
    }

    /// @param annotation An annotation.
    /// @return True if the user may change it (Edit on it).
    boolean canEdit(final Annotation annotation) {
        return securityContext.hasDocumentPermission(annotation.asDocRef(), DocumentPermission.EDIT);
    }

    /// @param annotation An annotation the user can view.
    /// @return Its entries, in order (none deleted).
    List<AnnotationEntry> entries(final Annotation annotation) {
        return stroom(() -> annotationServiceProvider.get().getAnnotationEntries(annotation.asDocRef()));
    }

    /// @param annotation An annotation the user can view.
    /// @return The events linked to it.
    List<EventId> linkedEvents(final Annotation annotation) {
        return stroom(() -> annotationServiceProvider.get().getLinkedEvents(annotation.asDocRef()));
    }

    /// Finds annotations by the words of their title, subject or status (Stroom's quick filter of them), and by
    /// assignee.
    ///
    /// @param words    Words each found in one of those fields, or blank for any.
    /// @param assignee The assignee, or null for any.
    /// @return The annotations the user can view that match, newest first, at most [#MAX_FOUND].
    List<Annotation> find(final String words, final UserRef assignee) {
        checkCanUse();
        final List<String> filters = filters(words, assignee);
        final Map<Long, Annotation> found = new LinkedHashMap<>();
        for (final String filter : filters) {
            final FindAnnotationRequest request = new FindAnnotationRequest(new PageRequest(0, MAX_FOUND * 5), null,
                    filter, DocumentPermission.VIEW, null, null);
            NullSafe.list(stroom(() -> annotationServiceProvider.get().findAnnotations(request)).getValues())
                    .forEach(annotation -> found.putIfAbsent(annotation.getId(), annotation));
        }
        return found.values().stream()
                .sorted((a, b) -> Long.compare(b.getId(), a.getId()))
                .limit(MAX_FOUND)
                .toList();
    }

    /// The quick filters that find annotations by words of their title, subject or status, and by assignee: one a
    /// field, each word of the words in that field.
    ///
    /// @param words    The words, or blank for any.
    /// @param assignee The assignee, or null for any.
    /// @return The filters, whose matches together are those wanted.
    static List<String> filters(final String words, final UserRef assignee) {
        final List<String> kept = new ArrayList<>();
        for (final String word : NullSafe.string(words).strip().split("\\s+")) {
            final String clean = NOT_A_WORD_CHARACTER.matcher(word).replaceAll("");
            // The filter's own operators aren't words to find.
            if (!clean.isEmpty() && !FILTER_OPERATORS.contains(clean.toLowerCase(Locale.ROOT))) {
                kept.add(clean);
            }
        }
        final String assigned = assignee == null
                ? ""
                : " assignedto:" + assignee.getUuid();
        if (kept.isEmpty()) {
            return List.of(assigned.strip());
        }
        final List<String> filters = new ArrayList<>();
        filters.add(String.join(" ", kept) + assigned);
        for (final String field : List.of("subject", "status")) {
            filters.add(String.join(" ", kept.stream().map(word -> field + ":" + word).toList()) + assigned);
        }
        return filters;
    }

    /// @param type A kind of tag: a status, label or collection.
    /// @return The tags of the kind the user can view.
    List<AnnotationTag> tags(final AnnotationTagType type) {
        return NullSafe.list(stroom(() -> annotationServiceProvider.get()
                        .findAnnotationTags(new ExpressionCriteria(PageRequest.unlimited(), null,
                                ExpressionOperator.builder().build())))
                        .getValues())
                .stream()
                .filter(tag -> tag.getType() == type)
                .toList();
    }

    /// @param type A kind of tag.
    /// @param name A tag's name, in any case.
    /// @return The tag.
    /// @throws ToolRefusal if there is no such tag, saying which there are.
    AnnotationTag tag(final AnnotationTagType type, final String name) {
        final List<AnnotationTag> tags = tags(type);
        return tags.stream()
                .filter(tag -> tag.getName().equalsIgnoreCase(NullSafe.string(name).strip()))
                .findFirst()
                .orElseThrow(() -> new ToolRefusal("There is no annotation " + type.getDisplayValue()
                        .toLowerCase(Locale.ROOT) + " '" + name + "'" + (tags.isEmpty()
                        ? "."
                        : "; there are: " + String.join(", ", tags.stream().map(AnnotationTag::getName).toList())
                          + ".")));
    }

    /// @param name A user's or group's name (their unique id or display name), in any case.
    /// @return The one user or group annotations may be assigned to with that name, as the annotation screen's
    /// assignee list finds them.
    /// @throws ToolRefusal if there is none, or several.
    UserRef assignee(final String name) {
        final String wanted = NullSafe.string(name).strip();
        final FindUserCriteria criteria = new FindUserCriteria.Builder()
                .expression(ExpressionOperator.builder()
                        .op(ExpressionOperator.Op.OR)
                        .addTextTerm(UserFields.UNIQUE_ID, Condition.EQUALS, wanted)
                        .addTextTerm(UserFields.DISPLAY_NAME, Condition.EQUALS, wanted)
                        .build())
                .context(FindUserContext.ANNOTATION_ASSIGNMENT)
                .build();
        final List<User> users = NullSafe.list(stroom(() -> userServiceProvider.get().find(criteria)).getValues());
        if (users.isEmpty()) {
            throw new ToolRefusal("There is no user or group '" + wanted + "' you can assign an annotation to.");
        }
        if (users.size() > 1) {
            throw new ToolRefusal("'" + wanted + "' names " + users.size() + " users or groups: give the unique id "
                                  + "of the one meant (" + String.join(", ", users.stream()
                    .map(User::getSubjectId).toList()) + ").");
        }
        return users.getFirst().asRef();
    }

    /// @return The current user.
    UserRef currentUser() {
        return securityContext.getUserRef();
    }

    /// @return The current user's preferences.
    UserPreferences preferences() {
        return userPreferencesServiceProvider.get().fetch();
    }

    /// @param request A new annotation.
    /// @return It, made.
    Annotation create(final CreateAnnotationRequest request) {
        checkCanUse();
        return stroom(() -> annotationServiceProvider.get().createAnnotation(request));
    }

    /// @param annotation An annotation the user can edit.
    /// @param change     A change to it.
    void change(final Annotation annotation, final AbstractAnnotationChange change) {
        stroom(() -> annotationServiceProvider.get().change(new SingleAnnotationChangeRequest(
                annotation.asDocRef(), annotation.getId(), change)));
    }

    /// Changes a comment's text; Stroom keeps who changed it and when.
    ///
    /// @param annotation An annotation the user can edit.
    /// @param entryId    The comment's entry.
    /// @param text       Its new text.
    void changeComment(final Annotation annotation, final long entryId, final String text) {
        stroom(() -> annotationServiceProvider.get().changeAnnotationEntry(new ChangeAnnotationEntryRequest(
                annotation.asAnnotationIdentity(), entryId, AnnotationEntryType.COMMENT, text)));
    }

    // A call of Stroom's, its refusal for permissions said as Stroom says it.
    private static <T> T stroom(final Supplier<T> call) {
        try {
            return call.get();
        } catch (final PermissionException e) {
            throw new ToolRefusal(NullSafe.nonBlankStringElse(e.getGenericMessage(), "Stroom refused: you do not "
                                                                                      + "have permission."));
        }
    }
}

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

package stroom.ai.impl.tools;

import stroom.ai.impl.AiChatRunManager;
import stroom.ai.impl.McpElicitations;
import stroom.util.shared.NullSafe;

import io.modelcontextprotocol.spec.McpSchema.ElicitResult;

import java.util.Map;
import java.util.Objects;
import java.util.Optional;

/// Asks the user as another [UserQuestions] does, giving each form it asks a title ([UserQuestions#FORM_TITLE]).
/// Everything else is the other's: what it can ask and show, and the stop it asked of the run.
final class TitledUserQuestions implements UserQuestions {

    private final UserQuestions questions;
    private final String title;

    /// @param questions How the user is asked; a titled one's own questions, so the latest title is the one given.
    /// @param title     The title each form is given.
    TitledUserQuestions(final UserQuestions questions, final String title) {
        final UserQuestions given = Objects.requireNonNull(questions, "questions");
        this.questions = given instanceof final TitledUserQuestions titled
                ? titled.questions
                : given;
        this.title = title;
    }

    @Override
    public boolean canAsk() {
        return questions.canAsk();
    }

    @Override
    public ElicitResult ask(final String toolName,
                            final String callId,
                            final String intro,
                            final Map<String, Object> form) {
        return questions.ask(toolName, callId, intro, UserQuestions.titled(form, title));
    }

    @Override
    public boolean canShow() {
        return questions.canShow();
    }

    /// Shows the content as the other does, headed by the form's title where it has no heading of its own (decided by
    /// the user 2026-12-20: in chat 246 a table and two confirmations shown above their forms said nothing of what
    /// they were about).
    @Override
    public boolean show(final String toolName, final String callId, final String key, final String markdown) {
        return questions.show(toolName, callId, key, headed(title, markdown));
    }

    @Override
    public Optional<AiChatRunManager.WaitingForUserException> waitingForUser() {
        return questions.waitingForUser();
    }

    /// @param title    A heading, e.g. `Start processing`, or null.
    /// @param markdown Content shown above a form.
    /// @return The content, with the heading as a bold first line where its first line isn't one already: a Markdown
    /// heading, a line wholly bold, or a line ending in a colon (`Values longer than ... keeps:`).
    static String headed(final String title, final String markdown) {
        if (NullSafe.isBlankString(title) || NullSafe.isBlankString(markdown)) {
            return markdown;
        }
        final String first = markdown.strip().lines().findFirst().orElse("").strip();
        final boolean hasHeading = first.startsWith("#")
                                   || (first.length() > 4 && first.startsWith("**") && first.endsWith("**"))
                                   || first.endsWith(":");
        return hasHeading
                ? markdown
                : "**" + title.strip() + "**\n\n" + markdown;
    }

    @Override
    public Optional<McpElicitations.ReviewedCall> reviewedCallPending() {
        return questions.reviewedCallPending();
    }

    @Override
    public void showingFirst(final NeedsShowing showing) {
        questions.showingFirst(showing);
    }

    @Override
    public Optional<NeedsShowing> shownFirst() {
        return questions.shownFirst();
    }
}

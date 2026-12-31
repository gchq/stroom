/*
 * Copyright 2017 Crown Copyright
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

package stroom.query.client;

import stroom.docref.DocRef;
import stroom.query.api.ExpressionTerm;
import stroom.query.api.ExpressionTerm.Condition;
import stroom.query.api.TermLiterals;
import stroom.query.api.datasource.FieldType;
import stroom.util.shared.StringUtil;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Objects;

/// A term of an expression tree: a field, a condition and a value. A term saved with a literal, as StroomQL and
/// the editor of terms write, is typed, and keeps its literal until it is edited. A term saved with plain text, as
/// all were before literals, keeps it, with its old meaning, until its value, field or condition is edited, when the
/// editor writes it as a literal of its field's type ([#write]).
public final class Term extends Item {

    private String field;
    private Condition condition;
    private String value;
    private String literal;
    private boolean takesParams = true;
    private DocRef docRef;
    private Map<String, String> options;
    // Whether it was read with plain text, which has its old meaning, until it is edited.
    private boolean untypedAsRead;
    private String invalidReason;
    private String note;

    /// Reads a term as it was saved.
    ///
    /// @param expressionTerm The term.
    /// @return The term.
    public static Term of(final ExpressionTerm expressionTerm) {
        final Term term = new Term();
        term.field = expressionTerm.getField();
        term.condition = expressionTerm.getCondition();
        term.value = StringUtil.trimWhitespace(expressionTerm.getValue());
        term.literal = expressionTerm.getLiteral();
        term.takesParams = expressionTerm.takesParams();
        term.docRef = expressionTerm.getDocRef();
        term.options = expressionTerm.getOptions();
        term.setEnabled(expressionTerm.enabled());
        term.untypedAsRead = term.literal == null && term.value != null && !term.value.isEmpty();
        return term;
    }

    /// @return The term as it is to be saved: with its literal if it is typed, else its plain text.
    public ExpressionTerm toExpressionTerm() {
        final ExpressionTerm.Builder builder = ExpressionTerm.builder()
                .enabled(isEnabled())
                .field(field)
                .condition(condition)
                .docRef(docRef)
                .options(options);
        if (literal != null) {
            builder.literal(literal).takesParams(takesParams);
        } else {
            builder.value(StringUtil.trimWhitespace(value));
        }
        return builder.build();
    }

    /// @return A copy of the term, with all that it holds.
    public Term copy() {
        final Term copy = new Term();
        copy.field = field;
        copy.condition = condition;
        copy.value = value;
        copy.literal = literal;
        copy.takesParams = takesParams;
        copy.docRef = docRef;
        copy.options = options;
        copy.untypedAsRead = untypedAsRead;
        copy.invalidReason = invalidReason;
        copy.note = note;
        copy.setEnabled(isEnabled());
        return copy;
    }

    /// Writes what is typed in the editor's boxes into the term. If the field, the condition and the boxes are as
    /// the term shows them ([#getBoxes]) nothing changes, so a term that isn't edited keeps what it was saved with.
    /// Otherwise its value is written as a literal of the field's type, or, if what is typed can't be, kept as it
    /// is typed, with the reason ([#getInvalidReason]). A term whose `${x}` is text, as StroomQL writes it, keeps it
    /// as text while its value isn't edited, though its field or condition is.
    ///
    /// @param field     The name of the field.
    /// @param condition The condition.
    /// @param type      The type of the field, or null if it isn't known.
    /// @param boxes     The text of each box, or the name of the document or user chosen.
    public void write(final String field,
                      final Condition condition,
                      final FieldType type,
                      final List<String> boxes) {
        final boolean sameValue = boxes.equals(getBoxes());
        if (Objects.equals(field, this.field) && condition == this.condition && sameValue) {
            return;
        }
        this.field = field;
        this.condition = condition;
        takesParams = takesParams || !sameValue;
        final String typed = StringUtil.trimWhitespace(String.join(",", boxes));
        try {
            literal = TermLiterals.write(type, condition, boxes, takesParams);
            value = literal == null
                    ? typed
                    : ExpressionTerm.builder().literal(literal).build().getValue();
            invalidReason = null;
        } catch (final IllegalArgumentException e) {
            literal = null;
            value = typed;
            invalidReason = e.getMessage();
        }
        note = untypedAsRead && invalidReason == null
                ? TermLiterals.noteForOldTerm(type, condition, boxes)
                : null;
    }

    /// Gives what [#write] would note of what is typed, without writing it, so that the note shows as it is
    /// typed.
    ///
    /// @param field     The name of the field.
    /// @param condition The condition.
    /// @param type      The type of the field, or null if it isn't known.
    /// @param boxes     The text of each box.
    /// @return The note, or null for none.
    public String noteFor(final String field,
                          final Condition condition,
                          final FieldType type,
                          final List<String> boxes) {
        if (!untypedAsRead) {
            return null;
        } else if (Objects.equals(field, this.field) && condition == this.condition && boxes.equals(getBoxes())) {
            return note;
        } else if (TermLiterals.reason(type, condition, boxes) != null) {
            return null;
        }
        return TermLiterals.noteForOldTerm(type, condition, boxes);
    }

    /// @return The text of the editor's boxes that show the term's value: one, or two for `between`.
    public List<String> getBoxes() {
        if (literal != null) {
            return TermLiterals.boxes(condition, literal);
        } else if (value == null || value.isEmpty()) {
            return new ArrayList<>();
        } else if (Condition.BETWEEN.equals(condition)) {
            // Trimmed, as the editor's boxes are, so that a term that isn't edited isn't taken to be
            final List<String> boxes = new ArrayList<>();
            for (final String part : value.split(",", -1)) {
                boxes.add(StringUtil.trimWhitespace(part));
            }
            return boxes;
        }
        return List.of(value);
    }

    public String getField() {
        return field;
    }

    public void setField(final String field) {
        this.field = field;
    }

    public Condition getCondition() {
        return condition;
    }

    public void setCondition(final Condition condition) {
        this.condition = condition;
    }

    /// @return The value as plain text: that of its literal, or as it was saved or typed.
    public String getValue() {
        return value;
    }

    /// Sets the value as plain text, untyped, as a value chosen from a list is.
    ///
    /// @param value The value.
    public void setValue(final String value) {
        this.value = value;
        this.literal = null;
        this.invalidReason = null;
    }

    /// @return The literal of StroomQL that the value is, or null if it is plain text.
    public String getLiteral() {
        return literal;
    }

    /// @return False if a `${x}` in the literal is text, as StroomQL writes text with `${` in it.
    public boolean takesParams() {
        return takesParams;
    }

    @Override
    public String getInvalidReason() {
        return invalidReason;
    }

    /// @return What an old term means now that its value is typed, as that `*` is no longer a wildcard, or null
    /// if it means what it did.
    public String getNote() {
        return note;
    }

    public DocRef getDocRef() {
        return docRef;
    }

    public void setDocRef(final DocRef docRef) {
        this.docRef = docRef;
    }

    /// @return The field-level query options that differ from their defaults, or null if there are none.
    public Map<String, String> getOptions() {
        return options;
    }

    /// @param options The field-level query options that differ from their defaults, or null for none.
    public void setOptions(final Map<String, String> options) {
        this.options = options;
    }

    @Override
    public String toString() {
        final StringBuilder sb = new StringBuilder();
        if (field != null) {
            sb.append(field);
            sb.append(" ");
        }
        if (condition != null) {
            sb.append(condition.getDisplayValue());
            sb.append(" ");
        }
        if (Condition.IN_DICTIONARY.equals(condition)
            || Condition.IN_FOLDER.equals(condition)
            || Condition.IS_DOC_REF.equals(condition)) {
            if (docRef != null && docRef.getName() != null) {
                sb.append(docRef.getName());
            }
        } else if (literal != null) {
            // As it is written, so that its type shows, and the values of in, such as ('a, b', 'c'), are told apart.
            sb.append(literal);
        } else if (value != null) {
            sb.append(value);
        }
        return sb.toString();
    }
}

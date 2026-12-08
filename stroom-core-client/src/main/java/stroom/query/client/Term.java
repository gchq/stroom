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
import stroom.util.shared.StringUtil;

import java.util.Map;
import java.util.Objects;

public final class Term extends Item {

    private String field;
    private Condition condition;
    private String value;
    private String literal;
    // The field and condition that the literal was given with, as it fits them alone.
    private String literalField;
    private Condition literalCondition;
    private DocRef docRef;
    private Map<String, String> options;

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

    public String getValue() {
        return value;
    }

    public void setValue(final String value) {
        this.value = value;
    }

    /// @return The literal of StroomQL that the value was given as, or null if it was plain text. It is kept
    /// while the value is its plain text, so that saving a term that isn't changed keeps the literal.
    public String getLiteral() {
        return literal;
    }

    /// Sets the literal of StroomQL that the value was given as, with the term's field and condition as they are
    /// now, which it fits.
    ///
    /// @param literal The literal, or null if the value was plain text.
    public void setLiteral(final String literal) {
        this.literal = literal;
        this.literalField = field;
        this.literalCondition = condition;
    }

    /// @return The literal that the value was given as, while the value is still its plain text and the field and
    /// condition are those it was given with, or null if it has none or any of them has been edited, so that the
    /// value is now plain text.
    public String getCurrentLiteral() {
        if (literal == null || !Objects.equals(field, literalField) || condition != literalCondition) {
            return null;
        }
        final String text = StringUtil.trimWhitespace(ExpressionTerm.builder().literal(literal).build().getValue());
        return Objects.equals(text, StringUtil.trimWhitespace(value))
                ? literal
                : null;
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
        if (Condition.IN_DICTIONARY.equals(condition)) {
            if (docRef != null && docRef.getName() != null) {
                sb.append(docRef.getName());
            }
        } else if (Condition.IN_FOLDER.equals(condition)) {
            if (docRef != null && docRef.getName() != null) {
                sb.append(docRef.getName());
            }
        } else if (Condition.IS_DOC_REF.equals(condition)) {
            if (docRef != null && docRef.getName() != null) {
                sb.append(docRef.getName());
            }
        } else if (getCurrentLiteral() != null) {
            // As it is written, so that the values of in, such as ('a, b', 'c'), are told apart.
            sb.append(getCurrentLiteral());
        } else if (value != null) {
            sb.append(value);
        }
        return sb.toString();
    }
}

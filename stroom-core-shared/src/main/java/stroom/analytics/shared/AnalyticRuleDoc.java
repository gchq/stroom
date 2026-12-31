/*
 * Copyright 2018 Crown Copyright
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

package stroom.analytics.shared;

import stroom.docref.DocRef;
import stroom.docs.shared.Description;
import stroom.docstore.shared.DocumentType;
import stroom.docstore.shared.DocumentTypeRegistry;
import stroom.query.api.Param;
import stroom.query.api.TimeRange;
import stroom.query.api.UserTimeZone;
import stroom.query.shared.QueryTablePreferences;

import com.fasterxml.jackson.annotation.JsonCreator;
import com.fasterxml.jackson.annotation.JsonInclude;
import com.fasterxml.jackson.annotation.JsonInclude.Include;
import com.fasterxml.jackson.annotation.JsonProperty;
import com.fasterxml.jackson.annotation.JsonPropertyOrder;

import java.util.List;
import java.util.Objects;

@Description(
    """
    Defines an analytic rule which can be run to alert on events meeting a criteria.
    The criteria is defined using a StroomQL query.
    The analytic can be processed in different ways:
    * Streaming
    * Table Builder
    * Scheduled Query
    """)
@JsonPropertyOrder(alphabetic = true)
@JsonInclude(Include.NON_NULL)
public class AnalyticRuleDoc extends AbstractAnalyticRuleDoc {

    public static final String TYPE = "AnalyticRule";
    public static final DocumentType DOCUMENT_TYPE = DocumentTypeRegistry.ANALYTIC_RULE_DOCUMENT_TYPE;

    private static final boolean INCLUDE_RULE_DOCUMENTATION_DEFAULT_VALUE = true;

    /**
     * The includeRuleDocumentation field determines whether a rule's documentation
     * will be included in any detections that it produces.
     */
    @JsonProperty
    private final boolean includeRuleDocumentation;

    /**
     * A rule's level denotes its severity.
     * A high level rule detection should be prioritised over a low level rule detection.
     */
    @JsonProperty
    private final AnalyticRuleLevel level;

    /**
     * A rule's status denotes how reliable it is.
     */
    @JsonProperty
    private final AnalyticRuleStatus status;

    @SuppressWarnings("checkstyle:linelength")
    @JsonCreator
    public AnalyticRuleDoc(@JsonProperty("uuid") final String uuid,
                           @JsonProperty("name") final String name,
                           @JsonProperty("version") final String version,
                           @JsonProperty("createTimeMs") final Long createTimeMs,
                           @JsonProperty("updateTimeMs") final Long updateTimeMs,
                           @JsonProperty("createUser") final String createUser,
                           @JsonProperty("updateUser") final String updateUser,
                           @JsonProperty("description") final String description,
                           @JsonProperty("languageVersion") final QueryLanguageVersion languageVersion,
                           @JsonProperty("parameters") final List<Param> parameters,
                           @JsonProperty("timeRange") final TimeRange timeRange,
                           @JsonProperty("query") final String query,
                           @JsonProperty("analyticProcessType") final AnalyticProcessType analyticProcessType,
                           @JsonProperty("analyticProcessConfig") final AnalyticProcessConfig analyticProcessConfig,
                           @Deprecated @JsonProperty("analyticNotificationConfig") final NotificationConfig analyticNotificationConfig,
                           @JsonProperty("notifications") final List<NotificationConfig> notifications,
                           @JsonProperty("errorFeed") final DocRef errorFeed,
                           @JsonProperty("rememberNotifications") final Boolean rememberNotifications,
                           @JsonProperty("suppressDuplicateNotifications") final Boolean suppressDuplicateNotifications,
                           @JsonProperty("duplicateNotificationConfig") final DuplicateNotificationConfig duplicateNotificationConfig,
                           @JsonProperty("queryTablePreferences") final QueryTablePreferences queryTablePreferences,
                           @JsonProperty("timeZone") final UserTimeZone timeZone,
                           @JsonProperty("includeRuleDocumentation") final Boolean includeRuleDocumentation,
                           @JsonProperty("level") final AnalyticRuleLevel level,
                           @JsonProperty("status") final AnalyticRuleStatus status) {
        super(TYPE, uuid,
                name,
                version,
                createTimeMs,
                updateTimeMs,
                createUser,
                updateUser,
                description,
                languageVersion,
                parameters,
                timeRange,
                query,
                analyticProcessType,
                analyticProcessConfig,
                analyticNotificationConfig,
                notifications,
                errorFeed,
                rememberNotifications,
                suppressDuplicateNotifications,
                duplicateNotificationConfig,
                queryTablePreferences,
                timeZone);
        this.includeRuleDocumentation = includeRuleDocumentation == null
                ? INCLUDE_RULE_DOCUMENTATION_DEFAULT_VALUE
                : includeRuleDocumentation;
        this.level = level;
        this.status = status;
    }

    public boolean isIncludeRuleDocumentation() {
        return includeRuleDocumentation;
    }

    public AnalyticRuleLevel getLevel() {
        return level;
    }

    public AnalyticRuleStatus getStatus() {
        return status;
    }

    /**
     * @return A new builder for creating a {@link DocRef} for this document's type.
     */
    public static DocRef.TypedBuilder buildDocRef() {
        return DocRef.builder(TYPE);
    }

    @Override
    public boolean equals(final Object o) {
        if (o == null || getClass() != o.getClass()) {
            return false;
        }
        if (!super.equals(o)) {
            return false;
        }
        final AnalyticRuleDoc that = (AnalyticRuleDoc) o;
        return includeRuleDocumentation == that.includeRuleDocumentation &&
               level == that.level &&
               status == that.status;
    }

    @Override
    public int hashCode() {
        return Objects.hash(super.hashCode(), includeRuleDocumentation, level, status);
    }

    @Override
    public String toString() {
        return "AnalyticRuleDoc{" +
               "includeRuleDocumentation=" + includeRuleDocumentation +
               ", level=" + level +
               ", status=" + status +
               '}';
    }

    public Builder copy() {
        return new Builder(this);
    }

    public static Builder builder() {
        return new Builder();
    }

    public static class Builder extends AbstractAnalyticRuleDocBuilder<AnalyticRuleDoc, Builder> {

        boolean includeRuleDocumentation = INCLUDE_RULE_DOCUMENTATION_DEFAULT_VALUE;
        AnalyticRuleLevel level;
        AnalyticRuleStatus status;

        public Builder() {
        }

        public Builder(final AnalyticRuleDoc doc) {
            super(doc);
            this.includeRuleDocumentation = doc.includeRuleDocumentation;
            this.level = doc.level;
            this.status = doc.status;
        }

        public Builder includeRuleDocumentation(final boolean includeRuleDocumentation) {
            this.includeRuleDocumentation = includeRuleDocumentation;
            return self();
        }

        public Builder level(final AnalyticRuleLevel level) {
            this.level = level;
            return self();
        }

        public Builder status(final AnalyticRuleStatus status) {
            this.status = status;
            return self();
        }

        @Override
        protected Builder self() {
            return this;
        }

        @Override
        public AnalyticRuleDoc build() {
            return new AnalyticRuleDoc(
                    uuid,
                    name,
                    version,
                    createTimeMs,
                    updateTimeMs,
                    createUser,
                    updateUser,
                    description,
                    languageVersion,
                    parameters,
                    timeRange,
                    query,
                    analyticProcessType,
                    analyticProcessConfig,
                    null,
                    notifications,
                    errorFeed,
                    false,
                    false,
                    duplicateNotificationConfig,
                    queryTablePreferences,
                    timeZone,
                    includeRuleDocumentation,
                    level,
                    status);
        }
    }
}

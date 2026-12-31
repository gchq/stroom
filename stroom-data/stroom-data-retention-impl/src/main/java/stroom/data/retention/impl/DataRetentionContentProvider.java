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

package stroom.data.retention.impl;

import stroom.data.retention.shared.DataRetentionRule;
import stroom.data.retention.shared.DataRetentionRules;
import stroom.docref.DocRef;
import stroom.meta.shared.MetaFields;
import stroom.query.api.ExpressionOperator;
import stroom.query.check.SavedQueryContent;
import stroom.query.check.SavedQueryContentProvider;
import stroom.util.shared.NullSafe;

import jakarta.inject.Inject;

import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import java.util.Optional;
import java.util.function.UnaryOperator;

/// Gives the checker of StroomQL the expression of each data retention rule, whose terms are of the fields of the
/// stream store, and saves them again when the checker fixes them.
public class DataRetentionContentProvider implements SavedQueryContentProvider {

    private final DataRetentionRulesService dataRetentionRulesService;

    /// @param dataRetentionRulesService The data retention rules.
    @Inject
    public DataRetentionContentProvider(final DataRetentionRulesService dataRetentionRulesService) {
        this.dataRetentionRulesService = dataRetentionRulesService;
    }

    @Override
    public void rewrite(final UnaryOperator<SavedQueryContent> rewriter) {
        final Optional<DataRetentionRules> optionalRules = dataRetentionRulesService.get();
        if (optionalRules.isEmpty()) {
            return;
        }
        final DataRetentionRules rules = optionalRules.get();
        final DocRef docRef = new DocRef(DataRetentionRules.TYPE, rules.getUuid(), "Data retention rules");
        SavedQueryContentProvider.rewriteOne(docRef, () -> {
            final List<DataRetentionRule> rewritten = new ArrayList<>();
            boolean changed = false;
            for (final DataRetentionRule rule : NullSafe.list(rules.getRules())) {
                if (rule != null && rule.getExpression() != null) {
                    final ExpressionOperator expression = rewriter.apply(SavedQueryContent.tree(docRef,
                            "rule " + rule.getRuleNumber() + " '" + rule.getName() + "'",
                            rule.getExpression(),
                            MetaFields.STREAM_STORE_DOC_REF)).tree();
                    if (Objects.equals(expression, rule.getExpression())) {
                        rewritten.add(rule);
                    } else {
                        rewritten.add(new DataRetentionRule(rule.getRuleNumber(), rule.getCreationTime(),
                                rule.getName(), rule.isEnabled(), expression, rule.getAge(), rule.getTimeUnit(),
                                rule.isForever()));
                        changed = true;
                    }
                } else {
                    rewritten.add(rule);
                }
            }
            return changed
                    ? () -> dataRetentionRulesService.writeDocument(rules.copy().rules(rewritten).build())
                    : null;
        }, rewriter);
    }
}

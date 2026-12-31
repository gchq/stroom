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

package stroom.receive.rules.impl;

import stroom.query.api.ExpressionOperator;
import stroom.query.check.SavedQueryContent;
import stroom.query.check.SavedQueryContentProvider;
import stroom.receive.rules.shared.ReceiveDataRule;
import stroom.util.shared.NullSafe;

import jakarta.inject.Inject;

import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import java.util.function.UnaryOperator;

/// Gives the checker of StroomQL the expression of each receipt rule, whose terms are of the fields that the rules
/// document gives itself, and saves them again when the checker fixes them.
public class ReceiveDataRulesContentProvider implements SavedQueryContentProvider {

    private final ReceiveDataRuleSetStore receiveDataRuleSetStore;

    /// @param receiveDataRuleSetStore The receipt rules.
    @Inject
    public ReceiveDataRulesContentProvider(final ReceiveDataRuleSetStore receiveDataRuleSetStore) {
        this.receiveDataRuleSetStore = receiveDataRuleSetStore;
    }

    @Override
    public void rewrite(final UnaryOperator<SavedQueryContent> rewriter) {
        SavedQueryContentProvider.rewriteDocs(receiveDataRuleSetStore.list(), receiveDataRuleSetStore::readDocument,
                (docRef, rules, r) -> {
                    final List<ReceiveDataRule> rewritten = new ArrayList<>();
                    boolean changed = false;
                    for (final ReceiveDataRule rule : NullSafe.list(rules.getRules())) {
                        if (rule != null && rule.getExpression() != null) {
                            final ExpressionOperator expression = r.apply(SavedQueryContent.tree(docRef,
                                    "rule " + rule.getRuleNumber() + " '" + rule.getName() + "'",
                                    rule.getExpression(),
                                    NullSafe.list(rules.getFields()))).tree();
                            if (Objects.equals(expression, rule.getExpression())) {
                                rewritten.add(rule);
                            } else {
                                rewritten.add(rule.copy().withExpression(expression).build());
                                changed = true;
                            }
                        } else {
                            rewritten.add(rule);
                        }
                    }
                    return changed
                            ? rules.copy().rules(rewritten).build()
                            : rules;
                }, receiveDataRuleSetStore::writeDocument, rewriter);
    }
}

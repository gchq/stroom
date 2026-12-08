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

import stroom.query.check.SavedQueryContent;
import stroom.query.check.SavedQueryContentProvider;
import stroom.receive.rules.shared.ReceiveDataRule;
import stroom.util.shared.NullSafe;

import jakarta.inject.Inject;

import java.util.function.Consumer;

/// Gives the checker of StroomQL the expression of each receipt rule, whose terms are of the fields that the rules
/// document gives itself.
public class ReceiveDataRulesContentProvider implements SavedQueryContentProvider {

    private final ReceiveDataRuleSetStore receiveDataRuleSetStore;

    /// @param receiveDataRuleSetStore The receipt rules.
    @Inject
    public ReceiveDataRulesContentProvider(final ReceiveDataRuleSetStore receiveDataRuleSetStore) {
        this.receiveDataRuleSetStore = receiveDataRuleSetStore;
    }

    @Override
    public void forEach(final Consumer<SavedQueryContent> consumer) {
        SavedQueryContentProvider.forEachDoc(receiveDataRuleSetStore.list(), receiveDataRuleSetStore::readDocument,
                (docRef, rules) -> {
                    for (final ReceiveDataRule rule : NullSafe.list(rules.getRules())) {
                        if (rule != null && rule.getExpression() != null) {
                            consumer.accept(SavedQueryContent.tree(docRef,
                                    "rule " + rule.getRuleNumber() + " '" + rule.getName() + "'",
                                    rule.getExpression(),
                                    NullSafe.list(rules.getFields())));
                        }
                    }
                }, consumer);
    }
}

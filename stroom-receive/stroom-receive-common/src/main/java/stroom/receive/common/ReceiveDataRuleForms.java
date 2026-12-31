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

package stroom.receive.common;

import stroom.query.api.ExpressionCondition;
import stroom.query.api.ExpressionItem;
import stroom.query.api.ExpressionOperator;
import stroom.query.api.ExpressionTerm;
import stroom.receive.rules.shared.HashedReceiveDataRules;
import stroom.receive.rules.shared.ReceiveAction;
import stroom.receive.rules.shared.ReceiveDataRule;
import stroom.receive.rules.shared.ReceiveDataRules;
import stroom.util.logging.LambdaLogger;
import stroom.util.logging.LambdaLoggerFactory;
import stroom.util.shared.NullSafe;

import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.atomic.AtomicReference;

/// The forms in which receipt rules are sent to proxies. A proxy of this version asks for the typed form, with the
/// literals of terms and condition items as they are saved. Any other request, as an older proxy's, gets the old
/// form, which such a proxy can read: the value of each term as plain text, and no condition item, which it can't
/// work out. So that an older proxy refuses more rather than less, a rule that drops or rejects has each condition
/// item read as whichever of true or false makes the rule match more, and a rule that receives is left out, so that
/// what it would receive falls to the rules after it; failing would leave every proxy with no new rules.
public final class ReceiveDataRuleForms {

    private static final LambdaLogger LOGGER = LambdaLoggerFactory.getLogger(ReceiveDataRuleForms.class);
    // The version of the rules whose changes for the old form were last logged, so that each poll doesn't log them.
    private static final AtomicReference<String> LOGGED_VERSION = new AtomicReference<>();

    private ReceiveDataRuleForms() {
        // Utility class.
    }

    /// Gives hashed rules in the old form, which an older proxy can read.
    ///
    /// @param hashedRules The rules in the typed form, or null.
    /// @return The rules in the old form, or null if there were none.
    public static HashedReceiveDataRules inOldForm(final HashedReceiveDataRules hashedRules) {
        if (hashedRules == null) {
            return null;
        }
        return new HashedReceiveDataRules(
                hashedRules.getSnapshotTimeEpochMs(),
                inOldForm(hashedRules.getReceiveDataRules()),
                hashedRules.getUuidToFlattenedDictMap(),
                hashedRules.getFieldNameToSaltMap(),
                hashedRules.getHashAlgorithm());
    }

    /// Gives rules in the old form, which an older proxy can read: the values of their terms as plain text, and
    /// without any rule that has an enabled condition item, whose leaving out is logged.
    ///
    /// @param receiveDataRules The rules.
    /// @return The rules in the old form.
    public static ReceiveDataRules inOldForm(final ReceiveDataRules receiveDataRules) {
        final String version = receiveDataRules.getUuid() + ":" + receiveDataRules.getUpdateTimeMs();
        final boolean log = !version.equals(LOGGED_VERSION.getAndSet(version));
        final List<ReceiveDataRule> rules = new ArrayList<>();
        for (final ReceiveDataRule rule : NullSafe.list(receiveDataRules.getRules())) {
            final ExpressionOperator oldForm = inOldForm(rule, log);
            if (oldForm != null) {
                rules.add(ReceiveDataRule.copy(rule).withExpression(oldForm).build());
            }
        }
        return receiveDataRules.copy().rules(rules).build();
    }

    // A rule's expression in the old form, or null if the rule is left out. A rule with an enabled condition item
    // that receives is left out, and one that drops or rejects has each condition item read as whatever makes it
    // match more, which may make it match everything, or nothing, when it is left out too.
    private static ExpressionOperator inOldForm(final ReceiveDataRule rule, final boolean log) {
        final ExpressionOperator expression = rule.getExpression() == null
                ? ExpressionOperator.builder().build()
                : rule.getExpression();
        if (!hasCondition(expression)) {
            return (ExpressionOperator) inOldForm(expression);
        }
        if (ReceiveAction.RECEIVE.equals(rule.getAction())) {
            if (log) {
                LOGGER.warn("Receipt rule {} is not sent to a proxy that asks for the old form of the rules, as it "
                            + "receives and has a condition that isn't a field compared with a value, which such a "
                            + "proxy can't read", rule.getRuleNumber());
            }
            return null;
        }
        final Folded folded = widened(expression, true);
        if (log) {
            LOGGER.warn("Receipt rule {} is sent to a proxy that asks for the old form of the rules with each "
                        + "condition that isn't a field compared with a value read so that the rule matches more, as "
                        + "such a proxy can't read one", rule.getRuleNumber());
        }
        if (Boolean.TRUE.equals(folded.constant())) {
            return ExpressionOperator.builder().build();
        } else if (Boolean.FALSE.equals(folded.constant())) {
            return null;
        }
        return (ExpressionOperator) folded.item();
    }

    // An item in the old form with each enabled condition item read as true where that makes the rule match more,
    // and as false under a not, where false does, and the logic of and, or and not worked out over them. A not of
    // several children is none of them.
    private static Folded widened(final ExpressionItem item, final boolean positive) {
        if (!item.enabled()) {
            return new Folded(item instanceof ExpressionCondition
                    ? null
                    : inOldForm(item), null);
        }
        return switch (item) {
            case final ExpressionCondition ignored -> new Folded(null, positive);
            case final ExpressionOperator operator -> widenedOperator(operator, positive);
            default -> new Folded(inOldForm(item), null);
        };
    }

    private static Folded widenedOperator(final ExpressionOperator operator, final boolean positive) {
        final boolean not = ExpressionOperator.Op.NOT.equals(operator.op());
        final boolean and = ExpressionOperator.Op.AND.equals(operator.op());
        final List<ExpressionItem> children = new ArrayList<>();
        boolean anyEnabled = false;
        boolean droppedConstant = false;
        for (final ExpressionItem child : NullSafe.list(operator.getChildren())) {
            final Folded folded = widened(child, not != positive);
            if (folded.constant() == null) {
                if (folded.item() != null) {
                    children.add(folded.item());
                    anyEnabled |= folded.item().enabled();
                }
            } else if (folded.constant() != and) {
                // False in an and, or true in an or or under a not, decides it.
                return new Folded(null, not != folded.constant());
            } else {
                droppedConstant = true;
            }
        }
        if (droppedConstant && !anyEnabled) {
            // Every enabled child was true in an and, or false in an or or under a not.
            return new Folded(null, and || not);
        }
        return new Folded(operator.copy().children(children).build(), null);
    }

    // Whether an item has an enabled condition item. A disabled one, or one under a disabled operator, changes
    // nothing, as a disabled root matches everything.
    private static boolean hasCondition(final ExpressionItem item) {
        if (!item.enabled()) {
            return false;
        }
        return switch (item) {
            case final ExpressionOperator operator -> NullSafe.list(operator.getChildren())
                    .stream()
                    .anyMatch(child -> child.enabled() && hasCondition(child));
            case final ExpressionCondition ignored -> true;
            default -> false;
        };
    }

    // An item with the values of its terms as plain text. A disabled condition item, which changes nothing, is left
    // out, as an older proxy can't read one.
    private static ExpressionItem inOldForm(final ExpressionItem item) {
        return switch (item) {
            case final ExpressionOperator operator -> operator.copy()
                    .children(NullSafe.list(operator.getChildren())
                            .stream()
                            .filter(child -> !(child instanceof ExpressionCondition))
                            .map(ReceiveDataRuleForms::inOldForm)
                            .toList())
                    .build();
            case final ExpressionTerm term when term.hasLiteral() -> term.copy().value(term.getValue()).build();
            default -> item;
        };
    }

    // An item in the old form, or a constant that it was worked out to, true or false.
    private record Folded(ExpressionItem item, Boolean constant) {

    }
}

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

/// A text that a regex may read only so many characters of: past them, reading one more throws [OverBudget], so a
/// regex that backtracks too much on a text is stopped and told apart from one that doesn't match (the old regexes
/// of the rewrites of 2026-12-08 on texts they are exponential or quadratic on).
public final class BudgetText implements CharSequence {

    private final String text;
    private final long[] left;

    /// @param text   The text.
    /// @param budget How many characters may be read in all.
    public BudgetText(final String text, final long budget) {
        this(text, new long[]{budget});
    }

    private BudgetText(final String text, final long[] left) {
        this.text = text;
        this.left = left;
    }

    @Override
    public int length() {
        return text.length();
    }

    @Override
    public char charAt(final int index) {
        if (--left[0] < 0) {
            throw new OverBudget();
        }
        return text.charAt(index);
    }

    @Override
    public CharSequence subSequence(final int start, final int end) {
        return new BudgetText(text.substring(start, end), left);
    }

    @Override
    public String toString() {
        return text;
    }

    /// Thrown when a regex reads more of a text than its budget.
    public static final class OverBudget extends RuntimeException {

        /// A regex over its budget.
        public OverBudget() {
            super("over budget", null, false, false);
        }
    }
}

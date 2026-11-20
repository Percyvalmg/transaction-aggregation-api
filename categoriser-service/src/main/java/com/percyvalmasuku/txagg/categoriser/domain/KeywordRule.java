package com.percyvalmasuku.txagg.categoriser.domain;

import java.util.Objects;

/**
 * One keyword rule: a description holding the keyword as a whole word, in any letter case, is of
 * the rule's category. A word is bounded by the start or end of the description or by any
 * character that is not a letter or a digit, so the keyword {@code rent} matches "Monthly RENT."
 * and not "parent". A keyword of several words, such as {@code own account}, matches as a phrase.
 *
 * @param keyword the word or phrase; not blank, no leading or trailing white space
 * @param categoryCode the category of a matching description
 * @param priority the larger, the earlier the rule is tried; unique within a ruleset
 */
public record KeywordRule(String keyword, CategoryCode categoryCode, int priority) {

    public KeywordRule {
        Objects.requireNonNull(keyword, "keyword");
        Objects.requireNonNull(categoryCode, "categoryCode");
        if (keyword.isBlank() || !keyword.strip().equals(keyword)) {
            throw new IllegalArgumentException("keyword is blank or has outer white space: '" + keyword + "'");
        }
    }

    /** Whether the description holds the keyword as a whole word, ignoring letter case. */
    public boolean matches(String description) {
        if (description == null) {
            return false;
        }
        int length = keyword.length();
        for (int start = 0; start + length <= description.length(); start++) {
            if (description.regionMatches(true, start, keyword, 0, length)
                    && isBoundaryBefore(description, start)
                    && isBoundaryAfter(description, start + length)) {
                return true;
            }
        }
        return false;
    }

    private static boolean isBoundaryBefore(String text, int index) {
        return index == 0 || !Character.isLetterOrDigit(text.codePointBefore(index));
    }

    private static boolean isBoundaryAfter(String text, int index) {
        return index == text.length() || !Character.isLetterOrDigit(text.codePointAt(index));
    }
}

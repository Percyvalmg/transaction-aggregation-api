package com.percyvalmasuku.txagg.categoriser.domain;

import java.util.List;
import java.util.Map;
import java.util.Objects;

/**
 * The global rules as stored, with their version. The version rises whenever the MCC mapping or the
 * keyword rules change, and every result carries it (AD-6).
 *
 * @param version positive
 * @param mccMapping the category of each merchant category code
 * @param keywordRules the keyword rules
 */
public record Ruleset(int version, Map<String, CategoryCode> mccMapping, List<KeywordRule> keywordRules) {

    public Ruleset {
        requirePositive(version);
        mccMapping = Map.copyOf(Objects.requireNonNull(mccMapping, "mccMapping"));
        keywordRules = List.copyOf(Objects.requireNonNull(keywordRules, "keywordRules"));
    }

    static void requirePositive(int rulesetVersion) {
        if (rulesetVersion < 1) {
            throw new IllegalArgumentException("a ruleset version is positive: " + rulesetVersion);
        }
    }
}

package com.percyvalmasuku.txagg.categoriser.adapter.out.persistence;

import com.percyvalmasuku.txagg.categoriser.application.RulesetRepository;
import com.percyvalmasuku.txagg.categoriser.domain.CategoryCode;
import com.percyvalmasuku.txagg.categoriser.domain.KeywordRule;
import com.percyvalmasuku.txagg.categoriser.domain.Ruleset;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.stream.Collectors;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;
import org.springframework.transaction.annotation.Isolation;
import org.springframework.transaction.annotation.Transactional;

/**
 * Reads {@code ruleset_version}, {@code mcc_mapping} and {@code keyword_rule} in one snapshot, so
 * the version always belongs to the rules read with it. The rule tables have no foreign key to
 * {@code category} (see {@code V2__rules.sql}), so a rule naming a category the taxonomy lacks is
 * refused here.
 */
@Repository
public class JdbcRulesetRepository implements RulesetRepository {

    private static final String DANGLING = """
            select category_code from mcc_mapping where category_code not in (select code from category)
            union
            select category_code from keyword_rule where category_code not in (select code from category)
            union
            select cast(:fallback as text) where cast(:fallback as text) not in (select code from category)
            order by 1""";

    private final JdbcClient jdbc;

    public JdbcRulesetRepository(JdbcClient jdbc) {
        this.jdbc = jdbc;
    }

    @Override
    @Transactional(readOnly = true, isolation = Isolation.REPEATABLE_READ)
    public Ruleset current() {
        List<String> dangling = jdbc.sql(DANGLING)
                .param("fallback", CategoryCode.UNCATEGORISED.value())
                .query(String.class)
                .list();
        if (!dangling.isEmpty()) {
            throw new IllegalStateException(
                    "rules or the fallback name categories the taxonomy does not have: " + dangling);
        }
        int version = Objects.requireNonNull(
                jdbc.sql("select version from ruleset_version").query(Integer.class).single(),
                "ruleset_version has no version");
        Map<String, CategoryCode> mccMapping = jdbc.sql("select mcc, category_code from mcc_mapping")
                .query((rs, row) -> Map.entry(rs.getString("mcc"), new CategoryCode(rs.getString("category_code"))))
                .list()
                .stream()
                .collect(Collectors.toMap(Map.Entry::getKey, Map.Entry::getValue));
        List<KeywordRule> keywordRules = jdbc.sql("select keyword, category_code, priority from keyword_rule")
                .query((rs, row) -> new KeywordRule(
                        rs.getString("keyword"), new CategoryCode(rs.getString("category_code")), rs.getInt("priority")))
                .list();
        return new Ruleset(version, mccMapping, keywordRules);
    }
}

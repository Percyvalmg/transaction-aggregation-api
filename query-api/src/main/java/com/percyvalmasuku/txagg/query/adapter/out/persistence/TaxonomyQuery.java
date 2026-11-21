package com.percyvalmasuku.txagg.query.adapter.out.persistence;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;

/**
 * The taxonomy as {@link TaxonomySeed} copied it (AD-13: read endpoints call it directly): every
 * group with its categories, both in the display order of the taxonomy file.
 */
@Repository
public class TaxonomyQuery {

    private static final String SELECT = """
            select g.code as group_code, g.name as group_name,
                   c.code, c.name, c.excluded_from_spend
              from category_group g
              join category c on c.group_code = g.code
             order by g.position, c.position""";

    private final JdbcClient jdbc;

    public TaxonomyQuery(JdbcClient jdbc) {
        this.jdbc = jdbc;
    }

    /** A group and its categories, in order. */
    public record Group(String code, String name, List<Category> categories) {}

    /** A category of a group. */
    public record Category(String code, String name, boolean excludedFromSpend) {}

    private record Row(String groupCode, String groupName, Category category) {}

    /** True when {@code code} is a category of the taxonomy, exactly as written (codes are upper case). */
    public boolean hasCategory(String code) {
        return Boolean.TRUE.equals(jdbc.sql("select exists (select 1 from category where code = :code)")
                .param("code", code)
                .query(Boolean.class)
                .single());
    }

    /** Every group with at least one category, each with its categories. */
    public List<Group> groups() {
        List<Row> rows = jdbc.sql(SELECT)
                .query((rs, n) -> new Row(rs.getString("group_code"), rs.getString("group_name"),
                        new Category(rs.getString("code"), rs.getString("name"), rs.getBoolean("excluded_from_spend"))))
                .list();
        Map<String, Group> groups = new LinkedHashMap<>();
        for (Row row : rows) {
            groups.computeIfAbsent(row.groupCode(), code -> new Group(code, row.groupName(), new ArrayList<>()))
                    .categories()
                    .add(row.category());
        }
        return groups.values().stream()
                .map(group -> new Group(group.code(), group.name(), List.copyOf(group.categories())))
                .toList();
    }
}

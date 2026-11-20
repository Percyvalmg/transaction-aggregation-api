package com.percyvalmasuku.txagg.query.adapter.out.persistence;

import java.io.IOException;
import java.io.InputStream;
import java.io.UncheckedIOException;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;
import java.util.zip.CRC32;
import org.flywaydb.core.api.MigrationVersion;
import org.flywaydb.core.api.migration.Context;
import org.flywaydb.core.api.migration.JavaMigration;
import org.springframework.core.io.ClassPathResource;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/**
 * Copies the taxonomy file of {@code contracts} into {@code category_group} and {@code category}
 * (AD-8). A repeatable migration whose checksum is the file's: Flyway runs it after the versioned
 * migrations on a fresh schema, and again whenever the file changes, so the tables follow the file
 * with no new migration. Rows are upserted by code, with their position in the file as display
 * order. Codes are never removed, so a code in the tables that the file lacks stops the migration.
 *
 * <p>Spring Boot hands every {@link JavaMigration} bean to Flyway; {@code TaxonomyConfig} declares
 * this one.
 */
public class TaxonomySeed implements JavaMigration {

    /** The taxonomy file on the classpath, from {@code contracts}. */
    public static final String RESOURCE = "taxonomy/category-taxonomy.json";

    private static final String UPSERT_GROUP = """
            insert into category_group (code, name, position) values (?, ?, ?)
            on conflict (code) do update set name = excluded.name, position = excluded.position""";
    private static final String UPSERT_CATEGORY = """
            insert into category (code, group_code, name, excluded_from_spend, position) values (?, ?, ?, ?, ?)
            on conflict (code) do update set group_code = excluded.group_code, name = excluded.name,
                excluded_from_spend = excluded.excluded_from_spend, position = excluded.position""";

    private final byte[] file;

    /** The seed of the taxonomy file of {@code contracts}. */
    public TaxonomySeed() {
        this(read(RESOURCE));
    }

    /** The seed of another file's content, to show what a changed file does. */
    public TaxonomySeed(byte[] file) {
        this.file = file.clone();
    }

    /** One group of the file, with its categories in file order. */
    record Group(String code, String name, List<Category> categories) {}

    /** One category of the file. */
    record Category(String code, String name, boolean excludedFromSpend) {}

    @Override
    public MigrationVersion getVersion() {
        return null;
    }

    @Override
    public String getDescription() {
        return "taxonomy";
    }

    @Override
    public Integer getChecksum() {
        CRC32 crc = new CRC32();
        crc.update(file);
        return (int) crc.getValue();
    }

    @Override
    public boolean canExecuteInTransaction() {
        return true;
    }

    @Override
    public void migrate(Context context) throws SQLException {
        List<Group> groups = groups();
        Connection connection = context.getConnection();
        refuseRemovedCodes(connection, "category_group",
                groups.stream().map(Group::code).toList());
        refuseRemovedCodes(connection, "category",
                groups.stream().flatMap(group -> group.categories().stream()).map(Category::code).toList());
        try (PreparedStatement upsertGroup = connection.prepareStatement(UPSERT_GROUP);
                PreparedStatement upsertCategory = connection.prepareStatement(UPSERT_CATEGORY)) {
            int groupPosition = 0;
            int categoryPosition = 0;
            for (Group group : groups) {
                upsertGroup.setString(1, group.code());
                upsertGroup.setString(2, group.name());
                upsertGroup.setInt(3, ++groupPosition);
                upsertGroup.addBatch();
                for (Category category : group.categories()) {
                    upsertCategory.setString(1, category.code());
                    upsertCategory.setString(2, group.code());
                    upsertCategory.setString(3, category.name());
                    upsertCategory.setBoolean(4, category.excludedFromSpend());
                    upsertCategory.setInt(5, ++categoryPosition);
                    upsertCategory.addBatch();
                }
            }
            // Groups first: a category refers to its group.
            upsertGroup.executeBatch();
            upsertCategory.executeBatch();
        }
    }

    /**
     * The groups of the file in order. A missing, mistyped or blank field, a group without
     * categories or a repeated code fails rather than defaults or silently overwrites.
     */
    List<Group> groups() {
        JsonNode groups = JsonMapper.shared().readTree(file).required("groups");
        if (!groups.isArray() || groups.isEmpty()) {
            throw new IllegalStateException(RESOURCE + " has no groups");
        }
        Set<String> groupCodes = new HashSet<>();
        Set<String> categoryCodes = new HashSet<>();
        List<Group> result = new ArrayList<>();
        for (JsonNode group : groups) {
            String groupCode = unique(text(group, "code"), groupCodes);
            JsonNode members = group.required("categories");
            if (!members.isArray() || members.isEmpty()) {
                throw new IllegalStateException(RESOURCE + ": group " + groupCode + " has no categories");
            }
            List<Category> categories = new ArrayList<>();
            for (JsonNode category : members) {
                JsonNode excluded = category.required("excludedFromSpend");
                if (!excluded.isBoolean()) {
                    throw new IllegalStateException(RESOURCE + ": excludedFromSpend is not a boolean");
                }
                categories.add(new Category(unique(text(category, "code"), categoryCodes),
                        text(category, "name"), excluded.booleanValue()));
            }
            result.add(new Group(groupCode, text(group, "name"), List.copyOf(categories)));
        }
        return List.copyOf(result);
    }

    private static String text(JsonNode node, String field) {
        JsonNode value = node.required(field);
        if (!value.isString() || value.stringValue().isBlank()) {
            throw new IllegalStateException(RESOURCE + ": " + field + " is not a non-blank string");
        }
        return value.stringValue();
    }

    private static String unique(String code, Set<String> seen) {
        if (!seen.add(code)) {
            throw new IllegalStateException(RESOURCE + ": code " + code + " appears twice");
        }
        return code;
    }

    private static void refuseRemovedCodes(Connection connection, String table, List<String> fileCodes)
            throws SQLException {
        Set<String> removed = new LinkedHashSet<>();
        // The table name is one of two constants of this class, never input.
        try (PreparedStatement select = connection.prepareStatement("select code from " + table); // NOSONAR java:S2077
                ResultSet rows = select.executeQuery()) {
            while (rows.next()) {
                removed.add(rows.getString(1));
            }
        }
        fileCodes.forEach(removed::remove);
        if (!removed.isEmpty()) {
            throw new IllegalStateException(
                    table + " holds codes the taxonomy file no longer has, and codes are never removed: " + removed);
        }
    }

    private static byte[] read(String resource) {
        try (InputStream in = new ClassPathResource(resource).getInputStream()) {
            return in.readAllBytes();
        } catch (IOException e) {
            throw new UncheckedIOException("cannot read " + resource, e);
        }
    }
}

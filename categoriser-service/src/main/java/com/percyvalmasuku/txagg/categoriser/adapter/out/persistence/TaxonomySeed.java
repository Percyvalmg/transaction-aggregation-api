package com.percyvalmasuku.txagg.categoriser.adapter.out.persistence;

import java.io.IOException;
import java.io.InputStream;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.util.ArrayList;
import java.util.List;
import java.util.zip.CRC32;
import org.flywaydb.core.api.MigrationVersion;
import org.flywaydb.core.api.migration.Context;
import org.flywaydb.core.api.migration.JavaMigration;
import org.springframework.core.io.ClassPathResource;

/**
 * Copies the taxonomy file of {@code contracts} into {@code category_group} and {@code category}
 * (AD-8). A repeatable migration whose checksum is the file's: Flyway runs it after the versioned
 * migrations on a fresh schema, and again whenever the file changes. PostgreSQL reads the file as
 * {@code jsonb} and upserts by code, with the position in the file; the column types and
 * constraints reject a missing, mistyped or repeated value. Codes are never removed, so a code in
 * the tables that the file lacks stops the migration.
 */
public class TaxonomySeed implements JavaMigration {

    /** The taxonomy file on the classpath, from {@code contracts}. */
    public static final String RESOURCE = "taxonomy/category-taxonomy.json";

    private static final String FILE_GROUPS =
            "jsonb_array_elements(cast(? as jsonb) -> 'groups') with ordinality as gs (g, gn)";

    private static final String REMOVED_CODES = """
            select code from category_group where code not in (select g ->> 'code' from %1$s)
            union all
            select code from category where code not in (
                select c ->> 'code' from %1$s cross join lateral jsonb_array_elements(g -> 'categories') c)
            """.formatted(FILE_GROUPS);

    private static final String UPSERT_GROUPS = """
            insert into category_group (code, name, position)
            select g ->> 'code', g ->> 'name', gn from %s
            on conflict (code) do update set name = excluded.name, position = excluded.position
            """.formatted(FILE_GROUPS);

    private static final String UPSERT_CATEGORIES = """
            insert into category (code, group_code, name, excluded_from_spend, position)
            select c ->> 'code', g ->> 'code', c ->> 'name', cast(c -> 'excludedFromSpend' as boolean),
                   row_number() over (order by gn, cn)
            from %s cross join lateral jsonb_array_elements(g -> 'categories') with ordinality as cs (c, cn)
            on conflict (code) do update set group_code = excluded.group_code, name = excluded.name,
                excluded_from_spend = excluded.excluded_from_spend, position = excluded.position
            """.formatted(FILE_GROUPS);

    private final String file;

    /** The seed of the taxonomy file of {@code contracts}. */
    public TaxonomySeed() {
        this(read());
    }

    /** The seed of another file's content, to show what a changed file does. */
    public TaxonomySeed(String file) {
        this.file = file;
    }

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
        crc.update(file.getBytes(StandardCharsets.UTF_8));
        return (int) crc.getValue();
    }

    @Override
    public boolean canExecuteInTransaction() {
        return true;
    }

    @Override
    public void migrate(Context context) throws SQLException {
        Connection connection = context.getConnection();
        List<String> removed = new ArrayList<>();
        try (PreparedStatement select = connection.prepareStatement(REMOVED_CODES);
                ResultSet rows = bindFile(select, 2).executeQuery()) {
            while (rows.next()) {
                removed.add(rows.getString(1));
            }
        }
        if (!removed.isEmpty()) {
            throw new IllegalStateException(
                    "the taxonomy tables hold codes " + RESOURCE + " no longer has, and codes are never removed: "
                            + removed);
        }
        try (PreparedStatement groups = connection.prepareStatement(UPSERT_GROUPS);
                PreparedStatement categories = connection.prepareStatement(UPSERT_CATEGORIES)) {
            // Groups first: a category refers to its group.
            if (bindFile(groups, 1).executeUpdate() == 0 || bindFile(categories, 1).executeUpdate() == 0) {
                throw new IllegalStateException(RESOURCE + " has no groups or no categories");
            }
        }
    }

    /** Binds the file to each of the statement's {@code parameters}. */
    private PreparedStatement bindFile(PreparedStatement statement, int parameters) throws SQLException {
        for (int index = 1; index <= parameters; index++) {
            statement.setString(index, file);
        }
        return statement;
    }

    private static String read() {
        try (InputStream in = new ClassPathResource(RESOURCE).getInputStream()) {
            return new String(in.readAllBytes(), StandardCharsets.UTF_8);
        } catch (IOException e) {
            throw new UncheckedIOException("cannot read " + RESOURCE, e);
        }
    }
}

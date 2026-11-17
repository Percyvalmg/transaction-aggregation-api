package com.percyvalmasuku.txagg.query;

import java.io.IOException;
import java.io.Reader;
import java.io.UncheckedIOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Map;
import org.yaml.snakeyaml.Yaml;

/**
 * Integration tests run on the images compose runs and on the files compose mounts (the PostgreSQL
 * init script, the Keycloak realm). All are read from the repository, so a tag, a role or a user is
 * defined once.
 */
final class ComposeFile {

    private static final Path REPOSITORY_ROOT = findRepositoryRoot();

    private ComposeFile() {}

    /** The image, with its tag, of a service in {@code compose.yaml}. */
    @SuppressWarnings("unchecked")
    static String image(String service) {
        try (Reader reader = Files.newBufferedReader(REPOSITORY_ROOT.resolve("compose.yaml"))) {
            Map<String, Object> compose = new Yaml().load(reader);
            Map<String, Object> services = (Map<String, Object>) compose.get("services");
            Map<String, Object> definition = (Map<String, Object>) services.get(service);
            if (definition == null || !(definition.get("image") instanceof String image)) {
                throw new IllegalStateException("compose.yaml has no image for service " + service);
            }
            return image;
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }

    /** A file of the repository, by its path from the root. */
    static Path path(String relative) {
        return REPOSITORY_ROOT.resolve(relative);
    }

    /** The one Keycloak realm file (AD-15). */
    static Path realmFile() {
        return REPOSITORY_ROOT.resolve("infra/keycloak/txagg-realm.json");
    }

    /** The one script that defines roles and schemas (AD-2). */
    static Path postgresInitScript() {
        return REPOSITORY_ROOT.resolve("infra/postgres/01-roles-and-schemas.sh");
    }

    private static Path findRepositoryRoot() {
        Path directory = Path.of("").toAbsolutePath();
        while (directory != null) {
            if (Files.exists(directory.resolve("compose.yaml"))) {
                return directory;
            }
            directory = directory.getParent();
        }
        throw new IllegalStateException("compose.yaml not found above " + Path.of("").toAbsolutePath());
    }
}

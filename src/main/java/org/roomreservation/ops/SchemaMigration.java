package org.roomreservation.ops;

import org.flywaydb.core.Flyway;
import org.flywaydb.core.api.configuration.FluentConfiguration;

/** Runs the packaged Flyway migrations without starting the HTTP service. */
public final class SchemaMigration {

    private SchemaMigration() {
    }

    public static void main(String[] args) {
        configuration()
                .dataSource(required("SPRING_DATASOURCE_URL"),
                        required("SPRING_DATASOURCE_USERNAME"),
                        required("SPRING_DATASOURCE_PASSWORD"))
                .load()
                .migrate();
    }

    /**
     * Same tolerance as application startup (application.yml): repeatable data scripts from profile
     * folders such as db/web-demo are not on this step's path, and a rolled-back release meets versions
     * a newer release already applied. Changed, failed or missing versioned migrations still stop it.
     */
    static FluentConfiguration configuration() {
        return Flyway.configure(SchemaMigration.class.getClassLoader())
                .locations("classpath:db/migration")
                .ignoreMigrationPatterns("*:future", "repeatable:missing")
                .cleanDisabled(true);
    }

    private static String required(String name) {
        String value = System.getenv(name);
        if (value == null || value.isBlank()) {
            throw new IllegalArgumentException("Missing environment variable " + name);
        }
        return value;
    }
}

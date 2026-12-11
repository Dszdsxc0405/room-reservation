package org.roomreservation.ops;

import org.flywaydb.core.Flyway;

/** Runs the packaged Flyway migrations without starting the HTTP service. */
public final class SchemaMigration {

    private SchemaMigration() {
    }

    public static void main(String[] args) {
        Flyway.configure(SchemaMigration.class.getClassLoader())
                .dataSource(required("SPRING_DATASOURCE_URL"),
                        required("SPRING_DATASOURCE_USERNAME"),
                        required("SPRING_DATASOURCE_PASSWORD"))
                .locations("classpath:db/migration")
                .cleanDisabled(true)
                .load()
                .migrate();
    }

    private static String required(String name) {
        String value = System.getenv(name);
        if (value == null || value.isBlank()) {
            throw new IllegalArgumentException("Missing environment variable " + name);
        }
        return value;
    }
}

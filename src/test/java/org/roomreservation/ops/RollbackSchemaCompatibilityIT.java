package org.roomreservation.ops;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import org.flywaydb.core.Flyway;
import org.flywaydb.core.api.output.ValidateResult;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.ActiveProfiles;

/**
 * Both migration paths must accept a database that holds more than they know: a rollback starts an
 * older release on a schema a newer release extended (migrations only add), and on the Review host the
 * web-demo profile applies a repeatable catalog script that the pre-start migration step
 * ({@link SchemaMigration}, run by infra/ecs/deploy.sh) does not package on its path.
 */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.NONE)
@ActiveProfiles("seed") // applies R__demo_seed, a repeatable outside db/migration
class RollbackSchemaCompatibilityIT {
    private static final String FUTURE_VERSION = "9999.1";

    @Autowired Flyway flyway;
    @Autowired JdbcTemplate jdbc;
    private String table;

    @BeforeEach
    void recordAMigrationFromANewerRelease() {
        String database = jdbc.queryForObject("SELECT current_database()", String.class);
        assertTrue(database.equals("rr_ci") || database.endsWith("_test"), "dedicated test database required");
        table = flyway.getConfiguration().getTable();
        jdbc.update("INSERT INTO " + table + " (installed_rank, version, description, type, script, checksum, "
                + "installed_by, execution_time, success) SELECT COALESCE(MAX(installed_rank), 0) + 1, ?, "
                + "'from a newer release', 'SQL', 'V9999_1__newer.sql', 0, current_user, 0, TRUE FROM " + table,
                FUTURE_VERSION);
    }

    @AfterEach
    void removeIt() {
        jdbc.update("DELETE FROM " + table + " WHERE version = ?", FUTURE_VERSION);
    }

    @Test
    void olderReleaseStartsOnASchemaMigratedByANewerRelease() {
        ValidateResult startup = flyway.validateWithResult();
        assertTrue(startup.validationSuccessful, () -> "application startup: " + startup.getAllErrorMessages());
    }

    @Test
    void releaseMigrationStepAcceptsNewerVersionsAndProfileScripts() {
        Flyway step = SchemaMigration.configuration().dataSource(flyway.getConfiguration().getDataSource()).load();
        ValidateResult result = step.validateWithResult();
        assertTrue(result.validationSuccessful, () -> "release migration step: " + result.getAllErrorMessages());
        assertEquals(0, step.migrate().migrationsExecuted);
    }

    @Test
    void releaseMigrationStepStillRejectsAChangedMigration() {
        jdbc.update("UPDATE " + table + " SET checksum = checksum + 1 WHERE version = '1'");
        try {
            Flyway step = SchemaMigration.configuration().dataSource(flyway.getConfiguration().getDataSource()).load();
            assertTrue(!step.validateWithResult().validationSuccessful, "an edited applied migration must stop the release");
        } finally {
            jdbc.update("UPDATE " + table + " SET checksum = checksum - 1 WHERE version = '1'");
        }
    }
}

package tn.esprit.campride.carpooling.mysql;

import static org.assertj.core.api.Assertions.assertThat;

import org.flywaydb.core.Flyway;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.context.ConfigurableApplicationContext;
import tn.esprit.campride.carpooling.migration.CarpoolingMigrationStrategy;
import tn.esprit.campride.carpooling.migration.MigrationPreflightCallback;

/** The real application started (production configuration) on an empty database. */
class MySqlStartupFromEmptyIT {

    private String database;

    @BeforeEach
    void emptyDatabase() {
        database = MigrationSupport.newDatabase();
    }

    @AfterEach
    void drop() {
        MigrationSupport.drop(database);
    }

    @Test
    void applicationStarts_migratesV1AndV2_andHibernateValidates() {
        try (ConfigurableApplicationContext ctx = StartupSupport.start(database)) {
            assertThat(ctx.isRunning()).isTrue();
            assertThat(MigrationSupport.jdbc(database).queryForList("select concat(version, ':', type, ':', success) "
                    + "from flyway_schema_history order by installed_rank", String.class))
                    .containsExactly("1:SQL:1", "2:SQL:1");
            assertThat(MigrationSupport.discrepancies(database)).isEmpty();
            MigrationSupport.validateWithHibernate(database); // independent check on top of ddl-auto=validate
        }
    }

    @Test
    void productionConfiguration_isWhatStartsFlyway() {
        try (ConfigurableApplicationContext ctx = StartupSupport.start(database)) {
            var env = ctx.getEnvironment();
            assertThat(env.getProperty("spring.flyway.enabled", Boolean.class)).isTrue();
            assertThat(env.getProperty("spring.flyway.baseline-on-migrate", Boolean.class)).isFalse();
            assertThat(env.getProperty("spring.flyway.clean-disabled", Boolean.class)).isTrue();
            assertThat(env.getProperty("spring.jpa.hibernate.ddl-auto")).isEqualTo("validate");
            assertThat(env.getProperty("carpooling.migration.legacy-baseline", Boolean.class)).isFalse();

            Flyway flyway = ctx.getBean(Flyway.class);
            assertThat(flyway.getConfiguration().isBaselineOnMigrate()).isFalse();
            assertThat(flyway.getConfiguration().isCleanDisabled()).isTrue();
            assertThat(flyway.getConfiguration().getCallbacks()).anyMatch(MigrationPreflightCallback.class::isInstance);
            assertThat(ctx.getBeansOfType(CarpoolingMigrationStrategy.class)).hasSize(1);
        }
    }

    @Test
    void flywayRunsBeforeJpaInitialization() {
        try (ConfigurableApplicationContext ctx = StartupSupport.start(database)) {
            assertThat(StartupSupport.EVENTS).containsExactly("flyway-finished", "jpa-initializing");
            assertThat(ctx.getBeanFactory().getBeanDefinition("entityManagerFactory").getDependsOn())
                    .contains("flywayInitializer");
        }
    }
}

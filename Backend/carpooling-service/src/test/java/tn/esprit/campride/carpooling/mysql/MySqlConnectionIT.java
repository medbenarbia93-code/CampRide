package tn.esprit.campride.carpooling.mysql;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.List;
import javax.sql.DataSource;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.jdbc.core.JdbcTemplate;

class MySqlConnectionIT extends AbstractMySqlIT {

    @Autowired DataSource dataSource;
    @Autowired JdbcTemplate jdbc;

    @Test
    void connectsToARealMySql84_notH2() throws Exception {
        try (var c = dataSource.getConnection()) {
            assertThat(c.getMetaData().getDatabaseProductName()).isEqualTo("MySQL");
            assertThat(c.getMetaData().getURL()).startsWith("jdbc:mysql://").doesNotContain("h2");
        }
        assertThat(jdbc.queryForObject("select version()", String.class)).startsWith("8.4");
        assertThat(jdbc.queryForObject("select @@version_comment", String.class)).containsIgnoringCase("mysql");
    }

    @Test
    void usesTheDatabaseCreatedByInitSql_asTheCampRideUser() {
        assertThat(jdbc.queryForObject("select database()", String.class)).isEqualTo("carpooling_db");
        assertThat(jdbc.queryForObject("select current_user()", String.class)).startsWith("campride@");
        assertThat(jdbc.queryForList("show databases", String.class))
                .contains("carpooling_db", "user_db", "booking_db", "payment_db");
    }

    @Test
    void schemaMetadataIsInspectableBeforeHibernateTouchesIt() {
        List<String> tables = jdbc.queryForList(
                "select table_name from information_schema.tables where table_schema = 'carpooling_db' "
                        + "order by table_name", String.class);

        // exactly what init.sql defines: Hibernate (ddl-auto=none) has created nothing
        assertThat(tables).containsExactly("blocage_places", "etape", "trajet", "vehicule");
        assertThat(jdbc.queryForObject("select count(*) from information_schema.columns "
                + "where table_schema = 'carpooling_db' and table_name = 'trajet'", Integer.class))
                .isEqualTo(11);
    }
}

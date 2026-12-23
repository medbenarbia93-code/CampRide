package tn.esprit.campride.user.mysql;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.util.List;
import java.util.stream.Stream;
import org.flywaydb.core.api.FlywayException;
import org.junit.jupiter.api.Named;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;
import tn.esprit.campride.user.migration.UserMigrationStrategy;

/** Every incompatibility is refused, for the expected reason, without a single write, even with the opt-in. */
class MySqlSchemaAdoptionIT {

    private static final String USER = "insert into utilisateur (id, keycloak_subject, prenom, nom, email) values ";
    private static final String VALID_ID = "'11111111-1111-4111-8111-111111111111'";
    private static final String VALID_SUBJECT = "'00000000-0000-4000-8000-00000000000a'";
    private static final String VALID_USER = USER + "(" + VALID_ID + ", " + VALID_SUBJECT
            + ", 'a', 'b', 'a@campride.test')";
    private static final String UNKNOWN_ID = "'99999999-9999-4999-8999-999999999999'";
    private static final String OWN_ROLE_ID = "'22222222-2222-4222-8222-222222222222'";
    private static final String RESERVED_MEMBRE_ID = "'a1000000-0000-4000-8000-000000000001'";
    private static final String RESERVED_ADMIN_ID = "'a1000000-0000-4000-8000-000000000004'";
    private static final String NO_FK_CHECKS = "SET SESSION foreign_key_checks = 0";
    private static final String ASSIGN = "insert into attribution_role (utilisateur_id, role_id) values ";

    private static Arguments refused(String name, String expectedMessage, String... statements) {
        return Arguments.of(Named.of(name, List.of(statements)), expectedMessage);
    }

    static Stream<Arguments> incompatibleDatabases() {
        return Stream.of(
                refused("missing table", "missing tables [attribution_role]", "DROP TABLE attribution_role"),
                refused("extra table", "unexpected tables [autre]", "CREATE TABLE autre (id INT PRIMARY KEY)"),
                refused("view", "unexpected tables [vue]", "CREATE VIEW vue AS SELECT id FROM role"),
                refused("extra column", "unexpected columns [utilisateur.surnom]",
                        "ALTER TABLE utilisateur ADD surnom VARCHAR(20)"),
                refused("missing column", "missing columns [utilisateur.telephone]",
                        "ALTER TABLE utilisateur DROP COLUMN telephone"),
                refused("shorter column", "column utilisateur.prenom is [varchar(50)",
                        "ALTER TABLE utilisateur MODIFY prenom VARCHAR(50) NOT NULL"),
                refused("binary subject", "column utilisateur.keycloak_subject is [varbinary(255)",
                        "ALTER TABLE utilisateur MODIFY keycloak_subject VARBINARY(255) NOT NULL"),
                refused("nullability", "column utilisateur.telephone is [varchar(50) | nullable=NO",
                        "ALTER TABLE utilisateur MODIFY telephone VARCHAR(50) NOT NULL"),
                refused("default", "default=SUSPENDU",
                        "ALTER TABLE utilisateur MODIFY statut ENUM('ACTIF','SUSPENDU') NOT NULL DEFAULT 'SUSPENDU'"),
                refused("missing timestamp default", "column utilisateur.created_at",
                        "ALTER TABLE utilisateur MODIFY created_at DATETIME NOT NULL"),
                refused("on update clause", "on update CURRENT_TIMESTAMP",
                        "ALTER TABLE utilisateur MODIFY created_at DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP "
                                + "ON UPDATE CURRENT_TIMESTAMP"),
                refused("enum values", "column role.code", "ALTER TABLE role MODIFY code "
                        + "ENUM('MEMBRE','CONDUCTEUR','ORGANISATEUR','ADMINISTRATEUR','INVITE') NOT NULL"),
                refused("column collation", "collation=utf8mb4_bin", "ALTER TABLE utilisateur MODIFY nom "
                        + "VARCHAR(100) CHARACTER SET utf8mb4 COLLATE utf8mb4_bin NOT NULL"),
                refused("table collation", "table role is [BASE TABLE, engine InnoDB, collation utf8mb4_0900_ai_ci]",
                        "ALTER TABLE role DEFAULT COLLATE utf8mb4_0900_ai_ci"),
                refused("engine", "engine MyISAM",
                        "ALTER TABLE attribution_role DROP FOREIGN KEY fk_attr_role_user",
                        "ALTER TABLE attribution_role DROP FOREIGN KEY fk_attr_role_role",
                        "ALTER TABLE attribution_role ENGINE=MyISAM"),
                refused("missing unique index", "missing indexes [utilisateur email unique",
                        "ALTER TABLE utilisateur DROP INDEX email"),
                refused("prefix unique index", "email[prefix 10]", "ALTER TABLE utilisateur DROP INDEX email",
                        "ALTER TABLE utilisateur ADD UNIQUE INDEX email (email(10))"),
                refused("extra index", "unexpected indexes [utilisateur idx_nom",
                        "CREATE INDEX idx_nom ON utilisateur (nom)"),
                refused("missing foreign key", "missing foreign keys [fk_attr_role_user",
                        "ALTER TABLE attribution_role DROP FOREIGN KEY fk_attr_role_user"),
                refused("foreign key delete rule", "delete RESTRICT",
                        "ALTER TABLE attribution_role DROP FOREIGN KEY fk_attr_role_user",
                        "ALTER TABLE attribution_role ADD CONSTRAINT fk_attr_role_user FOREIGN KEY "
                                + "(utilisateur_id) REFERENCES utilisateur(id) ON DELETE RESTRICT"),
                refused("check constraint", "unexpected check constraint",
                        "ALTER TABLE utilisateur ADD CONSTRAINT ck_nom CHECK (nom <> '')"),
                refused("trigger", "unexpected trigger", "CREATE TRIGGER trg BEFORE INSERT ON utilisateur "
                        + "FOR EACH ROW SET NEW.prenom = 'x'"),
                refused("non-UUID subject", "utilisateur.keycloak_subject are not canonical",
                        USER + "(" + VALID_ID + ", 'user-1', 'a', 'b', 'a@campride.test')"),
                refused("uppercase subject", "utilisateur.keycloak_subject are not canonical",
                        USER + "(" + VALID_ID + ", UPPER(" + VALID_SUBJECT + "), 'a', 'b', 'a@campride.test')"),
                refused("padded subject", "utilisateur.keycloak_subject are not canonical",
                        USER + "(" + VALID_ID + ", CONCAT(" + VALID_SUBJECT + ", ' '), 'a', 'b', 'a@campride.test')"),
                refused("non-UUID user id", "utilisateur.id are not canonical",
                        USER + "('1', " + VALID_SUBJECT + ", 'a', 'b', 'a@campride.test')"),
                refused("non-UUID role id", "role.id are not canonical",
                        "insert into role values ('role-membre', 'MEMBRE', 'Membre')"),
                refused("invalid enum value", "invalid statut", "SET SESSION sql_mode = ''",
                        USER.replace("email)", "email, statut)") + "(" + VALID_ID + ", " + VALID_SUBJECT
                                + ", 'a', 'b', 'a@campride.test', 'INCONNU')"),
                refused("reserved role id taken", "reserved for MEMBRE",
                        "insert into role values (" + RESERVED_MEMBRE_ID + ", 'CONDUCTEUR', 'x')"),
                refused("assignment of a missing user", "1 attribution_role row(s) referencing a missing utilisateur",
                        NO_FK_CHECKS, "insert into role values (" + OWN_ROLE_ID + ", 'MEMBRE', 'Membre')",
                        ASSIGN + "(" + UNKNOWN_ID + ", " + OWN_ROLE_ID + ")"),
                refused("assignment of a missing role", "1 attribution_role row(s) referencing a missing role",
                        VALID_USER, NO_FK_CHECKS, ASSIGN + "(" + VALID_ID + ", " + UNKNOWN_ID + ")"),
                // V2 inserts this id: adopted, the orphan would silently grant ADMINISTRATEUR
                refused("assignment of a missing role with a reserved V2 id",
                        "1 attribution_role row(s) referencing a missing role",
                        VALID_USER, NO_FK_CHECKS, ASSIGN + "(" + VALID_ID + ", " + RESERVED_ADMIN_ID + ")"));
    }

    @ParameterizedTest(name = "{0}")
    @MethodSource("incompatibleDatabases")
    void refusesWithoutModifyingAnything(List<String> statements, String expectedMessage) {
        String database = MySqlSupport.legacyDatabase();
        // one script, one connection: session settings apply to the statements that follow them
        MySqlSupport.execute(database, String.join(";\n", statements) + ";");
        String before = MySqlSupport.snapshot(database);

        assertThatThrownBy(() -> new UserMigrationStrategy(true).migrate(MySqlSupport.flyway(database)))
                .isInstanceOf(FlywayException.class)
                .hasMessageContaining("Refusing to baseline")
                .hasMessageContaining(expectedMessage);

        assertThat(MySqlSupport.snapshot(database)).isEqualTo(before);
    }

    @Test
    void adoptsValidAssignmentsUnchanged() {
        String database = MySqlSupport.legacyDatabase();
        // one role with an id of its own, one already using the id V2 reserves for that same code
        MySqlSupport.execute(database, String.join(";\n", VALID_USER,
                "insert into role values (" + OWN_ROLE_ID + ", 'CONDUCTEUR', 'Chauffeur')",
                "insert into role values (" + RESERVED_MEMBRE_ID + ", 'MEMBRE', 'Adhérent')",
                ASSIGN + "(" + VALID_ID + ", " + OWN_ROLE_ID + ")",
                ASSIGN + "(" + VALID_ID + ", " + RESERVED_MEMBRE_ID + ")") + ";");
        String sql = "select * from attribution_role order by role_id";
        var before = MySqlSupport.jdbc(database).queryForList(sql);

        new UserMigrationStrategy(true).migrate(MySqlSupport.flyway(database));

        assertThat(MySqlSupport.jdbc(database).queryForList(sql)).hasSize(2).isEqualTo(before);
        assertThat(MySqlSupport.history(database)).containsExactly("1 BASELINE true", "2 SQL true", "3 SQL true",
                "4 SQL true");
    }

    @Test
    void refusalMessagesDoNotRevealRowValues() {
        String database = MySqlSupport.legacyDatabase();
        MySqlSupport.execute(database, USER + "(" + VALID_ID + ", 'secret-subject', 'a', 'b', 'a@campride.test');");

        assertThatThrownBy(() -> new UserMigrationStrategy(true).migrate(MySqlSupport.flyway(database)))
                .hasMessageNotContaining("secret-subject")
                .hasMessageNotContaining("campride.test");
    }

    @Test
    void refusesAnUnrelatedSchema() {
        String database = MySqlSupport.emptyDatabase();
        MySqlSupport.jdbc(database).execute("CREATE TABLE autre (id INT PRIMARY KEY)");
        String before = MySqlSupport.snapshot(database);

        assertThatThrownBy(() -> new UserMigrationStrategy(true).migrate(MySqlSupport.flyway(database)))
                .isInstanceOf(FlywayException.class)
                .hasMessageContaining("Refusing to baseline");

        assertThat(MySqlSupport.snapshot(database)).isEqualTo(before);
    }
}

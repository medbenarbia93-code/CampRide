package tn.esprit.campride.user.migration;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.regex.Pattern;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.NullSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.core.io.ClassPathResource;
import tn.esprit.campride.user.enums.CodeRole;

class LegacySchemaBaselineTest {

    @Test
    void acceptsOnlyTheCanonicalLowercaseForm() {
        assertThat(LegacySchemaBaseline.isCanonicalUuid("00000000-0000-4000-8000-00000000000a")).isTrue();
    }

    @ParameterizedTest
    @NullSource
    @ValueSource(strings = {"", "user-1", "1-2-3-4-5", "00000000-0000-4000-8000-00000000000A",
            "00000000-0000-4000-8000-000000000001 ", "00000000-0000-4000-8000-000000000001\n",
            "{00000000-0000-4000-8000-000000000001}", "00000000000040008000000000000001"})
    void refusesEverythingElse(String value) {
        assertThat(LegacySchemaBaseline.isCanonicalUuid(value)).isFalse();
    }

    /** The preflight reserves exactly the ids that V2 inserts, one per role of the enum. */
    @Test
    void seededRoleIdsMatchTheV2Migration() throws IOException {
        String sql = new ClassPathResource("db/migration/V2__seed_missing_roles.sql")
                .getContentAsString(StandardCharsets.UTF_8);
        Map<String, String> inserted = new LinkedHashMap<>();
        var matcher = Pattern.compile("SELECT '([^']+)', '([A-Z]+)'").matcher(sql);
        while (matcher.find()) {
            inserted.put(matcher.group(2), matcher.group(1));
        }

        assertThat(inserted).isEqualTo(LegacySchemaBaseline.SEEDED_ROLE_IDS);
        assertThat(inserted.keySet()).containsExactlyInAnyOrderElementsOf(
                java.util.Arrays.stream(CodeRole.values()).map(Enum::name).toList());
        assertThat(inserted.values()).doesNotHaveDuplicates()
                .allMatch(LegacySchemaBaseline::isCanonicalUuid);
    }
}

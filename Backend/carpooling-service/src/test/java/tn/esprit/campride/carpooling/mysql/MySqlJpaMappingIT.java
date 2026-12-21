package tn.esprit.campride.carpooling.mysql;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import tn.esprit.campride.carpooling.entity.Etape;
import tn.esprit.campride.carpooling.entity.Trajet;
import tn.esprit.campride.carpooling.entity.Vehicule;
import tn.esprit.campride.carpooling.enums.StatutTrajet;
import tn.esprit.campride.carpooling.repository.EtapeRepository;
import tn.esprit.campride.carpooling.repository.TrajetRepository;
import tn.esprit.campride.carpooling.repository.VehiculeRepository;
import java.math.BigDecimal;
import java.time.LocalDateTime;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.orm.jpa.TestEntityManager;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.jdbc.core.JdbcTemplate;

/**
 * JPA against the tables created by init.sql (vehicule, trajet, etape), never altered by Hibernate. Each test runs
 * in a rolled-back transaction. blocage_places is not used here: its prix_total column is still missing.
 */
class MySqlJpaMappingIT extends AbstractMySqlIT {

    private static final String UUID_TEXT = "[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}";

    @Autowired TestEntityManager em;
    @Autowired VehiculeRepository vehicules;
    @Autowired TrajetRepository trajets;
    @Autowired EtapeRepository etapes;
    @Autowired JdbcTemplate jdbc;

    private Vehicule vehicule(String marque, String modele, String plaque) {
        Vehicule v = new Vehicule();
        v.setProprietaireId(UUID.randomUUID());
        v.setMarque(marque);
        v.setModele(modele);
        v.setPlaque(plaque);
        v.setPlaces(4);
        return v;
    }

    private Trajet trajet(Vehicule v) {
        Trajet t = new Trajet();
        t.setConducteurId(v.getProprietaireId());
        t.setSortieId(UUID.randomUUID());
        t.setVehicule(v);
        t.setDepart("Tunis");
        t.setDestination("Tabarka");
        t.setDateDepart(LocalDateTime.of(2030, 1, 1, 10, 0));
        t.setPrixParPlace(new BigDecimal("12.50"));
        t.setPlacesTotales(4);
        t.setPlacesDisponibles(4);
        t.setStatut(StatutTrajet.PUBLIE);
        return t;
    }

    private void flushAndClear() {
        em.flush();
        em.clear();
    }

    @Test
    void vehicleRoundTrips_withGeneratedUuidStoredAsLowercaseVarchar36() {
        Vehicule saved = vehicules.save(vehicule("Renault", "Clio", "123 TUN 4567"));
        UUID id = saved.getId();
        UUID owner = saved.getProprietaireId();
        flushAndClear();

        Vehicule loaded = vehicules.findById(id).orElseThrow();
        assertThat(loaded.getId()).isEqualTo(id);
        assertThat(loaded.getProprietaireId()).isEqualTo(owner);
        assertThat(loaded.getMarque()).isEqualTo("Renault");
        assertThat(vehicules.findByProprietaireId(owner)).extracting(Vehicule::getId).containsExactly(id);

        Map<String, Object> raw = jdbc.queryForMap("select id, proprietaire_id, "
                + "char_length(id) id_len from vehicule where id = ?", id.toString());
        assertThat(raw.get("id")).isEqualTo(id.toString());
        assertThat(raw.get("proprietaire_id")).isEqualTo(owner.toString());
        assertThat(String.valueOf(raw.get("id"))).matches(UUID_TEXT);
        assertThat(((Number) raw.get("id_len")).intValue()).isEqualTo(36);
        assertThat(jdbc.queryForObject("select data_type from information_schema.columns where "
                + "table_schema = 'carpooling_db' and table_name = 'vehicule' and column_name = 'id'", String.class))
                .isEqualToIgnoringCase("varchar"); // never silently CHAR or BINARY
    }

    @Test
    void uuidForeignKeysAndExternalReferences_roundTripAcrossVehicleTripAndStop() {
        Vehicule v = vehicules.save(vehicule("Peugeot", "208", "456 TUN 7890"));
        Trajet t = trajets.save(trajet(v));
        Etape e = new Etape();
        e.setTrajet(t);
        e.setOrdre(1);
        e.setVille("Beja");
        e.setHeurePassage(LocalDateTime.of(2030, 1, 1, 11, 0));
        e = etapes.save(e);
        UUID vehiculeId = v.getId();
        UUID trajetId = t.getId();
        UUID etapeId = e.getId();
        UUID sortieId = t.getSortieId();
        UUID conducteurId = t.getConducteurId();
        flushAndClear();

        Trajet loaded = trajets.findWithVehiculeById(trajetId).orElseThrow();
        assertThat(loaded.getVehicule().getId()).isEqualTo(vehiculeId);
        assertThat(loaded.getSortieId()).isEqualTo(sortieId);
        assertThat(loaded.getConducteurId()).isEqualTo(conducteurId);
        assertThat(trajets.findByIdForUpdate(trajetId)).isPresent(); // locking read with a UUID parameter
        List<Etape> stops = etapes.findByTrajetIdOrderByOrdreAsc(trajetId);
        assertThat(stops).singleElement().satisfies(s -> {
            assertThat(s.getId()).isEqualTo(etapeId);
            assertThat(s.getTrajet().getId()).isEqualTo(trajetId);
        });

        Map<String, Object> rawTrip = jdbc.queryForMap(
                "select vehicule_id, conducteur_id, sortie_id from trajet where id = ?", trajetId.toString());
        assertThat(rawTrip.get("vehicule_id")).isEqualTo(vehiculeId.toString());
        assertThat(rawTrip.get("conducteur_id")).isEqualTo(conducteurId.toString());
        assertThat(rawTrip.get("sortie_id")).isEqualTo(sortieId.toString());
        assertThat(jdbc.queryForObject("select trajet_id from etape where id = ?", String.class, etapeId.toString()))
                .isEqualTo(trajetId.toString());
    }

    @Test
    void optionalUuidReference_isStoredAsSqlNull() {
        Vehicule v = vehicules.save(vehicule("Kia", "Rio", "789 TUN 1234"));
        Trajet t = trajet(v);
        t.setSortieId(null);
        UUID id = trajets.save(t).getId();
        flushAndClear();

        assertThat(trajets.findById(id).orElseThrow().getSortieId()).isNull();
        assertThat(jdbc.queryForObject("select sortie_id from trajet where id = ?", String.class, id.toString()))
                .isNull();
    }

    @Test
    void vehicleFieldsAtTheirMaximumLengths_arePersisted() {
        String marque = "m".repeat(100);
        String modele = "o".repeat(100);
        String plaque = "p".repeat(50);
        UUID id = vehicules.save(vehicule(marque, modele, plaque)).getId();
        flushAndClear();

        Vehicule loaded = vehicules.findById(id).orElseThrow();
        assertThat(loaded.getMarque()).hasSize(100);
        assertThat(loaded.getModele()).hasSize(100);
        assertThat(loaded.getPlaque()).hasSize(50);
    }

    @Test
    void marqueOverOneHundredCharacters_isRejectedByMySql() {
        assertThatThrownBy(() -> vehicules.saveAndFlush(vehicule("m".repeat(101), "Clio", "123 TUN")))
                .isInstanceOf(DataIntegrityViolationException.class);
    }

    @Test
    void modeleOverOneHundredCharacters_isRejectedByMySql() {
        assertThatThrownBy(() -> vehicules.saveAndFlush(vehicule("Renault", "o".repeat(101), "123 TUN")))
                .isInstanceOf(DataIntegrityViolationException.class);
    }

    @Test
    void plaqueOverFiftyCharacters_isRejectedByMySql() {
        assertThatThrownBy(() -> vehicules.saveAndFlush(vehicule("Renault", "Clio", "p".repeat(51))))
                .isInstanceOf(DataIntegrityViolationException.class);
    }
}

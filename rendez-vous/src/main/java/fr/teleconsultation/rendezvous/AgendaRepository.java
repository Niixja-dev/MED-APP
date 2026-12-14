package fr.teleconsultation.rendezvous;

import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.OffsetDateTime;
import java.util.UUID;

import jakarta.enterprise.context.ApplicationScoped;
import jakarta.json.Json;
import jakarta.json.JsonArray;
import jakarta.json.JsonArrayBuilder;
import jakarta.json.JsonObject;

import org.postgresql.ds.PGSimpleDataSource;

@ApplicationScoped
public class AgendaRepository {

    private static final String CRENEAU_COLUMNS = "c.id AS creneau_id, c.medecin_id, c.debut, c.fin";
    private static final String RENDEZ_VOUS_COLUMNS = CRENEAU_COLUMNS + """
            , r.id, r.patient_id, r.motif, r.statut, r.annule_le, r.termine_le,
              r.urgence, r.remplace_par
            """;
    private static final String JOINTURE = """
            FROM rendez_vous r JOIN creneau c ON c.id = r.creneau_id
            """;
    private static final String PARTICIPANT = "(r.patient_id = ? OR c.medecin_id = ?)";

    private final PGSimpleDataSource source;

    public AgendaRepository() {
        source = new PGSimpleDataSource();
        source.setURL(System.getenv("AGENDA_DB_URL"));
        source.setUser(System.getenv("AGENDA_DB_USER"));
        source.setPassword(System.getenv("AGENDA_DB_PASSWORD"));
        source.setLoginTimeout(5);
        source.setSocketTimeout(10);
    }

    JsonObject publier(String medecinId, OffsetDateTime debut, OffsetDateTime fin) throws SQLException {
        String sql = """
                INSERT INTO creneau (id, medecin_id, debut, fin)
                SELECT ?, ?, ?, ? WHERE NOT EXISTS (SELECT 1 FROM indisponibilite_medecin i
                    WHERE i.medecin_id = ? AND tstzrange(i.debut, i.fin, '[)') && tstzrange(?, ?, '[)'))
                RETURNING id AS creneau_id, medecin_id, debut, fin
                """;
        try {
            return premier(sql, AgendaRepository::creneau,
                    UUID.randomUUID(), medecinId, debut, fin, medecinId, debut, fin);
        } catch (SQLException exception) {
            if ("23P01".equals(exception.getSQLState())) {
                throw AgendaResource.conflit("Ce créneau chevauche un créneau du médecin.");
            }
            throw exception;
        }
    }

    JsonArray disponibilites() throws SQLException {
        String sql = "SELECT " + CRENEAU_COLUMNS + """
                 FROM creneau c
                 WHERE c.debut > now()
                   AND NOT EXISTS (
                       SELECT 1 FROM rendez_vous r
                       WHERE r.creneau_id = c.id AND r.statut IN ('EN_ATTENTE', 'CONFIRME')
                   )
                   AND NOT EXISTS (SELECT 1 FROM indisponibilite_medecin i
                       WHERE i.medecin_id = c.medecin_id AND tstzrange(i.debut, i.fin, '[)') && tstzrange(c.debut, c.fin, '[)'))
                 ORDER BY c.debut, c.id
                """;
        return lister(sql, AgendaRepository::creneau);
    }

    JsonObject reserver(UUID creneauId, String patientId, String motif, boolean urgence) throws SQLException {
        String sql = """
                WITH reservation AS (
                    INSERT INTO rendez_vous (id, creneau_id, patient_id, motif, statut, urgence)
                    SELECT ?, c.id, ?, ?, 'EN_ATTENTE', ? FROM creneau c
                    WHERE c.id = ? AND c.debut > now()
                      AND NOT EXISTS (SELECT 1 FROM indisponibilite_medecin i WHERE i.medecin_id = c.medecin_id
                          AND tstzrange(i.debut, i.fin, '[)') && tstzrange(c.debut, c.fin, '[)'))
                    ON CONFLICT (creneau_id) WHERE statut IN ('EN_ATTENTE', 'CONFIRME') DO NOTHING
                    RETURNING *
                )
                SELECT %s FROM reservation r JOIN creneau c ON c.id = r.creneau_id
                """.formatted(RENDEZ_VOUS_COLUMNS);
        return premier(sql, AgendaRepository::rendezVous, UUID.randomUUID(), patientId, motif, urgence, creneauId);
    }

    JsonArray rendezVousDuCompte(String compteId) throws SQLException {
        String sql = "SELECT " + RENDEZ_VOUS_COLUMNS + JOINTURE
                + " WHERE " + PARTICIPANT + " ORDER BY c.debut DESC, r.id";
        return lister(sql, AgendaRepository::rendezVous, compteId, compteId);
    }

    JsonObject trouver(UUID id, String compteId) throws SQLException {
        String sql = "SELECT " + RENDEZ_VOUS_COLUMNS + JOINTURE
                + " WHERE r.id = ? AND " + PARTICIPANT;
        return premier(sql, AgendaRepository::rendezVous, id, compteId, compteId);
    }

    JsonObject annuler(UUID id, String compteId) throws SQLException {
        String sql = """
                WITH annulation AS (
                    UPDATE rendez_vous r
                    SET statut = 'ANNULE', annule_le = now()
                    FROM creneau c
                    WHERE r.creneau_id = c.id AND r.id = ? AND %s
                      AND r.statut IN ('EN_ATTENTE', 'CONFIRME') AND c.debut > now()
                    RETURNING r.*
                )
                SELECT %s FROM annulation r JOIN creneau c ON c.id = r.creneau_id
                """.formatted(PARTICIPANT, RENDEZ_VOUS_COLUMNS);
        return premier(sql, AgendaRepository::rendezVous, id, compteId, compteId);
    }

    JsonObject reporter(UUID ancienId, String patientId, UUID creneauId) throws SQLException {
        try (var connexion = source.getConnection()) {
            connexion.setAutoCommit(false);
            try {
                String patient, motif;
                boolean urgence;
                try (var q = connexion.prepareStatement("""
                        SELECT r.patient_id, r.motif, r.urgence FROM rendez_vous r JOIN creneau c ON c.id=r.creneau_id
                        WHERE r.id=? AND r.patient_id=? AND r.statut='CONFIRME' AND c.debut>now() FOR UPDATE OF r
                        """)) {
                    q.setObject(1, ancienId); q.setString(2, patientId);
                    try (var lignes = q.executeQuery()) {
                        if (!lignes.next()) { connexion.rollback(); return null; }
                        patient = lignes.getString("patient_id"); motif = lignes.getString("motif"); urgence = lignes.getBoolean("urgence");
                    }
                }
                UUID nouveauId = UUID.randomUUID();
                try (var q = connexion.prepareStatement("""
                        INSERT INTO rendez_vous(id, creneau_id, patient_id, motif, statut, urgence)
                        SELECT ?, c.id, ?, ?, 'EN_ATTENTE', ? FROM creneau c WHERE c.id=? AND c.debut>now()
                          AND NOT EXISTS(SELECT 1 FROM rendez_vous r WHERE r.creneau_id=c.id AND r.statut IN ('EN_ATTENTE','CONFIRME'))
                          AND NOT EXISTS(SELECT 1 FROM indisponibilite_medecin i WHERE i.medecin_id=c.medecin_id
                              AND tstzrange(i.debut,i.fin,'[)') && tstzrange(c.debut,c.fin,'[)'))
                        ON CONFLICT (creneau_id) WHERE statut IN ('EN_ATTENTE', 'CONFIRME') DO NOTHING
                        """)) {
                    q.setObject(1, nouveauId); q.setString(2, patient); q.setString(3, motif); q.setBoolean(4, urgence); q.setObject(5, creneauId);
                    if (q.executeUpdate() != 1) { connexion.rollback(); return null; }
                }
                try (var q = connexion.prepareStatement("UPDATE rendez_vous SET statut='REPORTE', remplace_par=? WHERE id=? AND statut='CONFIRME'")) {
                    q.setObject(1, nouveauId); q.setObject(2, ancienId);
                    if (q.executeUpdate() != 1) { connexion.rollback(); return null; }
                }
                connexion.commit();
                return Json.createObjectBuilder().add("id", nouveauId.toString()).add("statut", "EN_ATTENTE").add("urgence", urgence).build();
            } catch (SQLException | RuntimeException e) { connexion.rollback(); throw e; }
        }
    }

    JsonObject terminer(UUID id, String medecinId) throws SQLException {
        String sql = """
                UPDATE rendez_vous r
                SET statut = 'TERMINE', termine_le = COALESCE(termine_le, now())
                FROM creneau c
                WHERE r.creneau_id = c.id AND r.id = ? AND c.medecin_id = ?
                  AND r.statut IN ('CONFIRME', 'TERMINE')
                RETURNING r.id
                """;
        return executer(sql, lignes -> lignes.next()
                ? Json.createObjectBuilder().add("rendezVousId", lignes.getString("id"))
                        .add("statut", "TERMINE").build()
                : null, id, medecinId);
    }

    JsonObject decider(UUID id, String medecinId, String decision) throws SQLException {
        String statut = switch (decision) {
            case "CONFIRMER" -> "CONFIRME";
            case "REFUSER" -> "REFUSE";
            default -> throw new IllegalArgumentException("Décision invalide.");
        };
        String sql = """
                UPDATE rendez_vous r SET statut = ?
                FROM creneau c
                WHERE r.creneau_id = c.id AND r.id = ? AND c.medecin_id = ?
                  AND r.statut = 'EN_ATTENTE' AND c.debut > now()
                RETURNING r.id, r.statut
                """;
        return executer(sql, lignes -> lignes.next()
                ? Json.createObjectBuilder().add("rendezVousId", lignes.getString("id"))
                        .add("statut", lignes.getString("statut")).build()
                : null, statut, id, medecinId);
    }

    JsonObject absent(UUID id, String medecinId) throws SQLException {
        return executer("""
                UPDATE rendez_vous r SET statut = 'PATIENT_ABSENT'
                FROM creneau c WHERE r.creneau_id = c.id AND r.id = ? AND c.medecin_id = ?
                  AND r.statut = 'CONFIRME' AND c.fin < now()
                RETURNING r.id
                """, l -> l.next() ? Json.createObjectBuilder().add("rendezVousId", l.getString("id"))
                .add("statut", "PATIENT_ABSENT").build() : null, id, medecinId);
    }

    JsonObject indisponibilite(String medecinId, OffsetDateTime debut, OffsetDateTime fin, String motif) throws SQLException {
        String sql = """
                INSERT INTO indisponibilite_medecin(id, medecin_id, debut, fin, motif)
                SELECT ?, ?, ?, ?, ? WHERE NOT EXISTS (
                    SELECT 1 FROM creneau c JOIN rendez_vous r ON r.creneau_id = c.id
                    WHERE c.medecin_id = ? AND r.statut IN ('EN_ATTENTE', 'CONFIRME')
                      AND tstzrange(c.debut, c.fin, '[)') && tstzrange(?, ?, '[)'))
                RETURNING id
                """;
        try {
            return executer(sql, l -> l.next() ? Json.createObjectBuilder().add("id", l.getString("id")).build() : null,
                    UUID.randomUUID(), medecinId, debut, fin, motif, medecinId, debut, fin);
        } catch (SQLException e) {
            if ("23P01".equals(e.getSQLState())) throw AgendaResource.conflit("Cette indisponibilité chevauche une autre période.");
            throw e;
        }
    }

    private JsonObject premier(String sql, Lecture<JsonObject> lire, Object... valeurs) throws SQLException {
        return executer(sql, lignes -> lignes.next() ? lire.appliquer(lignes) : null, valeurs);
    }

    private JsonArray lister(String sql, Lecture<JsonObject> lire, Object... valeurs) throws SQLException {
        return executer(sql, lignes -> {
            JsonArrayBuilder resultats = Json.createArrayBuilder();
            while (lignes.next()) {
                resultats.add(lire.appliquer(lignes));
            }
            return resultats.build();
        }, valeurs);
    }

    private <T> T executer(String sql, Lecture<T> lire, Object... valeurs) throws SQLException {
        try (var connexion = source.getConnection();
             var requete = connexion.prepareStatement(sql)) {
            for (int index = 0; index < valeurs.length; index++) {
                requete.setObject(index + 1, valeurs[index]);
            }
            try (var lignes = requete.executeQuery()) {
                return lire.appliquer(lignes);
            }
        }
    }

    JsonObject statistiques() throws SQLException {
        return premier("""
                SELECT count(*) AS nombre,
                       count(*) FILTER (WHERE statut = 'ANNULE') AS annules,
                       count(*) FILTER (WHERE statut = 'EN_ATTENTE') AS en_attente,
                       count(*) FILTER (WHERE statut = 'REFUSE') AS refuses,
                       count(*) FILTER (WHERE statut = 'CONFIRME' AND c.debut::date = CURRENT_DATE) AS aujourdhui
                FROM rendez_vous r JOIN creneau c ON c.id = r.creneau_id
                """, ligne -> Json.createObjectBuilder()
                .add("rendezVous", ligne.getLong("nombre"))
                .add("annules", ligne.getLong("annules"))
                .add("enAttente", ligne.getLong("en_attente"))
                .add("refuses", ligne.getLong("refuses"))
                .add("aujourdhui", ligne.getLong("aujourdhui"))
                .build());
    }

    private static JsonObject creneau(ResultSet ligne) throws SQLException {
        return Json.createObjectBuilder()
                .add("id", ligne.getString("creneau_id"))
                .add("medecinId", ligne.getString("medecin_id"))
                .add("debut", ligne.getObject("debut", OffsetDateTime.class).toString())
                .add("fin", ligne.getObject("fin", OffsetDateTime.class).toString())
                .build();
    }

    private static JsonObject rendezVous(ResultSet ligne) throws SQLException {
        var resultat = Json.createObjectBuilder()
                .add("id", ligne.getString("id"))
                .add("patientId", ligne.getString("patient_id"))
                .add("motif", ligne.getString("motif"))
                .add("statut", ligne.getString("statut"))
                .add("mode", "EN_LIGNE")
                .add("creneau", creneau(ligne));
        OffsetDateTime annuleLe = ligne.getObject("annule_le", OffsetDateTime.class);
        if (annuleLe != null) {
            resultat.add("annuleLe", annuleLe.toString());
        }
        OffsetDateTime termineLe = ligne.getObject("termine_le", OffsetDateTime.class);
        if (termineLe != null) {
            resultat.add("termineLe", termineLe.toString());
        }
        resultat.add("urgence", ligne.getBoolean("urgence"));
        String remplacePar = ligne.getString("remplace_par");
        if (remplacePar != null) resultat.add("remplacePar", remplacePar);
        return resultat.build();
    }

    @FunctionalInterface
    private interface Lecture<T> {
        T appliquer(ResultSet lignes) throws SQLException;
    }
}

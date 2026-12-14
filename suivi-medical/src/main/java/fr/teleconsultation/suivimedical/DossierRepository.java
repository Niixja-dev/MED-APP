package fr.teleconsultation.suivimedical;

import java.io.StringReader;
import java.sql.Connection;
import java.sql.SQLException;
import java.util.UUID;

import jakarta.enterprise.context.ApplicationScoped;
import jakarta.json.Json;
import jakarta.json.JsonObject;

import org.postgresql.ds.PGSimpleDataSource;

@ApplicationScoped
public class DossierRepository {

    private final PGSimpleDataSource source;

    public DossierRepository() {
        source = new PGSimpleDataSource();
        source.setURL(System.getenv("MEDICAL_DB_URL"));
        source.setUser(System.getenv("MEDICAL_DB_USER"));
        source.setPassword(System.getenv("MEDICAL_DB_PASSWORD"));
        source.setLoginTimeout(5);
        source.setSocketTimeout(10);
    }

    JsonObject lire(String patientId, String lecteurId) throws SQLException {
        String sql = """
                SELECT jsonb_build_object(
                    'patientId', CAST(? AS text),
                    'antecedents', COALESCE(d.antecedents, ''),
                    'allergies', COALESCE(d.allergies, ''),
                    'consultations', COALESCE((
                        SELECT jsonb_agg(
                            jsonb_build_object(
                                'rendezVousId', c.rendez_vous_id, 'medecinId', c.medecin_id,
                                'diagnostic', c.diagnostic, 'details', c.details, 'clotureeLe', c.cloturee_le,
                                'ordonnanceDisponible', c.ordonnance IS NOT NULL
                            ) || CASE WHEN c.medecin_id = ? THEN jsonb_build_object('notes', c.notes)
                                      ELSE '{}'::jsonb END
                            ORDER BY c.cloturee_le DESC, c.rendez_vous_id
                        )
                        FROM consultation c WHERE c.patient_id = d.patient_id
                    ), '[]'::jsonb))
                FROM (SELECT ? AS patient_id) p LEFT JOIN dossier_medical d ON d.patient_id = p.patient_id
                """;
        try (var connexion = source.getConnection(); var requete = connexion.prepareStatement(sql)) {
            requete.setString(1, patientId);
            requete.setString(2, lecteurId);
            requete.setString(3, patientId);
            try (var resultat = requete.executeQuery()) {
                resultat.next();
                try (var lecteur = Json.createReader(new StringReader(resultat.getString(1)))) {
                    return lecteur.readObject();
                }
            }
        }
    }

    void renseigner(String patientId, String antecedents, String allergies) throws SQLException {
        String sql = """
                INSERT INTO dossier_medical (patient_id, antecedents, allergies) VALUES (?, ?, ?)
                ON CONFLICT (patient_id) DO UPDATE
                SET antecedents = EXCLUDED.antecedents, allergies = EXCLUDED.allergies
                """;
        try (var connexion = source.getConnection(); var requete = connexion.prepareStatement(sql)) {
            requete.setString(1, patientId);
            requete.setString(2, antecedents);
            requete.setString(3, allergies);
            requete.executeUpdate();
        }
    }

    boolean cloturer(UUID id, String patientId, String medecinId, String diagnostic, String notes,
                     JsonObject details,
                     JsonObject ordonnance, byte[] pdf) throws SQLException {
        String sql = """
                INSERT INTO consultation
                    (rendez_vous_id, patient_id, medecin_id, diagnostic, notes, details, ordonnance, ordonnance_pdf)
                VALUES (?, ?, ?, ?, ?, CAST(? AS jsonb), CAST(? AS jsonb), ?)
                ON CONFLICT (rendez_vous_id) DO NOTHING
                """;
        try (var connexion = source.getConnection()) {
            connexion.setAutoCommit(false);
            try (var requete = connexion.prepareStatement(sql)) {
                creerDossier(connexion, patientId);
                requete.setObject(1, id);
                requete.setString(2, patientId);
                requete.setString(3, medecinId);
                requete.setString(4, diagnostic);
                requete.setString(5, notes);
                requete.setString(6, details.toString());
                requete.setString(7, ordonnance == null ? null : ordonnance.toString());
                requete.setBytes(8, pdf);
                boolean inseree = requete.executeUpdate() == 1;
                connexion.commit();
                return inseree;
            } catch (SQLException | RuntimeException erreur) {
                connexion.rollback();
                throw erreur;
            }
        }
    }

    private void creerDossier(Connection connexion, String patientId) throws SQLException {
        try (var requete = connexion.prepareStatement("""
                INSERT INTO dossier_medical (patient_id) VALUES (?) ON CONFLICT DO NOTHING
                """)) {
            requete.setString(1, patientId);
            requete.executeUpdate();
        }
    }

    boolean estCloturee(UUID id) throws SQLException {
        try (var connexion = source.getConnection();
             var requete = connexion.prepareStatement("SELECT 1 FROM consultation WHERE rendez_vous_id = ?")) {
            requete.setObject(1, id);
            try (var resultat = requete.executeQuery()) {
                return resultat.next();
            }
        }
    }

    boolean ordonnanceDisponible(UUID id) throws SQLException {
        try (var connexion = source.getConnection();
             var requete = connexion.prepareStatement("SELECT ordonnance_pdf IS NOT NULL FROM consultation WHERE rendez_vous_id = ?")) {
            requete.setObject(1, id);
            try (var resultat = requete.executeQuery()) {
                return resultat.next() && resultat.getBoolean(1);
            }
        }
    }

    JsonObject statistiques() throws SQLException {
        try (var connexion = source.getConnection();
             var requete = connexion.prepareStatement("""
                     SELECT count(*) AS nombre,
                            count(*) FILTER (WHERE ordonnance IS NOT NULL) AS ordonnances
                     FROM consultation
                     """);
             var resultat = requete.executeQuery()) {
            resultat.next();
            return Json.createObjectBuilder()
                    .add("consultations", resultat.getLong("nombre"))
                    .add("ordonnances", resultat.getLong("ordonnances")).build();
        }
    }

    byte[] ordonnance(UUID id, String compteId) throws SQLException {
        String sql = """
                SELECT ordonnance_pdf FROM consultation
                WHERE rendez_vous_id = ? AND (patient_id = ? OR medecin_id = ?)
                """;
        try (var connexion = source.getConnection(); var requete = connexion.prepareStatement(sql)) {
            requete.setObject(1, id);
            requete.setString(2, compteId);
            requete.setString(3, compteId);
            try (var resultat = requete.executeQuery()) {
                return resultat.next() ? resultat.getBytes(1) : null;
            }
        }
    }
}

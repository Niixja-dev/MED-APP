package fr.teleconsultation.suivimedical;

import java.io.IOException;
import java.sql.SQLException;
import java.util.UUID;

import jakarta.inject.Inject;
import jakarta.json.Json;
import jakarta.json.JsonArray;
import jakarta.json.JsonObject;
import jakarta.json.JsonString;
import jakarta.json.JsonValue;
import jakarta.ws.rs.Consumes;
import jakarta.ws.rs.GET;
import jakarta.ws.rs.HeaderParam;
import jakarta.ws.rs.POST;
import jakarta.ws.rs.PUT;
import jakarta.ws.rs.Path;
import jakarta.ws.rs.PathParam;
import jakarta.ws.rs.Produces;
import jakarta.ws.rs.core.Context;
import jakarta.ws.rs.core.HttpHeaders;
import jakarta.ws.rs.core.MediaType;
import jakarta.ws.rs.core.Response;
import jakarta.ws.rs.core.SecurityContext;

@Path("/dossiers")
@Produces(MediaType.APPLICATION_JSON)
public class DossierResource {

    @Inject
    DossierRepository dossiers;

    @Inject
    AgendaClient agenda;

    @Context
    SecurityContext securite;

    @HeaderParam(HttpHeaders.AUTHORIZATION)
    String autorisation;

    @GET
    @Path("moi")
    public Response monDossier() throws SQLException {
        return sansCache(Response.ok(dossiers.lire(compte(), compte())));
    }

    @GET
    @Path("rendez-vous/{id}")
    public Response dossierPatient(@PathParam("id") String id) throws SQLException {
        var rendezVous = dossierMedecin(SalleResource.lireId(id));
        return sansCache(Response.ok(dossiers.lire(rendezVous.getString("patientId"), compte())));
    }

    @PUT
    @Path("rendez-vous/{id}")
    @Consumes(MediaType.APPLICATION_JSON)
    public Response renseigner(@PathParam("id") String id, JsonObject demande) throws SQLException {
        var rendezVous = dossierMedecin(SalleResource.lireId(id));
        dossiers.renseigner(rendezVous.getString("patientId"),
                texte(demande, "antecedents", 4000, false), texte(demande, "allergies", 4000, false));
        return sansCache(Response.noContent());
    }

    @POST
    @Path("rendez-vous/{id}/cloture")
    @Consumes(MediaType.APPLICATION_JSON)
    public Response cloturer(@PathParam("id") String identifiant, JsonObject demande) throws SQLException, IOException {
        UUID id = SalleResource.lireId(identifiant);
        var rendezVous = dossierMedecin(id);
        String patientId = rendezVous.getString("patientId");
        String diagnostic = texte(demande, "diagnostic", 4000, true);
        String notes = texte(demande, "notes", 8000, false);
        JsonObject details = Json.createObjectBuilder()
                .add("type", texte(demande, "type", 40, false))
                .add("symptomes", texte(demande, "symptomes", 4000, false))
                .add("antecedentsMedicaux", texte(demande, "antecedentsMedicaux", 4000, false))
                .add("antecedentsChirurgicaux", texte(demande, "antecedentsChirurgicaux", 4000, false))
                .add("antecedentsFamiliaux", texte(demande, "antecedentsFamiliaux", 4000, false))
                .add("traitementsActuels", texte(demande, "traitementsActuels", 4000, false))
                .add("observations", texte(demande, "observations", 4000, false))
                .add("examenPhysique", texte(demande, "examenPhysique", 4000, false))
                .add("diagnosticsSecondaires", texte(demande, "diagnosticsSecondaires", 2000, false))
                .add("constantes", texte(demande, "constantes", 1000, false))
                .add("examensDemandes", texte(demande, "examensDemandes", 4000, false))
                .add("recommandations", texte(demande, "recommandations", 4000, false))
                .add("dateSuivi", texte(demande, "dateSuivi", 40, false))
                .build();
        JsonObject ordonnance = ordonnance(demande);
        byte[] pdf = null;
        if (ordonnance != null) {
            try {
                pdf = PdfOrdonnance.creer(id, patientId, compte(), ordonnance);
            } catch (IllegalArgumentException exception) {
                throw SalleResource.erreur(400, "L'ordonnance contient des caractères incompatibles avec le PDF.");
            }
        }
        boolean nouvelleCloture = dossiers.cloturer(id, patientId, compte(), diagnostic, notes, details, ordonnance, pdf);
        if (!nouvelleCloture && !dossiers.estCloturee(id)) {
            throw SalleResource.erreur(409, "La consultation est déjà clôturée.");
        }
        agenda.terminer(id, autorisation);
        boolean ordonnanceDisponible = dossiers.ordonnanceDisponible(id);
        return sansCache(Response.status(nouvelleCloture ? Response.Status.CREATED : Response.Status.OK).entity(Json.createObjectBuilder()
                .add("rendezVousId", id.toString())
                .add("ordonnanceDisponible", ordonnanceDisponible)
                .build()));
    }

    @GET
    @Path("ordonnances/{id}")
    @Produces("application/pdf")
    public Response telecharger(@PathParam("id") String identifiant) throws SQLException {
        UUID id = SalleResource.lireId(identifiant);
        byte[] pdf = dossiers.ordonnance(id, compte());
        if (pdf == null) {
            throw SalleResource.erreur(404, "Ordonnance introuvable.");
        }
        return sansCache(Response.ok(pdf)
                .header("Content-Disposition", "attachment; filename=\"ordonnance-" + id + ".pdf\""));
    }

    private AgendaClient.Acces accesMedecin(UUID rendezVous) {
        var acces = agenda.verifier(rendezVous, autorisation);
        if (!"MEDECIN".equals(acces.role())) {
            throw SalleResource.erreur(403, "Le dossier est réservé au médecin du rendez-vous.");
        }
        return acces;
    }

    private JsonObject dossierMedecin(UUID rendezVous) {
        JsonObject participant = agenda.lire(rendezVous, autorisation);
        String medecinId = participant.getJsonObject("creneau").getString("medecinId");
        if (!compte().equals(medecinId)) {
            throw SalleResource.erreur(403, "Le dossier est réservé au médecin du rendez-vous.");
        }
        String statut = participant.getString("statut");
        if (!"CONFIRME".equals(statut) && !"TERMINE".equals(statut)) {
            throw SalleResource.erreur(409, "Le dossier est disponible après confirmation du rendez-vous.");
        }
        return participant;
    }

    private static JsonObject ordonnance(JsonObject demande) {
        JsonValue valeur = demande.get("ordonnance");
        if (valeur == null || valeur == JsonValue.NULL) {
            return null;
        }
        if (!(valeur instanceof JsonObject objet) || !(objet.get("medicaments") instanceof JsonArray lignes)
                || lignes.isEmpty() || lignes.size() > 20) {
            throw SalleResource.erreur(400, "L'ordonnance doit contenir de 1 à 20 médicaments.");
        }

        var medicaments = Json.createArrayBuilder();
        for (JsonValue ligne : lignes) {
            if (!(ligne instanceof JsonObject medicament)) {
                throw SalleResource.erreur(400, "Médicament invalide.");
            }
            medicaments.add(Json.createObjectBuilder()
                    .add("nom", texte(medicament, "nom", 120, true))
                    .add("posologie", texte(medicament, "posologie", 250, true))
                    .add("duree", texte(medicament, "duree", 120, true)));
        }
        return Json.createObjectBuilder()
                .add("medicaments", medicaments)
                .add("instructions", texte(objet, "instructions", 2000, false))
                .build();
    }

    private static String texte(JsonObject objet, String champ, int limite, boolean obligatoire) {
        JsonValue valeur = objet == null ? null : objet.get(champ);
        if (valeur == null && !obligatoire) {
            return "";
        }
        if (valeur instanceof JsonString chaine) {
            String texte = chaine.getString().strip();
            if ((!obligatoire || !texte.isEmpty()) && texte.codePointCount(0, texte.length()) <= limite
                    && texte.codePoints().noneMatch(c -> Character.isISOControl(c) && c != '\n' && c != '\r' && c != '\t')) {
                return texte;
            }
        }
        throw SalleResource.erreur(400, "Le champ " + champ + " est invalide (maximum " + limite + " caractères).");
    }

    private String compte() {
        return securite.getUserPrincipal().getName();
    }

    private static Response sansCache(Response.ResponseBuilder reponse) {
        return reponse.header(HttpHeaders.CACHE_CONTROL, "no-store").build();
    }
}

package fr.teleconsultation.suivimedical;

import java.io.StringReader;
import java.sql.SQLException;
import java.util.UUID;

import jakarta.inject.Inject;
import jakarta.json.Json;
import jakarta.json.JsonArray;
import jakarta.json.JsonObject;
import jakarta.json.JsonString;
import jakarta.ws.rs.Consumes;
import jakarta.ws.rs.GET;
import jakarta.ws.rs.HeaderParam;
import jakarta.ws.rs.POST;
import jakarta.ws.rs.Path;
import jakarta.ws.rs.PathParam;
import jakarta.ws.rs.Produces;
import jakarta.ws.rs.WebApplicationException;
import jakarta.ws.rs.core.HttpHeaders;
import jakarta.ws.rs.core.MediaType;
import jakarta.ws.rs.core.Response;

@Path("/salles/{id}")
@Produces(MediaType.APPLICATION_JSON)
public class SalleResource {

    @Inject
    AgendaClient agenda;

    @Inject
    SignauxVideo signaux;

    @Inject
    DossierRepository dossiers;

    @PathParam("id")
    String rendezVousId;

    @HeaderParam(HttpHeaders.AUTHORIZATION)
    String autorisation;

    @GET
    public Response etat() throws SQLException {
        UUID id = lireId(rendezVousId);
        var acces = verifierSalle(id);
        var echange = signaux.lire(id);
        var etat = Json.createObjectBuilder()
                .add("role", acces.role())
                .add("expireLe", acces.expireLe().toString())
                .add("iceServers", serveursIce());
        if (echange != null) {
            etat.add("version", echange.version().toString())
                    .add("reponsePresente", echange.reponse() != null);
            if ("PATIENT".equals(acces.role())) {
                etat.add("offre", echange.offre());
            } else if (echange.reponse() != null) {
                etat.add("reponse", echange.reponse());
            }
        }
        return sansCache(Response.ok(etat.build())).build();
    }

    @POST
    @Path("offre")
    @Consumes(MediaType.APPLICATION_JSON)
    public Response ouvrir(JsonObject corps) throws SQLException {
        UUID id = lireId(rendezVousId);
        var acces = verifierSalle(id);
        verifierRole(acces, "MEDECIN");
        var echange = signaux.ouvrir(id, acces.expireLe(), lireSdp(corps));
        return sansCache(Response.ok(Json.createObjectBuilder()
                .add("version", echange.version().toString()).build())).build();
    }

    @POST
    @Path("reponse")
    @Consumes(MediaType.APPLICATION_JSON)
    public Response repondre(JsonObject corps) throws SQLException {
        UUID id = lireId(rendezVousId);
        verifierRole(verifierSalle(id), "PATIENT");
        signaux.repondre(id, lireId(lireTexte(corps, "version")), lireSdp(corps));
        return sansCache(Response.noContent()).build();
    }

    @POST
    @Path("reconnexion")
    @Consumes(MediaType.APPLICATION_JSON)
    public Response reconnecter(JsonObject corps) throws SQLException {
        UUID id = lireId(rendezVousId);
        verifierSalle(id);
        signaux.reinitialiser(id, lireId(lireTexte(corps, "version")));
        return sansCache(Response.noContent()).build();
    }

    private AgendaClient.Acces verifierSalle(UUID id) throws SQLException {
        var acces = agenda.verifier(id, autorisation);
        if (dossiers.estCloturee(id)) {
            throw erreur(409, "La consultation est clôturée. Le compte rendu est disponible dans le dossier.");
        }
        return acces;
    }

    private static void verifierRole(AgendaClient.Acces acces, String role) {
        if (!role.equals(acces.role())) {
            throw erreur(403, "Cette action est réservée à l'autre participant.");
        }
    }

    private static JsonArray serveursIce() {
        String configuration = System.getenv("CONSULTATION_ICE_SERVERS");
        if (configuration == null || configuration.isBlank()) {
            return Json.createArrayBuilder().build();
        }
        try (var lecteur = Json.createReader(new StringReader(configuration))) {
            return lecteur.readArray();
        }
    }

    private static String lireSdp(JsonObject corps) {
        String sdp = lireTexte(corps, "sdp");
        if (!sdp.startsWith("v=0") || sdp.length() > 65536) {
            throw erreur(400, "Description WebRTC invalide.");
        }
        return sdp;
    }

    private static String lireTexte(JsonObject corps, String champ) {
        if (corps != null && corps.get(champ) instanceof JsonString texte) {
            return texte.getString();
        }
        throw erreur(400, "Le champ " + champ + " est requis.");
    }

    static UUID lireId(String texte) {
        try {
            UUID id = UUID.fromString(texte);
            if (id.toString().equalsIgnoreCase(texte)) {
                return id;
            }
        } catch (IllegalArgumentException exception) {
            // L'identifiant vient de la requête.
        }
        throw erreur(400, "Identifiant invalide.");
    }

    private static Response.ResponseBuilder sansCache(Response.ResponseBuilder reponse) {
        return reponse.header(HttpHeaders.CACHE_CONTROL, "no-store");
    }

    static WebApplicationException erreur(int statut, String message) {
        return new WebApplicationException(sansCache(Response.status(statut))
                .type(MediaType.APPLICATION_JSON)
                .entity(Json.createObjectBuilder().add("message", message).build())
                .build());
    }
}

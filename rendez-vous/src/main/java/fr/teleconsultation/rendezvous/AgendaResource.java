package fr.teleconsultation.rendezvous;

import java.sql.SQLException;
import java.time.OffsetDateTime;
import java.time.format.DateTimeParseException;
import java.util.UUID;

import jakarta.inject.Inject;
import jakarta.json.Json;
import jakarta.json.JsonArray;
import jakarta.json.JsonObject;
import jakarta.json.JsonString;
import jakarta.json.JsonValue;
import jakarta.ws.rs.Consumes;
import jakarta.ws.rs.ForbiddenException;
import jakarta.ws.rs.GET;
import jakarta.ws.rs.POST;
import jakarta.ws.rs.Path;
import jakarta.ws.rs.PathParam;
import jakarta.ws.rs.Produces;
import jakarta.ws.rs.WebApplicationException;
import jakarta.ws.rs.core.Context;
import jakarta.ws.rs.core.MediaType;
import jakarta.ws.rs.core.Response;
import jakarta.ws.rs.core.SecurityContext;
import jakarta.ws.rs.core.UriInfo;

@Path("/")
@Produces(MediaType.APPLICATION_JSON)
public class AgendaResource {

    @Inject
    AgendaRepository agenda;

    @Context
    SecurityContext securite;

    @GET
    @Path("creneaux")
    public JsonArray disponibilites() throws SQLException {
        return agenda.disponibilites();
    }

    @POST
    @Path("medecin/creneaux")
    @Consumes(MediaType.APPLICATION_JSON)
    public Response publier(JsonObject demande) throws SQLException {
        OffsetDateTime debut = lireDate(demande, "debut");
        OffsetDateTime fin = lireDate(demande, "fin");
        if (!debut.isAfter(OffsetDateTime.now()) || !fin.isAfter(debut)) {
            throw erreur(400, "Le créneau doit commencer dans le futur et finir après son début.");
        }

        JsonObject creneau = agenda.publier(compteId(), debut, fin);
        if (creneau == null) throw conflit("Le créneau chevauche une indisponibilité déclarée.");
        return Response.status(Response.Status.CREATED).entity(creneau).build();
    }

    @POST
    @Path("medecin/indisponibilites")
    @Consumes(MediaType.APPLICATION_JSON)
    public Response indisponibilite(JsonObject demande) throws SQLException {
        OffsetDateTime debut = lireDate(demande, "debut");
        OffsetDateTime fin = lireDate(demande, "fin");
        if (!debut.isAfter(OffsetDateTime.now()) || !fin.isAfter(debut)) throw erreur(400, "Période invalide.");
        JsonObject resultat = agenda.indisponibilite(compteId(), debut, fin, demande.containsKey("motif") ? lireTexte(demande, "motif") : "");
        if (resultat == null) throw conflit("Cette période chevauche un rendez-vous déjà réservé.");
        return Response.status(Response.Status.CREATED).entity(resultat).build();
    }

    @POST
    @Path("rendez-vous")
    @Consumes(MediaType.APPLICATION_JSON)
    public Response reserver(JsonObject demande, @Context UriInfo url) throws SQLException {
        if (!securite.isUserInRole("PATIENT")) {
            throw new ForbiddenException();
        }
        UUID creneauId = lireId(lireTexte(demande, "creneauId"));
        String motif = lireTexte(demande, "motif").strip();
        if (motif.isEmpty() || motif.codePointCount(0, motif.length()) > 500 || motif.indexOf(0) >= 0) {
            throw erreur(400, "Le motif doit contenir de 1 à 500 caractères valides.");
        }

        boolean urgence = demande.get("urgence") == JsonValue.TRUE;
        JsonObject reservation = agenda.reserver(creneauId, compteId(), motif, urgence);
        if (reservation == null) {
            throw conflit("Ce créneau n'est plus disponible.");
        }

        return Response.created(url.getAbsolutePathBuilder().path(reservation.getString("id")).build())
                .entity(reservation)
                .build();
    }

    @GET
    @Path("rendez-vous")
    public JsonArray rendezVous() throws SQLException {
        return agenda.rendezVousDuCompte(compteId());
    }

    @GET
    @Path("rendez-vous/{id}")
    public JsonObject rendezVous(@PathParam("id") String id) throws SQLException {
        return trouver(lireId(id));
    }

    @GET
    @Path("rendez-vous/{id}/acces-video")
    public Response accesVideo(@PathParam("id") String id) throws SQLException {
        JsonObject reservation = trouver(lireId(id));
        JsonObject creneau = reservation.getJsonObject("creneau");
        OffsetDateTime maintenant = OffsetDateTime.now();
        OffsetDateTime ouverture = OffsetDateTime.parse(creneau.getString("debut")).minusMinutes(10);
        OffsetDateTime expiration = OffsetDateTime.parse(creneau.getString("fin")).plusMinutes(15);
        if (!"CONFIRME".equals(reservation.getString("statut"))
                || maintenant.isBefore(ouverture) || !maintenant.isBefore(expiration)) {
            throw conflit("La salle est accessible de 10 minutes avant le début à 15 minutes après la fin d'un rendez-vous confirmé.");
        }

        String role = compteId().equals(creneau.getString("medecinId")) ? "MEDECIN" : "PATIENT";
        return Response.ok(Json.createObjectBuilder()
                .add("role", role)
                .add("patientId", reservation.getString("patientId"))
                .add("expireLe", expiration.toString())
                .build())
                .header("Cache-Control", "no-store")
                .build();
    }

    @POST
    @Path("medecin/rendez-vous/{id}/decision")
    @Consumes(MediaType.APPLICATION_JSON)
    public Response decider(@PathParam("id") String id, JsonObject demande) throws SQLException {
        if (!securite.isUserInRole("MEDECIN")) {
            throw new ForbiddenException();
        }
        String decision = lireTexte(demande, "decision");
        if (!"CONFIRMER".equals(decision) && !"REFUSER".equals(decision)) {
            throw erreur(400, "La décision doit être CONFIRMER ou REFUSER.");
        }
        JsonObject resultat = agenda.decider(lireId(id), compteId(), decision);
        if (resultat == null) {
            throw conflit("Cette demande n’attend plus de décision, ne vous appartient pas ou son créneau est passé.");
        }
        return Response.ok(resultat).header("Cache-Control", "no-store").build();
    }

    @POST
    @Path("medecin/rendez-vous/{id}/patient-absent")
    public Response absent(@PathParam("id") String id) throws SQLException {
        if (!securite.isUserInRole("MEDECIN")) throw new ForbiddenException();
        JsonObject resultat = agenda.absent(lireId(id), compteId());
        if (resultat == null) throw conflit("Seul le médecin responsable peut marquer une absence après la fin du créneau.");
        return Response.ok(resultat).build();
    }

    @POST
    @Path("rendez-vous/{id}/annulation")
    public JsonObject annuler(@PathParam("id") String id) throws SQLException {
        UUID rendezVousId = lireId(id);
        JsonObject resultat = agenda.annuler(rendezVousId, compteId());
        if (resultat != null) {
            return resultat;
        }

        JsonObject rendezVous = trouver(rendezVousId);
        if ("ANNULE".equals(rendezVous.getString("statut"))) {
            return rendezVous;
        }
        throw conflit("Le rendez-vous a déjà commencé.");
    }

    @POST
    @Path("rendez-vous/{id}/report")
    @Consumes(MediaType.APPLICATION_JSON)
    public Response reporter(@PathParam("id") String id, JsonObject demande) throws SQLException {
        if (!securite.isUserInRole("PATIENT")) throw new ForbiddenException();
        JsonObject resultat = agenda.reporter(lireId(id), compteId(), lireId(lireTexte(demande, "creneauId")));
        if (resultat == null) throw conflit("Le rendez-vous ne peut plus être reporté ou le nouveau créneau n’est plus libre.");
        return Response.ok(resultat).header("Cache-Control", "no-store").build();
    }

    @POST
    @Path("medecin/rendez-vous/{id}/cloture")
    public Response terminer(@PathParam("id") String id) throws SQLException {
        if (!securite.isUserInRole("MEDECIN")) {
            throw new ForbiddenException();
        }
        JsonObject resultat = agenda.terminer(lireId(id), compteId());
        if (resultat == null) {
            throw erreur(404, "Rendez-vous confirmé introuvable pour ce médecin.");
        }
        return Response.ok(resultat).header("Cache-Control", "no-store").build();
    }

    private JsonObject trouver(UUID id) throws SQLException {
        JsonObject resultat = agenda.trouver(id, compteId());
        if (resultat == null) {
            throw erreur(404, "Rendez-vous introuvable.");
        }
        return resultat;
    }

    private String compteId() {
        return securite.getUserPrincipal().getName();
    }

    private static String lireTexte(JsonObject demande, String champ) {
        if (demande != null && demande.get(champ) instanceof JsonString valeur) {
            return valeur.getString();
        }
        throw erreur(400, "Le champ " + champ + " est requis.");
    }

    private static OffsetDateTime lireDate(JsonObject demande, String champ) {
        try {
            return OffsetDateTime.parse(lireTexte(demande, champ));
        } catch (DateTimeParseException exception) {
            throw erreur(400, "Le champ " + champ + " doit être une date ISO 8601 avec fuseau.");
        }
    }

    private static UUID lireId(String id) {
        try {
            UUID resultat = UUID.fromString(id);
            if (resultat.toString().equalsIgnoreCase(id)) {
                return resultat;
            }
        } catch (IllegalArgumentException exception) {
            // Une valeur reçue dans le corps ou l'URL n'est pas un UUID.
        }
        throw erreur(400, "Identifiant invalide.");
    }

    static WebApplicationException conflit(String message) {
        return erreur(409, message);
    }

    private static WebApplicationException erreur(int statut, String message) {
        return new WebApplicationException(Response.status(statut)
                .type(MediaType.APPLICATION_JSON)
                .entity(Json.createObjectBuilder().add("message", message).build())
                .build());
    }
}

package fr.teleconsultation.utilisateurs;

import java.util.UUID;

import jakarta.inject.Inject;
import jakarta.json.JsonObject;
import jakarta.json.JsonValue;
import jakarta.ws.rs.Consumes;
import jakarta.ws.rs.GET;
import jakarta.ws.rs.PUT;
import jakarta.ws.rs.Path;
import jakarta.ws.rs.PathParam;
import jakarta.ws.rs.Produces;
import jakarta.ws.rs.HeaderParam;
import jakarta.ws.rs.core.Context;
import jakarta.ws.rs.core.HttpHeaders;
import jakarta.ws.rs.core.SecurityContext;
import jakarta.ws.rs.core.MediaType;
import jakarta.ws.rs.core.Response;

@Path("/")
@Produces(MediaType.APPLICATION_JSON)
public class AnnuaireResource {

    @Inject
    AnnuaireKeycloak annuaire;

    @Inject
    RendezVousClient rendezVous;

    @GET
    @Path("medecins")
    public Response medecins() {
        return sansCache(Response.ok(annuaire.medecins()));
    }

    @GET
    @Path("medecin/rendez-vous/{id}/patient")
    public Response patientRendezVous(@PathParam("id") String id,
                                      @Context SecurityContext securite,
                                      @HeaderParam(HttpHeaders.AUTHORIZATION) String autorisation) {
        if (!securite.isUserInRole("MEDECIN")) {
            throw AnnuaireKeycloak.erreur(403, "Cette fiche est réservée au médecin du rendez-vous.");
        }
        java.util.UUID rendezVousId;
        try {
            rendezVousId = java.util.UUID.fromString(id);
            if (!rendezVousId.toString().equalsIgnoreCase(id)) throw new IllegalArgumentException();
        } catch (IllegalArgumentException exception) {
            throw AnnuaireKeycloak.erreur(400, "Identifiant de rendez-vous invalide.");
        }
        var rendezVousAutorise = rendezVous.lire(rendezVousId, autorisation);
        if (!securite.getUserPrincipal().getName().equals(
                rendezVousAutorise.getJsonObject("creneau").getString("medecinId"))) {
            throw AnnuaireKeycloak.erreur(403, "Cette fiche est réservée au médecin du rendez-vous.");
        }
        return sansCache(Response.ok(annuaire.patient(java.util.UUID.fromString(
                rendezVousAutorise.getString("patientId")))));
    }

    @GET
    @Path("admin/comptes")
    public Response comptes() {
        return sansCache(Response.ok(annuaire.comptes()));
    }

    @PUT
    @Path("admin/comptes/{id}/etat")
    @Consumes(MediaType.APPLICATION_JSON)
    public Response etat(@PathParam("id") String identifiant, JsonObject demande) {
        UUID compte;
        try {
            compte = UUID.fromString(identifiant);
        } catch (IllegalArgumentException exception) {
            throw AnnuaireKeycloak.erreur(400, "Identifiant de compte invalide.");
        }
        JsonValue actif = demande == null ? null : demande.get("actif");
        if (actif != JsonValue.TRUE && actif != JsonValue.FALSE) {
            throw AnnuaireKeycloak.erreur(400, "Le champ actif doit être un booléen.");
        }
        annuaire.modifier(compte, actif == JsonValue.TRUE);
        return sansCache(Response.noContent());
    }

    private static Response sansCache(Response.ResponseBuilder reponse) {
        return reponse.header("Cache-Control", "no-store").build();
    }
}

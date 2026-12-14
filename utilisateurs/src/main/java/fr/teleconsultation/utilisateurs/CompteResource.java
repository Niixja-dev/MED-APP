package fr.teleconsultation.utilisateurs;

import java.util.List;

import jakarta.json.Json;
import jakarta.json.JsonArrayBuilder;
import jakarta.json.JsonObject;
import jakarta.ws.rs.GET;
import jakarta.ws.rs.Path;
import jakarta.ws.rs.Produces;
import jakarta.ws.rs.core.Context;
import jakarta.ws.rs.core.MediaType;
import jakarta.ws.rs.core.SecurityContext;

@Path("/")
@Produces(MediaType.APPLICATION_JSON)
public class CompteResource {

    @GET
    @Path("me")
    public JsonObject profil(@Context SecurityContext securite) {
        JsonArrayBuilder roles = Json.createArrayBuilder();
        List.of("PATIENT", "MEDECIN", "ADMINISTRATEUR").stream()
                .filter(securite::isUserInRole)
                .forEach(roles::add);

        return Json.createObjectBuilder()
                .add("id", securite.getUserPrincipal().getName())
                .add("roles", roles)
                .build();
    }

    @GET
    @Path("medecin/access")
    public JsonObject accesMedecin() {
        return Json.createObjectBuilder().add("role", "MEDECIN").build();
    }

    @GET
    @Path("admin/access")
    public JsonObject accesAdministrateur() {
        return Json.createObjectBuilder().add("role", "ADMINISTRATEUR").build();
    }
}

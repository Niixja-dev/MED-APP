package fr.teleconsultation.suivimedical;

import jakarta.json.Json;
import jakarta.json.JsonObject;
import jakarta.ws.rs.GET;
import jakarta.ws.rs.Path;
import jakarta.ws.rs.Produces;
import jakarta.ws.rs.core.MediaType;

@Path("/health")
@Produces(MediaType.APPLICATION_JSON)
public class HealthResource {

    @GET
    public JsonObject health() {
        return Json.createObjectBuilder()
                .add("service", "suivi-medical")
                .add("status", "UP")
                .build();
    }
}

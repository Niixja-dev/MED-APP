package fr.teleconsultation.rendezvous;

import java.sql.SQLException;
import jakarta.inject.Inject;
import jakarta.json.JsonObject;
import jakarta.ws.rs.GET;
import jakarta.ws.rs.Path;
import jakarta.ws.rs.Produces;
import jakarta.ws.rs.core.MediaType;

@Path("/admin/statistiques")
@Produces(MediaType.APPLICATION_JSON)
public class StatistiquesResource {

    @Inject
    AgendaRepository registre;

    @GET
    public JsonObject totaux() throws SQLException {
        return registre.statistiques();
    }
}

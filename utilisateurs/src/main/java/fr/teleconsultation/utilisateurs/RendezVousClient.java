package fr.teleconsultation.utilisateurs;

import java.util.UUID;
import java.util.concurrent.TimeUnit;

import jakarta.annotation.PreDestroy;
import jakarta.enterprise.context.ApplicationScoped;
import jakarta.json.JsonObject;
import jakarta.ws.rs.ProcessingException;
import jakarta.ws.rs.client.Client;
import jakarta.ws.rs.client.ClientBuilder;
import jakarta.ws.rs.core.HttpHeaders;
import jakarta.ws.rs.core.MediaType;
import jakarta.ws.rs.core.Response;

@ApplicationScoped
public class RendezVousClient {

    private final Client client = ClientBuilder.newBuilder()
            .connectTimeout(2, TimeUnit.SECONDS)
            .readTimeout(3, TimeUnit.SECONDS)
            .build();

    JsonObject lire(UUID id, String autorisation) {
        try (var reponse = client.target(System.getenv("AGENDA_API_URL"))
                .path("rendez-vous").path(id.toString())
                .request(MediaType.APPLICATION_JSON_TYPE)
                .header(HttpHeaders.AUTHORIZATION, autorisation)
                .get()) {
            if (reponse.getStatus() == 200) {
                return reponse.readEntity(JsonObject.class);
            }
            if (reponse.getStatusInfo().getFamily() == Response.Status.Family.CLIENT_ERROR) {
                throw AnnuaireKeycloak.erreur(reponse.getStatus(), "Rendez-vous inaccessible.");
            }
            throw AnnuaireKeycloak.erreur(503, "L'agenda est temporairement indisponible.");
        } catch (ProcessingException exception) {
            throw AnnuaireKeycloak.erreur(503, "L'agenda est temporairement indisponible.");
        }
    }

    @PreDestroy
    void fermer() {
        client.close();
    }
}

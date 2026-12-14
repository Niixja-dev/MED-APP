package fr.teleconsultation.suivimedical;

import java.time.OffsetDateTime;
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
public class AgendaClient {

    private final Client client = ClientBuilder.newBuilder()
            .connectTimeout(2, TimeUnit.SECONDS)
            .readTimeout(3, TimeUnit.SECONDS)
            .build();

    Acces verifier(UUID rendezVous, String autorisation) {
        String agenda = System.getenv("AGENDA_API_URL");
        try (var reponse = client.target(agenda)
                .path("rendez-vous").path(rendezVous.toString()).path("acces-video")
                .request(MediaType.APPLICATION_JSON_TYPE)
                .header(HttpHeaders.AUTHORIZATION, autorisation)
                .get()) {
            if (reponse.getStatus() == 200) {
                JsonObject acces = reponse.readEntity(JsonObject.class);
                return new Acces(acces.getString("role"), acces.getString("patientId"),
                        OffsetDateTime.parse(acces.getString("expireLe")));
            }

            if (reponse.getStatusInfo().getFamily() == Response.Status.Family.CLIENT_ERROR) {
                throw SalleResource.erreur(reponse.getStatus(), reponse.readEntity(JsonObject.class)
                        .getString("message", "Accès à la salle refusé."));
            }
            throw SalleResource.erreur(503, "L'agenda est temporairement indisponible.");
        } catch (ProcessingException exception) {
            throw SalleResource.erreur(503, "L'agenda est temporairement indisponible.");
        }
    }

    JsonObject lire(UUID rendezVous, String autorisation) {
        String agenda = System.getenv("AGENDA_API_URL");
        try (var reponse = client.target(agenda)
                .path("rendez-vous").path(rendezVous.toString())
                .request(MediaType.APPLICATION_JSON_TYPE)
                .header(HttpHeaders.AUTHORIZATION, autorisation)
                .get()) {
            if (reponse.getStatus() == 200) {
                return reponse.readEntity(JsonObject.class);
            }
            if (reponse.getStatusInfo().getFamily() == Response.Status.Family.CLIENT_ERROR) {
                throw SalleResource.erreur(reponse.getStatus(), reponse.readEntity(JsonObject.class)
                        .getString("message", "Rendez-vous inaccessible."));
            }
            throw SalleResource.erreur(503, "L'agenda est temporairement indisponible.");
        } catch (ProcessingException exception) {
            throw SalleResource.erreur(503, "L'agenda est temporairement indisponible.");
        }
    }

    void terminer(UUID rendezVous, String autorisation) {
        String agenda = System.getenv("AGENDA_API_URL");
        try (var reponse = client.target(agenda)
                .path("medecin").path("rendez-vous").path(rendezVous.toString()).path("cloture")
                .request(MediaType.APPLICATION_JSON_TYPE)
                .header(HttpHeaders.AUTHORIZATION, autorisation)
                .post(null)) {
            if (reponse.getStatusInfo().getFamily() == Response.Status.Family.SUCCESSFUL) {
                return;
            }
            if (reponse.getStatusInfo().getFamily() == Response.Status.Family.CLIENT_ERROR) {
                throw SalleResource.erreur(reponse.getStatus(), reponse.readEntity(JsonObject.class)
                        .getString("message", "Impossible de clôturer le rendez-vous."));
            }
            throw SalleResource.erreur(503, "L'agenda est temporairement indisponible.");
        } catch (ProcessingException exception) {
            throw SalleResource.erreur(503, "L'agenda est temporairement indisponible.");
        }
    }

    @PreDestroy
    void fermer() {
        client.close();
    }

    record Acces(String role, String patientId, OffsetDateTime expireLe) {
    }
}

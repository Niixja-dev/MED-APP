package fr.teleconsultation.utilisateurs;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.TimeUnit;

import jakarta.annotation.PreDestroy;
import jakarta.enterprise.context.ApplicationScoped;
import jakarta.json.Json;
import jakarta.json.JsonArray;
import jakarta.json.JsonObject;
import jakarta.json.JsonObjectBuilder;
import jakarta.ws.rs.ProcessingException;
import jakarta.ws.rs.WebApplicationException;
import jakarta.ws.rs.client.Client;
import jakarta.ws.rs.client.ClientBuilder;
import jakarta.ws.rs.client.Entity;
import jakarta.ws.rs.client.WebTarget;
import jakarta.ws.rs.core.Form;
import jakarta.ws.rs.core.HttpHeaders;
import jakarta.ws.rs.core.MediaType;
import jakarta.ws.rs.core.Response;

@ApplicationScoped
public class AnnuaireKeycloak {

    private static final List<String> ROLES = List.of("ADMINISTRATEUR", "MEDECIN", "PATIENT");
    private static final int TAILLE_PAGE = 100;
    private final Client client = ClientBuilder.newBuilder()
            .connectTimeout(2, TimeUnit.SECONDS)
            .readTimeout(5, TimeUnit.SECONDS)
            .build();
    private final WebTarget keycloak = client.target(System.getenv("KEYCLOAK_INTERNAL_URL"));
    private String jeton;
    private long expiration;

    JsonArray medecins() {
        var resultat = Json.createArrayBuilder();
        for (Compte compte : comptesParRole().values()) {
            if ("MEDECIN".equals(compte.role()) && compte.utilisateur().getBoolean("enabled", false)) {
                resultat.add(profil(compte.utilisateur()));
            }
        }
        return resultat.build();
    }

    JsonArray comptes() {
        var resultat = Json.createArrayBuilder();
        for (var compte : comptesParRole().values()) {
            JsonObject utilisateur = compte.utilisateur();
            resultat.add(profil(utilisateur).add("email", utilisateur.getString("email", ""))
                    .add("actif", utilisateur.getBoolean("enabled", false)).add("role", compte.role()));
        }
        return resultat.build();
    }

    JsonObject patient(UUID id) {
        WebTarget utilisateur = admin().path("users").path(id.toString());
        JsonObject profil;
        try (Response reponse = utilisateur.request(MediaType.APPLICATION_JSON_TYPE)
                .header(HttpHeaders.AUTHORIZATION, autorisation()).get()) {
            if (reponse.getStatus() == 404) {
                throw erreur(404, "Compte patient introuvable.");
            }
            verifier(reponse);
            profil = reponse.readEntity(JsonObject.class);
        } catch (ProcessingException exception) {
            throw erreur(503, "L'annuaire est temporairement indisponible.");
        }
        if (!"PATIENT".equals(roleDuCompte(utilisateur))) {
            throw erreur(404, "Compte patient introuvable.");
        }
        return profil(profil).build();
    }

    void modifier(UUID id, boolean actif) {
        WebTarget utilisateur = admin().path("users").path(id.toString());
        String role = roleDuCompte(utilisateur);
        if (role == null) {
            throw erreur(404, "Compte introuvable.");
        }
        if ("ADMINISTRATEUR".equals(role)) {
            throw erreur(403, "Les comptes administrateurs sont gérés dans Keycloak.");
        }

        try (Response resultat = utilisateur.request()
                .header(HttpHeaders.AUTHORIZATION, autorisation())
                .put(Entity.json(Json.createObjectBuilder().add("enabled", actif).build()))) {
            verifier(resultat);
        } catch (ProcessingException exception) {
            throw erreur(503, "La gestion des comptes est temporairement indisponible.");
        }
    }

    private Map<String, Compte> comptesParRole() {
        Map<String, Compte> comptes = new LinkedHashMap<>();
        for (JsonObject utilisateur : utilisateurs()) {
            if (utilisateur.getString("username").startsWith("service-account-")) {
                continue;
            }
            String id = utilisateur.getString("id");
            String role = roleDuCompte(admin().path("users").path(id));
            if (role != null) {
                comptes.put(id, new Compte(utilisateur, role));
            }
        }
        return comptes;
    }

    private List<JsonObject> utilisateurs() {
        List<JsonObject> comptes = new ArrayList<>();
        WebTarget cible = admin().path("users").queryParam("max", TAILLE_PAGE);
        for (int premier = 0; ; premier += TAILLE_PAGE) {
            try (Response reponse = cible.queryParam("first", premier).request(MediaType.APPLICATION_JSON_TYPE)
                    .header(HttpHeaders.AUTHORIZATION, autorisation()).get()) {
                verifier(reponse);
                JsonArray page = reponse.readEntity(JsonArray.class);
                comptes.addAll(page.getValuesAs(JsonObject.class));
                if (page.size() < TAILLE_PAGE) {
                    return comptes;
                }
            } catch (ProcessingException exception) {
                throw erreur(503, "L'annuaire est temporairement indisponible.");
            }
        }
    }

    private String roleDuCompte(WebTarget utilisateur) {
        try (Response reponse = utilisateur.path("role-mappings/realm/composite")
                .request(MediaType.APPLICATION_JSON_TYPE).header(HttpHeaders.AUTHORIZATION, autorisation()).get()) {
            if (reponse.getStatus() == 404) {
                return null;
            }
            verifier(reponse);
            List<String> noms = reponse.readEntity(JsonArray.class).getValuesAs(JsonObject.class)
                    .stream().map(role -> role.getString("name")).toList();
            return ROLES.stream().filter(noms::contains).findFirst().orElse(null);
        } catch (ProcessingException exception) {
            throw erreur(503, "L'annuaire est temporairement indisponible.");
        }
    }

    private static JsonObjectBuilder profil(JsonObject compte) {
        String identifiant = compte.getString("username");
        String nom = (compte.getString("firstName", "") + " " + compte.getString("lastName", "")).strip();
        return Json.createObjectBuilder().add("id", compte.getString("id"))
                .add("identifiant", identifiant).add("nom", nom.isEmpty() ? identifiant : nom);
    }

    private WebTarget admin() {
        return keycloak.path("admin/realms/teleconsultation");
    }

    private synchronized String autorisation() {
        if (jeton == null || System.currentTimeMillis() >= expiration) {
            Form demande = new Form()
                    .param("grant_type", "client_credentials")
                    .param("client_id", "teleconsultation-comptes")
                    .param("client_secret", System.getenv("KEYCLOAK_SERVICE_SECRET"));
            try (Response reponse = keycloak.path("realms/teleconsultation/protocol/openid-connect/token")
                    .request(MediaType.APPLICATION_JSON_TYPE).post(Entity.form(demande))) {
                verifier(reponse);
                JsonObject contenu = reponse.readEntity(JsonObject.class);
                jeton = contenu.getString("access_token");
                expiration = System.currentTimeMillis() + Math.max(contenu.getInt("expires_in") - 10, 1) * 1000L;
            } catch (ProcessingException exception) {
                throw erreur(503, "L'annuaire est temporairement indisponible.");
            }
        }
        return "Bearer " + jeton;
    }

    private static void verifier(Response reponse) {
        if (reponse.getStatusInfo().getFamily() != Response.Status.Family.SUCCESSFUL) {
            throw erreur(503, "L'annuaire est temporairement indisponible.");
        }
    }

    @PreDestroy
    void fermer() {
        client.close();
    }

    static WebApplicationException erreur(int statut, String message) {
        return new WebApplicationException(Response.status(statut).type(MediaType.APPLICATION_JSON)
                .entity(Json.createObjectBuilder().add("message", message).build()).build());
    }

    private record Compte(JsonObject utilisateur, String role) {
    }
}

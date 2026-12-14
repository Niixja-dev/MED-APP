package fr.teleconsultation.suivimedical;

import java.time.OffsetDateTime;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ConcurrentMap;

import jakarta.enterprise.context.ApplicationScoped;

@ApplicationScoped
public class SignauxVideo {

    private final ConcurrentMap<UUID, Echange> salles = new ConcurrentHashMap<>();

    Echange lire(UUID rendezVous) {
        OffsetDateTime maintenant = OffsetDateTime.now();
        salles.entrySet().removeIf(entree -> !entree.getValue().expiration().isAfter(maintenant));
        return salles.get(rendezVous);
    }

    Echange ouvrir(UUID rendezVous, OffsetDateTime expiration, String offre) {
        Echange echange = new Echange(UUID.randomUUID(), expiration, offre, null);
        salles.put(rendezVous, echange);
        return echange;
    }

    void repondre(UUID rendezVous, UUID version, String reponse) {
        salles.compute(rendezVous, (id, echange) -> {
            verifierVersion(echange, version);
            if (echange.reponse() != null && !echange.reponse().equals(reponse)) {
                throw SalleResource.erreur(409, "Une réponse a déjà été envoyée pour cette connexion.");
            }
            return new Echange(version, echange.expiration(), echange.offre(), reponse);
        });
    }

    void reinitialiser(UUID rendezVous, UUID version) {
        salles.compute(rendezVous, (id, echange) -> {
            if (echange == null) {
                return null;
            }
            verifierVersion(echange, version);
            return null;
        });
    }

    private static void verifierVersion(Echange echange, UUID version) {
        if (echange == null || !echange.version().equals(version)) {
            throw SalleResource.erreur(409, "La connexion a changé. Rechargez l'état de la salle.");
        }
    }

    record Echange(UUID version, OffsetDateTime expiration, String offre, String reponse) {
    }
}

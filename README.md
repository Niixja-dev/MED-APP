# Plateforme de téléconsultation

Socle backend du PFA avec trois applications Jakarta EE 10, Java 21 et Open Liberty.

| Service | Périmètre prévu | Endpoint de vérification locale |
| --- | --- | --- |
| Utilisateurs | Comptes et profils | http://localhost:8081/api/health |
| Rendez-vous | Créneaux et réservations | http://localhost:8082/api/health |
| Suivi médical | Dossier, consultation et ordonnance | http://localhost:8083/api/health |

## Démarrer en local

Avec PowerShell 7, créer les secrets de développement dans `.env` et générer la configuration Keycloak locale avant le premier démarrage.

```powershell
Copy-Item .env.example .env
# Renseigner des valeurs privées et uniques dans .env
pwsh -File scripts/preparer-config-locale.ps1
docker compose up --build
```

Une fois les applications démarrées, vérifier les trois réponses depuis un autre terminal.

```powershell
Invoke-RestMethod http://localhost:8081/api/health
Invoke-RestMethod http://localhost:8082/api/health
Invoke-RestMethod http://localhost:8083/api/health
```

Chaque réponse contient le nom du service et le statut `UP`. Cet endpoint vérifie que l'application répond.

Avec un JDK 21 et Maven installés localement, `mvn verify` permet aussi de compiler et construire les trois WAR.

## Connexion et rôles

Le point d’entrée de la plateforme est [localhost:5173](http://localhost:5173/). Les comptes rejoignent automatiquement leur espace Patient, Médecin ou Administrateur après la connexion Keycloak. Le frontend et les API sont servis sur la même origine par un proxy local.

Keycloak démarre sur [localhost:8180](http://localhost:8180). Le domaine `teleconsultation` et les comptes de démonstration sont importés au premier démarrage. La connexion utilise OpenID Connect avec Authorization Code et PKCE. Le client `teleconsultation-web` prévoit la redirection locale `http://localhost:5173/auth/callback` pour le futur frontend.

Les comptes de démonstration sont `patient`, `medecin` et `admin-demo`; leurs mots de passe sont fournis uniquement dans le fichier local `.env`. La console d'administration Keycloak utilise le compte d'infrastructure `local-admin` et le mot de passe défini dans `.env`. Les comptes et la configuration modifiés dans la console persistent dans le volume `keycloak-data`. Keycloak conserve un domaine déjà présent au démarrage.

Sur une installation locale créée avant la refonte du frontend, `pwsh -File scripts/configurer-frontend.ps1` active le thème et configure le compte de service de l'annuaire. Ce script nécessite les identifiants de l'administrateur Keycloak local et attribue les droits `view-users` et `manage-users` au compte de service. Le secret peut être fourni via `KEYCLOAK_SERVICE_SECRET`.

Le patient trouve ses rendez-vous, les créneaux réservables, son dossier et la salle vidéo. Le médecin dispose de ses consultations, de la publication des créneaux et du dossier du rendez-vous. L'administrateur peut consulter les statistiques et activer ou désactiver les comptes des patients et des médecins.

Le service Utilisateurs expose `GET /api/me`, qui renvoie l'identifiant stable du compte et ses rôles. Les chemins `GET /api/medecin/access` et `GET /api/admin/access` permettent de vérifier la séparation des accès. Envoyer le jeton d'accès dans l'en-tête `Authorization: Bearer <jeton>`.

Pour vérifier les trois rôles et les refus d'accès avec PowerShell 7, lancer le script après le démarrage de Keycloak.

```powershell
pwsh -File scripts/test-auth.ps1
```

## Agenda et réservation

Le service Rendez-vous utilise sa propre base PostgreSQL. Docker Compose initialise les tables dans le volume `agenda-data` au premier démarrage. Les horaires de toutes les requêtes utilisent ISO 8601 avec décalage UTC, par exemple une date terminée par `Z` ou `+01:00`.

Les routes sont disponibles sur `http://localhost:8082/api` avec le jeton d'accès Keycloak.

| Méthode et chemin | Accès | Données attendues |
| --- | --- | --- |
| `POST /medecin/creneaux` | Médecin | Objet JSON contenant `debut` et `fin` |
| `GET /creneaux` | Patient ou médecin | Liste des créneaux futurs et disponibles |
| `POST /rendez-vous` | Patient | Objet JSON contenant `creneauId` et `motif` |
| `GET /rendez-vous` | Patient ou médecin | Liste des rendez-vous du compte connecté |
| `GET /rendez-vous/{id}` | Participants au rendez-vous | Détail de la réservation |
| `POST /rendez-vous/{id}/annulation` | Participants au rendez-vous | Aucun corps requis |
| `POST /medecin/rendez-vous/{id}/decision` | Médecin du créneau | `{"decision":"CONFIRMER"}` ou `{"decision":"REFUSER"}` |

La réservation crée une demande `EN_ATTENTE`; le créneau est bloqué pendant que le médecin accepte ou refuse la demande. Le patient voit ensuite `CONFIRME` ou `REFUSE`. Une demande concurrente pour un créneau déjà demandé ou confirmé reçoit HTTP `409`. Un médecin reçoit aussi HTTP `409` s'il publie un créneau qui chevauche l'un des siens. Le patient peut retirer sa demande ou annuler avant le rendez-vous. La salle vidéo n'est accessible qu'après validation, de dix minutes avant le début à quinze minutes après la fin. L'identifiant de salle est l'identifiant du rendez-vous, visible aux deux participants dans leur liste. Les identifiants du médecin et du patient proviennent du jeton.

Sur une base locale existante, appliquer une seule fois la migration des statuts avant de reconstruire les services :

```powershell
docker compose up -d agenda-db
docker compose exec -T agenda-db psql -v ON_ERROR_STOP=1 -U agenda -d agenda -f /docker-entrypoint-initdb.d/002-confirmation-medecin.sql
```

Les scripts d'intégration utilisent les comptes locaux et effacent les rendez-vous et créneaux qu'ils créent.

```powershell
pwsh -File scripts/test-agenda.ps1
```

## Salle de téléconsultation

1. Le patient demande un créneau; le médecin l'accepte depuis **Mes consultations**. L'identifiant de salle apparaît sur les deux espaces.
2. Ouvrir [la salle](http://localhost:5173/consultation.html) dans deux profils de navigateur séparés. Se connecter avec le médecin et le patient du rendez-vous. Un lien peut préremplir l'identifiant via `?rendezVous=<id>`.
3. Renseigner le même identifiant des deux côtés, rejoindre la salle et autoriser la caméra et le micro.

L'agenda autorise les participants d'un rendez-vous confirmé à rejoindre de dix minutes avant le début à quinze minutes après la fin. Suivi médical contrôle cette autorisation à chaque requête de signalisation. La page réinterroge le serveur pendant l'appel et ferme la connexion si l'accès expire ou est retiré.

La vidéo et l'audio passent par WebRTC entre les navigateurs. La signalisation reste en mémoire dans le conteneur Suivi médical. Un redémarrage peut nécessiter de rejoindre à nouveau. L'appel n'est pas enregistré.

La configuration Compose locale vise une démonstration sur un seul ordinateur. Pour tester depuis un téléphone ou à travers des réseaux différents, prévoir des URL HTTPS accessibles aux deux participants, enregistrer l'origine et le retour de connexion dans Keycloak, et adapter les URL locales de l'émetteur dans la page et Open Liberty. La variable `CONSULTATION_ICE_SERVERS` accepte un tableau JSON de configuration des serveurs STUN ou TURN, transmis uniquement aux participants autorisés.

`test-dossier.ps1` vérifie que l'accès à la salle est refusé en dehors de la fenêtre autorisée. Le test complet de signalisation WebRTC nécessite un rendez-vous confirmé dans sa fenêtre d'accès et deux navigateurs connectés, un pour le patient et un pour le médecin; il se vérifie manuellement selon les étapes ci-dessus.

## Dossier médical et ordonnance

La [page de téléconsultation](http://localhost:5173/consultation.html) donne accès au dossier. Le médecin renseigné sur le rendez-vous ouvre **Dossier du rendez-vous**, peut mettre à jour les antécédents et les allergies, puis enregistre le diagnostic. Les lignes d'ordonnance sont facultatives. **Enregistrer et clôturer** écrit une seule consultation par rendez-vous et ferme la salle.

Le patient ouvre **Mon dossier** pour consulter ses comptes rendus et télécharger les ordonnances disponibles. Les notes internes sont visibles uniquement pour le médecin qui les a rédigées. Les PDF portent la mention « Document de démonstration ». Les données sont stockées dans la base PostgreSQL de Suivi médical, dans le volume `medical-data`.

Les routes suivantes sont disponibles sur `http://localhost:8083/api/dossiers`.

| Méthode et chemin | Accès | Fonction |
| --- | --- | --- |
| `GET /moi` | Patient | Dossier et historique du compte connecté |
| `GET /rendez-vous/{id}` | Médecin du rendez-vous | Dossier du patient |
| `PUT /rendez-vous/{id}` | Médecin du rendez-vous | Mise à jour des champs `antecedents` et `allergies` |
| `POST /rendez-vous/{id}/cloture` | Médecin du rendez-vous | `diagnostic`, `notes` facultatives et `ordonnance` facultative |
| `GET /ordonnances/{id}` | Patient ou médecin de la consultation | PDF de l'ordonnance, si émise |

Dans ces chemins, `id` désigne l'identifiant du rendez-vous. Une ordonnance contient une liste `medicaments` avec les champs `nom`, `posologie` et `duree`. Elle peut aussi contenir `instructions`. La clôture est enregistrée dans Suivi médical et passe le rendez-vous à l'état `TERMINE` dans l'agenda.

```powershell
pwsh -File scripts/test-dossier.ps1
```

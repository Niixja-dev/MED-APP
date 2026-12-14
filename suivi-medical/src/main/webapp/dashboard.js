'use strict';

const $ = id => document.getElementById(id);
const sections = ['accueil', 'rendezvous', 'disponibilites', 'salle', 'medical', 'comptes', 'statistiques'];
const menus = {
    PATIENT: [['accueil', 'Accueil'], ['rendezvous', 'Mes rendez-vous'], ['disponibilites', 'Prendre rendez-vous'], ['medical', 'Mon dossier'], ['salle', 'Salle vidéo']],
    MEDECIN: [['accueil', 'Accueil'], ['rendezvous', 'Mes consultations'], ['disponibilites', 'Mes disponibilités'], ['salle', 'Salle vidéo']],
    ADMINISTRATEUR: [['accueil', 'Accueil'], ['comptes', 'Comptes utilisateurs'], ['statistiques', 'Statistiques']]
};
const libelles = { PATIENT: 'Patient', MEDECIN: 'Médecin', ADMINISTRATEUR: 'Administrateur' };
const dateHeure = new Intl.DateTimeFormat('fr-FR', { dateStyle: 'medium', timeStyle: 'short' });
let profil;
let rendezVous = [];
let comptes = [];
let professionnels = new Map();
let patients = new Map();
let creneaux = [];
let compteurChargement = 0;
let sectionCourante;
let dateCalendrier = new Date();

function element(tag, texte, classe) {
    const noeud = document.createElement(tag);
    if (texte !== undefined) noeud.textContent = texte;
    if (classe) noeud.className = classe;
    return noeud;
}

function bouton(texte, action, classe = 'secondaire') {
    const noeud = element('button', texte, classe);
    noeud.type = 'button';
    noeud.addEventListener('click', () => tache(action, noeud));
    return noeud;
}

function erreurEcran(message = '') {
    $('avis').textContent = message;
    $('avis').hidden = !message;
}

async function tache(action, controle) {
    if (controle) controle.disabled = true;
    erreurEcran();
    try {
        await action();
    } catch (erreur) {
        if (erreur.statut === 401) {
            arreter('Votre session a expiré.');
            window.location.replace('/consultation.html');
            return;
        }
        erreurEcran(erreur.message);
    } finally {
        if (controle) controle.disabled = false;
    }
}

async function donnees(url, methode = 'GET', corps) {
    if (Date.now() + 10000 >= jetons.expiration) await rafraichirJetons();
    const reponse = await fetch(url, {
        method: methode,
        headers: { Authorization: 'Bearer ' + jetons.acces, ...(corps && { 'Content-Type': 'application/json' }) },
        body: corps ? JSON.stringify(corps) : undefined,
        cache: 'no-store',
        signal: AbortSignal.timeout(12000)
    });
    if (reponse.status === 204) return undefined;
    const contenu = await reponse.json().catch(() => ({}));
    if (!reponse.ok) {
        const erreur = new Error(contenu.message ?? 'Cette action est momentanément indisponible.');
        erreur.statut = reponse.status;
        throw erreur;
    }
    return contenu;
}

function vide(conteneur, message) {
    conteneur.replaceChildren(element('p', message, 'vide'));
}

function nomMedecin(id) {
    return professionnels.get(id)?.nom ?? 'Médecin';
}

function nomPatient(id) {
    return patients.get(id)?.nom ?? 'Patient (profil indisponible)';
}

function estOuverte(item) {
    const debut = new Date(item.creneau.debut).getTime() - 600000;
    const fin = new Date(item.creneau.fin).getTime() + 900000;
    return item.statut === 'CONFIRME' && Date.now() >= debut && Date.now() < fin;
}

function carteRendezVous(item) {
    const carte = element('article', undefined, 'ligne-dashboard');
    const texte = element('div');
    const intitule = profil.role === 'PATIENT' ? nomMedecin(item.creneau.medecinId) : 'Consultation';
    texte.append(element('h3', intitule), element('p', dateHeure.format(new Date(item.creneau.debut))));
    if (item.urgence) texte.append(element('p', 'Demande urgente', 'statut urgence'));
    if (profil.role === 'MEDECIN') {
        texte.append(element('p', 'Patient : ' + nomPatient(item.patientId)));
        texte.append(element('p', 'Motif : ' + item.motif));
    }
    texte.append(element('p', 'Identifiant de la salle vidéo : ' + item.id, 'identifiant-salle'));
    if (item.remplacePar) texte.append(element('p', 'Nouveau rendez-vous : ' + item.remplacePar));
    const actions = element('div', undefined, 'ligne-actions');
    const statut = {
        EN_ATTENTE: profil.role === 'MEDECIN' ? 'À confirmer' : 'En attente du médecin',
        CONFIRME: new Date(item.creneau.fin).getTime() + 900000 <= Date.now() ? 'Passé' : 'Confirmé',
        REFUSE: 'Refusé', ANNULE: 'Annulé', TERMINE: 'Terminée', REPORTE: 'Reporté', PATIENT_ABSENT: 'Patient absent'
    }[item.statut] ?? item.statut;
    actions.append(element('span', statut, 'statut ' + (statut === 'Confirmé' ? 'confirme' : '')));
    if (item.statut === 'EN_ATTENTE' && profil.role === 'MEDECIN') {
        const decider = async decision => {
            await donnees('/agenda/api/medecin/rendez-vous/' + encodeURIComponent(item.id) + '/decision',
                'POST', { decision });
            await chargerRendezVous();
            afficherRendezVous();
            afficherAccueil();
        };
        actions.append(bouton('Accepter', () => decider('CONFIRMER'), 'primaire'));
        actions.append(bouton('Refuser', () => decider('REFUSER')));
    }
    if (item.statut === 'EN_ATTENTE' && profil.role === 'PATIENT') {
        texte.append(element('p', 'La demande sera accessible en vidéo après validation du médecin.', 'aide-rendezvous'));
    }
    if (item.statut === 'CONFIRME') {
        const consultationOuverte = estOuverte(item);
        actions.append(bouton(consultationOuverte ? 'Rejoindre la consultation' : 'Ouvrir la salle vidéo', async () => {
            idRendezVous.value = item.id;
            await naviguer('salle');
        }, 'primaire'));
        if (!consultationOuverte) {
            texte.append(element('p', 'L’identifiant sera prérempli. La salle est accessible à partir de 10 minutes avant le rendez-vous.', 'aide-rendezvous'));
        }
        if (profil.role === 'PATIENT' && new Date(item.creneau.debut) > new Date()) {
            actions.append(bouton('Reporter', async () => {
                const creneauxDisponibles = await donnees('/agenda/api/creneaux');
                const select = $('report-slot');
                select.replaceChildren(...creneauxDisponibles.map(c => {
                    const option = element('option', nomMedecin(c.medecinId) + ' · ' + dateHeure.format(new Date(c.debut)));
                    option.value = c.id; return option;
                }));
                if (!creneauxDisponibles.length) throw new Error('Aucun nouveau créneau disponible.');
                $('report-form').dataset.rendezVous = item.id;
                $('report-modal').showModal();
            }));
        }
        if (profil.role === 'MEDECIN') {
            actions.append(bouton('Dossier et ordonnance', async () => {
                idRendezVous.value = item.id;
                await naviguer('salle');
                await ouvrirDossier();
            }));
            if (new Date(item.creneau.fin) < new Date()) actions.append(bouton('Marquer patient absent', async () => {
                await donnees('/agenda/api/medecin/rendez-vous/' + encodeURIComponent(item.id) + '/patient-absent', 'POST');
                await chargerRendezVous(); afficherRendezVous(); afficherAccueil();
            }));
        }
    }
    const peutAnnuler = new Date(item.creneau.debut) > new Date()
        && (item.statut === 'CONFIRME' || (item.statut === 'EN_ATTENTE' && profil.role === 'PATIENT'));
    if (peutAnnuler) {
        const libelleAnnulation = item.statut === 'EN_ATTENTE' ? 'Retirer ma demande' : 'Annuler le rendez-vous';
        actions.append(bouton(libelleAnnulation, async () => {
            if (!window.confirm('Annuler ce rendez-vous ?')) return;
            await donnees('/agenda/api/rendez-vous/' + encodeURIComponent(item.id) + '/annulation', 'POST');
            await chargerRendezVous();
            afficherRendezVous();
            afficherAccueil();
        }));
    }
    carte.append(texte, actions);
    return carte;
}

async function chargerRendezVous() {
    rendezVous = await donnees('/agenda/api/rendez-vous');
    if (profil?.role === 'MEDECIN') {
        const ids = [...new Set(rendezVous.map(item => item.patientId))];
        await Promise.all(ids.map(async id => {
            if (patients.has(id)) return;
            const rendezVousPatient = rendezVous.find(item => item.patientId === id);
            try {
                const patient = await donnees('/comptes/api/medecin/rendez-vous/'
                    + encodeURIComponent(rendezVousPatient.id) + '/patient');
                patients.set(id, patient);
            } catch {
                patients.set(id, { nom: 'Patient (profil indisponible)' });
            }
        }));
    }
}

function afficherRendezVous() {
    const liste = $('liste-rendezvous');
    if (!rendezVous.length) return vide(liste, 'Aucun rendez-vous enregistré.');
    const mode = $('cal-mode').value;
    const debut = new Date(dateCalendrier); debut.setHours(0, 0, 0, 0);
    const fin = new Date(debut);
    if (mode === 'jour') fin.setDate(fin.getDate() + 1);
    else if (mode === 'semaine') {
        debut.setDate(debut.getDate() - ((debut.getDay() + 6) % 7));
        fin.setTime(debut.getTime()); fin.setDate(fin.getDate() + 7);
    } else if (mode === 'mois') {
        debut.setDate(1); fin.setTime(debut.getTime()); fin.setMonth(fin.getMonth() + 1);
    } else { debut.setTime(0); fin.setFullYear(fin.getFullYear() + 100); }
    const visibles = rendezVous.filter(item => {
        const date = new Date(item.creneau.debut);
        return date >= debut && date < fin;
    }).sort((a, b) => new Date(a.creneau.debut) - new Date(b.creneau.debut));
    if (!visibles.length) return vide(liste, 'Aucun rendez-vous sur cette période.');
    liste.replaceChildren(...visibles.map(carteRendezVous));
}

function indicateur(nom, valeur) {
    const carte = element('article', undefined, 'indicateur');
    carte.append(element('p', nom), element('strong', String(valeur)));
    return carte;
}

function afficherAccueil() {
    const resume = $('indicateurs-accueil');
    const prochains = rendezVous
        .filter(item => item.statut === 'CONFIRME' && new Date(item.creneau.fin).getTime() + 900000 > Date.now())
        .sort((a, b) => new Date(a.creneau.debut) - new Date(b.creneau.debut));
    if (profil.role === 'ADMINISTRATEUR') {
        resume.replaceChildren(...['PATIENT', 'MEDECIN', 'ADMINISTRATEUR'].map(role =>
            indicateur(libelles[role] + 's', comptes.filter(compte => compte.role === role).length)));
        return;
    }
    resume.replaceChildren(indicateur('À venir', prochains.length),
        indicateur('Aujourd’hui', rendezVous.filter(item => item.statut === 'CONFIRME'
            && new Date(item.creneau.debut).toDateString() === new Date().toDateString()).length),
        indicateur('En attente de validation', rendezVous.filter(item => item.statut === 'EN_ATTENTE').length),
        indicateur('Rendez-vous enregistrés', rendezVous.length),
        indicateur('Annulés', rendezVous.filter(item => item.statut === 'ANNULE').length));
    const liste = $('prochains-rendezvous');
    if (!prochains.length) return vide(liste, 'Aucun rendez-vous à venir.');
    liste.replaceChildren(...prochains.slice(0, 3).map(carteRendezVous));
}

function afficherCreneaux() {
    const liste = $('liste-creneaux');
    const choix = $('filtre-medecin').value;
    const filtrage = creneaux.filter(c => (!choix || c.medecinId === choix)
        && (profil.role !== 'MEDECIN' || c.medecinId === profil.id));
    if (!filtrage.length) return vide(liste, 'Aucun créneau disponible.');
    liste.replaceChildren(...filtrage.map(creneau => {
        const ligne = element('article', undefined, 'ligne-dashboard');
        const texte = element('div');
        texte.append(element('h3', dateHeure.format(new Date(creneau.debut))),
            element('p', profil.role === 'PATIENT' ? nomMedecin(creneau.medecinId) :
                'Jusqu’à ' + dateHeure.format(new Date(creneau.fin))));
        ligne.append(texte);
        if (profil.role === 'PATIENT') ligne.append(bouton('Réserver', () => {
            $('reservation-creneau').value = creneau.id;
            $('reservation-date').textContent = nomMedecin(creneau.medecinId) + ' · ' + dateHeure.format(new Date(creneau.debut));
            $('reservation-motif').value = '';
            $('reservation').showModal();
        }, 'primaire'));
        return ligne;
    }));
}

async function chargerCreneaux() {
    creneaux = await donnees('/agenda/api/creneaux');
    afficherCreneaux();
}

function afficherComptes() {
    const recherche = $('recherche-compte').value.trim().toLocaleLowerCase('fr');
    const visibles = comptes.filter(compte => [compte.nom, compte.identifiant, compte.email, libelles[compte.role]]
        .some(texte => texte.toLocaleLowerCase('fr').includes(recherche)));
    const liste = $('liste-comptes');
    if (!visibles.length) return vide(liste, 'Aucun compte trouvé.');
    liste.replaceChildren(...visibles.map(compte => {
        const ligne = element('article', undefined, 'ligne-dashboard');
        const texte = element('div');
        texte.append(element('h3', compte.nom), element('p',
            [compte.identifiant, compte.email, libelles[compte.role]].filter(Boolean).join(' · ')));
        const actions = element('div', undefined, 'ligne-actions');
        actions.append(element('span', compte.actif ? 'Actif' : 'Désactivé', 'statut ' + (compte.actif ? 'confirme' : '')));
        if (compte.role !== 'ADMINISTRATEUR') {
            actions.append(bouton(compte.actif ? 'Désactiver' : 'Réactiver', async () => {
                if (compte.actif && !window.confirm('Désactiver le compte ' + compte.identifiant + ' ?')) return;
                await donnees('/comptes/api/admin/comptes/' + encodeURIComponent(compte.id) + '/etat',
                    'PUT', { actif: !compte.actif });
                comptes = await donnees('/comptes/api/admin/comptes');
                afficherComptes();
            }));
        }
        ligne.append(texte, actions);
        return ligne;
    }));
}

async function afficherStatistiques() {
    const [agenda, medical] = await Promise.all([
        donnees('/agenda/api/admin/statistiques'), donnees('/api/admin/statistiques')
    ]);
    $('indicateurs-statistiques').replaceChildren(
        indicateur('Patients', comptes.filter(c => c.role === 'PATIENT').length),
        indicateur('Rendez-vous', agenda.rendezVous), indicateur('À valider', agenda.enAttente),
        indicateur('Rendez-vous refusés', agenda.refuses), indicateur('Rendez-vous annulés', agenda.annules),
        indicateur('Consultations clôturées', medical.consultations), indicateur('Ordonnances émises', medical.ordonnances)
    );
}

async function naviguer(section) {
    if (!menus[profil.role].some(([nom]) => nom === section)) return;
    sectionCourante = section;
    const chargement = ++compteurChargement;
    for (const nom of sections) $('vue-' + nom).hidden = nom !== section;
    for (const lien of $('navigation').children) {
        if (lien.dataset.section === section) lien.setAttribute('aria-current', 'page');
        else lien.removeAttribute('aria-current');
    }
    const medical = $('dossier');
    if (section === 'medical') $('dossier-personnel').append(medical);
    else if (section === 'salle') $('dossier-salle').append(medical);
    if (section === 'salle' && profil.role === 'MEDECIN') {
        $('ouvrir-dossier').hidden = false;
    }

    switch (section) {
    case 'accueil':
        afficherAccueil();
        break;
    case 'rendezvous':
        await chargerRendezVous();
        if (chargement === compteurChargement) afficherRendezVous();
        break;
    case 'disponibilites':
        await chargerCreneaux();
        break;
    case 'medical':
        dossierPersonnel = true;
        await ouvrirDossier();
        break;
    case 'comptes':
        comptes = await donnees('/comptes/api/admin/comptes');
        if (chargement === compteurChargement) afficherComptes();
        break;
    case 'statistiques':
        await afficherStatistiques();
        break;
    }
}

async function initialiserDashboard() {
    const compte = await donnees('/comptes/api/me');
    const role = ['ADMINISTRATEUR', 'MEDECIN', 'PATIENT'].find(valeur => compte.roles.includes(valeur));
    if (!role) throw new Error('Aucun espace attribué à ce compte.');
    profil = { ...compte, role };
    dossierPersonnel = role === 'PATIENT';
    $('identite-role').textContent = libelles[role];
    $('titre-accueil').textContent = 'Espace ' + libelles[role].toLocaleLowerCase('fr');
    $('sous-titre-accueil').textContent = {
        PATIENT: 'Retrouvez vos rendez-vous et votre suivi médical.',
        MEDECIN: 'Organisez vos créneaux et suivez vos consultations.',
        ADMINISTRATEUR: 'Gérez les comptes et consultez l’activité de la plateforme.'
    }[role];
    $('prochains').hidden = role === 'ADMINISTRATEUR';
    $('publication-creneau').hidden = role !== 'MEDECIN';
    $('filtre-disponibilites').hidden = role !== 'PATIENT';
    $('titre-disponibilites').textContent = role === 'PATIENT' ? 'Prendre rendez-vous' : 'Mes disponibilités';
    $('action-accueil').textContent = {
        PATIENT: 'Prendre rendez-vous', MEDECIN: 'Publier un créneau', ADMINISTRATEUR: 'Voir les comptes'
    }[role];
    $('action-accueil').addEventListener('click', () => tache(() =>
        naviguer(role === 'ADMINISTRATEUR' ? 'comptes' : 'disponibilites')));
    $('navigation').replaceChildren(...menus[role].map(([section, texte]) => {
        const lien = bouton(texte, () => naviguer(section), 'nav-lien');
        lien.dataset.section = section;
        return lien;
    }));
    $('entree-plateforme').hidden = true;
    $('plateforme').hidden = false;
    if (role === 'ADMINISTRATEUR') comptes = await donnees('/comptes/api/admin/comptes');
    else {
        const [annuaire] = await Promise.all([
            donnees('/comptes/api/medecins').catch(() => []), chargerRendezVous()
        ]);
        professionnels = new Map(annuaire.map(item => [item.id, item]));
        for (const medecin of annuaire) {
            const option = element('option', medecin.nom);
            option.value = medecin.id;
            $('filtre-medecin').append(option);
        }
    }
    await naviguer(idRendezVous.value && role !== 'ADMINISTRATEUR' ? 'salle' : 'accueil');
}

$('filtre-medecin').addEventListener('change', afficherCreneaux);
$('cal-mode').addEventListener('change', afficherRendezVous);
$('cal-date').value = new Date().toLocaleDateString('sv-SE');
$('cal-date').addEventListener('change', () => { dateCalendrier = new Date($('cal-date').value + 'T12:00:00'); afficherRendezVous(); });
function deplacerCalendrier(sens) {
    const mode = $('cal-mode').value;
    if (mode === 'jour') dateCalendrier.setDate(dateCalendrier.getDate() + sens);
    else if (mode === 'semaine') dateCalendrier.setDate(dateCalendrier.getDate() + 7 * sens);
    else dateCalendrier.setMonth(dateCalendrier.getMonth() + sens);
    $('cal-date').value = dateCalendrier.toLocaleDateString('sv-SE'); afficherRendezVous();
}
$('cal-prec').addEventListener('click', () => deplacerCalendrier(-1));
$('cal-suiv').addEventListener('click', () => deplacerCalendrier(1));
$('recherche-compte').addEventListener('input', afficherComptes);
$('fermer-reservation').addEventListener('click', () => $('reservation').close());
$('report-cancel').addEventListener('click', () => $('report-modal').close());
$('report-form').addEventListener('submit', evenement => {
    evenement.preventDefault();
    void tache(async () => {
        await donnees('/agenda/api/rendez-vous/' + encodeURIComponent(evenement.currentTarget.dataset.rendezVous) + '/report',
            'POST', { creneauId: $('report-slot').value });
        $('report-modal').close(); await chargerRendezVous(); afficherRendezVous(); afficherAccueil();
    });
});
$('publier-creneau').addEventListener('submit', evenement => {
    evenement.preventDefault();
    void tache(async () => {
        const debut = new Date($('creneau-debut').value);
        const fin = new Date($('creneau-fin').value);
        if (fin <= debut) throw new Error('La fin doit être postérieure au début.');
        await donnees('/agenda/api/medecin/creneaux', 'POST', { debut: debut.toISOString(), fin: fin.toISOString() });
        evenement.target.reset();
        await chargerCreneaux();
        $('retour-creneau').textContent = 'Créneau publié.';
    }, $('publier-bouton'));
});
$('formulaire-reservation').addEventListener('submit', evenement => {
    evenement.preventDefault();
    void tache(async () => {
        try {
            await donnees('/agenda/api/rendez-vous', 'POST', {
                creneauId: $('reservation-creneau').value, motif: $('reservation-motif').value,
                urgence: $('reservation-urgence').checked
            });
        } catch (erreur) {
            $('reservation-erreur').textContent = erreur.message;
            return;
        }
        $('reservation').close();
        await naviguer('rendezvous');
    }, $('confirmer-reservation'));
});
$('formulaire-indisponibilite').addEventListener('submit', evenement => {
    evenement.preventDefault();
    void tache(async () => {
        const debut = new Date($('indispo-debut').value); const fin = new Date($('indispo-fin').value);
        if (fin <= debut) throw new Error('La fin doit être après le début.');
        await donnees('/agenda/api/medecin/indisponibilites', 'POST', {
            debut: debut.toISOString(), fin: fin.toISOString(), motif: $('indispo-motif').value
        });
        evenement.target.reset(); await chargerCreneaux();
        $('retour-creneau').textContent = 'Indisponibilité enregistrée; les créneaux en conflit ne sont plus proposés.';
    }, $('indispo-enregistrer'));
});
$('reservation').addEventListener('close', () => { $('reservation-erreur').textContent = ''; });

$('deconnexion').addEventListener('click', () => {
    arreter();
    const url = new URL(issuer + '/protocol/openid-connect/logout');
    url.search = new URLSearchParams({
        id_token_hint: jetons.identite, post_logout_redirect_uri: location.origin + '/consultation.html',
        client_id: clientId
    });
    jetons = undefined;
    location.assign(url);
});

document.addEventListener('consultation-connectee', () => {
    void tache(initialiserDashboard).then(() => {
        if (!profil) {
            $('connexion').hidden = false;
            $('etat-connexion').textContent = $('avis').textContent;
        }
    });
});

'use strict';

const dossierBouton = document.querySelector('#ouvrir-dossier');
const dossierSection = document.querySelector('#dossier');
const dossierEtat = document.querySelector('#dossier-etat');
const dossierSuite = document.querySelector('#historique');
const formulaireMedical = document.querySelector('#formulaire-medical');
const ordonnanceCases = document.querySelector('#lignes-ordonnance');
let rendezVousMedical;
let dossierPersonnel = false;

async function requeteDossier(chemin, options = {}) {
    if (Date.now() + 10000 >= jetons.expiration) await rafraichirJetons();
    const reponse = await fetch('/api/dossiers/' + chemin, {
        ...options,
        headers: {
            Authorization: 'Bearer ' + jetons.acces,
            ...(options.body ? { 'Content-Type': 'application/json' } : {})
        },
        cache: 'no-store'
    });
    if (!reponse.ok) {
        const problemes = await reponse.json().catch(() => ({}));
        const erreur = new Error(problemes.message ?? 'Le dossier est inaccessible.');
        erreur.statut = reponse.status;
        throw erreur;
    }
    return reponse;
}

async function telechargerOrdonnance(id) {
    const reponse = await requeteDossier('ordonnances/' + encodeURIComponent(id));
    const url = URL.createObjectURL(await reponse.blob());
    const lien = document.createElement('a');
    lien.href = url;
    lien.download = 'ordonnance-' + id + '.pdf';
    lien.click();
    setTimeout(() => URL.revokeObjectURL(url), 60000);
}

function afficherDossier(dossier) {
    document.querySelector('#antecedents').value = dossier.antecedents;
    document.querySelector('#allergies').value = dossier.allergies;
    document.querySelector('#resume-dossier').hidden = !dossierPersonnel;
    document.querySelector('#resume-antecedents').textContent = dossier.antecedents || 'Non renseignés';
    document.querySelector('#resume-allergies').textContent = dossier.allergies || 'Non renseignées';
    dossierSuite.replaceChildren();

    if (!dossier.consultations.length) {
        const info = document.createElement('p');
        info.textContent = 'Aucune consultation enregistrée.';
        dossierSuite.append(info);
    }

    for (const consultation of dossier.consultations) {
        const article = document.createElement('article');
        const date = document.createElement('h4');
        const diagnostic = document.createElement('p');
        date.textContent = new Date(consultation.clotureeLe).toLocaleString('fr-FR');
        diagnostic.textContent = consultation.diagnostic;
        article.append(date, diagnostic);
        const details = consultation.details ?? {};
        for (const [champ, libelle] of Object.entries({
            type: 'Type', symptomes: 'Symptômes', antecedentsMedicaux: 'Antécédents médicaux',
            antecedentsChirurgicaux: 'Antécédents chirurgicaux', antecedentsFamiliaux: 'Antécédents familiaux',
            traitementsActuels: 'Traitements actuels', constantes: 'Constantes', observations: 'Observations',
            examenPhysique: 'Examen physique', diagnosticsSecondaires: 'Diagnostics secondaires',
            examensDemandes: 'Examens demandés', recommandations: 'Suivi et recommandations', dateSuivi: 'Date de suivi'
        })) {
            if (details[champ]) {
                const detail = document.createElement('p');
                detail.textContent = libelle + ' : ' + details[champ];
                article.append(detail);
            }
        }
        if (consultation.notes) {
            const notes = document.createElement('p');
            notes.textContent = 'Notes : ' + consultation.notes;
            article.append(notes);
        }
        if (consultation.ordonnanceDisponible) {
            const bouton = document.createElement('button');
            bouton.type = 'button';
            bouton.textContent = 'Télécharger l’ordonnance';
            bouton.addEventListener('click', () => traiter(() => telechargerOrdonnance(consultation.rendezVousId)));
            article.append(bouton);
        }
        dossierSuite.append(article);
    }
}

async function ouvrirDossier() {
    if (!dossierPersonnel && !idRendezVous.reportValidity()) return;
    const nouveauRendezVous = dossierPersonnel ? undefined : idRendezVous.value;
    if (nouveauRendezVous !== rendezVousMedical) viderCompteRendu();
    rendezVousMedical = nouveauRendezVous;
    const ressource = dossierPersonnel ? 'moi' : 'rendez-vous/' + encodeURIComponent(rendezVousMedical);
    dossierSection.hidden = false;
    formulaireMedical.hidden = true;
    dossierSuite.replaceChildren();
    dossierEtat.textContent = 'Chargement du dossier…';
    const dossier = await (await requeteDossier(ressource)).json();
    afficherDossier(dossier);
    formulaireMedical.hidden = dossierPersonnel;
    document.querySelector('#cloture').disabled = dossier.consultations.some(
        consultation => consultation.rendezVousId === rendezVousMedical);
    dossierEtat.textContent = '';
}

function viderCompteRendu() {
    document.querySelector('#diagnostic').value = '';
    document.querySelector('#notes-medicales').value = '';
    document.querySelector('#instructions').value = '';
    for (const id of ['type-consultation', 'symptomes', 'antecedents-medicaux', 'antecedents-chirurgicaux',
        'antecedents-familiaux', 'traitements-actuels', 'constantes', 'observations', 'examen-physique',
        'diagnostics-secondaires', 'examens-demandes', 'recommandations', 'date-suivi']) {
        document.querySelector('#' + id).value = '';
    }
    ordonnanceCases.replaceChildren();
    document.querySelector('#ajouter-medicament').disabled = false;
}

function ajouterMedicament() {
    if (ordonnanceCases.children.length >= 20) return;
    const ligne = document.querySelector('#modele-medicament').content.cloneNode(true);
    ligne.querySelector('button').addEventListener('click', event => {
        event.currentTarget.closest('fieldset').remove();
        document.querySelector('#ajouter-medicament').disabled = false;
    });
    ordonnanceCases.append(ligne);
    document.querySelector('#ajouter-medicament').disabled = ordonnanceCases.children.length >= 20;
    ordonnanceCases.lastElementChild.querySelector('input').focus();
}

async function traiter(action) {
    try {
        await action();
    } catch (erreur) {
        dossierEtat.textContent = erreur.message;
    }
}

dossierBouton.addEventListener('click', async () => {
    dossierBouton.disabled = true;
    try {
        await traiter(ouvrirDossier);
    } finally {
        dossierBouton.disabled = false;
    }
});
document.querySelector('#ajouter-medicament').addEventListener('click', ajouterMedicament);
document.querySelector('#renseigner-dossier').addEventListener('click', () => traiter(async () => {
    await requeteDossier('rendez-vous/' + encodeURIComponent(rendezVousMedical), {
        method: 'PUT',
        body: JSON.stringify({
            antecedents: document.querySelector('#antecedents').value,
            allergies: document.querySelector('#allergies').value
        })
    });
    dossierEtat.textContent = 'Dossier actualisé.';
}));

formulaireMedical.addEventListener('submit', evenement => {
    evenement.preventDefault();
    const id = rendezVousMedical;
    const bouton = document.querySelector('#cloture');
    bouton.disabled = true;
    void traiter(async () => {
        const donnees = {
            diagnostic: document.querySelector('#diagnostic').value,
            notes: document.querySelector('#notes-medicales').value,
            type: document.querySelector('#type-consultation').value,
            symptomes: document.querySelector('#symptomes').value,
            antecedentsMedicaux: document.querySelector('#antecedents-medicaux').value,
            antecedentsChirurgicaux: document.querySelector('#antecedents-chirurgicaux').value,
            antecedentsFamiliaux: document.querySelector('#antecedents-familiaux').value,
            traitementsActuels: document.querySelector('#traitements-actuels').value,
            constantes: document.querySelector('#constantes').value,
            observations: document.querySelector('#observations').value,
            examenPhysique: document.querySelector('#examen-physique').value,
            diagnosticsSecondaires: document.querySelector('#diagnostics-secondaires').value,
            examensDemandes: document.querySelector('#examens-demandes').value,
            recommandations: document.querySelector('#recommandations').value,
            dateSuivi: document.querySelector('#date-suivi').value
        };
        const medicaments = Array.from(ordonnanceCases.children, ligne => ({
            nom: ligne.querySelector('[name="nom"]').value,
            posologie: ligne.querySelector('[name="posologie"]').value,
            duree: ligne.querySelector('[name="duree"]').value
        }));
        if (medicaments.length) {
            donnees.ordonnance = { medicaments, instructions: document.querySelector('#instructions').value };
        }

        try {
            await requeteDossier('rendez-vous/' + encodeURIComponent(id) + '/cloture', {
                method: 'POST', body: JSON.stringify(donnees)
            });
        } catch (erreur) {
            bouton.disabled = false;
            throw erreur;
        }

        if (session?.id === id) arreter('La consultation est clôturée.');
        if (rendezVousMedical !== id) return;
        viderCompteRendu();
        await ouvrirDossier();
        dossierEtat.textContent = 'Consultation enregistrée.';
    });
});

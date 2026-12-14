'use strict';

const issuer = 'http://localhost:8180/realms/teleconsultation';
const clientId = 'teleconsultation-web';
const callback = location.origin + '/auth/callback';
const champs = Object.fromEntries(
    ['connexion', 'formulaire', 'rendez-vous', 'rejoindre', 'etat', 'videos', 'local',
        'distant', 'commandes', 'micro', 'camera', 'quitter']
        .map(id => [id, document.getElementById(id)])
);
const idRendezVous = champs['rendez-vous'];
let jetons;
let session;

function afficher(message) {
    champs.etat.textContent = message;
}

function base64Url(octets) {
    return btoa(String.fromCharCode(...octets)).replaceAll('+', '-').replaceAll('/', '_').replaceAll('=', '');
}

async function connexion() {
    if (location.origin !== 'http://localhost:5173') {
        throw new Error("Ouvrez cette page sur http://localhost:5173/consultation.html pour vous connecter.");
    }
    const state = crypto.randomUUID();
    const verifier = base64Url(crypto.getRandomValues(new Uint8Array(32)));
    const digest = await crypto.subtle.digest('SHA-256', new TextEncoder().encode(verifier));
    sessionStorage.setItem('consultation-connexion', JSON.stringify({ state, verifier, rendezVous: idRendezVous.value }));
    const url = new URL(issuer + '/protocol/openid-connect/auth');
    url.search = new URLSearchParams({
        client_id: clientId, response_type: 'code', scope: 'openid', redirect_uri: callback,
        code_challenge: base64Url(new Uint8Array(digest)), code_challenge_method: 'S256', state
    });
    location.assign(url);
}

async function obtenirJetons(parametres) {
    const reponse = await fetch(issuer + '/protocol/openid-connect/token', {
        method: 'POST',
        body: new URLSearchParams({ client_id: clientId, ...parametres }),
        cache: 'no-store'
    });
    if (!reponse.ok) {
        const erreur = new Error('La session a expiré. Reconnectez-vous pour rejoindre la salle.');
        erreur.statut = 401;
        throw erreur;
    }
    const contenu = await reponse.json();
    jetons = { acces: contenu.access_token, refresh: contenu.refresh_token, identite: contenu.id_token ?? jetons?.identite,
        expiration: Date.now() + contenu.expires_in * 1000 };
}

async function retourConnexion() {
    const params = new URLSearchParams(location.search);
    idRendezVous.value = params.get('rendezVous') ?? '';
    if (location.pathname !== '/auth/callback') {
        if (params.get('connexion') === '1') await connexion();
        return;
    }

    const demande = JSON.parse(sessionStorage.getItem('consultation-connexion'));
    sessionStorage.removeItem('consultation-connexion');
    history.replaceState(null, '', '/consultation.html');
    if (!demande || demande.state !== params.get('state') || !params.get('code')) {
        throw new Error('La connexion a été interrompue. Réessayez.');
    }
    idRendezVous.value = demande.rendezVous;
    await obtenirJetons({ grant_type: 'authorization_code', code: params.get('code'),
        redirect_uri: callback, code_verifier: demande.verifier });
    champs.rejoindre.disabled = false;
        champs.connexion.hidden = true;
    afficher('Vous êtes connecté. Rejoignez le rendez-vous pour activer la caméra et le micro.');
}

async function api(id, chemin = '', corps) {
    if (Date.now() + 10000 >= jetons.expiration) await rafraichirJetons();
    const reponse = await fetch('/api/salles/' + encodeURIComponent(id) + chemin, {
        method: corps ? 'POST' : 'GET',
        headers: { Authorization: 'Bearer ' + jetons.acces, ...(corps && { 'Content-Type': 'application/json' }) },
        body: corps ? JSON.stringify(corps) : undefined,
        cache: 'no-store',
        signal: AbortSignal.timeout(10000)
    });
    if (reponse.status === 204) return;
    const contenu = await reponse.json().catch(() => ({}));
    if (!reponse.ok) {
        const erreur = new Error(contenu.message ?? 'Accès à la salle refusé.');
        erreur.statut = reponse.status;
        throw erreur;
    }
    return contenu;
}

let rafraichissement;
function rafraichirJetons() {
    if (!rafraichissement) {
        rafraichissement = obtenirJetons({ grant_type: 'refresh_token', refresh_token: jetons.refresh })
            .finally(() => { rafraichissement = undefined; });
    }
    return rafraichissement;
}

function arreter(message) {
    if (session) {
        clearTimeout(session.minuterie);
        session.pair?.close();
        session.media.getTracks().forEach(piste => piste.stop());
        session = undefined;
    }
    champs.local.srcObject = null;
    champs.distant.srcObject = null;
    champs.videos.hidden = true;
    champs.commandes.hidden = true;
    champs.rejoindre.disabled = !jetons;
    idRendezVous.disabled = false;
    if (message) afficher(message);
}

function preparerPair(appel) {
    appel.pair?.close();
    champs.distant.srcObject = null;
    const pair = new RTCPeerConnection({ iceServers: appel.iceServers });
    appel.pair = pair;
    appel.media.getTracks().forEach(piste => pair.addTrack(piste, appel.media));
    pair.ontrack = ({ streams }) => {
        if (appel.pair === pair && session === appel) champs.distant.srcObject = streams[0];
    };
    pair.onconnectionstatechange = () => {
        if (appel.pair !== pair || session !== appel) return;
        switch (pair.connectionState) {
        case 'connected':
            afficher('Vous êtes en consultation.');
            break;
        case 'disconnected':
            afficher('Connexion interrompue. Reconnexion en cours.');
            break;
        case 'failed':
            arreter('La connexion vidéo a échoué. Rejoignez à nouveau la salle.');
            break;
        }
    };
    return pair;
}

async function descriptionLocale(pair, description) {
    await pair.setLocalDescription(description);
    if (pair.iceGatheringState !== 'complete') {
        await new Promise(resolve => {
            const fin = () => {
                clearTimeout(limite);
                pair.removeEventListener('icegatheringstatechange', verifier);
                resolve();
            };
            const verifier = () => { if (pair.iceGatheringState === 'complete') fin(); };
            const limite = setTimeout(fin, 5000);
            pair.addEventListener('icegatheringstatechange', verifier);
            verifier();
        });
    }
    return pair.localDescription?.sdp;
}

async function publierOffre(appel) {
    const pair = preparerPair(appel);
    const sdp = await descriptionLocale(pair, await pair.createOffer());
    if (session !== appel) return;
    const nouvelleOffre = await api(appel.id, '/offre', { sdp });
    appel.version = nouvelleOffre.version;
    afficher('En attente du patient.');
}

async function traiterEtat(appel, etat) {
    if (appel.role === 'MEDECIN') {
        if (!etat.version) {
            await publierOffre(appel);
        } else if (etat.version !== appel.version) {
            arreter('Une autre session médecin est active. Rejoignez pour reprendre la consultation.');
        } else if (etat.reponse && !appel.pair.remoteDescription) {
            await appel.pair.setRemoteDescription({ type: 'answer', sdp: etat.reponse });
        }
        return;
    }

    if (!etat.offre || etat.version === appel.version) return;
    if (etat.reponsePresente) {
        await api(appel.id, '/reconnexion', { version: etat.version });
        afficher('Demande de reconnexion envoyée au médecin.');
        return;
    }
    const pair = preparerPair(appel);
    await pair.setRemoteDescription({ type: 'offer', sdp: etat.offre });
    const sdp = await descriptionLocale(pair, await pair.createAnswer());
    if (session !== appel) return;
    await api(appel.id, '/reponse', { sdp, version: etat.version });
    appel.version = etat.version;
}

async function actualiser(appel) {
    let etat;
    try {
        etat = await api(appel.id);
    } catch (erreur) {
        if (session === appel) {
            if (erreur.statut === 401) {
                jetons = undefined;
                champs.connexion.hidden = false;
            }
            arreter(erreur.message);
        }
        return;
    }
    if (session !== appel) return;
    try {
        await traiterEtat(appel, etat);
    } catch (erreur) {
        // Le partenaire a pu remplacer l'offre pendant la négociation.
        if (erreur.statut !== 409 && session === appel) arreter(erreur.message);
    }
    if (session === appel) appel.minuterie = setTimeout(() => actualiser(appel), 2000);
}

async function rejoindre(evenement) {
    evenement.preventDefault();
    const id = idRendezVous.value;
    champs.rejoindre.disabled = true;
    try {
        const etat = await api(id);
        if (!navigator.mediaDevices?.getUserMedia || !window.RTCPeerConnection) {
            throw new Error('La vidéo nécessite un navigateur compatible et une page HTTPS ou localhost.');
        }
        const media = await navigator.mediaDevices.getUserMedia({ video: true, audio: true });
        session = { id, role: etat.role, iceServers: etat.iceServers, media };
        idRendezVous.disabled = true;
        champs.local.srcObject = media;
        champs.videos.hidden = false;
        champs.commandes.hidden = false;
        champs.micro.textContent = 'Couper le micro';
        champs.camera.textContent = 'Couper la caméra';
        afficher('En attente du médecin.');
        if (session.role === 'MEDECIN') await publierOffre(session);
        if (session) void actualiser(session);
    } catch (erreur) {
        if (erreur.statut === 401 || (jetons && Date.now() >= jetons.expiration)) {
            jetons = undefined;
            champs.connexion.hidden = false;
        }
        arreter(erreur.name === 'NotAllowedError' ? 'Autorisez la caméra et le micro pour rejoindre la salle.' : erreur.message);
    }
}

function basculer(type, bouton, couper, activer) {
    const pistes = session.media.getTracks().filter(piste => piste.kind === type);
    const etat = !pistes.some(piste => piste.enabled);
    pistes.forEach(piste => { piste.enabled = etat; });
    bouton.textContent = etat ? couper : activer;
}

champs.connexion.addEventListener('click', () => connexion().catch(erreur => {
    document.getElementById('etat-connexion').textContent = erreur.message;
}));
champs.formulaire.addEventListener('submit', rejoindre);
champs.quitter.addEventListener('click', () => arreter('Vous avez quitté la salle.'));
champs.micro.addEventListener('click', () => basculer('audio', champs.micro, 'Couper le micro', 'Activer le micro'));
champs.camera.addEventListener('click', () => basculer('video', champs.camera, 'Couper la caméra', 'Activer la caméra'));
champs.distant.addEventListener('click', () => { void champs.distant.play().catch(() => {}); });
window.addEventListener('pagehide', () => arreter());
void retourConnexion()
    .then(() => { if (jetons) document.dispatchEvent(new Event('consultation-connectee')); })
    .catch(erreur => { document.getElementById('etat-connexion').textContent = erreur.message; });

'use strict';
const bouton = document.querySelector('#afficher-mot-de-passe');
const champ = document.querySelector('#password');
bouton?.addEventListener('click', () => {
    const visible = champ.type === 'password';
    champ.type = visible ? 'text' : 'password';
    bouton.textContent = visible ? 'Masquer' : 'Afficher';
    bouton.setAttribute('aria-pressed', String(visible));
});

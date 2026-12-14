<!doctype html>
<html lang="fr">
<head>
    <meta charset="utf-8">
    <meta name="viewport" content="width=device-width, initial-scale=1">
    <meta name="referrer" content="no-referrer">
    <title>Votre espace santé</title>
    <link rel="stylesheet" href="${url.resourcesPath}/css/connexion.css">
    <script src="${url.resourcesPath}/js/connexion.js" defer></script>
</head>
<body>
<main class="connexion">
    <aside class="presentation">
        <div class="cercles" aria-hidden="true"></div>
        <div class="introduction">
            <p class="sur-titre">Téléconsultation &amp; suivi</p>
            <h1>Prenez soin de vous,<br>où que vous soyez.</h1>
            <p>Consultez des professionnels de santé, gérez vos rendez-vous et retrouvez votre suivi depuis un seul espace.</p>
        </div>
    </aside>
    <section class="entree" aria-labelledby="titre">
        <div class="panneau">
            <h2 id="titre">Votre espace santé</h2>
            <p class="description">Connectez-vous pour retrouver vos consultations.</p>
            <#if social?? && social.providers?has_content>
                <div class="fournisseurs">
                <#list social.providers as provider>
                    <a class="fournisseur" href="${provider.loginUrl}">Continuer avec ${provider.displayName}</a>
                </#list>
                </div>
                <div class="separateur"><span>ou</span></div>
            </#if>
            <#if messagesPerField.existsError('username','password')>
                <p class="alerte" role="alert">Identifiant ou mot de passe incorrect.</p>
            <#elseif message?has_content && !isAppInitiatedAction??>
                <p class="alerte" role="status">${kcSanitize(message.summary)?no_esc}</p>
            </#if>
            <#if realm.password>
            <form id="kc-form-login" action="${url.loginAction}" method="post">
                <#if !usernameHidden??>
                    <label for="username">Adresse e-mail ou identifiant</label>
                    <input id="username" name="username" value="${(login.username!'')}" placeholder="nom@exemple.com" autocomplete="username" required autofocus>
                </#if>
                <label for="password">Mot de passe</label>
                <div class="mot-de-passe">
                    <input id="password" name="password" type="password" autocomplete="current-password" placeholder="••••••••••" required>
                    <button type="button" id="afficher-mot-de-passe" aria-controls="password" aria-pressed="false">Afficher</button>
                </div>
                <div class="options">
                    <#if realm.rememberMe && !usernameHidden??>
                        <label><input type="checkbox" name="rememberMe" <#if login.rememberMe??>checked</#if>> Se souvenir de moi</label>
                    </#if>
                    <#if realm.resetPasswordAllowed>
                        <a href="${url.loginResetCredentialsUrl}">Mot de passe oublié ?</a>
                    </#if>
                </div>
                <#if auth.selectedCredential?has_content>
                    <input type="hidden" name="credentialId" value="${auth.selectedCredential}">
                </#if>
                <button class="valider" name="login" type="submit">Se connecter</button>
            </form>
            </#if>
            <#if realm.registrationAllowed && !registrationDisabled??>
                <p class="inscription">Pas encore de compte ? <a href="${url.registrationUrl}">Créer un compte</a></p>
            </#if>
        </div>
    </section>
</main>
</body>
</html>

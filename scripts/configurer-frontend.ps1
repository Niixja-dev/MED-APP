# Met à niveau une installation locale déjà initialisée, sans réimporter le domaine.
$ErrorActionPreference = 'Stop'
$base = 'http://localhost:8180'
$racine = Split-Path -Parent $PSScriptRoot
$envPath = Join-Path $racine '.env'
if (!(Test-Path -LiteralPath $envPath)) {
    throw 'Copie .env.example vers .env et renseigne les valeurs locales avant de lancer ce script.'
}
$configuration = @{}
foreach ($ligne in Get-Content -LiteralPath $envPath) {
    if ($ligne -match '^\s*([A-Za-z_][A-Za-z0-9_]*)\s*=\s*(.*?)\s*$') {
        $valeur = $Matches[2].Trim()
        if ($valeur.Length -ge 2 -and $valeur[0] -eq $valeur[-1] -and $valeur[0] -in @('"', "'")) {
            $valeur = $valeur.Substring(1, $valeur.Length - 2)
        }
        $configuration[$Matches[1]] = $valeur
    }
}
$utilisateur = $env:KEYCLOAK_ADMIN_USERNAME ?? $configuration.KEYCLOAK_ADMIN_USERNAME ?? 'local-admin'
$motDePasse = $env:KEYCLOAK_ADMIN_PASSWORD ?? $configuration.KEYCLOAK_ADMIN_PASSWORD
$secret = $env:KEYCLOAK_SERVICE_SECRET ?? $configuration.KEYCLOAK_SERVICE_SECRET
if ([string]::IsNullOrWhiteSpace($motDePasse) -or [string]::IsNullOrWhiteSpace($secret)) {
    throw 'KEYCLOAK_ADMIN_PASSWORD et KEYCLOAK_SERVICE_SECRET doivent être définis dans .env.'
}
$disponible = $false
for ($essai = 0; $essai -lt 20; $essai++) {
    try {
        $null = Invoke-RestMethod "$base/realms/teleconsultation/.well-known/openid-configuration" -TimeoutSec 3
        $disponible = $true
        break
    } catch { Start-Sleep -Seconds 2 }
}
if (!$disponible) { throw 'Keycloak est indisponible.' }

$admin = Invoke-RestMethod "$base/realms/master/protocol/openid-connect/token" -Method Post -Body @{
    grant_type = 'password'; client_id = 'admin-cli'; username = $utilisateur; password = $motDePasse
}
$headers = @{ Authorization = "Bearer $($admin.access_token)" }
$domaine = "$base/admin/realms/teleconsultation"

function Enregistrer-Keycloak([string] $Chemin, [string] $Methode, $Donnees) {
    Invoke-RestMethod "$domaine$Chemin" -Headers $headers -Method $Methode -ContentType 'application/json' `
        -Body (ConvertTo-Json -InputObject $Donnees -Depth 10 -Compress)
}

$null = Enregistrer-Keycloak '' 'PUT' @{ loginTheme = 'espace-sante'; rememberMe = $true }
$web = Invoke-RestMethod "$domaine/clients?clientId=teleconsultation-web" -Headers $headers
$web = $web[0]
$web.attributes | Add-Member -NotePropertyName 'post.logout.redirect.uris' `
    -NotePropertyValue 'http://localhost:5173/consultation.html' -Force
$null = Enregistrer-Keycloak "/clients/$($web.id)" 'PUT' @{ attributes = $web.attributes }

$annuaire = Invoke-RestMethod "$domaine/clients?clientId=teleconsultation-comptes" -Headers $headers
if ($annuaire.Count -eq 0) {
    $null = Enregistrer-Keycloak '/clients' 'POST' @{
        clientId = 'teleconsultation-comptes'; enabled = $true; protocol = 'openid-connect'
        publicClient = $false; serviceAccountsEnabled = $true; fullScopeAllowed = $true; secret = $secret
        standardFlowEnabled = $false; directAccessGrantsEnabled = $false
    }
    $annuaire = Invoke-RestMethod "$domaine/clients?clientId=teleconsultation-comptes" -Headers $headers
}
$compte = Invoke-RestMethod "$domaine/clients/$($annuaire[0].id)/service-account-user" -Headers $headers
$gestion = Invoke-RestMethod "$domaine/clients?clientId=realm-management" -Headers $headers
$roles = @('view-users', 'manage-users' | ForEach-Object {
    Invoke-RestMethod "$domaine/clients/$($gestion[0].id)/roles/$_" -Headers $headers
})
$null = Enregistrer-Keycloak "/users/$($compte.id)/role-mappings/clients/$($gestion[0].id)" 'POST' $roles
$null = Invoke-RestMethod "$base/realms/teleconsultation/protocol/openid-connect/token" -Method Post -Body @{
    grant_type = 'client_credentials'; client_id = 'teleconsultation-comptes'; client_secret = $secret
}
Write-Output 'Thème de connexion et annuaire Keycloak configurés.'

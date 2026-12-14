$ErrorActionPreference = 'Stop'

$racine = Split-Path -Parent $PSScriptRoot
$envPath = Join-Path $racine '.env'
if (!(Test-Path -LiteralPath $envPath)) {
    throw 'Copie .env.example vers .env et renseigne des valeurs locales uniques.'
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

$requis = @(
    'KEYCLOAK_ADMIN_PASSWORD', 'KEYCLOAK_SERVICE_SECRET', 'AGENDA_DB_PASSWORD', 'MEDICAL_DB_PASSWORD',
    'DEMO_PATIENT_PASSWORD', 'DEMO_MEDECIN_PASSWORD', 'DEMO_ADMIN_PASSWORD'
)
foreach ($nom in $requis) {
    if ([string]::IsNullOrWhiteSpace($configuration[$nom])) { throw "La variable $nom doit être définie dans .env." }
}

$modele = Join-Path $racine 'infra/keycloak/teleconsultation-realm.template.json'
$cible = Join-Path $racine 'infra/keycloak/teleconsultation-realm.json'
$realm = Get-Content -LiteralPath $modele -Raw | ConvertFrom-Json -AsHashtable
$client = $realm.clients | Where-Object { $_.clientId -eq 'teleconsultation-comptes' }
if ($null -eq $client) { throw 'Client Keycloak de service introuvable dans le modèle.' }
$client.secret = $configuration.KEYCLOAK_SERVICE_SECRET

$motsDePasse = @{
    patient = $configuration.DEMO_PATIENT_PASSWORD
    medecin = $configuration.DEMO_MEDECIN_PASSWORD
    'admin-demo' = $configuration.DEMO_ADMIN_PASSWORD
}
foreach ($utilisateur in $realm.users) {
    if ($motsDePasse.ContainsKey($utilisateur.username)) {
        $utilisateur.credentials = @(@{ type = 'password'; value = $motsDePasse[$utilisateur.username]; temporary = $false })
    }
}

$json = ConvertTo-Json -InputObject $realm -Depth 100
[System.IO.File]::WriteAllText($cible, $json + "`n", [System.Text.UTF8Encoding]::new($false))
Write-Output 'Configuration Keycloak locale générée; le fichier reste ignoré par Git.'

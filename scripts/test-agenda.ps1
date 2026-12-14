# Exécuter sous PowerShell 7 avec Docker Compose démarré.
$ErrorActionPreference = 'Stop'
. "$PSScriptRoot/test-auth.ps1" -FonctionsSeulement

$api = 'http://127.0.0.1:8082/api'
$patient = Get-DemoToken 'patient'
$medecin = Get-DemoToken 'medecin'
$admin = Get-DemoToken 'admin-demo'
$rendezVousTest = @()
$creneauxTest = @()

function Assert-Agenda {
    param([string] $Path, [int] $Expected, [string] $Token, [string] $Method = 'GET', $Body)
    $parameters = @{ Uri = "$api/$Path"; Method = $Method; SkipHttpErrorCheck = $true }
    if ($Token) { $parameters.Headers = @{ Authorization = "Bearer $Token" } }
    if ($null -ne $Body) {
        $parameters.ContentType = 'application/json'
        $parameters.Body = $Body | ConvertTo-Json -Compress
    }
    $response = Invoke-WebRequest @parameters
    if ($response.StatusCode -ne $Expected) {
        throw "$Method $Path : HTTP $($response.StatusCode), attendu $Expected. $($response.Content)"
    }
    if ($response.Content -and $response.Headers['Content-Type'] -match 'application/json') {
        return ,($response.Content | ConvertFrom-Json -NoEnumerate)
    }
}

function Nettoyer-AgendaTest {
    param([string[]] $RendezVousIds, [string[]] $CreneauIds)
    $guid = '^[a-fA-F0-9]{8}-[a-fA-F0-9]{4}-[a-fA-F0-9]{4}-[a-fA-F0-9]{4}-[a-fA-F0-9]{12}$'
    $rendezVousSql = @($RendezVousIds | Where-Object { $_ -match $guid }) -join "','"
    $creneauxSql = @($CreneauIds | Where-Object { $_ -match $guid }) -join "','"
    if (!$rendezVousSql -and !$creneauxSql) { return }
    $sql = @"
DELETE FROM rendez_vous WHERE id IN ('$rendezVousSql');
DELETE FROM creneau WHERE id IN ('$creneauxSql')
  AND NOT EXISTS (SELECT 1 FROM rendez_vous WHERE creneau_id = creneau.id);
"@
    docker compose exec -T agenda-db psql -v ON_ERROR_STOP=1 -U agenda -d agenda -c $sql
    if ($LASTEXITCODE -ne 0) { throw 'Les données temporaires du test agenda n’ont pas pu être supprimées.' }
}

$null = Assert-Agenda 'creneaux' 401
$null = Assert-Agenda 'rendez-vous' 403 $admin

try {
# Une date différente à chaque exécution préserve les données des autres tests.
$debut = [DateTimeOffset]::UtcNow.AddDays(2).AddMinutes((Get-Random -Minimum 0 -Maximum 50000))
$periode = @{ debut = $debut.ToString('o'); fin = $debut.AddMinutes(20).ToString('o') }
$null = Assert-Agenda 'medecin/creneaux' 403 $patient 'POST' $periode
$null = Assert-Agenda 'medecin/creneaux' 400 $medecin 'POST' @{ debut = $periode.fin; fin = $periode.debut }
$creneau = Assert-Agenda 'medecin/creneaux' 201 $medecin 'POST' $periode
$creneauxTest += $creneau.id
$null = Assert-Agenda 'medecin/creneaux' 409 $medecin 'POST' $periode

$disponibilites = Assert-Agenda 'creneaux' 200 $patient
if ($creneau.id -notin $disponibilites.id) { throw 'Le créneau publié manque dans les disponibilités.' }

$demande = @{ creneauId = $creneau.id; motif = 'Rendez-vous fictif de test' }
$null = Assert-Agenda 'rendez-vous' 403 $medecin 'POST' $demande
$client = [Net.Http.HttpClient]::new()
$client.DefaultRequestHeaders.Authorization = [Net.Http.Headers.AuthenticationHeaderValue]::new('Bearer', $patient)
try {
    $json = $demande | ConvertTo-Json -Compress
    $premiere = $client.PostAsync("$api/rendez-vous", [Net.Http.StringContent]::new($json, [Text.Encoding]::UTF8, 'application/json'))
    $seconde = $client.PostAsync("$api/rendez-vous", [Net.Http.StringContent]::new($json, [Text.Encoding]::UTF8, 'application/json'))
    $reponses = @($premiere.GetAwaiter().GetResult(), $seconde.GetAwaiter().GetResult())
    $codes = @($reponses | ForEach-Object { [int] $_.StatusCode } | Sort-Object)
    if (($codes -join ',') -ne '201,409') { throw "Réservations simultanées : HTTP $($codes -join ',')." }
    $creation = $reponses | Where-Object { [int] $_.StatusCode -eq 201 }
    $reservation = $creation.Content.ReadAsStringAsync().GetAwaiter().GetResult() | ConvertFrom-Json
    $rendezVousTest += $reservation.id
} finally {
    $client.Dispose()
}

$disponibilites = Assert-Agenda 'creneaux' 200 $patient
if ($reservation.statut -ne 'EN_ATTENTE' -or $creneau.id -in $disponibilites.id) {
    throw 'Le créneau doit être réservé en attente de validation et retiré des disponibilités.'
}
foreach ($token in @($patient, $medecin)) {
    $liste = Assert-Agenda 'rendez-vous' 200 $token
    if ($reservation.id -notin $liste.id) { throw 'Rendez-vous manquant pour un participant.' }
}
$fiche = Assert-Agenda "rendez-vous/$($reservation.id)" 200 $medecin
if ($fiche.id -ne $reservation.id) { throw 'Le détail du rendez-vous est incorrect.' }
$decision = Assert-Agenda "medecin/rendez-vous/$($reservation.id)/decision" 200 $medecin 'POST' @{ decision = 'CONFIRMER' }
if ($decision.statut -ne 'CONFIRME') { throw 'Le médecin doit confirmer la demande.' }
$null = Assert-Agenda "rendez-vous/$([guid]::NewGuid())" 404 $patient

$annulation = Assert-Agenda "rendez-vous/$($reservation.id)/annulation" 200 $patient 'POST'
$repetition = Assert-Agenda "rendez-vous/$($reservation.id)/annulation" 200 $patient 'POST'
if ($annulation.statut -ne 'ANNULE' -or $annulation.annuleLe -ne $repetition.annuleLe) {
    throw "L'annulation répétée doit conserver le même résultat."
}
$nouveau = Assert-Agenda 'rendez-vous' 201 $patient 'POST' $demande
$rendezVousTest += $nouveau.id
if ($nouveau.id -eq $reservation.id) { throw 'La nouvelle réservation doit avoir son propre identifiant.' }
$refus = Assert-Agenda "medecin/rendez-vous/$($nouveau.id)/decision" 200 $medecin 'POST' @{ decision = 'REFUSER' }
if ($refus.statut -ne 'REFUSE') { throw 'Le médecin doit pouvoir refuser une demande.' }

Write-Output 'Agenda vérifié : demandes, validation et refus du médecin, réservations simultanées 201/409 et annulation.'
} finally {
    Nettoyer-AgendaTest $rendezVousTest $creneauxTest
}

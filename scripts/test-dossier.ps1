# Exécuter sous PowerShell 7 avec les services Docker Compose démarrés.
$ErrorActionPreference = 'Stop'
. "$PSScriptRoot/test-auth.ps1" -FonctionsSeulement

$agenda = 'http://localhost:8082/api'
$medical = 'http://localhost:8083/api'
$patient = Get-DemoToken 'patient'
$medecin = Get-DemoToken 'medecin'
$admin = Get-DemoToken 'admin-demo'
$rendezVousTest = [System.Collections.Generic.List[string]]::new()
$creneauxTest = [System.Collections.Generic.List[string]]::new()

function Appeler-Medical {
    param([string] $Uri, [int] $Attendu, [string] $Token, [string] $Methode = 'GET', $Corps)
    $parametres = @{ Uri = $Uri; Method = $Methode; SkipHttpErrorCheck = $true }
    if ($Token) { $parametres.Headers = @{ Authorization = "Bearer $Token" } }
    if ($null -ne $Corps) {
        $parametres.ContentType = 'application/json'
        $parametres.Body = $Corps | ConvertTo-Json -Depth 8 -Compress
    }
    $reponse = Invoke-WebRequest @parametres
    if ($reponse.StatusCode -ne $Attendu) {
        throw "$Methode $Uri : HTTP $($reponse.StatusCode), attendu $Attendu. $($reponse.Content)"
    }
    if ($reponse.Headers['Content-Type'] -match 'application/json') {
        return ($reponse.Content | ConvertFrom-Json)
    }
    return $reponse
}

function Nouveau-RendezVous {
    foreach ($essai in 1..10) {
        $debut = [DateTimeOffset]::UtcNow.AddDays(90).AddMinutes((Get-Random -Minimum 0 -Maximum 100000))
        $creneau = Invoke-WebRequest "$agenda/medecin/creneaux" -Headers @{ Authorization = "Bearer $medecin" } `
            -Method Post -ContentType 'application/json' -Body (@{
                debut = $debut.ToString('o')
                fin = $debut.AddMinutes(20).ToString('o')
            } | ConvertTo-Json) -SkipHttpErrorCheck
        if ($creneau.StatusCode -eq 409) { continue }
        if ($creneau.StatusCode -ne 201) { throw "Création du créneau : HTTP $($creneau.StatusCode)." }
        $creneauId = ($creneau.Content | ConvertFrom-Json).id
        $creneauxTest.Add($creneauId)
        $reservation = Appeler-Medical "$agenda/rendez-vous" 201 $patient 'POST' @{
            creneauId = $creneauId
            motif = 'Dossier fictif de test'
        }
        $rendezVousTest.Add($reservation.id)
        $decision = Appeler-Medical "$agenda/medecin/rendez-vous/$($reservation.id)/decision" 200 $medecin 'POST' @{
            decision = 'CONFIRMER'
        }
        if ($decision.statut -ne 'CONFIRME') { throw 'Le médecin doit confirmer la consultation de test.' }
        return $reservation
    }
    throw 'Aucun créneau de test disponible.'
}

function Nettoyer-DonneesDossierTest {
    $format = '^[a-fA-F0-9]{8}-[a-fA-F0-9]{4}-[a-fA-F0-9]{4}-[a-fA-F0-9]{4}-[a-fA-F0-9]{12}$'
    $ids = @($rendezVousTest | Where-Object { $_ -match $format })
    if (!$ids.Count) { return }
    $liste = $ids -join "','"
    docker compose exec -T medical-db psql -v ON_ERROR_STOP=1 -U medical -d medical `
        -c "DELETE FROM consultation WHERE rendez_vous_id IN ('$liste');"
    if ($LASTEXITCODE -ne 0) { throw 'Echec du nettoyage des donnees temporaires du test dossier.' }
    $slots = @($creneauxTest | Where-Object { $_ -match $format }) -join "','"
    docker compose exec -T agenda-db psql -v ON_ERROR_STOP=1 -U agenda -d agenda -c @"
DELETE FROM rendez_vous WHERE id IN ('$liste');
DELETE FROM creneau WHERE id IN ('$slots')
  AND NOT EXISTS (SELECT 1 FROM rendez_vous WHERE creneau_id = creneau.id);
"@
    if ($LASTEXITCODE -ne 0) { throw 'Echec du nettoyage des rendez-vous temporaires de test dossier.' }
}

try {
$null = Appeler-Medical "$medical/dossiers/moi" 401
$null = Appeler-Medical "$medical/dossiers/moi" 403 $admin
$null = Appeler-Medical "$medical/dossiers/moi" 403 $medecin
$initial = Appeler-Medical "$medical/dossiers/moi" 200 $patient

$avec = Nouveau-RendezVous
$sans = Nouveau-RendezVous
$uriAvec = "$medical/dossiers/rendez-vous/$($avec.id)"
$uriSans = "$medical/dossiers/rendez-vous/$($sans.id)"
$null = Appeler-Medical $uriAvec 403 $patient
$null = Appeler-Medical "$uriAvec/cloture" 403 $patient 'POST' @{ diagnostic = 'Interdit' }
$null = Appeler-Medical "$medical/dossiers/rendez-vous/$([guid]::NewGuid())" 404 $medecin
    $null = Appeler-Medical $uriAvec 204 $medecin 'PUT' @{
        antecedents = 'Antécédents fictifs'
        allergies = 'Allergies fictives'
    }
    $dossier = Appeler-Medical $uriAvec 200 $medecin
    if ($dossier.allergies -ne 'Allergies fictives') { throw 'Mise à jour des allergies absente.' }

    $diagnostic = 'Compte rendu fictif de contrôle'
    $notes = 'Note interne fictive'
    $null = Appeler-Medical "$uriAvec/cloture" 400 $medecin 'POST' @{
        diagnostic = $diagnostic
        ordonnance = @{ medicaments = @() }
    }
    $cloture = Appeler-Medical "$uriAvec/cloture" 201 $medecin 'POST' @{
        diagnostic = $diagnostic
        notes = $notes
        ordonnance = @{
            instructions = 'Données fictives pour la recette.'
            medicaments = @(
                @{ nom = 'Produit fictif A'; posologie = 'Consigne fictive A'; duree = 'Durée fictive' },
                @{ nom = 'Produit fictif B'; posologie = 'Consigne fictive B'; duree = 'Durée fictive' }
            )
        }
    }
    if (!$cloture.ordonnanceDisponible) { throw 'Le PDF doit être annoncé.' }

    $doublon = Appeler-Medical "$uriAvec/cloture" 200 $medecin 'POST' @{ diagnostic = 'Doublon fictif' }
    if (!$doublon.ordonnanceDisponible) { throw 'Une seconde cloture doit conserver la prescription enregistree.' }
    $null = Appeler-Medical "$medical/salles/$($avec.id)" 409 $patient
    $null = Appeler-Medical "$uriSans/cloture" 201 $medecin 'POST' @{ diagnostic = 'Consultation fictive sans ordonnance' }

    $dossierPatient = Appeler-Medical "$medical/dossiers/moi" 200 $patient
    $consultation = $dossierPatient.consultations | Where-Object rendezVousId -eq $avec.id
    if ($consultation.diagnostic -ne $diagnostic -or !$consultation.ordonnanceDisponible -or $consultation.PSObject.Properties['notes']) {
        throw 'Le patient doit voir le diagnostic et le lien PDF. Les notes sont réservées au médecin auteur.'
    }
    $dossierMedecin = Appeler-Medical $uriAvec 200 $medecin
    if (($dossierMedecin.consultations | Where-Object rendezVousId -eq $avec.id).notes -ne $notes) {
        throw 'Le médecin doit voir ses notes.'
    }

    $urlPdf = "$medical/dossiers/ordonnances/$($avec.id)"
    $null = Appeler-Medical $urlPdf 403 $admin
    $null = Appeler-Medical "$medical/dossiers/ordonnances/$($sans.id)" 404 $patient
    foreach ($jeton in @($patient, $medecin)) {
        $pdf = Appeler-Medical $urlPdf 200 $jeton
        if ($pdf.Headers['Content-Type'] -notmatch 'application/pdf' -or
                [Text.Encoding]::ASCII.GetString($pdf.Content, 0, 5) -ne '%PDF-') {
            throw 'Le document téléchargé ne contient pas un PDF.'
        }
    }

    if ($env:PFA_TEST_PDF_PATH) {
        [IO.File]::WriteAllBytes($env:PFA_TEST_PDF_PATH, $pdf.Content)
    }
} finally {
    try {
        if ($uriAvec -and $initial) {
            $null = Appeler-Medical $uriAvec 204 $medecin 'PUT' @{
                antecedents = $initial.antecedents
                allergies = $initial.allergies
            }
        }
    } finally {
        Nettoyer-DonneesDossierTest
    }
}
Write-Output 'Dossier vérifié : rôles, antécédents et allergies, clôture unique, branches avec et sans ordonnance, accès au PDF.'

# Exécuter sous PowerShell 7 avec les conteneurs démarrés.
param([switch] $FonctionsSeulement)

$ErrorActionPreference = 'Stop'

function Get-LocalSecret([string] $Name) {
    $envPath = Join-Path $PSScriptRoot '..\.env'
    if (!(Test-Path -LiteralPath $envPath)) { throw 'Le fichier .env local est requis.' }
    foreach ($line in Get-Content -LiteralPath $envPath) {
        if ($line -match "^\s*$([regex]::Escape($Name))\s*=\s*(.*?)\s*$") {
            return $Matches[1].Trim().Trim('"').Trim("'")
        }
    }
    throw "La variable $Name est absente de .env."
}

function Get-DemoToken([string] $Username) {
    $issuer = 'http://localhost:8180/realms/teleconsultation'
    $clientId = 'teleconsultation-web'
    $callback = 'http://localhost:5173/auth/callback'
    $verifier = [Convert]::ToHexString([Security.Cryptography.RandomNumberGenerator]::GetBytes(32))
    $hash = [Security.Cryptography.SHA256]::HashData([Text.Encoding]::ASCII.GetBytes($verifier))
    $challenge = [Convert]::ToBase64String($hash).TrimEnd('=').Replace('+', '-').Replace('/', '_')
    $state = [Guid]::NewGuid().ToString('N')
    $redirect = [Uri]::EscapeDataString($callback)
    $authorization = "$issuer/protocol/openid-connect/auth?client_id=$clientId&response_type=code&scope=openid&redirect_uri=$redirect&code_challenge=$challenge&code_challenge_method=S256&state=$state"

    $handler = [Net.Http.HttpClientHandler]::new()
    $handler.AllowAutoRedirect = $false
    $handler.UseCookies = $false
    $client = [Net.Http.HttpClient]::new($handler)
    try {
        $loginPage = $client.GetAsync($authorization).GetAwaiter().GetResult()
        $null = $loginPage.EnsureSuccessStatusCode()
        $html = $loginPage.Content.ReadAsStringAsync().GetAwaiter().GetResult()
        $form = [regex]::Match($html, '<form\b(?=[^>]*\bid="kc-form-login")[^>]*\baction="([^"]+)"')
        if (!$form.Success) { throw 'Formulaire de connexion Keycloak introuvable.' }

        $action = [Uri][Net.WebUtility]::HtmlDecode($form.Groups[1].Value)
        if ($action.GetLeftPart([UriPartial]::Authority) -ne 'http://localhost:8180') {
            throw 'Origine inattendue pour le formulaire de connexion local.'
        }
        $fields = [Collections.Generic.Dictionary[string,string]]::new()
        $fields.Add('username', $Username)
        $passwordName = switch ($Username) {
            'patient' { 'DEMO_PATIENT_PASSWORD' }
            'medecin' { 'DEMO_MEDECIN_PASSWORD' }
            'admin-demo' { 'DEMO_ADMIN_PASSWORD' }
            default { throw "Compte de démonstration inconnu : $Username" }
        }
        $fields.Add('password', (Get-LocalSecret $passwordName))
        $request = [Net.Http.HttpRequestMessage]::new([Net.Http.HttpMethod]::Post, $action)
        $request.Content = [Net.Http.FormUrlEncodedContent]::new($fields)
        # Reproduit les cookies de la session de connexion sur la même origine locale.
        $cookies = $loginPage.Headers.GetValues('Set-Cookie') | ForEach-Object { ($_ -split ';', 2)[0] }
        $null = $request.Headers.TryAddWithoutValidation('Cookie', ($cookies -join '; '))
        $response = $client.SendAsync($request).GetAwaiter().GetResult()
        $location = $response.Headers.Location
        if ($null -eq $location -or $location.GetLeftPart([UriPartial]::Path) -ne $callback) {
            $page = $response.Content.ReadAsStringAsync().GetAwaiter().GetResult()
            $message = [regex]::Match($page, '(?:kc-feedback-text|id="input-error"|class="instruction")[^>]*>\s*([^<]+)').Groups[1].Value.Trim()
            throw "Connexion de démonstration échouée pour $Username (HTTP $([int] $response.StatusCode)). $message"
        }

        $query = [System.Web.HttpUtility]::ParseQueryString($location.Query)
        if ($query['state'] -ne $state -or !$query['code']) {
            throw 'Réponse OIDC invalide.'
        }

        $token = Invoke-RestMethod "$issuer/protocol/openid-connect/token" -Method Post -Body @{
            grant_type = 'authorization_code'
            client_id = $clientId
            redirect_uri = $callback
            code = $query['code']
            code_verifier = $verifier
        }
        return $token.access_token
    } finally {
        $client.Dispose()
    }
}

function Assert-Access([string] $Path, [int] $Expected, [string] $Token) {
    $headers = @{}
    if ($Token) { $headers.Authorization = "Bearer $Token" }
    $response = Invoke-WebRequest "http://127.0.0.1:8081/api/$Path" -Headers $headers -SkipHttpErrorCheck
    if ($response.StatusCode -ne $Expected) {
        throw "$Path a répondu $($response.StatusCode), attendu $Expected."
    }
    return $response
}

if ($FonctionsSeulement) { return }

$null = Assert-Access 'health' 200
$null = Assert-Access 'me' 401
$null = Assert-Access 'me' 401 'jeton-invalide'

$accounts = @(
    @{ User = 'patient'; Role = 'PATIENT'; Medecin = 403; Admin = 403 }
    @{ User = 'medecin'; Role = 'MEDECIN'; Medecin = 200; Admin = 403 }
    @{ User = 'admin-demo'; Role = 'ADMINISTRATEUR'; Medecin = 403; Admin = 200 }
)
foreach ($account in $accounts) {
    $token = Get-DemoToken $account.User
    $response = Assert-Access 'me' 200 $token
    $profile = $response.Content | ConvertFrom-Json
    if (!$profile.id -or $profile.roles.Count -ne 1 -or $profile.roles[0] -ne $account.Role) {
        throw "Profil inattendu pour $($account.User) : $($response.Content)"
    }

    $null = Assert-Access 'medecin/access' $account.Medecin $token
    $null = Assert-Access 'admin/access' $account.Admin $token
    Write-Output "$($account.Role) : profil 200, espace médecin $($account.Medecin), espace admin $($account.Admin)"
}

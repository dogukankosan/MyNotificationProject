<#
Hosting'e yüklenecek paketi hazırlar: cikti\hosting-paketi.zip ve cikti\isler.apk

İlk çalıştırmada veritabanı bilgilerini sorar, şifreleme ve bağlantı anahtarlarını üretip "gizli" klasörüne yazar.
Sonraki çalıştırmalarda aynı anahtarları kullanır. "gizli" klasörünü ve mobile\release.jks dosyasını YEDEKLE:
şifreleme anahtarı kaybolursa sunucudaki kayıtlar bir daha okunamaz.
#>
param(
    [string]$DbServer, [string]$DbName, [string]$DbUser, [securestring]$DbPassword,
    [string]$Notes,
    [string]$SecretsDir = "$PSScriptRoot\gizli",
    [string]$OutputDir = "$PSScriptRoot\cikti"
)
$ErrorActionPreference = 'Stop'
$utf8 = New-Object Text.UTF8Encoding $false

function New-RandomBytes([int]$Count) {
    $bytes = New-Object byte[] $Count
    $rng = [Security.Cryptography.RandomNumberGenerator]::Create()
    try { $rng.GetBytes($bytes) } finally { $rng.Dispose() }
    , $bytes
}
function ConvertTo-UrlKey([byte[]]$Bytes) { [Convert]::ToBase64String($Bytes).TrimEnd('=').Replace('+', '-').Replace('/', '_') }
function Get-Hex([byte[]]$Bytes) { [BitConverter]::ToString($Bytes).Replace('-', '') }
function Assert-Success([string]$Step) { if ($LASTEXITCODE -ne 0) { throw "$Step başarısız oldu (kod $LASTEXITCODE)." } }

# 1. Secrets: created once, reused forever
$settingsFile = Join-Path $SecretsDir 'appsettings.Production.json'
$keyFile = Join-Path $SecretsDir 'telefon-anahtari.txt'
if (-not (Test-Path $settingsFile)) {
    if (-not $DbServer) { $DbServer = Read-Host 'Hosting MSSQL sunucu adresi' }
    if (-not $DbName) { $DbName = Read-Host 'Veritabanı adı' }
    if (-not $DbUser) { $DbUser = Read-Host 'Veritabanı kullanıcısı' }
    if (-not $DbPassword) { $DbPassword = Read-Host 'Veritabanı şifresi' -AsSecureString }

    $connection = New-Object Data.SqlClient.SqlConnectionStringBuilder
    $connection['Data Source'] = $DbServer
    $connection['Initial Catalog'] = $DbName
    $connection['User ID'] = $DbUser
    $connection['Password'] = (New-Object Net.NetworkCredential '', $DbPassword).Password
    $connection['Encrypt'] = $true
    $connection['TrustServerCertificate'] = $true

    $apiKey = ConvertTo-UrlKey (New-RandomBytes 32)
    $sha = [Security.Cryptography.SHA256]::Create()
    $settings = [ordered]@{
        ConnectionStrings = @{ Default = $connection.ConnectionString }
        Encryption        = @{ Key = [Convert]::ToBase64String((New-RandomBytes 32)) }
        Security          = @{ ApiKeyHash = Get-Hex ($sha.ComputeHash([Text.Encoding]::UTF8.GetBytes($apiKey))) }
    }
    New-Item -ItemType Directory -Force $SecretsDir | Out-Null
    [IO.File]::WriteAllText($keyFile, $apiKey, $utf8)
    [IO.File]::WriteAllText($settingsFile, ($settings | ConvertTo-Json), $utf8)
}

# 2. APK, signed with a key that is created once
$mobile = Join-Path $PSScriptRoot 'mobile'
if (-not (Test-Path "$mobile\keystore.properties")) {
    if (Test-Path "$mobile\release.jks") { throw 'mobile\release.jks var ama keystore.properties yok. Yedeğinden geri koy.' }
    $storePassword = ConvertTo-UrlKey (New-RandomBytes 24)
    & keytool -genkeypair -keystore "$mobile\release.jks" -alias isler -keyalg RSA -keysize 3072 -validity 20000 `
        -storepass $storePassword -keypass $storePassword -dname 'CN=Isler'
    Assert-Success 'İmza anahtarı oluşturma'
    [IO.File]::WriteAllText("$mobile\keystore.properties", "storeFile=release.jks`npassword=$storePassword`nkeyAlias=isler`n", $utf8)
}
if (-not $env:ANDROID_HOME -and -not (Test-Path "$mobile\local.properties")) { $env:ANDROID_HOME = "$env:LOCALAPPDATA\Android\Sdk" }
Push-Location $mobile
try { & .\gradlew.bat assembleRelease -q; Assert-Success 'APK derleme' } finally { Pop-Location }

# 3. API
$site = Join-Path $OutputDir 'site'
if (Test-Path $site) { Remove-Item $site -Recurse -Force }
Push-Location "$PSScriptRoot\server"
try { & dotnet publish src\MyNotification.Api -c Release -o $site -v q; Assert-Success 'API derleme' } finally { Pop-Location }
Remove-Item "$site\appsettings.Production.example.json"
Copy-Item $settingsFile $site

# 4. The APK the phone will be offered as an update
$apkDir = "$mobile\app\build\outputs\apk\release"
$version = (Get-Content "$apkDir\output-metadata.json" -Raw | ConvertFrom-Json).elements[0]
New-Item -ItemType Directory -Force "$site\app" | Out-Null
Copy-Item "$apkDir\app-release.apk" "$site\app\isler.apk"
Copy-Item "$apkDir\app-release.apk" "$OutputDir\isler.apk" -Force
$info = [ordered]@{
    versionCode = $version.versionCode
    versionName = $version.versionName
    sha256      = (Get-FileHash "$site\app\isler.apk" -Algorithm SHA256).Hash
    sizeBytes   = (Get-Item "$site\app\isler.apk").Length
    notes       = if ($Notes) { $Notes } else { $null }
}
[IO.File]::WriteAllText("$site\app\version.json", ($info | ConvertTo-Json), $utf8)

$zip = Join-Path $OutputDir 'hosting-paketi.zip'
if (Test-Path $zip) { Remove-Item $zip }
Add-Type -AssemblyName System.IO.Compression.FileSystem
[IO.Compression.ZipFile]::CreateFromDirectory($site, $zip)
Remove-Item $site -Recurse -Force

Write-Host "Hazır (sürüm $($version.versionName)):"
Write-Host "  Hosting'e yükle : $zip"
Write-Host "  Telefona kur    : $OutputDir\isler.apk"
Write-Host "  Telefon anahtarı: $keyFile"

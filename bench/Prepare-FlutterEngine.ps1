param([string]$FlutterSdk)
$ErrorActionPreference = 'Stop'
$ProgressPreference = 'SilentlyContinue'
if (!$FlutterSdk) { $FlutterSdk = Split-Path (Split-Path (Get-Command flutter).Source) }
$engine = (Get-Content (Join-Path $FlutterSdk 'bin/cache/engine.stamp') -Raw).Trim()
if ($engine -notmatch '^[0-9a-f]{40}$') { throw 'Expected a pinned Flutter engine revision. Run flutter precache --android.' }
$version = "1.0.0-$engine"
$module = "io/flutter/arm64_v8a_debug/$version"
$cache = Join-Path (Split-Path $PSScriptRoot) '.work/flutter-maven'
$directory = Join-Path $cache $module
$null = New-Item -ItemType Directory -Force $directory
foreach ($extension in 'pom','jar') {
    $name = "arm64_v8a_debug-$version.$extension"
    $url = "https://storage.googleapis.com/download.flutter.io/$module/$name"
    $file = Join-Path $directory $name
    $response = Invoke-WebRequest -Uri $url -Method Head -TimeoutSec 30
    $length = [long](@($response.Headers['Content-Length'])[0])
    $rawHash = @($response.Headers['x-goog-hash']) -join ','
    if ($rawHash -notmatch 'md5=([^,\s]+)') { throw "Flutter origin did not supply an MD5 for $name" }
    $md5 = [Convert]::ToHexString([Convert]::FromBase64String($Matches[1]))
    if ((Test-Path $file) -and (Get-Item $file).Length -eq $length -and (Get-FileHash $file -Algorithm MD5).Hash -eq $md5) {
        continue
    }
    $partial = "$file.partial"
    if ((Test-Path $file) -and (Get-Item $file).Length -lt $length -and !(Test-Path $partial)) {
        Move-Item $file $partial
    }
    for ($attempt = 1; $attempt -le 3; $attempt++) {
        try {
            Invoke-WebRequest -Uri $url -OutFile $partial -Resume -TimeoutSec 180
            break
        } catch {
            if ($attempt -eq 3) { throw }
            Write-Warning "Retrying the official Flutter artifact after an interrupted transfer."
        }
    }
    if ((Get-Item $partial).Length -ne $length -or (Get-FileHash $partial -Algorithm MD5).Hash -ne $md5) {
        throw "Flutter artifact verification failed: $partial"
    }
    Move-Item -Force $partial $file
}
Get-Item $cache | Select-Object -ExpandProperty FullName

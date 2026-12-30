$ErrorActionPreference = 'Stop'
$root = Split-Path $PSScriptRoot
$work = Join-Path $root '.work/android-cascade'
$null = New-Item -ItemType Directory -Force $work
function Get-VerifiedArtifact([string]$Name, [string]$Uri, [string]$Sha) {
    $destination = Join-Path $work $Name
    if ((Test-Path -LiteralPath $destination) -and (Get-FileHash -LiteralPath $destination).Hash -eq $Sha) {
        return $destination
    }
    $partial = "$destination.download"
    curl.exe --fail --silent --show-error --location --retry 2 --max-time 360 $Uri -o $partial
    if ($LASTEXITCODE -or (Get-FileHash -LiteralPath $partial).Hash -ne $Sha) {
        throw "Dependency download or checksum failed for $Name"
    }
    Move-Item -LiteralPath $partial -Destination $destination -Force
    return $destination
}
$null = Get-VerifiedArtifact 'sherpa.aar' `
    'https://github.com/k2-fsa/sherpa-onnx/releases/download/v2.0.3/sherpa-onnx-static-link-onnxruntime-2.0.3.aar' `
    '7744a3a8f08f017d59c2d8ed8d9b700345561f5abe9f4e06dc6eaef3a0b977b4'
$null = Get-VerifiedArtifact 'ort.aar' `
    'https://repo.maven.apache.org/maven2/com/microsoft/onnxruntime/onnxruntime-android/1.32.0/onnxruntime-android-1.32.0.aar' `
    '8e8dbb412ed4939675a157702f0c1e3621b436a645af7f7244536ac20bfad628'
$source = Get-VerifiedArtifact 'sentencepiece.tar.gz' `
    'https://codeload.github.com/google/sentencepiece/tar.gz/31646a467d2051eb904e0b45de3a73e91fe1c1e3' `
    'b4eb17e6bea5c9380ddd79d04d01d6aa5e280be8f3e3cef1f745a80e6d9451ce'
$directory = Join-Path $root '.work/sentencepiece'
$null = New-Item -ItemType Directory -Force $directory
tar -xzf $source -C $directory --strip-components=1
if ($LASTEXITCODE) { throw 'Could not extract the verified SentencePiece source.' }
Write-Output 'Verified Sherpa-ONNX, ONNX Runtime and SentencePiece.'

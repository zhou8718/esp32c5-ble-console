param(
    [string]$Sdk = "C:\Users\87180\AppData\Local\Android\Sdk",
    [string]$BuildTools = "36.1.0",
    [string]$Platform = "android-36",
    [int]$MinSdk = 26,
    [int]$TargetSdk = 36
)

$ErrorActionPreference = "Stop"
$bt  = Join-Path $Sdk "build-tools\$BuildTools"
$jar = Join-Path $Sdk "platforms\$Platform\android.jar"
$proj = Split-Path -Parent $MyInvocation.MyCommand.Path
$out = Join-Path $proj "build"
$apk = Join-Path $proj "c5-console.apk"

if (-not (Test-Path $jar)) { throw "android.jar not found: $jar" }

Remove-Item -Recurse -Force $out -ErrorAction SilentlyContinue
Remove-Item -Force $apk, "$apk.idsig" -ErrorAction SilentlyContinue
New-Item -ItemType Directory -Force -Path "$out\classes", "$out\dex" | Out-Null

Write-Host "[1/6] javac (min=$MinSdk target=$TargetSdk)"
$srcs = Get-ChildItem "$proj\src" -Recurse -Filter *.java | ForEach-Object { $_.FullName }
$srcs | Set-Content "$out\sources.txt" -Encoding ASCII
& javac -encoding UTF-8 -nowarn -source 11 -target 11 -classpath $jar -d "$out\classes" "@$out\sources.txt"
if ($LASTEXITCODE -ne 0) { throw "javac failed" }

Write-Host "[2/6] d8"
$classes = Get-ChildItem "$out\classes" -Recurse -Filter *.class | ForEach-Object { $_.FullName }
& "$bt\d8.bat" --min-api $MinSdk --lib $jar --output "$out\dex" $classes
if ($LASTEXITCODE -ne 0) { throw "d8 failed" }

Write-Host "[3/6] aapt2 link"
& "$bt\aapt2.exe" link -o "$out\base.apk" --manifest "$proj\AndroidManifest.xml" `
    -I $jar --min-sdk-version $MinSdk --target-sdk-version $TargetSdk --version-code 2 --version-name "2.0"
if ($LASTEXITCODE -ne 0) { throw "aapt2 link failed" }

Write-Host "[4/6] add classes.dex"
Add-Type -AssemblyName System.IO.Compression.FileSystem
$zip = [System.IO.Compression.ZipFile]::Open("$out\base.apk", "Update")
[System.IO.Compression.ZipFileExtensions]::CreateEntryFromFile(
    $zip, "$out\dex\classes.dex", "classes.dex",
    [System.IO.Compression.CompressionLevel]::Optimal) | Out-Null
$zip.Dispose()

Write-Host "[5/6] zipalign"
& "$bt\zipalign.exe" -f 4 "$out\base.apk" "$out\aligned.apk"
if ($LASTEXITCODE -ne 0) { throw "zipalign failed" }

Write-Host "[6/6] sign (v1+v2+v3)"
$ks = Join-Path $proj "debug.keystore"
if (-not (Test-Path $ks)) {
    & "C:\Program Files\Java\jdk-17\bin\keytool.exe" -genkeypair -keystore $ks `
        -storepass android -keypass android -alias androiddebugkey `
        -dname "CN=Android Debug,O=Android,C=US" -keyalg RSA -keysize 2048 -validity 10000
}
& "$bt\apksigner.bat" sign --ks $ks --ks-pass pass:android --key-pass pass:android `
    --v1-signing-enabled true --v2-signing-enabled true --v3-signing-enabled true `
    --out $apk "$out\aligned.apk"
if ($LASTEXITCODE -ne 0) { throw "apksigner failed" }

Write-Host ""
& "$bt\apksigner.bat" verify --print-certs -v $apk | Select-Object -First 8
Write-Host ""
Write-Host "OK -> $apk ($((Get-Item $apk).Length) bytes)"

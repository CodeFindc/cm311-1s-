$ErrorActionPreference = 'Stop'

$Root = Split-Path -Parent $MyInvocation.MyCommand.Path
$Sdk = if ($env:ANDROID_SDK_ROOT) { $env:ANDROID_SDK_ROOT } elseif ($env:ANDROID_HOME) { $env:ANDROID_HOME } else { Join-Path $env:LOCALAPPDATA 'Android\Sdk' }
$PlatformJar = Join-Path $Sdk 'platforms\android-34\android.jar'
$BuildTools = Join-Path $Sdk 'build-tools\36.0.0'

$Aapt2 = Join-Path $BuildTools 'aapt2.exe'
$D8 = Join-Path $BuildTools 'd8.bat'
$ZipAlign = Join-Path $BuildTools 'zipalign.exe'
$ApkSigner = Join-Path $BuildTools 'apksigner.bat'

foreach ($tool in @($PlatformJar, $Aapt2, $D8, $ZipAlign, $ApkSigner)) {
    if (-not (Test-Path $tool)) {
        throw "Required Android SDK tool not found: $tool"
    }
}

$BuildDir = Join-Path $Root 'build'
$DistDir = Join-Path $Root 'dist'
$ResFlat = Join-Path $BuildDir 'res_flat'
$GenDir = Join-Path $BuildDir 'gen'
$ClassesDir = Join-Path $BuildDir 'classes'
$DexDir = Join-Path $BuildDir 'dex'
$Keystore = Join-Path $Root 'cm311_tv_manager.jks'

if (Test-Path $BuildDir) { Remove-Item -Recurse -Force $BuildDir }
New-Item -ItemType Directory -Force -Path $ResFlat, $GenDir, $ClassesDir, $DexDir, $DistDir | Out-Null

Write-Host '[1/6] Compiling resources with aapt2...'
& $Aapt2 compile --dir (Join-Path $Root 'app\src\main\res') -o (Join-Path $ResFlat 'res.zip')
if ($LASTEXITCODE -ne 0) { throw "aapt2 compile failed with exit code $LASTEXITCODE" }

Write-Host '[2/6] Linking resources and generating R.java...'
$BaseApk = Join-Path $BuildDir 'base.apk'
& $Aapt2 link `
    -o $BaseApk `
    -I $PlatformJar `
    --manifest (Join-Path $Root 'app\src\main\AndroidManifest.xml') `
    --java $GenDir `
    --min-sdk-version 21 `
    --target-sdk-version 28 `
    -R (Join-Path $ResFlat 'res.zip') `
    --auto-add-overlay
if ($LASTEXITCODE -ne 0) { throw "aapt2 link failed with exit code $LASTEXITCODE" }

Write-Host '[3/6] Compiling Java sources...'
$JavaFiles = @(Get-ChildItem -Recurse -Filter '*.java' (Join-Path $Root 'app\src\main\java'), $GenDir | ForEach-Object { $_.FullName })
& javac -encoding UTF-8 --release 8 -cp $PlatformJar -d $ClassesDir $JavaFiles
if ($LASTEXITCODE -ne 0) { throw "javac failed with exit code $LASTEXITCODE" }

Write-Host '[3.5/6] Running unit tests...'
$TestClassesDir = Join-Path $BuildDir 'test_classes'
New-Item -ItemType Directory -Force -Path $TestClassesDir | Out-Null
$TestFiles = @(Get-ChildItem -Recurse -Filter '*.java' (Join-Path $Root 'tests') | ForEach-Object { $_.FullName })
& javac -encoding UTF-8 --release 8 -cp "$ClassesDir;$PlatformJar" -d $TestClassesDir $TestFiles
if ($LASTEXITCODE -ne 0) { throw "UnitTests javac failed with exit code $LASTEXITCODE" }
& java -cp "$TestClassesDir;$ClassesDir;$PlatformJar" UnitTests
if ($LASTEXITCODE -ne 0) { throw "UnitTests failed with exit code $LASTEXITCODE" }

Write-Host '[4/6] Converting classes to DEX with d8...'
$ClassesJar = Join-Path $BuildDir 'classes.jar'
& jar cf $ClassesJar -C $ClassesDir .
if ($LASTEXITCODE -ne 0) { throw "jar cf failed with exit code $LASTEXITCODE" }
& $D8 --min-api 21 --lib $PlatformJar --output $DexDir $ClassesJar
if ($LASTEXITCODE -ne 0) { throw "d8 failed with exit code $LASTEXITCODE" }

Write-Host '[5/6] Packaging and aligning APK...'
$UnsignedApk = Join-Path $BuildDir 'unsigned.apk'
$AlignedApk = Join-Path $BuildDir 'aligned.apk'
$FinalApk = Join-Path $DistDir 'CM311TvManager.apk'

Copy-Item $BaseApk $UnsignedApk -Force
Add-Type -AssemblyName System.IO.Compression
Add-Type -AssemblyName System.IO.Compression.FileSystem
$Zip = [System.IO.Compression.ZipFile]::Open($UnsignedApk, [System.IO.Compression.ZipArchiveMode]::Update)
try {
    foreach ($dex in (Get-ChildItem -Filter '*.dex' $DexDir)) {
        $existing = $Zip.GetEntry($dex.Name)
        if ($existing) { $existing.Delete() }
        [System.IO.Compression.ZipFileExtensions]::CreateEntryFromFile($Zip, $dex.FullName, $dex.Name, [System.IO.Compression.CompressionLevel]::Optimal) | Out-Null
    }
} finally {
    $Zip.Dispose()
}

& $ZipAlign -f -p 4 $UnsignedApk $AlignedApk
if ($LASTEXITCODE -ne 0) { throw "zipalign failed with exit code $LASTEXITCODE" }

Write-Host '[6/6] Signing APK...'
if (-not (Test-Path $Keystore)) {
    & keytool -genkeypair -v -keystore $Keystore -storepass cm311pass -keypass cm311pass `
        -alias cm311key -keyalg RSA -keysize 2048 -validity 10000 `
        -dname "CN=CM311TVManager, OU=Local, O=CM311, L=Local, S=Local, C=CN" | Out-Null
    if ($LASTEXITCODE -ne 0) { throw "keytool failed with exit code $LASTEXITCODE" }
}

& $ApkSigner sign --ks $Keystore --ks-pass pass:cm311pass --key-pass pass:cm311pass --out $FinalApk $AlignedApk
if ($LASTEXITCODE -ne 0) { throw "apksigner failed with exit code $LASTEXITCODE" }

& $ApkSigner verify $FinalApk
if ($LASTEXITCODE -ne 0) { throw "apksigner verify failed with exit code $LASTEXITCODE" }

$SizeKB = [math]::Round((Get-Item $FinalApk).Length / 1KB, 1)
Write-Host "BUILD SUCCESS: $FinalApk ($SizeKB KB)"

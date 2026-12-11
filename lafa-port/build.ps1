$ErrorActionPreference = 'Stop'
$project = $PSScriptRoot
$sdkProperties = Join-Path $project 'local.properties'
if (-not (Test-Path -LiteralPath $sdkProperties)) {
    if (-not $env:ANDROID_HOME) { throw 'Set ANDROID_HOME or create local.properties with sdk.dir.' }
    [IO.File]::WriteAllText($sdkProperties, 'sdk.dir=' + $env:ANDROID_HOME.Replace('\', '/'))
}
$drive = (70..90 | ForEach-Object { [char]$_ } | Where-Object { -not (Test-Path "$($_):\") } | Select-Object -Last 1)
if (-not $drive) { throw 'No free drive letter for the Android build.' }
subst "$($drive):" $project
if ($LASTEXITCODE -ne 0) { throw 'Unable to map the build directory.' }
try {
    Push-Location "$($drive):\"
    try {
        & .\gradlew.bat :app:assembleRelease --console=plain
        if ($LASTEXITCODE -ne 0) { throw 'Gradle build failed.' }
    } finally { Pop-Location }
} finally { subst "$($drive):" /D }
$keyFile = if ($env:OMNICAM_KEYSTORE) { $env:OMNICAM_KEYSTORE } else { 'port.keystore' }
if (-not [IO.Path]::IsPathRooted($keyFile)) { $keyFile = Join-Path $project $keyFile }
$signed = Test-Path -LiteralPath $keyFile -PathType Leaf
$apkFile = if ($signed) { 'app-release.apk' } else { 'app-release-unsigned.apk' }
$built = Join-Path $project "app/build/outputs/apk/release/$apkFile"
if (-not (Test-Path -LiteralPath $built)) { throw "Missing output: $built" }
if ($signed) {
    Write-Output "Signed APK: $built"
} else {
    Write-Output "Unsigned APK: $built. Configure OMNICAM_KEYSTORE to build an installable APK."
}

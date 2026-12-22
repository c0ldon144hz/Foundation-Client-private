[CmdletBinding()]
param([string]$JdkPath=$env:JAVA_HOME, [string]$GradlePath, [switch]$Offline, [switch]$WithSmokeTest)
$ErrorActionPreference='Stop'
$root=Split-Path $PSScriptRoot -Parent
if (!$GradlePath) {
    $cached=Get-ChildItem "$env:USERPROFILE\.gradle\wrapper\dists\gradle-9.2.1-bin" -Filter gradle.bat -Recurse -ErrorAction Ignore | Select-Object -First 1
    if ($cached) {$GradlePath=$cached.FullName} else {$GradlePath=(Get-Command gradle.bat).Source}
}
$previous=$env:JAVA_HOME
try {
    $env:JAVA_HOME=$JdkPath
    $tasks=@('remapJar','gameChecks')
    if ($Offline) {$tasks+='--offline'}
    if ($WithSmokeTest) {$tasks+='remapSmoke'}
    & $GradlePath -p "$root\game-adapter\field-060" --console=plain @tasks
    if ($LASTEXITCODE -ne 0) {throw 'Fabric build failed'}
    New-Item -ItemType Directory -Force "$root\dist" | Out-Null
    Copy-Item -LiteralPath "$root\game-adapter\field-060\build\libs\foundation-game-0.18.1.jar" -Destination "$root\dist\foundation-game-0.18.1.jar"
    if ($WithSmokeTest) { & "$root\scripts\test-070.ps1" -JdkPath $JdkPath }
} finally { $env:JAVA_HOME=$previous }

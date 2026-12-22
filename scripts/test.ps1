[CmdletBinding()]
param([string]$JdkPath = $env:JAVA_HOME, [switch]$JavaOnly)
$ErrorActionPreference = 'Stop'
$root = Split-Path $PSScriptRoot -Parent
if (!$JdkPath) { throw 'Set JAVA_HOME or pass -JdkPath to JDK 21.' }
Push-Location $root
try {
    if (!(Test-Path dist/foundation-agent.jar)) { throw 'Run scripts/build.ps1 first.' }
    New-Item -ItemType Directory -Force build/test-classes | Out-Null
    $sources = Get-ChildItem tests/java -Filter '*.java' -Recurse | ForEach-Object FullName
    & (Join-Path $JdkPath 'bin\javac.exe') --release 21 -Xlint:all -Werror -cp dist/foundation-agent.jar -d build/test-classes @sources
    if ($LASTEXITCODE -ne 0) { throw 'Test compilation failed.' }
    $options = @($root)
    if ($JavaOnly) { $options += '--java-only' }
    & (Join-Path $JdkPath 'bin\java.exe') -cp 'dist/foundation-agent.jar;build/test-classes' dev.foundation.tests.IntegrationTests @options
    if ($LASTEXITCODE -ne 0) { throw 'Integration tests failed.' }
    & (Join-Path $JdkPath 'bin\java.exe') -cp 'dist/foundation-agent.jar;build/test-classes' dev.foundation.tests.AttachmentTests @options
    if ($LASTEXITCODE -ne 0) { throw 'Attachment integration tests failed.' }
    & (Join-Path $JdkPath 'bin\java.exe') -cp 'dist/foundation-agent.jar;build/test-classes' dev.foundation.tests.ModuleTests @options
    if ($LASTEXITCODE -ne 0) { throw 'Module protocol tests failed.' }
} finally { Pop-Location }

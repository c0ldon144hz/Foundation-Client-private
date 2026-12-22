[CmdletBinding()]
param(
    [string]$JdkPath = $env:JAVA_HOME,
    [string]$ZigPath,
    [string]$Dist = 'dist',
    [switch]$AgentOnly,
    [switch]$FrontendOnly
)
$ErrorActionPreference = 'Stop'
if ($AgentOnly -and $FrontendOnly) { throw 'Choose at most one component switch.' }
$root = Split-Path $PSScriptRoot -Parent
Push-Location $root
try {
    New-Item -ItemType Directory -Force build, $Dist, .tools | Out-Null
    if (!$FrontendOnly) {
        if (!$JdkPath) {
            $compiler = Get-Command javac.exe -ErrorAction SilentlyContinue
            if ($compiler) { $JdkPath = Split-Path (Split-Path $compiler.Source -Parent) -Parent }
        }
        if (!$JdkPath -or !(Test-Path (Join-Path $JdkPath 'bin\jar.exe'))) {
            throw 'Set JAVA_HOME or pass -JdkPath pointing to a JDK 21 installation.'
        }
        $loader = Join-Path $root '.tools\fabric-loader-0.18.4.jar'
        if (!(Test-Path -LiteralPath $loader)) {
            Invoke-WebRequest 'https://maven.fabricmc.net/net/fabricmc/fabric-loader/0.18.4/fabric-loader-0.18.4.jar' -OutFile $loader -TimeoutSec 60
        }
        $expected = 'ea300b841949a290641db8c137e3da205462a089a7472d8f1657179fd23bcf4a'
        if ((Get-FileHash -LiteralPath $loader -Algorithm SHA256).Hash.ToLowerInvariant() -ne $expected) {
            throw 'Fabric Loader checksum mismatch. Remove the cached JAR and retry from the official Maven repository.'
        }
        # Clear only this script's generated classes; prevent stale classes entering the JAR.
        $classes = [IO.Path]::GetFullPath((Join-Path $root 'build\classes'))
        if (!$classes.StartsWith($root + [IO.Path]::DirectorySeparatorChar, [StringComparison]::OrdinalIgnoreCase)) { throw 'Invalid build path.' }
        if (Test-Path -LiteralPath $classes) { Remove-Item -LiteralPath $classes -Recurse -Force }
        New-Item -ItemType Directory -Path $classes | Out-Null
        $sources = foreach ($folder in 'agent/java','game-adapter/java','protocol/java','modules/java','settings/java') {
            Get-ChildItem -LiteralPath (Join-Path $root $folder) -Recurse -Filter '*.java' | ForEach-Object FullName
        }
        & (Join-Path $JdkPath 'bin\javac.exe') --release 21 -Xlint:all -Werror -encoding UTF-8 -cp $loader -d $classes @sources
        if ($LASTEXITCODE -ne 0) { throw 'Java compilation failed.' }
        & (Join-Path $JdkPath 'bin\jar.exe') --create --file "$Dist/foundation-agent.jar" --manifest agent/resources/MANIFEST.MF -C $classes . -C agent/resources fabric.mod.json
        if ($LASTEXITCODE -ne 0) { throw 'Agent JAR packaging failed.' }
        Write-Host 'Built foundation-agent.jar (Java 21).'
        $helperClasses = [IO.Path]::GetFullPath((Join-Path $root 'build\helper-classes'))
        if (!$helperClasses.StartsWith($root + [IO.Path]::DirectorySeparatorChar, [StringComparison]::OrdinalIgnoreCase)) { throw 'Invalid helper build path.' }
        if (Test-Path -LiteralPath $helperClasses) { Remove-Item -LiteralPath $helperClasses -Recurse -Force }
        New-Item -ItemType Directory -Force -Path $helperClasses | Out-Null
        $helperSources = @(Get-ChildItem attachment/java -Recurse -Filter '*.java' | ForEach-Object FullName)
        & (Join-Path $JdkPath 'bin\javac.exe') --release 21 --add-modules jdk.attach -Xlint:all -Werror -encoding UTF-8 -cp "$Dist/foundation-agent.jar" -d $helperClasses @helperSources
        if ($LASTEXITCODE -ne 0) { throw 'Attach helper compilation failed.' }
        & (Join-Path $JdkPath 'bin\jar.exe') --create --file "$Dist/foundation-attach-helper.jar" --manifest attachment/resources/MANIFEST.MF -C $helperClasses .
        if ($LASTEXITCODE -ne 0) { throw 'Attach helper packaging failed.' }
        Write-Host 'Built foundation-attach-helper.jar (JDK Attach API).'
    }
    if (!$AgentOnly) {
        $nativeSources = @('frontend/main.cpp','frontend/imgui_app.cpp',
            'third_party/imgui/imgui.cpp','third_party/imgui/imgui_draw.cpp','third_party/imgui/imgui_tables.cpp','third_party/imgui/imgui_widgets.cpp',
            'third_party/imgui/backends/imgui_impl_win32.cpp','third_party/imgui/backends/imgui_impl_dx11.cpp')
        if (!$ZigPath) {
            $zig = Get-Command zig.exe -ErrorAction SilentlyContinue
            if ($zig) { $ZigPath = $zig.Source }
            else {
                $local = Get-ChildItem -LiteralPath (Join-Path $root '.tools') -Filter zig.exe -Recurse | Select-Object -First 1
                if ($local) { $ZigPath = $local.FullName }
            }
        }
        if ($ZigPath) {
            $env:ZIG_GLOBAL_CACHE_DIR = Join-Path $root 'build\zig-cache'
            $env:ZIG_LOCAL_CACHE_DIR = Join-Path $root 'build\zig-local-cache'
            & $ZigPath c++ -target x86_64-windows-gnu -std=c++17 -O2 -Wall -Wextra -Wpedantic -Werror -DUNICODE -D_UNICODE -DWIN32_LEAN_AND_MEAN -DNOMINMAX -Iprotocol/native -Isettings/native -Iattachment/native -Ithird_party/imgui -Ithird_party/imgui/backends @nativeSources -o "$Dist/injectable-client.exe" -lws2_32 -lbcrypt -lshell32 -lgdi32 -luser32 -lcomdlg32 -lole32 -luuid -lwindowscodecs -ld3d11 -ldxgi -ld3dcompiler_47 -ldwmapi -limm32 -municode '-Wl,--subsystem,windows'
            if ($LASTEXITCODE -ne 0) { throw "Native compilation failed (exit code $LASTEXITCODE)." }
        } elseif (Get-Command cl.exe -ErrorAction SilentlyContinue) {
            if ($env:VSCMD_ARG_TGT_ARCH -ne 'x64') { throw 'Use the x64 Native Tools Command Prompt for Visual Studio.' }
            & cl.exe /nologo /std:c++17 /EHsc /W4 /WX /O2 /MT /DUNICODE /D_UNICODE /DWIN32_LEAN_AND_MEAN /DNOMINMAX /Iprotocol/native /Isettings/native /Iattachment/native /Ithird_party/imgui /Ithird_party/imgui/backends @nativeSources /Fo:build/ "/Fe:$Dist/injectable-client.exe" /link /SUBSYSTEM:WINDOWS /MACHINE:X64 ws2_32.lib bcrypt.lib shell32.lib gdi32.lib user32.lib comdlg32.lib ole32.lib uuid.lib windowscodecs.lib d3d11.lib dxgi.lib d3dcompiler.lib dwmapi.lib imm32.lib
            if ($LASTEXITCODE -ne 0) { throw "Native compilation failed (exit code $LASTEXITCODE)." }
        } else {
            throw 'No C++ compiler found. Use an x64 Visual Studio developer shell, or pass -ZigPath C:\path\to\zig.exe (tested with Zig 0.14.1). The Java component can be built with -AgentOnly.'
        }
        Write-Host 'Built injectable-client.exe (C++17, Windows x64).'
        if ($ZigPath) {
            & $ZigPath c++ -target x86_64-windows-gnu -std=c++17 -O2 -Wall -Wextra -Wpedantic -Werror -DUNICODE -D_UNICODE -DWIN32_LEAN_AND_MEAN -DNOMINMAX -Ifrontend -Iprotocol/native -Isettings/native -Iattachment/native tests/native/state_tests.cpp -o build/native-state-tests.exe -lws2_32 -lbcrypt -lshell32 -luser32
        } else {
            & cl.exe /nologo /std:c++17 /EHsc /W4 /WX /O2 /MT /DUNICODE /D_UNICODE /DWIN32_LEAN_AND_MEAN /DNOMINMAX /Ifrontend /Iprotocol/native /Isettings/native /Iattachment/native tests/native/state_tests.cpp /Fo:build/state-tests.obj /Fe:build/native-state-tests.exe /link /MACHINE:X64 ws2_32.lib bcrypt.lib shell32.lib user32.lib
        }
        if ($LASTEXITCODE -ne 0) { throw 'Native state test compilation failed.' }
    }
} finally { Pop-Location }

# Opens a throwaway game without Foundation, loads the built mod into it the way the desktop app does, and checks that
# every hook found its place and the game keeps running. World: the folder of a saved world to open, for a deeper check.
[CmdletBinding()]
param([string]$JdkPath=$env:JAVA_HOME,[Parameter(Mandatory)][string]$Release,[string]$World="")
$ErrorActionPreference='Stop'
$root=Split-Path $PSScriptRoot -Parent
$game=Join-Path $env:APPDATA '.minecraft'
$version='fabric-loader-0.19.3-1.21.11'
$loader=Get-Content -LiteralPath "$game\versions\$version\$version.json" -Raw | ConvertFrom-Json
$base=Get-Content -LiteralPath "$game\versions\1.21.11\1.21.11.json" -Raw | ConvertFrom-Json
$cp=foreach($lib in $loader.libraries){
    $group,$name,$v=$lib.name.Split(':')
    Join-Path $game ("libraries\"+$group.Replace('.','\')+"\$name\$v\$name-$v.jar")
}
$cp+=foreach($lib in $base.libraries){
    if($lib.name -match 'natives-' -and $lib.name -notmatch 'natives-windows$'){continue}
    if($lib.name -match '^org.ow2.asm:|:linux-|:osx-'){continue}
    if($lib.downloads.artifact.path){Join-Path "$game\libraries" $lib.downloads.artifact.path}
}
$cp+="$game\versions\1.21.11\1.21.11.jar"
foreach($f in $cp){ if(!(Test-Path -LiteralPath $f)){throw "Missing library $f"} }
$target=Join-Path $root ('build\live-'+[guid]::NewGuid().ToString('N').Substring(0,8))
New-Item -ItemType Directory -Path "$target\mods","$target\app","$target\saves" | Out-Null
Copy-Item -LiteralPath "$game\mods\fabric-api-0.141.3+1.21.11.jar" -Destination "$target\mods"
Copy-Item -LiteralPath "$root\dist\foundation-agent.jar","$root\dist\foundation-attach-helper.jar","$root\game-adapter\field-060\build\libs\foundation-game-$Release.jar" -Destination "$target\app"
if ($World) { Copy-Item -LiteralPath $World -Destination "$target\saves\Live" -Recurse }
& "$root\scripts\init-config.ps1" -Path "$target\test.properties" -Port 43929 | Out-Null
Set-Content -LiteralPath "$target\options.txt" -Encoding ASCII -Value @('version:4671','onboardAccessibility:false','tutorialStep:none','renderDistance:4','simulationDistance:5','guiScale:2','pauseOnLostFocus:false','maxFps:60','soundCategory_master:0.0')
$argsFile=@('-Xmx2G','-XX:+EnableDynamicAgentLoading','-cp',('"'+(($cp -join ';').Replace('\','/'))+'"'),
  'net.fabricmc.loader.impl.launch.knot.KnotClient','--version','1.21.11','--gameDir','.',
  '--assetsDir',('"'+("$game\assets").Replace('\','/')+'"'),'--assetIndex',$base.assetIndex.id,
  '--username','FieldCheck','--accessToken','0','--userType','legacy','--width','960','--height','600')
if ($World) { $argsFile+=@('--quickPlaySingleplayer','Live') }
[IO.File]::WriteAllLines("$target\launch.txt",[string[]]$argsFile,[Text.UTF8Encoding]::new($false))
Write-Host "Testing in $target"
$log="$target\game-output.log"
$p=Start-Process -FilePath (Join-Path $JdkPath 'bin\java.exe') -ArgumentList '@launch.txt' -WorkingDirectory $target -RedirectStandardOutput $log -RedirectStandardError "$target\game-errors.log" -WindowStyle Hidden -PassThru
try {
    $up=if ($World) {'joined the game'} else {'Sound engine started'}
    $until=(Get-Date).AddSeconds(90)
    while (!(Select-String -Quiet -Path $log -Pattern $up -ErrorAction SilentlyContinue)) {
        if ($p.HasExited -or (Get-Date) -gt $until) {throw 'The game did not start'}
        Start-Sleep -Milliseconds 500
    }
    Start-Sleep -Seconds 3
    $started=[DateTimeOffset]::new($p.StartTime.ToUniversalTime()).ToUnixTimeMilliseconds()
    & (Join-Path $JdkPath 'bin\java.exe') -cp "$target\app\foundation-attach-helper.jar" dev.foundation.attachment.AttachHelper live $p.Id $started "$target\test.properties" "$target\app" "$target\app\foundation-game-$Release.jar"
    $helper=$LASTEXITCODE
    # Long enough for the resource reload and a good many frames through every hook.
    Start-Sleep -Seconds 10
    $p.Refresh()
    $trouble=Select-String -Path $log,"$target\game-errors.log" -Pattern 'VerifyError|LinkageError|Exception|crash|could not|Could not' | ForEach-Object Line
    $trouble | Select-Object -First 15
    if ($p.HasExited) {throw 'The game closed after loading'}
    if ($helper -ne 0 -or !(Select-String -Quiet -Path $log -Pattern 'Loaded into the running game')) {throw 'Foundation did not load into the running game'}
    "LIVE PASS loaded into a running game, still running$(if ($World) {' in a world'})"
} finally { if (!$p.HasExited) { Stop-Process -Id $p.Id -Force -Confirm:$false } }

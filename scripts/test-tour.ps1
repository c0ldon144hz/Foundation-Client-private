[CmdletBinding()]
param([string]$JdkPath=$env:JAVA_HOME,[string]$Release="0.15.0",[switch]$BuildsOnly,[switch]$Paths,[switch]$Gallery,[switch]$Visuals,[string]$Only="",[string]$Deep="",[string]$Extra="")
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
$target=Join-Path $root ('build\tour-'+[guid]::NewGuid().ToString('N').Substring(0,8))
New-Item -ItemType Directory -Path "$target\mods" | Out-Null
Copy-Item -LiteralPath "$game\mods\fabric-api-0.141.3+1.21.11.jar" -Destination "$target\mods"
# Other mods to test alongside: every jar in this folder.
if ($Extra) { Copy-Item -Path "$Extra\*.jar" -Destination "$target\mods" }
foreach($jar in "foundation-game-$Release.jar","foundation-game-$Release-smoke.jar"){
    Copy-Item -LiteralPath "$root\game-adapter\field-060\build\libs\$jar" -Destination "$target\mods"
}
Set-Content -LiteralPath "$target\fixture.marker" -Value ' disposable test'
Set-Content -LiteralPath "$target\options.txt" -Encoding ASCII -Value @('version:4671','onboardAccessibility:false','tutorialStep:none','renderDistance:4','simulationDistance:5','guiScale:2','pauseOnLostFocus:false','maxFps:60','inactivityFpsLimit:"minimized"','key_key.forward:key.keyboard.unknown','key_key.back:key.keyboard.unknown','key_key.left:key.keyboard.unknown','key_key.right:key.keyboard.unknown','soundCategory_master:0.0')
Write-Host "Testing in $target"
Push-Location $target
try {
    $argsFile=@('-Xmx2G','-Dfoundation.tour=true',"-Dfoundation.tour.builds=$($BuildsOnly.IsPresent)","-Dfoundation.tour.paths=$($Paths.IsPresent)","-Dfoundation.tour.gallery=$($Gallery.IsPresent)","-Dfoundation.tour.visuals=$($Visuals.IsPresent)","-Dfoundation.tour.only=$Only","-Dfoundation.tour.deep=$Deep",'-cp',('"'+(($cp -join ';').Replace('\','/'))+'"'),
      'net.fabricmc.loader.impl.launch.knot.KnotClient','--version','1.21.11','--gameDir','.',
      '--assetsDir',('"'+("$game\assets").Replace('\','/')+'"'),'--assetIndex',$base.assetIndex.id,
      '--username','FieldCheck','--accessToken','0','--userType','legacy','--width','960','--height','600')
    [IO.File]::WriteAllLines("$target\launch.txt",[string[]]$argsFile,[Text.UTF8Encoding]::new($false))
    & (Join-Path $JdkPath 'bin\java.exe') '@launch.txt' *> game-output.log
    $code=$LASTEXITCODE
    Select-String -Path game-output.log -Pattern 'TOUR |Caused by:|Mixin.*failed' | Select-Object -Last 120 | ForEach-Object Line
    if ($code -ne 0 -or !(Select-String -Quiet -Path game-output.log -Pattern 'TOUR DONE fails=0')) {throw 'Tour did not pass'}
} finally { Pop-Location }


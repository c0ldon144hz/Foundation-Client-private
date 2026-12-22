[CmdletBinding()]
param([string]$JdkPath=$env:JAVA_HOME)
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

$cp=$cp | ForEach-Object {if($_ -match 'fabric-loader-0.19.3.jar'){"$env:APPDATA/ModrinthApp/meta/libraries/net/fabricmc/fabric-loader/0.20.1/fabric-loader-0.20.1.jar"}else{$_}}
foreach($f in $cp){ if(!(Test-Path -LiteralPath $f)){throw "Missing library $f"} }
$target=Join-Path $root ('build/demand-'+[guid]::NewGuid().ToString('N').Substring(0,8))
New-Item -ItemType Directory -Path "$target/mods" | Out-Null
Copy-Item "$env:APPDATA/ModrinthApp/profiles/Crystal Pvp/mods/*.jar" "$target/mods"
Copy-Item "$root/game-adapter/field-060/build/libs/foundation-game-0.18.1-smoke.jar" "$target/mods"
& "$root/scripts/init-config.ps1" -Path "$target/test.properties" -Port 43928
$jars="$root/dist/Foundation Client 1.0/foundation-game-0.18.1.jar;$root/dist/Foundation Client 1.0/foundation-agent.jar"
Set-Content -LiteralPath "$target\fixture.marker" -Value ' disposable test'
Set-Content -LiteralPath "$target\options.txt" -Encoding ASCII -Value @('version:4671','onboardAccessibility:false','tutorialStep:none','renderDistance:4','simulationDistance:5','guiScale:2','pauseOnLostFocus:false','maxFps:60','soundCategory_master:0.0')
Write-Host "Testing in $target"
$controller=Join-Path $root 'build/demand.exe'
if (!(Test-Path -LiteralPath $controller)) { throw 'Compile tests/native/demand.cpp into build/demand.exe first.' }
$testProcess=Start-Process -FilePath $controller -ArgumentList ('"'+$target+'"') -WindowStyle Hidden -PassThru
Push-Location $target
try {
    $argsFile=@('-Xmx2G','-Dfoundation.smoke=true','-Dfoundation.loadMode=startup','-Dfoundation.onDemand=true','-Dclient.config=test.properties',('"'+ "-Dfabric.addMods=$jars".Replace([char]92,[char]47)+'"'),'-cp',('"'+(($cp -join ';').Replace('\','/'))+'"'),
      'net.fabricmc.loader.impl.launch.knot.KnotClient','--version','1.21.11','--gameDir','.',
      '--assetsDir',('"'+("$game\assets").Replace('\','/')+'"'),'--assetIndex',$base.assetIndex.id,
      '--username','FieldCheck','--accessToken','0','--userType','legacy','--width','960','--height','600')
    [IO.File]::WriteAllLines("$target\launch.txt",[string[]]$argsFile,[Text.UTF8Encoding]::new($false))
    & (Join-Path $JdkPath 'bin\java.exe') '@launch.txt' *> game-output.log
    $code=$LASTEXITCODE
    if (!$testProcess.WaitForExit(5000) -or $testProcess.ExitCode -ne 0) {throw 'Desktop activation test failed'}
    Select-String -Path game-output.log -Pattern 'FIELD |[Ee]xception|Caused by:|Mixin.*failed' | Select-Object -Last 18 | ForEach-Object Line
    if ($code -ne 0 -or !(Select-String -Quiet -Path game-output.log -Pattern 'FIELD DONE')) {throw 'Live field checks did not pass'}
} finally { Pop-Location }


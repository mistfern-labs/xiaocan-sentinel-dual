$ErrorActionPreference='Stop'
Set-Location $PSScriptRoot
function RunChecked($exe) {
    $result = & $exe @args
    if ($LASTEXITCODE -ne 0) { throw "$exe failed: $result" }
    $result
}
$repo='mistfern-labs/xiaocan-sentinel-dual'
$pkg='com.xiaocan.sentinel.dual'
$adb="$env:ANDROID_HOME\platform-tools\adb.exe"
$bt="$env:ANDROID_HOME\build-tools\35.0.0"
$head=RunChecked git rev-parse HEAD
if ((RunChecked git status --porcelain --untracked-files=no) -or $head -ne (RunChecked gh api "repos/$repo/commits/main" --jq .sha)) {throw 'Use a clean current main checkout'}
$devices=@(RunChecked $adb devices | Where-Object {$_ -match '^\S+\s+device$'})
if($devices.Count -ne 1){throw 'Connect exactly one authorized phone'}
$serial=($devices[0] -split '\s+')[0]
function PullBase($dest){
    $base=@(RunChecked $adb -s $serial shell pm path $pkg | Where-Object {$_ -match '^package:.*/base\.apk$'})
    if($base.Count -ne 1){throw 'Original package missing'}
    RunChecked $adb -s $serial pull ($base[0].Substring(8).Trim()) $dest | Out-Null
}
function Cert($apk){
    $info=RunChecked "$bt\apksigner.bat" verify --print-certs $apk
    $lines=@($info | Where-Object {$_ -match '^Signer #\d+ certificate SHA-256 digest: [0-9a-f]{64}$'})
    if($lines.Count -ne 1){throw 'Expected one signer'}
    ($lines[0] -split ' ')[-1]
}
$tmp=New-Item -ItemType Directory -Path (Join-Path $env:TEMP ([guid]::NewGuid().ToString()))
PullBase "$tmp\old.apk"
$expected=Cert "$tmp\old.apk"
$roots=@("$PSScriptRoot\dualbuild","$env:USERPROFILE\Documents\Codex","D:\Codex-Archive","D:\Projects")
$key=$null
foreach($root in $roots){
    if(!(Test-Path $root)){continue}
    foreach($file in (Get-ChildItem -LiteralPath $root -Filter local.jks -Recurse -File -ErrorAction SilentlyContinue)){
        if($file.Directory.Name -ne 'dualbuild'){continue}
        & "$env:JAVA_HOME\bin\keytool.exe" -exportcert -alias dual -keystore $file.FullName -storepass android -file "$tmp\original.der" 2>$null
        if($LASTEXITCODE -eq 0 -and (Get-FileHash "$tmp\original.der").Hash -eq $expected){$key=$file;break}
    }
    if($key){break}
}
if(!$key){throw 'No dualbuild/local.jks matches the installed certificate'}
$deps="$PSScriptRoot\dualbuild\deps"
if(!(Test-Path "$deps\*.jar")){
    $deps=Join-Path $key.Directory.FullName 'deps'
    if(!(Test-Path "$deps\*.jar")){throw 'Original dualbuild/deps required'}
}
& "$PSScriptRoot\dual\build.ps1" '' $key.FullName $deps
Set-Location $PSScriptRoot
$apk="$tmp\Sentinel-Dual-1.10.33.apk"
Copy-Item .\Sentinel-Dual.apk $apk
if((Cert $apk) -ne $expected){throw 'Signer mismatch'}
$badging=RunChecked "$bt\aapt.exe" dump badging $apk
if(-not $badging[0].StartsWith("package: name='$pkg' versionCode='56' versionName='1.10.33-dual'")){throw 'Unexpected package or version'}
$result=RunChecked $adb -s $serial install -r $apk
if($result -notcontains 'Success'){throw 'Upgrade failed'}
PullBase "$tmp\installed.apk"
if((Get-FileHash "$tmp\installed.apk").Hash -ne (Get-FileHash $apk).Hash){throw 'Installed APK differs'}
RunChecked gh release create v1.10.33 $apk --repo $repo --target $head --title 'Sentinel Dual v1.10.33' --notes 'Both sources now support fixed and percentage rebate estimates. Confirm eligibility before ordering.'

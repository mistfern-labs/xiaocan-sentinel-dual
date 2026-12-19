$WmSourcePath = $args[0]
$ErrorActionPreference='Stop'
Set-Location $PSScriptRoot
$bt="$env:ANDROID_HOME\build-tools\35.0.0"
$jar="$env:ANDROID_HOME\platforms\android-34\android.jar"
$j="$env:JAVA_HOME\bin"
$o="..\dualbuild"
$keyPath=if($args[1]){$args[1]}else{"$o\local.jks"}
$depsPath=if($args[2]){$args[2]}else{"$o\deps"}
if(!(Test-Path -LiteralPath $keyPath -PathType Leaf)){throw 'Original signing key required'}
# clear stale generated/compiled output each build so removed sources never linger in the dex
Remove-Item -Path "$o\gen","$o\classes" -Recurse -Force -ErrorAction SilentlyContinue
New-Item -ItemType Directory -Force "$o\gen","$o\classes"|Out-Null
function Run-Tool($exe){ & $exe @args; if($LASTEXITCODE){throw "$exe failed"} }
if ($WmSourcePath) {
    Run-Tool python -X utf8 prepare.py $WmSourcePath
} else {
    Run-Tool python -X utf8 prepare.py
}
Run-Tool "$bt\aapt2.exe" compile --dir res -o "$o\res.zip"
Run-Tool "$bt\aapt2.exe" link -o "$o\base.apk" -I $jar --manifest AndroidManifest.xml -R "$o\res.zip" --java "$o\gen" --auto-add-overlay --min-sdk-version 26 --target-sdk-version 34
$deps=@(Get-ChildItem "$depsPath\*.jar"|ForEach-Object FullName)
$srcs=@(Get-ChildItem src,"$o\gen" -Filter *.java -Recurse|ForEach-Object FullName)
Run-Tool "$j\javac.exe" --release 17 -encoding UTF-8 -nowarn -cp "$jar;$($deps -join ';')" -d "$o\classes" @srcs
Run-Tool "$j\jar.exe" cf "$o\code.jar" -C "$o\classes" .
Run-Tool "$bt\d8.bat" --lib $jar --min-api 26 --output $o "$o\code.jar" @deps
Push-Location $o
try{Run-Tool "$bt\aapt.exe" add base.apk classes.dex}finally{Pop-Location}
Run-Tool "$bt\zipalign.exe" -f -p 4 "$o\base.apk" "$o\aligned.apk"

Run-Tool "$bt\apksigner.bat" sign --ks "$keyPath" --ks-key-alias dual --ks-pass pass:android --out ..\Sentinel-Dual.apk "$o\aligned.apk"
Run-Tool "$bt\apksigner.bat" verify --verbose ..\Sentinel-Dual.apk

$ErrorActionPreference='Stop'
if (-not ('Pl.Modes' -as [type])) { Add-Type -Namespace Pl -Name Modes -MemberDefinition '[System.Runtime.InteropServices.DllImport("kernel32.dll")] public static extern uint SetErrorMode(uint x);' }
$old=[Pl.Modes]::SetErrorMode(32771)
Push-Location $PSScriptRoot
function Invoke-CompilerStep([string]$bin,[string[]]$params) {
  & $bin @params
  if($LASTEXITCODE -ne 0){throw "$bin failed $LASTEXITCODE"}
}
try{
 $jdk=(Get-Item toolchain\jdk-17*\bin).FullName
 $bt="$PSScriptRoot\toolchain\android-15"
 $jar="$PSScriptRoot\toolchain\android-35\android.jar"
 $out="build\"+[Guid]::NewGuid().ToString("N")
 New-Item -ItemType Directory -Force -Path "$out\classes","$out\dex","release","keys" | Out-Null
 $java="$jdk\java.exe"
 $src=@(Get-ChildItem android -Recurse -Filter *.java | ForEach-Object FullName)
 $link=@('link','--min-sdk-version','28','--target-sdk-version','35','--version-code','10','--version-name','0.6.0','-I',$jar,'--manifest','android\AndroidManifest.xml','-o',"$out\base.apk",'--java',"$out\classes")
 if(Test-Path android\res){
   Invoke-CompilerStep "$bt\aapt2.exe" @('compile','--dir','android\res','-o',"$out\res.zip")
   $link+="$out\res.zip"
 }
 Invoke-CompilerStep "$bt\aapt2.exe" $link
 $src+=@(Get-ChildItem "$out\classes" -Recurse -Filter *.java | ForEach-Object FullName)
 Invoke-CompilerStep "$jdk\javac.exe" (@('-encoding','UTF-8','-source','8','-target','8','-bootclasspath',"$jar;$bt\core-lambda-stubs.jar",'-cp','toolchain\zxing.jar','-d',"$out\classes")+$src)
 Invoke-CompilerStep "$jdk\jar.exe" @('cf',"$out\app.jar",'-C',"$out\classes",'.')
 Invoke-CompilerStep $java @('-cp',"$bt\lib\d8.jar",'com.android.tools.r8.D8','--release','--min-api','28','--lib',$jar,'--output',"$out\dex","$out\app.jar",'toolchain\zxing.jar')
 Invoke-CompilerStep "$jdk\jar.exe" @('uf',"$out\base.apk",'-C',"$out\dex",'.')
 Invoke-CompilerStep "$bt\zipalign.exe" @('-p','4',"$out\base.apk","$out\ready.apk")
 $pw='keys\local.password'
 if(!(Test-Path $pw)){
  if(Test-Path 'keys\local.p12'){throw 'missing signing password'}
  $r=New-Object byte[] 32
  [System.Security.Cryptography.RandomNumberGenerator]::Create().GetBytes($r)
  [IO.File]::WriteAllText((Join-Path $PSScriptRoot $pw),[Convert]::ToBase64String($r))
 }
 if(!(Test-Path 'keys\local.p12')){
  Invoke-CompilerStep "$jdk\keytool.exe" @('-genkeypair','-alias','personal','-keystore','keys\local.p12','-keyalg','RSA','-keysize','3072','-validity','10000','-dname','CN=PocketLink local','-storepass:file',$pw)
 }
 Invoke-CompilerStep $java @('-jar',"$bt\lib\apksigner.jar",'sign','--ks','keys\local.p12','--ks-pass',"file:$pw",'--out',"$out\PocketLink.apk","$out\ready.apk")
 Invoke-CompilerStep $java @('-jar',"$bt\lib\apksigner.jar",'verify','--verbose',"$out\PocketLink.apk")
 Copy-Item "$out\PocketLink.apk" release\PocketLink.apk -Force
 Get-FileHash release\PocketLink.apk
}finally{Pop-Location;[void][Pl.Modes]::SetErrorMode($old)}



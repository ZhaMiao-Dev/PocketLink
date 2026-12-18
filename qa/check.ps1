param([ValidateSet('current','legacy-server','legacy-client')][string]$Mode='current')
$ErrorActionPreference='Stop'
Push-Location (Join-Path $PSScriptRoot '..')
try {
 $jdk=(Get-Item toolchain\jdk-17*\bin).FullName
 $d="build\integration-$Mode"
 $snapshot='build\verified-0.4.2'
 $client=if($Mode -eq 'legacy-client'){"$snapshot\android"}else{'android'}
 $server=if($Mode -eq 'legacy-server'){"$snapshot\desktop"}else{'desktop'}
 if(!(Test-Path "$client\PairingConfig.java") -or !(Test-Path "$server\Bridge.cs")){throw 'Missing sources or 0.4.2 compatibility snapshot'}
 New-Item -ItemType Directory -Force $d | Out-Null
 $cfg=Get-Content "$client\PairingConfig.java" -Raw -Encoding UTF8
 # Use a free loopback port for this test only. The desktop app can stay online.
 $probe=[System.Net.Sockets.TcpListener]::new([Net.IPAddress]::Loopback,0)
 try { $probe.Start(); $port=$probe.LocalEndpoint.Port } finally { $probe.Stop() }
 $cfg=$cfg.Replace('boolean isPrivateIpv4(String ip) {','boolean isPrivateIpv4(String ip) { if ("127.0.0.1".equals(ip)) return true;')
 $cfg=$cfg.Replace('PROTOCOL_PORT = 43786;', "PROTOCOL_PORT = $port;")
 [IO.File]::WriteAllText((Join-Path $PWD "$d\PairingConfig.java"), $cfg, [Text.UTF8Encoding]::new($false))
 & "$jdk\javac.exe" -encoding UTF-8 -d $d -cp 'toolchain\zxing.jar;toolchain\qa-json.jar;toolchain\android-35\android.jar' qa\Probe.java "$d\PairingConfig.java" "$client\TransferItem.java" "$client\PocketLinkClient.java" "$client\PreviewText.java"
 if($LASTEXITCODE){throw 'Java compile failed'}
 Copy-Item vendor\BouncyCastle.Cryptography.dll $d -Force
 & "$env:WINDIR\Microsoft.NET\Framework64\v4.0.30319\csc.exe" /nologo /langversion:5 "/out:$d\loop.exe" /r:System.Drawing.dll /r:System.Security.dll /r:vendor\BouncyCastle.Cryptography.dll qa\Loop.cs "$server\Bridge.cs" "$server\Qr.cs"
 if($LASTEXITCODE){throw 'C# compile failed'}
 Set-Location $d
 & .\loop.exe "$jdk\java.exe" $port $Mode
 if($LASTEXITCODE){throw 'Interoperability failure'}
}finally{Pop-Location}

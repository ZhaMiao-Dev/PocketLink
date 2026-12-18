# 编译随传 Windows 端：.\build.ps1 ；加 -Test 运行回环协议自测
param([switch]$Test)
$ErrorActionPreference = "Stop"
Set-Location $PSScriptRoot
$csc = "$env:WINDIR\Microsoft.NET\Framework64\v4.0.30319\csc.exe"
if (-not (Test-Path $csc)) { $csc = "$env:WINDIR\Microsoft.NET\Framework\v4.0.30319\csc.exe" }
$bc = Join-Path $PSScriptRoot "..\vendor\BouncyCastle.Cryptography.dll"
if (-not (Test-Path $bc)) { throw "缺少依赖 $bc（BouncyCastle.Cryptography 2.6.2 lib\net461）" }
$refs = "/r:$bc","/r:System.dll","/r:System.Core.dll","/r:System.Drawing.dll","/r:System.Windows.Forms.dll","/r:System.Security.dll","/r:Microsoft.VisualBasic.dll"
$fw = Split-Path -Parent $csc
$winmd = Get-ChildItem "${env:ProgramFiles(x86)}\Windows Kits\10\UnionMetadata\10.*\Windows.winmd" | Sort-Object FullName -Descending | Select-Object -First 1
if (!$winmd) { throw "PDF 预览编译需要 Windows 10/11 SDK。" }
$panelRefs = $refs + @("/r:$fw\System.Runtime.WindowsRuntime.dll", "/r:$($winmd.FullName)", "/r:$fw\System.Runtime.dll", "/r:$fw\System.Threading.Tasks.dll", "/r:$fw\System.IO.Compression.dll", "/r:System.Xml.dll")
$out = Join-Path $PSScriptRoot "..\release\windows"
New-Item -ItemType Directory -Force $out, build | Out-Null
& $csc /nologo /langversion:5 /optimize+ /target:winexe /win32icon:PocketLink-Brand.ico /out:"$out\随传.exe" $panelRefs Program.cs Panel.cs PanelLayout.cs PanelLogic.cs PanelActions.cs UiKit.cs UiControls.cs ChatView.cs ChatItem.cs PanelChat.cs Bridge.cs Qr.cs DocumentPreview.cs FileOps.cs
if ($LASTEXITCODE) { throw "编译主程序失败" }
Copy-Item $bc $out -Force
Copy-Item (Join-Path $PSScriptRoot "..\vendor\LICENSE.md") (Join-Path $out "BouncyCastle-LICENSE.md") -Force
Copy-Item $bc build -Force
& $csc /nologo /langversion:5 /target:exe /out:build\selftest.exe $refs SelfTest.cs Bridge.cs Qr.cs FileOps.cs
if ($LASTEXITCODE) { throw "编译自测失败" }
"编译完成：$out\随传.exe"
if ($Test) { & .\build\selftest.exe (Join-Path $PSScriptRoot "build"); if ($LASTEXITCODE) { throw "自测失败" } }
if ($Test) {
    & $csc /nologo /langversion:5 /target:exe /out:build\uitest.exe $panelRefs UiTest.cs Panel.cs PanelLayout.cs PanelLogic.cs PanelActions.cs UiKit.cs UiControls.cs ChatView.cs ChatItem.cs PanelChat.cs Bridge.cs Qr.cs DocumentPreview.cs FileOps.cs
    if ($LASTEXITCODE) { throw "界面测试编译失败" }
    & .\build\uitest.exe (Join-Path $PSScriptRoot "build")
    if ($LASTEXITCODE) { throw "界面自测失败" }
}


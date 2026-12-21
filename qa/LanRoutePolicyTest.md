# LanRoutePolicy 回归测试

纯 Java，无需 Android SDK，只用模拟地址（192.168.x、10.x、100.64.x、203.0.113.x），不联网。覆盖：IPv4 解析、私网与 100.64.0.0/10 判断、子网匹配、候选网络筛选（拒绝 VPN、非 WiFi、挂起、策略封锁、不合格前缀）、冷却、多网络切换优先级、路由指纹和防抖。

在仓库根目录运行（`<out>` 用仓库外的临时目录，勿把编译产物放进仓库）：

```powershell
$out = Join-Path $env:TEMP 'pl-route-test'
javac -encoding UTF-8 -d $out android\LanRoutePolicy.java qa\LanRoutePolicyTest.java
java -cp $out LanRoutePolicyTest
```

期望输出 `N checks, 0 failed`，退出码 0。JDK 17，可用 `toolchain\jdk-17*\bin`。

Plain-Java regression test, no Android SDK, simulated addresses only. Compile into a directory outside the repo, as above.

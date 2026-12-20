# Baritone Third-Party Notice and Provenance

Every Codex Minecraft Augment (CMA) target (root Forge `1.18.2` plus all 34 standalone multi-loader edition targets, 35 targets total) embeds a single pinned, pure-Java `baritone-unoptimized-<loader>` runtime as a separate nested JAR.

- **License:** GNU Lesser General Public License v3.0 or later (`LGPL-3.0-or-later`; full text in [`third_party/baritone/LICENSE`](LICENSE), packaged into every CMA JAR as `META-INF/licenses/baritone-LGPL-3.0-or-later.txt` alongside CMA's `META-INF/licenses/cma-GPL-3.0.txt` and a generated per-target `META-INF/notices/baritone.md`).
- **Single source of truth:** [`third_party/baritone/runtimes.json`](runtimes.json) (schema v1).
- **Build determinizer:** [`third_party/baritone/cma-determinize.init.gradle`](cma-determinize.init.gradle) (SHA-256 `8F23F62F3290BF5E828F77D2BFBBA82B6BE5EE3A57129C55E25800EB24DD7358`).

## Licensing and Modified Versions

CMA is a separate GPL-3.0-licensed application that invokes Baritone exclusively through the public `baritone.api` package and nests each unoptimized Baritone archive as a separate, replaceable JAR inside the complete CMA JAR.

- **Unmodified targets (`vendored`, `release`, and unmodified `source-build`):** `root-1.18.2/forge`, `1.18.2/fabric`, `1.19.2/*`, `1.21.4/*`, `1.21.8/*`, `1.21.9/*`, `26.1.2/*`, `26.2/*`, `26.3/*`, and `26.4/*` (`MMZaini/baritone`, upstream PR `cabaletta/baritone#5199`) are obtained or built without source patches.
- **Modified by CMA (`1.20.1/*`, `1.20.4/*`, `1.20.6/*`, `1.21.1/*`):** These twelve targets are modified versions of Baritone under LGPL-3.0-or-later. Their exact modifications are tracked as unified diffs under [`third_party/baritone/patches/`](patches/) (`1.20.1-exclude-nether-pathfinder.patch`, `1.20.4-exclude-nether-pathfinder.patch`, `1.20.6-exclude-nether-pathfinder.patch`, and `1.21.1-exclude-nether-pathfinder.patch`), which together with the pinned upstream commits and durable Git source bundles constitute the corresponding source.

## Exclusion of `dev.babbaj:nether-pathfinder` Native Code

Unlicensed `dev.babbaj:nether-pathfinder` native code (`license: null` on GitHub; platform binaries `*.dll`, `*.so`, `*.dylib`, `*.jnilib`, and `dev/babbaj/**` classes) is strictly excluded from all 35 CMA targets. Every embedded Baritone JAR is statically audited to contain zero `dev/babbaj/**` classes, zero native libraries, and zero recursive nested JARs:

- **`1.18.2` (`v1.8.6`) and `1.19.2` (`v1.9.4`):** Pure Java; predate `dev.babbaj:nether-pathfinder` and exclude all native code.
- **`1.20.1`, `1.20.4`, `1.20.6`, and `1.21.1` (modified by CMA):** Tracked exclusion patches (`1.20.1-exclude-nether-pathfinder.patch`, `1.20.4-exclude-nether-pathfinder.patch`, `1.20.6-exclude-nether-pathfinder.patch`, `1.21.1-exclude-nether-pathfinder.patch`) exclude `dev.babbaj:nether-pathfinder` from packaging (moving it to `compileOnly`, removing it from Fabric `include` and Forge/NeoForge `shadowCommon`) and patch `NetherPathfinderContext.isSupported()` to `return false;`, so `ElytraProcess.create(...)` falls back cleanly to `NullElytraProcess` without loading any `dev.babbaj.*` class.
- **`1.21.4` through `26.4`:** Use Baritone's in-tree pure-Java `#5117` elytra pathfinder port (reviewed by babbaj; all 14 Java files under `baritone/process/elytra/pathfinder/**` carry LGPL-3.0-or-later headers), completely excluding `dev.babbaj:nether-pathfinder` and native binaries.

## 35-Target Provenance Table

Generated directly from `third_party/baritone/runtimes.json`.

| Target | Kind | Upstream (Repo / Branch / Tag / PR) | Commit (40-hex) | File | Bytes | SHA-256 | Source Bundle (File & SHA-256) | Patches / Notes |
| --- | --- | --- | --- | --- | ---: | --- | --- | --- |
| `root-1.18.2/forge` | `vendored` | `cabaletta/baritone`, branch `1.18.2`, tag `v1.8.6` | `1d090d4292542f855963aa7e3d4bcc9662ac2e11` | `baritone-unoptimized-forge-1.8.6.jar` | 757587 | `32A289F9F09D2DB09D1B6B15C1E825E4F81024090CB2E81FF20DEF986FDD7FA5` | vendored at `vendor/baritone` | unmodified |
| `1.18.2/fabric` | `release` | `cabaletta/baritone`, branch `1.18.2`, tag `v1.8.6` | `1d090d4292542f855963aa7e3d4bcc9662ac2e11` | `baritone-unoptimized-fabric-1.8.6.jar` | 750114 | `EC275E474C1ECD82BD012884934AD1860BA08E224E016C83D45E1B5A8A30BC6D` | upstream release asset | unmodified; upstream SHA-1 `4833d7664db9eca20f5a0a177752ea532d9f14cf`; API digest retrieved `2026-12-15T23:54:52Z`, `null` |
| `1.19.2/fabric` | `release` | `cabaletta/baritone`, branch `1.19.2`, tag `v1.9.4` | `6eeeeb3a1b3b921f5619a178aab0500497cfc292` | `baritone-unoptimized-fabric-1.9.4.jar` | 682682 | `EEE64CCEF1EC6FFC2196357CF686078B8E2CD89A0FF46D587BCA32D646FCC9BC` | upstream release asset | unmodified; API digest retrieved `2026-12-20T17:22:30Z`, `null` |
| `1.19.2/forge` | `release` | `cabaletta/baritone`, branch `1.19.2`, tag `v1.9.4` | `6eeeeb3a1b3b921f5619a178aab0500497cfc292` | `baritone-unoptimized-forge-1.9.4.jar` | 690252 | `2CF2A76CF6596E7AD69666AF2483F3EEFEA9B36D4B0B4B12031F716E79E93701` | upstream release asset | unmodified; API digest retrieved `2026-12-20T17:22:30Z`, `null` |
| `1.20.1/fabric` | `source-build` | `cabaletta/baritone`, branch `1.20.1` | `efed17c8804252f14bc5ba5b647d91863c5c7e7d` | `baritone-unoptimized-fabric-1.10.5+cma.src.efed17c.jar` | 846973 | `D6925A415E6F14473A1AAEE3F793DB43A459C22D042DB44E663B9FAA8910FB24` | `cabaletta-baritone-1.20.1-efed17c.bundle` (`2EF55AE389D9E491ED97F8C63F08E14CEB739769B679198F9B2B1AA426BF19E3`) | **modified by CMA:** `1.20.1-exclude-nether-pathfinder`; offline bundle rebuild verified bit-for-bit identical |
| `1.20.1/forge` | `source-build` | `cabaletta/baritone`, branch `1.20.1` | `efed17c8804252f14bc5ba5b647d91863c5c7e7d` | `baritone-unoptimized-forge-1.10.5+cma.src.efed17c.jar` | 856207 | `B4256221CA36B063408C14D42EED80C9089988DC4B568903D9E0040333FA4377` | `cabaletta-baritone-1.20.1-efed17c.bundle` (`2EF55AE389D9E491ED97F8C63F08E14CEB739769B679198F9B2B1AA426BF19E3`) | **modified by CMA:** `1.20.1-exclude-nether-pathfinder`; offline bundle rebuild verified bit-for-bit identical |
| `1.20.1/neoforge` | `source-build` | `cabaletta/baritone`, branch `1.20.1` | `efed17c8804252f14bc5ba5b647d91863c5c7e7d` | `baritone-unoptimized-forge-1.10.5+cma.src.efed17c.jar` | 856207 | `B4256221CA36B063408C14D42EED80C9089988DC4B568903D9E0040333FA4377` | `cabaletta-baritone-1.20.1-efed17c.bundle` (`2EF55AE389D9E491ED97F8C63F08E14CEB739769B679198F9B2B1AA426BF19E3`) | **modified by CMA:** `1.20.1-exclude-nether-pathfinder`; offline bundle rebuild verified bit-for-bit identical |
| `1.20.4/fabric` | `source-build` | `cabaletta/baritone`, branch `1.20.4` | `8269aab8ce6980eb3f3bd89109e349993aa0c7b0` | `baritone-unoptimized-fabric-1.10.7+cma.src.8269aab.jar` | 847681 | `3081A1EE845625D94BEF7596EC5605F37F912BA6CCD08DB07898815A44FC4D0B` | `cabaletta-baritone-1.20.4-8269aab.bundle` (`D4BDA6050249DB0B5A4007B83A823E8866ACF49C0CF1FB84C0DE0A4B888A6553`) | **modified by CMA:** `1.20.4-exclude-nether-pathfinder` |
| `1.20.4/forge` | `source-build` | `cabaletta/baritone`, branch `1.20.4` | `8269aab8ce6980eb3f3bd89109e349993aa0c7b0` | `baritone-unoptimized-forge-1.10.7+cma.src.8269aab.jar` | 857106 | `2D40984F6A1F642D3CEAD2831FC3D336585BA67597EC0F814E1ACB1AD404985A` | `cabaletta-baritone-1.20.4-8269aab.bundle` (`D4BDA6050249DB0B5A4007B83A823E8866ACF49C0CF1FB84C0DE0A4B888A6553`) | **modified by CMA:** `1.20.4-exclude-nether-pathfinder` |
| `1.20.4/neoforge` | `source-build` | `cabaletta/baritone`, branch `1.20.4` | `8269aab8ce6980eb3f3bd89109e349993aa0c7b0` | `baritone-unoptimized-neoforge-1.10.7+cma.src.8269aab.jar` | 858373 | `EDC3440F64964E62CD95111AEDCD5B566FFB3976670C45016B7AD9C0DB6A7F5E` | `cabaletta-baritone-1.20.4-8269aab.bundle` (`D4BDA6050249DB0B5A4007B83A823E8866ACF49C0CF1FB84C0DE0A4B888A6553`) | **modified by CMA:** `1.20.4-exclude-nether-pathfinder` |
| `1.20.6/fabric` | `source-build` | `cabaletta/baritone`, branch `1.20.5` | `308d7ada9f087b65dfd67094428d9a5b08fe509e` | `baritone-unoptimized-fabric-1.10.8+cma.src.308d7ad.jar` | 850725 | `1504B0455962081AB49F887C9A743AD06E33DC63341C8A501F71235D9FB3EBED` | `cabaletta-baritone-1.20.5-308d7ad.bundle` (`438C7B21CFFFA889F4283DCF0E62E6CBFFB4A3C7B4A12142E519ECED05C6C792`) | **modified by CMA:** `1.20.6-exclude-nether-pathfinder` |
| `1.20.6/forge` | `source-build` | `cabaletta/baritone`, branch `1.20.5` | `308d7ada9f087b65dfd67094428d9a5b08fe509e` | `baritone-unoptimized-forge-1.10.8+cma.src.308d7ad.jar` | 861438 | `4B5552DA71BC1151D32F458320D84697DA10D90E6396C0364A3D9FCD6205703A` | `cabaletta-baritone-1.20.5-308d7ad.bundle` (`438C7B21CFFFA889F4283DCF0E62E6CBFFB4A3C7B4A12142E519ECED05C6C792`) | **modified by CMA:** `1.20.6-exclude-nether-pathfinder` |
| `1.20.6/neoforge` | `source-build` | `cabaletta/baritone`, branch `1.20.5` | `308d7ada9f087b65dfd67094428d9a5b08fe509e` | `baritone-unoptimized-neoforge-1.10.8+cma.src.308d7ad.jar` | 861462 | `DCA84170794C143F651F96A1A70924C94BD89632317DE68865643EDE5BDD73B6` | `cabaletta-baritone-1.20.5-308d7ad.bundle` (`438C7B21CFFFA889F4283DCF0E62E6CBFFB4A3C7B4A12142E519ECED05C6C792`) | **modified by CMA:** `1.20.6-exclude-nether-pathfinder` |
| `1.21.1/fabric` | `source-build` | `cabaletta/baritone`, branch `1.21.1` | `11ea66cd11c3bdf2eb7a8dfdbdec97b964fda6c7` | `baritone-unoptimized-fabric-1.11.3+cma.src.11ea66c.jar` | 853263 | `2BE31C9139E2EAE23C6700281703A78631DDC42588B5423CAD0E9CC4E30EC14F` | `cabaletta-baritone-1.21.1-11ea66c.bundle` (`8C4B03C947A929C0600C46C6F00CA5097098F3344FC5273D6FAEF868ADB17BC4`) | **modified by CMA:** `1.21.1-exclude-nether-pathfinder` |
| `1.21.1/forge` | `source-build` | `cabaletta/baritone`, branch `1.21.1` | `11ea66cd11c3bdf2eb7a8dfdbdec97b964fda6c7` | `baritone-unoptimized-forge-1.11.3+cma.src.11ea66c.jar` | 864157 | `FA9012123713BBD43D7E98C178FCE1EFB2F1397355F8942EE45D3F06E1FC725B` | `cabaletta-baritone-1.21.1-11ea66c.bundle` (`8C4B03C947A929C0600C46C6F00CA5097098F3344FC5273D6FAEF868ADB17BC4`) | **modified by CMA:** `1.21.1-exclude-nether-pathfinder` |
| `1.21.1/neoforge` | `source-build` | `cabaletta/baritone`, branch `1.21.1` | `11ea66cd11c3bdf2eb7a8dfdbdec97b964fda6c7` | `baritone-unoptimized-neoforge-1.11.3+cma.src.11ea66c.jar` | 864219 | `38E612223F8C8A0696DBAD6873EFBC7A01AFA9FAA97238801FF5D6F0E09C4D31` | `cabaletta-baritone-1.21.1-11ea66c.bundle` (`8C4B03C947A929C0600C46C6F00CA5097098F3344FC5273D6FAEF868ADB17BC4`) | **modified by CMA:** `1.21.1-exclude-nether-pathfinder` |
| `1.21.4/fabric` | `source-build` | `cabaletta/baritone`, branch `1.21.4` | `eb8894d660a440b1a8e1dd39263bcac475656ed0` | `baritone-unoptimized-fabric-1.13.1+cma.src.eb8894d.jar` | 922727 | `2C8714B46378AD7A3E35B704E6DED6E43CAA8676431931C478CFE47FEC1C2120` | `cabaletta-baritone-1.21.4-eb8894d.bundle` (`DE3CC9D86F088EFF98C19934AC61848B0998188ED5680032DD3D6AAE259F8785`) | unmodified |
| `1.21.4/forge` | `source-build` | `cabaletta/baritone`, branch `1.21.4` | `eb8894d660a440b1a8e1dd39263bcac475656ed0` | `baritone-unoptimized-forge-1.13.1+cma.src.eb8894d.jar` | 933968 | `BB083D4BBD3EEE7DEAED01EF4CF6F5B0C6520BC8455A432C832F3BCE6674D3D5` | `cabaletta-baritone-1.21.4-eb8894d.bundle` (`DE3CC9D86F088EFF98C19934AC61848B0998188ED5680032DD3D6AAE259F8785`) | unmodified |
| `1.21.4/neoforge` | `source-build` | `cabaletta/baritone`, branch `1.21.4` | `eb8894d660a440b1a8e1dd39263bcac475656ed0` | `baritone-unoptimized-neoforge-1.13.1+cma.src.eb8894d.jar` | 934030 | `F0F5F0C7A9FDCF8CCDFB8C77E8F9F18D2FFF57F0A109F85ABF10F8A03BEC0156` | `cabaletta-baritone-1.21.4-eb8894d.bundle` (`DE3CC9D86F088EFF98C19934AC61848B0998188ED5680032DD3D6AAE259F8785`) | unmodified |
| `1.21.8/fabric` | `source-build` | `cabaletta/baritone`, branch `1.21.8` | `e3d2f3b6fa95d00004a9843ec17455c017a8281f` | `baritone-unoptimized-fabric-1.15.0+cma.src.e3d2f3b.jar` | 928542 | `CE9438F7CD750CB3187E5765880DEAAD4417A68616C5F3D6DD2231186BC0020A` | `cabaletta-baritone-1.21.8-e3d2f3b.bundle` (`E2BEA24723DFF5E36C8C10C876916AD3871F0AC05C90DF99A1EBDE75C90EB1A1`) | unmodified |
| `1.21.8/neoforge` | `source-build` | `cabaletta/baritone`, branch `1.21.8` | `e3d2f3b6fa95d00004a9843ec17455c017a8281f` | `baritone-unoptimized-neoforge-1.15.0+cma.src.e3d2f3b.jar` | 939906 | `58201DD8CE3E5277F5DA4580AB5B31A1A8C40B8C03E8A507D1555E3E85AD1467` | `cabaletta-baritone-1.21.8-e3d2f3b.bundle` (`E2BEA24723DFF5E36C8C10C876916AD3871F0AC05C90DF99A1EBDE75C90EB1A1`) | unmodified |
| `1.21.9/fabric` | `source-build` | `cabaletta/baritone`, branch `1.21.10` | `fc27736dd626793a7c1070c54a3d3f1cf0146c7e` | `baritone-unoptimized-fabric-1.16.0+cma.src.fc27736.jar` | 928825 | `A386F8679D42F6BC70FF1A46DED9E407FA0EE6E5D94B6EFD2BA6C1171C9567AC` | `cabaletta-baritone-1.21.10-fc27736.bundle` (`1C667F20CEB7542FD8BDC8C3C2C29CD91C534259E19899DF6FF2F4B412693F57`) | unmodified |
| `1.21.9/neoforge` | `source-build` | `cabaletta/baritone`, branch `1.21.10` | `fc27736dd626793a7c1070c54a3d3f1cf0146c7e` | `baritone-unoptimized-neoforge-1.16.0+cma.src.fc27736.jar` | 940107 | `E3B4BF1A33554C0AC23B4F2A7EBE9630FF1231AC6F1B31D286C82755DA9919AF` | `cabaletta-baritone-1.21.10-fc27736.bundle` (`1C667F20CEB7542FD8BDC8C3C2C29CD91C534259E19899DF6FF2F4B412693F57`) | unmodified |
| `26.1.2/fabric` | `source-build` | `cabaletta/baritone`, branch `26.1` | `ea39f87a8dd3fc48a77e22311e677a5e236f4d5e` | `baritone-unoptimized-fabric-1.18.0+cma.src.ea39f87.jar` | 941410 | `D25BBA3A0ADCEF2BA9F0EA3071C12A1915D57CD0731EB172E5612E2695774CC3` | `cabaletta-baritone-26.1-ea39f87.bundle` (`6FC7C4916C28087E9ADFBBCCAEBF24A33F0CD649E07A8CA128519F0A6CD4BF17`) | unmodified |
| `26.1.2/forge` | `source-build` | `cabaletta/baritone`, branch `26.1` | `ea39f87a8dd3fc48a77e22311e677a5e236f4d5e` | `baritone-unoptimized-forge-1.18.0+cma.src.ea39f87.jar` | 942731 | `A7AE41B3ED4C7C16CD8B7258B3F34C46CCDD91D0E8F0B59AAE1CF4805391EA62` | `cabaletta-baritone-26.1-ea39f87.bundle` (`6FC7C4916C28087E9ADFBBCCAEBF24A33F0CD649E07A8CA128519F0A6CD4BF17`) | unmodified |
| `26.1.2/neoforge` | `source-build` | `cabaletta/baritone`, branch `26.1` | `ea39f87a8dd3fc48a77e22311e677a5e236f4d5e` | `baritone-unoptimized-neoforge-1.18.0+cma.src.ea39f87.jar` | 942818 | `AB9909FCA8C005A4F5214B58AADF5FFBC85BC94D398A6ED4D6F0C94397B28BE7` | `cabaletta-baritone-26.1-ea39f87.bundle` (`6FC7C4916C28087E9ADFBBCCAEBF24A33F0CD649E07A8CA128519F0A6CD4BF17`) | unmodified |
| `26.2/fabric` | `source-build` | `cabaletta/baritone`, branch `26.2` | `8503cbfe81c6d0f70945ac307e474088f25b550e` | `baritone-unoptimized-fabric-1.19.0+cma.src.8503cbf.jar` | 941446 | `9E62707357A989245B11FB6464973E25AB201419D7531FA4561AF14EF7DF38CE` | `cabaletta-baritone-26.2-8503cbf.bundle` (`3423DE0AC6203E47CB7D59D8EF57508E88C8031B9B3A32A0330F0650EF5EFD2E`) | unmodified |
| `26.2/forge` | `source-build` | `cabaletta/baritone`, branch `26.2` | `8503cbfe81c6d0f70945ac307e474088f25b550e` | `baritone-unoptimized-forge-1.19.0+cma.src.8503cbf.jar` | 942766 | `21A0BEC7DB68EF06269DE9A76B3D0787649E3D889BD8B86103538FD6A1A9ED49` | `cabaletta-baritone-26.2-8503cbf.bundle` (`3423DE0AC6203E47CB7D59D8EF57508E88C8031B9B3A32A0330F0650EF5EFD2E`) | unmodified |
| `26.2/neoforge` | `source-build` | `cabaletta/baritone`, branch `26.2` | `8503cbfe81c6d0f70945ac307e474088f25b550e` | `baritone-unoptimized-neoforge-1.19.0+cma.src.8503cbf.jar` | 942853 | `2F6CDA3BA06E810A89086542B546288C87BC58559C91BD8C283492537069A134` | `cabaletta-baritone-26.2-8503cbf.bundle` (`3423DE0AC6203E47CB7D59D8EF57508E88C8031B9B3A32A0330F0650EF5EFD2E`) | unmodified |
| `26.3/fabric` | `source-build` | `cabaletta/baritone`, branch `26.3` | `5bb372eff0cf0da68f7c29f3917ed8d4828e5288` | `baritone-unoptimized-fabric-1.20.0+cma.src.5bb372e.jar` | 942429 | `25F67AAD384BB6EB9F9869EAC9EA5FB42C7100447C7BA4CED73D388E4EDAADAF` | `cabaletta-baritone-26.3-5bb372e.bundle` (`636A929A6E70E087124A325CC9496922EA229A92D7475F2C6377E827C734E529`) | unmodified; offline bundle rebuild verified bit-for-bit identical |
| `26.3/forge` | `source-build` | `cabaletta/baritone`, branch `26.3` | `5bb372eff0cf0da68f7c29f3917ed8d4828e5288` | `baritone-unoptimized-forge-1.20.0+cma.src.5bb372e.jar` | 943755 | `32E0766CF9F861BFD3094BF2A4460CF39ADEE2178A8A78653C282641A35935F3` | `cabaletta-baritone-26.3-5bb372e.bundle` (`636A929A6E70E087124A325CC9496922EA229A92D7475F2C6377E827C734E529`) | unmodified; offline bundle rebuild verified bit-for-bit identical |
| `26.3/neoforge` | `source-build` | `cabaletta/baritone`, branch `26.3` | `5bb372eff0cf0da68f7c29f3917ed8d4828e5288` | `baritone-unoptimized-neoforge-1.20.0+cma.src.5bb372e.jar` | 943843 | `228DFA26D466DF3A5872ACEAECD5147CB6D6189F3A84DF1A0E1FEE9B8F7D4165` | `cabaletta-baritone-26.3-5bb372e.bundle` (`636A929A6E70E087124A325CC9496922EA229A92D7475F2C6377E827C734E529`) | unmodified; offline bundle rebuild verified bit-for-bit identical |
| `26.4/fabric` | `source-build` | `MMZaini/baritone`, branch `26.4`, PR `cabaletta/baritone#5199` | `85d16b1169ea4889ece8f2d290a66d2ae3fd5b8f` | `baritone-unoptimized-fabric-1.21.0+cma.src.85d16b1.jar` | 942269 | `1D3555E7961670C2B2CB9EDF33EC5EE81A08231EDA7FC2F4F91FA4A2D1C11FCC` | `mmzaini-baritone-26.4-85d16b1.bundle` (`E3356E1BA5A00E0392051A0BC41FA743554EA15D411D1E7EC0D689BC9DE5AFCB`) | unmodified |
| `26.4/forge` | `source-build` | `MMZaini/baritone`, branch `26.4`, PR `cabaletta/baritone#5199` | `85d16b1169ea4889ece8f2d290a66d2ae3fd5b8f` | `baritone-unoptimized-forge-1.21.0+cma.src.85d16b1.jar` | 943595 | `4973B887A2C93E49CDD2EADCA12E0D0324C063A1E537BC512915E1513701DF40` | `mmzaini-baritone-26.4-85d16b1.bundle` (`E3356E1BA5A00E0392051A0BC41FA743554EA15D411D1E7EC0D689BC9DE5AFCB`) | unmodified |
| `26.4/neoforge` | `source-build` | `MMZaini/baritone`, branch `26.4`, PR `cabaletta/baritone#5199` | `85d16b1169ea4889ece8f2d290a66d2ae3fd5b8f` | `baritone-unoptimized-neoforge-1.21.0+cma.src.85d16b1.jar` | 943682 | `D6AEE7F0F396A71E6E8DF9DC464A65D8D0670A24798AC00488953E6DED7405F8` | `mmzaini-baritone-26.4-85d16b1.bundle` (`E3356E1BA5A00E0392051A0BC41FA743554EA15D411D1E7EC0D689BC9DE5AFCB`) | unmodified |

### Upstream Release Note (`1.18.2/fabric` and `1.19.2`)

The official `cabaletta/baritone` `v1.8.6` Fabric asset (`baritone-unoptimized-fabric-1.8.6.jar`) was uploaded before GitHub added the release-asset `digest` API field (`githubDigest: null` as checked `2026-12-15T23:54:52Z`). It was verified against upstream `checksums.txt` SHA-1 `4833d7664db9eca20f5a0a177752ea532d9f14cf` and is pinned by SHA-256 `EC275E474C1ECD82BD012884934AD1860BA08E224E016C83D45E1B5A8A30BC6D` for every build.

The official `cabaletta/baritone` `v1.9.4` Fabric and Forge assets (`baritone-unoptimized-fabric-1.9.4.jar`, `baritone-unoptimized-forge-1.9.4.jar`) also predated GitHub's release-asset `digest` API field (`githubDigest: null` as checked `2026-12-20T17:22:30Z`); their SHA-256 pins in `runtimes.json` are trust-on-first-use pins computed locally on initial download and strictly audited for zero native binaries, zero `dev/babbaj/**`, and zero nested JARs.

### `26.4` Upstream PR Provenance

The `26.4/fabric`, `26.4/forge`, and `26.4/neoforge` targets are source-built from audited commit `85d16b1169ea4889ece8f2d290a66d2ae3fd5b8f` on `MMZaini/baritone` branch `26.4` (corresponding-source upstream pull request `https://github.com/cabaletta/baritone/pull/5199`, `cabaletta/baritone#5199`), carrying the pure-Java `#5117` pathfinder and zero CMA patches.

## Rebuilding Embedded Artifacts

### Root Forge `1.18.2` (`vendored`, `v1.8.6`, JDK 17)

From a clean checkout of `cabaletta/baritone` at commit `1d090d4292542f855963aa7e3d4bcc9662ac2e11` (tag `v1.8.6`):

```powershell
& .\gradlew.bat build '-Pbaritone.forge_build' '-Ploom.platform=forge'
```

Verify the resulting `build/libs/baritone-unoptimized-forge-1.8.6.jar` SHA-256 against `third_party/baritone/runtimes.json` before updating `vendor/baritone/`.

### Source-Built Edition Targets (`1.20.1` through `26.4`)

Each of the 31 `source-build` targets is built from its pinned 40-hex commit (cloned from the upstream repository or restored offline from its SHA-256-verified durable `git bundle` archive) using the tracked Gradle init script `third_party/baritone/cma-determinize.init.gradle` (SHA-256 `8F23F62F3290BF5E828F77D2BFBBA82B6BE5EE3A57129C55E25800EB24DD7358`), which registers `:<loader>:cmaUnoptimized` to run Baritone's `Determinizer` over `remapJar` into `dist/baritone-unoptimized-<loader>-<mod_version>.jar`.

1. Clone the pinned repository or durable bundle (`git clone <sourceBundleFile> baritone-src`), check out the exact 40-hex `commit` from the table above, and verify `git rev-parse HEAD` matches.
2. For `1.20.1`, `1.20.4`, `1.20.6`, or `1.21.1`, apply the tracked exclusion patch from the CMA repository:

   ```bash
   git apply --check <CMA_REPO>/third_party/baritone/patches/<patch>.patch
   git apply <CMA_REPO>/third_party/baritone/patches/<patch>.patch
   ```

3. Run the deterministic build with the target's pinned JDK (`17` for `1.20.1`/`1.20.4`, `21` for `1.20.6`/`1.21.1`/`1.21.4`/`1.21.8`/`1.21.9`, `25` for `26.1.2`/`26.2`/`26.3`/`26.4`):

   ```bash
   ./gradlew --no-daemon --init-script <CMA_REPO>/third_party/baritone/cma-determinize.init.gradle -Pavailable_loaders=<loader> :<loader>:cmaUnoptimized
   ```

4. Verify the output JAR in `dist/` matches the pinned `bytes` and `sha256` in `third_party/baritone/runtimes.json` and contains zero `dev/babbaj/**` classes, native libraries, or nested JARs.

### Bit-for-Bit Offline Bundle Verification

Clean offline rebuilds (`--offline --no-daemon` from fresh clones of the archived durable `git bundle` files using `cma-determinize.init.gradle`) were verified bit-for-bit identical against the pinned SHA-256 hashes on:

- **`1.20.1` (patched, JDK 17):** `1.20.1/fabric` (`D6925A415E6F14473A1AAEE3F793DB43A459C22D042DB44E663B9FAA8910FB24`) and `1.20.1/forge` (`B4256221CA36B063408C14D42EED80C9089988DC4B568903D9E0040333FA4377`).
- **`26.3` (unmodified, JDK 25):** `26.3/fabric` (`25F67AAD384BB6EB9F9869EAC9EA5FB42C7100447C7BA4CED73D388E4EDAADAF`), `26.3/forge` (`32E0766CF9F861BFD3094BF2A4460CF39ADEE2178A8A78653C282641A35935F3`), and `26.3/neoforge` (`228DFA26D466DF3A5872ACEAECD5147CB6D6189F3A84DF1A0E1FEE9B8F7D4165`).

All other source-built targets use the same deterministic `cma-determinize.init.gradle` pipeline (`reproducible: null` in `runtimes.json` where not yet double-built).

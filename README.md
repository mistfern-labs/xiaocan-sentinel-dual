# 小蚕哨兵 · 双返试算

Android 8.0 及以上的非官方活动查询工具。基于 [xiaocan-sentinel v1.9](https://github.com/muuu2koi/xiaocan-sentinel/tree/v1.9) 修改，保留原作者的 MIT 许可和版权声明。

## 使用

选择收餐位置后，首页分别显示小蚕实付返与歪麦美团比例返。点「美团双返试算」查看候选店铺。完整店名和分店名相同仍可能是不同门店，请核对分店和活动条件。歪麦匿名查询最多两页。

点击店旁的「计算」，输入实付金额，长按退格清空。每次只计算一档比例返。未达到实付门槛时固定返现按零算。比例返按分向下取整，已知上限时取较小值。红色表示净花，绿色表示净赚，灰色表示刚好抵消。试算假设同单可以叠加，实际返现以平台审核为准。

## 数据和隐私

活动查询会把所选坐标发给对应平台，地点搜索使用小蚕，城市解析可能使用 OpenStreetMap Nominatim。按需开启定位、通知与后台监听。未定位时示例坐标为北京市中心。最近选择和设置保存在设备上。请勿在 Issue 中上传账号、订单号、定位、令牌或未打码的截图。

## 从源码构建

1. 准备 Windows、PowerShell 7、Python 3.9+、JDK 21、Android SDK Platform 34 和 Build Tools 35.0.0，设置 JAVA_HOME 与 ANDROID_HOME。
2. 在仓库根目录创建 dualbuild/deps，放入 okhttp 4.12.0、okio-jvm 3.6.0、kotlin-stdlib 1.9.22 和 annotations 13.0 的 JAR。
3. 在仓库根目录执行 `pwsh -File ./dual/build.ps1`。如果 GitHub API 暂时不可用，可将固定版本的 `WmmtHttp.java` 保存到本机后，将文件路径作为脚本参数传入。脚本会核对文件 SHA-256。生成的 Sentinel-Dual.apk 使用本地生成的测试签名。签名文件请自行保管。

构建时 prepare.py 从 [lyrric/xiaochan](https://github.com/lyrric/xiaochan) 获取固定版本的客户端源文件，核对 SHA-256 后生成适配代码。需要联网，接口变化可能导致查询失败。第三方源码与依赖受各自授权条款约束，仓库 MIT 许可不覆盖这些外部内容。请遵守平台使用规则。

当前公开源码版本为 1.10.4。发布源码移除了地区专用回退、实地测试样例及个人构建环境，关闭了 Android 自动备份。

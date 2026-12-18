<div align="center">
  <img src="./app/src/main/res/mipmap-xxxhdpi/ic_spatial_launcher.png" width="112" alt="空间魔法师图标">
  <h1>空间魔法师 · Space Wizard</h1>
  <p>PICO Space Program 参赛作品 · Android Spatial · PICO OS 6</p>
</div>

在流萤森林、发光海岸与月下星岛间轻挥双手，捏住一颗星向前抛出。回到自己的房间，沿着桌面和墙壁铺开白色粒子网，让熟悉的家具换上五种不同的材质。

## 探索空间

从首页进入后，应用会在场景和定位就绪时自动打开流萤秘境。下方的玻璃操作栏可直接选择场景。

| 流萤秘境 | 星光潮汐 | 月汐星岛 |
| :--: | :--: | :--: |
| <img src="./app/src/main/res/drawable-nodpi/explore_forest.png" width="180" alt="林间溪流"> | <img src="./app/src/main/res/drawable-nodpi/explore_coast.png" width="180" alt="发光海岸"> | <img src="./app/src/main/res/drawable-nodpi/explore_island.png" width="180" alt="月光与浮岛"> |

- 左右轻挥再收回可切换星雨、流星、雨滴、雪花、花瓣和晶蝶。向前推再收回可切换现实与虚拟空间。
- 在操作栏外捏住指尖，光团亮起后向前轻送并松手。降落物和投掷物触地后会逐渐消散。
- 星盘中可以启用手势、调整配乐和音效、拾取环境配色，或识别现实中的桌面等平面。

## 变化空间

选择果冻、油画、科技朋克、青花瓷或纸雕，点「扫描并变化」。允许空间数据访问后，原地缓慢看向桌面、墙面和地面约 8 秒。白色小点沿已测得的物体表面组成网络。重建后可以直接换材质，也可以选择「查看原貌」对照。

捏住轻抛，或再次点选当前材质向正前方施法。命中实测表面时会出现局部图案和音效。玻璃、细小物件、遮挡和家具移动会影响重建结果。请原地体验，保留系统安全防护。

## 构建

此目录为完整 Android Gradle 工程，只有一个应用模块。Vibe Lab 首发版本为 1.0.0（26），应用包名为 `com.moodwizard.space`。开发版已在 PICO Space Pro 上测试。

| 环境 | 版本 |
| --- | --- |
| JDK | 云端 17，本地开发使用 21，Java 与 Kotlin 编译目标均为 11 |
| Android SDK | compileSdk、targetSdk、minSdk 均为 35 |
| Gradle Wrapper / Android Gradle Plugin | 8.13 / 8.13.2 |
| Kotlin / PICO Spatial BOM | 2.1.20 / 6.3.4 |

设置本机 `JAVA_HOME` 与 `ANDROID_HOME` 后，在仓库根目录执行以下命令。首次构建需要访问公共依赖仓库。

```sh
./gradlew assembleRelease
./gradlew assembleDebug testDebugUnitTest lintDebug
```

Release 输出到 `app/build/outputs/apk/release/`。工程不依赖开发者的签名文件。需要本机调试时，使用 `app/build/outputs/apk/debug/app-debug.apk`。所有运行所需的模型、纹理和音频均已随工程提供。

## 源码结构

- [空间应用入口](app/src/main/java/com/moodwizard/space/Main.kt) 管理舞台、面板与手势追踪。
- [场景选择](app/src/main/java/com/moodwizard/space/MagicScene.kt) 与 [操作栏](app/src/main/java/com/moodwizard/space/WizardPanels.kt) 负责入境和场景切换。
- [房间扫描](app/src/main/java/com/moodwizard/space/RoomScan.kt)、[表面重建](app/src/main/java/com/moodwizard/space/RoomRefine.kt) 和 [材质](app/src/main/java/com/moodwizard/space/RoomPaint.kt) 负责环境变化。
- [本地资源](app/src/main/assets) 和 [单元测试](app/src/test/java/com/moodwizard/space)。

## 权限与数据

空间数据用于房间扫描与碰撞，手部追踪用于手势。单次相机拾色需要额外的相机授权。可以在不使用相机的情况下扫描，拒绝扫描权限仍可通过按钮探索虚拟场景。房间网格仅在本次体验中使用，离开变化模式或进入后台后应用会清除网格。本应用不上传房间照片或扫描数据。

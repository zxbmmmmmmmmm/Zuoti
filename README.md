# 做题

Android 离线刷题应用，专注做题，做题做题做题。

## 截图

<p align="center">
  <img src="docs/screenshots/1.jpg" alt="应用截图 1" width="32%">
  <img src="docs/screenshots/2.jpg" alt="应用截图 2" width="32%">
  <img src="docs/screenshots/3.jpg" alt="应用截图 3" width="32%">
</p>

## 题库

应用支持从学习通自测导入题库，也可从本地导入 JSON 格式的题库文件，支持单选/多选/填空/简答等多种题型，支持自定义题目关键词以及解析

[示例 JSON](app/src/main/assets/sample.json)

[文件格式说明](docs/JSON格式.md)

## 构建

使用 Android Studio 打开项目根目录，安装 Android SDK 37，使用 Android Studio 自带的 JDK 21。应用最低支持 Android 8.0（API 26）。

如需启用 Firebase，将包名为 `com.zuoti.app` 的 Firebase 配置保存为 `app/google-services.json`。Git 会忽略该文件，缺少它时可以照常构建离线版。

```powershell
.\gradlew.bat :app:assembleDebug
```

调试安装包位于 `app/build/outputs/apk/debug/app-debug.apk`。

## 参考

学习通题库导入：[notnotype/xxt](https://github.com/notnotype/xxt)

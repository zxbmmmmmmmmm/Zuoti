# 做题

Android 离线刷题应用，专注做题，做题做题做题

## 截图

<p align="center">
  <img src="docs/screenshots/1.jpg" alt="应用截图 1" width="32%">
  <img src="docs/screenshots/2.jpg" alt="应用截图 2" width="32%">
  <img src="docs/screenshots/3.jpg" alt="应用截图 3" width="32%">
</p>

## 题库

应用支持从学习通自测与雨课堂已完成作业导入题库，也可从本地导入 JSON 格式的题库文件，支持单选/多选/判断/填空/简答等多种题型，支持题目配图、自定义题目关键词以及解析

[示例 JSON](app/src/main/assets/sample.json)

[文件格式说明](docs/JSON格式.md)

## 构建

使用 Android Studio 打开项目根目录，安装 Android SDK 37，使用 Android Studio 自带的 JDK 21。应用最低支持 Android 8.0（API 26）

```powershell
.\gradlew.bat :app:assembleDebug
```

调试安装包位于 `app/build/outputs/apk/debug/app-debug.apk`

## 参考

学习通题库导入：[notnotype/xxt](https://github.com/notnotype/xxt)

雨课堂接口参考：[AneryCoft/course_helper](https://github.com/AneryCoft/course_helper)

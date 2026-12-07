# 「做题」JSON 文件格式

文件使用 UTF-8 编码。每个文件的顶层都是 JSON 对象，包含数字 `schemaVersion`（当前为 `1`）和字符串 `kind`。下面表格中的数组都必须提供，空集合写为 `[]`。

| kind | 数组字段 | 用途 |
| --- | --- | --- |
| `questionBank` | `courses`, `chapters`, `questions` | 导入或分享整套题库 |
| `practiceRecords` | `attempts` | 在拥有同一题库的设备之间迁移作答历史 |
| `backup` | 上述四项及 `favorites`, `sessions`, `sessionAnswers` | 在另一台设备或重新安装后恢复全部内容 |

单门课程导出时勾选「保留做题记录」，生成的 `questionBank` 文件会在有记录时附带可选的 `attempts` 数组。每条记录必须引用同一文件中的题目。导入题库或更新课程时，这些记录会与本机作答历史合并。

## 编写题库

[五种题型的完整示例](../app/src/main/assets/sample.json)包含一门「数据结构」课程、两个章节和九道题。将这个文件导入应用即可练习，也可以复制它编写新题库。

每门课程填写 `id`、`title`。每个章节填写 `id`、`courseId`、`title`，其中 `courseId` 引用同文件中的课程。每道题填写 `id`、`chapterId`、`type` 和题干 `prompt`（若提供了 `images`，纯图题的 `prompt` 可为空字符串）。课程、章节和题目都可以用整数 `position` 控制顺序，默认值为 0，排序值相等时按 ID 排序。题目也可填写 `explanation`，供提交后查看。

| type | 题目需要的答案字段 | 判分规则 |
| --- | --- | --- |
| `singleChoice` | `options` 是至少两个 `{"id": "a", "text": "选项内容"}`，`correctOptionIds` 如 `["a"]` | 选中唯一的正确选项 |
| `multipleChoice` | 使用相同的选项格式，`correctOptionIds` 如 `["a", "c"]` | 实选集合与答案集合相等，选中顺序任意 |
| `trueFalse` | `options` 中各有一个文字为「正确」和「错误」的选项，`correctOptionIds` 填一个选项 ID | 选中与标准答案相同的选项即答对 |
| `fillBlank` | `acceptedAnswers` 如 `[["7", "七"], ["6", "六"]]` | 外层按填空顺序排列。每空匹配同组任一字符串，忽略首尾空白，区分大小写 |
| `written` | `referenceAnswer` 为非空参考答案文本 | 用户先提交自己的文字，再对照参考答案自评 |

课程、章节、题目和作答记录的 ID 都是非空字符串，分别在各自的数组内唯一。选项 ID 在所属题目内唯一。制作文件时请保留已有 ID，新课程和新题可使用有区分度的前缀。题干、选项和参考答案使用纯文本，段落可以用 JSON 转义字符 `\n` 分隔。

### 关键词与逐项解析

在题目上填写 `keywords` 可高亮题干中的词语。在某个选项上填写 `keywords` 或 `explanation`，只作用于该选项。这些字段都可以省略。关键词按原文精确匹配，区分大小写，重复出现的片段都会高亮。下面是一道多选题，可放入示例题库的 `questions` 数组。

```json
{
  "id": "ds-queue-review",
  "chapterId": "ds-stack",
  "type": "multipleChoice",
  "prompt": "哪些操作符合队列先进先出的规则？",
  "keywords": ["先进先出"],
  "options": [
    { "id": "a", "text": "从队尾入队", "keywords": ["队尾"], "explanation": "新元素排在已有元素之后。" },
    { "id": "b", "text": "从队头出队", "keywords": ["队头"], "explanation": "队头是最早入队且尚未出队的元素。" },
    { "id": "c", "text": "优先移出最后入队的元素", "keywords": ["最后"], "explanation": "这种出队顺序对应栈的后进先出。" }
  ],
  "correctOptionIds": ["a", "b"],
  "explanation": "队列在队尾插入，在队头移出。"
}
```

练习提交后，题干和选项中的关键词显示为黄色高亮，每条选项解析直接显示在对应选项下方。误选项标红，正确项标绿，多选题漏选的正确项另有“漏选”提示。整题的 `explanation` 显示在参考答案下方。模拟考试默认在交卷后显示这些内容，开启「解答后立刻展示答案」后，每题提交时即可查看。

### 题目图片

题干、选项、解答题参考答案和解析均支持附带可选的字符串数组来保存图片，空数组时导出 JSON 会自动省略这些字段，完全兼容原有 `schemaVersion: 1` 题库文件：

| 字段 | 归属 | 说明 |
| --- | --- | --- |
| `images` | 题目对象 | 题干配图；当 `images` 非空时，`prompt` 可为空字符串（纯图题） |
| `options[].images` | 选项对象 | 选项配图；当选项 `images` 非空时，该选项 `text` 可为空字符串（纯图选项） |
| `referenceAnswerImages` | 题目对象（仅 `written`） | 解答题参考答案配图；非空时 `referenceAnswer` 可为空字符串 |
| `explanationImages` | 题目对象 | 题目解析配图 |

数组中的每一项都可以是以下两种格式之一：
- **内嵌 Base64 Data URI**（推荐，离线可用）：如 `data:image/png;base64,...`、`data:image/jpeg;base64,...`、`data:image/webp;base64,...`。从雨课堂导入带图题目时会自动下载压缩并内嵌为 Data URI，确保单个 JSON 文件可完全离线导入导出。
- **网络图片地址**：`https://...` 或 `http://...`，应用加载后会自动缓存在本机。

```json
{
  "id": "mat-casting-1",
  "chapterId": "mat-casting",
  "type": "singleChoice",
  "prompt": "如图所示铸件结构中，哪一项最容易产生缩孔？",
  "images": [
    "data:image/png;base64,iVBORw0KGgoAAAANSUhEUgAAAAEAAAABCAQAAAC1HAwCAAAAC0lEQVR42mNk+A8AAQUBAScY42YAAAAASUVORK5CYII="
  ],
  "options": [
    { "id": "A", "text": "厚壁热节处" },
    { "id": "B", "text": "薄壁均匀处" }
  ],
  "correctOptionIds": ["A"],
  "explanation": "厚壁处最后凝固，若补缩不足易形成缩孔。"
}
```

## 迁移作答历史

下面的文件可在导入示例题库后使用。每次提交都有自己的 `id`，同一题可有多条记录。`submittedAt` 是 Unix 毫秒时间戳。

```json
{
  "schemaVersion": 1,
  "kind": "practiceRecords",
  "attempts": [
    {
      "id": "demo-attempt-1",
      "questionId": "ds-linear-1",
      "answer": ["b"],
      "mode": "sequential",
      "submittedAt": 1795478400000,
      "correct": true
    }
  ]
}
```

`answer` 始终是字符串数组。选择题和判断题存选项 ID，填空题按空存文字，解答题存一个字符串。`mode` 可取 `sequential`（顺序）、`wrong`（错题）、`favorite`（收藏）、`exam`（考试）。`correct` 对应答对 `true` 或答错 `false`，解答题等待自评时为 `null`。考试提交了部分填空答案时记录为答错，完全未答的考试题目计零分且不生成作答记录。

## 恢复完整备份

| 备份数组 | 字段 |
| --- | --- |
| `favorites` | 每项的 `questionId` 指向收藏的题目 |
| `sessions` | `id`、`courseId`、`mode`、固定题序 `questionIds`、从 0 开始的当前题号 `index`、毫秒时间戳 `startedAt` 与 `updatedAt`。可选字段为章节 `chapterId`、限时截止时间 `deadline`、练习结束或考试交卷时间 `finishedAt`、逐题展示考试答案的开关 `showAnswersImmediately`（默认 `false`，仅用于考试） |
| `sessionAnswers` | `sessionId`、`questionId`、`answer` 和可选的 `attemptId`。`attemptId` 为空表示草稿，非空时引用 `attempts` 中对应的正式提交 |

导入题库或历史时，已有 ID 和内容都相同的项目会跳过。发生同 ID 内容冲突、找不到题目或字段错误时，应用指出问题并取消整次导入。恢复完整备份会在确认后一次性替换本机的题库、作答记录、收藏、草稿和练习进度。

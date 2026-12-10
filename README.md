# Anchored Notes · 锚点注释

给代码任意一行添加只有自己可见的私人注释。注释不写入源码，也不进入 Git 仓库；
修改、回滚、切换分支或在 IDE 之外改动代码之后，注释仍然停留在它对应的那一行代码上。

> Private, line-level notes for JetBrains IDEs that stay attached to the right line through
> edits, reverts, branch switches and external changes. See [English summary](#english).

![示例](./doc/show.gif)

## 为什么需要它

- 读别人的代码、读依赖库源码时想随手记点东西，但不能（或不想）改源码
- 有些注释只对自己有用，不适合提交到仓库
- 普通的行号书签/笔记插件，在代码改动、回滚、切换分支之后很容易**整体错位、串行**，
  注释挂到了别的代码上，比没有注释还误导人

Anchored Notes 的重点就是解决最后一点：注释锚定的是**代码**，而不是行号。

## 功能

| 功能 | 说明 |
|---|---|
| 任意行加注释 | 包括只读文件、依赖库源码；注释显示在行尾 |
| 注释跟随代码 | 编辑时按行级 diff 精确平移；回滚、切分支、IDE 外修改后按代码文本和上下文重新定位 |
| 待恢复 | 注释所在代码被删除时，注释进入“待恢复”而不是跑到别的行上；代码回来（例如回滚）后自动归位，也可以手动恢复或删除 |
| 注释列表 | 工具窗口列出当前项目的全部注释，支持关键字搜索、跳转、删除 |
| 多机同步 | 数据是普通文本文件，放进 Git 仓库即可同步 |

注释如何跟随代码，详见 [doc/注释定位原理.md](./doc/注释定位原理.md)。

## 安装

- **插件市场**：Settings → Plugins → Marketplace，搜索 `Anchored Notes`
- **本地安装**：Settings → Plugins → ⚙ → Install Plugin from Disk…，选择发布的 zip 包

> ⚠️ 不要与原版 **Private Notes** 同时安装。两者使用同一个存储目录，原版的行号处理会把注释改乱，
> 并会丢掉本插件记录的定位信息。如果之前装过 Private Notes，请先卸载；已有的注释数据会被直接沿用。
> 同一台电脑上的多个 IDE（例如 Android Studio 和 Rider）也要都换成本插件。

## 使用

| 操作 | 方式 |
|---|---|
| 添加 / 编辑注释 | 光标放在某一行，按 `Alt + Enter` 选择添加/编辑，或直接按 `Alt + P` |
| 保存 | 输入后鼠标移出输入框点击空白处 |
| 更多操作（删除、复制、移到下一行、查看详细） | `Alt + O`，或编辑器右键菜单 → 私人注释 |
| 查看全部注释 | 右键菜单 → 私人注释 → 全部注释，或打开底部 **Anchored Notes** 工具窗口 |
| 处理待恢复的注释 | 在工具窗口中右键：恢复到编辑器光标所在行 / 删除 |

更完整的说明见 [doc/使用说明.md](./doc/使用说明.md)。

## 数据存储

- 位置：`~/.privateNotes/default/`（在设置中填写了用户名时为 `~/.privateNotes/<用户名>/`）
- 每个源文件对应一个 `.txt`（JSON）文件，文件名由源文件名、类型和**源文件内容的 MD5** 组成
- 文件里记录：注释内容、所在行号、所在行的代码文本、上下各 3 行代码（上下文）、待恢复的注释
- 插件不会修改你的源码，也不会向任何服务器发送数据

### 多台电脑同步

注释目录本身可以作为一个 Git 仓库：

```bash
cd ~/.privateNotes
git init
git remote add origin <你的私有仓库地址>
git add . && git commit -m "init notes" && git push -u origin master
```

完成第一次提交后，就可以在右键菜单 → 私人注释 → Git 中使用 Pull / CommitAndPush。
建议使用**私有**仓库，注释内容可能包含敏感信息。

## 注意事项

- 注释通过“所在行的代码文本 + 上下文”定位。当代码被大幅改写、找不到原来那行代码时，
  注释会进入“待恢复”，需要你手动恢复或删除。这是有意为之：宁可让你确认，也不把注释挂到错误的代码上。
- 只依赖空行、`}` 这类到处都有的行的注释，需要足够的上下文才能定位，否则同样进入“待恢复”。
- 同一个文件在 IDE 关闭期间被改动时，打开文件时才会重新定位。

## 构建与测试

项目没有使用 Gradle / Maven，是一个 IntelliJ Platform 插件工程，源码在 `src/`，资源在 `resources/`。

**运行测试**（不需要启动 IDE）：

```bash
./test/run-all-tests.sh
```

脚本直接使用本机 JetBrains IDE 自带的平台 jar，需要：

- JDK 17+
- 本机安装的 Android Studio / IntelliJ IDEA，通过 `IDE_LIB` 指定其 `lib` 目录
  （默认 `/Applications/Android Studio.app/Contents/lib`）
- `gson`、`kotlin-stdlib`、`hutool-all`（5.7.13）三个 jar，分别通过 `GSON_JAR`、`KOTLIN_JAR`、`HUTOOL_JAR` 指定；
  hutool 也可以放到 `resources/lib/`（该目录里的 jar 不入库）

**构建插件**：推荐用 IntelliJ IDEA 打开工程，把 `src` 设为源码目录、`resources` 设为资源目录，
再用 Build → Prepare Plugin Module for Deployment 生成 zip。
`PrivateNotesEditorForm`、`TextBox`、`GonfigForm` 是 GUI Designer 表单，需要 IDE 的表单编译器生成界面初始化代码，
普通 `javac` 编译出来的这三个类在运行时会 NPE。

`test/package-plugin.sh` 是维护者本机使用的快捷脚本：它沿用一个已用 IDE 构建好的旧插件包（`BASE_ZIP`）里
插桩过的表单类，其余类重新编译。仓库里不包含这个基础包，所以其他人请使用上面的 IDE 构建方式。

## 许可证与致谢

本项目基于 TheBlind 的 [Private Notes](https://gitee.com/Lovxy/private-notes)（Apache License 2.0）修改而来，
在其基础上重写了注释定位与存储逻辑，并新增了注释列表等功能。改动说明见 [NOTICE](./NOTICE)。

本项目同样以 [Apache License 2.0](./LICENSE) 发布。

---

## English

**Anchored Notes** lets you attach private notes to any line of code in JetBrains IDEs. Notes are
stored outside your project (`~/.privateNotes`), so they never touch your source files or your Git history.

Unlike line-number based note plugins, each note remembers the text of its line and the surrounding
lines. After edits, revert/reset, branch switches or changes made outside the IDE, notes are moved back to
the code they belong to. If that code is gone, the note is kept as *pending* instead of jumping to an
unrelated line, and it is restored automatically when the code comes back.

- `Alt + Enter` / `Alt + P` — add or edit a note on the current line
- `Alt + O` — more actions (delete, copy, move down, details)
- **Anchored Notes** tool window — list, search and clean up all notes in the project

Do not install it together with *Private Notes*: both plugins use the same storage folder.

Based on [Private Notes](https://gitee.com/Lovxy/private-notes) by TheBlind, licensed under Apache-2.0.

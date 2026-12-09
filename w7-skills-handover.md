# W7 技能 交接说明

## 做了什么
- **仓库** `RoomSkillRepository`：全部方法已实现。
  - 名字去掉首尾空格后不区分大小写地唯一，重名抛 `SkillNameTakenException`（message 是给用户看的中文）。
  - 内置技能改/删抛 `BuiltinSkillProtectedException`；外面传进来的 `builtin = true` 一律当作用户技能。
  - 删除技能时顺手把所有 bot 的 `skillIds` 里的这个 id 摘掉（同一个事务）。
  - 内置技能在仓库**第一次被任何方法用到时**写入（有就用新内容覆盖、保留 createdAt），不需要改 `DataModule`。
  - `SkillDao` 加了 `findByName`、`botsMentioning` 两个查询，表结构没动。
- **内置技能** `data/.../BuiltinSkills.kt`：5 个原创技能（查电池和耗电、整理成待办清单、稳妥操作手机、腾出存储空间、提炼长文要点），id 固定为 `builtin-*`。
- **默认 bot**：`DefaultBots` 里只给「小满」打开了 `ToolGroups.SKILLS`，并挂上 `BuiltinSkills.PHONE_BUTLER_SKILL_IDS`（电池、稳妥操作、存储）。注意：这只对**新建的数据库**生效，已经装过的设备里的小满不会自动挂上。
- **工具** `SkillTools.create`：`read_skill`（按名字或 id，只能读当前 bot 挂着的；没挂的会提示能读哪些）、`list_my_skills`，组名都是 `skills`。
- **提示词** `SkillPromptContributor`：没挂技能、或 bot 没打开 `skills` 工具组（读不了全文）、或挂的技能都被删了 → 返回 null；否则列「名字：一行简介」并教模型用 `read_skill` 读全文。
- **界面**（`ui/skills/`）：技能列表（内置排前、带「内置」标）、新建/编辑页（名字、简介、Markdown 正文，编辑/预览切换；内置技能只读 + 「复制一份再改」；自己的技能可删除，未保存离开会确认）、`SkillPickerSection`（勾选 + 简介）。编辑逻辑抽在 `SkillEditorState`，有单测。字符串在 `strings_skills.xml`。
- **新增的类型**：`core/skill/SkillErrors.kt`（两个异常）。

## 测试
- `core`：`SkillToolsTest`（工具和提示词）
- `data`：`RoomSkillRepositoryTest`（Robolectric：内置写入、重名、保护、复制、摘引用、覆盖更新）
- `app`：`SkillEditorStateTest`

## 没做 / 已知问题
- 老设备上的默认 bot 不会自动挂技能（见上）；用户在角色卡里勾选即可。
- `SkillPickerSection` 签名里没有导航，所以里面没有「管理技能」跳转，入口只在设置页。
- 技能正文没有长度上限，也没做导入导出。
- 如果将来新增一个内置技能，名字恰好和用户自己的某个技能同名，这条内置技能会被跳过（不会崩）。

## 技术负责人需要接线吗
不需要。`AppContainer`、路由、设置页入口、角色卡入口都是现成的，这次没改。

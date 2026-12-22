# Mindustry Fatfish Bridge

一个 **Java 桥接模组** + 一个 **Coopanion World 扩展**，让 Coopanion 的桌宠（大肥鱼）能通过本机 HTTP JSON 读取并操作**本地单机 Mindustry**：看波次、核心血量、资源、单位、敌人，控制玩家单位移动/瞄准/开火/采矿，放置和拆除方块，暂停/继续，开新局。

> **English summary:** A Java mod for Mindustry plus a Coopanion World extension. The mod starts a loopback-only HTTP JSON bridge inside the game; the extension exposes `md_*` tools and events to the desktop pet. Tested with Mindustry 8 build 160.8 desktop and Coopanion 0.2.28 on Windows. No affiliation with Mindustry or Coopanion.

当前扩展版本：**1.0.0**；Mindustry 模组：**1.0.0**。许可证：[AGPL-3.0-or-later](LICENSE)。

## 这是什么

| 组件 | 目录 | 作用 |
|---|---|---|
| Mindustry 模组 | [`mod/`](mod/) | 在游戏进程内启动 `127.0.0.1` 的 HTTP JSON 服务（默认 8095，顺延到 8104），把请求切到游戏主线程执行 |
| Coopanion World 扩展 | [`extension/`](extension/) | 轮询桥接服务，向桌宠提供 `md_*` 工具和 `mindustry.*` 事件 |

仓库不包含 Mindustry、Coopanion 或任何第三方二进制；它们需要自行安装。

## 架构

```mermaid
flowchart LR
    Pet["Coopanion 桌宠 / 模型"] -->|md_view / md_act / md_wait ...| Ext["cortico-world-mindustry<br/>（World 扩展，Node）"]
    Ext -->|HTTP JSON<br/>127.0.0.1:8095–8104| Mod["mindustry-bridge<br/>（Java 模组，游戏进程内）"]
    Mod -->|Core.app.post<br/>游戏主线程| Game["Mindustry 160.8<br/>Vars.state / world / player、Call、Build"]
    Game -->|快照 / 事件| Mod
    Mod -->|/state、/events、/act| Ext
```

- **扩展只做 HTTP 客户端**：不加载 DLL、不做屏幕识别、不碰游戏内存。
- **模组只做桥接**：HTTP 线程只收发 JSON；所有 `Vars.state / Vars.world / Vars.player` 的读写都通过 `Core.app.post` 排到游戏主线程。
- **事件**：模组维护最近 400 条事件；扩展按 `pollSeconds` 轮询 `/events?since=<seq>`，再转成 Coopanion 事件（`mindustry.wave`、`mindustry.game_over`、`mindustry.attention` 等）。
- **直接控制玩家单位**：`move` / `shoot` / `mine` 需要在每一帧驱动玩家单位；模组会给游戏的 `InputHandler.inputLocks` 加一个锁，避免键鼠输入每帧覆盖，`stop` 或动作结束会释放。**这段时间里主人对玩家单位的键鼠移动输入会被临时屏蔽。**

## 环境要求

- **Mindustry**：Desktop 版，**v8 build 160.8**（Windows 10/11 x64）。游戏自身当前要求 Java 25；本模组编译目标是 Java 17 字节码，但运行在游戏自带/选择的 JVM 中。
- **Coopanion**：**0.2.28**（World API 6）已联调；其他兼容 API 6 的版本未逐一验证。
- **构建模组**：JDK 17 或更高（用 JDK 25 验证过），以及 Mindustry 的 `Mindustry<版本>.jar`。
- **扩展**：无 npm 依赖；由 Coopanion 自带的 Node 运行。
- 平台：扩展的 `package.json` 声明 `os: ["win32"]`；端口发现使用 `%LOCALAPPDATA%` 端点文件。**只支持 Windows 桌面**。

## 安装

### 1. 安装 Mindustry 模组

从 GitHub Release 下载 `mindustry-bridge.jar`，或者按[构建模组](#构建模组)自己编译。把 jar 放进 Mindustry 用户数据目录的 `mods` 文件夹：

```
%APPDATA%\Mindustry\mods\mindustry-bridge.jar
```

（如果你的 Mindustry 使用自定义数据目录，就放到 `<Mindustry 数据目录>\mods`。）

然后：

1. **完全重启 Mindustry**（只回主菜单不够）。
2. 在游戏内 **Mods** 里确认 **Mindustry Bridge** 已启用。
3. 确认桥接服务在跑：浏览器/终端访问 `http://127.0.0.1:8095/health`；如果 8095 被占用，会顺延到 8096–8104。返回 JSON 且 `"service":"mindustry-bridge"` 即成功。

### 2. 安装 Coopanion 扩展

扩展是本地包，不在 npm 上。手动安装需要三步：

1. 把本仓库的 `extension/` 目录复制到：

   ```
   <Coopanion 安装目录>\data\extensions\local\cortico-world-mindustry
   ```

2. 编辑 `<Coopanion 安装目录>\data\extensions\package.json`，在 `dependencies` 里加一行：

   ```json
   "cortico-world-mindustry": "file:local/cortico-world-mindustry"
   ```

3. 在 `<Coopanion 安装目录>\data\extensions\node_modules` 下建立目录链接（Windows 用 Junction）：

   ```powershell
   New-Item -ItemType Junction `
     -Path "<Coopanion 安装目录>\data\extensions\node_modules\cortico-world-mindustry" `
     -Target "<Coopanion 安装目录>\data\extensions\local\cortico-world-mindustry"
   ```

   或者，如果该 Coopanion 目录有可用的 pnpm，在 `<Coopanion 安装目录>\data\extensions` 下执行 `pnpm install`（它会按 `file:local/...` 解析并建立链接）。

也可以使用脚本（复制 + 登记 + 建链接）：

```powershell
powershell -ExecutionPolicy Bypass -File .\scripts\install-extension.ps1 `
  -ExtensionsDir "<Coopanion 安装目录>\data\extensions"
```

脚本不会修改 Coopanion 的运行配置；**安装后需要重启 Coopanion**。然后打开 WebUI 的 World / 扩展页，启用 **“Mindustry（桥接）”**（即 `worlds.mindustry.enabled = true`）。如果“Mindustry（桥接）”页能打开但显示未连接，先确认 Mindustry 已经重启并加载了模组。

> 注意：Coopanion 可能随版本更新改变扩展目录结构。本说明按 0.2.28 的目录布局编写；升级后请以当前版本的扩展页/文档为准。

更多细节见 [`extension/README.md`](extension/README.md)。

## Mindustry 模组浏览器收录

本项目遵守 [Anuken/MindustryMods](https://github.com/Anuken/MindustryMods) 的自动收录规则。**不要向该仓库提交新增模组的 PR**：其 README 明确要求不要 PR，`mods.json` 每 2 小时由 GitHub Actions 自动生成。

收录条件（以官方当前 README/生成器为准）：

- 仓库公开、非模板、非归档，且最近有 push（生成器过滤 `pushed:>=2022-05-01`）。
- 仓库设置 GitHub topic **`mindustry-mod`**（不要用 `mindustry-mod-v6` / `mindustry-mod-v7`，会被忽略）。
- 根目录或 `assets/` 中存在有效的 `mod.json` / `mod.hjson`。
- `minGameVersion` ≥ 136；Java 模组还要求 ≥ 154，除非显式设置 `legacyCompatible: true`。
- 元数据中不能有脏话/不当词。
- Java 模组必须有一个 GitHub Release，且 Release 中有一个 `.jar` 附件；游戏会优先选 `dexed*.jar`（安卓模板），桌面版普通 `.jar` 也可以。
- 对 Java 模组，游戏默认下载**最新 Release**；如果 Release 标题末尾带 `[v160]`（或 `[v160.3]`），会生成按游戏版本匹配的 release 映射，优先选择匹配项。没有匹配项时会回退到最新 Release。
- 更新检查依赖 `mod.hjson` 里的 **semver** `version`；发新 Release 时要同步改它，否则游戏不知道有更新。

本仓库的发布约定：

- `mod/mod.hjson` 的 `version` 是 `1.0.0`，`java: true`，`repo: "llstarr/mindustry-fatfish-bridge"`，`minGameVersion: "160"`。
- Release 附件名应为 `mindustry-bridge.jar`（由 `mod/build.ps1` 生成）。
- Release 标题建议以 `[v160]` 结尾，例如 `v1.0.0 — Mindustry 桥接模组 + Coopanion World 扩展 [v160]`；`v160` 后面的尾随空格会导致匹配失败。
- 上面这些条件满足后，MindustryMods 的自动任务会把条目写进 `mods.json`；无需 fork 或 PR。

上线步骤（维护者）：

1. 在 GitHub 仓库 **Settings → Topics** 添加 `mindustry-mod`。
2. push 新提交和对应版本 tag，创建 GitHub Release，上传 `mod/dist/mindustry-bridge.jar`，标题带上 `[v160]`。
3. 等自动任务刷新（约 2 小时）后，在 [官方 mods.json](https://raw.githubusercontent.com/Anuken/MindustryMods/master/mods.json) 里确认 `llstarr/mindustry-fatfish-bridge`。

## 工具清单与参数

扩展注册的名字前缀是 `md_`。除 `md_map` 返回 PNG 图片外，工具回执都是 JSON 字符串；超长时会自动压缩并带 `truncated`/`note`。

| 工具 | 参数 | 作用 |
|---|---|---|
| `md_view` | `full?: boolean`、`detailed?: boolean` | 读当前局面：波次、核心血量、资源、玩家单位、己方单位、敌人、附近建筑。默认列表截断到 24 条；`full=true` 返回完整列表；`detailed=true` 时建筑带 items/liquids/power/运行状态/缺料/炮台弹药等详情（detailed 下 buildings 最多 64 条） |
| `md_act` | `action` + 动作参数 | 执行一个动作，返回动作结果和最新局面 |
| `md_wait` | `seconds?: 1–20`（默认 8）、`until?: string`（默认 `any`） | 等下一个游戏事件；`until` 可用 `wave` / `game_over` / `world_load` / `core_low` / `player_dead` / `state` / `move_arrived` / `target_lost` |
| `md_tiles` | `cx?`、`cy?`、`r?: 1–16` | 读地图局部地块（`block`/`floor`/`overlay`/`ore`、队伍、建筑血量与 `rotation`/`rotatable`）；省略中心则用玩家所在格 |
| `md_block` | `name?` 或 `tx?`/`ty?` | 查询单个方块/建筑的内容定义（不依赖是否已放置）：`id`/`name`/`description`/`details`、`requirements` 成本、`size`/`health`、`power`（`use`/`usePerSecond`、`production`/`productionPerSecond`、电池 `capacity`）、`recipe`（输入/输出/`craftTime`）、`fuels`、`turret.ammo`、`range`/`rangeTiles`、`drill`、`repair` 等；`name` 是方块 id（如 `mender`、`laser-drill`），或给 `tx,ty` 查当前格/建筑 |
| `md_map` | `cx?`、`cy?`、`r?`、`scale?: 1–8` | 返回整张地图/局部 PNG 缩略图；有坐标刻度、分矿种图例，核心/玩家/敌人/建筑/施工中/各矿种上色 |
| `md_maps` | 无 | 列出可用地图及可用模式 |
| `md_diag` | 无 | 连接诊断：扫描到的桥接端口、`/health`、当前配置 |

### `md_act` 动作列表

参数里的 `x`/`y` 是**世界坐标**，`tx`/`ty` 是**地块坐标**（1 格 = 8 世界单位）。`mine` / `place` / `break` 用 `tx`/`ty`；`move` / `shoot` 两者都接受。

| `action` | 参数 | 说明 |
|---|---|---|
| `move` | `x`,`y` 或 `tx`,`ty` | 玩家单位移动到目标点；到达时模组推 `move_arrived`。使用游戏自带 `ControlPathfinder`；AI 命令期间镜头跟随单位 |
| `stop` | 无 | 停止移动、开火、采矿，释放输入锁；不会清空或暂停 `unit.plans` |
| `shoot` | `target`（敌方单位 id）或 `x`,`y`/`tx`,`ty`；`on?: boolean` | 瞄准并开火；`faceTarget` 单位会转向目标；目标须在武器射程内才会掉血；无武器单位会直接报错；`on:false` 只停火。目标是己方单位会被拒绝 |
| `mine` | `tx`,`ty` | 让玩家单位开采该地块；不可采时会返回原因 |
| `place` | `block`,`tx`,`ty`；`rotation?: 0–3`（0右/1上/2左/3下）；`instant?: boolean` | 放置方块；只接受玩家建造栏中的合法方块（拒绝 `build1`、`air` 等内部方块；战役需科技树已解锁）。`instant:true` 跳过施工；非 instant 会加入玩家单位建造队列，目标必须在建造范围内，否则返回错误 |
| `break` | `tx`,`ty`；`instant?: boolean` | 拆除方块；`instant:true` 直接完成；非 instant 把真实拆除 `BuildPlan` 加入单位队列，由 `BuilderComp` 在范围内执行（目标需在 `buildRange` 内，否则失败） |
| `pause_build` | 可选 `id` 或 `tx`,`ty` | 暂停指定建造计划；省略 id/tx/ty 则暂停全部建造计划。计划移出 `unit.plans` 并暂存，半成品保留 |
| `resume_build` | `id` 或 `tx`,`ty` | 恢复指定半成品，重新加入 `unit.plans` 最前；单位必须在建造范围内 |
| `cancel_build` | `id` 或 `tx`,`ty` | 取消指定计划；若该格有 ConstructBuild 半成品也移除（已投入材料不退回） |
| `research` | `name`（方块/科技 id） | 战役中研究科技树节点；按真实 TechTree 材料和前置条件，一次备齐剩余材料，不足不扣料并返回 missing |
| `pause` | 无 | 暂停当前游戏（当前规则 `pauseDisabled` 或多人联机时会拒绝）；不控制建造队列 |
| `resume` | 无 | 继续当前游戏 |
| `wave` | 无 | 手动触发下一波 |
| `new_game` | `map`；`mode?: survival / sandbox / attack` | 开新局；**会覆盖当前局**，不要在主人在玩时调用 |

`shoot` 的目标 id 来自 `md_view` 的 `enemies[].id`；`place` 的 `block` 使用 Mindustry 方块 id（如 `duo`、`copper-wall`、`router`）；地图名来自 `md_maps`。

### 未完成建造计划（`buildPlans`）与暂停/恢复

- 非 instant `place` 把 `BuildPlan` 加入玩家单位的 `unit.plans`；`BuilderComp` 在单位处于 `buildRange`、有核心和材料时施工。材料不足时计划保留等待，不会自动删除。
- 非 instant `break` 现在也把真实拆除 `BuildPlan` 加入 `unit.plans`（之前直接 `Call.beginBreak`，单位没有计划，导致不干活）。目标必须在单位 `buildRange` 内；`instant:true` 仍直接完成。拆除计划不列在 `buildPlans`（该列表只列建造计划），可看 `unit.plans` 计数或地块的 `deconstructing` 状态。
- `pause_build` 把指定计划（省略 id/tx/ty 时为全部计划）从 `unit.plans` 移出，放进桥接进程内的暂存表；世界里的 ConstructBuild 半成品和进度保留。此时单位可去 `move`/`shoot`/`mine`。
- `resume_build` 用 `id` 或 `tx,ty` 找到暂存计划，校验方块/位置/建造范围后重新 `unit.addBuild(plan, false)`，放到队列最前；单位必须在范围内。`id` 格式为 `build-<tx>-<ty>`。
- `stop` 不清空或暂停建造计划；`move`/`shoot`/`mine` 也不清空计划，但可能把单位带离建造范围，导致计划留在队列等待。
- `pause` / `resume` 只暂停/继续游戏时间，不控制建造队列。
- `cancel_build` 按 `id` 或 `tx,ty` 移除活动/暂停计划；若该格有 ConstructBuild 半成品，会直接移除（已投入材料不退回）。只想保留半成品去干别的，用 `pause_build`。
- `/state` 的 `buildPlans` 列出所有未完成计划：`id`、`block`、`tx`/`ty`、`rotation`/`rotatable`、`state`（`queued`/`building`/`paused`/`orphaned`）、`paused`、`inQueue`、`resumable`、`progress`、`inRange`、`waiting`、`missing`，有半成品时带 `health`/`maxHealth`。`missing` 是 `[{item,need,have}]`，按当前进度估算剩余核心材料缺口；`waiting:true` 表示有缺料（或无核心）。
- 桥接/游戏重启后暂存表可能丢失；桥接会把玩家队伍中无对应计划的 `ConstructBuild` 列为 `orphaned`/`resumable:true`，仍可用 `resume_build` 从半成品恢复。

### 附近建筑详情（`md_view detailed=true` / `/state?detailed=1`）

默认 `/state` 仍保持精简。带 `detailed=1`（扩展里 `md_view detailed=true`）时，`buildings[]` 会按需附加：

- `items`（非空时）、`itemTotal`、`itemCapacity`；`liquids`（非空时）、`liquidTotal`、`liquidCapacity`；
- `enabled`、`status`（游戏 `BlockStatus`：`active`/`noInput`/`noOutput`/`logicDisable`...）、`working`、`efficiency`、`progress`、`warmup`；
- 炮台：`shooting`、`ammoTotal`、`maxAmmo`；点防御炮台额外给 `ammo`（弹种→弹药量，如 `{copper:10, graphite:20}`）；
- `missing`：缺料/缺燃料/缺电/缺弹药的字符串数组（如 `["coal"]`、`["fuel"]`、`["power"]`、`["ammo"]`）；
- `power`：`status`（0–1，电网满足度/电池充电比例）、`grid`（电网 id）；耗电建筑带 `use`/`usePerSecond`；发电机带 `production`/`productionPerSecond` 与 `maxProduction`/`maxProductionPerSecond`；电池带 `storage: {stored, capacity}`；顶层 `powerGrids[]` 给电网的 `producedPerSecond`（仅发电机）、`neededPerSecond`、`availablePerSecond`（含电池放电，由 produced/needed/satisfaction 推导）、`batteryUsedPerSecond`、`balancePerSecond`（60 个采样窗口的均值）、`satisfaction`、`stored`/`capacity` 与 producer/consumer/battery 数量。`satisfaction` 会计入电池放电，所以 `producedPerSecond < neededPerSecond` 时仍可能是 1；`balancePerSecond` 是窗口均值，不是瞬时值；
- `rotatable`：方块是否可旋转。`pneumatic-drill`、`graphite-press`、`combustion-generator` 等在 160.8 中 `rotate=false`、`rotation` 会锁定为 0；`conveyor`、`duo`/`lancer`、`conduit` 等才是可旋转方块。`buildPlans[]` 和 `/tiles` 也带这个字段。
- `core.itemTotal` / `core.itemCapacity` 也会返回，方便判断核心还能装多少。

默认 `/state` 不输出上述详情；发电机看 `working` 和 `power.production`，不要只看 `status`（沙盒 `power-source` 会显示 `noInput` 但仍在发电）。

### 方块/建筑详情（`md_block` / `/block`）

`md_block name=mender`（或 `md_block tx=.. ty=..` 查当前格/建筑）读取**内容定义**，类似游戏内方块详情面板，不需要先放置：

- 身份/说明：`id`、`name`（当前游戏语言）、`description`、`details`（若有）；
- 成本/面板：`category`、`size`、`health`、`armor`、`requirements`（`[{item, amount}]`）、`buildTimeTicks`/`buildTimeSeconds`、`rotatable`/`lockRotation`/`rotationRole`、`hasItems`/`itemCapacity`、`hasLiquids`/`liquidCapacity`、`hasPower`/`outputsPower`；
- `power`：`use`/`usePerSecond`、`production`/`productionPerSecond`、电池 `capacity`/`buffered`、`outputs`。例如 `mender` 为 `use=0.3`、`usePerSecond=18`；`combustion-generator` 为 `production=1`、`productionPerSecond=60`；`laser-drill` 为 `use=1.1`、`usePerSecond=66`；
- `recipe`：`craftTimeTicks`/`craftTimeSeconds`、`inputs`（含 `optional:true` 的增效输入）、`outputs`；`fuels` 列出发电机可烧的物品；
- `turret`：`maxAmmo`、`ammoPerShot`、`reloadTicks`/`reloadSeconds`、`targetAir`/`targetGround`，`ammo` 列出弹种及 `ammoMultiplier`/`damage`/`rangeChange`/`reloadMultiplier`；
- `range`/`rangeTiles`（世界单位/格数，如 `mender` 为 40/5，`duo` 为 160/20）；`drill`（`tier`、`drillTimeTicks`、`drillTimeSeconds`、`hardnessDrillMultiplier`、`liquidBoostIntensity`）；`repair`（`healPercent`、`reloadTicks`/`reloadSeconds`、`phaseBoost`、`phaseRangeBoost`）。

`/block` 是桥接的原始接口：`GET /block?name=<id>` 或 `GET /block?tx=&ty=`；失败时返回 `{error: "..."}`。`md_view detailed=true` 仍然用于看**已放置**建筑的实际物品/液体/电量/运行状态。

### 科技研究（`research` / `state.research`）

- 只有战役模式需要/允许研究；Triad、沙盒等非战役图 `state.research.allUnlocked:true`，无需研究。
- `research` 目标用 `name`（科技树节点 content 的 id，如 `conveyor`、`silicon-smelter`）或 `block` 别名。前置科技必须已解锁、科技树目标（Research/区块目标）必须完成。
- 计算节点 `requirements` 与 `finishedRequirements` 的剩余量；只有核心一次性备足剩余材料才会扣料并解锁，否则不扣料，回执 `missing` 列出缺项。成功后设置完成需求、`content.unlock()`、同步父节点、`node.save()` 并触发 `ResearchEvent`。
- `/state` 的 `research` 在战役中列出 `researchable`（`name`、`type`、`cost`、`missing`、`ready`）、`unlocked` 以及计数；非战役时 `researchable:[]`、`allUnlocked:true`。列表最多 64 条，完整计数在 `researchableCount`/`unlockedCount`。

### 附近矿点（`oreSummary`）

`/state` 的 `oreSummary` 扫描全图 floor/overlay 的 `itemDrop`，按 8 邻接把同种矿分成矿片，并给出每种矿**最近一片**：

- `centerX`/`centerY`/`centerSource`：来自玩家单位或核心；
- `items[].item`、`nearestX`/`nearestY`、`distance`（到中心的地块距离）；
- `items[].x1/y1/x2/y2`（最近矿片的包围盒）、`tiles`（该片格数）、`patchCount`（全图该矿片数）。

已建成建筑覆盖的格子不参与统计。`md_map` 的矿种颜色为铜橙、铅紫、煤浅灰、砂浅黄、钛青、废料黄绿、钍粉，图例分列；两者配合比只看图猜矿更可靠。

**Triad 的矿位不是静态的**：该图没有固定 `genfilters`，加载时会套用默认矿生成滤镜，每次开新局的铜/铅/煤/钛等矿点都会重新分布（砂地等固定地形除外）。因此不要用一次扫描的坐标硬编码，应该每次开局/换局后读当前 `state.oreSummary`；旧坐标在新一局里消失是正常现象。

## 事件

扩展把桥接事件转成：

| 事件 | 触发 |
|---|---|
| `mindustry.wave` | 新一波开始，带波次与核心血量 |
| `mindustry.game_over` | 本局结束，带胜者 |
| `mindustry.world` | 地图加载（带地图名/尺寸） |
| `mindustry.state` | 进出主菜单等状态变化 |
| `mindustry.attention` | 核心血量低于 30%，或玩家单位死亡 |

原始事件 `move_arrived`、`target_lost`、`core_low`、`player_dead` 等仍可用 `md_wait.until` 等待。事件只在内存中保留最近 400 条，不写历史文件。

## 配置项（`worlds.mindustry.*`）

| 键 | 默认 | 说明 |
|---|---|---|
| `baseUrl` | 空 | 留空自动发现（端点文件 + 端口 8095–8104）；可填 `http://127.0.0.1:8095` |
| `pollSeconds` | 2 | 事件轮询间隔（1–30 秒） |
| `watch` | true | 是否主动把事件推给桌宠 |
| `timeoutMs` | 5000 | 单次 HTTP 超时（毫秒） |
| `maxChars` | 12000 | 单次工具回执上限（字符），超出时压缩列表/摘要 |

端口和端点：桥接只绑定 `127.0.0.1`，默认端口 **8095**，被占用时尝试 **8096–8104**；同时在 `%LOCALAPPDATA%\MindustryBridge\endpoints\mindustry-<pid>.json` 写端点文件。模组也支持 `MINDUSTRY_BRIDGE_PORT` 环境变量或 `-Dmindustry.bridge.port=<端口>` 覆盖起始端口。扩展扫描的端口范围是固定的 8095–8104，所以自定义端口时请同时在扩展配置里填写 `baseUrl`。

## 安全与边界

这一版是**本机自动化桥接**，不是远程服务：

- 服务**只绑定 `127.0.0.1`**，没有鉴权/令牌；**不要**把它暴露到公网、不要做端口转发或反向代理，也不要在共享/不可信网络上放开防火墙。
- 只面向**本地单机/主机**游戏。多人服务器里暂停由主机控制；模组会在 `Vars.net.active()` 时拒绝 `pause`/`resume`/`new_game`，并拒绝直接控制非本地玩家。
- **`new_game` 会覆盖当前局**；桌宠的环境提示词已要求先问过主人。请先保存进度。
- 移动/开火/采矿期间会临时锁住主人对玩家单位的键鼠移动输入；`stop` 或到达/目标丢失会释放。这是为了让模组能连续驱动玩家单位，不是全局键鼠锁定，UI 仍可操作。
- 只直接控制玩家单位；不提供批量 RTS 编队命令，也不读取/发送游戏账号、聊天或云端数据。
- 数据只在内存中：事件队列最多 400 条；没有把画面/局面写入磁盘的日志文件（Mindustry 自己的日志除外）。
- 模组需要重启游戏才会加载；Coopanion 扩展需要重启 Coopanion 才会加载。扩展在 Mindustry 未重启时显示未连接是正常的。

## 已知限制

- **平台**：Windows 10/11 桌面。没有 Android `dexed` jar，也没有 iOS 构建；扩展的 `package.json` 也声明 `os: ["win32"]`。Mindustry 的模组浏览器在手机上可能仍会显示这个 Java 模组，但无法运行/可能导入失败。
- **游戏版本**：联调过 Mindustry 160.8；其他 8.x/9.x 版本未验证。
- **范围**：只面向本地单机/主机，不支持远程多人服务器。
- **控制范围**：只直接控制玩家自己的单位，没有批量 RTS 编队命令。
- **建造完成不是强保证**：计划只有在单位处于 `buildRange`、核心有材料、建造模式开启时才会推进；单位离开范围不会自动走回来。`pause_build`/`resume_build` 用于手动搁置和恢复，`buildPlans` 中的 `inRange` / `waiting` / `progress` 可帮助判断卡住原因。
- **覆盖风险**：`new_game` 会覆盖当前局；移动/开火/采矿期间会临时屏蔽主人的键鼠移动输入。
- **依赖**：模组本身没有游戏内容；需要 Coopanion 和 `cortico-world-mindustry` 扩展，桌宠才能实际读取/操作游戏。单独在 Mindustry 里安装只会启动本机 HTTP 服务。
- **体积/历史**：事件只在内存中保留最近 400 条，不写历史文件；复杂地形下的寻路可能卡住。
- **收录延迟**：Mindustry 模组浏览器依赖 GitHub topic 和 release，由官方任务约每 2 小时刷新一次，不是实时上架。

## 故障排查

1. **Coopanion 显示未连接 / `md_diag` 找不到桥接**
   - 确认 Mindustry 已**完全重启**，并且 Mods 里启用了 **Mindustry Bridge**。
   - 访问 `http://127.0.0.1:8095/health`；不返回就看 8096–8104 哪个端口在跑，或把该地址填到 `worlds.mindustry.baseUrl`。
   - 检查 `%LOCALAPPDATA%\MindustryBridge\endpoints\` 有没有 `mindustry-*.json`。
   - 看 Mindustry 日志（`%APPDATA%\Mindustry\last_log.txt`）有没有 `mindustry-bridge` 启动/端口绑定错误。
   - 确认 Coopanion 已重启，World 页里 `worlds.mindustry.enabled` 为 true。
2. **端口 8095 被占用**
   - 模组会自动尝试 8096–8104；如果用了自定义端口，扩展配置里填 `baseUrl`。
3. **动作返回“当前没有可控的玩家单位”**
   - 游戏可能在主菜单、玩家未落地/已死亡，或当前不是本地玩家；先 `md_view` 看 `game.state` 和 `player`。
4. **`place` 失败**
   - 位置被占用、地形/核心范围/单位阻挡、或方块 id 不对；先 `md_tiles` 看地块，再用 `md_view` 确认资源。
5. **移动不生效 / 位置乱飘**
   - 游戏暂停、窗口失焦自动暂停、或目标不可达；先 `resume`，再 `md_view` 看 `game.state`。`stop` 释放控制后再重试。
6. **提示“多人联机时……”**
   - 暂停/开新局/直接控制只面向本地单机或本地主机；远程服务器请另行设计。
7. **改了扩展配置没生效**
   - 扩展配置是热读的；但如果改的是 Coopanion 的 `package.json`/扩展文件，需要重启 Coopanion。

## 构建模组

需要 JDK 17+ 和 Mindustry 的 jar。仓库不附带 jar 二进制；`mod/dist/` 被 `.gitignore` 忽略，GitHub Release 可以附上构建产物。

```powershell
cd mod
powershell -ExecutionPolicy Bypass -File .\build.ps1 `
  -MindustryJar "<Mindustry 安装目录>\Mindustry160.8.jar"
```

可选参数：`-JdkHome "<JDK 目录>"`（默认用 `JAVA_HOME` 或 PATH 里的 `javac`/`jar`）、`-Output "<输出 jar>"`。脚本会：

1. `javac --release 17 -encoding UTF-8 -cp <Mindustry jar>` 编译 `src/`；
2. 复制 `mod.hjson` 和 `LICENSE`；
3. 用 `jar` 打出 `mod/dist/mindustry-bridge.jar`。

不依赖 Gradle。手工命令见 [`mod/README.md`](mod/README.md)。

## 许可证

本项目以 **AGPL-3.0-or-later** 发布，全文见 [`LICENSE`](LICENSE)。选择理由：

- **Coopanion** 本身是 `AGPL-3.0-or-later`，本扩展作为其 World 扩展使用其接口；
- **Mindustry** 是 GPL-3.0；AGPLv3 与 GPLv3 兼容，使用 AGPL 可以同时满足两个方向的 copyleft 约束；
- 如果你只复用/修改本项目的一部分，请保留相同的许可证与版权声明。AGPL 要求通过网络向用户提供修改版时也要提供对应源码。

依赖/参考：

- [Mindustry](https://github.com/Anuken/Mindustry) — GPL-3.0，游戏本体，不随本仓库分发。
- [Coopanion](https://github.com/Pal-AI-Lab/Coopanion) — AGPL-3.0-or-later，宿主应用，不随本仓库分发。
- [PwA / cortico-world-pwa](https://github.com/BigFatFish4Wm/PwA) — MIT；本项目的 World 扩展结构（工具/事件/轮询 Mod 接口）参考了它的写法，但没有复制其代码或资源。
- 详见 [`THIRD_PARTY_NOTICES.md`](THIRD_PARTY_NOTICES.md)。

## 相关文件

- [`mod/README.md`](mod/README.md)：模组细节、HTTP API、线程模型。
- [`extension/README.md`](extension/README.md)：扩展安装/配置/工具细节。
- [`CHANGELOG.md`](CHANGELOG.md)：版本记录。
- [`scripts/install-extension.ps1`](scripts/install-extension.ps1)：本地扩展安装脚本。

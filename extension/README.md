# cortico-world-mindustry（Coopanion World 扩展）

把游戏内 [Mindustry Bridge 模组](https://github.com/llstarr/mindustry-fatfish-bridge/tree/main/mod) 的本机 HTTP JSON 接口翻成 Coopanion 桌宠可调用的 `md_*` 工具和事件。

- 依赖：Coopanion **0.2.28**（World API 6）已联调；其他兼容 API 6 的版本未验证。
- 平台：Windows 10/11 x64；扩展的 `package.json` 声明 `os: ["win32"]`。
- 游戏：Mindustry Desktop **v8 build 160.8**（需先安装并加载 `mindustry-bridge.jar`）。
- 无 npm 依赖，直接使用 Coopanion 自带的 Node。
- 许可证：[AGPL-3.0-or-later](LICENSE)；配置项在 `worlds.mindustry.*`。
- 环境提示词：`ENV_PROMPT.md` 由 World 的 `envPrompt` 注入，除工具用法外还包含 Mindustry 160.8 的开局玩法指南（Triad 初始资源/波次、基础配方、科技解锁限制和基本打法）。

## 安装

> 发布到 npm 后，可在 Coopanion 扩展页搜索 `cortico-world-mindustry`（或 Mindustry）安装，或执行 `npm i cortico-world-mindustry`。下面是本地/仓库安装方式。

### 方式一：脚本

```powershell
powershell -ExecutionPolicy Bypass -File ..\scripts\install-extension.ps1 `
  -ExtensionsDir "<Coopanion 安装目录>\data\extensions"
```

脚本做三件事：复制本目录到 `<ExtensionsDir>\local\cortico-world-mindustry`；把
`"cortico-world-mindustry": "file:local/cortico-world-mindustry"` 登记到
`<ExtensionsDir>\package.json` 的 `dependencies`；建立
`<ExtensionsDir>\node_modules\cortico-world-mindustry` 的目录链接。它不修改 Coopanion 的运行配置。

### 方式二：手动

1. 复制本目录到 `<Coopanion 安装目录>\data\extensions\local\cortico-world-mindustry`。
2. 编辑 `<Coopanion 安装目录>\data\extensions\package.json`，在 `dependencies` 中加：

   ```json
   "cortico-world-mindustry": "file:local/cortico-world-mindustry"
   ```

3. 建立链接（Windows PowerShell）：

   ```powershell
   New-Item -ItemType Junction `
     -Path "<Coopanion 安装目录>\data\extensions\node_modules\cortico-world-mindustry" `
     -Target "<Coopanion 安装目录>\data\extensions\local\cortico-world-mindustry"
   ```

   或者用该目录可用的 pnpm 执行 `pnpm install`（按 `file:local/...` 解析）。

4. **完全重启 Coopanion**。
5. 在 World / 扩展页启用 **Mindustry（桥接）**（`worlds.mindustry.enabled = true`）。
6. 在「Mindustry（桥接）」页确认「桥接连接」为已连接；连接不上时先让桌宠调 `md_diag`。

Windows 的 Program Files 目录可能需要管理员权限；没有权限时可以先复制到可写目录再让管理员合并。扩展文件变更后需要重启 Coopanion 才会加载新版本（World 不热加载）。

## 工具

| 工具 | 参数 | 作用 |
|---|---|---|
| `md_view` | `full?: boolean`、`detailed?: boolean` | 读局面；默认列表截断到 24 条，`full=true` 取完整列表；`detailed=true` 给建筑 items/liquids/power/运行状态/缺料/弹药（buildings 最多 64 条） |
| `md_act` | `action` + 参数 | 执行一个动作，返回动作结果与最新局面 |
| `md_wait` | `seconds?: 1–20`、`until?: string` | 等一个游戏事件；`until` 可为 `wave`/`game_over`/`world_load`/`core_low`/`player_dead`/`state`/`move_arrived`/`target_lost`/`any` |
| `md_tiles` | `cx?`、`cy?`、`r?: 1–16` | 读局部地块；含 `ore` 字段和建筑 `rotation`/`rotatable` |
| `md_block` | `name?` 或 `tx?`/`ty?` | 查询单个方块/建筑的详情定义：介绍、成本、耗电/发电（每秒）、配方、燃料、弹药、射程、尺寸、钻头、维修等；`name` 用方块 id |
| `md_map` | `cx?`、`cy?`、`r?`、`scale?: 1–8` | 返回当前地图的 PNG 缩略图；有坐标刻度和分矿种图例；默认全图 4px/格 |
| `md_maps` | 无 | 列出地图与模式 |
| `md_diag` | 无 | 连接诊断（端口、`/health`、配置） |

### `md_act` 动作

| `action` | 参数 | 说明 |
|---|---|---|
| `move` | `x`,`y` 或 `tx`,`ty` | 移动玩家单位；到达时推 `move_arrived`；AI 命令期间镜头跟随单位 |
| `stop` | 无 | 停止移动/开火/采矿并释放输入锁；不会清空或暂停建造计划 |
| `shoot` | `target`（敌方单位 id）或 `x`,`y`/`tx`,`ty`；`on?: boolean` | 瞄准并开火；无武器单位会报错；`on:false` 停火 |
| `mine` | `tx`,`ty` | 开采地块 |
| `place` | `block`,`tx`,`ty`；`rotation?: 0–3`（0右/1上/2左/3下）；`instant?: boolean` | 放置方块；非 instant 进入 `unit.plans` 队列；`instant` 跳过施工 |
| `break` | `tx`,`ty`；`instant?: boolean` | 拆除方块；非 instant 把真实拆除 `BuildPlan` 加入单位队列并在范围内执行；`instant` 直接完成 |
| `pause_build` | 可选 `id` 或 `tx`,`ty` | 暂停指定计划；省略 id/tx/ty 则暂停全部计划（移出 `unit.plans`，半成品保留） |
| `resume_build` | `id` 或 `tx`,`ty` | 恢复指定半成品；需要单位在建造范围内；恢复的计划放到队列最前 |
| `cancel_build` | `id` 或 `tx`,`ty` | 取消指定计划；若该格有半成品也移除（已投入材料不退回） |
| `research` | `name`（方块/科技 id） | 战役中研究科技树节点；一次备齐剩余材料，不足不扣料并返回 `missing` |
| `pause` / `resume` | 无 | 暂停/继续游戏时间；不控制建造队列；多人联机时拒绝 |
| `wave` | 无 | 手动触发下一波 |
| `new_game` | `map`；`mode?: survival / sandbox / attack` | 开新局；**覆盖当前局** |

`x`/`y` 是世界坐标，`tx`/`ty` 是地块坐标（1 格 = 8 世界单位）。完整说明与参数示例见[根目录 README](https://github.com/llstarr/mindustry-fatfish-bridge/blob/main/README.md)。

`md_view` 的 `state.buildPlans` 会列出未完成计划：`id`、`block`、`tx/ty`、`rotation`/`rotatable`、`state`（queued/building/paused/orphaned）、`paused`、`inQueue`、`resumable`、`progress`、`inRange`、`waiting`、`missing`，有半成品时带 `health/maxHealth`。`missing` 是 `[{item,need,have}]`，列出按当前进度估算还缺的核心材料；`waiting:true` 表示缺料（或无核心），计划会保留等待。暂停/失效的计划可用 `resume_build` 恢复，`id` 格式是 `build-<tx>-<ty>`；挂着的计划可用 `cancel_build` 清理。非 instant `break` 也用真实拆除 `BuildPlan`（需要单位在 `buildRange` 内），不再只是直接 `Call.beginBreak`。

`md_view detailed=true`（桥接 `/state?detailed=1`）时，附近建筑才有详情：`items`/`itemTotal`/`itemCapacity`、`liquids`/`liquidTotal`/`liquidCapacity`、`enabled`/`status`/`working`/`efficiency`/`progress`/`warmup`、炮台 `shooting`/`ammo`/`ammoTotal`/`maxAmmo`、`missing`、`power`（`status`/`grid`/`use`/`usePerSecond`/`production`/`productionPerSecond`/`maxProduction`/`maxProductionPerSecond`/电池 `storage`）。顶层 `powerGrids[]` 给每个电网的 `producedPerSecond`（仅发电机）、`neededPerSecond`、`availablePerSecond`（含电池放电，由 produced/needed/satisfaction 推导）、`batteryUsedPerSecond`、`balancePerSecond`（60 采样窗口均值）、`satisfaction`、`stored`/`capacity` 和数量统计；`batteryUsedPerSecond` 不会超过 `neededPerSecond`，`satisfaction` 会计入电池，`balancePerSecond` 是窗口均值而非瞬时值。默认不返回这些字段。`rotatable:false` 的方块（气动钻、石墨压机、燃烧发电机等）在 160.8 中本身不可旋转，`rotation:0` 是正常的；`rotationRole:"internal-routing"` 的 `overflow-gate` 例外，它的 rotation 是内部路由位，不是玩家朝向。2×2 方块的 `tx,ty` 是左下角锚点。

`md_block name=<id>`（或 `tx,ty`）会把桥接 `/block` 的内容定义转成 JSON：`name`/`description`/`details`、`requirements`、`power.usePerSecond`/`productionPerSecond`、`recipe`、`fuels`、`turret.ammo`、`range`/`rangeTiles`、`size`、`drill`、`repair` 等。例如 `mender` 18/s、`combustion-generator` 60/s、`laser-drill` 66/s（`use=1.1`）。

`state.research` 在战役中列出 `researchable`（名称、类型、剩余 cost、缺料 missing、是否 ready）和 `unlocked`，以及 `researchableCount`/`unlockedCount`；非战役时 `allUnlocked:true`、`researchable:[]`。`md_act research name=<id>` 使用 160.8 的 `TechTree` 节点要求、核心材料、前置节点/目标和 `unlock()`/`save()` 逻辑；这是一次性完整研究，不足时不会消耗材料。

`state.oreSummary` 给出扫描全图后每种矿（floor/overlay 的 itemDrop）**最近一片**的摘要：`centerX/centerY/centerSource`，以及 `items[]` 的 `item`、`nearestX/nearestY`、`distance`、`x1/y1/x2/y2`（包围盒）、`tiles`、`patchCount`。它只跳过已有建筑的格子；`md_map` 的矿色：铜橙、铅紫、煤浅灰、砂浅黄、钛青、废料黄绿、钍粉，图例已分列。

Triad 的矿位每次新开局会由默认矿生成滤镜重新分布，不要硬编码旧坐标；以当前 `state.oreSummary` 为准。`md_tiles` 的 `ore` 字段（以及 `floor`/`overlay`）可复核，矿格的 `block` 通常仍是 `air`。

## 事件

扩展把模组事件转成：

- `mindustry.wave`：新波次（带波次、核心血量）
- `mindustry.game_over`：本局结束
- `mindustry.world`：地图加载
- `mindustry.state`：进出主菜单
- `mindustry.attention`：核心血量低于 30% 或玩家单位死亡

`move_arrived`、`target_lost` 等可通过 `md_wait` 等待，不一定推成独立事件。

## 配置

| 键 | 默认 | 说明 |
|---|---|---|
| `worlds.mindustry.baseUrl` | 空 | 留空自动发现；可填 `http://127.0.0.1:8095` |
| `worlds.mindustry.pollSeconds` | 2 | 事件轮询间隔 1–30 秒 |
| `worlds.mindustry.watch` | true | 是否主动推送事件 |
| `worlds.mindustry.timeoutMs` | 5000 | HTTP 超时 |
| `worlds.mindustry.maxChars` | 12000 | 单次回执上限 |

端口：模组默认 8095，占用时 8096–8104；扩展自动发现端点文件并扫描 8095–8104。使用自定义端口时请填 `baseUrl`。

## 故障排查

- **未连接**：Mindustry 是否完全重启并在 Mods 里启用了 Mindustry Bridge？访问 `<base>/health` 看 8095–8104；看 `%LOCALAPPDATA%\MindustryBridge\endpoints\`；让桌宠跑 `md_diag`。
- **工具不存在**：Coopanion 是否重启？World 是否启用（`worlds.mindustry.enabled`）？
- **动作失败**：先 `md_view` 看 `game.state`、`player`；`place`/`break` 先 `md_tiles` 看地块；游戏暂停或窗口失焦自动暂停时先 `resume`。
- **改了文件没生效**：扩展/模组代码需要重启对应进程；配置项是热读的。
- **Coopanion 升级后目录变化**：以当前版本文档/扩展页为准；本说明按 0.2.28 编写。

## 安全

- 只连接 `127.0.0.1` 的桥接，不要暴露公网。
- 只面向本地单机/主机；`new_game` 会覆盖当前局，调用前先问主人/保存。
- 移动/开火/采矿期间会临时屏蔽主人对玩家单位的键鼠移动输入；`stop` 释放。
- 完整安全说明见[根目录 README](https://github.com/llstarr/mindustry-fatfish-bridge/blob/main/README.md#安全与边界)。

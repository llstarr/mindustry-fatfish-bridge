# Mindustry Bridge（游戏内模组）

给 Coopanion 的 [`cortico-world-mindustry`](../extension/) World 扩展用的 Java 模组。它在游戏进程内启动一个只绑定 `127.0.0.1` 的 HTTP JSON 服务，让桌宠可以读取本地单机 Mindustry 局面并控制玩家单位。

- 测试版本：Mindustry Desktop **v8 build 160.8**（Windows 10/11 x64）
- 平台限制：仅支持 Windows 桌面；不提供 Android `dexed` jar 或 iOS 构建
- 编译目标：Java 17 字节码；游戏自身当前运行在 Java 25
- 许可证：[AGPL-3.0-or-later](../LICENSE)

## 安装

1. 编译或从 GitHub Release 取得 `mindustry-bridge.jar`。
2. 放进 Mindustry 用户数据目录的 `mods`：

   ```
   %APPDATA%\Mindustry\mods\mindustry-bridge.jar
   ```

   （自定义数据目录则放到 `<Mindustry 数据目录>\mods`。）
3. **完全重启 Mindustry**。
4. 在游戏内 Mods 列表确认 **Mindustry Bridge** 已启用。
5. 打开 `http://127.0.0.1:8095/health`，返回 `"service":"mindustry-bridge"` 即成功。8095 被占用时会自动尝试 8096–8104。

模组默认只绑定 `127.0.0.1`，没有鉴权。**不要做端口转发、反向代理或暴露到公网。**

## Mindustry 模组浏览器

官方 [Anuken/MindustryMods](https://github.com/Anuken/MindustryMods) 是每 2 小时自动生成的列表，**不要提交 PR**。本模组按其规则发布：

- GitHub 仓库需要 `mindustry-mod` topic（不要用 `mindustry-mod-v6/v7`）；
- 根目录有有效的 `mod.hjson`（本仓库）；
- Java 模组需要 GitHub Release 里有一个 `.jar` 附件；
- 建议 Release 标题以 `[v160]` 结尾，匹配 160.x；没有匹配标签时游戏回退到最新 Release；
- 发新 Release 时同步提高 `mod.hjson` 的 semver `version`。

当前 `mod.hjson` 已包含 `repo: "llstarr/mindustry-fatfish-bridge"`。完整条件与上线步骤见根目录 [README](../README.md#mindustry-模组浏览器收录)。

## 构建

只需要 JDK 17+ 和 Mindustry 的 jar，不依赖 Gradle。在 `mod/` 目录：

```powershell
.\build.ps1 -MindustryJar "<Mindustry 安装目录>\Mindustry160.8.jar"
```

可选参数：`-JdkHome "<JDK 目录>"`、`-Output "<输出 jar>"`、环境变量 `MINDUSTRY_JAR`。输出默认是 `dist/mindustry-bridge.jar`（已被 `.gitignore` 忽略，不随仓库提交；可附在 GitHub Release）。

手工等价命令：

```powershell
$src = Get-ChildItem .\src -Recurse -File -Filter *.java | ForEach-Object FullName
New-Item -ItemType Directory -Force .\build | Out-Null
javac --release 17 -encoding UTF-8 -cp "<Mindustry jar>" -d .\build @src
Copy-Item .\mod.hjson .\build\mod.hjson -Force
Copy-Item .\LICENSE .\build\LICENSE -Force
jar --create --file .\dist\mindustry-bridge.jar -C .\build .
```

`mod.hjson` 的关键字段：`name`、`displayName`、`author`、`description`、`version: "1.0.0"`、`minGameVersion: "160"`、`main`（Java 主类）、`repo`（`llstarr/mindustry-fatfish-bridge`）、`java: true`、`hidden: false`。

## HTTP API

默认端口 8095，顺延到 8104。启动时还会写 `%LOCALAPPDATA%\MindustryBridge\endpoints\mindustry-<pid>.json`，扩展会读这个文件并扫描 8095–8104。

| 方法 | 路径 | 说明 |
|---|---|---|
| GET | `/health` | 服务、PID、端口、角色、游戏状态、波次、地图、事件游标 |
| GET | `/state` | 完整局面快照；`?detailed=1` 给附近建筑附加 items/liquids/power/运行状态/缺料/弹药详情 |
| GET | `/events?since=<seq>` | 最近事件（保留最近 400 条） |
| POST | `/act` | 执行一个动作 |
| GET | `/maps` | 地图列表及可用模式 |
| GET | `/tiles?cx=&cy=&r=` | 局部地块，`r` 最大 16；返回 `block`/`floor`/`overlay`/`ore`/`team`/`rotatable`，有建筑时带 `rotation` |
| GET | `/block?name=<id>` 或 `/block?tx=&ty=` | 单个方块/建筑的内容定义（类似游戏内详情面板）：介绍、成本、耗电/发电、配方/燃料、弹药、射程、尺寸、钻头、维修等 |
| GET | `/map.png?cx=&cy=&r=&scale=` | 整张地图/局部 PNG 缩略图；`r` 半径（地块），`scale` 1–8 像素/格，默认全图 4px/格；带坐标刻度和图例 |

`/act` 请求体是 JSON，例如：

```json
{"action":"move","tx":40,"ty":60}
{"action":"shoot","target":77}
{"action":"place","block":"duo","tx":42,"ty":42,"rotation":0}
{"action":"break","tx":42,"ty":42}
{"action":"pause"}
{"action":"new_game","map":"Ground Zero","mode":"survival"}
```

动作：`move`、`stop`、`shoot`、`mine`、`place`、`break`、`pause_build`、`resume_build`、`cancel_build`、`research`、`pause`、`resume`、`wave`、`new_game`。`/act` 始终返回 JSON；失败时 `ok:false` 且带 `error`，并附带执行后的 `state`。

`pause_build` 不带 `id`/`tx,ty` 时暂停全部建造计划；带目标时只暂停指定计划。它把 `BuildPlan` 从 `unit.plans` 移出并暂存，世界里的 ConstructBuild 半成品和进度保留。`resume_build` 按 `id`（`build-<tx>-<ty>`）或 `tx,ty` 重新加入队列最前；单位必须在 `buildRange` 内。`cancel_build` 按 `id` 或 `tx,ty` 移除计划；若该格有 ConstructBuild 半成品会直接移除（已投入材料不退回）。`stop` 只停移动/开火/采矿，不清空建造计划；`move`/`shoot`/`mine` 也不会清空已排队计划。材料不足时 BuilderComp 保留计划并等待；state 的 `waiting` 和 `missing` 会标出。

`place` 的 `rotation` 与游戏一致：**0=右、1=上、2=左、3=下**（`ty` 增大为北/上）；`BuildPlan` 按 `block.planRotation` 处理。`/tiles` 现在有 `ore` 字段（矿是 floor/overlay，`block` 多为 `air`）、`rotatable` 和建筑的 `rotation`。不是所有方块都可旋转：`pneumatic-drill`、`graphite-press`、`combustion-generator` 等 `rotate=false`，`rotation` 会锁定为 0（`rotatable:false`）；`conveyor`、`duo`/`lancer`、`conduit` 等才可旋转。2×2 方块的 `tx,ty` 是左下角/锚点格。核心只接收物品，不会主动向传送带吐料；要从核心取料需要 `unloader`（或直接用钻头/工厂供料）。

非 instant 的 `place` 会把 `BuildPlan` 加入玩家单位的建造队列，由 `BuilderComp` 在单位进入建造范围、有核心和资源后调用 `Call.beginPlace` 并施工。目标超出单位 `buildRange` 时会直接失败；`place` 前会停止当前移动/采矿/开火并重新打开建造模式。`instant` 直接调用 `Call.constructFinish`，但仍使用 `block.planRotation(rotation)`，不会给不可旋转方块伪造朝向。

非 instant 的 `break` 现在把真实拆除 `BuildPlan` 加入 `unit.plans`，由 `BuilderComp` 调用 `Call.beginBreak` 并让单位动手（之前直接 `Call.beginBreak`，单位没有计划，一直不干活）。目标需在 `buildRange` 内；`instant:true` 仍直接完成。

`place` 只接受玩家建造栏中的合法方块：`placeablePlayer`、可见、有分类、适用于当前环境；内部/占位方块（如 `build1`、`build2`、`air`）会被拒绝。战役模式要求 `block.unlockedNowHost()`（科技树已研究），沙盒/自定义游戏按游戏建造菜单的解锁规则处理。

`shoot` 会逐帧设置 `unit.aim()`、`unit.controlWeapons(true, shooting)`，并在单位 `faceTarget` 时调用 `unit.lookAt()` 转向目标。`alpha`/`gamma` 这类核心单位的武器朝正前方发射，如果只调用 `aim` 而不让单位转身，即使 `unit.shooting=true` 也不会开火。目标仍需在武器的实际射程内；超出射程时单位会继续瞄准/转向，但不会造成伤害。无武器单位调用 `shoot` 会直接返回错误（不会误报 `ok`）。

`research` 只在战役有效：按 `state.rules.planet.techTree` 找 content id，检查父节点和 `objectives`，按 `requirements`/`finishedRequirements` 计算剩余材料；只有核心一次备齐才扣料并 `unlock()`/`save()`，否则不扣料并返回 `missing`。非战役返回“不需要研究”。`/map.png` 由 `MapRenderer` 在游戏主线程渲染 PNG，含坐标刻度、图例和地形/矿石/建筑/单位颜色。

### `/state` 快照

包含：

- `game`：`state`（`menu`/`paused`/`playing`）、`wave`、`waveTime`（秒）、`enemies`、`map`、地图宽高、`gameOver`、`won`、`tick`
- `rules`：`waves`、`waveTimer`、`waveSpacing`、`winWave`、`instantBuild`、`pauseDisabled`、`unitCap`、`defaultTeam`、`waveTeam` 等
- `player`：名字、队伍、`dead`、`unit`（id/type/位置/血量/是否在开火/是否在开采）、`isBuilder`
- `core` / `resources`：主核心血量与库存（`copper`、`lead` 等）
- `cores`、`units`、`enemies`、`buildings`：最多 64 条列表（`cores` 16 条）；建筑只列玩家/核心 900 世界单位内的非核心建筑。计划/施工中的 `ConstructBuild` 会在 `buildings` 里显示目标方块的 `block` 名称，并带 `planned: true`、`constructing`/`deconstructing`、`progress`，不把内部 `build1` 当成真建筑；`/tiles` 同样带这些字段
- `buildPlans`：所有未完成建造计划（最多 64 条）和 `buildPlanCount`。字段：`id`、`block`、`tx`/`ty`、`rotation`/`rotatable`、`state`（`queued`/`building`/`paused`/`orphaned`）、`paused`、`inQueue`、`resumable`、`progress`、`inRange`、`waiting`、`missing`；有半成品时带 `health`/`maxHealth`。`missing` 是 `[{item,need,have}]`，按当前进度估算还缺的核心材料；`waiting:true` 表示有缺料（或无核心）。`orphaned` 是桥接/游戏重启后仍存在、但没有活动 `BuildPlan` 的半成品，可用 `resume_build` 恢复，或用 `cancel_build` 移除
- `research`：`campaign`、`planet`、`allUnlocked`；战役中给 `researchable`（`name`、`type`、`cost`、`missing`、`ready`）、`unlocked`、对应计数；各列表最多 64 条
- `oreSummary`：`centerX`/`centerY`/`centerSource`；`items[]` 按矿种给最近矿片的 `nearestX`/`nearestY`、`distance`、`x1/y1/x2/y2`、`tiles` 和全图 `patchCount`。矿片按同种 floor/overlay `itemDrop` 的 8 邻接连通扫描，忽略被建筑占据的格子。Triad 的矿位随每次加载由默认矿生成滤镜重新分布，应以当前局的这个字段为准
- `unitCount`、`enemyCount`、`buildingCount`、`coreCount`、`nearbyRadius`
- **仅 `?detailed=1`**：`buildings[]` 额外带 `items`/`itemTotal`/`itemCapacity`、`liquids`/`liquidTotal`/`liquidCapacity`、`enabled`、`status`、`working`、`efficiency`、`progress`、`warmup`、炮台 `shooting`/`ammo`/`ammoTotal`/`maxAmmo`、`missing`、`power`（`status`、`grid`、`use`/`usePerSecond`、`production`/`productionPerSecond`、`maxProduction`/`maxProductionPerSecond`、电池 `storage`），以及顶层 `powerGrids[]`（`producedPerSecond` 仅发电机、`neededPerSecond`、`availablePerSecond` 含电池放电、`batteryUsedPerSecond`、`balancePerSecond` 为 60 采样窗口均值、`satisfaction`、`stored`/`capacity`、producer/consumer/battery 数）。`availablePerSecond` 由 produced/needed 与 `satisfaction` 推导（不再直接转换逐帧的 `getLastPowerProduced()`），`batteryUsedPerSecond` 不会超过 `neededPerSecond`；`satisfaction` 会计入电池放电；`balancePerSecond` 不是瞬时值。空 items/liquids 不输出。`rotatable` 标记方块是否可旋转；`pneumatic-drill`/`graphite-press`/`combustion-generator` 等为 false，rotation 正常锁定 0。`rotationRole` 区分玩家朝向（`player`）、锁死（`fixed`）和内部路由位（`internal-routing`）；`overflow-gate` 的 rotation 属于后者，会自己翻转。发电机工作看 `working` 与 `power.productionPerSecond`（沙盒 `power-source` 的 `status` 可能仍是 `noInput`）。`/tiles` 和 `buildPlans` 也带 `rotatable`。根对象始终带 `detailed` 布尔标记。

关联接口（已放置建筑的实际状态）：

- `GET /state?detailed=1`：`buildings[]` 的 items/liquids/power/运行状态/缺料/炮台弹药，以及顶层 `powerGrids[]`；默认 `/state` 仍精简。
- `GET /block?name=<id>`（或 `tx=&ty=`）：读方块/建筑**内容定义**，类似游戏内详情面板。返回 `id`、`name`、`description`、`details`、`category`、`size`、`health`、`armor`、`requirements`、`buildTimeTicks`/`buildTimeSeconds`、`power`（`use`/`usePerSecond`、`production`/`productionPerSecond`、电池 `capacity`/`buffered`）、`recipe`（`craftTime`、`inputs`/`outputs`）、`fuels`、`turret`（`maxAmmo`/`ammo` 等）、`range`/`rangeTiles`、`drill`、`repair` 等；没有的字段会省略。

事件类型：`wave`、`game_over`、`world_load`、`state`（只记录进出主菜单）、`core_low`、`player_dead`、`move_arrived`、`target_lost`、`mine_done`。

## 线程模型

- HTTP 线程只收发 JSON，不直接碰 `Vars`。
- 所有 `Vars.state` / `Vars.world` / `Vars.player` 和 `Call.*` 调用都通过 `Core.app.post` 排到游戏主线程；HTTP 线程等待结果。
- 移动/开火/采矿需要逐帧驱动：模组向 `Vars.control.input.inputLocks` 加一个锁，防止 `DesktopInput` 每帧用键鼠输入覆盖；`stop` 或到达/目标丢失时释放。锁只屏蔽玩家单位的移动输入，不是全局键鼠锁定。
- `DesktopInput` 的镜头跟随逻辑和玩家移动在同一段 `!locked` 分支里，因此输入锁会顺带停止镜头跟随；`onUpdate` 在 `botControl` 时用相同的 `smoothcamera` 速度把 `Core.camera.position` lerp 到玩家单位，保证 AI 移动/开火/采矿时镜头跟着走。
- 事件队列用锁保护；`/events` 不需要主线程。切窗口触发的背景暂停/继续不会推送事件，避免刷屏。
- `/map.png` 的渲染也通过 `Core.app.post` 在主线程执行（读取 `Vars.world` 并写 PNG），并把 AWT 渲染/PNG 编码放在同一次主线程任务里。
- 开局瞬间玩家尚未落地时不会误报 `player_dead`；只有玩家实际活过再死亡才推。

## 安全/范围

- 只绑定 `127.0.0.1`，没有鉴权；不要暴露到公网。
- 只面向本地单机/主机。`Vars.net.active()` 时拒绝暂停/继续/开新局；远程服务器不作为目标。
- `new_game` 会覆盖当前局；调用前先保存/确认。
- 第一版只直接控制本地玩家自己的单位，不提供批量 RTS 编队命令。
- 没有历史记录文件；事件只在内存里保留最近 400 条。
- `minGameVersion: "160"`，实际联调版本是 160.8；其他版本需自行验证。

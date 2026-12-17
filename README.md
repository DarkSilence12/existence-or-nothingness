# Existence or Nothingness · 无视鬼 / 无闻鬼 / 无念鬼 / 无形鬼 / 无我鬼

> 神秘复苏（smfs）附属模组 · Fabric 1.20.1
> 作者 **长河** · 协议 **源代码 MIT / 美术与内容资产 All Rights Reserved（保留所有权利）**

- modId: `existence_or_nothingness`　包名: `he`　命令: `/changhe`

| 鬼 | 鬼域 | 数量级 | 说明 |
| --- | --- | --- | --- |
| 无视鬼 | 有 | 1500 / 20 / 5 / 0.1 | 本文主线：失明 / 感受 / 鬼域透视 |
| 无闻鬼 | 有 | 1000 / 50 / 15 / 0.1 | 断听 / 感受，详见 [docs/无闻鬼.md](docs/无闻鬼.md) |
| 无念鬼 | **无** | 2800 / 100 / 50 / 0.3 | 断念 / 沉寂 / 操作失灵，详见 [docs/无念鬼.md](docs/无念鬼.md) |
| 无形鬼 | **无** | 3800 / 150 / 200 / 0.4 | 放逐 / 抹除 / 身形渐失；**被沉寂后技能依旧可用**，详见 [docs/无形鬼.md](docs/无形鬼.md) |
| 无我鬼 | **无** | 3200 / 120 / 100 / 0.5 | 抹除意识 / 失我 / 丢失自我；自我值归零 -> 铃救或永久死档，详见 [docs/无我鬼.md](docs/无我鬼.md) |

---

## 一、无视鬼的驾驭物

| 项 | 值 |
| --- | --- |
| 物品 ID | `existence_or_nothingness:wushi_ghost` |
| 名称 | 无视鬼（金色，`§6`） |
| 用法 | **右键直接驾驭无视鬼**，无需任何前置 |
| 获取 | **没有合成配方**，只通过 `/changhe eye` 或创造栏获取 |
| 图标 | `textures/item/wushi_ghost.png`（16×16 骷髅） |

命名与 tooltip **完全沿用本体的鬼眼物品格式**（对照 `TaitouGhostItem` / `taitou_ghost`）：

- 物品 ID = 鬼类型 = 实体 ID = `wushi_ghost`，三者在不同注册表，互不冲突；
- 名称 key `item.existence_or_nothingness.wushi_ghost`，金色「无视鬼」；
- tooltip 用本体同一套模板：**来源 / 描述 / 类型 / 五项属性 / 右键开始驾驭**，
  其中属性五行直接复用本体共享 key `item.smfs.ghost_eye.*`，数值取自基类字段；
- 驾驭成功 / 槽位已满的提示文本也按本体格式（「无视鬼驾驭成功」/「槽位已满，无法绑定更多」）。

绑定流程由本体的 `BaseGhostEyeItem#use()` 完成：检查是否已驾驭同种鬼 → 找空驾驭槽 →
写槽位数据 → 弹能力窗 → 应用属性加成。本物品**不覆写 `use()`**，也不依赖任何其它自定义物品。

### 获取方式

**不做合成**：本模组的所有驾驭物（无视 / 无闻 / 无念 / 无形 / 无我）都没有配方，
铃铛也没有配方；它们只通过各自命令或创造栏获取。

### ⚠️ 一个必须继承基类的硬约束

`BaseGhostEyeItem` 是要继承的，这不是设计选择：

```
TameableItemAPI#getGhostType(ItemStack)
  → 只有 item instanceof BaseGhostEyeItem 才返回真实鬼类型
  → 否则退化成 item.toString()，驾驭槽里的鬼类型就是错的
```

所以「能被驾驭槽正确识别」的物品只能是它的子类。其余部分本物品完全自包含。

---

## 二、无视鬼设定

| 项目 | 内容 |
| --- | --- |
| 鬼域 | 有（不可飞行） |
| 强度 / 力量 / 抗性 / 复苏因子 | 1500 / 20 / 5 / 0.1 |
| 袭击 | 一切**有视力**的生物 |
| 免受袭击 | 视力损失到 10 级后，就无法被无视鬼攻击（`SenseState#hasVision` 唯一判定出口） |
| 驾驭副作用 | 复苏越深视力越差，最终全盲（`wushi_blindness`，被动与失明技能共用一条，10 级） |

## 三、技能（顺序 = 本体键位顺序）

| 键 | 本体键名 | 技能 | 等级 | 类型 |
| --- | --- | --- | --- | --- |
| **K** | 打开/关闭鬼域 | 鬼域 | — | 开关（本体 `GhostDomainExtension`，不要求主鬼） |
| **J** | 触发袭击 | 袭击 | — | 准星目标 100% 灵异攻击倍率的灵异伤害（面板 × 倍率），CD 1 秒，报出实际伤害 |
| **V** | 鬼域：技能一 | 失明 | 7 | 切换，域内生物每 3 秒 +1 级，30 秒满 10 级 |
| **G** | 鬼域：技能二 | 感受 | 8 | 一次性，20 秒冷却，世界黑白化 10 秒 |
| **N** | 鬼域：技能三 | ？？？ | 10 | 预留，未觉醒 |
| — | — | 鬼域透视 | 4 | **被动**：张开鬼域即给域内生物挂发光轮廓 |

J/V/G/N 通过本体的 `GhostSkillSystem.registerXSkillHandler(ghostType, Runnable)` 接管；
K 通过本体 `GhostDomainManager#registerGhostDomainExtension` 接管，
**不要求无视鬼是主鬼**。等级读 `GhostAPI#getGhostTypeLevel`。

三只鬼的 J 命中表现统一：黑色 `SQUID_INK` 粒子 +
主包 `ENTITY_EVOKER_CAST_SPELL` 音效（`AttackFX`）。

- **袭击涨复苏值**：每次 J 命中后走本体 `PlayerEvents#balanceRevivalDegree` ——
  被驱动的那只鬼（主鬼）**+20**、其它鬼 **-8**，满值照本体规则触发自我处决。
  本体内置鬼的 J 由本体包体自己调这条；我们的 J 是自定义处理器，1.12.20 起补上。

- **鬼域**：直接给玩家挂本体的 `smfs:black_ghost_domain`（黑雾 + 鬼域等级）。
  1.11 起**鬼域等级固定**：只有无闻 / 只有无视 = 第 2 层（半径 96），两只都驾驭 = 第 4 层
  （半径 160）；同一个数字写进鬼域附属，guiyu 的球和本体黑域一样大。
  本体的内置 `toggleGhostDomain` 里硬编码了内置鬼判断，附属鬼进不去；
  所以注册 `GhostDomainExtension`，主鬼是本体鬼域鬼时让本体先处理，
  其余情况由本扩展开关，不会再出现「本体开一个、附属再开一个」。
  同时挂 `black_ghost_domain_target`，为的是跳过本体黑域自带的**夜视**
  （否则张域反而看得更清楚）。
- **失明**（`wushi_blindness`，10 级）：域内所有生物（含自己）每秒刷新，
  每 3 秒 +1 级，30 秒叠满；<b>不再随开域自动展开</b>，要按 V。
  被动副作用和技能共用这一条 buff，等级取更高者；生物侧写原版失明让 AI 丢目标。
  **无念鬼每 5 级压 1 级被动视力损失**（最多 2 级）：无视 10 + 无念 10 → 被动 8 级。
  `/changhe blind whitelist add|remove|list` 维护白名单，名单内玩家不吃这个效果。
- **鬼域透视**：给域内生物挂原版 `glowing`。黑幕画在 `WorldRenderEvents.END`，
  而发光描边是 `GameRenderer` 在世界渲染之后才叠上去的 ——
  **所以完全失明时依然看得见生物的发光轮廓**。
- **感受**：真去色。自写后处理链 `eon_desaturate`（`assets/minecraft/shaders/program/`），
  在世界渲染完、HUD 之前套一层灰度后处理，世界只剩黑白两色，HUD 不受影响；
  期间撤掉黑幕。**装了 Iris 并启用光影包时**，原版后处理会被 Iris 的最终合成覆盖，
  此时自动改用全屏灰雾近似（`ShaderCompat` 检测 + `WushiVisionRenderer` 绘制），
  并在快捷栏上方提示一次「光影开启：感受以灰雾呈现」。

## 四、性能约定

周期逻辑只挂 `ServerTickEvents.END_WORLD_TICK`，且 `world.getTime() % 20 != 0` 直接返回，
即每秒最多一次，**没有 0 tick 记录**。客户端同样 20 tick 才处理一次。
后处理只在感受的 10 秒内挂载，结束立刻卸载。单个玩家异常 try/catch 隔离。

## 五、用到的 API / 钩子

`GhostAPI` / `TameableItemAPI` / `GhostUtils` /
`GhostSkillSystem` / `GhostDomainManager` / `MainGhostManager` / `PlayerEvents` /
`ModDamageSources` / `IPlayerData`。

四鬼刷新不走 `GhostSpawnAPI`：本体困难模式会跳过概率、鬼门会拆生成配置表；
改用 `HauntSpawner` + `AddonGhostTypeMixin`（只重写类型判定，不碰生成器）。

渲染与着色器：Fabric `WorldRenderEvents.END`、
一个 `@Invoker` accessor mixin（`GameRendererAccessor#loadPostProcessor`，仅暴露私有方法，不改逻辑）、
原版 `PostEffectProcessor` 后处理管线。
Iris 兼容：`ShaderCompat` 反射调用 `net.irisshaders.iris.api.v0.IrisApi#isShaderPackInUse`
（Iris 是可选前置，不进 `build.gradle` 依赖链）。

### 背包兜底（跨维度 / 死亡被取消）

| 类 | 触发 | 做什么 |
| --- | --- | --- |
| `he.player.DimensionInventoryGuard` | `COPY_FROM` + 每 tick 滚动留底 | 重生时旧背包还有东西就先留底；落地 2 tick 内「新包全空且 `deaths` 没涨」→ 整包 + 经验还原 |
| `he.player.CancelledDeathGuard` | 每 tick | 血量 ≤ 0、但 `minecraft:deaths` 宽限 2 tick 后仍没涨 = 死亡被别的模组取消却没回血 → 拉回 1 点血，让后面的重生永远走 `alive=true` |

两层的判据都只有一条：**`minecraft:deaths` 统计**。真死时 `ServerPlayerEntity#onDeath`
会把它 +1（掉落也同时发生）；死亡在 `ALLOW_DEATH` 里被 `cancel` 时 `onDeath` 整段不跑，
统计不涨。前者绝不能复活，后者才需要救。

> 为什么需要这两层：1.20.1 的重生走 `PlayerManager#respawnPlayer` → `copyFrom(old, alive)`，
> `alive == false` 且没开 keepInventory、旧玩家不是旁观时，**既不 clone 背包也不复制自定义 NBT**。
> 幻觉复活这类「取消死亡」的实现如果不回血，玩家就停在 0 血，下一次重生按「死过」处理，整包蒸发。

## 六、Iris 光影兼容

| 场景 | 「感受」的表现 |
| --- | --- |
| 没装 Iris / 装了但光影关闭 | 原版后处理真去色 |
| Iris + 光影包开启 | **仍然是真去色**（实测通过） |
| Iris 版本过旧、API 不可用 | 按「无光影」处理，只打一条警告，不崩 |

关键在于渲染顺序：Iris 的最终合成（`finalizeGameRendering`）挂在
`GameRenderer#renderWorld` 的末尾，而原版 `PostEffectProcessor` 是在那之后、HUD 之前执行的。
所以光影包开着时，原版后处理链**依然能对 Iris 合成后的最终画面做灰度** ——
不需要跳过它，也不需要往 Iris 管线里塞 pass。

- `ShaderCompat`：反射 `IrisApi#isShaderPackInUse()`，只用于日志/状态判断；
- `WushiGrayscale`：感受开始就挂原版后处理，结束立刻卸载，不再区分有没有光影；
- `WushiVisionRenderer`：感受期间只撤黑幕，不再画灰雾；
- 实测：Iris 1.7.6 + Sodium 0.5.13 + Complementary Reimagined r5.9.3，
  感受期间世界黑白、HUD 保持彩色、紫色发光轮廓保留。

### 按键冲突（Iris 默认 K）

Iris 的「切换光影」默认键是 **K**，本体「打开/关闭鬼域」默认键也是 **K**。
装了 Iris 的玩家按 K 开鬼域时，会顺带把光影包关掉再重载（一次 1~2 秒卡顿）。

本模组在客户端就绪时做一次性处理：

- 只在两个键确实相同、且 **Iris 的键仍是默认 K** 时，把 Iris 的 K 解绑（设为未绑定）；
- 玩家自己改过 Iris 键位就绝不动，只在日志里警告；
- 解绑会写入 `options.txt`，进世界时 actionbar 提示一次，随时可在「按键设置」里改回。

> 这是本体默认键与 Iris 默认键的冲突，不是本模组引入的；但既然做兼容，就顺手替玩家收掉。

## 七、鬼域附属（guiyu）联动

鬼域附属是**可选**模组，只在 `suggests` 里，不进 `depends`；没装时一切照常。

要解决的问题：鬼域附属的「新鬼域」会在世界渲染阶段自己画一层鬼域。
无视鬼复苏到十级时本模组会把屏幕压成全黑，但新鬼域如果画在黑幕之后，
它的画面就会盖上来 —— 表现是「张开鬼域以后还能看见东西」。

处理方式是**纯渲染顺序**，不碰鬼域附属的任何代码：

- 本模组的黑幕由 `WorldRendererDomainOverlayMixin` 画；
- 注入点在**原版** `WorldRenderer#render` 的 `RETURN`，`priority = 1500`；
- 鬼域附属同样注入 `RETURN`，但 `priority = 1000`；
- Mixin 按优先级升序应用（`MixinInfo.compareTo` + `Collections.sort`），
  优先级高的晚应用，注入点排在返回指令更靠前的位置，
  所以本模组的黑幕**一定在它的新鬼域之后**执行。

> 全程不 mixin 鬼域附属、不反射它的配置、不读它的类 —— 只用了同一个原版注入点 + 一个优先级数字。
> 鬼域附属未安装时，这段逻辑照样正常工作（就是普通的黑幕）。

> 画在 `WorldRenderer.render` 内部而不是 HUD，是因为本体的发光描边在世界渲染之后才叠加；
> 这样完全失明时仍然能看见生物轮廓，鬼域透视效果不受影响。

### 抬头鬼的「黑球」不是我们的（1.10.1）

本体给**抬头鬼**（`smfs:taitou_ghost`）传的是 `hasGhostDomain = true`、**鬼域等级 0**、半径 32，
而 `GhostEntity` 构造函数里 `ghostDomainEnabled` 默认就是 `true`。于是本体自己的
`GhostDomainClientTracker` 会把它当成一座生效中的鬼域，交给 `GhostDomainWorldRenderer`
画成一颗 32 格半径的**纯黑球**（`getGhostDomainColor()` 默认返回 `"black"`）。
玩家抬头看见的、出现在各种鬼旁边的黑球，就是这个 —— 和神域（自有球壳渲染）没有关系。

处理方式在 `he/client/GhostDomainVisualFilter`：只改**客户端**那一份实体状态，
把「有域标记、但域等级 ≤ 0」的鬼 `setGhostDomainEnabled(false)`，本体 tracker 跳过它，球就不画了。
服务端的规律 / 判定 / 域内效果一律不动，也没有任何网络包。
本模组的无视鬼 / 无闻鬼传的是**等级 1**，属于真鬼域，不受影响。

## 八、编译

1. 神秘复苏正式版 jar 放进 `libs/smfs-<version>.jar`
2. `gradlew.bat build`
3. 进游戏 `/changhe api` → `/changhe eye` → 右键驾驭 → `K` 开鬼域 → `J` 袭击 / `V` 失明 / `G` 感受

> 开发环境用户名固定为 `ChangHe`（`build.gradle` 的 `loom.runs.client.programArgs`）。
> 不固定的话 Loom 每次 `runClient` 都随机生成 `Player###`，UUID 跟着变，
> 驾驭的鬼 / 等级 / 白名单每次进游戏都会丢。

调试命令：

```
/changhe eye                     拿无视鬼驾驭物
/changhe setlevel 10             直接拉等级
/changhe domain                  开/关鬼域（等价 K）
/changhe perception              直接触发感受（等价 G，走等级/鬼域/冷却判定）
/changhe level                   查看等级 / 鬼域 / 技能解锁状态
/changhe blind whitelist add <玩家>
/changhe blind whitelist remove <名字>
/changhe blind whitelist list
/changhe aura                    查看野生鬼侵蚀等级
/changhe haunt                   查看当前地点 / 已判结构 / 野外天数 / 灵异间隔
/changhe haunt reset             清空所有结构判定（重新加载结构会重新判）
/changhe haunt spawn <type>      强制在当前地点刷一只（wushi/wuwen/wunian/wuxing）
/changhe omen                    重播三条紫色提示（需要四鬼）
/changhe omen force              强制播放三条提示
/changhe omen reset              清空“已播过”标记
/changhe bell loot               查看铃是否已被拿到
/changhe bell loot reset         允许宝箱重新生成铃（调试）
```

## 九、验证状态

- ✅ 全部类通过 Gradle `build`（真实 MC 1.20.1 + Fabric + GeckoLib 4.2.4 + 本体 jar）
- ✅ 中英语言 key 与 JSON 校验通过；无视鬼驾驭物的模型 / 贴图 / 进度文件齐全（**无配方**）
- ✅ Iris 1.7.6 + Sodium 0.5.13 + Complementary Reimagined r5.9.3 实测：
  - 光影启用时「感受」**仍是真黑白**（原版后处理在 Iris 最终合成之后执行），HUD 保持彩色；
  - 紫色发光轮廓保留，无崩溃、无后处理 GL 报错；
  - Iris 默认 K 键冲突自动解绑已生效（日志确认）。
- ✅ 鬼域附属 26.11.04 同时加载：十级 + 黑鬼域时新鬼域渲染被暂停（日志与画面确认）。
- ✅ 主鬼空槽修复已生效（日志：原主鬼槽 1 类型 null → 设为槽 2）。
- ⚠️ 驾驭成功弹窗的两列排版、J 袭击厉鬼、1~10 级渐黑曲线待你在游戏内最终确认。

### 建议的实测清单

1. **驾驭弹窗**：`/changhe eye` → 右键驾驭，确认「来源 / 描述 / 类型 / 属性 / 右键开始驾驭」
   以及两列技能列表不再互相压字。
2. **光影开启**：同上，G 感受应为真黑白 10 秒（不是灰雾），HUD 保持彩色。
3. **袭击厉鬼**：对着鬼域内的厉鬼按 J，应能命中并报出伤害（10 级视力损失的目标仍不可袭击）。
4. **复苏渐黑**：`/changhe setlevel 1` → `10`，屏幕应一路变黑，**不再先变白再变黑**。
5. **鬼域附属联动**：装 guiyu + 十级 + 开黑鬼域，画面只剩黑幕 + 紫色轮廓，
   日志出现「已暂停鬼域附属的新鬼域渲染」。
6. **按键**：装 Iris 后按 K 只开关鬼域，不应重载光影包（Iris 的 K 已被自动解绑）。

## 十、已知取舍

1. 鬼域透视给的是原版 `glowing` 轮廓（穿墙、发光），不是方块 X 光。
2. 失明是**世界层全屏色块**（`WorldRenderEvents.END` 画四边形），不是原版视野收缩；
   HUD 不受影响。
3. 感受的灰度是后处理去色，HUD 保持彩色；**光影开启时也保持真灰度**。
4. 视力丧失 1~10 级全程只用黑色叠加，透明度递增；没有白色中间态。
5. 玩家 J 袭击可以命中厉鬼：对鬼走 `GhostEntity#handleSkillSpiritDamage` 扣**灵异强度**
   （鬼没有血量），对生物/玩家仍走原伤害链；鬼 AI 之间仍然不互相攻击
   （`canBeAttacked` 与 `canBeAttackedByPlayer` 分开）。
6. 鬼域附属联动是**客户端内存态**：只影响当前客户端的渲染，不改 guiyu 配置文件；
   多人环境下每个客户端各自决定是否暂停。


## 十一、四鬼刷新 / 野生侵蚀 / 「？？？」铃

### 1. 地点刷新

四只鬼不再走本体的全图定时生成。实际刷新在 `he.spawn.HauntSpawner`；
本体那边**不注册生成器**（困难模式会跳过概率判定，鬼门还会拆配置表），
只用一个 `AddonGhostTypeMixin` 让黑棺 / 进度仍能认出这四只鬼。

| 项 | 规则 |
| --- | --- |
| 地点 | 富仁商场、凯撒大酒店、中药铺、墓地、古宅、学校 |
| 触发 | 结构**第一次加载**时判定一次（`CHUNK_LOAD` 里只入队，下一 tick 才判，不在区块加载回调里做世界读写） |
| 概率 | 四只鬼各自 30%，四只都没中时**保底 1 只**；**每个结构只判一次**，不按玩家 / 天数重复 |
| 天数 | **遗迹不看天数**；天数只在主世界野外生效：无视 10 / 无闻 10 / 无念 15 / 无形 15 |
| 黑棺 | 结构范围内、已加载区块里的空黑棺优先；开棺才放鬼 |
| 没有黑棺 | 在结构碎片里找合法落脚点直接生成 |

- 判定记录存 `eon_structure_haunts.json`，区块卸载重载 / 服务器重启都不会重判。
- **主世界野外**：每 `spawnInterval` tick 随机挑一个不在遗迹里的玩家，
  四只各自 30% 在附近 8~24 格生成；**这里才检查 10/10/15/15 天数**。
- **灵异之地**：每 `spawnInterval` tick 随机挑一个在灵异之地的玩家，
  四只各自 30% 在附近 8~24 格生成；**不看天数**。

### 2. 野生无视 / 无闻鬼的感官侵蚀

- 32 格内每秒侵蚀一次；第一次接触 1 级，之后每 **20 秒 +1 级**，
  **3 分钟正好 10 级**。
- 离开 30 秒后等级清零，buff 5 秒自然过期。
- 已驾驭同种鬼、创造 / 旁观、被沉寂 / 钉死的鬼不算。
- 铃正在恢复 / 强制丧失感官时，侵蚀让位给铃。
- 和被动副作用、V 主动技能共用同一条 `wushi_blindness` / `wuwen_deafness`，
  三个来源取最高等级；**V 主动技能仍然是 30 秒叠满，没有被改慢**。

### 3. 「？？？」铃的掉落

- 所有结构战利品箱 1%：`smfs:chests/*` + `minecraft:chests/*`（排除奖励箱）。
- 玩家一旦拿到（捡起或认主），全存档停止再生成。
- 墓地用的是原版 `minecraft:chests/graveyard`，所以范围必须包含原版表。
- **不放进创造模式物品栏**：创造栏只有四只鬼的驾驭物。

### 4. 四鬼提示

同时驾驭无视 / 无闻 / 无念 / 无形后，按顺序播三条紫色提示（间隔 2 秒，
一个玩家只播一次，存 `eon_player_flags.json`）：

```
我感觉我的存在好像正在被抹除
也许我应该用某种方式逆转他
借助逆转，我也许能够成为一个特殊的存在
```

异类仪式的完整设计见 [docs/异类仪式.md](docs/异类仪式.md)（设计稿，未写代码）。

---

## 十二、协议

- **源代码**：[MIT](LICENSE) © 2026 长河 (ChangHe)。MIT 许可**仅适用于源代码**（`.java` 等带有 `@license MIT` 的代码文件）。
- **美术与内容资产**：**All Rights Reserved（保留所有权利）**。未经作者明确书面授权，禁止任何形式的引用、复用、复制、修改、再分发或公开使用。范围包括但不限于：建模 / Geo（`.geo.json`）/ 动画 / 贴图 / 实体模型 / 建筑结构（`.nbt`）/ 预置建筑等一切非代码资产。详见 [LICENSE-ASSETS](LICENSE-ASSETS)。
- 第三方依赖、API 存根与第三方资源仍适用其各自许可。

---

## 十三、神域（build v3 · 随身域注册为真正的鬼域）

神域被**整套推翻重做**过两次。最早一版是「借」guiyu 的摆放域来画的：反射往它的域列表里塞域、
改玩家的鬼域等级，结果把玩家身上别的鬼的鬼域也一起点着，画面全乱。
1.9 版改成完全自算；1.11 版又把**随身域**接回了主包 / guiyu，但这次走的是公开 API：

- 神身上挂 `smfs:black_ghost_domain`（第 8 层）+ `black_ghost_domain_target`；
- `GuiyuDomainAPI#setPlayerDomainLevel(神, 8)`；
- `GhostDomainManager#setPlayerDomainRange(神, 面板半径)`，让 guiyu 画的球和面板完全一致；
- 神身上别的基础鬼域效果会被剥掉，颜色永远是黑域。

于是 guiyu 会把它当**真正的玩家鬼域**：进域同步、参与层数 / 域冲突、画黑域画面。
**信标钉下的域**仍然只由本模组自绘（guiyu 没有「任意坐标的玩家域」API）。

### 1. 结构

| 文件 | 职责 |
| --- | --- |
| `he/god/domain/DomainCenter.java` | 一座域：维度 / 圆心 / 半径 / 是不是钉在信标上 |
| `he/god/domain/DomainState.java` | 开关 / 半径 / 全维度 / 0~1 展开强度（开域 30 tick、收域 24 tick），存档 `eon_domain.json` |
| `he/god/domain/DomainServer.java` | 每 tick 算中心、每 5 tick 发几何、每 10 tick 挂五无、维护随身真域 |
| `he/god/domain/DomainNet.java` | 一条 S2C 包，只发「域长什么样」 |
| `he/compat/GuiyuDomainCompat.java` | 可选接入 guiyu：玩家域层数 1~8（无闻/无视 2、双鬼 4、神域 8） |
| `he/client/domain/DomainClientState.java` | 客户端插值：圆心缓动、强度淡入淡出、2 秒收不到包自动淡出 |
| `he/client/domain/DomainRender.java` | 信标域 / 全维度压黑 / 金色域界的自绘画面 |

服务端只发几何，**画面 100% 在客户端算**；所以不会因为服务端 tick 频率低而一顿一顿的，
也不会因为别的模组碰了鬼域而连带出错。

### 2. 画的是什么

- **虚空球壳**：近黑的球，背面（远墙）先画、正面（近墙）后画，半透明前后顺序才对；
- **金色域界**：赤道附近一条金色带，用叠加混合打亮，天顶天底偏黑；
- **地面金环**：半径处一圈 128 段的金环，带缓慢爬行的暗纹；
- **域内吞没**：站进域里，雾压到 0.42R~0.98R，远处的山直接化进黑里；
- **压黑 + 渐晕**：域内整屏轻微压暗，四周再叠一层回到中心渐亮的黑；
- **金色尘埃**：球壳上随机点生成，往中心慢慢飘；
- **开关音**：展开 / 收敛各一声低音。

全维度（第 9 天起）时随身域不再画球壳，只保留吞没雾和整屏压黑 —— 「神域失去边界」。
钉在信标上的域仍然是完整的球壳。

### 3. 五无

| 规则 | 效果 | 实现 |
| --- | --- | --- |
| 无人见 | 域内生物十级失明 | 本模组 `wushi_blindness` |
| 无人闻 | 域内生物十级断听 | 本模组 `wuwen_deafness` |
| 无人记 | 域内生物十级断念 | 本模组 `wunian_thought_severed` |
| 无位 | 攻击抹除生物 / 方块 | `GodPowers` |
| 无我 | 抹除玩家 | `GodPowers` |

另外，域内非白名单玩家会被挂断念（我们自己的效果），开不了鬼域、用不了鬼技能。

### 3.5 域内厉鬼：棺材钉级压制 + 直接关押（1.10.0）

- **压制**：进入神域的厉鬼（`GhostEntity` 与 `GhostMasterEntity`）每 10 tick 被推到
  **棺材钉级**状态：`setDeadlocked(true)` + `setSuppressed(true)` + `disableGhostDomain()`
  + `disableKillingRules()` + 清目标。和真按下一根棺材钉后的状态一致，**但不塞假钉子的物品**，
  免得杀鬼掉钉子刷物品。神自己驾驭的鬼按类型跳过。
- **关押**：对着域内已经被压制（压制 / 死机 / 带钉）的鬼，**右键**就能用背包里的空黄金容器
  把它关进去，走的是无我代打那条「无条件关押」通道（`GoldenContainerItem#captureGhost`）。
- **收域**：域内非白名单玩家如果正开着鬼域，每 20 tick 直接被 `disableGhostDomain` 收掉
  （连本体没清干净的 TARGET 标记一起抹），并提示「神域碾碎了你的鬼域」。
- **神自己这座域**：随身域就是第 8 层真域，不再被「神身上不许有鬼域」的旧清理收掉；
  神退位 / 换存档 / 关总开关时由 `DomainServer` 主动注销并清掉效果。

### 3.6 真域注册的边界（1.11）

主包 / guiyu 判断「一个玩家有没有开鬼域」靠的是
`GhostDomainManager.isGhostDomainActive`（检查 7 种 `*_ghost_domain` 状态效果）。
1.11 起我们**主动**给神挂黑域效果，所以 guiyu 那 30 多处监听（域冲突、层数惩罚、渲染……）
会一起生效；这是「注册成真域」的代价，也是它的意义。

这时的边界是：

| 我们做 | 我们不碰 |
| --- | --- |
| 只改**神自己**的黑域效果 / 层数 / 半径 | 不摆放 guiyu 的域、不 forceOpen |
| 用公开 API `setPlayerDomainLevel` / `setPlayerDomainRange` | 不动别的玩家的鬼域等级 |
| 神身上只留一座黑域（别的域效果剥掉） | 不 mixin guiyu、不改它的配置文件 |

> 已知待收口：guiyu 现在会画随身域的球，我们自己的 `DomainRender` 也还在画
> （双重渲染 / 风格不一致），下一步单独处理。


### 4. 界面

- **K** 开 / 关神域（对神而言：这个键<b>只</b>开关神域，不会再打开身上任何一只鬼的鬼域 —— 客户端把本体的鬼域键吞掉，服务端的鬼域扩展也拒绝神）；
- **O** 神谕面板：神域 / 五无 / 信标 / 传说 四页，响应式布局，按钮全是原版控件；
- **R** 五无轮盘：按住打开，移动选择，松开切换，ESC 不算；
- **X** 丢失自我；
- HUD 只留金色提示、全维度 / 终局时的边缘吃掉、神域开关时左下角亮一下。

### 5. 调试

```
/eon god state                 看神 / 神域 / 中心数量
/eon god domain on|off         神域总开关
/eon god domain radius <16..256>
/eon god domain full           切换「失去边界」
/eon god allow <player>        把玩家加进 / 移出神域白名单
```

> 客户端每 5 秒会打一行 `[神域] cam=(...) 最近域 d=... r=... 强度=... 内=...`：
> 如果 `d` 接近 0、`内=true` 却看不见画面，把这行发出来就能定位是渲染被吞还是没画。

> 旧存档 `eon_god.json` 里的 `radius` / `domainOn` / `fullDomain` 三个键会被忽略，
> 神域状态改存 `eon_domain.json`（默认 半径 64、开、非全维度）。


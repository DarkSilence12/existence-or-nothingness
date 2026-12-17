# 兼容排查分析：guiyu-0.9.jar「鬼眼八/九层」与「接引分身」静态逆向

> 分析对象：`D:\AI\DS我的世界模组\existence-or-nothingness\run\mods\guiyu-0.9.jar`
> jar 内元数据：`fabric.mod.json` 中 `id=guiyu`、`version=26.11.14`、`name=神秘复苏-鬼域附属`（**文件名 0.9 与内部版本 26.11.14 不一致，排查时以内部版本为准**）
> 分析方式：解包 + CFR 0.152 反编译（590 个 .java）+ javap/二进制检索；**未修改任何模组代码或配置**。
> 反编译产物与解包目录（中间证据，可复查）：`D:\AI\DS我的世界模组\existence-or-nothingness\guiyu-reverse-work\`
> 参考 smfs：`D:\AI\DS我的世界模组\guiyu-identity-fix\server-test\mods\smfs-26.11.7.jar`（仅作 smfs 侧对照，**不是**本项目主整合包）
> 分析日期：2026-12-12

---

## 0. 结论速览（先看这里）

1. **guiyu 与「存在与虚无」(he.\*) 零耦合**：对整个 jar（class/json/txt/properties/mcmeta/assets，含嵌套 agent.jar 与 encrypted 资源）做二进制 + 文本检索，`existence_or_nothingness`、`existence-or-nothingness`、`com/he/`、`he.mod`、`he.guiyu` **全部 0 命中**；`fabric.mod.json` 的 `depends` 只有 `minecraft ~1.20.1`、`java >=17`、`smfs >=1.3.6`。guiyu 不读取、不反射、不依赖我们模组的任何东西。两者唯一可能的交互面是 **Fabric 层的共同注入点**（都 mixin 到 vanilla 类、都监听事件、都读写 smfs 公共 NBT），属于"同床异梦"式共存，不是直接调用。

2. **"第八层/第九层"在 guiyu 里是三套不同的东西，玩家说的"开不了八/九层"必须先分清是哪一套**：
   - **A. guiyu 自定义"鬼域叠加层"**（方向键 ↑/↓ 调，内存 Map，1–10，**不持久化，重登回 1**）——这是"第八层/第九层"最可能指的东西，也是"接引分身"的总闸门。
   - **B. smfs 原生鬼域等级**（鬼域效果 amplifier +1，受 smfs 自己的 `PLAYER_CUSTOM_DOMAIN_LEVEL` 开关控制）——guiyu 只通过 mixin **覆盖它的"报告值"**，不改效果 amplifier。
   - **C. 鬼眼等级**（smfs 鬼槽 `SlotN.level`，1–10）——分身技能要求 **≥10**。
   - 另有一个 `getMaxAvailableLayer` 建议上限（8 层需最大灵异 ≥7000；9 层需 ≥9000 + 鬼血/鬼血湖 + 占用鬼槽 ≥6），**但在本版本它只通过网络包发给客户端做建议/门控，服务端落库时并不按它硬 clamp**（服务端只 `min(10, n)`）。

3. **"接引分身"在本版本的实际生效入口是"层=9 且鬼眼鬼域激活"时的每 20 tick 自动召唤**，不是按键：
   - 语言文件里 `key.guiyu.future_self_skill`（显示名"开启九眼"，描述"按9键召唤"）**是死代码**：全 jar 只有 `assets/guiyu/lang/zh_cn.json` 引用该键名，**没有任何 `KeyBinding` 注册键码 57（9）**；唯一的发包方法 `FutureSelfSkillHandler.handleKeyPress`（private static）**全 jar 无调用方**。
   - 服务端包 `guiyu:future_self_skill` 接收器**确实注册了**（外部模组/作弊客户端可发包触发），但本模组客户端没有任何代码发送它。
   - 真正的手动取消键是 **X（键码 88）**：`key.guiyu.cancel_future_self` → 包 `guiyu:cancel_future_self`。

4. **分身链路的静默失败点很多，且总闸门失败时玩家无任何提示**（`FutureSelfSkillHandler.handleSkillUseOnServer` 第 156–160 行 `if (n != 9 || !bl) return;` 直接返回；整段 try/catch 只写日志）。最常见的"看起来到了 9 层却不召唤"机理是：**客户端乐观自增显示 9，但服务端因 SILENCE 效果或"十层鬼域激活中"拒绝了层同步，且没有回滚客户端显示**；而层数据纯内存，重登也会回到 1。

5. **guiyu 的安全/反篡改体系（agent + ASM + guardian + IdentityGuard）不会阻断普通 Fabric mixin 模组（包括存在与虚无）**：
   - `ClassIntegrityGuard` / `PreemptiveAgent` 只剥离 **java agent 型** `ClassFileTransformer`，白名单关键字明确包含 `fabric`、`mixin`、`mixinextras`、`connector`、`sinytra`、`forge`、`modlauncher`、`spongepowered`、`cpw`；普通 Mixin 走 Fabric 框架，不是 java agent，不受影响。
   - `IdentityGuard.foreignReflection()`（StackWalker 48 帧检测外部反射）**仅 `GodModeSystem` 三处调用**（GodModeSystem.java:273/460/474），鬼眼/层数/分身整条链都不经过它。
   - 安全体系是 guiyu **自我保护**（jar/类完整性、反作弊客户端 Regnator、guardian.exe 进程、内存保护、备份），不扫描其他模组玩法代码，也没有任何配置开关能关闭层数/分身系统。

6. **环境风险（重要）**：`fabric.mod.json` 硬依赖 `smfs >=1.3.6`。参考对照包是 smfs-26.11.7，其中**不存在** `com.xie.smfs.manager.AttributeManager` 类（已用 `jar tf` 验证），而 guiyu 的"最大灵异强度"首选反射就是它——反射必然失败，回退到玩家 NBT 启发式扫描（`smfs_spirit_data` 内 `maxSpirit` 等键），异常时兜底硬编码 **7000**。若实际整合包 smfs 版本/数据结构不同，7000 阈值判定可能失真。

---

## 1. 分析方法与证据来源

- 解包目录：`guiyu-reverse-work\extracted\`（完整 jar，含 `fabric.mod.json`、`guiyu.mixins.json`、`guiyu-ultimate.mixins.json`、`assets\guiyu\lang\zh_cn.json`、嵌套 `agent\agent.jar`、`encrypted\*.dat`、`guardian.exe`、`native\guiyu-security.dll`）。
- 反编译源码：`guiyu-reverse-work\src\com\bai\guiyu\...`（CFR 0.152，590 个 .java；下文 `文件:行号` 均指该反编译文件行号）。
- smfs 对照：`guiyu-reverse-work\smfs-src\com\xie\smfs\...`（从 smfs-26.11.7.jar 反编译的关键类）。
- 嵌套 agent：`guiyu-reverse-work\agentjar\`。
- 检索方式：PowerShell 对 `extracted\` 全树（class/json/txt/properties/mcmeta/assets）做 ASCII/UTF-8 二进制检索，对 `src\` 做文本 grep。
- 说明：CFR 反编译行号是"字节码→Java"的还原位置，逻辑等价于字节码；凡属推断均显式标注。

---

## 2. 先分清三套"层/等级"（排查前提）

| 体系 | 存储位置 | 取值 | 持久化 | 谁来改 | 代码入口 |
|---|---|---|---|---|---|
| **A. guiyu 叠加层** | 服务端内存 `TenLevelDomainSkill.SERVER_DOMAIN_LAYER: ConcurrentHashMap<UUID,Integer>`；客户端 `GhostDomainLayerManager.currentLayer` | 默认 1，服务端落库 `min(10,n)` | **否**（重登/重启回 1） | 方向键 ↑/↓ 发包 `guiyu:domain_layer_sync`；十层技能 | `TenLevelDomainSkill.java:61,66-68`；`GhostDomainLayerManager.java:119-159` |
| **B. smfs 原生鬼域等级** | smfs 鬼域效果 amplifier +1；另有 smfs 内存 `PLAYER_CUSTOM_DOMAIN_LEVEL`（受 smfs ClientModConfig 开关控制） | 由鬼眼等级/配置决定 | smfs 自己管 | smfs 开鬼域时计算 | `GhostDomainManager.getCurrentLevel`；guiyu 用 mixin 覆盖返回值 |
| **C. 鬼眼等级** | 玩家 NBT `smfs_spirit_data.GhostSlots.SlotN.level` | 1–10（默认 1） | 是（随玩家 NBT） | smfs 玩法养成 | `PlayerEvents.getGhostSlotLevel`（PlayerEvents.java:1050-1067） |
| 附：建议上限 | 仅网络包 `guiyu:domain_max_layer_sync` | 1–9（阈值表见 4.3） | 否 | 服务端每 100 tick 回传 | `SmfsIntegration.getMaxAvailableLayer:1908-1938` |

**关键事实**：guiyu **完全不读写** smfs 的 `PLAYER_CUSTOM_DOMAIN_LEVEL`（全 src grep 零引用）；guiyu 的叠加层通过 `GhostDomainManagerMixin.onGetCurrentLevel`（`GhostDomainManagerMixin.java:49-64`，HEAD cancellable）在"smfs 鬼域激活中且 guiyu 层>0"时**把 smfs 的 `getCurrentLevel` 返回值替换成 guiyu 层**——这是"显示/判定层"的覆盖，**不会修改 smfs 已施加的效果 amplifier**。

---

## 3. 鬼眼物品 / 技能对象与状态存储位置

### 3.1 物品 id 与注册

- **金色鬼眼（guiyu 自有物品）**
  - 字段：`com.bai.guiyu.patch.feature.ModItems` 第 17 行 `public static final class_1792 GOLDEN_GHOST_EYE = new GoldenGhostEyeItem(...)`。
  - 注册 id：`ModItems.registerItems()` 中 `class_2378.method_10230(..., new class_2960("guiyu","golden_ghost_eye"), GOLDEN_GHOST_EYE)`（ModItems.java:22 附近）→ **物品 id = `guiyu:golden_ghost_eye`**。
  - 物品类：`com.bai.guiyu.patch.feature.GoldenGhostEyeItem extends com.xie.smfs.item.BaseGhostEyeItem`，构造 `super(settings.method_7889(1), 1500, 45, 240, 100, 1.1)`（数值是 smfs 父类的耐久/属性参数，**不是等级 NBT**）。
  - 该物品本身**没有等级 NBT/组件**；它的"等级"在 smfs 鬼槽里（见 3.2）。
- **静默鬼眼（smfs 物品）**：`smfs:silent_ghost_eye`（`com.xie.smfs.item.SilentGhostEyeItem`），是 smfs 原生鬼眼；guiyu 的 T 键十层技能普通玩家分支要求"手持静默鬼眼"。
- 语言文件里的 `level_1..level_10` 等键在代码中**未被引用**（纯翻译残留）。

### 3.2 鬼眼等级 / 鬼槽 NBT（smfs 侧，guiyu 读取）

- 玩家持久化数据根键：`smfs_spirit_data`（`com.xie.smfs.common.events.PlayerEvents.SMFS_DATA_KEY`，PlayerEvents.java:96）。
- 鬼槽复合键：`GhostSlots`（`GHOST_SLOTS_KEY`，PlayerEvents.java:97），结构 `Slot0..Slot9`，每槽：
  - `occupied: boolean`、`item: ItemStack NBT`、`level: int`（默认 1）、`unlocked: boolean`、`revivalDegree: int`、`requiredRevivalDegree: int`、`slotDeadlocked: boolean`（默认结构见 `PlayerEvents.createDefaultSpiritData`，PlayerEvents.java:317 附近）。
- 读等级：`PlayerEvents.getGhostSlotLevel(player, slot)`（PlayerEvents.java:1050-1067，缺省返回 1）。
- 鬼眼装备检测（guiyu）：`SmfsIntegration.hasGhostEyeEquipped`（SmfsIntegration.java:34-64）→ 三路并行：
  1. `detectGhostEyeEquipped`（:204-262）：先反射 `GhostDomainManager.hasGhostEye(player)`；再查玩家 NBT 候选键 `smfs:ghost_eye_equipped` 等；再扫背包/手持物品 id 含 `ghost_eye`。
  2. `isGoldenGhostEyeMain`：反射 `MainGhostManager.getMainGhostSlot`，判主鬼槽物品是否 == `guiyu:golden_ghost_eye`。
  3. `hasGhostEyeInAnySlot`（:66-86）：遍历 10 个鬼槽，物品 id path 含 `ghost_eye` 即 true（金色/静默眼都算）。
  - 客户端另有 `GhostDomainLayerManager.hasGhostEyeEquippedClient()`（GhostDomainLayerManager.java:103-117）：`SmfsIntegration.hasGhostEyeEquipped` 或 `SmfsAPIWrapper.hasTamedGhost(player,"golden_ghost_eye")`，异常一律 false。

### 3.3 guiyu 叠加层字段（纯内存）

- 服务端：`com.bai.guiyu.patch.feature.TenLevelDomainSkill.SERVER_DOMAIN_LAYER`
  - 声明：`public static final ConcurrentHashMap<UUID,Integer> SERVER_DOMAIN_LAYER`（TenLevelDomainSkill.java:61）。
  - 读取：`getCurrentDomainLayer(player) = SERVER_DOMAIN_LAYER.getOrDefault(uuid, 1)`（:66-68）。
  - **没有任何 NBT 写入/读取**（全类无 `method_5652/method_5749` 持久化），重登后默认 1。
- 客户端：`com.bai.guiyu.patch.client.render.GhostDomainLayerManager.currentLayer` / `serverMaxLayer`（静态 int）；客户端 `getCurrentLayer()` 在"鬼眼鬼域未激活"时**强制返回 1**（GhostDomainLayerManager.java:170-175），HUD 文本"鬼域叠加：第 N 层"（:181-183）。
- 同步包：`guiyu:domain_layer_sync`（C2S，int 新层）、`guiyu:domain_max_layer_sync`（S2C，int 建议上限）、`guiyu:domain_layer_reset`（S2C）。

### 3.4 分身技能状态存储

- 玩家 NBT（由 mixin 注入）：
  - `FutureSelfPersistenceMixin`（`@Mixin(ServerPlayerEntity/class_3222)`）向 `method_5652`（writeNbt）RETURN 注入 `FutureSelfSkill.saveToNbt`，向 `method_5749`（readNbt）RETURN 注入 `loadFromNbt`（FutureSelfPersistenceMixin.java:14-27）。
  - 实际键（FutureSelfSkill.java:213-240）：
    - `guiyu_future_self_cd`（int，冷却截止 tick）——写入 :225、读取 :233；
    - `guiyu_future_self_use`（int，累计使用次数）——写入 :226、读取 :234。
  - **注意：这两个键随玩家存档持久化，重登保留**；但"当前是否在技能激活态/调度波次"是内存态，重登清空。
- 内存状态：`FutureSelfSkill.playerSkillData: Map<UUID,FutureSelfData>`（使用次数、上次使用 tick、当日次数等）；`SuperpositionNineEyeSkill` 有独立的一套（MAX_USED / COOLDOWN / ACTIVE）。
- 分身实体：
  - 注册 id `guiyu:future_self`（`ModEntities` 第 16/19 行，SpawnGroup.MISC，无刷怪蛋、无 spawnRestriction，尺寸 0.6×1.8，trackRange 80）。
  - 实体 NBT（FutureSelfEntity.java:689-718）：`Owner`(UUID)、`OwnerName`、`OwnerProfileId`、`SpawnTick`(long)；实体数据跟踪器 `OWNER_UUID`（:83）。

---

## 4. 「第 8 层 / 第 9 层」判定全链路

### 4.1 客户端调层（方向键 ↑/↓，键码 265/264）

按键注册（GhostDomainLayerManager.java:51-52，`KeyBindingHelper.registerKeyBinding`）：

```java
// :51  ↑ 键码 265
new KeyBinding("key.guiyu.domain_layer_increase", GLFW_KEY_UP /*field_1668*/, 265, "category.guiyu.domain_layer")
// :52  ↓ 键码 264
new KeyBinding("key.guiyu.domain_layer_decrease", ..., 264, ...)
```

`increaseLayer()`（GhostDomainLayerManager.java:119-138）**按顺序**：

```java
public static void increaseLayer() {
    if (!hasGhostEyeEquippedClient()) return;                 // ① 没检测到鬼眼 → 静默 return（无提示）
    if (ClientTenLevelDomainHandler.isTenLevelDomainActive()
            && serverMaxLayer < 10) return;                    // ② 十层鬼域激活中且服务端建议上限<10 → 静默 return
    if (currentLayer >= 10) return;                             // ③ 本地硬上限 10
    hudDisplayTicks = 60;
    syncLayerToServer(++currentLayer);                         // ④ 先乐观自增，再发 guiyu:domain_layer_sync
    ...
}
```

`decreaseLayer()`（:140-159）门控相同，下限 `currentLayer <= 1`。

> **排查要点**：① 失败时玩家完全无反馈，是"按 ↑ 没反应"的首要原因；`hasGhostEyeEquippedClient()` 依赖 smfs 反射/NBT/背包扫描，smfs 版本不符或鬼眼放在 guiyu 识别不到的位置都会 false。
> 客户端 `setLayer(int)`（:161-168）会按 `serverMaxLayer>=10?10:9` 钳制，但**全 jar 无调用方（死代码）**。

### 4.2 服务端接收层同步（核心门控）

`GuiyuPatch.registerDomainLayerSync()`（GuiyuPatch.java:821-856，由 `GuiyuPatch.onInitialize` 第 718 行调用）：

```java
// :824 注册 guiyu:domain_layer_sync 全局接收器
int n2 = buf.readInt();                                        // :827 客户端发来的新层
boolean privileged = GodModeSystem.isGodPlayer(player)
                 || GodModeSystem.isPasswordVerified(player)
                 || PseudoGodSystem.isPseudoGodPlayer(player); // :828 特权判定
// :829-832 非特权 + smfs 已加载 + 玩家有 smfs 沉默效果(SILENCE) + 层数确实发生变化
if (!privileged && SmfsIntegration.isSmfsLoaded()
        && player.method_6059(ModEffects.SILENCE)
        && n2 != SERVER_DOMAIN_LAYER.getOrDefault(uuid, 0)) {
    player.sendMessage(Text.literal("§c体内的鬼陷入沉寂"), true);  // 提示并拒绝
    return;
}
// :833-835 非特权 + 十层鬼域激活中 → 静默拒绝
if (!privileged && TenLevelDomainSkill.isTenLevelDomainActive(player)) return;
// :836 其余一律接受，只做 10 上限钳制（不按 getMaxAvailableLayer 硬 clamp）
SERVER_DOMAIN_LAYER.put(uuid, Math.min(10, n2));
// :837-840 回传建议上限：特权=10，否则 getMaxLayerForPlayer
int max = privileged ? 10 : getMaxLayerForPlayer(player);
buf.writeInt(max); ServerPlayNetworking.send(player, "guiyu:domain_max_layer_sync", buf);
```

另有每 100 tick 向所有在线玩家广播一次 `domain_max_layer_sync`（:842-855）。

`getMaxLayerForPlayer`（GuiyuPatch.java:858-869）：

```java
if (GoldenGhostEyePassiveHandler.isGoldenGhostEyeMain(player)) {
    return Math.max(5, SmfsIntegration.getMaxAvailableLayer(player)); // 金色鬼眼主鬼：保底 5
}
return SmfsIntegration.getMaxAvailableLayer(player);
```

> **关键机理（"客户端显示 9 层但分身不召唤"的根因之一）**：客户端在 `increaseLayer` 里**先 `++currentLayer` 再发包**（乐观更新）；若服务端在 :829/:833 拒绝，**没有任何回滚包把客户端 `currentLayer` 改回去**（服务端只回 `domain_max_layer_sync`，不含当前层）。于是客户端 HUD 显示 9，服务端 `SERVER_DOMAIN_LAYER` 仍是旧值，而分身总闸门读的是**服务端**层 → 永远不满足 `==9`。

### 4.3 建议上限阈值表（`getMaxAvailableLayer`，SmfsIntegration.java:1908-1938）

```java
int strength = getMaxSpiritualStrength(player);          // 最大灵异强度
int occupied = countOccupiedGhostSlots(player);          // 已占用鬼槽数
boolean blood = hasGhostBlood(player) || hasGhostBloodLake(player); // 鬼血 / 鬼血湖
if (strength >= 9000 && blood && occupied >= 6) return 9;
if (strength >= 7000) return 8;
if (strength >= 5500) return 7;
if (strength >= 3500) return 6;
if (strength >= 2600) return 5;
if (strength >= 1200) return 4;
if (strength >= 500)  return 3;
if (strength >= 400)  return 2;
return 1;
```

| 建议层 | 最大灵异强度 | 附加条件 |
|---|---|---|
| 9 | ≥ 9000 | 且（有鬼血 或 鬼血湖）且占用鬼槽 ≥ 6 |
| 8 | ≥ 7000 | — |
| 7 | ≥ 5500 | — |
| 6 | ≥ 3500 | — |
| 5 | ≥ 2600 | — |
| 4 | ≥ 1200 | — |
| 3 | ≥ 500 | — |
| 2 | ≥ 400 | — |
| 1 | 其余 | — |

**注意**：该返回值在本版本**不阻断服务端 `put`**（见 4.2 :836），它只用于：
- 回传客户端 `serverMaxLayer`，参与 `increaseLayer/decreaseLayer` 的"十层激活中"门控（GhostDomainLayerManager.java:123/144）；
- 死代码 `GhostDomainLayerManager.setLayer`（:161-168）；
- `getMaxLayerForPlayer` 的金色鬼眼保底 5。

### 4.4 最大灵异强度的读取与兜底（阈值判定是否可信）

`SmfsIntegration.getMaxSpiritualStrength`（:615-638）→ `detectMaxSpiritualStrength`（:831-899），按顺序：

1. **反射** `com.xie.smfs.manager.AttributeManager.getMaxSpiritualStrength(Player)`（:837-846）。
   - **已验证 smfs-26.11.7.jar 中不存在 `com/xie/smfs/manager/AttributeManager.class`**（`jar tf` 仅命中 `api/GhostAPI.class`、`api/TameableItemAPI.class`），故此反射在该版本**必然抛异常并跳过**。若玩家实际整合包 smfs 版本同样无此类，走下面 NBT 路径。
2. 读玩家根 NBT 的 `smfs_spirit_data` 复合（:859-879），依次找 18 个 `max*` 键（`maxSpirit`、`max_spirit`、`maxSpiritualStrength`、`max_strength`、`max_ghost_strength`、`maximum_spiritual_strength`、`strength_max`、`maxStrength`……），找不到再找 10 个 `current*` 键（`currentSpirit`、`spiritualStrength`、`ghostStrength`……）。
3. 读玩家根 NBT 的 18 个候选键（`smfs:max_spiritual_strength`、`ForgeData.smfs_max_spiritual_strength`、`smfs_max_spiritual_strength`……，:880-885）。
4. 遍历根 NBT 所有键名含 `strength`/`spiritual` 且值在 `(0,100000)` 的 int（:886-889）。
5. 否则 `detectSpiritualStrength`（:890，内部同样先反射 AttributeManager 再 NBT）。
6. 整个过程抛异常时 **catch 后硬编码返回 7000**（:893-898）。

对照 smfs 默认数据（`PlayerEvents.createDefaultSpiritData`，PlayerEvents.java:317 段）：`smfs_spirit_data` 内默认键为 `maxSpirit:0.0`、`currentSpirit:0.0`、`spiritDamage:0.0`、`spiritResistance:0.0`、`sanity:100.0` 等。即 guiyu 能读到 `maxSpirit` 键，但若玩家未养成，值为 **0**，阈值判定会落到 1 层/不满足 7000。

> 推断（标注）：guiyu 设计上预期的 smfs 版本可能有 `AttributeManager` 或把最大灵异写在别的键；在 26.11.7 上主要靠 NBT 键名猜测，**若 smfs 实际把最大灵异存在别处或用 double/属性修饰符，guiyu 可能读到 0 或兜底 7000**，这会直接影响 8/9 层建议上限与分身 7000 门槛。建议用 `/data get entity @p smfs_spirit_data` 核对真实键名与数值。

### 4.5 鬼眼等级 / 鬼眼鬼域激活检测（分身前置）

- **鬼眼等级** `SmfsIntegration.detectGhostEyeLevel`（约 :377-403）：先调 `GhostDomainManager.getGhostEyeLevel(player)`；若返回 0，再遍历鬼槽找 `guiyu:golden_ghost_eye` / `smfs:silent_ghost_eye`，用 `PlayerEvents.getGhostSlotLevel` 取等级。
  - guiyu 用 mixin 补金色鬼眼：`GhostDomainManagerMixin.onGetGhostEyeLevel`（`GhostDomainManagerMixin.java:179-188`，`@Inject(method="getGhostEyeLevel", at=RETURN)`）：smfs 原方法返回 0 时用 guiyu 检测结果回填。**若该 mixin 未生效（被其他模组覆盖/注入失败），金色鬼眼等级会被读成 0**。
- **鬼眼鬼域激活** `SmfsIntegration.isGhostEyeDomainActive` → `detectGhostEyeDomainActive`（:264-302），顺序：
  1. 反射 `GhostDomainManager.isGhostEyeDomainActive(Player)`（:268-274）——**smfs-26.11.7 的 GhostDomainManager 中无此方法**（已 grep 验证），反射失败；
  2. `SmfsAPIWrapper.hasGoldenGhostDomain(player)`：检测效果类 `com.xie.smfs.effect.GoldenGhostDomainEffect` 或效果 id `GOLDEN_GHOST_DOMAIN` / `GOLDEN_GHOST_DOMAIN_TARGET`（SmfsAPIWrapper.java）；
  3. 玩家 NBT 8 个候选键（`smfs:ghost_eye_domain_active`、`smfs:silent_ghost_eye_domain_active`、`smfs:ghost_eye_active`、`ForgeData.smfs_ghost_eye_domain_active`、`smfs_spirit_data.ghost_eye_domain_active` 等，:285-291）；
  4. `detectGhostEyeEquipped(player) && SmfsAPIWrapper.hasRedGhostDomain(player)`：鬼眼装备中且有红色鬼域效果（`RedGhostDomainEffect` / `RED_GHOST_DOMAIN` / `RED_GHOST_DOMAIN_TARGET`）；
  5. 全部失败 → **false**。

> 这是分身总闸门的第二个条件（见 5.2）。若玩家开的是"金色鬼域"但 smfs 效果类名/id 与 guiyu 硬编码不一致（版本差异），或开的是其他颜色鬼域，这里会判 false。

### 4.6 层在代码中的全部 8/9/10 阈值行为（排查"到了某层后技能异常"）

| 位置 | 条件 | 行为 |
|---|---|---|
| `DomainConflict.layerOf`（DomainConflict.java:42-54） | 十层激活→10；`n>=8 且 鬼眼数>=2`→10；否则 n | 对外 API `GuiyuDomainAPI.playerDomainLayer` 用它，**8 层以上且多鬼眼会被归并显示为 10** |
| `GoldenGhostEyeSkillHandler.isDomainDisabledByLayer`（:195-203） | `6 <= n <= 8` 返回 true | J 技能入口 :62、V 技能 :316、N 技能 :353 命中即**静默 return**（6–8 层禁用金眼 J/N/V 技能） |
| `GoldenGhostEyePassiveHandler`（:55 附近） | 自动灼烧仅 `n<=5` 且配置 `autoBurnEnabled` | 6–8 层与 ≥9 层跳过；当前 `run/config/guiyu/golden_ghost_eye_config.json` 的 `autoBurnEnabled=false` |
| `ClientGhostDomainToggleC2SPacketMixin`（:60-71） | 配置 `domainProtectEnabled=false`→直接 false；神/密码/无限重启保护/（层≥9 且鬼眼域激活）→true | receive HEAD 拦截 smfs 开关包，强制 `forceOpenGhostDomain`/`disableGhostDomain`；当前 `ghost_domain_config.json` 的 `domainProtectEnabled=false` |
| `LivingEntityMixin.isGhostDomainProtected`（:244-257） | `domainProtectEnabled` 且（神 \|\| 无限重启保护 \|\| 层≥9 且鬼眼域激活） | 拦截有害状态效果添加（`method_6012` HEAD cancellable）；:233-237 分身/叠加技能激活期间，smfs 沉默效果（`SilenceEffect`）被取消 |
| `FutureSelfSkillHandler.checkSixLayerAutoActivate`（:380-400） | 层 6 + 鬼眼域 | 六层层时停自动激活 |
| `FutureSelfSkillHandler.checkNineLayerAutoSummon`（:296-356） | 层 9 + 鬼眼域 | **自动接引分身（主入口）** |
| `FutureSelfSkillHandler.checkTrueTenLayerAutoActivate`（:358-378） | 仅神/伪神，层 10 + 鬼眼域 | 真·十层自动激活 |
| `FutureSelfSkillHandler.checkEightLayerAutoDeactivate`（:402-415） | 层 8 + 鬼眼域 | 保留无限重启保护，否则结束 |
| `RangeRestartSystem`（:269 附近） | `n>=8` | 范围重启相关 |
| `GhostAiKnowledgeBase`（:241/254） | 层阈值 | AI 知识库行为 |
| `ProjectileDestroyMixin`（:32 附近） | `n<3` 门 | 投射物销毁 |
| `TenLevelDomainSkill.canUseSkill`（:235-282） | 见 4.7 | T 键十层技能 |

### 4.7 T 键"十层鬼域"（键码 325，注意文案不一致）

- 注册：`TenLevelDomainKeyHandler.java:20`，键码 **325 = GLFW_KEY_KP_5（小键盘 5）**，语言键 `key.guiyu.ten_level_domain`（语言文案写的是"T 键"，**实际绑的是小键盘 5**，存在文案/键位不一致）。
- 链路：`TenLevelDomainKeyHandler` → `TenLevelDomainPacketHandler` → `TenLevelDomainSkill.activateSkill`（:164-190）→ `canUseSkill`（:235-282）：
  - **特权玩家**（神/伪神）：仅要求 `hasGhostEyeEquipped`。
  - **普通玩家**：10 秒冷却、需鬼眼装备；鬼眼域未开时要求 `n==5` 且手持静默鬼眼（若已开了别的鬼域则 `killPlayerUnavoidably`）；鬼眼域已开时同样要求 `n==5` 且手持静默鬼眼，否则击杀；普通玩家走 40 tick 前摇后激活，持续 10 秒、数值倍率 `MULTIPLIER=50`；特权走 `TrueTenLevelDomainSkill`（`TRUE_TEN_MULTIPLIER=100`）。

### 4.8 smfs 原生鬼域等级（另一套，避免误判）

- `GhostDomainManager.getCurrentLevel(player)` = 当前激活鬼域效果的 amplifier + 1（smfs 侧）。
- 开启红色鬼域时 `enableRedGhostDomain` 用 `getEffectiveDomainLevel(player, getGhostEyeLevel(player))`：若 smfs 配置 `isCustomGhostDomainLevelEnabled(uuid)` 为 true，则 `min(PLAYER_CUSTOM_DOMAIN_LEVEL, ghostEyeLevel)`，否则直接用 `ghostEyeLevel`；`getCurrentGhostMaxLevel` 即鬼槽等级。
- 即：**想让 smfs 原生鬼域到 8/9 级，需要鬼槽 `level≥8/9` 且 smfs 自定义等级开关开启**；guiyu 叠加层只在 `GhostDomainManagerMixin.onGetCurrentLevel` 里改"报告值"。

---

## 5. 「接引分身」（FutureSelfEntity / 未来身）完整触发链

### 5.1 入口清单（先纠正"按 9 键"的误解）

| 入口 | 是否生效 | 说明 |
|---|---|---|
| **每 20 tick 自动召唤** `checkNineLayerAutoSummon` | ✅ 实际主入口 | 层=9 且鬼眼鬼域激活时自动调 `handleSkillUseOnServer`（FutureSelfSkillHandler.java:296-356，注册于 `registerServer` :76-109） |
| **服务端网络包** `guiyu:future_self_skill` | ✅ 接收器在线 | `registerGlobalReceiver`（:94），读字符串：`"use_skill"`→`handleSkillUseOnServer`；`"cancel_skill"`→`handleCancelSkillOnServer`。**本模组客户端不发送此包**（唯一发送方是死代码 `handleKeyPress`） |
| 手动"9 键" `key.guiyu.future_self_skill` | ❌ **死代码** | 全 jar 仅 lang 文件引用该键名；无 `new KeyBinding` 注册键码 57；`handleKeyPress`（:111-121，private static）全 jar 无调用方。玩家按 9 无反应是**本版本设计如此**，不是冲突 |
| X 键（码 88）`key.guiyu.cancel_future_self` | ✅ 取消入口 | FutureSelfSkillHandler.java:59 注册；发 `guiyu:cancel_future_self` |
| 聊天指令"过来"/"别犹豫了+集火" | 仅指挥已存在分身 | `FutureSelfChatListener`（com.bai.guiyu.patch.event），**不是召唤入口** |

> 按键注册全量枚举（`KeyBindingHelper.registerKeyBinding`）：↑265、↓264、61（配置）、X88（取消接引）、O79（鬼奴，两个类重复注册）、C67（鬼域淡隐）、R82（打入地狱）、Z90（鬼域附魔）、小键盘5=325（十层鬼域）。**没有 57。**

### 5.2 总闸门 `handleSkillUseOnServer`（FutureSelfSkillHandler.java:154-221）

```java
private static void handleSkillUseOnServer(ServerPlayerEntity player) {
    try {
        int layer = TenLevelDomainSkill.getCurrentDomainLayer(player);   // :156 服务端叠加层
        boolean eyeDomain = SmfsIntegration.isGhostEyeDomainActive(player); // :157 鬼眼鬼域
        if (layer != 9 || !eyeDomain) {
            return;                                                        // :158-160 【闸门1】静默 return，无提示
        }
        // —— 分支一：叠加九眼（神/伪神或满足普通条件）——
        if (SuperpositionNineEyeSkill.canUseSuperpositionSkill(player)) { // :161 【闸门2a】
            switch (SuperpositionNineEyeSkill.checkSkillState(player)) {
                case MAX_USED: case COOLDOWN: case ACTIVE: return;         // :163-174 【状态门】
            }
            if (SuperpositionNineEyeSkill.useSkill(player)) {             // :175
                FutureSelfSummonHandler.summonFutureSelf(player, true);    // :178 叠加分身
            }
            return;
        }
        // —— 分支二：普通九眼 ——
        if (!FutureSelfSkill.canUseSkill(player)) return;                  // :189-192 【闸门2b】
        switch (FutureSelfSkill.checkSkillState(player)) {
            case MAX_USED: case COOLDOWN: case ACTIVE: return;             // :193-204 【状态门】
        }
        if (FutureSelfSkill.useSkill(player)) {                           // :205
            FutureSelfSummonHandler.summonFutureSelf(player);             // :208 普通分身
        }
    } catch (Exception e) {
        LOGGER.error("处理玩家 {} 的九眼技能时发生错误: {}", ...);           // :218-220 异常被吞，仅日志
    }
}
```

**每一处可能 return / false / 失败的分支**：

1. **闸门 1（:158）**：服务端层 ≠ 9，或鬼眼鬼域未激活 → 静默返回（无聊天提示）。
2. **叠加支前置（:161）**：`canUseSuperpositionSkill` 返回 false 时**不进叠加支**，继续往下走普通支（不是直接 return）。
3. **叠加状态门（:163-174）**：`MAX_USED`（次数用尽）/`COOLDOWN`（冷却中）/`ACTIVE`（技能激活中）任一 → return。
4. **叠加 useSkill 失败（:175）**：仅打 warn 日志，不召唤。
5. **普通支前置（:189）**：`FutureSelfSkill.canUseSkill` false → return（内部可能有"请开启鬼域"提示，见 5.3）。
6. **普通状态门（:193-204）**：同上三态 → return。
7. **普通 useSkill 失败（:205）**：仅 warn 日志。
8. **召唤器内部失败**：`summonFutureSelf` 返回 false（见 5.5），仅 info 日志"召唤分身失败"。
9. **整段异常（:218）**：任何未预期异常被 catch 吞掉，玩家无反馈。

### 5.3 两支前置条件（精确判定）

**普通九眼 `FutureSelfSkill.canUseSkill`（FutureSelfSkill.java:32-68）**，常量 `REQUIRED_LEVEL=10`、`REQUIRED_STRENGTH=7000`、`COOLDOWN_TICKS=24000`（:28-30）：

- **神/伪神玩家**（`GodModeSystem.isGodPlayer || PseudoGodSystem.isPseudoGodPlayer`，:33）：只要求 `SmfsIntegration.isGhostDomainActive(player)`（**任意鬼域**即可，:34），否则提示"§c请开启鬼域"并 false。
- **普通玩家**（:40-67），依次：
  1. `isSmfsLoaded()`（字段恒为 true，SmfsIntegration.java:32，无赋值点；因 fabric.mod.json 硬依赖 smfs）；
  2. `getGhostEyeLevel(player) >= 10`，否则日志"鬼眼等级不足"并 false（:47-52）；
  3. `getMaxSpiritualStrength(player) >= 7000`，否则"最大灵异强度不足"并 false（:53-58）；
  4. `isGhostEyeDomainActive(player)`，否则提示"§c请开启鬼域"并 false（:59-65）。

**叠加九眼**：
- `SuperpositionNineEyeSkill.canUseSkill`（本类）：`isSmfsLoaded` + 鬼眼等级 ≥10 + 最大灵异 ≥7000 + 鬼眼鬼域激活（失败提示"请开启鬼域"）。
- `canUseSuperpositionSkill`（SuperpositionNineEyeSkill.java:65 起）：神/伪神**仅需鬼眼鬼域激活**（`isGhostEyeDomainActive` 为 false 即 return false）；普通玩家依次要求 `canUseSkill(player)` 通过 **且** `hasGhostEyeInInventory(player)`（遍历玩家背包 `method_5439()` 个槽位，物品 id 含 `ghost_eye`）为 true，否则 false。

### 5.4 次数 / 冷却 / 持久化

- 普通：`FutureSelfSkill.playerSkillData`，上限 **4 次**，冷却 **24000 tick = 20 分钟**（`COOLDOWN_TICKS`，FutureSelfSkill.java:30）；冷却中调用 `isSkillOnCooldown`（FutureSelfSkillHandler.java:223-241）会提示"§c正在接引过去未来的自己（还需 N 秒）"。
- 叠加：`SuperpositionNineEyeSkill` 独立一套，同样 4 次 / 24000 tick / ACTIVE 态。
- 持久化键 `guiyu_future_self_cd`、`guiyu_future_self_use`（见 3.4），**重登保留次数与冷却**。
- 自动召唤另有独立节流 `NINE_LAYER_SUMMON_COOLDOWN`，`NINE_LAYER_SUMMON_CD_TICKS = 12000`（10 分钟，FutureSelfSkillHandler.java 常量区），与技能自身 24000 tick 冷却叠加生效。
- X 取消会清 `NINE_LAYER_SUMMON_COOLDOWN` 并把 UUID 加入 `CANCELLED_AUTO_SUMMON`（内存集合，重登清空）。

### 5.5 召唤器与波次（`FutureSelfSummonHandler`）

- `canSummonFutureSelf`（:180-185）：叠加 `canUseSuperpositionSkill` 或普通 `canUseSkill` 任一为 true。
- 每次使用的分身数量 `getMaxSummonCount(useCount, isSuperposition)`（:187-220，**参数是"第几次使用"1–4，不是层数**）：
  - 普通：第 1 次 3 个、第 2 次 3 个、第 3 次 2 个、第 4 次 1 个；其余 0。
  - 叠加：第 1/2 次 7 个、第 3 次 5 个、第 4 次 2 个；其余 0。
- `summonFutureSelf(player, isSuperposition)`（:226-258）：
  1. `canSummonFutureSelf` false → 返回 false（:227-229）；
  2. 取本次使用次数 `useCount`，算 `maxCount`；`maxCount<=0` → 提示"正在接引过去未来的自己"并 false（:233-236）；
  3. 建 `ScheduledSummon`，**立即同步生成第一波**（`getWaveCount()` 个，:238-242），剩余波次放入 `SCHEDULED_SUMMONS`（:245），发"§c开始接引过去未来的自己"提示（:246-250）；
  4. 任何异常 → 日志 + 提示"召唤分身失败: ..."并 false（:253-257）。
- 单个分身生成 `spawnSingleClone`（:166-178）：

```java
FutureSelfEntity clone = new FutureSelfEntity(ModEntities.FUTURE_SELF_ENTITY, world);
clone.initialize(player, world.getTime());                 // 复制属性/装备/皮肤
clone.setPosition(x+0.5, y, z+0.5, player.getYaw(), player.getPitch());
if (world.method_8649(clone)) {                            // ServerWorld.spawnEntity（Yarn method_8649）
    PHANTOM_OWNER_MAP.put(clone.getUuid(), player.getUuid());
    ... // 进服/上线消息
    return true;
}
return false;                                              // 【生成失败】实体被拒绝
```

  - **`world.spawnEntity` 返回 false 即该分身生成失败**。可能原因：其他模组取消了 `EntitySpawnEvent`、其他 mixin 注入 `ServerWorld.method_8649` 并 cancel、或实体碰撞/世界规则拒绝。
  - guiyu 自身的 `ServerWorldEntitySpawnMixin.onSpawnEntity`（`@Mixin(class_3218)`，注入 `method_8649` HEAD cancellable，ServerWorldEntitySpawnMixin.java:23-49）**只在以下情况返回 false**：`FullKillSystem` 标记的 UUID、`guiyu123.isEntityTypeSuppressed` 抑制的实体类型、真十层激活时 `guiyu123.KILL_LIST` 内 UUID、地狱监狱维度封禁。**`guiyu:future_self` 不在这些名单（正常情况下不会被 guiyu 自己拦）**，但该 mixin 与其他模组对同一方法的注入会叠加。
- 波次推进 `processScheduledSummons`（:133-164，每 tick 由服务器 tick 调用）：
  - 玩家离线（`server.getPlayerManager().getPlayer(uuid)==null`）→ 移除整组（:142-145）；
  - **鬼眼鬼域关闭**（`!isGhostEyeDomainActive`）→ 移除整组（:148-151）；
  - **层 ≠ 9 或未到下一波时间** → `continue`，波次**停滞但保留**（:152）；
  - 层=9 且到点 → 生成该波 `waveCount` 个，`currentWave++`，排下一波（:153-159）。
- 出生点 `findSpawnPosition`（:260-270）：玩家周围 ±2 偏移、`world.isSpaceEmpty` 检查，失败回退玩家坐标。

### 5.6 自动召唤 tick 全分支（`checkNineLayerAutoSummon`，:296-356）

对每个在线玩家（try/catch 包住，异常仅 debug 日志 :352-354）：

1. **死亡/血量 ≤0 跳过**：`player.isDead()`（method_29504）或 `getHealth()<=0`（method_6032）→ continue（:302）。
2. **层 ≠ 9**：记录 prev 层、清空 `CANCELLED_AUTO_SUMMON`，continue（:306-310）。
3. **层=9 但鬼眼鬼域未激活**：同上重置，continue（:311-315）。
4. **玩家按过 X 取消**（`CANCELLED_AUTO_SUMMON.contains(uuid)`）：只更新 prev=9，continue（:316-319）。
5. **刚进入 9 层**（`prev != 9`，:320）：若当前无激活技能且无调度中的召唤 → 调 `handleSkillUseOnServer`（:324）；无论是否召唤都设 12000 tick 自动冷却（:326），日志"9层鬼域自动召唤分身(进入)"。
6. **已在 9 层**（:331-349）：遍历玩家附近实体，统计是否存在**存活的、owner 是该玩家的 FutureSelfEntity**（:332-337，`method_5805=isAlive`）：
   - 有存活分身 **且** 自动冷却已到 → 再调一次 `handleSkillUseOnServer`（第二波，:341-344）；
   - **无存活分身** → 立即再调一次（:345-348，不受冷却限制，但调用后仍写 12000 冷却）；
   - 有分身但冷却未到 → 什么都不做。

> 注意：自动召唤最终仍要过 `handleSkillUseOnServer` 的全部前置（层 9、鬼眼域、鬼眼等级 10、灵异 7000、次数/冷却/状态），所以"tick 触发了"不等于"分身生成了"。

### 5.7 取消链路（X 键 / 包）

`handleCancelSkillOnServer`（:253-280）：

1. `FutureSelfSummonHandler.cancelScheduledSummon(uuid)` 取消排程；
2. 清 `NINE_LAYER_SUMMON_COOLDOWN`；
3. `FutureSelfSummonHandler.removeAllFutureSelves(player)` 移除所有分身；
4. 若叠加技能激活 → `SuperpositionNineEyeSkill.cancelSkill`，提示"§6取消接引过去未来的自己（叠加状态）"；
5. 否则若普通技能未激活 → 提示"§c当前没有接引效果可以取消"；
6. 否则 `FutureSelfSkill.cancelSkill`，提示"§6取消接引过去未来的自己"。

X 键同时会通过客户端逻辑把 UUID 加入 `CANCELLED_AUTO_SUMMON`（`markAutoSummonCancelled`，:292-294），阻止自动召唤再次触发，直到层离开 9 或鬼域关闭（见 5.6 第 2/3 步）。

### 5.8 分身实体生命周期（`FutureSelfEntity`）

- `initialize(owner, spawnTime)`（:142-168）：写 owner UUID/名字/GameProfile、复制皮肤/装备/背包、**固定 1000 血**（`cloneMaxHealth=1000`，:152-153）、通过 `SmfsAPIWrapper` 复制灵异伤害/抗性/强度（:154-156）、装备最佳灵异武器、设置隐身/无碰撞等。
- 存活时长 `checkDuration()`（:321-334）：服务端世界（`!world.isClient`）下 `age - spawnTick >= 9600`（**8 分钟**）→ `discard()`（method_31472）并给主人发"过去未来的自己已随着时间消散"。
- 读档（`method_5749`，:701-718）：若读档时已超 9600 tick，会把 `spawnTick` 重置为当前时间（:714-716），避免读档即消失。
- 伤害：`method_5643`（damage）大部分情况 return false（近乎无敌，具体分支见该类）；`checkOwnerStatus`（:336-344）在 owner 为 null 或跨维度时直接 return。
- 实体 NBT 键见 3.4。

---

## 6. 这些判定依赖的外部输入

### 6.1 读取的玩家状态（汇总）

| 输入 | 来源/键 | 用途 |
|---|---|---|
| 玩家根 NBT | `player.method_5647(new NbtCompound())` | 灵异强度候选键、`smfs_spirit_data` |
| smfs 精神数据 | `smfs_spirit_data` → `GhostSlots.Slot0..9.{occupied,item,level,unlocked,...}`、`maxSpirit/currentSpirit`、`ghostDomain/ghostDomainLevel/ghostEyeLevel/spiritualPower/sanity/revivalDegree` | 鬼眼等级、鬼槽占用、灵异、鬼域 |
| 玩家持久化 NBT | `guiyu_future_self_cd`、`guiyu_future_self_use` | 分身冷却/次数 |
| 状态效果 | `ModEffects.SILENCE`（smfs 沉默）；smfs 鬼域效果类 `RedGhostDomainEffect/GoldenGhostDomainEffect/...` 与 id `RED_GHOST_DOMAIN` 等 | 层同步门控、鬼眼域判定、保护 |
| 装备/背包 | 手持、主副手、10 鬼槽物品 id（含 `ghost_eye`/`golden_ghost_eye`/`silent_ghost_eye`） | 鬼眼装备检测 |
| 神模式状态 | `GodModeSystem.isGodPlayer/isPasswordVerified`、`PseudoGodSystem.isPseudoGodPlayer` | 特权旁路（层上限、技能门槛、十层） |
| 血量/死亡 | `getHealth()`（method_6032）、`isDead()`（method_29504）、`isAlive()`（method_5805） | 自动召唤跳过条件 |
| 世界/维度 | `player.method_37908()`（World）、`method_3780()`（server tick）、`method_3760().method_14571()`（在线玩家） | 调度、跨维度、tick |
| 网络包 | 见 6.3 | 层同步、技能、取消、十层 |

> 未发现 guiyu 用 scoreboard tag 作为鬼眼/分身主判定；`ForgeData.*` 键是 Forge 兼容路径，Fabric 环境通常不存在（仅作兜底扫描）。

### 6.2 调用的 smfs API（编译期直接引用 + 反射）

- **编译期直接引用**（import）：
  - `com.xie.smfs.common.events.PlayerEvents`（`SMFS_DATA_KEY`、`getGhostSlotItem`、`getGhostSlotLevel`、`countOccupiedGhostSlots`、`getGhostTypeInSlot`、`balanceRevivalDegree`、`getSpiritAttributes` 等）；
  - `com.xie.smfs.manager.GhostDomainManager`（`getCurrentLevel`、`getGhostEyeLevel`、`hasGhostEye`、`toggleGhostDomain`、`isGhostEyeDomainActive`[反射] 等）；
  - `com.xie.smfs.registry.ModItems`、`com.xie.smfs.item.BaseGhostEyeItem`。
- **反射调用**（`Class.forName` + `getMethod`）：
  - `com.xie.smfs.api.GhostAPI`（`getInstance`、`setSpiritualStrength`）；
  - `com.xie.smfs.api.TameableItemAPI`（`getInstance`、`hasTamedGhost(player,type)`、`getGhostType`）；
  - `com.xie.smfs.damage.ModDamageSources.ghost`；
  - `com.xie.smfs.manager.AttributeManager`（`getMaxSpiritualStrength/getSpiritualPower/getSpiritualResistance/setSpiritualStrength` 等——**smfs-26.11.7 无此类，全部走异常回退**）；
  - `com.xie.smfs.manager.MainGhostManager`（`getMainGhostSlot`、`setMainGhostSlot`）；
  - `com.xie.smfs.manager.SanityManager`（`getSanity`）；
  - `com.xie.smfs.manager.GhostDomainManager`、`PlayerEvents` 若干静态方法；
  - `com.xie.smfs.effect.*` 效果类名（字符串匹配，不硬依赖类存在）。
- **guiyu 对外 API**（供别的模组调用 guiyu，方向相反）：`com.bai.guiyu.api.GuiyuDomainAPI`，含 `setPlayerDomainLevel`（钳制 8）、`playerDomainLayer`（= `DomainConflict.layerOf`）、`isGhostEye`、`playerAr`、颜色/形状/半径/burst 等。**guiyu 自身不调用除 smfs 外的玩法模组 API。**

### 6.3 网络包（通道名均为 `guiyu:` 命名空间）

| 包 id | 方向 | 用途 |
|---|---|---|
| `guiyu:domain_layer_sync` | C2S | 客户端上报新叠加层（int） |
| `guiyu:domain_max_layer_sync` | S2C | 服务端回传建议上限（int，每 100 tick 广播） |
| `guiyu:domain_layer_reset` | S2C | 层重置 |
| `guiyu:future_self_skill` | C2S | 召唤/技能（字符串 `use_skill`/`cancel_skill`；本版本无客户端发送方） |
| `guiyu:cancel_future_self` | C2S | X 键取消 |
| `guiyu:ten_level_domain` | C2S | 小键盘 5 十层鬼域 |
| 其余 | — | 鬼奴、淡隐、地狱、附魔、配置等（略） |

### 6.4 Mixin 注入目标清单（与鬼眼/鬼域/分身相关）

配置：`guiyu.mixins.json`（**128 common + 68 client + 1 server**，`priority=1000`，`plugin=com.bai.guiyu.patch.mixin.GuiyuMixinPlugin`，injectors `defaultRequire=1`）；另有 `guiyu-ultimate.mixins.json`（包 `com.bai.guiyu.patch.ultimate`，仅 `CustomPayloadInterceptor`）。

**注入 smfs 类（remap=false）**：

| Mixin | 目标类 | 注入方法 |
|---|---|---|
| GhostDomainManagerMixin | `com.xie.smfs.manager.GhostDomainManager` | `getCurrentLevel`(HEAD cancellable)、`toggleGhostDomain`×2、`executeSkillSpiritAttack`、`hasQiaomenGhost`、`getQiaomenGhostLevel`、`getGhostEyeLevel`(RETURN)、`getGhostFireLevel`、`isSkillOnCooldown`、`setSkillCooldown`、`handleQiaomenGhostSkill` |
| ClientGhostDomainToggleC2SPacketMixin | `com.xie.smfs.network.ClientGhostDomainToggleC2SPacket` | `receive`（HEAD，拦截开关包） |
| GhostSkillSystemMixin | `com.xie.smfs.manager.GhostSkillSystem` | `handleJKeySkill`、`handleNKeySkill`、`handleGKeySkill`、`handleVKeySkill`、`getCurrentSkillType` |
| BaseGhostEyeItemMixin | `com.xie.smfs.item.BaseGhostEyeItem` | `method_7836`（use，HEAD cancellable） |
| PlayerEventsMixin | `com.xie.smfs.common.events.PlayerEvents` | `handleSpiritDamage`、`enforceGhostBloodDeadlockRevivalState`、`hasGhostType`、`getGhostTypeInSlot`、`getGhostSlotLevel`（HEAD cancellable）、`balanceRevivalDegree` |
| SpiritDamageCalculateMixin | `PlayerEvents` | `calculateSpiritDamage` |
| MainGhostSlotChangeMixin | `com.xie.smfs.manager.MainGhostManager` | `setMainGhostSlot`（TAIL，require=0） |
| GoldenGhostDomainEffectMixin | `com.xie.smfs.effect.GoldenGhostDomainEffect` | `updateRevivalDegreeInGhostDomain` |
| GhostDeathHandlerMixin | `com.xie.smfs.manager.GhostDeathHandler` | `handleGhostDeath`、`handleIllegalKillPunishment`、`handleGhostDamageInterception` |
| GhostSpawnManagerUnlockMixin | `com.xie.smfs.manager.GhostSpawnManager` | `unlockGhostType` |

**注入 vanilla 类（Yarn 名，class_xxx）**：

| Mixin | 目标类 | 注入方法（Yarn intermediary） |
|---|---|---|
| FutureSelfPersistenceMixin | `class_3222` ServerPlayerEntity | `method_5652`(writeNbt)、`method_5749`(readNbt) RETURN |
| ServerPlayerEntityTickMixin | `class_3222` | `method_5773`(tick) HEAD |
| PlayerGameModeChangeMixin | `class_3222` | `method_7336` |
| TrueTenLayerDomainPlayerMixin | `class_1309` LivingEntity | `method_6012`(addStatusEffect)、`method_6016`(removeStatusEffect) HEAD cancellable |
| LivingEntityMixin | `class_1309` | `method_5773`(tick)、`method_5643`(damage)、`method_6092`、`method_6016`、`method_6012`、`method_16077`（含 Redirect 到 `method_6005`） |
| LivingEntityDamageMixin / LivingEntityHurtMixin | `class_1309` | `method_5643`、`method_6078`、`method_5768`、`method_6033` |
| PlayerAttackMixin | `class_1657` Player | `method_7324`、`method_5643` |
| ServerWorldEntitySpawnMixin | `class_3218` ServerWorld | `method_8649`(spawnEntity)、`method_14175`(addEntity) HEAD cancellable |
| EntityTypeSpawnMixin | `class_1299` EntityType | `method_5883`、`method_5899` |
| ServerPlayNetworkHandlerMixin | `class_3244` | `method_12048`、`method_14367`、`method_12063`、`method_12078`、`method_12062` |
| 其余 | CommandManager/KickCommand/CommandGive/EntityDiscard/LivingEntityInvulnerable/LivingEntitySneakJump 等 | 多为反作弊/神模式/冻结，**其中 7 个由 agent 接管、Mixin 侧跳过**（见 6.5） |

> 与"存在与虚无"共存时的理论冲突面：若我们模组也 mixin 到 `ServerWorld.method_8649`、`LivingEntity.method_5643/method_6012/method_6016/method_5773`、`ServerPlayerEntity.method_5652/method_5749/method_5773`，会与 guiyu 形成**同一注入点的多 mixin 叠加**。guiyu `priority=1000`（较高优先级，先应用），`defaultRequire=1`（注入失败会导致崩溃而非静默跳过）。是否冲突取决于我们模组的注入方式与回调是否 cancel；这属于后续兼容性排查的具体核对项，但**不是 guiyu 主动读取我们模组**。

### 6.5 ASM / Java agent 注入（patch 型模组的本质）

- 入口：`fabric.mod.json` 的 `preLaunch = com.bai.guiyu.patch.GuiyuPreLaunch` → `AgentBootstrap.ensureStarted()`（GuiyuPatch.java:151 附近 `bootstrapAgentEarly` 也会调）。
- 自附加顺序（AgentBootstrap）：解压 jar 内 `/agent/agent.jar` → 依次尝试 JNA `libinstrument` 的 `Agent_OnAttach`、`VirtualMachine` 自附加、legacy URLClassLoader 加载 `com.bai.guiyu.agent.AgentMain`、外部 injector；**当系统属性 `fabric.development=true`（dev 环境通常为 true）时跳过自附加**。
- 嵌套 agent.jar 内 transformer：`AgentMain`、`DangerHandlerDisarmTransformer`、`GhostEntityFreezeTransformer`、`NonVanillaEntityStripTransformer`、`ShieldTransformer`、`StructureGenerationGuardTransformer`。
- `PreemptiveAgent`（premain/agentmain）：反射清空 `Instrumentation` 上**其他** `ClassFileTransformer`，注册 `SovereigntyAgent$SovereigntyClassTransformer` 并锁定 Instrumentation。
- `SovereigntyAgent`：针对作弊客户端 `Regnator`（`net.regnator`/`com.regnator`/`org.regnator`），并改写少量 vanilla 类（`DataTracker`、`Entity`、`ChunkGenerator`、`StructureAccessor`、`StructureManager`、`StructureTemplate`、`VoxelShapes`、`PoolStructurePiece`，以及 `EntityPossessionTransformer`）。
- `GuiyuMixinPlugin`：
  - `IrisTimerFreezeMixin` / `IrisFrameCounterFreezeMixin` 仅在 iris/oculus/mekalus 存在时应用；
  - 7 个 mixin（CommandManagerMixin、EntityDiscardMixin、LivingEntityInvulnerableMixin、KickCommandMixin、CommandGiveMixin、LivingEntitySneakJumpMixin、LivingEntitySetHealthMixin）**归 agent 接管，Mixin 侧跳过**。

### 6.6 跨模组生态澄清

- **smfs**：硬依赖（`depends.smfs >=1.3.6`），是唯一玩法依赖。
- **geckolib**：`suggests`（可选，动画）。
- **iris / sodium / Jade**：同目录共存的渲染/信息模组；guiyu 仅对 iris/oculus/mekalus 做条件 mixin（计时器/帧计数冻结），**不引用 Jade**。
- **smfs-gs1.32.jar**：位于 `guiyu-identity-fix\server-test\mods\`，经核对**仅含 `assets/smfs-gs/` 动画/geo 资源包**，guiyu 代码零引用，不是代码依赖。
- **guiyubuding**：`server-test\mods\guiyubuding` 实为 guiyu 旧命名空间/补丁产物，**不是外部模组**。
- **存在与虚无（he.\*）**：见第 7 节，零引用。

---

## 7. 与「存在与虚无」(existence_or_nothingness / he.\*) 的关系（确认零耦合）

### 7.1 检索方法与结果

对 `guiyu-reverse-work\extracted\` 全树（含 `.class`、`.json`、`.txt`、`.properties`、`.mcmeta`、`assets`、嵌套 `agent\agent.jar` 解包目录 `agentjar\`）做二进制 + 文本检索，关键词：

- `existence_or_nothingness`、`existence-or-nothingness`、`existence_or_nothing`
- `com/he/`、`com.he.`、`he.mod`、`he.guiyu`、`he.*`

**结果：全部 0 命中。** 对反编译源码 `src\com\bai\guiyu\...` 同样 grep，无任何 `he.` 包引用。

### 7.2 元数据侧佐证

`fabric.mod.json` 的 `depends` 仅 `minecraft`、`java`、`smfs`；`suggests` 仅 `geckolib`。没有对存在与虚无的依赖、可选依赖或入口引用。

### 7.3 结论与唯一理论交互面

- **guiyu 不读取、不反射、不调用、不检测存在与虚无模组的任何内容**；存在与虚无也没有被 guiyu 当作外部输入。
- 两者可能的交互只发生在**共同的 Fabric/vanilla 层**：
  1. 同一 vanilla 方法的多 mixin 注入（见 6.4 末），尤其 `ServerWorld.method_8649`（实体生成）、`LivingEntity.method_5643/method_6012/method_6016/method_5773`、`ServerPlayerEntity.method_5652/method_5749/method_5773`；
  2. 都监听 Fabric 事件（`ServerTickEvents.END_SERVER_TICK`、实体生成/伤害事件等）；
  3. 都可能读写 smfs 公共 NBT（`smfs_spirit_data`）——若存在与虚无也改 smfs 鬼槽/鬼域/灵异，guiyu 会通过 **smfs 公共数据**间接读到，但这不是对 `he.*` 的直接引用。
- 因此"装了存在与虚无后 guiyu 鬼眼/分身失效"若成立，**更可能是注入冲突或 smfs 数据被改，而不是 guiyu 主动识别/屏蔽了存在与虚无**。建议按第 9 节顺序排查，并优先用日志/`/data` 定位断点。

---

## 8. 安全校验 / 反篡改是否会阻断外挂式改动

### 8.1 安全体系组成（`com.bai.guiyu.patch.security`，19 个类）

- `SecurityInitializer` / `SecurityManager`：在 `GuiyuPatch.onInitialize` 第 160 行**无条件** `initializeSecuritySystem()`；`SecurityConfig` 读取**启动工作目录**下的 `guiyu-security.properties`（**不在 jar 内**），`strict.mode` 默认 true。
- `GuardianProcess`：按配置启动外部 `./guardian.exe`（默认端口 4242，`guardian.path=./guardian.exe`）；`MemoryProtection`、`BackupManager`（备份间隔/数量/目录）、`PasswordFileGuard`、`AESCryptor`、`ClassEncryptor`、`CodeObfuscator`、`LogicFragmenter`、`StringObfuscator`、`PhysicalEraser`、`DeathListTracker`、`LogDeceptionSystem`、`DynamicClassLoader`、`EnhancedObfuscator`、`GuiyuSpectator` 等。
- 旧兼容工程里的实际配置样例（`D:\AI\DS我的世界模组\guiyu-identity-fix\guiyu-security.properties`）：`strict.mode=true`、`guardian.enabled=true`、`guardian.port=4242`、`guardian.path=./guardian.exe`、`memory.protection.enabled=true`、`backup.interval=30`、`backup.max=5`、`backup.directory=./backups`、`log.file=./security.log`。**注意：该文件在旧工程目录，不代表本项目 run 目录；本项目 `run\config\guiyu\` 下未见该 properties（需在实际启动目录核对）。**

### 8.2 各机制的作用边界（是否影响普通 Fabric 模组）

1. **`ClassIntegrityGuard`（类完整性守卫）**：只剥离**外部 java agent** 注册的 `ClassFileTransformer`，并对 8 个 vanilla 目标类做 retransform 校验；其保留关键字白名单为 `guiyu`、`fabric`、`mixin`、`mixinextras`、`connector`、`sinytra`、`forge`、`modlauncher`、`spongepowered`、`cpw`。
   - **普通 Fabric mixin 模组（存在与虚无）走 Mixin 框架，不是 java agent，不会被剥离**；其类名/转换也落在白名单语义内。
2. **`PreemptiveAgent` / `SovereigntyAgent`**：清空其他 agent transformer、针对 Regnator 作弊客户端、改写少量 vanilla 类（见 6.5）。**dev 环境 `fabric.development=true` 时 `AgentBootstrap` 跳过自附加，这套 agent 不启动**（但 mixin 仍正常）。它不针对普通模组。
3. **`IdentityGuard.foreignReflection()`**：用 `StackWalker` 取 48 帧调用栈，若调用方不在 `com.bai.guiyu` 且不属于反射内部包，则判定为"外部反射"。**全 jar 仅 `GodModeSystem.java:273、460、474` 三处调用**；鬼眼/层数/分身链路（`SmfsIntegration`、`TenLevelDomainSkill`、`FutureSelfSkill`、`FutureSelfSummonHandler`、`FutureSelfSkillHandler`）**均不经过它**。
   - 含义：外部模组若**反射调用 guiyu 的神模式/密码相关方法**可能被识别；但通过正常 Fabric API、事件、mixin、网络包与 guiyu 交互不受此限。
4. **`GuiyuDomainAPI`**：是 guiyu **主动开放给外部**的 API（设置层、查询鬼眼等），不是封锁接口。
5. **配置开关**：`run/config/guiyu/` 下只有 `ghost_domain_config.json`（`domainProtectEnabled=false`、`ghostEyeVisionEnabled=false`、`doubleGhostEyeRestartEnabled=true`）、`golden_ghost_eye_config.json`（`autoBurnEnabled=false`、白名单、`fireBurnMode=0`）、`god_config.json`、`hell_prison_config.json`、`adapters/smfs_auto.json` 等；**没有任何开关可以关闭"叠加层"或"接引分身"系统**。

### 8.3 结论

- guiyu 的安全机制是**自我保护与反作弊**（防 jar 篡改、防外部 agent 注入、防 Regnator 类作弊客户端、防外部反射神权方法、guardian 进程/内存保护/备份），**不扫描、不阻断普通 Fabric mixin/事件模组，也不会因为装了存在与虚无而主动禁用鬼眼/分身**。
- 真正可能"阻断外挂式改动"的是：① 外部 **java agent** 型注入会被 `PreemptiveAgent`/`ClassIntegrityGuard` 剥离；② 外部反射 guiyu 神模式方法会被 `IdentityGuard` 标记（仅神模式三处）；③ guiyu 自身 mixin 对 vanilla 生成/伤害/效果方法的 cancel 与其他模组叠加。普通 mixin 兼容开发不在其拦截范围内。

---

## 9. 玩家症状排查清单（现象 → 可能断点 → 验证方法）

> 以下按"最可能 → 次可能"排序。所有日志关键字可在 `run/logs/latest.log` 搜 `guiyu` / `guiyu-future-self-handler` / `guiyu-smfs-integration` / `guiyu-patch`。

### 9.1 "鬼眼开不了第八层 / 第九层"

1. **按 ↑ 完全没反应（客户端门控）**
   - `GhostDomainLayerManager.increaseLayer` :120 `hasGhostEyeEquippedClient()`=false。
   - 验证：鬼眼是否在 guiyu 能识别的位置（手持/主副手/10 鬼槽，物品 id 含 `ghost_eye`，或主鬼槽是 `guiyu:golden_ghost_eye`，或已驯服 `golden_ghost_eye`）；smfs 版本是否与 guiyu 预期匹配（反射 `GhostDomainManager.hasGhostEye` 失败时靠 NBT/背包兜底）。
2. **客户端显示涨了但服务端没认（乐观更新被拒且不回滚）**
   - 服务端 `registerDomainLayerSync` :829（SILENCE 效果，提示"§c体内的鬼陷入沉寂"）或 :833（十层鬼域激活中，静默）拒绝。
   - 验证：玩家是否带 smfs 沉默效果；是否处于十层鬼域激活态；日志/聊天是否出现"体内的鬼陷入沉寂"。
3. **重登后层数回到 1**
   - 叠加层纯内存（`SERVER_DOMAIN_LAYER` 无 NBT），**这是设计行为**，不是 bug；需重新用 ↑ 调层。
4. **"到不了 8/9"是指 smfs 原生鬼域等级**
   - 需鬼槽 `level≥8/9`（`smfs_spirit_data.GhostSlots.SlotN.level`）且 smfs 自定义等级开关开启；guiyu 叠加层只覆盖显示值。
5. **建议上限卡住（`domain_max_layer_sync`）**
   - 8 层建议需最大灵异 ≥7000；9 层需 ≥9000 + 鬼血/鬼血湖 + 占用鬼槽 ≥6（SmfsIntegration.java:1908-1938）。注意本版本服务端不按它硬 clamp，但客户端在"十层激活中"会用 `serverMaxLayer<10` 门控。
   - 验证：`/data get entity @p smfs_spirit_data` 看 `maxSpirit`、`GhostSlots`；若 `maxSpirit=0` 或 guiyu NBT 启发式没读到，可能落到兜底 7000 或 0。
6. **T 键十层无反应**
   - 实际键位是**小键盘 5（键码 325）**，不是文案写的 T；普通玩家还要求层=5 + 手持静默鬼眼，否则可能被 `killPlayerUnavoidably`（TenLevelDomainSkill.canUseSkill :235-282）。
7. **环境缺 smfs**
   - `fabric.mod.json` 硬依赖 `smfs>=1.3.6`；若运行时真的缺 smfs，Fabric 会因依赖解析直接拒绝加载 guiyu（与"guiyu 能运行"矛盾）。dev 环境 smfs 可能由 gradle classpath 提供而非 `run/mods` 目录，需确认实际加载的 smfs jar 与版本。

### 9.2 "无法接引分身"

1. **层没真正到 9（总闸门 :158）**
   - 服务端 `SERVER_DOMAIN_LAYER` ≠ 9（见 9.1 第 2/3 条）。客户端显示 9 不可信。
2. **鬼眼鬼域未激活（总闸门 :157）**
   - `isGhostEyeDomainActive` 依赖金色/红色鬼域效果或 NBT 候选键；smfs-26.11.7 无 `GhostDomainManager.isGhostEyeDomainActive` 反射方法。验证：玩家是否确实开了鬼眼鬼域（金色/红色），效果 id/类名是否与 guiyu 硬编码一致；日志搜"鬼眼鬼域"。
3. **鬼眼等级 <10（FutureSelfSkill.java:49）**
   - 鬼槽 `level` 未到 10；金色鬼眼靠 `GhostDomainManagerMixin.onGetGhostEyeLevel` 补，若该 mixin 被覆盖/注入失败则读 0。日志搜"鬼眼等级不足"。
4. **最大灵异 <7000（:55）**
   - 日志搜"最大灵异强度不足"；核对 `smfs_spirit_data.maxSpirit` 与 guiyu 读取路径（4.4）。
5. **次数/冷却/状态**
   - 普通/叠加各 4 次、24000 tick（20 分钟）冷却，持久化在 `guiyu_future_self_cd/use`；技能 ACTIVE 态也会挡。日志搜"正在接引过去未来的自己（还需 N 秒）"。
6. **按过 X 取消**
   - `CANCELLED_AUTO_SUMMON` 内存标记，层离开 9 或鬼域关闭后才清除；重登清空。
7. **自动召唤节流**
   - 进入 9 层后有 12000 tick（10 分钟）自动冷却；已有存活分身时第二波也要等冷却；无存活分身时会立即补召（checkNineLayerAutoSummon :345-348）。
8. **波次被暂停/清空**
   - 鬼域关闭 → 整组调度移除（processScheduledSummons :148）；层≠9 → 波次停滞（:152）；玩家离线 → 移除（:142）。
9. **实体生成被拒**
   - `world.spawnEntity`（method_8649）返回 false（spawnSingleClone :171）。排查其他模组是否取消 `EntitySpawnEvent` 或注入 `ServerWorld.method_8649`；guiyu 自身的 `ServerWorldEntitySpawnMixin` 只拦黑名单（FullKill/抑制类型/真十层击杀名单/地狱监狱），正常不拦 `guiyu:future_self`。
10. **异常被吞**
    - `handleSkillUseOnServer` 整段 catch 仅 `LOGGER.error`；开 guiyu debug 日志或在 `run/logs/latest.log` 搜"处理玩家 ... 的九眼技能时发生错误"、"召唤分身时发生错误"、"召唤分身失败"。
11. **误以为按 9 键**
    - 本版本无 9 键绑定（死代码）；实际靠层 9 自动召唤，或外部发送 `guiyu:future_self_skill` 包。

### 9.3 与存在与虚无的关系结论

- **不存在 guiyu 主动屏蔽存在与虚无的代码路径**（零引用，见第 7 节）。
- 若装了存在与虚无后出现上述现象，优先怀疑：
  1. 我们模组是否也注入了 `ServerWorld.method_8649` / `LivingEntity.method_5643,6012,6016,5773` / `ServerPlayerEntity.method_5652,5749,5773`，与 guiyu `priority=1000` 的 mixin 叠加导致 cancel/异常（`defaultRequire=1`，注入失败会崩）；
  2. 我们模组是否修改了 smfs `smfs_spirit_data`（鬼槽 level、maxSpirit、鬼域效果），从而改变 guiyu 的判定输入；
  3. 我们模组是否取消了实体生成/效果添加事件，间接让 `spawnEntity` 返回 false 或鬼域效果被移除。
- 建议下一步：在**仅 guiyu+smfs** 与 **guiyu+smfs+存在与虚无** 两种环境下分别复现，用 9.1/9.2 的日志关键字与 `/data` 对比断点；若需要，可再对存在与虚无侧的对应 mixin/事件做一次同样的静态核对。

---

## 10. 附录：关键类 / 方法索引（反编译源码路径）

根目录：`D:\AI\DS我的世界模组\existence-or-nothingness\guiyu-reverse-work\src\com\bai\guiyu\`

| 类 | 关键方法/字段 | 行号 |
|---|---|---|
| `patch\GuiyuPatch.java` | onInitialize :156；initializeSecuritySystem :160/:243；initializeGodProtectionAgent :164/:253；FutureSelfSkill.initialize :703；FutureSelfSummonHandler.register :704；registerDomainLayerSync :718/:821-856；getMaxLayerForPlayer :858-869 | 见左 |
| `patch\feature\TenLevelDomainSkill.java` | SERVER_DOMAIN_LAYER :61；getCurrentDomainLayer :66-68；activateSkill :164-190；canUseSkill :235-282 | — |
| `patch\client\render\GhostDomainLayerManager.java` | 按键注册 :51-53；hasGhostEyeEquippedClient :103-117；increaseLayer :119-138；decreaseLayer :140-159；setLayer(死代码) :161-168；getCurrentLayer :170-175；HUD :181-183 | — |
| `patch\integration\SmfsIntegration.java` | isSmfsLoaded :32；hasGhostEyeEquipped :34-64；hasGhostEyeInAnySlot :66-86；detectGhostEyeEquipped :204-262；detectGhostEyeDomainActive :264-302；detectGhostEyeLevel ~377-403；getMaxSpiritualStrength :615-638；detectMaxSpiritualStrength :831-899；getMaxAvailableLayer :1908-1938 | — |
| `patch\integration\SmfsAPIWrapper.java` | getSpiritualPower/Resistance/Strength；hasTamedGhost；hasRedGhostDomain/hasGoldenGhostDomain（效果类名匹配） | — |
| `patch\feature\FutureSelfSkillHandler.java` | 包常量 :45-46；registerServer :76-109；handleKeyPress(死代码) :111-121；handleSkillUseOnServer :154-221；isSkillOnCooldown :223-241；handleCancelSkillOnServer :253-280；checkNineLayerAutoSummon :296-356；checkTrueTenLayerAutoActivate :358-378；checkSixLayerAutoActivate :380-400；checkEightLayerAutoDeactivate :402-415 | — |
| `patch\feature\FutureSelfSkill.java` | 常量 :28-30；canUseSkill :32-68；checkSkillState :70+；saveToNbt :213-227（键 :225-226）；loadFromNbt :229-240 | — |
| `patch\feature\SuperpositionNineEyeSkill.java` | canUseSkill（等级10/灵异7000/鬼眼域）；canUseSuperpositionSkill（神/伪神仅需鬼眼域）；独立状态机 | — |
| `patch\feature\FutureSelfSummonHandler.java` | processScheduledSummons :133-164；spawnSingleClone :166-178；canSummonFutureSelf :180-185；getMaxSummonCount :187-220；summonFutureSelf :226-258；findSpawnPosition :260-270；removeAllFutureSelves :272+ | — |
| `entity\FutureSelfEntity.java` | OWNER_UUID :83；initialize :142-168；checkDuration(9600) :321-334；checkOwnerStatus :336-344；NBT 写 :689-699；NBT 读 :701-718 | — |
| `patch\mixin\FutureSelfPersistenceMixin.java` | method_5652/method_5749 注入 :14-27 | — |
| `patch\mixin\GhostDomainManagerMixin.java` | onGetCurrentLevel :49-64；onToggleGhostDomainGate :66-84；onGetGhostEyeLevel :179-188 | — |
| `patch\mixin\ServerWorldEntitySpawnMixin.java` | method_8649/method_14175 HEAD cancel :23-98 | — |
| `patch\mixin\LivingEntityMixin.java` | 沉默免疫 :230-237；isGhostDomainProtected :244-257 | — |
| `patch\feature\GoldenGhostEyeSkillHandler.java` | J 门 :62；isDomainDisabledByLayer(6-8) :195-203；V 门 :316；N 门 :353 | — |
| `patch\feature\GoldenGhostEyePassiveHandler.java` | 自动灼烧 n≤5 门 :55 附近；isGoldenGhostEyeMain | — |
| `patch\mixin\ClientGhostDomainToggleC2SPacketMixin.java` | shouldForceGhostDomainOpen :60-71；receive HEAD | — |
| `patch\feature\TenLevelDomainSkill.java` / `TenLevelDomainKeyHandler.java` | 键码 325；activateSkill/canUseSkill | — |
| `patch\feature\GhostEyeUniquenessSystem.java` | canPlayerGetSilentGhostEye :80（全服唯一绑定，可能阻止获取静默鬼眼）；establishBinding :100 | — |
| `patch\feature\IdentityGuard.java` | foreignReflection()（仅 GodModeSystem 三处调用） | — |
| `patch\security\*` | SecurityInitializer/SecurityManager/SecurityConfig/ClassIntegrityGuard/GuardianProcess/MemoryProtection 等 19 类 | — |
| `patch\agent\*`（嵌套 agent.jar） | PreemptiveAgent、SovereigntyAgent、AgentBootstrap、AgentMain、各 Transformer | — |
| `patch\api\GuiyuDomainAPI.java` | 对外 API（setPlayerDomainLevel 钳 8、playerDomainLayer、isGhostEye 等） | — |

smfs 侧对照（`guiyu-reverse-work\smfs-src\com\xie\smfs\`）：

| 类 | 关键位置 |
|---|---|
| `common\events\PlayerEvents.java` | SMFS_DATA_KEY :96；GHOST_SLOTS_KEY :97；createDefaultSpiritData :317 段（maxSpirit/currentSpirit/GhostSlots）；getGhostSlotItem :845；getGhostTypeInSlot :883；countOccupiedGhostSlots :989；getGhostSlotLevel :1050-1067；getSpiritAttributes :685 段 |
| `manager\GhostDomainManager.java` | getCurrentLevel ~:1040；getGhostEyeLevel :964；hasGhostEye :3062；getEffectiveDomainLevel :322；increase/decreaseGhostDomainLevel :347/:364；getCurrentGhostMaxLevel :406；enableRedGhostDomain :433（**无 isGhostEyeDomainActive 方法**） |
| `manager\AttributeManager.java` | **smfs-26.11.7 中不存在该类**（jar tf 验证） |

---

## 11. 分析边界与未决项

- 本分析为**静态逆向**，未实际启动游戏复现；所有"玩家现象→断点"的对应关系基于代码分支推断，需用第 9 节日志/`/data` 实测确认。
- 玩家实际整合包中的 smfs 版本、`run\config\guiyu\` 下是否存在 `guiyu-security.properties`、以及存在与虚无侧的 mixin 清单，未在本次静态分析范围内逐一核对；这些是落地兼容性结论的最后一步。
- 反编译产物保留在 `guiyu-reverse-work\`，可随时按第 10 节索引复查原始字节码等价逻辑。

---

## §10 外部写入层数表的后果（第二阶段补充问答）

> 本节为第二阶段追加，位于原 §11 之后；原「§10 附录：关键类 / 方法索引」保留在前，编号重名仅为沿用本次指定标题。
> 分析对象：`run\mods\guiyu-0.9.jar`，`fabric.mod.json` 内 `version=26.11.14`（文件名 0.9，内部构建号 26.11.14），CFR 反编译于 `guiyu-reverse-work\src\`。
> 对照：编译依赖 `libs\guiyu-0.9.0.jar`（`fabric.mod.json` version=`0.9.0`，**含** SourceOverride，下称 libs090）、`smfs-26.11.7.jar`（`guiyu-reverse-work\smfs-src\`）。
> 凡标注「字节码/CFR 推断」者，均由反编译源码或 javap 签名直接推出；未实际启动游戏。

### 10.0 前置警告：我方调用的 `setPlayerDomainSource` 在运行时 jar 上根本不存在（版本错配）

这是回答 Q3 前必须先澄清的事实，否则会误判"标记已生效"。

1. **运行时 jar（26.11.14）的 `GuiyuDomainAPI` 只有三个相关方法**（javap 实测 `run\mods\guiyu-0.9.jar` 与 `run\.fabric\processedMods\guiyu-26.11.14-*.jar` 一致）：

```text
public static void setPlayerDomainLevel(net.minecraft.class_1657, int);
public static int  playerDomainLayer(net.minecraft.class_1657);
public static boolean isGhostEye(net.minecraft.class_1657);
# 没有 setPlayerDomainSource / clearPlayerDomainSource
```

   对解压后的全部 class 做二进制检索，`SourceOverride`、`setPlayerDomainSource`、`clearPlayerDomainSource` **零命中**；jar 内也没有 `DomainConflict$SourceOverride.class`。

2. **编译期为什么能过**：`build.gradle:56-57` 明确注释"不用 modCompileOnly，而是在 `src/guiyuStubs` 里镜像公开 API 签名"。手写 stub `src\guiyuStubs\java\...\GuiyuDomainAPI.java:35,38` 声明了 `setPlayerDomainSource/clearPlayerDomainSource`，所以编译通过；stub 不进运行时。

3. **libs090（version 0.9.0）确实有这套 API**：javap 可见 `setPlayerDomainSource(PlayerEntity,UUID,int)`、`clearPlayerDomainSource(PlayerEntity)`，解包含 `com\bai\guiyu\patch\feature\DomainConflict$SourceOverride.class`、`network\DomainSourceSync.class`、`network\DomainSourceClientHandler.class`。但 `build.gradle:72-75` 显示它**仅在 `-PpatchRuntime` 时**才 `runtimeOnly files("libs/guiyu-0.9.0.jar")` 进本地 runClient，正常整合包不加载。

4. **运行时调用链与吞错**：

```java
// he/compat/GuiyuDomainCompat.java:306-313
private static void setPlayerSource(PlayerEntity player, int slot) {
    try {
        GuiyuDomainApiBridge.setPlayerDomainSource(player, null, slot); // bridge:48-50 直接 invokestatic
        SOURCE_REFRESH.put(player.getUuid(), System.currentTimeMillis());
    } catch (Throwable ignored) {   // NoSuchMethodError 是 Error，也被 Throwable 接住
        // 旧版 guiyu 没有这个方法：保持原行为，不让兼容层崩
    }
}
```

   `GuiyuDomainApiBridge.java:48-54` 是**编译期直接调用** `GuiyuDomainAPI.setPlayerDomainSource/clearPlayerDomainSource`，在 26.11.14 上首次执行即抛 `NoSuchMethodError`，被 `catch(Throwable)` 静默吞掉。`clearPlayerSource:316-332` 同理。

5. **`available()` 仍返回 true**：`GuiyuDomainCompat.resolve():144` 只调 `GuiyuDomainApiBridge.ping()`，而 ping 走 `GuiyuDomainAPI.colorCount()`（26.11.14 `GuiyuDomainAPI.java:90-92` 存在），**不探测 Source 方法**。因此日志会显示"已接入鬼域附属 API"，但来源标记实际是 no-op。

> **结论**：在被分析的 26.11.14 上，"非鬼眼来源 / SourceOverride 120 秒 TTL"整套机制**不存在、不生效**；我方 `GuiyuDomainCompat.java:273-276、337-339` 注释描述的行为只在 libs090(0.9.0) 那版成立。若玩家实际整合包是另一个带 SourceOverride 的更新 guiyu，需用那个 jar 重新核对——但即便如此，见 10.3：**分身总闸门与 ≥9 层保护在两个版本都不读该标记**。

---

### 10.1 Q1：`guiyu:domain_layer_sync` 写的就是 `SERVER_DOMAIN_LAYER`；`put(uuid,1)` 立即覆盖且客户端不回滚

#### 10.1.1 服务端处理器唯一写表点就是这张静态 Map

表声明（`TenLevelDomainSkill.java:61`）：

```java
public static final Map<UUID, Integer> SERVER_DOMAIN_LAYER = new ConcurrentHashMap<>();
```

`GuiyuPatch.registerDomainLayerSync()`（`GuiyuPatch.java:821-856`）：

```java
// :822 通道名 "guiyu:domain_layer_sync"
int n2 = class_25402.readInt();                                   // :827 客户端上报的层
boolean bl2 = bl = GodModeSystem.isGodPlayer(...)                  // :828 特权=神/密码验证/伪神
        || GodModeSystem.isPasswordVerified(class_32222)
        || PseudoGodSystem.isPseudoGodPlayer(class_1657);
if (!bl && SmfsIntegration.isSmfsLoaded()
        && class_32222.method_6059(ModEffects.SILENCE)
        && n2 != SERVER_DOMAIN_LAYER.getOrDefault(uuid, 0)) {     // :829 沉默+层数变化→拒绝
    class_32222.method_7353("§c体内的鬼陷入沉寂", true);
    return;                                                        // :831 不写表、不回包
}
if (!bl && TenLevelDomainSkill.isTenLevelDomainActive(player)) {   // :833 十层技能激活中→静默拒绝
    return;                                                        // :834 不写表、不回包
}
SERVER_DOMAIN_LAYER.put(uuid, Math.min(10, n2));                   // :836 ★唯一写表点
n = bl ? 10 : GuiyuPatch.getMaxLayerForPlayer(player);             // :837 建议上限
// :838-840 只回 "guiyu:domain_max_layer_sync"（一个 int 上限），从不回传当前层
```

我方反射拿到的是**同一个字段**（`GuiyuDomainCompat.layerTable():190-207`，`getDeclaredField("SERVER_DOMAIN_LAYER")`），所以 `layers.put(uuid, wanted)`（`:264`）与 `layers.put(uuid, 1)`（`clearPlayerLevel():367`）写的就是处理器 :836 那张表，没有第二张表、没有版本/来源校验。

#### 10.1.2 客户端是乐观自增，服务端拒绝/我方写 1 都不会让它回滚

客户端 `GhostDomainLayerManager.increaseLayer()`（`:119-138`）：

```java
if (!hasGhostEyeEquippedClient()) return;        // :120
if (isTenLevelDomainActive() && serverMaxLayer < 10) return; // :123
if (currentLayer >= 10) return;                   // :126
hudDisplayTicks = 60;
syncLayerToServer(++currentLayer);                // :131 ★先本地 +1 再发包（乐观）
```

`currentLayer` 全类只有 4 处赋值：声明 `:31 =1`、`initialize()` 内 `:46 =1`（有 `initialized` 守卫，只执行一次）、`domain_layer_reset` 接收回调 `:49 =1`、`setLayer():167`（**全工程无调用方，死代码**）。

唯一的"服务端→客户端当前层回滚包"是 `guiyu:domain_layer_reset`：

```java
// TenLevelDomainSkill.java:62
public static final class_2960 DOMAIN_LAYER_RESET_PACKET = new class_2960("guiyu","domain_layer_reset");
// :70-85 resetLayerOnGhostChange：
Integer n = SERVER_DOMAIN_LAYER.remove(uuid);     // :74 注意是 remove
if (n != null && n > 1) {                         // :77 旧值>1 才发
    ServerPlayNetworking.send(player, DOMAIN_LAYER_RESET_PACKET, new PacketByteBufs()); // :79
}
```

其调用方只有换主鬼/清鬼槽/层惩罚三处：`MainGhostSlotChangeMixin:17`、`ClearGhostSlotProtectionMixin:32,62`、`DomainLayerPenalty:47`。客户端接收（`GhostDomainLayerManager.java:48-50`）：

```java
ClientPlayNetworking.registerGlobalReceiver(DOMAIN_LAYER_RESET_PACKET, (client, handler, buf, sender) ->
    client.execute(() -> { currentLayer = 1; }));
```

**关键不对称**：

- `domain_layer_sync` 成功时只回 `domain_max_layer_sync`（建议上限，`:837-840`），**不回当前层**；:829/:833 两条拒绝路径**连包都不回**。
- 我方 `clearPlayerLevel()` 的 `put(uuid,1)`（`GuiyuDomainCompat.java:367`）**既不调 `resetLayerOnGhostChange`，也不发 `domain_layer_reset`**。

所以：**玩家刚把层调到 8/9，我方一次 `clearPlayerLevel` 就会把服务端表立即覆盖成 1，而客户端 HUD/渲染仍显示乐观的 8/9，不会回滚**，形成"显示 8/9、服务端判定 1"的撕裂，直到：①换主鬼/清鬼槽触发 reset 包；②重启客户端（`currentLayer` 是静态字段，同进程重进世界不会随世界卸载，是否回 1 需实测；`GhostDomainLayerManager` 没有任何 DISCONNECT 重置，`BlackScreenHandler:71` 的 DISCONNECT 与层数无关）。

#### 10.1.3 "永久覆盖"的准确边界（不是真的永久）

- 服务端表是纯内存 `ConcurrentHashMap`，**不持久化**；重登后 `getOrDefault(uuid,1)` 直接回 1。
- 玩家在我方 `put(1)` 之后**再按一次 ↑**，客户端会把乐观值（如 9）通过 `domain_layer_sync` 发上来，服务端 :836 会**无条件 `put(uuid, min(10,n2))` 写回**（:836 本身不校验 max，上限只靠 :837 回包让客户端自夹）；仅当玩家处于 SILENCE 且层数变化（:829）或十层技能激活中（:833）才会被拦。
- 我方 `tick()`（`GuiyuDomainCompat.java:752-780`）对"持有 `BLACK_GHOST_DOMAIN` 且 `isAddonDomainSource`"的玩家每 20 tick 比对并 `setPlayerLevel` 重写 wanted（单鬼 2 / 双鬼 4）；对纯鬼眼玩家不 tick 重写。
- 因此准确表述是：**`put(1)` 在写入瞬间立即把所有服务端层判定打回 1，且不触发客户端回滚；但它不是永久锁死——下一次成功的层同步或我方 tick 会再覆盖**。

---

### 10.2 Q2：8/9 层是否要求表精确等于 8/9？全部读取点与"表=1"时的结果

读取入口统一为 `TenLevelDomainSkill.getCurrentDomainLayer()`（`:66-68`）：

```java
public static int getCurrentDomainLayer(class_3222 player) {
    return SERVER_DOMAIN_LAYER.getOrDefault(player.method_5667(), 1); // 表中无值也返回 1
}
```

所以**"表被写成 1"与"表中没有该 UUID"在所有读取端完全等价**（都是 1）；区别仅在 reset 包：`remove` 且旧值>1 会发包，`put(1)` 不发。

#### 10.2.1 分身链：9 层是**精确等值**判定，表=1 时整条链停摆

| 判定点 | 代码 | 表=1 时结果 |
|---|---|---|
| 手动/技能总闸门 `FutureSelfSkillHandler.handleSkillUseOnServer:156-160` | `int n=getCurrentDomainLayer(p); boolean bl=isGhostEyeDomainActive(p); if(n!=9 \|\| !bl) return;` | `1!=9` → **直接 return，不召唤、无提示** |
| 自动召唤 `checkNineLayerAutoSummon:303-310` | `if(n!=9){ PREV_DOMAIN_LAYER.put(uuid,n); CANCELLED_AUTO_SUMMON.remove(uuid); continue; }` | 在 :306 即重置 prev、清取消标记并跳过，**不进入召唤** |
| 波次生成 `FutureSelfSummonHandler.processScheduledSummons:146-152` | `if(!bl){ 移除整组; continue; } if(n!=9 \|\| l<nextSpawnTick) continue;` | 鬼眼域仍开时 `1!=9` → **波次停滞但调度组保留**（不会生成，也不会被删） |

注意 :311-315 还有第二道：层=9 但 `isGhostEyeDomainActive=false` 同样重置跳过；:316-319 是 X 键取消集合跳过。即分身要求 **层精确 9 且鬼眼鬼域激活**，二者缺一不可。

#### 10.2.2 "8 层"在不同系统里有三种语义，表=1 时全部不命中

- **精确等于 8**：`InfiniteRestartSystem:101-103`（`if(n2!=8)` 不激活无限重启强化）、`:164`（`... ==8` 才允许某保护）、`RangeRestartSystem:536-537`（`if(n==8 && !isInInfiniteRestart)` 才提升复活等级）、`FutureSelfSkillHandler:406-409`（`if(bl && n==8) continue;` 否则 `endInfiniteRestartState`）。
- **区间 6–8（禁用段）**：`GoldenGhostEyeSkillHandler.isDomainDisabledByLayer:195-203`：

```java
// :197-198
int n = TenLevelDomainSkill.getCurrentDomainLayer(player);
return n >= 6 && n <= 8;   // 金眼技能在 6~8 层被禁用；catch 时返回 false
```

  表=1 时 `1>=6 && 1<=8` = **false → 该"层禁用门"不触发（金眼技能不因层数被禁）**。这是"禁用段"，不要误读成"1 层被禁用"。
- **≥8 阈值**：`RangeRestartSystem:234-235`（`if(bl && n>=8) activateInfiniteRestart`）、`:267-269`（`if(n>=8 && isGhostEyeDomainActive)`）。表=1 均 false。

#### 10.2.3 其余全部读取点（grep 全量 43 处中的判定点）与表=1 后果

| 类:行 | 判定 | 表=1 时 |
|---|---|---|
| `LivingEntityMixin.java:256`（鬼域保护） | `n>=9 && isGhostEyeDomainActive`（且先过 :247 `isDomainProtectEnabled`、:250 神、:253 无限重启保护） | false，**不提供层 9 鬼域保护**（且配置关时 :247 直接 false） |
| `ClientGhostDomainToggleC2SPacketMixin.java:70`（强制开域） | `n>=9 && isGhostEyeDomainActive`（:61 配置关→false；:64 神/密码；:67 无限重启） | false，不强制开域 |
| `RangeRestartSystem.java:803-805` | `if(n2>=9) n=20;` | 不满足，n 保持默认（不按 9 层给 20） |
| `FutureSelfSkillHandler.java:362-370`（真十层自动） | `n!=10` 则停/不激活（仅神/伪神） | 不激活；若此前激活会被关闭 |
| `FutureSelfSkillHandler.java:384-392`（六层时停自动） | `n!=6` 则停/不激活 | 不激活；激活中会被关闭 |
| `SevenLayerRestartHandler.java:65-67` | `bl3 && n==7` | false，七层重启不触发 |
| `SixLayerTimeStopHandler.java:164-166` | `if(n!=6 \|\| !bl) 停止` | `1!=6` → 时停不激活/被停 |
| `TenLevelDomainSkill.canUseSkill:265` | 普通玩家 T 键十层要求 `n==5` 且手持静默鬼眼（特权仅需装备） | 不满足 n==5，普通玩家不能开 |
| `HellImprisonmentNetworkHandler.java:59` | 非神且 `n != 5` 拦截 | `1!=5` → 拦截（"该怎么样才能把想要来到这个世界的厉鬼彻底封锁呢？"） |
| `GhostFurnaceFireSystem.java:569-570` | `return n == 5;` | false |
| `GoldenGhostEyeSkillHandler.java:269-271` | `if(n==5 && bl)` | false |
| `GoldenGhostEyePassiveHandler.java:55` | 自动灼烧跳过条件 `(n>=6&&n<=8) \|\| n>=9`（还需金眼主鬼+金域+`autoBurnEnabled`，当前配置 false） | 层条件不跳过（但其余前置/配置仍拦） |
| `GoldenGhostEyePassiveHandler.java:68-69` | `boolean bl = n2 == 5;` | false |
| `GhostDomainWeatherHandler.java:32-33` | `if(n<5 \|\| !isGhostEyeDomainActive) continue;` | `1<5` → 跳过天气效果 |
| `ProjectileDestroyMixin.java:32` | `... \|\| n<3 \|\| !isGhostEyeDomainActive` 跳过投射物销毁 | `1<3` → 跳过 |
| `PlacedDomainManager.java:125,139` | :125 层<5 门控；:139 `domainLevel=max(1,layer)` | 门控不通过；域等级=1 |
| `DomainLayerPenalty.java:50` | `min(10, layer)` | 惩罚层=1 |
| `GhostDomainFadeHandler.java:76-78` | `if(n>=1) 加入半透明集合` | getter 最小就是 1，**恒真**（无实际区分） |
| `InfiniteRestartSystem.java:496-498` | 读 n2 后结合 `hasGhostEyeInInventory`/双鬼眼配置 | 层相关分支不命中（具体比较见该方法） |
| `RangeRestartSystem.java:294-296` | 读 n 后结合鬼眼背包/双鬼眼配置 | 层相关分支不命中 |
| `DomainConflict.layerOf:42-54` | `n=max(1,表值)`；十层激活→10；`n>=8 && ghostEyeCount>=2`→10；否则 n | 返回 1（除非十层激活/双眼 8+ 等特殊覆盖） |
| `GhostDomainManagerMixin.onGetCurrentLevel:49-64` | 读原始表 n，`n!=null && n>0 && GhostDomainManager.isGhostDomainActive`（任意鬼域）→ `cir.setReturnValue(n)` | n=1>0 且鬼域激活时，**smfs 报告的鬼域等级被覆盖成 1** |
| `GhostDomainSync.collect:199` | 快照层 `n2 = ghostEyeSource ? min(10,max(smfsGhostDomainLevel,表值)) : roundedDomainLevel` | 若 `ghostEyeSource=true`，取 `max(smfs 等级,1)`；若 false，走 `roundedDomainLevel`（受 `GhostDomainTier.LEVELS` 显式等级影响，我方写 9.0 时快照仍可能显示 9） |
| `BlueprintClient.java:447,576` | 客户端蓝图界面读该表（单机集成服同 JVM 可见；专用服客户端表为空） | 客户端侧显示按空表/1 |
| `RealityEditManager.java:48` | **另一写入点**：`open(clientLayer)` 把 1..10 直接 put 进表 | 与我方写表同源，可互相覆盖 |

> 说明：`GhostDomainTier` 是**另一张表**（`GhostDomainTier.java:18` `Map<UUID,Float> LEVELS`，`:24-29` 公开 `setLevel` 夹到 0..8，`:55-74` `levelOf` 优先读 LEVELS 否则按鬼物类型给 3.0/4.5/5.0，`:113-115` `explicitLevel`）。我方 `setExplicitLevel:402-411` 在 explicit>8 时反射直写 LEVELS（神域 9.0，绕过公开 API 的 8.0 上限）。**它不参与 `getCurrentDomainLayer` 的整数层判定**，只影响 `roundedDomainLevel`/快照/对抗值；不要把两张表混为一谈。

---

### 10.3 Q3：`isGhostEyeDomainActive` 纯看效果/NBT/装备，不读任何来源标记；标记关不掉分身闸门与 ≥9 保护

#### 10.3.1 26.11.14 的完整检测链（`SmfsIntegration.detectGhostEyeDomainActive:264-302`）

```java
// ① 反射 smfs 原生方法（smfs-26.11.7 中不存在该方法 → 必抛 NoSuchMethodException，被 :276 吞掉）
stringArray = Class.forName("com.xie.smfs.manager.GhostDomainManager");
method = stringArray.getMethod("isGhostEyeDomainActive", class_1657.class); // :268-269
...
// ② 金色鬼域效果 → true（:280-283）
if (SmfsAPIWrapper.hasGoldenGhostDomain(player)) return true;
// ③ 8 个 NBT 候选键（:285），逐个读 boolean
String[] keys = {"smfs:ghost_eye_domain_active","smfs:silent_ghost_eye_domain_active",
  "smfs:ghost_eye_active","smfs:silent_ghost_eye_active",
  "ForgeData.smfs_ghost_eye_domain_active","ForgeData.smfs_silent_ghost_eye_domain_active",
  "smfs_spirit_data.ghost_eye_domain_active","smfs_spirit_data.silent_ghost_eye_domain_active"};
// ④ 装备了鬼眼 且 有红色鬼域效果 → true（:292-295）
if (detectGhostEyeEquipped(player) && SmfsAPIWrapper.hasRedGhostDomain(player)) return true;
return false; // :301
```

`SmfsAPIWrapper` 全部是**效果存在性**判断，无来源概念：

```java
// SmfsAPIWrapper.java:246-248
hasRedGhostDomain = hasStatusEffect(p,"com.xie.smfs.effect.RedGhostDomainEffect")
                 || hasStatusEffect(p,"RED_GHOST_DOMAIN")
                 || hasStatusEffect(p,"RED_GHOST_DOMAIN_TARGET");
// :262-264 金色同理（GoldenGhostDomainEffect / GOLDEN_GHOST_DOMAIN(_TARGET)）
// :278-305 hasStatusEffect：反射 ModEffects 字段名拿到 StatusEffect，再 player.method_6059(effect)
```

注意：它认的是**金域效果**或"装备鬼眼 + 红域效果"，**不认黑域（BLACK）**；在 smfs-26.11.7 下第①步反射恒失败（`smfs-src` 全目录 grep `isGhostEyeDomainActive` 0 命中），实际只走 ②③④。**整条链没有任何 `GhostEyeSource` / `SourceOverride` / `ghostEyeSource` 引用。**

#### 10.3.2 分身总闸门不读 `ghostEyeSource`，更不读 SourceOverride

总闸门 `FutureSelfSkillHandler.java:156-158` 只取两个量：`getCurrentDomainLayer` 与 `SmfsIntegration.isGhostEyeDomainActive`。自动召唤 `:303/:311`、波次 `FutureSelfSummonHandler:146-147` 同样如此。**没有任何一处调用 `DomainConflict.ghostEyeSource`。**

`DomainConflict.ghostEyeSource`（26.11.14 `:217-248`）是另一条独立谓词，纯由 smfs 状态推导，也不读 override：

```java
if (SmfsIntegration.isGhostEyeDomainActive(player)) return true;  // :222
if (SmfsIntegration.getGhostEyeLevel(player) > 0) return true;     // :230
// 主鬼槽物品是真鬼眼（silent_ghost_eye/golden_ghost_eye，isRealGhostEye :129-140）→ true :238-241
return false;
```

它只被 `GuiyuDomainAPI.isGhostEye:70-72`、`domainLevelOf`、`playerAr`、`opponentForPlayer`、`GhostDomainSync:199` 快照使用，**不进入分身链**。

#### 10.3.3 即使在带 SourceOverride 的 libs090(0.9.0) 上，结论也不变（已反编译核对）

libs090 确实给 `ghostEyeSource` 加了来源压制（`DomainConflict.java:314-344`）：

```java
public static boolean ghostEyeSource(class_1657 player) {
    ...
    int n = activeDomainKind(player);
    if (n == 0) { clearDomainSource(player); clearPlayerDomainSource(player);
                  return isRealGhostEye(openerGhostItem(player)); }
    SourceOverride so = sourceOverride(player);   // :325 读 120s TTL 表（:400/:418 写入，:421-433 过期返回 null）
    if (so != null) return false;                 // :326-328 ★标记存在且未过期→ghostEyeSource=false
    ...
}
```

但同一版本的分身闸门逐字未变（libs090 `FutureSelfSkillHandler.java:156-158`）：

```java
int n = TenLevelDomainSkill.getCurrentDomainLayer(player);
boolean bl = SmfsIntegration.isGhostEyeDomainActive(player);
if (n != 9 || !bl) return;
```

且 libs090 `SmfsIntegration.isGhostEyeDomainActive:153-165` 仍只委托 `detectGhostEyeDomainActive`，该类内 grep 不到任何 `SourceOverride/ghostEyeSource`。**即：来源标记最多让 `ghostEyeSource` 及其下游（域级换算/对抗值/快照/`GuiyuDomainAPI.isGhostEye`）变 false，无法让分身总闸门变 false。**

#### 10.3.4 "≥9 层鬼域保护"也不受来源标记影响（且要区分两个 mixin）

- `GhostDomainManagerMixin.onGetCurrentLevel`（26.11.14 `:49-64`；libs090 `:49-59` 同）只是在 HEAD 拦截 smfs 的 `GhostDomainManager.getCurrentLevel`，读原始层表并 `setReturnValue(n)`，**无来源判断**。它只改"报告等级"，不做保护拦截。
- 真正的"≥9 层鬼域保护"在 `LivingEntityMixin.isGhostDomainProtected:244-257`：

```java
if (!GhostDomainConfig.isDomainProtectEnabled()) return false; // :247 配置总开关（当前默认关）
if (GodModeSystem.isGodPlayer(player)) return true;            // :250
if (InfiniteRestartSystem.hasInfiniteRestartProtection(player)) return true; // :253
return player instanceof ServerPlayer
    && (n = getCurrentDomainLayer(player)) >= 9
    && SmfsIntegration.isGhostEyeDomainActive(player);          // :256 ★只认层+效果
```

  以及强制开域 `ClientGhostDomainToggleC2SPacketMixin.shouldForceGhostDomainOpen:60-71`（`:70` 同式 `n>=9 && isGhostEyeDomainActive`）。libs090 这两处逐字相同（`LivingEntityMixin:256`、`ClientGhostDomainToggleC2SPacketMixin:70`）。**两处都不读来源标记。**

> **Q3 一句话**：`isGhostEyeDomainActive` 是纯效果/NBT/装备谓词；在 26.11.14 上我方的"非鬼眼来源"标记因方法不存在而 no-op，在 libs090 上即使生效也只压 `ghostEyeSource`，**分身闸门（`layer==9 && isGhostEyeDomainActive`）与 ≥9 层保护/强开都不看它**。想让分身闸门变 false，只能让层表 ≠9（见 10.2）或让 `isGhostEyeDomainActive` 变 false（移除红/金域效果、清 NBT、摘掉鬼眼）。

---

### 10.4 Q4：8/9 层不挂任何 smfs 效果；`RED_GHOST_DOMAIN` 的 amplifier 是 smfs 域等级-1，不是 guiyu 层-1

#### 10.4.1 效果注册（smfs-26.11.7 `ModEffects.java`）

```java
// :53-54  RED_GHOST_DOMAIN / RED_GHOST_DOMAIN_TARGET = new RedGhostDomainEffect()
// :67-68  GOLDEN_GHOST_DOMAIN / _TARGET = new GoldenGhostDomainEffect()
// :72-73  BLACK_GHOST_DOMAIN / _TARGET = new BlackGhostDomainEffect()
// :60     SILENCE
// 注册 id（:97-111）：
//   smfs:red_ghost_domain / smfs:red_ghost_domain_target
//   smfs:golden_ghost_domain / smfs:golden_ghost_domain_target
//   smfs:black_ghost_domain / smfs:silence
```

#### 10.4.2 效果由 smfs 开域时施加，amplifier = smfs 域等级 - 1

`GhostDomainManager.enableRedGhostDomain`（smfs-src `:433-446`）：

```java
int level = getEffectiveDomainLevel(player, getGhostEyeLevel(player)); // :434
if (level <= 0) { LOGGER.warn("...等级无效..."); return; }
player.method_6092(new StatusEffectInstance(
    ModEffects.RED_GHOST_DOMAIN, Integer.MAX_VALUE, level - 1, false, false, true)); // :440
// :443 对他人施加 RED_GHOST_DOMAIN_TARGET（同样 level）
```

金色同理 `enableGoldenGhostDomain:464-479`，`:473` 施加 `GOLDEN_GHOST_DOMAIN`，amplifier 也是 `level-1`（level=max(鬼眼等级,鬼火等级)）。

`level` 来源 `getEffectiveDomainLevel:322-331`：

```java
if (ClientModConfig.isCustomGhostDomainLevelEnabled(player)) {
    int customLevel = PLAYER_CUSTOM_DOMAIN_LEVEL.getOrDefault(uuid, 1);
    if (ghostLevel <= 0) ghostLevel = 1;
    return Math.min(customLevel, ghostLevel);   // 自定义开关开：取自定义与鬼眼槽等级的较小值
}
return ghostLevel;                                // 否则就是 smfs 鬼眼槽等级
```

即 amplifier 由 **smfs 鬼眼/鬼火槽等级（或 smfs 自定义域等级）** 决定，与 guiyu 的 `SERVER_DOMAIN_LAYER` 整数层**没有任何公式关系**。

#### 10.4.3 guiyu 调层本身不施加任何效果

- 客户端调层链路 `GhostDomainLayerManager.increaseLayer/decreaseLayer`、`ClientTenLevelDomainHandler`、`TrueTenLevelDomainSkill` 中**没有任何 `method_6092`/`new class_1293`（StatusEffectInstance）**。
- 全 guiyu 源码 grep `new class_1293(` / `method_6092(` 的 21 处施效点，**没有一处施加 `RED_GHOST_DOMAIN`/`GOLDEN_GHOST_DOMAIN`**；与鬼域沾边的只有 `SmfsDomainShapeMixin:116` 对目标实体施加变量 `effect`（域形状相关）和 `:123` 的 `ModEffects.LOST`，`TenLevelDomainSkill:705` 施加的是十层技能自身的变量效果（amplifier 0），均非红/金鬼域。
- guiyu 对 smfs 域等级的唯一改写是 `GhostDomainManagerMixin.getCurrentLevel` 把**报告返回值**改成 guiyu 层（10.2.3），**不改玩家身上 `StatusEffectInstance` 的 amplifier**。

#### 10.4.4 对我方"见 RED_GHOST_DOMAIN 即鬼相红域"判定的直接影响

- 玩家用鬼眼把 guiyu 叠加层调到 8/9 时，身上的效果仍是**开域那一刻** smfs 加的 `smfs:red_ghost_domain`（静默鬼眼；金眼则是 `smfs:golden_ghost_domain`），其 amplifier 可能只有 2（smfs 鬼眼 3 级），而 guiyu 报告层已是 9——两者脱钩。
- **效果 id 无法区分来源**：鬼相红域与鬼眼红域共用同一个 `smfs:red_ghost_domain`（我方鬼相域也复用该效果）。因此我方"看到 `RED_GHOST_DOMAIN` 就当成自己鬼相红域"的启发式**确实会把玩家自己的鬼眼 8/9 层域误判成鬼相域**；guiyu 自己区分来源也不靠效果 id，而靠 `DomainConflict.ghostEyeSource`（26.11.14 纯 smfs 状态：鬼眼域激活 / 鬼眼等级>0 / 主鬼槽是真鬼眼）。
- 建议（仅排查结论，不改代码）：来源判定应使用我方自有状态（`he.skill.AddonDomainExtension.isAddonDomainSource` / `he.skill.DomainExtensionState.isOpenByExtension` / 鬼相身份），**不能只看效果 id 或 amplifier**；若要与 guiyu 对齐，可参考 `DomainConflict.ghostEyeSource` 的三条件，但注意 26.11.14 上它也不读 SourceOverride。

---

### 10.5 给本次兼容排查的最终落点（四问一句话）

1. **Q1**：`domain_layer_sync` 唯一写 `TenLevelDomainSkill.SERVER_DOMAIN_LAYER`（`GuiyuPatch.java:836`），与我方反射写的是同一张表；`clearPlayerLevel` 的 `put(uuid,1)` 立即覆盖服务端判定，且不发 `domain_layer_reset`、客户端乐观 `currentLayer` 不回滚（reset 包仅换主鬼/清槽/惩罚时发，`TenLevelDomainSkill.java:70-84`）。不是永久锁死：玩家再按 ↑ 会被 :836 写回，我方 tick 对 addon 玩家每 20tick 重写。
2. **Q2**：分身链三处（`:158`、`:306`、`FutureSelfSummonHandler:152`）都要求**精确 ==9**；表=1 时分身总闸门/自动召唤/波次全停。8 层在不同系统分别是 `==8`、`6..8` 禁用段、`>=8` 三种语义，表=1 均不命中（`isDomainDisabledByLayer` 返回 false=不禁用）；≥9 保护/强开、十层/六层/八层自动系统、5/7 层专属系统也全部不动作；`GhostDomainManagerMixin` 会把 smfs 报告等级覆盖成 1。
3. **Q3**：`isGhostEyeDomainActive` 纯效果（金域 / 装备鬼眼+红域）+8 个 NBT 键，不读任何来源标记；分身闸门与 ≥9 保护都不读 `ghostEyeSource`/SourceOverride。26.11.14 上 SourceOverride 方法不存在、标记被 `catch(Throwable)` 吞成 no-op；即便在含该机制的 libs090 上，标记也只能压 `ghostEyeSource` 下游，关不掉分身闸门。
4. **Q4**：guiyu 8/9 叠加层**不挂效果**；鬼眼域效果仍是 smfs 的 `smfs:red_ghost_domain`（静默眼）/`smfs:golden_ghost_domain`（金眼），amplifier=smfs 域等级-1（`GhostDomainManager.java:440,473`），**不是 guiyu 层-1**。故 `RED_GHOST_DOMAIN` 不能区分鬼相域与鬼眼域，我方"见红域即鬼相"会误判，须用我方自有来源状态区分。

> 证据文件：反编译源码 `guiyu-reverse-work\src\com\bai\guiyu\...`（26.11.14）、`guiyu-reverse-work\libs090-src\...`（0.9.0 对照）、`guiyu-reverse-work\smfs-src\com\xie\smfs\...`；我方源码 `src\main\java\he\compat\GuiyuDomainCompat.java`、`GuiyuDomainApiBridge.java`、`src\guiyuStubs\...\GuiyuDomainAPI.java`、`build.gradle:53-114`。

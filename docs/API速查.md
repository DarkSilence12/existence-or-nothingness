# 神秘复苏 API 速查（依据 1.5.0 源码核对）

> 本文档由模板作者逐个对照 `mysterious-revival` 真实源码整理，
> 与官方 `API列表（部分弃用）.md` 有出入的地方以**源码为准**并在此标注。

## 0. 加载顺序

| API | 注册位置 | 就绪时机 |
| --- | --- | --- |
| `GhostAPI` | `Smfs#onInitialize` | 本体主初始化内 |
| `TameableItemAPI` | `Smfs#onInitialize` | 同上 |
| `ConfigAPI` | `Smfs#onInitialize` | 同上 |
| `GhostRendererAPI` | `SmfsClient` **静态块** | 客户端类首次加载，**不可靠** |

统一用 `ExistenceOrNothingness.ghost()` / `tameable()` / `config()` / `renderer()` 判空后再用。

---

## 1. GhostAPI（接口，需 register，已可用）

```java
<T extends GhostEntity> EntityType<T> registerCustomGhost(Identifier id, Class<T> ghostClass, EntityDimensions dimensions);
DefaultAttributeContainer.Builder createCustomGhostAttributes(double hp, double speed, double atk, double follow);
DefaultAttributeContainer.Builder getDefaultGhostAttributes();
GhostEntity spawnGhost(EntityType<? extends GhostEntity> type, World world,
                       double x, double y, double z,
                       boolean hasGhostDomain, int domainLevel, double domainRadius, char terrorLevel);
boolean isGhostEntity(Entity e);
```

数值读写（全部可用）：

```java
int  getSpiritualStrength(GhostEntity)   / setSpiritualStrength(GhostEntity, int)
int  getSpiritualResistance(GhostEntity) / setSpiritualResistance(GhostEntity, int)
int  getSpiritualDamage(GhostEntity)     / setSpiritualDamage(GhostEntity, int)
float getRecoveryFactor(GhostEntity)     / setRecoveryFactor(GhostEntity, float)
float getGhostDomainRadius(GhostEntity)  / setGhostDomainRadius(GhostEntity, float)
void enableGhostDomain / disableGhostDomain(GhostEntity)
void suppressGhost / unsuppressGhost(GhostEntity)
boolean isGhostSuppressed / isGhostDeadlocked(GhostEntity)
int  getGhostLevel / setGhostLevel(GhostEntity, 1..5)
boolean hasGhostDomain(GhostEntity)
int  getGhostDomainLevel / setGhostDomainLevel(GhostEntity, int)
char getTerrorLevel / setTerrorLevel(GhostEntity, 'A'..'S')
boolean isVisible / setVisible
int  getAttackCooldown / setAttackCooldown
int  getPlayerGhostDomainLevel(PlayerEntity)
int  getGhostTypeLevel(PlayerEntity, String ghostType)
```

> ⚠️ `setCustomAttackLogic` / `setCustomTargetSelector` / `addStateChangeListener` /
> `addCustomNbtSerializer` 在 `GhostAPIImpl` 中是用**反射**写私有字段实现的，
> 字段名一旦变更就静默失败（只 warning）。生产环境建议**继承 `GhostEntity` 覆写方法**，不要用这些。

> ⚠️ `clearCustomGoals` 内部调用的是 `goalSelector.clear(null)`，
> 会清掉**包括本体 AI 在内**的所有目标，慎用。

---

## 2. TameableItemAPI（接口，需 register，已可用）

```java
BaseGhostEyeItem registerCustomTameableItem(Identifier id, Class<? extends BaseGhostEyeItem> clazz,
        int maxSpirit, int spiritResist, int spiritDamage, int sanity, double revivalFactor);
TameableItemAttributes.Builder createCustomTameableAttributes(int, int, int, int, double);

ItemStack getGhostSlotItem(PlayerEntity, int slot);          // slot 0..9
boolean  isGhostSlotOccupied(PlayerEntity, int);
int      getGhostSlotRevivalDegree(PlayerEntity, int);
int      getGhostSlotRequiredRevivalDegree(PlayerEntity, int);
String   getGhostTypeInSlot(PlayerEntity, int);
int      getGhostSlotLevel(PlayerEntity, int);
int      getTamedGhostCount(PlayerEntity);
boolean  hasTamedGhost(PlayerEntity, String ghostType);
String   getGhostType(ItemStack);

void setGhostSlotItem(PlayerEntity, int, ItemStack);
void setGhostSlotRevivalDegree / setGhostSlotLevel / setGhostSlotRequiredRevivalDegree(PlayerEntity, int, int);
void clearGhostSlot(PlayerEntity, int);
int  getItemLevel(ItemStack);

void addItemUseListener(String ghostType, BiConsumer<PlayerEntity, ItemStack>); // "*" 通配
void triggerItemUseListeners(PlayerEntity, ItemStack, String ghostType);
```

> ⚠️ `registerCustomTameableItem` **只创建物品对象，不写入注册表**。
> 它内部用反射调用 `(Settings,int,int,int,int,double)` 构造器；创建完不会 `Registry.register`。
> 想让它真正出现在游戏里，请像模板一样自己 `Registry.register(Registries.ITEM, id, item)`。
> —— 该方法的返回值可用于读取属性，别指望它帮你完成注册。

槽位上限为 **10**（`PlayerEvents.GHOST_SLOT_COUNT = 10`），
但「未解锁」的槽位读取会失败，所以模板里每次都包 try/catch。

---

## 3. ConfigAPI（接口，需 register，已可用但**不持久化**）

```java
boolean addIntConfig / addDoubleConfig / addBooleanConfig / addStringConfig(modId, key, default, desc);
Integer getIntConfig / Double getDouble / Boolean getBoolean / String getString(modId, key);
boolean setIntConfig / setDoubleConfig / setBooleanConfig / setStringConfig(modId, key, value);
boolean hasConfig(modId, key);
boolean resetConfig / removeConfig(modId, key);
Set<String> getConfigKeys(modId);
void addConfigChangeListener(modId, key, Consumer<Object>);
```

> ⚠️ `saveConfig` / `loadConfig` 是空实现，**配置不落盘**。

---

## 4. GhostSpawnAPI（静态工具类，无需注册，已可用）

```java
static void registerGhostSpawn(EntityType<?> type, String configKey, int minDay,
                               int spawnChance, int spawnInterval, boolean nightOnly);
static void registerGhostSpawn(EntityType<?> type, String configKey, int minDay); // 默认 80% / 24000t / 夜间
static void unregisterGhostSpawn(EntityType<?> type);
static boolean isGhostSpawnRegistered(EntityType<?> type);
static void lockGhostType(ServerWorld, EntityType<?>);   // 只能刷在灵异世界
static void unlockGhostType(ServerWorld, EntityType<?>);
static boolean updateGhostSpawnConfig(EntityType<?>, int interval, int chance, int minDay, boolean nightOnly);
static boolean reloadAllGhostSpawnConfigs();
```

`spawnInterval` 单位是 tick，`24000 tick = 20 分钟`。

---

## 5. QuestAPI（静态工具类，已可用）

```java
static final String QUEST_TYPE_NEWBIE / MAIN / SIDE / DAILY / EVENT;  // "newbie"/"main"/"side"/"daily"/"event"

static boolean registerQuestTemplate(QuestTemplate template);
static int     registerQuestTemplates(List<QuestTemplate>);

// 8 参数版（注意参数顺序：questId, title, description, questType, objectiveId, objectiveDesc, targetCount, rewards, prerequisites）
static boolean registerSimpleQuest(String questId, String title, String description, String questType,
                                   String objectiveId, String objectiveDesc, int targetCount,
                                   Map<String,Object> rewards, List<String> prerequisites);

// 5 参数版（注意参数顺序：questId, questName, questType, description, objectives）
static boolean registerSimpleQuest(String questId, String questName, String questType,
                                   String description, Map<String,Integer> objectives);

static void updateQuestProgress(PlayerEntity, String questId, String objectiveId, int amount);
static boolean hasCompletedQuest(PlayerEntity, String questId);
static List<String> getActiveQuests(PlayerEntity);
static boolean unregisterQuestTemplate(String questId);
static void reloadAddonQuests();
```

`QuestTemplate` 公开字段（可用于遍历）：
`id, title, description, type, objectives, rewards, prerequisites, isNewbieQuest, newbieOrder, timeLimit`。

> ⚠️ 两个 `registerSimpleQuest` 重载的**参数顺序完全不同**（一个 description 在前，一个 questType 在前），
> 极易传错位置。建议用 `QuestTemplate` 显式构造，别用重载。

---

## 6. GhostRendererAPI（接口，客户端，注册时机不可靠）

```java
enum RendererType { UNIVERSAL, HUMAN, CUSTOM }

boolean registerWithRendererType(EntityType<? extends GhostEntity>, RendererType);
boolean registerWithCustomResources(EntityType<? extends GhostEntity>, ResourceProvider);
boolean registerWithSimpleResources(EntityType<? extends GhostEntity>,
                                    String modelPath, String texturePath, String animationPath);

interface ResourceProvider {
    Identifier getModelResource(GhostEntity);
    Identifier getTextureResource(GhostEntity);
    Identifier getAnimationResource(GhostEntity);   // 可为 null
    default float getScale(GhostEntity)          { return 1.0f; }
    default boolean isTranslucent(GhostEntity)   { return true; }
}
```

> ⚠️ 只在 `SmfsClient` 静态块注册 → 客户端入口里 `isRegistered()` 大概率 `false`。
> 模板做了兜底渲染器；准备模型后建议直接用 GeckoLib 的 `GeoEntityRenderer`。

---

## 7. GhostUtils（静态工具类，已可用）

```java
static void registerAddonGhostMapping(String ghostType, Function<NbtCompound, ItemStack>);
static void registerAddonGhostMapping(String ghostType, ItemStack);
static void registerAddonDisplayNameMapping(String ghostType, Function<String,String>);
static void registerAddonDisplayNameMapping(String ghostType, String displayName);
static void registerAddonAbilityMapping(String ghostType, Function<String,List<String>>);
static void registerAddonAbilityMapping(String ghostType, List<String> abilities);
static void registerAddonEntityCreationMapping(String ghostType, Function<World,GhostEntity>);
static void registerAddonEntityCreationMapping(String ghostType, EntityType<? extends GhostEntity>);
```

附属模组注册的映射**优先级高于**内置映射。
四个映射（物品 / 名称 / 能力 / 实体）建议全部注册，否则驾驭界面可能显示为空白。

---

## 8. PopupAPI（接口，**仅客户端**）

```java
void showSimplePopup(String title, List<String> contents);
void showSimplePopup(String title, List<String> contents, String buttonText, Runnable callback);
void showTwoColumnPopup(String title, int titleColor, float titleScale, List<String> contents);
void showCustomPopup(PopupConfig config);
void showNotification(String message, int durationTicks);
void showErrorPopup(String) / showSuccessPopup(String);
void closeCurrentPopup();
boolean isPopupOpen();
```

`PopupConfig` 链式 setter：`setTitle / setTitleColor / setTitleScale / setContents /
setTwoColumnLayout / setButtonText / setButtonAction / setShouldPause / setCloseOnEsc`。

> ⚠️ 只能在客户端调用；服务端调用 `getInstance()` 会抛异常（且客户端类在服务端不存在）。

---

## 9. IPlayerData（玩家数据接口）

由 `PlayerEvents` 提供实现，直接用 `PlayerEvents.get*` / `set*` 静态方法即可，不必自己实现接口。

---

## 10. 基类继承要点

### `GhostEntity`

```java
// 构造器（5 个重载，最全的这个最常用）
public GhostEntity(EntityType<? extends GhostEntity> type, World world,
                   boolean hasGhostDomain, int ghostDomainLevel, double ghostDomainRadius, char terrorLevel,
                   int maxSpiritualStrength, int spiritualDamage, int spiritualResistance, float recoveryFactor)
```

- 恐怖等级只接受 `'A'~'D'` 与 `'S'`，其它值一律回落为 `'C'`。
- `protected void initGoals()` 已装配近战 / 游荡 / 注视 / 索敌，**不要重复添加**。
- 覆写 `public boolean shouldAttackPlayer(PlayerEntity)` 控制「是否攻击该玩家」。
- 公开字段：`public int attackCooldown;`、`public int ghostLevel;`、`public boolean hasGhostDomain;`

### `BaseGhostEyeItem`

```java
public BaseGhostEyeItem(Settings settings, int maxSpiritBonus, int spiritResistanceBonus,
                        int spiritDamageBonus, int sanityBonus, double revivalFactor)
```

三个必须实现的抽象方法：

```java
protected abstract Text getBindSuccessMessage(int slot);
protected abstract void sendSlotsFullMessage(PlayerEntity player);
public abstract String getGhostType();
```

`use()` 已实现完整绑定流程（检查同类型、找空槽、写槽位、弹能力窗、锁鬼），**不要覆写**。

---

## 11. GhostDomainExtension（鬼域开关扩展，静态注册）

本体 K 键最终走 `GhostDomainManager#toggleGhostDomain`；扩展在**任何内置鬼判断之前**
被查询，所以附属鬼可以借此响应 K，而不要求自己的鬼是主鬼。

```java
GhostDomainManager.registerGhostDomainExtension(new GhostDomainManager.GhostDomainExtension() {
    @Override
    public boolean matches(PlayerEntity player, ItemStack mainHand) {
        // 这里决定「这次 K 归不归我管」；mainHand 是主手物品
        return false;
    }

    @Override
    public void enable(PlayerEntity player, int level) {
        // 打开你的鬼域；level 是本体的自定义鬼域等级（默认 1）
    }

    @Override
    public boolean bypassesSilenceCheck(PlayerEntity player) {
        return false; // 默认 false：被 smfs:silence 压住时不能开域
    }
});
```

- `matches` 在**每次按 K** 时调用；返回 `true` 会完全接管本次开关，
  连关闭也走 `disableGhostDomain`，不会回调 `enable`。
- 扩展的 `enable` 之后本体还会调一次私有的 `applyLevelAbilities(player, level)`：
  等级 ≥3 会给飞行。自定义鬼域如果不想被这份飞行影响，需要在自己的 tick 里回收。
- 主鬼是本体鬼域鬼（鬼眼 / 鬼火 / 雾鬼…）时，扩展应返回 `false`，
  把开关让给本体，避免把本体鬼域顶掉。

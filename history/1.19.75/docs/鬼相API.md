# 鬼相 API

给附属模组作者用的鬼相适配入口。

包名：`he.api.GuiXiangApi`

## 先判断：要不要注册

鬼相有两层适配：

1. **自动桥（默认，优先）**
   - 目标鬼有 `BaseGhostEyeItem` 驾驭物，就能被化相。
   - 目标鬼走本体 `GhostSkillSystem` 的 V/G/N/J，自动桥会在化相期间把“当前鬼类型”临时换成目标鬼，直接复用本体技能表、等级、冷却、鬼域门槛、沉寂判定。
   - 目标鬼走本体 `GhostDomainManager` 的 K 鬼域，自动桥会临时虚拟主鬼槽，借本体自己的开域分支开目标鬼域；附属自己注册的 `GhostDomainExtension`（包括要求手持域钥匙的）也会被自动桥用目标鬼的驾驭物匹配。
   - 这类鬼**不需要注册 API**。

2. **API（后手）**
   - 目标鬼有自己的按键、自己的网络包、自己的技能控制器，自动桥接不上时，再注册。
   - API 只在“鬼相化相成该鬼，且鬼相仍是主鬼”时调用；解除化相 / 切走主鬼后不再调用。
   - 技能数值、冷却、副作用由适配方自己负责。

## 注册技能

```java
import he.api.GuiXiangApi;

GuiXiangApi.registerSkill("my_ghost", GuiXiangApi.Skill.V,
        (player, ghostType, level) -> {
            // 在这里执行目标鬼的 V 技能
            // player 是 ServerPlayerEntity，ghostType 是 "my_ghost"，level 是相等级
            return true; // true = 已处理；false = 交给鬼相兜底
        });
```

四个键分别注册：

```java
GuiXiangApi.registerSkill("my_ghost", GuiXiangApi.Skill.G, handlerG);
GuiXiangApi.registerSkill("my_ghost", GuiXiangApi.Skill.N, handlerN);
GuiXiangApi.registerSkill("my_ghost", GuiXiangApi.Skill.J, handlerJ);
```

## 注册鬼域

```java
GuiXiangApi.registerDomain("my_ghost", new GuiXiangApi.DomainHandler() {
    @Override
    public boolean open(ServerPlayerEntity player, String ghostType, int level) {
        // 打开目标鬼的鬼域
        return true;
    }

    @Override
    public boolean close(ServerPlayerEntity player, String ghostType) {
        // 清理鬼域
        return true;
    }

    @Override
    public boolean isOpen(ServerPlayerEntity player, String ghostType) {
        // 自定义域不用本体效果实现时覆盖它，K 才能第二次按关闭
        return false;
    }
});
```

K 的处理顺序：

1. 白板鬼相：鬼相红域。
2. 化相成无视 / 无闻：本模组复制黑域。
3. 化相成其他鬼：
   - 先尝试本体 `toggleGhostDomain`（自动桥，主包鬼域 / 附属自己的 `GhostDomainExtension` 直接开）；
   - 自动桥开不出来，再从玩家真实驾驭的鬼里找一只能开的本体 / 附属域；
   - 再退到无闻 / 无视黑域兜底；
   - 最后调 `GuiXiangApi.openDomain`；
   - 都没有就安静地不开，不提示“这个相没有鬼域”。

关闭时，本体 `disableGhostDomain` 和鬼相解除都会调 `GuiXiangApi.closeDomain`，请保证 `close` 可重复调用。

## 注册被动

```java
GuiXiangApi.registerPassive("my_ghost", (player, ghostType, level) -> {
    // 每秒一次
});
```

## 化相开始 / 结束

```java
GuiXiangApi.registerListener("my_ghost", new GuiXiangApi.Listener() {
    @Override
    public void onBegin(ServerPlayerEntity player, String ghostType, int level) {
    }

    @Override
    public void onEnd(ServerPlayerEntity player, String ghostType, int level) {
    }
});
```

## 查询

```java
GuiXiangApi.isActive(player);       // 是否在化相
GuiXiangApi.activeType(player);     // 当前相的目标鬼类型；不在化相为 null
GuiXiangApi.level(player);          // 当前相等级快照；不在化相为 0
GuiXiangApi.isMain(player);         // 鬼相现在是不是主鬼
GuiXiangApi.hasSkill(type, skill);  // 是否注册了某个键
GuiXiangApi.hasDomain(type);        // 是否注册了鬼域
```

## 注册时机

在主模组的 common 初始化里注册，客户端和服务端都会执行：

```java
public void onInitialize() {
    GuiXiangApi.registerSkill(...);
    GuiXiangApi.registerDomain(...);
}
```

`ghostType` 必须和 `BaseGhostEyeItem#getGhostType()` 完全一致。

## 注意

- API 技能通过服务端路由调用：V/G/N 走 `ACTION_GUIXIANG_V/G/N`，J 走 `ACTION_ATTACK`，服务端再转给 API。
- 客户端注册了某个键，该键才会走 API；注册请在 common 初始化里做，客户端和服务端都要有。
- 不要在自己的 `close` 里再调 `GhostDomainManager.disableGhostDomain`，避免递归。
- 自动桥能连的鬼不要注册 API，避免两套逻辑同时生效。

## 本体驾驭面板显示

化相期间不再单独做 HUD。打开本体驾驭面板时，主鬼槽会显示成目标鬼的驾驭物，
名字带「（鬼相）」；点开槽位弹出的技能说明就是目标鬼的 V/G/N/J / 鬼域说明。
显示只发生在面板打开时，不改真实 NBT，也不影响技能判定。

附属只要用 `BaseGhostEyeItem` 注册鬼，并把技能说明注册进本体的
`GhostUtils.registerAddonAbilityMapping`，面板就能直接显示；不需要额外接 API。

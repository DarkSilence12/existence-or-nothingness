package he.player;

/**
 * 玩家身上的「无我鬼 · 自我值」载体。
 *
 * <p>由 {@code he.mixin.WuwoSelfNbtMixin} 给 {@code PlayerEntity} 实现，
 * 并随玩家 NBT 一起存盘。
 *
 * <p>0 = 自我彻底丢失（丢失自我）；100 = 完整。
 * 异类另用 {@link #eon$isWuwoDead()} 记录「永久死档」状态，管理员 restore 才清。
 *
 * @author 长河
 * @license MIT
 */
public interface SelfCarrier {

	/** 当前自我值（0~100）。 */
	int eon$getWuwoSelf();

	/** 设置自我值（调用方负责夹取范围）。 */
	void eon$setWuwoSelf(int value);

	/** 是否已经被永久死档锁定（旁观锁定）。 */
	boolean eon$isWuwoDead();

	/** 设置永久死档标记。 */
	void eon$setWuwoDead(boolean dead);

	/** 异类成为时是否已经初始化过自我值（只初始化一次，不随重启重置）。 */
	boolean eon$isAnomalySelfInit();

	/** 标记异类的自我值已初始化。 */
	void eon$setAnomalySelfInit(boolean value);

	/** 是否有一条「流放在无我之境」的记录。 */
	boolean eon$isWuwoLost();

	/** 记录死档点（维度 + 坐标）。 */
	void eon$setWuwoLostSpot(String dimension, int x, int y, int z);

	/** 清掉流放记录。 */
	void eon$clearWuwoLost();

	/** 死档点维度 id（没有记录时为空串）。 */
	String eon$getWuwoLostDimension();

	int eon$getWuwoLostX();

	int eon$getWuwoLostY();

	int eon$getWuwoLostZ();

	/**
	 * 是否欠着一次「死亡后五鬼重嵌」。
	 *
	 * <p>死亡时置位、补全成功后清掉，随玩家 NBT 存盘——所以重启服务器后上线
	 * 仍然知道「这个人该死档重嵌」，不会因为重启把标记洗掉。
	 */
	boolean eon$isGhostRestorePending();

	/** 设置「欠一次五鬼重嵌」标记。 */
	void eon$setGhostRestorePending(boolean value);
}

package he.watch.api;

import java.util.UUID;

/**
 * 「某个玩家此刻在谁的记忆世界里」的只读快照（A 线提供，B 线消费）。
 *
 * @param ownerUuid 该维度的主人 UUID
 * @param ownerName 主人显示名（已经处理过重名情况，直接可显示）
 * @param owner     当前玩家是不是主人本人
 * @param canEdit   当前玩家在这个维度里能否改方块（B 线只用来提示，不参与判定）
 * @author 长河
 * @license MIT
 */
public record MemoryContext(UUID ownerUuid, String ownerName, boolean owner, boolean canEdit) {
}
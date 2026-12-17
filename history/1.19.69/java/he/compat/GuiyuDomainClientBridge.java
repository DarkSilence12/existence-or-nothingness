package he.compat;

import com.bai.guiyu.api.GuiyuDomainClientAPI;
import com.bai.guiyu.patch.network.GhostDomainSync;

import java.util.UUID;

/**
 * guiyu 客户端快照查询的直接 API 桥。
 *
 * <p>服务端不应该触碰本类：它引用客户端域查询 API。{@link GuiyuDomainCompat}
 * 只在客户端的 {@code hasPlayerDomainSnapshot} 里调用它。
 *
 * @author 长河
 * @license MIT
 */
final class GuiyuDomainClientBridge {

	private GuiyuDomainClientBridge() {
	}

	static boolean hasPlayerDomainSnapshot(UUID owner) {
		for (GhostDomainSync.Snapshot snapshot : GuiyuDomainClientAPI.domains()) {
			if (snapshot != null && owner.equals(snapshot.owner()) && snapshot.player()) {
				return true;
			}
		}
		return false;
	}
}

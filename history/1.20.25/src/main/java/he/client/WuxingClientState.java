package he.client;

import he.network.ModNetworking;
import net.fabricmc.api.EnvType;
import net.fabricmc.api.Environment;
import net.fabricmc.fabric.api.client.networking.v1.ClientPlayNetworking;
import net.fabricmc.fabric.api.networking.v1.PacketByteBufs;
import net.minecraft.client.MinecraftClient;
import net.minecraft.client.network.ClientPlayerEntity;
import net.minecraft.entity.Entity;
import net.minecraft.network.PacketByteBuf;

import java.util.HashMap;
import java.util.Map;
import java.util.UUID;

/**
 * 无形鬼的客户端状态：<b>所有玩家的身形消失度</b>。
 *
 * <p>服务端每秒只在变化时下发一条 {@code s2c_wuxing_form}，
 * 客户端按 UUID 存表，渲染时按比例把身体调透明。
 *
 * <p>另外提供「带移动键方向的抹去身形发包」：本体 J 键的派发在客户端，
 * 只有这里能读到 {@code player.input}。
 *
 * @author 长河
 * @license MIT
 */
@Environment(EnvType.CLIENT)
public final class WuxingClientState {

	private static final Map<UUID, Integer> FORMS = new HashMap<>();

	private WuxingClientState() {
	}

	/** 收到服务端下发的消失度。 */
	public static void applyForm(UUID id, int percent) {
		if (id == null) {
			return;
		}
		Integer previous = FORMS.get(id);
		int clamped = Math.max(0, Math.min(100, percent));
		if (previous != null && previous == clamped) {
			return;
		}
		if (clamped <= 0) {
			FORMS.remove(id);
		} else {
			FORMS.put(id, clamped);
		}
		he.ExistenceOrNothingness.LOGGER.info("[EON] 客户端身形消失度 {} -> {}",
				previous == null ? 0 : previous, clamped);
	}

	/** 某个实体的消失度（0 = 完整）。 */
	public static int fade(Entity entity) {
		if (entity == null) {
			return 0;
		}
		Integer value = FORMS.get(entity.getUuid());
		return value == null ? 0 : value;
	}

	/** 按消失度算出的渲染不透明度（1.0 = 完全不透明）。 */
	public static float alpha(Entity entity) {
		int fade = fade(entity);
		if (fade <= 0) {
			return 1.0f;
		}
		// 从第 1 点就开始变淡；满 100 点只剩 0.1
		return Math.max(0.05f, 1.0f - 0.9f * (fade / 100.0f));
	}

	/** 断线时清表。 */
	public static void reset() {
		FORMS.clear();
	}

	/** 发一次「抹去身形」（J），附带当前移动键方向（没按方向键就是 0 / 0）。 */
	public static void sendVanish() {
		MinecraftClient client = MinecraftClient.getInstance();
		float forward = 0.0f;
		float sideways = 0.0f;
		ClientPlayerEntity player = client.player;
		if (player != null && player.input != null) {
			forward = player.input.movementForward;
			sideways = player.input.movementSideways;
		}
		PacketByteBuf buf = PacketByteBufs.create();
		buf.writeByte(eon$toByte(forward));
		buf.writeByte(eon$toByte(sideways));
		ClientPlayNetworking.send(ModNetworking.C2S_WUXING_VANISH, buf);
	}

	private static byte eon$toByte(float value) {
		int scaled = Math.round(value * 100.0f);
		return (byte) Math.max(-127, Math.min(127, scaled));
	}
}

package he.ritual;

import he.registry.ModSounds;
import org.joml.Vector3f;

import java.util.List;
import net.minecraft.class_2338;
import net.minecraft.class_2390;
import net.minecraft.class_2394;
import net.minecraft.class_2398;
import net.minecraft.class_3218;
import net.minecraft.class_3417;
import net.minecraft.class_3419;

/**
 * 异类仪式的全部视听：四声铃、灯灭、冲天光柱、黑色漩涡、爬出拖痕。
 *
 * <p>全部走服务端 {@code spawnParticles} / {@code playSound}：旁边的玩家也能看见听见，
 * 不用新增客户端渲染器，Iris / 光影开着也不会崩。
 *
 * <p>「金黑相间」的做法：同一根柱子上同时撒金粉（{@link class_2390}）和
 * 黑烟（{@code SQUID_INK}），两者密度和扩散半径不同，看上去就是缠在一起的金黑纹。
 *
 * @author 长河
 * @license MIT
 */
final class RitualFx {

	/** 金（四相堂灯笼的魂火色）。 */
	private static final class_2390 GOLD =
			new class_2390(new Vector3f(1.0f, 0.72f, 0.19f), 1.6f);
	/** 暗金，用来做光柱根部的余烬。 */
	private static final class_2390 DIM_GOLD =
			new class_2390(new Vector3f(0.62f, 0.42f, 0.08f), 1.2f);
	/** 黑（存在本身的颜色）。 */
	private static final class_2390 BLACK =
			new class_2390(new Vector3f(0.02f, 0.02f, 0.03f), 1.9f);

	private RitualFx() {
	}

	// ------------------------------------------------------------------
	// 声音
	// ------------------------------------------------------------------

	/** 一声铃。四声铃自己一声比一声沉，第五声由玩家摇。 */
	static void ring(class_3218 world, class_2338 pos, float pitch) {
		world.method_43128(null, pos.method_10263() + 0.5, pos.method_10264() + 0.5, pos.method_10260() + 0.5,
				ModSounds.RITUAL_BELL, class_3419.field_15248, 3.0f, pitch);
	}

	/** 玩家自己摇的第五声：铃在手里，比仪式那四声近。 */
	static void playerRing(class_3218 world, double x, double y, double z) {
		world.method_43128(null, x, y, z, ModSounds.RITUAL_BELL,
				class_3419.field_15248, 2.6f, 0.5f);
	}

	// ------------------------------------------------------------------
	// 灯灭
	// ------------------------------------------------------------------

	/**
	 * 一盏灵魂灯笼熄灭：青火变成黑烟，被吸向棺材。
	 *
	 * @param toward 烟飘向的方向（一般就是黑棺）
	 */
	static void lanternOut(class_3218 world, class_2338 pos, class_2338 toward) {
		double x = pos.method_10263() + 0.5;
		double y = pos.method_10264() + 0.4;
		double z = pos.method_10260() + 0.5;
		world.method_43128(null, x, y, z, class_3417.field_26955,
				class_3419.field_15248, 1.4f, 0.55f);
		world.method_14199(class_2398.field_23114, x, y, z, 26, 0.35, 0.45, 0.35, 0.02);
		world.method_14199(class_2398.field_11237, x, y, z, 16, 0.3, 0.35, 0.3, 0.01);
		// 一缕往棺材飘的黑烟
		double dx = toward.method_10263() + 0.5 - x;
		double dz = toward.method_10260() + 0.5 - z;
		double len = Math.max(1.0, Math.sqrt(dx * dx + dz * dz));
		world.method_14199(BLACK, x + dx * 0.25 / len, y, z + dz * 0.25 / len,
				18, Math.abs(dx) * 0.12, 0.25, Math.abs(dz) * 0.12, 0.02);
	}

	/** 没有灯笼时，用棺材周围一圈黑雾代替「这一盏灭了」的视觉节拍。 */
	static void voidPulse(class_3218 world, class_2338 center) {
		double x = center.method_10263() + 0.5;
		double y = center.method_10264() + 0.6;
		double z = center.method_10260() + 0.5;
		world.method_43128(null, x, y, z, class_3417.field_15102,
				class_3419.field_15248, 1.1f, 0.6f);
		for (int i = 0; i < 12; i++) {
			double a = i * Math.PI * 2.0 / 12.0;
			world.method_14199(BLACK, x + Math.cos(a) * 1.1, y, z + Math.sin(a) * 1.1,
					2, 0.05, 0.1, 0.05, 0.0);
		}
	}

	// ------------------------------------------------------------------
	// 成功演出
	// ------------------------------------------------------------------

	/** 盖子关着的那两秒：棺缝里往外渗黑烟，配合低频心跳声。 */
	static void seam(class_3218 world, class_2338 coffin, int tick) {
		double x = coffin.method_10263() + 0.5;
		double y = coffin.method_10264() + 0.12;
		double z = coffin.method_10260() + 0.5;
		for (int i = 0; i < 4; i++) {
			double dx = (i < 2 ? -0.62 : 0.62) * (i % 2 == 0 ? 1 : -1);
			double dz = (i < 2 ? 0.62 : -0.62);
			world.method_14199(class_2398.field_11237,
					x + dx, y, z + dz, 3, 0.12, 0.06, 0.12, 0.012);
		}
		if (tick % 3 == 0) {
			world.method_14199(BLACK, x, y + 0.2, z, 8, 0.7, 0.1, 0.7, 0.02);
		}
	}

	/** 棺盖被从里面撞开的那一下。 */
	static void burst(class_3218 world, class_2338 coffin) {
		double x = coffin.method_10263() + 0.5;
		double y = coffin.method_10264() + 0.9;
		double z = coffin.method_10260() + 0.5;
		world.method_43128(null, x, y, z, class_3417.field_14858,
				class_3419.field_15251, 1.6f, 0.55f);
		world.method_43128(null, x, y, z, class_3417.field_14567,
				class_3419.field_15245, 1.5f, 0.5f);
		world.method_14199(class_2398.field_11237, x, y, z, 60, 1.2, 0.6, 1.2, 0.06);
		world.method_14199(class_2398.field_23114, x, y, z, 40, 1.0, 0.5, 1.0, 0.05);
		// 向外扩散的黑色冲击环
		for (int i = 0; i < 48; i++) {
			double a = i * Math.PI * 2.0 / 48.0;
			world.method_14199(BLACK, x + Math.cos(a) * 1.2, y + 0.1, z + Math.sin(a) * 1.2,
					1, 0.16, 0.05, 0.16, 0.03);
		}
	}

	/**
	 * 四道冲天光柱：在四盏灵魂灯笼的位置，从柱顶往上 {@value #BEAM_HEIGHT} 格。
	 * 金粉与黑烟同柱叠加，形成金黑相间的纹路。
	 */
	static final int BEAM_HEIGHT = 40;

	static void beams(class_3218 world, List<class_2338> lamps, int tick) {
		if (lamps.isEmpty()) {
			return;
		}
		// 起头两帧弱一点，避免一下子糊满屏幕
		double fade = tick < 40 ? 0.6 : 1.0;
		for (class_2338 lamp : lamps) {
			double x = lamp.method_10263() + 0.5;
			double y = lamp.method_10264() + 1.0;
			double z = lamp.method_10260() + 0.5;
			world.method_14199(GOLD, x, y + BEAM_HEIGHT / 2.0, z,
					(int) (10 * fade), 0.10, BEAM_HEIGHT / 2.0, 0.10, 0.0);
			world.method_14199(class_2398.field_11233, x, y + BEAM_HEIGHT / 2.0, z,
					(int) (7 * fade), 0.16, BEAM_HEIGHT / 2.0, 0.16, 0.0);
			world.method_14199(DIM_GOLD, x, y + 0.4, z, 3, 0.28, 0.15, 0.28, 0.01);
			if (tick % 6 == 0) {
				world.method_14199(class_2398.field_22246, x, y + 0.2, z,
						4, 0.25, 0.12, 0.25, 0.01);
			}
		}
	}

	/** 黑棺周围的黑漩涡：贴地一圈往上升，半径随时间收放。 */
	static void vortex(class_3218 world, class_2338 coffin, int tick) {
		double cx = coffin.method_10263() + 0.5;
		double cz = coffin.method_10260() + 0.5;
		// 漩涡从棺底往上卷 2.5 格
		int arms = 10;
		for (int i = 0; i < arms; i++) {
			double angle = tick * 0.22 + (Math.PI * 2.0 * i / arms);
			double radius = 1.45 + 0.55 * Math.sin(tick * 0.08 + i * 0.7);
			double y = coffin.method_10264() + 0.1 + ((tick * 0.05 + i * 0.13) % 2.4);
			double px = cx + Math.cos(angle) * radius;
			double pz = cz + Math.sin(angle) * radius;
			class_2394 effect = (i % 2 == 0) ? BLACK : class_2398.field_23114;
			world.method_14199(effect, px, y, pz, 1, 0.03, 0.03, 0.03, 0.01);
		}
	}
}

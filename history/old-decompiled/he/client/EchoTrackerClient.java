package he.client;

import he.entity.EchoEntity;
import net.minecraft.class_1297;
import net.minecraft.class_2338;
import net.minecraft.class_243;
import net.minecraft.class_2561;
import net.minecraft.class_310;
import net.minecraft.class_332;
import net.minecraft.class_4184;

/**
 * 虚影追踪的客户端：HUD 指路 + 给虚影描一圈紫色轮廓。
 *
 * <h2>两种表现</h2>
 * <ul>
 *   <li><b>屏幕内</b>：在虚影的投影位置画一个紫色菱形 + 距离，
 *       隔着地形也画（HUD 层，不受遮挡）；</li>
 *   <li><b>屏幕外 / 背后</b>：顶部中间一行「谁 的虚影 · 方向 · 距离 · y」，
 *       方向按世界方位算（南 / 西南 / 西 …），和玩家面朝哪无关。</li>
 * </ul>
 *
 * <p>维度不同时只显示「虚影在 某维度 + 坐标」，并收起描边。
 *
 * <p>坐标来自服务端的死档点记录，所以<b>区块没加载、虚影实体还没进客户端</b>
 * 的时候也能指路；区块加载后服务端会把实体 id 一起发下来，
 * 这时 {@link #tick} 给那个实体挂 {@code setGlowing}，
 * 描边颜色由 {@code EntityGlowColorMixin} 固定成紫色 {@code 0xC060FF}。
 *
 * @author 长河
 * @license MIT
 */
public final class EchoTrackerClient {

	private static final int PURPLE = 0xFFC060FF;

	private static final String LANG = "hud.existence_or_nothingness.";

	/** 世界方位，索引 = round(yaw / 45) & 7；yaw 0 = 南（+Z），90 = 西（-X）。 */
	private static final String[] DIRECTIONS = {
			"south", "southwest", "west", "northwest",
			"north", "northeast", "east", "southeast"
	};

	private static boolean active;
	private static String dimensionId = "";
	private static class_2338 spot = class_2338.field_10980;
	private static int echoEntityId = -1;
	private static String name = "";

	/** 当前被我们挂上描边的虚影。 */
	private static class_1297 highlighted;
	/** 描边是不是我们自己挂的（服务端自己挂的就不去摘）。 */
	private static boolean highlightOwned;

	private EchoTrackerClient() {
	}

	// ------------------------------------------------------------------
	// 收包
	// ------------------------------------------------------------------

	public static void apply(String dimension, class_2338 pos, int entityId, String echoName) {
		dimensionId = dimension == null ? "" : dimension;
		spot = pos == null ? class_2338.field_10980 : pos;
		echoEntityId = entityId;
		name = echoName == null ? "" : echoName;
		active = true;
	}

	public static void clear() {
		active = false;
		echoEntityId = -1;
		name = "";
		releaseHighlight();
	}

	// ------------------------------------------------------------------
	// 每 tick：给虚影补描边
	// ------------------------------------------------------------------

	public static void tick(class_310 client) {
		if (client == null || client.field_1724 == null || client.field_1687 == null) {
			releaseHighlight();
			return;
		}
		if (!active || !inSameDimension(client)) {
			releaseHighlight();
			return;
		}
		class_1297 want = echoEntityId >= 0 ? client.field_1687.method_8469(echoEntityId) : null;
		// 实体 id 会随维度 / 重登变化，再对一遍名字，避免描到别的残响身上
		if (!(want instanceof EchoEntity echo) || want.method_31481()
				|| !echo.getTargetName().equalsIgnoreCase(name)) {
			want = null;
		}
		if (want != highlighted) {
			releaseHighlight();
			if (want != null) {
				highlighted = want;
				highlightOwned = !want.method_5851();
				if (highlightOwned) {
					want.method_5834(true);
				}
			}
			return;
		}
		// 服务端数据同步可能把客户端自己挂的描边冲掉，这里每 tick 补一次
		if (want != null && !want.method_5851()) {
			want.method_5834(true);
			highlightOwned = true;
		}
	}

	private static void releaseHighlight() {
		if (highlighted != null) {
			if (highlightOwned && !highlighted.method_31481()) {
				highlighted.method_5834(false);
			}
			highlighted = null;
			highlightOwned = false;
		}
	}

	/** 给描边染色用：这个实体是不是正在被追踪的虚影。 */
	public static boolean isHighlighted(class_1297 entity) {
		return entity != null && entity == highlighted;
	}

	// ------------------------------------------------------------------
	// HUD
	// ------------------------------------------------------------------

	public static void render(class_332 context) {
		class_310 client = class_310.method_1551();
		if (!active || client.field_1724 == null || client.field_1687 == null || client.field_1690.field_1842) {
			return;
		}
		int width = client.method_22683().method_4486();
		int height = client.method_22683().method_4502();

		if (!inSameDimension(client)) {
			drawTopLine(context, client, width, class_2561.method_43469(LANG + "echo_track_dim",
					class_2561.method_43470(name), dimensionName(dimensionId),
					spot.method_10263(), spot.method_10264(), spot.method_10260()));
			return;
		}

		class_4184 camera = client.field_1773.method_19418();
		class_243 eye = camera.method_19326();
		class_243 rel = new class_243(
				spot.method_10263() + 0.5 - eye.field_1352,
				spot.method_10264() + 0.5 - eye.field_1351,
				spot.method_10260() + 0.5 - eye.field_1350);
		double distance = Math.sqrt(rel.field_1352 * rel.field_1352 + rel.field_1351 * rel.field_1351 + rel.field_1350 * rel.field_1350);

		// 屏幕投影：按本体的朝向约定（yaw 0 = 南/+Z，pitch 正 = 俯视）算
		// 水平 / 垂直偏角，再用 tan 投影到屏幕。不用相机矩阵，避免坐标轴搞反。
		double horizontal = Math.sqrt(rel.field_1352 * rel.field_1352 + rel.field_1350 * rel.field_1350);
		double targetYaw = Math.toDegrees(Math.atan2(-rel.field_1352, rel.field_1350));
		double targetElevation = Math.toDegrees(Math.atan2(rel.field_1351, horizontal));
		double deltaYaw = wrapDegrees(targetYaw - camera.method_19330());
		double deltaPitch = targetElevation + camera.method_19329();
		if (Math.abs(deltaYaw) < 89.0 && Math.abs(deltaPitch) < 89.0) {
			double tanHalf = Math.tan(Math.toRadians((double) client.field_1690.method_41808().method_41753()) / 2.0);
			double aspect = (double) width / Math.max(1, height);
			double ndcX = Math.tan(Math.toRadians(deltaYaw)) / (aspect * tanHalf);
			double ndcY = Math.tan(Math.toRadians(deltaPitch)) / tanHalf;
			int sx = (int) Math.round((0.5 + ndcX * 0.5) * width);
			int sy = (int) Math.round((0.5 - ndcY * 0.5) * height);
			if (sx >= 6 && sx <= width - 6 && sy >= 6 && sy <= height - 6) {
				drawMarker(context, client, sx, sy, distance);
				return;
			}
		}

		// 屏幕外 / 背后：顶部一行方位 + 距离
		int index = ((int) Math.round(Math.toDegrees(Math.atan2(-rel.field_1352, rel.field_1350)) / 45.0)) & 7;
		drawTopLine(context, client, width, class_2561.method_43469(LANG + "echo_track",
				class_2561.method_43470(name),
				class_2561.method_43471(LANG + "dir." + DIRECTIONS[index]),
				(int) Math.round(distance),
				spot.method_10263(), spot.method_10264(), spot.method_10260()));
	}

	/** 顶部居中、带半透明底的一行字。 */
	private static void drawTopLine(class_332 context, class_310 client, int width, class_2561 line) {
		int textWidth = client.field_1772.method_27525(line);
		int x = (width - textWidth) / 2;
		int y = 8;
		context.method_25294(x - 4, y - 3, x + textWidth + 4, y + 12, 0x66000000);
		context.method_27535(client.field_1772, line, x, y, 0xFFFFFF);
	}

	/** 屏幕内的虚影标记：紫色菱形 + 右侧距离。 */
	private static void drawMarker(class_332 context, class_310 client, int x, int y, double distance) {
		// 菱形：7 格高，中间最宽
		context.method_25294(x - 1, y - 3, x + 1, y - 2, PURPLE);
		context.method_25294(x - 2, y - 2, x + 2, y - 1, PURPLE);
		context.method_25294(x - 3, y - 1, x + 3, y + 1, 0x88C060FF);
		context.method_25294(x - 2, y + 1, x + 2, y + 2, PURPLE);
		context.method_25294(x - 1, y + 2, x + 1, y + 3, PURPLE);
		context.method_25294(x, y - 1, x + 1, y, 0xFFFFFFFF);

		class_2561 label = class_2561.method_43469(LANG + "echo_distance", (int) Math.round(distance));
		context.method_27535(client.field_1772, label, x + 6, y - 4, 0xFFE0C0FF);
	}

	/** 把角度差收进 [-180, 180)。 */
	private static double wrapDegrees(double degrees) {
		double value = degrees % 360.0;
		if (value >= 180.0) {
			value -= 360.0;
		} else if (value < -180.0) {
			value += 360.0;
		}
		return value;
	}

	private static boolean inSameDimension(class_310 client) {
		if (client.field_1687 == null) {
			return false;
		}
		return client.field_1687.method_27983().method_29177().toString().equals(dimensionId);
	}

	private static class_2561 dimensionName(String id) {
		if (id == null) {
			return class_2561.method_43470("?");
		}
		switch (id) {
			case "minecraft:overworld":
				return class_2561.method_43471(LANG + "dim.overworld");
			case "minecraft:the_nether":
				return class_2561.method_43471(LANG + "dim.nether");
			case "minecraft:the_end":
				return class_2561.method_43471(LANG + "dim.end");
			case "existence_or_nothingness:wuwo_realm":
				return class_2561.method_43471(LANG + "dim.realm");
			default:
				return class_2561.method_43470(id);
		}
	}
}

package he.client;

import he.entity.EchoEntity;
import net.minecraft.client.MinecraftClient;
import net.minecraft.client.gui.DrawContext;
import net.minecraft.client.render.Camera;
import net.minecraft.entity.Entity;
import net.minecraft.text.Text;
import net.minecraft.util.math.BlockPos;
import net.minecraft.util.math.Vec3d;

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
	private static BlockPos spot = BlockPos.ORIGIN;
	private static int echoEntityId = -1;
	private static String name = "";

	/** 当前被我们挂上描边的虚影。 */
	private static Entity highlighted;
	/** 描边是不是我们自己挂的（服务端自己挂的就不去摘）。 */
	private static boolean highlightOwned;

	private EchoTrackerClient() {
	}

	// ------------------------------------------------------------------
	// 收包
	// ------------------------------------------------------------------

	public static void apply(String dimension, BlockPos pos, int entityId, String echoName) {
		dimensionId = dimension == null ? "" : dimension;
		spot = pos == null ? BlockPos.ORIGIN : pos;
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

	public static void tick(MinecraftClient client) {
		if (client == null || client.player == null || client.world == null) {
			releaseHighlight();
			return;
		}
		if (!active || !inSameDimension(client)) {
			releaseHighlight();
			return;
		}
		Entity want = echoEntityId >= 0 ? client.world.getEntityById(echoEntityId) : null;
		// 实体 id 会随维度 / 重登变化，再对一遍名字，避免描到别的残响身上
		if (!(want instanceof EchoEntity echo) || want.isRemoved()
				|| !echo.getTargetName().equalsIgnoreCase(name)) {
			want = null;
		}
		if (want != highlighted) {
			releaseHighlight();
			if (want != null) {
				highlighted = want;
				highlightOwned = !want.isGlowing();
				if (highlightOwned) {
					want.setGlowing(true);
				}
			}
			return;
		}
		// 服务端数据同步可能把客户端自己挂的描边冲掉，这里每 tick 补一次
		if (want != null && !want.isGlowing()) {
			want.setGlowing(true);
			highlightOwned = true;
		}
	}

	private static void releaseHighlight() {
		if (highlighted != null) {
			if (highlightOwned && !highlighted.isRemoved()) {
				highlighted.setGlowing(false);
			}
			highlighted = null;
			highlightOwned = false;
		}
	}

	/** 给描边染色用：这个实体是不是正在被追踪的虚影。 */
	public static boolean isHighlighted(Entity entity) {
		return entity != null && entity == highlighted;
	}

	// ------------------------------------------------------------------
	// HUD
	// ------------------------------------------------------------------

	public static void render(DrawContext context) {
		MinecraftClient client = MinecraftClient.getInstance();
		if (!active || client.player == null || client.world == null || client.options.hudHidden) {
			return;
		}
		int width = client.getWindow().getScaledWidth();
		int height = client.getWindow().getScaledHeight();

		if (!inSameDimension(client)) {
			drawTopLine(context, client, width, Text.translatable(LANG + "echo_track_dim",
					Text.literal(name), dimensionName(dimensionId),
					spot.getX(), spot.getY(), spot.getZ()));
			return;
		}

		Camera camera = client.gameRenderer.getCamera();
		Vec3d eye = camera.getPos();
		Vec3d rel = new Vec3d(
				spot.getX() + 0.5 - eye.x,
				spot.getY() + 0.5 - eye.y,
				spot.getZ() + 0.5 - eye.z);
		double distance = Math.sqrt(rel.x * rel.x + rel.y * rel.y + rel.z * rel.z);

		// 屏幕投影：按本体的朝向约定（yaw 0 = 南/+Z，pitch 正 = 俯视）算
		// 水平 / 垂直偏角，再用 tan 投影到屏幕。不用相机矩阵，避免坐标轴搞反。
		double horizontal = Math.sqrt(rel.x * rel.x + rel.z * rel.z);
		double targetYaw = Math.toDegrees(Math.atan2(-rel.x, rel.z));
		double targetElevation = Math.toDegrees(Math.atan2(rel.y, horizontal));
		double deltaYaw = wrapDegrees(targetYaw - camera.getYaw());
		double deltaPitch = targetElevation + camera.getPitch();
		if (Math.abs(deltaYaw) < 89.0 && Math.abs(deltaPitch) < 89.0) {
			double tanHalf = Math.tan(Math.toRadians((double) client.options.getFov().getValue()) / 2.0);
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
		int index = ((int) Math.round(Math.toDegrees(Math.atan2(-rel.x, rel.z)) / 45.0)) & 7;
		drawTopLine(context, client, width, Text.translatable(LANG + "echo_track",
				Text.literal(name),
				Text.translatable(LANG + "dir." + DIRECTIONS[index]),
				(int) Math.round(distance),
				spot.getX(), spot.getY(), spot.getZ()));
	}

	/** 顶部居中、带半透明底的一行字。 */
	private static void drawTopLine(DrawContext context, MinecraftClient client, int width, Text line) {
		int textWidth = client.textRenderer.getWidth(line);
		int x = (width - textWidth) / 2;
		int y = 8;
		context.fill(x - 4, y - 3, x + textWidth + 4, y + 12, 0x66000000);
		context.drawTextWithShadow(client.textRenderer, line, x, y, 0xFFFFFF);
	}

	/** 屏幕内的虚影标记：紫色菱形 + 右侧距离。 */
	private static void drawMarker(DrawContext context, MinecraftClient client, int x, int y, double distance) {
		// 菱形：7 格高，中间最宽
		context.fill(x - 1, y - 3, x + 1, y - 2, PURPLE);
		context.fill(x - 2, y - 2, x + 2, y - 1, PURPLE);
		context.fill(x - 3, y - 1, x + 3, y + 1, 0x88C060FF);
		context.fill(x - 2, y + 1, x + 2, y + 2, PURPLE);
		context.fill(x - 1, y + 2, x + 1, y + 3, PURPLE);
		context.fill(x, y - 1, x + 1, y, 0xFFFFFFFF);

		Text label = Text.translatable(LANG + "echo_distance", (int) Math.round(distance));
		context.drawTextWithShadow(client.textRenderer, label, x + 6, y - 4, 0xFFE0C0FF);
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

	private static boolean inSameDimension(MinecraftClient client) {
		if (client.world == null) {
			return false;
		}
		return client.world.getRegistryKey().getValue().toString().equals(dimensionId);
	}

	private static Text dimensionName(String id) {
		if (id == null) {
			return Text.literal("?");
		}
		switch (id) {
			case "minecraft:overworld":
				return Text.translatable(LANG + "dim.overworld");
			case "minecraft:the_nether":
				return Text.translatable(LANG + "dim.nether");
			case "minecraft:the_end":
				return Text.translatable(LANG + "dim.end");
			case "existence_or_nothingness:wuwo_realm":
				return Text.translatable(LANG + "dim.realm");
			default:
				return Text.literal(id);
		}
	}
}

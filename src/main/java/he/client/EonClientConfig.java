package he.client;

import com.google.gson.Gson;
import com.google.gson.GsonBuilder;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import he.ExistenceOrNothingness;
import net.fabricmc.loader.api.FabricLoader;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Locale;

/**
 * 本模组的客户端配置：{@code config/existence_or_nothingness_client.json}。
 *
 * <h2>目前只有一个键：{@code domain_render_mode}</h2>
 * <ul>
 *   <li>{@code "eon"}（默认）—— 神域画面由本模组自研 GLSL 管线（{@code GodDomainVfx}）全权绘制；</li>
 *   <li>{@code "guiyu"} —— 神域画面交给鬼域附属（guiyu）的原生鬼域渲染：本模组不画、不再摘掉
 *       guiyu 的神域快照、并把八芒神冕形状（{@link he.client.domain.DomainShapeBridge}）上传给 guiyu。</li>
 * </ul>
 *
 * <p>读取时机：客户端初始化（{@link #load()}）+ 首次访问；写入时机：面板里切换的一瞬间。
 * 文件不存在 / 读失败 / 值不合法 → 一律回落到默认 {@code eon}，绝不因为配置把游戏绊倒。</p>
 *
 * <p>调试覆盖：{@code -Deon.domain.selfrender}（见 {@code DomainRender}）与
 * {@code -Deon.domain.guiyuShape}（见 {@code DomainShapeBridge}）优先级高于本配置，
 * 只在显式传了系统属性时生效。</p>
 *
 * @author 长河
 * @license MIT
 */
public final class EonClientConfig {

	/** 配置文件相对 {@code config/} 的文件名。 */
	public static final String FILE_NAME = "existence_or_nothingness_client.json";
	/** 配置键：神域渲染模式。 */
	public static final String KEY_DOMAIN_RENDER_MODE = "domain_render_mode";

	/** 渲染模式：本模组自研 GLSL 管线（默认）。 */
	public static final String MODE_EON = "eon";
	/** 渲染模式：鬼域附属 guiyu 原生鬼域渲染。 */
	public static final String MODE_GUIYU = "guiyu";

	private static final Gson GSON = new GsonBuilder().setPrettyPrinting().disableHtmlEscaping().create();

	private static boolean loaded;
	private static String domainRenderMode = MODE_EON;

	private EonClientConfig() {
	}

	private static Path path() {
		return FabricLoader.getInstance().getConfigDir().resolve(FILE_NAME);
	}

	/** 读盘一次（幂等）。任何异常只记一条 warn，回落默认值。 */
	public static synchronized void load() {
		if (loaded) {
			return;
		}
		loaded = true;
		try {
			Path p = path();
			if (!Files.isRegularFile(p)) {
				return;
			}
			String text = Files.readString(p, StandardCharsets.UTF_8);
			JsonElement el = JsonParser.parseString(text);
			if (el != null && el.isJsonObject()) {
				JsonObject obj = el.getAsJsonObject();
				if (obj.has(KEY_DOMAIN_RENDER_MODE) && obj.get(KEY_DOMAIN_RENDER_MODE).isJsonPrimitive()) {
					String v = normalize(obj.get(KEY_DOMAIN_RENDER_MODE).getAsString());
					if (v != null) {
						domainRenderMode = v;
					}
				}
			}
		} catch (Throwable t) {
			ExistenceOrNothingness.LOGGER.warn("[{}] 读取客户端配置 {} 失败，回落默认 {}={}：{}",
					ExistenceOrNothingness.MOD_ID, FILE_NAME, KEY_DOMAIN_RENDER_MODE, MODE_EON, t.toString());
		}
	}

	/** 归一化：{@code eon}/{@code self}/{@code auto} → eon；{@code guiyu} → guiyu；其余 → null（不合法）。 */
	private static String normalize(String raw) {
		if (raw == null) {
			return null;
		}
		String v = raw.trim().toLowerCase(Locale.ROOT);
		if ("eon".equals(v) || "self".equals(v) || "auto".equals(v)) {
			return MODE_EON;
		}
		if ("guiyu".equals(v)) {
			return MODE_GUIYU;
		}
		return null;
	}

	/** 当前神域渲染模式（{@code "eon"} 或 {@code "guiyu"}）。 */
	public static synchronized String domainRenderMode() {
		load();
		return domainRenderMode;
	}

	/** 是否处于「交给鬼域附属 guiyu 渲染」模式。 */
	public static boolean isGuiyuDomainRenderMode() {
		return MODE_GUIYU.equals(domainRenderMode());
	}

	/** eon ↔ guiyu 来回切，返回切换后的模式。 */
	public static synchronized String toggleDomainRenderMode() {
		load();
		String next = MODE_GUIYU.equals(domainRenderMode) ? MODE_EON : MODE_GUIYU;
		domainRenderMode = next;
		save();
		return next;
	}

	/** 写盘：保留文件里已有的其它键，只覆盖本模组认识的键。 */
	public static synchronized void save() {
		try {
			Path p = path();
			JsonObject obj = new JsonObject();
			if (Files.isRegularFile(p)) {
				try {
					JsonElement el = JsonParser.parseString(Files.readString(p, StandardCharsets.UTF_8));
					if (el != null && el.isJsonObject()) {
						obj = el.getAsJsonObject();
					}
				} catch (Throwable ignored) {
					// 旧文件损坏：直接重写
				}
			}
			obj.addProperty(KEY_DOMAIN_RENDER_MODE, domainRenderMode);
			if (p.getParent() != null) {
				Files.createDirectories(p.getParent());
			}
			Files.writeString(p, GSON.toJson(obj), StandardCharsets.UTF_8);
		} catch (Throwable t) {
			ExistenceOrNothingness.LOGGER.warn("[{}] 写入客户端配置 {} 失败：{}",
					ExistenceOrNothingness.MOD_ID, FILE_NAME, t.toString());
		}
	}

	/** 仅供自检 / 诊断：清掉内存缓存，下次访问重新读盘。 */
	public static synchronized void reloadForTest() {
		loaded = false;
		domainRenderMode = MODE_EON;
		load();
	}
}
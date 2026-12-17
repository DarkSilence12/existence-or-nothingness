package he.util;

import com.google.gson.Gson;
import com.google.gson.GsonBuilder;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import he.ExistenceOrNothingness;

import java.io.IOException;
import java.io.Writer;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;

/**
 * JSON 存档的原子写与坏档隔离。
 *
 * <p>背景：本模组有多个"自己维护的 JSON 存档"（虚无神、仪式、铃铛、记忆容器等）。
 * 旧写法是 {@code Files.newBufferedWriter(file)} 直接覆写——该调用会先截断原文件再写，
 * 断电/崩溃/硬盘满会留下半截 JSON；而读侧又是"先清空内存集合再解析"，
 * 解析失败后内存停留在空态，下一次周期保存或停服保存就把空态写回，形成
 * "一次崩溃 → 永久丢档"的链。本工具负责两件事：
 *
 * <ol>
 *   <li>{@link #writeAtomic}：先写同目录临时文件，再 {@code ATOMIC_MOVE} 覆盖正式文件，
 *       任何时刻正式文件要么是旧内容、要么是新内容，不会出现半截。</li>
 *   <li>{@link #readOrNull} + {@link #quarantine}：调用方必须先解析成功、再改内存；
 *       解析失败时把坏档挪到 {@code <名>.bad-<时间戳>} 留证，内存态保持原样，
 *       并由调用方把"已加载"标志置 false，从而拒绝后续回写。</li>
 * </ol>
 *
 * <p>调用方的标准形状（顺序不能反）：
 *
 * <pre>{@code
 * JsonObject obj;
 * try {
 *     obj = JsonFiles.readOrNull(file);          // 只读，不碰内存
 * } catch (Throwable t) {
 *     JsonFiles.quarantine(file);                // 坏档留证
 *     loaded = false;                            // 拒绝回写
 *     return;
 * }
 * if (obj == null) { loaded = true; return; }     // 全新存档
 * try {
 *     // 解析成功的 JSON → 才允许清空并重建内存集合
 *     loaded = true;
 * } catch (Throwable t) {
 *     loaded = false;                            // 重建中途失败同样拒绝回写
 * }
 * }</pre>
 *
 * <p>注意：本类只解决"原子性"与"坏档不覆盖"，不改变任何字段语义。
 *
 * @author 长河
 * @license MIT
 */
public final class JsonFiles {

	private static final Gson GSON = new GsonBuilder().setPrettyPrinting().create();

	private static final DateTimeFormatter STAMP = DateTimeFormatter.ofPattern("yyyyMMdd-HHmmss");

	private JsonFiles() {
	}

	/**
	 * 读一个 JSON 对象文件。
	 *
	 * @return 文件不存在时返回 {@code null}（调用方应按"全新存档"处理）；否则返回解析结果
	 * @throws IOException 文件读不了、内容为空、不是 JSON 对象，或 JSON 语法错误
	 */
	public static JsonObject readOrNull(Path file) throws IOException {
		if (file == null) {
			return null;
		}
		if (!Files.exists(file)) {
			return null;
		}
		String text = Files.readString(file, StandardCharsets.UTF_8);
		if (text == null || text.isBlank()) {
			throw new IOException("存档内容为空: " + file);
		}
		JsonElement element;
		try {
			element = JsonParser.parseString(text);
		} catch (RuntimeException exception) {
			throw new IOException("JSON 语法错误: " + file, exception);
		}
		if (element == null || !element.isJsonObject()) {
			throw new IOException("存档根节点不是 JSON 对象: " + file);
		}
		return element.getAsJsonObject();
	}

	/**
	 * 原子写一个 JSON 文件。
	 *
	 * @return 写入并落盘成功返回 {@code true}；失败返回 {@code false}（调用方应保留内存脏态，下次再试）
	 */
	public static boolean writeAtomic(Path file, JsonElement json) {
		if (file == null || json == null) {
			return false;
		}
		Path tmp = null;
		try {
			Files.createDirectories(file.getParent());
			tmp = Files.createTempFile(file.getParent(), file.getFileName().toString(), ".tmp");
			try (Writer writer = Files.newBufferedWriter(tmp, StandardCharsets.UTF_8)) {
				GSON.toJson(json, writer);
			}
			try {
				Files.move(tmp, file, StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE);
			} catch (java.nio.file.AtomicMoveNotSupportedException exception) {
				// 极少数文件系统不支持原子移动，退化为普通替换（仍比直接截断安全）
				Files.move(tmp, file, StandardCopyOption.REPLACE_EXISTING);
			}
			tmp = null;
			return true;
		} catch (Throwable throwable) {
			ExistenceOrNothingness.LOGGER.warn("[{}] JSON 存档写入失败: {}", ExistenceOrNothingness.MOD_ID, file, throwable);
			return false;
		} finally {
			if (tmp != null) {
				try {
					Files.deleteIfExists(tmp);
				} catch (IOException ignored) {
					// 临时文件清理失败不影响正式存档
				}
			}
		}
	}

	/**
	 * 把坏掉的存档挪到同目录的 {@code <名>.bad-<时间戳>}，保留现场供事后分析。
	 *
	 * <p>只做"挪走"，不删除、不改名目标以外的任何文件。
	 *
	 * @return 备份文件的路径；失败或源文件不存在时返回 {@code null}
	 */
	public static Path quarantine(Path file) {
		if (file == null || !Files.exists(file)) {
			return null;
		}
		Path backup = file.resolveSibling(file.getFileName().toString() + ".bad-" + LocalDateTime.now().format(STAMP));
		try {
			Files.createDirectories(file.getParent());
			Files.move(file, backup, StandardCopyOption.REPLACE_EXISTING);
			ExistenceOrNothingness.LOGGER.warn("[{}] 存档已损坏，已备份为 {}", ExistenceOrNothingness.MOD_ID, backup.getFileName());
			return backup;
		} catch (Throwable throwable) {
			ExistenceOrNothingness.LOGGER.warn("[{}] 存档损坏且备份失败: {}", ExistenceOrNothingness.MOD_ID, file, throwable);
			return null;
		}
	}
}

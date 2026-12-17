package he.watch.stream.codec;

import javax.imageio.IIOImage;
import javax.imageio.ImageIO;
import javax.imageio.ImageWriteParam;
import javax.imageio.ImageWriter;
import javax.imageio.stream.ImageOutputStream;
import java.awt.image.BufferedImage;
import java.awt.image.DataBufferInt;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.nio.ByteBuffer;
import java.util.ArrayList;
import java.util.List;

/**
 * 纯 JDK 的帧编解码工具（不依赖任何 Minecraft / LWJGL 类），
 * 因此可以脱离游戏单独编译运行，做「四档 × 20/45/60fps」本地 JPEG 落盘验证。
 *
 * <h2>方向约定（重要）</h2>
 * <ul>
 *   <li>{@code glReadPixels} 读回的 RGBA 缓冲第 0 行是画面<b>底部</b>（GL 约定）；</li>
 *   <li>{@link #encodeRgbaToJpeg} 逐行垂直翻转后写入 {@link BufferedImage}（第 0 行=顶部），
 *       保证落盘 JPEG 与正常看图一致；</li>
 *   <li>{@link #fillRgbaFlipped} 解码后再翻转回 GL 行序（第 0 行=纹理底部），
 *       配合天幕板 UV（底部顶点 v=0）显示为正立画面。</li>
 * </ul>
 *
 * @author 长河
 * @license MIT
 */
public final class JpegFrames {

	private JpegFrames() {
	}

	/**
	 * GL 读回的 RGBA（自下而上）→ 垂直翻转 → JPEG 字节。
	 *
	 * @param rgba    紧凑 RGBA，长度至少 width*height*4
	 * @param width   宽
	 * @param height  高
	 * @param quality JPEG 质量（0~1，契约固定 0.6）
	 * @return JPEG 编码字节
	 */
	public static byte[] encodeRgbaToJpeg(byte[] rgba, int width, int height, float quality) {
		if (rgba == null || width <= 0 || height <= 0 || rgba.length < width * height * 4) {
			throw new IllegalArgumentException("非法 RGBA 帧: " + width + "x" + height
					+ " len=" + (rgba == null ? -1 : rgba.length));
		}
		BufferedImage image = new BufferedImage(width, height, BufferedImage.TYPE_INT_RGB);
		int[] out = ((DataBufferInt) image.getRaster().getDataBuffer()).getData();
		int rowBytes = width * 4;
		for (int y = 0; y < height; y++) {
			int srcRow = (height - 1 - y) * rowBytes;
			int dstRow = y * width;
			for (int x = 0; x < width; x++) {
				int s = srcRow + x * 4;
				int r = rgba[s] & 0xFF;
				int g = rgba[s + 1] & 0xFF;
				int b = rgba[s + 2] & 0xFF;
				out[dstRow + x] = (r << 16) | (g << 8) | b;
			}
		}
		return writeJpeg(image, quality);
	}

	/** 把 BufferedImage 以指定质量编码为 JPEG。 */
	public static byte[] writeJpeg(BufferedImage image, float quality) {
		ImageWriter writer = ImageIO.getImageWritersByFormatName("jpeg").next();
		ImageWriteParam param = writer.getDefaultWriteParam();
		param.setCompressionMode(ImageWriteParam.MODE_EXPLICIT);
		param.setCompressionQuality(quality);
		ByteArrayOutputStream baos = new ByteArrayOutputStream(64 * 1024);
		try (ImageOutputStream ios = ImageIO.createImageOutputStream(baos)) {
			writer.setOutput(ios);
			writer.write(null, new IIOImage(image, null, null), param);
			ios.flush();
		} catch (Exception e) {
			throw new IllegalStateException("JPEG 编码失败", e);
		} finally {
			writer.dispose();
		}
		return baos.toByteArray();
	}

	/** 计算分片数 = ceil(length / maxChunk)。 */
	public static int chunkCount(int jpegLength, int maxChunk) {
		if (jpegLength <= 0 || maxChunk <= 0) {
			return 0;
		}
		return (jpegLength + maxChunk - 1) / maxChunk;
	}

	/** 按 maxChunk 把字节数组切成若干片（最后一片可能更短）。 */
	public static List<byte[]> chunk(byte[] data, int maxChunk) {
		List<byte[]> chunks = new ArrayList<>();
		int count = chunkCount(data.length, maxChunk);
		for (int i = 0; i < count; i++) {
			int from = i * maxChunk;
			int len = Math.min(maxChunk, data.length - from);
			byte[] part = new byte[len];
			System.arraycopy(data, from, part, 0, len);
			chunks.add(part);
		}
		return chunks;
	}

	/** 解码 JPEG 为 BufferedImage（观看端后台线程调用）。 */
	public static BufferedImage decodeJpeg(byte[] jpeg) {
		try (ByteArrayInputStream in = new ByteArrayInputStream(jpeg)) {
			BufferedImage image = ImageIO.read(in);
			if (image == null) {
				throw new IllegalStateException("ImageIO 无法解码该 JPEG");
			}
			return image;
		} catch (Exception e) {
			throw new IllegalStateException("JPEG 解码失败", e);
		}
	}

	/**
	 * 把解码后的自上而下 BufferedImage 转成 GL 上传用 RGBA，同时垂直翻转：
	 * 输出缓冲第 0 行对应画面底部（GL 纹理行序）。写入后 buffer 已 flip（position=0，
	 * limit=width*height*4），可直接传给 {@code glTexSubImage2D}。
	 *
	 * @param image 解码图
	 * @param out   容量至少 width*height*4 的直接缓冲
	 */
	public static void fillRgbaFlipped(BufferedImage image, ByteBuffer out) {
		int width = image.getWidth();
		int height = image.getHeight();
		int[] pixels = image.getRGB(0, 0, width, height, null, 0, width);
		out.clear();
		// 把「自上而下」的图像行 y 写到 GL 缓冲的第 (height-1-y) 行（缓冲第 0 行 = 画面底部）。
		// 必须用绝对下标 put(index, ...) 定位到目标行；若用顺序 put，dstRow 不会生效，
		// 会把图像顶部错放到纹理 t=0（天幕板画面上下颠倒）。
		for (int y = 0; y < height; y++) {
			int srcRow = y * width;
			int dstRow = (height - 1 - y) * width;
			for (int x = 0; x < width; x++) {
				int rgb = pixels[srcRow + x];
				int dst = (dstRow + x) * 4;
				out.put(dst, (byte) ((rgb >> 16) & 0xFF));
				out.put(dst + 1, (byte) ((rgb >> 8) & 0xFF));
				out.put(dst + 2, (byte) (rgb & 0xFF));
				out.put(dst + 3, (byte) 0xFF);
			}
		}
		// 绝对 put 不移动 position；显式复位为可读状态，供 glTexSubImage2D 从 0 读满整帧。
		out.position(0);
		out.limit(width * height * 4);
	}
}

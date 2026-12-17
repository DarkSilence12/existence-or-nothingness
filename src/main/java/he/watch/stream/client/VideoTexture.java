package he.watch.stream.client;

import net.minecraft.client.texture.AbstractTexture;
import net.minecraft.resource.ResourceManager;
import org.lwjgl.opengl.GL11;
import org.lwjgl.opengl.GL12;

import java.nio.ByteBuffer;

/**
 * 天幕板用的动态 RGBA 纹理：构造时分配存储，之后每帧用
 * {@code glTexSubImage2D} 局部上传（不逐像素 setPixelRGBA）。
 *
 * <p>必须在渲染线程创建 / 上传 / 删除（GL 上下文线程）。
 *
 * @author 长河
 * @license MIT
 */
final class VideoTexture extends AbstractTexture {

	private final int width;
	private final int height;

	VideoTexture(int width, int height) {
		this.width = width;
		this.height = height;
		this.glId = GL11.glGenTextures();
		bindTexture();
		GL11.glTexParameteri(GL11.GL_TEXTURE_2D, GL11.GL_TEXTURE_MIN_FILTER, GL11.GL_LINEAR);
		GL11.glTexParameteri(GL11.GL_TEXTURE_2D, GL11.GL_TEXTURE_MAG_FILTER, GL11.GL_LINEAR);
		GL11.glTexParameteri(GL11.GL_TEXTURE_2D, GL11.GL_TEXTURE_WRAP_S, GL12.GL_CLAMP_TO_EDGE);
		GL11.glTexParameteri(GL11.GL_TEXTURE_2D, GL11.GL_TEXTURE_WRAP_T, GL12.GL_CLAMP_TO_EDGE);
		// 先分配空存储，后续 glTexSubImage2D 填充。
		GL11.glTexImage2D(GL11.GL_TEXTURE_2D, 0, GL11.GL_RGBA, width, height, 0,
				GL11.GL_RGBA, GL11.GL_UNSIGNED_BYTE, (ByteBuffer) null);
	}

	/** 上传一帧 RGBA（buffer 已 flip，position=0，limit=width*height*4）。 */
	void upload(ByteBuffer rgba) {
		bindTexture();
		GL11.glTexSubImage2D(GL11.GL_TEXTURE_2D, 0, 0, 0, width, height,
				GL11.GL_RGBA, GL11.GL_UNSIGNED_BYTE, rgba);
	}

	@Override
	public void load(ResourceManager manager) {
		// 动态纹理不来自资源包，无需加载。
	}

	@Override
	public void close() {
		if (glId != -1) {
			GL11.glDeleteTextures(glId);
			glId = -1;
		}
	}
}

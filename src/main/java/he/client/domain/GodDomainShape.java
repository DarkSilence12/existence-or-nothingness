package he.client.domain;

/**
 * 神域 · 随身域的专属域形状：<b>八芒神冕</b>。
 *
 * <h2>它长什么样</h2>
 * 一颗八芒罗盘星（128×128 位图，与 guiyu 的 {@code DomainShape} 同格式）：
 * <ul>
 *   <li>四个正方向（上下左右）的<b>长芒</b>，尖到约 {@code 0.985 R}；</li>
 *   <li>四个斜方向的<b>中芒</b>，尖到约 {@code 0.78 R}；</li>
 *   <li>八道内凹的<b>谷</b>，谷底约 {@code 0.46 R}。</li>
 * </ul>
 * 整个图形是「星形域」：每个角度上只有一段从圆心出发的实心半径
 * {@code [0, R(θ)]}，没有洞、没有断环 —— guiyu 的 {@code radial()} 从中心向外
 * 射线扫描时取到的是唯一的外沿，我们的自绘也按同一条外沿走。
 *
 * <h2>怎么生成</h2>
 * 纯 Java 确定性生成（参数方程 + 128×128 采样），不依赖任何美术文件、不依赖随机数：
 * 对每个像素取格心 {@code (x+0.5, y+0.5)}，换成以 (63.5, 63.5) 为原点、半径 64 像素为 1
 * 的归一化坐标，落在 {@code r ≤ R(θ)} 里就置 1。
 * {@code R(θ)} 用极坐标下的直边公式（两点间一条直线）：
 * <pre>
 *   r(θ) = R_a·R_b·sin(Δ) / ( R_b·sin(θ_b-θ) + R_a·sin(θ-θ_a) )
 * </pre>
 * 这样每条边是直的、每个尖是锐的（长芒尖角约 35°、中芒约 50°），
 * 和「罗盘星 / 芒星」在纸面上的样子一致。
 *
 * <h2>谁用同一份</h2>
 * <ul>
 *   <li>{@link DomainShapeBridge}：把 {@link #mask()} 上传给 guiyu（{@code guiyu:shape_upload}）
 *       并注入域主本地的形状缓存 —— guiyu 的新鬼域网格渲染器就用它造格子墙；</li>
 *   <li>{@link DomainRender}：自绘球壳 / 地面金环 / 屏幕金环时用 {@link #radialAt(double)}
 *       把水平半径按角度缩放 —— 两路渲染出来是<b>同一个形状</b>。</li>
 * </ul>
 *
 * @author 长河
 * @license MIT
 */
public final class GodDomainShape {

	/** 位图边长（与 guiyu DomainShape.SIZE 一致）。 */
	public static final int SIZE = 128;
	/** 像素总数。 */
	public static final int CELLS = SIZE * SIZE;
	/** 位图字节数：16384 / 8 = 2048。 */
	public static final int BYTE_LENGTH = CELLS / 8;

	/** 形状名（写进日志 / 交付说明）。 */
	public static final String NAME = "八芒神冕";
	/** 形状版本：形状参数一改就 +1，桥接层按它判断「要不要重新上传」。 */
	public static final int VERSION = 1;

	// 轮廓参数（单位：外接圆半径 = 1，中心 63.5, 63.5）
	/** 四正方向长芒的尖半径。 */
	private static final double LONG_TIP = 0.985;
	/** 四斜方向中芒的尖半径。 */
	private static final double DIAGONAL_TIP = 0.78;
	/** 八个谷底的半径。 */
	private static final double VALLEY = 0.46;

	/** 径向表的角度分辨率（每 1° 一格）。 */
	private static final int RADIAL_STEPS = 360;

	private static final byte[] MASK = buildMask();
	private static final float[] RADIAL = buildRadial(MASK, RADIAL_STEPS);

	private GodDomainShape() {
	}

	// ------------------------------------------------------------------
	// 对外：位图 / 径向表
	// ------------------------------------------------------------------

	/** 2048 字节的位图（拷贝一份，调用方改不到缓存）。位序与 guiyu 的 {@code toBytes()} 一致。 */
	public static byte[] mask() {
		byte[] copy = new byte[BYTE_LENGTH];
		System.arraycopy(MASK, 0, copy, 0, BYTE_LENGTH);
		return copy;
	}

	/** 形状版本号（参数变了才变）。 */
	public static int version() {
		return VERSION;
	}

	/**
	 * 某个角度上的外沿半径（单位：域半径 = 1）。
	 *
	 * <p>角度就是 guiyu / 本模组画水平圆时的参数：{@code x = cos(a), z = sin(a)}。
	 * 表里存的是 360 个采样、运行时线性插值，一次查表两次乘加 —— 不在渲染热路径里扫位图。
	 */
	public static double radialAt(double angle) {
		double twoPi = Math.PI * 2.0;
		double a = angle % twoPi;
		if (a < 0.0) {
			a += twoPi;
		}
		double f = a / twoPi * RADIAL_STEPS;
		int i0 = (int) f;
		if (i0 >= RADIAL_STEPS) {
			i0 = RADIAL_STEPS - 1;
		}
		int i1 = (i0 + 1) % RADIAL_STEPS;
		double t = f - i0;
		return RADIAL[i0] + (RADIAL[i1] - RADIAL[i0]) * t;
	}

	/** 径向表的一份拷贝（只读用途：测试 / 诊断 / ASCII 预览）。 */
	public static float[] radialProfile() {
		float[] copy = new float[RADIAL.length];
		System.arraycopy(RADIAL, 0, copy, 0, RADIAL.length);
		return copy;
	}

	/** 位图里第 (x, y) 格是不是实心；越界算空。 */
	public static boolean inside(int x, int y) {
		if (x < 0 || y < 0 || x >= SIZE || y >= SIZE) {
			return false;
		}
		int idx = y * SIZE + x;
		return (MASK[idx >> 3] & (1 << (idx & 7))) != 0;
	}

	// ------------------------------------------------------------------
	// 生成
	// ------------------------------------------------------------------

	/**
	 * 某一方向上的外沿半径（解析式）。
	 *
	 * <p>先把角度折进 90° 的扇区、再关于 45° 镜面对称，得到 {@code f ∈ [0°, 45°]}：
	 * {@code f=0°} 是正方向长芒的尖，{@code f=22.5°} 是谷底，{@code f=45°} 是斜方向中芒的尖。
	 */
	private static double radiusAt(double theta) {
		double quarter = Math.PI / 2.0;
		double m = theta % quarter;
		if (m < 0.0) {
			m += quarter;
		}
		double f = Math.min(m, quarter - m);
		double valleyAngle = Math.PI / 8.0;
		if (f <= valleyAngle) {
			return edge(LONG_TIP, VALLEY, valleyAngle, f);
		}
		return edge(VALLEY, DIAGONAL_TIP, Math.PI / 4.0 - valleyAngle, f - valleyAngle);
	}

	/** 极坐标下一条直线边：从 (θ=0, r=ra) 画到 (θ=delta, r=rb)，返回 θ=t 处的半径。 */
	private static double edge(double ra, double rb, double delta, double t) {
		if (t <= 0.0) {
			return ra;
		}
		if (t >= delta) {
			return rb;
		}
		double sinDelta = Math.sin(delta);
		double denom = rb * Math.sin(delta - t) + ra * Math.sin(t);
		if (denom <= 1.0E-9) {
			return rb;
		}
		return ra * rb * sinDelta / denom;
	}

	private static byte[] buildMask() {
		byte[] mask = new byte[BYTE_LENGTH];
		for (int y = 0; y < SIZE; y++) {
			for (int x = 0; x < SIZE; x++) {
				double nx = ((x + 0.5) - 64.0) / 64.0;
				double ny = ((y + 0.5) - 64.0) / 64.0;
				double r = Math.sqrt(nx * nx + ny * ny);
				double theta = Math.atan2(ny, nx);
				if (r <= radiusAt(theta)) {
					int idx = y * SIZE + x;
					mask[idx >> 3] |= (byte) (1 << (idx & 7));
				}
			}
		}
		return mask;
	}

	/**
	 * 与 guiyu {@code DomainShape.radial(n)} 完全同一套扫描：
	 * 从 r=0.02 起每次 +1/128，沿射线在归一化位图上取样，记下最后一个实心点的 r。
	 */
	private static float[] buildRadial(byte[] mask, int steps) {
		float[] table = new float[steps];
		for (int i = 0; i < steps; i++) {
			double angle = Math.PI * 2.0 * i / steps;
			double cs = Math.cos(angle);
			double sn = Math.sin(angle);
			float best = 0.02f;
			for (float r = 0.02f; r <= 1.45f; r += 0.0078125f) {
				double u = 0.5 + cs * r * 0.5;
				double v = 0.5 + sn * r * 0.5;
				if (u < 0.0 || u > 1.0 || v < 0.0 || v > 1.0) {
					break;
				}
				int xi = (int) Math.floor(u * SIZE);
				int yi = (int) Math.floor(v * SIZE);
				if (xi >= 0 && yi >= 0 && xi < SIZE && yi < SIZE) {
					int idx = yi * SIZE + xi;
					if ((mask[idx >> 3] & (1 << (idx & 7))) != 0) {
						best = r;
					}
				}
			}
			table[i] = best;
		}
		return table;
	}
}
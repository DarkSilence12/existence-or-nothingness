package he.god.domain;

/**
 * 神域的一座中心。
 *
 * <p>神域是「我于何处，何处为我神域」——所以永远有一座跟着神走的
 * {@link #pinned() 随身域}；钉在信标上的域是额外的、不动的中心。
 *
 * <p>这个记录只描述几何，<b>不碰任何鬼域系统</b>：神域是我们自己养的一团
 * 空间，和主包（神秘复苏）的鬼域、鬼域附属（guiyu）的摆放域没有任何关系。
 *
 * @param dim    维度 id 字符串，例如 {@code minecraft:overworld}
 * @param x      中心 X
 * @param y      中心 Y（随身域取神的脚底，信标域取信标上表面）
 * @param z      中心 Z
 * @param radius 半径（格）
 * @param pinned {@code true} = 钉在信标上的固定域，{@code false} = 跟着神走
 * @author 长河
 * @license MIT
 */
public record DomainCenter(String dim, double x, double y, double z, int radius, boolean pinned) {

	/** 随身域。 */
	public static DomainCenter follow(String dim, double x, double y, double z, int radius) {
		return new DomainCenter(dim, x, y, z, radius, false);
	}

	/** 点是否落在这座域里。 */
	public boolean contains(double px, double py, double pz) {
		return squaredDistance(px, py, pz) <= (double) radius * radius;
	}

	public double squaredDistance(double px, double py, double pz) {
		double dx = px - x;
		double dy = py - y;
		double dz = pz - z;
		return dx * dx + dy * dy + dz * dz;
	}

	/** 水平距离的平方（画地面域环用）。 */
	public double squaredDistanceXZ(double px, double pz) {
		double dx = px - x;
		double dz = pz - z;
		return dx * dx + dz * dz;
	}

	public boolean sameDimension(String other) {
		return dim != null && dim.equals(other);
	}
}

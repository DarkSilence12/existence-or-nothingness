/*
 * Existence or Nothingness（存在与虚无）
 * Copyright (c) 2026 长河 (ChangHe)
 *
 * 源代码：MIT License（仅限代码，详见工程根目录 LICENSE）。
 * 美术与内容资产：All Rights Reserved（详见 LICENSE-ASSETS）。
 *
 * @author 长河
 * @license MIT
 */
package he.client;

import com.xie.smfs.entity.GhostEntity;
import he.ExistenceOrNothingness;
import net.fabricmc.fabric.api.client.event.lifecycle.v1.ClientTickEvents;
import net.minecraft.client.MinecraftClient;
import net.minecraft.client.render.entity.EntityRenderer;
import net.minecraft.entity.Entity;
import software.bernie.geckolib.core.animation.AnimatableManager;
import software.bernie.geckolib.core.animation.AnimationController;
import software.bernie.geckolib.core.animation.AnimationProcessor;
import software.bernie.geckolib.core.animation.AnimationProcessor.QueuedAnimation;
import software.bernie.geckolib.core.animation.RawAnimation;
import software.bernie.geckolib.model.GeoModel;

import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedList;
import java.util.Map;
import java.util.Queue;

/**
 * 客户端鬼动画看门狗：解开 smfs {@link GhostEntity} 动画控制器在 GeckoLib 4.2.4 下的静默死锁。
 *
 * <h2>要解决的问题（M 线实机取证结论）</h2>
 * <p>smfs {@link GhostEntity} 的 {@code movement} / {@code attack} 控制器在正常游玩中也会落入
 * GeckoLib 4.2.4 的死锁态：
 * <pre>
 *   animationState = STOPPED, currentAnimation = null, animationQueue 空,
 *   currentRawAnimation = IDLE_ANIM（非 null）, needsAnimationReload = false
 * </pre>
 * 此时 {@code AnimationController.process()} 因 {@code currentAnimation == null && queue.isEmpty()}
 * 直接置 STOPPED 返回；而 smfs handler 每帧 {@code setAndContinue(同一 IDLE_ANIM)} 又因
 * {@code needsReload == false && raw.equals(currentRaw)} 跳过重建，于是模型永久停在 rest pose
 * （无视鬼、无闻鬼以及其它继承 smfs GhostEntity 的鬼全部冻结）。
 *
 * <h2>策略（客户端兜底，不改 smfs、不加 Mixin）</h2>
 * <ol>
 *   <li>客户端 END_CLIENT_TICK 扫描 {@link GhostEntity}（仅本地世界已加载实体，数量极少）；</li>
 *   <li>仅当控制器确为 {@code STOPPED && currentAnimation == null} 才介入，正常 RUNNING/TRANSITIONING 绝不触碰；</li>
 *   <li>带存活 / 移除 / 自定义动画 / 压制 / 死锁 / movementDisabled 守卫，避免与 smfs 自身逻辑冲突；</li>
 *   <li>按实体真实状态选动画：attack 控制器仅在 {@code handSwinging} 时恢复 attack；
 *       movement 控制器在移动时恢复 walk、否则恢复 idle（攻击挥臂时让位）；</li>
 *   <li>每实体每控制器节流 {@value #THROTTLE_TICKS} tick，避免每 tick 重置导致动画从头播 / 抖动；</li>
 *   <li>恢复手段：反射置 RUNNING + 已轮询 QueuedAnimation + 相位对齐的 tickOffset（对齐已验证的 GeckoLib 4.2.4 内部字段）。</li>
 * </ol>
 *
 * <p>默认启用；如需关闭可加 JVM 属性 {@code -Deon.animwatch.disable=true}（零反射风险回退）。
 * 反射依赖 GeckoLib 4.2.4 内部字段名，升级 GeckoLib 时须复核（失败只 warn 不抛）。
 * 注意：smfs 领域直接攻击 {@code executeAttack} 不发客户端挥臂包，客户端 {@code handSwinging}
 * 不会变 true，攻击动画在该分支不会触发（上游 smfs 限制，非本看门狗可解）。
 */
public final class GhostAnimWatchdog {

	private static final String P = "[ANIMWATCH]";
	private static final long THROTTLE_TICKS = 12L;

	private static boolean initialized;
	private static long clientTicks;
	private static final Map<String, Long> LAST_FIX = new HashMap<>();

	private GhostAnimWatchdog() {
	}

	public static void init() {
		if (initialized) {
			return;
		}
		if (Boolean.getBoolean("eon.animwatch.disable")) {
			return;
		}
		initialized = true;
		ClientTickEvents.END_CLIENT_TICK.register(GhostAnimWatchdog::onTick);
		ExistenceOrNothingness.LOGGER.info(
				"{} 客户端鬼动画看门狗已启用（仅对 STOPPED+cur=null 死锁节流恢复；-Deon.animwatch.disable=true 可关闭）", P);
	}

	/** 断线/切世界时清掉节流表，避免实体 id 复用把旧的修复时间带到下一局。 */
	public static void reset() {
		LAST_FIX.clear();
	}

	private static void onTick(MinecraftClient client) {
		try {
			if (client.world == null) {
				return;
			}
			clientTicks++;
			for (Entity e : client.world.getEntities()) {
				if (!(e instanceof GhostEntity g)) {
					continue;
				}
				if (!g.isAlive() || g.isRemoved()) {
					continue;
				}
				// 守卫：smfs 自身处于这些状态时不介入，避免冲突
				if (invokeBool(g, "isInCustomAnimation")
						|| invokeBool(g, "isSuppressed")
						|| invokeBool(g, "isDeadlocked")
						|| getBoolField(g, "movementDisabled")) {
					continue;
				}
				AnimatableManager mgr = g.getAnimatableInstanceCache().getManagerForId(g.getId());
				if (mgr == null) {
					mgr = g.getAnimatableInstanceCache().getManagerForId(0L);
				}
				if (mgr == null) {
					continue;
				}
				// 阈值对齐 smfs handleMovementAnimations：onGround && velH2 > 0.001 才走 walk
				double speedSq = g.getVelocity().horizontalLengthSquared();
				boolean moving = (g.isOnGround() && speedSq > 0.001D)
						|| (g.walkingStateManager != null && g.walkingStateManager.isForcedWalking());
				for (Object key : new ArrayList<>(mgr.getAnimationControllers().keySet())) {
					AnimationController c = (AnimationController) mgr.getAnimationControllers().get(key);
					String k = String.valueOf(key);
					String state = String.valueOf(c.getAnimationState());
					boolean stuck = "STOPPED".equals(state) && c.getCurrentAnimation() == null;
					if (!stuck) {
						continue;
					}
					String desired = null;
					if ("attack".equals(k)) {
						if (g.handSwinging) {
							desired = "attack";
						}
					} else if (g.handSwinging) {
						// 攻击让位：不强行恢复 movement
					} else if (moving) {
						desired = "walk";
					} else {
						desired = "idle";
					}
					if (desired == null) {
						continue;
					}
					String fk = g.getId() + ":" + k;
					Long last = LAST_FIX.get(fk);
					if (last != null && clientTicks - last < THROTTLE_TICKS) {
						continue;
					}
					LAST_FIX.put(fk, clientTicks);
					boolean ok = recover(client, g, c, desired);
					ExistenceOrNothingness.LOGGER.info(
							"{} eid={} type={} ctrl={} stuck->recover desired={} ok={} stateAfter={} curAfter={}",
							P, g.getId(), g.getClass().getSimpleName(), k, desired, ok,
							c.getAnimationState(), c.getCurrentAnimation());
				}
			}
		} catch (Throwable t) {
			ExistenceOrNothingness.LOGGER.warn("{} tick 异常（已吞，不影响主循环）: {}", P, t.toString());
		}
	}

	@SuppressWarnings({"rawtypes", "unchecked"})
	private static boolean recover(MinecraftClient client, GhostEntity g, AnimationController c, String animName) {
		try {
			EntityRenderer<?> renderer = client.getEntityRenderDispatcher().getRenderer(g);
			if (renderer == null) {
				return false;
			}
			Object model = readFieldDeep(renderer, "model");
			if (!(model instanceof GeoModel gm)) {
				return false;
			}
			RawAnimation raw = getStaticRaw(g, animName);
			if (raw == null) {
				raw = RawAnimation.begin().thenLoop(animName);
			}
			AnimationProcessor proc = gm.getAnimationProcessor();
			Queue<QueuedAnimation> q = proc.buildAnimationQueue(g, raw);
			if (q == null || q.isEmpty()) {
				return false;
			}
			QueuedAnimation qa = q.poll();
			double length = qa.animation().length();
			double desired = length > 0.0D ? (clientTicks % (long) Math.max(1.0D, length)) : 0.0D;
			double seek = readDoubleField(model, "animTime");

			Class stateClass = c.getAnimationState().getClass();
			Object running = Enum.valueOf(stateClass, "RUNNING");
			setField(c, "currentAnimation", qa);
			setField(c, "currentRawAnimation", raw);
			setField(c, "animationQueue", new LinkedList<>());
			setField(c, "animationState", running);
			setField(c, "shouldResetTick", false);
			setField(c, "justStartedTransition", false);
			setField(c, "needsAnimationReload", false);
			setField(c, "tickOffset", seek - desired);
			return true;
		} catch (Throwable t) {
			ExistenceOrNothingness.LOGGER.warn("{} recover 失败 eid={} anim={}: {}",
					P, g.getId(), animName, t.toString());
			return false;
		}
	}

	private static RawAnimation getStaticRaw(GhostEntity ghost, String animName) {
		String fieldName = switch (animName) {
			case "walk" -> "WALK_ANIM";
			case "attack" -> "ATTACK_ANIM";
			default -> "IDLE_ANIM";
		};
		Class<?> c = ghost.getClass();
		while (c != null) {
			try {
				Field f = c.getDeclaredField(fieldName);
				f.setAccessible(true);
				Object v = f.get(null);
				if (v instanceof RawAnimation ra) {
					return ra;
				}
			} catch (NoSuchFieldException ignored) {
				// 向父类找
			} catch (Throwable t) {
				return null;
			}
			c = c.getSuperclass();
		}
		return null;
	}

	private static void setField(Object o, String name, Object value) {
		try {
			Field f = findField(o.getClass(), name);
			if (f == null) {
				return;
			}
			f.setAccessible(true);
			f.set(o, value);
		} catch (Throwable ignored) {
		}
	}

	private static Object readFieldDeep(Object o, String name) {
		try {
			Field f = findField(o.getClass(), name);
			if (f == null) {
				return null;
			}
			f.setAccessible(true);
			return f.get(o);
		} catch (Throwable t) {
			return null;
		}
	}

	private static double readDoubleField(Object o, String name) {
		try {
			Field f = findField(o.getClass(), name);
			if (f == null) {
				return Double.NaN;
			}
			f.setAccessible(true);
			return f.getDouble(o);
		} catch (Throwable t) {
			return Double.NaN;
		}
	}

	private static Field findField(Class<?> c, String name) {
		while (c != null) {
			try {
				return c.getDeclaredField(name);
			} catch (NoSuchFieldException ignored) {
				c = c.getSuperclass();
			}
		}
		return null;
	}

	private static boolean invokeBool(Object o, String name) {
		try {
			Class<?> c = o.getClass();
			Method m = null;
			while (c != null && m == null) {
				try {
					m = c.getDeclaredMethod(name);
				} catch (NoSuchMethodException ignored) {
					c = c.getSuperclass();
				}
			}
			if (m == null) {
				return false;
			}
			m.setAccessible(true);
			return Boolean.TRUE.equals(m.invoke(o));
		} catch (Throwable t) {
			return false;
		}
	}

	private static boolean getBoolField(Object o, String name) {
		try {
			Field f = findField(o.getClass(), name);
			if (f == null) {
				return false;
			}
			f.setAccessible(true);
			return Boolean.TRUE.equals(f.get(o));
		} catch (Throwable t) {
			return false;
		}
	}
}
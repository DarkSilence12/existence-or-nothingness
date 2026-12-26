package he.skill;

import com.xie.smfs.entity.GhostEntity;
import com.xie.smfs.item.BaseGhostEyeItem;
import he.ExistenceOrNothingness;
import he.api.GuiXiangApi;
import he.network.ModNetworking;
import he.skill.memory.MemoryAccess;
import net.fabricmc.fabric.api.entity.event.v1.ServerLivingEntityEvents;
import net.fabricmc.fabric.api.entity.event.v1.ServerPlayerEvents;
import net.fabricmc.fabric.api.event.lifecycle.v1.ServerLifecycleEvents;
import net.fabricmc.fabric.api.event.lifecycle.v1.ServerTickEvents;
import net.fabricmc.fabric.api.networking.v1.ServerPlayConnectionEvents;
import net.minecraft.entity.Entity;
import net.minecraft.entity.LivingEntity;
import net.minecraft.entity.player.PlayerEntity;
import net.minecraft.item.ItemStack;
import net.minecraft.server.network.ServerPlayerEntity;
import net.minecraft.text.Text;
import net.minecraft.util.Formatting;
import net.minecraft.util.math.Vec3d;

import java.util.List;

/**
 * 鬼相的按键与生命周期。
 *
 * <h2>键位</h2>
 * <pre>
 *   J        未化相时：化相 / 推进流程；化相后：用当前相那只鬼的 J
 *   潜行 + J  解除化相（60 秒内只弹「鬼相反应剧烈，无法解除」）
 *   V/G/N    使用当前相那只鬼的 V/G/N
 *   K        白板红域 / 化相后的复制鬼域
 * </pre>
 *
 * <p>主鬼切成别的鬼时，化相不暂停：60% 面板、每秒 +2 复苏、副作用都继续；
 * 但 V/G/N 和 K 归新主鬼，解除要切回鬼相按 J。
 *
 * @author 长河
 * @license MIT
 */
public final class GuiXiangSkillController {

	private GuiXiangSkillController() {
	}

	public static void init() {
		ServerTickEvents.END_SERVER_TICK.register(server -> {
			if (server.getTicks() % 20 != 0) {
				return;
			}
			for (ServerPlayerEntity player : server.getPlayerManager().getPlayerList()) {
				try {
					GuiXiangState.tick(player);
					GuiXiangCombat.tick(player);
					GuiXiangProcess.tick(player);
				} catch (Throwable t) {
					ExistenceOrNothingness.LOGGER.warn("[{}] 鬼相每秒 tick 失败：{}",
							ExistenceOrNothingness.MOD_ID, player.getName().getString(), t);
				}
			}
		});

		ServerPlayConnectionEvents.JOIN.register((handler, sender, server) ->
				server.execute(() -> GuiXiangState.onJoin(handler.player)));
		ServerPlayConnectionEvents.DISCONNECT.register((handler, server) ->
				server.execute(() -> GuiXiangState.onDisconnect(handler.player)));
		ServerLifecycleEvents.SERVER_STOPPED.register(server -> GuiXiangState.resetServerState());

		ServerLivingEntityEvents.ALLOW_DAMAGE.register((entity, source, amount) -> {
			GuiXiangCombat.onDamage(entity, source);
			if (entity instanceof ServerPlayerEntity player) {
				GuiXiangProcess.onTargetHit(player,
						GuiXiangCombat.resolveGhostAttacker(entity, source));
			}
			return true;
		});

		ServerLivingEntityEvents.AFTER_DEATH.register((entity, source) -> {
			if (entity instanceof ServerPlayerEntity player) {
				GuiXiangProcess.onPlayerDeath(player);
				GuiXiangState.onDeath(player);
			}
		});

		ServerPlayerEvents.AFTER_RESPAWN.register((oldPlayer, newPlayer, alive) -> {
				GuiXiangState.copyRoster(oldPlayer, newPlayer);
				GuiXiangState.onRespawn(newPlayer);
			});

		ExistenceOrNothingness.LOGGER.info("[{}] 鬼相控制器已注册（J 化相/用相 / 潜行 J 解除 / K 红域）",
				ExistenceOrNothingness.MOD_ID);
	}

	// ------------------------------------------------------------------
	// 按键
	// ------------------------------------------------------------------

	public static void onClientAction(ServerPlayerEntity player, byte action) {
		if (action == ModNetworking.ACTION_GUIXIANG_ARM) {
			GuiXiangServerWindow.arm(player);
			return;
		}
		if (action == ModNetworking.ACTION_ATTACK) {
			onJ(player);
			return;
		}
		if (action == ModNetworking.ACTION_GUIXIANG_V
				|| action == ModNetworking.ACTION_GUIXIANG_G
				|| action == ModNetworking.ACTION_GUIXIANG_N) {
			routeCopiedSkill(player, action);
		}
	}

	private static void onJ(ServerPlayerEntity player) {
		if (GuiXiangState.isActive(player)) {
			// 潜行 + J = 解除化相；普通 J = 用当前相那只鬼的 J。
			// 存在异类取消化相 CD：潜行 + J 立即解除，不再受 60 秒 locked 限制。
			// 非存在异类保持原逻辑：60 秒内解除失败只弹提示。
			if (player.isSneaking()) {
				if (MemoryAccess.isExistenceAnomaly(player)) {
					GuiXiangState.end(player, false);
					return;
				}
				int remaining = GuiXiangState.remainingTicks(player);
				if (remaining > 0) {
					player.sendMessage(Text.translatable(
									"msg." + ExistenceOrNothingness.MOD_ID + ".guixiang.locked",
									(remaining + 19) / 20)
							.formatted(Formatting.DARK_RED), true);
					return;
				}
				GuiXiangState.end(player, false);
				return;
			}
			String type = GuiXiangState.activeType(player);
			if (type != null && GuiXiangApi.useSkill(player, type, GuiXiangApi.Skill.J)) {
				return;
			}
			useCopiedJ(player);
			return;
		}
		// 存在异类未化相按 J：只打开「鬼相·化相」面板，不直接化相、不走原 tryBegin。
		if (MemoryAccess.isExistenceAnomaly(player)) {
			GuiXiangPanelUi.open(player);
			return;
		}
		tryBeginFlow(player);
	}

	/**
	 * 面板「对准/手持目标化相」入口：仅由 {@link GuiXiangPanelUi#handleTarget} 调用。
	 *
	 * <p>存在异类收集新相仍走原 tryBegin 的手持驾驭物 / 准星 32 格 +
	 * 战斗 / 三步流程门槛；成功后由 {@link GuiXiangState#begin} 自动入册。
	 */
	static void tryBeginFromPanel(ServerPlayerEntity player) {
		tryBeginFlow(player);
	}

	private static void tryBeginFlow(ServerPlayerEntity player) {
		if (GuiXiangState.guiXiangLevel(player) <= 0) {
			player.sendMessage(msg("no_ghost"), true);
			return;
		}
		if (!GuiXiangState.isMainGuiXiang(player)) {
			player.sendMessage(msg("not_main"), true);
			return;
		}

		// 1. 主手有未驾驭的驾驭物：直接化它，不走流程、不消耗物品
		ItemStack hand = player.getMainHandStack();
		if (hand.getItem() instanceof BaseGhostEyeItem eye) {
			String handType = eye.getGhostType();
			if (!ExistenceOrNothingness.GUIXIANG_GHOST.equals(handType)
					&& !ExistenceOrNothingness.GODHEAD_GHOST.equals(handType)) {
				if (!GuiXiangState.hasTamed(player, handType)) {
					GuiXiangState.begin(player, handType);
					return;
				}
				player.sendMessage(msg("already_tamed"), true);
			}
		}

		// 2. 准星里的目标：玩家主鬼 / 野生厉鬼
		Entity target = pickTarget(player);
		if (target == null) {
			player.sendMessage(msg("no_target"), true);
			return;
		}
		String type = GuiXiangState.ghostTypeOf(target);
		if (type == null || type.isEmpty()) {
			player.sendMessage(msg("no_target"), true);
			return;
		}
		if (ExistenceOrNothingness.GUIXIANG_GHOST.equals(type)
				|| ExistenceOrNothingness.GODHEAD_GHOST.equals(type)) {
			player.sendMessage(msg("cannot_self"), true);
			return;
		}
		if (GuiXiangState.itemFor(type) == null) {
			player.sendMessage(msg("no_item"), true);
			return;
		}
		if (GuiXiangState.hasTamed(player, type)) {
			player.sendMessage(msg("already_tamed"), true);
			return;
		}

		// 看一眼就够了：只记这一只，同类型的别的鬼不算
		if (target instanceof GhostEntity) {
			GuiXiangProcess.markSeenIfLooking(player, target);
		}

		if (GuiXiangCombat.isReady(player, target)
				|| (target instanceof GhostEntity && GuiXiangProcess.isReady(player, target))) {
			GuiXiangState.begin(player, type);
			return;
		}

		// 战斗没打够 / 三步没走完
		String hint = GuiXiangCombat.hint(player);
		if (hint.isEmpty() && target instanceof GhostEntity) {
			hint = GuiXiangProcess.hint(player, target);
		}
		if (!hint.isEmpty()) {
			player.sendMessage(Text.literal(hint).formatted(Formatting.GRAY), true);
		}
	}

	// ------------------------------------------------------------------
	// 相的能力
	// ------------------------------------------------------------------

	private static void routeCopiedSkill(ServerPlayerEntity player, byte action) {
		String type = GuiXiangState.activeType(player);
		if (type == null) {
			player.sendMessage(msg("not_active"), true);
			return;
		}
		// 鬼相的 V/G/N 绕过了本体 GhostSkillSystem 的封印入口，这里补回：
		// 被断念 / 沉寂时不能用相的技能；化相成无形鬼时例外（无形鬼不受沉寂）。
		if (!ExistenceOrNothingness.WUXING_GHOST.equals(type) && WunianSeal.isSealed(player)) {
			player.sendMessage(Text.translatable(
					"msg." + ExistenceOrNothingness.MOD_ID + ".wunian.sealed"), true);
			return;
		}
		// 附属自定义技能优先走 API；没注册 / 返回 false 再走本模组五鬼和兜底。
		GuiXiangApi.Skill apiSkill = action == ModNetworking.ACTION_GUIXIANG_V
				? GuiXiangApi.Skill.V
				: action == ModNetworking.ACTION_GUIXIANG_G
				? GuiXiangApi.Skill.G
				: GuiXiangApi.Skill.N;
		if (GuiXiangApi.useSkill(player, type, apiSkill)) {
			return;
		}
		switch (type) {
			case ExistenceOrNothingness.WUSHI_GHOST -> WushiSkillController.onClientAction(
					player, action == ModNetworking.ACTION_GUIXIANG_V
							? ModNetworking.ACTION_TOGGLE_BLIND
							: action == ModNetworking.ACTION_GUIXIANG_G
							? ModNetworking.ACTION_PERCEPTION
							: ModNetworking.ACTION_TENTH);
			case ExistenceOrNothingness.WUWEN_GHOST -> WuwenSkillController.onClientAction(
					player, action == ModNetworking.ACTION_GUIXIANG_V
							? ModNetworking.ACTION_TOGGLE_DEAFEN
							: action == ModNetworking.ACTION_GUIXIANG_G
							? ModNetworking.ACTION_PERCEPTION
							: ModNetworking.ACTION_TENTH);
			case ExistenceOrNothingness.WUNIAN_GHOST -> WunianSkillController.onClientAction(
					player, action == ModNetworking.ACTION_GUIXIANG_V
							? ModNetworking.ACTION_WUNIAN_BREAK
							: action == ModNetworking.ACTION_GUIXIANG_G
							? ModNetworking.ACTION_WUNIAN_SILENCE
							: ModNetworking.ACTION_TENTH);
			case ExistenceOrNothingness.WUXING_GHOST -> WuxingSkillController.onClientAction(
					player, action == ModNetworking.ACTION_GUIXIANG_V
							? ModNetworking.ACTION_WUXING_BANISH
							: action == ModNetworking.ACTION_GUIXIANG_G
							? ModNetworking.ACTION_WUXING_ERASE
							: ModNetworking.ACTION_TENTH);
			case ExistenceOrNothingness.WUWO_GHOST -> WuwoSkillController.onClientAction(
					player, action == ModNetworking.ACTION_GUIXIANG_V
							? ModNetworking.ACTION_WUWO_BORROW
							: action == ModNetworking.ACTION_GUIXIANG_G
							? ModNetworking.ACTION_WUWO_SELFLESS
							: ModNetworking.ACTION_TENTH);
			default -> player.sendMessage(msg("no_skill"), true);
		}
	}

	private static void useCopiedJ(ServerPlayerEntity player) {
		String type = GuiXiangState.activeType(player);
		if (type == null) {
			player.sendMessage(msg("not_active"), true);
			return;
		}
		switch (type) {
			case ExistenceOrNothingness.WUSHI_GHOST -> WushiSkillController.onClientAction(
					player, ModNetworking.ACTION_ATTACK);
			case ExistenceOrNothingness.WUWEN_GHOST -> WuwenSkillController.onClientAction(
					player, ModNetworking.ACTION_ATTACK);
			case ExistenceOrNothingness.WUNIAN_GHOST -> WunianSkillController.onClientAction(
					player, ModNetworking.ACTION_ATTACK);
			case ExistenceOrNothingness.WUXING_GHOST -> WuxingSkillController.vanish(player, 0, 0);
			case ExistenceOrNothingness.WUWO_GHOST -> WuwoSkillController.onClientAction(
					player, ModNetworking.ACTION_WUWO_ERASE);
			default -> player.sendMessage(msg("no_skill"), true);
		}
	}

	// ------------------------------------------------------------------
	// 目标
	// ------------------------------------------------------------------

	private static Entity pickTarget(ServerPlayerEntity player) {
		Vec3d eye = player.getEyePos();
		Vec3d look = player.getRotationVec(1.0f);
		double range = 32.0;
		List<Entity> candidates = player.getWorld().getOtherEntities(player,
				player.getBoundingBox().expand(range));
		Entity best = null;
		double bestDistance = Double.MAX_VALUE;
		for (Entity entity : candidates) {
			if (entity == player || !(entity instanceof LivingEntity living) || !living.isAlive()) {
				continue;
			}
			// 记忆回放体不是化相目标（类型白名单本就不收 EchoEntity，这里显式兜底）
			if (he.entity.EchoEntity.isMemoryReplay(entity)) {
				continue;
			}
			if (!(entity instanceof GhostEntity) && !(entity instanceof ServerPlayerEntity)) {
				continue;
			}
			if (entity instanceof ServerPlayerEntity targetPlayer && targetPlayer.isSpectator()) {
				continue;
			}
			Vec3d dir = entity.getPos().add(0, entity.getHeight() * 0.5, 0).subtract(eye);
			double distance = dir.length();
			if (distance < 0.1 || distance > range) {
				continue;
			}
			if (look.dotProduct(dir.normalize()) < 0.92) {
				continue;
			}
			// 玩家要真的能看见；厉鬼本身可能隐身，只看向量
			if (entity instanceof ServerPlayerEntity && !player.canSee(entity)) {
				continue;
			}
			if (distance < bestDistance) {
				bestDistance = distance;
				best = entity;
			}
		}
		return best;
	}

	private static Text msg(String key) {
		return Text.translatable("msg." + ExistenceOrNothingness.MOD_ID + ".guixiang." + key);
	}
}

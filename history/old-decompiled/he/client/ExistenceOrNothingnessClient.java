package he.client;

import he.ExistenceOrNothingness;
import he.network.ModNetworking;
import he.registry.ModEntities;
import com.xie.smfs.api.GhostRendererAPI;
import com.xie.smfs.entity.GhostEntity;
import net.fabricmc.api.ClientModInitializer;
import net.fabricmc.api.EnvType;
import net.fabricmc.api.Environment;
import net.fabricmc.fabric.api.client.event.lifecycle.v1.ClientTickEvents;
import net.fabricmc.fabric.api.client.networking.v1.ClientPlayConnectionEvents;
import net.fabricmc.fabric.api.client.networking.v1.ClientPlayNetworking;
import net.fabricmc.fabric.api.client.rendering.v1.EntityRendererRegistry;
import net.minecraft.class_2960;
import net.minecraft.class_4587;
import net.minecraft.class_4597;
import net.minecraft.class_5617;
import net.minecraft.class_897;
import software.bernie.geckolib.model.GeoModel;
import software.bernie.geckolib.renderer.GeoEntityRenderer;

/**
 * Existence or Nothingness —— 客户端入口。
 *
 * @author 长河
 * @license MIT
 */
@Environment(EnvType.CLIENT)
public class ExistenceOrNothingnessClient implements ClientModInitializer {

	/** 无念鬼：模型 / 动画借用本体通用鬼，贴图是本模组自己的。 */
	private static final class_2960 WUNIAN_MODEL = new class_2960("smfs", "geo/ghost.geo.json");
	private static final class_2960 WUNIAN_TEXTURE =
			new class_2960(ExistenceOrNothingness.MOD_ID, "textures/entity/wunian_ghost.png");
	private static final class_2960 WUNIAN_ANIMATION =
			new class_2960("smfs", "animations/ghost_entity.animation.json");

	/** 无形鬼：模型 / 动画同样借用本体通用鬼，贴图是本模组自己的。 */
	private static final class_2960 WUXING_TEXTURE =
			new class_2960(ExistenceOrNothingness.MOD_ID, "textures/entity/wuxing_ghost.png");

	/** 无我鬼：模型 / 动画同样借用本体通用鬼，贴图是本模组自己的。 */
	private static final class_2960 WUWO_TEXTURE =
			new class_2960(ExistenceOrNothingness.MOD_ID, "textures/entity/wuwo_ghost.png");

	@Override
	public void onInitializeClient() {
		ExistenceOrNothingness.LOGGER.info("[{}] 客户端初始化", ExistenceOrNothingness.MOD_ID);

		registerRenderers();
		WushiSkillKeys.register();
		SoulBellClient.register();
		WushiPerceptionFog.register();
		registerNetworkReceivers();
		// 虚无神：状态缓存 / 三把钥匙 / HUD
		he.client.GodClientState.init();
		he.client.GodKeys.register();
		he.client.GodHud.register();
		// 神域：客户端只负责「画」——几何从服务端来，渲染全是我们自己的
		he.client.domain.DomainClientState.init();
		he.client.domain.DomainRender.register();
		// 抬头鬼这类「有域标记、没域等级」的鬼，本体照样会画一颗黑球，这里在客户端藏掉
		GhostDomainVisualFilter.register();

		// 虚影追踪 HUD：拿着写有失踪者名字的照片时，在屏幕上指出死档点
		net.fabricmc.fabric.api.client.rendering.v1.HudRenderCallback.EVENT.register(
				(context, tickDelta) -> EchoTrackerClient.render(context));

		// 本体可能晚于本模组初始化，这里在客户端就绪后再催一次 API 接入
		net.fabricmc.fabric.api.client.event.lifecycle.v1.ClientLifecycleEvents.CLIENT_STARTED.register(
				client -> {
					he.api.SmfsApiBridge.tryInitNow();
					// Iris 的默认 K 键和本体「打开/关闭鬼域」冲突，客户端就绪后处理一次
					ShaderCompat.installKeybindGuard(client);
				});

		ClientTickEvents.END_CLIENT_TICK.register(client -> {
			ShaderCompat.tick();
			ShaderCompat.notifyIfNeeded(client);
			WushiClientState.clientTick();
			WushiGrayscale.tick(client);
			WuwenHearingClient.clientTick(client);
			AnomalyHearingClient.tick(client);
			EchoTrackerClient.tick(client);
			he.client.domain.DomainKeys.tick(client);
			// 神格穿墙：noClip 必须和服务端一起改（见 GodFlightClient）
			GodFlightClient.tick(client);
			// 卡死取证：客户端主循环的心跳 + 现场坐标（界面开着时服务端暂停不算卡死）
			he.diag.HangWatchdog.clientTick(client.field_1755 != null,
					client.field_1724 == null || client.field_1687 == null ? "菜单"
							: client.field_1687.method_27983().method_29177() + " "
							+ client.field_1724.method_24515().method_23854());
		});
		ClientPlayConnectionEvents.JOIN.register((handler, sender, client) -> client.execute(() -> {
			// 进服第一件事先把上一局的状态清干净。断线事件不一定跑得到
			// （直接换存档、连接被掐断都会漏），残留的「吞键」会带进下一局：
			// 无我鬼的 50% 操控压制、无念鬼的失灵、无形鬼的消失度都是客户端常驻的。
			resetClientState();
			WuwenHearingClient.onJoin(client);
		}));
		ClientPlayConnectionEvents.DISCONNECT.register((handler, client) ->
				// 断线事件在 Netty 线程，渲染资源必须在客户端线程释放
				client.execute(ExistenceOrNothingnessClient::resetClientState));
	}

	/**
	 * 清掉一切<b>跟着客户端常驻</b>的运行时状态。
	 *
	 * <p>每一条都单独兜异常：断线那一刻正好有 shader / 音效在释放，
	 * 只要其中一条抛了，后面整串复位就会被跳过 —— 早年就是一条异常把
	 * 整条链跳完，结果无我鬼的操控压制被带进了下一个存档。
	 */
	private static void resetClientState() {
		resetQuietly(WushiClientState::reset);
		resetQuietly(WushiGrayscale::reset);
		resetQuietly(WuwenHearingClient::reset);
		resetQuietly(WunianControlLossClient::reset);
		resetQuietly(WuxingClientState::reset);
		resetQuietly(AnomalyClientState::reset);
		resetQuietly(WuwoClientState::reset);
		resetQuietly(EchoTrackerClient::clear);
		resetQuietly(he.client.domain.DomainClientState::reset);
		// 神的状态是「这一份存档 + 这一个接收者」的，断线必须清掉，
		// 否则换存档 / 换服务器时下一位玩家会带着上一位的神身份
		resetQuietly(he.client.GodClientState::reset);
	}

	private static void resetQuietly(Runnable reset) {
		try {
			reset.run();
		} catch (Throwable t) {
			ExistenceOrNothingness.LOGGER.warn("[{}] 客户端状态复位失败",
					ExistenceOrNothingness.MOD_ID, t);
		}
	}

	// ------------------------------------------------------------------
	// 渲染器
	// ------------------------------------------------------------------

	private void registerRenderers() {
		// 优先复用本体的 GeckoLib 渲染器。但它只在 SmfsClient 的静态块里注册，
		// 时序上晚于本入口，所以必须准备兜底。
		boolean registered = false;
		GhostRendererAPI api = ExistenceOrNothingness.renderer();
		if (api != null) {
			try {
				registered = api.registerWithRendererType(ModEntities.WUSHI_GHOST,
						GhostRendererAPI.RendererType.UNIVERSAL);
			} catch (Throwable t) {
				ExistenceOrNothingness.LOGGER.warn("[{}] GhostRendererAPI 调用失败",
						ExistenceOrNothingness.MOD_ID, t);
			}
		}
		if (!registered) {
			// 兜底：自己用 GeckoLib 模型；模型文件缺失时只会显示不完整，不会崩
			EntityRendererRegistry.register(ModEntities.WUSHI_GHOST, WushiGhostRenderer::new);
			ExistenceOrNothingness.LOGGER.info("[{}] 已使用内置 GeckoLib 渲染器注册无视鬼",
					ExistenceOrNothingness.MOD_ID);
		}

		registerWuwenRenderer();
		registerWunianRenderer();
		registerWuxingRenderer();
		registerWuwoRenderer();
		// 意识残响：玩家模型 + 原主皮肤
		EntityRendererRegistry.register(ModEntities.ECHO, EchoRenderer::new);
		// 无我残影：同一套玩家模型，只是会追人
		EntityRendererRegistry.register(ModEntities.WUWO_ECHO, EchoRenderer::new);
		EntityRendererRegistry.register(ModEntities.LEGEND, EchoRenderer::new);
		// 神域锚：纯逻辑实体，什么都看不到
		EntityRendererRegistry.register(ModEntities.DOMAIN_ANCHOR, DomainAnchorRenderer::new);
	}

	private void registerWuwenRenderer() {
		boolean registered = false;
		GhostRendererAPI api = ExistenceOrNothingness.renderer();
		if (api != null) {
			try {
				registered = api.registerWithRendererType(ModEntities.WUWEN_GHOST,
						GhostRendererAPI.RendererType.UNIVERSAL);
			} catch (Throwable t) {
				ExistenceOrNothingness.LOGGER.warn("[{}] GhostRendererAPI 注册无闻鬼失败",
						ExistenceOrNothingness.MOD_ID, t);
			}
		}
		if (!registered) {
			// 兜底直接借用本体通用鬼模型 / 贴图，避免模型文件缺失时整只鬼不显示
			EntityRendererRegistry.register(ModEntities.WUWEN_GHOST, WuwenGhostRenderer::new);
			ExistenceOrNothingness.LOGGER.info("[{}] 已使用通用鬼模型注册无闻鬼",
					ExistenceOrNothingness.MOD_ID);
		}
	}

	private void registerWunianRenderer() {
		boolean registered = false;
		GhostRendererAPI api = ExistenceOrNothingness.renderer();
		if (api != null) {
			try {
				// 模型 / 动画借用本体通用鬼，贴图用本模组自己的 —— 保证两种注册路径外观一致
				registered = api.registerWithCustomResources(ModEntities.WUNIAN_GHOST,
						new GhostRendererAPI.ResourceProvider() {
							@Override
							public class_2960 getModelResource(GhostEntity entity) {
								return WUNIAN_MODEL;
							}

							@Override
							public class_2960 getTextureResource(GhostEntity entity) {
								return WUNIAN_TEXTURE;
							}

							@Override
							public class_2960 getAnimationResource(GhostEntity entity) {
								return WUNIAN_ANIMATION;
							}
						});
			} catch (Throwable t) {
				ExistenceOrNothingness.LOGGER.warn("[{}] GhostRendererAPI 注册无念鬼失败",
						ExistenceOrNothingness.MOD_ID, t);
			}
		}
		if (!registered) {
			// 兜底：本体通用鬼模型 + 本模组的无念鬼贴图（缺贴图只会变紫黑，不会崩）
			EntityRendererRegistry.register(ModEntities.WUNIAN_GHOST, WunianGhostRenderer::new);
			ExistenceOrNothingness.LOGGER.info("[{}] 已使用通用鬼模型注册无念鬼",
					ExistenceOrNothingness.MOD_ID);
		}
	}

	/**
	 * 无形鬼的渲染器：模型 / 动画借用本体通用鬼，贴图用本模组自己的
	 * （淡灰、几乎透明的轮廓）。
	 */
	private void registerWuxingRenderer() {
		boolean registered = false;
		GhostRendererAPI api = ExistenceOrNothingness.renderer();
		if (api != null) {
			try {
				registered = api.registerWithCustomResources(ModEntities.WUXING_GHOST,
						new GhostRendererAPI.ResourceProvider() {
							@Override
							public class_2960 getModelResource(GhostEntity entity) {
								return WUNIAN_MODEL;
							}

							@Override
							public class_2960 getTextureResource(GhostEntity entity) {
								return WUXING_TEXTURE;
							}

							@Override
							public class_2960 getAnimationResource(GhostEntity entity) {
								return WUNIAN_ANIMATION;
							}
						});
			} catch (Throwable t) {
				ExistenceOrNothingness.LOGGER.warn("[{}] GhostRendererAPI 注册无形鬼失败",
						ExistenceOrNothingness.MOD_ID, t);
			}
		}
		if (!registered) {
			// 兜底：本体通用鬼模型 + 本模组的无形鬼贴图（缺贴图只会变紫黑，不会崩）
			EntityRendererRegistry.register(ModEntities.WUXING_GHOST, WuxingGhostRenderer::new);
			ExistenceOrNothingness.LOGGER.info("[{}] 已使用通用鬼模型注册无形鬼",
					ExistenceOrNothingness.MOD_ID);
		}
	}

	/** 无我鬼的渲染器：本体通用鬼模型 + 本模组的无我鬼贴图。 */
	private void registerWuwoRenderer() {
		boolean registered = false;
		GhostRendererAPI api = ExistenceOrNothingness.renderer();
		if (api != null) {
			try {
				registered = api.registerWithCustomResources(ModEntities.WUWO_GHOST,
						new GhostRendererAPI.ResourceProvider() {
							@Override
							public class_2960 getModelResource(GhostEntity entity) {
								return WUNIAN_MODEL;
							}

							@Override
							public class_2960 getTextureResource(GhostEntity entity) {
								return WUWO_TEXTURE;
							}

							@Override
							public class_2960 getAnimationResource(GhostEntity entity) {
								return WUNIAN_ANIMATION;
							}
						});
			} catch (Throwable t) {
				ExistenceOrNothingness.LOGGER.warn("[{}] GhostRendererAPI 注册无我鬼失败",
						ExistenceOrNothingness.MOD_ID, t);
			}
		}
		if (!registered) {
			// 兜底：本体通用鬼模型 + 本模组的无我鬼贴图
			EntityRendererRegistry.register(ModEntities.WUWO_GHOST, WuwoGhostRenderer::new);
			ExistenceOrNothingness.LOGGER.info("[{}] 已使用通用鬼模型注册无我鬼",
					ExistenceOrNothingness.MOD_ID);
		}
	}

	/** 无视鬼的 GeckoLib 渲染器（模型/贴图放 assets/existence_or_nothingness 下）。 */
	private static class WushiGhostRenderer extends GeoEntityRenderer<GhostEntity> {

		WushiGhostRenderer(class_5617.class_5618 context) {
			super(context, new GeoModel<>() {
				@Override
				public class_2960 getModelResource(GhostEntity entity) {
					return new class_2960(ExistenceOrNothingness.MOD_ID, "geo/wushi_ghost.geo.json");
				}

				@Override
				public class_2960 getTextureResource(GhostEntity entity) {
					return new class_2960(ExistenceOrNothingness.MOD_ID, "textures/entity/wushi_ghost.png");
				}

				@Override
				public class_2960 getAnimationResource(GhostEntity entity) {
					return new class_2960(ExistenceOrNothingness.MOD_ID, "animations/wushi_ghost.animation.json");
				}
			});
		}
	}

	/**
	 * 无闻鬼的兜底渲染器：直接引用本体通用鬼模型。
	 *
	 * <p>本体 {@code GhostRendererAPI} 在客户端初始化阶段经常还没注册，
	 * 这个兜底保证无闻鬼至少能以通用厉鬼外观出现，不会因为缺少
	 * 自定义 geo / texture 而整只不渲染。
	 */
	private static class WuwenGhostRenderer extends GeoEntityRenderer<GhostEntity> {

		WuwenGhostRenderer(class_5617.class_5618 context) {
			super(context, new GeoModel<>() {
				@Override
				public class_2960 getModelResource(GhostEntity entity) {
					return new class_2960("smfs", "geo/ghost.geo.json");
				}

				@Override
				public class_2960 getTextureResource(GhostEntity entity) {
					return new class_2960("smfs", "textures/entity/ghost.png");
				}

				@Override
				public class_2960 getAnimationResource(GhostEntity entity) {
					return new class_2960("smfs", "animations/ghost_entity.animation.json");
				}
			});
		}
	}

	/**
	 * 无念鬼的兜底渲染器：本体通用鬼模型 + 本模组的贴图。
	 *
	 * <p>和无闻鬼一样，本体 {@code GhostRendererAPI} 在客户端初始化阶段
	 * 经常还没注册，这个兜底保证无念鬼至少能以厉鬼外观出现。
	 * 贴图放在本模组里，方便单独调色（模型直接借用本体的）。
	 */
	private static class WunianGhostRenderer extends GeoEntityRenderer<GhostEntity> {

		WunianGhostRenderer(class_5617.class_5618 context) {
			super(context, new GeoModel<>() {
				@Override
				public class_2960 getModelResource(GhostEntity entity) {
					return WUNIAN_MODEL;
				}

				@Override
				public class_2960 getTextureResource(GhostEntity entity) {
					return WUNIAN_TEXTURE;
				}

				@Override
				public class_2960 getAnimationResource(GhostEntity entity) {
					return WUNIAN_ANIMATION;
				}
			});
		}
	}

	/**
	 * 无形鬼的兜底渲染器：本体通用鬼模型 + 本模组的贴图。
	 *
	 * <p>和无念鬼一样，本体 {@code GhostRendererAPI} 在客户端初始化阶段
	 * 经常还没注册，这个兜底保证无形鬼至少能以厉鬼外观出现。
	 */
	private static class WuxingGhostRenderer extends GeoEntityRenderer<GhostEntity> {

		WuxingGhostRenderer(class_5617.class_5618 context) {
			super(context, new GeoModel<>() {
				@Override
				public class_2960 getModelResource(GhostEntity entity) {
					return WUNIAN_MODEL;
				}

				@Override
				public class_2960 getTextureResource(GhostEntity entity) {
					return WUXING_TEXTURE;
				}

				@Override
				public class_2960 getAnimationResource(GhostEntity entity) {
					return WUNIAN_ANIMATION;
				}
			});
		}
	}

	/**
	 * 无我鬼的兜底渲染器：本体通用鬼模型 + 本模组的贴图。
	 */
	private static class WuwoGhostRenderer extends GeoEntityRenderer<GhostEntity> {

		WuwoGhostRenderer(class_5617.class_5618 context) {
			super(context, new GeoModel<>() {
				@Override
				public class_2960 getModelResource(GhostEntity entity) {
					return WUNIAN_MODEL;
				}

				@Override
				public class_2960 getTextureResource(GhostEntity entity) {
					return WUWO_TEXTURE;
				}

				@Override
				public class_2960 getAnimationResource(GhostEntity entity) {
					return WUNIAN_ANIMATION;
				}
			});
		}
	}

	/**
	 * 实在没有模型时的最低保底渲染器（只显示名字牌，不画模型）。
	 * 需要的话把上面换成这个即可。
	 */
	@SuppressWarnings("unused")
	private static class MinimalRenderer extends class_897<GhostEntity> {

		private static final class_2960 EMPTY = new class_2960("minecraft", "textures/misc/white.png");

		MinimalRenderer(class_5617.class_5618 context) {
			super(context);
			this.field_4673 = 0.5f;
		}

		@Override
		public class_2960 getTexture(GhostEntity entity) {
			return EMPTY;
		}

		@Override
		public void render(GhostEntity entity, float yaw, float tickDelta, class_4587 matrices,
						   class_4597 vertexConsumers, int light) {
			super.method_3936(entity, yaw, tickDelta, matrices, vertexConsumers, light);
		}

		@Override
		protected boolean hasLabel(GhostEntity entity) {
			return true;
		}
	}

	// ------------------------------------------------------------------
	// 网络接收
	// ------------------------------------------------------------------

	private void registerNetworkReceivers() {
		ClientPlayNetworking.registerGlobalReceiver(ModNetworking.S2C_VISION,
				(client, handler, buf, sender) -> {
					int duration = buf.method_10816();
					int n = buf.method_10816();
					int[] ids = new int[n];
					for (int i = 0; i < n; i++) {
						ids[i] = buf.method_10816();
					}
					client.execute(() -> {
						if (duration < 0) {
							WushiClientState.stopPerception();
						} else {
							WushiClientState.applyVision(ids, duration);
						}
					});
				});

		ClientPlayNetworking.registerGlobalReceiver(ModNetworking.S2C_HEARING,
				(client, handler, buf, sender) -> {
					int duration = buf.method_10816();
					client.execute(() -> {
						if (duration < 0) {
							WuwenHearingClient.stopPerception();
						} else {
							WuwenHearingClient.applyPerception(duration);
						}
					});
				});

		ClientPlayNetworking.registerGlobalReceiver(ModNetworking.S2C_CONTROL,
				(client, handler, buf, sender) -> {
					int percent = buf.method_10816();
					client.execute(() -> WunianControlLossClient.setPercent(percent));
				});

		ClientPlayNetworking.registerGlobalReceiver(ModNetworking.S2C_WUXING_FORM,
				(client, handler, buf, sender) -> {
					java.util.UUID id = buf.method_10790();
					int percent = buf.readUnsignedByte();
					client.execute(() -> WuxingClientState.applyForm(id, percent));
				});

		ClientPlayNetworking.registerGlobalReceiver(ModNetworking.S2C_ANOMALY,
				(client, handler, buf, sender) -> {
					boolean anomaly = buf.readBoolean();
					client.execute(() -> AnomalyClientState.set(anomaly));
				});

		ClientPlayNetworking.registerGlobalReceiver(ModNetworking.S2C_WUWO_CTRL,
				(client, handler, buf, sender) -> {
					int percent = buf.method_10816();
					boolean allowUse = buf.readBoolean();
					client.execute(() -> WuwoClientState.setControl(percent, allowUse));
				});

		ClientPlayNetworking.registerGlobalReceiver(ModNetworking.S2C_WUWO_BURST,
				(client, handler, buf, sender) -> {
					boolean bursting = buf.readBoolean();
					client.execute(() -> WuwoClientState.setBursting(bursting));
				});

		ClientPlayNetworking.registerGlobalReceiver(ModNetworking.S2C_WUWO_UNSTABLE,
				(client, handler, buf, sender) -> {
					int ticks = buf.method_10816();
					client.execute(() -> WuwoClientState.setUnstable(ticks));
				});

		ClientPlayNetworking.registerGlobalReceiver(ModNetworking.S2C_ECHO_TRACK,
				(client, handler, buf, sender) -> {
					boolean on = buf.readBoolean();
					if (!on) {
						client.execute(EchoTrackerClient::clear);
						return;
					}
					String dimension = buf.method_19772();
					net.minecraft.class_2338 spot = buf.method_10811();
					int echoId = buf.method_10816();
					String name = buf.method_19772();
					client.execute(() -> EchoTrackerClient.apply(dimension, spot, echoId, name));
				});
	}
}

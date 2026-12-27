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
import net.minecraft.client.render.entity.EntityRendererFactory;
import net.minecraft.client.render.entity.ItemEntityRenderer;
import net.minecraft.util.Identifier;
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

	/**
	 * 无念鬼 · 借相 · 沉眸（遮天版）：本模组自带的独立模型（1.20.63 由 Wunian-Eclipse.bbmodel 转换而来）。
	 * 源 bbmodel 是 Blockbench 5 工程（骨骼元数据在顶层 groups 数组，outliner 只有 uuid/isOpen/children），
	 * 正面朝 +Z（白瓷面具脸 borrowed / 泪痕 tear 在 +Z，披发 tail / 衣摆 coat 在 -Z），转换时做 Ry180 归一化再标准烘焙。
	 * 落地基准：鞋底 sole y=0.235 px（--ground-y 0.235）；--scale 1.0（含伞总高约 4.44 格，本体约 3.56 格）。
	 * geo 1024×1024 UV 空间，贴图 1024×1024 RGB 无 alpha（cutout）。
	 * 动画键：idle(7.2s loop) / walk(←move 2.4s loop，smfs 控制器走路) / attack(3.2s once，断念)，
	 * 另有别名 move(loop 2.4s) / eclipse(4.4s once，遮天·红伞攻击)。
	 */
	private static final Identifier WUNIAN_MODEL =
			new Identifier(ExistenceOrNothingness.MOD_ID, "geo/wunian_ghost.geo.json");
	private static final Identifier WUNIAN_TEXTURE =
			new Identifier(ExistenceOrNothingness.MOD_ID, "textures/entity/wunian_ghost.png");
	private static final Identifier WUNIAN_ANIMATION =
			new Identifier(ExistenceOrNothingness.MOD_ID, "animations/wunian_ghost.animation.json");

	/**
	 * 无形鬼 · 墨影 V3：本模组自带的独立模型（1.20.60 由 WuxingGui-Ink-V3.bbmodel 转换而来）。
	 * 源 bbmodel 正面朝 +Z（眼睛/脸在 +Z，墨丝拖在 -Z），转换时做 Ry180 归一化再标准烘焙。
	 * geo 1024×1024 UV 空间，贴图 1024×1024 RGB 全不透明（原样解出，cutout 即可）。
	 * 动画键 idle / walk(←glide) / attack(←slash)，另带 glide / slash / grasp / recoil 别名。
	 */
	private static final Identifier WUXING_MODEL =
			new Identifier(ExistenceOrNothingness.MOD_ID, "geo/wuxing_ghost.geo.json");
	private static final Identifier WUXING_TEXTURE =
			new Identifier(ExistenceOrNothingness.MOD_ID, "textures/entity/wuxing_ghost.png");
	private static final Identifier WUXING_ANIMATION =
			new Identifier(ExistenceOrNothingness.MOD_ID, "animations/wuxing_ghost.animation.json");

	/**
	 * 无我鬼：本模组自带的独立模型（1.20.59 由「无我鬼」WuWoGui_refined_animated.bbmodel 转换而来）。
	 * 源 bbmodel 本身正面朝 -Z（兜帽眼睛在 -Z 一侧、背缝在 +Z），与 GeckoLib 烘焙空间一致，未做 Ry180。
	 * geo 256×256 UV 空间，贴图 512×512（原图像素 2× 密度，原样解出）。
	 */
	private static final Identifier WUWO_MODEL =
			new Identifier(ExistenceOrNothingness.MOD_ID, "geo/wuwo_ghost.geo.json");
	private static final Identifier WUWO_TEXTURE =
			new Identifier(ExistenceOrNothingness.MOD_ID, "textures/entity/wuwo_ghost.png");
	private static final Identifier WUWO_ANIMATION =
			new Identifier(ExistenceOrNothingness.MOD_ID, "animations/wuwo_ghost.animation.json");

	/** 无视鬼：本模组自带的独立模型（由「无视鬼-Java重构版.bbmodel」转换而来）。 */
	private static final Identifier WUSHI_MODEL =
			new Identifier(ExistenceOrNothingness.MOD_ID, "geo/wushi_ghost.geo.json");
	private static final Identifier WUSHI_TEXTURE =
			new Identifier(ExistenceOrNothingness.MOD_ID, "textures/entity/wushi_ghost.png");
	private static final Identifier WUSHI_ANIMATION =
			new Identifier(ExistenceOrNothingness.MOD_ID, "animations/wushi_ghost.animation.json");

	/**
	 * 无闻鬼：本模组自带的独立模型（由「无闻鬼原模动画」Wuwen_Original.bbmodel 转换而来）。
	 * 原模在动画工程里正面朝 +Z，转换时已归一化到 GeckoLib 约定（烘焙空间正面朝 -Z）。
	 */
	private static final Identifier WUWEN_MODEL =
			new Identifier(ExistenceOrNothingness.MOD_ID, "geo/wuwen_ghost.geo.json");
	private static final Identifier WUWEN_TEXTURE =
			new Identifier(ExistenceOrNothingness.MOD_ID, "textures/entity/wuwen_ghost.png");
	private static final Identifier WUWEN_ANIMATION =
			new Identifier(ExistenceOrNothingness.MOD_ID, "animations/wuwen_ghost.animation.json");

	@Override
	public void onInitializeClient() {
		ExistenceOrNothingness.LOGGER.info("[{}] 客户端初始化", ExistenceOrNothingness.MOD_ID);

		registerRenderers();
		WushiSkillKeys.register();
		WushiPerceptionFog.register();
		registerNetworkReceivers();
		// 虚无神：状态缓存 / O 面板 / HUD（代打、轮盘、四相的独立键已删）
		he.client.GodClientState.init();
		he.client.GodKeys.register();
		he.client.GodHud.register();
		// 鬼相不再单独做 HUD：化相状态直接显示在本体驾驭面板的主鬼槽上
		// （目标鬼驾驭物 + 「（鬼相）」后缀，点开就是复制到的技能）。
		// 客户端配置（config/existence_or_nothingness_client.json → domain_render_mode=eon|guiyu）
		he.client.EonClientConfig.load();
		// 神域：客户端只负责「画」——几何从服务端来，渲染全是我们自己的
		he.client.domain.DomainClientState.init();
		// 1.20.61：神域专属 GLSL core shader 先登记，再挂渲染入口（画面主导权完全在本模组）
		he.client.domain.GodDomainShaders.register();
		he.client.domain.DomainRender.register();
		// 神域域形状「八芒神冕」→ guiyu 形状缓存：1.20.61 起默认停用（仅 -Deon.domain.guiyuShape=true 启用）
		he.client.domain.DomainShapeBridge.register();
		// 抬头鬼这类「有域标记、没域等级」的鬼，本体照样会画一颗黑球，这里在客户端藏掉
		GhostDomainVisualFilter.register();
		// 记忆投影：客户端侧（观看面板 / 同意征询 / 抓帧 / 天幕板）
		he.watch.WatchModule.initClient();
		// 别人的记忆：聊天可点按钮的客户端本地命令（/memaccess → C2S 负载，不依赖 /changhe）
		he.skill.memory.client.GuimuMemoryAccessClient.register();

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
			he.diag.SenseProbe.clientGroupCheck();
			AnomalyHearingClient.tick(client);
			EchoTrackerClient.tick(client);
			// v19：只在 -Deon.perf=true 且身处记忆维度时每 100 tick 采样一次 FPS。
			if (Boolean.getBoolean("eon.perf") && client.player != null && client.world != null
					&& client.world.getRegistryKey().getValue().getPath().startsWith("memory")
					&& client.player.age % 100 == 0) {
				ExistenceOrNothingness.LOGGER.info("[EON-PERF] client fps={} x={} y={} z={}",
						client.getCurrentFps(), String.format("%.1f", client.player.getX()),
						String.format("%.1f", client.player.getY()),
						String.format("%.1f", client.player.getZ()));
			}
			he.client.domain.DomainKeys.tick(client);
			// 神格穿墙：noClip 必须和服务端一起改（见 GodFlightClient）
			GodFlightClient.tick(client);
			// 卡死取证：客户端主循环的心跳 + 现场坐标（界面开着时服务端暂停不算卡死）
			he.diag.HangWatchdog.clientTick(client.currentScreen != null,
					client.player == null || client.world == null ? "菜单"
							: client.world.getRegistryKey().getValue() + " "
							+ client.player.getBlockPos().toShortString());
		});
		// 鬼动画看门狗：解开 smfs GhostEntity 动画控制器在 GeckoLib 4.2.4 下的 STOPPED+cur=null 死锁
		// （M 线实机取证：无视鬼/无闻鬼自然路径下 idle/walk/attack 全部冻结）。默认启用；-Deon.animwatch.disable=true 可关闭。
		GhostAnimWatchdog.init();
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
		// 神域域形状注入（guiyu DomainShapeStore 内存覆盖）也是静态状态：换存档 / 断线必须还原，
		// 不然下一份存档里 guiyu 的域主形状缓存还挂着上一档的「八芒神冕」。
		resetQuietly(he.client.domain.DomainShapeBridge::reset);
		// DomainRender 的 guiyu 委托缓存 / 声音边沿 / 首帧日志是静态字段，换存档必须复位，
		// 否则旧档的委托决策会沿单调墙钟缓存窗口之外残留（P2-2/P3-2）。
		resetQuietly(he.client.domain.DomainRender::reset);
		// 神的状态是「这一份存档 + 这一个接收者」的，断线必须清掉，
		// 否则换存档 / 换服务器时下一位玩家会带着上一位的神身份
		resetQuietly(he.client.GodClientState::reset);
		resetQuietly(he.client.GuiXiangClientState::reset);
		resetQuietly(GhostAnimWatchdog::reset);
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
				// 无视鬼有独立的高模 + 贴图 + 待机/行走/攻击动画，不再借用本体通用鬼
				registered = api.registerWithCustomResources(ModEntities.WUSHI_GHOST,
						new GhostRendererAPI.ResourceProvider() {
							@Override
							public Identifier getModelResource(GhostEntity entity) {
								return WUSHI_MODEL;
							}

							@Override
							public Identifier getTextureResource(GhostEntity entity) {
								return WUSHI_TEXTURE;
							}

							@Override
							public Identifier getAnimationResource(GhostEntity entity) {
								return WUSHI_ANIMATION;
							}

							@Override
							public boolean isTranslucent(GhostEntity entity) {
								// 贴图是 0/255 二值 alpha，用 cutout 渲染，避免 679 个立方体
								// 走半透明通道时互相遮挡 / 透明像素写深度的瑕疵
								return false;
							}
						});
			} catch (Throwable t) {
				ExistenceOrNothingness.LOGGER.warn("[{}] GhostRendererAPI 调用失败",
						ExistenceOrNothingness.MOD_ID, t);
			}
		}
		if (!registered) {
			// 兜底：同样使用无视鬼自己的模型 / 贴图 / 动画
			EntityRendererRegistry.register(ModEntities.WUSHI_GHOST, WushiGhostRenderer::new);
			ExistenceOrNothingness.LOGGER.info("[{}] 已使用无视鬼独立模型注册",
					ExistenceOrNothingness.MOD_ID);
		}

		registerWuwenRenderer();
		registerWunianRenderer();
		registerWuxingRenderer();
		registerWuwoRenderer();
		// 意识残响：玩家模型 + 原主皮肤
		EntityRendererRegistry.register(ModEntities.ECHO, EchoRenderer::new);
		EntityRendererRegistry.register(ModEntities.MEMORY_ECHO, EchoRenderer::new);
		EntityRendererRegistry.register(ModEntities.MEMORY_ITEM, ItemEntityRenderer::new);
		// 张和 / 野生鬼相：同玩家模型，按阶段换贴图
		EntityRendererRegistry.register(ModEntities.ZHANG_HE, ZhangHeRenderer::new);
		EntityRendererRegistry.register(ModEntities.GUIXIANG_GHOST, GuiXiangRenderer::new);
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
				// 无闻鬼有独立的原模 + 512 贴图 + 动画（idle/walk/attack 对齐本体控制器，另带 hush/recoil 等键），
				// 不再借用本体通用鬼
				registered = api.registerWithCustomResources(ModEntities.WUWEN_GHOST,
						new GhostRendererAPI.ResourceProvider() {
							@Override
							public Identifier getModelResource(GhostEntity entity) {
								return WUWEN_MODEL;
							}

							@Override
							public Identifier getTextureResource(GhostEntity entity) {
								return WUWEN_TEXTURE;
							}

							@Override
							public Identifier getAnimationResource(GhostEntity entity) {
								return WUWEN_ANIMATION;
							}

							@Override
							public boolean isTranslucent(GhostEntity entity) {
								// 贴图 alpha 是 0/255 二值（无半透明像素），用 cutout 渲染
								return false;
							}
						});
			} catch (Throwable t) {
				ExistenceOrNothingness.LOGGER.warn("[{}] GhostRendererAPI 注册无闻鬼失败",
						ExistenceOrNothingness.MOD_ID, t);
			}
		}
		if (!registered) {
			// 兜底：同样使用无闻鬼自己的模型 / 贴图 / 动画
			EntityRendererRegistry.register(ModEntities.WUWEN_GHOST, WuwenGhostRenderer::new);
			ExistenceOrNothingness.LOGGER.info("[{}] 已使用无闻鬼独立模型注册",
					ExistenceOrNothingness.MOD_ID);
		}
	}

	private void registerWunianRenderer() {
		boolean registered = false;
		GhostRendererAPI api = ExistenceOrNothingness.renderer();
		if (api != null) {
			try {
				// 模型 / 动画 / 贴图 全部用本模组无念鬼独立资源（1.20.63 起不再借用本体通用鬼）—— 保证两种注册路径外观一致
				registered = api.registerWithCustomResources(ModEntities.WUNIAN_GHOST,
						new GhostRendererAPI.ResourceProvider() {
							@Override
							public Identifier getModelResource(GhostEntity entity) {
								return WUNIAN_MODEL;
							}

							@Override
							public Identifier getTextureResource(GhostEntity entity) {
								return WUNIAN_TEXTURE;
							}

							@Override
							public Identifier getAnimationResource(GhostEntity entity) {
								return WUNIAN_ANIMATION;
							}

							@Override
							public boolean isTranslucent(GhostEntity entity) {
								// 贴图 1024×1024 RGB 无 alpha（全不透明），cutout 渲染
								return false;
							}
						});
			} catch (Throwable t) {
				ExistenceOrNothingness.LOGGER.warn("[{}] GhostRendererAPI 注册无念鬼失败",
						ExistenceOrNothingness.MOD_ID, t);
			}
		}
		if (!registered) {
			// 兜底：同样使用无念鬼自己的模型 / 贴图 / 动画
			EntityRendererRegistry.register(ModEntities.WUNIAN_GHOST, WunianGhostRenderer::new);
			ExistenceOrNothingness.LOGGER.info("[{}] 已使用无念鬼独立模型注册",
					ExistenceOrNothingness.MOD_ID);
		}
	}

	/**
	 * 无形鬼的渲染器：本模组自带的独立模型 / 贴图 / 动画（1.20.60 起不再借用本体通用鬼）。
	 * 动画键 idle / walk / attack 对齐本体 GhostEntity 控制器，另带 glide / slash / grasp / recoil 别名。
	 */
	private void registerWuxingRenderer() {
		boolean registered = false;
		GhostRendererAPI api = ExistenceOrNothingness.renderer();
		if (api != null) {
			try {
				registered = api.registerWithCustomResources(ModEntities.WUXING_GHOST,
						new GhostRendererAPI.ResourceProvider() {
							@Override
							public Identifier getModelResource(GhostEntity entity) {
								return WUXING_MODEL;
							}

							@Override
							public Identifier getTextureResource(GhostEntity entity) {
								return WUXING_TEXTURE;
							}

							@Override
							public Identifier getAnimationResource(GhostEntity entity) {
								return WUXING_ANIMATION;
							}

							@Override
							public boolean isTranslucent(GhostEntity entity) {
								// 贴图 1024×1024 RGB 全不透明（alpha 全 255，无半透明墨影），cutout 渲染
								return false;
							}
						});
			} catch (Throwable t) {
				ExistenceOrNothingness.LOGGER.warn("[{}] GhostRendererAPI 注册无形鬼失败",
						ExistenceOrNothingness.MOD_ID, t);
			}
		}
		if (!registered) {
			// 兜底：同样使用无形鬼自己的模型 / 贴图 / 动画
			EntityRendererRegistry.register(ModEntities.WUXING_GHOST, WuxingGhostRenderer::new);
			ExistenceOrNothingness.LOGGER.info("[{}] 已使用无形鬼独立模型注册",
					ExistenceOrNothingness.MOD_ID);
		}
	}

	/**
	 * 无我鬼的渲染器：本模组自带的独立模型 / 贴图 / 动画（1.20.59 起不再借用本体通用鬼）。
	 * 动画键 idle / walk / attack 对齐本体 GhostEntity 控制器，另带 move / cast / hurt / death 别名。
	 */
	private void registerWuwoRenderer() {
		boolean registered = false;
		GhostRendererAPI api = ExistenceOrNothingness.renderer();
		if (api != null) {
			try {
				registered = api.registerWithCustomResources(ModEntities.WUWO_GHOST,
						new GhostRendererAPI.ResourceProvider() {
							@Override
							public Identifier getModelResource(GhostEntity entity) {
								return WUWO_MODEL;
							}

							@Override
							public Identifier getTextureResource(GhostEntity entity) {
								return WUWO_TEXTURE;
							}

							@Override
							public Identifier getAnimationResource(GhostEntity entity) {
								return WUWO_ANIMATION;
							}

							@Override
							public boolean isTranslucent(GhostEntity entity) {
								// 贴图 alpha 是 0/255 二值（无半透明像素），用 cutout 渲染
								return false;
							}
						});
			} catch (Throwable t) {
				ExistenceOrNothingness.LOGGER.warn("[{}] GhostRendererAPI 注册无我鬼失败",
						ExistenceOrNothingness.MOD_ID, t);
			}
		}
		if (!registered) {
			// 兜底：同样使用无我鬼自己的模型 / 贴图 / 动画
			EntityRendererRegistry.register(ModEntities.WUWO_GHOST, WuwoGhostRenderer::new);
			ExistenceOrNothingness.LOGGER.info("[{}] 已使用无我鬼独立模型注册",
					ExistenceOrNothingness.MOD_ID);
		}
	}

	/** 无视鬼的兜底渲染器：直接引用本模组自己的高模 / 贴图 / 动画。 */
	private static class WushiGhostRenderer extends GeoEntityRenderer<GhostEntity> {

		WushiGhostRenderer(EntityRendererFactory.Context context) {
			super(context, new GeoModel<>() {
				@Override
				public Identifier getModelResource(GhostEntity entity) {
					return WUSHI_MODEL;
				}

				@Override
				public Identifier getTextureResource(GhostEntity entity) {
					return WUSHI_TEXTURE;
				}

				@Override
				public Identifier getAnimationResource(GhostEntity entity) {
					return WUSHI_ANIMATION;
				}
			});
		}
	}

	/**
	 * 无闻鬼的兜底渲染器：直接引用本模组自己的无闻鬼模型 / 贴图 / 动画。
	 *
	 * <p>本体 {@code GhostRendererAPI} 在客户端初始化阶段经常还没注册，
	 * 这个兜底保证无闻鬼在主路径不可用时仍以同一套原模外观出现。
	 */
	private static class WuwenGhostRenderer extends GeoEntityRenderer<GhostEntity> {

		WuwenGhostRenderer(EntityRendererFactory.Context context) {
			super(context, new GeoModel<>() {
				@Override
				public Identifier getModelResource(GhostEntity entity) {
					return WUWEN_MODEL;
				}

				@Override
				public Identifier getTextureResource(GhostEntity entity) {
					return WUWEN_TEXTURE;
				}

				@Override
				public Identifier getAnimationResource(GhostEntity entity) {
					return WUWEN_ANIMATION;
				}
			});
		}
	}

	/**
	 * 无念鬼的兜底渲染器：直接引用本模组自己的无念鬼模型 / 贴图 / 动画（1.20.63 起不再借用本体通用鬼）。
	 *
	 * <p>和无闻鬼一样，本体 {@code GhostRendererAPI} 在客户端初始化阶段
	 * 经常还没注册，这个兜底保证无念鬼仍以同一套原模外观出现。
	 */
	private static class WunianGhostRenderer extends GeoEntityRenderer<GhostEntity> {

		WunianGhostRenderer(EntityRendererFactory.Context context) {
			super(context, new GeoModel<>() {
				@Override
				public Identifier getModelResource(GhostEntity entity) {
					return WUNIAN_MODEL;
				}

				@Override
				public Identifier getTextureResource(GhostEntity entity) {
					return WUNIAN_TEXTURE;
				}

				@Override
				public Identifier getAnimationResource(GhostEntity entity) {
					return WUNIAN_ANIMATION;
				}
			});
		}
	}

	/**
	 * 无形鬼的兜底渲染器：直接引用本模组自己的无形鬼模型 / 贴图 / 动画。
	 *
	 * <p>本体 {@code GhostRendererAPI} 在客户端初始化阶段经常还没注册，
	 * 这个兜底保证无形鬼在主路径不可用时仍以同一套独立模型外观出现。
	 */
	private static class WuxingGhostRenderer extends GeoEntityRenderer<GhostEntity> {

		WuxingGhostRenderer(EntityRendererFactory.Context context) {
			super(context, new GeoModel<>() {
				@Override
				public Identifier getModelResource(GhostEntity entity) {
					return WUXING_MODEL;
				}

				@Override
				public Identifier getTextureResource(GhostEntity entity) {
					return WUXING_TEXTURE;
				}

				@Override
				public Identifier getAnimationResource(GhostEntity entity) {
					return WUXING_ANIMATION;
				}
			});
		}
	}

	/**
	 * 无我鬼的兜底渲染器：直接引用本模组自己的无我鬼模型 / 贴图 / 动画。
	 *
	 * <p>本体 {@code GhostRendererAPI} 在客户端初始化阶段经常还没注册，
	 * 这个兜底保证无我鬼在主路径不可用时仍以同一套独立模型外观出现。
	 */
	private static class WuwoGhostRenderer extends GeoEntityRenderer<GhostEntity> {

		WuwoGhostRenderer(EntityRendererFactory.Context context) {
			super(context, new GeoModel<>() {
				@Override
				public Identifier getModelResource(GhostEntity entity) {
					return WUWO_MODEL;
				}

				@Override
				public Identifier getTextureResource(GhostEntity entity) {
					return WUWO_TEXTURE;
				}

				@Override
				public Identifier getAnimationResource(GhostEntity entity) {
					return WUWO_ANIMATION;
				}
			});
		}
	}

	// ------------------------------------------------------------------
	// 网络接收
	// ------------------------------------------------------------------

	private void registerNetworkReceivers() {
		ClientPlayNetworking.registerGlobalReceiver(ModNetworking.S2C_VISION,
				(client, handler, buf, sender) -> {
					int duration = buf.readVarInt();
					int n = buf.readVarInt();
					int[] ids = new int[n];
					for (int i = 0; i < n; i++) {
						ids[i] = buf.readVarInt();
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
					int duration = buf.readVarInt();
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
					int percent = buf.readVarInt();
					client.execute(() -> WunianControlLossClient.setPercent(percent));
				});

		ClientPlayNetworking.registerGlobalReceiver(ModNetworking.S2C_WUXING_FORM,
				(client, handler, buf, sender) -> {
					java.util.UUID id = buf.readUuid();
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
					int percent = buf.readVarInt();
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
					int ticks = buf.readVarInt();
					client.execute(() -> WuwoClientState.setUnstable(ticks));
				});

		ClientPlayNetworking.registerGlobalReceiver(ModNetworking.S2C_GUIXIANG,
				(client, handler, buf, sender) -> {
					boolean active = buf.readBoolean();
					String type = buf.readString();
					int level = buf.readVarInt();
					int remaining = buf.readVarInt();
					boolean unmasked = buf.readBoolean();
					int redLevel = buf.readVarInt();
					String hint = buf.readString();
					int revival = buf.readVarInt();
					boolean main = buf.readBoolean();
					boolean existenceAnomaly = buf.readBoolean();
					client.execute(() -> GuiXiangClientState.apply(active, type, level, remaining,
							unmasked, redLevel, hint, revival, main, existenceAnomaly));
				});

		ClientPlayNetworking.registerGlobalReceiver(ModNetworking.S2C_GUIXIANG_ROSTER,
				(client, handler, buf, sender) -> {
					he.skill.GuiXiangPanelUi.Snapshot snapshot;
					try {
						snapshot = he.skill.GuiXiangPanelUi.readSnapshot(buf);
					} catch (Throwable throwable) {
						he.ExistenceOrNothingness.LOGGER.warn("[{}] 鬼相化相面板快照解析失败，已丢弃",
								he.ExistenceOrNothingness.MOD_ID, throwable);
						return;
					}
					client.execute(() -> {
						if (client.currentScreen instanceof GuiXiangPanelScreen screen) {
							screen.updateSnapshot(snapshot);
						} else {
							client.setScreen(new GuiXiangPanelScreen(snapshot));
						}
					});
				});

		ClientPlayNetworking.registerGlobalReceiver(ModNetworking.S2C_GUIMU_AWAKENED,
				(client, handler, buf, sender) -> {
					boolean main = buf.readBoolean();
					boolean awakened = buf.readBoolean();
					client.execute(() -> GuimuClientState.apply(main, awakened));
				});

		ClientPlayNetworking.registerGlobalReceiver(ModNetworking.S2C_GUIMU_MEMORY_UI,
				(client, handler, buf, sender) -> {
					he.skill.memory.GuimuMemoryUi.Snapshot snapshot;
					try {
						snapshot = he.skill.memory.GuimuMemoryUi.readSnapshot(buf);
					} catch (Throwable throwable) {
						he.ExistenceOrNothingness.LOGGER.warn("[{}] 统一记忆面板快照解析失败，已丢弃",
								he.ExistenceOrNothingness.MOD_ID, throwable);
						return;
					}
					client.execute(() -> {
						if (client.currentScreen instanceof GuimuMemoryScreen screen) {
							screen.updateSnapshot(snapshot);
						} else {
							client.setScreen(new GuimuMemoryScreen(snapshot));
						}
					});
				});

		// 记忆线列表：死亡被取消时服务端推一份，客户端自己开界面。
		// 字段顺序必须和 MemoryLineListS2CPacket 的写入顺序逐项一致（含 1.20.109 新增的 itemCount / mainHand）。
		ClientPlayNetworking.registerGlobalReceiver(ModNetworking.S2C_MEMORY_LINE_LIST,
				(client, handler, buf, sender) -> {
					if (!buf.isReadable()) {
						return;
					}
					boolean pending = buf.readBoolean();
					int count = Math.max(0, buf.readVarInt());
					java.util.List<MemoryLineUi.Entry> entries = new java.util.ArrayList<>(count);
					for (int i = 0; i < count; i++) {
						java.util.UUID host = buf.readUuid();
						String hostType = buf.readString();
						String hostName = buf.readString();
						String dim = buf.readString();
						double x = buf.readDouble();
						double y = buf.readDouble();
						double z = buf.readDouble();
						float health = buf.readFloat();
						int food = buf.readVarInt();
						int xpLevel = buf.readVarInt();
						long day = buf.readLong();
						long timeOfDay = buf.readLong();
						int itemCount = Math.max(0, buf.readVarInt());
						String mainHand = buf.readString(he.skill.memory.MemoryLineListS2CPacket.MAX_MAIN_HAND_LENGTH);
						entries.add(new MemoryLineUi.Entry(host, hostType, hostName, dim,
								x, y, z, health, food, xpLevel, day, timeOfDay, itemCount, mainHand));
					}
					client.execute(() -> {
						// 界面已打开：原位刷新列表（宿主死亡 / 消失断线后服务端重推），不重建 Screen；
						// 没开界面且 pending=true（首次死亡 / 重登补发）才新开；pending=false 的空列表则无视。
						if (client.currentScreen instanceof MemoryLineUi screen) {
							screen.updateEntries(entries, pending);
						} else if (pending) {
							client.setScreen(new MemoryLineUi(entries, pending));
						}
					});
				});

		// 记忆线「当时拥有什么」背包快照：确认弹窗点「查看当时物品」后按需回包。
		// 字段顺序必须和 MemoryLineInventoryS2CPacket 一致：VarInt index + String snbt。
		ClientPlayNetworking.registerGlobalReceiver(ModNetworking.S2C_MEMORY_LINE_INVENTORY,
				(client, handler, buf, sender) -> {
					if (!buf.isReadable()) {
						return;
					}
					int index = buf.readVarInt();
					String snbt;
					try {
						snbt = buf.readString(he.skill.memory.MemoryLineInventoryS2CPacket.MAX_SNBT_LENGTH);
					} catch (Throwable throwable) {
						he.ExistenceOrNothingness.LOGGER.warn("[{}] 记忆线背包快照解析失败，已丢弃",
								he.ExistenceOrNothingness.MOD_ID, throwable);
						return;
					}
					client.execute(() -> {
						if (client.currentScreen instanceof MemoryLineUi screen) {
							screen.applyInventory(index, snbt);
						}
					});
				});

		ClientPlayNetworking.registerGlobalReceiver(ModNetworking.S2C_ECHO_TRACK,
				(client, handler, buf, sender) -> {
					boolean on = buf.readBoolean();
					if (!on) {
						client.execute(EchoTrackerClient::clear);
						return;
					}
					String dimension = buf.readString();
					net.minecraft.util.math.BlockPos spot = buf.readBlockPos();
					int echoId = buf.readVarInt();
					String name = buf.readString();
					client.execute(() -> EchoTrackerClient.apply(dimension, spot, echoId, name));
				});

		ClientPlayNetworking.registerGlobalReceiver(ModNetworking.S2C_MEMORY_OVERVIEW,
				(client, handler, buf, sender) -> {
					int count = buf.readVarInt();
					java.util.List<he.skill.memory.MemoryUi.TargetView> targets = new java.util.ArrayList<>();
					for (int i = 0; i < count; i++) {
						he.skill.memory.MemoryUi.TargetView target = new he.skill.memory.MemoryUi.TargetView();
						target.uuid = buf.readUuid();
						target.name = buf.readString();
						target.online = buf.readBoolean();
						int segments = buf.readVarInt();
						for (int j = 0; j < segments; j++) {
							he.skill.memory.MemoryUi.SegmentView segment =
									new he.skill.memory.MemoryUi.SegmentView();
							segment.index = buf.readVarInt();
							segment.epoch = buf.readLong();
							segment.dimension = buf.readString();
							segment.objects = buf.readVarInt();
							segment.people = buf.readVarInt();
							segment.tracks = buf.readVarInt();
							target.segments.add(segment);
						}
						targets.add(target);
					}
					client.execute(() -> client.setScreen(new MemoryPanelScreen(targets)));
				});
	}
}

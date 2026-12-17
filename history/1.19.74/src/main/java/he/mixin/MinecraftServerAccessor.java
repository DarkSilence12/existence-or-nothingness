package he.mixin;

import net.minecraft.registry.RegistryKey;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.world.ServerWorld;
import net.minecraft.world.World;
import net.minecraft.world.level.storage.LevelStorage;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.gen.Accessor;

import java.util.Map;
import java.util.concurrent.Executor;

/**
 * 拿服务端的世界表与会话，用来在运行时挂一个临时记忆世界。
 *
 * @author 长河
 * @license MIT
 */
@Mixin(MinecraftServer.class)
public interface MinecraftServerAccessor {

	@Accessor("worlds")
	Map<RegistryKey<World>, ServerWorld> eon$worlds();

	@Accessor("session")
	LevelStorage.Session eon$session();

	@Accessor("workerExecutor")
	Executor eon$workerExecutor();
}

package he.skill.memory;

import net.minecraft.server.MinecraftServer;
import net.minecraft.world.Difficulty;
import net.minecraft.world.GameMode;
import net.minecraft.world.GameRules;
import net.minecraft.world.border.WorldBorder;
import net.minecraft.world.level.ServerWorldProperties;
import net.minecraft.world.timer.Timer;

import java.util.UUID;

/**
 * 临时记忆世界的属性壳。
 *
 * <p>读的时候借用主世界，写的时候全部丢掉：
 * 记忆世界不落天气、不改时间、不动主世界的游戏模式和边界。
 *
 * @author 长河
 * @license MIT
 */
final class MemoryWorldProperties implements ServerWorldProperties {

	private final ServerWorldProperties delegate;

	MemoryWorldProperties(ServerWorldProperties delegate) {
		this.delegate = delegate;
	}

	@Override
	public String getLevelName() {
		return delegate.getLevelName();
	}

	@Override
	public void setThundering(boolean thundering) {
	}

	@Override
	public int getRainTime() {
		return delegate.getRainTime();
	}

	@Override
	public void setRainTime(int time) {
	}

	@Override
	public void setThunderTime(int time) {
	}

	@Override
	public int getThunderTime() {
		return delegate.getThunderTime();
	}

	@Override
	public int getClearWeatherTime() {
		return delegate.getClearWeatherTime();
	}

	@Override
	public void setClearWeatherTime(int time) {
	}

	@Override
	public int getWanderingTraderSpawnDelay() {
		return delegate.getWanderingTraderSpawnDelay();
	}

	@Override
	public void setWanderingTraderSpawnDelay(int delay) {
	}

	@Override
	public int getWanderingTraderSpawnChance() {
		return delegate.getWanderingTraderSpawnChance();
	}

	@Override
	public void setWanderingTraderSpawnChance(int chance) {
	}

	@Override
	public UUID getWanderingTraderId() {
		return delegate.getWanderingTraderId();
	}

	@Override
	public void setWanderingTraderId(UUID uuid) {
	}

	@Override
	public GameMode getGameMode() {
		return delegate.getGameMode();
	}

	@Override
	public void setWorldBorder(WorldBorder.Properties properties) {
	}

	@Override
	public WorldBorder.Properties getWorldBorder() {
		return delegate.getWorldBorder();
	}

	@Override
	public boolean isInitialized() {
		return delegate.isInitialized();
	}

	@Override
	public void setInitialized(boolean initialized) {
	}

	@Override
	public boolean areCommandsAllowed() {
		return delegate.areCommandsAllowed();
	}

	@Override
	public void setGameMode(GameMode gameMode) {
	}

	@Override
	public Timer<MinecraftServer> getScheduledEvents() {
		return delegate.getScheduledEvents();
	}

	@Override
	public void setTime(long time) {
	}

	@Override
	public void setTimeOfDay(long timeOfDay) {
	}

	@Override
	public int getSpawnX() {
		return delegate.getSpawnX();
	}

	@Override
	public int getSpawnY() {
		return delegate.getSpawnY();
	}

	@Override
	public int getSpawnZ() {
		return delegate.getSpawnZ();
	}

	@Override
	public float getSpawnAngle() {
		return delegate.getSpawnAngle();
	}

	@Override
	public long getTime() {
		return delegate.getTime();
	}

	@Override
	public long getTimeOfDay() {
		return delegate.getTimeOfDay();
	}

	@Override
	public boolean isThundering() {
		return delegate.isThundering();
	}

	@Override
	public boolean isRaining() {
		return delegate.isRaining();
	}

	@Override
	public void setRaining(boolean raining) {
	}

	@Override
	public boolean isHardcore() {
		return delegate.isHardcore();
	}

	@Override
	public GameRules getGameRules() {
		return delegate.getGameRules();
	}

	@Override
	public Difficulty getDifficulty() {
		return delegate.getDifficulty();
	}

	@Override
	public boolean isDifficultyLocked() {
		return delegate.isDifficultyLocked();
	}

	@Override
	public void setSpawnX(int x) {
	}

	@Override
	public void setSpawnY(int y) {
	}

	@Override
	public void setSpawnZ(int z) {
	}

	@Override
	public void setSpawnAngle(float angle) {
	}
}

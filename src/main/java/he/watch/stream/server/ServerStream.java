package he.watch.stream.server;

import he.watch.api.WatchSettings;

import java.util.UUID;

/**
 * 一路进行中的推流会话（服务端）。
 *
 * <p>所有字段只在服务端主线程读写（帧包经 {@code server.execute} 切线程），
 * 因此用普通字段即可；{@code stopNotified} 保证 C 线自己对同一流只发一次停止通知。
 *
 * @author 长河
 * @license MIT
 */
final class ServerStream {

	final long streamId;
	final UUID owner;
	final UUID viewer;
	final WatchSettings settings;
	final long startTick;

	volatile long lastFrameTick;
	volatile long frameCount;
	volatile boolean stopNotified;

	ServerStream(long streamId, UUID owner, UUID viewer, WatchSettings settings, long startTick) {
		this.streamId = streamId;
		this.owner = owner;
		this.viewer = viewer;
		this.settings = settings;
		this.startTick = startTick;
	}
}

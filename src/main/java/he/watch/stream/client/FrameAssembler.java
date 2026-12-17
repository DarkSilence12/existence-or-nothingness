package he.watch.stream.client;

import he.watch.stream.WatchStreamConfig;

import java.util.HashMap;
import java.util.Map;
import java.util.Objects;

/**
 * 观看端按 {@code streamId + seq} 重组分片。
 *
 * <p>容忍乱序（按 chunkIndex 归位）与丢片（未集齐的帧在超时后整帧丢弃），
 * 任何一帧不完整都不会阻塞后续帧；同一 seq 参数不一致时以新包重建。
 *
 * <p>本类只在客户端主线程被 {@code Viewer.onFrame} 调用（接收器已 client.execute 切线程），
 * 因此用普通 HashMap 即可。
 *
 * @author 长河
 * @license MIT
 */
final class FrameAssembler {

	/** 重组键：streamId + seq。 */
	static final class Key {
		final long streamId;
		final int seq;

		Key(long streamId, int seq) {
			this.streamId = streamId;
			this.seq = seq;
		}

		@Override
		public boolean equals(Object o) {
			if (this == o) {
				return true;
			}
			if (!(o instanceof Key key)) {
				return false;
			}
			return streamId == key.streamId && seq == key.seq;
		}

		@Override
		public int hashCode() {
			return Objects.hash(streamId, seq);
		}
	}

	/** 一帧的分片收集状态。 */
	private static final class Assembly {
		final int chunkCount;
		final int width;
		final int height;
		final byte[][] chunks;
		int received;
		long lastUpdateNanos;

		Assembly(int chunkCount, int width, int height) {
			this.chunkCount = chunkCount;
			this.width = width;
			this.height = height;
			this.chunks = new byte[chunkCount][];
		}
	}

	private final Map<Key, Assembly> assemblies = new HashMap<>();
	private int packetsSinceSweep;

	/**
	 * 加入一个分片。
	 *
	 * @return 集齐时返回拼接好的完整 JPEG；未集齐返回 {@code null}
	 * @throws IllegalArgumentException 分片字段非法（调用方计数并丢弃）
	 */
	byte[] add(long streamId, int seq, int chunkIndex, int chunkCount,
			   int width, int height, byte[] data, long nowNanos) {
		if (chunkCount <= 0 || chunkCount > WatchStreamConfig.MAX_CHUNKS_PER_FRAME
				|| chunkIndex < 0 || chunkIndex >= chunkCount
				|| width <= 0 || height <= 0
				|| data == null || data.length > WatchStreamConfig.MAX_CHUNK_BYTES) {
			throw new IllegalArgumentException("非法分片");
		}

		Key key = new Key(streamId, seq);
		Assembly assembly = assemblies.get(key);
		if (assembly == null
				|| assembly.chunkCount != chunkCount
				|| assembly.width != width || assembly.height != height) {
			// 首片，或同 seq 参数不一致（串帧 / 乱序兜底）：重建。
			assembly = new Assembly(chunkCount, width, height);
			assemblies.put(key, assembly);
		}

		if (assembly.chunks[chunkIndex] == null) {
			assembly.chunks[chunkIndex] = data;
			assembly.received++;
		}
		assembly.lastUpdateNanos = nowNanos;
		sweep(nowNanos);
		evictOldestIfOverCap();

		if (assembly.received == assembly.chunkCount) {
			assemblies.remove(key);
			return concat(assembly);
		}
		return null;
	}

	private static byte[] concat(Assembly assembly) {
		int total = 0;
		for (byte[] chunk : assembly.chunks) {
			total += chunk.length;
		}
		byte[] out = new byte[total];
		int offset = 0;
		for (byte[] chunk : assembly.chunks) {
			System.arraycopy(chunk, 0, out, offset, chunk.length);
			offset += chunk.length;
		}
		return out;
	}

	/** 周期性清理超时未集齐的帧，防止丢片导致 Map 无限增长。 */
	private void sweep(long nowNanos) {
		if (++packetsSinceSweep < WatchStreamConfig.ASSEMBLY_SWEEP_EVERY) {
			return;
		}
		packetsSinceSweep = 0;
		assemblies.entrySet().removeIf(
				entry -> nowNanos - entry.getValue().lastUpdateNanos
						> WatchStreamConfig.ASSEMBLY_TIMEOUT_NANOS);
	}

	/**
	 * 硬上限：未集齐帧数量超过 {@link WatchStreamConfig#MAX_CONCURRENT_ASSEMBLIES} 时，
	 * 淘汰最久未更新的一帧（其分片整体丢弃，不影响其它 seq）。防止异常流撑爆内存。
	 */
	private void evictOldestIfOverCap() {
		while (assemblies.size() > WatchStreamConfig.MAX_CONCURRENT_ASSEMBLIES) {
			Key oldestKey = null;
			long oldestTime = Long.MAX_VALUE;
			for (Map.Entry<Key, Assembly> entry : assemblies.entrySet()) {
				long t = entry.getValue().lastUpdateNanos;
				if (t < oldestTime) {
					oldestTime = t;
					oldestKey = entry.getKey();
				}
			}
			if (oldestKey == null) {
				break;
			}
			assemblies.remove(oldestKey);
		}
	}

	void clear() {
		assemblies.clear();
	}

	int size() {
		return assemblies.size();
	}
}

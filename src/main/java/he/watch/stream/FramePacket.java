package he.watch.stream;

/**
 * 一帧的一个分片（C2S 0x10 / S2C 0x11 共用的内存 DTO）。
 *
 * <p>线格式（C 线自洽，两端都是本模组）：
 * <pre>
 * long   streamId
 * VarInt seq
 * VarInt chunkIndex
 * VarInt chunkCount
 * VarInt width
 * VarInt height
 * byte[] bytes（readByteArray(30000) 上限）
 * </pre>
 *
 * @author 长河
 * @license MIT
 */
public record FramePacket(long streamId, int seq, int chunkIndex, int chunkCount,
						  int width, int height, byte[] data) {
}

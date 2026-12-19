package cn.unipilot.core;

/** Public/local candidates only. No PSI or post-quantum claim. */
public final class PublicCandidateMatcher {
  private static final boolean AVAILABLE;

  static {
    boolean loaded = false;
    try {
      System.loadLibrary("unipilotmatch");
      loaded = true;
    } catch (UnsatisfiedLinkError | SecurityException ignored) {
    }
    AVAILABLE = loaded;
  }

  private PublicCandidateMatcher() {}

  public static boolean nativeAvailable() {
    return AVAILABLE;
  }

  public static long[] intersect(long[] left, long[] right, int domainBits) {
    if (domainBits < 0
        || domainBits > 4096
        || left == null
        || right == null
        || left.length != (domainBits + 63) / 64
        || right.length != left.length) throw new IllegalArgumentException("候选域与集合长度不一致");
    int tail = domainBits % 64;
    if (tail != 0
        && ((left[left.length - 1] >>> tail) != 0 || (right[right.length - 1] >>> tail) != 0))
      throw new IllegalArgumentException("集合包含候选域以外的位");
    if (AVAILABLE) {
      long[] out = nativeIntersect(left, right);
      if (out == null || out.length != left.length) throw new IllegalStateException("C 候选匹配失败");
      return out;
    }
    long[] out = new long[left.length];
    for (int i = 0; i < out.length; i++) out[i] = left[i] & right[i];
    return out;
  }

  private static native long[] nativeIntersect(long[] left, long[] right);
}

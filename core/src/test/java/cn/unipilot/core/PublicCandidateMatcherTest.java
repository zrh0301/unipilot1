package cn.unipilot.core;

import static org.junit.Assert.*;

import java.util.*;
import org.junit.Test;

public class PublicCandidateMatcherTest {
  @Test
  public void matchesReferenceWithoutMutatingInputs() {
    Random random = new Random(42);
    for (int bits = 0; bits <= 4096; bits += 7) {
      int words = (bits + 63) / 64;
      long[] a = new long[words], b = new long[words], expected = new long[words];
      for (int i = 0; i < words; i++) {
        a[i] = random.nextLong();
        b[i] = random.nextLong();
      }
      if (bits % 64 != 0) {
        long mask = -1L >>> (64 - bits % 64);
        a[words - 1] &= mask;
        b[words - 1] &= mask;
      }
      long[] original = a.clone();
      for (int i = 0; i < words; i++) expected[i] = a[i] & b[i];
      assertArrayEquals(expected, PublicCandidateMatcher.intersect(a, b, bits));
      assertArrayEquals(original, a);
    }
  }

  @Test
  public void refusesOutOfDomainBitsAndLengthMismatch() {
    assertThrows(
        IllegalArgumentException.class,
        () -> PublicCandidateMatcher.intersect(new long[] {2}, new long[] {1}, 1));
    assertThrows(
        IllegalArgumentException.class,
        () -> PublicCandidateMatcher.intersect(new long[0], new long[1], 0));
  }

  @Test
  public void nativeIsRequiredWhenRequested() {
    assertEquals(
        Boolean.getBoolean("unipilot.requireNative"), PublicCandidateMatcher.nativeAvailable());
  }
}

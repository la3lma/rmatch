package no.rmz.rmatch.jni.prepared;

final class Kernel {
  static final int WINDOW = 16_384;
  static final int CAPACITY = 512;
  static final boolean AVAILABLE = load();

  private Kernel() {}

  private static boolean load() {
    try {
      System.loadLibrary("rmatch_prepared");
      return true;
    } catch (UnsatisfiedLinkError | IllegalCallerException | SecurityException unavailable) {
      return false;
    }
  }

  static native void packV1(String text, byte[] units);

  // High half is the first unprocessed start. Low half counts starts or (start, spelling) pairs.
  // A copied loan returns -1 without publishing any part of this batch.
  static native long nextV1(byte[] units, byte[] key, boolean fold, int from, int[] results);
}

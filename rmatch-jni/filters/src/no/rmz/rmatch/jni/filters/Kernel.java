package no.rmz.rmatch.jni.filters;

final class Kernel {
  static final int CAPACITY = 512;
  static final int WINDOW = 16_384;
  static final int GAP = 16;
  static {
    System.loadLibrary("rmatch_filters");
    if (abi() != 2) throw new UnsatisfiedLinkError("Incompatible rmatch filters library");
  }

  private Kernel() {}
  private static native int abi();
  // High 32 bits = first unprocessed start. Low 32 bits = number of result pairs.
  // Return -1 on a VM copy, with no results published for this call.
  static native long next(String text, String prefix, String suffix, int from, int[] output);
}

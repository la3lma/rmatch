package no.rmz.rmatch.jni.wide;

final class Kernel {
  static final int CAPACITY = 512;
  static final int WINDOW = 16_384;
  static {
    System.loadLibrary("rmatch_wide");
    if (abi() != 1) throw new UnsatisfiedLinkError("Incompatible rmatch JNI library");
  }
  private Kernel() {}
  private static native int abi();
  // Upper half is the first unprocessed start. Lower half is the result count.
  static native long next(String text, String literal, int cursor, int[] starts);
}

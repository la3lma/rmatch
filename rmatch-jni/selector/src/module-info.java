/** Opt-in routing to separately built JNI matchers. No native code in this module. */
module no.rmz.rmatch.jni.selector {
  requires transitive no.rmz.rmatch;
  requires no.rmz.rmatch.jni;
  requires no.rmz.rmatch.jni.bytes;
  requires no.rmz.rmatch.jni.events;
  requires no.rmz.rmatch.jni.filters;
  requires no.rmz.rmatch.jni.prepared;
  requires no.rmz.rmatch.jni.tuples;
  requires no.rmz.rmatch.jni.wide;
  exports no.rmz.rmatch.jni.selector;
}

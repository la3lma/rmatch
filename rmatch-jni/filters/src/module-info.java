/** Optional bounded JNI filters. The core matcher has no dependency on this module. */
module no.rmz.rmatch.jni.filters {
  requires transitive no.rmz.rmatch;
  exports no.rmz.rmatch.jni.filters;
  exports no.rmz.rmatch.jni.structures;
}

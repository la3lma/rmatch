/** The dependency on the ordinary engine is strictly one way. */
module no.rmz.rmatch.jni {
  requires transitive no.rmz.rmatch;
  exports no.rmz.rmatch.jni;
}

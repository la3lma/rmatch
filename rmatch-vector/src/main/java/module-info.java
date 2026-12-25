// SPDX-License-Identifier: Apache-2.0
/** Optional array experiment, independent of the ordinary rmatch module. */
module no.rmz.rmatch.vector {
  requires transitive no.rmz.rmatch;
  requires static jdk.incubator.vector;

  exports no.rmz.rmatch.vector;
}

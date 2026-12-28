/**
 * Copyright 2026. Bjørn Remseth (rmz@rmz.no).
 *
 * <p>Licensed under the Apache License, Version 2.0 (the "License"); you may not use this file
 * except in compliance with the License. You may obtain a copy of the License at
 *
 * <p>http://www.apache.org/licenses/LICENSE-2.0
 *
 * <p>Unless required by applicable law or agreed to in writing, software distributed under the
 * License is distributed on an "AS IS" BASIS, WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either
 * express or implied. See the License for the specific language governing permissions and
 * limitations under the License.
 */
package no.rmz.rmatch.impls;

import no.rmz.rmatch.Buffer;

/**
 * Reuses the prefilter's copy of a generic reader during candidate verification. Keep it local to
 * one scan. An action always receives the caller's buffer, even if the verifier reads the copy.
 */
record PrefilterInput(Buffer source, String text) implements Buffer {
  static PrefilterInput capture(final Buffer source) {
    final StringBuilder text = new StringBuilder();
    for (long pos = 0; source.hasCharAt(pos); pos++) {
      text.append(source.charAt(pos));
    }
    return new PrefilterInput(source, text.toString());
  }

  static Buffer original(final Buffer input) {
    return input instanceof PrefilterInput snapshot ? snapshot.source() : input;
  }

  @Override
  public boolean hasCharAt(final long pos) {
    return pos >= 0 && pos < text.length();
  }

  @Override
  public char charAt(final long pos) {
    return text.charAt(Math.toIntExact(pos));
  }
}

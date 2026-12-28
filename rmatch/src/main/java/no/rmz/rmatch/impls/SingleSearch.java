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

import java.util.IdentityHashMap;
import no.rmz.rmatch.interfaces.DFANode;
import no.rmz.rmatch.interfaces.NodeStorage;
import no.rmz.rmatch.interfaces.Regexp;
import no.rmz.rmatch.utils.RegexStringBuffer;

/** One scan of one compiled, assertion-free expression on a string. */
final class SingleSearch {
  private final FastPathMatchEngine engine;
  private final NodeStorage storage;
  private final Regexp rule;
  private final RegexStringBuffer input;
  // A failed start transition is permanent for this assertion-free scan.
  private final boolean[] rejected = new boolean[128];
  private DFANode idleSeed;
  private Start free;

  SingleSearch(
      FastPathMatchEngine engine, NodeStorage storage, Regexp rule, RegexStringBuffer input) {
    this.engine = engine;
    this.storage = storage;
    this.rule = rule;
    this.input = input;
  }

  // A run of starts with one saved end is delimited by its first and last members.
  // Membership can have holes in input order. Only run heads own valid end/through fields.
  private static final class Start {
    int position;
    int end;
    Start through;
    Start next;
  }

  private Start singleton(int pos) {
    Start start = free;
    if (start == null) {
      start = new Start();
    } else {
      free = start.next;
      start.next = null;
    }
    start.position = pos;
    start.end = -1;
    start.through = start;
    return start;
  }

  // Starts at one DFA node at the same boundary cannot diverge again. A later acceptance
  // supersedes every saved end. Until then each earlier run must retain its own answer.
  private static final class Bucket {
    final DFANode state;
    final boolean accepting;
    Start head;
    Start tail;
    Bucket next;

    Bucket(DFANode state, Regexp rule) {
      this.state = state;
      this.accepting = state.isTerminalFor(rule);
    }
  }

  private static final class Frontier {
    private final IdentityHashMap<DFANode, Bucket> index = new IdentityHashMap<>();
    private Bucket active;

    void arrive(DFANode state, Regexp rule, Start head, Start tail, int pos) {
      Bucket dest = index.get(state);
      if (dest == null) {
        dest = new Bucket(state, rule);
        index.put(state, dest);
      }
      if (dest.head == null) {
        dest.next = active;
        active = dest;
        dest.head = head;
      } else {
        dest.tail.next = head;
      }
      dest.tail = tail;
      if (dest.accepting) {
        // After this overwrite the old interior run headers can never be exposed.
        dest.head.end = pos;
        dest.head.through = tail;
      }
    }
  }

  // Only an empty frontier can skip input. Keep the idle loop free of bucket
  // updates, and avoid allocating either table when the input has no starts.
  private int nextStart(String text, int from) {
    int pos = from;
    while (pos < text.length()) {
      final char ch = text.charAt(pos);
      if (ch >= rejected.length || !rejected[ch]) {
        final DFANode seed = storage.getNextFromStartNode(ch);
        if (seed != null) {
          // Rejecting this pair says nothing about the next occurrence of ch.
          if (!engine.startCandidates(input, pos, ch, seed).isEmpty()) {
            idleSeed = seed;
            break;
          }
        } else if (ch < rejected.length) {
          rejected[ch] = true;
        }
      }
      pos++;
    }
    return pos;
  }

  void scan() {
    final String text = input.getString(0, input.getLength());
    int pos = nextStart(text, 0);
    if (pos == text.length()) {
      return;
    }
    Frontier current = new Frontier();
    Frontier next = new Frontier();
    while (pos < text.length()) {
      if (current.active == null) {
        // nextStart checked both characters, including the last-unit fallback.
        Start start = singleton(pos);
        current.arrive(idleSeed, rule, start, start, pos);
        pos++;
        continue;
      }
      final Character ch = text.charAt(pos);
      for (Bucket b = current.active; b != null; b = b.next) {
        advance(b, ch, pos, next);
        b.head = b.tail = null;
      }
      current.active = null;
      final DFANode seed = storage.getNextFromStartNode(ch);
      if (seed != null && !engine.startCandidates(input, pos, ch, seed).isEmpty()) {
        Start start = singleton(pos);
        next.arrive(seed, rule, start, start, pos);
      }
      pos++;
      if (next.active == null) {
        pos = nextStart(text, pos);
      } else {
        Frontier old = current;
        current = next;
        next = old;
      }
    }
    for (Bucket b = current.active; b != null; b = b.next) {
      finish(b);
    }
  }

  private void advance(Bucket b, Character ch, int pos, Frontier next) {
    final DFANode state = b.state.getNext(ch, storage);
    if (state != null && state.isFailingFor(rule)) {
      recycle(b);
    } else if (state == null || !state.getRegexps().contains(rule)) {
      finish(b);
    } else {
      next.arrive(state, rule, b.head, b.tail, pos);
    }
  }

  private void finish(Bucket bucket) {
    for (Start head = bucket.head; head != null; head = head.through.next) {
      if (head.end < 0) {
        continue;
      }
      for (Start member = head; ; member = member.next) {
        rule.performActions(input, member.position, head.end);
        if (member == head.through) {
          break;
        }
      }
    }
    recycle(bucket);
  }

  private void recycle(Bucket bucket) {
    bucket.tail.next = free;
    free = bucket.head;
  }
}

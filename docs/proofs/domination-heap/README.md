# Does the domination heap ever have two entries?

Try matching `a+` against `aaa!`. At offset 0, the possible matches are
`a`, `aa` and `aaa`. The matcher extends the same object twice. At offsets
1 and 2 it creates two more objects, each in a different match set.

That distinction matters. The index in each expression has **one entry per
match set**. There can be many overlapping starts, yet a queue in any one
entry has at most one candidate. A direct reference can therefore select
the same match. The index still has a job to do.

These proofs compare the [queue implementation](https://github.com/la3lma/rmatch/blob/eef493402564346f2c4c3cb5f9ca6b1b73e1c453/rmatch/src/main/java/no/rmz/rmatch/impls/RegexpImpl.java#L155-L244)
with the [experimental direct index](https://github.com/la3lma/rmatch/blob/9121c6962b13d34a8f831842393a7daeab822c42/rmatch/src/main/java/no/rmz/rmatch/impls/RegexpImpl.java#L154-L203)
in [PR 350](https://github.com/la3lma/rmatch/pull/350). The proofs concern
which matches get selected. Runtime performance is a separate question.

## What Lean checks

[Domination.lean](Domination.lean) models the owner, queue and direct slot
for each key. A key represents an expression instance and a match set.
A match ID stands for object identity. The model permits any number of keys
and any finite sequence of events.

1. A fresh key can register a candidate. Further terminal events at that
   key leave the candidate in place. Its end and finality can change.
2. Removing a match marks its key spent. It cannot register again.
   Draining an expression clears its pending index, even if a match set
   still remembers an object.
3. Induction over those transitions proves `noSecondInsertion`. The queue
   is empty or a singleton, and the direct slot never rejects a guarded
   registration. The priority comparator can be arbitrary.
4. `sameCommit` proves that visiting the same keys in the same order
   produces the same list of actions for any common function of key and
   match ID. That function can read current offsets and ignore nonfinal matches.

[LiveQueries.lean](LiveQueries.lean) proves `ownedDominates`. During ordinary
progression, before a drain at the queried key, an object still owned by its
match set must be both the queue head and the object in the direct slot.
Other keys can be drained independently.

## Where the assumptions come from

The link between the model and Java is a manual source review. The links
below pin the relevant code to the revision used in the comparison.

| Obligation | Java code |
|---|---|
| Only a fresh key can register | [MatchSetImpl checks materialized and spent expressions](https://github.com/la3lma/rmatch/blob/eef493402564346f2c4c3cb5f9ca6b1b73e1c453/rmatch/src/main/java/no/rmz/rmatch/impls/MatchSetImpl.java#L233-L248). [MatchImpl registers itself](https://github.com/la3lma/rmatch/blob/eef493402564346f2c4c3cb5f9ca6b1b73e1c453/rmatch/src/main/java/no/rmz/rmatch/impls/MatchImpl.java#L75-L86). |
| Updates preserve identity and removal consumes the key | [Progression, failure and removal](https://github.com/la3lma/rmatch/blob/eef493402564346f2c4c3cb5f9ca6b1b73e1c453/rmatch/src/main/java/no/rmz/rmatch/impls/MatchSetImpl.java#L396-L457) update [mutable match fields](https://github.com/la3lma/rmatch/blob/eef493402564346f2c4c3cb5f9ca6b1b73e1c453/rmatch/src/main/java/no/rmz/rmatch/impls/MatchImpl.java#L150-L206). |
| Dominance queries concern live candidates | [Ordinary transitions](https://github.com/la3lma/rmatch/blob/eef493402564346f2c4c3cb5f9ca6b1b73e1c453/rmatch/src/main/java/no/rmz/rmatch/impls/MatchSetImpl.java#L356-L415) call [commitMatch](https://github.com/la3lma/rmatch/blob/eef493402564346f2c4c3cb5f9ca6b1b73e1c453/rmatch/src/main/java/no/rmz/rmatch/impls/MatchSetImpl.java#L76-L87) before removal. [finalCommit](https://github.com/la3lma/rmatch/blob/eef493402564346f2c4c3cb5f9ca6b1b73e1c453/rmatch/src/main/java/no/rmz/rmatch/impls/MatchSetImpl.java#L460-L483) skips [active or nonfinal candidates](https://github.com/la3lma/rmatch/blob/eef493402564346f2c4c3cb5f9ca6b1b73e1c453/rmatch/src/main/java/no/rmz/rmatch/interfaces/Match.java#L155-L157). |
| Operations on each key are serialized | [MultiMatcher partitions expressions](https://github.com/la3lma/rmatch/blob/eef493402564346f2c4c3cb5f9ca6b1b73e1c453/rmatch/src/main/java/no/rmz/rmatch/impls/MultiMatcher.java#L82-L146). [MatcherImpl serializes scans per engine](https://github.com/la3lma/rmatch/blob/eef493402564346f2c4c3cb5f9ca6b1b73e1c453/rmatch/src/main/java/no/rmz/rmatch/impls/MatcherImpl.java#L180-L187). |

## Limits and counterexamples

Lean verifies an abstract protocol. The correspondence assumes distinct live
key identities, successful registration and serial transitions per key.
It does not verify Java bytecode, scheduling, reentrant callbacks or exceptions
partway through a transition. Different traversals may deliver callbacks
in different orders.

The files include checked counterexamples. Bypassing the creation guard
allows two insertions. A stale internal lookup can create an empty queue
in the old map. After a drain, the owner can still remember an object that
is absent from both indexes. Changes to registration or commit order should
prompt a fresh review of these assumptions.

## Check both files

Use Lean 4.35.0 with its bundled `Init` library. No external Lean packages
or Java build are required. From the root of the repository, run the following
in a POSIX shell.

```sh
(
  set -eu
  cd docs/proofs/domination-heap
  lean --version
  out=$(mktemp -d)
  trap 'rm -f "$out"/Domination.olean* "$out"/Domination.ir*; rmdir "$out"' EXIT
  lean -j1 -o "$out/Domination.olean" Domination.lean
  LEAN_PATH="$out" lean -j1 LiveQueries.lean
)
```

Both commands should succeed. The `#print axioms` lines show the logical
dependencies of the named theorems. With this Lean release the combined
list contains only `propext`, `Quot.sound` and `Classical.choice`.

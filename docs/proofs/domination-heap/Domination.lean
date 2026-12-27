/-
  Java rmatch, 27 December 2026. Lean 4.35.0, core library only.
  One index is a particular expression and MatchSet identity. A Nat naming
  a Match denotes object identity. End positions and finality are read at
  observation time, so the proof permits arbitrary changes between steps.
-/
import Init

namespace Domination

abbrev Id := Nat

inductive Op where
  | terminal (m : Id) -- attempt lazy creation, subject to the owner's guard
  | update             -- update an existing object in place, or no change
  | discard            -- remove, fail before materialization, or clean up
  | drain              -- expression-wide commit, after observing final heads

-- The owner can still remember a materialized object after the index was cleared.
inductive Owner where
  | fresh
  | live (m : Id)
  | spent

def ownerStep : Owner → Op → Owner
  | .fresh, .terminal m => .live m
  | _, .discard => .spent
  | o, _ => o

-- Separate the MatchSet creation guard from both implementations of the index.
inductive Write where
  | add (m : Id)
  | keep
  | erase

def write : Owner → Op → Write
  | .fresh, .terminal m => .add m
  | _, .discard | _, .drain => .erase
  | _, _ => .keep

-- Permit any priority policy on an occupied queue. The proof does not
-- constrain the comparator, or even require that it be transitive.
abbrev Priority := Id → Id → Bool
def insert (beats : Priority) (m : Id) : List Id → List Id
  | [] => [m]
  | x :: xs => if beats m x then m :: x :: xs else x :: m :: xs

def oldStep (p : Priority) (q : List Id) : Write → List Id
  | .add m => insert p m q
  | .keep => q
  | .erase => []

-- The executable Java check rejects an occupied slot. We prove that
-- branch unreachable separately, before using the value after a write.
def collision (d : Option Id) : Write → Bool
  | .add _ => d.isSome
  | _ => false

def newStep (d : Option Id) : Write → Option Id
  | .add m => d.orElse (fun _ => some m)
  | .keep => d
  | .erase => none

structure Cell where
  owner : Owner
  queue : List Id
  slot : Option Id

def initial : Cell := ⟨.fresh, [], none⟩

-- In particular a drain must not let a guarded creation happen again.
inductive Good : Cell → Prop where
  | fresh : Good initial
  | live (i : Id) : Good ⟨.live i, [i], some i⟩
  | drained (i : Id) : Good ⟨.live i, [], none⟩
  | spent : Good ⟨.spent, [], none⟩

def step (p : Priority) (c : Cell) (op : Op) : Cell :=
  let w := write c.owner op
  ⟨ownerStep c.owner op, oldStep p c.queue w, newStep c.slot w⟩

theorem preserved (p : Priority) {c : Cell} (h : Good c) (op : Op) :
    Good (step p c op) := by
  cases h <;> cases op <;> first
    | exact Good.fresh
    | exact Good.spent
    | exact Good.live _
    | exact Good.drained _

theorem safeWrite {c : Cell} (h : Good c) (op : Op) :
    collision c.slot (write c.owner op) = false ∧
    (∀ i, write c.owner op = .add i → c.queue = [] ∧ c.slot = none) := by
  cases h <;> cases op <;> simp [initial, write, collision]

theorem shape {c : Cell} (h : Good c) :
    c.queue.length ≤ 1 ∧ c.queue.head? = c.slot ∧
    (∀ i, i ∈ c.queue ↔ c.slot = some i) := by
  cases h <;> simp [initial, eq_comm]

-- At stable boundaries the parent stores a key precisely when its
-- queue is nonempty. Its key-only hasMatch agrees with the new identity
-- test for an object still known to the owner, including after a drain.
theorem sameMembership {c : Cell} (h : Good c) (i : Id) (owned : c.owner = .live i) :
    c.queue ≠ [] ↔ c.slot = some i := by
  cases h <;> simp [initial] at owned
  all_goals subst i <;> simp

theorem removed {c : Cell} (h : Good c) (p : Priority) (op : Op) :
    (step p c .discard).queue = [] ∧ (step p c .discard).slot = none ∧
    (step p (step p c .discard) op).slot = none := by
  cases h <;> cases op <;> exact ⟨rfl, rfl, rfl⟩

-- The observable Java test includes a comparison fallback for a different
-- object. Only queries about the registered object are legal here.
def dominates (p : Priority) (q : List Id) (m : Id) : Bool :=
  match q with
  | [] => false
  | x :: _ => (x == m) || p x m

theorem liveQuery (p : Priority) {c : Cell} (h : Good c) (i : Id) (live : i ∈ c.queue) :
    dominates p c.queue i = (c.slot == some i) ∧ c.slot = some i := by
  cases h <;> simp [initial] at live
  subst i
  simp [dominates]

-- A family of per-key actions can update one key, drain an expression or
-- clear a whole matcher. Other keys can use Op.update. No bound on keys,
-- events, candidates or overlapping starts is imposed.
variable {K : Type}
abbrev Event (K : Type) := K → Op
def run (p : Priority) (events : List (Event K)) (k : K) : Cell :=
  events.foldl (fun c e => step p c (e k)) initial

theorem reachable (p : Priority) (events : List (Event K)) (k : K) :
    Good (run p events k) := by
  suffices aux : ∀ (xs : List (Event K)) (c : Cell), Good c →
      Good (xs.foldl (fun s e => step p s (e k)) c) from aux events initial Good.fresh
  intro xs
  induction xs with
  | nil => intro c hc; exact hc
  | cons e es ih => intro c hc; exact ih _ (preserved p hc (e k))

theorem noSecondInsertion (p : Priority) (events : List (Event K)) (k : K) (op : Op) :
    let c := run p events k
    c.queue.length ≤ 1 ∧ collision c.slot (write c.owner op) = false :=
  ⟨(shape (reachable p events k)).1, (safeWrite (reachable p events k) op).1⟩

-- Each identity can produce zero or more observable actions. The observer
-- may use the current final flag, offsets, action identity and captured text.
-- This compares both implementations for any *common* traversal order.
theorem sameCommit {A : Type} (p : Priority) (events : List (Event K))
    (keys : List K) (emit : K → Id → List A) :
    keys.flatMap (fun k => ((run p events k).queue.head?.toList).flatMap (emit k)) =
    keys.flatMap (fun k => ((run p events k).slot.toList).flatMap (emit k)) := by
  have eq : ∀ k, (run p events k).queue.head? = (run p events k).slot :=
    fun k => (shape (reachable p events k)).2.1
  simp only [eq]

-- Boundary tests. Bypassing the owner guard permits a real second insertion.
example (p : Priority) : (oldStep p [7] (.add 8)).length = 2 ∧
    collision (some 7) (.add 8) = true := by
  cases h : p 8 7 <;> simp [oldStep, insert, collision, h]

-- A stale lookup in the parent creates an empty queue entry when absent.
-- The new identity lookup leaves the map alone. This is why the proof
-- does not assert equivalence for an unrestricted internal interface.
def legacyLookup (q : Option (List Id)) : Option (List Id) :=
  some (q.getD [])
example : (legacyLookup none).isSome ≠ (none : Option Id).isSome := by decide

#print axioms preserved
#print axioms safeWrite
#print axioms shape
#print axioms sameMembership
#print axioms removed
#print axioms liveQuery
#print axioms noSecondInsertion
#print axioms sameCommit
end Domination

/-
  Extra obligation for MatchSetImpl.commitMatch.
  For a key still undergoing ordinary progression, knowing the materialized
  owner suffices. No separate hypothesis about registration is needed.
-/
import Domination

namespace Domination

def Indexed (c : Cell) : Prop :=
  ∀ i, c.owner = .live i → c.queue = [i] ∧ c.slot = some i

theorem indexedStep (p : Priority) {c : Cell} (good : Good c) (idx : Indexed c)
    (op : Op) (regular : op ≠ .drain) : Indexed (step p c op) := by
  cases good <;> cases op <;>
    simp [Indexed, initial, step, ownerStep, write, newStep, oldStep, insert] at idx regular ⊢

variable {K : Type}

-- Draining any number of other keys is permitted. The normal Java
-- progression path calls commitMatch on this key before it is drained.
theorem indexedRun (p : Priority) (events : List (Event K)) (k : K)
    (ordinary : ∀ e ∈ events, e k ≠ .drain) : Indexed (run p events k) := by
  have aux : ∀ (xs : List (Event K)) (c : Cell), Good c → Indexed c →
      (∀ e ∈ xs, e k ≠ .drain) → Indexed (xs.foldl (fun s e => step p s (e k)) c) := by
    intro xs
    induction xs with
    | nil => intro c _ idx _; exact idx
    | cons e es ih =>
      intro c good idx regular
      exact ih _ (preserved p good (e k))
        (indexedStep p good idx (e k) (regular e (by simp)))
        (fun f hf => regular f (by simp [hf]))
  exact aux events initial Good.fresh (by simp [Indexed, initial]) ordinary

theorem ownedDominates (p : Priority) (events : List (Event K)) (k : K)
    (ordinary : ∀ e ∈ events, e k ≠ .drain) (m : Id)
    (owned : (run p events k).owner = .live m) :
    (run p events k).queue = [m] ∧
    dominates p (run p events k).queue m = true ∧
    (run p events k).slot = some m := by
  obtain ⟨q, d⟩ := indexedRun p events k ordinary m owned
  exact ⟨q, by simp [q, dominates], d⟩

-- A bulk drain leaves the object in the owner but clears its index.
-- Thus dropping the ordinary-progression condition would be unsound.
example (p : Priority) (i : Id) :
    let c := step p (step p initial (.terminal i)) .drain
    c.owner = .live i ∧ c.queue = [] ∧ c.slot = none := by
  exact ⟨rfl, rfl, rfl⟩

#print axioms ownedDominates
end Domination

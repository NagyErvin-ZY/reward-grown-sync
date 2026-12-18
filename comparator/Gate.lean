/-
Gate.lean: the proofs for README.md.

Lean 4, core library only (no Mathlib). Checked with Lean 4.36.0:

    lean Gate.lean          (no output = every proof is accepted)

Sections 1 to 4 hold in every linearly ordered field `R` (the rationals, the reals, ...).
Section 5 gives examples with rational numbers.
-/

open Std Lean.Grind
open Classical

set_option linter.unusedSectionVars false

namespace Gate

section General

variable {R : Type} [Field R] [LE R] [LT R] [LawfulOrderLT R] [IsLinearOrder R] [OrderedRing R]

-- the cast `(n : R)` of a natural number into the field
attribute [local instance] Semiring.natCast

/-! ## 1. The score of one reward -/

/-- `IsScore q h x`: `q` is the score `h / (h + x)` of a loss `x ≥ 0` with the half-point `h > 0`. -/
def IsScore (q h x : R) : Prop := q * (h + x) = h

/-- The division gives that number. -/
theorem score_div (h x : R) (hh : 0 < h) (hx : 0 ≤ x) : IsScore (h / (h + x)) h x := by
  have hne : h + x ≠ 0 := by grind
  simp only [IsScore]; grind

/-- The score is above 0 and at most 1. -/
theorem score_range {q h x : R} (hq : IsScore q h x) (hh : 0 < h) (hx : 0 ≤ x) : 0 < q ∧ q ≤ 1 := by
  simp only [IsScore] at hq
  have hpos : 0 < h + x := by grind
  constructor
  · apply Classical.byContradiction
    intro hn
    have hq0 : q ≤ 0 := by grind
    have := OrderedRing.mul_nonpos_of_nonpos_of_nonneg hq0 (Preorder.le_of_lt hpos)
    grind
  · apply Classical.byContradiction
    intro hn
    have h1 : 1 < q := by grind
    have := OrderedRing.mul_lt_mul_of_pos_right h1 hpos
    grind

/-- No loss gives the score 1. -/
theorem score_zero (h : R) (hh : 0 < h) : h / (h + 0) = 1 := by
  have hne : h + 0 ≠ 0 := by grind
  grind

/-- A loss equal to the half-point gives the score 1/2. -/
theorem score_half (h : R) (hh : 0 < h) : h / (h + h) = 1 / 2 := by
  have hne : h + h ≠ 0 := by grind
  grind

/-- A larger loss gives a strictly lower score. -/
theorem score_strict {q1 q2 h x1 x2 : R} (h1 : IsScore q1 h x1) (h2 : IsScore q2 h x2)
    (hh : 0 < h) (hx : 0 ≤ x1) (hlt : x1 < x2) : q2 < q1 := by
  have r2 := (score_range h2 hh (by grind)).1
  simp only [IsScore] at h1 h2
  apply Classical.byContradiction
  intro hn
  have hle : q1 ≤ q2 := by grind
  have a : 0 < h + x1 := by grind
  have b := OrderedRing.mul_le_mul_of_nonneg_right hle (Preorder.le_of_lt a)
  have c : h + x1 < h + x2 := by grind
  have d := OrderedRing.mul_lt_mul_of_pos_left c r2
  grind

/-- The far end of the range is infinity. For each level `ε > 0` the score is at most `ε` when the
loss is large enough (`x ≥ h / ε`). The score never reaches 0 (`score_range`). -/
theorem score_far_end {q h x ε : R} (hq : IsScore q h x) (hh : 0 < h) (hx : 0 ≤ x)
    (hε : 0 < ε) (hfar : h ≤ ε * x) : q ≤ ε := by
  simp only [IsScore] at hq
  have hpos : 0 < h + x := by grind
  apply Classical.byContradiction
  intro hn
  have h1 : ε < q := by grind
  have a := OrderedRing.mul_lt_mul_of_pos_right h1 hpos
  have b := OrderedRing.mul_pos hε hh
  grind

/-- A change of unit (factor `c` on the loss and on its half-point) does not change the score. -/
theorem score_unit_free {q h x : R} (c : R) (hq : IsScore q h x) : IsScore q (c * h) (c * x) := by
  simp only [IsScore] at *
  grind

/-- A benefit `x ≥ 0` (higher is better) with the half-point `h`: its score `x / (x + h)` is 1 minus
the loss score of the same number. -/
theorem benefit_score (h x : R) (hh : 0 < h) (hx : 0 ≤ x) : x / (x + h) = 1 - h / (h + x) := by
  have h1 : x + h ≠ 0 := by grind
  have h2 : h + x ≠ 0 := by grind
  grind

/-- The score of a signed number `z = (x − ref) / h` (no natural zero, higher is better):
`(1 + z / (1 + |z|)) / 2`, written without the absolute value. -/
noncomputable def signed (z : R) : R := if 0 ≤ z then 1 - (1 / (1 + z)) / 2 else (1 / (1 - z)) / 2

theorem signed_nonneg (z : R) (hz : 0 ≤ z) : signed z = (1 + z / (1 + z)) / 2 := by
  have hne : 1 + z ≠ 0 := by grind
  simp only [signed, hz, ↓reduceIte]; grind

theorem signed_neg (z : R) (hz : z < 0) : signed z = (1 + z / (1 - z)) / 2 := by
  have hne : 1 - z ≠ 0 := by grind
  have hn : ¬ 0 ≤ z := by grind
  simp only [signed, hn, ↓reduceIte]; grind

/-- `1 / (1 + t)` for `t ≥ 0`: in the range, strictly below 1 for `t > 0`, strictly falling. -/
theorem unit_score (t : R) (ht : 0 ≤ t) :
    0 < 1 / (1 + t) ∧ 1 / (1 + t) ≤ 1 ∧ (0 < t → 1 / (1 + t) < 1) := by
  have one : (0 : R) < 1 := by grind
  have s := score_div (1 : R) t one ht
  have r := score_range s one ht
  refine ⟨r.1, r.2, ?_⟩
  intro hpos
  have s0 := score_div (1 : R) 0 one (by grind)
  have lt := score_strict s0 s one (by grind) hpos
  have e : (1 : R) / (1 + 0) = 1 := by grind
  grind

theorem unit_score_strict (s t : R) (hs : 0 ≤ s) (hst : s < t) : 1 / (1 + t) < 1 / (1 + s) := by
  have one : (0 : R) < 1 := by grind
  exact score_strict (score_div 1 s one hs) (score_div 1 t one (by grind)) one hs hst

/-- The signed score is strictly between 0 and 1. -/
theorem signed_range (z : R) : 0 < signed z ∧ signed z < 1 := by
  by_cases hz : 0 ≤ z
  · have u := unit_score z hz
    simp only [signed, hz, ↓reduceIte]
    constructor <;> grind
  · have u := unit_score (-z) (by grind)
    have e : (1 : R) - z = 1 + -z := by grind
    simp only [signed, hz, e, ↓reduceIte]
    constructor <;> grind

/-- The reference value itself gets the score 1/2. -/
theorem signed_zero : signed (0 : R) = 1 / 2 := by
  have hz : (0 : R) ≤ 0 := by grind
  simp only [signed, hz, ↓reduceIte]; grind

/-- The signed score is strictly increasing. -/
theorem signed_strict (x y : R) (hxy : x < y) : signed x < signed y := by
  by_cases hx : 0 ≤ x
  · have hy : 0 ≤ y := by grind
    have lt := unit_score_strict x y hx hxy
    simp only [signed, hx, hy, ↓reduceIte]
    grind
  · by_cases hy : 0 ≤ y
    · have ux := (unit_score (-x) (by grind)).2.2 (by grind)
      have uy := (unit_score y hy).2.1
      have e : (1 : R) - x = 1 + -x := by grind
      simp only [signed, hx, hy, e, ↓reduceIte]
      grind
    · have lt := unit_score_strict (-y) (-x) (by grind) (by grind)
      have ex : (1 : R) - x = 1 + -x := by grind
      have ey : (1 : R) - y = 1 + -y := by grind
      simp only [signed, hx, hy, ex, ey, ↓reduceIte]
      grind

/-! ## 2. One value for each program: paths, cycles, termination -/

/-- The gain of a step from `old` to `new` under a value `V` (higher is better).
For the comparator, `V = ln S`. -/
def gain {X : Type} (V : X → R) (old new : X) : R := V new - V old

/-- The gains of two steps add up to the gain of the direct step. -/
theorem gain_path {X : Type} (V : X → R) (a b c : X) : gain V a b + gain V b c = gain V a c := by
  simp only [gain]; grind

/-- The sum of the gains along a branch of programs that starts at `x`. -/
def pathGain {X : Type} (V : X → R) : X → List X → R
  | _, [] => 0
  | x, y :: ys => gain V x y + pathGain V y ys

/-- The last program of the branch. -/
def endOf {X : Type} : X → List X → X
  | x, [] => x
  | _, y :: ys => endOf y ys

/-- The gains of all steps of a branch (also of steps that made the program worse) add up to the
gain of its end over its start. An audit of the end is an audit of the branch. -/
theorem branch_gain {X : Type} (V : X → R) (x : X) (ys : List X) :
    pathGain V x ys = gain V x (endOf x ys) := by
  induction ys generalizing x with
  | nil => simp only [pathGain, endOf, gain]; grind
  | cons y ys ih => simp only [pathGain, endOf, ih, gain]; grind

/-- `budget τ n = n · τ`. -/
def budget (τ : R) : Nat → R
  | 0 => 0
  | n + 1 => budget τ n + τ

theorem budget_eq (τ : R) (n : Nat) : budget τ n = (n : R) * τ := by
  induction n with
  | zero => simp only [budget]; grind
  | succ n ih => simp only [budget, ih]; grind

theorem budget_pos {τ : R} (hτ : 0 < τ) (n : Nat) : 0 < budget τ (n + 1) := by
  induction n with
  | zero => simp only [budget]; grind
  | succ n ih => simp only [budget] at *; grind

/-- `Accepted V τ x n y`: the loop went from `x` to `y` in `n` accepted steps, each with a gain of
at least `τ`. -/
inductive Accepted {X : Type} (V : X → R) (τ : R) : X → Nat → X → Prop
  | start (x : X) : Accepted V τ x 0 x
  | step {x y z : X} {n : Nat} : Accepted V τ x n y → τ ≤ gain V y z → Accepted V τ x (n + 1) z

theorem total_gain {X : Type} {V : X → R} {τ : R} {x y : X} {n : Nat}
    (h : Accepted V τ x n y) : budget τ n ≤ gain V x y := by
  induction h with
  | start => simp only [budget, gain]; grind
  | step _ hstep ih => simp only [budget, gain] at *; grind

/-- No cycle: after one or more accepted steps the program is strictly better than the start. -/
theorem no_cycle {X : Type} {V : X → R} {τ : R} {x y : X} {n : Nat}
    (h : Accepted V τ x (n + 1) y) (hτ : 0 < τ) : V x < V y := by
  have h1 := total_gain h
  have h2 := budget_pos hτ n
  simp only [gain] at h1; grind

/-- Termination: if the value cannot exceed `U`, then `n · τ ≤ U − V(start)`.
For `V = ln S` and scores in (0, 1], `U = 0`. -/
theorem accepted_bound {X : Type} {V : X → R} {τ : R} {x y : X} {n : Nat}
    (h : Accepted V τ x n y) (U : R) (hU : V y ≤ U) : (n : R) * τ ≤ U - V x := by
  have h1 := total_gain h
  rw [budget_eq] at h1
  simp only [gain] at h1; grind

/-! ## 3. The weighted sum `ln S = Σ w_k · ln q_k` -/

/-- `phi ws c = Σ_k ws[k] · c k`. A program is its vector `c k = ln q_k`; the first `ws.length`
entries count. -/
def phi : List R → (Nat → R) → R
  | [], _ => 0
  | w :: ws, c => w * c 0 + phi ws (fun i => c (i + 1))

theorem phi_mono (ws : List R) (hw : ∀ w ∈ ws, 0 ≤ w) (a b : Nat → R)
    (h : ∀ i, i < ws.length → a i ≤ b i) : phi ws a ≤ phi ws b := by
  induction ws generalizing a b with
  | nil => simp only [phi]; grind
  | cons w ws ih =>
    have h0 : a 0 ≤ b 0 := h 0 (by simp)
    have hw0 : 0 ≤ w := hw w (by simp)
    have hm := OrderedRing.mul_le_mul_of_nonneg_left h0 hw0
    have ht := ih (fun w' hw' => hw w' (by simp [hw'])) (fun i => a (i + 1)) (fun i => b (i + 1))
      (fun i hi => h (i + 1) (by simp; omega))
    simp only [phi]; grind

/-- Pareto: if no score falls and one score rises, the comparator says "better". -/
theorem pareto (ws : List R) (hw : ∀ w ∈ ws, 0 < w) (old new : Nat → R)
    (h : ∀ i, i < ws.length → old i ≤ new i) (j : Nat) (hj : j < ws.length) (hlt : old j < new j) :
    phi ws old < phi ws new := by
  induction ws generalizing old new j with
  | nil => simp at hj
  | cons w ws ih =>
    have hw0 : 0 < w := hw w (by simp)
    have hws : ∀ w' ∈ ws, 0 < w' := fun w' hw' => hw w' (by simp [hw'])
    have htail : ∀ i, i < ws.length → old (i + 1) ≤ new (i + 1) :=
      fun i hi => h (i + 1) (by simp; omega)
    cases j with
    | zero =>
      have hm := OrderedRing.mul_lt_mul_of_pos_left hlt hw0
      have ht := phi_mono ws (fun w' hw' => Preorder.le_of_lt (hws w' hw'))
        (fun i => old (i + 1)) (fun i => new (i + 1)) htail
      simp only [phi]; grind
    | succ j =>
      have h0 : old 0 ≤ new 0 := h 0 (by simp)
      have hm := OrderedRing.mul_le_mul_of_nonneg_left h0 (Preorder.le_of_lt hw0)
      have ht := ih hws (fun i => old (i + 1)) (fun i => new (i + 1)) htail j
        (by simp at hj; omega) hlt
      simp only [phi]; grind

/-- The point at the fraction `t` of the way from `x` to `y`. -/
def mix (t : R) (x y : Nat → R) : Nat → R := fun i => (1 - t) * x i + t * y i

theorem phi_mix (ws : List R) (t : R) (x y : Nat → R) :
    phi ws (mix t x y) = (1 - t) * phi ws x + t * phi ws y := by
  induction ws generalizing x y with
  | nil => simp only [phi]; grind
  | cons w ws ih =>
    have shift : (fun i => mix t x y (i + 1)) = mix t (fun i => x (i + 1)) (fun i => y (i + 1)) := rfl
    simp only [phi]
    rw [shift, ih]
    simp only [mix]; grind

/-- No local optimum on a convex set. Let `S` be the set of reachable vectors `(ln q_k)` and let it
be convex. If `y` is better than `x`, then each point on the way from `x` to `y` is reachable and
better than `x`, also the points very near to `x`. -/
theorem no_local_optimum (ws : List R) (S : (Nat → R) → Prop)
    (convex : ∀ t x y, 0 ≤ t → t ≤ 1 → S x → S y → S (mix t x y))
    (x y : Nat → R) (hx : S x) (hy : S y) (better : phi ws x < phi ws y)
    (t : R) (ht0 : 0 < t) (ht1 : t ≤ 1) :
    S (mix t x y) ∧ phi ws x < phi ws (mix t x y) := by
  refine ⟨convex t x y (Preorder.le_of_lt ht0) ht1 hx hy, ?_⟩
  rw [phi_mix]
  have := OrderedRing.mul_lt_mul_of_pos_left better ht0
  grind

/-! ## 4. Why a product, and not a mean -/

/-- If `Q·P = Q'·P'` with `Q'` and `P` positive, then `Q < Q'` exactly when `P' < P`. -/
theorem inverse_order {Q Q' P P' : R} (hQ' : 0 < Q') (hP : 0 < P)
    (h : Q * P = Q' * P') : Q < Q' ↔ P' < P := by
  constructor
  · intro hlt
    apply Classical.byContradiction
    intro hn
    have hle : P ≤ P' := by grind
    have a := OrderedRing.mul_lt_mul_of_pos_right hlt hP
    have b := OrderedRing.mul_le_mul_of_nonneg_left hle (Preorder.le_of_lt hQ')
    grind
  · intro hlt
    apply Classical.byContradiction
    intro hn
    have hle : Q' ≤ Q := by grind
    have a := OrderedRing.mul_lt_mul_of_pos_left hlt hQ'
    have b := OrderedRing.mul_le_mul_of_nonneg_right hle (Preorder.le_of_lt hP)
    grind

/-- For two losses with equal weights: the product of the scores rises exactly when the product of
(half-point + loss) falls. The comparator on losses needs no division and no logarithm. -/
theorem product_rule {q1 q2 q1' q2' h1 h2 x1 x2 x1' x2' : R}
    (s1 : IsScore q1 h1 x1) (s2 : IsScore q2 h2 x2) (s1' : IsScore q1' h1 x1') (s2' : IsScore q2' h2 x2')
    (hh1 : 0 < h1) (hh2 : 0 < h2) (hx1 : 0 ≤ x1) (hx2 : 0 ≤ x2) (hx1' : 0 ≤ x1') (hx2' : 0 ≤ x2') :
    q1 * q2 < q1' * q2' ↔ (h1 + x1') * (h2 + x2') < (h1 + x1) * (h2 + x2) := by
  have p1' := (score_range s1' hh1 hx1').1
  have p2' := (score_range s2' hh2 hx2').1
  have hA : 0 < (h1 + x1) * (h2 + x2) := OrderedRing.mul_pos (by grind) (by grind)
  simp only [IsScore] at s1 s2 s1' s2'
  have e : (q1 * q2) * ((h1 + x1) * (h2 + x2)) = (q1' * q2') * ((h1 + x1') * (h2 + x2')) := by
    have l : (q1 * q2) * ((h1 + x1) * (h2 + x2)) = (q1 * (h1 + x1)) * (q2 * (h2 + x2)) := by grind
    have r : (q1' * q2') * ((h1 + x1') * (h2 + x2')) = (q1' * (h1 + x1')) * (q2' * (h2 + x2')) := by grind
    rw [l, r, s1, s2, s1', s2']
  exact inverse_order (OrderedRing.mul_pos p1' p2') hA e

/-- The verdict of the product does not change when each score is multiplied by its own positive
constant (another unit, another normalisation). -/
theorem scale_free (a1 a2 b1 b2 c1 c2 : R) (h1 : 0 < c1) (h2 : 0 < c2) :
    (c1 * a1) * (c2 * a2) < (c1 * b1) * (c2 * b2) ↔ a1 * a2 < b1 * b2 := by
  have hc : 0 < c1 * c2 := OrderedRing.mul_pos h1 h2
  constructor
  · intro h
    apply Classical.byContradiction
    intro hn
    have hle : b1 * b2 ≤ a1 * a2 := by grind
    have := OrderedRing.mul_le_mul_of_nonneg_left hle (Preorder.le_of_lt hc)
    grind
  · intro h
    have := OrderedRing.mul_lt_mul_of_pos_left h hc
    grind

/-- The logarithm is forced. Let `s old new` be ANY step score on a type with a multiplication and
a unit `e`. If `s` is additive along paths and does not change when both arguments are multiplied
by the same factor, then `s old new = G new − G old` with `G (a·b) = G a + G b`. -/
theorem log_forced {M : Type} [Mul M] (e : M) (s : M → M → R)
    (unit_left : ∀ a, e * a = a)
    (path : ∀ a b c, s a b + s b c = s a c)
    (scale : ∀ a b c, s (a * c) (b * c) = s a b) :
    (∀ a b, s a b = s e b - s e a) ∧ (∀ a b, s e (a * b) = s e a + s e b) := by
  constructor
  · intro a b
    have := path e a b; grind
  · intro a b
    have h1 := path e b (a * b)
    have h2 := scale e a b
    rw [unit_left] at h2
    grind

/-- A product of scores is never above one of its factors: no gain on the other rewards can lift
the total above the score of one reward. -/
theorem product_le_factor {q1 q2 : R} (h1 : 0 < q1) (h2 : 0 < q2) (h2' : q2 ≤ 1) :
    0 < q1 * q2 ∧ q1 * q2 ≤ q1 := by
  have a := OrderedRing.mul_pos h1 h2
  have b := OrderedRing.mul_le_mul_of_nonneg_left h2' (Preorder.le_of_lt h1)
  refine ⟨a, by grind⟩

/-- In a MEAN of scores a reward can never cost more than its own share `w·q`, however bad it
gets (`q' ≥ 0` is its new score). -/
theorem mean_price_cap (w q q' : R) (hw : 0 ≤ w) (h0 : 0 ≤ q') : w * q - w * q' ≤ w * q := by
  have := OrderedRing.mul_nonneg hw h0
  grind

/-- In a PRODUCT of scores there is no such cap: whatever factor `c ≥ 1` the other reward gains,
the score `q / (2c)` of this reward makes the total fall. -/
theorem product_no_price_cap (q r c : R) (hq : 0 < q) (hr : 0 < r) (hc : 1 ≤ c) :
    (q / (2 * c)) * (c * r) < q * r := by
  have hc1 : c ≠ 0 := by grind
  have hc2 : 2 * c ≠ 0 := by grind
  have hqr := OrderedRing.mul_pos hq hr
  have e : (q / (2 * c)) * (c * r) = (q * r) / 2 := by grind
  rw [e]
  grind

end General

/-! ## 5. Examples with rational numbers -/

/-- God classes with the half-point 2: the counts 0, 1, 2 and 6 give the scores 1, 2/3, 1/2, 1/4. -/
theorem god_class_example :
    (2 : Rat) / (2 + 0) = 1 ∧ (2 : Rat) / (2 + 1) = 2 / 3 ∧ (2 : Rat) / (2 + 2) = 1 / 2 ∧
    (2 : Rat) / (2 + 6) = 1 / 4 := by
  refine ⟨by grind, by grind, by grind, by grind⟩

/-- The mean of two scores. -/
def mean2 (a b : Rat) : Rat := (a + b) / 2

/-- The mean accepts a collapse: score 1 goes from 1/10 to 1/1000 and score 2 from 1/2 to 62/100.
The mean rises; the product falls. -/
theorem mean_accepts_collapse :
    mean2 (1 / 10) (1 / 2) < mean2 (1 / 1000) (62 / 100) ∧
    (1 / 1000 : Rat) * (62 / 100) < (1 / 10) * (1 / 2) := by
  simp only [mean2]; constructor <;> grind

/-- The product accepts a repair that the mean refuses: the worst score doubles (1/100 → 2/100)
and the best one pays 2 points (90/100 → 88/100). -/
theorem product_accepts_repair :
    (1 / 100 : Rat) * (9 / 10) < (2 / 100) * (88 / 100) ∧
    mean2 (2 / 100) (88 / 100) < mean2 (1 / 100) (9 / 10) := by
  simp only [mean2]; constructor <;> grind

end Gate

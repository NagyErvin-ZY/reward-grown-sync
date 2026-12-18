# A comparator for improvement loops with many rewards

A keep-or-remove loop keeps a change to a program only if a comparator says that the new program is
better. The program is measured by $K$ rewards with different units, directions and ranges; some have
no upper limit, some have no natural zero, some are noisy. This note defines the comparator of
[`gate.py`](gate.py) (20 lines), states what is proved about it ([`Gate.lean`](Gate.lean), Lean 4 core,
no Mathlib) and states what is assumed.

## 1. Definition

**Score.** Reward $k$ has a measured value $x_k$, a declared half-point $h_k$ and a weight $w_k > 0$.

| kind | domain | score $q$ |
|---|---|---|
| loss (lower is better) | $x \ge 0$ | $h / (h + x)$ |
| benefit (higher is better) | $x \ge 0$ | $x / (x + h) = 1 - h / (h + x)$ |
| signed (no natural zero) | $x \in \mathbb{R}$ | $\tfrac12 \left(1 + \dfrac{z}{1 + \lvert z \rvert}\right)$, $z = (x - \mathrm{ref}) / h$ |

The half-point is the value with the score $\tfrac12$. No maximum is declared: for a count,
$x \to \infty$ gives $q \to 0$.

**Total.** $S = \prod_k q_k^{\,w_k}$ and $V = \ln S = \sum_k w_k \ln q_k \le 0$.

**Comparator.** Hard checks (deterministic, pass or fail) come first: with fewer failing checks the new
program is better, with more it is not. With the same number,

$$\text{new is better} \iff \mathrm{gain} = V(\text{new}) - V(\text{old}) = \sum_k w_k \ln \frac{q_k^{\text{new}}}{q_k^{\text{old}}} > 0 .$$

**Noise.** Old and new are measured as one back-to-back pair. Let $\sigma_k$ be the standard deviation
of $\Delta \ln q_k$ in one pair ($\sigma_k = 0$ for an exact reward).

* *Step rule.* Term $k$ counts only if $\lvert \Delta \ln q_k \rvert > z\,\sigma_k$, with
  $z = \max\bigl(2, \sqrt{2 \ln K_{\text{noisy}}}\bigr)$.
* *Audit.* Accepted steps make a branch. The protected champion moves only after a comparison of the
  end of the branch with the champion from $n$ pairs, with all rewards and no band:
  $T = \tfrac1n \sum_j \mathrm{gain}_j$, $\mathrm{se} = \sqrt{\sum_k w_k^2 \sigma_k^2 / n}$.
  Promote if $T > z_a\,\mathrm{se}$, roll back if $T < -z_a\,\mathrm{se}$, else continue ($z_a = 3$).

## 2. Results (machine-checked)

All statements hold in every linearly ordered field $R$. The numeric examples are over $\mathbb{Q}$.

### 2.1 The score of one reward

Let $q = h / (h + x)$ with $h > 0$, $x \ge 0$.

* `score_range`, `score_zero`, `score_half`: $0 < q \le 1$, $q(0) = 1$, $q(h) = \tfrac12$.
* `score_strict`: $x_1 < x_2 \Rightarrow q(x_2) < q(x_1)$.
* `score_far_end`: for each $\varepsilon > 0$, $x \ge h/\varepsilon \Rightarrow q \le \varepsilon$. The value 0 is not reached.
* `score_unit_free`: $q$ does not change under $(x, h) \mapsto (c\,x, c\,h)$.
* `benefit_score`: $x / (x + h) = 1 - h / (h + x)$.
* `signed_range`, `signed_strict`, `signed_zero`: the signed score is strictly increasing in $z$, lies in
  $(0, 1)$ and is $\tfrac12$ at the reference.

```lean
def IsScore (q h x : R) : Prop := q * (h + x) = h          -- q = h / (h + x)

theorem score_range   (hq : IsScore q h x) (hh : 0 < h) (hx : 0 ≤ x) : 0 < q ∧ q ≤ 1
theorem score_strict  (h1 : IsScore q1 h x1) (h2 : IsScore q2 h x2)
                      (hh : 0 < h) (hx : 0 ≤ x1) (hlt : x1 < x2) : q2 < q1
theorem score_far_end (hq : IsScore q h x) (hh : 0 < h) (hx : 0 ≤ x)
                      (hε : 0 < ε) (hfar : h ≤ ε * x) : q ≤ ε
```

### 2.2 One value for each program

Let $V : X \to R$ be any function and $\mathrm{gain}(a, b) = V(b) - V(a)$.

* `gain_path`: $\mathrm{gain}(a,b) + \mathrm{gain}(b,c) = \mathrm{gain}(a,c)$.
* `branch_gain`: along each finite path the step gains add up to the gain of the end over the start.
  Thus an audit of the end of a branch is an audit of the branch, and steps in a branch can go
  through worse programs.
* `no_cycle`: after $n \ge 1$ accepted steps with gains $\ge \tau > 0$, $V(\text{end}) > V(\text{start})$.
* `accepted_bound`: if $V \le U$, then $n\,\tau \le U - V(\text{start})$. Here $U = 0$, so there are
  at most $-\ln S_0 / \tau$ accepted steps.
* `pareto`: with $w_k > 0$, if no $\ln q_k$ falls and one rises, then $V$ rises.

```lean
theorem branch_gain (V : X → R) (x : X) (ys : List X) :
    pathGain V x ys = gain V x (endOf x ys)
theorem accepted_bound (h : Accepted V τ x n y) (U : R) (hU : V y ≤ U) :
    (n : R) * τ ≤ U - V x
```

### 2.3 Why a product

* `scale_free`: the verdict $\prod_k q'_k > \prod_k q_k$ does not change under $q_k \mapsto c_k q_k$,
  $c_k > 0$ (two factors).
* `log_forced`: conversely, a step score that is additive along paths and does not change under a
  common factor is $G(\text{new}) - G(\text{old})$ with $G(ab) = G(a) + G(b)$.
* `product_rule`: for two losses, $q'_1 q'_2 > q_1 q_2 \iff (h_1 + x'_1)(h_2 + x'_2) < (h_1 + x_1)(h_2 + x_2)$.
* `product_le_factor`: $q_1 q_2 \le q_1$. No gain on other rewards lifts the total above one score.
* `mean_price_cap`: in a weighted mean, the move of a score from $q$ to any $q' \ge 0$ costs at most $w\,q$.
* `product_no_price_cap`: in the product there is no such limit. For each factor $c \ge 1$ that another
  score gains, the level $q / (2c)$ makes the total fall.
* `mean_accepts_collapse`: $(\tfrac1{10}, \tfrac12) \to (\tfrac1{1000}, \tfrac{62}{100})$ raises the mean and lowers the product.
* `product_accepts_repair`: $(\tfrac1{100}, \tfrac{90}{100}) \to (\tfrac2{100}, \tfrac{88}{100})$ raises the product and lowers the mean.

```lean
theorem log_forced {M : Type} [Mul M] (e : M) (s : M → M → R)
    (unit_left : ∀ a, e * a = a)
    (path  : ∀ a b c, s a b + s b c = s a c)
    (scale : ∀ a b c, s (a * c) (b * c) = s a b) :
    (∀ a b, s a b = s e b - s e a) ∧ (∀ a b, s e (a * b) = s e a + s e b)

theorem product_no_price_cap (q r c : R) (hq : 0 < q) (hr : 0 < r) (hc : 1 ≤ c) :
    (q / (2 * c)) * (c * r) < q * r
```

### 2.4 Greedy search

`no_local_optimum`: let $C \subset R^K$ be the set of reachable vectors $(\ln q_k)$. If $C$ is convex
and $V(y) > V(x)$ for $x, y \in C$, then each point $(1 - t)\,x + t\,y$, $0 < t \le 1$, is in $C$ and
better than $x$. The comparator adds no local optimum of its own. A local optimum can come only from a
set $C$ that is not convex; then the search must use branches (2.2).

## 3. Assumptions (not machine-checked)

1. **Audit.** In a pair, $\Delta \ln q_k$ has the true difference as its mean and a known standard
   deviation $\sigma_k$; the noise is approximately normal and independent between rewards and between
   pairs. Then a branch with a true gain $\le 0$ is promoted with a probability of at most
   $1 - \Phi(z_a)$ (0.13 % for $z_a = 3$), and the same limit holds for a wrong roll back.
2. **Step rule.** It is not a test of the full gain. A loss of a noisy reward inside its band is not
   seen, so a step can be accepted with a negative true gain. For noisy rewards, `no_cycle` and
   `accepted_bound` hold for the champion (up to the error rate of the audit), not for single steps.
3. **Band width.** $z$ is a heuristic: the level that the largest of $K$ standard normal noise terms
   exceeds rarely.
4. **Preferences.** Half-points and weights are declared, not derived. $h_k$ says where reward $k$ is
   "half as good". The weights set the exchange rate: a gain of 1 % in $q_k$ pays for a loss of
   $w_k / w_j$ % in $q_j$.
5. **Saturation.** Far on the good side of the half-point the score is near 1 and more improvement
   counts little. A reward that must never saturate needs $\ln x$ directly; it is then not a score
   in $(0, 1)$.
6. **Uniqueness.** On the positive reals the monotone solutions of $G(ab) = G(a) + G(b)$ are $c \ln$
   (Cauchy). This is classical and not in the Lean file.

## 4. Files

| file | content | run |
|---|---|---|
| [`gate.py`](gate.py) | `score`, `gain`, `better` (20 lines) and `audit` (5 lines); standard library only | import it |
| [`sim.py`](sim.py) | a mocked loop: agent, paired measurement, comparator, keep or remove, audit | `python sim.py [seed]` |
| [`Gate.lean`](Gate.lean) | 36 theorems | `lean Gate.lean` (Lean 4.36.0; no output = accepted) |

## 5. Related work

The construction "map each response to $[0, 1]$, then take the geometric mean" is the desirability
approach of Derringer and Suich, *Simultaneous Optimization of Several Response Variables*, Journal of
Quality Technology 12 (1980) 214–219; see the
[NIST handbook](https://itl.nist.gov/div898/handbook/pri/section5/pri5322.htm). The maps used here have
one parameter and no upper limit of the measured value.

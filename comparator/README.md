# A comparator for improvement loops with many rewards

A keep-or-remove loop keeps a change to a program only if a comparator says that the new program is
better. The program is measured by $K$ rewards with different units, directions and ranges; some have
no upper limit, some have no natural zero, some are noisy. This note defines the comparator of
[`gate.py`](gate.py) (19 lines) and gives the reasons for its form. The proofs are one to three lines
each and are given in place.

## 1. Definition

**Cost.** Reward $k$ has a measured value $x_k$ and a weight $w_k > 0$. Each reward goes on one log
scale, where lower is better:

| kind | domain | cost $c(x)$ | number to declare |
|---|---|---|---|
| loss that is never 0 (a time, a size) | $x > 0$ | $\ln x$ | none |
| loss that is a count | $x \in \{0, 1, 2, \dots\}$ | $\ln(1 + x)$ | none |
| benefit (higher is better) | $x > 0$ | $-\ln x$ | none |
| signed (no natural zero) | $x \in \mathbb{R}$ | $-x / s$ | the step $s$ |

In the code the first three rows are $\pm\ln(u + x)$ with a unit $u$: $u = 0$ for a quantity that is
never 0, $u = 1$ for a count.

**Total.** $\Phi = \sum_k w_k\, c_k(x_k)$.

**Comparator.** Hard checks (deterministic, pass or fail) come first: with fewer failing checks the new
program is better, with more it is not. With the same number,

$$\text{new is better} \iff \mathrm{gain} = \Phi(\text{old}) - \Phi(\text{new}) > 0 .$$

For losses this is $\sum_k w_k \ln \dfrac{u_k + x_k^{\text{old}}}{u_k + x_k^{\text{new}}} > 0$, or
$\prod_k (u_k + x_k^{\text{new}})^{w_k} < \prod_k (u_k + x_k^{\text{old}})^{w_k}$: the weighted product
of the losses must fall.

**Noise.** Old and new are measured as one back-to-back pair. Let $\sigma_k$ be the standard deviation
of the change of $c_k$ in one pair ($\sigma_k = 0$ for an exact reward).

* *Step rule.* Term $k$ counts only if $\lvert \Delta c_k \rvert > z\,\sigma_k$, with
  $z = \max\bigl(2, \sqrt{2 \ln K_{\text{noisy}}}\bigr)$.
* *Audit.* Accepted steps make a branch. The protected champion moves only after a comparison of the
  end of the branch with the champion from $n$ pairs, with all rewards and no band:
  $T = \tfrac1n \sum_j \mathrm{gain}_j$, $\mathrm{se} = \sqrt{\sum_k w_k^2 \sigma_k^2 / n}$.
  Promote if $T > z_a\,\mathrm{se}$, roll back if $T < -z_a\,\mathrm{se}$, else continue ($z_a = 3$).

## 2. Why this form

**2.1 A quantity with a free unit must enter as a logarithm.** Let $s(a, b)$ be the gain of one reward
that goes from $a > 0$ to $b > 0$. Require

1. path additivity: $s(a, b) + s(b, c) = s(a, c)$;
2. no effect of the unit: $s(ta, tb) = s(a, b)$ for $t > 0$.

Put $G(a) = s(1, a)$. By (1), $s(a, b) = G(b) - G(a)$. By (1) and (2),
$G(ab) = s(1, b) + s(b, ab) = G(b) + s(1, a) = G(a) + G(b)$. The monotone solutions of
$G(ab) = G(a) + G(b)$ are $G = c \ln$ (Cauchy). So $s(a, b) = c\,\ln(b / a)$: no scale, no reference
value and no range is declared, and only the ratio counts.

**2.2 A count.** A count has a zero and a unit of its own (one item), so (2) does not apply and
$\ln 0$ does not exist. $\ln(1 + x)$ is finite at 0 and agrees with 2.1 for large counts. The count
needs no midpoint and no upper limit. This is a convention with one consequence: the step from 1 to 0
is worth $\ln 2$, the same as a loss that halves.

**2.3 A number with no natural zero** (an exponent, a difference) has no unit of its own. One step $s$
must be declared; it says which change is worth as much as a factor $e$ of a loss.

**2.4 Weights** are preferences. A gain of 1 % in reward $k$ pays for a loss of $w_k / w_j$ % in
reward $j$, at each level of both rewards.

## 3. Properties

Let $\mathrm{gain}(a, b) = \Phi(a) - \Phi(b)$.

1. **Paths.** $\mathrm{gain}(a,b) + \mathrm{gain}(b,c) = \mathrm{gain}(a,c)$, because $\Phi(b)$ cancels.
   Along each finite path the step gains add up to the gain of the end over the start. Thus an audit
   of the end of a branch is an audit of the branch, and steps in a branch can go through worse programs.
2. **No cycle.** $n \ge 1$ accepted exact steps with gains $\ge \tau > 0$ give
   $\Phi(\text{end}) \le \Phi(\text{start}) - n\tau$. No program comes back. If $\Phi \ge L$ on the
   programs that pass the checks, there are at most $(\Phi_0 - L) / \tau$ accepted steps.
3. **Monotone.** If no reward gets worse and one gets better, the gain is positive, because each
   $c_k$ is strictly monotone and $w_k > 0$.
4. **No reward is cheap to destroy.** $c(x) = \ln(u + x) \to \infty$ as $x \to \infty$, and a loss that
   doubles costs $w \ln 2$ at each level. (In a mean of bounded scores the price of a reward is limited
   by its present score, so a reward that is bad already can get much worse almost for free.)
5. **No local optimum from the comparator.** $\Phi$ is linear in the costs $c_k$. If the set $C$ of
   reachable cost vectors is convex and $\Phi(y) < \Phi(x)$, then
   $\Phi\bigl((1 - t)x + t y\bigr) = \Phi(x) - t\,(\Phi(x) - \Phi(y)) < \Phi(x)$ for $0 < t \le 1$:
   better programs exist at each small distance from $x$. A local optimum can come only from a set $C$
   that is not convex; then the search must use branches (property 1).

## 4. Noise: what is assumed

1. **Audit.** In a pair, the change of $c_k$ is the true change plus noise; the noise is independent
   between rewards and between pairs, has a known standard deviation $\sigma_k$ and is approximately
   normal. Then $T$ is normal with the true gain as its mean and the standard deviation $\mathrm{se}$,
   so a branch with a true gain $\le 0$ is promoted with a probability of at most $1 - \Phi_N(z_a)$
   (0.13 % for $z_a = 3$; $\Phi_N$ is the normal distribution function). The same limit holds for a
   wrong roll back.
2. **Step rule.** It is not a test of the full gain. A loss of a noisy reward inside its band is not
   seen, so a step can be accepted with a negative true gain. For noisy rewards, property 2 holds for
   the champion (up to the error rate of the audit), not for single steps.
3. **Band width.** $z$ is a heuristic: the level that the largest of $K$ standard normal noise terms
   exceeds rarely.

## 5. Files

| file | content | run |
|---|---|---|
| [`gate.py`](gate.py) | `cost`, `gain`, `better` (19 lines) and `audit` (5 lines); standard library only | import it |
| [`sim.py`](sim.py) | a mocked loop: agent, paired measurement, comparator, keep or remove, audit | `python sim.py [seed]` |

## 6. Related work

A sum of weighted log ratios is the logarithm of a weighted geometric mean of improvement ratios. The
geometric mean is the standard summary of normalized benchmark results because it does not depend on
the reference: Fleming and Wallace, *How not to lie with statistics: the correct way to summarize
benchmark results*, Communications of the ACM 29 (1986) 218–221.

# A comparator for improvement loops with many rewards

A keep-or-remove loop keeps a change to a program only if a comparator says that the new program is
better. The program is measured by $K$ rewards with different units, directions and ranges; some have
no upper limit, some have no natural zero, some are noisy. This note defines the comparator of
[`gate.py`](gate.py) and gives the reasons for its form. Each proof is one to three lines and is given
in place.

## 1. Definition

**Cost.** Reward $k$ has a measured value $x_k$, a direction $d_k$ ($+1$: higher is better, $-1$: lower
is better) and a weight $w_k > 0$. There are two scales:

| scale | domain | cost $c(x)$ | what counts the same |
|---|---|---|---|
| ratio | $x > 0$ | $-d \ln x$ | each percent (a time, a size, a throughput) |
| linear | $x \in \mathbb{R}$ | $-d\,x$ | each unit (a counter, a number with no natural zero) |

No midpoint, no reference value and no upper limit is declared for any reward.

**Total.** $\Phi = \sum_k w_k\, c_k(x_k)$.

**Comparator.** Hard checks (deterministic, pass or fail) come first: with fewer failing checks the new
program is better, with more it is not. A requirement "this must be 0" is a hard check, not a reward.
With the same number of failing checks,

$$\text{new is better} \iff \mathrm{gain} = \Phi(\text{old}) - \Phi(\text{new})
 = \sum_{\text{ratio}} w_k d_k \ln \frac{x_k^{\text{new}}}{x_k^{\text{old}}}
 + \sum_{\text{linear}} w_k d_k \bigl(x_k^{\text{new}} - x_k^{\text{old}}\bigr) > 0 .$$

## 2. Why this form

Let $s(a, b)$ be the gain of one reward that goes from $a$ to $b$, and require path additivity:
$s(a, b) + s(b, c) = s(a, c)$.

**2.1 Ratio scale.** If the unit of the reward is free, require also $s(ta, tb) = s(a, b)$ for $t > 0$.
Put $G(a) = s(1, a)$. Additivity gives $s(a, b) = G(b) - G(a)$, and with the second requirement
$G(ab) = s(1, b) + s(b, ab) = G(b) + s(1, a) = G(a) + G(b)$. The monotone solutions are $G = c \ln$
(Cauchy). So $s(a, b) = c \ln(b / a)$: only the ratio counts.

**2.2 Linear scale.** A counter has a unit of its own (one item), so 2.1 does not apply. Require that
each item counts the same: $s(a + t, b + t) = s(a, b)$. Put $G(a) = s(0, a)$. The same two lines give
$G(a + b) = G(a) + G(b)$, and the monotone solutions are $G(a) = c\,a$. So $s(a, b) = c\,(b - a)$.
The same form serves a number with no natural zero (an exponent, a difference).

**2.3 Which scale.** Use the ratio scale if "10 % less" is the natural statement about the reward, and
the linear scale if "3 fewer" is. The logarithm of a counter, $\ln(u + x)$, is neither: it needs a
constant $u$, and one removed item is then worth less when many items remain.

**2.4 Weights** are preferences and must be declared. On the ratio scale a gain of 1 % in reward $k$
pays for a loss of $w_k / w_j$ % in reward $j$. On the linear scale $w_k$ is the price of one unit:
$w = 0.01$ makes one item worth about 1 % of a ratio reward of weight 1.

## 3. Properties

Let $\mathrm{gain}(a, b) = \Phi(a) - \Phi(b)$ for programs $a, b$.

1. **Paths.** $\mathrm{gain}(a,b) + \mathrm{gain}(b,c) = \mathrm{gain}(a,c)$, because $\Phi(b)$ cancels.
   Along each finite path the step gains add up to the gain of the end over the start. Only the end
   of a path counts, also when the path goes through worse programs.
2. **No cycle.** $n \ge 1$ accepted exact steps with gains $\ge \tau > 0$ give
   $\Phi(\text{end}) \le \Phi(\text{start}) - n\tau$. No program comes back. If $\Phi \ge L$ on the
   programs that pass the checks, there are at most $(\Phi_0 - L) / \tau$ accepted steps.
3. **Monotone.** If no reward gets worse and one gets better, the gain is positive, because each
   $c_k$ is strictly monotone and $w_k > 0$.
4. **No reward is cheap to destroy.** Both costs have no upper limit: a loss that doubles always costs
   $w \ln 2$, and each added item always costs $w$.
5. **No local optimum from the comparator.** $\Phi$ is linear in the costs $c_k$. If the set $C$ of
   reachable cost vectors is convex and $\Phi(y) < \Phi(x)$, then
   $\Phi\bigl((1 - t)x + t y\bigr) = \Phi(x) - t\,(\Phi(x) - \Phi(y)) < \Phi(x)$ for $0 < t \le 1$:
   better programs exist at each small distance from $x$. A local optimum can come only from a set $C$
   that is not convex.

## 4. The loop: three programs

| program | meaning | moves when |
|---|---|---|
| champion | verified, protected | an audit promotes the branch |
| branch | the best program that the step rule accepted | a candidate is better than the branch |
| work | where the agent edits | each step |

* *Step.* The agent changes `work`. Branch and candidate are measured as one back-to-back pair. If the
  candidate is better than the branch, it is the new branch.
* *Walk.* If it is not better but passes the hard checks, `work` can go on from the worse candidate
  for a small number of steps, then it goes back to the branch. This is how the loop leaves a local
  optimum (property 5); by property 1 the comparison of a later candidate with the branch is
  sufficient. A walk has a price: a bad change can come into the branch together with a later good
  change that outweighs it.
* *Audit.* At intervals the branch is compared with the champion from $n$ new pairs. The champion
  moves only then.

## 5. Noise: what is assumed

Let $g_j$ be the gain of pair $j$, with all rewards and no band.

1. **Calibration.** Measure one program against itself $m$ times. Each gain is then noise. Its standard
   deviation $s$ is the noise of the *combined* gain of one pair. It includes the covariance between
   rewards, for example benchmark numbers that move together with the machine load. (The square root
   of $\sum_k w_k^2 \sigma_k^2$ is correct only if the rewards are independent, and is too small if
   they move together.) The same pairs give the noise $\sigma_k$ of each reward.
2. **Audit.** $T = \tfrac1n \sum_j g_j$, $\mathrm{se} = s / \sqrt n$. Promote if $T > z_a\,\mathrm{se}$,
   roll back if $T < -z_a\,\mathrm{se}$, else continue ($z_a = 3$). Assume that the noise of a cost
   does not depend on the program, that pairs are independent and that $T$ is approximately normal.
   Then a branch with a true gain $\le 0$ is promoted with a probability of at most $1 - \Phi_N(z_a)$
   (0.13 % for $z_a = 3$; $\Phi_N$ is the normal distribution function), and the same limit holds for
   a wrong roll back. $s$ is an estimate: with $m = 40$ the rate is nearer to 0.3 %.
3. **Many audits.** In a loop with $N$ audits the probability of one or more false promotions is at
   most $N\,(1 - \Phi_N(z_a))$. Select $z_a$ for the $N$ that you plan: $z_a = 3.3$ gives 5 % for 100
   audits.
4. **Step rule.** Reward $k$ counts in a step only if $\lvert \Delta c_k \rvert > z\,\sigma_k$, with
   $z = \max\bigl(2, \sqrt{2 \ln K_{\text{noisy}}}\bigr)$ (a heuristic: the level that the largest of
   $K$ standard normal noise terms exceeds rarely). This is not a test of the full gain. A loss of a
   noisy reward inside its band is not seen, so a step can be accepted with a negative true gain. For
   noisy rewards, property 2 holds for the champion (up to the error rate of the audits), not for
   single steps. The audit tests the total: a hidden loss of one reward stays if other gains outweigh it.

## 6. Files

| file | content | run |
|---|---|---|
| [`gate.py`](gate.py) | `cost`, `gain`, `better` (15 lines), `pair_sd` and `audit` (7 lines); standard library only | import it |
| [`sim.py`](sim.py) | a mocked loop: calibration, agent, paired measurement, comparator, walk, audit | `python sim.py [seed]` |

## 7. Related work

A sum of weighted log ratios is the logarithm of a weighted geometric mean of improvement ratios. The
geometric mean is the standard summary of normalized benchmark results because it does not depend on
the reference: Fleming and Wallace, *How not to lie with statistics: the correct way to summarize
benchmark results*, Communications of the ACM 29 (1986) 218–221.

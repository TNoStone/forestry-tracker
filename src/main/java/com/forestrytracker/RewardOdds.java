package com.forestrytracker;

/** Modeled odds over the attempts tracked for one reward. */
final class RewardOdds
{
	private static final double MIN_RELATIVE_WEIGHT = 1e-18;

	final double fewer;
	final double exact;
	final double more;

	private RewardOdds(double fewer, double exact, double more)
	{
		this.fewer = fewer;
		this.exact = exact;
		this.more = more;
	}

	static RewardOdds calculate(int attempts, int drops, int denominator)
	{
		if (attempts <= 0 || drops < 0 || drops > attempts)
		{
			return null;
		}
		if (drops == 0)
		{
			return new RewardOdds(0, RewardCounts.chanceOfNone(attempts, denominator),
				RewardCounts.chanceAtLeastOne(attempts, denominator));
		}

		// Start at the most probable count so large profiles can be evaluated without
		// underflowing at zero drops. Walk both tails by the ratio of adjacent terms.
		int mode = (int) ((attempts + 1L) / denominator);
		double[] weights = new double[3];
		addWeight(weights, mode, drops, 1);

		double weight = 1;
		for (int count = mode; count > 0 && weight > MIN_RELATIVE_WEIGHT; count--)
		{
			weight *= (double) count * (denominator - 1) / (attempts - count + 1);
			addWeight(weights, count - 1, drops, weight);
		}
		weight = 1;
		for (int count = mode; count < attempts && weight > MIN_RELATIVE_WEIGHT; count++)
		{
			weight *= (attempts - count) / ((count + 1.0) * (denominator - 1));
			addWeight(weights, count + 1, drops, weight);
		}

		double total = weights[0] + weights[1] + weights[2];
		return new RewardOdds(weights[0] / total, weights[1] / total, weights[2] / total);
	}

	private static void addWeight(double[] weights, int count, int drops, double weight)
	{
		// Ordered as fewer than, equal to, or more than the tracked count.
		weights[Integer.compare(count, drops) + 1] += weight;
	}

	boolean isLucky()
	{
		return more < fewer;
	}

	double tailProbability()
	{
		return exact + Math.min(fewer, more);
	}

	double barPosition()
	{
		return fewer + exact / 2;
	}
}

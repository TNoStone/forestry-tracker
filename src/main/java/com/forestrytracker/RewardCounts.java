package com.forestrytracker;

/** Immutable so a panel refresh can read a consistent set of counters. */
final class RewardCounts
{
	static final RewardCounts EMPTY = new RewardCounts(null, 0, 0, 0);
	final String firstObserved;
	final int attempts;
	final int drops;
	final int dry;

	RewardCounts(String firstObserved, int attempts, int drops, int dry)
	{
		this.firstObserved = firstObserved;
		this.attempts = attempts;
		this.drops = drops;
		this.dry = dry;
	}

	static double chanceAtLeastOne(int rolls, int denominator)
	{
		return -Math.expm1(logChanceOfNone(rolls, denominator));
	}

	static double chanceOfNone(int rolls, int denominator)
	{
		return Math.exp(logChanceOfNone(rolls, denominator));
	}

	private static double logChanceOfNone(int rolls, int denominator)
	{
		return rolls * Math.log1p(-1.0 / denominator);
	}
}

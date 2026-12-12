package com.forestrytracker;

import org.junit.Test;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

public class RewardOddsTest
{
	@Test
	public void zeroDropsShowsOddsOfStillBeingDry()
	{
		RewardOdds odds = RewardOdds.calculate(2175, 0, 1500);
		assertFalse(odds.isLucky());
		assertEquals(0.2344568894592, odds.tailProbability(), 1e-12);
		assertEquals(odds.exact / 2, odds.barPosition(), 1e-12);
	}

	@Test
	public void twoEggsShowTheInclusiveLuckyTail()
	{
		RewardOdds odds = RewardOdds.calculate(2175, 2, 1500);
		assertTrue(odds.isLucky());
		assertEquals(0.5746461720301, odds.fewer, 1e-12);
		assertEquals(0.2466882922979, odds.exact, 1e-12);
		assertEquals(0.1786655356719, odds.more, 1e-12);
		assertEquals(0.4253538279699, odds.tailProbability(), 1e-12);
		assertTrue(odds.barPosition() > 0.5);
	}

	@Test
	public void repeatedDropsCanStillBeDry()
	{
		RewardOdds odds = RewardOdds.calculate(150, 2, 30);
		assertFalse(odds.isLucky());
		assertEquals(odds.fewer + odds.exact, odds.tailProbability(), 1e-12);
		assertTrue(odds.barPosition() < 0.5);
	}

	@Test
	public void normalizesHighCountsAndPreservesTheOneAttemptBoundary()
	{
		RewardOdds large = RewardOdds.calculate(2_000_000, 66_666, 30);
		assertEquals(1, large.fewer + large.exact + large.more, 1e-12);
		assertEquals(0.5, large.barPosition(), 0.005);

		RewardOdds only = RewardOdds.calculate(1, 1, 30);
		assertTrue(only.isLucky());
		assertEquals(1.0 / 30, only.tailProbability(), 1e-12);
		assertEquals(0, only.more, 0);
	}

	@Test
	public void independentDropCountsWithNoValidDenominatorHaveNoOdds()
	{
		assertNull(RewardOdds.calculate(0, 0, 1500));
		assertNull(RewardOdds.calculate(0, 1, 1500));
		assertNull(RewardOdds.calculate(1, 2, 1500));
	}
}

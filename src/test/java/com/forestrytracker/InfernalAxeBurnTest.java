package com.forestrytracker;

import net.runelite.api.gameval.AnimationID;
import org.junit.Test;
import static org.junit.Assert.assertEquals;

public class InfernalAxeBurnTest
{
	private static final int AXE = AnimationID.HUMAN_WOODCUTTING_INFERNAL_AXE;
	private final InfernalAxeBurn burn = new InfernalAxeBurn();

	@Test
	public void acceptsRoundedMagicXpAndBoostedPlainXpInEitherOrder()
	{
		burn.observeXp(1, 151);
		burn.observeLog(1, AXE, "Magic logs");
		assertEquals(151, burn.finishTick(false));
		burn.observeLog(2, AnimationID.HUMAN_WOODCUTTING_TRAILBLAZER_RELOADED_AXE, "Logs");
		burn.observeXp(2, 21);
		assertEquals(21, burn.finishTick(false));
		assertEquals(InfernalAxeBurn.NO_BURN, burn.finishTick(false));
	}

	@Test
	public void excludesUnrelatedXpAndAmbiguousTicks()
	{
		burn.observeXp(1, 20);
		burn.observeLog(1, -1, "Logs");
		assertEquals(InfernalAxeBurn.NO_BURN, burn.finishTick(false));

		burn.observeLog(2, AXE, "Logs");
		burn.observeXp(2, 3_274_251);
		assertEquals(InfernalAxeBurn.NO_BURN, burn.finishTick(false));

		burn.observeLog(3, AXE, "Logs");
		burn.observeXp(4, 20);
		assertEquals(InfernalAxeBurn.NO_BURN, burn.finishTick(false));

		burn.observeXp(5, 20);
		burn.observeXp(5, 20);
		burn.observeLog(5, AXE, "Logs");
		assertEquals(InfernalAxeBurn.NO_BURN, burn.finishTick(false));

		burn.observeLog(6, AXE, "Logs");
		burn.observeLog(6, AXE, "Logs");
		burn.observeXp(6, 20);
		assertEquals(InfernalAxeBurn.NO_BURN, burn.finishTick(false));
	}

	@Test
	public void smokeRequiresOneRecognizedChopAndEitherAnXpGainOrTheCap()
	{
		burn.observeSmoke(1);
		burn.observeLog(1, AXE, "Logs");
		assertEquals(InfernalAxeBurn.NO_BURN, burn.finishTick(false));

		burn.observeLog(2, AXE, "Logs");
		assertEquals(InfernalAxeBurn.NO_BURN, burn.finishTick(true));

		burn.observeSmoke(3);
		burn.observeLog(3, AnimationID.HUMAN_WOODCUTTING_DRAGON_AXE, "Logs");
		assertEquals(InfernalAxeBurn.NO_BURN, burn.finishTick(true));

		burn.observeSmoke(4);
		burn.observeLog(4, AXE, "Logs");
		burn.observeLog(4, AXE, "Logs");
		assertEquals(InfernalAxeBurn.NO_BURN, burn.finishTick(true));
	}

	@Test
	public void acceptsTheSpecialAnimationOnlyWithSmokeAndMatchingXp()
	{
		burn.observeLog(1659, AnimationID.DRAGON_SMALLAXE_ANIM, "Magic logs");
		burn.observeXp(1659, 152);
		assertEquals(InfernalAxeBurn.NO_BURN, burn.finishTick(false));

		burn.observeLog(1659, AnimationID.DRAGON_SMALLAXE_ANIM, "Magic logs");
		burn.observeSmoke(1659);
		burn.observeXp(1659, 152);
		assertEquals(152, burn.finishTick(false));
	}
}

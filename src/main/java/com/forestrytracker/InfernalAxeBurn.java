package com.forestrytracker;

import java.util.Locale;
import net.runelite.api.gameval.AnimationID;
import net.runelite.client.plugins.skillcalculator.skills.FiremakingAction;
import net.runelite.client.plugins.skillcalculator.skills.FiremakingBonus;

/** Matches a single ordinary log award to Infernal axe evidence on the same tick. */
final class InfernalAxeBurn
{
	static final long NO_BURN = -1;

	private int tick = -1;
	private int logs;
	private int animation;
	private String logType;
	private boolean smoke;
	private int xpEvents;
	private long firemakingXp;

	void observeLog(int gameTick, int animation, String type)
	{
		startTick(gameTick);
		logs++;
		this.animation = animation;
		logType = type;
	}

	void observeSmoke(int gameTick)
	{
		startTick(gameTick);
		smoke = true;
	}

	void observeXp(int gameTick, long delta)
	{
		startTick(gameTick);
		xpEvents++;
		firemakingXp = delta;
	}

	long finishTick(boolean firemakingCapped)
	{
		long matchedXp = NO_BURN;
		if (logs == 1 && (isInfernalAnimation() || smoke && animation == AnimationID.DRAGON_SMALLAXE_ANIM))
		{
			FiremakingAction action = firemakingAction(logType);
			if (action != null)
			{
				double baseXp = action.getXp() / 2.0;
				if (xpEvents == 1 && matchesBurnXp(baseXp, firemakingXp))
				{
					matchedXp = firemakingXp;
				}
				else if (firemakingCapped && smoke && isInfernalAnimation()
					&& xpEvents <= 1 && firemakingXp >= 0 && firemakingXp < Math.floor(baseXp))
				{
					// The stat update can be clipped on the chop that reaches the cap.
					matchedXp = firemakingXp;
				}
			}
		}
		clear();
		return matchedXp;
	}

	private boolean isInfernalAnimation()
	{
		return animation == AnimationID.HUMAN_WOODCUTTING_INFERNAL_AXE
			|| animation == AnimationID.HUMAN_WOODCUTTING_TRAILBLAZER_AXE
			|| animation == AnimationID.HUMAN_WOODCUTTING_TRAILBLAZER_RELOADED_AXE;
	}

	void clear()
	{
		tick = -1;
		logs = 0;
		animation = -1;
		logType = null;
		smoke = false;
		xpEvents = 0;
		firemakingXp = 0;
	}

	private void startTick(int gameTick)
	{
		if (tick != gameTick)
		{
			clear();
			tick = gameTick;
		}
	}

	private static FiremakingAction firemakingAction(String type)
	{
		String action = type.toUpperCase(Locale.ROOT).replace(' ', '_');
		if (action.endsWith("LOG"))
		{
			action += "S";
		}
		if (!action.endsWith("LOGS"))
		{
			return null;
		}
		try
		{
			return FiremakingAction.valueOf(action);
		}
		catch (IllegalArgumentException e)
		{
			// Unknown log types have no verified Firemaking XP to compare.
			return null;
		}
	}

	private static boolean matchesBurnXp(double baseXp, long delta)
	{
		// RuneLite reports integer XP; fractions carry over between awards.
		return delta >= Math.floor(baseXp) && delta <= Math.ceil(baseXp * FiremakingBonus.PYROMANCER_OUTFIT.getValue());
	}
}

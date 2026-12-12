package com.forestrytracker;

import java.util.regex.Pattern;
import net.runelite.api.gameval.ItemID;
import net.runelite.api.gameval.NpcID;

enum RareReward
{
	WHISTLE("Fox whistle", ItemID.FORESTRY_FOX_PET_WHISTLE, 30, "1 in 30 per qualifying rescue"),
	GARLAND("Petal garland", ItemID.GATHERING_EVENT_ENCHANTED_RITUAL_GARLAND, 30, "1 in 30 per qualifying ritual"),
	EGG("Golden pheasant egg", ItemID.FORESTRY_PHEASANT_PET_EGG, 1500, "~1/1,500 per estimated roll (0.0667%)");

	private static final Pattern RITUAL_GIFT = Pattern.compile(
		"Well done, you completed (?:1 step|[2-8] steps) of the ritual! The Dryad has left you a gift\\.\\.\\.");
	final String label;
	private final int item;
	final int rollDenominator;
	final String rateLabel;

	RareReward(String label, int item, int rollDenominator, String rateLabel)
	{
		this.label = label;
		this.item = item;
		this.rollDenominator = rollDenominator;
		this.rateLabel = rateLabel;
	}

	static RareReward gift(String plain)
	{
		if (plain.equals("Well done, you've saved the fox from the poachers! The fox has left you a gift..."))
		{
			return WHISTLE;
		}
		return RITUAL_GIFT.matcher(plain).matches() ? GARLAND : null;
	}

	static RareReward loot(int npc, int item)
	{
		if (item == WHISTLE.item && (npc == NpcID.GATHERING_EVENT_POACHERS_FOX_OUTDOORS
			|| npc == NpcID.GATHERING_EVENT_POACHERS_FOX_INDOORS))
		{
			return WHISTLE;
		}
		if (item == GARLAND.item && npc == NpcID.GATHERING_EVENT_ENCHANTED_RITUAL_DRYAD)
		{
			return GARLAND;
		}
		return item == EGG.item && npc == NpcID.GATHERING_EVENT_PHEASANT ? EGG : null;
	}
}

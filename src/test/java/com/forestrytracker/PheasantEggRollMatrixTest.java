package com.forestrytracker;

import java.util.ArrayList;
import java.util.List;
import net.runelite.api.NPC;
import net.runelite.api.coords.WorldPoint;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.junit.runners.Parameterized;
import static org.junit.Assert.assertEquals;

@RunWith(Parameterized.class)
public class PheasantEggRollMatrixTest
{
	private static final int ORIGINAL_WORLD = 444;
	private static final int ORIGINAL_INDEX = 42;
	private static final WorldPoint FORESTER = new WorldPoint(2725, 3480, 0);
	private static final String PICKUP = "You collect a pheasant egg.";
	private static final String WARNING = "As you weren't chopping near the event when it started, "
		+ "you aren't eligible for full rewards.";

	enum Prior { AVAILABLE, SPENT, WARNED, REARMED }
	enum Destination { SAME_EVENT, DIFFERENT_WORLD, NEW_FORESTER, DIFFERENT_TILE, EXPIRED_SLOT }
	enum SpawnOrder { BEFORE_CHAT, AFTER_CHAT, NEXT_TICK }
	enum WarningOrder { NONE, BEFORE_PICKUP, AFTER_PICKUP }

	@Parameterized.Parameters(name = "{0} / {1} / {2} / {3}")
	public static Iterable<Object[]> cases()
	{
		List<Object[]> cases = new ArrayList<>();
		for (Prior prior : Prior.values())
		{
			for (Destination destination : Destination.values())
			{
				for (SpawnOrder spawn : SpawnOrder.values())
				{
					for (WarningOrder warning : WarningOrder.values())
					{
						cases.add(new Object[]{prior, destination, spawn, warning});
					}
				}
			}
		}
		return cases;
	}

	private final Prior prior;
	private final Destination destination;
	private final SpawnOrder spawnOrder;
	private final WarningOrder warningOrder;
	private final PheasantEggRolls rolls = new PheasantEggRolls();
	private final List<Integer> recorded = new ArrayList<>();

	public PheasantEggRollMatrixTest(Prior prior, Destination destination, SpawnOrder spawnOrder, WarningOrder warningOrder)
	{
		this.prior = prior;
		this.destination = destination;
		this.spawnOrder = spawnOrder;
		this.warningOrder = warningOrder;
	}

	@Test
	public void preservesOnlyTheMatchingEventsAllowanceAndWarning()
	{
		spawn(ORIGINAL_WORLD, ORIGINAL_INDEX, FORESTER, 1);
		if (prior != Prior.AVAILABLE)
		{
			if (prior == Prior.WARNED)
			{
				rolls.observeChat(WARNING, ORIGINAL_WORLD, 2);
			}
			rolls.observeChat(PICKUP, ORIGINAL_WORLD, 2);
			finishTick(2);
		}
		if (prior == Prior.REARMED)
		{
			rolls.observeHandIn(ORIGINAL_WORLD, 3);
			finishTick(3);
		}
		rolls.leaveScene(4);
		recorded.clear();

		int world = destination == Destination.DIFFERENT_WORLD ? 443 : ORIGINAL_WORLD;
		int index = destination == Destination.NEW_FORESTER ? ORIGINAL_INDEX + 1 : ORIGINAL_INDEX;
		WorldPoint tile = destination == Destination.DIFFERENT_TILE ? new WorldPoint(2760, 3480, 0) : FORESTER;
		int tick = destination == Destination.EXPIRED_SLOT ? 205 : 8;
		if (spawnOrder == SpawnOrder.BEFORE_CHAT)
		{
			spawn(world, index, tile, tick);
		}
		if (warningOrder == WarningOrder.BEFORE_PICKUP)
		{
			rolls.observeChat(WARNING, world, tick);
		}
		rolls.observeChat(PICKUP, world, tick);
		if (warningOrder == WarningOrder.AFTER_PICKUP)
		{
			rolls.observeChat(WARNING, world, tick);
		}
		if (spawnOrder == SpawnOrder.AFTER_CHAT)
		{
			spawn(world, index, tile, tick);
		}
		finishTick(tick);
		if (spawnOrder == SpawnOrder.NEXT_TICK)
		{
			assertEquals(List.of(), recorded);
			spawn(world, index, tile, tick + 1);
			finishTick(tick + 1);
		}

		boolean sameEvent = destination == Destination.SAME_EVENT;
		boolean warned = warningOrder != WarningOrder.NONE || (sameEvent && prior == Prior.WARNED);
		boolean available = !sameEvent || prior != Prior.SPENT;
		List<Integer> expected = !warned && available ? List.of(tick) : List.of();
		assertEquals(expected, recorded);

		// Missing warning text on a replacement does not clear eligibility or re-arm a spent roll.
		rolls.observeChat(PICKUP, world, tick + 2);
		finishTick(tick + 2);
		assertEquals(expected, recorded);

		rolls.observeHandIn(world, tick + 3);
		finishTick(tick + 3);
		rolls.observeChat(PICKUP, world, tick + 4);
		finishTick(tick + 4);
		List<Integer> rearmed = new ArrayList<>(expected);
		if (!warned)
		{
			rearmed.add(tick + 4);
		}
		assertEquals(rearmed, recorded);
	}

	private void spawn(int world, int index, WorldPoint tile, int tick)
	{
		NPC npc = ForestryTrackerPluginProfileTest.foresterAt(index, tile);
		rolls.observeForester(world, npc, tick);
	}

	private void finishTick(int tick)
	{
		rolls.finishTick(tick, false, (observed, roll, drop) ->
		{
			if (roll)
			{
				recorded.add(observed);
			}
		});
	}
}

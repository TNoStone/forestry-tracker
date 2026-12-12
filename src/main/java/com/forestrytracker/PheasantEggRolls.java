package com.forestrytracker;

import java.util.ArrayDeque;
import java.util.Deque;
import java.util.HashMap;
import java.util.Map;
import java.util.function.Predicate;
import lombok.Value;
import net.runelite.api.NPC;
import net.runelite.api.coords.WorldPoint;

/** Estimates eligible retrieval rolls from confirmed game messages and Forester payouts. */
final class PheasantEggRolls
{
	// Bound reuse of a Forester's slot and tile to the two-minute observed event lifetime.
	private static final int MAX_EVENT_AGE_TICKS = 200;
	// Clicks in the inspected paths resolved in 0–4 ticks. Matched nests were 1–7 tiles away.
	private static final int CLICK_AGE_TICKS = 12;
	private static final int NEST_DISTANCE = 8;

	private final Map<ForesterKey, VisibleForester> visible = new HashMap<>();
	private final Map<ForesterKey, EventProgress> detached = new HashMap<>();
	private final Deque<TickSignals> pending = new ArrayDeque<>();
	private Click nestClick;
	private Click foresterClick;

	void observeForester(int world, NPC npc, int tick)
	{
		forgetExpiredEvents(tick);
		ForesterKey key = new ForesterKey(world, npc);
		VisibleForester existing = visible.get(key);
		EventProgress resumed = existing == null ? detached.remove(key) : existing.progress;
		visible.put(key, new VisibleForester(npc, resumed == null ? new EventProgress(tick) : resumed));
	}

	void observeDespawn(NPC npc)
	{
		visible.values().removeIf(value -> value.npc == npc);
	}

	void leaveScene(int tick)
	{
		forgetExpiredEvents(tick);
		visible.forEach((key, forester) ->
		{
			if (!forester.progress.expired(tick))
			{
				detached.put(key, forester.progress);
			}
		});
		visible.clear();
		nestClick = null;
		foresterClick = null;
	}

	private void forgetExpiredEvents(int tick)
	{
		detached.values().removeIf(progress -> progress.expired(tick));
	}

	void observeNestClick(int world, int worldView, WorldPoint tile, int tick)
	{
		nestClick = new Click(tick, new Target(key -> key.world == world && key.worldView == worldView
			&& key.location.distanceTo(tile) <= NEST_DISTANCE));
	}

	void observeForesterClick(int world, NPC npc, int tick)
	{
		ForesterKey key = new ForesterKey(world, npc);
		foresterClick = new Click(tick, new Target(key::equals));
	}

	void observeHandIn(int world, int tick)
	{
		TickSignals signals = signalsAt(tick);
		if (signals.pickup == null && signals.handInBeforePickup == null)
		{
			signals.handInBeforePickup = targetFor(world, tick, foresterClick);
			foresterClick = null;
		}
		else if (signals.pickup != null && signals.handInAfterPickup == null)
		{
			signals.handInAfterPickup = targetFor(world, tick, foresterClick);
			foresterClick = null;
		}
	}

	void observeDrop(int tick)
	{
		signalsAt(tick).drop = true;
	}

	void observeChat(String message, int world, int tick)
	{
		if (message.equals("You collect a pheasant egg.")
			|| message.equals("You collect a pheasant egg and find a feather too."))
		{
			TickSignals signals = signalsAt(tick);
			if (signals.pickup == null)
			{
				signals.pickup = targetFor(world, tick, nestClick);
				nestClick = null;
			}
		}
		else if (message.equals("As you weren't chopping near the event when it started, you aren't eligible for full rewards."))
		{
			signalsAt(tick).warning = true;
		}
	}

	private Target targetFor(int world, int tick, Click click)
	{
		// Chat and loot describe the action but carry no NPC instance. Without a click
		// the only usable fallback is one visible Forester on this world.
		return click != null && tick - click.tick <= CLICK_AGE_TICKS
			? click.target : new Target(key -> key.world == world);
	}

	private TickSignals signalsAt(int tick)
	{
		TickSignals signals = pending.peekLast();
		if (signals == null || signals.tick != tick)
		{
			signals = new TickSignals(tick);
			pending.addLast(signals);
		}
		return signals;
	}

	void finishTick(int tick, boolean leavingScene, RewardSink rewards)
	{
		while (!pending.isEmpty())
		{
			TickSignals signals = pending.peekFirst();
			boolean resolved = signals.resolveTargets();
			// The Forester can be observed after chat or loot during scene loading.
			if (!resolved && !leavingScene && tick == signals.tick)
			{
				return;
			}
			pending.removeFirst();
			boolean roll = signals.apply();
			if (roll || signals.drop)
			{
				rewards.record(signals.tick, roll, signals.drop);
			}
		}
	}

	void reset()
	{
		visible.clear();
		detached.clear();
		pending.clear();
		nestClick = null;
		foresterClick = null;
	}

	@FunctionalInterface
	interface RewardSink
	{
		void record(int tick, boolean roll, boolean drop);
	}

	/** Binds to the event observed at the action, with one retry for a late spawn. */
	private final class Target
	{
		private final Predicate<ForesterKey> matches;
		private EventProgress progress;
		private boolean resolved;

		private Target(Predicate<ForesterKey> matches)
		{
			this.matches = matches;
			resolve();
		}

		private boolean resolve()
		{
			if (resolved)
			{
				return true;
			}
			EventProgress match = null;
			for (Map.Entry<ForesterKey, VisibleForester> entry : visible.entrySet())
			{
				if (!matches.test(entry.getKey()))
				{
					continue;
				}
				if (match != null)
				{
					// An overlapping event makes this source ambiguous.
					resolved = true;
					return true;
				}
				match = entry.getValue().progress;
			}
			progress = match;
			resolved = match != null;
			return resolved;
		}
	}

	private static final class TickSignals
	{
		private final int tick;
		private Target pickup;
		private Target handInBeforePickup;
		private Target handInAfterPickup;
		private boolean warning;
		private boolean drop;

		private TickSignals(int tick)
		{
			this.tick = tick;
		}

		private boolean resolveTargets()
		{
			boolean pickupResolved = pickup == null || pickup.resolve();
			boolean beforeResolved = handInBeforePickup == null || handInBeforePickup.resolve();
			boolean afterResolved = handInAfterPickup == null || handInAfterPickup.resolve();
			return pickupResolved && beforeResolved && afterResolved;
		}

		private boolean apply()
		{
			rearm(handInBeforePickup);
			EventProgress event = pickup == null ? null : pickup.progress;
			boolean roll = false;
			if (event != null)
			{
				if (warning)
				{
					// Later successful pickups in this event may omit the warning.
					event.ineligible = true;
				}
				roll = !event.ineligible && event.available;
				if (roll)
				{
					event.available = false;
				}
			}
			rearm(handInAfterPickup);
			return roll;
		}

		private static void rearm(Target target)
		{
			if (target != null && target.progress != null)
			{
				target.progress.available = true;
			}
		}
	}

	@Value
	private static class Click
	{
		int tick;
		Target target;
	}

	@Value
	private static class ForesterKey
	{
		int world;
		int worldView;
		int npcIndex;
		WorldPoint location;

		ForesterKey(int world, NPC npc)
		{
			this.world = world;
			worldView = npc.getWorldView().getId();
			npcIndex = npc.getIndex();
			location = npc.getWorldLocation();
		}
	}

	@Value
	private static class VisibleForester
	{
		NPC npc;
		EventProgress progress;
	}

	private static final class EventProgress
	{
		private final int firstSeen;
		private boolean available = true;
		private boolean ineligible;

		private EventProgress(int firstSeen)
		{
			this.firstSeen = firstSeen;
		}

		private boolean expired(int tick)
		{
			return tick - firstSeen >= MAX_EVENT_AGE_TICKS;
		}
	}
}

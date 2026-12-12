package com.forestrytracker;

import com.google.gson.Gson;
import java.lang.reflect.Proxy;
import java.util.EnumSet;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ScheduledThreadPoolExecutor;
import net.runelite.api.ChatMessageType;
import net.runelite.api.Client;
import net.runelite.api.GameState;
import net.runelite.api.MenuAction;
import net.runelite.api.MenuEntry;
import net.runelite.api.NPC;
import net.runelite.api.NPCComposition;
import net.runelite.api.Skill;
import net.runelite.api.WorldType;
import net.runelite.api.WorldView;
import net.runelite.api.coords.WorldPoint;
import net.runelite.api.events.ChatMessage;
import net.runelite.api.events.GameStateChanged;
import net.runelite.api.events.GameTick;
import net.runelite.api.events.MenuOptionClicked;
import net.runelite.api.events.NpcDespawned;
import net.runelite.api.events.NpcSpawned;
import net.runelite.api.events.StatChanged;
import net.runelite.api.gameval.ItemID;
import net.runelite.api.gameval.NpcID;
import net.runelite.api.gameval.ObjectID;
import net.runelite.client.events.RuneScapeProfileChanged;
import net.runelite.client.events.ServerNpcLoot;
import net.runelite.client.game.ItemStack;
import org.junit.After;
import org.junit.Before;
import org.junit.Test;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertSame;

public class ForestryTrackerPluginProfileTest
{
	private static final String FIRST_PROFILE = "first";
	private static final String SECOND_PROFILE = "second";
	private static final String LIFETIME_KEY = "lifetime";
	private static final String SESSION_KEY = "session";
	private static final String LOG_MESSAGE = "You get some willow logs.";
	private static final String EGG_RETRIEVAL = "You collect a pheasant egg.";
	private static final String EGG_AND_FEATHER = "You collect a pheasant egg and find a feather too.";
	private static final String INELIGIBLE = "@mes_hl_red@As you weren't chopping near the event when it started, "
		+ "you aren't eligible for full rewards.</col>";
	private static final WorldPoint FORESTER_TILE = new WorldPoint(2725, 3480, 0);
	private static final WorldView TOP_LEVEL = (WorldView) Proxy.newProxyInstance(WorldView.class.getClassLoader(),
		new Class<?>[]{WorldView.class}, (proxy, method, args) -> method.getName().equals("getId") ? -1 : 0);

	private final Gson gson = new Gson();
	private final MemoryProfileStore store = new MemoryProfileStore();
	private final ForestryTrackerPlugin plugin = new ForestryTrackerPlugin();
	private final ScheduledThreadPoolExecutor executor = new ScheduledThreadPoolExecutor(1)
	{
		@Override
		public void execute(Runnable command)
		{
			command.run();
		}
	};
	private int tick = 1;
	private int world = 444;
	private int nextForesterIndex = 1;
	private EnumSet<WorldType> worlds = EnumSet.of(WorldType.MEMBERS);
	private GameState gameState = GameState.LOADING;

	@Before
	public void setUp()
	{
		Client client = (Client) Proxy.newProxyInstance(Client.class.getClassLoader(), new Class<?>[]{Client.class},
			(proxy, method, args) ->
			{
				if (method.getName().equals("getTickCount"))
				{
					return tick;
				}
				if (method.getName().equals("getWorldType"))
				{
					return worlds;
				}
				if (method.getName().equals("getWorld"))
				{
					return world;
				}
				if (method.getName().equals("getTopLevelWorldView"))
				{
					return TOP_LEVEL;
				}
				if (method.getName().equals("getGameState"))
				{
					return gameState;
				}
				throw new UnsupportedOperationException(method.getName());
			});
		plugin.configureTracking(client, store, new ForestryTrackerConfig() {}, gson, executor);
		seedProfile(FIRST_PROFILE, 500, 20);
		seedProfile(SECOND_PROFILE, 100, 5);
	}

	@After
	public void tearDown()
	{
		plugin.stopTracking();
		executor.shutdown();
	}

	@Test
	public void enableDuringLoadingRestoresStatsBeforeTheFirstLog()
	{
		plugin.startTracking();
		changeGameState(GameState.LOGGED_IN);
		logCut();
		plugin.onGameTick(new GameTick());
		plugin.stopTracking();
		plugin.startTracking();

		assertStats(501, 21);
		assertEquals(501, savedLifetime(FIRST_PROFILE).getLogs());
		assertEquals(21, savedSession(FIRST_PROFILE).logsCut);
	}

	@Test
	public void disableBeforeLoadingFinishesLeavesBothSavedValuesIntact()
	{
		String lifetime = store.read(FIRST_PROFILE, LIFETIME_KEY);
		String session = store.read(FIRST_PROFILE, SESSION_KEY);

		plugin.startTracking();
		logCut();
		plugin.resetSession();
		plugin.resetLifetime();
		plugin.stopTracking();

		assertEquals(lifetime, store.read(FIRST_PROFILE, LIFETIME_KEY));
		assertEquals(session, store.read(FIRST_PROFILE, SESSION_KEY));
		assertEquals(0, store.writes);
	}

	@Test
	public void disableAfterLoadingWithoutActivityLeavesTheSnapshotIntact()
	{
		plugin.startTracking();
		changeGameState(GameState.LOGGED_IN);
		assertStats(500, 20);

		plugin.stopTracking();

		assertEquals(0, store.writes);
		assertEquals(500, savedLifetime(FIRST_PROFILE).getLogs());
		assertEquals(20, savedSession(FIRST_PROFILE).logsCut);
	}

	@Test
	public void firstEventAfterStartupCanRecoverAMissedLoggedInCallback()
	{
		plugin.startTracking();
		gameState = GameState.LOGGED_IN;

		logCut();

		assertStats(501, 21);
	}

	@Test
	public void repeatedLoginAndSameProfileHopKeepTheRunningSession()
	{
		plugin.startTracking();
		changeGameState(GameState.LOGGED_IN);
		logCut();
		ForestrySession running = plugin.getSession();

		changeGameState(GameState.LOGGED_IN);
		changeGameState(GameState.HOPPING);
		changeGameState(GameState.LOADING);
		changeGameState(GameState.LOGGED_IN);
		logCut();

		assertSame(running, plugin.getSession());
		assertStats(502, 22);
	}

	@Test
	public void switchingThroughAnUnknownProfileSavesThePreviousOwnerAndRebaselinesXp()
	{
		plugin.startTracking();
		changeGameState(GameState.LOGGED_IN);
		logCut();
		woodcuttingXp(1_000);
		gameState = GameState.LOADING;

		switchProfile(null);
		assertNull(plugin.getSession());
		assertEquals(501, savedLifetime(FIRST_PROFILE).getLogs());
		assertEquals(21, savedSession(FIRST_PROFILE).logsCut);
		logCut();
		woodcuttingXp(3_000);

		switchProfile(SECOND_PROFILE);
		changeGameState(GameState.LOGGED_IN);
		assertStats(100, 5);
		woodcuttingXp(50_000);
		woodcuttingXp(50_025);
		logCut();
		plugin.stopTracking();

		assertEquals(25, savedLifetime(SECOND_PROFILE).getXp());
		assertEquals(101, savedLifetime(SECOND_PROFILE).getLogs());
		assertEquals(6, savedSession(SECOND_PROFILE).logsCut);
		assertEquals(0, savedLifetime(FIRST_PROFILE).getXp());
		assertEquals(501, savedLifetime(FIRST_PROFILE).getLogs());
	}

	@Test
	public void disableWithPendingStatsWritesToTheirOwnerEvenIfTheKeyHasChanged()
	{
		gameState = GameState.LOGGED_IN;
		plugin.startTracking();
		logCut();
		store.activeProfile = SECOND_PROFILE;
		plugin.stopTracking();

		assertEquals(501, savedLifetime(FIRST_PROFILE).getLogs());
		assertEquals(21, savedSession(FIRST_PROFILE).logsCut);
		assertEquals(100, savedLifetime(SECOND_PROFILE).getLogs());
		assertEquals(5, savedSession(SECOND_PROFILE).logsCut);
	}

	private void seedProfile(String profile, int lifetimeLogs, int sessionLogs)
	{
		LifetimeStats lifetime = new LifetimeStats();
		for (int i = 0; i < lifetimeLogs; i++)
		{
			lifetime.addLog("Willow logs", "2026-11-26");
		}
		ForestrySession session = new ForestrySession();
		for (int i = 0; i < sessionLogs; i++)
		{
			session.addLog("Willow logs");
		}
		store.snapshots.put(profile, new HashMap<>(Map.of(
			LIFETIME_KEY, gson.toJson(lifetime), SESSION_KEY, gson.toJson(session.toState()))));
	}

	private LifetimeStats savedLifetime(String profile)
	{
		return gson.fromJson(store.read(profile, LIFETIME_KEY), LifetimeStats.class);
	}

	private SessionState savedSession(String profile)
	{
		return gson.fromJson(store.read(profile, SESSION_KEY), SessionState.class);
	}

	private void assertStats(int lifetimeLogs, int sessionLogs)
	{
		assertEquals(lifetimeLogs, plugin.getLifetime().getLogs());
		assertEquals(sessionLogs, plugin.getSession().getLogsCut());
	}

	private void switchProfile(String profile)
	{
		String previous = store.activeProfile;
		store.activeProfile = profile;
		plugin.onRuneScapeProfileChanged(new RuneScapeProfileChanged(previous, profile));
	}

	private void changeGameState(GameState state)
	{
		gameState = state;
		GameStateChanged event = new GameStateChanged();
		event.setGameState(state);
		plugin.onGameStateChanged(event);
	}

	// Sanitized callbacks from the qualifying, ineligible and natural-award captures.
	private void message(String text)
	{
		message(ChatMessageType.GAMEMESSAGE, text);
	}

	private void message(ChatMessageType type, String text)
	{
		plugin.onChatMessage(new ChatMessage(null, type, "", text, "", 0));
	}

	private void finishTick()
	{
		plugin.onGameTick(new GameTick());
		tick++;
	}

	private NPC spawnForester()
	{
		return spawnForester(nextForesterIndex++);
	}

	private NPC spawnForester(int index)
	{
		return spawnForester(index, FORESTER_TILE);
	}

	private NPC spawnForester(int index, WorldPoint tile)
	{
		NPC npc = foresterAt(index, tile);
		plugin.onNpcSpawned(new NpcSpawned(npc));
		return npc;
	}

	static NPC foresterAt(int index, WorldPoint tile)
	{
		return (NPC) Proxy.newProxyInstance(NPC.class.getClassLoader(), new Class<?>[]{NPC.class},
			(proxy, method, args) ->
			{
				switch (method.getName())
				{
					case "getId": return NpcID.GATHERING_EVENT_PHEASANT_FORESTER;
					case "getIndex": return index;
					case "getWorldLocation": return tile;
					case "getWorldView": return TOP_LEVEL;
					default: throw new UnsupportedOperationException(method.getName());
				}
			});
	}

	private void clickNest(WorldPoint tile)
	{
		click(MenuAction.GAME_OBJECT_FIRST_OPTION, "Retrieve-egg", ObjectID.GATHERING_EVENT_PHEASANT_NEST01, tile, null);
	}

	private void clickForester(NPC npc)
	{
		click(MenuAction.NPC_FIRST_OPTION, "Talk-to", npc.getIndex(), npc.getWorldLocation(), npc);
	}

	private void click(MenuAction action, String option, int id, WorldPoint tile, NPC npc)
	{
		MenuEntry entry = (MenuEntry) Proxy.newProxyInstance(MenuEntry.class.getClassLoader(),
			new Class<?>[]{MenuEntry.class}, (proxy, method, args) ->
			{
				switch (method.getName())
				{
					case "getType": return action;
					case "getOption": return option;
					case "getIdentifier": return id;
					case "getWorldViewId": return -1;
					case "getParam0": return tile.getX();
					case "getParam1": return tile.getY();
					case "getNpc": return npc;
					default: throw new UnsupportedOperationException(method.getName());
				}
			});
		plugin.onMenuOptionClicked(new MenuOptionClicked(entry));
	}

	private void hopTo(int destination)
	{
		changeGameState(GameState.HOPPING);
		world = destination;
		changeGameState(GameState.LOADING);
		changeGameState(GameState.LOGGED_IN);
	}

	private void retrieveEgg()
	{
		message(ChatMessageType.SPAM, EGG_RETRIEVAL);
		finishTick();
	}

	private void assertEggCounts(int attempts, int drops, int dry)
	{
		RewardCounts egg = plugin.getLifetime().rewardCounts(RareReward.EGG);
		assertEquals(attempts, egg.attempts);
		assertEquals(drops, egg.drops);
		assertEquals(dry, egg.dry);
	}

	private void loot(int npc, int item)
	{
		NPCComposition source = (NPCComposition) Proxy.newProxyInstance(NPCComposition.class.getClassLoader(),
			new Class<?>[]{NPCComposition.class}, (proxy, method, args) -> npc);
		plugin.onServerNpcLoot(new ServerNpcLoot(source, List.of(new ItemStack(item, 1))));
	}

	@Test
	public void foxAndRitualCountEligibleEndingsAndNaturalLootOnly()
	{
		gameState = GameState.LOGGED_IN;
		plugin.startTracking();
		String rescue = "@mes_hl_blu@Well done, you've saved the fox from the poachers!";
		String gift = rescue + " The fox has left you a gift...</col>";
		String ritual = "@mes_hl_blu@Well done, you completed 1 step of the ritual!";
		message(rescue + "</col>");
		message(ritual + "</col>");
		loot(NpcID.GATHERING_EVENT_POACHERS_TRAP, ItemID.FORESTRY_CURRENCY);
		assertEquals(0, plugin.getLifetime().rewardCounts(RareReward.WHISTLE).attempts);
		assertEquals(0, plugin.getLifetime().rewardCounts(RareReward.GARLAND).attempts);
		message(gift);
		message(gift);
		assertEquals(1, plugin.getLifetime().rewardCounts(RareReward.WHISTLE).dry);
		tick++;
		hopTo(443);
		message(gift);
		message("You feel a connection to the fox as if it wishes to travel with you...");
		loot(NpcID.GATHERING_EVENT_POACHERS_FOX_OUTDOORS, ItemID.FORESTRY_FOX_PET_WHISTLE);
		loot(NpcID.GATHERING_EVENT_POACHERS_FOX_OUTDOORS, ItemID.FORESTRY_FOX_PET_WHISTLE);
		tick++;
		loot(NpcID.GATHERING_EVENT_POACHERS_FOX_OUTDOORS, ItemID.FORESTRY_CURRENCY);
		plugin.resetSession();
		plugin.stopTracking();
		plugin.startTracking();
		RewardCounts fox = plugin.getLifetime().rewardCounts(RareReward.WHISTLE);
		assertEquals(2, fox.attempts);
		assertEquals(1, fox.drops);
		assertEquals(0, fox.dry);
		// The two positive signals may also arrive in reverse order.
		loot(NpcID.GATHERING_EVENT_ENCHANTED_RITUAL_DRYAD, ItemID.GATHERING_EVENT_ENCHANTED_RITUAL_GARLAND);
		message(ritual + " The Dryad has left you a gift...</col>");
		tick++;
		hopTo(444);
		message(ritual + " The Dryad has left you a gift...</col>");
		RewardCounts garland = plugin.getLifetime().rewardCounts(RareReward.GARLAND);
		assertEquals(2, garland.attempts);
		assertEquals(1, garland.drops);
		assertEquals(1, garland.dry);
		assertEquals(1 - Math.pow(29.0 / 30, 30), RewardCounts.chanceAtLeastOne(30, 30), 1e-12);
		switchProfile(SECOND_PROFILE);
		assertEquals(0, plugin.getLifetime().rewardCounts(RareReward.GARLAND).attempts);
	}

	@Test
	public void eggEstimateSkipsDestructionAndStunReplacementsUntilRewardedHandIn()
	{
		gameState = GameState.LOGGED_IN;
		plugin.startTracking();
		spawnForester();
		message(ChatMessageType.SPAM, EGG_RETRIEVAL);
		message(ChatMessageType.SPAM, EGG_RETRIEVAL);
		finishTick();
		assertEggCounts(1, 0, 1);

		// Loss and replacement have no Forester payout. Other NPCs' bark does not re-arm the roll.
		loot(NpcID.GATHERING_EVENT_PHEASANT, ItemID.FORESTRY_CURRENCY);
		loot(NpcID.GATHERING_EVENT_PHEASANT_FORESTER, ItemID.FORESTRY_PHEASANT_PET_EGG);
		message(ChatMessageType.SPAM, EGG_AND_FEATHER);
		finishTick();
		plugin.resetSession();
		message(ChatMessageType.SPAM, EGG_RETRIEVAL);
		finishTick();
		assertEggCounts(1, 0, 1);

		loot(NpcID.GATHERING_EVENT_PHEASANT_FORESTER, ItemID.FORESTRY_CURRENCY);
		finishTick();
		assertEggCounts(1, 0, 1);
		message(ChatMessageType.SPAM, EGG_AND_FEATHER);
		finishTick();
		assertEggCounts(2, 0, 2);
	}

	@Test
	public void eggEstimateSkipsIneligibleRetrievalsAndStartsFreshAtNewForester()
	{
		gameState = GameState.LOGGED_IN;
		plugin.startTracking();
		NPC ineligibleForester = spawnForester();
		message(INELIGIBLE);
		message(ChatMessageType.SPAM, EGG_RETRIEVAL);
		finishTick();
		message(ChatMessageType.SPAM, EGG_RETRIEVAL);
		finishTick();
		assertEggCounts(0, 0, 0);

		plugin.onNpcDespawned(new NpcDespawned(ineligibleForester));
		ineligibleForester = spawnForester();
		message(ChatMessageType.SPAM, EGG_RETRIEVAL);
		message(INELIGIBLE);
		finishTick();
		assertEggCounts(0, 0, 0);

		plugin.onNpcDespawned(new NpcDespawned(ineligibleForester));
		NPC first = spawnForester();
		message(ChatMessageType.SPAM, EGG_RETRIEVAL);
		finishTick();
		plugin.onNpcSpawned(new NpcSpawned(first));
		message(ChatMessageType.SPAM, EGG_RETRIEVAL);
		finishTick();
		assertEggCounts(1, 0, 1);

		// Back-to-back events can change Foresters before the general event tracker sees an empty tick.
		plugin.onNpcDespawned(new NpcDespawned(first));
		spawnForester(first.getIndex());
		message(ChatMessageType.SPAM, EGG_RETRIEVAL);
		finishTick();
		assertEggCounts(2, 0, 2);
		plugin.stopTracking();
		plugin.startTracking();
		assertEggCounts(2, 0, 2);
		switchProfile(SECOND_PROFILE);
		assertEggCounts(0, 0, 0);
	}

	@Test
	public void eggEstimateCountsAFreshEligibleEventAfterHopping()
	{
		gameState = GameState.LOGGED_IN;
		plugin.startTracking();
		spawnForester(42);
		retrieveEgg();

		// The same NPC index and tile on a different world identify a different event.
		hopTo(443);
		spawnForester(42);
		retrieveEgg();
		assertEggCounts(2, 0, 2);

		hopTo(444);
		spawnForester(42);
		retrieveEgg();
		assertEggCounts(2, 0, 2);
	}

	@Test
	public void eggEstimatePreservesTheSpentRollWhenReturningToTheSameEvent()
	{
		gameState = GameState.LOGGED_IN;
		plugin.startTracking();
		spawnForester(42);
		retrieveEgg();
		assertEggCounts(1, 0, 1);

		// A stun removed the egg without a payout. RuneLite then recreated the same Forester.
		message("The nest's inhabitant attacks you, causing you to drop all your pheasant eggs.");
		hopTo(443);
		hopTo(444);
		spawnForester(42);
		retrieveEgg();
		assertEggCounts(1, 0, 1);

		loot(NpcID.GATHERING_EVENT_PHEASANT_FORESTER, ItemID.FORESTRY_CURRENCY);
		finishTick();
		retrieveEgg();
		assertEggCounts(2, 0, 2);
	}

	@Test
	public void eggEstimatePreservesAOneTimeWarningWhenReturningToTheSameEvent()
	{
		gameState = GameState.LOGGED_IN;
		plugin.startTracking();
		spawnForester(42);
		message(INELIGIBLE);
		retrieveEgg();
		assertEggCounts(0, 0, 0);

		hopTo(443);
		hopTo(444);
		spawnForester(42);
		retrieveEgg();
		assertEggCounts(0, 0, 0);
	}

	@Test
	public void eggEstimateDoesNotRestoreAnExpiredForesterSlot()
	{
		gameState = GameState.LOGGED_IN;
		plugin.startTracking();
		spawnForester(42);
		retrieveEgg();
		hopTo(443);

		// The old event has had time to finish while its world was unobserved.
		tick += 240;
		hopTo(444);
		spawnForester(42);
		retrieveEgg();
		assertEggCounts(2, 0, 2);
	}

	@Test
	public void eggEstimateKeepsTheRollWhenTheSameSceneReloads()
	{
		gameState = GameState.LOGGED_IN;
		plugin.startTracking();
		spawnForester(42);
		retrieveEgg();

		changeGameState(GameState.LOADING);
		spawnForester(42);
		changeGameState(GameState.LOGGED_IN);
		retrieveEgg();
		assertEggCounts(1, 0, 1);
	}

	@Test
	public void eggEstimateWaitsOneTickForTheReturningForester()
	{
		gameState = GameState.LOGGED_IN;
		plugin.startTracking();
		spawnForester(42);
		retrieveEgg();

		hopTo(443);
		hopTo(444);
		retrieveEgg();
		spawnForester(42);
		finishTick();
		assertEggCounts(1, 0, 1);
	}

	@Test
	public void eggEstimateKeepsARewardedHandInReceivedBeforeTheReturningForester()
	{
		gameState = GameState.LOGGED_IN;
		plugin.startTracking();
		spawnForester(42);
		retrieveEgg();

		hopTo(443);
		hopTo(444);
		loot(NpcID.GATHERING_EVENT_PHEASANT_FORESTER, ItemID.FORESTRY_CURRENCY);
		finishTick();
		spawnForester(42);
		retrieveEgg();
		assertEggCounts(2, 0, 2);
	}

	@Test
	public void eggEstimateSettlesKnownPickupAndWarningBeforeHopping()
	{
		gameState = GameState.LOGGED_IN;
		plugin.startTracking();
		spawnForester(42);
		message(ChatMessageType.SPAM, EGG_RETRIEVAL);
		hopTo(443);
		hopTo(444);
		NPC returned = spawnForester(42);
		retrieveEgg();
		assertEggCounts(1, 0, 1);

		plugin.onNpcDespawned(new NpcDespawned(returned));
		spawnForester(43);
		message(ChatMessageType.SPAM, EGG_RETRIEVAL);
		message(INELIGIBLE);
		hopTo(443);
		hopTo(444);
		spawnForester(43);
		retrieveEgg();
		assertEggCounts(1, 0, 1);
	}

	@Test
	public void eggEstimateMatchesTheFirstWarningWhenChatPrecedesTheForester()
	{
		gameState = GameState.LOGGED_IN;
		plugin.startTracking();
		message(INELIGIBLE);
		message(ChatMessageType.SPAM, EGG_RETRIEVAL);
		spawnForester(42);
		finishTick();
		retrieveEgg();
		assertEggCounts(0, 0, 0);
	}

	@Test
	public void delayedEggPickupAndNaturalAwardSettleOnTheirOriginalTick()
	{
		gameState = GameState.LOGGED_IN;
		plugin.startTracking();
		message(ChatMessageType.SPAM, EGG_RETRIEVAL);
		loot(NpcID.GATHERING_EVENT_PHEASANT, ItemID.FORESTRY_PHEASANT_PET_EGG);
		finishTick();
		spawnForester(42);
		finishTick();
		assertEggCounts(1, 1, 0);
	}

	@Test
	public void eggEstimateUsesTheClickedNestWhenAnotherForesterAppears()
	{
		gameState = GameState.LOGGED_IN;
		plugin.startTracking();
		WorldPoint other = new WorldPoint(2759, 3480, 0);
		spawnForester(42);
		clickNest(FORESTER_TILE);
		finishTick();
		assertEggCounts(0, 0, 0);

		spawnForester(43, other);
		retrieveEgg();
		assertEggCounts(1, 0, 1);
		clickNest(FORESTER_TILE);
		retrieveEgg();
		assertEggCounts(1, 0, 1);
		clickNest(other);
		retrieveEgg();
		assertEggCounts(2, 0, 2);
	}

	@Test
	public void eggEstimateWaitsForTheClickedNestsForesterWhileAnotherIsVisible()
	{
		gameState = GameState.LOGGED_IN;
		plugin.startTracking();
		WorldPoint other = new WorldPoint(2759, 3480, 0);
		spawnForester(42);
		retrieveEgg();

		clickNest(other);
		retrieveEgg();
		assertEggCounts(1, 0, 1);
		spawnForester(43, other);
		finishTick();
		assertEggCounts(2, 0, 2);
	}

	@Test
	public void eggWarningAndHandInApplyOnlyToTheirOwnForesters()
	{
		gameState = GameState.LOGGED_IN;
		plugin.startTracking();
		WorldPoint other = new WorldPoint(2759, 3480, 0);
		spawnForester(42);
		retrieveEgg();
		NPC otherForester = spawnForester(43, other);

		clickNest(other);
		message(INELIGIBLE);
		retrieveEgg();
		clickNest(FORESTER_TILE);
		retrieveEgg();
		assertEggCounts(1, 0, 1);

		hopTo(443);
		hopTo(444);
		spawnForester(42);
		otherForester = spawnForester(otherForester.getIndex(), other);
		clickNest(other);
		retrieveEgg();
		assertEggCounts(1, 0, 1);

		clickForester(otherForester);
		loot(NpcID.GATHERING_EVENT_PHEASANT_FORESTER, ItemID.FORESTRY_CURRENCY);
		clickNest(FORESTER_TILE);
		retrieveEgg();
		assertEggCounts(1, 0, 1);
	}

	@Test
	public void eggHandInAndPickupCanBelongToDifferentEventsInTheSameTick()
	{
		gameState = GameState.LOGGED_IN;
		plugin.startTracking();
		WorldPoint other = new WorldPoint(2759, 3480, 0);
		spawnForester(42);
		retrieveEgg();
		NPC otherForester = spawnForester(43, other);
		clickNest(other);
		retrieveEgg();

		clickForester(otherForester);
		loot(NpcID.GATHERING_EVENT_PHEASANT_FORESTER, ItemID.FORESTRY_CURRENCY);
		clickNest(FORESTER_TILE);
		retrieveEgg();
		assertEggCounts(2, 0, 2);
		clickNest(other);
		retrieveEgg();
		assertEggCounts(3, 0, 3);

		clickNest(FORESTER_TILE);
		message(ChatMessageType.SPAM, EGG_RETRIEVAL);
		clickForester(otherForester);
		loot(NpcID.GATHERING_EVENT_PHEASANT_FORESTER, ItemID.FORESTRY_CURRENCY);
		finishTick();
		assertEggCounts(3, 0, 3);
		clickNest(other);
		retrieveEgg();
		assertEggCounts(4, 0, 4);
	}

	@Test
	public void eggEstimateDoesNotUseAStaleClickToChooseBetweenEvents()
	{
		gameState = GameState.LOGGED_IN;
		plugin.startTracking();
		spawnForester(42);
		spawnForester(43, new WorldPoint(2759, 3480, 0));
		clickNest(FORESTER_TILE);
		tick += 20;
		retrieveEgg();
		assertEggCounts(0, 0, 0);
	}

	@Test
	public void eggEstimateSkipsAnAmbiguousPickupAndStillRecordsNaturalLoot()
	{
		gameState = GameState.LOGGED_IN;
		plugin.startTracking();
		spawnForester(42);
		NPC other = spawnForester(43, new WorldPoint(2737, 3480, 0));
		retrieveEgg();
		assertEggCounts(0, 0, 0);

		clickNest(new WorldPoint(2731, 3480, 0));
		message(ChatMessageType.SPAM, EGG_RETRIEVAL);
		plugin.onNpcDespawned(new NpcDespawned(other));
		loot(NpcID.GATHERING_EVENT_PHEASANT, ItemID.FORESTRY_PHEASANT_PET_EGG);
		finishTick();
		assertEggCounts(0, 1, 0);
	}

	@Test
	public void eggEstimateLeavesUnobservedForesterUncountedAfterTheWait()
	{
		gameState = GameState.LOGGED_IN;
		plugin.startTracking();
		retrieveEgg();
		finishTick();
		assertEggCounts(0, 0, 0);
		spawnForester(42);
		retrieveEgg();
		assertEggCounts(1, 0, 1);
	}

	@Test
	public void confirmedEggAwardIsSavedForThePriorProfileBeforeTheNextTick()
	{
		gameState = GameState.LOGGED_IN;
		plugin.startTracking();
		loot(NpcID.GATHERING_EVENT_PHEASANT, ItemID.FORESTRY_PHEASANT_PET_EGG);
		switchProfile(SECOND_PROFILE);
		assertEggCounts(0, 0, 0);
		assertEquals(1, savedLifetime(FIRST_PROFILE).rewardCounts(RareReward.EGG).drops);
	}

	@Test
	public void eggCountsNaturalDropsIndependentlyAndClearsDryOnTheAwardTick()
	{
		gameState = GameState.LOGGED_IN;
		plugin.startTracking();
		spawnForester();
		loot(NpcID.GATHERING_EVENT_PHEASANT, ItemID.FORESTRY_PHEASANT_PET_EGG);
		finishTick();
		assertEggCounts(0, 1, 0);

		loot(NpcID.GATHERING_EVENT_PHEASANT_FORESTER, ItemID.FORESTRY_PHEASANT_PET_EGG);
		message(ChatMessageType.SPAM, EGG_RETRIEVAL);
		finishTick();
		assertEggCounts(1, 1, 1);
		loot(NpcID.GATHERING_EVENT_PHEASANT_FORESTER, ItemID.FORESTRY_CURRENCY);
		finishTick();
		message(ChatMessageType.SPAM, EGG_AND_FEATHER);
		message("New item added to your collection log: Golden pheasant egg");
		loot(NpcID.GATHERING_EVENT_PHEASANT, ItemID.FORESTRY_PHEASANT_PET_EGG);
		loot(NpcID.GATHERING_EVENT_PHEASANT, ItemID.FORESTRY_PHEASANT_PET_EGG);
		finishTick();
		assertEggCounts(2, 2, 0);

		worlds.add(WorldType.SEASONAL);
		spawnForester();
		message(ChatMessageType.SPAM, EGG_RETRIEVAL);
		loot(NpcID.GATHERING_EVENT_PHEASANT, ItemID.FORESTRY_PHEASANT_PET_EGG);
		finishTick();
		assertEggCounts(2, 2, 0);
	}

	@Test
	public void eggOddsUseTheRoundedWikiRate()
	{
		int denominator = RareReward.EGG.rollDenominator;
		assertEquals(1500, denominator);
		assertEquals(1.0 / 1500, RewardCounts.chanceAtLeastOne(1, denominator), 1e-12);
		assertEquals(Math.pow(1499.0 / 1500, 1500), RewardCounts.chanceOfNone(1500, denominator), 1e-12);
	}

	private void logCut()
	{
		plugin.onChatMessage(new ChatMessage(null, ChatMessageType.SPAM, "", LOG_MESSAGE, "", 0));
	}

	private void woodcuttingXp(int xp)
	{
		plugin.onStatChanged(new StatChanged(Skill.WOODCUTTING, xp, 1, 1));
	}

	private static final class MemoryProfileStore implements ForestryProfileStore
	{
		final Map<String, Map<String, String>> snapshots = new HashMap<>();
		String activeProfile = FIRST_PROFILE;
		int writes;

		@Override
		public String activeProfile()
		{
			return activeProfile;
		}

		@Override
		public String read(String profile, String key)
		{
			return snapshots.getOrDefault(profile, Map.of()).get(key);
		}

		@Override
		public Integer readInt(String profile, String key)
		{
			String value = read(profile, key);
			return value == null ? null : Integer.valueOf(value);
		}

		@Override
		public void write(String profile, String key, String value)
		{
			snapshots.computeIfAbsent(profile, ignored -> new HashMap<>()).put(key, value);
			writes++;
		}

		@Override
		public void remove(String profile, String key)
		{
			snapshots.get(profile).remove(key);
			writes++;
		}

		@Override
		public void flush()
		{
		}
	}
}

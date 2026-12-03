package com.forestrytracker;

import com.google.gson.Gson;
import com.google.gson.JsonObject;
import java.lang.reflect.Proxy;
import java.time.LocalDate;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ScheduledThreadPoolExecutor;
import net.runelite.api.ActorSpotAnim;
import net.runelite.api.ChatMessageType;
import net.runelite.api.Client;
import net.runelite.api.Experience;
import net.runelite.api.GameState;
import net.runelite.api.Item;
import net.runelite.api.ItemContainer;
import net.runelite.api.IterableHashTable;
import net.runelite.api.Player;
import net.runelite.api.Skill;
import net.runelite.api.events.ChatMessage;
import net.runelite.api.events.GameStateChanged;
import net.runelite.api.events.GameTick;
import net.runelite.api.events.GraphicChanged;
import net.runelite.api.events.StatChanged;
import net.runelite.api.gameval.AnimationID;
import net.runelite.api.gameval.InventoryID;
import net.runelite.api.gameval.ItemID;
import net.runelite.api.gameval.SpotanimID;
import net.runelite.client.events.RuneScapeProfileChanged;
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
	private GameState gameState = GameState.LOADING;
	private int tick;
	private int animation = -1;
	private int firemakingXp = 1_000;
	private int smokeStart = 0;
	private boolean carriesInfernal;
	private Player player;

	@Before
	public void setUp()
	{
		ActorSpotAnim smoke = (ActorSpotAnim) Proxy.newProxyInstance(ActorSpotAnim.class.getClassLoader(),
			new Class<?>[]{ActorSpotAnim.class}, (proxy, method, args) ->
				method.getName().equals("getId") ? SpotanimID.SMOKEPUFF : smokeStart);
		IterableHashTable<?> graphics = (IterableHashTable<?>) Proxy.newProxyInstance(
			IterableHashTable.class.getClassLoader(), new Class<?>[]{IterableHashTable.class},
			(proxy, method, args) -> List.of(smoke).iterator());
		player = (Player) Proxy.newProxyInstance(Player.class.getClassLoader(), new Class<?>[]{Player.class},
			(proxy, method, args) -> method.getName().equals("getSpotAnims") ? graphics : animation);
		ItemContainer inventory = (ItemContainer) Proxy.newProxyInstance(ItemContainer.class.getClassLoader(),
			new Class<?>[]{ItemContainer.class}, (proxy, method, args) ->
				carriesInfernal ? new Item[]{new Item(ItemID.INFERNAL_AXE, 1)} : new Item[0]);
		Client client = (Client) Proxy.newProxyInstance(Client.class.getClassLoader(), new Class<?>[]{Client.class},
			(proxy, method, args) ->
			{
				switch (method.getName())
				{
					case "getGameState":
						return gameState;
					case "getLocalPlayer":
						return player;
					case "getTickCount":
						return tick;
					case "getSkillExperience":
						return args[0] == Skill.FIREMAKING ? firemakingXp : 1_000;
					case "getItemContainer":
						return (int) args[0] == InventoryID.INV ? inventory : null;
					default:
						throw new UnsupportedOperationException(method.getName());
				}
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

	@Test
	public void bonusLogsPersistBySourceAndContributeToTheTotal()
	{
		Map<String, String> saved = store.snapshots.get(FIRST_PROFILE);
		for (String key : saved.keySet())
		{
			JsonObject previousFormat = gson.fromJson(saved.get(key), JsonObject.class);
			previousFormat.remove("bonusLogs");
			saved.put(key, gson.toJson(previousFormat));
		}
		gameState = GameState.LOGGED_IN;
		plugin.startTracking();
		assertEquals(0, plugin.getLifetime().getBonusLogs(BonusLog.NATURE_OFFERINGS));
		assertEquals(0, plugin.getSession().getBonusLogs(BonusLog.KANDARIN_HEADGEAR));

		woodcuttingXp(1_000);
		woodcuttingXp(1_282);
		assertStats(500, 20);
		assertEquals(282, plugin.getLifetime().getXp());
		assertEquals(282, plugin.getSession().getXpGained());

		plugin.onChatMessage(new ChatMessage(null, ChatMessageType.MESBOX, "", LOG_MESSAGE, "", 0));
		plugin.onChatMessage(new ChatMessage(null, ChatMessageType.SPAM, "",
			"<col=0000ff>The nature offerings enabled you to chop an extra log.</col>", "", 0));
		plugin.onChatMessage(new ChatMessage(null, ChatMessageType.SPAM, "",
			"Your Kandarin headgear provides you with an additional log.", "", 0));
		plugin.stopTracking();
		plugin.startTracking();

		assertStats(503, 23);
		assertEquals(501, plugin.getLifetime().getLogsByType().get("Willow logs").intValue());
		assertEquals(21, plugin.getSession().getLogsByType().get("Willow logs").intValue());
		assertEquals(3, plugin.getLifetime().getDays().get(LocalDate.now().toString()).logs);
		assertEquals(23, plugin.getSession().getTimeline().stream().mapToInt(bucket -> bucket.logs).sum());
		for (BonusLog source : BonusLog.values())
		{
			assertEquals(1, plugin.getLifetime().getBonusLogs(source));
			assertEquals(1, plugin.getSession().getBonusLogs(source));
		}

		plugin.resetSession();
		assertNull(plugin.getSession());
		assertEquals(1, plugin.getLifetime().getBonusLogs(BonusLog.NATURE_OFFERINGS));
		plugin.resetLifetime();
		assertEquals(0, plugin.getLifetime().getBonusLogs(BonusLog.NATURE_OFFERINGS));
		assertEquals(0, plugin.getLifetime().getBonusLogs(BonusLog.KANDARIN_HEADGEAR));
	}

	@Test
	public void infernalChopKeepsItsBonusButExcludesTheBurnFromReceivedLogs()
	{
		gameState = GameState.LOGGED_IN;
		plugin.startTracking();
		plugin.onGameTick(new GameTick());
		tick++;
		animation = AnimationID.HUMAN_WOODCUTTING_INFERNAL_AXE;
		plugin.onChatMessage(new ChatMessage(null, ChatMessageType.SPAM, "", "You get some logs.", "", 0));
		plugin.onChatMessage(new ChatMessage(null, ChatMessageType.SPAM, "",
			"Your Kandarin headgear provides you with an additional log.", "", 0));
		animation = -1;
		plugin.onStatChanged(new StatChanged(Skill.FIREMAKING, 1_020, 1, 1));
		plugin.onGameTick(new GameTick());
		plugin.stopTracking();
		plugin.startTracking();

		assertStats(501, 21);
		assertEquals(1, plugin.getSession().getBurnedLogs());
		assertEquals(20, plugin.getSession().getInfernalFiremakingXp());
		assertEquals(1, plugin.getLifetime().getBurnedLogs());
		assertEquals(20, plugin.getLifetime().getInfernalFiremakingXp());
		assertEquals(1, plugin.getLifetime().getBonusLogs(BonusLog.KANDARIN_HEADGEAR));
		assertEquals(0, plugin.getSession().getLogsByType().getOrDefault("Logs", 0).intValue());
		assertEquals(0, plugin.getLifetime().getLogsByType().getOrDefault("Logs", 0).intValue());
		assertEquals(21, plugin.getSession().getTimeline().stream().mapToInt(bucket -> bucket.logs).sum());
		assertEquals(501, plugin.getLifetime().getDays().values().stream().mapToInt(day -> day.logs).sum());
		plugin.resetSession();
		assertNull(plugin.getSession());
		assertEquals(1, plugin.getLifetime().getBurnedLogs());
		plugin.resetLifetime();
		assertEquals(0, plugin.getLifetime().getBurnedLogs());
		assertEquals(0, plugin.getLifetime().getInfernalFiremakingXp());
	}

	@Test
	public void replaysTheCarriedInfernalBurnWithFlatXpAndKeepsAnIndependentBonus()
	{
		gameState = GameState.LOGGED_IN;
		firemakingXp = Experience.MAX_SKILL_XP;
		carriesInfernal = true;
		plugin.startTracking();
		plugin.onGameTick(new GameTick());

		tick = 463;
		animation = AnimationID.HUMAN_WOODCUTTING_INFERNAL_AXE;
		plugin.onChatMessage(new ChatMessage(null, ChatMessageType.SPAM, "", "You get some logs.", "", 0));
		GraphicChanged graphic = new GraphicChanged();
		graphic.setActor(player);
		smokeStart = 93049;
		plugin.onGraphicChanged(graphic);
		plugin.onGraphicChanged(graphic);
		animation = -1;
		plugin.onStatChanged(new StatChanged(Skill.FIREMAKING, firemakingXp, 99, 99));
		plugin.onChatMessage(new ChatMessage(null, ChatMessageType.SPAM, "",
			"Your Kandarin headgear provides you with an additional log.", "", 0));
		plugin.onGameTick(new GameTick());

		assertStats(501, 21);
		assertEquals(1, plugin.getSession().getBurnedLogs());
		assertEquals(1, plugin.getLifetime().getBurnedLogs());
		assertEquals(0, plugin.getSession().getInfernalFiremakingXp());
		assertEquals(0, plugin.getLifetime().getInfernalFiremakingXp());
		assertEquals(1, plugin.getLifetime().getBonusLogs(BonusLog.KANDARIN_HEADGEAR));

		tick++;
		animation = AnimationID.HUMAN_WOODCUTTING_INFERNAL_AXE;
		plugin.onChatMessage(new ChatMessage(null, ChatMessageType.SPAM, "", "You get some logs.", "", 0));
		plugin.onGraphicChanged(graphic);
		plugin.onGameTick(new GameTick());
		assertStats(502, 22);
		assertEquals(1, plugin.getLifetime().getBurnedLogs());

		tick++;
		carriesInfernal = false;
		smokeStart++;
		plugin.onChatMessage(new ChatMessage(null, ChatMessageType.SPAM, "", "You get some logs.", "", 0));
		plugin.onGraphicChanged(graphic);
		plugin.onGameTick(new GameTick());
		assertStats(503, 23);
		assertEquals(1, plugin.getLifetime().getBurnedLogs());
	}

	@Test
	public void clippedInfernalXpAtTheCapCountsTheBurnAndKeepsTheBonus()
	{
		replaySmallInfernalXpGain(Experience.MAX_SKILL_XP - 5, true);

		assertStats(501, 21);
		assertEquals(1, plugin.getSession().getBurnedLogs());
		assertEquals(1, plugin.getLifetime().getBurnedLogs());
		assertEquals(5, plugin.getSession().getInfernalFiremakingXp());
		assertEquals(5, plugin.getLifetime().getInfernalFiremakingXp());
		assertEquals(1, plugin.getSession().getBonusLogs(BonusLog.KANDARIN_HEADGEAR));
		assertEquals(1, plugin.getLifetime().getBonusLogs(BonusLog.KANDARIN_HEADGEAR));
	}

	@Test
	public void smallXpGainWithSmokeBelowTheCapDoesNotCountAsABurn()
	{
		replaySmallInfernalXpGain(Experience.MAX_SKILL_XP - 6, true);

		assertStats(502, 22);
		assertEquals(0, plugin.getSession().getBurnedLogs());
		assertEquals(0, plugin.getLifetime().getBurnedLogs());
	}

	@Test
	public void smallXpGainReachingTheCapWithoutSmokeDoesNotCountAsABurn()
	{
		replaySmallInfernalXpGain(Experience.MAX_SKILL_XP - 5, false);

		assertStats(502, 22);
		assertEquals(0, plugin.getSession().getBurnedLogs());
		assertEquals(0, plugin.getLifetime().getBurnedLogs());
	}

	private void replaySmallInfernalXpGain(int startingXp, boolean withSmoke)
	{
		gameState = GameState.LOGGED_IN;
		firemakingXp = startingXp;
		carriesInfernal = true;
		plugin.startTracking();
		plugin.onGameTick(new GameTick());

		tick++;
		animation = AnimationID.HUMAN_WOODCUTTING_INFERNAL_AXE;
		plugin.onChatMessage(new ChatMessage(null, ChatMessageType.SPAM, "", "You get some logs.", "", 0));
		if (withSmoke)
		{
			smokeStart = 93049;
			GraphicChanged graphic = new GraphicChanged();
			graphic.setActor(player);
			plugin.onGraphicChanged(graphic);
		}
		plugin.onChatMessage(new ChatMessage(null, ChatMessageType.SPAM, "",
			"Your Kandarin headgear provides you with an additional log.", "", 0));
		firemakingXp += 5;
		plugin.onStatChanged(new StatChanged(Skill.FIREMAKING, firemakingXp, 99, 99));
		plugin.onGameTick(new GameTick());
	}

	@Test
	public void fellingCleanCutPersistsAndOnlyTheBonusAddsToReceivedLogs()
	{
		gameState = GameState.LOGGED_IN;
		plugin.startTracking();
		plugin.onChatMessage(new ChatMessage(null, ChatMessageType.SPAM, "",
			"You consume a Forester's ration to fuel a mighty chop.", "", 0));
		plugin.onChatMessage(new ChatMessage(null, ChatMessageType.PUBLICCHAT, "",
			"You strike a clean cut without gathering any material.", "", 0));
		plugin.onChatMessage(new ChatMessage(null, ChatMessageType.MESBOX, "",
			"You strike a clean cut without gathering any material.", "", 0));
		plugin.onChatMessage(new ChatMessage(null, ChatMessageType.SPAM, "",
			"The nature offerings enabled you to chop an extra log.", "", 0));
		plugin.stopTracking();
		plugin.startTracking();

		assertStats(501, 21);
		assertEquals(1, plugin.getSession().getFellingNoLogChops());
		assertEquals(1, plugin.getLifetime().getFellingNoLogChops());
		assertEquals(1, plugin.getSession().getBonusLogs(BonusLog.NATURE_OFFERINGS));
		assertEquals(1, plugin.getLifetime().getBonusLogs(BonusLog.NATURE_OFFERINGS));
		plugin.onChatMessage(new ChatMessage(null, ChatMessageType.SPAM, "", "You get some mushrooms.", "", 0));
		assertStats(501, 21);
		assertEquals(1, plugin.getSession().getMushrooms());
		assertEquals(1, plugin.getLifetime().getMushrooms());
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

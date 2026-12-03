package com.forestrytracker;

import com.google.gson.Gson;
import java.lang.reflect.Proxy;
import java.util.ArrayDeque;
import java.util.Deque;
import java.util.HashMap;
import java.util.Map;
import java.util.concurrent.ScheduledThreadPoolExecutor;
import net.runelite.api.ChatMessageType;
import net.runelite.api.Client;
import net.runelite.api.GameState;
import net.runelite.api.Skill;
import net.runelite.api.events.ChatMessage;
import net.runelite.api.events.GameStateChanged;
import net.runelite.api.events.GameTick;
import net.runelite.api.events.StatChanged;
import net.runelite.client.callback.ClientThread;
import net.runelite.client.events.RuneScapeProfileChanged;
import org.junit.After;
import org.junit.Before;
import org.junit.Test;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertSame;
import static org.junit.Assert.assertTrue;

public class ForestryTrackerPluginProfileTest
{
	private static final String FIRST_PROFILE = "first";
	private static final String SECOND_PROFILE = "second";
	private static final String LIFETIME_KEY = "lifetime";
	private static final String SESSION_KEY = "session";
	private static final String LOG_MESSAGE = "You get some willow logs.";
	private static final String FIRST_DAY = "2026-11-26";
	private static final String SECOND_DAY = "2026-11-27";

	private final Gson gson = new Gson();
	private final MemoryProfileStore store = new MemoryProfileStore();
	private final ForestryTrackerPlugin plugin = new ForestryTrackerPlugin();
	private final Deque<Runnable> queuedResets = new ArrayDeque<>();
	private final ClientThread clientThread = new ClientThread()
	{
		@Override
		public void invokeLater(Runnable action)
		{
			queuedResets.addLast(action);
		}
	};
	private final ScheduledThreadPoolExecutor executor = new ScheduledThreadPoolExecutor(1)
	{
		@Override
		public void execute(Runnable command)
		{
			command.run();
		}
	};
	private GameState gameState = GameState.LOADING;

	@Before
	public void setUp()
	{
		Client client = (Client) Proxy.newProxyInstance(Client.class.getClassLoader(), new Class<?>[]{Client.class},
			(proxy, method, args) ->
			{
				if (method.getName().equals("getGameState"))
				{
					return gameState;
				}
				throw new UnsupportedOperationException(method.getName());
			});
		plugin.configureTracking(client, clientThread, store, new ForestryTrackerConfig() {}, gson, executor);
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
		for (ForestryTrackerPlugin.ResetScope scope : ForestryTrackerPlugin.ResetScope.values())
		{
			plugin.requestReset(scope, () ->
			{
				throw new AssertionError("No character is ready to reset");
			});
		}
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
	public void sessionResetClearsOnlySessionAndSurvivesReload()
	{
		startWithPopulatedResetProfiles();
		Map<String, String> first = Map.copyOf(store.snapshots.get(FIRST_PROFILE));
		Map<String, String> second = Map.copyOf(store.snapshots.get(SECOND_PROFILE));
		ForestrySession session = plugin.getSession();

		plugin.requestReset(ForestryTrackerPlugin.ResetScope.SESSION, () -> true);
		assertUnchangedProfiles(first, second);
		assertSame(session, plugin.getSession());
		assertEquals(1, queuedResets.size());
		queuedResets.removeFirst().run();

		assertNull(plugin.getSession());
		assertNull(store.read(FIRST_PROFILE, SESSION_KEY));
		assertEquals(first.get(LIFETIME_KEY), gson.toJson(plugin.getLifetime()));
		assertEquals(first.get(LIFETIME_KEY), store.read(FIRST_PROFILE, LIFETIME_KEY));
		assertEquals(second, store.snapshots.get(SECOND_PROFILE));

		plugin.stopTracking();
		plugin.startTracking();
		assertNull(plugin.getSession());
		assertEquals(first.get(LIFETIME_KEY), gson.toJson(plugin.getLifetime()));
	}

	@Test
	public void lifetimeResetClearsTotalsBreakdownsAndDailyHistoryAndSurvivesReload()
	{
		startWithPopulatedResetProfiles();
		Map<String, String> first = Map.copyOf(store.snapshots.get(FIRST_PROFILE));
		Map<String, String> second = Map.copyOf(store.snapshots.get(SECOND_PROFILE));
		ForestrySession session = plugin.getSession();
		String emptyLifetime = gson.toJson(new LifetimeStats());

		plugin.requestReset(ForestryTrackerPlugin.ResetScope.LIFETIME, () -> true);
		assertUnchangedProfiles(first, second);
		assertEquals(first.get(LIFETIME_KEY), gson.toJson(plugin.getLifetime()));
		assertEquals(1, queuedResets.size());
		queuedResets.removeFirst().run();

		assertEquals(emptyLifetime, gson.toJson(plugin.getLifetime()));
		assertSame(session, plugin.getSession());
		assertEquals(first.get(SESSION_KEY), gson.toJson(session.toState()));
		assertEquals(emptyLifetime, store.read(FIRST_PROFILE, LIFETIME_KEY));
		assertEquals(first.get(SESSION_KEY), store.read(FIRST_PROFILE, SESSION_KEY));
		assertEquals(second, store.snapshots.get(SECOND_PROFILE));

		plugin.stopTracking();
		plugin.startTracking();
		assertEquals(emptyLifetime, gson.toJson(plugin.getLifetime()));
		assertEquals(first.get(SESSION_KEY), gson.toJson(plugin.getSession().toState()));
	}

	@Test
	public void cancellingEitherResetLeavesBothProfilesUntouched()
	{
		startWithPopulatedResetProfiles();
		Map<String, String> first = Map.copyOf(store.snapshots.get(FIRST_PROFILE));
		Map<String, String> second = Map.copyOf(store.snapshots.get(SECOND_PROFILE));
		ForestrySession session = plugin.getSession();

		for (ForestryTrackerPlugin.ResetScope scope : ForestryTrackerPlugin.ResetScope.values())
		{
			plugin.requestReset(scope, () -> false);
		}

		assertTrue(queuedResets.isEmpty());
		assertEquals(first.get(LIFETIME_KEY), gson.toJson(plugin.getLifetime()));
		assertSame(session, plugin.getSession());
		plugin.stopTracking();
		assertUnchangedProfiles(first, second);
	}

	@Test
	public void confirmationRetainsTheProfileFromBeforeTheDialogOpened()
	{
		startWithPopulatedResetProfiles();
		Map<String, String> first = Map.copyOf(store.snapshots.get(FIRST_PROFILE));
		Map<String, String> second = Map.copyOf(store.snapshots.get(SECOND_PROFILE));

		for (ForestryTrackerPlugin.ResetScope scope : ForestryTrackerPlugin.ResetScope.values())
		{
			plugin.requestReset(scope, () ->
			{
				switchProfile(SECOND_PROFILE);
				return true;
			});
			queuedResets.removeFirst().run();

			assertEquals(second.get(LIFETIME_KEY), gson.toJson(plugin.getLifetime()));
			assertEquals(second.get(SESSION_KEY), gson.toJson(plugin.getSession().toState()));
			switchProfile(FIRST_PROFILE);
			assertEquals(first.get(LIFETIME_KEY), gson.toJson(plugin.getLifetime()));
			assertEquals(first.get(SESSION_KEY), gson.toJson(plugin.getSession().toState()));
			assertUnchangedProfiles(first, second);
		}
	}

	@Test
	public void queuedResetChecksTheSelectedProfileBeforeItsChangeNotification()
	{
		startWithPopulatedResetProfiles();
		Map<String, String> first = Map.copyOf(store.snapshots.get(FIRST_PROFILE));
		Map<String, String> second = Map.copyOf(store.snapshots.get(SECOND_PROFILE));

		for (ForestryTrackerPlugin.ResetScope scope : ForestryTrackerPlugin.ResetScope.values())
		{
			plugin.requestReset(scope, () -> true);
			store.activeProfile = SECOND_PROFILE;
			queuedResets.removeFirst().run();

			assertEquals(first.get(LIFETIME_KEY), gson.toJson(plugin.getLifetime()));
			assertEquals(first.get(SESSION_KEY), gson.toJson(plugin.getSession().toState()));
			plugin.onRuneScapeProfileChanged(new RuneScapeProfileChanged(FIRST_PROFILE, SECOND_PROFILE));
			assertEquals(second.get(LIFETIME_KEY), gson.toJson(plugin.getLifetime()));
			assertEquals(second.get(SESSION_KEY), gson.toJson(plugin.getSession().toState()));
			assertUnchangedProfiles(first, second);
			switchProfile(FIRST_PROFILE);
		}
	}

	private void assertUnchangedProfiles(Map<String, String> first, Map<String, String> second)
	{
		assertEquals(0, store.writes);
		assertEquals(first, store.snapshots.get(FIRST_PROFILE));
		assertEquals(second, store.snapshots.get(SECOND_PROFILE));
	}

	private void startWithPopulatedResetProfiles()
	{
		seedResetProfile(FIRST_PROFILE, 7, ForestryEvent.RISING_ROOTS, LeafType.OAK);
		seedResetProfile(SECOND_PROFILE, 13, ForestryEvent.BEE_HIVE, LeafType.YEW);
		gameState = GameState.LOGGED_IN;
		plugin.startTracking();
	}

	private void seedResetProfile(String profile, int amount, ForestryEvent event, LeafType leaf)
	{
		ForestrySession session = new ForestrySession();
		session.startEvent(event);
		session.addBark(amount);
		session.addLog("Willow logs");
		session.addLeaves(leaf, amount);
		session.addXp(amount * 10L);
		store.snapshots.put(profile, new HashMap<>(Map.of(
			LIFETIME_KEY, gson.toJson(resetFixture(amount, event)), SESSION_KEY, gson.toJson(session.toState()))));
	}

	private LifetimeStats resetFixture(int amount, ForestryEvent event)
	{
		LifetimeStats lifetime = new LifetimeStats();
		lifetime.addEvent(event, FIRST_DAY);
		lifetime.addEvent(ForestryEvent.LEPRECHAUN, SECOND_DAY);
		lifetime.addLeaves(LeafType.OAK, amount, FIRST_DAY);
		lifetime.addLeaves(LeafType.YEW, amount + 2, SECOND_DAY);
		lifetime.addLog("Willow logs", FIRST_DAY);
		lifetime.addLog("Yew logs", SECOND_DAY);
		lifetime.addXp(amount * 10L, FIRST_DAY);
		lifetime.addXp(amount * 20L, SECOND_DAY);
		lifetime.addBark(amount, event, FIRST_DAY);
		lifetime.addBark(amount + 1, ForestryEvent.LEPRECHAUN, SECOND_DAY);
		lifetime.addBark(amount + 2, null, SECOND_DAY);
		return lifetime;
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

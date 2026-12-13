package com.forestrytracker;

import com.google.gson.Gson;
import java.lang.reflect.Proxy;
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
	private static final String LEGACY_BARK_KEY = "lifetimeBark";
	private static final String SESSION_KEY = "session";
	private static final int LEGACY_BARK = 137;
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
	public void legacyOnlyProfileSavesLifetimeBarkDuringLoad()
	{
		seedLegacyOnlyProfile();
		Map<String, String> secondProfile = Map.copyOf(store.snapshots.get(SECOND_PROFILE));

		plugin.startTracking();

		assertEquals(LEGACY_BARK, plugin.getLifetime().getBark());
		assertEquals(LEGACY_BARK, savedLifetime(FIRST_PROFILE).getBark());
		assertEquals(0, savedLifetime(FIRST_PROFILE).getEventsSeen());
		assertEquals(0, savedLifetime(FIRST_PROFILE).getDays().size());
		assertNull(store.read(FIRST_PROFILE, LEGACY_BARK_KEY));
		assertNull(store.read(FIRST_PROFILE, SESSION_KEY));
		assertEquals(secondProfile, store.snapshots.get(SECOND_PROFILE));
	}

	@Test
	public void failedReplacementWritePreservesLegacyBarkForTheNextLoad()
	{
		seedLegacyOnlyProfile();
		store.failLifetimeWrite = true;

		plugin.startTracking();

		assertEquals(LEGACY_BARK, plugin.getLifetime().getBark());
		assertEquals(Integer.toString(LEGACY_BARK), store.read(FIRST_PROFILE, LEGACY_BARK_KEY));
		assertNull(store.read(FIRST_PROFILE, LIFETIME_KEY));
		plugin.stopTracking();
		store.failLifetimeWrite = false;

		plugin.startTracking();

		assertEquals(LEGACY_BARK, savedLifetime(FIRST_PROFILE).getBark());
		assertNull(store.read(FIRST_PROFILE, LEGACY_BARK_KEY));
	}

	@Test
	public void reloadAfterInterruptedCleanupKeepsTheSavedTotal()
	{
		seedLegacyOnlyProfile();
		store.failLegacyRemove = true;

		plugin.startTracking();

		assertEquals(LEGACY_BARK, savedLifetime(FIRST_PROFILE).getBark());
		assertEquals(Integer.toString(LEGACY_BARK), store.read(FIRST_PROFILE, LEGACY_BARK_KEY));
		String saved = store.read(FIRST_PROFILE, LIFETIME_KEY);
		plugin.stopTracking();
		store.failLegacyRemove = false;

		plugin.startTracking();

		assertEquals(LEGACY_BARK, plugin.getLifetime().getBark());
		assertEquals(saved, store.read(FIRST_PROFILE, LIFETIME_KEY));
		assertNull(store.read(FIRST_PROFILE, LEGACY_BARK_KEY));
		assertEquals(2, store.writes);
	}

	@Test
	public void repeatedLoadsAfterMigrationKeepOneTotalAndMakeNoFurtherWrites()
	{
		seedLegacyOnlyProfile();
		plugin.startTracking();
		String saved = store.read(FIRST_PROFILE, LIFETIME_KEY);

		for (int i = 0; i < 2; i++)
		{
			plugin.stopTracking();
			plugin.startTracking();

			assertEquals(LEGACY_BARK, plugin.getLifetime().getBark());
			assertEquals(saved, store.read(FIRST_PROFILE, LIFETIME_KEY));
			assertNull(store.read(FIRST_PROFILE, LEGACY_BARK_KEY));
		}
		assertEquals(2, store.writes);
	}

	@Test
	public void existingZeroBarkSnapshotTakesPrecedenceOverStaleLegacyBark()
	{
		store.snapshots.get(FIRST_PROFILE).put(LEGACY_BARK_KEY, Integer.toString(LEGACY_BARK));
		String saved = store.read(FIRST_PROFILE, LIFETIME_KEY);
		gameState = GameState.LOGGED_IN;

		plugin.startTracking();

		assertEquals(0, plugin.getLifetime().getBark());
		assertStats(500, 20);
		assertEquals(saved, store.read(FIRST_PROFILE, LIFETIME_KEY));
		assertNull(store.read(FIRST_PROFILE, LEGACY_BARK_KEY));
		assertEquals(1, store.writes);
	}

	private void seedLegacyOnlyProfile()
	{
		store.snapshots.put(FIRST_PROFILE, new HashMap<>(Map.of(LEGACY_BARK_KEY, Integer.toString(LEGACY_BARK))));
		gameState = GameState.LOGGED_IN;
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
		boolean failLifetimeWrite;
		boolean failLegacyRemove;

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
			if (failLifetimeWrite && LIFETIME_KEY.equals(key))
			{
				throw new IllegalStateException("Fixture lifetime write failed");
			}
			snapshots.computeIfAbsent(profile, ignored -> new HashMap<>()).put(key, value);
			writes++;
		}

		@Override
		public void remove(String profile, String key)
		{
			if (failLegacyRemove && LEGACY_BARK_KEY.equals(key))
			{
				throw new IllegalStateException("Fixture legacy cleanup was interrupted");
			}
			snapshots.get(profile).remove(key);
			writes++;
		}

		@Override
		public void flush()
		{
		}
	}
}

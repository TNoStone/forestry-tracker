package com.forestrytracker;

import com.google.gson.Gson;
import com.google.gson.JsonSyntaxException;
import com.google.inject.Provides;
import java.awt.image.BufferedImage;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.util.Collections;
import java.util.EnumMap;
import java.util.EnumSet;
import java.util.IdentityHashMap;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.concurrent.ScheduledExecutorService;
import java.util.function.Supplier;
import javax.inject.Inject;
import javax.swing.SwingUtilities;
import javax.swing.Timer;
import lombok.Getter;
import lombok.extern.slf4j.Slf4j;
import net.runelite.api.ChatMessageType;
import net.runelite.api.Client;
import net.runelite.api.GameState;
import net.runelite.api.NPC;
import net.runelite.api.Skill;
import net.runelite.api.WorldType;
import net.runelite.api.WorldView;
import net.runelite.api.coords.WorldPoint;
import net.runelite.api.events.ChatMessage;
import net.runelite.api.events.GameObjectDespawned;
import net.runelite.api.events.GameObjectSpawned;
import net.runelite.api.events.GameStateChanged;
import net.runelite.api.events.GameTick;
import net.runelite.api.events.MenuOptionClicked;
import net.runelite.api.events.NpcDespawned;
import net.runelite.api.events.NpcSpawned;
import net.runelite.api.events.StatChanged;
import net.runelite.api.gameval.ItemID;
import net.runelite.api.gameval.NpcID;
import net.runelite.api.gameval.ObjectID;
import net.runelite.client.config.ConfigManager;
import net.runelite.client.config.RuneScapeProfileType;
import net.runelite.client.eventbus.Subscribe;
import net.runelite.client.events.ConfigChanged;
import net.runelite.client.events.RuneScapeProfileChanged;
import net.runelite.client.events.ServerNpcLoot;
import net.runelite.client.game.ItemManager;
import net.runelite.client.game.ItemStack;
import net.runelite.client.game.LootManager;
import net.runelite.client.plugins.Plugin;
import net.runelite.client.plugins.PluginDescriptor;
import net.runelite.client.ui.ClientToolbar;
import net.runelite.client.ui.NavigationButton;
import net.runelite.client.ui.overlay.OverlayManager;
import net.runelite.client.util.ImageUtil;

@Slf4j
@PluginDescriptor(
	name = "Forestry Tracker",
	description = "Tracks Forestry events, anima-infused bark per hour, bark per event, and leaves",
	tags = {"forestry", "woodcutting", "bark", "leaves", "skilling", "overlay"}
)
public class ForestryTrackerPlugin extends Plugin
{
	private static final int PANEL_REFRESH_MS = 1000;

	/** Profile-config keys (per RuneScape character). */
	private static final String SESSION_KEY = "session";
	private static final String LIFETIME_KEY = "lifetime";
	/** Key used by 1.0.0 before per-event lifetime stats existed; migrated on load. */
	private static final String LEGACY_LIFETIME_BARK_KEY = "lifetimeBark";

	private Client client;

	@Inject
	private ConfigManager configManager;

	private ForestryTrackerConfig config;

	@Inject
	private OverlayManager overlayManager;

	@Inject
	private ForestryTrackerOverlay overlay;

	@Inject
	private ClientToolbar clientToolbar;

	private Gson gson;

	@Inject
	@Getter
	private ItemManager itemManager;

	@Getter
	private ForestrySession session;

	@Getter
	private LifetimeStats lifetime = new LifetimeStats();

	private ForestryTrackerPanel panel;
	private NavigationButton navButton;
	private Timer panelTimer;

	/** Woodcutting XP at the last {@link StatChanged}; -1 means "not yet known" (just logged in). */
	private long lastWcXp = -1;

	/** Set on any change since the last {@link #savePersisted()}; flushed at most once per game tick. */
	private boolean dirty;

	/** Cross-message chat state (Leprechaun's Luck pending flag). */
	private final ChatState chatState = new ChatState();
	private final PheasantEggRolls pheasantEggRolls = new PheasantEggRolls();

	/** Minimum spacing between requests for RuneLite to write the profile to disk. */
	private static final Duration FLUSH_INTERVAL = Duration.ofSeconds(60);
	private boolean flushWanted;
	private Instant lastFlush = Instant.EPOCH;

	// Initialize the publisher for server NPC loot even when the Loot Tracker panel is disabled.
	@Inject
	private LootManager lootManager;

	private ForestryProfileStore profileStore;
	private ScheduledExecutorService executor;

	/** Owns the in-memory stats, even if RuneLite has already selected another profile. */
	private String loadedProfile;
	private boolean tracking;

	/** Live NPCs / GameObjects per event; an event is over when its set stays empty for a tick. */
	private final Map<ForestryEvent, Set<Object>> liveEntities = new EnumMap<>(ForestryEvent.class);
	private final Set<ForestryEvent> pendingEnd = EnumSet.noneOf(ForestryEvent.class);

	@Override
	protected void startUp()
	{
		overlayManager.add(overlay);

		panel = new ForestryTrackerPanel(this);
		BufferedImage icon = ImageUtil.loadImageResource(getClass(), "icon.png");
		navButton = NavigationButton.builder()
			.tooltip("Forestry Tracker")
			.icon(icon)
			.priority(5)
			.panel(panel)
			.build();
		clientToolbar.addNavigation(navButton);

		panelTimer = new Timer(PANEL_REFRESH_MS, e -> panel.refresh());
		panelTimer.start();

		startTracking();
	}

	@Override
	protected void shutDown()
	{
		stopTracking();

		overlayManager.remove(overlay);
		if (panelTimer != null)
		{
			panelTimer.stop();
			panelTimer = null;
		}
		clientToolbar.removeNavigation(navButton);
		navButton = null;
		panel = null;
	}

	synchronized void startTracking()
	{
		for (ForestryEvent event : ForestryEvent.values())
		{
			liveEntities.put(event, Collections.newSetFromMap(new IdentityHashMap<>()));
		}
		tracking = true;
		if (client.getGameState() == GameState.LOGGED_IN)
		{
			switchProfile(profileStore.activeProfile());
		}
	}

	synchronized void stopTracking()
	{
		tracking = false;
		switchProfile(null);
	}

	@Inject
	void configureTracking(Client client, ForestryProfileStore profileStore, ForestryTrackerConfig config, Gson gson,
		ScheduledExecutorService executor)
	{
		this.client = client;
		this.profileStore = profileStore;
		this.config = config;
		this.gson = gson;
		this.executor = executor;
	}

	@Provides
	ForestryProfileStore provideProfileStore(ConfigManager configManager)
	{
		return new ForestryProfileStore.RuneLite(configManager);
	}

	@Provides
	ForestryTrackerConfig provideConfig(ConfigManager configManager)
	{
		return configManager.getConfig(ForestryTrackerConfig.class);
	}

	public int getLifetimeBark()
	{
		return lifetime.getBark();
	}

	public synchronized void resetSession()
	{
		if (!hasLoadedProfile())
		{
			return;
		}
		session = null;
		clearLiveEntities();
		markDirty();
		savePersisted();
		refreshPanel();
	}

	public synchronized void resetLifetime()
	{
		if (!hasLoadedProfile())
		{
			return;
		}
		finishEggTick(true);
		lifetime = new LifetimeStats();
		markDirty();
		savePersisted();
		refreshPanel();
	}

	@Subscribe
	public void onConfigChanged(ConfigChanged event)
	{
		if (!ForestryTrackerConfig.GROUP.equals(event.getGroup()))
		{
			return;
		}
		if (ForestryTrackerConfig.RESET_LIFETIME_KEY.equals(event.getKey()) && config.resetLifetimeBark())
		{
			resetLifetime();
			configManager.setConfiguration(ForestryTrackerConfig.GROUP, ForestryTrackerConfig.RESET_LIFETIME_KEY, false);
		}
	}

	@Subscribe
	public synchronized void onRuneScapeProfileChanged(RuneScapeProfileChanged event)
	{
		if (tracking)
		{
			switchProfile(profileStore.activeProfile());
		}
	}

	@Subscribe
	public synchronized void onGameStateChanged(GameStateChanged event)
	{
		if (!tracking)
		{
			return;
		}
		GameState state = event.getGameState();
		if (state == GameState.LOGIN_SCREEN || state == GameState.HOPPING || state == GameState.LOADING)
		{
			finishEggTick(true);
		}
		switch (state)
		{
			case LOGGED_IN:
				// A scene load can finish without RuneLite changing the profile key.
				switchProfile(profileStore.activeProfile());
				break;
			case LOGIN_SCREEN:
				pheasantEggRolls.reset();
				// fallthrough
			case HOPPING:
				savePersisted();
				// The next StatChanged after login is only a baseline, not a gain.
				lastWcXp = -1;
				chatState.reset();
				// fallthrough
			case LOADING:
				pheasantEggRolls.leaveScene(client.getTickCount());
				// Entities are re-spawned after a scene load; if the current event's entities don't come back
				// within a tick it is over.
				if (session != null && session.getCurrentEvent() != null)
				{
					pendingEnd.add(session.getCurrentEvent());
				}
				for (Set<Object> set : liveEntities.values())
				{
					set.clear();
				}
				break;
			default:
				break;
		}
	}

	@Subscribe
	public synchronized void onChatMessage(ChatMessage event)
	{
		if (!readyToTrack())
		{
			return;
		}
		ChatMessageType type = event.getType();
		if (type == ChatMessageType.GAMEMESSAGE || type == ChatMessageType.SPAM)
		{
			String message = ChatParser.stripFormatting(event.getMessage());
			if (canRecordRareRewards())
			{
				pheasantEggRolls.observeChat(message, client.getWorld(), client.getTickCount());
			}
			RareReward gift = type == ChatMessageType.GAMEMESSAGE ? RareReward.gift(message) : null;
			if (gift != null)
			{
				recordReward(gift, true, false);
			}
		}
		if (handleChatMessage(event.getType(), event.getMessage(), this::activeSession,
			liveEntities, lifetime, today(), chatState))
		{
			markDirty();
			refreshPanel();
		}
	}

	/**
	 * The chat-parsing/session-update glue behind {@link #onChatMessage(ChatMessage)}, extracted so
	 * it can be unit tested without a full RuneLite {@code Client}/Guice context: only pure
	 * collaborators ({@link ForestrySession}, {@link LifetimeStats}, a plain live-entities map) are
	 * needed. {@code sessionSupplier} is only invoked once a message actually needs a session (bark,
	 * leaves, or a log), matching {@link #activeSession()}'s original call sites so an unrelated chat
	 * line never creates or touches a session.
	 *
	 * @return true if session or lifetime state changed and the caller should persist/refresh
	 */
	static boolean handleChatMessage(ChatMessageType type, String message, Supplier<ForestrySession> sessionSupplier,
		Map<ForestryEvent, Set<Object>> liveEntities, LifetimeStats lifetime, String today, ChatState state)
	{
		if (type != ChatMessageType.SPAM && type != ChatMessageType.GAMEMESSAGE && type != ChatMessageType.MESBOX)
		{
			return false;
		}

		if (ChatParser.isLeprechaunLuck(message))
		{
			// The award line follows immediately; remember that it belongs to the Leprechaun.
			state.leprechaunLuckPending = true;
			return false;
		}

		int barkAmount = ChatParser.parseBark(message);
		if (barkAmount >= 0)
		{
			boolean luck = state.leprechaunLuckPending;
			state.leprechaunLuckPending = false;

			ForestrySession s = sessionSupplier.get();
			if (s.getCurrentEvent() == null)
			{
				ForestryEvent lastEvent = s.getLastEvent();
				if (luck && s.isLastRecord(ForestryEvent.LEPRECHAUN))
				{
					// Leprechaun's Luck pays out on log cuts, usually after the leprechaun is gone:
					// attach it to the leprechaun's record regardless of live entities.
					s.resumeLastEvent();
					log.debug("Forestry event resumed: LEPRECHAUN (leprechaun's luck)");
				}
				else if (lastEvent != null && !liveEntities.get(lastEvent).isEmpty() && s.isLastRecord(lastEvent))
				{
					// The player may have stopped participating (rule 1 below) but the event's entities
					// (and thus the event itself, from the player's point of view) are still around;
					// reopen it so this bark attaches to it instead of creating an "Unknown event" or
					// relying on the 10-second grace window.
					s.resumeLastEvent();
					log.debug("Forestry event resumed: {}", lastEvent);
				}
			}
			s.addBark(barkAmount);
			lifetime.addBark(barkAmount, s.getCurrentEvent() != null ? s.getCurrentEvent() : s.getLastEvent(), today);
			log.debug("Bark awarded: {} (event {}, session total {})", barkAmount, s.getLastEvent(), s.getTotalBark());

			if (s.getCurrentEvent() == ForestryEvent.LEPRECHAUN && liveEntities.get(ForestryEvent.LEPRECHAUN).isEmpty())
			{
				// The leprechaun itself has left; close the record again so the luck payout doesn't keep
				// the event "in progress" until the next event starts.
				s.endEvent();
				log.debug("Forestry event ended: LEPRECHAUN (luck payout after despawn)");
			}
			return true;
		}

		if (type != ChatMessageType.SPAM && type != ChatMessageType.GAMEMESSAGE)
		{
			return false;
		}

		LeafType leafType = ChatParser.parseLeaves(message);
		if (leafType != null)
		{
			sessionSupplier.get().addLeaves(leafType, 1);
			lifetime.addLeaves(leafType, 1, today);
			log.debug("Leaf collected: {}", leafType);
			return true;
		}

		String logType = ChatParser.parseLog(message);
		if (logType != null)
		{
			ForestrySession s = sessionSupplier.get();
			ForestryEvent current = s.getCurrentEvent();
			if (current != null && current != ForestryEvent.LEPRECHAUN && s.getCurrentEventBark() > 0)
			{
				// The player went back to chopping after collecting bark from this event: end their
				// participation now rather than waiting for the (possibly much later) despawn of its
				// entities. Events with no bark yet (or one the player never engaged with) are left
				// running, and so is the Leprechaun: its bark (Leprechaun's Luck) is earned BY chopping,
				// so a log cut is participation rather than the end of it.
				s.endEvent();
				log.debug("Forestry event ended: {} (player resumed chopping)", current);
			}
			s.addLog(logType);
			lifetime.addLog(logType, today);
			log.debug("Log cut: {}", logType);
			return true;
		}

		return false;
	}

	@Subscribe
	public synchronized void onServerNpcLoot(ServerNpcLoot event)
	{
		int npc = event.getComposition().getId();
		boolean pheasantHandIn = false;
		for (ItemStack stack : event.getItems())
		{
			RareReward reward = RareReward.loot(npc, stack.getId());
			if (stack.getQuantity() <= 0)
			{
				continue;
			}
			if (reward != null && readyToTrack() && canRecordRareRewards())
			{
				if (reward == RareReward.EGG)
				{
					pheasantEggRolls.observeDrop(client.getTickCount());
				}
				else
				{
					recordReward(reward, true, true, client.getTickCount());
				}
			}
			if (npc == NpcID.GATHERING_EVENT_PHEASANT_FORESTER && stack.getId() == ItemID.FORESTRY_CURRENCY)
			{
				pheasantHandIn = true;
			}
		}
		if (pheasantHandIn && readyToTrack() && canRecordRareRewards())
		{
			pheasantEggRolls.observeHandIn(client.getWorld(), client.getTickCount());
		}
	}

	private void recordReward(RareReward reward, boolean roll, boolean drop)
	{
		if (canRecordRareRewards())
		{
			recordReward(reward, roll, drop, client.getTickCount());
		}
	}

	private boolean canRecordRareRewards()
	{
		return RuneScapeProfileType.getCurrent(client) == RuneScapeProfileType.STANDARD
			&& !client.getWorldType().contains(WorldType.TOURNAMENT_WORLD)
			&& !client.getWorldType().contains(WorldType.LAST_MAN_STANDING);
	}

	private void recordReward(RareReward reward, boolean roll, boolean drop, int tick)
	{
		if (lifetime.recordReward(reward, roll, drop, tick, today()))
		{
			markDirty();
			refreshPanel();
		}
	}

	private void finishEggTick(boolean leavingScene)
	{
		if (loadedProfile != null)
		{
			pheasantEggRolls.finishTick(client.getTickCount(), leavingScene,
				(tick, roll, drop) -> recordReward(RareReward.EGG, roll, drop, tick));
		}
	}

	// Observe the player's target. Only subsequent server chat or loot can change the estimate.
	@Subscribe(priority = -1)
	public synchronized void onMenuOptionClicked(MenuOptionClicked event)
	{
		if (event.isConsumed() || client.getGameState() != GameState.LOGGED_IN || !hasLoadedProfile())
		{
			return;
		}
		switch (event.getMenuAction())
		{
			case GAME_OBJECT_FIRST_OPTION:
			case GAME_OBJECT_SECOND_OPTION:
			case GAME_OBJECT_THIRD_OPTION:
			case GAME_OBJECT_FOURTH_OPTION:
			case GAME_OBJECT_FIFTH_OPTION:
				int id = event.getId();
				if ((id == ObjectID.GATHERING_EVENT_PHEASANT_NEST01 || id == ObjectID.GATHERING_EVENT_PHEASANT_NEST02)
					&& "Retrieve-egg".equalsIgnoreCase(event.getMenuOption()))
				{
					int viewId = event.getMenuEntry().getWorldViewId();
					WorldView view = viewId == -1 ? client.getTopLevelWorldView() : client.getWorldView(viewId);
					if (view != null)
					{
						WorldPoint tile = WorldPoint.fromScene(view, event.getParam0(), event.getParam1(), view.getPlane());
						pheasantEggRolls.observeNestClick(client.getWorld(), view.getId(), tile, client.getTickCount());
					}
				}
				break;
			case NPC_FIRST_OPTION:
			case NPC_SECOND_OPTION:
			case NPC_THIRD_OPTION:
			case NPC_FOURTH_OPTION:
			case NPC_FIFTH_OPTION:
			case WIDGET_TARGET_ON_NPC:
				NPC npc = event.getMenuEntry().getNpc();
				if (npc != null && npc.getId() == NpcID.GATHERING_EVENT_PHEASANT_FORESTER)
				{
					pheasantEggRolls.observeForesterClick(client.getWorld(), npc, client.getTickCount());
				}
				break;
			default:
				break;
		}
	}

	@Subscribe
	public synchronized void onStatChanged(StatChanged event)
	{
		if (event.getSkill() != Skill.WOODCUTTING || !readyToTrack())
		{
			return;
		}

		long xp = event.getXp();
		if (lastWcXp < 0)
		{
			// First reading after login (or plugin start): establish the baseline only.
			lastWcXp = xp;
			return;
		}

		long delta = xp - lastWcXp;
		lastWcXp = xp;
		if (delta > 0)
		{
			activeSession().addXp(delta);
			lifetime.addXp(delta, today());
			markDirty();
			refreshPanel();
		}
	}

	@Subscribe
	public synchronized void onNpcSpawned(NpcSpawned event)
	{
		NPC npc = event.getNpc();
		if (npc.getId() == NpcID.GATHERING_EVENT_PHEASANT_FORESTER && readyToTrack())
		{
			pheasantEggRolls.observeForester(client.getWorld(), npc, client.getTickCount());
		}
		ForestryEvent forestryEvent = ForestryEvent.fromNpcId(npc.getId());
		if (forestryEvent != null)
		{
			entitySpawned(forestryEvent, npc);
		}
	}

	@Subscribe
	public synchronized void onNpcDespawned(NpcDespawned event)
	{
		NPC npc = event.getNpc();
		if (npc.getId() == NpcID.GATHERING_EVENT_PHEASANT_FORESTER && client.getGameState() == GameState.LOGGED_IN)
		{
			pheasantEggRolls.observeDespawn(npc);
		}
		ForestryEvent forestryEvent = ForestryEvent.fromNpcId(npc.getId());
		if (forestryEvent != null)
		{
			entityDespawned(forestryEvent, npc);
		}
	}

	@Subscribe
	public void onGameObjectSpawned(GameObjectSpawned event)
	{
		ForestryEvent forestryEvent = ForestryEvent.fromObjectId(event.getGameObject().getId());
		if (forestryEvent != null)
		{
			entitySpawned(forestryEvent, event.getGameObject());
		}
	}

	@Subscribe
	public void onGameObjectDespawned(GameObjectDespawned event)
	{
		ForestryEvent forestryEvent = ForestryEvent.fromObjectId(event.getGameObject().getId());
		if (forestryEvent != null)
		{
			entityDespawned(forestryEvent, event.getGameObject());
		}
	}

	// LootManager may emit a Forester payout or golden egg during its GameTick callback.
	@Subscribe(priority = -1)
	public synchronized void onGameTick(GameTick tick)
	{
		if (!readyToTrack())
		{
			return;
		}
		finishEggTick(false);
		// Events whose entities all despawned last tick and did not come back are over.
		if (!pendingEnd.isEmpty())
		{
			for (ForestryEvent event : pendingEnd)
			{
				if (liveEntities.get(event).isEmpty() && session != null && session.getCurrentEvent() == event)
				{
					session.endEvent();
					log.debug("Forestry event ended: {}", event);
					markDirty();
					refreshPanel();
				}
			}
			pendingEnd.clear();
		}

		// Inactivity timeout.
		if (session != null && session.isActive())
		{
			Duration timeout = Duration.ofMinutes(config.statTimeout());
			if (session.getCurrentEvent() == null && session.getTimeSinceActivity().compareTo(timeout) >= 0)
			{
				session.setActive(false);
				markDirty();
				refreshPanel();
			}
		}

		// Coalesce persistence: at most one profile-config write per tick, regardless of how many
		// of the handlers above fired this tick.
		savePersisted();

		// RuneLite only writes profile config to disk on a clean shutdown and on a ~5 minute timer, so
		// a crash or force-close would lose everything since then. Ask for a flush (off the client
		// thread) shortly after changes, at most once per FLUSH_INTERVAL.
		if (flushWanted && Duration.between(lastFlush, Instant.now()).compareTo(FLUSH_INTERVAL) >= 0)
		{
			flushWanted = false;
			lastFlush = Instant.now();
			executor.execute(profileStore::flush);
		}
	}

	private synchronized void entitySpawned(ForestryEvent event, Object entity)
	{
		if (!readyToTrack())
		{
			return;
		}
		Set<Object> set = liveEntities.get(event);
		boolean wasEmpty = set.isEmpty();
		set.add(entity);
		pendingEnd.remove(event);

		if (!wasEmpty)
		{
			// Another entity of an event that's already ongoing (e.g. a new glowing root while
			// others are still up). This is not a new occurrence, even if rule 1 already ended the
			// player's participation in it (leaving currentEvent null while the set stays non-empty):
			// only the transition from no live entities to one starts a new event.
			return;
		}

		ForestrySession s = activeSession();
		if (s.getCurrentEvent() != event)
		{
			if (startOrResumeEvent(s, event))
			{
				lifetime.addEvent(event, today());
				log.debug("Forestry event started: {}", event);
			}
			else
			{
				log.debug("Forestry event resumed: {}", event);
			}
			markDirty();
			refreshPanel();
		}
	}

	/**
	 * Decides whether a newly-live entity for {@code event} (the transition from no live entities to
	 * one, per {@link #entitySpawned(ForestryEvent, Object)}) is a genuinely new occurrence or the
	 * continuation of one whose participation had already ended - by the log-cut rule in {@link
	 * #handleChatMessage}, or a despawn/respawn that happened to straddle a tick boundary rather than
	 * landing within the same tick (only the latter is covered by the {@code pendingEnd} add/remove
	 * dance in {@link #entitySpawned}/{@link #entityDespawned}). Mirrors the {@code
	 * resumeLastEvent()}/{@code isLastRecord()} check {@link #handleChatMessage} already does for
	 * bark awards, so an entity-spawn reopen merges back into the same history record instead of
	 * bumping {@code eventsSeen} and splitting the occurrence across two records.
	 *
	 * <p>Extracted (package-private, static) so this decision is unit testable directly against a
	 * {@link ForestrySession} without a RuneLite {@code Client}/Guice context.
	 *
	 * @return true if a new event was started; false if the last completed record was reopened instead
	 */
	static boolean startOrResumeEvent(ForestrySession s, ForestryEvent event)
	{
		if (s.getCurrentEvent() == null && event.equals(s.getLastEvent()) && s.isLastRecord(event))
		{
			s.resumeLastEvent();
			return false;
		}

		s.startEvent(event);
		return true;
	}

	private synchronized void entityDespawned(ForestryEvent event, Object entity)
	{
		if (!hasLoadedProfile())
		{
			return;
		}
		Set<Object> set = liveEntities.get(event);
		if (set.remove(entity) && set.isEmpty())
		{
			// Defer: state changes (e.g. sapling -> withering sapling) despawn and respawn within the same tick.
			pendingEnd.add(event);
		}
	}

	/** Returns the current session, creating (or replacing a timed-out) one as configured. */
	private ForestrySession activeSession()
	{
		if (session == null || (!session.isActive() && config.resetOnTimeout()))
		{
			session = new ForestrySession();
			pendingEnd.clear();
		}
		else if (!session.isActive())
		{
			session.touch();
		}
		return session;
	}

	private void markDirty()
	{
		dirty = true;
	}

	private static String today()
	{
		return LocalDate.now().toString();
	}

	private void clearLiveEntities()
	{
		for (Set<Object> set : liveEntities.values())
		{
			set.clear();
		}
		pendingEnd.clear();
	}

	// --- persistence -------------------------------------------------------------------------------------------

	private boolean hasLoadedProfile()
	{
		return tracking && loadedProfile != null && loadedProfile.equals(profileStore.activeProfile());
	}

	private boolean readyToTrack()
	{
		if (tracking && !hasLoadedProfile() && client.getGameState() == GameState.LOGGED_IN)
		{
			// Login can finish between startUp and RuneLite registering this plugin's subscribers.
			switchProfile(profileStore.activeProfile());
		}
		return hasLoadedProfile();
	}

	private void switchProfile(String profile)
	{
		if (Objects.equals(loadedProfile, profile))
		{
			return;
		}

		finishEggTick(true);
		savePersisted();
		loadedProfile = null;
		session = null;
		lifetime = new LifetimeStats();
		clearLiveEntities();
		lastWcXp = -1;
		chatState.reset();
		pheasantEggRolls.reset();

		if (profile != null)
		{
			loadPersisted(profile);
			loadedProfile = profile;
		}
		refreshPanel();
	}

	private void loadPersisted(String profile)
	{
		LifetimeStats loaded = null;
		String lifetimeJson = profileStore.read(profile, LIFETIME_KEY);
		if (lifetimeJson != null)
		{
			try
			{
				loaded = gson.fromJson(lifetimeJson, LifetimeStats.class);
			}
			catch (JsonSyntaxException e)
			{
				log.warn("Discarding unreadable lifetime stats", e);
			}
		}
		if (loaded == null)
		{
			loaded = new LifetimeStats();
			// Migrate the 1.0.0 bark-only total.
			Integer legacy = profileStore.readInt(profile, LEGACY_LIFETIME_BARK_KEY);
			if (legacy != null && legacy > 0)
			{
				loaded.addBark(legacy, null, null);
				profileStore.remove(profile, LEGACY_LIFETIME_BARK_KEY);
				markDirty();
			}
		}
		lifetime = loaded.normalize();

		ForestrySession restored = null;
		String sessionJson = profileStore.read(profile, SESSION_KEY);
		if (sessionJson != null)
		{
			try
			{
				SessionState state = gson.fromJson(sessionJson, SessionState.class);
				if (state != null)
				{
					restored = new ForestrySession(state);
				}
			}
			catch (RuntimeException e)
			{
				log.warn("Discarding unreadable session", e);
			}
		}
		if (restored != null && restored.isActive())
		{
			// A session persisted as active is never re-touched while the client is closed, so a
			// stale lastActivity here means it actually timed out (e.g. the player logged out, or
			// the client crashed, mid-session) and must not silently resume with a days-old start.
			Duration timeout = Duration.ofMinutes(config.statTimeout());
			if (Duration.between(restored.getLastActivity(), Instant.now()).compareTo(timeout) >= 0)
			{
				restored.setActive(false);
			}
		}
		session = restored;

		log.debug("Loaded forestry stats: lifetime bark {}, session {}", lifetime.getBark(),
			session == null ? "none" : session.getTotalBark() + " bark");
	}

	private void savePersisted()
	{
		if (loadedProfile == null || !dirty)
		{
			return;
		}
		// RuneLite may already have switched profiles. Always write to the snapshot's owner.
		profileStore.write(loadedProfile, LIFETIME_KEY, gson.toJson(lifetime));
		if (session == null)
		{
			profileStore.remove(loadedProfile, SESSION_KEY);
		}
		else
		{
			profileStore.write(loadedProfile, SESSION_KEY, gson.toJson(session.toState()));
		}
		dirty = false;
		flushWanted = true;
	}

	private void refreshPanel()
	{
		ForestryTrackerPanel p = panel;
		if (p != null)
		{
			SwingUtilities.invokeLater(p::refresh);
		}
	}
}

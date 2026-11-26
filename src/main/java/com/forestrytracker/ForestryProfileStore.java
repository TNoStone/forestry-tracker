package com.forestrytracker;

import net.runelite.client.config.ConfigManager;

/** Reads and writes Forestry stats for an explicit RuneScape profile key. */
interface ForestryProfileStore
{
	String activeProfile();

	String read(String profile, String key);

	Integer readInt(String profile, String key);

	void write(String profile, String key, String value);

	void remove(String profile, String key);

	void flush();

	final class RuneLite implements ForestryProfileStore
	{
		private final ConfigManager configManager;

		RuneLite(ConfigManager configManager)
		{
			this.configManager = configManager;
		}

		@Override
		public String activeProfile()
		{
			return configManager.getRSProfileKey();
		}

		@Override
		public String read(String profile, String key)
		{
			return configManager.getConfiguration(ForestryTrackerConfig.GROUP, profile, key);
		}

		@Override
		public Integer readInt(String profile, String key)
		{
			return configManager.getConfiguration(ForestryTrackerConfig.GROUP, profile, key, Integer.class);
		}

		@Override
		public void write(String profile, String key, String value)
		{
			configManager.setConfiguration(ForestryTrackerConfig.GROUP, profile, key, value);
		}

		@Override
		public void remove(String profile, String key)
		{
			configManager.unsetConfiguration(ForestryTrackerConfig.GROUP, profile, key);
		}

		@Override
		public void flush()
		{
			configManager.sendConfig();
		}
	}
}

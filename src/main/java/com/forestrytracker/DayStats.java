package com.forestrytracker;

/**
 * Lifetime activity for one calendar day (local time). Plain fields so Gson can persist it.
 */
class DayStats
{
	int logs;
	int mushrooms;
	int mixedHarvests;
	int bark;
	int leaves;
	int events;
	long xp;

	void preserveMixedHarvests()
	{
		mixedHarvests += logs;
		logs = 0;
	}
}

package com.forestrytracker;

/**
 * Activity within one fixed-length slice of a session. Plain fields so Gson can persist it.
 */
class TimeBucket
{
	long start;
	int logs;
	int mushrooms;
	int mixedHarvests;
	int bark;
	int leaves;
	int events;
	long xp;

	TimeBucket()
	{
	}

	TimeBucket(long start)
	{
		this.start = start;
	}

	void add(TimeBucket other)
	{
		logs += other.logs;
		mushrooms += other.mushrooms;
		mixedHarvests += other.mixedHarvests;
		bark += other.bark;
		leaves += other.leaves;
		events += other.events;
		xp += other.xp;
	}

	TimeBucket withMixedHarvests()
	{
		TimeBucket copy = new TimeBucket(start);
		copy.add(this);
		copy.mixedHarvests += copy.logs;
		copy.logs = 0;
		return copy;
	}
}

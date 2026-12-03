package com.forestrytracker;

import java.awt.Color;
import java.awt.image.BufferedImage;
import java.util.Map;
import org.junit.Test;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertTrue;

public class LogBreakdownTest
{
	@Test
	public void allFourRowsUseOneScaleWithoutADuplicateHeading()
	{
		Map<String, Integer> rows = ForestryTrackerPanel.logBreakdown(
			Map.of("Magic logs", 21, "Logs", 1), source -> source == BonusLog.NATURE_OFFERINGS ? 4 : 1, 0);
		assertEquals(Map.of("Magic logs", 21, "Plain logs", 1, "Nature offerings bonus", 4,
			"Kandarin headgear bonus", 1), rows);
		assertEquals(27, rows.values().stream().mapToInt(Integer::intValue).sum());

		Color barColor = Color.MAGENTA;
		HBarChart chart = new HBarChart("", barColor);
		chart.setData(rows);
		chart.setSize(205, chart.getPreferredSize().height);
		assertEquals(64, chart.getHeight());
		BufferedImage image = new BufferedImage(chart.getWidth(), chart.getHeight(), BufferedImage.TYPE_INT_RGB);
		var graphics = image.createGraphics();
		try
		{
			chart.paint(graphics);
		}
		finally
		{
			graphics.dispose();
		}

		int magic = barLength(image, 7, barColor);
		int nature = barLength(image, 22, barColor);
		int plain = barLength(image, 37, barColor);
		int headgear = barLength(image, 52, barColor);
		assertTrue(magic > nature && nature > plain && plain > 0);
		assertEquals(plain, headgear);
		assertEquals(magic * 4.0 / 21, nature, 2);
	}

	@Test
	public void olderUntypedBurnsAreExcludedAndMushroomsRemain()
	{
		Map<String, Integer> rows = ForestryTrackerPanel.logBreakdown(
			Map.of("Magic logs", 21, "Logs", 1, "Mushrooms", 3),
			source -> source == BonusLog.NATURE_OFFERINGS ? 4 : 1, 1);
		assertEquals(Map.of("Regular logs", 21, "Mushrooms", 3,
			"Nature offerings bonus", 4, "Kandarin headgear bonus", 1), rows);
	}

	private static int barLength(BufferedImage image, int y, Color color)
	{
		int pixels = 0;
		for (int x = 0; x < image.getWidth(); x++)
		{
			if (image.getRGB(x, y) == color.getRGB())
			{
				pixels++;
			}
		}
		return pixels;
	}
}

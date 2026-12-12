package com.forestrytracker;

import java.awt.Component;
import java.awt.Container;
import java.awt.Rectangle;
import java.util.ArrayList;
import java.util.List;
import javax.swing.JButton;
import javax.swing.JLabel;
import javax.swing.JPanel;
import javax.swing.SwingUtilities;
import net.runelite.client.ui.PluginPanel;
import org.junit.Test;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertTrue;

public class RewardSectionTest
{
	@Test
	public void rateAndOddsRenderForAllRewardsAtSidebarWidth() throws Exception
	{
		SwingUtilities.invokeAndWait(() ->
		{
			for (RareReward reward : RareReward.values())
			{
				ForestryTrackerPanel.RewardSection card = new ForestryTrackerPanel.RewardSection(reward);
				card.setExpanded(true);
				card.render(new RewardCounts(null, 0, 1, 0));
				assertEquals("1 drop observed by Forestry Tracker", visibleLabel(card, "✓ 1").getToolTipText());
				assertFalse(hasOddsRow(card));
				String attemptLabel = reward == RareReward.EGG ? "Estimated rolls" : "Qualifying endings";
				assertEquals(reward.rateLabel, visibleLabel(card, attemptLabel).getToolTipText());

				card.render(new RewardCounts(null, reward.rollDenominator, 0, reward.rollDenominator));
				assertNotNull(visibleLabel(card, "Chance of going this dry"));
				assertFitsSidebar(card);

				card.render(new RewardCounts(null, reward.rollDenominator, 2, 0));
				assertNotNull(visibleLabel(card, "Chance of being this lucky"));
				assertTrue(visibleLabel(card, "Chance of being this lucky").getToolTipText().startsWith("At least 2 drops"));
				JButton details = visibleComponents(card, JButton.class).get(0);
				details.doClick(0);
				assertNotNull(visibleLabel(card, "Fewer than 2 drops"));
				assertNotNull(visibleLabel(card, "Exactly 2 drops"));
				assertNotNull(visibleLabel(card, "More than 2 drops"));
				assertFitsSidebar(card);

				card.render(RewardCounts.EMPTY);
				assertFalse(hasOddsRow(card));
				assertTrue(visibleComponents(card, JButton.class).isEmpty());
				assertFalse(visibleComponents(card, JLabel.class).stream()
					.anyMatch(label -> label.getText().equals("Exactly 2 drops")));
			}
		});
	}

	private static boolean hasOddsRow(JPanel card)
	{
		return visibleComponents(card, JLabel.class).stream().anyMatch(label -> label.getText().startsWith("Chance of "));
	}

	private static JLabel visibleLabel(JPanel card, String text)
	{
		return visibleComponents(card, JLabel.class).stream().filter(label -> text.equals(label.getText())).findFirst().orElse(null);
	}

	private static void assertFitsSidebar(JPanel card)
	{
		// PluginPanel's wrapped panel adds the scrollbar width outside PANEL_WIDTH.
		int width = PluginPanel.PANEL_WIDTH - 16;
		card.setSize(width, card.getPreferredSize().height);
		layout(card);
		List<Rectangle> occupied = new ArrayList<>();
		for (JLabel label : visibleComponents(card, JLabel.class))
		{
			int textWidth = label.getPreferredSize().width;
			Rectangle bounds = SwingUtilities.convertRectangle(label, new Rectangle(0, 0, textWidth, label.getHeight()), card);
			assertTrue(label.getText(), label.getWidth() >= textWidth && bounds.x + bounds.width <= width);
			assertFalse("Overlapping label: " + label.getText() + " " + bounds + " against " + occupied,
				occupied.stream().anyMatch(bounds::intersects));
			occupied.add(bounds);
		}
	}

	private static void layout(Container container)
	{
		container.doLayout();
		for (Component child : container.getComponents())
		{
			if (child instanceof Container && child.isVisible())
			{
				layout((Container) child);
			}
		}
	}

	private static <T extends Component> List<T> visibleComponents(Container container, Class<T> type)
	{
		List<T> components = new ArrayList<>();
		for (Component child : container.getComponents())
		{
			if (!child.isVisible())
			{
				continue;
			}
			if (type.isInstance(child))
			{
				components.add(type.cast(child));
			}
			if (child instanceof Container)
			{
				components.addAll(visibleComponents((Container) child, type));
			}
		}
		return components;
	}
}

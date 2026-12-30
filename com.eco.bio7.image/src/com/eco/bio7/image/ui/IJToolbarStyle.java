package com.eco.bio7.image.ui;

import java.awt.Color;

import org.eclipse.jface.preference.IPreferenceStore;
import org.eclipse.swt.SWT;
import org.eclipse.swt.graphics.GC;
import org.eclipse.swt.graphics.RGB;

import com.eco.bio7.util.ButtonStyle;
import com.eco.bio7.util.IconColors;
import com.eco.bio7.util.IconGroups;

import ij.gui.Toolbar;

/**
 * The tools of the ImageJ toolbar in the icon style (one color, typical colors,
 * drawn with a filled shape) and the buttons in the button style of Bio7.
 */
final class IJToolbarStyle {

	private static boolean installed;

	private IJToolbarStyle() {
	}

	/** Once per session (the styles are changed with a restart). */
	static synchronized void install() {
		if (installed) {
			return;
		}
		installed = true;
		String style = IconColors.getStyle();
		if (!IconColors.STYLE_ORIGINAL.equals(style)) {
			Toolbar.setToolColors((tool, dark) -> colors(style, tool, dark));
		}
		if (!ButtonStyle.isNative()) {
			String buttons = ButtonStyle.getStyle();
			Toolbar.setButtonPainter(new Toolbar.ButtonPainter() {
				/* The left edges of the groups (no separator before the first button of a group) */
				private final java.util.List<Integer> groupX = new java.util.ArrayList<>();
				/* The top of the group of the vertical toolbar */
				private int groupTop;

				/* One raised bar for a group of tools (like a segmented button) */
				@Override
				public boolean paintGroup(GC gc, int x, int y, int width, int height, boolean dark) {
					ButtonStyle.paint(gc, x, y, width, height, buttons, null, null, "", false, false, true, false, dark, background());
					/* The groups are painted from left to right */
					if (!groupX.isEmpty() && x <= groupX.get(groupX.size() - 1)) {
						groupX.clear();
					}
					groupX.add(x);
					groupTop = y;
					return true;
				}

				/* The selected tool pressed into the bar, a thin separator between the tools */
				@Override
				public void paint(GC gc, int x, int y, int width, int height, int tool, boolean down, boolean dark, Color outline) {
					if (down) {
						ButtonStyle.paint(gc, x + 2, y + 2, width - 4, height - 3, buttons,
								/* Only the tinted style takes the color of the tool */
								ButtonStyle.TINTED.equals(buttons) ? new RGB(outline.getRed(), outline.getGreen(), outline.getBlue()) : null, null, "", false, true, true, false, dark, background());
						if (!ButtonStyle.GLASS.equals(buttons) && !ButtonStyle.TINTED.equals(buttons)) {
							/* The pressed milk glass, soft and modern segments are nearly as light as the bar: a neutral shade */
							int alpha = gc.getAlpha();
							org.eclipse.swt.graphics.Color tint = new org.eclipse.swt.graphics.Color(gc.getDevice(), dark ? 0 : 0x60, dark ? 0 : 0x66, dark ? 0 : 0x70);
							gc.setAlpha(dark ? 60 : 40);
							gc.setBackground(tint);
							gc.fillRoundRectangle(x + 3, y + 3, width - 6, height - 6, 10, 10);
							gc.setAlpha(alpha);
						}
					} else if (Toolbar.isVertical()) {
						/* The vertical toolbar: a separator above the rows below the first one and left of the second column */
						int alpha = gc.getAlpha();
						gc.setAlpha(dark ? 90 : 70);
						gc.setForeground(gc.getDevice().getSystemColor(dark ? SWT.COLOR_BLACK : SWT.COLOR_DARK_GRAY));
						if (y > groupTop + 2) {
							gc.drawLine(x + 7, y, x + width - 9, y);
						}
						if (groupX.stream().noneMatch(g -> Math.abs(x - g) <= 2)) {
							gc.drawLine(x, y + 7, x, y + height - 9);
						}
						gc.setAlpha(alpha);
					} else if (groupX.stream().noneMatch(g -> Math.abs(x - g) <= 2)) {
						int alpha = gc.getAlpha();
						gc.setAlpha(dark ? 90 : 70);
						gc.setForeground(gc.getDevice().getSystemColor(dark ? SWT.COLOR_BLACK : SWT.COLOR_DARK_GRAY));
						gc.drawLine(x, y + 7, x, y + height - 9);
						gc.setAlpha(alpha);
					}
				}

				/* Room for the shadow of the raised bar */
				@Override
				public int extraHeight() {
					return 6;
				}
			});
		}
	}

	/* The background of the toolbar (the color of the theme) */
	private static RGB background() {
		Toolbar tb = Toolbar.getInstance();
		return tb == null || tb.isDisposed() ? null : tb.getBackground().getRGB();
	}

	/* The group of a tool: selections in the color of images (ROIs), lines like vector layers, others as tools */
	private static String group(int tool) {
		return switch (tool) {
		case Toolbar.RECTANGLE, Toolbar.OVAL, Toolbar.POLYGON, Toolbar.FREEROI, Toolbar.POINT, Toolbar.WAND -> "image";
		case Toolbar.LINE, Toolbar.POLYLINE, Toolbar.FREELINE -> "vector";
		default -> "tool";
		};
	}

	private static boolean filled(int tool) {
		return switch (tool) {
		case Toolbar.RECTANGLE, Toolbar.OVAL, Toolbar.POLYGON, Toolbar.FREEROI, Toolbar.MAGNIFIER -> true;
		default -> false;
		};
	}

	private static Color[] colors(String style, int tool, boolean dark) {
		if (IconColors.STYLE_ONE.equals(style)) {
			return new Color[] { awt(IconColors.getColor()) };
		}
		IconGroups.Group g = IconGroups.byId(group(tool));
		if (g == null) {
			return null;
		}
		IPreferenceStore store = IconColors.getPreferenceStore();
		RGB[] c = IconGroups.colors(store, g);
		RGB outline = dark ? c[2] : c[0];
		if (IconColors.STYLE_DRAWN.equals(style) && filled(tool)) {
			/* A light (dark theme: a dark) shade of the color inside the shape */
			RGB fill = dark ? mix(outline, new RGB(0x2b, 0x2d, 0x30), 0.70) : mix(outline, IconColors.WHITE, 0.78);
			return new Color[] { awt(outline), awt(fill) };
		}
		return new Color[] { awt(outline) };
	}

	private static RGB mix(RGB a, RGB b, double t) {
		return new RGB((int) Math.round(a.red + (b.red - a.red) * t), (int) Math.round(a.green + (b.green - a.green) * t),
				(int) Math.round(a.blue + (b.blue - a.blue) * t));
	}

	private static Color awt(RGB c) {
		return new Color(c.red, c.green, c.blue);
	}
}

/*******************************************************************************
 * Copyright (c) 2007-2026 M. Austenfeld
 *
 * This program and the accompanying materials are made
 * available under the terms of the Eclipse Public License 2.0
 * which is available at https://www.eclipse.org/legal/epl-2.0/
 *
 * SPDX-License-Identifier: EPL-2.0
 *
 * Contributors:
 *     M. Austenfeld
 *******************************************************************************/

package com.eco.bio7.spatial;

/**
 * A legend of the 3D view (see SpatialUtil.setLegend and
 * SpatialUtil.setColorBar): the labels with the colors of categories (e.g., the
 * groups of a scatter plot) or a color bar of a continuous color ramp with the
 * numbers of the values (e.g., the heights of a surface).
 */
public final class PlotLegend {

	/** A color ramp (dark blue - green - yellow, like viridis). */
	public static final int[] VIRIDIS = { 0x440154, 0x3B528B, 0x21908C, 0x5DC963, 0xFDE725 };
	/** A color ramp (blue - cyan - green - yellow - red). */
	public static final int[] RAINBOW = { 0x30129F, 0x0099E6, 0x33BF4D, 0xFAD91A, 0xD91A1A };
	/** A color ramp (blue - white - red) for values below and above a center. */
	public static final int[] DIVERGING = { 0x2166AC, 0x92C5DE, 0xF7F7F7, 0xF4A582, 0xB2182B };
	/** A color ramp of the heights of a landscape (green - brown - white). */
	public static final int[] TERRAIN = { 0x2E8B3A, 0x9AB04A, 0x9C6B3A, 0xC8B8A8, 0xFAFAFA };
	/** A gray ramp (black - white). */
	public static final int[] GRAY = { 0x000000, 0xFFFFFF };
	/** A color ramp (black - purple - orange - light yellow, like magma). */
	public static final int[] MAGMA = { 0x000004, 0x1C1044, 0x4F127B, 0x812581, 0xB5367A, 0xE55064, 0xFB8761, 0xFEC287, 0xFCFDBF };
	/** A color ramp (black - purple - orange - yellow, like inferno). */
	public static final int[] INFERNO = { 0x000004, 0x1F0C48, 0x550F6D, 0x88226A, 0xBA3655, 0xE35933, 0xF98E09, 0xF9CB35, 0xFCFFA4 };
	/** A color ramp (blue - purple - orange - yellow, like plasma). */
	public static final int[] PLASMA = { 0x0D0887, 0x46039F, 0x7201A8, 0x9C179E, 0xBD3786, 0xD8576B, 0xED7953, 0xFB9F3A, 0xFDCA26, 0xF0F921 };
	/** A color ramp for color vision deficiency (blue - gray - yellow, like cividis). */
	public static final int[] CIVIDIS = { 0x00224E, 0x123570, 0x3B496C, 0x575D6D, 0x707173, 0x8A8779, 0xA69D75, 0xC4B56C, 0xE4CF5B, 0xFEE838 };
	/** A color ramp with a high contrast (dark blue - cyan - green - yellow - red, like turbo). */
	public static final int[] TURBO = { 0x30123B, 0x4662D7, 0x36AAF9, 0x1AE4B6, 0x72FE5E, 0xC8EF34, 0xFABA39, 0xF66B19, 0xCA2A04, 0x7A0403 };
	/** A color ramp of heat (black - red - yellow - white). */
	public static final int[] HOT = { 0x000000, 0x800000, 0xFF0000, 0xFF8000, 0xFFFF00, 0xFFFFFF };
	/** A color ramp of blues (light - dark). */
	public static final int[] BLUES = { 0xF7FBFF, 0xDEEBF7, 0xC6DBEF, 0x9ECAE1, 0x6BAED6, 0x4292C6, 0x2171B5, 0x08519C, 0x08306B };
	/** A color ramp of greens (light - dark). */
	public static final int[] GREENS = { 0xF7FCF5, 0xE5F5E0, 0xC7E9C0, 0xA1D99B, 0x74C476, 0x41AB5D, 0x238B45, 0x006D2C, 0x00441B };
	/** A color ramp of reds (light - dark). */
	public static final int[] REDS = { 0xFFF5F0, 0xFEE0D2, 0xFCBBA1, 0xFC9272, 0xFB6A4A, 0xEF3B2C, 0xCB181D, 0xA50F15, 0x67000D };
	/** A color ramp (red - yellow - green - blue, spectral). */
	public static final int[] SPECTRAL = { 0x9E0142, 0xD53E4F, 0xF46D43, 0xFDAE61, 0xFEE08B, 0xFFFFBF, 0xE6F598, 0xABDDA4, 0x66C2A5, 0x3288BD, 0x5E4FA2 };
	/** A diverging color ramp (brown - white - blue green), e.g., dry - wet. */
	public static final int[] BROWN_GREEN = { 0x8C510A, 0xBF812D, 0xDFC27D, 0xF6E8C3, 0xF5F5F5, 0xC7EAE5, 0x80CDC1, 0x35978F, 0x01665E };
	/** A color ramp of temperatures (blue - light yellow - red). */
	public static final int[] TEMPERATURE = { 0x313695, 0x4575B4, 0x74ADD1, 0xABD9E9, 0xE0F3F8, 0xFFFFBF, 0xFEE090, 0xFDAE61, 0xF46D43, 0xD73027, 0xA50026 };
	/** A color ramp of precipitation (light yellow - green - dark blue). */
	public static final int[] PRECIPITATION = { 0xFFFFD9, 0xEDF8B1, 0xC7E9B4, 0x7FCDBB, 0x41B6C4, 0x1D91C0, 0x225EA8, 0x253494, 0x081D58 };
	/** A color ramp of the vegetation, e.g., NDVI (brown - light yellow - dark green). */
	public static final int[] VEGETATION = { 0x8C510A, 0xD8B365, 0xF6E8C3, 0xD9F0A3, 0x78C679, 0x238443, 0x004529 };
	/** A color ramp of depths of water (deep dark blue - light blue). */
	public static final int[] BATHYMETRY = { 0x0B1D51, 0x1F3F8A, 0x2E6BB5, 0x4D9BD3, 0x8CCBE8, 0xD6F0F7 };
	/** A color ramp of the heights of a map (hypsometric tints: green - yellow - brown - white). */
	public static final int[] ELEVATION = { 0x1A6E33, 0x4FA04A, 0xA6C96A, 0xE8E1A1, 0xD2B48C, 0xA0785A, 0x8C6E5A, 0xC8C8C8, 0xFFFFFF };

	/* The names of the color ramps (see ramp) */
	private static final String[] NAMES = { "Terrain", "Viridis", "Rainbow", "Gray", "Diverging", "Magma", "Inferno", "Plasma", "Cividis", "Turbo", "Hot",
			"Blues", "Greens", "Reds", "Spectral", "Brown Green", "Temperature", "Precipitation", "Vegetation", "Bathymetry", "Elevation" };
	private static final int[][] RAMPS = { TERRAIN, VIRIDIS, RAINBOW, GRAY, DIVERGING, MAGMA, INFERNO, PLASMA, CIVIDIS, TURBO, HOT, BLUES, GREENS, REDS,
			SPECTRAL, BROWN_GREEN, TEMPERATURE, PRECIPITATION, VEGETATION, BATHYMETRY, ELEVATION };

	/** Returns the names of the color ramps of this class (see ramp). */
	public static String[] rampNames() {
		return NAMES.clone();
	}

	/**
	 * Returns a color ramp by its name (case and spaces ignored): a ramp of this
	 * class (see rampNames, e.g., "viridis", "temperature"), else a lookup table
	 * of ImageJ (e.g., "Fire", "Ice", "16 colors", a LUT of the luts folder). A
	 * name ending with " reversed" (or starting with "-") returns the reversed
	 * ramp.
	 *
	 * @param name the name
	 * @return the colors (0xRRGGBB) or null if the name is unknown
	 */
	public static int[] ramp(String name) {
		if (name == null || name.isBlank()) {
			return null;
		}
		String n = name.trim();
		boolean reversed = false;
		if (n.startsWith("-")) {
			reversed = true;
			n = n.substring(1).trim();
		} else if (n.toLowerCase(java.util.Locale.ROOT).endsWith(" reversed")) {
			reversed = true;
			n = n.substring(0, n.length() - " reversed".length()).trim();
		}
		String key = n.replaceAll("[\\s_]", "").toLowerCase(java.util.Locale.ROOT);
		int[] ramp = null;
		for (int i = 0; i < NAMES.length; i++) {
			if (NAMES[i].replace(" ", "").toLowerCase(java.util.Locale.ROOT).equals(key)) {
				ramp = RAMPS[i].clone();
				break;
			}
		}
		if (ramp == null) {
			try {
				java.awt.image.IndexColorModel lut = ij.plugin.LutLoader.getLut(n);
				ramp = lut != null ? ramp(lut) : null;
			} catch (RuntimeException e) {
				ramp = null;
			}
		}
		return ramp != null && reversed ? reversed(ramp) : ramp;
	}

	/**
	 * Returns the colors of a lookup table of ImageJ as a color ramp (e.g., the
	 * LUT of an image: imp.getProcessor().getLut()).
	 *
	 * @param lut the lookup table
	 * @return the colors (0xRRGGBB, 64 steps of the 256 colors)
	 */
	public static int[] ramp(java.awt.image.IndexColorModel lut) {
		int size = lut.getMapSize();
		int n = Math.min(64, size);
		int[] c = new int[Math.max(2, n)];
		for (int i = 0; i < c.length; i++) {
			int k = (int) Math.round(i * (size - 1) / (double) (c.length - 1));
			c[i] = lut.getRGB(k) & 0xFFFFFF;
		}
		return c;
	}

	/** Returns the colors in the reversed order. */
	public static int[] reversed(int[] colors) {
		int[] r = new int[colors.length];
		for (int i = 0; i < colors.length; i++) {
			r[i] = colors[colors.length - 1 - i];
		}
		return r;
	}

	final String title;
	/* The labels of the categories (null for a color bar) */
	final String[] labels;
	/* The colors (0xRRGGBB): of the categories or the ramp of the color bar from the minimum to the maximum */
	final int[] colors;
	/* The color bar: the values of the ends of the ramp, log10 values and the format of the numbers */
	final double min, max;
	final boolean log;
	final String format;

	private PlotLegend(String title, String[] labels, int[] colors, double min, double max, boolean log, String format) {
		this.title = title;
		this.labels = labels;
		this.colors = colors;
		this.min = min;
		this.max = max;
		this.log = log;
		this.format = format;
	}

	static PlotLegend categories(String title, String[] labels, int[] colors) {
		if (labels == null || colors == null || labels.length != colors.length) {
			throw new IllegalArgumentException("The legend needs a color for each label");
		}
		return new PlotLegend(title, labels.clone(), colors.clone(), 0, 0, false, null);
	}

	static PlotLegend colorBar(String title, double min, double max, int[] colors, boolean log, String format) {
		if (colors == null || colors.length < 2) {
			throw new IllegalArgumentException("The color bar needs at least two colors");
		}
		if (!(max > min)) {
			throw new IllegalArgumentException("The maximum of the color bar must be larger than the minimum");
		}
		return new PlotLegend(title, null, colors.clone(), min, max, log, format);
	}

	boolean isColorBar() {
		return labels == null;
	}

	/**
	 * Returns the color (0xRRGGBB) of a value of a color ramp (the colors are
	 * evenly distributed from the minimum to the maximum and interpolated), e.g.,
	 * to draw the data with the colors of a color bar.
	 *
	 * @param colors the colors of the ramp (0xRRGGBB)
	 * @param min    the value of the first color
	 * @param max    the value of the last color
	 * @param value  the value (clamped to the range)
	 * @return the color (0xRRGGBB)
	 */
	public static int rampColor(int[] colors, double min, double max, double value) {
		double t = max > min ? (value - min) / (max - min) : 0;
		t = Math.max(0, Math.min(1, Double.isNaN(t) ? 0 : t));
		double p = t * (colors.length - 1);
		int a = Math.min(colors.length - 2, (int) p);
		double w = p - a;
		int c0 = colors[a], c1 = colors[a + 1];
		int r = (int) Math.round(((c0 >> 16) & 0xff) * (1 - w) + ((c1 >> 16) & 0xff) * w);
		int g = (int) Math.round(((c0 >> 8) & 0xff) * (1 - w) + ((c1 >> 8) & 0xff) * w);
		int b = (int) Math.round((c0 & 0xff) * (1 - w) + (c1 & 0xff) * w);
		return (r << 16) | (g << 8) | b;
	}

	/**
	 * Sets the OpenGL color of a color (0xRRGGBB), e.g., of a color of a legend
	 * or of rampColor.
	 * 
	 * @param gl  the OpenGL context
	 * @param rgb the color (0xRRGGBB)
	 */
	public static void setColor(com.jogamp.opengl.GL2 gl, int rgb) {
		gl.glColor3f(((rgb >> 16) & 0xff) / 255f, ((rgb >> 8) & 0xff) / 255f, (rgb & 0xff) / 255f);
	}
}

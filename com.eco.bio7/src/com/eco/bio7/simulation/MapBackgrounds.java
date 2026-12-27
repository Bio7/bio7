package com.eco.bio7.simulation;

import java.io.File;
import java.util.Locale;

import com.eco.bio7.gdal.Gdal;
import com.eco.bio7.gdal.GdalDataset;

/**
 * The maps under a georeferenced model (GeoGridModel, the map of a
 * GeoAgentModel): an RGB raster file, a web map (tiles of OpenTopoMap,
 * OpenStreetMap, satellite images or a tile address) or values with a color
 * map (e.g., a hillshade). The maps are read once in load() (only in Bio7);
 * the HTML page shows its own web map.
 */
public final class MapBackgrounds {

	/** The known web maps: the name, the tile address, the attribution and the largest zoom. */
	private static final String[][] WEB = {
			{ "topo", "https://tile.opentopomap.org/{z}/{x}/{y}.png", "Map data: © OpenStreetMap contributors, SRTM | Map style: © OpenTopoMap (CC-BY-SA)", "17" },
			{ "osm", "https://tile.openstreetmap.org/{z}/{x}/{y}.png", "© OpenStreetMap contributors", "19" },
			{ "satellite", "https://tiles.maps.eox.at/wmts/1.0.0/s2cloudless_3857/default/g/{z}/{y}/{x}.jpg",
					"EOxCloudless https://cloudless.eox.at by EOX IT Services GmbH (Contains modified Copernicus Sentinel data 2016) (CC BY 4.0)", "14" } };

	/* The half of the extent of Web Mercator (EPSG:3857) in meters */
	private static final double HALF = 20037508.342789244;

	private MapBackgrounds() {
	}

	/** The name of the first web map of the preferences (also usable by its own name). */
	public static final String CUSTOM = "custom";

	/**
	 * The web maps of the preferences (GDAL preferences, Additional web maps):
	 * {name, tile address, attribution, finest zoom level} each; empty outside of
	 * the workbench.
	 */
	public static java.util.List<String[]> customWebs() {
		try {
			return com.eco.bio7.gdal.ui.GdalPreferences.webMaps();
		} catch (Throwable e) {
			/* No preferences (e.g., without the workbench) */
			return java.util.List.of();
		}
	}

	/* The known web maps and the ones of the preferences ("custom": the first one) */
	private static String[][] entries() {
		java.util.List<String[]> c = customWebs();
		if (c.isEmpty()) {
			return WEB;
		}
		java.util.List<String[]> all = new java.util.ArrayList<>(java.util.Arrays.asList(WEB));
		all.addAll(c);
		String[] first = c.get(0);
		all.add(new String[] { CUSTOM, first[1], first[2], first[3] });
		return all.toArray(new String[0][]);
	}

	/** The names of the known web maps (with the ones of the preferences and "custom" for the first of them). */
	public static String[] webNames() {
		String[][] e = entries();
		String[] n = new String[e.length];
		for (int i = 0; i < e.length; i++) {
			n[i] = e[i][0];
		}
		return n;
	}

	/** The attribution of a known web map (null for a tile address). */
	public static String webAttribution(String source) {
		for (String[] w : entries()) {
			if (w[0].equalsIgnoreCase(source)) {
				return w[2];
			}
		}
		return null;
	}

	/**
	 * A web map by its name (a known one, one of the preferences, "custom": the
	 * first of the preferences) or an address: {address, attribution (null for an
	 * address), finest zoom level}.
	 */
	static String[] resolve(String source) {
		for (String[] w : entries()) {
			if (w[0].equalsIgnoreCase(source)) {
				return new String[] { w[1], w[2], w[3] };
			}
		}
		if (WebMap.kind(source) == WebMap.Kind.XYZ && (!source.contains("{z}") || !source.contains("{x}") || !(source.contains("{y}") || source.contains("{-y}")))) {
			throw new IllegalArgumentException("A web map: \"topo\", \"osm\", \"satellite\", the name of a web map of the GDAL preferences (\"custom\": the first), a tile address with {z}, {x} and {y}, "
					+ "the address of a WMS (SERVICE=WMS, LAYERS=...) or of a WMTS (WMTSCapabilities.xml), not: " + source
					+ (customWebs().isEmpty() ? " (no web map is defined in the GDAL preferences)" : ""));
		}
		return new String[] { source, null, "18" };
	}

	/**
	 * The description of GDAL for the tiles of a web map: an address with {z},
	 * {x} and {y} (256 pixels per tile, Web Mercator, the rows from the top; {-y}:
	 * from the bottom) and its finest zoom level.
	 */
	static String xyzDataset(String url, int zoom) {
		/* {-y}: the rows from the bottom (TMS) */
		boolean bottom = url.contains("{-y}");
		String server = url.replace("{z}", "${z}").replace("{x}", "${x}").replace("{-y}", "${y}").replace("{y}", "${y}").replace("&", "&amp;");
		File cache = new File(System.getProperty("java.io.tmpdir"), "bio7_map_tiles");
		return "<GDAL_WMS><Service name=\"TMS\"><ServerUrl>" + server + "</ServerUrl></Service>" //
				+ "<DataWindow><UpperLeftX>" + -HALF + "</UpperLeftX><UpperLeftY>" + HALF + "</UpperLeftY><LowerRightX>" + HALF + "</LowerRightX><LowerRightY>" + -HALF
				+ "</LowerRightY><TileLevel>" + zoom + "</TileLevel><TileCountX>1</TileCountX><TileCountY>1</TileCountY><YOrigin>" + (bottom ? "bottom" : "top") + "</YOrigin></DataWindow>" //
				+ "<Projection>EPSG:3857</Projection><BlockSizeX>256</BlockSizeX><BlockSizeY>256</BlockSizeY><BandsCount>3</BandsCount>" //
				+ "<MaxConnections>2</MaxConnections><UserAgent>Bio7 simulation map</UserAgent><ZeroBlockHttpCodes>204,404</ZeroBlockHttpCodes>" //
				+ "<Cache><Path>" + cache.getAbsolutePath().replace("&", "&amp;") + "</Path></Cache></GDAL_WMS>";
	}

	/**
	 * An RGB dataset (bands 1 to 3; one band: gray) warped to an extent of the
	 * model: the pixels row by row from the top.
	 *
	 * @param flip true if the rows of the model go up (a cell height &gt; 0)
	 */
	static GridDisplay.Background warp(GdalDataset d, String crs, double minX, double minY, double maxX, double maxY, int bw, int bh, boolean flip, String attribution) {
		try (GdalDataset w = Gdal.warp(d, "", "-of", "MEM", "-t_srs", crs, "-te", num(minX), num(minY), num(maxX), num(maxY), "-ts", String.valueOf(bw), String.valueOf(bh), "-r", "bilinear",
				"-ot", "Byte")) {
			int bands = Math.min(3, w.bandCount());
			double[][] c = new double[3][];
			for (int b = 0; b < 3; b++) {
				c[b] = w.band(Math.min(bands, b + 1)).readDoubles();
				if (flip) {
					flipRows(c[b], bw, bh);
				}
			}
			int[] rgb = new int[bw * bh];
			for (int i = 0; i < rgb.length; i++) {
				rgb[i] = ((int) c[0][i] & 255) << 16 | ((int) c[1][i] & 255) << 8 | ((int) c[2][i] & 255);
			}
			return new GridDisplay.Background(rgb, bw, bh, attribution);
		}
	}

	/** A web map warped to an extent of the model (the tiles are cached; an error without a connection). */
	static GridDisplay.Background web(String source, String attribution, String crs, double minX, double minY, double maxX, double maxY, int bw, int bh, boolean flip) {
		try (WebMap m = WebMap.open(source, attribution, crs, minX, minY, maxX, maxY)) {
			GridDisplay.Background b = warp(m.dataset(), crs, minX, minY, maxX, maxY, bw, bh, flip, m.attribution());
			boolean empty = true;
			for (int v : b.rgb()) {
				if (v != 0) {
					empty = false;
					break;
				}
			}
			if (empty) {
				throw new IllegalStateException("No tiles");
			}
			return b;
		} catch (RuntimeException e) {
			/* The first line of the message of GDAL (e.g., the failed connection) */
			String m = String.valueOf(e.getMessage());
			int nl = m.indexOf('\n');
			if (nl > 0) {
				m = m.substring(0, nl);
			}
			int at = m.indexOf("GDALWMS: ");
			if (at >= 0) {
				m = m.substring(at + 9);
			}
			throw new IllegalStateException("The web map " + source + " could not be loaded (an internet connection is needed): " + (m.length() > 160 ? m.substring(0, 160) + "…" : m), e);
		}
	}

	/**
	 * Values on the cells with a color map (NaN: white), smooth between the
	 * centers of the cells (4 pixels per cell).
	 */
	static GridDisplay.Background values(double[] v, int w, int h, double min, double max, String[] colors) {
		if (v == null || v.length != w * h) {
			throw new IllegalArgumentException("The values of a background need width * height = " + w * h + " values");
		}
		String[] ramp = colors.length >= 2 ? colors : ValueGridModel.VIRIDIS;
		double span = max - min == 0 ? 1 : max - min;
		int k = Math.max(1, Math.min(4, 4096 / Math.max(w, h))), bw = w * k, bh = h * k;
		int[] rgb = new int[bw * bh];
		for (int y = 0; y < bh; y++) {
			double fy = Math.max(0, Math.min(h - 1.0, (y + 0.5) / k - 0.5));
			int y0 = (int) fy, y1 = Math.min(h - 1, y0 + 1);
			double ty = fy - y0;
			for (int x = 0; x < bw; x++) {
				double fx = Math.max(0, Math.min(w - 1.0, (x + 0.5) / k - 0.5));
				int x0 = (int) fx, x1 = Math.min(w - 1, x0 + 1);
				double tx = fx - x0;
				double a = v[y0 * w + x0], b = v[y0 * w + x1], c = v[y1 * w + x0], d = v[y1 * w + x1];
				double s = Double.isNaN(a) || Double.isNaN(b) || Double.isNaN(c) || Double.isNaN(d) ? v[(int) Math.round(fy) * w + (int) Math.round(fx)]
						: (a * (1 - tx) + b * tx) * (1 - ty) + (c * (1 - tx) + d * tx) * ty;
				rgb[y * bw + x] = Double.isNaN(s) ? 0xffffff : GlobeDisplay.rampArgb(ramp, s, min, span) & 0xffffff;
			}
		}
		return new GridDisplay.Background(rgb, bw, bh, null);
	}

	private static void flipRows(double[] v, int w, int h) {
		double[] row = new double[w];
		for (int y = 0; y < h / 2; y++) {
			System.arraycopy(v, y * w, row, 0, w);
			System.arraycopy(v, (h - 1 - y) * w, v, y * w, w);
			System.arraycopy(row, 0, v, (h - 1 - y) * w, w);
		}
	}

	/** The size of a pixel of the tiles (256 pixels) at a zoom level in Web Mercator meters. */
	public static double tileResolution(int zoom) {
		return 2 * HALF / 256 / Math.pow(2, zoom);
	}

	static String num(double v) {
		return String.format(Locale.ROOT, "%.10f", v);
	}
}

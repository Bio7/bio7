/*******************************************************************************
 * Copyright (c) 2007-2026 M. Austenfeld
 *
 * This program and the accompanying materials are made available under
 * the terms of the Eclipse Public License 2.0 which is available at
 * https://www.eclipse.org/legal/epl-2.0
 *
 * Contributors:
 * Marcel Austenfeld - initial API and implementation
 *******************************************************************************/
package com.eco.bio7.simulation;

import java.util.ArrayList;

/**
 * A simulation of agents on the Earth (e.g., migrating animals, cities in an
 * epidemic, ships): the agents ({@link GeoAgent}) have a longitude and a
 * latitude and are displayed as points on the WorldWind globe of Bio7 (the
 * WorldWind perspective is opened) and on a map in the HTML export (online
 * base maps).
 *
 * <pre>
 * public class Walkers extends GeoAgentModel&lt;GeoAgent&gt; {
 * 	public void init() {
 * 		area(51.6, 10.5, 51.9, 10.9);
 * 		for (int i = 0; i &lt; 50; i++)
 * 			agents.add(new GeoAgent(random(10.5, 10.9), random(51.6, 51.9)));
 * 	}
 *
 * 	public void step() {
 * 		for (GeoAgent a : agents)
 * 			move(a, random(-0.5, 0.5), random(-0.5, 0.5)); // km to the east and north
 * 	}
 * }
 * </pre>
 *
 * @param <A> the class of the agents
 */
public abstract class GeoAgentModel<A extends GeoAgent> extends Simulation {

	/** The mean radius of the Earth in km. */
	public static final double EARTH_RADIUS = 6371.0088;

	/** The agents. */
	public ArrayList<A> agents = new ArrayList<>();

	/** The area of the view (WGS84 degrees). */
	public double south = -60, west = -180, north = 75, east = 180;

	/** The radius of the points in pixels (agents without an own size). */
	public double agentSize = 4;

	/** The color of the agents without an own color. */
	public String agentColor = "#d62728";

	/**
	 * The display of the agents on the globe: "point" (default), or a 3D shape
	 * (OpenGL, lighted, in the altitude of the agent): "sphere", "cone" (pointing in
	 * the heading), "box" or "cylinder". The HTML map shows points.
	 */
	public String agentShape = "point";

	/** The radius of the 3D shapes in meters. */
	public double agentSizeMeters = 300;

	/** The pitch of the view of the globe in degrees (0: from above, e.g. 60: an oblique view). */
	public double viewPitch = 0;

	private final GlobeDisplay globe = new GlobeDisplay();
	private final java.util.IdentityHashMap<GeoAgent, double[]> last = new java.util.IdentityHashMap<>();
	private boolean flown;

	/** Sets the area of the view (the globe flies to it, the map shows it). */
	public void area(double south, double west, double north, double east) {
		this.south = south;
		this.west = west;
		this.north = north;
		this.east = east;
		flown = false;
	}

	/** The distance of two agents in km (great circle). */
	public double distanceKm(GeoAgent a, GeoAgent b) {
		return distanceKm(a.lon, a.lat, b.lon, b.lat);
	}

	/**
	 * The distance of two positions (longitude, latitude in degrees) in km (great
	 * circle; with the trigonometric functions of Java or the browser, the last
	 * digits can differ in the HTML export).
	 */
	public static double distanceKm(double lon1, double lat1, double lon2, double lat2) {
		double p1 = Math.toRadians(lat1), p2 = Math.toRadians(lat2);
		double dp = p2 - p1, dl = Math.toRadians(lon2 - lon1);
		double h = StrictMath.sin(dp / 2) * StrictMath.sin(dp / 2) + StrictMath.cos(p1) * StrictMath.cos(p2) * StrictMath.sin(dl / 2) * StrictMath.sin(dl / 2);
		return 2 * EARTH_RADIUS * StrictMath.asin(Math.min(1, Math.sqrt(h)));
	}

	/* The coefficients of the cosine series (1 / (2k)! with the sign) */
	private static final double[] COS = { 1.0, -0.5, 0.041666666666666664, -0.001388888888888889, 2.48015873015873e-05, -2.755731922398589e-07, 2.08767569878681e-09, -1.1470745597729725e-11, 4.779477332387385e-14, -1.5619206968586225e-16, 4.110317623312165e-19, -8.896791392450574e-22 };

	/**
	 * The cosine of a latitude in degrees (-90 to 90) with a series of the same
	 * operations in Java and JavaScript (the same digits in Bio7 and the browser,
	 * the error is below 1e-15).
	 */
	public static double cosLat(double latDeg) {
		double x = latDeg * (Math.PI / 180), x2 = x * x, c = COS[11];
		for (int k = 10; k >= 0; k--) {
			c = c * x2 + COS[k];
		}
		return c;
	}

	/** The cosine of an angle in degrees (the same digits in Java and JavaScript). */
	public static double cosDeg(double deg) {
		double d = deg % 360;
		if (d > 180) {
			d -= 360;
		} else if (d < -180) {
			d += 360;
		}
		d = Math.abs(d);
		return d <= 90 ? cosLat(d) : -cosLat(180 - d);
	}

	/** The sine of an angle in degrees (the same digits in Java and JavaScript). */
	public static double sinDeg(double deg) {
		return cosDeg(90 - deg);
	}

	/** Moves the agent by km to the east and to the north. */
	public void move(GeoAgent a, double eastKm, double northKm) {
		a.lat += northKm / 110.574;
		a.lon += eastKm / (111.320 * cosLat(a.lat));
		if (a.lon > 180) {
			a.lon -= 360;
		} else if (a.lon < -180) {
			a.lon += 360;
		}
		a.lat = Math.max(-89.9, Math.min(89.9, a.lat));
	}

	/**
	 * Moves the agent towards the position by at most km (on the straight line of
	 * the map, which is precise enough for short steps).
	 *
	 * @return true if the agent reached the position
	 */
	public boolean moveTowards(GeoAgent a, double lon, double lat, double km) {
		double eastKm = (lon - a.lon) * 111.320 * cosLat((lat + a.lat) / 2);
		double northKm = (lat - a.lat) * 110.574;
		double d = Math.sqrt(eastKm * eastKm + northKm * northKm);
		if (d <= km) {
			a.lon = lon;
			a.lat = lat;
			return true;
		}
		move(a, eastKm / d * km, northKm / d * km);
		return false;
	}

	/** The other agents within the radius (km) of the agent. */
	public ArrayList<A> neighborsKm(A agent, double km) {
		ArrayList<A> found = new ArrayList<>();
		for (int i = 0; i < agents.size(); i++) {
			A o = agents.get(i);
			if (o != agent && distanceKm(agent, o) <= km) {
				found.add(o);
			}
		}
		return found;
	}

	/* ===================== The map: a georeferenced image in Bio7 ===================== */

	/** The size of the map in cells (pixels of its data; 0: no map, the globe). */
	public int width, height;

	/**
	 * The map in Web Mercator (EPSG:3857, as the online maps): the upper left
	 * corner and the size of a cell in meters of the projection (cellHeight is
	 * negative), the size of a cell on the ground at the center of the map.
	 */
	public double originX, originY, cellWidth = 1, cellHeight = -1, cellSizeMeters = 1;

	/** The coordinate system of the map (WKT of EPSG:3857, empty without a map). */
	public String crs = "";

	/* The data of the map (the GDAL functions of a georeferenced grid) */
	private final MapData mapData = new MapData(this);
	private final java.util.Map<String, double[]> loadedLayers = new java.util.LinkedHashMap<>(), layers = new java.util.LinkedHashMap<>();
	private final java.util.Map<String, GridDisplay.Background> backgrounds = new java.util.LinkedHashMap<>();
	private volatile String shownBackground;
	private volatile double[] shownValues;
	private volatile double shownMin, shownMax;
	private volatile String[] shownColors;
	private boolean loaded, onGlobe;
	private GridDisplay mapDisplay;
	private String attributionText;
	private final java.util.List<String> sources = new ArrayList<>();

	/* The GDAL functions of a georeferenced grid for the map (not a running model) */
	static final class MapData extends GeoGridModel {
		private final Simulation owner;

		MapData(Simulation owner) {
			this.owner = owner;
			headless = true;
		}

		@Override
		protected void load() {
		}

		@Override
		public void init() {
		}

		@Override
		public void step() {
		}

		@Override
		String resolve(String file) {
			return owner.resolve(file);
		}

		@Override
		String resolveOutput(String file) {
			return owner.resolveOutput(file);
		}
	}

	/**
	 * Loads the data of the map with GDAL (in Bio7, once before the first init;
	 * not in the HTML page, which gets the loaded layers). Call
	 * {@link #map(String, int)} first, then {@link #addLayer(String, double[])}
	 * with {@link #raster(String)} or {@link #vector(String, double)}. A model with
	 * load() is shown on a georeferenced image in ImageJ (the Geo panel shows the
	 * coordinates); showOnGlobe() shows it on the WorldWind globe instead.
	 */
	protected void load() {
	}

	/* true if the class (or the script) has an own load(): the model is shown on the map */
	boolean hasLoad() {
		for (Class<?> c = getClass(); c != null && c != GeoAgentModel.class; c = c.getSuperclass()) {
			try {
				c.getDeclaredMethod("load");
				return true;
			} catch (NoSuchMethodException e) {
				/* The superclass */
			}
		}
		return false;
	}

	/**
	 * The map of a raster (call it in load()): the area of the raster (in degrees)
	 * in Web Mercator with the number of the columns (the rows from the aspect),
	 * e.g., map("data/geo/harz_dem.tif", 300). Sets the area of the model.
	 */
	protected void map(String file, int columns) {
		double[] b = mapData.rasterBounds(file);
		map(b[0], b[1], b[2], b[3], columns);
	}

	/** The map of an area in degrees (call it in load()) with the number of the columns. */
	protected void map(double south, double west, double north, double east, int columns) {
		mapData.mercatorGrid(south, west, north, east, columns);
		width = mapData.width;
		height = mapData.height;
		originX = mapData.originX;
		originY = mapData.originY;
		cellWidth = mapData.cellWidth;
		cellHeight = mapData.cellHeight;
		cellSizeMeters = mapData.cellSizeMeters;
		crs = mapData.crs;
		area(south, west, north, east);
	}

	private void checkMap() {
		if (width <= 0) {
			throw new IllegalStateException("Define the map first (in load()): map(file, columns) or map(south, west, north, east, columns)");
		}
	}

	/** The first band of a raster on the map (bilinear, no data: NaN; in load()). */
	protected double[] raster(String file) {
		return raster(file, 1, "bilinear");
	}

	/** A band of a raster on the map ("near" or "mode" for classes; in load()). */
	protected double[] raster(String file, int band, String resampling) {
		checkMap();
		sources.add(new java.io.File(file).getName());
		return mapData.raster(file, band, resampling);
	}

	/** Vectors on the map: the value inside, 0 outside (in load()). */
	protected double[] vector(String file, double value) {
		checkMap();
		sources.add(new java.io.File(file).getName());
		return mapData.vector(file, value);
	}

	/** Vectors on the map with the value of an attribute, 0 outside (in load()). */
	protected double[] vector(String file, String attribute) {
		checkMap();
		sources.add(new java.io.File(file).getName());
		return mapData.vector(file, attribute);
	}

	/** Adds a layer (index y * width + x) for init() and step() (in load()). */
	protected void addLayer(String name, double[] values) {
		checkMap();
		if (values == null || values.length != width * height) {
			throw new IllegalArgumentException("The layer " + name + " has " + (values == null ? 0 : values.length) + " values, the map " + width * height);
		}
		loadedLayers.put(name, values);
	}

	/**
	 * A map under the agents (call it in load()): an RGB raster (e.g., a satellite
	 * image or a drawn map, bands 1 to 3) on the map. The first one is shown; see
	 * showBackground(name).
	 */
	protected void background(String name, String file) {
		checkMap();
		try (com.eco.bio7.gdal.GdalDataset d = com.eco.bio7.gdal.Gdal.open(resolve(file))) {
			double[] e = mapExtent();
			addBackground(name, MapBackgrounds.warp(d, crs, e[0], e[1], e[2], e[3], backgroundWidth(), backgroundHeight(), false, null));
		}
		sources.add(new java.io.File(file).getName());
	}

	/**
	 * A web map under the agents (call it in load(); the tiles are loaded from the
	 * internet once and cached): "topo" (OpenTopoMap), "osm" (OpenStreetMap),
	 * "satellite" (Sentinel-2 cloudless of EOX), the name of a web map of the GDAL preferences ("custom": the first) or a tile address with {z}, {x}
	 * and {y} (256 pixels, Web Mercator). The attribution of the map is shown in
	 * the image. Use web maps by the terms of their providers.
	 */
	protected void backgroundWeb(String name, String source) {
		backgroundWeb(name, source, null);
	}

	/** A web map with the attribution of a tile address (see backgroundWeb(name, source)). */
	protected void backgroundWeb(String name, String source, String attribution) {
		checkMap();
		double[] e = mapExtent();
		addBackground(name, MapBackgrounds.web(source, attribution, crs, e[0], e[1], e[2], e[3], backgroundWidth(), backgroundHeight(), false));
	}

	/**
	 * Values on the cells of the map as a background (call it in load()), e.g., a
	 * hillshade: backgroundValues("Relief", hillshade(elevation), 0, 1, "#000000",
	 * "#ffffff").
	 */
	protected void backgroundValues(String name, double[] values, double min, double max, String... colors) {
		checkMap();
		addBackground(name, MapBackgrounds.values(values, width, height, min, max, colors));
	}

	private void addBackground(String name, GridDisplay.Background b) {
		backgrounds.put(name, b);
		if (shownBackground == null) {
			shownBackground = name;
		}
	}

	/* The extent of the map in Web Mercator: min x, min y, max x, max y */
	private double[] mapExtent() {
		return new double[] { originX, originY + cellHeight * height, originX + cellWidth * width, originY };
	}

	/* The pixels of the backgrounds: the size of the image of the map */
	private int backgroundWidth() {
		return width * GridDisplay.shapeScale(width, height);
	}

	private int backgroundHeight() {
		return height * GridDisplay.shapeScale(width, height);
	}

	/** The sources of the data (shown on the map of the HTML export; in load()). */
	protected void attribution(String text) {
		attributionText = text;
	}

	/** Shows the model on the WorldWind globe instead of the map image (in load()). */
	protected void showOnGlobe() {
		onGlobe = true;
	}

	/** true if the model is shown on the georeferenced image (it has a map, not on the globe). */
	boolean onMap() {
		return width > 0 && !onGlobe;
	}

	/** A copy of a loaded layer for this setup (index y * width + x), null if unknown. */
	public double[] layer(String name) {
		return layers.get(name);
	}

	/** Shows values on the cells of the map (e.g., a layer) with a color map (#rrggbbaa: over the background). */
	public void showValues(double[] values, double min, double max, String... colors) {
		shownValues = values;
		shownMin = min;
		shownMax = max;
		shownColors = colors.length >= 2 ? colors : ValueGridModel.VIRIDIS;
	}

	/** Hides the values (only the background is shown). */
	public void hideValues() {
		shownValues = null;
	}

	/** Shows a background (see background(name, file)); null: none (white). */
	public void showBackground(String name) {
		shownBackground = name;
	}

	/** The names of the backgrounds. */
	public String[] backgroundNames() {
		return backgrounds.keySet().toArray(new String[0]);
	}

	/** The x of a longitude in cells of the map (0 at the left border, fractional). */
	public double mapX(double lon) {
		return (lon * MERCATOR / 180 - originX) / cellWidth;
	}

	/** The y of a latitude in cells of the map (0 at the upper border, fractional). */
	public double mapY(double lat) {
		return (GeoGridModel.mercatorY(lat) - originY) / cellHeight;
	}

	/** The column of the cell at the position, -1 outside of the map. */
	public int colAt(double lon, double lat) {
		double x = mapX(lon);
		return width > 0 && x >= 0 && x < width ? (int) Math.floor(x) : -1;
	}

	/** The row of the cell at the position, -1 outside of the map. */
	public int rowAt(double lon, double lat) {
		double y = mapY(lat);
		return height > 0 && y >= 0 && y < height ? (int) Math.floor(y) : -1;
	}

	/** The longitude of the center of a column of the map. */
	public double lon(int x) {
		return (originX + (x + 0.5) * cellWidth) / MERCATOR * 180;
	}

	/** The latitude of the center of a row of the map. */
	public double lat(int y) {
		return GeoGridModel.mercatorLat(originY + (y + 0.5) * cellHeight);
	}

	/** true if the position is on the map. */
	public boolean insideMap(double lon, double lat) {
		return colAt(lon, lat) >= 0 && rowAt(lon, lat) >= 0;
	}

	/**
	 * The value of a layer at the position (bilinear between the centers of the
	 * cells; the nearest cell beside no data; NaN outside of the map).
	 */
	public double valueAt(double[] layer, double lon, double lat) {
		return sample(layer, mapX(lon), mapY(lat));
	}

	/* The value at x, y in cells (bilinear) */
	private double sample(double[] layer, double x, double y) {
		if (layer == null || width <= 0 || !(x >= 0 && x < width && y >= 0 && y < height)) {
			return Double.NaN;
		}
		double fx = Math.max(0, Math.min(width - 1, x - 0.5)), fy = Math.max(0, Math.min(height - 1, y - 0.5));
		int x0 = (int) Math.floor(fx), y0 = (int) Math.floor(fy), x1 = Math.min(width - 1, x0 + 1), y1 = Math.min(height - 1, y0 + 1);
		double tx = fx - x0, ty = fy - y0;
		double a = layer[y0 * width + x0], b = layer[y0 * width + x1], c = layer[y1 * width + x0], d = layer[y1 * width + x1];
		if (Double.isNaN(a) || Double.isNaN(b) || Double.isNaN(c) || Double.isNaN(d)) {
			int nx = Math.min(width - 1, (int) Math.floor(x)), ny = Math.min(height - 1, (int) Math.floor(y));
			return layer[ny * width + nx];
		}
		return (a * (1 - tx) + b * tx) * (1 - ty) + (c * (1 - tx) + d * tx) * ty;
	}

	/**
	 * The slope of a layer of elevations (meters) at the position in degrees (the
	 * differences over a cell to each side; NaN outside of the map).
	 */
	public double slopeAt(double[] elevation, double lon, double lat) {
		double x = mapX(lon), y = mapY(lat);
		if (!(x >= 0 && x < width && y >= 0 && y < height)) {
			return Double.NaN;
		}
		/* The size of a cell on the ground at the latitude (Web Mercator) */
		double ground = Math.abs(cellWidth) * cosLat(lat);
		double xl = Math.max(0, x - 1), xr = Math.min(width - 1e-9, x + 1), yu = Math.max(0, y - 1), yd = Math.min(height - 1e-9, y + 1);
		double dzdx = (sample(elevation, xr, y) - sample(elevation, xl, y)) / ((xr - xl) * ground);
		double dzdy = (sample(elevation, x, yd) - sample(elevation, x, yu)) / ((yd - yu) * ground);
		return Math.toDegrees(Math.atan(Math.sqrt(dzdx * dzdx + dzdy * dzdy)));
	}

	/** The geotransform of the map (GDAL: the upper left corner, the cell size in meters of EPSG:3857). */
	public double[] geoTransform() {
		return new double[] { originX, cellWidth, 0, originY, 0, cellHeight };
	}

	/**
	 * Writes values on the map (e.g., a layer or the counts of the agents per
	 * cell) as a GeoTIFF in EPSG:3857 (Float32, NaN: no data). A relative path is
	 * in the project of the model. Only in Bio7.
	 */
	public void saveGeoTiff(String file, double[] values) {
		checkMap();
		mapData.writeGeoTiff(file, values, false);
	}

	/** The number of the agents in each cell of the map (index y * width + x), e.g., for saveGeoTiff. */
	public double[] agentCounts() {
		checkMap();
		double[] n = new double[width * height];
		for (int i = 0; i < agents.size(); i++) {
			GeoAgent a = agents.get(i);
			int x = colAt(a.lon, a.lat), y = rowAt(a.lon, a.lat);
			if (x >= 0 && y >= 0) {
				n[y * width + x]++;
			}
		}
		return n;
	}

	private static final double MERCATOR = 20037508.342789244;

	/* The field functions (diffuse, laplacian, gradientX, flowDown, ...) on the map: meters, no connected borders */
	@Override
	int fieldWidth() {
		if (width <= 0) {
			throw noGrid();
		}
		return width;
	}

	@Override
	int fieldHeight() {
		return height;
	}

	@Override
	double fieldSpacing() {
		return cellSizeMeters;
	}

	/** The loaded data for the HTML export (null without a map): the map, the bounds and the layers. */
	public java.util.Map<String, Object> exportData() {
		if (width <= 0) {
			return null;
		}
		java.util.Map<String, Object> m = new java.util.LinkedHashMap<>();
		m.put("width", width);
		m.put("height", height);
		m.put("originX", originX);
		m.put("originY", originY);
		m.put("cellWidth", cellWidth);
		m.put("cellHeight", cellHeight);
		m.put("cellSizeMeters", cellSizeMeters);
		m.put("south", south);
		m.put("west", west);
		m.put("north", north);
		m.put("east", east);
		m.put("mode", "mercator");
		m.put("layers", loadedLayers);
		m.put("sources", attributionText != null ? attributionText : String.join(", ", sources.stream().distinct().toList()));
		return m;
	}

	@Override
	String[] displayViews() {
		return hasLoad() && !onGlobe ? new String[] { "com.eco.bio7.imagej" } : new String[] { GlobeDisplay.VIEW };
	}

	@Override
	String[] optionsView() {
		return hasLoad() && !onGlobe ? new String[] { GeoGridModel.GEO_VIEW, "Geo" } : new String[] { GlobeDisplay.OPTIONS_VIEW, "Options WorldWind" };
	}

	@Override
	protected void prepareDisplay() {
		agents = new ArrayList<>();
		flown = false;
		last.clear();
		loadOnce();
		/* A copy of the layers for each setup (the model can change them) */
		layers.clear();
		for (java.util.Map.Entry<String, double[]> e : loadedLayers.entrySet()) {
			layers.put(e.getKey(), e.getValue().clone());
		}
		shownValues = null;
		if (onMap()) {
			if (!headless) {
				GridDisplay.prepare();
			}
			return;
		}
		if (!arrangeViews && !headless) {
			GlobeDisplay.open();
		}
	}

	/* Runs load() once (before the first init) */
	void loadOnce() {
		if (!loaded && hasLoad()) {
			loadedLayers.clear();
			backgrounds.clear();
			sources.clear();
			shownBackground = null;
			onGlobe = false;
			load();
			loaded = true;
			/* showOnGlobe() in load(): the globe and its options in the Custom perspective */
			if (onGlobe && arrangeViews && Simulation.hasDisplay() && !headless) {
				if (org.eclipse.swt.widgets.Display.getCurrent() != null) {
					SimulationLayout.arrange(this);
				} else {
					org.eclipse.ui.PlatformUI.getWorkbench().getDisplay().syncExec(() -> SimulationLayout.arrange(this));
				}
			}
		}
	}

	/* The shapes of the map: the drawing of the step and the agents in cells of the map (sizes in pixels of the image) */
	@Override
	public java.util.List<Shape> getDrawing() {
		java.util.List<Shape> d = super.getDrawing();
		if (!onMap()) {
			return d;
		}
		double scale = GridDisplay.shapeScale(width, height);
		java.util.List<Shape> out = new ArrayList<>();
		for (Shape s : d) {
			Shape m = toMap(s, scale);
			if (m != null) {
				out.add(m);
			}
		}
		java.util.List<A> copy;
		try {
			copy = new ArrayList<>(agents);
		} catch (RuntimeException e) {
			copy = java.util.List.of();
		}
		for (A a : copy) {
			if (a == null) {
				continue;
			}
			double x = mapX(a.lon), y = mapY(a.lat), r = (a.size > 0 ? a.size : agentSize) / scale;
			if (a.image != null && !a.image.isEmpty()) {
				out.add(new Shape("image", new double[] { x, y }, null, null, a.image, 4 * r, Double.isNaN(a.heading) ? 0 : a.heading));
			} else {
				out.add(new Shape("circle", new double[] { x, y, r }, "#00000088", a.color == null ? agentColor : a.color, null, 1, 0));
			}
			if (a.label != null && !a.label.isEmpty()) {
				out.add(new Shape("text", new double[] { x + r + 2 / scale, y + 4 / scale }, "#000000", null, a.label, 11 / scale, 0));
			}
		}
		return out;
	}

	/* A shape of the model (longitude and latitude, the radius in km, sizes in pixels) in cells of the map; null: not on the map (3D) */
	private Shape toMap(Shape s, double scale) {
		double[] p = s.p;
		switch (s.kind) {
		case "line", "path", "polygon" -> {
			double[] q = new double[p.length];
			for (int i = 0; i + 1 < p.length; i += 2) {
				q[i] = mapX(p[i]);
				q[i + 1] = mapY(p[i + 1]);
			}
			return new Shape(s.kind, q, s.stroke, s.fill, s.text, s.width / scale, s.angle);
		}
		case "circle" -> {
			double ground = Math.abs(cellWidth) * cosLat(p[1]);
			return new Shape("circle", new double[] { mapX(p[0]), mapY(p[1]), p[2] * 1000 / ground }, s.stroke, s.fill, s.text, s.width / scale, s.angle);
		}
		case "rect" -> {
			double x0 = mapX(p[0]), y0 = mapY(p[1]), x1 = mapX(p[0] + p[2]), y1 = mapY(p[1] + p[3]);
			return new Shape("rect", new double[] { Math.min(x0, x1), Math.min(y0, y1), Math.abs(x1 - x0), Math.abs(y1 - y0) }, s.stroke, s.fill, s.text, s.width / scale, s.angle);
		}
		case "text", "image" -> {
			return new Shape(s.kind, new double[] { mapX(p[0]), mapY(p[1]) }, s.stroke, s.fill, s.text, s.width / scale, s.angle, 0, s.overlay);
		}
		default -> {
			return null;
		}
		}
	}

	/* The map with the background, the values and the agents in ImageJ */
	private void displayMap() {
		if (mapDisplay == null) {
			mapDisplay = new GridDisplay(modelName());
		}
		int n = width * height;
		GridDisplay.Background bg = shownBackground == null ? null : backgrounds.get(shownBackground);
		double[] v = shownValues;
		if (v != null && v.length == n) {
			/* The values with the alpha of their colors over the background (or white) */
			double lo = shownMin, span = shownMax - shownMin == 0 ? 1 : shownMax - shownMin;
			String[] ramp = shownColors;
			mapDisplay.showOver(width, height, i -> Double.isNaN(v[i]) ? 0 : GlobeDisplay.rampArgb(ramp, v[i], lo, span), bg, false, this::display, this);
		} else {
			mapDisplay.showOver(width, height, i -> 0, bg, false, this::display, this);
		}
	}

	/** The ImageJ image of the map (null before the first display or without a map). */
	public ij.ImagePlus getImage() {
		return mapDisplay == null ? null : mapDisplay.getImage();
	}

	@Override
	protected void display() {
		if (onMap()) {
			displayMap();
			return;
		}
		if (!flown) {
			flown = true;
			globe.flyTo(south, west, north, east, viewPitch);
		}
		int n = agents.size();
		double[] lon = new double[n], lat = new double[n], sizes = new double[n], altitude = new double[n], heading = new double[n], meters = new double[n];
		String[] colors = new String[n], labels = new String[n], images = new String[n], models = new String[n], animations = new String[n];
		java.util.IdentityHashMap<GeoAgent, double[]> now = new java.util.IdentityHashMap<>();
		for (int i = 0; i < n; i++) {
			A a = agents.get(i);
			lon[i] = a.lon;
			lat[i] = a.lat;
			colors[i] = a.color == null ? agentColor : a.color;
			sizes[i] = a.size > 0 ? a.size : agentSize;
			labels[i] = a.label;
			images[i] = a.image;
			models[i] = a.model;
			animations[i] = a.animation;
			altitude[i] = a.altitude;
			meters[i] = agentSizeMeters;
			/* The heading: given, else the direction of the last movement (only for the display) */
			double[] before = last.get(a);
			double h = before == null ? 0 : before[2];
			if (before != null && (before[0] != a.lon || before[1] != a.lat)) {
				h = Math.toDegrees(Math.atan2((a.lon - before[0]) * Math.cos(Math.toRadians(a.lat)), a.lat - before[1]));
			}
			heading[i] = Double.isNaN(a.heading) ? h : a.heading;
			now.put(a, new double[] { a.lon, a.lat, heading[i] });
		}
		synchronized (last) {
			last.clear();
			last.putAll(now);
		}
		/* The agents (points, images, 3D shapes, glTF models) and the shapes (longitude and latitude, the radius in km) */
		GlobeDisplay.Agents shown = new GlobeDisplay.Agents(lon, lat, colors, sizes, labels, altitude, heading, meters, images, models, animations, agentShape, getImageFiles(),
				getModelFiles());
		globe.showAgents(shown, new GlobeDisplay.Drawing(getDrawing(), getImageFiles(), (x, y) -> new double[] { x, y }, 1000), this::display);
	}
}

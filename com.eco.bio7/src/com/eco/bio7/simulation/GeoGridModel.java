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

import java.io.File;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import org.eclipse.core.resources.IResource;
import org.eclipse.core.resources.ResourcesPlugin;

import com.eco.bio7.gdal.CoordinateTransform;
import com.eco.bio7.gdal.Gdal;
import com.eco.bio7.gdal.GdalDataset;
import com.eco.bio7.gdal.SpatialReference;

/**
 * A simulation on a georeferenced grid (a geospatial model, e.g., a wildfire
 * on a terrain, a runoff or a species dispersal): the grid and its data layers
 * are read with GDAL in Bio7 (rasters and vectors in any format of GDAL, e.g.,
 * GeoTIFF, GeoPackage, Shapefile, GeoJSON) and resampled or rasterized to the
 * cells. The cells have states (as a {@link GridModel}) and the model can show
 * a layer of values with a color map ({@link #showValues}).
 * <p>
 * The data is loaded in {@link #load()} (once, before the first init):
 *
 * <pre>
 * protected void load() {
 * 	grid("data/geo/dem.tif", 200); // the grid: the extent and the coordinate system of the raster, 200 columns
 * 	addLayer("elevation", raster("data/geo/dem.tif")); // a raster on the cells (bilinear)
 * 	addLayer("lakes", vector("data/geo/lakes.geojson", 1)); // vectors on the cells (1 inside, 0 outside)
 * }
 * </pre>
 *
 * init() and step() use the layers with {@link #layer(String)} (a copy for each
 * setup, the model can change it). Relative paths are found in the project of
 * the model.
 * <p>
 * The HTML export embeds the loaded layers (the page needs no GDAL) and shows
 * the grid on a map (OpenStreetMap and other base maps, online). load() is not
 * exported: compile and run the model in Bio7 before the export.
 */
public abstract class GeoGridModel extends GridModel {

	private static final double MERCATOR = 20037508.342789244;

	/** The projected coordinates of the upper left corner of the grid and the size of a cell (cellHeight is negative for north up). */
	public double originX, originY, cellWidth = 1, cellHeight = -1;

	/** The size of a cell on the ground in meters (approximately, at the center of the grid). */
	public double cellSizeMeters = 1;

	/** The geographic bounds of the grid (WGS84 degrees). */
	public double south, west, north, east;

	/** The coordinate system of the grid (WKT). */
	public String crs = "";

	/* "mercator" (EPSG:3857), "geographic" (degrees) or "other" (the bounds are interpolated) */
	private String mode = "other";

	private final Map<String, double[]> data = new LinkedHashMap<>();
	private final Map<String, double[]> working = new LinkedHashMap<>();
	private boolean loaded;
	private final List<String> sources = new ArrayList<>();
	private String attribution;

	private boolean onGlobe;
	private boolean flown;
	private final GlobeDisplay globe = new GlobeDisplay();

	private double[] shownValues;
	private double shownMin, shownMax;
	private String[] shownColors;

	/**
	 * Loads the grid and the layers with GDAL (in Bio7, once before the first
	 * init; not exported: the page gets the loaded layers). Call
	 * {@link #grid(String, int)} first, then {@link #addLayer(String, double[])}
	 * with {@link #raster(String)} or {@link #vector(String, double)}.
	 */
	protected abstract void load();

	/* The kind of the coordinates: "mercator", "geographic" or "other" */
	String mode() {
		return mode;
	}

	/* ===================== Loading (GDAL) ===================== */

	/**
	 * Defines the grid by a raster: its extent and coordinate system, the number of
	 * the columns (the rows from the aspect of the raster).
	 */
	protected void grid(String file, int columns) {
		ensureGdal();
		try (GdalDataset d = Gdal.open(resolve(file))) {
			double[] gt = d.geoTransform();
			double w = gt[1] * d.width(), h = gt[5] * d.height();
			int rows = Math.max(1, (int) Math.round(columns * Math.abs(h / w)));
			originX = gt[0];
			originY = gt[3];
			cellWidth = w / columns;
			cellHeight = h / rows;
			crs = d.projection();
			width = columns;
			height = rows;
			SpatialReference srs = d.spatialReference();
			String auth = srs == null ? null : srs.authority();
			mode = "EPSG:3857".equals(auth) || "EPSG:900913".equals(auth) ? "mercator" : srs != null && srs.isGeographic() ? "geographic" : "other";
			/* The geographic bounds (the corners in WGS84) */
			try (SpatialReference wgs = SpatialReference.fromEpsg(4326); CoordinateTransform ct = srs.transformTo(wgs)) {
				double[] xs = { originX, originX + w, originX, originX + w }, ys = { originY, originY, originY + h, originY + h };
				ct.transform(xs, ys);
				west = Math.min(xs[0], xs[2]);
				east = Math.max(xs[1], xs[3]);
				north = Math.max(ys[0], ys[1]);
				south = Math.min(ys[2], ys[3]);
			}
			double latC = (south + north) / 2;
			if (mode.equals("mercator")) {
				cellSizeMeters = Math.abs(cellWidth) * Math.cos(Math.toRadians(latC));
			} else if (mode.equals("geographic")) {
				cellSizeMeters = Math.abs(cellWidth) * 111320 * Math.cos(Math.toRadians(latC));
			} else {
				cellSizeMeters = Math.abs(cellWidth);
			}
			sources.add(new File(file).getName());
		}
		cells = new int[width * height];
		next = new int[width * height];
	}

	/*
	 * A grid in Web Mercator (EPSG:3857, as the maps of the HTML page) on the area
	 * in degrees: the columns, the rows from the aspect (the map of a
	 * GeoAgentModel)
	 */
	void mercatorGrid(double south, double west, double north, double east, int columns) {
		ensureGdal();
		if (!(north > south) || !(east > west) || columns < 1) {
			throw new IllegalArgumentException("A map needs south < north, west < east and at least one column");
		}
		double x0 = west * MERCATOR / 180, x1 = east * MERCATOR / 180, y0 = mercatorY(north), y1 = mercatorY(south);
		int rows = Math.max(1, (int) Math.round(columns * (y0 - y1) / (x1 - x0)));
		originX = x0;
		originY = y0;
		cellWidth = (x1 - x0) / columns;
		cellHeight = -(y0 - y1) / rows;
		try (SpatialReference m = SpatialReference.fromEpsg(3857)) {
			crs = m.toWkt();
		}
		mode = "mercator";
		width = columns;
		height = rows;
		this.south = south;
		this.west = west;
		this.north = north;
		this.east = east;
		cellSizeMeters = Math.abs(cellWidth) * Math.cos(Math.toRadians((south + north) / 2));
		cells = new int[width * height];
		next = new int[width * height];
	}

	/* The y of Web Mercator (meters) of a latitude */
	static double mercatorY(double lat) {
		return Math.log(Math.tan((90 + lat) * Math.PI / 360)) / (Math.PI / 180) * MERCATOR / 180;
	}

	/* The latitude of a y of Web Mercator (meters) */
	static double mercatorLat(double y) {
		return 180 / Math.PI * (2 * Math.atan(Math.exp(y / MERCATOR * Math.PI)) - Math.PI / 2);
	}

	/* The bounds of a raster in degrees (south, west, north, east; the corners in WGS84) */
	double[] rasterBounds(String file) {
		ensureGdal();
		try (GdalDataset d = Gdal.open(resolve(file))) {
			double[] gt = d.geoTransform();
			double w = gt[1] * d.width(), h = gt[5] * d.height();
			SpatialReference srs = d.spatialReference();
			if (srs == null) {
				throw new IllegalArgumentException("The raster " + file + " has no coordinate system");
			}
			try (SpatialReference wgs = SpatialReference.fromEpsg(4326); CoordinateTransform ct = srs.transformTo(wgs)) {
				double[] xs = { gt[0], gt[0] + w, gt[0], gt[0] + w }, ys = { gt[3], gt[3], gt[3] + h, gt[3] + h };
				ct.transform(xs, ys);
				return new double[] { Math.min(Math.min(ys[0], ys[1]), Math.min(ys[2], ys[3])), Math.min(Math.min(xs[0], xs[1]), Math.min(xs[2], xs[3])),
						Math.max(Math.max(ys[0], ys[1]), Math.max(ys[2], ys[3])), Math.max(Math.max(xs[0], xs[1]), Math.max(xs[2], xs[3])) };
			} finally {
				srs.close();
			}
		}
	}

	/** The first band of a raster on the cells (bilinear resampling, no data: NaN). */
	protected double[] raster(String file) {
		return raster(file, 1, "bilinear");
	}

	/**
	 * A band of a raster on the cells (reprojected to the grid if needed).
	 *
	 * @param resampling "near", "bilinear", "cubic", "average", "mode", ... (e.g.,
	 *                   "near" or "mode" for classes like land use)
	 */
	protected double[] raster(String file, int band, String resampling) {
		checkGrid();
		ensureGdal();
		try (GdalDataset d = Gdal.open(resolve(file));
				GdalDataset w = Gdal.warp(d, "", "-of", "MEM", "-t_srs", crs, "-te", num(Math.min(originX, originX + cellWidth * width)), num(Math.min(originY, originY + cellHeight * height)),
						num(Math.max(originX, originX + cellWidth * width)), num(Math.max(originY, originY + cellHeight * height)), "-ts", String.valueOf(width), String.valueOf(height), "-r", resampling,
						"-ot", "Float64", "-dstnodata", "nan")) {
			double[] v = w.band(band).readDoubles();
			if (cellHeight > 0) {
				flipRows(v);
			}
			sources.add(new File(file).getName());
			return v;
		}
	}

	/** Vectors (points, lines, polygons) on the cells: the value inside, 0 outside. */
	protected double[] vector(String file, double value) {
		return rasterize(file, "-burn", num(value));
	}

	/** Vectors on the cells with the value of an attribute (a number field), 0 outside. */
	protected double[] vector(String file, String attribute) {
		return rasterize(file, "-a", attribute);
	}

	private double[] rasterize(String file, String kind, String what) {
		checkGrid();
		ensureGdal();
		String tmp = "/vsimem/bio7_sim_" + System.nanoTime() + ".gpkg";
		try (GdalDataset src = Gdal.open(resolve(file)); GdalDataset vec = Gdal.vectorTranslate(src, tmp, "-f", "GPKG", "-t_srs", crs);
				GdalDataset r = Gdal.rasterize(vec, "", "-of", "MEM", "-te", num(Math.min(originX, originX + cellWidth * width)), num(Math.min(originY, originY + cellHeight * height)),
						num(Math.max(originX, originX + cellWidth * width)), num(Math.max(originY, originY + cellHeight * height)), "-ts", String.valueOf(width), String.valueOf(height), "-ot",
						"Float64", "-init", "0", kind, what)) {
			double[] v = r.band(1).readDoubles();
			if (cellHeight > 0) {
				flipRows(v);
			}
			sources.add(new File(file).getName());
			return v;
		}
	}

	/**
	 * The sources of the data (shown on the map of the HTML export, e.g.,
	 * "Elevation: SRTM"): the attribution which the licenses of the data require
	 * (the export embeds the data in the page). Call it in load(); without it the
	 * names of the files are shown.
	 */
	protected void attribution(String text) {
		attribution = text;
	}

	/** Adds a layer (e.g., of raster or vector) for init() and step(). */
	protected void addLayer(String name, double[] values) {
		if (values.length != width * height) {
			throw new IllegalArgumentException("The layer " + name + " has " + values.length + " values, the grid " + width * height);
		}
		data.put(name, values);
	}

	private void checkGrid() {
		if (crs == null || crs.isEmpty()) {
			throw new IllegalStateException("Define the grid first: grid(file, columns)");
		}
	}

	private void flipRows(double[] v) {
		for (int y = 0; y < height / 2; y++) {
			for (int x = 0; x < width; x++) {
				double t = v[y * width + x];
				v[y * width + x] = v[(height - 1 - y) * width + x];
				v[(height - 1 - y) * width + x] = t;
			}
		}
	}

	private static String num(double v) {
		return Double.toString(v);
	}

	private static void ensureGdal() {
		if (!Gdal.isLoaded()) {
			try {
				Gdal.load();
			} catch (RuntimeException e) {
				throw new IllegalStateException("GDAL is needed for a GeoGridModel: " + e.getMessage(), e);
			}
		}
	}

	/* The maps under the grid in ImageJ (by name), the shown map, the cells as ovals */
	private final Map<String, GridDisplay.Background> backgrounds = new LinkedHashMap<>();
	private volatile String shownBackground;
	private volatile boolean ovalCells;

	/**
	 * A map under the grid in ImageJ (call it in load()): an RGB raster (e.g., a
	 * satellite image or a drawn map, bands 1 to 3) on the extent of the grid, at
	 * a resolution of 8 pixels per cell. Show it with showBackground(name); the
	 * cells are drawn with the alpha of their colors (#rrggbbaa) over the map. The
	 * WorldWind globe and the HTML page show the grid over their own maps.
	 *
	 * @param name the name of the map (e.g., "Satellite")
	 * @param file the raster file (bands red, green, blue)
	 */
	protected void background(String name, String file) {
		checkGrid();
		ensureGdal();
		try (GdalDataset d = Gdal.open(resolve(file))) {
			backgrounds.put(name, warpBackground(d, null));
			sources.add(new File(file).getName());
		}
	}

	/**
	 * A web map under the grid in ImageJ (call it in load(); the tiles are loaded
	 * from the internet once and cached): "topo" (OpenTopoMap), "osm"
	 * (OpenStreetMap), "satellite" (Sentinel-2 cloudless of EOX), the name of a web map of the GDAL preferences ("custom": the first) or a tile address
	 * with {z}, {x} and {y} (256 pixels, Web Mercator, e.g.,
	 * "https://tile.example.org/{z}/{x}/{y}.png"). The attribution of the map is
	 * shown in the image. Use web maps by the terms of their providers.
	 *
	 * @param name   the name of the map (showBackground(name))
	 * @param source "topo", "osm", "satellite", the name of a web map of the preferences or a tile address
	 */
	protected void backgroundWeb(String name, String source) {
		backgroundWeb(name, source, null);
	}

	/** A web map with the attribution of a tile address (see backgroundWeb(name, source)). */
	protected void backgroundWeb(String name, String source, String attribution) {
		checkGrid();
		ensureGdal();
		double[] e = extent();
		backgrounds.put(name, MapBackgrounds.web(source, attribution, crs, e[0], e[1], e[2], e[3], Math.min(4096, width * 8), Math.min(4096, height * 8), cellHeight > 0));
	}

	/**
	 * Values on the cells as a map under the grid in ImageJ (call it in load()),
	 * e.g., a hillshade of the elevation: backgroundValues("Relief",
	 * hillshade(elevation), 0, 1, "#000000", "#ffffff").
	 *
	 * @param values the values (index y * width + x; NaN: white)
	 * @param colors the color map (at least two colors; else viridis)
	 */
	protected void backgroundValues(String name, double[] values, double min, double max, String... colors) {
		checkGrid();
		backgrounds.put(name, MapBackgrounds.values(values, width, height, min, max, colors));
	}

	/* The extent of the grid: min x, min y, max x, max y in its coordinate system */
	private double[] extent() {
		return new double[] { Math.min(originX, originX + cellWidth * width), Math.min(originY, originY + cellHeight * height), Math.max(originX, originX + cellWidth * width),
				Math.max(originY, originY + cellHeight * height) };
	}

	private GridDisplay.Background warpBackground(GdalDataset d, String attribution) {
		double[] e = extent();
		return MapBackgrounds.warp(d, crs, e[0], e[1], e[2], e[3], Math.max(1, Math.min(4096, width * 8)), Math.max(1, Math.min(4096, height * 8)), cellHeight > 0, attribution);
	}

	/**
	 * Shows a map (see background) under the grid in ImageJ; null: no map (the
	 * cells over white, as squares or ovals with their alpha) - the names of the
	 * maps: backgroundNames().
	 */
	public void showBackground(String name) {
		shownBackground = name;
	}

	/** The names of the maps (see background). */
	public String[] backgroundNames() {
		return backgrounds.keySet().toArray(new String[0]);
	}

	/**
	 * The shape of the cells in ImageJ: "square" (default) or "oval" (each cell an
	 * oval with the map or white between them; at least 7 pixels per cell).
	 */
	public void cellShape(String shape) {
		ovalCells = "oval".equalsIgnoreCase(shape);
	}

	/* Rows reversed (a raster with the origin at the bottom) */
	private static void flipRows(double[] v, int w, int h) {
		double[] row = new double[w];
		for (int y = 0; y < h / 2; y++) {
			System.arraycopy(v, y * w, row, 0, w);
			System.arraycopy(v, (h - 1 - y) * w, v, y * w, w);
			System.arraycopy(row, 0, v, (h - 1 - y) * w, w);
		}
	}

	/**
	 * Shows the grid also on the WorldWind globe of Bio7 (call it in load(); the
	 * WorldWind perspective is opened and the globe flies to the area). The
	 * colors with an alpha (#rrggbbaa) show the globe below the grid.
	 */
	protected void showOnGlobe() {
		onGlobe = true;
	}

	/* The grid on the globe (false: only the shapes, e.g., 3D plants), the outline of the area */
	private volatile boolean globeGrid = true;
	private volatile String outlineColor;
	private volatile double outlineMeters;

	/**
	 * Shows the grid on the globe (default) or not (false: only the shapes of the
	 * model on the terrain, e.g., a 3D plant in each cell with drawCone or
	 * drawSphere instead of the colored cells). The ImageJ view still shows the
	 * grid.
	 */
	public void globeGrid(boolean show) {
		globeGrid = show;
	}

	/**
	 * Marks the area of the simulation on the globe: a line along its border on
	 * the terrain, with a height in meters a translucent fence.
	 *
	 * @param color  the color (e.g., "#ffd54f"), null: no outline
	 * @param meters the height of the fence (0: a line on the ground)
	 */
	public void globeOutline(String color, double meters) {
		outlineColor = color;
		outlineMeters = meters;
	}

	/* On the globe the 3D shapes drawPillar and drawSphere are drawn (above the terrain) */
	@Override
	boolean threeD() {
		return onGlobe;
	}

	@Override
	String[] displayViews() {
		return onGlobe ? new String[] { GlobeDisplay.VIEW, "com.eco.bio7.imagej" } : new String[] { "com.eco.bio7.imagej" };
	}

	/* On the globe the options of WorldWind, else the Geo panel (the coordinates under the mouse, the map grid and scale bar, the Geo tools for the georeferenced image of the model) */
	@Override
	String[] optionsView() {
		return onGlobe ? new String[] { GlobeDisplay.OPTIONS_VIEW, "Options WorldWind" } : new String[] { GEO_VIEW, "Geo" };
	}

	/* The Geo panel of Bio7 */
	static final String GEO_VIEW = "com.eco.bio7.geo.GeoView";

	/* ===================== The model ===================== */

	@Override
	protected void prepareDisplay() {
		super.prepareDisplay();
		if (!loaded) {
			data.clear();
			sources.clear();
			backgrounds.clear();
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
		cells = new int[width * height];
		next = new int[width * height];
		if (onGlobe) {
			if (!arrangeViews && !headless) {
				GlobeDisplay.open();
			}
			flown = false;
		}
		/* A copy of the layers for each setup (the model can change them) */
		working.clear();
		for (Map.Entry<String, double[]> e : data.entrySet()) {
			working.put(e.getKey(), e.getValue().clone());
		}
		shownValues = null;
	}

	/** The layer (a copy of the loaded data for this setup, index y * width + x), null if unknown. */
	public double[] layer(String name) {
		return working.get(name);
	}

	/** Shows the values (e.g., a layer or a field of the model) with a color map instead of the states. */
	public void showValues(double[] values, double min, double max, String... colors) {
		shownValues = values;
		shownMin = min;
		shownMax = max;
		shownColors = colors.length >= 2 ? colors : ValueGridModel.VIRIDIS;
	}

	/** Shows the states with the palette (the default). */
	public void showStates() {
		shownValues = null;
	}

	/* The longitude of a cell coordinate (0 the west border, fractions between the cells) */
	double cellLon(double x) {
		return lon(0) + (x - 0.5) * (width > 1 ? lon(1) - lon(0) : (east - west) / Math.max(1, width));
	}

	/* The latitude of a cell coordinate (0 the north border) */
	double cellLat(double y) {
		return lat(0) + (y - 0.5) * (height > 1 ? lat(1) - lat(0) : (south - north) / Math.max(1, height));
	}

	/** The column of the cell at the longitude and latitude (WGS84), -1 outside. */
	public int colAt(double lon, double lat) {
		double x;
		if (mode.equals("mercator")) {
			x = lon * MERCATOR / 180;
		} else if (mode.equals("geographic")) {
			x = lon;
		} else {
			return inside((int) Math.floor((lon - west) / (east - west) * width), width);
		}
		return inside((int) Math.floor((x - originX) / cellWidth), width);
	}

	/** The row of the cell at the longitude and latitude (WGS84), -1 outside. */
	public int rowAt(double lon, double lat) {
		double y;
		if (mode.equals("mercator")) {
			y = StrictMath.log(StrictMath.tan((90 + lat) * Math.PI / 360)) / (Math.PI / 180) * MERCATOR / 180;
		} else if (mode.equals("geographic")) {
			y = lat;
		} else {
			return inside((int) Math.floor((north - lat) / (north - south) * height), height);
		}
		return inside((int) Math.floor((y - originY) / cellHeight), height);
	}

	private static int inside(int v, int n) {
		return v >= 0 && v < n ? v : -1;
	}

	/** The longitude of the center of the column (WGS84). */
	public double lon(int x) {
		if (mode.equals("mercator")) {
			return (originX + (x + 0.5) * cellWidth) / MERCATOR * 180;
		}
		if (mode.equals("geographic")) {
			return originX + (x + 0.5) * cellWidth;
		}
		return west + (x + 0.5) / width * (east - west);
	}

	/** The latitude of the center of the row (WGS84). */
	public double lat(int y) {
		if (mode.equals("mercator")) {
			double my = (originY + (y + 0.5) * cellHeight) / MERCATOR * 180;
			return 180 / Math.PI * (2 * StrictMath.atan(StrictMath.exp(my * Math.PI / 180)) - Math.PI / 2);
		}
		if (mode.equals("geographic")) {
			return originY + (y + 0.5) * cellHeight;
		}
		return north - (y + 0.5) / height * (north - south);
	}

	/**
	 * The gradient (rise / run, e.g., 0.1 = 10 %) of a layer (e.g., the
	 * elevation in meters) at the cell (central differences, the borders are
	 * repeated).
	 */
	public double gradient(double[] layer, int x, int y) {
		double dzdx = (value(layer, x + 1, y) - value(layer, x - 1, y)) / (2 * cellSizeMeters);
		double dzdy = (value(layer, x, y + 1) - value(layer, x, y - 1)) / (2 * cellSizeMeters);
		return Math.sqrt(dzdx * dzdx + dzdy * dzdy);
	}

	/** The slope of a layer at the cell in degrees. */
	public double slopeDegrees(double[] layer, int x, int y) {
		return StrictMath.atan(gradient(layer, x, y)) * 180 / Math.PI;
	}

	/** The value of a layer at the cell (the nearest cell at the borders). */
	public double value(double[] layer, int x, int y) {
		x = Math.max(0, Math.min(width - 1, x));
		y = Math.max(0, Math.min(height - 1, y));
		return layer[y * width + x];
	}

	@Override
	protected void display() {
		showAgents();
		double[] v = shownValues;
		if (onGlobe) {
			displayOnGlobe(v);
		}
		/* A map under the grid or ovals: the colors with their alpha */
		GridDisplay.Background map = shownBackground == null ? null : backgrounds.get(shownBackground);
		if (map != null || ovalCells) {
			if (v == null) {
				String[] pal = paletteColors();
				int[] colors = new int[pal.length];
				for (int k = 0; k < colors.length; k++) {
					colors[k] = GlobeDisplay.argb(pal[k]);
				}
				int[] c = cells;
				int last = colors.length - 1;
				grid.showOver(width, height, i -> last < 0 ? 0 : colors[Math.max(0, Math.min(last, c[i]))], map, ovalCells, this::display, this);
			} else {
				double lo = shownMin, span = shownMax - shownMin == 0 ? 1 : shownMax - shownMin;
				String[] colors = shownColors;
				grid.showOver(width, height, i -> GlobeDisplay.rampArgb(colors, v[i], lo, span), map, ovalCells, this::display, this);
			}
			return;
		}
		if (v == null) {
			super.display();
			return;
		}
		int[][] ramp = GridDisplay.ramp(shownColors);
		double lo = shownMin, span = shownMax - shownMin == 0 ? 1 : shownMax - shownMin;
		grid.show(width, height, i -> GridDisplay.rampColor(ramp, v[i], lo, span), this::display, this);
	}

	/* The grid on the globe (ARGB with the alpha of the colors) */
	private void displayOnGlobe(double[] v) {
		if (!flown) {
			flown = true;
			globe.flyTo(south, west, north, east);
		}
		int n = width * height;
		int[] argb = globeGrid ? new int[n] : null;
		if (argb == null) {
			/* Only the shapes */
		} else if (v != null) {
			double span = shownMax - shownMin == 0 ? 1 : shownMax - shownMin;
			for (int i = 0; i < n; i++) {
				argb[i] = GlobeDisplay.rampArgb(shownColors, v[i], shownMin, span);
			}
		} else {
			String[] pal = paletteColors();
			int[] colors = new int[pal.length];
			for (int k = 0; k < colors.length; k++) {
				colors[k] = GlobeDisplay.argb(pal[k]);
			}
			int[] c = cells;
			for (int i = 0; i < n; i++) {
				argb[i] = colors.length == 0 ? 0 : colors[Math.max(0, Math.min(colors.length - 1, c[i]))];
			}
		}
		/* The shapes in cells: the longitude and latitude of the cell coordinates, the radius in cells */
		/* Not the ImageJ overlay (e.g., a legend in the image) */
		java.util.List<Shape> shapes = new java.util.ArrayList<>();
		for (Shape s : getDrawing()) {
			if (!s.overlay) {
				shapes.add(s);
			}
		}
		GlobeDisplay.Drawing drawing = new GlobeDisplay.Drawing(shapes, getImageFiles(), (x, y) -> new double[] { cellLon(x), cellLat(y) }, cellSizeMeters);
		globe.showGrid(width, height, argb, south, west, north, east, () -> displayOnGlobe(shownValues), drawing, outlineColor, outlineMeters);
	}

	/* The field functions: meters, no connected borders */
	@Override
	double fieldSpacing() {
		return cellSizeMeters;
	}

	@Override
	boolean fieldWrap() {
		return false;
	}

	/* ===================== GeoTIFF ===================== */

	/**
	 * The geotransform of the grid (GDAL: the upper left corner, the cell size; a
	 * cell is a pixel).
	 */
	public double[] geoTransform() {
		return new double[] { originX, cellWidth, 0, originY, 0, cellHeight };
	}

	/**
	 * Writes values on the cells (e.g., a layer or values of step(), index y *
	 * width + x) as a GeoTIFF in the coordinate system of the grid (Float32, NaN:
	 * no data), e.g., saveGeoTiff("results/fire_" + t + ".tif", burned). A
	 * relative path is in the project of the model (the folders are created).
	 * Only in Bio7 (the HTML page ignores it).
	 */
	public void saveGeoTiff(String file, double[] values) {
		writeGeoTiff(file, values, false);
	}

	/** Writes the states of the cells as a GeoTIFF (Int32), see {@link #saveGeoTiff(String, double[])}. */
	public void saveGeoTiff(String file) {
		int[] c = cells;
		double[] v = new double[c.length];
		for (int i = 0; i < c.length; i++) {
			v[i] = c[i];
		}
		writeGeoTiff(file, v, true);
	}

	/* The values as Float32 (NaN: no data) or the states as Int32 */
	void writeGeoTiff(String file, double[] values, boolean states) {
		if (width <= 0 || height <= 0) {
			throw new IllegalStateException("saveGeoTiff: the model has no grid (grid(...) in load())");
		}
		if (values == null || values.length != width * height) {
			throw new IllegalArgumentException("saveGeoTiff: " + width * height + " values are expected (width * height), not " + (values == null ? "null" : values.length));
		}
		ensureGdal();
		File out = new File(resolveOutput(file));
		File dir = out.getAbsoluteFile().getParentFile();
		if (dir != null && !dir.isDirectory() && !dir.mkdirs()) {
			throw new IllegalStateException("saveGeoTiff: the folder " + dir + " can't be created");
		}
		try (GdalDataset d = Gdal.create(out.getPath(), "GTiff", width, height, 1, states ? com.eco.bio7.gdal.GdalDataType.INT32 : com.eco.bio7.gdal.GdalDataType.FLOAT32,
				"COMPRESS=DEFLATE")) {
			d.setGeoTransform(geoTransform());
			if (crs != null && !crs.isBlank()) {
				d.setProjection(crs);
			}
			com.eco.bio7.gdal.GdalBand b = d.band(1);
			if (states) {
				int[] v = new int[values.length];
				for (int i = 0; i < v.length; i++) {
					v[i] = (int) values[i];
				}
				b.write(v);
			} else {
				b.setNoData(Double.NaN);
				b.write(values);
			}
		}
		refreshFolder(out);
	}

	/* ===================== The data of the HTML export ===================== */

	/** The loaded data for the HTML export: the grid, the bounds and the layers. */
	public Map<String, Object> exportData() {
		Map<String, Object> m = new LinkedHashMap<>();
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
		m.put("mode", mode);
		m.put("layers", data);
		m.put("sources", attribution != null ? attribution : String.join(", ", sources.stream().distinct().toList()));
		return m;
	}
}

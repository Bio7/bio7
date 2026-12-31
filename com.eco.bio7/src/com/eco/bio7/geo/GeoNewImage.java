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
package com.eco.bio7.geo;

import java.util.Locale;

import org.eclipse.jface.window.Window;
import org.eclipse.swt.widgets.Shell;

import com.eco.bio7.gdal.CoordinateTransform;
import com.eco.bio7.gdal.SpatialReference;
import com.eco.bio7.gdal.ui.GdalActivation;

import ij.IJ;
import ij.ImagePlus;
import ij.WindowManager;
import ij.gui.NewImage;
import ij.process.ImageProcessor;

/**
 * A new empty georeferenced image: a coordinate system (EPSG code, WKT, PROJ),
 * an extent (in longitude/latitude or the coordinates of the system) and a
 * pixel size. Draw ROIs on it (Export ROIs as Vector Layers), paint, rasterize
 * vectors, or show a background map.
 */
final class GeoNewImage {

	private static final String TITLE = "New Georeferenced Image";
	/** The property with the attribution of the background map (e.g., for a map layout). */
	static final String ATTRIBUTION = "Map attribution";
	private static final String[] TYPES = { "8-bit", "16-bit", "32-bit (float)", "64-bit (double)", "RGB" };
	private static final int[] BIT_DEPTHS = { 8, 16, 32, 64, 24 };
	private static final String[] MAPS = { "None (empty image)", "OpenTopoMap (topographic)", "OpenStreetMap", "Satellite (Sentinel-2 cloudless 2016, EOX)" };
	/* The names of the web maps of MapBackgrounds */
	private static final String[] MAP_SOURCES = { null, "topo", "osm", "satellite" };
	/* The web map is rendered with at most this size (few tiles, as the tile usage policies ask) and scaled to the image */
	private static final int MAX_MAP_SIZE = 2048;
	private static final String[] DETAILS = { "Like the screen (the pixels of the preview or the WorldWind view)",
			"Fine: like the pixel size (empty pixel size: the finest level of the map)", "Overview: at most 2048 pixels (few tiles)" };
	/* Above: ask before the download; the largest number of tiles (the tile servers are free, a fair use is asked) */
	private static final int ASK_TILES = 250, MAX_TILES = 2000;
	/* The bytes per pixel of a fine map: the image (4) and the warped bands (3) */
	private static final int MAP_BYTES = 7;

	private GeoNewImage() {
	}

	/* The areas of the image */
	private static final String[] AREAS = { "The map preview (what you see in it)", "What the WorldWind view shows", "Longitude/latitude below (WGS 84, degrees)",
			"Coordinates of the system below" };
	private static final int AREA_PREVIEW = 0, AREA_WORLDWIND = 1, AREA_LONLAT = 2, AREA_SYSTEM = 3;
	private static final int DETAIL_SCREEN = 0, DETAIL_OVERVIEW = 2;

	/** Asks for the coordinate system, the extent and the pixel size and shows the image (UI thread). */
	static void create(Shell shell) {
		create(shell, null, null);
	}

	/**
	 * As {@link #create(Shell)}; start: the area (west, south, east, north in
	 * longitude/latitude) the map preview shows first (null: the remembered one);
	 * created: gets the new image (in the UI thread, may be null).
	 */
	static void create(Shell shell, double[] start, java.util.function.Consumer<ImagePlus> created) {
		if (!GdalActivation.ensureLoaded(shell)) {
			return;
		}
		/* The coordinate system and extent of the current georeferenced image as suggestion */
		ImagePlus current = WindowManager.getCurrentImage();
		double[] gt = current == null ? null : GdalExport.geoTransform(current);
		Object currentWkt = current == null ? null : current.getProperty(GdalImageJ.PROJECTION);
		/* With an open WorldWind view: what it shows (the area, the topmost layer with an open licence, its pixels) */
		double[] wwArea = start != null ? null : GeoWorldWind.visibleArea();
		boolean ww = wwArea != null;
		GeoOptionsDialog d = new GeoOptionsDialog(shell, TITLE,
				"A georeferenced image of an area, with a background map or empty: move and zoom the map preview (drag, mouse wheel) to the area you want, "
						+ "or take what the WorldWind view shows. Draw ROIs on the image and export them as vector layers, paint or rasterize vectors on its grid.",
				"Create");
		int title = d.text("Title:", "Georeferenced area", null);
		/* The web maps of the GDAL preferences after the built-in ones, then the enabled layers of WorldWind with an open licence */
		java.util.List<String[]> custom = com.eco.bio7.simulation.MapBackgrounds.customWebs();
		java.util.List<GeoWorldWind.MapLayer> wwLayers = GeoWorldWind.legalLayers();
		int nm = MAPS.length + custom.size() + wwLayers.size();
		String[] maps = java.util.Arrays.copyOf(MAPS, nm), sources = java.util.Arrays.copyOf(MAP_SOURCES, nm), attributions = new String[nm];
		int[] zooms = new int[nm];
		java.util.Arrays.fill(zooms, -1);
		for (int i = 0; i < custom.size(); i++) {
			maps[MAPS.length + i] = custom.get(i)[0] + " (preferences)";
			sources[MAPS.length + i] = custom.get(i)[0];
		}
		for (int i = 0; i < wwLayers.size(); i++) {
			int k = MAPS.length + custom.size() + i;
			maps[k] = wwLayers.get(i).label();
			sources[k] = wwLayers.get(i).source();
			attributions[k] = wwLayers.get(i).attribution();
			zooms[k] = wwLayers.get(i).zoom();
		}
		int area = d.choice("Area:", AREAS, ww ? AREA_WORLDWIND : AREA_PREVIEW,
				"The map preview: the area you see in the preview (drag to move it, mouse wheel to zoom); WorldWind: the area of the WorldWind view "
						+ "(open it first); or an extent typed below");
		/* The topmost map of WorldWind (what the view shows) or the satellite map */
		int map = d.choice("Background map:", maps, ww && !wwLayers.isEmpty() ? MAPS.length + custom.size() : 3,
				"A free web map as RGB image (needs an internet connection; the tiles are cached; the attribution is shown on the image): "
						+ "OpenTopoMap (CC-BY-SA), OpenStreetMap (ODbL), Sentinel-2 cloudless 2016 by EOX (CC BY 4.0). "
						+ "More web maps can be defined in the GDAL preferences (Additional web maps). "
						+ "The enabled layers of the WorldWind view with an open licence are offered too when the view is open (not Bing imagery)");
		/* A search for the maps (many web maps of the preferences, e.g., of the catalog) */
		d.searchable(map);
		int detail = d.choice("Map detail:", DETAILS, DETAIL_SCREEN,
				"Like the screen: as many pixels as the preview (or the WorldWind view) shows; fine: the tiles of the zoom level matching the pixel size "
						+ "(empty pixel size: the finest zoom level of the map: OpenTopoMap 17, OpenStreetMap 19, Satellite 14); overview: at most 2048 pixels");
		if (start != null) {
			/* The given area in the preview */
			d.fix(area);
		}
		if (ww) {
			/* What the WorldWind view shows by default (the remembered choices otherwise) */
			d.fix(area);
			d.fix(detail);
			if (!wwLayers.isEmpty()) {
				d.fix(map);
			}
		}
		int like = gt != null && currentWkt != null
				? d.check("Coordinate system and extent of " + current.getTitle(), false, "Uses the coordinate system and the extent of the current image (the pixel size below may differ)")
				: -1;
		if (like >= 0) {
			d.fix(like);
		}
		int crs = d.text("Coordinate system:", "EPSG:3857",
				"An EPSG code (e.g. 4326, EPSG:25832, EPSG:3035), WKT, a PROJ string (+proj=utm +zone=32 +datum=WGS84) or a name (WGS84); "
						+ "EPSG:3857 (Web Mercator) is the system of the web maps");
		int west = d.text("West (min. X):", "10.0", null);
		int south = d.text("South (min. Y):", "51.0", null);
		int east = d.text("East (max. X):", "11.0", null);
		int north = d.text("North (max. Y):", "52.0", null);
		int pixel = d.text("Pixel size (units of the system):", "",
				"Metres for projected systems, degrees for geographic ones; empty: from the map detail (without a map: like the screen)");
		/* Not remembered: an old pixel size would override the map detail */
		d.fix(pixel);
		int type = d.choice("Type (without a map):", TYPES, 0, null);
		int fill = d.text("Value of the pixels:", "0", "32 and 64-bit: NaN for no data (transparent for background maps)");
		int save = d.check("Save the background map as GeoTIFF", false,
				"Writes the background map (without the overlay) as compressed GeoTIFF; the attribution and the source are stored as TIFF tags "
						+ "(TIFFTAG_COPYRIGHT, TIFFTAG_IMAGEDESCRIPTION), so the file can be used offline and in R or Python");
		/* The preview beside the fields */
		MapPreview[] pv = new MapPreview[1];
		/* The pixels of the preview on the screen when the dialog was closed */
		int[] screen = new int[2];
		int[] lastMode = { -1 };
		String hidden = ww ? GeoWorldWind.hiddenTopLayer() : null;
		d.side(parent -> {
			parent.setLayout(new org.eclipse.swt.layout.GridLayout(1, false));
			pv[0] = new MapPreview(parent, 560, 400);
			pv[0].buttons(parent);
			pv[0].onMove(() -> {
				int[] px = pv[0].screenPixels();
				screen[0] = px[0];
				screen[1] = px[1];
				if (index(d.live(area), AREAS) == AREA_PREVIEW && !(like >= 0 && Boolean.parseBoolean(d.live(like)))) {
					/* The fields show the area of the preview */
					double[] a = pv[0].visibleLonLat();
					d.set(west, MapPreview.coordinate(a[0]));
					d.set(south, MapPreview.coordinate(a[1]));
					d.set(east, MapPreview.coordinate(a[2]));
					d.set(north, MapPreview.coordinate(a[3]));
				}
			});
		});
		d.onChange(dd -> {
			MapPreview p = pv[0];
			if (p == null || p.control().isDisposed()) {
				return;
			}
			boolean likeOn = like >= 0 && Boolean.parseBoolean(dd.live(like));
			int mode = index(dd.live(area), AREAS);
			int mi = Math.max(0, index(dd.live(map), maps));
			/* Without a map the preview shows OpenStreetMap for the orientation */
			boolean none = sources[mi] == null;
			p.setMap(none ? "osm" : sources[mi], none ? null : attributions[mi], none ? -1 : zooms[mi], none ? "OpenStreetMap" : maps[mi]);
			dd.enable(area, !likeOn);
			dd.enable(crs, !likeOn);
			boolean typed = !likeOn && (mode == AREA_LONLAT || mode == AREA_SYSTEM);
			for (int f : new int[] { west, south, east, north }) {
				dd.enable(f, typed);
			}
			dd.enable(type, none);
			dd.enable(fill, none);
			dd.enable(save, !none);
			dd.enable(detail, !none);
			double[] box = null;
			boolean first = lastMode[0] == -1;
			if (likeOn) {
				box = lonLatBox(currentWkt.toString(), gt[0], gt[3] + gt[5] * current.getHeight(), gt[0] + gt[1] * current.getWidth(), gt[3]);
				if (box != null && (first || lastMode[0] != 100)) {
					p.showLonLat(box[0], box[1], box[2], box[3]);
				}
				mode = 100;
			} else if (mode == AREA_WORLDWIND) {
				double[] a = GeoWorldWind.visibleArea();
				box = a;
				if (a != null && lastMode[0] != mode) {
					p.showLonLat(a[0], a[1], a[2], a[3]);
					/* The fields show the area of WorldWind (longitude/latitude) */
					dd.set(west, MapPreview.coordinate(a[0]));
					dd.set(south, MapPreview.coordinate(a[1]));
					dd.set(east, MapPreview.coordinate(a[2]));
					dd.set(north, MapPreview.coordinate(a[3]));
				}
			} else if (mode == AREA_SYSTEM) {
				double[] f = fields(dd, west, south, east, north);
				if (lastMode[0] == AREA_PREVIEW || lastMode[0] == AREA_LONLAT || lastMode[0] == AREA_WORLDWIND) {
					/* The longitude/latitude of the fields in the coordinates of the system */
					double[] e = f == null ? null : systemBox(dd.live(crs), f);
					if (e != null) {
						dd.set(west, MapPreview.coordinate(e[0]));
						dd.set(south, MapPreview.coordinate(e[1]));
						dd.set(east, MapPreview.coordinate(e[2]));
						dd.set(north, MapPreview.coordinate(e[3]));
					}
					box = f;
				} else {
					box = f == null ? null : lonLatBox(definition(dd.live(crs)), f[0], f[1], f[2], f[3]);
					if (box != null && first) {
						p.showLonLat(box[0], box[1], box[2], box[3]);
					}
				}
			} else {
				double[] f = fields(dd, west, south, east, north);
				if (mode == AREA_LONLAT) {
					box = f;
				}
				if (first && start != null && mode == AREA_PREVIEW) {
					p.showLonLat(start[0], start[1], start[2], start[3]);
				} else if (f != null && (first || lastMode[0] == AREA_SYSTEM || lastMode[0] == 100 || mode == AREA_LONLAT && lastMode[0] == AREA_WORLDWIND)) {
					if (lastMode[0] != AREA_SYSTEM) {
						p.showLonLat(f[0], f[1], f[2], f[3]);
					}
				}
				if (mode == AREA_PREVIEW && lastMode[0] != AREA_PREVIEW && !first) {
					/* The fields show the area of the preview */
					double[] a = p.visibleLonLat();
					dd.set(west, MapPreview.coordinate(a[0]));
					dd.set(south, MapPreview.coordinate(a[1]));
					dd.set(east, MapPreview.coordinate(a[2]));
					dd.set(north, MapPreview.coordinate(a[3]));
				}
			}
			p.setBox(box);
			lastMode[0] = mode;
			int[] px = p.screenPixels();
			screen[0] = px[0];
			screen[1] = px[1];
			String note = "";
			if (!likeOn && index(dd.live(area), AREAS) == AREA_WORLDWIND) {
				int[] v = GeoWorldWind.viewPixels();
				note = GeoWorldWind.visibleArea() == null ? "The WorldWind view is not open (or shows the sky): open it and move to the area."
						: (v == null ? "" : "The image gets the pixels of the WorldWind view (" + v[0] + " x " + v[1] + ").");
				if (hidden != null) {
					note += " The WorldWind layer \"" + hidden + "\" can't be copied (its terms of use): the map chosen here is used.";
				}
			} else if (!likeOn && index(dd.live(area), AREAS) == AREA_PREVIEW && index(dd.live(detail), DETAILS) == DETAIL_SCREEN) {
				note = "The image gets the pixels of the preview (" + px[0] + " x " + px[1] + "); zoom in for more detail.";
			}
			if (!likeOn && !none && mode != AREA_SYSTEM && geographic(dd.live(crs))) {
				note += (note.isEmpty() ? "" : " ")
						+ "In longitude/latitude the map is stretched compared to the preview (Web Mercator): EPSG:3857 keeps what you see.";
			}
			dd.setStatus(note);
		});
		if (d.open() != Window.OK) {
			return;
		}
		try {
			String wkt;
			double x0, y0, x1, y1;
			boolean degrees;
			int mode = d.index(area);
			int[] screenPixels = screen[0] > 1 && screen[1] > 1 ? screen.clone() : new int[] { 1000, 700 };
			if (like >= 0 && d.bool(like)) {
				wkt = currentWkt.toString();
				try (SpatialReference cs = SpatialReference.fromWkt(wkt)) {
					degrees = cs.isGeographic();
				}
				x0 = gt[0];
				y1 = gt[3];
				x1 = gt[0] + gt[1] * current.getWidth();
				y0 = gt[3] + gt[5] * current.getHeight();
			} else {
				String def = definition(d.get(crs));
				try (SpatialReference srs = SpatialReference.fromUserInput(def)) {
					wkt = srs.toWkt();
					degrees = srs.isGeographic();
					x0 = number(d.get(west), "West");
					y0 = number(d.get(south), "South");
					x1 = number(d.get(east), "East");
					y1 = number(d.get(north), "North");
					if (mode == AREA_WORLDWIND) {
						/* The area when the dialog is closed (the view may have moved) */
						double[] a = GeoWorldWind.visibleArea();
						if (a == null) {
							throw new IllegalArgumentException("The WorldWind view is not open: open it (e.g., the WorldWind perspective), move to the area and try again.");
						}
						int[] v = GeoWorldWind.viewPixels();
						if (v != null) {
							screenPixels = v;
						}
						double[] e = fromLonLat(srs, a[0], a[1], a[2], a[3]);
						x0 = e[0];
						y0 = e[1];
						x1 = e[2];
						y1 = e[3];
					} else if (mode != AREA_SYSTEM) {
						double[] e = fromLonLat(srs, x0, y0, x1, y1);
						x0 = e[0];
						y0 = e[1];
						x1 = e[2];
						y1 = e[3];
					}
				}
			}
			double minX = Math.min(x0, x1), maxX = Math.max(x0, x1), minY = Math.min(y0, y1), maxY = Math.max(y0, y1);
			if (!(maxX > minX) || !(maxY > minY)) {
				throw new IllegalArgumentException("The extent is empty: the east must differ from the west and the north from the south.");
			}
			String ps = d.get(pixel).trim();
			int mapIndex = Math.min(sources.length - 1, d.index(map));
			String source = sources[mapIndex], mapAttribution = attributions[mapIndex];
			int mapZoom = zooms[mapIndex];
			int det = d.index(detail);
			/* Like the screen: the pixels of the preview or the WorldWind view (also without a map) */
			boolean screenDetail = det == DETAIL_SCREEN || source == null;
			boolean fine = source != null && det != DETAIL_OVERVIEW;
			long free = IJ.maxMemory() - IJ.currentMemory();
			String limited = "";
			double size;
			long w, h;
			while (true) {
				if (ps.isEmpty() && screenDetail) {
					size = Math.max((maxX - minX) / screenPixels[0], (maxY - minY) / screenPixels[1]);
				} else if (ps.isEmpty() && fine) {
					/* The finest level of the map whose pixels fit into an image and the memory and whose tiles are not too many */
					double most = Math.min(GdalImageJ.MAX_PIXELS, free / 2.0 / MAP_BYTES);
					double mx0 = minX, my0 = minY, mx1 = maxX, my1 = maxY;
					double[] found = { 0 };
					String[] note = { "" };
					org.eclipse.swt.custom.BusyIndicator.showWhile(shell.getDisplay(), () -> {
						try (com.eco.bio7.simulation.WebMap m = com.eco.bio7.simulation.WebMap.open(source, mapAttribution, mapZoom, wkt, mx0, my0, mx1, my1)) {
							for (int level = 0; level < m.levels(); level++) {
								double s = m.pixelSize(level, wkt, mx0, my0, mx1, my1);
								long zw = Math.max(1, Math.round((mx1 - mx0) / s)), zh = Math.max(1, Math.round((my1 - my0) / s));
								found[0] = s;
								if (zw * zh <= most && m.plan(wkt, mx0, my0, mx1, my1, (int) zw, (int) zh)[1] <= MAX_TILES) {
									if (level > 0) {
										note[0] = " (limited by the image size, the memory and at most " + MAX_TILES + " tiles)";
									}
									break;
								}
							}
						}
					});
					size = found[0];
					limited = note[0];
				} else {
					size = ps.isEmpty() ? Math.max(maxX - minX, maxY - minY) / 1000 : number(ps, "Pixel size");
				}
				if (!(size > 0)) {
					throw new IllegalArgumentException("The pixel size must be larger than 0.");
				}
				w = Math.max(1, Math.round((maxX - minX) / size));
				h = Math.max(1, Math.round((maxY - minY) / size));
				if ((w < 2 || h < 2) && !ps.isEmpty()) {
					/* The pixel size is larger than the area (e.g. remembered from a larger area or in metres for degrees): as if empty */
					ps = "";
					continue;
				}
				break;
			}
			if (w < 2 || h < 2) {
				throw new IllegalArgumentException(String.format(Locale.ROOT, "The extent of %.6g x %.6g %s gives only %d x %d pixels: choose a larger extent.", maxX - minX, maxY - minY,
						degrees ? "degrees" : "units", w, h));
			}
			/* Noted in the message of the new image */
			/* A background map: an RGB image */
			int depth = source != null ? 24 : BIT_DEPTHS[d.index(type)];
			long bytes = w * h * (fine ? MAP_BYTES : depth == 24 ? 4 : depth / 8);
			if (w * h > GdalImageJ.MAX_PIXELS || bytes > free / 2) {
				throw new IllegalArgumentException(String.format(Locale.ROOT, "%d x %d pixels (%d MB) are too many for the memory (free: %d MB): choose a larger pixel size.", w, h,
						bytes >> 20, free >> 20));
			}
			String name = d.get(title).isBlank() ? "Georeferenced area" : d.get(title).trim();
			/* The extent from the upper left corner, north up */
			double[] g = { minX, size, 0, maxY, 0, -size };
			if (source != null) {
				java.nio.file.Path file = null;
				if (d.bool(save)) {
					org.eclipse.swt.widgets.FileDialog fd = new org.eclipse.swt.widgets.FileDialog(shell, org.eclipse.swt.SWT.SAVE);
					fd.setText("Save the Background Map as GeoTIFF");
					fd.setFilterExtensions(new String[] { "*.tif;*.tiff" });
					fd.setFileName(name.replaceAll("[^\\w.-]+", "_"));
					fd.setOverwrite(true);
					String f = fd.open();
					if (f == null) {
						return;
					}
					file = java.nio.file.Path.of(f.matches("(?i).*\\.tiff?$") ? f : f + ".tif");
				}
				background(shell, name, source, mapAttribution, mapZoom, wkt, g, (int) w, (int) h, fine, limited, file, created);
				return;
			}
			String value = d.get(fill).trim();
			double v = value.isEmpty() ? 0 : value.equalsIgnoreCase("nan") ? Double.NaN : number(value, "Value");
			ImagePlus imp = NewImage.createImage(name, (int) w, (int) h, 1, depth, NewImage.FILL_BLACK);
			ImageProcessor ip = imp.getProcessor();
			if (depth == 24) {
				int gray = (int) Math.max(0, Math.min(255, Double.isNaN(v) ? 0 : v));
				ip.setValue((gray << 16) | (gray << 8) | gray);
				ip.fill();
			} else if (v != 0 || Double.isNaN(v)) {
				ip.setValue(depth >= 32 ? v : Math.max(0, Math.min(depth == 8 ? 255 : 65535, v)));
				ip.fill();
			}
			ip.resetMinAndMax();
			GdalImageJ.georeference(imp, g, wkt, depth >= 32 && Double.isNaN(v) ? Double.valueOf(Double.NaN) : null);
			imp.show();
			GeoView.showFor(imp);
			if (created != null) {
				created.accept(imp);
			}
		} catch (RuntimeException e) {
			GeoAnalysis.info(shell, TITLE, e.getMessage());
		}
	}

	/**
	 * An image of what the WorldWind view shows: its area, its topmost layer with
	 * an open licence (else the satellite map) and its pixels, in Web Mercator.
	 */
	static void fromWorldWind(Shell shell) {
		String title = "Image of the WorldWind View";
		if (!GdalActivation.ensureLoaded(shell)) {
			return;
		}
		double[] a = GeoWorldWind.visibleArea();
		int[] v = GeoWorldWind.viewPixels();
		if (a == null || v == null) {
			GeoAnalysis.info(shell, title, "The WorldWind view is not open or shows the sky: open it (e.g., the WorldWind perspective), move to the area and try again.");
			return;
		}
		java.util.List<GeoWorldWind.MapLayer> layers = GeoWorldWind.legalLayers();
		GeoWorldWind.MapLayer top = layers.isEmpty() ? null : layers.get(0);
		String source = top == null ? "satellite" : top.source(), attribution = top == null ? null : top.attribution();
		int zoom = top == null ? -1 : top.zoom();
		String hidden = GeoWorldWind.hiddenTopLayer();
		try (SpatialReference srs = SpatialReference.fromEpsg(3857)) {
			String wkt = srs.toWkt();
			double[] e = fromLonLat(srs, a[0], a[1], a[2], a[3]);
			double size = Math.max((e[2] - e[0]) / v[0], (e[3] - e[1]) / v[1]);
			int w = (int) Math.max(2, Math.round((e[2] - e[0]) / size)), h = (int) Math.max(2, Math.round((e[3] - e[1]) / size));
			double[] g = { e[0], size, 0, e[3], 0, -size };
			if (hidden != null) {
				System.out.println("Geo: the WorldWind layer \"" + hidden + "\" can't be copied (its terms of use): " + (top == null ? "the satellite map" : top.label()) + " is used.");
			}
			background(shell, "WorldWind view", source, attribution, zoom, wkt, g, w, h, true, "", null, null);
		} catch (RuntimeException ex) {
			GeoAnalysis.info(shell, title, ex.getMessage());
		}
	}

	/* If a coordinate system is geographic (longitude/latitude); false if unknown */
	private static boolean geographic(String crs) {
		try (SpatialReference srs = SpatialReference.fromUserInput(definition(crs))) {
			return srs.isGeographic();
		} catch (RuntimeException e) {
			return false;
		}
	}

	/* The index of an item (-1 if missing) */
	private static int index(String item, String[] items) {
		return java.util.Arrays.asList(items).indexOf(item);
	}

	/* An EPSG code as number becomes EPSG:code */
	private static String definition(String crs) {
		String def = crs == null ? "" : crs.trim();
		return def.matches("\\d+") ? "EPSG:" + def : def;
	}

	/* The four extent fields as numbers (null if one isn't a number or the extent is empty) */
	private static double[] fields(GeoOptionsDialog d, int west, int south, int east, int north) {
		try {
			double[] f = { Double.parseDouble(d.live(west).trim().replace(',', '.')), Double.parseDouble(d.live(south).trim().replace(',', '.')),
					Double.parseDouble(d.live(east).trim().replace(',', '.')), Double.parseDouble(d.live(north).trim().replace(',', '.')) };
			double[] r = { Math.min(f[0], f[2]), Math.min(f[1], f[3]), Math.max(f[0], f[2]), Math.max(f[1], f[3]) };
			return r[2] > r[0] && r[3] > r[1] ? r : null;
		} catch (NumberFormatException e) {
			return null;
		}
	}

	/* An extent of a coordinate system in longitude/latitude (null if it can't be transformed) */
	private static double[] lonLatBox(String crs, double x0, double y0, double x1, double y1) {
		try (SpatialReference srs = crs.startsWith("PROJCS") || crs.startsWith("GEOGCS") || crs.startsWith("PROJCRS") || crs.startsWith("GEOGCRS")
				? SpatialReference.fromWkt(crs)
				: SpatialReference.fromUserInput(crs); SpatialReference wgs = SpatialReference.fromEpsg(4326); CoordinateTransform t = srs.transformTo(wgs)) {
			int n = 11;
			double[] x = new double[4 * n], y = new double[4 * n];
			for (int i = 0; i < n; i++) {
				double f = i / (double) (n - 1);
				double px = x0 + (x1 - x0) * f, py = y0 + (y1 - y0) * f;
				x[i] = px;
				y[i] = y0;
				x[n + i] = px;
				y[n + i] = y1;
				x[2 * n + i] = x0;
				y[2 * n + i] = py;
				x[3 * n + i] = x1;
				y[3 * n + i] = py;
			}
			t.transform(x, y);
			double[] e = { Double.POSITIVE_INFINITY, Double.POSITIVE_INFINITY, Double.NEGATIVE_INFINITY, Double.NEGATIVE_INFINITY };
			for (int i = 0; i < x.length; i++) {
				if (Double.isFinite(x[i]) && Double.isFinite(y[i])) {
					e[0] = Math.min(e[0], x[i]);
					e[1] = Math.min(e[1], y[i]);
					e[2] = Math.max(e[2], x[i]);
					e[3] = Math.max(e[3], y[i]);
				}
			}
			return e[2] > e[0] && e[3] > e[1] ? e : null;
		} catch (RuntimeException e) {
			return null;
		}
	}

	/* A longitude/latitude extent in the coordinates of a system (null if it can't be transformed) */
	private static double[] systemBox(String crs, double[] lonLat) {
		try (SpatialReference srs = SpatialReference.fromUserInput(definition(crs))) {
			return fromLonLat(srs, lonLat[0], lonLat[1], lonLat[2], lonLat[3]);
		} catch (RuntimeException e) {
			return null;
		}
	}

	/* Reads the web map in a job and shows it as georeferenced RGB image with its attribution */
	private static void background(Shell shell, String name, String source, String mapAttribution, int mapZoom, String wkt, double[] g, int w, int h, boolean fine, String limited,
			java.nio.file.Path file, java.util.function.Consumer<ImagePlus> created) {
		double scale = fine ? 1 : Math.min(1, MAX_MAP_SIZE / (double) Math.max(w, h));
		int bw = Math.max(1, (int) Math.round(w * scale)), bh = Math.max(1, (int) Math.round(h * scale));
		double minX = g[0], maxY = g[3], maxX = g[0] + g[1] * w, minY = g[3] + g[5] * h;
		/* The level of the map, its tiles (requests) and the sizes of its pixels on the ground */
		int[] plan = new int[2];
		double[] ground = new double[2];
		String[] attr = new String[1];
		RuntimeException[] failed = new RuntimeException[1];
		org.eclipse.swt.custom.BusyIndicator.showWhile(shell.getDisplay(), () -> {
			try (com.eco.bio7.simulation.WebMap m = com.eco.bio7.simulation.WebMap.open(source, mapAttribution, mapZoom, wkt, minX, minY, maxX, maxY)) {
				int[] p = m.plan(wkt, minX, minY, maxX, maxY, bw, bh);
				plan[0] = p[0];
				plan[1] = p[1];
				ground[0] = m.groundSize(p[0], wkt, minX, minY, maxX, maxY);
				ground[1] = m.groundSize(0, wkt, minX, minY, maxX, maxY);
				attr[0] = m.attribution();
			} catch (RuntimeException e) {
				failed[0] = e;
			}
		});
		if (failed[0] != null) {
			throw failed[0];
		}
		String attribution = attr[0] == null || attr[0].isBlank() ? "Map: " + source : attr[0];
		if (plan[1] > MAX_TILES) {
			throw new IllegalArgumentException(String.format(Locale.ROOT,
					"%d tiles (requests) of the map are too many (at most %d): choose a smaller extent, a larger pixel size or the map detail \"Overview\".", plan[1], MAX_TILES));
		}
		String what = String.format(Locale.ROOT, "%d x %d pixels, %d tiles (requests) of the map at %s per pixel (finest of the map: %s)%s", w, h, plan[1], meters(ground[0]),
				meters(ground[1]), limited);
		if (plan[1] > ASK_TILES && !org.eclipse.jface.dialogs.MessageDialog.openQuestion(shell, TITLE,
				"The background map needs " + what + ".\n\nThe download can take a few minutes (the tiles are cached). Continue?")) {
			return;
		}
		int level = plan[0];
		GdalHandler.run("Background map of " + name, shell, () -> {
			int[] rgb;
			try (com.eco.bio7.simulation.WebMap m = com.eco.bio7.simulation.WebMap.open(source, mapAttribution, mapZoom, wkt, minX, minY, maxX, maxY)) {
				rgb = m.rgb(wkt, minX, minY, maxX, maxY, bw, bh, level);
			}
			ImageProcessor ip = new ij.process.ColorProcessor(bw, bh, rgb);
			if (bw != w || bh != h) {
				ip.setInterpolationMethod(ImageProcessor.BILINEAR);
				ip = ip.resize(w, h);
			}
			ImagePlus imp = new ImagePlus(name, ip);
			GdalImageJ.georeference(imp, g, wkt, null);
			imp.setProperty("Info", "Background map: " + attribution + "\n");
			imp.setProperty(ATTRIBUTION, attribution);
			/* The attribution which the map licences ask for, on the image (an overlay) */
			int fontSize = Math.max(10, Math.min(24, w / 60));
			ij.gui.TextRoi text = new ij.gui.TextRoi(0, 0, attribution, new java.awt.Font("SansSerif", java.awt.Font.PLAIN, fontSize));
			/* At the lower right (the scale bar of the Geo panel is at the lower left) */
			java.awt.Rectangle r = text.getBounds();
			text.setLocation(Math.max(0, w - r.width - 4), Math.max(0, h - r.height - 2));
			text.setStrokeColor(new java.awt.Color(40, 40, 40));
			text.setFillColor(new java.awt.Color(255, 255, 255, 190));
			text.setAntiAlias(true);
			text.setName("Map attribution");
			imp.setOverlay(new ij.gui.Overlay(text));
			org.eclipse.swt.widgets.Display.getDefault().syncExec(imp::show);
			GeoView.showFor(imp);
			if (created != null) {
				org.eclipse.swt.widgets.Display.getDefault().syncExec(() -> created.accept(imp));
			}
			if (file != null) {
				java.util.Map<String, String> tags = new java.util.LinkedHashMap<>();
				tags.put("TIFFTAG_COPYRIGHT", attribution);
				tags.put("TIFFTAG_IMAGEDESCRIPTION", "Background map: " + attribution + " (source: " + source + ", " + meters(ground[0]) + " per pixel of the map)");
				tags.put("MAP_ATTRIBUTION", attribution);
				tags.put("MAP_SOURCE", source);
				GdalImageJ.exportGeoTiff(imp, file, tags);
				System.out.println("Geo: " + name + ": saved as " + file);
			}
		});
	}

	/* A length in meters or centimeters */
	private static String meters(double m) {
		return m < 1 ? String.format(Locale.ROOT, "%.1f cm", m * 100) : String.format(Locale.ROOT, "%.2f m", m);
	}

	private static double number(String s, String what) {
		try {
			return Double.parseDouble(s.trim().replace(',', '.'));
		} catch (NumberFormatException e) {
			throw new IllegalArgumentException(what + ": not a number (" + s + ")");
		}
	}

	/* The extent of a longitude/latitude box in the system: the box's edges (21 points each) transformed */
	private static double[] fromLonLat(SpatialReference srs, double lon0, double lat0, double lon1, double lat1) {
		if (Math.abs(lat0) > 90 || Math.abs(lat1) > 90 || Math.abs(lon0) > 360 || Math.abs(lon1) > 360) {
			throw new IllegalArgumentException("Longitude/latitude: the latitudes must be within -90 to 90 and the longitudes within -180 to 180 (or choose \"Coordinates of the system\").");
		}
		try (SpatialReference wgs = SpatialReference.fromEpsg(4326); CoordinateTransform t = wgs.transformTo(srs)) {
			int n = 21;
			double[] x = new double[4 * n], y = new double[4 * n];
			for (int i = 0; i < n; i++) {
				double f = i / (double) (n - 1);
				double lon = lon0 + (lon1 - lon0) * f, lat = lat0 + (lat1 - lat0) * f;
				x[i] = lon;
				y[i] = lat0;
				x[n + i] = lon;
				y[n + i] = lat1;
				x[2 * n + i] = lon0;
				y[2 * n + i] = lat;
				x[3 * n + i] = lon1;
				y[3 * n + i] = lat;
			}
			t.transform(x, y);
			double minX = Double.POSITIVE_INFINITY, minY = Double.POSITIVE_INFINITY, maxX = Double.NEGATIVE_INFINITY, maxY = Double.NEGATIVE_INFINITY;
			for (int i = 0; i < x.length; i++) {
				if (Double.isFinite(x[i]) && Double.isFinite(y[i])) {
					minX = Math.min(minX, x[i]);
					maxX = Math.max(maxX, x[i]);
					minY = Math.min(minY, y[i]);
					maxY = Math.max(maxY, y[i]);
				}
			}
			if (!(maxX > minX)) {
				throw new IllegalArgumentException("The extent can't be transformed into the coordinate system (outside of its area of use?).");
			}
			return new double[] { minX, minY, maxX, maxY };
		}
	}
}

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
package com.eco.bio7.worldwind;

import java.net.URL;
import java.net.URLDecoder;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

import com.eco.bio7.gdal.ui.GdalPreferences;

import gov.nasa.worldwind.WorldWindow;
import gov.nasa.worldwind.avlist.AVKey;
import gov.nasa.worldwind.avlist.AVList;
import gov.nasa.worldwind.avlist.AVListImpl;
import gov.nasa.worldwind.geom.Angle;
import gov.nasa.worldwind.geom.LatLon;
import gov.nasa.worldwind.geom.Sector;
import gov.nasa.worldwind.layers.Layer;
import gov.nasa.worldwind.layers.LayerList;
import gov.nasa.worldwind.layers.mercator.BasicMercatorTiledImageLayer;
import gov.nasa.worldwind.layers.mercator.MercatorSector;
import gov.nasa.worldwind.render.DrawContext;
import gov.nasa.worldwind.util.LevelSet;
import gov.nasa.worldwind.util.Tile;
import gov.nasa.worldwind.util.TileUrlBuilder;
import gov.nasa.worldwind.wms.WMSTiledImageLayer;

/**
 * The web maps of the GDAL preferences (Additional web maps) as layers of
 * WorldWind: XYZ tiles in Web Mercator and WMS (requested in longitude/latitude).
 * The layers are disabled at first and are replaced when the preferences
 * change. A WMTS is not supported by the layers of WorldWind (it is used for
 * the georeferenced images).
 */
public final class WebMapLayers {

	/** The key of a layer with the name of its web map of the preferences. */
	public static final String WEB_MAP = "com.eco.bio7.webmap";
	/** The key of a layer with its attribution. */
	public static final String ATTRIBUTION = "com.eco.bio7.webmap.attribution";
	/** The key of a layer with the address of its web map in the preferences (for GDAL). */
	public static final String ADDRESS = "com.eco.bio7.webmap.address";
	/** The key of a layer with its finest zoom level. */
	public static final String ZOOM = "com.eco.bio7.webmap.zoom";

	private static boolean listening;

	private WebMapLayers() {
	}

	/**
	 * Adds the web maps of the preferences to the layers (before the place names),
	 * replacing the ones added before; keeps the state (enabled, opacity) of maps
	 * with the same name and address. Listens to the preferences (UI thread).
	 */
	public static synchronized void install(WorldWindow wwd) {
		if (wwd == null || wwd.getModel() == null) {
			return;
		}
		LayerList layers = wwd.getModel().getLayers();
		Map<String, Layer> old = new LinkedHashMap<>();
		for (Layer l : new ArrayList<>(layers)) {
			if (l.getValue(WEB_MAP) != null) {
				old.put(l.getValue(WEB_MAP) + "\n" + l.getValue(AVKey.SERVICE), l);
				layers.remove(l);
			}
		}
		for (String[] m : GdalPreferences.webMaps()) {
			Layer layer;
			try {
				layer = create(m[0], m[1], m[2], Integer.parseInt(m[3]));
			} catch (RuntimeException e) {
				System.err.println("WorldWind: the web map \"" + m[0] + "\" can't be shown: " + e.getMessage());
				continue;
			}
			if (layer == null) {
				continue;
			}
			Layer before = old.get(m[0] + "\n" + layer.getValue(AVKey.SERVICE));
			layer.setEnabled(before != null && before.isEnabled());
			if (before != null) {
				layer.setOpacity(before.getOpacity());
			}
			WorldWindOptionsView.insertBeforePlacenames(wwd, layer);
		}
		if (!listening) {
			listening = true;
			GdalPreferences.store().addPropertyChangeListener(e -> {
				if (GdalPreferences.WEBMAPS.equals(e.getProperty())) {
					org.eclipse.swt.widgets.Display.getDefault().asyncExec(() -> {
						WorldWindow w = WorldWindView.getWwd();
						if (w != null) {
							install(w);
							WorldWindOptionsView.refreshLayerList();
							w.redraw();
						}
					});
				}
			});
		}
	}

	/** The web map layers of the preferences in the model: name, attribution, zoom (also when disabled). */
	public static List<Layer> layers(WorldWindow wwd) {
		List<Layer> list = new ArrayList<>();
		if (wwd != null && wwd.getModel() != null) {
			for (Layer l : wwd.getModel().getLayers()) {
				if (l.getValue(WEB_MAP) != null) {
					list.add(l);
				}
			}
		}
		return list;
	}

	/* A layer of a web map: XYZ tiles or a WMS; null for a WMTS */
	private static Layer create(String name, String address, String attribution, int zoom) {
		String u = address.strip();
		String upper = u.toUpperCase(Locale.ROOT);
		if (upper.startsWith("WMTS:") || upper.contains("WMTSCAPABILITIES") || upper.contains("SERVICE=WMTS")) {
			return null;
		}
		Layer layer = upper.startsWith("WMS:") || upper.contains("SERVICE=WMS") ? wms(name, u.replaceFirst("(?i)^WMS:", ""), zoom) : xyz(name, u, zoom);
		layer.setName(name);
		layer.setValue(WEB_MAP, name);
		layer.setValue(ATTRIBUTION, attribution == null || attribution.isBlank() ? null : attribution);
		layer.setValue(ZOOM, zoom);
		layer.setValue(ADDRESS, u);
		return layer;
	}

	/* The folder of the cache of a map (its name and a hash of its address) */
	private static String cacheName(String name, String address) {
		return "Earth/Bio7-WebMaps/" + name.replaceAll("[^A-Za-z0-9_-]+", "_") + "-" + Integer.toHexString(address.hashCode());
	}

	/* XYZ tiles of 256 pixels in Web Mercator ({z}, {x}, {y}; {-y}: the rows from the bottom) */
	private static Layer xyz(String name, String template, int zoom) {
		final int first = 3, size = 256;
		int finest = Math.max(first, Math.min(24, zoom));
		AVList params = new AVListImpl();
		params.setValue(AVKey.TILE_WIDTH, size);
		params.setValue(AVKey.TILE_HEIGHT, size);
		params.setValue(AVKey.DATA_CACHE_NAME, cacheName(name, template));
		params.setValue(AVKey.SERVICE, template);
		params.setValue(AVKey.DATASET_NAME, name);
		String lower = template.toLowerCase(Locale.ROOT);
		params.setValue(AVKey.FORMAT_SUFFIX, lower.contains(".jpg") || lower.contains(".jpeg") ? ".jpg" : ".png");
		params.setValue(AVKey.NUM_LEVELS, finest - first + 1);
		params.setValue(AVKey.NUM_EMPTY_LEVELS, 0);
		params.setValue(AVKey.LEVEL_ZERO_TILE_DELTA, new LatLon(Angle.fromDegrees(22.5d), Angle.fromDegrees(45d)));
		params.setValue(AVKey.SECTOR, new MercatorSector(-1.0, 1.0, Angle.NEG180, Angle.POS180));
		params.setValue(AVKey.TILE_URL_BUILDER, (TileUrlBuilder) (Tile tile, String format) -> {
			int z = tile.getLevelNumber() + first;
			int x = tile.getColumn(), tms = tile.getRow(), y = (1 << z) - 1 - tms;
			String url = tile.getLevel().getService().replace("{z}", String.valueOf(z)).replace("{x}", String.valueOf(x)).replace("{-y}", String.valueOf(tms))
					.replace("{y}", String.valueOf(y));
			return new URL(url);
		});
		BasicMercatorTiledImageLayer layer = new BasicMercatorTiledImageLayer(new LevelSet(params)) {
			/* Tiles in the size of the pixels of the display (as OSMTileLayer) */
			@Override
			public void render(DrawContext dc) {
				double pixelSize = dc.getView().computePixelSizeAtDistance(1);
				if (pixelSize > 0) {
					setSplitScale(-Math.log10(Math.PI / 20 * size * pixelSize));
				}
				super.render(dc);
			}
		};
		layer.setUseTransparentTextures(true);
		layer.setValue(AVKey.SERVICE, template);
		return layer;
	}

	/* A WMS (the layers, styles, version and format of its address), requested in longitude/latitude */
	private static Layer wms(String name, String address, int zoom) {
		Map<String, String> query = new LinkedHashMap<>();
		int q = address.indexOf('?');
		String base = q < 0 ? address : address.substring(0, q);
		StringBuilder keep = new StringBuilder();
		if (q >= 0) {
			for (String part : address.substring(q + 1).split("&")) {
				if (part.isEmpty()) {
					continue;
				}
				int e = part.indexOf('=');
				String k = (e < 0 ? part : part.substring(0, e)).toUpperCase(Locale.ROOT);
				String v = e < 0 ? "" : URLDecoder.decode(part.substring(e + 1), StandardCharsets.UTF_8);
				switch (k) {
				case "SERVICE", "REQUEST", "VERSION", "LAYERS", "STYLES", "FORMAT", "CRS", "SRS", "BBOX", "WIDTH", "HEIGHT", "TRANSPARENT" -> query.put(k, v);
				/* Other parameters of the server (e.g., a key or a map file) stay in the address */
				default -> keep.append(keep.isEmpty() ? "" : "&").append(part);
				}
			}
		}
		String layers = query.get("LAYERS");
		if (layers == null || layers.isBlank()) {
			throw new IllegalArgumentException("the WMS address has no LAYERS=");
		}
		String version = query.getOrDefault("VERSION", "1.3.0");
		String service = base + "?" + keep;
		final int size = 512;
		/* Level 0: 36 degrees per tile (about 7.8 km per pixel); finest: the pixel size of the zoom level of Web Mercator */
		double finestMeters = 156543.03 / Math.pow(2, Math.max(0, Math.min(24, zoom)));
		int levels = Math.max(1, Math.min(22, (int) Math.ceil(Math.log(36.0 / size * 111320 / finestMeters) / Math.log(2)) + 1));
		AVList params = new AVListImpl();
		params.setValue(AVKey.TILE_WIDTH, size);
		params.setValue(AVKey.TILE_HEIGHT, size);
		params.setValue(AVKey.DATA_CACHE_NAME, cacheName(name, address));
		params.setValue(AVKey.SERVICE, service);
		params.setValue(AVKey.GET_MAP_URL, service);
		params.setValue(AVKey.DATASET_NAME, layers);
		params.setValue(AVKey.LAYER_NAMES, layers);
		params.setValue(AVKey.STYLE_NAMES, query.getOrDefault("STYLES", ""));
		params.setValue(AVKey.WMS_VERSION, version);
		/* Longitude/latitude: EPSG:4326 (offered by most servers, unlike CRS:84; WMS 1.3.0: latitude first in the box) */
		params.setValue(AVKey.COORDINATE_SYSTEM, "EPSG:4326");
		String format = query.getOrDefault("FORMAT", "image/png");
		params.setValue(AVKey.IMAGE_FORMAT, format);
		params.setValue(AVKey.AVAILABLE_IMAGE_FORMATS, new String[] { format });
		params.setValue(AVKey.FORMAT_SUFFIX, format.contains("jpeg") || format.contains("jpg") ? ".jpg" : ".png");
		params.setValue(AVKey.NUM_LEVELS, levels);
		params.setValue(AVKey.NUM_EMPTY_LEVELS, 0);
		params.setValue(AVKey.LEVEL_ZERO_TILE_DELTA, LatLon.fromDegrees(36, 36));
		params.setValue(AVKey.SECTOR, Sector.FULL_SPHERE);
		params.setValue(AVKey.TILE_URL_BUILDER, new WMSTiledImageLayer.URLBuilder(params));
		WMSTiledImageLayer layer = new WMSTiledImageLayer(params);
		layer.setUseTransparentTextures(true);
		layer.setValue(AVKey.SERVICE, service);
		return layer;
	}
}

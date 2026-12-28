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

import java.util.ArrayList;
import java.util.List;

import com.eco.bio7.worldwind.LayerSources;
import com.eco.bio7.worldwind.WorldWindView;

import gov.nasa.worldwind.avlist.AVKey;
import gov.nasa.worldwind.avlist.AVList;
import gov.nasa.worldwind.geom.Sector;
import gov.nasa.worldwind.layers.Layer;
import gov.nasa.worldwind.render.DrawContext;

/**
 * The WorldWind view for a new georeferenced image: its visible area and its
 * enabled layers whose imagery may be copied into an image (open licences:
 * Sentinel-2 cloudless of EOX, OpenStreetMap, NASA Blue Marble, USGS NAIP).
 * Bing imagery is not offered (the terms of use of Bing Maps don't allow
 * copying it into an image).
 */
final class GeoWorldWind {

	/**
	 * A layer of WorldWind as a web map.
	 *
	 * @param label       the name in the list of the maps
	 * @param source      the web map (a known name or a WMS address)
	 * @param attribution the attribution (from the sources of the layers)
	 * @param zoom        the finest zoom level (a WMS: its finest pixel size)
	 */
	record MapLayer(String label, String source, String attribution, int zoom) {
	}

	private GeoWorldWind() {
	}

	/** The visible area of the WorldWind view: {west, south, east, north} in degrees, null if there is none. */
	static double[] visibleArea() {
		try {
			var wwd = WorldWindView.getWwd();
			if (wwd == null || wwd.getSceneController() == null) {
				return null;
			}
			/* The area of the screen as shown last (the view may be hidden in another perspective: its canvas has another size) */
			double[] shown = WorldWindView.getShownArea();
			if (shown != null) {
				return shown;
			}
			/* Else the visible terrain (a larger area) */
			DrawContext dc = wwd.getSceneController().getDrawContext();
			Sector s = dc == null ? null : dc.getVisibleSector();
			if (s == null || s.getDeltaLonDegrees() <= 0 || s.getDeltaLatDegrees() <= 0) {
				return null;
			}
			return new double[] { s.getMinLongitude().degrees, s.getMinLatitude().degrees, s.getMaxLongitude().degrees, s.getMaxLatitude().degrees };
		} catch (Throwable e) {
			/* WorldWind not available */
			return null;
		}
	}

	/** The size of the WorldWind view in pixels of the screen ({width, height}), null if there is none. */
	static int[] viewPixels() {
		try {
			var wwd = WorldWindView.getWwd();
			java.awt.Rectangle vp = wwd == null || wwd.getView() == null ? null : wwd.getView().getViewport();
			return vp == null || vp.width < 2 || vp.height < 2 ? null : new int[] { vp.width, vp.height };
		} catch (Throwable e) {
			return null;
		}
	}

	/**
	 * The name of the topmost enabled image layer of the view if it can't be
	 * copied into an image (e.g., Bing imagery), else null.
	 */
	static String hiddenTopLayer() {
		try {
			var wwd = WorldWindView.getWwd();
			if (wwd == null || wwd.getModel() == null) {
				return null;
			}
			List<Layer> layers = new ArrayList<>(wwd.getModel().getLayers());
			for (int i = layers.size() - 1; i >= 0; i--) {
				Layer layer = layers.get(i);
				if (!layer.isEnabled() || layer.getOpacity() <= 0 || !(layer instanceof gov.nasa.worldwind.layers.TiledImageLayer)) {
					continue;
				}
				return map(layer) == null ? layer.getName() : null;
			}
		} catch (Throwable e) {
			/* WorldWind not available */
		}
		return null;
	}

	/** The enabled layers of the WorldWind view with an open licence (the topmost first). */
	static List<MapLayer> legalLayers() {
		List<MapLayer> list = new ArrayList<>();
		try {
			var wwd = WorldWindView.getWwd();
			if (wwd == null || wwd.getModel() == null) {
				return list;
			}
			for (Layer layer : wwd.getModel().getLayers()) {
				if (!layer.isEnabled() || layer.getOpacity() <= 0) {
					continue;
				}
				MapLayer m = map(layer);
				if (m != null) {
					list.add(0, m);
				}
			}
		} catch (Throwable e) {
			/* WorldWind not available */
		}
		return list;
	}

	/* A layer with an open licence as web map, null for the others */
	private static MapLayer map(Layer layer) {
		String name = layer.getName();
		/* A web map of the GDAL preferences (its address, attribution and zoom level as entered) */
		if (layer.getValue(com.eco.bio7.worldwind.WebMapLayers.WEB_MAP) != null && layer.getValue(com.eco.bio7.worldwind.WebMapLayers.ADDRESS) instanceof String address) {
			Object a = layer.getValue(com.eco.bio7.worldwind.WebMapLayers.ATTRIBUTION);
			Object z = layer.getValue(com.eco.bio7.worldwind.WebMapLayers.ZOOM);
			return new MapLayer("WorldWind: " + name, address, a != null ? a.toString() : "Source: " + name, z instanceof Integer zi ? zi : 18);
		}
		String credit = LayerSources.credit(name);
		String label = "WorldWind: " + name;
		return switch (name) {
		case "Sentinel-2 cloudless 2016 (EOX)" -> new MapLayer(label, "satellite", null, 14);
		case "OpenStreetMap" -> new MapLayer(label, "osm", null, 19);
		/* NASA (public domain): Blue Marble about 500 m, NAIP about 0.6 m (only the USA) */
		case "Blue Marble (WMS) 2004" -> wms(layer, label, credit, 8);
		case "USGS NAIP Plus" -> wms(layer, label, credit, 18);
		default -> null;
		};
	}

	/* The WMS of a WorldWind layer (its address, layers, version and format) */
	private static MapLayer wms(Layer layer, String label, String credit, int zoom) {
		Object p = layer.getValue(AVKey.CONSTRUCTION_PARAMETERS);
		if (!(p instanceof AVList params)) {
			return null;
		}
		String url = params.getStringValue(AVKey.GET_MAP_URL), names = params.getStringValue(AVKey.LAYER_NAMES);
		if (url == null || names == null) {
			return null;
		}
		url = url.strip();
		String version = params.getStringValue(AVKey.WMS_VERSION);
		String format = params.getStringValue(AVKey.IMAGE_FORMAT);
		version = version == null ? "1.3.0" : version.equals("1.3") ? "1.3.0" : version;
		String address = url + (url.contains("?") ? (url.endsWith("?") || url.endsWith("&") ? "" : "&") : "?") + "SERVICE=WMS&VERSION=" + version + "&LAYERS=" + names
				+ (version.startsWith("1.3") ? "&CRS=EPSG:4326" : "&SRS=EPSG:4326") + "&FORMAT=" + (format == null ? "image/png" : format);
		return new MapLayer(label, address, credit != null ? credit : "Source: " + label, zoom);
	}
}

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
package com.eco.bio7.gdal.ui;

import java.nio.file.Path;

import org.eclipse.core.runtime.preferences.InstanceScope;
import org.eclipse.jface.preference.IPreferenceStore;
import org.eclipse.ui.preferences.ScopedPreferenceStore;

/**
 * The preferences of GDAL (in the instance scope of the plugin
 * com.eco.bio7.gdal): GDAL is only loaded if it is enabled (a library which
 * doesn't work can't affect the application while GDAL is not used).
 */
public final class GdalPreferences {

	public static final String PLUGIN_ID = "com.eco.bio7.gdal";
	public static final String PAGE_ID = "com.eco.bio7.gdal.preferences";

	/** GDAL can be used (loaded when it is needed). */
	public static final String ENABLED = "GDAL_ENABLED";
	/** GDAL is loaded at the start of the application (in the background). */
	public static final String LOAD_AT_STARTUP = "GDAL_LOAD_AT_STARTUP";
	/** The library (a file or a folder); empty: the automatic search. */
	public static final String LIBRARY = "GDAL_LIBRARY";
	/** The library which passed the test in a separate process (loaded without a new test). */
	public static final String TESTED = "GDAL_TESTED_LIBRARY";

	/*
	 * Additional web maps (tiles of 256 pixels in Web Mercator) for the
	 * georeferenced images and the simulation API: one map per line, its name, tile
	 * address, attribution and finest zoom level separated by tabs
	 */
	public static final String WEBMAPS = "GDAL_WEBMAPS";
	/* The address of the catalog of web maps (empty: the default of the GitHub repository Bio7/webmaps) */
	public static final String WEBMAP_CATALOG = "GDAL_WEBMAP_CATALOG";
	/* WorldWind: data of regional frames (ETRS89, NAD83, GDA2020, ...) moved exactly to WGS84 with the plate motion (to ITRF2020 at the current date) */
	public static final String PLATE_MOTION = "GDAL_PLATE_MOTION";
	/* PROJ may download missing datum grids (cdn.proj.org) */
	public static final String PROJ_NETWORK = "GDAL_PROJ_NETWORK";

	private static ScopedPreferenceStore store;

	private GdalPreferences() {
	}

	public static synchronized IPreferenceStore store() {
		if (store == null) {
			store = new ScopedPreferenceStore(InstanceScope.INSTANCE, PLUGIN_ID);
			store.setDefault(ENABLED, false);
			store.setDefault(LOAD_AT_STARTUP, false);
			store.setDefault(LIBRARY, "");
			store.setDefault(TESTED, "");
			store.setDefault(WEBMAPS, "");
			store.setDefault(WEBMAP_CATALOG, "");
			store.setDefault(PLATE_MOTION, true);
			store.setDefault(PROJ_NETWORK, false);
		}
		return store;
	}

	/** True if data of regional frames are moved exactly to WGS84 in WorldWind (the plate motion at the current date). */
	public static boolean plateMotion() {
		return store().getBoolean(PLATE_MOTION);
	}

	/** True if PROJ may download missing datum grids (cdn.proj.org). */
	public static boolean projNetwork() {
		return store().getBoolean(PROJ_NETWORK);
	}

	public static boolean isEnabled() {
		return store().getBoolean(ENABLED);
	}

	/** The library of the preferences (null: the automatic search). */
	public static Path library() {
		String s = store().getString(LIBRARY).strip();
		return s.isEmpty() ? null : Path.of(s);
	}

	/**
	 * The additional web maps of the preferences: {name, tile address, attribution,
	 * finest zoom level} each. The tile address has {z}, {x} and {y} ({-y}: the rows
	 * from the bottom, TMS).
	 */
	public static java.util.List<String[]> webMaps() {
		return parseWebMaps(store().getString(WEBMAPS));
	}

	/** The web maps of the text of the preferences (see webMaps()). */
	public static java.util.List<String[]> parseWebMaps(String text) {
		java.util.List<String[]> maps = new java.util.ArrayList<>();
		for (String line : text.split("\n")) {
			String[] f = line.split("\t", -1);
			if (f.length >= 2 && !f[0].isBlank() && !f[1].isBlank()) {
				String zoom = f.length > 3 ? f[3].strip() : "18";
				try {
					zoom = String.valueOf(Math.max(0, Math.min(24, Integer.parseInt(zoom))));
				} catch (NumberFormatException e) {
					zoom = "18";
				}
				maps.add(new String[] { f[0].strip(), f[1].strip(), f.length > 2 ? f[2].strip() : "", zoom });
			}
		}
		return maps;
	}

	/** The text of the preferences of web maps (tabs and line breaks in the fields are replaced by spaces). */
	public static String formatWebMaps(java.util.List<String[]> maps) {
		StringBuilder b = new StringBuilder();
		for (String[] m : maps) {
			if (!b.isEmpty()) {
				b.append('\n');
			}
			for (int i = 0; i < 4; i++) {
				if (i > 0) {
					b.append('\t');
				}
				b.append(m[i].replaceAll("[\\t\\r\\n]", " ").strip());
			}
		}
		return b.toString();
	}

	static void save() {
		try {
			((ScopedPreferenceStore) store()).save();
		} catch (java.io.IOException e) {
			/* Kept in memory */
		}
	}
}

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

package com.eco.bio7.util;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.regex.Pattern;

import org.eclipse.jface.preference.IPreferenceStore;
import org.eclipse.swt.graphics.RGB;

/**
 * The icon groups of the icon style "Typical colors": each Bio7 icon belongs
 * to a group by what it does (run, stop, save, R, Python, Geo, ...) and is
 * drawn with the color of its group. The colors of the groups (icon and detail
 * color for the light and the dark theme) are stored in the preferences.
 */
public final class IconGroups {

	/** A group: id, name, icon and detail color of the light and the dark theme. */
	public record Group(String id, String name, RGB light, RGB lightDetail, RGB dark, RGB darkDetail) {

		/** The preference key of the colors of this group. */
		public String key() {
			return "ICON_GROUP_" + id.toUpperCase(Locale.ROOT);
		}
	}

	private static final RGB WHITE = new RGB(255, 255, 255);
	private static final RGB DARK = new RGB(0x1e, 0x1e, 0x1e);

	/** The groups in the order of the preferences. */
	public static final List<Group> GROUPS = List.of(
			group("run", "Run, execute", "2e9a45", "6fd17f"),
			group("stop", "Stop, delete", "d0352b", "ff7b70"),
			group("pause", "Pause", "d99100", "ffc24d"),
			group("debug", "Debug", "a3561f", "e39a63"),
			group("save", "Save, export", "2f6fd0", "7fb0ff"),
			group("open", "Open, new", "c98a12", "f2c057"),
			group("r", "R", "2266c2", "78acf2"),
			new Group("py", "Python", rgb("3776ab"), rgb("ffd43b"), rgb("7fb3e0"), DARK),
			group("java", "Java, Groovy, JavaScript", "e06c00", "ffa552"),
			group("doc", "Documents (LaTeX, PDF, HTML)", "b33a6b", "f08ab3"),
			group("image", "ImageJ, images", "7d48b8", "c09af0"),
			group("table", "Table", "16804b", "5fd09a"),
			group("geo", "Geo, maps, raster", "0f8189", "5cc9cf"),
			group("vector", "Vector layers", "c2531f", "f59463"),
			group("terrain", "Terrain", "7d6235", "cfae74"),
			group("chart", "Charts, 3D, time", "4a55c8", "9aa3ff"),
			group("code", "Code outline", "3f7aa8", "8cbbe0"),
			group("tool", "Settings, help, console", "5f6670", "b8bfc8"));

	/*
	 * The rules (the first matching rule wins): a pattern with '/' is compared
	 * with the path below icons/ (without .svg), one without '/' with the file
	 * name only. '*' matches any text.
	 */
	private static final String[][] RULES = {
			/* Stop, delete, errors */
			{ "*stop*", "stop" }, { "*terminate*", "stop" }, { "*delete*", "stop" }, { "clear", "stop" }, { "*error*", "stop" },
			/* Debug */
			{ "*debug*", "debug" }, { "brkp*", "debug" }, { "step*", "debug" }, { "runtoline*", "debug" }, { "resume*", "debug" },
			{ "changevariablevalue*", "debug" }, { "variable_view", "debug" },
			/* Run, pause */
			{ "play_pause", "run" }, { "play", "run" }, { "start", "run" }, { "*execute*", "run" }, { "groovyinterpret", "java" },
			{ "javascriptinterpret", "java" }, { "imagejmacrointerpret", "image" }, { "pythoninterpret", "py" }, { "rinterpret", "r" },
			{ "pause", "pause" },
			/* Languages */
			{ "python*", "py" }, { "java*", "java" }, { "groovy*", "java" }, { "create_project_file_java", "java" },
			{ "r", "r" }, { "rfile", "r" }, { "rview", "r" }, { "raction", "r" }, { "rpersp", "r" }, { "reditor", "r" }, { "rmarkdown*", "r" },
			{ "knitr*", "r" }, { "sweave*", "r" }, { "shinyapp", "r" }, { "s3", "r" }, { "s4", "r" },
			/* Images (the Geo tools with images are Geo icons) */
			{ "geo/*image*", "geo" }, { "*image*", "image" }, { "*macro*", "image" }, { "ijeditorperspective", "image" },
			/* Documents */
			{ "texfile", "doc" }, { "pdf", "doc" }, { "htmlfile", "doc" }, { "documentpersp", "doc" }, { "libre_office", "doc" },
			{ "file", "doc" }, { "file_obj", "doc" }, { "file_green", "doc" },
			/* Table */
			{ "tableview", "table" }, { "*row*", "table" }, { "*column*", "table" }, { "addspreadaction", "table" },
			{ "attributestotable", "table" }, { "tabletoattributes", "table" },
			/* Charts, 3D, time */
			{ "linechartview", "chart" }, { "timeview", "chart" }, { "2dperspview", "chart" }, { "3d*", "chart" }, { "simulationpersp", "chart" },
			/* Geo */
			{ "geo/*vector*", "vector" }, { "geo/polygonize", "vector" }, { "geo/addfeature", "vector" }, { "geo/*rois*", "vector" },
			{ "geo/distance", "vector" }, { "geo/measure", "vector" }, { "geo/*gpx", "vector" },
			{ "geo/terrain", "terrain" }, { "geo/landscape", "terrain" }, { "geo/profile", "terrain" },
			{ "geo/save*", "save" }, { "geo/export*", "save" }, { "geo/preferences", "tool" }, { "geo/info", "tool" }, { "geo/*", "geo" },
			{ "geoview", "geo" }, { "gdalview", "geo" }, { "layersview", "geo" }, { "geopersp", "geo" },
			/* Save, open */
			{ "save*", "save" }, { "export*", "save" }, { "print_file", "tool" },
			{ "open*", "open" }, { "folder*", "open" }, { "new*", "open" }, { "create_project_file", "open" }, { "insert", "open" },
			{ "add*", "open" }, { "resourcepersp", "open" }, { "project_explorer", "open" },
			/* Code outline and flows */
			{ "class_obj", "code" }, { "innerclass*", "code" }, { "package_obj", "code" }, { "imp_obj", "code" }, { "meth*", "code" },
			{ "field_*", "code" }, { "types", "code" }, { "varfunccall", "code" }, { "template_obj", "code" }, { "outline", "code" },
			{ "loop", "code" }, { "ifelse", "code" }, { "connection", "code" }, { "flow", "code" },
			/* Everything else of the Bio7 icons: settings, help, console, editing */
			{ "*", "tool" } };

	private static final List<Pattern> COMPILED = new ArrayList<>();
	private static final List<Boolean> PATHS = new ArrayList<>();
	private static final List<String> TARGETS = new ArrayList<>();

	static {
		for (String[] rule : RULES) {
			String p = rule[0];
			String regex = Pattern.quote(p).replace("*", "\\E.*\\Q");
			COMPILED.add(Pattern.compile(regex));
			PATHS.add(p.contains("/"));
			TARGETS.add(rule[1]);
		}
	}

	private IconGroups() {
	}

	private static Group group(String id, String name, String light, String dark) {
		return new Group(id, name, rgb(light), WHITE, rgb(dark), DARK);
	}

	private static RGB rgb(String hex) {
		int v = Integer.parseInt(hex, 16);
		return new RGB((v >> 16) & 0xFF, (v >> 8) & 0xFF, v & 0xFF);
	}

	/** The group with the id or null. */
	public static Group byId(String id) {
		for (Group g : GROUPS) {
			if (g.id().equals(id)) {
				return g;
			}
		}
		return null;
	}

	/**
	 * The group of an icon (path in its bundle, e.g., icons/geo/raster.svg) or
	 * null if the icon is not grouped.
	 */
	public static Group of(String path) {
		String rel = path.toLowerCase(Locale.ROOT).replace('\\', '/');
		int icons = rel.indexOf("icons/");
		if (icons < 0) {
			return null;
		}
		rel = rel.substring(icons + "icons/".length());
		if (rel.endsWith(".svg")) {
			rel = rel.substring(0, rel.length() - 4);
		}
		String name = rel.substring(rel.lastIndexOf('/') + 1);
		for (int i = 0; i < COMPILED.size(); i++) {
			if (COMPILED.get(i).matcher(PATHS.get(i) ? rel : name).matches()) {
				return byId(TARGETS.get(i));
			}
		}
		return null;
	}

	/** The colors of a group in the preferences: icon and detail color of the light and the dark theme. */
	public static RGB[] colors(IPreferenceStore store, Group g) {
		RGB[] defaults = { g.light(), g.lightDetail(), g.dark(), g.darkDetail() };
		String value = store.getString(g.key());
		if (value == null || value.isBlank()) {
			return defaults;
		}
		String[] parts = value.split(",");
		RGB[] result = defaults.clone();
		for (int i = 0; i < Math.min(4, parts.length); i++) {
			try {
				result[i] = rgb(parts[i].trim());
			} catch (NumberFormatException e) {
				/* The default color */
			}
		}
		return result;
	}

	/** Stores the colors of a group (the default if the colors are the default colors). */
	public static void store(IPreferenceStore store, Group g, RGB[] colors) {
		StringBuilder b = new StringBuilder();
		for (RGB c : colors) {
			if (b.length() > 0) {
				b.append(',');
			}
			b.append(IconColors.hex(c));
		}
		RGB[] defaults = { g.light(), g.lightDetail(), g.dark(), g.darkDetail() };
		if (java.util.Arrays.equals(colors, defaults)) {
			store.setToDefault(g.key());
		} else {
			store.setValue(g.key(), b.toString());
		}
	}
}

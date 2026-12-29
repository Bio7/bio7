/*******************************************************************************
 * Copyright (c) 2007-2026 M. Austenfeld
 * All rights reserved. This program and the accompanying materials
 * are made available under the terms of the Eclipse Public License 2.0
 * which accompanies this distribution, and is available at
 * https://www.eclipse.org/legal/epl-2.0/
 *
 * SPDX-License-Identifier: EPL-2.0
 *******************************************************************************/
package com.eco.bio7.util;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import org.eclipse.swt.graphics.RGB;

/**
 * The multi-color version of a composed icon (typical colors, recolored): the
 * base shape and its badge (e.g., a folder with a raster grid or a raster with a
 * plus) get the colors of their own groups. The parts are found by the name of
 * the icon (action and object) and by the position of the shapes (the badge is
 * in the lower right or upper right corner).
 */
public final class IconParts {

	/* The actions which are the base shape (folder, floppy), the object is the badge */
	private static final String[][] BASE_ACTIONS = { { "open", "open" }, { "import", "open" }, { "load", "open" }, { "save", "save" },
			{ "export", "save" } };
	/* The actions which are the badge (plus, cross), the object is the base shape */
	private static final String[][] BADGE_ACTIONS = { { "new", "run" }, { "add", "run" }, { "create", "run" }, { "insert", "run" },
			{ "delete", "stop" }, { "remove", "stop" }, { "clear", "stop" }, { "debug", "debug" }, { "run", "run" } };
	/* The objects (in this order: the first found is used) */
	private static final String[][] OBJECTS = { { "pointcloud", "terrain" }, { "lidar", "terrain" }, { "terrain", "terrain" },
			{ "raster", "geo" }, { "geotiff", "geo" }, { "grid", "geo" }, { "gpx", "vector" }, { "vector", "vector" }, { "feature", "vector" },
			{ "polygon", "vector" }, { "rois", "image" }, { "roi", "image" }, { "layout", "doc" }, { "pdf", "doc" }, { "map", "geo" },
			{ "layer", "geo" }, { "table", "table" }, { "attribute", "table" }, { "sheet", "table" }, { "chart", "chart" }, { "plot", "chart" },
			{ "image", "image" }, { "script", "code" }, { "console", "code" }, { "perspective", "tool" }, { "python", "py" }, { "java", "java" },
			{ "file", "doc" }, { "debug", "debug" } };

	private static final Pattern VIEWBOX = Pattern.compile("<svg\\b[^>]*?viewBox=\"([^\"]*)\"");
	private static final Pattern LEAF = Pattern.compile("<(path|rect|circle|ellipse|line|polyline|polygon)\\b[^>]*>");
	private static final Pattern MASKS = Pattern.compile("<(mask|clipPath)\\b.*?</\\1>", Pattern.DOTALL);
	private static final Pattern NUMBER = Pattern.compile("-?(?:\\d+\\.?\\d*|\\.\\d+)(?:[eE][-+]?\\d+)?");

	private IconParts() {
	}

	/** The colors (light, light detail, dark, dark detail) of a group. */
	public interface Colors {
		RGB[] of(IconGroups.Group group);
	}

	/**
	 * The multi-color svg or null (not a composed icon: then the icon gets the color
	 * of its group).
	 */
	public static String recolor(String svg, String path, boolean dark, Colors colors) {
		String[] groups = groups(path);
		if (groups == null || svg.contains("transform=") || svg.contains("<use")) {
			return null;
		}
		/* The coordinates in the grid of 16x16 */
		Matcher vb = VIEWBOX.matcher(svg);
		if (!vb.find()) {
			return null;
		}
		String[] v = vb.group(1).trim().split("[\\s,]+");
		if (v.length != 4) {
			return null;
		}
		double[] view = { Double.parseDouble(v[0]), Double.parseDouble(v[1]), Double.parseDouble(v[2]), Double.parseDouble(v[3]) };
		if (view[2] <= 0 || view[3] <= 0) {
			return null;
		}
		IconGroups.Group base = IconGroups.byId(groups[0]);
		IconGroups.Group badge = IconGroups.byId(groups[1]);
		if (base == null || badge == null || base == badge) {
			return null;
		}
		List<int[]> masks = new ArrayList<int[]>();
		Matcher mm = MASKS.matcher(svg);
		while (mm.find()) {
			masks.add(new int[] { mm.start(), mm.end() });
		}
		/* Without a badge: the translucent fills (the inner areas) get the second color */
		boolean twoTone = !hasBadge(svg, masks, view);
		RGB[] cb = colors.of(base), cg = colors.of(badge);
		RGB baseColor = dark ? cb[2] : cb[0], baseDetail = dark ? cb[3] : cb[1];
		RGB badgeColor = dark ? cg[2] : cg[0], badgeDetail = dark ? cg[3] : cg[1];
		StringBuilder out = new StringBuilder(svg.length() + 64);
		Matcher m = LEAF.matcher(svg);
		int last = 0;
		int badges = 0, shapes = 0;
		while (m.find()) {
			if (inside(masks, m.start())) {
				continue;
			}
			double[] box = bounds(m.group(1), m.group());
			if (box == null) {
				return null;
			}
			box = new double[] { (box[0] - view[0]) * 16 / view[2], (box[1] - view[1]) * 16 / view[3], (box[2] - view[0]) * 16 / view[2],
					(box[3] - view[1]) * 16 / view[3] };
			shapes++;
			boolean isBadge = isBadge(box) || (twoTone && translucent(m.group()));
			if (isBadge) {
				badges++;
			}
			out.append(between(svg, last, m.start(), masks, baseColor, baseDetail));
			out.append(isBadge ? IconColors.recolor(m.group(), badgeColor, badgeDetail) : IconColors.recolor(m.group(), baseColor, baseDetail));
			last = m.end();
		}
		out.append(between(svg, last, svg.length(), masks, baseColor, baseDetail));
		if (badges == 0 || badges == shapes) {
			return null;
		}
		return out.toString();
	}

	/* The text between the shapes in the base color (e.g., the color of a group), the masks are kept */
	private static String between(String svg, int from, int to, List<int[]> masks, RGB color, RGB detail) {
		StringBuilder out = new StringBuilder();
		int i = from;
		while (i < to) {
			int[] mask = null;
			for (int[] r : masks) {
				if (r[1] > i && r[0] < to && (mask == null || r[0] < mask[0])) {
					mask = r;
				}
			}
			if (mask == null) {
				out.append(IconColors.recolor(svg.substring(i, to), color, detail));
				break;
			}
			int start = Math.max(i, mask[0]), end = Math.min(to, mask[1]);
			if (start > i) {
				out.append(IconColors.recolor(svg.substring(i, start), color, detail));
			}
			out.append(svg, start, end);
			i = end;
		}
		return out.toString();
	}

	/* True if a shape of the icon is a badge */
	private static boolean hasBadge(String svg, List<int[]> masks, double[] view) {
		Matcher m = LEAF.matcher(svg);
		while (m.find()) {
			if (inside(masks, m.start())) {
				continue;
			}
			double[] b = bounds(m.group(1), m.group());
			if (b != null && isBadge(new double[] { (b[0] - view[0]) * 16 / view[2], (b[1] - view[1]) * 16 / view[3], (b[2] - view[0]) * 16 / view[2],
					(b[3] - view[1]) * 16 / view[3] })) {
				return true;
			}
		}
		return false;
	}

	private static final Pattern FILL_OPACITY = Pattern.compile("fill-opacity(?:=\"|:\\s*)([0-9.]+)");

	/* A translucent fill (an inner area of the icon) */
	private static boolean translucent(String tag) {
		Matcher m = FILL_OPACITY.matcher(tag);
		return m.find() && Double.parseDouble(m.group(1)) < 0.7 && !tag.contains("fill=\"none\"");
	}

	/* Lower right (a badge over the corner) or upper right (a small plus, star, ...) */
	private static boolean isBadge(double[] b) {
		double w = b[2] - b[0], h = b[3] - b[1];
		boolean lowerRight = b[0] >= 6.4 && b[1] >= 6.4 && w <= 9.8 && h <= 9.8;
		boolean upperRight = b[0] >= 8.4 && b[3] <= 8.6 && w <= 7.8 && h <= 7.8;
		return lowerRight || upperRight;
	}

	/** The group ids of base shape and badge for the name of an icon or null. */
	public static String[] groups(String path) {
		String name = path.substring(path.lastIndexOf('/') + 1).toLowerCase(Locale.ROOT);
		int dot = name.lastIndexOf('.');
		if (dot > 0) {
			name = name.substring(0, dot);
		}
		String object = null;
		int objectAt = Integer.MAX_VALUE;
		for (String[] o : OBJECTS) {
			int i = name.indexOf(o[0]);
			if (i >= 0 && i < objectAt) {
				object = o[1];
				objectAt = i;
			}
		}
		for (String[] a : BASE_ACTIONS) {
			int i = name.indexOf(a[0]);
			if (i >= 0 && object != null && i != objectAt) {
				return new String[] { a[1], object };
			}
		}
		for (String[] a : BADGE_ACTIONS) {
			int i = name.indexOf(a[0]);
			if (i >= 0 && object != null && i != objectAt) {
				return new String[] { object, a[1] };
			}
		}
		/* One concept: the badge gets the accent color of the group */
		IconGroups.Group group = IconGroups.of(path);
		if (group != null) {
			for (String[] accent : ACCENTS) {
				if (accent[0].equals(group.id())) {
					return new String[] { group.id(), accent[1] };
				}
			}
		}
		return null;
	}

	/* The accent colors of the groups (a contrasting typical color for the badge) */
	private static final String[][] ACCENTS = { { "geo", "open" }, { "vector", "save" }, { "terrain", "run" }, { "image", "pause" },
			{ "table", "save" }, { "chart", "vector" }, { "doc", "save" }, { "code", "pause" }, { "tool", "save" }, { "r", "pause" },
			{ "java", "save" }, { "save", "geo" }, { "open", "geo" }, { "run", "save" }, { "stop", "tool" }, { "debug", "save" },
			{ "pause", "tool" }, { "py", "pause" } };

	/* The bounding box (minX, minY, maxX, maxY) of a shape in the 16x16 grid or null */
	private static double[] bounds(String kind, String tag) {
		try {
			switch (kind) {
			case "rect": {
				double x = attr(tag, "x", 0), y = attr(tag, "y", 0);
				return new double[] { x, y, x + attr(tag, "width", 0), y + attr(tag, "height", 0) };
			}
			case "circle": {
				double cx = attr(tag, "cx", 0), cy = attr(tag, "cy", 0), r = attr(tag, "r", 0);
				return new double[] { cx - r, cy - r, cx + r, cy + r };
			}
			case "ellipse": {
				double cx = attr(tag, "cx", 0), cy = attr(tag, "cy", 0), rx = attr(tag, "rx", 0), ry = attr(tag, "ry", 0);
				return new double[] { cx - rx, cy - ry, cx + rx, cy + ry };
			}
			case "line": {
				double x1 = attr(tag, "x1", 0), y1 = attr(tag, "y1", 0), x2 = attr(tag, "x2", 0), y2 = attr(tag, "y2", 0);
				return new double[] { Math.min(x1, x2), Math.min(y1, y2), Math.max(x1, x2), Math.max(y1, y2) };
			}
			case "polyline":
			case "polygon": {
				String points = text(tag, "points");
				return points == null ? null : pointsBounds(points);
			}
			default: {
				String d = text(tag, "d");
				return d == null ? null : pathBounds(d);
			}
			}
		} catch (RuntimeException e) {
			return null;
		}
	}

	private static double[] pointsBounds(String points) {
		Matcher m = NUMBER.matcher(points);
		double[] b = { Double.MAX_VALUE, Double.MAX_VALUE, -Double.MAX_VALUE, -Double.MAX_VALUE };
		while (m.find()) {
			double x = Double.parseDouble(m.group());
			if (!m.find()) {
				break;
			}
			add(b, x, Double.parseDouble(m.group()));
		}
		return b[0] == Double.MAX_VALUE ? null : b;
	}

	/* The bounds of the points of a path (the control points of curves are included, a good estimate for icons) */
	private static double[] pathBounds(String d) {
		double[] b = { Double.MAX_VALUE, Double.MAX_VALUE, -Double.MAX_VALUE, -Double.MAX_VALUE };
		Matcher tokens = Pattern.compile("[MmLlHhVvCcSsQqTtAaZz]|" + NUMBER.pattern()).matcher(d);
		List<String> list = new ArrayList<String>();
		while (tokens.find()) {
			list.add(tokens.group());
		}
		double x = 0, y = 0, sx = 0, sy = 0;
		char cmd = 'M';
		int i = 0;
		while (i < list.size()) {
			String t = list.get(i);
			if (Character.isLetter(t.charAt(0))) {
				cmd = t.charAt(0);
				i++;
				if (cmd == 'Z' || cmd == 'z') {
					x = sx;
					y = sy;
				}
				continue;
			}
			boolean rel = Character.isLowerCase(cmd);
			switch (Character.toUpperCase(cmd)) {
			case 'M', 'L', 'T' -> {
				double nx = num(list, i), ny = num(list, i + 1);
				x = rel ? x + nx : nx;
				y = rel ? y + ny : ny;
				i += 2;
				if (Character.toUpperCase(cmd) == 'M') {
					sx = x;
					sy = y;
					cmd = rel ? 'l' : 'L';
				}
				add(b, x, y);
			}
			case 'H' -> {
				double nx = num(list, i);
				x = rel ? x + nx : nx;
				i++;
				add(b, x, y);
			}
			case 'V' -> {
				double ny = num(list, i);
				y = rel ? y + ny : ny;
				i++;
				add(b, x, y);
			}
			case 'C' -> {
				for (int k = 0; k < 3; k++) {
					double nx = num(list, i + 2 * k), ny = num(list, i + 2 * k + 1);
					add(b, rel ? x + nx : nx, rel ? y + ny : ny);
				}
				double nx = num(list, i + 4), ny = num(list, i + 5);
				x = rel ? x + nx : nx;
				y = rel ? y + ny : ny;
				i += 6;
			}
			case 'S', 'Q' -> {
				double cx = num(list, i), cy = num(list, i + 1);
				add(b, rel ? x + cx : cx, rel ? y + cy : cy);
				double nx = num(list, i + 2), ny = num(list, i + 3);
				x = rel ? x + nx : nx;
				y = rel ? y + ny : ny;
				i += 4;
				add(b, x, y);
			}
			case 'A' -> {
				double rx = num(list, i), ry = num(list, i + 1);
				double nx = num(list, i + 5), ny = num(list, i + 6);
				double px = x, py = y;
				x = rel ? x + nx : nx;
				y = rel ? y + ny : ny;
				i += 7;
				/* The arc can bulge out up to its radius */
				double r = Math.max(rx, ry);
				double mx = (px + x) / 2, my = (py + y) / 2;
				add(b, Math.max(Math.min(px, x), mx - r), Math.max(Math.min(py, y), my - r));
				add(b, Math.min(Math.max(px, x), mx + r), Math.min(Math.max(py, y), my + r));
				add(b, x, y);
			}
			default -> i++;
			}
		}
		return b[0] == Double.MAX_VALUE ? null : b;
	}

	private static double num(List<String> list, int i) {
		return Double.parseDouble(list.get(i));
	}

	private static void add(double[] b, double x, double y) {
		b[0] = Math.min(b[0], x);
		b[1] = Math.min(b[1], y);
		b[2] = Math.max(b[2], x);
		b[3] = Math.max(b[3], y);
	}

	private static double attr(String tag, String name, double def) {
		String v = text(tag, name);
		return v == null ? def : Double.parseDouble(v.trim());
	}

	private static String text(String tag, String name) {
		Matcher m = Pattern.compile("\\s" + name + "=\"([^\"]*)\"").matcher(tag);
		return m.find() ? m.group(1) : null;
	}

	private static boolean inside(List<int[]> ranges, int index) {
		for (int[] r : ranges) {
			if (index >= r[0] && index < r[1]) {
				return true;
			}
		}
		return false;
	}
}

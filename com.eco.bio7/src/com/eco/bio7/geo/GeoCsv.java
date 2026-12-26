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

import java.io.IOException;
import java.nio.charset.MalformedInputException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

import org.eclipse.jface.window.Window;
import org.eclipse.swt.widgets.Shell;

import com.eco.bio7.gdal.FieldType;
import com.eco.bio7.gdal.Gdal;
import com.eco.bio7.gdal.GdalDataset;
import com.eco.bio7.gdal.GdalException;
import com.eco.bio7.gdal.GeometryType;
import com.eco.bio7.gdal.SpatialReference;
import com.eco.bio7.gdal.VectorLayer;

/**
 * Points of a table (CSV, TSV, text) with coordinate columns, e.g. a GPS logger,
 * field plots or an NMEA export: the user chooses the X (longitude, easting) and
 * Y (latitude, northing) columns and the coordinate system. The coordinates are
 * decimal numbers or degrees, minutes and seconds (see {@link #coordinate}). The points (and
 * optionally a line through them in the order of the rows, a track) are written
 * into a temporary GeoPackage, which is imported like any vector file; the other
 * columns become attributes (properties of the ROIs).
 */
final class GeoCsv {

	private static final String TITLE = "Points of a Table";
	private static final List<String> X_NAMES = List.of("lon", "long", "longitude", "lng", "x", "easting", "east", "rechtswert", "gps_longitude", "longitude_deg",
			"decimallongitude", "xcoord", "x_coord", "lon_dd", "länge", "laenge");
	private static final List<String> Y_NAMES = List.of("lat", "latitude", "y", "northing", "north", "hochwert", "gps_latitude", "latitude_deg", "decimallatitude",
			"ycoord", "y_coord", "lat_dd", "breite");

	/** A table of strings: the header and the rows. */
	record Table(List<String> header, List<String[]> rows, char delimiter, boolean decimalComma) {
	}

	private GeoCsv() {
	}

	/** A table file (CSV, TSV, text) without a geometry column (else GDAL reads it). */
	static boolean isTable(Path file) {
		String n = file.getFileName().toString().toLowerCase(Locale.ROOT);
		if (!(n.endsWith(".csv") || n.endsWith(".tsv") || n.endsWith(".txt") || n.endsWith(".psv"))) {
			return false;
		}
		try {
			Table t = read(file, 1);
			for (String h : t.header) {
				String s = h.trim().toLowerCase(Locale.ROOT);
				if (s.equals("wkt") || s.equals("geometry") || s.equals("the_geom")) {
					return false;
				}
			}
			return t.header.size() >= 2;
		} catch (IOException e) {
			return false;
		}
	}

	/**
	 * Asks for the coordinate columns and writes the points into a temporary
	 * GeoPackage (named like the table: the layer and the ROI names); null if
	 * canceled. The caller deletes the file with {@link #delete(Path)}.
	 *
	 * @param imageWkt the coordinate system of the image (a choice), may be null
	 */
	static Path toPoints(Shell shell, Path file, String imageWkt) {
		Table t;
		try {
			t = read(file, Integer.MAX_VALUE);
		} catch (IOException e) {
			GeoAnalysis.info(shell, TITLE, file.getFileName() + " can't be read: " + e.getMessage());
			return null;
		}
		if (t.rows.isEmpty()) {
			GeoAnalysis.info(shell, TITLE, file.getFileName() + " has no rows.");
			return null;
		}
		String[] columns = t.header.toArray(String[]::new);
		int gx = guess(t.header, X_NAMES), gy = guess(t.header, Y_NAMES);
		if (gx < 0 || gy < 0 || gx == gy) {
			/* Degrees with hemispheres: E, W is X, N, S is Y */
			for (int c = 0; c < columns.length; c++) {
				char h = hemispheres(t, c);
				if (h == 'E' && gx < 0) {
					gx = c;
				} else if (h == 'N' && gy < 0) {
					gy = c;
				}
			}
		}
		if (gx < 0 || gy < 0 || gx == gy) {
			/* The first two numeric columns */
			int[] num = numericColumns(t);
			gx = num.length > 0 ? num[0] : 0;
			gy = num.length > 1 ? num[1] : Math.min(1, columns.length - 1);
		}
		boolean lonLat = looksLikeLonLat(t, gx, gy);
		GeoOptionsDialog d = new GeoOptionsDialog(shell, TITLE, file.getFileName() + ": " + t.rows.size() + " rows, " + columns.length + " columns (separator "
				+ (t.delimiter == '\t' ? "tab" : "\"" + t.delimiter + "\"") + (t.decimalComma ? ", decimal comma" : "") + "). Each row becomes a point.", "Import");
		/* The columns of this table, not of the last one */
		java.util.prefs.Preferences p = java.util.prefs.Preferences.userNodeForPackage(GeoOptionsDialog.class).node("tools").node(TITLE.replaceAll("[^A-Za-z0-9]", ""));
		String xLabel = "X column (longitude, easting):", yLabel = "Y column (latitude, northing):", crsLabel = "Coordinate system:";
		for (String label : new String[] { xLabel, yLabel, crsLabel }) {
			p.remove(label.replaceAll("[^A-Za-z0-9]", ""));
		}
		int xf = d.choice(xLabel, columns, gx, null);
		int yf = d.choice(yLabel, columns, gy, null);
		List<String> crsItems = new ArrayList<>(List.of("EPSG:4326 (WGS84 longitude/latitude, GPS)"));
		if (imageWkt != null) {
			crsItems.add("The coordinate system of the image");
		}
		crsItems.add("Other (below)");
		int crs = d.choice(crsLabel, crsItems.toArray(String[]::new), lonLat || imageWkt == null ? 0 : 1, null);
		int other = d.text("Other:", "", "e.g. EPSG:32632, EPSG:25832, ESRI:102100 or a PROJ string");
		int line = d.check("Also a line through the points (a track, in the order of the rows)", false, null);
		d.onChange(x -> x.enable(other, x.live(crs).startsWith("Other")));
		if (d.open() != Window.OK) {
			return null;
		}
		int ix = d.index(xf), iy = d.index(yf);
		String choice = crsItems.get(d.index(crs));
		String definition = choice.startsWith("EPSG:4326") ? "EPSG:4326" : choice.startsWith("The coordinate") ? null : d.get(other).trim();
		if (definition != null && definition.isEmpty()) {
			GeoAnalysis.info(shell, TITLE, "Please enter the coordinate system (e.g. EPSG:32632).");
			return null;
		}
		try {
			return write(t, ix, iy, definition, definition == null ? imageWkt : null, file, d.bool(line));
		} catch (IOException | GdalException | IllegalArgumentException e) {
			GeoAnalysis.info(shell, TITLE, e.getMessage());
			return null;
		}
	}

	/* The points (and the track) as a GeoPackage in a temporary folder */
	static Path write(Table t, int ix, int iy, String definition, String wkt, Path file, boolean line) throws IOException {
		String base = GdalExport.layerName(file.getFileName().toString().replaceAll("\\.[^.]*$", ""));
		/* The attribute columns: numbers if all values are numbers (or empty) */
		List<Integer> attrs = new ArrayList<>();
		Map<Integer, Boolean> numeric = new LinkedHashMap<>();
		List<String> names = new ArrayList<>();
		for (int c = 0; c < t.header.size(); c++) {
			if (c == ix || c == iy) {
				continue;
			}
			String n = fieldName(t.header.get(c), names);
			names.add(n);
			attrs.add(c);
			boolean num = true;
			for (String[] r : t.rows) {
				String v = c < r.length ? r[c].trim() : "";
				if (!v.isEmpty() && Double.isNaN(number(v, t.decimalComma))) {
					num = false;
					break;
				}
			}
			numeric.put(c, num);
		}
		/* Latitudes (N, S) in the X column, longitudes (E, W) in the Y column: swapped columns */
		char hx = hemispheres(t, ix), hy = hemispheres(t, iy);
		if (hx == 'N' || hy == 'E') {
			String what = hx == 'N' ? "The X column " + t.header.get(ix) + " has latitudes (N, S)" : "The Y column " + t.header.get(iy) + " has longitudes (E, W)";
			throw new IllegalArgumentException(what + ": please swap the X and Y columns.");
		}
		/* After the checks (a refused table leaves no folder) */
		Path out = Files.createTempDirectory("geo-csv").resolve(base + ".gpkg");
		int skipped = 0, n = 0;
		StringBuilder track = new StringBuilder();
		try (SpatialReference srs = definition != null ? SpatialReference.fromUserInput(definition) : SpatialReference.fromWkt(wkt);
				GdalDataset ds = Gdal.createVector(out.toString(), "GPKG")) {
			VectorLayer l = ds.createLayer(base, srs, GeometryType.POINT);
			for (int k = 0; k < attrs.size(); k++) {
				l.createField(names.get(k), numeric.get(attrs.get(k)) ? FieldType.REAL : FieldType.STRING);
			}
			for (String[] r : t.rows) {
				double x = ix < r.length ? coordinate(r[ix], t.decimalComma) : Double.NaN, y = iy < r.length ? coordinate(r[iy], t.decimalComma) : Double.NaN;
				if (!Double.isFinite(x) || !Double.isFinite(y)) {
					skipped++;
					continue;
				}
				Map<String, Object> a = new LinkedHashMap<>();
				for (int k = 0; k < attrs.size(); k++) {
					int c = attrs.get(k);
					String v = c < r.length ? r[c].trim() : "";
					a.put(names.get(k), v.isEmpty() ? null : numeric.get(c) ? (Object) number(v, t.decimalComma) : v);
				}
				String xy = coord(x) + " " + coord(y);
				l.addFeature(a, "POINT (" + xy + ")");
				track.append(n > 0 ? ", " : "").append(xy);
				n++;
			}
			if (n == 0) {
				throw new IllegalArgumentException("No row has numbers in both coordinate columns (" + t.header.get(ix) + ", " + t.header.get(iy) + ").");
			}
			l.sync();
			if (line && n >= 2) {
				VectorLayer tl = ds.createLayer(base + "_track", srs, GeometryType.LINESTRING);
				tl.createField("name", FieldType.STRING);
				tl.createField("points", FieldType.INTEGER);
				tl.addFeature(Map.of("name", base + " track", "points", n), "LINESTRING (" + track + ")");
				tl.sync();
			}
		} catch (RuntimeException e) {
			delete(out);
			throw e;
		}
		System.out.println("Geo: " + n + " points of " + file.getFileName() + " (columns " + t.header.get(ix) + ", " + t.header.get(iy) + "; "
				+ (definition != null ? definition : "the coordinate system of the image") + (skipped > 0 ? "; " + skipped + " rows without coordinates skipped" : "")
				+ (line && n >= 2 ? "; with a track" : "") + ")");
		return out;
	}

	/** Deletes the temporary GeoPackage and its folder. */
	static void delete(Path gpkg) {
		if (gpkg == null) {
			return;
		}
		try {
			Files.deleteIfExists(gpkg);
			Files.deleteIfExists(gpkg.resolveSibling(gpkg.getFileName() + "-wal"));
			Files.deleteIfExists(gpkg.resolveSibling(gpkg.getFileName() + "-shm"));
			Files.deleteIfExists(gpkg.getParent());
		} catch (IOException e) {
			/* A temporary file */
		}
	}

	/* ---------------------------------------------------------------- reading */

	/* The header and at most max rows; the separator: tab, semicolon, pipe or comma (the most frequent in the header) */
	static Table read(Path file, int max) throws IOException {
		List<String> lines;
		try {
			lines = Files.readAllLines(file, StandardCharsets.UTF_8);
		} catch (MalformedInputException e) {
			lines = Files.readAllLines(file, StandardCharsets.ISO_8859_1);
		}
		int first = 0;
		while (first < lines.size() && lines.get(first).isBlank()) {
			first++;
		}
		if (first >= lines.size()) {
			return new Table(List.of(), List.of(), ',', false);
		}
		String head = lines.get(first);
		if (head.startsWith("\uFEFF")) {
			head = head.substring(1);
		}
		char delimiter = ',';
		int best = 0;
		for (char c : new char[] { '\t', ';', '|', ',' }) {
			int count = (int) head.chars().filter(ch -> ch == c).count();
			if (count > best) {
				best = count;
				delimiter = c;
			}
		}
		List<String> header = new ArrayList<>(Arrays.asList(split(head, delimiter)));
		for (int i = 0; i < header.size(); i++) {
			header.set(i, header.get(i).trim().isEmpty() ? "column" + (i + 1) : header.get(i).trim());
		}
		List<String[]> rows = new ArrayList<>();
		for (int i = first + 1; i < lines.size() && rows.size() < max; i++) {
			if (!lines.get(i).isBlank()) {
				rows.add(split(lines.get(i), delimiter));
			}
		}
		/* A decimal comma (e.g. German Excel): separator ";" or tab and values like 9,01 */
		boolean decimalComma = false;
		if (delimiter != ',') {
			int comma = 0, dot = 0;
			for (String[] r : rows.subList(0, Math.min(rows.size(), 50))) {
				for (String v : r) {
					if (v.trim().matches("-?\\d+,\\d+")) {
						comma++;
					} else if (v.trim().matches("-?\\d+\\.\\d+")) {
						dot++;
					}
				}
			}
			decimalComma = comma > dot;
		}
		return new Table(header, rows, delimiter, decimalComma);
	}

	/*
	 * A line split at the separator (quotes "a, b" and "" inside quotes); a quote
	 * inside a field is a character (the seconds of 9°0'36"E)
	 */
	static String[] split(String line, char delimiter) {
		List<String> out = new ArrayList<>();
		StringBuilder s = new StringBuilder();
		boolean quoted = false;
		for (int i = 0; i < line.length(); i++) {
			char c = line.charAt(i);
			if (quoted) {
				if (c == '"' && i + 1 < line.length() && line.charAt(i + 1) == '"') {
					s.append('"');
					i++;
				} else if (c == '"') {
					quoted = false;
				} else {
					s.append(c);
				}
			} else if (c == '"' && s.toString().isBlank()) {
				quoted = true;
				s.setLength(0);
			} else if (c == delimiter) {
				out.add(s.toString());
				s.setLength(0);
			} else {
				s.append(c);
			}
		}
		out.add(s.toString());
		return out.toArray(String[]::new);
	}

	static double number(String v, boolean decimalComma) {
		String s = v.trim();
		if (decimalComma) {
			s = s.replace(',', '.');
		}
		if (s.isEmpty()) {
			return Double.NaN;
		}
		try {
			return Double.parseDouble(s);
		} catch (NumberFormatException e) {
			return Double.NaN;
		}
	}

	/**
	 * A coordinate: a decimal number or degrees, minutes and seconds with a
	 * hemisphere (N, S, E, W) or a sign, e.g. 49°36'36.5"N, N 49 36 36.5,
	 * 9°0'36"E, -9:00:36, 49d36m36.5s, 49° 36.608' N (decimal minutes), 7.5 W;
	 * NaN if it isn't one (minutes or seconds of 60 or more).
	 */
	static double coordinate(String v, boolean decimalComma) {
		double d = number(v, decimalComma);
		if (!Double.isNaN(d)) {
			return d;
		}
		/* A comma in degrees, minutes and seconds (one field) is a decimal comma */
		String s = v.trim().replace(',', '.');
		if (s.isEmpty()) {
			return Double.NaN;
		}
		/* The hemisphere: a letter at the start or end (a lowercase s after a number with d/m units is seconds) */
		boolean units = s.matches("(?i).*\\d\\s*[dm].*");
		int sign = 1;
		char first = s.charAt(0), last = s.charAt(s.length() - 1);
		if ("NSEWnsew".indexOf(last) >= 0 && !(units && last == 's')) {
			sign = "SWsw".indexOf(last) >= 0 ? -1 : 1;
			s = s.substring(0, s.length() - 1).trim();
		} else if ("NSEWnsew".indexOf(first) >= 0) {
			sign = "SWsw".indexOf(first) >= 0 ? -1 : 1;
			s = s.substring(1).trim();
		}
		if (s.startsWith("-")) {
			sign = -sign;
			s = s.substring(1);
		} else if (s.startsWith("+")) {
			s = s.substring(1);
		}
		/* Only numbers and the separators of degrees, minutes and seconds */
		if (!s.matches("[0-9.\\s°º˚:'’′\"”″dDmMsS]+")) {
			return Double.NaN;
		}
		String[] p = s.split("[^0-9.]+");
		List<Double> parts = new ArrayList<>();
		for (String x : p) {
			if (!x.isEmpty()) {
				try {
					parts.add(Double.parseDouble(x));
				} catch (NumberFormatException e) {
					return Double.NaN;
				}
			}
		}
		if (parts.isEmpty() || parts.size() > 3) {
			return Double.NaN;
		}
		double deg = parts.get(0), min = parts.size() > 1 ? parts.get(1) : 0, sec = parts.size() > 2 ? parts.get(2) : 0;
		if (min >= 60 || sec >= 60) {
			return Double.NaN;
		}
		return sign * (deg + min / 60 + sec / 3600);
	}

	/* The hemisphere letters of a column: 'N' (N or S), 'E' (E or W), 0 if none or mixed */
	static char hemispheres(Table t, int c) {
		int ns = 0, ew = 0;
		for (String[] r : t.rows.subList(0, Math.min(t.rows.size(), 200))) {
			if (c >= r.length) {
				continue;
			}
			String v = r[c].trim();
			if (v.isEmpty() || Double.isNaN(coordinate(v, t.decimalComma)) || !Double.isNaN(number(v, t.decimalComma))) {
				continue;
			}
			char a = Character.toUpperCase(v.charAt(0)), b = v.charAt(v.length() - 1);
			boolean units = v.matches("(?i).*\\d\\s*[dm].*");
			char h = "NSEW".indexOf(Character.toUpperCase(b)) >= 0 && !(units && b == 's') ? Character.toUpperCase(b) : "NSEW".indexOf(a) >= 0 ? a : 0;
			if (h == 'N' || h == 'S') {
				ns++;
			} else if (h == 'E' || h == 'W') {
				ew++;
			}
		}
		return ns > 0 && ew == 0 ? 'N' : ew > 0 && ns == 0 ? 'E' : 0;
	}

	/* The column with one of the names (case and spaces ignored), -1 if none */
	static int guess(List<String> header, List<String> names) {
		for (String n : names) {
			for (int i = 0; i < header.size(); i++) {
				if (header.get(i).toLowerCase(Locale.ROOT).replaceAll("[\\s\\-()\\[\\]°]+", "_").replaceAll("_+$", "").equals(n)) {
					return i;
				}
			}
		}
		return -1;
	}

	private static int[] numericColumns(Table t) {
		List<Integer> l = new ArrayList<>();
		for (int c = 0; c < t.header.size(); c++) {
			int ok = 0, total = 0;
			for (String[] r : t.rows.subList(0, Math.min(t.rows.size(), 50))) {
				if (c < r.length && !r[c].isBlank()) {
					total++;
					/* Degrees with a mark (not a time like 09:15:00) */
					if (!Double.isNaN(number(r[c], t.decimalComma))
							|| !Double.isNaN(coordinate(r[c], t.decimalComma)) && r[c].matches(".*[°º˚'’′\"”″NSEWnsew].*")) {
						ok++;
					}
				}
			}
			if (total > 0 && ok == total) {
				l.add(c);
			}
		}
		return l.stream().mapToInt(Integer::intValue).toArray();
	}

	/* All values of the columns in the range of longitude and latitude */
	private static boolean looksLikeLonLat(Table t, int ix, int iy) {
		int n = 0;
		for (String[] r : t.rows.subList(0, Math.min(t.rows.size(), 200))) {
			double x = ix < r.length ? coordinate(r[ix], t.decimalComma) : Double.NaN, y = iy < r.length ? coordinate(r[iy], t.decimalComma) : Double.NaN;
			if (Double.isNaN(x) || Double.isNaN(y)) {
				continue;
			}
			if (Math.abs(x) > 180 || Math.abs(y) > 90) {
				return false;
			}
			n++;
		}
		return n > 0;
	}

	/* A field name for GeoPackage (unique; no empty name) */
	private static String fieldName(String h, List<String> used) {
		String n = h.trim().replaceAll("\\s+", "_");
		if (n.isEmpty() || n.equalsIgnoreCase("fid") || n.equalsIgnoreCase("geom")) {
			n = n + "_" + (used.size() + 1);
		}
		String name = n;
		for (int k = 2; contains(used, name); k++) {
			name = n + "_" + k;
		}
		return name;
	}

	private static boolean contains(List<String> used, String name) {
		for (String s : used) {
			if (s.equalsIgnoreCase(name)) {
				return true;
			}
		}
		return false;
	}

	private static String coord(double v) {
		return new java.math.BigDecimal(v).round(new java.math.MathContext(15)).stripTrailingZeros().toPlainString();
	}
}

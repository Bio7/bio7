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

import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import com.eco.bio7.gdal.Feature;
import com.eco.bio7.gdal.Gdal;
import com.eco.bio7.gdal.GdalDataset;
import com.eco.bio7.gdal.VectorLayer;

/**
 * DuckDB databases for {@link GeoDatabase}: through the ADBC driver of GDAL
 * with the DuckDB library (libduckdb, not part of GDAL). GDAL reads the
 * geometries of DuckDB only as binary data (without the spatial extension of
 * DuckDB), so a table or a query is copied by DuckDB into a temporary
 * GeoParquet file (COPY ... TO, with the coordinate system) which GDAL reads;
 * saving writes a GeoParquet file with GDAL which DuckDB reads into a table
 * (read_parquet). Queries can read Parquet files directly (e.g. SELECT * FROM
 * 'occurrences.parquet').
 * <p>
 * The DuckDB of GDAL keeps a database file locked until the end of the program
 * (also after closing), so the file is attached to a database in memory and
 * detached at the end: other programs (R, Python, DuckDB) can use it meanwhile.
 */
final class GeoDatabaseDuck {

	/* The DuckDB library (a preference, else found in the usual folders) */
	static final String PREF_LIBRARY = "GEO_DUCKDB_LIBRARY";

	private GeoDatabaseDuck() {
	}

	/** The DuckDB library: of the preferences, else of the usual folders; null if not found. */
	static String library() {
		String p = GeoDatabase.store().getString(PREF_LIBRARY);
		if (p != null && !p.isBlank() && Files.isRegularFile(Path.of(p.trim()))) {
			return p.trim();
		}
		for (String c : candidates()) {
			if (Files.isRegularFile(Path.of(c))) {
				return c;
			}
		}
		return null;
	}

	private static List<String> candidates() {
		List<String> l = new ArrayList<String>();
		String os = System.getProperty("os.name", "").toLowerCase(Locale.ROOT);
		String home = System.getProperty("user.home", "");
		if (os.contains("mac")) {
			l.addAll(List.of("/opt/homebrew/lib/libduckdb.dylib", "/usr/local/lib/libduckdb.dylib", home + "/lib/libduckdb.dylib"));
		} else if (os.contains("win")) {
			for (String dir : System.getenv().getOrDefault("PATH", "").split(java.io.File.pathSeparator)) {
				if (!dir.isBlank()) {
					l.add(Path.of(dir, "duckdb.dll").toString());
				}
			}
			l.add("C:\\Program Files\\DuckDB\\duckdb.dll");
		} else {
			l.addAll(List.of("/usr/lib/libduckdb.so", "/usr/local/lib/libduckdb.so", "/usr/lib/x86_64-linux-gnu/libduckdb.so", "/usr/lib/aarch64-linux-gnu/libduckdb.so",
					home + "/lib/libduckdb.so"));
		}
		return l;
	}

	/** An error if the DuckDB library isn't found (null: found). */
	static String missingLibrary() {
		return library() != null ? null
				: "The DuckDB library (libduckdb.dylib, libduckdb.so or duckdb.dll) was not found.\n"
						+ "Download it (the shared library of DuckDB, duckdb.org) or install it (e.g., Homebrew: brew install duckdb) and choose it in the Database Connections (DuckDB library).";
	}

	/* The name of the attached database file */
	private static final String CATALOG = "bio7db";

	/**
	 * Opens the database file (attached to a database in memory, a new file is
	 * created by DuckDB): close it with {@link #close(GdalDataset)}.
	 */
	static GdalDataset open(GeoDatabase.Connection c) {
		String lib = library();
		if (lib == null) {
			throw new RuntimeException(missingLibrary());
		}
		return Gdal.openVector("ADBC:", "ADBC_DRIVER=" + lib, "PRELUDE_STATEMENTS=ATTACH " + literal(c.file) + " AS " + CATALOG + "; USE " + CATALOG);
	}

	/** Detaches the database file (the lock of the file ends). */
	static void release(GdalDataset db) {
		try {
			exec(db, "USE memory");
			exec(db, "DETACH " + CATALOG);
		} catch (RuntimeException e) {
			/* Detached already */
		}
	}

	/** Detaches the database file and closes the connection. */
	static void close(GdalDataset db) {
		if (db != null) {
			release(db);
			db.close();
		}
	}

	/* A connection which detaches the file at the end (try with resources) */
	private record Db(GdalDataset ds) implements AutoCloseable {
		@Override
		public void close() {
			GeoDatabaseDuck.close(ds);
		}
	}

	private static Db db(GeoDatabase.Connection c) {
		return new Db(open(c));
	}

	static String ident(String s) {
		return "\"" + s.replace("\"", "\"\"") + "\"";
	}

	static String literal(String s) {
		return "'" + s.replace("'", "''") + "'";
	}

	/* A table name "schema.table" (main: only the table) quoted for SQL */
	static String quoted(String name) {
		int dot = name.indexOf('.');
		return dot > 0 ? ident(name.substring(0, dot)) + "." + ident(name.substring(dot + 1)) : ident(name);
	}

	private static List<Object[]> rows(GdalDataset db, String sql) {
		List<Object[]> out = new ArrayList<Object[]>();
		try (VectorLayer r = db.executeSql(sql)) {
			if (r != null) {
				List<String> names = r.fieldNames();
				for (Feature f : r.features()) {
					Object[] o = new Object[names.size()];
					for (int i = 0; i < o.length; i++) {
						o[i] = f.attributes().get(names.get(i));
					}
					out.add(o);
				}
			}
		}
		return out;
	}

	static void exec(GdalDataset db, String sql) {
		try (VectorLayer r = db.executeSql(sql)) {
			if (r != null) {
				r.forEach(f -> {
				});
			}
		}
	}

	/** The tables with a geometry column (of DuckDB's own GEOMETRY type). */
	static List<GeoDatabase.TableInfo> tables(GeoDatabase.Connection c) {
		List<GeoDatabase.TableInfo> out = new ArrayList<GeoDatabase.TableInfo>();
		if (!Files.exists(Path.of(c.file))) {
			return out;
		}
		try (Db d = db(c)) {
			GdalDataset db = d.ds();
			List<Object[]> cols = rows(db, "SELECT table_schema, table_name, column_name, data_type FROM information_schema.columns "
					+ "WHERE table_catalog = '" + CATALOG + "' AND data_type LIKE 'GEOMETRY%' ORDER BY table_schema, table_name, ordinal_position");
			List<String> seen = new ArrayList<String>();
			for (Object[] r : cols) {
				String schema = String.valueOf(r[0]), table = String.valueOf(r[1]), column = String.valueOf(r[2]);
				String name = schema.equals("main") ? table : schema + "." + table;
				if (seen.contains(name)) {
					continue;
				}
				seen.add(name);
				String q = quoted(name);
				String type = "Geometry";
				long n = -1;
				try {
					List<Object[]> t = rows(db, "SELECT count(*) AS n FROM " + q);
					n = !t.isEmpty() && t.get(0)[0] instanceof Number num ? num.longValue() : -1;
				} catch (RuntimeException e) {
					n = -1;
				}
				try {
					/* The type of the first geometry (ST_GeometryType needs the spatial extension; GDAL reads the geometry as WKB) */
					List<Object[]> t = rows(db, "SELECT " + ident(column) + " AS g FROM " + q + " WHERE " + ident(column) + " IS NOT NULL LIMIT 1");
					if (!t.isEmpty() && t.get(0)[0] instanceof byte[] b && wkt(b) != null) {
						type = label(wkt(b).replaceAll("[ (].*$", ""));
					}
				} catch (RuntimeException e) {
					/* The type stays unknown */
				}
				out.add(new GeoDatabase.TableInfo(name, type, crs(String.valueOf(r[3])), n));
			}
		}
		return out;
	}

	/* POINT -> Point, MULTIPOLYGON -> MultiPolygon */
	private static String label(String t) {
		String u = t.toUpperCase(Locale.ROOT).replace("_", "");
		for (String k : new String[] { "GeometryCollection", "MultiPolygon", "MultiLineString", "MultiPoint", "Polygon", "LineString", "Point" }) {
			if (u.equals(k.toUpperCase(Locale.ROOT))) {
				return k;
			}
		}
		return t;
	}

	/* The coordinate system of a column type GEOMETRY('projjson'): the last "id" (of the whole system) */
	static String crs(String dataType) {
		Matcher m = Pattern.compile("\"id\"\\s*:\\s*\\{\\s*\"authority\"\\s*:\\s*\"(\\w+)\"\\s*,\\s*\"code\"\\s*:\\s*\"?(\\w+)\"?\\s*\\}").matcher(dataType);
		String last = "";
		while (m.find()) {
			last = m.group(1) + ":" + m.group(2);
		}
		if (last.isEmpty()) {
			Matcher n = Pattern.compile("GEOMETRY\\('?([A-Za-z]+:\\w+)'?\\)").matcher(dataType);
			if (n.find()) {
				last = n.group(1);
			}
		}
		return last;
	}

	/** The existing tables (lower case names as written) of the names. */
	static List<String> existing(GeoDatabase.Connection c, List<String> names) {
		List<String> found = new ArrayList<String>();
		if (!Files.exists(Path.of(c.file))) {
			return found;
		}
		try (Db d = db(c)) {
			GdalDataset db = d.ds();
			List<String> all = new ArrayList<String>();
			for (Object[] r : rows(db, "SELECT table_schema, table_name FROM information_schema.tables WHERE table_catalog = '" + CATALOG + "'")) {
				String schema = String.valueOf(r[0]), table = String.valueOf(r[1]).toLowerCase(Locale.ROOT);
				all.add(schema.equals("main") ? table : schema.toLowerCase(Locale.ROOT) + "." + table);
			}
			for (String n : names) {
				if (all.contains(n.toLowerCase(Locale.ROOT))) {
					found.add(n);
				}
			}
		}
		return found;
	}

	/**
	 * Copies tables or a query into a GeoPackage (the file): through a temporary
	 * GeoParquet file of each (written by DuckDB), filtered by the area.
	 */
	static void extract(GeoDatabase.Connection c, List<String> tables, String sql, String where, double[] area, String areaWkt, Path file, Map<String, Long> counts)
			throws java.io.IOException {
		List<String[]> queries = new ArrayList<String[]>();
		boolean filter = where != null && !where.isBlank();
		if (sql != null && !sql.isBlank()) {
			String s = sql.strip().replaceAll(";\\s*$", "");
			queries.add(new String[] { "query", filter ? "SELECT * FROM (" + s + ") AS q WHERE " + where.trim() : s });
		} else {
			for (String t : tables) {
				queries.add(new String[] { GdalExport.layerName(t.replaceAll("^.*\\.", "")), "SELECT * FROM " + quoted(t) + (filter ? " WHERE " + where.trim() : "") });
			}
		}
		List<Path> temps = new ArrayList<Path>();
		try (Db d = db(c)) {
			GdalDataset db = d.ds();
			boolean first = true;
			for (String[] q : queries) {
				Path parquet = Files.createTempFile(file.getParent(), "duck", ".parquet");
				temps.add(parquet);
				Files.deleteIfExists(parquet);
				exec(db, "COPY (" + q[1] + ") TO " + literal(parquet.toString()) + " (FORMAT parquet)");
				List<String> o = new ArrayList<String>(List.of("-f", "GPKG"));
				if (!first) {
					o.add("-update");
				}
				if (area != null) {
					o.addAll(List.of("-spat", Double.toString(area[0]), Double.toString(area[1]), Double.toString(area[2]), Double.toString(area[3])));
					if (areaWkt != null) {
						o.addAll(List.of("-spat_srs", areaWkt));
					}
				}
				o.addAll(List.of("-nln", q[0]));
				Gdal.vectorTranslate(parquet.toString(), file.toString(), o.toArray(new String[0]));
				first = false;
			}
		} finally {
			for (Path p : temps) {
				Files.deleteIfExists(p);
			}
		}
		try (GdalDataset ds = Gdal.openVector(file.toString())) {
			for (VectorLayer l : ds.layers()) {
				counts.put(l.name(), l.featureCount());
			}
		}
	}

	/**
	 * Writes layers of a vector file into tables: each through a temporary
	 * GeoParquet file (written by GDAL) which DuckDB reads.
	 */
	static void write(GeoDatabase.Connection c, Path source, Map<String, String> layers, GeoDatabase.Mode mode, String srs) throws java.io.IOException {
		Path dir = Files.createTempDirectory("duckwrite");
		try (Db d = db(c)) {
			GdalDataset db = d.ds();
			List<String> present = new ArrayList<String>();
			for (Object[] r : rows(db, "SELECT table_name FROM information_schema.tables WHERE table_catalog = '" + CATALOG + "' AND table_schema = 'main'")) {
				present.add(String.valueOf(r[0]).toLowerCase(Locale.ROOT));
			}
			for (Map.Entry<String, String> e : layers.entrySet()) {
				Path parquet = dir.resolve("layer.parquet");
				Files.deleteIfExists(parquet);
				/* Without the feature ids of the source (appended rows would repeat them) */
				List<String> o = new ArrayList<String>(List.of("-f", "Parquet", "-lco", "WRITE_COVERING_BBOX=NO", "-lco", "FID=", "-nln", "layer"));
				String nlt = GeoDatabase.targetType(source, e.getKey());
				if (nlt != null) {
					o.addAll(List.of("-nlt", nlt));
				}
				if (srs != null && !srs.isBlank()) {
					o.addAll(List.of("-t_srs", srs.trim()));
				}
				o.add(e.getKey());
				Gdal.vectorTranslate(source.toString(), parquet.toString(), o.toArray(new String[0]));
				String table = ident(e.getValue()), read = "SELECT * FROM read_parquet(" + literal(parquet.toString()) + ")";
				boolean exists = present.contains(e.getValue().toLowerCase(Locale.ROOT));
				if (exists && mode == GeoDatabase.Mode.APPEND) {
					exec(db, "INSERT INTO " + table + " BY NAME " + read);
				} else if (exists && mode == GeoDatabase.Mode.CREATE) {
					throw new RuntimeException("The table " + e.getValue() + " exists.");
				} else {
					exec(db, (exists ? "CREATE OR REPLACE TABLE " : "CREATE TABLE ") + table + " AS " + read);
				}
				present.add(e.getValue().toLowerCase(Locale.ROOT));
				Files.deleteIfExists(parquet);
			}
		} finally {
			GeoDatabase.deleteTree(dir);
		}
	}

	/** R and Python code for a query (or all of a table). */
	static String code(GeoDatabase.Connection c, String sql) {
		String file = c.file.replace("\\", "/").replace("\"", "\\\"");
		String q = sql.strip().replace("\\", "\\\\").replace("\"", "\\\"");
		StringBuilder s = new StringBuilder();
		s.append("# R (duckdb): geometries as text with ST_AsText(geom), as sf e.g. with sf::st_as_sf(x, wkt = \"wkt\")\n");
		s.append("library(DBI)\ncon <- dbConnect(duckdb::duckdb(), \"").append(file).append("\")\n");
		s.append("x <- dbGetQuery(con, \"").append(q).append("\")\n");
		s.append("dbDisconnect(con)\n\n");
		s.append("# Python (duckdb): geometries as text with ST_AsText(geom), as GeoDataFrame e.g. with geopandas.GeoSeries.from_wkt\n");
		s.append("import duckdb\ncon = duckdb.connect(\"").append(file).append("\")\n");
		s.append("x = con.sql(\"").append(q).append("\").df()\n");
		s.append("con.close()\n");
		return s.toString();
	}

	/* ######################## WKB ######################## */

	/** The WKT of ISO WKB (null if the bytes are no WKB). */
	static String wkt(byte[] b) {
		if (b == null || b.length < 5 || (b[0] != 0 && b[0] != 1)) {
			return null;
		}
		try {
			StringBuilder s = new StringBuilder();
			int end = geometry(ByteBuffer.wrap(b), s);
			return end == b.length ? s.toString() : null;
		} catch (RuntimeException e) {
			return null;
		}
	}

	private static final String[] NAMES = { null, "POINT", "LINESTRING", "POLYGON", "MULTIPOINT", "MULTILINESTRING", "MULTIPOLYGON", "GEOMETRYCOLLECTION" };

	/* Reads a geometry at the position of the buffer into s; returns the position after it */
	private static int geometry(ByteBuffer buf, StringBuilder s) {
		buf.order(buf.get() == 1 ? ByteOrder.LITTLE_ENDIAN : ByteOrder.BIG_ENDIAN);
		int code = buf.getInt();
		int base = code % 1000, dim = code / 1000;
		if (base < 1 || base > 7 || dim > 3) {
			throw new IllegalArgumentException();
		}
		int n = dim == 0 ? 2 : dim == 3 ? 4 : 3;
		s.append(NAMES[base]).append(dim == 1 ? " Z" : dim == 2 ? " M" : dim == 3 ? " ZM" : "");
		switch (base) {
			case 1 -> {
				double[] p = new double[n];
				boolean empty = true;
				for (int i = 0; i < n; i++) {
					p[i] = buf.getDouble();
					empty &= Double.isNaN(p[i]);
				}
				if (empty) {
					s.append(" EMPTY");
				} else {
					s.append(" (");
					coords(p, s);
					s.append(')');
				}
			}
			case 2 -> points(buf, n, s);
			case 3 -> rings(buf, n, s);
			default -> {
				int parts = buf.getInt();
				if (parts == 0) {
					s.append(" EMPTY");
					break;
				}
				s.append(" (");
				for (int i = 0; i < parts; i++) {
					s.append(i > 0 ? ", " : "");
					StringBuilder part = new StringBuilder();
					ByteOrder order = buf.order();
					geometry(buf, part);
					buf.order(order);
					/* MULTIPOINT ((1 2), ...): the parts without their type names */
					s.append(base == 7 ? part : part.substring(part.indexOf(" (") >= 0 ? part.indexOf(" (") + 1 : part.length()));
				}
				s.append(')');
			}
		}
		return buf.position();
	}

	private static void points(ByteBuffer buf, int n, StringBuilder s) {
		int count = buf.getInt();
		if (count == 0) {
			s.append(" EMPTY");
			return;
		}
		s.append(" (");
		for (int i = 0; i < count; i++) {
			double[] p = new double[n];
			for (int j = 0; j < n; j++) {
				p[j] = buf.getDouble();
			}
			s.append(i > 0 ? ", " : "");
			coords(p, s);
		}
		s.append(')');
	}

	private static void rings(ByteBuffer buf, int n, StringBuilder s) {
		int count = buf.getInt();
		if (count == 0) {
			s.append(" EMPTY");
			return;
		}
		s.append(" (");
		for (int i = 0; i < count; i++) {
			s.append(i > 0 ? ", " : "");
			StringBuilder r = new StringBuilder();
			points(buf, n, r);
			s.append(r.toString().trim());
		}
		s.append(')');
	}

	private static void coords(double[] p, StringBuilder s) {
		for (int i = 0; i < p.length; i++) {
			s.append(i > 0 ? " " : "");
			double v = p[i];
			s.append(v == Math.rint(v) && Math.abs(v) < 1e15 ? String.valueOf((long) v) : String.valueOf(v));
		}
	}
}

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

import java.lang.reflect.InvocationTargetException;
import java.net.URLDecoder;
import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

import org.eclipse.core.runtime.Platform;
import org.eclipse.jface.dialogs.Dialog;
import org.eclipse.jface.dialogs.IDialogConstants;
import org.eclipse.jface.preference.IPreferenceStore;
import org.eclipse.jface.window.Window;
import org.eclipse.swt.SWT;
import org.eclipse.swt.custom.BusyIndicator;
import org.eclipse.swt.layout.GridData;
import org.eclipse.swt.layout.GridLayout;
import org.eclipse.swt.widgets.Button;
import org.eclipse.swt.widgets.Combo;
import org.eclipse.swt.widgets.Composite;
import org.eclipse.swt.widgets.Control;
import org.eclipse.swt.widgets.Display;
import org.eclipse.swt.widgets.FileDialog;
import org.eclipse.swt.widgets.Label;
import org.eclipse.swt.widgets.Shell;
import org.eclipse.swt.widgets.Spinner;
import org.eclipse.swt.widgets.Table;
import org.eclipse.swt.widgets.TableColumn;
import org.eclipse.swt.widgets.TableItem;
import org.eclipse.swt.widgets.Text;
import org.osgi.framework.Bundle;

import com.eco.bio7.gdal.Gdal;
import com.eco.bio7.gdal.GdalDataset;
import com.eco.bio7.gdal.GdalDriver;
import com.eco.bio7.gdal.SpatialReference;
import com.eco.bio7.gdal.VectorLayer;
import com.eco.bio7.gdal.ui.GdalActivation;

import ij.ImagePlus;
import ij.WindowManager;
import ij.gui.Roi;

/**
 * Vector layers from and to databases with the drivers of GDAL: PostGIS
 * (PostgreSQL), SpatiaLite and GeoPackage files.
 * <p>
 * Loading copies the chosen tables (or the result of an SQL query, optionally
 * filtered by the area of the current image and a WHERE clause) into a
 * temporary GeoPackage, which opens as map or as ROIs like a vector file. A
 * raster (PostGIS raster, tiles of a GeoPackage) is copied into a temporary
 * GeoTIFF (optionally only the area of the image) and opens as image.
 * Saving writes the ROIs, the layer being digitized or a vector file to a
 * temporary GeoPackage (with the export of the ROIs) and copies its layers into
 * tables of the database (new, overwritten or appended).
 * <p>
 * The connections are saved in the preferences without the passwords. A
 * password is kept in the Eclipse secure storage (if wanted), else for the
 * session. Messages never show a password.
 */
public final class GeoDatabase {

	static final String TITLE_LOAD = "Load from a Database", TITLE_SAVE = "Save to a Database", TITLE_CONNECTIONS = "Database Connections";

	/* The preferences (the connections without passwords, the last choices) */
	private static final String PREF_CONNECTIONS = "GEO_DATABASE_CONNECTIONS", PREF_LAST = "GEO_DATABASE_LAST", PREF_OPEN_AS = "GEO_DATABASE_OPEN_AS",
			PREF_MODE = "GEO_DATABASE_MODE";
	/* The node of the passwords in the secure storage */
	private static final String SECURE_NODE = "/com.eco.bio7/geo/databases/", SECURE_KEY = "password";
	private static final String[] SSL_MODES = { "prefer", "disable", "allow", "require", "verify-ca", "verify-full" };

	/* The passwords of this session (not saved in the secure storage), by connection name */
	private static final Map<String, String> SESSION = new ConcurrentHashMap<String, String>();
	/* The folder of the loaded tables (deleted at the end of the session) */
	private static Path tempDir;

	/**
	 * The kinds of databases (the label and the GDAL driver). A File Geodatabase
	 * has vectors only (GDAL doesn't write its rasters), queries in the SQLite
	 * dialect of GDAL and the commands of the SQL of GDAL (no UPDATE, DELETE or
	 * transactions). DuckDB through the ADBC driver of GDAL and the DuckDB
	 * library ({@link GeoDatabaseDuck}).
	 */
	enum Type {
		POSTGIS("PostGIS (PostgreSQL server)", "PostgreSQL"), SPATIALITE("SpatiaLite (SQLite file)", "SQLite"), GEOPACKAGE("GeoPackage (file)", "GPKG"),
		FILEGDB("Esri File Geodatabase (.gdb folder)", "OpenFileGDB"), DUCKDB("DuckDB (database file, with the DuckDB library)", "ADBC");

		final String label, driver;

		Type(String label, String driver) {
			this.label = label;
			this.driver = driver;
		}
	}

	/** How existing tables are written. */
	enum Mode {
		CREATE("Stop if a table exists"), OVERWRITE("Overwrite the table"), APPEND("Append to the table");

		final String label;

		Mode(String label) {
			this.label = label;
		}
	}

	/** A connection (without the password). */
	static final class Connection {
		String name = "", host = "localhost", database = "", user = "", schema = "", ssl = SSL_MODES[0], file = "";
		int port = 5432;
		Type type = Type.POSTGIS;
		boolean savePassword;
		/* The name under which the password is stored (renamed connections) */
		String storedName;

		Connection copy() {
			Connection c = new Connection();
			c.name = name;
			c.host = host;
			c.database = database;
			c.user = user;
			c.schema = schema;
			c.ssl = ssl;
			c.file = file;
			c.port = port;
			c.type = type;
			c.savePassword = savePassword;
			c.storedName = storedName;
			return c;
		}

		boolean isFile() {
			return type != Type.POSTGIS;
		}

		/** The database without password (for messages). */
		String describe() {
			if (isFile()) {
				return file.isBlank() ? "(no file)" : Path.of(file).getFileName().toString();
			}
			return (user.isBlank() ? "" : user + "@") + host + ":" + port + "/" + database + (schema.isBlank() ? "" : " (" + schema + ")");
		}
	}

	/**
	 * A table of a database: vectors, or a raster (the schema, table and column
	 * of the raster; null for vectors).
	 */
	record TableInfo(String name, String geometry, String srs, long count, String rasterSchema, String rasterTable, String rasterColumn) {

		TableInfo(String name, String geometry, String srs, long count) {
			this(name, geometry, srs, count, null, null, null);
		}

		boolean isRaster() {
			return rasterTable != null;
		}
	}

	private GeoDatabase() {
	}

	/* ######################## Connections ######################## */

	static IPreferenceStore store() {
		return com.eco.bio7.Bio7Plugin.getDefault().getPreferenceStore();
	}

	/** The saved connections. */
	static List<Connection> connections() {
		List<Connection> list = new ArrayList<Connection>();
		for (String line : store().getString(PREF_CONNECTIONS).split("\n")) {
			if (line.isBlank()) {
				continue;
			}
			String[] f = line.split("\t", -1);
			if (f.length < 10) {
				continue;
			}
			Connection c = new Connection();
			c.name = dec(f[0]);
			try {
				c.type = Type.valueOf(dec(f[1]));
			} catch (IllegalArgumentException e) {
				continue;
			}
			c.host = dec(f[2]);
			try {
				c.port = Integer.parseInt(dec(f[3]));
			} catch (NumberFormatException e) {
				c.port = 5432;
			}
			c.database = dec(f[4]);
			c.user = dec(f[5]);
			c.schema = dec(f[6]);
			c.ssl = dec(f[7]);
			c.file = dec(f[8]);
			c.savePassword = "true".equals(dec(f[9]));
			c.storedName = c.name;
			list.add(c);
		}
		return list;
	}

	private static void saveConnections(List<Connection> list) {
		StringBuilder s = new StringBuilder();
		for (Connection c : list) {
			String[] f = { c.name, c.type.name(), c.host, String.valueOf(c.port), c.database, c.user, c.schema, c.ssl, c.file, String.valueOf(c.savePassword) };
			for (int i = 0; i < f.length; i++) {
				s.append(i > 0 ? "\t" : "").append(enc(f[i]));
			}
			s.append('\n');
			c.storedName = c.name;
		}
		store().setValue(PREF_CONNECTIONS, s.toString());
		flush();
	}

	private static void flush() {
		if (store() instanceof org.eclipse.jface.preference.IPersistentPreferenceStore p) {
			try {
				p.save();
			} catch (java.io.IOException e) {
				/* Saved at shutdown */
			}
		}
	}

	static String enc(String s) {
		return URLEncoder.encode(s == null ? "" : s, StandardCharsets.UTF_8);
	}

	static String dec(String s) {
		return URLDecoder.decode(s, StandardCharsets.UTF_8);
	}

	private static Connection find(List<Connection> list, String name) {
		for (Connection c : list) {
			if (c.name.equals(name)) {
				return c;
			}
		}
		return null;
	}

	/* ######################## Passwords ######################## */

	/*
	 * The secure storage of Eclipse (by reflection: the bundle is part of the
	 * platform, not a dependency of this plug-in). Null if it can't be used.
	 */
	private static Object secureNode(String name) {
		try {
			Bundle b = Platform.getBundle("org.eclipse.equinox.security");
			if (b == null) {
				return null;
			}
			Class<?> factory = b.loadClass("org.eclipse.equinox.security.storage.SecurePreferencesFactory");
			Class<?> prefs = secureClass();
			Object root = factory.getMethod("getDefault").invoke(null);
			return root == null ? null : prefs.getMethod("node", String.class).invoke(root, SECURE_NODE + enc(name).replace('.', '%'));
		} catch (ReflectiveOperationException | RuntimeException | LinkageError e) {
			return null;
		}
	}

	private static Class<?> secureClass() throws ClassNotFoundException {
		return Platform.getBundle("org.eclipse.equinox.security").loadClass("org.eclipse.equinox.security.storage.ISecurePreferences");
	}

	private static String securePassword(String name) {
		Object node = secureNode(name);
		if (node == null) {
			return null;
		}
		try {
			return (String) secureClass().getMethod("get", String.class, String.class).invoke(node, SECURE_KEY, null);
		} catch (InvocationTargetException e) {
			/* E.g., the master password was not given */
			return null;
		} catch (ReflectiveOperationException | RuntimeException | LinkageError e) {
			return null;
		}
	}

	/* Saves (password not null) or removes a password; false if the secure storage failed */
	private static boolean setSecurePassword(String name, String password) {
		Object node = secureNode(name);
		if (node == null) {
			return password == null;
		}
		try {
			Class<?> prefs = secureClass();
			if (password == null) {
				prefs.getMethod("removeNode").invoke(node);
			} else {
				prefs.getMethod("put", String.class, String.class, boolean.class).invoke(node, SECURE_KEY, password, true);
			}
			Object root = Platform.getBundle("org.eclipse.equinox.security").loadClass("org.eclipse.equinox.security.storage.SecurePreferencesFactory")
					.getMethod("getDefault").invoke(null);
			prefs.getMethod("flush").invoke(root);
			return true;
		} catch (ReflectiveOperationException | RuntimeException | LinkageError e) {
			return false;
		}
	}

	/* The known password of a connection (session or secure storage), null if unknown */
	private static String knownPassword(Connection c) {
		String p = SESSION.get(c.name);
		if (p == null && c.savePassword) {
			p = securePassword(c.name);
			if (p != null) {
				SESSION.put(c.name, p);
			}
		}
		return p;
	}

	/**
	 * The password of a PostGIS connection (UI thread): known, else asked (empty:
	 * the password file of PostgreSQL or no password). Null if cancelled; "" for
	 * files.
	 */
	static String password(Shell shell, Connection c) {
		if (c.isFile()) {
			return "";
		}
		String p = knownPassword(c);
		if (p != null) {
			return p;
		}
		PasswordDialog d = new PasswordDialog(shell, c);
		if (d.open() != Window.OK) {
			return null;
		}
		SESSION.put(c.name, d.password);
		if (d.save) {
			List<Connection> list = connections();
			Connection saved = find(list, c.name);
			if (setSecurePassword(c.name, d.password) && saved != null) {
				saved.savePassword = true;
				c.savePassword = true;
				saveConnections(list);
			}
		}
		return d.password;
	}

	/* ######################## GDAL ######################## */

	/** The GDAL name of the database: a file or a PostgreSQL connection string (with the password). */
	static String gdalName(Connection c, String password) {
		return gdalName(c, password, true);
	}

	/* schemas: with the schemas of the vector driver (not known by the raster driver) */
	private static String gdalName(Connection c, String password, boolean schemas) {
		if (c.isFile()) {
			return c.file;
		}
		StringBuilder s = new StringBuilder("PG:");
		kv(s, "host", c.host);
		kv(s, "port", String.valueOf(c.port));
		kv(s, "dbname", c.database);
		kv(s, "user", c.user);
		kv(s, "password", password);
		kv(s, "sslmode", c.ssl);
		/* Not forever with an unreachable server */
		kv(s, "connect_timeout", "15");
		if (schemas && !c.schema.isBlank()) {
			/* GDAL reads the schemas without quotes (checked: names, commas) */
			s.append("schemas=").append(c.schema.trim()).append(' ');
		}
		return s.toString().trim();
	}

	private static void kv(StringBuilder s, String key, String value) {
		if (value == null || value.isBlank()) {
			return;
		}
		s.append(key).append("='").append(value.replace("\\", "\\\\").replace("'", "\\'")).append("' ");
	}

	/** A text (e.g., a message of GDAL) without passwords. */
	static String mask(String text, String password) {
		if (text == null) {
			return null;
		}
		String t = text.replaceAll("password='(?:\\\\.|[^'\\\\])*'", "password=***").replaceAll("password=[^\\s']+", "password=***");
		if (password != null && password.length() >= 3) {
			t = t.replace(password, "***");
		}
		return t;
	}

	static RuntimeException masked(Throwable e, String password) {
		String m = e.getMessage() == null ? e.toString() : e.getMessage();
		return new RuntimeException(mask(m, password));
	}

	/** An error if the driver of the database is missing in the loaded GDAL (null: available). */
	static String missingDriver(Connection c) {
		for (GdalDriver d : Gdal.drivers()) {
			if (d.shortName().equalsIgnoreCase(c.type.driver) && d.vector()) {
				return c.type == Type.DUCKDB ? GeoDatabaseDuck.missingLibrary() : null;
			}
		}
		return "The GDAL library (" + Gdal.version() + ") has no " + c.type.driver + " driver for " + c.type.label
				+ ".\nChoose a GDAL with this driver in the GDAL preferences (e.g., of Homebrew, OSGeo4W or conda-forge).";
	}

	/** Checks a connection (UI-free); an error message, else null. */
	static String check(Connection c) {
		if (c.name.isBlank()) {
			return "The connection has no name.";
		}
		if (c.isFile()) {
			return c.file.isBlank() ? "Choose the file of " + c.name + "." : null;
		}
		if (c.host.isBlank() || c.database.isBlank()) {
			return "Enter the host and the database of " + c.name + ".";
		}
		if (!c.schema.isBlank() && !c.schema.trim().matches("[A-Za-z_][A-Za-z0-9_$]*(,[A-Za-z_][A-Za-z0-9_$]*)*")) {
			return "The schema of " + c.name + " must be a plain name (letters, digits, _; several separated by commas).";
		}
		return null;
	}

	/* The database for reading: a GeoPackage also with only rasters (not a vector dataset then) */
	private static GdalDataset openDatabase(Connection c, String password) {
		return c.type == Type.GEOPACKAGE ? Gdal.open(c.file) : Gdal.openVector(gdalName(c, password));
	}

	/** The tables with geometries of a database (the styles table of QGIS is left out). */
	static List<TableInfo> tables(Connection c, String password) {
		List<TableInfo> out = new ArrayList<TableInfo>();
		if (c.type == Type.DUCKDB) {
			try {
				out.addAll(GeoDatabaseDuck.tables(c));
			} catch (RuntimeException | LinkageError e) {
				throw masked(e, password);
			}
			out.sort(Comparator.comparing(t -> t.name().toLowerCase(Locale.ROOT)));
			return out;
		}
		try (GdalDataset ds = openDatabase(c, password)) {
			for (VectorLayer l : ds.layers()) {
				int g = l.geometryType();
				if (g == 100 || GeoLayerStyle.isStylesTable(l.name())) {
					/* wkbNone: a table without geometries */
					continue;
				}
				String srs = "";
				try (SpatialReference r = l.spatialReference()) {
					if (r != null) {
						srs = r.authority() != null && !r.authority().isBlank() ? r.authority() : r.name();
					}
				}
				/* A count of a large PostGIS table is a full scan */
				long n = c.isFile() ? l.featureCount() : -1;
				out.add(new TableInfo(l.name(), geometryLabel(g), srs == null ? "" : srs, n));
			}
			rasters(c, ds, out);
		} catch (RuntimeException | LinkageError e) {
			throw masked(e, password);
		}
		out.sort(Comparator.comparing(t -> t.name().toLowerCase(Locale.ROOT)));
		return out;
	}

	/* The raster tables: of PostGIS (raster_columns, the extension postgis_raster) and the tiles of a GeoPackage */
	private static void rasters(Connection c, GdalDataset ds, List<TableInfo> out) {
		String sql;
		if (c.type == Type.POSTGIS) {
			/* Not the overview tables (used by GDAL when a raster is read at a lower resolution) */
			String where = " WHERE NOT EXISTS (SELECT 1 FROM raster_overviews o WHERE o.o_table_schema = rc.r_table_schema AND o.o_table_name = rc.r_table_name)";
			if (!c.schema.isBlank()) {
				where += " AND rc.r_table_schema IN ('" + String.join("','", c.schema.trim().split(",")) + "')";
			}
			sql = "SELECT rc.r_table_schema, rc.r_table_name, rc.r_raster_column, rc.srid, rc.num_bands, rc.scale_x FROM raster_columns rc" + where;
		} else if (c.type == Type.GEOPACKAGE) {
			sql = "SELECT '' AS s, table_name, '' AS col, srs_id, NULL AS bands, NULL AS scale FROM gpkg_contents WHERE data_type IN ('tiles', '2d-gridded-coverage')";
		} else {
			return;
		}
		try (VectorLayer r = ds.executeSql(sql)) {
			if (r == null) {
				return;
			}
			for (com.eco.bio7.gdal.Feature f : r.features()) {
				List<Object> v = new ArrayList<Object>(f.attributes().values());
				String schema = text(v.get(0)), table = text(v.get(1)), column = text(v.get(2));
				if (table.isEmpty()) {
					continue;
				}
				String name = schema.isEmpty() || schema.equals("public") ? table : schema + "." + table;
				String bands = v.get(4) instanceof Number b ? b.intValue() + (b.intValue() == 1 ? " band" : " bands") : null;
				String scale = v.get(5) instanceof Number p ? "pixel " + trim(Math.abs(p.doubleValue())) : null;
				String label = "Raster" + (bands != null ? ", " + bands : "") + (scale != null ? ", " + scale : "");
				String srs = v.get(3) instanceof Number id && id.intValue() > 0 ? "EPSG:" + id.intValue() : "";
				out.add(new TableInfo(name, label, srs, -1, schema, table, column));
			}
		} catch (RuntimeException e) {
			/* No rasters (e.g., PostGIS without the raster extension) */
		}
	}

	private static String text(Object o) {
		return o == null ? "" : o.toString();
	}

	private static String trim(double v) {
		return v == Math.rint(v) ? String.valueOf((long) v) : String.valueOf(v);
	}

	/** The GDAL name of a raster table (with the password). */
	static String rasterName(Connection c, String password, TableInfo t, String where) {
		return rasterName(c, password, null, t, where);
	}

	/*
	 * passfile: a password file of PostgreSQL instead of the password (the raster
	 * driver splits a password with spaces or quotes)
	 */
	private static String rasterName(Connection c, String password, Path passfile, TableInfo t, String where) {
		if (c.type == Type.GEOPACKAGE) {
			return "GPKG:" + c.file + ":" + t.rasterTable();
		}
		StringBuilder s = new StringBuilder(gdalName(c, passfile != null ? null : password, false)).append(' ');
		if (passfile != null) {
			kv(s, "passfile", passfile.toString());
		}
		kv(s, "schema", t.rasterSchema());
		kv(s, "table", t.rasterTable());
		kv(s, "column", t.rasterColumn());
		if (where != null && !where.isBlank()) {
			kv(s, "where", where.trim());
		}
		/* One raster of all tiles of the table */
		s.append("mode=2");
		return s.toString();
	}

	/* A raster larger than this (pixels x bands) is copied only after a question */
	static final double LARGE_RASTER = 5e8;

	/**
	 * Copies a raster table (optionally only an area and the tiles of a filter)
	 * into a temporary GeoTIFF.
	 *
	 * @param confirm asked with the size (width, height, bands) of a large raster; false: cancelled (null result)
	 */
	static Path extractRaster(Connection c, String password, TableInfo t, String where, double[] area, String areaWkt,
			java.util.function.Predicate<int[]> confirm) throws java.io.IOException {
		Path file = null;
		Path passfile = passfile(c, password);
		GdalDataset opened;
		try {
			opened = Gdal.openRaster(rasterName(c, password, passfile, t, where));
		} catch (RuntimeException | LinkageError e) {
			throw masked(e, password);
		} finally {
			/* Read when connecting */
			if (passfile != null) {
				Files.deleteIfExists(passfile);
			}
		}
		try (GdalDataset src = opened) {
			int[] size = { src.width(), src.height(), src.bandCount() };
			if (area == null && (double) size[0] * size[1] * size[2] > LARGE_RASTER && !confirm.test(size)) {
				return null;
			}
			/* The pixels of the area (null: all) */
			int[] window = null;
			if (area != null) {
				window = window(src, area, areaWkt);
				if (window == null) {
					throw new RuntimeException("The area of the image doesn't overlap the raster " + t.name() + ".");
				}
				if (window[0] == 0 && window[1] == 0 && window[2] == size[0] && window[3] == size[1]) {
					window = null;
				}
			}
			file = uniqueTemp(GdalExport.layerName(t.rasterTable()), ".tif");
			List<String> o = new ArrayList<String>(List.of("-of", "GTiff", "-co", "TILED=YES", "-co", "COMPRESS=DEFLATE", "-co", "BIGTIFF=IF_SAFER"));
			if (window != null) {
				o.addAll(List.of("-srcwin", String.valueOf(window[0]), String.valueOf(window[1]), String.valueOf(window[2]), String.valueOf(window[3])));
			}
			/*
			 * All of a PostGIS raster with gdalwarp (the same grid): the driver of GDAL
			 * (3.13) reads zeros for a request of the whole raster of a table with
			 * raster constraints (one block of the size of the raster), the warp reads
			 * it in parts
			 */
			boolean warp = window == null && c.type == Type.POSTGIS;
			try (GdalDataset out = warp ? Gdal.warp(src, file.toString(), o.toArray(new String[0])) : Gdal.translate(src, file.toString(), o.toArray(new String[0]))) {
				out.flush();
			}
			return file;
		} catch (RuntimeException | LinkageError e) {
			if (file != null) {
				Files.deleteIfExists(file);
			}
			throw masked(e, password);
		}
	}

	/*
	 * A temporary password file of PostgreSQL (only readable by the user) for a
	 * connection with a password; null without password or if the path has
	 * spaces (then the password is in the connection string).
	 */
	private static Path passfile(Connection c, String password) throws java.io.IOException {
		if (c.type != Type.POSTGIS || password == null || password.isEmpty()) {
			return null;
		}
		Path f;
		try {
			f = Files.createTempFile("pgpass", ".conf", java.nio.file.attribute.PosixFilePermissions
					.asFileAttribute(java.nio.file.attribute.PosixFilePermissions.fromString("rw-------")));
		} catch (UnsupportedOperationException e) {
			/* Windows: libpq doesn't check the permissions */
			f = Files.createTempFile("pgpass", ".conf");
		}
		if (f.toString().matches(".*[\\s'\"].*")) {
			Files.deleteIfExists(f);
			return null;
		}
		String line = pgpass(c.host) + ":" + c.port + ":" + pgpass(c.database) + ":" + pgpass(c.user) + ":" + pgpass(password) + "\n";
		Files.writeString(f, line, StandardCharsets.UTF_8);
		return f;
	}

	private static String pgpass(String s) {
		return s.replace("\\", "\\\\").replace(":", "\\:");
	}

	/*
	 * The pixel window {x, y, width, height} of the raster which covers the area
	 * (in the coordinate system areaWkt); null if it doesn't overlap the raster.
	 * All pixels without georeferencing.
	 */
	private static int[] window(GdalDataset src, double[] area, String areaWkt) {
		int w = src.width(), h = src.height();
		if (src.geoTransform() == null) {
			return new int[] { 0, 0, w, h };
		}
		double[] a = area(src, area, areaWkt);
		double minC = Double.POSITIVE_INFINITY, minR = Double.POSITIVE_INFINITY, maxC = Double.NEGATIVE_INFINITY, maxR = Double.NEGATIVE_INFINITY;
		for (double[] p : new double[][] { { a[0], a[1] }, { a[2], a[1] }, { a[0], a[3] }, { a[2], a[3] } }) {
			double[] cr = src.worldToPixel(p[0], p[1]);
			minC = Math.min(minC, cr[0]);
			maxC = Math.max(maxC, cr[0]);
			minR = Math.min(minR, cr[1]);
			maxR = Math.max(maxR, cr[1]);
		}
		/* Pixels partly in the area are included (a tolerance for rounding) */
		int x0 = (int) Math.max(0, Math.floor(minC + 1e-6)), y0 = (int) Math.max(0, Math.floor(minR + 1e-6));
		int x1 = (int) Math.min(w, Math.ceil(maxC - 1e-6)), y1 = (int) Math.min(h, Math.ceil(maxR - 1e-6));
		return x1 <= x0 || y1 <= y0 ? null : new int[] { x0, y0, x1 - x0, y1 - y0 };
	}

	/* The area in the coordinate system of the raster (the bounding box of the transformed corners and edge middles) */
	private static double[] area(GdalDataset src, double[] area, String areaWkt) {
		double[] a = area;
		if (areaWkt != null) {
			try (SpatialReference from = SpatialReference.fromUserInput(areaWkt); SpatialReference to = src.spatialReference()) {
				if (to != null) {
					try (com.eco.bio7.gdal.CoordinateTransform ct = from.transformTo(to)) {
						/* The corners and the middle of the edges */
						double[] xs = { area[0], area[2], area[0], area[2], (area[0] + area[2]) / 2, (area[0] + area[2]) / 2, area[0], area[2] };
						double[] ys = { area[1], area[1], area[3], area[3], area[1], area[3], (area[1] + area[3]) / 2, (area[1] + area[3]) / 2 };
						ct.transform(xs, ys);
						a = new double[] { java.util.Arrays.stream(xs).min().getAsDouble(), java.util.Arrays.stream(ys).min().getAsDouble(),
								java.util.Arrays.stream(xs).max().getAsDouble(), java.util.Arrays.stream(ys).max().getAsDouble() };
					}
				}
			} catch (RuntimeException e) {
				/* Unknown: the area as it is */
			}
		}
		return a;
	}

	static String geometryLabel(int code) {
		int base = code & 0x7fffffff;
		boolean z = (code & 0x80000000) != 0 || base >= 1000;
		base %= 1000;
		String[] names = { "Geometry", "Point", "LineString", "Polygon", "MultiPoint", "MultiLineString", "MultiPolygon", "GeometryCollection" };
		return (base < names.length ? names[base] : "Geometry " + base) + (z ? " Z" : "");
	}

	/**
	 * Copies tables (or the result of an SQL query) into a temporary GeoPackage.
	 *
	 * @param area   {minX, minY, maxX, maxY} in the coordinate system areaWkt (null: all)
	 * @param where  a filter of the features (null or blank: all)
	 * @return the GeoPackage and the number of features of its layers
	 */
	static Path extract(Connection c, String password, List<String> tables, String sql, String where, double[] area, String areaWkt, Map<String, Long> counts)
			throws java.io.IOException {
		String base = sql != null && !sql.isBlank() ? "query" : tables.size() == 1 ? tables.get(0) : "tables";
		Path file = uniqueTemp(GdalExport.layerName(base.replaceAll("^.*\\.", "")));
		List<String> o = new ArrayList<String>(List.of("-f", "GPKG"));
		if (area != null) {
			o.addAll(List.of("-spat", num(area[0]), num(area[1]), num(area[2]), num(area[3])));
			if (areaWkt != null) {
				o.addAll(List.of("-spat_srs", areaWkt));
			}
		}
		if (where != null && !where.isBlank()) {
			o.addAll(List.of("-where", where.trim()));
		}
		if (sql != null && !sql.isBlank()) {
			o.addAll(List.of("-sql", sql.trim(), "-nln", "query"));
			if (c.type == Type.FILEGDB) {
				/* The SQL of GDAL has no GROUP BY: the SQLite dialect (on any data) */
				o.addAll(List.of("-dialect", "SQLITE"));
			}
		} else {
			/* The layers (positional arguments of ogr2ogr) */
			o.addAll(tables);
		}
		if (c.type == Type.DUCKDB) {
			try {
				GeoDatabaseDuck.extract(c, tables, sql, where, area, areaWkt, file, counts);
			} catch (RuntimeException | LinkageError e) {
				Files.deleteIfExists(file);
				throw masked(e, password);
			}
			return file;
		}
		try {
			Gdal.vectorTranslate(gdalName(c, password), file.toString(), o.toArray(new String[0]));
			try (GdalDataset ds = Gdal.openVector(file.toString())) {
				for (VectorLayer l : ds.layers()) {
					counts.put(l.name(), l.featureCount());
				}
			}
		} catch (RuntimeException | LinkageError e) {
			Files.deleteIfExists(file);
			throw masked(e, password);
		}
		return file;
	}

	private static String num(double v) {
		return Double.toString(v);
	}

	/* A new file in the temporary folder of the session */
	private static Path uniqueTemp(String name) throws java.io.IOException {
		return uniqueTemp(name, ".gpkg");
	}

	private static synchronized Path uniqueTemp(String name, String extension) throws java.io.IOException {
		if (tempDir == null || !Files.isDirectory(tempDir)) {
			tempDir = Files.createTempDirectory("geodb");
			Path dir = tempDir;
			Runtime.getRuntime().addShutdownHook(new Thread(() -> deleteTree(dir)));
		}
		Path f = tempDir.resolve(name + extension);
		for (int i = 2; Files.exists(f); i++) {
			f = tempDir.resolve(name + "_" + i + extension);
		}
		return f;
	}

	static void deleteTree(Path dir) {
		try (var s = Files.walk(dir)) {
			s.sorted(Comparator.reverseOrder()).forEach(p -> p.toFile().delete());
		} catch (java.io.IOException | RuntimeException e) {
			/* The system removes temporary files */
		}
	}

	/** A table name for the database (lower case letters, digits and _, starting with a letter). */
	static String tableName(String s) {
		/* Letters with accents without them (e.g., Ä: A), ß: ss */
		String plain = s == null ? "" : java.text.Normalizer.normalize(s.trim().replace("ß", "ss"), java.text.Normalizer.Form.NFD).replaceAll("\\p{M}+", "");
		String n = plain.toLowerCase(Locale.ROOT).replaceAll("[^a-z0-9_]+", "_").replaceAll("^_+|_+$", "");
		if (n.isEmpty()) {
			return "layer";
		}
		return Character.isLetter(n.charAt(0)) ? n : "t_" + n;
	}

	/** The existing tables (lower case) which are written by the names (empty if the database doesn't exist yet). */
	static List<String> existing(Connection c, String password, List<String> names) {
		List<String> found = new ArrayList<String>();
		if (c.isFile() && !Files.exists(Path.of(c.file))) {
			return found;
		}
		if (c.type == Type.DUCKDB) {
			try {
				return GeoDatabaseDuck.existing(c, names);
			} catch (RuntimeException | LinkageError e) {
				throw masked(e, password);
			}
		}
		try (GdalDataset ds = openDatabase(c, password)) {
			List<String> all = new ArrayList<String>();
			for (VectorLayer l : ds.layers()) {
				all.add(l.name().toLowerCase(Locale.ROOT));
			}
			for (String n : names) {
				String low = n.toLowerCase(Locale.ROOT);
				String schema = c.isFile() || c.schema.isBlank() ? null : c.schema.split(",")[0].trim().toLowerCase(Locale.ROOT);
				if (all.contains(low) || (schema != null && all.contains(schema + "." + low))) {
					found.add(n);
				}
			}
		} catch (RuntimeException | LinkageError e) {
			throw masked(e, password);
		}
		return found;
	}

	/**
	 * Copies layers of a vector file into tables of the database.
	 *
	 * @param layers the layers of the source and the names of their tables
	 * @param srs    the coordinate system of the tables (blank: of the data)
	 */
	static void write(Connection c, String password, Path source, Map<String, String> layers, Mode mode, String srs) {
		if (c.type == Type.DUCKDB) {
			try {
				GeoDatabaseDuck.write(c, source, layers, mode, srs);
			} catch (java.io.IOException | RuntimeException | LinkageError e) {
				throw masked(e, password);
			}
			return;
		}
		String dest = gdalName(c, password);
		boolean exists = !c.isFile() || Files.exists(Path.of(c.file));
		try {
			for (Map.Entry<String, String> e : layers.entrySet()) {
				List<String> o = new ArrayList<String>();
				if (exists) {
					o.add("-update");
					if (mode == Mode.OVERWRITE) {
						o.add("-overwrite");
					} else if (mode == Mode.APPEND) {
						o.add("-append");
					}
				} else {
					o.addAll(List.of("-f", c.type.driver));
					if (c.type == Type.SPATIALITE) {
						o.addAll(List.of("-dsco", "SPATIALITE=YES"));
					}
				}
				o.addAll(List.of("-nln", e.getValue()));
				/* Polygons and multipolygons (lines) in one table: multi; a layer of mixed types gets the type of its features */
				String nlt = targetType(source, e.getKey());
				if (nlt != null) {
					o.addAll(List.of("-nlt", nlt));
				}
				if (c.type == Type.POSTGIS) {
					o.addAll(List.of("-lco", "GEOMETRY_NAME=geom", "-lco", "FID=fid"));
				}
				if (srs != null && !srs.isBlank()) {
					o.addAll(List.of("-t_srs", srs.trim()));
				}
				o.add(e.getKey());
				Gdal.vectorTranslate(source.toString(), dest, o.toArray(new String[0]));
				exists = true;
			}
		} catch (RuntimeException | LinkageError e) {
			throw masked(e, password);
		}
	}

	/* The features read to find the type of a layer without a declared type */
	private static final int TYPE_SCAN = 200000;

	/*
	 * The geometry type of the table (-nlt of ogr2ogr): multi for lines and
	 * polygons. A layer with the type Geometry (e.g., polygons and multipolygons
	 * of a GeoJSON file): the type of its features if they are of one kind. Null:
	 * as the layer.
	 */
	static String targetType(Path file, String layer) {
		try (GdalDataset ds = Gdal.openVector(file.toString())) {
			for (VectorLayer l : ds.layers()) {
				if (!l.name().equals(layer)) {
					continue;
				}
				int code = l.geometryType() & 0x7fffffff;
				boolean z = code >= 1000 || (l.geometryType() & 0x80000000) != 0;
				int base = code % 1000;
				if (base == 2 || base == 3 || base == 5 || base == 6) {
					return "PROMOTE_TO_MULTI";
				}
				if (base != 0 || l.featureCount() > TYPE_SCAN) {
					return null;
				}
				/* The kinds of the features: 1 points, 2 lines, 3 polygons */
				java.util.Set<Integer> kinds = new java.util.HashSet<Integer>();
				boolean[] multi = { false }, hasZ = { z };
				l.forEach(f -> {
					String w = f.wkt();
					if (w == null || w.isBlank()) {
						return;
					}
					String t = w.trim().toUpperCase(Locale.ROOT);
					multi[0] |= t.startsWith("MULTI");
					hasZ[0] |= t.matches("^[A-Z]+ ZM?\\b.*") || t.matches("^[A-Z]+ ZM?\\(.*");
					kinds.add(t.contains("POLYGON") ? 3 : t.contains("LINESTRING") ? 2 : t.contains("POINT") ? 1 : 0);
				});
				if (kinds.size() != 1 || kinds.contains(0)) {
					return null;
				}
				int k = kinds.iterator().next();
				String type = k == 3 ? "MULTIPOLYGON" : k == 2 ? "MULTILINESTRING" : multi[0] ? "MULTIPOINT" : "POINT";
				return hasZ[0] ? type + "Z" : type;
			}
		}
		return null;
	}

	/** The layers with geometries of a vector file (not the styles table). */
	static List<String> fileLayers(Path file) {
		List<String> out = new ArrayList<String>();
		try (GdalDataset ds = Gdal.openVector(file.toString())) {
			for (VectorLayer l : ds.layers()) {
				if (l.geometryType() != 100 && !GeoLayerStyle.isStylesTable(l.name()) && !GeoGpx.skipLayer(file, l.name())) {
					out.add(l.name());
				}
			}
		}
		return out;
	}

	/** The area of a georeferenced image {minX, minY, maxX, maxY} (null if not georeferenced). */
	static double[] area(ImagePlus imp) {
		double[] gt = imp == null ? null : GdalExport.geoTransform(imp);
		if (gt == null) {
			return null;
		}
		double minX = Double.POSITIVE_INFINITY, minY = Double.POSITIVE_INFINITY, maxX = Double.NEGATIVE_INFINITY, maxY = Double.NEGATIVE_INFINITY;
		for (int[] p : new int[][] { { 0, 0 }, { imp.getWidth(), 0 }, { 0, imp.getHeight() }, { imp.getWidth(), imp.getHeight() } }) {
			double x = gt[0] + p[0] * gt[1] + p[1] * gt[2];
			double y = gt[3] + p[0] * gt[4] + p[1] * gt[5];
			minX = Math.min(minX, x);
			maxX = Math.max(maxX, x);
			minY = Math.min(minY, y);
			maxY = Math.max(maxY, y);
		}
		return new double[] { minX, minY, maxX, maxY };
	}

	/** The code of R (sf) and Python (geopandas) to read a table or query (without the password). */
	static String scriptCode(Connection c, TableInfo raster) {
		String dsn = rasterName(c, null, raster, null).replace("\\", "/").replace("\"", "\\\"");
		StringBuilder s = new StringBuilder();
		if (!c.isFile()) {
			s.append("# The password: in the password file of PostgreSQL (~/.pgpass, on Windows %APPDATA%\\postgresql\\pgpass.conf)\n");
			s.append("# or in the environment variable PGPASSWORD (not in the script).\n\n");
		}
		s.append("# R (terra)\nlibrary(terra)\nr <- rast(\"").append(dsn).append("\")\n\n");
		s.append("# Python (rasterio)\nimport rasterio\nr = rasterio.open(\"").append(dsn).append("\")\n");
		return s.toString();
	}

	static String scriptCode(Connection c, String table, String sql) {
		if (c.type == Type.DUCKDB) {
			return GeoDatabaseDuck.code(c, sql != null && !sql.isBlank() ? sql : "SELECT * FROM " + GeoDatabaseDuck.quoted(table == null ? "table" : table));
		}
		String dsn = c.isFile() ? c.file.replace("\\", "/") : gdalName(c, null);
		boolean query = sql != null && !sql.isBlank();
		String q = query ? sql.trim().replace("\\", "\\\\").replace("\"", "\\\"").replaceAll("\\s+", " ") : null;
		String t = table == null ? "table" : table;
		StringBuilder s = new StringBuilder();
		if (!c.isFile()) {
			s.append("# The password: in the password file of PostgreSQL (~/.pgpass, on Windows %APPDATA%\\postgresql\\pgpass.conf)\n");
			s.append("# or in the environment variable PGPASSWORD (not in the script).\n\n");
		}
		s.append("# R (sf)\nlibrary(sf)\n");
		s.append("x <- st_read(\"").append(dsn.replace("\"", "\\\"")).append("\", ").append(query ? "query = \"" + q + "\"" : "layer = \"" + t + "\"").append(")\n\n");
		s.append("# Python (geopandas)\nimport geopandas as gpd\n");
		s.append("x = gpd.read_file(\"").append(dsn.replace("\"", "\\\"")).append("\", ").append(query ? "sql=\"" + q + "\"" : "layer=\"" + t + "\"").append(")\n");
		return s.toString();
	}

	/* ######################## Actions ######################## */

	/** Manages the connections. */
	public static void connections(Shell shell) {
		new ConnectionsDialog(shell, null).open();
	}

	/** Loads tables of a database as map or as ROIs of the current image. */
	public static void load(Shell shell) {
		if (!GdalActivation.ensureLoaded(shell)) {
			return;
		}
		LoadDialog d = new LoadDialog(shell);
		if (d.open() != Window.OK) {
			return;
		}
		Connection c = d.connection;
		String pw = d.password;
		List<String> tables = d.tables;
		/* The rasters: each as a new image */
		for (TableInfo t : d.rasters) {
			ImagePlus areaImage = d.image;
			double[] rasterArea = d.onlyAreaChosen ? area(areaImage) : null;
			String rasterWkt = d.onlyAreaChosen ? GdalExport.projection(areaImage) : null;
			String filter = d.where;
			GdalHandler.run("Load the raster " + t.name() + " of " + c.describe(), shell, () -> {
				Path file = extractRaster(c, pw, t, filter, rasterArea, rasterWkt, size -> {
					boolean[] yes = new boolean[1];
					Display.getDefault().syncExec(() -> yes[0] = org.eclipse.jface.dialogs.MessageDialog.openQuestion(shell, TITLE_LOAD,
							"The raster " + t.name() + " has " + size[0] + " x " + size[1] + " pixels and " + size[2] + " bands.\n"
									+ "Copy all of it? (Else open a georeferenced image of the area first and use \"Only the area of the image\".)"));
					return yes[0];
				});
				if (file != null) {
					System.out.println("Geo: raster " + t.name() + " of " + c.describe() + (rasterArea != null ? " (area of the image)" : ""));
					Display.getDefault().asyncExec(() -> GdalHandler.openRaster(shell, file, false));
				}
			});
		}
		if (tables.isEmpty() && (d.sql == null || d.sql.isBlank())) {
			return;
		}
		String sql = d.sql, where = d.where;
		ImagePlus imp = d.image;
		double[] area = d.onlyAreaChosen ? area(imp) : null;
		String wkt = d.onlyAreaChosen ? GdalExport.projection(imp) : null;
		boolean asRois = d.asRois;
		String what = sql != null && !sql.isBlank() ? "an SQL query" : String.join(", ", tables);
		GdalHandler.run("Load " + what + " of " + c.describe(), shell, () -> {
			Map<String, Long> counts = new LinkedHashMap<String, Long>();
			Path file = extract(c, pw, tables, sql, where, area, wkt, counts);
			long total = counts.values().stream().mapToLong(Long::longValue).sum();
			System.out.println("Geo: " + total + " features of " + what + " (" + c.describe() + ")");
			Display.getDefault().asyncExec(() -> {
				if (total == 0) {
					GeoAnalysis.info(shell, TITLE_LOAD, "No features of " + what + (area != null || (where != null && !where.isBlank()) ? " with the filter." : "."));
					return;
				}
				if (asRois && imp != null && GdalExport.geoTransform(imp) != null) {
					GdalHandler.vectorRois(shell, imp, file, false);
				} else {
					GdalHandler.vectorMap(shell, file, false);
				}
			});
		});
	}

	/** Saves the ROIs, the layer being digitized, a vector file or the pixels of the image (raster) to a database. */
	public static void save(Shell shell) {
		if (!GdalActivation.ensureLoaded(shell)) {
			return;
		}
		SaveDialog d = new SaveDialog(shell);
		if (d.open() != Window.OK) {
			return;
		}
		Connection c = d.connection;
		String pw = d.password;
		Mode mode = d.mode;
		String srs = d.srs, table = d.table;
		if (d.source == 3) {
			saveRaster(shell, c, pw, d.image, table, mode, srs, d.tileSize, d.overviews);
			return;
		}
		/* The data as ROIs: checked and declared on the UI thread */
		ImagePlus imp;
		Roi[] rois;
		boolean groups;
		if (d.source == 1) {
			GeoVectorLayer.Layer layer = GeoVectorLayer.declaredLayer(shell, TITLE_SAVE);
			if (layer == null) {
				return;
			}
			imp = layer.imp();
			rois = layer.rois();
			groups = true;
		} else if (d.source == 0) {
			imp = d.image;
			rois = GdalExportDialog.rois(imp);
			groups = d.groupLayers;
			if (rois.length == 0) {
				GeoAnalysis.info(shell, TITLE_SAVE, "There are no ROIs in the ROI Manager (or in the overlay of " + imp.getTitle() + ").");
				return;
			}
		} else {
			imp = null;
			rois = null;
			groups = false;
		}
		Path file = d.file;
		GdalHandler.run("Save to " + c.describe(), shell, () -> {
			Path source = file;
			Path temp = null;
			try {
				if (rois != null) {
					temp = uniqueTemp("export");
					GdalExport.export(imp, rois, temp, GdalExport.Format.GEOPACKAGE, groups, false, false);
					source = temp;
				}
				List<String> layers = fileLayers(source);
				if (layers.isEmpty()) {
					throw new RuntimeException("No layers with geometries to save.");
				}
				Map<String, String> names = new LinkedHashMap<String, String>();
				for (String l : layers) {
					String t = layers.size() == 1 ? tableName(table.isBlank() ? l : table) : tableName(table.isBlank() ? l : table + "_" + l);
					names.put(l, t);
				}
				if (mode == Mode.CREATE) {
					List<String> found = existing(c, pw, new ArrayList<String>(names.values()));
					if (!found.isEmpty()) {
						throw new RuntimeException("The table " + String.join(", ", found) + " exists in " + c.describe()
								+ ".\nChoose another name, or overwrite or append to the table.");
					}
				}
				write(c, pw, source, names, mode, srs);
				System.out.println("Geo: saved " + names.values() + " to " + c.describe() + " (" + mode.label.toLowerCase(Locale.ROOT) + ")");
			} finally {
				if (temp != null) {
					Files.deleteIfExists(temp);
				}
			}
		});
	}

	/* Saves the pixels of an image as raster table (PostGIS or GeoPackage) */
	private static void saveRaster(Shell shell, Connection c, String pw, ImagePlus imp, String table, Mode mode, String srs, int tile, boolean overviews) {
		double[] gt = GdalExport.geoTransform(imp);
		String wkt = GdalExport.projection(imp);
		Double nd = noData(imp);
		String name = tableName(table.isBlank() ? imp.getShortTitle() : table);
		GdalHandler.run("Save the raster " + imp.getTitle() + " to " + c.describe(), shell, () -> {
			try (GdalDataset image = GdalImageJ.write(imp, 0, gt, wkt, nd, "", "MEM")) {
				GdalDataset src = image;
				GdalDataset warped = null;
				try {
					if (srs != null && !srs.isBlank()) {
						warped = Gdal.warp(image, "", "-of", "MEM", "-t_srs", srs.trim());
						src = warped;
					}
					if (c.type == Type.POSTGIS) {
						int srid = epsg(src.projection());
						String schema = c.schema.isBlank() ? "public" : c.schema.split(",")[0].trim();
						try (GdalDataset db = Gdal.openVectorForUpdate(gdalName(c, pw))) {
							GeoDatabaseRaster.Result r = GeoDatabaseRaster.write(db, src, schema, name, srid, tile, mode, overviews);
							System.out.println("Geo: raster " + imp.getTitle() + " saved to " + schema + "." + name + " (" + c.describe() + "): " + src.width() + " x "
									+ src.height() + " pixels, " + src.bandCount() + (src.bandCount() == 1 ? " band, " : " bands, ") + r.tiles() + " tiles"
									+ (r.overviews().isEmpty() ? "" : ", overviews " + r.overviews()));
						}
					} else if (c.type == Type.GEOPACKAGE) {
						saveGeoPackageRaster(c, src, name);
						System.out.println("Geo: raster " + imp.getTitle() + " saved to " + name + " (" + c.describe() + ")");
					} else {
						throw new RuntimeException("A raster can be saved to PostGIS or to a GeoPackage (not to " + c.type.label + ").");
					}
				} finally {
					if (warped != null) {
						warped.close();
					}
				}
			} catch (RuntimeException | LinkageError e) {
				throw masked(e, pw);
			}
		});
	}

	/* A raster table in a GeoPackage (new tables only: GDAL can't replace or extend a raster table) */
	private static void saveGeoPackageRaster(Connection c, GdalDataset src, String name) {
		boolean exists = Files.exists(Path.of(c.file));
		if (exists) {
			for (TableInfo t : tables(c, "")) {
				if (name.equalsIgnoreCase(t.name())) {
					throw new RuntimeException("The table " + name + " exists in " + c.describe() + ": rasters of a GeoPackage are saved as new tables (choose another name).");
				}
			}
		}
		List<String> o = new ArrayList<String>(List.of("-of", "GPKG", "-co", "RASTER_TABLE=" + name));
		if (exists) {
			o.addAll(List.of("-co", "APPEND_SUBDATASET=YES"));
		}
		/* GeoPackage: Byte (PNG, JPEG), Int16, UInt16 and Float32 (tiled coverage) */
		if (src.bandCount() > 0 && src.band(1).dataType() == com.eco.bio7.gdal.GdalDataType.FLOAT64) {
			o.addAll(List.of("-ot", "Float32"));
		}
		try (GdalDataset out = Gdal.translate(src, c.file, o.toArray(new String[0]))) {
			out.flush();
		}
	}

	/* The EPSG code of a coordinate system (PostGIS needs it) */
	private static int epsg(String wkt) {
		if (wkt == null || wkt.isBlank()) {
			throw new RuntimeException("The image has no coordinate system: enter one in \"Coordinate system\" (e.g., EPSG:25832).");
		}
		try (SpatialReference sr = SpatialReference.fromWkt(wkt)) {
			String a = sr.authority();
			if (a != null && a.toUpperCase(Locale.ROOT).startsWith("EPSG:")) {
				return Integer.parseInt(a.substring(5));
			}
		} catch (NumberFormatException e) {
			/* Below */
		}
		throw new RuntimeException("The coordinate system of the image has no EPSG code (PostGIS needs one): enter it in \"Coordinate system\" (e.g., EPSG:25832) to reproject the image.");
	}

	/* The no data value of an image (read with GDAL), null if none */
	private static Double noData(ImagePlus imp) {
		Object p = imp.getProperty(GdalImageJ.NODATA);
		if (p == null) {
			return null;
		}
		try {
			return Double.valueOf(p.toString());
		} catch (NumberFormatException e) {
			return null;
		}
	}

	/* ######################## Dialogs ######################## */

	private static GridData span(int columns) {
		return new GridData(SWT.FILL, SWT.CENTER, true, false, columns, 1);
	}

	/* A combo of the connections with a button to edit them */
	static final class ConnectionRow {
		final Combo combo;
		List<Connection> list;

		ConnectionRow(Composite parent, int columns, Runnable changed) {
			new Label(parent, SWT.NONE).setText("Connection:");
			Composite row = new Composite(parent, SWT.NONE);
			GridLayout l = new GridLayout(2, false);
			l.marginWidth = 0;
			l.marginHeight = 0;
			row.setLayout(l);
			row.setLayoutData(span(columns - 1));
			combo = new Combo(row, SWT.READ_ONLY);
			combo.setLayoutData(new GridData(SWT.FILL, SWT.CENTER, true, false));
			combo.addListener(SWT.Selection, e -> changed.run());
			Button edit = new Button(row, SWT.PUSH);
			edit.setText("Connections...");
			edit.addListener(SWT.Selection, e -> {
				Connection now = selected();
				ConnectionsDialog d = new ConnectionsDialog(parent.getShell(), now == null ? null : now.name);
				if (d.open() == Window.OK) {
					fill(d.chosen);
					changed.run();
				}
			});
			fill(store().getString(PREF_LAST));
		}

		void fill(String select) {
			list = connections();
			combo.removeAll();
			int index = 0;
			for (int i = 0; i < list.size(); i++) {
				Connection c = list.get(i);
				combo.add(c.name + "  (" + c.type.label.replaceAll(" \\(.*", "") + ": " + c.describe() + ")");
				if (c.name.equals(select)) {
					index = i;
				}
			}
			if (!list.isEmpty()) {
				combo.select(index);
			}
		}

		Connection selected() {
			int i = combo.getSelectionIndex();
			return i < 0 || i >= list.size() ? null : list.get(i);
		}
	}

	/* Checks the connection, the driver and gets the password (null: an error was shown or cancelled) */
	static String ready(Shell shell, Connection c, String title) {
		if (c == null) {
			GeoAnalysis.info(shell, title, "Add a connection first (Connections...).");
			return null;
		}
		String error = check(c);
		if (error == null) {
			error = missingDriver(c);
		}
		if (error != null) {
			GeoAnalysis.info(shell, title, error);
			return null;
		}
		store().setValue(PREF_LAST, c.name);
		return password(shell, c);
	}

	/** Loading: the connection, the tables or a query, the filters and the target. */
	private static final class LoadDialog extends Dialog {
		private ConnectionRow row;
		private Table table;
		private Button useSql, onlyArea, map, rois;
		private Text sqlText, whereText;
		private Label status;
		private List<TableInfo> infos = new ArrayList<TableInfo>();
		private Connection listed;

		Connection connection;
		String password, sql, where;
		List<String> tables = new ArrayList<String>();
		List<TableInfo> rasters = new ArrayList<TableInfo>();
		boolean onlyAreaChosen, asRois;
		final ImagePlus image;

		LoadDialog(Shell shell) {
			super(shell);
			ImagePlus imp = WindowManager.getCurrentImage();
			image = imp != null && GdalExport.geoTransform(imp) != null ? imp : null;
		}

		@Override
		protected boolean isResizable() {
			return true;
		}

		@Override
		protected void configureShell(Shell s) {
			super.configureShell(s);
			s.setText(TITLE_LOAD);
		}

		@Override
		protected Control createDialogArea(Composite parent) {
			Composite c = (Composite) super.createDialogArea(parent);
			c.setLayout(new GridLayout(2, false));
			row = new ConnectionRow(c, 2, this::listTables);
			Label tl = new Label(c, SWT.NONE);
			tl.setText("Tables:");
			tl.setLayoutData(new GridData(SWT.LEFT, SWT.TOP, false, false));
			table = new Table(c, SWT.BORDER | SWT.MULTI | SWT.FULL_SELECTION);
			table.setHeaderVisible(true);
			GridData td = new GridData(SWT.FILL, SWT.FILL, true, true);
			td.heightHint = 180;
			td.widthHint = 520;
			table.setLayoutData(td);
			for (String[] col : new String[][] { { "Table", "200" }, { "Geometry", "120" }, { "Coordinate system", "120" }, { "Features", "70" } }) {
				TableColumn tc = new TableColumn(table, SWT.NONE);
				tc.setText(col[0]);
				tc.setWidth(Integer.parseInt(col[1]));
			}
			new Label(c, SWT.NONE);
			status = new Label(c, SWT.WRAP);
			status.setLayoutData(span(1));

			useSql = new Button(c, SWT.CHECK);
			useSql.setText("SQL query:");
			useSql.setToolTipText("A query instead of the selected tables (e.g., a join, a selection of columns or a spatial function of PostGIS)");
			useSql.setLayoutData(new GridData(SWT.LEFT, SWT.TOP, false, false));
			sqlText = new Text(c, SWT.BORDER | SWT.MULTI | SWT.WRAP | SWT.V_SCROLL);
			GridData sd = new GridData(SWT.FILL, SWT.FILL, true, false);
			sd.heightHint = 48;
			sqlText.setLayoutData(sd);
			sqlText.setMessage("SELECT * FROM plots WHERE year = 2026");
			useSql.addListener(SWT.Selection, e -> update());

			new Label(c, SWT.NONE).setText("Filter (WHERE):");
			whereText = new Text(c, SWT.BORDER);
			whereText.setLayoutData(span(1));
			whereText.setMessage("e.g. species = 'Fagus sylvatica' AND height > 20");
			whereText.setToolTipText("Only the features which meet the condition (SQL of the database; empty: all features)");

			new Label(c, SWT.NONE);
			onlyArea = new Button(c, SWT.CHECK);
			onlyArea.setText(image != null ? "Only the area of " + image.getTitle() : "Only the area of the current image (no georeferenced image)");
			onlyArea.setEnabled(image != null && GdalExport.projection(image) != null);
			onlyArea.setToolTipText("Loads only the features in the area of the image (the spatial index of the database is used)");

			new Label(c, SWT.NONE).setText("Open as:");
			Composite as = new Composite(c, SWT.NONE);
			GridLayout al = new GridLayout(3, false);
			al.marginWidth = 0;
			al.marginHeight = 0;
			as.setLayout(al);
			map = new Button(as, SWT.RADIO);
			map.setText("Map (new image)");
			rois = new Button(as, SWT.RADIO);
			rois.setText(image != null ? "ROIs of " + image.getTitle() : "ROIs of the current image");
			rois.setEnabled(image != null);
			boolean wantRois = image != null && "rois".equals(store().getString(PREF_OPEN_AS));
			rois.setSelection(wantRois);
			map.setSelection(!wantRois);
			Button code = new Button(as, SWT.PUSH);
			code.setText("R and Python Code...");
			code.setToolTipText("The code to read the selected table or the query in R (sf) or Python (geopandas), without the password");
			code.addListener(SWT.Selection, e -> showCode());
			update();
			c.getDisplay().asyncExec(this::listTables);
			return c;
		}

		private void update() {
			boolean q = useSql.getSelection();
			sqlText.setEnabled(q);
			table.setEnabled(!q);
		}

		private void listTables() {
			if (table == null || table.isDisposed()) {
				return;
			}
			Connection c = row.selected();
			table.removeAll();
			infos = new ArrayList<TableInfo>();
			listed = null;
			if (c == null) {
				status.setText("No connection: add one with Connections...");
				return;
			}
			String pw = ready(getShell(), c, TITLE_LOAD);
			if (pw == null) {
				status.setText("Not connected.");
				return;
			}
			String[] error = new String[1];
			BusyIndicator.showWhile(getShell().getDisplay(), () -> {
				try {
					infos = tables(c, pw);
				} catch (RuntimeException e) {
					error[0] = e.getMessage();
				}
			});
			if (error[0] != null) {
				status.setText("Not connected.");
				GeoAnalysis.info(getShell(), TITLE_LOAD, c.describe() + ":\n" + error[0]);
				if (!c.savePassword) {
					/* Asked again (e.g., a wrong password) */
					SESSION.remove(c.name);
				}
				return;
			}
			listed = c;
			for (TableInfo t : infos) {
				TableItem it = new TableItem(table, SWT.NONE);
				it.setText(new String[] { t.name(), t.geometry(), t.srs(), t.count() < 0 ? "" : String.valueOf(t.count()) });
			}
			/* The columns as wide as their texts (at least the initial width) */
			int[] min = { 200, 120, 120, 70 };
			for (int i = 0; i < table.getColumnCount(); i++) {
				TableColumn tc = table.getColumn(i);
				tc.pack();
				tc.setWidth(Math.max(min[i], tc.getWidth() + 8));
			}
			long nr = infos.stream().filter(TableInfo::isRaster).count();
			status.setText((infos.size() - nr) + " vector tables" + (nr > 0 ? " and " + nr + (nr == 1 ? " raster" : " rasters") : "") + " in " + c.describe()
					+ (nr > 0 ? " (a raster opens as a new image)" : "") + ".");
			getShell().layout(true, true);
		}

		private void showCode() {
			Connection c = row.selected();
			if (c == null) {
				return;
			}
			int i = table.getSelectionIndex();
			TableInfo info = i >= 0 && i < infos.size() ? infos.get(i) : null;
			if (info != null && info.isRaster() && !useSql.getSelection()) {
				new CodeDialog(getShell(), scriptCode(c, info)).open();
				return;
			}
			String t = info != null ? info.name() : null;
			new CodeDialog(getShell(), scriptCode(c, t, useSql.getSelection() ? sqlText.getText() : null)).open();
		}

		@Override
		protected void okPressed() {
			Connection c = row.selected();
			if (c == null || listed == null || !listed.name.equals(c.name)) {
				GeoAnalysis.info(getShell(), TITLE_LOAD, "Connect to a database first.");
				return;
			}
			boolean q = useSql.getSelection();
			if (q && sqlText.getText().isBlank()) {
				GeoAnalysis.info(getShell(), TITLE_LOAD, "Enter an SQL query.");
				return;
			}
			tables.clear();
			rasters.clear();
			if (!q) {
				for (int i : table.getSelectionIndices()) {
					TableInfo t = infos.get(i);
					if (t.isRaster()) {
						rasters.add(t);
					} else {
						tables.add(t.name());
					}
				}
				if (tables.isEmpty() && rasters.isEmpty()) {
					GeoAnalysis.info(getShell(), TITLE_LOAD, "Select one or more tables.");
					return;
				}
			}
			connection = c;
			password = knownPassword(c) != null ? knownPassword(c) : "";
			sql = q ? sqlText.getText() : null;
			where = whereText.getText();
			onlyAreaChosen = onlyArea.getSelection() && onlyArea.isEnabled();
			asRois = rois.getSelection() && image != null;
			store().setValue(PREF_OPEN_AS, asRois ? "rois" : "map");
			flush();
			super.okPressed();
		}
	}

	/** Saving: the connection, the data, the table and how an existing table is written. */
	private static final class SaveDialog extends Dialog {
		private ConnectionRow row;
		private Button rois, layer, vectorFile, groupButton, rasterButton, overviewButton;
		private Combo tileCombo;
		private Text fileText, tableText, srsText;
		private Combo modeCombo;

		Connection connection;
		String password, table, srs;
		/* 0: ROIs, 1: the layer being digitized, 2: a vector file, 3: the pixels of the image (raster) */
		int source;
		int tileSize;
		boolean overviews;
		boolean groupLayers;
		Path file;
		Mode mode;
		final ImagePlus image;

		SaveDialog(Shell shell) {
			super(shell);
			ImagePlus imp = WindowManager.getCurrentImage();
			image = imp != null && GdalExport.geoTransform(imp) != null ? imp : null;
		}

		@Override
		protected boolean isResizable() {
			return true;
		}

		@Override
		protected void configureShell(Shell s) {
			super.configureShell(s);
			s.setText(TITLE_SAVE);
		}

		@Override
		protected Control createDialogArea(Composite parent) {
			Composite c = (Composite) super.createDialogArea(parent);
			c.setLayout(new GridLayout(3, false));
			row = new ConnectionRow(c, 3, () -> {
			});
			Label dl = new Label(c, SWT.NONE);
			dl.setText("Data:");
			dl.setLayoutData(new GridData(SWT.LEFT, SWT.TOP, false, false));
			Composite data = new Composite(c, SWT.NONE);
			GridLayout l = new GridLayout(3, false);
			l.marginWidth = 0;
			l.marginHeight = 0;
			data.setLayout(l);
			data.setLayoutData(span(2));
			rois = new Button(data, SWT.RADIO);
			rois.setText(image != null ? "ROIs of " + image.getTitle() + " (ROI Manager, else overlay)" : "ROIs of the current image (no georeferenced image)");
			rois.setEnabled(image != null);
			rois.setLayoutData(new GridData(SWT.LEFT, SWT.CENTER, false, false, 2, 1));
			groupButton = new Button(data, SWT.CHECK);
			groupButton.setText("A table per group");
			groupButton.setToolTipText("The ROI groups as tables (the name below as prefix), else one table per geometry type");
			groupButton.setSelection(true);
			layer = new Button(data, SWT.RADIO);
			layer.setText("The vector layer being digitized (with its declared field types)");
			layer.setEnabled(GeoVectorLayer.isActive());
			layer.setLayoutData(new GridData(SWT.LEFT, SWT.CENTER, false, false, 3, 1));
			vectorFile = new Button(data, SWT.RADIO);
			vectorFile.setText("Vector file:");
			fileText = new Text(data, SWT.BORDER);
			fileText.setLayoutData(new GridData(SWT.FILL, SWT.CENTER, true, false));
			fileText.setMessage("Shapefile, GeoPackage, GeoJSON, ...");
			Button browse = new Button(data, SWT.PUSH);
			browse.setText("Browse...");
			browse.addListener(SWT.Selection, e -> {
				FileDialog fd = new FileDialog(getShell(), SWT.OPEN);
				fd.setText("A vector file to save to the database");
				String[][] f = GeoFormats.filters("Vector files", GeoFormats.VECTOR);
				fd.setFilterNames(f[0]);
				fd.setFilterExtensions(f[1]);
				String chosen = fd.open();
				if (chosen != null) {
					fileText.setText(chosen);
					vectorFile.setSelection(true);
					rois.setSelection(false);
					layer.setSelection(false);
					rasterButton.setSelection(false);
					if (tableText.getText().isBlank()) {
						tableText.setText(tableName(Path.of(chosen).getFileName().toString().replaceAll("\\.[^.]*$", "")));
					}
				}
			});
			rasterButton = new Button(data, SWT.RADIO);
			rasterButton.setText(image != null ? "Raster: the pixels of " + image.getTitle() : "Raster: the pixels of the current image (no georeferenced image)");
			rasterButton.setToolTipText("The values of the image as raster table (the slices of a stack as bands, RGB as 3 bands):\n"
					+ "PostGIS (with the extension postgis_raster) or a GeoPackage");
			rasterButton.setEnabled(image != null);
			Composite ro = new Composite(data, SWT.NONE);
			GridLayout rl = new GridLayout(3, false);
			rl.marginWidth = 0;
			rl.marginHeight = 0;
			ro.setLayout(rl);
			ro.setLayoutData(new GridData(SWT.LEFT, SWT.CENTER, false, false, 2, 1));
			new Label(ro, SWT.NONE).setText("Tiles:");
			tileCombo = new Combo(ro, SWT.READ_ONLY);
			tileCombo.setItems("64", "100", "128", "256", "512");
			tileCombo.select(3);
			tileCombo.setToolTipText("The size of the tiles in pixels (a tile is a row of the table)");
			overviewButton = new Button(ro, SWT.CHECK);
			overviewButton.setText("Overviews (2, 4, 8)");
			overviewButton.setToolTipText("Tables with the raster at a half, a quarter and an eighth of the resolution (PostGIS): faster display of large rasters");
			overviewButton.setSelection(true);
			if (layer.isEnabled()) {
				layer.setSelection(true);
			} else if (rois.isEnabled()) {
				rois.setSelection(true);
			} else {
				vectorFile.setSelection(true);
			}

			new Label(c, SWT.NONE).setText("Table:");
			tableText = new Text(c, SWT.BORDER);
			tableText.setLayoutData(span(2));
			tableText.setText(image != null ? tableName(image.getShortTitle()) : "");
			tableText.setToolTipText("The name of the table (lower case letters, digits and _). Several layers: the prefix of their tables (empty: the layer names)");

			new Label(c, SWT.NONE).setText("If the table exists:");
			modeCombo = new Combo(c, SWT.READ_ONLY);
			for (Mode m : Mode.values()) {
				modeCombo.add(m.label);
			}
			int mi = 0;
			try {
				mi = Mode.valueOf(store().getString(PREF_MODE)).ordinal();
			} catch (IllegalArgumentException e) {
				mi = 0;
			}
			modeCombo.select(mi);
			modeCombo.setLayoutData(span(2));

			new Label(c, SWT.NONE).setText("Coordinate system:");
			srsText = new Text(c, SWT.BORDER);
			srsText.setLayoutData(span(2));
			srsText.setMessage("Empty: of the data (e.g., EPSG:4326 or EPSG:25832 to reproject)");
			return c;
		}

		@Override
		protected void okPressed() {
			Connection c = row.selected();
			if (vectorFile.getSelection()) {
				String f = fileText.getText().trim();
				if (f.isEmpty() || !Files.exists(Path.of(f))) {
					GeoAnalysis.info(getShell(), TITLE_SAVE, "Choose an existing vector file.");
					return;
				}
				file = Path.of(f);
				source = 2;
			} else if (rasterButton.getSelection()) {
				if (image == null) {
					GeoAnalysis.info(getShell(), TITLE_SAVE, "Open a georeferenced image first.");
					return;
				}
				if (c != null && c.type != Type.POSTGIS && c.type != Type.GEOPACKAGE) {
					GeoAnalysis.info(getShell(), TITLE_SAVE, "A raster can be saved to PostGIS or to a GeoPackage (not to " + c.type.label + ").");
					return;
				}
				source = 3;
				tileSize = Integer.parseInt(tileCombo.getText());
				overviews = overviewButton.getSelection();
			} else {
				source = layer.getSelection() ? 1 : 0;
				if (source == 0 && image == null) {
					GeoAnalysis.info(getShell(), TITLE_SAVE, "Open a georeferenced image with ROIs first.");
					return;
				}
			}
			String pw = ready(getShell(), c, TITLE_SAVE);
			if (pw == null) {
				return;
			}
			connection = c;
			password = pw;
			groupLayers = groupButton.getSelection();
			table = tableText.getText().trim();
			srs = srsText.getText().trim();
			mode = Mode.values()[Math.max(0, modeCombo.getSelectionIndex())];
			store().setValue(PREF_MODE, mode.name());
			flush();
			super.okPressed();
		}
	}

	/** Adds, edits, tests and deletes the connections. */
	private static final class ConnectionsDialog extends Dialog {
		private final List<Connection> list = connections();
		private final List<String> deleted = new ArrayList<String>();
		/* The passwords typed in this dialog (by connection) */
		private final Map<Connection, String> typed = new java.util.IdentityHashMap<Connection, String>();
		private org.eclipse.swt.widgets.List names;
		private Text name, host, database, user, password, schema, fileText;
		private Spinner port;
		private Combo type, ssl;
		private Button savePassword, browse, create, libraryButton;
		private Text libraryText;
		private Label status;
		private Connection current;
		private final String select;
		/** The selected connection (after OK). */
		String chosen;

		ConnectionsDialog(Shell shell, String select) {
			super(shell);
			this.select = select;
		}

		@Override
		protected boolean isResizable() {
			return true;
		}

		@Override
		protected void configureShell(Shell s) {
			super.configureShell(s);
			s.setText(TITLE_CONNECTIONS);
		}

		@Override
		protected Control createDialogArea(Composite parent) {
			Composite c = (Composite) super.createDialogArea(parent);
			c.setLayout(new GridLayout(2, false));
			Composite left = new Composite(c, SWT.NONE);
			GridLayout ll = new GridLayout(2, true);
			ll.marginWidth = 0;
			left.setLayout(ll);
			left.setLayoutData(new GridData(SWT.FILL, SWT.FILL, false, true));
			names = new org.eclipse.swt.widgets.List(left, SWT.BORDER | SWT.SINGLE | SWT.V_SCROLL);
			GridData nd = new GridData(SWT.FILL, SWT.FILL, true, true, 2, 1);
			nd.widthHint = 160;
			nd.heightHint = 220;
			names.setLayoutData(nd);
			names.addListener(SWT.Selection, e -> show(names.getSelectionIndex()));
			Button add = new Button(left, SWT.PUSH);
			add.setText("New");
			add.setLayoutData(new GridData(SWT.FILL, SWT.CENTER, true, false));
			add.addListener(SWT.Selection, e -> addConnection());
			Button delete = new Button(left, SWT.PUSH);
			delete.setText("Delete");
			delete.setLayoutData(new GridData(SWT.FILL, SWT.CENTER, true, false));
			delete.addListener(SWT.Selection, e -> deleteConnection());

			Composite form = new Composite(c, SWT.NONE);
			form.setLayout(new GridLayout(3, false));
			form.setLayoutData(new GridData(SWT.FILL, SWT.FILL, true, true));
			name = field(form, "Name:");
			new Label(form, SWT.NONE).setText("Type:");
			type = new Combo(form, SWT.READ_ONLY);
			for (Type t : Type.values()) {
				type.add(t.label);
			}
			type.setLayoutData(span(2));
			type.addListener(SWT.Selection, e -> {
				commit();
				enable();
			});
			host = field(form, "Host:");
			new Label(form, SWT.NONE).setText("Port:");
			port = new Spinner(form, SWT.BORDER);
			port.setValues(5432, 1, 65535, 0, 1, 10);
			port.setLayoutData(new GridData(SWT.LEFT, SWT.CENTER, false, false, 2, 1));
			database = field(form, "Database:");
			user = field(form, "User:");
			new Label(form, SWT.NONE).setText("Password:");
			password = new Text(form, SWT.BORDER | SWT.PASSWORD);
			password.setLayoutData(span(2));
			new Label(form, SWT.NONE);
			savePassword = new Button(form, SWT.CHECK);
			savePassword.setText("Save the password in the secure storage of Eclipse");
			savePassword.setToolTipText("Else the password is asked once per session.\nEmpty password: the password file of PostgreSQL (~/.pgpass) or no password.");
			savePassword.setLayoutData(span(2));
			schema = field(form, "Schema:");
			schema.setMessage("Empty: all schemas (new tables in public)");
			new Label(form, SWT.NONE).setText("SSL mode:");
			ssl = new Combo(form, SWT.READ_ONLY);
			ssl.setItems(SSL_MODES);
			ssl.setLayoutData(span(2));
			new Label(form, SWT.NONE).setText("File:");
			fileText = new Text(form, SWT.BORDER);
			GridData fd = new GridData(SWT.FILL, SWT.CENTER, true, false);
			/* A long path doesn't widen the dialog */
			fd.widthHint = 260;
			fileText.setLayoutData(fd);
			Composite fb = new Composite(form, SWT.NONE);
			GridLayout fl = new GridLayout(2, true);
			fl.marginWidth = 0;
			fl.marginHeight = 0;
			fb.setLayout(fl);
			browse = new Button(fb, SWT.PUSH);
			browse.setText("Open...");
			browse.setToolTipText("An existing database file");
			browse.addListener(SWT.Selection, e -> chooseFile(SWT.OPEN));
			create = new Button(fb, SWT.PUSH);
			create.setText("New...");
			create.setToolTipText("A new database file (created when the first table is saved)");
			create.addListener(SWT.Selection, e -> chooseFile(SWT.SAVE));
			new Label(form, SWT.NONE).setText("DuckDB library:");
			libraryText = new Text(form, SWT.BORDER);
			GridData ld = new GridData(SWT.FILL, SWT.CENTER, true, false);
			ld.widthHint = 260;
			libraryText.setLayoutData(ld);
			String lib = GeoDatabaseDuck.library();
			libraryText.setText(lib == null ? "" : lib);
			libraryText.setMessage("libduckdb (not found in the usual folders)");
			libraryText.setToolTipText("The DuckDB library (libduckdb.dylib, libduckdb.so or duckdb.dll) for all DuckDB connections:\n"
					+ "the shared library of DuckDB (duckdb.org, e.g. Homebrew: brew install duckdb)");
			libraryText.addListener(SWT.Modify, e -> store().setValue(GeoDatabaseDuck.PREF_LIBRARY, libraryText.getText().trim()));
			libraryButton = new Button(form, SWT.PUSH);
			libraryButton.setText("Choose...");
			libraryButton.addListener(SWT.Selection, e -> {
				FileDialog ldlg = new FileDialog(getShell(), SWT.OPEN);
				ldlg.setText("The DuckDB library");
				String os = System.getProperty("os.name", "").toLowerCase(Locale.ROOT);
				ldlg.setFilterExtensions(new String[] { os.contains("mac") ? "*.dylib" : os.contains("win") ? "*.dll" : "*.so*", "*" });
				String f = ldlg.open();
				if (f != null) {
					libraryText.setText(f);
				}
			});
			Button test = new Button(form, SWT.PUSH);
			test.setText("Test Connection");
			test.addListener(SWT.Selection, e -> test());
			status = new Label(form, SWT.WRAP);
			GridData std = span(2);
			std.widthHint = 300;
			status.setLayoutData(std);

			for (Connection k : list) {
				names.add(k.name);
			}
			int index = 0;
			for (int i = 0; i < list.size(); i++) {
				if (list.get(i).name.equals(select)) {
					index = i;
				}
			}
			if (list.isEmpty()) {
				addConnection();
			} else {
				names.select(index);
				show(index);
			}
			return c;
		}

		private static Text field(Composite form, String label) {
			new Label(form, SWT.NONE).setText(label);
			Text t = new Text(form, SWT.BORDER);
			t.setLayoutData(span(2));
			return t;
		}

		private void show(int index) {
			commit();
			current = index >= 0 && index < list.size() ? list.get(index) : null;
			if (current == null) {
				return;
			}
			name.setText(current.name);
			type.select(current.type.ordinal());
			host.setText(current.host);
			port.setSelection(current.port);
			database.setText(current.database);
			user.setText(current.user);
			String t = typed.get(current);
			password.setText(t == null ? "" : t);
			password.setMessage(t == null && current.savePassword ? "(saved)" : "");
			savePassword.setSelection(current.savePassword);
			schema.setText(current.schema);
			int si = java.util.Arrays.asList(SSL_MODES).indexOf(current.ssl);
			ssl.select(Math.max(0, si));
			fileText.setText(current.file);
			status.setText("");
			enable();
		}

		private void enable() {
			boolean pg = type.getSelectionIndex() == Type.POSTGIS.ordinal();
			for (Control k : new Control[] { host, port, database, user, password, savePassword, schema, ssl }) {
				k.setEnabled(pg);
			}
			for (Control k : new Control[] { fileText, browse, create }) {
				k.setEnabled(!pg);
			}
			boolean duck = type.getSelectionIndex() == Type.DUCKDB.ordinal();
			libraryText.setEnabled(duck);
			libraryButton.setEnabled(duck);
		}

		/* The fields to the current connection */
		private void commit() {
			if (current == null || name == null || name.isDisposed()) {
				return;
			}
			current.name = name.getText().trim();
			current.type = Type.values()[Math.max(0, type.getSelectionIndex())];
			current.host = host.getText().trim();
			current.port = port.getSelection();
			current.database = database.getText().trim();
			current.user = user.getText().trim();
			if (!password.getText().isEmpty()) {
				typed.put(current, password.getText());
			}
			current.savePassword = savePassword.getSelection();
			current.schema = schema.getText().trim();
			current.ssl = SSL_MODES[Math.max(0, ssl.getSelectionIndex())];
			current.file = fileText.getText().trim();
			int i = list.indexOf(current);
			if (i >= 0 && i < names.getItemCount() && !names.getItem(i).equals(current.name)) {
				names.setItem(i, current.name);
			}
		}

		private void addConnection() {
			commit();
			Connection k = new Connection();
			String base = "Connection";
			k.name = base;
			for (int i = 2; find(list, k.name) != null; i++) {
				k.name = base + " " + i;
			}
			list.add(k);
			names.add(k.name);
			names.select(list.size() - 1);
			current = null;
			show(list.size() - 1);
			name.setFocus();
			name.selectAll();
		}

		private void deleteConnection() {
			int i = names.getSelectionIndex();
			if (i < 0) {
				return;
			}
			Connection k = list.remove(i);
			if (k.storedName != null) {
				deleted.add(k.storedName);
			}
			names.remove(i);
			current = null;
			if (!list.isEmpty()) {
				int j = Math.min(i, list.size() - 1);
				names.select(j);
				show(j);
			}
		}

		private void chooseFile(int style) {
			if (type.getSelectionIndex() == Type.FILEGDB.ordinal()) {
				chooseGdb(style);
				return;
			}
			FileDialog fd = new FileDialog(getShell(), style);
			boolean gpkg = type.getSelectionIndex() == Type.GEOPACKAGE.ordinal();
			boolean duck = type.getSelectionIndex() == Type.DUCKDB.ordinal();
			fd.setText(style == SWT.SAVE ? "A new database file" : "A database file");
			if (duck) {
				fd.setFilterExtensions(new String[] { "*.duckdb;*.ddb;*.db", "*" });
				fd.setFilterNames(new String[] { "DuckDB (*.duckdb)", "All files" });
			} else {
				fd.setFilterExtensions(gpkg ? new String[] { "*.gpkg", "*" } : new String[] { "*.sqlite;*.db;*.spatialite", "*" });
				fd.setFilterNames(gpkg ? new String[] { "GeoPackage (*.gpkg)", "All files" } : new String[] { "SpatiaLite (*.sqlite, *.db)", "All files" });
			}
			if (style == SWT.SAVE) {
				fd.setOverwrite(true);
			}
			String f = fd.open();
			if (f == null) {
				return;
			}
			String ext = gpkg ? ".gpkg" : duck ? ".duckdb" : ".sqlite";
			String low = f.toLowerCase(Locale.ROOT);
			if (style == SWT.SAVE && !low.endsWith(ext) && !low.endsWith(".db") && !low.endsWith(".spatialite") && !low.endsWith(".ddb")) {
				f += ext;
			}
			fileText.setText(f);
			if (name.getText().startsWith("Connection")) {
				name.setText(Path.of(f).getFileName().toString().replaceAll("\\.[^.]*$", ""));
			}
			commit();
		}

		/* A File Geodatabase: a folder *.gdb (an existing one, or the name of a new one) */
		private void chooseGdb(int style) {
			String f;
			if (style == SWT.SAVE) {
				FileDialog fd = new FileDialog(getShell(), SWT.SAVE);
				fd.setText("A new File Geodatabase (a folder .gdb)");
				fd.setFilterExtensions(new String[] { "*.gdb" });
				fd.setFilterNames(new String[] { "File Geodatabase (*.gdb)" });
				fd.setOverwrite(true);
				f = fd.open();
				if (f != null && !f.toLowerCase(Locale.ROOT).endsWith(".gdb")) {
					f += ".gdb";
				}
			} else {
				org.eclipse.swt.widgets.DirectoryDialog dd = new org.eclipse.swt.widgets.DirectoryDialog(getShell());
				dd.setText("A File Geodatabase");
				dd.setMessage("Choose the folder of the File Geodatabase (*.gdb)");
				f = dd.open();
				if (f != null && !f.toLowerCase(Locale.ROOT).endsWith(".gdb")) {
					status.setText("A File Geodatabase is a folder with the extension .gdb.");
					return;
				}
			}
			if (f == null) {
				return;
			}
			fileText.setText(f);
			if (name.getText().startsWith("Connection")) {
				name.setText(Path.of(f).getFileName().toString().replaceAll("\\.[^.]*$", ""));
			}
			commit();
		}

		private void test() {
			commit();
			if (current == null) {
				return;
			}
			if (!GdalActivation.ensureLoaded(getShell())) {
				return;
			}
			Connection k = current;
			String error = check(k);
			if (error == null) {
				error = missingDriver(k);
			}
			if (error != null) {
				status.setText(error);
				return;
			}
			if (k.isFile() && !Files.exists(Path.of(k.file))) {
				status.setText("The file doesn't exist yet: it is created when the first table is saved.");
				return;
			}
			String pw = typed.get(k);
			if (pw == null) {
				String stored = k.storedName != null ? SESSION.get(k.storedName) : null;
				if (stored == null && k.savePassword && k.storedName != null) {
					stored = securePassword(k.storedName);
				}
				pw = stored == null ? "" : stored;
			}
			String p = pw;
			String[] result = new String[1];
			BusyIndicator.showWhile(getShell().getDisplay(), () -> {
				try {
					List<TableInfo> t = tables(k, p);
					result[0] = "Connected: " + t.size() + " tables with geometries.";
				} catch (RuntimeException e) {
					result[0] = "Failed: " + e.getMessage();
				}
			});
			status.setText(result[0]);
			getShell().layout(true, true);
		}

		@Override
		protected void okPressed() {
			commit();
			List<String> seen = new ArrayList<String>();
			for (Connection k : list) {
				String error = check(k);
				if (error == null && seen.contains(k.name)) {
					error = "The name " + k.name + " is used twice.";
				}
				if (error != null) {
					GeoAnalysis.info(getShell(), TITLE_CONNECTIONS, error);
					return;
				}
				seen.add(k.name);
			}
			/* The passwords: removed, renamed, saved or for the session */
			for (String d : deleted) {
				SESSION.remove(d);
				setSecurePassword(d, null);
			}
			List<String> failed = new ArrayList<String>();
			for (Connection k : list) {
				String old = k.storedName;
				String pw = typed.get(k);
				if (pw == null && old != null) {
					pw = SESSION.get(old);
					if (pw == null && k.savePassword) {
						pw = securePassword(old);
					}
				}
				if (old != null && !old.equals(k.name)) {
					SESSION.remove(old);
					setSecurePassword(old, null);
				}
				if (pw != null) {
					SESSION.put(k.name, pw);
				}
				if (k.type != Type.POSTGIS || !k.savePassword) {
					setSecurePassword(k.name, null);
					k.savePassword = false;
				} else if (pw != null && !setSecurePassword(k.name, pw)) {
					k.savePassword = false;
					failed.add(k.name);
				}
			}
			saveConnections(list);
			chosen = current != null ? current.name : null;
			if (!failed.isEmpty()) {
				GeoAnalysis.info(getShell(), TITLE_CONNECTIONS,
						"The secure storage of Eclipse could not save the password of " + String.join(", ", failed) + ": it is asked once per session.");
			}
			super.okPressed();
		}
	}

	/** Asks the password of a PostGIS connection. */
	private static final class PasswordDialog extends Dialog {
		private final Connection connection;
		private Text text;
		private Button saveButton;
		String password;
		boolean save;

		PasswordDialog(Shell shell, Connection c) {
			super(shell);
			connection = c;
		}

		@Override
		protected void configureShell(Shell s) {
			super.configureShell(s);
			s.setText("Password of " + connection.name);
		}

		@Override
		protected Control createDialogArea(Composite parent) {
			Composite c = (Composite) super.createDialogArea(parent);
			c.setLayout(new GridLayout(2, false));
			Label info = new Label(c, SWT.WRAP);
			info.setText("The password of " + connection.describe() + ".\nEmpty: the password file of PostgreSQL (~/.pgpass) or no password.");
			info.setLayoutData(new GridData(SWT.FILL, SWT.TOP, true, false, 2, 1));
			new Label(c, SWT.NONE).setText("Password:");
			text = new Text(c, SWT.BORDER | SWT.PASSWORD);
			GridData td = new GridData(SWT.FILL, SWT.CENTER, true, false);
			td.widthHint = 220;
			text.setLayoutData(td);
			new Label(c, SWT.NONE);
			saveButton = new Button(c, SWT.CHECK);
			saveButton.setText("Save in the secure storage of Eclipse");
			return c;
		}

		@Override
		protected void createButtonsForButtonBar(Composite parent) {
			createButton(parent, IDialogConstants.OK_ID, "Connect", true);
			createButton(parent, IDialogConstants.CANCEL_ID, IDialogConstants.CANCEL_LABEL, false);
		}

		@Override
		protected void okPressed() {
			password = text.getText();
			save = saveButton.getSelection();
			super.okPressed();
		}
	}

	/** The code for R and Python (selectable text). */
	static final class CodeDialog extends Dialog {
		private final String code;

		CodeDialog(Shell shell, String code) {
			super(shell);
			this.code = code;
		}

		@Override
		protected boolean isResizable() {
			return true;
		}

		@Override
		protected void configureShell(Shell s) {
			super.configureShell(s);
			s.setText("R and Python Code");
		}

		@Override
		protected Control createDialogArea(Composite parent) {
			Composite c = (Composite) super.createDialogArea(parent);
			Text t = new Text(c, SWT.BORDER | SWT.MULTI | SWT.READ_ONLY | SWT.H_SCROLL | SWT.V_SCROLL);
			t.setText(code);
			t.setFont(org.eclipse.jface.resource.JFaceResources.getTextFont());
			GridData gd = new GridData(SWT.FILL, SWT.FILL, true, true);
			gd.widthHint = 640;
			gd.heightHint = 220;
			t.setLayoutData(gd);
			return c;
		}

		@Override
		protected void createButtonsForButtonBar(Composite parent) {
			createButton(parent, IDialogConstants.OK_ID, IDialogConstants.CLOSE_LABEL, true);
		}
	}
}

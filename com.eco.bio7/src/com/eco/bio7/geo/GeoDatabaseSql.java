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

import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import org.eclipse.core.runtime.IProgressMonitor;
import org.eclipse.core.runtime.IStatus;
import org.eclipse.core.runtime.Status;
import org.eclipse.core.runtime.jobs.Job;
import org.eclipse.jface.dialogs.MessageDialog;
import org.eclipse.jface.resource.JFaceResources;
import org.eclipse.swt.SWT;
import org.eclipse.swt.layout.GridData;
import org.eclipse.swt.layout.GridLayout;
import org.eclipse.swt.widgets.Button;
import org.eclipse.swt.widgets.Combo;
import org.eclipse.swt.widgets.Composite;
import org.eclipse.swt.widgets.Display;
import org.eclipse.swt.widgets.Label;
import org.eclipse.swt.widgets.Shell;
import org.eclipse.swt.widgets.Spinner;
import org.eclipse.swt.widgets.Text;

import com.eco.bio7.gdal.Feature;
import com.eco.bio7.gdal.Gdal;
import com.eco.bio7.gdal.GdalDataset;
import com.eco.bio7.gdal.VectorLayer;
import com.eco.bio7.gdal.ui.GdalActivation;

import ij.ImagePlus;
import ij.WindowManager;
import ij.measure.ResultsTable;

/**
 * The SQL console of the databases (PostGIS, SpatiaLite, GeoPackage): runs SQL
 * statements with a connection of {@link GeoDatabase}. The rows of a query are
 * shown as sheet of the Table view, a query with geometries can be opened as
 * map or as ROIs, commands report the number of changed rows. Statements which
 * delete data ask first; a test runs the statements in a transaction which is
 * rolled back. The statements can be written as R and Python code.
 */
final class GeoDatabaseSql {

	static final String TITLE = "SQL Console";
	private static final String PREF_HISTORY = "GEO_DATABASE_SQL_HISTORY", PREF_LIMIT = "GEO_DATABASE_SQL_LIMIT", PREF_TEXT = "GEO_DATABASE_SQL_TEXT";
	private static final int HISTORY = 30;
	/* The open console (one) */
	private static Shell open;

	private GeoDatabaseSql() {
	}

	/** Opens the console (not modal), or brings the open one to the front. */
	static void open(Shell parent) {
		if (!GdalActivation.ensureLoaded(parent)) {
			return;
		}
		if (open != null && !open.isDisposed()) {
			open.setMinimized(false);
			open.forceActive();
			return;
		}
		open = new Console(parent).shell;
		open.open();
	}

	/* ######################## Statements ######################## */

	/** The kind of a statement: a query (rows), a change of rows or another command. */
	enum Kind {
		QUERY, CHANGE, COMMAND
	}

	/**
	 * Splits SQL into statements at ";" (not in quotes, comments or dollar quoted
	 * bodies of PostgreSQL). Statements of comments only are left out.
	 */
	static List<String> split(String sql) {
		List<String> out = new ArrayList<String>();
		StringBuilder cur = new StringBuilder();
		int n = sql.length();
		int i = 0;
		while (i < n) {
			char ch = sql.charAt(i);
			if (ch == '\'' || ch == '"') {
				int j = i + 1;
				while (j < n) {
					if (sql.charAt(j) == ch) {
						if (j + 1 < n && sql.charAt(j + 1) == ch) {
							j += 2;
							continue;
						}
						break;
					}
					j++;
				}
				j = Math.min(n, j + 1);
				cur.append(sql, i, j);
				i = j;
			} else if (ch == '-' && i + 1 < n && sql.charAt(i + 1) == '-') {
				int j = sql.indexOf('\n', i);
				j = j < 0 ? n : j;
				cur.append(sql, i, j);
				i = j;
			} else if (ch == '/' && i + 1 < n && sql.charAt(i + 1) == '*') {
				int j = sql.indexOf("*/", i + 2);
				j = j < 0 ? n : j + 2;
				cur.append(sql, i, j);
				i = j;
			} else if (ch == '$') {
				Matcher m = Pattern.compile("\\$[A-Za-z_]*\\$").matcher(sql);
				if (m.find(i) && m.start() == i) {
					String tag = m.group();
					int j = sql.indexOf(tag, m.end());
					j = j < 0 ? n : j + tag.length();
					cur.append(sql, i, j);
					i = j;
				} else {
					cur.append(ch);
					i++;
				}
			} else if (ch == ';') {
				add(out, cur.toString());
				cur.setLength(0);
				i++;
			} else {
				cur.append(ch);
				i++;
			}
		}
		add(out, cur.toString());
		return out;
	}

	private static void add(List<String> out, String s) {
		if (!stripComments(s).isBlank()) {
			out.add(s.strip());
		}
	}

	/* The statement without its comments (quotes are kept) */
	private static String stripComments(String s) {
		return s.replaceAll("(?s)/\\*.*?\\*/", " ").replaceAll("--[^\\n]*", " ");
	}

	/* The first word of a statement (upper case) */
	private static String firstWord(String s) {
		Matcher m = Pattern.compile("[A-Za-z]+").matcher(stripComments(s));
		return m.find() ? m.group().toUpperCase(Locale.ROOT) : "";
	}

	static Kind kind(String s) {
		return switch (firstWord(s)) {
			case "SELECT", "WITH", "VALUES", "EXPLAIN", "SHOW", "PRAGMA", "TABLE" -> Kind.QUERY;
			case "INSERT", "UPDATE", "DELETE" -> Kind.CHANGE;
			default -> Kind.COMMAND;
		};
	}

	/** The reason to ask before the statement is run (it deletes data), null if none. */
	static String danger(String s) {
		String t = stripComments(s).replaceAll("'([^']|'')*'", "''").toUpperCase(Locale.ROOT).replaceAll("\\s+", " ").trim();
		String w = firstWord(s);
		if (w.equals("DROP")) {
			return "It deletes " + t.replaceAll("^DROP ([A-Z ]+?)( IF EXISTS)? .*", "$1").toLowerCase(Locale.ROOT) + ".";
		}
		if (w.equals("TRUNCATE")) {
			return "It deletes all rows of the table.";
		}
		if (w.equals("DELETE") && !t.contains(" WHERE ")) {
			return "It deletes all rows of the table (no WHERE).";
		}
		if (w.equals("UPDATE") && !t.contains(" WHERE ")) {
			return "It changes all rows of the table (no WHERE).";
		}
		if (w.equals("ALTER") && t.matches(".* DROP (COLUMN |CONSTRAINT )?.*")) {
			return "It deletes a part of the table.";
		}
		return null;
	}

	/* ######################## Running ######################## */

	/** The result of a statement. */
	record Result(String statement, Kind kind, List<String> columns, List<Object[]> rows, boolean more, boolean geometry, long changed, long millis) {
	}

	/* Stops reading the rows at the limit */
	private static final class Enough extends RuntimeException {
		private static final long serialVersionUID = 1L;

		Enough() {
			super(null, null, false, false);
		}
	}

	/* The database for SQL (also a GeoPackage with rasters only) */
	static GdalDataset openForSql(GeoDatabase.Connection c, String pw) {
		if (c.type == GeoDatabase.Type.GEOPACKAGE) {
			return Gdal.openForUpdate(c.file);
		}
		if (c.type == GeoDatabase.Type.FILEGDB) {
			return Gdal.openVectorForUpdate(c.file);
		}
		if (c.type == GeoDatabase.Type.DUCKDB) {
			return GeoDatabaseDuck.open(c);
		}
		return Gdal.openVectorForUpdate(GeoDatabase.gdalName(c, pw));
	}

	/** Runs a statement (the rows up to the limit). */
	static Result run(GdalDataset db, GeoDatabase.Connection c, String sql, int limit) {
		long t0 = System.currentTimeMillis();
		Kind kind = kind(sql);
		if (c.type == GeoDatabase.Type.FILEGDB) {
			return fileGdb(db, sql, limit, kind, t0);
		}
		if (c.type == GeoDatabase.Type.DUCKDB) {
			return duck(db, sql, limit, kind, t0);
		}
		if (kind == Kind.CHANGE) {
			long changed = -1;
			boolean pg = c.type == GeoDatabase.Type.POSTGIS;
			if (pg && !Pattern.compile("\\bRETURNING\\b", Pattern.CASE_INSENSITIVE).matcher(stripComments(sql)).find()) {
				/* The changed rows counted with a data-modifying WITH of PostgreSQL */
				try (VectorLayer r = db.executeSql("WITH bio_changed AS (" + sql + " RETURNING 1) SELECT count(*) AS n FROM bio_changed")) {
					changed = firstNumber(r);
				}
			} else if (pg) {
				/* With RETURNING: the returned rows are the changed rows */
				Result r = query(db, sql, limit, kind, t0);
				return new Result(r.statement(), r.kind(), r.columns(), r.rows(), r.more(), r.geometry(), r.more() ? -1 : r.rows().size(), r.millis());
			} else {
				/* GDAL deletes all rows of "DELETE FROM table" its own way (changes() is then of another statement) */
				Matcher all = Pattern.compile("(?is)\\s*DELETE\\s+FROM\\s+(\"[^\"]+\"|[\\w.]+)\\s*").matcher(stripComments(sql));
				if (all.matches()) {
					try (VectorLayer r = db.executeSql("SELECT count(*) FROM " + all.group(1))) {
						changed = firstNumber(r);
					} catch (RuntimeException e) {
						changed = -1;
					}
					exec(db, sql);
					return new Result(sql, kind, List.of(), List.of(), false, false, changed, System.currentTimeMillis() - t0);
				}
				exec(db, sql);
				/* SQLite: the rows changed by the last statement of the connection */
				try (VectorLayer r = db.executeSql("SELECT changes()", "SQLITE")) {
					changed = firstNumber(r);
				} catch (RuntimeException e) {
					changed = -1;
				}
			}
			return new Result(sql, kind, List.of(), List.of(), false, false, changed, System.currentTimeMillis() - t0);
		}
		return query(db, sql, limit, kind, t0);
	}

	/*
	 * A File Geodatabase: queries in the SQLite dialect of GDAL (the SQL of GDAL
	 * has no GROUP BY), the commands of the SQL of GDAL; no UPDATE, INSERT, DELETE
	 */
	private static Result fileGdb(GdalDataset db, String sql, int limit, Kind kind, long t0) {
		if (kind == Kind.CHANGE) {
			throw new RuntimeException("A File Geodatabase has no " + firstWord(sql)
					+ " in GDAL: queries (SELECT) and the commands of GDAL (e.g. CREATE INDEX idx ON table(column), DROP TABLE, ALTER TABLE table ADD COLUMN name type, ALTER TABLE table DROP COLUMN name, REPACK).");
		}
		if (kind == Kind.QUERY) {
			return query(db, sql, limit, kind, t0, "SQLITE");
		}
		exec(db, sql);
		return new Result(sql, kind, List.of(), List.of(), false, false, -1, System.currentTimeMillis() - t0);
	}

	/*
	 * DuckDB: every statement gives a result (commands the changed rows as
	 * "Count"); geometries come as WKB (binary) and are shown as WKT
	 */
	private static Result duck(GdalDataset db, String sql, int limit, Kind kind, long t0) {
		Result r = query(db, sql, limit, kind, t0);
		if (kind != Kind.QUERY && r.columns().size() == 1 && r.columns().get(0).equals("Count") && r.rows().size() == 1 && r.rows().get(0)[0] instanceof Number n) {
			return new Result(sql, kind, List.of(), List.of(), false, false, n.longValue(), r.millis());
		}
		/* A command without changed rows: only "Success" */
		if (kind != Kind.QUERY && r.columns().size() == 1 && r.columns().get(0).equals("Success") && r.rows().size() <= 1) {
			return new Result(sql, kind, List.of(), List.of(), false, false, -1, r.millis());
		}
		if (r.geometry() || r.rows().isEmpty()) {
			return r;
		}
		/* The first column of WKB only: the geometry */
		int n = r.columns().size();
		for (int col = 0; col < n; col++) {
			boolean wkb = true, any = false;
			for (Object[] row : r.rows()) {
				if (row[col] == null) {
					continue;
				}
				if (!(row[col] instanceof byte[] b) || GeoDatabaseDuck.wkt(b) == null) {
					wkb = false;
					break;
				}
				any = true;
			}
			if (!wkb || !any) {
				continue;
			}
			List<String> cols = new ArrayList<String>(r.columns());
			cols.remove(col);
			List<Object[]> rows = new ArrayList<Object[]>();
			for (Object[] row : r.rows()) {
				Object[] o = new Object[n];
				for (int i = 0, j = 0; i < n; i++) {
					if (i != col) {
						o[j++] = row[i];
					}
				}
				o[n - 1] = row[col] == null ? null : GeoDatabaseDuck.wkt((byte[]) row[col]);
				rows.add(o);
			}
			cols.add("geometry (WKT)");
			return new Result(sql, kind, cols, rows, r.more(), true, -1, r.millis());
		}
		return r;
	}

	/** Whether the statements can be run in a transaction which is rolled back. */
	static boolean canTest(GeoDatabase.Connection c) {
		return c == null || c.type != GeoDatabase.Type.FILEGDB;
	}

	private static Result query(GdalDataset db, String sql, int limit, Kind kind, long t0) {
		return query(db, sql, limit, kind, t0, null);
	}

	private static Result query(GdalDataset db, String sql, int limit, Kind kind, long t0, String dialect) {
		try (VectorLayer r = db.executeSql(sql, dialect)) {
			if (r == null) {
				return new Result(sql, kind, List.of(), List.of(), false, false, -1, System.currentTimeMillis() - t0);
			}
			List<String> cols = new ArrayList<String>(r.fieldNames());
			/* The column of the feature ids (GDAL takes it out of the fields, e.g. the integer primary key) */
			String fid = r.fidColumn();
			boolean withFid = fid != null && !cols.contains(fid);
			if (withFid) {
				cols.add(0, fid);
			}
			List<Object[]> rows = new ArrayList<Object[]>();
			boolean[] geometry = new boolean[1];
			boolean more = false;
			try {
				r.forEach(f -> {
					if (rows.size() >= limit) {
						throw new Enough();
					}
					rows.add(row(f, cols, withFid));
					if (f.wkt() != null) {
						geometry[0] = true;
					}
				});
			} catch (RuntimeException e) {
				/* The stop at the limit (forEach wraps it in a GdalException) */
				if (!(e instanceof Enough) && !(e.getCause() instanceof Enough)) {
					throw e;
				}
				more = true;
			}
			if (geometry[0]) {
				cols.add("geometry (WKT)");
			}
			return new Result(sql, kind, cols, rows, more, geometry[0], -1, System.currentTimeMillis() - t0);
		}
	}

	private static Object[] row(Feature f, List<String> cols, boolean withFid) {
		Object[] o = new Object[cols.size() + 1];
		Map<String, Object> a = f.attributes();
		for (int i = 0; i < cols.size(); i++) {
			o[i] = i == 0 && withFid ? (Object) f.fid() : a.get(cols.get(i));
		}
		String wkt = f.wkt();
		o[cols.size()] = wkt == null ? null : wkt.length() > 2000 ? wkt.substring(0, 2000) + "..." : wkt;
		return o;
	}

	/*
	 * The message of an error without the cursor of GDAL around a query of
	 * PostgreSQL ("DECLARE executeSQLCursor CURSOR for ..."), the mark below the
	 * line moved with it
	 */
	static String clean(String m) {
		if (m == null) {
			return null;
		}
		String cursor = "DECLARE executeSQLCursor CURSOR for ";
		String[] lines = m.split("\n", -1);
		StringBuilder b = new StringBuilder();
		int shift = 0;
		for (String l : lines) {
			int i = l.indexOf(cursor);
			if (i >= 0) {
				l = l.substring(0, i) + l.substring(i + cursor.length());
				shift = cursor.length();
			} else if (shift > 0 && l.trim().equals("^")) {
				int caret = l.indexOf('^');
				l = " ".repeat(Math.max(0, caret - shift)) + "^";
				shift = 0;
			}
			b.append(b.length() > 0 ? "\n" : "").append(l);
		}
		return b.toString().strip();
	}

	private static void exec(GdalDataset db, String sql) {
		try (VectorLayer r = db.executeSql(sql)) {
			if (r != null) {
				r.forEach(f -> {
				});
			}
		}
	}

	private static long firstNumber(VectorLayer r) {
		if (r == null) {
			return -1;
		}
		long[] n = { -1 };
		r.forEach(f -> {
			if (n[0] < 0) {
				for (Object v : f.attributes().values()) {
					if (v instanceof Number num) {
						n[0] = num.longValue();
						break;
					}
				}
			}
		});
		return n[0];
	}

	/** The rows as results table (numbers as numbers, large integers and texts as text). */
	static ResultsTable table(Result r) {
		ResultsTable rt = new ResultsTable();
		rt.showRowNumbers(false);
		int n = r.columns().size();
		for (Object[] row : r.rows()) {
			rt.incrementCounter();
			for (int i = 0; i < n; i++) {
				/* The last column holds the geometry (only if there are geometries) */
				Object v = i < n - (r.geometry() ? 1 : 0) ? row[i] : row[row.length - 1];
				String col = r.columns().get(i);
				if (v instanceof Double || v instanceof Float || (v instanceof Number num && Math.abs(num.longValue()) < (1L << 52))) {
					rt.addValue(col, ((Number) v).doubleValue());
				} else {
					rt.addValue(col, v == null ? "" : v instanceof byte[] b ? "(binary, " + b.length + " bytes)" : v.toString());
				}
			}
		}
		return rt;
	}

	/* ######################## Code ######################## */

	/** R (DBI) and Python code which runs the statements with the connection. */
	static String code(GeoDatabase.Connection c, String sql, boolean spatial) {
		String q = sql.strip().replace("\\", "\\\\").replace("\"", "\\\"");
		boolean query = kind(sql) == Kind.QUERY;
		StringBuilder s = new StringBuilder();
		if (!c.isFile()) {
			s.append("# The password: in the password file of PostgreSQL (~/.pgpass, on Windows %APPDATA%\\postgresql\\pgpass.conf)\n");
			s.append("# or in the environment variable PGPASSWORD (not in the script).\n\n");
		}
		String file = c.isFile() ? c.file.replace("\\", "/").replace("\"", "\\\"") : null;
		if (c.type == GeoDatabase.Type.DUCKDB) {
			return GeoDatabaseDuck.code(c, sql);
		}
		if (c.type == GeoDatabase.Type.FILEGDB) {
			String file0 = c.file.replace("\\", "/").replace("\"", "\\\"");
			s.append("# R (sf): the SQL of GDAL (no GROUP BY: read the table and summarize it in R)\n");
			s.append("x <- sf::st_read(\"").append(file0).append("\", query = \"").append(q).append("\")\n\n");
			s.append("# Python (geopandas with pyogrio): the SQLite dialect of GDAL\n");
			s.append("import geopandas as gpd\nx = gpd.read_file(\"").append(file0).append("\", sql=\"").append(q).append("\", sql_dialect=\"SQLITE\")\n");
			return s.toString();
		}
		s.append("# R (DBI").append(spatial ? ", sf" : "").append(")\nlibrary(DBI)\n");
		if (c.isFile()) {
			s.append("con <- dbConnect(RSQLite::SQLite(), \"").append(file).append("\")\n");
		} else {
			s.append("con <- dbConnect(RPostgres::Postgres(), host = \"").append(c.host).append("\", port = ").append(c.port).append(", dbname = \"").append(c.database)
					.append("\", user = \"").append(c.user).append("\")\n");
		}
		if (spatial) {
			s.append("x <- sf::st_read(con, query = \"").append(q).append("\")\n");
		} else if (query) {
			s.append("x <- dbGetQuery(con, \"").append(q).append("\")\n");
		} else {
			s.append("n <- dbExecute(con, \"").append(q).append("\")\n");
		}
		s.append("dbDisconnect(con)\n\n");
		s.append("# Python\n");
		if (c.isFile()) {
			s.append("import sqlite3\ncon = sqlite3.connect(\"").append(file).append("\")\n");
			if (spatial) {
				s.append("import geopandas as gpd\nx = gpd.read_file(\"").append(file).append("\", sql=\"").append(q).append("\")\n");
			} else if (query) {
				s.append("import pandas as pd\nx = pd.read_sql(\"").append(q).append("\", con)\n");
			} else {
				s.append("n = con.execute(\"").append(q).append("\").rowcount\ncon.commit()\n");
			}
		} else {
			s.append("import psycopg\ncon = psycopg.connect(host=\"").append(c.host).append("\", port=").append(c.port).append(", dbname=\"").append(c.database)
					.append("\", user=\"").append(c.user).append("\")\n");
			if (spatial) {
				s.append("import geopandas as gpd\nx = gpd.read_postgis(\"").append(q).append("\", con, geom_col=\"geom\")  # the name of the geometry column\n");
			} else if (query) {
				s.append("import pandas as pd\nx = pd.read_sql(\"").append(q).append("\", con)\n");
			} else {
				s.append("n = con.execute(\"").append(q).append("\").rowcount\ncon.commit()\n");
			}
		}
		s.append("con.close()\n");
		return s.toString();
	}

	/* ######################## History ######################## */

	static List<String> history() {
		List<String> l = new ArrayList<String>();
		for (String s : GeoDatabase.store().getString(PREF_HISTORY).split("\t")) {
			if (!s.isEmpty()) {
				l.add(GeoDatabase.dec(s));
			}
		}
		return l;
	}

	static void remember(String sql) {
		List<String> l = history();
		l.remove(sql);
		l.add(0, sql);
		StringBuilder b = new StringBuilder();
		for (int i = 0; i < Math.min(HISTORY, l.size()); i++) {
			b.append(i > 0 ? "\t" : "").append(GeoDatabase.enc(l.get(i)));
		}
		GeoDatabase.store().setValue(PREF_HISTORY, b.toString());
	}

	/* ######################## The console ######################## */

	private static final class Console {
		final Shell shell;
		private final GeoDatabase.ConnectionRow row;
		private Text sqlText;
		private Combo historyCombo;
		private final Spinner limit;
		private Button test;
		private final Button runButton, mapButton, roisButton;
		private final Label status;
		private List<String> history;
		private volatile Job job;
		/* The last query with geometries and its connection (for the map and the ROIs) */
		private String spatialSql;
		private GeoDatabase.Connection spatialConnection;
		private String spatialPassword;

		Console(Shell parent) {
			shell = new Shell(parent.getDisplay(), SWT.SHELL_TRIM | SWT.MODELESS);
			shell.setText(TITLE + " (PostGIS, SpatiaLite, GeoPackage)");
			shell.setLayout(new GridLayout(3, false));
			shell.addListener(SWT.Dispose, e -> {
				GeoDatabase.store().setValue(PREF_TEXT, sqlText.getText());
				if (job != null) {
					job.cancel();
				}
			});

			row = new GeoDatabase.ConnectionRow(shell, 3, () -> updateTest());

			new Label(shell, SWT.NONE).setText("History:");
			historyCombo = new Combo(shell, SWT.READ_ONLY);
			historyCombo.setLayoutData(new GridData(SWT.FILL, SWT.CENTER, true, false, 2, 1));
			historyCombo.setToolTipText("The last statements run (the latest first)");
			historyCombo.addListener(SWT.Selection, e -> {
				int i = historyCombo.getSelectionIndex();
				if (i >= 0 && i < history.size()) {
					sqlText.setText(history.get(i));
				}
			});

			Label l = new Label(shell, SWT.NONE);
			l.setText("SQL:");
			l.setLayoutData(new GridData(SWT.LEFT, SWT.TOP, false, false));
			sqlText = new Text(shell, SWT.BORDER | SWT.MULTI | SWT.WRAP | SWT.V_SCROLL);
			sqlText.setFont(JFaceResources.getTextFont());
			GridData gd = new GridData(SWT.FILL, SWT.FILL, true, true, 2, 1);
			gd.widthHint = 620;
			gd.heightHint = 180;
			sqlText.setLayoutData(gd);
			sqlText.setMessage("e.g. SELECT species, count(*) FROM trees GROUP BY species;  Several statements separated by ;  " + (SWT.getPlatform().equals("cocoa") ? "Cmd" : "Ctrl")
					+ "+Enter runs the selection or all");
			sqlText.setToolTipText("The statements (separated by ;). With a selection only the selected text is run.");
			sqlText.setText(GeoDatabase.store().getString(PREF_TEXT));
			sqlText.addListener(SWT.KeyDown, e -> {
				if ((e.keyCode == SWT.CR || e.keyCode == SWT.KEYPAD_CR) && (e.stateMask & SWT.MOD1) != 0) {
					e.doit = false;
					run();
				}
			});

			new Label(shell, SWT.NONE);
			Composite opts = new Composite(shell, SWT.NONE);
			GridLayout ol = new GridLayout(4, false);
			ol.marginWidth = 0;
			ol.marginHeight = 0;
			opts.setLayout(ol);
			opts.setLayoutData(new GridData(SWT.FILL, SWT.CENTER, true, false, 2, 1));
			new Label(opts, SWT.NONE).setText("Rows at most:");
			limit = new Spinner(opts, SWT.BORDER);
			limit.setValues(10000, 1, 10000000, 0, 1000, 10000);
			int saved = GeoDatabase.store().getInt(PREF_LIMIT);
			if (saved > 0) {
				limit.setSelection(saved);
			}
			limit.setToolTipText("The rows of a query shown in the Table view (at most)");
			test = new Button(opts, SWT.CHECK);
			test.setText("Test only (rolled back)");
			test.setToolTipText("Runs the statements in a transaction which is rolled back at the end: the results and the changed rows are shown, nothing is kept");
			GridData tg = new GridData();
			tg.horizontalIndent = 16;
			test.setLayoutData(tg);
			new Label(opts, SWT.NONE);

			new Label(shell, SWT.NONE);
			status = new Label(shell, SWT.WRAP);
			GridData sg = new GridData(SWT.FILL, SWT.CENTER, true, false, 2, 1);
			sg.widthHint = 620;
			sg.heightHint = Math.max(40, status.computeSize(SWT.DEFAULT, SWT.DEFAULT).y * 3);
			status.setLayoutData(sg);
			status.setText("The rows of a query are shown in the Table view (a sheet per query).");

			Composite buttons = new Composite(shell, SWT.NONE);
			GridLayout bl = new GridLayout(6, false);
			bl.marginWidth = 0;
			buttons.setLayout(bl);
			buttons.setLayoutData(new GridData(SWT.FILL, SWT.CENTER, true, false, 3, 1));
			Button code = new Button(buttons, SWT.PUSH);
			code.setText("R and Python Code...");
			code.setToolTipText("The statements as R code (DBI, sf) and Python code (pandas, geopandas) with this connection");
			code.addListener(SWT.Selection, e -> {
				GeoDatabase.Connection c = row.selected();
				String s = statementsText();
				if (c == null || s.isBlank()) {
					GeoAnalysis.info(shell, TITLE, "Choose a connection and write a statement first.");
					return;
				}
				new GeoDatabase.CodeDialog(shell, code(c, s, s.equals(spatialSql))).open();
			});
			mapButton = new Button(buttons, SWT.PUSH);
			mapButton.setText("Open as Map");
			mapButton.setToolTipText("The last query with geometries as vector map (all rows)");
			mapButton.addListener(SWT.Selection, e -> openSpatial(false));
			roisButton = new Button(buttons, SWT.PUSH);
			roisButton.setText("As ROIs");
			roisButton.setToolTipText("The last query with geometries as ROIs of the current georeferenced image (all rows)");
			roisButton.addListener(SWT.Selection, e -> openSpatial(true));
			mapButton.setEnabled(false);
			roisButton.setEnabled(false);
			Label fill = new Label(buttons, SWT.NONE);
			fill.setLayoutData(new GridData(SWT.FILL, SWT.CENTER, true, false));
			runButton = new Button(buttons, SWT.PUSH);
			runButton.setText("Run");
			runButton.setToolTipText("Runs the selected text or all statements (" + (SWT.getPlatform().equals("cocoa") ? "Cmd" : "Ctrl") + "+Enter)");
			runButton.addListener(SWT.Selection, e -> run());
			shell.setDefaultButton(null);
			Button close = new Button(buttons, SWT.PUSH);
			close.setText("Close");
			close.addListener(SWT.Selection, e -> shell.close());

			fillHistory();
			updateTest();
			shell.pack();
			org.eclipse.swt.graphics.Rectangle p = parent.getBounds();
			org.eclipse.swt.graphics.Point s = shell.getSize();
			shell.setLocation(p.x + Math.max(0, (p.width - s.x) / 2), p.y + Math.max(0, (p.height - s.y) / 3));
		}

		/* "Test only" for databases with transactions */
		private void updateTest() {
			if (test == null || test.isDisposed()) {
				return;
			}
			boolean can = canTest(row.selected());
			test.setEnabled(can);
			if (!can) {
				test.setSelection(false);
			}
			test.setToolTipText(can ? "Runs the statements in a transaction which is rolled back at the end: the results and the changed rows are shown, nothing is kept"
					: "Not with this database (no transactions in GDAL)");
		}

		private void fillHistory() {
			history = history();
			historyCombo.removeAll();
			for (String h : history) {
				String one = h.replaceAll("\\s+", " ");
				historyCombo.add(one.length() > 100 ? one.substring(0, 100) + "..." : one);
			}
		}

		private String statementsText() {
			String sel = sqlText.getSelectionText();
			return sel.isBlank() ? sqlText.getText() : sel;
		}

		private void message(String text, boolean error) {
			if (status.isDisposed()) {
				return;
			}
			status.setForeground(error ? shell.getDisplay().getSystemColor(SWT.COLOR_RED) : null);
			status.setText(text);
			status.setToolTipText(text);
		}

		private void run() {
			if (job != null) {
				return;
			}
			GeoDatabase.Connection c = row.selected();
			String text = statementsText();
			List<String> statements = split(text);
			if (statements.isEmpty()) {
				message("No statement.", true);
				return;
			}
			boolean testOnly = test.getSelection();
			if (!testOnly) {
				for (String s : statements) {
					String why = danger(s);
					if (why != null) {
						String one = s.replaceAll("\\s+", " ");
						if (!MessageDialog.openQuestion(shell, TITLE, "Run this statement?\n\n" + (one.length() > 300 ? one.substring(0, 300) + "..." : one) + "\n\n" + why
								+ " This can't be undone.\n(\"Test only\" runs it in a transaction which is rolled back.)")) {
							return;
						}
					}
				}
			}
			String pw = GeoDatabase.ready(shell, c, TITLE);
			if (pw == null) {
				return;
			}
			remember(text.strip());
			fillHistory();
			int max = limit.getSelection();
			GeoDatabase.store().setValue(PREF_LIMIT, max);
			runButton.setEnabled(false);
			message("Running " + (statements.size() == 1 ? "the statement" : statements.size() + " statements") + " (" + c.describe() + ")...", false);
			Display display = shell.getDisplay();
			job = new Job("GDAL: " + TITLE + " (" + c.describe() + ")") {
				@Override
				protected IStatus run(IProgressMonitor monitor) {
					monitor.beginTask(TITLE, statements.size());
					List<String> report = new ArrayList<String>();
					List<Result> shown = new ArrayList<Result>();
					String error = null;
					try (GdalDataset db = openForSql(c, pw)) {
						if (testOnly) {
							exec(db, "BEGIN");
						}
						try {
							int i = 0;
							for (String s : statements) {
								if (monitor.isCanceled()) {
									report.add("Stopped.");
									break;
								}
								i++;
								try {
									Result r = GeoDatabaseSql.run(db, c, s, max);
									report.add(describe(r, i, statements.size()));
									if (!r.columns().isEmpty() || (r.kind() == Kind.QUERY)) {
										shown.add(r);
									}
								} catch (RuntimeException e) {
									String m = clean(GeoDatabase.masked(e, pw).getMessage());
									error = (statements.size() > 1 ? "Statement " + i + ": " : "") + (m == null ? e.toString() : m)
											+ (i > 1 && !testOnly ? "\n(The statements before it were run.)" : "");
									break;
								}
								monitor.worked(1);
							}
						} finally {
							if (testOnly) {
								try {
									exec(db, "ROLLBACK");
									report.add("Rolled back: nothing was kept.");
								} catch (RuntimeException e) {
									report.add("The rollback failed: " + GeoDatabase.masked(e, pw).getMessage());
								}
							}
							if (c.type == GeoDatabase.Type.DUCKDB) {
								/* The file free for other programs */
								GeoDatabaseDuck.release(db);
							}
						}
					} catch (RuntimeException | LinkageError e) {
						String m = GeoDatabase.masked(e, pw).getMessage();
						error = m == null ? e.toString() : m;
					} finally {
						monitor.done();
					}
					String err = error;
					display.asyncExec(() -> finished(c, pw, report, shown, err));
					return Status.OK_STATUS;
				}
			};
			job.setUser(false);
			job.schedule();
		}

		private String describe(Result r, int i, int count) {
			String p = count > 1 ? i + ": " : "";
			String ms = " (" + r.millis() + " ms)";
			return switch (r.kind()) {
				case CHANGE -> p + firstWord(r.statement()) + (r.changed() >= 0 ? ": " + r.changed() + (r.changed() == 1 ? " row" : " rows") + " changed" : ": done")
						+ (r.columns().isEmpty() ? "" : ", " + rows(r)) + ms;
				case QUERY -> p + (r.columns().isEmpty() ? "no rows" : rows(r)) + (r.geometry() ? ", with geometries" : "") + ms;
				default -> p + firstWord(r.statement()) + ": done" + ms;
			};
		}

		private static String rows(Result r) {
			int n = r.rows().size();
			return r.more() ? "the first " + n + " rows (more exist)" : n + (n == 1 ? " row" : " rows");
		}

		private void finished(GeoDatabase.Connection c, String pw, List<String> report, List<Result> shown, String error) {
			job = null;
			if (shell.isDisposed()) {
				return;
			}
			runButton.setEnabled(true);
			/* A sheet per query: "SQL" or "SQL 2", "SQL 3", ... */
			int k = 0;
			Result spatial = null;
			for (Result r : shown) {
				if (r.columns().isEmpty()) {
					continue;
				}
				k++;
				GeoTable.show(table(r), k == 1 ? "SQL" : "SQL " + k);
				if (r.geometry() && r.kind() == Kind.QUERY) {
					spatial = r;
				}
			}
			if (spatial != null) {
				spatialSql = spatial.statement();
				spatialConnection = c;
				spatialPassword = pw;
			}
			mapButton.setEnabled(spatialSql != null);
			roisButton.setEnabled(spatialSql != null);
			String text = String.join("\n", report);
			if (error != null) {
				message((text.isEmpty() ? "" : text + "\n") + error, true);
			} else {
				message(text, false);
			}
			System.out.println("Geo: " + TITLE + " (" + c.describe() + "): " + text.replace("\n", "; ") + (error != null ? "; " + error.replace("\n", " ") : ""));
		}

		/* The last query with geometries as map or ROIs (all rows, through a temporary GeoPackage) */
		private void openSpatial(boolean asRois) {
			if (spatialSql == null) {
				return;
			}
			ImagePlus imp = WindowManager.getCurrentImage();
			if (asRois && (imp == null || GdalExport.geoTransform(imp) == null)) {
				GeoAnalysis.info(shell, TITLE, "Open a georeferenced image first.");
				return;
			}
			GeoDatabase.Connection c = spatialConnection;
			String pw = spatialPassword, sql = spatialSql;
			GdalHandler.run("Load an SQL query of " + c.describe(), shell, () -> {
				Map<String, Long> counts = new LinkedHashMap<String, Long>();
				Path file;
				try {
					file = GeoDatabase.extract(c, pw, List.of(), sql, null, null, null, counts);
				} catch (RuntimeException e) {
					throw GeoDatabase.masked(e, pw);
				}
				long total = counts.values().stream().mapToLong(Long::longValue).sum();
				Display.getDefault().asyncExec(() -> {
					if (total == 0) {
						GeoAnalysis.info(shell, TITLE, "The query has no features.");
					} else if (asRois) {
						GdalHandler.vectorRois(shell, imp, file, false);
					} else {
						GdalHandler.vectorMap(shell, file, false);
					}
				});
			});
		}
	}
}

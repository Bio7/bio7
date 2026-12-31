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
import java.util.HexFormat;
import java.util.List;
import java.util.Map;

import com.eco.bio7.gdal.GdalBand;
import com.eco.bio7.gdal.GdalDataType;
import com.eco.bio7.gdal.GdalDataset;
import com.eco.bio7.gdal.VectorLayer;

/**
 * Writes a raster into a table of PostGIS (the extension postgis_raster), like
 * raster2pgsql: tiles in the raster format of PostGIS (WKB) inserted with SQL,
 * then a spatial index, the raster constraints and optionally overviews. No
 * GDAL drivers are needed on the server.
 */
final class GeoDatabaseRaster {

	/* The size of an INSERT statement (the hex text of the tiles) */
	private static final int STATEMENT = 8 << 20;
	/* The factors of the overviews */
	static final int[] OVERVIEWS = { 2, 4, 8 };

	private GeoDatabaseRaster() {
	}

	/** The result: the number of tiles and the overview tables. */
	record Result(int tiles, List<String> overviews) {
	}

	/**
	 * Writes the bands of a raster dataset (e.g., an image in memory) into a table.
	 *
	 * @param db        the database (opened for update with the PostgreSQL driver)
	 * @param src       the raster (with geotransform)
	 * @param schema    the schema of the table
	 * @param table     the name of the table (lower case letters, digits and _)
	 * @param srid      the coordinate system (EPSG code)
	 * @param tile      the size of the tiles (pixels)
	 * @param mode      new (an existing table is an error), overwritten or appended
	 * @param overviews with overview tables (factors 2, 4, 8)
	 */
	static Result write(GdalDataset db, GdalDataset src, String schema, String table, int srid, int tile, GeoDatabase.Mode mode, boolean overviews) {
		double[] gt = src.geoTransform();
		if (gt == null) {
			throw new RuntimeException("The raster has no georeference.");
		}
		String q = ident(schema) + "." + ident(table);
		boolean exists = count(db, "SELECT count(*) FROM information_schema.tables WHERE table_schema = " + literal(schema) + " AND table_name = " + literal(table)) > 0;
		if (exists && mode == GeoDatabase.Mode.CREATE) {
			throw new RuntimeException("The table " + schema + "." + table + " exists.\nChoose another name, or overwrite or append to the table.");
		}
		if (exists && mode == GeoDatabase.Mode.OVERWRITE) {
			for (int f : OVERVIEWS) {
				exec(db, "DROP TABLE IF EXISTS " + ident(schema) + "." + ident("o_" + f + "_" + table));
			}
			exec(db, "DROP TABLE " + q);
			exists = false;
		}
		if (exists) {
			/* Appended: the constraints are added again for all tiles */
			try {
				perform(db, "DropRasterConstraints(" + literal(schema) + "::name, " + literal(table) + "::name, 'rast'::name)");
			} catch (RuntimeException e) {
				/* No constraints */
			}
		} else {
			exec(db, "CREATE TABLE " + q + " (rid serial PRIMARY KEY, rast raster)");
		}
		int w = src.width(), h = src.height(), n = src.bandCount();
		GdalBand[] bands = new GdalBand[n];
		for (int b = 0; b < n; b++) {
			bands[b] = src.band(b + 1);
		}
		HexFormat hex = HexFormat.of();
		StringBuilder sql = new StringBuilder();
		String insert = "INSERT INTO " + q + " (rast) VALUES ";
		int tiles = 0;
		for (int ty = 0; ty < h; ty += tile) {
			for (int tx = 0; tx < w; tx += tile) {
				int tw = Math.min(tile, w - tx), th = Math.min(tile, h - ty);
				byte[] wkb = wkb(bands, gt, srid, tx, ty, tw, th);
				sql.append(sql.length() == 0 ? insert : ",").append("('").append(hex.formatHex(wkb)).append("'::raster)");
				tiles++;
				if (sql.length() > STATEMENT) {
					exec(db, sql.toString());
					sql.setLength(0);
				}
			}
		}
		if (sql.length() > 0) {
			exec(db, sql.toString());
		}
		exec(db, "CREATE INDEX IF NOT EXISTS " + ident(table + "_rast_gist") + " ON " + q + " USING gist (ST_ConvexHull(rast))");
		perform(db, "AddRasterConstraints(" + literal(schema) + "::name, " + literal(table) + "::name, 'rast'::name)");
		List<String> made = new java.util.ArrayList<String>();
		if (overviews) {
			for (int f : OVERVIEWS) {
				if (w / f < 1 || h / f < 1) {
					break;
				}
				if (mode == GeoDatabase.Mode.APPEND) {
					exec(db, "DROP TABLE IF EXISTS " + ident(schema) + "." + ident("o_" + f + "_" + table));
				}
				perform(db, "ST_CreateOverview(" + literal(q) + "::regclass, 'rast'::name, " + f + ")");
				made.add("o_" + f + "_" + table);
			}
		}
		exec(db, "ANALYZE " + q);
		return new Result(tiles, made);
	}

	/* A tile in the raster format of PostGIS (version 0, little endian) */
	static byte[] wkb(GdalBand[] bands, double[] gt, int srid, int x, int y, int w, int h) {
		int size = 61;
		for (GdalBand b : bands) {
			int bytes = pixelBytes(b.dataType());
			size += 1 + bytes + w * h * bytes;
		}
		ByteBuffer buf = ByteBuffer.allocate(size).order(ByteOrder.LITTLE_ENDIAN);
		buf.put((byte) 1).putShort((short) 0).putShort((short) bands.length);
		/* Scale, upper left corner of the tile, skew */
		buf.putDouble(gt[1]).putDouble(gt[5]);
		buf.putDouble(gt[0] + x * gt[1] + y * gt[2]).putDouble(gt[3] + x * gt[4] + y * gt[5]);
		buf.putDouble(gt[2]).putDouble(gt[4]);
		buf.putInt(srid).putShort((short) w).putShort((short) h);
		for (GdalBand b : bands) {
			GdalDataType t = b.dataType();
			Double nd = b.noData();
			buf.put((byte) (pixelType(t) | (nd != null ? 0x40 : 0)));
			double v = nd == null ? 0 : nd;
			switch (t) {
				case BYTE, INT8 -> buf.put((byte) (long) v);
				case UINT16, INT16 -> buf.putShort((short) (long) v);
				case UINT32, INT32 -> buf.putInt((int) (long) v);
				case FLOAT32 -> buf.putFloat((float) v);
				default -> buf.putDouble(v);
			}
			switch (t) {
				case BYTE, INT8 -> buf.put(b.readBytes(x, y, w, h));
				case UINT16, INT16 -> {
					for (short s : b.readShorts(x, y, w, h)) {
						buf.putShort(s);
					}
				}
				case UINT32, INT32 -> {
					for (int i : b.readInts(x, y, w, h)) {
						buf.putInt(i);
					}
				}
				case FLOAT32 -> {
					for (float f : b.readFloats(x, y, w, h)) {
						buf.putFloat(f);
					}
				}
				default -> {
					for (double d : b.readDoubles(x, y, w, h)) {
						buf.putDouble(d);
					}
				}
			}
		}
		return buf.array();
	}

	/* The pixel types of PostGIS: 8BSI 3, 8BUI 4, 16BSI 5, 16BUI 6, 32BSI 7, 32BUI 8, 32BF 10, 64BF 11 */
	private static int pixelType(GdalDataType t) {
		return switch (t) {
			case INT8 -> 3;
			case BYTE -> 4;
			case INT16 -> 5;
			case UINT16 -> 6;
			case INT32 -> 7;
			case UINT32 -> 8;
			case FLOAT32 -> 10;
			default -> 11;
		};
	}

	private static int pixelBytes(GdalDataType t) {
		return switch (t) {
			case BYTE, INT8 -> 1;
			case UINT16, INT16 -> 2;
			case UINT32, INT32, FLOAT32 -> 4;
			default -> 8;
		};
	}

	private static String ident(String s) {
		return "\"" + s.replace("\"", "\"\"") + "\"";
	}

	private static String literal(String s) {
		return "'" + s.replace("'", "''") + "'";
	}

	/* Calls a function once (not as a query with a cursor) */
	private static void perform(GdalDataset db, String call) {
		exec(db, "DO $$BEGIN PERFORM " + call + "; END$$");
	}

	/* Executes SQL (a long statement is not repeated in the message) */
	private static void exec(GdalDataset db, String sql) {
		try (VectorLayer r = db.executeSql(sql)) {
			if (r != null) {
				r.features();
			}
		} catch (RuntimeException e) {
			String m = e.getMessage() == null ? e.toString() : e.getMessage();
			if (sql.length() > 200) {
				m = m.replace(sql, sql.substring(0, 120) + "...");
			}
			throw new RuntimeException(m, e);
		}
	}

	private static long count(GdalDataset db, String sql) {
		try (VectorLayer r = db.executeSql(sql)) {
			if (r == null) {
				return 0;
			}
			for (com.eco.bio7.gdal.Feature f : r.features()) {
				for (Map.Entry<String, Object> e : f.attributes().entrySet()) {
					if (e.getValue() instanceof Number num) {
						return num.longValue();
					}
				}
			}
			return 0;
		}
	}
}

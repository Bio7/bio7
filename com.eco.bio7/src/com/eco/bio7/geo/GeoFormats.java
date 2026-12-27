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

/**
 * The file extensions of the raster and vector formats of GDAL for the file
 * dialogs (the formats a GDAL build reads depend on its drivers).
 */
final class GeoFormats {

	/* Raster: the name of a group and its extensions */
	static final String[][] RASTER = { //
			{ "GeoTIFF", "tif", "tiff", "TIF", "TIFF" }, //
			{ "Elevation", "asc", "dem", "hgt", "dt0", "dt1", "dt2", "bt", "ter", "hf2", "sigdem", "xyz" }, //
			{ "Climate and science", "nc", "grb", "grb2", "grib2", "h5", "hdf5", "fits" }, //
			{ "GIS rasters", "img", "vrt", "bil", "grd", "ers", "sdat", "rst", "map", "pix", "rsw", "mpr", "rel", "mrf", "lcp" }, //
			{ "Tiles and containers", "gpkg", "mbtiles" }, //
			{ "Imagery", "jp2", "j2k", "ntf", "cub", "lbl", "kap" }, //
			{ "Geoid and grid shifts", "gtx", "gsb", "byn" }, //
			{ "Images (with a world file)", "jpg", "jpeg", "png", "gif", "bmp", "webp", "jxl", "avif", "heic", "exr" } };

	/* Vector: the name of a group and its extensions */
	static final String[][] VECTOR = { //
			{ "GeoPackage, Shapefile, GeoJSON", "gpkg", "shp", "geojson", "json", "geojsonl", "geojsons", "topojson" }, //
			{ "KML, GML, GPX", "kml", "kmz", "gml", "gpx" }, //
			{ "FlatGeobuf, GeoParquet, SQLite", "fgb", "parquet", "sqlite", "db" }, //
			{ "MapInfo, DXF", "tab", "mif", "dxf" }, //
			{ "OpenStreetMap", "osm", "pbf" }, //
			{ "Tables with coordinates", "csv", "tsv", "txt" } };

	private GeoFormats() {
	}

	/** The filters of a file dialog: all formats, each group, all files. */
	static String[][] filters(String all, String[][] groups) {
		int n = groups.length + 2;
		String[] names = new String[n], patterns = new String[n];
		StringBuilder every = new StringBuilder();
		for (int i = 0; i < groups.length; i++) {
			StringBuilder p = new StringBuilder();
			for (int j = 1; j < groups[i].length; j++) {
				p.append(p.length() > 0 ? ";" : "").append("*.").append(groups[i][j]);
			}
			every.append(every.length() > 0 ? ";" : "").append(p);
			names[i + 1] = groups[i][0];
			patterns[i + 1] = p.toString();
		}
		names[0] = all;
		patterns[0] = every.toString();
		names[n - 1] = "All files";
		patterns[n - 1] = "*";
		return new String[][] { names, patterns };
	}
}

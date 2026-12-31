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
package com.eco.bio7.gdal;

import static java.lang.foreign.ValueLayout.ADDRESS;
import static java.lang.foreign.ValueLayout.JAVA_INT;

import java.lang.foreign.Arena;
import java.lang.foreign.FunctionDescriptor;
import java.lang.foreign.Linker;
import java.lang.foreign.MemorySegment;
import java.lang.invoke.MethodHandles;
import java.lang.invoke.MethodType;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;

import com.eco.bio7.gdal.internal.GdalNative;

/**
 * GDAL for Java: the GDAL library of an installation (conda, Homebrew, the
 * packages of Linux, QGIS, OSGeo4W) called with the Foreign Function and Memory
 * API (Java 22+; no JNI library, no compiled code).
 *
 * <pre>
 * Gdal.load();                                   // the installed GDAL (or Gdal.load(path))
 * try (GdalDataset ds = Gdal.open("dem.tif")) {
 *     float[] heights = ds.band(1).readFloats(); // row by row
 *     double[] gt = ds.geoTransform();           // the georeferencing
 *     String crs = ds.spatialReference().authority();  // e.g. "EPSG:32632"
 * }
 * Gdal.warp("dem.tif", "dem_wgs84.tif", "-t_srs", "EPSG:4326");   // the command line tools
 * Gdal.translate("dem.tif", "dem.png", "-of", "PNG", "-scale");
 * Gdal.vectorTranslate("roads.shp", "roads.gpkg", "-f", "GPKG");
 * </pre>
 *
 * All errors of GDAL are {@link GdalException}s (with the message of GDAL).
 * Datasets, spatial references and transformations are {@link AutoCloseable}.
 */
public final class Gdal {

	/** The flags of GDALOpenEx. */
	static final int OF_UPDATE = 0x01, OF_RASTER = 0x02, OF_VECTOR = 0x04, OF_VERBOSE_ERROR = 0x40;

	private static volatile GdalNative n;
	private static String version = "";

	private Gdal() {
	}

	/* ---------------- Loading ---------------- */

	/** True if GDAL is loaded in this process. */
	public static boolean isLoaded() {
		return n != null;
	}

	/** The loaded library (null if GDAL is not loaded). */
	public static Path library() {
		GdalNative g = n;
		return g == null ? null : g.library;
	}

	/**
	 * Loads the GDAL library which is found first ({@link GdalLibraryFinder}).
	 *
	 * @return the version (e.g., "3.10.2")
	 */
	public static String load() {
		Path lib = GdalLibraryFinder.find().orElseThrow(() -> new GdalException(
				"No GDAL library was found. Please install GDAL (e.g., conda install -c conda-forge gdal, brew install gdal, apt install gdal-bin, OSGeo4W) or select the library."));
		return load(lib);
	}

	/**
	 * Loads the GDAL library (a file, or a folder with the library), sets the data
	 * folders of GDAL and PROJ of its installation and registers all drivers.
	 * Only one library can be loaded in a process.
	 *
	 * @return the version (e.g., "3.10.2")
	 */
	public static synchronized String load(Path library) {
		Path lib = GdalLibraryFinder.resolve(library);
		if (lib == null) {
			throw new GdalException("No GDAL library at " + library);
		}
		if (n != null) {
			if (n.library.equals(lib.toAbsolutePath().normalize())) {
				return version;
			}
			throw new GdalException("GDAL is already loaded from " + n.library + " (a restart is needed to use another library)");
		}
		GdalNative g;
		try {
			g = new GdalNative(lib.toAbsolutePath().normalize());
		} catch (IllegalArgumentException | UnsatisfiedLinkError e) {
			String reason = GdalLibraryFinder.loadError(lib);
			throw new GdalException("The GDAL library could not be loaded: " + lib + "\n" + (reason != null ? reason : e.getMessage()), e);
		}
		try (Arena a = Arena.ofConfined()) {
			/* The data of the installation (if not set by the environment) */
			Path data = GdalLibraryFinder.gdalData(lib);
			if (data != null && System.getenv("GDAL_DATA") == null) {
				g.CPLSetConfigOption.invokeExact(GdalNative.cstring(a, "GDAL_DATA"), GdalNative.cstring(a, data.toString()));
			}
			Path proj = GdalLibraryFinder.projData(lib);
			if (proj != null && System.getenv("PROJ_DATA") == null && System.getenv("PROJ_LIB") == null) {
				if (g.OSRSetPROJSearchPaths != null) {
					/*
					 * The search paths replace the ones of PROJ: also the folder of the user
					 * (datum grids downloaded there, e.g., us_noaa_conus.tif for NAD27), first
					 */
					List<String> paths = new java.util.ArrayList<>();
					Path user = GdalLibraryFinder.userProjData();
					if (java.nio.file.Files.isDirectory(user)) {
						paths.add(user.toString());
					}
					paths.add(proj.toString());
					g.OSRSetPROJSearchPaths.invokeExact(GdalNative.stringList(a, paths));
					projPaths = List.copyOf(paths);
				} else {
					g.CPLSetConfigOption.invokeExact(GdalNative.cstring(a, "PROJ_LIB"), GdalNative.cstring(a, proj.toString()));
				}
			}
			/* The errors are exceptions (not printed by GDAL): the failures are recorded for the messages */
			MemorySegment handler = errorHandler();
			if (handler == null) {
				handler = g.CPLQuietErrorHandler;
			}
			if (handler != null) {
				MemorySegment unused = (MemorySegment) g.CPLSetErrorHandler.invokeExact(handler);
			}
			g.GDALAllRegister.invokeExact();
			version = GdalNative.string((MemorySegment) g.GDALVersionInfo.invokeExact(GdalNative.cstring(a, "RELEASE_NAME")));
		} catch (Throwable t) {
			throw new GdalException("GDAL could not be initialized: " + t, t);
		}
		n = g;
		GdalNative.loaded = g;
		return version;
	}

	/* The search paths of PROJ set at loading (null: the ones of PROJ), and its network */
	static volatile List<String> projPaths;
	static volatile boolean projNetwork;

	/** The version of the loaded GDAL (e.g., "3.10.2"). */
	public static String version() {
		native_();
		return version;
	}

	/**
	 * Lets PROJ download missing datum grids from its server (cdn.proj.org) when a
	 * transformation needs them (they are cached in the folder of the user). Off
	 * by default: without the grids PROJ uses less exact transformations.
	 *
	 * @return false if not supported (PROJ before 7 or GDAL before 3.4)
	 */
	public static boolean setProjNetwork(boolean on) {
		GdalNative g = native_();
		try (Arena a = Arena.ofConfined()) {
			g.CPLSetConfigOption.invokeExact(GdalNative.cstring(a, "PROJ_NETWORK"), GdalNative.cstring(a, on ? "ON" : "OFF"));
			projNetwork = on;
			if (g.OSRSetPROJEnableNetwork == null) {
				return false;
			}
			g.OSRSetPROJEnableNetwork.invokeExact(on ? 1 : 0);
			return g.OSRGetPROJEnableNetwork == null || ((int) g.OSRGetPROJEnableNetwork.invokeExact() != 0) == on;
		} catch (Throwable t) {
			throw wrap(t);
		}
	}

	/** A value of GDALVersionInfo (e.g., "--version", "BUILD_INFO", "LICENSE"). */
	public static String versionInfo(String request) {
		GdalNative g = native_();
		try (Arena a = Arena.ofConfined()) {
			return GdalNative.string((MemorySegment) g.GDALVersionInfo.invokeExact(GdalNative.cstring(a, request)));
		} catch (Throwable t) {
			throw wrap(t);
		}
	}

	/** Sets a configuration option of GDAL (CPLSetConfigOption, e.g., GDAL_NUM_THREADS). */
	public static void setConfigOption(String key, String value) {
		GdalNative g = native_();
		try (Arena a = Arena.ofConfined()) {
			g.CPLSetConfigOption.invokeExact(GdalNative.cstring(a, key), GdalNative.cstring(a, value));
		} catch (Throwable t) {
			throw wrap(t);
		}
	}

	/* ---------------- Datasets ---------------- */

	/** Opens a raster or vector dataset for reading (a file, a folder, a URL with /vsicurl/, ...). */
	public static GdalDataset open(String path) {
		return open(path, OF_RASTER | OF_VECTOR);
	}

	public static GdalDataset open(Path path) {
		return open(path.toString());
	}

	/** Opens a dataset for reading and writing. */
	public static GdalDataset openForUpdate(String path) {
		return open(path, OF_RASTER | OF_VECTOR | OF_UPDATE);
	}

	/** Opens a vector dataset for reading (a file or a database, e.g. "PG:dbname='gis'"). */
	public static GdalDataset openVector(String path) {
		return open(path, OF_VECTOR);
	}

	/** Opens a raster dataset for reading (e.g., a raster of PostGIS: "PG:dbname='gis' table='dem' mode=2"). */
	public static GdalDataset openRaster(String path) {
		return open(path, OF_RASTER);
	}

	/** Opens a vector dataset for reading and writing (a file or a database). */
	public static GdalDataset openVectorForUpdate(String path) {
		return open(path, OF_VECTOR | OF_UPDATE);
	}

	static GdalDataset open(String path, int flags) {
		return open(path, flags, new String[0]);
	}

	/**
	 * Opens a vector dataset with open options of the driver (e.g.,
	 * "ADBC_DRIVER=/path/libduckdb.dylib" for the ADBC driver).
	 */
	public static GdalDataset openVector(String path, String... openOptions) {
		return open(path, OF_VECTOR, openOptions);
	}

	static GdalDataset open(String path, int flags, String[] openOptions) {
		GdalNative g = native_();
		try (Arena a = Arena.ofConfined()) {
			g.CPLErrorReset.invokeExact();
			clearErrors();
			MemorySegment oo = openOptions == null || openOptions.length == 0 ? MemorySegment.NULL : GdalNative.stringList(a, Arrays.asList(openOptions));
			MemorySegment h = (MemorySegment) g.GDALOpenEx.invokeExact(GdalNative.cstring(a, path), flags | OF_VERBOSE_ERROR, MemorySegment.NULL,
					oo, MemorySegment.NULL);
			if (GdalNative.isNull(h)) {
				throw error("The file could not be opened: " + path);
			}
			return new GdalDataset(h, path);
		} catch (GdalException e) {
			throw e;
		} catch (Throwable t) {
			throw wrap(t);
		}
	}

	/**
	 * Creates a raster dataset (e.g., driver "GTiff"; options of the driver, e.g.
	 * "COMPRESS=DEFLATE"). Write the bands and close it (or {@link GdalDataset#flush()}).
	 */
	public static GdalDataset create(String path, String driver, int width, int height, int bands, GdalDataType type, String... options) {
		GdalNative g = native_();
		try (Arena a = Arena.ofConfined()) {
			MemorySegment drv = (MemorySegment) g.GDALGetDriverByName.invokeExact(GdalNative.cstring(a, driver));
			if (GdalNative.isNull(drv)) {
				throw new GdalException("Unknown GDAL driver: " + driver);
			}
			g.CPLErrorReset.invokeExact();
			clearErrors();
			MemorySegment h = (MemorySegment) g.GDALCreate.invokeExact(drv, GdalNative.cstring(a, path), width, height, bands, type.code,
					GdalNative.stringList(a, Arrays.asList(options)));
			if (GdalNative.isNull(h)) {
				throw error("The dataset could not be created: " + path + " (" + driver + ")");
			}
			return new GdalDataset(h, path);
		} catch (GdalException e) {
			throw e;
		} catch (Throwable t) {
			throw wrap(t);
		}
	}

	/**
	 * Creates a vector dataset (e.g., driver "GPKG", "ESRI Shapefile", "GeoJSON",
	 * "FlatGeobuf", or "MEM" in memory with the name ""): add layers with
	 * {@link GdalDataset#createLayer}.
	 */
	public static GdalDataset createVector(String path, String driver, String... options) {
		GdalNative g = native_();
		try (Arena a = Arena.ofConfined()) {
			MemorySegment drv = (MemorySegment) g.GDALGetDriverByName.invokeExact(GdalNative.cstring(a, driver));
			if (GdalNative.isNull(drv) && "MEM".equals(driver)) {
				/* GDAL before 3.11: the vector driver in memory is "Memory" */
				drv = (MemorySegment) g.GDALGetDriverByName.invokeExact(GdalNative.cstring(a, "Memory"));
			}
			if (GdalNative.isNull(drv)) {
				throw new GdalException("Unknown GDAL driver: " + driver);
			}
			g.CPLErrorReset.invokeExact();
			clearErrors();
			MemorySegment h = (MemorySegment) g.GDALCreate.invokeExact(drv, GdalNative.cstring(a, path), 0, 0, 0, GdalDataType.UNKNOWN.code,
					GdalNative.stringList(a, Arrays.asList(options)));
			if (GdalNative.isNull(h)) {
				throw error("The vector dataset could not be created: " + path + " (" + driver + ")");
			}
			return new GdalDataset(h, path);
		} catch (GdalException e) {
			throw e;
		} catch (Throwable t) {
			throw wrap(t);
		}
	}

	/** The drivers (formats) of this GDAL. */
	public static List<GdalDriver> drivers() {
		GdalNative g = native_();
		List<GdalDriver> out = new ArrayList<>();
		try (Arena a = Arena.ofConfined()) {
			int count = (int) g.GDALGetDriverCount.invokeExact();
			MemorySegment raster = GdalNative.cstring(a, "DCAP_RASTER"), vector = GdalNative.cstring(a, "DCAP_VECTOR"),
					create = GdalNative.cstring(a, "DCAP_CREATE"), ext = GdalNative.cstring(a, "DMD_EXTENSIONS");
			for (int i = 0; i < count; i++) {
				MemorySegment d = (MemorySegment) g.GDALGetDriver.invokeExact(i);
				out.add(new GdalDriver(GdalNative.string((MemorySegment) g.GDALGetDriverShortName.invokeExact(d)),
						GdalNative.string((MemorySegment) g.GDALGetDriverLongName.invokeExact(d)), item(g, d, raster) != null,
						item(g, d, vector) != null, item(g, d, create) != null, String.valueOf(item(g, d, ext) == null ? "" : item(g, d, ext))));
			}
		} catch (Throwable t) {
			throw wrap(t);
		}
		return out;
	}

	private static String item(GdalNative g, MemorySegment obj, MemorySegment key) throws Throwable {
		return GdalNative.string((MemorySegment) g.GDALGetMetadataItem.invokeExact(obj, key, MemorySegment.NULL));
	}

	/* ---------------- The command line tools (gdal_utils.h) ---------------- */

	/** gdalinfo: the description of a dataset (options of gdalinfo, e.g. "-stats", "-json"). */
	public static String info(String path, String... options) {
		try (GdalDataset ds = open(path, OF_RASTER)) {
			return ds.info(options);
		}
	}

	/** gdal_translate: converts a raster (options of gdal_translate, e.g. "-of", "PNG", "-scale"). */
	public static void translate(String source, String destination, String... options) {
		try (GdalDataset src = open(source, OF_RASTER); GdalDataset out = translate(src, destination, options)) {
			out.flush();
		}
	}

	/** gdal_translate of an open dataset; the result is open (e.g., "-of", "MEM" with destination ""). */
	public static GdalDataset translate(GdalDataset source, String destination, String... options) {
		GdalNative g = utils(native_().GDALTranslate);
		try (Arena a = Arena.ofConfined()) {
			MemorySegment opts = (MemorySegment) g.GDALTranslateOptionsNew.invokeExact(GdalNative.stringList(a, Arrays.asList(options)), MemorySegment.NULL);
			if (GdalNative.isNull(opts)) {
				throw error("Invalid options of gdal_translate: " + Arrays.toString(options));
			}
			try {
				MemorySegment usage = a.allocate(JAVA_INT);
				g.CPLErrorReset.invokeExact();
				clearErrors();
				MemorySegment h = (MemorySegment) g.GDALTranslate.invokeExact(GdalNative.cstring(a, destination), source.handle(), opts, usage);
				if (GdalNative.isNull(h)) {
					throw error("gdal_translate failed: " + destination);
				}
				return new GdalDataset(h, destination);
			} finally {
				g.GDALTranslateOptionsFree.invokeExact(opts);
			}
		} catch (GdalException e) {
			throw e;
		} catch (Throwable t) {
			throw wrap(t);
		}
	}

	/** gdalwarp: reprojects, cuts or resamples a raster (options of gdalwarp, e.g. "-t_srs", "EPSG:4326"). */
	public static void warp(String source, String destination, String... options) {
		try (GdalDataset src = open(source, OF_RASTER); GdalDataset out = warp(src, destination, options)) {
			out.flush();
		}
	}

	/** gdalwarp of an open dataset; the result is open (e.g., "-of", "MEM" with destination ""). */
	public static GdalDataset warp(GdalDataset source, String destination, String... options) {
		GdalNative g = utils(native_().GDALWarp);
		try (Arena a = Arena.ofConfined()) {
			MemorySegment opts = (MemorySegment) g.GDALWarpAppOptionsNew.invokeExact(GdalNative.stringList(a, Arrays.asList(options)), MemorySegment.NULL);
			if (GdalNative.isNull(opts)) {
				throw error("Invalid options of gdalwarp: " + Arrays.toString(options));
			}
			try {
				MemorySegment sources = a.allocate(ADDRESS);
				sources.set(ADDRESS, 0, source.handle());
				MemorySegment usage = a.allocate(JAVA_INT);
				g.CPLErrorReset.invokeExact();
				clearErrors();
				MemorySegment h = (MemorySegment) g.GDALWarp.invokeExact(GdalNative.cstring(a, destination), MemorySegment.NULL, 1, sources, opts, usage);
				if (GdalNative.isNull(h)) {
					throw error("gdalwarp failed: " + destination);
				}
				return new GdalDataset(h, destination);
			} finally {
				g.GDALWarpAppOptionsFree.invokeExact(opts);
			}
		} catch (GdalException e) {
			throw e;
		} catch (Throwable t) {
			throw wrap(t);
		}
	}

	/** ogr2ogr: converts vectors (options of ogr2ogr, e.g. "-f", "GPKG", "-t_srs", "EPSG:4326"). */
	public static void vectorTranslate(String source, String destination, String... options) {
		try (GdalDataset src = open(source, OF_VECTOR); GdalDataset out = vectorTranslate(src, destination, options)) {
			out.flush();
		}
	}

	/** ogr2ogr of an open dataset; the result is open (e.g., "-f", "Memory" with destination ""). */
	public static GdalDataset vectorTranslate(GdalDataset source, String destination, String... options) {
		GdalNative g = utils(native_().GDALVectorTranslate);
		try (Arena a = Arena.ofConfined()) {
			MemorySegment opts = (MemorySegment) g.GDALVectorTranslateOptionsNew.invokeExact(GdalNative.stringList(a, Arrays.asList(options)),
					MemorySegment.NULL);
			if (GdalNative.isNull(opts)) {
				throw error("Invalid options of ogr2ogr: " + Arrays.toString(options));
			}
			try {
				MemorySegment sources = a.allocate(ADDRESS);
				sources.set(ADDRESS, 0, source.handle());
				MemorySegment usage = a.allocate(JAVA_INT);
				g.CPLErrorReset.invokeExact();
				clearErrors();
				MemorySegment h = (MemorySegment) g.GDALVectorTranslate.invokeExact(GdalNative.cstring(a, destination), MemorySegment.NULL, 1, sources,
						opts, usage);
				if (GdalNative.isNull(h)) {
					throw error("ogr2ogr failed: " + destination);
				}
				return new GdalDataset(h, destination);
			} finally {
				g.GDALVectorTranslateOptionsFree.invokeExact(opts);
			}
		} catch (GdalException e) {
			throw e;
		} catch (Throwable t) {
			throw wrap(t);
		}
	}

	/**
	 * gdaldem: "hillshade", "slope", "aspect", "color-relief", "TRI", "TPI",
	 * "roughness" of an elevation model (options of gdaldem, e.g. "-z", "2",
	 * "-alg", "Horn", "-compute_edges").
	 */
	public static void dem(String source, String destination, String processing, String... options) {
		demFile(source, destination, processing, null, options);
	}

	/** gdaldem color-relief: the colors of a color file (lines "elevation r g b [a]", also "nv" for no data). */
	public static void colorRelief(String source, String destination, String colorFile, String... options) {
		demFile(source, destination, "color-relief", colorFile, options);
	}

	private static void demFile(String source, String destination, String processing, String colorFile, String... options) {
		try (GdalDataset src = open(source, OF_RASTER); GdalDataset out = dem(src, destination, processing, colorFile, options)) {
			out.flush();
		}
	}

	/** gdaldem of an open dataset; the result is open (e.g., "-of", "MEM" with destination ""). */
	public static GdalDataset dem(GdalDataset source, String destination, String processing, String colorFile, String... options) {
		GdalNative g = utils(native_().GDALDEMProcessing);
		try (Arena a = Arena.ofConfined()) {
			MemorySegment opts = (MemorySegment) g.GDALDEMProcessingOptionsNew.invokeExact(GdalNative.stringList(a, Arrays.asList(options)),
					MemorySegment.NULL);
			if (GdalNative.isNull(opts)) {
				throw error("Invalid options of gdaldem: " + Arrays.toString(options));
			}
			try {
				g.CPLErrorReset.invokeExact();
				clearErrors();
				MemorySegment h = (MemorySegment) g.GDALDEMProcessing.invokeExact(GdalNative.cstring(a, destination), source.handle(),
						GdalNative.cstring(a, processing), GdalNative.cstringOrNull(a, colorFile), opts, a.allocate(JAVA_INT));
				if (GdalNative.isNull(h)) {
					throw error("gdaldem " + processing + " failed: " + destination);
				}
				return new GdalDataset(h, destination);
			} finally {
				g.GDALDEMProcessingOptionsFree.invokeExact(opts);
			}
		} catch (GdalException e) {
			throw e;
		} catch (Throwable t) {
			throw wrap(t);
		}
	}

	/** gdalbuildvrt: a virtual mosaic (or stack with "-separate") of raster files (options of gdalbuildvrt). */
	public static void buildVrt(String destination, List<String> sources, String... options) {
		try (GdalDataset out = buildVrt(destination, null, sources, options)) {
			out.flush();
		}
	}

	/** gdalbuildvrt of open datasets; the result is open (destination "" for a virtual raster in memory). */
	public static GdalDataset buildVrt(String destination, GdalDataset[] sources, String... options) {
		return buildVrt(destination, sources, null, options);
	}

	private static GdalDataset buildVrt(String destination, GdalDataset[] datasets, List<String> names, String... options) {
		GdalNative g = utils(native_().GDALBuildVRT);
		try (Arena a = Arena.ofConfined()) {
			MemorySegment opts = (MemorySegment) g.GDALBuildVRTOptionsNew.invokeExact(GdalNative.stringList(a, Arrays.asList(options)), MemorySegment.NULL);
			if (GdalNative.isNull(opts)) {
				throw error("Invalid options of gdalbuildvrt: " + Arrays.toString(options));
			}
			try {
				int n;
				MemorySegment handles = MemorySegment.NULL, files = MemorySegment.NULL;
				if (datasets != null) {
					n = datasets.length;
					handles = a.allocate(ADDRESS, Math.max(1, n));
					for (int i = 0; i < n; i++) {
						handles.setAtIndex(ADDRESS, i, datasets[i].handle());
					}
				} else {
					n = names.size();
					files = GdalNative.stringList(a, names);
				}
				g.CPLErrorReset.invokeExact();
				clearErrors();
				MemorySegment h = (MemorySegment) g.GDALBuildVRT.invokeExact(GdalNative.cstring(a, destination), n, handles, files, opts, a.allocate(JAVA_INT));
				if (GdalNative.isNull(h)) {
					throw error("gdalbuildvrt failed: " + destination);
				}
				return new GdalDataset(h, destination);
			} finally {
				g.GDALBuildVRTOptionsFree.invokeExact(opts);
			}
		} catch (GdalException e) {
			throw e;
		} catch (Throwable t) {
			throw wrap(t);
		}
	}

	/**
	 * gdal_rasterize: vectors into a new raster (options of gdal_rasterize: the
	 * size "-tr" or "-ts", the values "-burn" or "-a field", "-of", "-ot", ...).
	 */
	public static void rasterize(String vectorSource, String destination, String... options) {
		try (GdalDataset src = open(vectorSource, OF_VECTOR); GdalDataset out = rasterize(src, destination, options)) {
			out.flush();
		}
	}

	/** gdal_rasterize of an open vector dataset into a new raster; the result is open (e.g., "-of", "MEM" with destination ""). */
	public static GdalDataset rasterize(GdalDataset vectors, String destination, String... options) {
		return rasterize(vectors, null, destination, options);
	}

	/** gdal_rasterize into an existing raster (opened for update or created): burns the vectors into its bands. */
	public static void rasterize(GdalDataset vectors, GdalDataset target, String... options) {
		rasterize(vectors, target, null, options);
	}

	private static GdalDataset rasterize(GdalDataset vectors, GdalDataset target, String destination, String... options) {
		GdalNative g = utils(native_().GDALRasterize);
		try (Arena a = Arena.ofConfined()) {
			MemorySegment opts = (MemorySegment) g.GDALRasterizeOptionsNew.invokeExact(GdalNative.stringList(a, Arrays.asList(options)), MemorySegment.NULL);
			if (GdalNative.isNull(opts)) {
				throw error("Invalid options of gdal_rasterize: " + Arrays.toString(options));
			}
			try {
				g.CPLErrorReset.invokeExact();
				clearErrors();
				/* Local variables: a conditional expression as argument of invokeExact has the type Object */
				MemorySegment dest = target == null ? GdalNative.cstring(a, destination) : MemorySegment.NULL;
				MemorySegment targetHandle = target == null ? MemorySegment.NULL : target.handle();
				MemorySegment h = (MemorySegment) g.GDALRasterize.invokeExact(dest, targetHandle, vectors.handle(), opts, a.allocate(JAVA_INT));
				if (GdalNative.isNull(h)) {
					throw error("gdal_rasterize failed" + (destination != null ? ": " + destination : ""));
				}
				return target == null ? new GdalDataset(h, destination) : target;
			} finally {
				g.GDALRasterizeOptionsFree.invokeExact(opts);
			}
		} catch (GdalException e) {
			throw e;
		} catch (Throwable t) {
			throw wrap(t);
		}
	}

	/**
	 * gdal_grid: a raster interpolated from points (options of gdal_grid: "-zfield",
	 * "-a" with the algorithm, e.g. "invdist:power=2", "nearest", "linear", the
	 * grid "-txe", "-tye", "-outsize", "-of", "-ot", ...).
	 */
	public static void grid(String vectorSource, String destination, String... options) {
		try (GdalDataset src = open(vectorSource, OF_VECTOR); GdalDataset out = grid(src, destination, options)) {
			out.flush();
		}
	}

	/** gdal_grid of an open vector dataset; the result is open. */
	public static GdalDataset grid(GdalDataset points, String destination, String... options) {
		GdalNative g = utils(native_().GDALGrid);
		try (Arena a = Arena.ofConfined()) {
			MemorySegment opts = (MemorySegment) g.GDALGridOptionsNew.invokeExact(GdalNative.stringList(a, Arrays.asList(options)), MemorySegment.NULL);
			if (GdalNative.isNull(opts)) {
				throw error("Invalid options of gdal_grid: " + Arrays.toString(options));
			}
			try {
				g.CPLErrorReset.invokeExact();
				clearErrors();
				MemorySegment h = (MemorySegment) g.GDALGrid.invokeExact(GdalNative.cstring(a, destination), points.handle(), opts, a.allocate(JAVA_INT));
				if (GdalNative.isNull(h)) {
					throw error("gdal_grid failed: " + destination);
				}
				return new GdalDataset(h, destination);
			} finally {
				g.GDALGridOptionsFree.invokeExact(opts);
			}
		} catch (GdalException e) {
			throw e;
		} catch (Throwable t) {
			throw wrap(t);
		}
	}

	/* ---------------- Measures on the ellipsoid ---------------- */

	/** True if GDAL measures areas on the ellipsoid (GDAL 3.9+). */
	public static boolean hasGeodesicArea() {
		GdalNative g = n;
		return g != null && g.OGR_G_GeodesicArea != null;
	}

	/** True if GDAL measures lengths on the ellipsoid (GDAL 3.10+). */
	public static boolean hasGeodesicLength() {
		GdalNative g = n;
		return g != null && g.OGR_G_GeodesicLength != null;
	}

	/**
	 * The area (m²) of a polygon or multipolygon (WKT in the coordinates of the
	 * spatial reference) on the ellipsoid of the spatial reference, exact with
	 * GeographicLib (the edges are geodesics between the vertices): GDAL 3.9+.
	 */
	public static double geodesicArea(String wkt, SpatialReference srs) {
		return geodesic(wkt, srs, true);
	}

	/**
	 * The length (m) of a line or the perimeter of a polygon (WKT in the
	 * coordinates of the spatial reference) on the ellipsoid: GDAL 3.10+.
	 */
	public static double geodesicLength(String wkt, SpatialReference srs) {
		return geodesic(wkt, srs, false);
	}

	private static double geodesic(String wkt, SpatialReference srs, boolean area) {
		GdalNative g = native_();
		if ((area ? g.OGR_G_GeodesicArea : g.OGR_G_GeodesicLength) == null) {
			throw new GdalException("Measures on the ellipsoid need GDAL " + (area ? "3.9" : "3.10") + " or later");
		}
		try (Arena a = Arena.ofConfined()) {
			MemorySegment text = a.allocate(ADDRESS);
			text.set(ADDRESS, 0, GdalNative.cstring(a, wkt));
			MemorySegment out = a.allocate(ADDRESS);
			int err = (int) g.OGR_G_CreateFromWkt.invokeExact(text, srs.handle(), out);
			MemorySegment geom = out.get(ADDRESS, 0);
			if (err != 0 || GdalNative.isNull(geom)) {
				throw new GdalException("Invalid WKT: " + (wkt.length() > 80 ? wkt.substring(0, 80) + "..." : wkt));
			}
			try {
				g.CPLErrorReset.invokeExact();
				clearErrors();
				double v = area ? (double) g.OGR_G_GeodesicArea.invokeExact(geom) : (double) g.OGR_G_GeodesicLength.invokeExact(geom);
				if (v < 0) {
					throw error("The " + (area ? "area" : "length") + " on the ellipsoid could not be computed");
				}
				return v;
			} finally {
				g.OGR_G_DestroyGeometry.invokeExact(geom);
			}
		} catch (GdalException e) {
			throw e;
		} catch (Throwable t) {
			throw wrap(t);
		}
	}

	/* ---------------- Valid geometries ---------------- */

	/** True if GDAL can repair geometries (GDAL built with GEOS). */
	public static boolean hasMakeValid() {
		GdalNative g = n;
		return g != null && g.OGR_G_IsValid != null && g.OGR_G_MakeValid != null && g.OGR_G_ForceToMultiPolygon != null
				&& g.OGR_G_GetGeometryType != null && g.OGR_G_Area != null;
	}

	/**
	 * A valid (OGC) multipolygon for a polygon or multipolygon (WKT), repaired
	 * with GEOS (MakeValid, the structure method if available). The WKT itself if
	 * it is valid, if GDAL has no GEOS or if the repaired geometry is not a valid
	 * multipolygon with an area.
	 */
	public static String makeValidPolygon(String wkt) {
		if (!hasMakeValid()) {
			return wkt;
		}
		GdalNative g = native_();
		try (Arena a = Arena.ofConfined()) {
			MemorySegment text = a.allocate(ADDRESS);
			text.set(ADDRESS, 0, GdalNative.cstring(a, wkt));
			MemorySegment out = a.allocate(ADDRESS);
			int err = (int) g.OGR_G_CreateFromWkt.invokeExact(text, MemorySegment.NULL, out);
			MemorySegment geom = out.get(ADDRESS, 0);
			if (err != 0 || GdalNative.isNull(geom)) {
				return wkt;
			}
			MemorySegment valid = MemorySegment.NULL;
			try {
				if ((int) g.OGR_G_IsValid.invokeExact(geom) != 0) {
					return wkt;
				}
				if (g.OGR_G_MakeValidEx != null) {
					/* Polygons from the rings (holes and outer rings), GEOS 3.10+ */
					MemorySegment options = GdalNative.stringList(a, java.util.List.of("METHOD=STRUCTURE"));
					valid = (MemorySegment) g.OGR_G_MakeValidEx.invokeExact(geom, options);
				}
				if (GdalNative.isNull(valid)) {
					valid = (MemorySegment) g.OGR_G_MakeValid.invokeExact(geom);
				}
				if (GdalNative.isNull(valid)) {
					return wkt;
				}
				/* Takes the ownership of the geometry */
				valid = (MemorySegment) g.OGR_G_ForceToMultiPolygon.invokeExact(valid);
				int type = (int) g.OGR_G_GetGeometryType.invokeExact(valid);
				/* A valid wkbMultiPolygon (2D, Z, M, ZM) with an area (no area of a self-crossing ring to compare) */
				if (type % 1000 != 6 && type != 0x80000006 || (double) g.OGR_G_Area.invokeExact(valid) <= 0
						|| (int) g.OGR_G_IsValid.invokeExact(valid) == 0) {
					return wkt;
				}
				MemorySegment s = a.allocate(ADDRESS);
				err = (int) g.OGR_G_ExportToWkt.invokeExact(valid, s);
				MemorySegment str = s.get(ADDRESS, 0);
				String result = err == 0 && !GdalNative.isNull(str) ? str.reinterpret(Long.MAX_VALUE).getString(0) : wkt;
				free(str);
				return result;
			} finally {
				if (!GdalNative.isNull(valid)) {
					g.OGR_G_DestroyGeometry.invokeExact(valid);
				}
				g.OGR_G_DestroyGeometry.invokeExact(geom);
			}
		} catch (Throwable t) {
			throw wrap(t);
		}
	}

	/* ---------------- Internal ---------------- */

	static GdalNative native_() {
		GdalNative g = n;
		if (g == null) {
			throw new GdalException("GDAL is not loaded (Gdal.load())");
		}
		return g;
	}

	private static GdalNative utils(Object function) {
		if (function == null) {
			throw new GdalException("The tools of GDAL (gdal_utils.h) need GDAL 2.1 or later");
		}
		return native_();
	}

	/** An exception with the last error message of GDAL. */
	static GdalException error(String what) {
		GdalNative g = n;
		String msg = null;
		if (g != null) {
			try {
				msg = GdalNative.string((MemorySegment) g.CPLGetLastErrorMsg.invokeExact());
			} catch (Throwable t) {
				/* No message */
			}
		}
		/*
		 * The first failure is often the cause (e.g., an error of the database), the
		 * last one a summary (e.g., "Terminating translation prematurely")
		 */
		String first = firstFailure();
		if (first != null && !first.isBlank() && (msg == null || !msg.contains(first))) {
			msg = msg == null || msg.isBlank() || first.contains(msg) ? first : first + "\n" + msg;
		}
		return new GdalException(msg == null || msg.isBlank() ? what : what + ": " + msg);
	}

	/*
	 * The recent failures reported by GDAL with their number. Not per thread:
	 * GDAL reports some errors on its worker threads (e.g., ogr2ogr reads the
	 * features in a thread). An operation takes the first failure after its reset.
	 */
	private static final java.util.ArrayDeque<Object[]> FAILURES = new java.util.ArrayDeque<Object[]>();
	private static long failureCount;
	/* The number of the last failure when the operation of this thread started */
	private static final ThreadLocal<Long> START = ThreadLocal.withInitial(() -> Long.MAX_VALUE);
	private static MemorySegment errorHandler;

	/** Starts an operation of this thread: older failures are not reported (with CPLErrorReset). */
	static void clearErrors() {
		synchronized (FAILURES) {
			START.set(failureCount);
		}
	}

	/* The first failure since the start of the operation of this thread (null: none) */
	private static String firstFailure() {
		synchronized (FAILURES) {
			long start = START.get();
			START.set(Long.MAX_VALUE);
			for (Object[] f : FAILURES) {
				if ((Long) f[0] > start) {
					return ((String) f[1]).trim();
				}
			}
			return null;
		}
	}

	/* The error handler of GDAL (called on the thread of the error): records the failures, prints nothing */
	@SuppressWarnings("unused")
	private static void onError(int errorClass, int number, MemorySegment message) {
		try {
			/* CE_Failure 3, CE_Fatal 4 */
			if (errorClass >= 3) {
				String text = GdalNative.string(message);
				synchronized (FAILURES) {
					FAILURES.addLast(new Object[] { ++failureCount, text == null ? "" : text });
					while (FAILURES.size() > 32) {
						FAILURES.removeFirst();
					}
				}
			}
		} catch (Throwable t) {
			/* Never an exception in the native code */
		}
	}

	/* The upcall of the error handler (null if it can't be created: the quiet handler of GDAL) */
	private static synchronized MemorySegment errorHandler() {
		if (errorHandler == null) {
			try {
				var h = MethodHandles.lookup().findStatic(Gdal.class, "onError", MethodType.methodType(void.class, int.class, int.class, MemorySegment.class));
				errorHandler = Linker.nativeLinker().upcallStub(h, FunctionDescriptor.ofVoid(JAVA_INT, JAVA_INT, GdalNative.C_POINTER), Arena.global());
			} catch (ReflectiveOperationException | RuntimeException e) {
				return null;
			}
		}
		return errorHandler;
	}

	static GdalException wrap(Throwable t) {
		return t instanceof GdalException e ? e : new GdalException(String.valueOf(t), t);
	}

	/** Frees memory of GDAL (VSIFree). */
	static void free(MemorySegment p) {
		if (!GdalNative.isNull(p)) {
			try {
				native_().VSIFree.invokeExact(p);
			} catch (Throwable t) {
				/* Not freed */
			}
		}
	}
}

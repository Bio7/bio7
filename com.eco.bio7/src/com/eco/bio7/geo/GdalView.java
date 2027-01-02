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

import java.util.ArrayList;
import java.util.List;
import java.util.Map;

import org.eclipse.core.commands.Command;
import org.eclipse.core.commands.NotEnabledException;
import org.eclipse.core.commands.NotHandledException;
import org.eclipse.core.commands.common.NotDefinedException;
import org.eclipse.jface.dialogs.MessageDialog;
import org.eclipse.jface.resource.ImageDescriptor;
import org.eclipse.swt.SWT;
import org.eclipse.swt.accessibility.AccessibleAdapter;
import org.eclipse.swt.accessibility.AccessibleEvent;
import org.eclipse.swt.custom.ScrolledComposite;
import org.eclipse.swt.graphics.Font;
import org.eclipse.swt.graphics.FontData;
import org.eclipse.swt.graphics.GC;
import org.eclipse.swt.graphics.Image;
import org.eclipse.swt.layout.GridData;
import org.eclipse.swt.layout.GridLayout;
import org.eclipse.swt.widgets.Button;
import org.eclipse.swt.widgets.Composite;
import org.eclipse.swt.widgets.Group;
import org.eclipse.swt.widgets.Label;
import org.eclipse.swt.widgets.Shell;
import org.eclipse.ui.IWorkbenchPage;
import org.eclipse.ui.PartInitException;
import org.eclipse.ui.commands.ICommandService;
import org.eclipse.ui.handlers.IHandlerService;
import org.eclipse.ui.part.ViewPart;

import com.eco.bio7.Bio7Plugin;
import com.eco.bio7.gdal.Gdal;
import com.eco.bio7.gdal.ui.GdalActivation;
import com.eco.bio7.gdal.ui.GdalPreferences;

import ij.ImagePlus;
import ij.WindowManager;

/**
 * The actions of the geodata (GDAL, point clouds, analysis, georeferencing, R
 * and Python, WorldWind) as icon buttons (three in a row, the name and the
 * description as tooltip) in groups, with the state of GDAL and of the current
 * image.
 */
public class GdalView extends ViewPart {

	/** The id of the view. */
	public static final String ID = "com.eco.bio7.geo.GdalView";

	private static final String EXPORT_ROIS = "com.eco.bio7.gdal.exportRoiLayers";

	/*
	 * The groups: the title, then the name, the icon and the action of each button
	 * (a command, "view:" and the id of a view, "ortho" or "tool:" and a tool of
	 * GeoAnalysis)
	 */
	private static final String[][] GROUPS = {
			{ "Open", "Open Raster in ImageJ", "icons/geo/openraster.svg", "com.eco.bio7.gdal.openImageJ", //
					"Open Point Cloud (LAS/LAZ) as Raster", "icons/geo/openpointcloud.svg", "com.eco.bio7.las.openRaster", //
					"Open Vector as Map", "icons/geo/openvector.svg", "com.eco.bio7.gdal.vectorMap", //
					"Open GPS Track (GPX)", "icons/geo/opengpx.svg", "tool:opengpx", //
					"New Georeferenced Image (Area, Background Map)", "icons/geo/newraster.svg", "tool:newimage", //
					"Image of the WorldWind View (What You See)", "icons/geo/worldwindimage.svg", "tool:worldwindimage" },
			{ "Export", "Save Georeferenced Image (GeoTIFF, COG, PNG, ...)", "icons/geo/saveraster.svg", "com.eco.bio7.gdal.exportGeoTiff", //
					"Export ROIs as Vector Layers", "icons/geo/saverois.svg", EXPORT_ROIS, //
					"Export ROIs as GPX (Waypoints, Tracks)", "icons/geo/savegpx.svg", "tool:savegpx" },
			{ "Database", "Load from a Database (PostGIS, SpatiaLite, GeoPackage)", "icons/geo/opendatabase.svg", "tool:dbload", //
					"Save to a Database (ROIs, Vector Layer, Vector File, Raster)", "icons/geo/savedatabase.svg", "tool:dbsave", //
					"SQL Console (Queries and Commands)", "icons/geo/sqlconsole.svg", "tool:dbsql", //
					"Database Connections", "icons/geo/databaseconnections.svg", "tool:dbconnections" },
			{ "Map", "Map Layout (PDF, SVG, PNG)", "icons/geo/maplayout.svg", "tool:maplayout", //
					"Last Map Layout Again", "icons/geo/maplayoutagain.svg", "tool:maplayoutagain", //
					"Add a Plot or Image to the Map Preview (R, Python, SVG, ...)", "icons/geo/mapplot.svg", "tool:mapplot" },
			{ "Raster Layer", "Clip and Reproject", "icons/geo/clip.svg", "tool:clip", //
					"Extract Region at Full Resolution (Large Rasters)", "icons/geo/extractregion.svg", "tool:extract", //
					"Build Overviews of a Raster File (Large Rasters)", "icons/geo/buildoverviews.svg", "tool:overviews", //
					"Raster to Vector (Polygons)", "icons/geo/polygonize.svg", "tool:polygonize", //
					"Remove Small Areas (Sieve)", "icons/geo/sieve.svg", "tool:sieve", //
					"Fill Gaps (No Data)", "icons/geo/fillgaps.svg", "tool:fill", //
					"Stack Bands (Landsat, Sentinel-2, Band Files)", "icons/geo/stackbands.svg", "tool:stackbands", //
					"Band Math (NDVI, NDWI, Formula)", "icons/geo/bandmath.svg", "tool:bandmath" },
			{ "Vector Layer", "New or Continued Vector Layer (Digitize)", "icons/geo/vectorlayer.svg", "tool:vectorlayer", //
					"Vector as ROIs of the Image", "icons/geo/openvectorrois.svg", "com.eco.bio7.gdal.vectorRois", //
					"Add Selection to the Layer", "icons/geo/addfeature.svg", "tool:addfeature", //
					"Save the Vector Layer (GeoPackage)", "icons/geo/savelayer.svg", "tool:savelayer", //
					"ROIs to a Vector Layer (Particles, Wand, ...)", "icons/geo/roislayer.svg", "tool:roislayer", //
					"Vector to Raster", "icons/geo/rasterize.svg", "tool:rasterize", //
					"Distance to Features", "icons/geo/distance.svg", "tool:distance" },
			{ "Geometry", "Geometry of a Layer (Buffer, Dissolve, Simplify, Hulls, Points, Repair, Measurements)", "icons/geo/geomlayer.svg", "tool:geomlayer", //
					"Overlay of Two Layers (Intersection, Union, Difference, Clip)", "icons/geo/geomoverlay.svg", "tool:geomoverlay", //
					"Spatial Relations (Select by Location, Spatial Join, Nearest Neighbour, Overlap and Distance)", "icons/geo/geomrelations.svg", "tool:geomrelations", //
					"Construct Geometries (Voronoi, Delaunay, Grid, Random Points, Points along Lines)", "icons/geo/geomconstruct.svg", "tool:geomconstruct" },
			{ "ROI Attributes", "ROI Attributes to the Table (Edit, Measurements)", "icons/geo/attributestotable.svg", "tool:attrtable", //
					"Table to ROI Attributes", "icons/geo/tabletoattributes.svg", "tool:tableattr" },
			{ "Analysis", "Profile along a Line", "icons/geo/profile.svg", "tool:profile", //
					"Zonal Statistics and Class Areas", "icons/geo/zonal.svg", "tool:zonal", //
					"Measure ROIs (Geodesic Area)", "icons/geo/measure.svg", "tool:measure", //
					"Terrain and Contour Lines", "icons/geo/terrain.svg", "tool:terrain", //
					"Values of Rasters at Points", "icons/geo/pointvalues.svg", "tool:points", //
					"Reproject or Convert Coordinates (Raster, Points: EPSG, WKT)", "icons/geo/convertcoords.svg", "tool:convert" },
			{ "Plots", "3D Terrain (Surface, Draped Image, Contours, Wireframe)", "icons/geo/plot3dterrain.svg", "tool:plot3dterrain", //
					"3D Terrain with ROIs (Points, Lines, Profile Walls)", "icons/geo/plot3drois.svg", "tool:plot3drois", //
					"3D Stack (Isosurfaces, Slices as Planes or Surfaces)", "icons/geo/plot3dstack.svg", "tool:plot3dstack", //
					"3D Animation of a Time Series (Surface, 4D/5D Stack; HTML, Blender)", "icons/geo/plot3danim.svg", "tool:plot3danim", //
					"2D Charts (Histogram, Scatter, Spectral Signature, Time Series, Zones, Class Areas)", "icons/geo/charts2d.svg", "tool:charts2d", //
					"Elevation Distribution (Hypsometric Curve, Histogram)", "icons/geo/hypsometry.svg", "tool:hypsometry", //
					"3D View as Image (for Map Layouts)", "icons/geo/plot3dimage.svg", "tool:plot3dimage", //
					"Export 3D Plot (HTML with WebGL, Blender)", "icons/geo/plot3dexport.svg", "tool:plot3dexport" },
			{ "Interpolation", "Interpolate Points to a Raster", "icons/geo/interpolate.svg", "tool:interpolate", //
					"Kriging (R: gstat)", "icons/geo/kriging.svg", "tool:kriging" },
			{ "Landscape", "Landscape Metrics (Classes, Landscape, Patches)", "icons/geo/landscape.svg", "tool:landscape", //
					"Metrics in a Moving Window", "icons/geo/movingwindow.svg", "tool:window" },
			{ "Georeference and Rectify", "Georeference with Control Points", "icons/geo/georeference.svg", "view:" + GeoreferenceView.ID, //
					"Orthorectify (RPC + DEM)", "icons/geo/orthorectify.svg", "ortho", //
					"Rectify Camera Photo (Lens, Position, View)", "icons/geo/camerarectify.svg", "camera", //
					"Auto Upright (Perspective of Straight Edges)", "icons/geo/autoupright.svg", "tool:upright", //
					"Georeference from Image (Duplicate, Crop, Scale)", "icons/geo/georeffromimage.svg", "tool:fromimage", //
					"Extend Canvas (Margin, Coordinates, File)", "icons/geo/extendcanvas.svg", "tool:extend" },
			{ "Batch", "Batch Processing of a Folder (Drone Photos, Reproject, Convert, Clip, Terrain, Band Math)", "icons/geo/batch.svg", "tool:batch", //
					"Mosaic of a Folder (Georeference, SIFT Features, Grid; Alignment, Blending)", "icons/geo/mosaic.svg", "tool:mosaic", //
					"Stitch Tiles (Images, Stacks, Hyperstacks; Grid or SIFT)", "icons/geo/stitch.svg", "tool:stitch", //
					"Drone Orthomosaic (OpenDroneMap: Orthophoto, Surface, Terrain, Canopy Height)", "icons/geo/dronemap.svg", "tool:odm" },
			{ "R and Python", "Image and ROIs to R", "icons/views/raction.svg", "com.eco.bio7.gdal.toR", //
					"Image and ROIs to Python", "icons/views/pythonaction.svg", "com.eco.bio7.gdal.toPython", //
					"Raster from R or Python", "icons/geo/rasterfromscript.svg", "com.eco.bio7.gdal.rasterFromScript", //
					"Vector Layers from R or Python as ROIs", "icons/geo/vectorfromscript.svg", "com.eco.bio7.gdal.vectorsFromScript" },
			{ "WorldWind", "Add Raster to WorldWind", "icons/geo/worldwindraster.svg", "com.eco.bio7.gdal.rasterWorldWind", //
					"Add Vector to WorldWind", "icons/geo/worldwindvector.svg", "com.eco.bio7.gdal.vectorWorldWind", //
					"Show Image and ROIs in WorldWind", "icons/geo/worldwindimage.svg", "com.eco.bio7.gdal.toWorldWind" },
			{ "GDAL", "GDAL Info", "icons/geo/info.svg", "com.eco.bio7.gdal.info", //
					"GDAL Preferences", "icons/geo/preferences.svg", "com.eco.bio7.gdal.openPreferences" } };

	/* The descriptions of the actions which are no commands */
	private static final Map<String, String> DESCRIPTIONS = pairs( //
			"view:" + GeoreferenceView.ID, "Georeferences or rectifies an image (scanned map, aerial or oblique photo, plot photo) with control points: polynomial, thin plate spline or projective", //
			"tool:upright", "Corrects the perspective of a photo automatically (buildings, facades, documents, boards): straight edges are detected, and the near-vertical and near-horizontal ones are made vertical and horizontal", //
			"camera", "Corrects the lens distortion of a photo (e.g., of a quadcopter: DJI calibration from the XMP) and orthorectifies it with the position, the view direction and a flat ground or a terrain model", //
			"com.eco.bio7.gdal.exportGeoTiff", "Saves the current image with its georeference: GeoTIFF, Cloud Optimized GeoTIFF, GeoPackage, PNG or JPEG with a world file, ERDAS Imagine, ENVI, ASCII Grid or NetCDF; the values or the image as shown", //
			"tool:attrtable", "The attributes of the ROIs (the properties, e.g. of an imported layer) as a sheet of the Table view, optionally with measurements: edits are written to the ROIs, a row selects its ROI; the exports (vector files, R, Python) write them as columns", //
			"tool:vectorlayer", "Digitizes features on a georeferenced image (e.g., over a background map): a new layer with fields (text, integer, real) or a layer of the ROI Manager to continue; completed polygons and lines are added, the fields are edited in the Table view", //
			"tool:addfeature", "Adds the selection of the image (e.g., a rectangle, an oval or points) to the layer being digitized, with the fields of the layer", //
			"tool:roislayer", "The ROIs of the ROI Manager without a layer (e.g., of Analyze Particles, the Wand tool, a segmentation or ROI Manager operations) or the selected ones as a new vector layer: measured, with the columns of the Results table as fields, the attributes in the table", //
			"tool:maplayout", "A printable map of the current image as PDF, SVG or PNG (or a preview): modern or classic styles with a title, a description, a grid (longitude/latitude or map coordinates), a north arrow or compass rose, a scale bar with the map scale, a legend (vector layers, raster classes or values), a calibration bar, an overview map, a text box, a logo and the credits with the coordinate system and the attribution of a background map; in the preview the elements can be moved and resized (double-click, drag), then Map Layout exports the preview", //
			"tool:mapplot", "Adds the current plot of R or figure of Python (transferred as SVG: vectors in the SVG export), an image of ImageJ, the 3D view as displayed (e.g., a 3D terrain plot) or a file to the map preview, to move and resize it; texts, arrows and shapes added to the preview overlay are exported too", //
			"tool:maplayoutagain", "Writes the last map layout again with the same options (e.g., after editing the ROIs or the display range)", //
			"tool:dbload", "Loads tables of a database (PostGIS, SpatiaLite, GeoPackage, File Geodatabase, DuckDB) or the result of an SQL query as map or as ROIs of the current image, rasters of PostGIS and GeoPackage as images: optionally only the area of the image and the features or tiles of a filter (WHERE)", //
			"tool:dbsave", "Saves the ROIs of the current image, the vector layer being digitized or a vector file as tables of a database (PostGIS, SpatiaLite, GeoPackage, File Geodatabase, DuckDB), the pixels of the image as raster table (PostGIS in tiles with overviews, GeoPackage): new, overwritten or appended, optionally reprojected", //
			"tool:dbsql", "Runs SQL statements with a database connection (PostGIS, SpatiaLite, GeoPackage, File Geodatabase, DuckDB, also over GeoParquet files): the rows of a query as sheet of the Table view, a query with geometries as map or ROIs, commands with the number of changed rows; asks before deleting data, a test is rolled back; history and R and Python code", //
			"tool:dbconnections", "Adds, edits, tests and deletes the connections to databases (PostGIS server, SpatiaLite, GeoPackage, File Geodatabase or DuckDB file); a password is kept in the secure storage of Eclipse or for the session", //
			"tool:savelayer", "Saves the layer being digitized as GeoPackage with the declared field types (again to the same file; open it with \"Vector as ROIs\" to continue)", //
			"tool:tableattr", "Writes the current sheet to the attributes of the ROIs: a sheet of \"ROI Attributes to the Table\" (all columns), or a table with a column \"name\" (e.g. results of R) by the names of the ROIs", //
			"tool:plot3dterrain", "An elevation model as a 3D plot in the 3D view: a surface colored by height, with an image draped over it (e.g., an orthophoto or land cover) or colored by the values of another raster (e.g., canopy height, slope) with a color bar, grid lines, contour lines (3D or on the floor) or a wireframe; vertical exaggeration, resolution, only inside the selection; export as HTML, glTF, Blender or as an image for a map layout", //
			"tool:plot3drois", "The terrain with the ROIs of the ROI Manager or the selection: points as spheres (colored by an attribute), lines and polygon outlines on the surface or as walls down to the floor (profiles along the lines)", //
			"tool:plot3dstack", "A stack in one 3D plot (slices, or the bands or frames): isosurfaces of the volume (one or several values, e.g., a voxel model of the subsurface), the slices as planes colored by value (e.g., layers of an earth profile) or as surfaces with the values as heights (e.g., horizons or groundwater levels), downwards as depth", //
			"tool:charts2d", "2D charts of rasters and ROIs: the histogram of a raster with the area of each value range, a scatter plot of two rasters (correlation, regression line), the spectral signature of ROIs across the bands of a stack, time series of ROIs across frames (mean and SD), the values per zone as box plots (ROIs or the classes of a raster) and the areas of the classes of a classified raster or of ROIs by an attribute; as a plot window, added to the map preview or to a new map", //
			"tool:hypsometry", "The distribution of the heights of an elevation model (or inside the selection): the hypsometric curve (the share of the area above each height) with the hypsometric integral and a histogram of the areas of the heights (geodesic areas for longitude/latitude)", //
			"tool:plot3danim", "A time series as an animated 3D plot with the same axes and colors in each frame: a raster with frames as a surface (e.g., elevation models of several years, water levels, temperatures) or a hyperstack with slices and frames as isosurfaces, planes or surfaces (4D, e.g., a voxel model of a concentration over time; 5D: an isosurface for each channel); exported as an HTML page with WebGL (Play, timeline, speed, rotate the view while it plays) or as a Blender animation", //
			"tool:plot3dexport", "The displayed 3D plot as an HTML page with WebGL (one file, rotate and zoom it in a web browser, e.g., for a report or a web site) or for Blender (a glTF file with an object for each layer and a Python script which adds the texts, a camera and the lights, e.g., for renderings and animations)", //
			"tool:plot3dimage", "The 3D view as displayed (e.g., a 3D plot with its labels, legend and color bar) as an image in ImageJ: add it to a map preview (Add a Plot or Image to the Map Preview), save or print it", //
			"tool:geomlayer", "Operations on each feature of a layer (ROIs of the current image or a vector file) with JTS: buffer, dissolve by attribute, simplify (also shared borders without gaps), convex and concave hull, centroid, point inside or pole of inaccessibility, bounding box, rotated rectangle or circle, repair of invalid geometries, multipart to single parts, area, perimeter and length, shape measurements (solidity, minimum width, maximum diameter, elongation, core area, holes, centroid, vertices, sinuosity, orientation) as attributes; with a live preview in the Geometry view", //
			"tool:geomoverlay", "Overlays two layers (ROI groups or vector files) with JTS: intersection and union with the attributes of both, difference (erase), clip and symmetric difference; as a new ROI layer or a vector file", //
			"tool:geomrelations", "Relations between two layers with JTS: select by location (intersects, within, contains, touches, within a distance, ...; selected in the ROI Manager), spatial join of the attributes with the number of matches and statistics of an attribute (e.g., trees per plot and their mean height), the nearest neighbour distance (also within one layer), overlap and distance (covered share, distance and number of features within a distance, Hausdorff and Fr\u00e9chet distance of outlines)", //
			"tool:geomconstruct", "New geometries with JTS: Voronoi (Thiessen) polygons of points, Delaunay triangles, square or hexagon grids over the features or the image, random sampling points in polygons (number or density, minimum distance, seed) and points along lines", //
			"tool:batch", "Processes the raster files of a folder and its subfolders: drone photos rectified with the position, view and lens of each photo, RPC orthorectification, reprojection, format conversion, clipping to polygons, terrain, band math or overviews; on several cores with progress, cancel and a log in the Table view", //
			"tool:mosaic", "Combines the images of a folder to one image: placed by their georeference (e.g., rectified drone photos), by SIFT feature points (overlapping photos without georeference, panoramas) or as a grid of tiles; aligned with SIFT features or phase correlation, the brightness balanced, the overlaps blended (feather, seams nearest to the image centres, first or last on top); as a job with a log in the Table view", //
			"tool:odm", "Computes an orthophoto, a surface model (DSM), a terrain model (DTM) and the canopy height from overlapping drone photos with OpenDroneMap (photogrammetry: camera positions from the photos, dense point cloud, orthorectification with the surface model); the photos are sent to a NodeODM server, e.g. started with Docker on this computer; with RTK photos or ground control points to about 1-3 cm; as a job, the results opened in ImageJ", //
			"tool:stitch", "Stitches tiles that are images, stacks or hyperstacks (e.g., microscopy; the open images or the files of a folder): in a grid (columns, overlap, order) or by SIFT feature points; aligned with phase correlation or SIFT on a reference channel (maximum projection of the slices, once or for each frame), the shifts applied to all channels, slices and frames; the overlaps blended, optionally the brightness balanced", //
			"tool:convert", "Reprojects the current georeferenced image to another coordinate system (EPSG code, WKT, PROJ or the UTM zone) as a new image, and converts points between two coordinate systems (EPSG code, WKT, PROJ or the system of the image): typed or pasted, the points of the selection or the selected cells of the Table view; decimal degrees or degrees, minutes, seconds; the result to copy or as a sheet of the Table view", //
			"tool:extend", "Extends the current georeferenced image by a margin, to an extent in map coordinates or to the extent of a raster or vector file: the new pixels get no data, the georeference and the ROIs move with the image", //
			"tool:fromimage", "The georeference of an open image for the current image made from it with ImageJ: the same size, the selection of the image (a crop) or the same extent (scaled)", //
			"ortho", "Orthorectifies a satellite or aerial image with its sensor model (RPC) and a terrain model (DEM)", //
			"tool:profile", "The values along the line selection over the distance in map units (plot and table, all channels)", //
			"tool:zonal", "Statistics of the image in the area ROIs (ROI Manager, selection or polygons of a vector file): mean, SD, min, max, median, sum, area; the cover (%) and area (ha) of each class per polygon", //
			"tool:measure", "Area, perimeter and length on the WGS84 ellipsoid (exact, geodesic), area and length in the projection, center of the ROIs (table)", //
			"tool:terrain", "Hillshade, slope, aspect, TRI, TPI, roughness of an elevation model (gdaldem) or contour lines as ROIs", //
			"tool:clip", "A new image clipped to the selection and/or reprojected into another coordinate system or pixel size (gdalwarp)", //
			"tool:polygonize", "Polygons of thresholded pixels (also a color threshold of an RGB image), a mask or the classes of the image as ROIs (with holes), exportable as vector layers", //
			"tool:rasterize", "ROIs or a vector file burned into a raster on the grid of the image (mask, number, group or attribute)", //
			"tool:distance", "The distance of each pixel to the nearest feature (ROIs, a mask, thresholded pixels or values) in map units (gdal_proximity)", //
			"tool:sieve", "Removes the areas of a classified raster smaller than a size: they get the class of their largest neighbour (gdal_sieve)", //
			"tool:stackbands", "Separate band files (e.g. the SR_B*.TIF of a Landsat scene or the B*.jp2 of Sentinel-2) as one georeferenced stack on a common grid: the bands sorted and named (B4 Red, ...), Landsat Collection 2 with the scale factors of the MTL file (reflectance, temperature in Kelvin), a band of another pixel size resampled", //
			"tool:bandmath", "A formula of the bands of the current image as a new 32-bit image: presets NDVI, EVI, SAVI, NDWI, MNDWI, NBR, NDBI, NDSI with the band names (red, nir, swir1, ...) or band numbers (b1, b2, ...); + - * / ^, comparisons, sqrt, abs, log, exp, min, max", //
			"tool:fill", "Fills the gaps (no data, a value or the ROIs) of a raster by interpolation from the pixels around them (gdal_fillnodata)", //
			"tool:interpolate", "A raster on the grid of the image interpolated from point ROIs or a vector file: inverse distance, nearest, moving average, linear (gdal_grid)", //
			"tool:extract", "The selection (or the whole image) of a raster opened as a level (a large raster, the pyramid view) read at the full resolution of the raster as new georeferenced image (a polygon selection is kept)", //
			"tool:overviews", "Builds the overviews (pyramids) of a raster file as gdaladdo: an external .ovr file next to the raster (or inside a GeoTIFF) for fast zooming out of large rasters", //
			"tool:opengpx", "Opens a GPS track (GPX): the waypoints, routes and tracks as ROIs of the current image or of a new image with a background map of their area (with the GPX fields as attributes), optionally as a layer in WorldWind", //
			"tool:savegpx", "Writes the ROIs (ROI Manager, else the overlay) of the current georeferenced image as GPX for GPS devices and apps: points as waypoints, lines and the outlines of areas as tracks in longitude/latitude, with the names and attributes", //
			"tool:newimage", "A georeferenced image of an area with a background map (OpenStreetMap, OpenTopoMap, Sentinel-2 satellite, WorldWind layers) or empty: choose the area in a zoomable map preview or take what the WorldWind view shows; draw ROIs and export them as vector layers, paint or rasterize vectors", //
			"tool:worldwindimage", "One click: a georeferenced image (Web Mercator) of what the WorldWind view shows, with its area, its topmost map layer with an open licence and its pixels", //
			"tool:kriging", "A raster on the grid of the image by kriging of point ROIs or a vector file in R (gstat): the variogram fitted to the points (automatic or a chosen model), ordinary or universal kriging with a trend, the prediction and the kriging variance", //
			"tool:points", "The values of the open rasters (all channels) at the point ROIs as table, with the attributes of the points (e.g., for R)", //
			"tool:landscape", "Landscape metrics of a classified raster (FRAGSTATS): area, patches, edges, shape, aggregation of the classes, diversity and contagion of the landscape, a table and image of the patches", //
			"tool:window", "Diversity (Shannon, Simpson), richness, evenness, the proportion of a class or the majority in a moving window as image");

	private static Map<String, String> pairs(String... keyValues) {
		Map<String, String> m = new java.util.HashMap<>();
		for (int i = 0; i + 1 < keyValues.length; i += 2) {
			m.put(keyValues[i], keyValues[i + 1]);
		}
		return Map.copyOf(m);
	}

	private final List<Image> images = new ArrayList<>();
	private Font bold;
	private ScrolledComposite scroll;
	private Composite content;
	private Label gdal, image;
	private Button load;
	private ImagePlus shownImage;
	private String shownState;
	private Runnable tick;

	@Override
	public void createPartControl(Composite parent) {
		scroll = new ScrolledComposite(parent, SWT.V_SCROLL);
		content = new Composite(scroll, SWT.NONE);
		GridLayout cl = new GridLayout(1, false);
		cl.marginWidth = 6;
		cl.marginHeight = 6;
		cl.verticalSpacing = 6;
		content.setLayout(cl);
		scroll.setContent(content);
		scroll.setExpandHorizontal(true);
		scroll.setExpandVertical(true);
		scroll.addListener(SWT.Resize, e -> relayout());

		/* The state: GDAL (the actions which need it load it) and the current image */
		Composite state = new Composite(content, SWT.NONE);
		GridLayout sl = new GridLayout(2, false);
		sl.marginWidth = 0;
		sl.marginHeight = 0;
		sl.verticalSpacing = 2;
		state.setLayout(sl);
		state.setLayoutData(new GridData(SWT.FILL, SWT.TOP, true, false));
		gdal = new Label(state, SWT.WRAP);
		FontData[] fd = gdal.getFont().getFontData();
		for (FontData f : fd) {
			f.setStyle(SWT.BOLD);
		}
		bold = new Font(gdal.getDisplay(), fd);
		gdal.setFont(bold);
		gdal.setLayoutData(wrap(1));
		load = new Button(state, SWT.PUSH);
		load.setText("Load");
		load.setToolTipText("Loads GDAL (asks to activate it if it is not activated in the preferences)");
		load.setLayoutData(new GridData(SWT.RIGHT, SWT.CENTER, false, false));
		load.addListener(SWT.Selection, e -> {
			GdalActivation.ensureLoaded(load.getShell());
			updateStatus();
		});
		/* One line each for the image and its coordinate system (a long title is shortened in the middle, the full text is the tooltip): the buttons below stay in place */
		image = new Label(state, SWT.NONE);
		image.setLayoutData(wrap(2));
		image.addListener(SWT.Resize, e -> fitImage());

		ICommandService commands = getSite().getService(ICommandService.class);
		for (String[] g : GROUPS) {
			Group group = new Group(content, SWT.NONE);
			group.setText(g[0]);
			GridLayout gl = new GridLayout(3, true);
			gl.marginWidth = 4;
			gl.marginHeight = 4;
			gl.horizontalSpacing = 4;
			gl.verticalSpacing = 4;
			group.setLayout(gl);
			group.setLayoutData(new GridData(SWT.FILL, SWT.TOP, true, false));
			for (int i = 1; i + 2 < g.length; i += 3) {
				button(group, g[i], g[i + 1], g[i + 2], commands);
			}
			if ("Open".equals(g[0])) {
				recentButton(group);
			}
		}
		/* Files dropped on the view open as rasters, vector layers, GPX files or point clouds */
		GeoFiles.dropTarget(content);
		updateStatus();
		/* The current image (cheap: the state is compared) */
		tick = () -> {
			if (content.isDisposed()) {
				return;
			}
			updateImage();
			hideEmptyEditorArea();
			content.getDisplay().timerExec(1000, tick);
		};
		content.getDisplay().timerExec(1000, tick);
	}

	/* The recent files: a menu below the button */
	private void recentButton(Composite group) {
		Button b = new Button(group, SWT.PUSH);
		b.setText("Recent Files \u25BE");
		b.setToolTipText("Opens a recently opened raster, vector file, GPX file or point cloud.\nFiles can also be dropped on this view, on the image or on the Layers view.");
		b.setLayoutData(new GridData(SWT.FILL, SWT.CENTER, true, false, 3, 1));
		b.addListener(SWT.Selection, e -> {
			org.eclipse.swt.widgets.Menu menu = new org.eclipse.swt.widgets.Menu(b);
			java.util.List<GeoFiles.Recent> recent = GeoFiles.recent();
			if (recent.isEmpty()) {
				org.eclipse.swt.widgets.MenuItem none = new org.eclipse.swt.widgets.MenuItem(menu, SWT.PUSH);
				none.setText("No recent files");
				none.setEnabled(false);
			}
			for (GeoFiles.Recent r : recent) {
				org.eclipse.swt.widgets.MenuItem it = new org.eclipse.swt.widgets.MenuItem(menu, SWT.PUSH);
				it.setText(GeoFiles.menuText(r).replace("&", "&&"));
				it.addListener(SWT.Selection, x -> GeoFiles.open(b.getShell(), r.file(), r.kind()));
			}
			if (!recent.isEmpty()) {
				new org.eclipse.swt.widgets.MenuItem(menu, SWT.SEPARATOR);
				org.eclipse.swt.widgets.MenuItem clear = new org.eclipse.swt.widgets.MenuItem(menu, SWT.PUSH);
				clear.setText("Clear List");
				clear.addListener(SWT.Selection, x -> GeoFiles.clear());
			}
			org.eclipse.swt.graphics.Rectangle r = b.getBounds();
			menu.setLocation(b.getParent().toDisplay(r.x, r.y + r.height));
			menu.setVisible(true);
		});
	}

	private void button(Composite group, String name, String icon, String action, ICommandService commands) {
		Button b = new Button(group, SWT.PUSH);
		Image img = largeIcon(icon);
		if (img == null) {
			ImageDescriptor d = Bio7Plugin.getImageDescriptor(icon);
			img = d == null ? null : d.createImage(false);
		}
		if (img != null) {
			images.add(img);
			b.setImage(img);
		} else {
			b.setText(name);
		}
		GridData bd = new GridData(SWT.FILL, SWT.CENTER, true, false);
		bd.heightHint = 36;
		bd.widthHint = 44;
		b.setLayoutData(bd);
		String description = DESCRIPTIONS.containsKey(action) ? DESCRIPTIONS.get(action) : description(commands, action);
		b.setToolTipText(description == null || description.isBlank() ? name : name + "\n" + description);
		b.getAccessible().addAccessibleListener(new AccessibleAdapter() {
			@Override
			public void getName(AccessibleEvent e) {
				e.result = name;
			}
		});
		b.addListener(SWT.Selection, e -> run(action));
	}

	/*
	 * The editor area of the Geo perspective only with editors: hidden again when
	 * the last editor is closed or when a file opened from the Project Explorer
	 * showed it without an editor (e.g., an image opened in ImageJ).
	 */
	private void hideEmptyEditorArea() {
		try {
			IWorkbenchPage page = getSite().getPage();
			if (page == null || page.getPerspective() == null || !GeoPerspective.ID.equals(page.getPerspective().getId())) {
				return;
			}
			if (page.isEditorAreaVisible() && page.getEditorReferences().length == 0) {
				page.setEditorAreaVisible(false);
			}
		} catch (RuntimeException e) {
			/* No page (the view is closing) */
		}
	}

	/* The size of the icons of the buttons (the svg icons are drawn for 16 pixels) */
	private static final int ICON_SIZE = 22;

	/*
	 * An svg icon (with the icon color of the theme) drawn larger: a copy with the
	 * size ICON_SIZE in the state location (sharp at every zoom); null for other
	 * icons or on an error (then the icon in its own size).
	 */
	private static Image largeIcon(String path) {
		if (!path.endsWith(".svg")) {
			return null;
		}
		try {
			java.net.URL url = com.eco.bio7.util.IconColors.recolored(Bio7Plugin.PLUGIN_ID, path);
			if (url == null) {
				url = org.eclipse.core.runtime.FileLocator.find(Bio7Plugin.getDefault().getBundle(), org.eclipse.core.runtime.IPath.fromPortableString(path));
			}
			if (url == null) {
				return null;
			}
			String svg;
			try (java.io.InputStream in = url.openStream()) {
				svg = new String(in.readAllBytes(), java.nio.charset.StandardCharsets.UTF_8);
			}
			int start = svg.indexOf("<svg"), end = start < 0 ? -1 : svg.indexOf('>', start);
			if (end < 0) {
				return null;
			}
			String tag = svg.substring(start, end).replaceFirst("\\swidth=\"[^\"]*\"", " width=\"" + ICON_SIZE + "\"").replaceFirst("\\sheight=\"[^\"]*\"",
					" height=\"" + ICON_SIZE + "\"");
			String large = svg.substring(0, start) + tag + svg.substring(end);
			/* The name of the copy changes with the content (the icon color of the theme, a new version of the icon) */
			String name = path.replaceAll("^.*/", "").replace(".svg", "") + "_" + Integer.toHexString(large.hashCode()) + ".svg";
			java.nio.file.Path file = Bio7Plugin.getDefault().getStateLocation().append("icons_large").append(name).toFile().toPath();
			if (!java.nio.file.Files.exists(file)) {
				java.nio.file.Files.createDirectories(file.getParent());
				java.nio.file.Files.writeString(file, large, java.nio.charset.StandardCharsets.UTF_8);
			}
			return ImageDescriptor.createFromURL(file.toUri().toURL()).createImage(false);
		} catch (java.io.IOException | RuntimeException e) {
			return null;
		}
	}

	/* The description of a command (plugin.xml) as tooltip */
	private static String description(ICommandService commands, String id) {
		if (commands == null) {
			return null;
		}
		Command c = commands.getCommand(id);
		try {
			return c.isDefined() ? c.getDescription() : null;
		} catch (NotDefinedException e) {
			return null;
		}
	}

	private void run(String action) {
		Shell shell = content.getShell();
		if (action.startsWith("view:")) {
			try {
				getSite().getPage().showView(action.substring(5));
			} catch (PartInitException e) {
				MessageDialog.openError(shell, "GDAL", "The view could not be opened: " + e.getMessage());
			}
		} else if ("ortho".equals(action)) {
			if (GdalActivation.ensureLoaded(shell)) {
				new OrthoDialog(shell).open();
			}
		} else if ("camera".equals(action)) {
			if (GdalActivation.ensureLoaded(shell)) {
				new CameraDialog(shell).open();
			}
		} else if (action.startsWith("tool:")) {
			try {
				switch (action.substring(5)) {
				case "profile" -> GeoAnalysis.profile(shell);
				case "upright" -> GeoUpright.run(shell);
				case "zonal" -> GeoAnalysis.zonalStatistics(shell);
				case "measure" -> GeoAnalysis.measure(shell);
				case "terrain" -> GeoAnalysis.terrain(shell);
				case "clip" -> GeoAnalysis.clipReproject(shell);
				case "polygonize" -> {
					if (GeoAnalysis.polygonize(shell)) {
						execute(EXPORT_ROIS);
					}
				}
				case "rasterize" -> GeoAnalysis.rasterize(shell);
				case "distance" -> GeoRasterTools.distance(shell);
				case "plot3dterrain" -> GeoPlot3D.terrain(shell, false);
				case "plot3drois" -> GeoPlot3D.terrain(shell, true);
				case "plot3dstack" -> GeoPlot3D.stack(shell);
				case "hypsometry" -> GeoPlot3D.distribution(shell);
				case "charts2d" -> GeoCharts.open(shell);
				case "plot3dimage" -> GeoPlot3D.viewImage(shell);
				case "plot3danim" -> GeoAnimation.open(shell);
				case "plot3dexport" -> com.eco.bio7.spatial.SpatialView.exportPlot(shell);
				case "geomlayer" -> GeoGeometryView.show(GeoGeometry.LAYER);
				case "geomoverlay" -> GeoGeometryView.show(GeoGeometry.OVERLAY);
				case "geomrelations" -> GeoGeometryView.show(GeoGeometry.RELATION);
				case "geomconstruct" -> GeoGeometryView.show(GeoGeometry.BUILD);
				case "sieve" -> GeoRasterTools.sieve(shell);
				case "fill" -> GeoRasterTools.fillGaps(shell);
				case "stackbands" -> {
					if (GdalActivation.ensureLoaded(shell)) {
						GeoBands.stack(shell);
					}
				}
				case "bandmath" -> GeoBands.math(shell);
				case "interpolate" -> GeoRasterTools.interpolate(shell);
				case "kriging" -> GeoRasterTools.kriging(shell);
				case "extract" -> GeoLargeRaster.extract(shell);
				case "overviews" -> GeoOverviews.build(shell);
				case "newimage" -> GeoNewImage.create(shell);
				case "worldwindimage" -> GeoNewImage.fromWorldWind(shell);
				case "points" -> GeoRasterTools.valuesAtPoints(shell);
				case "convert" -> GeoConvert.open(shell);
				case "batch" -> GeoBatch.open(shell);
				case "mosaic" -> GeoMosaic.open(shell);
				case "odm" -> GeoDroneMap.open(shell);
				case "stitch" -> StackStitch.open(shell);
				case "landscape" -> GeoLandscape.metrics(shell);
				case "window" -> GeoLandscape.movingWindow(shell);
				case "fromimage" -> GeoTransfer.fromImage(shell);
				case "extend" -> GeoExtend.open(shell);
				case "attrtable" -> GeoAttributes.toTable(shell);
				case "tableattr" -> GeoAttributes.fromTable(shell);
				case "vectorlayer" -> GeoVectorLayer.edit(shell);
				case "addfeature" -> GeoVectorLayer.addSelection(shell);
				case "savelayer" -> GeoVectorLayer.save(shell, false);
				case "roislayer" -> GeoVectorLayer.fromRois(shell);
				case "maplayout" -> GeoMapLayout.export(shell);
				case "maplayoutagain" -> GeoMapLayout.again(shell);
				case "mapplot" -> GeoMapLayout.addPlot(shell);
				case "opengpx" -> GeoGpx.open(shell);
				case "savegpx" -> GeoGpx.export(shell);
				case "dbload" -> GeoDatabase.load(shell);
				case "dbsave" -> GeoDatabase.save(shell);
				case "dbsql" -> GeoDatabaseSql.open(shell);
				case "dbconnections" -> GeoDatabase.connections(shell);
				default -> {
				}
				}
			} catch (RuntimeException | LinkageError e) {
				MessageDialog.openError(shell, "GDAL", "The action failed: " + (e.getMessage() != null ? e.getMessage() : e.toString()));
			}
		} else {
			execute(action);
		}
		if (!content.isDisposed()) {
			updateStatus();
		}
	}

	@Override
	public void dispose() {
		for (Image i : images) {
			i.dispose();
		}
		images.clear();
		if (bold != null) {
			bold.dispose();
		}
		super.dispose();
	}

	private void execute(String commandId) {
		IHandlerService handlers = getSite().getService(IHandlerService.class);
		try {
			handlers.executeCommand(commandId, null);
		} catch (NotEnabledException e) {
			MessageDialog.openInformation(content.getShell(), "GDAL", "The action is not available now (e.g., no image is open).");
		} catch (NotDefinedException | NotHandledException e) {
			MessageDialog.openError(content.getShell(), "GDAL", "The action is not available: " + e.getMessage());
		} catch (Exception e) {
			MessageDialog.openError(content.getShell(), "GDAL", "The action failed: " + e.getMessage());
		}
	}

	private void updateStatus() {
		boolean loaded = Gdal.isLoaded();
		String text;
		if (loaded) {
			String version;
			try {
				version = Gdal.version();
			} catch (RuntimeException | LinkageError e) {
				version = "";
			}
			text = "GDAL " + version;
		} else {
			text = GdalPreferences.isEnabled() ? "GDAL activated (loaded when used)" : "GDAL not activated (point clouds work without it)";
		}
		gdal.setText(text);
		load.setVisible(!loaded);
		((GridData) load.getLayoutData()).exclude = loaded;
		shownState = null;
		updateImage();
	}

	/* The current image and its coordinate system */
	private void updateImage() {
		ImagePlus imp = WindowManager.getCurrentImage();
		GeoReference g = imp == null ? null : GeoReference.of(imp);
		String crs = imp != null && imp.getProperty(ij.gui.Plot.PROPERTY_KEY) != null ? "a plot" : g == null ? "not georeferenced" : g.crsName != null ? g.crsName : "map units of the calibration";
		String state = imp == null ? "Image: none" : "Image: " + imp.getTitle() + "\n" + crs;
		if (imp == shownImage && state.equals(shownState)) {
			return;
		}
		shownImage = imp;
		shownState = state;
		image.setToolTipText(imp == null ? null : state);
		fitImage();
		relayout();
	}

	/* The image lines shortened to the width of the label (the middle replaced by an ellipsis) */
	private void fitImage() {
		if (image.isDisposed() || shownState == null) {
			return;
		}
		/* The width less a margin (the label draws its text with an inset) */
		int w = image.getSize().x - 8;
		if (w <= 0) {
			image.setText(shownState);
			return;
		}
		GC gc = new GC(image);
		try {
			StringBuilder b = new StringBuilder();
			for (String line : shownState.split("\n")) {
				if (b.length() > 0) {
					b.append('\n');
				}
				b.append(shorten(gc, line, w));
			}
			String t = b.toString();
			if (!t.equals(image.getText())) {
				image.setText(t);
			}
		} finally {
			gc.dispose();
		}
	}

	/* The longest text with the start and the end of the line (e.g., the file extension) which fits */
	static String shorten(GC gc, String line, int w) {
		if (gc.textExtent(line).x <= w) {
			return line;
		}
		int lo = 0, hi = line.length();
		String best = "\u2026";
		while (lo <= hi) {
			int n = (lo + hi) / 2, tail = n / 3, head = n - tail;
			String t = line.substring(0, head) + "\u2026" + line.substring(line.length() - tail);
			if (gc.textExtent(t).x <= w) {
				best = t;
				lo = n + 1;
			} else {
				hi = n - 1;
			}
		}
		return best;
	}

	/* The content as wide as the view (the texts wrap) */
	private void relayout() {
		if (scroll.isDisposed()) {
			return;
		}
		int width = Math.max(140, scroll.getClientArea().width);
		content.layout(true, true);
		scroll.setMinSize(content.computeSize(width, SWT.DEFAULT));
	}

	private static GridData wrap(int span) {
		GridData d = new GridData(SWT.FILL, SWT.CENTER, true, false, span, 1);
		d.widthHint = 80;
		return d;
	}

	@Override
	public void setFocus() {
		if (!content.isDisposed()) {
			updateStatus();
			content.setFocus();
		}
	}
}

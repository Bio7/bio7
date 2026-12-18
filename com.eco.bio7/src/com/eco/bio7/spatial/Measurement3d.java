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
package com.eco.bio7.spatial;

import java.util.ArrayList;
import java.util.List;

import org.eclipse.core.runtime.IProgressMonitor;
import org.eclipse.core.runtime.OperationCanceledException;
import org.eclipse.core.runtime.SubMonitor;
import org.eclipse.e4.ui.model.application.ui.MElementContainer;
import org.eclipse.e4.ui.model.application.ui.MUIElement;
import org.eclipse.e4.ui.model.application.ui.advanced.MPlaceholder;
import org.eclipse.e4.ui.model.application.ui.basic.MPart;
import org.eclipse.e4.ui.model.application.ui.basic.MPartSashContainerElement;
import org.eclipse.e4.ui.model.application.ui.basic.MPartStack;
import org.eclipse.e4.ui.workbench.modeling.EModelService;
import org.eclipse.nebula.widgets.grid.Grid;
import org.eclipse.nebula.widgets.grid.GridColumn;
import org.eclipse.nebula.widgets.grid.GridItem;
import org.eclipse.swt.SWT;
import org.eclipse.swt.custom.CTabFolder;
import org.eclipse.swt.graphics.Color;
import org.eclipse.swt.widgets.Display;
import org.eclipse.ui.IViewPart;
import org.eclipse.ui.IViewReference;
import org.eclipse.ui.IWorkbenchPage;
import org.eclipse.ui.IWorkbenchWindow;
import org.eclipse.ui.PartInitException;
import org.eclipse.ui.PlatformUI;

import com.eco.bio7.rbridge.Bio7Grid;
import com.eco.bio7.rbridge.RTable;
import com.jogamp.opengl.GL2;
import com.jogamp.opengl.GLContext;

import ij.IJ;
import ij.ImagePlus;
import ij.ImageStack;
import ij.measure.Calibration;
import ij.process.ImageProcessor;

/**
 * Measurements of the iso surface and the volume in the 3D view. The results
 * are displayed in new sheets of the Bio7 table:
 * <ul>
 * <li>The objects of the iso surface (connected parts of the mesh): volume,
 * surface area, sphericity, centroid, ellipsoid axes, Feret diameter, holes,
 * bounding box.</li>
 * <li>The statistics of the voxels in the region of the clipping (box, plane
 * and mask) and the volume above a threshold.</li>
 * <li>Points picked with the mouse on the displayed data (the position, the
 * value and the distances like a ruler, see Clipping.TOOL_PICK).</li>
 * </ul>
 * The values are calibrated (the unit of the image).
 */
public class Measurement3d {

	private final IsoSurface iso;
	private final VolumeRenderer volume;
	private final Clipping clipping;
	/*
	 * The picked points (relative positions 0 - 1, y = 0 is the first row) and the
	 * position of the value (inside of the surface)
	 */
	private final List<double[]> points = new ArrayList<>();
	/* The highlighted triangles of the points: {mesh, triangles} (null for the volume) */
	private final List<int[][]> pointTriangles = new ArrayList<>();
	/*
	 * The path along the surface from the previous point of a line to a point
	 * (relative positions, from the previous point to the point) or null (a
	 * straight segment)
	 */
	private final List<double[][]> pointDrapes = new ArrayList<>();
	/* The lines follow the surface (see setFollowSurface) */
	private volatile boolean followSurface;
	/* The segmented lines and the areas (polygon, freehand) are fitted with a spline (see setFitSpline) */
	private volatile boolean fitSpline;
	/*
	 * The selected measurement (edited with its handles): an area, a single point
	 * or a line (path and kind of the points); -1 = none
	 */
	private int selectedArea = -1, selectedPoint = -1, selectedPath = -1, selectedKind = -1;
	private static final float[] SELECTED_COLOR = { 1f, 0.85f, 0.1f };
	private static final float[] ACTIVE_COLOR = { 1f, 0.3f, 0.2f };
	/* The active point of the selection (the last pressed or added point, deleted with the Delete key) */
	private Handle activeHandle;
	private Grid pointGrid;
	private int minObjectSize = 10;
	/* 0 = no maximum */
	private int maxObjectSize = 0;
	/*
	 * The image is a lower level of a pyramid (see ij.gui.VolumeProvider): the
	 * objects, the region and the volume tool are measured at level 0 (see
	 * PyramidMeasure), the last measurement of the objects (used again while the
	 * settings are the same)
	 */
	private boolean usePyramid = true;
	private PyramidResult pyramidResult;

	/* The measured objects: the mesh, the object number of the vertices and the labels */
	private boolean highlightObjects = true;
	/*
	 * The measured objects are shown (colors and numbers): false if they were only
	 * measured for the volume tool (the object of a click), then only the measured
	 * volume is displayed
	 */
	private boolean objectsShown;
	private int[] objectMesh;
	private int[] vertexObject;
	/* The measured surface (full resolution) and the object numbers of its vertices */
	private IsoSurface.MeasureData measuredData;
	private int[] measuredObject;
	/* rx, ry, rz (relative centroid), number */
	private double[][] objectLabels;
	/* The colors of the vertices (not dimmed), the selected object (0 = none) and its table */
	private float[] objectColors;
	private int selectedObject;
	private int objectCount;
	private Grid objectGrid;
	/* The sheet of the nearest neighbor distances of the current objects (see measureDistances) */
	private Grid distanceGrid;
	/* The rectangles of the displayed labels (window pixels from the bottom): x0, y0, x1, y1, number */
	private final List<int[]> labelBounds = new ArrayList<>();
	/* The lines between the nearest surface points (relative x, y, z of both points) */
	private List<double[]> distanceLines;
	/* The folder for the CSV files of all distance matrices (null: no files) and the last files */
	private java.io.File matrixFolder;
	private List<java.io.File> matrixFiles = new ArrayList<>();
	private int[] distanceMesh;
	private DigitAtlas atlas;
	private GLContext atlasContext;
	private int labelViewportHeight;
	private static final float[] PICK_COLOR = { 1f, 0.15f, 0.55f };
	private static final float[] OUTLINE_COLOR = { 0.15f, 0f, 0.1f };
	private static final float[] NEIGHBOR_COLOR = { 0.95f, 0.95f, 0.95f };

	/* The surface in the clipping box at a higher resolution of a pyramid (see PyramidDetail) */
	private PyramidDetail detail;

	/**
	 * Shows the surface in the clipping box at the full resolution of a pyramid
	 * (level 0, or the finest level whose box fits into the memory) instead of the
	 * displayed lower level, e.g. to check the iso value on the real data. Only for
	 * a stack of a pyramid displayed at a lower resolution.
	 */
	public void setPyramidDetail(boolean enabled) {
		detail().setEnabled(enabled);
	}

	/** Returns true if the surface in the clipping box is shown at the full resolution of a pyramid. */
	public boolean isPyramidDetail() {
		return detail().isEnabled();
	}

	/** Returns a short text about the shown detail of a pyramid (its level and size), else an empty text. */
	public String getPyramidDetailInfo() {
		return detail().getInfo();
	}

	private synchronized PyramidDetail detail() {
		if (detail == null) {
			detail = new PyramidDetail(iso, clipping);
		}
		return detail;
	}

	/* Draws the detail of a pyramid (inside of the clipping, see SpatialStructure) */
	void renderDetail(GL2 gl, double[] bounds, boolean flip) {
		PyramidDetail d = detail;
		if (d != null) {
			d.render(gl, bounds, flip);
		}
	}

	Measurement3d(IsoSurface iso, VolumeRenderer volume, Clipping clipping) {
		this.iso = iso;
		this.volume = volume;
		this.clipping = clipping;
		clipping.setPickListener(this::pick);
		clipping.setMeasureToolListener(new ToolHandler());
		clipping.addChangeListener(this::toolChanged);
	}

	/** Returns the minimum size of a measured object (voxels of the data). */
	public synchronized int getMinObjectSize() {
		return minObjectSize;
	}

	/**
	 * Sets the minimum size of a measured object (voxels of the data), smaller
	 * objects (e.g., noise) are not measured.
	 */
	public synchronized void setMinObjectSize(int voxels) {
		minObjectSize = Math.max(0, voxels);
	}

	/** Returns the maximum size of a measured object (voxels of the data, 0 = no maximum). */
	public synchronized int getMaxObjectSize() {
		return maxObjectSize;
	}

	/**
	 * Sets the maximum size of a measured object (voxels of the data), larger
	 * objects are not measured (e.g., a background). 0 measures all objects (the
	 * default).
	 */
	public synchronized void setMaxObjectSize(int voxels) {
		maxObjectSize = Math.max(0, voxels);
	}

	/**
	 * Returns true if the measurements use the full resolution (level 0) of a
	 * pyramid image (see setUsePyramid).
	 */
	public synchronized boolean isUsePyramid() {
		return usePyramid;
	}

	/**
	 * If the image of the 3D view is a lower level of a pyramid (e.g. an OME-Zarr
	 * image opened with the pyramid view, see ij.gui.VolumeProvider) the objects
	 * of the iso surface, the distances, the region and the object of the volume
	 * tool are measured at the full resolution (level 0, read in blocks) while the
	 * lower level is displayed (default: true). False measures the image itself.
	 */
	public synchronized void setUsePyramid(boolean use) {
		usePyramid = use;
	}

	/**
	 * Returns true if the image of the iso surface is a lower level of a pyramid
	 * whose full resolution is measured (see setUsePyramid).
	 */
	public boolean isPyramidMeasured() {
		return pyramid() != null;
	}

	/* The measurement at level 0 of a pyramid or null (the image is the full resolution or the option is off) */
	private PyramidMeasure pyramid() {
		if (!isUsePyramid()) {
			return null;
		}
		try {
			return PyramidMeasure.of(iso, getMinObjectSize(), getMaxObjectSize());
		} catch (LinkageError e) {
			/* A SWTImageJ without ij.gui.VolumeProvider: the image itself is measured */
			return null;
		}
	}

	/* The objects of level 0 of a pyramid: the meshes of all objects (one mesh) and their rows */
	private static final class PyramidResult {
		List<Object> key;
		IsoSurface.MeasureData data;
		Parts parts;
		/* The measured objects (index: the last column of the rows of parts) and their measurement */
		List<PyramidMeasure.ObjectResult> objects;
		PyramidMeasure measure;
		/* Table only: the objects without their meshes (data has a few vertices of each object) */
		boolean tableOnly;
	}

	/* Table only (pyramid): the meshes of the objects are not kept (see setTableOnly) */
	private volatile boolean tableOnly;

	/**
	 * Table only, for very many objects of a pyramid measured at level 0 (see
	 * setUsePyramid): the meshes of the objects are not kept, only their rows (the
	 * same values). The colors of the display come from a few vertices of each
	 * object, the surface distances mesh the objects again (exact, slower). The
	 * matrix of the surface distances is not saved as a file. Also switched on
	 * automatically if the meshes would need more than a sixth of the free memory.
	 */
	public void setTableOnly(boolean tableOnly) {
		this.tableOnly = tableOnly;
	}

	/** Returns true if table only is selected (see setTableOnly). */
	public boolean isTableOnly() {
		return tableOnly;
	}

	/* Measures the objects of level 0 (or uses the last measurement with the same settings), null after an error */
	private PyramidResult pyramidObjects(PyramidMeasure pm) {
		return pyramidObjects(pm, null);
	}

	/* monitor: the progress of the blocks and the objects (canceled: OperationCanceledException) */
	private PyramidResult pyramidObjects(PyramidMeasure pm, IProgressMonitor monitor) {
		synchronized (this) {
			if (pyramidResult != null && pyramidResult.key.equals(pm.key) && (!tableOnly || pyramidResult.tableOnly)) {
				return pyramidResult;
			}
		}
		List<PyramidMeasure.ObjectResult> list;
		synchronized (this) {
			/* The meshes of a former measurement are no longer needed */
			pyramidResult = null;
		}
		pm.tableOnly = tableOnly;
		pm.monitor = monitor != null ? SubMonitor.convert(monitor, 1000) : null;
		pm.resetProgress();
		try {
			list = pm.measureAll();
		} catch (java.io.IOException e) {
			IJ.log("The full resolution of the pyramid could not be read: " + e.getMessage());
			return null;
		} finally {
			pm.monitor = null;
		}
		int nv = 0, nt = 0, coarser = 0;
		for (PyramidMeasure.ObjectResult o : list) {
			nv += o.vertices.length / 3;
			nt += o.triangles.length;
			if (o.level > 0) {
				coarser++;
			}
		}
		float[] v = new float[nv * 3];
		int[] t = new int[nt];
		int[] component = new int[nv];
		List<double[]> rows = new ArrayList<>();
		int vi = 0, ti = 0;
		for (int i = 0; i < list.size(); i++) {
			PyramidMeasure.ObjectResult o = list.get(i);
			int n = o.vertices.length / 3;
			System.arraycopy(o.vertices, 0, v, vi * 3, o.vertices.length);
			for (int k = 0; k < o.triangles.length; k++) {
				t[ti + k] = o.triangles[k] + vi;
			}
			java.util.Arrays.fill(component, vi, vi + n, i);
			double[] row = java.util.Arrays.copyOf(o.row, ISO_COLUMNS.length + 1);
			row[ISO_COLUMNS.length] = i;
			rows.add(row);
			vi += n;
			ti += o.triangles.length;
		}
		PyramidResult r = new PyramidResult();
		r.key = pm.key;
		r.data = pm.data(0);
		r.data.vertices = v;
		r.data.triangles = t;
		r.data.pyramidNote = pm.note(coarser);
		r.parts = new Parts();
		r.parts.rows = rows;
		r.parts.component = component;
		r.parts.count = list.size();
		r.objects = list;
		r.measure = pm;
		r.tableOnly = pm.compacted;
		synchronized (this) {
			pyramidResult = r;
		}
		return r;
	}

	/* The calibrated extent and the unit of the data */
	private static class Scale {
		double sizeX, sizeY, sizeZ; // the size of the data
		double voxelVolume; // the volume of a voxel of the source
		String unit;
	}

	/* ---------------------------- Iso surface ---------------------------- */

	/** The columns of the iso surface measurement (see measureIsoSurface). */
	public static final String[] ISO_COLUMNS = { "Volume", "Surface Area", "Sphericity", "Centroid X", "Centroid Y",
			"Centroid Z", "Axis 1", "Axis 2", "Axis 3", "Elongation", "Flatness", "Feret Diameter", "Holes",
			"Mean Inside Value", "Min X", "Min Y", "Min Z", "Max X", "Max Y", "Max Z", "Vertices", "Triangles" };

	/**
	 * Measures the objects (connected parts) of the iso surface mesh, sorted by
	 * the volume. The axes are the lengths of the axes of the ellipsoid with the
	 * same moments of inertia. Holes is the number of tunnels (genus). Mean Inside
	 * Value is the mean of the data one voxel inside of the surface.
	 *
	 * @param showTable true displays the results in a new sheet of the Bio7 table
	 * @return a row for each object with the values of ISO_COLUMNS or null if no
	 *         surface is available
	 */
	public double[][] measureIsoSurface(boolean showTable) {
		return measureIsoSurface(showTable, true);
	}

	/**
	 * Measures the objects (see measureIsoSurface(boolean)) with the progress of
	 * the steps (the blocks and the objects of level 0 of a pyramid).
	 *
	 * @param monitor the progress or null
	 * @return the rows of the objects or null if no surface is available or the
	 *         measurement was canceled
	 */
	public double[][] measureIsoSurface(boolean showTable, IProgressMonitor monitor) {
		SubMonitor progress = SubMonitor.convert(monitor, "Measuring the iso surface objects", 100);
		try {
			return measureIsoSurface(showTable, true, progress);
		} catch (OperationCanceledException e) {
			return null;
		} finally {
			IJ.showProgress(1.0);
			IJ.showStatus("");
			if (monitor != null) {
				monitor.done();
			}
		}
	}

	/*
	 * show: the objects are shown with colors and numbers (false: only measured, e.g.,
	 * for the object of a click with the volume tool)
	 */
	private double[][] measureIsoSurface(boolean showTable, boolean show) {
		return measureIsoSurface(showTable, show, SubMonitor.convert(null));
	}

	private double[][] measureIsoSurface(boolean showTable, boolean show, SubMonitor progress) {
		IsoSurface.MeasureData m;
		IsoSurface.MeasureData display = iso.getMeasureData();
		Parts parts;
		PyramidMeasure pyramid = pyramid();
		if (pyramid != null) {
			/* A lower level of a pyramid is displayed: the objects of level 0 (read in blocks) */
			if (display == null || display.vertices == null) {
				return null;
			}
			PyramidResult r = pyramidObjects(pyramid, progress.split(90));
			if (r == null) {
				return null;
			}
			m = r.data;
			parts = r.parts;
		} else {
			/* The full resolution (also if the display is reduced) */
			progress.subTask("Computing the surface at the full resolution");
			m = iso.getMeasurementData();
			progress.split(40);
			if (m == null || m.vertices == null || m.triangles == null || m.triangles.length == 0 || display == null
					|| display.vertices == null) {
				return null;
			}
			progress.subTask("Measuring the objects");
			parts = measureParts(m, getMinObjectSize(), getMaxObjectSize());
			progress.split(50);
		}
		progress.subTask("Showing the objects" + (showTable ? " and the table" : ""));
		List<double[]> rows = parts.rows;
		int[] component = parts.component;
		int count = parts.count;
		int nv = component.length;
		int[] t = m.triangles;
		double sx = m.stepX * m.pixelSize, sy = m.stepY * m.pixelSize, sz = m.stepZ * m.pixelSize;
		rows.sort((r1, r2) -> Double.compare(r2[0], r1[0]));
		/* The object numbers (1 - n, sorted by the volume), the colors and the labels */
		int[] number = new int[count];
		double[][] labels = new double[rows.size()][];
		double sizeX = m.nx * sx, sizeY = m.ny * sy, sizeZ = m.nz * sz;
		double[][] result = new double[rows.size()][];
		for (int i = 0; i < rows.size(); i++) {
			double[] row = rows.get(i);
			number[(int) row[ISO_COLUMNS.length]] = i + 1;
			labels[i] = new double[] { row[3] / sizeX, row[4] / sizeY, row[5] / sizeZ, i + 1 };
			result[i] = toFileCoordinates(java.util.Arrays.copyOf(row, ISO_COLUMNS.length), m.origin);
		}
		int[] objectOfVertex = new int[nv];
		for (int i = 0; i < nv; i++) {
			objectOfVertex[i] = number[component[i]];
		}
		/* The objects of the displayed vertices (the nearest measured vertex if the display is reduced) */
		int[] displayObject = display.triangles == t ? objectOfVertex
				: nv == 0 ? new int[display.vertices.length / 3] : mapToDisplay(m, objectOfVertex, display);
		int nd = displayObject.length;
		float[] colors = new float[nd * 3];
		for (int i = 0; i < nd; i++) {
			int object = displayObject[i];
			int rgb = object > 0 ? objectColor(object) : 0x808080;
			colors[i * 3] = ((rgb >> 16) & 0xff) / 255f;
			colors[i * 3 + 1] = ((rgb >> 8) & 0xff) / 255f;
			colors[i * 3 + 2] = (rgb & 0xff) / 255f;
		}
		synchronized (this) {
			objectMesh = display.triangles;
			vertexObject = displayObject;
			measuredData = m;
			measuredObject = objectOfVertex;
			objectRows = result;
			objectLabels = labels;
			objectColors = colors;
			objectCount = result.length;
			selectedObject = 0;
			/* The sheets of a former measurement don't fit the new objects */
			objectGrid = null;
			distanceGrid = null;
			objectsShown = show;
			if (highlightObjects && show) {
				iso.setObjectColors(colors, display.triangles);
			}
		}
		if (showTable) {
			String u = m.unit != null ? m.unit : "pixel";
			String[] header = new String[ISO_COLUMNS.length + 1];
			header[0] = "Object";
			String[] units = { u + "^3", u + "^2", "", u, u, u, u, u, u, "", "", u, "", "", u, u, u, u, u, u, "", "" };
			for (int k = 0; k < ISO_COLUMNS.length; k++) {
				header[k + 1] = ISO_COLUMNS[k] + (units[k].isEmpty() ? "" : " [" + units[k] + "]");
			}
			List<String[]> table = new ArrayList<>();
			int[] rowColors = new int[result.length + 2];
			double totalVolume = 0, totalArea = 0;
			for (int i = 0; i < result.length; i++) {
				String[] row = new String[header.length];
				row[0] = String.valueOf(i + 1);
				for (int k = 0; k < result[i].length; k++) {
					row[k + 1] = k == 12 || k >= 20 ? String.valueOf((long) result[i][k]) : format(result[i][k]);
				}
				totalVolume += result[i][0];
				totalArea += result[i][1];
				rowColors[i] = objectColor(i + 1);
				table.add(row);
			}
			String[] total = new String[header.length];
			java.util.Arrays.fill(total, "");
			total[0] = "Total";
			total[1] = format(totalVolume);
			total[2] = format(totalArea);
			table.add(total);
			rowColors[result.length] = -1;
			/* The settings of the measured surface (the results depend on them) */
			String[] settings = new String[header.length];
			java.util.Arrays.fill(settings, "");
			settings[0] = "Settings";
			String[] text = settings(m);
			System.arraycopy(text, 0, settings, 1, Math.min(text.length, header.length - 1));
			table.add(settings);
			rowColors[result.length + 1] = -1;
			String title = m.image != null ? m.image.getTitle() : "Model";
			Grid grid = showSheet("Iso Objects " + title, header, table, rowColors);
			if (grid != null) {
				synchronized (this) {
					objectGrid = grid;
				}
				addObjectSelection(grid);
				/* The sheet closed: the colors and the numbers of the objects are removed (in the UI thread) */
				Runnable closed = () -> {
					boolean current;
					synchronized (this) {
						current = objectGrid == grid;
						if (current) {
							objectGrid = null;
						}
					}
					if (current) {
						clearObjects();
					}
				};
				Display.getDefault().syncExec(() -> {
					if (!grid.isDisposed()) {
						grid.setData(RTable.SHEET_CLOSED, closed);
					}
				});
			}
		}
		return result;
	}

	/* The measured parts of a mesh: the rows (ISO_COLUMNS and the part), the part of every vertex, the number of parts */
	static final class Parts {
		List<double[]> rows;
		int[] component;
		int count;
	}

	/*
	 * Measures the objects (the connected parts with their cavities) of the mesh of
	 * the measure data: a row for each object with the values of ISO_COLUMNS and
	 * the number of the part (the last value), unsorted, only the objects with a
	 * volume of minVoxels - maxVoxels voxels of the data (maxVoxels 0: no maximum).
	 * Also used for the blocks of a pyramid (see PyramidMeasure).
	 */
	static Parts measureParts(IsoSurface.MeasureData m, int minVoxels, int maxVoxels) {
		float[] v = m.vertices;
		int[] t = m.triangles;
		int nv = v.length / 3;
		double sx = m.stepX * m.pixelSize, sy = m.stepY * m.pixelSize, sz = m.stepZ * m.pixelSize;
		/* The calibrated positions of the vertices (the center of a voxel) */
		double[] p = new double[nv * 3];
		for (int i = 0; i < nv; i++) {
			p[i * 3] = (v[i * 3] + 0.5) * sx;
			p[i * 3 + 1] = (v[i * 3 + 1] + 0.5) * sy;
			p[i * 3 + 2] = (v[i * 3 + 2] + 0.5) * sz;
		}
		/* The connected parts (union find) */
		int[] parent = new int[nv];
		for (int i = 0; i < nv; i++) {
			parent[i] = i;
		}
		for (int i = 0; i < t.length; i += 3) {
			union(parent, t[i], t[i + 1]);
			union(parent, t[i], t[i + 2]);
		}
		int[] component = new int[nv];
		int[] index = new int[nv];
		java.util.Arrays.fill(index, -1);
		int count = 0;
		for (int i = 0; i < nv; i++) {
			int root = find(parent, i);
			if (index[root] < 0) {
				index[root] = count++;
			}
			component[i] = index[root];
		}
		/* The inner surfaces (cavities) belong to the object which encloses them */
		int[] surfaces = new int[count];
		count = mergeCavities(p, t, component, count, surfaces);
		double[] vol = new double[count], area = new double[count];
		double[][] first = new double[count][3], second = new double[count][6];
		double[][] min = new double[count][3], max = new double[count][3];
		int[] vertices = new int[count], triangles = new int[count];
		double[] valueSum = new double[count];
		for (int c = 0; c < count; c++) {
			java.util.Arrays.fill(min[c], Double.MAX_VALUE);
			java.util.Arrays.fill(max[c], -Double.MAX_VALUE);
		}
		/* The values one voxel inside of the surface (the normals point outside, in double) */
		double[] normals = vertexNormals(v, t);
		for (int i = 0; i < nv; i++) {
			int c = component[i];
			vertices[c]++;
			for (int k = 0; k < 3; k++) {
				min[c][k] = Math.min(min[c][k], p[i * 3 + k]);
				max[c][k] = Math.max(max[c][k], p[i * 3 + k]);
			}
			/* The values of the stack (also with a selection of the values) */
			valueSum[c] += m.vertexValues != null ? m.vertexValues[i] + m.valuesOffset : m.values == null ? Double.NaN
					: IsoSurface.sampleDouble(m.values, m.nx, m.ny, m.nz, v[i * 3] - normals[i * 3] * m.resolution - m.ox,
							v[i * 3 + 1] - normals[i * 3 + 1] * m.resolution - m.oy, v[i * 3 + 2] - normals[i * 3 + 2] * m.resolution - m.oz)
							+ m.valuesOffset;
		}
		/*
		 * Volume, moments (signed tetrahedra with a reference point: the center of the
		 * box of the object; the same for closed surfaces, but without the
		 * cancellation of large terms of small objects far from the origin) and area
		 * of the triangles
		 */
		double[][] ref = new double[count][3];
		for (int c = 0; c < count; c++) {
			for (int k = 0; k < 3; k++) {
				ref[c][k] = min[c][k] <= max[c][k] ? (min[c][k] + max[c][k]) / 2 : 0;
			}
		}
		for (int i = 0; i < t.length; i += 3) {
			int a = t[i] * 3, b = t[i + 1] * 3, d = t[i + 2] * 3;
			int c = component[t[i]];
			triangles[c]++;
			double[] r = ref[c];
			double ax = p[a] - r[0], ay = p[a + 1] - r[1], az = p[a + 2] - r[2];
			double bx = p[b] - r[0], by = p[b + 1] - r[1], bz = p[b + 2] - r[2];
			double cx = p[d] - r[0], cy = p[d + 1] - r[1], cz = p[d + 2] - r[2];
			double tv = (ax * (by * cz - bz * cy) - ay * (bx * cz - bz * cx) + az * (bx * cy - by * cx)) / 6.0;
			vol[c] += tv;
			double sxs = ax + bx + cx, sys = ay + by + cy, szs = az + bz + cz;
			first[c][0] += tv * sxs / 4;
			first[c][1] += tv * sys / 4;
			first[c][2] += tv * szs / 4;
			double f = tv / 20.0;
			second[c][0] += f * (ax * ax + bx * bx + cx * cx + sxs * sxs);
			second[c][1] += f * (ay * ay + by * by + cy * cy + sys * sys);
			second[c][2] += f * (az * az + bz * bz + cz * cz + szs * szs);
			second[c][3] += f * (ax * ay + bx * by + cx * cy + sxs * sys);
			second[c][4] += f * (ax * az + bx * bz + cx * cz + sxs * szs);
			second[c][5] += f * (ay * az + by * bz + cy * cz + sys * szs);
			double ux = bx - ax, uy = by - ay, uz = bz - az, wx = cx - ax, wy = cy - ay, wz = cz - az;
			double nx = uy * wz - uz * wy, ny = uz * wx - ux * wz, nz = ux * wy - uy * wx;
			area[c] += 0.5 * Math.sqrt(nx * nx + ny * ny + nz * nz);
		}
		/* The vertices of the parts (sorted by the part) */
		int[] memberStart = new int[count + 1];
		for (int i = 0; i < nv; i++) {
			memberStart[component[i] + 1]++;
		}
		for (int c = 0; c < count; c++) {
			memberStart[c + 1] += memberStart[c];
		}
		int[] memberList = new int[nv];
		int[] memberFill = memberStart.clone();
		for (int i = 0; i < nv; i++) {
			memberList[memberFill[component[i]]++] = i;
		}
		/* The Euler characteristic V - E + F of the objects (the unique edges, also of non-manifold edges) */
		int[] edges = countEdges(t, component, nv, count);
		/* The object sizes in voxels of the stack (also for an upsampled stack, see IsoSurface.setMeasureResolution) */
		double stackVoxel = sx * sy * sz * Math.pow(m.resolution, 3);
		double minVolume = minVoxels * stackVoxel;
		double maxVolume = maxVoxels > 0 ? maxVoxels * stackVoxel : Double.MAX_VALUE;
		List<double[]> rows = new ArrayList<>();
		for (int c = 0; c < count; c++) {
			double V = Math.abs(vol[c]);
			if (V < minVolume || V > maxVolume || V == 0) {
				continue;
			}
			/* The centroid relative to the reference point (for the covariance) and in the data */
			double[] relative = { first[c][0] / vol[c], first[c][1] / vol[c], first[c][2] / vol[c] };
			double[] centroid = { ref[c][0] + relative[0], ref[c][1] + relative[1], ref[c][2] + relative[2] };
			double[][] cov = new double[3][3];
			cov[0][0] = second[c][0] / vol[c] - relative[0] * relative[0];
			cov[1][1] = second[c][1] / vol[c] - relative[1] * relative[1];
			cov[2][2] = second[c][2] / vol[c] - relative[2] * relative[2];
			cov[0][1] = cov[1][0] = second[c][3] / vol[c] - relative[0] * relative[1];
			cov[0][2] = cov[2][0] = second[c][4] / vol[c] - relative[0] * relative[2];
			cov[1][2] = cov[2][1] = second[c][5] / vol[c] - relative[1] * relative[2];
			double[] eigen = eigenvalues(cov);
			/* A solid ellipsoid with the semi-axis a has the variance a^2 / 5 */
			double[] axes = new double[3];
			for (int k = 0; k < 3; k++) {
				axes[k] = 2 * Math.sqrt(5 * Math.max(0, eigen[k]));
			}
			double sphericity = Math.cbrt(Math.PI) * Math.pow(6 * V, 2.0 / 3.0) / area[c];
			/*
			 * The genus (tunnels) of the closed surfaces of the object: the sum of (2 -
			 * chi) / 2 of the surfaces (the outer surface and the cavities)
			 */
			double euler = vertices[c] - edges[c] + triangles[c];
			double holes = Math.max(0, Math.round((2.0 * surfaces[c] - euler) / 2));
			/* The last value is the part (removed below) */
			rows.add(new double[] { V, area[c], sphericity, centroid[0], centroid[1], centroid[2], axes[0], axes[1],
					axes[2], axes[1] > 0 ? axes[0] / axes[1] : Double.NaN, axes[2] > 0 ? axes[1] / axes[2] : Double.NaN,
					feret(p, memberList, memberStart[c], memberStart[c + 1]), holes, valueSum[c] / vertices[c], min[c][0], min[c][1], min[c][2],
					max[c][0], max[c][1], max[c][2], vertices[c], triangles[c], c });
		}
		Parts parts = new Parts();
		parts.rows = rows;
		parts.component = component;
		parts.count = count;
		return parts;
	}

	/*
	 * An imported mesh: the centroid and the bounding box in the coordinates of
	 * the file (the y axis upwards), else unchanged!
	 */
	private static double[] toFileCoordinates(double[] row, double[] origin) {
		if (origin == null) {
			return row;
		}
		row[3] = origin[0] + row[3];
		row[4] = origin[1] - row[4];
		row[5] = origin[2] + row[5];
		double minY = origin[1] - row[18], maxY = origin[1] - row[15];
		row[14] = origin[0] + row[14];
		row[17] = origin[0] + row[17];
		row[15] = minY;
		row[18] = maxY;
		row[16] = origin[2] + row[16];
		row[19] = origin[2] + row[19];
		return row;
	}

	/**
	 * Returns the color (0xRRGGBB) of an object number (the colors of the objects
	 * in the 3D view and in the table).
	 */
	public static int objectColor(int number) {
		/* Golden angle hues (neighboring numbers have different colors) */
		float hue = (float) ((number * 0.618033988749895) % 1.0);
		float saturation = number % 2 == 0 ? 0.65f : 0.85f;
		return java.awt.Color.HSBtoRGB(hue, saturation, 0.95f) & 0xffffff;
	}

	/** Returns true if the measured objects are highlighted (colors and numbers). */
	public synchronized boolean isHighlightObjects() {
		return highlightObjects;
	}

	/**
	 * Highlights the measured objects with colors and numbers (the object numbers
	 * of the table) in the 3D view.
	 */
	public void setHighlightObjects(boolean highlight) {
		synchronized (this) {
			highlightObjects = highlight;
		}
		if (!highlight) {
			iso.setObjectColors(null, null);
		} else {
			/* Measured again for the colors */
			IsoSurface.MeasureData m = iso.getMeasureData();
			boolean shown;
			synchronized (this) {
				shown = objectsShown;
			}
			if (m != null && m.triangles != null && m.triangles == objectMesh) {
				measureIsoSurface(false, shown);
			}
		}
	}

	/**
	 * Selects a measured object (highlighted in the 3D view, the other objects are
	 * dimmed) and the row of the object in the table.
	 * 
	 * @param number the object number (1 - n, 0 removes the selection)
	 */
	public void selectObject(int number) {
		selectObject(number, true);
	}

	/** Returns the selected object (0 = none). */
	public synchronized int getSelectedObject() {
		return selectedObject;
	}

	private void selectObject(int number, boolean selectRow) {
		float[] colors;
		int[] mesh;
		Grid grid, distances;
		synchronized (this) {
			if (objectColors == null || vertexObject == null || number < 0 || number > objectCount) {
				return;
			}
			selectedObject = number;
			mesh = objectMesh;
			grid = objectGrid;
			distances = distanceGrid;
			colors = objectColors;
			if (number > 0) {
				/* The other objects are dimmed (mixed with gray) */
				colors = objectColors.clone();
				for (int i = 0; i < vertexObject.length; i++) {
					if (vertexObject[i] != number) {
						for (int k = 0; k < 3; k++) {
							colors[i * 3 + k] = 0.3f * colors[i * 3 + k] + 0.35f;
						}
					}
				}
			}
			if (!highlightObjects || !objectsShown) {
				return;
			}
		}
		iso.setObjectColors(colors, mesh);
		if (selectRow) {
			/* The row of the objects and of the distances (the distances in front) */
			if (grid != null) {
				selectTableRow(grid, number - 1);
			}
			if (distances != null) {
				selectTableRow(distances, number - 1);
			}
		}
	}

	/*
	 * Selects a row of a sheet of the Bio7 table (all columns, -1 = none), shows it
	 * and brings the sheet in front (the selection of a measurement in the 3D view)
	 */
	private static void selectTableRow(Grid grid, int row) {
		Display.getDefault().asyncExec(() -> {
			if (grid == null || grid.isDisposed()) {
				return;
			}
			/* The sheet may have been changed (rows or columns removed) */
			if (row < 0 || row >= grid.getItemCount() || grid.getColumnCount() == 0) {
				grid.deselectAll();
				return;
			}
			org.eclipse.swt.graphics.Point[] cells = new org.eclipse.swt.graphics.Point[grid.getColumnCount()];
			for (int c = 0; c < cells.length; c++) {
				cells[c] = new org.eclipse.swt.graphics.Point(c, row);
			}
			grid.setCellSelection(cells);
			grid.showItem(grid.getItem(row));
			CTabFolder folder = RTable.getTabFolder();
			if (folder != null && !folder.isDisposed()) {
				for (org.eclipse.swt.custom.CTabItem item : folder.getItems()) {
					if (item.getControl() == grid.getParent()) {
						folder.setSelection(item);
						RTable.setGrid(grid);
					}
				}
			}
			/* The Table view on top of its stack (not activated: the keys still go to the 3D view) */
			try {
				org.eclipse.ui.IWorkbenchWindow window = PlatformUI.getWorkbench().getActiveWorkbenchWindow();
				org.eclipse.ui.IWorkbenchPage page = window != null ? window.getActivePage() : null;
				org.eclipse.ui.IViewPart table = page != null ? page.findView(RTable.ID) : null;
				if (table != null && !page.isPartVisible(table)) {
					page.bringToTop(table);
				}
			} catch (RuntimeException e) {
				/* The workbench is closing */
			}
		});
	}

	/**
	 * Selects the object of the number label at the mouse position (in the 3D
	 * view, pixels from the top left). A click on the selected label removes the
	 * selection.
	 * 
	 * @return true if a label has been hit
	 */
	public boolean selectLabelAt(double x, double y) {
		int number;
		synchronized (this) {
			number = getLabelAt(x, y);
			if (number == 0) {
				return false;
			}
			if (number == selectedObject) {
				number = 0;
			}
		}
		selectObject(number, true);
		return true;
	}

	/**
	 * Returns the object number of the displayed label at the mouse position (in
	 * the 3D view, pixels from the top left) or 0.
	 */
	public synchronized int getLabelAt(double x, double y) {
		if (!highlightObjects || !objectsShown || labelBounds.isEmpty() || labelViewportHeight <= 0) {
			return 0;
		}
		double wy = labelViewportHeight - y;
		/* The label with the nearest center (neighboring labels can touch) */
		int number = 0;
		double best = Double.MAX_VALUE;
		for (int[] r : labelBounds) {
			if (x >= r[0] && x <= r[2] && wy >= r[1] && wy <= r[3]) {
				double dx = x - (r[0] + r[2]) / 2.0, dy = wy - (r[1] + r[3]) / 2.0;
				if (dx * dx + dy * dy < best) {
					best = dx * dx + dy * dy;
					number = r[4];
				}
			}
		}
		return number;
	}

	/*
	 * The object numbers of the vertices of the reduced display: the object of
	 * the nearest vertex of the measured surface (full resolution)!
	 */
	private static int[] mapToDisplay(IsoSurface.MeasureData m, int[] objectOfVertex, IsoSurface.MeasureData display) {
		float[] v = m.vertices;
		int nv = v.length / 3;
		double[] p = new double[nv * 3];
		int[] all = new int[nv];
		for (int i = 0; i < nv; i++) {
			/* Pixel coordinates of the voxel centers */
			p[i * 3] = (v[i * 3] + 0.5) * m.stepX;
			p[i * 3 + 1] = (v[i * 3 + 1] + 0.5) * m.stepY;
			p[i * 3 + 2] = (v[i * 3 + 2] + 0.5) * m.stepZ;
			all[i] = i;
		}
		KdTree tree = new KdTree(p, all);
		float[] dv = display.vertices;
		int nd = dv.length / 3;
		int[] result = new int[nd];
		double[] best = new double[2];
		for (int i = 0; i < nd; i++) {
			best[0] = Double.MAX_VALUE;
			best[1] = -1;
			tree.nearest((dv[i * 3] + 0.5) * display.stepX, (dv[i * 3 + 1] + 0.5) * display.stepY,
					(dv[i * 3 + 2] + 0.5) * display.stepZ, best);
			result[i] = best[1] >= 0 ? objectOfVertex[(int) best[1]] : 0;
		}
		return result;
	}

	/* A selected row (row i = object i + 1) highlights the object in the 3D view */
	private void addObjectSelection(Grid grid) {
		int[] mesh;
		synchronized (this) {
			mesh = objectMesh;
		}
		Display.getDefault().syncExec(() -> grid.addListener(SWT.Selection, _ -> {
			org.eclipse.swt.graphics.Point[] cells = grid.getCellSelection();
			if (cells.length > 0 && mesh == objectMesh) {
				int row = cells[0].y;
				selectObject(row < objectCount ? row + 1 : 0, false);
			}
		}));
	}

	/* ----------------------------- Distances ----------------------------- */

	/* The sheets of the centroid and the surface distance matrices are shown (see measureDistances) */
	private volatile boolean showDistanceMatrices;

	/**
	 * Shows the centroid and the surface distance matrices in sheets of the table
	 * (see measureDistances; off by default: only the sheet of the nearest
	 * neighbors). The matrices are returned by measureDistances in any case.
	 * 
	 * @param show true to show the sheets of the matrices
	 */
	public void setShowDistanceMatrices(boolean show) {
		showDistanceMatrices = show;
	}

	/** Returns true if the sheets of the distance matrices are shown (see setShowDistanceMatrices). */
	public boolean isShowDistanceMatrices() {
		return showDistanceMatrices;
	}

	/** The columns of the nearest neighbor distances (see measureDistances). */
	public static final String[] DISTANCE_COLUMNS = { "Nearest (Centroid)", "Centroid Distance", "Nearest (Surface)",
			"Surface Distance", "Mean Centroid Distance" };

	/** The matrices are displayed for up to this number of objects (see measureDistances). */
	public static final int MAX_CENTROID_MATRIX = 500;
	public static final int MAX_SURFACE_MATRIX = 150;

	/**
	 * Measures the distances between the objects of the iso surface (the objects
	 * are measured again, see measureIsoSurface): for every object the nearest
	 * neighbor of the centroids and of the surfaces (edge to edge: the shortest
	 * distance between the triangles), the matrices of all centroid and surface
	 * distances and the Clark-Evans index R of the centroids (3D, R < 1 clustered,
	 * R = 1 random, R > 1 regular, without an edge correction). The nearest
	 * surface points are connected with lines in the 3D view.
	 * 
	 * @param showTable true displays the results in new sheets of the Bio7 table
	 * @return {nearest[n][DISTANCE_COLUMNS], centroid matrix[n][n] (null for more
	 *         than 500 objects), surface matrix[n][n] (null for more than 150
	 *         objects)} or null if no surface is available
	 */
	public double[][][] measureDistances(boolean showTable) {
		/* The cast selects the public method (null would select the private SubMonitor variant) */
		return measureDistances(showTable, (IProgressMonitor) null);
	}

	/**
	 * Measures the distances (see measureDistances(boolean)) with the progress of
	 * the steps (the objects, the centroid and the surface distances, the tables).
	 *
	 * @param monitor the progress or null
	 * @return the distances or null if no surface is available or the measurement
	 *         was canceled
	 */
	public double[][][] measureDistances(boolean showTable, IProgressMonitor monitor) {
		/* The files of the matrices: the same time as the measurement and the tables */
		SubMonitor progress = SubMonitor.convert(monitor, "Measuring the distances", matrixFolder != null ? 200 : 100);
		try {
			return measureDistances(showTable, progress);
		} catch (OperationCanceledException e) {
			return null;
		} finally {
			if (monitor != null) {
				monitor.done();
			}
		}
	}

	private double[][][] measureDistances(boolean showTable, SubMonitor progress) {
		progress.subTask("Measuring the objects");
		double[][] objects = measureIsoSurface(false, true, progress.split(10));
		checkCanceled(progress);
		IsoSurface.MeasureData m;
		int[] objectOfVertex;
		int[] displayMesh;
		synchronized (this) {
			m = measuredData;
			objectOfVertex = measuredObject;
			displayMesh = objectMesh;
		}
		if (objects == null || m == null || objectOfVertex == null) {
			return null;
		}
		/* Table only (pyramid): the objects are meshed again for the surface distances */
		PyramidResult tableOnlyResult;
		synchronized (this) {
			tableOnlyResult = pyramidResult != null && pyramidResult.data == m && pyramidResult.tableOnly ? pyramidResult : null;
		}
		int n = objects.length;
		float[] v = tableOnlyResult != null ? new float[0] : m.vertices;
		int[] t = tableOnlyResult != null ? new int[0] : m.triangles;
		int nv = v.length / 3;
		double sx = m.stepX * m.pixelSize, sy = m.stepY * m.pixelSize, sz = m.stepZ * m.pixelSize;
		double[] p = new double[nv * 3];
		for (int i = 0; i < nv; i++) {
			p[i * 3] = (v[i * 3] + 0.5) * sx;
			p[i * 3 + 1] = (v[i * 3 + 1] + 0.5) * sy;
			p[i * 3 + 2] = (v[i * 3 + 2] + 0.5) * sz;
		}
		/* The vertices, bounding boxes and k-d trees of the objects */
		int[][] members = new int[n][];
		int[] counts = new int[n];
		for (int i = 0; i < nv; i++) {
			if (objectOfVertex[i] > 0) {
				counts[objectOfVertex[i] - 1]++;
			}
		}
		for (int o = 0; o < n; o++) {
			members[o] = new int[counts[o]];
			counts[o] = 0;
		}
		for (int i = 0; i < nv; i++) {
			int o = objectOfVertex[i] - 1;
			if (o >= 0) {
				members[o][counts[o]++] = i;
			}
		}
		double[][] box = new double[n][];
		KdTree[] trees = new KdTree[n];
		for (int o = 0; o < n; o++) {
			box[o] = bounds(p, members[o]);
			trees[o] = new KdTree(p, members[o]);
		}
		/* The triangles of the vertices (for the edge to edge distance) */
		int[] start = new int[nv + 1];
		for (int k : t) {
			start[k + 1]++;
		}
		for (int i = 0; i < nv; i++) {
			start[i + 1] += start[i];
		}
		int[] fill = start.clone();
		int[] incident = new int[t.length];
		for (int i = 0; i < t.length; i++) {
			incident[fill[t[i]]++] = i / 3;
		}
		progress.worked(5);
		/* The centroid distances: the nearest neighbor and the mean (the matrix for up to 500 objects) */
		progress.subTask("Centroid distances of " + n + " objects");
		SubMonitor centroidProgress = progress.split(10).setWorkRemaining(n);
		double[][] centroid = n <= MAX_CENTROID_MATRIX ? new double[n][n] : null;
		int[] nearestCentroid = new int[n];
		double[] nearestCentroidDistance = new double[n];
		double[] meanCentroidDistance = new double[n];
		java.util.Arrays.fill(nearestCentroid, -1);
		java.util.Arrays.fill(nearestCentroidDistance, Double.MAX_VALUE);
		/*
		 * In parallel: each object with all others in the order of the objects (the
		 * same sums and the first of equal distances as one loop over the pairs)
		 */
		java.util.stream.IntStream.range(0, n).parallel().forEach(a -> {
			step(centroidProgress);
			double[] oa = objects[a];
			double best = Double.MAX_VALUE, sum = 0;
			int nearestB = -1;
			for (int b = 0; b < n; b++) {
				if (b == a) {
					continue;
				}
				double dx = oa[3] - objects[b][3], dy = oa[4] - objects[b][4], dz = oa[5] - objects[b][5];
				double d = Math.sqrt(dx * dx + dy * dy + dz * dz);
				if (centroid != null) {
					centroid[a][b] = d;
				}
				sum += d;
				if (d < best) {
					best = d;
					nearestB = b;
				}
			}
			meanCentroidDistance[a] = sum;
			nearestCentroidDistance[a] = best;
			nearestCentroid[a] = nearestB;
		});
		/* The surface distances: all pairs for the matrix, else only the nearest neighbors */
		boolean allPairs = n <= MAX_SURFACE_MATRIX;
		progress.subTask("Surface distances of " + n + " objects (edge to edge)");
		SubMonitor surfaceProgress = progress.split(65).setWorkRemaining(n);
		double[][] surface = allPairs ? new double[n][n] : null;
		double[][][] closest = new double[n][][];
		/* The nearest points of the pairs (all pairs) */
		double[][][][] pairPoints = allPairs ? new double[n][n][][] : null;
		int[] nearestSurface = new int[n];
		double[] nearestSurfaceDistance = new double[n];
		java.util.Arrays.fill(nearestSurfaceDistance, Double.MAX_VALUE);
		java.util.Arrays.fill(nearestSurface, -1);
		if (tableOnlyResult != null) {
			if (allPairs) {
				for (double[] row : surface) {
					java.util.Arrays.fill(row, Double.NaN);
				}
			}
			tableOnlySurfaces(tableOnlyResult, n, nearestCentroid, allPairs, surface, pairPoints, nearestSurface, nearestSurfaceDistance,
					closest, surfaceProgress);
		} else if (allPairs) {
			for (double[] row : surface) {
				java.util.Arrays.fill(row, Double.NaN);
			}
			/* In parallel: each pair once (its cells of the matrix) */
			java.util.stream.IntStream.range(0, n).parallel().forEach(a -> {
				step(surfaceProgress);
				surface[a][a] = 0;
				for (int b = a + 1; b < n; b++) {
					double[][] points = new double[2][];
					double d = surfaceDistance(p, t, start, incident, trees[a], trees[b], box[b], Double.MAX_VALUE,
							points);
					if (Double.isNaN(d)) {
						continue;
					}
					surface[a][b] = surface[b][a] = d;
					pairPoints[a][b] = points;
					pairPoints[b][a] = new double[][] { points[1], points[0] };
				}
			});
			for (int a = 0; a < n; a++) {
				for (int b = 0; b < n; b++) {
					if (b != a && !Double.isNaN(surface[a][b]) && surface[a][b] < nearestSurfaceDistance[a]) {
						nearestSurfaceDistance[a] = surface[a][b];
						nearestSurface[a] = b;
						closest[a] = pairPoints[a][b];
					}
				}
			}
		} else {
			/*
			 * Many objects: the distance to the nearest centroid neighbor as the start,
			 * then only the objects with a nearer bounding box
			 */
			/* In parallel: each object (its own values) */
			java.util.stream.IntStream.range(0, n).parallel().forEach(a -> {
				step(surfaceProgress);
				int seed = nearestCentroid[a];
				if (seed < 0) {
					return;
				}
				double[][] points = new double[2][];
				double d = surfaceDistance(p, t, start, incident, trees[a], trees[seed], box[seed],
						Double.MAX_VALUE, points);
				if (!Double.isNaN(d)) {
					nearestSurfaceDistance[a] = d;
					nearestSurface[a] = seed;
					closest[a] = points;
				}
				for (int b = 0; b < n; b++) {
					if (b == a || b == seed || boxDistance(box[a], box[b]) >= nearestSurfaceDistance[a]) {
						continue;
					}
					points = new double[2][];
					d = surfaceDistance(p, t, start, incident, trees[a], trees[b], box[b], nearestSurfaceDistance[a],
							points);
					if (!Double.isNaN(d) && d < nearestSurfaceDistance[a]) {
						nearestSurfaceDistance[a] = d;
						nearestSurface[a] = b;
						closest[a] = points;
					}
				}
			});
		}
		/* The nearest neighbors */
		double[][] nearest = new double[n][];
		double sumNearest = 0;
		for (int a = 0; a < n; a++) {
			if (nearestCentroid[a] >= 0) {
				sumNearest += nearestCentroidDistance[a];
			}
			nearest[a] = new double[] { nearestCentroid[a] + 1,
					nearestCentroid[a] >= 0 ? nearestCentroidDistance[a] : Double.NaN, nearestSurface[a] + 1,
					nearestSurface[a] >= 0 ? nearestSurfaceDistance[a] : Double.NaN,
					n > 1 ? meanCentroidDistance[a] / (n - 1) : Double.NaN };
		}
		/* The Clark-Evans index (3D Poisson: mean nearest distance 0.554 * density^(-1/3)) */
		double volumeOfData = m.nx * sx * m.ny * sy * m.nz * sz;
		double clarkEvans = n > 1 ? (sumNearest / n) / (0.55396 * Math.cbrt(volumeOfData / n)) : Double.NaN;
		/* The lines between the nearest surface points (relative positions) */
		double sizeX = m.nx * sx, sizeY = m.ny * sy, sizeZ = m.nz * sz;
		List<double[]> lines = new ArrayList<>();
		for (int a = 0; a < n; a++) {
			if (closest[a] != null && closest[a][0] != null && closest[a][1] != null) {
				double[] c0 = closest[a][0], c1 = closest[a][1];
				/* The last value: the object (its row; the line of the selected object is highlighted) */
				lines.add(new double[] { c0[0] / sizeX, c0[1] / sizeY, c0[2] / sizeZ, c1[0] / sizeX, c1[1] / sizeY,
						c1[2] / sizeZ, a + 1 });
			}
		}
		synchronized (this) {
			distanceLines = lines;
			distanceMesh = displayMesh;
		}
		List<java.io.File> files = new ArrayList<>();
		java.io.File folder = matrixFolder;
		if (folder != null) {
			String name = (m.image != null ? m.image.getTitle() : "Model").replaceAll("[\\\\/:*?\"<>|]", "_");
			try {
				files.add(writeCentroidMatrix(new java.io.File(folder, name + " Centroid Distances.csv"), objects,
						progress.split(5)));
				if (tableOnlyResult != null) {
					IJ.log("Table only: the matrix of the surface distances is not saved (it needs the meshes of all objects)");
				} else
				files.add(writeSurfaceMatrix(new java.io.File(folder, name + " Surface Distances.csv"), p, t, start,
						incident, members, trees, box, progress.split(95)));
			} catch (java.io.IOException e) {
				IJ.log("The distance matrices could not be saved: " + e.getMessage());
			} catch (OperationCanceledException e) {
				/* No incomplete files */
				new java.io.File(folder, name + " Centroid Distances.csv").delete();
				new java.io.File(folder, name + " Surface Distances.csv").delete();
				throw e;
			}
		}
		synchronized (this) {
			matrixFiles = files;
		}
		if (showTable) {
			checkCanceled(progress);
			progress.subTask("Displaying the tables");
			showDistanceTables(m, nearest, centroid, surface, clarkEvans);
		}
		progress.setWorkRemaining(0);
		return new double[][][] { nearest, centroid, surface };
	}

	/**
	 * Saves all centroid and surface distance matrices of the next measurements of
	 * the distances as CSV files in the folder (for any number of objects, the
	 * tables show the matrices for up to MAX_CENTROID_MATRIX and MAX_SURFACE_MATRIX
	 * objects).
	 *
	 * @param folder the folder or null for no files
	 */
	public void setMatrixFolder(java.io.File folder) {
		matrixFolder = folder;
	}

	/** The CSV files of the matrices of the last measurement of the distances (see setMatrixFolder). */
	public synchronized List<java.io.File> getMatrixFiles() {
		return new ArrayList<>(matrixFiles);
	}

	/* The centroid distances of all objects (row by row, not stored) */
	private static java.io.File writeCentroidMatrix(java.io.File file, double[][] objects, SubMonitor progress)
			throws java.io.IOException {
		int n = objects.length;
		progress.subTask("Saving the centroid distance matrix (" + n + " x " + n + ")");
		progress.setWorkRemaining(n);
		try (java.io.Writer out = new java.io.BufferedWriter(new java.io.FileWriter(file, java.nio.charset.StandardCharsets.UTF_8), 1 << 20)) {
			out.write(csvHeader(n));
			StringBuilder row = new StringBuilder();
			for (int a = 0; a < n; a++) {
				checkCanceled(progress);
				row.setLength(0);
				row.append(a + 1);
				for (int b = 0; b < n; b++) {
					double dx = objects[a][3] - objects[b][3], dy = objects[a][4] - objects[b][4], dz = objects[a][5] - objects[b][5];
					row.append(',');
					appendNumber(row, Math.sqrt(dx * dx + dy * dy + dz * dz));
				}
				row.append('\n');
				out.write(row.toString());
				progress.worked(1);
			}
		}
		return file;
	}

	/*
	 * The surface distances (edge to edge) of all objects: blocks of rows are
	 * computed in parallel and written in their order (the matrix is not stored).
	 */
	private static java.io.File writeSurfaceMatrix(java.io.File file, double[] p, int[] t, int[] start, int[] incident,
			int[][] members, KdTree[] trees, double[][] box, SubMonitor progress) throws java.io.IOException {
		int n = members.length;
		progress.subTask("Saving the surface distance matrix (" + n + " x " + n + ", edge to edge)");
		progress.setWorkRemaining(n);
		int block = Math.max(1, Runtime.getRuntime().availableProcessors() * 4);
		try (java.io.Writer out = new java.io.BufferedWriter(new java.io.FileWriter(file, java.nio.charset.StandardCharsets.UTF_8), 1 << 20)) {
			out.write(csvHeader(n));
			for (int a0 = 0; a0 < n; a0 += block) {
				checkCanceled(progress);
				int a1 = Math.min(n, a0 + block);
				String[] rows = java.util.stream.IntStream.range(a0, a1).parallel().mapToObj(a -> {
					StringBuilder row = new StringBuilder();
					row.append(a + 1);
					double[][] points = new double[2][];
					for (int b = 0; b < n; b++) {
						row.append(',');
						if (b == a) {
							row.append('0');
							continue;
						}
						appendNumber(row, surfaceDistance(p, t, start, incident, trees[a], trees[b], box[b], Double.MAX_VALUE, points));
					}
					return row.append('\n').toString();
				}).toArray(String[]::new);
				for (String row : rows) {
					out.write(row);
				}
				progress.worked(a1 - a0);
			}
		}
		return file;
	}

	private static String csvHeader(int n) {
		StringBuilder header = new StringBuilder("Object");
		for (int i = 1; i <= n; i++) {
			header.append(',').append(i);
		}
		return header.append('\n').toString();
	}

	/* A distance with 4 decimals (fast for many values, NaN if no distance; other decimals see setDecimals) */
	private static void appendNumber(StringBuilder sb, double v) {
		if (Double.isNaN(v) || Double.isInfinite(v)) {
			sb.append("NaN");
			return;
		}
		/* Other decimals than the default (see setDecimals): like the tables */
		if (decimals != 4) {
			sb.append(format(v));
			return;
		}
		long scaled = Math.round(v * 10000);
		if (scaled < 0) {
			sb.append('-');
			scaled = -scaled;
		}
		sb.append(scaled / 10000).append('.');
		long fraction = scaled % 10000;
		for (long d = 1000; d > 0; d /= 10) {
			sb.append((char) ('0' + (fraction / d) % 10));
		}
	}

	/*
	 * The surface distances of table only (pyramid): the objects are meshed again
	 * (see PyramidMeasure.remesh) in groups of neighbors (the same distances as
	 * with all meshes in the memory). Many objects: for each object the distance
	 * to its nearest centroid neighbor, then the objects with a nearer bounding
	 * box (the candidates: an upper limit from the kept vertices of the objects).
	 */
	private void tableOnlySurfaces(PyramidResult r, int n, int[] nearestCentroid, boolean allPairs, double[][] surface,
			double[][][][] pairPoints, int[] nearestSurface, double[] nearestSurfaceDistance, double[][][] closest,
			SubMonitor progress) {
		PyramidMeasure pm = r.measure;
		PyramidMeasure.ObjectResult[] obj = new PyramidMeasure.ObjectResult[n];
		double[][] box = new double[n][];
		for (int rank = 0; rank < n; rank++) {
			obj[rank] = r.objects.get((int) r.parts.rows.get(rank)[ISO_COLUMNS.length]);
			box[rank] = obj[rank].bounds != null ? obj[rank].bounds : pm.bounds(obj[rank].vertices);
		}
		IsoSurface.MeasureData m = r.data;
		double sx = m.stepX * m.pixelSize, sy = m.stepY * m.pixelSize, sz = m.stepZ * m.pixelSize;
		Runtime rt = Runtime.getRuntime();
		long budget = Math.max(64L << 20, (rt.maxMemory() - (rt.totalMemory() - rt.freeMemory())) / 3);
		/* The meshes measured again (the most recently used, within a third of the budget) */
		java.util.LinkedHashMap<Integer, PyramidMeasure.ObjectResult> cache = new java.util.LinkedHashMap<>(16, 0.75f, true);
		long[] cached = { 0 };
		/* The bytes of an object with the structures of the distances (per vertex: positions, trees; per triangle: hierarchy) */
		java.util.function.IntToLongFunction cost = rank -> (long) obj[rank].row[20] * 120 + (long) obj[rank].row[21] * 60;
		try {
			if (allPairs) {
				int[] all = java.util.stream.IntStream.range(0, n).toArray();
				Group g = group(all, obj, pm, cache, cached, budget / 3, sx, sy, sz);
				java.util.stream.IntStream.range(0, n).parallel().forEach(a -> {
					step(progress);
					surface[a][a] = 0;
					for (int b = a + 1; b < n; b++) {
						if (g.trees[a] == null || g.trees[b] == null) {
							continue;
						}
						double[][] points = new double[2][];
						double d = surfaceDistance(g.p, g.t, g.start, g.incident, g.trees[a], g.trees[b], box[b], Double.MAX_VALUE, points);
						if (Double.isNaN(d)) {
							continue;
						}
						surface[a][b] = surface[b][a] = d;
						pairPoints[a][b] = points;
						pairPoints[b][a] = new double[][] { points[1], points[0] };
					}
				});
				for (int a = 0; a < n; a++) {
					for (int b = 0; b < n; b++) {
						if (b != a && !Double.isNaN(surface[a][b]) && surface[a][b] < nearestSurfaceDistance[a]) {
							nearestSurfaceDistance[a] = surface[a][b];
							nearestSurface[a] = b;
							closest[a] = pairPoints[a][b];
						}
					}
				}
				return;
			}
			/* The upper limit of the distance to the nearest centroid neighbor: the nearest kept vertices (on the surfaces) */
			double[][] kept = new double[n][];
			for (int rank = 0; rank < n; rank++) {
				float[] v = obj[rank].vertices;
				kept[rank] = new double[v.length];
				for (int i = 0; i < v.length; i += 3) {
					kept[rank][i] = (v[i] + 0.5) * sx;
					kept[rank][i + 1] = (v[i + 1] + 0.5) * sy;
					kept[rank][i + 2] = (v[i + 2] + 0.5) * sz;
				}
			}
			/* A grid of the boxes (the candidates) and the order of the objects in cells of the grid (neighbors together) */
			double cell = 4 * PyramidMeasure.blockSize * Math.max(sx, Math.max(sy, sz));
			BoxGrid grid = new BoxGrid(box, cell);
			Integer[] order = new Integer[n];
			for (int i = 0; i < n; i++) {
				order[i] = i;
			}
			long[] key = new long[n];
			for (int i = 0; i < n; i++) {
				key[i] = grid.key((box[i][0] + box[i][3]) / 2, (box[i][1] + box[i][4]) / 2, (box[i][2] + box[i][5]) / 2);
			}
			java.util.Arrays.sort(order, (a, b) -> key[a] != key[b] ? Long.compare(key[a], key[b]) : Integer.compare(a, b));
			/* The candidates of each object (in parallel) */
			int[][] candidatesOf = new int[n][];
			java.util.stream.IntStream.range(0, n).parallel().forEach(a -> {
				int seed = nearestCentroid[a];
				if (seed < 0) {
					candidatesOf[a] = new int[0];
					return;
				}
				double upper = Math.sqrt(nearestKept(kept[a], kept[seed]));
				candidatesOf[a] = grid.near(box[a], upper, b -> b != a && b != seed && boxDistance(box[a], box[b]) < upper);
			});
			int next = 0;
			while (next < n) {
				/* A group of neighbors: the objects, their nearest centroid neighbors and their candidates within the budget */
				java.util.TreeSet<Integer> needed = new java.util.TreeSet<>();
				List<Integer> queries = new ArrayList<>();
				java.util.Map<Integer, int[]> candidates = new java.util.HashMap<>();
				long bytes = 0;
				while (next < n) {
					int a = order[next];
					int seed = nearestCentroid[a];
					int[] cand = candidatesOf[a];
					java.util.TreeSet<Integer> add = new java.util.TreeSet<>();
					add.add(a);
					if (seed >= 0) {
						add.add(seed);
					}
					for (int b : cand) {
						add.add(b);
					}
					long more = 0;
					for (int b : add) {
						if (!needed.contains(b)) {
							more += cost.applyAsLong(b);
						}
					}
					if (!queries.isEmpty() && bytes + more > budget) {
						break;
					}
					bytes += more;
					needed.addAll(add);
					queries.add(a);
					candidates.put(a, cand);
					next++;
				}
				int[] ranks = needed.stream().mapToInt(Integer::intValue).toArray();
				Group g = group(ranks, obj, pm, cache, cached, budget / 3, sx, sy, sz);
				/* As measureDistances with all meshes (in parallel: each object) */
				queries.parallelStream().forEach(a -> {
					step(progress);
					int seed = nearestCentroid[a];
					if (seed < 0 || g.trees[a] == null || g.trees[seed] == null) {
						return;
					}
					double[][] points = new double[2][];
					double d = surfaceDistance(g.p, g.t, g.start, g.incident, g.trees[a], g.trees[seed], box[seed], Double.MAX_VALUE, points);
					if (!Double.isNaN(d)) {
						nearestSurfaceDistance[a] = d;
						nearestSurface[a] = seed;
						closest[a] = points;
					}
					for (int b : candidates.get(a)) {
						if (boxDistance(box[a], box[b]) >= nearestSurfaceDistance[a] || g.trees[b] == null) {
							continue;
						}
						points = new double[2][];
						d = surfaceDistance(g.p, g.t, g.start, g.incident, g.trees[a], g.trees[b], box[b], nearestSurfaceDistance[a], points);
						if (!Double.isNaN(d) && d < nearestSurfaceDistance[a]) {
							nearestSurfaceDistance[a] = d;
							nearestSurface[a] = b;
							closest[a] = points;
						}
					}
				});
			}
		} catch (java.io.IOException e) {
			IJ.log("The full resolution of the pyramid could not be read: " + e.getMessage());
		}
	}

	/* The squared distance of the nearest points of two point sets (an upper limit of the surface distance) */
	private static double nearestKept(double[] a, double[] b) {
		double best = Double.MAX_VALUE;
		for (int i = 0; i < a.length; i += 3) {
			for (int j = 0; j < b.length; j += 3) {
				double dx = a[i] - b[j], dy = a[i + 1] - b[j + 1], dz = a[i + 2] - b[j + 2];
				best = Math.min(best, dx * dx + dy * dy + dz * dz);
			}
		}
		return best;
	}

	/* The meshes of a group of objects in one mesh (as measureDistances): positions, triangles, trees (index: rank) */
	private static final class Group {
		double[] p;
		int[] t, start, incident;
		KdTree[] trees;
	}

	private static Group group(int[] ranks, PyramidMeasure.ObjectResult[] obj, PyramidMeasure pm,
			java.util.LinkedHashMap<Integer, PyramidMeasure.ObjectResult> cache, long[] cached, long cacheBudget, double sx, double sy,
			double sz) throws java.io.IOException {
		/* The meshes again (in parallel; the cached ones first) */
		PyramidMeasure.ObjectResult[] mesh = new PyramidMeasure.ObjectResult[ranks.length];
		List<Integer> missing = new ArrayList<>();
		for (int i = 0; i < ranks.length; i++) {
			mesh[i] = cache.get(ranks[i]);
			if (mesh[i] == null) {
				missing.add(i);
			}
		}
		/* Read once for neighboring objects */
		PyramidMeasure.ObjectResult[] todo = new PyramidMeasure.ObjectResult[missing.size()];
		for (int k = 0; k < todo.length; k++) {
			todo[k] = obj[ranks[missing.get(k)]];
		}
		PyramidMeasure.ObjectResult[] done = pm.remeshAll(todo);
		for (int k = 0; k < todo.length; k++) {
			mesh[missing.get(k)] = done[k];
		}
		for (int i : missing) {
			if (mesh[i] != null) {
				cache.put(ranks[i], mesh[i]);
				cached[0] += PyramidMeasure.meshBytes(mesh[i]);
			}
		}
		/* The cache within its budget (the meshes of this group are referenced here) */
		java.util.Iterator<java.util.Map.Entry<Integer, PyramidMeasure.ObjectResult>> it = cache.entrySet().iterator();
		while (cached[0] > cacheBudget && it.hasNext()) {
			cached[0] -= PyramidMeasure.meshBytes(it.next().getValue());
			it.remove();
		}
		int nv = 0, nt = 0;
		for (PyramidMeasure.ObjectResult o : mesh) {
			if (o != null) {
				nv += o.vertices.length / 3;
				nt += o.triangles.length;
			}
		}
		Group g = new Group();
		g.p = new double[nv * 3];
		g.t = new int[nt];
		int maxRank = 0;
		for (int rank : ranks) {
			maxRank = Math.max(maxRank, rank);
		}
		g.trees = new KdTree[obj.length];
		int vi = 0, ti = 0;
		for (int i = 0; i < ranks.length; i++) {
			PyramidMeasure.ObjectResult o = mesh[i];
			if (o == null) {
				continue;
			}
			int count = o.vertices.length / 3;
			int[] members = new int[count];
			for (int k = 0; k < count; k++) {
				g.p[(vi + k) * 3] = (o.vertices[k * 3] + 0.5) * sx;
				g.p[(vi + k) * 3 + 1] = (o.vertices[k * 3 + 1] + 0.5) * sy;
				g.p[(vi + k) * 3 + 2] = (o.vertices[k * 3 + 2] + 0.5) * sz;
				members[k] = vi + k;
			}
			for (int k = 0; k < o.triangles.length; k++) {
				g.t[ti + k] = o.triangles[k] + vi;
			}
			g.trees[ranks[i]] = new KdTree(g.p, members);
			vi += count;
			ti += o.triangles.length;
		}
		g.start = new int[nv + 1];
		for (int k : g.t) {
			g.start[k + 1]++;
		}
		for (int i = 0; i < nv; i++) {
			g.start[i + 1] += g.start[i];
		}
		int[] fill = g.start.clone();
		g.incident = new int[g.t.length];
		for (int i = 0; i < g.t.length; i++) {
			g.incident[fill[g.t[i]]++] = i / 3;
		}
		return g;
	}

	/* A uniform grid of boxes (calibrated): the objects whose boxes are near a box */
	private static final class BoxGrid {
		final double cell;
		final double[] lo = { Double.MAX_VALUE, Double.MAX_VALUE, Double.MAX_VALUE };
		final int nx, ny, nz;
		final java.util.Map<Long, IsoSurface.IntList> cells = new java.util.HashMap<>();

		BoxGrid(double[][] boxes, double cell) {
			this.cell = cell;
			double[] hi = { -Double.MAX_VALUE, -Double.MAX_VALUE, -Double.MAX_VALUE };
			for (double[] b : boxes) {
				for (int k = 0; k < 3; k++) {
					lo[k] = Math.min(lo[k], b[k]);
					hi[k] = Math.max(hi[k], b[k + 3]);
				}
			}
			if (boxes.length == 0) {
				lo[0] = lo[1] = lo[2] = 0;
				hi[0] = hi[1] = hi[2] = 0;
			}
			nx = (int) ((hi[0] - lo[0]) / cell) + 1;
			ny = (int) ((hi[1] - lo[1]) / cell) + 1;
			nz = (int) ((hi[2] - lo[2]) / cell) + 1;
			for (int i = 0; i < boxes.length; i++) {
				double[] b = boxes[i];
				for (int z = c(b[2], 2); z <= c(b[5], 2); z++) {
					for (int y = c(b[1], 1); y <= c(b[4], 1); y++) {
						for (int x = c(b[0], 0); x <= c(b[3], 0); x++) {
							cells.computeIfAbsent(((long) z * ny + y) * nx + x, k -> new IsoSurface.IntList()).add(i);
						}
					}
				}
			}
		}

		private int c(double v, int axis) {
			int n = axis == 0 ? nx : axis == 1 ? ny : nz;
			return Math.max(0, Math.min(n - 1, (int) Math.floor((v - lo[axis]) / cell)));
		}

		long key(double x, double y, double z) {
			return ((long) c(z, 2) * ny + c(y, 1)) * nx + c(x, 0);
		}

		/* The objects (ascending) whose boxes are in the cells of the box enlarged by the distance and pass the test */
		int[] near(double[] b, double distance, java.util.function.IntPredicate test) {
			java.util.BitSet found = new java.util.BitSet();
			for (int z = c(b[2] - distance, 2); z <= c(b[5] + distance, 2); z++) {
				for (int y = c(b[1] - distance, 1); y <= c(b[4] + distance, 1); y++) {
					for (int x = c(b[0] - distance, 0); x <= c(b[3] + distance, 0); x++) {
						IsoSurface.IntList list = cells.get(((long) z * ny + y) * nx + x);
						if (list != null) {
							for (int k = 0; k < list.size(); k++) {
								found.set(list.get(k));
							}
						}
					}
				}
			}
			return found.stream().filter(test).toArray();
		}
	}

	/* One step of a parallel loop: the progress (synchronized) and the cancel button */
	private static void step(IProgressMonitor monitor) {
		synchronized (monitor) {
			checkCanceled(monitor);
			monitor.worked(1);
		}
	}

	private static void checkCanceled(IProgressMonitor monitor) {
		if (monitor.isCanceled()) {
			throw new OperationCanceledException();
		}
	}

	private void showDistanceTables(IsoSurface.MeasureData m, double[][] nearest, double[][] centroid,
			double[][] surface, double clarkEvans) {
		int n = nearest.length;
		String u = m.unit != null ? m.unit : "pixel";
		String title = m.image != null ? m.image.getTitle() : "Model";
		String[] header = new String[DISTANCE_COLUMNS.length + 1];
		header[0] = "Object";
		for (int k = 0; k < DISTANCE_COLUMNS.length; k++) {
			header[k + 1] = DISTANCE_COLUMNS[k] + (k == 0 || k == 2 ? "" : " [" + u + "]");
		}
		List<String[]> table = new ArrayList<>();
		int[] colors = new int[n + 4];
		double[] sum = new double[DISTANCE_COLUMNS.length], sum2 = new double[DISTANCE_COLUMNS.length];
		for (int a = 0; a < n; a++) {
			String[] row = new String[header.length];
			row[0] = String.valueOf(a + 1);
			for (int k = 0; k < DISTANCE_COLUMNS.length; k++) {
				double value = nearest[a][k];
				row[k + 1] = k == 0 || k == 2 ? (value > 0 ? String.valueOf((int) value) : "") : format(value);
				if (!Double.isNaN(value)) {
					sum[k] += value;
					sum2[k] += value * value;
				}
			}
			colors[a] = objectColor(a + 1);
			table.add(row);
		}
		String[] mean = new String[header.length], sd = new String[header.length], ce = new String[header.length];
		java.util.Arrays.fill(mean, "");
		java.util.Arrays.fill(sd, "");
		java.util.Arrays.fill(ce, "");
		mean[0] = "Mean";
		sd[0] = "SD";
		for (int k : new int[] { 1, 3, 4 }) {
			mean[k + 1] = n > 0 ? format(sum[k] / n) : "";
			sd[k + 1] = n > 1 ? format(Math.sqrt(Math.max(0, (sum2[k] - sum[k] * sum[k] / n) / (n - 1)))) : "";
		}
		ce[0] = "Clark-Evans R";
		ce[2] = format(clarkEvans);
		table.add(mean);
		table.add(sd);
		table.add(ce);
		/* The matrices are not created for many objects (the size of the table) */
		List<String> notes = new ArrayList<>();
		boolean matrices = showDistanceMatrices;
		if (!matrices) {
			/* Without the sheets of the matrices (see setShowDistanceMatrices) */
		} else if (centroid == null) {
			notes.add("Centroid distance matrix: only for up to " + MAX_CENTROID_MATRIX + " objects (" + n + " objects)");
		}
		if (matrices && surface == null) {
			notes.add("Surface distance matrix: only for up to " + MAX_SURFACE_MATRIX + " objects (" + n + " objects)");
		}
		for (String note : notes) {
			String[] row = new String[header.length];
			java.util.Arrays.fill(row, "");
			row[0] = "Note";
			row[1] = note;
			table.add(row);
		}
		colors = java.util.Arrays.copyOf(colors, table.size());
		for (int i = n; i < colors.length; i++) {
			colors[i] = -1;
		}
		Grid grid = showSheet("Distances " + title, header, table, colors);
		if (grid != null) {
			synchronized (this) {
				distanceGrid = grid;
			}
			addObjectSelection(grid);
			/*
			 * The sheet closed: the distance lines are removed, also the numbers and the
			 * colors of the objects if no sheet of the objects shows them (Measure
			 * Distances measures the objects again without a sheet of the objects)
			 */
			Runnable closed = () -> {
				boolean objects = false;
				synchronized (this) {
					if (distanceGrid == grid) {
						distanceGrid = null;
						distanceLines = null;
						objects = objectGrid == null || objectGrid.isDisposed();
					}
				}
				if (objects) {
					clearObjects();
				}
			};
			Display.getDefault().syncExec(() -> {
				if (!grid.isDisposed()) {
					grid.setData(RTable.SHEET_CLOSED, closed);
				}
			});
		}
		if (matrices && centroid != null) {
			Grid g = showSheet("Centroid Distances " + title, matrixHeader(n), matrixRows(centroid), objectColors(n));
			if (g != null) {
				addObjectSelection(g);
			}
		}
		if (matrices && surface != null) {
			Grid g = showSheet("Surface Distances " + title, matrixHeader(n), matrixRows(surface), objectColors(n));
			if (g != null) {
				addObjectSelection(g);
			}
		}
		/* The nearest neighbor sheet in front */
		if (grid != null) {
			Display.getDefault().asyncExec(() -> {
				CTabFolder folder = RTable.getTabFolder();
				if (folder != null && !folder.isDisposed() && !grid.isDisposed()) {
					for (org.eclipse.swt.custom.CTabItem item : folder.getItems()) {
						if (item.getControl() == grid.getParent()) {
							folder.setSelection(item);
							RTable.setGrid(grid);
						}
					}
				}
			});
		}
	}

	private static String[] matrixHeader(int n) {
		String[] header = new String[n + 1];
		header[0] = "Object";
		for (int i = 0; i < n; i++) {
			header[i + 1] = String.valueOf(i + 1);
		}
		return header;
	}

	private static List<String[]> matrixRows(double[][] matrix) {
		List<String[]> rows = new ArrayList<>();
		for (int a = 0; a < matrix.length; a++) {
			String[] row = new String[matrix.length + 1];
			row[0] = String.valueOf(a + 1);
			for (int b = 0; b < matrix.length; b++) {
				row[b + 1] = format(matrix[a][b]);
			}
			rows.add(row);
		}
		return rows;
	}

	private static int[] objectColors(int n) {
		int[] colors = new int[n];
		for (int i = 0; i < n; i++) {
			colors[i] = objectColor(i + 1);
		}
		return colors;
	}

	/*
	 * The shortest distance between the surfaces (the triangles) of object a and
	 * object b (the k-d trees of their vertices). The nearest vertices give an
	 * upper bound. The closest points of two triangles are not always vertices
	 * (edge to edge, inside of a triangle), so the triangles are compared exactly
	 * with bounding volume hierarchies of the triangles (only the boxes nearer than
	 * the current distance). NaN if not closer than the limit!
	 */
	private static double surfaceDistance(double[] p, int[] t, int[] start, int[] incident, KdTree treeA,
			KdTree treeB, double[] boxB, double limit, double[][] points) {
		int[] verticesA = treeA.index;
		double[] best = { limit == Double.MAX_VALUE ? Double.MAX_VALUE : limit * limit, -1 };
		int bestA = -1;
		for (int i : verticesA) {
			double x = p[i * 3], y = p[i * 3 + 1], z = p[i * 3 + 2];
			double dx = Math.max(0, Math.max(boxB[0] - x, x - boxB[3]));
			double dy = Math.max(0, Math.max(boxB[1] - y, y - boxB[4]));
			double dz = Math.max(0, Math.max(boxB[2] - z, z - boxB[5]));
			if (dx * dx + dy * dy + dz * dz >= best[0]) {
				continue;
			}
			int before = (int) best[1];
			treeB.nearest(x, y, z, best);
			if ((int) best[1] != before) {
				bestA = i;
			}
		}
		if (bestA < 0 || best[1] < 0) {
			return Double.NaN;
		}
		int bestB = (int) best[1];
		double distance = Math.sqrt(best[0]);
		points[0] = new double[] { p[bestA * 3], p[bestA * 3 + 1], p[bestA * 3 + 2] };
		points[1] = new double[] { p[bestB * 3], p[bestB * 3 + 1], p[bestB * 3 + 2] };
		/* Exact: the triangles of a and b (bounding volume hierarchies, branch and bound with the distance) */
		double[] state = { distance };
		treeA.triangles(p, t, start, incident).distance(0, treeB.triangles(p, t, start, incident), 0, p, t, state, points);
		return state[0];
	}

	private static double[] triangleBox(double[] p, int[] t, int tri) {
		double[] b = { Double.MAX_VALUE, Double.MAX_VALUE, Double.MAX_VALUE, -Double.MAX_VALUE, -Double.MAX_VALUE,
				-Double.MAX_VALUE };
		for (int k = 0; k < 3; k++) {
			int v = t[tri * 3 + k] * 3;
			for (int a = 0; a < 3; a++) {
				b[a] = Math.min(b[a], p[v + a]);
				b[a + 3] = Math.max(b[a + 3], p[v + a]);
			}
		}
		return b;
	}

	/*
	 * The shortest distance between two triangles if it is below the limit (0 if
	 * they intersect, else the limit): the vertices to the other triangle and the
	 * edges to the edges (pair: the closest points, set only for a smaller
	 * distance; scratch: 12 values).
	 */
	private static double triangleDistance(double[] p, int[] t, int ta, int tb, double limit, boolean overlap,
			double[][] pair, double[] scratch) {
		int[] a = { t[ta * 3], t[ta * 3 + 1], t[ta * 3 + 2] };
		int[] b = { t[tb * 3], t[tb * 3 + 1], t[tb * 3 + 2] };
		/* Intersection (only possible if the boxes overlap): an edge of one triangle through the other */
		if (overlap) {
			for (int side = 0; side < 2; side++) {
				int[] e = side == 0 ? a : b, f = side == 0 ? b : a;
				for (int k = 0; k < 3; k++) {
					double[] hit = segmentTriangle(p, e[k], e[(k + 1) % 3], f[0], f[1], f[2]);
					if (hit != null) {
						pair[0] = hit;
						pair[1] = hit.clone();
						return 0;
					}
				}
			}
		}
		double best = limit * limit;
		double[] c = scratch;
		for (int side = 0; side < 2; side++) {
			int[] e = side == 0 ? a : b, f = side == 0 ? b : a;
			for (int k = 0; k < 3; k++) {
				int v = e[k] * 3;
				closestPointOnTriangle(p[v], p[v + 1], p[v + 2], p, f[0], f[1], f[2], c);
				double dx = p[v] - c[0], dy = p[v + 1] - c[1], dz = p[v + 2] - c[2];
				double d2 = dx * dx + dy * dy + dz * dz;
				if (d2 < best) {
					best = d2;
					double[] q = { p[v], p[v + 1], p[v + 2] }, r = { c[0], c[1], c[2] };
					pair[0] = side == 0 ? q : r;
					pair[1] = side == 0 ? r : q;
				}
			}
		}
		for (int i = 0; i < 3; i++) {
			for (int j = 0; j < 3; j++) {
				closestSegmentSegment(p, a[i], a[(i + 1) % 3], b[j], b[(j + 1) % 3], c);
				double dx = c[0] - c[3], dy = c[1] - c[4], dz = c[2] - c[5];
				double d2 = dx * dx + dy * dy + dz * dz;
				if (d2 < best) {
					best = d2;
					pair[0] = new double[] { c[0], c[1], c[2] };
					pair[1] = new double[] { c[3], c[4], c[5] };
				}
			}
		}
		return Math.sqrt(best);
	}

	/*
	 * The closest points of the segments p1 q1 and p2 q2 (Ericson, Real-Time
	 * Collision Detection 5.1.9): out[0 - 2] on the first, out[3 - 5] on the second
	 */
	private static void closestSegmentSegment(double[] p, int i1, int j1, int i2, int j2, double[] out) {
		double p1x = p[i1 * 3], p1y = p[i1 * 3 + 1], p1z = p[i1 * 3 + 2];
		double p2x = p[i2 * 3], p2y = p[i2 * 3 + 1], p2z = p[i2 * 3 + 2];
		double d1x = p[j1 * 3] - p1x, d1y = p[j1 * 3 + 1] - p1y, d1z = p[j1 * 3 + 2] - p1z;
		double d2x = p[j2 * 3] - p2x, d2y = p[j2 * 3 + 1] - p2y, d2z = p[j2 * 3 + 2] - p2z;
		double rx = p1x - p2x, ry = p1y - p2y, rz = p1z - p2z;
		double a = d1x * d1x + d1y * d1y + d1z * d1z, e = d2x * d2x + d2y * d2y + d2z * d2z;
		double f = d2x * rx + d2y * ry + d2z * rz;
		double s, u;
		double eps = 1e-30;
		if (a <= eps && e <= eps) {
			s = u = 0;
		} else if (a <= eps) {
			s = 0;
			u = clamp01(f / e);
		} else {
			double c = d1x * rx + d1y * ry + d1z * rz;
			if (e <= eps) {
				u = 0;
				s = clamp01(-c / a);
			} else {
				double b = d1x * d2x + d1y * d2y + d1z * d2z, denom = a * e - b * b;
				s = denom != 0 ? clamp01((b * f - c * e) / denom) : 0;
				u = (b * s + f) / e;
				if (u < 0) {
					u = 0;
					s = clamp01(-c / a);
				} else if (u > 1) {
					u = 1;
					s = clamp01((b - c) / a);
				}
			}
		}
		out[0] = p1x + d1x * s;
		out[1] = p1y + d1y * s;
		out[2] = p1z + d1z * s;
		out[3] = p2x + d2x * u;
		out[4] = p2y + d2y * u;
		out[5] = p2z + d2z * u;
	}

	private static double clamp01(double v) {
		return v < 0 ? 0 : v > 1 ? 1 : v;
	}

	/* The intersection of the segment (i, j) with the triangle (a, b, c) or null (Moeller-Trumbore) */
	private static double[] segmentTriangle(double[] p, int i, int j, int a, int b, int c) {
		double ox = p[i * 3], oy = p[i * 3 + 1], oz = p[i * 3 + 2];
		double dx = p[j * 3] - ox, dy = p[j * 3 + 1] - oy, dz = p[j * 3 + 2] - oz;
		double e1x = p[b * 3] - p[a * 3], e1y = p[b * 3 + 1] - p[a * 3 + 1], e1z = p[b * 3 + 2] - p[a * 3 + 2];
		double e2x = p[c * 3] - p[a * 3], e2y = p[c * 3 + 1] - p[a * 3 + 1], e2z = p[c * 3 + 2] - p[a * 3 + 2];
		double hx = dy * e2z - dz * e2y, hy = dz * e2x - dx * e2z, hz = dx * e2y - dy * e2x;
		double det = e1x * hx + e1y * hy + e1z * hz;
		if (Math.abs(det) < 1e-30) {
			return null;
		}
		double inv = 1 / det;
		double sx = ox - p[a * 3], sy = oy - p[a * 3 + 1], sz = oz - p[a * 3 + 2];
		double u = (sx * hx + sy * hy + sz * hz) * inv;
		if (u < 0 || u > 1) {
			return null;
		}
		double qx = sy * e1z - sz * e1y, qy = sz * e1x - sx * e1z, qz = sx * e1y - sy * e1x;
		double v = (dx * qx + dy * qy + dz * qz) * inv;
		if (v < 0 || u + v > 1) {
			return null;
		}
		double s = (e2x * qx + e2y * qy + e2z * qz) * inv;
		if (s < 0 || s > 1) {
			return null;
		}
		return new double[] { ox + dx * s, oy + dy * s, oz + dz * s };
	}

	/* The closest point on the triangle (a, b, c) to q (Ericson, Real-Time Collision Detection) */
	private static double[] closestPointOnTriangle(double[] q, double[] p, int ia, int ib, int ic) {
		double[] out = new double[3];
		closestPointOnTriangle(q[0], q[1], q[2], p, ia, ib, ic, out);
		return out;
	}

	/* The closest point (out) on the triangle (a, b, c) to q (Ericson, Real-Time Collision Detection) */
	private static void closestPointOnTriangle(double qx, double qy, double qz, double[] p, int ia, int ib, int ic, double[] out) {
		double ax = p[ia * 3], ay = p[ia * 3 + 1], az = p[ia * 3 + 2];
		double abx = p[ib * 3] - ax, aby = p[ib * 3 + 1] - ay, abz = p[ib * 3 + 2] - az;
		double acx = p[ic * 3] - ax, acy = p[ic * 3 + 1] - ay, acz = p[ic * 3 + 2] - az;
		double apx = qx - ax, apy = qy - ay, apz = qz - az;
		double d1 = abx * apx + aby * apy + abz * apz, d2 = acx * apx + acy * apy + acz * apz;
		if (d1 <= 0 && d2 <= 0) {
			set(out, ax, ay, az);
			return;
		}
		double bpx = qx - p[ib * 3], bpy = qy - p[ib * 3 + 1], bpz = qz - p[ib * 3 + 2];
		double d3 = abx * bpx + aby * bpy + abz * bpz, d4 = acx * bpx + acy * bpy + acz * bpz;
		if (d3 >= 0 && d4 <= d3) {
			set(out, p[ib * 3], p[ib * 3 + 1], p[ib * 3 + 2]);
			return;
		}
		double vc = d1 * d4 - d3 * d2;
		if (vc <= 0 && d1 >= 0 && d3 <= 0) {
			double w = d1 / (d1 - d3);
			set(out, ax + w * abx, ay + w * aby, az + w * abz);
			return;
		}
		double cpx = qx - p[ic * 3], cpy = qy - p[ic * 3 + 1], cpz = qz - p[ic * 3 + 2];
		double d5 = abx * cpx + aby * cpy + abz * cpz, d6 = acx * cpx + acy * cpy + acz * cpz;
		if (d6 >= 0 && d5 <= d6) {
			set(out, p[ic * 3], p[ic * 3 + 1], p[ic * 3 + 2]);
			return;
		}
		double vb = d5 * d2 - d1 * d6;
		if (vb <= 0 && d2 >= 0 && d6 <= 0) {
			double w = d2 / (d2 - d6);
			set(out, ax + w * acx, ay + w * acy, az + w * acz);
			return;
		}
		double va = d3 * d6 - d5 * d4;
		if (va <= 0 && (d4 - d3) >= 0 && (d5 - d6) >= 0) {
			double w = (d4 - d3) / ((d4 - d3) + (d5 - d6));
			double bx = p[ib * 3], by = p[ib * 3 + 1], bz = p[ib * 3 + 2];
			set(out, bx + w * (p[ic * 3] - bx), by + w * (p[ic * 3 + 1] - by),
					bz + w * (p[ic * 3 + 2] - bz));
			return;
		}
		double denom = 1 / (va + vb + vc);
		double v = vb * denom, w = vc * denom;
		set(out, ax + abx * v + acx * w, ay + aby * v + acy * w, az + abz * v + acz * w);
			return;
	}

	private static void set(double[] out, double x, double y, double z) {
		out[0] = x;
		out[1] = y;
		out[2] = z;
	}

	/* The bounding box (min x, y, z, max x, y, z) of vertices */
	private static double[] bounds(double[] p, int[] vertices) {
		double[] b = { Double.MAX_VALUE, Double.MAX_VALUE, Double.MAX_VALUE, -Double.MAX_VALUE, -Double.MAX_VALUE,
				-Double.MAX_VALUE };
		for (int i : vertices) {
			for (int k = 0; k < 3; k++) {
				b[k] = Math.min(b[k], p[i * 3 + k]);
				b[k + 3] = Math.max(b[k + 3], p[i * 3 + k]);
			}
		}
		return b;
	}

	/* The distance between two bounding boxes (0 if they overlap) */
	private static double boxDistance(double[] a, double[] b) {
		double sum = 0;
		for (int k = 0; k < 3; k++) {
			double gap = Math.max(0, Math.max(a[k] - b[k + 3], b[k] - a[k + 3]));
			sum += gap * gap;
		}
		return Math.sqrt(sum);
	}

	/* A k-d tree of vertices (the nearest vertex of a point) */
	/* The triangles of the vertices of an object (indices of the triangles) */
	private static int[] objectTriangles(int[] vertices, int[] start, int[] incident) {
		java.util.BitSet set = new java.util.BitSet();
		for (int i : vertices) {
			for (int k = start[i]; k < start[i + 1]; k++) {
				set.set(incident[k]);
			}
		}
		return set.stream().toArray();
	}

	/* A bounding volume hierarchy (axis aligned boxes) of the triangles of an object */
	private static final class TriangleTree {
		private static final int LEAF = 4;
		private final int[] tri;
		private final double[] centers;
		/* The boxes of the triangles (in the order of tri) */
		private double[] triBox;
		private double[] box = new double[64 * 6];
		private int[] left = new int[64], right = new int[64], from = new int[64], to = new int[64];
		private int nodes;

		TriangleTree(double[] p, int[] t, int[] triangles) {
			tri = triangles.clone();
			centers = new double[tri.length * 3];
			for (int i = 0; i < tri.length; i++) {
				for (int k = 0; k < 3; k++) {
					int v = t[tri[i] * 3 + k] * 3;
					for (int a = 0; a < 3; a++) {
						centers[i * 3 + a] += p[v + a] / 3;
					}
				}
			}
			int[] order = new int[tri.length];
			for (int i = 0; i < order.length; i++) {
				order[i] = i;
			}
			build(p, t, order, 0, order.length);
			int[] sorted = new int[tri.length];
			for (int i = 0; i < order.length; i++) {
				sorted[i] = tri[order[i]];
			}
			System.arraycopy(sorted, 0, tri, 0, sorted.length);
			triBox = new double[tri.length * 6];
			for (int i = 0; i < tri.length; i++) {
				System.arraycopy(triangleBox(p, t, tri[i]), 0, triBox, i * 6, 6);
			}
		}

		private int build(double[] p, int[] t, int[] order, int lo, int hi) {
			int node = nodes++;
			if (node >= left.length) {
				int n = left.length * 2;
				box = java.util.Arrays.copyOf(box, n * 6);
				left = java.util.Arrays.copyOf(left, n);
				right = java.util.Arrays.copyOf(right, n);
				from = java.util.Arrays.copyOf(from, n);
				to = java.util.Arrays.copyOf(to, n);
			}
			double[] b = { Double.MAX_VALUE, Double.MAX_VALUE, Double.MAX_VALUE, -Double.MAX_VALUE, -Double.MAX_VALUE,
					-Double.MAX_VALUE };
			for (int i = lo; i < hi; i++) {
				int tr = tri[order[i]];
				for (int k = 0; k < 3; k++) {
					int v = t[tr * 3 + k] * 3;
					for (int a = 0; a < 3; a++) {
						b[a] = Math.min(b[a], p[v + a]);
						b[a + 3] = Math.max(b[a + 3], p[v + a]);
					}
				}
			}
			System.arraycopy(b, 0, box, node * 6, 6);
			from[node] = lo;
			to[node] = hi;
			left[node] = right[node] = -1;
			if (hi - lo > LEAF) {
				/* The split at the median of the centers along the longest axis */
				int axis = 0;
				for (int a = 1; a < 3; a++) {
					if (b[a + 3] - b[a] > b[axis + 3] - b[axis]) {
						axis = a;
					}
				}
				final int ax = axis;
				Integer[] part = new Integer[hi - lo];
				for (int i = lo; i < hi; i++) {
					part[i - lo] = order[i];
				}
				java.util.Arrays.sort(part, (o1, o2) -> Double.compare(centers[o1 * 3 + ax], centers[o2 * 3 + ax]));
				for (int i = lo; i < hi; i++) {
					order[i] = part[i - lo];
				}
				int mid = (lo + hi) >>> 1;
				int l = build(p, t, order, lo, mid);
				int r = build(p, t, order, mid, hi);
				left[node] = l;
				right[node] = r;
			}
			return node;
		}

		private double boxDistance2(int a, TriangleTree other, int b) {
			double d = 0;
			for (int k = 0; k < 3; k++) {
				double g = Math.max(0, Math.max(other.box[b * 6 + k] - box[a * 6 + k + 3], box[a * 6 + k] - other.box[b * 6 + k + 3]));
				d += g * g;
			}
			return d;
		}

		private double size(int node) {
			double s = 0;
			for (int k = 0; k < 3; k++) {
				s = Math.max(s, box[node * 6 + k + 3] - box[node * 6 + k]);
			}
			return s;
		}

		/* The distance of the nodes (state[0]: the current distance, updated with the closest points) */
		void distance(int a, TriangleTree other, int b, double[] p, int[] t, double[] state, double[][] points) {
			if (boxDistance2(a, other, b) >= state[0] * state[0]) {
				return;
			}
			boolean leafA = left[a] < 0, leafB = other.left[b] < 0;
			if (leafA && leafB) {
				double[][] pair = new double[2][];
				double[] scratch = new double[12];
				for (int i = from[a]; i < to[a]; i++) {
					for (int j = other.from[b]; j < other.to[b]; j++) {
						double g = 0;
						for (int k = 0; k < 3; k++) {
							double gk = Math.max(0, Math.max(other.triBox[j * 6 + k] - triBox[i * 6 + k + 3],
									triBox[i * 6 + k] - other.triBox[j * 6 + k + 3]));
							g += gk * gk;
						}
						if (g >= state[0] * state[0]) {
							continue;
						}
						double d = triangleDistance(p, t, tri[i], other.tri[j], state[0], g == 0, pair, scratch);
						if (d < state[0]) {
							state[0] = d;
							points[0] = pair[0];
							points[1] = pair[1];
						}
					}
				}
				return;
			}
			/* Descend the larger node, the nearer child first */
			if (leafB || (!leafA && size(a) >= other.size(b))) {
				int c1 = left[a], c2 = right[a];
				if (boxDistance2(c2, other, b) < boxDistance2(c1, other, b)) {
					int tmp = c1;
					c1 = c2;
					c2 = tmp;
				}
				distance(c1, other, b, p, t, state, points);
				distance(c2, other, b, p, t, state, points);
			} else {
				int c1 = other.left[b], c2 = other.right[b];
				if (boxDistance2(a, other, c2) < boxDistance2(a, other, c1)) {
					int tmp = c1;
					c1 = c2;
					c2 = tmp;
				}
				distance(a, other, c1, p, t, state, points);
				distance(a, other, c2, p, t, state, points);
			}
		}
	}

	private static final class KdTree {
		private final double[] p;
		private final int[] index;
		/* The bounding volume hierarchy of the triangles of the object (see triangles) */
		private TriangleTree triangles;

		/* The hierarchy of the triangles of the object (built once, also for parallel threads) */
		synchronized TriangleTree triangles(double[] p, int[] t, int[] start, int[] incident) {
			if (triangles == null) {
				triangles = new TriangleTree(p, t, objectTriangles(index, start, incident));
			}
			return triangles;
		}

		KdTree(double[] p, int[] vertices) {
			this.p = p;
			this.index = vertices.clone();
			build(0, index.length, 0);
		}

		private void build(int lo, int hi, int depth) {
			if (hi - lo <= 1) {
				return;
			}
			int axis = depth % 3, mid = (lo + hi) >>> 1;
			select(lo, hi - 1, mid, axis);
			build(lo, mid, depth + 1);
			build(mid + 1, hi, depth + 1);
		}

		/* Quickselect: the element mid at its sorted position (by the axis) */
		private void select(int lo, int hi, int k, int axis) {
			while (hi > lo) {
				double pivot = p[index[(lo + hi) >>> 1] * 3 + axis];
				int i = lo, j = hi;
				while (i <= j) {
					while (p[index[i] * 3 + axis] < pivot) {
						i++;
					}
					while (p[index[j] * 3 + axis] > pivot) {
						j--;
					}
					if (i <= j) {
						int tmp = index[i];
						index[i] = index[j];
						index[j] = tmp;
						i++;
						j--;
					}
				}
				if (k <= j) {
					hi = j;
				} else if (k >= i) {
					lo = i;
				} else {
					return;
				}
			}
		}

		/* best = {squared distance, vertex}: updated if a nearer vertex is found */
		void nearest(double x, double y, double z, double[] best) {
			search(0, index.length, 0, x, y, z, best);
		}

		private void search(int lo, int hi, int depth, double x, double y, double z, double[] best) {
			if (lo >= hi) {
				return;
			}
			int mid = (lo + hi) >>> 1, vertex = index[mid];
			double dx = p[vertex * 3] - x, dy = p[vertex * 3 + 1] - y, dz = p[vertex * 3 + 2] - z;
			double d2 = dx * dx + dy * dy + dz * dz;
			if (d2 < best[0]) {
				best[0] = d2;
				best[1] = vertex;
			}
			int axis = depth % 3;
			double diff = (axis == 0 ? x : axis == 1 ? y : z) - p[vertex * 3 + axis];
			if (diff < 0) {
				search(lo, mid, depth + 1, x, y, z, best);
				if (diff * diff < best[0]) {
					search(mid + 1, hi, depth + 1, x, y, z, best);
				}
			} else {
				search(mid + 1, hi, depth + 1, x, y, z, best);
				if (diff * diff < best[0]) {
					search(lo, mid, depth + 1, x, y, z, best);
				}
			}
		}
	}

	/**
	 * Clears the measurements in the 3D view: the colors, numbers and selection of
	 * the objects and the picked points (the sheets of the table are kept).
	 */
	public void clear() {
		clearObjects();
		clearPoints();
	}

	/** Removes the highlight of the measured objects. */
	public void clearObjects() {
		synchronized (this) {
			objectMesh = null;
			vertexObject = null;
			measuredData = null;
			measuredObject = null;
			objectLabels = null;
			objectColors = null;
			objectsShown = false;
			selectedObject = 0;
			labelBounds.clear();
			distanceLines = null;
			distanceMesh = null;
		}
		iso.setObjectColors(null, null);
	}

	/*
	 * The largest distance between the vertices of a part (members from - to),
	 * exact: all pairs for up to 4000 vertices, else a lower bound from the extreme
	 * vertices of 512 directions and the farthest vertex of every vertex in a tree
	 * of boxes (only the boxes which can be farther than the current diameter).
	 */
	private static double feret(double[] p, int[] members, int from, int to) {
		int size = to - from;
		int[] candidates;
		if (size <= 4000) {
			candidates = java.util.Arrays.copyOfRange(members, from, to);
		} else {
			int directions = 512;
			java.util.BitSet extreme = new java.util.BitSet();
			double golden = Math.PI * (3 - Math.sqrt(5));
			for (int k = 0; k < directions; k++) {
				/* Fibonacci directions of a hemisphere (the minimum is the opposite direction) */
				double z = 1 - (k + 0.5) / directions;
				double r = Math.sqrt(1 - z * z);
				double dx = r * Math.cos(golden * k), dy = r * Math.sin(golden * k);
				double min = Double.MAX_VALUE, max = -Double.MAX_VALUE;
				int imin = members[from], imax = members[from];
				for (int i = from; i < to; i++) {
					int a = members[i];
					double s = p[a * 3] * dx + p[a * 3 + 1] * dy + p[a * 3 + 2] * z;
					if (s < min) {
						min = s;
						imin = a;
					}
					if (s > max) {
						max = s;
						imax = a;
					}
				}
				extreme.set(imin);
				extreme.set(imax);
			}
			candidates = extreme.stream().toArray();
		}
		double max = 0;
		int ia = candidates[0];
		for (int i = 0; i < candidates.length; i++) {
			int a = candidates[i] * 3;
			for (int j = i + 1; j < candidates.length; j++) {
				int b = candidates[j] * 3;
				double dx = p[a] - p[b], dy = p[a + 1] - p[b + 1], dz = p[a + 2] - p[b + 2];
				double d2 = dx * dx + dy * dy + dz * dz;
				if (d2 > max) {
					max = d2;
					ia = candidates[i];
				}
			}
		}
		if (size > 4000) {
			/* The farthest vertex of an end point (all vertices) until the distance doesn't increase */
			int a = ia;
			for (int iteration = 0; iteration < 8; iteration++) {
				double best = 0;
				int ib = a;
				for (int i = from; i < to; i++) {
					int b = members[i];
					double dx = p[a * 3] - p[b * 3], dy = p[a * 3 + 1] - p[b * 3 + 1], dz = p[a * 3 + 2] - p[b * 3 + 2];
					double d2 = dx * dx + dy * dy + dz * dz;
					if (d2 > best) {
						best = d2;
						ib = b;
					}
				}
				if (best <= max) {
					break;
				}
				max = best;
				a = ib;
			}
			/* Exact: the farthest vertex of every vertex (pruned with the current diameter) */
			FarTree tree = new FarTree(p, java.util.Arrays.copyOfRange(members, from, to));
			for (int i = from; i < to; i++) {
				int b = members[i] * 3;
				max = tree.farthest(p[b], p[b + 1], p[b + 2], max);
			}
		}
		return Math.sqrt(max);
	}

	/* A tree of boxes of vertices for the farthest vertex of a position (see feret) */
	private static final class FarTree {
		private static final int LEAF = 8;
		private final double[] p;
		private final int[] index;
		private double[] box = new double[64 * 6];
		private int[] left = new int[64], right = new int[64], from = new int[64], to = new int[64];
		private int nodes;

		FarTree(double[] p, int[] vertices) {
			this.p = p;
			this.index = vertices;
			build(0, vertices.length);
		}

		private int build(int lo, int hi) {
			int node = nodes++;
			if (node >= left.length) {
				int n = left.length * 2;
				box = java.util.Arrays.copyOf(box, n * 6);
				left = java.util.Arrays.copyOf(left, n);
				right = java.util.Arrays.copyOf(right, n);
				from = java.util.Arrays.copyOf(from, n);
				to = java.util.Arrays.copyOf(to, n);
			}
			double[] b = { Double.MAX_VALUE, Double.MAX_VALUE, Double.MAX_VALUE, -Double.MAX_VALUE, -Double.MAX_VALUE,
					-Double.MAX_VALUE };
			for (int i = lo; i < hi; i++) {
				int v = index[i] * 3;
				for (int k = 0; k < 3; k++) {
					b[k] = Math.min(b[k], p[v + k]);
					b[k + 3] = Math.max(b[k + 3], p[v + k]);
				}
			}
			System.arraycopy(b, 0, box, node * 6, 6);
			from[node] = lo;
			to[node] = hi;
			left[node] = right[node] = -1;
			if (hi - lo > LEAF) {
				int axis = 0;
				for (int k = 1; k < 3; k++) {
					if (b[k + 3] - b[k] > b[axis + 3] - b[axis]) {
						axis = k;
					}
				}
				int mid = (lo + hi) >>> 1;
				select(lo, hi - 1, mid, axis);
				int l = build(lo, mid);
				int r = build(mid, hi);
				left[node] = l;
				right[node] = r;
			}
			return node;
		}

		/* Quickselect: the element k at its sorted position (by the axis) */
		private void select(int lo, int hi, int k, int axis) {
			while (hi > lo) {
				double pivot = p[index[(lo + hi) >>> 1] * 3 + axis];
				int i = lo, j = hi;
				while (i <= j) {
					while (p[index[i] * 3 + axis] < pivot) {
						i++;
					}
					while (p[index[j] * 3 + axis] > pivot) {
						j--;
					}
					if (i <= j) {
						int tmp = index[i];
						index[i] = index[j];
						index[j] = tmp;
						i++;
						j--;
					}
				}
				if (k <= j) {
					hi = j;
				} else if (k >= i) {
					lo = i;
				} else {
					return;
				}
			}
		}

		/* The largest squared distance from the position to the box of the node */
		private double maxDistance2(int node, double x, double y, double z) {
			int o = node * 6;
			double dx = Math.max(Math.abs(x - box[o]), Math.abs(x - box[o + 3]));
			double dy = Math.max(Math.abs(y - box[o + 1]), Math.abs(y - box[o + 4]));
			double dz = Math.max(Math.abs(z - box[o + 2]), Math.abs(z - box[o + 5]));
			return dx * dx + dy * dy + dz * dz;
		}

		/* The squared distance of the farthest vertex if it is larger than best2, else best2 */
		double farthest(double x, double y, double z, double best2) {
			return search(0, x, y, z, best2);
		}

		private double search(int node, double x, double y, double z, double best2) {
			if (maxDistance2(node, x, y, z) <= best2) {
				return best2;
			}
			if (left[node] < 0) {
				for (int i = from[node]; i < to[node]; i++) {
					int v = index[i] * 3;
					double dx = p[v] - x, dy = p[v + 1] - y, dz = p[v + 2] - z;
					best2 = Math.max(best2, dx * dx + dy * dy + dz * dz);
				}
				return best2;
			}
			int a = left[node], b = right[node];
			if (maxDistance2(b, x, y, z) > maxDistance2(a, x, y, z)) {
				int tmp = a;
				a = b;
				b = tmp;
			}
			best2 = search(a, x, y, z, best2);
			return search(b, x, y, z, best2);
		}
	}

	/*
	 * Assigns the inner surfaces (a negative signed volume, e.g., the surface of a
	 * cavity) to the smallest part with a positive volume which encloses them (an
	 * odd number of crossings of a ray in the x direction). The parts are numbered
	 * again (the component of each vertex is changed) and surfaces contains the
	 * number of closed surfaces of each part. Returns the number of parts.
	 */
	private static int mergeCavities(double[] p, int[] t, int[] component, int count, int[] surfaces) {
		int nv = component.length;
		double[] signed = new double[count];
		double[][] lo = new double[count][3], hi = new double[count][3];
		int[] representative = new int[count];
		java.util.Arrays.fill(representative, -1);
		for (int c = 0; c < count; c++) {
			java.util.Arrays.fill(lo[c], Double.MAX_VALUE);
			java.util.Arrays.fill(hi[c], -Double.MAX_VALUE);
		}
		for (int i = 0; i < nv; i++) {
			int c = component[i];
			if (representative[c] < 0) {
				representative[c] = i;
			}
			for (int k = 0; k < 3; k++) {
				lo[c][k] = Math.min(lo[c][k], p[i * 3 + k]);
				hi[c][k] = Math.max(hi[c][k], p[i * 3 + k]);
			}
		}
		for (int i = 0; i < t.length; i += 3) {
			int a = t[i] * 3, b = t[i + 1] * 3, d = t[i + 2] * 3;
			signed[component[t[i]]] += (p[a] * (p[b + 1] * p[d + 2] - p[b + 2] * p[d + 1])
					- p[a + 1] * (p[b] * p[d + 2] - p[b + 2] * p[d]) + p[a + 2] * (p[b] * p[d + 1] - p[b + 1] * p[d])) / 6.0;
		}
		int[] owner = new int[count];
		for (int c = 0; c < count; c++) {
			owner[c] = c;
		}
		/* The cavities and their test points (a vertex, slightly moved to avoid hits of edges) */
		List<Integer> cavities = new ArrayList<>();
		for (int c = 0; c < count; c++) {
			if (signed[c] < 0 && representative[c] >= 0) {
				cavities.add(c);
			}
		}
		if (!cavities.isEmpty()) {
			int nc = cavities.size();
			double[][] q = new double[nc][];
			/* The cavities in the cells of a grid of the y-z plane (the rays in the x direction) */
			double minY = Double.MAX_VALUE, minZ = Double.MAX_VALUE;
			for (int i = 0; i < nv; i++) {
				minY = Math.min(minY, p[i * 3 + 1]);
				minZ = Math.min(minZ, p[i * 3 + 2]);
			}
			double size = 1e-9;
			for (int c = 0; c < count; c++) {
				size = Math.max(size, Math.max(hi[c][1] - lo[c][1], hi[c][2] - lo[c][2]));
			}
			double cell = Math.max(size / 256, 1e-9);
			java.util.Map<Long, List<Integer>> grid = new java.util.HashMap<>();
			for (int k = 0; k < nc; k++) {
				int r = representative[cavities.get(k)] * 3;
				double jitter = 1e-5 * cell;
				q[k] = new double[] { p[r], p[r + 1] + jitter * 0.7548776662, p[r + 2] + jitter * 0.5698402910 };
				long key = (long) Math.floor((q[k][1] - minY) / cell) * 1000003L + (long) Math.floor((q[k][2] - minZ) / cell);
				grid.computeIfAbsent(key, key_ -> new ArrayList<>()).add(k);
			}
			/* The crossings of the ray of each cavity with the triangles of the other parts */
			java.util.Map<Long, Integer> crossings = new java.util.HashMap<>();
			for (int i = 0; i < t.length; i += 3) {
				int part = component[t[i]];
				if (signed[part] <= 0) {
					continue;
				}
				int a = t[i] * 3, b = t[i + 1] * 3, d = t[i + 2] * 3;
				double y0 = Math.min(p[a + 1], Math.min(p[b + 1], p[d + 1])), y1 = Math.max(p[a + 1], Math.max(p[b + 1], p[d + 1]));
				double z0 = Math.min(p[a + 2], Math.min(p[b + 2], p[d + 2])), z1 = Math.max(p[a + 2], Math.max(p[b + 2], p[d + 2]));
				long gy0 = (long) Math.floor((y0 - minY) / cell), gy1 = (long) Math.floor((y1 - minY) / cell);
				long gz0 = (long) Math.floor((z0 - minZ) / cell), gz1 = (long) Math.floor((z1 - minZ) / cell);
				for (long gy = gy0; gy <= gy1; gy++) {
					for (long gz = gz0; gz <= gz1; gz++) {
						List<Integer> list = grid.get(gy * 1000003L + gz);
						if (list == null) {
							continue;
						}
						for (int k : list) {
							int c = cavities.get(k);
							if (signed[part] <= -signed[c] || q[k][0] > hi[part][0] || q[k][1] < y0 || q[k][1] > y1 || q[k][2] < z0
									|| q[k][2] > z1) {
								continue;
							}
							if (crossesX(q[k], p, a, b, d)) {
								crossings.merge((long) k * count + part, 1, Integer::sum);
							}
						}
					}
				}
			}
			/* The smallest enclosing part (an odd number of crossings) */
			for (int k = 0; k < nc; k++) {
				int c = cavities.get(k);
				int best = -1;
				for (int part = 0; part < count; part++) {
					Integer n = crossings.get((long) k * count + part);
					if (n != null && (n & 1) == 1 && (best < 0 || signed[part] < signed[best])) {
						best = part;
					}
				}
				if (best >= 0) {
					owner[c] = best;
				}
			}
		}
		/* The new numbers of the parts */
		int[] number = new int[count];
		java.util.Arrays.fill(number, -1);
		int parts = 0;
		for (int c = 0; c < count; c++) {
			if (owner[c] == c) {
				number[c] = parts++;
			}
		}
		java.util.Arrays.fill(surfaces, 0);
		for (int c = 0; c < count; c++) {
			surfaces[number[owner[c]]]++;
		}
		for (int i = 0; i < nv; i++) {
			component[i] = number[owner[component[i]]];
		}
		return parts;
	}

	/*
	 * True if the ray from q in the +x direction crosses the triangle a, b, d (the
	 * point in the triangle projected to the y-z plane and the crossing in front of
	 * q).
	 */
	private static boolean crossesX(double[] q, double[] p, int a, int b, int d) {
		double ay = p[a + 1] - q[1], az = p[a + 2] - q[2];
		double by = p[b + 1] - q[1], bz = p[b + 2] - q[2];
		double dy = p[d + 1] - q[1], dz = p[d + 2] - q[2];
		double w0 = by * dz - bz * dy, w1 = dy * az - dz * ay, w2 = ay * bz - az * by;
		boolean inside = (w0 >= 0 && w1 >= 0 && w2 >= 0) || (w0 <= 0 && w1 <= 0 && w2 <= 0);
		double sum = w0 + w1 + w2;
		if (!inside || sum == 0) {
			return false;
		}
		/* The x of the crossing (barycentric weights) */
		double x = (w0 * p[a] + w1 * p[b] + w2 * p[d]) / sum;
		return x > q[0];
	}

	/* The area weighted vertex normals (unit length, in double) of the mesh */
	static double[] vertexNormals(float[] pos, int[] idx) {
		double[] nor = new double[pos.length];
		for (int i = 0; i < idx.length; i += 3) {
			int a = idx[i] * 3, b = idx[i + 1] * 3, c = idx[i + 2] * 3;
			double ux = pos[b] - pos[a], uy = pos[b + 1] - pos[a + 1], uz = pos[b + 2] - pos[a + 2];
			double vx = pos[c] - pos[a], vy = pos[c + 1] - pos[a + 1], vz = pos[c + 2] - pos[a + 2];
			double nx = uy * vz - uz * vy, ny = uz * vx - ux * vz, nz = ux * vy - uy * vx;
			for (int k : new int[] { a, b, c }) {
				nor[k] += nx;
				nor[k + 1] += ny;
				nor[k + 2] += nz;
			}
		}
		for (int i = 0; i < nor.length; i += 3) {
			double l = Math.sqrt(nor[i] * nor[i] + nor[i + 1] * nor[i + 1] + nor[i + 2] * nor[i + 2]);
			if (l > 0) {
				nor[i] /= l;
				nor[i + 1] /= l;
				nor[i + 2] /= l;
			}
		}
		return nor;
	}

	/* The number of the unique edges of each part (also the edges of more than two triangles) */
	private static int[] countEdges(int[] t, int[] component, int nv, int count) {
		long[] keys = new long[t.length];
		for (int i = 0; i < t.length; i += 3) {
			for (int k = 0; k < 3; k++) {
				int a = t[i + k], b = t[i + (k + 1) % 3];
				keys[i + k] = (long) Math.min(a, b) * nv + Math.max(a, b);
			}
		}
		java.util.Arrays.sort(keys);
		int[] edges = new int[count];
		for (int i = 0; i < keys.length; i++) {
			if (i == 0 || keys[i] != keys[i - 1]) {
				edges[component[(int) (keys[i] / nv)]]++;
			}
		}
		return edges;
	}

	private static int find(int[] parent, int i) {
		while (parent[i] != i) {
			parent[i] = parent[parent[i]];
			i = parent[i];
		}
		return i;
	}

	private static void union(int[] parent, int a, int b) {
		int ra = find(parent, a), rb = find(parent, b);
		if (ra != rb) {
			parent[ra] = rb;
		}
	}

	/*
	 * The settings of a measured surface: the iso value, the Gaussian smoothing, the
	 * mesh smoothing, the resolution and the object sizes!
	 */
	private String[] settings(IsoSurface.MeasureData m) {
		if (m.origin != null) {
			return new String[] { "Model (imported mesh)", "Min. object size: " + getMinObjectSize() + " voxels" };
		}
		String surface = (m.selection != null && !m.selection.isAll() ? "Values: " + m.selection
				: "Iso value: " + format(m.isoValue))
				+ (iso.hasRemovedSurface() ? " (removed parts of the surface: only the display and the mouse tools, the objects are measured complete)" : "");
		String[] text = { surface, "Smoothing: " + format(iso.getSmoothing()) + " voxels",
				"Mesh smoothing: " + iso.getMeshSmoothing() + " iterations", "Resolution: " + m.resolution + "x",
				"Min. object size: " + getMinObjectSize() + " voxels",
				"Max. object size: " + (getMaxObjectSize() > 0 ? getMaxObjectSize() + " voxels" : "all") };
		if (m.pyramidNote != null) {
			/* Level 0 of a pyramid: instead of the resolution (the upsampling is not used) */
			text[3] = m.pyramidNote;
		}
		return text;
	}

	/**
	 * Returns the settings of the measured iso surface (the iso value, the
	 * smoothing, the mesh smoothing, the resolution and the object sizes), which
	 * are also shown in the last row of the table of the objects.
	 *
	 * @return the settings as text or null if no surface is available
	 */
	public String getSettings() {
		PyramidMeasure pyramid = pyramid();
		synchronized (this) {
			/* Level 0 of a pyramid: the settings of its last measurement (with the current settings) */
			if (pyramid != null && pyramidResult != null && pyramidResult.key.equals(pyramid.key)) {
				return String.join(", ", settings(pyramidResult.data));
			}
		}
		IsoSurface.MeasureData m = iso.getMeasurementData();
		return m == null ? null : String.join(", ", settings(m));
	}

	/**
	 * Picks the first visible point of the iso surface (or of the volume) along a
	 * ray like the mouse (the ruler, see getPoints), e.g., in a script.
	 *
	 * @param start the start of the ray (relative positions 0 - 1 of the data, y = 0
	 *              is the first row)
	 * @param end   the end of the ray
	 * @return true if a point has been added
	 */
	public boolean pick(double[] start, double[] end) {
		int before;
		synchronized (this) {
			before = points.size();
		}
		pick(new double[][] { start.clone(), end.clone() });
		synchronized (this) {
			return points.size() > before;
		}
	}

	/* The eigenvalues of a symmetric 3 x 3 matrix (Jacobi), sorted descending */
	private static double[] eigenvalues(double[][] matrix) {
		double[][] a = { matrix[0].clone(), matrix[1].clone(), matrix[2].clone() };
		for (int sweep = 0; sweep < 50; sweep++) {
			double off = a[0][1] * a[0][1] + a[0][2] * a[0][2] + a[1][2] * a[1][2];
			if (off < 1e-24) {
				break;
			}
			for (int pi = 0; pi < 2; pi++) {
				for (int qi = pi + 1; qi < 3; qi++) {
					if (Math.abs(a[pi][qi]) < 1e-30) {
						continue;
					}
					double theta = (a[qi][qi] - a[pi][pi]) / (2 * a[pi][qi]);
					double tt = Math.signum(theta) / (Math.abs(theta) + Math.sqrt(theta * theta + 1));
					if (theta == 0) {
						tt = 1;
					}
					double cs = 1 / Math.sqrt(tt * tt + 1), sn = tt * cs;
					for (int k = 0; k < 3; k++) {
						double akp = a[k][pi], akq = a[k][qi];
						a[k][pi] = cs * akp - sn * akq;
						a[k][qi] = sn * akp + cs * akq;
					}
					for (int k = 0; k < 3; k++) {
						double apk = a[pi][k], aqk = a[qi][k];
						a[pi][k] = cs * apk - sn * aqk;
						a[qi][k] = sn * apk + cs * aqk;
					}
				}
			}
		}
		double[] e = { a[0][0], a[1][1], a[2][2] };
		java.util.Arrays.sort(e);
		return new double[] { e[2], e[1], e[0] };
	}

	/* ------------------------------ Region ------------------------------ */

	/** The columns of the region measurement (see measureRegion). */
	public static final String[] REGION_COLUMNS = { "Voxels", "Volume", "Mean", "SD", "Min", "Max", "Integrated",
			"Threshold", "Voxels >= Threshold", "Volume >= Threshold", "Volume Fraction" };

	/**
	 * Measures the voxels of the displayed stack (the full resolution of the
	 * ImageJ image or the data of a model) in the region of the clipping (the box,
	 * the cutting plane and the mask, the whole stack without a clipping). The
	 * threshold is the iso value (if an iso surface of the data is available) or
	 * the threshold of the image (else NaN). The values of an RGB stack are the
	 * luminance 0.299 R + 0.587 G + 0.114 B (like the iso surface), the values of
	 * a 64-bit stack are read in double.
	 *
	 * @param showTable true displays the results in a new sheet of the Bio7 table
	 * @return the values of REGION_COLUMNS or null if no data is available
	 */
	public double[] measureRegion(boolean showTable) {
		/* The cast selects the public method (null would select the private SubMonitor variant) */
		return measureRegion(showTable, (IProgressMonitor) null);
	}

	/**
	 * Measures the region (see measureRegion(boolean)) with the progress of the
	 * blocks of level 0 of a pyramid.
	 *
	 * @param monitor the progress or null
	 * @return the values of REGION_COLUMNS or null if no data is available or the
	 *         measurement was canceled
	 */
	public double[] measureRegion(boolean showTable, IProgressMonitor monitor) {
		SubMonitor progress = SubMonitor.convert(monitor, "Measuring the region", 1000);
		try {
			return measureRegion(showTable, progress);
		} catch (OperationCanceledException e) {
			return null;
		} finally {
			IJ.showProgress(1.0);
			IJ.showStatus("");
			if (monitor != null) {
				monitor.done();
			}
		}
	}

	private double[] measureRegion(boolean showTable, SubMonitor progress) {
		IsoSurface.MeasureData m = iso.getMeasureData();
		ImagePlus imp = m != null ? m.image : volume.getImage();
		double[] extent = displayedExtent();
		/* Not for an imported mesh (no voxels) */
		if ((imp == null && (m == null || m.values == null)) || extent == null) {
			return null;
		}
		Clipping.Region region = clipping.getRegion(extent, HeightMaps.isFlipVertically());
		double threshold = Double.NaN;
		/* A selection of the values (e.g., labels): the selected voxels instead of the voxels above the iso value */
		ValueSelection selected = m != null && m.selection != null && !m.selection.isAll() ? m.selection : null;
		if (selected == null && volume.getImage() == imp && imp != null && m == null) {
			ValueSelection v = volume.getActiveSelection();
			selected = v.isAll() ? null : v;
		}
		if (selected != null) {
			threshold = Double.NaN;
		} else if (m != null) {
			threshold = m.isoValue;
		} else if (imp.getProcessor().getMinThreshold() != ImageProcessor.NO_THRESHOLD) {
			threshold = imp.getProcessor().getMinThreshold();
		}
		boolean counted = selected != null || !Double.isNaN(threshold);
		long n = 0, above = 0;
		/* The sums relative to the first value (shift): precise also for values with a large offset */
		double sum = 0, sum2 = 0, min = Double.MAX_VALUE, max = -Double.MAX_VALUE, shift = Double.NaN;
		double voxelVolume;
		String unit;
		/* A lower level of a pyramid is displayed: the voxels of level 0 (read in blocks) */
		PyramidMeasure pyramid = m != null && imp != null && imp == m.image ? pyramid() : null;
		double pyramidMean = Double.NaN, pyramidM2 = Double.NaN, pyramidSum = Double.NaN;
		if (pyramid != null) {
			double[] r;
			try {
				pyramid.monitor = progress;
				pyramid.resetProgress();
				try {
					r = pyramid.region(region, selected, threshold, imp.getProcessor().getCalibrationTable());
				} finally {
					pyramid.monitor = null;
				}
			} catch (java.io.IOException e) {
				IJ.log("The full resolution of the pyramid could not be read: " + e.getMessage());
				return null;
			}
			n = (long) r[0];
			pyramidMean = r[1];
			pyramidM2 = r[2];
			min = r[3];
			max = r[4];
			above = (long) r[5];
			pyramidSum = r[6];
			voxelVolume = pyramid.voxelVolume();
			unit = imp.getCalibration().getUnit();
		} else if (imp != null) {
			int w = imp.getWidth(), h = imp.getHeight(), d = imp.getNSlices();
			ImageStack stack = imp.getStack();
			for (int z = 0; z < d; z++) {
				ImageProcessor ip = stack.getProcessor(imp.getStackIndex(imp.getChannel(), z + 1, imp.getFrame()));
				ip.setCalibrationTable(imp.getProcessor().getCalibrationTable());
				boolean rgb = ip instanceof ij.process.ColorProcessor;
				/* 64-bit stacks in double */
				ij.process.DoubleProcessor dp = ip instanceof ij.process.DoubleProcessor ? (ij.process.DoubleProcessor) ip : null;
				for (int y = 0; y < h; y++) {
					for (int x = 0; x < w; x++) {
						if (!region.isAll() && !region.contains((x + 0.5) / w, (y + 0.5) / h, (z + 0.5) / d)) {
							continue;
						}
						/* RGB: the luminance like the iso surface (the threshold is its iso value) */
						double value = rgb ? IsoSurface.luminance(ip.getPixel(x, y))
								: dp != null ? dp.getd(x, y) : ip.getPixelValue(x, y);
						if (Double.isNaN(shift)) {
							shift = Double.isFinite(value) ? value : 0;
						}
						n++;
						sum += value - shift;
						sum2 += (value - shift) * (value - shift);
						min = Math.min(min, value);
						max = Math.max(max, value);
						if (selected != null ? selected.contains(value) : value >= threshold) {
							above++;
						}
					}
				}
			}
			Calibration cal = imp.getCalibration();
			voxelVolume = cal.pixelWidth * cal.pixelHeight * cal.pixelDepth;
			unit = cal.getUnit();
		} else {
			for (int z = 0; z < m.nz; z++) {
				for (int y = 0; y < m.ny; y++) {
					for (int x = 0; x < m.nx; x++) {
						if (!region.isAll()
								&& !region.contains((x + 0.5) / m.nx, (y + 0.5) / m.ny, (z + 0.5) / m.nz)) {
							continue;
						}
						double value = m.values[(z * m.ny + y) * m.nx + x] + m.valuesOffset;
						if (Double.isNaN(shift)) {
							shift = Double.isFinite(value) ? value : 0;
						}
						n++;
						sum += value - shift;
						sum2 += (value - shift) * (value - shift);
						min = Math.min(min, value);
						max = Math.max(max, value);
						if (selected != null ? selected.contains(value) : value >= threshold) {
							above++;
						}
					}
				}
			}
			voxelVolume = m.stepX * m.stepY * m.stepZ * Math.pow(m.pixelSize, 3);
			unit = m.unit;
		}
		if (n == 0) {
			min = max = Double.NaN;
		}
		if (Double.isNaN(shift)) {
			shift = 0;
		}
		double mean = pyramid != null ? (n > 0 ? pyramidMean : Double.NaN) : n > 0 ? shift + sum / n : Double.NaN;
		double sd = n > 1 ? Math.sqrt(Math.max(0, (pyramid != null ? pyramidM2 : sum2 - sum * sum / n) / (n - 1))) : Double.NaN;
		double total = pyramid != null ? pyramidSum : sum + n * shift;
		double[] result = { n, n * voxelVolume, mean, sd, min, max, total, threshold,
				!counted ? Double.NaN : above, !counted ? Double.NaN : above * voxelVolume,
				!counted || n == 0 ? Double.NaN : above / (double) n };
		if (showTable) {
			String[] header = new String[REGION_COLUMNS.length + 1];
			header[0] = "Region";
			for (int k = 0; k < REGION_COLUMNS.length; k++) {
				header[k + 1] = REGION_COLUMNS[k] + (k == 1 || k == 9 ? " [" + unit + "^3]" : "");
			}
			if (selected != null) {
				/* The selected values (e.g., labels) instead of a threshold */
				header[8] = "Selected Values";
				header[9] = "Selected Voxels";
				header[10] = "Selected Volume [" + unit + "^3]";
			}
			String[] row = new String[header.length];
			row[0] = describeRegion();
			for (int k = 0; k < result.length; k++) {
				row[k + 1] = k == 0 ? String.valueOf((long) result[k]) : format(result[k]);
			}
			if (selected != null) {
				row[8] = selected.toString();
			}
			List<String[]> table = new ArrayList<>();
			table.add(row);
			showSheet("Region " + (imp != null ? imp.getTitle() : "Model") + (pyramid != null ? " (level 0)" : ""), header, table, null);
		}
		return result;
	}

	private String describeRegion() {
		List<String> parts = new ArrayList<>();
		if (clipping.isBoxEnabled()) {
			parts.add("Box");
		}
		if (clipping.isPlaneEnabled()) {
			parts.add("Plane");
		}
		if (clipping.getMask() != null) {
			parts.add("Mask");
		}
		return parts.isEmpty() ? "All" : String.join(" + ", parts);
	}

	/* The displayed size (width, height, depth with the z scale) of the iso surface or the volume */
	private double[] displayedExtent() {
		if (iso.getMeasureData() != null) {
			return new double[] { iso.getWidth(), iso.getHeight(), iso.getDepth() };
		}
		if (volume.isLoaded()) {
			return new double[] { volume.getWidth(), volume.getHeight(), volume.getDepth() };
		}
		return null;
	}

	/* ------------------------------ Points ------------------------------ */

	/** The columns of the picked points (see getPoints). */
	public static final String[] POINT_COLUMNS = { "X", "Y", "Z", "Value", "Object", "Distance", "Length", "Angle" };
	/**
	 * The kinds of the picked points: a point of a segmented line, a single point,
	 * a point of a straight line and a point of an angle (the second point is the
	 * vertex).
	 */
	public static final int POINT_LINE = 0, POINT_SINGLE = 1, POINT_STRAIGHT = 2, POINT_ANGLE = 3;
	private static final String[] POINT_TYPES = { "Segmented Line", "Point", "Straight Line", "Angle" };

	/*
	 * Picks the first visible voxel along the view ray (the iso surface or the
	 * volume, inside of the clipping region)!
	 */
	private void pick(double[][] ray) {
		IsoSurface.MeasureData m = iso.isDisplayed() ? iso.getMeasureData() : null;
		if (m != null && m.vertices != null && m.triangles != null && m.triangles.length > 0) {
			pickMesh(m, ray);
			return;
		}
		double[] point = volumeHit(ray);
		if (point != null) {
			addPoint(point, null);
		}
	}

	/*
	 * The first visible voxel along the view ray (the iso value of the stack or
	 * the threshold of the volume, inside of the clipping region): the relative
	 * position, the position inside and the object (0) or null!
	 */
	private double[] volumeHit(double[][] ray) {
		if (ray == null) {
			return null;
		}
		IsoSurface.MeasureData m = iso.isDisplayed() ? iso.getMeasureData() : null;
		boolean useVolume = m == null && volume.isDisplayed();
		double[] extent = displayedExtent();
		if ((m == null && !useVolume) || extent == null) {
			return null;
		}
		Clipping.Region region = clipping.getRegion(extent, HeightMaps.isFlipVertically());
		int[] size = m != null ? new int[] { m.nx, m.ny, m.nz } : volume.getDataSize();
		if (size == null) {
			return null;
		}
		double[] a = ray[0], b = ray[1];
		double dx = (b[0] - a[0]) * size[0], dy = (b[1] - a[1]) * size[1], dz = (b[2] - a[2]) * size[2];
		int steps = (int) Math.ceil(Math.sqrt(dx * dx + dy * dy + dz * dz) * 4) + 1;
		float threshold = Math.max(0.02f, volume.getThreshold());
		double previous = Double.NaN;
		for (int i = 0; i <= steps; i++) {
			double s = i / (double) steps;
			double rx = a[0] + (b[0] - a[0]) * s, ry = a[1] + (b[1] - a[1]) * s, rz = a[2] + (b[2] - a[2]) * s;
			if (!region.contains(rx, ry, rz)) {
				previous = Double.NaN;
				continue;
			}
			double value;
			double level;
			if (m != null) {
				value = IsoSurface.sampleDouble(m.data, m.nx, m.ny, m.nz, rx * m.nx - 0.5, ry * m.ny - 0.5,
						rz * m.nz - 0.5) + m.valueOffset;
				level = m.isoValue;
			} else {
				value = volume.getOpacityAt(rx, ry, rz);
				level = threshold;
			}
			if (value >= level) {
				/* The crossing between the last two samples */
				double f = 0;
				if (!Double.isNaN(previous) && value != previous) {
					f = (level - previous) / (value - previous);
				}
				double back = (1 - f) / steps;
				/* The position of the surface and a position half a voxel inside (for the value) */
				double inside = 2.0 / steps - back;
				return new double[] { rx - (b[0] - a[0]) * back, ry - (b[1] - a[1]) * back, rz - (b[2] - a[2]) * back,
						rx + (b[0] - a[0]) * inside, ry + (b[1] - a[1]) * inside, rz + (b[2] - a[2]) * inside, 0 };
			}
			previous = value;
		}
		return null;
	}

	/*
	 * Picks the first triangle along the view ray (inside of the clipping region):
	 * the position on the measured surface (full resolution) and the highlighted
	 * triangle of the displayed surface!
	 */
	private void pickMesh(IsoSurface.MeasureData display, double[][] ray) {
		Hit h = surfaceHit(ray);
		if (h == null) {
			return;
		}
		addPoint(h.point, highlight(display, h));
	}

	/* The highlighted triangle of a hit and its neighbors (the triangles with a vertex of it) or null */
	private static int[][] highlight(IsoSurface.MeasureData display, Hit h) {
		if (display == null || h == null || h.display < 0 || display.triangles != h.displayMesh) {
			return null;
		}
		int[] t = display.triangles;
		int triangle = h.display;
		int va = t[triangle * 3], vb = t[triangle * 3 + 1], vc = t[triangle * 3 + 2];
		List<Integer> list = new ArrayList<>();
		for (int i = 0; i < t.length; i += 3) {
			if (i / 3 == triangle) {
				continue;
			}
			for (int k = 0; k < 3; k++) {
				if (t[i + k] == va || t[i + k] == vb || t[i + k] == vc) {
					list.add(i / 3);
					break;
				}
			}
		}
		return new int[][] { t, { triangle }, list.stream().mapToInt(Integer::intValue).toArray() };
	}

	/* A point on the surface: the relative position, the position inside, the object and the triangles */
	private static final class Hit {
		double[] point;
		/* The surface is hit from its inner side (from inside of the material, e.g., through an opening) */
		boolean backside;
		int full;
		int display;
		int[] displayMesh;
	}

	/*
	 * The first point of the displayed iso surface along the view ray (inside of
	 * the clipping region): the position on the measured surface (full
	 * resolution), the position half a voxel inside, the object and the hit
	 * triangles of the measured and the displayed surface (or null)!
	 */
	private Hit surfaceHit(double[][] ray) {
		IsoSurface.MeasureData display = iso.isDisplayed() ? iso.getMeasureData() : null;
		if (ray == null || display == null || display.vertices == null || display.triangles == null
				|| display.triangles.length == 0) {
			return null;
		}
		double[] extent = displayedExtent();
		if (extent == null) {
			return null;
		}
		Clipping.Region region = clipping.getRegion(extent, HeightMaps.isFlipVertically());
		double[] displayHit = intersect(display, ray, region);
		IsoSurface.MeasureData full = iso.getMeasurementData();
		double[] hit = full == null || full.triangles == display.triangles ? displayHit
				: intersectNear(full, display, ray, region, displayHit);
		if (hit == null) {
			return null;
		}
		IsoSurface.MeasureData m = full != null ? full : display;
		/* The ray in voxel coordinates of the measured surface */
		double ox = ray[0][0] * m.nx - 0.5, oy = ray[0][1] * m.ny - 0.5, oz = ray[0][2] * m.nz - 0.5;
		double dx = (ray[1][0] - ray[0][0]) * m.nx, dy = (ray[1][1] - ray[0][1]) * m.ny,
				dz = (ray[1][2] - ray[0][2]) * m.nz;
		double bestT = hit[1];
		/* The hit and a position half a voxel inside (for the value) */
		double length = Math.sqrt(dx * dx + dy * dy + dz * dz);
		double step = length > 0 ? 0.5 / length : 0;
		/*
		 * The inside is against the normal of the triangle (the faces are oriented
		 * to the outside): a ray which leaves the object (e.g., the front is
		 * clipped) has the inside behind the hit
		 */
		int tri = (int) hit[0] * 3;
		float[] mv = m.vertices;
		int ia = m.triangles[tri] * 3, ib = m.triangles[tri + 1] * 3, ic = m.triangles[tri + 2] * 3;
		double ux = mv[ib] - mv[ia], uy = mv[ib + 1] - mv[ia + 1], uz = mv[ib + 2] - mv[ia + 2];
		double wx = mv[ic] - mv[ia], wy = mv[ic + 1] - mv[ia + 1], wz = mv[ic + 2] - mv[ia + 2];
		double nx = uy * wz - uz * wy, ny = uz * wx - ux * wz, nz = ux * wy - uy * wx;
		double inside = bestT + (dx * nx + dy * ny + dz * nz > 0 ? -step : step);
		double[] point = { (ox + dx * bestT + 0.5) / m.nx, (oy + dy * bestT + 0.5) / m.ny,
				(oz + dz * bestT + 0.5) / m.nz, (ox + dx * inside + 0.5) / m.nx, (oy + dy * inside + 0.5) / m.ny,
				(oz + dz * inside + 0.5) / m.nz, 0 };
		synchronized (this) {
			if (measuredObject != null && measuredData != null && measuredData.triangles == m.triangles) {
				point[6] = measuredObject[m.triangles[(int) hit[0] * 3]];
			}
		}
		Hit h = new Hit();
		h.point = point;
		h.backside = dx * nx + dy * ny + dz * nz > 0;
		h.full = (int) hit[0];
		h.display = displayHit != null ? (int) displayHit[0] : -1;
		h.displayMesh = display.triangles;
		return h;
	}

	/*
	 * The first triangle of a surface along the ray inside of the region
	 * (Moeller-Trumbore): {triangle, ray parameter} or null!
	 */
	private static double[] intersect(IsoSurface.MeasureData m, double[][] ray, Clipping.Region region) {
		return intersect(m, ray, region, null);
	}

	/*
	 * The first triangle along the ray of the given triangles (indices of
	 * triangles, null = all): {triangle, ray parameter} or null!
	 */
	private static double[] intersect(IsoSurface.MeasureData m, double[][] ray, Clipping.Region region, int[] subset) {
		if (m == null || m.vertices == null || m.triangles == null) {
			return null;
		}
		/* The ray in voxel coordinates of the mesh */
		double ox = ray[0][0] * m.nx - 0.5, oy = ray[0][1] * m.ny - 0.5, oz = ray[0][2] * m.nz - 0.5;
		double dx = (ray[1][0] - ray[0][0]) * m.nx, dy = (ray[1][1] - ray[0][1]) * m.ny,
				dz = (ray[1][2] - ray[0][2]) * m.nz;
		float[] v = m.vertices;
		int[] t = m.triangles;
		double bestT = Double.MAX_VALUE;
		int bestTriangle = -1;
		int count = subset != null ? subset.length : t.length / 3;
		java.util.BitSet hidden = m.hidden;
		for (int k = 0; k < count; k++) {
			int i = (subset != null ? subset[k] : k) * 3;
			/* A removed part of the surface (cut open): the ray passes */
			if (hidden != null && hidden.get(i / 3)) {
				continue;
			}
			int a = t[i] * 3, b = t[i + 1] * 3, c = t[i + 2] * 3;
			double e1x = v[b] - v[a], e1y = v[b + 1] - v[a + 1], e1z = v[b + 2] - v[a + 2];
			double e2x = v[c] - v[a], e2y = v[c + 1] - v[a + 1], e2z = v[c + 2] - v[a + 2];
			double px = dy * e2z - dz * e2y, py = dz * e2x - dx * e2z, pz = dx * e2y - dy * e2x;
			double det = e1x * px + e1y * py + e1z * pz;
			if (Math.abs(det) < 1e-12) {
				continue;
			}
			double inv = 1 / det;
			double sx = ox - v[a], sy = oy - v[a + 1], sz = oz - v[a + 2];
			double u = (sx * px + sy * py + sz * pz) * inv;
			if (u < 0 || u > 1) {
				continue;
			}
			double qx = sy * e1z - sz * e1y, qy = sz * e1x - sx * e1z, qz = sx * e1y - sy * e1x;
			double w = (dx * qx + dy * qy + dz * qz) * inv;
			if (w < 0 || u + w > 1) {
				continue;
			}
			double hit = (e2x * qx + e2y * qy + e2z * qz) * inv;
			if (hit < 0 || hit >= bestT) {
				continue;
			}
			/* Only the displayed part (the clipping region) */
			if (!region.isAll() && !region.contains((ox + dx * hit + 0.5) / m.nx, (oy + dy * hit + 0.5) / m.ny,
					(oz + dz * hit + 0.5) / m.nz)) {
				continue;
			}
			bestT = hit;
			bestTriangle = i / 3;
		}
		return bestTriangle < 0 ? null : new double[] { bestTriangle, bestT };
	}

	/*
	 * The path on the visible surface from a point to the next point of a line
	 * which follows the surface: the first surface along the view rays of the
	 * screen line between the two points (2 rays per pixel), from the point to the
	 * next point (relative positions) or null!
	 */
	private double[][] drape(double[] from, double[] to) {
		double[] wa = clipping.projectToWindow(from), wb = clipping.projectToWindow(to);
		if (wa == null || wb == null) {
			return null;
		}
		double pixels = Math.hypot(wb[0] - wa[0], wb[1] - wa[1]);
		int n = (int) Math.max(2, Math.min(4000, Math.ceil(pixels * 2)));
		double[][][] rays = new double[n + 1][][];
		for (int i = 0; i <= n; i++) {
			double f = i / (double) n;
			rays[i] = clipping.rayAt(wa[0] + (wb[0] - wa[0]) * f, wa[1] + (wb[1] - wa[1]) * f);
			if (rays[i] == null) {
				return null;
			}
		}
		List<double[]> path = new ArrayList<>();
		path.add(new double[] { from[0], from[1], from[2] });
		IsoSurface.MeasureData display = iso.isDisplayed() ? iso.getMeasureData() : null;
		if (display != null && display.vertices != null && display.triangles != null && display.triangles.length > 0) {
			/* The measured surface (full resolution) */
			IsoSurface.MeasureData full = iso.getMeasurementData();
			IsoSurface.MeasureData m = full != null && full.vertices != null && full.triangles != null ? full : display;
			double[] extent = displayedExtent();
			if (extent == null) {
				return null;
			}
			Clipping.Region region = clipping.getRegion(extent, HeightMaps.isFlipVertically());
			/* All rays are in one plane (through the eye and the screen line): only the triangles of this plane */
			int[] candidates = planeTriangles(m, rays[0], rays[n]);
			for (int i = 1; i < n; i++) {
				double[] hit = intersect(m, rays[i], region, candidates);
				if (hit != null) {
					double[][] r = rays[i];
					double t = hit[1];
					double ox = r[0][0] * m.nx - 0.5, oy = r[0][1] * m.ny - 0.5, oz = r[0][2] * m.nz - 0.5;
					double dx = (r[1][0] - r[0][0]) * m.nx, dy = (r[1][1] - r[0][1]) * m.ny, dz = (r[1][2] - r[0][2]) * m.nz;
					path.add(new double[] { (ox + dx * t + 0.5) / m.nx, (oy + dy * t + 0.5) / m.ny, (oz + dz * t + 0.5) / m.nz });
				}
			}
		} else {
			for (int i = 1; i < n; i++) {
				double[] hit = volumeHit(rays[i]);
				if (hit != null) {
					path.add(new double[] { hit[0], hit[1], hit[2] });
				}
			}
		}
		path.add(new double[] { to[0], to[1], to[2] });
		return path.toArray(new double[0][]);
	}

	/* The triangles which touch the plane of two view rays (voxel coordinates of the mesh) */
	private static int[] planeTriangles(IsoSurface.MeasureData m, double[][] first, double[][] last) {
		double ax = first[0][0] * m.nx, ay = first[0][1] * m.ny, az = first[0][2] * m.nz;
		double ux = first[1][0] * m.nx - ax, uy = first[1][1] * m.ny - ay, uz = first[1][2] * m.nz - az;
		double wx = last[1][0] * m.nx - ax, wy = last[1][1] * m.ny - ay, wz = last[1][2] * m.nz - az;
		double nx = uy * wz - uz * wy, ny = uz * wx - ux * wz, nz = ux * wy - uy * wx;
		double norm = Math.sqrt(nx * nx + ny * ny + nz * nz);
		if (norm == 0) {
			return null;
		}
		nx /= norm;
		ny /= norm;
		nz /= norm;
		/* The vertices are voxel coordinates - 0.5 (like the rays of intersect) */
		double d = nx * (ax - 0.5) + ny * (ay - 0.5) + nz * (az - 0.5);
		float[] v = m.vertices;
		int[] t = m.triangles;
		int[] list = new int[t.length / 3];
		int count = 0;
		double eps = 1e-6;
		java.util.BitSet hidden = m.hidden;
		for (int i = 0; i < t.length; i += 3) {
			if (hidden != null && hidden.get(i / 3)) {
				continue;
			}
			double min = Double.MAX_VALUE, max = -Double.MAX_VALUE;
			for (int k = 0; k < 3; k++) {
				int a = t[i + k] * 3;
				double sd = nx * v[a] + ny * v[a + 1] + nz * v[a + 2] - d;
				min = Math.min(min, sd);
				max = Math.max(max, sd);
			}
			if (min <= eps && max >= -eps) {
				list[count++] = i / 3;
			}
		}
		return java.util.Arrays.copyOf(list, count);
	}

	/* The triangles of the connected surface (vertices in common) of a triangle */
	private int[] connectedTriangles(IsoSurface.MeasureData m, int triangle) {
		return surfaces(m).triangles(triangle);
	}

	/*
	 * The closed surfaces (connected vertices) of a mesh: the surface of each
	 * triangle, the triangles of each surface and its signed volume (voxel
	 * coordinates). Computed once per mesh (before: for each click of the volume
	 * tool all vertices and triangles of the full resolution)
	 */
	private static final class Surfaces {
		final int[] mesh;
		final int[] of;
		final int[] start;
		final int[] triangles;
		final double[] signed;

		Surfaces(IsoSurface.MeasureData m) {
			float[] v = m.vertices;
			int[] t = m.triangles;
			int nv = v.length / 3;
			int nt = t.length / 3;
			int[] parent = new int[nv];
			for (int i = 0; i < nv; i++) {
				parent[i] = i;
			}
			for (int i = 0; i < t.length; i += 3) {
				union(parent, t[i], t[i + 1]);
				union(parent, t[i], t[i + 2]);
			}
			int[] index = new int[nv];
			java.util.Arrays.fill(index, -1);
			int count = 0;
			of = new int[nt];
			for (int i = 0; i < nt; i++) {
				int root = find(parent, t[i * 3]);
				if (index[root] < 0) {
					index[root] = count++;
				}
				of[i] = index[root];
			}
			start = new int[count + 1];
			signed = new double[count];
			for (int i = 0; i < nt; i++) {
				start[of[i] + 1]++;
				int a = t[i * 3] * 3, b = t[i * 3 + 1] * 3, d = t[i * 3 + 2] * 3;
				signed[of[i]] += (v[a] * ((double) v[b + 1] * v[d + 2] - (double) v[b + 2] * v[d + 1])
						- v[a + 1] * ((double) v[b] * v[d + 2] - (double) v[b + 2] * v[d])
						+ v[a + 2] * ((double) v[b] * v[d + 1] - (double) v[b + 1] * v[d])) / 6.0;
			}
			for (int k = 0; k < count; k++) {
				start[k + 1] += start[k];
			}
			triangles = new int[nt];
			int[] next = java.util.Arrays.copyOf(start, count);
			for (int i = 0; i < nt; i++) {
				triangles[next[of[i]]++] = i;
			}
			mesh = t;
		}

		/* The triangles of the surface of a triangle */
		int[] triangles(int triangle) {
			int k = of[triangle];
			return java.util.Arrays.copyOfRange(triangles, start[k], start[k + 1]);
		}

		/* The triangles of the outer surfaces (positive volume) of the given triangles (whole surfaces) */
		int[] outer(int[] selected) {
			int[] out = new int[selected.length];
			int n = 0;
			for (int tri : selected) {
				if (signed[of[tri]] >= 0) {
					out[n++] = tri;
				}
			}
			return java.util.Arrays.copyOf(out, n);
		}
	}

	/* The surfaces of the last two meshes (the measured one in full resolution and the displayed one) */
	private final Object surfacesLock = new Object();
	private Surfaces surfacesA, surfacesB;

	private Surfaces surfaces(IsoSurface.MeasureData m) {
		synchronized (surfacesLock) {
			if (surfacesA != null && surfacesA.mesh == m.triangles) {
				return surfacesA;
			}
			if (surfacesB != null && surfacesB.mesh == m.triangles) {
				Surfaces s = surfacesB;
				surfacesB = surfacesA;
				surfacesA = s;
				return s;
			}
			Surfaces s = new Surfaces(m);
			surfacesB = surfacesA;
			surfacesA = s;
			return s;
		}
	}

	/*
	 * The triangles of a mesh in a grid of cells (by their centers), to find the
	 * triangles near a ray without testing all (the measured surface in full
	 * resolution has millions of triangles)
	 */
	private static final class TriangleGrid {
		final int[] mesh;
		final double cell;
		final int gx, gy, gz;
		final int[] start;
		final int[] items;

		TriangleGrid(IsoSurface.MeasureData m) {
			mesh = m.triangles;
			float[] v = m.vertices;
			int[] t = m.triangles;
			int nt = t.length / 3;
			/* At most about 2^18 cells */
			cell = Math.max(2, Math.cbrt((double) m.nx * m.ny * m.nz / 262144.0));
			gx = Math.max(1, (int) Math.ceil((m.nx + 1) / cell));
			gy = Math.max(1, (int) Math.ceil((m.ny + 1) / cell));
			gz = Math.max(1, (int) Math.ceil((m.nz + 1) / cell));
			int[] cellOf = new int[nt];
			start = new int[gx * gy * gz + 1];
			for (int i = 0; i < nt; i++) {
				int a = t[i * 3] * 3, b = t[i * 3 + 1] * 3, c = t[i * 3 + 2] * 3;
				int cx = clampCell((v[a] + v[b] + v[c]) / 3 / cell, gx);
				int cy = clampCell((v[a + 1] + v[b + 1] + v[c + 1]) / 3 / cell, gy);
				int cz = clampCell((v[a + 2] + v[b + 2] + v[c + 2]) / 3 / cell, gz);
				cellOf[i] = (cz * gy + cy) * gx + cx;
				start[cellOf[i] + 1]++;
			}
			for (int k = 0; k < gx * gy * gz; k++) {
				start[k + 1] += start[k];
			}
			items = new int[nt];
			int[] next = java.util.Arrays.copyOf(start, gx * gy * gz);
			for (int i = 0; i < nt; i++) {
				items[next[cellOf[i]]++] = i;
			}
		}

		private static int clampCell(double c, int n) {
			return Math.max(0, Math.min(n - 1, (int) Math.floor(c)));
		}

		/*
		 * The triangles near the ray (voxel coordinates o + d * t) for t in [t0, t1]:
		 * all triangles with a center at most radius (voxels) from the ray
		 */
		int[] near(double ox, double oy, double oz, double dx, double dy, double dz, double t0, double t1, double radius) {
			double length = Math.sqrt(dx * dx + dy * dy + dz * dz);
			if (length == 0 || t1 < t0) {
				return new int[0];
			}
			java.util.BitSet seen = new java.util.BitSet(gx * gy * gz);
			int[] out = new int[256];
			int n = 0;
			int reach = (int) Math.ceil(radius / cell) + 1;
			/* Steps of a cell along the ray, the cells around each step */
			int steps = (int) Math.ceil((t1 - t0) * length / cell) + 1;
			for (int s = 0; s <= steps; s++) {
				double tt = t0 + (t1 - t0) * s / steps;
				double px = (ox + dx * tt) / cell, py = (oy + dy * tt) / cell, pz = (oz + dz * tt) / cell;
				int cx = (int) Math.floor(px), cy = (int) Math.floor(py), cz = (int) Math.floor(pz);
				if (cx + reach < 0 || cy + reach < 0 || cz + reach < 0 || cx - reach >= gx || cy - reach >= gy
						|| cz - reach >= gz) {
					continue;
				}
				for (int z = Math.max(0, cz - reach); z <= Math.min(gz - 1, cz + reach); z++) {
					for (int y = Math.max(0, cy - reach); y <= Math.min(gy - 1, cy + reach); y++) {
						for (int x = Math.max(0, cx - reach); x <= Math.min(gx - 1, cx + reach); x++) {
							int k = (z * gy + y) * gx + x;
							if (seen.get(k)) {
								continue;
							}
							seen.set(k);
							int count = start[k + 1] - start[k];
							if (n + count > out.length) {
								out = java.util.Arrays.copyOf(out, Math.max(out.length * 2, n + count));
							}
							System.arraycopy(items, start[k], out, n, count);
							n += count;
						}
					}
				}
			}
			return java.util.Arrays.copyOf(out, n);
		}
	}

	private final Object gridLock = new Object();
	private TriangleGrid triangleGrid;

	private TriangleGrid triangleGrid(IsoSurface.MeasureData m) {
		synchronized (gridLock) {
			if (triangleGrid == null || triangleGrid.mesh != m.triangles) {
				triangleGrid = new TriangleGrid(m);
			}
			return triangleGrid;
		}
	}

	/*
	 * The first triangle of the measured surface (full resolution) along the ray,
	 * found near the hit of the displayed (reduced) surface: only the triangles
	 * near the ray up to the displayed hit are tested. Else (nothing found there)
	 * all triangles
	 */
	private double[] intersectNear(IsoSurface.MeasureData full, IsoSurface.MeasureData display, double[][] ray,
			Clipping.Region region, double[] displayHit) {
		if (displayHit == null) {
			return intersect(full, ray, region);
		}
		double ox = ray[0][0] * full.nx - 0.5, oy = ray[0][1] * full.ny - 0.5, oz = ray[0][2] * full.nz - 0.5;
		double dx = (ray[1][0] - ray[0][0]) * full.nx, dy = (ray[1][1] - ray[0][1]) * full.ny,
				dz = (ray[1][2] - ray[0][2]) * full.nz;
		double length = Math.sqrt(dx * dx + dy * dy + dz * dz);
		if (length == 0) {
			return intersect(full, ray, region);
		}
		/* The displayed surface differs from the measured one by about a voxel of the display */
		double ratio = Math.max(full.nx / (double) Math.max(1, display.nx),
				Math.max(full.ny / (double) Math.max(1, display.ny), full.nz / (double) Math.max(1, display.nz)));
		double radius = 2 * ratio + 2;
		double t1 = displayHit[1] + radius / length;
		/* The part of the ray in the box of the mesh (from the start of the ray) */
		double t0 = 0;
		double[] o = { ox, oy, oz }, d = { dx, dy, dz }, hi = { full.nx + radius, full.ny + radius, full.nz + radius };
		for (int k = 0; k < 3; k++) {
			if (Math.abs(d[k]) < 1e-12) {
				continue;
			}
			double a = (-radius - o[k]) / d[k], b = (hi[k] - o[k]) / d[k];
			t0 = Math.max(t0, Math.min(a, b));
		}
		int[] near = triangleGrid(full).near(ox, oy, oz, dx, dy, dz, t0, t1, radius);
		double[] hit = intersect(full, ray, region, near);
		if (hit != null && hit[1] <= t1) {
			return hit;
		}
		return intersect(full, ray, region);
	}

	/*
	 * Computes the surfaces and the grid of the measured surface in advance (in the
	 * thread of the preview, while the mouse moves with the volume tool): the
	 * click doesn't wait for them
	 */
	private void prepareVolumeTool() {
		IsoSurface.MeasureData full = iso.getMeasurementData();
		IsoSurface.MeasureData display = iso.getMeasureData();
		if (full == null || full.triangles == null || full.vertices == null) {
			return;
		}
		surfaces(full);
		if (display != null && display.triangles != full.triangles) {
			triangleGrid(full);
		}
	}

	/* ------------------------------ Measurement tools ------------------------------ */

	/** The columns of the measured areas and volumes (see getAreas). */
	public static final String[] AREA_COLUMNS = { "Type", "Points", "Perimeter", "Polygon Area", "Surface Area", "Volume",
			"Object" };
	/** The types of the areas (the first value of a row of getAreas). */
	public static final int AREA_POLYGON = 1, AREA_FREEHAND = 2, AREA_OUTLINE = 3, AREA_OBJECT = 4, AREA_CAVITY = 5;
	private static final String[] AREA_NAMES = { "", "Polygon", "Freehand", "Volume (Outline)", "Volume (Object)",
			"Volume (Cavity)" };
	private static final float[] AREA_COLOR = { 0.1f, 0.75f, 1f };
	private static final float[] VOLUME_COLOR = { 1f, 0.68f, 0.1f };
	/* A measured cavity (the space inside of a wall) and the subtracted parts of a measured volume */
	private static final float[] CAVITY_COLOR = { 0.3f, 0.45f, 1f };
	private static final float[] SUBTRACTED_COLOR = { 0.95f, 0.2f, 0.15f };

	/* A measured area or volume (or one which is drawn) */
	private static final class Area {
		final int type;
		/* The points on the surface (relative positions, the position inside, the object) */
		final List<double[]> hits = new ArrayList<>();
		/* The hit triangles of the points: {measured surface, displayed surface} */
		final List<int[]> hitTriangles = new ArrayList<>();
		/* The window positions of the mouse (freehand, outline) */
		final List<double[]> outline = new ArrayList<>();
		int[] displayMesh;
		int[] displayTriangles;
		/*
		 * The display of a volume (null: the displayed triangles): its surface (the
		 * outer surface of an object) and the parts inside which are subtracted
		 * (cavities of an object, objects in a free space) or included (objects in a
		 * whole cavity), triangles of the displayed mesh
		 */
		int[] mainTriangles;
		int[] innerTriangles;
		boolean innerSubtracted;
		/* Measured from inside of the material: only drawn where it is seen from inside */
		boolean insideOnly;
		double[] row;
		/*
		 * The points which can be edited (the corners of a polygon, the points of a
		 * freehand area on the surface; with a spline: the control points) and their
		 * triangles {measured surface, displayed surface}
		 */
		final List<double[]> controls = new ArrayList<>();
		final List<int[]> controlTriangles = new ArrayList<>();
		/* The outline is a closed spline through the controls */
		boolean spline;
		/* The triangles of the surface inside of the outline (the measured surface, full resolution) */
		int[] fullMesh;
		int[] fullTriangles;
		/* The sides of a polygon on the surface (see setHideBehind) and the corners they are made of */
		List<double[]> drape;
		List<double[]> drapeCorners;

		Area(int type) {
			this.type = type;
		}
	}

	private final List<Area> areas = new ArrayList<>();
	private Area drawing;
	private Grid areaGrid;
	/* The kind of the next point (0 = a point of a line, 1 = a single point) and the line */
	private int pointKind = 0;
	private int path = 0;
	private int lastTool = Clipping.TOOL_NONE;
	private float lastPixelScale = 1;
	/* The measured objects (rows of ISO_COLUMNS) of the last measurement */
	private double[][] objectRows;

	/* The mouse events of the measurement tools (see Clipping.MeasureToolListener) */
	private final class ToolHandler implements Clipping.MeasureToolListener {

		/* The volume tool: the surface under the mouse (what a click measures) */
		@Override
		public void moved(int tool, double x, double y, double[][] ray) {
			if (tool != Clipping.TOOL_VOLUME || ray == null) {
				clearPreview();
				return;
			}
			/* Not in the event thread of the view (each move would wait for the search of the surface) */
			requestPreview(ray);
		}

		private boolean moved;
		private boolean straightDrag;
		private Handle editing;
		private boolean editMoved;

		/* Without a tool: a point of any measurement is selected and moved, else the view is rotated */
		@Override
		public boolean editPressed(double x, double y, double[][] ray) {
			Handle handle = findHandle(x, y, false);
			if (handle == null) {
				/* Shift: a new point of the selected line or area */
				if (clipping.isShiftPressed() && insertPoint(x, y, ray)) {
					synchronized (Measurement3d.this) {
						editing = activeHandle;
					}
					editMoved = false;
					return true;
				}
				/*
				 * A click inside an area or on a line selects the whole measurement (the
				 * handles are shown); dragging still rotates the view
				 */
				Handle whole = findMeasurement(x, y);
				synchronized (Measurement3d.this) {
					clearSelection();
					if (whole != null) {
						select(whole);
						/* No active point (Delete deletes the whole measurement) */
						activeHandle = null;
					}
				}
				if (whole != null) {
					selectRowOfSelection();
				}
				editing = null;
				return false;
			}
			select(handle);
			selectRowOfSelection();
			editing = handle;
			editMoved = false;
			return true;
		}
		private double pressX, pressY;
		private Hit pressHit;

		@Override
		public void pressed(int tool, double x, double y, double[][] ray, int clickCount) {
			clearPreview();
			/* A handle of the selected measurement: moved (the measurement is measured again) */
			if (clickCount < 2 && tool != Clipping.TOOL_VOLUME && tool != Clipping.TOOL_SURFACE_ERASER) {
				Handle handle = findHandle(x, y, true);
				if (handle != null) {
					select(handle);
					editing = handle;
					editMoved = false;
					return;
				}
				/* Shift: a new point of the selected line or area (it can be dragged) */
				if (clipping.isShiftPressed() && insertPoint(x, y, ray)) {
					synchronized (Measurement3d.this) {
						editing = activeHandle;
					}
					editMoved = false;
					return;
				}
				synchronized (Measurement3d.this) {
					clearSelection();
				}
			}
			editing = null;
			switch (tool) {
			case Clipping.TOOL_PICK:
				/* A double-click ends the line (the next point starts a new line), the line is selected */
				if (clickCount >= 2) {
					synchronized (Measurement3d.this) {
						if (pathIndices(path, POINT_LINE).length > 0) {
							clearSelection();
							selectedPath = path;
							selectedKind = POINT_LINE;
						}
						path++;
					}
					return;
				}
				pickAs(POINT_LINE, ray);
				break;
			case Clipping.TOOL_POINT:
				if (clickCount < 2) {
					pickAs(POINT_SINGLE, ray);
				}
				break;
			case Clipping.TOOL_STRAIGHT:
				/* Two clicks or a drag (press: the start, release: the end) */
				straightDrag = false;
				if (clickCount < 2) {
					int before = pointCount(POINT_STRAIGHT);
					pickAs(POINT_STRAIGHT, ray);
					straightDrag = before == 0 && pointCount(POINT_STRAIGHT) == 1;
					pressX = x;
					pressY = y;
				}
				break;
			case Clipping.TOOL_ANGLE:
				/* Three clicks: the second point is the vertex */
				if (clickCount < 2) {
					pickAs(POINT_ANGLE, ray);
				}
				break;
			case Clipping.TOOL_POLYGON:
				polygonClick(x, y, ray, clickCount);
				break;
			case Clipping.TOOL_SURFACE_ERASER:
				/* One stroke is one step of undo; it removes the surface which is visible at its start */
				iso.beginRemoval();
				beginStroke();
				eraseAt(x, y, ray);
				break;
			case Clipping.TOOL_FREEHAND:
			case Clipping.TOOL_VOLUME:
				synchronized (Measurement3d.this) {
					drawing = new Area(tool == Clipping.TOOL_FREEHAND ? AREA_FREEHAND : AREA_OUTLINE);
				}
				moved = false;
				pressX = x;
				pressY = y;
				pressHit = surfaceHit(ray);
				addSample(x, y, pressHit);
				break;
			default:
				break;
			}
		}

		@Override
		public void dragged(int tool, double x, double y, double[][] ray) {
			if (editing != null) {
				if (moveHandle(editing, ray)) {
					editMoved = true;
				}
				return;
			}
			if (tool == Clipping.TOOL_SURFACE_ERASER) {
				eraseAt(x, y, ray);
				return;
			}
			if (tool != Clipping.TOOL_FREEHAND && tool != Clipping.TOOL_VOLUME) {
				return;
			}
			Area a;
			double[] last;
			synchronized (Measurement3d.this) {
				a = drawing;
				last = a == null || a.outline.isEmpty() ? null : a.outline.get(a.outline.size() - 1);
			}
			if (a == null) {
				return;
			}
			if (Math.hypot(x - pressX, y - pressY) > 3) {
				moved = true;
			}
			if (last != null && Math.hypot(x - last[0], y - last[1]) < 2) {
				return;
			}
			addSample(x, y, surfaceHit(ray));
		}

		@Override
		public void released(int tool, double x, double y) {
			if (editing != null) {
				Handle handle = editing;
				editing = null;
				if (editMoved) {
					finishEdit(handle);
				}
				return;
			}
			if (tool == Clipping.TOOL_SURFACE_ERASER) {
				iso.endRemoval();
				return;
			}
			if (tool == Clipping.TOOL_STRAIGHT) {
				if (straightDrag && !Double.isNaN(x) && Math.hypot(x - pressX, y - pressY) > 4) {
					pickAs(POINT_STRAIGHT, clipping.rayAt(x, y));
				}
				straightDrag = false;
				return;
			}
			if (tool == Clipping.TOOL_FREEHAND) {
				closeArea();
			} else if (tool == Clipping.TOOL_VOLUME) {
				if (moved) {
					closeArea();
				} else {
					synchronized (Measurement3d.this) {
						drawing = null;
					}
					objectVolume(pressHit);
				}
			}
		}
	}

	/* A point of a measurement which can be moved: a point (index) or a control point of an area */
	private static final class Handle {
		int point = -1;
		int area = -1;
		int control = -1;
	}

	/*
	 * The nearest point of a finished measurement (lines, angles, points, the
	 * control points of polygons and freehand areas) at the window position
	 * (within 8 points) or null
	 */
	private Handle findHandle(double x, double y, boolean onlySelected) {
		Clipping.View view = clipping.view();
		if (view == null) {
			return null;
		}
		synchronized (this) {
			if (drawing != null) {
				return null;
			}
			double best = 8 * lastPixelScale;
			Handle h = null;
			for (int i = 0; i < points.size(); i++) {
				double[] p = points.get(i);
				/* Not the line which is drawn; with a tool only the selected measurement */
				if (kindOf(p) != POINT_SINGLE && pathOf(p) == path) {
					continue;
				}
				if (onlySelected && i != selectedPoint && !(pathOf(p) == selectedPath && kindOf(p) == selectedKind
						&& kindOf(p) != POINT_SINGLE)) {
					continue;
				}
				double[] w = window2(view, p);
				double d = w == null ? Double.MAX_VALUE : Math.hypot(w[0] - x, w[1] - y);
				if (d <= best && !isBehind(w, p)) {
					best = d;
					h = new Handle();
					h.point = i;
				}
			}
			for (int i = 0; i < areas.size(); i++) {
				Area a = areas.get(i);
				if ((a.type != AREA_POLYGON && a.type != AREA_FREEHAND) || (onlySelected && i != selectedArea)) {
					continue;
				}
				for (int c = 0; c < a.controls.size(); c++) {
					double[] w = window2(view, a.controls.get(c));
					double d = w == null ? Double.MAX_VALUE : Math.hypot(w[0] - x, w[1] - y);
					if (d <= best && !isBehind(w, a.controls.get(c))) {
						best = d;
						h = new Handle();
						h.area = i;
						h.control = c;
					}
				}
			}
			return h;
		}
	}

	/*
	 * The measurement at a window position (not only at a handle): a polygon or
	 * freehand area which contains the position (the smallest one if they overlap)
	 * or a line or an angle near the position (within 6 points). Null if none.
	 */
	private Handle findMeasurement(double x, double y) {
		Clipping.View view = clipping.view();
		if (view == null) {
			return null;
		}
		synchronized (this) {
			if (drawing != null) {
				return null;
			}
			/* A line or an angle near the position (the lines are thin, they have priority) */
			double best = 6 * lastPixelScale;
			Handle h = null;
			for (int i = 1; i < points.size(); i++) {
				double[] p = points.get(i - 1), q = points.get(i);
				int kind = kindOf(q);
				/* Two points of the same line (not the line which is drawn) */
				if (kind == POINT_SINGLE || kindOf(p) != kind || pathOf(p) != pathOf(q) || pathOf(q) == path) {
					continue;
				}
				double d = segmentDistance(x, y, window2(view, p), window2(view, q));
				if (d <= best && !(isBehind(window2(view, p), p) && isBehind(window2(view, q), q))) {
					best = d;
					h = new Handle();
					h.point = i;
				}
			}
			if (h != null) {
				return h;
			}
			/* An area which contains the position */
			double smallest = Double.MAX_VALUE;
			for (int i = 0; i < areas.size(); i++) {
				Area a = areas.get(i);
				if (a.type != AREA_POLYGON && a.type != AREA_FREEHAND) {
					continue;
				}
				List<double[]> boundary = a.hits.size() >= 3 ? a.hits : a.controls;
				if (boundary.size() < 3) {
					continue;
				}
				double[] xs = new double[boundary.size()], ys = new double[boundary.size()];
				boolean visible = true;
				for (int k = 0; k < boundary.size() && visible; k++) {
					double[] w = window2(view, boundary.get(k));
					if (w == null) {
						visible = false;
					} else {
						xs[k] = w[0];
						ys[k] = w[1];
					}
				}
				if (!visible || !containsPoint(xs, ys, x, y) || areBehind(view, boundary)) {
					continue;
				}
				double size = Math.abs(polygonArea(xs, ys));
				if (size < smallest) {
					smallest = size;
					h = new Handle();
					h.area = i;
				}
			}
			return h;
		}
	}

	/* True if a polygon (window positions) contains the position (even-odd rule) */
	private static boolean containsPoint(double[] xs, double[] ys, double x, double y) {
		boolean inside = false;
		for (int i = 0, j = xs.length - 1; i < xs.length; j = i++) {
			if ((ys[i] > y) != (ys[j] > y) && x < (xs[j] - xs[i]) * (y - ys[i]) / (ys[j] - ys[i]) + xs[i]) {
				inside = !inside;
			}
		}
		return inside;
	}

	/* The signed area of a polygon (window positions) */
	private static double polygonArea(double[] xs, double[] ys) {
		double sum = 0;
		for (int i = 0, j = xs.length - 1; i < xs.length; j = i++) {
			sum += xs[j] * ys[i] - xs[i] * ys[j];
		}
		return sum / 2;
	}

	/* The distance of a window position to a segment of window positions */
	private static double segmentDistance(double x, double y, double[] a, double[] b) {
		if (a == null || b == null) {
			return Double.MAX_VALUE;
		}
		double dx = b[0] - a[0], dy = b[1] - a[1];
		double len = dx * dx + dy * dy;
		double t = len > 0 ? Math.max(0, Math.min(1, ((x - a[0]) * dx + (y - a[1]) * dy) / len)) : 0;
		return Math.hypot(a[0] + t * dx - x, a[1] + t * dy - y);
	}

	/*
	 * Inserts a point on the surface at the window position into the selected
	 * segmented line, polygon or freehand area (between the two points of the
	 * nearest segment) and measures it again. Returns false if no line or area is
	 * selected or the position is not on the surface.
	 */
	private boolean insertPoint(double x, double y, double[][] ray) {
		Clipping.View view = clipping.view();
		int area, linePath, lineKind;
		synchronized (this) {
			area = selectedArea;
			linePath = selectedPath;
			lineKind = selectedKind;
		}
		if (view == null || ray == null || (area < 0 && (linePath < 0 || lineKind != POINT_LINE))) {
			return false;
		}
		Hit hit = surfaceHit(ray);
		double[] position = hit != null ? hit.point : area < 0 ? volumeHit(ray) : null;
		if (position == null) {
			return false;
		}
		if (area >= 0) {
			Area a;
			synchronized (this) {
				if (area >= areas.size()) {
					return false;
				}
				a = areas.get(area);
				int n = a.controls.size(), best = -1;
				double bestDistance = Double.MAX_VALUE;
				for (int i = 0; i < n; i++) {
					double d = segmentDistance(x, y, window2(view, a.controls.get(i)), window2(view, a.controls.get((i + 1) % n)));
					if (d < bestDistance) {
						bestDistance = d;
						best = i;
					}
				}
				if (best < 0) {
					return false;
				}
				a.controls.add(best + 1, position);
				a.controlTriangles.add(best + 1, new int[] { hit.full, hit.display });
				if (!a.spline) {
					a.hits.clear();
					a.hits.addAll(a.controls);
				}
				Handle h = new Handle();
				h.area = area;
				h.control = best + 1;
				activeHandle = h;
			}
			if (measureArea(a, true)) {
				refreshAreaTable();
			}
			return true;
		}
		synchronized (this) {
			int[] idx = pathIndices(linePath, POINT_LINE);
			if (idx.length < 2) {
				return false;
			}
			int best = -1;
			double bestDistance = Double.MAX_VALUE;
			for (int i = 0; i + 1 < idx.length; i++) {
				double d = segmentDistance(x, y, window2(view, points.get(idx[i])), window2(view, points.get(idx[i + 1])));
				if (d < bestDistance) {
					bestDistance = d;
					best = i;
				}
			}
			double[] reference = points.get(idx[best]);
			double[] p = java.util.Arrays.copyOf(position, reference.length);
			for (int j = 7; j < reference.length; j++) {
				p[j] = reference[j];
			}
			int at = idx[best] + 1;
			points.add(at, p);
			pointTriangles.add(at, hit != null ? highlight(iso.getMeasureData(), hit) : null);
			pointDrapes.add(at, null);
			Handle h = new Handle();
			h.point = at;
			activeHandle = h;
		}
		rebuildLine(linePath, POINT_LINE, 1, Integer.MAX_VALUE);
		refreshPointTable();
		return true;
	}

	/**
	 * Deletes the active point of the selected measurement (the last pressed or
	 * added point) or, if whole is true, the selected measurement. A line, a
	 * polygon or a freehand area with too few points (a straight line, an angle)
	 * is deleted. The measurement is measured again and the tables are updated.
	 *
	 * @param whole true deletes the selected measurement
	 */
	public void deleteSelected(boolean whole) {
		Area remeasure = null;
		int linePath = -1;
		boolean pointsChanged = false, areasChanged = false;
		synchronized (this) {
			Handle h = activeHandle;
			if (selectedArea >= 0 && selectedArea < areas.size()) {
				Area a = areas.get(selectedArea);
				if (!whole && h != null && h.area == selectedArea && a.controls.size() > 3) {
					a.controls.remove(h.control);
					a.controlTriangles.remove(h.control);
					if (!a.spline) {
						a.hits.clear();
						a.hits.addAll(a.controls);
					}
					activeHandle = null;
					remeasure = a;
				} else {
					areas.remove(selectedArea);
					clearSelection();
				}
				areasChanged = true;
			} else if (selectedPoint >= 0 && selectedPoint < points.size()) {
				removePoints(new int[] { selectedPoint });
				clearSelection();
				pointsChanged = true;
			} else if (selectedPath >= 0) {
				int[] idx = pathIndices(selectedPath, selectedKind);
				if (!whole && h != null && h.point >= 0 && selectedKind == POINT_LINE && idx.length > 2) {
					removePoints(new int[] { h.point });
					activeHandle = null;
					linePath = selectedPath;
				} else {
					removePoints(idx);
					clearSelection();
				}
				pointsChanged = idx.length > 0;
			}
		}
		if (remeasure != null) {
			measureArea(remeasure, true);
		}
		if (areasChanged) {
			refreshAreaTable();
		}
		if (linePath >= 0) {
			rebuildLine(linePath, POINT_LINE, 1, Integer.MAX_VALUE);
		}
		if (pointsChanged) {
			refreshPointTable();
		}
	}

	/* Removes points (indices of the list of points) */
	private synchronized void removePoints(int[] indices) {
		int[] sorted = indices.clone();
		java.util.Arrays.sort(sorted);
		for (int i = sorted.length - 1; i >= 0; i--) {
			int k = sorted[i];
			if (k >= 0 && k < points.size()) {
				points.remove(k);
				pointTriangles.remove(k);
				pointDrapes.remove(k);
			}
		}
	}

	/*
	 * A selected row of the sheet "3D Areas" or "3D Points" selects the
	 * measurement in the 3D view (like the rows of the objects)
	 */
	private void addMeasurementSelection(Grid grid, boolean areaSheet) {
		if (grid == null) {
			return;
		}
		/* The sheet closed: its measurements are removed; rows removed: their measurements */
		grid.setData(RTable.SHEET_CLOSED, (Runnable) () -> closeSheet(grid, areaSheet));
		grid.setData(RTable.ROWS_REMOVED, (java.util.function.Consumer<int[]>) rows -> deleteRows(areaSheet, rows));
		grid.addListener(SWT.Selection, _ -> {
			org.eclipse.swt.graphics.Point[] cells = grid.getCellSelection();
			if (cells.length == 0) {
				return;
			}
			int row = cells[0].y;
			synchronized (Measurement3d.this) {
				clearSelection();
				if (areaSheet) {
					if (row < areas.size()) {
						selectedArea = row;
					}
				} else if (row < points.size()) {
					double[] p = points.get(row);
					if (kindOf(p) == POINT_SINGLE) {
						selectedPoint = row;
					} else {
						selectedPath = pathOf(p);
						selectedKind = kindOf(p);
					}
				}
			}
		});
	}

	/*
	 * The sheet "3D Points" or "3D Areas" has been closed: its measurements are
	 * removed (the next measurement creates the sheet again)
	 */
	private void closeSheet(Grid grid, boolean areaSheet) {
		synchronized (this) {
			if (areaSheet) {
				if (areaGrid != grid) {
					return;
				}
				areas.clear();
				drawing = null;
				areaGrid = null;
			} else {
				if (pointGrid != grid) {
					return;
				}
				points.clear();
				pointTriangles.clear();
				pointDrapes.clear();
				path++;
				pointGrid = null;
			}
			clearSelection();
		}
	}

	/*
	 * Rows of the sheet "3D Points" or "3D Areas" have been removed (Edit - Remove
	 * Rows): the measurements of the rows are removed and the sheet is shown again.
	 * A point of a segmented line is removed from the line (a line with fewer
	 * than 2 points as a whole), a point of a straight line or an angle removes the
	 * straight line or the angle.
	 */
	private void deleteRows(boolean areaSheet, int[] rows) {
		if (rows == null || rows.length == 0) {
			return;
		}
		java.util.Set<Integer> rebuild = new java.util.TreeSet<>();
		synchronized (this) {
			clearSelection();
			if (areaSheet) {
				int[] sorted = rows.clone();
				java.util.Arrays.sort(sorted);
				for (int i = sorted.length - 1; i >= 0; i--) {
					if (sorted[i] >= 0 && sorted[i] < areas.size() && (i == sorted.length - 1 || sorted[i] != sorted[i + 1])) {
						areas.remove(sorted[i]);
					}
				}
			} else {
				java.util.Set<Integer> remove = new java.util.TreeSet<>();
				for (int row : rows) {
					if (row < 0 || row >= points.size()) {
						continue;
					}
					double[] p = points.get(row);
					int kind = kindOf(p);
					if (kind == POINT_SINGLE || kind == POINT_LINE) {
						remove.add(row);
						if (kind == POINT_LINE) {
							rebuild.add(pathOf(p));
						}
					} else {
						for (int k : pathIndices(pathOf(p), kind)) {
							remove.add(k);
						}
					}
				}
				/* A segmented line with fewer than 2 points is removed as a whole */
				for (java.util.Iterator<Integer> it = rebuild.iterator(); it.hasNext();) {
					int linePath = it.next();
					int[] idx = pathIndices(linePath, POINT_LINE);
					int left = 0;
					for (int k : idx) {
						if (!remove.contains(k)) {
							left++;
						}
					}
					if (left < 2) {
						for (int k : idx) {
							remove.add(k);
						}
						it.remove();
					}
				}
				removePoints(remove.stream().mapToInt(Integer::intValue).toArray());
			}
		}
		if (areaSheet) {
			refreshAreaTable();
		} else {
			for (int linePath : rebuild) {
				rebuildLine(linePath, POINT_LINE, 1, Integer.MAX_VALUE);
			}
			refreshPointTable();
		}
	}

	/* The row of the selected measurement in its sheet (a line: the row of its last point) */
	private void selectRowOfSelection() {
		Grid grid;
		int row = -1;
		synchronized (this) {
			if (selectedArea >= 0) {
				grid = areaGrid;
				row = selectedArea;
			} else if (selectedPoint >= 0) {
				grid = pointGrid;
				row = selectedPoint;
			} else if (selectedPath >= 0) {
				grid = pointGrid;
				int[] idx = pathIndices(selectedPath, selectedKind);
				row = idx.length > 0 ? idx[idx.length - 1] : -1;
			} else {
				return;
			}
		}
		if (grid != null && row >= 0) {
			selectTableRow(grid, row);
		}
	}

	/* Selects the measurement of a handle (highlighted with its handles) */
	private synchronized void select(Handle h) {
		clearSelection();
		activeHandle = h;
		if (h.area >= 0) {
			selectedArea = h.area;
		} else if (h.point >= 0 && h.point < points.size()) {
			double[] p = points.get(h.point);
			if (kindOf(p) == POINT_SINGLE) {
				selectedPoint = h.point;
			} else {
				selectedPath = pathOf(p);
				selectedKind = kindOf(p);
			}
		}
	}

	private void clearSelection() {
		activeHandle = null;
		selectedArea = -1;
		selectedPoint = -1;
		selectedPath = -1;
		selectedKind = -1;
	}

	/* Moves a handle to the surface (or the volume) along the view ray; false if not on the surface */
	private boolean moveHandle(Handle h, double[][] ray) {
		if (ray == null) {
			return false;
		}
		Hit hit = surfaceHit(ray);
		double[] position;
		int[][] highlight = null;
		if (hit != null) {
			position = hit.point;
			highlight = highlight(iso.getMeasureData(), hit);
		} else {
			position = volumeHit(ray);
			if (position == null || h.area >= 0) {
				return false;
			}
		}
		if (h.area >= 0) {
			synchronized (this) {
				Area a = areas.get(h.area);
				a.controls.set(h.control, position);
				a.controlTriangles.set(h.control, new int[] { hit.full, hit.display });
				if (!a.spline) {
					a.hits.clear();
					a.hits.addAll(a.controls);
				}
			}
			return true;
		}
		int kind, pathId, k = 0;
		synchronized (this) {
			double[] old = points.get(h.point);
			double[] p = java.util.Arrays.copyOf(position, old.length);
			for (int j = 7; j < old.length; j++) {
				p[j] = old[j];
			}
			points.set(h.point, p);
			pointTriangles.set(h.point, highlight);
			kind = kindOf(p);
			pathId = pathOf(p);
			int[] idx = pathIndices(pathId, kind);
			for (int i = 0; i < idx.length; i++) {
				if (idx[i] == h.point) {
					k = i;
				}
			}
		}
		/* The segments to and from the point (a spline: also the next ones) */
		if (kind == POINT_LINE || kind == POINT_STRAIGHT) {
			rebuildLine(pathId, kind, k - 1, k + 2);
		}
		return true;
	}

	/* The measurement of a moved handle again (in the current view) and the tables */
	private void finishEdit(Handle h) {
		if (h.area >= 0) {
			Area a;
			synchronized (this) {
				a = h.area < areas.size() ? areas.get(h.area) : null;
			}
			if (a != null && measureArea(a, true)) {
				refreshAreaRow(h.area);
			}
		} else {
			refreshPointTable();
		}
	}

	/* Shows the changed values of all points in the table "3D Points" */
	private void refreshPointTable() {
		List<double[]> rows = getPoints();
		List<String> types = getPointTypes();
		PlatformUI.getWorkbench().getDisplay().asyncExec(() -> {
			if (pointGrid == null || pointGrid.isDisposed()) {
				return;
			}
			/* Points added or deleted: all rows again */
			if (pointGrid.getItemCount() != rows.size()) {
				pointGrid.disposeAllItems();
				for (int i = 0; i < rows.size(); i++) {
					new GridItem(pointGrid, SWT.NONE);
				}
			}
			for (int i = 0; i < rows.size(); i++) {
				String[] text = pointText(i + 1, rows.get(i), types.get(i));
				GridItem item = pointGrid.getItem(i);
				for (int k = 0; k < text.length; k++) {
					item.setText(k, text[k]);
				}
			}
		});
	}

	/* Shows all areas in the table "3D Areas" again (areas or points added or deleted) */
	private void refreshAreaTable() {
		List<String[]> rows = new ArrayList<>();
		synchronized (this) {
			for (int i = 0; i < areas.size(); i++) {
				rows.add(areaText(i + 1, areas.get(i).row, areas.get(i).spline));
			}
		}
		PlatformUI.getWorkbench().getDisplay().asyncExec(() -> {
			if (areaGrid == null || areaGrid.isDisposed()) {
				return;
			}
			if (areaGrid.getItemCount() != rows.size()) {
				areaGrid.disposeAllItems();
				for (int i = 0; i < rows.size(); i++) {
					new GridItem(areaGrid, SWT.NONE);
				}
			}
			for (int i = 0; i < rows.size(); i++) {
				GridItem item = areaGrid.getItem(i);
				String[] text = rows.get(i);
				for (int k = 0; k < text.length; k++) {
					item.setText(k, text[k]);
				}
			}
		});
	}

	/* Shows the changed values of an area in the table "3D Areas" */
	private void refreshAreaRow(int index) {
		String[] text;
		synchronized (this) {
			Area a = areas.get(index);
			text = areaText(index + 1, a.row, a.spline);
		}
		PlatformUI.getWorkbench().getDisplay().asyncExec(() -> {
			if (areaGrid == null || areaGrid.isDisposed() || index >= areaGrid.getItemCount()) {
				return;
			}
			GridItem item = areaGrid.getItem(index);
			for (int k = 0; k < text.length; k++) {
				item.setText(k, text[k]);
			}
		});
	}

	/* The radius of the surface eraser (points of the screen) */
	private volatile double eraserRadius = 12;

	/** Returns the radius of the surface eraser (points of the screen). */
	public double getEraserRadius() {
		return eraserRadius;
	}

	/** Sets the radius of the surface eraser (points of the screen, 1 - 200). */
	public void setEraserRadius(double radius) {
		eraserRadius = Math.max(1, Math.min(200, radius));
	}

	/*
	 * Removes the visible surface under the eraser: the triangles connected with
	 * the hit triangle within the radius around the hit (the radius of the brush in
	 * the window at the depth of the hit), of the measured and the displayed
	 * surface
	 */
	/* The surface at the start of a stroke of the eraser (the removed triangles of the display and the measured surface) */
	private IsoSurface.MeasureData strokeDisplay, strokeFull;

	private void beginStroke() {
		IsoSurface.MeasureData display = iso.getMeasureData(), full = iso.getMeasurementData();
		strokeDisplay = display == null ? null : display.withHidden(display.hidden == null ? null : (java.util.BitSet) display.hidden.clone());
		strokeFull = full == null ? null : full == display ? strokeDisplay
				: full.withHidden(full.hidden == null ? null : (java.util.BitSet) full.hidden.clone());
	}

	private void eraseAt(double x, double y, double[][] ray) {
		IsoSurface.MeasureData display = strokeDisplay, full = strokeFull;
		IsoSurface.MeasureData nowDisplay = iso.getMeasureData();
		/* A new surface (e.g., computed again): the state now */
		if (display == null || nowDisplay == null || display.triangles != nowDisplay.triangles) {
			beginStroke();
			display = strokeDisplay;
			full = strokeFull;
		}
		if (ray == null || display == null || display.vertices == null) {
			return;
		}
		/* The hit of the surface which was visible at the start of the stroke (not through the new hole) */
		double[] extent = displayedExtent();
		if (extent == null) {
			return;
		}
		Clipping.Region region = clipping.getRegion(extent, HeightMaps.isFlipVertically());
		IsoSurface.MeasureData mf = full != null ? full : display;
		double[] hitFull = intersect(mf, ray, region, null);
		if (hitFull == null) {
			return;
		}
		double[] hitDisplay = display == mf ? hitFull : intersect(display, ray, region, null);
		Hit h = new Hit();
		double ox = ray[0][0] * mf.nx - 0.5, oy = ray[0][1] * mf.ny - 0.5, oz = ray[0][2] * mf.nz - 0.5;
		double ddx = (ray[1][0] - ray[0][0]) * mf.nx, ddy = (ray[1][1] - ray[0][1]) * mf.ny, ddz = (ray[1][2] - ray[0][2]) * mf.nz;
		h.point = new double[] { (ox + ddx * hitFull[1] + 0.5) / mf.nx, (oy + ddy * hitFull[1] + 0.5) / mf.ny, (oz + ddz * hitFull[1] + 0.5) / mf.nz };
		h.full = (int) hitFull[0];
		h.display = hitDisplay != null ? (int) hitDisplay[0] : -1;
		double[][] side = clipping.rayAt(x + eraserRadius * lastPixelScale, y);
		if (side == null) {
			return;
		}
		/* The brush radius at the depth of the hit (relative positions) */
		double[] a0 = ray[0], a1 = ray[1], p = h.point;
		double dx = a1[0] - a0[0], dy = a1[1] - a0[1], dz = a1[2] - a0[2];
		double t = ((p[0] - a0[0]) * dx + (p[1] - a0[1]) * dy + (p[2] - a0[2]) * dz) / (dx * dx + dy * dy + dz * dz);
		double[] q = { side[0][0] + (side[1][0] - side[0][0]) * t, side[0][1] + (side[1][1] - side[0][1]) * t,
				side[0][2] + (side[1][2] - side[0][2]) * t };
		java.util.Set<Long> keys = new java.util.HashSet<>();
		keys.addAll(brushKeys(mf, h.full, p, q));
		if (display != mf && h.display >= 0) {
			keys.addAll(brushKeys(display, h.display, p, q));
		}
		iso.removeSurface(keys);
	}

	/* The keys of the triangles of a mesh connected with the start triangle within the radius |q - p| around p */
	private java.util.Set<Long> brushKeys(IsoSurface.MeasureData m, int start, double[] p, double[] q) {
		if (m == null || start < 0 || m.triangles == null || start * 3 >= m.triangles.length) {
			return java.util.Collections.emptySet();
		}
		float[] v = m.vertices;
		int[] t = m.triangles;
		/* In voxel coordinates of the mesh */
		double px = p[0] * m.nx - 0.5, py = p[1] * m.ny - 0.5, pz = p[2] * m.nz - 0.5;
		double qx = q[0] * m.nx - 0.5, qy = q[1] * m.ny - 0.5, qz = q[2] * m.nz - 0.5;
		double r2 = (qx - px) * (qx - px) + (qy - py) * (qy - py) + (qz - pz) * (qz - pz);
		int[][] inc = incidence(m);
		int[] startOf = inc[0], incident = inc[1];
		java.util.BitSet visited = new java.util.BitSet(t.length / 3);
		java.util.ArrayDeque<Integer> queue = new java.util.ArrayDeque<>();
		List<Integer> found = new ArrayList<>();
		visited.set(start);
		queue.add(start);
		java.util.BitSet hidden = m.hidden;
		while (!queue.isEmpty()) {
			int k = queue.poll();
			found.add(k);
			for (int c = 0; c < 3; c++) {
				int vertex = t[k * 3 + c];
				for (int j = startOf[vertex]; j < startOf[vertex + 1]; j++) {
					int nb = incident[j];
					if (visited.get(nb) || (hidden != null && hidden.get(nb))) {
						continue;
					}
					visited.set(nb);
					double cx = 0, cy = 0, cz = 0;
					for (int e = 0; e < 3; e++) {
						int a = t[nb * 3 + e] * 3;
						cx += v[a] / 3.0;
						cy += v[a + 1] / 3.0;
						cz += v[a + 2] / 3.0;
					}
					if ((cx - px) * (cx - px) + (cy - py) * (cy - py) + (cz - pz) * (cz - pz) <= r2) {
						queue.add(nb);
					}
				}
			}
		}
		return iso.removalKeys(v, t, m.nx, m.ny, m.nz, found.stream().mapToInt(Integer::intValue).toArray());
	}

	/* The triangles of each vertex of a mesh (cached for the last meshes) */
	private final java.util.Map<int[], int[][]> incidenceCache = new java.util.IdentityHashMap<>();

	private synchronized int[][] incidence(IsoSurface.MeasureData m) {
		int[][] cached = incidenceCache.get(m.triangles);
		if (cached != null) {
			return cached;
		}
		int[] t = m.triangles;
		int nv = m.vertices.length / 3;
		int[] start = new int[nv + 1];
		for (int i : t) {
			start[i + 1]++;
		}
		for (int i = 0; i < nv; i++) {
			start[i + 1] += start[i];
		}
		int[] fill = start.clone();
		int[] incident = new int[t.length];
		for (int i = 0; i < t.length; i++) {
			incident[fill[t[i]]++] = i / 3;
		}
		if (incidenceCache.size() > 2) {
			incidenceCache.clear();
		}
		int[][] result = { start, incident };
		incidenceCache.put(t, result);
		return result;
	}

	/**
	 * Removes the surface of the selected area (else of the last measured area
	 * with a surface: a polygon, a freehand area, an object or a cavity) from the
	 * displayed iso surface: the surface is cut open (e.g., to measure inside of
	 * an object). The removed parts are kept when the surface is computed again;
	 * see IsoSurface.undoRemoval, redoRemoval and restoreSurface. The measurement
	 * of the objects uses the complete surface. If the surface of the selected area
	 * is already removed: the last area measured after it (e.g., inside, through
	 * the opening).
	 *
	 * @return true if a part of the surface has been removed
	 */
	public boolean removeAreaSurface() {
		Area selected = null, last = null;
		synchronized (this) {
			if (selectedArea >= 0 && selectedArea < areas.size()) {
				selected = areas.get(selectedArea);
			}
			int first = selected != null ? selectedArea + 1 : 0;
			for (int i = areas.size() - 1; i >= first && last == null; i--) {
				Area b = areas.get(i);
				if ((b.fullTriangles != null && b.fullTriangles.length > 0) || (b.displayTriangles != null && b.displayTriangles.length > 0)) {
					last = b;
				}
			}
		}
		return removeSurfaceOf(selected) || removeSurfaceOf(last);
	}

	/* Removes the surface of an area; false if it has none (e.g., the mesh has changed) or if it is already removed */
	private boolean removeSurfaceOf(Area a) {
		if (a == null) {
			return false;
		}
		IsoSurface.MeasureData display = iso.getMeasureData(), full = iso.getMeasurementData();
		java.util.Set<Long> keys = new java.util.HashSet<>();
		if (full != null && a.fullTriangles != null && a.fullMesh == full.triangles) {
			keys.addAll(iso.removalKeys(full.vertices, full.triangles, full.nx, full.ny, full.nz, a.fullTriangles));
		}
		if (display != null && a.displayTriangles != null && a.displayMesh == display.triangles) {
			keys.addAll(iso.removalKeys(display.vertices, display.triangles, display.nx, display.ny, display.nz, a.displayTriangles));
		}
		return iso.removeSurface(keys);
	}

	/* The number of points of the kind in the current line */
	private synchronized int pointCount(int kind) {
		int count = 0;
		for (double[] q : points) {
			if (pathOf(q) == path && kindOf(q) == kind) {
				count++;
			}
		}
		return count;
	}

	/* A point of the kind (see POINT_LINE) */
	private void pickAs(int kind, double[][] ray) {
		if (ray == null) {
			return;
		}
		synchronized (this) {
			pointKind = kind;
		}
		try {
			pick(ray);
		} finally {
			synchronized (this) {
				pointKind = 0;
			}
		}
	}

	/* A new tool: an unfinished area is removed, a line ends */
	private void toolChanged() {
		int tool = clipping.getTool();
		/*
		 * Switched off (e.g., to rotate the view) and on again: an unfinished line or
		 * polygon is continued; only another measurement tool starts a new one
		 */
		if (!Clipping.isMeasureTool(tool)) {
			return;
		}
		synchronized (this) {
			if (tool != lastTool) {
				lastTool = tool;
				drawing = null;
				path++;
				/* Another measurement tool: a selection of another type ends (its handles are not moved by the new tool) */
				if (!selectionFits(tool)) {
					clearSelection();
				}
			}
		}
	}

	/* True if the selected measurement is made with the tool (its handles can be moved with the tool) */
	private boolean selectionFits(int tool) {
		if (selectedArea >= 0 && selectedArea < areas.size()) {
			int type = areas.get(selectedArea).type;
			return (type == AREA_POLYGON && tool == Clipping.TOOL_POLYGON) || (type == AREA_FREEHAND && tool == Clipping.TOOL_FREEHAND);
		}
		if (selectedPoint >= 0) {
			return tool == Clipping.TOOL_POINT;
		}
		if (selectedPath >= 0) {
			return (selectedKind == POINT_LINE && tool == Clipping.TOOL_PICK) || (selectedKind == POINT_STRAIGHT && tool == Clipping.TOOL_STRAIGHT)
					|| (selectedKind == POINT_ANGLE && tool == Clipping.TOOL_ANGLE);
		}
		return true;
	}

	/* A click of the polygon tool: a corner, a double-click (or a click on the first corner) closes the polygon */
	private void polygonClick(double x, double y, double[][] ray, int clickCount) {
		if (clickCount >= 2) {
			closeArea();
			return;
		}
		Hit h = surfaceHit(ray);
		if (h == null) {
			return;
		}
		Area a;
		float scale;
		synchronized (this) {
			if (drawing == null || drawing.type != AREA_POLYGON) {
				drawing = new Area(AREA_POLYGON);
			}
			a = drawing;
			scale = lastPixelScale;
		}
		if (a.hits.size() >= 3) {
			Clipping.View view = clipping.view();
			double[] f = a.hits.get(0);
			double[] first = view == null ? null : view.window(f[0], f[1], f[2]);
			if (first != null && Math.hypot(first[0] - x, first[1] - y) <= 10 * scale) {
				closeArea();
				return;
			}
		}
		addSample(Double.NaN, Double.NaN, h);
	}

	/* Adds a mouse position (NaN: none) and a point on the surface (null: none) to the drawn area */
	private synchronized void addSample(double x, double y, Hit h) {
		if (drawing == null) {
			return;
		}
		if (!Double.isNaN(x)) {
			drawing.outline.add(new double[] { x, y });
		}
		if (h != null) {
			drawing.hits.add(h.point);
			drawing.hitTriangles.add(new int[] { h.full, h.display });
			drawing.displayMesh = h.displayMesh;
		}
	}

	/*
	 * Closes the drawn area: the outline in the window (the corners of a polygon in
	 * the current view, else the mouse positions), the surface inside of the
	 * outline, the perimeter, the flat area of the polygon and the volume inside
	 * of the outline!
	 */
	private void closeArea() {
		Area a;
		synchronized (this) {
			a = drawing;
			drawing = null;
		}
		if (a == null) {
			return;
		}
		/* The points which can be edited (with a spline: the control points) */
		if (a.type == AREA_POLYGON || a.type == AREA_FREEHAND) {
			synchronized (this) {
				a.controls.addAll(a.hits);
				a.controlTriangles.addAll(a.hitTriangles);
				a.spline = fitSpline;
			}
			if (a.spline && a.type == AREA_FREEHAND) {
				reduceControls(a);
			}
		}
		if (!measureArea(a, a.spline)) {
			return;
		}
		synchronized (this) {
			areas.add(a);
			/* The new polygon or freehand area is selected (its handles can be moved) */
			clearSelection();
			if (a.type == AREA_POLYGON || a.type == AREA_FREEHAND) {
				selectedArea = areas.size() - 1;
			}
		}
		showArea(a);
	}

	/*
	 * The control points of a freehand area for a spline: about every 15 pixels
	 * of the outline in the current view (at least 4 points)
	 */
	private void reduceControls(Area a) {
		Clipping.View view = clipping.view();
		synchronized (this) {
			if (view == null || a.controls.size() < 8) {
				return;
			}
			List<double[]> keep = new ArrayList<>();
			List<int[]> keepTriangles = new ArrayList<>();
			double[] last = null;
			double step = 15 * lastPixelScale;
			for (int i = 0; i < a.controls.size(); i++) {
				double[] c = a.controls.get(i);
				double[] w = window2(view, c);
				if (w == null) {
					continue;
				}
				if (last == null || Math.hypot(w[0] - last[0], w[1] - last[1]) >= step) {
					keep.add(c);
					keepTriangles.add(a.controlTriangles.get(i));
					last = w;
				}
			}
			if (keep.size() >= 4) {
				a.controls.clear();
				a.controls.addAll(keep);
				a.controlTriangles.clear();
				a.controlTriangles.addAll(keepTriangles);
			}
		}
	}

	/*
	 * Measures an area in the current view: the outline in the window (the
	 * mouse positions of a new freehand area or of a volume outline, else the
	 * control points in the current view, a closed spline through them), the
	 * surface inside of the outline, the perimeter, the flat area of the polygon
	 * and the volume inside of the outline. Returns false if the area cannot be
	 * measured.
	 */
	private boolean measureArea(Area a, boolean fromControls) {
		Clipping.View view = clipping.view();
		IsoSurface.MeasureData full = iso.getMeasurementData(), display = iso.getMeasureData();
		if (view == null || full == null || display == null || full.vertices == null || display.vertices == null) {
			return false;
		}
		List<double[]> outline = new ArrayList<>();
		if (a.type == AREA_POLYGON || (a.type == AREA_FREEHAND && fromControls)) {
			List<double[]> controls;
			List<int[]> controlTriangles;
			synchronized (this) {
				controls = new ArrayList<>(a.controls);
				controlTriangles = new ArrayList<>(a.controlTriangles);
			}
			List<double[]> corners = new ArrayList<>();
			for (double[] c : controls) {
				double[] w = window2(view, c);
				if (w != null) {
					corners.add(w);
				}
			}
			if (a.spline && corners.size() >= 3) {
				/* The closed spline in the window and its points on the surface */
				outline = closedSpline(corners, 0.5 * lastPixelScale);
				SurfacePicker picker = new SurfacePicker(view, outline);
				List<double[]> hits = new ArrayList<>();
				List<int[]> triangles = new ArrayList<>(controlTriangles);
				for (double[] w : outline) {
					double[] h = picker.pick(w[0], w[1]);
					if (h != null) {
						hits.add(new double[] { h[0], h[1], h[2], h[0], h[1], h[2], 0 });
						triangles.add(new int[] { (int) h[3], -1 });
					}
				}
				synchronized (this) {
					a.hits.clear();
					a.hits.addAll(hits);
					a.hitTriangles.clear();
					a.hitTriangles.addAll(triangles);
				}
			} else {
				outline = corners;
				synchronized (this) {
					a.hits.clear();
					a.hits.addAll(controls);
					a.hitTriangles.clear();
					a.hitTriangles.addAll(controlTriangles);
				}
			}
		} else {
			outline.addAll(a.outline);
		}
		if (outline.size() < 3 || (a.type != AREA_OUTLINE && a.hits.isEmpty())) {
			return false;
		}
		OutlineMask mask = new OutlineMask(outline);
		int[] fullSeeds = seeds(a, 0), displaySeeds = seeds(a, 1);
		/* An outline without a point on the surface: all visible triangles inside */
		boolean connected = fullSeeds.length > 0;
		SurfaceRegion rf = surfaceRegion(full, view, mask, fullSeeds, connected);
		int[] displayTriangles = display.triangles == full.triangles ? rf.triangles
				: surfaceRegion(display, view, mask, displaySeeds, displaySeeds.length > 0).triangles;
		/* The perimeter and the flat area of the polygon of the points on the surface (calibrated) */
		double perimeter = Double.NaN, flat = Double.NaN;
		if (a.type != AREA_OUTLINE && a.hits.size() >= 2) {
			Scale s = scale();
			int n = a.hits.size();
			double[][] q = new double[n][];
			for (int i = 0; i < n; i++) {
				double[] h = a.hits.get(i);
				q[i] = new double[] { h[0] * s.sizeX, h[1] * s.sizeY, h[2] * s.sizeZ };
			}
			perimeter = 0;
			double ax = 0, ay = 0, az = 0;
			for (int i = 0; i < n; i++) {
				double[] p0 = q[i], p1 = q[(i + 1) % n];
				perimeter += Math.sqrt((p1[0] - p0[0]) * (p1[0] - p0[0]) + (p1[1] - p0[1]) * (p1[1] - p0[1])
						+ (p1[2] - p0[2]) * (p1[2] - p0[2]));
				ax += p0[1] * p1[2] - p0[2] * p1[1];
				ay += p0[2] * p1[0] - p0[0] * p1[2];
				az += p0[0] * p1[1] - p0[1] * p1[0];
			}
			flat = n >= 3 ? 0.5 * Math.sqrt(ax * ax + ay * ay + az * az) : Double.NaN;
		}
		double volumeInside = a.type == AREA_OUTLINE ? outlineVolume(full, view, mask) : Double.NaN;
		double object = !a.controls.isEmpty() ? a.controls.get(0)[6] : a.hits.isEmpty() ? 0 : a.hits.get(0)[6];
		int points = a.type == AREA_POLYGON || a.spline || fromControls ? a.controls.size() : outline.size();
		synchronized (this) {
			a.row = new double[] { a.type, points, perimeter, flat, rf.area, volumeInside, object };
			a.displayMesh = display.triangles;
			a.displayTriangles = displayTriangles;
			a.fullMesh = full.triangles;
			a.fullTriangles = rf.triangles;
			a.drape = null;
		}
		if (a.type == AREA_POLYGON && !a.spline) {
			drapePolygon(a, view, outline);
		}
		return true;
	}

	/*
	 * The sides of a polygon on the visible surface: the straight sides between the
	 * corners are partly inside of the object (hidden with the option to hide the
	 * selections behind the surface, see setHideBehind)
	 */
	private void drapePolygon(Area a, Clipping.View view, List<double[]> corners) {
		List<double[]> window = new ArrayList<>();
		double step = 2 * lastPixelScale, length = 0;
		int n = corners.size();
		for (int i = 0; i < n; i++) {
			double[] p = corners.get(i), q = corners.get((i + 1) % n);
			length += Math.hypot(q[0] - p[0], q[1] - p[1]);
		}
		step = Math.max(step, length / 4000);
		for (int i = 0; i < n; i++) {
			double[] p = corners.get(i), q = corners.get((i + 1) % n);
			int parts = Math.max(1, (int) Math.ceil(Math.hypot(q[0] - p[0], q[1] - p[1]) / step));
			for (int k = 0; k < parts; k++) {
				double f = k / (double) parts;
				window.add(new double[] { p[0] + (q[0] - p[0]) * f, p[1] + (q[1] - p[1]) * f });
			}
		}
		SurfacePicker picker = new SurfacePicker(view, window);
		List<double[]> path = new ArrayList<>();
		for (double[] w : window) {
			double[] hit = picker.pick(w[0], w[1]);
			if (hit != null) {
				path.add(hit);
			}
		}
		synchronized (this) {
			a.drape = path.size() >= 3 ? path : null;
			a.drapeCorners = new ArrayList<>(a.hits);
		}
	}

	/* The volume of the clicked object (measured if not measured before) */
	private void objectVolume(Hit h) {
		if (h == null) {
			return;
		}
		PyramidMeasure pyramid = pyramid();
		if (pyramid != null) {
			/* A lower level of a pyramid is displayed: the object at level 0 (in the background, it is read) */
			/* A Job: shown in the progress view (a long object is measured along its blocks) */
			org.eclipse.core.runtime.jobs.Job job = org.eclipse.core.runtime.jobs.Job.create("Volume Tool: Object at Level 0",
					(org.eclipse.core.runtime.ICoreRunnable) monitor -> pyramidObjectVolume(h, pyramid));
			job.schedule();
			return;
		}
		IsoSurface.MeasureData full = iso.getMeasurementData();
		if (full == null) {
			return;
		}
		boolean measured;
		synchronized (this) {
			measured = measuredData == full && measuredObject != null && objectRows != null;
		}
		/* Only measured (the object of the click): the objects are not shown with colors and numbers */
		if (!measured && measureIsoSurface(false, false) == null) {
			return;
		}
		int object;
		double[] row;
		int[] mesh, objectOfVertex;
		synchronized (this) {
			if (measuredObject == null || measuredData == null || objectRows == null) {
				return;
			}
			int[] t = measuredData.triangles;
			object = h.full >= 0 && h.full * 3 < t.length ? measuredObject[t[h.full * 3]] : 0;
			if (object < 1 || object > objectRows.length) {
				return;
			}
			row = objectRows[object - 1];
			mesh = objectMesh;
			objectOfVertex = vertexObject;
		}
		/*
		 * A click on an inner surface (the wall of a closed cavity, visible if the
		 * object is cut open with the clipping): the volume of the cavity
		 */
		IsoSurface.MeasureData md = full;
		int[] surface = connectedTriangles(md, h.full);
		double sx = md.stepX * md.pixelSize, sy = md.stepY * md.pixelSize, sz = md.stepZ * md.pixelSize;
		double signed = 0, surfaceArea = 0;
		float[] mv = md.vertices;
		int[] mt = md.triangles;
		for (int tri : surface) {
			int ia = mt[tri * 3] * 3, ib = mt[tri * 3 + 1] * 3, ic = mt[tri * 3 + 2] * 3;
			double ax = (mv[ia] + 0.5) * sx, ay = (mv[ia + 1] + 0.5) * sy, az = (mv[ia + 2] + 0.5) * sz;
			double bx = (mv[ib] + 0.5) * sx, by = (mv[ib + 1] + 0.5) * sy, bz = (mv[ib + 2] + 0.5) * sz;
			double cx = (mv[ic] + 0.5) * sx, cy = (mv[ic + 1] + 0.5) * sy, cz = (mv[ic + 2] + 0.5) * sz;
			signed += (ax * (by * cz - bz * cy) - ay * (bx * cz - bz * cx) + az * (bx * cy - by * cx)) / 6.0;
			double ux = bx - ax, uy = by - ay, uz = bz - az, wx = cx - ax, wy = cy - ay, wz = cz - az;
			double nx = uy * wz - uz * wy, ny = uz * wx - ux * wz, nz = ux * wy - uy * wx;
			surfaceArea += Math.sqrt(nx * nx + ny * ny + nz * nz) / 2;
		}
		if (signed < 0) {
			/* The free space of the cavity (option): without the objects which float in it */
			double cavityVolume = -signed;
			if (cavityFreeSpace) {
				cavityVolume = Math.max(0, cavityVolume - enclosedObjectsVolume(md, surface));
			}
			Area a = new Area(AREA_CAVITY);
			a.hits.add(h.point);
			a.insideOnly = h.backside;
			a.row = new double[] { AREA_CAVITY, 1, Double.NaN, Double.NaN, surfaceArea, cavityVolume, object };
			/* The wall of the measured surface (see removeAreaSurface) */
			a.fullMesh = mt;
			a.fullTriangles = surface;
			/* The displayed triangles of the cavity (the same mesh or the reduced display) */
			a.displayMesh = h.displayMesh;
			IsoSurface.MeasureData shown = null;
			if (h.displayMesh == mt) {
				a.displayTriangles = surface;
				shown = md;
			} else if (h.display >= 0) {
				IsoSurface.MeasureData display = iso.getMeasureData();
				if (display != null && display.triangles == h.displayMesh) {
					a.displayTriangles = connectedTriangles(display, h.display);
					shown = display;
				}
			}
			/* The objects which float in the cavity: included (whole cavity) or subtracted (free space) */
			if (shown != null && a.displayTriangles != null) {
				a.innerTriangles = enclosedObjects(shown, a.displayTriangles).triangles();
				a.innerSubtracted = cavityFreeSpace;
			}
			synchronized (this) {
				areas.add(a);
				/* The new measurement is the last one (not a former selected area, see removeAreaSurface) */
				clearSelection();
			}
			showArea(a);
			return;
		}
		/* The displayed triangles of the object */
		int[] objectTriangles = new int[mesh != null ? mesh.length / 3 : 0];
		int objectCount = 0;
		if (mesh != null && objectOfVertex != null) {
			for (int i = 0; i < mesh.length; i += 3) {
				if (objectOfVertex[mesh[i]] == object) {
					objectTriangles[objectCount++] = i / 3;
				}
			}
		}
		Area a = new Area(AREA_OBJECT);
		a.hits.add(h.point);
		a.insideOnly = h.backside;
		/*
		 * The volume of the material (the outer surface without the cavities) or, as
		 * an option, the filled volume (inside of the outer surface, the clicked one).
		 * The surface area of the same body: the material has the outer surface and
		 * the walls of its cavities (the table), the filled object only the outer
		 * surface
		 */
		boolean filled = objectFilled && signed > 0;
		double objectVolume = filled ? signed : row[0];
		double objectArea = filled ? surfaceArea : row[1];
		a.row = new double[] { AREA_OBJECT, 1, Double.NaN, Double.NaN, objectArea, objectVolume, object };
		a.displayMesh = mesh;
		a.displayTriangles = java.util.Arrays.copyOf(objectTriangles, objectCount);
		/*
		 * A measurement from outside: only the outer surface is displayed (nothing
		 * inside of the object, see the cavities)
		 */
		IsoSurface.MeasureData display = iso.getMeasureData();
		IsoSurface.MeasureData shown = mesh == full.triangles ? full : display != null && display.triangles == mesh ? display : null;
		if (shown != null) {
			/* The triangles of an object are whole surfaces: the outer ones from the cached surfaces */
			a.mainTriangles = surfaces(shown).outer(a.displayTriangles);
			if (filled) {
				/* Measured without the walls of its cavities: they stay if the surface is removed */
				a.displayTriangles = a.mainTriangles;
			}
		}
		/* The triangles of the measured surface (see removeAreaSurface) */
		a.fullMesh = mt;
		if (filled) {
			a.fullTriangles = surface;
		} else {
			synchronized (this) {
				if (measuredData != null && measuredData.triangles == mt && measuredObject != null) {
					int[] found = new int[mt.length / 3];
					int n = 0;
					for (int i = 0; i < mt.length; i += 3) {
						if (measuredObject[mt[i]] == object) {
							found[n++] = i / 3;
						}
					}
					a.fullTriangles = java.util.Arrays.copyOf(found, n);
				}
			}
		}
		synchronized (this) {
			areas.add(a);
			/* The new measurement is the last one (not a former selected area, see removeAreaSurface) */
			clearSelection();
		}
		showArea(a);
	}

	/*
	 * The volume and the surface area of the clicked object at level 0 of a
	 * pyramid: from the measured objects (if measured with the same settings),
	 * else only this object is measured (see PyramidMeasure.measureAt)
	 */
	private void pyramidObjectVolume(Hit h, PyramidMeasure pyramid) {
		IsoSurface.MeasureData display = iso.getMeasureData();
		/* A click on the wall of a cavity (a closed surface of the display with a negative volume) */
		int[] clicked = display != null && h.display >= 0 && display.triangles == h.displayMesh ? connectedTriangles(display, h.display) : null;
		if (clicked != null && signedVolume(display, clicked) < 0) {
			pyramidCavityVolume(h, pyramid, display, clicked);
			return;
		}
		double[] row = null;
		int object = 0;
		synchronized (this) {
			PyramidResult r = pyramidResult;
			if (r != null && r.key.equals(pyramid.key) && objectRows != null && vertexObject != null && objectMesh != null
					&& h.displayMesh == objectMesh && h.display >= 0 && h.display * 3 < objectMesh.length) {
				object = vertexObject[objectMesh[h.display * 3]];
				if (object >= 1 && object <= objectRows.length) {
					row = objectRows[object - 1];
				}
			}
		}
		if (row == null) {
			object = 0;
			IJ.showStatus("Measuring the object at level 0...");
			double[] f = pyramid.ds;
			int radius = (int) Math.ceil(2 * Math.max(f[0], Math.max(f[1], f[2])));
			/* The voxels of the part are held as bits, its blocks as floats: within a third of the free memory */
			Runtime rt = Runtime.getRuntime();
			long free = rt.maxMemory() - (rt.totalMemory() - rt.freeMemory());
			PyramidMeasure.ObjectResult o;
			try {
				o = pyramid.measureAt(h.point[3], h.point[4], h.point[5], radius, Math.max(1L << 20, free / 3 / 5));
			} catch (java.io.IOException e) {
				IJ.log("The full resolution of the pyramid could not be read: " + e.getMessage());
				return;
			}
			IJ.showStatus("");
			if (o == null) {
				IJ.showStatus("No object at level 0 (or too large for the memory: Measure Iso Surface Objects)");
				return;
			}
			row = o.row;
		}
		Area a = new Area(AREA_OBJECT);
		a.hits.add(h.point);
		a.insideOnly = h.backside;
		a.row = new double[] { AREA_OBJECT, 1, Double.NaN, Double.NaN, row[1], row[0], object };
		a.displayMesh = h.displayMesh;
		if (display != null && h.display >= 0 && display.triangles == h.displayMesh) {
			/* The displayed surface of the object (the lower level) */
			a.displayTriangles = connectedTriangles(display, h.display);
			a.mainTriangles = surfaces(display).outer(a.displayTriangles);
		}
		synchronized (this) {
			areas.add(a);
			clearSelection();
		}
		showArea(a);
	}

	/* The signed volume of closed surfaces (triangles of a mesh, calibrated): negative for the wall of a cavity */
	private static double signedVolume(IsoSurface.MeasureData md, int[] triangles) {
		double sx = md.stepX * md.pixelSize, sy = md.stepY * md.pixelSize, sz = md.stepZ * md.pixelSize;
		float[] mv = md.vertices;
		int[] mt = md.triangles;
		double signed = 0;
		for (int tri : triangles) {
			int ia = mt[tri * 3] * 3, ib = mt[tri * 3 + 1] * 3, ic = mt[tri * 3 + 2] * 3;
			double ax = (mv[ia] + 0.5) * sx, ay = (mv[ia + 1] + 0.5) * sy, az = (mv[ia + 2] + 0.5) * sz;
			double bx = (mv[ib] + 0.5) * sx, by = (mv[ib + 1] + 0.5) * sy, bz = (mv[ib + 2] + 0.5) * sz;
			double cx = (mv[ic] + 0.5) * sx, cy = (mv[ic + 1] + 0.5) * sy, cz = (mv[ic + 2] + 0.5) * sz;
			signed += (ax * (by * cz - bz * cy) - ay * (bx * cz - bz * cx) + az * (bx * cy - by * cx)) / 6.0;
		}
		return signed;
	}

	/*
	 * The volume of the clicked cavity at level 0 of a pyramid (like the volume tool
	 * in the memory): the object of the wall is measured at level 0 (the point half
	 * a voxel inside of the wall), then its cavity nearest to the click; the free
	 * space without the objects which float in it (option)
	 */
	private void pyramidCavityVolume(Hit h, PyramidMeasure pyramid, IsoSurface.MeasureData display, int[] clicked) {
		IJ.showStatus("Measuring the cavity at level 0...");
		double[] f = pyramid.ds;
		int radius = (int) Math.ceil(2 * Math.max(f[0], Math.max(f[1], f[2])));
		Runtime rt = Runtime.getRuntime();
		long free = rt.maxMemory() - (rt.totalMemory() - rt.freeMemory());
		boolean freeSpace = cavityFreeSpace;
		PyramidMeasure.CavityResult c;
		try {
			PyramidMeasure.ObjectResult o = pyramid.measureAt(h.point[3], h.point[4], h.point[5], radius, Math.max(1L << 20, free / 3 / 5));
			c = o == null ? null : pyramid.cavityAt(o, h.point[0], h.point[1], h.point[2], freeSpace);
			if (o == null) {
				IJ.showStatus("No object at level 0 (or too large for the memory: Measure Iso Surface Objects)");
				return;
			}
		} catch (java.io.IOException e) {
			IJ.log("The full resolution of the pyramid could not be read: " + e.getMessage());
			IJ.showStatus("");
			return;
		}
		if (c == null) {
			IJ.showStatus("No closed cavity at level 0 at this point (the cavity of the display is open or closed at the full resolution)");
			return;
		}
		IJ.showStatus(c.level > 0 ? "The object is too large for the memory: the cavity is measured at level " + c.level : "");
		double cavityVolume = c.volume;
		if (freeSpace && !Double.isNaN(c.enclosed)) {
			cavityVolume = Math.max(0, cavityVolume - c.enclosed);
		}
		Area a = new Area(AREA_CAVITY);
		a.hits.add(h.point);
		a.insideOnly = h.backside;
		a.row = new double[] { AREA_CAVITY, 1, Double.NaN, Double.NaN, c.area, cavityVolume, 0 };
		/* The displayed wall (the lower level) and the objects in it: included (whole cavity) or subtracted (free space) */
		a.displayMesh = h.displayMesh;
		a.displayTriangles = clicked;
		a.innerTriangles = enclosedObjects(display, clicked).triangles();
		a.innerSubtracted = freeSpace;
		synchronized (this) {
			areas.add(a);
			clearSelection();
		}
		showArea(a);
	}

	private static int[] seeds(Area a, int which) {
		return a.hitTriangles.stream().mapToInt(t -> t[which]).filter(t -> t >= 0).distinct().toArray();
	}

	/*
	 * The outline in window positions as a raster (even-odd rule, the centers of
	 * the pixels); the pixels on the outline are tested exactly (the measured
	 * area doesn't depend on the size of the view)
	 */
	private static final class OutlineMask {
		private final int x0, y0, w, h;
		private final java.util.BitSet bits;
		private final java.util.BitSet border;
		private final double[] px, py;

		OutlineMask(List<double[]> polygon) {
			double minX = Double.MAX_VALUE, minY = Double.MAX_VALUE, maxX = -Double.MAX_VALUE, maxY = -Double.MAX_VALUE;
			for (double[] p : polygon) {
				minX = Math.min(minX, p[0]);
				minY = Math.min(minY, p[1]);
				maxX = Math.max(maxX, p[0]);
				maxY = Math.max(maxY, p[1]);
			}
			x0 = (int) Math.floor(minX);
			y0 = (int) Math.floor(minY);
			w = (int) Math.ceil(maxX) - x0 + 1;
			h = (int) Math.ceil(maxY) - y0 + 1;
			bits = new java.util.BitSet(w * h);
			int n = polygon.size();
			double[] xs = new double[n];
			for (int row = 0; row < h; row++) {
				double y = y0 + row + 0.5;
				int count = 0;
				for (int i = 0; i < n; i++) {
					double[] a = polygon.get(i), b = polygon.get((i + 1) % n);
					if ((a[1] <= y && b[1] > y) || (b[1] <= y && a[1] > y)) {
						xs[count++] = a[0] + (y - a[1]) / (b[1] - a[1]) * (b[0] - a[0]);
					}
				}
				java.util.Arrays.sort(xs, 0, count);
				for (int i = 0; i + 1 < count; i += 2) {
					int from = (int) Math.ceil(xs[i] - 0.5 - x0), to = (int) Math.floor(xs[i + 1] - 0.5 - x0);
					for (int x = Math.max(0, from); x <= Math.min(w - 1, to); x++) {
						bits.set(row * w + x);
					}
				}
			}
			/* The pixels on the outline (and their neighbors): tested exactly */
			px = new double[n];
			py = new double[n];
			border = new java.util.BitSet(w * h);
			for (int i = 0; i < n; i++) {
				double[] a = polygon.get(i), b = polygon.get((i + 1) % n);
				px[i] = a[0];
				py[i] = a[1];
				int steps = (int) Math.ceil(Math.hypot(b[0] - a[0], b[1] - a[1]) * 4) + 1;
				for (int k = 0; k <= steps; k++) {
					double t = k / (double) steps;
					int cx = (int) Math.floor(a[0] + (b[0] - a[0]) * t) - x0, cy = (int) Math.floor(a[1] + (b[1] - a[1]) * t) - y0;
					for (int dy = -1; dy <= 1; dy++) {
						for (int dx = -1; dx <= 1; dx++) {
							int ex = cx + dx, ey = cy + dy;
							if (ex >= 0 && ey >= 0 && ex < w && ey < h) {
								border.set(ey * w + ex);
							}
						}
					}
				}
			}
		}

		/*
		 * The part (0 - 1) of a triangle inside of the outline: the outline clipped
		 * by the triangle (Sutherland-Hodgman, the triangle is convex; exact also for
		 * an outline which is not convex)
		 */
		double fraction(double ax, double ay, double bx, double by, double cx, double cy) {
			double total = (bx - ax) * (cy - ay) - (by - ay) * (cx - ax);
			if (Math.abs(total) < 1e-18) {
				return inside((ax + bx + cx) / 3, (ay + by + cy) / 3) ? 1 : 0;
			}
			double sign = Math.signum(total);
			double[] tx = { ax, bx, cx }, ty = { ay, by, cy };
			int n = px.length;
			double[] sx = java.util.Arrays.copyOf(px, n), sy = java.util.Arrays.copyOf(py, n);
			for (int e = 0; e < 3 && n > 0; e++) {
				double ex0 = tx[e], ey0 = ty[e], ex1 = tx[(e + 1) % 3], ey1 = ty[(e + 1) % 3];
				double[] ox = new double[n * 2 + 2], oy = new double[n * 2 + 2];
				int m = 0;
				for (int i = 0; i < n; i++) {
					double p0x = sx[i], p0y = sy[i], p1x = sx[(i + 1) % n], p1y = sy[(i + 1) % n];
					double d0 = sign * ((ex1 - ex0) * (p0y - ey0) - (ey1 - ey0) * (p0x - ex0));
					double d1 = sign * ((ex1 - ex0) * (p1y - ey0) - (ey1 - ey0) * (p1x - ex0));
					if (d1 >= 0) {
						if (d0 < 0) {
							double t = d0 / (d0 - d1);
							ox[m] = p0x + t * (p1x - p0x);
							oy[m++] = p0y + t * (p1y - p0y);
						}
						ox[m] = p1x;
						oy[m++] = p1y;
					} else if (d0 >= 0) {
						double t = d0 / (d0 - d1);
						ox[m] = p0x + t * (p1x - p0x);
						oy[m++] = p0y + t * (p1y - p0y);
					}
				}
				sx = ox;
				sy = oy;
				n = m;
			}
			double area = 0;
			for (int i = 0; i < n; i++) {
				area += sx[i] * sy[(i + 1) % n] - sx[(i + 1) % n] * sy[i];
			}
			return Math.max(0, Math.min(1, Math.abs(area) / Math.abs(total)));
		}

		boolean inside(double x, double y) {
			int ix = (int) Math.floor(x) - x0, iy = (int) Math.floor(y) - y0;
			if (ix < 0 || iy < 0 || ix >= w || iy >= h) {
				return false;
			}
			if (!border.get(iy * w + ix)) {
				return bits.get(iy * w + ix);
			}
			/* Near the outline: the exact even-odd test of the position */
			boolean in = false;
			int n = px.length;
			for (int i = 0, j = n - 1; i < n; j = i++) {
				if ((py[i] > y) != (py[j] > y) && x < (px[j] - px[i]) * (y - py[i]) / (py[j] - py[i]) + px[i]) {
					in = !in;
				}
			}
			return in;
		}
	}

	private static final class SurfaceRegion {
		double area;
		int[] triangles = new int[0];
	}

	/*
	 * The surface inside of the outline: the triangles which face the camera and
	 * are inside of the outline (a vertex or the center), connected with the seed
	 * triangles (the clicked points) or all (no seeds). If most of the clicked
	 * points are on a surface seen from behind (e.g., the wall of a cavity after the
	 * outer surface has been removed, or a wall from inside of the material): the
	 * triangles which face away from the camera. The area of a triangle at
	 * the border is the part inside (10 sample points)!
	 */
	private SurfaceRegion surfaceRegion(IsoSurface.MeasureData m, Clipping.View view, OutlineMask mask, int[] seeds,
			boolean connected) {
		SurfaceRegion r = new SurfaceRegion();
		float[] v = m.vertices;
		int[] t = m.triangles;
		if (v == null || t == null) {
			return r;
		}
		int nv = v.length / 3, nt = t.length / 3;
		/* The window positions of the vertices */
		double[] wx = new double[nv], wy = new double[nv];
		boolean[] in = new boolean[nv];
		for (int i = 0; i < nv; i++) {
			double[] w = view.window((v[i * 3] + 0.5) / m.nx, (v[i * 3 + 1] + 0.5) / m.ny, (v[i * 3 + 2] + 0.5) / m.nz);
			if (w == null) {
				wx[i] = wy[i] = Double.NaN;
			} else {
				wx[i] = w[0];
				wy[i] = w[1];
				in[i] = mask.inside(w[0], w[1]);
			}
		}
		/* The camera in voxel coordinates of the mesh */
		double[] eye = view.eye == null ? null
				: new double[] { view.eye[0] * m.nx - 0.5, view.eye[1] * m.ny - 0.5, view.eye[2] * m.nz - 0.5 };
		boolean[] candidate = new boolean[nt];
		java.util.BitSet hidden = m.hidden;
		boolean behind = false;
		if (connected && eye != null) {
			int back = 0, valid = 0;
			for (int sd : seeds) {
				if (sd >= 0 && sd < nt) {
					valid++;
					if (facing(v, t, sd, eye) > 0) {
						back++;
					}
				}
			}
			behind = back * 2 > valid;
		}
		for (int k = 0; k < nt; k++) {
			if (hidden != null && hidden.get(k)) {
				continue;
			}
			int a = t[k * 3], b = t[k * 3 + 1], c = t[k * 3 + 2];
			if (Double.isNaN(wx[a]) || Double.isNaN(wx[b]) || Double.isNaN(wx[c])) {
				continue;
			}
			boolean inside = in[a] || in[b] || in[c]
					|| mask.inside((wx[a] + wx[b] + wx[c]) / 3, (wy[a] + wy[b] + wy[c]) / 3);
			if (!inside) {
				continue;
			}
			if (eye != null) {
				/* The faces are oriented to the outside: facing the camera (seen from behind: facing away) */
				double f = facing(v, t, k, eye);
				if (behind ? f <= 0 : f >= 0) {
					continue;
				}
			}
			candidate[k] = true;
		}
		java.util.BitSet accepted = new java.util.BitSet(nt);
		if (connected) {
			/* The triangles of each vertex */
			int[] start = new int[nv + 1];
			for (int i : t) {
				start[i + 1]++;
			}
			for (int i = 0; i < nv; i++) {
				start[i + 1] += start[i];
			}
			int[] fill = start.clone();
			int[] incident = new int[t.length];
			for (int i = 0; i < t.length; i++) {
				incident[fill[t[i]]++] = i / 3;
			}
			java.util.BitSet visited = new java.util.BitSet(nt);
			java.util.ArrayDeque<Integer> queue = new java.util.ArrayDeque<>();
			for (int sd : seeds) {
				if (sd >= 0 && sd < nt && !visited.get(sd)) {
					visited.set(sd);
					queue.add(sd);
				}
			}
			while (!queue.isEmpty()) {
				int k = queue.poll();
				if (candidate[k]) {
					accepted.set(k);
				}
				for (int c = 0; c < 3; c++) {
					int vertex = t[k * 3 + c];
					for (int j = start[vertex]; j < start[vertex + 1]; j++) {
						int nb = incident[j];
						if (!visited.get(nb) && candidate[nb]) {
							visited.set(nb);
							queue.add(nb);
						}
					}
				}
			}
		} else {
			for (int k = 0; k < nt; k++) {
				if (candidate[k]) {
					accepted.set(k);
				}
			}
		}
		/* The area (calibrated) of the parts inside of the outline */
		double sx = m.stepX * m.pixelSize, sy = m.stepY * m.pixelSize, sz = m.stepZ * m.pixelSize;
		double area = 0;
		int[] list = new int[accepted.cardinality()];
		int n = 0;
		for (int k = accepted.nextSetBit(0); k >= 0; k = accepted.nextSetBit(k + 1)) {
			int a = t[k * 3], b = t[k * 3 + 1], c = t[k * 3 + 2];
			double fraction;
			if (in[a] && in[b] && in[c]) {
				fraction = 1;
			} else {
				/* At the border: the exact part of the triangle inside of the outline (in the window) */
				fraction = mask.fraction(wx[a], wy[a], wx[b], wy[b], wx[c], wy[c]);
			}
			if (fraction <= 0) {
				continue;
			}
			double ux = (v[b * 3] - v[a * 3]) * sx, uy = (v[b * 3 + 1] - v[a * 3 + 1]) * sy, uz = (v[b * 3 + 2] - v[a * 3 + 2]) * sz;
			double qx = (v[c * 3] - v[a * 3]) * sx, qy = (v[c * 3 + 1] - v[a * 3 + 1]) * sy, qz = (v[c * 3 + 2] - v[a * 3 + 2]) * sz;
			double nx = uy * qz - uz * qy, ny = uz * qx - ux * qz, nz = ux * qy - uy * qx;
			area += 0.5 * Math.sqrt(nx * nx + ny * ny + nz * nz) * fraction;
			list[n++] = k;
		}
		r.area = area;
		r.triangles = java.util.Arrays.copyOf(list, n);
		return r;
	}

	/* The side of a triangle seen from the camera (voxel coordinates of the mesh): < 0 the front (outside), > 0 the back */
	private static double facing(float[] v, int[] t, int k, double[] eye) {
		int a = t[k * 3] * 3, b = t[k * 3 + 1] * 3, c = t[k * 3 + 2] * 3;
		double ux = v[b] - v[a], uy = v[b + 1] - v[a + 1], uz = v[b + 2] - v[a + 2];
		double qx = v[c] - v[a], qy = v[c + 1] - v[a + 1], qz = v[c + 2] - v[a + 2];
		double nx = uy * qz - uz * qy, ny = uz * qx - ux * qz, nz = ux * qy - uy * qx;
		double cx = (v[a] + v[b] + v[c]) / 3 - eye[0], cy = (v[a + 1] + v[b + 1] + v[c + 1]) / 3 - eye[1],
				cz = (v[a + 2] + v[b + 2] + v[c + 2]) / 3 - eye[2];
		return nx * cx + ny * cy + nz * cz;
	}

	/*
	 * The volume of the voxels of the measured stack at or above the iso value
	 * whose centers are inside of the outline in the window (the whole depth, inside
	 * of the clipping region); NaN for a model (no voxels)!
	 */
	private double outlineVolume(IsoSurface.MeasureData m, Clipping.View view, OutlineMask mask) {
		if (m.data == null) {
			return Double.NaN;
		}
		double[] extent = displayedExtent();
		Clipping.Region region = extent == null ? null : clipping.getRegion(extent, HeightMaps.isFlipVertically());
		float level = (float) (m.isoValue - m.valueOffset);
		long count = 0;
		int i = 0;
		for (int z = 0; z < m.nz; z++) {
			for (int y = 0; y < m.ny; y++) {
				for (int x = 0; x < m.nx; x++, i++) {
					if (m.data[i] < level) {
						continue;
					}
					double rx = (x + 0.5) / m.nx, ry = (y + 0.5) / m.ny, rz = (z + 0.5) / m.nz;
					if (region != null && !region.isAll() && !region.contains(rx, ry, rz)) {
						continue;
					}
					double[] w = view.window(rx, ry, rz);
					if (w != null && mask.inside(w[0], w[1])) {
						count++;
					}
				}
			}
		}
		return count * m.stepX * m.stepY * m.stepZ * Math.pow(m.pixelSize, 3);
	}

	/* Adds an area to the table "3D Areas" */
	private void showArea(Area a) {
		String[] text;
		int number;
		synchronized (this) {
			number = areas.size();
		}
		text = areaText(number, a.row, a.spline);
		Display display = PlatformUI.getWorkbench().getDisplay();
		display.asyncExec(() -> {
			if (areaGrid == null || areaGrid.isDisposed()) {
				List<String[]> table = new ArrayList<>();
				synchronized (Measurement3d.this) {
					for (int i = 0; i < areas.size(); i++) {
						table.add(areaText(i + 1, areas.get(i).row, areas.get(i).spline));
					}
				}
				areaGrid = showSheet("3D Areas", areaHeader(), table, null);
				addMeasurementSelection(areaGrid, true);
			} else {
				GridItem item = new GridItem(areaGrid, SWT.NONE);
				for (int k = 0; k < text.length; k++) {
					item.setText(k, text[k]);
				}
				areaGrid.showItem(item);
			}
			/* The sheet of the areas in front with the row of the new area */
			selectTableRow(areaGrid, number - 1);
		});
	}

	private static String[] areaText(int number, double[] row, boolean spline) {
		String[] text = new String[row.length + 1];
		text[0] = String.valueOf(number);
		text[1] = AREA_NAMES[(int) row[0]] + (spline ? " (Spline)" : "");
		text[2] = String.valueOf((int) row[1]);
		for (int k = 2; k < row.length - 1; k++) {
			text[k + 1] = Double.isNaN(row[k]) ? "" : format(row[k]);
		}
		text[row.length] = row[row.length - 1] > 0 ? String.valueOf((int) row[row.length - 1]) : "";
		return text;
	}

	private String[] areaHeader() {
		String u = scale().unit;
		return new String[] { "Area", "Type", "Points", "Perimeter [" + u + "]", "Polygon Area [" + u + "^2]",
				"Surface Area [" + u + "^2]", "Volume [" + u + "^3]", "Object" };
	}

	/**
	 * Returns the measured areas and volumes of the mouse tools (polygon, freehand,
	 * volume): the values of AREA_COLUMNS (the type is one of AREA_POLYGON,
	 * AREA_FREEHAND, AREA_OUTLINE, AREA_OBJECT; NaN if not available).
	 *
	 * @return a copy of the rows
	 */
	public synchronized List<double[]> getAreas() {
		List<double[]> list = new ArrayList<>();
		for (Area a : areas) {
			list.add(a.row.clone());
		}
		return list;
	}

	/*
	 * A measured volume: translucent on the surface, through the surface or alone
	 * (complete, also the parts removed by the eraser); as triangles (wireframe) on
	 * a fainter fill
	 */
	private void renderVolume(GL2 gl, boolean cartesian, int[] mesh, int[] triangles, float[] color, boolean through, boolean onlyVolumes,
			boolean wireframe, boolean insideOnly) {
		boolean body = through || onlyVolumes;
		float alpha = body ? (onlyVolumes && !through ? 0.6f : 0.35f) : 0.45f;
		if (wireframe) {
			alpha *= 0.45f;
		}
		iso.renderTriangles(gl, cartesian, mesh, triangles, color, true, 0, alpha, through, body, insideOnly);
		if (wireframe) {
			float[] line = { color[0] * 0.75f, color[1] * 0.75f, color[2] * 0.75f };
			iso.renderTriangles(gl, cartesian, mesh, triangles, line, false, 1f, 0.9f, through, body, insideOnly);
		}
	}

	/* ---------------- The preview of the volume tool (the surface under the mouse) ---------------- */

	/* The text of the preview (e.g., the info line of the options), any thread */
	private static volatile java.util.function.Consumer<String> previewText;

	/**
	 * Receives the description of what a click of the volume tool measures (the
	 * surface under the mouse) or an empty text (not in the UI thread).
	 */
	public static void setPreviewTextListener(java.util.function.Consumer<String> listener) {
		previewText = listener;
	}

	/* The closed surfaces of the displayed mesh: the surface of each triangle and its signed volume (cached per mesh) */
	private int[] previewMeshKey;
	private int[] previewSurfaceOf;
	private double[] previewSigned;
	private final java.util.Map<Integer, int[]> previewSurfaceTriangles = new java.util.HashMap<>();
	/* The shown preview: {mesh, triangles}, color, seen from inside, the surface and the text */
	private volatile int[] previewMesh, previewTriangles;
	private volatile float[] previewColor;
	private volatile boolean previewInside;
	private int previewSurface = -1;
	private boolean previewBackside;
	private String previewLast = "";

	/*
	 * The preview has its own lock (not the lock of the measurement): render() holds
	 * that lock for the whole frame, each mouse move waited for the frame
	 */
	private final Object previewLock = new Object();
	/* A preview is shown or requested (else a mouse move has nothing to clear) */
	private volatile boolean previewActive;
	/* The ray of the last mouse move of the volume tool which is not searched yet */
	private final java.util.concurrent.atomic.AtomicReference<double[][]> previewRay = new java.util.concurrent.atomic.AtomicReference<>();
	private final java.util.concurrent.atomic.AtomicBoolean previewRunning = new java.util.concurrent.atomic.AtomicBoolean();
	private static final java.util.concurrent.ExecutorService PREVIEW_EXECUTOR = java.util.concurrent.Executors
			.newSingleThreadExecutor(r -> {
				Thread t = new Thread(r, "Bio7 3D volume tool preview");
				t.setDaemon(true);
				return t;
			});

	private void clearPreview() {
		/* Each mouse move of the other tools (and without a tool): nothing to do */
		if (!previewActive) {
			return;
		}
		previewRay.set(null);
		synchronized (previewLock) {
			previewActive = false;
			previewMesh = null;
			previewTriangles = null;
			previewSurface = -1;
			publishPreview("");
		}
	}

	/* The preview of the last mouse move in a background thread (moves during a search: only the last one is searched) */
	private void requestPreview(double[][] ray) {
		previewActive = true;
		previewRay.set(ray);
		if (previewRunning.compareAndSet(false, true)) {
			PREVIEW_EXECUTOR.execute(this::runPreview);
		}
	}

	private void runPreview() {
		try {
			double[][] ray;
			while ((ray = previewRay.getAndSet(null)) != null) {
				try {
					Hit h = previewHit(ray);
					synchronized (previewLock) {
						/* Not if the tool was changed or the mouse pressed in the meantime */
						if (previewActive) {
							preview(h);
						}
					}
					/* What a click needs (once per surface) */
					if (previewRay.get() == null) {
						prepareVolumeTool();
					}
				} catch (RuntimeException e) {
					/* E.g., the surface was changed during the search: the next move searches again */
				}
			}
		} finally {
			previewRunning.set(false);
		}
		/* A move after the loop (before the flag was reset) */
		if (previewRay.get() != null && previewRunning.compareAndSet(false, true)) {
			PREVIEW_EXECUTOR.execute(this::runPreview);
		}
	}

	/*
	 * The displayed surface under the mouse (the preview needs only the displayed
	 * triangle and the side, not the measured surface in full resolution)
	 */
	private Hit previewHit(double[][] ray) {
		IsoSurface.MeasureData display = iso.isDisplayed() ? iso.getMeasureData() : null;
		if (ray == null || display == null || display.vertices == null || display.triangles == null
				|| display.triangles.length == 0) {
			return null;
		}
		double[] extent = displayedExtent();
		if (extent == null) {
			return null;
		}
		Clipping.Region region = clipping.getRegion(extent, HeightMaps.isFlipVertically());
		double[] hit = intersect(display, ray, region);
		if (hit == null) {
			return null;
		}
		double dx = (ray[1][0] - ray[0][0]) * display.nx, dy = (ray[1][1] - ray[0][1]) * display.ny,
				dz = (ray[1][2] - ray[0][2]) * display.nz;
		int tri = (int) hit[0] * 3;
		float[] mv = display.vertices;
		int ia = display.triangles[tri] * 3, ib = display.triangles[tri + 1] * 3, ic = display.triangles[tri + 2] * 3;
		double ux = mv[ib] - mv[ia], uy = mv[ib + 1] - mv[ia + 1], uz = mv[ib + 2] - mv[ia + 2];
		double wx = mv[ic] - mv[ia], wy = mv[ic + 1] - mv[ia + 1], wz = mv[ic + 2] - mv[ia + 2];
		double nx = uy * wz - uz * wy, ny = uz * wx - ux * wz, nz = ux * wy - uy * wx;
		Hit h = new Hit();
		h.backside = dx * nx + dy * ny + dz * nz > 0;
		h.full = -1;
		h.display = (int) hit[0];
		h.displayMesh = display.triangles;
		return h;
	}

	private void publishPreview(String text) {
		if (!text.equals(previewLast)) {
			previewLast = text;
			java.util.function.Consumer<String> listener = previewText;
			if (listener != null) {
				listener.accept(text);
			}
		}
	}

	/* Shows the closed surface under the mouse in the color of what a click measures (an object or a cavity) */
	private void preview(Hit h) {
		IsoSurface.MeasureData display = iso.getMeasureData();
		if (h == null || h.display < 0 || display == null || display.triangles != h.displayMesh) {
			/* Nothing under the mouse (the tool stays active) */
			previewMesh = null;
			previewTriangles = null;
			previewSurface = -1;
			publishPreview("");
			return;
		}
		if (previewMeshKey != display.triangles) {
			labelSurfaces(display);
		}
		int surface = previewSurfaceOf[h.display];
		if (surface == previewSurface && h.backside == previewBackside && previewTriangles != null) {
			return;
		}
		previewSurface = surface;
		previewBackside = h.backside;
		boolean cavity = previewSigned[surface] < 0;
		int[] triangles = previewSurfaceTriangles.computeIfAbsent(surface, s -> {
			List<Integer> list = new ArrayList<>();
			for (int i = 0; i < previewSurfaceOf.length; i++) {
				if (previewSurfaceOf[i] == s) {
					list.add(i);
				}
			}
			return list.stream().mapToInt(Integer::intValue).toArray();
		});
		previewMesh = display.triangles;
		previewTriangles = triangles;
		previewColor = cavity ? CAVITY_COLOR : VOLUME_COLOR;
		previewInside = h.backside;
		String side = h.backside ? " (seen from inside)" : "";
		String text;
		if (cavity) {
			text = "Click: the cavity" + side + ", " + (cavityFreeSpace ? "free space (without the objects in it)" : "whole space (objects in it included)")
					+ " (blue).";
		} else {
			text = "Click: the object" + side + ", " + (objectFilled ? "filled (with its cavities)" : "material (without its cavities)")
					+ " (orange)." + (h.backside ? "\nFor a cavity point at its wall (it turns blue)." : "");
		}
		publishPreview(text);
	}

	/* The closed surfaces of the mesh (connected vertices) and their signed volumes */
	private void labelSurfaces(IsoSurface.MeasureData m) {
		float[] v = m.vertices;
		int[] t = m.triangles;
		int nv = v.length / 3;
		int[] parent = new int[nv];
		for (int i = 0; i < nv; i++) {
			parent[i] = i;
		}
		for (int i = 0; i < t.length; i += 3) {
			union(parent, t[i], t[i + 1]);
			union(parent, t[i], t[i + 2]);
		}
		int[] index = new int[nv];
		java.util.Arrays.fill(index, -1);
		int count = 0;
		int[] surfaceOf = new int[t.length / 3];
		List<Double> signed = new ArrayList<>();
		for (int i = 0; i < t.length; i += 3) {
			int root = find(parent, t[i]);
			if (index[root] < 0) {
				index[root] = count++;
				signed.add(0.0);
			}
			int s = index[root];
			surfaceOf[i / 3] = s;
			int a = t[i] * 3, b = t[i + 1] * 3, d = t[i + 2] * 3;
			signed.set(s, signed.get(s) + (v[a] * ((double) v[b + 1] * v[d + 2] - (double) v[b + 2] * v[d + 1])
					- v[a + 1] * ((double) v[b] * v[d + 2] - (double) v[b + 2] * v[d])
					+ v[a + 2] * ((double) v[b] * v[d + 1] - (double) v[b + 1] * v[d])) / 6.0);
		}
		previewMeshKey = t;
		previewSurfaceOf = surfaceOf;
		previewSigned = signed.stream().mapToDouble(Double::doubleValue).toArray();
		previewSurfaceTriangles.clear();
	}

	/* The measured volumes are drawn as triangles (wireframe), see setShowVolumeTriangles */
	private volatile boolean showVolumeTriangles;

	/** Draws the measured volumes as triangles (a wireframe on a fainter fill). */
	public void setShowVolumeTriangles(boolean show) {
		showVolumeTriangles = show;
	}

	/** Returns true if the measured volumes are drawn as triangles. */
	public boolean isShowVolumeTriangles() {
		return showVolumeTriangles;
	}

	/* Draws the measured areas (translucent on the surface) and the area which is drawn */
	private void renderAreas(GL2 gl, double[] bounds, boolean flip, boolean cartesian, float scale) {
		boolean through = showVolumesThrough;
		boolean onlyVolumes = iso.isSurfaceHidden();
		boolean wireframe = showVolumeTriangles;
		for (Area a : areas) {
			if (a.displayTriangles != null && a.displayTriangles.length > 0) {
				boolean isVolume = a.type == AREA_OUTLINE || a.type == AREA_OBJECT || a.type == AREA_CAVITY;
				if (!isVolume) {
					iso.renderTriangles(gl, cartesian, a.displayMesh, a.displayTriangles, AREA_COLOR, true, 0, 0.45f);
					continue;
				}
				/*
				 * The measured volume in the color of its kind (an object, a cavity) and the
				 * parts inside: subtracted (red) or included (the color of the volume)
				 */
				/*
				 * The measured volume in the color of its kind (an object from outside: its
				 * outer surface; a cavity inside: its wall, visible through the opening or
				 * with the display "through"); as triangles as an option
				 */
				boolean inside = a.type == AREA_CAVITY;
				float[] color = inside ? CAVITY_COLOR : VOLUME_COLOR;
				int[] main = a.mainTriangles != null ? a.mainTriangles : a.displayTriangles;
				renderVolume(gl, cartesian, a.displayMesh, main, color, through, onlyVolumes, wireframe, a.insideOnly);
				/* The objects in a cavity: seen from outside of them */
				if (a.innerTriangles != null && a.innerTriangles.length > 0) {
					renderVolume(gl, cartesian, a.displayMesh, a.innerTriangles, a.innerSubtracted ? SUBTRACTED_COLOR : color, through,
							onlyVolumes, wireframe, false);
				}
			}
		}
		gl.glPushAttrib(GL2.GL_ENABLE_BIT | GL2.GL_CURRENT_BIT | GL2.GL_LINE_BIT | GL2.GL_POINT_BIT | GL2.GL_COLOR_BUFFER_BIT
				| GL2.GL_DEPTH_BUFFER_BIT);
		gl.glDisable(GL2.GL_LIGHTING);
		gl.glDisable(GL2.GL_TEXTURE_2D);
		gl.glDisable(GL2.GL_TEXTURE_3D);
		beginSelections(gl);
		gl.glLineWidth(2);
		gl.glColor3f(AREA_COLOR[0] * 0.6f, AREA_COLOR[1] * 0.6f, AREA_COLOR[2] * 0.6f);
		/* The outlines of the polygons and freehand areas (the selected area in the color of the selection) */
		for (int i = 0; i < areas.size(); i++) {
			Area a = areas.get(i);
			if ((a.type == AREA_POLYGON || a.type == AREA_FREEHAND) && a.hits.size() >= 2) {
				if (i == selectedArea) {
					gl.glColor3f(SELECTED_COLOR[0], SELECTED_COLOR[1], SELECTED_COLOR[2]);
				} else {
					gl.glColor3f(AREA_COLOR[0] * 0.6f, AREA_COLOR[1] * 0.6f, AREA_COLOR[2] * 0.6f);
				}
				/* The sides of a polygon on the surface (if its corners have not been moved) */
				List<double[]> line = hiding && a.drape != null && a.hits.equals(a.drapeCorners) ? a.drape : a.hits;
				gl.glBegin(GL2.GL_LINE_LOOP);
				for (double[] r : line) {
					vertex(gl, bounds, flip, r);
				}
				gl.glEnd();
			}
		}
		endSelections(gl);
		gl.glDisable(GL2.GL_DEPTH_TEST);
		/* The area which is drawn (always visible): the line and the corners */
		Area d = drawing;
		if (d != null && !d.hits.isEmpty()) {
			gl.glColor3f(AREA_COLOR[0], AREA_COLOR[1], AREA_COLOR[2]);
			gl.glBegin(GL2.GL_LINE_STRIP);
			for (double[] r : d.hits) {
				vertex(gl, bounds, flip, r);
			}
			gl.glEnd();
			if (d.type == AREA_POLYGON) {
				gl.glEnable(GL2.GL_POINT_SMOOTH);
				gl.glEnable(GL2.GL_BLEND);
				gl.glBlendFunc(GL2.GL_SRC_ALPHA, GL2.GL_ONE_MINUS_SRC_ALPHA);
				gl.glPointSize(7 * scale);
				gl.glBegin(GL2.GL_POINTS);
				for (double[] r : d.hits) {
					vertex(gl, bounds, flip, r);
				}
				gl.glEnd();
			}
		}
		gl.glPopAttrib();
	}

	/* Adds a picked point and displays it in the table! */
	private void addPoint(double[] relative, int[][] highlight) {
		int kind, linePath, index;
		synchronized (this) {
			kind = pointKind;
			linePath = path;
			/* The kind of the point (see POINT_LINE), the line, follow the surface and spline */
			double[] p = java.util.Arrays.copyOf(relative, 11);
			p[7] = kind;
			p[8] = path;
			/* The line follows the surface (also the first point of the line, for the type) */
			p[9] = (kind == POINT_LINE || kind == POINT_STRAIGHT) && followSurface ? 1 : 0;
			p[10] = kind == POINT_LINE && fitSpline ? 1 : 0;
			points.add(p);
			pointTriangles.add(highlight);
			pointDrapes.add(null);
			index = points.size() - 1;
			/* A straight line ends with the second point, an angle with the third point */
			int inPath = 0;
			for (double[] q : points) {
				if (pathOf(q) == path && kindOf(q) == kind) {
					inPath++;
				}
			}
			clearSelection();
			if ((kind == POINT_STRAIGHT && inPath >= 2) || (kind == POINT_ANGLE && inPath >= 3)) {
				/* The finished line or angle is selected (its handles can be moved) */
				selectedPath = path;
				selectedKind = kind;
				path++;
			}
		}
		/* The segments to the new point (along the surface, a spline: also the previous segment) */
		boolean spline = false;
		if (kind == POINT_LINE || kind == POINT_STRAIGHT) {
			int n = pathIndices(linePath, kind).length;
			spline = rebuildLine(linePath, kind, n - 2, n - 1);
		}
		double[] row;
		String type;
		int number;
		synchronized (this) {
			number = index + 1;
			row = pointRow(index);
			type = pointType(index);
		}
		if (spline) {
			/* The previous row (the distance along the spline) has been changed */
			refreshPointTable();
		}
		String[] text = pointText(number, row, type);
		Display display = PlatformUI.getWorkbench().getDisplay();
		display.asyncExec(() -> {
			if (pointGrid == null || pointGrid.isDisposed()) {
				List<double[]> all = getPoints();
				List<String[]> table = new ArrayList<>();
				List<String> types = getPointTypes();
				for (int i = 0; i < all.size(); i++) {
					table.add(pointText(i + 1, all.get(i), i < types.size() ? types.get(i) : ""));
				}
				pointGrid = showSheet("3D Points", pointHeader(), table, null);
				addMeasurementSelection(pointGrid, false);
			} else {
				GridItem item = new GridItem(pointGrid, SWT.NONE);
				for (int k = 0; k < text.length; k++) {
					item.setText(k, text[k]);
				}
				pointGrid.showItem(item);
			}
			/* The sheet of the points in front with the row of the new point */
			selectTableRow(pointGrid, number - 1);
		});
	}

	/* The text of a point (the object number as an integer, empty if none) */
	private static String[] pointText(int number, double[] row, String type) {
		String[] text = new String[row.length + 2];
		text[0] = String.valueOf(number);
		for (int k = 0; k < row.length; k++) {
			text[k + 1] = k == 4 ? (row[k] > 0 ? String.valueOf((int) row[k]) : "")
					: k >= 5 && Double.isNaN(row[k]) ? "" : format(row[k]);
		}
		text[row.length + 1] = type;
		return text;
	}

	private String[] pointHeader() {
		String unit = scale().unit;
		String[] header = new String[POINT_COLUMNS.length + 2];
		header[0] = "Point";
		for (int k = 0; k < POINT_COLUMNS.length; k++) {
			header[k + 1] = POINT_COLUMNS[k] + (k == 3 || k == 4 ? "" : k == 7 ? " [°]" : " [" + unit + "]");
		}
		header[POINT_COLUMNS.length + 1] = "Type";
		return header;
	}

	/* The type of a point for the table (a line which follows the surface: "(Surface)") */
	private String pointType(int i) {
		double[] r = points.get(i);
		int kind = kindOf(r);
		String type = kind >= 0 && kind < POINT_TYPES.length ? POINT_TYPES[kind] : "";
		if (kind == POINT_LINE && r.length > 10 && r[10] > 0) {
			type += " (Spline)";
		}
		if ((kind == POINT_LINE || kind == POINT_STRAIGHT) && r.length > 9 && r[9] > 0) {
			type += " (Surface)";
		}
		return type;
	}

	/**
	 * Returns the types of the picked points (like the column "Type" of the table
	 * "3D Points": "Segmented Line", "Point", "Straight Line", "Angle", a line which
	 * follows the surface with "(Surface)").
	 */
	public synchronized List<String> getPointTypes() {
		List<String> list = new ArrayList<>();
		for (int i = 0; i < points.size(); i++) {
			list.add(pointType(i));
		}
		return list;
	}

	/** Returns true if the lines follow the surface (see setFollowSurface). */
	public boolean isFollowSurface() {
		return followSurface;
	}

	/**
	 * Sets if the next segments of the segmented and the straight lines follow the
	 * surface (the path on the visible surface along the screen line between the
	 * points, measured along the surface) or are straight lines in 3D (the
	 * default).
	 */
	public void setFollowSurface(boolean follow) {
		followSurface = follow;
	}

	/** Returns true if the lines and areas are fitted with a spline (see setFitSpline). */
	public boolean isFitSpline() {
		return fitSpline;
	}

	/**
	 * Sets if the next segmented lines, polygons and freehand areas are fitted
	 * with a spline (a centripetal Catmull-Rom spline through the points, like
	 * "Fit Spline" of ImageJ): the length, the perimeter and the areas are
	 * measured along the spline. A selected line or area (see the handles of the
	 * mouse tools) is changed and measured again.
	 */
	public void setFitSpline(boolean spline) {
		fitSpline = spline;
		int area, linePath, lineKind;
		synchronized (this) {
			area = selectedArea;
			linePath = selectedPath;
			lineKind = selectedKind;
		}
		if (area >= 0) {
			Area a;
			synchronized (this) {
				a = area < areas.size() ? areas.get(area) : null;
			}
			if (a != null && (a.type == AREA_POLYGON || a.type == AREA_FREEHAND) && a.spline != spline) {
				synchronized (this) {
					a.spline = spline;
				}
				if (spline && a.type == AREA_FREEHAND) {
					reduceControls(a);
				}
				if (measureArea(a, true)) {
					refreshAreaRow(area);
				}
			}
		} else if (linePath >= 0 && lineKind == POINT_LINE) {
			synchronized (this) {
				for (int i : pathIndices(linePath, lineKind)) {
					points.get(i)[10] = spline ? 1 : 0;
				}
			}
			rebuildLine(linePath, lineKind, 1, Integer.MAX_VALUE);
			refreshPointTable();
		}
	}

	/* The indices of the points of a line (path and kind) */
	private synchronized int[] pathIndices(int pathId, int kind) {
		int count = 0;
		int[] list = new int[points.size()];
		for (int i = 0; i < points.size(); i++) {
			double[] q = points.get(i);
			if (pathOf(q) == pathId && kindOf(q) == kind) {
				list[count++] = i;
			}
		}
		return java.util.Arrays.copyOf(list, count);
	}

	/*
	 * Computes the segments from..to of a line again (segment k: from the point
	 * k - 1 to the point k of the line): straight, along the surface and/or a
	 * spline. Returns true if a segment is a spline.
	 */
	private boolean rebuildLine(int pathId, int kind, int from, int to) {
		int[] idx;
		List<double[]> pts = new ArrayList<>();
		synchronized (this) {
			idx = pathIndices(pathId, kind);
			for (int i : idx) {
				pts.add(points.get(i).clone());
			}
		}
		int n = idx.length;
		boolean anySpline = false;
		List<double[][]> curves = new ArrayList<>();
		List<Integer> where = new ArrayList<>();
		for (int k = Math.max(1, from); k <= Math.min(n - 1, to); k++) {
			double[] a = pts.get(k - 1), b = pts.get(k);
			boolean follow = b.length > 9 && b[9] > 0;
			boolean spline = kind == POINT_LINE && b.length > 10 && b[10] > 0 && n >= 3;
			double[][] curve;
			if (spline) {
				anySpline = true;
				double[] p0 = k >= 2 ? pts.get(k - 2) : null, p3 = k + 1 < n ? pts.get(k + 1) : null;
				curve = follow ? splineOnSurface(p0, a, b, p3) : spline3d(p0, a, b, p3);
			} else {
				curve = follow ? drape(a, b) : null;
			}
			curves.add(curve);
			where.add(idx[k]);
		}
		synchronized (this) {
			for (int i = 0; i < where.size(); i++) {
				int j = where.get(i);
				if (j < pointDrapes.size()) {
					pointDrapes.set(j, curves.get(i));
				}
			}
		}
		return anySpline;
	}

	/* A segment of a spline in 3D (calibrated) from a to b (p0, p3: the neighbors or null) in relative positions */
	private double[][] spline3d(double[] p0, double[] a, double[] b, double[] p3) {
		Scale s = scale();
		double[] k = { s.sizeX, s.sizeY, s.sizeZ };
		double[] ca = calibrated(a, k), cb = calibrated(b, k);
		double[] c0 = p0 != null ? calibrated(p0, k) : mirror(ca, cb), c3 = p3 != null ? calibrated(p3, k) : mirror(cb, ca);
		int m = 256;
		double[][] curve = new double[m + 1][];
		for (int i = 0; i <= m; i++) {
			double[] q = catmullRom(c0, ca, cb, c3, i / (double) m);
			curve[i] = new double[] { q[0] / k[0], q[1] / k[1], q[2] / k[2] };
		}
		curve[0] = new double[] { a[0], a[1], a[2] };
		curve[m] = new double[] { b[0], b[1], b[2] };
		return curve;
	}

	/*
	 * A segment of a spline on the visible surface: the spline of the window
	 * positions of the points, each position on the surface (the first surface
	 * along the view ray)
	 */
	private double[][] splineOnSurface(double[] p0, double[] a, double[] b, double[] p3) {
		Clipping.View view = clipping.view();
		double[] wa = window2(view, a), wb = window2(view, b);
		if (wa == null || wb == null) {
			return spline3d(p0, a, b, p3);
		}
		double[] w0 = p0 != null ? window2(view, p0) : null, w3 = p3 != null ? window2(view, p3) : null;
		if (w0 == null) {
			w0 = mirror(wa, wb);
		}
		if (w3 == null) {
			w3 = mirror(wb, wa);
		}
		double length = Math.hypot(wb[0] - wa[0], wb[1] - wa[1]);
		int n = (int) Math.max(4, Math.min(2000, Math.ceil(length * 2)));
		List<double[]> window = new ArrayList<>();
		for (int i = 1; i < n; i++) {
			window.add(catmullRom(w0, wa, wb, w3, i / (double) n));
		}
		SurfacePicker picker = new SurfacePicker(view, window);
		List<double[]> curve = new ArrayList<>();
		curve.add(new double[] { a[0], a[1], a[2] });
		for (double[] w : window) {
			double[] h = picker.pick(w[0], w[1]);
			if (h != null) {
				curve.add(new double[] { h[0], h[1], h[2] });
			}
		}
		curve.add(new double[] { b[0], b[1], b[2] });
		return curve.toArray(new double[0][]);
	}

	private static double[] calibrated(double[] r, double[] k) {
		return new double[] { r[0] * k[0], r[1] * k[1], r[2] * k[2] };
	}

	/* The neighbor of an end point a of a spline (b is the other neighbor of a): 2 a - b */
	private static double[] mirror(double[] a, double[] b) {
		double[] r = new double[a.length];
		for (int i = 0; i < a.length; i++) {
			r[i] = 2 * a[i] - b[i];
		}
		return r;
	}

	/* The window position (x, y) of a relative position or null */
	private static double[] window2(Clipping.View view, double[] r) {
		double[] w = view == null ? null : view.window(r[0], r[1], r[2]);
		return w == null ? null : new double[] { w[0], w[1] };
	}

	/*
	 * A point of the centripetal Catmull-Rom spline between p1 and p2 (t = 0 - 1,
	 * Barry and Goldman; no loops and cusps at uneven distances)
	 */
	static double[] catmullRom(double[] p0, double[] p1, double[] p2, double[] p3, double t) {
		int d = Math.min(Math.min(p0.length, p1.length), Math.min(p2.length, p3.length));
		double t0 = 0, t1 = t0 + knot(p0, p1, d), t2 = t1 + knot(p1, p2, d), t3 = t2 + knot(p2, p3, d);
		double u = t1 + (t2 - t1) * t;
		double[] r = new double[d];
		for (int k = 0; k < d; k++) {
			double a1 = lerp(p0[k], p1[k], t0, t1, u), a2 = lerp(p1[k], p2[k], t1, t2, u), a3 = lerp(p2[k], p3[k], t2, t3, u);
			double b1 = lerp(a1, a2, t0, t2, u), b2 = lerp(a2, a3, t1, t3, u);
			r[k] = lerp(b1, b2, t1, t2, u);
		}
		return r;
	}

	private static double knot(double[] a, double[] b, int d) {
		double sum = 0;
		for (int k = 0; k < d; k++) {
			sum += (b[k] - a[k]) * (b[k] - a[k]);
		}
		return Math.max(1e-6, Math.pow(sum, 0.25));
	}

	private static double lerp(double a, double b, double ta, double tb, double u) {
		return tb - ta < 1e-12 ? a : (a * (tb - u) + b * (u - ta)) / (tb - ta);
	}

	/* A closed spline through window positions (samples about every step pixels) */
	private static List<double[]> closedSpline(List<double[]> w, double step) {
		List<double[]> out = new ArrayList<>();
		int n = w.size();
		for (int i = 0; i < n; i++) {
			double[] p0 = w.get((i - 1 + n) % n), p1 = w.get(i), p2 = w.get((i + 1) % n), p3 = w.get((i + 2) % n);
			int m = (int) Math.max(1, Math.min(500, Math.ceil(Math.hypot(p2[0] - p1[0], p2[1] - p1[1]) / step)));
			for (int j = 0; j < m; j++) {
				out.add(catmullRom(p0, p1, p2, p3, j / (double) m));
			}
		}
		return out;
	}

	/* The window positions of the vertices of the last mesh in the last view (cached) */
	private int[] projectedMesh;
	private double[] projectedView;
	private float[][] projected;

	private synchronized float[][] projection(IsoSurface.MeasureData m, Clipping.View view) {
		double[] key = new double[view.m.length + view.viewport.length + view.b.length + 1];
		System.arraycopy(view.m, 0, key, 0, view.m.length);
		for (int i = 0; i < view.viewport.length; i++) {
			key[view.m.length + i] = view.viewport[i];
		}
		System.arraycopy(view.b, 0, key, view.m.length + view.viewport.length, view.b.length);
		key[key.length - 1] = view.flip ? 1 : 0;
		if (projected != null && projectedMesh == m.triangles && java.util.Arrays.equals(projectedView, key)) {
			return projected;
		}
		float[] v = m.vertices;
		int nv = v.length / 3;
		float[] px = new float[nv], py = new float[nv];
		for (int i = 0; i < nv; i++) {
			double[] w = view.window((v[i * 3] + 0.5) / m.nx, (v[i * 3 + 1] + 0.5) / m.ny, (v[i * 3 + 2] + 0.5) / m.nz);
			px[i] = w == null ? Float.NaN : (float) w[0];
			py[i] = w == null ? Float.NaN : (float) w[1];
		}
		projected = new float[][] { px, py };
		projectedMesh = m.triangles;
		projectedView = key;
		return projected;
	}

	/*
	 * Picks the visible surface (the measured surface, inside of the clipping
	 * region) at window positions near the given positions: only the triangles in
	 * the window region of the positions are tested (fast)
	 */
	private final class SurfacePicker {
		private final IsoSurface.MeasureData m;
		private final Clipping.Region region;
		private final int[] subset;
		/* The triangles of the subset in cells of the window (8 pixels): a ray tests only the triangles of its cell */
		private static final double CELL = 8;
		private double gridX, gridY;
		private int gridW, gridH;
		private int[] cellStart, cellTriangles;

		SurfacePicker(Clipping.View view, List<double[]> window) {
			IsoSurface.MeasureData display = iso.isDisplayed() ? iso.getMeasureData() : null;
			IsoSurface.MeasureData full = display != null ? iso.getMeasurementData() : null;
			IsoSurface.MeasureData mesh = full != null && full.vertices != null && full.triangles != null ? full : display;
			double[] extent = displayedExtent();
			if (mesh == null || mesh.vertices == null || mesh.triangles == null || view == null || extent == null) {
				m = mesh;
				region = null;
				subset = null;
				return;
			}
			m = mesh;
			region = clipping.getRegion(extent, HeightMaps.isFlipVertically());
			double minX = Double.MAX_VALUE, minY = Double.MAX_VALUE, maxX = -Double.MAX_VALUE, maxY = -Double.MAX_VALUE;
			for (double[] w : window) {
				minX = Math.min(minX, w[0]);
				minY = Math.min(minY, w[1]);
				maxX = Math.max(maxX, w[0]);
				maxY = Math.max(maxY, w[1]);
			}
			double margin = 4;
			float[][] projected = projection(m, view);
			float[] px = projected[0], py = projected[1];
			int[] t = m.triangles;
			int[] list = new int[t.length / 3];
			int count = 0;
			for (int i = 0; i < t.length; i += 3) {
				float x0 = Float.MAX_VALUE, y0 = Float.MAX_VALUE, x1 = -Float.MAX_VALUE, y1 = -Float.MAX_VALUE;
				boolean valid = true;
				for (int k = 0; k < 3; k++) {
					int a = t[i + k];
					if (Float.isNaN(px[a])) {
						valid = false;
						break;
					}
					x0 = Math.min(x0, px[a]);
					x1 = Math.max(x1, px[a]);
					y0 = Math.min(y0, py[a]);
					y1 = Math.max(y1, py[a]);
				}
				if (valid && x1 >= minX - margin && x0 <= maxX + margin && y1 >= minY - margin && y0 <= maxY + margin
						&& (m.hidden == null || !m.hidden.get(i / 3))) {
					list[count++] = i / 3;
				}
			}
			subset = java.util.Arrays.copyOf(list, count);
			/* The cells of the triangles (the box of each triangle in the window) */
			gridX = minX - margin;
			gridY = minY - margin;
			gridW = Math.max(1, (int) Math.ceil((maxX - minX + 2 * margin) / CELL) + 1);
			gridH = Math.max(1, (int) Math.ceil((maxY - minY + 2 * margin) / CELL) + 1);
			if ((long) gridW * gridH > 4_000_000) {
				return;
			}
			int[] counts = new int[gridW * gridH + 1];
			for (int pass = 0; pass < 2; pass++) {
				int[] fill = pass == 1 ? cellStart.clone() : null;
				for (int k : subset) {
					float x0 = Float.MAX_VALUE, y0 = Float.MAX_VALUE, x1 = -Float.MAX_VALUE, y1 = -Float.MAX_VALUE;
					for (int c = 0; c < 3; c++) {
						int a = t[k * 3 + c];
						x0 = Math.min(x0, px[a]);
						x1 = Math.max(x1, px[a]);
						y0 = Math.min(y0, py[a]);
						y1 = Math.max(y1, py[a]);
					}
					int cx0 = cell(x0, gridX, gridW), cx1 = cell(x1, gridX, gridW), cy0 = cell(y0, gridY, gridH), cy1 = cell(y1, gridY, gridH);
					for (int cy = cy0; cy <= cy1; cy++) {
						for (int cx = cx0; cx <= cx1; cx++) {
							if (pass == 0) {
								counts[cy * gridW + cx + 1]++;
							} else {
								cellTriangles[fill[cy * gridW + cx]++] = k;
							}
						}
					}
				}
				if (pass == 0) {
					for (int i = 0; i < gridW * gridH; i++) {
						counts[i + 1] += counts[i];
					}
					cellStart = counts;
					cellTriangles = new int[counts[gridW * gridH]];
				}
			}
		}

		private int cell(double v, double origin, int size) {
			return Math.max(0, Math.min(size - 1, (int) Math.floor((v - origin) / CELL)));
		}

		/* The triangles of the cell of a window position (the whole subset outside of the grid) */
		private int[] candidates(double x, double y) {
			if (cellStart == null) {
				return subset;
			}
			double cx = (x - gridX) / CELL, cy = (y - gridY) / CELL;
			if (cx < 0 || cy < 0 || cx >= gridW || cy >= gridH) {
				return subset;
			}
			int c = (int) cy * gridW + (int) cx;
			return java.util.Arrays.copyOfRange(cellTriangles, cellStart[c], cellStart[c + 1]);
		}

		/* The relative position and the triangle {x, y, z, triangle} at the window position or null */
		double[] pick(double x, double y) {
			double[][] ray = clipping.rayAt(x, y);
			if (ray == null) {
				return null;
			}
			if (region == null) {
				/* No surface: the volume */
				double[] h = m == null ? volumeHit(ray) : null;
				return h == null ? null : new double[] { h[0], h[1], h[2], -1 };
			}
			double[] hit = intersect(m, ray, region, candidates(x, y));
			if (hit == null) {
				return null;
			}
			double t = hit[1];
			double ox = ray[0][0] * m.nx - 0.5, oy = ray[0][1] * m.ny - 0.5, oz = ray[0][2] * m.nz - 0.5;
			double dx = (ray[1][0] - ray[0][0]) * m.nx, dy = (ray[1][1] - ray[0][1]) * m.ny, dz = (ray[1][2] - ray[0][2]) * m.nz;
			return new double[] { (ox + dx * t + 0.5) / m.nx, (oy + dy * t + 0.5) / m.ny, (oz + dz * t + 0.5) / m.nz, hit[0] };
		}
	}

	private static int kindOf(double[] p) {
		return p.length > 7 ? (int) p[7] : 0;
	}

	private static int pathOf(double[] p) {
		return p.length > 8 ? (int) p[8] : 0;
	}

	/* The calibrated values of a point: x, y, z, value, distance to the previous point, length */
	private double[] pointRow(int i) {
		Scale s = scale();
		double[] r = points.get(i);
		double x = r[0] * s.sizeX, y = r[1] * s.sizeY, z = r[2] * s.sizeZ;
		IsoSurface.MeasureData md = iso.getMeasureData();
		if (md != null && md.origin != null) {
			/* An imported mesh: the coordinates of the file */
			x = md.origin[0] + x;
			y = md.origin[1] - y;
			z = md.origin[2] + z;
		}
		/*
		 * The distance and the length along the line of the point (none for a single
		 * point): straight in 3D or along the surface (the path to the point), the
		 * angle at the vertex with the third point of an angle
		 */
		double distance = Double.NaN, length = Double.NaN, angle = Double.NaN;
		int kind = kindOf(r);
		if (kind != POINT_SINGLE) {
			distance = 0;
			length = 0;
			double[] previous = null;
			List<double[]> corners = new ArrayList<>();
			for (int j = 0; j <= i; j++) {
				double[] q = points.get(j);
				if (kindOf(q) != kind || pathOf(q) != pathOf(r)) {
					continue;
				}
				if (previous != null) {
					double[][] drape = pointDrapes.get(j);
					distance = drape != null ? polylineLength(drape, s) : distance(previous, q, s);
					length += distance;
				}
				corners.add(q);
				previous = q;
			}
			if (kind == POINT_ANGLE && corners.size() == 3) {
				angle = angle(corners.get(0), corners.get(1), corners.get(2), s);
			}
		}
		/* The value of the data half a voxel inside of the surface */
		double[] inside = r.length >= 6 ? new double[] { r[3], r[4], r[5] } : r;
		double object = r.length >= 7 ? r[6] : 0;
		return new double[] { x, y, z, valueAt(inside), object, distance, length, angle };
	}

	/* The calibrated distance of two relative positions */
	private static double distance(double[] a, double[] b, Scale s) {
		double dx = (b[0] - a[0]) * s.sizeX, dy = (b[1] - a[1]) * s.sizeY, dz = (b[2] - a[2]) * s.sizeZ;
		return Math.sqrt(dx * dx + dy * dy + dz * dz);
	}

	/* The calibrated length of a path (relative positions) */
	private static double polylineLength(double[][] path, Scale s) {
		double length = 0;
		for (int k = 1; k < path.length; k++) {
			length += distance(path[k - 1], path[k], s);
		}
		return length;
	}

	/* The angle (degrees) at the vertex b between the directions to a and c (calibrated, in 3D) */
	private static double angle(double[] a, double[] b, double[] c, Scale s) {
		double ux = (a[0] - b[0]) * s.sizeX, uy = (a[1] - b[1]) * s.sizeY, uz = (a[2] - b[2]) * s.sizeZ;
		double vx = (c[0] - b[0]) * s.sizeX, vy = (c[1] - b[1]) * s.sizeY, vz = (c[2] - b[2]) * s.sizeZ;
		double cx = uy * vz - uz * vy, cy = uz * vx - ux * vz, cz = ux * vy - uy * vx;
		/* atan2 of the cross and the dot product: exact also for small and large angles */
		return Math.toDegrees(Math.atan2(Math.sqrt(cx * cx + cy * cy + cz * cz), ux * vx + uy * vy + uz * vz));
	}

	/* The value of the stack (full resolution) or of the data at a relative position */
	private double valueAt(double[] r) {
		IsoSurface.MeasureData m = iso.getMeasureData();
		ImagePlus imp = m != null ? m.image : volume.getImage();
		if (imp != null) {
			int w = imp.getWidth(), h = imp.getHeight(), d = imp.getNSlices();
			int x = clamp((int) (r[0] * w), w), y = clamp((int) (r[1] * h), h), z = clamp((int) (r[2] * d), d);
			ImageProcessor ip = imp.getStack().getProcessor(imp.getStackIndex(imp.getChannel(), z + 1, imp.getFrame()));
			ip.setCalibrationTable(imp.getProcessor().getCalibrationTable());
			/* RGB: the luminance like the iso surface and the region; 64-bit: in double */
			if (ip instanceof ij.process.DoubleProcessor) {
				return ((ij.process.DoubleProcessor) ip).getd(x, y);
			}
			return ip instanceof ij.process.ColorProcessor ? IsoSurface.luminance(ip.getPixel(x, y)) : ip.getPixelValue(x, y);
		}
		if (m != null && m.values != null) {
			return IsoSurface.sampleDouble(m.values, m.nx, m.ny, m.nz, r[0] * m.nx - 0.5, r[1] * m.ny - 0.5,
					r[2] * m.nz - 0.5) + m.valuesOffset;
		}
		return Double.NaN;
	}

	private Scale scale() {
		Scale s = new Scale();
		IsoSurface.MeasureData m = iso.getMeasureData();
		ImagePlus imp = m != null ? m.image : volume.getImage();
		if (imp != null) {
			Calibration cal = imp.getCalibration();
			s.sizeX = imp.getWidth() * cal.pixelWidth;
			s.sizeY = imp.getHeight() * cal.pixelHeight;
			s.sizeZ = imp.getNSlices() * cal.pixelDepth;
			s.voxelVolume = cal.pixelWidth * cal.pixelHeight * cal.pixelDepth;
			s.unit = cal.getUnit();
		} else if (m != null) {
			s.sizeX = m.nx * m.stepX * m.pixelSize;
			s.sizeY = m.ny * m.stepY * m.pixelSize;
			s.sizeZ = m.nz * m.stepZ * m.pixelSize;
			s.voxelVolume = m.stepX * m.stepY * m.stepZ * Math.pow(m.pixelSize, 3);
			s.unit = m.unit;
		} else {
			s.sizeX = s.sizeY = s.sizeZ = 1;
			s.voxelVolume = 1;
			s.unit = "pixel";
		}
		return s;
	}

	private static int clamp(int v, int size) {
		return Math.max(0, Math.min(size - 1, v));
	}

	/**
	 * Returns the picked points (calibrated x, y, z, the value, the distance to
	 * the previous point and the length of the path, see POINT_COLUMNS).
	 */
	public synchronized List<double[]> getPoints() {
		List<double[]> list = new ArrayList<>();
		for (int i = 0; i < points.size(); i++) {
			list.add(pointRow(i));
		}
		return list;
	}

	/**
	 * Removes the picked points and the measured areas (new sheets are created for
	 * the next measurements).
	 */
	public void clearPoints() {
		synchronized (this) {
			points.clear();
			pointTriangles.clear();
			pointDrapes.clear();
			clearSelection();
			areas.clear();
			drawing = null;
			path++;
		}
		Display display = PlatformUI.getWorkbench().getDisplay();
		display.asyncExec(() -> {
			pointGrid = null;
			areaGrid = null;
		});
	}

	/**
	 * Draws the picked points and the lines between them (the scene coordinates of
	 * the current model view matrix).
	 */
	public synchronized void render(GL2 gl, double[] bounds, boolean flip, boolean cartesian, float pixelScale) {
		if (bounds == null) {
			return;
		}
		prepareHiding(gl, bounds);
		renderDistanceLines(gl, bounds, flip);
		renderObjectLabels(gl, bounds, flip, pixelScale);
		lastPixelScale = pixelScale > 0 ? pixelScale : 1;
		renderAreas(gl, bounds, flip, cartesian, lastPixelScale);
		/* The preview of the volume tool (the surface under the mouse) */
		int[] pm = previewMesh, pt = previewTriangles;
		float[] pc = previewColor;
		if (pm != null && pt != null && pc != null) {
			iso.renderTriangles(gl, cartesian, pm, pt, pc, true, 0, 0.3f, false, false, previewInside);
		}
		renderMeasurementNumbers(gl, bounds, flip, lastPixelScale);
		if (points.isEmpty()) {
			/* The handles of a selected area */
			renderHandles(gl, bounds, flip, lastPixelScale);
			return;
		}
		/* The triangles of the picked points */
		for (int[][] highlight : pointTriangles) {
			if (highlight != null) {
				/* The hit triangle (filled, dark outline) and the outlines of the neighbors */
				if (highlight.length > 2) {
					iso.renderTriangles(gl, cartesian, highlight[0], highlight[2], NEIGHBOR_COLOR, false, 1);
				}
				iso.renderTriangles(gl, cartesian, highlight[0], highlight[1], PICK_COLOR, true, 0);
				iso.renderTriangles(gl, cartesian, highlight[0], highlight[1], OUTLINE_COLOR, false, 1);
			}
		}
		gl.glPushAttrib(GL2.GL_ENABLE_BIT | GL2.GL_CURRENT_BIT | GL2.GL_LINE_BIT | GL2.GL_POINT_BIT | GL2.GL_COLOR_BUFFER_BIT
				| GL2.GL_DEPTH_BUFFER_BIT);
		gl.glDisable(GL2.GL_LIGHTING);
		gl.glDisable(GL2.GL_TEXTURE_2D);
		gl.glDisable(GL2.GL_TEXTURE_3D);
		beginSelections(gl);
		gl.glColor3f(1f, 0.25f, 0.6f);
		gl.glLineWidth(2);
		/* The lines (single points are not connected) */
		boolean open = false;
		int currentPath = 0;
		for (int i = 0; i < points.size(); i++) {
			double[] r = points.get(i);
			if (kindOf(r) == POINT_SINGLE) {
				continue;
			}
			if (!open || pathOf(r) != currentPath) {
				if (open) {
					gl.glEnd();
				}
				/* The selected line in the color of the selection */
				if (pathOf(r) == selectedPath && kindOf(r) == selectedKind) {
					gl.glColor3f(SELECTED_COLOR[0], SELECTED_COLOR[1], SELECTED_COLOR[2]);
				} else {
					gl.glColor3f(1f, 0.25f, 0.6f);
				}
				gl.glBegin(GL2.GL_LINE_STRIP);
				open = true;
				currentPath = pathOf(r);
			}
			/* A segment along the surface: the path from the previous point */
			double[][] drape = pointDrapes.get(i);
			if (drape != null) {
				for (int k = 1; k < drape.length - 1; k++) {
					vertex(gl, bounds, flip, drape[k]);
				}
			}
			vertex(gl, bounds, flip, r);
		}
		if (open) {
			gl.glEnd();
		}
		/*
		 * A marker for every point (also on the surface: the picked triangle alone is
		 * hardly visible on a fine mesh, e.g., the first point before a line is drawn),
		 * round with a dark outline
		 */
		float scale = pixelScale > 0 ? pixelScale : 1;
		gl.glEnable(GL2.GL_POINT_SMOOTH);
		gl.glEnable(GL2.GL_BLEND);
		gl.glBlendFunc(GL2.GL_SRC_ALPHA, GL2.GL_ONE_MINUS_SRC_ALPHA);
		for (int pass = 0; pass < 2; pass++) {
			gl.glPointSize((pass == 0 ? 11 : 7) * scale);
			if (pass == 0) {
				gl.glColor3f(OUTLINE_COLOR[0], OUTLINE_COLOR[1], OUTLINE_COLOR[2]);
			} else {
				gl.glColor3f(1f, 0.25f, 0.6f);
			}
			gl.glBegin(GL2.GL_POINTS);
			for (double[] r : points) {
				vertex(gl, bounds, flip, r);
			}
			gl.glEnd();
		}
		endSelections(gl);
		gl.glPopAttrib();
		renderHandles(gl, bounds, flip, scale);
	}

	/* The handles of the selected measurement (squares, like the handles of ImageJ) */
	private void renderHandles(GL2 gl, double[] bounds, boolean flip, float scale) {
		List<double[]> handles = new ArrayList<>();
		if (selectedArea >= 0 && selectedArea < areas.size()) {
			handles.addAll(areas.get(selectedArea).controls);
		} else if (selectedPoint >= 0 && selectedPoint < points.size()) {
			handles.add(points.get(selectedPoint));
		} else if (selectedPath >= 0) {
			for (double[] p : points) {
				if (pathOf(p) == selectedPath && kindOf(p) == selectedKind) {
					handles.add(p);
				}
			}
		}
		if (handles.isEmpty()) {
			return;
		}
		gl.glPushAttrib(GL2.GL_ENABLE_BIT | GL2.GL_CURRENT_BIT | GL2.GL_POINT_BIT | GL2.GL_DEPTH_BUFFER_BIT);
		gl.glDisable(GL2.GL_LIGHTING);
		gl.glDisable(GL2.GL_TEXTURE_2D);
		gl.glDisable(GL2.GL_TEXTURE_3D);
		beginSelections(gl);
		gl.glDisable(GL2.GL_POINT_SMOOTH);
		for (int pass = 0; pass < 2; pass++) {
			gl.glPointSize((pass == 0 ? 10 : 7) * scale);
			if (pass == 0) {
				gl.glColor3f(OUTLINE_COLOR[0], OUTLINE_COLOR[1], OUTLINE_COLOR[2]);
			} else {
				gl.glColor3f(SELECTED_COLOR[0], SELECTED_COLOR[1], SELECTED_COLOR[2]);
			}
			gl.glBegin(GL2.GL_POINTS);
			for (double[] r : handles) {
				vertex(gl, bounds, flip, r);
			}
			gl.glEnd();
		}
		/* The active point (deleted with the Delete key) */
		double[] active = null;
		Handle h = activeHandle;
		if (h != null && h.area >= 0 && h.area < areas.size() && h.control < areas.get(h.area).controls.size()) {
			active = areas.get(h.area).controls.get(h.control);
		} else if (h != null && h.point >= 0 && h.point < points.size()) {
			active = points.get(h.point);
		}
		if (active != null) {
			gl.glPointSize(7 * scale);
			gl.glColor3f(ACTIVE_COLOR[0], ACTIVE_COLOR[1], ACTIVE_COLOR[2]);
			gl.glBegin(GL2.GL_POINTS);
			vertex(gl, bounds, flip, active);
			gl.glEnd();
		}
		endSelections(gl);
		gl.glPopAttrib();
	}

	/* The selections (points, lines, areas) behind the surface are hidden (see setHideBehind) */
	private volatile boolean hideBehind;
	/* The state of the current frame: hidden behind the surface, the model view matrix of the selections */
	private boolean hiding;
	private double[] hidingMatrix;

	/**
	 * Hides the selections (points, lines, polygons, freehand areas, their handles
	 * and numbers) behind the iso surface, e.g., on the back of an object. A
	 * transparent surface or a volume doesn't hide them. Hidden selections can't be
	 * selected with the mouse.
	 *
	 * @param hide true to hide them, false to show them through the surface (the
	 *             default)
	 */
	public void setHideBehind(boolean hide) {
		hideBehind = hide;
	}

	/** Returns true if the selections behind the surface are hidden (see setHideBehind). */
	public boolean isHideBehind() {
		return hideBehind;
	}

	/*
	 * The model view matrix of the selections of this frame: everything is moved a
	 * little towards the camera (scaled around the eye: the positions in the window
	 * don't change), so the selections on the surface are in front of it (a
	 * polygon offset has no effect on lines and points)
	 */
	private void prepareHiding(GL2 gl, double[] b) {
		hiding = hideBehind;
		if (!hiding) {
			return;
		}
		double[] mv = new double[16], pr = new double[16];
		gl.glGetDoublev(GL2.GL_MODELVIEW_MATRIX, mv, 0);
		gl.glGetDoublev(GL2.GL_PROJECTION_MATRIX, pr, 0);
		double wx = Math.abs(b[1] - b[0]), wy = Math.abs(b[3] - b[2]), wz = Math.abs(b[5] - b[4]);
		double diagonal = Math.sqrt(wx * wx + wy * wy + wz * wz);
		double bias = 0.004 * diagonal;
		/* At least 1.5 voxels of the displayed (maybe reduced) surface */
		int[] size = iso.getDataSize();
		if (size != null) {
			bias = Math.max(bias, 1.5 * Math.max(wx / Math.max(1, size[0]), Math.max(wy / Math.max(1, size[1]), wz / Math.max(1, size[2]))));
		}
		bias = Math.min(bias, 0.02 * diagonal);
		double scale = Math.sqrt(mv[0] * mv[0] + mv[1] * mv[1] + mv[2] * mv[2]);
		double[] c = Clipping.transform(mv, new double[] { (b[0] + b[1]) / 2, (b[2] + b[3]) / 2, (b[4] + b[5]) / 2, 1 });
		double distance = Math.sqrt(c[0] * c[0] + c[1] * c[1] + c[2] * c[2]);
		bias *= scale;
		/* The resolution of the depth buffer at this distance */
		double near = pr[14] / (pr[10] - 1);
		int[] bits = new int[1];
		gl.glGetIntegerv(GL2.GL_DEPTH_BITS, bits, 0);
		if (near > 0 && bits[0] > 0) {
			bias += Math.min(0.02 * diagonal * scale, 3 * distance * distance / (near * Math.pow(2, bits[0])));
		}
		double f = distance > 0 ? 1 - Math.min(0.2, bias / distance) : 1;
		for (int col = 0; col < 4; col++) {
			for (int row = 0; row < 3; row++) {
				mv[col * 4 + row] *= f;
			}
		}
		hidingMatrix = mv;
	}

	/* Selections: in front of the scene or hidden behind the surface (GL_ENABLE_BIT and GL_DEPTH_BUFFER_BIT are saved) */
	private void beginSelections(GL2 gl) {
		if (!hiding) {
			gl.glDisable(GL2.GL_DEPTH_TEST);
			return;
		}
		gl.glEnable(GL2.GL_DEPTH_TEST);
		gl.glDepthFunc(GL2.GL_LEQUAL);
		gl.glDepthMask(false);
		gl.glPushMatrix();
		gl.glLoadMatrixd(hidingMatrix, 0);
	}

	private void endSelections(GL2 gl) {
		if (hiding) {
			gl.glPopMatrix();
		}
	}

	/* True if a position is visible in this frame (the depth buffer, for the numbers of the selections) */
	private boolean isVisible(GL2 gl, double[] matrix, int[] vp, double[] b, boolean flip, double[] r) {
		double y = flip ? b[2] + r[1] * (b[3] - b[2]) : b[3] - r[1] * (b[3] - b[2]);
		double[] c = Clipping.transform(matrix, new double[] { b[0] + r[0] * (b[1] - b[0]), y, b[4] + r[2] * (b[5] - b[4]), 1 });
		if (c[3] <= 0) {
			return false;
		}
		int px = vp[0] + (int) Math.floor((c[0] / c[3] + 1) / 2 * vp[2]), py = vp[1] + (int) Math.floor((c[1] / c[3] + 1) / 2 * vp[3]);
		if (px < vp[0] || py < vp[1] || px >= vp[0] + vp[2] || py >= vp[1] + vp[3]) {
			return false;
		}
		java.nio.FloatBuffer depth = com.jogamp.common.nio.Buffers.newDirectFloatBuffer(1);
		depth.put(0, 1f);
		gl.glReadPixels(px, py, 1, 1, GL2.GL_DEPTH_COMPONENT, GL2.GL_FLOAT, depth);
		return (c[2] / c[3] + 1) / 2 <= depth.get(0) + 1e-6;
	}

	/*
	 * True if a position (window position w, relative position r) is hidden behind
	 * the displayed surface: not selected with the mouse (see setHideBehind)
	 */
	private boolean isBehind(double[] w, double[] r) {
		if (!hideBehind || w == null || !iso.isDisplayed() || iso.isSurfaceHidden() || iso.getOpacity() < 1 || iso.isOpacityMapping()) {
			return false;
		}
		IsoSurface.MeasureData m = iso.getMeasureData();
		double[] extent = displayedExtent();
		double[][] ray = clipping.rayAt(w[0], w[1]);
		if (m == null || extent == null || ray == null) {
			return false;
		}
		double[] hit = intersect(m, ray, clipping.getRegion(extent, HeightMaps.isFlipVertically()));
		if (hit == null) {
			return false;
		}
		/* The distance of the position to the hit along the ray (voxels of the displayed surface) */
		double dx = (ray[1][0] - ray[0][0]) * m.nx, dy = (ray[1][1] - ray[0][1]) * m.ny, dz = (ray[1][2] - ray[0][2]) * m.nz;
		double length2 = dx * dx + dy * dy + dz * dz;
		if (length2 <= 0) {
			return false;
		}
		double t = ((r[0] - ray[0][0]) * m.nx * dx + (r[1] - ray[0][1]) * m.ny * dy + (r[2] - ray[0][2]) * m.nz * dz) / length2;
		return (t - hit[1]) * Math.sqrt(length2) > 3;
	}

	/* True if all positions (at most 8 of them are tested) are hidden behind the surface */
	private boolean areBehind(Clipping.View view, List<double[]> positions) {
		if (!hideBehind || positions.isEmpty()) {
			return false;
		}
		int step = Math.max(1, (positions.size() + 7) / 8);
		for (int i = 0; i < positions.size(); i += step) {
			double[] w = window2(view, positions.get(i));
			if (w != null && !isBehind(w, positions.get(i))) {
				return false;
			}
		}
		return true;
	}

	/* True if a distance line is the line of the selected object */
	private static boolean isLineOf(double[] line, int object) {
		return object > 0 && line.length > 6 && (int) line[6] == object;
	}

	/* The lines between the nearest surface points of the objects */
	private void renderDistanceLines(GL2 gl, double[] b, boolean flip) {
		if (!highlightObjects || distanceLines == null || distanceLines.isEmpty() || !iso.isDisplayed()) {
			return;
		}
		IsoSurface.MeasureData m = iso.getMeasureData();
		if (m == null || m.triangles != distanceMesh) {
			return;
		}
		gl.glPushAttrib(GL2.GL_ENABLE_BIT | GL2.GL_CURRENT_BIT | GL2.GL_LINE_BIT | GL2.GL_POINT_BIT);
		gl.glDisable(GL2.GL_LIGHTING);
		gl.glDisable(GL2.GL_TEXTURE_2D);
		gl.glDisable(GL2.GL_TEXTURE_3D);
		gl.glDisable(GL2.GL_DEPTH_TEST);
		/* With a selected object: the other lines dimmed, the line of the object on top (wider) */
		int selected = selectedObject;
		for (int pass = 0; pass < 2; pass++) {
			boolean top = pass == 1;
			if (top && selected <= 0) {
				break;
			}
			if (top) {
				gl.glColor3f(1f, 0.55f, 0.1f);
			} else if (selected > 0) {
				gl.glColor3f(0.65f, 0.65f, 0.35f);
			} else {
				gl.glColor3f(1f, 1f, 0.2f);
			}
			gl.glLineWidth(top ? 4 : 2);
			gl.glBegin(GL2.GL_LINES);
			for (double[] l : distanceLines) {
				if (top != isLineOf(l, selected)) {
					continue;
				}
				vertex(gl, b, flip, l);
				vertex(gl, b, flip, new double[] { l[3], l[4], l[5] });
			}
			gl.glEnd();
			gl.glPointSize(top ? 9 : 6);
			gl.glBegin(GL2.GL_POINTS);
			for (double[] l : distanceLines) {
				if (top != isLineOf(l, selected)) {
					continue;
				}
				vertex(gl, b, flip, l);
				vertex(gl, b, flip, new double[] { l[3], l[4], l[5] });
			}
			gl.glEnd();
		}
		gl.glPopAttrib();
	}

	/* The texture of the digits for the size of the display */
	private void ensureAtlas(GL2 gl, float pixelScale) {
		int size = Math.round(13 * Math.max(1, pixelScale));
		GLContext context = GLContext.getCurrent();
		if (atlas == null || atlasContext != context || atlas.size != size) {
			if (atlas != null && atlasContext == context) {
				atlas.dispose(gl);
			}
			atlas = new DigitAtlas(gl, size);
			atlasContext = context;
		}
	}

	/* The numbers of the lines, angles, points and areas (see setShowNumbers) */
	private volatile boolean showNumbers;

	/**
	 * Shows the numbers of the measurements in the 3D view: the row of an area in
	 * the table "3D Areas" (green) and the row of a point in the table "3D Points"
	 * (blue; for a line or an angle the row of its last point with the length or
	 * the angle). The number of the selected measurement is yellow.
	 * 
	 * @param show true to show the numbers
	 */
	public void setShowNumbers(boolean show) {
		showNumbers = show;
	}

	/* The measured volumes are drawn through the surface (transparent, inside of the object) */
	private volatile boolean showVolumesThrough;

	/* The volume of a clicked cavity without the objects in it, of a clicked object with its cavities */
	private volatile boolean cavityFreeSpace;
	private volatile boolean objectFilled;

	/**
	 * The volume of a clicked cavity (its wall): true without the objects which
	 * float in it (the free space), false the whole space inside of the wall.
	 */
	public void setCavityFreeSpace(boolean freeSpace) {
		cavityFreeSpace = freeSpace;
	}

	/** Returns true if the volume of a clicked cavity is its free space (see setCavityFreeSpace). */
	public boolean isCavityFreeSpace() {
		return cavityFreeSpace;
	}

	/**
	 * The volume of a clicked object: true the filled volume (inside of its outer
	 * surface, with its cavities), false the volume of its material (the outer
	 * surface without the cavities).
	 */
	public void setObjectFilled(boolean filled) {
		objectFilled = filled;
	}

	/** Returns true if the volume of a clicked object is its filled volume (see setObjectFilled). */
	public boolean isObjectFilled() {
		return objectFilled;
	}

	/*
	 * The volume of the objects which float in a cavity (given by the triangles of
	 * its wall): the filled volumes of the outermost closed surfaces with a
	 * positive volume inside of the wall (an odd number of crossings of a ray in
	 * the x direction). The cavities of these objects belong to them, not to the
	 * free space of the outer cavity.
	 */
	static double enclosedObjectsVolume(IsoSurface.MeasureData md, int[] cavityTriangles) {
		return enclosedObjects(md, cavityTriangles).volume();
	}

	/* The objects which float in a cavity: their volume (filled) and their triangles */
	private record Enclosed(double volume, int[] triangles) {
	}

	private static Enclosed enclosedObjects(IsoSurface.MeasureData md, int[] cavityTriangles) {
		float[] v = md.vertices;
		int[] t = md.triangles;
		int nv = v.length / 3;
		double sx = md.stepX * md.pixelSize, sy = md.stepY * md.pixelSize, sz = md.stepZ * md.pixelSize;
		double[] p = new double[nv * 3];
		for (int i = 0; i < nv; i++) {
			p[i * 3] = (v[i * 3] + 0.5) * sx;
			p[i * 3 + 1] = (v[i * 3 + 1] + 0.5) * sy;
			p[i * 3 + 2] = (v[i * 3 + 2] + 0.5) * sz;
		}
		/* The closed surfaces (connected vertices) */
		int[] parent = new int[nv];
		for (int i = 0; i < nv; i++) {
			parent[i] = i;
		}
		for (int i = 0; i < t.length; i += 3) {
			union(parent, t[i], t[i + 1]);
			union(parent, t[i], t[i + 2]);
		}
		int[] index = new int[nv];
		java.util.Arrays.fill(index, -1);
		int count = 0;
		int[] surfaceOf = new int[nv];
		for (int i = 0; i < nv; i++) {
			int root = find(parent, i);
			if (index[root] < 0) {
				index[root] = count++;
			}
			surfaceOf[i] = index[root];
		}
		double[] signed = new double[count];
		double[][] lo = new double[count][3], hi = new double[count][3];
		int[] representative = new int[count];
		java.util.Arrays.fill(representative, -1);
		for (int c = 0; c < count; c++) {
			java.util.Arrays.fill(lo[c], Double.MAX_VALUE);
			java.util.Arrays.fill(hi[c], -Double.MAX_VALUE);
		}
		for (int i = 0; i < nv; i++) {
			int c = surfaceOf[i];
			if (representative[c] < 0) {
				representative[c] = i;
			}
			for (int k = 0; k < 3; k++) {
				lo[c][k] = Math.min(lo[c][k], p[i * 3 + k]);
				hi[c][k] = Math.max(hi[c][k], p[i * 3 + k]);
			}
		}
		for (int i = 0; i < t.length; i += 3) {
			int a = t[i] * 3, b = t[i + 1] * 3, d = t[i + 2] * 3;
			signed[surfaceOf[t[i]]] += (p[a] * (p[b + 1] * p[d + 2] - p[b + 2] * p[d + 1]) - p[a + 1] * (p[b] * p[d + 2] - p[b + 2] * p[d])
					+ p[a + 2] * (p[b] * p[d + 1] - p[b + 1] * p[d])) / 6.0;
		}
		if (cavityTriangles.length == 0) {
			return new Enclosed(0, new int[0]);
		}
		int cavity = surfaceOf[t[cavityTriangles[0] * 3]];
		/* The triangles of each surface */
		int[] start = new int[count + 1];
		for (int i = 0; i < t.length; i += 3) {
			start[surfaceOf[t[i]] + 1]++;
		}
		for (int c = 0; c < count; c++) {
			start[c + 1] += start[c];
		}
		int[] fill = start.clone();
		int[] trianglesOf = new int[t.length / 3];
		for (int i = 0; i < t.length; i += 3) {
			trianglesOf[fill[surfaceOf[t[i]]]++] = i;
		}
		/* The test point of each surface (a vertex, slightly moved to avoid hits of edges and vertices) */
		double diagonal = Math.max(1e-12, Math.hypot(hi[cavity][0] - lo[cavity][0], Math.hypot(hi[cavity][1] - lo[cavity][1], hi[cavity][2] - lo[cavity][2])));
		double jitter = 1e-7 * diagonal;
		java.util.function.IntFunction<double[]> point = c -> {
			int r = representative[c] * 3;
			return new double[] { p[r], p[r + 1] + jitter * 0.7548776662, p[r + 2] + jitter * 0.5698402910 };
		};
		java.util.function.BiPredicate<Integer, Integer> inside = (c, outer) -> {
			if (lo[c][0] < lo[outer][0] || lo[c][1] < lo[outer][1] || lo[c][2] < lo[outer][2] || hi[c][0] > hi[outer][0]
					|| hi[c][1] > hi[outer][1] || hi[c][2] > hi[outer][2]) {
				return false;
			}
			double[] q = point.apply(c);
			int crossings = 0;
			for (int k = start[outer]; k < start[outer + 1]; k++) {
				int i = trianglesOf[k];
				if (crossesX(q, p, t[i] * 3, t[i + 1] * 3, t[i + 2] * 3)) {
					crossings++;
				}
			}
			return (crossings & 1) == 1;
		};
		/* The objects in the cavity, then only the outermost ones */
		List<Integer> objects = new ArrayList<>();
		for (int c = 0; c < count; c++) {
			if (c != cavity && signed[c] > 0 && representative[c] >= 0 && inside.test(c, cavity)) {
				objects.add(c);
			}
		}
		double volume = 0;
		List<Integer> triangles = new ArrayList<>();
		for (int c : objects) {
			boolean nested = false;
			for (int o : objects) {
				if (o != c && signed[o] > signed[c] && inside.test(c, o)) {
					nested = true;
					break;
				}
			}
			if (!nested) {
				volume += signed[c];
				for (int k = start[c]; k < start[c + 1]; k++) {
					triangles.add(trianglesOf[k] / 3);
				}
			}
		}
		return new Enclosed(volume, triangles.stream().mapToInt(Integer::intValue).toArray());
	}

	/**
	 * Shows the measured volumes (objects, cavities, outlines) as transparent
	 * bodies through the surface, e.g., a cavity inside of the object.
	 */
	public void setShowVolumesThrough(boolean show) {
		showVolumesThrough = show;
	}

	/** Returns true if the measured volumes are shown through the surface. */
	public boolean isShowVolumesThrough() {
		return showVolumesThrough;
	}

	/**
	 * Shows only the measured volumes: the iso surface is hidden (its data and the
	 * measurements stay; the mouse tools still measure on it).
	 */
	public void setShowOnlyVolumes(boolean only) {
		iso.setSurfaceHidden(only);
	}

	/** Returns true if only the measured volumes are shown (the iso surface is hidden). */
	public boolean isShowOnlyVolumes() {
		return iso.isSurfaceHidden();
	}

	/** Returns true if the numbers of the measurements are shown (see setShowNumbers). */
	public boolean isShowNumbers() {
		return showNumbers;
	}

	/*
	 * The numbers of the measurements (in front of the scene, like the object
	 * numbers): {relative x, y, z, number, kind (0 = point or line, 1 = area),
	 * selected, area index}
	 */
	private void renderMeasurementNumbers(GL2 gl, double[] b, boolean flip, float pixelScale) {
		if (!showNumbers || points.isEmpty() && areas.isEmpty()) {
			return;
		}
		List<double[]> labels = new ArrayList<>();
		for (int i = 0; i < points.size(); i++) {
			double[] p = points.get(i);
			int kind = kindOf(p);
			/* A line or an angle: only at its last point */
			if (kind != POINT_SINGLE && i + 1 < points.size() && kindOf(points.get(i + 1)) == kind
					&& pathOf(points.get(i + 1)) == pathOf(p)) {
				continue;
			}
			boolean selected = kind == POINT_SINGLE ? i == selectedPoint : pathOf(p) == selectedPath && kind == selectedKind;
			labels.add(new double[] { p[0], p[1], p[2], i + 1, 0, selected ? 1 : 0 });
		}
		for (int i = 0; i < areas.size(); i++) {
			Area a = areas.get(i);
			List<double[]> boundary = a.hits.isEmpty() ? a.controls : a.hits;
			if (boundary.isEmpty()) {
				continue;
			}
			/* Above the highest point of the outline in the view (not over the area, its handles or an inner area) */
			labels.add(new double[] { 0, 0, 0, i + 1, 1, i == selectedArea ? 1 : 0, i });
		}
		ensureAtlas(gl, pixelScale);
		double[] mv = new double[16], pr = new double[16];
		int[] vp = new int[4];
		gl.glGetDoublev(GL2.GL_MODELVIEW_MATRIX, mv, 0);
		gl.glGetDoublev(GL2.GL_PROJECTION_MATRIX, pr, 0);
		gl.glGetIntegerv(GL2.GL_VIEWPORT, vp, 0);
		double[] matrix = Clipping.multiply(pr, mv);
		if (hiding) {
			/* Not the numbers of hidden points and areas (an area: if no part of its outline is visible) */
			double[] front = Clipping.multiply(pr, hidingMatrix);
			labels.removeIf(l -> {
				if (l[4] == 0) {
					return !isVisible(gl, front, vp, b, flip, l);
				}
				Area area = areas.get((int) l[6]);
				List<double[]> boundary = area.hits.isEmpty() ? area.controls : area.hits;
				int step = Math.max(1, (boundary.size() + 15) / 16);
				for (int i = 0; i < boundary.size(); i += step) {
					if (isVisible(gl, front, vp, b, flip, boundary.get(i))) {
						return false;
					}
				}
				return true;
			});
		}
		/* {x0, y0, x1, y1, number, kind, selected, the box with the mark x0, y0, x1, y1} in window pixels, the selected labels first */
		List<int[]> placed = new ArrayList<>();
		int pad = Math.max(1, Math.round(pixelScale));
		for (int pass = 0; pass < 2; pass++) {
			for (double[] l : labels) {
				boolean selected = l[5] == 1;
				if (selected != (pass == 0)) {
					continue;
				}
				int number = (int) l[3];
				int scale = selected ? 3 : 2;
				int width = atlas.width(number) * scale / 2, height = atlas.cellHeight * scale / 2;
				int offset = Math.round(6 * pixelScale);
				/* The space of the mark (the circle, the underline) */
				int mark = Math.max(2, Math.round(2 * pixelScale));
				/* The places of the number (window pixels, centers): the first free one is used */
				List<int[]> candidates = new ArrayList<>();
				if (l[4] == 1) {
					/* An area: above, below and right of its outline in the view (not over the area or an inner area) */
					Area area = areas.get((int) l[6]);
					List<double[]> boundary = area.hits.isEmpty() ? area.controls : area.hits;
					double[] top = null, bottom = null, right = null;
					for (double[] q : boundary) {
						double[] w = normalized(matrix, b, flip, q);
						if (w == null) {
							continue;
						}
						if (top == null || w[1] > top[1]) {
							top = w;
						}
						if (bottom == null || w[1] < bottom[1]) {
							bottom = w;
						}
						if (right == null || w[0] > right[0]) {
							right = w;
						}
					}
					if (top == null) {
						continue;
					}
					int ring = Math.max(width, height) / 2 + 2 * mark;
					candidates.add(new int[] { wx(top, vp), wy(top, vp) + offset + ring });
					candidates.add(new int[] { wx(bottom, vp), wy(bottom, vp) - offset - ring });
					candidates.add(new int[] { wx(right, vp) + offset + ring, wy(right, vp) });
				} else {
					/* A point: up right, up left, down right and down left */
					double[] w = normalized(matrix, b, flip, l);
					if (w == null) {
						continue;
					}
					int px = wx(w, vp), py = wy(w, vp);
					candidates.add(new int[] { px + offset + width / 2, py + offset });
					candidates.add(new int[] { px - offset - width / 2, py + offset });
					candidates.add(new int[] { px + offset + width / 2, py - offset - height / 2 });
					candidates.add(new int[] { px - offset - width / 2, py - offset - height / 2 });
				}
				int[] chosen = null;
				for (int[] cand : candidates) {
					if (cand[0] < -vp[2] / 10 || cand[0] > vp[2] * 11 / 10 || cand[1] < -vp[3] / 10 || cand[1] > vp[3] * 11 / 10) {
						continue;
					}
					int x0 = cand[0] - width / 2, y0 = cand[1] - height / 2;
					/*
					 * The text and the space of its mark (7 - 10): the circle of an area number,
					 * the underline of a point number
					 */
					int radius = Math.max(width, height) / 2 + 2 * mark;
					int[] r = l[4] == 1
							? new int[] { x0, y0, x0 + width, y0 + height, number, 1, selected ? 1 : 0, cand[0] - radius,
									cand[1] - radius, cand[0] + radius, cand[1] + radius }
							: new int[] { x0, y0, x0 + width, y0 + height, number, 0, selected ? 1 : 0, x0 - mark, y0 - 3 * mark,
									x0 + width + mark, y0 + height };
					boolean free = true;
					for (int[] q : placed) {
						if (r[7] < q[9] - pad && r[9] > q[7] + pad && r[8] < q[10] - pad && r[10] > q[8] + pad) {
							free = false;
							break;
						}
					}
					if (free) {
						chosen = r;
						break;
					}
					if (selected && chosen == null) {
						/* The selected number always (at its first place if no place is free) */
						chosen = r;
					}
				}
				if (chosen != null) {
					placed.add(chosen);
				}
			}
		}
		gl.glPushAttrib(GL2.GL_ENABLE_BIT | GL2.GL_CURRENT_BIT | GL2.GL_COLOR_BUFFER_BIT | GL2.GL_TEXTURE_BIT
				| GL2.GL_DEPTH_BUFFER_BIT | GL2.GL_LINE_BIT);
		gl.glMatrixMode(GL2.GL_PROJECTION);
		gl.glPushMatrix();
		gl.glLoadIdentity();
		gl.glOrtho(0, vp[2], 0, vp[3], -1, 1);
		gl.glMatrixMode(GL2.GL_MODELVIEW);
		gl.glPushMatrix();
		gl.glLoadIdentity();
		gl.glDisable(GL2.GL_LIGHTING);
		gl.glDisable(GL2.GL_DEPTH_TEST);
		gl.glDisable(GL2.GL_CULL_FACE);
		gl.glDisable(GL2.GL_TEXTURE_3D);
		gl.glDisable(GL2.GL_CLIP_PLANE0);
		gl.glEnable(GL2.GL_TEXTURE_2D);
		gl.glEnable(GL2.GL_BLEND);
		gl.glBlendFunc(GL2.GL_SRC_ALPHA, GL2.GL_ONE_MINUS_SRC_ALPHA);
		gl.glTexEnvi(GL2.GL_TEXTURE_ENV, GL2.GL_TEXTURE_ENV_MODE, GL2.GL_MODULATE);
		gl.glBindTexture(GL2.GL_TEXTURE_2D, atlas.texture);
		gl.glBegin(GL2.GL_QUADS);
		for (int pass = 0; pass < 2; pass++) {
			for (int[] r : placed) {
				if ((r[6] == 1) != (pass == 1)) {
					continue;
				}
				numberColor(gl, r);
				String text = String.valueOf(r[4]);
				float scale = r[6] == 1 ? 1.5f : 1f;
				float x = r[0];
				float h = atlas.cellHeight * scale;
				for (int k = 0; k < text.length(); k++) {
					int digit = text.charAt(k) - '0';
					float w = atlas.cellWidth * scale;
					float u0 = digit * atlas.u, u1 = (digit + 1) * atlas.u, v1 = atlas.v;
					gl.glTexCoord2f(u0, v1);
					gl.glVertex2f(x, r[1]);
					gl.glTexCoord2f(u1, v1);
					gl.glVertex2f(x + w, r[1]);
					gl.glTexCoord2f(u1, 0);
					gl.glVertex2f(x + w, r[1] + h);
					gl.glTexCoord2f(u0, 0);
					gl.glVertex2f(x, r[1] + h);
					x += atlas.advance * scale;
				}
			}
		}
		gl.glEnd();
		gl.glBindTexture(GL2.GL_TEXTURE_2D, 0);
		/* The marks: a circle around an area number, an underline below a point number (dark outline, then the color) */
		gl.glDisable(GL2.GL_TEXTURE_2D);
		float scale = Math.max(1f, pixelScale);
		for (int outline = 0; outline < 2; outline++) {
			for (int[] r : placed) {
				/* The half width of the mark (wider for the selected number), the outline 1 pixel more */
				float half = (r[6] == 1 ? 1.1f : 0.8f) * scale + (outline == 0 ? scale : 0);
				if (outline == 0) {
					gl.glColor4f(0.05f, 0.05f, 0.1f, 0.85f);
				} else {
					numberColor(gl, r);
				}
				if (r[5] == 1) {
					/* A ring (filled between two circles: no gaps of wide lines) */
					float cx = (r[7] + r[9]) / 2f, cy = (r[8] + r[10]) / 2f, radius = (r[9] - r[7]) / 2f - 2 * scale;
					gl.glBegin(GL2.GL_TRIANGLE_STRIP);
					for (int k = 0; k <= 48; k++) {
						double t = 2 * Math.PI * k / 48;
						double cos = Math.cos(t), sin = Math.sin(t);
						gl.glVertex2d(cx + (radius - half) * cos, cy + (radius - half) * sin);
						gl.glVertex2d(cx + (radius + half) * cos, cy + (radius + half) * sin);
					}
					gl.glEnd();
				} else {
					/* An underline (a thin rectangle below the number) */
					float y = r[1] - 2 * scale;
					gl.glBegin(GL2.GL_QUADS);
					gl.glVertex2f(r[0] - (outline == 0 ? scale : 0), y - half);
					gl.glVertex2f(r[2] + (outline == 0 ? scale : 0), y - half);
					gl.glVertex2f(r[2] + (outline == 0 ? scale : 0), y + half);
					gl.glVertex2f(r[0] - (outline == 0 ? scale : 0), y + half);
					gl.glEnd();
				}
			}
		}
		gl.glMatrixMode(GL2.GL_PROJECTION);
		gl.glPopMatrix();
		gl.glMatrixMode(GL2.GL_MODELVIEW);
		gl.glPopMatrix();
		gl.glPopAttrib();
	}

	/* The color of a measurement number: selected yellow, an area green, a point blue */
	private static void numberColor(GL2 gl, int[] r) {
		if (r[6] == 1) {
			gl.glColor4f(1f, 0.9f, 0.1f, 1f);
		} else if (r[5] == 1) {
			gl.glColor4f(0.55f, 1f, 0.55f, 1f);
		} else {
			gl.glColor4f(0.55f, 0.85f, 1f, 1f);
		}
	}

	/* The window pixels of normalized device coordinates */
	private static int wx(double[] n, int[] vp) {
		return (int) Math.round((n[0] + 1) / 2 * vp[2]);
	}

	private static int wy(double[] n, int[] vp) {
		return (int) Math.round((n[1] + 1) / 2 * vp[3]);
	}

	/* The normalized device coordinates of a relative position (null if behind the camera) */
	private static double[] normalized(double[] matrix, double[] b, boolean flip, double[] r) {
		double y = flip ? b[2] + r[1] * (b[3] - b[2]) : b[3] - r[1] * (b[3] - b[2]);
		double[] c = Clipping.transform(matrix, new double[] { b[0] + r[0] * (b[1] - b[0]), y, b[4] + r[2] * (b[5] - b[4]), 1 });
		return c[3] <= 0 ? null : new double[] { c[0] / c[3], c[1] / c[3] };
	}

	/*
	 * The numbers of the measured objects at the centroids (in front of the scene):
	 * textured quads of the digits of an atlas (one batch), overlapping labels are
	 * not drawn (the selected label always)!
	 */
	private void renderObjectLabels(GL2 gl, double[] b, boolean flip, float pixelScale) {
		labelBounds.clear();
		if (!highlightObjects || !objectsShown || objectLabels == null || objectLabels.length == 0) {
			return;
		}
		IsoSurface.MeasureData m = iso.getMeasureData();
		if (m == null || m.triangles != objectMesh || !iso.isDisplayed()) {
			return;
		}
		ensureAtlas(gl, pixelScale);
		double[] mv = new double[16], pr = new double[16];
		int[] vp = new int[4];
		gl.glGetDoublev(GL2.GL_MODELVIEW_MATRIX, mv, 0);
		gl.glGetDoublev(GL2.GL_PROJECTION_MATRIX, pr, 0);
		gl.glGetIntegerv(GL2.GL_VIEWPORT, vp, 0);
		double[] matrix = Clipping.multiply(pr, mv);
		labelViewportHeight = vp[3];
		/* The positions of the labels (window pixels), the selected label first */
		List<int[]> placed = new ArrayList<>();
		int pad = Math.max(1, Math.round(pixelScale));
		int count = objectLabels.length;
		for (int pass = 0; pass < 2; pass++) {
			for (int i = 0; i < count; i++) {
				double[] l = objectLabels[i];
				int number = (int) l[3];
				boolean selected = number == selectedObject;
				if (selected != (pass == 0)) {
					continue;
				}
				double y = flip ? b[2] + l[1] * (b[3] - b[2]) : b[3] - l[1] * (b[3] - b[2]);
				double[] c = Clipping.transform(matrix,
						new double[] { b[0] + l[0] * (b[1] - b[0]), y, b[4] + l[2] * (b[5] - b[4]), 1 });
				if (c[3] <= 0) {
					continue;
				}
				double nx = c[0] / c[3], ny = c[1] / c[3];
				if (nx < -1.1 || nx > 1.1 || ny < -1.1 || ny > 1.1) {
					continue; // outside of the view
				}
				int wx = (int) Math.round((nx + 1) / 2 * vp[2]);
				int wy = (int) Math.round((ny + 1) / 2 * vp[3]);
				int scale = selected ? 3 : 2; // the selected label 1.5 times larger
				int width = atlas.width(number) * scale / 2, height = atlas.cellHeight * scale / 2;
				int[] r = { wx - width / 2, wy - height / 2, wx - width / 2 + width, wy - height / 2 + height, number,
						selected ? 1 : 0 };
				/* Not over another label */
				boolean free = true;
				for (int[] q : placed) {
					if (r[0] < q[2] - pad && r[2] > q[0] + pad && r[1] < q[3] - pad && r[3] > q[1] + pad) {
						free = false;
						break;
					}
				}
				if (free || selected) {
					placed.add(r);
					labelBounds.add(new int[] { vp[0] + r[0], vp[1] + r[1], vp[0] + r[2], vp[1] + r[3], number });
				}
			}
		}
		/* All labels in one batch (window coordinates) */
		gl.glPushAttrib(GL2.GL_ENABLE_BIT | GL2.GL_CURRENT_BIT | GL2.GL_COLOR_BUFFER_BIT | GL2.GL_TEXTURE_BIT
				| GL2.GL_DEPTH_BUFFER_BIT);
		gl.glMatrixMode(GL2.GL_PROJECTION);
		gl.glPushMatrix();
		gl.glLoadIdentity();
		gl.glOrtho(0, vp[2], 0, vp[3], -1, 1);
		gl.glMatrixMode(GL2.GL_MODELVIEW);
		gl.glPushMatrix();
		gl.glLoadIdentity();
		gl.glDisable(GL2.GL_LIGHTING);
		gl.glDisable(GL2.GL_DEPTH_TEST);
		gl.glDisable(GL2.GL_CULL_FACE);
		gl.glDisable(GL2.GL_TEXTURE_3D);
		gl.glDisable(GL2.GL_CLIP_PLANE0);
		gl.glEnable(GL2.GL_TEXTURE_2D);
		gl.glEnable(GL2.GL_BLEND);
		gl.glBlendFunc(GL2.GL_SRC_ALPHA, GL2.GL_ONE_MINUS_SRC_ALPHA);
		gl.glTexEnvi(GL2.GL_TEXTURE_ENV, GL2.GL_TEXTURE_ENV_MODE, GL2.GL_MODULATE);
		gl.glBindTexture(GL2.GL_TEXTURE_2D, atlas.texture);
		gl.glBegin(GL2.GL_QUADS);
		/* The other labels first, the selected label on top */
		for (int pass = 0; pass < 2; pass++) {
			for (int[] r : placed) {
				if ((r[5] == 1) != (pass == 1)) {
					continue;
				}
				if (r[5] == 1) {
					gl.glColor4f(1f, 0.9f, 0.1f, 1f);
				} else {
					gl.glColor4f(1f, 1f, 1f, 1f);
				}
				String text = String.valueOf(r[4]);
				float scale = r[5] == 1 ? 1.5f : 1f;
				float x = r[0];
				float h = atlas.cellHeight * scale;
				for (int k = 0; k < text.length(); k++) {
					int digit = text.charAt(k) - '0';
					float w = atlas.cellWidth * scale;
					float u0 = digit * atlas.u, u1 = (digit + 1) * atlas.u, v1 = atlas.v;
					gl.glTexCoord2f(u0, v1);
					gl.glVertex2f(x, r[1]);
					gl.glTexCoord2f(u1, v1);
					gl.glVertex2f(x + w, r[1]);
					gl.glTexCoord2f(u1, 0);
					gl.glVertex2f(x + w, r[1] + h);
					gl.glTexCoord2f(u0, 0);
					gl.glVertex2f(x, r[1] + h);
					x += atlas.advance * scale;
				}
			}
		}
		gl.glEnd();
		gl.glBindTexture(GL2.GL_TEXTURE_2D, 0);
		gl.glMatrixMode(GL2.GL_PROJECTION);
		gl.glPopMatrix();
		gl.glMatrixMode(GL2.GL_MODELVIEW);
		gl.glPopMatrix();
		gl.glPopAttrib();
	}

	/*
	 * A texture with the digits 0 - 9 (white with a dark outline, colored with
	 * the vertex color)!
	 */
	private static final class DigitAtlas {
		final int size;
		final int cellWidth, cellHeight, advance;
		/* The size of a cell in texture coordinates */
		final float u, v;
		final int texture;

		DigitAtlas(GL2 gl, int size) {
			this.size = size;
			java.awt.Font font = new java.awt.Font("SansSerif", java.awt.Font.BOLD, size * 3 / 2);
			/* Drawn with the size of the selected label (scaled down for the others) */
			java.awt.image.BufferedImage probe = new java.awt.image.BufferedImage(1, 1,
					java.awt.image.BufferedImage.TYPE_INT_ARGB);
			java.awt.Graphics2D pg = probe.createGraphics();
			java.awt.FontMetrics fm = pg.getFontMetrics(font);
			int digitWidth = 0;
			for (char ch = '0'; ch <= '9'; ch++) {
				digitWidth = Math.max(digitWidth, fm.charWidth(ch));
			}
			pg.dispose();
			int outline = Math.max(2, size / 6);
			int cw = digitWidth + 2 * outline, ch = fm.getAscent() + fm.getDescent() + 2 * outline;
			/* The cells in the size of the normal labels (the selected label is scaled up) */
			cellWidth = cw * 2 / 3;
			cellHeight = ch * 2 / 3;
			advance = (digitWidth - outline / 2) * 2 / 3;
			int tw = Integer.highestOneBit(cw * 10 - 1) << 1, th = Integer.highestOneBit(ch - 1) << 1;
			java.awt.image.BufferedImage image = new java.awt.image.BufferedImage(tw, th,
					java.awt.image.BufferedImage.TYPE_INT_ARGB);
			java.awt.Graphics2D g = image.createGraphics();
			g.setRenderingHint(java.awt.RenderingHints.KEY_ANTIALIASING, java.awt.RenderingHints.VALUE_ANTIALIAS_ON);
			g.setRenderingHint(java.awt.RenderingHints.KEY_TEXT_ANTIALIASING,
					java.awt.RenderingHints.VALUE_TEXT_ANTIALIAS_ON);
			g.setRenderingHint(java.awt.RenderingHints.KEY_STROKE_CONTROL, java.awt.RenderingHints.VALUE_STROKE_PURE);
			for (int d = 0; d < 10; d++) {
				java.awt.font.TextLayout layout = new java.awt.font.TextLayout(String.valueOf(d), font,
						g.getFontRenderContext());
				java.awt.Shape shape = layout.getOutline(java.awt.geom.AffineTransform.getTranslateInstance(
						d * cw + outline + (digitWidth - fm.charWidth('0' + d)) / 2.0, outline + fm.getAscent()));
				g.setColor(new java.awt.Color(0, 0, 0, 230));
				g.setStroke(new java.awt.BasicStroke(outline * 2, java.awt.BasicStroke.CAP_ROUND,
						java.awt.BasicStroke.JOIN_ROUND));
				g.draw(shape);
				g.setColor(java.awt.Color.WHITE);
				g.fill(shape);
			}
			g.dispose();
			u = cw / (float) tw;
			v = ch / (float) th;
			java.nio.ByteBuffer buffer = com.jogamp.common.nio.Buffers.newDirectByteBuffer(tw * th * 4);
			int[] argb = image.getRGB(0, 0, tw, th, null, 0, tw);
			for (int pixel : argb) {
				buffer.put((byte) ((pixel >> 16) & 0xff)).put((byte) ((pixel >> 8) & 0xff)).put((byte) (pixel & 0xff))
						.put((byte) ((pixel >> 24) & 0xff));
			}
			buffer.rewind();
			int[] id = new int[1];
			gl.glGenTextures(1, id, 0);
			texture = id[0];
			gl.glBindTexture(GL2.GL_TEXTURE_2D, texture);
			gl.glPixelStorei(GL2.GL_UNPACK_ALIGNMENT, 4);
			gl.glTexParameteri(GL2.GL_TEXTURE_2D, GL2.GL_TEXTURE_MIN_FILTER, GL2.GL_LINEAR);
			gl.glTexParameteri(GL2.GL_TEXTURE_2D, GL2.GL_TEXTURE_MAG_FILTER, GL2.GL_LINEAR);
			gl.glTexParameteri(GL2.GL_TEXTURE_2D, GL2.GL_TEXTURE_WRAP_S, GL2.GL_CLAMP_TO_EDGE);
			gl.glTexParameteri(GL2.GL_TEXTURE_2D, GL2.GL_TEXTURE_WRAP_T, GL2.GL_CLAMP_TO_EDGE);
			gl.glTexImage2D(GL2.GL_TEXTURE_2D, 0, GL2.GL_RGBA, tw, th, 0, GL2.GL_RGBA, GL2.GL_UNSIGNED_BYTE, buffer);
			gl.glBindTexture(GL2.GL_TEXTURE_2D, 0);
		}

		/* The width of a number (window pixels of the normal size) */
		int width(int number) {
			int digits = String.valueOf(number).length();
			return advance * (digits - 1) + cellWidth;
		}

		void dispose(GL2 gl) {
			gl.glDeleteTextures(1, new int[] { texture }, 0);
		}
	}

	private static void vertex(GL2 gl, double[] b, boolean flip, double[] r) {
		double y = flip ? b[2] + r[1] * (b[3] - b[2]) : b[3] - r[1] * (b[3] - b[2]);
		gl.glVertex3d(b[0] + r[0] * (b[1] - b[0]), y, b[4] + r[2] * (b[5] - b[4]));
	}

	/* ------------------------------ Table ------------------------------ */

	/* The decimals of the tables and the CSV files (-1: full precision, see setDecimals) */
	private static volatile int decimals = 4;

	/**
	 * Sets the number of decimals of the values in the tables and in the CSV files
	 * of the matrices (default 4). -1 shows the full precision: the shortest
	 * decimal number which gives the same double value when it is read (no
	 * rounding).
	 *
	 * @param digits the decimals (0 - 15) or -1 for the full precision
	 */
	public void setDecimals(int digits) {
		decimals = digits < 0 ? -1 : Math.min(15, digits);
	}

	/** Returns the decimals of the tables (see setDecimals, -1 = full precision). */
	public int getDecimals() {
		return decimals;
	}

	/**
	 * Formats a value like the tables of the measurements (see setDecimals).
	 *
	 * @param v the value
	 * @return the text
	 */
	public static String formatValue(double v) {
		return format(v);
	}

	private static String format(double v) {
		if (Double.isNaN(v)) {
			return "NaN";
		}
		if (Double.isInfinite(v)) {
			return v > 0 ? "Infinity" : "-Infinity";
		}
		if (v == 0) {
			return "0";
		}
		int d = decimals;
		if (d < 0) {
			/* The shortest representation which is read as the same double (without an exponent) */
			return new java.math.BigDecimal(Double.toString(v)).stripTrailingZeros().toPlainString();
		}
		if (d == 4) {
			return IJ.d2s(v, 4, 9);
		}
		/* Small values with the significant digits (else they would be 0) */
		if (d > 0 && Math.abs(v) < Math.pow(10, -(d - 1))) {
			return String.format(java.util.Locale.ROOT, "%." + (d - 1) + "E", v);
		}
		return new java.math.BigDecimal(v).setScale(d, java.math.RoundingMode.HALF_UP).toPlainString();
	}

	/*
	 * Opens the table below the 3D view (in a new stack) if it is in the stack of
	 * the 3D view (else the 3D view is hidden and not rendered)!
	 */
	static void keep3dViewVisible(IWorkbenchWindow window, IWorkbenchPage page, IViewPart table) {
		try {
			MUIElement tableElement = table == null ? null : sharedRef(table);
			MUIElement spaceElement = sharedRef(page.findViewReference("com.eco.bio7.spatial"));
			if (spaceElement == null || !((Object) spaceElement.getParent() instanceof MPartStack)) {
				return;
			}
			MPartStack spaceStack = (MPartStack) (Object) spaceElement.getParent();
			/*
			 * The other views of the stack of the 3D view (e.g., the Bio7 table, the
			 * snippets of Eclipse): moved to a stack below, else an empty view of the
			 * stack (e.g., the snippets) would be shown instead of the 3D view or stay
			 * as an empty panel when the 3D view is closed
			 */
			java.util.List<MUIElement> others = new java.util.ArrayList<>();
			for (MUIElement e : spaceStack.getChildren()) {
				if (e != spaceElement && e.isToBeRendered()) {
					others.add(e);
				}
			}
			if (others.isEmpty()) {
				return;
			}
			EModelService modelService = window.getService(EModelService.class);
			MPartStack stack = modelService.createModelElement(MPartStack.class);
			stack.setElementId("com.eco.bio7.spatial.tableStack");
			/* The new stack below the 3D view (the 3D view keeps 65 percent) */
			modelService.insert((MPartSashContainerElement) stack, (MPartSashContainerElement) spaceStack,
					EModelService.BELOW, 0.35f);
			@SuppressWarnings("unchecked")
			MElementContainer<MUIElement> target = (MElementContainer<MUIElement>) (MElementContainer<?>) stack;
			for (MUIElement e : others) {
				modelService.move(e, target);
			}
			/* The table selected in the new stack if it is one of the moved views */
			MUIElement selected = tableElement != null && others.contains(tableElement) ? tableElement : others.get(0);
			stack.setSelectedElement((org.eclipse.e4.ui.model.application.ui.basic.MStackElement) selected);
			spaceStack.setSelectedElement((org.eclipse.e4.ui.model.application.ui.basic.MStackElement) spaceElement);
		} catch (RuntimeException e) {
			e.printStackTrace();
		}
	}

	/* The element of a view in the perspective (the placeholder of the shared part) */
	private static MUIElement sharedRef(Object view) {
		IViewPart part = view instanceof IViewReference ? ((IViewReference) view).getView(false)
				: view instanceof IViewPart ? (IViewPart) view : null;
		if (part == null) {
			return null;
		}
		MPart mpart = part.getSite().getService(MPart.class);
		if (mpart == null) {
			return null;
		}
		MPlaceholder placeholder = mpart.getCurSharedRef();
		return placeholder != null ? placeholder : mpart;
	}

	/*
	 * Opens the Bio7 table and creates a new sheet with the column names and the
	 * rows (in the user interface thread)!
	 */
	private static Grid showSheet(String name, String[] header, List<String[]> rows, int[] rowColors) {
		Grid[] result = new Grid[1];
		Display display = PlatformUI.getWorkbench().getDisplay();
		display.syncExec(() -> {
			try {
				IWorkbenchWindow window = PlatformUI.getWorkbench().getActiveWorkbenchWindow();
				if (window == null && PlatformUI.getWorkbench().getWorkbenchWindowCount() > 0) {
					window = PlatformUI.getWorkbench().getWorkbenchWindows()[0];
				}
				if (window == null) {
					return;
				}
				IWorkbenchPage page = window.getActivePage();
				IViewPart table = page.showView(RTable.ID, null, IWorkbenchPage.VIEW_CREATE);
				keep3dViewVisible(window, page, table);
				page.bringToTop(table);
			} catch (PartInitException e) {
				e.printStackTrace();
				return;
			}
			if (RTable.getGrid() == null || RTable.getTabFolder() == null) {
				return;
			}
			Bio7Grid.createSheet(header.length, Math.max(1, rows.size()), name);
			Grid grid = RTable.getGrid();
			for (int j = 0; j < header.length; j++) {
				GridColumn column = grid.getColumn(j);
				column.setText(header[j]);
				int chars = header[j].length();
				for (String[] row : rows) {
					chars = Math.max(chars, row[j] != null ? row[j].length() : 0);
				}
				column.setWidth(Math.max(80, chars * 9 + 24));
			}
			for (int i = 0; i < rows.size(); i++) {
				for (int j = 0; j < header.length; j++) {
					grid.getItem(i).setText(j, rows.get(i)[j]);
				}
				/* The color of the object (like in the 3D view) */
				if (rowColors != null && i < rowColors.length && rowColors[i] >= 0) {
					int rgb = rowColors[i];
					grid.getItem(i).setBackground(0, new Color(grid.getDisplay(), (rgb >> 16) & 0xff, (rgb >> 8) & 0xff,
							rgb & 0xff));
				}
			}
			CTabFolder folder = RTable.getTabFolder();
			folder.setSelection(folder.getItemCount() - 1);
			result[0] = grid;
		});
		return result[0];
	}
}

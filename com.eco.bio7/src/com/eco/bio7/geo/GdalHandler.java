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

import org.eclipse.core.commands.AbstractHandler;
import org.eclipse.core.commands.ExecutionEvent;
import org.eclipse.core.resources.IFile;
import org.eclipse.core.runtime.IAdaptable;
import org.eclipse.core.runtime.IProgressMonitor;
import org.eclipse.core.runtime.IStatus;
import org.eclipse.core.runtime.Status;
import org.eclipse.core.runtime.jobs.Job;
import org.eclipse.jface.dialogs.Dialog;
import org.eclipse.jface.dialogs.IDialogConstants;
import org.eclipse.jface.dialogs.MessageDialog;
import org.eclipse.jface.viewers.ISelection;
import org.eclipse.jface.viewers.IStructuredSelection;
import org.eclipse.jface.window.Window;
import org.eclipse.swt.SWT;
import org.eclipse.swt.layout.GridData;
import org.eclipse.swt.widgets.Composite;
import org.eclipse.swt.widgets.Control;
import org.eclipse.swt.widgets.DirectoryDialog;
import org.eclipse.swt.widgets.Display;
import org.eclipse.swt.widgets.FileDialog;
import org.eclipse.swt.widgets.Shell;
import org.eclipse.swt.widgets.Text;
import org.eclipse.ui.handlers.HandlerUtil;

import com.eco.bio7.gdal.Gdal;
import com.eco.bio7.gdal.ui.GdalActivation;

import ij.ImagePlus;
import ij.WindowManager;
import ij.gui.Roi;
import ij.plugin.frame.RoiManager;

/**
 * The commands of GDAL (the GDAL view of the Geo perspective and the context menu of files): the
 * file of the selection (Project Explorer) or of a file dialog. GDAL is loaded
 * when it is used (activated in the preferences, a new library is tested
 * first).
 */
public class GdalHandler extends AbstractHandler {

	public static final String OPEN_IMAGEJ = "com.eco.bio7.gdal.openImageJ", EXPORT_GEOTIFF = "com.eco.bio7.gdal.exportGeoTiff",
			VECTOR_ROIS = "com.eco.bio7.gdal.vectorRois", EXPORT_ROI_LAYERS = "com.eco.bio7.gdal.exportRoiLayers",
			TO_R = "com.eco.bio7.gdal.toR", TO_PYTHON = "com.eco.bio7.gdal.toPython", RASTER_FROM_SCRIPT = "com.eco.bio7.gdal.rasterFromScript",
			VECTORS_FROM_SCRIPT = "com.eco.bio7.gdal.vectorsFromScript", VECTOR_MAP = "com.eco.bio7.gdal.vectorMap", TO_WORLDWIND = "com.eco.bio7.gdal.toWorldWind", GEO_PANEL = "com.eco.bio7.gdal.geoPanel", RASTER_WORLDWIND = "com.eco.bio7.gdal.rasterWorldWind",
			VECTOR_WORLDWIND = "com.eco.bio7.gdal.vectorWorldWind", INFO = "com.eco.bio7.gdal.info", PREFERENCES = "com.eco.bio7.gdal.openPreferences";

	@Override
	public Object execute(ExecutionEvent event) {
		Shell shell = shell(event);
		String id = event.getCommand().getId();
		if (PREFERENCES.equals(id)) {
			GdalActivation.openPreferences(shell);
			return null;
		}
		if (GEO_PANEL.equals(id)) {
			/* Also for images calibrated in map units (without GDAL) */
			if (com.eco.bio7.gdal.ui.GdalPreferences.isEnabled()) {
				GdalActivation.ensureLoaded(shell);
			}
			GeoView.show(true);
			return null;
		}
		if (!GdalActivation.ensureLoaded(shell)) {
			return null;
		}
		switch (id) {
		case OPEN_IMAGEJ -> {
			Path file = file(event, shell, "Open a raster with GDAL", SWT.OPEN, GeoFormats.filters("Raster files", GeoFormats.RASTER));
			if (file != null) {
				openRaster(shell, file);
			}
		}
		case VECTOR_MAP -> {
			Path chosen = file(event, shell, "Open a vector file (or a table with coordinates) as map", SWT.OPEN, GeoFormats.filters("Vector files and tables", GeoFormats.VECTOR));
			if (chosen != null) {
				vectorMap(shell, chosen);
			}
		}
		case EXPORT_GEOTIFF -> {
			ImagePlus imp = WindowManager.getCurrentImage();
			if (imp == null) {
				MessageDialog.openInformation(shell, "GDAL", "No ImageJ image is open.");
				return null;
			}
			/* GeoTIFF and the other raster formats of GDAL */
			GeoSaveImage.save(shell, imp);
		}
		case VECTOR_ROIS -> {
			ImagePlus imp = georeferencedImage(shell);
			if (imp == null) {
				return null;
			}
			Path chosen = file(event, shell, "Vectors (or a table with coordinates) as ROIs of " + imp.getTitle(), SWT.OPEN, GeoFormats.filters("Vector files and tables", GeoFormats.VECTOR));
			if (chosen != null) {
				vectorRois(shell, imp, chosen);
			}
		}
		case EXPORT_ROI_LAYERS -> {
			ImagePlus imp = georeferencedImage(shell);
			if (imp == null) {
				return null;
			}
			GdalExportDialog d = new GdalExportDialog(shell, imp);
			if (!d.hasRois()) {
				MessageDialog.openInformation(shell, "GDAL", "There are no ROIs in the ROI Manager (or in the overlay of " + imp.getTitle() + ").");
				return null;
			}
			if (d.open() != Window.OK) {
				return null;
			}
			Path target;
			String base = GdalExport.layerName(imp.getShortTitle());
			if (d.chosenFormat == GdalExport.Format.SHAPEFILE) {
				DirectoryDialog dd = new DirectoryDialog(shell);
				dd.setText("A folder for the Shapefiles");
				String f = dd.open();
				target = f == null ? null : Path.of(f);
			} else {
				FileDialog fd = new FileDialog(shell, SWT.SAVE);
				boolean kml = d.chosenFormat == GdalExport.Format.KML;
				fd.setText("Export ROIs as " + (kml ? "KMZ (or KML)" : d.chosenFormat.label.replaceAll(" \\(.*", "")));
				fd.setFilterExtensions(kml ? new String[] { "*.kmz", "*.kml" } : new String[] { "*" + d.chosenFormat.extension });
				/* The macOS panel appends an extension it doesn't know (.gpkg) to the name */
				fd.setFileName(base + ("cocoa".equals(SWT.getPlatform()) ? "" : d.chosenFormat.extension));
				fd.setOverwrite(true);
				String f = fd.open();
				if (f != null && !f.toLowerCase().endsWith(d.chosenFormat.extension) && !(kml && f.toLowerCase().endsWith(".kml"))) {
					f += d.chosenFormat.extension;
				}
				target = f == null ? null : Path.of(f);
			}
			if (target != null) {
				Roi[] rois = d.rois;
				run("Export ROIs of " + imp.getTitle(), shell, () -> {
					GdalExport.Result r = GdalExport.export(imp, rois, target, d.chosenFormat, d.groupLayers, d.withImage, d.withOverlays);
					System.out.println("GDAL: " + target + ": " + r.describe());
					for (String w : r.warnings()) {
						System.out.println("GDAL: " + w);
					}
				});
			}
		}
		case TO_R, TO_PYTHON -> {
			ImagePlus imp = georeferencedImage(shell);
			if (imp == null) {
				return null;
			}
			/* The ids of the ROIs (before they are converted to the image: the layers of R and Python update the ROIs they came from) */
			RoiManager ids = RoiManager.getInstance2();
			if (ids != null) {
				for (Roi roi : ids.getRoisAsArray()) {
					GeoAttributes.id(roi);
				}
			}
			Roi[] rois = GdalExportDialog.rois(imp);
			boolean r = TO_R.equals(id);
			run((r ? "To R: " : "To Python: ") + imp.getTitle(), shell, () -> System.out.println("GDAL: " + (r ? GdalTransfer.toR(imp, rois) : GdalTransfer.toPython(imp, rois))));
		}
		case RASTER_FROM_SCRIPT -> {
			GeoScriptDialog d = new GeoScriptDialog(shell, true, null);
			if (d.open() != Window.OK) {
				return null;
			}
			boolean fromR = d.fromR;
			String name = d.name;
			run((fromR ? "From R: " : "From Python: ") + name, shell, () -> {
				ImagePlus imp = fromR ? GdalTransfer.rasterFromR(name) : GdalTransfer.rasterFromPython(name);
				Display.getDefault().syncExec(imp::show);
				GeoView.showFor(imp);
			});
		}
		case VECTORS_FROM_SCRIPT -> {
			ImagePlus imp = georeferencedImage(shell);
			if (imp == null) {
				return null;
			}
			GeoScriptDialog d = new GeoScriptDialog(shell, false, imp.getTitle());
			if (d.open() != Window.OK) {
				return null;
			}
			boolean fromR = d.fromR, update = d.update;
			String name = d.name;
			String wkt = GdalExport.projection(imp);
			run((fromR ? "From R: " : "From Python: ") + name, shell, () -> {
				java.util.List<Path> files = fromR ? GdalTransfer.vectorFilesFromR(name) : GdalTransfer.vectorFilesFromPython(name, wkt);
				if (!extendIfNeeded(shell, imp, files)) {
					return;
				}
				String[] result = new String[1];
				Display.getDefault().syncExec(() -> {
					RoiManager rm = RoiManager.getInstance2() != null ? RoiManager.getInstance2() : new RoiManager();
					if (update) {
						GdalTransfer.Update u = GdalTransfer.updateVectorRois(files, imp, rm);
						result[0] = u.updated() + " ROIs updated, " + u.added() + " added, " + u.removed() + " removed" + (u.measured() > 0 ? ", " + u.measured() + " measured again" : "");
					} else {
						int[] a = GdalTransfer.addVectorRois(files, imp, rm);
						result[0] = a[0] + " ROIs" + (a[1] > 0 ? ", " + a[1] + " measured again" : "");
					}
					rm.runCommand(imp, "Show All");
					/* An open sheet of the attributes shows the new ROIs */
					GeoAttributes.refresh(imp);
				});
				System.out.println("GDAL: " + result[0] + " from " + name + " (" + files.size() + (files.size() == 1 ? " layer)" : " layers)"));
			});
		}
		case TO_WORLDWIND -> {
			ImagePlus imp = georeferencedImage(shell);
			if (imp == null) {
				return null;
			}
			GeoWorldWindDialog d = new GeoWorldWindDialog(shell, imp, GdalExportDialog.rois(imp));
			if (d.open() != Window.OK) {
				return null;
			}
			if (!openWorldWind(shell)) {
				return null;
			}
			run("WorldWind: " + imp.getTitle(), shell, () -> {
				waitForWorldWind();
				if (d.withImage) {
					GdalWorldWind.addImage(imp);
				}
				int n = 0;
				for (java.util.Map.Entry<String, Roi[]> e : d.chosenGroups.entrySet()) {
					n += GdalWorldWind.addRois(imp, e.getValue(), e.getKey());
				}
				int o = d.withOverlays ? GdalWorldWind.addOverlays(imp, d.overlayRois) : 0;
				System.out.println("GDAL: " + imp.getTitle() + " in WorldWind (" + (d.withImage ? "image, " : "") + d.chosenGroups.size() + " ROI layers with " + n
						+ " features" + (o > 0 ? ", " + o + " overlays" : "") + ")");
			});
		}
		case RASTER_WORLDWIND -> {
			Path file = file(event, shell, "Add a raster to WorldWind", SWT.OPEN, GeoFormats.filters("Raster files", GeoFormats.RASTER));
			if (file != null && openWorldWind(shell)) {
				run("WorldWind: " + file.getFileName(), shell, () -> {
					waitForWorldWind();
					GdalWorldWind.addRaster(file);
				});
			}
		}
		case VECTOR_WORLDWIND -> {
			Path file = file(event, shell, "Add vectors to WorldWind", SWT.OPEN, GeoFormats.filters("Vector files and tables", GeoFormats.VECTOR));
			if (file != null && openWorldWind(shell)) {
				run("WorldWind: " + file.getFileName(), shell, () -> {
					waitForWorldWind();
					int n = GdalWorldWind.addVector(file);
					System.out.println("GDAL: " + n + " features of " + file.getFileName() + " in WorldWind");
				});
			}
		}
		case INFO -> {
			Path file = file(event, shell, "GDAL Info", SWT.OPEN);
			if (file != null) {
				run("GDAL Info", shell, () -> {
					String text;
					try (var ds = Gdal.open(file.toString())) {
						/* Raster and vector layers (e.g., a GeoPackage with both) */
						if (ds.bandCount() == 0) {
							text = vectorInfo(ds, true);
						} else {
							text = ds.info();
							if (ds.layerCount() > 0) {
								text = text.stripTrailing() + "\n\nVector layers: " + ds.layerCount() + "\n" + vectorInfo(ds, false);
							}
						}
					}
					String t = text;
					Display.getDefault().asyncExec(() -> new TextDialog(shell, "GDAL Info: " + file.getFileName(), t).open());
				});
			}
		}
		default -> {
		}
		}
		return null;
	}

	/*
	 * If the layers reach beyond the image: asks to extend the image (in a job;
	 * the dialog and the extension in the UI thread). False: canceled.
	 */
	/** Opens a raster with GDAL (a large raster: a level in memory with the pyramid view). */
	static void openRaster(Shell shell, Path file) {
		openRaster(shell, file, true);
	}

	/* remember: in the recent files (not a temporary file, e.g., of a database) */
	static void openRaster(Shell shell, Path file, boolean remember) {
		if (remember) {
			GeoFiles.remember(file, GeoFiles.Kind.RASTER);
		}
		if (GeoLargeRaster.isLarge(file)) {
			GeoLargeRaster.open(shell, file);
			return;
		}
		run("Open " + file.getFileName(), shell, () -> {
			ImagePlus imp = GdalImageJ.open(file);
			Display.getDefault().syncExec(imp::show);
			GeoView.showFor(imp);
		});
	}

	/** Adds the features of a vector file (or a table with coordinates) as ROIs to a georeferenced image. */
	static void vectorRois(Shell shell, ImagePlus imp, Path chosen) {
		vectorRois(shell, imp, chosen, true);
	}

	/* remember: in the recent files (not a temporary file, e.g., of a database) */
	static void vectorRois(Shell shell, ImagePlus imp, Path chosen, boolean remember) {
		if (remember) {
			GeoFiles.remember(chosen, GeoFiles.Kind.VECTOR);
		}
		/* A table (CSV) with coordinate columns: its points in a temporary GeoPackage */
		Path file = GeoCsv.isTable(chosen) ? GeoCsv.toPoints(shell, chosen, GdalExport.projection(imp)) : chosen;
		if (file == null) {
			return;
		}
		run("ROIs of " + chosen.getFileName(), shell, () -> {
			if (!extendIfNeeded(shell, imp, java.util.List.of(file))) {
				return;
			}
			int[] n = new int[1];
			Display.getDefault().syncExec(() -> {
				RoiManager rm = RoiManager.getInstance2() != null ? RoiManager.getInstance2() : new RoiManager();
				n[0] = GdalImageJ.addVectorRois(file, imp, rm);
				rm.runCommand(imp, "Show All");
				GeoAttributes.refresh(imp);
			});
			System.out.println("GDAL: " + n[0] + " ROIs of " + chosen.getFileName());
		}, file == chosen ? null : () -> GeoCsv.delete(file));
	}

	/** Opens a vector file (or a table with coordinates) as map (a new georeferenced image). */
	static void vectorMap(Shell shell, Path chosen) {
		vectorMap(shell, chosen, true);
	}

	/* remember: in the recent files (not a temporary file, e.g., of a database) */
	static void vectorMap(Shell shell, Path chosen, boolean remember) {
		if (remember) {
			GeoFiles.remember(chosen, GeoFiles.Kind.VECTOR);
		}
		/* A table (CSV) with coordinate columns: its points in a temporary GeoPackage */
		Path file = GeoCsv.isTable(chosen) ? GeoCsv.toPoints(shell, chosen, null) : chosen;
		if (file == null) {
			return;
		}
		java.util.Map<String, java.util.List<String>> fields;
		try {
			java.util.List<java.util.Map<String, java.util.List<String>>> r = new java.util.ArrayList<>();
			org.eclipse.swt.custom.BusyIndicator.showWhile(shell.getDisplay(), () -> r.add(GdalVectorMap.numericFields(file)));
			fields = r.get(0);
		} catch (RuntimeException e) {
			if (file != chosen) {
				GeoCsv.delete(file);
			}
			MessageDialog.openError(shell, "GDAL", e.getMessage() == null ? e.toString() : e.getMessage());
			return;
		}
		GdalVectorMapDialog d = new GdalVectorMapDialog(shell, file, fields);
		if (d.open() != Window.OK) {
			if (file != chosen) {
				GeoCsv.delete(file);
			}
			return;
		}
		run("Map of " + file.getFileName(), shell, () -> {
			ImagePlus imp = GdalVectorMap.create(file, d.chosenSize, d.fillLayer, d.fillField);
			int[] n = new int[1];
			Display.getDefault().syncExec(() -> {
				imp.show();
				if (d.withRois) {
					RoiManager rm = RoiManager.getInstance2() != null ? RoiManager.getInstance2() : new RoiManager();
					n[0] = GdalImageJ.addVectorRois(file, imp, rm);
					rm.runCommand(imp, "Show All");
				}
			});
			GeoView.showFor(imp);
			System.out.println("GDAL: map of " + chosen.getFileName() + " (" + imp.getWidth() + " x " + imp.getHeight() + (d.fillField != null ? ", " + d.fillField : "")
					+ (d.withRois ? ", " + n[0] + " ROIs" : "") + ")");
		}, file == chosen ? null : () -> GeoCsv.delete(file));
	}

	static boolean extendIfNeeded(Shell shell, ImagePlus imp, java.util.List<Path> files) {
		java.awt.Rectangle area = GdalVectorMap.extendedArea(imp, files);
		if (area == null) {
			return true;
		}
		int[] answer = { -1 };
		String[] error = new String[1];
		Display.getDefault().syncExec(() -> {
			MessageDialog d = new MessageDialog(shell, "GDAL", null,
					"The layers reach beyond " + imp.getTitle() + " (" + imp.getWidth() + " x " + imp.getHeight()
							+ " pixels): the ROIs outside of the image would not be visible.\n\nExtend the image to " + area.width + " x " + area.height
							+ " pixels? The new area gets no data (an empty map: white); the georeferencing and the ROIs of the ROI Manager are moved with the image.",
					MessageDialog.QUESTION, 0, "Extend the Image", "Import Only", "Cancel");
			answer[0] = d.open();
			if (answer[0] == 0) {
				try {
					GdalVectorMap.extend(imp, area, RoiManager.getInstance2());
				} catch (RuntimeException e) {
					error[0] = e.getMessage() == null ? e.toString() : e.getMessage();
				}
			}
		});
		if (error[0] != null) {
			throw new com.eco.bio7.gdal.GdalException(error[0]);
		}
		return answer[0] == 0 || answer[0] == 1;
	}

	/** The WorldWind perspective */
	static final String WORLDWIND_PERSPECTIVE = "com.eco.bio7.WorldWind.3dglobe";

	/*
	 * Switches to the WorldWind perspective (the preference of the dialog Show in
	 * WorldWind, by default), else opens the WorldWind view if it is not open (UI
	 * thread)
	 */
	static boolean openWorldWind(Shell shell) {
		try {
			org.eclipse.ui.IWorkbench wb = org.eclipse.ui.PlatformUI.getWorkbench();
			org.eclipse.ui.IWorkbenchWindow window = wb.getActiveWorkbenchWindow();
			if (GeoWorldWindDialog.switchPerspective()) {
				wb.showPerspective(WORLDWIND_PERSPECTIVE, window);
			} else if (com.eco.bio7.worldwind.WorldWindView.getWwd() == null) {
				window.getActivePage().showView(com.eco.bio7.worldwind.WorldWindView.ID);
			}
			return true;
		} catch (Exception | LinkageError e) {
			MessageDialog.openInformation(shell, "GDAL", "Please open the WorldWind view (WorldWind perspective) first.");
			return false;
		}
	}

	/* Waits (in a job) until the globe of the opened WorldWind view exists (at most 15 s) */
	static void waitForWorldWind() throws InterruptedException {
		boolean opened = com.eco.bio7.worldwind.WorldWindView.getWwd() == null;
		for (int i = 0; i < 150 && com.eco.bio7.worldwind.WorldWindView.getWwd() == null; i++) {
			Thread.sleep(100);
		}
		if (opened) {
			/* A new view sets its first position when it is drawn: a flight to a layer before would be lost */
			Thread.sleep(1500);
		}
	}

	/* The current image if it is georeferenced (else a message) */
	private static ImagePlus georeferencedImage(Shell shell) {
		ImagePlus imp = WindowManager.getCurrentImage();
		if (imp == null || GdalExport.geoTransform(imp) == null) {
			MessageDialog.openInformation(shell, "GDAL",
					(imp == null ? "No ImageJ image is open." : imp.getTitle() + " is not georeferenced.")
							+ " Please open a georeferenced raster with GDAL first (GDAL view: Open > Raster in ImageJ...) or calibrate the image in map units.");
			return null;
		}
		return imp;
	}

	/* The vector layers (with the driver if the text has no raster info before) */
	private static String vectorInfo(com.eco.bio7.gdal.GdalDataset ds, boolean driver) {
		StringBuilder s = new StringBuilder(driver ? "Driver: " + ds.driverName() + "\n" : "");
		for (var l : ds.layers()) {
			s.append("\nLayer: ").append(l.name()).append("\nFeatures: ").append(l.featureCount()).append("\nFields: ").append(l.fieldNames());
			try (var srs = l.spatialReference()) {
				s.append("\nCoordinate system: ").append(srs == null ? "unknown" : srs.toString());
			}
			double[] e = l.extent();
			if (e != null) {
				s.append("\nExtent: ").append(java.util.Arrays.toString(e));
			}
			s.append('\n');
		}
		return s.toString();
	}

	@FunctionalInterface
	interface Work {
		void run() throws Exception;
	}

	/* In a job: an error is shown in a dialog */
	static void run(String name, Shell shell, Work work) {
		run(name, shell, work, null);
	}

	/* after: always at the end (e.g. deletes a temporary file), may be null */
	static void run(String name, Shell shell, Work work, Runnable after) {
		Job job = new Job("GDAL: " + name) {
			@Override
			protected IStatus run(IProgressMonitor monitor) {
				monitor.beginTask(name, IProgressMonitor.UNKNOWN);
				try {
					work.run();
				} catch (Exception | LinkageError e) {
					String msg = e.getMessage() == null ? e.toString() : e.getMessage();
					Display.getDefault().asyncExec(() -> MessageDialog.openError(shell, "GDAL", msg));
				} finally {
					if (after != null) {
						after.run();
					}
					monitor.done();
				}
				return Status.OK_STATUS;
			}
		};
		job.setUser(true);
		job.schedule();
	}

	/* The active shell; the context can still name a dialog closed meanwhile */
	private static Shell shell(ExecutionEvent event) {
		Shell shell = HandlerUtil.getActiveShell(event);
		if (shell == null || shell.isDisposed()) {
			org.eclipse.ui.IWorkbenchWindow window = HandlerUtil.getActiveWorkbenchWindow(event);
			shell = window != null ? window.getShell() : Display.getDefault().getActiveShell();
		}
		return shell;
	}

	/* The file of the selection (a file of the workspace) or of a file dialog */
	private static Path file(ExecutionEvent event, Shell shell, String title, int style) {
		return file(event, shell, title, style, null);
	}

	/* filters: the names and patterns of GeoFormats.filters (or null) */
	private static Path file(ExecutionEvent event, Shell shell, String title, int style, String[][] filters) {
		ISelection sel = HandlerUtil.getCurrentSelection(event);
		if (sel instanceof IStructuredSelection ss && ss.getFirstElement() instanceof IAdaptable a) {
			IFile f = a.getAdapter(IFile.class);
			if (f != null && f.getLocation() != null && "popup".equals(event.getParameter("source"))) {
				return f.getLocation().toFile().toPath();
			}
		}
		FileDialog fd = new FileDialog(shell, style);
		fd.setText(title);
		if (filters != null) {
			fd.setFilterNames(filters[0]);
			fd.setFilterExtensions(filters[1]);
		}
		String f = fd.open();
		return f == null ? null : Path.of(f);
	}

	/* A dialog with a long text (the output of gdalinfo) */
	private static final class TextDialog extends Dialog {
		private final String title, text;

		TextDialog(Shell shell, String title, String text) {
			super(shell);
			this.title = title;
			this.text = text;
			setShellStyle(getShellStyle() | SWT.RESIZE);
		}

		@Override
		protected void configureShell(Shell s) {
			super.configureShell(s);
			s.setText(title);
		}

		@Override
		protected Control createDialogArea(Composite parent) {
			Composite c = (Composite) super.createDialogArea(parent);
			/* A StyledText: readable in the dark theme on macOS (a native Text keeps black text) */
			org.eclipse.swt.custom.StyledText t = new org.eclipse.swt.custom.StyledText(c, SWT.MULTI | SWT.READ_ONLY | SWT.V_SCROLL | SWT.H_SCROLL | SWT.BORDER);
			t.setText(text);
			t.setFont(org.eclipse.jface.resource.JFaceResources.getTextFont());
			com.eco.bio7.util.Util.setReadableTextColors(t);
			GridData gd = new GridData(SWT.FILL, SWT.FILL, true, true);
			gd.widthHint = 700;
			gd.heightHint = 500;
			t.setLayoutData(gd);
			return c;
		}

		@Override
		protected void createButtonsForButtonBar(Composite parent) {
			createButton(parent, IDialogConstants.OK_ID, IDialogConstants.CLOSE_LABEL, true);
		}
	}
}

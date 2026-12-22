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
 * The commands of GDAL (menu File > GDAL and the context menu of files): the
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
		Shell shell = HandlerUtil.getActiveShell(event);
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
			Path file = file(event, shell, "Open a raster with GDAL", SWT.OPEN);
			if (file != null) {
				run("Open " + file.getFileName(), shell, () -> {
					ImagePlus imp = GdalImageJ.open(file);
					Display.getDefault().syncExec(imp::show);
					GeoView.showFor(imp);
				});
			}
		}
		case VECTOR_MAP -> {
			Path file = file(event, shell, "Open a vector file as map", SWT.OPEN);
			if (file == null) {
				return null;
			}
			java.util.Map<String, java.util.List<String>> fields;
			try {
				java.util.List<java.util.Map<String, java.util.List<String>>> r = new java.util.ArrayList<>();
				org.eclipse.swt.custom.BusyIndicator.showWhile(shell.getDisplay(), () -> r.add(GdalVectorMap.numericFields(file)));
				fields = r.get(0);
			} catch (RuntimeException e) {
				MessageDialog.openError(shell, "GDAL", e.getMessage() == null ? e.toString() : e.getMessage());
				return null;
			}
			GdalVectorMapDialog d = new GdalVectorMapDialog(shell, file, fields);
			if (d.open() != Window.OK) {
				return null;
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
				System.out.println("GDAL: map of " + file.getFileName() + " (" + imp.getWidth() + " x " + imp.getHeight() + (d.fillField != null ? ", " + d.fillField : "")
						+ (d.withRois ? ", " + n[0] + " ROIs" : "") + ")");
			});
		}
		case EXPORT_GEOTIFF -> {
			ImagePlus imp = WindowManager.getCurrentImage();
			if (imp == null) {
				MessageDialog.openInformation(shell, "GDAL", "No ImageJ image is open.");
				return null;
			}
			FileDialog fd = new FileDialog(shell, SWT.SAVE);
			fd.setText("Export as GeoTIFF");
			fd.setFilterExtensions(new String[] { "*.tif;*.tiff" });
			fd.setFileName(imp.getTitle().replaceAll("\\.[^.]*$", "") + ".tif");
			fd.setOverwrite(true);
			String f = fd.open();
			if (f != null) {
				run("Export " + imp.getTitle(), shell, () -> GdalImageJ.exportGeoTiff(imp, Path.of(f)));
			}
		}
		case VECTOR_ROIS -> {
			ImagePlus imp = georeferencedImage(shell);
			if (imp == null) {
				return null;
			}
			Path file = file(event, shell, "Vectors as ROIs of " + imp.getTitle(), SWT.OPEN);
			if (file != null) {
				run("ROIs of " + file.getFileName(), shell, () -> {
					if (!extendIfNeeded(shell, imp, java.util.List.of(file))) {
						return;
					}
					int[] n = new int[1];
					Display.getDefault().syncExec(() -> {
						RoiManager rm = RoiManager.getInstance2() != null ? RoiManager.getInstance2() : new RoiManager();
						n[0] = GdalImageJ.addVectorRois(file, imp, rm);
						rm.runCommand(imp, "Show All");
					});
					System.out.println("GDAL: " + n[0] + " ROIs of " + file.getFileName());
				});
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
				fd.setText("Export ROIs as " + (d.chosenFormat == GdalExport.Format.GEOPACKAGE ? "GeoPackage" : "GeoJSON"));
				fd.setFilterExtensions(new String[] { "*" + d.chosenFormat.extension });
				fd.setFileName(base + d.chosenFormat.extension);
				fd.setOverwrite(true);
				String f = fd.open();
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
			boolean fromR = d.fromR;
			String name = d.name;
			String wkt = GdalExport.projection(imp);
			run((fromR ? "From R: " : "From Python: ") + name, shell, () -> {
				java.util.List<Path> files = fromR ? GdalTransfer.vectorFilesFromR(name) : GdalTransfer.vectorFilesFromPython(name, wkt);
				if (!extendIfNeeded(shell, imp, files)) {
					return;
				}
				int[] n = new int[1];
				Display.getDefault().syncExec(() -> {
					RoiManager rm = RoiManager.getInstance2() != null ? RoiManager.getInstance2() : new RoiManager();
					n[0] = GdalTransfer.addVectorRois(files, imp, rm);
					rm.runCommand(imp, "Show All");
				});
				System.out.println("GDAL: " + n[0] + " ROIs of " + name + " (" + files.size() + (files.size() == 1 ? " layer)" : " layers)"));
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
			Path file = file(event, shell, "Add a raster to WorldWind", SWT.OPEN);
			if (file != null && openWorldWind(shell)) {
				run("WorldWind: " + file.getFileName(), shell, () -> {
					waitForWorldWind();
					GdalWorldWind.addRaster(file);
				});
			}
		}
		case VECTOR_WORLDWIND -> {
			Path file = file(event, shell, "Add vectors to WorldWind", SWT.OPEN);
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
						text = ds.bandCount() > 0 ? ds.info() : vectorInfo(ds);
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
	private static boolean extendIfNeeded(Shell shell, ImagePlus imp, java.util.List<Path> files) {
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
	private static boolean openWorldWind(Shell shell) {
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
	private static void waitForWorldWind() throws InterruptedException {
		for (int i = 0; i < 150 && com.eco.bio7.worldwind.WorldWindView.getWwd() == null; i++) {
			Thread.sleep(100);
		}
	}

	/* The current image if it is georeferenced (else a message) */
	private static ImagePlus georeferencedImage(Shell shell) {
		ImagePlus imp = WindowManager.getCurrentImage();
		if (imp == null || GdalExport.geoTransform(imp) == null) {
			MessageDialog.openInformation(shell, "GDAL",
					(imp == null ? "No ImageJ image is open." : imp.getTitle() + " is not georeferenced.")
							+ " Please open a georeferenced raster with GDAL first (File > GDAL > Open Raster in ImageJ) or calibrate the image in map units.");
			return null;
		}
		return imp;
	}

	private static String vectorInfo(com.eco.bio7.gdal.GdalDataset ds) {
		StringBuilder s = new StringBuilder("Driver: " + ds.driverName() + "\n");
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
					monitor.done();
				}
				return Status.OK_STATUS;
			}
		};
		job.setUser(true);
		job.schedule();
	}

	/* The file of the selection (a file of the workspace) or of a file dialog */
	private static Path file(ExecutionEvent event, Shell shell, String title, int style) {
		ISelection sel = HandlerUtil.getCurrentSelection(event);
		if (sel instanceof IStructuredSelection ss && ss.getFirstElement() instanceof IAdaptable a) {
			IFile f = a.getAdapter(IFile.class);
			if (f != null && f.getLocation() != null && "popup".equals(event.getParameter("source"))) {
				return f.getLocation().toFile().toPath();
			}
		}
		FileDialog fd = new FileDialog(shell, style);
		fd.setText(title);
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

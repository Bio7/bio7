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

import java.io.File;
import java.io.IOException;
import java.util.prefs.Preferences;

import org.eclipse.core.commands.AbstractHandler;
import org.eclipse.core.commands.ExecutionEvent;
import org.eclipse.core.resources.IFile;
import org.eclipse.core.runtime.IAdaptable;
import org.eclipse.core.runtime.IProgressMonitor;
import org.eclipse.core.runtime.IStatus;
import org.eclipse.core.runtime.Status;
import org.eclipse.core.runtime.jobs.Job;
import org.eclipse.jface.dialogs.MessageDialog;
import org.eclipse.jface.viewers.ISelection;
import org.eclipse.jface.viewers.IStructuredSelection;
import org.eclipse.jface.window.Window;
import org.eclipse.swt.SWT;
import org.eclipse.swt.widgets.Display;
import org.eclipse.swt.widgets.FileDialog;
import org.eclipse.swt.widgets.Shell;
import org.eclipse.ui.handlers.HandlerUtil;

import com.eco.bio7.gdal.Gdal;
import com.eco.bio7.gdal.GdalException;
import com.eco.bio7.gdal.SpatialReference;
import com.eco.bio7.gdal.ui.GdalActivation;
import com.eco.bio7.gdal.ui.GdalPreferences;
import com.eco.bio7.loader3d.LasReader;
import com.eco.bio7.spatial.MeasureStatus;
import com.eco.bio7.spatial.PointCloudExternal;

import ij.ImagePlus;

/**
 * Opens a LiDAR point cloud (LAS, LAZ with R or Python) as georeferenced raster
 * in ImageJ (see {@link LasRaster}). GDAL is not needed (if it is loaded, an
 * EPSG code of the file is written as coordinate system).
 */
public class LasRasterHandler extends AbstractHandler {

	private static final Preferences PREFS = Preferences.userRoot().node("com/eco/bio7/geo/lasRaster");

	@Override
	public Object execute(ExecutionEvent event) {
		Shell shell = HandlerUtil.getActiveShell(event);
		File file = file(event, shell);
		if (file == null) {
			return null;
		}
		open(shell, file);
		return null;
	}

	/** Shows the settings of the raster and creates it in the background. */
	public static void open(Shell shell, File file) {
		GeoFiles.remember(file.toPath(), GeoFiles.Kind.POINT_CLOUD);
		LasReader.Header header;
		LasReader.Crs crs;
		try {
			header = LasReader.readHeader(file);
			crs = LasReader.readCrs(file);
		} catch (IOException | RuntimeException e) {
			MessageDialog.openError(shell, "Point Cloud as Raster", "The file can't be read: " + e.getMessage());
			return;
		}
		crs = withWkt(shell, crs);
		LasRasterDialog d = new LasRasterDialog(shell, file, header, crs);
		if (d.open() != Window.OK) {
			return;
		}
		LasRaster.Settings settings = d.settings;
		boolean useR = d.useR;
		LasReader.Crs fileCrs = crs;
		Job job = new Job("Raster of " + file.getName()) {
			@Override
			protected IStatus run(IProgressMonitor m) {
				IProgressMonitor monitor = MeasureStatus.wrap(getName(), m);
				File las = file;
				File tmp = null;
				try {
					int work = header.compressed ? 2000 : 1000;
					monitor.beginTask(getName(), work);
					if (header.compressed) {
						/* All points (the raster doesn't keep them) */
						monitor.subTask("Decompress with " + (useR ? "R" : "Python"));
						tmp = PointCloudExternal.convert(file, 1, useR, monitor);
						if (tmp == null) {
							return Status.CANCEL_STATUS;
						}
						las = tmp;
						monitor.subTask("Raster");
					}
					final int[] reported = { 0 };
					ImagePlus imp = LasRaster.create(las, file.getName(), fileCrs, settings, (done, total) -> {
						int w = (int) (1000 * done / Math.max(1, total));
						if (w > reported[0]) {
							monitor.worked(w - reported[0]);
							reported[0] = w;
						}
						return !monitor.isCanceled();
					});
					if (imp == null) {
						return Status.CANCEL_STATUS;
					}
					if (header.compressed) {
						imp.setProperty("Info", imp.getProperty("Info") + "\nDecompressed with " + (useR ? "R (rlas)" : "Python (laspy)"));
					}
					Display.getDefault().syncExec(imp::show);
					GeoView.showFor(imp);
					System.out.println("Point cloud raster: " + file.getName() + " (" + imp.getWidth() + " x " + imp.getHeight() + ", "
							+ imp.getStackSize() + (imp.getStackSize() == 1 ? " channel)" : " channels)"));
					return Status.OK_STATUS;
				} catch (IOException | RuntimeException | OutOfMemoryError e) {
					String message = e instanceof OutOfMemoryError ? "Not enough memory: use a larger cell size or fewer products!"
							: e.getMessage() == null ? e.toString() : e.getMessage();
					Display.getDefault().asyncExec(() -> MessageDialog.openError(shell.isDisposed() ? null : shell, "Point Cloud as Raster", message));
					return Status.OK_STATUS;
				} finally {
					if (tmp != null) {
						tmp.delete();
					}
					monitor.done();
				}
			}
		};
		job.setUser(true);
		job.schedule();
	}

	/*
	 * An EPSG code as WKT (for the Geo panel and the GeoTIFF): GDAL is loaded if it
	 * is activated in the preferences (else the code only)
	 */
	private static LasReader.Crs withWkt(Shell shell, LasReader.Crs crs) {
		if (crs == null || crs.wkt() != null || crs.epsg() <= 0) {
			return crs;
		}
		try {
			if (!Gdal.isLoaded() && GdalPreferences.isEnabled()) {
				GdalActivation.ensureLoaded(shell);
			}
			if (Gdal.isLoaded()) {
				try (SpatialReference srs = SpatialReference.fromEpsg(crs.epsg())) {
					return new LasReader.Crs(srs.toWkt(), crs.epsg());
				}
			}
		} catch (GdalException | LinkageError e) {
			// without WKT
		}
		return crs;
	}

	/* The file of the selection (context menu) or of a file dialog */
	private static File file(ExecutionEvent event, Shell shell) {
		ISelection sel = HandlerUtil.getCurrentSelection(event);
		if ("popup".equals(event.getParameter("source")) && sel instanceof IStructuredSelection ss
				&& ss.getFirstElement() instanceof IAdaptable a) {
			IFile f = a.getAdapter(IFile.class);
			if (f != null && f.getLocation() != null) {
				return f.getLocation().toFile();
			}
		}
		FileDialog fd = new FileDialog(shell, SWT.OPEN);
		fd.setText("Open a point cloud as raster");
		fd.setFilterExtensions(new String[] { "*.las;*.laz;*.LAS;*.LAZ", "*.*" });
		fd.setFilterNames(new String[] { "LAS/LAZ Point Clouds", "All Files" });
		String dir = PREFS.get("dir", "");
		if (!dir.isEmpty()) {
			fd.setFilterPath(dir);
		}
		String f = fd.open();
		if (f == null) {
			return null;
		}
		File file = new File(f);
		if (file.getParent() != null) {
			PREFS.put("dir", file.getParent());
		}
		return file;
	}
}

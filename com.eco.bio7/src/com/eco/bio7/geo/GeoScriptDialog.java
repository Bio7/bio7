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

import java.util.prefs.Preferences;

import org.eclipse.jface.dialogs.Dialog;
import org.eclipse.jface.dialogs.IDialogConstants;
import org.eclipse.swt.SWT;
import org.eclipse.swt.custom.BusyIndicator;
import org.eclipse.swt.layout.GridData;
import org.eclipse.swt.layout.GridLayout;
import org.eclipse.swt.widgets.Button;
import org.eclipse.swt.widgets.Composite;
import org.eclipse.swt.widgets.Control;
import org.eclipse.swt.widgets.Label;
import org.eclipse.swt.widgets.List;
import org.eclipse.swt.widgets.Shell;

import com.eco.bio7.pybridge.PythonUtil;
import com.eco.bio7.rbridge.RUtil;

/**
 * Selects a raster or vector object of the R or Python workspace (the objects
 * of the matching classes are listed).
 */
public class GeoScriptDialog extends Dialog {

	private static final Preferences PREFS = Preferences.userRoot().node("com/eco/bio7/geo/script");

	private final boolean raster;
	private final String target;
	private Button rButton, pyButton;
	private List list;
	private Label hint;
	private Button updateButton;

	/** The chosen source (R, else Python) and object */
	boolean fromR;
	String name;
	/** Vectors: update the ROIs they came from (else add new ROIs) */
	boolean update;

	/**
	 * @param raster rasters, else vectors
	 * @param target the image of the vectors (null for rasters)
	 */
	public GeoScriptDialog(Shell shell, boolean raster, String target) {
		super(shell);
		this.raster = raster;
		this.target = target;
		setShellStyle(getShellStyle() | SWT.RESIZE);
	}

	@Override
	protected void configureShell(Shell s) {
		super.configureShell(s);
		s.setText(raster ? "Georeferenced Raster from R or Python" : "Vector Layers from R or Python");
	}

	@Override
	protected Control createDialogArea(Composite parent) {
		Composite c = (Composite) super.createDialogArea(parent);
		c.setLayout(new GridLayout(3, false));
		if (target != null) {
			Label t = new Label(c, SWT.WRAP);
			t.setText("The layers become ROIs of " + target + " (a ROI group for each layer).");
			t.setLayoutData(new GridData(SWT.FILL, SWT.TOP, true, false, 3, 1));
		}
		boolean rAlive = RUtil.isAlive(), pyAlive = PythonUtil.isAlive();
		rButton = new Button(c, SWT.RADIO);
		rButton.setText(rAlive ? "R" : "R (not started)");
		rButton.setEnabled(rAlive);
		pyButton = new Button(c, SWT.RADIO);
		pyButton.setText(pyAlive ? "Python" : "Python (not started)");
		pyButton.setEnabled(pyAlive);
		Button refresh = new Button(c, SWT.PUSH);
		refresh.setText("Refresh");
		refresh.setLayoutData(new GridData(SWT.END, SWT.CENTER, true, false));
		boolean r = PREFS.getBoolean("r", true);
		(r && rAlive || !pyAlive ? rButton : pyButton).setSelection(true);
		list = new List(c, SWT.SINGLE | SWT.BORDER | SWT.V_SCROLL);
		GridData ld = new GridData(SWT.FILL, SWT.FILL, true, true, 3, 1);
		ld.heightHint = list.getItemHeight() * 10;
		ld.widthHint = 380;
		list.setLayoutData(ld);
		hint = new Label(c, SWT.WRAP);
		GridData hd = new GridData(SWT.FILL, SWT.TOP, true, false, 3, 1);
		hd.widthHint = 380;
		hint.setLayoutData(hd);
		if (!raster) {
			updateButton = new Button(c, SWT.CHECK);
			updateButton.setText("Update the ROIs they came from (remove the ROIs of deleted rows)");
			updateButton.setToolTipText("The features with the column roi_id (the layers of \"Image and ROIs to R/Python\") replace the geometry, name and attributes of their ROIs;"
					+ " a ROI whose row was deleted in R or Python is removed; features without roi_id (e.g., new layers) are added. Off: all features are added as new ROIs.");
			/* Always ticked: the usual round trip (unticked for a new layer next to the original) */
			updateButton.setSelection(true);
			updateButton.setLayoutData(new GridData(SWT.FILL, SWT.TOP, true, false, 3, 1));
		}
		rButton.addListener(SWT.Selection, e -> fill());
		pyButton.addListener(SWT.Selection, e -> fill());
		refresh.addListener(SWT.Selection, e -> fill());
		list.addListener(SWT.DefaultSelection, e -> okPressed());
		list.addListener(SWT.Selection, e -> update());
		return c;
	}

	@Override
	protected void createButtonsForButtonBar(Composite parent) {
		super.createButtonsForButtonBar(parent);
		fill();
	}

	/* The objects of the selected workspace */
	private void fill() {
		boolean r = rButton.getSelection();
		if (!r && !pyButton.getSelection()) {
			list.removeAll();
			hint.setText("Please start R or Python first.");
			update();
			return;
		}
		String[][] names = new String[1][];
		String[] error = new String[1];
		BusyIndicator.showWhile(list.getDisplay(), () -> {
			try {
				names[0] = r ? GdalTransfer.rObjects(raster) : GdalTransfer.pythonObjects(raster);
			} catch (Exception ex) {
				error[0] = ex.getMessage() == null ? ex.toString() : ex.getMessage();
			}
		});
		list.removeAll();
		if (names[0] != null) {
			list.setItems(names[0]);
			if (names[0].length > 0) {
				list.select(0);
			}
		}
		String kinds;
		if (raster) {
			kinds = r ? "Listed: SpatRaster (terra), stars, RasterLayer/RasterStack/RasterBrick (raster). Layers named c1_z1_t1 or with a time give a hyperstack."
					: "Listed: rioxarray (DataArray, Dataset), rasterio datasets, numpy arrays (2-d to 5-d: frames, slices, channels, y, x) with the variables geo_transform (GDAL order) and geo_crs. A time or z dimension of xarray, or geo_dims, gives a hyperstack.";
		} else {
			kinds = r ? "Listed: SpatVector (terra), sf, sfc and named lists of them (a layer for each element)."
					: "Listed: GeoDataFrame, GeoSeries, GeoJSON dicts (WGS84 without \"crs\") and dicts of them (a layer for each key).";
		}
		hint.setText(error[0] != null ? error[0] : (list.getItemCount() == 0 ? "No matching objects. " : "") + kinds);
		hint.getParent().layout(true);
		update();
	}

	private void update() {
		Button ok = getButton(IDialogConstants.OK_ID);
		if (ok != null) {
			ok.setEnabled(list.getSelectionIndex() >= 0);
		}
	}

	@Override
	protected void okPressed() {
		if (list.getSelectionIndex() < 0) {
			return;
		}
		fromR = rButton.getSelection();
		name = list.getItem(list.getSelectionIndex());
		PREFS.putBoolean("r", fromR);
		if (updateButton != null) {
			update = updateButton.getSelection();
		}
		super.okPressed();
	}
}

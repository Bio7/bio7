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
import java.util.prefs.Preferences;

import org.eclipse.jface.dialogs.Dialog;
import org.eclipse.swt.SWT;
import org.eclipse.swt.layout.GridData;
import org.eclipse.swt.layout.GridLayout;
import org.eclipse.swt.widgets.Button;
import org.eclipse.swt.widgets.Combo;
import org.eclipse.swt.widgets.Composite;
import org.eclipse.swt.widgets.Control;
import org.eclipse.swt.widgets.Label;
import org.eclipse.swt.widgets.Shell;

import ij.ImagePlus;
import ij.gui.ImageRoi;
import ij.gui.Overlay;
import ij.gui.Roi;
import ij.plugin.frame.RoiManager;

/**
 * The options of the export of the ROIs as vector layers (format, a layer for
 * each group, the image overlays and the image as raster layers, only the
 * selected ROIs).
 */
final class GdalExportDialog extends Dialog {

	private static final Preferences PREFS = Preferences.userNodeForPackage(GdalExportDialog.class).node("export");

	private final ImagePlus imp;
	private final Roi[] all, selected;
	private final boolean fromManager;
	private Combo format;
	private Button groups, overlays, image, onlySelected;

	/* The result */
	GdalExport.Format chosenFormat;
	private static final java.util.List<GdalExport.Format> FORMATS = GdalExport.Format.available();
	boolean groupLayers, withOverlays, withImage;
	Roi[] rois;
	/* Opened for the selected ROIs (e.g., a layer of the Layers view): only them */
	static boolean preferSelected;

	GdalExportDialog(Shell shell, ImagePlus imp) {
		super(shell);
		this.imp = imp;
		RoiManager rm = RoiManager.getInstance2();
		if (rm != null && rm.getRoisAsArray().length > 0) {
			/* ROIs of another grid converted to this image */
			all = RoiGrid.onImage(List.of(rm.getRoisAsArray()), imp).toArray(Roi[]::new);
			Roi[] sel = rm.getSelectedRoisAsArray();
			selected = sel != null && sel.length > 0 && sel.length < all.length ? RoiGrid.onImage(List.of(sel), imp).toArray(Roi[]::new) : null;
			fromManager = true;
		} else {
			all = rois(imp);
			selected = null;
			fromManager = false;
		}
	}

	/** The ROIs of the ROI Manager, else of the overlay and the selection of the image. */
	static Roi[] rois(ImagePlus imp) {
		RoiManager rm = RoiManager.getInstance2();
		if (rm != null && rm.getRoisAsArray().length > 0) {
			return RoiGrid.onImage(List.of(rm.getRoisAsArray()), imp).toArray(Roi[]::new);
		}
		List<Roi> l = new ArrayList<Roi>();
		Overlay o = imp.getOverlay();
		if (o != null) {
			for (Roi r : o.toArray()) {
				l.add(r);
			}
		}
		if (imp.getRoi() != null) {
			l.add(imp.getRoi());
		}
		return l.toArray(new Roi[0]);
	}

	boolean hasRois() {
		return all.length > 0;
	}

	@Override
	protected void configureShell(Shell s) {
		super.configureShell(s);
		s.setText("Export ROIs as Vector Layers");
	}

	@Override
	protected Control createDialogArea(Composite parent) {
		Composite c = (Composite) super.createDialogArea(parent);
		c.setLayout(new GridLayout(2, false));
		int images = 0, groupCount = 0;
		java.util.Set<Integer> g = new java.util.HashSet<Integer>();
		for (Roi r : all) {
			if (r instanceof ImageRoi) {
				images++;
			} else if (r.getGroup() > 0) {
				g.add(r.getGroup());
			}
		}
		groupCount = g.size();
		Label info = new Label(c, SWT.WRAP);
		info.setText((fromManager ? "ROI Manager: " : "Overlay of the image: ") + all.length + (all.length == 1 ? " ROI" : " ROIs") + " ("
				+ groupCount + (groupCount == 1 ? " group, " : " groups, ") + images + (images == 1 ? " image overlay" : " image overlays") + ")"
				+ (GdalExport.projection(imp) == null ? "\nThe image has no coordinate system (the map units of the calibration are used)." : ""));
		info.setLayoutData(new GridData(SWT.FILL, SWT.TOP, true, false, 2, 1));

		new Label(c, SWT.NONE).setText("Format:");
		format = new Combo(c, SWT.READ_ONLY);
		for (GdalExport.Format f : FORMATS) {
			format.add(f.label);
		}
		/* The remembered format by name (the formats depend on the GDAL library) */
		int remembered = FORMATS.indexOf(GdalExport.Format.GEOPACKAGE);
		for (int i = 0; i < FORMATS.size(); i++) {
			if (FORMATS.get(i).name().equals(PREFS.get("formatName", ""))) {
				remembered = i;
			}
		}
		format.select(Math.max(0, remembered));
		format.setLayoutData(new GridData(SWT.FILL, SWT.CENTER, true, false));
		format.setToolTipText("KML/KMZ: longitude/latitude with the colours of the ROIs; the raster layers are separate KMZ files (Google Earth).\nThe raster layers of the other formats (except GeoPackage) are GeoTIFF files next to the vector files.");

		groups = check(c, "A layer for each ROI group (else one for each kind: points, lines, polygons)", PREFS.getBoolean("groups", true));
		overlays = check(c, "The image overlays of the ROIs as raster layers", PREFS.getBoolean("overlays", true));
		overlays.setEnabled(images > 0);
		image = check(c, "The image as raster layer", PREFS.getBoolean("image", false));
		onlySelected = check(c, "Only the selected ROIs" + (selected != null ? " (" + selected.length + ")" : ""), preferSelected && selected != null);
		onlySelected.setEnabled(selected != null);
		return c;
	}

	private static Button check(Composite c, String text, boolean value) {
		Button b = new Button(c, SWT.CHECK);
		b.setText(text);
		b.setSelection(value);
		b.setLayoutData(new GridData(SWT.FILL, SWT.CENTER, true, false, 2, 1));
		return b;
	}

	@Override
	protected void okPressed() {
		chosenFormat = FORMATS.get(format.getSelectionIndex());
		groupLayers = groups.getSelection();
		withOverlays = overlays.getSelection() && overlays.isEnabled();
		withImage = image.getSelection();
		rois = onlySelected.getSelection() && selected != null ? selected : all;
		PREFS.put("formatName", chosenFormat.name());
		PREFS.putBoolean("groups", groupLayers);
		PREFS.putBoolean("overlays", overlays.getSelection());
		PREFS.putBoolean("image", withImage);
		super.okPressed();
	}
}

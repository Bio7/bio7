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
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.prefs.Preferences;

import org.eclipse.jface.dialogs.Dialog;
import org.eclipse.jface.dialogs.IDialogConstants;
import org.eclipse.swt.SWT;
import org.eclipse.swt.layout.GridData;
import org.eclipse.swt.layout.GridLayout;
import org.eclipse.swt.widgets.Button;
import org.eclipse.swt.widgets.Composite;
import org.eclipse.swt.widgets.Control;
import org.eclipse.swt.widgets.Label;
import org.eclipse.swt.widgets.Shell;
import org.eclipse.swt.widgets.Table;
import org.eclipse.swt.widgets.TableItem;

import ij.ImagePlus;
import ij.gui.ImageRoi;
import ij.gui.Roi;

/**
 * Selects what of a georeferenced image is shown in WorldWind: the image (as
 * displayed), the ROI groups (a layer each) and the image overlays.
 */
public class GeoWorldWindDialog extends Dialog {

	private static final Preferences PREFS = Preferences.userRoot().node("com/eco/bio7/geo/worldwind");

	private final ImagePlus imp;
	/* The ROIs of the groups (the name of the layer) and the image overlays */
	private final Map<String, List<Roi>> groups = new LinkedHashMap<String, List<Roi>>();
	private final List<Roi> overlays = new ArrayList<Roi>();
	private Button image, overlayButton, perspective;

	/** Switch to the WorldWind perspective (default: yes; also for Add Raster/Vector to WorldWind) */
	static boolean switchPerspective() {
		return PREFS.getBoolean("perspective", true);
	}
	private Table table;

	/** The choice */
	boolean withImage, withOverlays;
	final Map<String, Roi[]> chosenGroups = new LinkedHashMap<String, Roi[]>();
	/* Opened for a layer (e.g., of the Layers view): only this group checked */
	static String onlyGroup;
	Roi[] overlayRois = new Roi[0];

	public GeoWorldWindDialog(Shell shell, ImagePlus imp, Roi[] rois) {
		super(shell);
		this.imp = imp;
		for (Roi r : rois) {
			if (r instanceof ImageRoi) {
				overlays.add(r);
			} else if (r != null) {
				groups.computeIfAbsent(GdalExport.groupLayerName(r.getGroup()), k -> new ArrayList<Roi>()).add(r);
			}
		}
		setShellStyle(getShellStyle() | SWT.RESIZE);
	}

	@Override
	protected void configureShell(Shell s) {
		super.configureShell(s);
		s.setText("Show in WorldWind");
	}

	@Override
	protected Control createDialogArea(Composite parent) {
		Composite c = (Composite) super.createDialogArea(parent);
		c.setLayout(new GridLayout(2, false));
		Label info = new Label(c, SWT.WRAP);
		info.setText("The layers are transformed to WGS84 (longitude/latitude) and added to the globe.");
		GridData id = new GridData(SWT.FILL, SWT.TOP, true, false, 2, 1);
		id.widthHint = 400;
		info.setLayoutData(id);
		image = new Button(c, SWT.CHECK);
		image.setText("The image " + imp.getTitle() + (imp.getStackSize() > 1 ? " (slice " + imp.getCurrentSlice() + ")" : "") + " as displayed");
		image.setLayoutData(new GridData(SWT.FILL, SWT.CENTER, true, false, 2, 1));
		/* An empty map (white) is not shown by default */
		boolean emptyMap = "empty".equals(imp.getProperty(GdalVectorMap.MAP));
		image.setSelection(!emptyMap && PREFS.getBoolean("image", true));
		Label l = new Label(c, SWT.NONE);
		l.setText(groups.isEmpty() ? "No ROIs (ROI Manager, overlay or selection)." : "ROI groups (a layer each):");
		l.setLayoutData(new GridData(SWT.FILL, SWT.CENTER, true, false, 2, 1));
		table = new Table(c, SWT.CHECK | SWT.BORDER | SWT.V_SCROLL);
		GridData td = new GridData(SWT.FILL, SWT.FILL, true, true, 1, 2);
		td.heightHint = table.getItemHeight() * Math.max(3, Math.min(10, groups.size()));
		table.setLayoutData(td);
		for (Map.Entry<String, List<Roi>> e : groups.entrySet()) {
			TableItem it = new TableItem(table, SWT.NONE);
			it.setText(e.getKey() + " (" + e.getValue().size() + (e.getValue().size() == 1 ? " ROI)" : " ROIs)"));
			it.setData(e.getKey());
			it.setChecked(onlyGroup == null || onlyGroup.equals(e.getKey()));
		}
		table.setEnabled(!groups.isEmpty());
		Button all = new Button(c, SWT.PUSH);
		all.setText("All");
		all.setLayoutData(new GridData(SWT.FILL, SWT.TOP, false, false));
		all.addListener(SWT.Selection, e -> check(true));
		Button none = new Button(c, SWT.PUSH);
		none.setText("None");
		none.setLayoutData(new GridData(SWT.FILL, SWT.TOP, false, false));
		none.addListener(SWT.Selection, e -> check(false));
		overlayButton = new Button(c, SWT.CHECK);
		overlayButton.setText("Image overlays (" + overlays.size() + ")");
		overlayButton.setSelection(!overlays.isEmpty());
		overlayButton.setEnabled(!overlays.isEmpty());
		overlayButton.setLayoutData(new GridData(SWT.FILL, SWT.CENTER, true, false, 2, 1));
		perspective = new Button(c, SWT.CHECK);
		perspective.setText("Switch to the WorldWind perspective");
		perspective.setSelection(switchPerspective());
		perspective.setLayoutData(new GridData(SWT.FILL, SWT.CENTER, true, false, 2, 1));
		image.addListener(SWT.Selection, e -> update());
		overlayButton.addListener(SWT.Selection, e -> update());
		table.addListener(SWT.Selection, e -> update());
		return c;
	}

	@Override
	protected void createButtonsForButtonBar(Composite parent) {
		super.createButtonsForButtonBar(parent);
		update();
	}

	private void check(boolean on) {
		for (TableItem it : table.getItems()) {
			it.setChecked(on);
		}
		update();
	}

	private void update() {
		Button ok = getButton(IDialogConstants.OK_ID);
		if (ok == null) {
			return;
		}
		boolean any = image.getSelection() || overlayButton.getSelection();
		for (TableItem it : table.getItems()) {
			any |= it.getChecked();
		}
		ok.setEnabled(any);
	}

	@Override
	protected void okPressed() {
		withImage = image.getSelection();
		withOverlays = overlayButton.getSelection();
		for (TableItem it : table.getItems()) {
			if (it.getChecked()) {
				String name = (String) it.getData();
				chosenGroups.put(name, groups.get(name).toArray(new Roi[0]));
			}
		}
		overlayRois = overlays.toArray(new Roi[0]);
		PREFS.putBoolean("perspective", perspective.getSelection());
		if (!"empty".equals(imp.getProperty(GdalVectorMap.MAP))) {
			PREFS.putBoolean("image", withImage);
		}
		super.okPressed();
	}
}

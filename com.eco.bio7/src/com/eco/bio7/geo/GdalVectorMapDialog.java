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
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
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
import org.eclipse.swt.widgets.Spinner;

/**
 * The options of a vector file as map: the fill of the polygons by a numeric
 * attribute, the size and the features as ROIs.
 */
public class GdalVectorMapDialog extends Dialog {

	private static final Preferences PREFS = Preferences.userRoot().node("com/eco/bio7/geo/vectorMap");

	private final Path file;
	/* The entries of the fill: {layer, field}, null for no fill */
	private final List<String[]> fills = new ArrayList<String[]>();
	private Combo fill;
	private Spinner size;
	private Button rois;

	/** The chosen options */
	String fillLayer, fillField;
	int chosenSize;
	boolean withRois;

	/** @param fields the numeric attributes of the layers with polygons */
	public GdalVectorMapDialog(Shell shell, Path file, Map<String, List<String>> fields) {
		super(shell);
		this.file = file;
		fills.add(null);
		for (Map.Entry<String, List<String>> e : fields.entrySet()) {
			for (String f : e.getValue()) {
				fills.add(new String[] { e.getKey(), f });
			}
		}
	}

	@Override
	protected void configureShell(Shell s) {
		super.configureShell(s);
		s.setText("Open Vector as Map");
	}

	@Override
	protected Control createDialogArea(Composite parent) {
		Composite c = (Composite) super.createDialogArea(parent);
		c.setLayout(new GridLayout(2, false));
		Label info = new Label(c, SWT.WRAP);
		info.setText(file.getFileName() + ": a georeferenced image over the extent of the layers (in the coordinate system of the first layer).");
		GridData id = new GridData(SWT.FILL, SWT.TOP, true, false, 2, 1);
		id.widthHint = 420;
		info.setLayoutData(id);
		new Label(c, SWT.NONE).setText("Fill the polygons by:");
		fill = new Combo(c, SWT.READ_ONLY);
		boolean oneLayer = fills.stream().skip(1).map(f -> f[0]).distinct().count() <= 1;
		String last = PREFS.get("fill", "");
		int select = 0;
		for (int i = 0; i < fills.size(); i++) {
			String[] f = fills.get(i);
			String text = f == null ? "Nothing (an empty map)" : oneLayer ? f[1] : f[0] + ": " + f[1];
			fill.add(text);
			if (f != null && (f[0] + "\u0000" + f[1]).equals(last)) {
				select = i;
			}
		}
		fill.select(select);
		fill.setLayoutData(new GridData(SWT.FILL, SWT.CENTER, true, false));
		if (fills.size() == 1) {
			fill.setEnabled(false);
		}
		new Label(c, SWT.NONE).setText("Size (longer side):");
		size = new Spinner(c, SWT.BORDER);
		size.setValues(PREFS.getInt("size", GdalVectorMap.DEFAULT_SIZE), 100, 20000, 0, 100, 1000);
		rois = new Button(c, SWT.CHECK);
		rois.setText("Add the features as ROIs (a ROI group for each layer)");
		rois.setSelection(PREFS.getBoolean("rois", true));
		rois.setLayoutData(new GridData(SWT.FILL, SWT.CENTER, true, false, 2, 1));
		Label hint = new Label(c, SWT.WRAP);
		hint.setText("With a fill: a 32-bit image of the attribute (NaN outside of the polygons; the Geo panel shows the value under the cursor).");
		GridData hd = new GridData(SWT.FILL, SWT.TOP, true, false, 2, 1);
		hd.widthHint = 420;
		hint.setLayoutData(hd);
		return c;
	}

	@Override
	protected void okPressed() {
		String[] f = fills.get(Math.max(0, fill.getSelectionIndex()));
		fillLayer = f == null ? null : f[0];
		fillField = f == null ? null : f[1];
		chosenSize = size.getSelection();
		withRois = rois.getSelection();
		PREFS.put("fill", f == null ? "" : f[0] + "\u0000" + f[1]);
		PREFS.putInt("size", chosenSize);
		PREFS.putBoolean("rois", withRois);
		super.okPressed();
	}
}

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

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.prefs.Preferences;

import org.eclipse.jface.dialogs.Dialog;
import org.eclipse.jface.dialogs.IDialogConstants;
import org.eclipse.swt.SWT;
import org.eclipse.swt.layout.GridData;
import org.eclipse.swt.layout.GridLayout;
import org.eclipse.swt.widgets.Button;
import org.eclipse.swt.widgets.Combo;
import org.eclipse.swt.widgets.Composite;
import org.eclipse.swt.widgets.Control;
import org.eclipse.swt.widgets.Display;
import org.eclipse.swt.widgets.FileDialog;
import org.eclipse.swt.widgets.Label;
import org.eclipse.swt.widgets.Shell;
import org.eclipse.swt.widgets.Text;

import com.eco.bio7.gdal.Gdal;
import com.eco.bio7.gdal.GdalDataset;
import com.eco.bio7.gdal.GdalException;

import ij.ImagePlus;

/**
 * Orthorectification of a satellite or aerial image with a sensor model (RPC:
 * rational polynomial coefficients in the file or a .RPB / _RPC.TXT file next
 * to it) and a terrain model (DEM) or a fixed height: the displacement by the
 * terrain and the view angle is removed (gdalwarp -rpc). The orthoimage
 * (GeoTIFF) is opened in ImageJ.
 */
public class OrthoDialog extends Dialog {

	private static final Preferences PREFS = Preferences.userNodeForPackage(OrthoDialog.class).node("ortho");
	private static final String UTM = "UTM (automatic zone)";
	private static final String[] CRS = { UTM, "EPSG:4326", "EPSG:25832", "EPSG:25833", "EPSG:3857" };
	private static final String[] RESAMPLING = { "bilinear", "cubic", "lanczos", "near" };

	private Text image, dem, height, pixelSize, output;
	private Combo crs, resampling;
	private Label info;
	private Map<String, String> rpc;

	public OrthoDialog(Shell shell) {
		super(shell);
		setShellStyle(getShellStyle() | SWT.RESIZE);
	}

	@Override
	protected void configureShell(Shell s) {
		super.configureShell(s);
		s.setText("Orthorectify (RPC + DEM)");
	}

	@Override
	protected Control createDialogArea(Composite parent) {
		Composite c = (Composite) super.createDialogArea(parent);
		c.setLayout(new GridLayout(3, false));
		Label intro = new Label(c, SWT.WRAP);
		intro.setText("Removes the displacement of a satellite or aerial image by the terrain and the view angle with its sensor model (RPC) and a terrain model (DEM).");
		GridData id = new GridData(SWT.FILL, SWT.TOP, true, false, 3, 1);
		id.widthHint = 480;
		intro.setLayoutData(id);

		image = fileRow(c, "Image (with RPC):", "The image with rational polynomial coefficients (in the file or a .RPB / _RPC.TXT file next to it)", false);
		image.addListener(SWT.Modify, e -> checkRpc());
		info = new Label(c, SWT.WRAP);
		GridData d = new GridData(SWT.FILL, SWT.TOP, true, false, 3, 1);
		d.widthHint = 480;
		info.setLayoutData(d);

		dem = fileRow(c, "DEM (optional):", "A terrain model with heights above the WGS 84 ellipsoid (a DEM with a vertical datum is shifted to the ellipsoid)", false);
		dem.setText(PREFS.get("dem", ""));
		new Label(c, SWT.NONE).setText("Height without DEM:");
		height = new Text(c, SWT.BORDER);
		height.setToolTipText("A fixed height of the terrain (m above the ellipsoid) if no DEM is given (default: the mean height of the RPC)");
		height.setLayoutData(new GridData(SWT.FILL, SWT.CENTER, true, false, 2, 1));

		new Label(c, SWT.NONE).setText("Coordinate system:");
		crs = new Combo(c, SWT.DROP_DOWN);
		crs.setItems(CRS);
		crs.setText(PREFS.get("crs", UTM));
		crs.setLayoutData(new GridData(SWT.FILL, SWT.CENTER, true, false, 2, 1));
		new Label(c, SWT.NONE).setText("Pixel size:");
		pixelSize = new Text(c, SWT.BORDER);
		pixelSize.setMessage("automatic (units of the coordinate system)");
		pixelSize.setLayoutData(new GridData(SWT.FILL, SWT.CENTER, true, false, 2, 1));
		new Label(c, SWT.NONE).setText("Resampling:");
		resampling = new Combo(c, SWT.READ_ONLY);
		resampling.setItems(RESAMPLING);
		resampling.select(0);
		resampling.setLayoutData(new GridData(SWT.FILL, SWT.CENTER, true, false, 2, 1));
		output = fileRow(c, "Orthoimage:", "The GeoTIFF to write", true);
		checkRpc();
		return c;
	}

	private Text fileRow(Composite c, String label, String tip, boolean save) {
		new Label(c, SWT.NONE).setText(label);
		Text t = new Text(c, SWT.BORDER);
		t.setToolTipText(tip);
		GridData d = new GridData(SWT.FILL, SWT.CENTER, true, false);
		d.widthHint = 300;
		t.setLayoutData(d);
		Button b = new Button(c, SWT.PUSH);
		b.setText("Browse...");
		b.addListener(SWT.Selection, e -> {
			FileDialog fd = new FileDialog(getShell(), save ? SWT.SAVE : SWT.OPEN);
			if (save) {
				fd.setFilterExtensions(new String[] { "*.tif" });
				fd.setOverwrite(true);
			}
			String f = fd.open();
			if (f != null) {
				t.setText(f);
			}
		});
		return t;
	}

	private void checkRpc() {
		rpc = null;
		String f = image.getText().trim();
		if (f.isEmpty()) {
			info.setText("Please choose an image (e.g., a Pleiades, WorldView, SPOT or Planet scene with RPC).");
		} else if (!Files.isRegularFile(Path.of(f))) {
			info.setText("The image does not exist.");
		} else {
			try (GdalDataset ds = Gdal.open(f)) {
				Map<String, String> m = ds.metadata("RPC");
				if (m == null || m.isEmpty()) {
					info.setText("No RPC found: the image cannot be orthorectified with a sensor model (georeference it with control points).");
				} else {
					rpc = m;
					info.setText(String.format(Locale.ROOT, "RPC found: %d x %d pixels, center %s / %s, mean height %s m", ds.width(), ds.height(), m.getOrDefault("LONG_OFF", "?"),
							m.getOrDefault("LAT_OFF", "?"), m.getOrDefault("HEIGHT_OFF", "?")));
					if (height.getText().isBlank() && m.get("HEIGHT_OFF") != null) {
						height.setText(m.get("HEIGHT_OFF").trim());
					}
					if (output.getText().isBlank()) {
						output.setText(f.replaceAll("\\.[A-Za-z0-9]+$", "") + "_ortho.tif");
					}
				}
			} catch (GdalException e) {
				info.setText("The image could not be opened: " + e.getMessage());
			}
		}
		info.getParent().layout(true);
		Button ok = getButton(IDialogConstants.OK_ID);
		if (ok != null) {
			ok.setEnabled(rpc != null);
		}
	}

	@Override
	protected void createButtonsForButtonBar(Composite parent) {
		super.createButtonsForButtonBar(parent);
		getButton(IDialogConstants.OK_ID).setText("Orthorectify");
		getButton(IDialogConstants.OK_ID).setEnabled(rpc != null);
	}

	/* The UTM zone of the center of the RPC (WGS 84) */
	static String utm(double lon, double lat) {
		int zone = (int) Math.floor((lon + 180) / 6) + 1;
		zone = Math.max(1, Math.min(60, zone));
		return "EPSG:" + ((lat >= 0 ? 32600 : 32700) + zone);
	}

	@Override
	protected void okPressed() {
		if (rpc == null) {
			return;
		}
		String src = image.getText().trim(), out = output.getText().trim(), demFile = dem.getText().trim();
		if (out.isEmpty()) {
			info.setText("Please choose the file of the orthoimage.");
			return;
		}
		if (!demFile.isEmpty() && !Files.isRegularFile(Path.of(demFile))) {
			info.setText("The DEM does not exist.");
			return;
		}
		String srs = crs.getText().trim();
		if (UTM.equals(srs)) {
			try {
				srs = utm(Double.parseDouble(rpc.get("LONG_OFF").trim()), Double.parseDouble(rpc.get("LAT_OFF").trim()));
			} catch (RuntimeException e) {
				srs = "EPSG:4326";
			}
		}
		List<String> opts = new ArrayList<>(List.of("-overwrite", "-rpc", "-t_srs", srs, "-r", resampling.getText(), "-co", "COMPRESS=DEFLATE", "-co", "BIGTIFF=IF_SAFER"));
		if (!demFile.isEmpty()) {
			opts.addAll(List.of("-to", "RPC_DEM=" + demFile, "-to", "RPC_DEMINTERPOLATION=BILINEAR"));
		} else if (!height.getText().isBlank()) {
			opts.addAll(List.of("-to", "RPC_HEIGHT=" + height.getText().trim().replace(',', '.')));
		}
		if (!pixelSize.getText().isBlank()) {
			String s = pixelSize.getText().trim().replace(',', '.');
			try {
				Double.parseDouble(s);
			} catch (NumberFormatException e) {
				info.setText("Please enter a number as pixel size (or nothing).");
				return;
			}
			opts.addAll(List.of("-tr", s, s));
		}
		PREFS.put("dem", demFile);
		PREFS.put("crs", crs.getText().trim());
		Shell shell = getParentShell();
		String target = srs;
		GdalHandler.run("Orthorectify " + Path.of(src).getFileName(), shell, () -> {
			Files.deleteIfExists(Path.of(out));
			Gdal.warp(src, out, opts.toArray(String[]::new));
			ImagePlus imp = GdalImageJ.open(Path.of(out));
			Display.getDefault().syncExec(imp::show);
			GeoView.showFor(imp);
			System.out.println("Orthorectified: " + out + " (" + target + (demFile.isEmpty() ? ", height " + height.getText().trim() + " m" : ", DEM " + demFile) + ")");
		});
		super.okPressed();
	}
}

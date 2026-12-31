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
package com.eco.bio7.gdal.ui;

import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;

import org.eclipse.jface.dialogs.MessageDialog;
import org.eclipse.jface.preference.BooleanFieldEditor;
import org.eclipse.jface.preference.FieldEditorPreferencePage;
import org.eclipse.jface.preference.FileFieldEditor;
import org.eclipse.jface.viewers.ArrayContentProvider;
import org.eclipse.jface.viewers.LabelProvider;
import org.eclipse.jface.window.Window;
import org.eclipse.swt.SWT;
import org.eclipse.swt.custom.BusyIndicator;
import org.eclipse.swt.layout.GridData;
import org.eclipse.swt.layout.GridLayout;
import org.eclipse.swt.widgets.Button;
import org.eclipse.swt.widgets.Composite;
import org.eclipse.swt.widgets.Label;
import org.eclipse.swt.widgets.Table;
import org.eclipse.swt.widgets.TableColumn;
import org.eclipse.swt.widgets.TableItem;
import org.eclipse.ui.IWorkbench;
import org.eclipse.ui.IWorkbenchPreferencePage;
import org.eclipse.ui.dialogs.ListDialog;

import com.eco.bio7.gdal.Gdal;
import com.eco.bio7.gdal.GdalLibraryFinder;
import com.eco.bio7.gdal.GdalProbe;

/** The preferences of GDAL: activation, loading at startup, the library, its test and the installation. */
public class GdalPreferencePage extends FieldEditorPreferencePage implements IWorkbenchPreferencePage {

	private FileFieldEditor libraryField;
	private Label status;

	public GdalPreferencePage() {
		super(GRID);
		setPreferenceStore(GdalPreferences.store());
		setDescription("GDAL (raster and vector formats, coordinate systems) of an installation on this computer, called with the Foreign Function and Memory API.\n"
				+ "GDAL is only loaded if it is activated; a new library is tested first in a separate process.");
	}

	@Override
	public void init(IWorkbench workbench) {
	}

	@Override
	protected void createFieldEditors() {
		Composite parent = getFieldEditorParent();
		addField(new BooleanFieldEditor(GdalPreferences.ENABLED, "Activate GDAL (loaded when it is used)", parent));
		addField(new BooleanFieldEditor(GdalPreferences.LOAD_AT_STARTUP, "Load GDAL at startup (in the background)", parent));
		BooleanFieldEditor plate = new BooleanFieldEditor(GdalPreferences.PLATE_MOTION,
				"WorldWind: correct the plate motion of regional frames (ETRS89, NAD83, GDA2020, NZGD2000, ...; about 0.5 to 2 m)", parent);
		plate.getDescriptionControl(parent).setToolTipText("Regional frames move with their tectonic plate, WGS84 (ITRF2020) not. By default they are taken as equal to WGS84; "
				+ "with this, rasters and vectors are moved to their position at the current date (the transformation of PROJ to ITRF2020, about 1 cm accurate).");
		addField(plate);
		BooleanFieldEditor network = new BooleanFieldEditor(GdalPreferences.PROJ_NETWORK, "Download missing datum grids of PROJ when needed (cdn.proj.org, internet)", parent);
		network.getDescriptionControl(parent).setToolTipText("Exact datum transformations (e.g. DHDN, NAD27, OSGB36 to WGS84) need datum grids. Missing ones are downloaded "
				+ "from the server of PROJ when used and kept in " + GdalLibraryFinder.userProjData() + ". Without them PROJ uses less exact transformations (a warning is shown).");
		addField(network);
		libraryField = new FileFieldEditor(GdalPreferences.LIBRARY, "GDAL library (empty: automatic search):", parent);
		addField(libraryField);

		Composite buttons = new Composite(parent, SWT.NONE);
		buttons.setLayoutData(new GridData(SWT.FILL, SWT.TOP, true, false, 3, 1));
		buttons.setLayout(new GridLayout(3, false));
		button(buttons, "Detect...", "Search the GDAL libraries of this computer (conda, Homebrew, the packages of Linux, QGIS, OSGeo4W, also installed for the current user)", this::detect);
		button(buttons, "Test", "Test the library in a separate process (without loading it into the application)", this::test);
		button(buttons, "Install GDAL...", "Install GDAL with a package manager", () -> GdalInstaller.open(getShell()));

		status = new Label(parent, SWT.WRAP);
		status.setLayoutData(new GridData(SWT.FILL, SWT.TOP, true, false, 3, 1));
		updateStatus();

		/* Additional web maps for the georeferenced images (New Georeferenced Image) and the simulation API (by their name) */
		Label separator = new Label(parent, SWT.SEPARATOR | SWT.HORIZONTAL);
		separator.setLayoutData(new GridData(SWT.FILL, SWT.TOP, true, false, 3, 1));
		Label title = new Label(parent, SWT.WRAP);
		title.setText("Additional web maps (XYZ tiles of 256 pixels in Web Mercator, a WMS or a WMTS, e.g., of a map server of your institution or an open service): "
				+ "offered in New Georeferenced Image, as layers of WorldWind (XYZ and WMS) and in the simulation API by their name. Use a map only by the terms of its provider. "
				+ "Catalog: free maps with an open license (e.g., the orthophotos of the German states) to add.");
		GridData td = new GridData(SWT.FILL, SWT.TOP, true, false, 3, 1);
		td.widthHint = 300;
		title.setLayoutData(td);
		Composite maps = new Composite(parent, SWT.NONE);
		maps.setLayoutData(new GridData(SWT.FILL, SWT.FILL, true, true, 3, 1));
		GridLayout ml = new GridLayout(2, false);
		ml.marginWidth = 0;
		maps.setLayout(ml);
		webTable = new Table(maps, SWT.BORDER | SWT.FULL_SELECTION | SWT.SINGLE);
		webTable.setHeaderVisible(true);
		webTable.setLinesVisible(true);
		GridData tg = new GridData(SWT.FILL, SWT.FILL, true, true);
		tg.heightHint = webTable.getItemHeight() * 5;
		tg.widthHint = 300;
		webTable.setLayoutData(tg);
		for (String c : new String[] { "Name", "Zoom", "Address", "Attribution" }) {
			new TableColumn(webTable, SWT.NONE).setText(c);
		}
		Composite mb = new Composite(maps, SWT.NONE);
		mb.setLayoutData(new GridData(SWT.FILL, SWT.TOP, false, false));
		GridLayout bl = new GridLayout(1, true);
		bl.marginWidth = 0;
		bl.marginHeight = 0;
		mb.setLayout(bl);
		mapButton(mb, "Add...", () -> editMap(-1));
		mapButton(mb, "Catalog...", () -> {
			List<String> names = new ArrayList<>();
			for (String[] m : webMaps) {
				names.add(m[0]);
			}
			WebMapCatalog.open(getShell(), names, chosen -> {
				webMaps.addAll(chosen);
				fillWebTable();
			});
		});
		mapButton(mb, "Edit...", () -> editMap(webTable.getSelectionIndex()));
		mapButton(mb, "Test...", () -> {
			int k = webTable.getSelectionIndex();
			if (k >= 0) {
				String[] m = webMaps.get(k);
				testMap(m[0], m[1], m[2], m[3]);
			}
		});
		mapButton(mb, "Remove", () -> {
			int k = webTable.getSelectionIndex();
			if (k >= 0) {
				webMaps.remove(k);
				fillWebTable();
			}
		});
		webTable.addListener(SWT.DefaultSelection, _ -> editMap(webTable.getSelectionIndex()));
		webMaps = new ArrayList<>(GdalPreferences.webMaps());
		fillWebTable();
	}

	private Table webTable;
	private List<String[]> webMaps;

	private static void mapButton(Composite parent, String text, Runnable action) {
		Button b = new Button(parent, SWT.PUSH);
		b.setText(text);
		b.setLayoutData(new GridData(SWT.FILL, SWT.TOP, true, false));
		b.addListener(SWT.Selection, _ -> action.run());
	}

	private void fillWebTable() {
		webTable.removeAll();
		for (String[] m : webMaps) {
			new TableItem(webTable, SWT.NONE).setText(new String[] { m[0], m[3], m[1], m[2] });
		}
		for (TableColumn c : webTable.getColumns()) {
			c.pack();
			c.setWidth(Math.min(c.getWidth(), 260));
		}
	}

	/* The names of the built-in web maps: not for an additional one */
	private static final java.util.Set<String> RESERVED = java.util.Set.of("topo", "osm", "satellite", "custom");

	/* Adds (index -1) or edits a web map */
	private void editMap(int index) {
		if (index < -1 || index >= webMaps.size()) {
			return;
		}
		String[] m = index < 0 ? new String[] { "", "", "", "18" } : webMaps.get(index);
		org.eclipse.jface.dialogs.Dialog d = new org.eclipse.jface.dialogs.Dialog(getShell()) {
			private org.eclipse.swt.widgets.Text[] fields = new org.eclipse.swt.widgets.Text[4];
			private Label error;

			@Override
			protected void configureShell(org.eclipse.swt.widgets.Shell shell) {
				super.configureShell(shell);
				shell.setText(index < 0 ? "Add Web Map" : "Edit Web Map");
			}

			@Override
			protected org.eclipse.swt.widgets.Control createDialogArea(Composite p) {
				Composite c = (Composite) super.createDialogArea(p);
				c.setLayout(new GridLayout(2, false));
				String[] labels = { "Name:", "Address:", "Attribution:", "Finest zoom level (0 - 24):" };
				String[] tips = { "Used in the list of the maps and in the simulation API (backgroundWeb(name, \"<name>\"))",
						"XYZ tiles: https://tile.example.org/{z}/{x}/{y}.png ({-y}: the rows from the bottom, TMS)\n"
								+ "WMS: https://server.example.org/wms?SERVICE=WMS&LAYERS=<layer>&CRS=EPSG:3857 (VERSION, FORMAT and STYLES are optional)\n"
								+ "WMTS: https://server.example.org/WMTSCapabilities.xml (,layer=<layer> if it has several layers)",
						"Shown on the images and maps (required by most licences)",
						"XYZ: the finest zoom level of the tiles; WMS: the finest pixel size as zoom level of Web Mercator (18: about 0.4 m, 20: about 0.1 m in Central Europe); "
								+ "WMTS: not used (the levels of the service)" };
				for (int i = 0; i < 4; i++) {
					new Label(c, SWT.NONE).setText(labels[i]);
					fields[i] = new org.eclipse.swt.widgets.Text(c, SWT.BORDER);
					GridData g = new GridData(SWT.FILL, SWT.CENTER, true, false);
					g.widthHint = 420;
					fields[i].setLayoutData(g);
					fields[i].setText(m[i]);
					fields[i].setToolTipText(tips[i]);
					fields[i].addListener(SWT.Modify, _ -> check());
				}
				Composite row = new Composite(c, SWT.NONE);
				row.setLayoutData(new GridData(SWT.FILL, SWT.CENTER, true, false, 2, 1));
				GridLayout rl = new GridLayout(3, false);
				rl.marginWidth = 0;
				row.setLayout(rl);
				Button layersButton = new Button(row, SWT.PUSH);
				layersButton.setText("Layers of the WMS...");
				layersButton.setToolTipText("Reads the layers of the WMS of the address (GetCapabilities, e.g., https://server.example.org/wms) and sets the chosen one");
				layersButton.addListener(SWT.Selection, _ -> chooseWmsLayer(getShell(), fields));
				Button testButton = new Button(row, SWT.PUSH);
				testButton.setText("Test...");
				testButton.setToolTipText("Shows the map in a zoomable preview");
				testButton.addListener(SWT.Selection, _ -> testMap(fields[0].getText().strip(), fields[1].getText().strip(), fields[2].getText().strip(), fields[3].getText().strip()));
				Label hint = new Label(row, SWT.WRAP);
				hint.setText("For a WMS: enter the address of the server and choose a layer. Enter the attribution of its terms of use.");
				GridData hg = new GridData(SWT.FILL, SWT.CENTER, true, false);
				hg.widthHint = 300;
				hint.setLayoutData(hg);
				error = new Label(c, SWT.WRAP);
				error.setLayoutData(new GridData(SWT.FILL, SWT.TOP, true, false, 2, 1));
				return c;
			}

			@Override
			protected void createButtonsForButtonBar(Composite p) {
				super.createButtonsForButtonBar(p);
				check();
			}

			private void check() {
				String msg = problem(fields[0].getText().strip(), fields[1].getText().strip(), fields[3].getText().strip(), index);
				if (error != null && !error.isDisposed()) {
					error.setText(msg == null ? "" : msg);
					error.getParent().layout(true);
				}
				if (getButton(OK) != null) {
					getButton(OK).setEnabled(msg == null);
				}
			}

			@Override
			protected void okPressed() {
				String[] v = new String[4];
				for (int i = 0; i < 4; i++) {
					v[i] = fields[i].getText().strip();
				}
				if (index < 0) {
					webMaps.add(v);
				} else {
					webMaps.set(index, v);
				}
				super.okPressed();
			}
		};
		if (d.open() == Window.OK) {
			fillWebTable();
		}
	}

	/* Shows a web map in the zoomable preview of the Geo perspective (by reflection: the plugin doesn't depend on it) */
	private void testMap(String name, String address, String attribution, String zoom) {
		if (address.isEmpty()) {
			return;
		}
		int z;
		try {
			z = Math.max(0, Math.min(24, Integer.parseInt(zoom)));
		} catch (NumberFormatException e) {
			z = 18;
		}
		if (!GdalActivation.ensureLoaded(getShell())) {
			return;
		}
		try {
			org.osgi.framework.Bundle b = org.eclipse.core.runtime.Platform.getBundle("com.eco.bio7");
			Class<?> c = b.loadClass("com.eco.bio7.geo.MapPreview");
			c.getMethod("test", org.eclipse.swt.widgets.Shell.class, String.class, String.class, String.class, int.class).invoke(null, getShell(), name, address,
					attribution, z);
		} catch (Throwable e) {
			Throwable t = e instanceof java.lang.reflect.InvocationTargetException i && i.getCause() != null ? i.getCause() : e;
			org.eclipse.jface.dialogs.MessageDialog.openError(getShell(), "Test of the Web Map", "The preview can't be opened (GDAL must be loaded): " + t);
		}
	}

	/* Reads the layers of the WMS of the address field and sets the chosen layer (and an empty attribution) */
	private static void chooseWmsLayer(org.eclipse.swt.widgets.Shell parent, org.eclipse.swt.widgets.Text[] fields) {
		String address = fields[1].getText().strip();
		String plain = address.replaceFirst("(?i)^WMS:", "").toLowerCase(java.util.Locale.ROOT);
		if (!plain.startsWith("http://") && !plain.startsWith("https://")) {
			org.eclipse.jface.dialogs.MessageDialog.openInformation(parent, "Layers of the WMS", "Enter the address of the WMS first (https://...).");
			return;
		}
		org.eclipse.swt.widgets.Shell shell = new org.eclipse.swt.widgets.Shell(parent, SWT.DIALOG_TRIM | SWT.RESIZE | SWT.APPLICATION_MODAL);
		shell.setText("Layers of the WMS");
		shell.setLayout(new GridLayout(1, false));
		Label info = new Label(shell, SWT.WRAP);
		info.setText("Reading the layers of " + WmsCapabilities.base(address) + " ...");
		GridData ig = new GridData(SWT.FILL, SWT.TOP, true, false);
		ig.widthHint = 620;
		info.setLayoutData(ig);
		Table table = new Table(shell, SWT.BORDER | SWT.FULL_SELECTION | SWT.SINGLE);
		table.setHeaderVisible(true);
		table.setLinesVisible(true);
		GridData tg = new GridData(SWT.FILL, SWT.FILL, true, true);
		tg.heightHint = table.getItemHeight() * 14;
		table.setLayoutData(tg);
		for (String c : new String[] { "Title", "Name", "WorldWind", "Web Mercator" }) {
			new TableColumn(table, SWT.NONE).setText(c);
		}
		Composite buttons = new Composite(shell, SWT.NONE);
		buttons.setLayoutData(new GridData(SWT.END, SWT.CENTER, false, false));
		buttons.setLayout(new GridLayout(2, true));
		Button cancel = new Button(buttons, SWT.PUSH);
		cancel.setText("Cancel");
		cancel.setLayoutData(new GridData(SWT.FILL, SWT.CENTER, true, false));
		Button ok = new Button(buttons, SWT.PUSH);
		ok.setText("Use the Layer");
		ok.setLayoutData(new GridData(SWT.FILL, SWT.CENTER, true, false));
		ok.setEnabled(false);
		shell.setDefaultButton(ok);
		WmsCapabilities.Service[] service = new WmsCapabilities.Service[1];
		Runnable use = () -> {
			int k = table.getSelectionIndex();
			if (k < 0 || service[0] == null) {
				return;
			}
			WmsCapabilities.Layer l = service[0].layers().get(k);
			fields[1].setText(WmsCapabilities.address(address, service[0], l));
			if (fields[0].getText().isBlank()) {
				fields[0].setText(l.title().isEmpty() ? l.name() : l.title());
			}
			/* Only the attribution of the service (not its title): else the user enters it from its terms */
			if (fields[2].getText().isBlank() && !l.attribution().isEmpty()) {
				fields[2].setText(l.attribution().startsWith("\u00a9") ? l.attribution() : "\u00a9 " + l.attribution());
			}
			shell.close();
		};
		ok.addListener(SWT.Selection, _ -> use.run());
		table.addListener(SWT.DefaultSelection, _ -> use.run());
		table.addListener(SWT.Selection, _ -> ok.setEnabled(table.getSelectionIndex() >= 0));
		cancel.addListener(SWT.Selection, _ -> shell.close());
		shell.pack();
		org.eclipse.swt.graphics.Rectangle b = parent.getBounds(), sb = shell.getBounds();
		shell.setLocation(b.x + (b.width - sb.width) / 2, b.y + (b.height - sb.height) / 3);
		shell.open();
		org.eclipse.swt.widgets.Display display = shell.getDisplay();
		Thread t = new Thread(() -> {
			String message;
			WmsCapabilities.Service s = null;
			try {
				s = WmsCapabilities.read(address);
				message = null;
			} catch (Exception e) {
				message = e.getMessage() == null ? e.toString() : e.getMessage();
			}
			WmsCapabilities.Service result = s;
			String error = message;
			display.asyncExec(() -> {
				if (shell.isDisposed()) {
					return;
				}
				if (result == null) {
					info.setText("The layers can't be read: " + error);
				} else {
					service[0] = result;
					for (WmsCapabilities.Layer l : result.layers()) {
						new TableItem(table, SWT.NONE).setText(new String[] { l.title(), l.name(), l.lonLat() ? "yes" : "no (no longitude/latitude)", l.webMercator() ? "yes" : "no" });
					}
					for (TableColumn c : table.getColumns()) {
						c.pack();
						c.setWidth(Math.min(c.getWidth(), 300));
					}
					info.setText((result.title().isEmpty() ? "" : result.title() + ": ") + result.layers().size() + " layers. "
							+ "WorldWind shows a layer only if it is offered in longitude/latitude; the images use Web Mercator if offered. "
							+ "Check the terms of use of the service.");
				}
				info.getParent().layout(true);
			});
		}, "WMS capabilities");
		t.setDaemon(true);
		t.start();
	}

	/* The problem of the fields of a web map, null if none */
	private String problem(String name, String url, String zoom, int index) {
		if (name.isEmpty()) {
			return "Enter a name.";
		}
		if (RESERVED.contains(name.toLowerCase(java.util.Locale.ROOT))) {
			return "The name \"" + name + "\" is used by a built-in map.";
		}
		for (int i = 0; i < webMaps.size(); i++) {
			if (i != index && webMaps.get(i)[0].equalsIgnoreCase(name)) {
				return "A web map with the name \"" + name + "\" exists.";
			}
		}
		String u = url.toUpperCase(java.util.Locale.ROOT);
		boolean wmts = u.startsWith("WMTS:") || u.contains("WMTSCAPABILITIES") || u.contains("SERVICE=WMTS");
		boolean wms = !wmts && (u.startsWith("WMS:") || u.contains("SERVICE=WMS"));
		String plain = u.replaceFirst("^WMTS?:", "");
		if (!plain.startsWith("HTTP://") && !plain.startsWith("HTTPS://") && !plain.startsWith("FILE:")) {
			return "The address must start with https://, http:// or file:";
		}
		if (wms && !u.contains("LAYERS=")) {
			return "The address of a WMS needs LAYERS=<name> (see its GetCapabilities).";
		}
		if (!wms && !wmts && (!url.contains("{z}") || !url.contains("{x}") || !(url.contains("{y}") || url.contains("{-y}")))) {
			return "XYZ tiles need {z}, {x} and {y} ({-y}: rows from the bottom); a WMS needs SERVICE=WMS and LAYERS=...; a WMTS the address of its WMTSCapabilities.xml.";
		}
		try {
			int z = Integer.parseInt(zoom);
			if (z < 0 || z > 24) {
				return "The zoom level must be within 0 to 24.";
			}
		} catch (NumberFormatException e) {
			return "The zoom level must be a number (0 to 24).";
		}
		return null;
	}

	@Override
	protected void performDefaults() {
		super.performDefaults();
		if (webMaps != null) {
			webMaps.clear();
			fillWebTable();
		}
	}

	private static void button(Composite parent, String text, String tip, Runnable action) {
		Button b = new Button(parent, SWT.PUSH);
		b.setText(text);
		b.setToolTipText(tip);
		b.addListener(SWT.Selection, _ -> action.run());
	}

	private void updateStatus() {
		Path lib;
		String text;
		if (Gdal.isLoaded()) {
			lib = Gdal.library();
			text = "Loaded: GDAL " + Gdal.version() + "\n" + lib;
		} else {
			lib = GdalActivation.library();
			text = "Not loaded. " + (lib != null ? "Library: " + lib : "No GDAL library was found.");
		}
		if (lib != null) {
			text += "\n\n" + datumHint(lib);
		}
		status.setText(text);
		status.getParent().layout(true, true);
	}

	/*
	 * The datum grids of PROJ: without them datum transformations (e.g., NAD27 or
	 * DHDN to WGS84) use approximate parameters (about 10 m, partly more)
	 */
	static String datumHint(Path lib) {
		Path proj = GdalLibraryFinder.projData(lib);
		Path user = GdalLibraryFinder.userProjData();
		int n = GdalLibraryFinder.datumGrids(proj, user).size();
		if (n > 0) {
			return "Datum grids of PROJ: " + n + " (exact datum transformations, about 1 m).";
		}
		String install = GdalLibraryFinder.WINDOWS && lib.toString().toLowerCase(java.util.Locale.ROOT).contains("osgeo4w")
				? "the package 'proj-data' in the OSGeo4W installer (Advanced Install, Libs)"
				: lib.toString().toLowerCase(java.util.Locale.ROOT).contains("conda") || lib.toString().toLowerCase(java.util.Locale.ROOT).contains("forge")
						? "the conda package 'proj-data' (conda install -c conda-forge proj-data)"
						: "the package of the datum grids of PROJ (e.g., 'proj-data')";
		return "No datum grids of PROJ found: datum transformations (e.g., NAD27 or DHDN to WGS84) use approximate parameters "
				+ "(about 10 m, partly more). For exact transformations install " + install
				+ ", or download single grids from https://cdn.proj.org (e.g., us_noaa_conus.tif for NAD27 in the USA) into\n" + user;
	}

	/* The libraries of this computer: one is selected (tested in a separate process) */
	private void detect() {
		List<Path> found = new ArrayList<>();
		BusyIndicator.showWhile(getShell().getDisplay(), () -> found.addAll(GdalLibraryFinder.candidates()));
		if (found.isEmpty()) {
			if (MessageDialog.openQuestion(getShell(), "GDAL", "No GDAL library was found on this computer.\n\nInstall GDAL?")) {
				GdalInstaller.open(getShell());
			}
			return;
		}
		ListDialog dialog = new ListDialog(getShell());
		dialog.setTitle("GDAL Libraries");
		dialog.setMessage("Select the GDAL library (it is tested in a separate process):");
		dialog.setContentProvider(ArrayContentProvider.getInstance());
		dialog.setLabelProvider(new LabelProvider());
		dialog.setInput(found);
		dialog.setInitialSelections(found.get(0));
		dialog.setWidthInChars(80);
		if (dialog.open() != Window.OK || dialog.getResult() == null || dialog.getResult().length == 0) {
			return;
		}
		Path lib = (Path) dialog.getResult()[0];
		GdalProbe.Result r = probe(lib);
		if (r.ok()) {
			libraryField.setStringValue(lib.toString());
			GdalPreferences.store().setValue(GdalPreferences.TESTED, lib.toAbsolutePath().normalize().toString());
			MessageDialog.openInformation(getShell(), "GDAL", "GDAL " + r.version() + " works:\n" + lib + "\n\nPress 'Apply' to use it.");
		} else {
			MessageDialog.openError(getShell(), "GDAL", "The library doesn't work:\n" + lib + "\n\n" + r.message());
		}
	}

	/* Tests the library of the field (or the automatic search) */
	private void test() {
		String s = libraryField.getStringValue().strip();
		Path lib = s.isEmpty() ? GdalLibraryFinder.find().orElse(null) : GdalLibraryFinder.resolve(Path.of(s));
		if (lib == null) {
			MessageDialog.openInformation(getShell(), "GDAL", "No GDAL library " + (s.isEmpty() ? "was found." : "at " + s));
			return;
		}
		GdalProbe.Result r = probe(lib);
		if (r.ok()) {
			GdalPreferences.store().setValue(GdalPreferences.TESTED, lib.toAbsolutePath().normalize().toString());
			MessageDialog.openInformation(getShell(), "GDAL", "GDAL " + r.version() + " works:\n" + lib);
		} else {
			MessageDialog.openError(getShell(), "GDAL", "The library doesn't work:\n" + lib + "\n\n" + r.message());
		}
	}

	private GdalProbe.Result probe(Path lib) {
		GdalProbe.Result[] r = new GdalProbe.Result[1];
		BusyIndicator.showWhile(getShell().getDisplay(), () -> r[0] = GdalProbe.test(lib));
		return r[0];
	}

	@Override
	public boolean performOk() {
		String before = GdalPreferences.store().getString(GdalPreferences.LIBRARY);
		boolean ok = super.performOk();
		if (webMaps != null) {
			GdalPreferences.store().setValue(GdalPreferences.WEBMAPS, GdalPreferences.formatWebMaps(webMaps));
		}
		GdalPreferences.save();
		if (Gdal.isLoaded()) {
			Gdal.setProjNetwork(GdalPreferences.projNetwork());
		}
		String after = GdalPreferences.store().getString(GdalPreferences.LIBRARY);
		if (Gdal.isLoaded() && !before.equals(after)) {
			MessageDialog.openInformation(getShell(), "GDAL", "GDAL is loaded (" + Gdal.library() + ").\n\nThe selected library is used after a restart.");
		}
		return ok;
	}
}

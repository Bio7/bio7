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

import org.eclipse.nebula.widgets.grid.Grid;
import org.eclipse.nebula.widgets.grid.GridColumn;
import org.eclipse.nebula.widgets.grid.GridItem;
import org.eclipse.swt.SWT;
import org.eclipse.swt.custom.CTabFolder;
import org.eclipse.swt.custom.CTabItem;
import org.eclipse.swt.widgets.Display;
import org.eclipse.ui.IWorkbenchPage;
import org.eclipse.ui.IWorkbenchWindow;
import org.eclipse.ui.PlatformUI;

import com.eco.bio7.rbridge.Bio7Grid;
import com.eco.bio7.rbridge.GridHistory;
import com.eco.bio7.rbridge.RTable;
import com.eco.bio7.rbridge.Spread;

import ij.measure.ResultsTable;

/**
 * The results of the geo tools (measurements, statistics, metrics) as a sheet
 * of the Table view instead of a results window of ImageJ: a sheet for each
 * title, filled again when the tool runs again with the same title. Without the
 * Table view the results window of ImageJ is shown.
 */
final class GeoTable {

	/* The data key of a sheet of results (its title) */
	private static final String KEY = "com.eco.bio7.geo.results";

	private GeoTable() {
	}

	/** Shows the results table as a sheet of the Table view (any thread). */
	static void show(ResultsTable rt, String title) {
		Display display = Display.getDefault();
		if (Display.getCurrent() == null) {
			display.asyncExec(() -> show(rt, title));
			return;
		}
		try {
			IWorkbenchWindow window = PlatformUI.getWorkbench().getActiveWorkbenchWindow();
			IWorkbenchPage page = window == null ? null : window.getActivePage();
			if (page == null) {
				rt.show(title);
				return;
			}
			page.showView(RTable.ID, null, IWorkbenchPage.VIEW_VISIBLE);
			CTabFolder folder = RTable.getTabFolder();
			if (folder == null || folder.isDisposed()) {
				rt.show(title);
				return;
			}
			fill(folder, rt, title);
		} catch (Exception e) {
			System.err.println("Geo: the results could not be shown in the Table view (" + e.getMessage() + "), shown in ImageJ.");
			rt.show(title);
		}
	}

	private static void fill(CTabFolder folder, ResultsTable rt, String title) {
		String[] headings = rt.getHeadings();
		int rows = rt.size();
		Grid grid = find(folder, title);
		if (grid == null) {
			grid = new Spread().spread(folder, Math.max(1, headings.length), Math.max(1, rows), title);
			grid.setData(KEY, title);
		}
		grid.setRedraw(false);
		try {
			while (grid.getColumnCount() > Math.max(1, headings.length)) {
				grid.getColumn(grid.getColumnCount() - 1).dispose();
			}
			while (grid.getColumnCount() < headings.length) {
				new GridColumn(grid, SWT.NONE).setWidth(50);
			}
			grid.disposeAllItems();
			for (int r = 0; r < rows; r++) {
				new GridItem(grid, SWT.NONE);
			}
			for (int c = 0; c < headings.length; c++) {
				grid.getColumn(c).setText(headings[c]);
			}
			for (int c = 0; c < headings.length; c++) {
				/* The column of the row labels has no index (its heading is e.g. "Label") */
				boolean label = rt.getColumnIndex(headings[c]) == ResultsTable.COLUMN_NOT_FOUND;
				for (int r = 0; r < rows; r++) {
					String v;
					if (label) {
						v = rt.getLabel(r);
					} else {
						v = rt.getStringValue(headings[c], r);
					}
					grid.getItem(r).setText(c, v == null || v.equals("NaN") ? "" : v);
				}
			}
		} finally {
			grid.setRedraw(true);
		}
		Bio7Grid.fitColumns(grid, true);
		/* Again when the sheet is laid out (a new sheet measures its texts too small before) */
		Grid fitted = grid;
		grid.getDisplay().asyncExec(() -> {
			if (!fitted.isDisposed()) {
				Bio7Grid.fitColumns(fitted, true);
			}
		});
		GridHistory.clear(grid);
		RTable.setGrid(grid);
		for (CTabItem t : folder.getItems()) {
			if (t.getData() == grid) {
				folder.setSelection(t);
			}
		}
	}

	/* The sheet of results with the title, null if none is open */
	private static Grid find(CTabFolder folder, String title) {
		for (CTabItem t : folder.getItems()) {
			if (t.getData() instanceof Grid grid && !grid.isDisposed() && title.equals(grid.getData(KEY))) {
				return grid;
			}
		}
		return null;
	}
}

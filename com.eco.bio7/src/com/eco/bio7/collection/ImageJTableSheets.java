/*******************************************************************************
 * Copyright (c) 2007-2026 M. Austenfeld
 * All rights reserved. This program and the accompanying materials
 * are made available under the terms of the Eclipse Public License v1.0
 * which accompanies this distribution, and is available at
 * http://www.eclipse.org/legal/epl-v10.html
 *
 * Contributors:
 *     M. Austenfeld
 *******************************************************************************/
package com.eco.bio7.collection;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.function.Consumer;

import org.eclipse.nebula.widgets.grid.Grid;
import org.eclipse.nebula.widgets.grid.GridColumn;
import org.eclipse.nebula.widgets.grid.GridItem;
import org.eclipse.swt.SWT;
import org.eclipse.swt.custom.CTabFolder;
import org.eclipse.swt.custom.CTabItem;
import org.eclipse.swt.graphics.Point;
import org.eclipse.swt.widgets.Display;
import org.eclipse.ui.IViewPart;
import org.eclipse.ui.IWorkbenchPage;
import org.eclipse.ui.IWorkbenchWindow;
import org.eclipse.ui.PartInitException;
import org.eclipse.ui.PlatformUI;

import com.eco.bio7.rbridge.RTable;
import com.eco.bio7.rbridge.Spread;

import ij.text.TextWindowViewProvider;
import ij.text.TextPanel;
import ij.text.TextWindow;

/**
 * Displays the tables of ImageJ (the "Results" and the other tables of a
 * ResultsTable) in sheets of the Table view instead of in windows (option of
 * the Bio7 ImageJ preferences). The table windows of ImageJ stay hidden and keep
 * the data, so that macros, plugins and the menu commands of the tables work as
 * usual. A sheet shows the rows of its table (updated when ImageJ changes them),
 * selecting rows of the sheet selects them in the table (and vice versa),
 * removing rows of the sheet deletes them in the table and closing the sheet
 * closes the table ("Save measurements?"). Disabling the option displays the
 * open tables in their windows again. Used by {@link ImageJTextWindows}.
 */
final class ImageJTableSheets implements TextWindowViewProvider {

	/* The maximum number of cells selected in a sheet for a selection of ImageJ */
	private static final int MAX_SELECTED_CELLS = 200000;

	/* The sheets of the tables (only in the user interface thread) */
	private final Map<TextWindow, Grid> sheets = new HashMap<TextWindow, Grid>();
	/* The lines shown in the sheets (only compared lines are set again) */
	private final Map<Grid, String[]> shownLines = new HashMap<Grid, String[]>();
	private final Map<Grid, String> shownHeadings = new HashMap<Grid, String>();
	/* The tables with changes or selections not shown yet (any thread) */
	private final Set<TextWindow> changed = ConcurrentHashMap.newKeySet();
	private final Set<TextWindow> selected = ConcurrentHashMap.newKeySet();
	private final AtomicBoolean updateScheduled = new AtomicBoolean();
	/* A selection of the sheet is set in the table (not shown in the sheet again) */
	private boolean selectingFromSheet;
	private final Display display;

	ImageJTableSheets(Display display) {
		this.display = display;
	}

	/* ---------------------- TextWindowViewProvider ----------------------- */

	@Override
	public boolean accepts(TextWindow win) {
		return PlatformUI.isWorkbenchRunning();
	}

	@Override
	public void show(TextWindow win) {
		changed.add(win);
		inUiThread(() -> {
			Grid grid = sheet(win, true);
			if (grid != null) {
				select(grid);
			}
		});
	}

	@Override
	public void changed(TextWindow win) {
		changed.add(win);
		scheduleUpdate();
	}

	@Override
	public void selectionChanged(TextWindow win) {
		if (selectingFromSheet && Display.getCurrent() != null) {
			return;
		}
		selected.add(win);
		scheduleUpdate();
	}

	@Override
	public void closed(TextWindow win) {
		changed.remove(win);
		selected.remove(win);
		inUiThread(() -> {
			Grid grid = sheets.remove(win);
			if (grid != null) {
				removeSheet(grid);
			}
		});
	}

	/* ------------------------------ Sheets ------------------------------- */

	private void inUiThread(Runnable r) {
		if (display.isDisposed()) {
			return;
		}
		if (Display.getCurrent() == display) {
			r.run();
		} else {
			display.asyncExec(r);
		}
	}

	/* One update for many changes (e.g., a measurement of many ROIs adds a row for each ROI) */
	private void scheduleUpdate() {
		if (display.isDisposed() || !updateScheduled.compareAndSet(false, true)) {
			return;
		}
		display.asyncExec(() -> {
			updateScheduled.set(false);
			List<TextWindow> tables = new ArrayList<TextWindow>(changed);
			changed.removeAll(tables);
			for (TextWindow win : tables) {
				Grid grid = sheet(win, false);
				if (grid != null) {
					fill(win, grid);
				}
			}
			List<TextWindow> selections = new ArrayList<TextWindow>(selected);
			selected.removeAll(selections);
			for (TextWindow win : selections) {
				Grid grid = sheets.get(win);
				if (grid != null && !grid.isDisposed()) {
					showSelection(win, grid);
				}
			}
		});
	}

	/*
	 * The sheet of the table: created (in the Table view, which is opened) if it
	 * does not exist or was closed with the view. Null if the table is closed or
	 * the view cannot be opened.
	 */
	private Grid sheet(TextWindow win, boolean toFront) {
		if (win.isClosed() || !win.isProvidedView()) {
			return null;
		}
		Grid grid = sheets.get(win);
		if (grid != null && !grid.isDisposed()) {
			if (toFront) {
				showTableView(true);
			}
			return grid;
		}
		if (!showTableView(toFront) || RTable.getTabFolder() == null || RTable.getTabFolder().isDisposed()) {
			return null;
		}
		CTabFolder folder = RTable.getTabFolder();
		Grid current = RTable.getGrid();
		grid = new Spread().spread(folder, 1, 1, win.getTitle());
		RTable.setGrid(grid);
		grid.getItem(0).dispose(); // the rows of the table
		sheets.put(win, grid);
		connect(win, grid);
		fill(win, grid);
		if (!toFront && current != null && !current.isDisposed()) {
			/* A new table in the background: the selected sheet stays selected */
			for (CTabItem item : folder.getItems()) {
				if (item.getData() == current) {
					folder.setSelection(item);
					RTable.setGrid(current);
					break;
				}
			}
		}
		return grid;
	}

	/* Opens the Table view (brought to front, or only created). Returns false if it is not available. */
	private static boolean showTableView(boolean toFront) {
		try {
			IWorkbenchWindow window = PlatformUI.getWorkbench().getActiveWorkbenchWindow();
			if (window == null && PlatformUI.getWorkbench().getWorkbenchWindowCount() > 0) {
				window = PlatformUI.getWorkbench().getWorkbenchWindows()[0];
			}
			if (window == null || window.getActivePage() == null) {
				return false;
			}
			IWorkbenchPage page = window.getActivePage();
			IViewPart view = page.showView(RTable.ID, null, IWorkbenchPage.VIEW_CREATE);
			if (toFront) {
				page.bringToTop(view);
			}
			return true;
		} catch (PartInitException | RuntimeException e) {
			e.printStackTrace();
			return false;
		}
	}

	/* Selects the tab of the sheet */
	private static void select(Grid grid) {
		CTabFolder folder = RTable.getTabFolder();
		if (folder == null || folder.isDisposed()) {
			return;
		}
		for (CTabItem item : folder.getItems()) {
			if (item.getData() == grid) {
				folder.setSelection(item);
				RTable.setGrid(grid);
				return;
			}
		}
	}

	/* The actions of the sheet for the table: selection, removed rows, closed sheet */
	private void connect(TextWindow win, Grid grid) {
		grid.addListener(SWT.Selection, _ -> {
			TextPanel tp = win.getTextPanel();
			if (tp == null || win.isClosed()) {
				return;
			}
			Point[] cells = grid.getCellSelection();
			int min = Integer.MAX_VALUE, max = -1;
			for (Point p : cells) {
				min = Math.min(min, p.y);
				max = Math.max(max, p.y);
			}
			selectingFromSheet = true;
			try {
				if (max < 0) {
					tp.resetSelection();
				} else {
					tp.setSelection(min, max);
				}
			} finally {
				selectingFromSheet = false;
			}
		});
		/* Removed rows of the sheet are deleted in the table (which updates the sheet) */
		grid.setData(RTable.ROWS_REMOVED, (Consumer<int[]>) rows -> deleteRows(win, rows));
		/* The sheet closed: the table is closed ("Save measurements?"); canceled: the sheet is shown again */
		grid.setData(RTable.SHEET_CLOSED, (Runnable) () -> {
			if (sheets.get(win) == grid) {
				sheets.remove(win);
			}
			shownLines.remove(grid);
			shownHeadings.remove(grid);
			display.asyncExec(() -> {
				if (win.isClosed()) {
					return;
				}
				win.close();
				if (!win.isClosed()) {
					show(win);
				}
			});
		});
		grid.addListener(SWT.Dispose, _ -> {
			shownLines.remove(grid);
			shownHeadings.remove(grid);
		});
	}

	/* Deletes rows of the table (as Clear of the table window), the last first */
	private static void deleteRows(TextWindow win, int[] rows) {
		TextPanel tp = win.getTextPanel();
		if (tp == null || win.isClosed() || rows == null || rows.length == 0) {
			return;
		}
		int[] sorted = rows.clone();
		Arrays.sort(sorted);
		int end = sorted.length - 1;
		while (end >= 0) {
			int start = end;
			while (start > 0 && sorted[start - 1] == sorted[start] - 1) {
				start--;
			}
			if (sorted[start] >= 0 && sorted[end] < tp.getLineCount()) {
				tp.setSelection(sorted[start], sorted[end]);
				tp.clearSelection();
			}
			end = start - 1;
		}
	}

	/* Shows the title, the headings and the rows of the table in the sheet (only changed lines are set) */
	private void fill(TextWindow win, Grid grid) {
		TextPanel tp = win.getTextPanel();
		if (tp == null || grid.isDisposed()) {
			return;
		}
		String title = win.getTitle();
		CTabFolder folder = RTable.getTabFolder();
		if (folder != null && !folder.isDisposed()) {
			for (CTabItem item : folder.getItems()) {
				if (item.getData() == grid && !item.getText().equals(title)) {
					item.setText(title);
				}
			}
		}
		String headings = tp.getColumnHeadings();
		String[] heads = headings.isEmpty() ? new String[] { "" } : headings.split("\t", -1);
		int rows = tp.getLineCount();
		String[] lines = new String[rows];
		for (int i = 0; i < rows; i++) {
			try {
				lines[i] = tp.getLine(i);
			} catch (IllegalArgumentException e) {
				/* Rows deleted meanwhile (another thread): the next update shows them */
				lines = Arrays.copyOf(lines, i);
				rows = i;
				break;
			}
		}
		grid.setRedraw(false);
		try {
			boolean newHeadings = !headings.equals(shownHeadings.get(grid));
			if (newHeadings) {
				while (grid.getColumnCount() > heads.length) {
					grid.getColumn(grid.getColumnCount() - 1).dispose();
				}
				while (grid.getColumnCount() < heads.length) {
					new GridColumn(grid, SWT.NONE);
				}
				for (int j = 0; j < heads.length; j++) {
					grid.getColumn(j).setText(heads[j]);
				}
				shownLines.remove(grid); // all lines again (other columns)
				shownHeadings.put(grid, headings);
			}
			int oldRows = grid.getItemCount();
			if (oldRows > rows) {
				grid.remove(rows, oldRows - 1);
			}
			while (grid.getItemCount() < rows) {
				new GridItem(grid, SWT.NONE);
			}
			String[] shown = shownLines.get(grid);
			int columns = grid.getColumnCount();
			for (int i = 0; i < rows; i++) {
				if (shown != null && i < shown.length && lines[i].equals(shown[i])) {
					continue;
				}
				String[] cells = lines[i].split("\t", -1);
				GridItem item = grid.getItem(i);
				for (int j = 0; j < columns; j++) {
					item.setText(j, j < cells.length ? cells[j] : "");
				}
			}
			shownLines.put(grid, lines);
			if (newHeadings || (shown == null || shown.length == 0) && rows > 0) {
				fitWidths(grid, heads, lines);
			}
			/* New rows: the last row is shown (as in the table window) */
			if (rows > oldRows && rows > 0) {
				grid.showItem(grid.getItem(rows - 1));
			}
		} finally {
			grid.setRedraw(true);
		}
	}

	/* The widths of the columns: the longest text of the title and the first rows */
	private static void fitWidths(Grid grid, String[] heads, String[] lines) {
		int[] chars = new int[grid.getColumnCount()];
		for (int j = 0; j < chars.length && j < heads.length; j++) {
			chars[j] = heads[j].length();
		}
		for (int i = 0; i < Math.min(lines.length, 100); i++) {
			String[] cells = lines[i].split("\t", -1);
			for (int j = 0; j < chars.length && j < cells.length; j++) {
				chars[j] = Math.max(chars[j], cells[j].length());
			}
		}
		for (int j = 0; j < chars.length; j++) {
			grid.getColumn(j).setWidth(Math.max(50, Math.min(400, chars[j] * 9 + 24)));
		}
	}

	/* Shows the selected rows of the table in the sheet */
	private void showSelection(TextWindow win, Grid grid) {
		TextPanel tp = win.getTextPanel();
		if (tp == null) {
			return;
		}
		int start = tp.getSelectionStart(), end = tp.getSelectionEnd();
		grid.deselectAllCells();
		if (start < 0 || end < start || start >= grid.getItemCount()) {
			return;
		}
		end = Math.min(end, grid.getItemCount() - 1);
		int columns = Math.max(1, grid.getColumnCount());
		/* Large selections: only the first column */
		int selectedColumns = (long) (end - start + 1) * columns > MAX_SELECTED_CELLS ? 1 : columns;
		List<Point> cells = new ArrayList<Point>();
		for (int i = start; i <= end; i++) {
			for (int j = 0; j < selectedColumns; j++) {
				cells.add(new Point(j, i));
			}
		}
		grid.selectCells(cells.toArray(new Point[0]));
		grid.showItem(grid.getItem(start));
	}

	/* Removes the sheet of a closed table (as the close of a tab of the Table view) */
	private void removeSheet(Grid grid) {
		shownLines.remove(grid);
		shownHeadings.remove(grid);
		if (grid.isDisposed()) {
			return;
		}
		CTabFolder folder = RTable.getTabFolder();
		CTabItem tab = null;
		if (folder != null && !folder.isDisposed()) {
			for (CTabItem item : folder.getItems()) {
				if (item.getData() == grid) {
					tab = item;
					break;
				}
			}
		}
		grid.setData(RTable.SHEET_CLOSED, null);
		grid.disposeAllItems();
		if (tab != null) {
			tab.dispose();
		}
		if (!grid.isDisposed()) {
			grid.getParent().dispose();
		}
		if (folder != null && !folder.isDisposed() && RTable.getGrid() == grid) {
			RTable.setGrid(folder.getSelection() != null ? (Grid) folder.getSelection().getData() : null);
		}
	}
}

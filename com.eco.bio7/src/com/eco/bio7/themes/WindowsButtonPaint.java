/*******************************************************************************
 * Copyright (c) 2007-2026 M. Austenfeld
 *
 * This program and the accompanying materials are made available under
 * the terms of the Eclipse Public License 2.0 which is available at
 * https://www.eclipse.org/legal/epl-2.0
 *
 * Contributors:
 * Marcel Austenfeld - initial API and implementation
 *******************************************************************************/
package com.eco.bio7.themes;

import java.lang.reflect.Constructor;
import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.util.HashMap;
import java.util.Map;

import org.eclipse.swt.SWT;
import org.eclipse.swt.graphics.GC;
import org.eclipse.swt.graphics.Point;
import org.eclipse.swt.widgets.Button;
import org.eclipse.swt.widgets.Display;
import org.eclipse.swt.widgets.Event;
import org.eclipse.swt.widgets.Widget;

/**
 * The flicker free painting of the styled buttons (see {@link ThemeButtons}) on
 * Windows.
 * <p>
 * SWT calls the native painting of a button (directly on the screen) and then
 * sends the paint event: the native button is visible for a moment before the
 * styled button is painted over it. The native hover animation paints the button
 * several times, so it flickers with the mouse over it.
 * <p>
 * The window procedure of a styled button is extended: instead of the native
 * painting (WM_PAINT) only the paint event is sent, with a GC on a bitmap which is
 * then copied to the screen. A change of the text or of the enabled state is
 * painted by the native button at once, too (without WM_PAINT): the drawing is
 * switched off meanwhile. All other messages go to SWT.
 * <p>
 * The classes of SWT for Windows are used by reflection, so this compiles on all
 * OS. If they are not available (another version of SWT) the buttons are painted
 * as before. Tested with SWT 3.135.
 */
final class WindowsButtonPaint {

	private static final int WM_PAINT = 0x000F;
	private static final int WM_ERASEBKGND = 0x0014;
	private static final int WM_ENABLE = 0x000A;
	private static final int WM_SETREDRAW = 0x000B;
	private static final int WM_SETTEXT = 0x000C;
	private static final int BM_SETSTYLE = 0x00F4;
	private static final int GWL_STYLE = -16;
	private static final long WS_VISIBLE = 0x10000000L;
	private static final int GWLP_WNDPROC = -4;
	private static final int SRCCOPY = 0x00CC0020;

	/* The window procedures of SWT of the extended buttons (by the handle; only used in the UI thread) */
	private static final Map<Long, Long> PROCS = new HashMap<>();

	private static boolean initialized;
	/* The address of windowProc (0: not available) */
	private static long address;
	/* Keeps the callback (a Callback of SWT) */
	private static Object callback;
	private static Method getWindowLongPtr, setWindowLongPtr, callWindowProc, defWindowProc, invalidateRect, beginPaint, endPaint, getClientRect;
	private static Method createCompatibleDC, createCompatibleBitmap, selectObject, bitBlt, deleteObject, deleteDC, newGC;
	private static Constructor<?> newPaintStruct, newRect, newGCData;
	private static Field handle, hdc, right, bottom, dataDevice, dataZoom, dataFont, nativeZoom;

	private WindowsButtonPaint() {
	}

	/** Extends the window procedure of the button (once, only on Windows; in the UI thread). */
	static void install(Button button) {
		if (!init()) {
			return;
		}
		try {
			long hwnd = handle.getLong(button);
			long proc = (Long) getWindowLongPtr.invoke(null, hwnd, GWLP_WNDPROC);
			if (proc == address || proc == 0) {
				return;
			}
			PROCS.put(hwnd, proc);
			setWindowLongPtr.invoke(null, hwnd, GWLP_WNDPROC, address);
			button.addListener(SWT.Dispose, e -> uninstall(hwnd));
		} catch (ReflectiveOperationException | RuntimeException e) {
			/* The button is painted as before */
		}
	}

	private static void uninstall(long hwnd) {
		try {
			/* Only if no one else has extended the procedure in the meantime */
			Long proc = PROCS.get(hwnd);
			if (proc != null && (Long) getWindowLongPtr.invoke(null, hwnd, GWLP_WNDPROC) == address) {
				setWindowLongPtr.invoke(null, hwnd, GWLP_WNDPROC, proc);
				PROCS.remove(hwnd);
			}
		} catch (ReflectiveOperationException | RuntimeException e) {
			/* The procedure forwards the messages to SWT */
		}
	}

	private static boolean init() {
		if (initialized) {
			return address != 0;
		}
		initialized = true;
		if (!"win32".equals(SWT.getPlatform())) {
			return false;
		}
		try {
			ClassLoader loader = Display.class.getClassLoader();
			Class<?> os = Class.forName("org.eclipse.swt.internal.win32.OS", true, loader);
			Class<?> paintStruct = Class.forName("org.eclipse.swt.internal.win32.PAINTSTRUCT", true, loader);
			Class<?> rect = Class.forName("org.eclipse.swt.internal.win32.RECT", true, loader);
			Class<?> gcData = Class.forName("org.eclipse.swt.graphics.GCData", true, loader);
			Class<?> callbackClass = Class.forName("org.eclipse.swt.internal.Callback", true, loader);
			Class<?> l = long.class, i = int.class;
			getWindowLongPtr = os.getMethod("GetWindowLongPtr", l, i);
			setWindowLongPtr = os.getMethod("SetWindowLongPtr", l, i, l);
			callWindowProc = os.getMethod("CallWindowProc", l, l, i, l, l);
			defWindowProc = os.getMethod("DefWindowProc", l, i, l, l);
			invalidateRect = os.getMethod("InvalidateRect", l, rect, boolean.class);
			beginPaint = os.getMethod("BeginPaint", l, paintStruct);
			endPaint = os.getMethod("EndPaint", l, paintStruct);
			getClientRect = os.getMethod("GetClientRect", l, rect);
			createCompatibleDC = os.getMethod("CreateCompatibleDC", l);
			createCompatibleBitmap = os.getMethod("CreateCompatibleBitmap", l, i, i);
			selectObject = os.getMethod("SelectObject", l, l);
			bitBlt = os.getMethod("BitBlt", l, i, i, i, i, l, i, i, i);
			deleteObject = os.getMethod("DeleteObject", l);
			deleteDC = os.getMethod("DeleteDC", l);
			newGC = GC.class.getMethod("win32_new", l, gcData);
			newPaintStruct = paintStruct.getConstructor();
			newRect = rect.getConstructor();
			newGCData = gcData.getConstructor();
			handle = Button.class.getField("handle");
			hdc = paintStruct.getField("hdc");
			right = rect.getField("right");
			bottom = rect.getField("bottom");
			dataDevice = gcData.getField("device");
			dataZoom = gcData.getField("nativeZoom");
			dataFont = gcData.getField("font");
			nativeZoom = Widget.class.getField("nativeZoom");
			callback = callbackClass.getConstructor(Object.class, String.class, int.class).newInstance(WindowsButtonPaint.class, "windowProc", 4);
			address = (Long) callbackClass.getMethod("getAddress").invoke(callback);
		} catch (ReflectiveOperationException | RuntimeException | LinkageError e) {
			/* Another version of SWT */
			address = 0;
		}
		return address != 0;
	}

	/* The window procedure of the styled buttons (called by Windows) */
	@SuppressWarnings("unused")
	private static long windowProc(long hwnd, long msg, long wParam, long lParam) {
		try {
			int message = (int) msg;
			if (message == WM_PAINT || message == WM_ERASEBKGND) {
				Display display = Display.getCurrent();
				Widget widget = display == null ? null : display.findWidget(hwnd);
				/* Not with the native buttons (e.g., after a change of the theme) */
				if (widget instanceof Button button && ThemeButtons.styled(button)) {
					if (message == WM_ERASEBKGND) {
						/* The painting fills the whole button */
						return 1;
					}
					paint(button, hwnd);
					return 0;
				}
			}
			Long proc = PROCS.get(hwnd);
			if (proc != null && (message == WM_ENABLE || message == WM_SETTEXT || message == BM_SETSTYLE)) {
				Display display = Display.getCurrent();
				if (display != null && ThemeButtons.styled(display.findWidget(hwnd)) && ((Long) getWindowLongPtr.invoke(null, hwnd, GWL_STYLE) & WS_VISIBLE) != 0) {
					return withoutDrawing(proc, hwnd, message, wParam, lParam);
				}
			}
			return proc == null ? 0 : (Long) callWindowProc.invoke(null, proc, hwnd, message, wParam, lParam);
		} catch (Throwable e) {
			/* No exception into the native code */
			e.printStackTrace();
			return 0;
		}
	}

	/* The message without the direct drawing of the native button (a paint event follows) */
	private static long withoutDrawing(long proc, long hwnd, int message, long wParam, long lParam) throws ReflectiveOperationException {
		defWindowProc.invoke(null, hwnd, WM_SETREDRAW, 0L, 0L);
		try {
			return (Long) callWindowProc.invoke(null, proc, hwnd, message, wParam, lParam);
		} finally {
			defWindowProc.invoke(null, hwnd, WM_SETREDRAW, 1L, 0L);
			invalidateRect.invoke(null, hwnd, null, false);
		}
	}

	/* Sends the paint event with a GC on a bitmap and copies the bitmap to the screen */
	private static void paint(Button button, long hwnd) throws ReflectiveOperationException {
		Object ps = newPaintStruct.newInstance();
		/* BeginPaint validates the button, also if the painting fails */
		beginPaint.invoke(null, hwnd, ps);
		long dc = 0, bitmap = 0, oldBitmap = 0;
		try {
			Object rect = newRect.newInstance();
			getClientRect.invoke(null, hwnd, rect);
			int width = right.getInt(rect), height = bottom.getInt(rect);
			long screen = hdc.getLong(ps);
			if (screen == 0 || width <= 0 || height <= 0) {
				return;
			}
			dc = (Long) createCompatibleDC.invoke(null, screen);
			bitmap = (Long) createCompatibleBitmap.invoke(null, screen, width, height);
			oldBitmap = (Long) selectObject.invoke(null, dc, bitmap);
			Object data = newGCData.newInstance();
			dataDevice.set(data, button.getDisplay());
			dataZoom.setInt(data, nativeZoom.getInt(button));
			dataFont.set(data, button.getFont());
			GC gc = (GC) newGC.invoke(null, dc, data);
			try {
				Event event = new Event();
				event.gc = gc;
				Point size = button.getSize();
				event.setBounds(new org.eclipse.swt.graphics.Rectangle(0, 0, size.x, size.y));
				/* Also the filters of the display: ThemeButtons paints the button */
				button.notifyListeners(SWT.Paint, event);
				event.gc = null;
			} finally {
				gc.dispose();
			}
			bitBlt.invoke(null, screen, 0, 0, width, height, dc, 0, 0, SRCCOPY);
		} finally {
			if (oldBitmap != 0) {
				selectObject.invoke(null, dc, oldBitmap);
			}
			if (bitmap != 0) {
				deleteObject.invoke(null, bitmap);
			}
			if (dc != 0) {
				deleteDC.invoke(null, dc);
			}
			endPaint.invoke(null, hwnd, ps);
		}
	}
}

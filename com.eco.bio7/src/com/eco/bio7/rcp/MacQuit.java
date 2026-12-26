package com.eco.bio7.rcp;

import org.eclipse.swt.SWT;
import org.eclipse.swt.widgets.Display;
import org.eclipse.swt.widgets.Shell;

/**
 * macOS: no crash when Bio7 quits (Quit of the application menu, Cmd+Q, Quit
 * of the Dock, logout or shutdown).
 *
 * SWT disposes the display inside the native event (Display.close() of the
 * Quit command, applicationShouldTerminate of the Dock and of a logout). After
 * a change of the perspective, the window of the hidden shell of the parts of
 * the other perspectives ("limbo") is still in the autorelease pool of this
 * event: it is released once more when the pool is drained after the dispose,
 * and the JVM crashes in objc_release.
 *
 * Before the display is disposed, the native windows of the remaining shells
 * get one more reference. The late release of the autorelease pool then finds
 * a living window (the process ends afterwards). The quit itself is unchanged:
 * macOS still gets "terminate now", e.g., a logout is not cancelled.
 */
final class MacQuit {

	private static boolean retained;

	private MacQuit() {
	}

	static void install(Display display) {
		/* A listener runs after the listener of the workbench, which may cancel the quit */
		display.addListener(SWT.Close, event -> {
			if (!event.doit || event.widget != null || retained) {
				return;
			}
			retained = true;
			for (Shell shell : display.getShells()) {
				retainWindow(shell);
			}
		});
	}

	/*
	 * [shell.view.window() retain] with reflection: the classes of SWT for macOS
	 * are not available when Bio7 is compiled for other systems
	 */
	private static void retainWindow(Shell shell) {
		try {
			Object view = org.eclipse.swt.widgets.Control.class.getField("view").get(shell);
			if (view == null) {
				return;
			}
			Object window = view.getClass().getMethod("window").invoke(view);
			if (window != null) {
				window.getClass().getMethod("retain").invoke(window);
			}
		} catch (ReflectiveOperationException | RuntimeException e) {
			/* SWT internals changed: quit as before */
		}
	}
}

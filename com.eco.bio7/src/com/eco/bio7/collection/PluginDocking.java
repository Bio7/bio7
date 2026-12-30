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
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;

import org.eclipse.jface.action.Action;
import org.eclipse.jface.action.IToolBarManager;
import org.eclipse.jface.preference.IPreferenceStore;
import org.eclipse.swt.SWT;
import org.eclipse.swt.graphics.Point;
import org.eclipse.swt.graphics.Rectangle;
import org.eclipse.swt.widgets.Composite;
import org.eclipse.swt.widgets.Control;
import org.eclipse.swt.widgets.Display;
import org.eclipse.swt.widgets.Event;
import org.eclipse.swt.widgets.Layout;
import org.eclipse.swt.widgets.Listener;
import org.eclipse.swt.widgets.Shell;
import org.eclipse.ui.IEditorReference;
import org.eclipse.ui.IPartListener2;
import org.eclipse.ui.IWorkbenchPage;
import org.eclipse.ui.IWorkbenchPartReference;
import org.eclipse.ui.PlatformUI;

import com.eco.bio7.Bio7Plugin;

import ij.Executer;

/**
 * Docks the windows of SWTImageJ plugins into Bio7 custom views, without changes
 * to the plugins. Docked are the LLM Assistant (recognized by the title of its
 * chat window) and every plugin window which marks itself with
 * {@code shell.setData("swtimagej.dockable", "<name of the view>")} (optionally
 * {@code "swtimagej.dockable.command"}: the menu command which opens the window).
 * In a view the SVG icons of the tool bars get the icon color of the theme
 * (Preferences: icon colors) if the window names their main color
 * ({@code "swtimagej.icon.accent"}, e.g. "#4a90d9", several separated by commas) and the tool items have
 * their SVG text as data {@code "swtimagej.icon.svg"}.
 * The preferences (Preferences ImageJ > Plugin Windows) decide for each plugin
 * whether its window is shown in a view or as a window.
 * <p>
 * When the shell of a plugin is opened (it is transparent until then), its
 * controls are moved into a custom view and the (empty) shell is hidden. The
 * plugin still uses the hidden shell, e.g., for its dialogs, which are centered
 * on the view. Closing the view closes the plugin window. The tool bar of the
 * view can open the plugin again as a window.
 */
public final class PluginDocking {

	/** The data key of a dockable plugin window: the name of the view. */
	public static final String DOCKABLE = "swtimagej.dockable";
	/** The data key of the menu command which opens the window (it shows the view again). */
	public static final String DOCKABLE_COMMAND = "swtimagej.dockable.command";
	/**
	 * The data key (Boolean.TRUE) of a window which is closed with the view: the
	 * controls go back into the shell, then the shell is closed (its ShellListener
	 * saves the settings and stops the threads of the plugin).
	 */
	public static final String DOCKABLE_CLOSE = "swtimagej.dockable.close";

	/*
	 * The windows of ImageJ (Image > Adjust) with an option in the ImageJ
	 * preferences of Bio7 (store of com.eco.bio7.image, default: a window) instead
	 * of Preferences ImageJ > Plugin Windows.
	 */
	private static final java.util.Map<String, String> IMAGEJ_WINDOWS = java.util.Map.of(
			"Brightness/Contrast", "BRIGHTNESS_CONTRAST_AS_VIEW",
			"Window/Level", "WINDOW_LEVEL_AS_VIEW",
			"Color Balance", "COLOR_BALANCE_AS_VIEW",
			"Threshold", "THRESHOLD_AS_VIEW",
			"Color Threshold", "COLOR_THRESHOLD_AS_VIEW");

	/** The name of the LLM Assistant (the view and the preference). */
	public static final String LLM_ASSISTANT = "LLM Assistant";

	/* The preferences: "PLUGIN_WINDOW_VIEW_" + name (true: in a view), the names of the plugins seen */
	private static final String PREF_VIEW = "PLUGIN_WINDOW_VIEW_";
	private static final String PREF_KNOWN = "PLUGIN_WINDOWS_KNOWN";

	/* The title of the chat shell of the plugin is "LLM Assistant <version> - SWTImageJ" (not the dialogs "LLM Assistant - ...")! */
	private static final String LLM_TITLE_START = "LLM Assistant ";
	private static final String LLM_TITLE_END = " - SWTImageJ";
	private static final String LLM_COMMAND = "Chat...";

	private static final String DOCKED = "com.eco.bio7.plugin.docked";
	private static final String UNDOCKED = "com.eco.bio7.plugin.undocked";

	/* The icons of the tool items: their SVG text, the main color of the window, the original image */
	private static final String ICON_SVG = "swtimagej.icon.svg";
	private static final String ICON_ACCENT = "swtimagej.icon.accent";
	private static final String ICON_ORIGINAL = "com.eco.bio7.plugin.icon.original";

	private static boolean installed;

	/* The docked plugin windows (UI thread) and their commands (read by the command listener) */
	private static final List<Docked> docked = new ArrayList<Docked>();
	private static final Set<String> commands = java.util.concurrent.ConcurrentHashMap.newKeySet();

	/* A docked window: the hidden shell of the plugin and the composite of the view */
	private static final class Docked {
		final String name;
		final String command;
		final boolean llm;
		/* Closed with the view (see DOCKABLE_CLOSE) */
		boolean close;
		/* The composite of the moved controls: the view or (DOCKABLE_CLOSE) a scrolled composite in it */
		Composite holder;
		Shell shell;
		Composite content;
		Listener closePlugin;

		Docked(String name, String command, boolean llm) {
			this.name = name;
			this.command = command;
			this.llm = llm;
		}
	}

	private PluginDocking() {
	}

	/** Installs the docking (in the UI thread, once). */
	public static void install(Display display) {
		if (installed) {
			return;
		}
		installed = true;
		/*
		 * Show is sent before the shell of the plugin is displayed. The controls are
		 * moved into the view at once (before the shell is displayed, also on slow
		 * machines), the shell is transparent and (where the transparency is not
		 * supported, e.g., X11 without a compositor) outside of the screens. The empty
		 * shell is hidden later (it cannot be hidden while it is shown)!
		 */
		display.addFilter(SWT.Show, com.eco.bio7.util.SafeEvents.guard("PluginDocking", e -> {
			if (!(e.widget instanceof Shell)) {
				return;
			}
			Shell s = (Shell) e.widget;
			if (s.isDisposed() || s.getParent() != null || s.getData(DOCKED) != null || s.getData(UNDOCKED) != null) {
				return;
			}
			Docked d = dockable(s);
			if (d == null) {
				return;
			}
			remember(d.name);
			if (!isShownInView(d.name)) {
				s.setData(UNDOCKED, Boolean.TRUE);
				return;
			}
			s.setData(DOCKED, Boolean.TRUE);
			s.setAlpha(0);
			Composite parent = moveControls(s, d);
			if (parent != null) {
				if (!"cocoa".equals(SWT.getPlatform())) {
					/* macOS moves windows back onto the screen (the transparency works there) */
					Rectangle screens = display.getBounds();
					s.setBounds(screens.x + screens.width + 500, screens.y + screens.height + 500, 1, 1);
				}
				display.asyncExec(() -> dock(s, parent, d));
			}
		}));
		/* The command of an open (docked) plugin window shows its view! */
		try {
			Executer.addCommandListener(command -> {
				if (command == null || !commands.contains(command)) {
					return command;
				}
				display.asyncExec(() -> {
					for (Docked d : new ArrayList<Docked>(docked)) {
						if (command.equals(d.command) && d.shell != null && !d.shell.isDisposed()) {
							showView(d);
						}
					}
				});
				return command;
			});
		} catch (RuntimeException | LinkageError e) {
			/* Without ImageJ the view is not shown again by the command! */
		}
	}

	/* The docking of the shell, or null if it is not the window of a dockable plugin */
	private static Docked dockable(Shell s) {
		Object name = s.getData(DOCKABLE);
		if (name instanceof String && !((String) name).isBlank()) {
			Object command = s.getData(DOCKABLE_COMMAND);
			Docked d = new Docked((String) name, command instanceof String ? (String) command : null, false);
			d.close = Boolean.TRUE.equals(s.getData(DOCKABLE_CLOSE));
			return d;
		}
		String title = s.getText();
		if (title.startsWith(LLM_TITLE_START) && title.endsWith(LLM_TITLE_END)) {
			return new Docked(LLM_ASSISTANT, LLM_COMMAND, true);
		}
		return null;
	}

	/* ---------------------------------------------------------------- preferences */

	private static IPreferenceStore store() {
		return Bio7Plugin.getDefault().getPreferenceStore();
	}

	/** True if the window of the plugin is shown in a view (the default), false: as a window. */
	public static boolean isShownInView(String name) {
		String imagejKey = IMAGEJ_WINDOWS.get(name);
		if (imagejKey != null) {
			return imageStore() != null && imageStore().getBoolean(imagejKey);
		}
		String key = PREF_VIEW + name;
		IPreferenceStore store = store();
		store.setDefault(key, true);
		return store.getBoolean(key);
	}

	/** Shows the window of the plugin in a view (true) or as a window (from the next opening). */
	public static void setShownInView(String name, boolean view) {
		String imagejKey = IMAGEJ_WINDOWS.get(name);
		if (imagejKey != null) {
			if (imageStore() != null) {
				imageStore().setValue(imagejKey, view);
			}
			return;
		}
		/*
		 * The default (in a view) is registered: the store removes a value which equals
		 * the default, without it false (the default of a boolean) was never stored!
		 */
		String key = PREF_VIEW + name;
		store().setDefault(key, true);
		store().setValue(key, view);
	}

	/* The preferences of com.eco.bio7.image (the options of the ImageJ windows) or null */
	private static IPreferenceStore imageStore() {
		try {
			return com.eco.bio7.image.ui.Activator.getDefault().getPreferenceStore();
		} catch (RuntimeException | LinkageError e) {
			return null;
		}
	}

	/** The plugins with a dockable window which have been opened (the LLM Assistant always). */
	public static List<String> knownPlugins() {
		Set<String> names = new LinkedHashSet<String>();
		names.add(LLM_ASSISTANT);
		for (String n : store().getString(PREF_KNOWN).split("\n")) {
			if (!n.isBlank()) {
				names.add(n);
			}
		}
		return new ArrayList<String>(names);
	}

	private static void remember(String name) {
		/* The ImageJ windows have their options in the ImageJ preferences */
		if (IMAGEJ_WINDOWS.containsKey(name)) {
			return;
		}
		List<String> names = knownPlugins();
		if (!names.contains(name)) {
			names.add(name);
			names.remove(LLM_ASSISTANT);
			store().setValue(PREF_KNOWN, String.join("\n", names));
		}
	}

	/* ---------------------------------------------------------------- docking */

	/*
	 * Moves the controls of the shell into a custom view (in the Show event of the
	 * shell, before it is displayed). Returns the composite of the view or null if
	 * the plugin stays a window!
	 */
	private static Composite moveControls(Shell s, Docked d) {
		Control[] children = s.getChildren();
		/* One view for each plugin (a second window of the plugin stays a window) */
		boolean movable = true;
		for (Docked other : docked) {
			movable &= !other.name.equals(d.name);
		}
		for (Control c : children) {
			/* The platform cannot move the controls, the plugin stays a window! */
			movable &= c.isReparentable();
		}
		Composite parent = movable ? new CustomView().getComposite(d.name, s.getImage()) : null;
		if (parent == null) {
			s.setData(UNDOCKED, Boolean.TRUE);
			s.setData(DOCKED, null);
			s.setAlpha(255);
			return null;
		}
		Layout layout = s.getLayout();
		Composite holder = parent;
		org.eclipse.swt.custom.ScrolledComposite scrolled = null;
		if (d.close) {
			/* A dialog of ImageJ: scrolled in a small view (not squeezed below its own size) */
			parent.setLayout(new org.eclipse.swt.layout.FillLayout());
			scrolled = new org.eclipse.swt.custom.ScrolledComposite(parent, SWT.H_SCROLL | SWT.V_SCROLL);
			scrolled.setExpandHorizontal(true);
			scrolled.setExpandVertical(true);
			holder = new Composite(scrolled, SWT.NONE);
			scrolled.setContent(holder);
		}
		holder.setLayout(layout);
		s.setLayout(null);
		for (Control c : children) {
			c.setParent(holder);
		}
		if (scrolled != null) {
			scrolled.setMinSize(holder.computeSize(SWT.DEFAULT, SWT.DEFAULT));
		}
		d.holder = holder;
		parent.layout(true, true);
		return parent;
	}

	/* Hides the empty shell and connects the view with the shell of the plugin! */
	private static void dock(Shell s, Composite parent, Docked d) {
		if (s.isDisposed() || parent.isDisposed()) {
			return;
		}
		Control[] children = d.holder.getChildren();
		s.setVisible(false);
		d.shell = s;
		d.content = parent;
		docked.add(d);
		if (d.command != null) {
			commands.add(d.command);
		}

		Listener sync = e -> syncBounds(d);
		parent.addListener(SWT.Resize, sync);
		parent.addListener(SWT.Move, sync);
		syncBounds(d);
		if (d.llm) {
			addEditorListeners(parent, d);
		}
		/* Closing the view closes the plugin window! */
		d.closePlugin = e -> {
			Shell shell = d.shell;
			forget(d);
			if (shell == null || shell.isDisposed()) {
				return;
			}
			if (!d.close) {
				shell.dispose();
				return;
			}
			/*
			 * The Dispose event comes before the controls are disposed: they go back into
			 * the shell, which is closed after the workbench has removed the view (its
			 * ShellListener reads the controls, e.g., to save the settings)!
			 */
			Composite holder = d.holder != null && !d.holder.isDisposed() ? d.holder : parent;
			shell.setLayout(holder.getLayout());
			for (Control c : holder.getChildren()) {
				c.setParent(shell);
			}
			shell.getDisplay().asyncExec(() -> {
				if (!shell.isDisposed()) {
					shell.close();
					if (!shell.isDisposed()) {
						shell.dispose();
					}
				}
			});
		};
		parent.addListener(SWT.Dispose, d.closePlugin);
		/* The window is closed by the plugin (shell disposed)! */
		s.addListener(SWT.Dispose, e -> {
			if (d.content == parent) {
				forget(d);
				parent.removeListener(SWT.Dispose, d.closePlugin);
				if (!parent.isDisposed()) {
					closeView(parent);
				}
			}
		});
		addUndockAction(parent, d);
		themeIcons(s, parent);
		/* The first control which takes it gets the focus (e.g. the input field of the assistant)! */
		for (Control c : children) {
			if (c.setFocus()) {
				break;
			}
		}
	}

	/*
	 * The SVG icons of the tool bars with the icon color of the theme (only in the
	 * view, see restoreIcons()): the main color of the plugin (and its shades) is
	 * replaced by the icon color, white details by the detail color.
	 */
	private static void themeIcons(Shell s, Composite parent) {
		Object accent = s.getData(ICON_ACCENT);
		if (!(accent instanceof String hex) || !com.eco.bio7.util.IconColors.isActive()) {
			return;
		}
		String[] colors = hex.split(",");
		org.eclipse.swt.graphics.RGB[] base = new org.eclipse.swt.graphics.RGB[colors.length];
		try {
			for (int i = 0; i < colors.length; i++) {
				int v = Integer.parseInt(colors[i].trim().replace("#", ""), 16);
				base[i] = new org.eclipse.swt.graphics.RGB(v >> 16 & 255, v >> 8 & 255, v & 255);
			}
		} catch (NumberFormatException e) {
			return;
		}
		org.eclipse.swt.graphics.RGB color = com.eco.bio7.util.IconColors.getColor();
		org.eclipse.swt.graphics.RGB detail = com.eco.bio7.util.IconColors.getDetailColor();
		for (org.eclipse.swt.widgets.ToolItem item : toolItems(parent)) {
			if (!(item.getData(ICON_SVG) instanceof String svg) || item.getData(ICON_ORIGINAL) != null) {
				continue;
			}
			try {
				String recolored = com.eco.bio7.util.IconColors.recolor(svg, base, color, detail);
				org.eclipse.swt.graphics.Image image = new org.eclipse.swt.graphics.Image(item.getDisplay(),
						new java.io.ByteArrayInputStream(recolored.getBytes(java.nio.charset.StandardCharsets.UTF_8)));
				item.setData(ICON_ORIGINAL, item.getImage());
				item.setImage(image);
				item.addListener(SWT.Dispose, e -> image.dispose());
			} catch (RuntimeException e) {
				/* The original icon */
			}
		}
	}

	/* The original icons again (the window of the plugin)! */
	private static void restoreIcons(Composite parent) {
		for (org.eclipse.swt.widgets.ToolItem item : toolItems(parent)) {
			if (item.getData(ICON_ORIGINAL) instanceof org.eclipse.swt.graphics.Image original && !original.isDisposed()) {
				org.eclipse.swt.graphics.Image themed = item.getImage();
				item.setImage(original);
				item.setData(ICON_ORIGINAL, null);
				if (themed != null && themed != original) {
					themed.dispose();
				}
			}
		}
	}

	/* The tool items in the controls of the composite */
	private static List<org.eclipse.swt.widgets.ToolItem> toolItems(Composite parent) {
		List<org.eclipse.swt.widgets.ToolItem> items = new ArrayList<org.eclipse.swt.widgets.ToolItem>();
		java.util.ArrayDeque<Control> todo = new java.util.ArrayDeque<Control>(java.util.Arrays.asList(parent.getChildren()));
		while (!todo.isEmpty()) {
			Control c = todo.pop();
			if (c instanceof org.eclipse.swt.widgets.ToolBar bar) {
				items.addAll(java.util.Arrays.asList(bar.getItems()));
			}
			if (c instanceof Composite comp) {
				todo.addAll(java.util.Arrays.asList(comp.getChildren()));
			}
		}
		return items;
	}

	private static void forget(Docked d) {
		d.shell = null;
		d.content = null;
		docked.remove(d);
	}

	/*
	 * The LLM Assistant updates its editor list (and the "Auto" target) when its
	 * shell is activated, but the hidden shell is never activated. The shell is
	 * notified when the view gets the focus and when editors are opened, closed or
	 * activated in the workbench!
	 */
	private static void addEditorListeners(Composite parent, Docked d) {
		parent.addListener(SWT.Activate, com.eco.bio7.util.SafeEvents.guard("PluginDocking activation", e -> notifyActivated(d)));
		IWorkbenchPage page = viewPage(parent);
		if (page == null) {
			return;
		}
		IPartListener2 editorListener = new IPartListener2() {
			@Override
			public void partActivated(IWorkbenchPartReference ref) {
				notifyActivated(d);
			}

			@Override
			public void partOpened(IWorkbenchPartReference ref) {
				if (ref instanceof IEditorReference) {
					notifyActivated(d);
				}
			}

			@Override
			public void partClosed(IWorkbenchPartReference ref) {
				if (ref instanceof IEditorReference) {
					notifyActivated(d);
				}
			}

			@Override
			public void partInputChanged(IWorkbenchPartReference ref) {
				if (ref instanceof IEditorReference) {
					notifyActivated(d);
				}
			}
		};
		page.addPartListener(editorListener);
		parent.addListener(SWT.Dispose, e -> page.removePartListener(editorListener));
	}

	/* Lets the plugin refresh its editor list (later, so that the workbench has finished the part change)! */
	private static void notifyActivated(Docked d) {
		Shell s = d.shell;
		if (s == null || s.isDisposed()) {
			return;
		}
		s.getDisplay().asyncExec(() -> {
			if (!s.isDisposed() && s == d.shell) {
				/*
				 * Only the Activate listeners of the shell are called. notifyListeners would
				 * also run the Activate filters of the display: the workbench would then take
				 * the hidden shell as the active (dialog) shell and disable the key bindings
				 * of the editors!
				 */
				Event event = new Event();
				event.type = SWT.Activate;
				event.display = s.getDisplay();
				event.widget = s;
				event.time = (int) System.currentTimeMillis();
				for (Listener listener : s.getListeners(SWT.Activate)) {
					listener.handleEvent(event);
				}
			}
		});
	}

	private static IWorkbenchPage viewPage(Composite parent) {
		Object view = parent.getData(CustomViewFullscreen.VIEW_KEY);
		return view instanceof CustomView ? ((CustomView) view).getSite().getPage() : null;
	}

	/* The hidden shell has the bounds of the view, so that dialogs of the plugin are centered on the view! */
	private static void syncBounds(Docked d) {
		Shell shell = d.shell;
		Composite content = d.content;
		if (shell == null || shell.isDisposed() || content == null || content.isDisposed()) {
			return;
		}
		Rectangle r = content.getClientArea();
		Point p = content.toDisplay(r.x, r.y);
		shell.setBounds(p.x, p.y, Math.max(1, r.width), Math.max(1, r.height));
	}

	/* A tool bar action of the view which opens the plugin again as a window! */
	private static void addUndockAction(Composite parent, Docked d) {
		Object view = parent.getData(CustomViewFullscreen.VIEW_KEY);
		if (!(view instanceof CustomView)) {
			return;
		}
		CustomView customView = (CustomView) view;
		IToolBarManager tbm = customView.getViewSite().getActionBars().getToolBarManager();
		Action undock = new Action("Open as Window") {
			@Override
			public void run() {
				undock(parent, d);
			}
		};
		undock.setToolTipText("Open " + d.name + " in a separate window ("
				+ (IMAGEJ_WINDOWS.containsKey(d.name) ? "Preferences ImageJ" : "Preferences ImageJ > Plugin Windows") + ": always as a window)");
		undock.setImageDescriptor(Bio7Plugin.getImageDescriptor("/icons/views/openwindow.svg"));
		tbm.add(undock);
		customView.getViewSite().getActionBars().updateActionBars();
	}

	/* Moves the controls back into the shell of the plugin and closes the view! */
	private static void undock(Composite parent, Docked d) {
		Shell s = d.shell;
		if (s == null || s.isDisposed() || parent.isDisposed()) {
			return;
		}
		parent.removeListener(SWT.Dispose, d.closePlugin);
		forget(d);
		s.setData(UNDOCKED, Boolean.TRUE);
		s.setData(DOCKED, null);
		restoreIcons(parent);
		Composite holder = d.holder != null && !d.holder.isDisposed() ? d.holder : parent;
		s.setLayout(holder.getLayout());
		for (Control c : holder.getChildren()) {
			c.setParent(s);
		}
		if (d.close) {
			/* A dialog of ImageJ: its own size */
			s.layout(true, true);
			s.pack();
		} else {
			Rectangle b = s.getBounds();
			s.setBounds(b.x, b.y, Math.max(b.width, 500), Math.max(b.height, 400));
			s.layout(true, true);
		}
		s.setAlpha(255);
		s.setVisible(true);
		s.forceActive();
		closeView(parent);
	}

	/* Brings the view of the docked plugin to front! */
	private static void showView(Docked d) {
		Composite content = d.content;
		if (content == null || content.isDisposed()) {
			return;
		}
		Object view = content.getData(CustomViewFullscreen.VIEW_KEY);
		if (view instanceof CustomView) {
			IWorkbenchPage page = ((CustomView) view).getSite().getPage();
			page.activate((CustomView) view);
		}
	}

	private static void closeView(Composite parent) {
		Object view = parent.getData(CustomViewFullscreen.VIEW_KEY);
		if (view instanceof CustomView && PlatformUI.isWorkbenchRunning()) {
			CustomView customView = (CustomView) view;
			IWorkbenchPage page = customView.getSite().getPage();
			if (page != null) {
				page.hideView(customView);
			}
		}
	}
}

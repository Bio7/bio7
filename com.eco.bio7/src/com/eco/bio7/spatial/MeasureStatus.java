package com.eco.bio7.spatial;

import org.eclipse.core.runtime.IProgressMonitor;
import org.eclipse.core.runtime.ProgressMonitorWrapper;
import org.eclipse.jface.action.IStatusLineManager;
import org.eclipse.jface.action.StatusLineContributionItem;
import org.eclipse.swt.widgets.Display;
import org.eclipse.ui.PlatformUI;

/**
 * The progress of a measurement of the 3D view (Measure tab) as text in the
 * status bar of the workbench window: the job, its current step and the
 * percentage, e.g. "Measure Region: Measuring the region at level 0: block
 * 120/8192 (14%)". The progress area of Eclipse shows only the name of the job
 * and the percentage; the field is hidden if no measurement runs.
 */
public final class MeasureStatus {

	/* The width of the field (characters) */
	private static final int WIDTH = 64;

	private static StatusLineContributionItem item;
	private static IStatusLineManager manager;

	/* The text to show (null: hidden) and whether its update is already scheduled in the UI thread */
	private static final Object lock = new Object();
	private static String pending;
	private static boolean scheduled;

	private MeasureStatus() {
	}

	/** Adds the (hidden) field to the status line of the workbench window. */
	public static void install(IStatusLineManager statusLine) {
		if (item != null) {
			return;
		}
		manager = statusLine;
		item = new StatusLineContributionItem("com.eco.bio7.measureStatus", WIDTH);
		item.setVisible(false);
		statusLine.add(item);
	}

	/**
	 * Returns a monitor which forwards to the monitor of a job and shows its
	 * progress in the status bar (removed by done()).
	 *
	 * @param name    the name of the job
	 * @param monitor the monitor of the job
	 */
	public static IProgressMonitor wrap(String name, IProgressMonitor monitor) {
		return new Monitor(name, monitor);
	}

	/* Shows the text (any thread, null hides the field); the updates are combined in the UI thread */
	private static void show(String text) {
		Display display;
		try {
			if (item == null || !PlatformUI.isWorkbenchRunning()) {
				return;
			}
			display = PlatformUI.getWorkbench().getDisplay();
		} catch (RuntimeException e) {
			return;
		}
		synchronized (lock) {
			pending = text;
			if (scheduled) {
				return;
			}
			scheduled = true;
		}
		display.asyncExec(() -> {
			String t;
			synchronized (lock) {
				t = pending;
				scheduled = false;
			}
			try {
				if (t == null) {
					item.setText("");
					item.setVisible(false);
				} else {
					item.setText(t);
					item.setVisible(true);
				}
				manager.update(true);
			} catch (RuntimeException e) {
				/* The workbench is closing */
			}
		});
	}

	/* The monitor of a job: its task, step and work are shown in the status bar */
	private static final class Monitor extends ProgressMonitorWrapper {

		private final String name;
		private String task = "";
		private String step = "";
		private double total;
		private double worked;
		private String shown;
		private boolean done;

		Monitor(String name, IProgressMonitor monitor) {
			super(monitor);
			this.name = name;
		}

		@Override
		public void beginTask(String taskName, int totalWork) {
			super.beginTask(taskName, totalWork);
			synchronized (this) {
				task = taskName == null ? "" : taskName;
				total = totalWork;
				worked = 0;
			}
			update();
		}

		@Override
		public void setTaskName(String taskName) {
			super.setTaskName(taskName);
			synchronized (this) {
				task = taskName == null ? "" : taskName;
			}
			update();
		}

		@Override
		public void subTask(String subTask) {
			super.subTask(subTask);
			synchronized (this) {
				step = subTask == null ? "" : subTask;
			}
			update();
		}

		@Override
		public void worked(int work) {
			super.worked(work);
			addWork(work);
		}

		@Override
		public void internalWorked(double work) {
			super.internalWorked(work);
			addWork(work);
		}

		@Override
		public void done() {
			super.done();
			synchronized (this) {
				if (done) {
					return;
				}
				done = true;
				shown = null;
			}
			show(null);
		}

		private void addWork(double work) {
			synchronized (this) {
				worked += work;
			}
			update();
		}

		/* Shows the text if it has changed (e.g. a new step or another percentage) */
		private void update() {
			String text;
			synchronized (this) {
				if (done) {
					return;
				}
				String s = step.isEmpty() ? task : step;
				text = s.isEmpty() ? name : name + ": " + s;
				if (total > 0) {
					text += " (" + (int) Math.min(100, Math.round(100 * worked / total)) + "%)";
				}
				if (text.equals(shown)) {
					return;
				}
				shown = text;
			}
			show(text);
		}
	}
}

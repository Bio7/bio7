/*******************************************************************************
 * Copyright (c) 2007-2025 M. Austenfeld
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

package com.eco.bio7.rbridge;

import java.io.BufferedWriter;
import java.io.File;
import java.io.FilenameFilter;
import java.io.IOException;
import java.io.OutputStream;
import java.io.OutputStreamWriter;
import java.util.Arrays;

import javax.swing.JPanel;

import org.apache.commons.io.FileUtils;
import org.apache.commons.io.comparator.NameFileComparator;
import org.eclipse.core.runtime.IProgressMonitor;
import org.eclipse.core.runtime.IStatus;
import org.eclipse.core.runtime.Status;
import org.eclipse.core.runtime.jobs.IJobChangeEvent;
import org.eclipse.core.runtime.jobs.Job;
import org.eclipse.core.runtime.jobs.JobChangeAdapter;
import org.eclipse.jface.preference.IPreferenceStore;
import org.eclipse.swt.SWT;
import org.eclipse.swt.program.Program;
import org.eclipse.swt.widgets.Display;
import org.eclipse.swt.widgets.MessageBox;
import org.eclipse.swt.widgets.Shell;
import org.eclipse.ui.PlatformUI;
import com.eco.bio7.rbridge.backend.Backends;
import com.eco.bio7.rbridge.backend.RBackend;
import com.eco.bio7.Bio7Plugin;
import com.eco.bio7.batch.Bio7Dialog;
import com.eco.bio7.batch.FileRoot;
import com.eco.bio7.collection.BrowserUtil;
import com.eco.bio7.collection.Work;
import com.eco.bio7.console.Console;
import com.eco.bio7.console.ConsolePageParticipant;
import com.eco.bio7.image.ui.CanvasView;
import com.eco.bio7.preferences.PreferenceConstants;
import com.eco.bio7.rbridge.views.RShellView;
import com.eco.bio7.rcp.ApplicationWorkbenchWindowAdvisor;
import com.eco.bio7.rcp.StartBio7Utils;
import com.eco.bio7.reditors.REditor;
import com.eco.bio7.util.Util;
import com.eco.bio7.worldwind.WorldWindView;

import ij.IJ;
import ij.ImagePlus;
import ij.ImageStack;
import ij.plugin.FolderOpener;
import com.eco.bio7.rffm.RValue;
import com.eco.bio7.rffm.RException;
import com.eco.bio7.rffm.RTypeException;

/**
 * This class provides methods for the communication with the R
 * application.
 * 
 * @author Bio7
 * 
 */
public class RTools {

	/**
	 * The options of the source command (preferences: R > Options for the source
	 * command) with T and F written as TRUE and FALSE: T and F are variables in R,
	 * a script which assigns them (e.g., F <- fft(x)) would break the next
	 * source(..., echo = F).
	 *
	 * @return the options, e.g., "echo=FALSE"
	 */
	public static String sourceOptions() {
		String options = Bio7Plugin.getDefault().getPreferenceStore().getString("R_SOURCE_OPTIONS");
		if (options == null) {
			return "echo=FALSE";
		}
		return options.replaceAll("(=\\s*)T\\b", "$1TRUE").replaceAll("(=\\s*)F\\b", "$1FALSE");
	}

	private static String rout; // The output to the console

	private static boolean Rrunning = false;

	private static boolean isconnecting = false;

	private static String[] selections = null;

	/**
	 * Evaluates an R expression without running in a job. This method can be used
	 * to evaluate R scripts from e.g. Groovy (running already in a job). R plots a
	 * possible, too.
	 * 
	 * @param expression a R expression.
	 */
	public static void evaluateExt(String expression) {
		if (RTools.isAlive()) {
			if (RState.isBusy() == false) {
				RState.setBusy(true);
				try {
					RBridge.getBackend().eval(expression);

					int countDev = RTools.getDisplayNumber();
					if (countDev > 0) {
						RTools.closeAndDisplay();
					}

				} catch (RException e) {
					RState.setBusy(false);
					System.out.println(e.getMessage());

				}
				RState.setBusy(false);

			} else {
				System.out.println("R is busy!");
			}
		} else {
			System.out.println("No connection to R available!");
		}
	}

	/**
	 * Evaluates and prints an expression to the Bio7 console executed in a job.
	 * 
	 * @param expression a R expression as a string.
	 */
	public static void printJob(String expression) {// helper class to print
		printJob(expression, null);
	}

	/**
	 * Evaluates and prints an expression to the Bio7 console executed in a job.
	 * 
	 * @param expression a R expression as a string.
	 * @param done       called when the evaluation has ended (also if it was not
	 *                   started, e.g., without R) or null
	 */
	public static void printJob(String expression, Runnable done) {
		if (!connected()) {
			run(done);
			return;
		}
		if (RState.isBusy() == false) {
			RState.setBusy(true);
			REvaluateJob job = new REvaluateJob(expression);
			job.addJobChangeListener(new JobChangeAdapter() {
				public void done(IJobChangeEvent event) {
					if (event.getResult().isOK()) {

						int countDev = getDisplayNumber();
						RState.setBusy(false);
						if (countDev > 0) {
							RTools.closeAndDisplay();
						}
						System.out.flush();
						/* The next calls REval.listRObjects()! */
						updatePackageImports();

					} else {
						RState.setBusy(false);

						System.out.flush();
					}
					run(done);
				}

			});

			// job.setSystem(true);
			job.schedule();
		} else {
			Process p;
			// IPreferenceStore store =
			// Bio7Plugin.getDefault().getPreferenceStore();
			ConsolePageParticipant consol = ConsolePageParticipant.getConsolePageParticipantInstance();
			p = consol.getRProcess();
			/*
			 * } else {
			 * 
			 */

			/* Embedded R (no process of R): the expression waits for R (it was lost before) */
			if (p == null) {
				RWait.whenFree("the R expression", () -> printJob(expression, done));
				return;
			}
			// Write to the output!
			if (p != null) {
				final OutputStream os = p.getOutputStream();
				final OutputStreamWriter osw = new OutputStreamWriter(os);
				final BufferedWriter bw = new BufferedWriter(osw, 100);

				try {
					bw.write(expression);

					bw.newLine();

					os.flush();
					bw.flush();
					// bw.close();
					System.out.flush();
				} catch (IOException e) {
					System.err.println("");
				}

			}

			// Bio7Dialog.message("R is busy!");
			run(done);

		}

	}

	/**
	 * The R code which evaluates an expression of the R-Shell (and the console of
	 * Bio7) and returns its printed output as text; an error is a message. With
	 * the preference "Show the value of assignments" (default) the value is always
	 * printed (also of x <- 5), else only a visible value as in the console of R
	 * (no output of assignments and invisible()).
	 *
	 * @param expression an R expression
	 * @return the R code
	 */
	public static String shellExpression(String expression) {
		String error = "error = function(e) {message(paste(\"Error: \",e$message))";
		if (Bio7Plugin.getDefault().getPreferenceStore().getBoolean("SHELL_SHOW_ASSIGNMENTS")) {
			return "paste(capture.output(print(tryCatch({(" + expression + ")}," + error + "}))),collapse=\"\\n\")";
		}
		return "paste(capture.output((function(v) if (is.list(v) && isTRUE(v$visible)) print(v$value))(tryCatch(withVisible({" + expression
				+ "})," + error + "; NULL}))),collapse=\"\\n\")";
	}

	/* Runs a callback (null: none) */
	private static void run(Runnable done) {
		if (done != null) {
			done.run();
		}
	}

	/**
	 * Evaluates and prints an expression to the Bio7 console executed in a job with
	 * job join.
	 * 
	 * @param expression a R expression as a string.
	 */
	public static void printJobJoin(String expression) {// helper class to print
		if (!connected()) {
			return;
		}
		if (RState.isBusy() == false) {
			RState.setBusy(true);
			REvaluateJob job = new REvaluateJob(expression);
			job.addJobChangeListener(new JobChangeAdapter() {
				public void done(IJobChangeEvent event) {
					if (event.getResult().isOK()) {

						int countDev = getDisplayNumber();
						RState.setBusy(false);
						if (countDev > 0) {
							RTools.closeAndDisplay();
						}
						System.out.flush();
						/* The next calls REval.listRObjects()! */
						updatePackageImports();

					} else {
						RState.setBusy(false);

						System.out.flush();
					}
				}

			});

			// job.setSystem(true);
			job.schedule();
			try {
				job.join();
			} catch (InterruptedException e) {
				// TODO Auto-generated catch block
				e.printStackTrace();
			}
		} else {
			Process p;
			// IPreferenceStore store =
			// Bio7Plugin.getDefault().getPreferenceStore();
			ConsolePageParticipant consol = ConsolePageParticipant.getConsolePageParticipantInstance();
			p = consol.getRProcess();
			/*
			 * } else {
			 * 
			 */

			/* Embedded R (no process of R): the expression waits for R (it was lost before) */
			if (p == null) {
				RWait.whenFree("the R expression", () -> printJobJoin(expression));
				return;
			}
			// Write to the output!
			if (p != null) {
				final OutputStream os = p.getOutputStream();
				final OutputStreamWriter osw = new OutputStreamWriter(os);
				final BufferedWriter bw = new BufferedWriter(osw, 100);

				try {
					bw.write(expression);

					bw.newLine();

					os.flush();
					bw.flush();
					// bw.close();
					System.out.flush();
				} catch (IOException e) {
					System.err.println("");
				}

			}

			// Bio7Dialog.message("R is busy!");

		}

	}

	/**
	 * Evaluates and prints an array of expressions to the Bio7 console executed in
	 * a job.
	 * 
	 * @param expressions a R expression as a string.
	 */
	public static void printJobs(String[] expressions) {// helper class to print
		printJobs(expressions, null);
	}

	/**
	 * Evaluates and prints expressions to the Bio7 console executed in a job.
	 * 
	 * @param expressions R expressions.
	 * @param done        called when the evaluation has ended (also if it was not
	 *                    started) or null
	 */
	public static void printJobs(String[] expressions, Runnable done) {
		if (!connected()) {
			run(done);
			return;
		}
		if (RState.isBusy() == false) {
			RState.setBusy(true);
			REvaluateExpressionsJob job = new REvaluateExpressionsJob(expressions);
			job.addJobChangeListener(new JobChangeAdapter() {
				public void done(IJobChangeEvent event) {
					if (event.getResult().isOK()) {

						int countDev = getDisplayNumber();

						RState.setBusy(false);
						if (countDev > 0) {
							RTools.closeAndDisplay();
						}
						System.out.flush();
						/* The next calls REval.listRObjects()! */
						updatePackageImports();

					} else {
						System.out.flush();
						RState.setBusy(false);
					}
					run(done);
				}
			});

			// job.setSystem(true);
			job.schedule();
		} else {

			Bio7Dialog.message("R is busy!");
			run(done);

		}

	}

	/**
	 * Update the packages import if a library/require statement was detected!
	 * Method is called in the RShellView class!
	 */
	private static void updatePackageImports() {
		RShellView rShellInst = RShellView.getInstance();
		if (rShellInst != null) {
			rShellInst.updatePackageImports();
		}

	}

	/**
	 * Evaluates and prints an expression to the Bio7 console.
	 * 
	 * @param expression a R expression as a string.
	 */
	public static void print(String expression) {

		/*
		 * try { RTools.rout = RTools.connection.eval("try(paste(capture.output(print("
		 * + expression + ")),collapse=\"\\n\"))").firstString(); } catch
		 * (RTypeException e) {
		 * 
		 * e.printStackTrace(); } catch (RException e) {
		 * 
		 * e.printStackTrace(); }
		 */
		String trybegin = "tryCatch({";
		String tryend = "},error = function(e) {message(paste(\"Error: \",e$message))})";

		try {
			RTools.rout = RBridge.getBackend().eval(
					"paste(capture.output(print(" + trybegin + "(" + expression + ")" + tryend + ")),collapse=\"\\n\")")
					.firstString();

		} catch (RTypeException e) {

			e.printStackTrace();
		} catch (RException e) {
			System.out.println("Error : " + e.getMessage());
		}

		// StartBio7Utils.getConsoleInstance().cons.println(RTools.rout);

		/*
		 * The printed value NULL (e.g., of quarto_render() or a function which returns
		 * invisible(NULL)) is not shown: also not at the end of an output (a function
		 * which writes lines and returns NULL, e.g., the progress of rendering a
		 * document)
		 */
		if (RTools.rout != null && RTools.rout.endsWith("\nNULL")) {
			RTools.rout = RTools.rout.substring(0, RTools.rout.length() - "\nNULL".length());
		}
		if (RTools.rout != null && RTools.rout.equals("NULL") == false && !RTools.rout.isEmpty()) {
			StartBio7Utils.getConsoleInstance().cons.println(RTools.rout);
			/* Send also the output to the R console view! */
			if (RShellView.isConsoleExpanded()) {

				RShellView.setTextConsole(RTools.rout);

			}
		}

	}

	static {
		/* The R editor (other bundle) evaluates with the connection of RBridge (embedded R) */
		REditor.setEvaluatorSupplier(RBridge::getBackend);
		WorldWindView.setEvaluatorSupplier(RBridge::getBackend);
		/* The hover of a variable in the R editor in a debug session (its value, open it in the table) */
		com.eco.bio7.reditors.RDebugHover.install(com.eco.bio7.rbridge.debug.DebugProgress::hoverText,
				com.eco.bio7.rbridge.debug.DebugProgress::openVariableInTable);
		/* The R chunks of the markdown editor (the output inline below a chunk) */
		RChunkEvaluator.install();
	}

	/**
	 * Returns if R is running, with a dialog if it isn't.
	 * 
	 * @return a boolean value.
	 */
	public static boolean isAliveDialog() {
		/* Started when it is used (preferences) */
		if (RBridge.getBackend() == null && com.eco.bio7.rcp.AutoStart.startROnUse()) {
			return true;
		}
		if (RBridge.getBackend() == null) {
			Display display = PlatformUI.getWorkbench().getDisplay();
			display.syncExec(new Runnable() {
				public void run() {

					com.eco.bio7.util.ThemedMessageBox messageBox = new com.eco.bio7.util.ThemedMessageBox(new Shell(),

							SWT.ICON_WARNING);
					messageBox.setMessage(com.eco.bio7.rcp.AutoStart.NOT_RUNNING_R);
					messageBox.open();
				}
			});

		}
		return Rrunning;

	}

	/*
	 * Whether an R connection exists for an evaluation (e.g., of the R-Shell): if
	 * not, R is started when it is used (preferences) or a message says that R is
	 * not running (no job with a missing backend)
	 */
	private static boolean connected() {
		if (RBridge.getBackend() != null) {
			return true;
		}
		isAliveDialog();
		return RBridge.getBackend() != null;
	}

	/**
	 * Returns if R is running.
	 * 
	 * @return a boolean value.
	 */
	public static boolean isAlive() {
		return Rrunning;

	}

	/**
	 * Returns if the plotting device is the pdf device.
	 * 
	 * @return a boolean value.
	 */
	public static boolean isPdf() {
		return PlotJob.isPdf();
	}

	/**
	 * Set the plotting device to pdf.
	 * 
	 * @param pdf a boolean value.
	 */
	public static void setPdf(boolean pdf) {
		PlotJob.setPdf(pdf);
	}

	/**
	 * Internal method of Bio7.
	 * 
	 * 
	 * @return a boolean value.
	 */
	public static boolean isIsconnecting() {
		return isconnecting;
	}

	/**
	 * Returns if R is running.
	 * 
	 * @return a boolean value.
	 */
	public static boolean isRrunning() {
		return Rrunning;
	}

	/**
	 * Sets if R is running.
	 * 
	 * @param running a boolean value.
	 */
	public static void setRrunning(boolean running) {
		Rrunning = running;
	}

	/**
	 * Internal method of Bio7.
	 * 
	 * @param rout a string value.
	 */
	public static void setRout(String rout) {
		RTools.rout = rout;
	}

	/**
	 * Internal method of Bio7.
	 * 
	 * @return a string value.
	 */
	public static String getRout() {
		return rout;
	}

	/**
	 * Returns if Bio7 is connected to R.
	 * 
	 * @return a boolean value.
	 */
	public static boolean isConnected() {
		boolean connected;
		if (RBridge.getBackend() != null) {
			connected = true;
		} else {
			connected = false;
		}
		return connected;
	}

	/**
	 * Set the plot size in inch for a pdf plot.
	 * 
	 * @param inchx the width of the plot in inch units.
	 * @param inchy the height of the plot in inch units.
	 */
	public static void setPlotInch(double inchx, double inchy) {
		PlotJob.setPlotInch(inchx, inchy);
	}

	/**
	 * Set the plot size in pixel for a png plot.
	 * 
	 * @param imageWidth  the width of the plot in pixel units.
	 * @param imageHeight the height of the plot in pixel units.
	 */
	public static void setPlotPixel(int imageWidth, int imageHeight) {
		PlotJob.setPlotPixel(imageWidth, imageHeight);

	}

	/**
	 * A method to call a RScript.
	 * 
	 * @param path the relative path from the Bio7 Workspace to the script.
	 */
	public static void callRScript(String path) {
		/* Get the path and convert it for R (Windows) */
		String f = FileRoot.getFileRoot() + path;

		if (Bio7Dialog.getOS().equals("Windows")) {
			f = f.replace("\\", "/");
		}
		try {
			/* Transfer path to R ! */
			RBridge.getBackend().assign("fileroot", f);

			/* Call the custom Rscript ! */
			String rout = null;
			/*
			 * try { rout = RBridge.getBackend().eval("" +
			 * "try(paste(capture.output(source(fileroot,echo=TRUE)),collapse=\"\\n\"))").
			 * asString(); } catch (RTypeException e) {
			 * 
			 * e.printStackTrace(); }
			 */

			/* First write a message which file is sourced! */
			IPreferenceStore store = Bio7Plugin.getDefault().getPreferenceStore();
			RBridge.getBackend().eval("message(paste0(\"> source('\",fileroot),\"')\",sep=\"\")");
			String options = sourceOptions();
			String rCommand = "" + "paste(capture.output(tryCatch(source(fileroot," + options
					+ "),error = function(e) {message(paste0(\"\n\",e))})),collapse=\"\\n\")";
			try {
				rout = RBridge.getBackend().eval(rCommand).firstString();
			} catch (RTypeException e) {
				// TODO Auto-generated catch block
				e.printStackTrace();
			}

			Console cons = StartBio7Utils.getConsoleInstance().cons;
			if (rout != null && rout.equals("NULL") == false) {
				cons.println(rout);
				/* Send also the output to the R console view! */
				if (RShellView.isConsoleExpanded()) {

					RShellView.setTextConsole(rout);

				}
			}

		} catch (RException e) {
			// TODO Auto-generated catch block
			e.printStackTrace();
		}

	}

	/**
	 * A method to call a RScript without to capture (print) the output.
	 * 
	 * @param path the relative path from the Bio7 Workspace to the script.
	 * 
	 */
	public static void callRScriptSilent(String path) {
		/* Get the path and convert it for R (Windows) */
		String f = FileRoot.getFileRoot() + path;

		if (Bio7Dialog.getOS().equals("Windows")) {
			f = f.replace("\\", "/");
		}
		try {
			/* Transfer path to R ! */
			RBridge.getBackend().assign("fileroot", f);

			/* Call the custom Rscript ! */

			RBridge.getBackend()
					.eval("tryCatch(source(fileroot,echo=FALSE),error = function(e) {message(paste0(\"\n\",e))})");

		} catch (RException e) {
			// TODO Auto-generated catch block
			e.printStackTrace();
		}

	}

	/**
	 * A method to get the selected variable names in the left Objects tab in the
	 * R-Shell view (variables in the R workspace!).
	 * 
	 * @return the selected workspace variables.
	 */
	public static String[] getShellSelections() {

		Display display = PlatformUI.getWorkbench().getDisplay();
		display.syncExec(new Runnable() {
			public void run() {

				RShellView shell = RShellView.getInstance();
				if (shell != null) {
					selections = shell.getListShell().getSelection();
				}
			}
		});

		return selections;
	}

	public static void closeAndDisplay() {
		Job job = new Job("Add To ImageStack") {
			@Override
			protected IStatus run(IProgressMonitor monitor) {
				monitor.beginTask("Create Plots ...", IProgressMonitor.UNKNOWN);

				finalCloseAndDisplay();

				monitor.done();
				return Status.OK_STATUS;
			}

		};
		job.addJobChangeListener(new JobChangeAdapter() {
			public void done(IJobChangeEvent event) {
				if (event.getResult().isOK()) {

					RState.setBusy(false);
				} else {

					RState.setBusy(false);
				}
			}
		});
		// job.setSystem(true);
		job.schedule();
		/* Wait until finished! */
		try {
			job.join();
		} catch (InterruptedException e) {
			// TODO Auto-generated catch block
			e.printStackTrace();
		}
	}

	public static void closeAndDisplayNoJoin() {
		Job job = new Job("Add To ImageStack") {
			@Override
			protected IStatus run(IProgressMonitor monitor) {
				monitor.beginTask("Create Plots ...", IProgressMonitor.UNKNOWN);

				finalCloseAndDisplay();

				monitor.done();
				return Status.OK_STATUS;
			}

		};
		job.addJobChangeListener(new JobChangeAdapter() {
			public void done(IJobChangeEvent event) {
				if (event.getResult().isOK()) {

					RState.setBusy(false);
				} else {

					RState.setBusy(false);
				}
			}
		});
		// job.setSystem(true);
		job.schedule();

	}

	private static void finalCloseAndDisplay() {
		IPreferenceStore store = Bio7Plugin.getDefault().getPreferenceStore();
		boolean customDevice = store.getBoolean("USE_CUSTOM_DEVICE");
		if (customDevice == true) {

			String plotPathR;
			if (Util.getOS().equals("Windows")) {
				plotPathR = store.getString(PreferenceConstants.P_TEMP_R) + "\\";
			} else {
				plotPathR = store.getString(PreferenceConstants.P_TEMP_R) + "/";
			}
			boolean isVirtualPlot = store.getBoolean("IMPORT_R_PLOT_VIRTUAL");
			String fileName = store.getString("DEVICE_FILENAME");
			boolean useBrowser = store.getBoolean("PDF_USE_BROWSER");
			String openInJavaFXBrowser = store.getString("BROWSER_SELECTION");

			if (fileName.endsWith("pdf") || fileName.endsWith("eps") || fileName.endsWith("xfig")
					|| fileName.endsWith("bitmap") || fileName.endsWith("pictex")) {

				openPDF(plotPathR, fileName, useBrowser, openInJavaFXBrowser, true, false);
			}

			else if (fileName.endsWith("svg")) {
				if (ApplicationWorkbenchWindowAdvisor.getOS().equals("Windows")
						|| ApplicationWorkbenchWindowAdvisor.getOS().equals("Mac")) {
					Program.launch(plotPathR + fileName);
				} else {
					plotLinuxSVG(plotPathR + fileName);
				}

			}

			else {
				Work.openView("com.eco.bio7.imagej");

				boolean ijCreateSingle = store.getBoolean("IMAGEJ_CREATE_SINGLE_PLOTS");
				boolean enableIjMacro = store.getBoolean("IJMACRO_EXECUTE_AFTER_PLOT_ENABLE");
				String ijmacro = store.getString("IJMACRO_EXECUTE_AFTER_PLOT");

				// System.out.println(plotPathR);

				File[] files = ListFilesDirectory(new File(plotPathR),
						new String[] { ".tiff", ".tif", ".jpg", ".jpeg", ".png", ".bmp" });
				if (files != null && files.length > 0) {
					if (ijCreateSingle) {

						for (int i = 0; i < files.length; i++) {
							// System.out.println(files[i].toString());
							ImagePlus plus = new ImagePlus(files[i].toString());
							plus.show();
							if (enableIjMacro) {
								IJ.runMacro(ijmacro);
							}
							files[i].delete();

						}

					} else {
						if (isVirtualPlot) {

							ImagePlus imp = FolderOpener.open(plotPathR, "virtual");
							imp.show();

							if (enableIjMacro) {
								IJ.runMacro(ijmacro);
							}

							Program.launch(plotPathR);

						} else {
							ImagePlus plu = new ImagePlus(files[0].toString());
							ImageStack stack = new ImageStack(plu.getWidth(), plu.getHeight());
							// System.out.println(files.length);
							for (int i = 0; i < files.length; i++) {
								// System.out.println(files[i].toString());
								ImagePlus plus = new ImagePlus(files[i].toString());
								stack.addSlice(plus.getProcessor());
								files[i].delete();
							}

							new ImagePlus("Plot", stack).show();

							if (enableIjMacro) {
								IJ.runMacro(ijmacro);
							}

						}
						/*
						 * else { Update Plot in same panel!
						 * 
						 * if (plotInPlace && plu != null) { for (int i = 0; i < files.length; i++) {
						 * ImagePlus impCurr = WindowManager.getCurrentImage(); ImagePlus plu2 = new
						 * ImagePlus(files[i].toString()); ImageProcessor proc2 = plu2.getProcessor();
						 * impCurr.getProcessor().resize(plu2.getWidth(), plu2.getHeight());
						 * impCurr.setProcessor(proc2); impCurr.updateAndDraw();
						 * impCurr.updateAndRepaintWindow(); files[i].delete(); }
						 * 
						 * } else {
						 * 
						 * plu = new ImagePlus(files[0].toString()); ImageStack stack = new
						 * ImageStack(plu.getWidth(), plu.getHeight()); //
						 * System.out.println(files.length); for (int i = 0; i < files.length; i++) { //
						 * System.out.println(files[i].toString()); ImagePlus plus = new
						 * ImagePlus(files[i].toString()); stack.addSlice(plus.getProcessor());
						 * files[i].delete(); }
						 * 
						 * new ImagePlus("Plot", stack).show();
						 * 
						 * if (enableIjMacro) { IJ.runMacro(ijmacro); } }
						 */
						// ImageMethods.imageToR(plu.getShortTitle(), false, 1, plu);
					}

				}
				/* Recalculate the layout of the ImageJ view! */
				if (CanvasView.getCanvas_view() != null) {
					CanvasView.getCanvas_view().recalculateLayout();
				}

			}

		}
	}

	/**
	 * @param String  plotPathR. A file path
	 * @param String  fileName the file name
	 * @param boolean useBrowser if an internal or external browser should be used
	 * @param boolean openInJavaFXBrowser if the JavaFX browser component should be
	 *                used
	 * @param boolean delete if the temporary file should be deleted
	 * @param boolean activateProjectExplorer if the Project Explorer should be
	 *                activated again (to click multiple files- used in the Project
	 *                Explorer!)
	 */
	public static void openPDF(String plotPathR, String fileName, boolean useBrowser, String openInJavaFXBrowser,
			boolean delete, boolean activateProjectExplorer) {
	
		File tempFile = createTempFileFromPlot(plotPathR, fileName);

		String temp = "file:////" + tempFile;
		String url = temp.replace("\\", "/");
		/* Embedded in browser! */
		if (useBrowser) {

			Display display = Util.getDisplay();
			display.asyncExec(new Runnable() {

				public void run() {
					//Work.openView("com.eco.bio7.browser.Browser");

					BrowserUtil.setLocationWithJS(url);
					if (activateProjectExplorer) {
						Work.activateView("org.eclipse.ui.navigator.ProjectExplorer");
					}
				}
			});

		} else {
			/* We use an exteranl pdf device with special rules for Linux! */
			if (ApplicationWorkbenchWindowAdvisor.getOS().equals("Windows")
					|| ApplicationWorkbenchWindowAdvisor.getOS().equals("Mac")) {
				Display display = Util.getDisplay();
				display.asyncExec(new Runnable() {

					public void run() {
						Program.launch(tempFile.getAbsolutePath());
						if (activateProjectExplorer) {
							Work.activateView("org.eclipse.ui.navigator.ProjectExplorer");
						}

					}
				});
			} else {
				plotLinux(plotPathR + fileName);
			}
		}

	}

	private static File createTempFileFromPlot(String plotPathR, String fileName) {
		File dirFrom = new File(plotPathR + fileName);
		File tempFile = null;
		try {
			tempFile = File.createTempFile("tempRPlotPdf", ".pdf");
		} catch (IOException e1) {
			// TODO Auto-generated catch block
			e1.printStackTrace();
		}
		/* Delete files when finishes! */
		tempFile.deleteOnExit();
		// File dirTo = new File(plotPathR + "browserTemp"+fileName);
		try {
			FileUtils.copyFile(dirFrom, tempFile);
		} catch (IOException e) {
			// TODO Auto-generated catch block
			e.printStackTrace();
		}
		return tempFile;
	}

	public static int getDisplayNumber() {
		IPreferenceStore store = Bio7Plugin.getDefault().getPreferenceStore();
		boolean customDevice = store.getBoolean("USE_CUSTOM_DEVICE");

		int countDev = 0;
		if (customDevice) {
			RValue devList = null;
			try {
				/* The plot canvas device of embedded R stays open (it shows the plots itself) */
				devList = RBridge.getBackend().eval("sum(!(names(dev.list()) %in% c('bio7PlotCanvas', 'bio7PlotVector')))");
			} catch (RException e) {
				// TODO Auto-generated catch block
				e.printStackTrace();
			}

			try {
				countDev = devList.firstInt();
				// System.out.println(countDev);
			} catch (RTypeException e) {
				// TODO Auto-generated catch block
				e.printStackTrace();
			}

			try {
				RBridge.getBackend().eval("if (length(dev.list()) > 0 && !(names(dev.cur()) %in% c('bio7PlotCanvas', 'bio7PlotVector'))) dev.off()");
			} catch (RException e) {
				// TODO Auto-generated catch block
				e.printStackTrace();
			}
		}
		return countDev;
	}

	public static File[] ListFilesDirectory(File filedirectory, final String[] extensions) {
		File dir = filedirectory;

		// Filter the extension of the file.
		FilenameFilter filter = new FilenameFilter() {
			public boolean accept(File dir, String name) {
				return (name.endsWith(extensions[0]) || name.endsWith(extensions[1]) || name.endsWith(extensions[2])
						|| name.endsWith(extensions[3]) || name.endsWith(extensions[4])
						|| name.endsWith(extensions[5]));
			}
		};

		File[] files = dir.listFiles(filter);
		/* Sort the filenames! */
		Arrays.sort(files, NameFileComparator.NAME_INSENSITIVE_COMPARATOR);
		return files;
	}

	private static void plotLinuxSVG(String finalpath) {
		try {

			Runtime.getRuntime().exec("inkscape " + finalpath);
		} catch (IOException e) {
			Bio7Dialog.message("Can't start Inkscape!");
		}
	}

	public static void plotLinux(String finalpath) {
		IPreferenceStore store = Bio7Plugin.getDefault().getPreferenceStore();
		String pdfReader = store.getString("PDF_READER");

		if (pdfReader.equals("ACROBAT")) {
			try {

				Runtime.getRuntime().exec("acroread " + finalpath);
			} catch (IOException e) {
				Bio7Dialog.message("Can't start Acrobat Reader!");
			}
		} else if (pdfReader.equals("KPDF")) {
			try {
				Runtime.getRuntime().exec("kpdf " + finalpath);
			} catch (IOException e2) {

				Bio7Dialog.message("Can't start Kpdf!");
			}
		} else if (pdfReader.equals("XPDF")) {
			try {
				Runtime.getRuntime().exec("xpdf " + finalpath);
			} catch (IOException e2) {

				Bio7Dialog.message("Can't start Xpdf!");
			}
		} else if (pdfReader.equals("EVINCE")) {
			try {
				Runtime.getRuntime().exec("evince " + finalpath);
			} catch (IOException e2) {

				Bio7Dialog.message("Can't start Evince!");
			}

		} else if (pdfReader.equals("OKULAR")) {
			try {
				Runtime.getRuntime().exec("okular " + finalpath);
			} catch (IOException e2) {

				Bio7Dialog.message("Can't start Okular!");
			}

		}
	}

}

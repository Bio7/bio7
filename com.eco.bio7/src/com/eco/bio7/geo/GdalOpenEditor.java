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

import org.eclipse.core.resources.IFile;
import org.eclipse.core.runtime.IProgressMonitor;
import org.eclipse.swt.widgets.Composite;
import org.eclipse.swt.widgets.Display;
import org.eclipse.swt.widgets.Shell;
import org.eclipse.ui.IEditorInput;
import org.eclipse.ui.IEditorSite;
import org.eclipse.ui.IURIEditorInput;
import org.eclipse.ui.PartInitException;
import org.eclipse.ui.ide.ResourceUtil;
import org.eclipse.ui.part.EditorPart;

import com.eco.bio7.gdal.ui.GdalActivation;

import ij.ImagePlus;

/**
 * "Open With > GDAL Raster (georeferenced)" of the Project Explorer: opens the
 * file with GDAL as a georeferenced ImageJ image (like "GDAL > Open Raster in
 * ImageJ...") and closes itself, no editor stays open.
 */
public class GdalOpenEditor extends EditorPart {

	private Path file;

	@Override
	public void init(IEditorSite site, IEditorInput input) throws PartInitException {
		setSite(site);
		setInput(input);
		IFile f = ResourceUtil.getFile(input);
		if (f != null && f.getLocation() != null) {
			file = f.getLocation().toFile().toPath();
		} else if (input instanceof IURIEditorInput u && "file".equals(u.getURI().getScheme())) {
			file = Path.of(u.getURI());
		}
		if (file == null) {
			throw new PartInitException("Not a file on the computer: " + input.getName());
		}
	}

	@Override
	public void createPartControl(Composite parent) {
		Path f = file;
		Shell shell = parent.getShell();
		Display display = parent.getDisplay();
		/* The editor itself is not needed: closed after the creation */
		display.asyncExec(() -> {
			if (getSite() != null && getSite().getPage() != null) {
				getSite().getPage().closeEditor(this, false);
			}
			if (!GdalActivation.ensureLoaded(shell)) {
				return;
			}
			if (GeoLargeRaster.isLarge(f)) {
				GeoLargeRaster.open(shell, f);
				return;
			}
			GdalHandler.run("Open " + f.getFileName(), shell, () -> {
				ImagePlus imp = GdalImageJ.open(f);
				Display.getDefault().syncExec(imp::show);
				GeoView.showFor(imp);
			});
		});
	}

	@Override
	public void setFocus() {
	}

	@Override
	public void doSave(IProgressMonitor monitor) {
	}

	@Override
	public void doSaveAs() {
	}

	@Override
	public boolean isDirty() {
		return false;
	}

	@Override
	public boolean isSaveAsAllowed() {
		return false;
	}
}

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

package com.eco.bio7.worldwind;

import org.eclipse.swt.SWT;
import org.eclipse.swt.events.SelectionAdapter;
import org.eclipse.swt.events.SelectionEvent;
import org.eclipse.swt.graphics.Image;
import org.eclipse.swt.layout.GridData;
import org.eclipse.swt.layout.GridLayout;
import org.eclipse.swt.widgets.Button;
import org.eclipse.swt.widgets.Composite;
import org.eclipse.swt.widgets.MessageBox;
import org.eclipse.swt.widgets.Scale;
import org.eclipse.swt.widgets.Shell;
import gov.nasa.worldwind.geom.Sector;
import gov.nasa.worldwind.layers.LayerList;
import gov.nasa.worldwind.layers.RenderableLayer;
import gov.nasa.worldwind.render.SurfaceImage;
import gov.nasa.worldwindx.examples.util.ExampleUtil;
import worldw.Activator;

public class LayerComposite extends Composite {

	private int number;
	private Sector sector;
	private Image image;
	private Image imagePerspective;

	/**
	 * Create the composite
	 * 
	 * @param parent
	 * @param style
	 */
	public LayerComposite(Composite parent, int style, final SurfaceImage si, final RenderableLayer layerImages,
			final Sector sector) {
		super(parent, style);
		this.setBackground(parent.getBackground());
		this.setSector(sector);
		setLayout(new GridLayout(5, true));
		/*
		 * Important to set the layout data for this composite to scale relative to the
		 * parent!
		 */
		this.setLayoutData(new GridData(SWT.FILL, SWT.FILL, true, false, 1, 1));
		final Button b = new Button(this, SWT.CHECK);
		GridData gd_b = new GridData(SWT.FILL, SWT.CENTER, true, false, 1, 1);
		gd_b.widthHint = 100;
		b.setLayoutData(gd_b);
		b.setText(layerImages.getName());
		b.setToolTipText(layerImages.getName());
		b.setSelection(true);
		b.addSelectionListener(new SelectionAdapter() {
			public void widgetSelected(final SelectionEvent e) {

				if (b.getSelection()) {
					layerImages.setEnabled(true);
					WorldWindView.getWwd().redraw();

				} else {
					layerImages.setEnabled(false);
					WorldWindView.getWwd().redraw();
				}

				WorldWindView.getWwd().redraw();
			}
		});

		final Scale scale = new Scale(this, SWT.NONE);
		GridData gd_scale = new GridData(SWT.FILL, SWT.CENTER, true, false, 2, 1);
		gd_scale.widthHint = 93;
		scale.setLayoutData(gd_scale);
		scale.setMinimum(1);
		scale.setMaximum(100);
		scale.setSelection(100);
		scale.addSelectionListener(new SelectionAdapter() {
			public void widgetSelected(final SelectionEvent e) {
				/* A layer without a surface image (e.g., vectors of GDAL): the opacity of the layer */
				if (si != null) {
					si.setOpacity(((double) scale.getSelection()) / 100);
				} else {
					layerImages.setOpacity(((double) scale.getSelection()) / 100);
				}
				WorldWindView.getWwd().redraw();
			}
		});

		final Button r = new Button(this, SWT.NONE);
		GridData gd_r = new GridData(SWT.FILL, SWT.CENTER, true, false, 1, 1);
		r.setLayoutData(gd_r);
		// r.setText("X");
		image = Activator.getImageDescriptor("/pics/deleteaction.png").createImage();
		r.setImage(image);
		r.setSelection(true);
		r.addSelectionListener(new SelectionAdapter() {
			public void widgetSelected(final SelectionEvent e) {

				LayerList layers = WorldWindView.getWwd().getModel().getLayers();
				layers.remove(layerImages);
				dispose(); // disposes the images (see the dispose listener)
				WorldWindOptionsView.getOptionsInstance();
				WorldWindOptionsView.computeScrolledSize();
				WorldWindView.getWwd().redraw();

			}
		});
		final Button goTo = new Button(this, SWT.NONE);
		GridData gd_goTo = new GridData(SWT.FILL, SWT.CENTER, true, false, 1, 1);
		goTo.setLayoutData(gd_goTo);
		imagePerspective = Activator.getImageDescriptor("/pics/worldwindpersp.svg").createImage();
		goTo.setImage(imagePerspective);
		/* The images of the buttons with the composite, also when it is disposed otherwise (e.g. a new layer list) */
		addDisposeListener(e -> {
			if (image != null && !image.isDisposed())
				image.dispose();
			if (imagePerspective != null && !imagePerspective.isDisposed())
				imagePerspective.dispose();
		});
		goTo.setToolTipText("Move to location");
		// goTo.setText("Loc");
		goTo.setSelection(true);
		goTo.addSelectionListener(new SelectionAdapter() {
			public void widgetSelected(final SelectionEvent e) {
				if (sector != null) {
					WorldWindOptionsView.setMinLat(String.valueOf(sector.getMinLatitude().degrees));
					WorldWindOptionsView.setMinLon(String.valueOf(sector.getMinLongitude().degrees));
					WorldWindOptionsView.setMaxLat(String.valueOf(sector.getMaxLatitude().degrees));
					WorldWindOptionsView.setMaxLon(String.valueOf(sector.getMaxLongitude().degrees));
					ExampleUtil.goTo(WorldWindView.getWwd(), sector);
				}

				else {
					com.eco.bio7.util.ThemedMessageBox messageBox = new com.eco.bio7.util.ThemedMessageBox(new Shell(),

							SWT.ICON_WARNING);
					messageBox.setText("Info!");
					messageBox.setMessage("No georeference available!");
					messageBox.open();

				}

				WorldWindOptionsView.getOptionsInstance();
				WorldWindOptionsView.computeScrolledSize();
				WorldWindView.getWwd().redraw();

			}
		});
		//
	}

	public void addComponents(final SurfaceImage si) {

	}

	public void setListNumber(int number) {
		this.setNumber(number);
	}

	@Override
	protected void checkSubclass() {
		// Disable the check that prevents subclassing of SWT components
	}

	public int getNumber() {
		return number;
	}

	public void setNumber(int number) {
		this.number = number;
	}

	public Sector getSector() {
		return sector;
	}

	public void setSector(Sector sector) {
		this.sector = sector;
	}

}

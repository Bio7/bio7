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

package com.eco.bio7.util;

import java.util.Collections;
import java.util.Map;
import java.util.WeakHashMap;

import org.eclipse.jface.resource.ImageDescriptor;
import org.eclipse.swt.graphics.Device;
import org.eclipse.swt.graphics.Image;
import org.eclipse.swt.graphics.ImageData;

/**
 * The sources (image descriptors, e.g. of a *.svg icon) of the images of the
 * Bio7 icons: an image can then be rendered again in a larger size (sharp, see
 * the icon sizes of the preferences) instead of enlarging its pixels.
 */
public final class IconSources {

	private static final Map<Image, ImageDescriptor> SOURCES = Collections.synchronizedMap(new WeakHashMap<>());

	private IconSources() {
	}

	/** The descriptor which registers the images it creates (see {@link #of(Image)}). */
	public static ImageDescriptor track(ImageDescriptor descriptor) {
		return descriptor == null || descriptor instanceof Tracked ? descriptor : new Tracked(descriptor);
	}

	/** Registers the source of an image. */
	public static void register(Image image, ImageDescriptor source) {
		if (image != null && source != null) {
			SOURCES.put(image, source instanceof Tracked t ? t.descriptor : source);
		}
	}

	/** The source of an image or null. */
	public static ImageDescriptor of(Image image) {
		return image == null || image.isDisposed() ? null : SOURCES.get(image);
	}

	/* A descriptor which delegates to another one and registers the created images */
	private static final class Tracked extends ImageDescriptor {

		private final ImageDescriptor descriptor;

		Tracked(ImageDescriptor descriptor) {
			this.descriptor = descriptor;
		}

		@Override
		public ImageData getImageData(int zoom) {
			return descriptor.getImageData(zoom);
		}

		@Override
		@Deprecated
		public ImageData getImageData() {
			return descriptor.getImageData(100);
		}

		@Override
		public Image createImage(boolean returnMissingImageOnError, Device device) {
			Image image = descriptor.createImage(returnMissingImageOnError, device);
			register(image, descriptor);
			return image;
		}

		@Override
		public boolean equals(Object o) {
			return o instanceof Tracked t && descriptor.equals(t.descriptor);
		}

		@Override
		public int hashCode() {
			return descriptor.hashCode();
		}
	}
}

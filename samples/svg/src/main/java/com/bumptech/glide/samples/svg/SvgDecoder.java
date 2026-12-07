package com.bumptech.glide.samples.svg;

import static com.bumptech.glide.request.target.Target.SIZE_ORIGINAL;

import android.graphics.RectF;
import androidx.annotation.NonNull;
import com.bumptech.glide.load.Options;
import com.bumptech.glide.load.ResourceDecoder;
import com.bumptech.glide.load.engine.Resource;
import com.bumptech.glide.load.resource.SimpleResource;
import com.caverock.androidsvg.SVG;
import com.caverock.androidsvg.SVGParseException;
import java.io.IOException;
import java.io.InputStream;

/** Decodes an SVG internal representation from an {@link InputStream}. */
public class SvgDecoder implements ResourceDecoder<InputStream, SVG> {

  @Override
  public boolean handles(@NonNull InputStream source, @NonNull Options options) {
    // TODO: Can we tell?
    return true;
  }

  @Override
  public Resource<SVG> decode(
      @NonNull InputStream source, int width, int height, @NonNull Options options)
      throws IOException {
    try {
      SVG svg = SVG.getFromInputStream(source);
      float docWidth = svg.getDocumentWidth();
      float docHeight = svg.getDocumentHeight();
      RectF viewBox = svg.getDocumentViewBox();
      if (viewBox == null && isPositiveFinite(docWidth) && isPositiveFinite(docHeight)) {
        svg.setDocumentViewBox(0f, 0f, docWidth, docHeight);
        viewBox = svg.getDocumentViewBox();
      }

      double intrinsicWidth =
          resolveIntrinsicDimension(docWidth, viewBox != null ? viewBox.width() : -1f);
      double intrinsicHeight =
          resolveIntrinsicDimension(docHeight, viewBox != null ? viewBox.height() : -1f);

      if (isPositiveFinite(intrinsicWidth) && isPositiveFinite(intrinsicHeight)) {
        int[] resolved = resolveDimensions(intrinsicWidth, intrinsicHeight, width, height);
        svg.setDocumentWidth(resolved[0]);
        svg.setDocumentHeight(resolved[1]);
      } else {
        if (hasConcreteTargetDimension(width)) {
          svg.setDocumentWidth(width);
        }
        if (hasConcreteTargetDimension(height)) {
          svg.setDocumentHeight(height);
        }
      }
      return new SimpleResource<>(svg);
    } catch (SVGParseException ex) {
      throw new IOException("Cannot load SVG from stream", ex);
    }
  }

  private static double resolveIntrinsicDimension(float docDimension, float viewBoxDimension) {
    if (isPositiveFinite(docDimension)) {
      return docDimension;
    }
    if (isPositiveFinite(viewBoxDimension)) {
      return viewBoxDimension;
    }
    return -1d;
  }

  private static int[] resolveDimensions(
      double srcWidth, double srcHeight, int requestedWidth, int requestedHeight) {
    boolean hasWidth = hasConcreteTargetDimension(requestedWidth);
    boolean hasHeight = hasConcreteTargetDimension(requestedHeight);
    if (!hasWidth && !hasHeight) {
      return new int[] {
        clampRoundedPositive(srcWidth, Integer.MAX_VALUE),
        clampRoundedPositive(srcHeight, Integer.MAX_VALUE),
      };
    }
    if (hasWidth && !hasHeight) {
      double scale = requestedWidth / srcWidth;
      return new int[] {
        requestedWidth, clampRoundedPositive(srcHeight * scale, Integer.MAX_VALUE),
      };
    }
    if (!hasWidth) {
      double scale = requestedHeight / srcHeight;
      return new int[] {
        clampRoundedPositive(srcWidth * scale, Integer.MAX_VALUE), requestedHeight,
      };
    }
    double widthScale = requestedWidth / srcWidth;
    double heightScale = requestedHeight / srcHeight;
    if (widthScale <= heightScale) {
      return new int[] {
        requestedWidth, clampRoundedPositive(srcHeight * widthScale, requestedHeight),
      };
    }
    return new int[] {
      clampRoundedPositive(srcWidth * heightScale, requestedWidth), requestedHeight,
    };
  }

  private static boolean hasConcreteTargetDimension(int dimension) {
    return dimension != SIZE_ORIGINAL && dimension > 0;
  }

  private static int clampRoundedPositive(double value, int maxValue) {
    long rounded = Math.round(value);
    if (rounded < 1L) {
      return 1;
    }
    if (rounded > maxValue) {
      return maxValue;
    }
    return (int) rounded;
  }

  private static boolean isPositiveFinite(double value) {
    return value > 0d && !Double.isNaN(value) && !Double.isInfinite(value);
  }
}

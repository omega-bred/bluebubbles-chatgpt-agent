package io.breland.bbagent.server.agent;

import java.awt.RenderingHints;
import java.awt.image.BufferedImage;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.util.Base64;
import javax.imageio.ImageIO;
import javax.imageio.ImageReader;
import javax.imageio.stream.MemoryCacheImageInputStream;

/** A PNG or JPEG photo with a MIME type derived from the bytes. */
public record ChatImage(byte[] bytes, String mimeType) {
  public static final int MAX_BYTES = 10 * 1024 * 1024;
  public static final int MAX_TOTAL_BYTES = 20 * 1024 * 1024;
  private static final int MAX_PIXELS = 20_000_000;
  private static final int WALLART_RESIZED_EDGE = 1536;
  // Bound decoder work and source-sized scanlines even when reading with subsampling.
  private static final int MAX_RESIZE_SOURCE_PIXELS = 200_000_000;
  private static final int MAX_RESIZE_SOURCE_EDGE = 32_768;

  private enum Preparation {
    VALIDATE,
    NORMALIZE,
    WALLART_ATTACHMENT
  }

  public String base64() {
    return Base64.getEncoder().encodeToString(bytes);
  }

  public String filename(String stem) {
    return stem + ("image/png".equals(mimeType) ? ".png" : ".jpeg");
  }

  public static ChatImage decodePngOrJpeg(String base64) {
    return pngOrJpeg(decodeBytes(base64));
  }

  public static ChatImage decodePhoto(String base64) {
    return normalizePhoto(decodeBytes(base64));
  }

  public static ChatImage decodeWallartAttachment(String base64) {
    return wallartAttachment(decodeBytes(base64));
  }

  /** Prepare an attached PNG or JPEG for wall art, downscaling it if it exceeds the pixel limit. */
  public static ChatImage wallartAttachment(byte[] bytes) {
    return inspect(bytes, Preparation.WALLART_ATTACHMENT);
  }

  /** Validate photo bytes and convert supported macOS photo formats to PNG when needed. */
  public static ChatImage normalizePhoto(byte[] bytes) {
    return inspect(bytes, Preparation.NORMALIZE);
  }

  private static byte[] decodeBytes(String base64) {
    if (base64 == null || base64.length() > 4 * ((MAX_BYTES + 2) / 3)) {
      throw new IllegalArgumentException("Each image must be at most 10 MiB.");
    }
    try {
      return Base64.getDecoder().decode(base64);
    } catch (IllegalArgumentException e) {
      throw new IllegalArgumentException("Image data is not valid base64.");
    }
  }

  public static ChatImage pngOrJpeg(byte[] bytes) {
    return inspect(bytes, Preparation.VALIDATE);
  }

  private static ChatImage inspect(byte[] bytes, Preparation preparation) {
    if (bytes.length == 0 || bytes.length > MAX_BYTES) {
      throw new IllegalArgumentException("Each image must contain data and be at most 10 MiB.");
    }
    try (var input = new MemoryCacheImageInputStream(new ByteArrayInputStream(bytes))) {
      var readers = ImageIO.getImageReaders(input);
      if (!readers.hasNext()) throw new IllegalArgumentException("Use a PNG or JPEG photo.");
      var reader = readers.next();
      try {
        reader.setInput(input);
        String format = reader.getFormatName();
        String mime =
            "png".equalsIgnoreCase(format)
                ? "image/png"
                : "jpeg".equalsIgnoreCase(format) ? "image/jpeg" : null;
        if (mime == null && preparation != Preparation.NORMALIZE)
          throw new IllegalArgumentException("Use a PNG or JPEG photo.");
        int width = reader.getWidth(0);
        int height = reader.getHeight(0);
        long pixels = (long) width * height;
        if (pixels <= 0 || pixels > MAX_PIXELS) {
          if (pixels > MAX_PIXELS && preparation == Preparation.WALLART_ATTACHMENT)
            return resizeWallartAttachment(reader, width, height, format);
          throw new IllegalArgumentException("Each image must contain at most 20 million pixels.");
        }
        if (mime == null) {
          // macOS contact photos may be TIFF. Check dimensions before allocating a raster.
          try (var output = new java.io.ByteArrayOutputStream()) {
            if (!ImageIO.write(reader.read(0), "png", output))
              throw new IllegalArgumentException("The contact photo could not be converted.");
            return pngOrJpeg(output.toByteArray());
          }
        }
        return new ChatImage(bytes, mime);
      } finally {
        reader.dispose();
      }
    } catch (IOException e) {
      throw new IllegalArgumentException("The selected image could not be read.");
    }
  }

  private static ChatImage resizeWallartAttachment(
      ImageReader reader, int width, int height, String format) throws IOException {
    int longestEdge = Math.max(width, height);
    if ((long) width * height > MAX_RESIZE_SOURCE_PIXELS || longestEdge > MAX_RESIZE_SOURCE_EDGE)
      throw new IllegalArgumentException("This photo is too large to resize for wall art.");

    // Decode near the wall art output size to avoid allocating the full-resolution raster.
    int subsampling = longestEdge / WALLART_RESIZED_EDGE;
    var readParameters = reader.getDefaultReadParam();
    readParameters.setSourceSubsampling(subsampling, subsampling, 0, 0);
    var source = reader.read(0, readParameters);

    // An 8-bit image at this size fits the byte budget even with a PNG alpha channel.
    double scale = (double) WALLART_RESIZED_EDGE / longestEdge;
    var resized =
        new BufferedImage(
            Math.max(1, (int) Math.round(width * scale)),
            Math.max(1, (int) Math.round(height * scale)),
            source.getColorModel().hasAlpha()
                ? BufferedImage.TYPE_INT_ARGB
                : BufferedImage.TYPE_INT_RGB);
    var graphics = resized.createGraphics();
    try {
      graphics.setRenderingHint(
          RenderingHints.KEY_INTERPOLATION, RenderingHints.VALUE_INTERPOLATION_BICUBIC);
      graphics.drawImage(source, 0, 0, resized.getWidth(), resized.getHeight(), null);
    } finally {
      graphics.dispose();
    }

    var output = new ByteArrayOutputStream();
    if (!ImageIO.write(resized, format, output))
      throw new IllegalArgumentException("The selected image could not be resized for wall art.");
    return pngOrJpeg(output.toByteArray());
  }
}

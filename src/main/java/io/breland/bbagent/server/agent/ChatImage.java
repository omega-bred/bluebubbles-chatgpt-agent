package io.breland.bbagent.server.agent;

import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.util.Base64;
import javax.imageio.ImageIO;
import javax.imageio.stream.MemoryCacheImageInputStream;

/** A PNG or JPEG photo with a MIME type derived from the bytes. */
public record ChatImage(byte[] bytes, String mimeType) {
  public static final int MAX_BYTES = 10 * 1024 * 1024;
  public static final int MAX_TOTAL_BYTES = 20 * 1024 * 1024;
  private static final int MAX_PIXELS = 20_000_000;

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

  /** Validate photo bytes and convert supported macOS photo formats to PNG when needed. */
  public static ChatImage normalizePhoto(byte[] bytes) {
    return inspect(bytes, true);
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
    return inspect(bytes, false);
  }

  private static ChatImage inspect(byte[] bytes, boolean convertToPng) {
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
        if (mime == null && !convertToPng)
          throw new IllegalArgumentException("Use a PNG or JPEG photo.");
        long pixels = (long) reader.getWidth(0) * reader.getHeight(0);
        if (pixels <= 0 || pixels > MAX_PIXELS)
          throw new IllegalArgumentException("Each image must contain at most 20 million pixels.");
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
}

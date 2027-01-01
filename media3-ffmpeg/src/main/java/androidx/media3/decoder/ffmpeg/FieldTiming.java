package androidx.media3.decoder.ffmpeg;

/** Estimates the second field timestamp from decoded frame spacing, in presentation order. */
public final class FieldTiming {
  public static final int OFF = 0;
  public static final int SINGLE = 1;
  public static final int AUTO = 2;
  public static final int FORCE = 3;

  public static boolean isDvdResolution(int width, int height) {
    return width > 0 && height > 0 && Math.min(width, height) <= 720;
  }

  // The decoder reports 0 for progressive/unknown, 1 for top first and 2 for bottom first.
  public static int firstField(int mode, int scan, int order) {
    if (mode == OFF || (mode == AUTO && scan == 0)) return 0;
    if (order != 0) return order;
    return scan == 2 ? 2 : 1;
  }

  public static boolean doubleRate(int mode, int scan) {
    return mode == FORCE || (mode == AUTO && scan != 0);
  }

  private final long initialOffsetUs;
  private final long interlacedPictureUs;
  private long previousRawUs = Long.MIN_VALUE;
  private long previousPictureUs = Long.MIN_VALUE;
  private long previousUs = Long.MIN_VALUE;

  public FieldTiming(float frameRate) {
    // Some interlaced Matroska tracks advertise the field rate as the frame rate.
    float pictureRate = frameRate >= 48 && frameRate <= 62 ? frameRate / 2 : frameRate;
    interlacedPictureUs = pictureRate >= 24 && pictureRate <= 31
        ? Math.round(1000000f / pictureRate) : 33367;
    initialOffsetUs = frameRate >= 10 && frameRate <= 120 ? Math.round(500000f / frameRate) : 20000;
  }

  public long interlacedPictureTimeUs(long rawUs) {
    long timeUs = rawUs;
    // Repeated timestamps can cover a whole group of decoded pictures. Walk those
    // pictures forward at the nominal cadence and rejoin the source clock at its next anchor.
    if (previousPictureUs != Long.MIN_VALUE) {
      if (rawUs == previousRawUs) {
        timeUs = previousPictureUs + interlacedPictureUs;
      } else if (previousRawUs != previousPictureUs && rawUs <= previousPictureUs + interlacedPictureUs / 2) {
        // Keep the next picture clear of the second field while letting the source clock catch up.
        timeUs = previousPictureUs + interlacedPictureUs * 15 / 16;
      }
    }
    previousRawUs = rawUs;
    previousPictureUs = timeUs;
    return timeUs;
  }

  public long secondFieldUs(long timeUs) {
    return secondFieldUs(timeUs, false);
  }

  public long secondFieldUs(long timeUs, boolean repairInterlacedTiming) {
    long delta = timeUs - previousUs;
    previousUs = timeUs;
    if (repairInterlacedTiming && (delta < interlacedPictureUs * 3 / 4 || delta > interlacedPictureUs * 5 / 4)) {
      return timeUs + interlacedPictureUs / 2;
    }
    return timeUs + (delta >= 8000 && delta <= 100000 ? delta / 2 : initialOffsetUs);
  }

  public void reset() {
    previousRawUs = Long.MIN_VALUE;
    previousPictureUs = Long.MIN_VALUE;
    previousUs = Long.MIN_VALUE;
  }
}

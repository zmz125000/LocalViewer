package androidx.media3.decoder.ffmpeg;

/** Estimates the second field timestamp from decoded frame spacing, in presentation order. */
public final class FieldTiming {
  public static final int OFF = 0;
  public static final int SINGLE = 1;
  public static final int AUTO = 2;
  public static final int FORCE = 3;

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
  private long previousUs = Long.MIN_VALUE;

  public FieldTiming(float frameRate) {
    initialOffsetUs = frameRate >= 10 && frameRate <= 120 ? Math.round(500000f / frameRate) : 20000;
  }

  public long secondFieldUs(long timeUs) {
    long delta = timeUs - previousUs;
    previousUs = timeUs;
    return timeUs + (delta >= 8000 && delta <= 100000 ? delta / 2 : initialOffsetUs);
  }

  public void reset() {
    previousUs = Long.MIN_VALUE;
  }
}

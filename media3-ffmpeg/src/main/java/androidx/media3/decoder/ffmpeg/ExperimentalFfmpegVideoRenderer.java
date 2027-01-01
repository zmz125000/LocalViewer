/*
 * Copyright (C) 2020 The Android Open Source Project
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at
 *
 *      http://www.apache.org/licenses/LICENSE-2.0
 *
 * Unless required by applicable law or agreed to in writing, software
 * distributed under the License is distributed on an "AS IS" BASIS,
 * WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
 * See the License for the specific language governing permissions and
 * limitations under the License.
 */
package androidx.media3.decoder.ffmpeg;

import android.os.Handler;
import android.view.Surface;
import androidx.annotation.Nullable;
import androidx.media3.common.C;
import androidx.media3.common.Format;
import androidx.media3.common.MimeTypes;
import androidx.media3.common.util.UnstableApi;
import androidx.media3.decoder.CryptoConfig;
import androidx.media3.decoder.Decoder;
import androidx.media3.decoder.DecoderInputBuffer;
import androidx.media3.decoder.VideoDecoderOutputBuffer;
import androidx.media3.exoplayer.RendererCapabilities;
import androidx.media3.exoplayer.video.DecoderVideoRenderer;
import androidx.media3.exoplayer.video.VideoRendererEventListener;
import java.io.ByteArrayOutputStream;
import java.nio.ByteBuffer;

/** Surface-only software fallback, loaded after the platform renderer by Media3. */
@UnstableApi
public final class ExperimentalFfmpegVideoRenderer extends DecoderVideoRenderer {
  private static final String MATROSKA_VFW_CODEC_ID = "V_MS/VFW/FOURCC";
  private int deinterlaceMode;
  private int fieldOrder;
  private boolean dvdOnly;
  private int outputField;
  private boolean firstOfPair;

  @Override protected void onProcessedOutputBuffer(long timeUs) {
    // Media3 counts one compressed input per picture, not per displayed field.
    if (!firstOfPair) super.onProcessedOutputBuffer(timeUs);
  }

  public void setDeinterlaceMode(int mode, int order, boolean dvdOnly) {
    fieldOrder = order;
    deinterlaceMode = mode;
    this.dvdOnly = dvdOnly;
  }

  public ExperimentalFfmpegVideoRenderer(long joiningMs, @Nullable Handler handler,
      @Nullable VideoRendererEventListener listener, int maxDropped) {
    super(joiningMs, handler, listener, maxDropped);
  }

  @Override public String getName() { return "FfmpegVideoRenderer"; }

  @Nullable
  private static String codec(Format format) {
    if (format.sampleMimeType == null) return null;
    switch (format.sampleMimeType) {
      case MimeTypes.VIDEO_MJPEG: return "mjpeg";
      case MimeTypes.VIDEO_H263: return "h263";
      case MimeTypes.VIDEO_H264: return "h264";
      case MimeTypes.VIDEO_MPEG2: return "mpeg2video";
      case MimeTypes.VIDEO_MP4V: return "mpeg4";
      default:
        String prefix = "video/x-lv-";
        return format.sampleMimeType.startsWith(prefix)
            ? format.sampleMimeType.substring(prefix.length()) : null;
    }
  }

  @Override public int supportsFormat(Format format) {
    if (!MimeTypes.isVideo(format.sampleMimeType)) {
      return RendererCapabilities.create(C.FORMAT_UNSUPPORTED_TYPE);
    }
    if (codec(format) == null || !FfmpegLibrary.isAvailable() || format.cryptoType != C.CRYPTO_TYPE_NONE) {
      return RendererCapabilities.create(C.FORMAT_UNSUPPORTED_SUBTYPE);
    }
    // DVD Auto puts FFmpeg first for scan flags. Let a fully capable platform decoder
    // win for HD, while retaining software decoding for formats without platform support.
    if (dvdOnly && deinterlaceMode == FieldTiming.AUTO
        && !FieldTiming.isDvdResolution(format.width, format.height)) {
      return RendererCapabilities.create(C.FORMAT_EXCEEDS_CAPABILITIES);
    }
    return RendererCapabilities.create(C.FORMAT_HANDLED);
  }

  @Override protected VideoDecoder createDecoder(Format format, @Nullable CryptoConfig crypto)
      throws FfmpegDecoderException {
    return new VideoDecoder(format);
  }

  @Override protected void renderOutputBufferToSurface(VideoDecoderOutputBuffer buffer, Surface surface)
      throws FfmpegDecoderException {
    try {
      if (surface.isValid() && !render(buffer.decoderPrivate, surface, buffer.format.rotationDegrees, outputField) && surface.isValid()) {
        throw new FfmpegDecoderException("FFmpeg surface output failed");
      }
    } finally {
      buffer.release();
    }
  }

  @Override protected void setDecoderOutputMode(int mode) {
    // The app only uses Surface output.
  }

  private static final int AVERROR_INVALIDDATA = -1094995529;

  // FFmpeg frame threads decode ahead. Hold a single unsent packet on EAGAIN and drain
  // reordered pictures (including those delayed past the last packet) before reporting EOS.
  private final class VideoDecoder
      implements Decoder<DecoderInputBuffer, VideoDecoderOutputBuffer, FfmpegDecoderException> {
    private final DecoderInputBuffer input =
        new DecoderInputBuffer(DecoderInputBuffer.BUFFER_REPLACEMENT_MODE_DIRECT);
    private final VideoDecoderOutputBuffer output = new VideoDecoderOutputBuffer(b -> b.clear());
    private final long[] info = new long[4];
    private final long handle;
    private final Format format;
    private final FieldTiming timing;
    private final boolean matroskaAvc;
    private long secondUs = C.TIME_UNSET;
    private boolean pending;
    private int skipped;
    private long startUs = Long.MIN_VALUE;

    VideoDecoder(Format format) throws FfmpegDecoderException {
      this.format = format;
      timing = new FieldTiming(format.frameRate);
      matroskaAvc = MimeTypes.VIDEO_MATROSKA.equals(format.containerMimeType)
          && MimeTypes.VIDEO_H264.equals(format.sampleMimeType);
      ByteArrayOutputStream csd = new ByteArrayOutputStream();
      for (byte[] bytes : format.initializationData) csd.write(bytes, 0, bytes.length);
      String codecName = codec(format);
      // Matroska VFW blocks carry decode timestamps, just like AVI.
      boolean decodeTimeSlots = MimeTypes.VIDEO_AVI.equals(format.containerMimeType)
          || (MimeTypes.VIDEO_MATROSKA.equals(format.containerMimeType)
              && MATROSKA_VFW_CODEC_ID.equals(format.codecs));
      handle = open(codecName, format.width, format.height, csd.toByteArray(), decodeTimeSlots);
      if (handle == 0) throw new FfmpegDecoderException("Cannot open " + codec(format));
    }

    @Override public String getName() { return "ffmpeg-" + codec(format); }
    @Override public void setOutputStartTimeUs(long timeUs) { startUs = timeUs; }
    @Override public void release() { close(handle); }
    @Override public void flush() {
      reset(handle);
      timing.reset();
      secondUs = C.TIME_UNSET;
      firstOfPair = false;
      pending = false;
      skipped = 0;
      startUs = Long.MIN_VALUE;
    }

    @Override public DecoderInputBuffer dequeueInputBuffer() {
      if (pending) return null;
      input.clear();
      return input;
    }

    @Override public void queueInputBuffer(DecoderInputBuffer buffer) throws FfmpegDecoderException {
      pending = true;
      sendPending();
    }

    private void sendPending() throws FfmpegDecoderException {
      if (!pending) return;
      boolean end = input.isEndOfStream();
      int size = end || input.data == null ? 0 : input.data.limit();
      int status = !end && size == 0 ? 1 : send(handle, input.data, size, input.timeUs);
      if (status < 0) throw new FfmpegDecoderException("FFmpeg packet error " + status);
      pending = status == 0;
    }

    @Override public VideoDecoderOutputBuffer dequeueOutputBuffer() throws FfmpegDecoderException {
      int invalidSkipped = 0;
      while (true) {
        // Reuse the same native AVFrame until both fields have been displayed.
        boolean second = secondUs != C.TIME_UNSET;
        if (!second) sendPending();
        int status = second ? 1 : receive(handle, info);
        // Frame-threaded decoders report packet-level AVERROR_INVALIDDATA asynchronously here
        // (e.g. open-GOP leading frames or unpaired fields in MPEG-TS); skip like send() does.
        if (status == AVERROR_INVALIDDATA) {
          if (++invalidSkipped < 32) continue;
          return null;
        }
        if (status < 0) throw new FfmpegDecoderException("FFmpeg frame error " + status);
        if (status == 0) return null;
        if (status == 2) {
          output.addFlag(C.BUFFER_FLAG_END_OF_STREAM);
        } else {
          int scan = (int) info[3];
          boolean repairTiming = matroskaAvc && scan != 0;
          long pictureUs = second || !repairTiming ? info[0] : timing.interlacedPictureTimeUs(info[0]);
          if (!second && pictureUs < startUs) {
            skipped++;
            continue;
          }
          int mode = dvdOnly && !FieldTiming.isDvdResolution((int) info[1], (int) info[2])
              ? FieldTiming.OFF : deinterlaceMode;
          firstOfPair = !second && FieldTiming.doubleRate(mode, scan);
          int first = FieldTiming.firstField(mode, scan, fieldOrder);
          outputField = second ? 3 - first : first;
          output.init(second ? secondUs : pictureUs, C.VIDEO_OUTPUT_MODE_SURFACE_YUV, null);
          if (!second) {
            long next = timing.secondFieldUs(pictureUs, repairTiming);
            secondUs = firstOfPair ? next : C.TIME_UNSET;
          } else {
            secondUs = C.TIME_UNSET;
          }
          // DecoderVideoRenderer reports square pixels. Account for anamorphic DVD video.
          int displayWidth = Math.round(info[1] * format.pixelWidthHeightRatio);
          if (displayWidth <= 0) displayWidth = (int) info[1];
          boolean swap = format.rotationDegrees == 90 || format.rotationDegrees == 270;
          output.initForPrivateFrame(swap ? (int) info[2] : displayWidth, swap ? displayWidth : (int) info[2]);
          output.decoderPrivate = handle;
          output.format = format;
        }
        output.skippedOutputBufferCount = skipped;
        skipped = 0;
        return output;
      }
    }
  }

  private static native long open(String codec, int width, int height, byte[] extra, boolean decodeTimeSlots);
  private static native int send(long handle, ByteBuffer data, int length, long timeUs);
  private static native int receive(long handle, long[] info);
  private static native boolean render(long handle, Surface surface, int rotation, int deinterlaceMode);
  private static native void reset(long handle);
  private static native void close(long handle);
}

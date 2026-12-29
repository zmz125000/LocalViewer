package com.hippo.ehviewer.coil

import android.graphics.BitmapFactory
import coil3.ImageLoader
import coil3.Uri as CoilUri
import coil3.decode.ContentMetadata
import coil3.decode.DataSource
import coil3.decode.Decoder
import coil3.decode.ImageSource
import coil3.fetch.FetchResult
import coil3.fetch.Fetcher
import coil3.fetch.SourceFetchResult
import coil3.intercept.Interceptor
import coil3.key.Keyer
import coil3.request.ImageResult
import coil3.request.Options
import coil3.toUri as toCoilUri
import com.ehviewer.core.files.toUri
import com.hippo.ehviewer.Settings
import com.hippo.ehviewer.image.hdr.HdrConvertCache
import com.hippo.ehviewer.image.hdr.RawPreviewCache
import com.hippo.ehviewer.image.hdr.isHdrConvertCandidateExtension
import com.hippo.ehviewer.image.hdr.isHeicImageExtension
import com.hippo.ehviewer.image.hdr.isRawStillExtension
import com.hippo.ehviewer.image.hdr.needsGeneratedPageThumb
import com.hippo.ehviewer.library.LandscapeCoverMarks
import com.hippo.ehviewer.library.ReaderPageThumb
import com.hippo.ehviewer.library.ZipMemberCover
import com.hippo.ehviewer.library.ZipPaths
import com.hippo.ehviewer.library.isImageFileName
import com.hippo.ehviewer.util.FileUtils
import java.io.File
import java.io.FileNotFoundException
import kotlinx.coroutines.CancellationException
import okio.Path
import okio.Path.Companion.toPath
import okio.buffer
import okio.source

/**
 * Local cover path model for Coil. Keeps heavy URI resolution ([Path.toUri] MediaStore
 * lookup) off the main/composition thread — resolution happens inside [fetch].
 */
data class CoverPath(val path: String)

/**
 * Fetches cover bytes for SAF / file / MediaStore virtual paths.
 *
 * Selected local formats share [ReaderPageThumb] with folder view and the reader;
 * other platform formats open the original. Native conversion remains a fallback.
 * Zip-as-dir members extract first, then the **same** convert — ImageDecoder cannot open
 * JXL/JXR (`Failed to create image decoder` / `unimplemented`).
 */
class CoverPathFetcher(
    private val data: CoverPath,
    private val options: Options,
) : Fetcher {
    override suspend fun fetch(): FetchResult {
        // Use the folder/reader identity without changing the Coil request key.
        // Probe before opening/extracting the origin, and never swap a painted request.
        val thumbIdentity = "local:${data.path}"
        ReaderPageThumb.find(thumbIdentity)?.let { cached ->
            noteCoverBounds(data.path, cached)
            return openAsSource(cached)
        }
        val resolved = resolveFile()
        val hint = coverConvertHint(data.path, resolved.name)
        val ext = FileUtils.getExtensionFromFilename(hint)?.lowercase()
            ?: FileUtils.getExtensionFromFilename(resolved.name)?.lowercase()
        // All HEIC covers go through the cache and thumbnail admission gate.
        // Classification and fallback decoding happen inside that gate as well.
        val heifThumb = isHeicImageExtension(ext)
        val openPath = when {
            isRawStillExtension(ext) -> RawPreviewCache.ensureJpeg(resolved, demosaicFallback = false)
                ?: throw FileNotFoundException("RAW preview missing: ${data.path}")
            needsGeneratedPageThumb(ext) -> ReaderPageThumb.ensureFromFile(thumbIdentity, resolved, hint)
                ?: if (heifThumb || (Settings.preferNativeHeifAvif.value && ext == "avif")) {
                    throw FileNotFoundException("HEIF/AVIF thumbnail failed: ${data.path}")
                } else {
                    HdrConvertCache.ensureCoilReady(resolved, hint)
                }
            isHdrConvertCandidateExtension(ext) -> HdrConvertCache.ensureCoilReady(resolved, hint)
            else -> resolved
        }
        // Coil called fetch, so this cover is actually being decoded (not a memory hit).
        noteCoverBounds(data.path, openPath)
        return openAsSource(openPath)
    }

    internal suspend fun fetchDecodeFallback(): SourceFetchResult? {
        val resolved = resolveFile()
        val hint = coverConvertHint(data.path, resolved.name)
        val thumb = ReaderPageThumb.ensureFromFile("local:${data.path}", resolved, hint)
            ?: HdrConvertCache.ensureDisplayFile(resolved, hint).takeUnless { it == resolved }
            ?: return null
        noteCoverBounds(data.path, thumb)
        return openAsSource(thumb)
    }

    private fun resolveFile(): Path {
        ZipPaths.parse(data.path)?.let { (zip, member) ->
            if (!isImageFileName(member)) {
                throw FileNotFoundException("ZIP member is not a cover: ${data.path}")
            }
            return ZipMemberCover.ensureLocal(zip, member, notifyTooLarge = false)
                ?: throw FileNotFoundException("ZIP cover missing: ${data.path}")
        }
        val path = data.path.toPath()
        // Absolute FS covers (archive_thumb, origin files): fail before openAFD if gone
        // (cache trim / clear data) so we don't spam ParcelFileDescriptor ENOENT.
        if (data.path.startsWith('/')) {
            val f = File(data.path)
            if (!f.isFile || f.length() <= 0L) {
                throw FileNotFoundException("Cover missing: ${data.path}")
            }
        }
        return path
    }

    private fun noteCoverBounds(requestPath: String, openPath: Path) {
        val file = File(openPath.toString())
        if (!file.isFile) return
        val opts = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeFile(file.path, opts)
        if (opts.outWidth <= 0 || opts.outHeight <= 0) return
        LandscapeCoverMarks.notePath(requestPath, opts.outWidth, opts.outHeight)
        if (openPath.toString() != requestPath) {
            LandscapeCoverMarks.notePath(openPath.toString(), opts.outWidth, opts.outHeight)
        }
    }

    private fun openAsSource(openPath: Path): SourceFetchResult {
        val androidUri = openPath.toUri()
        val contentResolver = options.context.contentResolver
        val afd = contentResolver.openAssetFileDescriptor(androidUri, "r")
        checkNotNull(afd) { "Unable to open cover: ${data.path} → $androidUri" }
        val coilUri: CoilUri = androidUri.toString().toCoilUri()
        return SourceFetchResult(
            source = ImageSource(
                source = afd.createInputStream().source().buffer(),
                fileSystem = options.fileSystem,
                metadata = ContentMetadata(coilUri, afd),
            ),
            mimeType = contentResolver.getType(androidUri) ?: "image/jpeg",
            dataSource = DataSource.DISK,
        )
    }

    class Factory : Fetcher.Factory<CoverPath> {
        override fun create(data: CoverPath, options: Options, imageLoader: ImageLoader): Fetcher = CoverPathFetcher(data, options)
    }
}

/** Keep Coil's decoder selection and retry with the reader's format detection on decode failure. */
object CoverDecodeFallback : Interceptor {
    override suspend fun intercept(chain: Interceptor.Chain): ImageResult {
        val request = chain.request
        val cover = request.data as? CoverPath ?: return chain.proceed()
        if (request.decoderFactory != null) return chain.proceed()
        val factory = Decoder.Factory { result, options, loader ->
            val decoder = loader.components.newDecoder(result, options, loader)?.first
                ?: return@Factory null
            Decoder {
                try {
                    decoder.decode()
                } catch (cancelled: CancellationException) {
                    throw cancelled
                } catch (failure: Exception) {
                    try {
                        val fallback = CoverPathFetcher(cover, options).fetchDecodeFallback() ?: throw failure
                        fallback.source.use {
                            loader.components.newDecoder(fallback, options, loader)?.first?.decode() ?: throw failure
                        }
                    } catch (cancelled: CancellationException) {
                        throw cancelled
                    } catch (fallbackFailure: Exception) {
                        if (fallbackFailure !== failure) failure.addSuppressed(fallbackFailure)
                        throw failure
                    }
                }
            }
        }
        return chain.withRequest(request.newBuilder().decoderFactory(factory).build()).proceed()
    }
}

/** Memory/disk keyer so CoverPath caches without relying on URI identity. */
object CoverPathKeyer : Keyer<CoverPath> {
    override fun key(data: CoverPath, options: Options): String = data.path
}

/**
 * Convert classify uses the zip member leaf (`a.jxl`), not the hashed extract name.
 * ImageDecoder cannot open those codecs — same rule as folder covers / [DisplaySource].
 */
internal fun coverConvertHint(coverPath: String, resolvedFileName: String): String = ZipPaths.memberLeafName(coverPath) ?: resolvedFileName

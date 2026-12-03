package dev.veneranative.core.image.decode

import dev.veneranative.core.image.tiling.DecodeStrategy
import dev.veneranative.core.image.tiling.DecodedPageImage
import dev.veneranative.core.image.tiling.PageDecodeRequest
import dev.veneranative.core.image.tiling.PageTile
import dev.veneranative.core.image.tiling.PageViewport
import dev.veneranative.core.model.ComicPage
import java.io.Closeable

/**
 * Turns page descriptors into pixels.
 *
 * The reader only knows this contract: it asks for a tiling plan and then decodes the tiles it is
 * about to show. Nothing here may put a `Bitmap` into `ReaderUiState`; decoded pixels live in the
 * cache owned by the caller and in composition-scoped references.
 */
interface PageImageDecoder : Closeable {

    val strategy: DecodeStrategy

    /**
     * Splits [page] into decode units for the current viewport and zoom.
     *
     * [continuous] is true for vertical strip reading and false for one page per screen.
     */
    fun plan(
        page: ComicPage,
        viewport: PageViewport,
        zoom: Float,
        continuous: Boolean,
    ): List<PageTile>

    /**
     * Re-plans the single tile shown by paged reading for the current pan offset.
     *
     * Decoders that always show the whole page keep the default; region decoders narrow it.
     */
    fun planWindow(
        page: ComicPage,
        viewport: PageViewport,
        zoom: Float,
        offsetXPx: Float,
        offsetYPx: Float,
    ): PageTile = plan(page = page, viewport = viewport, zoom = zoom, continuous = false).first()

    /** Returns an already decoded image without I/O or waiting for a decode. */
    fun cached(request: PageDecodeRequest): DecodedPageImage? = null

    suspend fun decode(request: PageDecodeRequest): DecodedPageImage

    /** Decode an image ahead of display so the owning bounded cache can serve the later draw. */
    suspend fun predecode(request: PageDecodeRequest) {
        decode(request)
    }

    override fun close() = Unit
}

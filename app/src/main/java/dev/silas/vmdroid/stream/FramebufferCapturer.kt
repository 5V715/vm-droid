package dev.silas.vmdroid.stream

import android.view.Surface
import dev.silas.vmdroid.display.Presenter
import dev.silas.vmdroid.display.Reads
import dev.silas.vmdroid.display.SharedFramebuffer
import org.webrtc.CapturerObserver
import org.webrtc.EglBase
import org.webrtc.SurfaceTextureHelper
import org.webrtc.VideoFrame
import java.util.concurrent.atomic.AtomicLong

/**
 * Feeds the VM's frames to libwebrtc as textures. The presenter posts them to a Surface as it would to
 * a display, and every posted frame goes on to [observer], some of them again through [repeat].
 *
 * The size is what the guest's frames say, not what the guest was asked for: it switches some time
 * after the request, or not at all, and a frame labelled with another size would be stretched.
 *
 * All methods must be called on one thread.
 */
internal class FramebufferCapturer(
    eglContext: EglBase.Context,
    private val observer: CapturerObserver,
    /** Called on the presenter's thread when the frames have stopped; [restart] may help. */
    private val onFailure: (String) -> Unit,
) : AutoCloseable {
    private val helper: SurfaceTextureHelper =
        checkNotNull(SurfaceTextureHelper.create("capturer", eglContext)) { "no texture for the picture" }
    private val surface = Surface(helper.surfaceTexture)
    private var framebuffer: SharedFramebuffer? = null
    private var presenter: Presenter? = null

    /** Frames handed to [observer]. Counted on the helper's thread. */
    private val handed = AtomicLong()

    val started get() = framebuffer != null

    /** Frames handed to libwebrtc so far, those from [repeat] too. */
    val handedOn: Long get() = handed.get()

    /** Frames posted by the current presenter. Those from [repeat] do not count. */
    val posted: Long get() = presenter?.frames ?: 0

    /** See [Presenter.takeReads]. */
    fun takeReads(): Reads? = presenter?.takeReads()

    /** Once; the memory stays the same when the VM starts again. */
    fun start(framebuffer: SharedFramebuffer) {
        check(!started) { "already started" }
        this.framebuffer = framebuffer
        observer.onCapturerStarted(true)
        helper.startListening(::forward)
        restart()
    }

    /**
     * With a time stamp of its own: a repeated frame still has the texture's old one, and libwebrtc drops
     * frames that are not newer than the last. The buffer stays the helper's, which releases it.
     */
    private fun forward(frame: VideoFrame) {
        handed.incrementAndGet()
        observer.onFrameCaptured(VideoFrame(frame.buffer, frame.rotation, System.nanoTime()))
    }

    /** Sends the last posted frame once more. Only after there was one. */
    fun repeat() = helper.forceFrame()

    /** With a new presenter, which begins with the current picture. */
    fun restart() {
        presenter?.close()
        // The helper takes the size over on its thread, in line with the frames that it announces there.
        presenter = framebuffer?.let { Presenter(it, surface, helper::setTextureSize, onFailure) }
    }

    override fun close() {
        // Before the surface goes, and with the last frame delivered before the listener does.
        presenter?.close()
        presenter = null
        helper.stopListening()
        if (started) observer.onCapturerStopped()
        surface.release()
        // Waits by itself for the encoder to give the last texture back.
        helper.dispose()
    }
}

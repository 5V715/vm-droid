package dev.silas.vmdroid.stream

import android.view.Surface
import dev.silas.vmdroid.display.Presenter
import dev.silas.vmdroid.display.SharedFramebuffer
import org.webrtc.CapturerObserver
import org.webrtc.EglBase
import org.webrtc.SurfaceTextureHelper

/**
 * Feeds the VM's frames to libwebrtc as textures. The presenter posts them to a Surface as it would to
 * a display, and every posted frame, and only that, goes on to [observer].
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

    val started get() = framebuffer != null

    /** Once; the memory stays the same when the VM starts again. */
    fun start(framebuffer: SharedFramebuffer) {
        check(!started) { "already started" }
        this.framebuffer = framebuffer
        observer.onCapturerStarted(true)
        helper.startListening(observer::onFrameCaptured)
        restart()
    }

    /** Also posts the current picture again. */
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

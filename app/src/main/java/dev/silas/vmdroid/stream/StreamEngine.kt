package dev.silas.vmdroid.stream

import android.content.Context
import org.webrtc.EglBase
import org.webrtc.PeerConnectionFactory

/** The parts of libwebrtc that outlive a single connection. */
internal class StreamEngine(context: Context, log: (String) -> Unit) : AutoCloseable {
    init {
        // Once per process would do, but again does no harm.
        PeerConnectionFactory.initialize(
            PeerConnectionFactory.InitializationOptions.builder(context).createInitializationOptions(),
        )
    }

    /** Shared by the capturer, which makes textures, and the encoder, which draws them. */
    val egl: EglBase = EglBase.create()
    val encoders: HardwareH264
    val factory: PeerConnectionFactory

    init {
        try {
            encoders = HardwareH264(egl.eglBaseContext, log)
            factory = PeerConnectionFactory.builder()
                .setOptions(
                    PeerConnectionFactory.Options().apply {
                        networkIgnoreMask = PeerConnectionFactory.Options.ADAPTER_TYPE_LOOPBACK
                    },
                )
                .setVideoEncoderFactory(encoders)
                .createPeerConnectionFactory()
        } catch (e: RuntimeException) {
            egl.release()
            throw e
        } catch (e: LinkageError) {
            egl.release()
            throw e
        }
    }

    override fun close() {
        factory.dispose()
        egl.release()
    }
}

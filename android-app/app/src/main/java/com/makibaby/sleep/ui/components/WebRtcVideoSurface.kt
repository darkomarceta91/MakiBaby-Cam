package com.makibaby.sleep.ui.components

import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.viewinterop.AndroidView
import org.webrtc.EglBase
import org.webrtc.RendererCommon
import org.webrtc.SurfaceViewRenderer
import org.webrtc.VideoTrack

/**
 * Bezbedan Compose omotač za WebRTC SurfaceViewRenderer koji sprečava duplirano addSink()
 * pri rekompoziciji, uredno odvezuje stari VideoTrack pre vezivanja novog i oslobađa renderer.
 */
@Composable
fun WebRtcVideoSurface(
    eglContext: EglBase.Context,
    videoTrack: VideoTrack?,
    modifier: Modifier = Modifier,
    mirror: Boolean = false
) {
    AndroidView(
        factory = { ctx ->
            SurfaceViewRenderer(ctx).apply {
                init(eglContext, null)
                setScalingType(RendererCommon.ScalingType.SCALE_ASPECT_FIT)
                setMirror(mirror)
                tag = null
            }
        },
        update = { renderer ->
            renderer.setMirror(mirror)
            val boundTrack = renderer.tag as? VideoTrack
            if (boundTrack !== videoTrack) {
                runCatching { boundTrack?.removeSink(renderer) }
                if (videoTrack != null) {
                    runCatching { videoTrack.addSink(renderer) }
                }
                renderer.tag = videoTrack
            }
        },
        onRelease = { renderer ->
            val boundTrack = renderer.tag as? VideoTrack
            runCatching { boundTrack?.removeSink(renderer) }
            renderer.tag = null
            runCatching { renderer.release() }
        },
        modifier = modifier
    )
}
